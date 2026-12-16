// node --test. The prompt window's entry (passkeypromptwindow.ts) run as the browser runs it, against a stand-in
// document, window, clock and worker port: what it says on its port while a question stands, what it does when the
// port drops, and that a typed master password is emptied on every way out of a question.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as copy from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { FORGET_SECOND_STEP_AFTER_MS } from "./unsavedarm.ts";
import { call, FakeDocument, FakeElement } from "./testing/pkxpromptkit.ts";
import type { PasskeyPromptCall, PromptAccount } from "./passkeyprompt.ts";

const SITE = "login.example.com";
const ACCOUNT: PromptAccount = { email: "lee@example.com", serverName: null, serverOrigin: "https://vault.example.com" };
const STILL_HERE_MS = 20_000;
const GUARD = FORGET_SECOND_STEP_AFTER_MS;

/** A copy.ts line by name, filled with the site; fails when the line is missing. */
function line(name: string): string {
  const words = (copy as Record<string, unknown>)[name];
  assert.equal(typeof words, "string", `copy.ts has ${name}`);
  return fillApproved(words as string, SITE);
}

class PageDocument extends FakeDocument {
  root: FakeElement;
  constructor() {
    super();
    this.root = this.createElement("div");
  }
  getElementById(id: string): FakeElement | null {
    return id === "pk-root" ? this.root : null;
  }
}

type Window = {
  doc: PageDocument;
  root: FakeElement;
  /** Everything the window posted on its port, in order. */
  posted: unknown[];
  /** How many times the window closed itself. */
  closes: number;
  /** The worker's side: a message on the port, and the port dropping. */
  fromWorker(m: unknown): Promise<void>;
  drop(): Promise<void>;
  callIn(c: PasskeyPromptCall): Promise<void>;
  advance(ms: number): void;
  settle(): Promise<void>;
  each(c: string): FakeElement[];
  one(c: string): FakeElement;
  press(b: FakeElement): Promise<void>;
  /** What the worker answers the window's next `unlock` (default ok). */
  unlockReplies: (unknown | Promise<unknown>)[];
  stillHeres(): number;
  answers(): unknown[];
};

let opened = 0;

/** Opens the window's entry afresh, with its own document, timers, clock and port. */
async function openWindow(): Promise<Window> {
  const doc = new PageDocument();
  const root = doc.root;
  let t = 50_000;
  const timers: { at: number; fn: () => void }[] = [];
  const onMessage: ((m: unknown) => void)[] = [];
  const onDisconnect: (() => void)[] = [];
  let gone = false;
  const w: Window = {
    doc,
    root,
    posted: [],
    closes: 0,
    async fromWorker(m) {
      for (const f of onMessage) f(m);
      await w.settle();
    },
    async drop() {
      gone = true;
      for (const f of onDisconnect) f();
      await w.settle();
    },
    async callIn(c) {
      await w.fromWorker({ type: "passkeyPromptCall", call: c, account: ACCOUNT });
    },
    advance(ms) {
      const until = t + ms;
      for (;;) {
        timers.sort((a, b) => a.at - b.at);
        const next = timers[0];
        if (next === undefined || next.at > until) break;
        timers.shift();
        t = next.at;
        next.fn();
      }
      t = until;
    },
    async settle() {
      for (let i = 0; i < 20; i++) await Promise.resolve();
    },
    each(c) {
      return root.all().filter((e) => e.hasClass(c) && e.shownUnder(root));
    },
    one(c) {
      const found = w.each(c);
      if (found.length === 0) throw new Error(`nothing shown has class ${c}`);
      return found[0]!;
    },
    async press(b) {
      b.fire("pointerdown");
      b.click();
      await w.settle();
    },
    unlockReplies: [],
    stillHeres: () => w.posted.filter((m) => (m as { type?: unknown }).type === "stillHere").length,
    answers: () => w.posted.filter((m) => (m as { type?: unknown }).type === "passkeyPromptAnswer").map((m) => (m as { answer: unknown }).answer),
  };
  const port = {
    name: "andvari-passkey-prompt",
    postMessage(m: unknown) {
      if (gone) throw new Error("the port is closed");
      w.posted.push(m);
    },
    onMessage: { addListener: (f: (m: unknown) => void) => void onMessage.push(f) },
    onDisconnect: { addListener: (f: () => void) => void onDisconnect.push(f) },
  };
  const g = globalThis as Record<string, unknown>;
  g.document = doc;
  g.window = {
    setTimeout: (fn: () => void, ms: number) => void timers.push({ at: t + ms, fn }),
    close: () => void w.closes++,
    addEventListener: () => undefined,
  };
  g.chrome = {
    runtime: {
      connect: () => port,
      sendMessage: async (m: { type: string }) => (m.type === "unlock" ? await (w.unlockReplies.shift() ?? { ok: true }) : { ok: true }),
    },
  };
  Object.defineProperty(globalThis, "performance", { value: { now: () => t }, configurable: true, writable: true });
  await import(`./passkeypromptwindow.ts?window=${++opened}`);
  return w;
}

