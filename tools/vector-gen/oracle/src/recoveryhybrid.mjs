// The recovery copies under the hybrid seal (spec 04 sections 1, 3, 4 and 7; spec 01 section 6.8): the
// recovery key set (the X25519 key and the ML-KEM-768 key of one sheet seed), the recovery fingerprint
// over both keys, the request code over both request keys, the recovery copy sealed under the purpose
// recovery-copy, the version-4 answer sealed under recovery-answer, and their openers. Written from the
// specification text alone; every choice the text leaves open is marked CHOICE.
//
// ML-KEM and the hybrid seal are the pure-Python FIPS 203 and seal in tools/hybrid-vectors/python, run
// through recoveryhybrid_kem.py by path; nothing here imports andvari code.

import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64u, unb64u, hex, unhex, bytesEqual, latin1, utf8 } from './bytes.mjs';
import { sha256, hkdfSha256, boxKeypairFromSeed, edPubToX25519, envelopeOpen } from './prims.mjs';
import { emailNorm } from './grammar.mjs';
import { MAGIC, signerMapsTo, signatureValid } from './frame.mjs';
import { parseFrameV, signedV, COPY_READER, ANSWER_READER } from './versioned.mjs';
import { accountF3, identitySeedAd, emailB64Of, UNANCHORED_ACK } from './recoverycopy.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const pythonDir = path.resolve(here, '../../../hybrid-vectors/python');
const bridge = path.join(here, 'recoveryhybrid_kem.py');

function py(...args) {
  const run = spawnSync('python3', ['-I', bridge, pythonDir, ...args], { encoding: 'utf8', maxBuffer: 1 << 24 });
  if (run.status !== 0) throw new Error('recoveryhybrid: the FIPS 203 bridge failed: ' + run.stderr);
  return run.stdout.trim();
}
const hx = (b) => (b.length === 0 ? '-' : hex(b));

export const PURPOSE_COPY = 'recovery-copy';
export const PURPOSE_ANSWER = 'recovery-answer';
export const ANSWER_TOKEN_VERSION = '4';
export const OVERHEAD = 1137;

/** E: the unpadded base64url length of the emailNorm, ceil(4n / 3). */
export const emailChars = (norm) => b64u(utf8(norm)).length;
/** spec 04 section 3: a copy is exactly 1,544 + E bytes (407 + E of plaintext and the seal's 1,137). */
export const copyBytes = (norm) => 1544 + emailChars(norm);
/** spec 04 section 7 step 3.4: the answer's sealed part, without its id byte, is exactly 1,613 + E bytes. */
export const answerPartBytes = (norm) => 1613 + emailChars(norm);

/** spec 04 section 1: kemSeed = HKDF-SHA-256(seed, salt empty, info "andvari/v2|recovery-mlkem768", 64). */
export const recoveryKemSeedOf = (seed) => hkdfSha256(seed, utf8('andvari/v2|recovery-mlkem768'), 64);

const kems = new Map();
/** FIPS 203 KeyGen_internal(d, z) with d || z = a 64-byte seed: { ek, dk }. */
export function kemFromSeed64(kemSeed) {
  const k = hex(kemSeed);
  if (!kems.has(k)) {
    const [ek, dk] = py('keygen', k).split(' ').map((h) => unhex(h));
    if (ek.length !== 1184 || dk.length !== 2400) throw new Error('recoveryhybrid: a key of the wrong size');
    kems.set(k, { ek, dk });
  }
  return kems.get(k);
}

/**
 * spec 04 section 1: recoveryFp = hexLower(SHA-256("andvari/v2|recovery-f3" || 0x00 || pub || SHA-256(ek) || 00 00 00)).
 * CHOICE: the three zero bytes are the empty place, as in the account fingerprint (spec 01 section 5.6).
 */
export function recoveryFpOf(pub, ekSha256) {
  const parts = [utf8('andvari/v2|recovery-f3'), Uint8Array.of(0), pub, ekSha256, Uint8Array.of(0, 0, 0)];
  const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) { all.set(p, at); at += p.length; }
  return hex(sha256(all));
}

