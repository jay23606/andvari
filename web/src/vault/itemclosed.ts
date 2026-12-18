import type { ItemDoc } from "../api/types";
import { hkdfSha256 } from "../crypto/hkdf";
import { brand, composeShortExpiry, digitsOnly } from "./card";
import { holdsDeadPasskey } from "./passkey-boundary";

/**
 * The closed form of an item document: what the store keeps of an item between two uses. The whole document is opened
 * from the item's sealed envelope for one use (VaultStore.openItem) and nothing of it is kept.
 *
 * Kept, because the list, search, sort, icons and fill matching read them: the type, the name, the favourite mark, the
 * duplicate mark, the last check of a login; a login's user name and addresses; a passkey's public description (its
 * credential id, site id and name, user handle and names, algorithm and creation time); a card's brand and last four
 * digits; each attachment's id, name and size; the vault log head the item was stamped with.
 *
 * Closed, never kept: notes (a secure note's body included), a login's password, its one-time code key, its password
 * history, a passkey's private key, a card's holder, number, expiry, security code and postal code, each attachment's
 * file key, and every field this client does not know, at any level. Whether a closed field is set is kept as a yes or
 * no, so the list can say that a login has a one-time code.
 *
 * A closed document carries its facts under the symbol {@link CLOSED_MARK} and is never sealed: the seal refuses it, so
 * a closed form can never be written over the item it stands for. The same field list as the shared engine's closed form.
 *
 * The mark is a symbol, never a text key: an item's document comes from whoever sealed it (any writer of a shared vault)
 * and may carry any text key, but no JSON can carry a symbol. So a document never decides by itself that it is closed or
 * which fields an edit keeps. The text keys these marks once had are taken out of every document at its opening
 * ({@link withoutMarkTexts}).
 */
export const CLOSED_MARK: unique symbol = Symbol.for("andvari.closed");

/** The text keys that once stood for the marks: an opened document is never left holding them. */
export const MARK_TEXTS: readonly string[] = ["andvari.closed", "andvari.kept"];

/** [doc] without the text keys of {@link MARK_TEXTS} at its top level; [doc] itself when it holds none. */
export function withoutMarkTexts<D>(doc: D): D {
  if (!isObj(doc) || !MARK_TEXTS.some((k) => k in doc)) return doc;
  const out: Obj = { ...doc };
  for (const k of MARK_TEXTS) delete out[k];
  return out as D;
}

/**
 * Whether the closed form keeps an item's notes, a secure note's body included. It does not: notes are closed like every
 * other hidden field, so search does not look inside them.
 */
export const NOTES_KEPT_FOR_SEARCH = false;

/** The yes-or-no facts a closed form keeps about its closed fields. */
export interface ClosedFacts {
  hasPassword: boolean;
  hasTotp: boolean;
  hasNotes: boolean;
  hasNumber: boolean;
  hasExpiry: boolean;
  hasSecurityCode: boolean;
  hasHolder: boolean;
  last4?: string;
  brand?: string;
}

type Obj = Record<PropertyKey, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const str = (v: unknown): string | undefined => (typeof v === "string" ? v : undefined);

/** Whether [doc] is a closed form: one {@link closeItemDoc} made, never one that says so in its text. */
export function isClosedDoc(doc: ItemDoc): boolean {
  return isObj(doc) && isObj((doc as unknown as Obj)[CLOSED_MARK]);
}

/** The facts of a closed form; null for a whole document. */
export function closedFacts(doc: ItemDoc): ClosedFacts | null {
  const f = (doc as unknown as Obj)[CLOSED_MARK];
  return isObj(f) ? (f as unknown as ClosedFacts) : null;
}

/** The passkey's public description, its private key left empty; null when the login holds no record. */
function closedPasskey(p: unknown): Obj | undefined {
  if (!isObj(p)) return undefined;
  const out: Obj = {};
  for (const k of ["credentialId", "rpId", "rpName", "userHandle", "userName", "userDisplayName", "alg", "createdAt"]) if (k in p) out[k] = p[k];
  out.privateKey = "";
  return out;
}

