import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../api/client";
import type { AccountKeys, ItemDoc, Mutation, PushResponse, SyncResponse, WireGrant, WireItem, WireVault } from "../api/types";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { openAskGrace } from "./askanswer.testkit";
import { FakeSharedLogs } from "./fakesharedlogs.testkit";
import { type IdbVaultCache, openVaultCache } from "./idbcache";
import { type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * Two tabs of one account share one offline copy, and with it one queue, but no item updates: each tab's documents are
 * the ones it read when it loaded or wrote itself. A save folds the item's waiting edits into its own change (spec 03
 * section 5), which is sound only for edits its own document already carries. These cases have one tab's change wait
 * in the queue while the other tab, still holding the old item, saves an edit of it: the first tab's change must reach
 * the server, as the item or as a conflict copy, and never vanish unsaid.
 *
 * A real IdbVaultCache over fake-indexeddb, real Account crypto, and a fake server that grades a put the way the real
 * one does: the revision is global and a put whose base is below the item's revision is a conflict that returns the
 * displaced row.
 */

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };
const NEW_PASSWORD = "a new password typed in the first tab";

class FakeApi {
  queue: SyncResponse[] = [];
  pushes: Mutation[][] = [];
  answers: PushResponse["results"][number][] = [];
  rev = 1;
  offline = false;
  private vaultRows = new Map<string, WireVault>();
  private grantRows = new Map<string, WireGrant>();
  itemRows = new Map<string, WireItem>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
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

  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    if (this.offline) throw new TypeError("offline");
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

/** The owner's shared vault with one item; its log lists the member as a writer. */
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

/** The first tab has synced the item at revision 4; a second tab of the same account is opened after it. */
async function twoTabs() {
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
  const a = await openTab(s, api, s.member.account);
  await a.store.sync();
  const b = await openTab(s, api, await Account.unlock(s.member.account.userId, s.member.password, s.member.keys));
  await b.store.hydrate();
  await b.store.sync();
  await openAskGrace(a.store);
  await openAskGrace(b.store);
  return { s, api, a, b };
}

/** Every value the server holds in the vault, opened: the item and any conflict copies. */
function serverDocs(s: Scenario, api: FakeApi): ItemDoc[] {
  return [...api.itemRows.values()].filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null).map((r) => s.owner.account.decryptItem(r));
}

function stubPersisted(value: boolean): void {
  vi.stubGlobal("navigator", { storage: { persisted: async () => value } });
}

describe("VaultStore: a save in one tab and another tab's waiting change of the same item", () => {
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

  for (const road of ["still offline", "back online"] as const) {
    it(`the first tab's waiting password reaches the server when the second tab, holding the old item, saves a notes edit ${road}`, async () => {
      const { s, api, a, b } = await twoTabs();
      stubPersisted(true);
      api.offline = true;
      await a.store.save(s.itemId, { ...DOC, login: { ...DOC.login, password: NEW_PASSWORD } }, [], undefined, s.vaultId);
      const waiting = await a.cache.pending();
      expect(waiting).toHaveLength(1);
      expect(b.store.openItem(s.itemId)?.doc.login?.password, "the second tab never saw the first tab's change").toBe("hunter2");

      api.offline = road === "still offline";
      await b.store.save(s.itemId, { ...DOC, notes: "notes from the second tab" }, [], undefined, s.vaultId);
      api.offline = false;
      await b.store.sync();
      await a.store.sync();

      // Both changes are on the server: the second tab's edit as the item (sent last), the first tab's password as the
      // conflict copy that the second put displaced.
      const docs = serverDocs(s, api);
      expect(docs.some((d) => d.login?.password === NEW_PASSWORD), "the first tab's password is on the server").toBe(true);
      // The two queued puts of the one item drain in order: the first applies, the second meets it as a conflict.
      const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
      expect(sent.map((m) => m.mutationId)).toContain(waiting[0]!.mutationId);
      expect(sent.length).toBeGreaterThanOrEqual(2); // a later put may clear the item's conflict mark
      expect(sent[0]!.mutationId).toBe(waiting[0]!.mutationId);
      expect(sent[1]!.baseItemRev).toBe(4);
      expect(api.answers.find((r) => r.mutationId === sent[0]!.mutationId)?.status).toBe("applied");
      expect(api.answers.find((r) => r.mutationId === sent[1]!.mutationId)?.status).toBe("conflict");
      const live = s.owner.account.decryptItem(api.itemRows.get(s.itemId)!);
      expect(live.notes).toBe("notes from the second tab");
      const copy = docs.find((d) => d.name.includes("(conflict"));
      expect(copy?.login?.password).toBe(NEW_PASSWORD);
      // And both tabs show the copy after their next sync.
      for (const store of [a.store, b.store]) {
        const copies = store.list().filter((i) => i.doc.name.includes("(conflict"));
        expect(copies.map((i) => store.openItem(i.itemId)?.doc.login?.password)).toEqual([NEW_PASSWORD]);
      }
      expect(await a.cache.pending()).toEqual([]);
    });
  }

  it("a tab that loaded after the other tab's change was queued carries that change, and its save folds it", async () => {
    const { s, api, a } = await twoTabs();
    stubPersisted(true);
    api.offline = true;
    await a.store.save(s.itemId, { ...DOC, login: { ...DOC.login, password: NEW_PASSWORD } }, [], undefined, s.vaultId);
    const late = await openTab(s, api, await Account.unlock(s.member.account.userId, s.member.password, s.member.keys));
    await late.store.hydrate();
    await openAskGrace(late.store);
    const shown = late.store.openItem(s.itemId)!.doc;
    expect(shown.login?.password).toBe(NEW_PASSWORD);
    await late.store.save(s.itemId, { ...shown, notes: "notes from the later tab" }, [], undefined, s.vaultId);
    expect(await late.cache.pending()).toHaveLength(1);

    api.offline = false;
    await late.store.sync();
    const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent).toHaveLength(1);
    expect(sent[0]!.baseItemRev).toBe(4);
    const live = s.owner.account.decryptItem(api.itemRows.get(s.itemId)!);
    expect(live.login?.password).toBe(NEW_PASSWORD);
    expect(live.notes).toBe("notes from the later tab");
    expect(serverDocs(s, api).some((d) => d.name.includes("(conflict"))).toBe(false);
  });

  it("a page reloaded with its own edit waiting folds that edit into its next save: one put, no copy", async () => {
    const { s, api, a } = await twoTabs();
    stubPersisted(true);
    api.offline = true;
    await a.store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    const reloaded = await openTab(s, api, await Account.unlock(s.member.account.userId, s.member.password, s.member.keys));
    await reloaded.store.hydrate();
    await reloaded.store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    const queued = await reloaded.cache.pending();
    expect(queued).toHaveLength(1);
    expect(queued[0]!.baseItemRev).toBe(4);

    api.offline = false;
    await reloaded.store.sync();
    expect(api.pushes.flat()).toHaveLength(1);
    expect(s.owner.account.decryptItem(api.itemRows.get(s.itemId)!).name).toBe("draft 2");
    expect(serverDocs(s, api).some((d) => d.name.includes("(conflict"))).toBe(false);
  });
});
