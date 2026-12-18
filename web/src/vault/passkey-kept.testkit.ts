// What the tests of the web editor's passkey rule share: the passkey records, the login that holds them, the blank keys
// the seal refuses, and a write made "elsewhere" (another device of the same account, or another member of a shared
// vault) that lands on the fake server as such a writer seals it, without this browser's store or seal.
import type { ItemDoc, WireItem } from "../api/types";
import { adItem } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import type { Browser, FakeSyncServer } from "./fakesyncserver.testkit";
import { stampLogHead } from "./itemhead";
import { logHeadOf, vaultKeyOf } from "./passkeyKeptSeam";

type Rec = Record<string, unknown>;

/** The shared vectors' P-256 key (PKCS#8 DER, base64url without padding). */
export const KEY_ONE =
  "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e";
/** A second key, planted: values are never judged, so any non-blank text is a key here. */
export const KEY_TWO = "dGhlLXNlY29uZC1wYXNza2V5LXByaXZhdGUta2V5LWJ5dGVzLWZvci10ZXN0cw";

/** The passkey the login is made with, with an unknown key of its own. */
export const P1: Rec = {
  credentialId: "X1yz3kOC7zdKePj0iIWgVA",
  rpId: "example.com",
  rpName: "Example",
  userHandle: "UsDL98hOkjE",
  userName: "sam@example.com",
  userDisplayName: "Sam Example",
  alg: -7,
  privateKey: KEY_ONE,
  createdAt: 1764979200000,
  "x-passkey": { kept: [1, "two", null] },
};
/** The passkey another device makes for the same site and user later: a new credential id and key. */
export const P2: Rec = {
  credentialId: "q8Rr2WbYc1nT0aE5LkPzXg",
  rpId: "example.com",
  rpName: "Example",
  userHandle: "UsDL98hOkjE",
  userName: "sam@example.com",
  userDisplayName: "Sam Example",
  alg: -7,
  privateKey: KEY_TWO,
  createdAt: 1765584000000,
  "x-passkey": "second",
};
/** A record another device wrote under P1's credential id: every other field differs, the key included. */
export const P1_REWRITTEN: Rec = {
  ...P2,
  credentialId: P1.credentialId,
  userName: "sam.new@example.com",
  userDisplayName: "Sam New",
};

export const SHED = "Garden shed";
export const SHED_PW = "pw-shed";

/** The login "Garden shed", holding [passkey] when one is given (none at all when it is undefined). */
export function shed(passkey?: unknown, name = SHED): ItemDoc {
  const login: Rec = { username: "sam", password: SHED_PW, uris: ["https://example.com/"] };
  if (passkey !== undefined) login.passkey = passkey;
  return { type: "login", name, notes: "the spare key is under the pot", login } as unknown as ItemDoc;
}

/**
 * The blank keys: each one turns a record into one whose private key is a blank text (empty, white space, or padding
 * with nothing before it). Such a record is no passkey on every read; a save that would add or change to one is
 * refused; an editor's save of an item that already holds one drops it.
 */
export const BLANK_KEYS: readonly (readonly [string, (p: Rec) => Rec])[] = [
  ["an empty key", (p) => ({ ...p, privateKey: "" })],
  ["a key of one space", (p) => ({ ...p, privateKey: " " })],
  ["a key of a tab and a line break", (p) => ({ ...p, privateKey: "\t\n" })],
  ["a key of a no-break space", (p) => ({ ...p, privateKey: "\u00A0" })],
  ["a key of one padding sign", (p) => ({ ...p, privateKey: "=" })],
  ["a key of two padding signs", (p) => ({ ...p, privateKey: "==" })],
];

/**
 * A record with no key at all, or a null key: by the shape rule (spec 02 section 3.3) no passkey, an unknown value
 * that every client keeps on rewrite exactly as written. Nothing here changes that.
 */
export const KEPT_VALUES: readonly (readonly [string, (p: Rec) => Rec])[] = [
  [
    "no key at all",
    (p) => {
      const out = { ...p };
      delete out.privateKey;
      return out;
    },
  ],
  ["a null key", (p) => ({ ...p, privateKey: null })],
];

/** Whether [doc]'s login holds a record whose private key is a blank text. */
export function holdsBlankKey(doc: ItemDoc | undefined): boolean {
  const p = passkeyIn(doc);
  if (typeof p !== "object" || p === null) return false;
  const k = (p as Rec).privateKey;
  return typeof k === "string" && /^[\s=]*$/.test(k);
}

/** The `login.passkey` value of [doc]; undefined where the login holds none. */
export function passkeyIn(doc: ItemDoc | undefined): unknown {
  const login = doc?.login as Rec | undefined;
  return login === undefined || !("passkey" in login) ? undefined : login.passkey;
}

/**
 * A put of [doc] as [itemId] into [vaultId] made elsewhere: sealed under [who]'s key for that vault (with [who]'s
 * verified head for a shared vault), stored by the fake server at a new revision, the row it replaces kept as a version.
 */
export function elsewhere(server: FakeSyncServer, who: Browser, vaultId: string, itemId: string, doc: ItemDoc): void {
  const prev = server.items.get(itemId);
  const fv = prev?.formatVersion ?? 1;
  const head = vaultId === who.account.personalVaultId ? null : logHeadOf(who.account, vaultId);
  const blob = toB64(seal(vaultKeyOf(who.account, vaultId), utf8(JSON.stringify({ ...stampLogHead(doc, head), itemV: (prev?.blob ? who.account.decryptItemCounted(prev).itemV : 0) + 1 })), adItem(vaultId, itemId, fv)));
  const rev = ++server.rev;
  if (prev !== undefined && !prev.deleted && prev.blob) {
    server.versions.set(itemId, [{ rev: prev.rev, blob: prev.blob, formatVersion: prev.formatVersion, archivedAt: rev }, ...(server.versions.get(itemId) ?? [])]);
  }
  const row: WireItem = {
    itemId,
    vaultId,
    rev,
    createdAt: 0,
    updatedAt: rev,
    deleted: false,
    conflict: false,
    formatVersion: fv,
    attachmentIds: doc.attachments?.map((a) => a.id) ?? [],
    blob,
  };
  server.items.set(itemId, row);
}

/** The document the fake server holds now for [itemId], opened with [who]'s key. */
export function storedAtServer(server: FakeSyncServer, who: Browser, itemId: string): ItemDoc {
  const row = server.items.get(itemId);
  if (row === undefined) throw new Error("the server holds no such item");
  return who.account.openKeptItem(row);
}

/** The id of the item named [name] in [vaultId] of [who]'s store. */
export function idOf(who: Browser, vaultId: string, name: string): string {
  const it = who.store.list().find((i) => i.vaultId === vaultId && i.doc.name === name);
  if (it === undefined) throw new Error(`no item ${name}`);
  return it.itemId;
}

/** Whether [doc] names [credentialId] anywhere. */
export const names = (doc: ItemDoc | undefined, credentialId: unknown): boolean => JSON.stringify(doc ?? null).includes(String(credentialId));