/** The closed form of [doc]; a closed form is returned as it is. */
export function closeItemDoc(doc: ItemDoc): ItemDoc {
  if (isClosedDoc(doc)) return doc;
  const facts: ClosedFacts = {
    hasPassword: !!doc.login?.password,
    hasTotp: !!doc.login?.totp,
    hasNotes: !!doc.notes,
    hasNumber: !!doc.card?.number,
    hasExpiry: typeof doc.card?.expMonth === "string" && typeof doc.card?.expYear === "string" && composeShortExpiry(doc.card.expMonth, doc.card.expYear) !== null,
    hasSecurityCode: !!doc.card?.securityCode,
    hasHolder: !!doc.card?.cardholderName,
  };
  const out: ItemDoc = { type: doc.type, name: doc.name };
  if (NOTES_KEPT_FOR_SEARCH && doc.notes !== undefined) out.notes = doc.notes;
  if (doc.favorite !== undefined) out.favorite = doc.favorite;
  if (doc.dupeAck !== undefined) out.dupeAck = doc.dupeAck;
  if (doc.check !== undefined && doc.check !== null) {
    const c = doc.check;
    out.check = { at: c.at, result: c.result, ...(c.okAt !== undefined ? { okAt: c.okAt } : {}), ...(c.until !== undefined ? { until: c.until } : {}) };
  }
  if (isObj(doc.login)) {
    const l = doc.login as Obj;
    const login: Obj = {};
    if (str(l.username) !== undefined) login.username = l.username;
    if (Array.isArray(l.uris)) login.uris = l.uris.filter((u): u is string => typeof u === "string");
    const pk = closedPasskey(l.passkey);
    if (pk !== undefined) login.passkey = pk;
    out.login = login as ItemDoc["login"];
  }
  if (doc.card !== undefined && doc.card !== null) {
    const digits = digitsOnly(typeof doc.card.number === "string" ? doc.card.number : "");
    if (digits !== "") {
      facts.last4 = digits.slice(-4);
      const b = brand(digits);
      if (b !== null) facts.brand = b;
    }
    out.card = {};
  }
  // The vault log head a writer stamped on the item (itemhead.ts): no hidden field, read to follow the vault's log.
  const head = (doc as unknown as Obj).logHead;
  if (head !== undefined) (out as unknown as Obj).logHead = head;
  if (Array.isArray(doc.attachments)) out.attachments = doc.attachments.map((a) => ({ id: a.id, name: a.name, size: a.size, fileKey: "" }));
  (out as unknown as Obj)[CLOSED_MARK] = facts;
  return out;
}

/** Whether the login of [doc] has a password, closed or whole. */
export const hasPassword = (doc: ItemDoc): boolean => closedFacts(doc)?.hasPassword ?? !!doc.login?.password;
/** Whether the login of [doc] has a one-time code key, closed or whole. */
export const hasTotp = (doc: ItemDoc): boolean => closedFacts(doc)?.hasTotp ?? !!doc.login?.totp;
/** Whether [doc] has notes, closed or whole. */
export const hasNotes = (doc: ItemDoc): boolean => closedFacts(doc)?.hasNotes ?? !!doc.notes;
/** Whether the card of [doc] has a number, closed or whole. */
export const hasCardNumber = (doc: ItemDoc): boolean => closedFacts(doc)?.hasNumber ?? !!doc.card?.number;
/** Whether the card of [doc] has a security code, closed or whole. */
export const hasCardCode = (doc: ItemDoc): boolean => closedFacts(doc)?.hasSecurityCode ?? !!doc.card?.securityCode;

/** The last four digits of the card of [doc]; null without a number. */
export function cardLastFour(doc: ItemDoc): string | null {
  const f = closedFacts(doc);
  if (f !== null) return f.last4 ?? null;
  const d = digitsOnly(doc.card?.number ?? "");
  return d === "" ? null : d.slice(-4);
}

/** The brand of the card of [doc], worked out from its number when it was whole; null when none is known. */
export function cardBrand(doc: ItemDoc): string | null {
  const f = closedFacts(doc);
  if (f !== null) return f.brand ?? null;
  const d = digitsOnly(doc.card?.number ?? "");
  return d === "" ? null : brand(d);
}

/** A hidden field an editor may hold closed: the same names the ask before show and copy uses. */
export type KeptField = "password" | "totp" | "notes" | "cardNumber" | "cardCode";

/**
 * The key an editor's copy of an item carries: the hidden fields it holds closed. Such a copy is never sealed as it is;
 * the store's save takes each kept field from the item's sealed envelope first ({@link withKeptFields}).
 */
export const KEPT_MARK: unique symbol = Symbol.for("andvari.kept");

/** The hidden fields [doc] holds closed for an edit; empty for any other document. */
export function keptFields(doc: ItemDoc): KeptField[] {
  const k = (doc as unknown as Obj)[KEPT_MARK];
  return Array.isArray(k) ? (k.filter((f) => typeof f === "string") as KeptField[]) : [];
}

/** [doc] holding [kept] as its kept list: an editor's copy, which a JSON or structured copy would lose. */
export function withKeptList(doc: ItemDoc, kept: readonly KeptField[]): ItemDoc {
  return { ...doc, [KEPT_MARK]: [...kept] } as ItemDoc;
}

/** [doc] without its kept list. */
function withoutKeptMark(doc: ItemDoc): ItemDoc {
  const out = { ...(doc as unknown as Obj) };
  delete out[KEPT_MARK];
  return out as unknown as ItemDoc;
}

