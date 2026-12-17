// The operator account's identity step (spec 01 §5.7, purpose 0x0B): the step frame, its strict parse
// under the identity-step version-3 template, the open of a version-2 genesis on a device (§5.7.2) and
// the server's checks before it stores a step (§5.7.4).
//
// 0x0B is outside the purpose table every other reader shares (statement.mjs): there it stays a
// reserved code, `bad_frame`, exactly as statement-v2.json pins it. Only the reader here takes it, as
// the purpose it expects. As in statement.mjs and versioned.mjs the parse is implemented twice (the
// platform JSON parser, and a byte scanner with no parser) and the two must agree on every input, or
// the oracle throws.

import { b64u, unb64u, unhex, bytesEqual, isPrintableAscii, latin1, utf8 } from './bytes.mjs';
import { isUuid, isB64_32, isHex64, isMs, isInt } from './grammar.mjs';
import { boxKeypairFromSeed, signPubFromSeed } from './prims.mjs';
import { isFlat, PURPOSE_CODES } from './statement.mjs';
import { MAGIC, MIN_FRAME, MAX_FRAME, signFrame, frameHash, signerEquals, signerMapsTo, signatureValid } from './frame.mjs';
import { parseFrameV } from './versioned.mjs';
import { verifyGenesisV3 } from './genesis.mjs';
import { kemKeyOfSeed } from './accountkem.mjs';
import { f3Of } from './recoverycopy.mjs';

/**
 * The genesis as the open of §5.7.2 reads it: under the version-3 or the version-2 template (spec 01
 * §5.1 steps 1 to 6), each under its own `v`. Which one may then open is §5.7.2's rule, not the parse's.
 */
export const GENESIS_EITHER = { purpose: 'account-genesis', tries: [3, 2], accepts: [3, 2] };

/**
 * spec 01 §5.4 on a version-2 genesis already parsed, in its order: the signer is the seed's Ed25519 key
 * byte for byte (signer_not_pinned_key); the signature (bad_signature); identityKey (identity_mismatch);
 * userId (user_mismatch); instanceId (instance_mismatch); a served wrap's vaultId (personal_vault_mismatch).
 * A version-2 genesis names no kemKey: the step supplies it.
 */
function verifyGenesisV2(parsed, { seed, sessionUserId, pinnedInstanceId, servedWrapVaultId }) {
  const g = parsed.values;
  if (!signerEquals(parsed.signerPub, signPubFromSeed(seed))) return { verdict: 'signer_not_pinned_key' };
  if (!signatureValid(parsed)) return { verdict: 'bad_signature' };
  if (g.identityKey !== b64u(boxKeypairFromSeed(seed).publicKey)) return { verdict: 'identity_mismatch' };
  if (g.userId !== sessionUserId) return { verdict: 'user_mismatch' };
  if (g.instanceId !== pinnedInstanceId) return { verdict: 'instance_mismatch' };
  if (servedWrapVaultId !== null && servedWrapVaultId !== g.personalVaultId) return { verdict: 'personal_vault_mismatch' };
  return { verdict: 'ok' };
}

/** The step's purpose code and literal (spec 01 §5.1, the purpose table). */
export const STEP_CODE = 0x0b;
export const STEP_PURPOSE = 'identity-step';

const str = (name, check) => ({ name, kind: 'string', check });
const num = (name, check) => ({ name, kind: 'number', check });
// spec 01 §5.1, the `pqsig` place: "none", or 1 to 200 printable characters (no backslash), which a reader of today refuses.
const PQSIG = str('pqsig', (v) => typeof v === 'string' && v.length >= 1 && v.length <= 200 && !v.includes('\\'));

/** The identity-step version-3 template after `"v":3,"purpose":"identity-step"`, in order (spec 01 §5.1). */
export const STEP_FIELDS = [
  ['userId', str('uuid', isUuid)],
  ['identityKey', str('b64_32', isB64_32)],
  ['kemKey', str('hex64', isHex64)],
  ['pqSig', PQSIG],
  ['genesisHash', str('hex64', isHex64)],
  ['issuedAt', num('ms', isMs)],
];

