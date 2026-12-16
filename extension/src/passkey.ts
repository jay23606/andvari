// The extension's passkey authenticator: WebAuthn ES256 maths in plain TypeScript over WebCrypto, the same rules and
// outcomes as the shared core's authenticator and pinned by the same vectors (spec/test-vectors/passkey.json).
// It stores nothing and draws nothing: the caller keeps the records (the personal vault only), asks the person on
// andvari's own prompt for each request, and passes what that answered.
//
// Rules (spec 08): ES256 (-7) only; UP, BE and BS always; AT at creation only; UV only when the person was verified for
// this request; the counter is always 0; attestation "none" with an empty statement; one AAGUID on every platform;
// a 16-byte random credential id; a record answers only a request whose rpId equals its own exactly.
import { b64Encode, b64Strict } from "./statement.ts";

// ---------------------------------------------------------------------------------------------------------------
// Bytes

/**
 * A copy backed by its own ArrayBuffer, the form WebCrypto takes. Every copy here is made this way: `slice` goes to
 * the array's own class, and a Buffer's answers a view of the caller's bytes, not a copy.
 */
const own = (b: Uint8Array): Uint8Array<ArrayBuffer> => new Uint8Array(b);

const concat = (...parts: Uint8Array[]): Uint8Array => {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
};

const sameBytes = (a: Uint8Array, b: Uint8Array): boolean => a.length === b.length && a.every((x, i) => x === b[i]);

const fromHex = (h: string): Uint8Array => Uint8Array.from(h.match(/../g) ?? [], (x) => parseInt(x, 16));

async function sha256(b: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.digest("SHA-256", own(b)));
}

// ---------------------------------------------------------------------------------------------------------------
// CBOR (RFC 8949), the part an authenticator writes

/** A CBOR value: integers, byte strings, text strings, arrays and maps, all of definite length. */
export type CborValue =
  | { t: "int"; v: number }
  | { t: "bytes"; v: Uint8Array }
  | { t: "text"; v: string }
  | { t: "array"; v: CborValue[] }
  | { t: "map"; v: [CborValue, CborValue][] };

/** How deep arrays and maps may nest. */
export const CBOR_MAX_DEPTH = 8;

const utf8Strict = new TextDecoder("utf-8", { fatal: true, ignoreBOM: true });

/**
 * The canonical CTAP2 encoding of [value]: every length and integer in its shortest form, map keys sorted by their
 * encoded bytes (the shorter first, then byte by byte). Throws RangeError for a map key given twice, nesting deeper
 * than [CBOR_MAX_DEPTH], or an integer outside the safe integers.
 */
export function cborEncode(value: CborValue): Uint8Array {
  const out: number[] = [];
  cborWrite(value, out, 0);
  return Uint8Array.from(out);
}

function cborWrite(value: CborValue, out: number[], depth: number): void {
  if (depth > CBOR_MAX_DEPTH) throw new RangeError("CBOR nested too deep");
  switch (value.t) {
    case "int":
      if (!Number.isSafeInteger(value.v)) throw new RangeError("CBOR integer outside the safe integers");
      if (value.v >= 0) cborHead(0, value.v, out);
      else cborHead(1, -1 - value.v, out);
      return;
    case "bytes":
      cborHead(2, value.v.length, out);
      for (const b of value.v) out.push(b);
      return;
    case "text": {
      const utf8 = new TextEncoder().encode(value.v);
      cborHead(3, utf8.length, out);
      for (const b of utf8) out.push(b);
      return;
    }
    case "array":
      cborHead(4, value.v.length, out);
      for (const item of value.v) cborWrite(item, out, depth + 1);
      return;
    case "map": {
      const entries = value.v.map(([k, v]): [Uint8Array, CborValue] => {
        const key: number[] = [];
        cborWrite(k, key, depth + 1);
        return [Uint8Array.from(key), v];
      });
      entries.sort((a, b) => compareKeys(a[0], b[0]));
      for (let i = 1; i < entries.length; i++) {
        if (compareKeys(entries[i - 1]![0], entries[i]![0]) === 0) throw new RangeError("CBOR map key given twice");
      }
      cborHead(5, entries.length, out);
      for (const [k, v] of entries) {
        for (const b of k) out.push(b);
        cborWrite(v, out, depth + 1);
      }
      return;
    }
  }
}

/** CTAP2 canonical key order: the shorter encoding first, then the lower byte first. */
function compareKeys(a: Uint8Array, b: Uint8Array): number {
  if (a.length !== b.length) return a.length - b.length;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return a[i]! - b[i]!;
  return 0;
}

/** A major type and its argument (0 to 2^53 - 1) in the shortest form. */
function cborHead(major: number, arg: number, out: number[]): void {
  const m = major << 5;
  if (arg < 24) out.push(m | arg);
  else if (arg < 0x100) out.push(m | 24, arg);
  else if (arg < 0x10000) out.push(m | 25, arg >>> 8, arg & 0xff);
  else if (arg < 0x100000000) out.push(m | 26, arg >>> 24, (arg >>> 16) & 0xff, (arg >>> 8) & 0xff, arg & 0xff);
  else {
    const hi = Math.floor(arg / 0x100000000);
    const lo = arg % 0x100000000;
    out.push(m | 27, hi >>> 24, (hi >>> 16) & 0xff, (hi >>> 8) & 0xff, hi & 0xff, lo >>> 24, (lo >>> 16) & 0xff, (lo >>> 8) & 0xff, lo & 0xff);
  }
}

