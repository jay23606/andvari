import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { type ApiClient, ApiError } from "../api/client";
import type { AccountKeys, ItemDoc, Mutation, PushResponse, SyncResponse, WireGrant, WireItem, WireVault } from "../api/types";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { openAskGrace } from "./askanswer.testkit";
import { type FakeRole, FakeSharedLogs } from "./fakesharedlogs.testkit";
import { IdbVaultCache, openVaultCache, type VaultCache } from "./idbcache";
import { conflictCopyId, type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

// Hostile and racing servers against the queue of waiting changes: a value that a conflict displaced is never lost, it
// is kept as a conflict copy, and the sends of one sync stay bounded.

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };
const DAY3 = Date.UTC(2026, 0, 3, 12);
const BIG = 8_700_000_000_000_000; // a whole number the wire reader takes (safe integer, >= 0), beyond the range of a Date
const EXT = Date.UTC(10000, 0, 5); // a year above 9999
const LAST_MS_9999 = Date.UTC(9999, 11, 31, 23, 59, 59, 999);
const FIRST_MS_10000 = Date.UTC(10000, 0, 1);
const MAX_DATE = 8_640_000_000_000_000;

class Server {
  queue: SyncResponse[] = [];
  rev = 1;
  offline = false;
  pushCount = 0;
  journaled = new Map<string, PushResponse["results"][number]>();
  rows = new Map<string, WireItem>();
  vaultRows = new Map<string, WireVault>();
  grantRows = new Map<string, WireGrant>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
  }
  seed(row: WireItem): void {
    this.rows.set(row.itemId, row);
    this.rev = Math.max(this.rev, row.rev);
  }
  async sync(since: number): Promise<SyncResponse> {
    if (this.offline) throw new TypeError("offline");
    const canned = this.queue.shift();
    if (canned) {
      this.rev = Math.max(this.rev, canned.rev);
      for (const v of canned.vaults) Server.newest(this.vaultRows, v.vaultId, v);
      for (const gr of canned.grants) Server.newest(this.grantRows, gr.vaultId, gr);
      for (const i of canned.items) Server.newest(this.rows, i.itemId, i);
      return canned;
    }
    return {
      rev: this.rev,
      full: since === 0,
      vaults: [...this.vaultRows.values()].filter((v) => v.rev > since),
      grants: [...this.grantRows.values()].filter((gr) => gr.rev > since),
      items: [...this.rows.values()].filter((i) => i.rev > since),
      removedGrants: [],
    };
  }
  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    if (this.offline) throw new TypeError("offline");
    this.pushCount++;
    return {
      rev: ++this.rev,
      results: mutations.map((m) => {
        const seen = this.journaled.get(m.mutationId);
        if (seen) return seen;
        const r = this.apply(m);
        this.journaled.set(m.mutationId, r);
        return r;
      }),
    };
  }
  private apply(m: Mutation): PushResponse["results"][number] {
    const existing = this.rows.get(m.itemId);
    const newRev = ++this.rev;
    if (m.op === "delete") {
      if (!existing || existing.deleted) return { mutationId: m.mutationId, status: "applied" as const };
      if (m.baseItemRev < existing.rev) return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: existing.rev, serverItem: existing };
      this.rows.set(m.itemId, { ...existing, rev: newRev, deleted: true, blob: null, attachmentIds: [] });
      return { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
    }
    const up = m.item!;
    const conflict = !!existing && (m.baseItemRev < existing.rev || existing.deleted);
    this.rows.set(m.itemId, {
      itemId: m.itemId, vaultId: m.vaultId, rev: newRev, createdAt: existing?.createdAt ?? 0, updatedAt: newRev,
      deleted: false, conflict, formatVersion: up.formatVersion, attachmentIds: up.attachmentIds, blob: up.blob,
    });
    return conflict
      ? { mutationId: m.mutationId, status: "conflict" as const, newItemRev: newRev, serverItem: existing }
      : { mutationId: m.mutationId, status: "applied" as const, newItemRev: newRev };
  }
  async uploadAttachment(): Promise<void> {}
  /** The item's history, answered as a server that keeps no version of it: a marked row's copy is then its text. */
  async itemVersions(itemId: string): Promise<{ itemId: string; versions: [] }> {
    if (this.offline) throw new TypeError("offline");
    return { itemId, versions: [] };
  }
  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }
}

interface Enrolled { account: Account; password: string; keys: AccountKeys; personalVault: WireVault; personalGrant: WireGrant }
async function enroll(email: string): Promise<Enrolled> {
  const recovery = await testOperatorKey();
  const password = `pw ${email}`;
  const { request, account } = await signedEnroll({
    inviteToken: "test-invite", email, displayName: email, password, kdfParams: KDF,
    recoveryPublicKey: recovery.publicKey, recoveryEk: recovery.ek, recoveryFingerprint: recovery.fp,
  });
  return {
    account, password,
    keys: {
      kdfSalt: request.kdfSalt, kdfParams: request.kdfParams, wrappedUvk: request.wrappedUvk,
      encryptedIdentitySeed: request.encryptedIdentitySeed, identityPub: request.identityPub,
      escrowFingerprint: escrowOf(request).fingerprint, personalWrap: request.personalWrap,
    },
    personalVault: { vaultId: request.personalVault.vaultId, type: "personal", rev: 1, metaBlob: request.personalVault.metaBlob, createdAt: 0 },
    personalGrant: { vaultId: request.personalVault.vaultId, userId: request.userId, role: "owner", wrappedVk: request.personalVault.wrappedVk, rev: 1 },
  };
}

interface Sc { owner: Enrolled; member: Enrolled; vaultId: string; vk: Uint8Array; role: FakeRole; vault: WireVault; grant: WireGrant; itemId: string; item: WireItem }
async function scenario(base: ItemDoc = DOC): Promise<Sc> {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
  const role: FakeRole = "writer";
  return {
    owner, member, vaultId, vk, role,
    vault: { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 },
    grant: { vaultId, userId: member.account.userId, role, wrappedVk: "", rev: 3 },
    itemId,
    item: { itemId, vaultId, rev: 4, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob: owner.account.encryptItem(vaultId, itemId, base).blob },
  };
}
function storeFor(s: Sc, api: Server, account: Account, cache?: VaultCache): VaultStore {
  const store = new VaultStore(api.asClient(), account, cache, undefined, api as unknown as ItemWire);
  new FakeSharedLogs(account).attachTo(store).share(s.vaultId, s.vk, s.role);
  return store;
}
async function onePerPart<T>(run: () => Promise<T>): Promise<T> {
  const holder = VaultStore as unknown as { SERVER_BATCH_MAX: number };
  const was = holder.SERVER_BATCH_MAX;
  holder.SERVER_BATCH_MAX = 1;
  try {
    return await run();
  } finally {
    holder.SERVER_BATCH_MAX = was;
  }
}
const quiet = async <T>(run: () => Promise<T>): Promise<T> => {
  const w = vi.spyOn(console, "warn").mockImplementation(() => {});
  try {
    return await run();
  } finally {
    w.mockRestore();
  }
};
const result = (p: Promise<unknown>): Promise<unknown> => p.then(() => "ok", (e: unknown) => e);
const persisted = () => vi.stubGlobal("navigator", { storage: { persisted: async () => true } });

