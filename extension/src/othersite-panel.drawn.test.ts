// The popup's question before it fills a login saved for another site is drawn as the popup's panel: it spans the
// popup less 16 px on each side, sits 16 px under the header at the top of the scroll region, takes the palette's
// raised surface and its --edge hairline (never the browser's default border or the text's colour), and keeps 8 px
// between Fill and Cancel. Its role, its name and the focus on Cancel stay as they are.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const css = readFileSync(fileURLToPath(new URL("../popup.css", import.meta.url)), "utf-8");
const html = readFileSync(fileURLToPath(new URL("../popup.html", import.meta.url)), "utf-8");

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

const PAGE = "https://login.example.com";
const question = { savedFor: "bank.example", page: PAGE, domain: null, confirm: "yes-l1" };
const login = { itemId: "l1", name: "Bank", username: "alice", uris: ["https://bank.example"], siteMatch: false, hasTotp: false, readOnly: false };

const answer: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: "https://vault.example", trustedStore: true, block: null };
    case "status":
      return { ...lockedStatus, unlocked: true, count: 1, email: "alice@example.com" };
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

/**
 * Draws the popup, opens the login's view and presses its Fill. Every element placed next to the first block of the
 * scroll region is recorded with where it was placed.
 */
async function asked() {
  const p = await drawPopup(answer);
  await p.settle(200);
  const placedAtTop: [string, El][] = [];
  const first = p.byId("host-grant-cta");
  const place = first.insertAdjacentElement as (where: string, n: El) => El;
  first.insertAdjacentElement = (where: string, n: El) => (placedAtTop.push([where, n]), place(where, n));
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
  const cancel = buttons.find((b) => b.textContent === T.CANCEL);
  assert.ok(cancel, "the question has Cancel");
  return { p, box, cancel: cancel!, placedAtTop };
}

/** The declarations of the first rule in popup.css whose selector is exactly [selector]. */
function rule(selector: string): string {
  const at = css.search(new RegExp(`(^|\\n|\\})\\s*${selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\s*\\{`));
  assert.ok(at >= 0, `popup.css has a rule for ${selector}`);
  const open = css.indexOf("{", at + 1);
  return css.slice(open + 1, css.indexOf("}", open));
}

test("the question's box is the popup's panel and draws no border of its own", async () => {
  const { p, box } = await asked();
  try {
    assert.equal(box.className, "pop-panel");
    const inline = String((box.style as Record<string, unknown>).cssText ?? "");
    assert.doesNotMatch(inline, /border/, "no inline border, so the browser's default and the text's colour are never drawn");
    assert.equal(inline, "", "the panel's look comes from popup.css alone");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the question is placed at the top of the scroll region, under the header", async () => {
  const { p, box, placedAtTop } = await asked();
  try {
    assert.deepEqual(placedAtTop, [["beforebegin", box]]);
    assert.match(html, /\n    <div class="pop-scroll">\n(\s*<!--[\s\S]*?-->\s*)*\s*<button id="host-grant-cta"/, "the first block of the scroll region");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the question keeps its alertdialog role, its name and the focus on Cancel", async () => {
  const { p, box, cancel } = await asked();
  try {
    assert.equal(attr(box, "role"), "alertdialog");
    const id = attr(box, "aria-labelledby");
    assert.ok(id, "the question names its label");
    const named = kids(box).find((k) => k.id === id);
    assert.ok(named, "the label is the question's own paragraph");
    assert.equal(named!.textContent, fillApproved(T.FILL_OTHER_SITE, question.savedFor, question.page));
    assert.equal(p.page.active, cancel, "Cancel takes the focus when the question opens");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the panel spans the popup less 16 px a side, 16 px under the header, on the raised surface with the --edge hairline", () => {
  const panel = rule(".pop-panel");
  assert.match(panel, /(^|;)\s*margin:\s*16px 16px\b/, "16 px under the header and 16 px from each side");
  assert.match(panel, /(^|;)\s*border:\s*1px solid var\(--edge\)\s*;/);
  assert.match(panel, /(^|;)\s*background:\s*var\(--bg-raised\)\s*;/);
  assert.match(panel, /(^|;)\s*border-radius:\s*var\(--radius\)\s*;/);
  assert.doesNotMatch(panel, /currentColor|#[0-9a-fA-F]{3,8}\b|rgba?\(/i, "only the palette's tokens");
  assert.doesNotMatch(panel, /(^|;)\s*width:/, "the width is the popup's less the two margins");
});

test("the whole panel is brought into view before Cancel takes the focus", () => {
  const popup = readFileSync(fileURLToPath(new URL("./popup.ts", import.meta.url)), "utf-8");
  const box = popup.slice(popup.indexOf("function confirmOtherSite("), popup.indexOf("async function copyUsername("));
  const shown = box.indexOf('box.scrollIntoView({ block: "nearest" });');
  assert.ok(shown > box.indexOf('insertAdjacentElement("beforebegin", box)'), "after it is placed");
  assert.ok(shown < box.lastIndexOf("cancel.focus();"), "before Cancel takes the focus");
});

test("Cancel stands 8 px under the gold Fill", () => {
  assert.match(rule(".pop-panel button.primary + button"), /(^|;)\s*margin-top:\s*8px\s*;/);
});
