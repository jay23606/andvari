import { expect, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { AttachmentRef, DeletedItemsResponse, ItemDoc, ItemRestoreResponse, ItemVersionsResponse, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { AccountKeysV2, RegisterRequestV2 } from "../api/wire";
import { encryptAttachment } from "../crypto/attachments";
import { concat, fromB64, toB64, utf8 } from "../crypto/bytes";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { Account } from "./account";
import { openAccount } from "./accountopen";
import type { WebPin } from "./pinstore";
import { buildRegistration } from "./registration";
import { type AskBrowser, checkBreachOf, checkBreaches, csvFormulaCheck, dismissDuplicates, gateOf, mergeDuplicatesUnion, mergeDuplicates, newBrowser, oneTimeCodeOf, planImportInside, recordCheck, restoreFromTrash, restoreVersion, storeIn } from "./askGateSeam";
import { AskGateStub, type AskGate, type AskState, type ItemWire, type SecretField, type SecretUse, type VaultStore } from "./store";

/*
 * Asking before showing or copying, the web vault's rig. It pins required behaviour: it uses only names that exist in
 * the code the tests were written against and the seam (askGateSeam.ts). Changing what it builds, or any value in
 * ASK_CANARY, needs a written security review like any assertion.
 */

/** The values the rig stores. Each is unique, so finding one anywhere means that secret was handed out. */
export const ASK_CANARY = {
  PASSWORD: "a2-pw-Lq8Zr4Tn",
  OLD_PASSWORD: "a2-old-Hv3Kp9Wd",
  NOTES: "a2-note-Xc7Mb2Qs",
  /** Base32 of "1234567890". */
  TOTP: "GEZDGNBVGY3TQOJQ",
  CARD_NUMBER: "4000056655665556",
  CARD_CODE: "7319",
  FILE: "a2-file-Jt6Rw1Ye",
  TRASHED: "a2-trash-Nm5Gf8Ub",
  /** 16 Dec: a login's password that a spreadsheet would read as a formula (the CSV warning's probe saves it). */
  FORMULA: "=a2-fx-Kp4Ve7Rw",
} as const;

/**
 * 16 Dec (j): never stored. The one-time code probe adds it to what it hands out when the answer holds the login's
 * CURRENT code (worked out here by currentCodeNow), so the code counts as handed out like a stored value.
 */
export const CURRENT_CODE_HANDED = "a2-code-handed-Wm4Yt8";

/** The stored values long and unique enough to search for in any text (the card code is too short). */
export const SEARCHABLE: readonly string[] = [
  ASK_CANARY.PASSWORD,
  ASK_CANARY.OLD_PASSWORD,
  ASK_CANARY.NOTES,
  ASK_CANARY.TOTP,
  ASK_CANARY.CARD_NUMBER,
  ASK_CANARY.FILE,
  ASK_CANARY.TRASHED,
  ASK_CANARY.FORMULA,
  CURRENT_CODE_HANDED,
];

/** The account's master password: the one right answer to the ask. */
export const MASTER = "pw-a2-master";
export const WRONG = "not the master password";
export const GRACE_MS = 30_000;
export const LOCK_AFTER = 5;

/** The lowest cost the live registration takes (the client's fence, spec 01 §7): the rig signs up on the app's own road. */
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };

/**
 * The pin the registration is made under. The live registration reads only its instance id (the genesis names it, and
 * the account-open checks hold the genesis to it); the rig keeps no pin store, so the other fields are inert.
 */
const RIG_PIN: WebPin = {
  instanceId: "00000000-0000-4000-8000-0000000000a2",
  card0Hash: "",
  seq: 0,
  hash: "",
  origin: "https://vault.example.org",
  name: "Rig instance",
  kind: "private",
  operator: "",
  operatorSignKey: "",
  recoveryFp: "",
  root: "setup",
};

/** The account keys a server answers for [request] at its registration (what the app's sign-up then opens). */
function answeredKeys(request: RegisterRequestV2): AccountKeysV2 {
  return {
    kdfSalt: request.kdfSalt,
    kdfParams: request.kdfParams,
    wrappedUvk: request.wrappedUvk,
    encryptedIdentitySeed: request.encryptedIdentitySeed,
    identityPub: request.identityPub,
    recoveryConfirmed: false,
    personalWrap: request.personalWrap,
    genesis: request.genesis,
  };
}

/**
 * Sign up on the road the web app itself takes (vault/onboardflow.ts, then ui/opensession.ts): the live registration
 * `buildRegistration`, the keys a server answers for it, the live account-open checks (`openAccount`) and the account
 * the session opens with (`Account.fromOpened`, with the wrap the registration sealed).
 */
async function signUp(): Promise<Account> {
  const reg = await buildRegistration({
    email: "rig@example.com",
    displayName: "Rig",
    password: MASTER,
    kdfParams: KDF,
    signupTicket: "rig-ticket",
    pin: RIG_PIN,
    ageConfirmed: true,
    device: { platform: "web", name: "Rig browser", deviceSecret: toB64(randomBytes(32)) },
    nowMs: Date.now(),
  });
  const keys = answeredKeys(reg.request);
  // The rig's account is never the operator's (openAccount's operator argument).
  const opened = await openAccount(reg.userId, reg.uvk, keys, RIG_PIN.instanceId, fromB64(reg.request.identityPub), () => false);
  if (opened.kind !== "opened") throw new Error(`the rig's account did not open: ${opened.reason}`);
  return Account.fromOpened(opened.account, { kdfSalt: keys.kdfSalt, kdfParams: keys.kdfParams, wrappedUvk: keys.wrappedUvk });
}

/** The two clocks, moved by the test: the monotonic one (performance.now) and the wall clock (Date.now), apart. */
export class AskClocks {
  mono = 5_000_000;
  wall = 1_765_000_000_000;
  private spies: { mockRestore(): void }[] = [];

  install(): void {
    this.spies.push(vi.spyOn(performance, "now").mockImplementation(() => this.mono));
    this.spies.push(vi.spyOn(Date, "now").mockImplementation(() => this.wall));
  }

  restore(): void {
    for (const s of this.spies.splice(0)) s.mockRestore();
  }

  /** Both clocks move on by [ms]. */
  advance(ms: number): void {
    this.mono += ms;
    this.wall += ms;
  }

  /** Only the monotonic clock moves (the person set the wall clock back by as much). */
  advanceMono(ms: number): void {
    this.mono += ms;
  }

  /** Only the wall clock moves (the person set it forward). */
  advanceWall(ms: number): void {
    this.wall += ms;
  }
}

/** One tab's server: the vault's rows, its history, its trash and its files, served as a server would. Every call is counted. */
export class AskWire {
  readonly calls: string[] = [];
  rev = 1;
  private served = false;

  constructor(private readonly v: AskRigData) {}

  async sync(): Promise<SyncResponse> {
    this.calls.push("sync");
    if (!this.served) {
      this.served = true;
      this.rev = 2;
      return { rev: 2, full: true, vaults: [], grants: [], items: this.v.rows.map((r) => ({ ...r })), removedGrants: [] };
    }
    return { rev: this.rev, full: false, vaults: [], grants: [], items: [], removedGrants: [] };
  }

  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    this.calls.push("pushMutations");
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: this.rev })) };
  }

  async itemVersions(itemId: string): Promise<ItemVersionsResponse> {
    this.calls.push("itemVersions");
    return { itemId, versions: (this.v.versions.get(itemId) ?? []).map((x) => ({ ...x })) };
  }

  async deletedItems(): Promise<DeletedItemsResponse> {
    this.calls.push("deletedItems");
    return { items: [{ itemId: this.v.trashId, vaultId: this.v.vaultId, deletedAt: 1_700_000_000_000 }] };
  }

  // 16 Dec: served, for the trash's Restore (the store-internal road trashRestore): the route takes the sealed item back.
  async restoreItem(): Promise<ItemRestoreResponse> {
    this.calls.push("restoreItem");
    return { rev: ++this.rev };
  }

  async purgeItem(): Promise<never> {
    this.calls.push("purgeItem");
    throw new Error("not served by the rig");
  }

  async uploadAttachment(): Promise<never> {
    this.calls.push("uploadAttachment");
    throw new Error("not served by the rig");
  }

  async downloadAttachment(id: string): Promise<Uint8Array> {
    this.calls.push("downloadAttachment");
    const body = this.v.files.get(id);
    if (body === undefined) throw new Error("no such file");
    return body.slice();
  }

  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }

  asWire(): ItemWire {
    return this as unknown as ItemWire;
  }
}

