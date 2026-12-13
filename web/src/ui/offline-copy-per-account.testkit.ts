// What the tests of the offline copy's per-account choice share: one browser (one localStorage, one IndexedDB, one set
// of Web Locks) that several accounts of a household use in turn, a fake server whose pushes can be cut off (the
// browser is offline for them), Alice's offline edits made through the real store, and the tab a turn-off is asked
// from.
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { expect, vi } from "vitest";
import type { ItemDoc, Mutation } from "../api/types";
import { ALICE, BOB, browser, type Browser, FakeSyncServer, person, type Person, type Profile } from "../vault/fakesyncserver.testkit";
import { openVaultCache, readWaiting, type VaultCache } from "../vault/idbcache";
import { openCopyAsTheVaultDoes, type Tab, turnOwnCopyOn } from "./offlineCopyPerAccountSeam";
import { policyWipeQuestion } from "./session";

/** A third member of the household, who never keeps a copy here. */
export const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";

/**
 * The browser-wide "no offline copy on this browser" marker exactly as earlier builds of the web app wrote it (on a
 * declined offer, and on the Settings switch turned off). A browser in use carries it; a test writes it raw to stand
 * for such a browser. It is a fact about browsers already out there, not a name of the product.
 */
export const OLD_BROWSER_WIDE_NO = "andvari.cacheOptOut";

/** The names of Alice's offline edits, in the order she made them. */
export const EDITS = ["Garden shed", "Bike lock", "Library card"] as const;

/** The browser's localStorage: one per test, as a fresh browser profile has. */
export function webStorage(): Storage {
  const m = new Map<string, string>();
  return {
    get length() {
      return m.size;
    },
    clear: () => m.clear(),
    getItem: (k: string) => m.get(k) ?? null,
    key: (i: number) => [...m.keys()][i] ?? null,
    removeItem: (k: string) => void m.delete(k),
    setItem: (k: string, v: string) => void m.set(k, String(v)),
  } as Storage;
}

/** One exclusive Web Lock per name, granted in the order asked (what navigator.locks does across a browser's tabs). */
export function webLocks() {
  const tails = new Map<string, Promise<unknown>>();
  return {
    request(name: string, a: unknown, b?: unknown): Promise<unknown> {
      const fn = (typeof a === "function" ? a : b) as (lock: unknown) => Promise<unknown>;
      const before = tails.get(name) ?? Promise.resolve();
      const run = before.then(() => fn({ name }));
      tails.set(
        name,
        run.catch(() => {}),
      );
      return run;
    },
  };
}

/** The household: one server, three people, and ONE browser they all use (its storage, its IndexedDB, its locks). */
export interface Household {
  readonly server: FakeSyncServer;
  readonly alice: Person;
  readonly bob: Person;
  readonly carol: Person;
}

/**
 * A fresh shared browser: every account signed in on it in this test reads and writes the same localStorage, the same
 * IndexedDB origin and the same Web Locks. Its storage is persistent (persisted() answers true), so the store may keep
 * a change in the copy while the server cannot be reached.
 */
export function household(): Household {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
  return { server: new FakeSyncServer(), alice: person(ALICE), bob: person(BOB), carol: person(CAROL) };
}

/** From now on no push reaches the server (the browser is offline for it); nothing of a failed push is recorded. */
export function offline(server: FakeSyncServer): void {
  server.beforePush = async () => {
    throw new TypeError("Failed to fetch");
  };
}

/** Pushes reach the server again. */
export function online(server: FakeSyncServer): void {
  server.beforePush = null;
}

/** How many changes the server received for [vaultId] (each change of each push request it took in, once per arrival). */
export function pushesTo(server: FakeSyncServer, vaultId: string): number {
  return server.writes.filter((w) => w === `push:${vaultId}`).length;
}

/** Every change the server received, for any vault. */
export function allPushes(server: FakeSyncServer): number {
  return server.writes.filter((w) => w.startsWith("push:")).length;
}

/** Those of [ids] the server holds: it applied them (a refused change is not kept). */
export function heldAtServer(server: FakeSyncServer, ids: readonly string[]): string[] {
  return ids.filter((id) => server.pushed.get(id)?.status === "applied");
}

