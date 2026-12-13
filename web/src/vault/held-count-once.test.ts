import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, PERSONAL, SHARED, U, vaultRow } from "../ui/offline-copy-held.testkit";
import { earlierCopyOf, unsentChangeCount } from "../ui/session";
import { heldStoreCount } from "./idbcache";

/**
 * Each parked change is counted once. A removal by a server's rule keeps a learned-removed vault's queued changes in the
 * held store and leaves them in the copy's queue until the copy is deleted; where that deletion is held up (another tab,
 * "blocked"), one change is in both. The held store's count leaves out a change the copy's queue holds too, as it leaves
 * out one the copy's holding area holds, so the counts said before an end name it once.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

const vaults = [vaultRow(PERSONAL, "personal"), vaultRow(SHARED, "shared")];

describe("a change queued in the copy and parked in the held store", () => {
  it("is counted once", async () => {
    await copyAtRest({ vaults, queued: [change("q1", SHARED)] });
    await heldStoreWith([heldCopy(SHARED, [change("q1", SHARED)])]);
    expect(await heldStoreCount(U)).toEqual({ held: 1, parked: 0 });
    expect(await unsentChangeCount(U)).toBe(1);
    expect((await earlierCopyOf(U)).unsent).toBe(1);
  });

  it("a change parked in the held store alone is still counted", async () => {
    await copyAtRest({ vaults, queued: [change("q1", SHARED)] });
    await heldStoreWith([heldCopy(SHARED, [change("q1", SHARED), change("p2", SHARED)])]);
    expect(await heldStoreCount(U)).toEqual({ held: 1, parked: 1 });
    expect(await unsentChangeCount(U)).toBe(2);
    expect((await earlierCopyOf(U)).unsent).toBe(2);
  });
});
