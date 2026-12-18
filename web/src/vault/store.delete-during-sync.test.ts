// A delete the person makes while a sync writes on its own, and two writers clearing one conflict flag at the same time,
// in the web store. The rules are those of the core engines' twins (DeleteDuringSyncItemEngineTest and
// SyncEngineDeleteDuringSyncTest):
// 1. No write the sync makes on its own (a flag clear, or any other) goes over an item this browser holds as deleted, or
//    has a delete queued or taken for since that write was planned: the flag is dropped, the delete stands, and a copy
//    of a newer version still owed goes by its own job, made once and said once. Where a clear sent before this browser
//    knew of a deletion is answered with that deletion, the delete stands again, and nothing is said.
// 2. A delete the server refuses because the item changed elsewhere first is said once, and the item shows as it stands
//    on the server; a delete beaten only by the same content written again is sent again and stands, and nothing is said.
// 3. A delete waiting here goes before any clear of the same item, and no clear goes after it.
// 4. A second clear of the same flag makes no further copy of the older text. The writer whose clear was answered with a
//    conflict compares the version it displaced with what its own clear carried, apart from the seal, the item counter
//    and a shared vault's log head: equal, it clears again at once, makes no copy and says nothing. Another writer that
//    meets a flagged row whose document equals the version it displaced makes no copy, says nothing, and clears it only
//    on its second sync that sees the same flagged revision.
// Each test plays a server that grades as the real one does (deleteduringsync.testkit.ts GradingServer) against real
// stores. The web clear reads the item's versions for its seal after it is planned and before it is sent, and the store
// does not wait for a running sync before a delete: a hold at that read is the window. Every assertion reads the
// server's rows, the changes it was sent, or a page's notices.
// The later scenes add: a served row that does not open here (the kit's rowThatDoesNotOpen and replaceRow); a vault key
// that stops working inside a pull (the seam's keyStopsWorking); a delete made after the clear's request left, each push
// held before it is graded until the test releases it (holdingRig, HoldingServer.pauseAtPushOf); and an editor's save
// from an older opened revision (saveFromAnOlderOpen). putsFromBelow reads the puts that went from below a revision.
// Change an assertion only with a written security review.
import { beforeAll, beforeEach, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, type Browser, freshDb, listed } from "./fakesyncserver.testkit";
import { edit, itemAt, lists, passwordAt, passwordOf, withPassword } from "./itemcounter.testkit";
import { withPersistentStorage } from "./itemcountercheck.testkit";
import { KIND, OLDER_WON } from "./itemCounterSeam";
import { REFUSED_DELETE_KIND, keyStopsWorking, refused, said } from "./deleteDuringSyncSeam";
import { copies, deleteRig, type DeleteRig, editLeavingItsSave, putsSince, reflag, rowLine, secondPage, syncs, waitFor } from "./deleteduringsync.testkit";
import { holdingRig, putsFromBelow, replaceRow, rowThatDoesNotOpen, saveFromAnOlderOpen } from "./deleteduringsync.testkit";

const OLDER_WON_LINE = `${KIND}/${OLDER_WON}`;
const OWN_EDIT = "the password Bob wrote";
const OTHER_EDIT = "the other item's new password";
const QUIET = 4;
const ROUNDS = 6;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});

/** Bob holds version 5 of a new item; the server writes its archived version 3 back as the live row, with the flag. */
async function olderFlaggedOverHeld5(g: DeleteRig): Promise<string> {
  const x = await g.itemSeenAt([2, 3, 5]);
  expect(passwordOf(g.bob, x), "rig: Bob holds version 5").toBe(passwordAt(5));
  g.replay(x, 3, true);
  return x;
}

/** Whether [p] settles within [ms] milliseconds. */
async function within(p: Promise<unknown>, ms: number): Promise<boolean> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<boolean>((r) => (timer = setTimeout(() => r(false), ms)));
  const done = await Promise.race([p.then(() => true), late]);
  clearTimeout(timer);
  return done;
}

/** The older-won lines said over [pages] (each notice once, by its id), and every other line said on them. */
function linesOverPages(pages: Browser[]): { olderWon: number; others: string[] } {
  const ids = new Set<string>();
  const others: string[] = [];
  for (const p of pages) {
    for (const n of p.store.notices()) {
      if (n.kind === KIND && n.reason === OLDER_WON) ids.add(n.id);
      else others.push(n.kind === KIND ? `${n.kind}/${n.reason ?? ""}` : n.kind);
    }
  }
  return { olderWon: ids.size, others };
}

// ==== rule 1 and 3: a delete while the sync writes on its own ====

/*
 * PROVES: the pull road, a delete queued here. Bob holds version 5 and the server serves version 3 flagged. Bob's pull
 * makes the copy of version 5 and plans the flag's clear; while it reads the item's versions for that clear, Bob deletes
 * the item and the delete gets no answer (it waits in his offline copy). After the syncs the item stays deleted on the
 * server and out of Bob's list, no put of the item reaches the server after the delete, exactly one copy holds version 5,
 * and the only line said is the older-won line, once.
 * RED TODAY: the clear goes after the delete was queued (its check for a waiting change of the item ran before), moves
 * the item's revision, and the queued delete is then refused and dropped without a word. "The item stays deleted on the
 * server" fails: the server holds the item live with version 3.
 */
