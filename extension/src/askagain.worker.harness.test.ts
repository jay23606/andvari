// node --test. The ask before the popup shows or copies a secret, in the real worker (background.ts driven through
// testing/bgharness.ts): who may send the ask's messages, the grace, the wrong answers and the unlocks, the change
// version, the popup's roads to a value, and the fill, which is not asked.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import { ASK_REQ_TYPES } from "./askagain.ts";
import { SENDER_CLASS, senderGate } from "./sendergate.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";

const BANK = "https://bank.example";
const PW = "own-ask-bank-pw-Hx3Lp";
const OTP = "otpauth://totp/andvari?secret=GEZDGNBVGY3TQOJQ";
const NUMBER = "4000056655665556";
const CVC = "7319";
const PIN = "Rv8!mq3Xy";

// The monotonic clock, moved on its own (the wall clock stays).
const realNow = performance.now.bind(performance);
let skew = 0;
Object.defineProperty(performance, "now", { configurable: true, writable: true, value: () => realNow() + skew });
afterEach(() => {
  skew = 0;
});

async function world() {
  const made = await signedInWorld({
    setup: ({ acct }) => {
      acct.addItem(acct.personalVaultId, { type: "login", name: "bank", login: { username: "alice", password: PW, totp: OTP, uris: [BANK] } });
      acct.addItem(acct.personalVaultId, { type: "card", name: "card", card: { number: NUMBER, expMonth: "4", expYear: "2031", securityCode: CVC, cardholderName: "A Holder" } }, 2);
    },
  });
  made.world.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await made.w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId;
  const cardId = (await made.w.popup({ type: "cardItems" })).items[0].itemId;
  return { ...made, bankId, cardId };
}

/** A popup message, sent once: done within a few turns, or still waiting. */
async function call(w, msg) {
  let out = null;
  const pending = w.popup(msg).then((value) => {
    out = { value };
    return value;
  });
  await settle();
  return out === null ? { done: false, pending } : { done: true, value: out.value };
}

async function askState(w) {
  const st = await w.popup({ type: "askState" });
  assert.ok(st && "ask" in st && typeof st.version === "number", `the worker answers askState in full: ${JSON.stringify(st)}`);
  return st;
}

const answer = async (w, password) => (await w.popup({ type: "answerAsk", password }))?.answer;
const show = (bankId) => ({ type: "requestSecret", itemId: bankId, field: "password", use: "show" });

/** A yes to a show of the bank password: nothing before it, the value once after it. */
async function openGrace(w, bankId, password) {
  const got = await call(w, show(bankId));
  assert.equal(got.done, false, "a show outside the grace came with no ask");
  assert.equal((await askState(w)).ask?.use, "show");
  assert.equal(await answer(w, password), "ok");
  assert.equal((await got.pending)?.value, PW);
}

test("the ask's messages are our own pages' only: a content script or a page is refused, the origin counts where it is set", () => {
  const base = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";
  const own = "chrome-extension://abcdefghijklmnopabcdefghijklmnop";
  for (const type of ASK_REQ_TYPES) {
    assert.equal(SENDER_CLASS[type], "extension", type);
    assert.equal(senderGate(type, { url: `${base}popup.html`, origin: own }, base).refused, false, `${type} from our popup`);
    assert.equal(senderGate(type, { url: "moz-extension://6b3f2c1e-0d4a-4e8b-9c7d-1a2b3c4d5e6f/popup.html" }, "moz-extension://6b3f2c1e-0d4a-4e8b-9c7d-1a2b3c4d5e6f/").refused, false, `${type} from the Firefox popup`);
    for (const sender of [
      { id: "abcdefghijklmnopabcdefghijklmnop", url: `${BANK}/login`, origin: BANK, tab: { id: 7 }, frameId: 0 },
      { url: `${base}popup.html`, origin: "chrome-extension://ponmlkjihgfedcbaponmlkjihgfedcba" },
      { url: `${base}popup.html`, origin: "https://evil.example" },
      { url: `${base}popup.html`, origin: "null" },
      { id: "abcdefghijklmnopabcdefghijklmnop" },
    ]) {
      assert.equal(senderGate(type, sender, base).refused, true, `${type} from ${JSON.stringify(sender)}`);
    }
  }
});

