// next/sharedgrant-hybrid.json: the shared-vault grant sealed with the hybrid seal (id 0x02, purpose
// `grant`), checked against the vault's log (spec 01 sections 6.3, 6.7, 6.8 and 6.9 row 1).
//
// It is next/sharedgrant-v2.json again under the new seal: the same logs, the same frames and the same
// decisions, each frame sealed again as 0x02 to the accounts' X25519 and ML-KEM keys; then the seal's own
// refusals (another purpose, a changed byte in each part, truncations, another recipient, one wrong
// half, an ML-KEM key the member no longer holds, one no anchor covers); every 0x01 row of the old file
// as found, which a reader refuses as old_seal; and other ids.
//
// Every hybrid row that a seal wrote names its inputs (the purpose, whose keys, the ephemeral X25519
// secret, the ML-KEM message and the plaintext), so any engine can seal it again with those values and
// must get the very bytes: these are the known-answer rows. A row made by changing another row's bytes
// says how. Rows with `sealInput` also say what a sender whose anchor covers another key must do: refuse.
//
// Independent of every engine under test: the frames and logs are this oracle's own (sharedgrant-v2.mjs),
// the seal is hybridseal.mjs (noble and the pure-Python FIPS 203), and that seal is first proven on
// spec/test-vectors/hybrid-seal.json, which another oracle wrote.

import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64u, mustUnb64u, hex, unhex, concat, bytesEqual } from '../bytes.mjs';
import { boxSeal, boxSealOpen, sha256 } from '../prims.mjs';
import { verifyGrant } from '../grant.mjs';
import { verifyLog } from '../vaultlog.mjs';
import { alice, bob, carol, dave, fixed, describe } from '../cast.mjs';
import { build as buildOld, file as oldFile } from './sharedgrant-v2.mjs';
import {
  seal, open, accountKemPair, proveOnHybridSealFile, mlkemSourceSha256, PURPOSES, OVERHEAD, AT_CT, AT_AEAD,
} from '../hybridseal.mjs';

export const file = 'next/sharedgrant-hybrid.json';

const here = path.dirname(fileURLToPath(import.meta.url));
const vectorDir = path.resolve(here, '../../../../../spec/test-vectors');

/** The cast with each account's ML-KEM pair from its identity seed (spec 01 section 5.6). */
function withKem(a) {
  const { ek, dk } = accountKemPair(a.seed);
  return { ...a, ek, dk, ekSha256: sha256(ek) };
}

function people() {
  const list = [alice, bob, carol, dave].map(withKem);
  return Object.fromEntries(list.map((a) => [a.name, a]));
}

/** A valid ML-KEM key of an identity seed that is no account's: bob's before he registered again, and one a server made. */
function looseKeys() {
  return {
    stale: accountKemPair(fixed('sharedgrant-hybrid/seed/bob-before')).ek,
    unanchored: accountKemPair(fixed('sharedgrant-hybrid/seed/served')).ek,
  };
}

const ephOf = (name) => fixed('sharedgrant-hybrid/eph/' + name);
const mOf = (name) => fixed('sharedgrant-hybrid/m/' + name);

/**
 * The grant checks of spec 01 section 6.3 with the hybrid seal: the log first; then step 1, the id and the hybrid
 * open under purpose `grant` with the reader's X25519 pair and ML-KEM pair; then steps 2 to 10, which are the
 * existing oracle's (grant.mjs) on the opened plaintext. They are reached by handing that verifier a crypto_box_seal
 * of the plaintext to the same account, whose open gives back exactly those bytes; nothing else of it is used.
 */
export function verifyHybridGrant({ me, rowVaultId, sealed, logFrames }) {
  const log = verifyLog({ vaultId: rowVaultId, frames: logFrames });
  if (log.verdict !== 'ok') return { verdict: log.verdict };
  const o = open({ purpose: 'grant', skX: me.identitySecret, pkX: me.identityPub, dk: me.dk, ek: me.ek, blob: sealed });
  if (o.verdict !== 'opens') return { verdict: o.verdict };
  const rebox = boxSeal(me.identityPub, o.plaintext, fixed('sharedgrant-hybrid/rebox'));
  return verifyGrant({ me, rowVaultId, sealed: rebox, logFrames });
}

