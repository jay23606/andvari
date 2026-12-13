// next/devicelink-hybrid.json: the device link with `outer` sealed by the hybrid seal (id 0x02, purpose
// `device-link-outer`) to the new device's ephemeral X25519 key nPub AND its ephemeral ML-KEM-768 key nKem, which the
// claim now carries and which the claim's MAC and the comparison code cover (spec 01 sections 6.7 to 6.9, spec 03
// sections 16.1, 16.4 to 16.6).
//
// Sections:
//  - macs.claim, macs.approve: the claim MAC over "...|" + nPub + "|" + nKemHash + "|" + name + ..., and the approve
//    MAC over the hybrid outer (known answers);
//  - code: the comparison code over linkId, nPub, nKemHash and both nonces, one row per changed input, with the form
//    before nKem beside the first row (it must differ);
//  - claim: the existing device on the claim it reads back (bad_claim for an nKem outside its type or missing, as an
//    older build sends it; bad_mac for a swapped nKem or nPub, and for a MAC in the form before nKem);
//  - outer: the new device before any password prompt, in order: bad_mac first; the id (old_seal for 0x01, also a
//    working old seal; needs_newer_andvari for any other id, an empty blob and a bare seal); outer_unopenable (another
//    purpose, a changed byte in each part, truncations, a byte added, another recipient, one wrong half, a replay of an
//    earlier link's outer, an outer one byte over the cap, refused before any key is used); bad_outer; origin_mismatch;
//    ok. Every row a seal wrote names its inputs, so any engine can seal it again and must get the very bytes;
//  - sealRefusals: what the existing device's sealer must refuse (a key the claim's MAC does not cover, a key FIPS 203
//    refuses, a small-order nPub), with nothing sealed.
//
// Independent of every engine under test: the seal is hybridouter.mjs (noble and the pure-Python FIPS 203), first
// proven on spec/test-vectors/hybrid-seal.json, which another oracle wrote; the MACs, codes and decoders are this
// oracle's own (devicelink.mjs, links.mjs).

import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64u, unb64u, mustUnb64u, utf8, hex, unhex, concat, bytesEqual, u32be } from '../bytes.mjs';
import { sha256, hmacSha256, boxSeal, boxSealOpen, isLowOrderX25519 } from '../prims.mjs';
import { deriveDeviceLink, approveMacInput, decodeOuter, codeCommit } from '../devicelink.mjs';
import { isB64_32, isHex64, isName, isPlatform } from '../grammar.mjs';
import { nameOf } from '../build.mjs';
import { alice, fixed } from '../cast.mjs';
import * as H from '../hybridouter.mjs';

export const file = 'next/devicelink-hybrid.json';

const here = path.dirname(fileURLToPath(import.meta.url));
const vectorDir = path.resolve(here, '../../../../../spec/test-vectors');

const X = 'https://vault.example.org';
const OTHER_ORIGIN = 'https://other.example.org';
const EMAIL = 'alice@example.com';
const NAME = nameOf('Pixel 9');
const PLATFORM = 'android';

const mac = (macKey, input) => b64u(hmacSha256(macKey, input));
const label = (s) => 'devicelink-hybrid/' + s;
const seed64 = (s) => concat(fixed(label(s + '/d')), fixed(label(s + '/z')));
const ephOf = (name) => fixed(label('eph/' + name));
const mOf = (name) => fixed(label('m/' + name));

/** The base64url alphabet, built from its ranges (A-Z, a-z, 0-9, then - and _). */
const ALPHABET = (() => {
  let s = '';
  for (let c = 65; c <= 90; c++) s += String.fromCharCode(c);
  for (let c = 97; c <= 122; c++) s += String.fromCharCode(c);
  for (let c = 48; c <= 57; c++) s += String.fromCharCode(c);
  return s + '-_';
})();

// ---- the MAC and code inputs with nKem (spec 03 section 16.1) ----

export const claimMacInput = ({ linkId, nPub, nKemHash, name, platform, commitN }) =>
  ['andvari/v2|device-link|claim', linkId, nPub, nKemHash, name, platform, commitN].join('|');
/** The claim MAC before nKem: what an older build computes. */
export const oldClaimMacInput = ({ linkId, nPub, name, platform, commitN }) =>
  ['andvari/v2|device-link|claim', linkId, nPub, name, platform, commitN].join('|');
export const codeInput = ({ linkId, nPub, nKemHash, nonceN, nonceE }) =>
  ['andvari/v2|device-link|code', linkId, nPub, nKemHash, b64u(nonceN), b64u(nonceE)].join('|');
export const oldCodeInput = ({ linkId, nPub, nonceN, nonceE }) =>
  ['andvari/v2|device-link|code', linkId, nPub, b64u(nonceN), b64u(nonceE)].join('|');

