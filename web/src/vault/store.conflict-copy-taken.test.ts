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
import { type FakeRole, FakeSharedLogs } from "./fakesharedlogs.testkit";
import { IdbVaultCache, openVaultCache, type VaultCache } from "./idbcache";
import { clearRestoreStop, resetRestoreStopHoldsForTest } from "./restorestop";
import { conflictCopyId, type ItemWire, VaultStore } from "./store";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

// A conflict copy waits in the kept queue while another device's pull, which found the item marked and no copy there,
// makes its own copy of the live value under the same derived id. When the waiting copy is sent, its put is answered
// "conflict" in its turn. What that displaced is decides what is kept; no name ever carries the conflict mark twice.

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };

class Server {
  queue: SyncResponse[] = [];
  rev = 1;
  offline = false;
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
async function scenario(role: FakeRole = "writer", base: ItemDoc = DOC): Promise<Sc> {
  const owner = await enroll("owner@example.com");
  const member = await enroll("member@example.com");
  const vaultId = owner.account.newItemId();
  const vk = randomBytes(32);
  owner.account.logKeyRing().set(vaultId, vk.slice());
  owner.account.attachLogRoles(() => "owner", () => true);
  const itemId = owner.account.newItemId();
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

/** Every live item of the vault on the server that opens, opened. */
function docs(s: Sc, api: Server): ItemDoc[] {
  const out: ItemDoc[] = [];
  for (const r of api.rows.values()) {
    if (r.vaultId !== s.vaultId || r.deleted || r.blob === null) continue;
    try {
      out.push(s.owner.account.decryptItem(r));
    } catch {
      /* a row this client cannot open */
    }
  }
  return out;
}
const names = (s: Sc, api: Server): string[] => docs(s, api).map((d) => d.name).sort();
const doubles = (s: Sc, api: Server): string[] => names(s, api).filter((n) => n.split("(conflict").length > 2);
const PEER_COPY = "peer value (conflict 1970-01-01)";

/**
 * Item edited here offline ([o.mine], by default "mine") and a new item queued after it; another device saved [o.peer]
 * (by default "peer value") over the item, dated [o.peerAt]. [o.base] is the item's value before both.
 */
async function setup(o: { base?: ItemDoc; mine?: ItemDoc; peer?: ItemDoc; peerAt?: number; others?: string[] } = {}) {
  const s = await scenario("writer", o.base);
  const cache = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
  const api = new Server();
  const store = storeFor(s, api, s.member.account, cache);
  // [o.others]: more items of the vault, by name, that this browser pulls with the item.
  const others = (o.others ?? []).map((name): WireItem => {
    const id = s.owner.account.newItemId();
    return { ...s.item, itemId: id, blob: s.owner.account.encryptItem(s.vaultId, id, { ...DOC, name }).blob };
  });
  api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item, ...others], removedGrants: [] });
  await store.sync();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  api.offline = true;
  await store.save(s.itemId, o.mine ?? { ...DOC, name: "mine" }, [], undefined, s.vaultId);
  await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
  const [, newRow] = await cache.pending();
  const row = api.rows.get(s.itemId)!;
  const rev = api.rev + 10;
  const peer = o.peer ?? { ...DOC, name: "peer value" };
  api.seed({ ...row, rev, updatedAt: o.peerAt ?? rev, blob: s.owner.account.encryptItem(s.vaultId, s.itemId, peer).blob });
  api.offline = false;
  const isCopy = (m: Mutation): boolean => m.itemId !== s.itemId && m.itemId !== newRow!.itemId;
  return { s, api, cache, store, isCopy, others };
}
type Setup = Awaited<ReturnType<typeof setup>>;

/** The part with the item is answered (conflict), then the connection is gone: the copy waits in the queue. */
async function conflictThenOutage(c: Setup): Promise<void> {
  const push = c.api.pushMutations.bind(c.api);
  let n = 0;
  vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
    if (++n > 1) throw new TypeError("offline");
    return push(ms);
  });
  expect(await quiet(() => onePerPart(() => result(c.store.sync())))).toBeInstanceOf(Error);
  expect((await c.cache.pending()).filter(c.isCopy)).toHaveLength(1);
  vi.restoreAllMocks();
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
}

/**
 * The other device pulls the marked item, finds no copy there and copies the marked value (this browser's "mine") under
 * the derived id, named [name], then clears the mark. [edit], when given, is a later save of that copy by the person.
 */
