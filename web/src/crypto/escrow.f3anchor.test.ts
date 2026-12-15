import { beforeAll, describe, expect, it } from "vitest";
import * as Seam from "./accountf3seam.testkit";
import {
  b64, CREATED_AT, EMAIL, f3Accounts, f3Hex, frame, genesisStatement, honestGenesisB64, q, type RigAccount, Statement, USER, withBrokenSignature,
} from "./accountf3rig.testkit";
import { adIdkey } from "./ad";
import { toB64 } from "./bytes";
import { seal as sealEnvelope } from "./envelope";
import { EscrowOpenError, sealUvkV3, UNANCHORED_ACK } from "./escrow";
import { toHex } from "./pqrows.testkit";
import { withSpy } from "./pqspy.testkit";
import { boxKeypairFromSeed, type KeyPairBytes, randomBytes, signKeypairFromSeed } from "./provider";
import { RecoveryKeys, recoveryFingerprint } from "./recoverykeys";
import { initSodium } from "./sodium";

/**
 * The operator's anchor is the account ID on the person's kit, the short form of F3 (spec 04 §4 step 2; spec 01 §5,
 * §5.6). An opener can compute an account's F3 only from that account's version-3 genesis, which names
 * `kemKey` = `SHA-256(ek)`: F3 = SHA-256("andvari/v2|identity-f3" ‖ 0x00 ‖ identityPub ‖ kemKey ‖ 00 00 00). So the anchor
 * is F3 and nothing else, and there is never an anchor of either form:
 *
 * 1. A copy whose identity file carries the account's version-3 genesis opens with the kit's account ID (f3.json's
 *    `shortForm`) and with every longer prefix of F3, 32 to 64 hex.
 * 2. The old form, a prefix of `hex(SHA-256(identityPub))`, is `identity_fp_mismatch` at 32, 48 and 64 hex; so are a wrong
 *    last digit of F3 and the other account's ID. Decided at the anchor step, before the seal is opened: the sealed box
 *    is never opened, no AEAD runs, no ML-KEM engine is called, and a key that cannot open the copy gives the same answer.
 * 3. The anchor F3 is made from the `kemKey` of the genesis of the ANCHORED identity only: a version-3 genesis with `pqSig`
 *    `"none"`, validly signed by a key whose X25519 image is the identity file's `identityPub`, naming that same key. No
 *    genesis, a version-2 genesis, a broken signature, another signer, another account's, another identity key named,
 *    another purpose, bytes that are no frame or no canonical base64url, a `kemKey` outside its grammar: ONE refusal for
 *    the kit's ID AND for the old form (never a fallback), before the seal is opened. A filled `pqSig` gives no anchor.
 * 4. The later steps still bind after the new anchor: a seed envelope that is not the anchored key's is
 *    `identity_check_failed`; a copy signed by another account is `signer_not_pinned_key`. Unanchored, the genesis is
 *    not read; the opener takes an anchor exactly as given.
 *
 * The F3 values are f3.json's (Bouncy Castle and Python, not this engine). The copies are sealed as clients seal them
 * (`sealUvkV3`); every genesis frame is written byte for byte by the rig and signed with tweetnacl.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

let alice: RigAccount;
let bob: RigAccount;
let accounts: RigAccount[];
let org: KeyPairBytes;
let otherOrg: KeyPairBytes;
/** The ML-KEM-768 halves of the two recovery keys, each from its key's own seed (spec 04 section 1). */
let orgKem: KeyPairBytes;
let otherOrgKem: KeyPairBytes;

/** An account's recovery copy as its client seals it (spec 04 §3), its UVK, and its identity seed sealed under that UVK. */
interface Copy {
  readonly a: RigAccount;
  readonly uvk: Uint8Array;
  readonly sealed: Uint8Array;
  readonly encryptedIdentitySeedB64: string;
}

async function copyOf(a: RigAccount): Promise<Copy> {
  const uvk = randomBytes(32);
  const sealed = await sealUvkV3({
    recoveryPub: org.publicKey, recoveryEk: orgKem.publicKey, verifiedRecoveryFp: recoveryFingerprint(org.publicKey, orgKem.publicKey), userId: USER, emailNorm: EMAIL,
    identityPub: a.identityPub, signer: signKeypairFromSeed(a.seed.slice()), uvk: uvk.slice(), issuedAt: CREATED_AT,
  });
  return { a, uvk, sealed, encryptedIdentitySeedB64: toB64(sealEnvelope(uvk.slice(), a.seed.slice(), adIdkey(USER))) };
}

