import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AccountKeys, RecoveryVerifyResponse } from "../api/types";
import { adRecovery, adUvk } from "../crypto/ad";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { type SignedEnrolled, signedEnroll } from "../testing/signedaccount.testkit";
import { Account, OldSignInRoadClosedError } from "./account";

/**
 * Audit H80 (spec 01 §2 "Zeroization", the web twin of core AccountZeroizationTest): MK, authKey,
 * wrapKey and the identity seed are dead the moment their consumers return, and Account `fill(0)`s
 * them. Zeroization of a LOCAL is invisible from outside — so this suite wraps the primitive layer
 * (`../crypto/provider`, the one module keys.ts, envelope.ts and member-recovery.ts all reach the
 * cipher through) with a transparent recorder that keeps the LIVE array references as they pass:
 * the MK is argon2id's own output array, the wrapKey is the `key` handed to the UVK-envelope
 * seal/open, the identity seed is boxKeypairFromSeed's input, the recovered UVK is the recovery
 * envelope open's output. Each is captured with a snapshot of its bytes at that moment, and the
 * test asserts afterwards that the live array is all zeros while the snapshot proves it once was
 * not. The UVK the returned Account keeps for the session is asserted NOT wiped, so the wipe is
 * proven targeted rather than blanket.
 */

interface Seen {
  live: Uint8Array;
  at: Uint8Array;
}

// vi.mock factories are hoisted above the imports, so the recorder they write into must be too.
const rec = vi.hoisted(() => ({
  argon: [] as { live: Uint8Array; at: Uint8Array }[], // MK outputs
  seeds: [] as { live: Uint8Array; at: Uint8Array }[], // identity seeds (keypair input)
  signSeeds: [] as { live: Uint8Array; at: Uint8Array }[], // the same seed, as the joint signing key's input
  aeadKeys: [] as { ad: Uint8Array; seen: { live: Uint8Array; at: Uint8Array } }[], // (ad, key) per seal/open
  opened: [] as { ad: Uint8Array; seen: { live: Uint8Array; at: Uint8Array } }[], // (ad, plaintext) per open
  draws: [] as number[], // the length of every random draw (a kit secret is one)
  reset() {
    this.argon.length = 0;
    this.seeds.length = 0;
    this.signSeeds.length = 0;
    this.aeadKeys.length = 0;
    this.opened.length = 0;
    this.draws.length = 0;
  },
}));

vi.mock("../crypto/provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/provider")>();
  const seen = (a: Uint8Array) => ({ live: a, at: a.slice() });
  return {
    ...real,
    randomBytes: (n: number) => {
      rec.draws.push(n);
      return real.randomBytes(n);
    },
    argon2id: (...args: Parameters<typeof real.argon2id>) => {
      const out = real.argon2id(...args);
      rec.argon.push(seen(out));
      return out;
    },
    boxKeypairFromSeed: (seed: Uint8Array) => {
      rec.seeds.push(seen(seed));
      return real.boxKeypairFromSeed(seed);
    },
    // Security review 2026-10, root cause A §1.1: the joint Ed25519 key comes from the SAME seed array.
    signKeypairFromSeed: (seed: Uint8Array) => {
      rec.signSeeds.push(seen(seed));
      return real.signKeypairFromSeed(seed);
    },
    aeadEncrypt: (key: Uint8Array, nonce: Uint8Array, plaintext: Uint8Array, ad: Uint8Array) => {
      rec.aeadKeys.push({ ad: ad.slice(), seen: seen(key) });
      return real.aeadEncrypt(key, nonce, plaintext, ad);
    },
    aeadDecrypt: (key: Uint8Array, nonce: Uint8Array, ciphertext: Uint8Array, ad: Uint8Array) => {
      rec.aeadKeys.push({ ad: ad.slice(), seen: seen(key) });
      const out = real.aeadDecrypt(key, nonce, ciphertext, ad);
      rec.opened.push({ ad: ad.slice(), seen: seen(out) });
      return out;
    },
  };
});