function rowsOpened(s: Sc, api: Server): { id: string; doc: ItemDoc }[] {
  const out: { id: string; doc: ItemDoc }[] = [];
  for (const r of api.rows.values()) {
    if (r.vaultId !== s.vaultId || r.deleted || r.blob === null) continue;
    try {
      out.push({ id: r.itemId, doc: s.owner.account.decryptItem(r) });
    } catch {
      /* not openable here */
    }
  }
  return out;
}
const names = (s: Sc, api: Server): string[] => rowsOpened(s, api).map((d) => d.doc.name).sort();
const doubles = (s: Sc, api: Server): string[] => names(s, api).filter((n) => n.split("(conflict").length > 2);
/** What a person sees on the server's rows: [name, password], sorted. */
const view = (s: Sc, api: Server): string[][] => rowsOpened(s, api).map((r) => [r.doc.name, r.doc.login?.password ?? ""]).sort();
const listNames = (st: VaultStore, s: Sc): string[] => st.list().filter((i) => i.vaultId === s.vaultId).map((i) => i.doc.name).sort();
const listView = (st: VaultStore, s: Sc): string[][] =>
  st.list().filter((i) => i.vaultId === s.vaultId).map((i) => [i.doc.name, st.openItem(i.itemId)?.doc.login?.password ?? ""]).sort();
const PEER_COPY = "peer value (conflict 1970-01-01)";

/** The name of a put's document, or null for anything else or a document that cannot be opened. */
function nameOf(s: Sc, m: Mutation): string | null {
  if (m.op !== "put" || !m.item) return null;
  try {
    const row: WireItem = {
      itemId: m.itemId, vaultId: m.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false,
      formatVersion: m.item.formatVersion, attachmentIds: m.item.attachmentIds, blob: m.item.blob,
    };
    return s.owner.account.decryptItem(row).name;
  } catch {
    return null;
  }
}

/** Item edited here offline ("mine") and a new item queued after it; another device saved [peer] over the item at [peerAt]. */
async function setup(peer: ItemDoc = { ...DOC, name: "peer value" }, base: ItemDoc = DOC, mine: ItemDoc = { ...DOC, name: "mine" }, peerAt?: number) {
  const s = await scenario(base);
  const cache = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
  const api = new Server();
  const store = storeFor(s, api, s.member.account, cache);
  api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item], removedGrants: [] });
  await store.sync();
  persisted();
  api.offline = true;
  await store.save(s.itemId, mine, [], undefined, s.vaultId);
  await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
  const [, newRow] = await cache.pending();
  const row = api.rows.get(s.itemId)!;
  const rev = api.rev + 10;
  api.seed({ ...row, rev, updatedAt: peerAt ?? rev, blob: s.owner.account.encryptItem(s.vaultId, s.itemId, peer).blob });
  api.offline = false;
  const isCopy = (m: Mutation): boolean => m.itemId !== s.itemId && m.itemId !== newRow!.itemId;
  return { s, api, cache, store, isCopy };
}
type Setup = Awaited<ReturnType<typeof setup>>;
type Ctx = Pick<Setup, "s" | "api" | "cache">;

async function conflictThenOutage(c: Setup): Promise<Mutation> {
  const push = c.api.pushMutations.bind(c.api);
  let n = 0;
  vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
    if (++n > 1) throw new TypeError("offline");
    return push(ms);
  });
  expect(await quiet(() => onePerPart(() => result(c.store.sync())))).toBeInstanceOf(Error);
  const waiting = (await c.cache.pending()).filter(c.isCopy);
  expect(waiting).toHaveLength(1);
  vi.restoreAllMocks();
  persisted();
  return waiting[0]!;
}

async function reopen(c: Pick<Ctx, "s" | "api">, cacheless = false): Promise<VaultStore> {
  const fresh = await Account.unlock(c.s.member.account.userId, c.s.member.password, c.s.member.keys);
  if (cacheless) return storeFor(c.s, c.api, fresh);
  const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
  const store2 = storeFor(c.s, c.api, fresh, cache2);
  await store2.hydrate();
  return store2;
}

/** Seeds [doc] under [itemId] on the server at a new revision, as another device's save. */
function seedDoc(c: Pick<Ctx, "s" | "api">, itemId: string, doc: ItemDoc, extra: Partial<WireItem> = {}): void {
  const cur = c.api.rows.get(itemId);
  const r = c.api.rev + 1;
  const base: WireItem = cur ?? { itemId, vaultId: c.s.vaultId, rev: r, createdAt: 0, updatedAt: r, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob: null };
  c.api.seed({ ...base, rev: r, updatedAt: r, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, itemId, doc).blob, ...extra });
}
/** Both sides pull again: this browser twice, another device, then each once more. Returns the other device. */
async function bothPullAgain(c: Pick<Ctx, "s" | "api">, st: VaultStore): Promise<VaultStore> {
  await quiet(() => result(st.sync()));
  await quiet(() => result(st.sync()));
  const other = await reopen(c, true);
  await quiet(() => result(other.sync()));
  await quiet(() => result(st.sync()));
  await quiet(() => result(other.sync()));
  return other;
}
/** As [bothPullAgain], and every call's outcome is recorded so a throw shows. */
async function bothPullAgainRecorded(c: Pick<Ctx, "s" | "api">, st: VaultStore, outcomes: unknown[]): Promise<VaultStore> {
  outcomes.push(await quiet(() => result(st.sync())));
  outcomes.push(await quiet(() => result(st.sync())));
  const other = await reopen(c, true);
  outcomes.push(await quiet(() => result(other.sync())));
  outcomes.push(await quiet(() => result(st.sync())));
  outcomes.push(await quiet(() => result(other.sync())));
  return other;
}
/** The copy that the first send made, edited here offline by [here]; another device saved a new password over it at [at]. */
async function copyEditedBothSides(here: (d: ItemDoc) => ItemDoc, at: number) {
  const c = await setup();
  await c.store.sync();
  expect(view(c.s, c.api).map((r) => r[0])).toEqual(["mine", "new item", PEER_COPY]);
  const copy = rowsOpened(c.s, c.api).find((r) => r.doc.name === PEER_COPY)!;
  c.api.offline = true;
  await quiet(() => c.store.save(copy.id, here(copy.doc), [], undefined, c.s.vaultId));
  c.api.offline = false;
  seedDoc(c, copy.id, { ...copy.doc, login: { username: "fam", password: "there" } }, { updatedAt: at });
  return { c, copy };
}
const editPassword = (d: ItemDoc): ItemDoc => ({ ...d, login: { username: "fam", password: "here" } });
const clearMark = (d: ItemDoc): ItemDoc => ({ ...d, name: "peer value" });

