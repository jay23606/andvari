// node --test. Asking before showing or copying, second set, the extension's worker (these cases pin required behaviour; change one only with a
// written security review). The real background.ts, driven through testing/bgharness.ts.
//  - Show and copy in the popup go through the ask when no grace is open in this worker: the popup's roads to a value
//    (the explicit `reveal`, `revealCardField`, `totp`) hand out nothing outside the grace, or wait on an ask that a
//    cancel or a lock ends with nothing; the one road (`requestSecret`) hands the value over once after the yes.
//  - The grace is the worker's: 30 s from the yes on the monotonic clock (performance.now), not extended by uses, ended
//    by a lock and by a new worker life (memory only).
//  - Wrong answers are counted per account in this browser and survive a new worker life; the fifth locks the vault,
//    with its notice and master-password-only, over a new worker life too; the ask's change version never goes back.
//  - Turning the setting off is asked first even inside the grace, sends nothing, and is kept over a new worker life.
//  - Fills are NOT gated: a page's fill of its own site's login and the popup's fill work with no grace and put
//    no ask on show. Their rules stay: a page frame gets only a login saved for its own browser-set origin, never a
//    code, a card field or a value through the ask's messages.
//  - (the controls) inside the grace, and on today's code with no gate, each popup road hands its value out.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import { passTime, settle, signedInWorld } from "./testing/bgharness.ts";
import { currentCode } from "./totp.ts";

const ORIGIN = "https://vault.smith.example";
const BANK = "https://bank.example";
const EVIL = "https://evil.example";
const BANK_PW = "a2-ext-pw-Kd4Vn8Rq";
const CODE_KEY = "GEZDGNBVGY3TQOJQ";
const CODE_URI = `otpauth://totp/andvari?secret=${CODE_KEY}`;
const CARD_NUMBER = "4000056655665556";
const CARD_CODE = "7319";
const GRACE_MS = 30_000;
const LOCK_AFTER = 5;

// ---- the monotonic clock, moved apart from the wall clock (the harness moves the wall clock with passTime) ----
const realPerfNow = performance.now.bind(performance);
let monoSkew = 0;
// While set, the clock's real part stands still at this value, so only passMono moves it: a slow machine cannot
// carry a step across the grace's edge.
let monoFrozen: number | null = null;
Object.defineProperty(performance, "now", { configurable: true, writable: true, value: () => (monoFrozen ?? realPerfNow()) + monoSkew });
const passMono = (ms: number) => {
  monoSkew += ms;
};
const passBoth = (ms: number) => {
  passMono(ms);
  passTime(ms);
};
afterEach(() => {
  monoSkew = 0;
  monoFrozen = null;
});

type W = Awaited<ReturnType<typeof signedInWorld>>["w"];

async function world() {
  const made = await signedInWorld({
    origin: ORIGIN,
    setup: ({ acct }) => {
      const v = acct.personalVaultId;
      acct.addItem(v, { type: "login", name: "bank", login: { username: "alice", password: BANK_PW, totp: CODE_URI, uris: [BANK] } });
      acct.addItem(v, { type: "card", name: "everyday", card: { number: CARD_NUMBER, expMonth: "4", expYear: "2031", securityCode: CARD_CODE, cardholderName: "A Holder" } }, 2);
    },
  });
  const { world: wd, w } = made;
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId as string;
  const cardId = (await w.popup({ type: "cardItems" })).items[0].itemId as string;
  return { ...made, bankId, cardId };
}

type AskView = { ask: { use: string; itemId: string | null; wrongTries: number } | null; askAgainOn: boolean; notice?: string | null; version?: number; masterPasswordOnly?: boolean };

/** The popup's view of the ask; fails by name when the worker does not answer it (today no ask message is routed). */
async function askState(w: W): Promise<AskView> {
  const st = (await w.popup({ type: "askState" })) as AskView | undefined;
  assert.ok(st && "ask" in st, "the worker does not answer askState: the ask is not wired in the worker (asking before showing or copying)");
  return st;
}

