// node --test. The ask before a secret is shown, copied or filled into another site, as the popup draws it: popup.ts as
// the desktop bundle against a stand-in DOM (testing/popupkit.ts), pressed as a person presses it. The worker is a
// stand-in that puts an ask up for a Show, a Copy or a confirmed fill into a site outside the login's sites, and answers
// it as each test says, the way the worker's ask does (askagain.ts): the waiting request goes on after a yes, and hears
// no after a Cancel, a lock or a later ask. The tests that run the code chips' ticker load the popup with
// testing/popupchips.ts, which lets the stand-in page find the chips. Then the Safari build, whose secrets come from the
// andvari app: the refusals it says and the ones it does not. The words are pinned byte for byte.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillErrorCopy, revealErrorCopy } from "./errors.ts";
import { drawPopup, lockedStatus, textOf, type Answer } from "./testing/popupkit.ts";

const EMAIL = "alice@example.com";
const LOGIN_ID = "00000000-0000-4000-8000-000000000101";
const CARD_ID = "00000000-0000-4000-8000-000000000201";
/** The login's password, which a Show puts on the screen after the yes. */
const SHOWN_VALUE = "garden-secret-Qz7wPd";
const CARD_NUMBER = "4000056655665556";
/** What the person types into the ask. */
const TYPED = "typed-master-Xk93vLq2";
/** The page the popup's tab is on (popupkit.ts), and the question the worker asks before a fill there. */
const PAGE = "https://login.example.com";
const QUESTION = { savedFor: "garden.example", page: PAGE, domain: null, confirm: "yes-garden" };
/** What a code chip shows in place of a code it does not show: six middle dots. */
const CHIP_MASK = String.fromCharCode(0x00b7).repeat(6);

/** The approved rows, byte for byte. */
const WORDS = {
  titleShow: "Confirm it's you to show this",
  titleCopy: "Confirm it's you to copy this",
  titleFill: "Confirm it's you to fill this login here",
  line: "You won't be asked again for 30 seconds.",
  field: "Master password",
  confirm: "Confirm",
  cancel: "Cancel",
  ok: "OK",
  wrong: "That master password isn't right. Try again.",
  wait: (n: number): string => (n === 1 ? "Too many wrong tries. Try again in 1 second." : `Too many wrong tries. Try again in ${n} seconds.`),
  locked: "andvari locked because the master password was wrong 5 times. Unlock with your master password to carry on.",
  safariOnly: "andvari asks for your master password before it shows or copies this, and can't ask for it in Safari. Open the andvari app to show or copy it there.",
  safariFillOnly: "andvari asks for your master password before it fills this login here, and can't ask for it in Safari. Open the andvari app to copy the password there.",
};

type El = Record<string, unknown>;
type Popup = Awaited<ReturnType<typeof drawPopup>>;
type AskNow = { use: "show" | "copy" | "fill" | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null };
type Verdict = "ok" | "wrong" | "wait" | "fail";
type Msg = { type: string; [k: string]: unknown };

const kids = (e: El): El[] => (e.children as El[] | undefined) ?? [];
function find(root: El, pred: (e: El) => boolean): El | undefined {
  for (const k of kids(root)) {
    if (pred(k)) return k;
    const deeper = find(k, pred);
    if (deeper) return deeper;
  }
  return undefined;
}
const fire = (e: El, type: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => Promise<unknown>)(type, props);
const attr = (e: El, name: string) => (e.getAttribute as (n: string) => string | null)(name);
const classes = (e: El) => String(e.className ?? "").split(/\s+/);
const focus = (e: El) => (e.focus as () => void)();

const LOGIN = { itemId: LOGIN_ID, name: "Garden club", username: null, uris: ["https://garden.example"], siteMatch: false, hasTotp: true, readOnly: false };
const CARD = { itemId: CARD_ID, name: "Everyday", subtitle: `Visa ${String.fromCharCode(0x2022).repeat(2)}5556`, hasNumber: true, hasExpiry: true, hasCvv: true, hasName: true };

/**
 * The stand-in worker. Status, lists and the ask's messages as the worker answers them. A Show (reveal) puts up an ask
 * for "show", and a Copy that says forCopy one for "copy"; a card number's or security code's copy and a code's copy
 * one for "copy"; a confirmed fill into a site outside the login's sites one for "fill". A popup reveal answers only
 * the field it names. Each answer takes the next verdict the test set: "ok" ends the ask with the yes, "wrong" counts
 * (the fifth locks the vault with the notice and master password only), "wait" sets the wait, "fail" throws as a worker
 * that went away. The chips' ticker (a code request without forCopy) is answered by [ticker]: by default no grace is
 * open, so a press must ask.
 */
