// The names the web check-fix rows of the per-item counter (store.item-counter-check.test.ts) take from the code, beside
// itemCounterSeam.ts, which they import and which stays as it is. Only the right-hand side of an entry may be replaced,
// by one call that keeps what the entry says it MEANS; nothing else in this file changes without a written review. An
// entry never filters, retries, sends or repairs anything: what the code did is its answer.
//
// An entry marked PLACEHOLDER answers what the code answers today, where the thing it reads does not exist yet. An entry
// marked SETTLED names what the design settled; its right-hand side may be pointed at the code's own name for it.
import type { VaultStore } from "./store";

/** A sealed item envelope as a test reads its counter: opened in the test under the vault key, by the parse rule. */
export interface SealedRow {
  readonly itemId: string;
  readonly vaultId: string;
  readonly formatVersion: number;
  readonly blob: string;
}

/**
 * The sealed envelope of the newer version this browser keeps for [itemId] as the source of a conflict copy it still
 * owes: a row below its mark came with the conflict flag while it held a version above that row, and no copy of that
 * version has been taken by the server yet. Read from the offline copy, or from memory where none is kept; null when
 * nothing is owed for [itemId]. PLACEHOLDER: no such source is kept today.
 */
export async function copySourceOf(store: VaultStore, itemId: string): Promise<SealedRow | null> {
  return store.copySourceOf(itemId);
}

/**
 * The key of the row in which the offline copy keeps [itemId]'s mark, in the `kv` store of the account's IndexedDB
 * database, beside the item homes. SETTLED: the prefix `itemV:` and the item id.
 */
export const markRowKey = (itemId: string): string => `itemV:${itemId}`;
