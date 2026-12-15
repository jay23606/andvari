import { beforeAll, describe, expect, it } from "vitest";
import { adIdkey } from "../ad";
import { toB64, utf8 } from "../bytes";
import { seal as envelopeSeal } from "../envelope";
import { HybridSeal } from "../hybridseal";
import { boxKeypairFromSeed, type KeyPairBytes, randomBytes, sha256Sync, signKeypairFromSeed } from "../provider";
import { RecoveryKeys, recoveryFingerprint } from "../recoverykeys";
import { initSodium } from "../sodium";
import { purposeOfCode, signFrame } from "./frame";
import { type AssistedRequestV4, type AssistedV4Result, openAssistedRecoveryV4, type ServedIdentity } from "./recovery";

/**
 * The version-4 answer opener on a device that holds no account id (spec 04 section 7 step 4; spec 01 section 5.1
 * "Small cases"): a fresh install skips the userId comparison, and the identity seed's AD still binds the account, so an
 * answer naming another account id with this account's key is `identity_mismatch` there and `request_mismatch` on a
 * device that holds the id. A held id that is empty or no uuid is a refusal, never a throw.
 *
 * Twin of the core suite's version-4 answer verdict and totality tests, their cases on the held account id.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const signRaw = (signer: KeyPairBytes, code: number, text: string): Uint8Array => signFrame(signer, purposeOfCode(code)!, utf8(text));
const same = (x: Uint8Array, y: Uint8Array): boolean => x.length === y.length && x.every((v, i) => v === y[i]);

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
  readonly requestId = toB64(randomBytes(16));
  readonly commit = randomBytes(32);
  readonly issuedAt = 1_794_000_000_000;
  readonly ann = newAccount("ann@example.com");
  readonly bob = newAccount("bob@example.com");
  sheet!: Sheet;
  req!: RequestKeys;

  async init(): Promise<this> {
    this.sheet = await newSheet();
    this.req = await newRequestKeys();
    return this;
  }

  /** The version-3 answer statement (spec 04 section 7 step 3 item 4), keys in the template's order. */
  frame(o: { userId?: string } = {}): Uint8Array {
    return signRaw(
      this.sheet.signer, 0x09,
      `{"v":3,"purpose":"assisted-recovery","instanceId":"${this.instanceId}","userId":"${o.userId ?? this.ann.userId}",` +
        `"email":"${toB64(utf8(this.ann.email))}","requestId":"${this.requestId}","requestKey":"${toB64(this.req.rPub)}",` +
        `"commit":"${toB64(this.commit)}","uvk":"${toB64(this.ann.uvk)}","issuedAt":${this.issuedAt}}`,
    );
  }

  /** `frame` sealed as an answer to the request with the product's sealer: the sealed part (without its id byte). */
  async seal(frame: Uint8Array): Promise<Uint8Array> {
    const blob = await HybridSeal.seal("recovery-answer", this.req.rPub, this.req.rKem, sha256Sync(this.req.rKem), frame);
    return blob.slice(1);
  }

  /** The device's open; `userId` is the account id it holds (null: a fresh install). */
  open(part: Uint8Array, userId: string | null, identity: ServedIdentity = this.ann.identity): Promise<AssistedV4Result> {
    const r = this.req;
    const request: AssistedRequestV4 = { instanceId: this.instanceId, userId, requestId: this.requestId, rPub: r.rPub, rSec: r.rSec, rKem: r.rKem, rKemSecret: r.rKemSecret };
    return openAssistedRecoveryV4(request, "4", this.ann.email, part, this.sheet.fp, this.sheet.ekSha256.slice(), identity);
  }
}

describe("the version-4 answer opener and the held account id", () => {
  let b: AnswerBench;
  let part: Uint8Array;

  beforeAll(async () => {
    await initSodium();
    b = await new AnswerBench().init();
    part = await b.seal(b.frame());
  });

  const says = (code: string, r: AssistedV4Result, what: string) => {
    expect(r.ok, what).toBe(false);
    if (!r.ok) expect(r.verdict, what).toBe(code);
  };

  const opens = (r: AssistedV4Result, what: string) => {
    expect(r.ok, what).toBe(true);
    if (!r.ok) return;
    expect(same(r.value.uvk, b.ann.uvk), `${what}: the account's vault key`).toBe(true);
    expect(r.value.userId, `${what}: the account the answer names`).toBe(b.ann.userId);
    expect(r.value.email, `${what}: the address the answer names`).toBe(b.ann.email);
    expect(toB64(r.value.commit), `${what}: the commit value`).toBe(toB64(b.commit));
    r.value.uvk.fill(0);
    r.value.commit.fill(0);
  };

  it("an honest answer opens with and without a held account id (control)", async () => {
    opens(await b.open(part, null), "a fresh install (no account id)");
    opens(await b.open(part, b.ann.userId), "a device that holds the account id");
  });

  it("a fresh install skips the userId comparison, and the seed's AD still binds the account", async () => {
    const p = await b.seal(b.frame({ userId: b.bob.userId }));
    opens(await b.open(part, null), "control: the honest answer on a fresh install");
    const o = await b.open(part, null);
    expect(o.ok && o.value.userId, "the account id comes from the answer the recovery key signed").toBe(b.ann.userId);
    if (o.ok) o.value.uvk.fill(0);
    says("identity_mismatch", await b.open(p, null), "another account id, fresh install: the seed does not open under its AD");
    says("request_mismatch", await b.open(p, b.ann.userId), "the same answer on a device that holds the id");
  });

  it("two faults at once: the held id decides before the identity file", async () => {
    const p = await b.seal(b.frame({ userId: b.bob.userId }));
    says("request_mismatch", await b.open(p, b.ann.userId, b.bob.identity), "another account id and another identity file");
  });

  it("a held account id that is empty or no uuid is a refusal, never a throw", async () => {
    for (const [what, held] of [["an empty held account id", ""], ["a held account id that is no uuid", "not-a-uuid"]] as const) {
      const r = await b.open(part, held);
      expect(r.ok, what).toBe(false);
    }
  });
});
