// node --test. The held-copies line in the popup's sign-out confirm (a sign-out deletes the copies still being sent),
// drawn (testing/popupkit.ts): at the first click, the conflict copies held unsent in this browser (Res<"status">.conflictCopiesWaiting, sealed or in memory only) get their own line,
// beside the captured-logins line when both apply; with neither, the plain confirm as before.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { signOutCopiesLine, unsavedCapturesLine } from "./unsavedarm.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const fire = (e: Record<string, unknown>, type: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => Promise<unknown>)(type, props);

function openWorker(captures: number, copies: number): Answer {
  return (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: true, email: "alice@example.com", unsavedCaptures: captures, conflictCopiesWaiting: copies };
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "signOut":
        return { ok: true };
      default:
        return undefined;
    }
  };
}

test("the sign-out confirm's held-copies lines, byte for byte: one copy, several, none", () => {
  assert.equal(signOutCopiesLine(1), "andvari is still sending 1 copy of a change made elsewhere. Signing out deletes the copy; that change is still in the item's history in the web vault and the andvari apps.");
  assert.equal(signOutCopiesLine(3), "andvari is still sending 3 copies of changes made elsewhere. Signing out deletes the copies; those changes are still in the items' history in the web vault and the andvari apps.");
  assert.equal(signOutCopiesLine(0), null);
});

for (const [captures, copies] of [[0, 1], [0, 2], [2, 1], [1, 3], [1, 0], [0, 0]] as const) {
  test(`the sign-out's first click: ${captures} captures, ${copies} held copies`, async () => {
    const p = await drawPopup(openWorker(captures, copies));
    try {
      await p.settle(200);
      assert.deepEqual(p.errors, []);
      assert.equal(p.byId("unlocked").hidden, false);
      await fire(p.byId("sign-out"), "click");
      await p.settle(40);
      assert.equal(p.byId("sign-out").textContent, T.SIGN_OUT_CONFIRM, "armed, nothing signed out");
      assert.equal(p.sent.filter((m) => m.type === "signOut").length, 0);
      const parts = [T.SIGN_OUT_EXPLAINED];
      if (captures > 0) parts.push(unsavedCapturesLine("signout", captures, true)!);
      if (copies > 0) parts.push(copies === 1 ? T.SIGN_OUT_COPIES_ONE : fillApproved(T.SIGN_OUT_COPIES_MANY, String(copies)));
      assert.equal(textOf(p.byId("msg")), parts.join(" "), "the captures line, then the copies line beside it");
      await fire(p.byId("sign-out"), "click");
      await p.settle(40);
      assert.equal(p.sent.filter((m) => m.type === "signOut").length, 1, "the second click over the same count signs out");
    } finally {
      p.dispose();
    }
  });
}
