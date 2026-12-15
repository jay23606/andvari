/*
 * THE RECOVERY COPIES' TEST SEAM (web): the ONE file of the web vault's tests that names an API of the recovery copies
 * sealed with the hybrid seal before it exists (spec 04 sections 1, 3 and 7; spec 01 section 6.8).
 *
 * Every name marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder (or the module an import comes from) with the real call and changes nothing else, in this file or any
 * other. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for a written
 * security review, not an edit. Entries marked EXISTS TODAY name an API that exists at the commit these tests were
 * written against.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Each verdict comes from exactly ONE product error type or refusal. Nothing here catches `Error` or anything general
 *   besides the one named type: an unexpected throw must reach the test and fail it.
 * - Nothing here retries, re-shapes, trims or copies a copy, a key or a purpose before it reaches the product.
 * - Nothing here compares a copy, a key, a fingerprint or a code: those checks are what the tests test.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
import { EscrowOpenError, openEscrow, type IdentityCheck } from "./escrow"; // EXISTS TODAY (the module and the error)
import type { KeyPairBytes } from "./provider"; // EXISTS TODAY
// PLACEHOLDER: the module of the recovery key set (the ML-KEM half and the fingerprint over both keys).
import { RecoveryKeys, recoveryFingerprint } from "./recoverykeys";
// PLACEHOLDER: the version-4 answer opener and the request code over both request keys.
import { openAssistedRecoveryV4, requestCode, type AssistedRequestV4 } from "./trust/recovery";
import type { ServedIdentity } from "./trust/recovery"; // EXISTS TODAY
import { recoveryKeyMatches } from "./trust/instancecard"; // EXISTS TODAY (one key today; both after the change)

/** The file of the cross-implementation vectors, under spec/test-vectors. */
export const VECTOR_FILE = "recovery-hybrid.json";

export interface KemPairBytes {
  readonly ek: Uint8Array;
  readonly dk: Uint8Array;
}

/** PLACEHOLDER: the sheet's ML-KEM pair, KeyGen_internal over HKDF(seed, "andvari/v2|recovery-mlkem768", 64). */
export const recoveryKemOf = async (seed: Uint8Array): Promise<KemPairBytes> => {
  const kp = await RecoveryKeys.kemFromSeed(seed);
  return { ek: kp.publicKey, dk: kp.privateKey };
};

/** PLACEHOLDER: the recovery fingerprint over both keys, lowercase hex. */
export const recoveryFpOf = (pub: Uint8Array, ek: Uint8Array): string => recoveryFingerprint(pub, ek);

/** PLACEHOLDER: the request code over both request keys (24 lowercase hex characters). */
export const requestCodeOf = (rPub: Uint8Array, rKem: Uint8Array): string => requestCode(rPub, rKem);

export type CopyOpen = { kind: "opened"; uvk: Uint8Array } | { kind: "refused"; code: string };

/**
 * PLACEHOLDER: the product's one opener of a recovery copy with both halves of the sheet. Its verdict is the
 * `EscrowOpenError` verdict, unchanged.
 */
export async function openCopy(
  box: KeyPairBytes, kem: KemPairBytes, sealed: Uint8Array, userId: string, idPrefix: string | null, identity: IdentityCheck | null,
): Promise<CopyOpen> {
  try {
    const o = await openEscrow({ recoveryKeypair: box, recoveryKem: { publicKey: kem.ek, privateKey: kem.dk }, sealed, expectedUserId: userId, expectedIdentityFpPrefix: idPrefix, identityCheck: identity });
    return { kind: "opened", uvk: o.uvk };
  } catch (e) {
    if (e instanceof EscrowOpenError) return { kind: "refused", code: e.verdict };
    throw e;
  }
}

export type AnswerOpen = { kind: "opened"; uvk: Uint8Array } | { kind: "refused"; code: string };

/**
 * PLACEHOLDER: the device's opener of a version-4 answer: the request's two keys, the sealed part (without its id),
 * the pinned recovery fingerprint and the SHA-256 of the recovery ML-KEM key it covers (doubt in the README: how the
 * device learns the latter). A refusal is the opener's own code, unchanged.
 */
export async function openAnswer(
  request: AssistedRequestV4, tokenVersion: string, typedEmail: string, sealedPart: Uint8Array, pinnedFp: string,
  servedRecoveryEkSha256: Uint8Array, served: ServedIdentity,
): Promise<AnswerOpen> {
  const r = await openAssistedRecoveryV4(request, tokenVersion, typedEmail, sealedPart, pinnedFp, servedRecoveryEkSha256, served);
  return r.ok ? { kind: "opened", uvk: r.value.uvk } : { kind: "refused", code: r.verdict };
}

/** PLACEHOLDER: the request as the device holds it, both key pairs. */
export const requestOf = (instanceId: string, userId: string | null, requestId: string, rPub: Uint8Array, rSec: Uint8Array, rKem: KemPairBytes): AssistedRequestV4 =>
  ({ instanceId, userId, requestId, rPub, rSec, rKem: rKem.ek, rKemSecret: rKem.dk });

/**
 * PLACEHOLDER: the card's condition on a served recovery key: true only when the card's `recoveryFp` is the fingerprint over
 * both served keys, the X25519 key and the ML-KEM key (spec 04 section 1), compared at full length; false for `none`. NOW:
 * `recoveryKeyMatches(recoveryFp, recoveryPub)` hashes the X25519 key alone, so this line does not compile. MUST BECOME: the
 * product's check over both keys, the same function every web road that takes a served recovery key calls.
 */
export const cardRecoveryKeyMatches = (recoveryFp: string | null, recoveryPub: Uint8Array, recoveryEk: Uint8Array): boolean =>
  recoveryKeyMatches(recoveryFp, recoveryPub, recoveryEk);
