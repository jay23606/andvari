// node --test. The extension's secret fields turn off the browser's spell checking and correction: the field a login's
// detail opens to add a one-time code, into which the person pastes the code's otpauth:// link or setup key, carries
// spellcheck "false", autocorrect "off" and autocapitalize "off". A browser whose cloud spelling service is on (an
// enhanced spell check, an online editor) sends the text of a field it checks to that service; a setup key must never be
// among it. And one guard: every input or text area the login's detail draws whose name or mark says it holds a secret
// carries all three, so a secret field added there later fails too. Drawn with testing/popupkit.ts (popup.ts as the
// desktop bundle, against a stand-in DOM, pressed as a person presses it); names read through the seam
// (testing/secretfieldsseam.ts).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { PASSWORD_LABEL, USERNAME_LABEL } from "./copy.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";
import { ADD_CODE_FIELD, ADD_CODE_PRESS, SECRET_AUTOCOMPLETE, SECRET_NAMES, SECRET_TYPES } from "./testing/secretfieldsseam.ts";

type El = Record<string, unknown>;
type Popup = Awaited<ReturnType<typeof drawPopup>>;

const EMAIL = "fields@example.com";
/** A login with no one-time code, in a vault the person may write to: its detail offers to add one. */
const LOGIN = { itemId: "item-gate", name: "Garden gate", username: "gate-keeper", uris: ["https://gate.example.org"], siteMatch: false, hasTotp: false, readOnly: false };

/** The worker of an unlocked vault that holds [LOGIN] and nothing else. */
const answer: Answer = (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url: "https://vault.example", trustedStore: true, block: null };
    case "status":
      return { ...lockedStatus, unlocked: true, email: EMAIL, count: 1 };
    case "matches":
      return { locked: false, matches: [] };
    case "allItems":
      return { locked: false, items: [LOGIN] };
    case "cardItems":
      return { locked: false, items: [] };
    case "cardFillOffers":
      return { fillable: false, origin: null, frames: [], pageFormOnly: false };
    default:
      return undefined;
  }
};

const fire = (e: El, type: string): Promise<unknown> => (e.fire as (t: string) => Promise<unknown>)(type);
const kids = (e: El): El[] => (Array.isArray(e.children) ? (e.children as El[]) : []);
const attr = (e: El, name: string): string | null => (e.getAttribute as (n: string) => string | null)(name);
const isElement = (x: unknown): x is El => typeof x === "object" && x !== null;

/**
 * The stand-in keeps each element's children but not its parent: each element under [root] is given its parent and a
 * replaceWith that puts other elements in its place among its parent's children, as a browser's elements have.
 */
function giveTree(root: El): void {
  for (const c of kids(root)) {
    c.parentElement = root;
    c.replaceWith = (...put: El[]) => {
      const list = kids(root);
      const at = list.indexOf(c);
      if (at >= 0) list.splice(at, 1, ...put);
      giveTree(root);
    };
    giveTree(c);
  }
}

/** The first element under [root] (itself included) for which [pred] holds. */
function find(root: El, pred: (e: El) => boolean): El | null {
  if (pred(root)) return root;
  for (const c of kids(root)) {
    const f = find(c, pred);
    if (f !== null) return f;
  }
  return null;
}

/** The popup drawn, unlocked, its list drawn, with each element it makes knowing its tag name (testing/popupwithtags.ts). */
async function drawn(): Promise<Popup> {
  const p = await drawPopup(answer, "./popupwithtags.ts");
  await p.drawnWhen(() => kids(p.byId("all-list")).length > 0, "the vault's list");
  return p;
}

/** The login's row pressed: its detail is drawn. */
async function toDetail(p: Popup): Promise<void> {
  await fire(kids(p.byId("all-list"))[0]!, "click");
  await p.drawnWhen(() => p.byId("detail").hidden === false, "the login's detail");
  giveTree(p.byId("detail-body"));
}

/** The detail's Add press for a one-time code (through the seam) pressed. */
async function pressAdd(p: Popup): Promise<void> {
  const add = find(p.byId("detail-body"), (e) => attr(e, "aria-label") === ADD_CODE_PRESS);
  if (add === null) throw new Error("the login's detail has no press to add a one-time code");
  await fire(add, "click");
  await p.settle(20);
}

/** Every input and text area the popup made so far. */
function fieldsMade(p: Popup): El[] {
  return p.created().filter((e) => e.tagName === "INPUT" || e.tagName === "TEXTAREA");
}

/** [field]'s name: its aria-label, else the label of the detail row it is drawn in. */
function nameOf(field: El): string {
  const aria = attr(field, "aria-label");
  if (aria !== null) return aria.trim();
  for (let up: unknown = field.parentElement; isElement(up); up = up.parentElement) {
    if (String(up.className ?? "").split(/\s+/).includes("detail-field")) {
      const label = kids(up).find((c) => String(c.className ?? "").split(/\s+/).includes("detail-label"));
      return label === undefined ? "" : String(label.textContent ?? "").trim();
    }
  }
  return "";
}

/** [name] as the element says it: its attribute, else the text of the property set on it. */
function said(field: El, name: string): string {
  const a = attr(field, name);
  if (a !== null) return a;
  return typeof field[name] === "string" ? (field[name] as string) : "";
}

/** Whether [field] is a secret field: its name begins with one of the seam's names, or it carries one of its marks. */
function isSecret(field: El): boolean {
  const name = nameOf(field).toLowerCase();
  if (SECRET_NAMES.some((s) => name.startsWith(s.toLowerCase()))) return true;
  if (SECRET_TYPES.includes(said(field, "type").toLowerCase())) return true;
  return said(field, "autocomplete")
    .toLowerCase()
    .split(/\s+/)
    .some((t) => SECRET_AUTOCOMPLETE.includes(t));
}

