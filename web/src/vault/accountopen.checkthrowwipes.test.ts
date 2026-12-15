import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { AccountKeysV2 } from "../api/wire";
import { f3Accounts, honestGenesisB64, PERSONAL_VAULT, type RigAccount, servedKeys, USER } from "../crypto/accountf3rig.testkit";
import { adVkPersonal } from "../crypto/ad";
import { toB64 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { openAccount } from "./accountopen";

/**
 * An engine throw anywhere in the checks after the seed is open (the hash of the ML-KEM key, the genesis check, the
 * personal wrap) rejects the opening and leaves no key live: the UVK and the identity and signing private keys are
 * zeros, as they are when the account ID step throws.
 */

const ML_KEM_EK_BYTES = 1184;

const rec = vi.hoisted(() => ({
  privateKeys: [] as Uint8Array[],
  fail: null as null | "ekHash" | "genesis" | "wrap",
  reset() {
    this.privateKeys.length = 0;
    this.fail = null;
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
    sha256Sync: (data: Uint8Array) => {
      if (rec.fail === "ekHash" && data.length === ML_KEM_EK_BYTES) throw new Error("test: the hash engine failed");
      return real.sha256Sync(data);
    },
  };
});

vi.mock("../crypto/trust/genesis", async (importOriginal) => {
  const real = await importOriginal<typeof import("../crypto/trust/genesis")>();
  return {
    ...real,
    verifyGenesis: (...args: Parameters<typeof real.verifyGenesis>) => {
      if (rec.fail === "genesis") throw new Error("test: the signature engine failed");
      return real.verifyGenesis(...args);
    },
    personalWrapInForce: (...args: Parameters<typeof real.personalWrapInForce>) => {
      if (rec.fail === "wrap") throw new Error("test: the personal wrap engine failed");
      return real.personalWrapInForce(...args);
    },
  };
});

const zeros = (a: Uint8Array) => a.length > 0 && a.every((x) => x === 0);
let a: RigAccount;

beforeAll(async () => {
  await initSodium();
  [a] = f3Accounts() as [RigAccount];
});

beforeEach(() => rec.reset());

function bed() {
  const uvk = randomBytes(32);
  const vk = randomBytes(32);
  const wrappedVk = toB64(seal(uvk, vk, adVkPersonal(PERSONAL_VAULT, USER)));
  const keys: AccountKeysV2 = servedKeys(a, uvk, a.identityB64, honestGenesisB64(a, 3), { vaultId: PERSONAL_VAULT, wrappedVk });
  return { uvk, keys };
}

describe("an engine throw in the checks after the seed is open", () => {
  it.each([
    ["the ML-KEM key's hash", "ekHash"],
    ["the genesis check", "genesis"],
    ["the personal wrap", "wrap"],
  ] as const)("%s throws: the opening rejects and the UVK, identity and signing keys are zeros", async (_name, step) => {
    const { uvk, keys } = bed();
    rec.privateKeys.length = 0;
    rec.fail = step;
    await expect(openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", a.identityPub.slice(), () => false)).rejects.toThrow(/^test: /);
    expect(zeros(uvk), "uvk").toBe(true);
    expect(rec.privateKeys.length).toBe(2);
    expect(zeros(rec.privateKeys[0]!), "identity.privateKey").toBe(true);
    expect(zeros(rec.privateKeys[1]!), "signing.privateKey").toBe(true);
  });

  it("with no throw the same bed opens", async () => {
    const { uvk, keys } = bed();
    const r = await openAccount(USER, uvk, keys, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", a.identityPub.slice(), () => false);
    expect(r.kind).toBe("opened");
  });
});