/**
 * The one value [bytes] hold in canonical form, or null. Refused: an indefinite length, a tag, a float or simple
 * value, a non-shortest form, map keys out of order or twice, text that is not UTF-8, nesting deeper than
 * [CBOR_MAX_DEPTH], a byte after the value, and an integer outside the safe integers (stricter than the core, which
 * reads 64-bit integers; no passkey structure holds one that large).
 */
export function cborDecode(bytes: Uint8Array): CborValue | null {
  const reader = { pos: 0 };
  const value = cborRead(bytes, reader, 0);
  if (value === null || reader.pos !== bytes.length) return null;
  // Canonical form is checked once, whole: the value must encode back to exactly the bytes read.
  let again: Uint8Array;
  try {
    again = cborEncode(value);
  } catch {
    return null;
  }
  return sameBytes(again, bytes) ? value : null;
}

function cborRead(bytes: Uint8Array, r: { pos: number }, depth: number): CborValue | null {
  if (depth > CBOR_MAX_DEPTH || r.pos >= bytes.length) return null;
  const first = bytes[r.pos++]!;
  const major = first >> 5;
  const arg = cborArgument(bytes, r, first & 31);
  if (arg === null) return null;
  const left = bytes.length - r.pos;
  switch (major) {
    case 0:
      return { t: "int", v: arg };
    case 1:
      return { t: "int", v: -1 - arg };
    case 2:
    case 3: {
      if (arg > left) return null;
      const raw = own(bytes.subarray(r.pos, r.pos + arg));
      r.pos += arg;
      if (major === 2) return { t: "bytes", v: raw };
      try {
        return { t: "text", v: utf8Strict.decode(raw) };
      } catch {
        return null;
      }
    }
    case 4: {
      if (arg > left) return null; // each item takes at least one byte
      const items: CborValue[] = [];
      for (let i = 0; i < arg; i++) {
        const item = cborRead(bytes, r, depth + 1);
        if (item === null) return null;
        items.push(item);
      }
      return { t: "array", v: items };
    }
    case 5: {
      if (arg > left / 2) return null; // each entry takes at least two bytes
      const entries: [CborValue, CborValue][] = [];
      for (let i = 0; i < arg; i++) {
        const k = cborRead(bytes, r, depth + 1);
        if (k === null) return null;
        const v = cborRead(bytes, r, depth + 1);
        if (v === null) return null;
        entries.push([k, v]);
      }
      return { t: "map", v: entries };
    }
    default:
      return null; // tags, floats and simple values are not written by an authenticator here
  }
}

/** The argument of a head, or null for an indefinite length, a reserved value, a cut, or one past 2^53 - 1. */
function cborArgument(bytes: Uint8Array, r: { pos: number }, info: number): number | null {
  if (info < 24) return info;
  const n = info === 24 ? 1 : info === 25 ? 2 : info === 26 ? 4 : info === 27 ? 8 : 0;
  if (n === 0 || bytes.length - r.pos < n) return null;
  let x = 0;
  for (let i = 0; i < n; i++) x = x * 256 + bytes[r.pos++]!;
  return Number.isSafeInteger(x) ? x : null;
}

// ---------------------------------------------------------------------------------------------------------------
// COSE key (RFC 9052/9053) of an ES256 public key

/** The point of a P-256 public key, x and y of 32 bytes each. */
export interface P256Point {
  readonly x: Uint8Array;
  readonly y: Uint8Array;
}

/** The canonical COSE_Key {1: 2, 3: -7, -1: 1, -2: x, -3: y} (kty EC2, alg ES256, crv P-256), always 77 bytes. */
export function encodeCoseEs256(x: Uint8Array, y: Uint8Array): Uint8Array {
  if (x.length !== 32 || y.length !== 32) throw new RangeError("x and y are 32 bytes each");
  const int = (v: number): CborValue => ({ t: "int", v });
  return cborEncode({
    t: "map",
    v: [
      [int(1), int(2)],
      [int(3), int(-7)],
      [int(-1), int(1)],
      [int(-2), { t: "bytes", v: x }],
      [int(-3), { t: "bytes", v: y }],
    ],
  });
}

/**
 * The point [bytes] hold, or null unless they are exactly the canonical encoding of an ES256 P-256 key: those five
 * entries and no other, x and y of 32 bytes each. Whether the point lies on the curve is checked where it is used.
 */
export function decodeCoseEs256(bytes: Uint8Array): P256Point | null {
  const map = cborDecode(bytes);
  if (map === null || map.t !== "map" || map.v.length !== 5) return null;
  const byKey = new Map<number, CborValue>();
  for (const [k, v] of map.v) {
    if (k.t !== "int") return null;
    byKey.set(k.v, v);
  }
  const isInt = (key: number, want: number): boolean => {
    const v = byKey.get(key);
    return v !== undefined && v.t === "int" && v.v === want;
  };
  if (!isInt(1, 2) || !isInt(3, -7) || !isInt(-1, 1)) return null;
  const x = byKey.get(-2);
  const y = byKey.get(-3);
  if (x?.t !== "bytes" || y?.t !== "bytes" || x.v.length !== 32 || y.v.length !== 32) return null;
  return { x: own(x.v), y: own(y.v) };
}

