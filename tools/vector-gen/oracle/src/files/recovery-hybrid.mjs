// recovery-hybrid.json: the recovery copies under the hybrid seal (spec 04 sections 1, 3, 4 and 7; spec 01
// section 6.8): the recovery key set of a sheet seed, the fingerprint over both keys, the request code over both
// request keys, known-answer copies and answers with fixed ephemeral secrets and ML-KEM messages, and the negative
// rows a server can serve (another purpose, another account, a copy from before a rotation, a changed or cut copy, a
// copy of the old form, an id set back to the old form, other ids, the old form of the fingerprint inside the
// statement, a half from another sheet, a version-3 answer). Graded by core's RecoveryCopyVectorTest and the web's
// recoverycopy.vectors.test.ts; the shape is written out in the former.

import { b64u, unb64u, hex, unhex, utf8 } from '../bytes.mjs';
import { sha256, envelopeSeal, boxSeal, x25519Base } from '../prims.mjs';
import { kemKeyOfSeed } from '../accountkem.mjs';
import { signedV } from '../versioned.mjs';
import { f3Of, identitySeedAd, emailB64Of } from '../recoverycopy.mjs';
import { alice, bob, fixed, ids, HOUR } from '../cast.mjs';
import {
  sheetOf, kemFromSeed64, recoveryFpOf, requestCodeOf, hybridSeal, copyFrame, checkCopy, answerFrame, openAnswerV4,
  commitHashOf, tokenOf, copyBytes, answerPartBytes, PURPOSE_COPY, PURPOSE_ANSWER,
} from '../recoveryhybrid.mjs';

export const file = 'recovery-hybrid.json';

/** The oracle's base time (2025-11-15T00:00:00Z) and the copies' issue time. */
const START = 1763164800000;
const ISSUED = START + 200 * HOUR;
const addressOf = { alice: 'alice@example.com', bob: 'bob@example.com' };
const accountOf = { alice, bob };
const uvkOf = { alice: fixed('recovery-hybrid/uvk/alice'), bob: fixed('recovery-hybrid/uvk/bob') };
const seedNonce = fixed('recovery-hybrid/seed-nonce', 24);

function sheets() {
  return { a: sheetOf('a', fixed('recovery-hybrid/sheet/a')), b: sheetOf('b', fixed('recovery-hybrid/sheet/b')) };
}

function accountRow(name) {
  const a = accountOf[name];
  const kemKey = kemKeyOfSeed(a.seed);
  const genesis = signedV('account-genesis', 3, a, {
    userId: a.userId, identityKey: b64u(a.identityPub), kemKey, pqSig: 'none', instanceId: ids.instance, personalVaultId: ids.personalVault, createdAt: START,
  }).frame;
  const env = envelopeSeal(uvkOf[name], seedNonce, identitySeedAd(a.userId), a.seed);
  return {
    name, userId: a.userId, emailNorm: addressOf[name], identityPubB64: b64u(a.identityPub), uvkB64: b64u(uvkOf[name]),
    encryptedIdentitySeedB64: b64u(env), genesisB64: b64u(genesis), accountId: f3Of(a.identityPub, unhex(kemKey)),
  };
}

const fileOf = (row) => ({ encryptedIdentitySeed: unb64u(row.encryptedIdentitySeedB64), identityPub: unb64u(row.identityPubB64), genesis: unb64u(row.genesisB64) });

function requestRow(name) {
  const rSec = fixed(`recovery-hybrid/request/${name}/x25519`);
  const rPub = x25519Base(rSec);
  const rKemSeed = new Uint8Array([...fixed(`recovery-hybrid/request/${name}/d`), ...fixed(`recovery-hybrid/request/${name}/z`)]);
  const { ek, dk } = kemFromSeed64(rKemSeed);
  return { row: { name, rSecB64: b64u(rSec), rPubB64: b64u(rPub), rKemSeedHex: hex(rKemSeed), rKemB64: b64u(ek), rKemSha256Hex: hex(sha256(ek)), requestCode: requestCodeOf(rPub, ek) }, rSec, rPub, ek, dk };
}