async function otherDeviceFallback(c: Setup, name: string, opts: { edit?: ItemDoc; formatVersion?: number } = {}): Promise<{ copyId: string; blob: string }> {
  const flagged = c.api.rows.get(c.s.itemId)!;
  expect(flagged.conflict).toBe(true);
  const copyId = await conflictCopyId(c.s.itemId, flagged.rev);
  const flaggedDoc = c.s.owner.account.decryptItem(flagged);
  const r1 = c.api.rev + 1;
  const blob = c.s.owner.account.encryptItem(c.s.vaultId, copyId, { ...flaggedDoc, name }).blob;
  c.api.seed({ ...flagged, itemId: copyId, rev: r1, updatedAt: r1, conflict: false, blob, formatVersion: opts.formatVersion ?? flagged.formatVersion });
  c.api.seed({ ...flagged, rev: r1 + 1, updatedAt: r1 + 1, conflict: false });
  if (opts.edit) {
    const edited = c.s.owner.account.encryptItem(c.s.vaultId, copyId, opts.edit).blob;
    c.api.seed({ ...c.api.rows.get(copyId)!, rev: r1 + 2, updatedAt: r1 + 2, blob: edited });
    return { copyId, blob: edited };
  }
  return { copyId, blob };
}

async function reopen(c: { s: Sc; api: Server }): Promise<VaultStore> {
  const fresh = await Account.unlock(c.s.member.account.userId, c.s.member.password, c.s.member.keys);
  const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
  const store2 = storeFor(c.s, c.api, fresh, cache2);
  await store2.hydrate();
  return store2;
}

