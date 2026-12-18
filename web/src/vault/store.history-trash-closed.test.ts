import { beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { DeletedItemsResponse, ItemDoc, ItemVersion, ItemVersionsResponse, Mutation, PushResponse, SyncResponse } from "../api/types";
import type { KdfParams } from "../crypto/keys";
import { initSodium } from "../crypto/sodium";
import { isClosedDoc } from "./itemclosed";
import { openAskGrace } from "./askanswer.testkit";
import { type ItemWire, VaultStore } from "./store";
import { signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * An item's history and the trash hold each version and each deleted item in its closed form while they are open; one
 * version, or one deleted item, is opened whole only through its own opening call, from the version as served.
 */

const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const PW_OLD = "pw-h1";
const PW_GONE = "pw-t1";
const NOTE_GONE = "a trashed note";

class FakeWire {
  versions = new Map<string, ItemVersion[]>();
  deleted: DeletedItemsResponse = { items: [] };
  restored: { itemId: string; blob: string; formatVersion: number }[] = [];
  rev = 1;
  async sync(): Promise<SyncResponse> {
    return { rev: this.rev, full: false, vaults: [], grants: [], items: [], removedGrants: [] };
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    return { rev: ++this.rev, results: mutations.map((m) => ({ mutationId: m.mutationId, status: "applied" as const, newItemRev: 2 })) };
  }
  async itemVersions(itemId: string): Promise<ItemVersionsResponse> {
    return { itemId, versions: this.versions.get(itemId) ?? [] };
  }
  async deletedItems(): Promise<DeletedItemsResponse> {
    return this.deleted;
  }
  async restoreItem(itemId: string, body: { formatVersion: number; attachmentIds: string[]; blob: string }): Promise<{ rev: number }> {
    this.restored.push({ itemId, blob: body.blob, formatVersion: body.formatVersion });
    return { rev: ++this.rev };
  }
}

async function setUp() {
  const recovery = await testOperatorKey();
  const { account } = await signedEnroll({
    inviteToken: "hst-t1",
    email: "history@example.com",
    displayName: "history",
    password: "pw-enrl",
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  const vaultId = account.personalVaultId;
  const wire = new FakeWire();
  const live = account.newItemId();
  const old: ItemDoc = { type: "login", name: "Mail", notes: "older note", login: { username: "robin", password: PW_OLD, uris: ["https://mail.example.com"] } };
  const older: ItemDoc = { type: "login", name: "Mail", login: { username: "robin", password: "pw-h0", uris: ["https://mail.example.com"] } };
  const v2 = account.encryptItem(vaultId, live, old);
  const v1 = account.encryptItem(vaultId, live, older);
  wire.versions.set(live, [
    { rev: 2, archivedAt: 20, formatVersion: v2.formatVersion, blob: v2.blob },
    { rev: 1, archivedAt: 10, formatVersion: v1.formatVersion, blob: v1.blob },
  ]);
  const gone = account.newItemId();
  const goneDoc: ItemDoc = { type: "login", name: "Shop", notes: NOTE_GONE, login: { username: "robin", password: PW_GONE, uris: ["https://shop.example.com"] } };
  const g = account.encryptItem(vaultId, gone, goneDoc);
  wire.versions.set(gone, [{ rev: 3, archivedAt: 30, formatVersion: g.formatVersion, blob: g.blob }]);
  wire.deleted = { items: [{ itemId: gone, vaultId, deletedAt: 40 }] };
  const store = new VaultStore(wire as unknown as ApiClient, account, undefined, undefined, wire as unknown as ItemWire);
  await store.sync();
  return { store, account, wire, vaultId, live, gone };
}

describe("history and trash stay closed while they are open", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("the history lists closed versions; one version opens whole only through its own call", async () => {
    const { store, vaultId, live } = await setUp();
    const versions = await store.itemVersions(live, vaultId);
    expect(versions.map((v) => v.rev)).toEqual([2, 1]);
    for (const v of versions) expect(isClosedDoc(v.doc)).toBe(true);
    const shown = JSON.stringify(versions);
    for (const hidden of [PW_OLD, "pw-h0", "older note"]) expect(shown.includes(hidden), hidden).toBe(false);
    await openAskGrace(store);
    const opened = store.openItemVersion(live, vaultId, 2)!;
    expect(opened.login?.password).toBe(PW_OLD);
    expect(opened.notes).toBe("older note");
    expect(store.openItemVersion(live, vaultId, 1)!.login?.password).toBe("pw-h0");
    expect(store.openItemVersion(live, vaultId, 9)).toBeUndefined();
    expect(store.openItemVersion(live, "another-vault", 2)).toBeUndefined();
  });

  it("the trash lists closed items; a restore opens the deleted item whole for that one write", async () => {
    const { store, account, wire, vaultId, gone } = await setUp();
    const rows = await store.deletedItems();
    expect(rows.map((r) => r.doc?.name)).toEqual(["Shop"]);
    expect(isClosedDoc(rows[0]!.doc!)).toBe(true);
    const shown = JSON.stringify(rows);
    for (const hidden of [PW_GONE, NOTE_GONE]) expect(shown.includes(hidden), hidden).toBe(false);
    await openAskGrace(store);
    const whole = store.deletedItemDoc(gone, vaultId)!;
    expect(whole.login?.password).toBe(PW_GONE);
    await store.restoreDeleted(gone, vaultId, whole);
    const sent = wire.restored[0]!;
    const back = account.decryptItemVersion(vaultId, gone, { rev: 4, archivedAt: 50, formatVersion: sent.formatVersion, blob: sent.blob });
    expect(back.login?.password).toBe(PW_GONE);
    expect(back.notes).toBe(NOTE_GONE);
  });

  it("a lock drops what history and trash kept to open from", async () => {
    const { store, vaultId, live, gone } = await setUp();
    await store.itemVersions(live, vaultId);
    await store.deletedItems();
    store.close();
    expect(store.openItemVersion(live, vaultId, 2)).toBeUndefined();
    expect(store.deletedItemDoc(gone, vaultId)).toBeNull();
  });
});
