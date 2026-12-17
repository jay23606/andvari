// identity-step.json: the operator account's identity step (spec 01 §5.7, purpose 0x0B). Each row is one
// open of an account on a device that holds its identity seed (§5.7.2), with the served genesis, the served
// step (or none), the operator pairs the device holds and the step hash it keeps; where the server would see
// the row, also the server's answer to the step (§5.7.4). The two seeds are f3.json's seed rows, so the
// account ID of every row that opens is f3.json's short form, made by other engines. Graded by core only
// (JVM, Android unit tests and iOS, through its common tests): the web vault and the extension never open
// the operator account (§5.7.3), and the server's checks are core's.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64u, mustUnb64u, hex, unhex, utf8 } from '../bytes.mjs';
import { boxKeypairFromSeed, signPubFromSeed, edSignNegated, edNegate } from '../prims.mjs';
import { assembleFrame, signedMessage, signFrame, frameHash, signatureValid, signerMapsTo, signerEquals } from '../frame.mjs';
import { buildStatementV } from '../versioned.mjs';
import { rawStatement, withToken, withoutKey } from '../build.mjs';
import { kemKeyOfSeed } from '../accountkem.mjs';
import { f3Of } from '../recoverycopy.mjs';
import { STEP_CODE, buildStep, stepTokens, signStep, parseStepFrame, openAccount, serverTakesStep } from '../identitystep.mjs';

export const file = 'identity-step.json';

const f3Path = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../../../spec/test-vectors/f3.json');

// The fixed values of every row: the account's userId (the session's on every row), another account's, the
// instance (the pinned card's), the personal vault (the served wrap's), the genesis's createdAt and the step's issuedAt.
const USER = '11111111-1111-4111-8111-111111111111';
const OTHER_USER = '22222222-2222-4222-8222-222222222222';
const INSTANCE = 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee';
const VAULT = '33333333-3333-4333-8333-333333333333';
const CREATED = 1794744000000;
const ISSUED = 1794745000000;
const GENESIS_CODE = 0x05;
const ZEROS = '0'.repeat(64);
const ROWS = 30;

const q = (s) => '"' + s + '"';

/** f3.json's two seed rows, with the keys the oracle derives from each seed checked against that file. */
function seedRows() {
  const f3 = JSON.parse(fs.readFileSync(f3Path, 'utf8'));
  const cases = f3.cases.filter((c) => typeof c.identitySeed === 'string');
  if (cases.length !== 2) throw new Error('identity-step: f3.json must have its two seed rows');
  return cases.map((c) => {
    const seed = unhex(c.identitySeed);
    const identityPub = boxKeypairFromSeed(seed).publicKey;
    const kemKey = kemKeyOfSeed(seed);
    const f3 = f3Of(identityPub, unhex(kemKey));
    if (hex(identityPub) !== c.identityPub || kemKey !== c.ekSha256 || f3 !== c.f3 || f3.slice(0, 32) !== c.shortForm) {
      throw new Error(`identity-step: the oracle's keys of f3.json ${c.name} are not that file's`);
    }
    return { name: c.name, seed, identityPub, signPub: signPubFromSeed(seed), key: b64u(identityPub), kemKey, shortForm: c.shortForm };
  });
}

const v2Values = (userId, k) => ({ userId, identityKey: k.key, instanceId: INSTANCE, personalVaultId: VAULT, createdAt: CREATED });
/** The version-2 genesis of account `k` under `userId`, signed by `signer` (spec 01 §5.1, the template every genesis had before version 3). */
const v2Genesis = (userId, k, signer = k) => signFrame(GENESIS_CODE, signer.seed, buildStatementV('account-genesis', 2, v2Values(userId, k))).frame;
/** The version-3 genesis of account `k` under `userId`. */
const v3Genesis = (userId, k) => signFrame(GENESIS_CODE, k.seed, buildStatementV('account-genesis', 3, {
  userId, identityKey: k.key, kemKey: k.kemKey, pqSig: 'none', instanceId: INSTANCE, personalVaultId: VAULT, createdAt: CREATED,
})).frame;
/** The step's fields for account `k` under `userId` over `genesis`, in the template's order. */
const stepValues = (userId, k, genesis, issuedAt = ISSUED) => ({
  userId, identityKey: k.key, kemKey: k.kemKey, pqSig: 'none', genesisHash: frameHash(genesis), issuedAt,
});
/** `name` taken out of a token list and put back right after `after`. */
function moved(list, name, after) {
  const item = list.find(([k]) => k === name);
  const rest = list.filter(([k]) => k !== name);
  const at = rest.findIndex(([k]) => k === after);
  if (!item || at === -1) throw new Error('identity-step: cannot move ' + name);
  return [...rest.slice(0, at + 1), item, ...rest.slice(at + 1)];
}

