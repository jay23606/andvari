/**
 * The per-item counter (spec 02, section 3): the one rule of the web for reading an item's counter, for the counter a push seal
 * writes, for what is done with a delivered row, and for the text a mark is kept in.
 *
 * An item's seal binds its vault, its id and its format version, not its rev, so a server that keeps old versions can
 * serve one again, or a deleted item, under a new rev. The sealed document carries a counter under {@link ITEM_COUNTER_KEY}:
 * every push seal writes one above the highest counter this browser knows for the item, the browser keeps a high-water
 * mark per item, and a version below the mark is kept off the screen. The counter lives inside the sealed document only:
 * it is taken out when an item is opened and written again when it is sealed (account.ts), so a caller never sees it.
 */

/** The key of the counter: a top-level key of the sealed item document. */
export const ITEM_COUNTER_KEY = "itemV";

/** The highest value the counter takes, 2^53-1: a seal at it writes it again. */
export const ITEM_COUNTER_CEILING = 9007199254740991;

/** A browser's high-water mark for one item: the highest counter it applied, and whether the item stands deleted. */
export interface ItemMark {
  readonly v: number;
  readonly deleted: boolean;
}

/**
 * What a browser does with a delivered row of an item: `apply` (the row becomes the item), `keep-held` (the version held
 * here stays the item, under the delivered rev), `keep-deleted` (the item stays deleted here), `set-aside` (the row is
 * never listed, opened or filled), `conflict-copy-held` (the row becomes the item and the newer version held here is kept
 * as a conflict copy).
 */
export type ItemVerdict = "apply" | "keep-held" | "keep-deleted" | "set-aside" | "conflict-copy-held";

/** The notice kind of a row kept off by the counter, and its reasons. */
export const ITEM_REPLAY_KIND = "item-replay";
export const ITEM_REPLAY_OLDER = "older";
export const ITEM_REPLAY_DELETED = "deleted";
export const ITEM_REPLAY_OLDER_WON = "older-won";

/**
 * [value] read as a counter: a JSON number that is a whole number from 0 to the ceiling counts; anything else is 0. The
 * same rule as a vault meta record's `metaV` (store.ts metaVOf).
 */
export function counterValue(value: unknown): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0) return 0;
  return value === 0 ? 0 : value;
}

/** The counter an opened item document carries at its top level; 0 where it carries none. */
export function counterOfDoc(doc: unknown): number {
  if (typeof doc !== "object" || doc === null || Array.isArray(doc)) return 0;
  if (!Object.prototype.hasOwnProperty.call(doc, ITEM_COUNTER_KEY)) return 0;
  return counterValue((doc as Record<string, unknown>)[ITEM_COUNTER_KEY]);
}

/** The counter the decrypted item document [docJson] carries; 0 for a text that is not JSON. */
export function parseItemCounter(docJson: string): number {
  let tree: unknown;
  try {
    tree = JSON.parse(docJson);
  } catch {
    return 0;
  }
  return counterOfDoc(tree);
}

/**
 * The counter a push seal writes: one above the highest of [mark]'s value, [held] (the counter of the version this
 * browser holds) and [queued] (the highest counter among the item's puts still waiting), each absent one counted as 0,
 * and the ceiling again once the ceiling is reached. A new id has none of them, so it starts at 1.
 */
export function nextItemCounter(mark: ItemMark | null, held: number | null, queued: number | null): number {
  const top = Math.max(mark?.v ?? 0, held ?? 0, queued ?? 0);
  return top >= ITEM_COUNTER_CEILING ? ITEM_COUNTER_CEILING : Math.max(top, 0) + 1;
}

/**
 * What a browser does with a delivered row of an item whose counter is [delivered] and whose conflict flag is
 * [conflict], given its [mark] for the item and the counter [held] of the version it holds (null: none held). No mark:
 * first sight takes what is served. A deleted mark: only a counter above it brings the item back. A live mark: a counter
 * at or above it applies; below it, a row without the flag keeps the held version (or is set aside when nothing is held),
 * and a flagged row applies, a held version above the row's counter being kept as a copy.
 */
