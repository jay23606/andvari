import { createElement } from "react";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { openAskGrace } from "../vault/askanswer.testkit";
import { type ItemWire, VaultStore } from "../vault/store";
import { click, draw, type Drawn, type } from "./dom.testkit";
import { newItemDoc, SECRET_MARKS, SECRET_NAMES, type SecretKind, showPress } from "./secretFieldsSeam.testkit";
import { Detail, Editor } from "./Vault";

/**
 * The rig of this set's web tests: one account's vault over a fake server, holding a login with a setup key and notes,
 * a login with neither, a card with notes and a note; the item editor and the item's detail drawn over the real store
 * as the vault screen draws them, and the editor of a new login, card and note, each drawn alone into a happy-dom page.
 * Fields are found by the names and marks the seam lists; what a field carries is read as the browser's DOM holds it.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };

/** A login with a password, a setup key and notes: each is held closed in the editor and hidden in the detail. */
export const LOGIN: ItemDoc = {
  type: "login",
  name: "Garden gate",
  notes: "the spare key is under the third stone",
  login: { username: "gate-keeper", password: "Tr0ub4dor-gate-93", totp: "JBSWY3DPEHPK3PXP", uris: ["https://gate.example.org"] },
};
/** A login with a password and no setup key and no notes: its editor draws both as plain fields. */
export const PLAIN_LOGIN: ItemDoc = { type: "login", name: "Shed", login: { username: "shed-keeper", password: "shed-pw-41", uris: ["https://shed.example.org"] } };
/** A card with every field and notes. */
export const CARD: ItemDoc = {
  type: "card",
  name: "Travel card",
  notes: "call the bank before a trip",
  card: { cardholderName: "R Hood", number: "4242424242424242", expMonth: "04", expYear: "2031", securityCode: "737", postalCode: "SW1A 1AA" },
};
/** A note. */
export const NOTE: ItemDoc = { type: "note", name: "Plan", notes: "the boat key hangs by the north door" };
/** What is typed into a new item's secret fields. */
export const TYPED: Record<SecretKind, string> = {
  password: "new-pw-Vx81",
  setupKey: "GEZDGNBVGY3TQOJQ",
  cardNumber: "4000 0566 5566 5556",
  securityCode: "4021",
  notes: "typed notes, not yet saved",
};

class FakeApi {
  queue: SyncResponse[] = [];
  rev = 1;
  async sync(): Promise<SyncResponse> {
    const resp = this.queue.shift() ?? { rev: this.rev, full: false, vaults: [], grants: [], items: [], removedGrants: [] };
    this.rev = Math.max(this.rev, resp.rev);
    return resp;
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 2 })) };
  }
}

/** The account's store, synced, with the four items saved; [ids] by their names here. */
export interface Bed {
  readonly store: VaultStore;
  readonly ids: Record<"login" | "plainLogin" | "card" | "note", string>;
}

