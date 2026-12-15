import { beforeAll, describe, expect, it } from "vitest";
import * as Seam from "./accountf3seam.testkit";
import { CREATED_AT, EMAIL, f3Accounts, honestGenesisB64, type RigAccount, USER } from "./accountf3rig.testkit";
import { adIdkey } from "./ad";
import { toB64 } from "./bytes";
import { seal as sealEnvelope } from "./envelope";
import { EscrowOpenError, sealUvkV3 } from "./escrow";
import { lookalikes, ownPropertyLiars, pointsOf, sealedCopy, swap, swappedAt, type Swap, type SwapMode, viewAt } from "./pqhooks.testkit";
import { f3File, hex, toHex } from "./pqrows.testkit";
import { boxKeypairFromSeed, type KeyPairBytes, randomBytes, signKeypairFromSeed } from "./provider";
import { RecoveryKeys, recoveryFingerprint } from "./recoverykeys";
import { initSodium } from "./sodium";

/**
 * Inputs as they were at ENTRY (the web's rule for every function that checks, hashes or hands on a byte input: one
 * copy through `copyOfBytes`, only the copy read from then on). The anchor adds awaits before the seal is opened, so the
 * window in which a caller's array can change grows; these tests rewrite the caller's arrays at every point of the call
 * (its first await, and before and after every call into libsodium and WebCrypto) and require the result of the values
 * as they were at entry.
 *
 * 1. F3 from an identity key and the SHA-256 of an ML-KEM key ([Seam.f3FromEkHash], what the anchor's F3 is made with):
 *    f3.json's values; the identity key, the hash and the place rewritten at every point give the entry values' F3;
 *    anything that is not a real Uint8Array is `malformed`; real arrays whose own properties lie give their own bytes'
 *    F3 or `malformed`; views at an offset and sealed arrays give the vector's F3.
 * 2. The opener: the copy, the recovery key pair and all of them rewritten at every point give the entry values'
 *    result: the copy that was handed in, opened with the key that was handed in.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

const MODES: SwapMode[] = ["from", "only"];
const EMPTY_PLACE = new Uint8Array([0, 0, 0]);

let alice: RigAccount;
let bob: RigAccount;
let org: KeyPairBytes;
let otherOrg: KeyPairBytes;
/** The ML-KEM-768 halves of the two recovery keys, each from its key's own seed (spec 04 section 1). */
let orgKem: KeyPairBytes;
let otherOrgKem: KeyPairBytes;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  const orgSeed = randomBytes(32);
  const otherOrgSeed = randomBytes(32);
  org = boxKeypairFromSeed(orgSeed.slice());
  otherOrg = boxKeypairFromSeed(otherOrgSeed.slice());
  orgKem = await RecoveryKeys.kemFromSeed(orgSeed);
  otherOrgKem = await RecoveryKeys.kemFromSeed(otherOrgSeed);
});

function describeF3(o: Seam.F3Outcome): string {
  return o.kind === "value" ? `value ${toHex(o.f3)}` : o.kind;
}

/** What F1 gives for inputs handed in as they are, with any throw named (a throw is never a verdict). */
async function f3Of(pub: Uint8Array, ekSha256: Uint8Array, place: Uint8Array): Promise<string> {
  try {
    return describeF3(await Seam.f3FromEkHash(pub, ekSha256, place));
  } catch (e) {
    return `threw ${(e as Error)?.name}: ${(e as Error)?.message}`;
  }
}