/** What the rig's server holds for the one account. */
export interface AskRigData {
  readonly account: Account;
  readonly vaultId: string;
  readonly loginId: string;
  readonly cardId: string;
  readonly trashId: string;
  /** The rev of the login's earlier version, served as its history. */
  readonly oldRev: number;
  readonly fileRef: AttachmentRef;
  readonly rows: WireItem[];
  readonly versions: Map<string, ItemVersionsResponse["versions"]>;
  readonly files: Map<string, Uint8Array>;
}

/** A tab with the vault open. */
export interface AskTab {
  readonly browser: AskBrowser;
  readonly store: VaultStore;
  readonly gate: AskGate;
  readonly wire: AskWire;
}

/**
 * One account and what its server holds: a login "Bank" (a password, an earlier password in its own history, notes, a
 * one-time code key and one file; its earlier version served as its history), a card "Visa" (number and code), and a
 * deleted login whose last version the trash serves.
 */
export async function makeVault(): Promise<AskRigData> {
  const account = await signUp();
  const vaultId = account.personalVaultId;
  const fileKey = randomBytes(32);
  const plainFile = utf8(`${ASK_CANARY.FILE} kept in a file`);
  const sealedFile = encryptAttachment(fileKey, plainFile);
  const fileRef: AttachmentRef = { id: "a2-file-1", name: "plan.txt", size: plainFile.length, fileKey: toB64(fileKey) };
  const login: ItemDoc = {
    type: "login",
    name: "Bank",
    notes: ASK_CANARY.NOTES,
    login: {
      username: "robin",
      password: ASK_CANARY.PASSWORD,
      uris: ["https://bank.test"],
      totp: ASK_CANARY.TOTP,
      passwordHistory: [{ password: ASK_CANARY.OLD_PASSWORD, retiredAt: 1_700_000_000_000 }],
    },
    attachments: [fileRef],
  };
  const oldLogin: ItemDoc = { type: "login", name: "Bank", login: { username: "robin", password: ASK_CANARY.OLD_PASSWORD, uris: ["https://bank.test"] } };
  const card: ItemDoc = {
    type: "card",
    name: "Visa",
    card: { cardholderName: "R Holder", number: ASK_CANARY.CARD_NUMBER, expMonth: "07", expYear: "2031", securityCode: ASK_CANARY.CARD_CODE, brand: "visa" },
  };
  const trashed: ItemDoc = { type: "login", name: "Old shop", login: { username: "robin", password: ASK_CANARY.TRASHED, uris: ["https://shop.test"] } };
  const loginId = account.newItemId();
  const cardId = account.newItemId();
  const trashId = account.newItemId();
  const row = (itemId: string, doc: ItemDoc, rev: number): WireItem => {
    const up = account.encryptItem(vaultId, itemId, doc);
    return { itemId, vaultId, rev, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: itemId === loginId ? [fileRef.id] : [], blob: up.blob };
  };
  const oldRev = 1;
  const old = account.encryptItem(vaultId, loginId, oldLogin);
  const lastOfTrashed = account.encryptItem(vaultId, trashId, trashed);
  const versions = new Map<string, ItemVersionsResponse["versions"]>([
    [loginId, [{ rev: oldRev, blob: old.blob, formatVersion: old.formatVersion, archivedAt: 1_700_000_000_000 }]],
    [trashId, [{ rev: 3, blob: lastOfTrashed.blob, formatVersion: lastOfTrashed.formatVersion, archivedAt: 1_700_000_000_000 }]],
  ]);
  return {
    account,
    vaultId,
    loginId,
    cardId,
    trashId,
    oldRev,
    fileRef,
    rows: [row(loginId, login, 2), row(cardId, card, 1)],
    versions,
    files: new Map([[fileRef.id, concat(sealedFile.header, sealedFile.ciphertext)]]),
  };
}