/** The ML-KEM key a row's seal went to: an account's, or one of the loose keys the row carries. */
function sealEk(spec, cast) {
  if (spec.ekB64 !== undefined) return mustUnb64u(spec.ekB64);
  return cast[spec.mlkem].ek;
}

function sealRow(spec, cast) {
  const ek = sealEk(spec, cast);
  const out = seal({
    purpose: spec.purpose, pkX: cast[spec.x25519].identityPub, ek, anchorEkSha256: sha256(ek),
    plaintext: mustUnb64u(spec.plaintextB64), ephPriv: mustUnb64u(spec.ephPrivB64), m: mustUnb64u(spec.mB64),
  });
  if (!out.blob) throw new Error('sharedgrant-hybrid: a seal of the oracle was refused: ' + out.refused);
  return out.blob;
}

function changeBytes(base, change) {
  if (change.how === 'flip') {
    const out = base.slice();
    out[change.at] ^= 1 << change.bit;
    return out;
  }
  if (change.how === 'truncate') return base.slice(0, change.length);
  if (change.how === 'append') return concat(base, mustUnb64u(change.bytesB64));
  if (change.how === 'set-id') return concat(new Uint8Array([change.id]), base.slice(1));
  if (change.how === 'empty') return new Uint8Array(0);
  throw new Error('sharedgrant-hybrid: unknown change ' + change.how);
}

function framesOf(doc, logName) {
  return doc.logs[logName].frames.map(mustUnb64u);
}