/** The download of [c], carrying [genesisB64] as the account's stored genesis (null: none). */
function parts(c: Copy, genesisB64: string | null): Seam.IdentityFileParts {
  return { encryptedIdentitySeedB64: c.encryptedIdentitySeedB64, identityPubB64: c.a.identityB64, genesisB64 };
}

/** `ok` or the verdict: anything but the opener's own refusal fails the test. */
async function verdict(sealed: Uint8Array, anchor: string | null, p: Seam.IdentityFileParts | null, kp: KeyPairBytes = org, ack: string | null = null, kem: KeyPairBytes = kp === org ? orgKem : otherOrgKem): Promise<string> {
  try {
    const o = await Seam.open(kp, sealed.slice(), USER, anchor, p, ack, kem);
    o.uvk.fill(0);
    return "ok";
  } catch (e) {
    if (e instanceof EscrowOpenError) return e.verdict;
    throw e;
  }
}

/** [verdict] with the platform watched: what reached the sealed box, the AEAD and the ML-KEM engine. */
async function watched(sealed: Uint8Array, anchor: string | null, p: Seam.IdentityFileParts | null): Promise<{ verdict: string; sealOpens: number; aeadDecrypts: number; engineCalls: number }> {
  return withSpy("real", async (spy) => {
    const v = await verdict(sealed, anchor, p);
    return { verdict: v, sealOpens: spy.sealOpens, aeadDecrypts: spy.aeadDecrypts, engineCalls: spy.engineCalls };
  });
}

/** Asserts that [anchor] is refused with [expected] at the anchor step: nothing of the copy was opened, under either key. */
async function refusedAtTheAnchor(c: Copy, anchor: string, p: Seam.IdentityFileParts, expected: string, what: string): Promise<void> {
  const w = await watched(c.sealed, anchor, p);
  expect(w.verdict, what).toBe(expected);
  expect(w.sealOpens, `${what}: the sealed box was opened`).toBe(0);
  expect(w.aeadDecrypts, `${what}: an AEAD ran`).toBe(0);
  expect(w.engineCalls, `${what}: the ML-KEM engine was called`).toBe(0);
  expect(await verdict(c.sealed, anchor, p, otherOrg), `${what}: a key that cannot open the copy gives the same answer`).toBe(expected);
}

beforeAll(async () => {
  await initSodium();
  accounts = f3Accounts();
  [alice, bob] = accounts as [RigAccount, RigAccount];
  const orgSeed = randomBytes(32);
  const otherOrgSeed = randomBytes(32);
  org = boxKeypairFromSeed(orgSeed.slice());
  otherOrg = boxKeypairFromSeed(otherOrgSeed.slice());
  orgKem = await RecoveryKeys.kemFromSeed(orgSeed);
  otherOrgKem = await RecoveryKeys.kemFromSeed(otherOrgSeed);
});

