/**
 * A file body as spec 02 section 6 stores it: a 24-byte header, then the plaintext in 64 KiB chunks, each sealed with
 * crypto_secretstream_xchacha20poly1305 (tag MESSAGE, the last one FINAL), each chunk 17 bytes longer than its
 * plaintext. The extension reads and writes files only to copy them into a conflict copy (background.ts): a source
 * file is opened under its own key and sealed again under a key minted for the copy. Built on the @noble/ciphers
 * primitives the extension already ships (no other package); filestream.vectors.test.ts pins it to
 * spec/test-vectors/secretstream.json, opening and sealing.
 */
import { chacha20, hchacha } from "@noble/ciphers/chacha.js";
import { poly1305 } from "@noble/ciphers/_poly1305.js";

export const FILE_HEADER_BYTES = 24;
export const FILE_CHUNK_BYTES = 65_536;
export const FILE_CHUNK_OVERHEAD = 17;
const TAG_MESSAGE = 0;
const TAG_REKEY = 2;
const TAG_FINAL = 3;

const SIGMA = new Uint32Array([0x61707865, 0x3320646e, 0x79622d32, 0x6b206574]);

type StreamState = { k: Uint8Array; nonce: Uint8Array };

function words(b: Uint8Array): Uint32Array {
  return new Uint32Array(Uint8Array.from(b).buffer);
}

function concat(parts: readonly Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

function le64(n: number): Uint8Array {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setBigUint64(0, BigInt(n), true);
  return b;
}

function initState(key: Uint8Array, header: Uint8Array): StreamState {
  const k = new Uint32Array(8);
  hchacha(SIGMA, words(key), words(header.subarray(0, 16)), k);
  const nonce = new Uint8Array(12);
  nonce[0] = 1; // the counter starts at 1
  nonce.set(header.subarray(16, 24), 4);
  return { k: new Uint8Array(k.buffer), nonce };
}

function rekey(s: StreamState): void {
  const both = chacha20(s.k, s.nonce, concat([s.k, s.nonce.subarray(4, 12)]), undefined, 0);
  s.k = both.slice(0, 32);
  s.nonce.set(both.subarray(32, 40), 4);
  s.nonce.set([1, 0, 0, 0], 0);
}

function advance(s: StreamState, mac: Uint8Array, tag: number): void {
  for (let i = 0; i < 8; i++) s.nonce[4 + i]! ^= mac[i]!;
  let carry = 1;
  for (let i = 0; i < 4 && carry; i++) {
    const v = s.nonce[i]! + carry;
    s.nonce[i] = v & 0xff;
    carry = v >> 8;
  }
  if ((tag & TAG_REKEY) !== 0 || (s.nonce[0] === 0 && s.nonce[1] === 0 && s.nonce[2] === 0 && s.nonce[3] === 0)) rekey(s);
}

/** The construction's MAC over one chunk (no associated data): the tag block, the ciphertext padded to 16, the lengths. */
function macOf(s: StreamState, block: Uint8Array, c: Uint8Array): Uint8Array {
  const polyKey = chacha20(s.k, s.nonce, new Uint8Array(64), undefined, 0).subarray(0, 32);
  return poly1305(concat([block, c, new Uint8Array(c.length % 16), le64(0), le64(64 + c.length)]), polyKey);
}

function pushChunk(s: StreamState, m: Uint8Array, tag: number): Uint8Array {
  const tagBlock = new Uint8Array(64);
  tagBlock[0] = tag;
  const block = chacha20(s.k, s.nonce, tagBlock, undefined, 1);
  const c = chacha20(s.k, s.nonce, m, undefined, 2);
  const mac = macOf(s, block, c);
  const out = concat([block.subarray(0, 1), c, mac]);
  advance(s, mac, tag);
  return out;
}

function pullChunk(s: StreamState, chunk: Uint8Array): { m: Uint8Array; tag: number } | null {
  if (chunk.length < FILE_CHUNK_OVERHEAD) return null;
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
  advance(s, mac, tag);
  return { m, tag };
}

/** The plaintext chunks of a stream given chunk by chunk under [key] and [header]; null where a chunk does not open, or
 *  the FINAL tag is not on the last chunk alone. */
export function openFileStream(key: Uint8Array, header: Uint8Array, chunks: readonly Uint8Array[]): Uint8Array[] | null {
  if (key.length !== 32 || header.length !== FILE_HEADER_BYTES || chunks.length === 0) return null;
  const s = initState(key, header);
  const out: Uint8Array[] = [];
  for (let i = 0; i < chunks.length; i++) {
    const r = pullChunk(s, chunks[i]!);
    if (r === null || r.tag !== (i === chunks.length - 1 ? TAG_FINAL : TAG_MESSAGE)) return null;
    out.push(r.m);
  }
  return out;
}

/** [chunks] sealed under [key] behind [header], the last one FINAL: the stream's chunks as stored after the header. */
export function sealFileStream(key: Uint8Array, header: Uint8Array, chunks: readonly Uint8Array[]): Uint8Array[] {
  if (key.length !== 32 || header.length !== FILE_HEADER_BYTES || chunks.length === 0) throw new Error("a file stream needs a 32-byte key, its header and a chunk");
  const s = initState(key, header);
  return chunks.map((m, i) => pushChunk(s, m, i === chunks.length - 1 ? TAG_FINAL : TAG_MESSAGE));
}

/** A stored file body of [plain] under [fileKey]: a fresh header, then the plaintext in 64 KiB chunks. */
export function sealFileBody(plain: Uint8Array, fileKey: Uint8Array): Uint8Array {
  return sealFileBodyUnder(plain, fileKey, crypto.getRandomValues(new Uint8Array(FILE_HEADER_BYTES)));
}

/** A stored file body of [plain] under [fileKey] behind [header]: the same plaintext, key and header give the very same
 *  bytes, so a body sealed again for a retry is the body sent before. The caller never puts two plaintexts behind one
 *  header under one key (that would reuse the stream). */
export function sealFileBodyUnder(plain: Uint8Array, fileKey: Uint8Array, header: Uint8Array): Uint8Array {
  if (plain.length === 0) throw new Error("a file body holds at least one byte");
  if (header.length !== FILE_HEADER_BYTES) throw new Error("a file header is 24 bytes");
  const chunks: Uint8Array[] = [];
  for (let at = 0; at < plain.length; at += FILE_CHUNK_BYTES) chunks.push(plain.subarray(at, Math.min(at + FILE_CHUNK_BYTES, plain.length)));
  return concat([header, ...sealFileStream(fileKey, header, chunks)]);
}

/** The plaintext of a stored file body opened under [fileKey]; null where it does not open whole. */
export function openFileBody(body: Uint8Array, fileKey: Uint8Array): Uint8Array | null {
  if (body.length <= FILE_HEADER_BYTES + FILE_CHUNK_OVERHEAD) return null;
  const rest = body.subarray(FILE_HEADER_BYTES);
  const chunks: Uint8Array[] = [];
  for (let at = 0; at < rest.length; at += FILE_CHUNK_BYTES + FILE_CHUNK_OVERHEAD) chunks.push(rest.subarray(at, Math.min(at + FILE_CHUNK_BYTES + FILE_CHUNK_OVERHEAD, rest.length)));
  const plain = openFileStream(fileKey, body.subarray(0, FILE_HEADER_BYTES), chunks);
  return plain === null ? null : concat(plain);
}
