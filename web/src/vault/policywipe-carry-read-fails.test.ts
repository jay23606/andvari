import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy and the held store live
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { change, copyAtRest, freshBrowser, heldCopy, parkedAtRest, ruleForbids, SHARED, tabOfU, takesAll, U } from "../ui/offline-copy-held.testkit";
import { readWaiting } from "./idbcache";

/**
 * Before a server's rule removes the copy, the held copies in it are kept apart (idbcache carryHeld). Where a read inside
 * the copy that opened fails, nothing can be kept apart, so nothing is removed: the copy stays, with its held copies and
 * the changes parked in them, and the rule's next read tries again. Only that case: a copy that cannot be opened at all
 * keeps its road as before (restore-stop-rules-jump.test.ts), and so does a copy of another schema or with missing
 * stores, said as "cannot tell" (policywipe.test.ts).
 */

beforeEach(() => {
  freshBrowser();
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** The browser fails the one read of the copy that keeps its held copies apart (it alone reads grants, items and the queue together). */
function failTheCarryRead(): void {
  const transaction = IDBDatabase.prototype.transaction;
  vi.spyOn(IDBDatabase.prototype, "transaction").mockImplementation(function (this: IDBDatabase, names: string | string[], mode?: IDBTransactionMode) {
    const list = Array.isArray(names) ? names : [names];
    if (list.includes("grants") && list.includes("items") && list.includes("queue") && list.includes("held")) throw new DOMException("the read failed", "UnknownError");
    return transaction.call(this, names, mode);
  });
}

describe("a read inside the copy that opened fails while its held copies are kept apart", () => {
  it("nothing is removed: the copy stays with its held copy and its parked change", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    failTheCarryRead();
    const notice = await ruleForbids(tabOfU(takesAll));
    expect(notice, "nothing is said: nothing was removed").toBeNull();
    expect((await readWaiting(U)).kind, "the copy is still there").toBe("read");
    vi.restoreAllMocks();
    expect(await parkedAtRest(), "the held copy and its parked change are still at rest").toEqual(["p1"]);
  });

  it("control: read as it should be, the held copy is kept apart and the copy goes", async () => {
    await copyAtRest({ held: [heldCopy(SHARED, [change("p1", SHARED)])] });
    const notice = await ruleForbids(tabOfU(takesAll));
    expect({ held: notice?.held, parked: notice?.parked }).toEqual({ held: 1, parked: 1 });
    expect((await readWaiting(U)).kind, "the copy is gone").toBe("none");
    expect(await parkedAtRest()).toEqual(["p1"]);
  });
});
