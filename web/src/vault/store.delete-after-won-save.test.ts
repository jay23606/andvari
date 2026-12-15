import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, type ApiClient } from "../api/client";
import type { AccountKeys, ItemDoc, Mutation, PushResponse, SyncResponse, WireGrant, WireItem, WireVault } from "../api/types";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { FakeSharedLogs } from "./fakesharedlogs.testkit";
import { NullCache, type VaultCache, openVaultCache } from "./idbcache";
import { type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * A delete after an online save that met another device's newer change and won it (the server keeps the save and hands
 * back the value it displaced, which becomes a conflict copy), when the reconcile pull failed. The save's change is the
 * item's now, at the revision the server's answer carries. As core does (takenAtOnce takes a conflicting put too), that
 * revision is the item's known revision at once: a delete made before the next pull goes from it, not from the guess
 * (the old revision plus one), which the server would answer as "edit beats delete" and keep the deleted item.
 *
 * Real Account crypto, and a fake server that grades puts and deletes the way the real one does: a global revision, a
 * put whose base is below the item's revision is a conflict that keeps the put and returns the displaced row, and a
 * delete whose base is below it is a conflict that keeps the item.
 */

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };

class FakeApi {
  queue: SyncResponse[] = [];
  pushes: Mutation[][] = [];
  answers: PushResponse["results"][number][] = [];
  rev = 1;
  /** Every pull fails with a server fault while set (the push still answers). */
  failPulls = false;
  private vaultRows = new Map<string, WireVault>();
  private grantRows = new Map<string, WireGrant>();
  itemRows = new Map<string, WireItem>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
  }

  async sync(since: number): Promise<SyncResponse> {
    if (this.failPulls) throw new ApiError(503, "unavailable", "transient");
    const canned = this.queue.shift();
    if (canned) {
      this.rev = Math.max(this.rev, canned.rev);
      for (const v of canned.vaults) FakeApi.newest(this.vaultRows, v.vaultId, v);
      for (const gr of canned.grants) FakeApi.newest(this.grantRows, gr.vaultId, gr);
      for (const i of canned.items) FakeApi.newest(this.itemRows, i.itemId, i);
      return { ...canned, items: canned.items.filter((i) => i.rev > since) };
    }
    return {
      rev: this.rev,
      full: since === 0,
      vaults: [...this.vaultRows.values()].filter((v) => v.rev > since),
      grants: [...this.grantRows.values()].filter((gr) => gr.rev > since),
      items: [...this.itemRows.values()].filter((i) => i.rev > since),
      removedGrants: [],
    };
  }

  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    this.pushes.push(mutations);
    const results = mutations.map((m) => this.apply(m));
    this.answers.push(...results);
    return { rev: this.rev, results };
  }

  private apply(m: Mutation): PushResponse["results"][number] {
    const existing = this.itemRows.get(m.itemId);
    const newRev = ++this.rev;
    if (m.op === "delete") {
      if (!existing || existing.deleted) return { mutationId: m.mutationId, status: "applied" as const };
      if (m.baseItemRev < existing.rev) return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: existing.rev, serverItem: existing };
      this.itemRows.set(m.itemId, { ...existing, rev: newRev, deleted: true, blob: null, attachmentIds: [] });
      return { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
    }
    const up = m.item!;
    const conflict = !!existing && (m.baseItemRev < existing.rev || existing.deleted);
    this.itemRows.set(m.itemId, {
      itemId: m.itemId,
      vaultId: m.vaultId,
      rev: newRev,
      createdAt: existing?.createdAt ?? 0,
      updatedAt: newRev,
      deleted: false,
      conflict,
      formatVersion: up.formatVersion,
      attachmentIds: up.attachmentIds,
      blob: up.blob,
    });
    return conflict
      ? { mutationId: m.mutationId, status: "conflict" as const, newItemRev: newRev, serverItem: existing }
      : { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
  }

  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }
}

interface Enrolled {
  account: Account;
  keys: AccountKeys;
  personalVault: WireVault;
  personalGrant: WireGrant;
}

