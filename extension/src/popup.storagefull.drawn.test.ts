// node --test. The popup's second line under a waiting conflict copy's line, drawn (testing/popupkit.ts): while the copy's
// last refusal was quota_exceeded (Res<"status">.copiesWaiting with storageFull), the storage-full line follows the
// waiting line: the YOURS form for the personal vault or a vault this account owns, the THEIRS form otherwise. Without
// it, the waiting line stands alone. The page's toast is told no reason (CopyToast), so it never says this line.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { copyStorageFullLine, copyToastLine, copyWaitsLine } from "./saveoffer.ts";
import type { CopyWaits } from "./messages.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

function openWorker(copiesWaiting: CopyWaits[]): Answer {
  return (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: true, email: "alice@example.com", conflictCopiesWaiting: copiesWaiting.length, copiesWaiting, heldInMemoryOnly: false };
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      default:
        return undefined;
    }
  };
}

test("the storage-full lines, byte for byte; none without the reason, and never on the toast", () => {
  assert.equal(T.COPY_WAITS_STORAGE_FULL_YOURS, "The copy is waiting because you're out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash in the web vault or the andvari apps, or ask the operator for more space.");
  assert.equal(T.COPY_WAITS_STORAGE_FULL_THEIRS, "The copy is waiting because the vault's owner is out of space on this server: ask them to free up space.");
  assert.equal(copyStorageFullLine({ kind: "save", itemName: "shop", inMemoryOnly: false }), null);
  for (const inMemoryOnly of [false, true]) assert.ok(!copyToastLine({ state: "waits", inMemoryOnly }).includes("out of space"), "the toast has no such words");
});

const cases: [string, CopyWaits["storageFull"], string | null][] = [
  ["the YOURS line under it", "yours", T.COPY_WAITS_STORAGE_FULL_YOURS],
  ["the THEIRS line under it", "theirs", T.COPY_WAITS_STORAGE_FULL_THEIRS],
  ["no storage-full line without the reason", undefined, null],
];
for (const [what, storageFull, line] of cases) {
  test(`the popup draws a waiting copy's line with ${what}`, async () => {
    const c: CopyWaits = { kind: "save", itemName: "shop", inMemoryOnly: false, ...(storageFull !== undefined ? { storageFull } : {}) };
    const p = await drawPopup(openWorker([c]));
    try {
      await p.settle(200);
      assert.deepEqual(p.errors, []);
      const said = textOf(p.byId("msg"));
      const waits = copyWaitsLine(c);
      assert.ok(said.includes(waits), `the waiting line: ${said}`);
      if (line === null) {
        assert.ok(!said.includes(T.COPY_WAITS_STORAGE_FULL_YOURS) && !said.includes(T.COPY_WAITS_STORAGE_FULL_THEIRS), `no storage-full line: ${said}`);
      } else {
        assert.ok(said.indexOf(line) > said.indexOf(waits), `the storage-full line follows the waiting line: ${said}`);
        const other = line === T.COPY_WAITS_STORAGE_FULL_YOURS ? T.COPY_WAITS_STORAGE_FULL_THEIRS : T.COPY_WAITS_STORAGE_FULL_YOURS;
        assert.ok(!said.includes(other), `and only its own form: ${said}`);
      }
    } finally {
      p.dispose();
    }
  });
}
