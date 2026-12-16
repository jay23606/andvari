import * as T from "./copy.ts";
import type { CopyLeftOut, CopyToast, CopyWaits, PendingSave } from "./messages";
import { SLOT_MAX, slotText } from "./slottext.ts";
import { shownVaultName } from "./vaultname.ts";

/**
 * The save/update banner's words (security review 2026-10, branch A11, q14). Pure and DOM-free so it is node-testable;
 * content-ui.ts renders the parts. The banner always names the DESTINATION vault (the name decrypted under a key this
 * browser holds, never a server label), and an Update into a vault other than the in-force personal vault says so in
 * words: whoever else holds that vault can read the new password.
 */
export interface OfferPart {
  text: string;
  hl: boolean;
  /** A highlighted slot's value apart from the quotation marks around it, for the page to draw the value inside an
   *  isolate (content-ui.ts appendParts); `text` is open + value + close. */
  slot?: { open: string; value: string; close: string };
}

export { SLOT_MAX, slotText };

/** Design 2026-11-15 §12.2 rule 4: the extension writes only to the personal vault, so a changed password for a
 *  login in a shared vault is not an Update offer: it is this notice, and its one button only closes the banner. */
export function sharedLoginNotice(p: PendingSave): boolean {
  return p.updatesItemId !== null && p.vaultShared !== false;
}

/**
 * [template]'s words as parts, each `{n}` slot a highlighted part holding `values[n]` (as text, never markup). A slot
 * with quotation marks around it in the template ("“{1}”") takes them into the highlight. Empty text parts are left
 * out, so a line's parts read exactly as the line. Every value passes through slotText.
 */
export function slotParts(template: string, ...values: string[]): OfferPart[] {
  const parts: OfferPart[] = [];
  const re = /“?\{(\d+)\}”?/g;
  let at = 0;
  for (const m of template.matchAll(re)) {
    const i = m.index ?? 0;
    if (i > at) parts.push({ text: template.slice(at, i), hl: false });
    const v = slotText(values[Number(m[1])] ?? m[0]);
    const open = m[0].startsWith("“") ? "“" : "";
    const close = m[0].endsWith("”") ? "”" : "";
    parts.push({ text: `${open}${v}${close}`, hl: true, slot: { open, value: v, close } });
    at = i + m[0].length;
  }
  if (at < template.length) parts.push({ text: template.slice(at), hl: false });
  return parts;
}

/** What the banner's primary press asks the worker: save where the banner names, or save this one login in the
 *  personal vault (a new login whose vault the write gate refuses has no press that saves there). */
export type OfferAction = "save" | "savePersonal";

