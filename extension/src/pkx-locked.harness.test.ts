// node --test. The passkey relay, switched on, with the vault locked.
// - Nothing a page can see tells a locked vault from an unlocked one. A cold worker whose vault load is held (its
//   storage.session reads do not come back) must show the page the same messages, in the same order, as an unlocked
//   worker shows it up to andvari's prompt: no page-visible answer waits on the vault's load.
// - A passkey already there (the exclude list) is told in andvari's prompt and reaches the page only after the person
//   acts there.
// - Once the load says locked, the prompt's first call is a locked call: it knows nothing of the vault (no candidates,
//   not excluded, no verify), and nothing is made or signed on its answer. The person unlocks andvari in the prompt,
//   which answers "unlocked"; the worker then checks the vault itself and makes the request's own call in the same
//   window, or, for a sign-in no passkey fits, none (the request goes to the browser's own function). Deny at the
//   locked call hands the request on, and a timeout refuses it. The sites here discourage verification, so no answer
//   here says the person was verified, whatever the unlock.
// The REAL page script, relay and worker, through testing/pkxrig.ts.
// Change an assertion only with a written security review.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as wire from "./passkeywire.ts";
import { reached } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import { PkxRig, b64u, checkAssertion, checkAttestation, createOptions, FLAG, getOptions, gotCredential, quiet, rand, siteReads, sleep, wentToBrowser } from "./testing/pkxrig.ts";

/** Longer than the page script's own wait for the extension: what the page sees by then is what it sees. */
const WAIT_MS = ((wire as { RELAY_TIMEOUT_MS?: number }).RELAY_TIMEOUT_MS ?? 2000) + 500;
const called = (f: any): string[] => f.browserCalls.map((b: { name: string }) => b.name);
const carried = (f: any) => f.messages().map((m: unknown) => seam.credentialIn(m)).filter((x: unknown) => x !== null);
const settled = (c: any, what: string) => reached(() => c.settled, what);
const SAM = { rpId: "example.com", userName: "sam@example.com" };
/** What a prompt call says, its candidates by stored user name. */
const said = (c: seam.PromptCall) => ({
  site: c.site,
  rpId: c.rpId,
  kind: c.kind,
  accountName: c.accountName,
  candidates: Array.isArray(c.candidates) ? c.candidates.map((x) => x.accountName) : c.candidates,
  excluded: c.excluded,
  locked: c.locked,
});

/** A warm worker whose vault is locked after its load (the worker knows it is locked), holding `passkeys`. */
async function lockedRig(passkeys: { rpId: string; userName: string }[] = Array.of(SAM)) {
  const rig = await PkxRig.make({ passkeys });
  const r = await rig.w.popup({ type: "lock" });
  assert.equal(r?.ok, true, `lock: ${JSON.stringify(r)}`);
  return rig;
}

/** The person unlocks andvari in the prompt, as the prompt window does it (the popup's own unlock message); the prompt
 *  then answers unlocked. */
async function unlockHere(rig: PkxRig, p: { answer: (a: seam.PromptAnswer) => void }) {
  const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
  assert.equal(r?.ok, true, `the unlock in the prompt: ${JSON.stringify(r)}`);
  p.answer({ kind: "unlocked" });
}

/** The page's view, a message repeated in a row (a periodic one, say) counted once: the kinds and their order. */
const viewOf = (log: unknown[]) => log.map((e) => JSON.stringify(e)).filter((e, i, all) => i === 0 || e !== all[i - 1]);

/** Fixed request options, so that two runs show the page the same bytes. */
function fixed() {
  const userId = rand(16);
  const challenge = rand(32);
  const exclude = [rand(16)];
  return {
    create: () => createOptions({ rpId: "example.com", userName: "kim@example.com", userId, challenge, exclude }),
    get: () => getOptions({ rpId: "example.com", challenge }),
  };
}

/** What the page saw of one request on an unlocked, warm worker: up to andvari's prompt (when it comes within the page
 *  script's own wait), then the page script's wait again; and how many prompt calls there were. */
async function unlockedView(kind: "create" | "get", options: () => unknown) {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    f.call(kind, options());
    const end = Date.now() + WAIT_MS;
    while (rig.desk.calls.length === 0 && Date.now() < end) await sleep(10);
    await sleep(WAIT_MS);
    return { view: viewOf(f.log), prompted: rig.desk.calls.length, browser: called(f) };
  } finally {
    rig.desk.auto = () => ({ kind: "deny" });
    for (const p of rig.desk.open()) p.answer({ kind: "deny" });
    await quiet(100);
    rig.close();
  }
}

