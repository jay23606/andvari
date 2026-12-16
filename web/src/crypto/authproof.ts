import { concat, fromUtf8, toB64, utf8 } from "./bytes";
import { sha256Sync, signDetached, signVerifyDetached, type KeyPairBytes } from "./provider";
import { CryptoError } from "./sodium";
import { isOrigin } from "./trust/grammar";

/**
 * The sign-in proof of spec 03 §2.1, the signing side (only the server verifies). Twin of core AuthProof.kt.
 *
 * `M = "andvari/v2|auth-proof" 0x00 purpose 0x00 origin 0x00 subject 0x00 || nonce (32) || SHA-256(body) (32)`, signed
 * with Ed25519 by the sign-in key (keys.ts authSignKeypair) or, for the two kit purposes, the kit key
 * (member-recovery.ts recoverySignKeypair). The proof travels only in the {@link PROOF_HEADER} header as
 * `<b64url(nonce), 43>.<b64url(signature), 86>`. The body is the exact bytes sent: serialise once, sign those bytes,
 * send those bytes.
 */
export const PROOF_HEADER = "X-Andvari-Proof";
/**
 * The header in which every request on a proof names the origin its proof was signed for, the exact `origin` string of
 * `M` (spec 03 section 2.1, "The named origin"; core AuthProof's origin header). A server that moved answers a proof naming
 * another origin than its own with its one moved answer, which counts nothing.
 */
export const ORIGIN_HEADER = "X-Andvari-Origin";
export const PROOF_LABEL = "andvari/v2|auth-proof";
export const NONCE_BYTES = 32;

/** Row 10. */
export const LOGIN = "login";
/** Row 32, signed by the kit key. */
export const RECOVERY_VERIFY = "recovery-verify";
/** Row 33, signed by the kit key. */
export const RECOVERY_COMMIT = "recovery-commit";

/** The prefix of a sign-in key as the SERVER stores it (spec 01 §3). A client never sends it: the wire carries the plain 43 characters. */
export const SIGNING_VERIFIER_PREFIX = "ed25519:v1:";

const PICKUP = "device-link-pickup|";
const REAUTH = "reauth|";
const PICKUP_TEMPLATE = "/api/v1/device-links/{linkId}/pickup";
const SELF_CHECK = utf8("andvari/v2|auth-sign self-check");

/** Row 66: `device-link-pickup|<linkId>`, the id in its canonical b64_16 form. */
export const pickupPurpose = (linkId: string): string => PICKUP + linkId;

/** A † route or row 14: `reauth|<METHOD>|<path>`. */
export const reauthPurpose = (method: string, path: string): string => `${REAUTH}${method}|${path}`;

/**
 * A route's path as both sides build a purpose from it: its [template] with each `{name}` replaced by [params]'s value
 * as it is sent. A placeholder left unfilled, or a value that is not one plain path segment, builds no path.
 */
export function routePath(template: string, params: Readonly<Record<string, string>>): string {
  let p = template;
  for (const [k, value] of Object.entries(params)) {
    if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new CryptoError("a proof path parameter is one plain segment");
    p = p.replace(`{${k}}`, value);
  }
  if (p.includes("{") || p.includes("}")) throw new CryptoError("a proof path names every parameter");
  return p;
}

/** The purpose a call on [template] signs for: the pickup's own form for a device-link pickup, else the reauth form. */
export function purposeOf(method: string, template: string, params: Readonly<Record<string, string>>): string {
  if (template === PICKUP_TEMPLATE) return pickupPurpose(params.linkId ?? "");
  return reauthPurpose(method, routePath(template, params));
}

const isProofText = (s: string): boolean => s.length > 0 && [...s].every((c) => c.charCodeAt(0) >= 1 && c.charCodeAt(0) <= 0x7e);

/**
 * The message M, exactly as spec 03 §2.1 lays it out. Throws (nothing to sign) when [nonce] is not 32 bytes, a text
 * part is not ASCII without NUL, or [origin] is not a canonical origin: a proof for any other origin string would be
 * refused by the server, so none is made.
 */
export function proofMessage(purpose: string, origin: string, subject: string, nonce: Uint8Array, body: Uint8Array): Uint8Array {
  if (nonce.length !== NONCE_BYTES) throw new CryptoError("a proof nonce is 32 bytes");
  if (!isOrigin(origin)) throw new CryptoError("a proof is signed only for a canonical origin");
  const parts = [PROOF_LABEL, purpose, origin, subject];
  if (!parts.every(isProofText)) throw new CryptoError("a proof part is ASCII without NUL");
  const zero = new Uint8Array([0]);
  return concat(...parts.flatMap((p) => [utf8(p), zero]), nonce, sha256Sync(body));
}

/** The parts of a message M, or null when [m] is not one. Read by tests that rebuild a message from its parts. */
export function messageParts(m: Uint8Array): { purpose: string; origin: string; subject: string; nonce: Uint8Array; bodyHash: Uint8Array } | null {
  const texts: string[] = [];
  let at = 0;
  for (let i = 0; i < 4; i++) {
    const end = m.indexOf(0, at);
    if (end < 0) return null;
    texts.push(fromUtf8(m.slice(at, end)));
    at = end + 1;
  }
  if (texts[0] !== PROOF_LABEL || m.length - at !== NONCE_BYTES + 32) return null;
  return { purpose: texts[1]!, origin: texts[2]!, subject: texts[3]!, nonce: m.slice(at, at + NONCE_BYTES), bodyHash: m.slice(at + NONCE_BYTES) };
}

/** The header value for [nonce] and [signature]. */
export function proofHeader(nonce: Uint8Array, signature: Uint8Array): string {
  if (nonce.length !== NONCE_BYTES || signature.length !== 64) throw new CryptoError("a proof is a 32-byte nonce and a 64-byte signature");
  return `${toB64(nonce)}.${toB64(signature)}`;
}

/** Signs M with [signSecret] (64 bytes, libsodium's layout) and answers the header value. The secret is the caller's to zero. */
export function signProof(signSecret: Uint8Array, purpose: string, origin: string, subject: string, nonce: Uint8Array, body: Uint8Array): string {
  return proofHeader(nonce, signDetached(signSecret, proofMessage(purpose, origin, subject, nonce, body)));
}

/**
 * The local self-check of spec 01 §2: before a request that stores a new public key, the new secret signs a fixed local
 * message and this engine verifies it; false stops the request before anything is sent.
 */
export function selfCheck(keys: KeyPairBytes): boolean {
  try {
    return signVerifyDetached(keys.publicKey, signDetached(keys.privateKey, SELF_CHECK), SELF_CHECK);
  } catch {
    return false;
  }
}

/** A sign-in key in the server's stored form, `ed25519:v1:` and its 43 characters (spec 01 §3); for stand-in servers in tests. */
export function signingVerifier(publicKey: Uint8Array): string {
  if (publicKey.length !== 32) throw new CryptoError("a sign-in public key is 32 bytes");
  return SIGNING_VERIFIER_PREFIX + toB64(publicKey);
}
