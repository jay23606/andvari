// The popup's question before it fills a login saved for another site: it is named by its question, Tab stays inside it
// while it is open, and when Fill, Cancel or Escape closes it the focus goes back to the press that asked. Closing the
// login's view takes the question with it.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

type El = Record<string, unknown>;
const kids = (e: El): El[] => (e.children as El[] | undefined) ?? [];
const attr = (e: El, name: string): string | null => (e.getAttribute as (n: string) => string | null)(name);
const find = (e: El, ok: (x: El) => boolean): El | undefined => {
  if (ok(e)) return e;
  for (const k of kids(e)) {
    const hit = find(k, ok);
    if (hit) return hit;
  }
  return undefined;
};
const fire = (e: El, type: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => Promise<unknown>)(type, props);
const focus = (e: El) => (e.focus as () => void)();
const bubble = (e: El, type: string, props: Record<string, unknown> = {}) =>
  (e.bubble as (t: string, p: Record<string, unknown>) => Promise<{ prevented: boolean; stopped: boolean }>)(type, props);
const questions = (placed: El[]) => placed.filter((e) => attr(e, "role") === "alertdialog");

const PAGE = "https://login.example.com";
const question = { savedFor: "bank.example", page: PAGE, domain: null, confirm: "yes-l1" };
const login = { itemId: "l1", name: "Bank", username: "alice", uris: ["https://bank.example"], siteMatch: false, hasTotp: false, readOnly: false };

/** Whether the worker has locked: Lock in the popup asks it to, and the next status says so. */
let locked = false;
const answer: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: "https://vault.example", trustedStore: true, block: null };
    case "lock":
      locked = true;
      return { ok: true };
    case "status":
      return locked ? lockedStatus : { ...lockedStatus, unlocked: true, count: 1, email: "alice@example.com" };
    case "matches":
      return { locked: false, matches: [] };
    case "allItems":
      return { locked: false, items: [login] };
    case "cardItems":
      return { locked: false, items: [] };
    case "cardFillOffers":
      return { fillable: false, origin: null, frames: [], pageFormOnly: false };
    case "fillFromPopup":
      return msg["confirmedOtherSite"] === undefined ? { needsConfirm: question } : { ok: true };
    default:
      return undefined;
  }
};

/** Draws the popup, opens the login's view and presses its Fill (focused first, as a keyboard user does). */
async function asked() {
  locked = false;
  const p = await drawPopup(answer);
  await p.settle(200);
  const row = find(p.byId("all-list"), (e) => e.className === "item");
  assert.ok(row, "the login is listed");
  await fire(row, "click");
  await p.settle(40);
  const opener = find(p.byId("detail-body"), (e) => e.className === "primary detail-fill");
  assert.ok(opener, "the login's view has Fill");
  focus(opener);
  await fire(opener, "click");
  await p.settle(40);
  const boxes = p.created().filter((e) => attr(e, "role") === "alertdialog");
  assert.equal(boxes.length, 1, "one question is drawn");
  const box = boxes[0]!;
  const buttons = kids(box).filter((k) => k.type === "button");
  const fill = buttons.find((b) => b.textContent === fillApproved(T.FILL_ON, PAGE));
  const cancel = buttons.find((b) => b.textContent === T.CANCEL);
  assert.ok(fill && cancel, "the question has Fill and Cancel");
  return { p, opener, box, fill: fill!, cancel: cancel! };
}

test("the question is named by its own words", async () => {
  const { p, box } = await asked();
  try {
    const id = attr(box, "aria-labelledby");
    assert.ok(id, "the question names its label");
    const named = kids(box).find((k) => k.id === id);
    assert.ok(named, "the label is the question's own paragraph");
    assert.equal(named!.textContent, fillApproved(T.FILL_OTHER_SITE, question.savedFor, question.page));
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("while the question is open, Tab and Shift+Tab stay on its two presses", async () => {
  const { p, box, fill, cancel } = await asked();
  try {
    assert.equal(p.page.active, cancel, "Cancel takes the focus when the question opens");
    await fire(box, "keydown", { key: "Tab", shiftKey: false });
    assert.equal(p.page.active, fill, "Tab from the last press goes to the first");
    await fire(box, "keydown", { key: "Tab", shiftKey: true });
    assert.equal(p.page.active, cancel, "Shift+Tab from the first press goes to the last");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("Cancel closes the question and gives the focus back to the press that asked", async () => {
  const { p, opener, cancel } = await asked();
  try {
    await fire(cancel, "click");
    await p.settle(20);
    assert.equal(p.page.active, opener);
    assert.equal(p.sent.filter((m) => m.type === "fillFromPopup" && m["confirmedOtherSite"] !== undefined).length, 0, "nothing is filled");
  } finally {
    p.dispose();
  }
});

test("Fill closes the question, fills with the person's yes, and gives the focus back to the press that asked", async () => {
  const { p, opener, fill } = await asked();
  try {
    await fire(fill, "click");
    await p.settle(40);
    assert.equal(p.page.active, opener);
    assert.deepEqual(
      p.sent.filter((m) => m.type === "fillFromPopup" && m["confirmedOtherSite"] !== undefined).map((m) => m["confirmedOtherSite"]),
      [question.confirm],
    );
  } finally {
    p.dispose();
  }
});

test("Escape inside the question cancels it, gives the focus back to the press that asked, and the login stays open", async () => {
  const { p, opener, box } = await asked();
  try {
    assert.deepEqual(questions(p.placed()), [box], "the question is drawn");
    const said = await bubble(box, "keydown", { key: "Escape" });
    await p.settle(20);
    assert.deepEqual(said, { prevented: true, stopped: true }, "the question keeps the key to itself");
    assert.deepEqual(questions(p.placed()), [], "the question is gone");
    assert.equal(p.page.active, opener, "the focus is back on the press that asked");
    assert.equal(p.byId("detail").hidden, false, "the login's view stays open");
    assert.equal(p.sent.filter((m) => m.type === "fillFromPopup" && m["confirmedOtherSite"] !== undefined).length, 0, "nothing is filled");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("closing the login's view with Back while the question is open takes the question with it", async () => {
  const { p } = await asked();
  try {
    assert.equal(questions(p.placed()).length, 1, "the question is drawn");
    assert.equal(p.byId("detail").hidden, false, "the login's view is open");
    await fire(p.byId("detail-back"), "click");
    await p.settle(20);
    assert.equal(p.byId("detail").hidden, true, "the login's view is closed");
    assert.deepEqual(questions(p.placed()), [], "no question is left behind");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("locking while the question is open closes the login's view and takes the question with it", async () => {
  const { p } = await asked();
  try {
    assert.equal(questions(p.placed()).length, 1, "the question is drawn");
    assert.equal(p.byId("detail").hidden, false, "the login's view is open");
    await fire(p.byId("lock"), "click");
    await p.drawnWhen(() => p.sent.some((m) => m.type === "lock") && p.byId("detail").hidden === true, "the view after the lock");
    await p.settle(20);
    assert.equal(p.byId("detail").hidden, true, "the login's view is closed");
    assert.deepEqual(questions(p.placed()), [], "no question is left behind");
    assert.equal(p.sent.filter((m) => m.type === "fillFromPopup" && m["confirmedOtherSite"] !== undefined).length, 0, "nothing is filled");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});