function sixDigits(input) {
  const d = sha256(input);
  return { digestHex: hex(d), code: String(u32be(d) % 1000000).padStart(6, '0') };
}

// ---- the existing device on a claim; the new device on outer ----

/** nKem as the claim names it: canonical unpadded base64url of 1,184 bytes that pass FIPS 203 section 7.2, or null. */
function kemOf(text) {
  if (typeof text !== 'string') return null;
  const b = unb64u(text);
  return b !== null && b.length === H.EK_BYTES && H.ekPasses(b) ? b : null;
}

/** bad_claim (a field outside its type: nKem missing or not a sound ML-KEM-768 key included), then bad_mac. */
export function checkClaim({ secret, claim }) {
  const typed = claim !== null && typeof claim === 'object' && isB64_32(claim.nPub) && !isLowOrderX25519(mustUnb64u(claim.nPub))
    && kemOf(claim.nKem) !== null && isName(claim.name) && isPlatform(claim.platform) && isHex64(claim.commitN) && isB64_32(claim.mac);
  if (!typed) return 'bad_claim';
  const { linkId, macKey } = deriveDeviceLink(secret);
  const nKemHash = hex(sha256(kemOf(claim.nKem)));
  return mac(macKey, claimMacInput({ linkId, nPub: claim.nPub, nKemHash, name: claim.name, platform: claim.platform, commitN: claim.commitN })) === claim.mac
    ? 'ok' : 'bad_mac';
}

/**
 * The new device's checks before any password prompt, in order: bad_mac; the id (needs_newer_andvari, old_seal);
 * an outer over the cap is outer_unopenable before any key is used; the hybrid open under `device-link-outer` with
 * both of its keys (outer_unopenable); the strict decode (bad_outer); the pinned origin (origin_mismatch).
 */
export function checkOuter({ outer, approveMac, secret, keys, pinnedOrigin }) {
  const { linkId, macKey } = deriveDeviceLink(secret);
  if (mac(macKey, approveMacInput({ linkId, outer })) !== approveMac) return { verdict: 'bad_mac', keyUsed: false };
  if (outer.length === 0 || (outer[0] !== H.ID && outer[0] !== H.OLD_ID)) return { verdict: 'needs_newer_andvari', keyUsed: false };
  if (outer[0] === H.OLD_ID) return { verdict: 'old_seal', keyUsed: false };
  if (outer.length > H.OUTER_MAX_BYTES) return { verdict: 'outer_unopenable', keyUsed: false };
  const o = H.open({ purpose: H.PURPOSE, skX: keys.nSec, pkX: keys.nPub, dk: keys.dk, ek: keys.ek, blob: outer });
  if (o.verdict !== 'opens') return { verdict: 'outer_unopenable', keyUsed: o.keyUsed };
  const d = decodeOuter(o.plaintext);
  if (d === null) return { verdict: 'bad_outer', keyUsed: true };
  if (d.origin !== pinnedOrigin) return { verdict: 'origin_mismatch', keyUsed: true };
  return { verdict: 'ok', keyUsed: true, outer: d };
}

// ---- the cast ----

function device(name) {
  const nSec = fixed(label(name + '/x25519'));
  const kemSeed = seed64(name + '/mlkem');
  const { ek, dk } = H.kemPairFromSeed(kemSeed);
  return { name, nSec, nPub: H.x25519Public(nSec), kemSeed, ek, dk, ekHash: sha256(ek) };
}

const describeDevice = (d) => ({
  nSecB64: b64u(d.nSec), nPubB64: b64u(d.nPub), kemSeedB64: b64u(d.kemSeed), nKemB64: b64u(d.ek), nKemHashHex: hex(d.ekHash),
});

const describeLink = (secret) => {
  const d = deriveDeviceLink(secret);
  return { secretB64: b64u(secret), linkId: d.linkId, macKeyB64: b64u(d.macKey) };
};

/** `ek` with its first 12-bit coefficient set to [value] (FIPS 203 section 7.2: every coefficient must be below 3,329). */
function withFirstCoefficient(ek, value) {
  const out = ek.slice();
  out[0] = value & 0xff;
  out[1] = (out[1] & 0xf0) | ((value >> 8) & 0x0f);
  return out;
}

/** The canonical text of [bytes] with one spare bit of its last character set: the same bytes, not canonical. */
function withSpareBit(text) {
  const last = ALPHABET.indexOf(text[text.length - 1]);
  if (last < 0 || last % 4 !== 0) throw new Error('devicelink-hybrid: the last character carries no free spare bit');
  return text.slice(0, -1) + ALPHABET[last + 1];
}