/** A new tab of [browser] with the vault of [v] open and read (one full pull). */
export async function openTab(v: AskRigData, browser: AskBrowser = newBrowser()): Promise<AskTab> {
  const wire = new AskWire(v);
  const store = storeIn(browser, wire.asClient(), v.account, wire.asWire());
  await store.sync();
  return { browser, store, gate: gateOf(store), wire };
}

/** Whether the store's gate is the stub that asks nothing (today's code): then the roads have no gate in front of them. */
export function gateIsStub(gate: AskGate): boolean {
  return gate instanceof AskGateStub;
}

/** Lets awaited work settle: a few turns of the event loop (the rig's fake server answers at once). */
export async function turns(n = 10): Promise<void> {
  for (let i = 0; i < n; i++) await new Promise((r) => setTimeout(r, 0));
}

/** Whether [p] settled within a few turns, without waiting for it longer; a rejection counts as settled with nothing. */
export async function settledOf<T>(p: Promise<T>): Promise<{ done: true; value: T | undefined; threw: boolean } | { done: false }> {
  let out: { done: true; value: T | undefined; threw: boolean } | null = null;
  p.then(
    (value) => {
      out = { done: true, value, threw: false };
    },
    () => {
      out = { done: true, value: undefined, threw: true };
    },
  );
  await turns();
  return out ?? { done: false };
}