test("in the worker a page's ask messages do nothing: no value, no ask of its own, no peek, and its right password opens nothing", async () => {
  const { w, acct, bankId } = await world();
  const got = await w.page({ type: "requestSecret", itemId: bankId, field: "password", use: "copy" }, 7, BANK);
  assert.ok(!JSON.stringify(got ?? null).includes(PW), "a page's request handed the password over");
  assert.equal((await askState(w)).ask, null, "a page's request put an ask on show");
  const waiting = await call(w, show(bankId));
  assert.equal(waiting.done, false);
  const before = (await askState(w)).ask;
  assert.ok(before, "the popup's show is asked");
  for (const msg of [{ type: "answerAsk", password: acct.password }, { type: "cancelAsk" }, { type: "setAskAgain", on: false }]) {
    await w.page(msg, 7, BANK);
    await settle();
    assert.deepEqual((await askState(w)).ask, before, `${msg.type} from a page changed the ask`);
  }
  assert.ok(!JSON.stringify((await w.page({ type: "askState" }, 7, BANK)) ?? null).includes(bankId), "a page read the ask");
  assert.equal((await askState(w)).askAgainOn, true);
  await w.popup({ type: "cancelAsk" });
  assert.equal((await waiting.pending)?.value ?? null, null, "a cancel hands nothing");
});

test("the grace is 30 s from the yes on the monotonic clock, not extended by uses, and ended by a lock and by a new worker life", async () => {
  const { world: wd, w, acct, bankId } = await world();
  await openGrace(w, bankId, acct.password);
  skew += 15_000;
  assert.deepEqual(await call(w, show(bankId)), { done: true, value: { value: PW } }, "inside the grace a show comes at once");
  skew += 14_000;
  assert.deepEqual(await call(w, show(bankId)), { done: true, value: { value: PW } }, "inside the grace a show comes at once");
  skew += 1_001;
  const late = await call(w, show(bankId));
  assert.equal(late.done, false, "a use inside the grace extended it");
  await w.popup({ type: "cancelAsk" });
  await openGrace(w, bankId, acct.password);
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  const afterLock = await call(w, show(bankId));
  assert.equal(afterLock.done, false, "a grace survived a lock");
  await w.popup({ type: "cancelAsk" });
  await openGrace(w, bankId, acct.password);
  const next = await wd.start();
  const afterLife = await call(next, show(bankId));
  assert.equal(afterLife.done, false, "a grace survived a new worker life");
  await next.popup({ type: "cancelAsk" });
});

/** The rig: the server answers a quick unlock's forced refresh with a fresh pair (as the quick-unlock tests do). */
function refreshAnswered(server) {
  server.override = (method, path, body) => {
    if (method !== "POST" || path !== "/api/v1/auth/refresh") return null;
    const uid = String(body.refreshToken).replace(/^rt-/, "");
    return new Response(JSON.stringify({ accessToken: `at-${uid}`, refreshToken: `rt-${uid}` }), { status: 200, headers: { "content-type": "application/json" } });
  };
}

test("five wrong answers lock with the notice and master password only; a quick unlock never clears them and is refused while they stand; the master password clears all three", async () => {
  const { w, acct, bankId, server } = await world();
  refreshAnswered(server);
  assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true, "the rig: a PIN");
  await call(w, show(bankId));
  for (let k = 1; k <= 2; k++) {
    assert.equal(await answer(w, "not the master password"), "wrong");
    assert.equal((await askState(w)).ask?.wrongTries, k);
  }
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlockWithPin", pin: PIN })).ok, true, "the PIN opens before the lock of the ask");
  await call(w, show(bankId));
  assert.equal((await askState(w)).ask?.wrongTries, 2, "a quick unlock cleared the count");
  for (let k = 3; k <= 5; k++) assert.equal(await answer(w, "not the master password"), "wrong");
  assert.equal((await w.popup({ type: "status" })).unlocked, false, "the fifth wrong answer locks the vault");
  const locked = await askState(w);
  assert.equal(locked.notice, "ask-locked-after-wrong-answers");
  assert.equal(locked.masterPasswordOnly, true);
  assert.notEqual((await w.popup({ type: "unlockWithPin", pin: PIN })).ok, true, "a PIN opened the vault while master password only stands");
  assert.equal((await w.popup({ type: "status" })).unlocked, false);
  const still = await askState(w);
  assert.equal(still.notice, "ask-locked-after-wrong-answers", "a refused quick unlock cleared the notice");
  assert.equal(still.masterPasswordOnly, true);
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  const cleared = await askState(w);
  assert.equal(cleared.notice, null);
  assert.equal(cleared.masterPasswordOnly, false);
  await call(w, show(bankId));
  assert.equal((await askState(w)).ask?.wrongTries, 0, "the master password cleared the count");
});

test("the change version rises with each change and never goes back over a new worker life", async () => {
  const { world: wd, w, bankId } = await world();
  const v0 = (await askState(w)).version;
  await call(w, show(bankId));
  const v1 = (await askState(w)).version;
  assert.ok(v1 > v0, "an ask on show raised the version");
  assert.equal(await answer(w, "not the master password"), "wrong");
  const v2 = (await askState(w)).version;
  assert.ok(v2 > v1, "a wrong answer raised the version");
  const next = await wd.start();
  assert.ok((await askState(next)).version > v2, "the version went back over a new worker life");
});