const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
const single = <T>(xs: T[], what: string): T => {
  if (xs.length !== 1) throw new Error(`expected exactly one ${what}, saw ${xs.length}`);
  return xs[0] as T;
};
const keyFor = (ad: Uint8Array): Seen => single(rec.aeadKeys.filter((k) => same(k.ad, ad)), `AEAD key for that AD`).seen;
const openedFor = (ad: Uint8Array): Seen => single(rec.opened.filter((k) => same(k.ad, ad)), `AEAD open for that AD`).seen;

function assertWiped(s: Seen, what: string) {
  expect(s.at.some((b) => b !== 0), `${what} was already all-zero when captured — nothing to prove`).toBe(true);
  expect(s.live.every((b) => b === 0), `${what} was not zeroed after use`).toBe(true);
}

/** The signing key is derived from the very seed array the identity keypair came from, and both are wiped. */
function assertSignSeedWiped(what: string) {
  const sign = single(rec.signSeeds, "signing-key seed");
  const box = single(rec.seeds, "identity seed");
  expect(sign.live === box.live, `${what}: the signing key must come from the same seed`).toBe(true);
  expect(same(sign.at, box.at), `${what}: same seed bytes`).toBe(true);
  assertWiped(sign, what);
}

function assertKept(s: Seen, what: string) {
  expect(same(s.live, s.at), `${what} must survive — the session owns it`).toBe(true);
  expect(s.live.every((b) => b === 0), `${what} is unexpectedly zero`).toBe(false);
}

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 }; // test-speed argon2id
const PASSWORD = "correct horse battery staple";

// The accounts are made on the live road (the signed test account): the old enrolment is closed.
type Enrolled = SignedEnrolled;
const enroll = (kdfParams: KdfParams = KDF) => signedEnroll({ email: "a@x.example", displayName: "a", password: PASSWORD, kdfParams });
// The real floor: the closed deriveAuthKey refuses there as below it.
const FLOOR: KdfParams = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const keysOf = (r: Enrolled): AccountKeys => ({
  kdfSalt: r.request.kdfSalt,
  kdfParams: r.request.kdfParams,
  wrappedUvk: r.request.wrappedUvk,
  encryptedIdentitySeed: r.request.encryptedIdentitySeed,
  identityPub: r.request.identityPub,
  escrowFingerprint: "",
});

