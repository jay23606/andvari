// The operator acceptance (spec 01 §5.8, purpose 0x0D, version 3): the oracle's own verifier, written from the
// spec text alone. The purpose code is not one of PURPOSE_CODES: no other purpose's helper splits a 0x0D frame.

import { bytesEqual, isPrintableAscii, latin1, mustUnb64u } from './bytes.mjs';
import { isB64_32, isHex64, isInt, isMs, isUuid } from './grammar.mjs';
import { edVerify } from './prims.mjs';
import { MAGIC, MAX_FRAME, MIN_FRAME, signedMessage } from './frame.mjs';
import { PURPOSE_CODES, isFlat } from './statement.mjs';

export const ACCEPT_CODE = 0x0d;
export const ACCEPT_LITERAL = 'operator-accept';
export const ACCEPT_VERSION = 3;
export const WINDOW_MAX_MS = 604800000;
export const SKEW_MS = 300000;

/** The version-3 template after `v` and `purpose`, in its order (spec 01 §5.1). */
export const ACCEPT_FIELDS = [
  ['instanceId', { kind: 'string', check: isUuid }],
  ['seq', { kind: 'number', check: isInt }],
  ['prev', { kind: 'string', check: isHex64 }],
  ['operator', { kind: 'string', check: isUuid }],
  ['operatorSignKey', { kind: 'string', check: isB64_32 }],
  ['issuedAt', { kind: 'number', check: isMs }],
  ['expiresAt', { kind: 'number', check: isMs }],
];

const KNOWN_LITERALS = [...Object.keys(PURPOSE_CODES), ACCEPT_LITERAL];

/** The canonical text of an acceptance with `values` under `v` and `purpose`. */
export function encodeAccept(values, v = ACCEPT_VERSION, purpose = ACCEPT_LITERAL) {
  let s = '{"v":' + String(v) + ',"purpose":"' + purpose + '"';
  for (const [key, type] of ACCEPT_FIELDS) s += ',"' + key + '":' + (type.kind === 'number' ? String(values[key]) : '"' + values[key] + '"');
  return s + '}';
}

/** The statement's parse: non_canonical, then bad_statement (v, the literal, the window rule). */
export function parseAcceptStatement(bytes) {
  if (bytes.length < 2 || bytes.length > 1024) return { verdict: 'bad_frame' };
  if (!isPrintableAscii(bytes) || !isFlat(bytes)) return { verdict: 'non_canonical' };
  const text = latin1(bytes);
  let obj;
  try {
    obj = JSON.parse(text);
  } catch {
    return { verdict: 'non_canonical' };
  }
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) return { verdict: 'non_canonical' };
  const want = ['v', 'purpose', ...ACCEPT_FIELDS.map(([k]) => k)];
  const have = Object.keys(obj);
  if (have.length !== want.length || !want.every((k) => Object.hasOwn(obj, k))) return { verdict: 'non_canonical' };
  if (!isInt(obj.v)) return { verdict: 'non_canonical' };
  if (typeof obj.purpose !== 'string' || !KNOWN_LITERALS.includes(obj.purpose)) return { verdict: 'non_canonical' };
  for (const [key, type] of ACCEPT_FIELDS) {
    if (typeof obj[key] !== type.kind || !type.check(obj[key])) return { verdict: 'non_canonical' };
  }
  if (encodeAccept(obj, obj.v, obj.purpose) !== text) return { verdict: 'non_canonical' };
  if (obj.v !== ACCEPT_VERSION || obj.purpose !== ACCEPT_LITERAL) return { verdict: 'bad_statement' };
  if (!(obj.expiresAt > obj.issuedAt) || obj.expiresAt - obj.issuedAt > WINDOW_MAX_MS) return { verdict: 'bad_statement' };
  return { verdict: 'ok', values: Object.fromEntries(ACCEPT_FIELDS.map(([k]) => [k, obj[k]])) };
}

const keyEquals = (a, b) => a !== null && b !== null && a.length === 32 && b.length === 32 && bytesEqual(a, b);

/**
 * The checks of spec 01 §5.8 in their order. `ctx`: { instanceId, seq, prev, operator, operatorSignKey (bytes),
 * genesisSignKey (bytes or null), nowMs }. Returns { verdict } with 'ok' or the first refusal.
 */
export function verifyAccept(frame, ctx) {
  if (frame.length < 4) return { verdict: 'bad_frame' };
  if (!bytesEqual(frame.slice(0, 4), MAGIC)) return { verdict: 'unknown_format' };
  if (frame.length < MIN_FRAME || frame.length > MAX_FRAME) return { verdict: 'bad_frame' };
  if (frame[4] !== ACCEPT_CODE) return { verdict: 'bad_frame' };
  const signerPub = frame.slice(5, 37);
  const signature = frame.slice(37, 101);
  const statement = frame.slice(101);
  const parsed = parseAcceptStatement(statement);
  if (parsed.verdict !== 'ok') return { verdict: parsed.verdict };
  const v = parsed.values;
  const named = mustUnb64u(v.operatorSignKey);
  if (!keyEquals(signerPub, named) || !keyEquals(signerPub, ctx.operatorSignKey) || !keyEquals(signerPub, ctx.genesisSignKey)) {
    return { verdict: 'bad_signer' };
  }
  if (!edVerify(signerPub, signedMessage(ACCEPT_CODE, signerPub, statement), signature)) return { verdict: 'bad_signature' };
  if (v.instanceId !== ctx.instanceId) return { verdict: 'instance_mismatch' };
  if (v.seq !== ctx.seq || v.prev !== ctx.prev) return { verdict: 'position_mismatch' };
  if (v.operator !== ctx.operator) return { verdict: 'operator_mismatch' };
  if (v.issuedAt > ctx.nowMs + SKEW_MS) return { verdict: 'not_yet_valid' };
  if (!(ctx.nowMs < v.expiresAt)) return { verdict: 'expired' };
  return { verdict: 'ok', values: v };
}
