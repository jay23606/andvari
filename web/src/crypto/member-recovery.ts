import { adRecovery } from "./ad";
import { ctEquals, fromB64, toB64, utf8 } from "./bytes";
import { openKey, seal } from "./envelope";
import { hkdfSha256 } from "./hkdf";
import { allZero } from "./keyfloor";
import { selfCheck } from "./authproof";
import { type KeyPairBytes, randomBytes, signKeypairFromSeed } from "./provider";

/**
 * spec 04 §per-member / design 2026-07-12 §F.6 — the per-member SELF-SERVICE recovery piece.
 * One of three byte-parity twins (core MemberRecovery.kt, this, server), pinned to
 * spec/test-vectors/member-recovery.json. The MV3 extension has no recovery path and no twin.
 *
 * The symmetric counterpart to org escrow: the member holds ONE high-entropy secret at both
 * seal-time (enroll) and open-time (recovery), so there is no org PUBLIC key a hostile server
 * could substitute — spec 05 T10 does not apply and the enrollment fingerprint ceremony has
 * nothing to defend on this path. The worst a hostile server can do is serve a wrong/tampered
 * blob → the AEAD tag fails → recovery FAILS CLOSED (pure availability denial, accepted under T1).
 *
 *  - `recoverySecret` = 32 CSPRNG bytes ({@link randomBytes}) — 256-bit, matching the org seed. It
 *    is GENERATED, shown ONCE, then dropped; it is NEVER `Math.random` and NEVER derived from user
 *    input (the invariant the whole T8 posture rests on — §F.6).
 *  - HKDF-SHA-256 (empty-salt, the same construction as {@link wrapKey}/{@link authSignSeed} in keys.ts)
 *    SPLITS the secret into a wrap key and the kit's sign seed. The split severs them: what the server
 *    keeps and checks (the kit's public sign key `recoverySignPub`, and the proofs signed with its
 *    secret half) can never open the wrapped UVK, exactly like the sign-in key vs `wrapKey`.
 *  - The UVK is sealed under the wrap key in an AEAD Envelope bound to {@link adRecovery} (userId).
 *  - base64url of a CSPRNG is unbiased, so the printed/QR sheet needs NO rejection sampling and NO
 *    Argon2id on this path (128-bit generated entropy is already computationally unreachable).
 */
export const SECRET_BYTES = 32;
export const KEY_BYTES = 32;
const INFO_WRAP = utf8("andvari/v1/recovery-wrap");
const INFO_AUTH = utf8("andvari/v1/recovery-auth");
const EMPTY_SALT = new Uint8Array(0);

/** Whitespace the printed sheet may hard-wrap the phrase with. base64url's alphabet includes `-`
 *  and `_`, so only whitespace is a safe separator to drop (mirrors the core twin's " \t\n\r"). */
const WHITESPACE_RE = /[ \t\n\r]/g;

/** HKDF-SHA-256(recoverySecret, "andvari/v1/recovery-wrap", 32) — the KEK that wraps the UVK. */
export const recoveryWrapKey = (recoverySecret: Uint8Array): Promise<Uint8Array> =>
  hkdfSha256(recoverySecret, EMPTY_SALT, INFO_WRAP, KEY_BYTES);

/** HKDF-SHA-256(recoverySecret, "andvari/v1/recovery-auth", 32): no longer sent or stored anywhere
 *  (the kit proves itself with {@link recoverySignKeypair}); derived here only to be graded against
 *  spec/test-vectors/member-recovery.json. Severed from {@link recoveryWrapKey}, it opens nothing. */
export const recoveryAuthKey = (recoverySecret: Uint8Array): Promise<Uint8Array> =>
  hkdfSha256(recoverySecret, EMPTY_SALT, INFO_AUTH, KEY_BYTES);

const INFO_SIGN = utf8("andvari/v2|recovery-sign");

/** The kit's sign seed (spec 01 §2.1): HKDF-SHA-256(recoverySecret, "andvari/v2|recovery-sign", 32). Zero it after use. */
export const recoverySignSeed = (recoverySecret: Uint8Array): Promise<Uint8Array> =>
  hkdfSha256(recoverySecret, EMPTY_SALT, INFO_SIGN, KEY_BYTES);

/**
 * The kit's sign key (spec 01 §2.1): the Ed25519 keypair of {@link recoverySignSeed}. The server keeps only its public
 * key; the kit's proofs (`recovery-verify`, `recovery-commit`) are signed with it. The seed is zeroed here, the 64-byte
 * secret is the caller's to zero once the proof is signed.
 */
export async function recoverySignKeypair(recoverySecret: Uint8Array): Promise<KeyPairBytes> {
  const seed = await recoverySignSeed(recoverySecret);
  try {
    return signKeypairFromSeed(seed);
  } finally {
    seed.fill(0);
  }
}

