import { fill, LOCK_CLOSED_EDIT, LOCK_CLOSED_EDIT_AT_REST, LOCK_CLOSED_EDIT_AT_REST_ONE, LOCK_CLOSED_NEW_ITEM, LOCK_CLOSED_NEW_ITEMS } from "./copy";

/**
 * The web's own record of what a lock closed (the web runs no core; the natives' twin is core's LockCutKind EDIT and
 * ADDING): a LOCK that closes the vault screen while an item's editor holds work not saved is said at that account's
 * next unlock in this browser, once.
 *
 * - Only a lock records it. App's lock roads say so ({@link lockClosesVault}) just before they take the vault screen
 *   down, and the screen's close takes that word ({@link closedByLock}); a sign-out, an end the server or this browser
 *   made, a switch of account or a closed tab never says it, so nothing is noted.
 * - At rest (localStorage, under the account's own key, which a forgetting removes with the account's other keys): the
 *   kind and a count only. Never the item's name, its id or anything typed: names are vault content, and localStorage
 *   is plain.
 * - In memory, while this page lives: the names of the items whose editors were closed, so the next unlock in the same
 *   tab names the item. After a reload only the kind and the count are known, and the line names no item.
 * - Said once: the next unlock reads it ({@link editorCutLines}) and clears it ({@link clearEditorCuts}); the account's
 *   sign-out clears it too, and another account never reads it.
 */

/** The kinds of what a lock closed (core's names; the web's tests read them). */
export type EditorCutKind = "EDIT" | "NEW_ITEM";

/** One line the next unlock says, with its kind. */
export interface EditorCutLine {
  kind: EditorCutKind;
  text: string;
}

/** The record at rest: how many editors of each kind a lock closed. */
interface AtRest {
  edit: number;
  adding: number;
}

/** The account's key: `andvari.<what>.<userId>`, so a forgetting of the account removes it (session.ts isAccountScopedKey). */
const keyOf = (userId: string): string => `andvari.editorcut.${userId}`;

/** In memory only: per account, the names of the items whose editors a lock closed since the record began. */
const namesInMemory = new Map<string, string[]>();

/**
 * Whether the vault screen's next close is a lock's (set by App's lock roads, taken by the screen's close). One word for
 * the page, so it is kept on the page's global object under a registered symbol: every copy of this module the page
 * loads (a module loaded again) reads the same word.
 */
const LOCK_CLOSING: unique symbol = Symbol.for("andvari.editorcut.lockClosing");
type WithWord = { [LOCK_CLOSING]?: boolean };

/** App's lock roads, just before they take the vault screen down: that close is a lock's. */
export function lockClosesVault(): void {
  (globalThis as WithWord)[LOCK_CLOSING] = true;
}

/** The vault screen's close (and its opening, to drop a word no close took): whether a lock closes it now. Takes the word. */
export function closedByLock(): boolean {
  const g = globalThis as WithWord;
  const was = g[LOCK_CLOSING] === true;
  g[LOCK_CLOSING] = false;
  return was;
}

function readAtRest(userId: string): AtRest | null {
  try {
    const raw = localStorage.getItem(keyOf(userId));
    if (raw === null) return null;
    const v = JSON.parse(raw) as Partial<AtRest>;
    const edit = Number.isInteger(v.edit) && (v.edit as number) > 0 ? (v.edit as number) : 0;
    const adding = Number.isInteger(v.adding) && (v.adding as number) > 0 ? (v.adding as number) : 0;
    return edit + adding > 0 ? { edit, adding } : null;
  } catch {
    return null;
  }
}

/**
 * A lock closed [userId]'s editor that held work not saved: an existing item's ([kind] EDIT, [name] the item's name as
 * the vault holds it, kept in memory only) or a new item's (NEW_ITEM, never named).
 */
export function noteEditorCut(userId: string, kind: EditorCutKind, name: string): void {
  const before = readAtRest(userId);
  const now: AtRest = before ?? { edit: 0, adding: 0 };
  if (kind === "EDIT") now.edit += 1;
  else now.adding += 1;
  // The names go with the record: a record that is new starts with none from an earlier one.
  const names = before === null ? [] : (namesInMemory.get(userId) ?? []);
  if (kind === "EDIT" && name !== "") names.push(name);
  namesInMemory.set(userId, names);
  try {
    localStorage.setItem(keyOf(userId), JSON.stringify(now));
  } catch {
    /* storage refused: nothing is kept at rest, and nothing is said */
  }
}

/**
 * What [userId]'s next unlock says of the editors a lock closed, one line per kind; empty where nothing is recorded. An
 * edit is named where this page still holds the name of each edit recorded (the same tab), else it is told without one.
 * Reads only: {@link clearEditorCuts} clears once it is said.
 */
export function editorCutLines(userId: string): EditorCutLine[] {
  const r = readAtRest(userId);
  if (r === null) return [];
  const out: EditorCutLine[] = [];
  if (r.edit > 0) {
    const names = namesInMemory.get(userId) ?? [];
    if (names.length === r.edit) for (const n of names) out.push({ kind: "EDIT", text: fill(LOCK_CLOSED_EDIT, n) });
    else out.push({ kind: "EDIT", text: r.edit === 1 ? LOCK_CLOSED_EDIT_AT_REST_ONE : fill(LOCK_CLOSED_EDIT_AT_REST, String(r.edit)) });
  }
  if (r.adding > 0) out.push({ kind: "NEW_ITEM", text: r.adding === 1 ? LOCK_CLOSED_NEW_ITEM : fill(LOCK_CLOSED_NEW_ITEMS, String(r.adding)) });
  return out;
}

/** [userId]'s record gone, at rest and in memory: once said, and at the account's sign-out. */
export function clearEditorCuts(userId: string): void {
  namesInMemory.delete(userId);
  try {
    localStorage.removeItem(keyOf(userId));
  } catch {
    /* storage unreachable: nothing to remove */
  }
}