function buildCases(old, cast, loose) {
  const cases = [];
  const byName = new Map();
  const bobKeys = cast.bob;
  const push = (row) => {
    if (byName.has(row.name)) throw new Error('sharedgrant-hybrid: duplicate case ' + row.name);
    byName.set(row.name, row);
    cases.push(row);
  };
  const decide = (row) => {
    const result = verifyHybridGrant({ me: cast[row.me], rowVaultId: row.rowVaultId, sealed: mustUnb64u(row.sealedB64), logFrames: framesOf(old, row.log) });
    row.expect = result.verdict === 'ok'
      ? { verdict: 'ok', vkB64: result.vk, from: result.from, grantId: result.grantId, issuedAt: result.issuedAt }
      : { verdict: result.verdict };
    return row;
  };
  const opensForMe = (row) => {
    const o = open({ purpose: 'grant', skX: bobKeys.identitySecret, pkX: bobKeys.identityPub, dk: bobKeys.dk, ek: bobKeys.ek, blob: mustUnb64u(row.sealedB64) });
    return o.verdict === 'opens';
  };

  // ---- the decision rows, sealed again as 0x02 (the known-answer rows) ----
  for (const c of old.cases) {
    const sealed = mustUnb64u(c.sealedB64);
    const holder = ['bob', 'carol', 'alice', 'dave'].find((n) => boxSealOpen(cast[n].identityPub, cast[n].identitySecret, sealed) !== null);
    if (holder === undefined) continue; // a damaged or truncated old seal: the seal's own rows below take its place
    const plaintext = boxSealOpen(cast[holder].identityPub, cast[holder].identitySecret, sealed);
    const spec = {
      purpose: 'grant', x25519: holder, mlkem: holder,
      ephPrivB64: b64u(ephOf(c.name)), mB64: b64u(mOf(c.name)), plaintextB64: b64u(plaintext),
    };
    const row = {
      name: c.name,
      why: `${c.why} Sealed as 0x02 to ${holder}'s X25519 and ML-KEM keys.`,
      me: c.me, rowVaultId: c.rowVaultId, log: c.log, form: 'hybrid', kind: holder === c.me ? 'grant' : 'other-recipient',
      seal: spec,
    };
    if (c.signer !== undefined) row.signer = c.signer;
    if (c.statementUtf8 !== undefined) row.statementUtf8 = c.statementUtf8;
    row.sealedB64 = b64u(sealRow(spec, cast));
    decide(row);
    row.sealOpens = opensForMe(row);
    if (holder === c.me && row.expect.verdict !== c.expect.verdict) {
      throw new Error(`sharedgrant-hybrid "${c.name}": the old file says ${c.expect.verdict}, under 0x02 the oracle says ${row.expect.verdict}`);
    }
    push(row);
  }

  const valid = byName.get('valid');
  if (!valid || valid.expect.verdict !== 'ok') throw new Error('sharedgrant-hybrid: no valid row to change');
  const validBlob = mustUnb64u(valid.sealedB64);
  const base = { me: 'bob', rowVaultId: valid.rowVaultId, log: valid.log };

  // ---- the same frame under another purpose ----
  for (const p of PURPOSES.filter((x) => x !== 'grant')) {
    const name = 'purpose-' + p;
    const spec = { ...valid.seal, purpose: p, ephPrivB64: b64u(ephOf(name)), mB64: b64u(mOf(name)) };
    const row = { name, why: `The valid grant's frame sealed to bob's keys under purpose ${p}: no grant.`, ...base, form: 'hybrid', kind: name, seal: spec };
    row.sealedB64 = b64u(sealRow(spec, cast));
    push(decide(row));
    row.sealOpens = opensForMe(row);
  }

  // ---- one wrong half, a key no longer held, a key no anchor covers ----
  const halves = [
    ['x25519-only-other', 'Sealed to carol\'s X25519 key and bob\'s ML-KEM key.', { x25519: 'carol', mlkem: 'bob' }, null],
    ['mlkem-only-other', 'Sealed to bob\'s X25519 key and carol\'s ML-KEM key. A device whose anchor covers bob\'s ML-KEM key never seals this.',
      { x25519: 'bob', mlkem: 'carol' }, cast.carol.ek],
    ['stale-ek', 'Sealed to bob\'s X25519 key and the ML-KEM key of an earlier identity seed of his (before he registered again), as a device that still holds that key would seal: bob cannot open it. A device whose anchor covers bob\'s key now refuses to seal to the old one.',
      { x25519: 'bob', mlkem: 'stale', ekB64: b64u(loose.stale) }, loose.stale],
    ['unanchored-ek', 'Sealed to bob\'s X25519 key and a valid ML-KEM key no account holds (one a server could serve for bob): bob cannot open it. A device whose anchor covers bob\'s key refuses to seal to it.',
      { x25519: 'bob', mlkem: 'unanchored', ekB64: b64u(loose.unanchored) }, loose.unanchored],
  ];
  for (const [name, why, keys, refusedEk] of halves) {
    const spec = { purpose: 'grant', ...keys, ephPrivB64: b64u(ephOf(name)), mB64: b64u(mOf(name)), plaintextB64: valid.seal.plaintextB64 };
    const row = { name, why, ...base, form: 'hybrid', kind: name, seal: spec };
    row.sealedB64 = b64u(sealRow(spec, cast));
    decide(row);
    row.sealOpens = opensForMe(row);
    if (refusedEk !== null) {
      row.sealInput = {
        memberKeyB64: bobKeys.key, ekSha256Hex: hex(sha256(refusedEk)), anchorEkSha256Hex: hex(bobKeys.ekSha256), expect: 'ek_not_anchored',
      };
    }
    push(row);
  }

  // ---- a changed byte in each part, truncations, a byte added ----
  const last = validBlob.length - 1;
  const changes = [
    ['flip-eph', 'flip-eph', 'One bit of eph changed.', { how: 'flip', at: 1, bit: 0 }],
    ['flip-ct-first', 'flip-ct', 'One bit of the first byte of ct changed.', { how: 'flip', at: AT_CT, bit: 2 }],
    ['flip-ct-last', 'flip-ct', 'One bit of the last byte of ct changed.', { how: 'flip', at: AT_AEAD - 1, bit: 5 }],
    ['flip-body', 'flip-body', 'One bit of the first byte of the AEAD ciphertext changed.', { how: 'flip', at: AT_AEAD, bit: 0 }],
    ['flip-tag', 'flip-tag', 'One bit of the last byte of the tag changed.', { how: 'flip', at: last, bit: 7 }],
    ['truncated-tag', 'truncated', 'The last byte removed.', { how: 'truncate', length: validBlob.length - 1 }],
    ['truncated-no-aead', 'truncated', 'Only the id, eph and ct.', { how: 'truncate', length: AT_AEAD }],
    ['truncated-below-minimum', 'truncated', 'One byte short of the smallest seal (1,137 bytes).', { how: 'truncate', length: OVERHEAD - 1 }],
    ['truncated-id-only', 'truncated', 'The id byte alone.', { how: 'truncate', length: 1 }],
    ['extended', 'extended', 'One byte added after the tag.', { how: 'append', bytesB64: b64u(new Uint8Array([0])) }],
  ];
  for (const [name, kind, why, change] of changes) {
    const row = { name, why, ...base, form: 'hybrid', kind, changed: { from: 'valid', ...change } };
    row.sealedB64 = b64u(changeBytes(validBlob, change));
    decide(row);
    row.sealOpens = opensForMe(row);
    push(row);
  }

  // ---- other ids, and none ----
  const others = [
    ['flip-id', 'The id byte with one bit changed: 0x03.', { how: 'flip', at: 0, bit: 0 }],
    ['id-00', 'The valid seal under id 0x00.', { how: 'set-id', id: 0x00 }],
    ['id-80', 'The valid seal under id 0x80.', { how: 'set-id', id: 0x80 }],
    ['id-ff', 'The valid seal under id 0xff.', { how: 'set-id', id: 0xff }],
    ['empty', 'An empty blob.', { how: 'empty' }],
  ];
  for (const [name, why, change] of others) {
    const row = { name, why, ...base, form: 'other', kind: name, changed: { from: 'valid', ...change } };
    row.sealedB64 = b64u(changeBytes(validBlob, change));
    push(decide(row));
  }

  // ---- every 0x01 row of the old file, as found, with the id in front ----
  for (const c of old.cases) {
    const row = {
      name: 'old-' + c.name,
      why: `next/sharedgrant-v2.json case "${c.name}" as found, with the id byte 0x01 in front: never opened.`,
      me: c.me, rowVaultId: c.rowVaultId, log: c.log, form: 'old', kind: 'old', oldVerdict: c.expect.verdict,
      sealedB64: b64u(concat(new Uint8Array([1]), mustUnb64u(c.sealedB64))),
    };
    push(decide(row));
  }
  return cases;
}

