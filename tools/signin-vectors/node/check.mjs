// Independent check of spec/test-vectors/auth-proof.json with libsodium.js, outside every product
// build. The engine is not a dependency of this folder: it is named by the folder it is installed
// in, so nothing is fetched and no lock file changes.
//
//   SIV_LIBSODIUM          libsodium-wrappers-sumo 0.8.x
//   SIV_LIBSODIUM_SHIPPED  libsodium-wrappers-sumo 0.7.x as the web app ships it (optional)
//
// Run: node tools/signin-vectors/node/check.mjs [vector file]
// Each engine prints one line, "engine version: N/N identical", then the rows it missed; the
// exit code is non-zero on any difference. Every key and signature is recomputed here from the
// file's inputs; the refuse rows are verified with crypto_sign_verify_detached (strict), the
// verify the server runs.

import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const file = process.argv[2] ?? resolve(here, '../../../spec/test-vectors/auth-proof.json');
const kdfFile = join(dirname(file), 'kdf.json');

const enc = new TextEncoder();
const b64 = (u) => Buffer.from(u).toString('base64url');
const unb64 = (s) => new Uint8Array(Buffer.from(s, 'base64url'));
const unhex = (s) => new Uint8Array(Buffer.from(s, 'hex'));
const same = (a, b) => Buffer.from(a).equals(Buffer.from(b));
const cat = (...parts) => new Uint8Array(Buffer.concat(parts.map((p) => Buffer.from(p))));

class Tally {
  ok = 0;
  total = 0;
  misses = [];
  check(what, pass) {
    this.total++;
    if (pass) this.ok++;
    else this.misses.push(what);
  }
  eq(what, got, want) {
    this.check(what, typeof want === 'string' ? got === want : same(got, want));
  }
}

async function load(dir) {
  const sodium = createRequire(import.meta.url)(resolve(dir));
  await sodium.ready;
  const version = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).version;
  return { sodium, name: `libsodium.js ${version} (libsodium ${sodium.sodium_version_string()})` };
}

function hkdfOf(s) {
  if (typeof s.crypto_kdf_hkdf_sha256_extract === 'function') {
    return (ikm, info, len) => {
      const prk = s.crypto_kdf_hkdf_sha256_extract(new Uint8Array(0), ikm);
      return s.crypto_kdf_hkdf_sha256_expand(len, enc.encode(info), prk);
    };
  }
  // RFC 5869 over libsodium's HMAC-SHA-256 (32-byte keys: the empty salt's 32 zeros, then the PRK).
  return (ikm, info, len) => {
    const prk = s.crypto_auth_hmacsha256(ikm, new Uint8Array(32));
    let t = new Uint8Array(0);
    let out = new Uint8Array(0);
    for (let i = 1; out.length < len; i++) {
      t = s.crypto_auth_hmacsha256(cat(t, enc.encode(info), [i]), prk);
      out = cat(out, t);
    }
    return out.subarray(0, len);
  };
}

function proofMessage(purpose, origin, subject, nonce, bodyHash) {
  return cat(enc.encode('andvari/v2|auth-proof'), [0], enc.encode(purpose), [0], enc.encode(origin), [0], enc.encode(subject), [0], nonce, bodyHash);
}

/** M parses one way only: three 0x00-ended fields after the label, then 64 bytes. */
function parseMessage(m) {
  const label = enc.encode('andvari/v2|auth-proof\0');
  if (!same(m.subarray(0, label.length), label)) return null;
  const fields = [];
  let at = label.length;
  for (let i = 0; i < 3; i++) {
    const end = m.indexOf(0, at);
    if (end < 0) return null;
    fields.push(Buffer.from(m.subarray(at, end)).toString('ascii'));
    at = end + 1;
  }
  if (m.length - at !== 64) return null;
  return { purpose: fields[0], origin: fields[1], subject: fields[2], nonce: m.subarray(at, at + 32), bodyHash: m.subarray(at + 32) };
}

