import { copyOfBytes, ctEquals, utf8 } from "./bytes";
import { hkdfSha256 } from "./hkdf";
import { allZero } from "./keyfloor";
import { MlKem768 } from "./mlkem";
import { aeadDecrypt, aeadEncrypt, randomBytes, sha256 } from "./provider";
import { SealedAlgorithmUnknownError } from "./sealed";
import { CryptoError, sodium } from "./sodium";

/**
 * The hybrid seal, algorithm id 0x02: X25519 + ML-KEM-768 (spec 01 §6.7, §6.8). A blob is
 * `0x02 ‖ eph (32) ‖ ct (1,088) ‖ XChaCha20-Poly1305(plaintext) with its 16-byte tag`; it stays closed while either
 * X25519 or ML-KEM-768 holds. Twin of core `crypto/HybridSeal`.
 *
 * - A seal goes only to keys its purpose's anchor covers: `ek` must hash to the SHA-256 the anchor names, and a key that
 *   does not, or no key, stops the seal. There is no fall-back to X25519 alone.
 * - Each seal makes its own ML-KEM message and its own ephemeral X25519 secret from the platform random source; no
 *   exported function takes either, because a pair used twice would give the same key and nonce twice.
 * - A reader reads the id first, before any key is used: 0x01 is `old_seal` and is never opened, any other id and an
 *   empty blob need a newer andvari, and every failure after the id is the one verdict `unopenable`.
 * - Seal and open copy each byte input once, on entry, after checking that it is a real `Uint8Array`, and read only the
 *   copies from then on: the key that is checked against its anchor is the key that is encapsulated to.
 * - Wiping: the JavaScript arrays this module holds (the ML-KEM and X25519 shared secrets, the HKDF input and output, the
 *   ephemeral secret, and the copies of the plaintext, `skX` and `dk`) are zeroed after use, on every path. Copies made
 *   elsewhere are out of reach: libsodium.js frees its WebAssembly heap copies without zeroing them, and WebCrypto copies
 *   the HKDF input when it signs it and keeps the derived key in its own key object.
 */

/** The closed table of purposes a hybrid seal is written for. */
export const HYBRID_PURPOSES = Object.freeze(["grant", "recovery-copy", "recovery-answer", "device-link-outer"] as const);

/** One purpose of the closed table. */
export type HybridPurpose = (typeof HYBRID_PURPOSES)[number];

/** The purpose `text` names exactly (no trimming, case folding or normalising), or null. */
export function parseHybridPurpose(text: string): HybridPurpose | null {
  for (const p of HYBRID_PURPOSES) if (p === text) return p;
  return null;
}

/** A purpose outside the closed table: nothing is sealed or opened under it, and no key is used. */
export class HybridPurposeRefusedError extends CryptoError {
  constructor() {
    super("not a purpose of the hybrid seal");
    this.name = "HybridPurposeRefusedError";
  }
}

/** The recipient's ML-KEM key is missing or does not hash to the SHA-256 its anchor covers: a security fault. */
export class HybridKeyNotAnchoredError extends CryptoError {
  constructor() {
    super("the recipient's ML-KEM key is not the one its anchor covers");
    this.name = "HybridKeyNotAnchoredError";
  }
}

/** The recipient's X25519 key is not one a seal may go to: the wrong length, or of small order. */
export class HybridRecipientKeyRefusedError extends CryptoError {
  constructor() {
    super("the recipient's X25519 key is refused");
    this.name = "HybridRecipientKeyRefusedError";
  }
}

/** The plaintext of a seal is not a real `Uint8Array` (a string, a number array, another typed array, a Proxy, none). */
export class HybridPlaintextRefusedError extends CryptoError {
  constructor() {
    super("the plaintext of a hybrid seal must be a Uint8Array");
    this.name = "HybridPlaintextRefusedError";
  }
}

/** A 0x01 blob for a hybrid purpose: kept as found and never opened (`old_seal`). */
export class SealedOldFormError extends CryptoError {
  readonly verdict = "old_seal" as const;
  constructor() {
    super("sealed in the X25519-only form, which is not opened for this purpose");
    this.name = "SealedOldFormError";
  }
}

/** The one verdict for every failure after the id: a damaged ciphertext and a damaged tag look the same. */
export class HybridUnopenableError extends CryptoError {
  readonly verdict = "unopenable" as const;
  constructor() {
    super("the hybrid seal does not open");
    this.name = "HybridUnopenableError";
  }
}

const ID = 0x02;
const OLD_ID = 0x01;
const X25519_BYTES = 32;
const ANCHOR_BYTES = 32;
const TAG_BYTES = 16;
const AT_EPH = 1;
const AT_CT = AT_EPH + X25519_BYTES;
const AT_AEAD = AT_CT + MlKem768.CT_BYTES;
const OVERHEAD = AT_AEAD + TAG_BYTES;
const MIN_BLOB_BYTES = OVERHEAD;
const INFO_LABEL = "andvari/v2|seal|x25519mlkem768";
const OKM_BYTES = 56;

