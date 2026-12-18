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
 * Each offline save shows the item at a guessed revision (the one before plus one), and its envelope keeps that guess.
 * A page loaded from such an envelope while the row it holds still waits must not send a later save or delete from the
 * guess: once that row has gone (folded by the tab that queued it into a newer change of its own), nothing folds, and a
 * change sent from the guess would apply cleanly over that newer change whenever the server's revision has not passed
 * the guess. It goes from the base of the oldest row the envelope held, so the server answers it as a conflict.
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
async function openTab(s: Scenario): Promise<{ store: VaultStore; cache: IdbVaultCache }> {
  const account = await Account.unlock(s.member.account.userId, s.member.password, s.member.keys);
  const cache = (await openVaultCache(account.userId)) as IdbVaultCache;
  const store = new VaultStore(s.api.asClient(), account, cache, undefined, s.api as unknown as ItemWire);
  new FakeSharedLogs(account).attachTo(store).share(s.vaultId, s.vk, "writer");
  return { store, cache };
}

/** The first tab saves the item three times offline (one row waits, from revision 4; the envelope says 7). A second
 *  tab then loads from the offline copy: it holds that row, and shows the item at the guessed revision 7. The first tab
 *  then saves once more: its own row folds into a newer one, which the second tab never saw. */
async function secondTabOnAGuess() {
  const s = await scenario();
  const a = await openTab(s);
  await a.store.sync();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  s.api.offline = true;
  for (const name of ["draft 1", "draft 2", "draft 3"]) await a.store.save(s.itemId, { ...DOC, name }, [], undefined, s.vaultId);
  const b = await openTab(s);
  await b.store.hydrate();
  expect(b.store.get(s.itemId)?.rev, "the second tab shows the guessed revision").toBe(7);
  await openAskGrace(b.store);
  await openAskGrace(a.store);
  const draft = b.store.openItem(s.itemId)!.doc;
  expect(draft.name).toBe("draft 3");
  await a.store.save(s.itemId, { ...a.store.openItem(s.itemId)!.doc, login: { ...DOC.login, password: NEW_PASSWORD } }, [], undefined, s.vaultId);
  const waiting = await a.cache.pending();
  expect(waiting).toHaveLength(1);
  expect(waiting[0]!.baseItemRev).toBe(4);
  return { s, a, b, draft, firstTabRow: waiting[0]! };
}

/** Every value the server holds in the vault, opened: the item and any conflict copies. */
function serverDocs(s: Scenario): ItemDoc[] {
  return [...s.api.itemRows.values()].filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null).map((r) => s.owner.account.decryptItem(r));
}

describe("VaultStore: a loaded page sends a change that folds nothing from the oldest held row's base, never a guess", () => {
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

  it("a save keeps the first tab's newer password: the server answers it as a conflict and the copy holds it", async () => {
    const { s, b, draft, firstTabRow } = await secondTabOnAGuess();
    await b.store.save(s.itemId, { ...draft, notes: "notes from the second tab" }, [], undefined, s.vaultId);

    s.api.offline = false;
    await b.store.sync();
    expect(serverDocs(s).some((d) => d.login?.password === NEW_PASSWORD), "the first tab's password is on the server").toBe(true);
    const sent = s.api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent[0]!.mutationId).toBe(firstTabRow.mutationId);
    expect(sent[1]!.baseItemRev, "the second tab's put goes from the held row's base").toBe(4);
    expect(s.api.answers.find((r) => r.mutationId === sent[1]!.mutationId)?.status).toBe("conflict");
    expect(s.owner.account.decryptItem(s.api.itemRows.get(s.itemId)!).notes).toBe("notes from the second tab");
    expect(await b.cache.pending()).toEqual([]);
  });

  it("a delete loses to the first tab's newer password: the item stays with it", async () => {
    const { s, b, firstTabRow } = await secondTabOnAGuess();
    await b.store.remove(s.itemId);

    s.api.offline = false;
    await b.store.sync();
    const row = s.api.itemRows.get(s.itemId)!;
    expect(row.deleted, "the first tab's edit beats the delete").toBe(false);
    expect(s.owner.account.decryptItem(row).login?.password).toBe(NEW_PASSWORD);
    const sent = s.api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent[0]!.mutationId).toBe(firstTabRow.mutationId);
    expect(sent[1]!.op).toBe("delete");
    expect(sent[1]!.baseItemRev, "the delete goes from the held row's base").toBe(4);
    expect(await b.cache.pending()).toEqual([]);
  });

  it("once a pull has served the item, the next save goes from the served revision: one clean put, no copy", async () => {
    const { s, b } = await secondTabOnAGuess();
    s.api.offline = false;
    await b.store.sync();
    const served = s.api.itemRows.get(s.itemId)!;
    expect(b.store.get(s.itemId)?.rev).toBe(served.rev);
    const before = s.api.pushes.flat().length;

    await b.store.save(s.itemId, { ...b.store.openItem(s.itemId)!.doc, notes: "after the pull" }, [], undefined, s.vaultId);
    const put = s.api.pushes.flat().slice(before);
    expect(put).toHaveLength(1);
    expect(put[0]!.baseItemRev).toBe(served.rev);
    const live = s.owner.account.decryptItem(s.api.itemRows.get(s.itemId)!);
    expect(live.login?.password).toBe(NEW_PASSWORD);
    expect(live.notes).toBe("after the pull");
    expect(serverDocs(s).some((d) => d.name.includes("(conflict"))).toBe(false);
  });
});
