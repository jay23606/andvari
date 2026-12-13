// The hybrid seal of spec 01 section 6.8 (id 0x02, X25519 + ML-KEM-768), written again here from the
// specification text alone, for the grant vectors. It is a second, independent composition of the seal:
// X25519 from @noble/curves, HKDF-SHA-256 from @noble/hashes and XChaCha20-Poly1305 from @noble/ciphers
// (the pinned versions of this oracle), and ML-KEM-768 from the pure-Python FIPS 203 in
// tools/hybrid-vectors/python (no package, no andvari code). It imports nothing of the Kotlin, web or
// extension engines, nor the Python seal of tools/hybrid-vectors.
//
// Before it is trusted, proveOnHybridSealFile() reproduces every seal row of
// spec/test-vectors/hybrid-seal.json byte for byte and gives every open row of that file its verdict.
//
// The ephemeral X25519 secret and the ML-KEM message are inputs here: an oracle needs fixed values to
// write bytes that reproduce. No shipped sealer takes either (spec 01 section 6.8).

import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { hkdf } from '@noble/hashes/hkdf.js';
import { sha256 as nobleSha256 } from '@noble/hashes/sha2.js';
import { x25519 } from '@noble/curves/ed25519.js';
import { xchacha20poly1305 } from '@noble/ciphers/chacha.js';
import { concat, hex, unhex, utf8, bytesEqual } from './bytes.mjs';
import { kemSeedOf } from './accountkem.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
export const pythonDir = path.resolve(here, '../../../hybrid-vectors/python');

export const ID = 0x02;
export const OLD_ID = 0x01;
export const LABEL = 'andvari/v2|seal|x25519mlkem768';
export const PURPOSES = ['grant', 'recovery-copy', 'recovery-answer', 'device-link-outer'];
export const EPH_BYTES = 32;
export const CT_BYTES = 1088;
export const TAG_BYTES = 16;
export const OVERHEAD = 1 + EPH_BYTES + CT_BYTES + TAG_BYTES; // 1,137
export const AT_EPH = 1;
export const AT_CT = 1 + EPH_BYTES; // 33
export const AT_AEAD = 1 + EPH_BYTES + CT_BYTES; // 1,121
export const EK_BYTES = 1184;
export const DK_BYTES = 2400;

// ---- ML-KEM-768 through the pure-Python FIPS 203 (one small program per call, answers cached) ----

const KEM = [
  'import sys, json',
  'sys.path.insert(0, sys.argv[1])',
  'import mlkem768',
  'q = json.loads(sys.stdin.read())',
  'op = q["op"]',
  'if op == "keygen":',
  '    ek, dk = mlkem768.keygen_from_seed(bytes.fromhex(q["seed"]))',
  '    print(json.dumps({"ek": ek.hex(), "dk": dk.hex()}))',
  'elif op == "encaps":',
  '    k, c = mlkem768.encaps_internal(bytes.fromhex(q["ek"]), bytes.fromhex(q["m"]))',
  '    print(json.dumps({"ss": k.hex(), "ct": c.hex()}))',
  'elif op == "decaps":',
  '    k = mlkem768.decaps_internal(bytes.fromhex(q["dk"]), bytes.fromhex(q["ct"]))',
  '    print(json.dumps({"ss": k.hex()}))',
  'elif op == "ekcheck":',
  '    print(json.dumps({"ok": bool(mlkem768.ek_passes_checks(bytes.fromhex(q["ek"])))}))',
  'else:',
  '    raise SystemExit("unknown op")',
].join('\n');

const answers = new Map();

function kem(query) {
  const key = JSON.stringify(query);
  if (!answers.has(key)) {
    const run = spawnSync('python3', ['-I', '-c', KEM, pythonDir], { input: key, encoding: 'utf8', maxBuffer: 1 << 24 });
    if (run.status !== 0) throw new Error(`hybridseal: the FIPS 203 ${query.op} failed: ${run.stderr}`);
    answers.set(key, JSON.parse(run.stdout));
  }
  return answers.get(key);
}

const mustHex = (s, n, what) => {
  const b = unhex(s);
  if (b === null || b.length !== n) throw new Error(`hybridseal: ${what} is not ${n} bytes`);
  return b;
};

