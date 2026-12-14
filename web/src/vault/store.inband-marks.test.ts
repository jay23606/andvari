import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { fingerprint } from "../crypto/escrow";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { KEPT_MARK, cardLastFour, hasCardCode, hasNotes, hasPassword, hasTotp, isClosedDoc, keptFields } from "./itemclosed";
import { type ItemWire, VaultStore } from "./store";
import { signedEnroll } from "../testing/signedaccount.testkit";

/**
 * Whether an item is held closed, and which hidden fields an edit keeps, is decided by the store itself, never by a key
 * inside the item's document: any member of a shared vault can seal a document carrying any key. An item sealed with
 * the text of either mark in its document is closed like every other, its facts are its own, it opens, and it can be
 * edited and sealed again; a field cleared on purpose stays cleared.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_M = "pw-m1";
const TOTP_M = "JBSWY3DPEHPK3PXP";
const NOTE_M = "porch 6040";
const NUMBER_M = "4242424242424242";
const CODE_M = "737";
const CLOSED_TEXT = "andvari.closed";
const KEPT_TEXT = "andvari.kept";
const PLANTED_FACTS = { hasPassword: false, hasTotp: false, hasNotes: false, hasNumber: true, hasExpiry: false, hasSecurityCode: false, hasHolder: false, last4: "0000", brand: "amex" };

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

/** A store whose items were sealed by another writer of the vault, as their documents say, byte for byte. */
async function storeWith(docs: Record<string, unknown>): Promise<{ store: VaultStore; ids: Record<string, string>; vaultId: string }> {
  const recovery = boxKeypairFromSeed(randomBytes(32));
  const { account } = await signedEnroll({
    inviteToken: "mrk-t1",
    email: "marks@example.com",
    displayName: "marks",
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
    const up = account.encryptItem(vaultId, itemId, doc as ItemDoc);
    items.push({ itemId, vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  }
  const api = new FakeApi();
  api.queue.push({ rev: 2, full: true, vaults: [], grants: [], items, removedGrants: [] });
  const store = new VaultStore(api as unknown as ApiClient, account, undefined, undefined, api as unknown as ItemWire);
  await store.sync();
  return { store, ids, vaultId };
}

const CLOSED_LOGIN = { type: "login", name: "Planted", notes: NOTE_M, [CLOSED_TEXT]: PLANTED_FACTS, login: { username: "mal", password: PW_M, totp: TOTP_M } };
const CLOSED_CARD = { type: "card", name: "Planted card", [CLOSED_TEXT]: PLANTED_FACTS, card: { number: NUMBER_M, securityCode: CODE_M } };
const KEPT_LOGIN = { type: "login", name: "Kept", notes: NOTE_M, [KEPT_TEXT]: ["password", "totp", "notes"], login: { username: "mal", password: PW_M, totp: TOTP_M } };

describe("the marks of the closed form and of an edit are not read from an item's document", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("an item sealed with the closed form's mark in its document is held closed, with its own facts", async () => {
    const { store, ids } = await storeWith({ login: CLOSED_LOGIN, card: CLOSED_CARD });
    const login = store.get(ids.login!)!.doc;
    const card = store.get(ids.card!)!.doc;
    expect(isClosedDoc(login)).toBe(true);
    expect(isClosedDoc(card)).toBe(true);
    const text = JSON.stringify([login, card]);
    for (const v of [PW_M, TOTP_M, NOTE_M, NUMBER_M, CLOSED_TEXT]) expect(text.includes(v), v).toBe(false);
    expect([hasPassword(login), hasTotp(login), hasNotes(login)]).toEqual([true, true, true]);
    expect(cardLastFour(card)).toBe("4242");
    expect(hasCardCode(card)).toBe(true);
  });

  it("such an item opens whole without the mark, and can be edited and sealed again", async () => {
    const { store, ids, vaultId } = await storeWith({ login: CLOSED_LOGIN });
    const opened = store.openItem(ids.login!)!.doc;
    expect(opened.login?.password).toBe(PW_M);
    expect(CLOSED_TEXT in opened).toBe(false);
    const form = store.editItem(ids.login!)!.doc;
    expect(keptFields(form)).toEqual(["password", "totp", "notes"]);
    await store.save(ids.login!, { ...form, name: "Planted 2" }, [], undefined, vaultId);
    const after = store.openItem(ids.login!)!.doc;
    expect(after.name).toBe("Planted 2");
    expect(after.login).toMatchObject({ username: "mal", password: PW_M, totp: TOTP_M });
    expect(after.notes).toBe(NOTE_M);
    expect(isClosedDoc(store.get(ids.login!)!.doc)).toBe(true);
  });

  it("an item sealed with an edit's kept list in its document: a field cleared on purpose stays cleared", async () => {
    const { store, ids, vaultId } = await storeWith({ whole: KEPT_LOGIN, form: KEPT_LOGIN });
    // Cleared in the opened whole document, the way a save of an opened item clears a field.
    const opened = store.openItem(ids.whole!)!.doc;
    expect(KEPT_TEXT in opened).toBe(false);
    await store.save(ids.whole!, { ...opened, notes: "", login: { ...opened.login, password: "" } }, [], undefined, vaultId);
    const whole = store.openItem(ids.whole!)!.doc;
    expect(whole.login?.password ?? "").toBe("");
    expect(whole.notes ?? "").toBe("");
    expect(whole.login?.totp).toBe(TOTP_M);
    // Cleared in the editor's copy: the field is taken off the kept list and left empty.
    const form = store.editItem(ids.form!)!.doc;
    const cleared = { ...form, login: { ...form.login, totp: "" }, [KEPT_MARK]: keptFields(form).filter((f) => f !== "totp") } as ItemDoc;
    await store.save(ids.form!, cleared, [], undefined, vaultId);
    const edited = store.openItem(ids.form!)!.doc;
    expect(edited.login?.totp ?? "").toBe("");
    expect(edited.login?.password).toBe(PW_M);
    expect(edited.notes).toBe(NOTE_M);
  });
});
