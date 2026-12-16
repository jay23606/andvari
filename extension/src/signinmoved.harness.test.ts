// node --test. The extension's sign-in at a server that moved (spec 03 §2.1, spec 01 §5.2). The extension signs every
// login for the address it pinned. The server's canonical origin is the new one, and it answers at both names: a login
// that names the old address gets the one moved answer, which costs nothing and counts nothing; a login that names
// nothing is checked as before, against the new address, and fails like a wrong password, counted on the address's
// back-off (five of those lock the person out for up to fifteen minutes).
//
// So: every login names the origin its proof was signed for. The card read before a login stops it, before any proof is
// sent, when the verified chain names another origin. A login that meets the moved answer makes the extension read the
// card chain again: the popup shows the approved move notice and its press when a verified card names the new address,
// the approved "says it moved" line when none does, never a wrong password, and nothing is sent to any other origin
// until the person presses to follow. Driven through the real background.ts (testing/bgharness.ts) and the real popup
// drawn over it (testing/popupkit.ts).
//
// The names this file needs from the change are in testing/originseam.ts, and only there.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { sha256 } from "@noble/hashes/sha2.js";
import { WRONG_CREDENTIALS } from "./errors.ts";
import { settle, signedInWorld, uuid } from "./testing/bgharness.ts";
import { drawPopup } from "./testing/popupkit.ts";
import { declaredOrigin, followPress, followWords, MOVED_CODE, MOVED_STATUS, movedNotice, shownLines, UNPROVEN_LINE } from "./testing/originseam.ts";

/** The address the browser pinned (the harness's server) and the server's new one. */
const OLD = "https://vault.smith.example";
const NEW = "https://new.smith.example";
/** The chain's name, as the harness's card 0 carries it. */
const NAME = "Smith Vault";

type Logged = { origin: string; method: string; path: string; body?: Record<string, unknown>; headers: Record<string, string>; raw?: string };
type Ctx = Awaited<ReturnType<typeof signedInWorld>>;

const json = (status: number, b: unknown, headers: Record<string, string> = {}) => new Response(JSON.stringify(b), { status, headers: { "content-type": "application/json", ...headers } });
const utf8 = (s: string) => new TextEncoder().encode(s);
const b64 = (s: string) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));

/** Whether a login's proof verifies, on its own, over M built with [origin], under the account's sign-in key. */
function verifies(l: Logged, origin: string, email: string, pub: Uint8Array): boolean {
  const m = /^([A-Za-z0-9_-]{43})\.([A-Za-z0-9_-]{86})$/.exec(l.headers["X-Andvari-Proof"] ?? "");
  if (!m || typeof l.raw !== "string") return false;
  const msg = new Uint8Array([...utf8(`andvari/v2|auth-proof\u0000login\u0000${origin}\u0000${email}\u0000`), ...b64(m[1]!), ...sha256(utf8(l.raw))]);
  return nacl.sign.detached.verify(msg, b64(m[2]!), pub);
}

const isLogin = (l: Logged) => l.method === "POST" && l.path === "/api/v1/auth/login";
const proved = (l: Logged) => l.headers["X-Andvari-Proof"] !== undefined;

/**
 * The harness's server as a server in the middle of a move answers at either of its names: [canonical] is its canonical
 * origin (the old address until a test sets the new one). A login that names an origin other than [canonical] gets the
 * moved answer before anything is checked or taken, and then [afterRefusal] runs once. A login that names [canonical], or
 * names nothing, is checked as the server checks it, against [canonical]; a refused check is one more try on the
 * address's back-off ([wrongTries]). Every other request is the harness server's own answer.
 */