function oracleRecord(proof) {
  return {
    description: 'Node with @noble/curves (X25519), @noble/hashes (SHA-256, HKDF-SHA-256) and @noble/ciphers (XChaCha20-Poly1305) at the versions pinned in tools/vector-gen/oracle/package.json, and the pure-Python FIPS 203 ML-KEM-768 of tools/hybrid-vectors/python for the account keys, Encaps_internal and Decaps_internal. No andvari engine code, and not the Python seal of tools/hybrid-vectors.',
    python: 'python3, standard library only, run with -I (only for ML-KEM-768)',
    cryptography: 'not used (pyca/cryptography is not imported by this oracle)',
    openssl: 'not used',
    mlkem: `pure-Python FIPS 203 ML-KEM-768, tools/hybrid-vectors/python/mlkem768.py (sha256 ${mlkemSourceSha256()}), proven there by prove.py on the NIST ACVP-Server ML-KEM-768 sets and ml-kem-768.json`,
    xchacha: '@noble/ciphers xchacha20poly1305',
    x25519: '@noble/curves x25519 (scalarMultBase, scalarMult; an all-zero result refused)',
    hkdf: '@noble/hashes hkdf with sha256, empty salt',
    provenOn: [
      `spec/test-vectors/hybrid-seal.json (written by tools/hybrid-vectors/python/oracle.py): all ${proof.seals} seal rows reproduced byte for byte and all ${proof.opens} open rows given their verdict and plaintext, before any row here was written`,
      `spec/test-vectors/${oldFile} as this oracle builds it: every decision row whose frame opens for its account keeps its verdict under 0x02`,
    ],
  };
}

