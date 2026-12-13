import "fake-indexeddb/auto"; // the browser's IndexedDB, where the offline copy lives
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { openVaultCache } from "../vault/idbcache";
import { exclusiveForCopy } from "../vault/policywipe";
import { accountDataLeft, type FakeCacheStorage, memoryWebStorage, seededCacheStorage } from "../webcache.testkit";
import { CACHE_STORAGE_WAIT_MS, offlineCopyExists, type OwnCopyTab, turnOwnOfflineCopyOff } from "./session";
import { useTabLocks, webLockRegistry } from "./weblocks.testkit";

/**
 * Switching one's own offline copy off in Settings empties this origin's Cache Storage too, as the ends of a session do.
 * Only a turn-off that removes the copy empties it. Emptying it is waited for at most CACHE_STORAGE_WAIT_MS, after the
 * copy's lock is let go: a Cache Storage that never answers, or a `caches` that throws when it is read, still lets the
 * turn-off finish, with the copy gone.
 */

const ORIGIN = "https://vault.example.org";
const g = globalThis as { indexedDB?: IDBFactory };

let userId = "";
let locksBack: () => void = () => {};
let cachesBefore: PropertyDescriptor | undefined;

/** A tab that holds [userId]'s own session. Nothing waits in the copy here, so nothing is ever sent through it. */
function ownTab(): OwnCopyTab {
  const wire = {
    pushMutations: () => Promise.reject(new Error("nothing waits, so nothing is sent")),
  } as unknown as OwnCopyTab["wire"];
  return { client: { getTokens: () => ({}), boundUserId: userId }, wire, mayWrite: () => true };
}

/** A tab with no session: a turn-off asked from it sends nothing and removes nothing. */
function tabWithoutSession(): OwnCopyTab {
  return { ...ownTab(), client: { getTokens: () => null, boundUserId: userId } };
}

/** [userId]'s offline copy, made here and closed, with nothing waiting in it. */
async function aCopy(): Promise<void> {
  const cache = await openVaultCache(userId);
  cache.close();
  expect(await offlineCopyExists(userId), "the rig: the copy is there").toBe(true);
}

/** A Cache Storage none of whose calls ever settles; [asked] counts the calls made of it. */
function silentCacheStorage(asked: { n: number }): CacheStorage {
  const never = () => {
    asked.n += 1;
    return new Promise<never>(() => {});
  };
  return { keys: never, delete: never, open: never, has: never, match: never } as unknown as CacheStorage;
}

/**
 * [p]'s value, or "still waiting" when it has not settled after [ms]: by default the wait for Cache Storage and one
 * second more for the rest of the turn-off, so a wait that grew past its bound shows here.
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
});

describe("switching the offline copy off", () => {
  let cs: FakeCacheStorage;
  beforeEach(async () => {
    cs = await seededCacheStorage(ORIGIN);
    vi.stubGlobal("caches", cs);
  });

  it("removes the copy and leaves no answer of the API in Cache Storage", async () => {
    await aCopy();
    expect(accountDataLeft(cs).length, "the rig: Cache Storage holds the account's answers").toBeGreaterThan(0);
    const off = await within(turnOwnOfflineCopyOff(userId, ownTab()));
    expect(off === "still waiting" ? off : off.gone).toBe(true);
    expect(await offlineCopyExists(userId)).toBe(false);
    expect(accountDataLeft(cs)).toEqual([]);
    expect(await cs.keys()).toEqual([]);
  }, 60_000);

  it("control: a turn-off asked from a tab without the session removes nothing, Cache Storage included", async () => {
    await aCopy();
    const before = await cs.keys();
    const off = await within(turnOwnOfflineCopyOff(userId, tabWithoutSession()));
    expect(off === "still waiting" ? off : off.gone).toBe(false);
    expect(await offlineCopyExists(userId)).toBe(true);
    expect(await cs.keys()).toEqual(before);
  }, 60_000);
});

describe("switching the offline copy off with a Cache Storage that never answers", () => {
  it("finishes within the bound, with the copy gone, after asking Cache Storage to empty", async () => {
    await aCopy();
    const asked = { n: 0 };
    vi.stubGlobal("caches", silentCacheStorage(asked));
    const off = await within(turnOwnOfflineCopyOff(userId, ownTab()));
    expect(off === "still waiting" ? off : off.gone).toBe(true);
    expect(await offlineCopyExists(userId)).toBe(false);
    expect(asked.n, "Cache Storage was asked to empty").toBeGreaterThan(0);
  }, 60_000);

  it("lets the copy's lock go before it waits for Cache Storage", async () => {
    vi.stubGlobal("caches", silentCacheStorage({ n: 0 }));
    await aCopy();
    let ended = false;
    const off = turnOwnOfflineCopyOff(userId, ownTab()).finally(() => {
      ended = true;
    });
    // Asked while the turn-off waits for Cache Storage: the lock comes well before that wait's bound.
    const got = await within(
      exclusiveForCopy(userId, async () => "lock taken"),
      CACHE_STORAGE_WAIT_MS - 500,
    );
    expect({ got, ended }).toEqual({ got: "lock taken", ended: false });
    const done = await within(off);
    expect(done === "still waiting" ? done : done.gone).toBe(true);
  }, 60_000);
});

describe("switching the offline copy off with a caches that throws when it is read", () => {
  it("finishes, with the copy gone, after trying to read Cache Storage", async () => {
    await aCopy();
    let reads = 0;
    Object.defineProperty(globalThis, "caches", {
      configurable: true,
      get() {
        reads += 1;
        throw new DOMException("not allowed here", "SecurityError");
      },
    });
    const off = await within(turnOwnOfflineCopyOff(userId, ownTab()));
    expect(off === "still waiting" ? off : off.gone).toBe(true);
    expect(await offlineCopyExists(userId)).toBe(false);
    expect(reads, "Cache Storage was read").toBeGreaterThan(0);
  }, 60_000);
});