function worker() {
  const w = {
    unlocked: true,
    ask: null as AskNow | null,
    version: 1,
    tries: 0,
    notice: null as string | null,
    masterPasswordOnly: false,
    verdicts: [] as Verdict[],
    waitMs: 5_000,
    lockNotice: null as { kind: string; seconds?: number } | null,
    armed: false,
    settle: null as ((yes: boolean) => void) | null,
    /** Whether the login's sites match the tab's page: its fill is then not asked. */
    fillMatches: false,
    ticker: (_itemId: string): unknown => ({ ok: false, code: "ask_needed" }),
  };
  const place = <R,>(use: AskNow["use"], itemId: string, yes: () => R, no: R): Promise<R> =>
    new Promise((resolve) => {
      w.settle?.(false); // a later ask takes the place of an earlier one, which hears no
      w.ask = { use, itemId, wrongTries: w.tries, waitUntil: null };
      w.version++;
      w.settle = (ok) => {
        w.settle = null;
        resolve(ok ? yes() : no);
      };
    });
  const end = (yes: boolean): void => {
    w.ask = null;
    w.version++;
    const s = w.settle;
    w.settle = null;
    s?.(yes);
  };
  const answer: Answer = async (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return w.unlocked
          ? { ...lockedStatus, unlocked: true, count: 1, email: EMAIL }
          : { ...lockedStatus, rememberedEmail: EMAIL, lockNotice: w.lockNotice, quickUnlock: { enrolled: w.armed, armed: w.armed, attemptsRemaining: 5, offerDismissed: true, kind: w.armed ? "pin" : null } };
      case "matches":
        return { locked: !w.unlocked, matches: [] };
      case "allItems":
        return { locked: !w.unlocked, items: w.unlocked ? [LOGIN] : [] };
      case "cardItems":
        return { locked: !w.unlocked, items: w.unlocked ? [CARD] : [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "scheduleClipboardClear":
        return { clearSeconds: 30 };
      case "askState":
        return { ask: w.unlocked ? w.ask : null, askAgainOn: true, notice: w.notice, version: w.version, masterPasswordOnly: w.masterPasswordOnly };
      case "reveal": {
        const field = msg["field"];
        const secret = { username: null, password: field === "password" ? SHOWN_VALUE : null, totpCode: null };
        return place(msg["forCopy"] === true ? "copy" : "show", String(msg["itemId"]), () => ({ ok: true, secret }), { ok: false, code: "not_allowed", error: "not confirmed" });
      }
      case "revealCardField": {
        const f = msg["field"];
        // The card's number and security code are asked; its expiry and name are not secrets.
        if (f !== "number" && f !== "cvv") return { ok: true, value: f === "expiry" ? "12/30" : "A GARDENER" };
        return place("copy", String(msg["itemId"]), () => ({ ok: true, value: CARD_NUMBER }), { ok: false, error: "not confirmed" });
      }
      case "totp":
        return msg["forCopy"] === true ? place("copy", String(msg["itemId"]), () => ({ ok: true, code: "123456", secondsLeft: 20 }), { ok: false }) : w.ticker(String(msg["itemId"]));
      case "fillFromPopup":
        if (msg["confirmedOtherSite"] === undefined) return w.fillMatches ? { ok: true, outcome: { filled: "both" } } : { ok: false, code: "not_allowed", error: "confirm other site", needsConfirm: QUESTION };
        if (msg["confirmedOtherSite"] !== QUESTION.confirm) return { ok: false, code: "not_allowed", error: "not this question" };
        return place("fill", String(msg["itemId"]), () => ({ ok: true, outcome: { filled: "both" } }), { ok: false, code: "not_allowed", error: "not confirmed" });
      case "answerAsk": {
        if (w.ask === null) return { answer: "wrong" };
        const v = w.verdicts.shift() ?? "wrong";
        if (v === "fail") throw new Error("the worker went away");
        if (v === "ok") {
          end(true);
          return { answer: "ok" };
        }
        if (v === "wait") {
          w.ask = { ...w.ask, waitUntil: Date.now() + w.waitMs };
          w.version++;
          return { answer: "wait" };
        }
        w.tries++;
        if (w.tries >= 5) {
          w.notice = "ask-locked-after-wrong-answers";
          w.masterPasswordOnly = true;
          w.unlocked = false;
          end(false);
          return { answer: "wrong" };
        }
        w.ask = { ...w.ask, wrongTries: w.tries };
        w.version++;
        return { answer: "wrong" };
      }
      case "cancelAsk":
        end(false);
        return { ok: true };
      default:
        return undefined;
    }
  };
  return { w, answer };
}

/** The ask's panel, as the popup placed it at the top of its scroll region. */
const panelOf = (p: Popup): El | undefined => p.placed().find((n) => classes(n).includes("ask-panel"));

/** The parts of a drawn ask. */
function partsOf(panel: El) {
  const acts = find(panel, (e) => e.className === "ask-acts");
  const presses = acts ? kids(acts) : [];
  return {
    title: find(panel, (e) => e.id === "ask-title"),
    line: find(panel, (e) => e.id === "ask-line"),
    label: find(panel, (e) => e.htmlFor === "ask-field"),
    field: find(panel, (e) => e.id === "ask-field"),
    err: find(panel, (e) => e.id === "ask-err"),
    refused: find(panel, (e) => e.id === "ask-refused"),
    live: find(panel, (e) => attr(e, "aria-live") !== null),
    presses,
    shownPresses: presses.filter((b) => b.hidden !== true),
    cancel: presses.find((b) => b.textContent === WORDS.cancel),
    confirm: presses.find((b) => b.textContent === WORDS.confirm),
    ok: presses.find((b) => b.textContent === WORDS.ok),
  };
}

/** The next stop of Tab after [from] in [panel]'s order: the first shown press or field after it that Tab can reach. */
function nextStop(panel: El, from: El): El | undefined {
  const order: El[] = [];
  const walk = (e: El): void => {
    for (const k of kids(e)) {
      order.push(k);
      walk(k);
    }
  };
  walk(panel);
  return order.slice(order.indexOf(from) + 1).find((e) => e.hidden !== true && (e.type === "button" || e.type === "password") && e.tabIndex !== -1);
}

/** The popup, drawn and settled: the desktop build, the popup with its chips found (chips), or the Safari build. */
async function opened(answer: Answer, how: "desktop" | "chips" | "safari" = "desktop"): Promise<Popup> {
  const p =
    how === "safari"
      ? await drawPopup(answer, "../popup.ts", { define: { __ANDVARI_TARGET__: JSON.stringify("safari") } })
      : await drawPopup(answer, how === "chips" ? "./popupchips.entry.ts" : "../popup.ts");
  await p.settle(150);
  return p;
}

/**
 * Opens the login's view; answers its body. Wrapped in an object: a stand-in element answers every property, `then`
 * too, so an async function that returned one bare would hand back a promise that never settles.
 */
async function loginView(p: Popup): Promise<{ body: El }> {
  const row = find(p.byId("all-list"), (e) => e.className === "item");
  assert.ok(row, "the login is listed");
  await fire(row, "click");
  await p.settle(20);
  return { body: p.byId("detail-body") };
}

/** Opens the login's view and presses its Show: the ask for a show comes up. */
async function askedForShow(p: Popup) {
  const { body } = await loginView(p);
  const show = find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW);
  assert.ok(show, "the login's view has Show");
  focus(show); // a click on a press gives it the focus
  await fire(show, "click");
  await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for a show");
  return { panel: panelOf(p)!, show, value: find(p.byId("detail-body"), (e) => e.className === "detail-value")! };
}

/** Presses a card number's copy in the list: the ask for a copy comes up. */
async function askedForCardCopy(p: Popup) {
  const num = p.created().find((e) => attr(e, "aria-label") === T.COPY_CARD_NUMBER);
  assert.ok(num, "the card's number has its copy press");
  await fire(num, "click");
  await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for a copy");
  return { panel: panelOf(p)!, num };
}

/** Opens the login's view, presses its Fill, and answers the question about the other site with its Fill; answers the
 *  login's Fill press (wrapped, as loginView's body). */
async function confirmedOtherSiteFill(p: Popup): Promise<{ opener: El }> {
  const { body } = await loginView(p);
  const opener = find(body, (e) => e.className === "primary detail-fill");
  assert.ok(opener, "the login's view has Fill");
  focus(opener);
  await fire(opener, "click");
  await p.drawnWhen(() => p.placed().some((n) => n.id === "other-site-confirm"), "the question about the other site");
  const box = p.placed().find((n) => n.id === "other-site-confirm")!;
  const fill = kids(box).find((k) => k.type === "button" && k.className === "primary");
  assert.ok(fill, "the question has its Fill");
  await fire(fill, "click");
  return { opener };
}

/** Types into the ask's field as a person does. */
async function type(field: El, text: string): Promise<void> {
  field.value = text;
  await fire(field, "input");
}

const answersSent = (p: Popup) => p.sent.filter((m) => m.type === "answerAsk");
const sentOf = (p: Popup, type: string): Msg[] => p.sent.filter((m) => m.type === type);
/** The chips' ticker's code requests (a code request without forCopy). */
const tickerSent = (p: Popup) => p.sent.filter((m) => m.type === "totp" && m["forCopy"] !== true);
/** Runs the chips' ticker once now (its one-second interval) and lets its answers be drawn. */
async function tick(p: Popup): Promise<void> {
  const ticker = p.liveIntervals().find((i) => i.ms === 1000);
  assert.ok(ticker, "the chips' ticker runs");
  ticker.fn();
  await p.settle(40);
}
/** The login's code chip in the list. */
const listChip = (p: Popup): El | undefined => find(p.byId("all-list"), (e) => e.className === "totp-chip");
/** The login's code chip in the list, drawn as a browser draws it: the stand-in's elements start hidden, a browser's
 *  start shown, so only the ticker can hide it. */
