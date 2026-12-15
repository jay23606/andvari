import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AccountKeysV2 } from "../api/wire";
import { f3Accounts, honestGenesisB64, PERSONAL_VAULT, type RigAccount, servedKeys, USER } from "../crypto/accountf3rig.testkit";
import { adVkPersonal } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { AccountKem } from "../crypto/identityf3";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { openAccount } from "./accountopen";

/**
 * An account opening whose account ID step fails leaves no key live, and an opening reads the caller's inputs once,
 * before its first await: a caller that changes them while the ML-KEM key is being derived changes nothing.
 */

const rec = vi.hoisted(() => ({
  privateKeys: [] as Uint8Array[],
  kemKeys: [] as Uint8Array[],
  f3: null as null | "throws" | "noValue",
  during: null as null | (() => void),
  reset() {
    this.privateKeys.length = 0;
    this.kemKeys.length = 0;
    this.f3 = null;
    this.during = null;
  },
}));

vi.mock("../crypto/provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/provider")>();
  return {
    ...real,
    boxKeypairFromSeed: (seed: Uint8Array) => {
      const pair = real.boxKeypairFromSeed(seed);
      rec.privateKeys.push(pair.privateKey);
      return pair;
    },
    signKeypairFromSeed: (seed: Uint8Array) => {
      const pair = real.signKeypairFromSeed(seed);
      rec.privateKeys.push(pair.privateKey);
      return pair;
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
        const pair = await real.AccountKem.fromIdentitySeed(seed);
        rec.kemKeys.push(pair.privateKey);
        rec.during?.();
        return pair;
      },
    }),
    IdentityF3: Object.freeze({
      ...real.IdentityF3,
      compute: async (...args: Parameters<typeof real.IdentityF3.compute>) => {
        if (rec.f3 === "throws") throw new Error("test: the account ID derivation failed");
        if (rec.f3 === "noValue") return { kind: "malformed" } as const;
        return real.IdentityF3.compute(...args);
      },
    }),
  };
});

const zeros = (a: Uint8Array) => a.length > 0 && a.every((x) => x === 0);
let a: RigAccount;
let b: RigAccount;

beforeAll(async () => {
  await initSodium();
  [a, b] = f3Accounts() as [RigAccount, RigAccount];
});

beforeEach(() => rec.reset());

function bed() {
  const uvk = randomBytes(32);
  const vk = randomBytes(32);
  const otherVk = randomBytes(32);
  const wrapOf = (key: Uint8Array) => toB64(seal(uvk, key, adVkPersonal(PERSONAL_VAULT, USER)));
  const keys: AccountKeysV2 = servedKeys(a, uvk, a.identityB64, honestGenesisB64(a, 3), { vaultId: PERSONAL_VAULT, wrappedVk: wrapOf(vk) });
  return { uvk, vk, keys, otherWrap: wrapOf(otherVk) };
}

describe("the account ID step of an opening", () => {
  it.each([
    ["throws", "throws"],
    ["gives no F3 value", "noValue"],
  ] as const)("%s: the opening rejects and the UVK, identity and signing keys are zeros", async (_name, how) => {
    const { uvk, keys } = bed();
    rec.privateKeys.length = 0;
    rec.f3 = how;
    await expect(openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", a.identityPub.slice(), () => false)).rejects.toThrow();
    expect(zeros(uvk), "uvk").toBe(true);
    expect(rec.privateKeys.length).toBe(2);
    expect(zeros(rec.privateKeys[0]!), "identity.privateKey").toBe(true);
    expect(zeros(rec.privateKeys[1]!), "signing.privateKey").toBe(true);
  });

  it.each([
    ["throws", "throws"],
    ["gives no F3 value", "noValue"],
  ] as const)("%s: the account's ML-KEM decapsulation key is zeros too", async (_name, how) => {
    const { uvk, keys } = bed();
    rec.f3 = how;
    await expect(openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", a.identityPub.slice(), () => false)).rejects.toThrow();
    expect(rec.kemKeys.length).toBe(1);
    expect(zeros(rec.kemKeys[0]!), "kem.privateKey").toBe(true);
  });
});

describe("an opening keeps the account's ML-KEM pair", () => {
  it("the opened account holds the pair its identity seed derives, the decapsulation key live", async () => {
    const { uvk, keys } = bed();
    const r = await openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", a.identityPub.slice(), () => false);
    expect(r.kind).toBe("opened");
    if (r.kind !== "opened") return;
    const kem = r.account.kem;
    expect(kem, "the account's ML-KEM pair").toBeDefined();
    expect(kem!.publicKey).toEqual(a.ek);
    const fromSeed = await AccountKem.fromIdentitySeed(a.seed);
    expect(kem!.privateKey).toEqual(fromSeed.privateKey);
    expect(zeros(kem!.privateKey), "the decapsulation key is live").toBe(false);
  });
});

describe("an opening reads the caller's inputs once, before the ML-KEM derivation", () => {
  it.each([
    ["the known identity key's bytes", (_k: AccountKeysV2, known: Uint8Array) => known.fill(0)],
    ["the served identity key", (k: AccountKeysV2) => Object.assign(k, { identityPub: b.identityB64 })],
    ["the served genesis", (k: AccountKeysV2) => Object.assign(k, { genesis: honestGenesisB64(b, 3) })],
    ["the served personal wrap", (k: AccountKeysV2, _known: Uint8Array, otherWrap: string) => Object.assign(k.personalWrap!, { wrappedVk: otherWrap })],
  ] as const)("%s changed during the derivation: the account opens as served", async (_name, change) => {
    const { uvk, vk, keys, otherWrap } = bed();
    const known = a.identityPub.slice();
    rec.during = () => {
      change(keys, known, otherWrap);
    };
    const r = await openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", known, () => false);
    expect(r.kind).toBe("opened");
    if (r.kind !== "opened") return;
    expect(r.account.accountId).toBe(a.shortForm);
    expect(r.account.personalVaultId).toBe(PERSONAL_VAULT);
    expect(r.account.personalVk).toEqual(vk);
  });
});