const WANT_A = [["mine", "hunter2"], ["new item", "hunter2"], [PEER_COPY, "here"], ["peer value (conflict 2026-01-03)", "there"]].sort();

async function expectSeen(c: Ctx, st: VaultStore, other: VaultStore, want: string[][]): Promise<void> {
  await openAskGrace(st);
  await openAskGrace(other);
  expect(view(c.s, c.api)).toEqual(want);
  expect(listView(st, c.s)).toEqual(want);
  expect(listView(other, c.s)).toEqual(want);
  expect(doubles(c.s, c.api)).toEqual([]);
  expect([...c.api.rows.values()].filter((r) => r.conflict)).toEqual([]);
}
/** As [expectSeen], and every recorded outcome was a success and nothing waits in the queue. */
async function expectSeenAndSettled(c: Ctx, st: VaultStore, other: VaultStore, want: string[][], outcomes: unknown[]): Promise<void> {
  expect(outcomes.every((o) => o === "ok")).toBe(true);
  await expectSeen(c, st, other, want);
  expect(await c.cache.pending()).toEqual([]);
}

/** The plain road with the other device's value saved at [at]: the displaced value's kept name. */
async function plainRoadName(at: number): Promise<{ outcomes: unknown[]; v: string[][] }> {
  const c = await setup(undefined, undefined, undefined, at);
  const outcomes = [await quiet(() => result(c.store.sync())), await quiet(() => result(c.store.sync()))];
  return { outcomes, v: view(c.s, c.api) };
}

