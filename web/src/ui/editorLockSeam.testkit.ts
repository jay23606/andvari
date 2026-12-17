import { vi } from "vitest";
import { clearSession, wipeLocalAccountState, wipeVaultCache } from "./session";
import type { Vault } from "./Vault";

/**
 * THE SEAM OF THE WEB TESTS of this set: the only web test file that whoever makes the change may edit, and only to
 * align a name (a function, a mark on the page, a label, a key) with the code the change adds. The tests were written
 * ahead of the change, from a written review; no assertion, fixture value or rig step outside this file changes without
 * that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they type-check against the real code and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning, or a
 * read of the product's own mark on the page. A body holds no rule of its own (no `if` on the kind, no filter, no
 * timing): the rule is the product's. A mark is a test id or a data attribute, never the words of a line: the tests read
 * kinds, keys and ids, and the words belong to whoever words the product. An entry that cannot keep its meaning with
 * the real code is a question for the written review, not an edit.
 */

/** The outcome of the generate offer's save, as the page says it. */
export const OUTCOME = {
  /** The server took the new password. */
  APPLIED: "APPLIED",
  /** Not sent yet, kept at rest in this browser's offline copy until it can be sent. */
  WAITING: "WAITING",
  /** Not saved: the save's own failure is said. */
  FAILED: "FAILED",
} as const;
export type Outcome = (typeof OUTCOME)[keyof typeof OUTCOME];

/** What the next unlock says a lock closed before it was saved: the editor of an existing item, or of a new one. */
export const RECORD = {
  /** An existing item's editor; while the tab lives, the line names the item. */
  EDIT: "EDIT",
  /** A new item's editor; never named. */
  NEW_ITEM: "NEW_ITEM",
} as const;
export type RecordKind = (typeof RECORD)[keyof typeof RECORD];

// ---- the generate offer ----

/**
 * MEANING: the label of the control that makes the generate offer: drawn on the row that Health's Staleness tab shows
 * after a "Wrong password" verdict, it starts the change of that login's password.
 *
 * TODAY: its label. MUST BECOME: unchanged, or its new label if the change words it anew.
 */
export const GENERATE_OFFER_LABEL = "Generate a new password";

/**
 * PLACEHOLDER. MEANING: the element of the page that says the outcome of the generate offer's save, said as any save's
 * outcome is: one of [OUTCOME]. Null while the page says none. Found by its mark.
 *
 * TODAY: an element carrying `data-generate-save`; no element carries it today, so null. MUST BECOME: the product's mark
 * of that element.
 */
export function outcomeMark(page: ParentNode): Element | null {
  return page.querySelector("[data-generate-save]");
}

/**
 * PLACEHOLDER. MEANING: the kind [mark] (an element [outcomeMark] found) says, as one of [OUTCOME].
 *
 * TODAY: the value of its `data-generate-save` attribute as it stands. MUST BECOME: the product's mark of the kind,
 * mapped one to one to [OUTCOME].
 */
export function outcomeKind(mark: Element): string | null {
  return mark.getAttribute("data-generate-save");
}

/**
 * PLACEHOLDER. MEANING: the element of the page that gives the person the site step (now change the password on the
 * site): the saved-first line. Null while it is not shown. It is an element of its own, apart from [outcomeMark].
 *
 * TODAY: today's line under the editor's password field, drawn as the editor opens from the offer, before anything is
 * saved. It carries no mark, so it is found here by words of it, the one place a test reads words, and only until the
 * change marks it. MUST BECOME: the product's mark of the site step, never words.
 */
export function siteStepMark(page: ParentNode): Element | null {
  return page.querySelector("[data-generate-site-step]");
}

// ---- what the next unlock says ----

/**
 * PLACEHOLDER. MEANING: the element by which the vault screen, drawn at an unlock, says that a lock closed an item's
 * editor before it was saved. Null where it says none. Found by its mark.
 *
 * TODAY: an element carrying `data-lock-closed-editor`; no element carries it today, so null. MUST BECOME: the
 * product's mark of that element.
 */
export function lockNoticeMark(page: ParentNode): Element | null {
  return page.querySelector("[data-lock-closed-editor]");
}

/**
 * PLACEHOLDER. MEANING: the kind [mark] (an element [lockNoticeMark] found) says, as one of [RECORD].
 *
 * TODAY: the value of its `data-lock-closed-editor` attribute as it stands. MUST BECOME: the product's mark of the
 * kind, mapped one to one to [RECORD].
 */
export function lockNoticeKind(mark: Element): string | null {
  return mark.getAttribute("data-lock-closed-editor");
}

// ---- the roads around it ----

/**
 * MEANING: this tab locks, as App locks it (the Lock control, the idle lock, a lock from another tab): the vault screen
 * goes, and with it its store and the open editor, and the lock saves nothing.
 *
 * TODAY: the screen taken down (App's lock changes its phase, which takes the vault screen down). MUST BECOME:
 * unchanged, or the product's lock road, where it notes the open editor outside the screen, followed by the screen taken
 * down.
 */
export async function lock(screen: { unmount(): Promise<void> }): Promise<void> {
  (await import("./editorcut")).lockClosesVault();
  await screen.unmount();
}

/**
 * MEANING: the page is loaded again in the same browser (a reload): everything the tab held in memory is gone, and its
 * localStorage, sessionStorage and IndexedDB stay. Returns the vault screen of the new page, to be drawn at its unlock.
 *
 * TODAY: the module registry emptied and the vault screen's module loaded again, so every module it loads starts afresh.
 * MUST BECOME: unchanged, unless the product keeps that memory where the vault screen's modules do not hold it.
 */
export async function loadPageAgain(): Promise<typeof Vault> {
  vi.resetModules();
  await (await import("../crypto/sodium")).initSodium();
  return (await import("./Vault")).Vault;
}

/**
 * PLACEHOLDER. MEANING: the person's own sign-out of [userId] in this browser, after the vault screen went: what App's
 * sign-out clears of the account in this browser, the record of an editor a lock closed included.
 *
 * TODAY: the two calls of App's sign-out that clear this browser's records of the account (its session record and its
 * offline copy); nothing clears that record, which does not exist. MUST BECOME: the same, and the product's own call
 * that clears that record, the very call App's sign-out makes.
 */
export async function signOut(userId: string): Promise<void> {
  (await import("./editorcut")).clearEditorCuts(userId);
  clearSession();
  await wipeVaultCache(userId);
}

/**
 * MEANING: this browser forgets the account [userId] ([email]: its address), as the Forget on the card after a deletion
 * whose outcome is not known does: everything this browser holds of the account goes, the record of an editor a lock
 * closed included.
 *
 * TODAY: that card's call. MUST BECOME: unchanged where the record goes with the account's own keys and memory; else
 * that call and the product's own call that clears the record, the one the Forget makes.
 */
export async function forget(userId: string, email: string): Promise<void> {
  await wipeLocalAccountState(userId, email, "unconfirmed");
}