/** The literals a statement's `purpose` may carry before step 6 decides whether it is the step's. */
const KNOWN_PURPOSES = [...Object.keys(PURPOSE_CODES), STEP_PURPOSE];

const encodeValue = (type, value) => (type.kind === 'number' ? String(value) : '"' + value + '"');

function encode(v, purpose, values) {
  let s = '{"v":' + String(v) + ',"purpose":"' + purpose + '"';
  for (const [key, type] of STEP_FIELDS) s += ',"' + key + '":' + encodeValue(type, values[key]);
  return s + '}';
}

/** A canonical step statement; throws unless every field is present and in its type. */
export function buildStep(values) {
  const known = new Set(STEP_FIELDS.map(([k]) => k));
  for (const k of Object.keys(values)) if (!known.has(k)) throw new Error('buildStep: unknown field ' + k);
  for (const [key, type] of STEP_FIELDS) {
    if (!Object.hasOwn(values, key)) throw new Error('buildStep: missing field ' + key);
    if (typeof values[key] !== type.kind || !type.check(values[key])) throw new Error(`buildStep: ${key} is not a ${type.name}: ${JSON.stringify(values[key])}`);
  }
  return encode(3, STEP_PURPOSE, values);
}

/** The ordered [key, rawToken] list of a canonical step statement, for hand mutation (build.mjs rawStatement writes it out). */
export function stepTokens(values) {
  return [['v', '3'], ['purpose', '"' + STEP_PURPOSE + '"'], ...STEP_FIELDS.map(([k, t]) => [k, encodeValue(t, values[k])])];
}

/** Steps 2 to 5 have passed: then the place (needs_newer_andvari), then step 6 (the version and the literal). */
function finish(v, purpose, values) {
  if (values.pqSig !== 'none') return { verdict: 'needs_newer_andvari' };
  if (v !== 3 || purpose !== STEP_PURPOSE) return { verdict: 'bad_statement' };
  return { verdict: 'ok', values: Object.fromEntries(STEP_FIELDS.map(([k]) => [k, values[k]])) };
}

// ---- implementation 1: spec 01 §5.1 steps 2-6, with the platform JSON parser ----

function parseByJson(bytes) {
  if (!isPrintableAscii(bytes) || !isFlat(bytes)) return { verdict: 'non_canonical' };
  const text = latin1(bytes);
  let obj;
  try {
    obj = JSON.parse(text);
  } catch {
    return { verdict: 'non_canonical' };
  }
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) return { verdict: 'non_canonical' };
  const want = ['v', 'purpose', ...STEP_FIELDS.map(([k]) => k)];
  const have = Object.keys(obj);
  if (have.length !== want.length || !want.every((k) => Object.hasOwn(obj, k))) return { verdict: 'non_canonical' };
  if (!isInt(obj.v)) return { verdict: 'non_canonical' };
  if (typeof obj.purpose !== 'string' || !KNOWN_PURPOSES.includes(obj.purpose)) return { verdict: 'non_canonical' };
  for (const [key, type] of STEP_FIELDS) if (typeof obj[key] !== type.kind || !type.check(obj[key])) return { verdict: 'non_canonical' };
  if (encode(obj.v, obj.purpose, obj) !== text) return { verdict: 'non_canonical' };
  return finish(obj.v, obj.purpose, obj);
}

// ---- implementation 2: no JSON parser; the bytes are walked against the template ----