describe("conflict copies against hostile and racing servers", () => {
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

  // ---- a waiting copy whose derived id is taken when it is sent ----
  for (const reload of [false, true]) {
    it(`another device's own copy takes the id while the copy waits, then each side pulls again${reload ? " (after a reload)" : ""}`, async () => {
      const c = await setup();
      await conflictThenOutage(c);
      const other = await reopen(c, true);
      await quiet(() => other.sync()); // its pull finds the item marked with no copy there, copies the live value
      expect(names(c.s, c.api)).toEqual(["mine", "mine (conflict 1970-01-01)"]);
      const st = reload ? await reopen(c) : c.store;
      await st.sync();
      await st.sync();
      const want = ["mine", "new item", PEER_COPY];
      expect(names(c.s, c.api)).toEqual(want);
      await other.sync();
      await st.sync();
      await other.sync();
      expect(names(c.s, c.api)).toEqual(want);
      expect(listNames(st, c.s)).toEqual(want);
      expect(listNames(other, c.s)).toEqual(want);
      expect(await c.cache.pending()).toEqual([]);
      expect([...c.api.rows.values()].filter((r) => r.conflict)).toEqual([]);
    });
  }

  // ---- the copy's id holds a version of the peer copy that differs from it in one thing ----
  const variants: [string, (d: ItemDoc) => ItemDoc, (d: ItemDoc) => boolean][] = [
    ["a favourite mark", (d) => ({ ...d, favorite: true }), (d) => d.favorite === true],
    ["a password history", (d) => ({ ...d, login: { ...d.login, passwordHistory: [{ password: "old", retiredAt: 5 }] } }), (d) => d.login?.passwordHistory?.length === 1],
    ["the order of the addresses", (d) => ({ ...d, login: { ...d.login, uris: ["b", "a"] } }), (d) => d.login?.uris?.[0] === "b"],
    ["the notes", (d) => ({ ...d, notes: "x" }), (d) => d.notes === "x"],
  ];
  for (const [what, edit, found] of variants) {
    it(`the id holds the peer copy changed in ${what}: that version is still somewhere afterwards`, async () => {
      const peer: ItemDoc = { ...DOC, name: "peer value", login: { username: "fam", password: "hunter2", uris: ["a", "b"] } };
      const c = await setup(peer);
      const waiting = await conflictThenOutage(c);
      const ownCopy = c.s.member.account.decryptItem({ itemId: waiting.itemId, vaultId: waiting.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: waiting.item!.formatVersion, attachmentIds: waiting.item!.attachmentIds, blob: waiting.item!.blob });
      expect(ownCopy.name).toBe(PEER_COPY);
      seedDoc(c, waiting.itemId, ownCopy); // another tab's send of the same copy
      seedDoc(c, waiting.itemId, edit(ownCopy)); // the person's change of it on another device
      await quiet(() => c.store.sync());
      await quiet(() => c.store.sync());
      expect(doubles(c.s, c.api)).toEqual([]);
      expect(rowsOpened(c.s, c.api).some((r) => found(r.doc))).toBe(true);
    });
  }

  // ---- a person's own edit of a copy, and an item named with the mark by hand ----
  it("an item a person named with the mark, edited here and on another device: both kept and told apart by name", async () => {
    const hand: ItemDoc = { ...DOC, name: "Trip (conflict 2026-01-01)" };
    const c = await setup({ ...hand, login: { username: "fam", password: "there" } }, hand, { ...hand, login: { username: "fam", password: "here" } });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const all = rowsOpened(c.s, c.api);
    expect(all.map((r) => r.doc.login?.password).sort()).toEqual(["here", "hunter2", "there"]);
    expect(new Set(names(c.s, c.api)).size).toBe(names(c.s, c.api).length);
  });

  it("the mark cleared here while the copy is edited on another device: no name with two marks", async () => {
    const c = await setup();
    await c.store.sync();
    const copy = rowsOpened(c.s, c.api).find((r) => r.doc.name === PEER_COPY)!;
    c.api.offline = true;
    await quiet(() => c.store.save(copy.id, { ...copy.doc, name: "peer value" }, [], undefined, c.s.vaultId));
    c.api.offline = false;
    seedDoc(c, copy.id, { ...copy.doc, login: { username: "fam", password: "there" } });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(rowsOpened(c.s, c.api).some((r) => r.doc.login?.password === "there")).toBe(true);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  // ---- a value under the copy's id that cannot be opened here ----
  async function unopenableAtId(c: Setup): Promise<{ copyId: string; blob: string }> {
    const flagged = c.api.rows.get(c.s.itemId)!;
    const copyId = await conflictCopyId(c.s.itemId, flagged.rev);
    const flaggedDoc = c.s.owner.account.decryptItem(flagged);
    const r1 = c.api.rev + 1;
    const blob = c.s.owner.account.encryptItem(c.s.vaultId, copyId, { ...flaggedDoc, name: "newer device's value" }).blob;
    c.api.seed({ ...flagged, itemId: copyId, rev: r1, updatedAt: r1, conflict: false, blob, formatVersion: 99 });
    c.api.seed({ ...flagged, rev: r1 + 1, updatedAt: r1 + 1, conflict: false });
    return { copyId, blob };
  }
  it("an unopenable value under the copy's id is put back, the copy goes under another id, and each side's pulls end", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const { copyId, blob } = await unopenableAtId(c);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const pushes = c.api.pushCount;
    const other = await reopen(c, true);
    await quiet(() => other.sync());
    await quiet(() => c.store.sync());
    await quiet(() => other.sync());
    await quiet(() => c.store.sync());
    const there = c.api.rows.get(copyId)!;
    expect([there.deleted, there.formatVersion, there.blob]).toEqual([false, 99, blob]);
    expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
    expect(c.api.pushCount - pushes).toBeLessThanOrEqual(2);
    expect(await c.cache.pending()).toEqual([]);
  });
  it("two tabs without the lock both meet the unopenable value: it is kept, one mark, and the sends end", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const { blob } = await unopenableAtId(c);
    const store2 = await reopen(c);
    await Promise.all([quiet(() => result(c.store.sync())), quiet(() => result(store2.sync()))]);
    for (let i = 0; i < 3; i++) {
      await quiet(() => result(c.store.sync()));
      await quiet(() => result(store2.sync()));
    }
    const before = c.api.pushCount;
    await quiet(() => c.store.sync());
    await quiet(() => store2.sync());
    expect([...c.api.rows.values()].some((r) => r.blob === blob && !r.deleted)).toBe(true);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(names(c.s, c.api).filter((n) => n.startsWith("peer value"))).toEqual([PEER_COPY]);
    expect(c.api.pushCount - before).toBeLessThanOrEqual(2);
  });

  // ---- the name of a value a conflict displaced, on another day ----
  it("a copy edited here and on another device on a later day: four items, the displaced one under its own date", async () => {
    const { c } = await copyEditedBothSides(editPassword, DAY3);
    const other = await bothPullAgain(c, c.store);
    await expectSeen(c, c.store, other, WANT_A);
  });

  it("an item a person named with the mark, edited here and on another device on a later day: told apart by name", async () => {
    const hand: ItemDoc = { ...DOC, name: "Trip (conflict 2026-01-01)" };
    const c = await setup({ ...hand, login: { username: "fam", password: "there" } }, hand, { ...hand, login: { username: "fam", password: "here" } }, DAY3);
    const other = await bothPullAgain(c, c.store);
    await expectSeen(c, c.store, other, [["Trip (conflict 2026-01-01)", "here"], ["Trip (conflict 2026-01-03)", "there"], ["new item", "hunter2"]].sort());
  });

  it("the mark cleared here while the copy is edited on another device on a later day: one mark, of the displaced date", async () => {
    const { c } = await copyEditedBothSides(clearMark, DAY3);
    const other = await bothPullAgain(c, c.store);
    await expectSeen(c, c.store, other, [["mine", "hunter2"], ["new item", "hunter2"], ["peer value", "hunter2"], ["peer value (conflict 2026-01-03)", "there"]].sort());
  });

  it("two tabs meet the same conflict of a copy's edit: one kept item, one name", async () => {
    const { c } = await copyEditedBothSides(editPassword, DAY3);
    const store2 = await reopen(c);
    await Promise.all([quiet(() => result(c.store.sync())), quiet(() => result(store2.sync()))]);
    await quiet(() => result(store2.sync()));
    const other = await bothPullAgain(c, c.store);
    await quiet(() => result(store2.sync()));
    await expectSeen(c, c.store, other, WANT_A);
    await openAskGrace(store2);
    expect(listView(store2, c.s)).toEqual(WANT_A);
  });

  for (const lost of ["the conflict answer", "the kept value's answer"] as const) {
    it(`${lost} is lost, the page reloaded, sent again: one kept item, one name`, async () => {
      const { c, copy } = await copyEditedBothSides(editPassword, DAY3);
      const known = new Set(c.api.rows.keys());
      const push = c.api.pushMutations.bind(c.api);
      let thrown = false;
      vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
        const r = await push(ms);
        const hit = ms.some((m) => (lost === "the conflict answer" ? m.itemId === copy.id : m.baseItemRev === 0 && !known.has(m.itemId)));
        if (!thrown && hit) {
          thrown = true;
          throw new TypeError("answer lost");
        }
        return r;
      });
      await quiet(() => result(c.store.sync()));
      expect(thrown).toBe(true);
      vi.restoreAllMocks();
      persisted();
      const st = await reopen(c);
      const other = await bothPullAgain(c, st);
      await expectSeen(c, st, other, WANT_A);
    });
  }

  // ---- a displaced value dated beyond what a date can hold ----
  it("a copy's edit displaces a value dated in a year above 9999: it is kept", async () => {
    const { c } = await copyEditedBothSides(editPassword, EXT);
    await bothPullAgain(c, c.store);
    expect(view(c.s, c.api).some((r) => r[1] === "there")).toBe(true);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("a copy's edit displaces a value dated beyond a Date: kept under its name as it is, after a reload and a pull by each side", async () => {
    const { c } = await copyEditedBothSides(editPassword, BIG);
    const outcomes: unknown[] = [await quiet(() => result(c.store.sync())), await quiet(() => result(c.store.sync()))];
    const st = await reopen(c);
    const other = await bothPullAgainRecorded(c, st, outcomes);
    await expectSeenAndSettled(c, st, other, [["mine", "hunter2"], ["new item", "hunter2"], [PEER_COPY, "here"], [PEER_COPY, "there"]].sort(), outcomes);
  });

  it("the plain road displaces a value dated beyond a Date: kept under its name as it is, after a reload and a pull by each side", async () => {
    const { c } = await copyEditedBothSides(clearMark, BIG);
    const outcomes: unknown[] = [await quiet(() => result(c.store.sync())), await quiet(() => result(c.store.sync()))];
    const st = await reopen(c);
    const other = await bothPullAgainRecorded(c, st, outcomes);
    await expectSeenAndSettled(c, st, other, [["mine", "hunter2"], ["new item", "hunter2"], ["peer value", "hunter2"], [PEER_COPY, "there"]].sort(), outcomes);
  });

  it("the pull's own copy of a flagged item dated beyond a Date: kept under its name, after a reload and a pull by each side", async () => {
    const s = await scenario({ ...DOC, name: "flagged" });
    const cache = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
    const api = new Server();
    const store = storeFor(s, api, s.member.account, cache);
    persisted();
    api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [{ ...s.item, conflict: true, updatedAt: BIG }], removedGrants: [] });
    const c: Ctx = { s, api, cache };
    const outcomes: unknown[] = [await quiet(() => result(store.sync())), await quiet(() => result(store.sync()))];
    const st = await reopen(c);
    const other = await bothPullAgainRecorded(c, st, outcomes);
    await expectSeenAndSettled(c, st, other, [["flagged", "hunter2"], ["flagged", "hunter2"]], outcomes);
  });

  it("the edge of the date guard on the plain road: the last millisecond of 9999 keeps its mark, later dates keep none", async () => {
    const last = await plainRoadName(LAST_MS_9999);
    const first = await plainRoadName(FIRST_MS_10000);
    const max = await plainRoadName(MAX_DATE);
    const over = await plainRoadName(MAX_DATE + 1);
    for (const r of [last, first, max, over]) expect(r.outcomes).toEqual(["ok", "ok"]);
    expect(last.v).toEqual([["mine", "hunter2"], ["new item", "hunter2"], ["peer value (conflict 9999-12-31)", "hunter2"]]);
    for (const r of [first, max, over]) expect(r.v).toEqual([["mine", "hunter2"], ["new item", "hunter2"], ["peer value", "hunter2"]]);
  });

  it("a value kept without a mark (dated beyond a Date), then edited here and on another device on an ordinary day: one mark, no value lost", async () => {
    const c = await setup(undefined, undefined, undefined, BIG);
    await quiet(() => c.store.sync());
    const kept = rowsOpened(c.s, c.api).find((r) => r.doc.name === "peer value" && r.id !== c.s.itemId)!;
    expect(kept).toBeDefined();
    c.api.offline = true;
    await quiet(() => c.store.save(kept.id, editPassword(kept.doc), [], undefined, c.s.vaultId));
    c.api.offline = false;
    seedDoc(c, kept.id, { ...kept.doc, login: { username: "fam", password: "there" } }, { updatedAt: DAY3 });
    const outcomes: unknown[] = [await quiet(() => result(c.store.sync()))];
    const st = await reopen(c);
    const other = await bothPullAgainRecorded(c, st, outcomes);
    await expectSeenAndSettled(c, st, other, [["mine", "hunter2"], ["new item", "hunter2"], ["peer value", "here"], ["peer value (conflict 2026-01-03)", "there"]].sort(), outcomes);
  });

  // ---- the direct roads keep a displaced value when the send of its copy fails ----
  const OTHER = "other device's value";
  const OTHER_COPY = `${OTHER} (conflict 1970-01-01)`;

  /** A row of the vault named [name] under a fresh id. */
  function rowNamed(s: Sc, name: string, rev = 4): WireItem {
    const id = s.owner.account.newItemId();
    return { ...s.item, itemId: id, rev, blob: s.owner.account.encryptItem(s.vaultId, id, { ...DOC, name }).blob };
  }

  async function markedItem(queue: boolean, extra: WireItem[] = []) {
    const s = await scenario({ ...DOC, name: "flagged" });
    const api = new Server();
    const cache = queue ? ((await openVaultCache(s.member.account.userId)) as IdbVaultCache) : undefined;
    if (queue) persisted();
    const store = storeFor(s, api, s.member.account, cache);
    api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [{ ...s.item, conflict: true }, ...extra], removedGrants: [] });
    return { s, api, cache, store };
  }

  async function itemsThere(queue: boolean, n = 1) {
    const s = await scenario();
    const api = new Server();
    const cache = queue ? ((await openVaultCache(s.member.account.userId)) as IdbVaultCache) : undefined;
    if (queue) persisted();
    const store = storeFor(s, api, s.member.account, cache);
    const there = Array.from({ length: n }, (_, i) => rowNamed(s, n === 1 ? "there" : `there${i + 1}`));
    api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item, ...there], removedGrants: [] });
    await store.sync();
    return { s, api, cache, store, there };
  }

  /** Another device saves OTHER before the first push when [otherSaves]; a push holding [copy] fails. */
  function answers(c: { s: Sc; api: Server }, o: { otherSaves: boolean; copy: string; fail: () => Error }) {
    const push = c.api.pushMutations.bind(c.api);
    const state = { failing: true, sends: 0 };
    let saved = !o.otherSaves;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (++state.sends > 60) throw new Error("sent without end");
      if (!saved) {
        saved = true;
        const row = c.api.rows.get(c.s.itemId)!;
        const rev = c.api.rev + 1;
        c.api.seed({ ...row, rev, updatedAt: rev, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, c.s.itemId, { ...DOC, name: OTHER }).blob });
      }
      if (state.failing && ms.some((m) => nameOf(c.s, m) === o.copy)) throw o.fail();
      return push(ms);
    });
    return state;
  }

  const noConnection = (): Error => new TypeError("offline");
  const serverError = (): Error => new ApiError(503, "unavailable", "transient");
  const AFTER_MARK = ["flagged", "flagged (conflict 1970-01-01)", OTHER_COPY];

  it("the pull's clear-flag send with a kept queue: the copy's send fails with a 5xx, then a reload; one copy", async () => {
    const c = await markedItem(true);
    answers(c, { otherSaves: true, copy: OTHER_COPY, fail: serverError });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect(names(c.s, c.api)).not.toContain(OTHER_COPY);
    expect((await c.cache!.pending()).filter((m) => nameOf(c.s, m) === OTHER_COPY)).toHaveLength(1);
    vi.restoreAllMocks();
    persisted();
    const st = await reopen(c);
    await quiet(() => st.sync());
    await quiet(() => st.sync());
    expect(names(c.s, c.api)).toEqual(AFTER_MARK);
    expect(listNames(st, c.s)).toEqual(AFTER_MARK);
    expect(await c.cache!.pending()).toEqual([]);
  });

  it("copying items into a vault without a queue: the copy's send fails with a 5xx, the call resolves, then one copy", async () => {
    const c = await itemsThere(false);
    const st = answers(c, { otherSaves: false, copy: "there (conflict 1970-01-01)", fail: serverError });
    expect(await quiet(() => result(c.store.importDocs([{ itemId: c.there[0]!.itemId, doc: { ...DOC, name: "imported" } }], undefined, c.s.vaultId)))).toBe("ok");
    expect(names(c.s, c.api)).toEqual(["Shared login", "imported"]);
    st.failing = false;
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const after = ["Shared login", "imported", "there (conflict 1970-01-01)"];
    expect(names(c.s, c.api)).toEqual(after);
    expect(listNames(c.store, c.s)).toEqual(after);
  });

  it("copying items into a vault with a kept queue and no connection to the copy: the call's answer is recorded, then a reload sends one copy", async () => {
    const c = await itemsThere(true);
    answers(c, { otherSaves: false, copy: "there (conflict 1970-01-01)", fail: noConnection });
    const r = await quiet(() => result(c.store.importDocs([{ itemId: c.there[0]!.itemId, doc: { ...DOC, name: "imported" } }], undefined, c.s.vaultId)));
    expect(r).toBeInstanceOf(TypeError);
    expect(names(c.s, c.api)).toEqual(["Shared login", "imported"]);
    expect((await c.cache!.pending()).filter((m) => nameOf(c.s, m) === "there (conflict 1970-01-01)")).toHaveLength(1);
    vi.restoreAllMocks();
    persisted();
    const st = await reopen(c);
    await quiet(() => st.sync());
    await quiet(() => st.sync());
    const after = ["Shared login", "imported", "there (conflict 1970-01-01)"];
    expect(names(c.s, c.api)).toEqual(after);
    expect(listNames(st, c.s)).toEqual(after);
    expect(await c.cache!.pending()).toEqual([]);
  });

  it("a held copy's own send conflicts and the value it displaced is held, then its first send fails with a 5xx: kept, made once", async () => {
    const c = await markedItem(false);
    const st = answers(c, { otherSaves: true, copy: OTHER_COPY, fail: noConnection });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    const main = c.api.rows.get(c.s.itemId)!;
    const copyId = await conflictCopyId(c.s.itemId, main.rev);
    const rev = c.api.rev + 1;
    c.api.seed({ ...main, itemId: copyId, rev, updatedAt: rev, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, copyId, { ...DOC, name: "edited" }).blob });
    vi.restoreAllMocks();
    const push = c.api.pushMutations.bind(c.api);
    let editedFails = 1;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (++st.sends > 60) throw new Error("sent without end");
      if (editedFails > 0 && ms.some((m) => nameOf(c.s, m) === "edited")) {
        editedFails--;
        throw serverError();
      }
      return push(ms);
    });
    await quiet(() => c.store.sync()); // the held copy is sent; it conflicts; "edited" is held
    await quiet(() => c.store.sync()); // "edited"'s send fails with the 5xx
    expect(editedFails).toBe(0);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const after = ["edited", ...AFTER_MARK];
    expect(names(c.s, c.api)).toEqual(after);
    expect(listNames(c.store, c.s)).toEqual(after);
  });

  // One answer holds a conflict, a denied change, then a second conflict.
  for (const queue of [false, true]) {
    it(`one answer with a conflict, a denied change and a second conflict (queue ${queue}): both values kept, the denied row named`, async () => {
      const c = await itemsThere(queue, 2);
      const deniedId = c.s.owner.account.newItemId();
      const push = c.api.pushMutations.bind(c.api);
      vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
        const answer = await push(ms.filter((m) => m.itemId !== deniedId));
        const byId = new Map(answer.results.map((r) => [r.mutationId, r]));
        return { rev: answer.rev, results: ms.map((m) => (m.itemId === deniedId ? { mutationId: m.mutationId, status: "denied" as const } : byId.get(m.mutationId)!)) };
      });
      // An import names a denied row itself instead of failing the rows the server took.
      const answered = await quiet(() =>
        c.store.importDocs(
          [
            { itemId: c.there[0]!.itemId, doc: { ...DOC, name: "imported1" } },
            { itemId: deniedId, doc: { ...DOC, name: "refused" } },
            { itemId: c.there[1]!.itemId, doc: { ...DOC, name: "imported2" } },
          ],
          undefined,
          c.s.vaultId,
        ),
      );
      expect(answered.taken).toEqual([c.there[0]!.itemId, c.there[1]!.itemId]);
      expect(answered.refused).toEqual([deniedId]);
      vi.restoreAllMocks();
      if (queue) persisted();
      await quiet(() => c.store.sync());
      await quiet(() => c.store.sync());
      const after = ["Shared login", "imported1", "imported2", "there1 (conflict 1970-01-01)", "there2 (conflict 1970-01-01)"];
      expect(names(c.s, c.api)).toEqual(after);
      expect(listNames(c.store, c.s)).toEqual(after);
    });
  }

  // A server answers every copy's put with a conflict and a displaced value of another genuine row of the vault
  // (the one whose content differs from the put's), under a fresh winning revision.
  for (const queue of [true, false]) {
    it(`a server answers every copy with a conflict (queue ${queue}): the sends of one call are bounded`, async () => {
      const c = await markedItem(queue);
      const alpha = rowNamed(c.s, "alpha");
      const beta = rowNamed(c.s, "beta");
      c.api.queue[0]!.items.push(alpha, beta);
      const push = c.api.pushMutations.bind(c.api);
      let sends = 0;
      let saved = false;
      const CAP = 80;
      vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
        if (++sends > CAP) throw new Error("sent without end");
        if (!saved) {
          saved = true;
          const row = c.api.rows.get(c.s.itemId)!;
          const rev = c.api.rev + 1;
          c.api.seed({ ...row, rev, updatedAt: rev, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, c.s.itemId, { ...DOC, name: OTHER }).blob });
        }
        if (ms.some((m) => m.itemId === c.s.itemId)) return push(ms);
        return {
          rev: ++c.api.rev,
          results: ms.map((m) => {
            const n = nameOf(c.s, m) ?? "";
            const shown = n.startsWith("alpha") ? beta : alpha;
            return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: ++c.api.rev, serverItem: shown };
          }),
        };
      });
      const perSync: number[] = [];
      for (let i = 0; i < 3; i++) {
        const before = sends;
        await quiet(() => result(c.store.sync()));
        perSync.push(sends - before);
        if (sends > CAP) break;
      }
      expect(sends).toBeLessThanOrEqual(CAP);
      expect(Math.max(...perSync)).toBeLessThan(20);
    });
  }

  // ---- a server that answers every copy with a conflict and a new displaced value each time ----
  interface HeldLike { displaced: { item: WireItem }; mutationId: string }
  const heldOf = (st: VaultStore): HeldLike[] => (st as unknown as { unmadeConflictCopies: HeldLike[] }).unmadeConflictCopies;
  const hNum = (n: string | null | undefined): number | null => {
    const m = n == null ? null : /^h(\d+)(?: \(conflict|$)/.exec(n);
    return m ? Number(m[1]) : null;
  };

  /**
   * Every put of a conflict copy is applied, then answered "conflict" with a NEW displaced value h1, h2, ... (sealed under
   * the copy's own id, as a row the copy overwrote). With [deny], every second such put is answered "denied" instead.
   */
  function hostile(c: Setup, deny = false) {
    const push = c.api.pushMutations.bind(c.api);
    const st = { hostile: true, calls: 0, mutations: 0, copyPuts: 0, n: 0, k: 0, denials: 0, conflictsById: new Map<string, number>(), sentById: new Map<string, number>() };
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (++st.calls > 200) throw new Error("sent without end");
      st.mutations += ms.length;
      for (const m of ms) {
        st.sentById.set(m.mutationId, (st.sentById.get(m.mutationId) ?? 0) + 1);
        if (c.isCopy(m)) st.copyPuts++;
      }
      const answer = await push(ms);
      const results = answer.results.map((r, i) => {
        const m = ms[i]!;
        if (st.hostile && c.isCopy(m) && m.op === "put") {
          st.k++;
          if (deny && st.k % 2 === 0) {
            st.denials++;
            return { mutationId: r.mutationId, status: "denied" as const };
          }
          const name = `h${++st.n}`;
          const blob = c.s.owner.account.encryptItem(c.s.vaultId, m.itemId, { ...DOC, name, login: { username: "x", password: name } }).blob;
          const newItemRev = r.newItemRev ?? ++c.api.rev;
          const shown: WireItem = { itemId: m.itemId, vaultId: m.vaultId, rev: newItemRev - 1, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: 1, attachmentIds: [], blob };
          st.conflictsById.set(m.mutationId, (st.conflictsById.get(m.mutationId) ?? 0) + 1);
          return { mutationId: r.mutationId, status: "conflict" as const, newItemRev, serverItem: shown };
        }
        if (r.status === "conflict") st.conflictsById.set(m.mutationId, (st.conflictsById.get(m.mutationId) ?? 0) + 1);
        return r;
      });
      return { rev: answer.rev, results };
    });
    return st;
  }
  type H = ReturnType<typeof hostile>;

  /** One sync, counted: sends of each change, and the bound "the changes it started with plus the copies those made". */
  async function countedSync(c: Setup, h: H, st: VaultStore) {
    const startIds = new Set([...(await c.cache.pending()).map((m) => m.mutationId), ...heldOf(st).map((x) => x.mutationId)]);
    const before = { calls: h.calls, mutations: h.mutations, copyPuts: h.copyPuts, sent: new Map(h.sentById), conflicts: new Map(h.conflictsById) };
    const r = await quiet(() => result(st.sync()));
    let madeFromStart = 0;
    for (const id of startIds) madeFromStart += (h.conflictsById.get(id) ?? 0) - (before.conflicts.get(id) ?? 0);
    let maxPerId = 0;
    for (const [id, n] of h.sentById) maxPerId = Math.max(maxPerId, n - (before.sent.get(id) ?? 0));
    return { r: r === "ok" ? "ok" : String(r), calls: h.calls - before.calls, mutations: h.mutations - before.mutations, copyPuts: h.copyPuts - before.copyPuts, start: startIds.size, madeFromStart, maxPerId };
  }

  /**
   * The displaced values h1..hN found in a place (a row on the server, a row of the queue, or held in memory), each as
   * often as it is found: a value is kept in one place, or is in history only and said once.
   */
  async function placesOfDisplaced(c: Setup, st: VaultStore): Promise<number[]> {
    const found: number[] = [];
    for (const d of rowsOpened(c.s, c.api)) {
      const n = hNum(d.doc.name);
      if (n !== null) found.push(n);
    }
    for (const m of await c.cache.pending()) {
      const n = hNum(nameOf(c.s, m));
      if (n !== null) found.push(n);
    }
    for (const x of heldOf(st)) {
      let nm: string | null = null;
      try {
        nm = c.s.owner.account.decryptItem(x.displaced.item).name;
      } catch {
        /* not openable */
      }
      const n = hNum(nm);
      if (n !== null) found.push(n);
    }
    return found.sort((a, b) => a - b);
  }
  const oneToN = (n: number): number[] => Array.from({ length: n }, (_, i) => i + 1);

  it("a new displaced value at every copy's put, over five syncs, then a reload and an honest server: no value lost, every send bounded", async () => {
    const c = await setup();
    const h = hostile(c);
    for (let i = 1; i <= 5; i++) {
      const o = await countedSync(c, h, c.store);
      expect(o.r).toBe("ok");
      expect(o.maxPerId).toBeLessThanOrEqual(1);
      expect(o.mutations).toBeLessThanOrEqual(o.start + o.madeFromStart + 1); // +1: the pull's put that clears the mark
      expect(o.copyPuts).toBeLessThanOrEqual(o.start + o.madeFromStart);
      // No value lost: each value the server said was displaced is kept (server, queue or memory), or is in history and
      // said once.
      expect(await placesOfDisplaced(c, c.store)).toEqual([1]);
    }
    expect(h.n).toBe(2);
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
    const waitingBefore = (await c.cache.pending()).filter(c.isCopy).map((m) => m.mutationId);
    expect(waitingBefore).toHaveLength(0);
    h.hostile = false;
    const copyPutsBefore = h.copyPuts;
    const st = await reopen(c);
    await countedSync(c, h, st);
    await countedSync(c, h, st);
    expect(h.copyPuts - copyPutsBefore).toBe(0); // no copy put after the reload
    expect(await placesOfDisplaced(c, st)).toEqual([1]);
    expect(await c.cache.pending()).toEqual([]);
    expect(Math.max(...h.sentById.values())).toBe(1);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
  });

  it("a new displaced value at every copy's put with a denial between conflicts, over five syncs: no value lost, every sync bounded", async () => {
    const c = await setup();
    const h = hostile(c, true);
    for (let i = 1; i <= 5; i++) {
      const o = await countedSync(c, h, c.store);
      expect(o.maxPerId).toBeLessThanOrEqual(1);
      expect(o.copyPuts).toBeLessThanOrEqual(o.start + o.madeFromStart);
      expect(o.calls).toBeLessThanOrEqual(10);
      expect(await placesOfDisplaced(c, c.store)).toEqual(oneToN(h.n));
    }
  });

  // ---- what a copy kept, or a copy moved under another id, is never kept or moved again ----
  /**
   * Every put of a copy, and of what a copy kept or moved, is applied and answered "conflict" with a new displaced value:
   * [doc](n) for the n-th such answer, or a value of a newer format that does not open here where it gives null.
   */
  function conflictAtEveryCopyPut(c: Setup, doc: (n: number) => ItemDoc | null) {
    const push = c.api.pushMutations.bind(c.api);
    const st = { n: 0, calls: 0, putsByItem: new Map<string, number>() };
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (++st.calls > 100) throw new Error("sent without end");
      const answer = await push(ms);
      const results = answer.results.map((r, i) => {
        const m = ms[i]!;
        if (!c.isCopy(m) || m.op !== "put") return r;
        st.putsByItem.set(m.itemId, (st.putsByItem.get(m.itemId) ?? 0) + 1);
        const d = doc(++st.n);
        const blob = c.s.owner.account.encryptItem(c.s.vaultId, m.itemId, d ?? { ...DOC, name: "newer device's value" }).blob;
        const newItemRev = r.newItemRev ?? ++c.api.rev;
        const shown: WireItem = { itemId: m.itemId, vaultId: m.vaultId, rev: newItemRev - 1, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: d === null ? 99 : 1, attachmentIds: [], blob };
        return { mutationId: r.mutationId, status: "conflict" as const, newItemRev, serverItem: shown };
      });
      return { rev: answer.rev, results };
    });
    return st;
  }
  const valueN = (name: string, n: number): ItemDoc => ({ ...DOC, name, login: { username: "x", password: `pw-${n}` } });
  /** Five syncs, then two more that send nothing and leave nothing waiting; the notices of a value saved over a change. */
  async function untilTheSendsEnd(c: Setup, st: ReturnType<typeof conflictAtEveryCopyPut>) {
    for (let i = 0; i < 5; i++) await quiet(() => result(c.store.sync()));
    const answered = st.n;
    await quiet(() => result(c.store.sync()));
    await quiet(() => result(c.store.sync()));
    expect(st.n).toBe(answered);
    expect(await c.cache.pending()).toEqual([]);
    return c.store.notices().filter((x) => (x.kind as string) === "saved-over-change");
  }

  it("a server that answers every copy's put with a conflict: one keep per copy, the sends end, one line names the kept item", async () => {
    const c = await setup();
    const st = conflictAtEveryCopyPut(c, (n) => valueN(`v${n}`, n));
    const said = await untilTheSendsEnd(c, st);
    expect(st.n).toBe(2); // the copy's own put, then the put of the value it kept, which is never kept again
    expect([...st.putsByItem.values()]).toEqual([1, 1]);
    expect(said.map((x) => [x.parkedCount, x.itemName, x.vaultName])).toEqual([[1, "v1", "Family"]]);
  });

  it("the same, and the kept value has no name: the one line names no item", async () => {
    const c = await setup();
    const st = conflictAtEveryCopyPut(c, (n) => valueN(n === 1 ? "" : `v${n}`, n));
    const said = await untilTheSendsEnd(c, st);
    expect(st.n).toBe(2);
    expect(said.map((x) => [x.parkedCount, x.itemName ?? "", x.vaultName])).toEqual([[1, "", "Family"]]);
  });

  for (const [what, second] of [
    ["the value it put", (): ItemDoc | null => valueN("v1", 1)],
    ["a value that does not open", (): ItemDoc | null => null],
  ] as const) {
    it(`a kept value's own put displaced ${what}: it ends as landed, and nothing is said`, async () => {
      const c = await setup();
      const st = conflictAtEveryCopyPut(c, (n) => (n === 1 ? valueN("v1", 1) : second()));
      const said = await untilTheSendsEnd(c, st);
      expect(st.n).toBe(2);
      expect(said).toEqual([]);
    });
  }

  it("a copy moved under another id (its id held a value that does not open): neither the moved copy nor the put back moves again", async () => {
    const c = await setup();
    const st = conflictAtEveryCopyPut(c, (n) => (n === 1 ? null : valueN(`v${n}`, n)));
    const said = await untilTheSendsEnd(c, st);
    expect(st.n).toBe(3); // the copy's put; then the moved copy's put and the put back, each answered once
    expect(said.map((x) => [x.parkedCount, x.vaultName])).toEqual([[2, "Family"]]);
  });

  it("the queue refuses every copy (held in memory): each sync ends, no value lost, then an honest server", async () => {
    const c = await setup();
    const enqueue = c.cache.enqueue.bind(c.cache);
    vi.spyOn(c.cache, "enqueue").mockImplementation(async (m) => (c.isCopy(m) ? false : enqueue(m)));
    const h = hostile(c);
    for (let i = 1; i <= 5; i++) {
      const o = await countedSync(c, h, c.store);
      expect(o.r).toBe("ok");
      expect(o.calls).toBeLessThanOrEqual(12);
      expect(await placesOfDisplaced(c, c.store)).toEqual([1]);
    }
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
    h.hostile = false;
    await countedSync(c, h, c.store);
    await countedSync(c, h, c.store);
    expect(heldOf(c.store)).toHaveLength(0);
    expect(await placesOfDisplaced(c, c.store)).toEqual([1]);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
  });

  it("another device's edited copy takes the derived id between the part and the copy's send: both kept, nothing waits", async () => {
    const c = await setup();
    const push = c.api.pushMutations.bind(c.api);
    let seeded = false;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      const answer = await push(ms);
      if (!seeded && ms.some((m) => m.itemId === c.s.itemId)) {
        seeded = true;
        const flagged = c.api.rows.get(c.s.itemId)!;
        expect(flagged.conflict).toBe(true);
        const copyId = await conflictCopyId(c.s.itemId, flagged.rev);
        const r1 = c.api.rev + 1;
        const edit: ItemDoc = { ...DOC, name: "mine (conflict 2026-01-02)", login: { username: "fam", password: "edited there" } };
        c.api.seed({ ...flagged, itemId: copyId, rev: r1, updatedAt: r1, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, copyId, edit).blob });
        c.api.seed({ ...flagged, rev: r1 + 1, updatedAt: r1 + 1, conflict: false });
      }
      return answer;
    });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(seeded).toBe(true);
    expect(names(c.s, c.api)).toEqual(["mine", "mine (conflict 2026-01-02)", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(await c.cache.pending()).toEqual([]);
  });

  it("another tab sends the same copy between its queuing and this drain's send: one copy, nothing waits", async () => {
    const c = await setup();
    const enqueue = c.cache.enqueue.bind(c.cache);
    let seeded = false;
    vi.spyOn(c.cache, "enqueue").mockImplementation(async (m) => {
      const ok = await enqueue(m);
      if (!seeded && c.isCopy(m) && m.item) {
        seeded = true;
        const rev = c.api.rev + 1;
        c.api.seed({ itemId: m.itemId, vaultId: m.vaultId, rev, createdAt: 0, updatedAt: rev, deleted: false, conflict: false, formatVersion: m.item.formatVersion, attachmentIds: m.item.attachmentIds, blob: m.item.blob });
      }
      return ok;
    });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(seeded).toBe(true);
    expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(await c.cache.pending()).toEqual([]);
  });
});
