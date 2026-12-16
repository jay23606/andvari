// node --test. The passkey relay, switched on: a page's navigator.credentials call reaches andvari's OWN prompt (drawn
// outside the page) once per request, with the site taken from the browser-set sender origin of the frame that asked,
// never from the page; a page-written rpId is checked against that origin before any prompt; no credential, assertion
// or new passkey leaves without that call's allow, whatever the page sends on the page script's port; one prompt at a
// time. A deny hands the request on to the browser's own function as the page made it, and a timeout refuses it. A
// frame whose messages carry no origin is refused before any prompt, and an answer reaches only the document that
// asked. The REAL page script and relay (bundled as build.mjs bundles them) and the REAL worker, through
// testing/pkxrig.ts. The prompt is the tests' stand-in, put in place through the seam (testing/pkxseam.ts).
// Change an assertion only with a written security review.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as wire from "./passkeywire.ts";
import { nameFold, shownName, LABEL_MAX_CHARS } from "./itemtext.ts";
import { pslResolve } from "./psl.ts";
import { passkeyCandidates, passkeyCreate, passkeyGet, authenticationResponseJson, registrationResponseJson, generateP256 } from "./passkey.ts";
import { settle } from "./testing/bgharness.ts";
import * as seam from "./testing/pkxseam.ts";
import {
  PkxRig,
  b64u,
  checkAssertion,
  checkAttestation,
  createOptions,
  FLAG,
  fromJsonForm,
  getOptions,
  gotCredential,
  quiet,
  rand,
  siteReads,
  sleep,
  wentToBrowser,
} from "./testing/pkxrig.ts";
import { reached } from "./testing/bgharness.ts";

/** Longer than the page script's own wait for the extension: what the page sees by then is what it sees. */
const WAIT_MS = ((wire as { RELAY_TIMEOUT_MS?: number }).RELAY_TIMEOUT_MS ?? 2000) + 500;
const fields = (c: seam.PromptCall) => ({ site: c.site, rpId: c.rpId, kind: c.kind, accountName: c.accountName, excluded: c.excluded });
const carried = (f: any) => f.messages().map((m: unknown) => seam.credentialIn(m)).filter((x: unknown) => x !== null);
/** The browser's own functions the page's calls reached, by name. */
const called = (f: any): string[] => f.browserCalls.map((b: { name: string }) => b.name);
const ch = (...codes: number[]) => String.fromCharCode(...codes);

/** Waits until the page's call settled. */
const settled = (c: any, what: string) => reached(() => c.settled, what);

test("a create on a secure page waits for andvari's own prompt, which names the site from the browser's sender, and the site gets a credential only after the allow", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const challenge = rand(32);
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", challenge }));
    await quiet(100);
    assert.deepEqual(f.browserCalls.map((b: any) => b.name), [], "the request waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "andvari's prompt is called for the request");
    assert.deepEqual(fields(p.call), { site: "login.example.com", rpId: "example.com", kind: "create", accountName: "sam@example.com", excluded: false });
    assert.deepEqual(p.call.candidates, []);
    // Past the page script's own wait, the request is still waiting and nothing else was asked.
    await sleep(WAIT_MS);
    assert.equal(c.settled, false, "the page's request is still waiting while the prompt is open");
    assert.deepEqual(called(f), [], "the request did not go back to the browser while the prompt was open");
    assert.equal(rig.desk.calls.length, 1, "one prompt call for one request");
    assert.deepEqual(carried(f), [], "nothing reached the page before the allow");
    p.answer({ kind: "allow", choice: null });
    await settled(c, "the page's request settles after the allow");
    assert.ok(gotCredential(c), `the page got andvari's credential: ${c.how} ${String(c.value ?? c.error)}`);
    const cred = siteReads(c.value);
    assert.equal(cred.type, "public-key");
    assert.equal(cred.id, b64u(cred.rawId), "id is rawId in base64url");
    const att = checkAttestation(cred, { rpId: "example.com" });
    assert.equal(att.clientData.type, "webauthn.create");
    assert.equal(att.clientData.challenge, b64u(challenge), "the page's own challenge");
    assert.equal(att.clientData.origin, "https://login.example.com", "the origin the browser set, never one the page wrote");
    assert.notEqual(att.clientData.crossOrigin, true, "a top frame's request is not cross-origin");
    assert.equal(att.flags & FLAG.UV, 0, "not verified for this request: no UV");
    assert.deepEqual(called(f), [], "the browser's own create was never called");
    const sent = carried(f);
    assert.equal(sent.length, 1, "exactly one answer to the page script carried a credential");
    assert.equal(sent[0].id, cred.id, "and it is the credential the page got");
    assert.equal(rig.desk.calls.length, 1, "still one prompt call");
  } finally {
    rig.close();
  }
});