/** One sheet: its X25519 pair, its ML-KEM pair, the fingerprint over both and the old form over the X25519 key alone. */
export function sheetOf(name, seed) {
  const box = boxKeypairFromSeed(seed);
  const kemSeed = recoveryKemSeedOf(seed);
  const { ek, dk } = kemFromSeed64(kemSeed);
  const ekSha256 = sha256(ek);
  return { name, seed, publicKey: box.publicKey, secretKey: box.secretKey, kemSeed, ek, dk, ekSha256, fp: recoveryFpOf(box.publicKey, ekSha256), oldFp: hex(sha256(box.publicKey)) };
}

/**
 * spec 04 section 7 step 1: the request code over both request keys,
 * hexLower(SHA-256("andvari/v2|recovery-request|code|" + b64u(rPub) + "|" + hexLower(SHA-256(rKem))))[0..24].
 */
export function requestCodeOf(rPub, rKem) {
  return hex(sha256('andvari/v2|recovery-request|code|' + b64u(rPub) + '|' + hex(sha256(rKem)))).slice(0, 24);
}

/** spec 01 section 6.8: the hybrid seal with a fixed ephemeral secret and ML-KEM message. */
export const hybridSeal = (purpose, pkX, ek, plaintext, ephPriv, m) => unhex(py('seal', purpose, hex(pkX), hex(ek), hx(plaintext), hex(ephPriv), hex(m)));

/** spec 01 section 6.8: { verdict: 'opens', plaintext } or { verdict } ('old_seal', 'needs_newer_andvari', 'unopenable'). */
export function hybridOpen(purpose, skX, pkX, dk, ek, blob) {
  const [verdict, p] = py('open', purpose, hex(skX), hex(pkX), hex(dk), hex(ek), hx(blob)).split(' ');
  return verdict === 'opens' ? { verdict, plaintext: p === '-' ? new Uint8Array(0) : unhex(p) } : { verdict };
}

/** The version-3 copy statement of `account` for `address`, naming `recoveryFp`, signed by the account. */
export function copyFrame({ account, address, uvk, recoveryFp, issuedAt, version = 3 }) {
  const values = { userId: account.userId, identityKey: b64u(account.identityPub), recoveryFp, issuedAt, key: b64u(uvk) };
  if (version === 3) values.email = emailB64Of(address);
  return signedV('escrow-uvk', version, account, values).frame;
}

/**
 * The whole check of a hybrid copy (spec 04 section 4, steps 0 to 8, with step 1 the key set and step 3 the hybrid open):
 * `layer` 'opener' (the shared opener: stops after the identity check), 'assist' (the tool, with the typed address) or
 * 'fleet' (the tool's fleet check: no address, unanchored by design).
 */
export function checkCopy({ layer, sheet, user, anchor, identityFile, typedEmail, sealed }) {
  const typedNorm = layer === 'assist' ? emailNorm(typedEmail) : null;
  if (layer === 'assist' && typedNorm === null) return { verdict: 'bad_email' };
  if (anchor !== null) {
    const f3 = accountF3(identityFile);
    if (f3 === null || !f3.startsWith(anchor)) return { verdict: 'identity_fp_mismatch' };
  }
  const opened = hybridOpen(PURPOSE_COPY, sheet.secretKey, sheet.publicKey, sheet.dk, sheet.ek, sealed);
  if (opened.verdict !== 'opens') return { verdict: opened.verdict };
  const plain = opened.plaintext;
  if (plain.length < 4 || !bytesEqual(plain.slice(0, 4), MAGIC)) return { verdict: 'unknown_format' };
  const parsed = parseFrameV(plain, COPY_READER);
  if (parsed.verdict !== 'ok') return { verdict: parsed.verdict };
  const s = parsed.values;
  if (s.userId !== user) return { verdict: 'user_mismatch' };
  if (s.recoveryFp !== sheet.fp) return { verdict: 'recovery_fp_mismatch' };
  if (!signerMapsTo(parsed.signerPub, identityFile.identityPub)) return { verdict: 'signer_not_pinned_key' };
  if (!signatureValid(parsed)) return { verdict: 'bad_signature' };
  if (s.identityKey !== b64u(identityFile.identityPub)) return { verdict: 'identity_mismatch' };
  const uvk = unb64u(s.key);
  const seed = envelopeOpen(uvk, identitySeedAd(user), identityFile.encryptedIdentitySeed);
  if (seed === null || seed.length !== 32 || !bytesEqual(boxKeypairFromSeed(seed).publicKey, identityFile.identityPub)) return { verdict: 'identity_check_failed' };
  if (layer === 'opener') return { verdict: 'ok', uvkB64: s.key };
  if (parsed.version !== 3) return { verdict: 'no_address' };
  const copyEmail = latin1(unb64u(s.email));
  if (typedNorm !== null && copyEmail !== typedNorm) return { verdict: 'email_mismatch' };
  return { verdict: 'ok', uvkB64: s.key };
}

