// node --test. A card row's copy buttons say what they copy ("Copy number", not "Number"), so none of them reads as a
// fill. Those words are wider than the row's one line, so the buttons sit in two equal columns: Fill, when the page has
// a card form, takes the whole first line, and the copies follow two by two in the row's own order. The one line that
// says why the rows copy instead of filling is the Cards group's own note, left-aligned under its label, not the
// centred faint style of an empty list.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import * as T from "./copy.ts";
import { CARD_FILL_FROM_APP, CARD_FILL_OFF_COPY, CARD_MIXED_FORMS, CARD_PAGE_FORM } from "./errors.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const read = (p: string) => readFileSync(fileURLToPath(new URL(p, import.meta.url)), "utf-8");

type El = Record<string, unknown>;
const kids = (e: El): El[] => (e.children as El[] | undefined) ?? [];
const find = (e: El, ok: (x: El) => boolean): El | undefined => {
  if (ok(e)) return e;
  for (const k of kids(e)) {
    const hit = find(k, ok);
    if (hit) return hit;
  }
  return undefined;
};
const classes = (e: El): string[] => String(e.className ?? "").split(/\s+/).filter(Boolean);
const label = (e: El): string | null => (e.getAttribute as (n: string) => string | null)("aria-label");

// ---- the words ----

const CHIPS = [
  ["BTN_NUM", "Copy number"],
  ["BTN_EXP", "Copy expiry"],
  ["BTN_NAME", "Copy name"],
  ["BTN_CVV", "Copy code"],
] as const;

test("a card row's copy buttons say what they copy, byte for byte", () => {
  for (const [name, words] of CHIPS) assert.equal((T as Record<string, unknown>)[name], words, name);
});

test("the spoken names of those buttons stay as they were", () => {
  assert.equal(T.COPY_CARD_NUMBER, "Copy number");
  assert.equal(T.COPY_CARD_EXPIRY, "Copy expiry (MM/YY)");
  assert.equal(T.COPY_CARD_NAME, "Copy name on card");
  assert.equal(T.COPY_CARD_CVV, "Copy security code");
});

// A build without card fill copies, never fills: its line says to paste what was copied (Safari copies the expiry and
// name, and sends the person to the app for the number and code).
const FILL_OFF_LINES = [
  ["CARD_FILL_FROM_APP", "andvari doesn't fill cards here: copy the expiry and name below and paste them into the page. Get the number and code from the andvari app."],
  ["CARD_FILL_OFF_COPY", "andvari doesn't fill cards here: copy a card's details with the buttons below and paste them into the page."],
] as const;

test("a build without card fill says to copy and paste, byte for byte", () => {
  assert.equal(CARD_FILL_FROM_APP, FILL_OFF_LINES[0][1]);
  assert.equal(CARD_FILL_OFF_COPY, FILL_OFF_LINES[1][1]);
});

test("the new words are marked as approved wording, and are no longer listed as the released extension's own", () => {
  const listed = (JSON.parse(read("./testing/released-wording.json")) as { lines: Record<string, unknown> }).lines;
  const named = [...CHIPS.map(([name]) => ["./copy.ts", name] as const), ...FILL_OFF_LINES.map(([name]) => ["./errors.ts", name] as const)];
  for (const [file, name] of named) {
    const text = read(file);
    const at = text.indexOf(`export const ${name} = `);
    assert.ok(at > 0, name);
    const before = text.slice(0, at).trimEnd();
    const open = before.lastIndexOf("/**");
    assert.ok(open >= 0 && before.endsWith("*/"), `${name}: a doc comment directly above it`);
    const doc = before.slice(open);
    assert.match(doc, /^\/\*\* Approved wording: /, `${name}: marked as approved wording`);
    assert.ok(!doc.includes("released extension's own words"), `${name}: no longer the released extension's words`);
    assert.equal(listed[name], undefined, `${name} has left the released list`);
  }
});

// ---- the drawn rows ----

const FULL = { itemId: "c1", name: "Everyday", subtitle: "Visa ••4242", hasNumber: true, hasExpiry: true, hasCvv: true, hasName: true };
const NO_NAME = { itemId: "c2", name: "Spare", subtitle: "Card ••1881", hasNumber: true, hasExpiry: true, hasCvv: true, hasName: false };

