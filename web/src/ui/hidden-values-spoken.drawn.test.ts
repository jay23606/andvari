// What a screen reader hears at a hidden value and at its Show and Hide press: the hidden value is read as the field's
// name and that it is hidden (a hidden card number as its last four), never as its dots and never as an image; every
// Show and Hide press is named with the field beside it, while the button still draws Show or Hide.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";
import { openAskGrace } from "../vault/askanswer.testkit";
import { type ItemWire, VaultStore } from "../vault/store";
import { answerShowAsk } from "./askanswer.testkit";
import { CARD_NUMBER_HIDDEN_SPOKEN, HIDDEN_SPOKEN, HIDE_FIELD_NAMED, SHOW_FIELD_NAMED } from "./copy";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { Detail, Editor } from "./Vault";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const BULLET = String.fromCharCode(0x2022);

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
    inviteToken: "hvs-t1",
    email: "spoken@example.com",
    displayName: "spoken",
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

const LOGIN: ItemDoc = { type: "login", name: "Mail", notes: "door 8812", login: { username: "robin", password: "pw-s1", totp: "JBSWY3DPEHPK3PXP" } };
const CARD: ItemDoc = { type: "card", name: "Visa", card: { cardholderName: "R Hood", number: "4242424242424242", expMonth: "04", expYear: "2031", securityCode: "737" } };
const NOTE: ItemDoc = { type: "note", name: "Plan", notes: "the boat key hangs by the north door" };
const TOTP_LABEL = "One-time code setup key (otpauth:// link or text)";

const noop = (): void => {};
function drawItem(store: VaultStore, itemId: string): Promise<Drawn> {
  const item = store.get(itemId)!;
  return draw(createElement(Detail, { item, client: {} as ApiClient, store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop }));
}
function drawEditor(store: VaultStore, itemId: string): Promise<Drawn> {
  const e = store.editItem(itemId)!;
  return draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave: async () => {}, onCancel: noop, store, itemId }));
}

/** The Show and Hide presses on the page, as their spoken names (aria-label, else the drawn text). */
function pressNames(page: ParentNode): string[] {
  return [...page.querySelectorAll("button")].filter((b) => b.textContent === "Show" || b.textContent === "Hide").map((b) => b.getAttribute("aria-label") ?? b.textContent ?? "");
}

/** What a screen reader reads out of [el], in order: text, a field's name and value, a button's name; nothing under aria-hidden. */
function readOut(el: Element): string[] {
  const out: string[] = [];
  const walk = (n: Node): void => {
    if (n.nodeType === 3) {
      const t = (n.textContent ?? "").trim();
      if (t !== "") out.push(t);
      return;
    }
    if (n.nodeType !== 1) return;
    const e = n as Element;
    if (e.getAttribute("aria-hidden") === "true") return;
    if (e.tagName === "INPUT" || e.tagName === "TEXTAREA") {
      const name = e.getAttribute("aria-label");
      if (name) out.push(name);
      const v = (e as HTMLInputElement).value;
      if (v !== "" && (e as HTMLInputElement).type !== "password") out.push(v);
      return;
    }
    if (e.tagName === "BUTTON") {
      out.push(e.getAttribute("aria-label") ?? (e.textContent ?? "").trim());
      return;
    }
    for (const c of e.childNodes) walk(c);
  };
  walk(el);
  return out;
}

/** The row a hidden value is drawn in: the .secret-row holding the field named [label]. */
function rowOf(page: ParentNode, label: string): Element {
  const field = page.querySelector(`.secret-row [aria-label="${label}"]`);
  if (field === null) throw new Error(`no field named ${label}`);
  return field.closest(".secret-row")!;
}

let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the words", () => {
  it("are the approved lines, byte for byte, and the hidden ones are the extension's own", () => {
    expect(SHOW_FIELD_NAMED).toBe("Show {0}");
    expect(HIDE_FIELD_NAMED).toBe("Hide {0}");
    expect(HIDDEN_SPOKEN).toBe("{0}, hidden");
    expect(CARD_NUMBER_HIDDEN_SPOKEN).toBe("Card number ending in {0}");
    const ext = readFileSync(fileURLToPath(new URL("../../../extension/src/copy.ts", import.meta.url)), "utf8");
    expect(ext).toContain(`export const HIDDEN_SPOKEN = ${JSON.stringify(HIDDEN_SPOKEN)};`);
    expect(ext).toContain(`export const CARD_NUMBER_HIDDEN_SPOKEN = ${JSON.stringify(CARD_NUMBER_HIDDEN_SPOKEN)};`);
  });
});

