// next/operator-accept.json: the incoming operator's acceptance of a handover card (spec 01 §5.8, purpose 0x0D,
// version 3), checked in the order of §5.8 against the card it would be stored with.

import { b64u, hex, mustUnb64u, utf8 } from '../bytes.mjs';
import { edNegate } from '../prims.mjs';
import { assembleFrame, frameHash, signFrame } from '../frame.mjs';
import { signed, nameOf } from '../build.mjs';
import { bob, carol, describe, fixed, ids, operator, DAY, T0 } from '../cast.mjs';
import {
  ACCEPT_CODE, ACCEPT_LITERAL, ACCEPT_VERSION, SKEW_MS, WINDOW_MAX_MS, encodeAccept, verifyAccept,
} from '../operatoraccept.mjs';

export const file = 'next/operator-accept.json';

const SEQ = 2;
const PREV = hex(fixed('operator-accept/head'));
const NOW = T0 + DAY;

/** The card bob's acceptance is checked against: position 2 after PREV, naming bob with his own key. */
const CARD = {
  instanceId: ids.instance,
  seq: SEQ,
  prev: PREV,
  operator: bob.userId,
  operatorSignKeyB64: b64u(bob.signPub),
  genesisSignKeyB64: b64u(bob.signPub),
  nowMs: NOW,
};

function honestValues(over = {}) {
  return {
    instanceId: ids.instance, seq: SEQ, prev: PREV, operator: bob.userId, operatorSignKey: b64u(bob.signPub),
    issuedAt: NOW, expiresAt: NOW + DAY, ...over,
  };
}

const signedText = (signer, text, code = ACCEPT_CODE) => signFrame(code, signer.seed, text);

function buildValid() {
  const rows = [];
  const add = (why, values, card = {}) => {
    const statement = encodeAccept(values);
    const made = signedText(bob, statement);
    rows.push({
      why, ...CARD, ...card, statementUtf8: statement, messageHex: hex(made.message), signatureB64: b64u(made.signature),
      frameB64: b64u(made.frame), frameHash: frameHash(made.frame), verdict: 'ok',
    });
  };
  add('bob accepts position 2 for one day, the clock at issuedAt', honestValues());
  add('a window of exactly 7 days, the clock 1 ms before its end', honestValues({ issuedAt: NOW + 1 - WINDOW_MAX_MS, expiresAt: NOW + 1 }));
  add('issuedAt exactly five minutes ahead of the clock', honestValues({ issuedAt: NOW + SKEW_MS, expiresAt: NOW + SKEW_MS + DAY }));
  return rows;
}

