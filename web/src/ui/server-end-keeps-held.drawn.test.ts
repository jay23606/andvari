import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { heldCopiesAtRest, HeldOnlyCache, readWaiting } from "../vault/idbcache";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { change, heldCopy, SHARED } from "./offline-copy-held.testkit";
import { copyWithItems, install, net, PASSWORD, REFRESH, rules, start } from "./restorestop-course.testkit";
import { loadSession, tokensKeptAcrossLock, WIPE_OWED_PREFIX } from "./session";

/**
 * A session the SERVER ends is not the person's own sign-out. Under a server's rule that forbids the offline copy, the
 * account's copy is removed and the held copies a server's rule kept apart wait in the account's held store, with the
 * changes parked in them. Then the server ends the session (a refused renewing at the unlock card's read of the keys):
 * App's endByServer answers with the ordinary sign-out (no copy is kept under the rule), and that sign-out's wipe leaves
 * the held store: the held copy and both changes parked with it stay, sealed, to their day. Nothing kept there is said
 * as lost.
 */
let drawn: Drawn[] = [];

beforeAll(async () => {
  await initSodium();
  openPage();
});
beforeEach(() => {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  install();
});
afterEach(async () => {
  for (const d of drawn) await d.unmount();
  drawn = [];
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  resetRestoreStopHoldsForTest();
});
afterAll(async () => {
  await closePage();
});

const refused = (): Response => new Response(JSON.stringify({ error: "unauthorized", message: "expired" }), { status: 401, headers: { "Content-Type": "application/json" } });

describe("a session the server ends, under a rule that forbids the offline copy", () => {
  it("its sign-out removes the session and leaves the held store: the held copy and its two parked changes stay", async () => {
    const c = await copyWithItems(false);
    // The held store the rule's earlier removal left: one held copy, two changes parked in it.
    await new HeldOnlyCache(c.userId).putHeld(heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)]));

    net.served = rules(undefined, false); // the rule forbids the copy
    const app = await start(drawn);
    await vi.waitFor(async () => expect((await readWaiting(c.userId)).kind, "the rule removed the copy").toBe("none"), { timeout: 30_000, interval: 20 });
    expect(localStorage.getItem(ORG_CACHE_OFF_KEY), "the rule was applied").not.toBeNull();
    expect(tokensKeptAcrossLock(c.userId), "no copy is kept for the session under the rule").toBe(false);
    expect((await heldCopiesAtRest(c.userId)).flatMap((h) => h.parked.map((m) => m.mutationId)).sort(), "rig: the held store holds both").toEqual(["p1", "p2"]);

    // The server ends the session: the keys' read at the unlock card is refused, and the renewing behind it too.
    net.answer = (route) => (route === "GET /api/v1/account/keys" || route === REFRESH ? refused() : undefined);
    const field = app.page.querySelector('input[type="password"]') as HTMLInputElement | null;
    expect(field, "the unlock card of the kept session").not.toBeNull();
    await type(field!, PASSWORD);
    await pressEnter(field!);
    await vi.waitFor(() => expect(loadSession(), "the session ended and its record went").toBeNull(), { timeout: 120_000, interval: 20 });
    await vi.waitFor(() => expect(localStorage.getItem(WIPE_OWED_PREFIX + c.userId), "the sign-out's wipe was made").toBeNull(), { timeout: 30_000, interval: 20 });
    await settle(200);

    const kept = await heldCopiesAtRest(c.userId);
    expect(kept.map((h) => h.vault.vaultId), "the held copy stays").toEqual([SHARED]);
    expect(kept.flatMap((h) => h.parked.map((m) => m.mutationId)).sort(), "both parked changes stay").toEqual(["p1", "p2"]);
    expect(app.page.textContent ?? "", "nothing kept is said as lost").not.toMatch(/sent before your session ended/);
  }, 240_000);
});
