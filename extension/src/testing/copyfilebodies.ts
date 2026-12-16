// Test support for the conflict-copy-with-files tests (conflictcopyfiles.*.harness.test.ts). Not a test file, not
// bundled, not type-checked (tsconfig excludes src/testing). This is rig, NOT a seam.
//
// A file body as spec 02 section 6 stores it: a 24-byte header, then the plaintext in 64 KiB chunks, each sealed with
// crypto_secretstream_xchacha20poly1305 (tag MESSAGE, the last one FINAL), each chunk 17 bytes longer than its
// plaintext. The extension has no file code of its own, so the tests seal the originals and open the copy's files with
// this one, built from the @noble/ciphers primitives the extension already ships. A rig control opens every stream of
// spec/test-vectors/secretstream.json with it and refuses every tampered one, so it is the format the other clients
// write, not a private one.
//
// This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
import { chacha20, hchacha } from "@noble/ciphers/chacha.js";
import { poly1305 } from "@noble/ciphers/_poly1305.js";

export const HEADER_BYTES = 24;
export const CHUNK = 65_536;
export const ABYTES = 17;
export const TAG_MESSAGE = 0;
export const TAG_FINAL = 3;
const TAG_REKEY = 2;

const SIGMA = new Uint32Array([0x61707865, 0x3320646e, 0x79622d32, 0x6b206574]);

type State = { k: Uint8Array; nonce: Uint8Array };

/** Little-endian words of [b] (a copy, so the view is aligned). */
function words(b: Uint8Array): Uint32Array {
  return new Uint32Array(Uint8Array.from(b).buffer);
}

function hchacha20(key: Uint8Array, nonce16: Uint8Array): Uint8Array {
  const out = new Uint32Array(8);
  hchacha(SIGMA, words(key), words(nonce16), out);
  return new Uint8Array(out.buffer);
}

function le64(n: number): Uint8Array {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setBigUint64(0, BigInt(n), true);
  return b;
}

function concat(parts: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

function init(key: Uint8Array, header: Uint8Array): State {
  const nonce = new Uint8Array(12);
  nonce[0] = 1; // the counter starts at 1
  nonce.set(header.subarray(16, 24), 4);
  return { k: hchacha20(key, header.subarray(0, 16)), nonce };
}

function rekey(s: State): void {
  const both = chacha20(s.k, s.nonce, concat([s.k, s.nonce.subarray(4, 12)]), undefined, 0);
  s.k = both.slice(0, 32);
  s.nonce.set(both.subarray(32, 40), 4);
  s.nonce.set([1, 0, 0, 0], 0);
}

function step(s: State, mac: Uint8Array, tag: number): void {
  for (let i = 0; i < 8; i++) s.nonce[4 + i]! ^= mac[i]!;
  let carry = 1;
  for (let i = 0; i < 4 && carry; i++) {
    const v = s.nonce[i]! + carry;
    s.nonce[i] = v & 0xff;
    carry = v >> 8;
  }
  if ((tag & TAG_REKEY) !== 0 || (s.nonce[0] === 0 && s.nonce[1] === 0 && s.nonce[2] === 0 && s.nonce[3] === 0)) rekey(s);
}

/** The MAC over one chunk as the construction defines it (no associated data). */
function macOf(s: State, block: Uint8Array, c: Uint8Array): Uint8Array {
  const polyKey = chacha20(s.k, s.nonce, new Uint8Array(64), undefined, 0).subarray(0, 32);
  // The construction pads the ciphertext with (0x10 - 64 + mlen) & 0xf zero bytes, which is mlen mod 16.
  return poly1305(concat([block, c, new Uint8Array(c.length % 16), le64(0), le64(64 + c.length)]), polyKey);
}

function push(s: State, m: Uint8Array, tag: number): Uint8Array {
  const tagBlock = new Uint8Array(64);
  tagBlock[0] = tag;
  const block = chacha20(s.k, s.nonce, tagBlock, undefined, 1);
  const c = chacha20(s.k, s.nonce, m, undefined, 2);
  const mac = macOf(s, block, c);
  const out = concat([block.subarray(0, 1), c, mac]);
  step(s, mac, tag);
  return out;
}

function pull(s: State, chunk: Uint8Array): { m: Uint8Array; tag: number } | null {
  if (chunk.length < ABYTES) return null;
  const first = new Uint8Array(64);
  first[0] = chunk[0]!;
  const block = chacha20(s.k, s.nonce, first, undefined, 1);
  const tag = block[0]!;
  block[0] = chunk[0]!;
  const c = chunk.subarray(1, chunk.length - 16);
  const mac = macOf(s, block, c);
  const given = chunk.subarray(chunk.length - 16);
  let diff = 0;
  for (let i = 0; i < 16; i++) diff |= mac[i]! ^ given[i]!;
  if (diff !== 0) return null;
  const m = chacha20(s.k, s.nonce, c, undefined, 2);
  step(s, mac, tag);
  return { m, tag };
}

/** The plaintext chunks of a stream given chunk by chunk, or null where any chunk does not open, or FINAL is misplaced. */
export function openStream(key: Uint8Array, header: Uint8Array, chunks: Uint8Array[]): Uint8Array[] | null {
  if (key.length !== 32 || header.length !== HEADER_BYTES || chunks.length === 0) return null;
  const s = init(key, header);
  const out: Uint8Array[] = [];
  for (let i = 0; i < chunks.length; i++) {
    const r = pull(s, chunks[i]!);
    if (r === null) return null;
    if (r.tag !== (i === chunks.length - 1 ? TAG_FINAL : TAG_MESSAGE)) return null;
    out.push(r.m);
  }
  return out;
}

/** A file body as stored: a fresh header, then [plain] sealed in 64 KiB chunks under [fileKey]. */
export function sealFile(plain: Uint8Array, fileKey: Uint8Array): Uint8Array {
  if (plain.length === 0 || fileKey.length !== 32) throw new Error("rig: a file body needs bytes and a 32-byte key");
  const header = crypto.getRandomValues(new Uint8Array(HEADER_BYTES));
  const s = init(fileKey, header);
  const parts: Uint8Array[] = [header];
  for (let at = 0; at < plain.length; at += CHUNK) {
    const end = Math.min(at + CHUNK, plain.length);
    parts.push(push(s, plain.subarray(at, end), end === plain.length ? TAG_FINAL : TAG_MESSAGE));
  }
  return concat(parts);
}

/** The plaintext of a stored file body opened under [fileKey], or null where it does not open whole. */
export function openFile(body: Uint8Array, fileKey: Uint8Array): Uint8Array | null {
  if (body.length <= HEADER_BYTES + ABYTES) return null;
  const header = body.subarray(0, HEADER_BYTES);
  const rest = body.subarray(HEADER_BYTES);
  const chunks: Uint8Array[] = [];
  for (let at = 0; at < rest.length; at += CHUNK + ABYTES) chunks.push(rest.subarray(at, Math.min(at + CHUNK + ABYTES, rest.length)));
  const plain = openStream(fileKey, header, chunks);
  return plain === null ? null : concat(plain);
}
