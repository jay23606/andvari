// node --test. The popup's notice of items the per-item counter kept off, drawn (testing/popupkit.ts: popup.ts as the
// desktop bundle against a stand-in DOM): one line per vault and case from the status answer, a warning in the danger
// strip of the lines beside it and the plain notice in the calm plate, each a status line of text that ends with its
// Dismiss press; nothing drawn where nothing was kept off, for a line the person dismissed, or while the vault is locked;
// the popup opens at the top while a notice stands (the search takes the focus without scrolling); and the popup reads
// the notice from the status answer alone, so it sends the same messages with the notice as without it, and a press sends
// its own worker the dismissal and nothing else.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER } from "./itemcounter.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const EMAIL = "alice@example.com";
const P = "00000000-0000-4000-8000-0000000000a1";
const F = "00000000-0000-4000-8000-0000000000b2";
const N = "00000000-0000-4000-8000-0000000000c3";

/** The notices of one session, one per vault and case as the worker counts them: an older version in the personal vault,
 *  three items set aside in "Family", and a deleted item in a shared vault with no name to show. */
const NOTICES = [
  { vaultId: P, reason: ITEM_REPLAY_OLDER, count: 1, vaultName: T.VAULT_ROW_PERSONAL },
  { vaultId: F, reason: ITEM_REPLAY_OLDER, setAside: true, count: 3, vaultName: "Family" },
  { vaultId: N, reason: ITEM_REPLAY_DELETED, count: 1, vaultName: null },
];

/** A worker whose status answer is [status], at a server in force, with an open vault that holds no login or card. */
const worker =
  (status: Record<string, unknown>): Answer =>
  (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return status;
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
        return { locked: false, items: [] };
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "dismissItemReplay":
        return { ok: true };
      default:
        return undefined;
    }
  };

/** The popup drawn over [status]: its item-replay box as drawn (shown or not, each line's class, role and text, and what
 *  each line holds after its text), the types of the messages it sent, and the focus the search took as it opened. */
async function drawnOver(status: Record<string, unknown>) {
  const p = await drawPopup(worker(status));
  try {
    await p.settle(150);
    assert.deepEqual(p.errors, [], "the popup loaded");
    const box = p.byId("item-replay");
    const lines = (box.children as Record<string, any>[]).map((l) => ({ className: l.className, role: l.getAttribute("role"), text: l.textContent }));
    const presses = (box.children as Record<string, any>[]).map((l) => (l.children as Record<string, any>[]).map((b) => ({ type: b.type, className: b.className, text: b.textContent })));
    const search = p.byId("search");
    return { shown: box.hidden === false, lines, presses, sent: p.sent.map((m) => m.type), searchFocused: p.page.active === search, searchFocus: search.focusOptions as { preventScroll?: boolean } | null | undefined };
  } finally {
    p.dispose();
  }
}

test("each vault and case is one line in its tone: the older version and the set-aside items as warnings, the deleted item as a plain notice", async () => {
  const d = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES });
  assert.equal(d.shown, true);
  assert.deepEqual(d.lines, [
    { className: "must-change-strip grants-waiting", role: "status", text: fillApproved(T.ITEM_REPLAY_OLDER_VAULT_ONE, T.VAULT_ROW_PERSONAL) },
    { className: "must-change-strip grants-waiting", role: "status", text: fillApproved(T.ITEM_REPLAY_SET_ASIDE_VAULT_MANY, "3", "Family") },
    { className: "msg info item-replay-note", role: "status", text: T.ITEM_REPLAY_DELETED_ONE },
  ]);
});

test("each line ends with its Dismiss press: the approved word, in the link look, after the line's words", async () => {
  const d = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES });
  assert.equal(d.shown, true);
  const press = { type: "button", className: "link item-replay-dismiss", text: T.ITEM_REPLAY_DISMISS };
  assert.deepEqual(d.presses, [[press], [press], [press]]);
  assert.equal(T.ITEM_REPLAY_DISMISS, "Dismiss", "the web's word for the same notices");
});

test("a line the person dismissed is not drawn; the others are", async () => {
  const d = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES.map((n) => (n.vaultId === F ? { ...n, dismissed: true } : n)) });
  assert.deepEqual(
    d.lines.map((l) => l.text),
    [fillApproved(T.ITEM_REPLAY_OLDER_VAULT_ONE, T.VAULT_ROW_PERSONAL), T.ITEM_REPLAY_DELETED_ONE],
  );
  const all = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES.map((n) => ({ ...n, dismissed: true })) });
  assert.equal(all.shown, false, "every line dismissed: the box is hidden");
  assert.deepEqual(all.lines, []);
});

test("while a notice stands the popup opens at the top: the search takes the focus without scrolling; with none, as before", async () => {
  const d = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES });
  assert.equal(d.searchFocused, true, "the search has the focus, so typing searches at once");
  assert.equal(d.searchFocus?.preventScroll, true, "and took it without scrolling the notices out of the first view");
  const none = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [] });
  assert.equal(none.searchFocused, true);
  assert.notEqual(none.searchFocus?.preventScroll, true, "with no notice, the search takes the focus as it did before");
});

test("nothing is drawn where nothing was kept off, where every count is zero, or while the vault is locked", async () => {
  for (const [label, status] of [
    ["no notice", { ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [] }],
    ["no field at all", { ...lockedStatus, unlocked: true, email: EMAIL }],
    ["counts of zero", { ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [{ vaultId: P, reason: ITEM_REPLAY_OLDER, count: 0, vaultName: T.VAULT_ROW_PERSONAL }] }],
    ["locked", { ...lockedStatus, itemReplay: NOTICES }],
  ] as const) {
    const d = await drawnOver(status as Record<string, unknown>);
    assert.equal(d.shown, false, `${label}: the box is hidden`);
    assert.deepEqual(d.lines, [], `${label}: no line`);
  }
});

test("the popup reads the notice from the status answer alone: it sends the same messages with the notice as without it; a Dismiss press sends its own worker the dismissal of what the line showed, and nothing else", async () => {
  const withNotice = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES });
  const without = await drawnOver({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [] });
  assert.ok(withNotice.sent.includes("status"), "rig: the popup asked for the status");
  assert.deepEqual(withNotice.sent, without.sent);
  // The press, on the line of the three items set aside in "Family".
  const p = await drawPopup(worker({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: NOTICES }));
  try {
    await p.settle(150);
    const box = p.byId("item-replay");
    const line = (box.children as Record<string, any>[])[1]!;
    const press = (line.children as Record<string, any>[])[0];
    assert.ok(press !== undefined, "the line ends with its Dismiss press");
    const before = p.sent.length;
    await press.fire("click");
    await p.settle(60);
    // Copied out of the page's own realm, whose objects have another prototype.
    assert.deepEqual(
      p.sent.slice(before).map((m) => ({ ...m })),
      [{ type: "dismissItemReplay", vaultId: F, reason: ITEM_REPLAY_OLDER, setAside: true, count: 3 }],
      "only the dismissal, to the popup's own worker",
    );
    assert.deepEqual(
      (box.children as Record<string, any>[]).map((l) => l.textContent),
      [fillApproved(T.ITEM_REPLAY_OLDER_VAULT_ONE, T.VAULT_ROW_PERSONAL), T.ITEM_REPLAY_DELETED_ONE],
      "and that line is no longer drawn",
    );
    const next = ((box.children as Record<string, any>[])[1]!.children as Record<string, any>[])[0];
    assert.equal(p.page.active, next, "the focus goes to the next line's press");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});