/** What a secret field carries: spell checking off, correction off, capitals off. */
const NO_SPELLING = { spellcheck: "false", autocorrect: "off", autocapitalize: "off" } as const;
type Carried = keyof typeof NO_SPELLING;

/**
 * [name] on [field] as a browser's DOM holds it: the attribute; where only the property was set (the stand-in does not
 * write it back, a browser does), the attribute that property stands for (spellcheck false is "false", autocorrect
 * false is "off", the autocapitalize text is itself); null where it is not there.
 */
function asTheDomHasIt(field: El, name: Carried): string | null {
  const own = attr(field, name);
  if (own !== null) return own;
  const prop = field[name];
  if (typeof prop === "boolean") return name === "autocorrect" ? (prop ? "on" : "off") : String(prop);
  if (typeof prop === "string" && prop !== "") return prop;
  return null;
}
/** The three as [field] carries them, letter case aside (null: not there). */
const carried = (field: El): Record<Carried, string | null> => ({
  spellcheck: asTheDomHasIt(field, "spellcheck")?.toLowerCase() ?? null,
  autocorrect: asTheDomHasIt(field, "autocorrect")?.toLowerCase() ?? null,
  autocapitalize: asTheDomHasIt(field, "autocapitalize")?.toLowerCase() ?? null,
});
const carriesAll = (field: El): boolean => (Object.keys(NO_SPELLING) as Carried[]).every((n) => (asTheDomHasIt(field, n) ?? "").toLowerCase() === NO_SPELLING[n]);

/** The add-a-code field: the one input the popup made whose name is the seam's. */
function addCodeField(p: Popup): El {
  const all = fieldsMade(p).filter((f) => attr(f, "aria-label") === ADD_CODE_FIELD);
  if (all.length !== 1) throw new Error(`${all.length} fields named ${ADD_CODE_FIELD}`);
  return all[0]!;
}

test("a login's add-a-code field, drawn by its Add press, turns off spell checking, correction and capitals", async () => {
  const p = await drawn();
  try {
    await toDetail(p);
    await pressAdd(p);
    assert.deepEqual(carried(addCodeField(p)), NO_SPELLING, "the field a setup key is pasted into: spellcheck, autocorrect, autocapitalize");
  } finally {
    p.dispose();
  }
});

test("the guard: every input or text area the login's detail draws, before and after the Add press, that a secret name or mark marks, carries all three", async () => {
  const p = await drawn();
  try {
    await toDetail(p);
    const lines: string[] = [];
    let walked = 0;
    const walk = (when: string): void => {
      for (const f of fieldsMade(p).filter(isSecret)) {
        walked++;
        if (!carriesAll(f)) lines.push(`${when}: ${nameOf(f) || "(no name)"}: ${JSON.stringify(carried(f))}`);
      }
    };
    walk("the login's detail");
    await pressAdd(p);
    walk("after the Add press");
    assert.ok(walked >= 1, "the walk reached a secret field");
    assert.deepEqual(lines, []);
  } finally {
    p.dispose();
  }
});

test("controls: the walk reaches the add-a-code field: one field, made by the Add press, named by the seam, a secret field, with the focus", async () => {
  const p = await drawn();
  try {
    await toDetail(p);
    assert.deepEqual(fieldsMade(p), [], "the detail draws no field before the Add press");
    await pressAdd(p);
    const field = addCodeField(p);
    assert.equal(isSecret(field), true, "the seam's names mark it secret");
    assert.equal(p.page.active, field, "it has the focus");
    assert.ok(find(p.byId("detail-body"), (e) => e === field) !== null, "it is drawn in the login's detail");
    const made = fieldsMade(p);
    assert.ok(made.length === 1 && made[0] === field, "the only field the detail draws");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("controls: the guard's own eyes, on planted fields", () => {
  const field = (attrs: Record<string, string>, props: Record<string, unknown> = {}): El => ({ tagName: "INPUT", getAttribute: (n: string) => attrs[n] ?? null, ...props });
  const all = { spellcheck: "false", autocorrect: "off", autocapitalize: "off" };
  const samples: Record<string, El> = {
    s1: field({ "aria-label": ADD_CODE_FIELD }),
    s2: field({ "aria-label": ADD_CODE_FIELD, ...all }),
    s3: field({ "aria-label": PASSWORD_LABEL }, { spellcheck: false, autocorrect: false, autocapitalize: "off" }),
    s4: field({ type: "password", ...all, spellcheck: "true" }),
    s5: field({ autocomplete: "one-time-code", ...all, autocorrect: "on" }),
    s6: field({ "aria-label": "Notes" }, { spellcheck: false, autocorrect: false, autocapitalize: "sentences" }),
    s7: field({ "aria-label": SECRET_NAMES[2]!, spellcheck: "FALSE", autocorrect: "Off", autocapitalize: "OFF" }),
    s8: field({ "aria-label": USERNAME_LABEL }),
    s9: field({ "aria-label": "Search your vault" }),
  };
  const seen: Record<string, string> = {};
  for (const [k, f] of Object.entries(samples)) seen[k] = isSecret(f) ? (carriesAll(f) ? "carries" : "lacks") : "plain";
  assert.deepEqual(seen, { s1: "lacks", s2: "carries", s3: "carries", s4: "lacks", s5: "lacks", s6: "lacks", s7: "carries", s8: "plain", s9: "plain" });
});