async function asking(w: W, why: string) {
  const st = await askState(w);
  assert.ok(st.ask, `${why}: no ask is on show`);
  return st.ask;
}

/** A popup message, called once: done within a few turns, or still waiting (on an ask, if right). */
async function call(w: W, msg: unknown): Promise<{ done: true; value: unknown } | { done: false; pending: Promise<unknown> }> {
  let out: { value: unknown } | null = null;
  const p = (w.popup(msg) as Promise<unknown>).then((value) => {
    out = { value };
    return value;
  });
  await settle();
  return out === null ? { done: false, pending: p } : { done: true, value: (out as { value: unknown }).value };
}

/** The popup's roads to a value, each with how to tell that it handed one out. */
function popupRoads(bankId: string, cardId: string) {
  // The code of now or of two seconds before (the call may have crossed a step of the code).
  const isCode = (v: unknown) => [Date.now(), Date.now() - 2_000].map((t) => currentCode(CODE_URI, t).code).includes((v as { code?: string } | undefined)?.code ?? "-");
  const said = (v: unknown) => JSON.stringify(v ?? null);
  return [
    { name: "reveal (the popup's Show and Copy of the password)", msg: { type: "reveal", itemId: bankId, host: BANK, explicit: true }, handed: (v: unknown) => said(v).includes(BANK_PW) },
    { name: "revealCardField number", msg: { type: "revealCardField", itemId: cardId, field: "number" }, handed: (v: unknown) => said(v).includes(CARD_NUMBER) },
    { name: "revealCardField cvv", msg: { type: "revealCardField", itemId: cardId, field: "cvv" }, handed: (v: unknown) => (v as { value?: string } | undefined)?.value === CARD_CODE },
    { name: "totp, copied", msg: { type: "totp", itemId: bankId, forCopy: true }, handed: isCode },
    { name: "totp, shown", msg: { type: "totp", itemId: bankId }, handed: isCode },
  ];
}

async function answer(w: W, password: string): Promise<string | undefined> {
  return ((await w.popup({ type: "answerAsk", password })) as { answer?: string } | undefined)?.answer;
}

/** One wrong answer, counted: a rising delay ("wait") is waited out on both clocks before the answer is given again. */
async function wrongAnswer(w: W): Promise<void> {
  for (let tries = 0; tries < 10; tries++) {
    const r = await answer(w, "not the master password");
    if (r !== "wait") {
      assert.equal(r, "wrong");
      return;
    }
    passBoth(61_000);
  }
  assert.fail("the rising delay never ended");
}

/** Open the worker's grace with a yes to a show of the bank password: the value comes once, after the yes. */
async function openGrace(w: W, bankId: string, password: string) {
  const got = await call(w, { type: "requestSecret", itemId: bankId, field: "password", use: "show" });
  assert.equal(got.done, false, "a show outside the grace was handed over with no ask");
  await asking(w, "a show outside the grace");
  assert.equal(await answer(w, password), "ok");
  const r = (await (got as { pending: Promise<unknown> }).pending) as { value?: string } | undefined;
  assert.equal(r?.value, BANK_PW);
}

test("the controls: each popup road hands its value out inside the grace, and on today's code with no gate at all", async () => {
  const { w, acct, bankId, cardId } = await world();
  const wired = ((await w.popup({ type: "askState" })) as AskView | undefined)?.ask !== undefined;
  if (wired) await openGrace(w, bankId, acct.password);
  for (const road of popupRoads(bankId, cardId)) {
    const o = await call(w, road.msg);
    assert.equal(o.done, true, `${road.name}: waits inside the grace`);
    assert.ok(road.handed((o as { value: unknown }).value), `${road.name}: hands nothing out inside the grace (the rig is wrong, or the road was retired)`);
  }
});

