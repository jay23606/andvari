// node --test. The passkey relay, switched on: what andvari keeps and says about a passkey it makes. The server first:
// - The site gets its create answer only once the server holds the new passkey. A put the server refuses, or does not
//   answer, refuses the site with NotAllowedError and keeps nothing.
// - No passkey is kept at rest on this device and none waits to be sent: the sign-out warning counts none, and nothing
//   is sent later by itself, after a sign-out or a browser restart.
// - "Saved" is said only once the server holds it; the not-yet-sent and could-not-save states are never shown.
// - A site that stops waiting before the passkey is sent gets nothing and nothing is made; once the server took the
//   passkey it is kept, and a later create for the same account replaces it.
// - A site that requires or prefers verification, or names no preference (WebAuthn's default is "preferred"), meets
//   andvari's prompt asking for the master password, checked through the counted check of the ask before showing
//   (askagain.ts): a wrong one gives the site nothing, is counted with that ask's wrong answers, and the fifth locks
//   andvari as that ask does. The answer says the person was verified only after the right one, typed in that
//   request's own ask, or after the master password typed in the prompt's unlock for that request, which then asks
//   no more. A quick unlock, the grace or the setting of the ask before showing, and anything before the request
//   never stand for it. A site that discourages verification is not asked, and its answer does not say the person
//   was verified.
// - A sign-in no passkey fits goes back to the browser, answered exactly as with the switch off, and tells the page
//   nothing about andvari's passkeys.
// The REAL page script, relay and worker, through testing/pkxrig.ts.
// Change an assertion only with a written security review.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import { PkxRig, b64u, checkAssertion, checkAttestation, createOptions, FLAG, getOptions, gotCredential, quiet, rand, siteReads, wentToBrowser } from "./testing/pkxrig.ts";

const called = (f: any): string[] => f.browserCalls.map((b: { name: string }) => b.name);
const carried = (f: any) => f.messages().map((m: unknown) => seam.credentialIn(m)).filter((x: unknown) => x !== null);
const settled = (c: any, what: string) => reached(() => c.settled, what);
const keptIds = async (rig: PkxRig) => (await seam.keptPasskeys(rig)).map((k) => k.credentialId);
const WRONG = "not the master password";
/** What a prompt call says, its candidates by stored user name. */
const said = (c: seam.PromptCall) => ({
  site: c.site,
  rpId: c.rpId,
  kind: c.kind,
  accountName: c.accountName,
  candidates: Array.isArray(c.candidates) ? c.candidates.map((x) => x.accountName) : c.candidates,
  excluded: c.excluded,
  verify: c.verify,
  locked: c.locked,
});
/** Whether the credential a request on example.com settled with says the person was verified (the UV flag), read as
 *  a relying party reads it; a sign-in's assertion is checked against `key`, the passkey's point. */
async function verified(c: any, key: { x: Uint8Array; y: Uint8Array }): Promise<boolean> {
  const cred = siteReads(c.value);
  const flags = c.kind === "create" ? checkAttestation(cred, { rpId: "example.com" }).flags : (await checkAssertion(cred, { rpId: "example.com", x: key.x, y: key.y })).flags;
  return (flags & FLAG.UV) !== 0;
}
/** The popup's view of the ask before showing (askagain.ts), read as the popup reads it. */
const askState = (rig: PkxRig): Promise<any> => rig.w.popup({ type: "askState" });
/** The same page options with no userVerification member at all: the site names no preference. */
function noPreference(o: any) {
  if (o.publicKey.authenticatorSelection) delete o.publicKey.authenticatorSelection.userVerification;
  delete o.publicKey.userVerification;
  return o;
}
const PIN = "Tq7#kw2pZ";
/** The fake server answers a quick unlock's token refresh with the account's usual pair (it has no refresh route of its
 *  own), and every other request as before. */
function answerRefresh(rig: PkxRig) {
  const before = rig.server.override;
  rig.server.override = (method: string, path: string, body: { refreshToken?: string } | undefined, ...rest: unknown[]) =>
    method === "POST" && path === "/api/v1/auth/refresh"
      ? new Response(JSON.stringify({ accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }), { status: 200, headers: { "content-type": "application/json" } })
      : (before?.(method, path, body, ...rest) ?? null);
}

