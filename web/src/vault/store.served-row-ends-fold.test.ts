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
import type { Account } from "./account";
import { openAskGrace } from "./askanswer.testkit";
import { FakeSharedLogs } from "./fakesharedlogs.testkit";
import { type IdbVaultCache, openVaultCache } from "./idbcache";
import { type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * A save folds the item's waiting edits into its own change, which is sound only while the page's document still
 * carries them. Here a member's edit waits in the queue (the vault's write question says no while the queue drains,
 * so it is not sent), and a pull meanwhile shows another member's newer row of the same item in its place. The next
 * save, made from that newer row, no longer carries the waiting edit: the edit must then be sent on its own and kept by
 * the server, never folded away unsaid.
 *
 * A real IdbVaultCache over fake-indexeddb, real Account crypto, and a fake server that grades a put the way the real
 * one does: the revision is global, a put whose base is below the item's revision is a conflict that returns the
 * displaced row, and every value a put replaces stays in the item's history.
 */

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };
const WAITING_PASSWORD = "a password typed while the vault took no writes";
const SERVED_USERNAME = "a username another member saved";
const NOTES = "notes saved after the pull";

class FakeApi {
  pushes: Mutation[][] = [];
  answers: PushResponse["results"][number][] = [];
  rev = 1;
  offline = false;
  history = new Map<string, WireItem[]>();
  vaultRows = new Map<string, WireVault>();
  grantRows = new Map<string, WireGrant>();
  itemRows = new Map<string, WireItem>();

