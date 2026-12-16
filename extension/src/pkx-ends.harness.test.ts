// node --test. The passkey relay, switched on: how a request ends when the page, the lock or the clock ends it.
// - A page script whose own wait for the extension runs out hands the request on to the browser's own function and
//   tells the relay; andvari then opens no prompt for it, even when the worker's first word comes late.
// - A lock or a sign-out ends every waiting request with NotAllowedError, and the next request is served.
// - A session past its lock deadline is locked before an allow is served: nothing is signed under it.
// - A lock and a quick unlock while a request's own call is open never leave its allow standing.
// The REAL page script, relay and worker, through testing/pkxrig.ts.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as wire from "./passkeywire.ts";
import { passTime, reached } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import { PkxRig, checkAssertion, createOptions, FLAG, getOptions, gotCredential, quiet, siteReads, sleep, wentToBrowser } from "./testing/pkxrig.ts";

const WAIT_MS = wire.RELAY_TIMEOUT_MS + 500;
const carried = (f: any) => f.messages().map((m: unknown) => seam.credentialIn(m)).filter((x: unknown) => x !== null);
const settled = (c: any, what: string) => reached(() => c.settled, what);
const SAM = { rpId: "example.com", userName: "sam@example.com" };
const PIN = "Tq7#kw2pZ";
/** The fake server answers a quick unlock's token refresh with the account's usual pair. */
function answerRefresh(rig: PkxRig) {
  const before = rig.server.override;
  rig.server.override = (method: string, path: string, body: { refreshToken?: string } | undefined, ...rest: unknown[]) =>
    method === "POST" && path === "/api/v1/auth/refresh"
      ? new Response(JSON.stringify({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }), { status: 200, headers: { "content-type": "application/json" } })
      : (before?.(method, path, body, ...rest) ?? null);
}

// PROVES: when the worker's first word comes later than the page script's own wait (a worker slow to start), the page
//   script hands the request on to the browser's own function, and andvari opens no prompt for it once the word
//   comes: nothing is made or sent. A request after it is served as usual.
// RED TODAY: the page script hands on without telling the relay, so the late request is taken and its prompt opens
//   (the first assertion after the hand-on).
test("a request the page script handed on after its own wait gets no prompt when the worker's first word comes late", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const send = f.chrome.runtime.sendMessage;
    f.chrome.runtime.sendMessage = (...a: unknown[]) => new Promise((resolve) => setTimeout(() => resolve(send(...a)), WAIT_MS));
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    await settled(c, "the page script hands on after its own wait");
    assert.ok(wentToBrowser(c), `handed on to the browser's own create: ${c.how} ${String(c.value ?? c.error)}`);
    await sleep(WAIT_MS);
    await quiet(300);
    assert.equal(rig.desk.calls.length, 0, "andvari opens no prompt for a request the page handed on");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made or sent");
    f.chrome.runtime.sendMessage = send;
    const d = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    const p = await rig.desk.nth(1, "a request after it meets the prompt");
    p.answer({ kind: "deny" });
    await settled(d, "and is answered");
  } finally {
    rig.close();
  }
});

// PROVES: a lock while a request's prompt is open refuses it with NotAllowedError, and refuses a request queued
//   behind it; neither gets a credential, and nothing is handed on. A sign-out does the same. After each, a new
//   request is served at once (a locked call, denied here, or handed on when signed out).
// RED TODAY: nothing ends a waiting request at a lock; the page keeps waiting (the first settle).
test("a lock or a sign-out ends every waiting request with NotAllowedError, and the next request is served", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    let n = 0;
    for (const how of ["lock", "signOut"] as const) {
      const f = await rig.frame({ url: "https://login.example.com/" });
      const g = await rig.frame({ url: "https://shop.example.com/" });
      const c = f.call("get", getOptions({ rpId: "example.com" }));
      const p = await rig.desk.nth(++n, `the prompt (${how})`);
      assert.equal(p.call.locked, false, "the vault is open");
      const q = g.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
      await quiet(100);
      const r = await rig.w.popup({ type: how });
      assert.equal(r?.ok, true, `${how}: ${JSON.stringify(r)}`);
      await settled(c, `${how}: the request in the prompt ends`);
      assert.equal(c.how, "rejected", `${how}: refused`);
      assert.equal(c.error?.name, "NotAllowedError", `${how}: with NotAllowedError`);
      await settled(q, `${how}: the queued request ends`);
      assert.equal(q.error?.name, "NotAllowedError", `${how}: the queued request is refused too`);
      assert.deepEqual([...f.browserCalls, ...g.browserCalls], [], `${how}: nothing handed on`);
      assert.deepEqual([...carried(f), ...carried(g)], [], `${how}: no credential`);
      assert.equal(rig.desk.calls.length, n, `${how}: no prompt for the queued request`);
      // The next request is served at once: a locked call denied here, or (signed out) handed on with no prompt.
      rig.desk.auto = (call: seam.PromptCall) => (call.locked ? { kind: "deny" } : null);
      const h = f.call("get", getOptions({ rpId: "example.com" }));
      await settled(h, `${how}: the next request is served`);
      assert.ok(wentToBrowser(h), `${how}: the next request goes on to the browser's own get: ${h.how} ${String(h.value ?? h.error)}`);
      rig.desk.auto = null;
      n = rig.desk.calls.length;
      const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
      assert.equal(u?.ok, true, `unlock again: ${JSON.stringify(u)}`);
    }
  } finally {
    rig.close();
  }
});