export async function bed(): Promise<Bed> {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "sfn-t1",
    email: "fields@example.com",
    displayName: "fields",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek,
    recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const docs = { login: LOGIN, plainLogin: PLAIN_LOGIN, card: CARD, note: NOTE };
  const ids = {} as Record<keyof typeof docs, string>;
  const items: WireItem[] = [];
  for (const [k, doc] of Object.entries(docs) as [keyof typeof docs, ItemDoc][]) {
    const itemId = account.newItemId();
    ids[k] = itemId;
    // The sealed road with its provenance named (the vault it is planted in), never the provenance-free shim: the web's
    // INV-SEAL tripwire counts every file that is not *.test.ts as product code.
    const up = account.sealItem({ kind: "chosen", vaultId }, itemId, doc);
    items.push({ itemId, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api as unknown as ApiClient, account, undefined, undefined, api as unknown as ItemWire);
  await store.sync();
  // These tests are not about the ask before showing: its 30-second grace is opened through the store's real gate,
  // so Show hands out as it does inside a grace (the ask itself is pinned elsewhere).
  await openAskGrace(store);
  return { store, ids };
}

/** Each screen the tests draw: an item's editor, a new item's editor (its secret fields typed into), an item's detail. */
export type State = "login" | "plainLogin" | "newLogin" | "card" | "newCard" | "note" | "newNote" | "loginDetail" | "cardDetail" | "noteDetail";
export const STATE_SAYS: Record<State, string> = {
  login: "a login's editor",
  plainLogin: "the editor of a login with no setup key and no notes",
  newLogin: "a new login's editor",
  card: "a card's editor",
  newCard: "a new card's editor",
  note: "a note's editor",
  newNote: "a new note's editor",
  loginDetail: "a login's detail",
  cardDetail: "a card's detail",
  noteDetail: "a note's detail",
};
export const EVERY_STATE = Object.keys(STATE_SAYS) as State[];
/** The editor's states and the detail's. */
export const EDITOR_STATES: readonly State[] = ["login", "plainLogin", "newLogin", "card", "newCard", "note", "newNote"];
export const DETAIL_STATES: readonly State[] = ["loginDetail", "cardDetail", "noteDetail"];

/** A screen drawn, with what it is. */
export interface View extends Drawn {
  readonly says: string;
}

const noop = (): void => {};

/** The secret fields typed into in a new item's editor, in order. */
const TYPED_IN: Partial<Record<State, SecretKind[]>> = {
  newLogin: ["password", "setupKey", "notes"],
  newCard: ["cardNumber", "securityCode", "notes"],
  newNote: ["notes"],
};

/** [state] drawn over [b]'s store; a new item's secret fields are typed into, as a person makes the item. */
export async function drawState(b: Bed, state: State): Promise<View> {
  const editor = (initial: ItemDoc, itemId?: string): Promise<Drawn> =>
    draw(createElement(Editor, { initial, policy: null, ownsTarget: () => true, onSave: async () => {}, onCancel: noop, store: b.store, itemId: itemId ?? null }));
  const detail = (itemId: string): Promise<Drawn> => {
    const item = b.store.get(itemId)!;
    return draw(createElement(Detail, { item, client: {} as ApiClient, store: b.store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop }));
  };
  let drawn: Drawn;
  switch (state) {
    case "login":
    case "plainLogin":
    case "card":
    case "note":
      drawn = await editor(b.store.editItem(b.ids[state])!.doc, b.ids[state]);
      break;
    case "newLogin":
      drawn = await editor(newItemDoc("login"));
      break;
    case "newCard":
      drawn = await editor(newItemDoc("card"));
      break;
    case "newNote":
      drawn = await editor(newItemDoc("note"));
      break;
    case "loginDetail":
      drawn = await detail(b.ids.login);
      break;
    case "cardDetail":
      drawn = await detail(b.ids.card);
      break;
    case "noteDetail":
      drawn = await detail(b.ids.note);
      break;
  }
  const view: View = { ...drawn, says: STATE_SAYS[state] };
  for (const kind of TYPED_IN[state] ?? []) await type(fieldOf(view.page, kind) as HTMLInputElement, TYPED[kind]);
  return view;
}

/** Every input and text area drawn on [page]. */
export function fieldsOf(page: ParentNode): (HTMLInputElement | HTMLTextAreaElement)[] {
  return [...page.querySelectorAll("input, textarea")] as (HTMLInputElement | HTMLTextAreaElement)[];
}

const textOf = (e: Element): string => (e.textContent ?? "").replace(/\s+/g, " ").trim();

/** [field]'s name: its aria-label, else the text of the label on [page] that points at it, else of its field's label. */
export function nameOf(page: ParentNode, field: Element): string {
  const aria = field.getAttribute("aria-label");
  if (aria !== null) return aria.trim();
  if (field.id !== "") {
    const pointing = [...page.querySelectorAll("label")].find((l) => l.getAttribute("for") === field.id);
    if (pointing !== undefined) return textOf(pointing);
  }
  const own = field.closest(".field")?.querySelector("label");
  return own ? textOf(own) : "";
}

/** The kind of secret [field]'s name says it holds (the seam's names), or null. */
export function kindOf(page: ParentNode, field: Element): SecretKind | null {
  const name = nameOf(page, field).toLowerCase();
  for (const [kind, start] of Object.entries(SECRET_NAMES) as [SecretKind, string][]) if (name.startsWith(start.toLowerCase())) return kind;
  return null;
}

/** Whether [field] is a secret field: its name says a kind of secret, or it carries one of the seam's marks. */
export function isSecret(page: ParentNode, field: Element): boolean {
  return kindOf(page, field) !== null || SECRET_MARKS.some((m) => field.matches(m));
}

/** Every secret field drawn on [page]. */
export function secretFieldsOf(page: ParentNode): (HTMLInputElement | HTMLTextAreaElement)[] {
  return fieldsOf(page).filter((f) => isSecret(page, f));
}

/** The one field on [page] whose name says [kind]; it fails where there is none or more than one. */
export function fieldOf(page: ParentNode, kind: SecretKind): HTMLInputElement | HTMLTextAreaElement {
  const all = fieldsOf(page).filter((f) => kindOf(page, f) === kind);
  if (all.length !== 1) throw new Error(`${all.length} fields named ${SECRET_NAMES[kind]}`);
  return all[0]!;
}

/** The one field on [page] whose name is [name] exactly (a plain field); it fails where there is none or more than one. */
export function plainFieldNamed(page: ParentNode, name: string): HTMLInputElement | HTMLTextAreaElement {
  const all = fieldsOf(page).filter((f) => nameOf(page, f) === name);
  if (all.length !== 1) throw new Error(`${all.length} fields named ${name}`);
  return all[0]!;
}

/** What a secret field carries: spell checking off, correction off, capitals off, each as the browser's DOM holds it. */
export const NO_SPELLING = { spellcheck: "false", autocorrect: "off", autocapitalize: "off" } as const;
export type Carried = keyof typeof NO_SPELLING;

/**
 * [name] on [field] as the browser's DOM holds it: the attribute; where only the property was set and the page does not
 * write it back, the attribute that property stands for (spellcheck false is "false", autocorrect false is "off", the
 * autocapitalize text is itself); null where it is not there.
 */
export function asTheDomHasIt(field: object, name: Carried): string | null {
  const own = (field as { getAttribute(n: string): string | null }).getAttribute(name);
  if (own !== null) return own;
  const prop = (field as Record<string, unknown>)[name];
  if (typeof prop === "boolean") return name === "autocorrect" ? (prop ? "on" : "off") : String(prop);
  if (typeof prop === "string" && prop !== "") return prop;
  return null;
}

/** The three as [field] carries them, said in one line. */
export function carriedLine(field: object): string {
  return (Object.keys(NO_SPELLING) as Carried[]).map((n) => `${n}=${asTheDomHasIt(field, n) ?? "absent"}`).join(" ");
}

/** Whether [field] carries all three. */
export function carriesAll(field: object): boolean {
  return (Object.keys(NO_SPELLING) as Carried[]).every((n) => (asTheDomHasIt(field, n) ?? "").toLowerCase() === NO_SPELLING[n]);
}

/** A line for each of [fields] that does not carry all three, saying where it is drawn, what it is and what it carries. */
export function lacking(page: ParentNode, where: string, fields: readonly Element[]): string[] {
  return fields
    .filter((f) => !carriesAll(f))
    .map((f) => `${where}: ${nameOf(page, f) || "(no name)"} (${f.tagName.toLowerCase()}${f.tagName === "INPUT" ? ` type ${(f as HTMLInputElement).type}` : ""}): ${carriedLine(f)}`);
}

/** Presses [field]'s Show press (through the seam); it fails where the field has none. */
export async function show(view: View, field: Element): Promise<void> {
  const press = showPress(view.page, field);
  if (press === null) throw new Error(`${view.says}: ${nameOf(view.page, field)} has no Show press`);
  await click(press);
}

/** Presses the Show press of every secret field on the screen that has one, one after another. */
export async function showEvery(view: View): Promise<void> {
  for (let i = 0; i < 12; i++) {
    const press = secretFieldsOf(view.page)
      .map((f) => showPress(view.page, f))
      .find((b) => b !== null);
    if (press === undefined || press === null) return;
    await click(press);
  }
  throw new Error(`${view.says}: a Show press is still drawn after twelve presses`);
}
