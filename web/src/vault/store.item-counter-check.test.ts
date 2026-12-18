import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import type { Mutation } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { BOB, freshDb } from "./fakesyncserver.testkit";
import { DELETED, markOf, OLDER, OLDER_WON } from "./itemCounterSeam";
import { copySourceOf, markRowKey } from "./itemCounterCheckSeam";
import { counterIn, edit, FIRST_PASSWORD, itemAt, lists, passwordAt, passwordOf, readable, SECOND_PASSWORD, sealWithCounter, toldBy, withPassword } from "./itemcounter.testkit";
import {
  checkRig,
  FAILURES,
  kvValueAt,
  notesOf,
  putKvAt,
  reloadLeavingItsSync,
  triedOtherPuts,
  triedPutsOf,
  usernameOf,
  versionsThatDoNotOpen,
  withLogin,
  withPersistentStorage,
} from "./itemcountercheck.testkit";
import { conflictCopyId } from "./store";

/**
 * The per-item counter in the web store, the rules a second read of the first build added (spec 02 section 3, the
 * conflict path; spec 03 section 5). Each row here sits beside store.item-counter.test.ts and changes none of it:
 * - a seal over a row that carries the conflict flag (the flag's clear, an edit made over it) goes above the highest
 *   counter among the item's archived versions that open under the vault key, and waits on the device while those
 *   versions cannot be read; a restore through the server's trash seals the same way;
 * - the newer version a browser keeps as the source of a conflict copy goes only when the copy's own put is taken;
 * - a row that does not open never replaces the version held under a live mark;
 * - a stored mark that does not read counts as the version held, never as first sight, and is never written over;
 * - the mark rises from a put the server took; a row at a lower rev never moves the held row down to it.
 *
 * Over the real VaultStore, SharedLogSession and log layer, on the fake server of itemcounter.testkit.ts with the
 * failures of itemcountercheck.testkit.ts. Every counter is read in the test from the envelope, by the parse rule.
 */

/** The conflict copy of the version at [k] that the device whose late edit won made of it. */
const copyOf = (k: number) => ({ ...itemAt(k), name: "Router (conflict)" });