function shownChip(p: Popup): El {
  const chip = listChip(p);
  assert.ok(chip, "the login's code chip");
  chip.hidden = false;
  return chip;
}
const chipCode = (chip: El): El => kids(chip).find((k) => k.className === "code")!;

/**
 * Answers the ask as a person does: types [text], waits until Confirm can act (not dimmed: the last answer has been
 * checked and no wait stands), then presses it once. Returns when that answer has been sent.
 */
async function confirmWith(p: Popup, a: ReturnType<typeof partsOf>, text: string, how: "click" | "Enter" = "click"): Promise<void> {
  await type(a.field!, text);
  await p.drawnWhen(() => attr(a.confirm!, "aria-disabled") !== "true", "Confirm can act");
  const sent = answersSent(p).length;
  if (how === "click") await fire(a.confirm!, "click");
  else await fire(a.field!, "keydown", { key: "Enter" });
  await p.drawnWhen(() => answersSent(p).length === sent + 1, "the answer sent");
}

test("the ask is drawn for a show in place of the login's view: its title, the line, the field, Cancel then Confirm, and the focus in the field", async () => {
  const { answer } = worker();
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    assert.equal(a.title?.textContent, WORDS.titleShow);
    assert.equal(a.line?.textContent, WORDS.line);
    assert.equal(a.label?.textContent, WORDS.field);
    assert.ok(a.field, "the master password field");
    assert.equal(a.field!.type, "password");
    assert.deepEqual(a.shownPresses.map((b) => b.textContent), [WORDS.cancel, WORDS.confirm], "Cancel, then Confirm");
    assert.equal(p.byId("detail").hidden, true, "drawn in place of the login's view");
    assert.equal(p.page.active, a.field, "the focus is in the master password field");
    assert.equal(attr(panel, "role"), "dialog");
    assert.equal(attr(panel, "aria-labelledby"), "ask-title", "named by its title");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the ask is drawn for a copy: a card number's copy from the list, in place of the list, its request marked as a copy", async () => {
  const { answer } = worker();
  const p = await opened(answer);
  try {
    const { panel } = await askedForCardCopy(p);
    const a = partsOf(panel);
    assert.equal(a.title?.textContent, WORDS.titleCopy);
    assert.equal(a.line?.textContent, WORDS.line);
    assert.equal(p.byId("unlocked").hidden, true, "drawn in place of the list");
    assert.equal(p.page.active, a.field, "the focus is in the master password field");
    assert.deepEqual(sentOf(p, "revealCardField").map((m) => [m["field"], m["forCopy"]]), [["number", true]]);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a password's Copy is asked as a copy: its reveal says forCopy and names the password, the ask has the copy title, and after the yes the copy goes on", async () => {
  const { w, answer } = worker();
  w.verdicts = ["ok"];
  const p = await opened(answer);
  try {
    const { body } = await loginView(p);
    const copy = find(body, (e) => attr(e, "aria-label") === T.COPY_PASSWORD);
    assert.ok(copy, "the login's view has Copy password");
    await fire(copy, "click");
    await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for the password's copy");
    const a = partsOf(panelOf(p)!);
    assert.equal(a.title?.textContent, WORDS.titleCopy, "the copy title, never the show title");
    assert.deepEqual(sentOf(p, "reveal").map((m) => [m["field"], m["forCopy"]]), [["password", true]]);
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => sentOf(p, "scheduleClipboardClear").length === 1, "the copy after the yes, as far as the clipboard's clear");
    assert.equal(textOf(p.byId("msg")), "", "nothing else is said");
  } finally {
    p.dispose();
  }
});

test("every copy of a card's detail says forCopy: the number, the expiry, the name and the security code", async () => {
  const { w, answer } = worker();
  const p = await opened(answer);
  try {
    for (const [label, field] of [
      [T.COPY_CARD_NUMBER, "number"],
      [T.COPY_CARD_EXPIRY, "expiry"],
      [T.COPY_CARD_NAME, "name"],
      [T.COPY_CARD_CVV, "cvv"],
    ] as const) {
      const press = p.created().find((e) => attr(e, "aria-label") === label);
      assert.ok(press, `the card's ${field} has its copy press`);
      w.verdicts = ["ok"];
      const before = sentOf(p, "scheduleClipboardClear").length;
      await fire(press, "click");
      if (field === "number" || field === "cvv") {
        await p.drawnWhen(() => panelOf(p) !== undefined, `the ask for the ${field}'s copy`);
        await confirmWith(p, partsOf(panelOf(p)!), TYPED);
      }
      await p.drawnWhen(() => sentOf(p, "scheduleClipboardClear").length === before + 1 && panelOf(p) === undefined, `the ${field} copied`);
    }
    assert.deepEqual(sentOf(p, "revealCardField").map((m) => [m["field"], m["forCopy"]]), [["number", true], ["expiry", true], ["name", true], ["cvv", true]]);
  } finally {
    p.dispose();
  }
});

test("the ask is drawn for a copy of a one-time code too: the chip stays in view while the code waits behind the ask, and a press on it puts up the copy's ask", async () => {
  const { answer } = worker();
  const p = await opened(answer, "chips");
  try {
    const chip = shownChip(p);
    await tick(p);
    await tick(p);
    assert.ok(tickerSent(p).length >= 2, "the ticker asked for the code");
    assert.notEqual(chip.hidden, true, "the chip is still drawn");
    await fire(chip, "click");
    await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for a code's copy");
    assert.equal(partsOf(panelOf(p)!).title?.textContent, WORDS.titleCopy);
  } finally {
    p.dispose();
  }
});

test("a chip whose code waits behind the ask shows the mask, never a code it showed before; a chip with no code to read is hidden and keeps no code either", async () => {
  const { w, answer } = worker();
  w.ticker = () => ({ ok: true, code: "123456", secondsLeft: 20 });
  const p = await opened(answer, "chips");
  try {
    const chip = shownChip(p);
    await tick(p);
    assert.equal(textOf(chipCode(chip)), "123 456", "a code inside the grace is shown");
    w.ticker = () => ({ ok: false, code: "ask_needed" });
    await tick(p);
    assert.notEqual(chip.hidden, true, "a code that waits behind the ask keeps its chip");
    assert.equal(textOf(chipCode(chip)), CHIP_MASK, "the mask in place of the code");
    w.ticker = () => ({ ok: true, code: "654321", secondsLeft: 20 });
    await tick(p);
    assert.equal(textOf(chipCode(chip)), "654 321");
    w.ticker = () => ({ ok: false });
    await tick(p);
    assert.equal(chip.hidden, true, "no code to read: the chip is hidden");
    assert.equal(textOf(chipCode(chip)), CHIP_MASK, "and keeps no code");
  } finally {
    p.dispose();
  }
});

