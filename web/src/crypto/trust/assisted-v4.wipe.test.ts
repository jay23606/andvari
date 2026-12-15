import { beforeAll, describe, expect, it, vi } from "vitest";
import { adIdkey } from "../ad";
import { fromUtf8, toB64, utf8 } from "../bytes";
import { seal as envelopeSeal } from "../envelope";
import { HybridSeal } from "../hybridseal";
import { boxKeypairFromSeed, type KeyPairBytes, randomBytes, sha256Sync, signKeypairFromSeed } from "../provider";
import { withSpy } from "../pqspy.testkit";
import { RecoveryKeys, recoveryFingerprint } from "../recoverykeys";
import { initSodium } from "../sodium";
import { purposeOfCode, signFrame } from "./frame";
import { type AssistedRequestV4, type AssistedV4Result, openAssistedRecoveryV4, type ServedIdentity } from "./recovery";

/**
 * The opened answer is zeroed (spec 04 section 7 step 4; spec 01 section 6.8): the frame the hybrid open gave back holds
 * the account's vault key in the clear, so the device's opener zeroes it before it returns, on success and on every
 * refusal after the seal opened, and leaves no secret of the open behind.
 *
 * The AEAD's open is wrapped so that the test holds the very arrays the code under test was handed: every plaintext the
 * AEAD gave back (the opened frame, then the identity seed). The platform spy holds every key and shared secret of the
 * open. The hybrid open returns the AEAD's own array, so the first opened plaintext is the frame the opener parsed.
 *
 * Twin of the core suite's version-4 answer wipe test: same cases, same verdicts.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const seen = vi.hoisted(() => ({ opened: [] as { array: Uint8Array; atCall: Uint8Array }[] }));
vi.mock("../provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("../provider")>();
  return {
    ...real,
    aeadDecrypt: (key: Uint8Array, nonce: Uint8Array, ciphertext: Uint8Array, ad: Uint8Array): Uint8Array => {
      const out = real.aeadDecrypt(key, nonce, ciphertext, ad);
      seen.opened.push({ array: out, atCall: out.slice() });
      return out;
    },
  };
});

const SIGNATURE_AT = 37;
const STATEMENT_AT = 101;
const isZero = (a: Uint8Array): boolean => a.every((x) => x === 0);
const same = (x: Uint8Array, y: Uint8Array): boolean => x.length === y.length && x.every((v, i) => v === y[i]);
const flip = (frame: Uint8Array, at: number): Uint8Array => {
  const out = frame.slice();
  out[at] = out[at]! ^ 0x01;
  return out;
};
const signRaw = (signer: KeyPairBytes, code: number, text: string): Uint8Array => signFrame(signer, purposeOfCode(code)!, utf8(text));
const resigned = (signer: KeyPairBytes, frame: Uint8Array, edit: (s: string) => string = (s) => s, code: number = frame[4]!): Uint8Array =>
  signRaw(signer, code, edit(fromUtf8(frame.subarray(STATEMENT_AT))));
const withMagic = (frame: Uint8Array, magic: Uint8Array): Uint8Array => {
  const out = frame.slice();
  out.set(magic, 0);
  return out;
};

interface Sheet { readonly signer: KeyPairBytes; readonly ekSha256: Uint8Array; readonly fp: string }
interface Account { readonly userId: string; readonly email: string; readonly uvk: Uint8Array; readonly identity: ServedIdentity }
interface RequestKeys { readonly rPub: Uint8Array; readonly rSec: Uint8Array; readonly rKem: Uint8Array; readonly rKemSecret: Uint8Array }

async function newSheet(): Promise<Sheet> {
  const seed = randomBytes(32);
  const box = boxKeypairFromSeed(seed);
  const kem = await RecoveryKeys.kemFromSeed(seed);
  return { signer: signKeypairFromSeed(seed), ekSha256: sha256Sync(kem.publicKey), fp: recoveryFingerprint(box.publicKey, kem.publicKey) };
}
function newAccount(email: string): Account {
  const userId = globalThis.crypto.randomUUID();
  const uvk = randomBytes(32);
  const seed = randomBytes(32);
  return { userId, email, uvk, identity: { encryptedIdentitySeed: envelopeSeal(uvk, seed, adIdkey(userId)), identityPub: boxKeypairFromSeed(seed).publicKey } };
}
async function newRequestKeys(): Promise<RequestKeys> {
  const box = boxKeypairFromSeed(randomBytes(32));
  const kem = await RecoveryKeys.kemFromSeed(randomBytes(32));
  return { rPub: box.publicKey, rSec: box.privateKey, rKem: kem.publicKey, rKemSecret: kem.privateKey };
}

/** One request with everything around it; the honest answer is `frame()` sealed by `seal`; every test changes one thing. */
class AnswerBench {
  readonly instanceId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
  readonly otherInstanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
  readonly requestId = toB64(randomBytes(16));
  readonly commit = randomBytes(32);
  readonly issuedAt = 1_794_000_000_000;
  readonly ann = newAccount("ann@example.com");
  readonly bob = newAccount("bob@example.com");
  sheet!: Sheet;
  otherSheet!: Sheet;
  req!: RequestKeys;
  otherReq!: RequestKeys;

