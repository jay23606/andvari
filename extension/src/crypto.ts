import { argon2id } from "@noble/hashes/argon2.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256, sha512 } from "@noble/hashes/sha2.js";
import { sha3_256 } from "@noble/hashes/sha3.js";
import { xchacha20poly1305 } from "@noble/ciphers/chacha.js";
import { ml_kem768 } from "@noble/post-quantum/ml-kem.js";
import nacl from "tweetnacl";
import { isOrigin } from "./statement.ts";

/**
 * andvari crypto for the extension — pure-JS @noble, no WASM, no eval → runs under the MV3
 * service-worker CSP. Byte-identical to the fleet's libsodium and to spec/test-vectors/kdf.json
 * (proven by THIS module's gated vector run, crypto.vectors.test.ts — the older
 * web/src/crypto/noble-extension-poc.test.ts is an opt-in spike no default gate executes).
 * Constructions mirror core Envelope.kt / web envelope.ts exactly, so anything sealed here
 * interoperates with every other client.
 */

export const KEY_BYTES = 32;
const NONCE_BYTES = 24;
const ENVELOPE_VERSION = 0x01;
const ENVELOPE_ALG_XCHACHA20POLY1305_IETF = 0x01;

export interface KdfParams {
  v: number;
  alg: string;
  ops: number;
  memBytes: number;
}
export const DEFAULT_KDF_PARAMS: KdfParams = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };

// H1 client-side sanity fence (spec 05 T1 / spec 01 §9). Mirrors core KdfUpgrade.MIN_/MAX_* and web
// keys.ts verbatim (drift-pinned by crypto.test). A hostile/misconfigured server must not WEAKEN the
// master-password KDF below 64 MiB (the sign-in key's public half the server keeps, and the wrapped
// UVK, would let password guesses be tested offline cheaply once captured) nor
// inflate it past 1 GiB — a 4 GiB memBytes would OOM the MV3 service worker.
export const KDF_MIN_MEM_BYTES = 67_108_864; // 64 MiB
export const KDF_MIN_OPS = 3;
export const KDF_MAX_MEM_BYTES = 1_073_741_824; // 1 GiB
export const KDF_MAX_OPS = 10;

/** Distinct security signal — a server tried to weaken/DoS the master-password KDF (spec 05 T1). */
export class KdfPolicyError extends Error {
  // Explicit field (not a constructor parameter property): the extension test runner is Node
  // --experimental-strip-types (strip-only), which rejects TS parameter-property shorthand.
  readonly reason: "kdf_below_floor" | "kdf_above_ceiling";
  constructor(reason: "kdf_below_floor" | "kdf_above_ceiling") {
    super(`server KDF params rejected (${reason})`);
    this.name = "KdfPolicyError";
    this.reason = reason;
  }
}

/** H1 fence — reject SERVER-SUPPLIED KDF params before any argon2id derives under them. Inclusive
 *  bounds (at-floor DEFAULT passes); applied at the unlock ingestion boundary, never in the primitive. */
export function assertServerKdfParams(p: KdfParams): void {
  // Spec 03 §0.1 "Field presence": an absent `kdfParams` is refused, never filled in with a default (a wrong guess
  // derives the wrong master key and looks like a wrong password). It used to fail as a TypeError, shown as "can't reach
  // the server".
  if (p === null || typeof p !== "object") throw new KdfPolicyError("kdf_below_floor");
  // Non-numeric / omitted fields (undefined, NaN, a string) slip past a bare `<`/`>` in JS, so reject
  // them explicitly — an omitted ops/memBytes must still hit the distinct KdfPolicyError, not derive
  // under garbage (mirrors web keys.ts).
  if (typeof p.ops !== "number" || !Number.isFinite(p.ops) || typeof p.memBytes !== "number" || !Number.isFinite(p.memBytes))
    throw new KdfPolicyError("kdf_below_floor");
  if (p.memBytes < KDF_MIN_MEM_BYTES || p.ops < KDF_MIN_OPS) throw new KdfPolicyError("kdf_below_floor");
  if (p.memBytes > KDF_MAX_MEM_BYTES || p.ops > KDF_MAX_OPS) throw new KdfPolicyError("kdf_above_ceiling");
}

const utf8 = (s: string) => new TextEncoder().encode(s);

