import { adIdkey } from "./ad";
import { copyOfBytes, ctEquals, fromB64, toB64, toHexLower, utf8 } from "./bytes";
import { requireJsonSafe } from "./canonicaljson";
import { openKey } from "./envelope";
import { matchesShort } from "./fingerprint";
import { allZero, requireKey } from "./keyfloor";
import { boxKeypairFromSeed, ed25519PkToCurve25519, type KeyPairBytes, sha256 } from "./provider";
import { SealedAlgorithmUnknownError } from "./sealed";
import { HybridRecipientKeyRefusedError, HybridSeal, HybridUnopenableError, SealedOldFormError, x25519Usable } from "./hybridseal";
import { MlKemRefusedError } from "./mlkem";
import { recoveryEkPasses, recoveryFingerprintFromEkHash, recoveryFingerprintOrNull } from "./recoverykeys";
import { sha256Sync } from "./provider";
import { buildSignedStatement, claimEscrowVerifier, type EscrowUvkStatement, formatOf, SignedStatementError } from "./signedstatement";

// The anchored escrow verifier is module-private to signedstatement.ts; this escrow open path claims it
// once, here, so nothing else can (security review 2026-10, root cause A; core twin: `internal`).
const verifyEscrowStatement = claimEscrowVerifier();
import { CryptoError } from "./sodium";
import { anchorEkSha256 } from "./trust/genesis";
import { emailNorm } from "./trust/grammar";
import { IdentityF3 } from "./identityf3";

/** spec 04 §3 — sealed escrow payloads; mirrors core Escrow.kt. */
export const KEY_TYPE_UVK = "uvk";

/** The recovery keys a copy would be sealed to are not the two keys the verified fingerprint covers: nothing is sealed. */
export class RecoveryKeysNotCoveredError extends CryptoError {
  constructor() {
    super("the recovery keys do not match the verified fingerprint (full compare); refusing to seal a recovery copy");
    this.name = "RecoveryKeysNotCoveredError";
  }
}

export interface EscrowPayload {
  v: number;
  userId: string;
  keyType: string;
  key: string;
  sha256: string;
}

/**
 * Canonical bytes — string template guarantees key order and no whitespace.
 *
 * Audit F33: [userId] is SERVER-SUPPLIED (it arrives on the session response), so the template is
 * composed under the same precondition core's twin applies — see {@link requireJsonSafe} for what
 * a value that escapes its JSON string would buy an attacker here. `keyType` is ours, but it is
 * interpolated into the same template, so it is held to the same rule rather than trusted by
 * position.
 */
