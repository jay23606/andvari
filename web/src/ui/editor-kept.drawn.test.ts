// The item editor's hidden fields: each opens as the fixed mask and holds no value; its Show opens the stored value at
// the press (through the ask where one is wired, else through the store's opening point) and puts it in the field for
// editing in place. A field shown and left as it was is still taken from the item at the save; a changed one replaces it.
import { createElement } from "react";
import { act } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "../vault/askanswer.testkit";
import { keptFields } from "../vault/itemclosed";
import { type AskGate, type ItemWire, VaultStore } from "../vault/store";
import { answerShowAsk } from "./askanswer.testkit";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { Editor } from "./Vault";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_E = "pw-e1";
const TOTP_E = "JBSWY3DPEHPK3PXP";
const NUMBER_E = "4242424242424242";
const CODE_E = "737";
const TOTP_LABEL = "One-time code setup key (otpauth:// link or text)";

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

async function storeWith(docs: Record<string, ItemDoc>): Promise<{ store: VaultStore; ids: Record<string, string> }> {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "edt-t1",
    email: "editor@example.com",
    displayName: "editor",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const ids: Record<string, string> = {};
  const items: WireItem[] = [];
  for (const [k, doc] of Object.entries(docs)) {
    const itemId = account.newItemId();
    ids[k] = itemId;
    const up = account.encryptItem(vaultId, itemId, doc);
    items.push({ itemId, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api as unknown as ApiClient, account, undefined, undefined, api as unknown as ItemWire);
  await store.sync();
  return { store, ids };
}

const LOGIN: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: PW_E, totp: TOTP_E } };
const CARD: ItemDoc = { type: "card", name: "Visa", card: { cardholderName: "R Hood", number: NUMBER_E, expMonth: "04", expYear: "2031", securityCode: CODE_E } };
const NOTES_E = "the boat key hangs by the north door";
const NOTE: ItemDoc = { type: "note", name: "Plan", notes: NOTES_E };
/** The fixed mask a hidden field shows in place of its value: eight dots, whatever the value's length. */
const MASK = "•".repeat(8);

const noop = (): void => {};
const saved: ItemDoc[] = [];
/** The editor of [itemId] as the vault screen draws it; a save goes through the store. */
function drawEditor(store: VaultStore, itemId: string): Promise<Drawn> {
  const e = store.editItem(itemId)!;
  const onSave = async (d: ItemDoc) => {
    saved.push(d);
    await store.save(itemId, d, [], undefined, e.vaultId);
  };
  return draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave, onCancel: noop, store, itemId }));
}
const inputNamed = (page: ParentNode, label: string): HTMLInputElement => page.querySelector(`input[aria-label="${label}"]`) as HTMLInputElement;
const pageText = (page: HTMLElement): string => page.outerHTML + [...page.querySelectorAll("input, textarea")].map((e) => (e as HTMLInputElement).value).join("|");
async function submit(page: HTMLElement): Promise<void> {
  const form = page.querySelector("form")!;
  await act(async () => {
    form.dispatchEvent(new (form.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("submit", { bubbles: true, cancelable: true }));
  });
  await settle();
}
/** A wired gate that answers yes with the stored value; it records each request. */
function yesGate(store: VaultStore): { gate: AskGate; asked: string[] } {
  const asked: string[] = [];
  const gate = {
    ask: null,
    cancelAsk: noop,
    async requestSecret(itemId: string, field: string, use: string) {
      asked.push(`${field}:${use}`);
      const doc = store.openItem(itemId)!.doc;
      if (field === "notes") return doc.notes!;
      return field === "password" ? doc.login!.password! : field === "totp" ? doc.login!.totp! : field === "cardNumber" ? doc.card!.number! : doc.card!.securityCode!;
    },
  } as unknown as AskGate;
  return { gate, asked };
}

let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
  saved.length = 0;
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the editor's hidden fields", () => {
  it("open holding no value; the password's and the one-time code's Show put the stored value in the field, opened at the press", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawEditor(store, ids.login!);
    for (const v of [PW_E, TOTP_E]) expect(pageText(screen.page)).not.toContain(v);
    expect(opened).not.toHaveBeenCalled();
    const [showPw, showCode] = buttonsNamed(screen.page, "Show");
    await click(showPw!);
    await answerShowAsk(screen.page);
    expect(inputNamed(screen.page, "Password").value).toBe(PW_E);
    expect(inputNamed(screen.page, "Password").type).toBe("text");
    await click(showCode!);
    expect(inputNamed(screen.page, TOTP_LABEL).value).toBe(TOTP_E);
    expect(opened).not.toHaveBeenCalled();
  });

  it("the card number's and the security code's Show put the stored value in the field", async () => {
    const { store, ids } = await storeWith({ card: CARD });
    screen = await drawEditor(store, ids.card!);
    for (const v of [NUMBER_E, CODE_E]) expect(pageText(screen.page)).not.toContain(v);
    const [showNumber, showCode] = buttonsNamed(screen.page, "Show");
    await click(showNumber!);
    await answerShowAsk(screen.page);
    await click(showCode!);
    expect(inputNamed(screen.page, "Card number").value).toBe(NUMBER_E);
    expect(inputNamed(screen.page, "Security code").value).toBe(CODE_E);
    // Hide drops the value from the field again.
    await click(buttonsNamed(screen.page, "Hide")[0]!);
    expect(pageText(screen.page)).not.toContain(NUMBER_E);
  });

  it("with a gate wired, each Show asks through it and never opens the item itself", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    await openAskGrace(store);
    const { gate, asked } = yesGate(store);
    Object.defineProperty(store, "askGate", { value: gate });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawEditor(store, ids.login!);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    expect(inputNamed(screen.page, "Password").value).toBe(PW_E);
    expect(inputNamed(screen.page, TOTP_LABEL).value).toBe(TOTP_E);
    await screen.unmount();
    screen = await drawEditor(store, ids.card!);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    expect(inputNamed(screen.page, "Card number").value).toBe(NUMBER_E);
    expect(inputNamed(screen.page, "Security code").value).toBe(CODE_E);
    expect(asked).toEqual(["password:show", "totp:show", "cardNumber:show", "cardCode:show"]);
    // Only the gate's own stand-in opened the item: one call per ask.
    expect(opened).toHaveBeenCalledTimes(4);
  });

  it("a shown field left as it was is still kept at the save; a changed one replaces the stored value", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    screen = await drawEditor(store, ids.login!);
    await openAskGrace(store);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await type(inputNamed(screen.page, "Password"), `${PW_E}x`);
    await submit(screen.page);
    expect(keptFields(saved[0]!)).toEqual(["totp"]);
    expect(saved[0]!.login?.totp ?? "").toBe("");
    const login = store.openItem(ids.login!)!.doc;
    expect(login.login?.password).toBe(`${PW_E}x`);
    expect(login.login?.totp).toBe(TOTP_E);
    await screen.unmount();
    screen = await drawEditor(store, ids.card!);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await type(inputNamed(screen.page, "Card number"), "4000056655665556");
    await submit(screen.page);
    expect(keptFields(saved[1]!)).toEqual(["cardCode"]);
    expect(saved[1]!.card?.securityCode ?? "").toBe("");
    const card = store.openItem(ids.card!)!.doc;
    expect(card.card?.number).toBe("4000056655665556");
    expect(card.card?.securityCode).toBe(CODE_E);
  });
});