describe("a conflict copy whose derived id is already taken when it is sent", () => {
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

  for (const reload of [false, true]) {
    it(`the id holds the other device's copy of the live value: nothing more is made${reload ? " (after a reload)" : ""}`, async () => {
      const c = await setup();
      await conflictThenOutage(c);
      await otherDeviceFallback(c, "mine (conflict 1970-01-01)");
      const st = reload ? await reopen(c) : c.store;
      await st.sync();
      await st.sync();
      expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
      expect(doubles(c.s, c.api)).toEqual([]);
      expect(await c.cache.pending()).toEqual([]);
    });
  }

  it("two tabs that send without the lock: one copy of the other device's value", async () => {
    const c = await setup();
    const store2 = await reopen(c);
    await Promise.all([quiet(() => result(c.store.sync())), quiet(() => result(store2.sync()))]);
    await c.store.sync();
    await store2.sync();
    expect(names(c.s, c.api).filter((n) => n.startsWith("peer value (conflict"))).toEqual([PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the other device's copy was edited by the person: the edit is kept as an item of its own, with one mark", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const edit: ItemDoc = { ...DOC, name: "mine (conflict 2026-01-02)", login: { username: "fam", password: "edited there" } };
    await otherDeviceFallback(c, "mine (conflict 2026-01-02)", { edit });
    await c.store.sync();
    await c.store.sync();
    const kept = docs(c.s, c.api).filter((d) => d.name === "mine (conflict 2026-01-02)");
    expect(kept.map((d) => d.login?.password)).toEqual(["edited there"]);
    expect(names(c.s, c.api)).toEqual(["mine", "mine (conflict 2026-01-02)", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the live item changed after the other device copied it: the older value is kept, with one mark", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    await otherDeviceFallback(c, "mine (conflict 2026-01-02)");
    c.api.offline = true;
    await quiet(() => c.store.save(c.s.itemId, { ...DOC, name: "mine 2" }, [], undefined, c.s.vaultId));
    c.api.offline = false;
    await onePerPart(() => c.store.sync());
    await c.store.sync();
    const kept = docs(c.s, c.api).filter((d) => d.name === "mine (conflict 2026-01-02)");
    expect(kept.map((d) => d.login?.password)).toEqual(["hunter2"]);
    expect(names(c.s, c.api).filter((n) => n.startsWith("peer value"))).toEqual([PEER_COPY]);
    expect(names(c.s, c.api)).toContain("mine 2");
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("the value under the id cannot be opened here: it is kept, and the send does not fail for it", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const { copyId, blob } = await otherDeviceFallback(c, "mine (conflict 1970-01-01)", { formatVersion: 99 });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    const there = c.api.rows.get(copyId)!;
    expect([there.deleted, there.formatVersion, there.blob]).toEqual([false, 99, blob]);
    expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });
});

// The name of a value that a conflict displaced: the value's name with one mark taken off its end where it has one, then
// one mark dated from the displaced value. Each case looks at what a person sees once both sides have pulled again.

/** Every live item of the vault on the server that opens here, as "name | password", sorted. */
const pairs = (c: Setup): string[] => docs(c.s, c.api).map((d) => `${d.name} | ${d.login?.password}`).sort();
const LATER_DAY = Date.UTC(2026, 0, 3);

/** Seeds [doc] under [itemId] on the server at a new revision, as another device's save dated [updatedAt]. */
function seedDoc(c: Setup, itemId: string, doc: ItemDoc, updatedAt?: number): void {
  const cur = c.api.rows.get(itemId)!;
  const r = c.api.rev + 1;
  c.api.seed({ ...cur, rev: r, updatedAt: updatedAt ?? r, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, itemId, doc).blob });
}

/** The conflict copy that the first send made of the other device's value: its id and its value. */
function peerCopy(c: Setup): { id: string; doc: ItemDoc } {
  for (const r of c.api.rows.values()) {
    if (r.vaultId !== c.s.vaultId || r.deleted || r.blob === null) continue;
    const doc = c.s.owner.account.decryptItem(r);
    if (doc.name === PEER_COPY) return { id: r.itemId, doc };
  }
  throw new Error("no conflict copy");
}

/** The first send makes the copy; then [here] is saved over it offline and [there] by another device, dated [at]. */
async function copyEditedTwice(c: Setup, here: (d: ItemDoc) => ItemDoc, there: (d: ItemDoc) => ItemDoc, at?: number): Promise<void> {
  await c.store.sync();
  expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
  const copy = peerCopy(c);
  c.api.offline = true;
  await quiet(() => c.store.save(copy.id, here(copy.doc), [], undefined, c.s.vaultId));
  c.api.offline = false;
  seedDoc(c, copy.id, there(copy.doc), at);
}

const withPassword = (password: string) => (d: ItemDoc): ItemDoc => ({ ...d, login: { username: "fam", password } });

describe("the name of a value a conflict displaced", () => {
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

  it("the mark cleared from a copy's name here while another device edits the copy: the kept value has one mark, of its own date", async () => {
    const c = await setup();
    await copyEditedTwice(c, (d) => ({ ...d, name: "peer value" }), withPassword("there"), LATER_DAY);
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value (conflict 2026-01-03) | there", "peer value | hunter2"]);
    expect(await c.cache.pending()).toEqual([]);
  });

  it("a copy edited here and on another device on a later day: both kept, the displaced one under its own date", async () => {
    const c = await setup();
    await copyEditedTwice(c, withPassword("here"), withPassword("there"), LATER_DAY);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value (conflict 1970-01-01) | here", "peer value (conflict 2026-01-03) | there"]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });

  it("an item a person named with the mark, edited here and on another device on a later day: the displaced one under its own date", async () => {
    const hand: ItemDoc = { ...DOC, name: "Trip (conflict 2026-01-01)" };
    const c = await setup({ base: hand, mine: withPassword("here")(hand), peer: withPassword("there")(hand), peerAt: LATER_DAY });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["Trip (conflict 2026-01-01) | here", "Trip (conflict 2026-01-03) | there", "new item | hunter2"]);
  });

  it("another device renamed the copy without the mark while it is edited here: the kept value is that name plus one mark", async () => {
    const c = await setup();
    await copyEditedTwice(c, withPassword("here"), (d) => ({ ...d, name: "peer renamed" }), LATER_DAY);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer renamed (conflict 2026-01-03) | hunter2", "peer value (conflict 1970-01-01) | here"]);
  });

  it("a new copy finds its derived id taken by a value a person edited and renamed: that value keeps its name as it is", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const edit: ItemDoc = { ...DOC, name: "renamed there", login: { username: "fam", password: "edited there" } };
    await otherDeviceFallback(c, "mine (conflict 1970-01-01)", { edit });
    await c.store.sync();
    await c.store.sync();
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", `${PEER_COPY} | hunter2`, "renamed there | edited there"]);
  });

  it("a copy edited here and on another device on the same day: both kept, under the same name", async () => {
    const c = await setup();
    await copyEditedTwice(c, withPassword("here"), withPassword("there"));
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", `${PEER_COPY} | here`, `${PEER_COPY} | there`]);
  });

  it("the answer to the copy's send is lost and the page reloaded: the change sent again keeps one value under one name", async () => {
    const c = await setup();
    await copyEditedTwice(c, withPassword("here"), withPassword("there"), LATER_DAY);
    const push = c.api.pushMutations.bind(c.api);
    let n = 0;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      const answer = await push(ms);
      if (++n === 1) throw new TypeError("connection lost");
      return answer;
    });
    expect(await quiet(() => result(c.store.sync()))).toBeInstanceOf(Error);
    vi.restoreAllMocks();
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    const st = await reopen(c);
    await quiet(() => st.sync());
    await quiet(() => st.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value (conflict 1970-01-01) | here", "peer value (conflict 2026-01-03) | there"]);
  });
});

// The direct send (a pull's put that clears an item's mark, a copy of items into a vault): a put answered "conflict"
// hands back the value it displaced, and that value is kept like one the queue's drain displaced. Its copy waits (in
// the kept queue, or in memory) under a mutation id of its own until the server has taken it.

const OTHER = "other device's value";
const OTHER_COPY = `${OTHER} (conflict 1970-01-01)`;

/** The name of [m]'s value, where [m] is a put that opens. */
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

/** The names of the vault's items as this browser shows them. */
const seen = (s: Sc, store: VaultStore): string[] => store.list().filter((i) => i.vaultId === s.vaultId).map((i) => i.doc.name).sort();

/** A store whose first pull finds the item marked as a conflict, its value "flagged"; [queue]: the browser keeps one. */
async function markedItem(queue: boolean) {
  const s = await scenario("writer", { ...DOC, name: "flagged" });
  const api = new Server();
  const cache = queue ? ((await openVaultCache(s.member.account.userId)) as IdbVaultCache) : undefined;
  const store = storeFor(s, api, s.member.account, cache);
  api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [{ ...s.item, conflict: true }], removedGrants: [] });
  return { s, api, cache, store };
}

/** A store that knows the item and a second item "there", whose id a copy of items then sends again. */
async function itemThere() {
  const s = await scenario("writer");
  const api = new Server();
  const store = storeFor(s, api, s.member.account);
  const thereId = s.owner.account.newItemId();
  const there: WireItem = { ...s.item, itemId: thereId, blob: s.owner.account.encryptItem(s.vaultId, thereId, { ...DOC, name: "there" }).blob };
  api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item, there], removedGrants: [] });
  await store.sync();
  return { s, api, store, thereId };
}