export function build() {
  const proof = proveOnHybridSealFile(vectorDir);
  if (proof.failures.length) throw new Error('sharedgrant-hybrid: the seal is not proven on hybrid-seal.json: ' + proof.failures.join('; '));
  const old = buildOld();
  const cast = people();
  const loose = looseKeys();
  const accounts = Object.fromEntries(['alice', 'bob', 'carol', 'dave'].map((n) => [n, { ...describe(cast[n]), ekSha256Hex: hex(cast[n].ekSha256) }]));
  return {
    _about: [
      'The shared-vault grant of spec 01 section 6.3 sealed with the hybrid seal (section 6.8: id 0x02, X25519 + ML-KEM-768, purpose grant). It replaces next/sharedgrant-v2.json as the file the grant reader is graded on; that file stays as the history of the 0x01 form.',
      'Hand-authored from the independent oracle in tools/vector-gen/oracle (src/files/sharedgrant-hybrid.mjs, src/hybridseal.mjs). Regenerate with `npm run generate` there; `npm run check` fails on any difference. Every seal has a fixed ephemeral X25519 secret and a fixed ML-KEM message, so the sealed bytes reproduce; no shipped sealer takes either.',
      'Each case: account `me` reads `sealedB64` (the WHOLE blob, its id byte included) from its grant row for vault `rowVaultId`, with the log `logs[log].frames` as served. The log is replayed first; if it does not verify, its own verdict decides. Then section 6.3 in order: 1 the id (old_seal for 0x01, needs_newer_andvari for another id or an empty blob) and the hybrid open with the reader X25519 pair and ML-KEM pair (unopenable), then the nine checks after it, as next/sharedgrant-v2.json has them.',
      'form hybrid: a 0x02 blob. `seal` names what a seal wrote it from: purpose, whose X25519 key, whose ML-KEM key (or the key itself, ekB64, for a key no account holds), ephPrivB64 (the raw X25519 secret, eph = X25519(ephPriv, 9)), mB64 (the ML-KEM message) and plaintextB64; sealing them again must give sealedB64 byte for byte (the anchor is the SHA-256 of that ML-KEM key). `changed` names the row and the change another blob was made by. `sealOpens` says whether the blob opens under purpose grant with the keys of `me`.',
      'sealInput: a seal a sender must refuse. The member key memberKeyB64, the ML-KEM key of this row\'s seal (its SHA-256 is ekSha256Hex) and an anchor anchorEkSha256Hex that covers another key: refused as ek_not_anchored, with nothing encapsulated and nothing sealed.',
      'form old: every row of next/sharedgrant-v2.json, its crypto_box_seal with 0x01 in front, as found; oldVerdict is the verdict that file gave. form other: other ids and the empty blob.',
      'accounts: the seeds and keys; ekSha256Hex is the SHA-256 of the account ML-KEM key from the seed (spec 01 section 5.6).',
    ],
    spec: 'spec 01 sections 6.3, 6.7, 6.8 and 6.9 row 1; design 2026-11-15-onboarding-trust section 3.5',
    oracle: oracleRecord(proof),
    vaultId: old.vaultId,
    otherVaultId: old.otherVaultId,
    vkB64: old.vkB64,
    vkCommitHex: old.vkCommitHex,
    accounts,
    logs: old.logs,
    cases: buildCases(old, cast, loose),
  };
}