test("the chips' ticker sends no code request while a Show waits on the ask or while the ask is drawn, and goes on once the ask is gone", async () => {
  const { w, answer } = worker();
  w.ticker = () => ({ ok: true, code: "123456", secondsLeft: 20 });
  const p = await opened(answer, "chips");
  try {
    await tick(p);
    assert.ok(tickerSent(p).length >= 1, "the ticker runs while no ask stands");
    const { panel } = await askedForShow(p);
    const held = tickerSent(p).length;
    for (let i = 0; i < 3; i++) await tick(p);
    assert.equal(tickerSent(p).length, held, "no code request while the ask is drawn");
    await fire(partsOf(panel).cancel!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after Cancel");
    await tick(p);
    assert.ok(tickerSent(p).length > held, "the ticker goes on");
  } finally {
    p.dispose();
  }
});

test('"ok": the waiting Show goes on, the ask goes, the login\'s view comes back with the value and the focus on Show', async () => {
  const { w, answer } = worker();
  w.verdicts = ["ok"];
  const p = await opened(answer);
  try {
    const { panel, show, value } = await askedForShow(p);
    const a = partsOf(panel);
    assert.deepEqual(sentOf(p, "reveal").map((m) => [m["field"], m["forCopy"]]), [["password", undefined]], "a Show names the password and is no copy");
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after the yes");
    assert.deepEqual(answersSent(p).map((m) => m["password"]), [TYPED], "Confirm sent what was typed, once");
    assert.equal(a.field!.value, "", "the field is emptied");
    await p.drawnWhen(() => textOf(value) === SHOWN_VALUE, "the password shown after the yes");
    assert.equal(p.byId("detail").hidden, false, "the login's view is back");
    assert.equal(p.page.active, show, "the focus is back on the press that asked");
    assert.equal(textOf(p.byId("msg")), "", "nothing else is said");
    assert.ok(sentOf(p, "askState").length >= 2, "askState was asked again after the answer");
  } finally {
    p.dispose();
  }
});

test('"ok" on a copy: the waiting Copy goes on, as far as the clipboard\'s clear, and the ask goes', async () => {
  const { w, answer } = worker();
  w.verdicts = ["ok"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForCardCopy(p);
    const a = partsOf(panel);
    await confirmWith(p, a, TYPED, "Enter"); // Enter in the field is Confirm
    await p.drawnWhen(() => p.sent.some((m) => m.type === "scheduleClipboardClear"), "the copy after the yes");
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after the yes");
    assert.equal(p.byId("unlocked").hidden, false, "the list is back");
    assert.equal(answersSent(p).length, 1);
  } finally {
    p.dispose();
  }
});

test('"wrong": the field is emptied, the count goes up and the wrong password line stands in the error style; the focus stays in the field', async () => {
  const { w, answer } = worker();
  w.verdicts = ["wrong", "wrong"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    assert.equal(a.err?.hidden ?? true, true, "no wrong line before an answer");
    for (const n of [1, 2]) {
      await confirmWith(p, a, TYPED);
      await p.drawnWhen(() => w.tries === n && a.err?.hidden === false && textOf(a.err!) === WORDS.wrong, `the wrong line after wrong answer ${n}`);
      assert.equal(a.field!.value, "", `the field is emptied after wrong answer ${n}`);
      assert.ok(classes(a.err!).includes("msg") && classes(a.err!).includes("err"), "the wrong line in the error style");
      assert.equal(attr(a.field!, "aria-invalid"), "true", "the field says it was refused");
      assert.equal(p.page.active, a.field, "the focus stays in the field");
      assert.ok(panelOf(p), "the ask stays");
    }
    assert.deepEqual(answersSent(p).map((m) => m["password"]), [TYPED, TYPED]);
  } finally {
    p.dispose();
  }
});

test("after an answer the line is said once: a press on Confirm moves the focus to the field, which reads it, and the live region stays quiet; after Enter in the field the live region says it", async () => {
  const { w, answer } = worker();
  w.verdicts = ["wrong", "wrong"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    await type(a.field!, TYPED);
    focus(a.confirm!); // a press on Confirm gives it the focus
    await fire(a.confirm!, "click");
    await p.drawnWhen(() => w.tries === 1 && textOf(a.err!) === WORDS.wrong, "the wrong line after the press");
    await p.settle(120);
    assert.equal(p.page.active, a.field, "the focus is in the field, whose description is the line");
    assert.equal(attr(a.field!, "aria-describedby"), "ask-err");
    assert.equal(textOf(a.live!), "", "the live region says nothing");
    await confirmWith(p, a, TYPED, "Enter");
    await p.drawnWhen(() => w.tries === 2, "the second wrong answer");
    await p.drawnWhen(() => textOf(a.live!) === WORDS.wrong, "the live region says the line");
  } finally {
    p.dispose();
  }
});

test("after an answer the ask stands on, the panel is brought whole into view again with its new line in it, only as far as it takes", async () => {
  const { w, answer } = worker();
  w.verdicts = ["wrong", "wait"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    /** Each scroll of the panel: how far it asked for (as JSON: the page's objects come from its own realm), and the
     *  line under the field at that moment. */
    const scrolls: { how: string; line: string }[] = [];
    panel.scrollIntoView = (how: unknown) => void scrolls.push({ how: JSON.stringify(how), line: a.err?.hidden === false ? textOf(a.err) : "" });
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => scrolls.length === 1, "the panel brought into view after the wrong answer");
    assert.deepEqual(scrolls[0], { how: '{"block":"nearest"}', line: WORDS.wrong }, "after the wrong line is drawn, and no further than the panel's edge");
    assert.equal(p.page.active, a.field, "the focus is in the field");
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => scrolls.length === 2, "the panel brought into view after the answer that set the wait");
    assert.equal(scrolls[1]!.how, '{"block":"nearest"}');
    assert.match(scrolls[1]!.line, /^Too many wrong tries\. Try again in \d+ seconds?\.$/, "after the wait's line is drawn");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the fifth wrong answer locks the vault: the ask goes and the lock screen says why, on the calm plate", async () => {
  const { w, answer } = worker();
  w.verdicts = ["wrong", "wrong", "wrong", "wrong", "wrong"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    for (let n = 1; n <= 5; n++) {
      await confirmWith(p, a, TYPED);
      await p.drawnWhen(() => w.tries === n && a.field!.value === "", `wrong answer ${n}`);
      if (n < 5) await p.drawnWhen(() => textOf(a.err!) === WORDS.wrong, `the wrong line after ${n}`);
    }
    await p.drawnWhen(() => textOf(p.byId("msg")) === WORDS.locked, "the lock line");
    assert.equal(panelOf(p), undefined, "the ask is gone");
    assert.equal(p.byId("locked").hidden, false, "the lock screen");
    assert.ok(classes(p.byId("msg")).includes("info"), "on the calm plate");
    assert.ok(!classes(p.byId("msg")).includes("err"), "never in the error style");
    assert.equal(p.byId("detail").hidden, true);
    assert.equal(p.byId("unlocked").hidden, true);
  } finally {
    p.dispose();
  }
});