test("outside the grace no popup road hands out a value; a waiting one is ended with nothing by a cancel, and by a lock", async () => {
  for (const end of ["cancel", "lock"] as const) {
    const { w, acct, bankId, cardId } = await world();
    for (const road of popupRoads(bankId, cardId)) {
      const o = await call(w, road.msg);
      if (o.done) {
        assert.ok(!road.handed(o.value), `${road.name}: handed out a value outside the grace, with no ask before it`);
        continue;
      }
      const a = await asking(w, `${road.name} waits`);
      assert.ok(a.use === "show" || a.use === "copy", `${road.name}: waits on an ask for a use of a secret, not ${a.use}`);
      if (end === "cancel") await w.popup({ type: "cancelAsk" });
      else await w.popup({ type: "lock" });
      const after = await o.pending;
      assert.ok(!road.handed(after), `${road.name}: handed out a value after a ${end} ended its ask`);
      if (end === "lock") {
        const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
        assert.ok((r as { ok?: boolean } | undefined)?.ok, "the rig: the unlock after the lock");
        assert.equal((await askState(w)).ask, null, `${road.name}: the unlock resumed the ask`);
      }
    }
  }
});

test("the one road: asked first, then the value once after the yes; a later request takes the place of an earlier one", async () => {
  const { w, acct, bankId, cardId } = await world();
  const cases = [
    { itemId: bankId, field: "password", value: BANK_PW },
    { itemId: bankId, field: "totp", value: CODE_URI },
    { itemId: cardId, field: "cardNumber", value: CARD_NUMBER },
    { itemId: cardId, field: "cardCode", value: CARD_CODE },
  ];
  for (const c of cases) {
    for (const use of ["show", "copy"]) {
      passBoth(GRACE_MS + 1);
      const first = await call(w, { type: "requestSecret", itemId: c.itemId, field: c.field, use });
      assert.equal(first.done, false, `${c.field} for ${use}: handed over with no ask`);
      const a = await asking(w, `${c.field} for ${use}`);
      assert.equal(a.use, use);
      assert.equal(a.itemId, c.itemId);
      const second = await call(w, { type: "requestSecret", itemId: c.itemId, field: c.field, use });
      assert.equal((await (first as { pending: Promise<unknown> }).pending as { value?: unknown } | undefined)?.value ?? null, null, "an earlier request hears null when a later one takes its place");
      assert.equal(await answer(w, acct.password), "ok");
      const got = (await (second as { pending: Promise<unknown> }).pending) as { value?: string } | undefined;
      const value = got?.value ?? "";
      assert.ok(value === c.value || (c.field === "totp" && value.includes(CODE_KEY)), `${c.field} for ${use}: the field's own value after the yes`);
    }
  }
});

test("the grace is this worker's, 30 s from the yes on the monotonic clock, not extended; a lock and a new worker life end it", async () => {
  const { world: wd, w, acct, bankId, cardId } = await world();
  monoFrozen = realPerfNow();
  await openGrace(w, bankId, acct.password);
  const roads = popupRoads(bankId, cardId);
  for (const step of [10_000, 19_000]) {
    passMono(step);
    for (const road of roads) {
      const o = await call(w, road.msg);
      assert.ok(o.done && road.handed(o.value), `${road.name}: inside the grace it comes at once`);
    }
  }
  passMono(1_001);
  const late = await call(w, roads[0]!.msg);
  assert.ok(!(late.done && roads[0]!.handed(late.value)), "a use inside the grace extended it");
  if (!late.done) await w.popup({ type: "cancelAsk" });
  // The wall clock does not count: ten minutes forward with one real second is inside; 30 s real with the wall still is
  // over. Ten minutes stays under the worker's 15-minute idle lock, which counts on the wall clock.
  await openGrace(w, bankId, acct.password);
  passTime(600_000);
  passMono(1_000);
  const inside = await call(w, roads[0]!.msg);
  assert.ok(inside.done && roads[0]!.handed(inside.value), "the grace was measured on the wall clock");
  passMono(GRACE_MS);
  const outside = await call(w, roads[0]!.msg);
  assert.ok(!(outside.done && roads[0]!.handed(outside.value)), "the grace was measured on the wall clock, which stood still");
  if (!outside.done) await w.popup({ type: "cancelAsk" });
  // A new worker life (the browser stopped the worker): the grace was in memory only.
  await openGrace(w, bankId, acct.password);
  const next = await wd.start();
  const afterRestart = await call(next, roads[0]!.msg);
  assert.ok(!(afterRestart.done && roads[0]!.handed(afterRestart.value)), "a grace survived a new worker life");
  if (!afterRestart.done) await next.popup({ type: "cancelAsk" });
  // A lock.
  await openGrace(next, bankId, acct.password);
  await next.popup({ type: "lock" });
  await next.popup({ type: "unlock", email: acct.email, password: acct.password });
  const afterLock = await call(next, roads[0]!.msg);
  assert.ok(!(afterLock.done && roads[0]!.handed(afterLock.value)), "a grace survived a lock");
});