function parseByScan(bytes) {
  if (!isPrintableAscii(bytes)) return { verdict: 'non_canonical' };
  const text = latin1(bytes);
  let pos = 0;
  const eat = (literal) => {
    if (!text.startsWith(literal, pos)) return false;
    pos += literal.length;
    return true;
  };
  const readString = () => {
    if (text[pos] !== '"') return null;
    const end = text.indexOf('"', pos + 1);
    if (end === -1) return null;
    const value = text.slice(pos + 1, end);
    if (value.includes('\\')) return null;
    pos = end + 1;
    return value;
  };
  const readNumber = () => {
    const m = /^(0|[1-9][0-9]*)/.exec(text.slice(pos));
    if (!m) return null;
    const next = text[pos + m[0].length];
    if (next !== ',' && next !== '}') return null;
    const n = Number(m[0]);
    if (!Number.isSafeInteger(n)) return null;
    pos += m[0].length;
    return n;
  };
  if (!eat('{"v":')) return { verdict: 'non_canonical' };
  const v = readNumber();
  if (v === null || !eat(',"purpose":')) return { verdict: 'non_canonical' };
  const purpose = readString();
  if (purpose === null || !KNOWN_PURPOSES.includes(purpose)) return { verdict: 'non_canonical' };
  const values = {};
  for (const [key, type] of STEP_FIELDS) {
    if (!eat(',"' + key + '":')) return { verdict: 'non_canonical' };
    const value = type.kind === 'number' ? readNumber() : readString();
    if (value === null || !type.check(value)) return { verdict: 'non_canonical' };
    values[key] = value;
  }
  if (!eat('}') || pos !== text.length) return { verdict: 'non_canonical' };
  return finish(v, purpose, values);
}

/** Strict parse of step statement bytes: { verdict: 'ok', values } or non_canonical / needs_newer_andvari / bad_statement. */
export function parseStepStatement(bytes) {
  const a = parseByJson(bytes);
  const b = parseByScan(bytes);
  if (a.verdict !== b.verdict || JSON.stringify(a.values) !== JSON.stringify(b.values)) {
    throw new Error(`identitystep: the parsers disagree (${a.verdict} vs ${b.verdict}) on: ${latin1(bytes)}`);
  }
  return a;
}

/**
 * spec 01 §5.1 step 1 with 0x0B as the purpose the caller expects: shorter than 4 bytes is bad_frame;
 * another magic, the version byte included, unknown_format; a length outside 103..1125 or any other
 * purpose code bad_frame. Then the statement's strict parse.
 */
export function parseStepFrame(frame) {
  if (frame.length < 4) return { verdict: 'bad_frame' };
  if (!bytesEqual(frame.slice(0, 4), MAGIC)) return { verdict: 'unknown_format' };
  if (frame.length < MIN_FRAME || frame.length > MAX_FRAME) return { verdict: 'bad_frame' };
  if (frame[4] !== STEP_CODE) return { verdict: 'bad_frame' };
  const parts = { purposeCode: STEP_CODE, signerPub: frame.slice(5, 37), signature: frame.slice(37, 101), statementBytes: frame.slice(101) };
  const parsed = parseStepStatement(parts.statementBytes);
  if (parsed.verdict !== 'ok') return { verdict: parsed.verdict };
  return { verdict: 'ok', ...parts, values: parsed.values };
}

/** Sign a step statement (canonical or not) with the joint key of `seed`. */
export function signStep(seed, statementText) {
  return signFrame(STEP_CODE, seed, utf8(statementText)).frame;
}

const shortForm = (f3Hex) => f3Hex.slice(0, 32);

/**
 * spec 01 §5.7.2, the open of an account on a device that holds its identity seed. `operators` are the
 * operator pairs the device holds ([{ userId, operatorSignKey }]: its pinned card's, and the one it kept
 * with a step it accepted); `keptStepHash` the step hash it keeps for the account, or null; `stepFrame`
 * the served step, or null. The first failure decides. Returns { verdict } or, when the account opens,
 * { verdict: 'ok', shortForm, stepHash } (stepHash null for a version-3 genesis).
 */
