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
import { type IdbVaultCache, openVaultCache } from "./idbcache";
import { type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * A delete after an edit that still waits in the queue. The server's revision is global, so the edit, sent first, moves
 * the item past any revision this page could have guessed for it, and a delete based on that guess is answered as a
 * conflict ("edit beats delete"): the item the person deleted comes back with no word. As core's remove() does, the
 * item's waiting edits fold into the delete, and the delete goes from the revision the oldest of them was made on.
 *
 * A real IdbVaultCache over fake-indexeddb, real Account crypto, and a fake server that grades puts and deletes the way
 * the real one does: a global revision, a put or delete whose base is below the item's revision is a conflict, and a
 * delete of an item the server never held is applied.
 */

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };

class FakeApi {
  queue: SyncResponse[] = [];
  pushes: Mutation[][] = [];
  answers: PushResponse["results"][number][] = [];
  rev = 1;
  offline = false;
  denyVaults = new Set<string>();
  private vaultRows = new Map<string, WireVault>();
  private grantRows = new Map<string, WireGrant>();
  itemRows = new Map<string, WireItem>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
  }

  seedItemRow(row: WireItem): void {
    this.itemRows.set(row.itemId, row);
    this.rev = Math.max(this.rev, row.rev);
  }

  async sync(since: number): Promise<SyncResponse> {
    if (this.offline) throw new TypeError("offline");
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

  /** Every push is answered with this status (a server fault: a refusal for now, never a verdict) while set. */
  refuseWithStatus: number | null = null;

  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    if (this.offline) throw new TypeError("offline");
    if (this.refuseWithStatus !== null) throw new ApiError(this.refuseWithStatus, "unavailable", "transient");
    this.pushes.push(mutations);
    const results = mutations.map((m) => (this.denyVaults.has(m.vaultId) ? { mutationId: m.mutationId, status: "denied" as const } : this.apply(m)));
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

  async uploadAttachment(): Promise<void> {
    if (this.offline) throw new TypeError("offline");
  }

  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }
}

interface Enrolled {
  account: Account;
  password: string;
  keys: AccountKeys;
  personalVault: WireVault;
  personalGrant: WireGrant;
}