// ---------------------------------------------------------------------------------------------------------------
// authenticatorData and client data

export const FLAG_UP = 0x01;
export const FLAG_UV = 0x04;
export const FLAG_BE = 0x08;
export const FLAG_BS = 0x10;
export const FLAG_AT = 0x40;
const FLAG_ED = 0x80;
const FLAG_RESERVED = 0x02 | 0x20;
const MAX_CREDENTIAL_ID = 1023;

/** The attested credential data of a creation: AAGUID (16 bytes), credential id (1 to 1023 bytes), COSE key. */
export class AttestedCredentialData {
  readonly aaguid: Uint8Array;
  readonly credentialId: Uint8Array;
  readonly coseKey: Uint8Array;

  /** Throws RangeError unless the sizes fit and [coseKey] is a canonical ES256 COSE key. */
  constructor(aaguid: Uint8Array, credentialId: Uint8Array, coseKey: Uint8Array) {
    if (aaguid.length !== 16) throw new RangeError("an AAGUID is 16 bytes");
    if (credentialId.length < 1 || credentialId.length > MAX_CREDENTIAL_ID) throw new RangeError("a credential id is 1 to 1023 bytes");
    if (decodeCoseEs256(coseKey) === null) throw new RangeError("the credential public key is not a canonical ES256 COSE key");
    this.aaguid = own(aaguid);
    this.credentialId = own(credentialId);
    this.coseKey = own(coseKey);
  }
}

export const attestedCredentialData = (aaguid: Uint8Array, credentialId: Uint8Array, coseKey: Uint8Array): AttestedCredentialData =>
  new AttestedCredentialData(aaguid, credentialId, coseKey);

/** SHA-256 of the relying party id's UTF-8 bytes, exactly as given (no case or IDNA change). */
export const rpIdHash = (rpId: string): Promise<Uint8Array> => sha256(new TextEncoder().encode(rpId));

/**
 * SHA-256(rpId) ‖ flags ‖ signCount (4 bytes, big-endian) ‖ the attested data when there is one (AAGUID ‖ credential
 * id length, 2 bytes big-endian ‖ credential id ‖ COSE key). The flags and the count are the caller's and are only
 * checked for consistency: AT set exactly when there is attested data, BS only with BE, neither a reserved bit nor
 * ED. Throws RangeError for inputs that do not fit together.
 */
export function buildAuthenticatorData(hash: Uint8Array, flags: number, signCount: number, attested: AttestedCredentialData | null): Uint8Array {
  if (hash.length !== 32) throw new RangeError("the rpId hash is 32 bytes");
  if (!Number.isInteger(flags) || flags < 0 || flags > 0xff) throw new RangeError("the flags are one byte");
  if ((flags & FLAG_RESERVED) !== 0) throw new RangeError("a reserved flag bit is set");
  if ((flags & FLAG_ED) !== 0) throw new RangeError("no extension data is written");
  if ((flags & FLAG_BS) !== 0 && (flags & FLAG_BE) === 0) throw new RangeError("BS needs BE");
  if (((flags & FLAG_AT) !== 0) !== (attested !== null)) throw new RangeError("AT is set exactly when there is attested data");
  if (!Number.isInteger(signCount) || signCount < 0 || signCount > 0xffffffff) throw new RangeError("the count is an unsigned 32-bit number");
  const head = new Uint8Array(37);
  head.set(hash, 0);
  head[32] = flags;
  new DataView(head.buffer).setUint32(33, signCount);
  if (attested === null) return head;
  const n = attested.credentialId.length;
  return concat(head, attested.aaguid, new Uint8Array([n >>> 8, n & 0xff]), attested.credentialId, attested.coseKey);
}

/** SHA-256 of the exact bytes of clientDataJSON (never parsed or rewritten here). */
export const clientDataHash = (clientDataJson: Uint8Array): Promise<Uint8Array> => sha256(clientDataJson);

/** What an assertion signs: authenticatorData ‖ SHA-256(clientDataJSON). */
export function signedBytes(authenticatorData: Uint8Array, hash: Uint8Array): Uint8Array {
  if (hash.length !== 32) throw new RangeError("the client data hash is 32 bytes");
  if (authenticatorData.length < 37) throw new RangeError("authenticator data is at least 37 bytes");
  return concat(authenticatorData, hash);
}

// ---------------------------------------------------------------------------------------------------------------
// ECDSA signatures: DER (what WebAuthn carries) and raw r ‖ s (what WebCrypto gives and takes)

const HALF = 32;

/**
 * r ‖ s (64 bytes) of a strict DER signature, or null. Only strict DER is read: short-form lengths, each integer
 * positive, non-zero, in its shortest form, at most 32 bytes of value, nothing after the sequence.
 */
