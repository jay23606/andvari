// The item editor's one-time code field, in plain words: its label, the name a screen reader gives the field, and its
// Show and Hide presses all use the same setup key line, and a key the app can't read is refused with the plain line that
// says nothing was saved and what to paste instead.
import { act, createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { fingerprint } from "../crypto/escrow";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { signedEnroll } from "../testing/signedaccount.testkit";
import { type ItemWire, VaultStore } from "../vault/store";
import { buttonsNamed, click, closePage, draw, type Drawn, openPage, settle, type } from "./dom.testkit";
import { Editor } from "./Vault";

const SETUP_KEY_LABEL = "One-time code setup key (otpauth:// link or text)";
const UNREADABLE_KEY_REFUSAL = "andvari can't read this setup key, so the item wasn't saved. Paste the otpauth:// link or the key exactly as the site gave it.";

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };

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
  const recovery = boxKeypairFromSeed(randomBytes(32));
  const { account } = await signedEnroll({
    inviteToken: "tsk-t1",
    email: "setupkey@example.com",
    displayName: "setupkey",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryFingerprint: await fingerprint(recovery.publicKey),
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

const WITH_CODE: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: "pw-k1", totp: "JBSWY3DPEHPK3PXP" } };
const WITHOUT_CODE: ItemDoc = { type: "login", name: "Shop", login: { username: "robin", password: "pw-k2" } };

const noop = (): void => {};
const saved: ItemDoc[] = [];
function drawEditor(store: VaultStore, itemId: string): Promise<Drawn> {
  const e = store.editItem(itemId)!;
  const onSave = async (d: ItemDoc) => {
    saved.push(d);
  };
  return draw(createElement(Editor, { initial: e.doc, policy: null, ownsTarget: () => true, onSave, onCancel: noop, store, itemId }));
}
/** The label drawn for [field], found through the label's for attribute. */
function labelOf(page: ParentNode, field: Element): string {
  const label = page.querySelector(`label[for="${field.id}"]`);
  if (field.id === "" || label === null) throw new Error("the field has no label pointing at it");
  return label.textContent ?? "";
}
/** The one-time code field: the input whose label is the setup key line. */
function codeField(page: ParentNode): HTMLInputElement {
  const label = [...page.querySelectorAll("label")].find((l) => l.textContent === SETUP_KEY_LABEL);
  if (label === undefined) throw new Error("no label reads the setup key line");
  const field = page.querySelector(`[id="${label.htmlFor}"]`);
  if (field === null) throw new Error("the setup key label points at nothing");
  return field as HTMLInputElement;
}
async function submit(page: HTMLElement): Promise<void> {
  const form = page.querySelector("form")!;
  await act(async () => {
    form.dispatchEvent(new (form.ownerDocument.defaultView as unknown as { Event: typeof Event }).Event("submit", { bubbles: true, cancelable: true }));
  });
  await settle();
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

describe("the one-time code field in the item editor", () => {
  it("is labelled and named by the setup key line, and its Show and Hide presses carry the same line", async () => {
    const { store, ids } = await storeWith({ code: WITH_CODE });
    screen = await drawEditor(store, ids.code!);
    const field = codeField(screen.page);
    expect(labelOf(screen.page, field)).toBe(SETUP_KEY_LABEL);
    expect(field.getAttribute("aria-label")).toBe(SETUP_KEY_LABEL);
    const press = field.closest(".secret-row")!.querySelector("button")!;
    expect(press.textContent).toBe("Show");
    expect(press.getAttribute("aria-label")).toBe(`Show ${SETUP_KEY_LABEL}`);
    await click(press);
    expect(press.textContent).toBe("Hide");
    expect(press.getAttribute("aria-label")).toBe(`Hide ${SETUP_KEY_LABEL}`);
    expect(buttonsNamed(screen.page, "Hide").map((b) => b.getAttribute("aria-label"))).toContain(`Hide ${SETUP_KEY_LABEL}`);
  });

  it("refuses a key it can't read with the plain line, and nothing is saved", async () => {
    const { store, ids } = await storeWith({ shop: WITHOUT_CODE });
    screen = await drawEditor(store, ids.shop!);
    const field = codeField(screen.page);
    expect(labelOf(screen.page, field)).toBe(SETUP_KEY_LABEL);
    await type(field, "abc!def");
    await submit(screen.page);
    const alert = screen.page.querySelector('.msg.err[role="alert"]');
    expect(alert?.textContent).toBe(UNREADABLE_KEY_REFUSAL);
    expect(saved).toEqual([]);
  });
});