export { UNANCHORED_ACK };

/** The version-3 answer statement (unchanged), signed by the sheet's Ed25519 key. */
export function answerFrame({ sheet, instanceId, userId, emailB64, requestId, rPub, commit, uvkB64, issuedAt }) {
  const values = { instanceId, userId, email: emailB64, requestId, requestKey: b64u(rPub), commit: b64u(commit), uvk: uvkB64, issuedAt };
  return signedV('assisted-recovery', 3, sheet, values).frame;
}

/**
 * The device opens a version-4 answer: the hybrid open of 0x02 || part under recovery-answer with both request keys;
 * the frame; the signer is the X25519 key of the signing key, and the pinned fingerprint must be the one over it and
 * the served recovery ML-KEM key's SHA-256 (CHOICE: how the device learns that hash is not written; the rows hand it in);
 * the signature; the request; the identity. A version-3 token is old_seal and its part is never opened.
 */
export function openAnswerV4({ tokenVersion, part, request, pinnedFp, servedEkSha256, encryptedIdentitySeed, identityPub }) {
  if (tokenVersion !== ANSWER_TOKEN_VERSION) return { verdict: 'old_seal' };
  const opened = hybridOpen(PURPOSE_ANSWER, request.rSec, request.rPub, request.rKemDk, request.rKem, Uint8Array.of(0x02, ...part));
  if (opened.verdict !== 'opens') return { verdict: opened.verdict };
  const parsed = parseFrameV(opened.plaintext, ANSWER_READER);
  if (parsed.verdict !== 'ok') return { verdict: parsed.verdict };
  const a = parsed.values;
  if (recoveryFpOf(edPubToX25519(parsed.signerPub), servedEkSha256) !== pinnedFp) return { verdict: 'signer_not_pinned_key' };
  if (!signatureValid(parsed)) return { verdict: 'bad_signature' };
  const typedNorm = emailNorm(request.typedEmail);
  const userOk = request.userId === null || a.userId === request.userId;
  if (a.instanceId !== request.instanceId || !userOk || a.requestId !== request.requestId || a.requestKey !== b64u(request.rPub) || latin1(unb64u(a.email)) !== typedNorm) {
    return { verdict: 'request_mismatch' };
  }
  const seed = envelopeOpen(unb64u(a.uvk), identitySeedAd(a.userId), encryptedIdentitySeed);
  if (seed === null || !bytesEqual(boxKeypairFromSeed(seed).publicKey, identityPub)) return { verdict: 'identity_mismatch' };
  return { verdict: 'ok', uvkB64: a.uvk };
}

/** commitHash = hexLower(SHA-256("andvari/v2|recovery-request|commit|" + b64u(commit))). */
export const commitHashOf = (commit) => hex(sha256('andvari/v2|recovery-request|commit|' + b64u(commit)));

/** The version-4 token: andvari-answer:4:<requestId>:<rPub>:<commitHash>:<b64u(part)>. */
export const tokenOf = ({ requestId, rPub, commitHash, part, version = ANSWER_TOKEN_VERSION }) =>
  ['andvari-answer', version, requestId, b64u(rPub), commitHash, b64u(part)].join(':');