test("the site's user name reaches the prompt as one safe line, at create and from a stored passkey at sign-in", async () => {
  const names: [string, string][] = [
    ["a right-to-left override", "sam" + ch(0x202e) + "moc.elpmaxe"],
    ["a line feed and a carriage return", "sam" + ch(10) + "admin" + ch(13) + "x"],
    ["line and paragraph separators", "sam" + ch(0x2028) + "a" + ch(0x2029) + "b"],
    ["a NUL and a tab", "sam" + ch(0) + "x" + ch(9) + "y"],
    ["isolates and a zero-width space", ch(0x2066) + "sam" + ch(0x2069) + ch(0x200b) + "z"],
    ["full-width letters", ch(0xff53, 0xff41, 0xff4d) + "@example.com"],
    ["five hundred letters", "a".repeat(500)],
  ];
  const BAD = /[\p{Cc}\p{Zl}\p{Zp}\p{Cf}]/u;
  const loneHalf = (s: string) => {
    for (let i = 0; i < s.length; i++) {
      const c = s.charCodeAt(i);
      if (c >= 0xd800 && c <= 0xdbff) {
        const d = s.charCodeAt(i + 1);
        if (!(d >= 0xdc00 && d <= 0xdfff)) return true;
        i++;
      } else if (c >= 0xdc00 && c <= 0xdfff) return true;
    }
    return false;
  };
  const safe = (shown: unknown, raw: string, what: string) => {
    assert.equal(typeof shown, "string", `${what}: the prompt gets the name as text`);
    const s = shown as string;
    assert.ok(!BAD.test(s), `${what}: no control, line-break or format character reaches the prompt: ${JSON.stringify(s)}`);
    assert.ok(!loneHalf(s), `${what}: no lone surrogate half`);
    assert.ok(s.length <= LABEL_MAX_CHARS + 1, `${what}: capped at the shared label length (${s.length})`);
    assert.equal(s, shownName(raw.normalize("NFKC")), `${what}: the shared label code's line of the NFKC fold`);
    assert.equal(nameFold(s), nameFold(raw.normalize("NFKC")), `${what}: the same name, not another one`);
  };
  const rig = await PkxRig.make({ passkeys: names.map(([, raw], i) => ({ rpId: `site${i}.example.net`, userName: raw })) });
  try {
    let n = 0;
    for (const [what, raw] of names) {
      const f = await rig.frame({ url: "https://login.example.com/join" });
      const c = f.call("create", createOptions({ rpId: "example.com", userName: raw }));
      if (n === 0) {
        await quiet(100);
        assert.deepEqual(called(f), [], "the request waits for andvari's prompt: the browser's own create is not called");
      }
      const p = await rig.desk.nth(++n, `andvari's prompt for a create whose user name holds ${what}`);
      safe(p.call.accountName, raw, `create, ${what}`);
      p.answer({ kind: "deny" });
      await settled(c, "the denied create settles");
    }
    for (const [i, [what, raw]] of names.entries()) {
      const f = await rig.frame({ url: `https://www.site${i}.example.net/` });
      const c = f.call("get", getOptions({ rpId: `site${i}.example.net` }));
      const p = await rig.desk.nth(++n, `andvari's prompt for a sign-in whose stored user name holds ${what}`);
      assert.equal(p.call.kind, "signIn");
      assert.equal(p.call.candidates.length, 1, "the one stored passkey of that site is offered");
      safe(p.call.candidates[0].accountName, raw, `sign-in, ${what}`);
      p.answer({ kind: "deny" });
      await settled(c, "the denied sign-in settles");
    }
  } finally {
    rig.close();
  }
});