/**
 * Answers the pushes of [c.api]. Before the first one, another device saves [OTHER] over the item when [otherSaves].
 * A push that holds the copy named [copy] fails with [fail] while `failing` holds; with [lost], the server takes it
 * first and only its answer fails, once. More than 40 pushes fail the test: nothing may be sent without end.
 */
function answers(c: { s: Sc; api: Server }, o: { otherSaves: boolean; copy: string; fail: () => Error; lost?: boolean }) {
  const push = c.api.pushMutations.bind(c.api);
  const state = { failing: true, sends: 0 };
  let saved = !o.otherSaves;
  vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
    if (++state.sends > 40) throw new Error("sent without end");
    if (!saved) {
      saved = true;
      const row = c.api.rows.get(c.s.itemId)!;
      const rev = c.api.rev + 1;
      c.api.seed({ ...row, rev, updatedAt: rev, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, c.s.itemId, { ...DOC, name: OTHER }).blob });
    }
    if (state.failing && ms.some((m) => nameOf(c.s, m) === o.copy)) {
      if (!o.lost) throw o.fail();
      await push(ms);
      state.failing = false;
      throw new TypeError("the answer was lost");
    }
    return push(ms);
  });
  return state;
}

const noConnection = (): Error => new TypeError("offline");
const serverError = (): Error => new ApiError(503, "unavailable", "transient");

