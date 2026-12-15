import { beforeAll, describe, expect, it } from "vitest";
import type { NewDevice, RegisterRequestV2 } from "../api/wire";
import { adIdkey, adUvk } from "../crypto/ad";
import { fromB64, toB64, toHexLower } from "../crypto/bytes";
import { open, seal } from "../crypto/envelope";
import { AccountKem } from "../crypto/identityf3";
import { authSignKeypair, KDF_MIN_MEM_BYTES, KDF_MIN_OPS, type KdfParams, masterKey, wrapKey } from "../crypto/keys";
import { checkedSignPubB64 } from "../crypto/member-recovery";
import { boxKeypairFromSeed, randomBytes, sha256Sync, signKeypairFromSeed } from "../crypto/provider";
import { RecoveryKeys, recoveryFingerprint } from "../crypto/recoverykeys";
import { initSodium } from "../crypto/sodium";
import { signGenesis, verifyGenesis } from "../crypto/trust/genesis";
import type { WebPin } from "../vault/pinstore";
import { buildRegistration } from "../vault/registration";
import { testRegistration } from "./signedaccount.testkit";

/**
 * The test accounts' registration (testRegistration, a hand copy of the live builder at a cost the test names) and the
 * live buildRegistration give the same body for the same inputs at the floor cost: the same keys at every depth, the
 * same value types and sizes, the same values wherever the inputs fix them, and in each the sign-in key the password
 * derives at the body's own salt. A change to the live builder that the copy does not follow goes red here.
 */
const FLOOR: KdfParams = { v: 1, alg: "argon2id13", ops: KDF_MIN_OPS, memBytes: KDF_MIN_MEM_BYTES };
const INSTANCE = "11111111-1111-4111-8111-111111111111";
const PW = "correct horse Battery 9 staple";
const DEVICE_SECRET = "A".repeat(43);
const NOW = 1_763_164_800_000;

/** Keys at every depth, each value by its type, a string also by its length. */
function shapeOf(v: unknown): unknown {
  if (Array.isArray(v)) return v.map(shapeOf);
  if (v !== null && typeof v === "object") {
    return Object.fromEntries(Object.keys(v).sort().map((k) => [k, shapeOf((v as Record<string, unknown>)[k])]));
  }
  return typeof v === "string" ? `string:${v.length}` : typeof v;
}

/** The values the inputs fix (nothing drawn at random). */
function fixedOf(r: RegisterRequestV2) {
  return {
    auth: r.auth,
    email: r.email,
    displayName: r.displayName,
    kdfParams: r.kdfParams,
    ageConfirmed: r.ageConfirmed,
    device: r.device,
    posture: r.recovery.posture,
    fingerprint: r.recovery.posture === "operator" ? r.recovery.escrow.fingerprint : null,
  };
}

/** An org recovery key: X25519 and ML-KEM from one seed, the fingerprint over both (spec 04 section 3). */
async function operatorKey(): Promise<{ recoveryPub: Uint8Array; recoveryEk: Uint8Array; fp: string }> {
  const seed = randomBytes(32);
  const recoveryPub = boxKeypairFromSeed(seed).publicKey;
  const recoveryEk = (await RecoveryKeys.kemFromSeed(seed)).publicKey;
  return { recoveryPub, recoveryEk, fp: recoveryFingerprint(recoveryPub, recoveryEk) };
}

async function bothFor(operatorEscrow: { recoveryPub: Uint8Array; recoveryEk: Uint8Array; fp: string } | null) {
  const live = await buildRegistration({
    email: "dana@example.org",
    displayName: "Dana",
    password: PW,
    kdfParams: FLOOR,
    signupTicket: "ticket-1",
    pin: { instanceId: INSTANCE } as unknown as WebPin,
    ageConfirmed: true,
    device: { platform: "web", name: "test browser", deviceSecret: DEVICE_SECRET } as NewDevice,
    nowMs: NOW,
    ...(operatorEscrow !== null ? { operatorEscrow } : {}),
  });
  const test = await testRegistration({
    email: "dana@example.org",
    displayName: "Dana",
    password: PW,
    kdfParams: FLOOR,
    signupTicket: "ticket-1",
    instanceId: INSTANCE,
    deviceSecret: DEVICE_SECRET,
    nowMs: NOW,
    operatorEscrow,
  });
  return { live: live.request, test: test.request, liveKeys: { uvk: live.uvk, recoverySecret: live.recoverySecret }, testKeys: { uvk: test.uvk, recoverySecret: test.recoverySecret } };
}