/** A login named [name]. */
export function login(name: string): ItemDoc {
  return { type: "login", name, login: { username: "sam", password: `pw-${name.length}` } } as unknown as ItemDoc;
}

/** The names of the items [who]'s store lists. */
export function names(who: Browser): string[] {
  return who.store.list().map((i) => (i.doc as { name?: string }).name ?? "");
}

/** An account's session in the household's browser, with the copy its own opening gives it. */
export interface Session {
  readonly who: Browser;
  readonly cache: VaultCache;
}

/**
 * [p] signs in (or unlocks again, with [again] the same browser profile as before): the copy is opened the way the
 * vault's own opening opens it (the seam's S4, which goes through the product's gate), then the real store hydrates
 * from it and syncs (sending what waits in it first).
 */
export async function openAccount(server: FakeSyncServer, p: Person, again?: Profile): Promise<Session> {
  const cache = await openCopyAsTheVaultDoes(p.userId);
  const who = await browser(server, p, [], again === undefined ? { cache } : { cache, again });
  return { who, cache };
}

/** The session is locked: the store closes and lets go of its copy (the copy itself stays). */
export function lock(s: Session): void {
  s.who.store.close();
  s.cache.close();
}

/**
 * Alice turns her offline copy on, signs in, and makes [EDITS] while no push reaches the server: each is kept in her
 * copy by the real store. Her session stays open (the caller locks it when the story needs that). Answers her session
 * and the ids of the changes that wait in her copy, in order.
 */
export async function aliceWithOfflineEdits(h: Household): Promise<{ alice: Session; waiting: string[] }> {
  await turnOwnCopyOn(ALICE);
  const alice = await openAccount(h.server, h.alice);
  expect(alice.cache.durable, "rig: Alice's copy is on").toBe(true);
  offline(h.server);
  for (const name of EDITS) await alice.who.store.save(null, login(name));
  online(h.server);
  const w = await readWaiting(ALICE);
  if (w.kind !== "read") throw new Error(`rig: Alice's copy reads as ${w.kind}`);
  const waiting = w.pending.map((m) => m.mutationId);
  expect(waiting, "rig: Alice's three offline edits wait in her copy").toHaveLength(EDITS.length);
  expect(pushesTo(h.server, alice.who.profile.personalVaultId), "rig: none of them reached the server").toBe(0);
  return { alice, waiting };
}

/** The ids of the changes that wait in [userId]'s copy (not yet sent, or refused for their vault), or null with no readable copy. */
export async function waitingIn(userId: string): Promise<string[] | null> {
  const w = await readWaiting(userId);
  if (w.kind !== "read") return null;
  return [...w.pending, ...w.staged].map((m) => m.mutationId);
}

/**
 * Another tab of the same account keeps one more change in [userId]'s copy, for [vaultId], straight into the copy's
 * queue (the copy is opened on its own connection, as a second tab opens it). Answers its id.
 */
export async function oneMoreWaiting(userId: string, vaultId: string): Promise<string> {
  const m: Mutation = {
    mutationId: crypto.randomUUID(),
    op: "put",
    itemId: crypto.randomUUID(),
    vaultId,
    baseItemRev: 0,
    item: { formatVersion: 1, attachmentIds: [], blob: "c2VhbGVkLWVsc2V3aGVyZQ" },
  };
  const cache = await openVaultCache(userId);
  try {
    expect(await cache.enqueue(m), "rig: the other tab's change is kept in the copy").toBe(true);
  } finally {
    cache.close();
  }
  return m.mutationId;
}

/**
 * The tab of [s]'s account, with its vault open: its own session and binding, the server's wire for that account, its
 * store, and the question the one attempt asks of each change (the real policyWipeQuestion over the open store).
 */
export function tabOf(server: FakeSyncServer, s: Session): Tab {
  const userId = s.who.person.userId;
  const tokens = { accessToken: `access-${userId}`, refreshToken: `refresh-${userId}` };
  const client = { getTokens: () => tokens, boundUserId: userId as string | null };
  const store = s.who.store;
  const open = {
    userId,
    personalVaultId: s.who.profile.personalVaultId,
    pulled: () => store.pulledInThisSession(),
    mayWrite: (vaultId: string) => store.mayWrite(vaultId),
  };
  return { client, wire: server.wireFor(userId), store, mayWrite: policyWipeQuestion(open, userId) };
}
