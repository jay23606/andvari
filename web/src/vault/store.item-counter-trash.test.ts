import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { SyncResponse } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { BOB, freshDb } from "./fakesyncserver.testkit";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER } from "./itemcounter";
import { markOf } from "./itemCounterSeam";
import { counterRig, edit, lists, passwordAt, passwordOf, readable, toldBy, withPassword } from "./itemcounter.testkit";

/**
 * The trash rule of the per-item counter on the web. A deleted item that a server serves live again at or below this
 * browser's mark stays deleted here; the server's own list of deleted items leaves it out (the server holds a live row
 * of it), yet it is in this browser's trash, and restoring it there is an ordinary edit of that live row, from its rev,
 * sealed one above the mark, never the server's trash route (which refuses a live row).
 */
describe("the per-item counter's trash rule in the web store", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  it("an item kept deleted is in this browser's trash, and restoring it there is an edit of the live row sealed one above its mark", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.peerDeletes(x);
    await g.bob.store.sync();
    const revivedRev = g.replay(x, 5).rev;
    await g.bob.store.sync();
    expect(lists(g.bob, x), "rig: the revival is kept deleted").toBe(false);
    expect(markOf(g.bob.store, x), "rig: the mark stands deleted").toEqual({ v: 5, deleted: true });

    const entry = (await g.bob.store.deletedItems()).find((t) => t.itemId === x);
    expect(entry, "the item is in this browser's trash, although the server's list leaves it out").toBeDefined();
    expect(entry!.vaultId).toBe(g.shared);
    expect(entry!.doc?.name, "named from the live row it kept deleted").toBe("Router");
    const doc = readable(g.bob).deletedItemDoc(x, g.shared);
    expect(doc?.login?.password, "the trash's version is the one it kept deleted").toBe(passwordAt(5));

    const before = g.server.sent.length;
    await g.bob.store.restoreDeleted(x, g.shared, doc!);
    const puts = g.server.sent.slice(before).filter((m) => m.op === "put" && m.itemId === x);
    expect(puts, "the restore is one put of the item").toHaveLength(1);
    expect(puts[0]!.baseItemRev, "from the rev of the live row kept deleted").toBe(revivedRev);
    expect(g.counterOfPut(puts[0]!), "sealed one above the mark").toBe(6);
    expect(g.server.items.get(x)!.deleted, "the server holds it live").toBe(false);
    expect(passwordOf(g.bob, x), "the item is back, with the version from the trash").toBe(passwordAt(5));
    expect(markOf(g.bob.store, x), "the put taken lifts its standing as deleted").toEqual({ v: 6, deleted: false });
    expect((await g.bob.store.deletedItems()).some((t) => t.itemId === x), "and it is no longer in the trash").toBe(false);
  });

  it("\"Delete forever\" on an item kept deleted forgets it in this browser's trash and sends nothing: the server's purge refuses a live row", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    g.peerDeletes(x);
    await g.bob.store.sync();
    const revivedRev = g.replay(x, 5).rev;
    await g.bob.store.sync();
    expect((await g.bob.store.deletedItems()).some((t) => t.itemId === x), "rig: the revival kept deleted is in the trash").toBe(true);
    const told = toldBy(g.bob).length;
    expect(told, "rig: the person was told").toBeGreaterThan(0);
    const writes = g.server.writes.length;
    const sent = g.server.sent.length;

    await g.bob.store.purgeDeleted(x, g.shared);
    expect(g.server.writes.slice(writes), "nothing is sent: no purge").toEqual([]);
    expect(g.server.sent.length, "and no change of the item").toBe(sent);
    expect(g.server.items.get(x), "the server still holds its live row").toMatchObject({ rev: revivedRev, deleted: false });
    expect((await g.bob.store.deletedItems()).some((t) => t.itemId === x), "the entry is gone from this browser's trash").toBe(false);
    expect(readable(g.bob).deletedItemDoc(x, g.shared), "with the version it kept").toBeNull();

    await g.bob.store.sync();
    expect(lists(g.bob, x), "the same row served again is still kept off").toBe(false);
    expect(markOf(g.bob.store, x), "the mark stays deleted").toEqual({ v: 5, deleted: true });
    expect((await g.bob.store.deletedItems()).some((t) => t.itemId === x), "and does not come back to the trash").toBe(false);
    expect(toldBy(g.bob).length, "nor is the person told again").toBe(told);

    const again = await g.reload();
    await again.store.sync();
    expect(lists(again, x), "after a reload, still kept off").toBe(false);
    expect((await again.store.deletedItems()).some((t) => t.itemId === x), "still out of the trash").toBe(false);
    expect(toldBy(again), "and nothing is told").toEqual([]);
  });
});

