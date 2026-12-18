// Support for the web check-fix rows of the per-item counter (store.item-counter-check.test.ts), on top of
// itemcounter.testkit.ts, which is imported here and never changed. What it adds:
// - CheckServer: the counter server whose versions route gives no answer, or answers with a fault, while a test says
//   so, and whose pushes give no answer for the mutations a test names (nothing of such a push is stored); every
//   mutation a browser tried to send is kept in [tried], answered or not;
// - checkRig: the same two browsers and shared vault as counterRig, set up the same way, on a CheckServer;
// - archived versions sealed here, at the counter a test chooses, that open as the item or open nowhere;
// - raw reads and writes of the rows Bob's offline copy keeps at rest (IndexedDB), as a damaged copy would hold them.
// Nothing here asks the code under test to seal, open or judge anything.
import "fake-indexeddb/auto";
import { expect, vi } from "vitest";
import { ApiError } from "../api/client";
import type { ItemDoc, ItemVersion, Mutation } from "../api/types";
import { randomBytes } from "../crypto/provider";
import { openAskGrace } from "./askanswer.testkit";
import { ALICE, BOB, browser, type Browser, contact, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache, vaultDbName } from "./idbcache";
import { CounterRig, CounterServer, readable, sealWithCounter } from "./itemcounter.testkit";

/** How a request fails: no answer at all (the fetch rejects), or an answer that is a fault (a 503). */
export type Failure = "no-answer" | "fault";

/** The two ways a request fails, for a test that runs once for each. */
export const FAILURES: readonly Failure[] = ["no-answer", "fault"];

/**
 * The counter server of itemcounter.testkit.ts, with its versions route and its pushes able to fail as a test says.
 * [versionsFail]: while set, `GET /items/{itemId}/versions` fails that way for every item. [noAnswerFor]: a push that
 * carries a mutation this answers true for gets no answer, and nothing of it is stored. [tried]: every mutation a browser
 * tried to send, in order, whether or not it was answered.
 */
export class CheckServer extends CounterServer {
  versionsFail: Failure | null = null;
  versionsAsked = 0;
  noAnswerFor: ((m: Mutation) => boolean) | null = null;
  tried: Mutation[] = [];

  override wireFor(userId: string) {
    const w = super.wireFor(userId);
    const versions = w.itemVersions;
    w.itemVersions = async (itemId: string) => {
      this.versionsAsked++;
      if (this.versionsFail === "no-answer") throw new TypeError("Failed to fetch");
      if (this.versionsFail === "fault") throw new ApiError(503, "unavailable", "the item's versions could not be read now");
      return versions(itemId);
    };
    const push = w.pushMutations;
    w.pushMutations = async (mutations: Mutation[]) => {
      this.tried.push(...mutations);
      const noAnswer = this.noAnswerFor;
      if (noAnswer !== null && mutations.some((m) => noAnswer(m))) throw new TypeError("Failed to fetch");
      return push(mutations);
    };
    return w;
  }
}

/** The rig of itemcounter.testkit.ts on a {@link CheckServer}. */
export class CheckRig extends CounterRig {
  declare readonly server: CheckServer;
}

/**
 * Alice owns "Family" (with one login of her own) and Bob is a writer of it who accepted, set up exactly as
 * itemcounter.testkit.ts counterRig sets it up, on a {@link CheckServer} that keeps a trash and old versions. Bob keeps
 * an offline copy unless [withCopy] is false.
 */
export async function checkRig(opts: { withCopy?: boolean } = {}): Promise<CheckRig> {
  const withCopy = opts.withCopy ?? true;
  const server = new CheckServer();
  server.keepsTrash = true;
  const a = person(ALICE);
  const b = person(BOB);
  const cache = withCopy ? await openVaultCache(BOB) : undefined;
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache });
  const shared = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(shared, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "bank", login: { username: "a", password: "pw1" } }, [], undefined, shared);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind, "rig: Bob accepts the vault").toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, shared), "rig: Bob lists the vault").toBe(true);
  // The ask before a show is not the subject here: each page's grace is opened through its real gate.
  await openAskGrace(alice.store);
  await openAskGrace(bob.store);
  return new CheckRig(server, alice, bob, shared, withCopy, cache);
}

/** An archived version at [rev], as the versions route serves it: [doc] sealed here under [key] for ([vaultId], [itemId]) with the counter [k]. */
export function archivedVersion(key: Uint8Array, vaultId: string, itemId: string, doc: ItemDoc, k: number, rev: number): ItemVersion {
  return { rev, blob: sealWithCounter(key, vaultId, itemId, doc, String(k)), formatVersion: 1, archivedAt: rev };
}