/** The field a person types into, with what they typed. */
function typeInto(w: Window, c: string, text: string): FakeElement {
  const f = w.one(c);
  f.value = text;
  f.fire("input");
  return f;
}

const disabled = (e: FakeElement): boolean => (e as unknown as { disabled?: boolean }).disabled === true;

/** After a drop: the window stays, the field it had is empty and takes no typing, [words] stand with OK alone, and only
 *  OK closes it. */
async function standsUntilOk(w: Window, fields: FakeElement[], words: string): Promise<void> {
  assert.equal(w.closes, 0, "the window never closes itself on a drop");
  for (const f of fields) {
    assert.equal(f.value, "", "the field is emptied");
    assert.equal(disabled(f), true, "the field takes no more typing");
  }
  assert.equal(w.each("pk-pw").length + w.each("pk-code").length, 0, "no field is on show");
  assert.equal(w.one("pk-q").textContent, words);
  assert.equal(w.doc.activeElement, w.one("pk-q"), "the line takes the focus");
  assert.deepEqual(w.each("primary").map((e) => e.textContent), ["OK"], "OK is the one press");
  assert.equal(w.each("pk-other").length, 0);
  w.advance(STILL_HERE_MS * 10);
  assert.equal(w.closes, 0, "it stays, however long");
  await w.press(w.one("pk-ok"));
  assert.equal(w.closes, 1, "the person's OK closes it");
}

test("a drop mid-typing in the locked state: the window stays, the field is emptied and disabled, the link-lost line stands until OK", async () => {
  const w = await openWindow();
  await w.callIn(call({ locked: true }));
  const pw = typeInto(w, "pk-pw", "hunt");
  await w.drop();
  await standsUntilOk(w, [pw], line("PASSKEY_PROMPT_LINK_LOST"));
});

test("a drop mid-typing in the verify state, at a create and at a sign-in: the same", async () => {
  for (const c of [call({ verify: true }), call({ kind: "signIn", accountName: null, verify: true, candidates: [{ ref: "r", accountName: "sam" }] })]) {
    const w = await openWindow();
    await w.callIn(c);
    const pw = typeInto(w, "pk-pw", "half");
    await w.drop();
    await standsUntilOk(w, [pw], line("PASSKEY_PROMPT_LINK_LOST"));
  }
});

test("a drop in the two-step code step: the code field is emptied and disabled, the link-lost line stands until OK", async () => {
  const w = await openWindow();
  await w.callIn(call({ locked: true }));
  w.unlockReplies.push({ ok: false, code: "totp_required" });
  typeInto(w, "pk-pw", "hunter2");
  await w.press(w.one("pk-unlock"));
  const code = typeInto(w, "pk-code", "123");
  await w.drop();
  await standsUntilOk(w, [code], line("PASSKEY_PROMPT_LINK_LOST"));
});

test("a drop with no field (a question with no master password) and a drop after Other options: the link-lost line", async () => {
  {
    const w = await openWindow();
    await w.callIn(call());
    await w.drop();
    await standsUntilOk(w, [], line("PASSKEY_PROMPT_LINK_LOST"));
  }
  {
    const w = await openWindow();
    await w.callIn(call({ verify: true }));
    const pw = typeInto(w, "pk-pw", "half");
    await w.press(w.one("pk-other"));
    assert.deepEqual(w.answers(), [{ kind: "deny" }]);
    await w.drop();
    await standsUntilOk(w, [pw], line("PASSKEY_PROMPT_LINK_LOST"));
  }
});

test("a drop after a create's allow, before any last state: the cannot-tell line, until OK", async () => {
  for (const c of [call(), call({ verify: true })]) {
    const w = await openWindow();
    await w.callIn(c);
    if (c.verify) typeInto(w, "pk-pw", "hunter2");
    w.advance(GUARD);
    await w.press(w.one("pk-yes"));
    assert.equal((w.answers()[0] as { kind: string }).kind, "allow");
    await w.drop();
    await standsUntilOk(w, [], line("PASSKEY_PROMPT_CANNOT_TELL"));
  }
});