/** A create on login.example.com, allowed in the prompt; the call and the prompt. */
async function allowedCreate(rig: PkxRig, n: number, opts = {}) {
  const f = await rig.frame({ url: "https://login.example.com/join" });
  const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", ...opts }));
  if (n === 1) {
    await quiet(100);
    assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
  }
  const p = await rig.desk.nth(n, "andvari's prompt for the create");
  return { f, c, p };
}

// PROVES: with the server out of reach, an allowed create is refused: the site gets NotAllowedError from andvari (the
//   browser's own create is not called) and no credential on the port; no passkey is kept at rest, the server holds
//   none, and a passkey the worker tried to send is told as none of saved, replaced, not sent or could not save.
//   Nothing is sent by itself once the server answers again, nor after a browser restart and a new unlock, and the
//   vault holds what it held.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion, in allowedCreate).
test("with the server out of reach, the site is refused with NotAllowedError, nothing is kept at rest or reaches the server, and nothing is sent later, even after a browser restart", async () => {
  const rig = await PkxRig.make();
  try {
    const items = await rig.itemCount();
    rig.pushMode = "down";
    const { f, c, p } = await allowedCreate(rig, 1);
    p.answer({ kind: "allow", choice: null });
    await settled(c, "the site is answered");
    assert.ok(!gotCredential(c), "the site gets no passkey");
    assert.equal(c.how, "rejected", "the site is refused");
    assert.equal(c.error?.name, "NotAllowedError", "with NotAllowedError");
    assert.deepEqual(called(f), [], "not handed on: the browser's own create is not called");
    assert.deepEqual(carried(f), [], "no answer on the port carried a credential");
    assert.deepEqual(await keptIds(rig), [], "no passkey is kept at rest");
    assert.deepEqual(rig.newPasskeysHeld(), [], "the server holds no new passkey");
    const tried = rig.newPasskeysSent().length;
    for (const t of rig.newPasskeysSent()) assert.equal(await seam.shownFor(rig, t.credentialId), null, "a passkey the site never got is told as none of saved, replaced, not sent or could not save");
    rig.pushMode = "normal";
    await rig.w.alarm("resync");
    await quiet(300);
    assert.equal(rig.newPasskeysSent().length, tried, "nothing is sent by itself once the server answers again");
    await rig.restart({ browserRestart: true });
    const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(r?.ok, true, `unlock after the restart: ${JSON.stringify(r)}`);
    await rig.w.alarm("resync");
    await quiet(300);
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest after the browser restart");
    assert.equal(rig.newPasskeysSent().length, tried, "nothing is sent after the browser restart");
    assert.deepEqual(rig.newPasskeysHeld(), [], "the server holds no new passkey");
    assert.equal(await rig.itemCount(), items, "the vault holds what it held");
  } finally {
    rig.close();
  }
});

// PROVES: while the server has not answered the new passkey's put, the site has no answer and the passkey is not said
//   to be saved; once the server holds it, it is said to be saved and the site gets exactly that passkey.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion, in allowedCreate).
test("saved is said, and the site is answered, only once the server holds the passkey", async () => {
  const rig = await PkxRig.make();
  try {
    rig.pushMode = "hold";
    const { c, p } = await allowedCreate(rig, 1);
    p.answer({ kind: "allow", choice: null });
    await reached(() => rig.newPasskeysSent().length === 1, "the new passkey's put is sent");
    const id = rig.newPasskeysSent()[0].credentialId;
    for (let i = 0; i < 5; i++) {
      await quiet(60);
      const shown = await seam.shownFor(rig, id);
      assert.ok(shown !== "saved" && shown !== "replaced", `not said to be saved while the server has not answered (${shown})`);
      assert.equal(c.settled, false, "the site has no answer while the server has not answered");
    }
    rig.pushMode = "normal";
    rig.releasePushes();
    await reached(() => rig.serverHolds(id), "the server holds it");
    await reached(async () => (await seam.shownFor(rig, id)) === "saved", "saved, once the server holds it");
    await settled(c, "the site was answered");
    assert.ok(gotCredential(c));
    assert.equal(siteReads(c.value).id, id, "the passkey the site has is the one the server holds");
  } finally {
    rig.close();
  }
});