test("a request a page sends on the page script's port, with no navigator.credentials call, reaches the prompt like any other: nothing leaves without its allow", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const f = await rig.frame({ url: "https://login.example.com/" });
    const mark = f.asks.length;
    const c = f.call("get", getOptions({ rpId: "example.com" }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the page's own request waits for andvari's prompt: the browser's own get is not called");
    const first = await rig.desk.nth(1, "andvari's prompt for the page's own request");
    first.answer({ kind: "deny" });
    await settled(c, "the denied request settles");
    assert.ok(!gotCredential(c), "denied: no credential");
    assert.ok(f.asks.length > mark, "the page script asked on its port");
    // A page that took the port asks again by itself: a copy of the page script's ask under a new number, no call.
    const forge = (k: number) => f.forgeAsk(mark, k);
    const before = f.messages().length;
    forge(1000);
    const second = await rig.desk.nth(2, "a request sent on the port with no call still reaches andvari's prompt");
    assert.deepEqual(fields(second.call), { site: "login.example.com", rpId: "example.com", kind: "signIn", accountName: null, excluded: false });
    await quiet(200);
    assert.deepEqual(carried(f), [], "while the prompt is open nothing carries a credential");
    second.answer({ kind: "deny" });
    await quiet(300);
    assert.deepEqual(f.messages().slice(before).map((m: unknown) => seam.credentialIn(m)).filter(Boolean), [], "denied: no answer on the port carries a credential");
    assert.equal(rig.desk.calls.length, 2, "one prompt call per request");
    // The allow, and only the allow, lets an assertion out: the gate is the prompt, not the page's call.
    forge(2000);
    const third = await rig.desk.nth(3, "the third request reaches the prompt");
    third.answer({ kind: "allow", choice: third.call.candidates[0]?.ref });
    await reached(() => carried(f).length === 1, "the allowed request's answer carries the assertion");
    assert.equal(carried(f)[0].id, rig.seeded[0].record.credentialId, "the stored passkey answered");
    assert.deepEqual(called(f), ["get"], "the browser's own get was called once, for the page's own denied request; no ask sent on the port alone reached it");
  } finally {
    rig.close();
  }
});

// PROVES: for a create and a sign-in, a deny in andvari's prompt hands the request on: the browser's own function is
//   called once, on the page's own credentials container, with the one argument the page gave (the very options
//   object), and its answer is the page's. A timeout refuses it with NotAllowedError and calls no browser function,
//   not even after the page script's own wait. Neither leaves a credential on the port, keeps a passkey at rest or
//   sends one to the server, and the vault holds what it held.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("deny hands the request on to the browser's own function once, as the page made it; timeout refuses with NotAllowedError and calls nothing; neither leaves, keeps or sends a passkey", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const items = await rig.itemCount();
    const f = await rig.frame({ url: "https://login.example.com/join" });
    let n = 0;
    for (const answer of [{ kind: "deny" }, { kind: "timeout" }] as seam.PromptAnswer[]) {
      for (const kind of ["create", "get"] as const) {
        const opts = kind === "create" ? createOptions({ rpId: "example.com", userName: "kim@example.com" }) : getOptions({ rpId: "example.com" });
        const before = f.browserCalls.length;
        const c = f.call(kind, opts);
        if (n === 0) {
          await quiet(100);
          assert.deepEqual(called(f), [], "the request waits for andvari's prompt: the browser's own create is not called");
        }
        const p = await rig.desk.nth(++n, `andvari's prompt (${kind}, then ${answer.kind})`);
        p.answer(answer);
        await settled(c, `the ${kind} settles after ${answer.kind}`);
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
          assert.equal(f.browserCalls.length, before, `timeout (${kind}): the browser's own ${kind} is not called`);
        }
      }
    }
    await sleep(WAIT_MS);
    assert.deepEqual(called(f), ["create", "get"], "past the page script's own wait, the browser was called for the two denied requests only");
    assert.deepEqual(carried(f), [], "no answer on the port carried a credential");
    assert.deepEqual(await seam.keptPasskeys(rig), [], "nothing is kept at rest on this device");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is sent to the server");
    assert.equal(await rig.itemCount(), items, "the vault holds what it held");
  } finally {
    rig.close();
  }
});

