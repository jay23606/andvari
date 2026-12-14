import { beforeAll, describe, expect, it } from "vitest";
import type { RecoveryVerifyResponse } from "../api/types";
import { toB64 } from "../crypto/bytes";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { signedEnroll } from "../testing/signedaccount.testkit";
import { Account, OldSignInRoadClosedError } from "./account";

/**
 * design §F.3, Account.recover and Account.enroll of the old sign-in form. Both are closed: their
 * bodies carry a key of the old sign-in form, so each refuses before anything is opened, derived or sent, and recover
 * zeroes the kit secret it was handed. The live kit recovery is vault/kitflow.ts (kitflow.test.ts); the live
 * registration is vault/registration.ts. The account here is made on the live road (the signed test account).
 */
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 }; // minimum-cost — this tests the flow, not the KDF
const OLD_PW = "the old master password";
const NEW_PW = "a brand new master password";

/** A test account made on the live road, reshaped into what the verify endpoint would return. */
async function enrolled(): Promise<{ verify: RecoveryVerifyResponse; recoverySecret: Uint8Array }> {
  const { request, recoverySecret } = await signedEnroll({ email: "u@example.com", displayName: "u", password: OLD_PW, kdfParams: KDF });
  const verify: RecoveryVerifyResponse = {
    userId: request.userId,
    recoveryTicket: "ticket-abc",
    recoveryWrappedUvk: request.memberRecovery.recoveryWrappedUvk,
    encryptedIdentitySeed: request.encryptedIdentitySeed,
    identityPub: request.identityPub,
  };
  return { verify, recoverySecret };
}

const zero = (b: Uint8Array) => b.length > 0 && b.every((x) => x === 0);

describe("Account.recover", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the old enrolment refuses before anything is made: no register body of the old form is ever built", async () => {
    const err = await Account.enroll({ inviteToken: "t", email: "u@example.com", displayName: "u", password: OLD_PW, kdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
  });

  it("the old recovery refuses before anything is opened or derived, and zeroes the kit secret it was handed", async () => {
    const { verify, recoverySecret } = await enrolled();
    expect(zero(recoverySecret)).toBe(false);
    const err = await Account.recover({ recoverySecret, verify, newPassword: NEW_PW, newKdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
    expect(zero(recoverySecret)).toBe(true);
  });

  it("a substituted identityPub meets the same refusal: nothing is opened, so no identity check is reached", async () => {
    const { verify, recoverySecret } = await enrolled();
    // A compromised server swaps in a valid 32-byte curve25519 key IT controls.
    const tampered: RecoveryVerifyResponse = { ...verify, identityPub: toB64(boxKeypairFromSeed(randomBytes(32)).publicKey) };
    const err = await Account.recover({ recoverySecret, verify: tampered, newPassword: NEW_PW, newKdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
    expect(zero(recoverySecret)).toBe(true);
  });

  it("a wrong recovery secret meets the same refusal, and is zeroed too", async () => {
    const { verify } = await enrolled();
    const wrong = randomBytes(32);
    const err = await Account.recover({ recoverySecret: wrong, verify, newPassword: NEW_PW, newKdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
    expect(zero(wrong)).toBe(true);
  });
});