/** FIPS 203 section 7.2 on an encapsulation key: 1,184 bytes and every 12-bit coefficient below 3,329. */
export function ekPasses(ek) {
  if (!(ek instanceof Uint8Array) || ek.length !== EK_BYTES) return false;
  return kem({ op: 'ekcheck', ek: hex(ek) }).ok === true;
}

/** The ML-KEM-768 pair of a 64-byte seed d || z. */
export function kemPairFromSeed(seed64) {
  const a = kem({ op: 'keygen', seed: hex(seed64) });
  return { ek: mustHex(a.ek, EK_BYTES, 'ek'), dk: mustHex(a.dk, DK_BYTES, 'dk') };
}

/** The account's ML-KEM-768 pair from its identity seed (spec 01 section 5.6). */
export function accountKemPair(identitySeed) {
  return kemPairFromSeed(kemSeedOf(identitySeed));
}

function encaps(ek, m) {
  const a = kem({ op: 'encaps', ek: hex(ek), m: hex(m) });
  return { ssK: mustHex(a.ss, 32, 'ssK'), ct: mustHex(a.ct, CT_BYTES, 'ct') };
}

function decaps(dk, ct) {
  return mustHex(kem({ op: 'decaps', dk: hex(dk), ct: hex(ct) }).ss, 32, 'ssK');
}

// ---- the seal ----

const sha256 = (b) => nobleSha256(b);

/** The info of step 5: label, one zero byte, ct, eph, SHA-256(ek), pkX, the purpose's ASCII. Raw bytes. */
export function infoOf(ct, eph, ek, pkX, purpose) {
  return concat(utf8(LABEL), new Uint8Array([0]), ct, eph, sha256(ek), pkX, utf8(purpose));
}

/** The associated data of step 6: the id byte, then the purpose's ASCII. */
export function adOf(purpose, id = ID) {
  return concat(new Uint8Array([id]), utf8(purpose));
}

function keyAndNonce(ssK, ssX, info) {
  const okm = hkdf(nobleSha256, concat(ssK, ssX), undefined, info, 56);
  return { key: okm.slice(0, 32), nonce: okm.slice(32, 56) };
}

/** X25519 with an all-zero result refused (noble throws for it); null for a refusal. */
function dh(secret, pub) {
  try {
    const out = x25519.scalarMult(secret, pub);
    return out.every((b) => b === 0) ? null : out;
  } catch {
    return null;
  }
}

/**
 * Steps 1 to 7 of the seal, with the ephemeral X25519 secret [ephPriv] (raw, RFC 7748: eph = X25519(ephPriv, 9))
 * and the ML-KEM message [m] given. [anchorEkSha256] is what the purpose's anchor covers: a key that does not hash
 * to it, and a key FIPS 203 refuses, are not sealed to (spec 01 section 6.8 "Recipient keys", step 1).
 * Returns { blob } or { refused: 'ek_not_anchored' | 'ek_input' | 'recipient_key' | 'purpose' }.
 */
export function seal({ purpose, pkX, ek, anchorEkSha256, plaintext, ephPriv, m }) {
  if (!PURPOSES.includes(purpose)) return { refused: 'purpose' };
  if (!(anchorEkSha256 instanceof Uint8Array) || anchorEkSha256.length !== 32) return { refused: 'ek_not_anchored' };
  if (!(ek instanceof Uint8Array) || !bytesEqual(sha256(ek), anchorEkSha256)) return { refused: 'ek_not_anchored' };
  if (!ekPasses(ek)) return { refused: 'ek_input' };
  if (!(pkX instanceof Uint8Array) || pkX.length !== 32) return { refused: 'recipient_key' };
  const { ssK, ct } = encaps(ek, m);
  const eph = x25519.scalarMultBase(ephPriv);
  const ssX = dh(ephPriv, pkX);
  if (ssX === null) return { refused: 'recipient_key' };
  const { key, nonce } = keyAndNonce(ssK, ssX, infoOf(ct, eph, ek, pkX, purpose));
  const aead = xchacha20poly1305(key, nonce, adOf(purpose)).encrypt(plaintext);
  return { blob: concat(new Uint8Array([ID]), eph, ct, aead) };
}