test("never two prompts at once, and a second request never gets a credential without its own allow", async () => {
  const rig = await PkxRig.make();
  try {
    const a = await rig.frame({ url: "https://login.example.com/join" });
    const b = await rig.frame({ url: "https://shop.example.org/join" });
    const samCall = a.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    const kimCall = a.call("create", createOptions({ rpId: "example.com", userName: "kim@example.com" }));
    const leeCall = b.call("create", createOptions({ rpId: "example.org", userName: "lee@example.com" }));
    await quiet(100);
    assert.deepEqual([...called(a), ...called(b)], [], "the requests wait for andvari's prompt: the browser's own create is not called");
    const first = await rig.desk.nth(1, "andvari's prompt for the first request");
    await quiet(300);
    assert.equal(rig.desk.open().length, 1, "one prompt open while three requests wait");
    const owner = [
      { c: samCall, site: "login.example.com", name: "sam@example.com" },
      { c: kimCall, site: "login.example.com", name: "kim@example.com" },
      { c: leeCall, site: "shop.example.org", name: "lee@example.com" },
    ];
    const whose = (call: seam.PromptCall) => owner.find((o) => o.site === call.site && o.name === call.accountName);
    const allowed = whose(first.call);
    assert.ok(allowed, `the prompt is one of the three requests: ${JSON.stringify(fields(first.call))}`);
    rig.desk.auto = () => ({ kind: "deny" });
    first.answer({ kind: "allow", choice: null });
    await reached(() => owner.every((o) => o.c.settled), "every request settles (allowed, denied in its own prompt, or refused)");
    assert.equal(rig.desk.maxOpen, 1, "never two prompts at once");
    for (const o of owner) assert.equal(gotCredential(o.c), o === allowed, `${o.name} on ${o.site}: a credential only with its own allow`);
    const prompted = rig.desk.calls.map((d: any) => whose(d.call));
    assert.equal(new Set(prompted).size, prompted.length, "no request was asked twice");
  } finally {
    rig.close();
  }
});

/** The table the rpId tests use, checked against the extension's own copy of the public suffix list. */
const REFUSED: { what: string; rpId: string; url: string; origin?: string; secure?: boolean }[] = [
  { what: "a domain that is not the origin's", rpId: "evil.example.net", url: "https://login.example.com/join" },
  { what: "a public suffix above the origin", rpId: "com", url: "https://login.example.com/join" },
  { what: "a public suffix of another tree", rpId: "co.uk", url: "https://login.example.com/join" },
  { what: "a name that only starts like the origin's domain", rpId: "example.com.example.net", url: "https://login.example.com/join" },
  { what: "an http origin", rpId: "example.com", url: "http://login.example.com/join", secure: true },
  { what: "an http origin on localhost", rpId: "localhost", url: "http://localhost:8080/join", secure: true },
  { what: "an opaque origin", rpId: "example.com", url: "https://login.example.com/frame", origin: "null", secure: true },
];

test("control: the rpId table agrees with the extension's copy of the public suffix list", () => {
  assert.equal(pslResolve("com").kind, "public-suffix");
  assert.equal(pslResolve("co.uk").kind, "public-suffix");
  assert.deepEqual(pslResolve("login.example.com"), { kind: "registrable", domain: "example.com" });
  assert.deepEqual(pslResolve("pay.example.net"), { kind: "registrable", domain: "example.net" });
  assert.deepEqual(pslResolve("example.com.example.net"), { kind: "registrable", domain: "example.net" });
  for (const r of REFUSED.slice(0, 4)) {
    const host = new URL(r.url).hostname;
    const suffix = host === r.rpId || host.endsWith("." + r.rpId);
    const registrable = pslResolve(r.rpId).kind === "registrable";
    assert.ok(!(suffix && registrable), `${r.what}: ${r.rpId} from ${host} is refused by the rule itself`);
  }
});