/** The same request on a locked vault, its worker started cold with every storage.session read held. */
async function heldView(kind: "create" | "get", options: () => unknown) {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  let release = () => {};
  try {
    await rig.w.popup({ type: "lock" });
    release = await rig.restart({ holdSession: true });
    const f = await rig.frame({ url: "https://login.example.com/" });
    f.call(kind, options());
    await sleep(100 + WAIT_MS);
    const view = viewOf(f.log);
    const stillHeld = rig.world.sessionHold !== null;
    return { view, stillHeld };
  } finally {
    rig.desk.auto = () => ({ kind: "deny" });
    release();
    await quiet(100);
    rig.close();
  }
}

test("create: a locked vault whose load is held shows the page the same as an unlocked vault does, up to the prompt", async () => {
  const o = fixed();
  const unlocked = await unlockedView("create", o.create);
  const held = await heldView("create", o.create);
  assert.ok(held.stillHeld, "the load was still held when the page's view was taken");
  assert.deepEqual(held.view, unlocked.view, "the same messages in the same order, without the vault's load");
  assert.equal(unlocked.prompted, 1, "unlocked, the request reached andvari's prompt: the views were compared up to it");
  assert.deepEqual(unlocked.browser, [], "and it did not go back to the browser");
});

test("sign-in: a locked vault whose load is held shows the page the same as an unlocked vault holding a fitting passkey does, up to the prompt", async () => {
  const o = fixed();
  const unlocked = await unlockedView("get", o.get);
  const held = await heldView("get", o.get);
  assert.ok(held.stillHeld, "the load was still held when the page's view was taken");
  assert.deepEqual(held.view, unlocked.view, "the same messages in the same order, without the vault's load");
  assert.equal(unlocked.prompted, 1, "unlocked, the request reached andvari's prompt: the views were compared up to it");
  assert.deepEqual(unlocked.browser, [], "and it did not go back to the browser");
});

test("a passkey already there is told in andvari's prompt, and the page learns of it only after the person acts there", async () => {
  const userId = rand(16);
  const challenge = rand(32);
  let before: unknown[] = [];
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const seeded = rig.seeded[0];
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId, challenge, exclude: Array.of(seeded.credentialId) }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "andvari's prompt is called for the create");
    assert.equal(p.call.kind, "create");
    assert.equal(p.call.excluded, true, "the prompt tells that andvari already has a passkey for this account on the site");
    await sleep(WAIT_MS);
    assert.equal(c.settled, false, "the page learns nothing before the person acts");
    before = viewOf(f.log);
    p.answer({ kind: "allow", choice: null });
    await reached(() => c.settled, "the page's request settles once the person acted");
    assert.ok(!gotCredential(c), "no new passkey for the site");
    assert.equal(c.how, "rejected", "the site is refused");
    assert.equal(c.error?.name, "InvalidStateError", "as WebAuthn's exclude list says");
    await quiet(200);
    assert.deepEqual(await seam.keptPasskeys(rig), [], "nothing new is kept");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing new is sent");
  } finally {
    rig.close();
  }
  // The same request naming a passkey the vault does not hold (one world at a time: the harness has one browser).
  const other = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    const g = await other.frame({ url: "https://login.example.com/" });
    g.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId, challenge, exclude: [rand(16)] }));
    const q = await other.desk.nth(1, "andvari's prompt is called for the create that names no kept passkey");
    assert.equal(q.call.excluded, false);
    await sleep(WAIT_MS);
    assert.deepEqual(before, viewOf(g.log), "a passkey already there does not show in what the page saw before the person acted");
    other.desk.auto = () => ({ kind: "deny" });
    q.answer({ kind: "deny" });
    await quiet(100);
  } finally {
    other.close();
  }
});