function isPurpose(purpose: unknown): purpose is HybridPurpose {
  return typeof purpose === "string" && parseHybridPurpose(purpose) !== null;
}

function isBytes(x: unknown, length: number): x is Uint8Array {
  return x instanceof Uint8Array && x.length === length;
}

/** `label ‖ 0x00 ‖ ct ‖ eph ‖ SHA-256(ek) ‖ pkX ‖ purpose`: every part but the last has a fixed length. */
function infoOf(ct: Uint8Array, eph: Uint8Array, ekSha256: Uint8Array, pkX: Uint8Array, purpose: HybridPurpose): Uint8Array {
  const label = utf8(INFO_LABEL);
  const p = utf8(purpose);
  const out = new Uint8Array(label.length + 1 + ct.length + eph.length + ekSha256.length + pkX.length + p.length);
  let at = 0;
  for (const part of [label, new Uint8Array(1), ct, eph, ekSha256, pkX, p]) {
    out.set(part, at);
    at += part.length;
  }
  return out;
}

/** The associated data: the id and the purpose, so a blob moved to another id or purpose fails the tag. */
function adOf(purpose: HybridPurpose): Uint8Array {
  const p = utf8(purpose);
  const out = new Uint8Array(1 + p.length);
  out[0] = ID;
  out.set(p, 1);
  return out;
}

/** `ssK ‖ ssX`, the ML-KEM secret first, as the TLS hybrid group orders them. */
function ikmOf(ssK: Uint8Array, ssX: Uint8Array): Uint8Array {
  const ikm = new Uint8Array(ssK.length + ssX.length);
  ikm.set(ssK, 0);
  ikm.set(ssX, ssK.length);
  return ikm;
}

/** Curve25519's low-order points, the top bit of the last byte left out as X25519 leaves it out (RFC 7748 §5). */
const LOW_ORDER: readonly Uint8Array[] = [
  "0000000000000000000000000000000000000000000000000000000000000000",
  "0100000000000000000000000000000000000000000000000000000000000000",
  "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
  "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
  "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
  "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
  "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
].map((hex) => Uint8Array.from(hex.match(/../g)!, (b) => parseInt(b, 16)));

/**
 * True when `pub` is an X25519 key a seal may go to: 32 bytes and none of the low-order points, whose shared secret does
 * not depend on the other side's secret. Checked before anything is drawn or computed, as core does.
 */
export function x25519Usable(pub: Uint8Array): boolean {
  if (pub.length !== X25519_BYTES) return false;
  for (const point of LOW_ORDER) {
    let difference = 0;
    for (let i = 0; i < 31; i++) difference |= pub[i]! ^ point[i]!;
    difference |= (pub[31]! & 0x7f) ^ point[31]!;
    if (difference === 0) return false;
  }
  return true;
}

/** X25519 of `secret` and `pub`, or null when the library refuses it or the result is all zero (a key of small order). */
function x25519(secret: Uint8Array, pub: Uint8Array): Uint8Array | null {
  let ss: Uint8Array;
  try {
    ss = sodium().crypto_scalarmult(secret, pub);
  } catch {
    return null;
  }
  if (!isBytes(ss, X25519_BYTES) || allZero(ss)) {
    if (ss instanceof Uint8Array) ss.fill(0);
    return null;
  }
  return ss;
}

/**
 * Seal `plaintext` for `purpose` to the recipient's X25519 key `pkX` and ML-KEM key `ek`, where `anchorEkSha256` is
 * the SHA-256 of `ek` that the purpose's anchor covers. Throws {@link HybridPurposeRefusedError},
 * {@link HybridPlaintextRefusedError}, {@link HybridKeyNotAnchoredError}, `MlKemRefusedError` (an `ek` failing FIPS 203
 * §7.2, or an engine fault) or {@link HybridRecipientKeyRefusedError} (a wrong length or a low-order point, refused
 * before anything is drawn); nothing is sealed in any other form.
 */