test("a page-written rpId is checked against the browser's sender origin before any prompt: a registrable suffix of a secure origin only", async () => {
  const rig = await PkxRig.make();
  try {
    const ok = await rig.frame({ url: "https://login.example.com/join" });
    const allowedCall = ok.call("create", createOptions({ rpId: "example.com" }));
    await quiet(100);
    assert.deepEqual(called(ok), [], "an allowed rpId waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "the allowed rpId reaches andvari's prompt");
    assert.deepEqual([p.call.site, p.call.rpId], ["login.example.com", "example.com"], "the prompt names the origin's host, and the checked rpId");
    p.answer({ kind: "deny" });
    await settled(allowedCall, "the denied create settles");
    rig.desk.auto = () => ({ kind: "deny" });
    for (const r of REFUSED) {
      const f = await rig.frame({ url: r.url, origin: r.origin, secure: r.secure });
      const c = f.call("create", createOptions({ rpId: r.rpId }));
      await settled(c, `${r.what}: the request settles`);
      assert.ok(!gotCredential(c), `${r.what}: no credential`);
      assert.equal(rig.desk.calls.length, 1, `${r.what}: refused before any prompt`);
      assert.deepEqual(carried(f), [], `${r.what}: nothing on the port carries a credential`);
    }
    await quiet(200);
    assert.deepEqual(await seam.keptPasskeys(rig), [], "nothing is kept");
    assert.deepEqual(rig.newPasskeysSent(), [], "nothing is sent");
  } finally {
    rig.close();
  }
});

test("the kept passkey's rpId is the checked one, and every sign-in checks its rpId against its own sender origin again", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const userId = rand(16);
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the request waits for andvari's prompt: the browser's own create is not called");
    (await rig.desk.nth(1, "andvari's prompt for the create")).answer({ kind: "allow", choice: null });
    await settled(c, "the create settles");
    assert.ok(gotCredential(c), "the site got the new passkey");
    const cred = siteReads(c.value);
    const att = checkAttestation(cred, { rpId: "example.com" });
    await reached(() => rig.serverHolds(cred.id), "the new passkey reaches the server");
    const held = rig.serverPasskeys().find((r: any) => r.credentialId === cred.id);
    assert.equal(held.rpId, "example.com", "kept for the checked rpId");
    assert.equal(held.userHandle, b64u(userId), "with the site's user handle");
    assert.equal(held.vaultId, rig.acct.personalVaultId, "in the personal vault");
    rig.desk.auto = () => ({ kind: "deny" });
    for (const r of [
      { what: "another site", url: "https://evil.example.net/" },
      { what: "an http origin", url: "http://login.example.com/", secure: true },
    ]) {
      const g = await rig.frame({ url: r.url, secure: r.secure });
      const s = g.call("get", getOptions({ rpId: "example.com" }));
      await settled(s, `${r.what}: the sign-in settles`);
      assert.ok(!gotCredential(s), `${r.what}: no assertion for example.com`);
      assert.equal(rig.desk.calls.length, 1, `${r.what}: refused before any prompt`);
    }
    rig.desk.auto = null;
    const other = await rig.frame({ url: "https://other.example.com/" });
    const challenge = rand(32);
    const s = other.call("get", getOptions({ rpId: "example.com", challenge }));
    const q = await rig.desk.nth(2, "a sign-in from another host of the same site reaches the prompt");
    assert.deepEqual(fields(q.call), { site: "other.example.com", rpId: "example.com", kind: "signIn", accountName: null, excluded: false });
    assert.deepEqual(q.call.candidates.map((x: any) => x.accountName), ["sam@example.com"]);
    q.answer({ kind: "allow", choice: q.call.candidates[0].ref });
    await settled(s, "the sign-in settles");
    assert.ok(gotCredential(s), "the site got an assertion");
    const asr = siteReads(s.value);
    assert.equal(asr.id, cred.id, "made by the new passkey");
    const checked = await checkAssertion(asr, { rpId: "example.com", x: att.x, y: att.y });
    assert.equal(checked.clientData.type, "webauthn.get");
    assert.equal(checked.clientData.origin, "https://other.example.com", "the sender's origin");
    assert.equal(checked.clientData.challenge, b64u(challenge));
  } finally {
    rig.close();
  }
});

