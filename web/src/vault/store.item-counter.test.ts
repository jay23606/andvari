import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { freshDb } from "./fakesyncserver.testkit";
import { CEILING, DELETED, K, markAtRest, markOf, OLDER, OLDER_WON } from "./itemCounterSeam";
import {
  counterRig,
  edit,
  FIRST_PASSWORD,
  itemAt,
  lists,
  noticeKinds,
  passwordAt,
  passwordOf,
  readable,
  SECOND_PASSWORD,
  sealWithCounter,
  toldBy,
  withPassword,
} from "./itemcounter.testkit";
import { conflictCopyId, SyncIntegrityError } from "./store";

/**
 * The per-item counter in the web store (spec 02 §2, §3, §7; spec 03 §4, §5); the web twin of core ItemCounterTest. An
 * item's seal binds its vault, its id and its format version, not its rev, and the server keeps old versions of every
 * item and the last version of a deleted one: it can write any of them back as the live row under a new rev, which
 * passes every check on the rev. So the sealed document carries a counter: every push seal writes one above the highest
 * this browser knows for the item, the browser keeps a high-water mark per item, and a version below the mark is kept off
 * the screen. The newer version it holds stays the item (under the delivered rev), a deleted item stays deleted, and the
 * person is told. A row below the mark that comes with the conflict flag is the item, and the newer version the browser
 * held is kept as a copy.
 *
 * Over the real VaultStore, SharedLogSession and log layer, on a fake server that keeps old versions
 * (itemcounter.testkit.ts). The rows a co-writer writes are sealed in the test with the counter each test chooses. The
 * fake serves every row of a vault at every sync, so a row once served is served again at the next one.
 */