export function saveOfferCopy(p: PendingSave): { parts: OfferPart[]; primary: string; action: OfferAction } {
  const named = p.vaultName ?? null;
  // A banner's sentence comes from its vault's kind (the worker tells it from the vault id against the personal
  // vault's), never from the name: a shared vault is always called a shared vault, whatever it is named, and the
  // personal vault is always named by the name andvari writes. A shared name that reads as the personal row's, or as
  // nothing, is not shown (vaultname.ts shownVaultName): a second line, after the kind.
  const sharedName = named === null ? null : shownVaultName(named, false);
  if (sharedLoginNotice(p)) {
    const parts = sharedName !== null ? slotParts(T.SHARED_LOGIN_NOTICE, sharedName) : slotParts(T.SHARED_LOGIN_NOTICE_UNNAMED);
    return { parts, primary: T.OK, action: "save" };
  }
  // A new login whose vault the write gate refuses (only a shared vault ever is): the banner says so, and its one press
  // saves this login in the personal vault; a change of the popup's switch offers the banner again.
  if (!p.updatesItemId && p.vaultRefused === true) {
    const parts = sharedName !== null ? slotParts(T.SAVE_LOGIN_VAULT_NOT_WRITABLE, p.host, sharedName) : slotParts(T.SAVE_LOGIN_VAULT_NOT_WRITABLE_UNNAMED, p.host);
    return { parts, primary: T.SAVE_IN_PERSONAL, action: "savePersonal" };
  }
  if (p.updatesItemId) {
    // The existing item's username too: auto-saved items are named after the host, so the name alone can't
    // distinguish a password change from a wrong-account merge (2b guard).
    const item = p.updatesItemName ?? T.THIS_LOGIN;
    const user = p.updatesItemUsername || null;
    // The saved login's own host, which says which login would change (on a sibling host the page's is another). A
    // pending an older worker kept carries none: then the page's host, whose site the login shares.
    const at = p.updatesItemHost || p.host;
    // The login's vault by kind: the personal vault only where the worker says so from the vault id (an update with no
    // kind, such as one an older worker kept, is a shared vault); never the stored name of either.
    const parts =
      p.updatesPersonal === true
        ? user !== null
          ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN, item, user, at, T.VAULT_ROW_PERSONAL)
          : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN, item, at, T.VAULT_ROW_PERSONAL)
        : sharedName !== null
          ? user !== null
            ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED, item, user, at, sharedName)
            : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED, item, at, sharedName)
          : user !== null
            ? slotParts(T.UPDATE_PASSWORD_OFFER_USER_AT_IN_SHARED_UNNAMED, item, user, at)
            : slotParts(T.UPDATE_PASSWORD_OFFER_AT_IN_SHARED_UNNAMED, item, at);
    return { parts, primary: T.UPDATE, action: "save" };
  }
  // A new login: the shared vault by kind; the personal vault where one is named (a login caught while locked names no
  // vault yet, and says only "to andvari").
  const parts =
    p.vaultShared === true
      ? sharedName !== null
        ? slotParts(T.SAVE_LOGIN_OFFER_IN_SHARED, p.host, sharedName)
        : slotParts(T.SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED, p.host)
      : named !== null && named !== ""
        ? slotParts(T.SAVE_LOGIN_OFFER_IN, p.host, T.VAULT_ROW_PERSONAL)
        : slotParts(T.SAVE_LOGIN_OFFER, p.host);
  return { parts, primary: T.SAVE, action: "save" };
}

/** Where a new login was saved, as the save's answer carries it: the kind of the vault it landed in (`savedShared`, from
 *  the vault id, never the name), the shared vault's shown name where it reads, and the vault an earlier try whose answer
 *  was lost may also have saved it in. Updates and cards carry no kind. */
export interface SavedWhere {
  savedIn?: string;
  savedShared?: boolean;
  alsoMaybeIn?: { shared: boolean; name?: string };
}

const plain = (text: string): OfferPart[] => [{ text, hl: false }];

/** The toast after a save, as parts: the line for the vault the login landed in, by its kind, and after it the line for
 *  another vault an earlier try may also have saved it in. A vault's name is a slot, drawn as the banner draws one. */
export function savedToastParts(r: SavedWhere): OfferPart[] {
  let line: OfferPart[];
  if (r.savedShared === true) {
    const name = typeof r.savedIn === "string" ? shownVaultName(r.savedIn, false) : null;
    line = name !== null ? slotParts(T.SAVED_IN_SHARED, name) : plain(T.SAVED_IN_SHARED_UNNAMED);
  } else if (r.savedShared === false) {
    line = slotParts(T.SAVED_IN, T.VAULT_ROW_PERSONAL);
  } else {
    line = plain(T.SAVED_TO_HOARD);
  }
  const also = r.alsoMaybeIn;
  if (also === undefined || r.savedShared === undefined) return line;
  if (!also.shared) return [...line, ...plain(` ${T.SAVED_ALSO_MAYBE_IN_PERSONAL}`)];
  const earlier = typeof also.name === "string" ? shownVaultName(also.name, false) : null;
  return [...line, ...plain(" "), ...(earlier !== null ? slotParts(T.SAVED_ALSO_MAYBE_IN_SHARED, earlier) : plain(T.SAVED_ALSO_MAYBE_IN_SHARED_UNNAMED))];
}

/**
 * The save's result line, in place of its success words, when the other version's conflict copy landed without files
 * the server no longer holds for this account ([c], background.ts). The saved item's name and each file's name are
 * slots, read as the banner reads every name (slotText); an item name with nothing to show takes the form that names no
 * item (“It also changed elsewhere”). One file: its name, or the count-only form where it has none. Several: every name, in curly quotes, joined as
 * “a”, “b” and “c”, only when every one is known; otherwise the count-only form, so no list is partial. A one-time code
 * add says “One-time code added.” in place of “Saved.”.
 */