const flipAt = (b, i) => { const o = b.slice(); o[i] ^= 0x01; return o; };
const withFirst = (b, v) => { const o = b.slice(); o[0] = v; return o; };

export function build() {
  const S = sheets();
  const accounts = { alice: accountRow('alice'), bob: accountRow('bob') };
  const sheetRow = (s) => ({ name: s.name, seedB64: b64u(s.seed), x25519PubB64: b64u(s.publicKey), kemSeedHex: hex(s.kemSeed), ekB64: b64u(s.ek), ekSha256Hex: hex(s.ekSha256), recoveryFp: s.fp, oldFormFp: s.oldFp });

  // ---- known-answer copies ----
  const copies = [];
  const sealCopy = (name, who, sheet, opts = {}) => {
    const frame = copyFrame({ account: accountOf[who], address: addressOf[who], uvk: uvkOf[who], recoveryFp: opts.fp ?? sheet.fp, issuedAt: ISSUED, version: opts.version ?? 3 });
    const eph = fixed(`recovery-hybrid/copy/${name}/eph`);
    const m = fixed(`recovery-hybrid/copy/${name}/m`);
    const sealed = hybridSeal(opts.purpose ?? PURPOSE_COPY, opts.toPub ?? sheet.publicKey, opts.toEk ?? sheet.ek, frame, eph, m);
    return { frame, eph, m, sealed };
  };
  for (const [name, who, s] of [['alice-to-a', 'alice', 'a'], ['bob-to-a', 'bob', 'a'], ['alice-to-b', 'alice', 'b']]) {
    const c = sealCopy(name, who, S[s]);
    if (c.sealed.length !== copyBytes(addressOf[who])) throw new Error(`${name}: not 1,544 + E bytes`);
    copies.push({ name, account: who, sheet: s, issuedAt: ISSUED, ephPrivHex: hex(c.eph), mHex: hex(c.m), frameB64: b64u(c.frame), sealedB64: b64u(c.sealed), sealedBytes: c.sealed.length });
  }
  const aliceA = unb64u(copies[0].sealedB64);

  // ---- copy opens: the controls and every negative row ----
  const copyOpens = [];
  const open = (name, why, layer, sheet, who, sealed, typedEmail = null) => {
    const acc = accounts[who];
    const got = checkCopy({ layer, sheet: S[sheet], user: acc.userId, anchor: layer === 'fleet' ? null : acc.accountId.slice(0, 32), identityFile: fileOf(acc), typedEmail: typedEmail ?? addressOf[who], sealed });
    copyOpens.push({ name, why, layer, sheet, account: who, ...(layer === 'assist' ? { typedEmail: typedEmail ?? addressOf[who] } : {}), sealedB64: b64u(sealed), expect: got.verdict === 'ok' ? { verdict: 'ok', uvkB64: got.uvkB64 } : { verdict: got.verdict } });
  };
  for (const layer of ['opener', 'assist', 'fleet']) open(`control-${layer}`, 'alice\'s copy to sheet a, opened with sheet a: the control.', layer, 'a', 'alice', aliceA);
  open('other-sheet', 'alice\'s copy to sheet a, opened with sheet b.', 'opener', 'b', 'alice', aliceA);
  open('replayed-after-rotation', 'alice\'s copy to sheet a served after the rotation to sheet b, opened with b.', 'assist', 'b', 'alice', aliceA);
  open('another-account', 'bob\'s copy to sheet a served as alice\'s.', 'opener', 'a', 'alice', unb64u(copies[1].sealedB64));
  open('another-purpose', 'alice\'s statement sealed to sheet a under recovery-answer.', 'opener', 'a', 'alice', sealCopy('under-answer', 'alice', S.a, { purpose: PURPOSE_ANSWER }).sealed);
  open('grant-purpose', 'alice\'s statement sealed to sheet a under grant.', 'assist', 'a', 'alice', sealCopy('under-grant', 'alice', S.a, { purpose: 'grant' }).sealed);
  open('half-of-another-sheet-kem', 'sealed to sheet a\'s X25519 key and sheet b\'s ML-KEM key.', 'opener', 'a', 'alice', sealCopy('half-kem', 'alice', S.a, { toEk: S.b.ek }).sealed);
  open('half-of-another-sheet-x25519', 'sealed to sheet b\'s X25519 key and sheet a\'s ML-KEM key.', 'opener', 'a', 'alice', sealCopy('half-x', 'alice', S.a, { toPub: S.b.publicKey }).sealed);
  open('old-form-fp-in-statement', 'a statement naming the old form of sheet a\'s fingerprint (over the X25519 key alone), sealed to sheet a.', 'opener', 'a', 'alice', sealCopy('old-fp', 'alice', S.a, { fp: S.a.oldFp }).sealed);
  open('relabelled-for-sheet-a', 'a statement naming sheet b\'s fingerprint, sealed to sheet a.', 'assist', 'a', 'alice', sealCopy('relabel', 'alice', S.a, { fp: S.b.fp }).sealed);
  for (const at of [1, 33, 1121, 1137, aliceA.length - 1]) open(`flipped-at-${at}`, `alice's copy with byte ${at} changed.`, 'opener', 'a', 'alice', flipAt(aliceA, at));
  open('cut-one-byte', 'alice\'s copy one byte short.', 'opener', 'a', 'alice', aliceA.slice(0, aliceA.length - 1));
  open('cut-to-overhead', 'alice\'s copy cut to the seal\'s overhead.', 'fleet', 'a', 'alice', aliceA.slice(0, 1137));
  open('extended-one-byte', 'alice\'s copy with one zero byte added.', 'opener', 'a', 'alice', new Uint8Array([...aliceA, 0]));
  open('id-set-back-to-old-form', 'alice\'s hybrid copy with its id byte set to 0x01.', 'opener', 'a', 'alice', withFirst(aliceA, 0x01));
  const oldForm = boxSeal(S.a.publicKey, copyFrame({ account: alice, address: addressOf.alice, uvk: uvkOf.alice, recoveryFp: S.a.oldFp, issuedAt: ISSUED }), fixed('recovery-hybrid/old/eph'));
  for (const layer of ['opener', 'assist', 'fleet']) open(`genuine-old-form-${layer}`, 'a working copy of the form before the hybrid seal (0x01 crypto_box_seal) to sheet a\'s X25519 key.', layer, 'a', 'alice', new Uint8Array([0x01, ...oldForm]));
  for (const id of [0x00, 0x03, 0xff]) open(`id-${id}`, `alice's copy with its id byte set to ${id}.`, 'opener', 'a', 'alice', withFirst(aliceA, id));
  open('empty', 'an empty copy.', 'opener', 'a', 'alice', new Uint8Array(0));
  open('no-address', 'a version-2 statement (no address) sealed hybrid to sheet a.', 'assist', 'a', 'alice', sealCopy('v2', 'alice', S.a, { version: 2 }).sealed);
  open('email-mismatch', 'alice\'s copy, with bob\'s address typed.', 'assist', 'a', 'alice', aliceA, addressOf.bob);

  // ---- requests, answers, answer opens ----
  const R = { r1: requestRow('r1'), r2: requestRow('r2') };
  const requestId = b64u(fixed('recovery-hybrid/request-id', 16));
  const commit = fixed('recovery-hybrid/commit');
  const answers = [];
  const answerOf = (name, sheet, req, opts = {}) => {
    const acc = accounts.alice;
    const frame = answerFrame({ sheet, instanceId: ids.instance, userId: acc.userId, emailB64: emailB64Of(addressOf.alice), requestId, rPub: req.rPub, commit, uvkB64: acc.uvkB64, issuedAt: ISSUED });
    const eph = fixed(`recovery-hybrid/answer/${name}/eph`);
    const m = fixed(`recovery-hybrid/answer/${name}/m`);
    const blob = hybridSeal(opts.purpose ?? PURPOSE_ANSWER, opts.toPub ?? req.rPub, opts.toEk ?? req.ek, frame, eph, m);
    return { frame, eph, m, part: blob.slice(1) };
  };
  const good = answerOf('r1-by-a', S.a, R.r1);
  if (good.part.length !== answerPartBytes(addressOf.alice)) throw new Error('the answer part is not 1,613 + E bytes');
  const hash = commitHashOf(commit);
  const token = tokenOf({ requestId, rPub: R.r1.rPub, commitHash: hash, part: good.part });
  answers.push({ name: 'r1-by-a', request: 'r1', signer: 'a', account: 'alice', requestId, commitB64: b64u(commit), issuedAt: ISSUED, ephPrivHex: hex(good.eph), mHex: hex(good.m), frameB64: b64u(good.frame), sealedPartB64: b64u(good.part), sealedPartBytes: good.part.length, commitHash: hash, token });

  const answerOpens = [];
  const aopen = (name, why, reqName, sheet, part, opts = {}) => {
    const req = R[reqName];
    const acc = accounts.alice;
    const got = openAnswerV4({
      tokenVersion: opts.tokenVersion ?? '4', part,
      request: { instanceId: ids.instance, userId: null, requestId: opts.requestId ?? requestId, rPub: req.rPub, rSec: req.rSec, rKem: req.ek, rKemDk: req.dk, typedEmail: addressOf.alice },
      pinnedFp: S[sheet].fp, servedEkSha256: opts.servedEkSha256 ?? S[sheet].ekSha256,
      encryptedIdentitySeed: unb64u(acc.encryptedIdentitySeedB64), identityPub: unb64u(acc.identityPubB64),
    });
    answerOpens.push({ name, why, request: reqName, sheet, servedEkSha256Hex: hex(opts.servedEkSha256 ?? S[sheet].ekSha256), account: 'alice', requestId: opts.requestId ?? requestId, tokenVersion: opts.tokenVersion ?? '4', sealedPartB64: b64u(part), typedEmail: addressOf.alice, expect: got.verdict === 'ok' ? { verdict: 'ok', uvkB64: got.uvkB64 } : { verdict: got.verdict } });
  };
  aopen('control', 'the answer to r1 signed by sheet a, sheet a pinned: the control.', 'r1', 'a', good.part);
  aopen('other-request-keys', 'the answer to r1 opened with r2\'s keys.', 'r2', 'a', good.part);
  aopen('another-purpose', 'the answer sealed to r1 under recovery-copy.', 'r1', 'a', answerOf('under-copy', S.a, R.r1, { purpose: PURPOSE_COPY }).part);
  aopen('half-of-another-request', 'sealed to r1\'s X25519 key and r2\'s ML-KEM key.', 'r1', 'a', answerOf('half', S.a, R.r1, { toEk: R.r2.ek }).part);
  aopen('flipped', 'the answer part with its last byte changed.', 'r1', 'a', flipAt(good.part, good.part.length - 1));
  aopen('cut', 'the answer part one byte short.', 'r1', 'a', good.part.slice(0, good.part.length - 1));
  aopen('signed-by-another-sheet', 'the answer signed by sheet b while sheet a is pinned.', 'r1', 'a', answerOf('by-b', S.b, R.r1).part);
  aopen('served-kem-of-another-sheet', 'the control, with the served recovery ML-KEM hash of sheet b.', 'r1', 'a', good.part, { servedEkSha256: S.b.ekSha256 });
  aopen('another-request-id', 'the control, opened as another request.', 'r1', 'a', good.part, { requestId: b64u(fixed('recovery-hybrid/other-request-id', 16)) });
  aopen('version-three-token', 'the control\'s part under a version-3 token: old_seal, never opened.', 'r1', 'a', good.part, { tokenVersion: '3' });

  // ---- tokens: the reader's rows (core's AnswerToken.read) ----
  const tokens = [
    { name: 'v4', why: 'the known-answer token.', text: token, expect: 'ok' },
    { name: 'v3-prefix', why: 'the same token named version 3.', text: token.replace('andvari-answer:4:', 'andvari-answer:3:'), expect: 'not_an_answer' },
    { name: 'old-size', why: 'a version-4 token whose part is the old 525 + E bytes.', text: tokenOf({ requestId, rPub: R.r1.rPub, commitHash: hash, part: good.part.slice(0, 525 + b64u(utf8(addressOf.alice)).length) }), expect: 'answer_cut_short' },
  ].map((t) => ({ ...t, requestId, requestKey: b64u(R.r1.rPub), emailNorm: addressOf.alice }));

  return {
    _about: 'Recovery copies and answers under the hybrid seal (spec 04 sections 1, 3, 4 and 7; spec 01 section 6.8). Every byte string is unpadded base64url unless its name ends in Hex.',
    oracle: {
      description: 'tools/vector-gen/oracle, written from the specification alone',
      node: process.version,
      noble: '@noble/curves, @noble/ciphers, @noble/hashes at the versions pinned in package-lock.json',
      python: 'tools/hybrid-vectors/python (pure-Python FIPS 203 and the hybrid seal) through recoveryhybrid_kem.py',
      mlkem: 'FIPS 203 ML-KEM-768 KeyGen_internal, Encaps_internal, Decaps',
    },
    instanceId: ids.instance,
    sheets: [sheetRow(S.a), sheetRow(S.b)],
    accounts: [accounts.alice, accounts.bob],
    requests: [R.r1.row, R.r2.row],
    copies, copyOpens, answers, answerOpens, tokens,
  };
}