export function derToRaw(der: Uint8Array): Uint8Array | null {
  if (der.length < 8 || der[0] !== 0x30) return null;
  const len = der[1]!;
  if (len >= 0x80 || len !== der.length - 2) return null;
  const out = new Uint8Array(2 * HALF);
  let pos = 2;
  for (let part = 0; part < 2; part++) {
    if (pos + 2 > der.length || der[pos] !== 0x02) return null;
    const n = der[pos + 1]!;
    pos += 2;
    if (n === 0 || n >= 0x80 || pos + n > der.length) return null;
    const first = der[pos]!;
    if ((first & 0x80) !== 0) return null; // negative
    if (first === 0 && (n === 1 || (der[pos + 1]! & 0x80) === 0)) return null; // zero, or a needless 0x00
    const start = first === 0 ? pos + 1 : pos;
    const valueLen = pos + n - start;
    if (valueLen > HALF) return null;
    out.set(der.subarray(start, pos + n), part * HALF + HALF - valueLen);
    pos += n;
  }
  return pos === der.length ? out : null;
}

/** The strict DER form of r ‖ s (64 bytes, neither half zero), or null. */
export function rawToDer(raw: Uint8Array): Uint8Array | null {
  if (raw.length !== 2 * HALF) return null;
  const r = derInteger(raw.subarray(0, HALF));
  const s = derInteger(raw.subarray(HALF));
  if (r === null || s === null) return null;
  return concat(new Uint8Array([0x30, r.length + s.length]), r, s);
}

function derInteger(value: Uint8Array): Uint8Array | null {
  let start = 0;
  while (start < value.length && value[start] === 0) start++;
  if (start === value.length) return null;
  const v = value.subarray(start);
  const pad = (v[0]! & 0x80) !== 0;
  return concat(new Uint8Array(pad ? [0x02, v.length + 1, 0] : [0x02, v.length]), v);
}

// ---------------------------------------------------------------------------------------------------------------
// P-256 PKCS#8 and keys

const PKCS8_HEAD = fromHex("308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b0201010420");
const PKCS8_MIDDLE = fromHex("a144034200" + "04");
const D_AT = 36;
const X_AT = D_AT + 32 + 6;
const PKCS8_SIZE = X_AT + 64;
/** The order n of the P-256 group: a scalar d lies in 1 until n. */
const ORDER = fromHex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551");

/**
 * A P-256 private key as PKCS#8 DER in the one 138-byte shape WebCrypto's export and OpenSSL write: version 0,
 * id-ecPublicKey with prime256v1, and inside it version 1, the 32-byte d and the public key 04 ‖ x ‖ y.
 */
export function encodePkcs8(d: Uint8Array, x: Uint8Array, y: Uint8Array): Uint8Array {
  if (d.length !== 32 || x.length !== 32 || y.length !== 32) throw new RangeError("d, x and y are 32 bytes each");
  return concat(PKCS8_HEAD, d, PKCS8_MIDDLE, x, y);
}

/** The parts of a key in exactly the shape [encodePkcs8] writes, with d in range, or null. The holder wipes d. */
export function decodePkcs8(pkcs8: Uint8Array): { d: Uint8Array; x: Uint8Array; y: Uint8Array } | null {
  if (pkcs8.length !== PKCS8_SIZE) return null;
  if (!sameBytes(pkcs8.subarray(0, D_AT), PKCS8_HEAD) || !sameBytes(pkcs8.subarray(D_AT + 32, X_AT), PKCS8_MIDDLE)) return null;
  const d = own(pkcs8.subarray(D_AT, D_AT + 32));
  if (!scalarInRange(d)) {
    d.fill(0);
    return null;
  }
  return { d, x: own(pkcs8.subarray(X_AT, X_AT + 32)), y: own(pkcs8.subarray(X_AT + 32)) };
}

/** 0 < d < n, as big-endian unsigned numbers. */
function scalarInRange(d: Uint8Array): boolean {
  if (d.length !== 32 || d.every((b) => b === 0)) return false;
  for (let i = 0; i < 32; i++) if (d[i] !== ORDER[i]) return d[i]! < ORDER[i]!;
  return false; // d == n
}

/**
 * A browser's PKCS#8 export in the 138-byte shape: [exported] itself when it already is that shape, otherwise the
 * shape written from the key's JWK (a browser that leaves the public key out or repeats the curve), or null.
 */
export async function canonicalPkcs8(exported: Uint8Array, jwk: () => Promise<JsonWebKey>): Promise<Uint8Array | null> {
  const parts = decodePkcs8(exported);
  if (parts !== null) {
    parts.d.fill(0);
    return own(exported);
  }
  const j = await jwk();
  if (j.kty !== "EC" || j.crv !== "P-256" || typeof j.d !== "string" || typeof j.x !== "string" || typeof j.y !== "string") return null;
  const d = b64Strict(j.d);
  const x = b64Strict(j.x);
  const y = b64Strict(j.y);
  if (d === null || x === null || y === null || d.length !== 32 || x.length !== 32 || y.length !== 32) {
    d?.fill(0);
    return null;
  }
  const out = encodePkcs8(d, x, y);
  d.fill(0);
  const check = decodePkcs8(out);
  if (check === null) {
    out.fill(0);
    return null;
  }
  check.d.fill(0);
  // The pair: x and y must be d's own point, or the bytes would carry another key's public half.
  if ((await importP256(out)) === null) {
    out.fill(0);
    return null;
  }
  return out;
}

const P256 = { name: "ECDSA", namedCurve: "P-256" } as const;
const ES256 = { name: "ECDSA", hash: "SHA-256" } as const;
/** What a key signs once at import, to prove its public point is its own. */
const PAIR_CHECK = new Uint8Array(32).fill(0x5a);

