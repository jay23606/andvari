import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { AccountKeys } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { Account } from "./account";

/**
 * The check an export asks for: the master password is checked on this device the way the unlock checked it (the same
 * derivation and the same open of the wrapped account key, against the wrap the unlock opened), and nothing is sent.
 */

// The lowest cost the client's own bounds take: the check runs under the kept wrap's cost and refuses anything weaker.
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 3, memBytes: 64 * 1024 * 1024 };
const MASTER = "pw-a1";

async function unlocked(): Promise<Account> {
  const recovery = await testOperatorKey();
  const { request } = await signedEnroll({
    inviteToken: "test-invite",
    email: "u@example.com",
    displayName: "u",
    password: MASTER,
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek,
    recoveryFingerprint: recovery.fp,
  });
  const keys: AccountKeys = {
    kdfSalt: request.kdfSalt,
    kdfParams: request.kdfParams,
    wrappedUvk: request.wrappedUvk,
    encryptedIdentitySeed: request.encryptedIdentitySeed,
    identityPub: request.identityPub,
    escrowFingerprint: escrowOf(request).fingerprint,
  };
  return Account.unlock(request.userId, MASTER, keys);
}

type Check = (password: string) => Promise<string>;

describe("the master password check before an export, on this device", () => {
  beforeAll(async () => {
    await initSodium();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("proves the right password, refuses a wrong one, and sends nothing either way", async () => {
    const account = await unlocked();
    const fetchSpy = vi.fn(async () => {
      throw new Error("no request may leave");
    });
    vi.stubGlobal("fetch", fetchSpy);
    const check = (account as unknown as { checkPassword?: Check }).checkPassword;
    expect(check, "the account checks a password on this device").toBeTypeOf("function");
    expect(await check!.call(account, MASTER)).toBe("proven");
    expect(await check!.call(account, "pw-x9")).toBe("wrong_password");
    expect(await check!.call(account, "")).toBe("wrong_password");
    expect(fetchSpy).not.toHaveBeenCalled();
  }, 60_000);
});
