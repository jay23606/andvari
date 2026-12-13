// The names the tests of held copies under a server's policy take from the product. Only the right-hand side (the body)
// of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes
// without a written security review.
import { policyWipeText } from "../ui/copy";
import { cachedAccountKeys, copyAsItIs, gatedCache } from "../ui/opensession";
import { type CopyAsItIs, heldCopiesAtRest, NullCache, openVaultCache, readWaiting, type VaultCache } from "./idbcache";
import type { PolicyWipeNotice } from "./policywipe";

/** One held copy as this browser keeps it at rest (H1). */
export interface HeldAtRest {
  /** The vault it is a copy of. */
  readonly vaultId: string;
  /** Items set aside from a vault this browser still has (true), or a removed, left, deleted or withheld vault's copy. */
  readonly setAside: boolean;
  /** The day this browser keeps it until. */
  readonly expungeAt: number;
  /** The ids of the changes parked in it (made here, never taken by the server). */
  readonly parked: readonly string[];
  /** How many sealed items it holds. */
  readonly items: number;
  /** The sealed items' blobs, as kept (ciphertext). */
  readonly blobs: readonly string[];
}

/**
 * H1. The held copies this browser keeps at rest for the account [userId] (its holding area: removed, left, deleted or
 * withheld vaults' copies, and items set aside), wherever the browser keeps them, read without the account's keys and
 * without making anything (no store is created by asking; a store that is not there reads as none).
 *
 * Today the holding area lives in the account's own database (its `held` store), so the placeholder reads it there, only
 * where that database exists.
 */
export async function heldAtRest(userId: string): Promise<HeldAtRest[]> {
  return (await heldCopiesAtRest(userId)).map((h) => ({
    vaultId: h.vault.vaultId,
    setAside: h.setAside === true,
    expungeAt: h.expungeAt,
    parked: h.parked.map((m) => m.mutationId),
    items: h.items.length,
    blobs: h.items.map((i) => i.blob ?? ""),
  }));
}

/** What H2 finds of an account's live offline copy at rest. */
export interface LiveAtRest {
  readonly envelopes: number;
  readonly queued: number;
  readonly accountKeys: boolean;
}

/**
 * H2. The account's LIVE offline copy at rest (not its held copies): the item envelopes, the queue (pending and refused
 * to be decided) and the copy of the account keys, as the policy's removal deletes them. Null where nothing of it is at
 * rest. Read without making anything.
 *
 * Today the live copy is the account's database; the placeholder reads it only where that database exists.
 */
export async function liveAtRest(userId: string): Promise<LiveAtRest | null> {
  if ((await readWaiting(userId)).kind === "none") return null;
  const cache = await openVaultCache(userId);
  try {
    const envelopes = (await cache.envelopes()).length;
    const queued = (await cache.pending()).length + (await cache.stagedDenied()).length;
    const accountKeys = (await cache.hasAccountKeysV2Row()) || (await cache.accountKeys()) !== null;
    return envelopes === 0 && queued === 0 && !accountKeys ? null : { envelopes, queued, accountKeys };
  } finally {
    cache.close();
  }
}

/**
 * H3. The cache the vault's own opening gives [userId] on this browser under the rules as last read here (ui/opensession.ts
 * enterVault's default opener, `gatedCache`, exported): the account's copy where the copy is on, otherwise what the opening
 * runs on. Where the server's rule forbids the copy, it is what the opening hands its store so that the held copies kept
 * here are read. Replace with that very opener, not with a copy of its rule.
 *
 * Today the placeholder reaches the same gate through `copyAsItIs` (whose first step is the same `copyHere` that
 * `gatedCache` asks) and opens the copy the way `gatedCache` opens a copy that is on; under a forbidding rule it answers a
 * cache that keeps nothing.
 */
export async function openingCache(userId: string): Promise<VaultCache> {
  return gatedCache(userId);
}

/**
 * H4. How many held copies the notice of a policy's removal says this browser kept (each held copy and each vault's items
 * set aside counted once). The notice's own count field, never read from its words.
 *
 * Today the notice has no such field; the placeholder answers 0.
 */
export function heldCountOf(notice: PolicyWipeNotice): number {
  return notice.held;
}

/** H5. The words the app shows for [notice] (App.tsx's notice line). Today `policyWipeText` of the notice. */
export function noticeText(notice: PolicyWipeNotice): string {
  return policyWipeText(notice);
}

/**
 * H6. How many changes parked with the held copies the notice says stay with them (made here, never taken by the server,
 * kept with their held copy). The notice's own count field beside the held count, never read from its words; such
 * changes are never in `unsent`.
 *
 * Today the notice has no such field; the placeholder answers 0.
 */
export function parkedCountOf(notice: PolicyWipeNotice): number {
  return notice.parked;
}

/**
 * H7. The account keys an unlock of [userId] WITHOUT the server would read on this browser, from whatever it keeps (the
 * live copy, the held store, anything beside them); null where there are none, so no unlock without the server can open
 * the account or its held copies.
 *
 * Today the unlock reads them through ui/opensession.ts `cachedAccountKeys` with the vault's own opener; the placeholder
 * asks it with H3's opener.
 */
export async function offlineUnlockKeys(userId: string): Promise<unknown> {
  return cachedAccountKeys(userId);
}