/** The fields an editor's copy may hold, by level; every other field of the item stays with the item. */
const EDIT_KEYS = {
  doc: ["type", "name", "favorite", "dupeAck", "check", "login", "card", "attachments", "logHead"],
  login: ["username", "uris", "passkey"],
  passkey: ["credentialId", "rpId", "rpName", "userHandle", "userName", "userDisplayName", "alg", "createdAt"],
  card: ["cardholderName", "expMonth", "expYear", "brand", "postalCode"],
  check: ["at", "result", "okAt", "until"],
  attachment: ["id", "name", "size"],
} as const;

/** [login] holding the passkey of [base] as it is stored, whole; none where [base] holds none or one that cannot sign. */
function passkeyOfStored(login: Obj, base: ItemDoc | undefined): Obj {
  const out: Obj = { ...login };
  delete out.passkey;
  const was = base?.login as unknown;
  if (isObj(was) && "passkey" in was && !holdsDeadPasskey(base)) out.passkey = structuredClone(was.passkey);
  return out;
}

/**
 * The keys of [o] named in [keys], in that order, copied; a key [built] holds takes [built]'s value instead, and [o]'s
 * value of it is never copied (an object that holds hidden values is built field by field, never copied whole).
 */
function pick(o: Obj, keys: readonly string[], built: Obj = {}): Obj {
  const out: Obj = {};
  for (const k of keys) {
    if (k in built) out[k] = built[k];
    else if (k in o) out[k] = structuredClone(o[k]);
  }
  return out;
}

/** [into] with every key of [from] that [known] does not name and [into] does not hold. */
function withOthers(into: Obj, from: unknown, known: readonly string[]): Obj {
  if (!isObj(from)) return into;
  const out: Obj = { ...into };
  for (const k of Object.keys(from)) if (!known.includes(k) && !(k in out)) out[k] = from[k];
  return out;
}

/**
 * The copy of a whole [doc] an editor opens on: the fields the editor shows and edits, and no more. The values of the
 * hidden fields are named in its kept list instead; the old passwords of a login, a passkey's private key, each
 * attachment's file key and every field this client does not know, at any level, are not in it at all. The save takes
 * each of them back from the item ({@link withKeptFields}).
 */
export function editFormOf(doc: ItemDoc): ItemDoc {
  const d = doc as unknown as Obj;
  const built: Obj = {};
  const kept: KeptField[] = [];
  if (isObj(d.check)) built.check = pick(d.check, EDIT_KEYS.check);
  if (isObj(d.login)) {
    const l = d.login;
    if (l.password) kept.push("password");
    if (l.totp) kept.push("totp");
    const passkey: Obj = isObj(l.passkey) ? { passkey: { ...pick(l.passkey, EDIT_KEYS.passkey), privateKey: "" } } : {};
    built.login = pick(l, EDIT_KEYS.login, passkey);
  }
  if (d.notes) kept.push("notes");
  if (isObj(d.card)) {
    if (d.card.number) kept.push("cardNumber");
    if (d.card.securityCode) kept.push("cardCode");
    built.card = pick(d.card, EDIT_KEYS.card);
  }
  if (Array.isArray(d.attachments)) built.attachments = d.attachments.map((a) => (isObj(a) ? { ...pick(a, EDIT_KEYS.attachment), fileKey: "" } : a));
  const out = pick(d, EDIT_KEYS.doc, built);
  return withKeptList(out as unknown as ItemDoc, kept);
}

/**
 * The document to seal for an editor's copy [edited] of the item whose whole document is [base]: each field still on
 * the kept list and left empty takes its value from [base] (a card's brand with its number), the login's passkey is
 * [base]'s whatever the copy holds, an attachment keeps its file key, a login keeps its old passwords, and every field of
 * [base] the editor's copy does not hold is kept as it was, at every level. A field taken off the list and left empty
 * stays empty. A document with no kept list is returned as it is.
 */
