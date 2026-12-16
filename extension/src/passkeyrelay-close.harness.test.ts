// node --test. The passkey relay, switched on: the prompt window's port and how the window's life ends.
// - The prompt window says it is still open while a question stands ({ type: "stillHere" } every 20 s), which keeps
//   the worker running. The worker does nothing with it: the request stays open, and the answer after it is served
//   as usual. (The worker acts only on the window's answers; any other message is dropped.)
// - After an answer the person pressed (a sign-in allow, Other options or a deny) has come on the window's port, the
//   worker removes the window it opened for that request, by its id, and never another window.
// - An end the person did not press (the request's own time, a lock, a sign-out) tells the window its last state and
//   never removes it: the window stays until the person's own press.
// The REAL page script, relay and worker through testing/pkxrig.ts, with andvari's REAL prompt window road in the
// worker: the tests' stand-in is taken out, and the tests play the prompt page that connects its port from the window
// the worker opened. The request's own time is at least 30 s, so that end is shown on the worker alone, with stand-ins.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached } from "./testing/bgharness.ts";
import { PkxRig, createOptions, getOptions, gotCredential, quiet, wentToBrowser } from "./testing/pkxrig.ts";
import { PasskeyWorker } from "./passkeyworker.ts";
import { REQUEST_PORT_PREFIX } from "./passkeywire.ts";
import { b64Encode } from "./statement.ts";

const SAM = { rpId: "example.com", userName: "sam@example.com" };
const settled = (c: any, what: string) => reached(() => c.settled, what);

type Listeners = { listeners: ((...a: any[]) => void)[]; addListener(f: (...a: any[]) => void): void };
function slot(): Listeners {
  const listeners: ((...a: any[]) => void)[] = [];
  return { listeners, addListener: (f) => void listeners.push(f) };
}
const copy = (v: unknown) => (v === undefined ? undefined : JSON.parse(JSON.stringify(v)));

/** Every window id the worker removes from now on, in this worker life (the rig's windows.remove does nothing else). */
function windowsRemoved(): number[] {
  const removed: number[] = [];
  const chrome = (globalThis as any).chrome;
  chrome.windows.remove = async (id: number) => void removed.push(id);
  return removed;
}

/**
 * The prompt page of the window the worker opened (the rig's windows.create gives the n-th window the id 700 + n)
 * connects its port, as passkeypromptwindow.ts does, with the sender the browser sets for that page. Messages are copied
 * through JSON both ways, as Chrome's runtime ports copy them.
 */
async function promptPage(rig: PkxRig, n: number) {
  await reached(() => rig.world.windowsOpened.length >= n, `the worker opens prompt window ${n}`);
  await quiet(20);
  const chrome = (globalThis as any).chrome;
  const page = chrome.runtime.getURL("passkey-prompt.html");
  const windowId = 700 + n;
  const sender = { id: chrome.runtime.id, url: page, origin: chrome.runtime.getURL("").slice(0, -1), tab: { id: 800 + n, windowId } };
  // A message posted before a disconnect still reaches the other side (before its onDisconnect), as with Chrome's
  // ports; a side that disconnected itself hears nothing more.
  const mk = (s: unknown) => ({ name: "andvari-passkey-prompt", sender: s, onMessage: slot(), onDisconnect: slot(), gone: false, left: false }) as any;
  const near = mk(undefined);
  const far = mk(sender);
  const wire = (a: any, b: any) => {
    a.postMessage = (m: unknown) => {
      if (a.gone) throw new Error("Attempting to use a disconnected port object");
      const c = copy(m);
      setTimeout(() => {
        if (!b.left) for (const l of b.onMessage.listeners) l(copy(c), b);
      }, 0);
    };
    a.disconnect = () => {
      if (a.gone) return;
      a.left = true;
      a.gone = true;
      b.gone = true;
      setTimeout(() => {
        for (const l of b.onDisconnect.listeners) l(b);
      }, 0);
    };
  };
  wire(near, far);
  wire(far, near);
  const got: any[] = [];
  near.onMessage.addListener((m: unknown) => void got.push(m));
  for (const l of chrome.runtime.onConnect.listeners) l(far);
  await quiet(20);
  assert.equal(near.gone, false, "the worker keeps the prompt page's port");
  return {
    windowId,
    got,
    post: (m: unknown) => near.postMessage(m),
    closed: () => near.gone as boolean,
    close: () => near.disconnect(),
    ends: () => got.filter((m) => m?.type === "passkeyPromptEnd").map((m) => m.end),
    call: async () => {
      await reached(() => got.some((m) => m?.type === "passkeyPromptCall"), "the worker's prompt call");
      return got.find((m) => m?.type === "passkeyPromptCall").call;
    },
  };
}