describe("the item detail", () => {
  it("names each Show press with its field, and each Hide press after it; the buttons still draw Show and Hide", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    screen = await drawItem(store, ids.login!);
    expect(pressNames(screen.page)).toEqual(["Show Password", "Show One-time code", "Show Notes"]);
    await openAskGrace(store);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await settle();
    expect(pressNames(screen.page)).toEqual(["Hide Password", "Hide One-time code", "Hide Notes"]);
    await screen.unmount();
    screen = await drawItem(store, ids.card!);
    expect(pressNames(screen.page)).toEqual(["Show Card number", "Show Security code"]);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await settle();
    expect(pressNames(screen.page)).toEqual(["Hide Card number", "Hide Security code"]);
  });

  it("reads a hidden value as its name and that it is hidden, never a dot and never an image; after Show, as the value", async () => {
    const { store, ids } = await storeWith({ login: LOGIN });
    screen = await drawItem(store, ids.login!);
    for (const label of ["Password", "One-time code", "Notes"]) {
      const said = readOut(rowOf(screen.page, label));
      expect(said[0], label).toBe(`${label}, hidden`);
      expect(said.join(" ").includes(BULLET), label).toBe(false);
      expect(rowOf(screen.page, label).querySelector('[role="img"]'), label).toBeNull();
    }
    const spoken = rowOf(screen.page, "Password").querySelector(".visually-hidden")!;
    expect(spoken.textContent).toBe("Password, hidden");
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await answerShowAsk(screen.page);
    await settle();
    const after = readOut(rowOf(screen.page, "Password"));
    expect(after.slice(0, 2)).toEqual(["Password", "pw-s1"]);
    expect(after.join(" ")).not.toContain("hidden");
    await click(buttonsNamed(screen.page, "Hide")[0]!);
    await settle();
    expect(readOut(rowOf(screen.page, "Password"))[0]).toBe("Password, hidden");
  });

  it("reads a hidden card number by its last four, never as a hidden value or its dots; the security code as hidden", async () => {
    const { store, ids } = await storeWith({ card: CARD });
    screen = await drawItem(store, ids.card!);
    const number = readOut(rowOf(screen.page, "Card number"));
    expect(number[0]).toBe("Card number ending in 4242");
    expect(number.join(" ")).not.toContain("Card number, hidden");
    expect(number.join(" ").includes(BULLET)).toBe(false);
    expect(readOut(rowOf(screen.page, "Security code"))[0]).toBe("Security code, hidden");
  });
});

describe("the item editor", () => {
  it("names each Show press with its field, and each Hide press after it", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    screen = await drawEditor(store, ids.login!);
    expect(pressNames(screen.page)).toEqual(["Show Password", `Show ${TOTP_LABEL}`, "Show Notes"]);
    await openAskGrace(store);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await settle();
    expect(pressNames(screen.page)).toEqual(["Hide Password", `Hide ${TOTP_LABEL}`, "Hide Notes"]);
    await screen.unmount();
    screen = await drawEditor(store, ids.card!);
    expect(pressNames(screen.page)).toEqual(["Show Card number", "Show Security code"]);
    for (const b of buttonsNamed(screen.page, "Show")) await click(b);
    await settle();
    expect(pressNames(screen.page)).toEqual(["Hide Card number", "Hide Security code"]);
  });

  it("reads typed notes, hidden again, as Notes and hidden, never their dots", async () => {
    const { store, ids } = await storeWith({ note: NOTE });
    screen = await drawEditor(store, ids.note!);
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await settle();
    await type(screen.page.querySelector('textarea[aria-label="Notes"]') as unknown as HTMLInputElement, "a new plan");
    await click(buttonsNamed(screen.page, "Hide")[0]!);
    await settle();
    const said = readOut(rowOf(screen.page, "Notes"));
    expect(said[0]).toBe("Notes, hidden");
    expect(said.join(" ").includes(BULLET)).toBe(false);
  });
});

describe("every Show and Hide press of the web", () => {
  it("is named by the two approved lines, with no older spoken name left", () => {
    for (const file of ["./Vault.tsx", "./AskAgain.tsx"]) {
      const src = readFileSync(fileURLToPath(new URL(file, import.meta.url)), "utf8");
      expect(src, file).not.toMatch(/"(Show|Hide) (value|password)"/);
    }
    const vault = readFileSync(fileURLToPath(new URL("./Vault.tsx", import.meta.url)), "utf8");
    const presses = vault.split("\n").filter((l) => /<button\b/.test(l) && /(>Show<\/button>|>Hide<\/button>|"Hide" : "Show"\}<\/button>)/.test(l));
    expect(presses.length).toBe(9);
    for (const p of presses) expect(p).toMatch(/aria-label=\{pressName\(/);
    const ask = readFileSync(fileURLToPath(new URL("./AskAgain.tsx", import.meta.url)), "utf8");
    expect(ask).toMatch(/aria-label=\{fill\(visible \? HIDE_FIELD_NAMED : SHOW_FIELD_NAMED, ASK_PASSWORD_FIELD\)\}/);
  });
});