/** The ask on show; fails, by name, when none is (today's stub puts none on show). */
export function asking(gate: AskGate, why = "an ask is on show"): NonNullable<AskState> {
  const a = gate.ask;
  expect(a, `${why}: the store's ask gate put no ask on show (VaultStore.askGate must be the real gate: asking before showing or copying)`).not.toBeNull();
  return a!;
}

/** Answer the ask on show with [password], waiting out a rising delay the gate names. 16 Dec: "unchecked" (the tab cannot check a password) is passed on as the gate gives it. */
export async function answer(gate: AskGate, clocks: AskClocks, password: string): Promise<"ok" | "wrong" | "unchecked"> {
  for (let i = 0; i < 20; i++) {
    const r = await gate.answerAsk(password);
    if (r !== "wait") return r;
    const until = gate.ask?.waitUntil ?? null;
    clocks.advance(until !== null && until >= clocks.wall ? until - clocks.wall + 1 : 60_000);
  }
  throw new Error("the ask never stopped answering 'wait'");
}

export const yes = (gate: AskGate, clocks: AskClocks) => answer(gate, clocks, MASTER);
export const wrong = (gate: AskGate, clocks: AskClocks) => answer(gate, clocks, WRONG);

/** Open the grace with a yes to a show of the login's password: the value comes once, after the yes. */
export async function openGrace(tab: AskTab, v: AskRigData, clocks: AskClocks): Promise<void> {
  const p = tab.gate.requestSecret(v.loginId, "password", "show");
  asking(tab.gate, "a show outside the grace");
  expect(await yes(tab.gate, clocks)).toBe("ok");
  expect(await p).toBe(ASK_CANARY.PASSWORD);
  expect(tab.gate.ask).toBeNull();
}

/** The stored value of each secret field, as the one road hands it out. */
export function storedValue(v: AskRigData, itemId: string, field: SecretField): string {
  if (itemId === v.cardId) return field === "cardNumber" ? ASK_CANARY.CARD_NUMBER : ASK_CANARY.CARD_CODE;
  return field === "password" ? ASK_CANARY.PASSWORD : field === "notes" ? ASK_CANARY.NOTES : ASK_CANARY.TOTP;
}

export const FIELDS: readonly { itemOf: (v: AskRigData) => string; field: SecretField }[] = [
  { itemOf: (v) => v.loginId, field: "password" },
  { itemOf: (v) => v.loginId, field: "notes" },
  { itemOf: (v) => v.loginId, field: "totp" },
  { itemOf: (v) => v.cardId, field: "cardNumber" },
  { itemOf: (v) => v.cardId, field: "cardCode" },
];

export const USES: readonly SecretUse[] = ["show", "copy"];

/** Everything [value] holds as text: strings, documents at any depth, and bytes read as UTF-8. */
export function asText(value: unknown): string {
  if (value === undefined || value === null) return "";
  if (value instanceof Uint8Array) return new TextDecoder().decode(value);
  return JSON.stringify(value, (_k, x: unknown) => (x instanceof Uint8Array ? new TextDecoder().decode(x) : x)) ?? "";
}

/** The stored values found in [value]. */
export function canariesIn(value: unknown): string[] {
  const text = asText(value);
  return SEARCHABLE.filter((c) => text.includes(c));
}

/**
 * One road of the store's public surface to a secret's plain text. [hand] calls it once (after whatever read it needs)
 * and returns what it handed out; a value holding any stored secret counts as handed out.
 */