describe("F3 from the ek's hash, inputs as at entry", () => {
  it("f3json: every seed row and every place row", async () => {
    const file = f3File();
    for (const a of [alice, bob]) {
      expect(await f3Of(a.identityPub, a.ekSha256, EMPTY_PLACE), a.name).toBe(`value ${a.f3}`);
    }
    for (const p of file.places) {
      const got = await Seam.f3FromEkHash(alice.identityPub, alice.ekSha256, hex(p.place));
      expect(p.expect === "empty" ? got.kind === "value" && toHex(got.f3) === alice.f3 : got.kind === p.expect, `place ${p.name}: ${describeF3(got)}`).toBe(true);
    }
    for (const [what, pub, h] of [
      ["an identity key of 31 bytes", alice.identityPub.slice(0, 31), alice.ekSha256],
      ["an identity key of 33 bytes", new Uint8Array([...alice.identityPub, 0]), alice.ekSha256],
      ["an empty identity key", new Uint8Array(0), alice.ekSha256],
      ["a hash of 31 bytes", alice.identityPub, alice.ekSha256.slice(0, 31)],
      ["a hash of 33 bytes", alice.identityPub, new Uint8Array([...alice.ekSha256, 0])],
      ["an empty hash", alice.identityPub, new Uint8Array(0)],
      ["the whole ek where its hash belongs", alice.identityPub, hex(f3File().cases[0]!.ek)],
    ] as const) {
      expect(await f3Of(pub, h, EMPTY_PLACE), what).toBe("malformed");
    }
  });

  it("theIdentityKeyTheHashAndThePlaceRewrittenAtEveryPointGiveTheEntryValuesF3", async () => {
    const make = (): Swap[] => [
      swap("identityPub", alice.identityPub, bob.identityPub),
      swap("ekSha256", alice.ekSha256, bob.ekSha256),
      swap("place", EMPTY_PLACE, new Uint8Array([1, 0, 0])),
    ];
    const call = (s: Swap[]) => Seam.f3FromEkHash(s[0]!.target, s[1]!.target, s[2]!.target);
    const points = await pointsOf(() => call(make()));
    expect(points.length, "the call has points").toBeGreaterThan(0);
    for (const one of [0, 1, 2, -1]) {
      for (const mode of MODES) {
        for (let k = 0; k < points.length; k++) {
          const all = make();
          const swaps = one < 0 ? all : [all[one]!];
          const got = await swappedAt(swaps, k, mode, () => call(all));
          expect(describeF3(got), `${swaps.map((s) => s.what).join(" + ")} rewritten at ${points[k]} (${mode})`).toBe(`value ${alice.f3}`);
        }
      }
    }
  });

  it("rewritingTheInputsAfterReturnChangesNothing", async () => {
    const pub = alice.identityPub.slice();
    const h = alice.ekSha256.slice();
    const place = EMPTY_PLACE.slice();
    const got = await Seam.f3FromEkHash(pub, h, place);
    pub.set(bob.identityPub);
    h.set(bob.ekSha256);
    place.set([1, 0, 0]);
    expect(describeF3(got)).toBe(`value ${alice.f3}`);
  });

  it("anythingThatIsNotARealUint8ArrayIsMalformed_andRealArraysAreReadByTheirOwnBytes", async () => {
    const slots: Array<[string, Uint8Array, Uint8Array, (x: Uint8Array) => [Uint8Array, Uint8Array, Uint8Array]]> = [
      ["identityPub", alice.identityPub, bob.identityPub, (x) => [x, alice.ekSha256, EMPTY_PLACE]],
      ["ekSha256", alice.ekSha256, bob.ekSha256, (x) => [alice.identityPub, x, EMPTY_PLACE]],
      ["place", EMPTY_PLACE, new Uint8Array([1, 0, 0]), (x) => [alice.identityPub, alice.ekSha256, x]],
    ];
    for (const [slot, valid, other, args] of slots) {
      for (const [what, x] of lookalikes(valid, other)) {
        expect(await f3Of(...args(x)), `${slot}: ${what}`).toBe("malformed");
      }
      const liars = ownPropertyLiars(valid, other);
      expect(await f3Of(...args(liars.short)), `${slot}: a short real array whose own length lies`).toBe("malformed");
      expect([`value ${alice.f3}`, "malformed"], `${slot}: a real array whose own methods lie`).toContain(await f3Of(...args(liars.reads)));
      for (const offset of [1, 7, 64]) {
        expect(await f3Of(...args(viewAt(valid, offset, other))), `${slot}: a view at offset ${offset}`).toBe(`value ${alice.f3}`);
      }
      expect(await f3Of(...args(sealedCopy(valid))), `${slot}: a sealed array`).toBe(`value ${alice.f3}`);
    }
  });
});

