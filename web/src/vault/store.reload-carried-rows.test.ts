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
 * A page loaded from the offline copy (a reload, or a new tab) carries the queued changes that the envelopes it loaded
 * hold, and no other: the item's one envelope is the last writer's, so a waiting change of another tab that this
 * envelope does not hold must never be folded into the page's next save or delete. Each envelope names the rows it
 * holds, written with it; one written before that record existed names none.
 *
 * A real IdbVaultCache over fake-indexeddb, real Account crypto, and a fake server that grades a put and a delete the
 * way the real one does: the revision is global, and a change whose base is below the item's revision is a conflict.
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
  itemId: string;
  api: FakeApi;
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
  return { owner, member, vaultId, vk, itemId, api };
}

/** One tab: its own unlocked account, its own connection to the account's offline copy, the one server. */
async function openTab(s: Scenario, cache?: IdbVaultCache): Promise<{ store: VaultStore; cache: IdbVaultCache }> {
  const account = await Account.unlock(s.member.account.userId, s.member.password, s.member.keys);
  const c = cache ?? ((await openVaultCache(account.userId)) as IdbVaultCache);
  const store = new VaultStore(s.api.asClient(), account, c, undefined, s.api as unknown as ItemWire);
  new FakeSharedLogs(account).attachTo(store).share(s.vaultId, s.vk, "writer");
  return { store, cache: c };
}

/** A page loaded from the offline copy, as after a reload: a fresh store on the same copy, hydrated, not yet synced. */
async function reload(s: Scenario): Promise<{ store: VaultStore; cache: IdbVaultCache }> {
  const tab = await openTab(s);
  await tab.store.hydrate();
  await openAskGrace(tab.store);
  return tab;
}

/** Both tabs hold the item at revision 4. Offline, the first tab's password change waits; the second tab, still showing
 *  the old item, saves a notes edit: its put does not fold the first tab's row, and its envelope is the item's now. */
async function twoWaitingTabs() {
  const s = await scenario();
  const a = await openTab(s);
  await a.store.sync();
  const b = await openTab(s);
  await b.store.hydrate();
  await b.store.sync();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  s.api.offline = true;
  await a.store.save(s.itemId, { ...DOC, login: { ...DOC.login, password: NEW_PASSWORD } }, [], undefined, s.vaultId);
  await b.store.save(s.itemId, { ...DOC, notes: "notes from the second tab" }, [], undefined, s.vaultId);
  const waiting = await a.cache.pending();
  expect(waiting).toHaveLength(2);
  return { s, a, b, firstTabRow: waiting[0]! };
}

/** Every value the server holds in the vault, opened: the item and any conflict copies. */
function serverDocs(s: Scenario): ItemDoc[] {
  return [...s.api.itemRows.values()].filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null).map((r) => s.owner.account.decryptItem(r));
}

