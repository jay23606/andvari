import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { WireItem } from "../api/types";
import { copyAtRest, freshBrowser, heldCopy, heldStoreWith, SHARED, U } from "../ui/offline-copy-held.testkit";
import { bringHeldBack, HeldOnlyCache, heldStoreExists, type HeldVaultRecord, openVaultCache, type VaultCache } from "./idbcache";

/**
 * A copy that is on again takes back the held copies kept apart in the held store (idbcache bringHeldBack). Where the copy
 * holds a copy of the same vault, an item both hold is kept at its newer rev, as a parked change is kept once. A held copy
 * leaves the held store only when every item and every parked change of it is in the copy.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

const item = (itemId: string, rev: number): WireItem => ({ itemId, vaultId: SHARED, rev, createdAt: 1, updatedAt: rev, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob: `blob-${itemId}-${rev}` });
const withItems = (items: WireItem[]): HeldVaultRecord => ({ ...heldCopy(SHARED, []), items });
const revs = (h: HeldVaultRecord | null): string[] => (h?.items ?? []).map((i) => `${i.itemId}@${i.rev}`).sort();

describe("the copy and the held store both hold an item of one vault", () => {
  it("the held store's newer item is kept in the copy", async () => {
    await copyAtRest({ held: [withItems([item("x", 1)])] });
    await heldStoreWith([withItems([item("x", 3), item("y", 1)])]);
    const cache = await openVaultCache(U);
    try {
      await bringHeldBack(U, cache);
      expect(revs(await cache.getHeld(SHARED))).toEqual(["x@3", "y@1"]);
    } finally {
      cache.close();
    }
    expect(await heldStoreExists(U), "everything was brought back").toBe(false);
  });

  it("the copy's newer item is kept", async () => {
    await copyAtRest({ held: [withItems([item("x", 4)])] });
    await heldStoreWith([withItems([item("x", 2)])]);
    const cache = await openVaultCache(U);
    try {
      await bringHeldBack(U, cache);
      expect(revs(await cache.getHeld(SHARED))).toEqual(["x@4"]);
    } finally {
      cache.close();
    }
    expect(await heldStoreExists(U)).toBe(false);
  });

  it("a held copy with no parked change whose items were not brought back stays in the held store", async () => {
    await copyAtRest({ held: [withItems([item("x", 1)])] });
    await heldStoreWith([withItems([item("x", 3), item("y", 1)])]);
    const real = await openVaultCache(U);
    // The copy refuses the write of the merged copy (a write the browser failed): nothing of it is brought back.
    const cache = new Proxy(real, {
      get(target, prop, receiver) {
        if (prop === "putHeld") {
          return async () => {
            throw new DOMException("the write failed", "UnknownError");
          };
        }
        const v = Reflect.get(target, prop, receiver) as unknown;
        return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(target) : v;
      },
    }) as VaultCache;
    try {
      await bringHeldBack(U, cache);
      expect(revs(await real.getHeld(SHARED)), "the copy is as it was").toEqual(["x@1"]);
    } finally {
      real.close();
    }
    expect(revs(await new HeldOnlyCache(U).getHeld(SHARED)), "the held store keeps it").toEqual(["x@3", "y@1"]);
  });
});
