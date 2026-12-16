// node --test. The worker's ask, around the popup's one-time code chips and its copy presses:
//  - outside the grace the chips' ticker (a `totp` with no forCopy) puts no ask on show and is told "ask_needed";
//  - an ask whose answer is being checked is not taken away by a later request;
//  - an answer told to wait carries the time the next answer is taken (`waitUntil`);
//  - the popup's copy press is asked as a copy, its show as a show; a tab's copy flag changes nothing (a fill).
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { afterEach, test } from "node:test";
import { passTime, settle, signedInWorld } from "./testing/bgharness.ts";

const ORIGIN = "https://vault.ticker.example";
const BANK = "https://bank.example";
const BANK_PW = "pw-tick";
const CODE_URI = "otpauth://totp/andvari?secret=GEZDGNBVGY3TQOJQ";
const CARD_NUMBER = "4000056655665556";

const realPerfNow = performance.now.bind(performance);
let monoSkew = 0;
Object.defineProperty(performance, "now", { configurable: true, writable: true, value: () => realPerfNow() + monoSkew });
const passBoth = (ms: number) => {
  monoSkew += ms;
  passTime(ms);
};
afterEach(() => {
  monoSkew = 0;
});

type Made = Awaited<ReturnType<typeof signedInWorld>>;
type W = Made["w"];

async function world() {
  const made = await signedInWorld({
    origin: ORIGIN,
    setup: ({ acct }) => {
      const v = acct.personalVaultId;
      acct.addItem(v, { type: "login", name: "bank", login: { username: "alice", password: BANK_PW, totp: CODE_URI, uris: [BANK] } });
      acct.addItem(v, { type: "card", name: "everyday", card: { number: CARD_NUMBER, expMonth: "4", expYear: "2031", securityCode: "7319", cardholderName: "A Holder" } }, 2);
    },
  });
  const { world: wd, w } = made;
  wd.tabs.set(7, { id: 7, url: `${BANK}/login`, active: true });
  const bankId = (await w.page({ type: "matches", host: "bank.example" }, 7, BANK)).matches[0].itemId as string;
  const cardId = (await w.popup({ type: "cardItems" })).items[0].itemId as string;
  return { ...made, bankId, cardId };
}

type AskView = { ask: { use: string; itemId: string | null; wrongTries: number; waitUntil: number | null } | null };

async function askState(w: W): Promise<AskView> {
  return (await w.popup({ type: "askState" })) as AskView;
}

/** A popup message, called once: done within a few turns, or still waiting. */
async function call(w: W, msg: unknown): Promise<{ done: true; value: unknown } | { done: false; pending: Promise<unknown> }> {
  let out: { value: unknown } | null = null;
  const p = (w.popup(msg) as Promise<unknown>).then((value) => {
    out = { value };
    return value;
  });
  await settle();
  return out === null ? { done: false, pending: p } : { done: true, value: (out as { value: unknown }).value };
}

/** Hold the master password's check (the key derivation) until the returned release is called. */
function holdTheCheck(wd: Made["world"]): () => void {
  let release: () => void = () => {};
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  wd.kdfHook = () => held;
  return () => {
    wd.kdfHook = null;
    release();
  };
}

test("outside the grace the code chips' ticker puts no ask on show and is told an ask is needed", async () => {
  const { w, bankId } = await world();
  const o = await call(w, { type: "totp", itemId: bankId });
  if (!o.done) {
    await w.popup({ type: "cancelAsk" });
    await o.pending;
  }
  assert.ok(o.done, "the ticker waited on an ask");
  assert.deepEqual(o.value, { ok: false, code: "ask_needed" });
  assert.equal((await askState(w)).ask, null, "the ticker put an ask on show");
});