/** A P-256 private key ready to sign (not extractable) and its public point. */
export interface P256Key extends P256Point {
  readonly signing: CryptoKey;
}

/** A new P-256 key as 138-byte PKCS#8 with its point. The key is extractable only for this one export. */
export async function generateP256(): Promise<{ pkcs8: Uint8Array } & P256Point> {
  const pair = (await crypto.subtle.generateKey(P256, true, ["sign", "verify"])) as CryptoKeyPair;
  const exported = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
  const pkcs8 = await canonicalPkcs8(exported, () => crypto.subtle.exportKey("jwk", pair.privateKey));
  exported.fill(0);
  const parts = pkcs8 === null ? null : decodePkcs8(pkcs8);
  if (pkcs8 === null || parts === null) throw new Error("passkey key export");
  parts.d.fill(0);
  return { pkcs8, x: parts.x, y: parts.y };
}

async function importPublic(x: Uint8Array, y: Uint8Array): Promise<CryptoKey | null> {
  if (x.length !== 32 || y.length !== 32) return null;
  try {
    return await crypto.subtle.importKey("raw", own(concat(new Uint8Array([4]), x, y)), P256, false, ["verify"]);
  } catch {
    return null; // not a point on the curve
  }
}

/**
 * The key of a 138-byte PKCS#8, imported not extractable, or null: a key in another shape, d out of range, a public
 * point off the curve, or one that is not d's own (checked by signing and verifying once).
 */
export async function importP256(pkcs8: Uint8Array): Promise<P256Key | null> {
  const parts = decodePkcs8(pkcs8);
  if (parts === null) return null;
  parts.d.fill(0);
  const der = own(pkcs8);
  let signing: CryptoKey;
  try {
    signing = await crypto.subtle.importKey("pkcs8", der, P256, false, ["sign"]);
  } catch {
    return null;
  } finally {
    der.fill(0);
  }
  const pub = await importPublic(parts.x, parts.y);
  if (pub === null) return null;
  try {
    const sig = await crypto.subtle.sign(ES256, signing, own(PAIR_CHECK));
    if (!(await crypto.subtle.verify(ES256, pub, sig, own(PAIR_CHECK)))) return null;
  } catch {
    return null;
  }
  return { signing, x: parts.x, y: parts.y };
}

/** ES256 over [message] in DER. WebCrypto answers raw r ‖ s; an answer that is not a valid one throws. */
export async function signEs256(key: P256Key, message: Uint8Array): Promise<Uint8Array> {
  const raw = new Uint8Array(await crypto.subtle.sign(ES256, key.signing, own(message)));
  const der = rawToDer(raw);
  if (der === null || derToRaw(der) === null) throw new Error("passkey signature shape");
  return der;
}

/** Whether [der] (strict DER) is a valid ES256 signature of [message] by the point (x, y). */
export async function verifyEs256(x: Uint8Array, y: Uint8Array, message: Uint8Array, der: Uint8Array): Promise<boolean> {
  const raw = derToRaw(der);
  if (raw === null) return false;
  const pub = await importPublic(x, y);
  if (pub === null) return false;
  try {
    return await crypto.subtle.verify(ES256, pub, own(raw), own(message));
  } catch {
    return false;
  }
}

const SPKI_HEADER = fromHex("3059301306072a8648ce3d020106082a8648ce3d030107034200");

/** X.509 SubjectPublicKeyInfo DER of a P-256 point (what getPublicKey() answers). */
export const spkiOf = (p: P256Point): Uint8Array => concat(SPKI_HEADER, new Uint8Array([4]), p.x, p.y);

// ---------------------------------------------------------------------------------------------------------------
// The authenticator

export const ALG_ES256 = -7;
export const CREDENTIAL_ID_BYTES = 16;
export const MAX_USER_HANDLE = 64;

const AAGUID = fromHex("6d7d2a6603b5451a8df2548cef2f342a");

/** 6d7d2a66-03b5-451a-8df2-548cef2f342a, the same on every platform. */
export const passkeyAaguid = (): Uint8Array => own(AAGUID);

/**
 * What the authenticator needs of a stored passkey: its credential id, the rpId it was made for (compared exactly,
 * never normalised), the user handle, the private key as 138-byte P-256 PKCS#8, and the COSE algorithm. The caller
 * maps its vault record onto this; nothing here reads or writes the vault.
 */
export interface PasskeyKeyRecord {
  readonly credentialId: Uint8Array;
  readonly rpId: string;
  readonly userHandle: Uint8Array;
  readonly privateKeyPkcs8: Uint8Array;
  readonly alg: number;
}

/** One entry of a creation request's pubKeyCredParams. */
export interface PublicKeyCredentialParam {
  readonly type: string;
  readonly alg: number;
}

/**
 * Why a request was refused before anything was made or signed. requestShape: a field is not of the type the request
 * declares (a string, a Uint8Array, or a list of those); the shared core's types make such a request impossible, so
 * here it is judged first, before any value. The others follow in the shared core's order.
 */
export type PasskeyRequestFault = "requestShape" | "rpIdEmpty" | "userHandleSize" | "clientDataHashSize";

/**
 * A request to create a passkey. [clientDataHash] is SHA-256 of the client data JSON. [userVerified] is true only
 * when the person was verified for THIS request; an open vault alone is presence, not verification.
 */