/** Every row graded again with the oracle's own functions, from the file's bytes. */
export function grade(doc) {
  const failures = [];
  const S = sheets();
  for (const s of doc.sheets) {
    const k = S[s.name];
    if (!k || b64u(k.ek) !== s.ekB64 || k.fp !== s.recoveryFp || recoveryFpOf(unb64u(s.x25519PubB64), unhex(s.ekSha256Hex)) !== s.recoveryFp) failures.push(`sheet ${s.name}`);
  }
  for (const r of doc.requests) if (requestCodeOf(unb64u(r.rPubB64), unb64u(r.rKemB64)) !== r.requestCode) failures.push(`request ${r.name}`);
  const accounts = Object.fromEntries(doc.accounts.map((a) => [a.name, a]));
  for (const c of doc.copies) {
    const sheet = S[c.sheet];
    const again = hybridSeal(PURPOSE_COPY, sheet.publicKey, sheet.ek, unb64u(c.frameB64), unhex(c.ephPrivHex), unhex(c.mHex));
    if (b64u(again) !== c.sealedB64 || again.length !== copyBytes(accounts[c.account].emailNorm)) failures.push(`copy ${c.name}`);
  }
  for (const o of doc.copyOpens) {
    const acc = accounts[o.account];
    const got = checkCopy({ layer: o.layer, sheet: S[o.sheet], user: acc.userId, anchor: o.layer === 'fleet' ? null : acc.accountId.slice(0, 32), identityFile: fileOf(acc), typedEmail: o.typedEmail ?? acc.emailNorm, sealed: unb64u(o.sealedB64) });
    if (got.verdict !== o.expect.verdict || (got.verdict === 'ok' && got.uvkB64 !== o.expect.uvkB64)) failures.push(`copyOpen ${o.name}`);
  }
  const R = { r1: requestRow('r1'), r2: requestRow('r2') };
  for (const o of doc.answerOpens) {
    const req = R[o.request];
    const acc = accounts[o.account];
    const got = openAnswerV4({
      tokenVersion: o.tokenVersion, part: unb64u(o.sealedPartB64),
      request: { instanceId: doc.instanceId, userId: null, requestId: o.requestId, rPub: req.rPub, rSec: req.rSec, rKem: req.ek, rKemDk: req.dk, typedEmail: o.typedEmail },
      pinnedFp: S[o.sheet].fp, servedEkSha256: unhex(o.servedEkSha256Hex),
      encryptedIdentitySeed: unb64u(acc.encryptedIdentitySeedB64), identityPub: unb64u(acc.identityPubB64),
    });
    if (got.verdict !== o.expect.verdict) failures.push(`answerOpen ${o.name}`);
  }
  const verdicts = new Set(doc.copyOpens.map((o) => o.expect.verdict));
  for (const want of ['ok', 'unopenable', 'old_seal', 'needs_newer_andvari', 'user_mismatch', 'recovery_fp_mismatch', 'email_mismatch', 'no_address']) {
    if (!verdicts.has(want)) failures.push(`no copy row answers ${want}`);
  }
  return failures;
}
