// Test support (not a test file, not bundled; tsconfig excludes src/testing). The names the extension's tests of the
// per-item counter and of a vault's meta counter take from the code (itemcounter.harness.test.ts,
// itemcounter.vectors.test.ts, metav.harness.test.ts). Only the right-hand side of an entry may be replaced, by a call that
// keeps what the entry says it MEANS; nothing else in this file changes without a written review. An entry never filters,
// retries, sends or repairs anything: what the code did is its answer.
//
// The constants are settled: the key, the notice kind and its three reasons are the names every engine uses (the same
// values as core's and the web's seams). An entry marked PLACEHOLDER answers what the code answers today, where the thing
// it reads does not exist yet.

import { itemVerdict, markInRecord, nextItemCounter, parseItemCounter, parseMetaV as metaVRule } from "../itemcounter.ts";

/** The key of the counter: a top-level key of the sealed item document (spec 02 §3). */
export const K = "itemV";

/** The highest value the counter takes, 2^53-1 (Number.MAX_SAFE_INTEGER): a seal at it writes it again. */
export const CEILING = 9007199254740991;

/** The kind of the one notice of a replayed item, and its reasons. */
export const KIND = "item-replay";
export const OLDER = "older";
export const DELETED = "deleted";
export const OLDER_WON = "older-won";

/** What a placeholder of a rule answers: no counter is negative, so it never equals an expected value. */
export const NOT_BUILT = -1;

/**
 * The name of this account's record of item marks in the trusted store, beside `itemHomes:<userId>` and under the same
 * server namespace. Settled by the design (one record per account); the right-hand side may be pointed at the code's own
 * name for it.
 */
export const marksRecordName = (userId: string): string => `itemVs:${userId}`;

// ==== the rules (one rule for the seal and the pull) ====

/**
 * The counter the decrypted item document [docJson] carries: a JSON number at the top level under K that is a whole number
 * from 0 to CEILING; anything else, and no key at all, is 0. PLACEHOLDER: the rule does not exist here yet.
 */
export function parse(docJson: string): number {
  return parseItemCounter(docJson);
}

/**
 * The counter a push seal of an item writes: one above the highest of [mark]'s value (`{ v, deleted }` or null), [held]
 * (the counter of the version the session holds) and [queuedHighest], each absent one counted as 0, and CEILING again once
 * CEILING is reached. PLACEHOLDER.
 */
export function next(mark: { v: number; deleted: boolean } | null, held: number | null, queuedHighest: number | null): number {
  return nextItemCounter(mark, held, queuedHighest);
}

/**
 * What the worker does with a delivered row of an item: one of `apply`, `keep-held`, `keep-deleted`, `set-aside`,
 * `conflict-copy-held` (spec/test-vectors/itemcounter.json says what each means). PLACEHOLDER.
 */
export function verdict(mark: { v: number; deleted: boolean } | null, held: number | null, delivered: number, conflict: boolean): string {
  return itemVerdict(mark, held, delivered, conflict);
}

/**
 * The counter a decrypted vault meta document [metaJson] carries under `metaV`, by the same rule as core's and the web's
 * (a whole JSON number from 0 to 2^53-1; anything else, and no key at all, is 0). PLACEHOLDER: the extension reads no
 * `metaV` today.
 */
export function parseMetaV(metaJson: string): number {
  return metaVRule(metaJson);
}

// ==== the marks ====

/**
 * The worker's mark for [itemId] as the trusted store holds it for the account [userId] (the record named by
 * marksRecordName, under the server's namespace), read from [world]'s trusted store, never from the worker's memory:
 * `{ v, deleted }`, or null when it holds none. PLACEHOLDER: no mark is kept today.
 */
export function markOf(world: { trusted(): Map<string, unknown> }, userId: string, itemId: string): { v: number; deleted: boolean } | null {
  return markInRecord([...world.trusted()].find(([k]) => String(k).endsWith(marksRecordName(userId)))?.[1], itemId);
}

// ==== what the status answer says (a structure, never words) ====

/**
 * Every notice of KIND in the popup's status answer [status], as `{ vaultId, reason, count }`. PLACEHOLDER: the status
 * answer carries no such field today.
 */
export function told(status: Record<string, unknown>): { vaultId: string; reason: string; count: number }[] {
  return ((status.itemReplay as { vaultId: string; reason: string; count: number }[] | undefined) ?? []).map(({ vaultId, reason, count }) => ({ vaultId, reason, count }));
}

/** Whether the status answer [status] says that the record of item marks could not be read (the marks are unknown). PLACEHOLDER. */
export function marksUnknown(status: Record<string, unknown>): boolean {
  return status.itemMarksUnknown === true;
}

/**
 * The vaults whose older meta record (a lower `metaV`) the worker did not take, as the status answer [status] says them:
 * their ids. PLACEHOLDER: the status answer carries no such field today.
 */
export function toldMeta(status: Record<string, unknown>): string[] {
  return (status.metaKeptNewer as string[] | undefined) ?? [];
}