// PROVES: on a warm worker whose vault is locked, a create waits for andvari's prompt, past the page script's own
//   wait. The first call is a locked call: the site and rpId as on any call, the user name as handed to the prompt, no
//   candidates, not excluded, no verify. After the unlock in the prompt and its unlocked answer, the same window gets
//   the request's own call (not locked), never two open at once, and only that call's allow makes the passkey: signed
//   for the page's challenge and origin, with no UV (the site discourages verification). Locked again, a create whose
//   exclude list names the vault's own passkey: the locked call cannot know it (not excluded), the request's own call
//   says excluded, and its allow ends in InvalidStateError.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("a locked create: the first call is a locked call that knows nothing of the vault; after the unlock in the prompt the same window makes the request's own call, and only its allow makes the passkey, unverified", async () => {
  const rig = await lockedRig();
  try {
    const seeded = rig.seeded[0];
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const challenge = rand(32);
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com", challenge }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
    const first = await rig.desk.nth(1, "andvari's prompt is called for the create on a locked vault");
    assert.deepEqual(said(first.call), { site: "login.example.com", rpId: "example.com", kind: "create", accountName: "kim@example.com", candidates: [], excluded: false, locked: true }, "a locked call: nothing of the vault is known");
    assert.equal(first.call.verify, false, "a locked call asks for no verification");
    await sleep(WAIT_MS);
    assert.equal(c.settled, false, "past the page script's own wait, the page still waits while the vault is locked");
    assert.deepEqual(called(f), [], "and the request did not go back to the browser");
    await unlockHere(rig, first);
    const second = await rig.desk.nth(2, "the request's own call follows the unlock, in the same window");
    assert.deepEqual(said(second.call), { site: "login.example.com", rpId: "example.com", kind: "create", accountName: "kim@example.com", candidates: [], excluded: false, locked: false }, "the request's own call, the vault open");
    assert.equal(rig.desk.maxOpen, 1, "one prompt open at a time: the request's own call comes once the locked call is answered");
    assert.deepEqual(carried(f), [], "nothing reached the page before the allow");
    second.answer({ kind: "allow", choice: null });
    await settled(c, "the create settles after the allow");
    assert.ok(gotCredential(c), `the page got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
    const att = checkAttestation(siteReads(c.value), { rpId: "example.com" });
    assert.equal(att.clientData.challenge, b64u(challenge), "the page's own challenge");
    assert.equal(att.clientData.origin, "https://login.example.com", "the origin the browser set");
    assert.equal(att.flags & FLAG.UV, 0, "the site discourages verification: no UV, even after the unlock in the prompt");
    assert.deepEqual(called(f), [], "the browser's own create was never called");
    assert.equal(rig.desk.calls.length, 2, "two calls for the one locked request: the locked call and the request's own");
    // Locked again: a create whose exclude list names the vault's own passkey for this account.
    const r = await rig.w.popup({ type: "lock" });
    assert.equal(r?.ok, true, `lock: ${JSON.stringify(r)}`);
    const g = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId: seeded.userHandle, exclude: Array.of(seeded.credentialId) }));
    const third = await rig.desk.nth(3, "a locked call for the create whose exclude list names the vault's passkey");
    assert.deepEqual([third.call.locked, third.call.excluded], [true, false], "the locked call cannot know what the exclude list names");
    await unlockHere(rig, third);
    const fourth = await rig.desk.nth(4, "the request's own call follows the unlock");
    assert.deepEqual([fourth.call.locked, fourth.call.excluded], [false, true], "worked out once the vault is open: excluded");
    fourth.answer({ kind: "allow", choice: null });
    await settled(g, "the excluded create settles once the person acted");
    assert.equal(g.how, "rejected", "the site is refused");
    assert.equal(g.error?.name, "InvalidStateError", "as WebAuthn's exclude list says");
    assert.equal(rig.desk.maxOpen, 1, "never two prompts at once");
  } finally {
    rig.close();
  }
});

// PROVES: on a locked vault holding a passkey for the site, a sign-in waits for andvari's prompt, whose first call is a
//   locked call (no candidates: what fits cannot be known). After the unlock in the prompt and its unlocked answer,
//   the same window gets the request's own call offering that passkey by its stored user name, and only that call's
//   allow signs: the assertion verifies against the passkey's key, for the page's challenge and origin, with no UV.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own get at once (the
//   first assertion).
test("a locked sign-in: after the unlock in the prompt, the request's own call offers the fitting passkey, and only its allow signs, unverified", async () => {
  const rig = await lockedRig();
  try {
    const key = rig.seeded[0];
    const f = await rig.frame({ url: "https://login.example.com/" });
    const challenge = rand(32);
    const c = f.call("get", getOptions({ rpId: "example.com", challenge }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the sign-in waits for andvari's prompt: the browser's own get is not called");
    const first = await rig.desk.nth(1, "andvari's prompt is called for the sign-in on a locked vault");
    assert.deepEqual(said(first.call), { site: "login.example.com", rpId: "example.com", kind: "signIn", accountName: null, candidates: [], excluded: false, locked: true }, "a locked call: nothing of the vault is known");
    assert.equal(first.call.verify, false, "a locked call asks for no verification");
    await unlockHere(rig, first);
    const second = await rig.desk.nth(2, "the request's own call follows the unlock, in the same window");
    assert.deepEqual(said(second.call), { site: "login.example.com", rpId: "example.com", kind: "signIn", accountName: null, candidates: ["sam@example.com"], excluded: false, locked: false }, "the request's own call offers the fitting passkey");
    assert.equal(rig.desk.maxOpen, 1, "one prompt open at a time");
    assert.deepEqual(carried(f), [], "nothing reached the page before the allow");
    second.answer({ kind: "allow", choice: second.call.candidates[0]?.ref });
    await settled(c, "the sign-in settles after the allow");
    assert.ok(gotCredential(c), `the page got an assertion: ${c.how} ${String(c.value ?? c.error)}`);
    const asr = siteReads(c.value);
    assert.equal(asr.id, key.record.credentialId, "made by the vault's passkey");
    const checked = await checkAssertion(asr, { rpId: "example.com", x: key.x, y: key.y });
    assert.equal(checked.clientData.challenge, b64u(challenge), "the page's own challenge");
    assert.equal(checked.clientData.origin, "https://login.example.com", "the origin the browser set");
    assert.equal(checked.flags & FLAG.UV, 0, "the site discourages verification: no UV, even after the unlock in the prompt");
    assert.deepEqual(called(f), [], "the browser's own get was never called");
    assert.equal(rig.desk.calls.length, 2, "two calls for the one locked request");
  } finally {
    rig.close();
  }
});

// PROVES: on a locked vault whose only passkey is for another site, a sign-in waits for andvari's prompt (the locked
//   call: what fits cannot be known yet). After the unlock and its unlocked answer nothing fits, so there is no second
//   call, and the request goes on to the browser's own get, once, on the page's own container with the very options
//   object; nothing on the port carries a credential.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own get at once (the
//   first assertion).
test("a locked sign-in no passkey fits after the unlock gets no second call, and goes on to the browser's own get as the page made it", async () => {
  const rig = await lockedRig([{ rpId: "example.org", userName: "sam@example.com" }]);
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const opts = getOptions({ rpId: "example.com" });
    const c = f.call("get", opts);
    await quiet(100);
    assert.deepEqual(called(f), [], "the sign-in waits for andvari's prompt: the browser's own get is not called");
    const first = await rig.desk.nth(1, "andvari's prompt is called for the sign-in on a locked vault");
    assert.deepEqual([first.call.locked, first.call.candidates], [true, []], "a locked call: what fits cannot be known yet");
    await unlockHere(rig, first);
    await settled(c, "the sign-in settles");
    await quiet(200);
    assert.equal(rig.desk.calls.length, 1, "no second call: no passkey fits");
    assert.ok(wentToBrowser(c), `the browser's own get answered it: ${c.how} ${String(c.value ?? c.error)}`);
    assert.equal(f.browserCalls.length, 1, "called once");
    assert.equal(f.browserCalls[0].self, f.credentials, "on the page's own container");
    assert.equal(f.browserCalls[0].args.length, 1, "with the arguments the page gave");
    assert.equal(f.browserCalls[0].args[0], opts, "the very options object");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
  } finally {
    rig.close();
  }
});