  async sync(since: number): Promise<SyncResponse> {
    if (this.offline) throw new TypeError("offline");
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

  private keep(existing: WireItem | undefined): void {
    if (existing && !existing.deleted && existing.blob !== null) this.history.set(existing.itemId, [existing, ...(this.history.get(existing.itemId) ?? [])]);
  }

  private apply(m: Mutation): PushResponse["results"][number] {
    const existing = this.itemRows.get(m.itemId);
    const newRev = ++this.rev;
    if (m.op === "delete") {
      if (!existing || existing.deleted) return { mutationId: m.mutationId, status: "applied" as const };
      if (m.baseItemRev < existing.rev) return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: existing.rev, serverItem: existing };
      this.keep(existing);
      this.itemRows.set(m.itemId, { ...existing, rev: newRev, deleted: true, blob: null, attachmentIds: [] });
      return { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
    }
    const up = m.item!;
    const conflict = !!existing && (m.baseItemRev < existing.rev || existing.deleted);
    this.keep(existing);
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

/** The owner's shared vault with one item at revision 4; the member, a writer of it, has synced it in one page. */
async function memberPage() {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
  const api = new FakeApi();
  api.rev = 5;
  api.vaultRows.set(vaultId, { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 });
  api.vaultRows.set(member.personalVault.vaultId, member.personalVault);
  api.grantRows.set(vaultId, { vaultId, userId: member.account.userId, role: "writer", wrappedVk: "", rev: 3 });
  api.grantRows.set(member.personalGrant.vaultId, member.personalGrant);
  api.itemRows.set(itemId, {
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
  });
  const cache = (await openVaultCache(member.account.userId)) as IdbVaultCache;
  const store = new VaultStore(api.asClient(), member.account, cache, undefined, api as unknown as ItemWire);
  new FakeSharedLogs(member.account).attachTo(store).share(vaultId, vk, "writer");
  await store.sync();
  await openAskGrace(store);
  return { owner, member, vaultId, itemId, api, store, cache };
}

type Page = Awaited<ReturnType<typeof memberPage>>;

/** The vault's write question answers no for [vaultId] alone, as while its key does not work; the returned call opens it again. */
function closeWriteGate(account: Account, vaultId: string): () => void {
  const held = account as unknown as { mayWrite: (v: string) => boolean };
  const asked = held.mayWrite;
  held.mayWrite = (v) => v !== vaultId && asked.call(account, v);
  return () => {
    held.mayWrite = asked;
  };
}

/** The member's edit, saved while the server cannot be reached: it waits in the queue. */
async function queueWaitingEdit(p: Page): Promise<Mutation> {
  p.api.offline = true;
  await p.store.save(p.itemId, { ...DOC, login: { ...DOC.login, password: WAITING_PASSWORD } }, [], undefined, p.vaultId);
  const waiting = await p.cache.pending();
  expect(waiting, "the edit waits in the queue").toHaveLength(1);
  return waiting[0]!;
}

/** Another member's newer value of the item, put on the server as their own save would. */
function serveAnotherMembersRow(p: Page): WireItem {
  const rev = ++p.api.rev;
  const row: WireItem = {
    itemId: p.itemId,
    vaultId: p.vaultId,
    rev,
    createdAt: 0,
    updatedAt: rev,
    deleted: false,
    conflict: false,
    formatVersion: 1,
    attachmentIds: [],
    blob: p.owner.account.encryptItem(p.vaultId, p.itemId, { ...DOC, login: { ...DOC.login, username: SERVED_USERNAME } }).blob,
  };
  p.api.itemRows.set(p.itemId, row);
  return row;
}

const opened = (p: Page, r: WireItem): ItemDoc => p.owner.account.decryptItem(r);
const liveDocs = (p: Page): ItemDoc[] => [...p.api.itemRows.values()].filter((r) => r.vaultId === p.vaultId && !r.deleted && r.blob !== null).map((r) => opened(p, r));
const historyDocs = (p: Page): ItemDoc[] => [...p.api.history.values()].flat().filter((r) => r.vaultId === p.vaultId).map((r) => opened(p, r));
const sentFor = (p: Page): Mutation[] => p.api.pushes.flat().filter((m) => m.itemId === p.itemId);

function stubPersisted(value: boolean): void {
  vi.stubGlobal("navigator", { storage: { persisted: async () => value } });
}

describe("VaultStore: a waiting edit that a pull's newer row replaced on the page", () => {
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

  it("a save made from another member's newer row sends the waiting edit on its own first, and the server keeps it", async () => {
    const p = await memberPage();
    stubPersisted(true);
    const waiting = await queueWaitingEdit(p);

    // The queue drains while the vault takes no writes, and the pull shows another member's newer row.
    const openGate = closeWriteGate(p.member.account, p.vaultId);
    p.api.offline = false;
    const served = serveAnotherMembersRow(p);
    await p.store.sync();
    expect(sentFor(p), "nothing of the item is sent while the vault takes no writes").toEqual([]);
    expect(await p.cache.pending(), "the edit still waits").toHaveLength(1);
    const shown = p.store.openItem(p.itemId)!.doc;
    expect(shown.login?.username, "the page shows the newer row").toBe(SERVED_USERNAME);
    expect(shown.login?.password, "and not the waiting edit").toBe("hunter2");
    openGate();

    await p.store.save(p.itemId, { ...shown, notes: NOTES }, [], undefined, p.vaultId);
    await p.store.sync();

    const sent = sentFor(p);
    expect(sent.map((m) => m.mutationId), "the waiting edit is sent as its own change").toContain(waiting.mutationId);
    const own = sent[0]!;
    expect(own.mutationId, "the waiting edit is sent first").toBe(waiting.mutationId);
    expect(own.baseItemRev, "it is based on the value before the newer row").toBeLessThan(served.rev);
    expect(["applied", "conflict"], "the server keeps it").toContain(p.api.answers.find((r) => r.mutationId === own.mutationId)?.status);
    const copies = liveDocs(p).filter((d) => d.name.includes("(conflict"));
    expect(copies.some((d) => d.login?.password === WAITING_PASSWORD), "a conflict copy of the item holds the waiting edit").toBe(true);
    expect(sent.length, "the later save is sent after it").toBeGreaterThanOrEqual(2);
    expect(opened(p, p.api.itemRows.get(p.itemId)!).notes, "the later save is the item").toBe(NOTES);
    expect([...liveDocs(p), ...historyDocs(p)].some((d) => d.login?.password === WAITING_PASSWORD), "the waiting edit is on the server").toBe(true);
    expect(await p.cache.pending(), "nothing waits any more").toEqual([]);
  });

  it("with no newer row pulled in between, the next save carries the waiting edit in one change", async () => {
    const p = await memberPage();
    stubPersisted(true);
    const waiting = await queueWaitingEdit(p);

    const openGate = closeWriteGate(p.member.account, p.vaultId);
    p.api.offline = false;
    await p.store.sync();
    expect(sentFor(p), "nothing of the item is sent while the vault takes no writes").toEqual([]);
    expect(await p.cache.pending(), "the edit still waits").toHaveLength(1);
    const shown = p.store.openItem(p.itemId)!.doc;
    expect(shown.login?.password, "the page shows the waiting edit").toBe(WAITING_PASSWORD);
    openGate();

    await p.store.save(p.itemId, { ...shown, notes: NOTES }, [], undefined, p.vaultId);
    await p.store.sync();

    const sent = sentFor(p);
    expect(sent, "one change of the item is sent").toHaveLength(1);
    expect(sent[0]!.mutationId).not.toBe(waiting.mutationId);
    expect(sent[0]!.baseItemRev).toBe(waiting.baseItemRev);
    const live = opened(p, p.api.itemRows.get(p.itemId)!);
    expect(live.login?.password).toBe(WAITING_PASSWORD);
    expect(live.notes).toBe(NOTES);
    expect(liveDocs(p).some((d) => d.name.includes("(conflict"))).toBe(false);
    expect(await p.cache.pending()).toEqual([]);
  });
});