export function itemVerdict(mark: ItemMark | null, held: number | null, delivered: number, conflict: boolean): ItemVerdict {
  if (mark === null) return "apply";
  if (mark.deleted) return delivered > mark.v ? "apply" : "keep-deleted";
  if (delivered >= mark.v) return "apply";
  if (!conflict) return held !== null ? "keep-held" : "set-aside";
  if (held !== null && held > delivered) return "conflict-copy-held";
  return "apply";
}

const DELETED_SUFFIX = ":d";

/** The text a mark is kept in: its value, with ":d" when the item stands deleted. */
export function itemMarkText(mark: ItemMark): string {
  return mark.deleted ? `${mark.v}${DELETED_SUFFIX}` : String(mark.v);
}

/** The mark a kept text reads as (digits only, with an optional ":d"); null for anything else, a sign included. */
export function itemMarkFromText(text: unknown): ItemMark | null {
  if (typeof text !== "string") return null;
  const deleted = text.endsWith(DELETED_SUFFIX);
  const digits = deleted ? text.slice(0, -DELETED_SUFFIX.length) : text;
  if (!/^[0-9]+$/.test(digits)) return null;
  const v = Number(digits);
  if (!Number.isSafeInteger(v) || v < 0 || v > ITEM_COUNTER_CEILING) return null;
  return { v: v === 0 ? 0 : v, deleted };
}

/** The mark after a row of counter [v] became the item: never lowered, and the item no longer stands deleted. */
export function markApplied(old: ItemMark | null, v: number): ItemMark {
  return { v: Math.max(old?.v ?? 0, v), deleted: false };
}

/** The mark after a deletion applied, from the counter [held] of the version held then; null when nothing is known. */
export function markDeleted(old: ItemMark | null, held: number | null): ItemMark | null {
  const v = Math.max(old?.v ?? -1, held ?? -1);
  return v >= 0 ? { v, deleted: true } : null;
}

/** The mark after this browser opened a version a conflict displaced, of counter [v]: raised, never lowered. */
export function markDisplaced(old: ItemMark | null, v: number): ItemMark {
  if (old === null) return { v, deleted: false };
  return v > old.v ? { v, deleted: old.deleted } : old;
}

/** The mark from a version the offline copy holds at hydrate: first sight of it, or a raise of a live mark. */
export function markSeeded(old: ItemMark | null, v: number): ItemMark {
  if (old === null) return { v, deleted: false };
  return !old.deleted && v > old.v ? { v, deleted: false } : old;
}

/** Whether two marks are the same. */
export function sameMark(a: ItemMark | null, b: ItemMark | null): boolean {
  return a === b || (a !== null && b !== null && a.v === b.v && a.deleted === b.deleted);
}

/** One notice's worth of rows kept off in one pull: its vault, reason, whether set aside, and its items. */
export interface ItemReplayGroup {
  readonly vaultId: string;
  readonly reason: string;
  readonly setAside: boolean;
  readonly count: number;
  /** The item's name when the group counts one item that is not set aside (a set-aside row is never named). */
  readonly itemName: string | null;
  /** The item's id when the group counts one item. */
  readonly itemId: string | null;
}

/** The rows the counter kept off in one pull, grouped as they are said: one notice per vault, reason and set-aside. */
export class ItemReplayTally {
  private readonly byKey = new Map<string, { vaultId: string; reason: string; setAside: boolean; items: { id: string; name: string | null }[] }>();

  add(vaultId: string, reason: string, itemId: string, itemName: string | null, setAside = false): void {
    const key = JSON.stringify([vaultId, reason, setAside]);
    const g = this.byKey.get(key) ?? { vaultId, reason, setAside, items: [] };
    if (!g.items.some((i) => i.id === itemId)) g.items.push({ id: itemId, name: itemName });
    this.byKey.set(key, g);
  }

  groups(): ItemReplayGroup[] {
    return [...this.byKey.values()].map((g) => {
      const one = g.items.length === 1 ? g.items[0]! : null;
      const name = one !== null && !g.setAside && one.name !== null && one.name.trim() !== "" ? one.name : null;
      return { vaultId: g.vaultId, reason: g.reason, setAside: g.setAside, count: g.items.length, itemName: name, itemId: one?.id ?? null };
    });
  }
}
