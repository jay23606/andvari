// node --test. The held-copies line in the popup's lock confirm (a lock deletes the copies andvari can't store in this
// browser), drawn (testing/popupkit.ts): at the first click, only the conflict copies held in this worker's memory only (Res<"status">.copiesWaiting with inMemoryOnly) are counted and get
// their own line, beside the captured-logins line when both apply. A sealed copy outlives a lock: it is never counted,
// so with no capture and no memory-only copy the first click locks. The captures line counts only captures.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { lockCopiesLine, unsavedCapturesLine } from "./unsavedarm.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const fire = (e: Record<string, unknown>, type: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => Promise<unknown>)(type, props);

function openWorker(captures: number, sealed: number, memoryOnly: number): Answer {
  const copiesWaiting = [...Array.from({ length: sealed }, () => ({ kind: "save", itemName: "shop", inMemoryOnly: false })), ...Array.from({ length: memoryOnly }, () => ({ kind: "save", itemName: "bank", inMemoryOnly: true }))];
  return (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: true, email: "alice@example.com", unsavedCaptures: captures, conflictCopiesWaiting: sealed + memoryOnly, copiesWaiting, heldInMemoryOnly: memoryOnly > 0 };
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "lock":
        return { ok: true };
      default:
        return undefined;
    }
  };
}

test("the lock confirm's held-copies lines, byte for byte: one copy, several, none", () => {
  assert.equal(lockCopiesLine(1), "andvari is still sending 1 copy of a change made elsewhere, and can't store it in this browser. Locking deletes the copy; that change is still in the item's history in the web vault and the andvari apps.");
  assert.equal(lockCopiesLine(2), "andvari is still sending 2 copies of changes made elsewhere, and can't store them in this browser. Locking deletes the copies; those changes are still in the items' history in the web vault and the andvari apps.");
  assert.equal(lockCopiesLine(0), null);
});

for (const [captures, sealed, memoryOnly] of [[0, 1, 0], [0, 3, 0], [0, 0, 1], [0, 1, 2], [2, 1, 1], [1, 2, 0], [0, 0, 0]] as const) {
  test(`the lock's first click: ${captures} captures, ${sealed} sealed copies, ${memoryOnly} held in memory only`, async () => {
    const p = await drawPopup(openWorker(captures, sealed, memoryOnly));
    try {
      await p.settle(200);
      assert.deepEqual(p.errors, []);
      assert.equal(p.byId("unlocked").hidden, false);
      await fire(p.byId("lock"), "click");
      await p.settle(40);
      const locks = () => p.sent.filter((m) => m.type === "lock").length;
      if (captures + memoryOnly === 0) {
        assert.equal(locks(), 1, "a sealed copy is never counted at a lock: the first click locks");
        return;
      }
      assert.equal(p.byId("lock").textContent, T.LOCK_CONFIRM, "armed, nothing locked");
      assert.equal(locks(), 0);
      const parts: string[] = [];
      if (captures > 0) parts.push(unsavedCapturesLine("lock", captures, true)!);
      if (memoryOnly > 0) parts.push(memoryOnly === 1 ? T.LOCK_COPIES_ONE : fillApproved(T.LOCK_COPIES_MANY, String(memoryOnly)));
      // The confirm's lines come first; the result line's waiting-copy lines (the stored-copy and the memory-only lines) may follow them.
      const said = textOf(p.byId("msg"));
      assert.ok(said.startsWith(parts.join(" ")), `the captures line counts only captures, then the memory-only copies line beside it: ${said}`);
      const total = captures + sealed + memoryOnly;
      if (total !== captures) assert.ok(!said.includes(unsavedCapturesLine("lock", total, true)!), "no held copy is counted as a capture");
      await fire(p.byId("lock"), "click");
      await p.settle(40);
      assert.equal(locks(), 1, "the second click over the same count locks");
    } finally {
      p.dispose();
    }
  });
}