export async function canonicalPayload(userId: string, keyType: string, keyBytes: Uint8Array): Promise<Uint8Array> {
  requireJsonSafe(userId, "escrow userId");
  requireJsonSafe(keyType, "escrow keyType");
  const keyB64 = toB64(keyBytes);
  const shaB64 = toB64(await sha256(keyBytes));
  return utf8(`{"v":1,"userId":"${userId}","keyType":"${keyType}","key":"${keyB64}","sha256":"${shaB64}"}`);
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const ANCHOR_RE = /^[0-9a-f]{32,64}$/;
const FULL_FP_RE = /^[0-9a-f]{64}$/;

/**
 * The recovery copy every client seals (spec 04 §3). Twin of core `Escrow.sealUvkV3`: an `escrow-uvk` SignedStatement
 * (version 3) binding `userId`, the member's seed-derived identity key, the FULL recovery fingerprint, the UVK and
 * [emailNorm], the account's address, inside what the account's own key signs, so the offline tool can tell whose copy
 * it opened and compare it with the address the operator typed (§4 step 8). Signed with the joint key `signer` and
 * sealed under the hybrid seal, purpose `recovery-copy`, to `recoveryPub` and `recoveryEk`.
 *
 * REFUSES (core `Escrow.seal`'s order): the ML-KEM key's FIPS 203 checks, the X25519 key, then unless
 * `recoveryFingerprint(recoveryPub, recoveryEk) === verifiedRecoveryFp` IN FULL (64 lowercase hex); unless `signer`
 * maps to `identityPub`; and an address that is not its own `emailNorm` seals nothing (CryptoError). The older forms
 * (the v1 JSON copy and the v2 statement under the 0x01 seal) are sealed by no client and are gone from main, as in
 * core; tests that build one to show it is refused use `oldformcopy.testkit.ts`.
 *
 * `verifiedRecoveryFp` is always a value a HUMAN anchored, never one taken from a server response on its own: the
 * typed sheet, or the in-person QR's FULL `rfp`, accepted only after the
 * in-person code (`enrollCheckCode`). [emailNorm] is the address the account was registered with, ALREADY normal: the
 * `emailNorm` sent at registration, or the signed-in session's. Never one a server answer named on its own.
 */
export async function sealUvkV3(params: {
  recoveryPub: Uint8Array;
  /** The recovery ML-KEM-768 key (1,184 bytes); the fingerprint `verifiedRecoveryFp` covers it and `recoveryPub`. */
  recoveryEk: Uint8Array;
  verifiedRecoveryFp: string;
  userId: string;
  emailNorm: string;
  identityPub: Uint8Array;
  signer: KeyPairBytes;
  uvk: Uint8Array;
  issuedAt: number;
}): Promise<Uint8Array> {
  if (typeof params.emailNorm !== "string" || emailNorm(params.emailNorm) !== params.emailNorm) {
    throw new CryptoError("the account's address is not an emailNorm — refusing to seal a recovery copy that names it");
  }
  const { verifiedRecoveryFp, userId, identityPub, signer, uvk, issuedAt } = params;
  const recoveryPub = copyOfBytes(params.recoveryPub) ?? new Uint8Array(0);
  const ek = copyOfBytes(params.recoveryEk) ?? new Uint8Array(0);
  if (!recoveryEkPasses(ek)) throw new MlKemRefusedError();
  // Core's order: the X25519 key's checks (length, not a point of small order) before the fingerprint over both keys.
  if (!x25519Usable(recoveryPub)) throw new HybridRecipientKeyRefusedError();
  if (!FULL_FP_RE.test(verifiedRecoveryFp) || recoveryFingerprintFromEkHash(recoveryPub, sha256Sync(ek)) !== verifiedRecoveryFp) {
    throw new RecoveryKeysNotCoveredError();
  }
  if (uvk.length !== 32) throw new CryptoError("escrow uvk must be 32 bytes");
  requireKey(uvk); // rule 4: no wiped key is wrapped
  let mapped: Uint8Array;
  try {
    mapped = ed25519PkToCurve25519(signer.publicKey);
  } catch (e) {
    throw new CryptoError("escrow signer is not a usable Ed25519 key", { cause: e });
  }
  if (!ctEquals(mapped, identityPub)) throw new CryptoError("escrow signer does not map to the identity key it would name");
  const st: EscrowUvkStatement = { purpose: "escrow-uvk", userId, identityKey: identityPub, recoveryFp: verifiedRecoveryFp, issuedAt, key: uvk, email: params.emailNorm };
  const frame = buildSignedStatement(signer, st);
  try {
    return await HybridSeal.seal("recovery-copy", recoveryPub, ek, sha256Sync(ek), frame);
  } finally {
    frame.fill(0);
  }
}

/** The typed acknowledgment an admin gives for an UNANCHORED recovery. */
export const UNANCHORED_ACK = "I understand this recovery is UNANCHORED";

export type EscrowVerdict =
  | "bad_user_id"
  | "bad_anchor"
  | "unanchored_not_acknowledged"
  | "identity_check_required"
  | "identity_fp_mismatch"
  /** The copy's first byte names no algorithm this build opens, or it has none (spec 01 §6.7): a newer andvari's form. */
  | "needs_newer_andvari"
  /** The copy is the older 0x01 seal: decided by its id byte, never opened (spec 01 section 6.8). */
  | "old_seal"
  | "unopenable"
  | "unknown_format"
  | "bad_frame"
  | "non_canonical"
  | "bad_statement"
  | "user_mismatch"
  | "recovery_fp_mismatch"
  | "signer_not_pinned_key"
  | "bad_signature"
  | "identity_mismatch"
  | "identity_check_failed";

export class EscrowOpenError extends Error {
  constructor(readonly verdict: EscrowVerdict, detail: string) {
    super(`escrow refused: ${verdict} (${detail})`);
    this.name = "EscrowOpenError";
  }
}

/** The server-supplied identity file from the admin escrow download (design §2.5). */
export interface IdentityCheck {
  encryptedIdentitySeedB64: string;
  identityPubB64: string;
  /** The account's stored genesis (base64url frame), from which an anchored open takes the account's F3; null or absent: no F3. */
  genesisB64?: string | null;
}

/** A successfully opened escrow blob (twin of core `EscrowOpened`). `userId` is the caller's `expectedUserId`. */
export interface EscrowOpened {
  /** `v3` names the account's address ({@link email}); `v2` is the old form, which names none. */
  readonly format: "v3" | "v2";
  readonly userId: string;
  readonly uvk: Uint8Array;
  readonly identityKey: Uint8Array;
  readonly anchored: boolean;
  /** The account's `emailNorm` as the copy's own signed statement names it (v3), read only after the signature verified; null for the old forms. */
  readonly email: string | null;
}

const refuse = (verdict: EscrowVerdict, detail: string): never => {
  throw new EscrowOpenError(verdict, detail);
};

/**
 * Open a member's escrow blob, FAIL CLOSED — twin of core `Escrow.open` (spec 04 §4, design §2.2), graded
 * off spec/test-vectors/escrow-v2.json. The bare `openEscrow(pub, priv, sealed)` that adopted whatever
 * account the payload named is gone. `expectedUserId` is REQUIRED; `expectedIdentityFpPrefix` is >= 32
 * lowercase hex from a human, or null ONLY with `unanchoredAcknowledgment === UNANCHORED_ACK` (Q2);
 * `identityCheck` is REQUIRED. Same step order and verdicts as core: inputs → anchor (the identity is
 * vouched for out of band before the blob is read) → seal → format (only the signed statement is read) → anchored
 * verify + userId → identity-seed check (an all-zero key fails it).
 */
export async function openEscrow(params: {
  recoveryKeypair: KeyPairBytes;
  /** The sheet's ML-KEM-768 pair (`publicKey` = ek, `privateKey` = dk), from the same seed ({@link RecoveryKeys.kemFromSeed}). */
  recoveryKem: KeyPairBytes;
  sealed: Uint8Array;
  expectedUserId: string;
  expectedIdentityFpPrefix: string | null;
  identityCheck: IdentityCheck | null;
  unanchoredAcknowledgment?: string | null;
}): Promise<EscrowOpened> {
  // Each byte input is copied once on entry and only the copies are read: the bytes checked are the bytes opened.
  // The copy of the recovery private key is this call's own and is wiped when it returns or throws.
  const sealed = copyOfBytes(params.sealed) ?? new Uint8Array(0);
  const recoveryKeypair: KeyPairBytes = {
    publicKey: copyOfBytes(params.recoveryKeypair.publicKey) ?? new Uint8Array(0),
    privateKey: copyOfBytes(params.recoveryKeypair.privateKey) ?? new Uint8Array(0),
  };
  const recoveryKem: KeyPairBytes = {
    publicKey: copyOfBytes(params.recoveryKem?.publicKey) ?? new Uint8Array(0),
    privateKey: copyOfBytes(params.recoveryKem?.privateKey) ?? new Uint8Array(0),
  };
  try {
    return await openEscrowOwned({ ...params, sealed, recoveryKeypair, recoveryKem });
  } finally {
    recoveryKeypair.privateKey.fill(0);
    recoveryKem.privateKey.fill(0);
  }
}

/** {@link openEscrow} on inputs it owns. */
async function openEscrowOwned(params: {
  recoveryKeypair: KeyPairBytes;
  recoveryKem: KeyPairBytes;
  sealed: Uint8Array;
  expectedUserId: string;
  expectedIdentityFpPrefix: string | null;
  identityCheck: IdentityCheck | null;
  unanchoredAcknowledgment?: string | null;
}): Promise<EscrowOpened> {
  const { recoveryKeypair, recoveryKem, sealed, expectedUserId, expectedIdentityFpPrefix, identityCheck } = params;
  if (!UUID_RE.test(expectedUserId)) refuse("bad_user_id", "expectedUserId is not a lowercase uuid");
  const anchored = expectedIdentityFpPrefix != null;
  if (expectedIdentityFpPrefix != null && !ANCHOR_RE.test(expectedIdentityFpPrefix)) refuse("bad_anchor", "identity anchor must be 32..64 lowercase hex");
  // Spec 04 §4: the identity file is step 0's third input; the acknowledgment of unanchored mode is step 2's, after it.
  if (identityCheck == null) return refuse("identity_check_required", "recovery needs the identity file");
  if (expectedIdentityFpPrefix == null && params.unanchoredAcknowledgment !== UNANCHORED_ACK) {
    refuse("unanchored_not_acknowledged", "an unanchored recovery needs the typed acknowledgment");
  }
  let identityPub: Uint8Array | null = null;
  try {
    identityPub = fromB64(identityCheck.identityPubB64);
  } catch {
    identityPub = null;
  }
  if (identityPub == null || identityPub.length !== 32) return refuse("identity_check_failed", "identity file identityPub is not a 32-byte key");

  if (expectedIdentityFpPrefix != null) {
    // Spec 04 §4 step 2: the account's F3 from the anchored version-3 genesis; no F3 is a mismatch, before the seal.
    const anchorF3 = await accountF3Of(identityPub, identityCheck.genesisB64);
    if (anchorF3 === null || !toHexLower(anchorF3).startsWith(expectedIdentityFpPrefix)) {
      refuse("identity_fp_mismatch", "identity does not match the fingerprint you were given");
    }
  }

  // The seal (spec 04 section 4 step 2): its id byte first, before any key is used. 0x01 (the older seal) is never
  // opened; another id, or none, is a newer andvari's; then the hybrid seal's open with both halves of the sheet's keys.
  let plaintext: Uint8Array;
  try {
    plaintext = await HybridSeal.open("recovery-copy", recoveryKeypair.privateKey, recoveryKeypair.publicKey, recoveryKem.privateKey, recoveryKem.publicKey, sealed);
  } catch (e) {
    if (e instanceof SealedOldFormError) return refuse("old_seal", "sealed in an older form this andvari no longer opens");
    if (e instanceof SealedAlgorithmUnknownError) return refuse("needs_newer_andvari", "sealed with an algorithm this andvari does not open");
    if (e instanceof HybridUnopenableError) return refuse("unopenable", "not sealed to this recovery key");
    throw e;
  }
  const orgFp = recoveryFingerprintOrNull(recoveryKeypair.publicKey, recoveryKem.publicKey);
  if (orgFp === null) {
    plaintext.fill(0);
    return refuse("unopenable", "not sealed to this recovery key");
  }
  try {
    let format: "v3" | "v2";
    let uvk: Uint8Array;
    let email: string | null = null;
    const kind = formatOf(plaintext);
    if (kind === "v2-signed") {
      let st: EscrowUvkStatement;
      try {
        st = verifyEscrowStatement(plaintext, expectedUserId, identityPub, orgFp).statement as EscrowUvkStatement;
      } catch (e) {
        if (e instanceof SignedStatementError) return refuse(e.verdict, e.message);
        throw e;
      }
      // The signed address, when the statement is the version-3 form (spec 04 §3).
      email = st.email ?? null;
      format = email !== null ? "v3" : "v2";
      uvk = st.key;
    } else {
      // Nothing a hybrid seal holds is the pre-signed form: only the signed statement is read (core twin).
      return refuse("unknown_format", "unknown backstop key format");
    }

    try {
      // A copy that holds an all-zero key holds no account's key: the identity check's own verdict, nothing opened under it (core twin).
      if (allZero(uvk)) refuse("identity_check_failed", "the copy holds an all-zero key, not this account's");
      let derived: Uint8Array;
      try {
        const seed = openKey(uvk, fromB64(identityCheck.encryptedIdentitySeedB64), adIdkey(expectedUserId), "the identity seed");
        try {
          const kp = boxKeypairFromSeed(seed);
          kp.privateKey.fill(0);
          derived = kp.publicKey;
        } finally {
          seed.fill(0);
        }
      } catch {
        return refuse("identity_check_failed", "the escrowed key does not open this account's identity");
      }
      if (!ctEquals(derived, identityPub)) refuse("identity_check_failed", "the escrowed key does not open this account's identity");
      return Object.freeze({ format, userId: expectedUserId, uvk: uvk.slice(), identityKey: identityPub.slice(), anchored, email });
    } finally {
      uvk.fill(0);
    }
  } finally {
    plaintext.fill(0);
  }
}

/** The account's F3 from [identityPub] and the `kemKey` of its stored genesis [genesisB64] (empty place), or null. */
async function accountF3Of(identityPub: Uint8Array, genesisB64: string | null | undefined): Promise<Uint8Array | null> {
  const ekSha256 = anchorEkSha256(genesisB64, identityPub);
  if (ekSha256 === null) return null;
  const f3 = await IdentityF3.fromEkHash(identityPub, ekSha256, EMPTY_PQ_PLACE);
  return f3.kind === "value" ? f3.f3 : null;
}

const EMPTY_PQ_PLACE = Uint8Array.of(0, 0, 0);

/**
 * The OLD one-key form: the SHA-256 of a single X25519 key, 64 lowercase hex (core `Escrow.fingerprint`). It is NOT
 * the recovery fingerprint: that covers both parts of the recovery key (`recoveryFingerprint` in `recoverykeys.ts`).
 * Kept only for tests and the old-form copies they build to show a client refuses them. No recovery caller may use it.
 */
export async function fingerprint(publicKey: Uint8Array): Promise<string> {
  return toHexLower(await sha256(publicKey));
}

/**
 * The OLD one-key form's 16-hex (64-bit) short id ({@link fingerprint}), kept ONLY because `seal.json` pins it. It is
 * not the recovery fingerprint's short form, and nothing compares or displays it: the admin sheet-confirm and the
 * in-person-QR `rfp` are full 64-hex compares (`matchesFull`). No recovery caller may use it.
 */
export async function shortFingerprint(publicKey: Uint8Array): Promise<string> {
  return (await fingerprint(publicKey)).slice(0, 16);
}

/**
 * spec 04 §2(3): at enrollment the user must TYPE the first 32 hex chars (128 bits) of the org
 * recovery fingerprint from the PRINTED sheet (the UI deliberately does not display them first).
 * Separators/whitespace/case tolerated; exactly 32 hex chars required. One shared helper
 * ({@link matchesShort}) backs both the recovery (here) and identity short forms.
 */
export function shortFormMatches(entry: string, fullFingerprintHex: string): boolean {
  return matchesShort(entry, fullFingerprintHex);
}