test("frames: a cross-origin frame's request uses that frame's own sender origin; a same-origin frame asking through another frame's port still meets the prompt", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const top = await rig.frame({ url: "https://shop.example.org/cart" });
    const child = await rig.frame({ url: "https://pay.example.net/pay", tabId: top.tabId, frameId: 3, topUrl: top.url });
    const c = child.call("create", createOptions({ rpId: "example.net", userName: "sam@example.com" }));
    await quiet(100);
    assert.deepEqual(called(child), [], "the frame's request waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "the frame's request reaches the prompt");
    assert.deepEqual([p.call.site, p.call.rpId], ["pay.example.net", "example.net"], "the frame's own host, never the top's");
    p.answer({ kind: "allow", choice: null });
    await settled(c, "the frame's create settles");
    assert.ok(gotCredential(c), "the frame got its passkey");
    const cd = checkAttestation(siteReads(c.value), { rpId: "example.net" }).clientData;
    assert.equal(cd.origin, "https://pay.example.net", "signed for the frame's own origin");
    assert.equal(cd.crossOrigin, true, "and said to be cross-origin");
    if (cd.topOrigin !== undefined) assert.equal(cd.topOrigin, "https://shop.example.org");
    rig.desk.auto = () => ({ kind: "deny" });
    const topCall = child.call("create", createOptions({ rpId: "example.org", userName: "sam@example.com" }));
    await settled(topCall, "the frame's create for the top's domain settles");
    assert.ok(!gotCredential(topCall), "the top's domain is not the frame's: no credential");
    assert.equal(rig.desk.calls.length, 1, "refused before any prompt");
    rig.desk.auto = null;
    // Two frames of one origin: the inner frame's ask is sent on the top frame's port.
    const outer = await rig.frame({ url: "https://login.example.com/" });
    const inner = await rig.frame({ url: "https://login.example.com/inner", tabId: outer.tabId, frameId: 2, topUrl: outer.url });
    const mark = inner.asks.length;
    const g = inner.call("get", getOptions({ rpId: "example.com" }));
    const q = await rig.desk.nth(2, "the inner frame's own request reaches the prompt");
    q.answer({ kind: "deny" });
    await settled(g, "the inner frame's request settles");
    inner.forgeAsk(mark, 500, outer.port);
    const r = await rig.desk.nth(3, "an ask carried through another frame's port still reaches the prompt");
    assert.deepEqual([r.call.site, r.call.kind], ["login.example.com", "signIn"]);
    r.answer({ kind: "deny" });
    await quiet(300);
    assert.deepEqual(carried(outer), [], "denied: nothing on the port carries a credential");
  } finally {
    rig.close();
  }
});

// PROVES: a request from a frame whose messages carry their browser-set origin waits for andvari's prompt; a create and
//   a sign-in from a frame at the same address whose messages carry no origin are refused before any prompt (never a
//   site taken from the address or from the page): each goes on to the browser's own function once, on the page's own
//   container with the very options object, and nothing on the port carries a credential.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("a frame whose messages carry no origin is refused before any prompt: its request goes on to the browser's own function as the page made it", async () => {
  const rig = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com" }] });
  try {
    const withOrigin = await rig.frame({ url: "https://login.example.com/join" });
    const first = withOrigin.call("create", createOptions({ rpId: "example.com" }));
    await quiet(100);
    assert.deepEqual(called(withOrigin), [], "a request whose messages carry their origin waits for andvari's prompt: the browser's own create is not called");
    (await rig.desk.nth(1, "andvari's prompt for the request whose messages carry their origin")).answer({ kind: "timeout" });
    await settled(first, "that request settles");
    const f = await rig.frame({ url: "https://login.example.com/join", senderOrigin: false });
    for (const kind of ["create", "get"] as const) {
      const opts = kind === "create" ? createOptions({ rpId: "example.com" }) : getOptions({ rpId: "example.com" });
      const before = f.browserCalls.length;
      const c = f.call(kind, opts);
      await settled(c, `no origin (${kind}): the request settles`);
      await quiet(100);
      assert.equal(rig.desk.calls.length, 1, `no origin (${kind}): refused before any prompt`);
      assert.ok(wentToBrowser(c), `no origin (${kind}): the browser's own function answered it`);
      assert.equal(f.browserCalls.length, before + 1, `no origin (${kind}): called once`);
      assert.equal(f.browserCalls[before].name, kind);
      assert.equal(f.browserCalls[before].self, f.credentials, `no origin (${kind}): on the page's own container`);
      assert.equal(f.browserCalls[before].args[0], opts, `no origin (${kind}): the very options object`);
    }
    assert.deepEqual(carried(f), [], "nothing on the port carries a credential");
  } finally {
    rig.close();
  }
});