describe("a value a conflict displaced on the direct send", () => {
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

  const AFTER_MARK = ["flagged", "flagged (conflict 1970-01-01)", OTHER_COPY];

  for (const [failure, fail] of [["no connection", noConnection], ["a 5xx", serverError]] as const) {
    it(`the put that clears a mark is answered with a conflict and the copy's send fails with ${failure}: the pull does not fail, and the value is made at the next send, once`, async () => {
      const c = await markedItem(false);
      const st = answers(c, { otherSaves: true, copy: OTHER_COPY, fail });
      expect(await quiet(() => result(c.store.sync()))).toBe("ok");
      expect(names(c.s, c.api)).not.toContain(OTHER_COPY);
      st.failing = false;
      await quiet(() => c.store.sync());
      await quiet(() => c.store.sync());
      expect(names(c.s, c.api)).toEqual(AFTER_MARK);
      expect(seen(c.s, c.store)).toEqual(AFTER_MARK);
    });
  }

  it("a copy of items into a vault whose put is answered with a conflict, and the copy's send fails: the copy of items succeeds, and the value is made at the next send, once", async () => {
    const c = await itemThere();
    const st = answers(c, { otherSaves: false, copy: "there (conflict 1970-01-01)", fail: noConnection });
    expect(await quiet(() => result(c.store.importDocs([{ itemId: c.thereId, doc: { ...DOC, name: "imported" } }], undefined, c.s.vaultId)))).toBe("ok");
    expect(names(c.s, c.api)).toEqual(["Shared login", "imported"]);
    st.failing = false;
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const after = ["Shared login", "imported", "there (conflict 1970-01-01)"];
    expect(names(c.s, c.api)).toEqual(after);
    expect(seen(c.s, c.store)).toEqual(after);
  });

  it("where the browser keeps a queue, a copy whose send failed is still there after a reload and is made once", async () => {
    const c = await markedItem(true);
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    answers(c, { otherSaves: true, copy: OTHER_COPY, fail: noConnection });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    expect((await c.cache!.pending()).filter((m) => nameOf(c.s, m) === OTHER_COPY)).toHaveLength(1);
    vi.restoreAllMocks();
    const st = await reopen(c);
    await quiet(() => st.sync());
    await quiet(() => st.sync());
    expect(names(c.s, c.api)).toEqual(AFTER_MARK);
    expect(seen(c.s, st)).toEqual(AFTER_MARK);
    expect(await c.cache!.pending()).toEqual([]);
  });

  it("the answer to the copy's send is lost and the copy is sent again: one copy", async () => {
    const c = await markedItem(false);
    answers(c, { otherSaves: true, copy: OTHER_COPY, fail: noConnection, lost: true });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(names(c.s, c.api)).toEqual(AFTER_MARK);
    expect(seen(c.s, c.store)).toEqual(AFTER_MARK);
  });

  it("one answer holds a conflict and then a denied change: the displaced value is kept, and the import goes on with the row it took", async () => {
    const c = await itemThere();
    const deniedId = c.s.owner.account.newItemId();
    const push = c.api.pushMutations.bind(c.api);
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      const answer = await push(ms.filter((m) => m.itemId !== deniedId));
      if (!ms.some((m) => m.itemId === deniedId)) return answer;
      return { rev: answer.rev, results: [...answer.results, { mutationId: deniedId, status: "denied" as const }] };
    });
    // An import names a denied row itself instead of failing the rows the server took.
    const answered = await quiet(() =>
      c.store.importDocs([{ itemId: c.thereId, doc: { ...DOC, name: "imported" } }, { itemId: deniedId, doc: { ...DOC, name: "refused" } }], undefined, c.s.vaultId),
    );
    expect(answered.taken).toEqual([c.thereId]);
    vi.restoreAllMocks();
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    const after = ["Shared login", "imported", "there (conflict 1970-01-01)"];
    expect(names(c.s, c.api)).toEqual(after);
    expect(seen(c.s, c.store)).toEqual(after);
  });

  it("a held copy's own send is answered with a conflict: the sending ends, and the value it displaced is kept", async () => {
    const c = await markedItem(false);
    const st = answers(c, { otherSaves: true, copy: OTHER_COPY, fail: noConnection });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    st.failing = false;
    // Another device's pull made its own copy under the derived id, and the person edited it there.
    const main = c.api.rows.get(c.s.itemId)!;
    const copyId = await conflictCopyId(c.s.itemId, main.rev);
    const rev = c.api.rev + 1;
    c.api.seed({ ...main, itemId: copyId, rev, updatedAt: rev, conflict: false, blob: c.s.owner.account.encryptItem(c.s.vaultId, copyId, { ...DOC, name: "edited" }).blob });
    const before = st.sends;
    await quiet(() => c.store.sync());
    expect(st.sends - before).toBeLessThanOrEqual(4);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(st.sends).toBeLessThan(15);
    const after = ["edited", ...AFTER_MARK];
    expect(names(c.s, c.api)).toEqual(after);
    expect(seen(c.s, c.store)).toEqual(after);
  });
});

