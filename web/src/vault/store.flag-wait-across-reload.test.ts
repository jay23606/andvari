// A flag this browser met, whose clear waits for a later pull, is kept at rest with the offline copy: a page opened
// again over the copy clears it on its first sync. A stored revision that does not read is none: one sync more, never
// a copy.
import { beforeAll, beforeEach, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BOB, type Browser, freshDb, listed } from "./fakesyncserver.testkit";
import { itemAt, passwordAt } from "./itemcounter.testkit";
import { said } from "./deleteDuringSyncSeam";
import { copies, deleteRig, type DeleteRig, secondPage, syncs } from "./deleteduringsync.testkit";
import { openVaultCache } from "./idbcache";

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

/** What the server answered since [from], each as a clear of [itemId] or a put of another item. */
function sentSince(g: DeleteRig, itemId: string, from: number): string[] {
  return g.server.answered.slice(from).map((a) => (a.m.itemId === itemId ? "a clear" : `a put of another item, ${a.m.op}`));
}

/** The revisions met that Bob's offline copy holds at rest, by item id. */
async function revisionsMetAtRest(): Promise<Map<string, unknown>> {
  const copy = await openVaultCache(BOB);
  try {
    return await copy.itemCounterRows("item.markseen.");
  } finally {
    copy.close();
  }
}

/**
 * Two clears of one flag: the first page's is stored and its answer lost, and that page is closed for good, so the item
 * stays flagged. The other page syncs once, meets the flag and sends nothing, and stays open. Returns the item's id, that
 * page, and the flagged row's vault and rev as a row at rest says them.
 */
async function flagMet(g: DeleteRig): Promise<{ x: string; b: Browser; met: string }> {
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
  expect(sentSince(g, x, t), "rig: the other page's first sync that meets the flag sends nothing").toEqual([]);
  const row = g.server.items.get(x);
  expect(row?.conflict, "rig: the item is still flagged").toBe(true);
  return { x, b, met: `${row?.vaultId}|${row?.rev}` };
}

/**
 * The server answers a sync as a real one does: only the rows changed since the page's cursor (the shared fake serves
 * every row at every sync), so a row met before a reload is never served again unless it changes.
 */
function servesOnlyChangedRows(g: DeleteRig): void {
  g.server.tamper = (r, since) => ({ ...r, items: r.items.filter((it) => since === 0 || it.rev > since) });
}

/** As {@link flagMet}, then the other page is closed. */
async function flagMetThenPageClosed(g: DeleteRig): Promise<{ x: string; met: string }> {
  const { x, b, met } = await flagMet(g);
  b.store.close();
  return { x, met };
}

/*
 * PROVES: the wait survives a reload. The other page meets the flag and sends nothing, and the copy then holds the
 * flagged row's vault and rev; a new page over the same copy clears the flag on its first sync, with no copy and no
 * line, and no revision met is left at rest. The server serves only rows changed since the page's cursor, as a real one
 * does, so the flagged row is never served to the new page: its clear is tried again from the row held at rest.
 */
it("a flag met before a reload is cleared on the new page's first sync, with no copy and no line", async () => {
  const g = await deleteRig();
  servesOnlyChangedRows(g);
  const { x, met } = await flagMetThenPageClosed(g);
  const atRest = await revisionsMetAtRest();
  const page = await secondPage(g);
  await syncs(page, 1);

  const why = "the revision met waits at rest";
  expect(g.server.items.get(x)?.conflict, `the new page's first sync clears the flag (${why})`).toBe(false);
  expect(atRest, `once the flag was met, the copy held exactly its vault and rev (${why})`).toEqual(new Map([[x, met]]));
  expect(copies(g, x), `the copies stay exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
  expect(said(page.store), `the new page says nothing (${why})`).toEqual([]);
  expect(await revisionsMetAtRest(), `no revision met is left at rest once the clear is applied (${why})`).toEqual(new Map());
});

/*
 * PROVES: a stored revision met that does not read is none. As above, but before the new page opens the row at rest is
 * written over with text that does not read: the new page's first sync meets the flag again and sends nothing, its
 * second clears; no copy, no line. The server serves only rows changed since the page's cursor, as above.
 */
it("a revision met that does not read at rest costs one sync more, never a copy", async () => {
  const g = await deleteRig();
  servesOnlyChangedRows(g);
  const { x, met } = await flagMetThenPageClosed(g);
  const copy = await openVaultCache(BOB);
  try {
    await copy.setItemCounterRow("item.markseen.", x, `${met}|0`);
  } finally {
    copy.close();
  }
  const page = await secondPage(g);
  const t = g.server.answered.length;
  await syncs(page, 1);

  const why = "a stored revision that does not read is none";
  expect(sentSince(g, x, t), `the new page's first sync sends nothing (${why})`).toEqual([]);
  await syncs(page, 1);
  expect(g.server.items.get(x)?.conflict, `the new page's second sync clears the flag (${why})`).toBe(false);
  expect(copies(g, x), `the copies stay exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
  expect(said(page.store), `the new page says nothing (${why})`).toEqual([]);
});

/*
 * PROVES: a revision met goes once the item moves on. The other page meets the flag and sends nothing, so the copy holds
 * its vault and rev; a co-writer's real edit then lands at a new revision, and the other page's next sync applies it:
 * no revision met is left at rest, and the edit stays the item, unflagged, with no clear and no copy.
 */
it("a revision met goes once a newer row of the item is served", async () => {
  const g = await deleteRig();
  const { x, b, met } = await flagMet(g);
  expect(await revisionsMetAtRest(), "rig: the copy holds the revision met").toEqual(new Map([[x, met]]));
  g.peerWrites(x, itemAt(6), 6);
  const t = g.server.answered.length;
  await syncs(b, 1);

  const why = "a newer row of the item served after the flag was met";
  expect(await revisionsMetAtRest(), `no revision met is left at rest (${why})`).toEqual(new Map());
  expect(g.server.items.get(x)?.conflict, `the edit stays unflagged (${why})`).toBe(false);
  expect(sentSince(g, x, t), `nothing of the item is sent (${why})`).toEqual([]);
  expect(copies(g, x), `the copies stay exactly [the newer version] (${why})`).toEqual([passwordAt(5)]);
});

/*
 * PROVES: a revision met goes with its vault. The other page meets the flag and sends nothing, so the copy holds its
 * vault and rev; Alice then removes Bob from the vault, and the other page's next sync takes the vault out of its list:
 * no revision met of that vault is left at rest.
 */
it("a revision met goes when its vault leaves the list", async () => {
  const g = await deleteRig();
  const { x, b, met } = await flagMet(g);
  expect(await revisionsMetAtRest(), "rig: the copy holds the revision met").toEqual(new Map([[x, met]]));
  await g.alice.store.removeVaultMember(g.shared, BOB);
  await g.alice.store.sync();
  await syncs(b, 1);

  const why = "the vault left Bob's list after the flag was met";
  expect(listed(b.store, g.shared), `rig: the vault is out of the other page's list (${why})`).toBe(false);
  expect(await revisionsMetAtRest(), `no revision met of that vault is left at rest (${why})`).toEqual(new Map());
});
