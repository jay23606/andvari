import { beforeAll, describe, expect, it } from "vitest";
import type { AccountKeys } from "../api/types";
import { adIdkey, adUvk } from "../crypto/ad";
import { fromB64, toB64, toHexLower } from "../crypto/bytes";
import { open, seal } from "../crypto/envelope";
import { EscrowOpenError, openEscrow, sealUvkV3 } from "../crypto/escrow";
import { sealOldFormCopyV1 } from "../crypto/oldformcopy.testkit";
import { RecoveryKeys, recoveryFingerprint } from "../crypto/recoverykeys";
import { AccountKem, IdentityF3 } from "../crypto/identityf3";
import { masterKey, wrapKey, type KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes, signKeypairFromSeed } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { kemKeyOf, signGenesis } from "../crypto/trust/genesis";
import { escrowOf, signedEnroll, type SignedEnrolled } from "../testing/signedaccount.testkit";
import { Account, IdentityMismatchError, OldSignInRoadClosedError } from "./account";
import { loadSelfIdentityPub, recordSelfIdentityPub } from "./selfidentity";

/**
 * Escrow v1 → v2 migration (security review 2026-10, root cause A §8.4) and the recovered-member
 * backstop (§2.4) — web twin of core EscrowMigrationTest.
 */
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PASSWORD = "correct horse battery staple";

async function legacyMember(orgPub: Uint8Array) {
  // Made on the live road (the signed test account): the old enrolment is closed.
  const r = await signedEnroll({ email: "m@x.example", displayName: "m", password: PASSWORD, kdfParams: KDF });
  const keys: AccountKeys = {
    kdfSalt: r.request.kdfSalt, kdfParams: r.request.kdfParams, wrappedUvk: r.request.wrappedUvk,
    encryptedIdentitySeed: r.request.encryptedIdentitySeed, identityPub: r.request.identityPub, escrowFingerprint: "",
  };
  return { r, keys };
}

/**
 * The enrolled account's own stored genesis (signed by its seed's key, naming its own ML-KEM key) and its F3 as an
 * anchor (the first 32 hex digits), both made from the seed the enrolment sealed.
 */
async function ownGenesisAndAnchor(r: SignedEnrolled): Promise<{ genesisB64: string; anchor: string }> {
  const userId = r.request.userId;
  const uvk = open(await wrapKey(masterKey(PASSWORD, fromB64(r.request.kdfSalt), KDF)), fromB64(r.request.wrappedUvk), adUvk(userId));
  const seed = open(uvk, fromB64(r.request.encryptedIdentitySeed), adIdkey(userId));
  const kem = await AccountKem.fromIdentitySeed(seed);
  kem.privateKey.fill(0);
  const f3 = await IdentityF3.compute(fromB64(r.request.identityPub), kem.publicKey, Uint8Array.of(0, 0, 0));
  if (f3.kind !== "value") throw new Error("the account's keys give no F3");
  const genesis = signGenesis(signKeypairFromSeed(seed), {
    userId, identityKey: r.request.identityPub, kemKey: kemKeyOf(kem.publicKey), instanceId: "a0000000-0000-4000-8000-000000000001",
    personalVaultId: "e0000000-0000-4000-8000-000000000001", createdAt: 1_763_164_800_000,
  });
  return { genesisB64: toB64(genesis), anchor: toHexLower(f3.f3).slice(0, 32) };
}

/** An org recovery key: X25519 and ML-KEM from one seed, the fingerprint over both (spec 04 section 3). */
async function orgKey() {
  const seed = randomBytes(32);
  const org = boxKeypairFromSeed(seed);
  const kem = await RecoveryKeys.kemFromSeed(seed);
  return { org, kem, fp: recoveryFingerprint(org.publicKey, kem.publicKey) };
}

