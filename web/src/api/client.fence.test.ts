import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient, type Tokens } from "./client";
import { DeviceIdentity, memoryStorage } from "./devicesecret";
import { UnreadableAnswerError, WireApi } from "./wireclient";
import { KdfPolicyError } from "../crypto/keys";
import { signedLoginAs } from "../testing/signedaccount.testkit";

/**
 * H1 (spec 05 T1): the web client rejects SERVER-SUPPLIED KDF params outside the sanity fence at the
 * response boundary (prelogin / login+register session / client-policy / account keys) BEFORE any
 * argon2id derives under them — a hostile/misconfigured server can neither weaken the master-password
 * KDF nor DoS it. The fence lives in client.ts, never in masterKey (the vectors derive below the
 * floor). Fence numbers mirror core KdfUpgrade + extension crypto.ts. Also pins the R2 closure:
 * a weakened client-policy can no longer reach buildPasswordChange because the fetch itself throws.
 */

const WEAK = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 }; // libsodium minimum
const FLOOR = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 }; // at-floor default — must pass
const CEIL = { v: 1, alg: "argon2id13", ops: 3, memBytes: 2_147_483_648 }; // 2 GiB > the 1 GiB ceiling
const TOKENS: Tokens = { accessToken: "at", refreshToken: "rt" };

const jsonResp = (body: unknown): Response =>
  ({ ok: true, status: 200, statusText: "200", json: async () => body, text: async () => JSON.stringify(body) }) as unknown as Response;

const stub = (body: unknown) => vi.stubGlobal("fetch", vi.fn(async () => jsonResp(body)));

const acct = (kdfParams: unknown) => ({ kdfSalt: "AA", kdfParams, wrappedUvk: "AA", encryptedIdentitySeed: "AA", identityPub: "AA", escrowFingerprint: "AA" });
// The session a sign-in answers on the live road (the signed login), in its full shape, served as JSON.
const U = "11111111-1111-4111-8111-111111111111";
const keysV2 = (kdfParams: unknown) => ({
  kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", kdfParams, wrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA",
  identityPub: "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio", recoveryConfirmed: true, personalWrap: { vaultId: U, wrappedVk: "AQEAAA" }, genesis: "YXZzAg",
});
const session = (kdfParams: unknown) => ({ userId: U, deviceId: "d0000000-0000-4000-8000-000000000001", accessToken: "s-at", refreshToken: "s-rt", accountKeys: keysV2(kdfParams), role: "member", totpEnrolled: false, mustEnrollTotp: false });
const stubSession = (kdfParams: unknown) =>
  vi.stubGlobal("fetch", vi.fn(async () => new Response(JSON.stringify(session(kdfParams)), { status: 200, headers: { "Content-Type": "application/json" } })));
/** A sign-in on the live road through a client whose token hook is [onTokens]. */
const signIn = (onTokens: (t: Tokens | null) => void) => signedLoginAs(new WireApi(new ApiClient("http://s", undefined, onTokens), new DeviceIdentity(memoryStorage())), "a@b.c", "dev");

describe("H1 client-side KDF fence", () => {
  afterEach(() => vi.restoreAllMocks());

  it("rejects a weakened prelogin before any argon2id", async () => {
    stub({ kdfSalt: "AA", kdfParams: WEAK });
    await expect(new ApiClient("http://s").prelogin("a@b.c")).rejects.toBeInstanceOf(KdfPolicyError);
  });

  it("rejects a prelogin whose kdfParams OMITS ops/memBytes (non-numeric JS bypass guard)", async () => {
    stub({ kdfSalt: "AA", kdfParams: { v: 1, alg: "argon2id13" } });
    await expect(new ApiClient("http://s").prelogin("a@b.c")).rejects.toBeInstanceOf(KdfPolicyError);
  });

  it("spec 01 §7, the whole fence: a cost that is not whole, or a memory cost that is not a whole number of KiB, is refused at every response that serves one, as the server's fault", async () => {
    for (const kdfParams of [{ ...FLOOR, memBytes: FLOOR.memBytes + 512 }, { ...FLOOR, ops: 3.5 }, { ...FLOOR, memBytes: FLOOR.memBytes + 0.5 }]) {
      stub({ kdfSalt: "AA", kdfParams });
      const pre = await new ApiClient("http://s").prelogin("a@b.c").catch((e: unknown) => e);
      expect(pre, JSON.stringify(kdfParams)).toBeInstanceOf(KdfPolicyError);
      expect((pre as KdfPolicyError).code).toBe("kdf_not_whole");
      stub({ minVersion: {}, kdfParams });
      await expect(new ApiClient("http://s").clientPolicy()).rejects.toBeInstanceOf(KdfPolicyError);
      stub(acct(kdfParams));
      await expect(new ApiClient("http://s", TOKENS).accountKeys()).rejects.toBeInstanceOf(KdfPolicyError);
      stubSession(kdfParams);
      const onTokens = vi.fn();
      // The live sign-in reads its answer in full first: a cost that is not a whole number is refused there, as an
      // answer of the wrong shape (the server's fault, nothing held); a whole number that is not a whole number of KiB
      // reaches the fence.
      const whole = Number.isInteger(kdfParams.ops) && Number.isInteger(kdfParams.memBytes);
      await expect(signIn(onTokens), JSON.stringify(kdfParams)).rejects.toBeInstanceOf(whole ? KdfPolicyError : UnreadableAnswerError);
      expect(onTokens).not.toHaveBeenCalled();
    }
  });

  it("accepts the honest at-floor default", async () => {
    stub({ kdfSalt: "AA", kdfParams: FLOOR });
    await expect(new ApiClient("http://s").prelogin("a@b.c")).resolves.toMatchObject({ kdfParams: { memBytes: 67_108_864 } });
  });

  it("rejects an over-ceiling client-policy (closes the export/password-change reuse paths)", async () => {
    stub({ minVersion: {}, kdfParams: CEIL });
    await expect(new ApiClient("http://s").clientPolicy()).rejects.toBeInstanceOf(KdfPolicyError);
  });

  it("refuses a weakened login session BEFORE installing tokens", async () => {
    stubSession(WEAK);
    const onTokens = vi.fn();
    await expect(signIn(onTokens)).rejects.toBeInstanceOf(KdfPolicyError);
    expect(onTokens).not.toHaveBeenCalled(); // never installed the stolen/weak session
  });

  it("tolerates an account-keys body with no kdfParams (the refresh-mock contract)", async () => {
    stub({});
    await expect(new ApiClient("http://s", TOKENS).accountKeys()).resolves.toEqual({});
  });
});
