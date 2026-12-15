// Which refusal comes first in the browser extension for the operator account whose genesis is version 2 and that has
// taken no identity step: the operator refusal (`operator_account`, or the locked popup's operator notice), on every
// road, before the genesis is weighed. The popup shows the operator line (`OPERATOR_NOT_IN_EXTENSION`: use the desktop
// app or the command line), never the identity fault's.
//
// The extension never signs in as the operator account (the onboarding and trust design, 2026-11-15, section 12.2
// rule 7), and the account the newest verified card names as operator is that account whatever its genesis.
// Change an assertion only with a written review.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import nacl from "tweetnacl";
import { OPERATOR_NOT_IN_EXTENSION, pinUnlockErrorCopy, unlockErrorCopy } from "./errors.ts";
import { ownKeysFromSeed } from "./genesis.ts";
import { b64Encode, PURPOSE_CODES } from "./statement.ts";
import { signedFrame, signedInWorld, utf8 } from "./testing/bgharness.ts";

/** The harness account, as far as these tests use it. */
type Acct = { seed: Uint8Array; userId: string; instanceId: string; personalVaultId: string; genesisFrame: () => Uint8Array };

/** From now on the server serves [acct]'s honest version-2 genesis (the template before version 3), and no step. */
function serveV2WithoutAStep(acct: Acct): void {
  const own = ownKeysFromSeed(acct.seed);
  const st =
    `{"v":2,"purpose":"account-genesis","userId":"${acct.userId}","identityKey":"${b64Encode(own.identityPub)}",` +
    `"instanceId":"${acct.instanceId}","personalVaultId":"${acct.personalVaultId}","createdAt":1700000000000}`;
  const genesis = signedFrame(PURPOSE_CODES["account-genesis"], nacl.sign.keyPair.fromSeed(acct.seed), utf8(st));
  acct.genesisFrame = () => genesis;
}

/*
 * PROVES: a sign-in whose session has the operator role is answered `operator_account`.
 * RED TODAY: no. Green at base, guard: the role is read before anything of the account is opened.
 * GREEN WITH: the change, which keeps it.
 */
test("version 2, no step: a sign-in with the operator role is the operator refusal", async () => {
  const { acct, w } = await signedInWorld({ signIn: false, account: { operator: true }, setup: ({ acct }) => serveV2WithoutAStep(acct) });
  const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
  assert.deepEqual(r, { ok: false, code: "operator_account" });
});

/*
 * PROVES: a sign-in whose newest verified card names the account the operator, the role still member, is answered
 * `operator_account`.
 * RED TODAY: no. Green at base, guard: the card is read before anything of the account is opened.
 * GREEN WITH: the change, which keeps it.
 */
test("version 2, no step: a sign-in the newest card names the operator is the operator refusal", async () => {
  const { acct, w } = await signedInWorld({
    signIn: false,
    setup: ({ chain, acct }) => {
      serveV2WithoutAStep(acct);
      chain.add({ operator: acct.userId });
    },
  });
  assert.equal(acct.role, "member", "the fixture: the server's role field has not caught up");
  const r = await w.popup({ type: "unlock", email: acct.email, password: acct.password });
  assert.deepEqual(r, { ok: false, code: "operator_account" });
});

/*
 * PROVES: a quick unlock after a handover that names the account the operator, the server then serving its version-2
 * genesis with no step, is answered `operator_account`, and the locked popup keeps the operator notice.
 * RED TODAY: no. Green at base, guard.
 * GREEN WITH: the change, which keeps it.
 */
test("version 2, no step: a quick unlock after a handover is the operator refusal", async () => {
  const { chain, acct, w } = await signedInWorld();
  const en = await w.popup({ type: "enrollQuickUnlock", pin: "Tq7#kw2pZ" });
  assert.equal(en.ok, true, `the fixture: enrol: ${JSON.stringify(en)}`);
  await w.popup({ type: "lock" });
  serveV2WithoutAStep(acct);
  chain.add({ operator: acct.userId });
  const r = await w.popup({ type: "unlockWithPin", pin: "Tq7#kw2pZ" });
  assert.deepEqual(r, { ok: false, code: "operator_account" });
  assert.deepEqual((await w.popup({ type: "status" })).lockNotice, { kind: "operator" });
});

/*
 * PROVES: a handover while signed in that names the account the operator, the server then serving its version-2
 * genesis with no step, signs it out at the next card refresh with the operator notice.
 * RED TODAY: no. Green at base, guard.
 * GREEN WITH: the change, which keeps it.
 */
test("version 2, no step: a handover while signed in signs out with the operator notice", async () => {
  const { chain, acct, w } = await signedInWorld();
  serveV2WithoutAStep(acct);
  chain.add({ operator: acct.userId });
  await w.alarm("resync");
  const st = await w.popup({ type: "status" });
  assert.equal(st.unlocked, false, "the fixture: signed out at the card refresh");
  assert.deepEqual(st.lockNotice, { kind: "operator" });
});

/*
 * PROVES: the popup shows the operator line for every one of these answers: `operator_account` from the password and
 * the quick unlock, and the locked popup's operator notice.
 * RED TODAY: no. Green at base, guard.
 * GREEN WITH: the change, which keeps it.
 */
test("the operator refusal is shown as the operator line", () => {
  assert.equal(unlockErrorCopy("operator_account"), OPERATOR_NOT_IN_EXTENSION);
  assert.equal(pinUnlockErrorCopy("operator_account"), OPERATOR_NOT_IN_EXTENSION);
  const popup = readFileSync(new URL("./popup.ts", import.meta.url), "utf8");
  assert.match(popup, /lockNotice\?\.kind === "operator"\) showMsg\("err", unlockErrorCopy\("operator_account"\)\)/);
});
