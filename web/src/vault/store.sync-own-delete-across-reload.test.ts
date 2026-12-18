// A delete the sync makes on its own (its clear of a flag landed over a deletion and brought the item back) keeps its
// mark in the offline copy: a page loaded again still says a refusal of that delete as the item brought back, never as a
// refused delete. Built on deleteduringsync.testkit.ts and the kits it builds on, which are imported here and never
// changed.
import { beforeAll, beforeEach, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { freshDb } from "./fakesyncserver.testkit";
import { itemAt, lists, passwordAt, passwordOf } from "./itemcounter.testkit";
import { withPersistentStorage } from "./itemcountercheck.testkit";
import { REFUSED_DELETE_KIND, said } from "./deleteDuringSyncSeam";
import { holdingRig, secondPage, syncs } from "./deleteduringsync.testkit";

const BROUGHT_BACK = "item-brought-back";
const QUIET = 4;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
});

/** Whether [p] settles within [ms] milliseconds. */
async function within(p: Promise<unknown>, ms: number): Promise<boolean> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<boolean>((r) => (timer = setTimeout(() => r(false), ms)));
  const done = await Promise.race([p.then(() => true), late]);
  clearTimeout(timer);
  return done;
}

/*
 * PROVES: Bob holds version 5 of an item; the server writes its archived version 3 back as the live row, with the flag.
 * Bob's page sends the flag's clear; while it is on its way a co-writer deletes the item, so the clear lands over the
 * deletion and brings the item back, and the sync sends the delete again on its own. That send fails (the page is
 * offline), so the delete waits in the offline copy. A co-writer's real edit (version 6) lands, and Bob's page is loaded
 * again over the same offline copy. It sends the waiting delete, and the server refuses it. Nobody on the page made that
 * delete: no refused delete is said, the item is said brought back once, and it stays live with the edit.
 * Without the mark in the offline copy, the page loaded again takes the refusal for a delete a person made and says it
 * as refused: "no refused delete is said" fails.
 */
it("the sync's own delete, still waiting when the page is loaded again, then refused: said once as the item brought back, never as a refused delete", async () => {
  await withPersistentStorage(async () => {
    const g = await holdingRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    expect(passwordOf(g.bob, x), "rig: Bob holds version 5").toBe(passwordAt(5));
    g.replay(x, 3, true);
    const clearOut = g.server.pauseAtPushOf((m) => m.op === "put" && m.itemId === x);
    const pulling = g.bob.store.sync().catch((e: unknown) => e);
    expect(await within(clearOut.reached, 5000), "rig: Bob's page sent the flag's clear").toBe(true);
    g.peerDeletes(x);
    g.server.noAnswerFor = (m) => m.op === "delete" && m.itemId === x;
    clearOut.release();
    await pulling;
    await syncs(g.bob, 1);
    const first = g.bob;
    const deletes = () => g.server.answered.filter((a) => a.m.op === "delete" && a.m.itemId === x);
    expect(g.server.answered.find((a) => a.m.itemId === x && a.m.op === "put")?.status, "rig: the clear landed over the deletion").toBe("conflict");
    expect(g.server.tried.some((m) => m.op === "delete" && m.itemId === x), "rig: the sync sent the delete again, and the push failed").toBe(true);
    expect(deletes(), "rig: the delete sent again is not answered: it waits in the offline copy").toEqual([]);
    expect(g.server.items.get(x)?.deleted, "rig: the clear brought the item back on the server").toBe(false);

    g.peerWrites(x, itemAt(6), 6);
    g.server.noAnswerFor = null;
    const again = await g.reload();
    await syncs(again, QUIET);

    const why = "the sync's own delete, refused after the page was loaded again";
    expect(deletes().map((a) => a.status), "rig: the page loaded again sent the waiting delete, and the server refused it").toEqual(["conflict"]);
    const saidAll = [...said(first.store), ...said(again.store)];
    expect(saidAll.filter((k) => k === REFUSED_DELETE_KIND), `no refused delete is said (${why}); Bob said ${JSON.stringify(saidAll)}`).toEqual([]);
    const back = [...first.store.notices(), ...again.store.notices()].filter((n) => n.kind === BROUGHT_BACK).map((n) => n.parkedCount);
    expect(back, `the item is said brought back exactly once (${why}); Bob said ${JSON.stringify(saidAll)}`).toEqual([1]);
    expect(g.server.items.get(x)?.deleted, `the item stays live on the server (${why})`).toBe(false);
    expect(g.openRow(g.server.items.get(x)!).login?.password, `the server keeps the edit (${why})`).toBe(passwordAt(6));
    expect(lists(again, x), `the item is back in Bob's list (${why})`).toBe(true);
    expect(passwordOf(again, x), `Bob's page shows the edit (${why})`).toBe(passwordAt(6));
  });
});

