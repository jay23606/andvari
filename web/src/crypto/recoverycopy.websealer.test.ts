import { beforeAll, describe, expect, it } from "vitest";
import * as S from "../vault/pqmirror.seam.testkit";
import * as H from "./pqseam.testkit";
import { readVector, withCoefficient } from "./pqrows.testkit";
import { type SodiumSpy, withSpy } from "./pqspy.testkit";
import { boxKeypairFromSeed, randomBytes, signKeypairFromSeed } from "./provider";
import * as R from "./recoverycopy.seam.testkit";
import { initSodium, sodium } from "./sodium";

/**
 * The web's own sealer of a recovery copy (the one its registration, its operator posture and its re-seal after a signed
 * rotation call), the same rules as core's copy sealer; the vector rows of the copies are graded by the recovery-copy
 * vector test beside its seam:
 *
 * - the copy is the hybrid seal under purpose `recovery-copy` to the recovery X25519 key AND the recovery ML-KEM key the
 *   verified fingerprint covers, at exactly the size the sizes file gives for the address, with one encapsulation and
 *   no X25519-only seal; it opens with both halves of the sheet, under no other purpose, with neither wrong half;
 * - a key the fingerprint does not cover (another ML-KEM key, another X25519 key, the one-key form of the fingerprint)
 *   and a key FIPS 203 refuses are never sealed to: nothing is encapsulated, encrypted or sealed;
 * - a copy in the X25519-only form is `old_seal` at the web's opener with no key used, even a working one.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const USER = "11111111-1111-4111-8111-111111111111";
const EMAIL = "bea@example.com";
const NOW = 1_763_164_800_000;

interface Sheet {
  readonly box: { publicKey: Uint8Array; privateKey: Uint8Array };
  readonly kem: R.KemPairBytes;
  readonly fp: string;
}

async function sheet(): Promise<Sheet> {
  const seed = randomBytes(32);
  const box = boxKeypairFromSeed(seed);
  const kem = await R.recoveryKemOf(seed);
  return { box, kem, fp: R.recoveryFpOf(box.publicKey, kem.ek) };
}

let one: Sheet;
let two: Sheet;
const identitySeed = new Uint8Array(32);

beforeAll(async () => {
  await initSodium();
  one = await sheet();
  two = await sheet();
  identitySeed.set(randomBytes(32));
});

function inputs(s: Sheet, over: Partial<S.CopyInputs> = {}): S.CopyInputs {
  return {
    recoveryPub: s.box.publicKey, recoveryEk: s.kem.ek, verifiedRecoveryFp: s.fp, userId: USER, emailNorm: EMAIL,
    identityPub: boxKeypairFromSeed(identitySeed).publicKey, signer: signKeypairFromSeed(identitySeed), uvk: randomBytes(32), issuedAt: NOW, ...over,
  };
}

const encapsOf = (spy: SodiumSpy): number => spy.engineCallNames.filter((n) => /_enc(_deterministic)?$/.test(n)).length;

/** The stored size of a copy for an address of [octets] octets: the sizes file's size without it, plus E. */
function copyBytes(octets: number): number {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const sizes = readVector("hybrid-sizes.json") as any;
  const copy = sizes.purposes.find((p: { purpose: string }) => p.purpose === "recovery-copy");
  return copy.bytesWithoutAddress + Math.ceil((4 * octets) / 3);
}

async function refusedWithNothingSealed(i: S.CopyInputs, allowed: ReadonlyArray<"NOT_COVERED" | "EK_INPUT">, why: string): Promise<void> {
  await withSpy("real", async (spy) => {
    const out = await S.sealCopy(i);
    expect(out.kind, why).toBe("refused");
    if (out.kind === "refused") expect(allowed, `${why}: ${out.refusal}`).toContain(out.refusal);
    expect(encapsOf(spy), `${why}: nothing encapsulated`).toBe(0);
    expect(spy.aeadEncrypts, `${why}: nothing encrypted`).toBe(0);
    expect(spy.sealTos, `${why}: no X25519-only seal in its place`).toBe(0);
  });
}