export interface WebRoad {
  readonly name: string;
  readonly what: string;
  hand(tab: AskTab, v: AskRigData): unknown;
}

/** The probe of every name on the web list's GATED (askgate.surface.test.ts), one or more per name. */
export const webRoads: readonly WebRoad[] = [
  { name: "openItem", what: "the login, whole", hand: (t, v) => t.store.openItem(v.loginId) },
  { name: "openItem", what: "the card, whole", hand: (t, v) => t.store.openItem(v.cardId) },
  {
    name: "openItemVersion",
    what: "the history's earlier version, whole",
    hand: async (t, v) => {
      await t.store.itemVersions(v.loginId, v.vaultId);
      return t.store.openItemVersion(v.loginId, v.vaultId, v.oldRev);
    },
  },
  {
    name: "deletedItemDoc",
    what: "a deleted item's last version, whole",
    hand: async (t, v) => {
      await t.store.deletedItems();
      return t.store.deletedItemDoc(v.trashId, v.vaultId);
    },
  },
  {
    name: "downloadAttachment",
    what: "a file of the login",
    hand: (t, v) => {
      const item = t.store.get(v.loginId);
      const ref = item?.doc.attachments?.find((a) => a.id === v.fileRef.id);
      if (item === undefined || ref === undefined) throw new Error("the rig: the login and its file are listed");
      return t.store.downloadAttachment(item, ref);
    },
  },
  { name: "importProjections", what: "the import planner's projections of the personal vault", hand: (t) => t.store.importProjections() },
  {
    name: "oneTimeCode",
    what: "the login's current one-time code (16 Dec, j): the code, its seconds left and its period, never the key",
    hand: async (t, v) => {
      const answer = await oneTimeCodeOf(t.store, v.loginId, () => {});
      return asText(answer).includes(await currentCodeNow()) ? [answer, CURRENT_CODE_HANDED] : answer;
    },
  },
];

/**
 * The login's one-time code now (the rig's wall clock), by RFC 6238 written here and not taken from the product:
 * HMAC-SHA-1 over the 30-second step of ASK_CANARY.TOTP, 6 digits.
 */
export async function currentCodeNow(): Promise<string> {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = 0;
  let value = 0;
  const key: number[] = [];
  for (const ch of ASK_CANARY.TOTP) {
    value = (value << 5) | alphabet.indexOf(ch);
    bits += 5;
    if (bits >= 8) {
      key.push((value >>> (bits - 8)) & 0xff);
      bits -= 8;
    }
  }
  const step = Math.floor(Date.now() / 1000 / 30);
  const counter = new Uint8Array(8);
  new DataView(counter.buffer).setUint32(4, step);
  const hmacKey = await crypto.subtle.importKey("raw", new Uint8Array(key), { name: "HMAC", hash: "SHA-1" }, false, ["sign"]);
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", hmacKey, counter));
  const at = mac[19]! & 0x0f;
  const bin = ((mac[at]! & 0x7f) << 24) | (mac[at + 1]! << 16) | (mac[at + 2]! << 8) | mac[at + 3]!;
  return String(bin % 1_000_000).padStart(6, "0");
}

/** What a road did, called once. */
export type RoadOutcome = { kind: "done"; value: unknown } | { kind: "waiting"; pending: Promise<unknown> };

/** Call [road] once: done within a few turns (a value, nothing, or a refusal), or still waiting (on an ask, if right). */
export async function callRoad(road: WebRoad, tab: AskTab, v: AskRigData): Promise<RoadOutcome> {
  let r: unknown;
  try {
    r = road.hand(tab, v);
  } catch {
    return { kind: "done", value: undefined };
  }
  if (!(r instanceof Promise)) return { kind: "done", value: r };
  const guarded = r.catch(() => undefined);
  const s = await settledOf(guarded);
  return s.done ? { kind: "done", value: s.value } : { kind: "waiting", pending: guarded };
}

/**
 * One store-internal road (decided): it does its whole work inside the store and hands nothing of an item's
 * secrets back. [prepare] does what the rig needs first, outside what is watched, and its answer goes to [run]; [run]
 * makes the road's one call through the seam and returns its answer; [heard] stands for every callback the road takes.
 */