async function seal(
  purpose: HybridPurpose, pkX: Uint8Array, ek: Uint8Array, anchorEkSha256: Uint8Array, plaintext: Uint8Array,
): Promise<Uint8Array> {
  if (!isPurpose(purpose)) throw new HybridPurposeRefusedError();
  // Every byte input is copied once, here, and only the copies are read from now on: a change to the caller's arrays
  // during an await below cannot send the ML-KEM half, the X25519 half or the info to another key.
  const key = copyOfBytes(ek);
  const anchor = copyOfBytes(anchorEkSha256);
  const recipient = copyOfBytes(pkX);
  const message = copyOfBytes(plaintext);
  let ssK: Uint8Array | null = null;
  let ephSecret: Uint8Array | null = null;
  let ssX: Uint8Array | null = null;
  let ikm: Uint8Array | null = null;
  let okm: Uint8Array | null = null;
  try {
    if (message === null) throw new HybridPlaintextRefusedError();
    if (key === null || anchor === null || anchor.length !== ANCHOR_BYTES) throw new HybridKeyNotAnchoredError();
    const ekSha256 = await sha256(key);
    if (!ctEquals(ekSha256, anchor)) throw new HybridKeyNotAnchoredError();
    if (recipient === null || !x25519Usable(recipient)) throw new HybridRecipientKeyRefusedError();
    const enc = await MlKem768.encaps(key);
    ssK = enc.sharedSecret;
    ephSecret = randomBytes(X25519_BYTES);
    const eph = sodium().crypto_scalarmult_base(ephSecret);
    ssX = x25519(ephSecret, recipient);
    if (ssX === null) throw new HybridRecipientKeyRefusedError();
    ikm = ikmOf(ssK, ssX);
    okm = await hkdfSha256(ikm, new Uint8Array(0), infoOf(enc.ciphertext, eph, ekSha256, recipient, purpose), OKM_BYTES);
    const aead = aeadEncrypt(okm.subarray(0, 32), okm.subarray(32, OKM_BYTES), message, adOf(purpose));
    const blob = new Uint8Array(AT_AEAD + aead.length);
    blob[0] = ID;
    blob.set(eph, AT_EPH);
    blob.set(enc.ciphertext, AT_CT);
    blob.set(aead, AT_AEAD);
    return blob;
  } finally {
    message?.fill(0);
    ssK?.fill(0);
    ephSecret?.fill(0);
    ssX?.fill(0);
    ikm?.fill(0);
    okm?.fill(0);
  }
}

/**
 * Open `blob` for `purpose` with the reader's own keys: X25519 `skX` / `pkX` and ML-KEM `dk` / `ek`. The id is read
 * first: 0x01 throws {@link SealedOldFormError} and any other id, or an empty blob, `SealedAlgorithmUnknownError`, before
 * any key is used. Every failure after the id throws the one {@link HybridUnopenableError}.
 */
async function open(
  purpose: HybridPurpose, skX: Uint8Array, pkX: Uint8Array, dk: Uint8Array, ek: Uint8Array, blob: Uint8Array,
): Promise<Uint8Array> {
  if (!isPurpose(purpose)) throw new HybridPurposeRefusedError();
  // As in seal: every byte input is copied once, here, and only the copies are read from now on.
  const sealed = copyOfBytes(blob);
  if (sealed === null || sealed.length === 0) throw new SealedAlgorithmUnknownError(null);
  if (sealed[0] === OLD_ID) throw new SealedOldFormError();
  if (sealed[0] !== ID) throw new SealedAlgorithmUnknownError(sealed[0]!);
  const secretX = copyOfBytes(skX);
  const publicX = copyOfBytes(pkX);
  const secretK = copyOfBytes(dk);
  const publicK = copyOfBytes(ek);
  let ssK: Uint8Array | null = null;
  let ssX: Uint8Array | null = null;
  let ikm: Uint8Array | null = null;
  let okm: Uint8Array | null = null;
  try {
    if (sealed.length < MIN_BLOB_BYTES || !isBytes(secretX, X25519_BYTES) || !isBytes(publicX, X25519_BYTES)) {
      throw new HybridUnopenableError();
    }
    if (publicK === null || secretK === null || !MlKem768.ekPasses(publicK) || !MlKem768.dkPasses(secretK)) {
      throw new HybridUnopenableError();
    }
    const eph = sealed.subarray(AT_EPH, AT_CT);
    const ct = sealed.subarray(AT_CT, AT_AEAD);
    ssK = await MlKem768.decaps(secretK, ct);
    ssX = x25519(secretX, eph);
    if (ssX === null) throw new HybridUnopenableError();
    ikm = ikmOf(ssK, ssX);
    okm = await hkdfSha256(ikm, new Uint8Array(0), infoOf(ct, eph, await sha256(publicK), publicX, purpose), OKM_BYTES);
    return aeadDecrypt(okm.subarray(0, 32), okm.subarray(32, OKM_BYTES), sealed.subarray(AT_AEAD), adOf(purpose));
  } catch {
    throw new HybridUnopenableError();
  } finally {
    secretX?.fill(0);
    secretK?.fill(0);
    ssK?.fill(0);
    ssX?.fill(0);
    ikm?.fill(0);
    okm?.fill(0);
  }
}

export const HybridSeal = Object.freeze({ ID, OVERHEAD, MIN_BLOB_BYTES, INFO_LABEL, seal, open });
