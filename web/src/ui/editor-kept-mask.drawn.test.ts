// The item editor's hidden fields, as a screen reader meets them: a field held closed is read by its name, that it is
// kept unchanged, and that typing a new one replaces it ("{name}, unchanged. Type a new one to replace it."), never as
// its dots. The eight dots are an aria-hidden mask drawn in the field's row, always exactly the fixed eight whatever the
// value's length; the field itself has no placeholder and holds no value while hidden, and the kept secret is nowhere in
// the page. Show puts the value in the field and the mask goes; Hide brings the mask back. Typing into the field takes
// it off the kept list, and the mask goes for good. An editor opened to generate a new password shows that password
// with no mask over it, and the password is no longer kept.
import { act, createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { generatePassword } from "../crypto/generator";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "../vault/askanswer.testkit";
import { keptFields } from "../vault/itemclosed";
import { type ItemWire, VaultStore } from "../vault/store";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { answerShowAsk } from "./askanswer.testkit";
import { EDITOR_SECRET_KEPT_HINT, fill } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { Editor, HIDDEN_MASK } from "./Vault";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_E = "pw-e1-a-rather-long-password-of-many-characters";
const TOTP_E = "JBSWY3DPEHPK3PXP";
const NUMBER_E = "4242424242424242";
const CODE_E = "737";
const NOTES_E = "the boat key hangs by the north door";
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
    inviteToken: "edm-t1",
    email: "mask@example.com",
    displayName: "mask",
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
const NOTE: ItemDoc = { type: "note", name: "Plan", notes: NOTES_E };

const noop = (): void => {};
const saved: ItemDoc[] = [];
/** The editor of [itemId], opened holding the new password [startPassword] when given; a save goes through the store. */
function drawEditor(store: VaultStore, itemId: string, startPassword?: string): Promise<Drawn> {
  const e = store.editItem(itemId)!;
  const onSave = async (d: ItemDoc) => {
    saved.push(d);
    await store.save(itemId, d, [], undefined, e.vaultId);
  };
  return draw(createElement(Editor, { initial: e.doc, policy: null, startPassword, ownsTarget: () => true, onSave, onCancel: noop, store, itemId }));
}
async function submit(page: HTMLElement): Promise<void> {
  const form = page.querySelector("form")!;
  await act(async () => {
    form.dispatchEvent(new (form.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("submit", { bubbles: true, cancelable: true }));
  });
  await settle();
}
const fieldNamed = (page: ParentNode, label: string): HTMLInputElement => page.querySelector(`input[aria-label="${label}"], textarea[aria-label="${label}"]`) as HTMLInputElement;
const pageText = (page: HTMLElement): string => page.outerHTML + [...page.querySelectorAll("input, textarea")].map((e) => (e as HTMLInputElement).value).join("|");

/** The aria-hidden mask drawn in [field]'s row, or null. */
function maskOf(field: HTMLElement): HTMLElement | null {
  const row = field.closest(".secret-row");
  return (row?.querySelector('[aria-hidden="true"].kept-mask') as HTMLElement | null) ?? null;
}

/** What [field]'s description says: the text of the elements its aria-describedby names. */
function describedAs(field: HTMLElement): string {
  const ids = (field.getAttribute("aria-describedby") ?? "").split(/\s+/).filter((s) => s.length > 0);
  return ids.map((id) => field.ownerDocument.getElementById(id)?.textContent ?? "").join(" ");
}

/** A kept field before Show: no placeholder, no value, the fixed mask beside it, described as kept unchanged. */
function expectKept(field: HTMLInputElement, label: string): void {
  expect(field, label).not.toBeNull();
  expect(field.getAttribute("placeholder") ?? "", `${label}: no placeholder`).toBe("");
  expect(field.value, `${label}: no value while hidden`).toBe("");
  const mask = maskOf(field);
  expect(mask, `${label}: the mask is drawn in the field's row`).not.toBeNull();
  expect(mask!.textContent, `${label}: exactly the fixed eight dots`).toBe(HIDDEN_MASK);
  expect(HIDDEN_MASK).toBe(String.fromCharCode(0x2022).repeat(8));
  expect(describedAs(field), `${label}: described as kept unchanged`).toBe(fill(EDITOR_SECRET_KEPT_HINT, label));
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

describe("the editor's kept fields as a screen reader meets them", () => {
  it("the line that describes a kept field is the approved one, byte for byte", () => {
    expect(EDITOR_SECRET_KEPT_HINT).toBe("{0}, unchanged. Type a new one to replace it.");
  });

  it("a login's password and setup key: no placeholder, the fixed mask aria-hidden in the row, described as kept unchanged", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    screen = await drawEditor(store, ids.login!);
    expectKept(fieldNamed(screen.page, "Password"), "Password");
    expectKept(fieldNamed(screen.page, TOTP_LABEL), TOTP_LABEL);
    for (const v of [PW_E, TOTP_E]) expect(pageText(screen.page)).not.toContain(v);
  });

  it("a card's number and security code, and a note's notes, the same", async () => {
    const { store, ids } = await storeWith({ card: CARD, note: NOTE });
    screen = await drawEditor(store, ids.card!);
    expectKept(fieldNamed(screen.page, "Card number"), "Card number");
    expectKept(fieldNamed(screen.page, "Security code"), "Security code");
    for (const v of [NUMBER_E, CODE_E]) expect(pageText(screen.page)).not.toContain(v);
    await screen.unmount();
    screen = await drawEditor(store, ids.note!);
    expectKept(fieldNamed(screen.page, "Notes"), "Notes");
    expect(pageText(screen.page)).not.toContain(NOTES_E);
  });

  it("the setup key's and the card number's labels still name their fields", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    screen = await drawEditor(store, ids.login!);
    const labelled = (field: HTMLElement): boolean => [...screen!.page.querySelectorAll("label")].some((l) => (l as HTMLLabelElement).htmlFor === field.id);
    const totp = fieldNamed(screen.page, TOTP_LABEL);
    expect(totp.id.length).toBeGreaterThan(0);
    expect(labelled(totp)).toBe(true);
    await screen.unmount();
    screen = await drawEditor(store, ids.card!);
    const number = fieldNamed(screen.page, "Card number");
    expect(number.id.length).toBeGreaterThan(0);
    expect(labelled(number)).toBe(true);
  });

  it("Show puts the value in the field and the mask goes; Hide brings the mask back and the value leaves", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, note: NOTE });
    screen = await drawEditor(store, ids.login!);
    const [showPw] = buttonsNamed(screen.page, "Show");
    await click(showPw!);
    await answerShowAsk(screen.page);
    const pw = fieldNamed(screen.page, "Password");
    expect(pw.value).toBe(PW_E);
    expect(maskOf(pw), "no mask while shown").toBeNull();
    expect(pw.getAttribute("aria-describedby") ?? "", "not described as kept while shown").toBe("");
    await click(buttonsNamed(screen.page, "Hide")[0]!);
    expectKept(fieldNamed(screen.page, "Password"), "Password");
    expect(pageText(screen.page)).not.toContain(PW_E);
    await screen.unmount();
    screen = await drawEditor(store, ids.note!);
    await click(buttonsNamed(screen.page, "Show")[0]!);
    expect(fieldNamed(screen.page, "Notes").value).toBe(NOTES_E);
    expect(maskOf(fieldNamed(screen.page, "Notes"))).toBeNull();
    await click(buttonsNamed(screen.page, "Hide")[0]!);
    expectKept(fieldNamed(screen.page, "Notes"), "Notes");
    expect(pageText(screen.page)).not.toContain(NOTES_E);
  });

  it("typing into a kept field takes the mask and the description away", async () => {
    const { store, ids } = await storeWith({ card: CARD });
    screen = await drawEditor(store, ids.card!);
    const code = fieldNamed(screen.page, "Security code");
    await type(code, "12");
    expect(maskOf(fieldNamed(screen.page, "Security code"))).toBeNull();
    expect(fieldNamed(screen.page, "Security code").getAttribute("aria-describedby") ?? "").toBe("");
    expect(fieldNamed(screen.page, "Security code").value).toBe("12");
  });

  it("an editor opened to generate a new password shows it with no mask or description, off the kept list, and Save stores it", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    screen = await drawEditor(store, ids.login!, generatePassword());
    await settle();
    const pw = fieldNamed(screen.page, "Password");
    const made = pw.value;
    expect(made.length, "the new password is in the field").toBeGreaterThan(0);
    expect(made).not.toBe(PW_E);
    expect(pw.getAttribute("type"), "the new password is shown").toBe("text");
    expect(maskOf(pw), "no mask over the new password").toBeNull();
    expect(screen.page.querySelectorAll(".kept-mask").length, "only the setup key's mask is drawn").toBe(1);
    expect(pw.getAttribute("aria-describedby") ?? "", "not described as kept").toBe("");
    expectKept(fieldNamed(screen.page, TOTP_LABEL), TOTP_LABEL);
    await submit(screen.page);
    expect(saved.length, "one save").toBe(1);
    expect(keptFields(saved[0]!), "the password is off the kept list").toEqual(["totp"]);
    await openAskGrace(store);
    expect(store.openItem(ids.login!)!.doc.login!.password, "the save stores the new password").toBe(made);
    expect(store.openItem(ids.login!)!.doc.login!.totp, "the setup key is kept as it was").toBe(TOTP_E);
  });
});