describe("EscrowF3AnchorTest", () => {
  // ------------------------------------------------------------------ 1. the kit's account ID opens the copy

  it("theKitsAccountIdAndEveryLongerF3PrefixOpenTheCopy", async () => {
    for (const a of accounts) {
      const c = await copyOf(a);
      const p = parts(c, honestGenesisB64(a));
      for (const n of [32, 33, 40, 48, 63, 64]) {
        const o = await Seam.open(org, c.sealed.slice(), USER, a.f3.slice(0, n), p, null, orgKem);
        try {
          expect(o.anchored, `${a.name}, ${n} hex: anchored`).toBe(true);
          expect(o.format, `${a.name}, ${n} hex: the version-3 copy`).toBe("v3");
          expect(o.email, `${a.name}, ${n} hex`).toBe(EMAIL);
          expect(toHex(o.identityKey), `${a.name}, ${n} hex: the anchored identity is the file's`).toBe(toHex(a.identityPub));
          expect(toHex(o.uvk), `${a.name}, ${n} hex: the account's key`).toBe(toHex(c.uvk));
        } finally {
          o.uvk.fill(0);
        }
      }
      expect(await verdict(c.sealed, a.shortForm, p), `${a.name}: f3.json's shortForm, as the kit shows it`).toBe("ok");
    }
  });

  // ------------------------------------------------------------------ 2. the old form is refused, before the seal

  it("theOldFormIsIdentityFpMismatchBeforeTheSealIsOpened", async () => {
    for (const [i, a] of accounts.entries()) {
      const c = await copyOf(a);
      const p = parts(c, honestGenesisB64(a));
      expect(a.old.slice(0, 32), `${a.name}: the two forms differ, so the test bites`).not.toBe(a.shortForm);
      for (const n of [32, 48, 64]) await refusedAtTheAnchor(c, a.old.slice(0, n), p, "identity_fp_mismatch", `${a.name}: the old form, ${n} hex`);
      const wrongLast = a.f3.slice(0, 63) + (a.f3.endsWith("0") ? "1" : "0");
      await refusedAtTheAnchor(c, wrongLast, p, "identity_fp_mismatch", `${a.name}: F3 with its last digit changed`);
      await refusedAtTheAnchor(c, accounts[1 - i]!.shortForm, p, "identity_fp_mismatch", `${a.name}: the other account's ID`);
      // Control: the right anchor under a key that does not open the copy is the seal's verdict, and the spy saw the
      // sealed copy opened (its ML-KEM half: one engine call); so the lines above were decided at the anchor and the spy
      // sees what it claims to.
      expect(await verdict(c.sealed, a.shortForm, p, otherOrg), `${a.name}: control`).toBe("unopenable");
      const w = await watched(c.sealed, a.shortForm, p);
      expect(w.verdict, `${a.name}: control`).toBe("ok");
      expect(w.engineCalls, `${a.name}: control, the spy sees the sealed copy opened`).toBe(1);
      expect(w.aeadDecrypts, `${a.name}: control, the spy sees the identity seed opened`).toBeGreaterThan(0);
    }
  });

  // ------------------------------------------------------------------ 3. only the anchored identity's version-3 genesis

  it("theAnchorIsMadeOnlyFromTheVersion3GenesisOfTheAnchoredIdentity_neverTheOldForm", async () => {
    const c = await copyOf(alice);
    const good = genesisStatement(alice, 3);
    const honest = frame(alice, good.render());
    const cases: Array<[string, string | null]> = [
      ["no genesis", null],
      ["her own version-2 genesis", b64(frame(alice, genesisStatement(alice, 2).render()))],
      ["her version-3 genesis with a broken signature", b64(withBrokenSignature(honest))],
      ["her version-3 statement signed by another account's key", b64(frame(bob, good.render()))],
      ["another account's honest genesis", honestGenesisB64(bob)],
      ["a statement she signed that names another identity key", b64(frame(alice, good.with("identityKey", q(bob.identityB64)).render()))],
      ["her statement framed under another purpose (the instance card's)", b64(frame(alice, good.render(), 0x04))],
      ["her statement framed under another purpose (the recovery copy's)", b64(frame(alice, good.render(), 0x02))],
      ["bytes that are no frame", b64(new Uint8Array([0x61, 0x76, 0x73, 0x02, 0x05]))],
      ["an empty genesis", ""],
      ["her honest genesis with a padding character after it", `${b64(honest)}=`],
      ["her honest genesis in standard base64 with padding", Buffer.from(honest).toString("base64")],
      ["her honest genesis with a byte added", b64(new Uint8Array([...honest, 0x20]))],
      ["a kemKey in upper case", b64(frame(alice, good.with("kemKey", q(alice.kemKey.toUpperCase())).render()))],
      ["a kemKey of 63 hex", b64(frame(alice, good.with("kemKey", q(alice.kemKey.slice(0, 63))).render()))],
      ["a kemKey of 66 hex", b64(frame(alice, good.with("kemKey", q(`${alice.kemKey}00`)).render()))],
      ["a kemKey that is the hash in base64url", b64(frame(alice, good.with("kemKey", q(b64(alice.ekSha256))).render()))],
      ["a version-3 statement with no pqSig", b64(frame(alice, good.without("pqSig").render()))],
      ["a version-3 statement with no kemKey", b64(frame(alice, good.without("kemKey").render()))],
      ["a version-3 key set marked 2", b64(frame(alice, good.with("v", "2").render()))],
      ["her version-2 key set marked 3", b64(frame(alice, genesisStatement(alice, 2).with("v", "3").render()))],
    ];
    for (const [what, genesis] of cases) {
      const p = parts(c, genesis);
      await refusedAtTheAnchor(c, alice.shortForm, p, Seam.NO_F3_ANCHOR, `${what}: her own account ID has no F3 to match`);
      await refusedAtTheAnchor(c, alice.f3, p, Seam.NO_F3_ANCHOR, `${what}: all 64 hex of her F3`);
      await refusedAtTheAnchor(c, alice.old.slice(0, 32), p, Seam.NO_F3_ANCHOR, `${what}: the old form is no fallback`);
      await refusedAtTheAnchor(c, alice.old, p, Seam.NO_F3_ANCHOR, `${what}: the old form in full is no fallback`);
    }
    // Control: her honest version-3 genesis.
    expect(await verdict(c.sealed, alice.shortForm, parts(c, b64(honest)))).toBe("ok");
  });

  it("theAnchorsF3NamesTheGenesisKemKey_notAnotherKey", async () => {
    // Her own valid genesis that names bob's kemKey gives F3(her key, bob's kemKey): her kit's ID is not its prefix.
    const c = await copyOf(alice);
    const named = b64(frame(alice, genesisStatement(alice, 3).with("kemKey", q(bob.kemKey)).render()));
    expect(f3Hex(alice.identityPub, bob.ekSha256).slice(0, 32), "the test bites").not.toBe(alice.shortForm);
    await refusedAtTheAnchor(c, alice.shortForm, parts(c, named), "identity_fp_mismatch", "her kit's ID against a genesis naming another kemKey");
    await refusedAtTheAnchor(c, alice.old.slice(0, 32), parts(c, named), "identity_fp_mismatch", "the old form against a genesis naming another kemKey");
  });

  it("aFilledPqSigGivesNoAnchor", async () => {
    const c = await copyOf(alice);
    for (const pqSig of ["ml-dsa-65", "NONE", "none ", "nonE"]) {
      const p = parts(c, b64(frame(alice, Statement.v3(USER, alice.identityB64, alice.kemKey, pqSig).render())));
      for (const anchor of [alice.shortForm, alice.old.slice(0, 32)]) {
        const w = await watched(c.sealed, anchor, p);
        expect([Seam.NO_F3_ANCHOR, "needs_newer_andvari"], `pqSig ${q(pqSig)}: a filled place is never read as empty: ${w.verdict}`).toContain(w.verdict);
        expect(w.sealOpens + w.aeadDecrypts + w.engineCalls, `pqSig ${q(pqSig)}: decided before the seal`).toBe(0);
      }
    }
  });

  // ------------------------------------------------------------------ 4. the later steps still bind the copy

  it("theSeedCheckAndTheCopysSignerStillBindTheAnchoredKey", async () => {
    const c = await copyOf(alice);
    const genesis = honestGenesisB64(alice);
    // Her key and genesis, with an envelope under her account key that holds bob's seed: the anchor passes, the seed
    // check refuses.
    const swappedSeed: Seam.IdentityFileParts = {
      encryptedIdentitySeedB64: toB64(sealEnvelope(c.uvk.slice(), bob.seed.slice(), adIdkey(USER))), identityPubB64: alice.identityB64, genesisB64: genesis,
    };
    expect(await verdict(c.sealed, alice.shortForm, swappedSeed), "the seed is not the anchored key's").toBe("identity_check_failed");
    // Bob's copy (same user id) under her anchored download: the copy's signer is not the anchored key.
    const bobs = await copyOf(bob);
    expect(await verdict(bobs.sealed, alice.shortForm, parts(c, genesis)), "another account's copy").toBe("signer_not_pinned_key");
  });

  it("unanchoredTheGenesisIsNotRead", async () => {
    const c = await copyOf(alice);
    for (const [what, genesis] of [["no genesis", null], ["bytes that are no frame", "YXZzAgU"], ["another account's genesis", honestGenesisB64(bob)]] as const) {
      const o = await Seam.open(org, c.sealed.slice(), USER, null, parts(c, genesis), UNANCHORED_ACK, orgKem);
      expect(o.anchored, what).toBe(false);
      expect(toHex(o.uvk), what).toBe(toHex(c.uvk));
      o.uvk.fill(0);
    }
  });

  it("theOpenerTakesTheAnchorExactlyAsGiven", async () => {
    // The shared opener reads nothing a person typed (spec 04 §4 "Two layers"): a typed form is the command line's to
    // normalise, and the web has none.
    const c = await copyOf(alice);
    const p = parts(c, honestGenesisB64(alice));
    const grouped = alice.shortForm.match(/.{4}/g)!.join(" ");
    for (const [what, anchor] of [
      ["upper case", alice.shortForm.toUpperCase()],
      ["grouped with spaces", grouped],
      ["grouped with dashes", grouped.replace(/ /g, "-")],
      ["31 hex", alice.shortForm.slice(0, 31)],
      ["65 hex", `${alice.f3}0`],
    ] as const) {
      expect(await verdict(c.sealed, anchor, p), what).toBe("bad_anchor");
    }
  });
});
