import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { WebPin } from "./pinstore";
import { buildRegistration } from "./registration";

/**
 * A sign-up whose account key derivation throws registers nothing and leaves no secret live: the vault key (UVK),
 * the identity seed, the personal vault's key, the joint signing key and both password keys (the sign-in key's
 * secret and the wrap key) are all zeros when
 * buildRegistration rejects, whichever of the three derivations after the seed threw (the ML-KEM pair from the
 * seed, the account ID over the two public keys, the genesis' kemKey).
 */

const rec = vi.hoisted(() => ({
  random32: [] as Uint8Array[],
  signing: [] as Uint8Array[],
  signSeeds: [] as { live: Uint8Array; atCall: Uint8Array }[],
  passwordKeys: [] as Uint8Array[],
  fail: null as null | "kem" | "accountId" | "kemKey",
  reset() {
    this.random32.length = 0;
    this.signing.length = 0;
    this.signSeeds.length = 0;
    this.passwordKeys.length = 0;
    this.fail = null;
  },
}));

vi.mock("../crypto/provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/provider")>();
  return {
    ...real,
    randomBytes: (n: number) => {
      const out = real.randomBytes(n);
      if (n === 32) rec.random32.push(out);
      return out;
    },
    signKeypairFromSeed: (seed: Uint8Array) => {
      rec.signSeeds.push({ live: seed, atCall: seed.slice() });
      const pair = real.signKeypairFromSeed(seed);
      rec.signing.push(pair.privateKey);
      return pair;
    },
  };
});

vi.mock("../crypto/keys", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/keys")>();
  return {
    ...real,
    authKey: async (mk: Uint8Array) => {
      const out = await real.authKey(mk);
      rec.passwordKeys.push(out);
      return out;
    },
    authSignKeypair: async (mk: Uint8Array) => {
      const pair = await real.authSignKeypair(mk);
      rec.passwordKeys.push(pair.privateKey);
      return pair;
    },
    wrapKey: async (mk: Uint8Array) => {
      const out = await real.wrapKey(mk);
      rec.passwordKeys.push(out);
      return out;
    },
  };
});

vi.mock("../crypto/identityf3", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/identityf3")>();
  return {
    ...real,
    AccountKem: Object.freeze({
      ...real.AccountKem,
      fromIdentitySeed: async (seed: Uint8Array) => {
        if (rec.fail === "kem") throw new Error("test: the ML-KEM derivation failed");
        return real.AccountKem.fromIdentitySeed(seed);
      },
    }),
    IdentityF3: Object.freeze({
      ...real.IdentityF3,
      compute: async (...args: Parameters<typeof real.IdentityF3.compute>) => {
        if (rec.fail === "accountId") throw new Error("test: the account ID derivation failed");
        return real.IdentityF3.compute(...args);
      },
    }),
  };
});

vi.mock("../crypto/trust/genesis", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/trust/genesis")>();
  return {
    ...real,
    kemKeyOf: (ek: Uint8Array) => {
      if (rec.fail === "kemKey") throw new Error("test: the kemKey was refused");
      return real.kemKeyOf(ek);
    },
  };
});

const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const PIN = { instanceId: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee" } as unknown as WebPin;
const zeros = (a: Uint8Array) => a.length > 0 && a.every((x) => x === 0);

beforeAll(async () => {
  await initSodium();
});

beforeEach(() => rec.reset());

describe("a derivation that throws during sign-up wipes every secret", () => {
  it.each([
    ["the ML-KEM pair from the seed", "kem"],
    ["the account ID", "accountId"],
    ["the genesis kemKey", "kemKey"],
  ] as const)("%s throws: nothing is returned and every secret is zeros", async (_name, step) => {
    rec.fail = step;
    await expect(
      buildRegistration({
        email: "alice@example.org", displayName: "Alice", password: "pw-a1", kdfParams: KDF, signupTicket: "t", pin: PIN,
        ageConfirmed: true, device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1763164800000,
      }),
    ).rejects.toThrow(/^test: /);
    // The first three 32-byte random values are, in order, the UVK, the identity seed and the personal vault's key.
    expect(rec.random32.length).toBeGreaterThanOrEqual(3);
    const [uvk, seed, vk] = rec.random32;
    expect(zeros(uvk!), "uvk").toBe(true);
    expect(zeros(seed!), "seed").toBe(true);
    expect(zeros(vk!), "vk").toBe(true);
    // Two Ed25519 pairs are made from seeds: first the password's sign-in key (spec 01 §2), then the joint signing key.
    expect(rec.signing.length).toBe(2);
    expect(zeros(rec.signing[0]!), "sign-in key").toBe(true);
    expect(zeros(rec.signing[1]!), "signingSecret").toBe(true);
    expect(rec.passwordKeys.length).toBe(2);
    expect(rec.passwordKeys[0]).toBe(rec.signing[0]);
    expect(zeros(rec.passwordKeys[0]!), "sign-in key").toBe(true);
    expect(zeros(rec.passwordKeys[1]!), "wrapKey").toBe(true);
    // The sign-in key's seed (authSignSeed, the first seed handed to signKeypairFromSeed) held key bytes when its pair
    // was made and is zeros now: only authSignKeypair's wipe can make the two differ.
    expect(rec.signSeeds.length).toBe(2);
    expect(rec.signSeeds[1]!.live).toBe(seed);
    const signIn = rec.signSeeds[0]!;
    expect(signIn.live.length).toBe(32);
    expect(zeros(signIn.atCall), "sign-in seed at the call").toBe(false);
    expect(zeros(signIn.live), "sign-in seed").toBe(true);
  });
});