test('"wait": the field is emptied and the wait\'s line stands, counted down to its one-second form; Confirm can\'t act until it ends', async () => {
  const { w, answer } = worker();
  w.verdicts = ["wait", "ok"];
  w.waitMs = 1_900;
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => a.err?.hidden === false && textOf(a.err!) === WORDS.wait(2), "the wait's line, two seconds");
    assert.equal(a.field!.value, "", "the field is emptied after the answer");
    assert.ok(classes(a.err!).includes("err"), "the wait's line in the error style");
    await type(a.field!, TYPED);
    assert.equal(attr(a.confirm!, "aria-disabled"), "true", "Confirm can't act during the wait");
    await fire(a.confirm!, "click");
    await p.settle(20);
    assert.equal(answersSent(p).length, 1, "a press during the wait sends nothing");
    await p.drawnWhen(() => textOf(a.err!) === WORDS.wait(1), "the wait's line, one second");
    await p.drawnWhen(() => a.err!.hidden === true, "the wait's line gone when it ends");
    assert.notEqual(attr(a.confirm!, "aria-disabled"), "true", "Confirm acts again");
    await fire(a.confirm!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "the yes after the wait");
    assert.equal(answersSent(p).length, 2);
  } finally {
    p.dispose();
  }
});

test("Cancel sends cancelAsk, takes the ask away, and nothing is said, shown or copied", async () => {
  for (const how of ["Cancel", "Escape"] as const) {
    const { answer } = worker();
    const p = await opened(answer);
    try {
      const { panel, show, value } = await askedForShow(p);
      const a = partsOf(panel);
      await type(a.field!, TYPED);
      if (how === "Cancel") await fire(a.cancel!, "click");
      else await fire(a.field!, "keydown", { key: "Escape" });
      await p.drawnWhen(() => panelOf(p) === undefined, `the ask gone after ${how}`);
      assert.equal(p.sent.filter((m) => m.type === "cancelAsk").length, 1, `${how} sent cancelAsk`);
      assert.equal(a.field!.value, "", `${how} empties the field`);
      assert.equal(answersSent(p).length, 0, "no answer was sent");
      await p.settle(60);
      assert.equal(textOf(p.byId("msg")), "", `nothing is said after ${how}`);
      assert.ok(!textOf(value).includes(SHOWN_VALUE), "nothing is shown");
      assert.equal(p.byId("detail").hidden, false, "the login's view is back");
      assert.equal(p.page.active, show, "the focus is back on Show");
      assert.ok(!p.sent.some((m) => m.type === "scheduleClipboardClear"), "nothing is copied");
      assert.deepEqual(p.errors, []);
    } finally {
      p.dispose();
    }
  }
});

test("Cancel on a copy: nothing is copied and nothing is said", async () => {
  const { answer } = worker();
  const p = await opened(answer);
  try {
    const { panel } = await askedForCardCopy(p);
    await fire(partsOf(panel).cancel!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after Cancel");
    await p.settle(60);
    assert.equal(textOf(p.byId("msg")), "", "nothing is said");
    assert.ok(!p.sent.some((m) => m.type === "scheduleClipboardClear"), "nothing is copied");
    assert.equal(p.byId("unlocked").hidden, false, "the list is back");
  } finally {
    p.dispose();
  }
});

test("an ask that ends before the popup has read it says nothing: two Shows pressed at once, the first one's ask taken by the second's, then the yes", async () => {
  const { w, answer } = worker();
  w.verdicts = ["ok"];
  const p = await opened(answer);
  try {
    const { body } = await loginView(p);
    const show = find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW)!;
    const value = find(body, (e) => e.className === "detail-value")!;
    void fire(show, "click");
    await new Promise((r) => setTimeout(r, 10));
    void fire(show, "click");
    await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for the second Show");
    assert.equal(textOf(p.byId("msg")), "", "the first Show, refused when its ask was taken, says nothing");
    await confirmWith(p, partsOf(panelOf(p)!), TYPED);
    await p.drawnWhen(() => textOf(value) === SHOWN_VALUE, "the password shown after the yes");
    await p.settle(60);
    assert.equal(textOf(p.byId("msg")), "", "nothing is said");
  } finally {
    p.dispose();
  }
});

test("an ask drawn as the popup opens is read again while it is drawn: when the ask ends in the worker, the panel goes", async () => {
  const { w, answer } = worker();
  w.ask = { use: "show", itemId: LOGIN_ID, wrongTries: 0, waitUntil: null };
  const p = await opened(answer);
  try {
    await p.drawnWhen(() => panelOf(p) !== undefined, "the standing ask, drawn at the open");
    const reads = sentOf(p, "askState").length;
    w.ask = null;
    w.version++;
    await p.drawnWhen(() => panelOf(p) === undefined, "the panel gone with the ask");
    assert.ok(sentOf(p, "askState").length > reads, "read again");
    assert.equal(p.byId("unlocked").hidden, false, "the list is back");
  } finally {
    p.dispose();
  }
});