// PROVES: a frame whose messages carry no documentId (as Firefox sends them before version 153) still reaches
//   andvari's prompt, named by its origin's host, and on the allow the document that asked gets its passkey, signed
//   for its own origin, carried by exactly one answer.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("a frame whose messages carry no documentId still reaches the prompt, and the document that asked gets the answer", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/join", senderDocumentId: false });
    const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com" }));
    await quiet(100);
    assert.deepEqual(called(f), [], "the request waits for andvari's prompt: the browser's own create is not called");
    const p = await rig.desk.nth(1, "a request whose messages carry no documentId reaches andvari's prompt");
    assert.deepEqual(fields(p.call), { site: "login.example.com", rpId: "example.com", kind: "create", accountName: "sam@example.com", excluded: false });
    p.answer({ kind: "allow", choice: null });
    await settled(c, "the create settles after the allow");
    assert.ok(gotCredential(c), `the document that asked got its passkey: ${c.how} ${String(c.value ?? c.error)}`);
    const cd = checkAttestation(siteReads(c.value), { rpId: "example.com" }).clientData;
    assert.equal(cd.origin, "https://login.example.com", "signed for the frame's own origin");
    assert.equal(carried(f).length, 1, "exactly one answer carried it");
    assert.deepEqual(called(f), [], "the browser's own create was never called");
  } finally {
    rig.close();
  }
});

// PROVES: a frame that moves to another document (another site) between its request and the allow: the new document,
//   which asks too (its ask numbered as the old one's was), gets nothing made for the old document, and its own
//   request gets no credential without its own allow. The same with documentIds and without (as Firefox before
//   version 153): the answer is never routed by tab and frame alone.
// RED TODAY: the relay answers every request "not mine", so the page script calls the browser's own create at once
//   (the first assertion).
test("a frame that moves to another document between the request and the allow: the new document gets nothing, with documentIds and without", async () => {
  const rig = await PkxRig.make();
  try {
    let n = 0;
    for (const senderDocumentId of [true, false]) {
      const what = senderDocumentId ? "with documentIds" : "without documentIds";
      const top = await rig.frame({ url: "https://shop.example.org/cart", senderDocumentId });
      const child = await rig.frame({ url: "https://pay.example.net/pay", tabId: top.tabId, frameId: 3, topUrl: top.url, senderDocumentId });
      child.call("create", createOptions({ rpId: "example.net", userName: "sam@example.com" }));
      if (n === 0) {
        await quiet(100);
        assert.deepEqual(called(child), [], "the frame's request waits for andvari's prompt: the browser's own create is not called");
      }
      const p = await rig.desk.nth(++n, `andvari's prompt for the frame's request (${what})`);
      assert.equal(p.call.site, "pay.example.net");
      const next = await rig.navigateFrame(child, "https://evil.example.net/pay");
      rig.desk.auto = (call: seam.PromptCall) => (call.site === "evil.example.net" ? { kind: "deny" } : null);
      const nextCall = next.call("create", createOptions({ rpId: "evil.example.net", userName: "sam@example.com" }));
      await quiet(100);
      p.answer({ kind: "allow", choice: null });
      await settled(nextCall, `${what}: the new document's own request settles`);
      await quiet(300);
      assert.deepEqual(carried(next), [], `${what}: no answer made for the old document reaches the new one`);
      assert.ok(!gotCredential(nextCall), `${what}: the new document's own request gets no credential without its own allow`);
      rig.desk.auto = null;
      n = rig.desk.calls.length;
    }
  } finally {
    rig.close();
  }
});

test("each option the page passes is read at most once on the page's side", async () => {
  const rig = await PkxRig.make();
  try {
    const reads = new Map<string, number>();
    const counted = (o: Record<string, unknown>, path: string): any => {
      const out: Record<string, unknown> = {};
      for (const k of Object.keys(o)) {
        let v = o[k];
        if (v !== null && typeof v === "object" && !ArrayBuffer.isView(v)) v = Array.isArray(v) ? v.map((x, i) => (x !== null && typeof x === "object" ? counted(x, `${path}.${k}.${i}`) : x)) : counted(v as Record<string, unknown>, `${path}.${k}`);
        const name = `${path}.${k}`;
        Object.defineProperty(out, k, { enumerable: true, configurable: true, get: () => (reads.set(name, (reads.get(name) ?? 0) + 1), v) });
      }
      return out;
    };
    const f = await rig.frame({ url: "https://login.example.com/join" });
    const opts = counted(createOptions({ rpId: "example.com", exclude: [rand(16)] }), "options");
    const c = f.call("create", opts);
    await quiet(100);
    assert.deepEqual(called(f), [], "the request waits for andvari's prompt: the browser's own create is not called");
    (await rig.desk.nth(1, "andvari's prompt for the create")).answer({ kind: "allow", choice: null });
    await settled(c, "the create settles");
    assert.ok(gotCredential(c), "the page got andvari's credential");
    const twice = [...reads].filter(([, n]) => n > 1);
    assert.deepEqual(twice, [], "no option was read more than once");
    assert.ok((reads.get("options.publicKey.challenge") ?? 0) === 1, "the challenge was read (once)");
  } finally {
    rig.close();
  }
});