/** Compact outer JSON padded with an extra member to exactly [n] bytes (it decodes as bad_outer). */
function paddedOuter(n) {
  const base = JSON.stringify({ v: 2, origin: X, userId: alice.userId, email: EMAIL, pad: '' });
  if (n < base.length) throw new Error('devicelink-hybrid: too short to pad');
  return utf8(JSON.stringify({ v: 2, origin: X, userId: alice.userId, email: EMAIL, pad: 'a'.repeat(n - base.length) }));
}

const outerText = (o = {}) => JSON.stringify({ v: 2, origin: X, userId: alice.userId, email: EMAIL, ...o });

export function build() {
  const proof = H.proveOnHybridSealFile(vectorDir);
  if (proof.failures.length) throw new Error('devicelink-hybrid: the seal is not proven on hybrid-seal.json: ' + proof.failures.join('; '));

  const SECRET = fixed(label('secret'));
  const EARLIER_SECRET = fixed(label('earlier-secret'));
  const L = deriveDeviceLink(SECRET);
  const EARLIER = deriveDeviceLink(EARLIER_SECRET);
  const devices = { newDevice: device('new-device'), otherDevice: device('other-device') };
  const N = devices.newDevice;
  const O = devices.otherDevice;
  const NONCE_N = fixed(label('nonce-n'));
  const NONCE_E = fixed(label('nonce-e'));
  const COMMIT_N = codeCommit(NONCE_N);
  const nPubText = b64u(N.nPub);
  const nKemHash = hex(N.ekHash);

  // ---- the MACs and codes ----
  const claimFields = { nPub: nPubText, name: NAME, platform: PLATFORM, commitN: COMMIT_N };
  const claimMacRow = (why, dev) => {
    const input = claimMacInput({ linkId: L.linkId, ...claimFields, nPub: b64u(dev.nPub), nKemHash: hex(dev.ekHash) });
    return {
      why, macKeyB64: b64u(L.macKey), linkId: L.linkId, nPub: b64u(dev.nPub), nKemHashHex: hex(dev.ekHash), name: NAME,
      platform: PLATFORM, commitN: COMMIT_N, inputUtf8: input, mac: mac(L.macKey, input),
    };
  };
  const macClaim = [
    claimMacRow('the claim MAC: nPub as its text, then the lowercase hex SHA-256 of the raw nKem, then name, platform and commitN', N),
    claimMacRow('another device\'s keys give another MAC', O),
  ];
  const goodMac = macClaim[0].mac;

  const codeRow = (why, { linkId = L.linkId, nPub = N.nPub, ekHash = N.ekHash, nonceE = NONCE_E }, withOld = false) => {
    const fields = { linkId, nPub: b64u(nPub), nKemHash: hex(ekHash), nonceN: NONCE_N, nonceE };
    const input = codeInput(fields);
    const row = {
      why, linkId, nPubB64: b64u(nPub), nKemHashHex: hex(ekHash), nonceNB64: b64u(NONCE_N), nonceEB64: b64u(nonceE),
      inputUtf8: input, ...sixDigits(input),
    };
    if (withOld) {
      const old = oldCodeInput(fields);
      row.oldFormInputUtf8 = old;
      row.oldFormCode = sixDigits(old).code;
      if (row.oldFormCode === row.code) throw new Error('devicelink-hybrid: the code before nKem is the same six digits; pick other fixtures');
    }
    return row;
  };
  const code = [
    codeRow('the code the new device shows and the person types into the existing device; beside it the form before nKem', {}, true),
    codeRow('another nKem gives another code: a key the server swapped shows on the existing device as other digits', { ekHash: O.ekHash }),
    codeRow('another nPub gives another code', { nPub: O.nPub }),
    codeRow('another nonceE gives another code', { nonceE: fixed(label('other-nonce-e')) }),
  ];
  if (code[1].code === code[0].code) throw new Error('devicelink-hybrid: a swapped nKem gives the same code; pick other fixtures');

  // ---- the claim rows ----
  const kemText = b64u(N.ek);
  const claimOf = (over) => ({ nPub: nPubText, nKem: kemText, name: NAME, platform: PLATFORM, commitN: COMMIT_N, mac: goodMac, ...over });
  const macOver = (nPub, kemBytes) => mac(L.macKey, claimMacInput({ linkId: L.linkId, ...claimFields, nPub, nKemHash: hex(sha256(kemBytes)) }));
  const short = N.ek.slice(0, H.EK_BYTES - 1);
  const long = concat(N.ek, new Uint8Array([0]));
  const refused = withFirstCoefficient(N.ek, 3329);
  const lowOrder = new Uint8Array(32);
  lowOrder[0] = 1;
  const missing = claimOf({ mac: mac(L.macKey, oldClaimMacInput({ linkId: L.linkId, ...claimFields })) });
  delete missing.nKem;
  const claimRows = [
    ['valid', 'The claim the server stored, with nKem and a MAC over its hash that only a holder of the link secret can make.', claimOf({})],
    ['nkem-swapped', 'The server swapped in an ML-KEM key of its own and kept the MAC.', claimOf({ nKem: b64u(O.ek) })],
    ['npub-swapped', 'The server swapped in an X25519 key of its own and kept the MAC.', claimOf({ nPub: b64u(O.nPub) })],
    ['mac-in-the-form-before-nkem', 'nKem is there, but the MAC leaves its hash out, as a build before the hybrid seal computes it.',
      claimOf({ mac: mac(L.macKey, oldClaimMacInput({ linkId: L.linkId, ...claimFields })) })],
    ['nkem-missing', 'A claim of a build before the hybrid seal: no nKem, the MAC in the form before nKem. Never sealed to nPub alone.', missing],
    ['nkem-short', '1,183 bytes, with a MAC over their hash.', claimOf({ nKem: b64u(short), mac: macOver(nPubText, short) })],
    ['nkem-long', '1,185 bytes, with a MAC over their hash.', claimOf({ nKem: b64u(long), mac: macOver(nPubText, long) })],
    ['nkem-fails-the-modulus-check', 'The new device\'s key with its first coefficient set to 3,329 (q), with a MAC over its hash: FIPS 203 refuses it.',
      claimOf({ nKem: b64u(refused), mac: macOver(nPubText, refused) })],
    ['nkem-padded', 'nKem with a padding character.', claimOf({ nKem: kemText + '=' })],
    ['nkem-spare-bit', 'nKem with a spare bit of its last character set: not the canonical text.', claimOf({ nKem: withSpareBit(kemText) })],
    ['nkem-is-its-hash', 'nKem is the hex SHA-256 of the key, not the key.', claimOf({ nKem: nKemHash })],
    ['nkem-empty', 'nKem is empty.', claimOf({ nKem: '' })],
    ['npub-low-order', 'nPub is a point of small order (u = 1) under a MAC that is right for it: no seal may go to it.',
      claimOf({ nPub: b64u(lowOrder), mac: macOver(b64u(lowOrder), N.ek) })],
  ].map(([name, why, claim]) => ({ name, why, claim, expect: { verdict: checkClaim({ secret: SECRET, claim }) } }));

  // ---- the outer rows ----
  const rows = [];
  const byName = new Map();
  const approveMacOf = (macKey, linkId, outer) => mac(macKey, approveMacInput({ linkId, outer }));
  const push = (name, why, outer, { form = 'hybrid', kind, seal, changed, approveMacBy = 'link', pinnedOrigin = X, extra = {} }) => {
    if (byName.has(name)) throw new Error('devicelink-hybrid: duplicate row ' + name);
    let approveMac;
    if (approveMacBy === 'link') approveMac = approveMacOf(L.macKey, L.linkId, outer);
    else if (approveMacBy === 'earlier-link') approveMac = approveMacOf(EARLIER.macKey, EARLIER.linkId, outer);
    else if (approveMacBy === 'valid-row') approveMac = byName.get('valid').approveMac;
    else throw new Error('devicelink-hybrid: approveMacBy ' + approveMacBy);
    const v = checkOuter({ outer, approveMac, secret: SECRET, keys: N, pinnedOrigin });
    const opened = H.open({ purpose: H.PURPOSE, skX: N.nSec, pkX: N.nPub, dk: N.dk, ek: N.ek, blob: outer });
    const row = {
      name, why, form, kind, outerB64: b64u(outer), outerChars: b64u(outer).length, approveMac, approveMacBy, pinnedOrigin,
      ...(seal ? { seal } : {}), ...(changed ? { changed } : {}), ...extra,
      sealOpens: opened.verdict === 'opens',
      expect: v.verdict === 'ok' ? { verdict: 'ok', outer: v.outer } : { verdict: v.verdict },
      keyUsed: v.keyUsed,
    };
    byName.set(name, row);
    rows.push(row);
    return row;
  };
  const sealed = (name, plaintext, { purpose = H.PURPOSE, x25519 = 'newDevice', mlkem = 'newDevice' } = {}) => {
    const spec = {
      purpose, x25519, mlkem, ephPrivB64: b64u(ephOf(name)), mB64: b64u(mOf(name)), plaintextB64: b64u(plaintext),
    };
    const ek = devices[mlkem].ek;
    const out = H.seal({ purpose, pkX: devices[x25519].nPub, ek, anchorEkSha256: sha256(ek), plaintext, ephPriv: ephOf(name), m: mOf(name) });
    if (!out.blob) throw new Error('devicelink-hybrid: a seal of the oracle was refused: ' + out.refused);
    return { blob: out.blob, spec };
  };
  const sealRow = (name, why, plaintext, opts = {}, rowOpts = {}) => {
    const { blob, spec } = sealed(name, typeof plaintext === 'string' ? utf8(plaintext) : plaintext, opts);
    return push(name, why, blob, { kind: rowOpts.kind ?? 'seal', seal: spec, ...rowOpts });
  };

  // Known-answer rows.
  const valid = sealRow('valid', 'The existing device\'s outer, sealed as 0x02 under device-link-outer to nPub and nKem: it opens, names the origin this device pinned, and its MAC is right. Only now may the password screen show.', outerText());
  sealRow('keys-in-another-order', 'The four keys in another order.', JSON.stringify({ email: EMAIL, userId: alice.userId, origin: X, v: 2 }));
  sealRow('extra-key', 'A fifth key.', outerText({ x: 1 }));
  sealRow('v-is-3', 'v is not the number 2.', outerText({ v: 3 }));
  sealRow('not-json', 'Not JSON.', 'this is not json');
  sealRow('invalid-utf8', 'The plaintext is not valid UTF-8.', new Uint8Array([0xff, 0xfe, 0x7b, 0x7d]));
  sealRow('origin-is-not-the-pinned-one', 'outer.origin differs from the origin pinned before the claim: refused before any password prompt.', outerText({ origin: OTHER_ORIGIN }));
  sealRow('at-the-cap', 'A plaintext of exactly 1,001 bytes: the blob is 2,138 bytes, 2,851 characters, and reaches the opener (it decodes as bad_outer: an extra member).',
    paddedOuter(H.OUTER_PLAINTEXT_MAX_BYTES), {}, { kind: 'at-the-cap' });
  sealRow('one-past-the-cap', 'A plaintext of 1,002 bytes: 2,852 characters, one over the cap, refused before any key is used.',
    paddedOuter(H.OUTER_PLAINTEXT_MAX_BYTES + 1), {}, { kind: 'one-past-the-cap' });
  for (const p of H.PURPOSES.filter((x) => x !== H.PURPOSE)) {
    sealRow('purpose-' + p, `The genuine outer sealed to the new device's keys under purpose ${p}: the tag fails under device-link-outer.`, outerText(), { purpose: p }, { kind: 'another-purpose' });
  }
  sealRow('sealed-to-another-device', 'Sealed to another device\'s nPub and nKem; the MAC over those bytes is right.', outerText(), { x25519: 'otherDevice', mlkem: 'otherDevice' }, { kind: 'another-recipient' });
  sealRow('x25519-of-another-device', 'Sealed to another device\'s nPub and this device\'s nKem: one wrong half.', outerText(), { x25519: 'otherDevice' }, { kind: 'x25519-only-other' });
  sealRow('mlkem-of-another-device', 'Sealed to this device\'s nPub and another device\'s nKem: one wrong half (a swapped nKem the code did not catch would give this).', outerText(), { mlkem: 'otherDevice' }, { kind: 'mlkem-only-other' });
  sealRow('replay-of-an-earlier-link', 'An earlier link\'s genuine outer (sealed to that link\'s fresh keys) with that link\'s approveMac, served again.', outerText(),
    { x25519: 'otherDevice', mlkem: 'otherDevice' }, { kind: 'replay', approveMacBy: 'earlier-link' });
  sealRow('replay-under-this-links-mac', 'The earlier link\'s outer with a MAC under this link (a holder of both secrets): sealed to keys this device never held.', outerText(),
    { x25519: 'otherDevice', mlkem: 'otherDevice' }, { kind: 'replay' });
  sealRow('outer-made-by-the-server', 'The server, which sees nPub and nKem, sealed an outer for an email of its choosing and kept the genuine approveMac: bad_mac, before anything is opened.',
    outerText({ email: 'mallory@example.com' }), {}, { kind: 'swapped', approveMacBy: 'valid-row' });

  // Rows made by changing the valid row's bytes, each with a MAC over the changed bytes, so the seal's own refusal decides.
  const vb = mustUnb64u(valid.outerB64);
  const change = (name, why, how, bytes, kind, approveMacBy = 'link') => push(name, why, bytes, { kind, changed: { from: 'valid', ...how }, approveMacBy });
  const flip = (at, bit = 0) => {
    const out = vb.slice();
    out[at] ^= 1 << bit;
    return out;
  };
  for (const [name, at, part] of [
    ['flip-eph-first', H.AT_EPH, 'eph'], ['flip-eph-last', H.AT_CT - 1, 'eph'], ['flip-ct-first', H.AT_CT, 'ct'], ['flip-ct-middle', H.AT_CT + 544, 'ct'],
    ['flip-ct-last', H.AT_AEAD - 1, 'ct'], ['flip-aead-first', H.AT_AEAD, 'aead'], ['flip-tag-last', vb.length - 1, 'tag'],
  ]) {
    change(name, `One bit of ${part} changed (byte ${at}).`, { how: 'flip', at, bit: 0 }, flip(at), 'flip-' + part);
  }
  change('flip-with-the-genuine-mac', 'One bit of ct changed, served with the genuine approveMac: bad_mac first.', { how: 'flip', at: H.AT_CT, bit: 0 }, flip(H.AT_CT), 'order', 'valid-row');
  for (const [name, length, why] of [
    ['truncated-below-the-minimum', H.OVERHEAD - 1, 'One byte short of the smallest blob that can open.'],
    ['truncated-no-tag', vb.length - H.TAG_BYTES, 'The tag cut off.'],
    ['truncated-by-one', vb.length - 1, 'The last byte cut off.'],
    ['truncated-to-eph', H.AT_CT, 'The id and eph alone.'],
    ['id-alone', 1, 'The id byte alone.'],
  ]) {
    change(name, why, { how: 'truncate', length }, vb.slice(0, length), 'truncate');
  }
  change('one-byte-added', 'A zero byte added after the tag.', { how: 'append', bytesB64: b64u(new Uint8Array([0])) }, concat(vb, new Uint8Array([0])), 'append');
  change('id-set-to-01', 'The id byte of a hybrid blob set to 0x01: old_seal from the id alone, nothing opened.', { how: 'set-id', id: 1 }, concat(new Uint8Array([1]), vb.slice(1)), 'other-id');
  for (const id of [0x00, 0x03, 0x80, 0xff]) {
    change('id-set-to-' + id.toString(16).padStart(2, '0'), `The id byte set to 0x${id.toString(16).padStart(2, '0')}: a newer andvari's form.`, { how: 'set-id', id },
      concat(new Uint8Array([id]), vb.slice(1)), 'other-id');
  }
  change('empty', 'An empty outer, with a MAC over the empty bytes.', { how: 'empty' }, new Uint8Array(0), 'empty');

  // The old form, and a bare seal.
  const genuine = utf8(outerText());
  const oldBox = boxSeal(N.nPub, genuine, fixed(label('old-form-eph')));
  push('old-form-that-opens', 'A working outer of the form before the hybrid seal, 0x01 || crypto_box_seal(nPub, outer), as an older existing device writes it: old_seal, never opened.',
    concat(new Uint8Array([1]), oldBox), { form: 'old', kind: 'old', extra: { opensAsOld: true, plaintextUtf8: outerText() } });
  let bare = null;
  for (let i = 0; bare === null; i++) {
    const candidate = boxSeal(N.nPub, genuine, fixed(label('bare-eph/' + i)));
    if (candidate[0] !== H.ID && candidate[0] !== H.OLD_ID) bare = candidate;
  }
  push('bare-seal-without-an-id', 'crypto_box_seal(nPub, outer) with no id byte: refused by its first byte, never opened as a bare seal.', bare, { form: 'other', kind: 'bare' });
  push('order-mac-before-old-seal', 'The working old-form outer with a MAC under the earlier link: bad_mac first.',
    concat(new Uint8Array([1]), oldBox), { form: 'old', kind: 'order', approveMacBy: 'earlier-link' });
  push('order-mac-before-the-cap', 'The one-past-the-cap blob with a MAC under the earlier link: bad_mac first.',
    mustUnb64u(byName.get('one-past-the-cap').outerB64), { kind: 'order', approveMacBy: 'earlier-link' });
  push('order-id-before-length', 'An id 0x01 and ten bytes: old_seal from the id, before any length check.', concat(new Uint8Array([1]), new Uint8Array(10)), { form: 'old', kind: 'order' });

  // ---- the sealer's refusals ----
  const offBit = N.ekHash.slice();
  offBit[0] ^= 1;
  const sealRefusals = [
    ['another-mlkem-key', 'Another device\'s valid ML-KEM key, against the hash the claim\'s MAC covers (this device\'s nKem).', N.nPub, O.ek, N.ekHash],
    ['anchor-one-bit-off', 'This device\'s nKem against a hash one bit off.', N.nPub, N.ek, offBit],
    ['key-fails-the-modulus-check', 'A key FIPS 203 refuses (first coefficient 3,329), under its own hash.', N.nPub, refused, sha256(refused)],
    ['key-one-byte-short', 'A key of 1,183 bytes, under its own hash.', N.nPub, short, sha256(short)],
    ['npub-of-small-order', 'nPub is a point of small order (u = 1); the ML-KEM key is sound and covered.', lowOrder, N.ek, N.ekHash],
  ].map(([name, why, pkX, ek, anchor]) => {
    const out = H.seal({ purpose: H.PURPOSE, pkX, ek, anchorEkSha256: anchor, plaintext: genuine, ephPriv: ephOf('refusal/' + name), m: mOf('refusal/' + name) });
    if (out.blob) throw new Error('devicelink-hybrid: a refusal row sealed: ' + name);
    return { name, why, nPubB64: b64u(pkX), nKemB64: b64u(ek), anchorEkSha256Hex: hex(anchor), expect: out.refused };
  });

  return {
    _about: [
      'The device link with outer sealed by the hybrid seal (spec 01 sections 6.7 to 6.9; spec 03 sections 16.1, 16.4, 16.5 and 16.6). E is the existing device, N the new one. N makes a fresh X25519 pair (nPub) and a fresh ML-KEM-768 pair (nKem) for the link; the claim carries both, and the claim MAC and the comparison code cover nKemHash = hexLower(SHA-256(raw nKem)). E seals outer only to keys the MAC covers and the typed code confirmed.',
      'Written by the independent oracle in tools/vector-gen/oracle (src/files/devicelink-hybrid.mjs and src/hybridouter.mjs: @noble X25519, HKDF-SHA-256 and XChaCha20-Poly1305; ML-KEM-768 from the pure-Python FIPS 203 of tools/hybrid-vectors/python through src/mlkem_bridge.py). No andvari engine code. The seal is first proven on hybrid-seal.json (oracle.provenOn). Regenerate with npm run generate there; npm run check fails on any difference.',
      'outer rows: N\'s checks before any password prompt, with N\'s keys devices.newDevice and the link link, in this order: bad_mac (approveMac covers the raw sealed bytes); the id (old_seal for 0x01; needs_newer_andvari for any other id, an empty blob and a bare seal); outer_unopenable (also an outer over 2,851 characters, before any key is used); bad_outer; origin_mismatch; ok. keyUsed says whether a key of N may be used for the row; sealOpens whether the blob opens under device-link-outer with both of N\'s keys.',
      'A row with seal names its inputs: purpose, whose nPub (x25519) and whose nKem (mlkem), the raw ephemeral X25519 secret, the ML-KEM message and the plaintext; sealing them again must give outerB64 byte for byte. A row with changed is its base row changed as it says; its approveMac is over the changed bytes (approveMacBy link) unless it says otherwise.',
      'claim rows: E on the claim it reads back: bad_claim (a field outside its type; nKem must be canonical unpadded base64url of exactly 1,184 bytes that pass FIPS 203 section 7.2; a claim without nKem, as a build before the hybrid seal sends it, is bad_claim) then bad_mac. sealRefusals: E\'s sealer must refuse each row before any encapsulation (ek_not_anchored, ek_input, recipient_key); nothing falls back to X25519 alone.',
      'The web client and the extension run no device link; the web grades these rows at the level of the seal and of the MACs only, as test code.',
    ],
    spec: 'spec 01 sections 6.7, 6.8 and 6.9; spec 03 sections 16.1, 16.4, 16.5 and 16.6',
    oracle: { seal: 'tools/vector-gen/oracle/src/hybridouter.mjs', sources: H.sourceSha256(), provenOn: 'hybrid-seal.json', seals: proof.seals, opens: proof.opens },
    origin: X,
    account: { userId: alice.userId, email: EMAIL },
    link: describeLink(SECRET),
    earlierLink: describeLink(EARLIER_SECRET),
    devices: { newDevice: describeDevice(N), otherDevice: describeDevice(O) },
    nonces: { nonceNB64: b64u(NONCE_N), commitN: COMMIT_N, nonceEB64: b64u(NONCE_E) },
    sizes: {
      overhead: H.OVERHEAD, outerPlaintextMaxBytes: H.OUTER_PLAINTEXT_MAX_BYTES, outerMaxBytes: H.OUTER_MAX_BYTES,
      outerMaxChars: H.OUTER_MAX_CHARS, onePastChars: H.OUTER_MAX_CHARS + 1,
    },
    macs: {
      claim: macClaim,
      approve: [{
        why: 'the approve MAC over the hybrid outer: the lowercase hex SHA-256 of the raw sealed bytes',
        macKeyB64: b64u(L.macKey), linkId: L.linkId, outerB64: valid.outerB64, outerSha256Hex: hex(sha256(vb)),
        inputUtf8: approveMacInput({ linkId: L.linkId, outer: vb }), approveMac: valid.approveMac,
      }],
    },
    code,
    claim: claimRows,
    outer: rows,
    sealRefusals,
  };
}