/** The sign-in key the password derives at [r]'s own salt and cost, as [r] names it. */
async function authPubOf(r: RegisterRequestV2): Promise<string> {
  const mk = masterKey(PW, fromB64(r.kdfSalt), r.kdfParams);
  try {
    const kp = await authSignKeypair(mk);
    kp.privateKey.fill(0);
    return toB64(kp.publicKey);
  } finally {
    mk.fill(0);
  }
}

type Made = { uvk: Uint8Array; recoverySecret: Uint8Array };

/** The wrap key the password derives at [r]'s own salt and cost. */
async function wrapKeyOf(r: RegisterRequestV2): Promise<Uint8Array> {
  const mk = masterKey(PW, fromB64(r.kdfSalt), r.kdfParams);
  try {
    return await wrapKey(mk);
  } finally {
    mk.fill(0);
  }
}

/** The identity seed the body seals under `uvk` with its AD, or null when it does not open. */
function seedOf(r: RegisterRequestV2, uvk: Uint8Array): Uint8Array | null {
  try {
    return open(uvk, fromB64(r.encryptedIdentitySeed), adIdkey(r.userId));
  } catch {
    return null;
  }
}

/**
 * What a shape match misses, read from the body with the keys its builder made (`made`): the wrappedUvk opens under the
 * password's wrap key with its own AD to the UVK, the genesis verifies for the identity seed the body seals and names
 * the body's identity key, personal vault and sign-up time, and recoverySignPub is the kit secret's. Empty when all hold.
 */
async function deepProblems(r: RegisterRequestV2, made: Made): Promise<string[]> {
  const problems: string[] = [];
  const wk = await wrapKeyOf(r);
  try {
    const uvk = open(wk, fromB64(r.wrappedUvk), adUvk(r.userId));
    if (toB64(uvk) !== toB64(made.uvk)) problems.push("wrappedUvk: another key");
  } catch {
    problems.push("wrappedUvk: does not open under the wrap key with its AD");
  } finally {
    wk.fill(0);
  }
  const seed = seedOf(r, made.uvk);
  if (seed === null) problems.push("encryptedIdentitySeed: does not open");
  else {
    const kem = await AccountKem.fromIdentitySeed(seed);
    kem.privateKey.fill(0);
    const sign = signKeypairFromSeed(seed);
    sign.privateKey.fill(0);
    const identity = boxKeypairFromSeed(seed);
    identity.privateKey.fill(0);
    seed.fill(0);
    const g = verifyGenesis(fromB64(r.genesis), {
      signPub: sign.publicKey, identityPub: identity.publicKey, ekSha256: sha256Sync(kem.publicKey), userId: r.userId, instanceId: INSTANCE,
      personalVaultId: r.personalWrap.vaultId,
    });
    if (!g.ok) problems.push(`genesis: ${g.verdict}`);
    else {
      const f = g.value.fields;
      if (f.identityKey !== r.identityPub) problems.push("genesis: identityKey");
      if (f.personalVaultId !== r.personalVault.vaultId) problems.push("genesis: personalVaultId");
      if (f.createdAt !== NOW) problems.push("genesis: createdAt");
    }
  }
  if (r.memberRecovery.recoverySignPub !== (await checkedSignPubB64(made.recoverySecret))) problems.push("recoverySignPub: not the kit secret's");
  return problems;
}