test("a drop after a sign-in's allow: the sign-in's own link-lost line, until OK", async () => {
  const w = await openWindow();
  await w.callIn(call({ kind: "signIn", accountName: null, candidates: [{ ref: "r", accountName: "sam" }] }));
  w.advance(GUARD);
  await w.press(w.one("pk-yes"));
  assert.deepEqual(w.answers(), [{ kind: "allow", choice: "r" }]);
  await w.drop();
  await standsUntilOk(w, [], line("PASSKEY_PROMPT_LINK_LOST_SIGNIN"));
});

test("the EXCLUDED OK starts no save: a drop after it is the link-lost line, not the cannot-tell one", async () => {
  const w = await openWindow();
  await w.callIn(call({ excluded: true }));
  w.advance(GUARD);
  await w.press(w.one("pk-yes"));
  assert.deepEqual(w.answers(), [{ kind: "allow", choice: null }]);
  await w.drop();
  await standsUntilOk(w, [], line("PASSKEY_PROMPT_LINK_LOST"));
});

test("a drop after a wrong master password's re-ask is a drop during a question: the link-lost line", async () => {
  const w = await openWindow();
  const c = call({ verify: true });
  await w.callIn(c);
  typeInto(w, "pk-pw", "wrong");
  w.advance(GUARD);
  await w.press(w.one("pk-yes"));
  await w.callIn({ ...c });
  const pw = typeInto(w, "pk-pw", "rig");
  await w.drop();
  await standsUntilOk(w, [pw], line("PASSKEY_PROMPT_LINK_LOST"));
});

test("a last state the worker posts (the site stopped waiting, or andvari locked) stays through the drop until OK", async () => {
  for (const [end, words] of [
    ["siteGone", line("PASSKEY_PROMPT_SITE_GONE")],
    ["locked", line("PASSKEY_PROMPT_LOCKED_END")],
    ["lockedAfterWrong", copy.PASSKEY_PROMPT_LOCKED_WRONG],
    ["saved", line("PASSKEY_PROMPT_SAVED")],
  ] as const) {
    const w = await openWindow();
    await w.callIn(call({ verify: true }));
    const pw = typeInto(w, "pk-pw", "half");
    await w.fromWorker({ type: "passkeyPromptEnd", end, site: SITE });
    assert.equal(pw.value, "", `${end}: the field is emptied`);
    await w.drop();
    await standsUntilOk(w, [], words);
  }
});

test("andvari locked or signed out while a question stood: the locked line with the site, in red, focused, OK alone, and the window stays", async () => {
  for (const c of [call({ locked: true }), call({ verify: true }), call({ kind: "signIn", accountName: null, candidates: [{ ref: "r", accountName: "sam" }] })]) {
    const w = await openWindow();
    await w.callIn(c);
    const typed = c.locked || c.verify ? [typeInto(w, "pk-pw", "half")] : [];
    await w.fromWorker({ type: "passkeyPromptEnd", end: "locked", site: SITE });
    assert.deepEqual(w.answers(), [{ kind: "timeout" }], "the question is over");
    for (const f of typed) assert.equal(f.value, "", "the field is emptied");
    assert.equal(w.one("pk-q").hasClass("pk-failed"), true, "red words: the site was refused");
    assert.equal(w.one("pk-q").tabIndex, -1);
    w.advance(STILL_HERE_MS * 3);
    assert.equal(w.stillHeres(), 0, "no beat after the last state");
    await standsUntilOk(w, [], line("PASSKEY_PROMPT_LOCKED_END"));
  }
});

test("stillHere: every 20 s on the port while a question stands, and none after the answer", async () => {
  const w = await openWindow();
  await w.callIn(call({ verify: true }));
  w.advance(STILL_HERE_MS - 1);
  assert.equal(w.stillHeres(), 0, "none before 20 s");
  w.advance(1);
  assert.equal(w.stillHeres(), 1, "one at 20 s");
  assert.deepEqual(w.posted.at(-1), { type: "stillHere" }, "exactly that message");
  w.advance(STILL_HERE_MS * 2);
  assert.equal(w.stillHeres(), 3, "one each 20 s");
  typeInto(w, "pk-pw", "pw");
  await w.press(w.one("pk-yes"));
  assert.equal(w.answers().length, 1);
  w.advance(STILL_HERE_MS * 5);
  assert.equal(w.stillHeres(), 3, "none after the answer, the create's wait for its last state included");
});