// PROVES: no passkey ever waits to be sent. While the server has not answered a new passkey's put, nothing is kept at
//   rest and the sign-out warning counts no passkey; once the server holds it, the site gets it. With the server out
//   of reach, an allowed create is refused (NotAllowedError) and nothing waits or is counted. After a sign-out and a
//   new sign-in with the server back, nothing is kept or counted, nothing more is sent, and the server holds only the
//   passkey the site got.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion, in allowedCreate).
test("no passkey waits to be sent: the sign-out warning counts none, and nothing is sent after a sign-out", async () => {
  const rig = await PkxRig.make();
  try {
    rig.pushMode = "hold";
    const one = await allowedCreate(rig, 1);
    one.p.answer({ kind: "allow", choice: null });
    await reached(() => rig.newPasskeysSent().length === 1, "the new passkey's put is sent");
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest while the server has not answered");
    assert.equal(await seam.unsentAtSignOut(rig), 0, "the sign-out warning counts no passkey while the server has not answered");
    rig.pushMode = "normal";
    rig.releasePushes();
    await settled(one.c, "the first site is answered once the server holds its passkey");
    assert.ok(gotCredential(one.c), "the first site got its passkey");
    const held = siteReads(one.c.value).id;
    rig.pushMode = "down";
    const two = await allowedCreate(rig, 2, { userName: "kim@example.com" });
    two.p.answer({ kind: "allow", choice: null });
    await settled(two.c, "the second site is answered");
    assert.equal(two.c.error?.name, "NotAllowedError", "out of reach: the second site is refused");
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest");
    assert.equal(await seam.unsentAtSignOut(rig), 0, "the sign-out warning counts no passkey");
    const sent = rig.newPasskeysSent().length;
    await rig.w.popup({ type: "signOut" });
    rig.pushMode = "normal";
    const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(r?.ok, true, `sign in again: ${JSON.stringify(r)}`);
    await rig.w.alarm("resync");
    await quiet(300);
    assert.deepEqual(await keptIds(rig), [], "nothing is kept after the sign-out");
    assert.equal(await seam.unsentAtSignOut(rig), 0, "nothing is counted after the sign-out");
    assert.equal(rig.newPasskeysSent().length, sent, "nothing more is sent after the sign-out");
    assert.deepEqual(rig.newPasskeysHeld().map((x: any) => x.credentialId), [held], "the server holds only the passkey the site got");
  } finally {
    rig.close();
  }
});

// PROVES: a site that stops waiting before the person allows gets nothing, and nothing is made or sent. A site that
//   stops waiting while its passkey's put is with the server (the answer not back yet) gets nothing either; once the
//   server takes the put, the passkey is kept: the server holds it for the account and the vault shows it, and
//   nothing is kept at rest. A later create for the same account on the same site (its exclude list naming none of
//   andvari's passkeys, so not excluded) gives the site its passkey and replaces the kept one in the same login: the
//   server then holds one passkey for the account, the new one, and the vault holds no more logins than before.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("a site that stops waiting gets nothing; once the server took its passkey it is kept, and a later create for the same account replaces it", async () => {
  const rig = await PkxRig.make();
  try {
    const items = await rig.itemCount();
    const userId = rand(16);
    // The page goes before the person allows.
    const ctl = new AbortController();
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId, signal: ctl.signal }), ctl);
    await quiet(100);
    assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "andvari's prompt for the create");
    await seam.leftBy(rig, f);
    p.answer({ kind: "allow", choice: null });
    await quiet(300);
    assert.deepEqual(carried(f), [], "the site that went got nothing");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is made and sent for it");
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest");
    assert.equal(await rig.itemCount(), items, "the vault holds what it held");
    // The page goes while its passkey's put is with the server; the server then takes it.
    rig.pushMode = "hold";
    const ctl2 = new AbortController();
    const leftFrame = await rig.frame({ url: "https://login.example.com/join" });
    leftFrame.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId, signal: ctl2.signal }), ctl2);
    const leftAsk = await rig.desk.nth(2, "andvari's prompt for the second create");
    leftAsk.answer({ kind: "allow", choice: null });
    await reached(() => rig.newPasskeysSent().length === 1, "the second passkey's put is sent");
    await seam.leftBy(rig, leftFrame);
    rig.pushMode = "normal";
    rig.releasePushes();
    await quiet(500);
    assert.deepEqual(carried(leftFrame), [], "the second site that went got nothing");
    const kept = rig.newPasskeysHeld();
    assert.equal(kept.length, 1, "the server took the passkey, and it is kept");
    assert.deepEqual([kept[0].rpId, kept[0].userHandle], ["example.com", b64u(userId)], "for this account on this site");
    await rig.w.alarm("resync");
    await quiet(200);
    assert.equal(await rig.itemCount(), items + 1, "the vault shows it");
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest");
    // The same account on the same site, again: the later create replaces the kept passkey.
    const laterFrame = await rig.frame({ url: "https://login.example.com/join" });
    const laterCall = laterFrame.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId }));
    const laterAsk = await rig.desk.nth(3, "andvari's prompt for the later create");
    assert.equal(laterAsk.call.excluded, false, "the later site's exclude list names none of andvari's passkeys");
    laterAsk.answer({ kind: "allow", choice: null });
    await settled(laterCall, "the later create settles");
    assert.ok(gotCredential(laterCall), "and the site gets its passkey");
    const laterId = siteReads(laterCall.value).id;
    const now = rig.newPasskeysHeld();
    assert.deepEqual(now.map((x: any) => x.credentialId), [laterId], "replaced: the server holds one passkey for the account, the one the site has");
    assert.equal(now[0].itemId, kept[0].itemId, "in the same login");
    assert.equal(await rig.itemCount(), items + 1, "no second login for the account");
    assert.ok(!c.settled || !gotCredential(c), "the first site never got one");
  } finally {
    rig.close();
  }
});

