import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE } from "../vault/fakesyncserver.testkit";
import { household, OLD_BROWSER_WIDE_NO, oneMoreWaiting } from "./offline-copy-per-account.testkit";
import { copyChosenHere, keepCopyWithWaitingChanges, WIPE_OWED_PREFIX } from "./session";

/**
 * A start of the app on a browser that carries an earlier version's browser-wide no, where Alice's copy still holds a
 * change that waits and its wipe is owed (asked for here and not made yet: another tab held the copy open). The start's
 * step for copies with waiting changes never gives that copy back: it stays owed, and no yes is written for it.
 */

/** A vault id the waiting change names (the step never reads it). */
const SOME_VAULT = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  household();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the start's step for a copy with waiting changes", () => {
  it("leaves a copy whose wipe is owed as it is: no yes is written, and the copy stays closed", async () => {
    await oneMoreWaiting(ALICE, SOME_VAULT);
    localStorage.setItem(OLD_BROWSER_WIDE_NO, String(Date.now())); // left by an earlier version
    localStorage.setItem(WIPE_OWED_PREFIX + ALICE, String(Date.now())); // her copy's wipe, asked for and not made yet

    await keepCopyWithWaitingChanges(ALICE);

    expect(copyChosenHere(ALICE), "the copy is not given back").toBe(false);
    expect(localStorage.getItem(`andvari.cacheChoice.${ALICE}`), "no yes is written for it").toBeNull();
    expect(localStorage.getItem(WIPE_OWED_PREFIX + ALICE), "its wipe is still owed").not.toBeNull();
  });
});