/**
 * The kit's public sign key as the wire carries `recoverySignPub`, after the self-check of spec 01 §2: null when the
 * key does not verify its own signature, so a request that would store it is stopped before anything is sent. The
 * secret half is zeroed here.
 */
export async function checkedSignPubB64(recoverySecret: Uint8Array): Promise<string | null> {
  const kp = await recoverySignKeypair(recoverySecret);
  try {
    return selfCheck(kp) ? toB64(kp.publicKey) : null;
  } finally {
    kp.privateKey.fill(0);
  }
}

/** The generated piece: the raw [recoverySecret] to display ONCE, plus the wire field
 *  recoveryWrappedUvk (base64url). The register / self-setup request carries it beside the kit's
 *  public sign key (recoverySignPub, from the secret's own seed). Mirrors org escrow's split of
 *  "secret stays with the holder, ciphertext + a public key go to the server." */
export interface MemberRecoveryPiece {
  recoverySecret: Uint8Array;
  recoveryWrappedUvk: string;
}

/**
 * Generate a fresh recovery piece over [uvk]. The 256-bit [recoverySecret] is CSPRNG and NEVER user
 * input (§F.6); the caller shows it once (via {@link displayForm}) and drops it.
 */
export async function generate(userId: string, uvk: Uint8Array): Promise<MemberRecoveryPiece> {
  const recoverySecret = randomBytes(SECRET_BYTES);
  // The wrap key is wiped on every exit; the secret leaves only inside the piece, so any failure wipes it too.
  let wrapKey: Uint8Array | null = null;
  try {
    wrapKey = await recoveryWrapKey(recoverySecret);
    const recoveryWrappedUvk = toB64(seal(wrapKey, uvk, adRecovery(userId)));
    return { recoverySecret, recoveryWrappedUvk };
  } catch (e) {
    recoverySecret.fill(0);
    throw e;
  } finally {
    wrapKey?.fill(0);
  }
}

/**
 * Open the UVK from a `recoveryWrappedUvk` (recovery path). A wrong secret or a wrong/tampered blob
 * fails the AEAD tag → throws (fail-closed; availability denial only, T1). Returns the SAME UVK that
 * was sealed at enroll — never a regenerated one (the UVK is invariant, so both the org-escrow and
 * member-recovery blobs stay valid across a password reset).
 *
 * [beforeOpen]: required, called after the wrap key's derivation, immediately before the open, with nothing awaited
 * between: a throw from it opens nothing (the wrap key is wiped all the same) and is thrown on as it is.
 */
export async function openUvk(
  recoverySecret: Uint8Array,
  recoveryWrappedUvkB64: string,
  userId: string,
  beforeOpen: () => void,
): Promise<Uint8Array> {
  const wrapKey = await recoveryWrapKey(recoverySecret);
  try {
    beforeOpen();
    // Core Account.recover twin: a recovery copy that opens to zeros recovers nothing (DamagedKeyError, fail-closed).
    return openKey(wrapKey, fromB64(recoveryWrappedUvkB64), adRecovery(userId), "the recovery copy");
  } finally {
    // The wrap key is wiped whether the copy opens or not; the opened UVK is a key of its own.
    wrapKey.fill(0);
  }
}

/**
 * The printed/display encoding of [recoverySecret]: base64url of the raw random bytes — the exact
 * form the org recovery sheet renders, so the two sheets read identically. UI layers may visually
 * group it with SPACES for readability (base64url's `-`/`_` rule out any other separator);
 * {@link confirmMatches} and {@link parseSecret} tolerate that whitespace.
 */
export const displayForm = (recoverySecret: Uint8Array): string => toB64(recoverySecret);

/**
 * Decode a typed/scanned-back recovery phrase to its raw secret bytes, or null if malformed. TOTAL
 * (never throws) — it runs in UI layers. Strips hard-wrap whitespace, then base64url-decodes.
 */
export function parseSecret(typed: string): Uint8Array | null {
  try {
    // Spec 01 rule 4: a secret of zeros is no kit's (core MemberRecovery.parseSecret's twin).
    const s = fromB64(typed.replace(WHITESPACE_RE, ""));
    return allZero(s) ? null : s;
  } catch {
    return null;
  }
}

/**
 * CONFIRMATION ONLY (§F.6): does what the user typed back re-decode to the SAME secret we generated?
 * Constant-time compare over the raw bytes. This gates the un-skippable "I saved my phrase" step; it
 * is NEVER a KDF source — a mistype must fail the confirm, never silently mis-key the wrap/auth
 * derivation.
 */
export function confirmMatches(recoverySecret: Uint8Array, typedBackEncoded: string): boolean {
  const typed = parseSecret(typedBackEncoded);
  if (typed === null) return false;
  return ctEquals(recoverySecret, typed);
}
