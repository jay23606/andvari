// node --test. The popup's notice of items the per-item counter kept off (itemreplay.ts): each case in each of its four
// forms, word for word the approved lines; an older version with the newer one held and an item set aside told apart; a
// deleted item that stays deleted the one plain line; one line per vault and case, never two notices added together;
// nothing for a count of zero, a reason the notice has no words for, or a line the person dismissed.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER, ITEM_REPLAY_OLDER_WON } from "./itemcounter.ts";
import { itemReplayLines } from "./itemreplay.ts";

const V = "00000000-0000-4000-8000-0000000000a1";
const W = "00000000-0000-4000-8000-0000000000b2";

const cases = [
  { label: "older, the newer version held", notice: { reason: ITEM_REPLAY_OLDER }, forms: [T.ITEM_REPLAY_OLDER_ONE, T.ITEM_REPLAY_OLDER_MANY, T.ITEM_REPLAY_OLDER_VAULT_ONE, T.ITEM_REPLAY_OLDER_VAULT_MANY], warn: true },
  { label: "set aside, nothing held", notice: { reason: ITEM_REPLAY_OLDER, setAside: true }, forms: [T.ITEM_REPLAY_SET_ASIDE_ONE, T.ITEM_REPLAY_SET_ASIDE_MANY, T.ITEM_REPLAY_SET_ASIDE_VAULT_ONE, T.ITEM_REPLAY_SET_ASIDE_VAULT_MANY], warn: true },
  { label: "deleted, it stays deleted", notice: { reason: ITEM_REPLAY_DELETED }, forms: [T.ITEM_REPLAY_DELETED_ONE, T.ITEM_REPLAY_DELETED_MANY, T.ITEM_REPLAY_DELETED_VAULT_ONE, T.ITEM_REPLAY_DELETED_VAULT_MANY], warn: false },
] as const;

for (const c of cases) {
  test(`${c.label}: each of the four forms, in its tone`, () => {
    const [one, many, vaultOne, vaultMany] = c.forms;
    assert.deepEqual(itemReplayLines([{ vaultId: V, count: 1, vaultName: null, ...c.notice }]), [{ text: one, warn: c.warn }], "one item, no vault name to show");
    assert.deepEqual(itemReplayLines([{ vaultId: V, count: 4, vaultName: null, ...c.notice }]), [{ text: fillApproved(many, "4"), warn: c.warn }], "more, no vault name to show");
    assert.deepEqual(itemReplayLines([{ vaultId: V, count: 1, vaultName: "Family", ...c.notice }]), [{ text: fillApproved(vaultOne, "Family"), warn: c.warn }], "one item in a named vault");
    assert.deepEqual(itemReplayLines([{ vaultId: V, count: 3, vaultName: "Family", ...c.notice }]), [{ text: fillApproved(vaultMany, "3", "Family"), warn: c.warn }], "more in a named vault");
    assert.deepEqual(itemReplayLines([{ vaultId: V, count: 2, ...c.notice }]), [{ text: fillApproved(many, "2"), warn: c.warn }], "a notice without a name is said without one");
  });
}

test("the filled lines are the approved words with the count and the name in place, and nothing else", () => {
  assert.equal(
    itemReplayLines([{ vaultId: V, reason: ITEM_REPLAY_OLDER, setAside: true, count: 3, vaultName: "Family" }])[0]!.text,
    "The server sent older versions of 3 items in \u201cFamily\u201d as if they were new, so andvari isn't showing or filling them in this browser. You can see the items' earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.",
  );
  assert.equal(
    itemReplayLines([{ vaultId: V, reason: ITEM_REPLAY_OLDER, count: 1, vaultName: null }])[0]!.text,
    "The server sent an older version of an item as if it were new. andvari didn't show it and kept the newer version it already had. You can see the item's earlier versions in the web vault or the andvari apps. The server may be misbehaving: if it happens again, ask the server's admin.",
  );
});

test("an older version with the newer one held and an item set aside, in the same vault, are two lines, each for its own case", () => {
  const lines = itemReplayLines([
    { vaultId: V, reason: ITEM_REPLAY_OLDER, count: 1, vaultName: "Family" },
    { vaultId: V, reason: ITEM_REPLAY_OLDER, setAside: true, count: 1, vaultName: "Family" },
  ]);
  assert.deepEqual(lines, [
    { text: fillApproved(T.ITEM_REPLAY_OLDER_VAULT_ONE, "Family"), warn: true },
    { text: fillApproved(T.ITEM_REPLAY_SET_ASIDE_VAULT_ONE, "Family"), warn: true },
  ]);
});

test("one line per vault and case, in the order each first came: the worker counts each item once, so a second notice of the same vault and case adds nothing to the first", () => {
  const lines = itemReplayLines([
    { vaultId: V, reason: ITEM_REPLAY_DELETED, count: 1, vaultName: "Family" },
    { vaultId: W, reason: ITEM_REPLAY_OLDER, count: 2, vaultName: null },
    { vaultId: V, reason: ITEM_REPLAY_DELETED, count: 2, vaultName: "Family" },
  ]);
  assert.deepEqual(lines, [
    { text: fillApproved(T.ITEM_REPLAY_DELETED_VAULT_MANY, "2", "Family"), warn: false },
    { text: fillApproved(T.ITEM_REPLAY_OLDER_MANY, "2"), warn: true },
  ]);
});

test("a line the person dismissed says nothing; the other lines are as they were", () => {
  assert.deepEqual(
    itemReplayLines([
      { vaultId: V, reason: ITEM_REPLAY_OLDER, count: 1, vaultName: "Family", dismissed: true },
      { vaultId: W, reason: ITEM_REPLAY_DELETED, count: 1, vaultName: null },
    ]),
    [{ text: T.ITEM_REPLAY_DELETED_ONE, warn: false }],
  );
});

test("nothing is told for no notice, a count of zero or below, or a reason the notice has no words for", () => {
  assert.deepEqual(itemReplayLines(undefined), []);
  assert.deepEqual(itemReplayLines([]), []);
  assert.deepEqual(itemReplayLines([{ vaultId: V, reason: ITEM_REPLAY_OLDER, count: 0, vaultName: "Family" }]), []);
  assert.deepEqual(itemReplayLines([{ vaultId: V, reason: ITEM_REPLAY_DELETED, count: -1, vaultName: null }]), []);
  assert.deepEqual(itemReplayLines([{ vaultId: V, reason: ITEM_REPLAY_OLDER_WON, count: 1, vaultName: null }]), []);
});