it("pull road: a delete queued here between the clear's plan and its send stays deleted, and no clear follows it", async () => {
  await withPersistentStorage(async () => {
    const g = await deleteRig();
    const x = await olderFlaggedOverHeld5(g);
    const pause = g.server.pauseAtVersionsOf(x);
    const pulling = g.bob.store.sync().catch((e: unknown) => e);
    await pause.reached;
    const from = g.server.answered.length;
    g.server.noAnswerFor = (m) => m.op === "delete" && m.itemId === x;
    await g.bob.store.remove(x).catch((e: unknown) => e);
    expect(lists(g.bob, x), "rig: the delete waits in Bob's offline copy").toBe(false);
    g.server.noAnswerFor = null;
    pause.release();
    await pulling;
    await syncs(g.bob, QUIET);

    const why = "a delete queued here while the sync's clear was on its way";
    expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
    expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
    expect(putsSince(g, x, from).map((a) => a.status), `no write of the sync lands on the item after the delete (${why})`).toEqual([]);
    expect(copies(g, x), `exactly one copy, of the newer version (${why})`).toEqual([passwordAt(5)]);
    expect(said(g.bob.store), `the older-won line is said once, and nothing else is said (${why})`).toEqual([OLDER_WON_LINE]);
  });
});

/*
 * PROVES: the pull road, a delete taken here: as above, but the server takes Bob's delete while the sync's clear is on
 * its way. The same end: deleted on the server and out of the list, no put of the item after the delete, one copy of
 * version 5, and only the older-won line, once.
 * RED TODAY: the clear goes over the deletion and the server brings the item back live with version 3. "The item stays
 * deleted on the server" fails.
 */
it("pull road: a delete taken here between the clear's plan and its send stays deleted, and no clear follows it", async () => {
  const g = await deleteRig();
  const x = await olderFlaggedOverHeld5(g);
  const pause = g.server.pauseAtVersionsOf(x);
  const pulling = g.bob.store.sync().catch((e: unknown) => e);
  await pause.reached;
  const from = g.server.answered.length;
  const removing = g.bob.store.remove(x).catch((e: unknown) => e);
  await waitFor(() => g.server.items.get(x)?.deleted === true, "the server took the delete");
  pause.release();
  await pulling;
  await removing;
  await syncs(g.bob, QUIET);

  const why = "a delete taken here while the sync's clear was on its way";
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(putsSince(g, x, from).map((a) => a.status), `no write of the sync lands on the item after the delete (${why})`).toEqual([]);
  expect(copies(g, x), `exactly one copy, of the newer version (${why})`).toEqual([passwordAt(5)]);
  expect(said(g.bob.store), `the older-won line is said once, and nothing else is said (${why})`).toEqual([OLDER_WON_LINE]);
});

/*
 * PROVES: the pull road, a deletion made elsewhere while the sync's clear is on its way. The clear is answered with the
 * deletion (it brings the item back) and the delete stands again: after the syncs the item is deleted on the server and
 * out of Bob's list, one copy of version 5, the older-won line once, and nothing else is said.
 * RED TODAY: the clear brings the item back live with version 3 and Bob keeps it. "The item stays deleted on the server"
 * fails.
 */
it("pull road: a deletion made elsewhere between the clear's plan and its send stands, and nothing is said", async () => {
  const g = await deleteRig();
  const x = await olderFlaggedOverHeld5(g);
  let deleted = false;
  g.server.atVersionsOf(x, () => {
    g.peerDeletes(x);
    deleted = true;
  });
  await syncs(g.bob, QUIET);

  const why = "a deletion made elsewhere while the sync's clear was on its way";
  expect(deleted, "rig: the item was deleted elsewhere while Bob sealed his clear").toBe(true);
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(copies(g, x), `exactly one copy, of the newer version (${why})`).toEqual([passwordAt(5)]);
  expect(said(g.bob.store), `the older-won line is said once, and nothing else is said (${why})`).toEqual([OLDER_WON_LINE]);
});

/*
 * PROVES: the push-answer road. Bob's own edit of version 4 reaches the server after a co-writer's version 5: the server
 * keeps the edit flagged and hands back version 5, which Bob copies. While the flag's clear is on its way, the server
 * takes Bob's delete of the item. After the syncs the item stays deleted, no put of the item reaches the server after the
 * delete, version 5 is copied once, and nothing is said.
 * RED TODAY: the clear goes over the deletion and brings the item back live with Bob's edit. "The item stays deleted on
 * the server" fails.
 */
