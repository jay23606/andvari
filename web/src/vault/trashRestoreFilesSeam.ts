// The names the tests of a restore of an item with files take from the web app. Only the right-hand side of an entry may
// be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes without a written
// security review. An entry never filters, retries, sends or repairs anything beyond what the app itself does: what the
// app did is its answer.
import type { ItemDoc } from "../api/types";
import type { Browser } from "./fakesyncserver.testkit";

/**
 * The restore of the archived version [rev] of [itemId] over the live item, in [vaultId], exactly as the item page's
 * version history does it when the person picks that version and restores it: the steps it takes and the store calls it
 * makes, in its order. Where the change gives the store one call for this, this entry becomes that one call, and the
 * page calls it too. Today the page holds the steps itself (Vault.tsx, the version history's restore), copied here as
 * they stand: read the history, open the version whole, keep only the files the live item names, then a save over the
 * live item in its vault.
 */
export async function restoreVersion(b: Browser, itemId: string, vaultId: string, rev: number): Promise<void> {
  const item = b.store.get(itemId);
  if (item === undefined) throw new Error("the item is not here");
  await b.store.itemVersions(itemId, vaultId);
  await b.store.restoreItemVersion(itemId, vaultId, rev);
}