const pairsIn = (operators) => operators.map((o) => ({ userId: o.userId, operatorSignKey: o.key }));

function buildRows(A, B) {
  const rows = [];
  const names = new Set();

  const aV2 = v2Genesis(USER, A);
  const aV3 = v3Genesis(USER, A);
  const bV2 = v2Genesis(OTHER_USER, B);
  const goodValues = stepValues(USER, A, aV2);
  const goodText = buildStep(goodValues);
  const good = signStep(A.seed, goodText);
  const tokens = stepTokens(goodValues);
  const namesA = [{ userId: USER, key: A.signPub }];

  /**
   * One row. `verdict` is the device's (§5.7.2) and `server` the server's answer (§5.7.4) or null where the
   * server never sees the row; the builder checks that the oracle returns exactly both, and throws otherwise.
   */
  const add = (name, verdict, server, why, { k = A, genesis = aV2, step, statement, signer, operators = namesA, kept = null }) => {
    if (names.has(name)) throw new Error('identity-step: duplicate name ' + name);
    names.add(name);
    const got = openAccount({
      seed: k.seed, sessionUserId: USER, servedIdentityPub: k.identityPub, genesisFrame: genesis, stepFrame: step,
      operators: pairsIn(operators), keptStepHash: kept, pinnedInstanceId: INSTANCE, servedWrapVaultId: VAULT,
    });
    if (got.verdict !== verdict) throw new Error(`identity-step "${name}": the row says ${verdict}, the oracle says ${got.verdict}`);
    if (verdict === 'ok' && got.shortForm !== k.shortForm) throw new Error(`identity-step "${name}": the account ID is not f3.json's ${k.name}`);
    if (server !== null) {
      const answer = serverTakesStep({ callerUserId: USER, cards: pairsIn(operators), storedGenesisFrame: genesis, storedIdentityPub: k.identityPub, stepStored: false, stepFrame: step });
      if (answer !== server) throw new Error(`identity-step "${name}": the row says the server answers ${server}, the oracle says ${answer}`);
    }
    const row = { name, why, seedRow: k.name, genesisB64: b64u(genesis), stepB64: step === null ? null : b64u(step) };
    if (statement !== undefined) row.stepStatementUtf8 = statement;
    if (signer !== undefined) row.stepSigner = signer;
    row.operators = operators.map((o) => ({ userId: o.userId, operatorSignKeyB64: b64u(o.key) }));
    row.keptStepHash = kept;
    row.expect = { verdict };
    if (verdict === 'ok') Object.assign(row.expect, { shortForm: got.shortForm, stepHash: got.stepHash });
    if (server !== null) row.expect.server = server;
    rows.push(row);
  };
  const signedBy = (k, statement) => ({ step: signStep(k.seed, statement), statement, signer: k.name });

  // ---- 1-2: the honest step opens ----
  add('accepted-a', 'ok', 'stored', 'The operator\'s honest step: the account of seed-0, its version-2 genesis, the step its seed signed over that genesis, and the pinned card naming the account with the seed\'s Ed25519 key. It opens; the account ID is the short form of the F3 the step names (f3.json\'s seed-0), and the device keeps stepHash.',
    { ...signedBy(A, goodText) });
  const bV2user = v2Genesis(USER, B);
  const bText = buildStep(stepValues(USER, B, bV2user));
  add('accepted-b', 'ok', 'stored', 'The same with the seed of f3.json\'s seed-1: its own version-2 genesis, its own step, a card naming the account with its key.',
    { k: B, genesis: bV2user, ...signedBy(B, bText), operators: [{ userId: USER, key: B.signPub }] });

  // ---- 3-6: which account may open a version-2 genesis, and the version-3 genesis ----
  add('not-named-with-step', 'bad_statement', 'not_operator', 'An honest version-2 genesis and step, but no pair the device holds names the account as operator: the identity fault, before the step is read. The server refuses the step of an account no card names.',
    { ...signedBy(A, goodText), operators: [] });
  add('not-named-no-step', 'bad_statement', null, 'An honest version-2 genesis, no step, and no pair naming the account: the identity fault, as for every version-2 genesis of an account that is not the operator.',
    { step: null, operators: [] });
  add('named-no-step', 'no_identity_step', null, 'The operator\'s honest version-2 genesis with no step served: the identity fault no_identity_step (the step has not been taken yet).',
    { step: null });
  const v3Text = buildStep(stepValues(USER, A, aV3));
  add('v3-genesis-with-step', 'bad_statement', 'step_taken', 'An honest version-3 genesis with a step served beside it, which an honest server never does: the identity fault, before the step is read. The server takes no step for an account whose stored genesis is version 3.',
    { genesis: aV3, ...signedBy(A, v3Text) });

  // ---- 7-14: the step's parse ----
  add('step-v2', 'bad_statement', 'bad_step', 'The step\'s fields with "v":2: canonical under the version-3 template, refused at step 6.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'v', '2'))) });
  add('step-pqsig-filled', 'needs_newer_andvari', 'bad_step', 'A filled post-quantum place, pqSig "ed25519": a later version\'s step, never read as the empty place.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'pqSig', q('ed25519')))) });
  add('step-key-order', 'non_canonical', 'bad_step', 'kemKey moved after pqSig.',
    { ...signedBy(A, rawStatement(moved(tokens, 'kemKey', 'pqSig'))) });
  add('step-kemkey-upper', 'non_canonical', 'bad_step', 'kemKey in upper-case hex.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'kemKey', q(A.kemKey.toUpperCase())))) });
  add('step-no-genesishash', 'non_canonical', 'bad_step', 'The step without its genesisHash.',
    { ...signedBy(A, rawStatement(withoutKey(tokens, 'genesisHash'))) });
  add('step-genesis-purpose', 'bad_frame', 'bad_step', 'The honest step\'s statement signed and framed under purpose 0x05 (byte 4) instead of 0x0B.',
    { step: signFrame(GENESIS_CODE, A.seed, goodText).frame, statement: goodText, signer: A.name });
  add('step-not-a-frame', 'bad_frame', 'bad_step', 'Sixteen bytes: the honest step cut after its sixteenth byte. The magic is right and the length is not.',
    { step: good.slice(0, 16), signer: A.name + ', then cut to 16 bytes' });
  const magic3 = good.slice();
  magic3[3] = 0x03;
  add('step-magic-v3', 'unknown_format', 'bad_step', 'The honest step with format byte 0x03 in the magic.',
    { step: magic3, statement: goodText, signer: A.name + ', then byte 3 set to 0x03' });

  // ---- 15-19: the signer and the signature ----
  add('signer-other-account', 'signer_not_pinned_key', 'bad_step', 'The honest step\'s statement, word for word, signed by the key of the other seed.',
    { ...signedBy(B, goodText) });
  const negA = edNegate(A.signPub);
  const underNegated = edSignNegated(A.seed, signedMessage(STEP_CODE, negA, utf8(goodText)));
  const negatedStep = assembleFrame(STEP_CODE, underNegated.signerPub, underNegated.signature, utf8(goodText));
  const negatedParts = parseStepFrame(negatedStep);
  if (negatedParts.verdict !== 'ok' || !signatureValid(negatedParts) || !signerMapsTo(negatedParts.signerPub, A.identityPub) || signerEquals(negatedParts.signerPub, A.signPub)) {
    throw new Error('identity-step: the step under -A must verify, map to the account\'s identity key through the X25519 image, and not be its Ed25519 key');
  }
  add('signer-negated-key', 'signer_not_pinned_key', 'bad_step', 'The honest step\'s statement VALIDLY signed under -A, the negation of the account\'s Ed25519 key A: signed with the negated secret scalar, so the signature verifies under signerPub = -A, which has the X25519 image of A. A device compares the signer with the seed\'s Ed25519 key byte for byte, and the server with the card\'s operatorSignKey byte for byte: both refuse it.',
    { step: negatedStep, statement: goodText, signer: A.name + ', under the negated key -A' });
  add('card-key-other', 'signer_not_pinned_key', 'bad_step', 'The honest step, but the pair naming the account carries the other seed\'s Ed25519 key as operatorSignKey: the step is signed by the seed\'s key, not by the card\'s.',
    { ...signedBy(A, goodText), operators: [{ userId: USER, key: B.signPub }] });
  const flipped = good.slice();
  flipped[37] ^= 0x01;
  add('bad-signature', 'bad_signature', 'bad_step', 'The honest step with one bit of its signature flipped (byte 37).',
    { step: flipped, statement: goodText, signer: A.name + ', then one signature bit flipped' });
  add('signer-and-hash-wrong', 'signer_not_pinned_key', 'bad_step', 'Signed by the other seed\'s key AND a genesisHash of zeros: the signer is checked first.',
    { ...signedBy(B, rawStatement(withToken(tokens, 'genesisHash', q(ZEROS)))) });

  // ---- 20-25: the step names this genesis and this account's keys ----
  add('genesishash-zeros', 'identity_mismatch', 'bad_step', 'A genesisHash of zeros.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'genesisHash', q(ZEROS)))) });
  add('genesishash-other-genesis', 'identity_mismatch', 'bad_step', 'The genesisHash of another account\'s honest version-2 genesis (the other seed\'s, under the other userId).',
    { ...signedBy(A, rawStatement(withToken(tokens, 'genesisHash', q(frameHash(bV2))))) });
  add('genesishash-v3-twin', 'identity_mismatch', 'bad_step', 'The genesisHash of the account\'s own version-3 genesis, which is not the genesis served.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'genesisHash', q(frameHash(aV3))))) });
  add('userid-other', 'identity_mismatch', 'bad_step', 'Another account\'s userId.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'userId', q(OTHER_USER)))) });
  add('identitykey-other', 'identity_mismatch', 'bad_step', 'The other seed\'s identityKey.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'identityKey', q(B.key)))) });
  add('kemkey-other', 'identity_mismatch', 'stored', 'The other seed\'s kemKey, signed by the account\'s own key. The server holds no seed and cannot check kemKey, so it stores this step; only the account\'s own seed can sign it, and every device of the account refuses it.',
    { ...signedBy(A, rawStatement(withToken(tokens, 'kemKey', q(B.kemKey)))) });

  // ---- 26-27: the step hash the device keeps ----
  const keptHash = frameHash(good);
  add('kept-other-step', 'identity_mismatch', null, 'The device kept the hash of the step of accepted-a; the server serves another honest step of the account (issuedAt one more). The kept hash lives on the device; the server never sees it.',
    { ...signedBy(A, buildStep(stepValues(USER, A, aV2, ISSUED + 1))), kept: keptHash });
  add('kept-same-step', 'ok', null, 'The device kept the hash of the step of accepted-a, and the same step is served: it opens.',
    { ...signedBy(A, goodText), kept: keptHash });

  // ---- 28: a broken genesis is refused before the step ----
  const aV2byB = v2Genesis(USER, A, B);
  add('genesis-signed-by-other', 'signer_not_pinned_key', null, 'The account\'s version-2 genesis, word for word, signed by the other seed\'s key, with the account\'s own step over it: refused by the genesis check, before the step is read. The server never holds such a genesis: registration refuses a genesis whose signer does not map to identityPub (server/src/main/kotlin/io/silencelen/andvari/server/Register.kt:270, through CoreTrust.kt:43, AccountGenesis.verifyAtRegistration).',
    { genesis: aV2byB, ...signedBy(A, buildStep(stepValues(USER, A, aV2byB))) });

  // ---- 29: a statement over 1,024 bytes ----
  const longText = goodText.slice(0, -1) + ' '.repeat(1025 - goodText.length) + '}';
  if (longText.length !== 1025) throw new Error('identity-step: the long statement must be 1,025 bytes');
  add('step-over-1024-bytes', 'bad_frame', 'bad_step', 'The honest statement padded with spaces before its closing brace to 1,025 bytes, signed: a frame of 1,126 bytes, refused by the length check of the frame.',
    { ...signedBy(A, longText) });

  // ---- 30: a version-2 genesis, signed by the account's own key, that names another account ----
  const aV2other = v2Genesis(OTHER_USER, A);
  add('genesis-names-other-user', 'user_mismatch', null, 'A version-2 genesis signed by the account\'s own key that names another account\'s userId, a pair naming that userId (so the genesis is weighed), and the account\'s own step over it: refused by the genesis check (§5.4\'s userId), before the step is read. The server never holds such a genesis: registration refuses a genesis whose userId is not the account\'s (the same check as row genesis-signed-by-other cites).',
    { genesis: aV2other, operators: [{ userId: OTHER_USER, key: A.signPub }], ...signedBy(A, buildStep(stepValues(USER, A, aV2other))) });

  if (rows.length !== ROWS) throw new Error(`identity-step: ${rows.length} rows, not ${ROWS}`);
  return rows;
}

export function build() {
  const [A, B] = seedRows();
  return {
    _about: [
      'The operator account\'s identity step of spec 01 §5.7 (purpose 0x0B, the identity-step version-3 template of §5.1): the open of a version-2 genesis on a device (§5.7.2) and the server\'s checks of a posted step (§5.7.4).',
      'Written by the independent oracle in tools/vector-gen/oracle (src/identitystep.mjs and src/files/identity-step.mjs: Node, @noble, and the pure-Python FIPS 203 of tools/hybrid-vectors/python for the ML-KEM key; no andvari code). Regenerate with `npm run generate` there; `npm run check` fails on any difference and grades every row with the oracle\'s own checks.',
      'The two accounts are f3.json\'s seed rows (`accounts`): for each, the identity seed, its X25519 identity key, its Ed25519 joint key, kemKey = hexLower(SHA-256(ek)) of its ML-KEM-768 key and the short form of its F3, all checked against f3.json. On every row the session\'s userId is `userId` and the served identityPub is the seed\'s.',
      'Each row is one open of the account of `seedRow` with its seed: the served AccountKeys are as an honest registration leaves them (the seed\'s identityPub, a personal wrap for `personalVaultId`), with genesis = `genesisB64` and identityStep = `stepB64`, absent when null. `operators` are the operator pairs the device holds (userId, operatorSignKey), and `keptStepHash` the step hash it keeps for the account, or null. The pinned card\'s instance is `instanceId`.',
      'Version-2 geneses are {"v":2,"purpose":"account-genesis","userId","identityKey","instanceId","personalVaultId","createdAt"} with createdAt = `createdAt`. A step is {"v":3,"purpose":"identity-step","userId","identityKey","kemKey","pqSig","genesisHash","issuedAt"}, genesisHash = H(the genesis frame), issuedAt = `issuedAt` unless the row says otherwise, signed under 0x0B with the seed\'s Ed25519 key. `stepStatementUtf8` is the statement that was signed and `stepSigner` who signed it, where the row has them.',
      'expect.verdict is the first failing check of §5.7.2: the genesis parse; a step beside a version-3 genesis (bad_statement); a version-2 genesis no pair names (bad_statement, the step not read); the version-2 genesis under §5.4 (signer_not_pinned_key, bad_signature, identity_mismatch, user_mismatch, instance_mismatch, personal_vault_mismatch); no step (no_identity_step); the step\'s parse (bad_frame, unknown_format, non_canonical, needs_newer_andvari, bad_statement); the signer is the seed\'s Ed25519 key AND the operatorSignKey of the pair naming the account, byte for byte (signer_not_pinned_key); the signature (bad_signature); genesisHash, userId, identityKey and kemKey (identity_mismatch); a kept step hash that is not H(step) (identity_mismatch). Every failure is the identity security fault. On ok rows, expect.shortForm is the account ID (the short form of F3 over the step\'s identityKey and kemKey with the empty place: f3.json\'s) and expect.stepHash the hash the device keeps, H(step).',
      'expect.server, where present, is the server\'s answer to PUT /api/v1/account/identity-step with body {"step": stepB64} from a session (not a web session) of the account, on a server whose stored genesis is genesisB64, whose stored identityPub is the seed\'s, whose card chain names the accounts of `operators` with those keys, and which holds no step: stored (200 {}), not_operator (403), step_taken (409) or bad_step (400). It is absent where the server never sees the row: no step to post (not-named-no-step, named-no-step), a kept hash, which lives on the device (kept-other-step, kept-same-step), and a genesis the server\'s registration refuses: signed by another key (genesis-signed-by-other), or naming another account (genesis-names-other-user).',
      'Graded by core only (JVM, Android unit tests and iOS, through its common tests); the server runs core\'s checks. The web vault and the extension never open the operator account (spec 01 §5.7.3) and read no row.',
    ],
    userId: USER,
    otherUserId: OTHER_USER,
    instanceId: INSTANCE,
    personalVaultId: VAULT,
    createdAt: CREATED,
    issuedAt: ISSUED,
    accounts: [A, B].map((k) => ({
      seedRow: k.name, identitySeedHex: hex(k.seed), identityPubB64: k.key, signPubB64: b64u(k.signPub), kemKey: k.kemKey, shortForm: k.shortForm,
    })),
    rows: buildRows(A, B),
  };
}

export function grade(doc) {
  const failures = [];
  let rows = 0;
  const expect = (cond, what) => {
    rows++;
    if (!cond) failures.push(what);
  };
  const seeds = seedRows();
  const bySeed = Object.fromEntries(seeds.map((k) => [k.name, k]));
  expect(Array.isArray(doc.accounts) && doc.accounts.length === 2, 'two accounts');
  for (const a of doc.accounts ?? []) {
    const k = bySeed[a.seedRow];
    expect(k && a.identitySeedHex === hex(k.seed) && a.identityPubB64 === k.key && a.signPubB64 === b64u(k.signPub) && a.kemKey === k.kemKey && a.shortForm === k.shortForm,
      `account ${a.seedRow}: not f3.json's`);
  }
  expect(Array.isArray(doc.rows) && doc.rows.length === ROWS, `${ROWS} rows`);
  const names = new Set();
  for (const row of doc.rows ?? []) {
    expect(!names.has(row.name), `row ${row.name}: duplicate name`);
    names.add(row.name);
    const k = bySeed[row.seedRow];
    if (!k) {
      expect(false, `row ${row.name}: unknown seedRow`);
      continue;
    }
    const operators = row.operators.map((o) => ({ userId: o.userId, operatorSignKey: mustUnb64u(o.operatorSignKeyB64) }));
    const genesis = mustUnb64u(row.genesisB64);
    const step = row.stepB64 === null ? null : mustUnb64u(row.stepB64);
    const got = openAccount({
      seed: k.seed, sessionUserId: doc.userId, servedIdentityPub: k.identityPub, genesisFrame: genesis, stepFrame: step,
      operators, keptStepHash: row.keptStepHash, pinnedInstanceId: doc.instanceId, servedWrapVaultId: doc.personalVaultId,
    });
    expect(got.verdict === row.expect.verdict, `row ${row.name}: oracle says ${got.verdict}`);
    if (row.expect.verdict === 'ok') {
      expect(got.shortForm === row.expect.shortForm && got.shortForm === k.shortForm, `row ${row.name}: shortForm`);
      expect(got.stepHash === row.expect.stepHash, `row ${row.name}: stepHash`);
    }
    if (row.expect.server !== undefined) {
      const answer = serverTakesStep({ callerUserId: doc.userId, cards: operators, storedGenesisFrame: genesis, storedIdentityPub: k.identityPub, stepStored: false, stepFrame: step });
      expect(answer === row.expect.server, `row ${row.name}: the server answers ${answer}`);
    }
  }
  // The step under -A verifies and binds through the X25519 image: only a byte comparison refuses it.
  const negated = (doc.rows ?? []).find((row) => row.name === 'signer-negated-key');
  const parts = negated && parseStepFrame(mustUnb64u(negated.stepB64));
  const a = bySeed['seed-0'];
  expect(parts && parts.verdict === 'ok' && signatureValid(parts) && signerMapsTo(parts.signerPub, a.identityPub) && !signerEquals(parts.signerPub, a.signPub),
    'signer-negated-key: a valid signature under -A');
  return { rows, failures };
}
