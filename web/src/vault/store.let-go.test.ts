import { setFlagsFromString } from "node:v8";
import { runInNewContext } from "node:vm";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { Account } from "./account";
import { askPlaceOf } from "./askgate";
import { NullCache, type VaultCache } from "./idbcache";
import { VaultStore } from "./store";

/**
 * The client and the offline copy's database outlive a vault store: the lock screen signs in again with them, and the
 * next account's store is made over them. A store installs a handler on each when it is made; at its close both go,
 * each only while it is still the one installed, so a newer store keeps its own and the closed store (with all it
 * holds, the ask's gate included) is not kept alive through them.
 */

const good = "0f8e2c1a-3b4d-4e5f-8a9b-0c1d2e3f4a5b";
const other = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
const resp = (body: unknown): Response =>
  ({ ok: true, status: 200, statusText: "200", json: async () => body, text: async () => JSON.stringify(body) }) as unknown as Response;
const member = (userId: string) => ({ userId, email: "e", displayName: "d", role: "writer", identityPub: "p", addedAt: 0 });

/** The account a store is made for: only what making, closing and a notice of the store read of it. */
const accountOf = (userId: string): Account => ({ userId, newItemId: () => crypto.randomUUID(), checkPassword: async () => "wrong_password" }) as unknown as Account;

function storeOver(client: ApiClient, copy: VaultCache, userId = good): VaultStore {
  return new VaultStore(client, accountOf(userId), copy, undefined, undefined, askPlaceOf(memoryStorage()));
}

// A full collection on demand, without a flag on the test runner's command line.
setFlagsFromString("--expose-gc");
const fullGc = runInNewContext("gc") as () => void;

type Watch = { gone: boolean };
const finalized = new FinalizationRegistry<Watch>((w) => {
  w.gone = true;
});

/** Whether the watched object is collected: full collections between turns of the event loop, at most ten. */
async function collected(w: Watch): Promise<boolean> {
  for (let i = 0; i < 10 && !w.gone; i++) {
    fullGc();
    await new Promise((r) => setTimeout(r, 10));
  }
  return w.gone;
}

/** A store made over [client] and [copy] and closed at once; what comes back only watches it and its gate. */
function closedStore(client: ApiClient, copy: VaultCache): { store: Watch; gate: Watch } {
  const store = storeOver(client, copy);
  const watches = { store: { gone: false }, gate: { gone: false } };
  finalized.register(store, watches.store);
  finalized.register(store.askGate, watches.gate);
  store.close();
  return watches;
}

describe("a closed vault store lets go of the client and the copy's database", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("its close takes both handlers off", () => {
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const copy: VaultCache = new NullCache();
    const store = storeOver(client, copy);
    expect(client.onRefusedIds, "the store's handler of refused ids is installed").toBeTypeOf("function");
    expect(copy.onClosed, "the store's handler of the copy's close is installed").toBeTypeOf("function");
    store.close();
    expect(client.onRefusedIds, "the client holds no handler of the closed store").toBeUndefined();
    expect(copy.onClosed, "the copy holds no handler of the closed store").toBeUndefined();
  });

  it("a newer store's handlers stay where an older store closes after it was made", () => {
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const copy: VaultCache = new NullCache();
    const older = storeOver(client, copy);
    const newer = storeOver(client, copy, other);
    const refused = client.onRefusedIds;
    const onClosed = copy.onClosed;
    older.close();
    expect(client.onRefusedIds).toBe(refused);
    expect(copy.onClosed).toBe(onClosed);
    newer.close();
    expect(client.onRefusedIds).toBeUndefined();
    expect(copy.onClosed).toBeUndefined();
  });

  it("a second close changes nothing of a store made after the first", () => {
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const copy: VaultCache = new NullCache();
    const older = storeOver(client, copy);
    older.close();
    const newer = storeOver(client, copy, other);
    const refused = client.onRefusedIds;
    older.close();
    expect(client.onRefusedIds).toBe(refused);
    expect(copy.onClosed).toBeTypeOf("function");
    newer.close();
  });

  it("the closed store and its ask's gate are collected while the client and the copy live on", async () => {
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const copy: VaultCache = new NullCache();
    const watched = closedStore(client, copy);
    expect(await collected(watched.gate), "nothing keeps the closed store's gate alive").toBe(true);
    expect(await collected(watched.store), "nothing keeps the closed store alive").toBe(true);
    expect(client.baseUrl).toBe("http://server");
    expect(copy.durable).toBe(false);
  });

  it("a refusal reported after the close (an answer still on its way) reaches no store of the next session", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => resp([member(`${good}|x`), member(good)])));
    const client = new ApiClient("http://server", { accessToken: "a", refreshToken: "r" });
    const copy: VaultCache = new NullCache();
    const answer = client.vaultMembers(other);
    storeOver(client, copy).close();
    expect((await answer).map((m) => m.userId)).toEqual([good]);
    const next = storeOver(client, new NullCache(), other);
    expect(next.notices().filter((n) => n.kind === "bad-id"), "the next store heard nothing of it").toEqual([]);
    next.close();
  });
});