it("push-answer road: a delete taken here while the flag's clear is on its way stays deleted", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([4]);
  g.peerWrites(x, itemAt(5), 5);
  const pause = g.server.pauseAtVersionsOf(x);
  const saving = editLeavingItsSave(g.bob, x, (d) => withPassword(d, OWN_EDIT));
  // The clear is planned at the pull after the save: the save's own, or the next sync's.
  let pulling: Promise<unknown> = Promise.resolve(undefined);
  if (!(await within(pause.reached, 3000))) {
    await saving;
    pulling = g.bob.store.sync().catch((e: unknown) => e);
  }
  expect(await within(pause.reached, 5000), "rig: Bob planned the flag's clear").toBe(true);
  const from = g.server.answered.length;
  const removing = g.bob.store.remove(x).catch((e: unknown) => e);
  await waitFor(() => g.server.items.get(x)?.deleted === true, "the server took the delete");
  pause.release();
  await saving;
  await pulling;
  await removing;
  await syncs(g.bob, QUIET);

  const why = "a delete taken here while the push answer's clear was on its way";
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(putsSince(g, x, from).map((a) => a.status), `no write of the sync lands on the item after the delete (${why})`).toEqual([]);
  expect(copies(g, x), `version 5 is copied once (${why})`).toEqual([passwordAt(5)]);
  expect(said(g.bob.store), `nothing is said (${why})`).toEqual([]);
});

/*
 * PROVES: the held copy's road. Bob holds version 5 and pulls version 3 flagged; the copy's put is stored and its answer
 * lost, so the copy is still owed when Bob deletes the item. After the syncs the item stays deleted, no put of the item
 * reaches the server after the delete, the copy of version 5 is on the server once, and the older-won line is said once.
 * TODAY: green (the owed copy goes by its own job, and a deleted item has no flagged row left to clear); it must stay
 * green.
 */
it("held copy's road: a delete made while the copy is still owed stays deleted, and the copy goes once", async () => {
  const g = await deleteRig();
  const x = await olderFlaggedOverHeld5(g);
  g.server.loseAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0;
  await g.bob.store.sync().catch((e: unknown) => e);
  expect(g.server.lost, "rig: the copy's put was stored and its answer lost").toBe(true);
  const from = g.server.answered.length;
  await g.bob.store.remove(x).catch((e: unknown) => e);
  await syncs(g.bob, QUIET);

  const why = "a delete made while the held copy was still owed";
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(putsSince(g, x, from).map((a) => a.status), `no write of the sync lands on the item after the delete (${why})`).toEqual([]);
  expect(copies(g, x), `exactly one copy, of the newer version (${why})`).toEqual([passwordAt(5)]);
  expect(said(g.bob.store), `the older-won line is said once, and nothing else is said (${why})`).toEqual([OLDER_WON_LINE]);
});

// ==== rule 2 ====

/*
 * PROVES: a delete the server refuses because a real edit landed first. Bob holds version 4; a co-writer's version 5
 * lands; offline, Bob edits another item and deletes this one; back online he syncs. The server refuses the delete and
 * keeps the item. Bob is told once, in the item's vault (a notice of the kind the seam names), the item shows as it
 * stands on the server (version 5), the other item's edit still lands, and nothing else is said.
 * RED TODAY: the refused delete is dropped without a word. "A delete the server refused is said once" fails.
 */
it("a delete the server refuses because a real edit landed first is said once, and the item shows the edit", async () => {
  await withPersistentStorage(async () => {
    const g = await deleteRig();
    const x = await g.itemSeenAt([4]);
    const y = await g.itemSeenAt([1], { name: "Another login" });
    g.peerWrites(x, itemAt(5), 5);
    g.server.noAnswerFor = () => true;
    expect(await editLeavingItsSave(g.bob, y, (d) => withPassword(d, OTHER_EDIT)), "rig: Bob's edit of the other login was taken and queued offline").toBeUndefined();
    await g.bob.store.remove(x).catch((e: unknown) => e);
    g.server.noAnswerFor = null;
    await syncs(g.bob, QUIET);

    const why = "a delete refused because a real edit landed first";
    expect(g.server.items.get(x)?.deleted, "rig: the server kept the item").toBe(false);
    const r = refused(g.bob.store);
    expect(r.length, `a delete the server refused is said once (${why}); Bob said ${JSON.stringify(said(g.bob.store))}`).toBe(1);
    expect(r[0]?.vaultId, `in the item's vault (${why})`).toBe(g.shared);
    expect(r[0]?.count === null || r[0]?.count === 1, `about one delete (${why})`).toBe(true);
    expect(passwordOf(g.bob, x), `the item shows as it stands on the server (${why})`).toBe(passwordAt(5));
    expect(g.openRow(g.server.items.get(y)!).login?.password, `nothing else is dropped: the other item's edit lands (${why})`).toBe(OTHER_EDIT);
    expect(said(g.bob.store), `nothing else is said (${why})`).toEqual([REFUSED_DELETE_KIND]);
  });
});

/*
 * PROVES: a delete beaten only by a clean-up: between Bob's view of the item (version 4) and his delete, another writer
 * wrote the same document again at a new counter (as a flag's clear writes it). The delete is sent again from the
 * current revision and stands: deleted on the server and out of Bob's list, no copy, nothing said.
 * RED TODAY: the delete answered with a conflict is dropped and the item comes back at the next pull. "The item stays
 * deleted on the server" fails.
 */