// PROVES: any refusal of a new passkey's put by the server refuses the site: for a rejected row (too large, over the
//   quota) and a denied row, the site gets NotAllowedError from andvari (the browser's own create is not called) and
//   no credential on the port; the put did reach the server and was refused; the passkey is told as none of saved,
//   replaced, not sent or could not save. Nothing is kept at rest, the server holds none, a refused passkey is never
//   sent again, and the vault holds what it held.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion, in allowedCreate).
test("any refusal of the passkey's put refuses the site with NotAllowedError, and the could-not-save state is never shown", async () => {
  const rig = await PkxRig.make();
  try {
    const items = await rig.itemCount();
    rig.pushMode = "refuse";
    let n = 0;
    for (const row of [
      { status: "rejected", reason: "item_too_large" },
      { status: "rejected", reason: "quota_exceeded" },
      { status: "denied" },
    ]) {
      const what = `${row.status}${row.reason ? ` ${row.reason}` : ""}`;
      rig.refuseRow = row;
      const before = rig.newPasskeysSent().length;
      const { f, c, p } = await allowedCreate(rig, ++n, { userName: `kim${n}@example.com` });
      p.answer({ kind: "allow", choice: null });
      await settled(c, `${what}: the site is answered`);
      assert.ok(!gotCredential(c), `${what}: the site gets no passkey`);
      assert.equal(c.how, "rejected", `${what}: the site is refused`);
      assert.equal(c.error?.name, "NotAllowedError", `${what}: with NotAllowedError`);
      assert.deepEqual(called(f), [], `${what}: not handed on: the browser's own create is not called`);
      assert.deepEqual(carried(f), [], `${what}: no answer on the port carried a credential`);
      const tried = rig.newPasskeysSent().slice(before);
      assert.ok(tried.length > 0 && tried.every((x: any) => x.status === row.status), `${what}: the put reached the server and was refused: ${JSON.stringify(tried.map((x: any) => x.status))}`);
      for (const t of tried) assert.equal(await seam.shownFor(rig, t.credentialId), null, `${what}: told as none of saved, replaced, not sent or could not save`);
    }
    const sent = rig.newPasskeysSent().length;
    rig.pushMode = "normal";
    await rig.w.alarm("resync");
    await quiet(300);
    assert.equal(rig.newPasskeysSent().length, sent, "a refused passkey is never sent again");
    assert.deepEqual(rig.newPasskeysHeld(), [], "the server holds no new passkey");
    assert.deepEqual(await keptIds(rig), [], "nothing is kept at rest");
    assert.equal(await rig.itemCount(), items, "the vault holds what it held");
  } finally {
    rig.close();
  }
});

