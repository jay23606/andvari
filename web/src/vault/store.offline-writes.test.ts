import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, type ApiClient } from "../api/client";
import type { ItemDoc, Mutation, PushResponse, SyncResponse, WireGrant, WireItem, WireVault } from "../api/types";
import type { AccountKeys } from "../api/types";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import type { KdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { type FakeRole, FakeSharedLogs } from "./fakesharedlogs.testkit";
import { IdbVaultCache, openVaultCache, type VaultCache } from "./idbcache";
import { type ItemWire, VaultStore } from "./store";
import { SAVE_COPY_BEING_REMOVED, SAVE_COPY_REMOVAL_BLOCKED } from "../ui/copy";
import { saveErrorText } from "../ui/saveerror";
import { applyOrgOfflineCachePolicy } from "../ui/session";
import { CopyBeingRemovedError } from "./policywipe";
import { clearRestoreStop, resetRestoreStopHoldsForTest } from "./restorestop";
import { OfflineNotSavedError } from "./store";
import { SAVE_OFFLINE_NO_COPY } from "../ui/copy";
import { OWNER_OUT_OF_SPACE, OWNER_OUT_OF_SPACE_YOURS, SAVE_OFFLINE_NOT_PERSISTENT } from "../ui/copy";
import { escrowOf, signedEnroll, testOperatorKey } from "../testing/signedaccount.testkit";

/**
 * S4 suite (design 2026-07-13-web-offline-cache §D.3): durable offline WRITES — the queue,
 * the persist-gate (breaker #1), denial unification + the epoch guard (breaker #3), the
 * sign-out-with-queue count (breaker #9), parked-mutation durability across a restart +
 * reinstate replay, the S2 no-double-load-after-hydrate note, and the attachments-refuse-to-
 * queue scope guard. Drives a REAL IdbVaultCache over fake-indexeddb with the REAL Account
 * crypto and an honest strict-delta fake server (each row delivered once), extended with an
 * OFFLINE switch, per-vault DENY, and a one-shot pull GATE for the epoch case.
 */

const g = globalThis as { indexedDB?: IDBFactory };
const KDF: KdfParams = { v: 1, alg: "argon2id13", ops: 1, memBytes: 8192 };
const DOC: ItemDoc = { type: "login", name: "Shared login", login: { username: "fam", password: "hunter2" } };

class FakeApi {
  queue: SyncResponse[] = [];
  pushes: Mutation[][] = [];
  sinceLog: number[] = [];
  uploads: string[] = [];
  rev = 1;
  /** api.push / api.sync / api.uploadAttachment all reject as a transport failure while true. */
  offline = false;
  /** api.push ALONE rejects as a transport failure while true (sync stays up) — the C1
   *  reinstate case needs a pull that succeeds while its post-commit replay flush dies. */
  failPushes = false;
  /** a push mutation whose vaultId is here comes back `denied` (a reader / an in-grace vault). */
  denyVaults = new Set<string>();
  /** H03: a push mutation whose itemId is here comes back per-row `rejected` with this reason. */
  rejectItems = new Map<string, string>();
  /** H03 legacy shape: a batch containing any of these itemIds is refused WHOLE with a thrown 400. */
  refuseBatchIfContains = new Set<string>();
  /** R39: answer every push with this ApiError (a 5xx / 429 — TRANSIENT, never a verdict). */
  refuseWithStatus: { status: number; code: string } | null = null;
  /** Gate the NEXT api.sync (pull): it parks at the gate until releaseSync(), and `gated`
   *  resolves the instant it is reached — so a test knows the pull is IN FLIGHT (flush done,
   *  pull-start counter already bumped). */
  gateNextSync = false;
  private release: (() => void) | null = null;
  private reached: (() => void) | null = null;
  gated = new Promise<void>((r) => (this.reached = r));
  /** Run when the canned response it is keyed by is served: what this browser's log learns at that pull. */
  whenServed = new WeakMap<SyncResponse, () => void>();
  releaseSync(): void {
    const r = this.release;
    this.release = null;
    r?.();
  }

  private vaultRows = new Map<string, WireVault>();
  private grantRows = new Map<string, WireGrant>();
  private itemRows = new Map<string, WireItem>();
  private static newest<T extends { rev: number }>(map: Map<string, T>, key: string, row: T): void {
    const cur = map.get(key);
    if (!cur || row.rev >= cur.rev) map.set(key, row);
  }

  /** H37: stand in for a PEER's write landing on the server while our push leg was down —
   *  the row (and the global rev) move on without this client having sent anything. */
  seedItemRow(row: WireItem): void {
    this.itemRows.set(row.itemId, row);
    this.rev = Math.max(this.rev, row.rev);
  }

  async sync(since: number): Promise<SyncResponse> {
    if (this.offline) throw new TypeError("offline");
    this.sinceLog.push(since);
    if (this.gateNextSync) {
      this.gateNextSync = false;
      this.reached?.(); // the pull reached the gate: its flush finished + counter bumped
      await new Promise<void>((res) => (this.release = res));
    }
    const canned = this.queue.shift();
    if (canned) {
      this.whenServed.get(canned)?.();
      this.rev = Math.max(this.rev, canned.rev);
      for (const v of canned.vaults) FakeApi.newest(this.vaultRows, v.vaultId, v);
      for (const gr of canned.grants) FakeApi.newest(this.grantRows, gr.vaultId, gr);
      for (const i of canned.items) FakeApi.newest(this.itemRows, i.itemId, i);
      return {
        ...canned,
        vaults: canned.vaults.filter((v) => v.rev > since),
        grants: canned.grants.filter((gr) => gr.rev > since),
        items: canned.items.filter((i) => i.rev > since),
      };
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

  /** While true, a change sent again under a mutation id the server already took is answered from the server's record
   *  of it, as the real server's dedup window answers it, and is not applied a second time. */
  journal = false;
  private journaled = new Map<string, PushResponse["results"][number]>();

  async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
    if (this.offline || this.failPushes) throw new TypeError("offline");
    if (this.refuseWithStatus) throw new ApiError(this.refuseWithStatus.status, this.refuseWithStatus.code, "transient");
    if (mutations.some((m) => this.refuseBatchIfContains.has(m.itemId))) throw new ApiError(400, "unknown_attachment", "bad attachment refs");
    this.pushes.push(mutations);
    return {
      rev: ++this.rev,
      results: mutations.map((m) => {
        const seen = this.journal ? this.journaled.get(m.mutationId) : undefined;
        if (seen) return seen;
        const reason = this.rejectItems.get(m.itemId);
        if (reason) return { mutationId: m.mutationId, status: "rejected" as const, reason };
        if (this.denyVaults.has(m.vaultId)) return { mutationId: m.mutationId, status: "denied" as const };
        const r = this.applyMutation(m);
        if (this.journal) this.journaled.set(m.mutationId, r);
        return r;
      }),
    };
  }

  /**
   * H37: grade a push the way Service.applyPut does, against the fake's own item rows —
   * because the two properties that produce the defect only exist in the real shape. `rev` is
   * GLOBAL (Repo.nextRev = the rowid of the `changes` table; every write by anyone advances
   * it) and the conflict test is `m.baseItemRev < existing.rev` against THAT. The old canned
   * `newItemRev: 1` was a per-item constant, so the C3 "no spurious copy" assertion below
   * could never have failed no matter what the client queued — the fake had the bug's premise
   * designed out of it. `serverItem` is the DISPLACED row with its real blob, so a client that
   * does materialize a copy actually can.
   */
  private applyMutation(m: Mutation): PushResponse["results"][number] {
    const existing = this.itemRows.get(m.itemId);
    const newRev = ++this.rev;
    if (m.op === "delete") {
      if (!existing || existing.deleted) return { mutationId: m.mutationId, status: "applied" as const };
      if (m.baseItemRev < existing.rev) {
        return { mutationId: m.mutationId, status: "conflict" as const, newItemRev: existing.rev, serverItem: existing };
      }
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

  async itemVersions(itemId: string) { return { itemId, versions: [] }; }
  async uploadAttachment(): Promise<void> {
    if (this.offline) throw new TypeError("offline");
    this.uploads.push("ok");
  }

  asClient(): ApiClient {
    return this as unknown as ApiClient;
  }

  /** The item routes the store calls (its ItemWire): this fake serves them too. */
  asWire(): ItemWire {
    return this as unknown as ItemWire;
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
      personalWrap: request.personalWrap, // design §5.3: the personal vault is the one whose served wrap opens at unlock
    },
    personalVault: { vaultId: request.personalVault.vaultId, type: "personal", rev: 1, metaBlob: request.personalVault.metaBlob, createdAt: 0 },
    personalGrant: { vaultId: request.personalVault.vaultId, userId: request.userId, role: "owner", wrappedVk: request.personalVault.wrappedVk, rev: 1 },
  };
}

const relock = (e: Enrolled): Promise<Account> => Account.unlock(e.account.userId, e.password, e.keys);

interface Scenario {
  owner: Enrolled;
  member: Enrolled;
  vaultId: string;
  vk: Uint8Array;
  role: FakeRole;
  vault: WireVault;
  grant: WireGrant;
  itemId: string;
  item: WireItem;
}

/** Owner's shared vault + item; its verified log lists the member with [role] (design §3.6) — real client crypto. */
async function scenario(role: FakeRole = "writer"): Promise<Scenario> {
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
    role,
    vault: { vaultId, type: "shared", rev: 2, metaBlob: toB64(seal(vk, utf8(JSON.stringify({ name: "Family" })), adVaultMeta(vaultId))), createdAt: 0 },
    grant: { vaultId, userId: member.account.userId, role, wrappedVk: "", rev: 3 }, // a hint only: the log decides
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

/** A store for the member's [account] (the first device, or a restarted one), with the fake log layer attached as
 *  enterVault attaches the real one: the vault's log lists the member with the scenario's role. */
function memberStore(s: Scenario, api: ApiClient, account: Account, cache?: VaultCache): { store: VaultStore; logs: FakeSharedLogs } {
  const store = new VaultStore(api, account, cache, undefined, api as unknown as ItemWire); // the fake serves the item routes too
  const logs = new FakeSharedLogs(account).attachTo(store);
  logs.share(s.vaultId, s.vk, s.role);
  return { store, logs };
}

/** A restarted device whose log, like the first device's, ends in the owner's delete (the vault is in its grace). */
function restartedInGrace(s: Scenario, api: ApiClient, account: Account, cache: VaultCache): { store: VaultStore; logs: FakeSharedLogs } {
  const m = memberStore(s, api, account, cache);
  m.logs.deleteVault(s.vaultId);
  return m;
}

async function seeded(role: FakeRole = "writer") {
  const s = await scenario(role);
  const cache = (await openVaultCache(s.member.account.userId)) as IdbVaultCache;
  const api = new FakeApi();
  const { store, logs } = memberStore(s, api.asClient(), s.member.account, cache);
  api.queue.push({
    rev: 5,
    full: true,
    vaults: [s.vault, s.member.personalVault],
    grants: [s.grant, s.member.personalGrant],
    items: [s.item],
    removedGrants: [],
  });
  await store.sync();
  return { s, api, cache, store, logs };
}

/** Queue the owner's delete of the shared vault at `rev`: this browser's log learns of it at the pull that serves it
 *  (an edit made before then is sent, and denied by the server, as in-grace). The served purge time is only shown. */
function queueVerifiedDelete(s: Scenario, api: FakeApi, logs: FakeSharedLogs, rev: number): void {
  const resp: SyncResponse = {
    rev,
    full: false,
    vaults: [],
    grants: [],
    items: [],
    removedGrants: [s.vaultId],
    removedGrantsInfo: [{ vaultId: s.vaultId, reason: "deleted", purgeAt: Date.now() + 7 * 86_400_000 }],
  };
  api.whenServed.set(resp, () => logs.deleteVault(s.vaultId));
  api.queue.push(resp);
}

/** Queue the vault's reinstate (grant + vault + item re-delivered above the cursor); the log's `restore` is learnt at
 *  the same pull. */
function queueRestore(s: Scenario, api: FakeApi, logs: FakeSharedLogs, rev: number): void {
  const resp: SyncResponse = { rev, full: false, vaults: [{ ...s.vault, rev }], grants: [{ ...s.grant, rev }], items: [{ ...s.item, rev }], removedGrants: [] };
  api.whenServed.set(resp, () => logs.share(s.vaultId, s.vk, s.role));
  api.queue.push(resp);
}

/** Stub navigator so offlineQueueAllowed() reads a known persistence verdict (and no Web
 *  Locks, so cache commits run unlocked — fine for these single-tab tests). */
function stubPersisted(value: boolean): void {
  vi.stubGlobal("navigator", { storage: { persisted: async () => value } });
}

/** Tick the event loop until `p()` is truthy (bounded) — for the gated epoch case. */
async function waitFor(p: () => Promise<boolean> | boolean, tries = 50): Promise<void> {
  for (let i = 0; i < tries; i++) {
    if (await p()) return;
    await new Promise((r) => setTimeout(r, 1));
  }
  throw new Error("waitFor timed out");
}

describe("VaultStore durable offline writes (S4, design §D.3)", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  // ---- breaker #1 persist-gate + the queued convergence ----

  it("offline save with persistence GRANTED queues, then a reconnect flush converges on the SAME mutationId (D4)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;

    // The Editor sees SUCCESS, not "nothing was changed" — the save resolves, queued.
    await expect(store.save(null, { type: "note", name: "made offline" })).resolves.toBeUndefined();
    const queued = await cache.pending();
    expect(queued).toHaveLength(1);
    const savedId = queued[0]!.itemId;
    const mutId = queued[0]!.mutationId;
    expect(store.get(savedId)?.doc.name).toBe("made offline"); // optimistic apply — the item renders
    expect(store.hasPendingSync(savedId)).toBe(true); // pending-sync affordance
    expect(api.pushes).toHaveLength(0); // nothing sent while offline
    // The optimistic envelope is on disk, so a restart would still show the queued edit.
    expect((await cache.envelopes()).some((r) => r.itemId === savedId)).toBe(true);

    // Reconnect: the flush sends the queued mutation with the SAME id (server dedup = idempotent).
    api.offline = false;
    await store.sync();
    expect(api.pushes.flat().map((m) => m.mutationId)).toContain(mutId); // SAME mutationId
    expect(await cache.pending()).toHaveLength(0); // flushed
    expect(store.hasPendingSync(savedId)).toBe(false); // no longer awaiting a first flush
    expect(store.get(savedId)?.doc.name).toBe("made offline"); // still present, now committed
  });

  it("offline save with persistence DENIED throws — no QUEUED return, the item reverts (breaker #1)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(false); // an evicted queue would be unrecoverable — refuse, don't degrade
    api.offline = true;

    await expect(store.save(null, { type: "note", name: "no queue" })).rejects.toThrow();
    expect(await cache.pending()).toHaveLength(0); // the row was dropped (refuse-not-degrade)
    expect(store.list().some((i) => i.doc.name === "no queue")).toBe(false); // optimistic apply reverted
  });

  it("an EXISTING-item offline edit reverts to its pre-edit value when persistence is denied", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(false);
    api.offline = true;
    await expect(store.save(s.itemId, { ...DOC, name: "renamed offline" }, [], undefined, s.vaultId)).rejects.toThrow();
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // pre-edit value restored
    expect(await cache.pending()).toHaveLength(0);
  });

  // ---- CR-01: in-session cache close must never black-hole a write (breaker-level) ----

  it("a force-closed cache mid-session does the REAL send while ONLINE — never a silent black hole (CR-01)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true); // the durable-queue path is armed — exactly when the black hole opens
    // Force-close the LIVE handle mid-session (a sibling-tab wipe / browser eviction: durable stays
    // true, every write no-ops §D.2a). Programmatic close does NOT fire onClosed, so the store still
    // sees durable=true — the precise CR-01 precondition where enqueue would black-hole yet succeed.
    cache.close();
    expect(store.cacheDurable).toBe(true);

    await expect(store.save(null, { type: "note", name: "post-close online" })).resolves.toBeUndefined();
    // The write actually reached the server via the direct flushChunk fallback — not a black hole.
    expect(api.pushes.flat().some((m) => m.op === "put")).toBe(true);
    expect(store.list().some((i) => i.doc.name === "post-close online")).toBe(true);
    // …and the store demoted off the dead handle, so subsequent writes route correctly too.
    expect(store.cacheDurable).toBe(false);
  });

  it("a force-closed cache mid-session while OFFLINE refuses (throws) — never a silent success (CR-01)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    cache.close();
    api.offline = true; // the direct send transport-fails; with no durable queue it must REFUSE

    await expect(store.save(null, { type: "note", name: "post-close offline" })).rejects.toThrow();
    expect(store.list().some((i) => i.doc.name === "post-close offline")).toBe(false); // optimistic apply reverted
    expect(await cache.pending()).toHaveLength(0); // nothing durably queued into the dead handle
    expect(store.cacheDurable).toBe(false); // demoted
  });

  it("remove() with a force-closed cache does the REAL delete online — never a silent black hole (CR-01)", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    cache.close();

    await expect(store.remove(s.itemId)).resolves.toBeUndefined();
    expect(api.pushes.flat().some((m) => m.op === "delete")).toBe(true); // the delete really shipped
    expect(store.get(s.itemId)).toBeUndefined(); // stays removed (it is gone server-side)
    expect(store.cacheDurable).toBe(false);
  });

  // ---- breaker #3 epoch guard ----

  it("a denial staged while an earlier pull is IN FLIGHT is NOT classified by that pull — only by one that STARTED after it (breaker #3)", async () => {
    // A writer by the log, so the row is sent (a reader's never is: INV-WRITE-KEY refuses it locally); the server
    // denies it, as when its grant was cut back server-side.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);

    // Cycle X: its flush finds nothing, then its pull STARTS (counter → 1) and parks at the gate.
    api.gateNextSync = true;
    const pollP = store.sync().then(() => "ok", (e) => e);
    await api.gated; // X's pull is in flight — flush done, pull-start counter bumped to 1

    // Stage a reader denial NOW, while X's pull is still in flight: cycle Y's flush pushes the
    // just-enqueued row → denied → staged with stagedBefore = 1 (X's start-id); Y's pull JOINS X.
    const m: Mutation = {
      mutationId: "m-epoch",
      op: "put",
      itemId: s.itemId,
      vaultId: s.vaultId,
      baseItemRev: 4,
      item: { formatVersion: 1, attachmentIds: [], blob: s.item.blob! },
    };
    await cache.enqueue(m);
    const syncYP = store.sync().then(() => "ok", (e) => e);
    await waitFor(async () => (await cache.stagedDenied()).length === 1); // Y's flush staged it

    // Release X. X (start-id 1) COMPLETES — but 1 is NOT > stagedBefore 1, so surface DECLINES:
    // the denial must not be classified off a snapshot that predates it.
    api.releaseSync();
    expect(await pollP).toBe("ok"); // X's surface did not throw — it declined the too-fresh entry
    expect(await syncYP).toBe("ok"); // Y (joined X) likewise declined
    expect((await cache.stagedDenied()).map((x) => x.mutationId)).toEqual(["m-epoch"]); // STILL staged

    // A fresh pull (start-id 2 > 1) is finally allowed to classify it — genuine → thrown.
    await expect(store.sync()).rejects.toMatchObject({ code: "denied" });
    expect(await cache.stagedDenied()).toEqual([]); // now durably dropped
  });

  // ---- breaker #9 sign-out-with-queue count ----

  it("queuedMutationCount counts BOTH pending and staged-denied rows (breaker #9 sign-out count)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    // Two queued offline edits.
    api.offline = true;
    await store.save(null, { type: "note", name: "a" });
    await store.save(null, { type: "note", name: "b" });
    expect(await store.queuedMutationCount()).toBe(2);

    // A staged-denied row also counts — the wipe destroys the whole queue.
    await cache.enqueue({ mutationId: "m-x", op: "put", itemId: "ix", vaultId: "vx", baseItemRev: 0 });
    await cache.markStagedDenied("m-x");
    expect(await store.queuedMutationCount()).toBe(3);
  });

  // ---- scope guard: attachments are online-only ----

  it("a save carrying newFiles refuses to queue offline — push-or-throw even WITH persistence granted", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true); // persistence granted, yet an attachment save still must not queue
    api.offline = true;
    const fileId = crypto.randomUUID();
    const doc: ItemDoc = {
      type: "login",
      name: "with attach",
      login: { username: "u", password: "p" },
      attachments: [{ id: fileId, name: "f", size: 3, fileKey: toB64(randomBytes(32)) }],
    };
    await expect(store.save(null, doc, [{ id: fileId, data: new Uint8Array([1, 2, 3]) }])).rejects.toThrow();
    expect(await cache.pending()).toHaveLength(0); // the upload threw BEFORE the mutation was enqueued
    expect(api.pushes).toHaveLength(0);
  });

  // ---- F21 parked durability across a restart + reinstate replay ----

  it("a denied edit whose vault went in-grace is PARKED, survives a restart, and replays on reinstate (F21)", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId); // the vault went in-grace server-side → the edit is denied

    // The reconcile pull will deliver the vault's verified delete in the SAME cycle.
    queueVerifiedDelete(s, api, logs, 6);

    // The edit is denied (flush) then PARKED (the same cycle's pull moves the vault to holding)
    // — never surfaced as a hard failure.
    await expect(store.save(s.itemId, { ...DOC, name: "edited before delete" }, [], undefined, s.vaultId)).resolves.toBeUndefined();
    const held = await cache.getHeld(s.vaultId);
    expect(held?.parked.map((p) => p.itemId)).toEqual([s.itemId]); // parked for restore replay
    expect(await cache.stagedDenied()).toEqual([]); // its queue row dropped in the SAME tx (no double-load)

    // Restart: the holding record + its parked mutation survive.
    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
    const { store: store2, logs: logs2 } = restartedInGrace(s, api2.asClient(), fresh, cache2);
    await store2.hydrate();
    // The key went with the removal and no grant row is kept, so a reload cannot re-derive the name.
    expect(store2.heldVaults().find((h) => h.vaultId === s.vaultId)?.name).toBe("(vault)");

    // The owner restores the vault → the grant re-arrives (rev ABOVE the restored cursor, so the
    // strict-delta fake actually delivers it) → reinstate replays the parked edit ONCE.
    queueRestore(s, api2, logs2, 8);
    await store2.sync();
    const replays = api2.pushes.flat().filter((m) => m.itemId === s.itemId && m.op === "put");
    expect(replays).toHaveLength(1); // the parked edit replayed — exactly once (no double-load)
    expect(store2.heldVaults().find((h) => h.vaultId === s.vaultId)).toBeUndefined(); // out of holding
  });

  // ---- S2 note: no double-load after hydrate ----

  it("a parked staged-denial loads exactly ONCE after a restart — held.parked, never also via stagedDenied", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);
    queueVerifiedDelete(s, api, logs, 6);
    await store.save(s.itemId, { ...DOC, name: "parked edit" }, [], undefined, s.vaultId);

    // On disk: the mutation lives ONLY in held.parked; the staged queue row was dropped in the
    // fold tx. So hydrate can't reload it into preParkedByVault (the double-load the S2 note warns of).
    expect((await cache.getHeld(s.vaultId))?.parked).toHaveLength(1);
    expect(await cache.stagedDenied()).toEqual([]);
    expect(await cache.pending()).toEqual([]);

    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const { store: store2 } = restartedInGrace(s, api2.asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    // A plain reconcile (no delete) must NOT surface a spurious duplicate denial from a
    // double-loaded staging — nothing staged means nothing to classify.
    api2.queue.push({ rev: 7, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await expect(store2.sync()).resolves.toBeUndefined();
    expect(store2.heldVaults().filter((h) => h.vaultId === s.vaultId).map((h) => h.name)).toEqual(["(vault)"]); // still held, once
  });

  // ---- the genuine online denial still throws (Editor failure UX unchanged) ----

  it("a genuine online denial (a server-refused edit on a live vault) throws and reverts — Editor failure UX unchanged", async () => {
    // A writer by the log, so the edit is sent (a reader's never is: INV-WRITE-KEY refuses it locally).
    const { s, api, store } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId); // a live vault the server will not let this member write
    await expect(store.save(s.itemId, { ...DOC, name: "reader tried" }, [], undefined, s.vaultId)).rejects.toMatchObject({ code: "denied" });
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // reverted to the live value
  });

  // ==== converged data-loss review fixes (2026-07-14): C1 reinstate replay, C2 denial
  // revert + notice + epoch-deferral, C3 FIFO send, C4 id-scoped queue drop ====

  it("C1: a reinstate replay whose push FAILS (transport) keeps the parked edit durably queued — it survives a restart and flushes on reconnect", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);
    queueVerifiedDelete(s, api, logs, 6);
    await store.save(s.itemId, { ...DOC, name: "edited before delete" }, [], undefined, s.vaultId); // denied → parked (F21)
    const parkedId = (await cache.getHeld(s.vaultId))!.parked[0]!.mutationId;

    // The owner restores the vault, but the replay PUSH dies on the network (the pull itself
    // succeeds). The retired direct push([m]) replay lost the edit here — memory had already
    // dropped the holding record and disk had removed it in the same commit.
    api.denyVaults.delete(s.vaultId);
    api.failPushes = true;
    queueRestore(s, api, logs, 8);
    const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
    try {
      await expect(store.sync()).resolves.toBeUndefined(); // offline replay failure ≠ pull failure
    } finally {
      warn.mockRestore();
    }
    expect(store.heldVaults()).toHaveLength(0); // reinstated
    expect(store.notices().some((n) => n.vaultId === s.vaultId && n.kind === "restored")).toBe(true);
    expect((await cache.pending()).map((m) => m.mutationId)).toEqual([parkedId]); // STILL durably queued
    expect(store.hasPendingSync(s.itemId)).toBe(true); // the affordance mark is back

    // Restart: the queued replay survives on disk and flushes on the next reconnect with its
    // ORIGINAL mutationId (server dedup converges).
    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
    const { store: store2 } = memberStore(s, api2.asClient(), fresh, cache2); // the log shows the restore
    await store2.hydrate();
    expect(store2.hasPendingSync(s.itemId)).toBe(true);
    api2.queue.push({ rev: 9, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await store2.sync();
    expect(api2.pushes.flat().map((m) => m.mutationId)).toEqual([parkedId]); // flushed, same id
    expect(await cache2.pending()).toEqual([]);
  });

  it("C1: a reinstate replay that is DENIED again re-parks when the vault is re-deleted — the edit is never lost", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);
    queueVerifiedDelete(s, api, logs, 6);
    await store.save(s.itemId, { ...DOC, name: "parked edit" }, [], undefined, s.vaultId);
    const parkedId = (await cache.getHeld(s.vaultId))!.parked[0]!.mutationId;

    // Restore arrives but the vault is ALREADY going back in-grace server-side: the replay
    // push is denied. It must STAGE (durable), not throw and not vanish.
    queueRestore(s, api, logs, 8); // denyVaults still contains the vault
    await expect(store.sync()).resolves.toBeUndefined(); // a replay denial never fails the sync
    expect((await cache.stagedDenied()).map((m) => m.mutationId)).toEqual([parkedId]); // staged, awaiting a fresh verdict
    expect(await cache.pending()).toEqual([]);

    // The second delete lands on the NEXT cycle: the staged replay folds back into the
    // holding record (re-parked, survives the next restore) instead of being dropped.
    queueVerifiedDelete(s, api, logs, 10);
    await expect(store.sync()).resolves.toBeUndefined();
    const held = await cache.getHeld(s.vaultId);
    expect(held?.parked.map((m) => m.mutationId)).toEqual([parkedId]); // re-parked, not lost
    expect(await cache.stagedDenied()).toEqual([]); // its queue row dropped in the SAME tx
    expect(store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "deleted")?.parkedCount).toBe(1);
  });

  it("C1: a replay denied on a STILL-LIVE vault drains into the calm replay-denied notice — never a thrown sync failure", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);
    queueVerifiedDelete(s, api, logs, 6);
    await store.save(s.itemId, { ...DOC, name: "parked edit" }, [], undefined, s.vaultId);

    // Restore arrives; the replay is denied (the member came back as effectively read-only),
    // and the vault STAYS live — the next cycle classifies it as a wasReplay denial.
    queueRestore(s, api, logs, 8);
    await expect(store.sync()).resolves.toBeUndefined(); // replay denied → staged, too fresh to classify
    await expect(store.sync()).resolves.toBeUndefined(); // classified now: CALM notice, no throw
    const notice = store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "replay-denied");
    expect(notice?.parkedCount).toBe(1);
    expect(store.notices().some((n) => n.kind === "write-refused")).toBe(false); // not a first-hand refusal
    expect(await cache.stagedDenied()).toEqual([]); // definitively (and durably) settled
    expect(await store.queuedMutationCount()).toBe(0);
  });

  it("C2: a genuinely-denied offline EDIT reverts to its pre-edit value — memory, a fresh hydrate, and a durable notice", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "renamed offline" }, [], undefined, s.vaultId); // success-as-QUEUED
    expect(store.get(s.itemId)?.doc.name).toBe("renamed offline"); // optimistic apply

    // Reconnect — but the member's write access was revoked while offline (no removedGrants:
    // the vault stays live, the flush is a GENUINE denial). Pre-fix, the refused value stayed
    // in memory + on disk forever (a delta server never re-delivers the unchanged row).
    api.offline = false;
    api.denyVaults.add(s.vaultId);
    await expect(store.sync()).rejects.toMatchObject({ code: "denied" }); // Editor-visible when awaited
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // pre-edit value restored in memory
    expect(store.get(s.itemId)?.rev).toBe(4);
    expect(store.hasPendingSync(s.itemId)).toBe(false);
    const notice = store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "write-refused");
    expect(notice?.parkedCount).toBe(1); // the durable surface — the throw above is often swallowed
    expect(await cache.stagedDenied()).toEqual([]);
    expect(await cache.pending()).toEqual([]);

    // The revert landed on DISK too: a fresh session hydrates the pre-edit value.
    const fresh = await relock(s.member);
    const { store: store2 } = memberStore(s, new FakeApi().asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    expect(store2.get(s.itemId)?.doc.name).toBe(DOC.name);
  });

  it("C2: a genuinely-denied offline DELETE restores the item live — it is still live server-side", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.remove(s.itemId); // success-as-QUEUED; locally deleted
    expect(store.get(s.itemId)).toBeUndefined();
    expect((await cache.envelopes()).some((r) => r.itemId === s.itemId)).toBe(false);

    api.offline = false;
    api.denyVaults.add(s.vaultId); // the flush of the queued delete is genuinely denied
    await expect(store.sync()).rejects.toMatchObject({ code: "denied" });
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // restored to the live view
    expect(store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "write-refused")?.parkedCount).toBe(1);

    // And on disk: a fresh hydrate still shows the item.
    const fresh = await relock(s.member);
    const { store: store2 } = memberStore(s, new FakeApi().asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    expect(store2.get(s.itemId)?.doc.name).toBe(DOC.name);
  });

  it("C2: the epoch-DEFERRAL case — a save whose reconcile joined a stale pull does NOT return success for a denied write", async () => {
    // A writer by the log, so the save is sent (a reader's never is); the server denies it.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);

    // Cycle X's pull STARTS (counter → 2) and parks at the gate — a stale snapshot in flight.
    api.gateNextSync = true;
    const pollP = store.sync().then(() => "ok", (e) => e);
    await api.gated;

    // The save's own flush stages its denial with stagedBefore = 2 (X's start); its reconcile
    // sync JOINS X, whose completion is NOT fresh enough to classify (2 > 2 is false).
    // Pre-fix, save() returned SUCCESS here for a denied write. Post-fix it runs ONE more
    // cycle, whose fresh pull classifies the denial: revert + notice + thrown `denied`.
    const saveP = store.save(s.itemId, { ...DOC, name: "denied mid-flight" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    await waitFor(async () => (await cache.stagedDenied()).length === 1);
    api.releaseSync();
    expect(await pollP).toBe("ok"); // X itself declines the too-fresh entry

    const res = await saveP;
    expect(res).toBeInstanceOf(ApiError);
    expect((res as ApiError).code).toBe("denied"); // NOT a silent success
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // and the optimistic apply reverted
    expect(store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "write-refused")?.parkedCount).toBe(1);
    expect(await cache.stagedDenied()).toEqual([]);
  });

  it("C3/H37: an offline backlog e1,e2 then an online save e3 of the SAME item drains as ONE put at the original base rev — no '(conflict)' copy of the user's own draft", async () => {
    // The train-ride case. Pre-H37 all three puts went to the server, each minted against a
    // rev the first one immediately invalidated (the server's rev is GLOBAL — see the fake's
    // applyMutation): e2 and e3 came back `conflict`, and the client materialized the user's
    // OWN intermediate drafts as "Shared login (conflict YYYY-MM-DD)" duplicates. Note this
    // assertion could not fail before the fake modelled revs — it answered a canned
    // `newItemRev: 1` and never once said `conflict`.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    expect(await cache.pending()).toHaveLength(1);
    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    const queued = await cache.pending();
    expect(queued).toHaveLength(1); // coalesced — one row, the newest draft
    expect(queued[0]!.baseItemRev).toBe(4); // the rev the burst was minted against
    expect(api.pushes).toHaveLength(0); // nothing sent while offline

    // Online save e3 of the SAME item folds the backlog in too: one put, the newest doc, still
    // at base 4 — which is what the server actually holds, so it applies CLEANLY.
    api.offline = false;
    await store.save(s.itemId, { ...DOC, name: "final" }, [], undefined, s.vaultId);
    expect(api.pushes.flat()).toHaveLength(1);
    expect(api.pushes[0]![0]!.baseItemRev).toBe(4);
    expect(store.get(s.itemId)?.doc.name).toBe("final"); // the newest edit is the live value
    expect(store.list().some((i) => i.doc.name.includes("(conflict"))).toBe(false); // no spurious copy
    expect(store.list()).toHaveLength(1);
    expect(await cache.pending()).toEqual([]);
  });

  it("C3b: coalescing is PER ITEM — an unrelated item's queued edit still flushes FIFO, ahead of the online save's own row", async () => {
    // The FIFO property C3 used to pin, kept honest now that same-item rows fold: rows for
    // OTHER items are untouched by the fold and still lead the one drain.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(null, { ...DOC, name: "other item" }, [], undefined, s.vaultId);
    const other = (await cache.pending())[0]!;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    expect(await cache.pending()).toHaveLength(2);

    api.offline = false;
    await store.save(s.itemId, { ...DOC, name: "final" }, [], undefined, s.vaultId);
    const sent = api.pushes[0]!;
    expect(sent).toHaveLength(2); // the other item's row + the folded edit — ONE FIFO batch
    expect(sent[0]!.mutationId).toBe(other.mutationId);
    expect(sent[1]!.itemId).toBe(s.itemId);
    expect(sent[1]!.baseItemRev).toBe(4);
    expect(store.list().some((i) => i.doc.name.includes("(conflict"))).toBe(false);
    expect(await cache.pending()).toEqual([]);
  });

  it("R33/H37: the folded burst's ORIGINAL pre-edit is what a genuine denial reverts to — not the intermediate draft", async () => {
    // The deliberate second half of the fold (store.ts's C2 snapshot: `folded ? folded.pre :
    // existing`) had no test at all — the three H37 cases pin queue length, base rev and the
    // conflict copy, none of which move if the fold reverts to the wrong value. It matters
    // because `existing` at fold time is a draft the user never confirmed: reverting a refused
    // write to "draft 1" would leave half of the refused edit standing and call it the truth.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId); // folds draft 1 away
    expect(await cache.pending()).toHaveLength(1);

    // Back online, and the vault now refuses our writes (a grant revoked while we were away).
    api.offline = false;
    api.denyVaults.add(s.vaultId);
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBeInstanceOf(ApiError);
    expect((res as ApiError).code).toBe("denied");
    // The SEEDED value, not "draft 1" and not "draft 2".
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name);
    const fresh = await relock(s.member);
    const { store: store2 } = memberStore(s, new FakeApi().asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    expect(store2.get(s.itemId)?.doc.name, "…on disk too, so a restart agrees").toBe(DOC.name);
  });

  it("R32/H37: a definitive server error on the folding save puts the offline backlog BACK — it does not destroy it", async () => {
    // The fold dequeues the item's unsent rows permanently, which is sound only while the row
    // that folded them survives to carry them. On save()'s definitive-error path it does not:
    // that path drops the new row and reverts. Pre-R32 the member's whole offline backlog for
    // the item went with it — rows that, before H37 existed, would simply have stayed queued and
    // flushed on the next attempt. A 5xx is the everyday trigger: edit on the train, reconnect,
    // save, server hiccups.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    expect(await cache.pending()).toHaveLength(1);

    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" }; // TRANSIENT — a verdict on nothing
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBeInstanceOf(ApiError);

    // The backlog is still queued and still sendable — one row, the folded draft, at the base
    // rev the burst was minted against.
    const left = await cache.pending();
    expect(left, "the folded rows must be restored, not destroyed").toHaveLength(1);
    expect(left[0]!.baseItemRev).toBe(4);

    // …and it really flushes once the server comes back: the user's offline work survives.
    api.refuseWithStatus = null;
    await store.sync();
    expect(api.pushes.flat().length).toBeGreaterThan(0);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(await cache.pending()).toEqual([]);
  });

  it("A13 (q54): a seal that REFUSES after the fold puts the offline backlog back — the fold never outlives its put", async () => {
    // coalesceQueuedPuts dequeues the item's unsent rows durably, BEFORE the new put is sealed. A seal refusal there
    // (the vault was removed or held, or its key turned legacy-read-only, during the fold's awaits) threw outside the
    // R32 restore, and the member's offline edits were gone while the optimistic envelope still showed them.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    expect(await cache.pending()).toHaveLength(1);

    const refusal = new Error("this vault's key is read-only on this device");
    const spy = vi.spyOn(store as unknown as { putMutation: (...a: unknown[]) => unknown }, "putMutation").mockImplementationOnce(() => {
      throw refusal;
    });
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    spy.mockRestore();
    expect(res).toBe(refusal);
    const left = await cache.pending();
    expect(left, "the folded rows must be restored, not destroyed").toHaveLength(1);
    expect(left[0]!.baseItemRev).toBe(4);

    api.offline = false;
    await store.sync();
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(await cache.pending()).toEqual([]);
  });

  it("H37: folding keeps the ORIGINAL base rev, so a peer's edit still lands as a genuine conflict copy", async () => {
    // The other half of the rule: folding must NOT re-base onto whatever the client now holds
    // (its own optimistic rev, or a peer's). Taking a fresher base would make this put "clean"
    // and bury the peer's change with no copy at all — strictly worse than the bug H37 fixes.
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);

    // A peer's edit is now the server's truth at global rev 9 (our push leg was down for it).
    const peerBlob = s.owner.account.encryptItem(s.vaultId, s.itemId, { ...DOC, name: "peer edit" }).blob;
    api.seedItemRow({ ...s.item, rev: 9, blob: peerBlob });

    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    expect((await cache.pending())[0]!.baseItemRev).toBe(4); // NOT bumped to 5, and not the peer's 9

    api.offline = false;
    await store.sync();
    const copy = store.list().find((i) => i.doc.name.includes("(conflict"));
    expect(copy).toBeDefined();
    expect(copy!.doc.name.startsWith("peer edit")).toBe(true); // the PEER's displaced value, not our draft
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2"); // LWW: our newest edit stays live
  });

  it("C4: a row staged after moveToHolding's fold-read but before the commit is NOT collaterally erased", async () => {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.denyVaults.add(s.vaultId);
    queueVerifiedDelete(s, api, logs, 6);

    // Interleave a concurrent enqueue for the SAME vault between the pull's in-memory apply
    // (fold-read) and its disk commit — exactly the window the vault-wide dropPending erased.
    const lateM: Mutation = {
      mutationId: "m-late",
      op: "put",
      itemId: "late-item",
      vaultId: s.vaultId,
      baseItemRev: 0,
      item: { formatVersion: 1, attachmentIds: [], blob: s.item.blob! },
    };
    const realApply = cache.applyPull.bind(cache);
    vi.spyOn(cache, "applyPull").mockImplementationOnce(async (fn) => {
      await cache.enqueue(lateM); // lands before the commit tx runs
      return realApply(fn);
    });

    await store.save(s.itemId, { ...DOC, name: "parked edit" }, [], undefined, s.vaultId); // denied → folded → held (F21)
    const held = await cache.getHeld(s.vaultId);
    expect(held?.parked.map((m) => m.itemId)).toEqual([s.itemId]); // only the folded edit parked
    expect(await cache.stagedDenied()).toEqual([]); // the folded row's dequeue rode the tx (id-scoped)
    expect((await cache.pending()).map((m) => m.mutationId)).toEqual(["m-late"]); // the late row SURVIVES
  });

  // ==== re-review residuals (2026-07-14): M1 tombstone-vs-denied-delete, M2 durable
  // pre-edit snapshots across a restart, and the M3 notice-honesty counts ====

  it("M1: a denied offline DELETE racing a server tombstone for the SAME item stays deleted — never resurrected", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.remove(s.itemId); // success-as-QUEUED; locally deleted (memory + disk)
    expect(store.get(s.itemId)).toBeUndefined();

    // Reconnect: the flush is genuinely denied AND the classifying pull delivers another
    // member's ACCEPTED delete of the very same item (a tombstone). Pre-fix, the C2 revert
    // restored the pre-delete snapshot — resurrecting a credential the server deleted, and
    // the delta server never re-delivers a rev-passed tombstone, so it showed live forever.
    api.offline = false;
    api.denyVaults.add(s.vaultId);
    api.queue.push({
      rev: 6,
      full: false,
      vaults: [],
      grants: [],
      items: [{ ...s.item, rev: 6, deleted: true, blob: null }],
      removedGrants: [],
    });
    await expect(store.sync()).rejects.toMatchObject({ code: "denied" });
    expect(store.get(s.itemId)).toBeUndefined(); // NOT resurrected in memory
    expect((await cache.envelopes()).some((r) => r.itemId === s.itemId)).toBe(false); // nor on disk
    const notice = store.notices().find((n) => n.vaultId === s.vaultId && n.kind === "write-refused");
    expect(notice?.parkedCount).toBe(1); // the durable notice still fires
    expect(notice?.removedCount).toBe(1); // and reports the server-side delete (M3) …
    expect(notice?.revertedCount).toBe(0); // … never a restore that didn't happen
    expect(await cache.stagedDenied()).toEqual([]); // the snapshot was dropped with its row

    // A fresh session agrees: the item is gone.
    const fresh = await relock(s.member);
    const { store: store2 } = memberStore(s, new FakeApi().asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    expect(store2.get(s.itemId)).toBeUndefined();
  });

  it("M2: an offline EDIT denied only AFTER a restart still reverts — the durable snapshot rides the queue row", async () => {
    const { s, api, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "renamed offline" }, [], undefined, s.vaultId); // success-as-QUEUED
    expect(store.get(s.itemId)?.doc.name).toBe("renamed offline");

    // Close the browser: a NEW store hydrates from disk — the in-memory C2 snapshot is gone,
    // but its durable twin rides the queue row. Pre-fix, this ORDINARY flow (edit offline →
    // close → reopen → reconnect → denied) left the refused value on display indefinitely.
    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
    const { store: store2 } = memberStore(s, api2.asClient(), fresh, cache2); // the reload adopts the key again from the log
    await store2.hydrate();
    expect(store2.get(s.itemId)?.doc.name).toBe("renamed offline"); // optimistic value survived the restart

    // Reconnect: write access was revoked meanwhile — the flush is a GENUINE denial.
    api2.denyVaults.add(s.vaultId);
    api2.queue.push({ rev: 6, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await expect(store2.sync()).rejects.toMatchObject({ code: "denied" });
    expect(store2.get(s.itemId)?.doc.name).toBe(DOC.name); // REVERTED to the pre-edit value
    expect(store2.get(s.itemId)?.rev).toBe(4);
    const notice = store2.notices().find((n) => n.vaultId === s.vaultId && n.kind === "write-refused");
    expect(notice?.parkedCount).toBe(1);
    expect(notice?.revertedCount).toBe(1); // the copy may honestly claim the restore (M3)
    expect(await cache2.pending()).toEqual([]);
    expect(await cache2.stagedDenied()).toEqual([]);

    // The revert landed on DISK too: a SECOND fresh hydrate shows the pre-edit value.
    const fresh2 = await relock(s.member);
    const { store: store3 } = memberStore(s, new FakeApi().asClient(), fresh2, (await openVaultCache(fresh2.userId)) as IdbVaultCache);
    await store3.hydrate();
    expect(store3.get(s.itemId)?.doc.name).toBe(DOC.name);
  });

  it("M2: an offline DELETE denied only AFTER a restart still restores the item live", async () => {
    const { s, api, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.remove(s.itemId); // success-as-QUEUED; locally deleted (memory + disk)
    expect(store.get(s.itemId)).toBeUndefined();

    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const { store: store2 } = memberStore(s, api2.asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    expect(store2.get(s.itemId)).toBeUndefined(); // still deleted after the restart

    api2.denyVaults.add(s.vaultId); // genuinely denied — the item is still live server-side
    api2.queue.push({ rev: 6, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await expect(store2.sync()).rejects.toMatchObject({ code: "denied" });
    expect(store2.get(s.itemId)?.doc.name).toBe(DOC.name); // restored live from the durable snapshot
    expect(store2.notices().find((n) => n.kind === "write-refused")?.revertedCount).toBe(1);

    // And on disk: a second fresh hydrate still shows it.
    const fresh2 = await relock(s.member);
    const { store: store3 } = memberStore(s, new FakeApi().asClient(), fresh2, (await openVaultCache(fresh2.userId)) as IdbVaultCache);
    await store3.hydrate();
    expect(store3.get(s.itemId)?.doc.name).toBe(DOC.name);
  });

  it("M2: a queue row WITHOUT a durable snapshot (pre-M2 build) keeps today's behavior — notice fires, no revert, no migration", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "renamed offline" }, [], undefined, s.vaultId);
    // Simulate a row enqueued by a pre-M2 build: re-enqueue bare (INSERT OR REPLACE sheds
    // the snapshot) — the row itself reads back fine, its preEdit reads undefined.
    const row = (await cache.pending())[0]!;
    await cache.enqueue(row);
    expect(await cache.queuedPreEdits()).toEqual([]);
    expect((await cache.pending()).map((m) => m.mutationId)).toEqual([row.mutationId]);

    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const { store: store2 } = memberStore(s, api2.asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    api2.denyVaults.add(s.vaultId);
    api2.queue.push({ rev: 6, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await expect(store2.sync()).rejects.toMatchObject({ code: "denied" });
    // No snapshot ⇒ no revert (the pre-M2 posture) — and the M3 copy no longer claims one.
    expect(store2.get(s.itemId)?.doc.name).toBe("renamed offline");
    const notice = store2.notices().find((n) => n.kind === "write-refused");
    expect(notice?.parkedCount).toBe(1);
    expect(notice?.revertedCount).toBe(0);
    expect(notice?.removedCount).toBe(0);
  });

  it("decided on 2026-11-17: from the moment a policy that forbids the copy is read, a change is refused with its reason and the store's drain stays out; the one attempt sends what waits and counts it", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    const kept = new Map<string, string>();
    vi.stubGlobal("localStorage", {
      getItem: (k: string) => kept.get(k) ?? null,
      setItem: (k: string, v: string) => void kept.set(k, v),
      removeItem: (k: string) => void kept.delete(k),
      key: (i: number) => [...kept.keys()][i] ?? null,
      get length() {
        return kept.size;
      },
    });
    api.offline = true;
    await store.save(null, { type: "note", name: "made offline" });
    const waiting = (await cache.pending()).map((m) => m.mutationId);
    expect(waiting).toHaveLength(1);
    api.offline = false;

    let release = () => {};
    const answered = new Promise<void>((r) => (release = r));
    const sent: string[] = [];
    const run = applyOrgOfflineCachePolicy(false, s.member.account.userId, {
      send: async (b) => {
        sent.push(...b.map((m) => m.mutationId));
        await answered;
        return { rev: 9, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) };
      },
      server: "Family",
      mayWrite: () => true,
    });
    await vi.waitFor(() => expect(sent).toEqual(waiting));

    // The check's sequence: a change made while the attempt's push is on its way.
    const refused = await store.save(null, { type: "note", name: "made during the run" }).then(
      () => null,
      (e: unknown) => e,
    );
    expect(refused).toBeInstanceOf(CopyBeingRemovedError);
    expect(saveErrorText(refused, true)).toBe(SAVE_COPY_BEING_REMOVED);
    await expect(store.remove(s.itemId)).rejects.toBeInstanceOf(CopyBeingRemovedError);
    await store.sync().catch(() => {}); // the store's own drain sends nothing of the copy meanwhile
    expect(api.pushes).toEqual([]);
    expect((await cache.pending()).map((m) => m.mutationId), "nothing new queued into the copy").toEqual(waiting);

    release();
    expect(await run).toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
    // The copy is gone: the store runs without one, and a change is sent as on any browser without an offline copy.
    await store.save(null, { type: "note", name: "made after" });
    expect(api.pushes.flat()).toHaveLength(1);
  });

  it("a removal that stays held up (a connection that does not close) says so truly, and the account is open for changes again once the wipe is made", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    const kept = new Map<string, string>();
    vi.stubGlobal("localStorage", {
      getItem: (k: string) => kept.get(k) ?? null,
      setItem: (k: string, v: string) => void kept.set(k, v),
      removeItem: (k: string) => void kept.delete(k),
      key: (i: number) => [...kept.keys()][i] ?? null,
      get length() {
        return kept.size;
      },
    });
    const userId = s.member.account.userId;
    api.offline = true;
    await store.save(null, { type: "note", name: "made offline" }); // a change waits in the copy
    api.offline = false;
    // The copy is held open by a tab that has not let go of it (a tab the browser froze does not get to the deletion's
    // request until it runs again): the deletion stays held up, and that store still holds the copy.
    const db = (cache as unknown as { db: IDBDatabase }).db;
    const letGo = db.onversionchange!;
    db.onversionchange = () => {};
    const ran = await applyOrgOfflineCachePolicy(false, userId, { send: async (b) => ({ rev: 9, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) }), server: "Family", mayWrite: () => true }, { deleteWaitMs: 50 });
    expect(ran, "not said as made").toBeNull();
    const refused = await store.save(null, { type: "note", name: "made while it is held up" }).then(
      () => null,
      (e: unknown) => e,
    );
    expect(refused).toBeInstanceOf(CopyBeingRemovedError);
    expect((refused as CopyBeingRemovedError).blocked).toBe(true);
    expect(saveErrorText(refused, true)).toBe(SAVE_COPY_REMOVAL_BLOCKED);
    expect(saveErrorText(refused, true)).not.toBe(SAVE_COPY_BEING_REMOVED);
    const pushedBefore = api.pushes.flat().length;

    letGo.call(db, new Event("versionchange") as IDBVersionChangeEvent); // the tab runs again and lets go: the deletion is made
    await vi.waitFor(() => expect([...kept.keys()].some((k) => k.startsWith("andvari.copyBeingRemoved."))).toBe(false));
    await store.save(null, { type: "note", name: "made after" });
    expect(api.pushes.flat().length, "open for changes again").toBe(pushedBefore + 1);
  });

  it("only the copy being removed is closed: a tab of another account in the same browser goes on as before while that copy's run is under way", async () => {
    const { store, api } = await seeded("writer");
    stubPersisted(true);
    const kept = new Map<string, string>();
    vi.stubGlobal("localStorage", {
      getItem: (k: string) => kept.get(k) ?? null,
      setItem: (k: string, v: string) => void kept.set(k, v),
      removeItem: (k: string) => void kept.delete(k),
      key: (i: number) => [...kept.keys()][i] ?? null,
      get length() {
        return kept.size;
      },
    });
    // Another account's copy in this browser, with a change waiting; its tab reads the policy and its run starts.
    const other = "77777777-7777-4777-8777-777777777777";
    const otherCache = await openVaultCache(other);
    await otherCache.enqueue({ mutationId: "o1", op: "delete", itemId: "o-item", vaultId: "o-vault", baseItemRev: 1 } as Mutation);
    otherCache.close();
    let release = () => {};
    const answered = new Promise<void>((r) => (release = r));
    const run = applyOrgOfflineCachePolicy(false, other, {
      send: async (b) => {
        await answered;
        return { rev: 1, results: b.map((m) => ({ mutationId: m.mutationId, status: "applied" as const })) };
      },
      server: "Family",
      mayWrite: () => true,
    });
    await new Promise((r) => setTimeout(r, 20));
    // This tab (its own account, its own durable copy) saves and sends as before: no "being removed" refusal.
    await store.save(null, { type: "note", name: "made in the other tab" });
    expect(api.pushes.flat()).toHaveLength(1);
    release();
    expect(await run).toEqual({ server: "Family", unsent: 0, unsure: 0, held: 0, parked: 0 });
  });
});