/** A rig whose worker uses andvari's real prompt window road (no stand-in), with the vault open. */
async function realWindowRig() {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  (await rig.bg()).usePasskeyPrompt(null);
  return rig;
}

/** A sign-in in `f` waiting in the n-th prompt window, its question on show. */
async function signInStanding(rig: PkxRig, f: any, n: number) {
  const c = f.call("get", getOptions({ rpId: "example.com" }));
  const page = await promptPage(rig, n);
  const call = await page.call();
  assert.equal(call.locked, false, "the vault is open");
  assert.deepEqual(call.candidates.map((x: any) => x.accountName), ["sam@example.com"]);
  return { c, page, call };
}

async function standingQuestion() {
  const rig = await realWindowRig();
  const f = await rig.frame({ url: "https://login.example.com/" });
  const { c, page, call } = await signInStanding(rig, f, 1);
  return { rig, f, c, page, call };
}

// ---- still here ----

// PROVES: while a question stands, the prompt's "still here" changes nothing: the request stays open, the port stays,
//   nothing else is sent to the window, and the person's allow after it is served (the site gets its credential).
test("a still-here message while a question stands leaves the request open, and the allow after it is served", async () => {
  const { rig, c, page, call } = await standingQuestion();
  try {
    const before = page.got.length;
    for (let i = 0; i < 3; i++) {
      page.post({ type: "stillHere" });
      await quiet(100);
    }
    assert.equal(c.settled, false, `the request stays open: ${c.how} ${String(c.value ?? c.error?.name)}`);
    assert.equal(page.closed(), false, "the port stays open");
    assert.equal(page.got.length, before, "nothing is sent to the window");
    page.post({ type: "passkeyPromptAnswer", answer: { kind: "allow", choice: call.candidates[0]?.ref } });
    await settled(c, "the request ends");
    assert.ok(gotCredential(c), `the allow is served: ${c.how} ${String(c.value ?? c.error?.name)}`);
  } finally {
    page.close();
    rig.close();
  }
});

// ---- the window's end ----

// PROVES: after the person's sign-in allow has come on the window's port, the worker removes that window by the id
//   its own windows.create returned; nothing is removed before the answer, and no other window ever is.
test("after a sign-in allow the worker removes the window it opened for this request, by its id, and no other", async () => {
  const rig = await realWindowRig();
  const removed = windowsRemoved();
  const f = await rig.frame({ url: "https://login.example.com/" });
  const { c, page, call } = await signInStanding(rig, f, 1);
  try {
    await quiet(100);
    assert.deepEqual(removed, [], "no window is removed while the question stands");
    page.post({ type: "passkeyPromptAnswer", answer: { kind: "allow", choice: call.candidates[0]?.ref } });
    await settled(c, "the request ends");
    assert.ok(gotCredential(c), `the allow is served: ${c.how} ${String(c.value ?? c.error?.name)}`);
    await quiet(100);
    assert.deepEqual(removed, [page.windowId], "the request's own window is removed, by its id, once");
  } finally {
    page.close();
    rig.close();
  }
});