test("wrong answers are counted in this browser over a new worker life; the fifth locks with its notice and master password only, kept over a new life; the version never goes back", async () => {
  const { world: wd, w, acct, bankId } = await world();
  await call(w, { type: "requestSecret", itemId: bankId, field: "password", use: "show" });
  await asking(w, "a show");
  const v0 = (await askState(w)).version ?? 0;
  for (let k = 0; k < 3; k++) await wrongAnswer(w);
  const v1 = (await askState(w)).version ?? 0;
  assert.ok(v1 > v0, "the change version rises with each wrong answer");
  const next = await wd.start();
  const restarted = await askState(next);
  assert.ok((restarted.version ?? 0) >= v1, "the change version went back over a new worker life");
  await call(next, { type: "requestSecret", itemId: bankId, field: "password", use: "show" });
  assert.equal((await asking(next, "after a new worker life")).wrongTries, 3, "the count survived a new worker life");
  for (let k = 0; k < LOCK_AFTER - 3; k++) {
    if (k === LOCK_AFTER - 4) {
      // The fifth answer may be refused as "wait" too; the lock comes with the fifth COUNTED wrong answer.
      for (let tries = 0; tries < 10 && (await answer(next, "not the master password")) === "wait"; tries++) passBoth(61_000);
    } else await wrongAnswer(next);
  }
  const locked = await askState(next);
  assert.equal(locked.notice, "ask-locked-after-wrong-answers");
  assert.equal(locked.masterPasswordOnly, true);
  assert.equal(((await next.popup({ type: "status" })) as { unlocked?: boolean }).unlocked, false, "the fifth wrong answer locks the vault");
  const third = await wd.start();
  const kept = await askState(third);
  assert.equal(kept.notice, "ask-locked-after-wrong-answers", "the notice survives a new worker life");
  assert.equal(kept.masterPasswordOnly, true, "master password only survives a new worker life");
  assert.ok((kept.version ?? 0) > v1, "the version after the lock is above every earlier one");
  // The master password opens it and clears both.
  const r = await third.popup({ type: "unlock", email: acct.email, password: acct.password });
  assert.ok((r as { ok?: boolean }).ok);
  const cleared = await askState(third);
  assert.equal(cleared.notice ?? null, null);
  assert.equal(cleared.masterPasswordOnly ?? false, false);
});

test("turning the setting off is asked first even inside the grace, sends nothing, and is kept over a new worker life", async () => {
  const { world: wd, w, acct, bankId } = await world();
  await openGrace(w, bankId, acct.password);
  const sentBefore = wd.log.length;
  const off = await call(w, { type: "setAskAgain", on: false });
  const a = await asking(w, "turning the setting off inside the grace");
  assert.equal(a.use, "setting-off");
  assert.equal(a.itemId, null);
  assert.equal((await askState(w)).askAgainOn, true, "not off before the yes");
  assert.equal(await answer(w, acct.password), "ok");
  if (!off.done) await off.pending;
  assert.equal((await askState(w)).askAgainOn, false);
  const aboutIt = wd.log.slice(sentBefore).filter((l: { path: string; body?: unknown }) => /\/ask/i.test(l.path) || /"(ask[A-Za-z_]*|[A-Za-z_]*Ask[A-Za-z_]*|[A-Za-z_]*_ask[A-Za-z_]*)"\s*:/.test(JSON.stringify(l.body ?? null)));
  assert.deepEqual(aboutIt, [], "turning the setting off sent it to the server");
  const next = await wd.start();
  assert.equal((await askState(next)).askAgainOn, false, "the setting is kept in this browser over a new worker life");
  await next.popup({ type: "setAskAgain", on: true });
  assert.equal((await askState(next)).askAgainOn, true, "turning it on is at once");
});