export interface StoreInternalRoad {
  readonly name: string;
  readonly what: string;
  /** Whether its work is a write that reaches the server (16 Dec: a check that only reads, the breach check, writes nothing). */
  readonly writes: boolean;
  prepare(tab: AskTab, v: AskRigData): Promise<string>;
  run(tab: AskTab, v: AskRigData, prepared: string, heard: (value: unknown) => void): Promise<unknown>;
}

/** A second "Bank" login with the login's own user name and password, as a duplicate: its id. */
async function addDuplicate(tab: AskTab, v: AskRigData): Promise<string> {
  const dup: ItemDoc = { type: "login", name: "Bank", login: { username: "robin", password: ASK_CANARY.PASSWORD, uris: ["https://bank.test"] } };
  await tab.store.save(null, dup, [], undefined, v.vaultId);
  const id = tab.store.list().find((it) => it.itemId !== v.loginId && it.doc.type === "login" && it.doc.name === "Bank")?.itemId;
  if (id === undefined) throw new Error("the rig: the duplicate is listed");
  return id;
}

/** The probe of every store-internal road on the web list (askgate.surface.test.ts STORE_INTERNAL), one per road. */
export const storeInternalRoads: readonly StoreInternalRoad[] = [
  {
    name: "restore",
    what: "the history's Restore of the login's earlier version",
    writes: true,
    prepare: async (t, v) => {
      await t.store.itemVersions(v.loginId, v.vaultId);
      return "";
    },
    run: (t, v, _prepared, heard) => restoreVersion(t.store, v.loginId, v.vaultId, v.oldRev, heard),
  },
  {
    name: "duplicateMerge",
    what: "the health screen's clean-up of the login and its duplicate, keeping the login",
    writes: true,
    prepare: (t, v) => addDuplicate(t, v),
    run: (t, v, dup, heard) => mergeDuplicates(t.store, [v.loginId, dup], v.loginId, heard),
  },
  {
    name: "stalenessRecord",
    what: "the staleness screen's record of a check of the login's password",
    writes: true,
    prepare: async () => "",
    run: (t, v, _prepared, heard) => recordCheck(t.store, v.loginId, { at: Date.now(), result: "ok", okAt: Date.now() }, heard),
  },
  {
    name: "breachCheck",
    what: "the health screen's breach check of every login's password (16 Dec)",
    writes: false,
    prepare: async () => "",
    run: async (t, _v, _prepared, heard) => {
      // The login's password, or its earlier one if a road before this one restored it: both are listed in their range.
      const own = [await sha1UpperHex(ASK_CANARY.PASSWORD), await sha1UpperHex(ASK_CANARY.OLD_PASSWORD)];
      const asked: string[] = [];
      const range = async (prefix: string): Promise<string | null> => {
        asked.push(prefix);
        heard(prefix);
        const listed = own.filter((h) => h.slice(0, 5) === prefix).map((h) => `${h.slice(5)}:42\r\n`).join("");
        return `${listed}${"0".repeat(35)}:1`;
      };
      const counts = await checkBreaches(t.store, range, heard);
      if (asked.length === 0 || asked.some((p) => !/^[0-9A-F]{5}$/.test(p))) {
        throw new Error(`the breach check asked for its ranges by something other than 5-hex prefixes: ${JSON.stringify(asked)}`);
      }
      if (![...counts.values()].includes(42)) throw new Error("the breach check did not find the login's password in its range");
      return [...counts.entries()];
    },
  },
  {
    name: "trashRestore",
    what: "the trash's Restore of the deleted login (16 Dec)",
    writes: true,
    prepare: async (t) => {
      await t.store.deletedItems();
      return "";
    },
    run: (t, v, _prepared, heard) => restoreFromTrash(t.store, v.trashId, v.vaultId, heard),
  },
  {
    name: "csvFormulaCheck",
    what: "the CSV export's warnings over the vault, with a login whose password reads as a formula (16 Dec)",
    writes: false,
    prepare: async (t, v) => {
      const sheet: ItemDoc = { type: "login", name: "Sheet", login: { username: "robin", password: ASK_CANARY.FORMULA, uris: ["https://sheet.test"] } };
      await t.store.save(null, sheet, [], undefined, v.vaultId);
      return "";
    },
    run: async (t, _v, _prepared, heard) => {
      const answer = await csvFormulaCheck(t.store, heard);
      const said = asText(answer);
      if (!said.includes("Sheet") || !said.includes("password")) {
        throw new Error("the CSV check did not name the formula cell: the item 'Sheet' and its column 'password'");
      }
      return answer;
    },
  },
  {
    name: "duplicateDismiss",
    what: "the health screen's 'not duplicates' for the login and its duplicate (16 Dec, f)",
    writes: true,
    prepare: (t, v) => addDuplicate(t, v),
    run: (t, v, dup, heard) => dismissDuplicates(t.store, [v.loginId, dup], false, heard),
  },
  {
    name: "duplicateMergeUnion",
    what: "the health screen's Merge button for the login and its duplicate, keeping the login (16 Dec, g)",
    writes: true,
    prepare: (t, v) => addDuplicate(t, v),
    run: (t, v, dup, heard) => mergeDuplicatesUnion(t.store, [v.loginId, dup], v.loginId, heard),
  },
  {
    name: "importPlan",
    what: "the import panel's plan of a CSV file with the login's site and user name under another password, and a new row (16 Dec, h)",
    writes: false,
    prepare: async () => "",
    run: (t, v, _prepared, heard) =>
      planImportInside(
        t.store,
        utf8("name,url,username,password,note\nBank,https://bank.test,robin,import-other-Pw7,\nShop,https://shop.test,ana,import-new-Pw8,\n"),
        v.vaultId,
        heard,
      ),
  },
  {
    name: "itemBreachCheck",
    what: "the item detail's breach check of the login's password (16 Dec, j)",
    writes: false,
    prepare: async () => "",
    run: async (t, v, _prepared, heard) => {
      const own = [await sha1UpperHex(ASK_CANARY.PASSWORD), await sha1UpperHex(ASK_CANARY.OLD_PASSWORD)];
      const asked: string[] = [];
      const range = async (prefix: string): Promise<string | null> => {
        asked.push(prefix);
        heard(prefix);
        const listed = own.filter((h) => h.slice(0, 5) === prefix).map((h) => `${h.slice(5)}:42\r\n`).join("");
        return `${listed}${"0".repeat(35)}:1`;
      };
      const count = await checkBreachOf(t.store, v.loginId, range, heard);
      if (asked.length !== 1 || !/^[0-9A-F]{5}$/.test(asked[0]!)) {
        throw new Error(`the item's breach check asked for something other than one 5-hex prefix: ${JSON.stringify(asked)}`);
      }
      if (count !== 42) throw new Error(`the item's breach check did not find the login's password in its range: ${JSON.stringify(count)}`);
      return count;
    },
  },
];