function moveable(ctx: Ctx) {
  const { server } = ctx;
  const m = { canonical: OLD, wrongTries: 0, accepted: 0, afterRefusal: null as (() => void) | null };
  server.override = (method: string, path: string, body: Record<string, unknown> | undefined, headers: Record<string, string>, raw: string) => {
    if (!(method === "POST" && path === "/api/v1/auth/login")) return undefined;
    const named = declaredOrigin(headers);
    if (named !== null && named !== m.canonical) {
      const after = m.afterRefusal;
      m.afterRefusal = null;
      after?.();
      return json(MOVED_STATUS, { error: MOVED_CODE, message: "error" }, { "cache-control": "no-store" });
    }
    const a = server.accounts.find((x: { email: string }) => x.email === body?.email);
    if (!a || !server.proved(a, headers, raw, m.canonical)) {
      m.wrongTries++;
      return json(401, { error: "bad_credentials", message: "bad_credentials" });
    }
    if (a.totp !== null && body?.totp !== a.totp) return json(401, { error: body?.totp === undefined ? "totp_required" : "bad_credentials", message: "x" });
    m.accepted++;
    return json(200, { userId: a.userId, deviceId: uuid(), accessToken: `at-${a.userId}`, refreshToken: `rt-${a.userId}`, accountKeys: a.accountKeys(), role: a.role });
  };
  return m;
}

/** The real popup drawn over the real worker [w]: its sign-in pressed as a person presses it, and its lines read as drawn. */
async function popupOver(w: Ctx["w"]) {
  let asking = 0;
  const p = await drawPopup(async (msg) => {
    asking++;
    try {
      return await w.popup(msg);
    } finally {
      asking--;
    }
  });
  const idle = async () => {
    await p.drawnWhen(() => asking === 0, "every ask of the popup answered");
    await settle();
    await p.settle(60);
    await p.drawnWhen(() => asking === 0, "every ask of the popup answered, again");
  };
  await idle();
  return {
    p,
    idle,
    /** Types the address and the password into the popup's sign-in and presses Unlock; waits until the answer is drawn. */
    async signIn(email: string, password: string) {
      p.byId("email").value = email;
      p.byId("password").value = password;
      const asked = p.sent.length;
      await (p.byId("unlock").fire as (t: string) => Promise<unknown>)("click");
      await p.drawnWhen(() => p.sent.slice(asked).some((m) => m.type === "unlock"), "the sign-in asked the worker");
      await p.drawnWhen(() => asking === 0 && p.byId("unlock").disabled === false, "the sign-in answered and drawn");
      await idle();
    },
  };
}

/**
 * The rule for what a sign-in that met a move sent, from [sent]: everything to the old address; at most one request
 * carried a proof, the login; after it, only reads of the card chain, at least one (the chain read again). With no proof
 * sent, only a prelogin and card reads.
 */
function assertNothingButCardReadsAfterTheProof(sent: readonly Logged[]): void {
  assert.deepEqual(sent.filter((l) => l.origin !== OLD).map((l) => `${l.origin} ${l.path}`), [], "nothing went to any other origin");
  const proofs = sent.map((l, i) => [l, i] as const).filter(([l]) => proved(l));
  assert.deepEqual(proofs.map(([l]) => l.path), proofs.length === 0 ? [] : ["/api/v1/auth/login"], "one proof at most, the login's");
  if (proofs.length === 0) {
    assert.deepEqual(sent.filter((l) => l.path !== "/api/v1/auth/prelogin" && l.path !== "/api/v1/instance").map((l) => l.path), [], "no proof sent: only a prelogin and card reads");
    return;
  }
  const after = sent.slice(proofs[0]![1] + 1);
  assert.ok(after.length > 0, "after the moved answer the card chain was read again");
  assert.deepEqual(after.filter((l) => l.path !== "/api/v1/instance").map((l) => `${l.method} ${l.path}`), [], "after the moved answer only card reads");
}