/** The bank tab's content script, which redeems a fill request at the tab's origin, as the real one does. */
function contentScriptOf(wd: { tabs: Map<number, { url: string }>; tabAnswer: unknown }, w: W, redeemed: unknown[]) {
  wd.tabAnswer = async (tabId: number, msg: { type: string; itemId: string }) => {
    if (msg.type !== "fillItem") return undefined;
    const origin = new URL(wd.tabs.get(tabId)!.url).origin;
    const r = (await w.page({ type: "reveal", itemId: msg.itemId, host: new URL(origin).hostname }, tabId, origin)) as { ok?: boolean; secret?: unknown };
    redeemed.push(r?.secret);
    return r?.ok ? { filled: "both" } : { filled: "nothing", code: "no_fields" };
  };
}

test("fills are not gated (by design): with the setting on and no grace, the page's fill and the popup's fill work and put no ask on show", async () => {
  const { world: wd, w, bankId } = await world();
  const own = (await w.page({ type: "reveal", itemId: bankId, host: "bank.example" }, 7, BANK)) as { ok?: boolean; secret?: { password?: string } };
  assert.equal(own.ok, true, `the page's fill of its own login: ${JSON.stringify(own)}`);
  assert.equal(own.secret?.password, BANK_PW);
  const redeemed: unknown[] = [];
  contentScriptOf(wd as never, w, redeemed);
  const filled = (await w.popup({ type: "fillFromPopup", itemId: bankId, page: BANK })) as { ok?: boolean };
  assert.equal(filled.ok, true, `the popup's fill: ${JSON.stringify(filled)}`);
  assert.ok(JSON.stringify(redeemed).includes(BANK_PW), "the fill reached the page's own field");
  const st = (await w.popup({ type: "askState" })) as AskView | undefined;
  assert.equal(st?.ask ?? null, null, "a fill put an ask on show");
});

test("the fill path hands a value only to a frame of the login's own site: never another origin, a code, a card field, or the ask's road", async () => {
  const { w, bankId, cardId } = await world();
  // Another site's page, and another site's frame inside the bank's tab.
  for (const [what, r] of [
    ["another site's page", await w.page({ type: "reveal", itemId: bankId, host: "bank.example" }, 8, EVIL)],
    ["another site's frame in the bank's tab", await w.page({ type: "reveal", itemId: bankId, host: "bank.example" }, 7, EVIL, 3)],
  ] as const) {
    assert.ok(!JSON.stringify(r ?? null).includes(BANK_PW), `${what} got the bank password through the fill path`);
  }
  // A page frame, even the bank's own, gets no code, no card field, no list and nothing through the ask's messages.
  for (const msg of [
    { type: "totp", itemId: bankId, forCopy: true },
    { type: "revealCardField", itemId: cardId, field: "number" },
    { type: "allItems" },
    { type: "requestSecret", itemId: bankId, field: "password", use: "show" },
    { type: "requestSecret", itemId: cardId, field: "cardNumber", use: "copy" },
  ]) {
    const r = await w.page(msg, 7, BANK);
    const text = JSON.stringify(r ?? null);
    assert.ok(!text.includes(BANK_PW) && !text.includes(CARD_NUMBER) && !text.includes(currentCode(CODE_URI, Date.now()).code), `${msg.type} from the bank's own page handed out a value: ${text}`);
  }
});
