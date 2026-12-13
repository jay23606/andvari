import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { heldStoreExists, readWaiting } from "../vault/idbcache";
import { change, copyAtRest, freshBrowser, heldCopy, parkedAtRest, PERSONAL, ruleForbids, SHARED, tabOfU, takesAll, U, unreachable } from "./offline-copy-held.testkit";
import { applyOrgOfflineCachePolicy, finishWaitingTurnOff, turnOffWaits, turnOwnOfflineCopyOff } from "./session";

/**
 * The account's own turn-off of its offline copy never takes the held store: the held copies a server's rule kept apart
 * from the copy, and the changes parked with them, go only with the account's own ends (a sign-out, a deletion,
 * forgetting the server, forgetting the earlier account), each asked at a count that includes them. A removal by the
 * server's rule also ends a turn-off that was waiting for the copy's changes to be sent: the copy it was waiting on is gone.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("a turn-off asked while offline, then the server's rule removes the copy", () => {
  it("the held copy and its 2 parked changes are still there after the next online opening: nothing held or parked is deleted, uncounted or unasked", async () => {
    // A's copy: a removed shared vault's copy held with 2 parked changes, and 1 change waiting to be sent.
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)])], queued: [change("w1", PERSONAL)] });
    // A turns the copy off while the server can't be reached: nothing is removed, and the turn-off waits.
    const off = await turnOwnOfflineCopyOff(U, tabOfU(unreachable));
    expect({ gone: off.gone, tried: off.tried, unreachable: off.unreachable }, "rig: offline, nothing is removed").toEqual({ gone: false, tried: true, unreachable: true });
    expect(turnOffWaits(U), "rig: the turn-off waits for the next opening").toBe(true);

    // The household server then forbids offline copies: the copy goes, the held copy is kept apart with its parked changes.
    const notice = await ruleForbids(tabOfU(takesAll));
    expect({ held: notice?.held, parked: notice?.parked }, "rig: the notice says 1 held copy and 2 changes that stay with it").toEqual({ held: 1, parked: 2 });
    expect((await readWaiting(U)).kind, "rig: the copy itself is gone").toBe("none");
    expect(await parkedAtRest(), "rig: the parked changes are kept at rest").toEqual(["p1", "p2"]);
    expect(turnOffWaits(U), "the rule's removal ends the turn-off that waited on the copy").toBe(false);

    // A's next online opening (App finishTurnOffAtOpening): no turn-off waits, so nothing runs and nothing goes.
    const atOpening = await finishWaitingTurnOff(U, tabOfU(takesAll));
    expect(atOpening, "no waiting turn-off runs at the opening").toBeNull();
    expect(await heldStoreExists(U), "the held store is still there").toBe(true);
    expect(await parkedAtRest(), "the 2 parked changes are still there").toEqual(["p1", "p2"]);
  });
});

describe("the account's own turn-off and the held store", () => {
  it("a turn-off that removes the copy leaves the held store and its parked changes where they are", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    await ruleForbids(tabOfU(takesAll));
    expect(await heldStoreExists(U), "rig: the rule kept the held copy apart from the copy").toBe(true);
    // The rule is lifted, and a copy is made again before the account's own turn-off runs.
    await applyOrgOfflineCachePolicy(true, U);
    await copyAtRest({ queued: [change("w1", PERSONAL)] });
    const off = await turnOwnOfflineCopyOff(U, tabOfU(takesAll));
    expect({ gone: off.gone, sent: off.sent, notSent: off.notSent }, "rig: the waiting change was sent and the copy removed").toEqual({ gone: true, sent: 1, notSent: 0 });
    expect(await heldStoreExists(U), "the own turn-off never takes the held store").toBe(true);
    expect(await parkedAtRest(), "its parked change is still there").toEqual(["p1"]);
  });
});
