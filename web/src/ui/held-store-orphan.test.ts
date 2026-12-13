import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { heldStoreExists } from "../vault/idbcache";
import { OLD_BROWSER_WIDE_NO } from "./offline-copy-per-account.testkit";
import { change, DAY, freshBrowser, heldCopy, heldStoreWith, heldVaultsAtRest, SHARED, U } from "./offline-copy-held.testkit";
import { gatedCache } from "./opensession";
import { copyChosenHere, keepCopyWithWaitingChanges } from "./session";

/**
 * A held store is never left where nothing reads it and nothing ends it. An account hidden by an earlier version's
 * browser-wide no, with no answer of its own here, gets no copy and no held copies at its opening. Where changes are
 * parked with its held copies, the held store counts as changes waiting: the old no does not hide it, and the opening
 * reads it. Held copies with no change parked in them end on their day, as a held copy in the copy does: at the account's
 * opening (and at every start of the app), a held copy past its day with nothing parked in it is removed, and the held
 * store with it once it holds nothing.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

/** U opted in here before an earlier version's browser-wide no, and gave no answer of its own since. */
function hiddenByTheOldNo(): void {
  localStorage.setItem(`andvari.cacheOptIn.${U}`, String(Date.now()));
  localStorage.setItem(OLD_BROWSER_WIDE_NO, "1");
  expect(copyChosenHere(U), "rig: the old no hides U's copy").toBe(false);
}

describe("an account hidden by the old browser-wide no, with a held store and no copy", () => {
  it("changes parked with its held copies count as changes waiting: its copy is not shut out", async () => {
    hiddenByTheOldNo();
    await heldStoreWith([heldCopy(SHARED, [change("p1", SHARED)])]);
    await keepCopyWithWaitingChanges(U);
    expect(copyChosenHere(U), "the held store's parked change keeps the account's copy from being hidden").toBe(true);
  });

  it("a held copy past its day with nothing parked in it is removed at the account's opening, and the held store with it", async () => {
    hiddenByTheOldNo();
    await heldStoreWith([heldCopy(SHARED, [], Date.now() - DAY)]);
    const cache = await gatedCache(U);
    cache.close();
    expect(await heldStoreExists(U), "the held store ended with its last held copy").toBe(false);
  });

  it("control: a held copy within its days, or one with a change parked in it, stays", async () => {
    hiddenByTheOldNo();
    const KEPT = "vault-shared-within";
    await heldStoreWith([heldCopy(KEPT, []), heldCopy(SHARED, [change("p1", SHARED)], Date.now() - DAY)]);
    // The parked change releases the old no; the opening then reads the held store (the rule does not forbid here, so the
    // copy is made, and takes the held copies back).
    const cache = await gatedCache(U);
    cache.close();
    expect(await heldVaultsAtRest(), "both stay at rest").toEqual([SHARED, KEPT].sort());
  });
});