export interface PasskeyCreateRequest {
  readonly rpId: string;
  /** Absent or null when the relying party gave no name. */
  readonly rpName?: string | null;
  readonly userHandle: Uint8Array;
  readonly userName: string;
  /** Absent or null when the relying party gave no display name. */
  readonly userDisplayName?: string | null;
  readonly pubKeyCredParams: readonly PublicKeyCredentialParam[];
  readonly excludeCredentials: readonly Uint8Array[];
  readonly clientDataHash: Uint8Array;
  readonly userVerified: boolean;
}

/**
 * created: a new passkey; the caller stores [record] with the request's names and wipes its private key afterwards.
 * attestationObject is CBOR {fmt: "none", attStmt: {}, authData}. notSupported: ES256 is not offered (WebAuthn's
 * NotSupportedError). excluded: one of the caller's records for this rpId is in the exclude list (InvalidStateError).
 */
export type PasskeyCreateOutcome =
  | {
      readonly kind: "created";
      readonly record: PasskeyKeyRecord;
      readonly publicKey: P256Point;
      readonly authenticatorData: Uint8Array;
      readonly attestationObject: Uint8Array;
      readonly publicKeySpki: Uint8Array;
    }
  | { readonly kind: "notSupported" }
  | { readonly kind: "excluded" }
  | { readonly kind: "invalid"; readonly fault: PasskeyRequestFault };

/** A sign-in request. An empty [allowCredentials] means any discoverable passkey for [rpId]. */
export interface PasskeyGetRequest {
  readonly rpId: string;
  readonly allowCredentials: readonly Uint8Array[];
  readonly clientDataHash: Uint8Array;
  readonly userVerified: boolean;
}

/**
 * signed: an assertion, [signature] ES256 in DER over authenticatorData ‖ clientDataHash. notAllowed: the record may
 * not answer this request (rpId not exactly the request's, not on a non-empty allow list, not ES256, or a credential
 * id that is not 1 to 1023 bytes, or a record field of the wrong type). invalid: a malformed request (a field of the
 * wrong type, then an empty rpId, then a hash that is not 32 bytes).
 * unusableKey: its private key cannot be read. Nothing is signed but in the first case.
 */
export type PasskeyGetOutcome =
  | {
      readonly kind: "signed";
      readonly credentialId: Uint8Array;
      readonly authenticatorData: Uint8Array;
      readonly signature: Uint8Array;
      readonly userHandle: Uint8Array;
    }
  | { readonly kind: "notAllowed" }
  | { readonly kind: "unusableKey" }
  | { readonly kind: "invalid"; readonly fault: PasskeyRequestFault };

/**
 * A record may take part only when its credential id is 1 to 1023 bytes, as the shared core refuses to build any
 * other: such a record is never offered, never signs and never declines a creation through the exclude list.
 */
const idUsable = (record: RecordFields): boolean =>
  record.credentialId.length >= 1 && record.credentialId.length <= MAX_CREDENTIAL_ID;

// The caller is plain JavaScript at run time, so the declared types are not a promise. Each field is read once, its
// type checked and a copy kept: neither a value of another type nor a later change reaches the answer.

const isObject = (v: unknown): v is Readonly<Record<string, unknown>> => typeof v === "object" && v !== null;
/** An optional name: absent or undefined is null, as the format allows ("absent or null"); another type is not one. */
const optionalText = (v: unknown): string | null | false => (v === undefined || v === null ? null : typeof v === "string" ? v : false);

/** A copy of [v] when it is a Uint8Array, else null. */
const bytesCopy = (v: unknown): Uint8Array | null => (v instanceof Uint8Array ? own(v) : null);

/** Copies of the entries of [v] when it is an array of Uint8Array, else null. */
function bytesListCopy(v: unknown): Uint8Array[] | null {
  if (!Array.isArray(v)) return null;
  const out: Uint8Array[] = [];
  for (let i = 0; i < v.length; i++) {
    const copy = bytesCopy(v[i]);
    if (copy === null) return null;
    out.push(copy);
  }
  return out;
}

/** Copies of the entries of [v] when it is an array of {type: string, alg: number}, else null. */
function paramsCopy(v: unknown): PublicKeyCredentialParam[] | null {
  if (!Array.isArray(v)) return null;
  const out: PublicKeyCredentialParam[] = [];
  for (let i = 0; i < v.length; i++) {
    const p: unknown = v[i];
    if (!isObject(p)) return null;
    const { type, alg } = p;
    if (typeof type !== "string" || typeof alg !== "number") return null;
    out.push({ type, alg });
  }
  return out;
}

/** A creation request as it stands now, every field copied, or null when a field has the wrong type. */
function createRequestCopy(request: unknown): PasskeyCreateRequest | null {
  if (!isObject(request)) return null;
  const { rpId, userName, userVerified } = request;
  const rpName = optionalText(request.rpName);
  const userDisplayName = optionalText(request.userDisplayName);
  const userHandle = bytesCopy(request.userHandle);
  const pubKeyCredParams = paramsCopy(request.pubKeyCredParams);
  const excludeCredentials = bytesListCopy(request.excludeCredentials);
  const clientDataHash = bytesCopy(request.clientDataHash);
  if (typeof rpId !== "string" || rpName === false || typeof userName !== "string" || userDisplayName === false) return null;
  if (userHandle === null || pubKeyCredParams === null || excludeCredentials === null || clientDataHash === null) return null;
  // UV only for exactly true: anything else is presence, not verification.
  const uv = userVerified === true;
  return { rpId, rpName, userHandle, userName, userDisplayName, pubKeyCredParams, excludeCredentials, clientDataHash, userVerified: uv };
}