const LABEL = '[0-9a-z]([a-z0-9-]*[0-9a-z])?';
const ORIGIN_RE = new RegExp(`^https://(${LABEL}\\.)+${LABEL}(:([1-9][0-9]{0,4}))?$`);
function originOk(o) {
  const m = ORIGIN_RE.exec(o);
  if (!m) return false;
  if (m[5] !== undefined && (Number(m[5]) > 65535 || m[5] === '443')) return false;
  return !/\.[0-9]+(:|$)/.test(o);
}

const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}';
const PARAM = { deviceId: UUID, userId: UUID, linkId: '[A-Za-z0-9_-]{22}' };
function templateRe(t) {
  return new RegExp('^' + t.replace(/\{(\w+)\}/g, (_, n) => `(${PARAM[n]})`) + '$');
}

function verifierForm(s, v) {
  if (v.startsWith('ed25519:v1:')) {
    const k = v.slice(11);
    if (k.length !== 43 || !/^[A-Za-z0-9_-]+$/.test(k)) return 'never';
    const raw = unb64(k);
    if (raw.length !== 32 || b64(raw) !== k) return 'never';
    return s.crypto_core_ed25519_is_valid_point(raw) ? 'signing' : 'never';
  }
  if (v.toUpperCase().startsWith('246172676F6E32696424')) return 'legacy';
  return 'never';
}

