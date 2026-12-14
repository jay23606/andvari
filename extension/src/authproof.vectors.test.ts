// node --test. The sign-in proof's shared vectors (spec/test-vectors/auth-proof.json) through the extension's own
// crypto.ts: the Ed25519 anchor, the sign-in key from the password and from a master key, every proof row's body hash,
// message and header, the canonical purposes and origins, and the refusal rows every client grades. The upgrade rows
// are not graded here: the extension never upgrades an account and builds no upgrade statement.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import { sha256 } from "@noble/hashes/sha2.js";
import {
  authKey,
  authSignKeypair,
  authSignSeed,
  deriveMasterKey,
  fromB64,
  PROOF_HEADER,
  proofHeader,
  proofMessage,
  purposeOf,
  signProof,
  toB64,
  type KdfParams,
} from "./crypto.ts";

const vectorsDir = fileURLToPath(new URL("../../spec/test-vectors/", import.meta.url));
const V = JSON.parse(readFileSync(vectorsDir + "auth-proof.json", "utf-8"));
const hex = (h: string) => Uint8Array.from(h.match(/../g) ?? [], (b) => parseInt(b, 16));
const fromUtf8 = (u: Uint8Array) => new TextDecoder().decode(u);

type ProofRow = { name: string; key: string; purpose: string; origin: string; subject: string; nonceB64: string; bodyB64: string; bodySha256B64: string; messageB64: string; signatureB64: string };
const proofs: ProofRow[] = V.proofs;
const base = (name: string): ProofRow => {
  const p = proofs.find((r) => r.name === name);
  assert.ok(p, `proofs row ${name}`);
  return p;
};

/** The 32-byte signing seed a proofs row's `key` names, as the vectors give it. */
function seedOf(key: string): Uint8Array {
  if (key === "chain") return fromB64(V.keys.chain.authSignSeedB64);
  if (key === "kit") return fromB64(V.keys.kit.recoverySignSeedB64);
  const mk = V.keys.mk.find((m: { name: string }) => m.name === key);
  assert.ok(mk, `keys.mk ${key}`);
  return fromB64(mk.authSignSeedB64);
}

/** The four text parts, the nonce and the body hash of a message M, read from its bytes. */
function partsOf(m: Uint8Array): { texts: string[]; nonce: Uint8Array; bodyHash: Uint8Array } {
  const texts: string[] = [];
  let at = 0;
  for (let i = 0; i < 4; i++) {
    const end = m.indexOf(0, at);
    assert.ok(end >= 0, "a message has four NUL-ended parts");
    texts.push(fromUtf8(m.slice(at, end)));
    at = end + 1;
  }
  assert.equal(m.length - at, 64, "a message ends in the nonce and the body hash");
  return { texts, nonce: m.slice(at, at + 32), bodyHash: m.slice(at + 32) };
}

test("auth-proof.json anchor: RFC 8032 TEST 1 through tweetnacl as the extension signs", () => {
  const kp = authSignKeypair(hex(V.anchor.seedHex));
  assert.equal(Buffer.from(kp.publicKey).toString("hex"), V.anchor.publicKeyHex);
  assert.equal(kp.secretKey.length, 64, "the secret is the seed and the public key, libsodium's layout");
  const sig = nacl.sign.detached(hex(V.anchor.messageHex), kp.secretKey);
  assert.equal(Buffer.from(sig).toString("hex"), V.anchor.signatureHex);
});

test("auth-proof.json keys.chain: password, master key, sign-in seed and key; the old key unchanged", () => {
  const c = V.keys.chain;
  const mk = deriveMasterKey(c.passwordUtf8, c.kdfParams as KdfParams, fromB64(c.saltB64));
  assert.equal(toB64(mk), c.mkB64);
  const seed = authSignSeed(mk);
  assert.equal(toB64(seed), c.authSignSeedB64);
  assert.equal(toB64(authSignKeypair(seed).publicKey), c.authSignPubB64);
  assert.equal(toB64(authKey(mk)), c.authKeyB64, "the old derivation is still the same bytes");
});

test("auth-proof.json keys.mk: each master key gives its sign-in seed and key", () => {
  assert.ok(V.keys.mk.length >= 2);
  for (const m of V.keys.mk) {
    const seed = authSignSeed(fromB64(m.mkB64));
    assert.equal(toB64(seed), m.authSignSeedB64, m.name);
    assert.equal(toB64(authSignKeypair(seed).publicKey), m.authSignPubB64, m.name);
  }
});