// PROVES: a create and a sign-in whose site prefers verification, one whose site requires it, and one whose site
//   names no preference (WebAuthn's default is "preferred") each wait for andvari's prompt, which asks for the master
//   password. A wrong one gives the site nothing (no answer, no credential on the port) and the prompt asks again for
//   the same request; the right one gives the site its credential, which says the person was verified (UV). Every
//   such request after the first comes within seconds of a yes before it, inside any grace that yes could open in the
//   ask before showing: a grace never stands for the master password. A create and a sign-in whose site discourages
//   verification are not asked, and carry no UV. With the vault locked: after a quick unlock in the prompt, the
//   request's own call still asks for the master password; after the master password typed in the prompt's unlock,
//   the request's own call (a create, then a sign-in) asks no more, and its credential carries UV. That unlock counts
//   for its own request only: the requests right after it ask again. Nothing is handed to the browser's own function.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion, once the PIN is set).
test("a site that requires or prefers verification, or names no preference, meets andvari's prompt asking for the master password: a wrong one gives the site nothing and is asked again, and UV comes only with the right one or with the master password typed in the prompt's unlock for that request; a site that discourages it is not asked and gets no UV", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const key = rig.seeded[0];
    answerRefresh(rig);
    const en = await rig.w.popup({ type: "enrollQuickUnlock", pin: PIN });
    assert.equal(en?.ok, true, `the PIN is set: ${JSON.stringify(en)}`);
    const f = await rig.frame({ url: "https://login.example.com/" });
    // uv null: the site names no preference (the page passes no userVerification member).
    const optionsFor = (kind: "create" | "get", uv: string | null, userName: string) => {
      const o = kind === "create" ? createOptions({ rpId: "example.com", userName, uv: uv ?? "preferred" }) : getOptions({ rpId: "example.com", uv: uv ?? "preferred", allow: Array.of(key.credentialId) });
      return uv === null ? noPreference(o) : o;
    };
    const choiceOf = (p: { call: seam.PromptCall }) => p.call.candidates[0]?.ref ?? null;
    let n = 0;
    /** One request the prompt asks for the master password: a wrong one first, then the right one. */
    const wrongThenRight = async (kind: "create" | "get", uv: string | null, userName: string) => {
      const what = `${kind}, verification ${uv ?? "not named"}`;
      const c = f.call(kind, optionsFor(kind, uv, userName));
      if (n === 0) {
        await quiet(100);
        assert.deepEqual(called(f), [], "the create waits for andvari's prompt: the browser's own create is not called");
      }
      const p = await rig.desk.nth(++n, `andvari's prompt (${what})`);
      assert.equal(p.call.verify, true, `${what}: the prompt asks for the master password`);
      const before = carried(f).length;
      p.answer({ kind: "allow", choice: choiceOf(p), masterPassword: WRONG });
      const again = await rig.desk.nth(++n, `${what}: the prompt asks again after a wrong master password`);
      assert.equal(c.settled, false, `${what}: a wrong master password gives the site no answer`);
      assert.equal(carried(f).length, before, `${what}: and no credential on the port`);
      assert.deepEqual(said(again.call), said(p.call), `${what}: asked again for the same request, for the master password`);
      again.answer({ kind: "allow", choice: choiceOf(again), masterPassword: rig.acct.password });
      await settled(c, `${what}: the request settles after the right master password`);
      assert.ok(gotCredential(c), `${what}: the site got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
      assert.equal(await verified(c, key), true, `${what}: UV, after the right master password typed in this request's ask`);
    };
    // The vault open: a wrong master password first, then the right one.
    for (const [uv, userName] of [["preferred", "kim@example.com"], ["required", "lee@example.com"]]) {
      for (const kind of ["create", "get"] as const) await wrongThenRight(kind, uv, userName);
    }
    // The site discourages verification: no master password is asked, and no UV.
    for (const kind of ["create", "get"] as const) {
      const what = `${kind}, verification discouraged`;
      const c = f.call(kind, optionsFor(kind, "discouraged", "ann@example.com"));
      const p = await rig.desk.nth(++n, `andvari's prompt (${what})`);
      assert.equal(p.call.verify, false, `${what}: the prompt asks for no master password`);
      p.answer({ kind: "allow", choice: choiceOf(p) });
      await settled(c, `${what}: the request settles`);
      assert.ok(gotCredential(c), `${what}: the site got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
      assert.equal(await verified(c, key), false, `${what}: no UV`);
    }
    // The vault locked, unlocked in the prompt by the PIN: a quick unlock is not the verification, so the request's own
    // call asks for the master password.
    {
      const what = "get, verification preferred, the vault locked, a quick unlock in the prompt";
      const l = await rig.w.popup({ type: "lock" });
      assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
      const c = f.call("get", optionsFor("get", "preferred", "sam@example.com"));
      const first = await rig.desk.nth(++n, `the locked call (${what})`);
      assert.deepEqual([first.call.locked, first.call.verify], [true, false], `${what}: a locked call, which asks for no master password`);
      const q = await rig.w.popup({ type: "unlockWithPin", pin: PIN });
      assert.equal(q?.ok, true, `the quick unlock in the prompt: ${JSON.stringify(q)}`);
      first.answer({ kind: "unlocked" });
      const own = await rig.desk.nth(++n, `the request's own call after the unlock (${what})`);
      assert.deepEqual([own.call.locked, own.call.verify], [false, true], `${what}: the request's own call asks for the master password: a quick unlock is not the verification`);
      own.answer({ kind: "allow", choice: choiceOf(own), masterPassword: rig.acct.password });
      await settled(c, `${what}: the request settles`);
      assert.ok(gotCredential(c), `${what}: the site got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
      assert.equal(await verified(c, key), true, `${what}: UV, after the master password typed in the request's own call`);
    }
    // The vault locked, unlocked in the prompt with the master password: that unlock is this request's verification.
    for (const [uv, kind] of [["preferred", "create"], ["required", "get"]] as const) {
      const what = `${kind}, verification ${uv}, the vault locked, the master password typed in the prompt's unlock`;
      const l = await rig.w.popup({ type: "lock" });
      assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
      const c = f.call(kind, optionsFor(kind, uv, "joe@example.com"));
      const first = await rig.desk.nth(++n, `the locked call (${what})`);
      assert.deepEqual([first.call.locked, first.call.verify], [true, false], `${what}: a locked call, which asks for no master password`);
      const r = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
      assert.equal(r?.ok, true, `the unlock in the prompt, with the master password: ${JSON.stringify(r)}`);
      first.answer({ kind: "unlocked" });
      const own = await rig.desk.nth(++n, `the request's own call after the unlock (${what})`);
      assert.deepEqual([own.call.locked, own.call.verify], [false, false], `${what}: the request's own call asks no more: the master password typed in the prompt's unlock is this request's verification`);
      own.answer({ kind: "allow", choice: choiceOf(own) });
      await settled(c, `${what}: the request settles`);
      assert.ok(gotCredential(c), `${what}: the site got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
      assert.equal(await verified(c, key), true, `${what}: UV, after the master password typed in the prompt's unlock for this request`);
    }
    // No preference named, right after: asked as for "preferred"; the unlock that verified the request before carries
    // nothing to these.
    for (const kind of ["create", "get"] as const) await wrongThenRight(kind, null, "max@example.com");
    assert.deepEqual(called(f), [], "nothing was handed to the browser's own function");
    assert.equal(rig.desk.maxOpen, 1, "never two prompts at once");
  } finally {
    rig.close();
  }
});

test("a sign-in no passkey fits goes back to the browser exactly as with the switch off, and tells the page nothing about andvari's passkeys", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.org", userName: "sam@example.com" }] });
  let view: unknown[] = [];
  try {
    const other = rig.seeded[0];
    // A sign-in a passkey of the vault fits reaches the prompt.
    const fits = await rig.frame({ url: "https://www.example.org/" });
    const fitsCall = fits.call("get", getOptions({ rpId: "example.org" }));
    await quiet(100);
    assert.deepEqual(called(fits), [], "a sign-in a passkey fits waits for andvari's prompt: the browser's own get is not called");
    (await rig.desk.nth(1, "andvari's prompt for the sign-in that fits")).answer({ kind: "deny" });
    await settled(fitsCall, "the denied sign-in settles");
    // One that no passkey fits, naming the id of the vault's passkey for another site.
    const f = await rig.frame({ url: "https://login.example.com/" });
    const opts = getOptions({ rpId: "example.com", allow: Array.of(other.credentialId) });
    const s = f.call("get", opts);
    await settled(s, "the sign-in settles");
    assert.equal(rig.desk.calls.length, 1, "no prompt for it");
    assert.ok(wentToBrowser(s), "the browser's own get answered it");
    assert.equal(f.browserCalls.length, 1, "called once");
    assert.equal(f.browserCalls[0].self, f.credentials, "on the page's own container");
    assert.equal(f.browserCalls[0].args.length, 1, "with the arguments the page gave");
    assert.equal(f.browserCalls[0].args[0], opts, "the very options object");
    view = f.log.slice();
  } finally {
    rig.close();
  }
  // The same sign-in on a vault that holds no passkey at all, naming a random id: the page sees the same.
  const bare = await PkxRig.make();
  try {
    const f = await bare.frame({ url: "https://login.example.com/" });
    const s = f.call("get", getOptions({ rpId: "example.com", allow: [rand(16)] }));
    await settled(s, "the sign-in settles");
    assert.deepEqual(f.log.slice(), view, "what the page sees does not depend on the passkeys andvari holds");
  } finally {
    bare.close();
  }
});

// PROVES: wrong master passwords typed in andvari's passkey prompt are counted in one count with the wrong answers of
//   the ask before showing: the wrong one of a sign-in whose site prefers verification shows in the count of the
//   popup's ask, and the popup's own wrong answer counts toward a create whose site requires verification. Each wrong
//   answer gives the site nothing (no answer, no credential on the port), and the prompt asks again for the same
//   request; a timeout refuses it. The fifth wrong answer in all locks andvari as the fifth wrong answer of the ask
//   before showing does (its lock notice, master password only): the waiting create is refused with NotAllowedError,
//   no call follows, nothing is handed to the browser's own function, and nothing is made or sent.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own get at once (the
//   first assertion).
test("wrong master passwords in andvari's passkey prompt are counted with those of the ask before showing, and the fifth in all locks andvari as that ask does: the site gets nothing", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const key = rig.seeded[0];
    const f = await rig.frame({ url: "https://login.example.com/" });
    // A sign-in whose site prefers verification: wrong answer 1, then the prompt times out.
    const s = f.call("get", getOptions({ rpId: "example.com", uv: "preferred", allow: Array.of(key.credentialId) }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the sign-in waits for andvari's prompt: the browser's own get is not called");
    const p = await rig.desk.nth(1, "andvari's prompt for the sign-in");
    assert.equal(p.call.verify, true, "the prompt asks for the master password");
    p.answer({ kind: "allow", choice: p.call.candidates[0]?.ref, masterPassword: WRONG });
    const again = await rig.desk.nth(2, "the prompt asks again after a wrong master password");
    assert.equal(s.settled, false, "a wrong master password gives the site no answer");
    assert.deepEqual(said(again.call), said(p.call), "asked again for the same request");
    again.answer({ kind: "timeout" });
    await settled(s, "the sign-in settles");
    assert.equal(s.error?.name, "NotAllowedError", "refused at the timeout");
    // The popup's ask before showing counts it; a wrong answer there is wrong answer 2.
    const shown = rig.w.popup({ type: "requestSecret", itemId: key.itemId, field: "password", use: "show" });
    await reached(async () => (await askState(rig))?.ask?.use === "show", "the popup's ask is on show");
    assert.equal((await askState(rig))?.ask?.wrongTries, 1, "the wrong master password in the passkey prompt is counted with the ask's wrong answers");
    assert.equal((await rig.w.popup({ type: "answerAsk", password: WRONG }))?.answer, "wrong", "a wrong answer in the popup's ask");
    assert.equal((await askState(rig))?.ask?.wrongTries, 2, "in the same count");
    await rig.w.popup({ type: "cancelAsk" });
    await shown;
    // A create whose site requires verification: wrong answers 3, 4 and 5.
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com", uv: "required" }));
    let ask = await rig.desk.nth(3, "andvari's prompt for the create");
    assert.equal(ask.call.verify, true, "the prompt asks for the master password");
    const asked = said(ask.call);
    for (let k = 3; k <= 5; k++) {
      if (k > 3) {
        ask = await rig.desk.nth(k, `the prompt asks again after wrong answer ${k - 1}`);
        assert.deepEqual(said(ask.call), asked, `asked again for the same request, before wrong answer ${k}`);
      }
      assert.equal(c.settled, false, `before wrong answer ${k}: the site has no answer`);
      ask.answer({ kind: "allow", choice: null, masterPassword: WRONG });
    }
    await settled(c, "the create settles once the fifth wrong answer locks andvari");
    assert.equal(c.how, "rejected", "the site is refused");
    assert.equal(c.error?.name, "NotAllowedError", "with NotAllowedError");
    await quiet(200);
    assert.equal(rig.desk.calls.length, 5, "no call follows the fifth wrong answer");
    assert.deepEqual(called(f), [], "nothing was handed to the browser's own function");
    assert.deepEqual(carried(f), [], "no answer on the port carried a credential");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing was made and sent");
    const st = await rig.w.popup({ type: "status" });
    assert.equal(st?.unlocked, false, "the fifth wrong answer locks andvari");
    const after = await askState(rig);
    assert.equal(after?.notice, "ask-locked-after-wrong-answers", "with the lock notice of the ask before showing");
    assert.equal(after?.masterPasswordOnly, true, "and master password only: no quick unlock until the master password");
  } finally {
    rig.close();
  }
});

// PROVES: a quick unlock never stands for the master password. With andvari opened by its PIN, a sign-in whose site
//   prefers verification is still asked for the master password; the PIN typed there is a wrong answer (the site gets
//   nothing, and the prompt asks again); only the master password signs it, with UV. The ask before showing turned
//   off in the popup (asked first there, so a yes there opened its grace too) does not stand for it either: the next
//   such sign-in is still asked, a wrong master password gives the site nothing, and a timeout refuses it. Nothing is
//   handed to the browser's own function.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own get at once (the
//   first assertion, once the PIN is set and has opened andvari).
test("a quick unlock never stands for the master password, nor do the grace or the setting of the ask before showing: a sign-in whose site prefers verification is still asked, and only the master password sets UV", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const key = rig.seeded[0];
    answerRefresh(rig);
    const en = await rig.w.popup({ type: "enrollQuickUnlock", pin: PIN });
    assert.equal(en?.ok, true, `the PIN is set: ${JSON.stringify(en)}`);
    const l = await rig.w.popup({ type: "lock" });
    assert.equal(l?.ok, true, `lock: ${JSON.stringify(l)}`);
    const q = await rig.w.popup({ type: "unlockWithPin", pin: PIN });
    assert.equal(q?.ok, true, `andvari opened by its PIN: ${JSON.stringify(q)}`);
    const f = await rig.frame({ url: "https://login.example.com/" });
    const prefers = () => getOptions({ rpId: "example.com", uv: "preferred", allow: Array.of(key.credentialId) });
    const s = f.call("get", prefers());
    await quiet(100);
    assert.deepEqual(called(f), [], "the sign-in waits for andvari's prompt: the browser's own get is not called");
    const p = await rig.desk.nth(1, "andvari's prompt for the sign-in");
    assert.equal(p.call.verify, true, "opened by a quick unlock, the prompt still asks for the master password");
    p.answer({ kind: "allow", choice: p.call.candidates[0]?.ref, masterPassword: PIN });
    const again = await rig.desk.nth(2, "the prompt asks again: the PIN is not the master password");
    assert.equal(s.settled, false, "the PIN gives the site no answer");
    assert.deepEqual(carried(f), [], "and no credential on the port");
    assert.deepEqual(said(again.call), said(p.call), "asked again for the same request");
    again.answer({ kind: "allow", choice: again.call.candidates[0]?.ref, masterPassword: rig.acct.password });
    await settled(s, "the sign-in settles after the master password");
    assert.ok(gotCredential(s), `the site got an assertion: ${s.how} ${String(s.value ?? s.error)}`);
    assert.equal(await verified(s, key), true, "UV, after the master password typed in this request's ask");
    // The ask before showing turned off in the popup: asked first there, so its grace is open too.
    const off = rig.w.popup({ type: "setAskAgain", on: false });
    await reached(async () => (await askState(rig))?.ask?.use === "setting-off", "the popup asks before the setting goes off");
    assert.equal((await rig.w.popup({ type: "answerAsk", password: rig.acct.password }))?.answer, "ok", "the yes in the popup");
    assert.equal((await off)?.ok, true, "the ask before showing is turned off");
    assert.equal((await askState(rig))?.askAgainOn, false, "and reads off");
    const t = f.call("get", prefers());
    const r = await rig.desk.nth(3, "andvari's prompt for the next sign-in");
    assert.equal(r.call.verify, true, "with the ask before showing off and its grace open, the prompt still asks for the master password");
    r.answer({ kind: "allow", choice: r.call.candidates[0]?.ref, masterPassword: WRONG });
    const last = await rig.desk.nth(4, "the prompt asks again after a wrong master password");
    assert.equal(t.settled, false, "a wrong master password gives the site no answer");
    last.answer({ kind: "timeout" });
    await settled(t, "the sign-in settles");
    assert.equal(t.error?.name, "NotAllowedError", "refused at the timeout");
    assert.deepEqual(called(f), [], "nothing was handed to the browser's own function");
    assert.equal(carried(f).length, 1, "one credential on the port in all: the one signed after the master password");
  } finally {
    rig.close();
  }
});