function buildRefused() {
  const rows = [];
  const add = (why, frame, card = {}) => rows.push({ why, ...CARD, ...card, frameB64: b64u(frame) });
  const honest = signedText(bob, encodeAccept(honestValues())).frame;
  const text = (values, v, purpose) => encodeAccept(values, v, purpose);
  const raw = (s) => signedText(bob, s).frame;

  // 1. the frame
  add('three bytes', honest.slice(0, 3));
  add('another version byte', Uint8Array.of(0x61, 0x76, 0x73, 0x03, ...honest.slice(4)));
  add('102 bytes: shorter than any frame', honest.slice(0, 102));
  add('the statement under the instance card\'s purpose code', signedText(bob, encodeAccept(honestValues()), 0x04).frame);
  add('the statement under purpose code 0x0c', signedText(bob, encodeAccept(honestValues()), 0x0c).frame);
  add('the statement under purpose code 0x0b', signedText(bob, encodeAccept(honestValues()), 0x0b).frame);
  add('the handover card itself, a valid instance card (0x04) signed by the outgoing operator, offered as the acceptance', signed('instance-card', operator, {
    instanceId: ids.instance, seq: SEQ, prev: PREV, origin: 'https://vault.example.org', name: nameOf('Example Vault'), kind: 'private',
    operator: bob.userId, operatorSignKey: b64u(bob.signPub), recoveryFp: 'none', issuedAt: NOW,
  }).frame);
  // 1. the statement's parse
  add('a tab before the first key', raw('{\t' + text(honestValues()).slice(1)));
  add('a space after a colon', raw(text(honestValues()).replace('"seq":', '"seq": ')));
  add('operator after operatorSignKey', raw(text(honestValues()).replace(
    `,"operator":"${bob.userId}","operatorSignKey":"${b64u(bob.signPub)}"`,
    `,"operatorSignKey":"${b64u(bob.signPub)}","operator":"${bob.userId}"`,
  )));
  add('a key too many', raw(text(honestValues()).slice(0, -1) + ',"note":"x"}'));
  add('no expiresAt', raw(text(honestValues()).replace(`,"expiresAt":${NOW + DAY}`, '')));
  add('seq as a string', raw(text(honestValues()).replace(`"seq":${SEQ}`, `"seq":"${SEQ}"`)));
  add('a nested object', raw(text(honestValues()).replace(`"seq":${SEQ}`, '"seq":{"n":2}')));
  add('a literal no template knows', raw(text(honestValues(), 3, 'operator-accepted')));
  add('a byte outside printable ASCII', raw(text(honestValues()).replace('"seq"', '"s' + String.fromCharCode(0x7f) + 'q"')));
  add('the instance card\'s literal', raw(text(honestValues(), 3, 'instance-card')));
  add('version 2', raw(text(honestValues(), 2)));
  add('expiresAt equal to issuedAt', raw(text(honestValues({ expiresAt: NOW }))));
  add('expiresAt before issuedAt', raw(text(honestValues({ expiresAt: NOW - 1 }))));
  add('a window of 7 days and 1 ms', raw(text(honestValues({ expiresAt: NOW + WINDOW_MAX_MS + 1 }))));
  // 2. the signer
  add('bob\'s statement signed by carol', signedText(carol, encodeAccept(honestValues())).frame);
  add('signed by bob, naming carol\'s key', raw(text(honestValues({ operatorSignKey: b64u(carol.signPub) }))));
  add('signed by bob, naming the negation of bob\'s key', raw(text(honestValues({ operatorSignKey: b64u(edNegate(bob.signPub)) }))));
  add('the card names carol\'s key', honest, { operatorSignKeyB64: b64u(carol.signPub) });
  add('the named account has no genesis', honest, { genesisSignKeyB64: null });
  add('the named account\'s genesis was signed by carol\'s key', honest, { genesisSignKeyB64: b64u(carol.signPub) });
  // 3. the signature
  const flipped = honest.slice();
  flipped[37] ^= 0x01;
  add('one bit of the signature flipped', flipped);
  const statementBytes = utf8(encodeAccept(honestValues()));
  add('the signature of another statement', assembleFrame(ACCEPT_CODE, bob.signPub, signedText(bob, encodeAccept(honestValues({ seq: 3 }))).signature, statementBytes));
  add('two faults, the signature wins: one bit of the signature flipped and the clock past expiresAt', flipped, { nowMs: NOW + DAY + 1 });
  // 4. the card
  add('another instanceId', raw(text(honestValues({ instanceId: ids.otherInstance }))));
  add('seq one above the card\'s', raw(text(honestValues({ seq: SEQ + 1 }))));
  add('seq one below the card\'s', raw(text(honestValues({ seq: SEQ - 1 }))));
  add('prev of zeros', raw(text(honestValues({ prev: '0'.repeat(64) }))));
  add('operator naming carol', raw(text(honestValues({ operator: carol.userId }))));
  // 5. the clock
  add('issuedAt five minutes and 1 ms ahead of the clock', raw(text(honestValues({ issuedAt: NOW + SKEW_MS + 1, expiresAt: NOW + SKEW_MS + 1 + DAY }))));
  add('the clock at expiresAt exactly', raw(text(honestValues({ issuedAt: NOW - DAY, expiresAt: NOW }))));
  add('the clock past expiresAt', honest, { nowMs: NOW + DAY + 1 });

  for (const row of rows) row.verdict = verifyAccept(mustUnb64u(row.frameB64), ctxOf(row)).verdict;
  return rows;
}

function ctxOf(row) {
  return {
    instanceId: row.instanceId, seq: row.seq, prev: row.prev, operator: row.operator,
    operatorSignKey: mustUnb64u(row.operatorSignKeyB64),
    genesisSignKey: row.genesisSignKeyB64 === null ? null : mustUnb64u(row.genesisSignKeyB64),
    nowMs: row.nowMs,
  };
}

export function build() {
  return {
    _about: [
      'The incoming operator\'s acceptance of a handover card (spec 01 §5.8): purpose code 0x0d, outside the purposes of statement-v2.json, version 3 only.',
      'Every row is checked against the card it carries: instanceId, seq, prev, operator and operatorSignKeyB64 (the card\'s), genesisSignKeyB64 (the key that signed the genesis of the account the card names; null for none) and nowMs (the verifier\'s clock).',
      'Order of the checks, the first failure is the verdict: the frame (bad_frame, unknown_format; any purpose code but 0x0d is bad_frame); the statement (non_canonical; bad_statement for v other than 3, another purpose literal, or the window rule expiresAt > issuedAt and expiresAt - issuedAt <= windowMaxMs); the signer, byte-equal to the statement\'s operatorSignKey, the card\'s and the genesis key (bad_signer); the signature (bad_signature); instanceId (instance_mismatch); seq and prev (position_mismatch); operator (operator_mismatch); issuedAt <= nowMs + skewMs (not_yet_valid); nowMs < expiresAt (expired).',
      'valid: the canonical statement, the signed message M, the deterministic signature, the frame and its hash for each; every one verifies. refused: one verdict per row.',
    ],
    purposeCode: ACCEPT_CODE,
    literal: ACCEPT_LITERAL,
    version: ACCEPT_VERSION,
    windowMaxMs: WINDOW_MAX_MS,
    skewMs: SKEW_MS,
    keys: { bob: describe(bob), carol: describe(carol) },
    valid: buildValid(),
    refused: buildRefused(),
  };
}

export function grade(doc) {
  const failures = [];
  let rows = 0;
  for (const section of ['valid', 'refused']) {
    for (const row of doc[section]) {
      rows++;
      const got = verifyAccept(mustUnb64u(row.frameB64), ctxOf(row)).verdict;
      if (got !== row.verdict) failures.push(`${section} "${row.why}": oracle says ${got}, the file says ${row.verdict}`);
      if (section === 'refused' && row.verdict === 'ok') failures.push(`refused "${row.why}": the row verifies`);
    }
  }
  return { rows, failures };
}
