// The names the web tests of a delete made while a sync writes on its own take from the code. Only the right-hand side
// of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes
// without a written review. An entry never filters, retries, sends or repairs anything: what the code did is its answer.
// Every entry reads a thing the code has: none is a placeholder.
import type { Browser } from "./fakesyncserver.testkit";
import { KIND } from "./itemCounterSeam";
import type { VaultStore } from "./store";

/**
 * The kind of the one notice that a delete was refused because the item changed elsewhere first (the server answered the
 * delete with a conflict and kept the item): the store's own kind for that notice.
 */
export const REFUSED_DELETE_KIND: string = "item-delete-refused";

/** One notice of {@link REFUSED_DELETE_KIND} as a structure: its vault, and how many refused deletes it counts (null: one). */
export interface Refused {
  readonly vaultId: string;
  readonly count: number | null;
}

/** Every notice of {@link REFUSED_DELETE_KIND} the store holds for the screens, in order. */
export function refused(store: VaultStore): Refused[] {
  return store
    .notices()
    .filter((n) => n.kind === REFUSED_DELETE_KIND)
    .map((n) => ({ vaultId: n.vaultId, count: n.parkedCount ?? null }));
}

/**
 * Everything the store holds for the screens, in order, one entry per notice: its kind, and for the replayed-item kind
 * its reason after a slash ("item-replay/older-won"). What "nothing else is said" reads.
 */
export function said(store: VaultStore): string[] {
  return store.notices().map((n) => (n.kind === KIND ? `${n.kind}/${n.reason ?? ""}` : n.kind));
}

// A hook for the scene of a vault key that stops working inside a pull. It only sets up what a page meets; it sends
// nothing itself.

/**
 * A vault key made not to work by another tab: in [who]'s next pull, right after its adoption step for [vaultId] (the
 * log was read for the pull's rule, and no item of the answer has applied yet), [moveLog] runs to its end, as another
 * tab of the same profile reading a log that names the person through a new `add`. Answers the call that makes the key
 * work again as the store itself does: the person's yes to the ask the new `add` raised, else the store's own adoption
 * step. It answers whether the key works then.
 */
export function keyStopsWorking(who: Browser, vaultId: string, moveLog: () => Promise<void>): () => Promise<boolean> {
  const shared = who.shared;
  const own = shared.onSharedVault;
  shared.onSharedVault = async (id, head, refreshed) => {
    const a = await own.call(shared, id, head, refreshed);
    if (id === vaultId) {
      shared.onSharedVault = own;
      await moveLog();
    }
    return a;
  };
  return async () => {
    const ask = shared.pendingAsks().find((a) => a.vaultId === vaultId);
    if (ask !== undefined) await shared.answer(ask, true);
    else await shared.onSharedVault(vaultId, null);
    return who.account.keyWorks(vaultId);
  };
}