/** After the person's press to follow: the extension works at the new address, and the same password signs in there, its login naming it. */
async function followAndSignInThere(ctx: Ctx, pop: Awaited<ReturnType<typeof popupOver>>, m: ReturnType<typeof moveable>): Promise<void> {
  const { world, acct, w } = ctx;
  const follow = followPress(pop.p);
  assert.ok(follow !== null, "the press to follow is shown");
  await follow.press();
  await pop.idle();
  assert.equal((await w.popup({ type: "serverInfo" })).url, NEW, "the person's press followed the move");
  const at = world.log.length;
  await pop.signIn(acct.email, acct.password);
  assert.equal((await w.popup({ type: "status" })).unlocked, true, "signed in at the new address");
  const logins = (world.log.slice(at) as Logged[]).filter(isLogin);
  assert.equal(logins.length, 1);
  assert.equal(logins[0]!.origin, NEW);
  assert.equal(declaredOrigin(logins[0]!.headers), NEW, "the login names the new address");
  assert.ok(verifies(logins[0]!, NEW, acct.email, acct.authSignPub), "signed for the new address");
  assert.equal(m.wrongTries, 0);
}

test("every login names the origin its proof was signed for: the pinned server's, never the extension's own, the two-step code's logins too", async () => {
  const ctx = await signedInWorld({ signIn: false, account: { totp: "246810" } });
  const { world, acct, w } = ctx;
  const m = moveable(ctx);
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).code, "totp_required");
  assert.equal((await w.popup({ type: "unlockTotp", code: "000000" })).code, "totp_bad_code");
  assert.equal((await w.popup({ type: "unlockTotp", code: "246810" })).ok, true);
  const logins = (world.log as Logged[]).filter(isLogin);
  assert.equal(logins.length, 3);
  for (const l of logins) {
    assert.ok(verifies(l, OLD, acct.email, acct.authSignPub), "the rig: each login is signed for the pinned server");
    assert.equal(declaredOrigin(l.headers), OLD, "each login names the origin it was signed for");
  }
  assert.equal(m.wrongTries, 0, "every proof checked and taken (the wrong code is refused after the proof)");
});

test("a verified move on the card read before the login stops the sign-in before any proof: the move notice and its press, never a wrong password", async () => {
  const ctx = await signedInWorld({ signIn: false });
  const { world, chain, server, acct, w } = ctx;
  world.servers.set(NEW, server); // the same server, answering at its new name too
  const m = moveable(ctx);
  chain.add({ origin: NEW }); // the operator signed the move,
  m.canonical = NEW; // then set the new address as the canonical origin
  const pop = await popupOver(w);
  try {
    const at = world.log.length;
    await pop.signIn(acct.email, acct.password);
    const sent = world.log.slice(at) as Logged[];
    assert.deepEqual(sent.filter(proved).map((l) => l.path), [], "no proof was sent");
    assert.deepEqual(sent.filter(isLogin).map((l) => l.path), [], "no login was sent");
    assertNothingButCardReadsAfterTheProof(sent);
    const lines = shownLines(pop.p);
    assert.ok(!lines.some((l) => l.includes(WRONG_CREDENTIALS)), `never said as a wrong password: ${JSON.stringify(lines)}`);
    assert.equal(m.wrongTries, 0, "nothing counted as a wrong password");
    assert.ok(lines.includes(movedNotice(NAME, OLD, NEW)), `the approved move notice: ${JSON.stringify(lines)}`);
    assert.equal(followPress(pop.p)?.words, followWords(NEW), "with its press, for the person to choose");
    assert.equal((await w.popup({ type: "status" })).unlocked, false, "no session");
    assert.deepEqual(world.dialed(NEW), [], "nothing went to the new address before the person's press");
    await followAndSignInThere(ctx, pop, m);
    assert.deepEqual(pop.p.errors, []);
  } finally {
    pop.p.dispose();
  }
});