describe("the web's recovery-copy sealer", () => {
  it("theWebsCopyIsTheHybridSealUnderItsPurposeToBothCoveredKeys_atExactlyItsSize_control", async () => {
    const i = inputs(one);
    let blob: Uint8Array = new Uint8Array(0);
    await withSpy("real", async (spy) => {
      const out = await S.sealCopy(i);
      expect(out.kind, "sealed").toBe("sealed");
      if (out.kind === "sealed") blob = out.blob;
      expect(encapsOf(spy), "one encapsulation").toBe(1);
      expect(spy.sealTos, "no X25519-only seal").toBe(0);
    });
    expect(blob[0], "the hybrid seal").toBe(0x02);
    expect(blob.length, "the size the sizes file gives for the address").toBe(copyBytes(new TextEncoder().encode(EMAIL).length));
    const opened = await H.open("recovery-copy", one.box.privateKey, one.box.publicKey, one.kem.dk, one.kem.ek, blob);
    expect(opened.kind, "opens with both halves of the sheet").toBe("opened");
    if (opened.kind === "opened") expect(new TextDecoder().decode(opened.plaintext).includes(USER), "the statement names the account").toBe(true);
    for (const other of ["grant", "recovery-answer", "device-link-outer"]) {
      const r = await H.open(other, one.box.privateKey, one.box.publicKey, one.kem.dk, one.kem.ek, blob);
      expect(r.kind === "refused" ? r.verdict : r.kind, `under ${other}`).toBe("UNOPENABLE");
    }
    const wrongKem = await H.open("recovery-copy", one.box.privateKey, one.box.publicKey, two.kem.dk, two.kem.ek, blob);
    expect(wrongKem.kind === "refused" ? wrongKem.verdict : wrongKem.kind, "another sheet's ML-KEM half").toBe("UNOPENABLE");
    const wrongBox = await H.open("recovery-copy", two.box.privateKey, two.box.publicKey, one.kem.dk, one.kem.ek, blob);
    expect(wrongBox.kind === "refused" ? wrongBox.verdict : wrongBox.kind, "another sheet's X25519 half").toBe("UNOPENABLE");
  });

  it("aKeyTheVerifiedFingerprintDoesNotCover_isNeverSealedTo", async () => {
    await refusedWithNothingSealed(inputs(one, { recoveryEk: two.kem.ek }), ["NOT_COVERED"], "another ML-KEM key than the fingerprint covers");
    await refusedWithNothingSealed(inputs(one, { recoveryPub: two.box.publicKey }), ["NOT_COVERED"], "another X25519 key than the fingerprint covers");
    const oneKeyForm = Buffer.from(sodium().crypto_hash_sha256(one.box.publicKey)).toString("hex");
    expect(oneKeyForm, "the one-key form is not the fingerprint over both").not.toBe(one.fp);
    await refusedWithNothingSealed(inputs(one, { verifiedRecoveryFp: oneKeyForm }), ["NOT_COVERED"], "the fingerprint in its one-key form");
  });

  it("aKemKeyFips203Refuses_isNotSealedTo_evenUnderItsOwnFingerprint", async () => {
    const bad = withCoefficient(one.kem.ek, 0, 3329);
    let fp: string | null = null;
    try {
      fp = R.recoveryFpOf(one.box.publicKey, bad);
    } catch (e) {
      // The fingerprint itself may refuse such a key; then no fingerprint can cover it, which is the rule.
      expect(e, "the fingerprint's refusal").toBeInstanceOf(Error);
    }
    if (fp !== null) await refusedWithNothingSealed(inputs(one, { recoveryEk: bad, verifiedRecoveryFp: fp }), ["EK_INPUT", "NOT_COVERED"], "a coefficient of 3,329");
  });

  it("aCopyInTheOldFormIsOldSealAtTheWebsOpener_withNoKeyUsed_evenAWorkingOne", async () => {
    // The opener's checks before the seal come first (the identity file is required, the anchor must match), so the
    // call carries an account's real ones from the copies' vector file, as that file's grader does: the old form is
    // then the only thing wrong with it.
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const acc = ((readVector(R.VECTOR_FILE) as any).accounts as any[])[0];
    const identity = { encryptedIdentitySeedB64: acc.encryptedIdentitySeedB64, identityPubB64: acc.identityPubB64, genesisB64: acc.genesisB64 };
    const payload = new TextEncoder().encode(`{"userId":"${acc.userId}"}`);
    const old = Uint8Array.of(0x01, ...sodium().crypto_box_seal(payload, one.box.publicKey));
    const back = sodium().crypto_box_seal_open(old.subarray(1), one.box.publicKey, one.box.privateKey);
    expect(new TextDecoder().decode(back), "control: a working old seal").toBe(new TextDecoder().decode(payload));
    await withSpy("real", async (spy) => {
      const got = await R.openCopy(one.box, one.kem, old, acc.userId, acc.accountId.slice(0, 32), identity);
      expect(got).toEqual({ kind: "refused", code: "old_seal" });
      expect(spy.sealOpens + spy.engineCalls + spy.x25519Calls + spy.aeadDecrypts, "no key used").toBe(0);
    });
  });
});