describe("Account zeroization (audit H80, spec 01 §2)", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => rec.reset());

  it("enroll refuses before anything is derived: no MK, no identity seed, nothing sealed (old road fails closed)", async () => {
    const err = await Account.enroll({ inviteToken: "inv", email: "a@x.example", displayName: "a", password: PASSWORD, kdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
    expect(rec.argon, "enroll derives no MK").toHaveLength(0);
    expect(rec.seeds, "enroll makes no identity seed").toHaveLength(0);
    expect(rec.aeadKeys, "enroll seals nothing").toHaveLength(0);
  });

  it("unlock wipes the MK, wrapKey and identity seed and keeps the UVK", async () => {
    const r = await enroll();
    rec.reset();
    await Account.unlock(r.request.userId, PASSWORD, keysOf(r));
    expect(rec.argon.length, "unlock derives exactly one MK").toBe(1);
    assertWiped(single(rec.argon, "MK"), "MK");
    assertWiped(keyFor(adUvk(r.request.userId)), "wrapKey");
    assertWiped(single(rec.seeds, "identity seed"), "identity seed");
    assertSignSeedWiped("identity seed (signing-key derivation)");
    // The UVK came out of the wrappedUvk open and now belongs to the Account — kept.
    assertKept(openedFor(adUvk(r.request.userId)), "UVK");
  });

  it("a wrong password still wipes the MK and wrapKey", async () => {
    const r = await enroll();
    rec.reset();
    await expect(Account.unlock(r.request.userId, "not the password", keysOf(r))).rejects.toThrow(/wrong master password/);
    assertWiped(single(rec.argon, "MK (failed unlock)"), "MK (failed unlock)");
    assertWiped(keyFor(adUvk(r.request.userId)), "wrapKey (failed unlock)");
  });

  it("deriveAuthKey refuses before the KDF runs, at the floor as below it: no MK is derived (old road fails closed)", async () => {
    const r = await enroll();
    rec.reset();
    for (const params of [FLOOR, KDF]) {
      await expect(Account.deriveAuthKey(PASSWORD, r.request.kdfSalt, params)).rejects.toBeInstanceOf(OldSignInRoadClosedError);
    }
    expect(rec.argon, "no MK derived").toHaveLength(0);
  });

  it("the closed reauthAuthKey refuses before the KDF runs, for the right password as for a wrong one: no MK, no sign key", async () => {
    const r = await enroll();
    rec.reset();
    for (const pw of [PASSWORD, "not the password"]) {
      await expect(r.account.reauthAuthKey(pw)).rejects.toBeInstanceOf(OldSignInRoadClosedError);
    }
    expect(rec.argon, "no MK derived").toHaveLength(0);
    expect(rec.signSeeds, "no sign key derived").toHaveLength(0);
  });

  it("buildPasswordChange refuses before anything is derived and keeps the session's UVK (old road fails closed)", async () => {
    const r = await enroll();
    rec.reset();
    await expect(r.account.buildPasswordChange("a brand new master password", KDF)).rejects.toBeInstanceOf(OldSignInRoadClosedError);
    expect(rec.argon, "no new MK derived").toHaveLength(0);
    expect(rec.aeadKeys, "nothing sealed").toHaveLength(0);
    // The session goes on with the SAME keys: its account still unlocks under the old password, and still seals items.
    await expect(Account.unlock(r.request.userId, PASSWORD, keysOf(r))).resolves.toBeInstanceOf(Account);
    expect(r.account.encryptItem(r.account.personalVaultId, r.account.newItemId(), { type: "login", name: "kept" } as never).blob.length).toBeGreaterThan(0);
  });

  it("setupMemberRecovery refuses before a kit secret is made: nothing drawn, derived or sealed, and the session keeps its keys (old road fails closed)", async () => {
    const r = await enroll();
    const userId = r.request.userId;
    rec.reset();
    for (const key of ["", "an old sign-in key"]) {
      await expect(r.account.setupMemberRecovery(key)).rejects.toBeInstanceOf(OldSignInRoadClosedError);
    }
    expect(rec.draws, "no kit secret is drawn").toHaveLength(0);
    expect(rec.argon, "no MK derived").toHaveLength(0);
    expect(rec.signSeeds, "no sign key derived").toHaveLength(0);
    expect(rec.aeadKeys.filter((k) => same(k.ad, adRecovery(userId))), "no UVK sealed for a kit").toHaveLength(0);
    expect(rec.aeadKeys, "nothing sealed or opened").toHaveLength(0);
    // The session goes on with the SAME keys: its account still unlocks under its password, and still seals items.
    await expect(Account.unlock(userId, PASSWORD, keysOf(r))).resolves.toBeInstanceOf(Account);
    expect(r.account.encryptItem(r.account.personalVaultId, r.account.newItemId(), { type: "login", name: "kept" } as never).blob.length).toBeGreaterThan(0);
  });

  it("recover refuses before anything is opened or derived, and zeroes the kit secret it was handed (old road fails closed)", async () => {
    const r = await enroll();
    const userId = r.request.userId;
    const verify: RecoveryVerifyResponse = {
      userId,
      recoveryTicket: "opaque-ticket",
      recoveryWrappedUvk: r.request.memberRecovery.recoveryWrappedUvk,
      encryptedIdentitySeed: r.request.encryptedIdentitySeed,
      identityPub: r.request.identityPub,
    };
    rec.reset();
    expect(r.recoverySecret.every((b) => b === 0)).toBe(false);
    const err = await Account.recover({ recoverySecret: r.recoverySecret, verify, newPassword: "a brand new master password", newKdfParams: KDF }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(OldSignInRoadClosedError);
    expect(rec.argon, "recover derives no MK").toHaveLength(0);
    expect(rec.seeds, "recover opens no identity seed").toHaveLength(0);
    expect(rec.opened.filter((o) => same(o.ad, adRecovery(userId))), "recover opens no recovered UVK").toHaveLength(0);
    expect(rec.aeadKeys, "recover seals and opens nothing").toHaveLength(0);
    // The kit secret it was handed is dead.
    expect(r.recoverySecret.every((b) => b === 0)).toBe(true);
  });
});
