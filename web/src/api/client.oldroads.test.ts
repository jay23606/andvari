import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient, ApiError, OLD_SIGN_IN_KEY } from "./client";
import type { KdfParams } from "./types";

// The old roads of ApiClient whose bodies carry a key of the old sign-in form: each refuses before anything is
// sent, with the one fixed refusal, and the server stand-in sees no request at all.

afterEach(() => vi.unstubAllGlobals());

function stub(): { calls: string[] } {
  const calls: string[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string | URL) => {
      calls.push(String(url));
      return { ok: true, status: 200, statusText: "200", text: async () => "{}", json: async () => ({}) } as unknown as Response;
    }),
  );
  return { calls };
}

const client = () => new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
const KDF = { v: 1, alg: "argon2id", ops: 3, memBytes: 67108864 } as KdfParams;

const ROADS: [string, (c: ApiClient) => Promise<unknown>][] = [
  ["recoverySelfVerify", (c) => c.recoverySelfVerify("alice@example.org", "a2V5")],
  ["recoverySelfCommit", (c) => c.recoverySelfCommit({ recoveryTicket: "t", newAuthKey: "a2V5", newKdfSalt: "c2FsdA", newKdfParams: KDF, newWrappedUvk: "dXZr" } as never)],
  ["recoverySelfSetup", (c) => c.recoverySelfSetup({ currentAuthKey: "a2V5", memberRecovery: { recoveryWrappedUvk: "dXZr", recoveryAuthKey: "a2V5" } } as never)],
  ["changePassword", (c) => c.changePassword({ currentAuthKey: "a2V5", newAuthKey: "a2V5", newKdfSalt: "c2FsdA", newKdfParams: KDF, newWrappedUvk: "dXZr" } as never)],
];

describe("ApiClient old roads that would carry an old sign-in key", () => {
  for (const [name, call] of ROADS) {
    it(`${name} refuses before anything is sent`, async () => {
      const seen = stub();
      const c = client();
      const err = await call(c).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(ApiError);
      expect(err).toMatchObject({ status: 0, code: OLD_SIGN_IN_KEY });
      expect(seen.calls).toEqual([]);
      // Nothing held changes on the way: the session's tokens are the ones it had.
      expect(c.getTokens()).toEqual({ accessToken: "a", refreshToken: "r" });
    });
  }
});