export function copyLeftOutParts(c: CopyLeftOut): OfferPart[] {
  const names = c.fileNames.map((n) => (typeof n === "string" && slotText(n).trim() !== "" ? n : null));
  const count = names.length;
  const known = names.every((n) => n !== null) ? (names as string[]) : null;
  let template = count === 1 ? (known !== null ? T.COPY_LEFT_OUT_ONE : T.COPY_LEFT_OUT_ONE_UNNAMED) : known !== null ? T.COPY_LEFT_OUT_MANY : T.COPY_LEFT_OUT_MANY_UNNAMED;
  if (c.kind === "totp") template = T.COPY_LEFT_OUT_CODE_ADDED + template.slice(T.COPY_LEFT_OUT_SAVED.length);
  const item = c.itemName;
  if (slotText(item).trim() === "") template = template.replace(T.COPY_LEFT_OUT_NAMED, T.COPY_LEFT_OUT_BLANK);
  return fileListParts(template, item, count, known);
}

/** [template] filled: {0} the item, {1} the one file's name or the count, {2} every name ([known]) in curly quotes, joined
 *  as “a”, “b” and “c”, as the left-out and the not-opened lines both list them. */
function fileListParts(template: string, item: string, count: number, known: string[] | null): OfferPart[] {
  const second = count === 1 ? (known !== null ? known[0]! : "") : String(count);
  const at = template.indexOf("{2}");
  if (at < 0) return slotParts(template, item, second);
  return [...slotParts(template.slice(0, at), item, second), ...nameListParts(known!), ...slotParts(template.slice(at + 3))];
}

/** [names], each a slot in curly quotes, joined as “a”, “b” and “c”. */
function nameListParts(names: readonly string[]): OfferPart[] {
  const list: OfferPart[] = [];
  names.forEach((n, i) => {
    if (i > 0) list.push({ text: i === names.length - 1 ? T.COPY_LEFT_OUT_LIST_AND : ", ", hl: false });
    const v = slotText(n);
    list.push({ text: `“${v}”`, hl: true, slot: { open: "“", value: v, close: "”" } });
  });
  return list;
}

/** {@link copyLeftOutParts} as one line of text, as the popup's result line says it. */
export function copyLeftOutLine(kind: CopyLeftOut["kind"], itemName: string, fileNames: readonly (string | null)[]): string {
  return copyLeftOutParts({ kind, itemName, fileNames: [...fileNames] })
    .map((x) => x.text)
    .join("");
}

/**
 * A popup notice said once: a held conflict copy of [itemName] landed without the files named [fileNames] (null where a
 * file names none), each of which downloaded but would not open on 3 separate syncs. Names are slots as in the left-out
 * line; one file: its name, or the no-name form; several: every name only when every one is known; a blank item name
 * takes the form that names no item. Never on the page's toast.
 */
export function copyUnopenedParts(itemName: string, fileNames: readonly (string | null)[]): OfferPart[] {
  const names = fileNames.map((n) => (typeof n === "string" && slotText(n).trim() !== "" ? n : null));
  const count = names.length;
  const known = names.every((n) => n !== null) ? (names as string[]) : null;
  let template = count === 1 ? (known !== null ? T.COPY_UNOPENED_ONE : T.COPY_UNOPENED_ONE_UNNAMED) : known !== null ? T.COPY_UNOPENED_MANY : T.COPY_UNOPENED_MANY_UNNAMED;
  if (slotText(itemName).trim() === "") template = template.replace(T.COPY_UNOPENED_NAMED, T.COPY_UNOPENED_BLANK);
  return fileListParts(template, itemName, count, known);
}

/**
 * A popup notice said once: the held conflict copy of [itemName] was given up and its record removed.
 * [why] "reader" (the vault is now reader-only for this account), "unreadable" (the held record no longer opens) and
 * "refused" (the server refused the copy for good) take the form with the pointer to the item's history; "gone" (the
 * vault is no longer open to this account) the form without it. A blank item name takes the forms that name no item.
 * Never on the page's toast.
 */