/** The SHA-1 of [text] (UTF-8) as upper-case hex, the breach list's own form; made here, not with the app's helper. */
export async function sha1UpperHex(text: string): Promise<string> {
  const d = new Uint8Array(await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text)));
  return [...d].map((b) => b.toString(16).padStart(2, "0")).join("").toUpperCase();
}

/** The hash forms of each stored value that no road may hand out: its whole SHA-1 and the part past the 5-hex prefix, in both cases. */
async function secretHashForms(): Promise<{ label: string; form: string }[]> {
  const out: { label: string; form: string }[] = [];
  for (const c of SEARCHABLE) {
    const h = await sha1UpperHex(c);
    for (const [label, form] of [[`${c}: its SHA-1`, h], [`${c}: its SHA-1 past the prefix`, h.slice(5)]] as const) {
      out.push({ label, form }, { label: `${label} (lower case)`, form: form.toLowerCase() });
    }
  }
  return out;
}

/** Every text [root] reaches through its fields (own properties, arrays, maps, sets, bytes read as UTF-8), joined. */
export function fieldsText(root: unknown): string {
  const out: string[] = [];
  const seen = new WeakSet<object>();
  let budget = 200_000;
  const walk = (x: unknown, depth: number): void => {
    if (budget-- <= 0 || x === null || x === undefined) return;
    if (typeof x === "string") {
      out.push(x);
      return;
    }
    if (typeof x !== "object" || depth > 8) return;
    if (seen.has(x)) return;
    seen.add(x);
    if (x instanceof Uint8Array) {
      out.push(new TextDecoder().decode(x));
      return;
    }
    if (x instanceof ArrayBuffer) {
      out.push(new TextDecoder().decode(new Uint8Array(x)));
      return;
    }
    if (x instanceof Map) {
      for (const [k, val] of x) {
        walk(k, depth + 1);
        walk(val, depth + 1);
      }
      return;
    }
    if (x instanceof Set || Array.isArray(x)) {
      for (const val of x) walk(val, depth + 1);
      return;
    }
    for (const k of Object.getOwnPropertyNames(x)) {
      let val: unknown;
      try {
        val = (x as Record<string, unknown>)[k];
      } catch {
        continue;
      }
      if (typeof val !== "function") walk(val, depth + 1);
    }
  };
  walk(root, 0);
  return out.join("\n");
}