it("a delete beaten only by the same content written again is sent again, and stands with nothing said", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([4]);
  g.peerWrites(x, itemAt(4), 5);
  await g.bob.store.remove(x).catch((e: unknown) => e);
  await syncs(g.bob, QUIET);

  const why = "a delete beaten only by the same document written again";
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(copies(g, x), `no copy (${why})`).toEqual([]);
  expect(said(g.bob.store), `nothing is said (${why})`).toEqual([]);
});

/*
 * PROVES: a delete never loses to this browser's own earlier unsent edit of the same item. Offline, Bob edits the item
 * and deletes it; another item's change lands meanwhile (one revision count for the whole server); back online he syncs.
 * The item is deleted on the server, nothing is said, and nothing comes back.
 * RED TODAY: the delete goes from the revision the unsent edit gave the item here (one above the one it was made over),
 * which the edit's own landing moves past: the server refuses the delete, it is dropped, and the item stays live with
 * Bob's edit. "The item stays deleted on the server" fails.
 */
it("an offline edit then a delete of the same item: the delete stands, nothing is said, nothing comes back", async () => {
  await withPersistentStorage(async () => {
    const g = await deleteRig();
    const x = await g.itemSeenAt([4]);
    g.server.noAnswerFor = () => true;
    expect(await editLeavingItsSave(g.bob, x, (d) => withPassword(d, OWN_EDIT)), "rig: Bob's edit was taken and queued offline").toBeUndefined();
    await g.bob.store.remove(x).catch((e: unknown) => e);
    g.server.noAnswerFor = null;
    const other = crypto.randomUUID();
    g.peerWrites(other, itemAt(1, "Another login"), 1);
    await syncs(g.bob, QUIET);

    const why = "an offline edit, then a delete of the same item";
    expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
    expect(lists(g.bob, x), `nothing comes back into Bob's list (${why})`).toBe(false);
    expect(copies(g, x).filter((p) => p !== passwordAt(1)), `nothing of the item comes back as a copy (${why})`).toEqual([]);
    expect(said(g.bob.store), `nothing is said (${why})`).toEqual([]);
  });
});

// ==== rule 4: two clears of one flag ====

/*
 * PROVES: two clears of one flag, by two pages of Bob's over one offline copy, the other page's first. Bob's first page
 * holds version 5 and pulls version 3 flagged; it makes the copy of version 5; while it reads the item's versions for its
 * clear, his second page syncs whole and its clear lands first. The first page's clear is answered with a conflict, its
 * displaced version being the other clear, the same document apart from the seal and the counter. So no copy of the
 * older text is made: after both pages sync, the copies are exactly [version 5], the item ends unflagged, the older-won
 * line is said once over both pages, and nothing else is said.
 * RED TODAY: the conflict answer to the second clear makes a copy of the displaced older text. "The copies are exactly
 * [version 5]" fails: [version 5, version 3].
 */
it("two clears of one flag, the other's first: no copy of the older text, the newer copied once, and it ends", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([2, 3, 5]);
  const b = await secondPage(g);
  g.replay(x, 3, true);
  let otherDone = false;
  g.server.atVersionsOf(x, async () => {
    otherDone = await within(b.store.sync().catch(() => undefined), 10_000);
  });
  await syncs(g.bob, 1);
  expect(otherDone, "rig: the second page synced while the first sealed its clear").toBe(true);
  const clears = g.server.answered.filter((a) => a.m.itemId === x && a.m.op === "put").map((a) => a.status);
  expect(clears.slice(0, 2), "rig: the other page's clear landed first, and the first page's was answered with a conflict").toEqual(["applied", "conflict"]);
  for (let i = 0; i < QUIET; i++) {
    await syncs(g.bob, 1);
    await syncs(b, 1);
  }

  const why = "two clears of one flag, the other page's first";
  expect(copies(g, x), `the copies are exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
  expect(g.server.items.get(x)?.conflict, `the item ends unflagged (${why})`).toBe(false);
  expect(linesOverPages([g.bob, b]), `the older-won line is said once over both pages, and nothing else is said (${why})`).toEqual({ olderWon: 1, others: [] });
});

/*
 * PROVES, the control: in the same window a third writer puts a real edit (version 7) instead of a clear. Bob's clear
 * displaces it, a real newer content: it is kept once as a copy beside the copy of version 5, with no copy of the older
 * text; the item ends unflagged; the older-won line is said once and nothing else.
 * TODAY: green (an ordinary conflict, its copy owed); it must stay green.
 */
it("two clears, the control: a real edit displaced instead is copied once", async () => {
  const g = await deleteRig();
  const x = await olderFlaggedOverHeld5(g);
  g.server.atVersionsOf(x, () => {
    g.peerWrites(x, itemAt(7), 7);
  });
  await syncs(g.bob, QUIET);

  const why = "a real edit displaced by Bob's clear";
  const c = copies(g, x);
  expect(c.filter((p) => p === passwordAt(7)).length, `the displaced edit is kept once, as a copy (${why}): ${JSON.stringify(c)}`).toBe(1);
  expect(c.filter((p) => p === passwordAt(5)).length, `the newer version is copied once (${why}): ${JSON.stringify(c)}`).toBe(1);
  expect(c.filter((p) => p === passwordAt(3)).length, `no copy of the older text (${why}): ${JSON.stringify(c)}`).toBe(0);
  expect(g.server.items.get(x)?.conflict, `the item ends unflagged (${why})`).toBe(false);
  expect(said(g.bob.store), `the older-won line is said once, and nothing else (${why})`).toEqual([OLDER_WON_LINE]);
});

/*
 * PROVES: the loser never returns. As in the race above, but the first page's clear is stored and its answer lost, and
 * that page is closed for good: the item stays flagged, its document the other page's own clear (the newest version in
 * its history) apart from the seal and the counter. The other page alone ends the mark: on its first sync that meets
 * it, it sends nothing; on its second it clears; no copy, no line; the copies stay exactly [version 5].
 * RED TODAY: on its first sync the other page copies the flagged older text and clears at once. "On its first sync that
 * meets the flag, the other page sends nothing" fails.
 */
it("two clears, the loser never returns: the other ends the mark on its second sync, with no copy and no line", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([2, 3, 5]);
  const b = await secondPage(g);
  g.replay(x, 3, true);
  g.server.atVersionsOf(x, async () => {
    await within(b.store.sync().catch(() => undefined), 10_000);
    g.server.loseAnswerFor = (m) => m.op === "put" && m.itemId === x;
  });
  await syncs(g.bob, 1);
  expect(g.server.lost, "rig: the first page's clear was stored and its answer lost").toBe(true);
  expect(g.server.items.get(x)?.conflict, "rig: the second clear left the item flagged").toBe(true);
  g.bob.store.close();
  g.cache?.close();
  const t = g.server.answered.length;
  await syncs(b, 1);
  const first = g.server.answered.slice(t).map((a) => (a.m.itemId === x ? "a clear" : `a put of another item, ${a.m.op}`));

  const why = "the page whose clear lost never returns";
  expect(first, `on its first sync that meets the flag, the other page sends nothing (${why})`).toEqual([]);
  await syncs(b, 1);
  expect(g.server.items.get(x)?.conflict, `the other page ends the mark on its second sync (${why})`).toBe(false);
  expect(copies(g, x), `the copies stay exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
  expect(said(b.store), `the other page says nothing (${why})`).toEqual([]);
});