export function copyDroppedParts(itemName: string, why: "reader" | "gone" | "unreadable" | "refused"): OfferPart[] {
  let template = why === "gone" ? T.COPY_DROPPED_GONE : T.COPY_DROPPED_READER;
  if (slotText(itemName).trim() === "") template = template.replace(T.COPY_DROPPED_NAMED, T.COPY_DROPPED_BLANK).replace(T.COPY_DROPPED_POINTER, T.COPY_DROPPED_POINTER_BLANK);
  return slotParts(template, itemName);
}

/**
 * A popup notice said once: one held conflict copy of [itemName] landed without files for both reasons:
 * [gone] the server no longer holds for this account, [unopened] downloaded but would not open on 3 separate syncs
 * (null where a file names none). Every name known: each list named; else the form without names; a blank item name is
 * the blank form, which names no file either. Never on the page's toast.
 */
export function copyJoinedParts(itemName: string, gone: readonly (string | null)[], unopened: readonly (string | null)[]): OfferPart[] {
  const named = (n: string | null): n is string => typeof n === "string" && slotText(n).trim() !== "";
  const count = String(gone.length + unopened.length);
  if (slotText(itemName).trim() === "") return slotParts(T.COPY_JOINED_BLANK, itemName, count);
  if (!gone.every(named) || !unopened.every(named)) return slotParts(T.COPY_JOINED_UNNAMED, itemName, count);
  const t = T.COPY_JOINED;
  const at2 = t.indexOf("{2}");
  const at3 = t.indexOf("{3}");
  return [...slotParts(t.slice(0, at2), itemName, count), ...nameListParts(gone as string[]), ...slotParts(t.slice(at2 + 3, at3)), ...nameListParts(unopened as string[]), ...slotParts(t.slice(at3 + 3))];
}

/**
 * A popup notice said once per vault: andvari saved [count] items over changes made elsewhere, which stay in the items'
 * history (CopySavedOver). One item: named by [itemName] (as saved, its copy mark included) where that reads, and in
 * the vault [vaultName] where it has a name to show; several: the count, and the vault where it has a name to show.
 * Names are slots, read as the banner reads names.
 */
export function savedOverParts(itemName: string, count: number, vaultName: string | null | undefined): OfferPart[] {
  const vault = typeof vaultName === "string" && slotText(vaultName).trim() !== "" ? vaultName : null;
  if (count > 1) return vault !== null ? slotParts(T.SAVED_OVER_MANY, String(count), vault) : slotParts(T.SAVED_OVER_MANY_NO_VAULT, String(count));
  if (slotText(itemName).trim() === "") return vault !== null ? slotParts(T.SAVED_OVER_ONE_UNNAMED, vault) : plain(T.SAVED_OVER_ONE_BLANK);
  return vault !== null ? slotParts(T.SAVED_OVER_ONE, itemName, vault) : slotParts(T.SAVED_OVER_ONE_NO_VAULT, itemName);
}

/** A copy notice as the worker gives it to the popup (Res<"status">.copyNotices), its words only. */
type CopyNoticeWords = CopyLeftOut & { unopened?: readonly (string | null)[]; dropped?: "reader" | "gone" | "unreadable" | "refused"; savedOver?: { itemIds: readonly string[]; vaultName?: string } };

/** One copy notice as the popup words it: the saved-over line for its own kind, the given-up line for a copy given up,
 *  the joined line for one that left out files for both reasons, the not-opened line for one that left out files that
 *  would not open, the left-out line for one that left out files the server no longer holds. */
export function copyNoticeLine(n: CopyNoticeWords): string | null {
  const text = (parts: OfferPart[]) => parts.map((x) => x.text).join("");
  if (n.savedOver !== undefined) return text(savedOverParts(n.itemName, n.savedOver.itemIds.length, n.savedOver.vaultName));
  if (n.dropped !== undefined) return text(copyDroppedParts(n.itemName, n.dropped));
  const unopened = n.unopened ?? [];
  if (unopened.length > 0 && n.fileNames.length > 0) return text(copyJoinedParts(n.itemName, n.fileNames, unopened));
  if (unopened.length > 0) return text(copyUnopenedParts(n.itemName, unopened));
  return copyLeftOutLine(n.kind, n.itemName, n.fileNames);
}

