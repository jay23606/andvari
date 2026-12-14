import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireItem } from "../api/types";
import { fingerprint } from "../crypto/escrow";
import type { KdfParams } from "../crypto/keys";
import { boxKeypairFromSeed, randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { boundVault } from "../vault/itemhome";
import { type ItemWire, VaultStore } from "../vault/store";
import { SNOOZE_MS, passwordForCopy, planCheck, planUnsnooze, saveCheckPlan } from "./staleness";
import { signedEnroll } from "../testing/signedaccount.testkit";

/**
 * A verdict, a snooze and an unsnooze are planned from the list, which holds every item closed, and saved through a
 * real store: the saved document is the item opened whole, so the save is not refused and the password stays. The run's
 * copy of the password is opened through the store's opening point.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_S = "pw-s1";
const NOW = 1_800_000_000_000;
const owner = () => "owner";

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
    inviteToken: "stl-t1",
    email: "staleness@example.com",
    displayName: "staleness",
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

const MAIL: ItemDoc = { type: "login", name: "Mail", notes: "a note", login: { username: "robin", password: PW_S, uris: ["https://mail.example.com"] } };
const BARE: ItemDoc = { type: "login", name: "Bare", login: { username: "robin", uris: ["https://bare.example.com"] } };

describe("staleness saves through a real store", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("a verdict planned from the closed list saves, and the item keeps its password and note", async () => {
    const { store, ids } = await storeWith({ mail: MAIL });
    const items = store.list();
    const plan = planCheck(items, ids.mail!, "ok", NOW, owner);
    await saveCheckPlan(store, plan.write!, boundVault(items, ids.mail!));
    expect(store.get(ids.mail!)!.doc.check).toEqual({ at: NOW, result: "ok", okAt: NOW });
    const opened = store.openItem(ids.mail!)!.doc;
    expect(opened.login?.password).toBe(PW_S);
    expect(opened.notes).toBe("a note");
    expect(opened.check).toEqual({ at: NOW, result: "ok", okAt: NOW });
  });

  it("a snooze and then an unsnooze save, and the item keeps its password", async () => {
    const { store, ids } = await storeWith({ mail: MAIL });
    const snooze = planCheck(store.list(), ids.mail!, "ok", NOW, owner, SNOOZE_MS);
    await saveCheckPlan(store, snooze.write!, boundVault(store.list(), ids.mail!));
    expect(store.get(ids.mail!)!.doc.check?.until).toBe(NOW + SNOOZE_MS);
    const unsnooze = planUnsnooze(store.list(), ids.mail!, owner);
    await saveCheckPlan(store, unsnooze.write!, boundVault(store.list(), ids.mail!));
    expect(store.get(ids.mail!)!.doc.check).toEqual({ at: NOW, result: "ok", okAt: NOW });
    expect(store.openItem(ids.mail!)!.doc.login?.password).toBe(PW_S);
  });

  it("an unsnooze keeps the check's fields this client does not know", async () => {
    const check = { at: NOW, result: "bad", until: NOW + SNOOZE_MS, laterField: "lf-c3" } as unknown as ItemDoc["check"];
    const { store, ids } = await storeWith({ mail: { ...MAIL, check } });
    const unsnooze = planUnsnooze(store.list(), ids.mail!, owner);
    await saveCheckPlan(store, unsnooze.write!, boundVault(store.list(), ids.mail!));
    expect(store.openItem(ids.mail!)!.doc.check).toEqual({ at: NOW, result: "bad", laterField: "lf-c3" });
    expect(store.openItem(ids.mail!)!.doc.login?.password).toBe(PW_S);
  });

  it("the run's password copy is opened through the opening point; a login with none gives none", async () => {
    const { store, ids } = await storeWith({ mail: MAIL, bare: BARE });
    expect(store.get(ids.mail!)!.doc.login?.password).toBeUndefined();
    expect(passwordForCopy(store, ids.mail!)).toBe(PW_S);
    expect(passwordForCopy(store, ids.bare!)).toBeNull();
  });
});
