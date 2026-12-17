// The operator account in the browser extension once the identity step exists, for every genesis form the operator
// account can have: version 2 with no step, version 2 with its step served beside it, version 3. The identity step's
// exception (a version-2 genesis opening with its step) is never the extension's: the extension never signs in as the
// operator account (the onboarding and trust design, 2026-11-15, section 12.2 rule 7; operator views are desktop and
// command line only). For every form and every road the operator account can take here, the extension keeps what it
// does today:
//
// - the vault never opens: the answer is a refusal and the extension stays locked;
// - the session ends: the session the sign-in opened (or the session held when a handover comes) is revoked with its
//   own token, and nothing of the account is read before or after;
// - nothing is stored: a restart restores nothing, and a quick-unlock record is wiped.
//
// Which line the popup shows is NOT pinned here (a separate folder holds that, for a version-2 operator with no step).
// The step reaches the extension as a server serves it: the field `identityStep` (the specification's name) beside the
// account keys. Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import nacl from "tweetnacl";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { toB64 } from "./crypto.ts";
import { ownKeysFromSeed } from "./genesis.ts";
import { b64Encode, PURPOSE_CODES } from "./statement.ts";
import { signedFrame, signedInWorld, utf8 } from "./testing/bgharness.ts";

const FORMS = ["version 2, no step", "version 2 with its step", "version 3"] as const;
type Form = (typeof FORMS)[number];

/** The identity step's purpose code (spec 01 section 5.1, the purpose table). */
const STEP_PURPOSE = 0x0b;

/** The harness account, as far as these tests use it. */
type Acct = {
  seed: Uint8Array;
  userId: string;
  instanceId: string;
  personalVaultId: string;
  genesisFrame: () => Uint8Array;
  accountKeys: () => Record<string, unknown>;
};

/** [acct]'s honest version-2 genesis (the template every genesis had before version 3), signed by its own key. */
function genesisV2(acct: Acct): Uint8Array {
  const own = ownKeysFromSeed(acct.seed);
  const st =
    `{"v":2,"purpose":"account-genesis","userId":"${acct.userId}","identityKey":"${b64Encode(own.identityPub)}",` +
    `"instanceId":"${acct.instanceId}","personalVaultId":"${acct.personalVaultId}","createdAt":1700000000000}`;
  return signedFrame(PURPOSE_CODES["account-genesis"], nacl.sign.keyPair.fromSeed(acct.seed), utf8(st));
}

/** [acct]'s honest identity step over [genesis] (the version-3 template of spec 01 section 5.1), signed by its own key. */
function stepOver(acct: Acct, genesis: Uint8Array): Uint8Array {
  const own = ownKeysFromSeed(acct.seed);
  const st =
    `{"v":3,"purpose":"identity-step","userId":"${acct.userId}","identityKey":"${b64Encode(own.identityPub)}",` +
    `"kemKey":"${bytesToHex(own.ekSha256)}","pqSig":"none","genesisHash":"${bytesToHex(sha256(genesis))}","issuedAt":1700000100000}`;
  return signedFrame(STEP_PURPOSE, nacl.sign.keyPair.fromSeed(acct.seed), utf8(st));
}

/** From now on the server serves [acct]'s genesis in [form], and its step beside it when [form] has one. */
function serveForm(acct: Acct, form: Form): void {
  if (form === "version 3") return;
  const genesis = genesisV2(acct);
  acct.genesisFrame = () => genesis;
  if (form === "version 2 with its step") {
    const step = toB64(stepOver(acct, genesis));
    const keys = acct.accountKeys.bind(acct);
    acct.accountKeys = () => ({ ...keys(), identityStep: step });
  }
}

/** A sign-in refused as it must be: locked, the session revoked next with its own token, nothing of the account read. */
async function refusedAtSignIn(form: Form, world, server, acct, w, r): Promise<void> {
  assert.equal(r?.ok, false, `${form}: the sign-in is refused: ${JSON.stringify(r)}`);
  assert.equal((await w.popup({ type: "status" })).unlocked, false, `${form}: the vault does not open`);
  const after = world.dialed(server.origin);
  const login = after.indexOf("POST /api/v1/auth/login");
  assert.ok(login >= 0, `${form}: the fixture: the sign-in was sent`);
  assert.equal(after[login + 1], "POST /api/v1/auth/logout", `${form}: the session is revoked next, before anything else`);
  const logout = world.log.find((l) => l.origin === server.origin && l.path === "/api/v1/auth/logout");
  assert.equal(logout?.headers.authorization, `Bearer at-${acct.userId}`, `${form}: with the session's own token`);
  assert.ok(!after.some((x) => x.includes("/sync") || x.includes("/account/")), `${form}: nothing of the account is read`);
  const w2 = await world.start();
  assert.equal((await w2.popup({ type: "status" })).unlocked, false, `${form}: a restart restores nothing`);
}