/** The lines of the copy notices the worker gives the popup (Res<"status">.copyNotices), each as the popup words it. */
export function copyNoticeLines(notices: readonly CopyNoticeWords[] | undefined): string[] {
  return (notices ?? []).map(copyNoticeLine).filter((l): l is string => l !== null);
}

/** [template] with the two swaps: “One-time code added.” in place of “Saved.” for a code add, and the blank-name part
 *  (“It also changed elsewhere”) where the item has no name to show, or none may be shown. */
function copyLineTemplate(template: string, kind: CopyLeftOut["kind"], named: boolean): string {
  let t = kind === "totp" ? T.COPY_LEFT_OUT_CODE_ADDED + template.slice(T.COPY_LEFT_OUT_SAVED.length) : template;
  if (!named) t = t.replace(T.COPY_LEFT_OUT_NAMED, T.COPY_LEFT_OUT_BLANK);
  return t;
}

/**
 * The popup's result line while the save's conflict copy is held unsent ([c], background.ts): the stored-copy line where
 * it is held in this browser's store; the memory-only line where it is held in the worker's memory only, then with its
 * pointer to the item's history (it needs the name, so not for an item with no name to show). The item's name is a
 * slot, read as the banner reads names.
 */
export function copyWaitsParts(c: CopyWaits): OfferPart[] {
  const named = slotText(c.itemName).trim() !== "";
  const line = slotParts(copyLineTemplate(c.inMemoryOnly ? T.COPY_WAITS_MEMORY_ONLY : T.COPY_WAITS, c.kind, named), c.itemName);
  if (!c.inMemoryOnly || !named) return line;
  return [...line, ...plain(" "), ...slotParts(T.COPY_WAITS_MEMORY_ONLY_POINTER, c.itemName)];
}

/** {@link copyWaitsParts} as one line of text, as the popup's result line says it. */
export function copyWaitsLine(c: CopyWaits): string {
  return copyWaitsParts(c)
    .map((x) => x.text)
    .join("");
}

/** The popup's second line under a waiting copy's line while its last refusal was quota_exceeded ([c].storageFull): the
 *  form for the personal vault or a vault this account owns, or the form for a vault someone else owns; null otherwise. Never on the page's toast, which is told no reason (CopyToast). */
export function copyStorageFullLine(c: CopyWaits): string | null {
  return c.storageFull === "yours" ? T.COPY_WAITS_STORAGE_FULL_YOURS : c.storageFull === "theirs" ? T.COPY_WAITS_STORAGE_FULL_THEIRS : null;
}

/**
 * The in-page toast after a save whose conflict copy landed without some files or waits ([t]): the left-out, the
 * stored-copy or the memory-only line with NO name at all, since a page can reach what the extension draws in it: the
 * blank-name form (“It also changed elsewhere”), the left-out forms without file names (one file with no name; several,
 * not every name known), the memory-only line without its pointer, and the saved-over line in its two forms that name
 * neither an item nor a vault. The named forms are the popup's only.
 */
export function copyToastParts(t: CopyToast): OfferPart[] {
  if (t.state === "leftOut") return slotParts(copyLineTemplate(t.count === 1 ? T.COPY_LEFT_OUT_ONE_UNNAMED : T.COPY_LEFT_OUT_MANY_UNNAMED, "save", false), "", String(t.count));
  if (t.state === "savedOver") return savedOverParts("", t.count, null);
  return plain(copyLineTemplate(t.inMemoryOnly ? T.COPY_WAITS_MEMORY_ONLY : T.COPY_WAITS, "save", false));
}

/** {@link copyToastParts} as one line of text, as the toast shows it. */
export function copyToastLine(t: CopyToast): string {
  return copyToastParts(t)
    .map((x) => x.text)
    .join("");
}

/** The toast after a save as one line of text: savedToastParts read in order. */
export function savedToast(r: SavedWhere): string {
  return savedToastParts(r)
    .map((x) => x.text)
    .join("");
}