// The date in a conflict mark comes from the server. A date that cannot be written with a year from 0000 to 9999 (a
// whole number the wire reader takes but a Date cannot hold, or a year above 9999) leaves the displaced value's name as
// it is, on every road, so the value is still kept; every other date gives the mark as before.

/** A whole number the wire reader takes (a safe integer, at least 0) that is beyond the range of a Date. */
const BEYOND_DATE = 8_700_000_000_000_000;
const YEAR_10000 = Date.UTC(10000, 0, 5);
const LAST_DAY_9999 = Date.UTC(9999, 11, 31, 12);

describe("a displaced value whose date cannot be written in its mark", () => {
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

  it("an edit here displaces another device's value dated beyond the range of a date: kept under its name as it is, still there after a reload and made once", async () => {
    const c = await setup({ peerAt: BEYOND_DATE });
    await conflictThenOutage(c);
    const st = await reopen(c);
    expect(await quiet(() => result(st.sync()))).toBe("ok");
    expect(await quiet(() => result(st.sync()))).toBe("ok");
    const want = ["mine | hunter2", "new item | hunter2", "peer value | hunter2"];
    expect(pairs(c)).toEqual(want);
    expect(seen(c.s, st)).toEqual(["mine", "new item", "peer value"]);
    expect(await c.cache.pending()).toEqual([]);
  });

  it("a copy edited here and on another device, the displaced value dated beyond the range of a date: kept under its name as it is, also after a reload", async () => {
    const c = await setup();
    await copyEditedTwice(c, withPassword("here"), withPassword("there"), BEYOND_DATE);
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    const st = await reopen(c);
    await quiet(() => st.sync());
    await quiet(() => st.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", `${PEER_COPY} | here`, `${PEER_COPY} | there`]);
    expect(seen(c.s, st)).toEqual(["mine", "new item", PEER_COPY, PEER_COPY]);
    expect(await c.cache.pending()).toEqual([]);
  });

  it("the pull's own copy of a flagged item dated beyond the range of a date: the copy is made under the item's name as it is", async () => {
    const s = await scenario("writer", { ...DOC, name: "flagged" });
    const api = new Server();
    const store = storeFor(s, api, s.member.account);
    api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [{ ...s.item, conflict: true, updatedAt: BEYOND_DATE }], removedGrants: [] });
    expect(await quiet(() => result(store.sync()))).toBe("ok");
    expect(await quiet(() => result(store.sync()))).toBe("ok");
    expect(names(s, api)).toEqual(["flagged", "flagged"]);
    expect(seen(s, store)).toEqual(["flagged", "flagged"]);
    expect([...api.rows.values()].filter((r) => r.conflict)).toEqual([]);
  });

  it("a displaced value dated in the year 10000: its name stays as it is, and no name ends with a cut-off mark", async () => {
    const c = await setup({ peerAt: YEAR_10000 });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value | hunter2"]);
    expect(names(c.s, c.api).filter((n) => n.includes("(conflict +"))).toEqual([]);
  });

  it("a displaced value dated on the last day of the year 9999: it gets its mark as before", async () => {
    const c = await setup({ peerAt: LAST_DAY_9999 });
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value (conflict 9999-12-31) | hunter2"]);
  });

  it("the value kept from the year 10000, edited here and on another device on an ordinary day: the value it displaces gets exactly one mark", async () => {
    const c = await setup({ peerAt: YEAR_10000 });
    await quiet(() => c.store.sync());
    let kept: { id: string; doc: ItemDoc } | undefined;
    for (const r of c.api.rows.values()) {
      if (r.vaultId !== c.s.vaultId || r.deleted || r.blob === null || r.itemId === c.s.itemId) continue;
      const doc = c.s.owner.account.decryptItem(r);
      if (doc.name.startsWith("peer value")) kept = { id: r.itemId, doc };
    }
    expect(kept).toBeDefined();
    c.api.offline = true;
    await quiet(() => c.store.save(kept!.id, withPassword("here")(kept!.doc), [], undefined, c.s.vaultId));
    c.api.offline = false;
    seedDoc(c, kept!.id, withPassword("there")(kept!.doc), LATER_DAY);
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(pairs(c)).toEqual(["mine | hunter2", "new item | hunter2", "peer value (conflict 2026-01-03) | there", "peer value | here"]);
    expect(doubles(c.s, c.api)).toEqual([]);
  });
});