/**
 * The open, in the order of spec 01 section 6.8: the id byte (section 6.7), the minimum length, Decaps, X25519 with
 * an all-zero result refused, HKDF with the reader's own pkX and ek, the AEAD. Every failure after the id is the one
 * verdict unopenable. Returns { verdict: 'opens', plaintext } or { verdict }.
 */
export function open({ purpose, skX, pkX, dk, ek, blob }) {
  if (!PURPOSES.includes(purpose)) throw new Error('hybridseal: not a purpose: ' + purpose);
  if (blob.length === 0) return { verdict: 'needs_newer_andvari' };
  if (blob[0] === OLD_ID) return { verdict: 'old_seal' };
  if (blob[0] !== ID) return { verdict: 'needs_newer_andvari' };
  if (blob.length < OVERHEAD) return { verdict: 'unopenable' };
  const eph = blob.slice(AT_EPH, AT_CT);
  const ct = blob.slice(AT_CT, AT_AEAD);
  const ssK = decaps(dk, ct);
  const ssX = dh(skX, eph);
  if (ssX === null) return { verdict: 'unopenable' };
  const { key, nonce } = keyAndNonce(ssK, ssX, infoOf(ct, eph, ek, pkX, purpose));
  try {
    const plaintext = xchacha20poly1305(key, nonce, adOf(purpose)).decrypt(blob.slice(AT_AEAD));
    return { verdict: 'opens', plaintext };
  } catch {
    return { verdict: 'unopenable' };
  }
}

// ---- the proof on the existing file ----

/** The SHA-256 of the pure-Python ML-KEM source this oracle runs. */
export function mlkemSourceSha256() {
  return hex(sha256(fs.readFileSync(path.join(pythonDir, 'mlkem768.py'))));
}

/**
 * Reproduces every seal row of hybrid-seal.json (written by another oracle) byte for byte, and gives every open row
 * of it the verdict it names (and the plaintext of each row that opens). Returns { failures, seals, opens }.
 */
export function proveOnHybridSealFile(vectorDir) {
  const failures = [];
  const doc = JSON.parse(fs.readFileSync(path.join(vectorDir, 'hybrid-seal.json'), 'utf8'));
  const b = (s) => {
    const out = unhex(s);
    if (out === null) throw new Error('hybrid-seal.json: not hex');
    return out;
  };
  const recipients = new Map(doc.recipients.map((r) => [r.name, { skX: b(r.skX), pkX: b(r.pkX), ek: b(r.ek), dk: b(r.dk), kemSeed: b(r.kemSeed) }]));
  for (const r of recipients.values()) {
    const pair = kemPairFromSeed(r.kemSeed);
    if (!bytesEqual(pair.ek, r.ek) || !bytesEqual(pair.dk, r.dk)) failures.push('hybrid-seal.json: a recipient pair is not what its seed gives');
    if (!bytesEqual(x25519.scalarMultBase(r.skX), r.pkX)) failures.push('hybrid-seal.json: a recipient pkX is not what its skX gives');
  }
  let seals = 0;
  for (const row of doc.seal) {
    const rc = recipients.get(row.recipient);
    const out = seal({ purpose: row.purpose, pkX: rc.pkX, ek: rc.ek, anchorEkSha256: sha256(rc.ek), plaintext: b(row.plaintext), ephPriv: b(row.ephPriv), m: b(row.m) });
    if (!out.blob || hex(out.blob) !== row.blob) failures.push(`hybrid-seal.json seal "${row.name}": not reproduced`);
    seals++;
  }
  let opens = 0;
  for (const row of doc.open) {
    const k = row.keys;
    const out = open({
      purpose: row.purpose, skX: recipients.get(k.skX).skX, pkX: recipients.get(k.pkX).pkX,
      dk: recipients.get(k.dk).dk, ek: recipients.get(k.ek).ek, blob: b(row.blob),
    });
    if (out.verdict !== row.expect) failures.push(`hybrid-seal.json open "${row.name}": ${out.verdict}, the file says ${row.expect}`);
    else if (out.verdict === 'opens' && hex(out.plaintext) !== row.plaintext) failures.push(`hybrid-seal.json open "${row.name}": another plaintext`);
    opens++;
  }
  return { failures, seals, opens };
}