/*
 * PROVES: the bound. A server flags the item again after every put of it that lands (it writes the put back as the live
 * row with the flag, so the flagged document is always the newest version in its history). Over six syncs Bob sends at
 * most one clear of the item per sync, never makes a copy, and says nothing.
 * RED TODAY: every new flagged revision gets a copy of its own text before its clear. "Never a copy" fails.
 */
it("a server that flags the item again at every round costs at most one clear per sync, never a copy or a line", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([4]);
  reflag(g, x);
  g.server.afterPush = (ms, rs) => {
    for (const m of ms) {
      const q = rs.find((r) => r.mutationId === m.mutationId);
      if (m.itemId === x && m.op === "put" && q !== undefined && (q.status === "applied" || q.status === "conflict")) reflag(g, x);
    }
  };
  const perSync: number[] = [];
  for (let i = 0; i < ROUNDS; i++) {
    const t = g.server.answered.length;
    await syncs(g.bob, 1);
    perSync.push(putsSince(g, x, t).length);
  }

  const why = "a server that flags the item again at every round";
  expect(perSync.every((n) => n <= 1), `at most one clear of the item per sync (${why}): ${JSON.stringify(perSync)}`).toBe(true);
  expect(copies(g, x), `never a copy (${why})`).toEqual([]);
  expect(said(g.bob.store), `never a line (${why})`).toEqual([]);
});

// ==== controls ====

/*
 * PROVES, a control: a delete with no race is deleted on the server and out of the list, and nothing is said.
 * TODAY: green; it must stay green.
 */
it("control: a delete with no race is deleted, and nothing is said", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([4]);
  await g.bob.store.remove(x);
  await syncs(g.bob, 2);
  expect(rowLine(g, x), "the item is deleted on the server (a delete with no race)").toBe("deleted");
  expect(lists(g.bob, x), "the item is out of Bob's list (a delete with no race)").toBe(false);
  expect(said(g.bob.store), "nothing is said (a delete with no race)").toEqual([]);
});

/*
 * PROVES, a control: one page clears the flag alone, as today: one clear of the item, the item unflagged, the copy of
 * version 5 once, the older-won line once and nothing else.
 * TODAY: green; it must stay green.
 */