/** An open vault with two cards and no logins, whose worker answers the card offer with [offer]. */
const vault = (offer: Record<string, unknown>): Answer => (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: "https://vault.example", trustedStore: true, block: null };
    case "status":
      return { ...lockedStatus, unlocked: true, count: 2, email: "alice@example.com" };
    case "matches":
      return { locked: false, matches: [] };
    case "allItems":
      return { locked: false, items: [] };
    case "cardItems":
      return { locked: false, items: [FULL, NO_NAME] };
    case "cardFillOffers":
      return { fillable: false, origin: null, frames: [], pageFormOnly: false, ...offer };
    default:
      return undefined;
  }
};
const FILLABLE = { fillable: true, origin: "https://js.stripe.com" };
const NOT_FILLABLE = {};
const SAFARI = { define: { __ANDVARI_TARGET__: JSON.stringify("safari"), __ANDVARI_CARDFILL__: "false" } };

type Popup = Awaited<ReturnType<typeof drawPopup>>;
/** The buttons of the card named [name], as last drawn: [text, classes, spoken name] each, in order. */
function buttonsOf(p: Popup, name: string): { text: string; classes: string[]; spoken: string | null }[] {
  const rows = p.created().filter((e) => e.className === "item card" && find(e, (x) => x.className === "name" && x.textContent === name));
  const row = rows.at(-1);
  assert.ok(row, `the card ${name} is drawn`);
  const acts = kids(row).find((k) => k.className === "acts");
  assert.ok(acts, `the card ${name} has its buttons`);
  return kids(acts).map((b) => ({ text: String(b.textContent), classes: classes(b), spoken: label(b) }));
}

async function drawn(answer: Answer, build: Parameters<typeof drawPopup>[2] = {}): Promise<Popup> {
  const p = await drawPopup(answer, "../popup.ts", build);
  await p.settle(500);
  return p;
}