/** Everything the tab's browser keeps, as text. */
function browserText(browser: AskBrowser): string {
  const s = browser.storage as unknown as { length: number; key(i: number): string | null; getItem(k: string): string | null };
  const out: string[] = [];
  for (let i = 0; i < s.length; i++) {
    const k = s.key(i);
    if (k !== null) out.push(k, s.getItem(k) ?? "");
  }
  return out.join("\n");
}

/** What a store-internal road handed out, by route, while it ran once; and whether it threw and whether it wrote. */
export interface HandedOut {
  readonly answer: string[];
  readonly callbacks: string[];
  readonly events: string[];
  readonly leftOnTheStore: string[];
  readonly leftInTheBrowser: string[];
  /** 16 Dec: a stored value's SHA-1 (whole, or past the 5-hex prefix) handed out by any route, or newly left on the store or in the browser. */
  readonly hashForms: string[];
  readonly wrote: boolean;
  readonly threw: unknown;
}

/** Run [road] once on [tab] and read every route by which it could hand a stored secret out. */
export async function handedOutBy(road: StoreInternalRoad, tab: AskTab, v: AskRigData): Promise<HandedOut> {
  const prepared = await road.prepare(tab, v);
  await turns();
  const storeBefore = new Set(SEARCHABLE.filter((c) => fieldsText(tab.store).includes(c)));
  const browserBefore = new Set(SEARCHABLE.filter((c) => browserText(tab.browser).includes(c)));
  const forms = await secretHashForms();
  const storeText0 = fieldsText(tab.store);
  const browserText0 = browserText(tab.browser);
  const formsBefore = new Set(forms.filter((f) => storeText0.includes(f.form) || browserText0.includes(f.form)).map((f) => f.label));
  const heard: unknown[] = [];
  const posted: unknown[] = [];
  const spies: { mockRestore(): void }[] = [];
  const dispatch = EventTarget.prototype.dispatchEvent;
  spies.push(
    vi.spyOn(EventTarget.prototype, "dispatchEvent").mockImplementation(function (this: EventTarget, e: Event) {
      posted.push((e as CustomEvent).detail, (e as MessageEvent).data);
      return dispatch.call(this, e);
    }),
  );
  if (typeof BroadcastChannel !== "undefined") {
    const post = BroadcastChannel.prototype.postMessage;
    spies.push(
      vi.spyOn(BroadcastChannel.prototype, "postMessage").mockImplementation(function (this: BroadcastChannel, m: unknown) {
        posted.push(m);
        return post.call(this, m);
      }),
    );
  }
  const callsBefore = tab.wire.calls.length;
  let answer: unknown;
  let threw: unknown;
  try {
    answer = await road.run(tab, v, prepared, (x) => heard.push(x));
    await turns();
  } catch (e) {
    threw = e;
  } finally {
    for (const s of spies) s.mockRestore();
  }
  return {
    answer: canariesIn(answer),
    callbacks: canariesIn(heard),
    events: canariesIn(posted),
    leftOnTheStore: SEARCHABLE.filter((c) => fieldsText(tab.store).includes(c) && !storeBefore.has(c)),
    leftInTheBrowser: SEARCHABLE.filter((c) => browserText(tab.browser).includes(c) && !browserBefore.has(c)),
    hashForms: ((): string[] => {
      const handed = [asText(answer), asText(heard), asText(posted)].join("\n");
      const kept = `${fieldsText(tab.store)}\n${browserText(tab.browser)}`;
      return forms.filter((f) => handed.includes(f.form) || (kept.includes(f.form) && !formsBefore.has(f.label))).map((f) => f.label);
    })(),
    wrote: tab.wire.calls.slice(callsBefore).some((c) => c === "pushMutations" || c === "restoreItem"),
    threw,
  };
}