  async init(): Promise<this> {
    this.sheet = await newSheet();
    this.otherSheet = await newSheet();
    this.req = await newRequestKeys();
    this.otherReq = await newRequestKeys();
    return this;
  }

  /** The version-3 answer statement (spec 04 section 7 step 3 item 4), keys in the template's order. */
  frame(o: { signer?: KeyPairBytes; instance?: string; userId?: string; requestKey?: Uint8Array; uvk?: Uint8Array } = {}): Uint8Array {
    return signRaw(
      o.signer ?? this.sheet.signer, 0x09,
      `{"v":3,"purpose":"assisted-recovery","instanceId":"${o.instance ?? this.instanceId}","userId":"${o.userId ?? this.ann.userId}",` +
        `"email":"${toB64(utf8(this.ann.email))}","requestId":"${this.requestId}","requestKey":"${toB64(o.requestKey ?? this.req.rPub)}",` +
        `"commit":"${toB64(this.commit)}","uvk":"${toB64(o.uvk ?? this.ann.uvk)}","issuedAt":${this.issuedAt}}`,
    );
  }

  /** The same answer in the version-2 statement (no address, no commit value). */
  v2Frame(): Uint8Array {
    return signRaw(
      this.sheet.signer, 0x09,
      `{"v":2,"purpose":"assisted-recovery","instanceId":"${this.instanceId}","userId":"${this.ann.userId}","requestId":"${this.requestId}",` +
        `"requestKey":"${toB64(this.req.rPub)}","uvk":"${toB64(this.ann.uvk)}","issuedAt":${this.issuedAt}}`,
    );
  }

  /** `frame` sealed as an answer to the request with the product's sealer: the sealed part (without its id byte). */
  async seal(frame: Uint8Array, to: RequestKeys = this.req): Promise<Uint8Array> {
    const blob = await HybridSeal.seal("recovery-answer", to.rPub, to.rKem, sha256Sync(to.rKem), frame);
    return blob.slice(1);
  }

  keys(o: Partial<RequestKeys> = {}): RequestKeys {
    return { ...this.req, ...o };
  }

  open(part: Uint8Array, o: { version?: string; r?: RequestKeys; servedEkSha256?: Uint8Array; typed?: string; identity?: ServedIdentity; userId?: string | null } = {}): Promise<AssistedV4Result> {
    const r = o.r ?? this.req;
    const request: AssistedRequestV4 = { instanceId: this.instanceId, userId: o.userId ?? null, requestId: this.requestId, rPub: r.rPub, rSec: r.rSec, rKem: r.rKem, rKemSecret: r.rKemSecret };
    return openAssistedRecoveryV4(request, o.version ?? "4", o.typed ?? this.ann.email, part, this.sheet.fp, o.servedEkSha256 ?? this.sheet.ekSha256.slice(), o.identity ?? this.ann.identity);
  }
}

type Open = (part: Uint8Array) => Promise<AssistedV4Result>;

