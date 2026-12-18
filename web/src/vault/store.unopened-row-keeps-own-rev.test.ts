/*
 * A served row that does not open here, parked beside the version this browser holds, never lends that version its
 * revision. The version held stays the item at its own revision, as the engine keeps it, so a write from it goes from a
 * base the server knows is stale, and the server's own rules keep the row this browser never opened: an edit is stored
 * flagged, with that row in the item's history, and a delete is refused.
 */
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { freshDb } from "./fakesyncserver.testkit";
import { itemAt, passwordAt, passwordOf, withPassword } from "./itemcounter.testkit";
import { REFUSED_DELETE_KIND, refused, said } from "./deleteDuringSyncSeam";
import { copies, deleteRig, type DeleteRig, editLeavingItsSave, putsSince, replaceRow, rowLine, rowThatDoesNotOpen, syncs } from "./deleteduringsync.testkit";

const OWN_EDIT = "the password Bob wrote";
const QUIET = 4;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});
afterEach(() => {
  vi.restoreAllMocks();
});

/**
 * Bob holds version 5 of a new item, which opens on his page. A co-writer's version 6 then becomes the item's live row,
 * made not to open on Bob's page, and Bob's page syncs: it parks that row and keeps version 5 shown. Answers the item,
 * the server's row of version 5 and the served row of version 6.
 */
async function fiveHeldOverSixUnopened(g: DeleteRig) {
  const x = await g.itemSeenAt([3, 5]);
  const five = g.server.items.get(x);
  if (five === undefined) throw new Error("rig: the item is on the server");
  expect(g.openRow(five).login?.password, "rig: the server's live row is version 5").toBe(passwordAt(5));
  const six = replaceRow(g, x, rowThatDoesNotOpen(g.shared, x, itemAt(6), 6), false);
  await syncs(g.bob, QUIET);
  expect(passwordOf(g.bob, x), "rig: Bob's page keeps version 5 shown in place of the row it could not open").toBe(passwordAt(5));
  return { x, five, six };
}

/** Each write of [itemId] the server answered from index [from] of its log on: its outcome and its base revision. */
function writesSince(g: DeleteRig, itemId: string, from: number): { status: string; base: number }[] {
  return g.server.answered.slice(from).filter((a) => a.m.itemId === itemId).map((a) => ({ status: a.status, base: a.m.baseItemRev }));
}

/*
 * PROVES: an edit over a row that did not open here. Bob's page keeps version 5 shown in place of the co-writer's
 * version 6, which it could not open, and Bob edits the item. The put goes from version 5's revision, a base the server
 * knows is stale, so the server stores the edit flagged and keeps version 6 in the item's history. Bob's edit is the live
 * content, and Bob's page makes no copy of version 6 and says nothing of it: a displaced version that does not open here
 * makes nothing and says nothing.
 * RED TODAY: the version held is kept under the served row's revision, so the put goes from version 6's revision and the
 * server stores it with no flag. "The put goes from version 5's revision" fails.
 */
it("an edit over a served row that did not open goes from the version held's own revision, and the server keeps that row in the history", async () => {
  const g = await deleteRig();
  const { x, five, six } = await fiveHeldOverSixUnopened(g);
  const warned = vi.spyOn(console, "warn");
  const from = g.server.answered.length;
  const saved = await editLeavingItsSave(g.bob, x, (d) => withPassword(d, OWN_EDIT));
  await syncs(g.bob, QUIET);

  const why = "a write from the version held goes from its own revision";
  const puts = putsSince(g, x, from);
  const answered = JSON.stringify(puts.map((a) => `${a.status} from rev ${a.m.baseItemRev}`));
  expect(puts.map((a) => a.m.baseItemRev), `the put goes from version 5's revision (${why}); answered ${answered}, save ${String(saved)}`).toEqual([five.rev]);
  expect(rowLine(g, x), `the server stores the edit flagged, as the live content (${why})`).toBe(`live at rev ${g.server.items.get(x)?.rev}, flagged, ${OWN_EDIT}`);
  const kept = (g.server.versions.get(x) ?? []).filter((v) => v.rev === six.rev && v.blob === six.blob);
  expect(kept.length, `version 6 is kept in the item's history (${why})`).toBe(1);
  expect(copies(g, x), `no copy of version 6 is made (${why})`).toEqual([]);
  expect(said(g.bob.store), `nothing is said of version 6 (${why})`).toEqual([]);
  const copyWarnings = warned.mock.calls.map((c) => String(c[0])).filter((w) => w.includes("conflict copy"));
  expect(copyWarnings, `no conflict copy of version 6 fails to be made (${why})`).toEqual([]);
  expect(passwordOf(g.bob, x), `Bob's page shows Bob's edit (${why})`).toBe(OWN_EDIT);
});

/*
 * PROVES: a delete over a row that did not open here. As above, Bob's page keeps version 5 shown in place of the
 * co-writer's version 6, and Bob deletes the item. The delete goes from version 5's revision, a base the server knows is
 * stale, so the server refuses it: the item stays live there with version 6, Bob's page says once that the delete was
 * refused, and it shows version 5 again at its own revision, as the version held before the delete (as core keeps it).
 * RED TODAY: the delete goes from version 6's revision, which the server takes as current, so the item is deleted on the
 * server with a version Bob's page never opened. "The delete goes from version 5's revision" fails.
 */
it("a delete over a served row that did not open goes from the version held's own revision, and the server refuses it", async () => {
  const g = await deleteRig();
  const { x, five, six } = await fiveHeldOverSixUnopened(g);
  const from = g.server.answered.length;
  const removed = await g.bob.store.remove(x).catch((e: unknown) => e);
  await syncs(g.bob, QUIET);

  const why = "a write from the version held goes from its own revision";
  const writes = writesSince(g, x, from);
  expect(writes.map((w) => w.base), `the delete goes from version 5's revision (${why}); answered ${JSON.stringify(writes)}, remove ${String(removed)}`).toEqual([five.rev]);
  expect(writes.map((w) => w.status), `the server refuses it (${why})`).not.toContain("applied");
  expect(rowLine(g, x), `the item stays live on the server with version 6 (${why})`).toBe(`live at rev ${six.rev}, (does not open)`);
  expect(said(g.bob.store), `Bob's page says once that the delete was refused, and nothing else (${why})`).toEqual([REFUSED_DELETE_KIND]);
  expect(refused(g.bob.store), `one notice of a refused delete, in the shared vault, counting one (${why})`).toEqual([{ vaultId: g.shared, count: 1 }]);
  expect(passwordOf(g.bob, x), `Bob's page shows version 5 again, the version held before the delete (${why})`).toBe(passwordAt(5));
  expect(g.bob.store.get(x)?.rev, `at version 5's own revision (${why})`).toBe(five.rev);
});