// Associated data (spec 02 §2, mirrors core Ad.kt / web ad.ts): "andvari/v1|<parts joined by |>".
const AD_NS = "andvari/v1";
function ad(...parts: string[]): Uint8Array {
  for (const p of parts) if (p.includes("|")) throw new Error("AD component must not contain '|'");
  return utf8(`${AD_NS}|${parts.join("|")}`);
}
export const adUvk = (userId: string): Uint8Array => ad("uvk", userId);
/** Security review 2026-10, root cause A §4.1: the PERSONAL wrap `AccountKeys.personalWrap`, a distinct AD
 *  purpose so an owner wrap never opens as a personal wrap (core `Ad.vkPersonal` / web `adVkPersonal`). */
export const adVkPersonal = (vaultId: string, userId: string): Uint8Array => ad("vk-personal", vaultId, userId);
export const adIdkey = (userId: string): Uint8Array => ad("idkey", userId);
/** Usage ledger (spec 02 §8.2) AAD: "andvari/v1|usage|<userId>" — binds the blob to the user's
 *  slot so a hostile endpoint cannot serve one member's ledger into another's. */
export const adUsage = (userId: string): Uint8Array => ad("usage", userId);
/** Extension quick-unlock (Tier B, spec 01 §8.4) AAD: "andvari/v1|ext-quick-unlock|<userId>".
 *  Binds a PIN-wrapped UVK blob to its account (a blob copied to another userId cannot open, and
 *  a tampered blob fails the tag). Distinct token from Android's `quick-unlock` (§8.1) — the two
 *  platforms never share a blob. Applied to BOTH double-wrap layers (PIN + non-extractable co-key). */
export const adQuickUnlock = (userId: string): Uint8Array => ad("ext-quick-unlock", userId);
// Biometric quick-unlock blobs use a DISTINCT AAD (0.17.0, review amendment 2) so a cross-kind
// transplant (a bio blob relabelled 'pin' or vice versa) fails the AEAD tag, not merely key-space luck.
export const adQuickUnlockBio = (userId: string): Uint8Array => ad("ext-quick-unlock-bio", userId);
export const adItem = (vaultId: string, itemId: string, formatVersion: number): Uint8Array =>
  ad("item", vaultId, itemId, String(formatVersion));
/** A conflict copy waiting in this browser (background.ts), kept at rest: "andvari/v1|ext-conflict-copy|<userId>|<copyId>"
 *  binds the record to its account, its purpose and its own name, so it opens for no other account, as no other record
 *  and in no other record's place. */
export const adConflictCopy = (userId: string, copyId: string): Uint8Array => ad("ext-conflict-copy", userId, copyId);

/**
 * X25519 identity keypair from a 32-byte seed — == libsodium crypto_box_seed_keypair
 * (sk = SHA512(seed)[:32]; pk = X25519_base(sk)). Verified byte-parity with libsodium.
 */
export function boxKeypairFromSeed(seed: Uint8Array): { publicKey: Uint8Array; privateKey: Uint8Array } {
  const privateKey = sha512(seed).slice(0, 32); // unclamped (nacl.box.before clamps at use)
  const clamped = new Uint8Array(privateKey);
  clamped[0] &= 248;
  clamped[31] &= 127;
  clamped[31] |= 64; // X25519 clamp, only for the base-point multiply
  return { publicKey: nacl.scalarMult.base(clamped), privateKey };
}

// The sealed-box open (`sealOpen`) and the shared-grant open (`openSharedGrant`) are gone.
// The extension opens no grant (design §12.2 rule 1): keys come only from UVK wraps (wraps.ts).

/**
 * Master key from the master password (== libsodium crypto_pwhash ARGON2ID13). ~5–6 s at the
 * account's 64 MiB params in pure JS — run this in a Web Worker off the popup thread (spike doc).
 */