describe("the test registration follows the live builder", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("private posture: the same body shape, keys and fixed values; each names the password's sign-in key", async () => {
    const { live, test } = await bothFor(null);
    expect(shapeOf(test)).toEqual(shapeOf(live));
    expect(fixedOf(test)).toEqual(fixedOf(live));
    expect(test.authPub).toBe(await authPubOf(test));
    expect(live.authPub).toBe(await authPubOf(live));
  }, 120_000);

  it("operator posture: the same body shape, keys and fixed values", async () => {
    const op = await operatorKey();
    const { live, test } = await bothFor(op);
    expect(live.recovery.posture).toBe("operator");
    expect(shapeOf(test)).toEqual(shapeOf(live));
    expect(fixedOf(test)).toEqual(fixedOf(live));
  }, 120_000);

  it("private posture: in both bodies the wrappedUvk opens with its AD, the genesis holds and the kit sign key is the kit secret's", async () => {
    const { live, test, liveKeys, testKeys } = await bothFor(null);
    expect(await deepProblems(live, liveKeys)).toEqual([]);
    expect(await deepProblems(test, testKeys)).toEqual([]);
  }, 120_000);

  it("operator posture: in both bodies the wrappedUvk opens with its AD, the genesis holds and the kit sign key is the kit secret's", async () => {
    const op = await operatorKey();
    const { live, test, liveKeys, testKeys } = await bothFor(op);
    expect(await deepProblems(live, liveKeys)).toEqual([]);
    expect(await deepProblems(test, testKeys)).toEqual([]);
  }, 120_000);

  it("those checks see what a shape match misses: a wrappedUvk under another AD, a genesis with other fields, another kit's sign key", async () => {
    const { live, test, liveKeys, testKeys } = await bothFor(null);
    // The same shape, the UVK sealed under the right wrap key but another account's AD.
    const wk = await wrapKeyOf(test);
    const otherAd = { ...test, wrappedUvk: toB64(seal(wk, testKeys.uvk, adUvk(live.userId))) };
    wk.fill(0);
    expect(shapeOf(otherAd)).toEqual(shapeOf(live));
    expect(await deepProblems(otherAd, testKeys)).toEqual(["wrappedUvk: does not open under the wrap key with its AD"]);
    // The same shape, the right wrap key and AD, but another key sealed in place of the UVK.
    const wk2 = await wrapKeyOf(test);
    const otherKey = { ...test, wrappedUvk: toB64(seal(wk2, randomBytes(32), adUvk(test.userId))) };
    wk2.fill(0);
    expect(shapeOf(otherKey)).toEqual(shapeOf(live));
    expect(await deepProblems(otherKey, testKeys)).toEqual(["wrappedUvk: another key"]);
    // A genesis signed by the account's own key, every field right but the sign-up time.
    const seed = seedOf(test, testKeys.uvk)!;
    // The same shape, the identity seed sealed under the UVK but with another account's AD: it does not open.
    const otherSeedAd = { ...test, encryptedIdentitySeed: toB64(seal(testKeys.uvk, seed, adIdkey(live.userId))) };
    expect(shapeOf(otherSeedAd)).toEqual(shapeOf(live));
    expect(await deepProblems(otherSeedAd, testKeys)).toEqual(["encryptedIdentitySeed: does not open"]);
    const kem = await AccountKem.fromIdentitySeed(seed);
    kem.privateKey.fill(0);
    const sign = signKeypairFromSeed(seed);
    seed.fill(0);
    const otherTime = {
      ...test,
      genesis: toB64(signGenesis(sign, {
        userId: test.userId, identityKey: test.identityPub, kemKey: toHexLower(sha256Sync(kem.publicKey)), instanceId: INSTANCE,
        personalVaultId: test.personalVault.vaultId, createdAt: NOW + 1,
      })),
    };
    sign.privateKey.fill(0);
    expect(shapeOf(otherTime)).toEqual(shapeOf(live));
    expect(await deepProblems(otherTime, testKeys)).toEqual(["genesis: createdAt"]);
    // A body naming another identity key than its genesis does (the genesis itself holds).
    const otherIdentity = { ...test, identityPub: live.identityPub };
    expect(otherIdentity.identityPub).not.toBe(test.identityPub);
    expect(shapeOf(otherIdentity)).toEqual(shapeOf(live));
    expect(await deepProblems(otherIdentity, testKeys)).toEqual(["genesis: identityKey"]);
    // A body naming another personal vault than its genesis does (its personal wrap, which the genesis is checked
    // against, unchanged).
    const otherVault = { ...test, personalVault: { ...test.personalVault, vaultId: live.personalVault.vaultId } };
    expect(otherVault.personalVault.vaultId).not.toBe(test.personalVault.vaultId);
    expect(shapeOf(otherVault)).toEqual(shapeOf(live));
    expect(await deepProblems(otherVault, testKeys)).toEqual(["genesis: personalVaultId"]);
    // The other body's genesis and the other body's kit sign key.
    expect(await deepProblems({ ...test, genesis: live.genesis }, testKeys)).toEqual(["genesis: signer_not_pinned_key"]);
    expect(await deepProblems({ ...test, memberRecovery: live.memberRecovery }, testKeys)).toEqual(["recoverySignPub: not the kit secret's"]);
  }, 120_000);
});
