import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fill, UNSENT_LOST_MANY } from "./copy";
import { readWaiting } from "../vault/idbcache";
import { change, copyAtRest, freshBrowser, heldCopy, heldStoreWith, PERSONAL, ruleForbids, SHARED, tabOfU, takesAll, U } from "./offline-copy-held.testkit";
import { earlierCopyOf, unsentChangeCount } from "./session";
import { SIGN_OUT_QUESTION, signOutAsk } from "./SignOutLink";
import { forgetServerAsk } from "./Welcome";

/**
 * After a server's rule removed the copy and kept a held copy apart from it, the asks before the account's own ends (a
 * sign-out, "Forget this server", "Forget the earlier account on this device") count the held store as well as the copy:
 * its held copies are a copy kept here, and the changes parked with them are changes not sent. A held store with anything
 * in it is never deleted without the question, at the count of now.
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

/** The rule removed U's copy; a held copy with [parked] changes stays apart from it. */
async function heldAfterTheRule(parked: string[]): Promise<void> {
  await copyAtRest({ held: [heldCopy(SHARED, parked.map((id) => change(id, SHARED)))], queued: [change("w1", PERSONAL)] });
  const notice = await ruleForbids(tabOfU(takesAll));
  expect({ held: notice?.held, parked: notice?.parked, unsent: notice?.unsent }, "rig: the rule's notice").toEqual({ held: 1, parked: parked.length, unsent: 0 });
  expect((await readWaiting(U)).kind, "rig: the copy itself is gone").toBe("none");
}

describe("a held copy with 2 parked changes, the copy itself removed by the rule", () => {
  it("the count before an account's end says the 2 changes", async () => {
    await heldAfterTheRule(["p1", "p2"]);
    expect(await unsentChangeCount(U)).toBe(2);
  });

  it("the sign-out asks, at 2", async () => {
    await heldAfterTheRule(["p1", "p2"]);
    const ask = await signOutAsk(U);
    expect(ask, "the sign-out asks first").not.toBeNull();
    expect(ask!.unsent).toBe(2);
    expect(ask!.text).toContain(fill(UNSENT_LOST_MANY, "2"));
  });

  it("'Forget this server' asks, at 2", async () => {
    await heldAfterTheRule(["p1", "p2"]);
    const ask = await forgetServerAsk(U);
    expect(ask, "the forgetting asks first").not.toBeNull();
    expect(ask!.unsent).toBe(2);
  });

  it("'Forget the earlier account' says a copy is kept, with 2 changes not sent", async () => {
    await heldAfterTheRule(["p1", "p2"]);
    const kept = await earlierCopyOf(U);
    expect({ kept: kept.kept, unsent: kept.unsent }).toEqual({ kept: true, unsent: 2 });
  });
});

describe("a held copy with no parked change, the copy itself removed by the rule", () => {
  it("the sign-out still asks (a copy is kept here), with no count of changes", async () => {
    await heldAfterTheRule([]);
    const ask = await signOutAsk(U);
    expect(ask, "the sign-out asks first").not.toBeNull();
    expect(ask).toEqual({ text: SIGN_OUT_QUESTION, unsent: 0 });
  });

  it("'Forget the earlier account' says a copy is kept", async () => {
    await heldAfterTheRule([]);
    const kept = await earlierCopyOf(U);
    expect({ kept: kept.kept, unsent: kept.unsent }).toEqual({ kept: true, unsent: 0 });
  });
});

describe("control: one change kept both in the copy and in the held store is counted once", () => {
  it("a removal whose deletion was held up left the copy beside the held store: 2 changes, not 4", async () => {
    const held = heldCopy(SHARED, [change("p1", SHARED), change("p2", SHARED)]);
    await copyAtRest({ held: [held] });
    await heldStoreWith([held]);
    expect(await unsentChangeCount(U)).toBe(2);
    expect((await earlierCopyOf(U)).unsent).toBe(2);
  });
});