// PROVES: after a deny (the window's Other options answers deny) the worker removes that request's own window and the
//   request goes on to the browser's own function; the next request's window is its own, removed by its own id after
//   its own answer, and the first window is never removed again.
test("after a deny the worker removes the request's own window by its id; the next request's window is removed by its own id", async () => {
  const rig = await realWindowRig();
  const removed = windowsRemoved();
  const f = await rig.frame({ url: "https://login.example.com/" });
  const first = await signInStanding(rig, f, 1);
  let second: any = null;
  try {
    first.page.post({ type: "passkeyPromptAnswer", answer: { kind: "deny" } });
    await settled(first.c, "the first request ends");
    assert.ok(wentToBrowser(first.c), `a deny hands on: ${first.c.how} ${String(first.c.value ?? first.c.error?.name)}`);
    await quiet(100);
    assert.deepEqual(removed, [first.page.windowId], "the first request's window is removed, by its id");
    second = await signInStanding(rig, f, 2);
    assert.notEqual(second.page.windowId, first.page.windowId, "a new window for the next request");
    await quiet(100);
    assert.deepEqual(removed, [first.page.windowId], "nothing more is removed while the next question stands");
    second.page.post({ type: "passkeyPromptAnswer", answer: { kind: "allow", choice: second.call.candidates[0]?.ref } });
    await settled(second.c, "the second request ends");
    await quiet(100);
    assert.deepEqual(removed, [first.page.windowId, second.page.windowId], "each window removed once, by its own id");
  } finally {
    first.page.close();
    second?.page.close();
    rig.close();
  }
});

// PROVES (pin, green before and after the change): a create allow ends on a last state the window shows (saved), and
//   the window is not removed: the person closes it with OK.
test("a create allow shows its last state and the window is not removed", async () => {
  const rig = await realWindowRig();
  const removed = windowsRemoved();
  const f = await rig.frame({ url: "https://login.example.com/join" });
  const c = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
  const page = await promptPage(rig, 1);
  try {
    await page.call();
    page.post({ type: "passkeyPromptAnswer", answer: { kind: "allow", choice: null } });
    await settled(c, "the request ends");
    assert.ok(gotCredential(c), `the create is served: ${c.how} ${String(c.value ?? c.error?.name)}`);
    await reached(() => page.ends().length > 0, "the window's last state");
    await quiet(100);
    assert.deepEqual(page.ends(), ["saved"], "the window shows saved");
    assert.deepEqual(removed, [], "the window is not removed");
  } finally {
    page.close();
    rig.close();
  }
});

// PROVES: a lock or a sign-out while a question stands refuses the site, tells the window its last state (locked), and
//   removes no window.
test("a lock or a sign-out while a question stands tells the window it locked and removes no window", async () => {
  const rig = await realWindowRig();
  const removed = windowsRemoved();
  let n = 0;
  const pages: any[] = [];
  try {
    for (const how of ["lock", "signOut"] as const) {
      const f = await rig.frame({ url: "https://login.example.com/" });
      const { c, page } = await signInStanding(rig, f, ++n);
      pages.push(page);
      const r = await rig.w.popup({ type: how });
      assert.equal(r?.ok, true, `${how}: ${JSON.stringify(r)}`);
      await settled(c, `${how}: the request ends`);
      assert.equal(c.error?.name, "NotAllowedError", `${how}: refused`);
      await quiet(100);
      assert.deepEqual(page.ends(), ["locked"], `${how}: the window is told it locked`);
      assert.deepEqual(removed, [], `${how}: no window is removed`);
      const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
      assert.equal(u?.ok, true, `unlock again: ${JSON.stringify(u)}`);
    }
  } finally {
    for (const p of pages) p.close();
    rig.close();
  }
});

// ---- the request's own time, on the worker with stand-ins ----

type Timer = { fn: () => void; ms: number; stopped: boolean };
const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
const rand = (n: number): Uint8Array => crypto.getRandomValues(new Uint8Array(n));

/**
 * The worker with stand-ins: a fake timer, a window that records its questions, last states and closes, a counted
 * master-password check that answers [verdict], and one create request on its own port, with [uv] as the site's
 * userVerification. Returns the request's own time (its timer) with the records.
 */