export function grade(doc) {
  const failures = [];
  let rows = 0;
  const expect = (cond, what) => {
    rows++;
    if (!cond) failures.push(what);
  };
  const proof = proveOnHybridSealFile(vectorDir);
  for (const f of proof.failures) expect(false, f);
  const cast = people();
  for (const [name, a] of Object.entries(doc.accounts)) {
    const c = cast[name];
    expect(c && b64u(c.seed) === a.seedB64 && b64u(c.identityPub) === a.identityPubB64 && hex(c.ekSha256) === a.ekSha256Hex, `account ${name}`);
  }
  for (const [name, log] of Object.entries(doc.logs)) {
    const result = verifyLog({ vaultId: doc.vaultId, frames: log.frames.map(mustUnb64u) });
    if (log.verdict === 'ok') {
      const lastState = result.states.length ? result.states[result.states.length - 1] : null;
      expect(result.verdict === 'ok' && JSON.stringify(lastState) === JSON.stringify(log.state), `log ${name}`);
    } else {
      expect(result.verdict === log.verdict && result.failedAt === log.failedAt, `log ${name}: oracle says ${result.verdict} at ${result.failedAt}`);
    }
  }
  const old = new Map(buildOld().cases.map((c) => [c.name, c]));
  const byName = new Map();
  for (const row of doc.cases) {
    expect(!byName.has(row.name), `case ${row.name}: duplicate name`);
    byName.set(row.name, row);
  }
  for (const row of doc.cases) {
    const me = cast[row.me];
    const blob = mustUnb64u(row.sealedB64);
    const result = verifyHybridGrant({ me, rowVaultId: row.rowVaultId, sealed: blob, logFrames: framesOf(doc, row.log) });
    expect(result.verdict === row.expect.verdict, `case ${row.name}: oracle says ${result.verdict}`);
    if (row.expect.verdict === 'ok' && result.verdict === 'ok') {
      expect(result.vk === row.expect.vkB64 && result.from === row.expect.from && result.grantId === row.expect.grantId && result.issuedAt === row.expect.issuedAt, `case ${row.name}: fields`);
    }
    if (row.seal) expect(bytesEqual(sealRow(row.seal, cast), blob), `case ${row.name}: the seal of its inputs is not its blob`);
    if (row.changed) expect(bytesEqual(changeBytes(mustUnb64u(byName.get(row.changed.from).sealedB64), row.changed), blob), `case ${row.name}: not its change`);
    if (row.form === 'hybrid') {
      const o = open({ purpose: 'grant', skX: me.identitySecret, pkX: me.identityPub, dk: me.dk, ek: me.ek, blob });
      expect((o.verdict === 'opens') === row.sealOpens, `case ${row.name}: sealOpens`);
      if (o.verdict === 'opens' && row.seal) expect(b64u(o.plaintext) === row.seal.plaintextB64, `case ${row.name}: opens to its plaintext`);
    }
    if (row.sealInput) {
      const ek = sealEk(row.seal, cast);
      const anchor = unhex(row.sealInput.anchorEkSha256Hex);
      expect(hex(sha256(ek)) === row.sealInput.ekSha256Hex, `case ${row.name}: sealInput ek`);
      const refused = seal({
        purpose: 'grant', pkX: mustUnb64u(row.sealInput.memberKeyB64), ek, anchorEkSha256: anchor,
        plaintext: mustUnb64u(row.seal.plaintextB64), ephPriv: ephOf(row.name), m: mOf(row.name),
      });
      expect(refused.refused === row.sealInput.expect, `case ${row.name}: the seal said ${refused.refused ?? 'a blob'}`);
    }
    if (row.form === 'old') {
      const was = old.get(row.name.slice('old-'.length));
      expect(was && bytesEqual(concat(new Uint8Array([1]), mustUnb64u(was.sealedB64)), blob) && was.expect.verdict === row.oldVerdict, `case ${row.name}: as found`);
    }
  }
  return { rows, failures };
}
