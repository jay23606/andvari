import { beforeAll, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { fingerprint } from "../crypto/escrow";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { KEPT_MARK, cardLastFour, keptFields } from "./itemclosed";
import { type ItemWire, VaultStore } from "./store";
import { signedEnroll } from "../testing/signedaccount.testkit";

/**
 * The editor of an item opens with its hidden fields closed: the store hands it the item without the values of its
 * password, one-time code key, notes, card number and security code, and says which of them are kept. A save that
 * leaves a kept field untouched takes it from the item's sealed envelope inside the store, so a title-only edit never
 * hands a hidden value to the screen.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_K = "pw-k1";
const TOTP_K = "JBSWY3DPEHPK3PXP";
const NOTE_K = "gate code 5150";
const NUMBER_K = "4242424242424242";
const CODE_K = "737";
const OLD_K = "pw-old7";
const UNKNOWN_KEY = "laterField";
const UNKNOWN_K = "lf-v9q";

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

async function storeWith(docs: Record<string, ItemDoc>): Promise<{ store: VaultStore; ids: Record<string, string>; vaultId: string }> {
  const recovery = boxKeypairFromSeed(randomBytes(32));
  const { account } = await signedEnroll({
    inviteToken: "kpt-t1",
    email: "kept@example.com",
    displayName: "kept",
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
  return { store, ids, vaultId };
}

const LOGIN: ItemDoc = { type: "login", name: "Mail", notes: NOTE_K, login: { username: "robin", password: PW_K, totp: TOTP_K, uris: ["https://mail.example.com"] } };
const CARD: ItemDoc = { type: "card", name: "Visa", card: { cardholderName: "R Hood", number: NUMBER_K, expMonth: "04", expYear: "2031", securityCode: CODE_K, postalCode: "N1 9GU", brand: "visa" } };
const HIDDEN = [PW_K, TOTP_K, NOTE_K, NUMBER_K, CODE_K];

describe("an edit with the hidden fields closed", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the editor's copy holds no hidden value, names the kept fields, and keeps every other field", async () => {
    const { store, ids } = await storeWith({ login: LOGIN, card: CARD });
    const login = store.editItem(ids.login!)!.doc;
    const card = store.editItem(ids.card!)!.doc;
    const text = JSON.stringify([login, card]);
    for (const v of HIDDEN) expect(text).not.toContain(v);
    expect(keptFields(login)).toEqual(["password", "totp", "notes"]);
    expect(keptFields(card)).toEqual(["cardNumber", "cardCode"]);
    expect(login.login?.username).toBe("robin");
    expect(login.login?.uris).toEqual(["https://mail.example.com"]);
    expect(card.card).toMatchObject({ cardholderName: "R Hood", expMonth: "04", expYear: "2031", postalCode: "N1 9GU" });
  });

  it("a title-only edit saves without opening a hidden field to the screen, and the item keeps every one", async () => {
    const { store, ids, vaultId } = await storeWith({ login: LOGIN, card: CARD });
    const opened = vi.spyOn(store, "openItem");
    for (const k of ["login", "card"] as const) {
      const doc = store.editItem(ids[k]!)!.doc;
      await store.save(ids[k]!, { ...doc, name: `${doc.name} 2` }, [], undefined, vaultId);
    }
    expect(opened).not.toHaveBeenCalled();
    opened.mockRestore();
    const login = store.openItem(ids.login!)!.doc;
    expect(login.name).toBe("Mail 2");
    expect(login.login).toMatchObject({ username: "robin", password: PW_K, totp: TOTP_K });
    expect(login.notes).toBe(NOTE_K);
    expect(KEPT_MARK in login).toBe(false);
    const card = store.openItem(ids.card!)!.doc;
    expect(card.name).toBe("Visa 2");
    expect(card.card).toMatchObject({ number: NUMBER_K, securityCode: CODE_K, brand: "visa", cardholderName: "R Hood" });
    expect(KEPT_MARK in card).toBe(false);
  });

  it("a typed value replaces a kept field, and a field taken off the kept list and left empty is cleared", async () => {
    const { store, ids, vaultId } = await storeWith({ login: LOGIN });
    const doc = store.editItem(ids.login!)!.doc;
    const edited = { ...doc, login: { ...doc.login, password: "pw-new" }, [KEPT_MARK]: ["password", "notes"] } as ItemDoc;
    await store.save(ids.login!, edited, [], undefined, vaultId);
    const after = store.openItem(ids.login!)!.doc;
    expect(after.login?.password).toBe("pw-new");
    expect(after.login?.totp).toBeUndefined();
    expect(after.notes).toBe(NOTE_K);
  });

  it("the card number's last four stay a fact of the closed form", async () => {
    const { store, ids } = await storeWith({ card: CARD });
    const closed = store.get(ids.card!)!.doc;
    expect(JSON.stringify(closed)).not.toContain(NUMBER_K);
    expect(cardLastFour(closed)).toBe("4242");
  });

  it("the editor's copy holds no old password and no field this client does not know; a save keeps both as they were", async () => {
    const history = [{ password: OLD_K, retiredAt: 1700000000000 }];
    const doc = {
      ...LOGIN,
      [UNKNOWN_KEY]: { kept: UNKNOWN_K, n: [1, 2] },
      login: { ...LOGIN.login, passwordHistory: history, [UNKNOWN_KEY]: UNKNOWN_K },
      check: { at: 5, result: "ok", [UNKNOWN_KEY]: UNKNOWN_K },
    } as unknown as ItemDoc;
    const card = { ...CARD, card: { ...CARD.card, [UNKNOWN_KEY]: UNKNOWN_K } } as unknown as ItemDoc;
    const { store, ids, vaultId } = await storeWith({ login: doc, card });
    for (const k of ["login", "card"] as const) {
      const form = store.editItem(ids[k]!)!.doc;
      const text = JSON.stringify(form);
      expect(text.includes(OLD_K), `${k}: old password`).toBe(false);
      expect(text.includes(UNKNOWN_K), `${k}: unknown field`).toBe(false);
      expect(text.includes(UNKNOWN_KEY), `${k}: unknown key`).toBe(false);
      await store.save(ids[k]!, { ...form, name: `${form.name} 2` }, [], undefined, vaultId);
    }
    const after = store.openItem(ids.login!)!.doc as unknown as Record<string, unknown> & { login: Record<string, unknown>; check: Record<string, unknown> };
    const before = doc as unknown as Record<string, unknown> & { login: Record<string, unknown>; check: Record<string, unknown> };
    expect(after.name).toBe("Mail 2");
    expect(JSON.stringify(after.login.passwordHistory)).toBe(JSON.stringify(history));
    expect(JSON.stringify(after[UNKNOWN_KEY])).toBe(JSON.stringify(before[UNKNOWN_KEY]));
    expect(after.login[UNKNOWN_KEY]).toBe(UNKNOWN_K);
    expect(after.check[UNKNOWN_KEY]).toBe(UNKNOWN_K);
    expect(after.login.password).toBe(PW_K);
    const cardAfter = store.openItem(ids.card!)!.doc as unknown as { card: Record<string, unknown> };
    expect(cardAfter.card[UNKNOWN_KEY]).toBe(UNKNOWN_K);
    expect(cardAfter.card.number).toBe(NUMBER_K);
  });
});