it("control: a flag cleared by one page alone goes once, the newer copied once, the line said once", async () => {
  const g = await deleteRig();
  const x = await olderFlaggedOverHeld5(g);
  const from = g.server.answered.length;
  await syncs(g.bob, QUIET);

  const why = "one page clearing the flag alone";
  expect(putsSince(g, x, from).length, `one clear of the item (${why})`).toBe(1);
  expect(g.server.items.get(x)?.conflict, `the item ends unflagged (${why})`).toBe(false);
  expect(copies(g, x), `the copies are exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
  expect(said(g.bob.store), `the older-won line is said once, and nothing else (${why})`).toEqual([OLDER_WON_LINE]);
});

/*
 * PROVES, a control: an ordinary conflict copy still goes as today: Bob's edit at a stale base is the item, unflagged at
 * the end, the displaced version 5 is kept once as a copy, and nothing is said.
 * TODAY: green; it must stay green.
 */
it("control: an ordinary conflict copy of Bob's edit at a stale base goes as today", async () => {
  const g = await deleteRig();
  const x = await g.itemSeenAt([4]);
  g.peerWrites(x, itemAt(5), 5);
  await edit(g.bob, x, (d) => withPassword(d, OWN_EDIT));
  await syncs(g.bob, QUIET);

  const why = "an ordinary conflict";
  expect(copies(g, x), `the displaced version is kept once, as a copy (${why})`).toEqual([passwordAt(5)]);
  expect(g.server.items.get(x)?.conflict, `the item ends unflagged (${why})`).toBe(false);
  expect(rowLine(g, x), `the item holds Bob's edit (${why})`).toContain(OWN_EDIT);
  expect(said(g.bob.store), `nothing is said (${why})`).toEqual([]);
});

// ==== the held copy's road: a row this page never opened ====
// No clear is planned or sent while the item's newest served row is held here unjudged (it does not open, or the vault's
// key did not work when it was served). The clear is planned again only from a row as served.

/** Bob holds version 5, pulls version 3 flagged, and the copy's put is stored with its answer lost: the copy is still owed. */
async function copyOwedOverHeld5(g: DeleteRig): Promise<string> {
  const x = await olderFlaggedOverHeld5(g);
  g.server.loseAnswerFor = (m) => m.op === "put" && m.itemId !== x && m.baseItemRev === 0;
  await g.bob.store.sync().catch((e: unknown) => e);
  expect(g.server.lost, "rig: the copy's put was stored and its answer lost").toBe(true);
  return x;
}

/*
 * PROVES: the held copy's road, a served row that does not open here. The copy of version 5 is still owed, so the flag's
 * clear waits for it. Then the server serves a new row of the item, flagged, that does not open under Bob's key, which
 * works. Bob's page never opened that row: after the syncs no put of the item reaches the server, the row stays as
 * served, and the copy of version 5 is on the server once.
 * RED TODAY: judgeServed keeps the version held here as the item under the served row's rev, flagged (heldRow), and the
 * owed copy's road (materializeOwed) plans the clear from it: the put is applied over the row Bob never opened, with no
 * conflict and no copy. "No put of the item reaches the server" fails.
 */
it("held copy's road: a served row that does not open here is never written over by the flag's clear", async () => {
  const g = await deleteRig();
  const x = await copyOwedOverHeld5(g);
  const served = replaceRow(g, x, rowThatDoesNotOpen(g.shared, x, itemAt(7), 7), true);
  const from = g.server.answered.length;
  await syncs(g.bob, QUIET);

  const why = "a served row Bob's page could not open";
  expect(passwordOf(g.bob, x), "rig: Bob's page still shows version 3, the flagged row it opened").toBe(passwordAt(3));
  expect(putsSince(g, x, from).map((a) => `${a.status} from rev ${a.m.baseItemRev}`), `no put of the item reaches the server over the row Bob never opened (${why})`).toEqual([]);
  expect(rowLine(g, x), `the row stays as served (${why})`).toBe(`live at rev ${served.rev}, flagged, (does not open)`);
  expect(copies(g, x), `the copy of the newer version is on the server once (${why})`).toEqual([passwordAt(5)]);
});

/*
 * PROVES: the held copy's road, a later served row that opens. As above, the copy of version 5 is still owed and the
 * server serves a flagged row of the item that does not open here; then a co-writer's version 8 is served, flagged, and
 * it opens. The flag's clear is planned from that later row as served: after the row that does not open, the one put of
 * the item goes from the later row's rev, the item ends as version 8 with no flag, and the copy of version 5 is on the
 * server once, the only copy. A build that never clears an owed flag cannot pass.
 * RED TODAY: the owed copy's road (materializeOwed) plans the clear from the version held here while the row that does
 * not open is the newest served, so a put of the item goes before the later row is served. "The one put of the item
 * goes from the later row" fails.
 */
it("held copy's road: a later served row that opens gets the flag's clear planned from it", async () => {
  const g = await deleteRig();
  const x = await copyOwedOverHeld5(g);
  replaceRow(g, x, rowThatDoesNotOpen(g.shared, x, itemAt(7), 7), true);
  const from = g.server.answered.length;
  await syncs(g.bob, QUIET);
  const later = g.peerWrites(x, itemAt(8), 8, true);
  expect(rowLine(g, x), "rig: the later row is served flagged, and it opens").toBe(`live at rev ${later.rev}, flagged, ${passwordAt(8)}`);
  await syncs(g.bob, QUIET);

  const why = "a later served row that opens";
  expect(putsSince(g, x, from).map((a) => `${a.status} from rev ${a.m.baseItemRev}`), `the one put of the item goes from the later row (${why})`).toEqual([`applied from rev ${later.rev}`]);
  expect(rowLine(g, x), `the item ends as version 8, with no flag (${why})`).toMatch(new RegExp(`^live at rev \\d+, ${passwordAt(8)}$`));
  expect(copies(g, x), `the copy of version 5 is on the server once, and no other copy is made (${why})`).toEqual([passwordAt(5)]);
});

/*
 * PROVES: the held copy's road, a key that does not work when a flagged replacement is served. The copy of version 5 is
 * still owed, and the server serves a new row of the item, flagged (version 7). Inside the pull that serves it, after the
 * log was read for the pull's rule and before the items apply, Alice removes Bob and adds him again and another tab of
 * Bob's reads that log: Bob's key stops working, so the row is kept sealed. The person says yes to the new add, and the
 * key works again through the store's own adoption; Bob still lists the vault, and the page says only the staging's own
 * lines (removed, restored) and the older-won line, each once. No put of the item goes from a revision below the served
 * row: the clear is planned again only from that row as
 * served, once it opens. Version 7 ends as the item, and the copy of version 5 is on the server once; besides it, the
 * only copy allowed is one copy of version 3, made by Alice's page (below).
 * GREEN TODAY: a guard on a traced road that today's code does not reach. Inside that pull nothing adopts the key of a
 * vault listed before it, so the served row stays sealed (applyWireItem); pullOnce finds the vault's removal owed and,
 * as the vault was listed, takes the held-copy road: moveToHolding, then hardDropLocal, which drops the item's old row
 * and the vault's grant row; onSharedVault cannot adopt there, as a new add needs the person's yes and adoption refuses
 * with the grant row gone. So when the owed copy's road (materializeOwed) runs, the item is not held here and the
 * waiting clear is dropped unplanned on Bob's page. Alice's page meets the flagged row first: her removal of Bob
 * reconciles inside Bob's pull, and as her page holds no owed version, the store's fallback there copies the version the
 * flag displaced (version 3, from the item's history) and clears the flag itself. The scene pins that a later change
 * that keeps the old row on that road cannot let a clear go from below the served row.
 */
it("held copy's road: a key that does not work when a flagged replacement is served never lets the clear go from the old row", async () => {
  const g = await deleteRig();
  const x = await copyOwedOverHeld5(g);
  const tab = await secondPage(g);
  const served = g.peerWrites(x, itemAt(7), 7, true);
  let stopped = false;
  const worksAgain = keyStopsWorking(g.bob, g.shared, async () => {
    await g.alice.store.removeVaultMember(g.shared, BOB);
    await g.alice.store.sync();
    await g.alice.store.addVaultMember(g.shared, BOB, "writer");
    await g.alice.store.sync();
    await tab.shared.logs.refresh(g.shared, null, null, true);
    stopped = !g.bob.account.keyWorks(g.shared);
  });
  const from = g.server.answered.length;
  let again = false;
  for (let i = 0; i < QUIET; i++) {
    await g.bob.store.sync().catch((e: unknown) => e);
    if (stopped && !again) again = await worksAgain();
  }

  const why = "a flagged replacement served while Bob's key did not work";
  expect(stopped, "rig: another tab moved the log inside the pull that served the replacement, and Bob's key stopped working").toBe(true);
  expect(again, "rig: Bob's key worked again through the store's own adoption").toBe(true);
  expect(listed(g.bob.store, g.shared), "rig: Bob still lists the vault").toBe(true);
  expect([...said(g.bob.store)].sort(), "rig: the staging's own lines (removed, restored) and the older-won line are said, each once, and nothing else").toEqual([OLDER_WON_LINE, "removed", "restored"].sort());
  expect(putsFromBelow(g, x, served.rev, from).map((a) => `${a.status} from rev ${a.m.baseItemRev}`), `no put of the item goes from a revision below the served row (${why})`).toEqual([]);
  expect(rowLine(g, x), `version 7 ends as the item (${why})`).toMatch(new RegExp(`^live at rev \\d+(, flagged)?, ${passwordAt(7)}$`));
  const all = copies(g, x);
  const others = all.filter((p) => p !== passwordAt(3));
  expect(all.length - others.length, `at most one copy of version 3, Alice's page's own fallback copy of the version the flag displaced (${why})`).toBeLessThanOrEqual(1);
  expect(others, `besides it, the copy of version 5 is on the server once, and no other copy is made (${why})`).toEqual([passwordAt(5)]);
});

// ==== a delete made after the clear's request left ====

/*
 * PROVES: a delete made after the clear's request left, the clear taken first. Bob holds version 5 and pulls version 3
 * flagged; his page makes the copy and sends the flag's clear. After the clear's request has left, Bob deletes the item;
 * the server takes the clear first, so the delete is refused. The delete is sent again and stands: the item is deleted
 * on the server and out of Bob's list, no copy is made after the delete, and nothing more is said.
 * RED TODAY: flushChunk drops the refused delete without a word, and the item stays live with the clear's content. "The
 * item stays deleted on the server" fails.
 */
it("a delete made after the clear's request left, the clear taken first: it is refused, sent again, and stands with nothing said", async () => {
  const g = await holdingRig();
  const x = await olderFlaggedOverHeld5(g);
  const clearOut = g.server.pauseAtPushOf((m) => m.op === "put" && m.itemId === x);
  const pulling = g.bob.store.sync().catch((e: unknown) => e);
  expect(await within(clearOut.reached, 5000), "rig: Bob's page sent the flag's clear").toBe(true);
  const saidBefore = said(g.bob.store);
  const copiesBefore = copies(g, x);
  const deleteOut = g.server.pauseAtPushOf((m) => m.op === "delete" && m.itemId === x);
  const removing = g.bob.store.remove(x).catch((e: unknown) => e);
  expect(await within(deleteOut.reached, 5000), "rig: the delete left while the clear was on its way").toBe(true);
  clearOut.release();
  await waitFor(() => g.server.answered.some((a) => a.m.itemId === x && a.m.op === "put"), "the server answered the clear");
  deleteOut.release();
  await pulling;
  await removing;
  await syncs(g.bob, QUIET);

  const why = "a delete made after the clear left, the clear taken first";
  expect(g.server.answered.find((a) => a.m.itemId === x && a.m.op === "delete")?.status, "rig: the server refused the delete first").toBe("conflict");
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(copies(g, x), `no copy is made after the delete (${why})`).toEqual(copiesBefore);
  expect(said(g.bob.store), `nothing more is said (${why})`).toEqual(saidBefore);
});

/*
 * PROVES: a delete made after the clear's request left, the delete taken first. As above, but the server takes Bob's
 * delete while the clear's request is on its way; the clear then lands over the deletion and brings the item back. The
 * delete goes again and stands: the item is deleted on the server and out of Bob's list, no copy is made after the
 * delete, and nothing more is said.
 * RED TODAY: the clear goes by the direct send, sendCollectingDisplaced, which takes the clear answered with the deletion
 * as the item brought back (noteBroughtBack) and keeps it as the item, and no delete goes again. "The item stays deleted
 * on the server" fails.
 */
it("a delete made after the clear's request left, the delete taken first: the clear brings the item back, the delete goes again, and it stands with nothing said", async () => {
  const g = await holdingRig();
  const x = await olderFlaggedOverHeld5(g);
  const clearOut = g.server.pauseAtPushOf((m) => m.op === "put" && m.itemId === x);
  const pulling = g.bob.store.sync().catch((e: unknown) => e);
  expect(await within(clearOut.reached, 5000), "rig: Bob's page sent the flag's clear").toBe(true);
  const saidBefore = said(g.bob.store);
  const copiesBefore = copies(g, x);
  const removing = g.bob.store.remove(x).catch((e: unknown) => e);
  await waitFor(() => g.server.items.get(x)?.deleted === true, "the server took the delete");
  clearOut.release();
  await pulling;
  await removing;
  await syncs(g.bob, QUIET);

  const why = "a delete made after the clear left, the delete taken first";
  expect(g.server.answered.find((a) => a.m.itemId === x && a.m.op === "put")?.status, "rig: the clear landed over the deletion").toBe("conflict");
  expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
  expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
  expect(copies(g, x), `no copy is made after the delete (${why})`).toEqual(copiesBefore);
  expect(said(g.bob.store), `nothing more is said (${why})`).toEqual(saidBefore);
});

// ==== an edit saved from an older opening, then a delete ====

/*
 * PROVES: offline, Bob's editor saves the item from the revision it was opened at, older than the revision Bob holds (a
 * co-writer's version 5 reached him while the editor was open); then Bob deletes the item on the same page. Back online
 * he syncs. The delete goes from the revision held here, with the edit folded into it: the item is deleted on the
 * server and out of Bob's list, and nothing is said.
 * RED TODAY: remove sends the delete from the folded edit's base, which saveWithinBound set to the older opened
 * revision; the server refuses it, the refused delete is dropped, and the item stays live with version 5. "The item
 * stays deleted on the server" fails.
 */
it("an edit saved from an older opened revision, then a delete: the delete stands, and nothing is said", async () => {
  await withPersistentStorage(async () => {
    const g = await deleteRig();
    const x = await g.itemSeenAt([4]);
    const opened = g.server.items.get(x)!.rev;
    g.peerWrites(x, itemAt(5), 5);
    await syncs(g.bob, 1);
    expect(passwordOf(g.bob, x), "rig: Bob holds version 5").toBe(passwordAt(5));
    g.server.noAnswerFor = () => true;
    expect(await saveFromAnOlderOpen(g.bob, x, withPassword(itemAt(4), OWN_EDIT), opened), "rig: the save from the older opening was taken and queued offline").toBeUndefined();
    await g.bob.store.remove(x).catch((e: unknown) => e);
    expect(lists(g.bob, x), "rig: the delete waits in Bob's offline copy").toBe(false);
    g.server.noAnswerFor = null;
    await syncs(g.bob, QUIET);

    const why = "an edit saved from an older opened revision, then a delete";
    expect(rowLine(g, x), `the item stays deleted on the server (${why})`).toBe("deleted");
    expect(lists(g.bob, x), `the item stays out of Bob's list (${why})`).toBe(false);
    expect(said(g.bob.store), `nothing is said (${why})`).toEqual([]);
  });
});