export function deriveMasterKey(password: string, params: KdfParams, salt: Uint8Array): Uint8Array {
  if (params.v !== 1 || params.alg !== "argon2id13") throw new Error("unsupported kdfParams");
  if (salt.length !== 16) throw new Error("kdf salt must be 16 bytes");
  // H16 (2026-09-13 audit): libsodium's crypto_pwhash takes memlimit in BYTES and floors it to
  // KiB by integer division (memlimit / 1024U); @noble takes `m` in KiB and REJECTS a non-integer
  // ("m" must be 0..2^32). Nothing in the fleet constrains a policy memBytes to a KiB multiple, so
  // an admin's memBytes=100000000 ("100 MB") let every libsodium client (core/web/Android/desktop)
  // enrol and re-key while this twin threw before deriving anything — rendered as "Sign-in failed.
  // Please try again." Math.floor is byte-identical to libsodium's division, so the extension now
  // derives the same MK the fleet does (crypto.vectors.test.ts pins the floor against kdf.json).
  return argon2id(utf8(password), salt, {
    t: params.ops,
    m: Math.floor(params.memBytes / 1024),
    p: 1,
    dkLen: KEY_BYTES,
    version: 0x13,
  });
}

/** RFC 5869 HKDF-SHA-256 (empty salt ⇒ HashLen zeros, per RFC/@noble). */
export function hkdfSha256(ikm: Uint8Array, salt: Uint8Array, info: Uint8Array, length: number): Uint8Array {
  return hkdf(sha256, ikm, salt, info, length);
}

/** K_bio (0.17.0) — the OUTER quick-unlock wrap key for the biometric method. The 32-byte WebAuthn-PRF
 *  secret is full entropy (hardware-held, released only after OS user-verification), so it is HKDF'd —
 *  NOT run through Argon2id like the PIN — info-bound to the user + a versioned purpose so it can never
 *  collide with another derivation. Device-binding is provided by the non-extractable co-key inner
 *  wrap (breaker A1), NOT by this key, so a synced-PRF passkey on another device still can't open the blob. */
export function deriveKBio(prfSecret: Uint8Array, userId: string): Uint8Array {
  return hkdfSha256(prfSecret, new Uint8Array(0), utf8("andvari/qu-bio/v1|" + userId), 32);
}

const INFO_AUTH = utf8("andvari/v1/auth");
const INFO_WRAP = utf8("andvari/v1/wrap");
const EMPTY = new Uint8Array(0);
export const authKey = (mk: Uint8Array): Uint8Array => hkdfSha256(mk, EMPTY, INFO_AUTH, KEY_BYTES);
export const wrapKey = (mk: Uint8Array): Uint8Array => hkdfSha256(mk, EMPTY, INFO_WRAP, KEY_BYTES);

const INFO_AUTH_SIGN = utf8("andvari/v2|auth-sign");

/** The sign-in key's seed (spec 01 §2): HKDF-SHA-256 of the master key under its own label. The holder zeroes it. */
export const authSignSeed = (mk: Uint8Array): Uint8Array => hkdfSha256(mk, EMPTY, INFO_AUTH_SIGN, KEY_BYTES);

/**
 * The sign-in key (spec 01 §2): the Ed25519 keypair of [seed]. The 64-byte secret is the seed and the public key,
 * libsodium's layout, so its signatures equal every other engine's. It signs only the proof message; the caller zeroes
 * the secret once it has signed.
 */
export function authSignKeypair(seed: Uint8Array): { publicKey: Uint8Array; secretKey: Uint8Array } {
  if (seed.length !== KEY_BYTES) throw new Error("a sign-in seed is 32 bytes");
  return nacl.sign.keyPair.fromSeed(seed);
}

/**
 * The sign-in proof of spec 03 §2.1, the signing side (only the server verifies): the twin of the web's authproof.ts.
 * `M = "andvari/v2|auth-proof" 0x00 purpose 0x00 origin 0x00 subject 0x00 || nonce (32) || SHA-256(body) (32)`, sent only
 * in the {@link PROOF_HEADER} header as `<b64url(nonce), 43>.<b64url(signature), 86>`. The body is the exact bytes sent.
 */
export const PROOF_HEADER = "X-Andvari-Proof";
/**
 * The header in which every request on a proof names the origin its proof was signed for, the exact `origin` string of
 * `M` (spec 03 section 2.1, "The named origin"; the web's authproof.ts ORIGIN_HEADER). A server that moved answers a
 * proof naming another origin than its own with its one moved answer, which counts nothing.
 */