test("an ask whose answer is being checked is not taken away by a later request", async () => {
  const { world: wd, w, acct, bankId } = await world();
  const first = await call(w, { type: "requestSecret", itemId: bankId, field: "password", use: "show" });
  assert.equal(first.done, false, "the show was handed over with no ask");
  const release = holdTheCheck(wd);
  try {
    const answering = w.popup({ type: "answerAsk", password: acct.password }) as Promise<{ answer?: string }>;
    await settle();
    const later = await call(w, { type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "password" });
    if (!later.done) {
      release();
      await answering;
      await w.popup({ type: "cancelAsk" });
      await later.pending;
    }
    assert.ok(later.done, "the later request took the place of the ask being checked");
    assert.ok(!JSON.stringify(later.value ?? null).includes(BANK_PW), "the later request was handed the password");
    const st = await askState(w);
    assert.equal(st.ask?.use, "show", "the ask being checked is still on show");
    assert.equal(st.ask?.itemId, bankId, "the ask being checked is still on show");
    release();
    assert.equal((await answering).answer, "ok", "the answer being checked was taken");
    assert.equal(((await (first as { pending: Promise<unknown> }).pending) as { value?: string }).value, BANK_PW, "the first show got its value at the yes");
  } finally {
    release();
  }
});

test("an answer told to wait carries the time the next answer is taken, and an answer before it is not taken", async () => {
  const { world: wd, w, bankId } = await world();
  const first = await call(w, { type: "requestSecret", itemId: bankId, field: "password", use: "show" });
  assert.equal(first.done, false, "the show was handed over with no ask");
  const release = holdTheCheck(wd);
  try {
    const answering = w.popup({ type: "answerAsk", password: "not the master password" }) as Promise<{ answer?: string }>;
    await settle();
    const before = Date.now();
    assert.equal(((await w.popup({ type: "answerAsk", password: "not the master password" })) as { answer?: string }).answer, "wait");
    const waitUntil = (await askState(w)).ask?.waitUntil;
    assert.equal(typeof waitUntil, "number", "an answer told to wait left no time for the next one");
    assert.ok((waitUntil as number) >= before, "the time for the next answer is already past");
    release();
    assert.equal((await answering).answer, "wrong", "the answer being checked was taken");
    assert.equal(((await w.popup({ type: "answerAsk", password: "not the master password" })) as { answer?: string }).answer, "wait", "an answer before the time was taken");
    passBoth((waitUntil as number) - Date.now() + 1);
    assert.equal(((await w.popup({ type: "answerAsk", password: "not the master password" })) as { answer?: string }).answer, "wrong", "an answer after the time was not taken");
    assert.equal((await askState(w)).ask?.wrongTries, 2, "two answers were counted");
  } finally {
    release();
    await w.popup({ type: "cancelAsk" });
    await (first as { pending: Promise<unknown> }).pending;
  }
});

test("the popup's copy press is asked as a copy and its show as a show; a tab's copy flag changes nothing", async () => {
  const { w, bankId, cardId } = await world();
  const presses: [string, object, string][] = [
    ["a copy of the password", { type: "reveal", itemId: bankId, host: BANK, explicit: true, forCopy: true, field: "password" }, "copy"],
    ["a show of the password", { type: "reveal", itemId: bankId, host: BANK, explicit: true, field: "password" }, "show"],
    ["a copy of the card number", { type: "revealCardField", itemId: cardId, field: "number", forCopy: true }, "copy"],
    ["a show of the card number", { type: "revealCardField", itemId: cardId, field: "number" }, "show"],
  ];
  const seen: string[] = [];
  for (const [name, msg] of presses) {
    const o = await call(w, msg);
    assert.equal(o.done, false, `${name}: handed over with no ask`);
    seen.push(`${name}: ${(await askState(w)).ask?.use}`);
    await w.popup({ type: "cancelAsk" });
    await (o as { pending: Promise<unknown> }).pending;
  }
  assert.deepEqual(seen, presses.map(([name, , use]) => `${name}: ${use}`));
  const fill = await w.page({ type: "reveal", itemId: bankId, host: "bank.example", forCopy: true }, 7, BANK);
  assert.equal(fill?.ok, true, `a tab's fill of its own site's login works: ${JSON.stringify(fill)}`);
  assert.equal((await askState(w)).ask, null, "a tab's fill put an ask on show");
});
