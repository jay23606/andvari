// The item detail drawn from the store's closed form: a hidden value enters the page only when Show or Copy is
// pressed; every hidden value shows the same eight bullets as text in the value's font; a card number shows its last
// four; and the field keeps its element and width class when Show turns into Hide.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { type ItemWire, VaultStore } from "../vault/store";
import { answerShowAsk } from "./askanswer.testkit";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { Detail } from "./Vault";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_SHORT = "pw-d1";
const PW_LONG = "correct-horse-battery-staple-9";
const NOTE_D = "door 8812";
const NUMBER_D = "4242424242424242";
const CODE_D = "737";
const MASK = "•".repeat(8);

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
    inviteToken: "dtl-t1",
    email: "detail@example.com",
    displayName: "detail",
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

const SHORT: ItemDoc = { type: "login", name: "Short", notes: NOTE_D, login: { username: "robin", password: PW_SHORT } };
const LONG: ItemDoc = { type: "login", name: "Long", login: { username: "robin", password: PW_LONG } };
const CARD: ItemDoc = { type: "card", name: "Visa", card: { cardholderName: "R Hood", number: NUMBER_D, expMonth: "04", expYear: "2031", securityCode: CODE_D } };

const noop = (): void => {};
function drawItem(store: VaultStore, itemId: string): Promise<Drawn> {
  const item = store.get(itemId)!;
  return draw(createElement(Detail, { item, client: {} as ApiClient, store, policy: null, readOnly: true, copyOut: false, moveTargets: [], onUsed: noop, onEdit: noop, onDelete: async () => {}, onMoved: noop, onBack: noop }));
}
const fieldNamed = (page: ParentNode, label: string): HTMLInputElement => page.querySelector(`input[aria-label="${label}"]`) as HTMLInputElement;

const copied: string[] = [];
let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
  copied.length = 0;
  Object.defineProperty(globalThis.navigator, "clipboard", { configurable: true, value: { writeText: async (t: string) => { copied.push(t); } } });
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("the item detail drawn from the closed form", () => {
  it("after selecting an item, no hidden value is in the page and nothing is opened until Show", async () => {
    const { store, ids } = await storeWith({ short: SHORT, card: CARD });
    const opened = vi.spyOn(store, "openItem");
    for (const id of [ids.short!, ids.card!]) {
      screen = await drawItem(store, id);
      const page = screen.page.outerHTML + [...screen.page.querySelectorAll("input, textarea")].map((e) => (e as HTMLInputElement).value).join("|");
      for (const v of [PW_SHORT, NOTE_D, NUMBER_D, CODE_D, "4242 4242"]) expect(page).not.toContain(v);
      await screen.unmount();
      screen = null;
    }
    expect(opened).not.toHaveBeenCalled();
  });

  it("Show and Copy give the right value, opened only at the press", async () => {
    const { store, ids } = await storeWith({ short: SHORT, card: CARD });
    const opened = vi.spyOn(store, "openItem");
    screen = await drawItem(store, ids.short!);
    await click(buttonsNamed(screen.page, "Show")[0]!);
    await answerShowAsk(screen.page);
    await settle();
    expect(opened).not.toHaveBeenCalled();
    expect(fieldNamed(screen.page, "Password").value).toBe(PW_SHORT);
    await click(buttonsNamed(screen.page, "Copy").at(-1)!);
    await settle();
    expect(copied).toEqual([PW_SHORT]);
    await screen.unmount();
    screen = await drawItem(store, ids.card!);
    const [showNumber, showCode] = buttonsNamed(screen.page, "Show");
    await click(showNumber!);
    await click(showCode!);
    await settle();
    expect(fieldNamed(screen.page, "Card number").value).toBe("4242 4242 4242 4242");
    expect(fieldNamed(screen.page, "Security code").value).toBe(CODE_D);
  });

  it("the notes are hidden until Show", async () => {
    const { store, ids } = await storeWith({ short: SHORT });
    screen = await drawItem(store, ids.short!);
    expect(screen.page.textContent).not.toContain(NOTE_D);
    const shows = buttonsNamed(screen.page, "Show");
    await click(shows.at(-1)!);
    await answerShowAsk(screen.page);
    await settle();
    expect((screen.page.querySelector("textarea") as HTMLTextAreaElement).value).toBe(NOTE_D);
  });

  it("the notes keep their element and, for a value of one line, their height at Show", async () => {
    const { store, ids } = await storeWith({ short: SHORT });
    screen = await drawItem(store, ids.short!);
    const before = screen.page.querySelector('[aria-label="Notes"]') as HTMLTextAreaElement;
    expect(before.tagName).toBe("TEXTAREA");
    expect(before.value).toBe(MASK);
    const rows = before.rows;
    await click(buttonsNamed(screen.page, "Show").at(-1)!);
    await answerShowAsk(screen.page);
    const after = screen.page.querySelector('[aria-label="Notes"]') as HTMLTextAreaElement;
    expect(after).toBe(before);
    expect(after.value).toBe(NOTE_D);
    expect(after.rows).toBe(rows);
  });

  it("every hidden value shows eight bullets as text, whatever its length; the card number shows its last four", async () => {
    const { store, ids } = await storeWith({ short: SHORT, long: LONG, card: CARD });
    for (const id of [ids.short!, ids.long!]) {
      screen = await drawItem(store, id);
      const f = fieldNamed(screen.page, "Password");
      expect(f.type).toBe("text");
      expect(f.value).toBe(MASK);
      expect(f.classList.contains("mono")).toBe(true);
      await screen.unmount();
      screen = null;
    }
    screen = await drawItem(store, ids.card!);
    expect(fieldNamed(screen.page, "Security code").value).toBe(MASK);
    expect(fieldNamed(screen.page, "Security code").type).toBe("text");
    expect(fieldNamed(screen.page, "Card number").value).toBe("••4242");
  });

  it("Show keeps the field's element and size class, and the Show and Hide button has one fixed width", async () => {
    const { store, ids } = await storeWith({ long: LONG });
    screen = await drawItem(store, ids.long!);
    const before = fieldNamed(screen.page, "Password");
    const shape = (e: HTMLInputElement) => [e.tagName, e.type, e.className, e.getAttribute("style"), e.size].join("|");
    const was = shape(before);
    const button = buttonNamed(screen.page, "Show");
    expect(button.classList.contains("reveal")).toBe(true);
    await click(button);
    await answerShowAsk(screen.page);
    await settle();
    const after = fieldNamed(screen.page, "Password");
    expect(after).toBe(before);
    expect(shape(after)).toBe(was);
    expect(buttonNamed(screen.page, "Hide").classList.contains("reveal")).toBe(true);
    const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
    expect(css).toMatch(/\.reveal\s*\{[^}]*flex:\s*none[^}]*width:/);
  });

  it("the vault screen draws the detail from the closed form, not by opening the selected item", () => {
    const source = readFileSync(fileURLToPath(new URL("./Vault.tsx", import.meta.url)), "utf8");
    expect(source).not.toMatch(/store\.openItem\(selected\)/);
    expect(source).toMatch(/const current = selected \? store\.get\(selected\) : null;/);
  });
});