/**
 * Audit 2026-09-13 H03/H19 (core SyncEngineQueueDrainTest twin): a queue row the server can
 * never accept — a put whose attachment refs a peer's delete had swept, a batch over the body
 * cap — used to be a thrown 400/413 that no engine dequeued, so every later sync threw at the
 * same batch BEFORE its pull and the tab stopped receiving anything. Now: a per-row `rejected`
 * (spec 03 §5) and a bisected whole-batch refusal both drop exactly the poison row, revert its
 * optimistic apply, mint the "write-rejected" notice, and let the drain and the pull proceed.
 * H38: a bell that rings during an in-flight pull re-pulls once instead of being discarded.
 */
describe("VaultStore poison rows (H03/H19) and the in-flight bell (H38)", () => {
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(() => {
    g.indexedDB = new FakeIDBFactory() as unknown as IDBFactory;
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("a `rejected` row is dropped and reverted, its sibling lands, and the pull still runs", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(null, { type: "note", name: "healthy" });
    await store.save(null, { type: "note", name: "poison" });
    const queued = await cache.pending();
    expect(queued).toHaveLength(2);
    const poisonId = queued.find((m) => m.mutationId === queued[1]!.mutationId)!.itemId;
    api.rejectItems.set(poisonId, "unknown_attachment");
    api.offline = false;
    const pullsBefore = api.sinceLog.length;

    await store.sync();

    expect(api.pushes.flat().map((m) => m.itemId)).toEqual(queued.map((m) => m.itemId)); // one batch, both rows
    expect(await cache.pending()).toHaveLength(0); // the poison row is dropped, not left at the head
    expect(api.sinceLog.length).toBeGreaterThan(pullsBefore); // the drain proceeded to the pull
    expect(store.list().some((i) => i.doc.name === "healthy")).toBe(true);
    expect(store.list().some((i) => i.doc.name === "poison")).toBe(false); // optimistic apply reverted
    expect(store.hasPendingSync(poisonId)).toBe(false);
    const n = store.notices().find((x) => x.kind === "write-rejected");
    expect(n).toBeDefined();
    expect(n!.reason).toBe("unknown_attachment");
    expect(n!.parkedCount).toBe(1);
    expect(n!.revertedCount).toBe(1);
    // Not wedged: the next cycle sends nothing and pulls again.
    const pushesAfter = api.pushes.length;
    await store.sync();
    expect(api.pushes.length).toBe(pushesAfter);
  });

  it("a direct save whose row is rejected throws the server's reason and reverts the edit", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.rejectItems.set(s.itemId, "attachment_mismatch");

    await expect(store.save(s.itemId, { ...DOC, name: "stale ref" }, [], undefined, s.vaultId)).rejects.toMatchObject({ status: 400, code: "attachment_mismatch" });

    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name); // pre-edit value restored
    expect(await cache.pending()).toHaveLength(0);
    expect(store.notices().some((x) => x.kind === "write-rejected")).toBe(true);
  });

  it("a legacy whole-batch 400 is bisected down to the poison row; every healthy sibling lands", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    for (const name of ["one", "two", "three", "four", "five"]) await store.save(null, { type: "note", name });
    const queued = await cache.pending();
    expect(queued).toHaveLength(5);
    const poisonId = queued[2]!.itemId;
    api.refuseBatchIfContains.add(poisonId);
    api.offline = false;

    await store.sync();

    expect(await cache.pending()).toHaveLength(0);
    const landed = new Set(api.pushes.flat().map((m) => m.itemId));
    expect(landed).toEqual(new Set(queued.filter((m) => m.itemId !== poisonId).map((m) => m.itemId)));
    expect(api.pushes.flat()).toHaveLength(4); // each healthy row applied exactly once
    expect(store.list().some((i) => i.doc.name === "three")).toBe(false);
    const n = store.notices().find((x) => x.kind === "write-rejected");
    expect(n?.parkedCount).toBe(1);
    expect(n?.reason).toBe("unknown_attachment");
  });

  it("transient failures still keep the rows queued (the poison path never widens)", async () => {
    const { api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(null, { type: "note", name: "keep me" });
    api.offline = false;
    api.failPushes = true; // transport, not a verdict
    await expect(store.sync()).rejects.toThrow();
    expect(await cache.pending()).toHaveLength(1);
    api.failPushes = false;
    await store.sync();
    expect(await cache.pending()).toHaveLength(0);
  });

  it("a 500 or a 429 on the push keeps the row queued and mints no write-rejected notice (R39)", async () => {
    // isWholeBatchRefusal is `400 || 413` on purpose: "any 4xx" / "any >= 400" would start
    // DISCARDING rows on a rate limit or a server hiccup, with a notice blaming the user's edit.
    for (const refusal of [{ status: 500, code: "internal" }, { status: 429, code: "rate_limited" }, { status: 503, code: "unavailable" }]) {
      const { api, cache, store } = await seeded("writer");
      stubPersisted(true);
      api.offline = true;
      await store.save(null, { type: "note", name: "keep me" });
      api.offline = false;
      api.refuseWithStatus = refusal;
      await expect(store.sync(), `${refusal.status} surfaces as the transient failure it is`).rejects.toThrow();
      expect(await cache.pending(), `${refusal.status}: the row stays queued`).toHaveLength(1);
      expect(store.notices().some((n) => n.kind === "write-rejected"), `${refusal.status}: nothing was refused`).toBe(false);
      api.refuseWithStatus = null;
      await store.sync();
      expect(await cache.pending(), `${refusal.status}: drained once the server recovers`).toHaveLength(0);
    }
  });

  it("a bell that rings during an in-flight pull re-pulls once (H38) — without it the rev is discarded", async () => {
    const { api, store } = await seeded("writer");
    stubPersisted(true);
    // Control: a bell that arrives AFTER the pull settles needs no extra pull (cursor ≥ rev).
    const baseline = api.sinceLog.length;
    await store.sync();
    expect(api.sinceLog.length).toBe(baseline + 1);

    // The race: the in-flight pull's GET was computed BEFORE a peer's commit (canned at rev 5),
    // and the bell for that commit (rev 9) lands while the pull is still applying.
    api.queue.push({ rev: 5, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    api.gateNextSync = true;
    const first = store.sync();
    await api.gated; // the pull is in flight
    api.rev = 9; // the peer's change committed server-side
    store.noteRev(9); // Vault.tsx onRev
    const joined = store.sync(); // the bell's own syncNow — joins the in-flight pull
    api.releaseSync();
    await Promise.all([first, joined]);

    // The joined cycle pulled again with since=5 and moved the cursor to 9 — the next cycle
    // asks since=9, so the peer's change is not stranded until an unrelated bell.
    expect(api.sinceLog.slice(baseline + 1)).toEqual([5, 5]);
    await store.sync();
    expect(api.sinceLog.at(-1)).toBe(9);
  });
});

/**
 * A save folds the item's queued, unsent edits into its own change and removes their rows from the queue. Until that
 * change's own row is seen in the queue, or the change has reached the server, the folded rows exist only in the save's
 * hands: every way out of the save that does not keep the change puts them back first, and where even that is refused,
 * the edits stay shown and the item stays marked as waiting.
 */
describe("VaultStore keeps an item's queued edits when a save cannot be queued", () => {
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

  const full = (): DOMException => new DOMException("the browser's storage is full", "QuotaExceededError");

  /** Two queued, unsent edits of the seeded item, as two rows: the second save's fold could not read the queue, so it
   *  queued its change beside the first instead of folding it. Leaves the server offline. */
  async function twoQueuedEdits(s: Scenario, api: FakeApi, cache: IdbVaultCache, store: VaultStore): Promise<Mutation[]> {
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "draft 1" }, [], undefined, s.vaultId);
    const read = vi.spyOn(cache, "pending").mockRejectedValueOnce(new Error("the queue could not be read"));
    await store.save(s.itemId, { ...DOC, name: "draft 2" }, [], undefined, s.vaultId);
    read.mockRestore();
    const rows = await queuedFor(cache, s.itemId);
    expect(rows).toHaveLength(2);
    return rows;
  }

  async function queuedFor(cache: VaultCache, itemId: string): Promise<Mutation[]> {
    return (await cache.pending()).filter((q) => q.itemId === itemId);
  }

  /** A reload: a new store over the same database, whose first sync sends what the queue holds. The ids it sent. */
  async function reloadAndSend(s: Scenario): Promise<string[]> {
    const fresh = await relock(s.member);
    const api2 = new FakeApi();
    const { store: store2 } = memberStore(s, api2.asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    api2.queue.push({ rev: 6, full: false, vaults: [], grants: [], items: [], removedGrants: [] });
    await store2.sync();
    return api2.pushes.flat().map((m) => m.mutationId);
  }

  it("a save whose queueing throws puts the queued edits back in their order with their own ids, and a reload still sends them", async () => {
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    const refusal = full();
    vi.spyOn(cache, "enqueue").mockRejectedValueOnce(refusal);
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBe(refusal);
    expect(api.pushes).toHaveLength(0);
    expect(await queuedFor(cache, s.itemId)).toEqual(before);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
    vi.restoreAllMocks();
    expect(await reloadAndSend(s)).toEqual(before.map((m) => m.mutationId));
  });

  it("a save whose row does not land, as the copy closes, and whose direct send finds no server keeps the edits shown and waiting", async () => {
    // A row that did not land means the copy's connection closed: nothing can be put back through it any more, and the
    // store goes on without the copy. The edits are then only on this page, and the item stays marked as waiting.
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    vi.spyOn(cache, "enqueue").mockImplementationOnce(async () => {
      cache.close();
      return false;
    });
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBeInstanceOf(OfflineNotSavedError);
    expect((res as OfflineNotSavedError).reason).toBe("no_offline_copy");
    expect(saveErrorText(res, true)).toBe(SAVE_OFFLINE_NO_COPY);
    expect(store.cacheDurable).toBe(false);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  it("a save whose envelope cannot be stored still carries the queued edits in its own row", async () => {
    // The envelope's storing is guarded: its failure costs only the copy of the item, never the save.
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    vi.spyOn(cache, "upsertItem").mockRejectedValueOnce(full());
    await expect(store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId)).resolves.toBeUndefined();
    const left = await queuedFor(cache, s.itemId);
    expect(left).toHaveLength(1);
    expect(before.map((m) => m.mutationId)).not.toContain(left[0]!.mutationId);
    expect(left[0]!.baseItemRev).toBe(4);
    vi.restoreAllMocks();
    api.offline = false;
    await store.sync();
    expect(api.pushes.flat().map((m) => m.mutationId)).toEqual([left[0]!.mutationId]);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
    expect(await cache.pending()).toEqual([]);
  });

  it("a save whose check of the queue throws puts the queued edits back", async () => {
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    const refusal = new Error("the check of the queue failed");
    vi.spyOn(store as unknown as { offlineQueueAllowed: () => Promise<boolean> }, "offlineQueueAllowed").mockRejectedValueOnce(refusal);
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBe(refusal);
    expect(await queuedFor(cache, s.itemId)).toEqual(before);
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  it("where the queued edits cannot be put back after a refused send, they stay shown and the item stays waiting", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" };
    const enqueue = cache.enqueue.bind(cache);
    let calls = 0;
    vi.spyOn(cache, "enqueue").mockImplementation(async (m, pre) => {
      if (++calls === 1) return enqueue(m, pre); // the save's own row lands; every putting back is refused
      throw full();
    });
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBeInstanceOf(ApiError);
    expect(calls).toBe(3);
    expect(await queuedFor(cache, s.itemId)).toEqual([]);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  it("where the queued edits cannot be put back after the queueing throws, they stay shown and the item stays waiting", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    vi.spyOn(cache, "enqueue").mockRejectedValue(full());
    await expect(store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId)).rejects.toThrow();
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  it("a refused send puts the queued edits back before it removes its own row, so a removal that throws loses none of them", async () => {
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" };
    const dequeue = cache.dequeue.bind(cache);
    let calls = 0;
    vi.spyOn(cache, "dequeue").mockImplementation(async (id) => {
      if (++calls <= 2) return dequeue(id); // the fold's own two removals
      throw full();
    });
    await expect(store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId)).rejects.toThrow();
    const ids = before.map((m) => m.mutationId);
    expect((await queuedFor(cache, s.itemId)).map((m) => m.mutationId).filter((id) => ids.includes(id))).toEqual(ids);
  });

  it("a delete whose own row cannot be queued leaves the item's queued edits in the queue, and a reload still sends them", async () => {
    // A delete folds the item's queued edits before it queues its own row; a refusal there puts them back, in their order.
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    const refusal = full();
    vi.spyOn(cache, "enqueue").mockRejectedValueOnce(refusal);
    await expect(store.remove(s.itemId)).rejects.toBe(refusal);
    expect(await queuedFor(cache, s.itemId)).toEqual(before);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
    vi.restoreAllMocks();
    expect(await reloadAndSend(s)).toEqual(before.map((m) => m.mutationId));
  });

  it("a save with no queued edits whose queueing throws changes nothing and is told as an unexpected failure", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    const refusal = full();
    vi.spyOn(cache, "enqueue").mockRejectedValueOnce(refusal);
    const res = await store.save(s.itemId, { ...DOC, name: "renamed" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBe(refusal);
    expect(saveErrorText(res, true)).toBe(saveErrorText(new Error("unexpected"), true));
    expect(await cache.pending()).toEqual([]);
    expect(api.pushes).toHaveLength(0);
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name);
    expect(store.hasPendingSync(s.itemId)).toBe(false);
  });

  const ATTACHMENT_GONE = "The server refused this save — an attachment it references is no longer there. Remove that attachment, then save again.";
  const UPLOAD_REFUSED = "The server refused that upload — it may be too large, or storage may be full.";
  const UNEXPECTED = "Save failed — nothing was changed.";
  const conflictCopies = (store: VaultStore): string[] =>
    store
      .list()
      .filter((i) => i.doc.name.includes("(conflict"))
      .map((i) => i.doc.name.split(" (conflict")[0]!)
      .sort();

  /** An unsent change of another item, taken out of the queue again so that a case can put it back while a send is on
   *  the wire, as another tab's save of that item lands in the shared queue then. Needs the server offline. */
  async function otherItemRow(s: Scenario, cache: IdbVaultCache, store: VaultStore): Promise<Mutation> {
    await store.save(null, { ...DOC, name: "other item" }, [], undefined, s.vaultId);
    const row = (await cache.pending()).find((q) => q.itemId !== s.itemId)!;
    await cache.dequeue(row.mutationId);
    return row;
  }

  /** The send goes in parts of one change each, so that the item's change rides a later part than another item's. */
  async function withOneChangePerPart<T>(run: () => Promise<T>): Promise<T> {
    const holder = VaultStore as unknown as { SERVER_BATCH_MAX: number };
    const was = holder.SERVER_BATCH_MAX;
    holder.SERVER_BATCH_MAX = 1;
    try {
      return await run();
    } finally {
      holder.SERVER_BATCH_MAX = was;
    }
  }

  for (const later of ["no connection", "a 503"] as const) {
    it(`a save whose change the server took is saved, though a later part of the same send fails with ${later}`, async () => {
      const { s, api, cache, store } = await seeded("writer");
      const before = await twoQueuedEdits(s, api, cache, store);
      const other = await otherItemRow(s, cache, store);
      api.offline = false;
      stubPersisted(false); // a change that may not wait in this browser: a send that fails is refused, not queued
      const push = api.pushMutations.bind(api);
      let calls = 0;
      vi.spyOn(api, "pushMutations").mockImplementation(async (ms) => {
        if (++calls === 1) {
          const resp = await push(ms);
          await cache.enqueue(other); // another change lands in the queue while the first part is on the wire
          return resp;
        }
        if (later === "no connection") throw new TypeError("offline");
        throw new ApiError(503, "unavailable", "transient");
      });
      const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
      expect(res).toBe("ok");
      expect(api.pushes.map((p) => p.map((m) => m.itemId))).toEqual([[s.itemId]]);
      const ids = before.map((m) => m.mutationId);
      expect((await cache.pending()).map((q) => q.mutationId)).toEqual([other.mutationId]);
      expect(ids).not.toContain(api.pushes[0]![0]!.mutationId);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(store.hasPendingSync(s.itemId)).toBe(false);

      vi.restoreAllMocks();
      stubPersisted(true);
      await store.sync();
      expect(await cache.pending()).toEqual([]);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(conflictCopies(store)).toEqual([]);
    });
  }

  it("a save whose change rides a later part of the send, and that part fails, is a failed save: the edits are back and the page is as before it", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(null, { ...DOC, name: "other item" }, [], undefined, s.vaultId); // queued ahead of the item's edits
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    const push = api.pushMutations.bind(api);
    let calls = 0;
    vi.spyOn(api, "pushMutations").mockImplementation(async (ms) => {
      if (++calls === 1) return push(ms);
      throw new ApiError(503, "unavailable", "transient");
    });
    const res = await withOneChangePerPart(() => store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e));
    expect(res).toBeInstanceOf(ApiError);
    expect(saveErrorText(res, true)).toBe(UNEXPECTED);
    expect(api.pushes.map((p) => p.map((m) => m.itemId === s.itemId))).toEqual([[false]]);
    expect(await queuedFor(cache, s.itemId)).toEqual(before);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
    vi.restoreAllMocks();
    expect(await reloadAndSend(s)).toEqual(before.map((m) => m.mutationId));
  });

  // Every kind of refusal of one change the store knows: a per-row `rejected` with each reason the store or the save's
  // sentence tells apart (and one with no reason at all), and a whole send refused with a 400 or a 413 that is narrowed
  // down to this one change.
  const refusals: Array<{ how: "per row" | "whole send"; reason?: string; status: number; text: string }> = [
    { how: "per row", reason: "quota_exceeded", status: 400, text: `${OWNER_OUT_OF_SPACE} ${OWNER_OUT_OF_SPACE_YOURS}` },
    { how: "per row", reason: "unknown_attachment", status: 400, text: ATTACHMENT_GONE },
    { how: "per row", reason: "attachment_mismatch", status: 400, text: ATTACHMENT_GONE },
    { how: "per row", reason: "item_attachment_quota", status: 413, text: UPLOAD_REFUSED },
    { how: "per row", reason: "body_too_large", status: 413, text: UPLOAD_REFUSED },
    { how: "per row", reason: "bad_item_id", status: 400, text: UNEXPECTED },
    { how: "per row", status: 400, text: UNEXPECTED },
    { how: "whole send", reason: "unknown_attachment", status: 400, text: ATTACHMENT_GONE },
    { how: "whole send", reason: "body_too_large", status: 413, text: UPLOAD_REFUSED },
  ];

  function refuseFirstSend(api: FakeApi, r: (typeof refusals)[number]): void {
    if (r.how === "whole send") {
      vi.spyOn(api, "pushMutations").mockRejectedValueOnce(new ApiError(r.status, r.reason!, "refused"));
      return;
    }
    vi.spyOn(api, "pushMutations").mockImplementationOnce(async (ms) => ({
      rev: ++api.rev,
      results: ms.map((m) => ({ mutationId: m.mutationId, status: "rejected" as const, ...(r.reason ? { reason: r.reason } : {}) })),
    }));
  }

  for (const r of refusals) {
    it(`a save whose own change is refused ${r.how} (${r.reason ?? "no reason"}) puts the queued edits back, shows them as waiting, and says what it says today`, async () => {
      const { s, api, cache, store } = await seeded("writer");
      const before = await twoQueuedEdits(s, api, cache, store);
      api.offline = false;
      refuseFirstSend(api, r);
      const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
      expect(res).toBeInstanceOf(ApiError);
      expect((res as ApiError).status).toBe(r.status);
      expect((res as ApiError).code).toBe(r.reason ?? "rejected");
      expect(saveErrorText(res, true)).toBe(r.text);
      expect(await queuedFor(cache, s.itemId)).toEqual(before);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
      expect(store.hasPendingSync(s.itemId)).toBe(true);
      vi.restoreAllMocks();
      expect(await reloadAndSend(s)).toEqual(before.map((m) => m.mutationId));
    });
  }

  it("a save whose own change is refused, where the edits cannot be put back, keeps them shown and waiting and says what it says today", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    refuseFirstSend(api, refusals[1]!);
    const enqueue = cache.enqueue.bind(cache);
    let calls = 0;
    vi.spyOn(cache, "enqueue").mockImplementation(async (m, pre) => {
      if (++calls === 1) return enqueue(m, pre); // the save's own row lands; every putting back is refused
      throw full();
    });
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(calls).toBe(3);
    expect(saveErrorText(res, true)).toBe(ATTACHMENT_GONE);
    expect(await queuedFor(cache, s.itemId)).toEqual([]);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(store.hasPendingSync(s.itemId)).toBe(true);
  });

  for (const road of ["a 503", "no connection, and the change may not wait here", "the queueing throws"] as const) {
    it(`after the edits are put back (${road}) the page shows the newest of them as waiting, not the value from before them`, async () => {
      const { s, api, cache, store } = await seeded("writer");
      const before = await twoQueuedEdits(s, api, cache, store);
      api.offline = road === "no connection, and the change may not wait here";
      if (road === "a 503") api.refuseWithStatus = { status: 503, code: "unavailable" };
      if (road === "no connection, and the change may not wait here") stubPersisted(false);
      if (road === "the queueing throws") vi.spyOn(cache, "enqueue").mockRejectedValueOnce(full());
      const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
      expect(saveErrorText(res, true)).toBe(road === "no connection, and the change may not wait here" ? SAVE_OFFLINE_NOT_PERSISTENT : UNEXPECTED);
      expect(await queuedFor(cache, s.itemId)).toEqual(before);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
      expect(store.hasPendingSync(s.itemId)).toBe(true);
    });
  }

  it("a further save after the edits were put back folds them again and sends one change", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" };
    await expect(store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId)).rejects.toBeInstanceOf(ApiError);
    api.refuseWithStatus = null;
    await store.save(s.itemId, { ...DOC, name: "draft 4" }, [], undefined, s.vaultId);
    expect(api.pushes.flat()).toHaveLength(1);
    expect(api.pushes[0]![0]!.baseItemRev).toBe(4);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 4");
    expect(store.hasPendingSync(s.itemId)).toBe(false);
    expect(conflictCopies(store)).toEqual([]);
    expect(await cache.pending()).toEqual([]);
  });

  it("a further save after the edits were put back, if denied, goes back to the value from before all of them", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" };
    await expect(store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId)).rejects.toBeInstanceOf(ApiError);
    api.refuseWithStatus = null;
    api.denyVaults.add(s.vaultId);
    const res = await store.save(s.itemId, { ...DOC, name: "draft 4" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect((res as ApiError).code).toBe("denied");
    expect(store.get(s.itemId)?.doc.name).toBe(DOC.name);
  });

  for (const road of ["a 503", "no connection"] as const) {
    it(`a refused send whose own row cannot be removed takes the put-back edits out again, so its row alone waits (${road})`, async () => {
      const { s, api, cache, store } = await seeded("writer");
      const before = await twoQueuedEdits(s, api, cache, store);
      api.offline = road === "no connection";
      if (road === "a 503") api.refuseWithStatus = { status: 503, code: "unavailable" };
      else stubPersisted(false);
      const dequeue = cache.dequeue.bind(cache);
      let calls = 0;
      vi.spyOn(cache, "dequeue").mockImplementation(async (id) => {
        if (++calls === 3) throw full(); // the fold's two removals pass; the removal of the save's own row fails
        return dequeue(id);
      });
      const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
      expect(res).toBe("ok");
      const left = await queuedFor(cache, s.itemId);
      expect(left).toHaveLength(1);
      expect(before.map((m) => m.mutationId)).not.toContain(left[0]!.mutationId);
      expect(left[0]!.baseItemRev).toBe(4);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(store.hasPendingSync(s.itemId)).toBe(true);

      vi.restoreAllMocks();
      stubPersisted(true);
      api.offline = false;
      api.refuseWithStatus = null;
      const sentBefore = api.pushes.flat().length;
      await store.sync();
      expect(api.pushes.flat().slice(sentBefore).map((m) => m.mutationId)).toEqual([left[0]!.mutationId]);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(conflictCopies(store)).toEqual([]);
      expect(await cache.pending()).toEqual([]);
    });
  }

  it("a refused send whose own row cannot be removed, nor the put-back edits taken out again, leaves all three queued: the older drafts replay after it", async () => {
    const { s, api, cache, store } = await seeded("writer");
    const before = await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    api.refuseWithStatus = { status: 503, code: "unavailable" };
    const dequeue = cache.dequeue.bind(cache);
    let calls = 0;
    vi.spyOn(cache, "dequeue").mockImplementation(async (id) => {
      if (++calls <= 2) return dequeue(id); // the fold's own two removals
      throw full();
    });
    const res = await store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e);
    expect(res).toBeInstanceOf(DOMException);
    expect(saveErrorText(res, true)).toBe(UNEXPECTED);
    expect(calls).toBe(4); // the removal of its own row, then the first taking out: nothing more is tried
    const left = await queuedFor(cache, s.itemId);
    const ids = before.map((m) => m.mutationId);
    expect(left).toHaveLength(3);
    expect(ids).not.toContain(left[0]!.mutationId);
    expect(left.slice(1).map((m) => m.mutationId)).toEqual(ids);
    expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
    expect(store.hasPendingSync(s.itemId)).toBe(true);

    vi.restoreAllMocks();
    api.refuseWithStatus = null;
    await store.sync();
    expect(api.pushes[0]!.map((m) => m.mutationId)).toEqual(left.map((m) => m.mutationId)); // the conflict copies follow
    expect(store.get(s.itemId)?.doc.name).toBe("draft 2");
    expect(conflictCopies(store)).toEqual(["draft 1", "draft 3"]);
    expect(await cache.pending()).toEqual([]);
  });

  it("a delete of an item with queued edits folds them into the delete: one delete is sent, from the base the oldest edit was made on", async () => {
    const { s, api, cache, store } = await seeded("writer");
    await twoQueuedEdits(s, api, cache, store);
    api.offline = false;
    await store.remove(s.itemId);
    const sent = api.pushes.flat().filter((m) => m.itemId === s.itemId);
    expect(sent.map((m) => [m.op, m.baseItemRev])).toEqual([["delete", 4]]);
    expect(store.get(s.itemId)).toBeUndefined();
    expect(await cache.pending()).toEqual([]);
  });

  // Conflict copies when a later part of the send fails. The server answers a change that another device's newer value
  // stood against as a conflict: the change is taken and the displaced value comes back only in that answer, so its copy
  // must be made from it, whatever happens to the parts after it.
  const serverRows = (api: FakeApi): WireItem[] => [...(api as unknown as { itemRows: Map<string, WireItem> }).itemRows.values()];
  /** The conflict copies the server holds, by the name of the value each one keeps. */
  const copiesOnServer = (s: Scenario, api: FakeApi): string[] =>
    serverRows(api)
      .filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null)
      .map((r) => s.owner.account.decryptItem(r).name)
      .filter((n) => n.includes(" (conflict"))
      .map((n) => n.split(" (conflict")[0]!)
      .sort();

  /** Another device saves [name] over [itemId] on the server, after this browser's last pull. */
  function peerSaves(s: Scenario, api: FakeApi, itemId: string, name: string): void {
    const row = serverRows(api).find((r) => r.itemId === itemId)!;
    const rev = api.rev + 10;
    api.seedItemRow({ ...row, rev, updatedAt: rev, blob: s.owner.account.encryptItem(s.vaultId, itemId, { ...DOC, name }).blob });
  }

  /** Every part of a send goes through, except a part that carries [failing]: that one fails with [failure]. */
  function failPartWith(api: FakeApi, failing: Mutation, failure: Error): void {
    const push = api.pushMutations.bind(api);
    vi.spyOn(api, "pushMutations").mockImplementation(async (ms) => {
      if (ms.some((m) => m.mutationId === failing.mutationId)) throw failure;
      return push(ms);
    });
  }

  const failureOf = (later: "no connection" | "a 503"): Error =>
    later === "no connection" ? new TypeError("offline") : new ApiError(503, "unavailable", "transient");

  /** The seeded item edited here offline ("mine") and a new item queued after it, while another device saved
   *  "peer value" over the item: a send of one change per part sends the item first. Leaves the server online. */
  async function conflictAheadOfNewItem() {
    const { s, api, cache, store, logs } = await seeded("writer");
    stubPersisted(true);
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "mine" }, [], undefined, s.vaultId);
    await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
    const queued = await cache.pending();
    expect(queued.map((q) => q.itemId === s.itemId)).toEqual([true, false]);
    peerSaves(s, api, s.itemId, "peer value");
    api.offline = false;
    api.journal = true;
    return { s, api, cache, store, logs, itemRow: queued[0]!, newRow: queued[1]! };
  }

  /** The same, with the second part failing with [later]; the failure the send ended with. */
  async function conflictThenFailedPart(later: "no connection" | "a 503") {
    const c = await conflictAheadOfNewItem();
    const failure = failureOf(later);
    failPartWith(c.api, c.newRow, failure);
    const res = await withOneChangePerPart(() => c.store.sync().then(() => "ok", (e: unknown) => e));
    return { ...c, failure, res };
  }

  /** A reload over the same database and the same server: a new store whose first sync sends what the queue holds. */
  async function reloadOver(s: Scenario, api: FakeApi): Promise<VaultStore> {
    const fresh = await relock(s.member);
    const { store: store2 } = memberStore(s, api.asClient(), fresh, (await openVaultCache(fresh.userId)) as IdbVaultCache);
    await store2.hydrate();
    await store2.sync();
    return store2;
  }

  for (const later of ["no connection", "a 503"] as const) {
    it(`a send whose first part displaces another device's value and whose second part fails with ${later} makes the conflict copy, and ends with the same failure`, async () => {
      const { s, api, cache, store, newRow, failure, res } = await conflictThenFailedPart(later);
      expect(res).toBe(failure);
      expect(store.get(s.itemId)?.doc.name).toBe("mine");
      expect(copiesOnServer(s, api)).toEqual(["peer value"]);
      expect((await cache.pending()).map((q) => q.mutationId)).toEqual([newRow.mutationId]);
      expect(store.hasPendingSync(newRow.itemId)).toBe(true);
    });
  }

  it("a send tried again after a later part failed sends the rest and makes no second conflict copy", async () => {
    const { s, api, cache, store } = await conflictThenFailedPart("no connection");
    vi.restoreAllMocks();
    await store.sync();
    expect(await cache.pending()).toEqual([]);
    expect(copiesOnServer(s, api)).toEqual(["peer value"]);
    expect(conflictCopies(store)).toEqual(["peer value"]);
    expect(store.get(s.itemId)?.doc.name).toBe("mine");
    expect(store.list().map((i) => i.doc.name)).toContain("new item");
  });

  it("a reload after a later part failed shows the conflict copy, and its first sync makes no second one", async () => {
    const { s, api } = await conflictThenFailedPart("no connection");
    vi.restoreAllMocks();
    const store2 = await reloadOver(s, api);
    expect(copiesOnServer(s, api)).toEqual(["peer value"]);
    expect(conflictCopies(store2)).toEqual(["peer value"]);
    expect(store2.get(s.itemId)?.doc.name).toBe("mine");
    expect(store2.list().map((i) => i.doc.name)).toContain("new item");
  });

  it("a send whose first part fails makes no conflict copy and leaves every row queued", async () => {
    const { s, api, cache, store, itemRow, newRow } = await conflictAheadOfNewItem();
    const failure = new TypeError("offline");
    failPartWith(api, itemRow, failure);
    const res = await withOneChangePerPart(() => store.sync().then(() => "ok", (e: unknown) => e));
    expect(res).toBe(failure);
    expect(api.pushes).toEqual([]);
    expect(copiesOnServer(s, api)).toEqual([]);
    expect((await cache.pending()).map((q) => q.mutationId)).toEqual([itemRow.mutationId, newRow.mutationId]);
  });

  it("a send of three parts whose first two displace other devices' values and whose third fails makes both copies", async () => {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    await store.save(null, { ...DOC, name: "second item" }, [], undefined, s.vaultId);
    const second = store.list().find((i) => i.doc.name === "second item")!.itemId;
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "mine" }, [], undefined, s.vaultId);
    await store.save(second, { ...DOC, name: "mine too" }, [], undefined, s.vaultId);
    await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
    const queued = await cache.pending();
    expect(queued.map((q) => q.itemId).slice(0, 2)).toEqual([s.itemId, second]);
    peerSaves(s, api, s.itemId, "peer value");
    peerSaves(s, api, second, "peer value too");
    api.offline = false;
    const failure = new TypeError("offline");
    failPartWith(api, queued[2]!, failure);
    const res = await withOneChangePerPart(() => store.sync().then(() => "ok", (e: unknown) => e));
    expect(res).toBe(failure);
    expect(copiesOnServer(s, api)).toEqual(["peer value", "peer value too"]);
    expect((await cache.pending()).map((q) => q.mutationId)).toEqual([queued[2]!.mutationId]);
    expect(store.get(s.itemId)?.doc.name).toBe("mine");
    expect(store.get(second)?.doc.name).toBe("mine too");
  });

  /** The send's second part fails, and so does the copy's own send after it, each with its own failure. */
  async function copyFailsToo() {
    const c = await conflictAheadOfNewItem();
    const failure = new TypeError("offline");
    const copyFailure = new TypeError("still offline");
    const push = c.api.pushMutations.bind(c.api);
    let calls = 0;
    vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
      if (++calls === 1) return push(ms);
      throw ms.some((m) => m.mutationId === c.newRow.mutationId) ? failure : copyFailure;
    });
    const res = await withOneChangePerPart(() => c.store.sync().then(() => "ok", (e: unknown) => e));
    expect(res).toBe(failure); // the send's own failure, not the copy's
    expect(calls).toBe(3); // the copy was tried
    expect(copiesOnServer(c.s, c.api)).toEqual([]);
    const left = await c.cache.pending();
    expect(left[0]?.mutationId).toBe(c.newRow.mutationId);
    expect(left.filter((q) => q.itemId === c.s.itemId)).toEqual([]);
    vi.restoreAllMocks();
    return c;
  }

  it("a copy whose own send fails after a later part failed is kept by the store and made at its next send", async () => {
    const { s, api, cache, store } = await copyFailsToo();
    await store.sync();
    expect(await cache.pending()).toEqual([]);
    expect(copiesOnServer(s, api)).toEqual(["peer value"]);
    expect(conflictCopies(store)).toEqual(["peer value"]);
    expect(store.get(s.itemId)?.doc.name).toBe("mine");
  });

  it("a copy whose own send fails after a later part failed survives a reload: the other device's value is copied once, the person's own never", async () => {
    const { s, api } = await copyFailsToo();
    const store2 = await reloadOver(s, api);
    await store2.sync();
    expect(copiesOnServer(s, api)).toEqual(["peer value"]);
    expect(conflictCopies(store2)).toEqual(["peer value"]);
    expect(store2.get(s.itemId)?.doc.name).toBe("mine");
  });

  for (const answer of ["duplicate", "conflict"] as const) {
    it(`a save on folded edits whose change the server answers as a ${answer}, with a later part that fails, reached the server: nothing is put back and the page keeps the new value`, async () => {
      const { s, api, cache, store } = await seeded("writer");
      const before = await twoQueuedEdits(s, api, cache, store);
      const other = await otherItemRow(s, cache, store);
      if (answer === "conflict") peerSaves(s, api, s.itemId, "peer value");
      api.offline = false;
      stubPersisted(false); // a change that may not wait in this browser: a send that fails is refused, not queued
      const push = api.pushMutations.bind(api);
      let calls = 0;
      vi.spyOn(api, "pushMutations").mockImplementation(async (ms) => {
        if (ms.some((m) => m.mutationId === other.mutationId)) throw new TypeError("offline");
        const resp = await push(ms);
        if (++calls > 1) return resp;
        await cache.enqueue(other); // another change lands in the queue while the first part is on the wire
        if (answer === "conflict") return resp;
        return { ...resp, results: resp.results.map((r) => ({ mutationId: r.mutationId, status: "duplicate" as const, newItemRev: r.newItemRev })) };
      });
      const res = await withOneChangePerPart(() => store.save(s.itemId, { ...DOC, name: "draft 3" }, [], undefined, s.vaultId).then(() => "ok", (e) => e));
      expect(res).toBe("ok");
      const ids = before.map((m) => m.mutationId);
      const left = (await cache.pending()).map((q) => q.mutationId);
      expect(left).toEqual([other.mutationId]);
      expect(left.filter((id) => ids.includes(id))).toEqual([]);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(store.hasPendingSync(s.itemId)).toBe(false);
      expect(copiesOnServer(s, api)).toEqual(answer === "conflict" ? ["peer value"] : []);

      vi.restoreAllMocks();
      stubPersisted(true);
      await store.sync();
      expect(await cache.pending()).toEqual([]);
      expect(store.get(s.itemId)?.doc.name).toBe("draft 3");
      expect(conflictCopies(store)).toEqual(answer === "conflict" ? ["peer value"] : []);
    });
  }

  // A conflict copy waits in the kept queue as a change of its own, under its own mutation id.
  type Conflict = Awaited<ReturnType<typeof conflictAheadOfNewItem>>;
  /** A change of neither the conflicting item nor the new item: a conflict copy. */
  const isCopy = (c: Conflict) => (m: Mutation): boolean => m.itemId !== c.s.itemId && m.itemId !== c.newRow.itemId;
  /** Names on the server that carry two conflict marks: a copy of a copy. */
  const copiesOfCopies = (s: Scenario, api: FakeApi): string[] =>
    serverRows(api)
      .filter((r) => r.vaultId === s.vaultId && !r.deleted && r.blob !== null)
      .map((r) => s.owner.account.decryptItem(r).name)
      .filter((n) => n.split("(conflict").length > 2);
  const quietly = async <T>(run: () => Promise<T>): Promise<T> => {
    const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
    try {
      return await run();
    } finally {
      warn.mockRestore();
    }
  };
  const syncResult = (store: VaultStore): Promise<unknown> => withOneChangePerPart(() => store.sync().then(() => "ok", (e: unknown) => e));

  /** A new store over the same database and server, hydrated and not yet synced. */
  async function reopen(s: Scenario, api: FakeApi) {
    const fresh = await relock(s.member);
    const cache2 = (await openVaultCache(fresh.userId)) as IdbVaultCache;
    const { store: store2 } = memberStore(s, api.asClient(), fresh, cache2);
    await store2.hydrate();
    return { store2, cache2 };
  }

  for (const road of ["success", "failure"] as const) {
    for (const failure of ["no connection", "a 5xx", "a refused seal"] as const) {
      it(`a copy whose own send fails with ${failure}, where the send ${road === "success" ? "goes through" : "fails in a later part"}, is kept, the sync ends as without it, and a later good sync makes it once`, async () => {
        const c = await conflictAheadOfNewItem();
        const sendFailure = new TypeError("offline");
        const copyFailure = failure === "no connection" ? new TypeError("still offline") : new ApiError(502, "bad_gateway", "transient");
        const push = c.api.pushMutations.bind(c.api);
        let copyTries = 0;
        vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
          if (road === "failure" && ms.some((m) => m.mutationId === c.newRow.mutationId)) throw sendFailure;
          if (failure !== "a refused seal" && ms.some(isCopy(c)) && copyTries++ === 0) throw copyFailure;
          return push(ms);
        });
        if (failure === "a refused seal") {
          vi.spyOn(c.s.member.account, "sealItem").mockImplementationOnce(() => {
            throw new Error("seal refused");
          });
        }
        const res = await quietly(() => syncResult(c.store));
        expect(res).toBe(road === "success" ? "ok" : sendFailure);
        vi.restoreAllMocks();
        await c.store.sync();
        expect(await c.cache.pending()).toEqual([]);
        expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
        expect(conflictCopies(c.store)).toEqual(["peer value"]);
        expect(c.store.get(c.s.itemId)?.doc.name).toBe("mine");
      });
    }

    it(`a copy that reached the server but whose answer was lost, where the send ${road === "success" ? "goes through" : "fails in a later part"}, is sent again under its own id: one copy, no copy of it`, async () => {
      const c = await conflictAheadOfNewItem();
      const sendFailure = new TypeError("offline");
      const push = c.api.pushMutations.bind(c.api);
      let lost = false;
      vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
        if (road === "failure" && ms.some((m) => m.mutationId === c.newRow.mutationId)) throw sendFailure;
        const resp = await push(ms);
        if (!lost && ms.some(isCopy(c))) {
          lost = true;
          throw new TypeError("the answer was lost");
        }
        return resp;
      });
      const res = await quietly(() => syncResult(c.store));
      expect(res).toBe(road === "success" ? "ok" : sendFailure);
      vi.restoreAllMocks();
      await c.store.sync();
      await c.store.sync();
      expect(await c.cache.pending()).toEqual([]);
      expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
      expect(copiesOfCopies(c.s, c.api)).toEqual([]);
    });
  }

  it("a copy waiting at a reload is in the kept queue the reloaded page reads", async () => {
    const c = await copyFailsToo();
    const { cache2 } = await reopen(c.s, c.api);
    expect((await cache2.pending()).filter(isCopy(c))).toHaveLength(1);
  });

  it("a copy waiting through two reloads, the first of which could not send, is made once from the other device's value", async () => {
    const c = await copyFailsToo();
    c.api.offline = true;
    const first = await reopen(c.s, c.api);
    await expect(first.store2.sync()).rejects.toThrow();
    c.api.offline = false;
    const second = await reopen(c.s, c.api);
    await second.store2.sync();
    await second.store2.sync();
    expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
    expect(conflictCopies(second.store2)).toEqual(["peer value"]);
  });

  it("a copy waiting at a reload, whose next send fails and the one after goes through, is made once from the other device's value", async () => {
    const c = await copyFailsToo();
    const { store2 } = await reopen(c.s, c.api);
    c.api.failPushes = true;
    await expect(store2.sync()).rejects.toThrow();
    c.api.failPushes = false;
    await store2.sync();
    await store2.sync();
    expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
    expect(conflictCopies(store2)).toEqual(["peer value"]);
    expect(store2.get(c.s.itemId)?.doc.name).toBe("mine");
  });

  it("a waiting copy is not sent after the page locks, and is made once after the next unlock", async () => {
    const c = await copyFailsToo();
    const before = c.api.pushes.length;
    c.store.close();
    await c.store.sync();
    expect(c.api.pushes.length).toBe(before);
    const store2 = await reloadOver(c.s, c.api);
    expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
    expect(conflictCopies(store2)).toEqual(["peer value"]);
  });

  it("a waiting copy counts among the unsent changes a sign-out asks about, and another account's queue holds none of it", async () => {
    const c = await copyFailsToo();
    expect(await c.store.queuedMutationCount()).toBe(2);
    expect(await (await openVaultCache(c.s.owner.account.userId)).pending()).toEqual([]);
  });

  it("a waiting copy of a vault the person no longer holds is not sent into it", async () => {
    const c = await copyFailsToo();
    c.api.failPushes = true;
    queueVerifiedDelete(c.s, c.api, c.logs, c.api.rev + 5);
    await quietly(() => (c.store as unknown as { pull(): Promise<void> }).pull());
    c.api.failPushes = false;
    const before = c.api.pushes.length;
    await quietly(() => c.store.sync().catch(() => undefined));
    expect(c.api.pushes.slice(before).flat().filter((m) => m.vaultId === c.s.vaultId)).toEqual([]);
    expect(copiesOnServer(c.s, c.api)).toEqual([]);
  });

  it("a waiting copy is not sent while a restore stop holds, and stays in the queue", async () => {
    const c = await copyFailsToo();
    const before = c.api.pushes.length;
    await c.cache.setRestoreStop({ at: Date.now(), cursor: 5, served: 1 });
    try {
      await c.store.sync();
      expect(c.api.pushes.length).toBe(before);
      expect(copiesOnServer(c.s, c.api)).toEqual([]);
      expect((await c.cache.pending()).filter(isCopy(c))).toHaveLength(1);
    } finally {
      clearRestoreStop(c.s.member.account.userId);
      resetRestoreStopHoldsForTest();
    }
  });

  for (const lostAnswer of [false, true]) {
    it(`where the storage refuses the copy it is held in memory and made at the send${lostAnswer ? ", once though its first answer was lost" : ""}; the person's waiting changes are untouched`, async () => {
      const c = await conflictAheadOfNewItem();
      const enqueue = c.cache.enqueue.bind(c.cache);
      vi.spyOn(c.cache, "enqueue").mockImplementation(async (m, pre) => {
        if (isCopy(c)(m)) throw full();
        return enqueue(m, pre);
      });
      const sendFailure = new TypeError("offline");
      const push = c.api.pushMutations.bind(c.api);
      let lost = !lostAnswer;
      vi.spyOn(c.api, "pushMutations").mockImplementation(async (ms) => {
        if (ms.some((m) => m.mutationId === c.newRow.mutationId)) throw sendFailure;
        const resp = await push(ms);
        if (!lost && ms.some(isCopy(c))) {
          lost = true;
          throw new TypeError("the answer was lost");
        }
        return resp;
      });
      const res = await quietly(() => syncResult(c.store));
      expect(res).toBe(sendFailure);
      expect((await c.cache.pending()).map((q) => q.mutationId)).toEqual([c.newRow.mutationId]);
      expect(c.store.hasPendingSync(c.newRow.itemId)).toBe(true);
      vi.restoreAllMocks();
      await c.store.sync();
      expect(await c.cache.pending()).toEqual([]);
      expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
      expect(copiesOfCopies(c.s, c.api)).toEqual([]);
    });
  }

  it("in a browser that keeps no queue, a copy whose send fails is held and made at the next send, and the save stays saved", async () => {
    const s = await scenario("writer");
    const api = new FakeApi();
    api.journal = true;
    const { store } = memberStore(s, api.asClient(), s.member.account);
    api.queue.push({ rev: 5, full: true, vaults: [s.vault, s.member.personalVault], grants: [s.grant, s.member.personalGrant], items: [s.item], removedGrants: [] });
    await store.sync();
    peerSaves(s, api, s.itemId, "peer value");
    const push = api.pushMutations.bind(api);
    let tries = 0;
    vi.spyOn(api, "pushMutations").mockImplementation(async (ms) => {
      if (ms.some((m) => m.itemId !== s.itemId) && tries++ === 0) throw new TypeError("offline");
      return push(ms);
    });
    const res = await quietly(() => store.save(s.itemId, { ...DOC, name: "mine" }, [], undefined, s.vaultId).then(() => "ok", (e: unknown) => e));
    expect(res).toBe("ok");
    vi.restoreAllMocks();
    await store.sync();
    expect(copiesOnServer(s, api)).toEqual(["peer value"]);
    expect(conflictCopies(store)).toEqual(["peer value"]);
    expect(store.get(s.itemId)?.doc.name).toBe("mine");
  });

  /** The seeded item and a second one, both edited here offline while another device saved over each. */
  async function twoConflicts(newItems: number) {
    const { s, api, cache, store } = await seeded("writer");
    stubPersisted(true);
    api.journal = true;
    await store.save(null, { ...DOC, name: "second item" }, [], undefined, s.vaultId);
    const second = store.list().find((i) => i.doc.name === "second item")!.itemId;
    api.offline = true;
    await store.save(s.itemId, { ...DOC, name: "mine" }, [], undefined, s.vaultId);
    if (newItems > 0) await store.save(null, { ...DOC, name: "new item" }, [], undefined, s.vaultId);
    await store.save(second, { ...DOC, name: "mine too" }, [], undefined, s.vaultId);
    if (newItems > 1) await store.save(null, { ...DOC, name: "newer item" }, [], undefined, s.vaultId);
    const queued = await cache.pending();
    peerSaves(s, api, s.itemId, "peer value");
    peerSaves(s, api, second, "peer value too");
    api.offline = false;
    return { s, api, cache, store, queued };
  }

  it("two conflicts in one part make each copy once", async () => {
    const { s, api, cache, store } = await twoConflicts(0);
    await store.sync();
    await store.sync();
    expect(await cache.pending()).toEqual([]);
    expect(copiesOnServer(s, api)).toEqual(["peer value", "peer value too"]);
    expect(copiesOfCopies(s, api)).toEqual([]);
  });

  it("conflicts in parts one and three of four, with part four failing, make each copy once", async () => {
    const { s, api, cache, store, queued } = await twoConflicts(2);
    expect(queued).toHaveLength(4);
    const failure = new TypeError("offline");
    failPartWith(api, queued[3]!, failure);
    const res = await quietly(() => syncResult(store));
    expect(res).toBe(failure);
    expect(copiesOnServer(s, api)).toEqual(["peer value", "peer value too"]);
    expect((await cache.pending()).map((q) => q.mutationId)).toEqual([queued[3]!.mutationId]);
    vi.restoreAllMocks();
    await store.sync();
    expect(await cache.pending()).toEqual([]);
    expect(copiesOnServer(s, api)).toEqual(["peer value", "peer value too"]);
    expect(copiesOfCopies(s, api)).toEqual([]);
  });

  it("a waiting copy is never folded into the person's later edit of the item it copies", async () => {
    const c = await copyFailsToo();
    const copyRow = (await c.cache.pending()).find(isCopy(c));
    expect(copyRow).toBeDefined();
    c.api.offline = true;
    await c.store.save(c.s.itemId, { ...DOC, name: "mine again" }, [], undefined, c.s.vaultId);
    expect((await c.cache.pending()).map((q) => q.mutationId)).toContain(copyRow!.mutationId);
    c.api.offline = false;
    await c.store.sync();
    expect(await c.cache.pending()).toEqual([]);
    expect(copiesOnServer(c.s, c.api).filter((n) => n === "peer value")).toEqual(["peer value"]);
    expect(c.store.get(c.s.itemId)?.doc.name).toBe("mine again");
  });

  it("a copy waiting in the queue two tabs share is made once when both tabs send", async () => {
    const c = await copyFailsToo();
    const { store2 } = await reopen(c.s, c.api);
    // Both tabs' drains at once, with no lock between them (this case has no Web Locks): both send the queue's rows.
    const drain = (st: VaultStore): Promise<void> => (st as unknown as { flushQueue(): Promise<void> }).flushQueue();
    await Promise.all([drain(c.store), drain(store2)]);
    await c.store.sync();
    await store2.sync();
    expect(copiesOnServer(c.s, c.api)).toEqual(["peer value"]);
    expect(copiesOfCopies(c.s, c.api)).toEqual([]);
  });
});
