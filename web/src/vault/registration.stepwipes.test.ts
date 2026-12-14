import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { WebPin } from "./pinstore";
import { buildRegistration } from "./registration";

/**
 * A sign-up that fails at any step leaves no key it made live: the identity private key when the signing pair cannot
 * be made from the seed, the password's sign-in key when its wrap key cannot be derived, and the kit's recovery secret
 * when sealing the request fails after the kit was made, and the password's keys with every key already drawn when the
 * random source fails. On success the UVK and the kit's recovery secret are handed over live.
 *
 * The password's keys recorded are the sign-in key's 64-byte secret (spec 01 §2, made from the master key before
 * any random draw) and, should a step ever derive it again, the old auth key; the sign-in key's pair is made by the
 * same signKeypairFromSeed as the joint signing pair, so "signing" fails only the pair made from the identity seed.
 */

const rec = vi.hoisted(() => ({
  random32: [] as Uint8Array[],
  identity: [] as Uint8Array[],
  passwordKeys: [] as Uint8Array[],
  signSeeds: [] as { live: Uint8Array; atCall: Uint8Array }[],
  wrapKeys: [] as Uint8Array[],
  kitSecrets: [] as Uint8Array[],
  fail: null as null | "signing" | "wrapKey" | "sealAfterKit",
  sealFails: false,
  failAtDraw: 0,
  reset() {
    this.random32.length = 0;
    this.identity.length = 0;
    this.passwordKeys.length = 0;
    this.signSeeds.length = 0;
    this.wrapKeys.length = 0;
    this.kitSecrets.length = 0;
    this.fail = null;
    this.sealFails = false;
    this.failAtDraw = 0;
  },
}));

vi.mock("../crypto/provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/provider")>();
  return {
    ...real,
    randomBytes: (n: number) => {
      if (n === 32 && rec.failAtDraw === rec.random32.length + 1) throw new Error("test: the random source failed");
      const out = real.randomBytes(n);
      if (n === 32) rec.random32.push(out);
      return out;
    },
    boxKeypairFromSeed: (seed: Uint8Array) => {
      const pair = real.boxKeypairFromSeed(seed);
      rec.identity.push(pair.privateKey);
      return pair;
    },
    signKeypairFromSeed: (seed: Uint8Array) => {
      rec.signSeeds.push({ live: seed, atCall: seed.slice() });
      // The second 32-byte draw is the identity seed (the first is the UVK).
      if (rec.fail === "signing" && seed === rec.random32[1]) throw new Error("test: the signing pair could not be made");
      return real.signKeypairFromSeed(seed);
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
      if (rec.fail === "wrapKey") throw new Error("test: the wrap key derivation failed");
      const out = await real.wrapKey(mk);
      rec.wrapKeys.push(out);
      return out;
    },
  };
});

vi.mock("../crypto/member-recovery", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/member-recovery")>();
  return {
    ...real,
    generate: async (...args: Parameters<typeof real.generate>) => {
      const piece = await real.generate(...args);
      rec.kitSecrets.push(piece.recoverySecret);
      if (rec.fail === "sealAfterKit") rec.sealFails = true;
      return piece;
    },
  };
});

vi.mock("../crypto/envelope", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/envelope")>();
  return {
    ...real,
    seal: (...args: Parameters<typeof real.seal>) => {
      if (rec.sealFails) throw new Error("test: sealing failed");
      return real.seal(...args);
    },
  };
});

const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const PIN = { instanceId: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee" } as unknown as WebPin;
const zeros = (a: Uint8Array) => a.length > 0 && a.every((x) => x === 0);

const register = () =>
  buildRegistration({
    email: "alice@example.org", displayName: "Alice", password: "pw-a1", kdfParams: KDF, signupTicket: "t", pin: PIN,
    ageConfirmed: true, device: { platform: "web", name: "x", deviceSecret: "A".repeat(43) }, nowMs: 1763164800000,
  });

beforeAll(async () => {
  await initSodium();
});

beforeEach(() => rec.reset());

describe("a sign-up step that fails wipes the keys made before it", () => {
  it("the signing pair cannot be made: the identity private key is zeros", async () => {
    rec.fail = "signing";
    await expect(register()).rejects.toThrow(/^test: /);
    expect(rec.identity.length).toBe(1);
    expect(zeros(rec.identity[0]!), "identity.privateKey").toBe(true);
    expect(rec.passwordKeys.length).toBe(1);
    expect(zeros(rec.passwordKeys[0]!), "sign-in key").toBe(true);
  });

  it("the wrap key cannot be derived: the sign-in key is zeros", async () => {
    rec.fail = "wrapKey";
    await expect(register()).rejects.toThrow(/^test: /);
    expect(rec.passwordKeys.length).toBe(1);
    expect(zeros(rec.passwordKeys[0]!), "sign-in key").toBe(true);
  });

  it("sealing fails after the kit was made: the recovery secret and the UVK are zeros", async () => {
    rec.fail = "sealAfterKit";
    await expect(register()).rejects.toThrow(/^test: /);
    expect(rec.kitSecrets.length).toBe(1);
    expect(zeros(rec.kitSecrets[0]!), "recoverySecret").toBe(true);
    expect(rec.random32.length).toBeGreaterThanOrEqual(1);
    expect(zeros(rec.random32[0]!), "uvk").toBe(true);
  });

  it("with no failure the kit's recovery secret is handed over live", async () => {
    const r = await register();
    expect(rec.kitSecrets.length).toBe(1);
    expect(zeros(r.recoverySecret)).toBe(false);
    expect(rec.random32[0]).toBe(r.uvk);
    expect(zeros(r.uvk), "uvk").toBe(false);
  });

  // The first three 32-byte draws are the UVK, the identity seed and the personal vault key.
  it.each([1, 2, 3])("random draw %i fails: the password's keys and every key drawn before it are zeros", async (n) => {
    rec.failAtDraw = n;
    await expect(register()).rejects.toThrow(/^test: /);
    expect(rec.passwordKeys.length).toBe(1);
    expect(zeros(rec.passwordKeys[0]!), "sign-in key").toBe(true);
    expect(rec.wrapKeys.length).toBe(1);
    expect(zeros(rec.wrapKeys[0]!), "wrapKey").toBe(true);
    expect(rec.random32.length).toBe(n - 1);
    rec.random32.forEach((drawn, i) => expect(zeros(drawn), `draw ${i + 1}`).toBe(true));
  });

  // The sign-in key's seed (authSignSeed) is the first seed handed to signKeypairFromSeed, made from the master key
  // before any random draw. It held key bytes when its pair was made and is zeros afterwards, whether the sign-up went
  // through or failed at a later step: only authSignKeypair's wipe can make the two differ.
  it.each(["none", "signing", "wrapKey", "sealAfterKit", "draw1"] as const)("the sign-in key's seed is zeros once its pair is made (failure: %s)", async (failure) => {
    if (failure === "draw1") rec.failAtDraw = 1;
    else if (failure !== "none") rec.fail = failure;
    if (failure === "none") await register();
    else await expect(register()).rejects.toThrow(/^test: /);
    expect(rec.signSeeds.length).toBeGreaterThanOrEqual(1);
    const signIn = rec.signSeeds[0]!;
    expect(rec.random32).not.toContain(signIn.live);
    expect(signIn.live.length).toBe(32);
    expect(zeros(signIn.atCall), "sign-in seed at the call").toBe(false);
    expect(zeros(signIn.live), "sign-in seed").toBe(true);
  });
});