test("a login that meets the moved answer reads the card chain again: the move a verified card names, its press, never a wrong password, no second proof", async () => {
  const ctx = await signedInWorld({ signIn: false });
  const { world, chain, server, acct, w } = ctx;
  world.servers.set(NEW, server);
  const m = moveable(ctx);
  // The card read before the login still showed the old address; the operator's card naming the new one is served from
  // the moved answer on.
  m.canonical = NEW;
  m.afterRefusal = () => void chain.add({ origin: NEW });
  const pop = await popupOver(w);
  try {
    const at = world.log.length;
    await pop.signIn(acct.email, acct.password);
    const sent = world.log.slice(at) as Logged[];
    const lines = shownLines(pop.p);
    assert.ok(!lines.some((l) => l.includes(WRONG_CREDENTIALS)), `never said as a wrong password: ${JSON.stringify(lines)}`);
    assert.equal(m.wrongTries, 0, "nothing counted as a wrong password");
    assert.equal(sent.filter(isLogin).length, 1, "one login");
    assertNothingButCardReadsAfterTheProof(sent);
    assert.ok(lines.includes(movedNotice(NAME, OLD, NEW)), `the approved move notice: ${JSON.stringify(lines)}`);
    assert.equal(followPress(pop.p)?.words, followWords(NEW), "with its press, for the person to choose");
    assert.equal((await w.popup({ type: "status" })).unlocked, false, "no session");
    assert.deepEqual(world.dialed(NEW), [], "nothing went to the new address before the person's press");
    await followAndSignInThere(ctx, pop, m);
    assert.deepEqual(pop.p.errors, []);
  } finally {
    pop.p.dispose();
  }
});

test("a login that meets the moved answer with no verified card naming another address: the approved line that names none, nothing followed, never a wrong password", async () => {
  const ctx = await signedInWorld({ signIn: false });
  const { world, server, acct, w } = ctx;
  world.servers.set(NEW, server);
  const m = moveable(ctx);
  m.canonical = NEW; // the chain still names the old address
  const pop = await popupOver(w);
  try {
    const at = world.log.length;
    await pop.signIn(acct.email, acct.password);
    const sent = world.log.slice(at) as Logged[];
    const lines = shownLines(pop.p);
    assert.ok(!lines.some((l) => l.includes(WRONG_CREDENTIALS)), `never said as a wrong password: ${JSON.stringify(lines)}`);
    assert.equal(m.wrongTries, 0, "nothing counted as a wrong password");
    assert.equal(sent.filter(isLogin).length, 1, "one login");
    assertNothingButCardReadsAfterTheProof(sent);
    assert.ok(lines.includes(UNPROVEN_LINE), `the approved line: ${JSON.stringify(lines)}`);
    assert.ok(!lines.some((l) => l.includes("new.smith.example")), "no address but the pinned one is named");
    assert.equal(followPress(pop.p), null, "nothing to follow");
    assert.equal((await w.popup({ type: "status" })).unlocked, false, "no session");
    assert.equal((await w.popup({ type: "serverInfo" })).url, OLD, "the extension stays at the pinned address");
    assert.deepEqual(world.dialed(NEW), [], "nothing went to the new address");
    assert.deepEqual(pop.p.errors, []);
  } finally {
    pop.p.dispose();
  }
});

test("a server that did not move signs in as before, and a wrong password is still a wrong password (green today: controls)", async () => {
  const ctx = await signedInWorld({ signIn: false });
  const { world, acct, w } = ctx;
  const m = moveable(ctx);
  const pop = await popupOver(w);
  try {
    await pop.signIn(acct.email, "not the password");
    assert.ok(shownLines(pop.p).some((l) => l.includes(WRONG_CREDENTIALS)), "the wrong password's line");
    assert.deepEqual([m.accepted, m.wrongTries], [0, 1]);
    await pop.signIn(acct.email, acct.password);
    assert.equal((await w.popup({ type: "status" })).unlocked, true, "signed in");
    assert.deepEqual([m.accepted, m.wrongTries], [1, 1]);
    assert.equal((world.log as Logged[]).filter(isLogin).length, 2);
    assert.ok((world.log as Logged[]).every((l) => l.origin === OLD));
    assert.deepEqual(pop.p.errors, []);
  } finally {
    pop.p.dispose();
  }
});