export function withKeptFields(edited: ItemDoc, base: ItemDoc | undefined): ItemDoc {
  if (!(KEPT_MARK in (edited as unknown as Obj))) return edited;
  const kept = new Set(keptFields(edited));
  const out = withOthers(withoutKeptMark(edited) as unknown as Obj, base, [...EDIT_KEYS.doc, "notes"]) as unknown as ItemDoc;
  // The editor never edits a passkey: the login's passkey is the stored item's as it is now, whole, whatever the copy
  // holds; with none stored the login holds none, and a stored record that cannot sign is left out.
  if (out.login) out.login = passkeyOfStored(out.login as Obj, base) as ItemDoc["login"];
  if (base === undefined) return out;
  const b = base as unknown as Obj;
  if (isObj(out.check)) out.check = withOthers(out.check as unknown as Obj, b.check, EDIT_KEYS.check) as unknown as ItemDoc["check"];
  if (out.login) {
    const was = isObj(b.login) ? b.login : undefined;
    out.login = withOthers(out.login as Obj, was, [...EDIT_KEYS.login, "password", "totp"]) as ItemDoc["login"];
  }
  if (out.card) out.card = withOthers(out.card as Obj, b.card, [...EDIT_KEYS.card, "number", "securityCode"]) as ItemDoc["card"];
  if (Array.isArray(out.attachments)) {
    const was = new Map((base.attachments ?? []).map((a) => [a.id, a as unknown as Obj]));
    out.attachments = out.attachments.map((a) => (was.has(a.id) ? (withOthers(a as unknown as Obj, was.get(a.id), [...EDIT_KEYS.attachment, "fileKey"]) as unknown as typeof a) : a));
  }
  const empty = (v: unknown) => v === undefined || v === null || v === "";
  if (out.login) {
    const login = { ...out.login };
    if (kept.has("password") && empty(login.password) && !empty(base.login?.password)) login.password = base.login!.password;
    if (kept.has("totp") && empty(login.totp) && !empty(base.login?.totp)) login.totp = base.login!.totp;
    out.login = login;
  }
  if (kept.has("notes") && empty(out.notes) && !empty(base.notes)) out.notes = base.notes;
  if (out.card) {
    const card = { ...out.card };
    if (kept.has("cardNumber") && empty(card.number) && !empty(base.card?.number)) {
      card.number = base.card!.number;
      card.brand = base.card!.brand;
    }
    if (kept.has("cardCode") && empty(card.securityCode) && !empty(base.card?.securityCode)) card.securityCode = base.card!.securityCode;
    out.card = card;
  }
  if (Array.isArray(out.attachments)) {
    const keys = new Map((base.attachments ?? []).map((a) => [a.id, a.fileKey]));
    out.attachments = out.attachments.map((a) => (a.fileKey === "" && keys.has(a.id) ? { ...a, fileKey: keys.get(a.id)! } : a));
  }
  return out;
}

/**
 * The keyed marks of one item's hidden fields: equal for two items holding the same value, and nothing else can be
 * learned from them without the key. Reuse, duplicates and health compare these, never the values.
 */
export interface ItemMarks {
  rev: number;
  pw: string | null;
  /** The password's strength score, worked out while the item was open. */
  strength: number | null;
  totp: string | null;
  notes: string | null;
  passkey: string | null;
  /** The keyed marks of the distinct whole words of the item's notes ({@link noteWords}); the text itself is not kept. */
  words: string[];
}

/**
 * The whole words of a note's text, as the keyed word index holds them: the text in Unicode NFKC, lower case, cut at
 * every character that is neither a letter nor a digit (Unicode classes L and N, combining marks kept with their
 * letter); each distinct word once, in first-seen order. A search matches whole words only, never a part of one.
 */
export function noteWords(text: string): string[] {
  const words = text.normalize("NFKC").toLowerCase().split(/[^\p{L}\p{M}\p{N}]+/u).filter((w) => w !== "");
  return [...new Set(words)];
}

/**
 * The HKDF-SHA-256 info label of the notes word index key, derived from the account's UVK with an empty salt and 32
 * bytes long, in the `andvari/v2|` namespace of every label (spec 01 §5.5). The shared engine derives the same key with
 * the same label (spec/test-vectors/note-words.json pins it).
 */
export const NOTE_WORDS_INFO = "andvari/v2|note-words";

/**
 * The key of the notes word index: HKDF-SHA-256 of [uvk] under {@link NOTE_WORDS_INFO}, imported as an HMAC-SHA-256 key
 * that is never extractable. Held in memory only, dropped at lock; the index is made again at each unlock.
 */
export async function noteWordKey(uvk: Uint8Array): Promise<CryptoKey> {
  const raw = await hkdfSha256(uvk, new Uint8Array(0), new TextEncoder().encode(NOTE_WORDS_INFO), 32);
  try {
    return await crypto.subtle.importKey("raw", raw as BufferSource, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  } finally {
    raw.fill(0);
  }
}

/** The index entry of one normalised word ({@link noteWords}): HMAC-SHA-256 of its UTF-8 bytes, lower-case hex. */
export function wordMark(key: CryptoKey, word: string): Promise<string> {
  return markOf(key, word);
}

/** A new random key for the marks of one unlock: HMAC-SHA-256, never extractable. */
export function newMarkKey(): Promise<CryptoKey> {
  return crypto.subtle.generateKey({ name: "HMAC", hash: "SHA-256", length: 256 }, false, ["sign"]);
}

/** The mark of [value] under [key]: HMAC-SHA-256 in lower-case hex. */
export async function markOf(key: CryptoKey, value: string): Promise<string> {
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(value) as BufferSource));
  return Array.from(mac, (b) => b.toString(16).padStart(2, "0")).join("");
}