async function enroll(email: string): Promise<Enrolled> {
  const recovery = await testOperatorKey();
  const { request, account } = await signedEnroll({
    inviteToken: "test-invite",
    email,
    displayName: email,
    password: `pw ${email}`,
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  return {
    account,
    keys: {
      kdfSalt: request.kdfSalt,
      kdfParams: request.kdfParams,
      wrappedUvk: request.wrappedUvk,
      encryptedIdentitySeed: request.encryptedIdentitySeed,
      identityPub: request.identityPub,
      escrowFingerprint: escrowOf(request).fingerprint,
      personalWrap: request.personalWrap,
    },
    personalVault: { vaultId: request.personalVault.vaultId, type: "personal", rev: 1, metaBlob: request.personalVault.metaBlob, createdAt: 0 },
    personalGrant: { vaultId: request.personalVault.vaultId, userId: request.userId, role: "owner", wrappedVk: request.personalVault.wrappedVk, rev: 1 },
  };
}

/** The owner's shared vault with one item at revision 4; its log lists the member as a writer. The member's page has
 *  pulled it once. */
async function seeded(road: "the offline copy" | "no offline copy") {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
  const vault: WireVault = { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 };
  const grant: WireGrant = { vaultId, userId: member.account.userId, role: "writer", wrappedVk: "", rev: 3 };
  const item: WireItem = {
    itemId,
    vaultId,
    rev: 4,
    createdAt: 0,
    updatedAt: 0,
    deleted: false,
    conflict: false,
    formatVersion: 1,
    attachmentIds: [],
    blob: owner.account.encryptItem(vaultId, itemId, DOC).blob,
  };
  const api = new FakeApi();
  api.queue.push({ rev: 5, full: true, vaults: [vault, member.personalVault], grants: [grant, member.personalGrant], items: [item], removedGrants: [] });
  const cache: VaultCache = road === "the offline copy" ? await openVaultCache(member.account.userId) : new NullCache();
  const store = new VaultStore(api.asClient(), member.account, cache, undefined, api as unknown as ItemWire);
  new FakeSharedLogs(member.account).attachTo(store).share(vaultId, vk, "writer");
  await store.sync();
  return { owner, vaultId, itemId, item, api, cache, store };
}

describe("VaultStore: a delete after a save that won a conflict and whose reconcile pull failed", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  for (const road of ["the offline copy", "no offline copy"] as const) {
    it(`the item is gone on the server and on the page, and the other device's value stays as a copy (${road})`, async () => {
      const { owner, vaultId, itemId, item, api, cache, store } = await seeded(road);
      // Another device changed the item since the page's pull, and other changes moved the server's revision on.
      api.rev += 10;
      api.itemRows.set(itemId, { ...item, rev: api.rev, updatedAt: api.rev, blob: owner.account.encryptItem(vaultId, itemId, { ...DOC, name: "from another device" }).blob });
      api.failPulls = true;
      await store.save(itemId, { ...DOC, name: "edited online" }, [], undefined, vaultId);
      const put = api.pushes.flat().find((m) => m.itemId === itemId && m.op === "put")!;
      expect(api.answers.find((r) => r.mutationId === put.mutationId)?.status, "the save met the other change").toBe("conflict");
      const taken = api.itemRows.get(itemId)!;
      expect(taken.deleted).toBe(false);
      expect(owner.account.decryptItem(taken).name, "the server kept the save").toBe("edited online");

      // No pull has landed since the save: the delete is made now.
      await store.remove(itemId);
      api.failPulls = false;
      await store.sync();

      expect(api.itemRows.get(itemId)?.deleted, "deleted on the server").toBe(true);
      expect(store.get(itemId), "gone from the page").toBeUndefined();
      const del = api.pushes.flat().find((m) => m.itemId === itemId && m.op === "delete");
      expect(del?.baseItemRev, "the delete goes from the revision the server gave the save").toBe(taken.rev);
      const kept = [...api.itemRows.values()].filter((r) => r.vaultId === vaultId && !r.deleted).map((r) => owner.account.decryptItem(r));
      expect(kept.some((d) => d.name.startsWith("from another device")), "the displaced value is kept as a copy").toBe(true);
      expect(await cache.pending()).toEqual([]);
    });
  }
});