describe("the version-4 answer opener zeroes the opened frame and every secret of the open", () => {
  let b: AnswerBench;
  let honest: Uint8Array;

  beforeAll(async () => {
    await initSodium();
    b = await new AnswerBench().init();
    honest = b.frame();
  });

  /** Opens `part` under a fresh platform spy; checks every opened plaintext and every secret of the open is zero now. */
  async function watched(what: string, part: Uint8Array, opensTheSeal: boolean, open: Open = (p) => b.open(p)) {
    seen.opened.length = 0;
    return withSpy("real", async (spy) => {
      const r = await open(part);
      const opened = [...seen.opened];
      if (opensTheSeal) {
        expect(opened.length, `${what}: the seal did open (else the wipe proves nothing)`).toBeGreaterThan(0);
        expect(spy.allSecrets().length, `${what}: the spy saw the open's secrets (else the secret check proves nothing)`).toBeGreaterThan(0);
      }
      else expect(opened.length, `${what}: nothing was opened`).toBe(0);
      expect(opened.every((o) => isZero(o.array)), `${what}: every plaintext the open decrypted is zero now`).toBe(true);
      expect(spy.sealOpens, `${what}: no crypto_box_seal_open`).toBe(0);
      return { r, opened, spy };
    });
  }

  async function refusedWiped(code: string, what: string, part: Uint8Array, frame: Uint8Array | null, open?: Open) {
    const { r, opened, spy } = await watched(what, part, frame !== null, open);
    expect(r.ok, what).toBe(false);
    if (!r.ok) expect(r.verdict, what).toBe(code);
    expect(spy.unwiped(), `${what}: no key or shared secret of the open is left unwiped`).toEqual([]);
    if (frame !== null) expect(same(opened[0]!.atCall, frame), `${what}: the array zeroed is the frame the seal held`).toBe(true);
  }

  it("the opened frame is zeroed on success (control)", async () => {
    const part = await b.seal(honest);
    const { r, opened, spy } = await watched("success", part, true);
    expect(r.ok).toBe(true);
    if (!r.ok) return;
    expect(same(r.value.uvk, b.ann.uvk), "the account's vault key").toBe(true);
    expect(same(opened[0]!.atCall, honest), "the array zeroed is the frame the seal held").toBe(true);
    // Before the caller's wipe the only live secret may be the delivered key itself (the identity check opened under it).
    for (const [name, secret] of spy.allSecrets().filter(([, s]) => !isZero(s))) {
      expect(same(secret, b.ann.uvk), `success: ${name} is left unwiped and is not the delivered key`).toBe(true);
    }
    r.value.uvk.fill(0);
    r.value.commit.fill(0);
    expect(spy.unwiped(), "after the caller's wipe nothing of the open is left").toEqual([]);
  });

  it("the opened frame is zeroed on every refusal after the seal opened", async () => {
    const signer = b.sheet.signer;
    const cases: [string, string, Uint8Array][] = [
      ["bad_frame", "the rotation's code", resigned(signer, honest, undefined, 0x08)],
      ["bad_frame", "a statement of one byte", honest.slice(0, STATEMENT_AT + 1)],
      ["unknown_format", "another magic", withMagic(honest, Uint8Array.of(0x61, 0x76, 0x73, 0x01))],
      ["non_canonical", "a space after a colon", resigned(signer, honest, (s) => s.replace('{"v":3,', '{"v": 3,'))],
      ["non_canonical", "500 nested arrays", signRaw(signer, 0x09, '{"v":' + "[".repeat(500) + "]".repeat(500) + "}")],
      ["bad_statement", "a version-2 answer", b.v2Frame()],
      ["bad_signature", "a changed signature", flip(honest, SIGNATURE_AT)],
      ["signer_not_pinned_key", "another signer", b.frame({ signer: b.otherSheet.signer })],
      ["request_mismatch", "another instance", b.frame({ instance: b.otherInstanceId })],
      ["request_mismatch", "another request key", b.frame({ requestKey: b.otherReq.rPub })],
      ["identity_mismatch", "another key delivered", b.frame({ uvk: b.bob.uvk })],
    ];
    for (const [code, what, frame] of cases) await refusedWiped(code, what, await b.seal(frame), frame);
    // Refusals decided by what the device was handed, after the seal opened.
    const part = await b.seal(honest);
    await refusedWiped("signer_not_pinned_key", "no served ML-KEM key", part, honest, (p) => b.open(p, { servedEkSha256: new Uint8Array(0) }));
    await refusedWiped("request_mismatch", "another typed address", part, honest, (p) => b.open(p, { typed: "someone@example.com" }));
    await refusedWiped("request_mismatch", "another held account id", part, honest, (p) => b.open(p, { userId: b.bob.userId }));
    await refusedWiped("identity_mismatch", "another identity file", part, honest, (p) => b.open(p, { identity: b.bob.identity }));
  });

  it("nothing is left behind when the seal does not open, or is never opened", async () => {
    const part = await b.seal(honest);
    await refusedWiped("unopenable", "a changed byte", flip(part, 40), null);
    await refusedWiped("unopenable", "another request's secret", part, null, (p) => b.open(p, { r: b.keys({ rSec: b.otherReq.rSec }) }));
    await refusedWiped("unopenable", "another ML-KEM secret", part, null, (p) => b.open(p, { r: b.keys({ rKemSecret: b.otherReq.rKemSecret }) }));
    const { r, spy } = await watched("a version-3 token", part, false, (p) => b.open(p, { version: "3" }));
    expect(r.ok ? null : r.verdict).toBe("old_seal");
    expect(spy.unwiped(), "a version-3 token: nothing to wipe").toEqual([]);
    expect(spy.engineCalls, "a version-3 token: no ML-KEM call").toBe(0);
    expect(spy.x25519Calls, "a version-3 token: no X25519 call").toBe(0);
  });
});