test("a confirmed fill into a site outside the login's sites is asked first, with the fill's title; after the yes the fill goes on and nothing is said", async () => {
  const { w, answer } = worker();
  w.verdicts = ["ok"];
  const p = await opened(answer);
  try {
    await confirmedOtherSiteFill(p);
    await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for the fill");
    const a = partsOf(panelOf(p)!);
    assert.equal(a.title?.textContent, WORDS.titleFill);
    assert.equal(a.line?.textContent, WORDS.line, "the 30-second line, as for a show or a copy");
    assert.equal(p.page.active, a.field, "the focus is in the field");
    assert.deepEqual(sentOf(p, "fillFromPopup").map((m) => m["confirmedOtherSite"]), [undefined, QUESTION.confirm]);
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after the yes");
    await p.settle(60);
    assert.equal(textOf(p.byId("msg")), "", "the fill landed: nothing is said");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a fill's ask turned away, or a wait on it, fills nothing and says nothing of its own", async () => {
  for (const how of ["Cancel", "wait"] as const) {
    const { w, answer } = worker();
    w.verdicts = ["wait"];
    w.waitMs = 3_000;
    const p = await opened(answer);
    try {
      const { opener } = await confirmedOtherSiteFill(p);
      await p.drawnWhen(() => panelOf(p) !== undefined, "the ask for the fill");
      const a = partsOf(panelOf(p)!);
      if (how === "wait") {
        await confirmWith(p, a, TYPED);
        await p.drawnWhen(() => textOf(a.err!) === WORDS.wait(3), "the wait's line");
        await p.settle(60);
        assert.equal(textOf(p.byId("msg")), "", "the wait says only its own line");
      }
      await fire(a.cancel!, "click");
      await p.drawnWhen(() => panelOf(p) === undefined, `the ask gone (${how})`);
      await p.settle(60);
      assert.equal(textOf(p.byId("msg")), "", `nothing is said (${how})`);
      assert.equal(p.page.active, opener, "the focus is back on the press that asked");
      assert.deepEqual(p.errors, []);
    } finally {
      p.dispose();
    }
  }
});

test("a fill into one of the login's own sites is not asked", async () => {
  const { w, answer } = worker();
  w.fillMatches = true;
  const p = await opened(answer);
  try {
    const { body } = await loginView(p);
    const fill = find(body, (e) => e.className === "primary detail-fill")!;
    await fire(fill, "click");
    await p.drawnWhen(() => sentOf(p, "fillFromPopup").length === 1, "the fill sent");
    await p.settle(200);
    assert.equal(panelOf(p), undefined, "no ask");
    assert.equal(p.created().filter((e) => classes(e).includes("ask-panel")).length, 0, "no ask was ever drawn");
    assert.equal(textOf(p.byId("msg")), "");
  } finally {
    p.dispose();
  }
});

test("the lock notice: its line on the calm plate in place of any other lock line, and the master password only, with the focus in its field", async () => {
  const { w, answer } = worker();
  w.unlocked = false;
  w.notice = "ask-locked-after-wrong-answers";
  w.masterPasswordOnly = true;
  w.armed = true; // a quick unlock PIN armed in this browser: master password only, so it is not offered
  w.lockNotice = { kind: "idle", seconds: 900 }; // another lock line: the most specific one stands
  const p = await opened(answer);
  try {
    await p.drawnWhen(() => textOf(p.byId("msg")) === WORDS.locked, "the lock line");
    assert.ok(classes(p.byId("msg")).includes("info"), "on the calm plate");
    assert.ok(!classes(p.byId("msg")).includes("err"), "never in the error style");
    assert.equal(p.byId("qu-locked").hidden, true, "no PIN is offered");
    assert.equal(p.byId("qu-bio-locked").hidden, true, "no device unlock is offered");
    assert.equal(p.byId("qu-master-form").hidden, false, "the master password form");
    assert.equal(p.page.active, p.byId("password"), "the focus is in the master password field");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("without the lock, a locked popup keeps its PIN and says nothing of the ask", async () => {
  const { w, answer } = worker();
  w.unlocked = false;
  w.armed = true;
  const p = await opened(answer);
  try {
    await p.settle(60);
    assert.equal(p.byId("qu-locked").hidden, false, "the PIN is offered");
    assert.notEqual(textOf(p.byId("msg")), WORDS.locked);
  } finally {
    p.dispose();
  }
});

test("the field is emptied after every answer: ok, wrong, wait and an answer that failed, and after Cancel", async () => {
  const { w, answer } = worker();
  w.verdicts = ["wrong", "fail", "wait", "ok"];
  w.waitMs = 300;
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    for (const n of [1, 2, 3, 4]) {
      await confirmWith(p, a, TYPED); // after the wait (answer 3), only once Confirm acts again
      await p.drawnWhen(() => answersSent(p).length === n && a.field!.value === "", `the field emptied after answer ${n}`);
    }
    await p.drawnWhen(() => panelOf(p) === undefined, "the yes ends the ask");
    // And after Cancel, on a new ask.
    const again = await askedForShow(p);
    const b = partsOf(again.panel);
    await type(b.field!, TYPED);
    await fire(b.cancel!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "Cancel ends it");
    assert.equal(b.field!.value, "", "the field emptied after Cancel");
  } finally {
    p.dispose();
  }
});

test("an answer that failed draws nothing new: the ask stays with no line, and the field is emptied", async () => {
  const { w, answer } = worker();
  w.verdicts = ["fail"];
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    await confirmWith(p, a, TYPED);
    await p.drawnWhen(() => answersSent(p).length === 1 && a.field!.value === "", "the answer handed over");
    await p.settle(60);
    assert.ok(panelOf(p), "the ask stays");
    assert.equal(a.err?.hidden ?? true, true, "no line");
    assert.equal(p.page.active, a.field, "the focus is in the field");
  } finally {
    p.dispose();
  }
});

test("the typed password never appears in a captured log line, an error, the message, or the text of any element the popup made or reached, and no field keeps it once the ask is answered", async () => {
  const methods = ["log", "info", "warn", "error", "debug", "trace"] as const;
  const lines: string[] = [];
  const kept = methods.map((m) => console[m]);
  methods.forEach((m) => {
    console[m] = (...a: unknown[]) => void lines.push(a.map((x) => (typeof x === "string" ? x : JSON.stringify(x) ?? String(x))).join(" "));
  });
  const { w, answer } = worker();
  w.verdicts = ["wrong", "fail", "wait", "ok"];
  w.waitMs = 300;
  let p: Popup | undefined;
  /** Every element the popup made or reached by its id. */
  const every = (q: Popup): El[] => [...q.created(), ...q.reached().map((id) => q.byId(id))];
  try {
    p = await opened(answer);
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    for (const n of [1, 2, 3, 4]) {
      await type(a.field!, TYPED);
      assert.ok(!every(p).some((e) => textOf(e).includes(TYPED)), "the typed password is never drawn as text");
      await confirmWith(p, a, TYPED);
      await p.drawnWhen(() => answersSent(p!).length === n && a.field!.value === "", `answer ${n}`);
    }
    await p.drawnWhen(() => panelOf(p!) === undefined, "the ask ended");
    const again = await askedForShow(p);
    await type(partsOf(again.panel).field!, TYPED);
    await fire(partsOf(again.panel).cancel!, "click");
    await p.drawnWhen(() => panelOf(p!) === undefined, "cancelled");
    await p.settle(60);
    assert.equal(answersSent(p).length, 4, "the flow ran: four answers");
    assert.ok(!JSON.stringify(p.errors.map(String)).includes(TYPED), "no error carries it");
    assert.ok(!textOf(p.byId("msg")).includes(TYPED), "no message carries it");
    const holders = every(p).filter((e) => textOf(e).includes(TYPED) || String(e.value ?? "").includes(TYPED));
    assert.equal(holders.length, 0, "no element's text or value keeps it");
  } finally {
    methods.forEach((m, i) => {
      console[m] = kept[i]!;
    });
    p?.dispose();
  }
  assert.deepEqual(lines.filter((l) => l.includes(TYPED)), [], "no captured log line carries the typed password");
});

test("Confirm can't act while the field is empty: dimmed with aria-disabled, still focusable, and a press sends nothing", async () => {
  const { answer } = worker();
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    assert.equal(attr(a.confirm!, "aria-disabled"), "true", "dimmed while the field is empty");
    assert.equal(a.confirm!.disabled, false, "and still focusable (not disabled)");
    await fire(a.confirm!, "click");
    await p.settle(20);
    assert.equal(answersSent(p).length, 0, "a press sends nothing");
    await type(a.field!, TYPED);
    assert.notEqual(attr(a.confirm!, "aria-disabled"), "true", "it acts once something is typed");
    assert.notEqual(attr(a.cancel!, "aria-disabled"), "true", "Cancel always acts");
  } finally {
    p.dispose();
  }
});

test("Tab goes on from the ask to the rest of the popup: the panel holds no Tab, and Escape still turns the ask away", async () => {
  const { answer } = worker();
  const p = await opened(answer);
  try {
    const { panel } = await askedForShow(p);
    const a = partsOf(panel);
    focus(a.confirm!);
    const bubble = (e: El, props: Record<string, unknown>) => (e.bubble as (t: string, p: Record<string, unknown>) => Promise<{ prevented: boolean }>)("keydown", props);
    assert.equal((await bubble(a.confirm!, { key: "Tab", shiftKey: false })).prevented, false, "Tab from Confirm is not held");
    assert.equal(p.page.active, a.confirm, "the panel moves no focus at Tab");
    assert.equal((await bubble(a.field!, { key: "Tab", shiftKey: true })).prevented, false, "Shift+Tab from the field is not held");
    assert.equal((await bubble(a.confirm!, { key: "Escape" })).prevented, true, "Escape is the ask's Cancel");
    await p.drawnWhen(() => panelOf(p) === undefined, "the ask gone after Escape");
  } finally {
    p.dispose();
  }
});

// ---- the Safari build: the andvari app asks with Face ID, and the popup says only the refusals it is given ----

/**
 * The stand-in worker of the Safari build: the app's vault is open, and the app's refusals are the test's ([refuse]:
 * the code a reveal, a code's copy, a card detail's copy or a fill answers with, or null for a release).
 */
function safariWorker() {
  const w = {
    unlocked: true,
    fillMatches: false,
    refuse: { reveal: null as string | null, totp: null as string | null, card: null as string | null, fill: null as string | null },
  };
  const answer: Answer = async (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return w.unlocked ? { ...lockedStatus, unlocked: true, count: 1, email: EMAIL } : { ...lockedStatus, rememberedEmail: EMAIL };
      case "matches":
        return { locked: !w.unlocked, matches: [] };
      case "allItems":
        return { locked: !w.unlocked, items: w.unlocked ? [{ ...LOGIN, readOnly: true }] : [] };
      case "cardItems":
        return { locked: !w.unlocked, items: w.unlocked ? [CARD] : [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "scheduleClipboardClear":
        return { clearSeconds: 30 };
      case "reveal":
        return w.refuse.reveal === null ? { ok: true, secret: { username: null, password: SHOWN_VALUE, totpCode: null } } : { ok: false, code: w.refuse.reveal, error: "refused" };
      case "totp":
        if (msg["forCopy"] !== true) return { ok: false };
        return w.refuse.totp === null ? { ok: true, code: "123456", secondsLeft: 20 } : { ok: false, code: w.refuse.totp };
      case "revealCardField":
        return w.refuse.card === null ? { ok: true, value: "12/30" } : { ok: false, code: w.refuse.card, error: "refused" };
      case "fillFromPopup": {
        const confirmed = msg["confirmedOtherSite"] !== undefined;
        if (!confirmed && !w.fillMatches) return { ok: false, code: "not_allowed", error: "confirm other site", needsConfirm: QUESTION };
        return w.refuse.fill === null ? { ok: true, outcome: { filled: "both" } } : { ok: false, outcome: { filled: "nothing" }, code: w.refuse.fill, error: "refused" };
      }
      default:
        return undefined;
    }
  };
  return { w, answer };
}

/** The ask's messages, which the Safari build never sends: it has no ask in the worker. */
const askSent = (p: Popup) => p.sent.filter((m) => m.type === "askState" || m.type === "answerAsk" || m.type === "cancelAsk");

test("Safari: a Show the app refuses because the ask takes the master password only draws the refused state with its line and OK; nothing is shown; OK gives back the login's view and the focus", async () => {
  const { w, answer } = safariWorker();
  w.refuse.reveal = "master_password_only";
  const p = await opened(answer, "safari");
  try {
    const { body } = await loginView(p);
    const show = find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW)!;
    const value = find(body, (e) => e.className === "detail-value")!;
    focus(show);
    await fire(show, "click");
    await p.drawnWhen(() => panelOf(p) !== undefined, "the refused state");
    const a = partsOf(panelOf(p)!);
    assert.equal(a.refused?.hidden, false);
    assert.equal(textOf(a.refused!), WORDS.safariOnly, "the line, byte for byte");
    assert.deepEqual(a.shownPresses.map((b) => b.textContent), [WORDS.ok], "OK alone");
    assert.equal(a.field?.hidden, true, "no field");
    assert.equal(p.page.active, a.refused, "the focus on the line");
    assert.equal(p.byId("detail").hidden, true, "drawn in place of the login's view");
    assert.ok(!textOf(value).includes(SHOWN_VALUE), "nothing is shown");
    assert.equal(textOf(p.byId("msg")), "", "no other line");
    await fire(a.ok!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "gone after OK");
    assert.equal(p.byId("detail").hidden, false, "the login's view is back");
    assert.equal(p.page.active, show, "the focus is back on Show");
    assert.deepEqual(askSent(p), [], "no ask message");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("Safari: the refused state puts the focus on its line and brings the panel's top into view, so the line reads from its first word at any text size; Tab goes on to OK, and Escape on the panel goes back as OK does", async () => {
  const { w, answer } = safariWorker();
  w.refuse.reveal = "master_password_only";
  const p = await opened(answer, "safari");
  try {
    const { body } = await loginView(p);
    const show = find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW)!;
    /** Each scroll of the panel as the popup places it: how far it asked for (as JSON: the page's objects come from
     *  its own realm), and the id of what had the focus at that moment. */
    const scrolls: { how: string; focus: string }[] = [];
    const cta = p.byId("host-grant-cta");
    const place = cta.insertAdjacentElement as (where: string, n: El) => El;
    cta.insertAdjacentElement = (where: string, n: El) => {
      n.scrollIntoView = (how: unknown) => void scrolls.push({ how: JSON.stringify(how), focus: String((p.page.active as El | null)?.id ?? "") });
      return place(where, n);
    };
    focus(show);
    await fire(show, "click");
    await p.drawnWhen(() => panelOf(p) !== undefined, "the refused state");
    const panel = panelOf(p)!;
    const a = partsOf(panel);
    assert.equal(p.page.active, a.refused, "the focus on the line, which names the panel and is read first");
    assert.equal(a.refused!.tabIndex, -1, "the line takes the focus from the popup only, never from Tab");
    assert.deepEqual(scrolls.at(-1), { how: '{"block":"start"}', focus: "ask-refused" }, "once the focus is on the line, the panel's top is brought into view");
    const bubble = (e: El, props: Record<string, unknown>) => (e.bubble as (t: string, p: Record<string, unknown>) => Promise<{ prevented: boolean; stopped: boolean }>)("keydown", props);
    assert.equal((await bubble(a.refused!, { key: "Tab", shiftKey: false })).prevented, false, "Tab from the line is not held");
    assert.equal((await bubble(panel, { key: "Tab", shiftKey: false, target: a.refused })).prevented, false, "the panel holds no Tab");
    assert.equal(nextStop(panel, a.refused!), a.ok, "Tab goes on from the line to OK");
    assert.notEqual(panelOf(p), undefined, "Tab goes nowhere back");
    const esc = await bubble(panel, { key: "Escape", target: a.refused });
    assert.equal(esc.prevented, true, "Escape on the line is the panel's");
    assert.equal(esc.stopped, true, "the popup's own Escape never sees it");
    await p.drawnWhen(() => panelOf(p) === undefined, "gone after Escape on the panel");
    assert.equal(p.byId("detail").hidden, false, "the login's view is back, as after OK");
    assert.equal(p.page.active, show, "the focus is back on Show, as after OK");
    assert.deepEqual(askSent(p), []);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("Safari: a code's copy and a card detail's copy the app refuses because the ask takes the master password only draw the same line; nothing is copied", async () => {
  for (const what of ["code", "card"] as const) {
    const { w, answer } = safariWorker();
    if (what === "code") w.refuse.totp = "master_password_only";
    else w.refuse.card = "master_password_only";
    const p = await opened(answer, "safari");
    try {
      const press = what === "code" ? listChip(p) : p.created().find((e) => attr(e, "aria-label") === T.COPY_CARD_EXPIRY);
      assert.ok(press, `the ${what}'s copy press`);
      await fire(press, "click");
      await p.drawnWhen(() => panelOf(p) !== undefined, `the refused state for the ${what}'s copy`);
      const a = partsOf(panelOf(p)!);
      assert.equal(textOf(a.refused!), WORDS.safariOnly);
      assert.deepEqual(a.shownPresses.map((b) => b.textContent), [WORDS.ok]);
      assert.ok(!p.sent.some((m) => m.type === "scheduleClipboardClear"), "nothing is copied");
      await fire(a.ok!, "keydown", { key: "Escape" });
      await p.drawnWhen(() => panelOf(p) === undefined, "Escape does what OK does");
      assert.equal(p.byId("unlocked").hidden, false, "the list is back");
    } finally {
      p.dispose();
    }
  }
});

test("Safari: a Show or a copy refused because Face ID was not confirmed says nothing and draws nothing, as Face ID's own sheet has spoken", async () => {
  for (const what of ["show", "code", "card"] as const) {
    const { w, answer } = safariWorker();
    w.refuse = { reveal: "not_confirmed", totp: "not_confirmed", card: "not_confirmed", fill: null };
    const p = await opened(answer, "safari");
    try {
      let press: El | undefined;
      if (what === "show") press = find((await loginView(p)).body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW);
      else press = what === "code" ? listChip(p) : p.created().find((e) => attr(e, "aria-label") === T.COPY_CARD_EXPIRY);
      assert.ok(press, what);
      const asked = sentOf(p, what === "show" ? "reveal" : what === "code" ? "totp" : "revealCardField").length;
      await fire(press, "click");
      await p.drawnWhen(() => sentOf(p, what === "show" ? "reveal" : what === "code" ? "totp" : "revealCardField").length > asked, `the ${what} asked of the app`);
      await p.settle(80);
      assert.equal(textOf(p.byId("msg")), "", `${what}: nothing is said`);
      assert.equal(panelOf(p), undefined, `${what}: nothing is drawn`);
      assert.ok(!p.sent.some((m) => m.type === "scheduleClipboardClear"), "nothing is copied");
    } finally {
      p.dispose();
    }
  }
});

test("Safari: a confirmed fill into a site outside the login's sites that the app refuses because the ask takes the master password only draws the fill's line, never the show-or-copy line", async () => {
  const { w, answer } = safariWorker();
  w.refuse.fill = "master_password_only";
  const p = await opened(answer, "safari");
  try {
    const { opener } = await confirmedOtherSiteFill(p);
    await p.drawnWhen(() => panelOf(p) !== undefined, "the refused state for the fill");
    const a = partsOf(panelOf(p)!);
    assert.equal(textOf(a.refused!), WORDS.safariFillOnly, "the fill's line, byte for byte");
    assert.ok(!textOf(panelOf(p)!).includes(WORDS.safariOnly), "never the show-or-copy line");
    assert.deepEqual(a.shownPresses.map((b) => b.textContent), [WORDS.ok]);
    assert.equal(textOf(p.byId("msg")), "", "no other line");
    await fire(a.ok!, "click");
    await p.drawnWhen(() => panelOf(p) === undefined, "gone after OK");
    assert.equal(p.page.active, opener, "the focus is back on Fill");
    assert.deepEqual(askSent(p), []);
  } finally {
    p.dispose();
  }
});

test("Safari: neither line for a fill within the login's sites, which is not asked, nor for a show or copy's other refusals, which keep the lines they had", async () => {
  {
    const { w, answer } = safariWorker();
    w.fillMatches = true;
    w.refuse.fill = "master_password_only";
    const p = await opened(answer, "safari");
    try {
      const { body } = await loginView(p);
      await fire(find(body, (e) => e.className === "primary detail-fill")!, "click");
      await p.drawnWhen(() => textOf(p.byId("msg")) !== "", "the fill's own failure line");
      assert.equal(textOf(p.byId("msg")), fillErrorCopy("not_allowed"), "a fill within the login's sites keeps its own line");
      assert.equal(panelOf(p), undefined, "no refused state");
    } finally {
      p.dispose();
    }
  }
  for (const code of ["locked", "not_allowed"] as const) {
    const { w, answer } = safariWorker();
    w.refuse.reveal = code;
    const p = await opened(answer, "safari");
    try {
      const { body } = await loginView(p);
      await fire(find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW)!, "click");
      await p.drawnWhen(() => textOf(p.byId("msg")) !== "", `the line for ${code}`);
      assert.equal(textOf(p.byId("msg")), revealErrorCopy(code), `${code} keeps its line`);
      assert.equal(panelOf(p), undefined, `${code}: no refused state`);
    } finally {
      p.dispose();
    }
  }
});

test("Safari: the build never sends askState, answerAsk or cancelAsk: not at a Show, a code's copy, a card detail's copy, a fill, or a locked render", async () => {
  const { w, answer } = safariWorker();
  const p = await opened(answer, "safari");
  try {
    const { body } = await loginView(p);
    await fire(find(body, (e) => (e.dataset as Record<string, string> | undefined)?.["show"] === T.BTN_SHOW)!, "click");
    await p.drawnWhen(() => sentOf(p, "reveal").length === 1, "the Show");
    await fire(listChip(p)!, "click");
    await p.drawnWhen(() => sentOf(p, "totp").some((m) => m["forCopy"] === true), "the code's copy");
    await fire(p.created().find((e) => attr(e, "aria-label") === T.COPY_CARD_EXPIRY)!, "click");
    await p.drawnWhen(() => sentOf(p, "revealCardField").length === 1, "the card's copy");
    await p.settle(200);
    assert.deepEqual(askSent(p), [], "unlocked: no ask message");
  } finally {
    p.dispose();
  }
  w.unlocked = false;
  const q = await opened(answer, "safari");
  try {
    await q.settle(200);
    assert.deepEqual(askSent(q), [], "locked: no ask message");
  } finally {
    q.dispose();
  }
});

// ---- the look (popup.css): the popup's rules for its panels and presses ----

const css = readFileSync(fileURLToPath(new URL("../popup.css", import.meta.url)), "utf-8").replace(/\/\*[\s\S]*?\*\//g, "");
/** Every declaration block whose selector list names [selector] exactly, joined. */
const rulesOf = (selector: string): string =>
  [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .filter((m) => m[1]!.split(",").map((s) => s.replace(/\s+/g, " ").trim()).includes(selector))
    .map((m) => m[2]!)
    .join(";");

test("the look: the presses wrap whole with Confirm on top when they can't share a row, no left accent bar, and a dimmed press stays a press", () => {
  const acts = rulesOf(".ask-acts");
  assert.match(acts, /display:\s*flex/);
  assert.match(acts, /flex-wrap:\s*wrap-reverse/, "a press that doesn't fit goes above: Confirm on top, Cancel under it");
  const press = rulesOf(".ask-acts > button");
  assert.match(press, /flex:\s*1 0 auto/, "each press takes its whole row when they stack");
  assert.match(press, /width:\s*auto/, "never the primary press's whole width beside Cancel");
  assert.match(press, /white-space:\s*normal/, "its words wrap inside it, never past its edge");
  const dimmed = rulesOf('.ask-acts > button[aria-disabled="true"]');
  assert.match(dimmed, /opacity:/, "a press that can't act yet is dimmed");
  assert.match(dimmed, /cursor:\s*not-allowed/);
  for (const m of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (/\.ask-/.test(m[1]!)) assert.ok(!/border-left/.test(m[2]!), `${m[1]!.trim()} draws no left accent bar`);
  }
});
