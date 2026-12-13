import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { change, copyAtRest, freshBrowser, heldCopy, PERSONAL, ruleForbids, SERVER, SHARED, SHARED_LIVE, tabOfU, takesAll, U, vaultRow } from "../ui/offline-copy-held.testkit";
import {
  fill,
  POLICY_WIPE_ALL_SENT,
  POLICY_WIPE_HELD_KEPT_ONE,
  POLICY_WIPE_HELD_UNSENT_ONE,
  POLICY_WIPE_SENT_FOR_YOUR_VAULTS,
  policyWipeText,
  SAVE_COPY_BEING_REMOVED,
  SAVE_COPY_REMOVAL_WAITS,
} from "../ui/copy";
import { copyRemovalText } from "../ui/saveerror";
import { copyRemovalRefusal, markCopyBeingRemoved } from "./policywipe";

/**
 * The words of a server's rule that removes the copy while held copies are kept apart. A removal that keeps changes
 * parked with the held copies never says every change was sent (they were never tried): it says the changes for the
 * vaults the person still has were sent, and the held lines follow. A change made while the removal is held, because
 * the server's answer about the vaults it no longer serves could not be read, is refused with a line that says the
 * browser waits to hear from the server ("later"), not that it removes the copy now.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("the notice of a removal that keeps changes parked with the held copies", () => {
  it("says the changes for the vaults you still have were sent, then the held lines", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    const notice = await ruleForbids(tabOfU(takesAll));
    expect({ unsent: notice?.unsent, unsure: notice?.unsure, held: notice?.held, parked: notice?.parked }, "rig").toEqual({ unsent: 0, unsure: 0, held: 1, parked: 1 });
    expect(policyWipeText(notice!)).toBe([fill(POLICY_WIPE_SENT_FOR_YOUR_VAULTS, SERVER), POLICY_WIPE_HELD_KEPT_ONE, POLICY_WIPE_HELD_UNSENT_ONE].join(" "));
  });

  it("control: with nothing parked, every change waiting in it was sent", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [])] });
    const notice = await ruleForbids(tabOfU(takesAll));
    expect({ unsent: notice?.unsent, held: notice?.held, parked: notice?.parked }, "rig").toEqual({ unsent: 0, held: 1, parked: 0 });
    expect(policyWipeText(notice!)).toBe([fill(POLICY_WIPE_ALL_SENT, SERVER), POLICY_WIPE_HELD_KEPT_ONE].join(" "));
  });
});

describe("a change made while the removal waits to hear from the server", () => {
  it("is refused with the line that says the browser waits to hear from the server", async () => {
    await copyAtRest({ vaults: [vaultRow(PERSONAL, "personal"), vaultRow(SHARED, "shared"), vaultRow(SHARED_LIVE, "shared")], cursor: 7, queued: [change("w1", PERSONAL)] });
    const notice = await ruleForbids(
      tabOfU(takesAll, async () => Promise.reject(new TypeError("Failed to fetch"))),
      { deleteWaitMs: 50, requestMs: 50 },
    );
    expect(notice, "rig: the removal is held, nothing said").toBeNull();
    expect(copyRemovalText(copyRemovalRefusal(U))).toBe(SAVE_COPY_REMOVAL_WAITS);
  });

  it("control: while a removal is under way, the change is refused as being removed now", () => {
    markCopyBeingRemoved(U);
    expect(copyRemovalText(copyRemovalRefusal(U))).toBe(SAVE_COPY_BEING_REMOVED);
  });
});