// A conflict copy's own put can be answered "conflict" as well. What that displaced is kept (a row of the queue, or held in
// memory) and sent at the next drain, not in this one: so a drain ends against any server, and no value is lost by it.

const BETA_COPY = "beta (conflict 1970-01-01)";
const ofDisplaced = (n: string | null): boolean => n !== null && (n.startsWith("alpha") || n.startsWith("beta"));
/** Whether [m] is a put of a value a conflict displaced: of no item the vault held before. */
const isKeptValue = (c: Setup, m: Mutation): boolean => c.isCopy(m) && !c.others.some((o) => o.itemId === m.itemId);

/** A setup whose vault also holds two real rows, "alpha" and "beta", that this browser knows. */
const setupWithOthers = () => setup({ others: ["alpha", "beta"] });

/**
 * Answers every put of a conflict copy with a conflict while `hostile` holds: the server takes the put, and says it
 * displaced the vault's row "alpha" (or "beta", for a copy of alpha) under the fresh revision the put got. Every other
 * change is answered as the server answers it. Each copy's sends are counted by its mutation id; more than 60 sends fail
 * the test.
 */
function hostileToCopies(c: Setup) {
  const [alpha, beta] = c.others as [WireItem, WireItem];
  const push = c.api.pushMutations.bind(c.api);
  const state = { hostile: true, sends: 0, conflicts: 0, copySends: new Map<string, number>(), displacedMade: new Set<string>() };
  vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
    if (++state.sends > 60) throw new Error("sent without end");
    for (const m of ms) {
      if (!isKeptValue(c, m)) continue;
      state.copySends.set(m.mutationId, (state.copySends.get(m.mutationId) ?? 0) + 1);
      if (ofDisplaced(nameOf(c.s, m))) state.displacedMade.add(m.mutationId);
    }
    const answer = await push(ms);
    if (!state.hostile) return answer;
    return {
      rev: answer.rev,
      results: answer.results.map((r, i) => {
        if (!isKeptValue(c, ms[i]!)) return r;
        state.conflicts++;
        const shown = (nameOf(c.s, ms[i]!) ?? "").startsWith("alpha") ? beta : alpha;
        return { mutationId: r.mutationId, status: "conflict" as const, newItemRev: r.newItemRev ?? ++c.api.rev, serverItem: shown };
      }),
    };
  });
  return state;
}
type Hostile = ReturnType<typeof hostileToCopies>;

const copySendCount = (h: Hostile): number => [...h.copySends.values()].reduce((a, b) => a + b, 0);

/** The copies of displaced values that wait: rows of the kept queue, and copies held in memory. */
async function waitingCopies(c: Setup, store: VaultStore = c.store): Promise<number> {
  const queued = (await c.cache.pending()).filter((m) => isKeptValue(c, m) && ofDisplaced(nameOf(c.s, m))).length;
  return queued + (store as unknown as { unmadeConflictCopies: unknown[] }).unmadeConflictCopies.length;
}

