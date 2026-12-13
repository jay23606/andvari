import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, browser } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting } from "../vault/idbcache";
import { EDITS, heldAtServer, household, type Household, lock, login, offline, OLD_BROWSER_WIDE_NO, online, openAccount } from "./offline-copy-per-account.testkit";
import { startOfApp } from "./offlineCopyPerAccountSeam";

/**
 * A browser that carries an earlier version's browser-wide no, and a copy of Alice's kept from before, holding changes
 * she made offline. The page starts signed out (the session record names nobody), and Alice signs in during that page
 * load: her copy is opened at that sign-in and what waits in it is sent, not hidden until some later start.
 */

let h: Household;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  h = household();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the older browser-wide no, at a sign-in during the page load", () => {
  it("an account whose kept copy holds unsent changes gets its copy opened and its changes sent", async () => {
    // Alice's copy, kept from before this browser asked for a yes, with her offline edits in it.
    const cache = await openVaultCache(ALICE);
    const before = await browser(h.server, h.alice, [], { cache });
    offline(h.server);
    for (const name of EDITS) await before.store.save(null, login(name));
    online(h.server);
    before.store.close();
    cache.close();
    const w = await readWaiting(ALICE);
    if (w.kind !== "read") throw new Error(`rig: Alice's copy reads as ${w.kind}`);
    const waiting = w.pending.map((m) => m.mutationId);
    expect(waiting, "rig: her three edits wait in her copy").toHaveLength(EDITS.length);
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now())); // left by an earlier version

    await startOfApp(null); // the page starts signed out
    const alice = await openAccount(h.server, h.alice, before.profile); // and Alice signs in

    expect(alice.cache.durable, "her copy is opened at her sign-in").toBe(true);
    expect(heldAtServer(h.server, waiting), "what waited in it is sent").toEqual(waiting);
    lock(alice);
  }, 60_000);
});