/*
 * PROVES: the mark is read from the offline copy by whichever page sends the delete, not only by the page that queued it.
 * As above, Bob's page sends the delete again on its own and it waits in the offline copy; a second page of Bob's, open
 * from before (it read the copy before that delete was queued), syncs first after a co-writer's real edit lands: it
 * sends the waiting delete, and the server refuses it. Nobody on either page made that delete: neither page says a
 * refused delete, the item is said brought back once over both pages, and it stays live with the edit.
 * With the mark read from the page's memory alone, the second page takes the refusal for a delete a person made and says
 * it as refused: "no refused delete is said on either page" fails.
 */
it("the sync's own delete, refused when another page of the same copy sends it: neither page says a refused delete", async () => {
  await withPersistentStorage(async () => {
    const g = await holdingRig();
    const x = await g.itemSeenAt([2, 3, 5]);
    const tab = await secondPage(g);
    g.replay(x, 3, true);
    const clearOut = g.server.pauseAtPushOf((m) => m.op === "put" && m.itemId === x);
    const pulling = g.bob.store.sync().catch((e: unknown) => e);
    expect(await within(clearOut.reached, 5000), "rig: Bob's page sent the flag's clear").toBe(true);
    g.peerDeletes(x);
    g.server.noAnswerFor = (m) => m.op === "delete" && m.itemId === x;
    clearOut.release();
    await pulling;
    const deletes = () => g.server.answered.filter((a) => a.m.op === "delete" && a.m.itemId === x);
    expect(g.server.answered.find((a) => a.m.itemId === x && a.m.op === "put")?.status, "rig: the clear landed over the deletion").toBe("conflict");
    expect(g.server.tried.some((m) => m.op === "delete" && m.itemId === x), "rig: the sync sent the delete again, and the push failed").toBe(true);
    expect(deletes(), "rig: the delete sent again is not answered: it waits in the offline copy").toEqual([]);

    g.peerWrites(x, itemAt(6), 6);
    g.server.noAnswerFor = null;
    await syncs(tab, QUIET);
    await syncs(g.bob, QUIET);

    const why = "the sync's own delete, sent and refused by another page of the same copy";
    expect(deletes().map((a) => a.status), "rig: the other page sent the waiting delete, and the server refused it").toEqual(["conflict"]);
    const saidAll = [...said(g.bob.store), ...said(tab.store)];
    expect(saidAll.filter((k) => k === REFUSED_DELETE_KIND), `no refused delete is said on either page (${why}); said ${JSON.stringify(saidAll)}`).toEqual([]);
    const back = [...g.bob.store.notices(), ...tab.store.notices()].filter((n) => n.kind === BROUGHT_BACK).map((n) => n.parkedCount);
    expect(back, `the item is said brought back exactly once over both pages (${why}); said ${JSON.stringify(saidAll)}`).toEqual([1]);
    expect(g.server.items.get(x)?.deleted, `the item stays live on the server (${why})`).toBe(false);
    expect(g.openRow(g.server.items.get(x)!).login?.password, `the server keeps the edit (${why})`).toBe(passwordAt(6));
  });
});