/**
 * Two archived versions served for [itemId] that open nowhere as that item, each carrying a counter far above any other:
 * one sealed under the vault key [key] for another item (99), one sealed for the item under a key that is not the
 * vault's (98).
 */
export function versionsThatDoNotOpen(key: Uint8Array, vaultId: string, itemId: string, doc: ItemDoc, revFrom: number): ItemVersion[] {
  return [archivedVersion(key, vaultId, crypto.randomUUID(), doc, 99, revFrom + 1), archivedVersion(randomBytes(32), vaultId, itemId, doc, 98, revFrom + 2)];
}

/** [doc] with the fields of its login in [change] replaced. */
export const withLogin = (doc: ItemDoc, change: Partial<NonNullable<ItemDoc["login"]>>): ItemDoc => ({ ...doc, login: { ...doc.login, ...change } });

/**
 * Runs [body] in a browser whose storage is persistent (`navigator.storage.persisted()` answers true), as the other web
 * tests of offline saves set it: a change may then wait in the offline copy, as an offline save does.
 */
export async function withPersistentStorage<T>(body: () => Promise<T>): Promise<T> {
  vi.stubGlobal("navigator", { storage: { persist: async () => true, persisted: async () => true } });
  try {
    return await body();
  } finally {
    vi.unstubAllGlobals();
  }
}

/**
 * Bob's page loaded again as CounterRig.reload loads it (the same browser profile, a new connection to the same offline
 * copy), except that its first sync is run here and its outcome is left aside: while one of the server's routes fails,
 * that sync may end with the failure. Answers the new browser, which also becomes [g.bob].
 */
export async function reloadLeavingItsSync(g: CheckRig): Promise<Browser> {
  const cache = await openVaultCache(BOB);
  const again = await browser(g.server, g.bob.person, g.bob.contacts, { cache, again: g.bob.profile, sync: false });
  await again.store.sync().catch(() => undefined);
  expect(listed(again.store, g.shared), "rig: the reloaded page lists the shared vault again").toBe(true);
  expect(again.account.hasVault(g.shared), "rig: and holds its key again").toBe(true);
  g.bob = again;
  g.cache = cache;
  await openAskGrace(again.store);
  return again;
}

/** The puts of [itemId] that [server] was asked to take from index [from] of its [tried] list on, answered or not. */
export const triedPutsOf = (server: CheckServer, itemId: string, from = 0): Mutation[] => server.tried.slice(from).filter((m) => m.op === "put" && m.itemId === itemId);

/** The puts of any item other than [itemId] that [server] was asked to take from index [from] on, answered or not. */
export const triedOtherPuts = (server: CheckServer, itemId: string, from = 0): Mutation[] => server.tried.slice(from).filter((m) => m.op === "put" && m.itemId !== itemId);

// ==== the offline copy's rows at rest, read and written as they are ====

function opened(userId: string): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const r = (globalThis as { indexedDB: IDBFactory }).indexedDB.open(vaultDbName(userId));
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
}

/**
 * The value of the row [key] of the `kv` store of [userId]'s offline copy, exactly as it is at rest (undefined: no such
 * row). Read with a connection of its own, as another tab would.
 */
export async function kvValueAt(userId: string, key: string): Promise<unknown> {
  const db = await opened(userId);
  try {
    return await new Promise<unknown>((resolve, reject) => {
      const r = db.transaction("kv", "readonly").objectStore("kv").get(key);
      r.onsuccess = () => resolve((r.result as { value?: unknown } | undefined)?.value);
      r.onerror = () => reject(r.error);
    });
  } finally {
    db.close();
  }
}

/** Writes [value] as the row [key] of the `kv` store of [userId]'s offline copy, as it is (a damaged copy's row). */
export async function putKvAt(userId: string, key: string, value: unknown): Promise<void> {
  const db = await opened(userId);
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction("kv", "readwrite");
      tx.objectStore("kv").put({ key, value });
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error);
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

/** The notes of [itemId] as [who] shows it whole; undefined when it is not shown. */
export const notesOf = (who: Browser, itemId: string): string | undefined => readable(who).openItem(itemId)?.doc.notes;

/** The username of [itemId] as [who] shows it whole; undefined when it is not shown. */
export const usernameOf = (who: Browser, itemId: string): string | undefined => readable(who).openItem(itemId)?.doc.login?.username;