test("the popup's reveal, revealCardField and copied totp ask outside the grace and hand nothing before the yes; the code chips' ticker never asks", async () => {
  const { w, acct, bankId, cardId } = await world();
  const roads = [
    { msg: { type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "password" }, handed: (v) => v?.secret?.password === PW },
    { msg: { type: "revealCardField", itemId: cardId, field: "number" }, handed: (v) => v?.value === NUMBER },
    { msg: { type: "revealCardField", itemId: cardId, field: "cvv" }, handed: (v) => v?.value === CVC },
    { msg: { type: "totp", itemId: bankId, forCopy: true }, handed: (v) => typeof v?.code === "string" && v.code.length > 0 },
  ];
  for (const road of roads) {
    skew += 31_000;
    const o = await call(w, road.msg);
    assert.equal(o.done, false, `${JSON.stringify(road.msg)} answered with no ask`);
    const a = (await askState(w)).ask;
    assert.ok(a && (a.use === "show" || a.use === "copy"), `${JSON.stringify(road.msg)} put no ask on show`);
    assert.equal(await answer(w, acct.password), "ok");
    assert.ok(road.handed(await o.pending), `${JSON.stringify(road.msg)} handed nothing after the yes`);
  }
  // The chips' ticker (a totp with no forCopy): inside the grace the last yes opened it gets the code at once;
  // outside it, it is told an ask is needed and puts no ask on show.
  const ticker = { type: "totp", itemId: bankId };
  const inGrace = await call(w, ticker);
  assert.equal(inGrace.done, true, "the ticker waited inside the grace");
  assert.ok(typeof inGrace.value?.code === "string" && inGrace.value.code.length > 0, `the ticker got no code inside the grace: ${JSON.stringify(inGrace.value)}`);
  skew += 31_000;
  const outside = await call(w, ticker);
  if (!outside.done) {
    await w.popup({ type: "cancelAsk" });
    await outside.pending;
  }
  assert.equal(outside.done, true, "the ticker waited on an ask outside the grace");
  assert.deepEqual(outside.value, { ok: false, code: "ask_needed" });
  assert.equal((await askState(w)).ask, null, "the ticker put an ask on show");
});

test("a fill is not asked: a page's fill of its own login works with no grace and puts no ask on show", async () => {
  const { w, bankId } = await world();
  const own = await w.page({ type: "reveal", itemId: bankId, host: "bank.example" }, 7, BANK);
  assert.equal(own?.ok, true, JSON.stringify(own));
  assert.equal(own.secret?.password, PW);
  assert.equal((await askState(w)).ask, null, "a fill put an ask on show");
});

test("an answer is checked on this device: out of reach of the server the right password is a yes, a wrong one a wrong answer, and nothing is dialed, in this worker life and the next", async () => {
  const { world: wd, w, acct, bankId, server } = await world();
  wd.servers.delete(server.origin); // the server is out of reach from here on
  let lw = w;
  for (const life of ["this life", "the next life"]) {
    if (life === "the next life") lw = await wd.start(); // the session comes back from its snapshot, still offline
    const got = await call(lw, show(bankId));
    assert.equal(got.done, false, `${life}: a show outside the grace came with no ask`);
    const dialed = wd.log.length;
    assert.equal(await answer(lw, "not the master password"), "wrong", `${life}: a wrong password offline`);
    assert.ok((await askState(lw)).ask?.wrongTries >= 1, `${life}: the wrong answer is counted`);
    assert.equal(await answer(lw, acct.password), "ok", `${life}: the right password offline is a yes`);
    assert.equal((await got.pending)?.value, PW, `${life}: the value after the yes`);
    assert.equal(wd.log.length, dialed, `${life}: an answer sent a request`);
  }
});

test("the ask's records are kept in a database of their own: the trusted store holds none of them", async () => {
  const { world: wd, w, bankId } = await world();
  await call(w, show(bankId));
  assert.equal(await answer(w, "not the master password"), "wrong");
  await askState(w);
  await settle();
  const own = [...(wd.idb.get("andvari-ask")?.get("kv")?.keys() ?? [])];
  assert.ok(own.includes("askAgain.version") && own.some((k) => k.startsWith("askAgain.account.")), `the ask's own database: ${own}`);
  assert.deepEqual([...wd.trusted().keys()].filter((k) => k.startsWith("askAgain.")), [], "an ask record in the trusted store");
  await w.popup({ type: "cancelAsk" });
});

test("a lock or a sign-out with no ask on show writes nothing of the ask", async () => {
  const { world: wd, w, acct } = await world();
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  await w.popup({ type: "signOut" });
  await settle();
  assert.deepEqual([...(wd.idb.get("andvari-ask")?.get("kv")?.keys() ?? [])], [], "the ask wrote at a lock, an unlock or a sign-out");
});