describe("the per-item counter in the web store: the check-fix rules", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  // ==== a seal over a flagged row goes above the item's archived versions ====

  // PROVES: three honest devices. A browser that never saw the version a conflict displaced (Alice's: it was closed
  //   while another device wrote the versions at 2 to 5, which Bob's browser followed) clears the conflict flag with a
  //   seal one above the highest counter among the item's archived versions that open, so Bob's browser, which held the
  //   displaced version at 5, takes the clear and the edit made after it with nothing said, and its own next edit goes
  //   from that row and keeps what is in it.
  // RED TODAY: the clear seals the flagged document as it opened, counter and all: it carries 2, not 6.
  // GREEN WITH: every seal over a flagged row, the clear above all, goes to the higher of the browser's own next value
  //   and one above the highest archived counter that opens.
  it("a flag cleared by a browser that never saw the displaced version is sealed above it, and the browser that held that version takes the clear and the edit after it, with nothing said", async () => {
    const g = await checkRig();
    g.server.grades = true;
    const x = await g.itemSeenAt([1], { by: [g.bob, g.alice] });
    for (const k of [2, 3, 4, 5]) {
      g.peerWrites(x, itemAt(k), k);
      await g.bob.store.sync();
    }
    // An edit made offline over the version at 1 is sent late: it wins as the live row at 2, flagged, and the version at
    // 5 goes into the item's history. The device that sent it made its copy of the version at 5.
    const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
    g.peerWrites(await conflictCopyId(x, flagged.rev), copyOf(5), 1);
    const before = g.server.tried.length;
    await g.alice.store.sync();
    expect(g.server.items.get(x)!.conflict, "Alice's browser clears the flag: the copy is there already").toBe(false);
    const clear = triedPutsOf(g.server, x, before).at(-1)!;
    expect(g.counterOfPut(clear), "the clear goes above the archived version at 5").toBe(6);
    await edit(g.alice, x, (d) => withLogin(d, { username: "dave" }));
    expect(g.counterOfPut(g.putsOf(x).at(-1)!), "and the edit after it above the clear").toBe(7);

    await g.bob.store.sync();
    expect(usernameOf(g.bob, x), "Bob's browser shows the edit made after the clear").toBe("dave");
    expect(passwordOf(g.bob, x), "with the late edit in it").toBe(SECOND_PASSWORD);
    expect(toldBy(g.bob).filter((t) => t.reason === OLDER), "no notice that an older version was served").toEqual([]);
    expect(markOf(g.bob.store, x)).toEqual({ v: 7, deleted: false });

    await edit(g.bob, x, (d) => ({ ...d, notes: "bob" }));
    const row = g.server.items.get(x)!;
    expect(row.conflict, "Bob's next edit is an ordinary one, with no conflict").toBe(false);
    const opened = g.openRow(row);
    expect(opened.login?.username, "it keeps the edit made after the clear").toBe("dave");
    expect(opened.login?.password, "and the late edit").toBe(SECOND_PASSWORD);
    expect(opened.notes).toBe("bob");
  });

  // PROVES: only archived versions that open as the item count: one sealed for another item (99) and one sealed under
  //   another key (98) neither raise the clear nor stop it; it goes one above the version at 4 that opens.
  // RED TODAY: the clear carries the flagged row's own 2.
  // GREEN WITH: the archived counters are read from the versions that open under the vault key as this item, and a
  //   version that does not open is passed over.
  it("only archived versions that open count: one sealed for another item, or under another key, neither counts nor stops the clear", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([1], { by: [g.alice] });
    for (const k of [2, 3, 4]) g.peerWrites(x, itemAt(k), k);
    const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
    g.peerWrites(await conflictCopyId(x, flagged.rev), copyOf(4), 1);
    g.server.versions.set(x, [...versionsThatDoNotOpen(g.keyOf(g.shared), g.shared, x, itemAt(9), g.server.rev), ...(g.server.versions.get(x) ?? [])]);
    const before = g.server.tried.length;
    await g.alice.store.sync();
    const clear = triedPutsOf(g.server, x, before).at(-1);
    expect(clear, "the clear is sent").toBeDefined();
    expect(g.counterOfPut(clear!), "one above the archived version at 4 that opens; the ones at 99 and 98 open nowhere and never count").toBe(5);
    expect(g.server.items.get(x)!.conflict, "and the flag is cleared").toBe(false);
  });

  for (const history of ["no archived version served", "no archived version that opens"] as const) {
    // PROVES: with an empty history, or one where nothing opens, the clear goes at what the browser knows by itself (one
    //   above its mark and the version it holds, both 2), with no wait and never lower.
    // RED TODAY: the clear carries 2, not 3.
    // GREEN WITH: the archived counter counts as nothing when no version opens, and the seal is the ordinary next value.
    it(`with ${history}, a clear is sealed one above what the browser knows by itself`, async () => {
      const g = await checkRig();
      const x = await g.itemSeenAt([1], { by: [g.alice] });
      for (const k of [2, 3, 4]) g.peerWrites(x, itemAt(k), k);
      const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
      g.peerWrites(await conflictCopyId(x, flagged.rev), copyOf(4), 1);
      g.server.versions.set(x, history === "no archived version served" ? [] : versionsThatDoNotOpen(g.keyOf(g.shared), g.shared, x, itemAt(9), g.server.rev));
      const before = g.server.tried.length;
      await g.alice.store.sync();
      const clear = triedPutsOf(g.server, x, before).at(-1);
      expect(clear, "the clear is sent, with no wait").toBeDefined();
      expect(g.counterOfPut(clear!), "one above the mark and the version held").toBe(3);
      expect(g.server.items.get(x)!.conflict).toBe(false);
    });
  }

  for (const failure of FAILURES) {
    // PROVES: while the item's archived versions cannot be read (no answer, or a fault), nothing of an item whose row is
    //   flagged is sent: the clear waits, and an edit made over the flagged row is kept on the device, shown, marked as
    //   waiting, still there after a sync and after the page is loaded again; once the versions read, it is sent, its
    //   first put sealed above them (6), and the server ends with the change and no flag. Bob's browser keeps its
    //   offline copy on persistent storage, where an offline save waits too.
    // RED TODAY: the clear is sent at once at the flagged row's own 2 (and the edit after it at 2).
    // GREEN WITH: a seal over a flagged row first reads the archived versions; a read that fails keeps the change on the
    //   device as an offline save is kept, and a later sync seals it above them and sends it.
    it(`an edit over a flagged row whose versions cannot be read (${failure}) waits on the device, outlives a reload, and is sealed above them once they read`, async () => {
      await withPersistentStorage(async () => {
        const g = await checkRig();
        const x = await g.itemSeenAt([1]);
        for (const k of [2, 3, 4, 5]) g.peerWrites(x, itemAt(k), k);
        const flagged = g.peerWrites(x, withPassword(itemAt(1), SECOND_PASSWORD), 2, true);
        // Its copy is on the server already: a browser that takes the flagged row only has the flag to clear.
        g.peerWrites(await conflictCopyId(x, flagged.rev), copyOf(5), 1);
        g.server.versionsFail = failure;
        const before = g.server.tried.length;
        await g.bob.store.sync().catch(() => undefined);
        expect(passwordOf(g.bob, x), "the flagged row is the item").toBe(SECOND_PASSWORD);
        expect(triedPutsOf(g.server, x, before), "the clear waits: nothing of the item is sent").toEqual([]);
        expect(g.server.items.get(x)!.conflict, "the flag stays").toBe(true);

        await edit(g.bob, x, (d) => ({ ...d, notes: "bob's change" }));
        expect(notesOf(g.bob, x), "the change is kept on the device and shown").toBe("bob's change");
        expect(g.bob.store.hasPendingSync(x), "as waiting").toBe(true);
        expect(triedPutsOf(g.server, x, before), "nothing of the item is sent").toEqual([]);

        await g.bob.store.sync().catch(() => undefined);
        expect(triedPutsOf(g.server, x, before), "a sync while the versions still cannot be read sends nothing of it").toEqual([]);
        expect(notesOf(g.bob, x)).toBe("bob's change");
        expect(g.bob.store.hasPendingSync(x), "it is still marked as waiting after that sync").toBe(true);

        const again = await reloadLeavingItsSync(g);
        expect(notesOf(again, x), "the page loaded again still holds the change").toBe("bob's change");
        expect(again.store.hasPendingSync(x), "as waiting").toBe(true);
        expect(triedPutsOf(g.server, x, before)).toEqual([]);

        g.server.versionsFail = null;
        await again.store.sync();
        const puts = triedPutsOf(g.server, x, before);
        expect(puts.length, "once the versions read, the change is sent").toBeGreaterThan(0);
        expect(g.counterOfPut(puts[0]!), "sealed above the archived version at 5").toBe(6);
        const row = g.server.items.get(x)!;
        expect(g.openRow(row).notes, "the server holds the person's change").toBe("bob's change");
        expect(g.openRow(row).login?.password, "made over the late edit").toBe(SECOND_PASSWORD);
        expect(row.conflict, "and the flag is cleared").toBe(false);
        expect(again.store.hasPendingSync(x), "nothing waits any more").toBe(false);
      });
    });
  }

  // ==== a restore through the server's trash ====

  // PROVES: a restore through the server's trash route by a browser that last saw the item at 3 is sealed above the
  //   item's last version (5), so Alice's browser, which saw 5 and then the deletion, takes it and is not told it stays
  //   deleted.
  // RED TODAY: the restore seals the archived document as it opened, carrying 5: not above Alice's deleted mark.
  // GREEN WITH: a restore through the trash route seals at the higher of the browser's next value and one above the
  //   highest archived counter that opens.
  it("a restore through the server's trash by a browser that last saw an older version is sealed above the item's last version, and the browser that saw that version takes it", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([3], { by: [g.bob, g.alice] });
    for (const k of [4, 5]) {
      g.peerWrites(x, itemAt(k), k);
      await g.alice.store.sync();
    }
    g.peerDeletes(x);
    await g.alice.store.sync();
    await g.bob.store.sync();
    expect(lists(g.bob, x), "rig: Bob's browser applied the deletion").toBe(false);
    expect(lists(g.alice, x), "rig: so did Alice's").toBe(false);
    expect((await g.bob.store.deletedItems()).some((t) => t.itemId === x), "rig: Bob's trash lists it").toBe(true);
    const doc = readable(g.bob).deletedItemDoc(x, g.shared)!;
    expect(doc.login?.password, "the trash restores the item's last version").toBe(passwordAt(5));
    await g.bob.store.restoreDeleted(x, g.shared, doc);
    const row = g.server.items.get(x)!;
    expect(row.deleted, "rig: the server holds it live again").toBe(false);
    expect(g.counterOfRow(row), "the restore is sealed above the item's last version (5), not one above what Bob's browser saw (3)").toBe(6);
    await g.alice.store.sync();
    expect(passwordOf(g.alice, x), "Alice's browser takes the restore").toBe(passwordAt(5));
    expect(toldBy(g.alice).filter((t) => t.reason === DELETED), "and is not told it stays deleted").toEqual([]);
    expect(markOf(g.alice.store, x)).toEqual({ v: 6, deleted: false });
  });

  // ==== the source of a conflict copy goes only when the copy is taken ====

  // PROVES: when a row below the mark comes with the conflict flag while the browser holds a newer version, a refused
  //   put of the copy keeps that newer version on the device (its counter 5), says nothing of a copy, sends no copy of
  //   the older content in its place, and leaves the flag on the server, at that sync and the next.
  // RED TODAY: the fallback copies the flagged row's own text (the version at 3) and clears the flag in the same push.
  // GREEN WITH: the copy is made from the version held; its source is dropped only on an applied answer for the copy's
  //   own put; no fallback copy and no flag clear while it is owed.
  it("a copy put the server refuses keeps the newer version on the device: nothing is said as copied, no copy of the older content is sent, and the flag stays", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([3, 5]);
    // The server refuses every put of another item than this one: the copy this browser would make. An account near its
    // storage limit gets the same answer honestly.
    g.server.rejectRow = (m) => (m.op === "put" && m.itemId !== x ? "quota_exceeded" : null);
    g.replay(x, 3, true);
    const before = g.server.tried.length;
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the flagged row is the item").toBe(passwordAt(3));
    expect(toldBy(g.bob).filter((t) => t.reason === OLDER_WON), "a copy the server refused is not said as made").toEqual([]);
    expect(g.copiesOf(x), "no copy is on the server").toEqual([]);
    expect(triedOtherPuts(g.server, x, before).filter((m) => g.openPut(m).login?.password === passwordAt(3)), "no copy of the older content is sent").toEqual([]);
    const source = await copySourceOf(g.bob.store, x);
    expect(source, "the newer version is still kept on the device").not.toBeNull();
    expect(counterIn(g.keyOf(source!.vaultId), source!.vaultId, source!.itemId, source!.formatVersion, source!.blob)).toBe(5);
    expect(triedPutsOf(g.server, x, before), "the flag is not cleared while the copy is owed").toEqual([]);
    expect(g.server.items.get(x)!.conflict).toBe(true);

    await g.bob.store.sync();
    expect(triedOtherPuts(g.server, x, before).filter((m) => g.openPut(m).login?.password === passwordAt(3)), "still no copy of the older content").toEqual([]);
    expect(triedPutsOf(g.server, x, before), "the flag still stays").toEqual([]);
    expect(await copySourceOf(g.bob.store, x), "the newer version is still kept").not.toBeNull();
    expect(toldBy(g.bob).filter((t) => t.reason === OLDER_WON)).toEqual([]);
  });

  // PROVES: while a copy put gets no answer, the newer version (5) stays kept and the flag stays on; an older version
  //   served meanwhile with no flag (3) is kept off without taking the flag off the held row or dropping the source; the
  //   page loaded again (the server answering by then) makes the copy from the newer version, says so once, and only
  //   then drops the source and clears the flag. Bob's browser keeps its offline copy on persistent storage.
  // RED TODAY: the fallback tries a copy of the flagged row's own text (the version at 2) with the flag's clear.
  // GREEN WITH: the copy source is kept at rest until the copy's own put is applied; keep-held keeps the held row's own
  //   flag; the older-won notice is raised only on the copy's applied answer.
  it("while a copy put gets no answer, an unflagged older version served meanwhile keeps the flag and the source; the copy made after a reload holds the newer version, is said once, and only then the source goes", async () => {
    await withPersistentStorage(async () => {
      const g = await checkRig();
      const x = await g.itemSeenAt([2, 3, 5]);
      const older = (m: Mutation) => [passwordAt(2), passwordAt(3)].includes(g.openPut(m).login?.password ?? "");
      g.server.noAnswerFor = (m) => m.op === "put" && m.itemId !== x;
      g.replay(x, 2, true);
      const before = g.server.tried.length;
      await g.bob.store.sync().catch(() => undefined);
      expect(passwordOf(g.bob, x), "the flagged row is the item").toBe(passwordAt(2));
      expect(toldBy(g.bob).filter((t) => t.reason === OLDER_WON), "nothing is said as copied before a copy is taken").toEqual([]);
      expect(g.copiesOf(x), "no copy is on the server").toEqual([]);
      expect(triedOtherPuts(g.server, x, before).filter(older), "no copy of the older content is tried").toEqual([]);
      const source = await copySourceOf(g.bob.store, x);
      expect(source, "the newer version is kept on the device").not.toBeNull();
      expect(counterIn(g.keyOf(source!.vaultId), source!.vaultId, source!.itemId, source!.formatVersion, source!.blob)).toBe(5);
      expect(triedPutsOf(g.server, x, before), "the flag is not cleared while the copy is owed").toEqual([]);

      const replayed = g.replay(x, 3);
      await g.bob.store.sync().catch(() => undefined);
      expect(passwordOf(g.bob, x), "an older version served with no flag is kept off").toBe(passwordAt(2));
      expect(g.bob.store.get(x)!.rev, "the held row goes under the delivered rev").toBe(replayed.rev);
      const heldAtRest = (await g.cache!.envelopes()).find((w) => w.itemId === x);
      expect(heldAtRest?.conflict, "and keeps its own flag in the offline copy").toBe(true);
      expect(g.counterOfRow(heldAtRest!), "with the envelope held").toBe(2);
      const still = await copySourceOf(g.bob.store, x);
      expect(still, "the source is not dropped because that version came with no flag").not.toBeNull();
      expect(counterIn(g.keyOf(still!.vaultId), still!.vaultId, still!.itemId, still!.formatVersion, still!.blob)).toBe(5);
      expect(toldBy(g.bob).filter((t) => t.reason === OLDER_WON), "nothing is said as copied yet").toEqual([]);
      expect(triedOtherPuts(g.server, x, before).filter(older), "still no copy of the older content").toEqual([]);

      g.server.noAnswerFor = null;
      const again = await g.reload();
      const copies = g.copiesOf(x);
      expect(copies, "the copy is made after the reload").toHaveLength(1);
      expect(g.openRow(copies[0]!).login?.password, "holding the newer version").toBe(passwordAt(5));
      expect(toldBy(again).filter((t) => t.reason === OLDER_WON), "said once the copy is taken").toHaveLength(1);
      expect(await copySourceOf(again.store, x), "the source goes once its copy is taken").toBeNull();
      expect(g.server.items.get(x)!.conflict, "and the flag is cleared").toBe(false);
      expect(passwordOf(again, x), "the flagged row stays the item").toBe(passwordAt(2));
      expect(triedOtherPuts(g.server, x, before).filter(older), "no copy of the older content, ever").toEqual([]);
      await again.store.sync();
      expect(toldBy(again).filter((t) => t.reason === OLDER_WON), "said once").toHaveLength(1);
    });
  });

  // ==== a row that does not open ====

  // PROVES: a row that does not open (an envelope sealed for another item, served as this item's row) never replaces
  //   the version held under a live mark: it stays the item, the offline copy keeps its envelope, the page loaded again
  //   shows it and nothing unjudged, and a genuine newer version served later is taken.
  // RED TODAY: the row is taken as unreadable: the version held goes from the list and from rest.
  // GREEN WITH: a live row that cannot be opened, for an item held openable under a live mark, is parked unjudged and
  //   the envelope held is kept.
  it("a row that does not open never replaces the version held under a live mark: that version stays shown, at rest too, and after a reload nothing unjudged is shown", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([3, 5]);
    g.serveRaw(x, sealWithCounter(g.keyOf(g.shared), g.shared, crypto.randomUUID(), itemAt(9), "9"));
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the version held stays the item").toBe(passwordAt(5));
    const atRest = (await g.cache!.envelopes()).find((w) => w.itemId === x);
    expect(atRest, "the offline copy keeps a row of the item").toBeDefined();
    expect(g.counterOfRow(atRest!), "the envelope held").toBe(5);
    const again = await g.reload();
    expect(passwordOf(again, x), "the page loaded again shows the version held, never a row it could not judge").toBe(passwordAt(5));
    g.peerWrites(x, itemAt(6), 6);
    await again.store.sync();
    expect(passwordOf(again, x), "a genuine newer version is taken").toBe(passwordAt(6));
  });

  // ==== a stored mark that does not read ====

  // PROVES: a mark stored at rest that does not read ("+5") counts as the counter of the version held (5): a version
  //   below it is kept off and said, one above it is taken, and the stored value is never written over while it does not
  //   read.
  // RED TODAY: no mark is read or kept: the version at 3 served again is taken.
  // GREEN WITH: an unreadable stored mark is read as the held version's counter and left as it is.
  it("a stored mark that does not read is read as the counter of the version held: below it kept off and said, above it taken, and the stored value never written over", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([3, 5]);
    await putKvAt(BOB, markRowKey(x), "+5");
    const again = await g.reload();
    expect(passwordOf(again, x), "rig: the page loaded again shows the version held").toBe(passwordAt(5));
    g.replay(x, 3);
    await again.store.sync();
    expect(passwordOf(again, x), "a version below the one held is kept off").toBe(passwordAt(5));
    expect(toldBy(again), "and said").toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
    expect(await kvValueAt(BOB, markRowKey(x)), "the stored value is left as it is").toBe("+5");
    g.peerWrites(x, itemAt(6), 6);
    await again.store.sync();
    expect(passwordOf(again, x), "a version above the one held is taken").toBe(passwordAt(6));
    expect(await kvValueAt(BOB, markRowKey(x)), "never written over while it does not read").toBe("+5");
  });

  // PROVES: a mark stored at rest that does not read ("5:x") for an item with no version held sets the row served aside
  //   (never listed or opened) and says so: it is never taken as a first sight; the stored value stays.
  // RED TODAY: no mark is read: the row is taken as a first sight and listed.
  // GREEN WITH: an unreadable stored mark with nothing held is not "no mark": the row is set aside.
  it("a stored mark that does not read, with no version held, sets the row served aside and says so: it is never taken as a first sight", async () => {
    const g = await checkRig();
    const y = crypto.randomUUID();
    await putKvAt(BOB, markRowKey(y), "5:x");
    const again = await g.reload();
    g.peerWrites(y, itemAt(7), 7);
    await again.store.sync();
    expect(lists(again, y), "never taken as a first sight: not listed").toBe(false);
    expect(readable(again).openItem(y), "nor opened for any use").toBeUndefined();
    expect(toldBy(again).map((t) => ({ ...t, itemName: null })), "and said, as a row set aside is (its name is not pinned here)").toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: null }]);
    expect(await kvValueAt(BOB, markRowKey(y)), "the stored value is left as it is").toBe("5:x");
  });

  // ==== when the mark rises; a row at a lower rev ====

  // PROVES: the mark rises from the counter of a put the server took (4) even when the sync after it gets no answer, so
  //   the version from before that put (3), served again under a new rev, is kept off and said.
  // RED TODAY: no mark is kept.
  // GREEN WITH: a put answered as applied raises the mark to its own counter at once.
  it("the mark rises from a put the server took, with no pull after it, so the version from before that put, served again, is kept off and said", async () => {
    const g = await checkRig();
    const x = await g.itemSeenAt([3]);
    // The sync that follows the push of this edit gets no answer, once.
    let armed = false;
    g.server.beforePush = async () => {
      armed = true;
    };
    g.server.tamper = (r, _since, userId) => {
      if (armed && userId === BOB) {
        armed = false;
        throw new TypeError("Failed to fetch");
      }
      return r;
    };
    await edit(g.bob, x, (d) => withPassword(d, FIRST_PASSWORD));
    g.server.beforePush = null;
    g.server.tamper = null;
    expect(g.openRow(g.server.items.get(x)!).login?.password, "rig: the server took the edit").toBe(FIRST_PASSWORD);
    expect(armed, "rig: the sync after its push got no answer").toBe(false);
    expect(markOf(g.bob.store, x), "the mark rises from the put the server took").toEqual({ v: 4, deleted: false });
    g.replay(x, 3);
    await g.bob.store.sync();
    expect(passwordOf(g.bob, x), "the version from before the edit, served again, is kept off").toBe(FIRST_PASSWORD);
    expect(toldBy(g.bob), "and said").toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
  });

  // PROVES: after a 410, a whole list from an older copy of the server's database serves the item's row at 3 under its
  //   old, lower rev: the held row keeps its own higher rev and the newer version, and the row is said, as a row whose
  //   rev differs from the held one.
  // RED TODAY: the resync takes the row: the version at 3 under the lower rev.
  // GREEN WITH: keep-held never moves the held row to a lower rev, and the notice counts any row whose rev differs.
  it("an older list after a resync, serving a row at a lower rev, never moves the held row to that rev, and is said", async () => {
    const g = await checkRig();
    const x = crypto.randomUUID();
    const r3 = g.peerWrites(x, itemAt(3), 3);
    await g.bob.store.sync();
    const r5 = g.peerWrites(x, itemAt(5), 5);
    await g.bob.store.sync();
    g.server.forgetHistory();
    g.server.tamper = (r, since) => (since === 0 ? { ...r, items: r.items.map((i) => (i.itemId === x ? { ...r3 } : i)) } : r);
    const syncs = g.server.syncs;
    await g.bob.store.sync();
    g.server.tamper = null;
    expect(g.server.syncs - syncs, "rig: the server answered 410, then the browser pulled the whole list").toBeGreaterThanOrEqual(2);
    expect(g.bob.store.get(x)!.rev, "the held row keeps its higher rev").toBe(r5.rev);
    expect(passwordOf(g.bob, x), "and the newer version").toBe(passwordAt(5));
    expect(g.counterHeld(g.bob, x)).toBe(5);
    expect(toldBy(g.bob), "a row at a lower rev is said too").toEqual([{ vaultId: g.shared, reason: OLDER, count: 1, itemName: "Router" }]);
  });

  // ==== the rig's own additions ====

  // PROVES: the failures this file adds to the fake server do what the rows above rely on, and nothing more: the
  //   versions route serves what the server keeps until told to fail; a push given no answer reaches nothing (an
  //   offline save waits); a row written at rest reads back as it was written.
  // RED TODAY: none: a control of the rig, green today.
  // GREEN WITH: green as it is; it reads nothing the change adds.
  it("rig: the versions route serves what the server keeps and fails while told to; a push given no answer stores nothing; a row written at rest reads back as written", async () => {
    await withPersistentStorage(async () => {
      const g = await checkRig();
      const x = await g.itemSeenAt([3, 5]);
      expect((await g.bob.store.itemVersions(x, g.shared)).map((v) => v.rev), "the versions served are the ones kept").toEqual(g.server.versions.get(x)!.map((v) => v.rev));
      g.server.versionsFail = "no-answer";
      await expect(g.bob.store.itemVersions(x, g.shared), "no answer").rejects.toBeInstanceOf(TypeError);
      g.server.versionsFail = "fault";
      await expect(g.bob.store.itemVersions(x, g.shared), "a fault").rejects.toBeInstanceOf(ApiError);
      g.server.versionsFail = null;
      expect(g.server.versionsAsked).toBe(3);
      g.server.noAnswerFor = (m) => m.itemId === x;
      const sent = g.server.sent.length;
      await edit(g.bob, x, (d) => withPassword(d, FIRST_PASSWORD));
      expect(g.server.sent.length, "a push given no answer reaches nothing").toBe(sent);
      expect(triedPutsOf(g.server, x).length, "it is counted as tried").toBeGreaterThan(0);
      expect(g.bob.store.hasPendingSync(x), "and the save waits on the device, as an offline save does").toBe(true);
      g.server.noAnswerFor = null;
      await putKvAt(BOB, "a row of the rig", { any: "value" });
      expect(await kvValueAt(BOB, "a row of the rig")).toEqual({ any: "value" });
    });
  });
});
