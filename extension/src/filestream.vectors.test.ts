// node --test. The extension's file codec (filestream.ts) against spec/test-vectors/secretstream.json: every stream
// opens to its plaintext, sealing the plaintext behind the same header gives the same ciphertext byte for byte, every
// tampered stream is refused, and a whole body sealed here opens here and under no other key.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fromB64, toB64 } from "./crypto.ts";
import { FILE_CHUNK_BYTES, FILE_CHUNK_OVERHEAD, FILE_HEADER_BYTES, openFileBody, openFileStream, sealFileBody, sealFileStream } from "./filestream.ts";

const v = JSON.parse(readFileSync(new URL("../../spec/test-vectors/secretstream.json", import.meta.url), "utf-8"));
const key = fromB64(v.keyB64);

test("every vector stream opens to its plaintext", () => {
  assert.ok(v.streams.length > 0);
  for (const s of v.streams) {
    const out = openFileStream(key, fromB64(s.headerB64), (s.chunksCipherB64 as string[]).map(fromB64));
    assert.ok(out !== null, "a vector stream opens");
    assert.deepEqual(out.map(toB64), (s.chunksPlainB64 as string[]).map((c) => toB64(fromB64(c))));
  }
});

test("sealing a vector's plaintext behind its header gives its ciphertext byte for byte", () => {
  for (const s of v.streams) {
    const sealed = sealFileStream(key, fromB64(s.headerB64), (s.chunksPlainB64 as string[]).map(fromB64));
    assert.deepEqual(sealed.map(toB64), (s.chunksCipherB64 as string[]).map((c) => toB64(fromB64(c))));
  }
});

test("every tampered vector stream is refused", () => {
  assert.ok(v.reject.length > 0);
  for (const r of v.reject) assert.equal(openFileStream(key, fromB64(r.headerB64), (r.chunksCipherB64 as string[]).map(fromB64)), null, r.reason);
});

test("a whole body, one chunk and two, opens under its key to its bytes and under no other key", () => {
  for (const n of [1, 1_234, FILE_CHUNK_BYTES, FILE_CHUNK_BYTES + 1, 70_000]) {
    const plain = Uint8Array.from({ length: n }, (_, i) => (i * 13 + 5) & 0xff);
    const k = crypto.getRandomValues(new Uint8Array(32));
    const body = sealFileBody(plain, k);
    const chunks = Math.ceil(n / FILE_CHUNK_BYTES);
    assert.equal(body.length, FILE_HEADER_BYTES + n + chunks * FILE_CHUNK_OVERHEAD, `${n} bytes: the stored length`);
    assert.deepEqual(openFileBody(body, k), plain, `${n} bytes: opens to its bytes`);
    assert.equal(openFileBody(body, crypto.getRandomValues(new Uint8Array(32))), null, `${n} bytes: another key opens nothing`);
    const cut = body.slice(0, body.length - 1);
    assert.equal(openFileBody(cut, k), null, `${n} bytes: a body cut short opens nothing`);
  }
});