/** Grades the committed file with this oracle's own verifiers, as a consumer would. */
export function grade(doc) {
  const failures = [];
  let rows = 0;
  const secret = mustUnb64u(doc.link.secretB64);
  const earlier = mustUnb64u(doc.earlierLink.secretB64);
  const L = deriveDeviceLink(secret);
  const EARLIER = deriveDeviceLink(earlier);
  if (L.linkId !== doc.link.linkId || b64u(L.macKey) !== doc.link.macKeyB64) failures.push('link: not what its secret gives');
  const devices = {};
  for (const [name, d] of Object.entries(doc.devices)) {
    const nSec = mustUnb64u(d.nSecB64);
    const pair = H.kemPairFromSeed(mustUnb64u(d.kemSeedB64));
    devices[name] = { nSec, nPub: H.x25519Public(nSec), ek: pair.ek, dk: pair.dk };
    if (b64u(devices[name].nPub) !== d.nPubB64 || b64u(pair.ek) !== d.nKemB64 || hex(sha256(pair.ek)) !== d.nKemHashHex) {
      failures.push(`devices.${name}: not what its seeds give`);
    }
  }
  const N = devices.newDevice;
  for (const r of doc.macs.claim) {
    rows++;
    const input = claimMacInput({ linkId: r.linkId, nPub: r.nPub, nKemHash: r.nKemHashHex, name: r.name, platform: r.platform, commitN: r.commitN });
    if (input !== r.inputUtf8 || mac(mustUnb64u(r.macKeyB64), input) !== r.mac) failures.push('macs.claim: a row does not reproduce');
  }
  for (const r of doc.macs.approve) {
    rows++;
    if (mac(L.macKey, approveMacInput({ linkId: L.linkId, outer: mustUnb64u(r.outerB64) })) !== r.approveMac) failures.push('macs.approve: the row does not reproduce');
  }
  for (const r of doc.code) {
    rows++;
    const input = codeInput({ linkId: r.linkId, nPub: r.nPubB64, nKemHash: r.nKemHashHex, nonceN: mustUnb64u(r.nonceNB64), nonceE: mustUnb64u(r.nonceEB64) });
    if (input !== r.inputUtf8 || sixDigits(input).code !== r.code) failures.push('code: a row does not reproduce');
  }
  for (const r of doc.claim) {
    rows++;
    const v = checkClaim({ secret, claim: r.claim });
    if (v !== r.expect.verdict) failures.push(`claim ${r.name}: ${v}, the file says ${r.expect.verdict}`);
  }
  const byName = new Map(doc.outer.map((r) => [r.name, r]));
  for (const r of doc.outer) {
    rows++;
    const outer = mustUnb64u(r.outerB64);
    if (r.seal) {
      const s = r.seal;
      const ek = devices[s.mlkem].ek;
      const out = H.seal({
        purpose: s.purpose, pkX: devices[s.x25519].nPub, ek, anchorEkSha256: sha256(ek), plaintext: mustUnb64u(s.plaintextB64),
        ephPriv: mustUnb64u(s.ephPrivB64), m: mustUnb64u(s.mB64),
      });
      if (!out.blob || !bytesEqual(out.blob, outer)) failures.push(`outer ${r.name}: the seal does not reproduce`);
    }
    const macKey = r.approveMacBy === 'earlier-link' ? EARLIER : L;
    if (r.approveMacBy !== 'valid-row' && mac(macKey.macKey, approveMacInput({ linkId: macKey.linkId, outer })) !== r.approveMac) {
      failures.push(`outer ${r.name}: approveMac is not by ${r.approveMacBy}`);
    }
    if (r.approveMacBy === 'valid-row' && r.approveMac !== byName.get('valid').approveMac) failures.push(`outer ${r.name}: not the valid row's approveMac`);
    const v = checkOuter({ outer, approveMac: r.approveMac, secret, keys: N, pinnedOrigin: r.pinnedOrigin });
    if (v.verdict !== r.expect.verdict) failures.push(`outer ${r.name}: ${v.verdict}, the file says ${r.expect.verdict}`);
    if (v.keyUsed !== r.keyUsed) failures.push(`outer ${r.name}: keyUsed differs`);
    if (r.opensAsOld) {
      const plain = boxSealOpen(N.nPub, N.nSec, outer.slice(1));
      if (plain === null || hex(plain) !== hex(utf8(r.plaintextUtf8))) failures.push(`outer ${r.name}: not a working old-form seal`);
    }
  }
  for (const r of doc.sealRefusals) {
    rows++;
    const out = H.seal({
      purpose: H.PURPOSE, pkX: mustUnb64u(r.nPubB64), ek: mustUnb64u(r.nKemB64), anchorEkSha256: unhex(r.anchorEkSha256Hex),
      plaintext: utf8(outerText()), ephPriv: ephOf('refusal/' + r.name), m: mOf('refusal/' + r.name),
    });
    if (out.blob || out.refused !== r.expect) failures.push(`sealRefusals ${r.name}: ${out.refused ?? 'sealed'}, the file says ${r.expect}`);
  }
  return { rows, failures };
}