/** A sign-in request as it stands now, every field copied, or null when a field has the wrong type. */
function getRequestCopy(request: unknown): PasskeyGetRequest | null {
  if (!isObject(request)) return null;
  const { rpId, userVerified } = request;
  const allowCredentials = bytesListCopy(request.allowCredentials);
  const clientDataHash = bytesCopy(request.clientDataHash);
  if (typeof rpId !== "string" || allowCredentials === null || clientDataHash === null) return null;
  return { rpId, allowCredentials, clientDataHash, userVerified: userVerified === true };
}

/**
 * A record's fields as they stand now. The credential id and user handle are copies; [privateKeyPkcs8] is the
 * caller's own array, not a copy, so that the key is copied only once the record may answer.
 */
interface RecordFields {
  readonly credentialId: Uint8Array;
  readonly rpId: string;
  readonly userHandle: Uint8Array;
  readonly privateKeyPkcs8: Uint8Array;
  readonly alg: number;
}

/** [record]'s fields, or null when one has the wrong type: such a record never takes part, as one with a bad id. */
function recordFields(record: unknown): RecordFields | null {
  if (!isObject(record)) return null;
  const { rpId, privateKeyPkcs8, alg } = record;
  const credentialId = bytesCopy(record.credentialId);
  const userHandle = bytesCopy(record.userHandle);
  if (typeof rpId !== "string" || !(privateKeyPkcs8 instanceof Uint8Array) || typeof alg !== "number") return null;
  if (credentialId === null || userHandle === null) return null;
  return { credentialId, rpId, userHandle, privateKeyPkcs8, alg };
}

function precheck(request: PasskeyCreateRequest, existing: readonly (RecordFields | null)[]): PasskeyCreateOutcome | null {
  if (request.rpId === "") return { kind: "invalid", fault: "rpIdEmpty" };
  if (request.userHandle.length < 1 || request.userHandle.length > MAX_USER_HANDLE) return { kind: "invalid", fault: "userHandleSize" };
  if (request.clientDataHash.length !== 32) return { kind: "invalid", fault: "clientDataHashSize" };
  // WebAuthn's order: the algorithm first, then the exclude list.
  if (!request.pubKeyCredParams.some((p) => p.type === "public-key" && p.alg === ALG_ES256)) return { kind: "notSupported" };
  const excluded = existing.some(
    (r) => r !== null && idUsable(r) && r.rpId === request.rpId && request.excludeCredentials.some((id) => sameBytes(r.credentialId, id)),
  );
  return excluded ? { kind: "excluded" } : null;
}

/**
 * Makes a new passkey for [request], or declines. [existing] are the caller's records (any rpId). The credential id
 * is 16 bytes of crypto.getRandomValues and the key a fresh P-256 key; [known] gives both instead, for known-answer
 * tests only.
 */
export async function passkeyCreate(
  request: PasskeyCreateRequest,
  existing: readonly PasskeyKeyRecord[],
  known?: { credentialId: Uint8Array; pkcs8: Uint8Array },
): Promise<PasskeyCreateOutcome> {
  // Every field used is read once and copied before the first await; the answer is built from these copies only.
  const checked = createRequestCopy(request);
  const others: unknown = existing;
  if (checked === null || !Array.isArray(others)) return { kind: "invalid", fault: "requestShape" };
  const { rpId, userHandle, userVerified } = checked;
  const declined = precheck(checked, others.map(recordFields));
  if (declined !== null) return declined;
  const credentialId = known ? own(known.credentialId) : crypto.getRandomValues(new Uint8Array(CREDENTIAL_ID_BYTES));
  const pkcs8 = known ? own(known.pkcs8) : (await generateP256()).pkcs8;
  const key = await importP256(pkcs8);
  if (key === null) {
    pkcs8.fill(0);
    throw new Error("passkey key import");
  }
  const publicKey: P256Point = { x: key.x, y: key.y };
  const attested = new AttestedCredentialData(AAGUID, credentialId, encodeCoseEs256(key.x, key.y));
  const flags = FLAG_UP | FLAG_BE | FLAG_BS | FLAG_AT | (userVerified ? FLAG_UV : 0);
  const authenticatorData = buildAuthenticatorData(await rpIdHash(rpId), flags, 0, attested);
  const attestationObject = cborEncode({
    t: "map",
    v: [
      [{ t: "text", v: "fmt" }, { t: "text", v: "none" }],
      [{ t: "text", v: "attStmt" }, { t: "map", v: [] }],
      [{ t: "text", v: "authData" }, { t: "bytes", v: authenticatorData }],
    ],
  });
  return {
    kind: "created",
    record: { credentialId, rpId, userHandle, privateKeyPkcs8: pkcs8, alg: ALG_ES256 },
    publicKey,
    authenticatorData,
    attestationObject,
    publicKeySpki: spkiOf(publicKey),
  };
}

