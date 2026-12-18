import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "./client";
import type { Refusal } from "./wireids";

/**
 * The client lives for the whole tab and serves one account after another. A vault store installs its handler of refused
 * ids when it is made and lets go of it at its close; an answer still on its way at that close may report refusals
 * afterwards. Those belong to the closed store's account, so no later store hears them (it may be another account's):
 * that account's next sync finds them again. Refusals reported at the next sign-in reach the first store of that session.
 */

const good = "0f8e2c1a-3b4d-4e5f-8a9b-0c1d2e3f4a5b";
const other = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
const KEYS = { kdfSalt: "s", kdfParams: { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 }, wrappedUvk: "w", encryptedIdentitySeed: "e", identityPub: "p", escrowFingerprint: "f" };
const resp = (body: unknown): Response =>
  ({ ok: true, status: 200, statusText: "200", json: async () => body, text: async () => JSON.stringify(body) }) as unknown as Response;
const session = { userId: good, deviceId: other, accessToken: "a", refreshToken: "r", isAdmin: false, accountKeys: { ...KEYS, personalWrap: { vaultId: `${good}|x`, wrappedVk: "w" } } };
const member = (userId: string) => ({ userId, email: "e", displayName: "d", role: "writer", identityPub: "p", addedAt: 0 });
const membersRefusal = { endpoint: "members", refused: [{ field: "userId", value: `${good}|x` }] };
type Got = { endpoint: string; refused: Refusal[] }[];
const handlerInto = (got: Got) => (endpoint: string, refused: Refusal[]) => void got.push({ endpoint, refused });

describe("refusals after a store has let go of the client", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("letting go sends nothing and takes the handler off only while it is still the one installed", () => {
    const fetch = vi.fn(async () => resp({}));
    vi.stubGlobal("fetch", fetch);
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const first = handlerInto([]);
    const newer = handlerInto([]);
    client.onRefusedIds = first;
    client.onRefusedIds = newer;
    client.dropOnRefusedIds(first);
    expect(client.onRefusedIds, "a newer handler stays").toBe(newer);
    client.dropOnRefusedIds(newer);
    expect(client.onRefusedIds, "its own handler goes").toBeUndefined();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("a refusal reported after the close reaches no store made later", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => resp([member(`${good}|x`), member(good)])));
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const first: Got = [];
    const onFirst = handlerInto(first);
    client.onRefusedIds = onFirst;
    client.dropOnRefusedIds(onFirst);
    expect((await client.vaultMembers(other)).map((m) => m.userId)).toEqual([good]);
    const later: Got = [];
    client.onRefusedIds = handlerInto(later);
    expect(first).toEqual([]);
    expect(later).toEqual([]);
  });

  it("a sign-in after the close still hands its own refusals to its store, and only those", async () => {
    const fetch = vi.fn(async () => resp([member(`${good}|x`), member(good)]));
    vi.stubGlobal("fetch", fetch);
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const onFirst = handlerInto([]);
    client.onRefusedIds = onFirst;
    client.dropOnRefusedIds(onFirst);
    await client.vaultMembers(other);
    fetch.mockImplementation(async () => resp(session));
    await client.register({} as never);
    const later: Got = [];
    client.onRefusedIds = handlerInto(later);
    expect(later).toEqual([{ endpoint: "register", refused: [{ field: "personalWrap.vaultId", value: `${good}|x` }] }]);
  });

  it("a session's pair installed after the close (the signed sign-in) starts keeping refusals again", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => resp([member(`${good}|x`), member(good)])));
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const onFirst = handlerInto([]);
    client.onRefusedIds = onFirst;
    client.dropOnRefusedIds(onFirst);
    await client.vaultMembers(other);
    client.useSessionTokens({ accessToken: "a2", refreshToken: "r2" });
    await client.vaultMembers(other);
    const later: Got = [];
    client.onRefusedIds = handlerInto(later);
    expect(later).toEqual([membersRefusal]);
  });

  it("before any store has been made, a refusal waits for the first one", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => resp([member(`${good}|x`), member(good)])));
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    await client.vaultMembers(other);
    const first: Got = [];
    client.onRefusedIds = handlerInto(first);
    expect(first).toEqual([membersRefusal]);
  });
});