async function standInCreate(uv: string, verdict: string) {
  const timers: Timer[] = [];
  const asked: { call: any; answer: (a: unknown) => void }[] = [];
  const checked: string[] = [];
  const win = {
    ends: [] as string[],
    closes: [] as unknown[][],
    ask: (call: unknown) => new Promise((answer) => void asked.push({ call, answer })),
    end(end: string) {
      this.ends.push(end);
    },
    async close(...a: unknown[]) {
      this.closes.push(a);
    },
    unlockedHere: () => false,
  };
  const deps = {
    loaded: async () => {},
    due: async () => {},
    vault: () => ({ account: "account-1", held: () => [], open: () => null, save: async () => "saved" }),
    unlocks: () => ({ seq: 1, byPassword: true, by: null }),
    canUnlock: async () => true,
    check: async (typed: string) => {
      checked.push(typed);
      return verdict;
    },
    window: () => win,
    shown: () => {},
    timer: (fn: () => void, ms: number) => {
      const t = { fn, ms, stopped: false };
      timers.push(t);
      return () => void (t.stopped = true);
    },
    token: () => hex(rand(8)),
  };
  const worker = new PasskeyWorker(deps as any);
  const token = hex(rand(16));
  const sender = { tab: { id: 5, url: "https://login.example.com/", windowId: 1 }, frameId: 0, origin: "https://login.example.com", documentId: "doc-1" };
  const posted: unknown[] = [];
  const port = { name: REQUEST_PORT_PREFIX + token, sender, postMessage: (m: unknown) => void posted.push(m), disconnect: () => {}, onDisconnect: { addListener: () => {} } };
  worker.connected(port as any);
  const options = { rpId: "example.com", rpName: "Example", userId: b64Encode(rand(16)), userName: "sam@example.com", userDisplayName: "Sam", challenge: b64Encode(rand(32)), pubKeyCredParams: [{ type: "public-key", alg: -7 }], excludeCredentials: [], userVerification: uv, timeout: 60000 };
  const before = timers.length;
  assert.deepEqual(worker.take({ kind: "create", options, token }, sender as any), { outcome: "taken" });
  const deadline = timers.slice(before).find((t) => t.ms === 60000);
  assert.ok(deadline, "the request's own time is set");
  return { deadline, win, asked, checked, posted };
}

// PROVES (pin, green before and after the change): the request's own time running out while a question stands refuses
//   the site, tells the window the site stopped waiting, and closes the worker's side without removing the window.
test("the request's own time running out tells the window the site stopped waiting and never removes it", async () => {
  const { deadline, win, asked, posted } = await standInCreate("discouraged", "ok");
  await reached(() => asked.length === 1, "the window's question");
  deadline.fn();
  await reached(() => win.closes.length === 1, "the worker is done with the window");
  assert.deepEqual(posted, [{ outcome: "refused", name: "NotAllowedError" }], "the site is refused");
  assert.deepEqual(win.ends, ["siteGone"], "the window is told the site stopped waiting");
  assert.notEqual(win.closes[0]?.[1], true, `the window is never removed: close(${win.closes[0]?.map(String).join(", ")})`);
});

// PROVES (pin, green on arrival: asking again clears the person's press, and so does the last state the request's own
//   time tells): a wrong master password (not the last one allowed) is asked again in the same window, so its field
//   takes typing again; the request's own time running out then refuses the site, tells the window the site stopped
//   waiting, and never removes the window, although the person's press of the wrong password came before it.
test("the request's own time running out after a wrong master password, while it is asked again, never removes the window", async () => {
  const { deadline, win, asked, checked, posted } = await standInCreate("required", "wrong");
  await reached(() => asked.length === 1, "the window's question");
  assert.equal(asked[0]!.call.verify, true, "the window asks for the master password");
  asked[0]!.answer({ kind: "allow", choice: null, masterPassword: "wrong" });
  await reached(() => asked.length === 2, "the question again, after the wrong master password");
  assert.deepEqual(checked, ["wrong"], "the typed password is checked once");
  assert.equal(asked[1]!.call.verify, true, "the window asks for the master password again");
  await quiet(20);
  assert.deepEqual(win.ends, [], "no last state while the question is on show again");
  assert.deepEqual(win.closes, [], "the worker keeps the window while the question is on show again");
  deadline.fn();
  await reached(() => win.closes.length === 1, "the worker is done with the window");
  assert.deepEqual(posted, [{ outcome: "refused", name: "NotAllowedError" }], "the site is refused");
  assert.deepEqual(win.ends, ["siteGone"], "the window's last state: the site stopped waiting");
  assert.notEqual(win.closes[0]?.[1], true, `the window is never removed: close(${win.closes[0]?.map(String).join(", ")})`);
});