/**
 * The marks at rest. A mark that the next load cannot rebuild from what the offline copy holds, above all the one a put
 * the server took raises, is kept at rest in the same step: the pull after it may bring nothing new, and such a pull
 * commits nothing, so a closed tab would otherwise let the version from before the put be taken as new.
 */
describe("the per-item counter's marks at rest in the web store", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    freshDb();
  });

  it("a put the server took: after a pull that brings nothing new and a reload, the version from before the put served again is kept off and told", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const before = g.server.rev;
    // From here the server answers this browser's pulls with nothing new, at the counter it had before the put.
    g.server.tamper = (r, _since, userId) => (userId !== BOB ? r : ({ ...r, rev: Math.min(r.rev, before), full: false, vaults: [], grants: [], items: [], removedGrants: [] } as SyncResponse));
    await edit(g.bob, x, (d) => withPassword(d, "mine"));
    const puts = g.putsOf(x);
    expect(puts, "rig: the edit is one put").toHaveLength(1);
    expect(g.counterOfPut(puts[0]!), "rig: sealed one above the mark").toBe(6);
    expect(g.server.items.get(x)!.rev, "rig: the server took it").toBeGreaterThan(before);
    await g.bob.store.sync();
    expect(markOf(g.bob.store, x), "rig: the put raised the mark").toEqual({ v: 6, deleted: false });

    g.server.tamper = null;
    g.replay(x, 5); // before the page loads again, so its first pull serves it
    const again = await g.reload();
    await again.store.sync();
    expect(markOf(again.store, x), "the mark the put raised was kept at rest").toEqual({ v: 6, deleted: false });
    expect(toldBy(again).map((t) => t.reason), "the version from before the put is kept off, and the person is told").toEqual([ITEM_REPLAY_OLDER]);
  });

  it("a delete the server took: after a pull that brings nothing new and a reload, the version from before the delete served again as live is kept off and told", async () => {
    const g = await counterRig();
    const x = await g.itemSeenAt([3, 5]);
    const before = g.server.rev;
    // From here the server answers this browser's pulls with nothing new, at the counter it had before the delete.
    g.server.tamper = (r, _since, userId) => (userId !== BOB ? r : ({ ...r, rev: Math.min(r.rev, before), full: false, vaults: [], grants: [], items: [], removedGrants: [] } as SyncResponse));
    await g.bob.store.remove(x);
    expect(g.server.items.get(x)!.deleted, "rig: the server took the delete").toBe(true);
    await g.bob.store.sync();
    expect(markOf(g.bob.store, x), "rig: the delete made the mark stand deleted").toEqual({ v: 5, deleted: true });

    g.server.tamper = null;
    g.replay(x, 5); // before the page loads again, so its first pull serves it
    const again = await g.reload();
    await again.store.sync();
    expect(lists(again, x), "the version from before the delete is kept off").toBe(false);
    expect(markOf(again.store, x), "the mark the delete made was kept at rest").toEqual({ v: 5, deleted: true });
    expect(toldBy(again).map((t) => t.reason), "and the person is told").toEqual([ITEM_REPLAY_DELETED]);
  });
});
