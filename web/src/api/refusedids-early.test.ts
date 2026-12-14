import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client";
import type { Refusal } from "./wireids";
import { DeviceIdentity, memoryStorage } from "./devicesecret";
import { BAD_RESPONSE, WireApi } from "./wireclient";
import { signedLoginAs } from "../testing/signedaccount.testkit";

/**
 * Security review 2026-10, branch A11 (c21, LOW): a malformed `personalWrap.vaultId` refused at login or register raised
 * no `bad-id` anomaly, because the store installs `onRefusedIds` only once it exists, after the session. The client now
 * keeps refusals reported while no handler is installed and hands them to the handler the moment one is.
 */

const good = "0f8e2c1a-3b4d-4e5f-8a9b-0c1d2e3f4a5b";
const other = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
const KEYS = { kdfSalt: "s", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 }, wrappedUvk: "w", encryptedIdentitySeed: "e", identityPub: "p", escrowFingerprint: "f" };
const resp = (body: unknown): Response =>
  ({ ok: true, status: 200, statusText: "200", json: async () => body, text: async () => JSON.stringify(body) }) as unknown as Response;
const session = { userId: good, deviceId: other, accessToken: "a", refreshToken: "r", isAdmin: false, accountKeys: { ...KEYS, personalWrap: { vaultId: `${good}|x`, wrappedVk: "w" } } };

describe("refusals before the store exists (A11 c21)", () => {
  afterEach(() => vi.unstubAllGlobals());

  // The live sign-in reads its answer through the strict decoder: a malformed personal wrap id makes the whole answer
  // unreadable, so it is refused outright and nothing reaches the handler. The early handover is shown on the account
  // keys read, the call a session's first unlock makes before the store exists.
  it("a sign-in whose answer names a malformed personal wrap id is refused whole, and reports nothing", async () => {
    const keys = (vaultId: string) => ({ kdfSalt: "c2FsdHNhbHRzYWx0c2FsdA", kdfParams: KEYS.kdfParams, wrappedUvk: "AQEAAA", encryptedIdentitySeed: "AQEAAA", identityPub: "dmn5TI1-jtERdRVMZoWG5QFr3LXPGreVJcHDayMnGio", recoveryConfirmed: true, personalWrap: { vaultId, wrappedVk: "AQEAAA" }, genesis: "YXZzAg" });
    const answer = (vaultId: string) => ({ userId: good, deviceId: other, accessToken: "a", refreshToken: "r", role: "member", totpEnrolled: false, mustEnrollTotp: false, accountKeys: keys(vaultId) });
    const login = (client: ApiClient) => signedLoginAs(new WireApi(client, new DeviceIdentity(memoryStorage())), "e@x.example", "d");
    // The same answer with a well-formed id is taken: only the id makes it unreadable.
    vi.stubGlobal("fetch", vi.fn(async () => resp(answer(other))));
    expect((await login(new ApiClient("http://server", null))).accountKeys.personalWrap?.vaultId).toBe(other);
    vi.stubGlobal("fetch", vi.fn(async () => resp(answer(`${good}|x`))));
    const client = new ApiClient("http://server", null);
    const err = await login(client).catch((e: unknown) => e);
    expect(err).toMatchObject({ code: BAD_RESPONSE });
    const got: Refusal[][] = [];
    client.onRefusedIds = (_endpoint, refused) => got.push(refused);
    expect(got).toEqual([]);
  });

  for (const call of ["accountKeys", "register"] as const) {
    it(`a refusal on ${call} reaches a handler installed afterwards, once`, async () => {
      vi.stubGlobal("fetch", vi.fn(async () => resp(call === "accountKeys" ? session.accountKeys : session)));
      const client = new ApiClient("http://server", call === "accountKeys" ? { accessToken: "a", refreshToken: "r" } : null);
      const keys = call === "accountKeys" ? await client.accountKeys() : (await client.register({} as never)).accountKeys;
      expect(keys.personalWrap ?? null).toBeNull();
      const got: { endpoint: string; refused: Refusal[] }[] = [];
      client.onRefusedIds = (endpoint, refused) => got.push({ endpoint, refused });
      expect(got).toEqual([{ endpoint: call, refused: [{ field: "personalWrap.vaultId", value: `${good}|x` }] }]);
      client.onRefusedIds = (endpoint, refused) => got.push({ endpoint, refused });
      expect(got).toHaveLength(1); // delivered once, not replayed to the next handler
    });
  }
});