test("with a card form on the page, Fill leads on a line of its own, then the four copies in the row's order", async () => {
  const p = await drawn(vault(FILLABLE));
  try {
    const b = buttonsOf(p, "Everyday");
    assert.deepEqual(b.map((x) => x.text), [T.BTN_FILL, "Copy number", "Copy expiry", "Copy name", "Copy code"]);
    assert.ok(b[0]!.classes.includes("card-fill"), "Fill is marked to take the whole first line");
    for (const x of b.slice(1)) assert.ok(!x.classes.includes("card-fill"), `${x.text} takes one cell`);
    for (const x of b) assert.ok(x.classes.includes("fill-btn"), `${x.text} keeps the button's own look`);
    assert.deepEqual(b.slice(1).map((x) => x.spoken), [T.COPY_CARD_NUMBER, T.COPY_CARD_EXPIRY, T.COPY_CARD_NAME, T.COPY_CARD_CVV]);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("without a card form, the row has the four copies alone, none of them taking a whole line", async () => {
  const p = await drawn(vault(NOT_FILLABLE));
  try {
    const b = buttonsOf(p, "Everyday");
    assert.deepEqual(b.map((x) => x.text), ["Copy number", "Copy expiry", "Copy name", "Copy code"]);
    for (const x of b) assert.ok(!x.classes.includes("card-fill"), x.text);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a card with no name has three copies, in the same order, with or without Fill", async () => {
  for (const [offer, lead] of [[FILLABLE, [T.BTN_FILL]], [NOT_FILLABLE, []]] as const) {
    const p = await drawn(vault(offer));
    try {
      assert.deepEqual(buttonsOf(p, "Spare").map((x) => x.text), [...lead, "Copy number", "Copy expiry", "Copy code"]);
      assert.deepEqual(p.errors, []);
    } finally {
      p.dispose();
    }
  }
});

test("in Safari the row has its two copies, the expiry then the name", async () => {
  const p = await drawn(vault(NOT_FILLABLE), SAFARI);
  try {
    assert.deepEqual(buttonsOf(p, "Everyday").map((x) => x.text), ["Copy expiry", "Copy name"]);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

// ---- the note ----

/** The drawn element that shows [line], as last drawn. */
function lineEl(p: Popup, line: string): El {
  const el = p.created().filter((e) => e.textContent === line).at(-1);
  assert.ok(el, `the line is drawn: ${line}`);
  return el;
}

test("the line that says why the rows copy is the Cards group's own note, not an empty list's", async () => {
  const cases: [string, Answer, Parameters<typeof drawPopup>[2], string][] = [
    ["Safari", vault(NOT_FILLABLE), SAFARI, CARD_FILL_FROM_APP],
    ["a Chrome build without card fill", vault(NOT_FILLABLE), { define: { __ANDVARI_CARDFILL__: "false" } }, CARD_FILL_OFF_COPY],
    ["the page's own card form", vault({ pageFormOnly: true }), {}, `${CARD_PAGE_FORM} ${T.CARD_USE_COPY_BUTTONS}`],
    ["two payment forms", vault({ mixed: true }), {}, CARD_MIXED_FORMS],
  ];
  for (const [what, answer, build, line] of cases) {
    const p = await drawn(answer, build);
    try {
      const note = lineEl(p, line);
      assert.equal(note.hidden, false, `${what}: the note shows`);
      assert.deepEqual(classes(note), ["cards-note"], `${what}: the note's own class alone`);
      assert.deepEqual(p.errors, []);
    } finally {
      p.dispose();
    }
  }
});

// ---- the style sheets ----

const css = read("../popup.css");
const safariCss = read("../popup.safari.css");
/** Every selector of [sheet], a list taken apart, with its block, in order; combinators spaced one way. */
const rulesIn = (sheet: string) =>
  [...sheet.replace(/\/\*[\s\S]*?\*\//g, " ").matchAll(/([^{}@]+)\{([^{}]*)\}/g)].flatMap((m) =>
    m[1]!.split(",").map((s) => ({ selector: s.replace(/\s*([>+~])\s*/g, " $1 ").replace(/\s+/g, " ").trim(), body: m[2]! })),
  );
/** What the last rule for [selector] across [sheets] sets [prop] to. */
const lastOf = (sheets: string[], selector: string, prop: string): string | undefined =>
  sheets
    .flatMap(rulesIn)
    .filter((r) => r.selector === selector)
    .flatMap((r) => [...r.body.matchAll(new RegExp(`(?:^|;)\\s*${prop}\\s*:\\s*([^;]+)`, "g"))].map((m) => m[1]!.trim()))
    .at(-1);

test("a card row's buttons are a grid of two equal columns, in the desktop popup and in Safari alike", () => {
  for (const sheets of [[css], [css, safariCss]]) {
    assert.equal(lastOf(sheets, ".item.card .acts", "display"), "grid");
    assert.equal(lastOf(sheets, ".item.card .acts", "grid-template-columns"), "1fr 1fr");
    assert.equal(lastOf(sheets, ".item.card .acts", "gap"), "6px");
    assert.equal(lastOf(sheets, ".item.card .acts > .card-fill", "grid-column"), "1 / -1", "Fill spans the first line");
  }
  // The row still gives its buttons a line of their own under the text.
  assert.equal(lastOf([css], ".item.card .acts", "flex"), "1 0 100%");
  // Nothing in the Safari sheet reaches the row's buttons: it takes the same rule.
  assert.deepEqual(rulesIn(safariCss).filter((r) => /\.acts\b|\.card-fill\b/.test(r.selector)).map((r) => r.selector), []);
});

test("the Cards group's note is left-aligned with its label, in the dimmer ink, and the empty-list style is kept for lists", () => {
  assert.equal(lastOf([css], ".cards-note", "padding"), "0 14px");
  assert.equal(lastOf([css], ".cards-note", "font-size"), "13px");
  assert.equal(lastOf([css], ".cards-note", "line-height"), "1.45");
  assert.equal(lastOf([css], ".cards-note", "color"), "var(--ink-dim)");
  assert.equal(lastOf([css], ".cards-note", "text-align"), "left");
  assert.equal(lastOf([css], ".empty.slim", "padding"), "8px 0 10px", "an empty list keeps its own style");
});
