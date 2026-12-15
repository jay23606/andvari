import { beforeAll, describe, expect, it } from "vitest";
import { toHexLower } from "../bytes";
import { boxKeypairFromSeed } from "../provider";
import * as R from "../recoverycopy.seam.testkit";
import { initSodium, sodium } from "../sodium";

/**
 * The instance card's recovery fingerprint covers both recovery keys: a served X25519 key with another ML-KEM key, another
 * X25519 key with the right ML-KEM key, the two in the other order, or the old one-key form of the fingerprint is never
 * taken as the card's key. Core's twin is the recovery copy client test's served-key case.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
describe("the card's recovery fingerprint, over both recovery keys", () => {
  let pub: Uint8Array;
  let otherPub: Uint8Array;
  let ek: Uint8Array;
  let otherEk: Uint8Array;
  beforeAll(async () => {
    await initSodium();
    pub = boxKeypairFromSeed(new Uint8Array(32).fill(7)).publicKey;
    otherPub = boxKeypairFromSeed(new Uint8Array(32).fill(9)).publicKey;
    ek = (await R.recoveryKemOf(new Uint8Array(32).fill(3))).ek;
    otherEk = (await R.recoveryKemOf(new Uint8Array(32).fill(5))).ek;
  });

  it("theRightTwoKeysMatch", () => {
    expect(R.cardRecoveryKeyMatches(R.recoveryFpOf(pub, ek), pub, ek)).toBe(true);
  });

  it("aSwappedKeyOfEitherKindDoesNotMatch", () => {
    const fp = R.recoveryFpOf(pub, ek);
    expect(R.cardRecoveryKeyMatches(fp, pub, otherEk), "another ML-KEM key").toBe(false);
    expect(R.cardRecoveryKeyMatches(fp, otherPub, ek), "another X25519 key").toBe(false);
    expect(R.cardRecoveryKeyMatches(fp, otherPub, otherEk), "both keys of another sheet").toBe(false);
  });

  it("theOldOneKeyFormAndNoneNeverMatch", () => {
    const oldForm = toHexLower(sodium().crypto_hash_sha256(pub));
    expect(R.cardRecoveryKeyMatches(oldForm, pub, ek), "the fingerprint of the X25519 key alone").toBe(false);
    expect(R.cardRecoveryKeyMatches(null, pub, ek), "none").toBe(false);
    expect(R.recoveryFpOf(pub, ek)).not.toBe(oldForm);
  });

  it("theFingerprintIsComparedAtFullLength", () => {
    const fp = R.recoveryFpOf(pub, ek);
    expect(R.cardRecoveryKeyMatches(fp.slice(0, 32), pub, ek), "a prefix").toBe(false);
    expect(R.cardRecoveryKeyMatches(fp.toUpperCase(), pub, ek), "upper case").toBe(false);
  });
});