for (const form of FORMS) {
  /*
   * PROVES: a sign-in whose session has the operator role, with the account's genesis served in this form, is refused:
   * the session is revoked at once with its own token, nothing of the account is read, nothing opens or is restored.
   * RED TODAY: no. Green at base, guard: the role is refused before anything of the account is opened.
   * GREEN WITH: the identity step change, which must keep it (no exception in the extension).
   */
  test(`${form}: a sign-in with the operator role is refused, its session revoked, nothing kept`, async () => {
    const { world, server, acct, w } = await signedInWorld({ signIn: false, account: { operator: true }, setup: ({ acct }) => serveForm(acct, form) });
    const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
    await refusedAtSignIn(form, world, server, acct, w, r);
  });

  /*
   * PROVES: a sign-in whose newest verified card names the account the operator while the role still says member,
   * with the account's genesis served in this form, is refused the same way.
   * RED TODAY: no. Green at base, guard: the card is checked before anything of the account is opened.
   * GREEN WITH: the identity step change, which must keep it.
   */
  test(`${form}: a sign-in the newest card names the operator is refused, its session revoked, nothing kept`, async () => {
    const { world, server, acct, w } = await signedInWorld({
      signIn: false,
      setup: ({ chain, acct }) => {
        serveForm(acct, form);
        chain.add({ operator: acct.userId });
      },
    });
    assert.equal(acct.role, "member", `${form}: the fixture: the server's role field has not caught up`);
    const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
    await refusedAtSignIn(form, world, server, acct, w, r);
  });

  /*
   * PROVES: a handover after sign-in that names the account the operator, the server then serving its genesis in this
   * form, signs it out at the next card refresh: locked, the session revoked with its own token, nothing more of the
   * account read, nothing restored by a restart.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which must keep it.
   */
  test(`${form}: a handover while signed in signs the account out at the next refresh, nothing kept`, async () => {
    const { world, chain, server, acct, w } = await signedInWorld();
    serveForm(acct, form);
    chain.add({ operator: acct.userId });
    const before = world.log.length;
    await w.alarm("resync");
    assert.equal((await w.popup({ type: "status" })).unlocked, false, `${form}: signed out at the card refresh`);
    const after = world.log.slice(before).filter((l) => l.origin === server.origin);
    assert.ok(after.some((l) => l.path === "/api/v1/auth/logout" && l.headers.authorization === `Bearer at-${acct.userId}`), `${form}: the session is revoked`);
    assert.ok(!after.some((l) => l.path.startsWith("/api/v1/sync") || l.path.startsWith("/api/v1/account/")), `${form}: nothing more of the account is read`);
    const w2 = await world.start();
    assert.equal((await w2.popup({ type: "status" })).unlocked, false, `${form}: a restart restores nothing`);
  });

  /*
   * PROVES: a quick unlock after a handover that names the account the operator, the server then serving its genesis in
   * this form, is refused: locked, the quick-unlock record wiped, no refresh token spent, the redeemed pair revoked,
   * nothing restored by a restart.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which must keep it.
   */
  test(`${form}: a quick unlock after a handover is refused and wipes the quick-unlock record, nothing kept`, async () => {
    const { world, chain, server, acct, w } = await signedInWorld();
    const en = await w.popup({ type: "enrollQuickUnlock", pin: "Tq7#kw2pZ" });
    assert.equal(en.ok, true, `${form}: the fixture: enrol: ${JSON.stringify(en)}`);
    await w.popup({ type: "lock" });
    serveForm(acct, form);
    chain.add({ operator: acct.userId });
    const before = world.log.length;
    const r = await w.popup({ type: "unlockWithPin", pin: "Tq7#kw2pZ" });
    assert.equal(r?.ok, false, `${form}: the quick unlock is refused: ${JSON.stringify(r)}`);
    const st = await w.popup({ type: "status" });
    assert.equal(st.unlocked, false, `${form}: the vault does not open`);
    assert.equal(st.quickUnlock.enrolled, false, `${form}: the quick-unlock record is gone`);
    const after = world.log.slice(before).filter((l) => l.origin === server.origin).map((l) => l.path);
    assert.ok(!after.includes("/api/v1/auth/refresh"), `${form}: no refresh token was spent`);
    assert.ok(after.includes("/api/v1/auth/logout"), `${form}: the redeemed pair is revoked`);
    assert.ok(!after.some((p) => p.startsWith("/api/v1/sync") || p.startsWith("/api/v1/account/")), `${form}: nothing of the account is read`);
    const w2 = await world.start();
    const st2 = await w2.popup({ type: "status" });
    assert.equal(st2.unlocked, false, `${form}: a restart restores nothing`);
    assert.equal(st2.quickUnlock.enrolled, false, `${form}: and no quick-unlock record`);
  });
}