describe("VaultStore: a reloaded page folds only the waiting changes its loaded envelope holds", () => {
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

  it("a save from a page reloaded after another tab's unfolded save keeps the first tab's waiting password", async () => {
    const { s, firstTabRow } = await twoWaitingTabs();
    const page = await reload(s);
    const shown = page.store.openItem(s.itemId)!.doc;
    expect(shown.notes, "the reloaded page shows the last envelope written, the second tab's").toBe("notes from the second tab");
    await page.store.save(s.itemId, { ...shown, name: "renamed after the reload" }, [], undefined, s.vaultId);

    s.api.offline = false;
    await page.store.sync();
    const docs = serverDocs(s);
    expect(docs.some((d) => d.login?.password === NEW_PASSWORD), "the first tab's password is on the server").toBe(true);
    const sent = s.api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent[0]!.mutationId, "the first tab's row is sent on its own, first").toBe(firstTabRow.mutationId);
    expect(s.api.answers.find((r) => r.mutationId === firstTabRow.mutationId)?.status).toBe("applied");
    // The reloaded page's put carries the second tab's change (folded) and meets the first tab's as a conflict.
    const live = s.owner.account.decryptItem(s.api.itemRows.get(s.itemId)!);
    expect(live.name).toBe("renamed after the reload");
    expect(live.notes).toBe("notes from the second tab");
    expect(docs.find((d) => d.name.includes("(conflict"))?.login?.password).toBe(NEW_PASSWORD);
    expect(await page.cache.pending()).toEqual([]);
  });

  it("a delete from a page reloaded after another tab's unfolded save leaves the first tab's password on the server", async () => {
    const { s, firstTabRow } = await twoWaitingTabs();
    const page = await reload(s);
    await page.store.remove(s.itemId);

    s.api.offline = false;
    await page.store.sync();
    expect(serverDocs(s).some((d) => d.login?.password === NEW_PASSWORD), "the first tab's password is on the server").toBe(true);
    const sent = s.api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent[0]!.mutationId, "the first tab's row is sent on its own, first").toBe(firstTabRow.mutationId);
    // The first tab's edit beats the delete: the item stays, with that edit, on the server and on the page.
    const row = s.api.itemRows.get(s.itemId)!;
    expect(row.deleted).toBe(false);
    expect(s.owner.account.decryptItem(row).login?.password).toBe(NEW_PASSWORD);
    expect(page.store.openItem(s.itemId)?.doc.login?.password).toBe(NEW_PASSWORD);
    expect(await page.cache.pending()).toEqual([]);
  });

  it("an envelope that names no rows (one kept by an older build) has its waiting row sent on its own, never folded", async () => {
    const s = await scenario();
    const a = await openTab(s);
    await a.store.sync();
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    s.api.offline = true;
    await a.store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    const waiting = await a.cache.pending();
    expect(waiting).toHaveLength(1);
    // Written the way an older build wrote it: the same envelope, with no record of the rows it holds.
    const envelope = (await a.cache.envelopes()).find((e) => e.itemId === s.itemId)!;
    await a.cache.upsertItem(envelope);

    const page = await reload(s);
    expect(page.store.openItem(s.itemId)?.doc.name).toBe("draft 1");
    await page.store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    expect((await page.cache.pending()).map((m) => m.mutationId), "nothing was folded").toContain(waiting[0]!.mutationId);

    s.api.offline = false;
    await page.store.sync();
    const sent = s.api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent[0]!.mutationId).toBe(waiting[0]!.mutationId);
    expect(s.owner.account.decryptItem(s.api.itemRows.get(s.itemId)!).name).toBe("draft 2");
    // At worst a copy of the person's own earlier draft: nothing is lost.
    expect(serverDocs(s).some((d) => d.name.startsWith("draft 1"))).toBe(true);
    expect(await page.cache.pending()).toEqual([]);
  });

  it("a page that loads between another tab's queueing and its envelope write does not fold that tab's row", async () => {
    const s = await scenario();
    const real = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
    let reached: () => void = () => {};
    const atEnvelope = new Promise<void>((r) => (reached = r));
    let release: () => void = () => {};
    const held = new Promise<void>((r) => (release = r));
    let holding = false;
    // The first tab's copy: its envelope write waits while `holding`, after the row is queued.
    const slow = new Proxy(real, {
      get(target, prop, receiver) {
        if (prop === "upsertItem") {
          return async (...args: Parameters<IdbVaultCache["upsertItem"]>) => {
            if (holding) {
              reached();
              await held;
            }
            return target.upsertItem(...args);
          };
        }
        const v = Reflect.get(target, prop, receiver) as unknown;
        return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(target) : v;
      },
    }) as IdbVaultCache;
    const a = await openTab(s, slow);
    await a.store.sync();
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    s.api.offline = true;
    holding = true;
    const saving = a.store.save(s.itemId, { ...DOC, login: { ...DOC.login, password: NEW_PASSWORD } }, [], undefined, s.vaultId);
    await atEnvelope;
    const page = await reload(s);
    holding = false;
    release();
    await saving;
    expect(page.store.openItem(s.itemId)?.doc.login?.password, "the page loaded the envelope from before").toBe("hunter2");
    await page.store.save(s.itemId, { ...DOC, notes: "notes from the page" }, [], undefined, s.vaultId);

    s.api.offline = false;
    await page.store.sync();
    expect(serverDocs(s).some((d) => d.login?.password === NEW_PASSWORD), "the first tab's password is on the server").toBe(true);
    expect(await page.cache.pending()).toEqual([]);
  });
});