describe("a conflict copy whose own put is answered with a conflict", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    resetRestoreStopHoldsForTest();
  });

  it("a server that answers every copy's put with a conflict: one sync ends, and it sent each copy it had once", async () => {
    const c = await setupWithOthers();
    const h = hostileToCopies(c);
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    // The edit's conflict made one copy; that copy's own conflict made the next, which waits for the next drain.
    expect(copySendCount(h)).toBe(1);
    expect(Math.max(...h.copySends.values())).toBe(1);
    // The queued edit and the new item, the one copy, and the pull's put that clears the item's mark.
    expect(h.sends).toBeLessThanOrEqual(4);
  });

  for (const reload of [false, true]) {
    it(`after such a sync every displaced value waits, and an honest server then makes each once${reload ? " (after a reload)" : ""}`, async () => {
      const c = await setupWithOthers();
      const h = hostileToCopies(c);
      expect(await quiet(() => result(c.store.sync()))).toBe("ok");
      expect((await waitingCopies(c)) + h.displacedMade.size).toBe(h.conflicts);
      expect(h.conflicts).toBeGreaterThan(0);
      h.hostile = false;
      const st = reload ? await reopen(c) : c.store;
      await quiet(() => st.sync());
      await quiet(() => st.sync());
      // A copy's displaced value is kept under its name as it is (it was not displaced by an edit).
      expect(names(c.s, c.api)).toEqual(["alpha", "alpha", "beta", "mine", "new item", PEER_COPY]);
      expect(doubles(c.s, c.api)).toEqual([]);
      expect(Math.max(...h.copySends.values())).toBe(1);
      expect(await c.cache.pending()).toEqual([]);
      expect(await waitingCopies(c, st)).toBe(0);
    });
  }

  it("a waiting copy whose put conflicts because another tab sent the same copy: after the next drain it stands once", async () => {
    const c = await setup();
    await conflictThenOutage(c);
    const [copy] = (await c.cache.pending()).filter(c.isCopy);
    const rev = c.api.rev + 1;
    c.api.seed({
      itemId: copy!.itemId, vaultId: copy!.vaultId, rev, createdAt: 0, updatedAt: rev, deleted: false, conflict: false,
      formatVersion: copy!.item!.formatVersion, attachmentIds: copy!.item!.attachmentIds, blob: copy!.item!.blob,
    });
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    expect(names(c.s, c.api)).toEqual(["mine", "new item", PEER_COPY]);
    expect(doubles(c.s, c.api)).toEqual([]);
    expect(await c.cache.pending()).toEqual([]);
  });

  it("the queue cannot take a copy of a displaced value: it is held in memory, sent by the next send, and the sync ends", async () => {
    const c = await setupWithOthers();
    const enqueue = c.cache.enqueue.bind(c.cache);
    vi.spyOn(c.cache, "enqueue").mockImplementation(async (m) => (ofDisplaced(nameOf(c.s, m)) ? false : enqueue(m)));
    const h = hostileToCopies(c);
    expect(await quiet(() => result(c.store.sync()))).toBe("ok");
    // The edit's copy; the held copy of what it displaced, at the drain's end; what that displaced, held again and sent
    // with the pull's put that clears the item's mark. What the last one displaced is held for the next send.
    expect(copySendCount(h)).toBeLessThanOrEqual(3);
    expect(Math.max(...h.copySends.values())).toBe(1);
    expect(h.sends).toBeLessThanOrEqual(5);
    expect((await waitingCopies(c)) + h.displacedMade.size).toBe(h.conflicts - 1);
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
    h.hostile = false;
    await quiet(() => c.store.sync());
    await quiet(() => c.store.sync());
    // Each value the server said a copy displaced is kept once, beside the vault's own "alpha" and "beta", or is in
    // history and said once.
    expect(names(c.s, c.api).filter(ofDisplaced)).toHaveLength(2 + h.conflicts - 1);
    expect(names(c.s, c.api).filter((n) => !ofDisplaced(n))).toEqual(["mine", "new item", PEER_COPY]);
    expect(names(c.s, c.api)).not.toContain(BETA_COPY);
    expect(await waitingCopies(c)).toBe(0);
    expect(c.store.notices().filter((x) => (x.kind as string) === "saved-over-change").map((x) => [x.vaultId, x.parkedCount])).toEqual([[c.s.vaultId, 1]]);
  });

  it("a restore stop marked while a copy waits: nothing more is sent, and the copy stays in the queue", async () => {
    const c = await setup();
    const push = c.api.pushMutations.bind(c.api);
    let stopped = false;
    let afterStop = 0;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (stopped) afterStop++;
      const answer = await push(ms);
      if (ms.some((m) => m.itemId === c.s.itemId)) {
        expect(await c.cache.setRestoreStop({ at: Date.now(), cursor: 5, served: 1 })).toBe(true);
        stopped = true;
      }
      return answer;
    });
    await quiet(() => result(c.store.sync()));
    expect(stopped).toBe(true);
    expect(afterStop).toBe(0);
    expect((await c.cache.pending()).filter(c.isCopy)).toHaveLength(1);
    clearRestoreStop(c.s.member.account.userId);
  });
});