/**
 * What [passkeyCreate] would decline [request] with before it makes anything (its own precheck, in its order: the
 * request's shape, then ES256 offered, then the exclude list against [existing]), or null when it would make one.
 * Nothing is made and no key is read: an exclude-list check before the person answers.
 */
export function passkeyCreatePrecheck(request: PasskeyCreateRequest, existing: readonly PasskeyKeyRecord[]): Exclude<PasskeyCreateOutcome, { kind: "created" }> | null {
  const checked = createRequestCopy(request);
  const others: unknown = existing;
  if (checked === null || !Array.isArray(others)) return { kind: "invalid", fault: "requestShape" };
  return precheck(checked, others.map(recordFields)) as Exclude<PasskeyCreateOutcome, { kind: "created" }> | null;
}

function allowed(request: PasskeyGetRequest, record: RecordFields): boolean {
  return (
    idUsable(record) &&
    record.rpId === request.rpId &&
    record.alg === ALG_ES256 &&
    (request.allowCredentials.length === 0 || request.allowCredentials.some((id) => sameBytes(record.credentialId, id)))
  );
}

/**
 * The records that may answer [request], in the caller's order: a credential id of 1 to 1023 bytes, rpId exactly the
 * request's, alg ES256, and, when the allow list is not empty, a credential id on it. The person picks one of these.
 * A request with a field of the wrong type offers none; a record with one is never offered.
 */
export function passkeyCandidates(request: PasskeyGetRequest, records: readonly PasskeyKeyRecord[]): PasskeyKeyRecord[] {
  const checked = getRequestCopy(request);
  const list: unknown = records;
  if (checked === null || !Array.isArray(list)) return [];
  return list.filter((r) => {
    const fields = recordFields(r);
    return fields !== null && allowed(checked, fields);
  });
}

/** Signs [request] with [chosen], after checking again that [chosen] may answer it. */
export async function passkeyGet(request: PasskeyGetRequest, chosen: PasskeyKeyRecord): Promise<PasskeyGetOutcome> {
  // Every field used is read once and copied before the first await; the answer is built from these copies only.
  const checked = getRequestCopy(request);
  if (checked === null) return { kind: "invalid", fault: "requestShape" };
  // The shared core's order: an empty rpId is a malformed request, judged before the hash size.
  if (checked.rpId === "") return { kind: "invalid", fault: "rpIdEmpty" };
  if (checked.clientDataHash.length !== 32) return { kind: "invalid", fault: "clientDataHashSize" };
  const record = recordFields(chosen);
  if (record === null || !allowed(checked, record)) return { kind: "notAllowed" };
  // The key is copied only now that the record may answer, still before the first await, and that copy is wiped
  // whatever comes next. The caller's own array is left as it is.
  const pkcs8 = own(record.privateKeyPkcs8);
  let key: P256Key | null;
  try {
    key = await importP256(pkcs8);
  } finally {
    pkcs8.fill(0);
  }
  if (key === null) return { kind: "unusableKey" };
  const flags = FLAG_UP | FLAG_BE | FLAG_BS | (checked.userVerified ? FLAG_UV : 0);
  const authenticatorData = buildAuthenticatorData(await rpIdHash(record.rpId), flags, 0, null);
  const signature = await signEs256(key, signedBytes(authenticatorData, checked.clientDataHash));
  return { kind: "signed", credentialId: record.credentialId, authenticatorData, signature, userHandle: record.userHandle };
}

// ---------------------------------------------------------------------------------------------------------------
// The page's PublicKeyCredential as WebAuthn Level 3 JSON (RegistrationResponseJSON, AuthenticationResponseJSON):
// members in their IDL order, compact, binary values as base64url without padding. [clientDataJson] is the exact
// client data JSON the request's hash was taken of.

/** The answer to a creation: transports internal and hybrid, the SPKI public key, alg -7, credProps rk true. */
export function registrationResponseJson(created: Extract<PasskeyCreateOutcome, { kind: "created" }>, clientDataJson: Uint8Array): string {
  const id = b64Encode(created.record.credentialId);
  return JSON.stringify({
    id,
    rawId: id,
    response: {
      clientDataJSON: b64Encode(clientDataJson),
      authenticatorData: b64Encode(created.authenticatorData),
      transports: ["internal", "hybrid"],
      publicKey: b64Encode(created.publicKeySpki),
      publicKeyAlgorithm: ALG_ES256,
      attestationObject: b64Encode(created.attestationObject),
    },
    authenticatorAttachment: "platform",
    clientExtensionResults: { credProps: { rk: true } },
    type: "public-key",
  });
}

/** The answer to a sign-in: the user handle is always given (every passkey here is discoverable). */
export function authenticationResponseJson(signed: Extract<PasskeyGetOutcome, { kind: "signed" }>, clientDataJson: Uint8Array): string {
  const id = b64Encode(signed.credentialId);
  return JSON.stringify({
    id,
    rawId: id,
    response: {
      clientDataJSON: b64Encode(clientDataJson),
      authenticatorData: b64Encode(signed.authenticatorData),
      signature: b64Encode(signed.signature),
      userHandle: b64Encode(signed.userHandle),
    },
    authenticatorAttachment: "platform",
    clientExtensionResults: {},
    type: "public-key",
  });
}
