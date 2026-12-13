// What the tests of the held store under the account's own acts share: one browser (one localStorage, one IndexedDB,
// one set of Web Locks), an account's copy built at rest (a shared vault the account no longer has, held with the changes
// parked in it; changes waiting in the queue), the tab a turn-off is asked from, and the server's rule read as
// forbidding the copy in that tab (ui/session.ts applyOrgOfflineCachePolicy, as App runs it).
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { expect, vi } from "vitest";
import type { Mutation, PushResponse, WireVault } from "../api/types";
import { heldCopiesAtRest, HeldOnlyCache, type HeldVaultRecord, openVaultCache } from "../vault/idbcache";
import { type PolicyWipeLimits, senderForCopy } from "../vault/policywipe";
import { webLocks, webStorage } from "./offline-copy-per-account.testkit";
import { applyOrgOfflineCachePolicy, type OwnCopyTab, setOfflineCopyEnabled } from "./session";

/** The account whose copy these tests keep. */
export const U = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
/** The name the server's card gives it, as the notice says it. */
export const SERVER = "Family server";
export const DAY = 86_400_000;
/** A shared vault the account no longer has: its copy is held. */
export const SHARED = "vault-shared-gone";
/** A shared vault the account still has. */
export const SHARED_LIVE = "vault-shared-live";
/** The account's own vault. */
export const PERSONAL = "vault-personal";

/** A fresh browser profile. */
export function freshBrowser(): void {
  (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.stubGlobal("navigator", { locks: webLocks(), storage: { persist: async () => true, persisted: async () => true } });
}

/** One change made in this browser for [vaultId]. */
export const change = (id: string, vaultId: string): Mutation => ({ mutationId: id, op: "delete", itemId: `item-${id}`, vaultId, baseItemRev: 1 });

export const vaultRow = (vaultId: string, type: string): WireVault => ({ vaultId, type, rev: 1, metaBlob: "meta", createdAt: 1 });

/** A held copy of [vaultId] (a shared vault the account no longer has) with [parked] changes parked in it. */
export function heldCopy(vaultId: string, parked: Mutation[], expungeAt: number = Date.now() + 30 * DAY): HeldVaultRecord {
  return { vault: vaultRow(vaultId, "shared"), grant: null, items: [], reason: "removed", verified: false, parked, expungeAt };
}

/** [U]'s copy, turned on here, holding [held] in its holding area, [queued] in its queue, [vaults] and [cursor]. */
export async function copyAtRest(opts: { held?: HeldVaultRecord[]; queued?: Mutation[]; vaults?: WireVault[]; cursor?: number }): Promise<void> {
  await setOfflineCopyEnabled(U, true);
  const cache = await openVaultCache(U);
  try {
    expect(cache.durable, "rig: the copy is on").toBe(true);
    for (const v of opts.vaults ?? []) await cache.upsertVault(v);
    if (opts.cursor !== undefined) await cache.setCursor(opts.cursor);
    for (const h of opts.held ?? []) await cache.putHeld(h);
    for (const m of opts.queued ?? []) expect(await cache.enqueue(m), "rig: the change waits in the copy").toBe(true);
  } finally {
    cache.close();
  }
}

/** [U]'s held store holding [held] (as the vault's opening writes it while the rule forbids the copy). */
export async function heldStoreWith(held: HeldVaultRecord[]): Promise<void> {
  const store = new HeldOnlyCache(U);
  for (const h of held) await store.putHeld(h);
}

/** A server that takes every change it is sent. */
export const takesAll = async (b: Mutation[]): Promise<PushResponse> => ({ rev: 1, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) });

/** A server that cannot be reached: the request leaves and no answer comes. */
export const unreachable = async (): Promise<PushResponse> => {
  throw new TypeError("Failed to fetch");
};

type RemovedRead = (since: number) => Promise<{ readonly removedGrants: readonly string[]; readonly full?: boolean }>;

/** A tab of [U] holding its session, whose item wire pushes with [push] and reads the server's removals with [sync]. */
export function tabOfU(push: (b: Mutation[]) => Promise<PushResponse>, sync?: RemovedRead): OwnCopyTab & { pushed: Mutation[][] } {
  const pushed: Mutation[][] = [];
  const wire: { pushMutations(m: Mutation[]): Promise<PushResponse>; sync?: RemovedRead } = {
    pushMutations: (m: Mutation[]) => {
      pushed.push(m);
      return push(m);
    },
  };
  if (sync !== undefined) wire.sync = sync;
  return { client: { getTokens: () => ({}), boundUserId: U }, wire: wire as unknown as OwnCopyTab["wire"], mayWrite: () => true, pushed };
}

/** The server's rule read as forbidding the copy in [tab]: what waits is sent once with the tab's session, then the copy goes. */
export function ruleForbids(tab: OwnCopyTab, limits: PolicyWipeLimits = { deleteWaitMs: 50 }) {
  const send = senderForCopy(tab.client, tab.wire, U, tab.mayWrite);
  return applyOrgOfflineCachePolicy(false, U, { send, server: SERVER, mayWrite: tab.mayWrite }, limits);
}

/** The ids of the changes parked with [U]'s held copies at rest, wherever they are kept, sorted. */
export async function parkedAtRest(): Promise<string[]> {
  return (await heldCopiesAtRest(U)).flatMap((h) => h.parked.map((m) => m.mutationId)).sort();
}

/** The held copies of [U] at rest, by vault, wherever they are kept. */
export async function heldVaultsAtRest(): Promise<string[]> {
  return (await heldCopiesAtRest(U)).map((h) => h.vault.vaultId).sort();
}