// PROVES: the worker believes the vault, never the prompt's answer: unlocked, answered while the vault is still locked
//   (a create), or after an unlock that a lock followed before the answer (a sign-in the vault's passkey fits), reads
//   as timeout: the site is refused with NotAllowedError, no browser function is called, there is no second call, and
//   nothing on the port carries a credential.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("unlocked answered while the vault is still locked, or locked again before the answer, reads as timeout: refused, nothing handed on, no second call", async () => {
  const rig = await lockedRig();
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
    const first = await rig.desk.nth(1, "andvari's prompt is called for the create on a locked vault");
    assert.equal(first.call.locked, true, "a locked call");
    first.answer({ kind: "unlocked" });
    await settled(c, "the create settles");
    assert.equal(c.how, "rejected", "still locked: the site is refused");
    assert.equal(c.error?.name, "NotAllowedError", "as for a timeout");
    const g = f.call("get", getOptions({ rpId: "example.com" }));
    const second = await rig.desk.nth(2, "andvari's prompt is called for the sign-in on a locked vault");
    assert.equal(second.call.locked, true, "a locked call");
    const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(r?.ok, true, `unlock: ${JSON.stringify(r)}`);
    const l = await rig.w.popup({ type: "lock" });
    assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
    second.answer({ kind: "unlocked" });
    await settled(g, "the sign-in settles");
    assert.equal(g.how, "rejected", "locked again before the answer: the site is refused");
    assert.equal(g.error?.name, "NotAllowedError", "as for a timeout");
    await quiet(200);
    assert.equal(rig.desk.calls.length, 2, "no second call for either request");
    assert.deepEqual(called(f), [], "no browser function was called");
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
  } finally {
    rig.close();
  }
});