export const ORIGIN_HEADER = "X-Andvari-Origin";
export const PROOF_LABEL = "andvari/v2|auth-proof";
export const PROOF_NONCE_BYTES = 32;
/** The sign-in's purpose (row 10). */
export const LOGIN_PURPOSE = "login";
const PICKUP_TEMPLATE = "/api/v1/device-links/{linkId}/pickup";

/**
 * The purpose a call on a route signs for: `device-link-pickup|<linkId>` for the pickup, else `reauth|<METHOD>|<path>`
 * with each `{name}` of [template] replaced by its value in [params], each one plain path segment.
 */
export function purposeOf(method: string, template: string, params: Readonly<Record<string, string>>): string {
  for (const v of Object.values(params)) if (!/^[A-Za-z0-9_-]+$/.test(v)) throw new Error("a proof path parameter is one plain segment");
  if (template === PICKUP_TEMPLATE) return `device-link-pickup|${params.linkId ?? ""}`;
  let path = template;
  for (const [k, v] of Object.entries(params)) path = path.replace(`{${k}}`, v);
  if (path.includes("{") || path.includes("}")) throw new Error("a proof path names every parameter");
  return `reauth|${method}|${path}`;
}

const isProofText = (s: string): boolean => s.length > 0 && [...s].every((c) => c.charCodeAt(0) >= 1 && c.charCodeAt(0) <= 0x7e);

/**
 * The message M. Throws (nothing to sign) when [nonce] is not 32 bytes, a text part is empty or not ASCII without NUL,
 * or [origin] is not a canonical origin: the server would refuse a proof for any other origin string.
 */
export function proofMessage(purpose: string, origin: string, subject: string, nonce: Uint8Array, body: Uint8Array): Uint8Array {
  if (nonce.length !== PROOF_NONCE_BYTES) throw new Error("a proof nonce is 32 bytes");
  if (!isOrigin(origin)) throw new Error("a proof is signed only for a canonical origin");
  const parts = [PROOF_LABEL, purpose, origin, subject];
  if (!parts.every(isProofText)) throw new Error("a proof part is ASCII without NUL");
  const texts = parts.map((p) => utf8(p));
  const out = new Uint8Array(texts.reduce((n, t) => n + t.length + 1, 0) + PROOF_NONCE_BYTES + 32);
  let at = 0;
  for (const t of texts) {
    out.set(t, at);
    at += t.length + 1; // the NUL after each part (the array starts zeroed)
  }
  out.set(nonce, at);
  out.set(sha256(body), at + PROOF_NONCE_BYTES);
  return out;
}

/** The header value for [nonce] and [signature]. */
export function proofHeader(nonce: Uint8Array, signature: Uint8Array): string {
  if (nonce.length !== PROOF_NONCE_BYTES || signature.length !== 64) throw new Error("a proof is a 32-byte nonce and a 64-byte signature");
  return `${toB64(nonce)}.${toB64(signature)}`;
}

/** Signs M with [signSecret] (64 bytes) and answers the header value. The secret is the caller's to zero. */
export function signProof(signSecret: Uint8Array, purpose: string, origin: string, subject: string, nonce: Uint8Array, body: Uint8Array): string {
  if (signSecret.length !== 64) throw new Error("a sign-in secret is 64 bytes");
  return proofHeader(nonce, nacl.sign.detached(proofMessage(purpose, origin, subject, nonce, body), signSecret));
}

/**
 * usageKey = HKDF-SHA-256(ikm = VK(personalVault), salt = "", info = "andvari/v1|usage", 32)
 * — spec 02 §8.2; twin of web usagekey.ts and core UsageKey.kt, pinned against
 * spec/test-vectors/usagekey.json.
 *
 * Keyed from the personal VK and NOT the UVK precisely so THIS client can take part: the
 * extension's UVK is memory-only (breaker B1) and an evicted MV3 worker restores a session with
 * `vaultKeys` but no UVK, so a UVK-bound ledger would have been unwritable here for most fills.
 */
export const usageKey = (vk: Uint8Array): Uint8Array => hkdfSha256(vk, EMPTY, utf8("andvari/v1|usage"), KEY_BYTES);