describe("escrow v2 migration + backstop", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("a new enrolment seals the version-3 copy, naming its address (spec 04 §3)", async () => {
    const { org, kem, fp } = await orgKey();
    // The old enrolment refuses before anything is sealed or sent (old road fails closed).
    await expect(Account.enroll({ inviteToken: "inv", email: "a@x.example", displayName: "a", password: PASSWORD, kdfParams: KDF, recoveryPublicKey: org.publicKey, recoveryFingerprint: fp })).rejects.toBeInstanceOf(OldSignInRoadClosedError);
    // The registration on the live road seals the version-3 copy.
    const r = await signedEnroll({ email: "a@x.example", displayName: "a", password: PASSWORD, kdfParams: KDF, recoveryPublicKey: org.publicKey, recoveryEk: kem.publicKey, recoveryFingerprint: fp });
    const own = await ownGenesisAndAnchor(r);
    const opened = await openEscrow({
      recoveryKeypair: org, recoveryKem: kem, sealed: fromB64(escrowOf(r.request).sealed), expectedUserId: r.request.userId,
      expectedIdentityFpPrefix: own.anchor,
      identityCheck: { encryptedIdentitySeedB64: r.request.encryptedIdentitySeed, identityPubB64: r.request.identityPub, genesisB64: own.genesisB64 },
    });
    expect([opened.format, opened.email]).toEqual(["v3", "a@x.example"]);
    expect(opened.anchored).toBe(true);
    // An enrolment address with no emailNorm seals nothing: the seal the enrolment called refuses it ("" is what an
    // address with no emailNorm gave it), and so does an address that is not an emailNorm.
    const seed = randomBytes(32);
    for (const norm of ["", "not an address"]) {
      await expect(sealUvkV3({
        recoveryPub: org.publicKey, recoveryEk: kem.publicKey, verifiedRecoveryFp: fp, userId: r.request.userId, emailNorm: norm, identityPub: boxKeypairFromSeed(seed).publicKey,
        signer: signKeypairFromSeed(seed), uvk: randomBytes(32), issuedAt: Date.now(),
      })).rejects.toThrow(/not an emailNorm/);
    }
  });

  it("a v1 copy (the 0x01 seal) is old_seal, whatever key it holds; the version-3 copy recovers the account, and the recovered member unlocks with the same identity", async () => {
    const { org, kem, fp } = await orgKey();
    const { r } = await legacyMember(org.publicKey);
    const uvk = open(await wrapKey(masterKey(PASSWORD, fromB64(r.request.kdfSalt), KDF)), fromB64(r.request.wrappedUvk), adUvk(r.request.userId));
    const userId = r.request.userId;
    const own = await ownGenesisAndAnchor(r);
    const anchor = own.anchor;
    const identityCheck = { encryptedIdentitySeedB64: r.request.encryptedIdentitySeed, identityPubB64: r.request.identityPub, genesisB64: own.genesisB64 };
    const openCopy = (sealed: Uint8Array) => openEscrow({ recoveryKeypair: org, recoveryKem: kem, sealed, expectedUserId: userId, expectedIdentityFpPrefix: anchor, identityCheck });

    // A v1 copy is decided by its id byte and never opened: one holding some other key and one holding the account's
    // own UVK are both old_seal (spec 01 section 6.8).
    for (const key of [new Uint8Array(32).fill(7), uvk]) {
      const refused = await openCopy(await sealOldFormCopyV1(org.publicKey, userId, key)).catch((e) => e);
      expect(refused).toBeInstanceOf(EscrowOpenError);
      expect((refused as EscrowOpenError).verdict).toBe("old_seal");
    }

    // The version-3 copy of the account's own UVK recovers it.
    const v3 = await sealUvkV3({
      recoveryPub: org.publicKey, recoveryEk: kem.publicKey, verifiedRecoveryFp: fp, userId, emailNorm: "m@x.example",
      identityPub: fromB64(r.request.identityPub), signer: signKeypairFromSeed(open(uvk, fromB64(r.request.encryptedIdentitySeed), adIdkey(userId))), uvk, issuedAt: Date.now(),
    });
    const recoveredCopy = await openCopy(v3);
    expect(recoveredCopy.format).toBe("v3");
    expect(recoveredCopy.uvk).toEqual(uvk);

    // Round trip: recover (temp-password re-wrap) and unlock — same identity, accepted by the pinned device.
    const salt = randomBytes(16);
    const mk = masterKey("temp password", salt, KDF);
    const wrappedUvk = toB64(seal(await wrapKey(mk), recoveredCopy.uvk, adUvk(userId)));
    const keys: AccountKeys = {
      kdfSalt: toB64(salt), kdfParams: KDF, wrappedUvk, encryptedIdentitySeed: r.request.encryptedIdentitySeed,
      identityPub: r.request.identityPub, escrowFingerprint: fp,
    };
    const recovered = await Account.unlock(userId, "temp password", keys, r.account.identityPub);
    expect(recovered.identityPub).toEqual(r.account.identityPub);
  });

  it("backstop: a device that knew the real identity refuses a forged recovery", async () => {
    const { r } = await legacyMember(boxKeypairFromSeed(randomBytes(32)).publicKey);
    const userId = r.request.userId;
    const forgedUvk = randomBytes(32);
    const forgedSeed = randomBytes(32);
    const salt = randomBytes(16);
    const mk = masterKey("temp password", salt, KDF);
    const forgedKeys: AccountKeys = {
      kdfSalt: toB64(salt), kdfParams: KDF, wrappedUvk: toB64(seal(await wrapKey(mk), forgedUvk, adUvk(userId))),
      encryptedIdentitySeed: toB64(seal(forgedUvk, forgedSeed, adIdkey(userId))),
      identityPub: toB64(boxKeypairFromSeed(forgedSeed).publicKey), escrowFingerprint: "",
    };
    // No record (a fresh device): cannot tell — the documented Q2 residual.
    await Account.unlock(userId, "temp password", forgedKeys, null);
    // The member's device holds the real identity and hard-fails.
    await expect(Account.unlock(userId, "temp password", forgedKeys, r.account.identityPub)).rejects.toBeInstanceOf(IdentityMismatchError);
  });

  it("the browser record is written once and survives (never overwritten by a later value)", async () => {
    const a = (await legacyMember(new Uint8Array(32))).r.account;
    const b = (await legacyMember(new Uint8Array(32))).r.account;
    const mem = new Map<string, string>();
    const shim = { getItem: (k: string) => mem.get(k) ?? null, setItem: (k: string, val: string) => void mem.set(k, val), removeItem: (k: string) => void mem.delete(k), clear: () => mem.clear() };
    const had = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
    Object.defineProperty(globalThis, "localStorage", { value: shim, configurable: true });
    try {
      expect(loadSelfIdentityPub("u1")).toBeNull();
      recordSelfIdentityPub("u1", a);
      recordSelfIdentityPub("u1", b);
      expect(loadSelfIdentityPub("u1")).toEqual(a.identityPub);
      mem.set("andvari.selfIdentityPub.u2", "garbage!!");
      expect(loadSelfIdentityPub("u2")).toBeNull(); // a corrupt local record is treated as absent
    } finally {
      if (had) Object.defineProperty(globalThis, "localStorage", had);
      else delete (globalThis as { localStorage?: unknown }).localStorage;
    }
  });
});