function grade(sodium, v) {
  const s = sodium;
  const t = new Tally();
  const hkdf = hkdfOf(s);
  const seedKeys = (seed) => s.crypto_sign_seed_keypair(seed);

  // anchor: RFC 8032 TEST 1
  const a = v.anchor;
  const ak = seedKeys(unhex(a.seedHex));
  t.eq('anchor public key', ak.publicKey, unhex(a.publicKeyHex));
  t.eq('anchor signature', s.crypto_sign_detached(unhex(a.messageHex), ak.privateKey), unhex(a.signatureHex));
  t.check('anchor verifies', s.crypto_sign_verify_detached(unhex(a.signatureHex), unhex(a.messageHex), ak.publicKey));

  // keys
  const seeds = {};
  const c = v.keys.chain;
  const mk = s.crypto_pwhash(32, enc.encode(c.passwordUtf8), unb64(c.saltB64), c.kdfParams.ops, c.kdfParams.memBytes, s.crypto_pwhash_ALG_ARGON2ID13);
  t.eq('chain mk', mk, unb64(c.mkB64));
  const kdfRow = JSON.parse(readFileSync(kdfFile, 'utf8')).argon2id.find((r) => r.saltB64 === c.saltB64 && r.passwordUtf8 === c.passwordUtf8);
  t.check('chain mk equals kdf.json', kdfRow !== undefined && kdfRow.outB64 === c.mkB64 && kdfRow.ops === c.kdfParams.ops && kdfRow.memBytes === c.kdfParams.memBytes);
  const signRow = (what, mkBytes, row) => {
    const seed = hkdf(mkBytes, 'andvari/v2|auth-sign', 32);
    t.eq(`${what} authSignSeed`, seed, unb64(row.authSignSeedB64));
    t.eq(`${what} authSignPub`, seedKeys(seed).publicKey, unb64(row.authSignPubB64));
    t.eq(`${what} authKey`, hkdf(mkBytes, 'andvari/v1/auth', 32), unb64(row.authKeyB64));
    return seed;
  };
  seeds.chain = signRow('chain', mk, c);
  for (const r of v.keys.mk) seeds[r.name] = signRow(r.name, unb64(r.mkB64), r);
  const kit = v.keys.kit;
  const kitSecret = unb64(kit.recoverySecretB64);
  seeds.kit = hkdf(kitSecret, 'andvari/v2|recovery-sign', 32);
  t.eq('kit recoverySignSeed', seeds.kit, unb64(kit.recoverySignSeedB64));
  t.eq('kit recoverySignPub', seedKeys(seeds.kit).publicKey, unb64(kit.recoverySignPubB64));
  t.eq('kit recoveryAuthKey', hkdf(kitSecret, 'andvari/v1/recovery-auth', 32), unb64(kit.recoveryAuthKeyB64));
  const id = v.keys.identity;
  seeds.identity = unb64(id.identitySeedB64);
  const idSignPub = seedKeys(seeds.identity).publicKey;
  t.eq('identity signPub', idSignPub, unb64(id.signPubB64));
  t.eq('identity identityPub', s.crypto_box_seed_keypair(seeds.identity).publicKey, unb64(id.identityPubB64));
  t.eq('identity joint key maps to identityPub', s.crypto_sign_ed25519_pk_to_curve25519(idSignPub), unb64(id.identityPubB64));

  // proofs
  const proofs = {};
  for (const p of v.proofs) {
    proofs[p.name] = p;
    const body = unb64(p.bodyB64);
    const h = s.crypto_hash_sha256(body);
    t.eq(`proof ${p.name} body hash`, h, unb64(p.bodySha256B64));
    const m = proofMessage(p.purpose, p.origin, p.subject, unb64(p.nonceB64), h);
    t.eq(`proof ${p.name} message`, m, unb64(p.messageB64));
    const k = seedKeys(seeds[p.key]);
    t.eq(`proof ${p.name} signature`, s.crypto_sign_detached(m, k.privateKey), unb64(p.signatureB64));
    t.check(`proof ${p.name} verifies`, s.crypto_sign_verify_detached(unb64(p.signatureB64), m, k.publicKey));
  }
  t.eq('empty body hash', unb64(proofs['reauth-admin-revoke-empty-body'].bodySha256B64), s.crypto_hash_sha256(new Uint8Array(0)));

  // upgrade
  const up = v.upgrade;
  const upProof = proofs[up.proof];
  const newAuthPub = unb64(v.keys.mk.find((r) => r.name === upProof.key).authSignPubB64);
  const knownSigners = Object.entries(seeds).map(([n, sd]) => [n, sd, seedKeys(sd)]);
  for (const r of up.rows) {
    t.eq(`upgrade ${r.name} authKey`, r.authKeyB64, v.keys.mk.find((x) => x.name === upProof.key).authKeyB64);
    let verdict = 'refused';
    if (r.statementFrameB64 !== undefined) {
      const f = unb64(r.statementFrameB64);
      const head = f.subarray(0, 5);
      const signer = f.subarray(5, 37);
      const sig = f.subarray(37, 101);
      const st = f.subarray(101);
      const m = cat(enc.encode('andvari/v2|signed-statement'), [0], head, signer, st);
      const who = knownSigners.find(([, , k]) => same(k.publicKey, signer));
      t.check(`upgrade ${r.name} signer is a known key`, who !== undefined);
      if (who) t.eq(`upgrade ${r.name} frame signature`, s.crypto_sign_detached(m, who[2].privateKey), sig);
      if (r.name === 'good') {
        t.eq('upgrade good statement', Buffer.from(st).toString('ascii'), up.statementUtf8);
        t.eq('upgrade good signed message', m, unb64(up.signedMessageB64));
      }
      // The server's checks (spec 03 §2.2): header, signer maps to the stored identityPub, signature, fields.
      let ok = same(head, [0x61, 0x76, 0x73, 0x02, 0x0c]);
      let image = null;
      try { image = s.crypto_sign_ed25519_pk_to_curve25519(signer); } catch { ok = false; }
      ok = ok && image !== null && same(image, unb64(id.identityPubB64));
      ok = ok && s.crypto_sign_verify_detached(sig, m, signer);
      const j = JSON.parse(Buffer.from(st).toString('ascii'));
      ok = ok && j.userId === up.userId && j.origin === upProof.origin && j.newAuthPub === b64(newAuthPub) && j.nonce === upProof.nonceB64;
      if (ok) verdict = 'accepted';
    }
    t.eq(`upgrade ${r.name} verdict`, verdict, r.expect);
  }

  // canonical
  for (const o of v.canonical.origins) t.eq(`origin ${o.origin}`, originOk(o.origin) ? 'ok' : 'refused', o.expect);
  const templates = [];
  for (const p of v.canonical.purposes) {
    templates.push([p.method, p.template]);
    const path = p.template.replace(/\{(\w+)\}/g, (_, n) => p.params[n]);
    t.check(`purpose ${p.template} params canonical`, templateRe(p.template).test(path));
    const built = p.template.startsWith('/api/v1/device-links/') ? `device-link-pickup|${p.params.linkId}` : `reauth|${p.method}|${path}`;
    t.eq(`purpose ${p.template}`, built, p.purpose);
  }
  for (const r of v.canonical.rawPaths) {
    const matched = templates.some(([mth, tpl]) => mth === r.method && templateRe(tpl).test(r.path));
    t.eq(`raw path ${r.path}`, matched ? 'ok' : 'refused', r.expect);
  }

  // refuse
  for (const r of v.refuse.rows) {
    const base = proofs[r.base];
    const pub = unb64(r.publicKeyB64);
    const m = unb64(r.messageB64);
    const sig = unb64(r.signatureB64);
    let accepted = false;
    try { accepted = s.crypto_sign_verify_detached(sig, m, pub); } catch { accepted = false; }
    t.eq(`refuse ${r.name} (strict verify)`, accepted ? 'accepted' : 'refused', r.expect);
    if (r.graders === 'all') {
      const pm = parseMessage(m);
      t.check(`refuse ${r.name} message parses and rebuilds`, pm !== null
        && same(proofMessage(pm.purpose, pm.origin, pm.subject, pm.nonce, pm.bodyHash), m));
      t.check(`refuse ${r.name} differs from its base`, !(same(m, unb64(base.messageB64)) && same(sig, unb64(base.signatureB64))
        && same(pub, seedKeys(seeds[base.key]).publicKey)));
      if (r.bodyB64 !== undefined) t.eq(`refuse ${r.name} body hash`, s.crypto_hash_sha256(unb64(r.bodyB64)), pm.bodyHash);
      if (r.signedBy !== undefined) {
        const signed = r.signedMessageB64 !== undefined ? unb64(r.signedMessageB64) : m;
        t.eq(`refuse ${r.name} signature`, s.crypto_sign_detached(signed, seedKeys(seeds[r.signedBy]).privateKey), sig);
      }
    }
  }

  // verifierForm
  for (const r of v.verifierForm.rows) {
    t.eq(`verifier ${r.name}`, verifierForm(s, r.verifier), r.expect);
    if (r.expect === 'legacy') {
      let str = Buffer.from(r.verifier, 'hex').toString('latin1');
      str = str.replace(/\0+$/, '');
      t.check(`verifier ${r.name} crypto_pwhash_str_verify`, s.crypto_pwhash_str_verify(str, unb64(r.authKeyB64)));
    }
  }
  return t;
}

const vectors = JSON.parse(readFileSync(file, 'utf8'));
let failed = false;
for (const key of ['SIV_LIBSODIUM', 'SIV_LIBSODIUM_SHIPPED']) {
  const dir = process.env[key];
  if (!dir) {
    if (key === 'SIV_LIBSODIUM') {
      console.log('SIV_LIBSODIUM is not set: no engine to check');
      failed = true;
    }
    continue;
  }
  const { sodium, name } = await load(dir);
  const t = grade(sodium, vectors);
  console.log(`${name}: ${t.ok}/${t.total} identical`);
  for (const m of t.misses) console.log(`  differs: ${m}`);
  if (t.ok !== t.total) failed = true;
}
process.exit(failed ? 1 : 0);