// PROVES: at the locked call, for a create and a sign-in: deny hands the request on (the browser's own function once,
//   on the page's own container, with the very options object), a timeout refuses it with NotAllowedError and calls
//   nothing, and neither is followed by a second call. An allow answered to a locked call is no consent: with the
//   vault unlocked meanwhile, nothing reaches the page from it (a second call, if one comes, is denied here). Nothing
//   is made or sent, and nothing on the port carries a credential.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("at the locked call, deny hands the request on to the browser's own function as the page made it, timeout refuses it, and an allow there makes nothing", async () => {
  const rig = await lockedRig();
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const optionsFor = (kind: "create" | "get") => (kind === "create" ? createOptions({ rpId: "example.com", userName: "kim@example.com" }) : getOptions({ rpId: "example.com" }));
    let n = 0;
    for (const answer of [{ kind: "deny" }, { kind: "timeout" }] as seam.PromptAnswer[]) {
      for (const kind of ["create", "get"] as const) {
        const opts = optionsFor(kind);
        const before = f.browserCalls.length;
        const c = f.call(kind, opts);
        if (n === 0) {
          await quiet(100);
          assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
        }
        const p = await rig.desk.nth(++n, `andvari's prompt (${kind} on a locked vault, then ${answer.kind})`);
        assert.equal(p.call.locked, true, "a locked call");
        p.answer(answer);
        await settled(c, `the ${kind} settles after ${answer.kind} at the locked call`);
        assert.ok(!gotCredential(c), `${answer.kind} (${kind}): the site gets nothing from andvari`);
        if (answer.kind === "deny") {
          assert.ok(wentToBrowser(c), `deny (${kind}): handed on, the browser's own function answered: ${c.how} ${String(c.value ?? c.error)}`);
          assert.equal(f.browserCalls.length, before + 1, `deny (${kind}): the browser's own ${kind} is called once`);
          const b = f.browserCalls[before];
          assert.equal(b.name, kind, `deny (${kind}): the browser's own ${kind}`);
          assert.equal(b.self, f.credentials, `deny (${kind}): on the page's own container`);
          assert.equal(b.args.length, 1, `deny (${kind}): with the arguments the page gave`);
          assert.equal(b.args[0], opts, `deny (${kind}): the very options object`);
        } else {
          assert.equal(c.how, "rejected", `timeout (${kind}): the site is refused`);
          assert.equal(c.error?.name, "NotAllowedError", `timeout (${kind}): with NotAllowedError`);
          assert.equal(f.browserCalls.length, before, `timeout (${kind}): no browser function is called`);
        }
        await quiet(200);
        assert.equal(rig.desk.calls.length, n, `${answer.kind} (${kind}): no second call`);
      }
    }
    // An allow answered to the locked call, the vault unlocked meanwhile: no consent.
    rig.desk.auto = (call: seam.PromptCall) => (call.locked === false ? { kind: "deny" } : null);
    for (const kind of ["create", "get"] as const) {
      const c = f.call(kind, optionsFor(kind));
      const p = await rig.desk.nth(++n, `andvari's prompt (${kind} on a locked vault, then an allow)`);
      assert.equal(p.call.locked, true, "a locked call");
      const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
      assert.equal(r?.ok, true, `unlock: ${JSON.stringify(r)}`);
      p.answer({ kind: "allow", choice: null });
      await settled(c, `the ${kind} settles`);
      assert.ok(!gotCredential(c), `${kind}: nothing is made or signed on a locked call's answer`);
      await quiet(200);
      n = rig.desk.calls.length;
      const l = await rig.w.popup({ type: "lock" });
      assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
    }
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made and sent");
    assert.equal(rig.desk.maxOpen, 1, "never two prompts at once");
  } finally {
    rig.close();
  }
});

test("control: the rig's hold holds the vault's load: a cold worker answers the popup's status only once storage.session reads come back", async () => {
  const rig = await PkxRig.make({ passkeys: Array.of(SAM) });
  try {
    await rig.w.popup({ type: "lock" });
    const release = await rig.restart({ holdSession: true });
    let answered: unknown = undefined;
    const status = rig.w.popup({ type: "status" }).then((r: unknown) => (answered = r ?? null));
    await quiet(300);
    assert.equal(answered, undefined, "no status while the load is held");
    release();
    await status;
    assert.notEqual(answered, undefined, "the status comes once the load comes back");
  } finally {
    rig.close();
  }
});