/**
 * The key a waiting conflict copy is sealed under at rest in this browser: HKDF-SHA-256(ikm = VK(personal vault), salt =
 * "", info = "andvari/v1|ext-conflict-copy", 32). The account's own key, from the personal VK and not the UVK for the
 * reason [usageKey] gives: a worker the browser stopped restores a session with its vault keys but no UVK, and the copy
 * must still be sent from there. A purpose of its own, so it is no key any other record opens under.
 */
export const conflictCopyKey = (vk: Uint8Array): Uint8Array => hkdfSha256(vk, EMPTY, utf8("andvari/v1|ext-conflict-copy"), KEY_BYTES);

/** Seal: version‖alg‖nonce(24)‖ct+tag (mirrors core Envelope / web envelope.ts). */
export function seal(key: Uint8Array, plaintext: Uint8Array, ad: Uint8Array): Uint8Array {
  const nonce = crypto.getRandomValues(new Uint8Array(NONCE_BYTES));
  const ct = xchacha20poly1305(key, nonce, ad).encrypt(plaintext);
  const out = new Uint8Array(2 + NONCE_BYTES + ct.length);
  out[0] = ENVELOPE_VERSION;
  out[1] = ENVELOPE_ALG_XCHACHA20POLY1305_IETF;
  out.set(nonce, 2);
  out.set(ct, 2 + NONCE_BYTES);
  return out;
}

/**
 * The three STRUCTURAL refusals {@link open} makes before any key is used — length, version, alg —
 * as a reason string (null = the header is well-formed). TWIN of core Envelope.structuralRefusal
 * and web crypto/envelope.ts structuralRefusal.
 *
 * Single-sourced here (open() calls it) so a caller that must tell "this blob is damaged/foreign"
 * apart from "this key is wrong" never re-implements — and drifts from — the checks below. WHY that
 * matters (audit H67): only the AEAD tag failure at the end of open() is genuinely ambiguous — it is
 * exactly what a wrong password produces. These three are decided from the blob's PUBLIC header,
 * before the key matters, so reporting them as bad credentials sends a member whose account row is
 * corrupt (or whose build is older than the envelope the server stored) to reset a working password.
 * The account-key caller (hydrateSession's wrappedUvk) consults this first; every other caller keeps
 * the plain throw, because for an item blob "damaged" and "not for this key" are equally unactionable.
 */
export function envelopeStructuralRefusal(envelope: Uint8Array): string | null {
  if (envelope.length < 2 + NONCE_BYTES + 16) return "envelope too short";
  if (envelope[0] !== ENVELOPE_VERSION) return `unknown envelope version ${envelope[0]}`;
  if (envelope[1] !== ENVELOPE_ALG_XCHACHA20POLY1305_IETF) return `unknown envelope alg ${envelope[1]}`;
  return null;
}

/** Open a sealed envelope; throws on tamper / wrong key (AEAD auth) or an unknown version/alg. */
export function open(key: Uint8Array, envelope: Uint8Array, ad: Uint8Array): Uint8Array {
  const refusal = envelopeStructuralRefusal(envelope);
  if (refusal !== null) throw new Error(refusal);
  const nonce = envelope.subarray(2, 2 + NONCE_BYTES);
  const ct = envelope.subarray(2 + NONCE_BYTES);
  return xchacha20poly1305(key, nonce, ad).decrypt(ct);
}

