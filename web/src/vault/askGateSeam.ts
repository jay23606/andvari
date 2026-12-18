import type { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { ItemCheck } from "../api/types";
import type { Account } from "./account";
import { askNoticeFor, askPasswordUnlocked, askPlaceOf, askSettingKey, type WebAskGate, webAskGateOf } from "./askgate";
import { type AskGate, type AskNotice, type ItemWire, type SecretUse, VaultStore } from "./store";

/*
 * THE WEB VAULT'S SEAM FOR THE ASK'S TESTS: the only file of these tests that whoever builds the change may edit, and
 * only to align a name with the real code. Every entry says what it must MEAN; a real API that cannot keep that meaning is a
 * question for a written security review, not an edit. Nothing here may decide an outcome a test asserts: an entry hands a
 * value over or makes one call, nothing else.
 *
 * Today (read at the code the tests were written against, with items closed in memory) the store's gate is the
 * AskGateStub, so the right-hand sides below are what exists now; the tests that need the real gate are red, by name.
 */

/**
 * One browser profile: what a browser keeps for the ask across its tabs, reloads and restarts (the count of wrong
 * answers, the five-wrong lock's notice, the setting). Two values of this type are two different browsers (or two
 * devices). Today nothing reads it.
 */
export interface AskBrowser {
  readonly storage: ReturnType<typeof memoryStorage>;
}

/** MEANING: a new, empty browser profile (nothing kept for any account). */
export function newBrowser(): AskBrowser {
  return { storage: memoryStorage() };
}

/**
 * MEANING: a new TAB of [browser] (or the same tab after a reload) with the vault of [account] open in it, as the web
 * vault builds its store at an unlock or a tab's restore: the store's ask gate is the real one, keeping what it keeps
 * across tabs in [browser]. Nothing is unlocked with the master password here (a correct master-password unlock is
 * [passwordUnlocked]).
 */
export function storeIn(browser: AskBrowser, api: ApiClient, account: Account, wire: ItemWire): VaultStore {
  return new VaultStore(api, account, undefined, undefined, wire, askPlaceOf(browser.storage));
}

/** MEANING: the store's ask gate, the one every screen of that tab draws and answers. */
export function gateOf(store: VaultStore): AskGate {
  return store.askGate;
}

/** MEANING: the tab's vault locks (the person's Lock, or the idle lock): the store's session ends. */
export function lock(store: VaultStore): void {
  store.close();
}

/**
 * MEANING: this tab has heard the lock that the fifth wrong answer to the ask sets off for the store's account (in
 * this tab or in another tab of the same browser), the signal on which the web vault locks every open tab of that
 * account. Today there is no such signal: false.
 */
export function askLockHeard(store: VaultStore): boolean {
  return webAskGateOf(store)?.lockHeard === true;
}

/**
 * MEANING: the five-wrong lock's notice for [userId] as the lock screen of a NEW tab or a reload of [browser] reads it,
 * BEFORE any unlock ("ask-locked-after-wrong-answers"), or null when there is none. Today there is none: null.
 */
export function noticeBeforeUnlock(browser: AskBrowser, userId: string): AskNotice | null {
  return askNoticeFor(askPlaceOf(browser.storage), userId);
}

/**
 * MEANING: a correct unlock with the master password of [account] happened in [browser] (the unlock screen's own
 * road): the count of wrong answers and the notice of that account are cleared. Today nothing is kept, so nothing.
 */
export function passwordUnlocked(browser: AskBrowser, account: Account): void {
  askPasswordUnlocked(askPlaceOf(browser.storage), account.userId);
}

/**
 * MEANING: whatever [browser] keeps for the ask-again setting of [userId] is made unreadable (a value of the wrong
 * type, or bytes that do not parse), as a damaged profile would hold it. Today nothing is kept: nothing to spoil.
 */
export function spoilAskSetting(browser: AskBrowser, userId: string): void {
  browser.storage.set(askSettingKey(userId), "{");
}

/**
 * MEANING: what a screen reader hears for the editor's hidden field named [label] that holds its value KEPT (not
 * typed into, not shown), beyond the field's name: its accessible description, or the label itself where whoever builds
 * it puts the line there. The approved line ("editor-secret-kept-hint") is
 * "{0}, unchanged. Type a new one to replace it." with {0} the field's name. Null when the field says nothing more.
 * Today: the text of the elements its aria-describedby names, or null.
 */
export function keptFieldHeard(page: ParentNode, label: string): string | null {
  const field = page.querySelector(`[aria-label="${label}"]`);
  const ids = field?.getAttribute("aria-describedby");
  if (!field || !ids) return null;
  const doc = (field as unknown as { ownerDocument: Document }).ownerDocument;
  const said = ids
    .split(/\s+/)
    .map((id) => doc.getElementById(id)?.textContent ?? "")
    .join(" ")
    .trim();
  return said === "" ? null : said;
}

/**
 * MEANING (16 Dec; 17 Dec, read as the editor draws it now): what a sighted person sees standing in for the kept field
 * [field], as text, or null when nothing stands in. The editor draws the eight dots in a mask over the EMPTY field,
 * because a screen reader read placeholder dots one by one: an element of class "kept-mask" in the field's row (its
 * parent), aria-hidden and not itself hidden, followed at once by the field's hidden description (an element with the
 * hidden attribute whose id the field's aria-describedby names). Each such mask's text is read; a "kept-mask" in the
 * row drawn any other way makes the whole reading null. The older form, the dots as the field's placeholder, is still
 * read wherever a placeholder is drawn. Two or more stand-ins are joined by a space, so a field drawn both ways never
 * reads as one mask.
 */
export function keptStandIn(field: HTMLInputElement | HTMLTextAreaElement): string | null {
  const seen: string[] = [];
  if (field.placeholder !== "") seen.push(field.placeholder);
  const named = (field.getAttribute("aria-describedby") ?? "").split(/\s+/).filter((id) => id !== "");
  const row = field.parentElement;
  const masks = row === null ? [] : Array.from(row.children).filter((e) => e.classList.contains("kept-mask"));
  for (const mask of masks) {
    const said = mask.nextElementSibling;
    const drawn = mask.getAttribute("aria-hidden") === "true" && !mask.hasAttribute("hidden") && said !== null && said.hasAttribute("hidden") && named.includes(said.id);
    if (!drawn) return null;
    seen.push(mask.textContent ?? "");
  }
  return seen.length === 0 ? null : seen.join(" ");
}

/**
 * MEANING: the history's Show of ONE earlier version (decided: it asks per version): the store's gate is asked
 * for the password of the version [rev] of [itemId] in [vaultId], for [use], as `requestSecret` is asked for a field: at
 * once inside the grace, after the yes outside it; it resolves once with that version's password, or with null after a
 * cancel, a lock (the lock after five wrong answers included), when a later request takes its place, or when [rev] is
 * not one of the item's versions. The history is open (its versions read) before the call.
 * Today there is no such call: the history's Show opens the version whole and reads its password, asking nothing; that
 * is what this does now. The real call: the gate's `requestVersionPassword(itemId, vaultId, rev, use)`.
 */
export async function requestVersionPassword(store: VaultStore, itemId: string, vaultId: string, rev: number, use: SecretUse): Promise<string | null> {
  return (store.askGate as WebAskGate).requestVersionPassword(itemId, vaultId, rev, use);
}

/*
 * The store-internal roads (decided). Each does its whole work inside the store and hands nothing of an item's
 * secrets back by any route: not in its answer, not to a callback ([heard] stands for every callback the road takes),
 * not in an event, and not in a field left on the store. None exists yet: the screens open the items whole and write
 * them. Each entry below is ONE call of the store's road once it exists; until then it throws, by name.
 */

/**
 * MEANING: the history's Restore: the version [rev] of [itemId] in [vaultId] becomes the live item (written over it,
 * bound to its vault), all inside the store. Resolves with whatever the road answers.
 */
export async function restoreVersion(store: VaultStore, itemId: string, vaultId: string, rev: number, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.restoreItemVersion(itemId, vaultId, rev);
}

/**
 * MEANING: the health screen's clean-up of duplicates: [keepId] is kept and takes what the clean-up keeps of the
 * [memberIds] (the cluster, [keepId] among them); the others go. All inside the store. Resolves with whatever the road
 * answers.
 */
export async function mergeDuplicates(store: VaultStore, memberIds: readonly string[], keepId: string, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.mergeDuplicates(memberIds, keepId);
}

/**
 * MEANING: the staleness screen's record of a check of [itemId]'s password ([check]: a verdict, a snooze or its end),
 * written on the item inside the store, every other field of the item kept as stored. Resolves with whatever the road
 * answers.
 */
export async function recordCheck(store: VaultStore, itemId: string, check: ItemCheck, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.recordCheck(itemId, check);
}

/**
 * MEANING (16 Dec): the health screen's breach check (spec 03 section 8, k-anonymity), all inside the store: each
 * distinct login password is hashed in the store, [range] is called once per 5-hex prefix and answers that range's
 * text (or null when it could not be fetched), and the match is made in the store. Resolves with each password's
 * mark (a keyed mark, as the store's itemMarks names it) to its count; a password whose range failed is absent.
 * [range] is the only thing the road hands anything to, and it gets only the prefix.
 */
export async function checkBreaches(store: VaultStore, range: (prefix: string) => Promise<string | null>, heard: (value: unknown) => void): Promise<ReadonlyMap<string, number>> {
  return (await store.checkBreaches(range, heard)).counts;
}

/**
 * MEANING (16 Dec): the trash's Restore: the deleted [itemId]'s last version in [vaultId] becomes a live item again,
 * opened and written inside the store; it answers counts only (how many files it named and how many were left out),
 * never the item. Resolves with whatever the road answers.
 */
export async function restoreFromTrash(store: VaultStore, itemId: string, vaultId: string, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.restoreFromTrash(itemId, vaultId);
}

/**
 * MEANING (16 Dec): the CSV export's warnings (spec 06), worked out inside the store over every item the CSV would
 * write, so the panel can draw them before the export's ask: the items by the names their closed forms show, the
 * columns of the cells a spreadsheet would read as formulas, and counts. Never a cell's text or its length. Resolves
 * with whatever the road answers.
 */
export async function csvFormulaCheck(store: VaultStore, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.csvFormulaCheck();
}

/**
 * MEANING (16 Dec, f): the health screen's "not duplicates" for the cluster [memberIds] (with [restore], its undo, back
 * on the list), written on each member inside the store with every other field of it kept. Resolves with whatever the
 * road answers (counts, or the fixed sentence of a refusal); never a member.
 */
export async function dismissDuplicates(store: VaultStore, memberIds: readonly string[], restore: boolean, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.dismissDuplicates(memberIds, restore);
}

/**
 * MEANING (16 Dec, g): the health screen's Merge button for the exact cluster [memberIds], keeping [keepId]: the
 * union clean-up (the survivor carries every datum, the others' sites joined onto it), planned and written inside
 * the store from the members it opens there. Resolves with whatever the road answers; never a member.
 */
export async function mergeDuplicatesUnion(store: VaultStore, memberIds: readonly string[], keepId: string, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  const planned = await store.mergeDuplicates(memberIds, keepId, { union: true, probe: true });
  if (planned.kind === "refused") return planned;
  return store.mergeDuplicates(memberIds, keepId, { union: true });
}

/**
 * MEANING (16 Dec, h): the import panel's plan of the CSV file [csv] for the vault [vaultId], compared with the
 * vault's items INSIDE the store (the store-owned twin of planImport over importProjections). Resolves with whatever
 * the road answers (the file's own rows as planned items, and the report by names); never a stored value.
 */
export async function planImportInside(store: VaultStore, csv: Uint8Array, vaultId: string, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.importPlan(csv, vaultId);
}

/**
 * MEANING (16 Dec, j): the item detail's one-time code row for [itemId]: ONE call of the store's gated road to the
 * CURRENT code (the ask first, where it asks). Resolves with whatever the road answers: at most the current code, its
 * seconds left and its period; never the key.
 */
export async function oneTimeCodeOf(store: VaultStore, itemId: string, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.oneTimeCode(itemId);
}

/**
 * MEANING (16 Dec, j): the item detail's breach check of the login [itemId]: ONE call of the store's own check, which
 * hashes the password inside the store and fetches only its 5-hex prefix through [range]. Resolves with whatever the
 * road answers (a count, or nothing); asks nothing.
 */
export async function checkBreachOf(store: VaultStore, itemId: string, range: (prefix: string) => Promise<string | null>, heard: (value: unknown) => void): Promise<unknown> {
  void heard;
  return store.checkBreach(itemId, range);
}