describe("the per-item counter in the web store", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  // ==== what a seal writes ====

  it("a new item is sealed at 1, in the personal vault and in a shared vault", async () => {
    const g = await counterRig();
    for (const vaultId of [g.personal, g.shared]) {
      const before = g.server.sent.length;
      await g.bob.store.save(null, itemAt(1), [], undefined, vaultId);
      const put = g.server.sent.slice(before).filter((m) => m.op === "put" && m.vaultId === vaultId).at(-1)!;
      expect(g.counterOfPut(put), `a new item's first seal carries the counter 1 (${vaultId})`).toBe(1);
      await g.bob.store.sync();
      expect(K in readable(g.bob).openItem(put.itemId)!.doc, `the document handed to callers does not carry the counter (${vaultId})`).toBe(false);
    }
  });

  it("each edit is sealed one above the counter it was made over", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3]);
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (first edit)" }));
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (second edit)" }));
    expect(g.putsOf(x).map((m) => g.counterOfPut(m)), "each edit is sealed one above the last").toEqual([4, 5]);
  });

  it("an item with no counter reads as 0, is marked at 0, and its first edit is sealed at 1", async () => {
    const g = await counterRig();
    const x = crypto.randomUUID();
    g.peerWrites(x, itemAt(1), null);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "an item written before the counter existed opens as before").toBe(passwordAt(1));
    expect(markOf(g.bob.store, x), "its first sight records a mark of 0").toEqual({ v: 0, deleted: false });
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (edited)" }));
    expect(g.counterOfPut(g.putsOf(x).at(-1)!), "its first edit is sealed at 1").toBe(1);
    expect(K in readable(g.bob).openItem(x)!.doc, "the document handed to callers does not carry the counter").toBe(false);
  });

  // ==== an older version served again ====

  it("an older version served under a new rev keeps the newer one under the new rev, and says so once", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const replayed = g.replay(x, 3);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the newer version stays the item").toBe(passwordAt(5));
    expect(K in readable(g.bob).openItem(x)!.doc, "the document handed to callers does not carry the counter").toBe(false);
    expect(g.bob.store.get(x)!.rev, "the delivered rev applies").toBe(replayed.rev);
    expect(g.counterHeld(g.bob, x), "the envelope this browser holds is the newer one").toBe(5);
    const atRest = (await g.cache!.envelopes()).find((w) => w.itemId === x)!;
    expect(atRest.rev, "the offline copy holds the delivered rev").toBe(replayed.rev);
    expect(g.counterOfRow(atRest), "with the newer envelope").toBe(5);
    expect(toldBy(g.bob), "one notice: the vault, the reason, one item, its name").toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
    for (const other of ["meta-regression", "write-rejected", "item-brought-back"]) expect(noticeKinds(g.bob), `not told as ${other}`).not.toContain(other);
    expect(markOf(g.bob.store, x), "the mark stays where it was").toEqual({ v: 5, deleted: false });
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the same row served again changes nothing").toBe(passwordAt(5));
    expect(toldBy(g.bob), "and is not said again").toHaveLength(1);
  });

  it("two older versions in one vault at one sync are one notice that counts two", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5], { name: "Router" });
    const y = await g.itemSeenAt([3, 5], { name: "Printer" });
    g.replay(x, 3);
    g.replay(y, 3);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x)).toBe(passwordAt(5));
    expect(passwordOf(g.bob, y)).toBe(passwordAt(5));
    expect(toldBy(g.bob), "one notice for the vault, counting both, naming neither").toEqual([{ vaultId: g.shared, reason: OLDER, count: 2, itemName: null }]);
  });

  it("an edit after a replay goes from the delivered rev, is sealed one above the mark, and lands with no conflict copy", async () => {
    const g = await counterRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([3, 5]);
    const replayed = g.replay(x, 3);
    await g.bob.store.sync();
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (after the replay)" }));
    const put = g.putsOf(x).at(-1)!;
    expect(put.baseItemRev, "the edit goes from the rev the server holds").toBe(replayed.rev);
    expect(g.counterOfPut(put), "one above the mark").toBe(6);
    const row = g.server.items.get(x)!;
    expect(row.conflict, "the server took it as it is, with no conflict").toBe(false);
    expect(g.openRow(row).login?.password, "the edit is built on the newer version, never on the replay").toBe(passwordAt(5));
    expect(g.openRow(row).name).toBe("Router (after the replay)");
    expect(g.copiesOf(x), "no conflict copy of the replay").toEqual([]);
  });

  it("after a reload with the offline copy, the newer version and the mark are still there, and nothing is said again", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.replay(x, 3);
    await g.bob.store.sync();
    const again = await g.reload();
    await again.store.sync();
    expect(passwordOf(again, x), "the page loaded again still shows the newer version").toBe(passwordAt(5));
    expect(await markAtRest(g.cache!, x), "the mark is read from the offline copy").toEqual({ v: 5, deleted: false });
    expect(markOf(again.store, x), "and used by the page loaded again").toEqual({ v: 5, deleted: false });
    expect(toldBy(again), "the replay already said is not said again").toEqual([]);
  });

  it("an older version in the whole list after a resync keeps the newer one: a 410 does not switch the guard off", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const replayed = g.replay(x, 3);
    g.server.forgetHistory();
    const syncs = g.server.syncs;
    await g.bob.store.sync();
    expect(g.server.syncs - syncs, "rig: the server answered 410, then the browser pulled the whole list").toBeGreaterThanOrEqual(2);
    expect(passwordOf(g.bob, x), "the server can answer 410 whenever it likes").toBe(passwordAt(5));
    expect(g.bob.store.get(x)!.rev, "the delivered rev applies").toBe(replayed.rev);
    expect(g.counterHeld(g.bob, x), "the envelope this browser holds is the newer one").toBe(5);
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
    expect(markOf(g.bob.store, x), "the mark outlives the resync").toEqual({ v: 5, deleted: false });
  });

  it("a browser that keeps no copy at rest catches a replay in the same tab", async () => {
    const g = await counterRig({ withCopy: false });
    const x = await g.itemSeenAt([3, 5]);
    g.replay(x, 3);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the mark held in memory guards this tab").toBe(passwordAt(5));
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
  });

  it("control: a browser that keeps no copy at rest takes what it is served after a reload (the stated limit)", async () => {
    // The stated limit: where nothing is kept at rest the marks last one page, and a page loaded again trusts its first
    // sight, as a browser that never saw the item does.
    const g = await counterRig({ withCopy: false });
    const x = await g.itemSeenAt([3, 5]);
    g.replay(x, 3);
    const again = await g.reload();
    expect(passwordOf(again, x), "first sight takes what is served").toBe(passwordAt(3));
    expect(toldBy(again), "and has nothing to say").toEqual([]);
  });

  // ==== a deleted item served again ====

  it("a deleted item served live again at its mark stays deleted, and says so", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.peerDeletes(x);
    await g.bob.store.sync();
    expect(lists(g.bob, x), "rig: the deletion applied").toBe(false);
    const revived = g.replay(x, 5);
    expect(revived.deleted, "rig: the server serves it live").toBe(false);
    await g.bob.store.sync();
    expect(lists(g.bob, x), "the item stays deleted: it is not listed").toBe(false);
    expect(readable(g.bob).openItem(x), "nor opened for any use").toBeUndefined();
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: DELETED, count: 1, itemName: "Router" }]);
    expect(markOf(g.bob.store, x), "the mark keeps the item's highest counter, deleted").toEqual({ v: 5, deleted: true });
  });

  it("control: a deleted item restored elsewhere comes back", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.peerDeletes(x);
    await g.bob.store.sync();
    g.peerWrites(x, itemAt(6), 6);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "a version above the mark brings the item back").toBe(passwordAt(6));
    expect(toldBy(g.bob)).toEqual([]);
  });

  it("a deleted item served live again with the conflict flag stays deleted, and nothing is copied or sent", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.peerDeletes(x);
    await g.bob.store.sync();
    const sent = g.server.sent.length;
    g.replay(x, 5, true);
    await g.bob.store.sync();
    expect(lists(g.bob, x), "the conflict flag does not bring a deleted item back").toBe(false);
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: DELETED, count: 1, itemName: "Router" }]);
    expect(g.server.sent.length, "nothing is copied or sent for a revival kept deleted").toBe(sent);
    expect(g.copiesOf(x), "no copy of it was made").toEqual([]);
  });

  // ==== restores: an ordinary seal, never the old number ====

  it("restoring an older version from history is sealed one above the mark, with that version's text", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3]);
    for (const k of [4, 5, 6, 7]) g.peerWrites(x, itemAt(k), k);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x)).toBe(passwordAt(7));
    const versions = await g.bob.store.itemVersions(x, g.shared);
    const third = versions.map((v) => readable(g.bob).openItemVersion(x, g.shared, v.rev)).find((d) => d?.login?.password === passwordAt(3))!;
    expect(K in third, "the version handed to a restore does not carry the counter").toBe(false);
    await g.bob.store.save(x, third, [], undefined, g.shared);
    const put = g.putsOf(x).at(-1)!;
    expect(g.counterOfPut(put), "a restore is an ordinary seal: one above the mark, never the old number").toBe(8);
    expect(g.openPut(put).login?.password, "with the restored version's text").toBe(passwordAt(3));
  });

  it("restoring a deleted item from the trash is sealed one above its mark, and the other browser takes it", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 4], { by: [g.bob, g.alice] });
    await g.bob.store.remove(x);
    await g.bob.store.sync();
    await g.alice.store.sync();
    expect(lists(g.alice, x), "rig: the other browser applied the deletion").toBe(false);
    const trashed = (await g.bob.store.deletedItems()).find((t) => t.itemId === x);
    expect(trashed, "rig: the trash lists it").toBeDefined();
    const doc = readable(g.bob).deletedItemDoc(x, g.shared)!;
    await g.bob.store.restoreDeleted(x, g.shared, doc);
    const row = g.server.items.get(x)!;
    expect(row.deleted, "rig: the server holds it live again").toBe(false);
    expect(g.counterOfRow(row), "the restore is sealed one above the deleted item's mark").toBe(5);
    await g.alice.store.sync();
    expect(passwordOf(g.alice, x), "the other browser takes it: it is above its mark").toBe(passwordAt(4));
    expect(toldBy(g.alice)).toEqual([]);
    expect(toldBy(g.bob)).toEqual([]);
  });

  // ==== two browsers, one item: a conflict is not a replay ====

  it("two browsers editing the same version both seal the same number; neither is told of a replay, and one copy is made", async () => {
    const g = await counterRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([4], { by: [g.bob, g.alice] });
    await edit(g.alice, x, (d) => withPassword(d, FIRST_PASSWORD));
    await edit(g.bob, x, (d) => withPassword(d, SECOND_PASSWORD)).catch(() => {});
    const [first, second] = g.putsOf(x);
    expect(g.counterOfPut(first!), "the first browser sealed one above 4").toBe(5);
    expect(g.counterOfPut(second!), "the second browser sealed one above 4 as well").toBe(5);
    await g.bob.store.sync();
    await g.alice.store.sync();
    expect(passwordOf(g.alice, x), "the server's row is the item").toBe(SECOND_PASSWORD);
    expect(toldBy(g.alice), "an equal or higher counter is not a regression").toEqual([]);
    expect(toldBy(g.bob)).toEqual([]);
    const copies = g.copiesOf(x);
    expect(copies, "one conflict copy").toHaveLength(1);
    expect(g.openRow(copies[0]!).login?.password, "the copy holds the displaced version").toBe(FIRST_PASSWORD);
    expect(g.server.items.get(x)!.conflict, "the flag was cleared").toBe(false);
  });

  it("a conflict copy is sealed at 1, under its own id", async () => {
    const g = await counterRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([4], { by: [g.bob, g.alice] });
    await edit(g.alice, x, (d) => withPassword(d, FIRST_PASSWORD));
    await edit(g.bob, x, (d) => withPassword(d, SECOND_PASSWORD)).catch(() => {});
    await g.bob.store.sync();
    const copy = g.copiesOf(x)[0];
    expect(copy, "rig: a copy was made").toBeDefined();
    expect(g.counterOfRow(copy!), "the counter belongs to the copy's own id: it starts at 1, never at the source's number").toBe(1);
  });

  it("a flagged row below the mark with no copy yet is the item, and the newer version held here is kept as the copy, and said", async () => {
    // Another device's edit, made offline over the version at 1 and pushed late: the server kept it as the live row and
    // flagged it; that device made no copy.
    const g = await counterRig();
    const x = await g.itemSeenAt([1, 2, 3, 4, 5]);
    const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the server's row is the item").toBe(SECOND_PASSWORD);
    const copies = g.copiesOf(x);
    expect(copies, "one copy").toHaveLength(1);
    expect(copies[0]!.itemId, "under the id the other device's copy would take").toBe(await conflictCopyId(x, flagged.rev));
    expect(g.openRow(copies[0]!).login?.password, "the copy holds the newer version this browser held, not the row's own text").toBe(passwordAt(5));
    expect(g.counterOfRow(copies[0]!)).toBe(1);
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    const row = g.server.items.get(x)!;
    expect(row.conflict, "the flag was cleared").toBe(false);
    expect(g.counterOfRow(row), "by a seal one above the mark").toBe(6);
  });

  it("an older version served again with the conflict flag is the item, and the newer version is kept as a copy, and said", async () => {
    // What a server that marks its own replay as a conflict gets: both versions visible, the newer as a copy.
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const replayed = g.replay(x, 3, true);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the row with the conflict flag is the item").toBe(passwordAt(3));
    const copies = g.copiesOf(x);
    expect(copies).toHaveLength(1);
    expect(copies[0]!.itemId).toBe(await conflictCopyId(x, replayed.rev));
    expect(g.openRow(copies[0]!).login?.password, "nothing is lost: the newer version is the copy").toBe(passwordAt(5));
    expect(g.counterOfRow(copies[0]!)).toBe(1);
    expect(toldBy(g.bob)).toEqual([{ vaultId: g.shared, reason: OLDER_WON, count: 1, itemName: "Router" }]);
    const row = g.server.items.get(x)!;
    expect(row.conflict).toBe(false);
    expect(g.counterOfRow(row)).toBe(6);
  });

  // ==== when the mark rises ====

  it("a seal the server refused raises no mark, so its honest next version is taken with no notice", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3]);
    g.server.rejectRow = (m) => (m.itemId === x ? "refused_in_this_test" : null);
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (refused once)" })).catch(() => {});
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (refused twice)" })).catch(() => {});
    expect(g.putsOf(x).map((m) => g.counterOfPut(m)), "a refused seal raises nothing: the next seal is the same number").toEqual([4, 4]);
    expect(markOf(g.bob.store, x), "the mark rises only from what the server took").toEqual({ v: 3, deleted: false });
    g.server.rejectRow = null;
    g.peerWrites(x, itemAt(4), 4);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the server's honest version at 4 is taken").toBe(passwordAt(4));
    expect(toldBy(g.bob)).toEqual([]);
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (taken)" }));
    expect(g.counterOfPut(g.putsOf(x).at(-1)!)).toBe(5);
  });

  // ==== a new id starts its own counter ====

  it("a copy and a move into another vault land at 1, and the moved item's mark stands deleted", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([9], { name: "Router" });
    const y = await g.itemSeenAt([9], { name: "Printer" });
    const copy = g.bob.store.newMoveGesture(x, g.personal, false);
    await g.bob.store.runGesture(copy);
    const move = g.bob.store.newMoveGesture(y, g.personal, true);
    await g.bob.store.runGesture(move);
    await g.bob.store.sync();
    for (const gesture of [copy, move]) expect(g.counterOfPut(g.putsOf(gesture.newItemId).at(-1)!), "a new id lands at 1, never at its source's number").toBe(1);
    expect(markOf(g.bob.store, y), "the moved item's tombstone keeps its mark").toEqual({ v: 9, deleted: true });
    expect(markOf(g.bob.store, x), "the copied item keeps its own").toEqual({ v: 9, deleted: false });
  });

  // ==== the ceiling, values that are not counters ====

  it("at the ceiling an edit writes the ceiling again, and the other browser takes it", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([CEILING - 1], { by: [g.bob, g.alice] });
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (at the ceiling)" }));
    await edit(g.bob, x, (d) => ({ ...d, name: "Router (past the ceiling)" }));
    expect(g.putsOf(x).map((m) => g.counterOfPut(m)), "the ceiling is written again, never past it").toEqual([CEILING, CEILING]);
    await g.alice.store.sync();
    expect(readable(g.alice).openItem(x)?.doc.name, "an equal counter is taken").toBe("Router (past the ceiling)");
    expect(toldBy(g.alice)).toEqual([]);
    expect(toldBy(g.bob)).toEqual([]);
    expect(K in readable(g.bob).openItem(x)!.doc, "the document handed to callers does not carry the counter").toBe(false);
  });

  it("a counter that is not a whole number opens, reads as 0, and the next edit is sealed at 1", async () => {
    const g = await counterRig();
    for (const token of ['"9"', "-1", "1.5"]) {
      const x = crypto.randomUUID();
      g.peerWritesRaw(x, itemAt(1), token);
      await g.bob.store.sync();
      expect(passwordOf(g.bob, x), `it opens: a counter that is not one is never a shape problem (${token})`).toBe(passwordAt(1));
      expect(g.bob.store.undecryptable().some((u) => u.itemId === x), `nothing is set aside for it (${token})`).toBe(false);
      expect(g.bob.store.quarantinedItems().some((w) => w.itemId === x), `nor quarantined (${token})`).toBe(false);
      expect(markOf(g.bob.store, x), `it reads as 0 (${token})`).toEqual({ v: 0, deleted: false });
      await edit(g.bob, x, (d) => ({ ...d, name: "Router (edited)" }));
      expect(g.counterOfPut(g.putsOf(x).at(-1)!), `the next edit is sealed one above 0 (${token})`).toBe(1);
    }
  });

  // ==== controls: green before the change and after it ====

  it("control: an honest chain of edits across two browsers is shown in order, with no notice", async () => {
    const g = await counterRig();
    await g.bob.store.save(null, itemAt(1), [], undefined, g.shared);
    const x = g.server.sent.filter((m) => m.op === "put" && m.vaultId === g.shared).at(-1)!.itemId;
    await g.alice.store.sync();
    for (const n of [2, 3, 4, 5, 6]) {
      const [writer, reader] = n % 2 === 0 ? [g.alice, g.bob] : [g.bob, g.alice];
      await edit(writer, x, (d) => withPassword(d, passwordAt(n)));
      await reader.store.sync();
      expect(passwordOf(reader, x), "each version is shown on the other browser in order").toBe(passwordAt(n));
    }
    expect(toldBy(g.alice)).toEqual([]);
    expect(toldBy(g.bob)).toEqual([]);
    expect(g.copiesOf(x), "no conflict copy").toEqual([]);
  });

  it("control: an equal counter with other content and no flag is taken, with no notice", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([5]);
    g.peerWrites(x, withPassword(itemAt(5), SECOND_PASSWORD), 5);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "equal is not lower").toBe(SECOND_PASSWORD);
    expect(toldBy(g.bob)).toEqual([]);
  });

  it("control: a blob sealed for another item opens nowhere", async () => {
    const g = await counterRig();
    const y = crypto.randomUUID();
    const z = crypto.randomUUID();
    g.serveRaw(z, sealWithCounter(g.keyOf(g.shared), g.shared, y, itemAt(5), "5"));
    await g.bob.store.sync();
    expect(readable(g.bob).openItem(z), "the seal binds the item's id").toBeUndefined();
    expect(lists(g.bob, z)).toBe(false);
  });

  it("control: a page below the cursor is still a rollback, and nothing is applied", async () => {
    const g = await counterRig();
    const z = crypto.randomUUID();
    const sealed = sealWithCounter(g.keyOf(g.shared), g.shared, z, itemAt(1), "1");
    g.server.tamper = (r, since, userId) =>
      userId === g.bob.person.userId && since > 0
        ? { ...r, rev: since - 1, items: [...r.items, { itemId: z, vaultId: g.shared, rev: since + 1, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob: sealed }] }
        : r;
    await expect(g.bob.store.sync()).rejects.toBeInstanceOf(SyncIntegrityError);
    g.server.tamper = null;
    expect(lists(g.bob, z)).toBe(false);
  });

  it("rig: a replay reaches the browser under its new rev", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const replayed = g.replay(x, 3);
    expect(g.counterOfRow(replayed), "the replayed row carries the archived blob").toBe(3);
    await g.bob.store.sync();
    expect(g.bob.store.get(x)?.rev, "the browser holds the row at its new rev, whatever it shows").toBe(replayed.rev);
  });
});