// base64url (wire encoding) — no Node Buffer in the SW/content world.
export function toB64(u: Uint8Array): string {
  let s = "";
  for (const b of u) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
export function fromB64(s: string): Uint8Array {
  const b = atob(s.replace(/-/g, "+").replace(/_/g, "/"));
  const u = new Uint8Array(b.length);
  for (let i = 0; i < b.length; i++) u[i] = b.charCodeAt(i);
  return u;
}

// ------------------------------------------------------------------ the account's ML-KEM-768 key and F3 (spec 01 §5.6)
//
// The extension derives the account's ML-KEM-768 encapsulation key from the identity seed and computes F3 with it. It
// never holds the decapsulation key: the key generation's private half is wiped before the public half is handed on,
// and nothing here opens a hybrid seal (spec 01 §6.5). X25519 stays on tweetnacl. Every FIPS 203 input check is made
// here, whatever the library checks, with one refusal for all of them. Wiping here covers the JavaScript arrays this
// code holds; the copies inside noble's own functions are out of its reach.

const MLKEM_SEED_BYTES = 64;
const MLKEM_EK_BYTES = 1184;
const MLKEM_DK_BYTES = 2400;
const MLKEM_Q = 3329;
const MLKEM_T_HAT_BYTES = 1152;
const MLKEM_DK_EK_AT = 1152;
const MLKEM_DK_HASH_AT = MLKEM_DK_EK_AT + MLKEM_EK_BYTES;
const IDENTITY_SEED_BYTES = 32;
const INFO_ACCOUNT_MLKEM = utf8("andvari/v2|account-mlkem768");
const F3_LABEL = utf8("andvari/v2|identity-f3");

/** The one refusal of the checked ML-KEM-768 key generation: an input FIPS 203 refuses, or a key generator that failed. */
export class MlKemRefusedError extends Error {
  constructor() {
    super("ML-KEM-768 input refused");
    this.name = "MlKemRefusedError";
  }
}

/** An ML-KEM-768 key generator from a 64-byte seed `d ‖ z`, in the shape of @noble/post-quantum's. */
export interface MlKemKeyGenerator {
  keygen(seed: Uint8Array): { publicKey: Uint8Array; secretKey: Uint8Array };
}

const NOBLE_KEY_GENERATOR: MlKemKeyGenerator = { keygen: (seed: Uint8Array) => ml_kem768.keygen(seed) };

function bytesEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a[i]! ^ b[i]!;
  return d === 0;
}

const typedArrayBuffer = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(Uint8Array.prototype) as object, "buffer")!.get!;
const typedArrayTag = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(Uint8Array.prototype) as object, Symbol.toStringTag)!.get!;

/**
 * A fresh copy of `x` when it is a real `Uint8Array`, or null: a Proxy, a lookalike and a view over a detached buffer
 * give null. Only built-ins read the input (`new Uint8Array(x)`), never its own `length`, `slice` or `subarray`. Each
 * function below copies its byte inputs once, on entry, and reads only the copies from then on, so the bytes that are
 * checked are the bytes that are hashed or handed to the key generator.
 */
function copyOfBytes(x: unknown): Uint8Array | null {
  try {
    // All inside the try: `instanceof` walks the prototype chain, which a Proxy in that chain can make throw.
    // The built-in tag getter reads the array's internal kind, so another typed array dressed as a Uint8Array fails.
    if (!ArrayBuffer.isView(x) || !(x instanceof Uint8Array) || typedArrayTag.call(x) !== "Uint8Array") return null;
    const buffer = typedArrayBuffer.call(x) as ArrayBufferLike & { detached?: boolean };
    if (buffer.detached === true) return null;
    return new Uint8Array(x);
  } catch {
    return null;
  }
}

/** The FIPS 203 §7.2 check of an encapsulation key: a real `Uint8Array`, exactly 1,184 bytes, every coefficient below q. */
export function ekPasses(ek: Uint8Array): boolean {
  const own = copyOfBytes(ek);
  return own !== null && ekPassesOwn(own);
}

/** §7.2 on a copy this module owns. */
function ekPassesOwn(ek: Uint8Array): boolean {
  if (ek.length !== MLKEM_EK_BYTES) return false;
  for (let i = 0; i < MLKEM_T_HAT_BYTES; i += 3) {
    const b0 = ek[i]!;
    const b1 = ek[i + 1]!;
    const b2 = ek[i + 2]!;
    if ((b0 | ((b1 & 0x0f) << 8)) >= MLKEM_Q) return false;
    if (((b1 >> 4) | (b2 << 4)) >= MLKEM_Q) return false;
  }
  return true;
}

/** The FIPS 203 §7.3 check of a private key, and that it carries `ek`: its length, its ek, and that ek's SHA3-256. */
function privateKeyCarries(dk: Uint8Array, ek: Uint8Array): boolean {
  if (dk.length !== MLKEM_DK_BYTES) return false;
  const inner = dk.subarray(MLKEM_DK_EK_AT, MLKEM_DK_HASH_AT);
  return bytesEqual(sha3_256(inner), dk.subarray(MLKEM_DK_HASH_AT, MLKEM_DK_HASH_AT + 32)) && bytesEqual(inner, ek);
}

