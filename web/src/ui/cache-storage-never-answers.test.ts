import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { openVaultCache } from "../vault/idbcache";
import { markRestoreStop, resetRestoreStopHoldsForTest, restoreStopped } from "../vault/restorestop";
import { deleteAccountHere, forgetServerHere, signOutHere } from "../webCacheSeam";
import { memoryWebStorage } from "../webcache.testkit";
import { copyAtUnlock } from "./opensession";
import { markAt } from "./restorestop.testkit";
import {
  CACHE_STORAGE_WAIT_MS,
  emptyBrowserCaches,
  loadSession,
  offlineCopyExists,
  saveSession,
  WIPE_OWED_PREFIX,
  wipeIsOwed,
  wipeVaultCache,
} from "./session";
import { useTabLocks, webLockRegistry } from "./weblocks.testkit";

/**
 * A browser whose Cache Storage never answers (every call stays pending, as in a profile whose storage is stuck) still
 * ends every session and opens every vault: emptying Cache Storage is waited for only a short time, the offline copy's
 * own wipe is made all the same, and its owed mark follows only the copy. A `caches` that throws when it is read
 * (a sandboxed document) is a browser without Cache Storage.
 */

const ORIGIN = "https://vault.example.org";
const g = globalThis as { indexedDB?: IDBFactory };

/** A Cache Storage none of whose calls ever settles. */
function silentCacheStorage(): CacheStorage {
  const never = () => new Promise<never>(() => {});
  return { keys: never, delete: never, open: never, has: never, match: never } as unknown as CacheStorage;
}

/**
 * [p]'s value, or "still waiting" when it has not settled after [ms]: by default the end's own wait for Cache Storage
 * and one second more for the rest of the flow, so a wait that grew past its bound shows here.
 */
async function within<T>(p: Promise<T>, ms = CACHE_STORAGE_WAIT_MS + 1_000): Promise<T | "still waiting"> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<"still waiting">((resolve) => {
    timer = setTimeout(() => resolve("still waiting"), ms);
  });
  try {
    return await Promise.race([p, late]);
  } finally {
    clearTimeout(timer);
  }
}

let userId = "";
let locksBack: () => void = () => {};
let cachesBefore: PropertyDescriptor | undefined;

/** [userId]'s offline copy, made here and closed. */
async function aCopy(): Promise<void> {
  const cache = await openVaultCache(userId);
  cache.close();
  expect(await offlineCopyExists(userId), "the rig: the copy is there").toBe(true);
}

/** A tab of [userId]'s session on this browser: its record, and a client that holds the same pair. */
function signedInTab(): ApiClient {
  const tokens = { accessToken: "a", refreshToken: "r" };
  saveSession({ baseUrl: ORIGIN, userId, personalVaultId: crypto.randomUUID(), email: "alice@example.com", tokens });
  const client = new ApiClient(ORIGIN);
  client.boundUserId = userId;
  client.setTokens(tokens);
  return client;
}

/** A server that answers every request with a plain 200. */
function answeringServer(): void {
  vi.stubGlobal("fetch", async () => new Response("ok", { status: 200, headers: { "Content-Type": "text/plain" } }));
}

beforeAll(async () => {
  await initSodium();
});

beforeEach(() => {
  cachesBefore = Object.getOwnPropertyDescriptor(globalThis, "caches");
  g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", memoryWebStorage());
  vi.stubGlobal("sessionStorage", memoryWebStorage());
  locksBack = useTabLocks(webLockRegistry().tab());
  userId = crypto.randomUUID();
});

afterEach(() => {
  vi.unstubAllGlobals();
  Reflect.deleteProperty(globalThis, "caches");
  if (cachesBefore !== undefined) Object.defineProperty(globalThis, "caches", cachesBefore);
  locksBack();
  locksBack = () => {};
  resetRestoreStopHoldsForTest();
});

describe("Cache Storage that never answers", () => {
  it("an unlock of an account whose copy's wipe is still owed finishes, with the wipe made", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
    await aCopy();
    localStorage.setItem(WIPE_OWED_PREFIX + userId, "1");
    expect(wipeIsOwed(userId), "the rig: the wipe is owed").toBe(true);
    const r = await within(copyAtUnlock(userId));
    expect(r).not.toBe("still waiting");
    expect(wipeIsOwed(userId), "the copy's wipe was made, so it is no longer owed").toBe(false);
  }, 60_000);

  it("the person's sign-out finishes, and the session and the copy go", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    answeringServer();
    await aCopy();
    const client = signedInTab();
    expect(await within(signOutHere(client, userId))).toBe(true);
    expect(loadSession()).toBeNull();
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);

  it("a deletion of the account the server confirmed finishes, and the session and the copy go", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    answeringServer();
    await aCopy();
    signedInTab();
    expect(await within(deleteAccountHere(userId, "alice@example.com"))).toBeUndefined();
    expect(loadSession()).toBeNull();
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);

  it("Forget this server finishes, and the copy goes", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    await aCopy();
    const client = signedInTab();
    expect(await within(forgetServerHere(client, userId))).toBe("forgotten");
    expect(loadSession()).toBeNull();
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);

  it("Forget this server over a copy stopped after a jump of the server's counter finishes, and the copy goes", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    await aCopy();
    markRestoreStop(userId, markAt(0));
    expect(restoreStopped(userId), "the rig: the copy is stopped").toBe(true);
    const client = signedInTab();
    expect(loadSession()?.tokens?.refreshToken ?? null, "the rig: the record is this card's own").toBe("r");
    expect(await within(forgetServerHere(client, userId))).toBe("forgotten");
    expect(loadSession()).toBeNull();
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);

  it("removing the offline copy (the wipe Settings waits for) finishes, and the copy goes", async () => {
    vi.stubGlobal("caches", silentCacheStorage());
    localStorage.setItem(`andvari.cacheOptIn.${userId}`, "1");
    await aCopy();
    expect(await within(wipeVaultCache(userId))).toBe("gone");
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);
});

describe("a caches that throws when it is read", () => {
  it("emptying Cache Storage resolves, and the copy's wipe is made and no longer owed", async () => {
    Object.defineProperty(globalThis, "caches", {
      configurable: true,
      get() {
        throw new DOMException("not allowed here", "SecurityError");
      },
    });
    await expect(emptyBrowserCaches()).resolves.toBeUndefined();
    await aCopy();
    await expect(within(wipeVaultCache(userId))).resolves.toBe("gone");
    expect({ copy: await offlineCopyExists(userId), owed: wipeIsOwed(userId) }).toEqual({ copy: false, owed: false });
  }, 60_000);
});