test("auth-proof.json proofs: every row's body hash, message, signature and header", () => {
  assert.equal(proofs.length, 7);
  for (const p of proofs) {
    const body = fromB64(p.bodyB64);
    const nonce = fromB64(p.nonceB64);
    assert.equal(toB64(sha256(body)), p.bodySha256B64, `${p.name}: body hash`);
    const m = proofMessage(p.purpose, p.origin, p.subject, nonce, body);
    assert.equal(toB64(m), p.messageB64, `${p.name}: message`);
    const header = signProof(authSignKeypair(seedOf(p.key)).secretKey, p.purpose, p.origin, p.subject, nonce, body);
    assert.equal(header, `${p.nonceB64}.${p.signatureB64}`, `${p.name}: header`);
    assert.equal(proofHeader(nonce, fromB64(p.signatureB64)), header, `${p.name}: header from its parts`);
  }
  assert.equal(PROOF_HEADER, "X-Andvari-Proof");
});

test("auth-proof.json canonical.purposes: the purpose each route template and its values sign for", () => {
  assert.ok(V.canonical.purposes.length >= 3);
  for (const c of V.canonical.purposes) assert.equal(purposeOf(c.method, c.template, c.params), c.purpose, c.template);
});

test("auth-proof.json canonical.origins: only the canonical origin is signed for", () => {
  const p = base("login");
  const args = [fromB64(p.nonceB64), fromB64(p.bodyB64)] as const;
  for (const o of V.canonical.origins) {
    if (o.expect === "ok") assert.equal(toB64(proofMessage(p.purpose, o.origin, p.subject, ...args)), p.messageB64, o.origin);
    else assert.throws(() => proofMessage(p.purpose, o.origin, p.subject, ...args), undefined, `${o.origin} is not signed for`);
  }
});

test("auth-proof.json refuse rows graded by all: rebuilt here, none is the base row's message and signature", () => {
  const rows = V.refuse.rows.filter((r: { graders: string }) => r.graders === "all");
  assert.equal(rows.length, 12);
  for (const r of rows) {
    const b = base(r.base);
    const presented = fromB64(r.messageB64);
    // Rebuild the row's message from its own parts with this engine; the body is the row's when it names one, else the base's.
    const parts = partsOf(presented);
    const body = r.bodyB64 !== undefined ? fromB64(r.bodyB64) : fromB64(b.bodyB64);
    assert.equal(parts.texts[0], "andvari/v2|auth-proof", r.name);
    const rebuilt = proofMessage(parts.texts[1]!, parts.texts[2]!, parts.texts[3]!, parts.nonce, body);
    assert.equal(toB64(rebuilt), r.messageB64, `${r.name}: the same message from its parts`);
    // What this engine signs for the row's message with the base row's key.
    const ours = nacl.sign.detached(rebuilt, authSignKeypair(seedOf(b.key)).secretKey);
    const sameMessage = r.messageB64 === b.messageB64;
    const sameSignature = r.signatureB64 === toB64(ours);
    const sameKey = r.publicKeyB64 === toB64(authSignKeypair(seedOf(b.key)).publicKey);
    assert.ok(!(sameMessage && sameSignature && sameKey), `${r.name}: differs from the base row`);
    if (!sameMessage) assert.notEqual(toB64(ours), b.signatureB64, `${r.name}: a changed message gets another signature`);
    if (r.signedMessageB64 !== undefined) assert.notEqual(toB64(rebuilt), r.signedMessageB64, `${r.name}: an empty body is hashed, never sent as zeros`);
    if (r.signedBy === "kit") {
      assert.equal(r.signatureB64, toB64(nacl.sign.detached(rebuilt, authSignKeypair(seedOf("kit")).secretKey)), `${r.name}: the kit key's signature`);
      assert.notEqual(r.signatureB64, toB64(ours), `${r.name}: is not the sign-in key's`);
    }
  }
});

test("a proof is made only from a 32-byte nonce, a 64-byte signature and ASCII parts", () => {
  const p = base("login");
  const body = fromB64(p.bodyB64);
  const nonce = fromB64(p.nonceB64);
  for (const n of [31, 33, 0]) assert.throws(() => proofMessage(p.purpose, p.origin, p.subject, new Uint8Array(n), body), undefined, `nonce of ${n}`);
  assert.throws(() => proofHeader(new Uint8Array(31), new Uint8Array(64)));
  assert.throws(() => proofHeader(nonce, new Uint8Array(63)));
  assert.throws(() => proofMessage("log\u0000in", p.origin, p.subject, nonce, body), undefined, "a NUL in a part");
  assert.throws(() => proofMessage(p.purpose, p.origin, "p\u00e9rson@example.org", nonce, body), undefined, "a part that is not ASCII");
  assert.throws(() => proofMessage("", p.origin, p.subject, nonce, body), undefined, "an empty part");
});
