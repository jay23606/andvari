import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { heldCopiesAtRest, HeldOnlyCache, openVaultCache, readWaiting } from "../vault/idbcache";
import { ORG_CACHE_OFF_KEY } from "../vault/policywipe";
import { resetRestoreStopHoldsForTest } from "../vault/restorestop";
import { fill, UNSENT_LOST_SESSION_ENDED_MANY, UNSENT_LOST_SESSION_ENDED_ONE } from "./copy";
import { closePage, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { change, heldCopy, SHARED } from "./offline-copy-held.testkit";
import { copyWithItems, install, net, PASSWORD, POLICY_READ, REFRESH, start } from "./restorestop-course.testkit";
import { loadSession, tokensKeptAcrossLock, WIPE_OWED_PREFIX } from "./session";

/**
 * The server's end of a session, with the copy still at rest under a server's rule that forbids it (the rule was read
 * before and its bit kept; this start's read of the rules fails, so its removal of the copy has not run). The copy is not kept for the session under the rule, so App's
 * endByServer answers with the sign-out, and its wipe takes the copy. The held store the rule kept apart before stays:
 * its held copy and both changes parked in it. The line counts as lost only what goes with the copy: of the two changes
 * waiting in the copy, one is parked in the held store too and stays there, so one is counted, not two.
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
const unavailable = (): Response => new Response(JSON.stringify({ error: "unavailable", message: "down" }), { status: 503, headers: { "Content-Type": "application/json" } });

describe("the server ends the session while the copy is still at rest under a rule that forbids it", () => {
  it("the held copy and its parked changes stay, and the line counts only the change that goes with the copy", async () => {
    const c = await copyWithItems(false);
    // A second change waits in the copy, and is parked in the held store too.
    const disk = await openVaultCache(c.userId);
    try {
      expect(await disk.enqueue(change("p1", SHARED)), "rig: the change waits in the copy").toBe(true);
    } finally {
      disk.close();
    }
    await new HeldOnlyCache(c.userId).putHeld(heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)]));
    const waiting = await readWaiting(c.userId);
    expect(waiting.kind === "read" ? waiting.pending.length : waiting.kind, "rig: two changes wait in the copy").toBe(2);

    // The rule was read as forbidding the copy and its bit kept; this start's read of the rules fails, so its removal does not run.
    localStorage.setItem(ORG_CACHE_OFF_KEY, String(Date.now()));
    net.answer = (route) => (route === POLICY_READ ? unavailable() : undefined);
    expect(tokensKeptAcrossLock(c.userId), "rig: no copy is kept for the session under the rule").toBe(false);

    const app = await start(drawn);
    // The server ends the session: the keys' read at the unlock card is refused, and the renewing behind it too.
    net.answer = (route) => (route === "GET /api/v1/account/keys" || route === REFRESH ? refused() : route === POLICY_READ ? unavailable() : undefined);
    const field = app.page.querySelector('input[type="password"]') as HTMLInputElement | null;
    expect(field, "the unlock card of the kept session").not.toBeNull();
    await type(field!, PASSWORD);
    await pressEnter(field!);
    await vi.waitFor(() => expect(loadSession(), "the session ended and its record went").toBeNull(), { timeout: 120_000, interval: 20 });
    await vi.waitFor(() => expect(localStorage.getItem(WIPE_OWED_PREFIX + c.userId), "the sign-out's wipe was made").toBeNull(), { timeout: 30_000, interval: 20 });
    await settle(200);

    // Each of what stays and what is counted is read on its own.
    expect((await readWaiting(c.userId)).kind, "the copy went with the sign-out").toBe("none");
    const kept = await heldCopiesAtRest(c.userId);
    expect.soft(kept.map((h) => h.vault.vaultId), "the held copy stays").toEqual([SHARED]);
    expect.soft(kept.flatMap((h) => h.parked.map((m) => m.mutationId)).sort(), "both parked changes stay").toEqual(["p1", "p2"]);
    const text = app.page.textContent ?? "";
    expect.soft(text, "one change is counted as lost").toContain(UNSENT_LOST_SESSION_ENDED_ONE);
    expect.soft(text, "the change kept in the held store is not counted").not.toContain(fill(UNSENT_LOST_SESSION_ENDED_MANY, "2"));
  }, 240_000);
});