/**
 * The encapsulation key of the 64-byte seed `d ‖ z`. The caller's seed stays the caller's; this function's copy of it is
 * wiped. The generator's answer is held to the same checks, and its private key array is wiped before this returns,
 * whatever the outcome: the extension never keeps one. Those are JavaScript arrays only: noble's own working arrays
 * are out of reach. `engine` is for tests only; every product call uses the default.
 */
export function ekFromKemSeed(seed: Uint8Array, engine: MlKemKeyGenerator = NOBLE_KEY_GENERATOR): Uint8Array {
  const own = copyOfBytes(seed);
  try {
    if (own === null || own.length !== MLKEM_SEED_BYTES) throw new MlKemRefusedError();
    let pair: { publicKey: Uint8Array; secretKey: Uint8Array };
    try {
      pair = engine.keygen(own);
    } catch {
      throw new MlKemRefusedError();
    }
    const ek: unknown = pair?.publicKey;
    const dk: unknown = pair?.secretKey;
    try {
      const key = copyOfBytes(ek);
      const priv = copyOfBytes(dk);
      try {
        if (key === null || priv === null || !ekPassesOwn(key) || !privateKeyCarries(priv, key)) {
          throw new MlKemRefusedError();
        }
        return key;
      } finally {
        priv?.fill(0);
      }
    } finally {
      if (dk instanceof Uint8Array) dk.fill(0);
    }
  } finally {
    own?.fill(0);
  }
}

/**
 * The account's encapsulation key from its 32-byte identity seed: HKDF-SHA-256 (empty salt, its own info) to the
 * 64-byte seed `d ‖ z`, then {@link ekFromKemSeed}. This function's copy of the identity seed and the 64-byte seed are
 * wiped as soon as the key is made; the caller's identity seed stays the caller's. `engine` is for tests only.
 */
export function accountEkFromIdentitySeed(identitySeed: Uint8Array, engine: MlKemKeyGenerator = NOBLE_KEY_GENERATOR): Uint8Array {
  const own = copyOfBytes(identitySeed);
  let kemSeed: Uint8Array | null = null;
  try {
    if (own === null || own.length !== IDENTITY_SEED_BYTES) throw new MlKemRefusedError();
    kemSeed = hkdfSha256(own, new Uint8Array(0), INFO_ACCOUNT_MLKEM, MLKEM_SEED_BYTES);
    return ekFromKemSeed(kemSeed, engine);
  } finally {
    own?.fill(0);
    kemSeed?.fill(0);
  }
}

/** What F3 is for a given set of keys and post-quantum signature place. */
export type F3Verdict = { kind: "value"; f3: Uint8Array } | { kind: "needs_newer_andvari" } | { kind: "malformed" };

/**
 * F3 of `identityPub` and `ek` with the post-quantum signature place `place` as its bytes stand:
 * `SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub (32) ‖ SHA-256(ek) (32) ‖ place)`, where the place is
 * `alg (1) ‖ len (2, big-endian) ‖ value (len)`, `00 00 00` for every account today. A key of the wrong length, an `ek`
 * failing {@link ekPasses}, a place that does not match its own length, or alg 0 with a value is malformed; any other
 * alg needs a newer andvari.
 */
export function identityF3(identityPub: Uint8Array, ek: Uint8Array, place: Uint8Array): F3Verdict {
  const pub = copyOfBytes(identityPub);
  const key = copyOfBytes(ek);
  const placeBytes = copyOfBytes(place);
  if (pub === null || pub.length !== 32) return { kind: "malformed" };
  if (key === null || !ekPassesOwn(key)) return { kind: "malformed" };
  if (placeBytes === null || placeBytes.length < 3) return { kind: "malformed" };
  const alg = placeBytes[0]!;
  const len = (placeBytes[1]! << 8) | placeBytes[2]!;
  if (placeBytes.length !== 3 + len) return { kind: "malformed" };
  if (alg === 0 && len !== 0) return { kind: "malformed" };
  if (alg !== 0) return { kind: "needs_newer_andvari" };
  const input = new Uint8Array(F3_LABEL.length + 1 + 32 + 32 + placeBytes.length);
  let at = 0;
  for (const part of [F3_LABEL, new Uint8Array(1), pub, sha256(key), placeBytes]) {
    input.set(part, at);
    at += part.length;
  }
  return { kind: "value", f3: sha256(input) };
}