test("control: a request on a secure page reaches the worker through the real relay as one message from the frame's own sender", async () => {
  const rig = await PkxRig.make();
  try {
    rig.desk.auto = () => ({ kind: "deny" });
    const f = await rig.frame({ url: "https://login.example.com/join" });
    assert.notEqual(f.proto.create, f.own.create, "the page script wrapped create");
    assert.ok(f.port !== null, "the relay took the page script's port");
    const c = f.call("create", createOptions({ rpId: "example.com" }));
    await reached(() => f.relayed.length >= 1, "the relay asked the worker");
    assert.equal(f.relayed[0].type, "passkeyRequest");
    await settled(c, "the request settles");
    assert.ok(!gotCredential(c), "denied or not mine: no credential");
  } finally {
    rig.close();
  }
});

test("control: the rig's relying-party checks accept the extension authenticator's own answers and refuse a changed byte", async () => {
  const key = await generateP256();
  const userHandle = rand(16);
  const clientDataJson = new TextEncoder().encode(JSON.stringify({ type: "webauthn.create", challenge: b64u(rand(32)), origin: "https://login.example.com", crossOrigin: false }));
  const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", clientDataJson));
  const made = await passkeyCreate(
    { rpId: "example.com", userHandle, userName: "sam@example.com", pubKeyCredParams: [{ type: "public-key", alg: -7 }], excludeCredentials: [], clientDataHash: hash, userVerified: false },
    [],
    { credentialId: rand(16), pkcs8: key.pkcs8 },
  );
  assert.equal(made.kind, "created");
  if (made.kind !== "created") return;
  const cred = siteReads(fromJsonForm(JSON.parse(registrationResponseJson(made, clientDataJson))));
  const att = checkAttestation(cred, { rpId: "example.com" });
  assert.equal(att.flags & FLAG.UV, 0);
  assert.throws(() => checkAttestation(cred, { rpId: "example.net" }), /rpIdHash/);
  const get = { rpId: "example.com", allowCredentials: [], clientDataHash: hash, userVerified: true };
  const record = passkeyCandidates(get, Array.of(made.record))[0]!;
  const signed = await passkeyGet(get, record);
  assert.equal(signed.kind, "signed");
  if (signed.kind !== "signed") return;
  const asr = siteReads(fromJsonForm(JSON.parse(authenticationResponseJson(signed, clientDataJson))));
  const ok = await checkAssertion(asr, { rpId: "example.com", x: att.x, y: att.y });
  assert.equal(ok.flags & FLAG.UV, FLAG.UV);
  const bad = { ...asr, authenticatorData: asr.authenticatorData.slice() };
  const k = 33; // a byte of the counter
  bad.authenticatorData[k] ^= 1;
  await assert.rejects(checkAssertion(bad, { rpId: "example.com", x: att.x, y: att.y }), /does not verify/);
  await settle();
});

test("control: a page frame with no content script calls the browser's own function, as with the switch off", async () => {
  const rig = await PkxRig.make();
  try {
    const f = await rig.frame({ url: "https://login.example.com/", scripts: false });
    const opts = getOptions({ rpId: "example.com" });
    const c = f.call("get", opts);
    await settled(c, "the call settles");
    assert.ok(wentToBrowser(c));
    assert.equal(f.browserCalls.length, 1);
    assert.equal(f.browserCalls[0].args[0], opts);
    assert.equal(f.browserCalls[0].self, f.credentials);
  } finally {
    rig.close();
  }
});