// PROVES: a session that passes its lock deadline while a request's prompt is open (no auto-lock alarm has fired) is
//   locked before the allow is served: the site is refused with NotAllowedError, nothing is signed, and andvari is
//   locked.
// RED TODAY: the allow reads the session as open and signs (the first assertion after the settle).
test("a session past its lock deadline is locked before an allow is served: nothing is signed", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("get", getOptions({ rpId: "example.com" }));
    const p = await rig.desk.nth(1, "the prompt");
    assert.deepEqual(p.call.candidates.map((x) => x.accountName), ["sam@example.com"]);
    passTime(48 * 3600 * 1000);
    p.answer({ kind: "allow", choice: p.call.candidates[0]?.ref });
    await settled(c, "the request ends");
    assert.ok(!gotCredential(c), `nothing signed past the deadline: ${c.how} ${String(c.value ?? c.error)}`);
    assert.equal(c.error?.name, "NotAllowedError", "refused");
    const st = await rig.w.popup({ type: "status" });
    assert.equal(st?.unlocked, false, "andvari is locked");
  } finally {
    rig.close();
  }
});

// PROVES: after the master password typed in a request's prompt (the own call asks no more), a lock and a quick unlock
//   by the PIN while that call is open: the request is refused with NotAllowedError and no credential, verified or
//   not, reaches the site, whatever is answered in the old call.
// RED TODAY: the allow in the still-open call signs, and its credential says the person was verified (the first
//   assertion after the settle).
test("a lock and a quick unlock while a request's own call is open: refused, no credential", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const key = rig.seeded[0];
    answerRefresh(rig);
    const en = await rig.w.popup({ type: "enrollQuickUnlock", pin: PIN });
    assert.equal(en?.ok, true, `the PIN is set: ${JSON.stringify(en)}`);
    const l = await rig.w.popup({ type: "lock" });
    assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("get", getOptions({ rpId: "example.com", uv: "preferred", allow: Array.of(key.credentialId) }));
    const first = await rig.desk.nth(1, "the locked call");
    assert.equal(first.call.locked, true);
    const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(u?.ok, true, `the unlock in the prompt: ${JSON.stringify(u)}`);
    first.answer({ kind: "unlocked" });
    const own = await rig.desk.nth(2, "the request's own call");
    assert.deepEqual([own.call.locked, own.call.verify], [false, false], "verified by the unlock in the prompt");
    const l2 = await rig.w.popup({ type: "lock" });
    assert.equal(l2?.ok, true, `lock: ${JSON.stringify(l2)}`);
    const q = await rig.w.popup({ type: "unlockWithPin", pin: PIN });
    assert.equal(q?.ok, true, `the quick unlock: ${JSON.stringify(q)}`);
    own.answer({ kind: "allow", choice: own.call.candidates[0]?.ref });
    await settled(c, "the request ends");
    let uv = false;
    if (gotCredential(c)) uv = ((await checkAssertion(siteReads(c.value), { rpId: "example.com", x: key.x, y: key.y })).flags & FLAG.UV) !== 0;
    assert.ok(!gotCredential(c), `no credential after a lock and a quick unlock (it said verified: ${uv})`);
    assert.equal(c.error?.name, "NotAllowedError", "refused");
    assert.deepEqual(f.browserCalls, [], "nothing handed on");
  } finally {
    rig.close();
  }
});
