import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { change, copyAtRest, freshBrowser, heldVaultsAtRest, PERSONAL, ruleForbids, SHARED, SHARED_LIVE, tabOfU, takesAll, U, vaultRow } from "../ui/offline-copy-held.testkit";
import { heldStoreExists, readWaiting } from "./idbcache";
import { copyIsBeingRemoved, senderForCopy } from "./policywipe";

/**
 * Learn before delete: before a server's rule removes a copy that holds a shared vault, the browser asks the server once
 * which vaults it no longer serves, so the copy of such a vault is held, never wiped first. Where that read gives no
 * answer of what was removed since the copy's cursor (it fails, the server says the cursor is gone, no answer comes in
 * time, or the answer is a full list nobody asked for at a cursor above 0, which the store refuses as a possible
 * rollback), nothing is learned: the removal is held, as it is while the server's card waits. Nothing is sent, nothing
 * is removed, the copy stays closed for new changes, and the rule's next read tries again.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

/** U's copy: its own vault, a shared vault the server stopped serving to U, a change waiting for each, cursor 7. */
async function copyWithSharedVault(): Promise<void> {
  await copyAtRest({
    vaults: [vaultRow(PERSONAL, "personal"), vaultRow(SHARED, "shared"), vaultRow(SHARED_LIVE, "shared")],
    cursor: 7,
    queued: [change("w1", PERSONAL), change("s1", SHARED)],
  });
}

const never = (): Promise<never> => new Promise(() => {});

const roads: [string, (since: number) => Promise<{ removedGrants: readonly string[]; full?: boolean }>][] = [
  ["the read fails", async () => Promise.reject(new TypeError("Failed to fetch"))],
  ["the server says the cursor is gone (410)", async () => Promise.reject(new ApiError(410, "cursor_gone", "resync"))],
  ["no answer comes in time", never],
  ["the answer is a full list at a cursor above 0", async () => ({ full: true, removedGrants: [] })],
];

describe("the removal read gives no answer of what was removed: the removal is held", () => {
  for (const [road, sync] of roads) {
    it(`${road}: nothing is sent or removed, the copy stays closed, and nothing is said`, async () => {
      await copyWithSharedVault();
      const tab = tabOfU(takesAll, sync);
      const notice = await ruleForbids(tab, { deleteWaitMs: 50, requestMs: 50 });
      expect(notice, "nothing is said: nothing was removed").toBeNull();
      expect(tab.pushed, "nothing was sent").toEqual([]);
      const w = await readWaiting(U);
      expect(w.kind, "the copy is still there").toBe("read");
      expect(w.kind === "read" ? w.pending.map((m) => m.mutationId).sort() : null, "both changes still wait in it").toEqual(["s1", "w1"]);
      expect(await heldStoreExists(U), "nothing was carried apart").toBe(false);
      expect(copyIsBeingRemoved(U), "the copy stays closed for new changes").toBe(true);
    });
  }

  it("the rule's next read, answered this time, holds the removed vault and removes the copy", async () => {
    await copyWithSharedVault();
    expect(await ruleForbids(tabOfU(takesAll, async () => Promise.reject(new TypeError("Failed to fetch"))), { deleteWaitMs: 50, requestMs: 50 }), "rig: held").toBeNull();
    const tab = tabOfU(takesAll, async () => ({ removedGrants: [SHARED] }));
    const notice = await ruleForbids(tab, { deleteWaitMs: 50, requestMs: 50 });
    expect({ unsent: notice?.unsent, held: notice?.held, parked: notice?.parked }).toEqual({ unsent: 0, held: 1, parked: 1 });
    expect(tab.pushed.flat().map((m) => m.mutationId), "only the change for a vault still served was sent").toEqual(["w1"]);
    expect((await readWaiting(U)).kind, "the copy is gone").toBe("none");
    expect(await heldVaultsAtRest(), "the removed vault's copy is held").toEqual([SHARED]);
  });
});

describe("the sender's removal read refuses a full list", () => {
  it("as the store refuses an unsolicited full answer at a cursor above 0", async () => {
    await copyWithSharedVault();
    const tab = tabOfU(takesAll, async () => ({ full: true, removedGrants: [SHARED] }));
    const send = senderForCopy(tab.client, tab.wire, U, tab.mayWrite);
    await expect(send!.removedSince!(7)).rejects.toThrow();
  });

  it("control: an answer of what was removed since the cursor is read as it is", async () => {
    await copyWithSharedVault();
    const tab = tabOfU(takesAll, async () => ({ removedGrants: [SHARED] }));
    const send = senderForCopy(tab.client, tab.wire, U, tab.mayWrite);
    expect(await send!.removedSince!(7)).toEqual([SHARED]);
  });
});