describe("the editor's notes, held closed like the other hidden fields", () => {
  const notesField = (page: ParentNode): HTMLTextAreaElement => page.querySelector('textarea[aria-label="Notes"]') as HTMLTextAreaElement;
  /** The dots drawn beside [field] in its row, hidden from a screen reader; null when none are drawn. */
  const maskBeside = (field: Element): string | null => field.closest(".secret-row")?.querySelector('[aria-hidden="true"].kept-mask')?.textContent ?? null;

  it("open as the fixed mask holding no value; Show puts the stored notes in the same field, opened at the press, and Hide drops them", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawEditor(store, ids.note!);
    expect(pageText(screen.page)).not.toContain(NOTES_E);
    const field = notesField(screen.page);
    expect(field).not.toBeNull();
    expect({ value: field.value, placeholder: field.placeholder, mask: maskBeside(field) }).toEqual({ value: "", placeholder: "", mask: MASK });
    expect(opened).not.toHaveBeenCalled();
    await click(buttonNamed(screen.page, "Show"));
    await answerShowAsk(screen.page);
    expect(notesField(screen.page)).toBe(field);
    expect(field.value).toBe(NOTES_E);
    expect(opened).not.toHaveBeenCalled();
    await click(buttonNamed(screen.page, "Hide"));
    expect(pageText(screen.page)).not.toContain(NOTES_E);
    expect({ value: notesField(screen.page).value, placeholder: notesField(screen.page).placeholder, mask: maskBeside(notesField(screen.page)) }).toEqual({ value: "", placeholder: "", mask: MASK });
  });

  it("with a gate wired, the notes' Show asks through it and never opens the item itself", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    await openAskGrace(store);
    const { gate, asked } = yesGate(store);
    Object.defineProperty(store, "askGate", { value: gate });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawEditor(store, ids.note!);
    await click(buttonNamed(screen.page, "Show"));
    expect(notesField(screen.page).value).toBe(NOTES_E);
    expect(asked).toEqual(["notes:show"]);
    // Only the gate's own stand-in opened the item.
    expect(opened).toHaveBeenCalledTimes(1);
  });

  it("notes shown and left as they were are kept at the save; changed notes replace the stored ones", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    screen = await drawEditor(store, ids.note!);
    await click(buttonNamed(screen.page, "Show"));
    await answerShowAsk(screen.page);
    await submit(screen.page);
    expect(keptFields(saved[0]!)).toEqual(["notes"]);
    expect(saved[0]!.notes ?? "").toBe("");
    expect(store.openItem(ids.note!)!.doc.notes).toBe(NOTES_E);
    await screen.unmount();
    screen = await drawEditor(store, ids.note!);
    await click(buttonNamed(screen.page, "Show"));
    await type(notesField(screen.page) as unknown as HTMLInputElement, `${NOTES_E}, under the mat`);
    await submit(screen.page);
    expect(keptFields(saved[1]!)).toEqual([]);
    expect(store.openItem(ids.note!)!.doc.notes).toBe(`${NOTES_E}, under the mat`);
  });

  it("notes typed into without a Show replace the stored ones, and the stored notes never reach the page", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawEditor(store, ids.note!);
    await type(notesField(screen.page) as unknown as HTMLInputElement, "new words only");
    expect(pageText(screen.page)).not.toContain(NOTES_E);
    expect(opened).not.toHaveBeenCalled();
    await submit(screen.page);
    expect(keptFields(saved[0]!)).toEqual([]);
    await openAskGrace(store);
    expect(store.openItem(ids.note!)!.doc.notes).toBe("new words only");
  });
});
