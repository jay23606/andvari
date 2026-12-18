/**
 * The per-item counter (spec 02, section 3): the extension's one rule for reading an item's counter, for the counter a
 * push seal writes, for what is done with a delivered row, and for the record of marks kept in the trusted store. The
 * same rule as core's and the web's (spec/test-vectors/itemcounter.json grades all three).
 *
 * An item's seal binds its vault, its id and its format version, not its rev, so a server that keeps old versions can
 * serve one again, or a deleted item, under a new rev. The sealed document carries a counter under {@link ITEM_COUNTER_KEY}:
 * every push seal writes one above the highest counter the worker knows for the item, the worker keeps a high-water mark
 * per item, and a version below the mark is never filled. The counter is taken out when an item is opened and written
 * again when it is sealed (background.ts), so nothing else sees it.
 */

/** The key of the counter: a top-level key of the sealed item document. */
export const ITEM_COUNTER_KEY = "itemV";

/** The highest value the counter takes, 2^53-1: a seal at it writes it again. */
export const ITEM_COUNTER_CEILING = 9007199254740991;

/** The worker's high-water mark for one item: the highest counter it applied, and whether the item stands deleted. */
export interface ItemMark {
  readonly v: number;
  readonly deleted: boolean;
}

/** What the worker does with a delivered row of an item (spec/test-vectors/itemcounter.json says what each means). */
export type ItemVerdict = "apply" | "keep-held" | "keep-deleted" | "set-aside" | "conflict-copy-held";

/** The notice kind of rows kept off by the counter, and its reasons. */
export const ITEM_REPLAY_KIND = "item-replay";
export const ITEM_REPLAY_OLDER = "older";
export const ITEM_REPLAY_DELETED = "deleted";
export const ITEM_REPLAY_OLDER_WON = "older-won";

/** [value] read as a counter: a JSON number that is a whole number from 0 to the ceiling counts; anything else is 0. */
export function counterValue(value: unknown): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0) return 0;
  return value === 0 ? 0 : value;
}

/** The counter [key] of an opened JSON document [doc] at its top level; 0 where it carries none. */
function counterAt(doc: unknown, key: string): number {
  if (typeof doc !== "object" || doc === null || Array.isArray(doc)) return 0;
  if (!Object.prototype.hasOwnProperty.call(doc, key)) return 0;
  return counterValue((doc as Record<string, unknown>)[key]);
}

/** The counter an opened item document carries; 0 where it carries none. */
export function counterOfDoc(doc: unknown): number {
  return counterAt(doc, ITEM_COUNTER_KEY);
}

/** [doc] without its counter: what every caller of an opened item gets. */
export function withoutCounter<T extends object>(doc: T): T {
  if (!Object.prototype.hasOwnProperty.call(doc, ITEM_COUNTER_KEY)) return doc;
  const { [ITEM_COUNTER_KEY]: _counter, ...rest } = doc as T & Record<string, unknown>;
  return rest as T;
}

/** The counter the decrypted item document [docJson] carries; 0 for a text that is not JSON. */
export function parseItemCounter(docJson: string): number {
  try {
    return counterOfDoc(JSON.parse(docJson));
  } catch {
    return 0;
  }
}

/** A vault meta record's counter `metaV` (spec 02, section 4), by the same rule: [metaJson] is the opened record. */
export function parseMetaV(metaJson: string): number {
  try {
    return counterAt(JSON.parse(metaJson), "metaV");
  } catch {
    return 0;
  }
}

/**
 * The counter a push seal writes: one above the highest of [mark]'s value, [held] (the counter of the version the
 * session holds) and [queued], each absent one counted as 0, and the ceiling again once the ceiling is reached.
 */
export function nextItemCounter(mark: ItemMark | null, held: number | null, queued: number | null): number {
  const top = Math.max(mark?.v ?? 0, held ?? 0, queued ?? 0);
  return top >= ITEM_COUNTER_CEILING ? ITEM_COUNTER_CEILING : Math.max(top, 0) + 1;
}

/**
 * What the worker does with a delivered row whose counter is [delivered] and whose conflict flag is [conflict], given its
 * [mark] for the item and the counter [held] of the version the session holds (null: none).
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

/** The mark after the worker opened a version a conflict displaced, of counter [v]: raised, never lowered. */
export function markDisplaced(old: ItemMark | null, v: number): ItemMark {
  if (old === null) return { v, deleted: false };
  return v > old.v ? { v, deleted: old.deleted } : old;
}

/**
 * The account's record of item marks as the trusted store holds it (`{ marks: { <itemId>: "v" | "v:d" } }`): the marks,
 * or null when the record is there and does not read as one (unknown, never empty). No record at all is no mark yet.
 * A mark text that does not read makes the whole record unknown: it is never taken as no mark, and the record, written
 * whole, is then never written over.
 */
export function decodeItemMarks(raw: unknown): Map<string, ItemMark> | null {
  const out = new Map<string, ItemMark>();
  if (raw === undefined) return out;
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return null;
  const marks = (raw as { marks?: unknown }).marks;
  if (typeof marks !== "object" || marks === null || Array.isArray(marks)) return null;
  for (const [itemId, text] of Object.entries(marks as Record<string, unknown>)) {
    const m = itemMarkFromText(text);
    if (m === null) return null;
    out.set(itemId, m);
  }
  return out;
}

/** [marks] as the record the trusted store keeps. */
export function encodeItemMarks(marks: ReadonlyMap<string, ItemMark>): { marks: Record<string, string> } {
  const out: Record<string, string> = {};
  for (const [itemId, m] of marks) out[itemId] = itemMarkText(m);
  return { marks: out };
}

/** The mark of [itemId] in the record [raw] (as the trusted store holds it); null when it holds none or does not read. */
export function markInRecord(raw: unknown, itemId: string): ItemMark | null {
  return decodeItemMarks(raw)?.get(itemId) ?? null;
}
