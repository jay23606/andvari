// The names the web tests of the per-item counter take from the code (store.item-counter.test.ts,
// itemcounter.vectors.test.ts). Only the right-hand side of an entry may be replaced, by a call that keeps what the entry
// says it MEANS; nothing else in this file changes without a written review. An entry never filters, retries, sends or
// repairs anything: what the code did is its answer.
//
// The constants are settled: the key, the notice kind and its three reasons are the names every engine uses (the same
// values as core's ItemCounterSeam). An entry marked PLACEHOLDER answers what the code answers today, where the thing it
// reads does not exist yet.
import type { VaultCache } from "./idbcache";
import type { LifecycleNotice, VaultStore } from "./store";
import { itemMarkFromText, itemVerdict, nextItemCounter, parseItemCounter } from "./itemcounter";
import { itemReplayNotice } from "../ui/copy";

/** The key of the counter: a top-level key of the sealed item document (spec 02 §3). */
export const K = "itemV";

/** The highest value the counter takes, 2^53-1 (Number.MAX_SAFE_INTEGER): a seal at it writes it again. */
export const CEILING = 9007199254740991;

/** The kind of the one notice of a replayed item. Typed as a string so it compares with any notice kind. */
export const KIND: string = "item-replay";

/** A version below this browser's mark was served: the newer version it holds was kept. */
export const OLDER = "older";

/** A deleted item was served live again at or below its mark: it stays deleted in this browser. */
export const DELETED = "deleted";

/** A row below the mark came with the conflict flag: it is the item now, and the newer version this browser held is a copy. */
export const OLDER_WON = "older-won";

/** What a placeholder of the helper answers: no counter is negative, so it never equals an expected value. */
export const NOT_BUILT = -1;

/** A browser's high-water mark for one item: the highest counter it applied, and whether the item stands deleted. */
export interface Mark {
  readonly v: number;
  readonly deleted: boolean;
}

/** One notice of {@link KIND}, as a structure: its vault, its reason, how many items it counts, and the item's name when it counts one. */
export interface Told {
  readonly vaultId: string;
  readonly reason: string | null;
  readonly count: number | null;
  readonly itemName: string | null;
}

// ==== the shared rule (one rule for the seal and the store) ====

/**
 * The counter the decrypted item document [docJson] carries: a JSON number at the top level under {@link K} that is a
 * whole number from 0 to {@link CEILING}; anything else, and no key at all, is 0. PLACEHOLDER: the helper does not exist
 * yet.
 */
export function parse(docJson: string): number {
  return parseItemCounter(docJson);
}

/**
 * The counter a push seal of an item writes: one above the highest of [mark]'s value, [held] (the counter of the version
 * this browser holds) and [queuedHighest] (the highest counter among the item's puts still waiting), each absent one
 * counted as 0, and {@link CEILING} again once {@link CEILING} is reached. PLACEHOLDER.
 */
export function next(mark: Mark | null, held: number | null, queuedHighest: number | null): number {
  return nextItemCounter(mark, held, queuedHighest);
}

/**
 * What a browser does with a delivered row of an item whose counter is [delivered] and whose conflict flag is [conflict],
 * given its [mark] for the item and the counter [held] of the version it holds: one of `apply`, `keep-held`,
 * `keep-deleted`, `set-aside`, `conflict-copy-held` (spec/test-vectors/itemcounter.json says what each means).
 * PLACEHOLDER.
 */
export function verdict(mark: Mark | null, held: number | null, delivered: number, conflict: boolean): string {
  return itemVerdict(mark, held, delivered, conflict);
}

// ==== the store's marks ====

/**
 * The store's mark for [itemId] as it uses it now (from its offline copy, or held in memory where the browser keeps no
 * copy), or null when it keeps none. PLACEHOLDER: no mark is kept today.
 */
export function markOf(store: VaultStore, itemId: string): Mark | null {
  return store.itemMarkOf(itemId);
}

/**
 * The mark for [itemId] as the offline copy holds it at rest (IndexedDB, beside the item homes; it survives a reload and
 * a resync's clear), read from [cache], never from a store's memory; null when the copy holds none. PLACEHOLDER.
 */
export async function markAtRest(cache: VaultCache, itemId: string): Promise<Mark | null> {
  return itemMarkFromText((await cache.itemCounterRows("itemV:")).get(itemId));
}

// ==== what the person is told (a structure, never words) ====

/** Every notice of {@link KIND} the store holds for the screens, in order. */
export function told(store: VaultStore): Told[] {
  return store
    .notices()
    .filter((n) => n.kind === KIND)
    .map((n) => ({ vaultId: n.vaultId, reason: n.reason ?? null, count: n.parkedCount ?? null, itemName: n.itemName ?? null }));
}

/**
 * The web's line for one notice of {@link KIND}, which a test compares byte for byte with core's line for the same
 * reason and count once the notice is worded. PLACEHOLDER: not worded yet, and no test reads it until then.
 */
export function wordsOf(notice: LifecycleNotice): string | null {
  return itemReplayNotice(notice).body;
}