test("stillHere: none after Other options, Escape or a last state; and in the locked state too", async () => {
  {
    const w = await openWindow();
    await w.callIn(call({ locked: true }));
    w.advance(STILL_HERE_MS);
    assert.equal(w.stillHeres(), 1, "the locked state sends it too");
    await w.press(w.one("pk-other"));
    w.advance(STILL_HERE_MS * 5);
    assert.equal(w.stillHeres(), 1, "none after Other options");
  }
  {
    const w = await openWindow();
    await w.callIn(call());
    w.one("pk-q").fire("keydown", { key: "Escape" });
    await w.settle();
    w.advance(STILL_HERE_MS * 5);
    assert.equal(w.stillHeres(), 0, "none after Escape");
  }
  {
    const w = await openWindow();
    await w.callIn(call());
    w.advance(STILL_HERE_MS);
    await w.fromWorker({ type: "passkeyPromptEnd", end: "siteGone", site: SITE });
    w.advance(STILL_HERE_MS * 5);
    assert.equal(w.stillHeres(), 1, "none after a last state");
  }
});

test("stillHere: a new call restarts the beat with no second one beside it; a drop stops it", async () => {
  const w = await openWindow();
  const c = call();
  await w.callIn(c);
  w.advance(STILL_HERE_MS / 2);
  await w.callIn({ ...c });
  w.advance(STILL_HERE_MS / 2);
  assert.equal(w.stillHeres(), 0, "the first call's beat is over");
  w.advance(STILL_HERE_MS / 2);
  assert.equal(w.stillHeres(), 1, "20 s after the new call");
  w.advance(STILL_HERE_MS * 3);
  assert.equal(w.stillHeres(), 4, "one beat, not two");
  await w.drop();
  const before = w.posted.length;
  w.advance(STILL_HERE_MS * 5);
  assert.equal(w.posted.length, before, "nothing after a drop");
});

test("every leave empties the typed password: Other options, Escape, a new call, a wrong or aborted unlock", async () => {
  {
    const w = await openWindow();
    await w.callIn(call({ verify: true }));
    const pw = typeInto(w, "pk-pw", "secret");
    await w.press(w.one("pk-other"));
    assert.equal(pw.value, "", "Other options at a verify");
  }
  {
    const w = await openWindow();
    await w.callIn(call({ locked: true }));
    const pw = typeInto(w, "pk-pw", "secret");
    await w.press(w.one("pk-other"));
    assert.equal(pw.value, "", "Other options when locked");
  }
  {
    const w = await openWindow();
    await w.callIn(call({ verify: true }));
    const pw = typeInto(w, "pk-pw", "secret");
    pw.fire("keydown", { key: "Escape" });
    await w.settle();
    assert.equal(pw.value, "", "Escape");
  }
  {
    const w = await openWindow();
    await w.callIn(call({ verify: true }));
    const pw = typeInto(w, "pk-pw", "secret");
    await w.callIn(call({ kind: "signIn", accountName: null, candidates: [{ ref: "r", accountName: "sam" }] }));
    assert.equal(pw.value, "", "a new call");
  }
  for (const code of ["bad_credentials", "aborted"]) {
    const w = await openWindow();
    await w.callIn(call({ locked: true }));
    w.unlockReplies.push({ ok: false, code });
    const pw = typeInto(w, "pk-pw", "secret");
    await w.press(w.one("pk-unlock"));
    assert.equal(w.one("pk-pw"), pw, `${code}: the field stays for another try`);
    assert.equal(pw.value, "", `${code}: emptied`);
    assert.equal(w.answers().length, 0);
  }
});

test("a question settled while its unlock was in flight: the typed password is emptied, and the late unlock answers nothing", async () => {
  const w = await openWindow();
  await w.callIn(call({ locked: true }));
  let reply: (r: unknown) => void = () => undefined;
  w.unlockReplies.push(new Promise((r) => (reply = r)));
  const pw = typeInto(w, "pk-pw", "secret");
  await w.press(w.one("pk-unlock"));
  await w.fromWorker({ type: "passkeyPromptEnd", end: "siteGone", site: SITE });
  reply({ ok: true });
  await w.settle();
  assert.equal(pw.value, "", "emptied");
  assert.deepEqual(w.answers(), [{ kind: "timeout" }], "the last state ended the question; the late unlock answers nothing");
});