export function openAccount({ seed, sessionUserId, servedIdentityPub, genesisFrame, stepFrame, operators, keptStepHash, pinnedInstanceId, servedWrapVaultId }) {
  const identityPub = boxKeypairFromSeed(seed).publicKey;
  const signPub = signPubFromSeed(seed);
  const kemKey = kemKeyOfSeed(seed);
  // 1. the served identityPub, a genesis served, the genesis parse under either template
  if (!bytesEqual(servedIdentityPub, identityPub)) return { verdict: 'identity_mismatch' };
  if (genesisFrame === null) return { verdict: 'no_genesis' };
  const g = parseFrameV(genesisFrame, GENESIS_EITHER);
  if (g.verdict !== 'ok') return { verdict: g.verdict };
  // 2. a version-3 genesis: §5.4 as today; a step served beside it is bad_statement
  if (g.version === 3) {
    const v3 = verifyGenesisV3({ frame: genesisFrame, seed, kemKey, sessionUserId, pinnedInstanceId, servedWrapVaultId });
    if (v3.verdict !== 'ok') return { verdict: v3.verdict };
    if (stepFrame !== null) return { verdict: 'bad_statement' };
    return { verdict: 'ok', shortForm: shortForm(f3Of(identityPub, unhex(kemKey))), stepHash: null };
  }
  // 3. a version-2 genesis whose userId no handed pair names; the step is not read
  const named = operators.filter((o) => o.userId === g.values.userId);
  if (named.length === 0) return { verdict: 'bad_statement' };
  // 4. §5.4 under the version-2 template, each check with its own verdict
  const v2 = verifyGenesisV2(g, { seed, sessionUserId, pinnedInstanceId, servedWrapVaultId });
  if (v2.verdict !== 'ok') return { verdict: v2.verdict };
  // 5. no step served
  if (stepFrame === null) return { verdict: 'no_identity_step' };
  // 6. the step frame and its statement
  const s = parseStepFrame(stepFrame);
  if (s.verdict !== 'ok') return { verdict: s.verdict };
  // 7. the signer is the seed's Ed25519 key AND the operatorSignKey of a pair naming the account, byte for byte
  if (!signerEquals(s.signerPub, signPub) || !named.some((o) => signerEquals(s.signerPub, o.operatorSignKey))) return { verdict: 'signer_not_pinned_key' };
  // 8. the signature over M
  if (!signatureValid(s)) return { verdict: 'bad_signature' };
  // 9. the step names this genesis and this account's keys
  const v = s.values;
  if (v.genesisHash !== frameHash(genesisFrame) || v.userId !== sessionUserId || v.identityKey !== b64u(identityPub) || v.kemKey !== kemKey) {
    return { verdict: 'identity_mismatch' };
  }
  // 10. a kept step hash that is not this step's
  const stepHash = frameHash(stepFrame);
  if (keptStepHash !== null && keptStepHash !== stepHash) return { verdict: 'identity_mismatch' };
  // 11. F3 from the step's identityKey and kemKey, with the empty place
  return { verdict: 'ok', shortForm: shortForm(f3Of(unb64u(v.identityKey), unhex(v.kemKey))), stepHash };
}

/**
 * spec 01 §5.7.4, the server's answer to a step posted from the session of `callerUserId` (not a web
 * session), in order: no card names the caller as operator (not_operator, before the body is read); a
 * step is stored, or the stored genesis is version 3 (step_taken, before the step is parsed); any check of
 * the step fails (bad_step); else the step is stored (stored). `cards` are the stored chain's operator
 * pairs ([{ userId, operatorSignKey }]); the server holds no seed, so it cannot check kemKey.
 */
export function serverTakesStep({ callerUserId, cards, storedGenesisFrame, storedIdentityPub, stepStored, stepFrame }) {
  const naming = cards.filter((c) => c.userId === callerUserId);
  if (naming.length === 0) return 'not_operator';
  if (stepStored) return 'step_taken';
  const stored = parseFrameV(storedGenesisFrame, GENESIS_EITHER);
  if (stored.verdict !== 'ok') throw new Error('identitystep: a stored genesis that does not parse is not a server state');
  if (stored.version === 3) return 'step_taken';
  const s = parseStepFrame(stepFrame);
  if (s.verdict !== 'ok') return 'bad_step';
  if (!naming.some((c) => signerEquals(s.signerPub, c.operatorSignKey))) return 'bad_step';
  if (!signerMapsTo(s.signerPub, storedIdentityPub)) return 'bad_step';
  if (!signatureValid(s)) return 'bad_step';
  if (s.values.genesisHash !== frameHash(storedGenesisFrame)) return 'bad_step';
  if (s.values.userId !== callerUserId) return 'bad_step';
  if (s.values.identityKey !== b64u(storedIdentityPub)) return 'bad_step';
  return 'stored';
}