describe("the opener, inputs as at entry", () => {
  /** Two copies of alice's account of the same length under two UVKs, and her identity file under the first. */
  async function twoCopies(): Promise<{ uvk: Uint8Array; sealed: Uint8Array; otherSealed: Uint8Array; parts: Seam.IdentityFileParts }> {
    const seal = async (uvk: Uint8Array) =>
      sealUvkV3({
        recoveryPub: org.publicKey, recoveryEk: orgKem.publicKey, verifiedRecoveryFp: recoveryFingerprint(org.publicKey, orgKem.publicKey), userId: USER, emailNorm: EMAIL, identityPub: alice.identityPub,
        signer: signKeypairFromSeed(alice.seed.slice()), uvk: uvk.slice(), issuedAt: CREATED_AT,
      });
    const uvk = randomBytes(32);
    const sealed = await seal(uvk);
    const otherSealed = await seal(randomBytes(32));
    expect(otherSealed.length, "test: the two copies have one length").toBe(sealed.length);
    const parts = { encryptedIdentitySeedB64: toB64(sealEnvelope(uvk.slice(), alice.seed.slice(), adIdkey(USER))), identityPubB64: alice.identityB64, genesisB64: honestGenesisB64(alice) };
    return { uvk, sealed, otherSealed, parts };
  }

  async function outcome(call: () => ReturnType<typeof Seam.open>): Promise<string> {
    try {
      const o = await call();
      const s = `ok ${toHex(o.uvk)} ${toHex(o.identityKey)} anchored=${o.anchored}`;
      o.uvk.fill(0);
      return s;
    } catch (e) {
      if (e instanceof EscrowOpenError) return `refused ${e.verdict}`;
      throw e;
    }
  }

  it("theCopyAndTheRecoveryKeysRewrittenAtEveryPointGiveTheEntryValuesResult", async () => {
    const c = await twoCopies();
    const entry = `ok ${toHex(c.uvk)} ${toHex(alice.identityPub)} anchored=true`;
    const make = (): Swap[] => [
      swap("the copy", c.sealed, c.otherSealed),
      swap("the recovery private key", org.privateKey, otherOrg.privateKey),
      swap("the recovery public key", org.publicKey, otherOrg.publicKey),
      swap("the recovery ML-KEM private key", orgKem.privateKey, otherOrgKem.privateKey),
      swap("the recovery ML-KEM public key", orgKem.publicKey, otherOrgKem.publicKey),
    ];
    const call = (s: Swap[]) => () =>
      Seam.open({ publicKey: s[2]!.target, privateKey: s[1]!.target }, s[0]!.target, USER, alice.shortForm, c.parts, null, { publicKey: s[4]!.target, privateKey: s[3]!.target });
    expect(await outcome(call(make())), "control: the entry values open").toBe(entry);
    const points = await pointsOf(call(make()));
    expect(points.length, "the call has points").toBeGreaterThan(1);
    for (const one of [0, 1, 2, 3, 4, -1]) {
      for (const mode of MODES) {
        for (let k = 0; k < points.length; k++) {
          const all = make();
          const swaps = one < 0 ? all : [all[one]!];
          const got = await outcome(() => swappedAt(swaps, k, mode, call(all)));
          expect(got, `${swaps.map((s) => s.what).join(" + ")} rewritten at ${points[k]} (${mode})`).toBe(entry);
        }
      }
    }
  }, 60_000); // six swap sets x two modes x every point, each a whole hybrid open (an ML-KEM decapsulation): past vitest's 5 s default
});