async function enroll(email: string): Promise<Enrolled> {
  const recovery = await testOperatorKey();
  const password = `pw ${email}`;
  const { request, account } = await signedEnroll({
    inviteToken: "test-invite",
    email,
    displayName: email,
    password,
    kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey,
    recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  return {
    account,
    password,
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

interface Scenario {
  owner: Enrolled;
  member: Enrolled;
  vaultId: string;
  vk: Uint8Array;
  vault: WireVault;
  grant: WireGrant;
  itemId: string;
  item: WireItem;
}

/** The owner's shared vault with one item at revision 4; its log lists the member as a writer. */
async function scenario(): Promise<Scenario> {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
  return {
    owner,
    member,
    vaultId,
    vk,
    vault: { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 },
    grant: { vaultId, userId: member.account.userId, role: "writer", wrappedVk: "", rev: 3 },
    itemId,
    item: {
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
    },
  };
}

/** One tab: its own unlocked account, its own connection to the account's offline copy, the one server. */
async function openTab(s: Scenario, api: FakeApi, account: Account): Promise<{ store: VaultStore; cache: IdbVaultCache }> {
  const cache = (await openVaultCache(account.userId)) as IdbVaultCache;
  const store = new VaultStore(api.asClient(), account, cache, undefined, api as unknown as ItemWire);
  new FakeSharedLogs(account).attachTo(store).share(s.vaultId, s.vk, "writer");
  return { store, cache };
}

async function seeded() {
  const s = await scenario();
  const api = new FakeApi();
  api.queue.push({
    rev: 5,
    full: true,
    vaults: [s.vault, s.member.personalVault],
    grants: [s.grant, s.member.personalGrant],
    items: [s.item],
    removedGrants: [],
  });
  const { store, cache } = await openTab(s, api, s.member.account);
  await store.sync();
  return { s, api, cache, store };
}

/** Two queued, unsent edits of the seeded item, as two rows: the second save's fold could not read the queue, so it
 *  queued its change beside the first. Leaves the server offline. */
async function twoQueuedEdits(s: Scenario, api: FakeApi, cache: IdbVaultCache, store: VaultStore): Promise<Mutation[]> {
  stubPersisted(true);
  api.offline = true;
  await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
  const read = vi.spyOn(cache, "pending").mockRejectedValueOnce(new Error("the queue could not be read"));
  await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
  read.mockRestore();
  const rows = (await cache.pending()).filter((q) => q.itemId === s.itemId);
  expect(rows).toHaveLength(2);
  return rows;
}

/** Every value the server holds live in the vault, by name. */
function serverNames(s: Scenario, api: FakeApi): string[] {
  return [...api.itemRows.values()]
    .filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null)
    .map((r) => s.owner.account.decryptItem(r).name)
    .sort();
}

function stubPersisted(value: boolean): void {
  vi.stubGlobal("navigator", { storage: { persisted: async () => value } });
}

describe("VaultStore: a delete after an edit that waits", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  for (const road of ["the delete is made offline too", "the delete is made back online"] as const) {
    it(`an item edited offline and then deleted is gone on the server and on the page (${road})`, async () => {
      const { s, api, cache, store } = await seeded();
      stubPersisted(true);
      api.offline = true;
      await store.save(s.itemId, { ...DOC, name: "edited offline" }, [], undefined, s.vaultId);
      if (road === "the delete is made back online") api.offline = false;
      await store.remove(s.itemId);
      api.offline = false;
      await store.sync();

      expect(api.itemRows.get(s.itemId)?.deleted, "deleted on the server").toBe(true);
      expect(serverNames(s, api)).toEqual([]);
      expect(store.get(s.itemId), "gone from the page").toBeUndefined();
      expect(store.list()).toEqual([]);
      // The edit folded into the delete: one change of the item went, the delete, from the revision the edit was made on.
      const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
      expect(sent.map((m) => [m.op, m.baseItemRev])).toEqual([["delete", 4]]);
      expect(await cache.pending()).toEqual([]);
    });
  }

  it("a delete of an item created offline and never sent leaves nothing on the server", async () => {
    const { s, api, cache, store } = await seeded();
    stubPersisted(true);
    api.offline = true;
    await store.save(null, { ...DOC, name: "made offline" }, [], undefined, s.vaultId);
    const made = store.list().find((i) => i.doc.name === "made offline")!;
    await store.save(made.itemId, { ...DOC, name: "made offline, then edited" }, [], undefined, s.vaultId);
    await store.remove(made.itemId);
    api.offline = false;
    await store.sync();

    expect(serverNames(s, api)).toEqual([DOC.name]);
    expect(store.get(made.itemId)).toBeUndefined();
    expect(api.pushes.flat().filter((m) => m.itemId === made.itemId && m.op === "put")).toEqual([]);
    expect(await cache.pending()).toEqual([]);
  });

  it("another device's edit made meanwhile still beats the delete: the item stays with that edit, and no copy is made", async () => {
    const { s, api, store } = await seeded();
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "edited offline" }, [], undefined, s.vaultId);
    await store.remove(s.itemId);
    api.seedItemRow({ ...s.item, rev: 9, updatedAt: 9, blob: s.owner.account.encryptItem(s.vaultId, s.itemId, { ...DOC, name: "peer edit" }).blob });
    api.offline = false;
    await store.sync();

    expect(api.itemRows.get(s.itemId)?.deleted).toBe(false);
    expect(serverNames(s, api)).toEqual(["peer edit"]);
    expect(store.get(s.itemId)?.doc.name).toBe("peer edit");
  });

  it("a delete that folded an edit and is then refused for good restores the value from before the edit", async () => {
    const { s, api, store } = await seeded();
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "edited offline" }, [], undefined, s.vaultId);
    await store.remove(s.itemId);
    api.offline = false;
    api.denyVaults.add(s.vaultId);
    await expect(store.sync()).rejects.toMatchObject({ code: "denied" });
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name);
    expect(serverNames(s, api)).toEqual([DOC.name]);
  });

  it("a delete the server refuses for now (a 503) puts the folded edits back, in their order, still waiting", async () => {
    const { s, api, cache, store } = await seeded();
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = 503;
    await expect(store.remove(s.itemId)).rejects.toMatchObject({ status: 503 });
    expect(await cache.pending()).toEqual(before);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);

    // The edits are then sent as they were, and nothing was deleted.
    api.refuseWithStatus = null;
    await store.sync();
    const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
    // The two rows go in their order (the second meets the first as a conflict; a later put clears the item's mark).
    expect(sent.slice(0, 2).map((m) => m.mutationId)).toEqual(before.map((m) => m.mutationId));
    expect(sent.some((m) => m.op === "delete")).toBe(false);
    expect(api.itemRows.get(s.itemId)?.deleted).toBe(false);
  });

  it("a delete whose send is refused before it is queued puts the folded edit back, still waiting", async () => {
    const { s, api, cache, store } = await seeded();
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "edited offline" }, [], undefined, s.vaultId);
    const before = await cache.pending();
    expect(before).toHaveLength(1);
    const refusal = new DOMException("the browser's storage is full", "QuotaExceededError");
    vi.spyOn(cache, "enqueue").mockRejectedValueOnce(refusal);
    await expect(store.remove(s.itemId)).rejects.toBe(refusal);
    expect(await cache.pending()).toEqual(before);
    expect(store.get(s.itemId)?.doc.name).toBe("edited offline");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  it("another tab's waiting edit is not folded into this tab's delete: it goes ahead, beats the delete, and the item stays with it", async () => {
    const { s, api, cache, store: a } = await seeded();
    const b = await openTab(s, api, await Account.unlock(s.member.account.userId, s.member.password, s.member.keys));
    await b.store.hydrate();
    await b.store.sync();
    stubPersisted(true);
    api.offline = true;
    await a.save(s.itemId, { ...DOC, name: "edited in the first tab" }, [], undefined, s.vaultId);
    const waiting = await cache.pending();
    expect(waiting).toHaveLength(1);
    await b.store.remove(s.itemId);
    api.offline = false;
    await b.store.sync();
    await a.sync();

    const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent.map((m) => m.op)).toEqual(["put", "delete"]);
    expect(sent[0]!.mutationId).toBe(waiting[0]!.mutationId);
    expect(api.itemRows.get(s.itemId)?.deleted).toBe(false);
    expect(serverNames(s, api)).toEqual(["edited in the first tab"]);
    expect(a.get(s.itemId)?.doc.name).toBe("edited in the first tab");
    expect(b.store.get(s.itemId)?.doc.name).toBe("edited in the first tab");
    expect(await cache.pending()).toEqual([]);
  });
});
