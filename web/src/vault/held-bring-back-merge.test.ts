import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, SHARED, U } from "../ui/offline-copy-held.testkit";
import { bringHeldBack, HeldOnlyCache, heldStoreExists, type HeldVaultRecord, openVaultCache, type VaultCache } from "./idbcache";

/**
 * A copy that is on again takes back the held copies kept apart in the held store (idbcache bringHeldBack). Where the copy
 * already holds a copy of the same vault (a removal whose deletion was held up left the copy beside the held store, and
 * the held store's copy was written later, with one more parked change), the newer parked change is kept: no parked
 * change is dropped. Only what was brought back leaves the held store.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

const parkedIn = (h: HeldVaultRecord | null): string[] => (h?.parked ?? []).map((m) => m.mutationId).sort();

describe("the copy and the held store both hold a copy of one vault", () => {
  it("the held store's newer parked change is kept in the copy, and the held store goes once all is brought back", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)])]);
    const cache = await openVaultCache(U);
    try {
      await bringHeldBack(U, cache);
      expect(parkedIn(await cache.getHeld(SHARED)), "both parked changes are in the copy").toEqual(["p1", "p2"]);
    } finally {
      cache.close();
    }
    expect(await heldStoreExists(U), "everything was brought back").toBe(false);
  });

  it("a held copy that could not be brought back stays in the held store; only the one brought back leaves it", async () => {
    const OTHER = "vault-shared-other";
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)]), heldCopy(OTHER, [change("o1", OTHER)])]);
    const real = await openVaultCache(U);
    // The copy refuses the write of OTHER's copy (a write the browser failed): it is not brought back.
    const cache = new Proxy(real, {
      get(target, prop, receiver) {
        if (prop === "putHeld") {
          return async (h: HeldVaultRecord) => {
            if (h.vault.vaultId === OTHER) throw new DOMException("the write failed", "UnknownError");
            return target.putHeld(h);
          };
        }
        const v = Reflect.get(target, prop, receiver) as unknown;
        return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(target) : v;
      },
    }) as VaultCache;
    try {
      await bringHeldBack(U, cache);
      expect(parkedIn(await real.getHeld(SHARED)), "SHARED's parked changes are in the copy").toEqual(["p1", "p2"]);
      expect(await real.getHeld(OTHER), "OTHER was not brought back").toBeNull();
    } finally {
      real.close();
    }
    const left = new HeldOnlyCache(U);
    expect((await left.heldVaults()).map((h) => h.vault.vaultId), "only OTHER stays in the held store").toEqual([OTHER]);
    expect(parkedIn(await left.getHeld(OTHER))).toEqual(["o1"]);
  });
});
