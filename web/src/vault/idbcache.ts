import type { AccountKeys, Mutation, WireGrant, WireItem, WireVault } from "../api/types";
import type { AccountKeysV2 } from "../api/wire";
import { assertServerKdfParams } from "../crypto/keys";
import { copySealed } from "./copyseal";
import { type RestoreStopMark, restoreStopped } from "./restorestop";

/**
 * Durable web offline cache — the IndexedDB twin of core `VaultCache` /
 * `SqliteVaultCache` (design: docs/design/2026-07-13-web-offline-cache.md §B;
 * native contract: spec 02 §8). At rest it holds item ENVELOPES, grant/vault
 * rows, the sync cursor, the outbound queue, the lifecycle holding area +
 * replay floors, and the web-only cached `accountKeys` — every persisted value
 * is ciphertext or server-visible wire metadata (⊆ the spec 02 §5 table). The
 * decrypted working set stays in memory in `VaultStore`, so `upsertItem` takes
 * the WIRE row only (no decrypted twin at rest — the one deliberate signature
 * divergence from native, §B.3). IndexedDB is async, so the interface is the
 * Promise-returning twin of the sync Kotlin one, not a 1:1 copy.
 *
 * Contract anchors (MUST points from the design, tested in idbcache.test.ts):
 *  - §B.1/§B.2 — one DB per account (`andvari-vault-<userId>`), the §B.2
 *    stores created in version 1 (queue/held/etc. included even though S4
 *    landed later). Version 2 adds the two stores of the conflict copies that
 *    wait with their files (conflictCopies, conflictCopyBodies), made by the
 *    upgrade of a version 1 copy in place; the reads of a copy as it is take
 *    either version, and read those two stores only where they are.
 *  - §B.4 open-time coherence — (i) kv.userId exists and equals the session
 *    userId, else wipe EVERYTHING including the queue (`SqliteVaultCache.init`
 *    parity); (ii) every expected store exists, else wipe + recreate fresh,
 *    unless a queue or holding row waits in the copy; (iii) ANY
 *    open/quota/corruption error ⇒ signal cache-less (`openVaultCache` returns
 *    an `unopened` `NullCache`) and leave the copy as it is: it may hold
 *    changes not yet sent. Doubt ⇒ no trust ⇒ a session without its copy —
 *    never partial trust (invariant A1), never a copy deleted unasked.
 *  - §D.1 clear() — the ENUMERATED 410-resync contract (breaker #2): deletes
 *    items/grants/vaults and resets `kv:cursor` ONLY. It MUST NOT touch
 *    queue/held/consumedDeleteIds/transferSeq (spec 03 §4 safety state) NOR
 *    kv:accountKeys/userId/policy/lastSyncAt — web co-locates accountKeys in
 *    this DB (design §A D5), so a naive kv.clear() would break offline unlock
 *    after any resync-then-lock.
 *  - §D.1 applyPull(fn) — the one-tx commit seam: `fn` synchronously BUFFERS
 *    ops, then everything commits in ONE IndexedDB transaction spanning all
 *    stores. A failed commit leaves the OLD cursor+rows intact (coherent, A1):
 *    memory then runs ahead of disk, and because pulls are driven by the memory
 *    cursor the strict-delta server never re-sends that delta within the
 *    session — so the heal is two-part (S2/S4 as-built): store.ts's CONTIGUITY
 *    GUARD refuses any later delta whose base is ahead of the disk cursor (disk
 *    stays coherent-stale, never stamping a cursor over a gap the server won't
 *    re-send), and hydrate resumes from the DISK cursor so the next session's
 *    first pull re-fetches the whole gap (the server re-delivers every change
 *    with rev > since). Each failed commit counts one stuck-cache strike
 *    (breaker #6); `consecutiveCommitFailures()` exposes
 *    the count. After 3, S2 treats it as a §B.4 coherence failure (attempt
 *    `wipe()`, demote to NullCache for the session) — the ORCHESTRATION is
 *    S2's; S1 exposes the counter + wipe(). The counter is scoped to applyPull
 *    commits (a small standalone write succeeding under quota pressure must
 *    not mask a persistently failing pull commit).
 *  - §D.2a guarded writes — once close()/versionchange has begun, a pending
 *    read/write resolves as a caught no-op (reads fall back to empty), never
 *    an uncaught rejection: a post-push envelope persist may race a sibling
 *    tab's sign-out wipe(); losing that race is harmless (server-committed
 *    rows re-sync at next login).
 *  - §D.2c setAccountKeys keep-old-on-bad-write (breaker #5) — a payload that
 *    LACKS or FAILS the H1 kdfParams floor (`assertServerKdfParams`) never
 *    overwrites a good cached one; the FIRST write is allowed regardless (C3's
 *    read-time assert in the unlock path is the belt; this is the suspenders).
 *  - §E.4 wipe() = deleteDatabase — the ONLY operation that removes cached
 *    accountKeys (sign-out / revoked / definitive-401 / policy-off /
 *    opt-out / coherence-failure rows of the wipe table). Lock RETAINS the
 *    cache (spec 05 T3) — locking is a key-drop, not a data event.
 *  - A2 — putHeld persists the HeldVaultRecord shape WITHOUT `cachedName`
 *    (the one plaintext field of store.ts's in-memory HeldVault; native
 *    `HeldVaultRecord` parity — the name is re-derived from the retained
 *    grant on rehydrate, as core `peekVaultName` does).
 */

export const DB_VERSION = 2;

/** Whether [db] is of a version this build reads: its own, or the version 1 the next open upgrades in place. */
function knownVersion(db: IDBDatabase): boolean {
  return db.version >= 1 && db.version <= DB_VERSION;
}

/** §B.1: one DB per account — `vault-<userId>.db` native parity. */
export const vaultDbName = (userId: string): string => `andvari-vault-${userId}`;

const STORE_KV = "kv";
const STORE_ITEMS = "items";
const STORE_GRANTS = "grants";
const STORE_VAULTS = "vaults";
const STORE_QUEUE = "queue";
const STORE_HELD = "held";
const STORE_CONSUMED = "consumedDeleteIds";
const STORE_TRANSFER = "transferSeq";
/** Root cause A §5.1 INV-HOME (branch A1b): kv-row prefixes, again no new object store. Both survive the §D.1 clear
 *  (a server-triggered 410 wipes the row stores, never the homes) and die with wipe(). */
const KV_ITEM_HOME = "itemHome:";
const KV_QUARANTINE = "quarantine:";
const KV_SERVED_LIST = "servedList:";
/** The queue rows whose change a kept item row holds, written with that row (see VaultCache.upsertItem). */
const KV_CARRIED = "carried:";
const KV_LOG_RECORD = "logRecord:";
/**
 * The per-item counter's state of one item (itemcounter.ts), kv rows keyed by the item's id under these prefixes. Like the
 * homes they survive the enumerated clear (a resync keeps every mark) and die with wipe(). `itemV:`: the mark's text
 * ("v" or "v:d"); `item.aside.`: a row set aside as served; `item.keptdeleted.`: the live row of an item kept deleted;
 * `item.copysource.`: an envelope held here that a conflict copy is owed from, one row for each such version, keyed by
 * the id of that copy's mark ({@link copyPutKey}) in place of the item's id; `item.unjudged.`: a live row served that
 * did not open while an envelope held here does, parked and judged when the vault reads again.
 */
export type ItemCounterPrefix = "itemV:" | "item.aside." | "item.keptdeleted." | "item.copysource." | "item.unjudged.";
const ITEM_COUNTER_PREFIXES: readonly ItemCounterPrefix[] = ["itemV:", "item.aside.", "item.keptdeleted.", "item.copysource.", "item.unjudged."];

/**
 * The key, in the `kv` store, of a row of the per-item counter's state under [prefix]: [key] is the item's id, or for a
 * copy's source the id of that copy's mark.
 */
export const itemCounterRowKey = (prefix: ItemCounterPrefix, key: string): string => `${prefix}${key}`;

/** The start of every {@link copyPutKey}. */
const COPY_PUT_PREFIX = "item.copyput.";

/**
 * The key, in the `kv` store, of the mark of the conflict copy this browser owes from one version it held ([markId]
 * names that version of that item): at rest before the copy's put leaves. Its state is "put" until this browser's own
 * answer says the server kept that put and the line that an older version won is said, then "said", which it stays, so
 * that the copy is never put again and its line never said twice, from another tab or after a reload. Like the
 * counter's rows it survives the enumerated clear and dies with wipe(). A page that lets go of the copy reads the marks
 * of the copies it owes into its memory with their sources, and the marks stay; where the copy stays, each one not taken
 * yet is closed there as a taken one is, since that page alone acts on it now ({@link VaultCache.moveCopyRecords}).
 */
export const copyPutKey = (markId: string): string => `${COPY_PUT_PREFIX}${markId}`;

/**
 * The mark of a {@link copyPutKey} row: the item the copy is owed for and its vault, the id the copy goes under and the
 * change id of its put (every send of that put, a re-send after a lost answer or a reload included, goes under the same
 * two), and whether its line was said. "given-up": the copy was given up (its files could not be sent, or the server
 * refused it for good): the version it was owed from stays kept with its source, and the copy is never sent again, from
 * any tab or after a reload, and no clear of the item's flag goes for it.
 */
export interface CopyPutMark {
  itemId: string;
  vaultId: string;
  copyId: string;
  mutationId: string;
  state: "put" | "said" | "given-up";
}

/**
 * One version a given-up conflict copy was owed from, kept with its vault in the holding area once that vault left the
 * account: the item, its source as it was kept (sealed, as at rest), and its mark, which says given up.
 */
export interface HeldGivenUp {
  readonly itemId: string;
  readonly source: WireItem & { readonly copyOfRev?: number; readonly copyOfAt?: number };
  readonly mark: CopyPutMark;
}

/** [value] as a {@link CopyPutMark}; null where there is none, or it does not read as one. */
export function copyPutMarkOf(value: unknown): CopyPutMark | null {
  if (value === null || typeof value !== "object") return null;
  const m = value as Partial<Record<keyof CopyPutMark, unknown>>;
  const { itemId, vaultId, copyId, mutationId } = m;
  const state = m.state === "put" || m.state === "said" || m.state === "given-up" ? m.state : null;
  const named = (s: unknown): s is string => typeof s === "string" && s !== "";
  if (!named(itemId) || !named(vaultId) || !named(copyId) || !named(mutationId) || state === null) return null;
  return { itemId, vaultId, copyId, mutationId, state };
}

/**
 * What {@link VaultCache.moveCopyRecords} did: "moved", with the marks it read (by mark id, as they were read) and
 * whether it took the sources out of the copy and closed there the marks not taken yet ([removed]); "closed", where the
 * connection was closed already, so that nothing was read; "failed", where its transaction did not commit, so that
 * nothing was moved.
 */
export type CopyRecordsMoved =
  | { readonly kind: "moved"; readonly marks: ReadonlyMap<string, CopyPutMark>; readonly removed: boolean }
  | { readonly kind: "closed" }
  | { readonly kind: "failed" };

/**
 * How the connection under a live store closed ({@link VaultCache.onClosed}): another connection deletes the copy
 * ("deleting") or opens it at a newer version ("upgrading"), or the browser closed it ("forced").
 */
export type CacheClosed = "deleting" | "upgrading" | "forced";

/**
 * Version 2: a conflict copy of an item with files that has not reached the server, one row per copy
 * (`{ copyId, sealed, owner }`): the job sealed whole under the account's own key (Account.sealLocalRecord, whose
 * associated data names the account). The copy's id and its owner, the account it was kept for, are all that is in
 * the clear, so the copy is counted as a change not sent while locked too, and only as its owner's. A row kept before
 * owners were named has no owner: it is nobody's here, never opened, removed or counted.
 */
const STORE_CONFLICT_COPIES = "conflictCopies";
/**
 * Version 2: the file bodies of those copies, upload-ready and sealed again under the account's own key, one row per
 * file (`{ key: "<copyId>:<newId>", copyId, newId, sealed, owner }`). They go with their copy's row, in one transaction.
 */
const STORE_CONFLICT_BODIES = "conflictCopyBodies";
const CONFLICT_STORES = [STORE_CONFLICT_COPIES, STORE_CONFLICT_BODIES] as const;

/**
 * A conflict copy kept at rest ({@link VaultCache.conflictCopyJobs}): its id, its job as sealed, and the account it was
 * kept for ([owner], in the clear; absent on a row kept before owners were named).
 */
export interface KeptConflictCopy {
  readonly copyId: string;
  readonly sealed: Uint8Array;
  readonly owner?: string;
}

/**
 * One kept file body of a conflict copy ({@link VaultCache.conflictCopyBodies}): the copy's file id, its body as sealed,
 * and the account it was kept for ([owner], as {@link KeptConflictCopy.owner}).
 */
export interface KeptConflictBody {
  readonly newId: string;
  readonly sealed: Uint8Array;
  readonly owner?: string;
}

/** [owner] as a row's field: a row of no owner keeps none. */
const ownerField = (owner: string | undefined): { owner?: string } => (owner === undefined ? {} : { owner });

/** Every §B.2 store — all created in version 1, all spanned by the pull tx. */
const ALL_STORES = [
  STORE_KV,
  STORE_ITEMS,
  STORE_GRANTS,
  STORE_VAULTS,
  STORE_QUEUE,
  STORE_HELD,
  STORE_CONSUMED,
  STORE_TRANSFER,
] as const;

/** Why a held vault left the live set — structurally store.ts's RemovedReason
 *  (declared locally so idbcache stays import-cycle-free of store.ts). */
export type HeldReason = "removed" | "left" | "deleted" | "transferred";

/**
 * The persisted holding-area record — core `HeldVaultRecord` twin: the vault
 * row, the retained grant blob (normative — held ciphertext is dead bytes
 * without it), the re-sealed ciphertext item snapshot, and the parked
 * mutations replayed on restore (F21). Ciphertext/wire material ONLY — the
 * in-memory `HeldVault.cachedName` is deliberately NOT part of this record
 * (invariant A2); putHeld strips it.
 */
export interface HeldVaultRecord {
  vault: WireVault;
  grant: WireGrant | null;
  items: WireItem[];
  reason: HeldReason;
  verified: boolean;
  purgeAt?: number;
  deleteId?: string;
  parked: Mutation[];
  expungeAt: number;
  /**
   * Design §3.8, §3.12: this account's own wrap of the vault's key under its UVK (the self-wrap's form, bound to the
   * log's genesis), so items can still be copied out of the held copy. Absent on records made before it was kept.
   */
  ownWrap?: string;
  /** This account deleted the vault itself (its copy is held all the same, design §3.8). Absent on older records. */
  byMe?: true;
  /**
   * Not a removed vault's copy: the items of a vault this browser still has (the personal vault, or a shared vault still
   * listed) that a full list neither carried nor marked as deleted, set aside here. Kept under its own key
   * ({@link heldRowKey}), beside any held copy of the same vault. Absent on every other record.
   */
  setAside?: true;
  /**
   * Items set aside only: the ids of those the server has sent again since, in their own vault, with other content than
   * the copy kept here; the person was told of each once. Absent where there is none.
   */
  otherContentTold?: string[];
  /**
   * A removed vault's copy only: the ids of items it holds whose deletion a pull applied while it was held, each taken
   * out again when a live row of the item is applied. The items stay in the copy; putting the vault back leaves them
   * out. Absent where there is none, and on records made before it was kept (read as none).
   */
  deletedServed?: string[];
  /**
   * A removed vault's copy only: the versions of its items whose conflict copies were given up, each kept with its
   * source and its mark ({@link HeldGivenUp}). They go with the held copy, and come back with the vault, still given up.
   * Absent where there is none.
   */
  givenUp?: HeldGivenUp[];
}

/** The held store's key of a record: the vault's id, or for items set aside from it, the id with a prefix of its own. */
export function heldRowKey(vaultId: string, setAside: boolean): string {
  return setAside ? `set-aside:${vaultId}` : vaultId;
}

/** §A row 8: the last-known policy bits honored on offline boot (kv:policy). */
export interface CachePolicy {
  offlineCacheAllowed: boolean;
}

/**
 * S4 M2 (2026-07-14 re-review): the OPTIONAL durable twin of store.ts's in-memory
 * pre-edit snapshot, riding its mutation's queue row so a denial classified only
 * AFTER a restart can still revert the optimistic apply (the ordinary flow: edit
 * offline → close the browser → reopen → reconnect → denied — a delta server never
 * re-delivers the unchanged row, so without this the refused value displays forever).
 * LOCAL-ONLY: never part of `mutation`, never pushed. Ciphertext-only at rest (A2):
 * `pre` carries the pre-edit envelope RE-SEALED at enqueue time (`null` = the
 * mutation created the item; revert = drop it). ADDITIVE, no migration: IDB rows are
 * schemaless, so rows written before this field read back with `preEdit` undefined
 * and keep the pre-M2 behavior (write-refused notice, no revert).
 */
export interface QueuedPreEdit {
  op: "put" | "delete";
  /** The sealed pre-edit envelope (itemId/vaultId live on the queue row's mutation). */
  pre: { rev: number; updatedAt: number; formatVersion: number; attachmentIds: string[]; blob: string } | null;
  /** For op "put": the optimistic (rev, updatedAt) pair that gates the revert. */
  optimisticRev: number;
  optimisticUpdatedAt: number;
}

/**
 * The buffered-op surface `applyPull(fn)` hands to its callback (§D.1). Calls
 * only RECORD ops; nothing touches IndexedDB until fn returns, then every
 * recorded op executes in issue order inside ONE transaction over all stores
 * (cursor last is the CALLER's ordering duty, as in core `SyncEngine`). The
 * 410-resync shape is `b.clear()` followed by the full snapshot + setCursor —
 * one tx, so a failed commit strands neither half.
 */
export interface PullBatch {
  setCursor(rev: number): void;
  setLastSyncAt(at: number): void;
  /** [served]: the row is the server's own answer, so its file list is the one the server binds ({@link ServedListMark}). */
  upsertItem(wire: WireItem, served?: boolean): void;
  deleteItem(itemId: string): void;
  upsertGrant(grant: WireGrant): void;
  upsertVault(vault: WireVault): void;
  dropVault(vaultId: string): void;
  /**
   * The §D.1 enumerated clear — same contract as the standalone method. [keep]: vaults whose item, grant and vault rows
   * stay as they are (a 410 resync's vault that the fresh list leaves out while its verified log still names this
   * account: kept, as a removal the log does not show keeps it). Read when the commit runs.
   */
  clear(keep?: ReadonlySet<string>): void;
  enqueue(mutation: Mutation): void;
  dequeue(mutationId: string): void;
  dropPending(vaultId: string): void;
  markStagedDenied(mutationId: string): void;
  putHeld(held: HeldVaultRecord & { cachedName?: string }): void;
  /** [vaultId]: the record's key in the held store, {@link heldRowKey} (a vault's id for its held copy). */
  removeHeld(vaultId: string): void;
  addConsumedDeleteId(deleteId: string): void;
  setLastVerifiedTransferSeq(vaultId: string, seq: number): void;
  /** Root cause A §5.1 INV-HOME (branch A1b): record an itemId's home (only ever written while absent). */
  setItemHome(itemId: string, vaultId: string): void;
  /** Root cause A §5.1 INV-HOME (branch A1b): one served row refused by INV-HOME (ciphertext, never applied). */
  addQuarantined(item: WireItem): void;
  /** A shared vault's adoption record ({@link VaultLogRecord}), in the same commit as the rows or held copy it describes. */
  setLogRecord(rec: VaultLogRecord): void;
  /** The record of a vault of which this browser holds nothing any more. */
  removeLogRecord(vaultId: string): void;
  /**
   * One row of the per-item counter's state ({@link ItemCounterPrefix}) under [key]: the item's id, or for a copy's
   * source the id of that copy's mark; [value] null takes it out.
   */
  setItemCounterRow(prefix: ItemCounterPrefix, key: string, value: string | WireItem | null): void;
}

/**
 * The mark beside a kept item row that a pull wrote: its file list is the one the server served for that row. It is kept
 * in the key-value store under `servedList:<itemId>`, so the row itself stays the exact wire row, and it counts only for
 * the row of that revision and time. Every other writer of the row takes it out in the same commit.
 */
export interface ServedListMark {
  readonly rev: number;
  readonly updatedAt: number;
}

/**
 * What decides, across a reload, whether a removal from a shared vault is still owed: the number of the vault log's
 * `add` entry under which this browser adopted the vault ([carried] false), or under which it last carried a removal out
 * (the held copy and its notice; [carried] true). Written in the same commit as what it describes, so the rows and the
 * record never say two things. Kept in the key-value store under `logRecord:<vaultId>`, which the full list's clear does
 * not touch.
 */
export interface VaultLogRecord {
  readonly vaultId: string;
  readonly addSeq: number;
  readonly carried: boolean;
}

/**
 * The web VaultCache port — the TypeScript twin of core `VaultCache` (§B.3),
 * async where IndexedDB requires. This surface FREEZES at S1: S2 (store
 * cache-through + hydrate), S3 (offline unlock + wipe wiring) and S4 (durable
 * queue) build against exactly this. Enumerators absent from the native
 * interface (`consumedDeleteIds()`, `transferSeqs()`, `lastSyncAt()`,
 * `policy()`) exist because §D.4 hydrate rebuilds store.ts's in-memory maps
 * from disk — native reads those lazily per-row instead.
 */
export interface VaultCache {
  /** false on NullCache — the §B.5 "signal cache-less" bit for the caller/UI. */
  readonly durable: boolean;
  /** true only on the NullCache that {@link openVaultCache} answers where the account's copy did not open: the copy is
   *  kept as it is (it may hold unsent changes), and the session that runs on this one runs without it. */
  readonly unopened?: boolean;

  cursor(): Promise<number>;
  setCursor(rev: number): Promise<void>;
  /** kv:lastSyncAt — restored by hydrate so "vault as of last sync <t>" stays honest (§D.4). */
  lastSyncAt(): Promise<number | null>;

  /** WIRE row only — no decrypted twin at rest (§B.3; A2). Tombstone handling
   *  (delete vs upsert) is the caller's pull logic, as in core SyncEngine. A row written here is not a served one: its
   *  {@link ServedListMark} goes in the same commit. [carried]: the mutation ids of the queue rows whose change this row
   *  holds, kept beside it under `carried:<itemId>` in the same commit; a row written without them holds none (every
   *  other writer, a pull included, and a row kept by an older build). */
  upsertItem(wire: WireItem, carried?: readonly string[]): Promise<void>;
  deleteItem(itemId: string): Promise<void>;
  /** All persisted ciphertext envelopes — cold-start rehydration input. */
  envelopes(): Promise<WireItem[]>;
  /** The envelopes and, read in the same transaction, the queue rows each one holds (by item id; none listed for a row
   *  that holds none), so the rows named are the ones of the very envelope read. */
  envelopesWithCarried(): Promise<{ items: WireItem[]; carried: Map<string, string[]> }>;
  /** The {@link ServedListMark} of each kept row a pull wrote, by item id. A row with none (any other writer, or a row
   *  kept by an older build) is not marked. */
  servedLists(): Promise<Map<string, ServedListMark>>;

  upsertGrant(grant: WireGrant): Promise<void>;
  grants(): Promise<WireGrant[]>;
  upsertVault(vault: WireVault): Promise<void>;
  vaults(): Promise<WireVault[]>;
  /** removedGrants (spec 03 §4): purge the grant, the vault row, and its items. */
  dropVault(vaultId: string): Promise<void>;

  /** §D.1 ENUMERATED contract — see the module doc. */
  clear(): Promise<void>;
  /** §D.1 one-tx commit seam — see PullBatch. Rejects on a failed commit (the
   *  caller's in-memory state is then ahead of disk — safe, A1) unless the
   *  cache is closed, in which case it resolves as a caught no-op (§D.2a). */
  applyPull(fn: (batch: PullBatch) => void): Promise<void>;
  /** Consecutive applyPull commit failures (breaker #6) — 3 ⇒ S2 demotes. */
  consecutiveCommitFailures(): number;

  /** Durable outbound queue (S4 consumes; stores exist from v1). Re-enqueueing
   *  an existing mutationId returns the row to the pushable state at the queue
   *  TAIL (SqliteVaultCache INSERT OR REPLACE parity). `preEdit` (M2, additive)
   *  optionally rides the row LOCALLY — see QueuedPreEdit; a re-enqueue without
   *  one clears any prior snapshot (fresh row, replay parity).
   *  CR-01 (compliance 2026-07-15): resolves TRUE iff the row VERIFIABLY landed
   *  (the mutationId re-read inside the same tx after the write, the setAccountKeys
   *  pattern). A closed/force-wiped cache resolves every write as a guarded no-op
   *  (§D.2a) — it now reports FALSE so the caller can refuse the queue and do the
   *  real send, never report a black-holed write as success. */
  enqueue(mutation: Mutation, preEdit?: QueuedPreEdit): Promise<boolean>;
  /** FIFO, EXCLUDING staged-denied rows — never re-push a denied mutation. */
  pending(): Promise<Mutation[]>;
  /** M2 (additive): every queue row's durable pre-edit snapshot (pending AND
   *  staged-denied — either may be classified a genuine denial after a restart),
   *  keyed by the row's mutation. Rows without one are omitted. */
  queuedPreEdits(): Promise<{ mutationId: string; itemId: string; vaultId: string; preEdit: QueuedPreEdit }[]>;
  /** Remove a queue row (any state — pending or staged-denied). */
  dequeue(mutationId: string): Promise<void>;
  /** Drop queued mutations targeting vaultId, staged or not (spec 03 §4). */
  dropPending(vaultId: string): Promise<void>;
  /** Durably stage a denied row (spec 03 §11 / F21); unknown id = no-op. */
  markStagedDenied(mutationId: string): Promise<void>;
  /** All staged-denied rows (FIFO) — reloaded into staging on hydrate. */
  stagedDenied(): Promise<Mutation[]>;

  /** Persists the record MINUS `cachedName` (A2) — pass store.ts's HeldVault as-is. */
  putHeld(held: HeldVaultRecord & { cachedName?: string }): Promise<void>;
  getHeld(vaultId: string): Promise<HeldVaultRecord | null>;
  heldVaults(): Promise<HeldVaultRecord[]>;
  /** [vaultId]: the record's key in the held store, {@link heldRowKey} (a vault's id for its held copy). */
  removeHeld(vaultId: string): Promise<void>;

  addConsumedDeleteId(deleteId: string): Promise<void>;
  isConsumedDeleteId(deleteId: string): Promise<boolean>;
  /** §D.4 hydrate enumerator (web-only; native checks per-row instead). */
  consumedDeleteIds(): Promise<string[]>;
  lastVerifiedTransferSeq(vaultId: string): Promise<number>;
  setLastVerifiedTransferSeq(vaultId: string, seq: number): Promise<void>;
  /** §D.4 hydrate enumerator (web-only). */
  transferSeqs(): Promise<{ vaultId: string; seq: number }[]>;
  /** Root cause A §5.1 INV-HOME (branch A1b; core `VaultCache.itemHome` twin): every recorded home, for hydrate. */
  itemHomes(): Promise<{ itemId: string; vaultId: string }[]>;
  /** Root cause A §5.1 INV-HOME (branch A1b): the quarantined rows, for diagnosis only (never listed or exported). */
  quarantined(): Promise<WireItem[]>;
  /** Every shared vault's adoption record ({@link VaultLogRecord}), for hydrate. */
  logRecords(): Promise<VaultLogRecord[]>;
  /**
   * Every row of the per-item counter's state under [prefix], by its key (the item's id; for a copy's source, the id of
   * that copy's mark), as kept (for hydrate, and its seam's read).
   */
  itemCounterRows(prefix: ItemCounterPrefix): Promise<Map<string, unknown>>;
  /** {@link PullBatch.setItemCounterRow} outside a pull: one row, in a transaction of its own. */
  setItemCounterRow(prefix: ItemCounterPrefix, key: string, value: string | WireItem | null): Promise<void>;
  /**
   * What a push answer told of [itemId], in one transaction: the counter's rows of the item ([rows], each as
   * {@link setItemCounterRow} writes it, under its own key where one is given, else under the item's id) and, where
   * [flagged] is not null, the server's conflict flag on the item's row kept here (what {@link readWaitingFlagged} reads).
   * A row not kept here, or kept deleted, is left as it is.
   */
  keepItemAtRest(itemId: string, rows: readonly (readonly [ItemCounterPrefix, string | WireItem | null, string?])[], flagged: boolean | null): Promise<void>;
  /**
   * The mark [mark] of the conflict copy [markId] ({@link copyPutKey}) kept at rest before its put leaves, in one
   * transaction that reads it back, unless a mark of it is kept already: that one stays as it is, so every send of
   * the put goes under one copy id and one change id. Answers the mark kept, once that transaction has committed with
   * it there; null where nothing was kept (a closed or sealed copy, or a transaction that did not commit). Throws
   * where the write fails.
   */
  keepCopyPut(markId: string, mark: CopyPutMark): Promise<CopyPutMark | null>;
  /**
   * The mark of the conflict copy [markId] taken, on this browser's own answer that the server kept the copy's put:
   * in one transaction, a mark that says the copy was put and not said yet becomes the note that its line is said.
   * Answers true where this call took it (its caller says the line, and no other caller, in any tab, does), false
   * where there is none to take (no such mark, or its line was said already), and null where nothing was taken (a
   * closed or sealed copy, or a transaction that did not commit). Each answer is known only once that transaction has
   * committed. Throws where the write fails. [to] "given-up": the copy was given up instead: a mark that says put
   * becomes given up, and where none is kept, [mark] is kept as given up; a mark said or given up already stays as it
   * is (false).
   */
  takeCopyPut(markId: string, to?: "said" | "given-up", mark?: CopyPutMark): Promise<boolean | null>;
  /** Every mark of a conflict copy's put kept here ({@link copyPutKey}) that reads as one, by mark id; for hydrate. */
  copyPutMarks(): Promise<Map<string, CopyPutMark>>;
  /**
   * The records of the conflict copies a page owes from the versions it holds, named by the ids of their marks
   * ([markIds]: each version's copy source, and its copy's mark, {@link copyPutKey}) moved out of this copy as the page
   * lets go of it, in one transaction made at the call, so that a close made just after lets it finish: the marks are
   * read and, where the copy stays after the page lets go of it ([stays]), the sources are taken out of it in that same
   * transaction, so that no page loaded over it later owes those copies. The marks stay, and in that same transaction
   * each one not taken yet is closed there as a taken one is: the page holds it now with its source, and alone sends that
   * copy again, under the mark's ids, and says its line; a page that still uses the copy, or is loaded over it later,
   * finds the mark taken and sends and says nothing of that copy. The marks are answered as they were read. A copy that
   * goes, or one sealed for its removal (it takes no write, and is removed before it is opened again), is only read.
   * Answers what it did once that transaction has ended ({@link CopyRecordsMoved}). Never throws.
   */
  moveCopyRecords(markIds: ReadonlySet<string>, stays: boolean): Promise<CopyRecordsMoved>;

  /** Cached server accountKeys payload (§A row 6) — the offline-unlock input.
   *  Returned RAW: the C3 read-time `assertServerKdfParams` gate belongs to
   *  the unlock path (S3), exactly like Android's cachedAccountKeys().takeIf. */
  accountKeys(): Promise<AccountKeys | null>;
  /** §D.2c keep-old-on-bad-write — resolves true iff the payload was written. */
  setAccountKeys(keys: AccountKeys): Promise<boolean>;
  /** The post-cut-over account keys with their genesis (spec 02 §8), for an offline unlock through openAccount. */
  accountKeysV2(): Promise<AccountKeysV2 | null>;
  /**
   * Whether a row for {@link accountKeysV2} is stored at all, usable or not: at an unlock, a copy whose keys cannot be
   * read (a row that is not a usable key set) is told apart from a copy that holds no keys yet (spec 01 §7).
   */
  hasAccountKeysV2Row(): Promise<boolean>;
  setAccountKeysV2(keys: AccountKeysV2): Promise<boolean>;
  /**
   * The wraps of password changes sent with no answer yet (spec 01 §7), kept beside the copy of the account keys, oldest
   * first, as core keeps its pending record: an offline unlock opens with either password until the server's word
   * settles them. A row that is not a list of wraps reads as none.
   */
  pendingWraps(): Promise<PendingWrap[]>;
  /** Replaces that list; an empty one removes the row. Resolves true iff it was written. */
  setPendingWraps(wraps: readonly PendingWrap[]): Promise<boolean>;
  /**
   * Design §3.13: the half-made new vaults of stopped moves that wait for their deletion (store.ts `halfMadeDue`), kept
   * across a reload. Their ids, in the clear as every vault row's id is, each with the copies the move made in it (each
   * copy's item id and its revision at the server, which every item row also carries in the clear), so that it is
   * deleted only while it holds nothing else; a name is read from the vault's own sealed meta when it is needed, never
   * kept here. A row that is not such a list reads as none; an entry kept as a bare id (before the copies were kept)
   * reads with `copies: null` (not known: such a vault is deleted only while it holds nothing at all).
   */
  halfMadeDue(): Promise<HalfMadeDueRow[]>;
  /** Replaces that list; an empty one removes the row. Resolves true iff it was written. */
  setHalfMadeDue(rows: readonly HalfMadeDueRow[]): Promise<boolean>;
  /** R41 (audit H67): drop the cached accountKeys row and NOTHING else — the offline queue,
   *  envelopes and holding all survive. Called on exactly one verdict: the cached payload is
   *  STRUCTURALLY damaged (not decodable base64url / an envelope version this build does not
   *  implement), which is unusable by construction and unusable identically forever, so keeping
   *  it only guarantees the same terminal on every later attempt. Dropping it forces the next
   *  unlock online, where a healthy server row self-heals the cache. Deliberately NOT a wipe:
   *  the member's unsent offline edits are not implicated by a bad key blob. */
  clearAccountKeys(): Promise<void>;
  policy(): Promise<CachePolicy | null>;
  setPolicy(policy: CachePolicy): Promise<void>;
  /**
   * The copy's own mark that this browser stopped after a jump of the server's counter (vault/restorestop.ts), or null.
   * A kv row of its own: the 410 resync's clear keeps it, and only {@link wipe} removes it. A row that is there but does
   * not read as a mark still reads as a mark (the safer side).
   */
  restoreStop(): Promise<RestoreStopMark | null>;
  /** Writes that mark. Resolves true iff it was written. */
  setRestoreStop(mark: RestoreStopMark): Promise<boolean>;

  /**
   * The conflict copies of items with files that wait for the server, each as its job was sealed (the store opens them).
   * Kept like the queue: the full list's clear keeps them, and only {@link wipe} (or {@link dropConflictCopy}) removes
   * them. On a cache with no copy at rest, the ones this session keeps in memory.
   */
  conflictCopyJobs(): Promise<KeptConflictCopy[]>;
  /**
   * Keeps (or replaces) the sealed job of [copyId], naming [owner] beside it. Resolves true iff it was kept. A record
   * already kept under [copyId] for which [stands] answers true is not replaced (resolves false): it is looked at and
   * written in one transaction, so another tab's record cannot come between the two.
   */
  putConflictCopyJob(copyId: string, sealed: Uint8Array, owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean>;
  /** The kept file bodies of [copyId], each as sealed, never opened, with the owner each names. */
  conflictCopyBodies(copyId: string): Promise<KeptConflictBody[]>;
  /** Keeps every body of [copyId] in one transaction (each replacing one kept before), each naming [owner]. Resolves true iff all were kept. */
  putConflictCopyBodies(copyId: string, bodies: readonly KeptConflictBody[], owner?: string): Promise<boolean>;
  /**
   * Keeps (or replaces) the sealed job of [copyId] with [bodies] as its only kept bodies, in one transaction: every body
   * kept before for [copyId] that names [owner] goes in that same transaction. Where [stands] answers true for a record
   * already kept under [copyId], nothing is written (resolves false), as {@link putConflictCopyJob}. Resolves true iff all
   * was written.
   */
  putConflictCopyFresh(copyId: string, sealed: Uint8Array, bodies: readonly KeptConflictBody[], owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean>;
  /**
   * The job of [copyId] and every body kept for it, gone in one transaction (the copy is on the server, or given up).
   * With [owner], only the rows that name that owner go: a row of another account, or of no owner, stays.
   */
  dropConflictCopy(copyId: string, owner?: string): Promise<void>;

  /** §E.4: deleteDatabase — envelopes, queue, holding AND accountKeys. Never
   *  rejects (demotion "attempts" it); the instance is closed afterwards. */
  wipe(): Promise<void>;
  /** Close the connection; every later call resolves as a caught no-op (§D.2a).
   *  Sync so the sign-out storage listener can call it before phase change (§D.5.3). */
  close(): void;

  /** CR-01 (compliance 2026-07-15): fired ONCE when the connection closes out from
   *  under the live store — the browser force-closes it (eviction/corruption →
   *  `onclose`) or a sibling tab / session-level wipe deletes the DB
   *  (`deleteDatabase` → `versionchange`). VaultStore points this at its
   *  `demoteCache()` so a closed cache can never linger with `durable=true` and
   *  silently swallow offline writes. NOT fired by the programmatic `close()`
   *  (the store already owns that path); NullCache never fires it. [how]: how it closed ({@link CacheClosed}). On a
   *  versionchange it is fired before this connection closes itself, so that a transaction the store makes then still
   *  runs (the close lets it finish); on the browser's own close, after. */
  onClosed?: (how: CacheClosed) => void;
}

// ---- small IDB plumbing ------------------------------------------------------

interface KvRow {
  key: string;
  value: unknown;
}

interface QueueRow {
  seq?: number; // injected by the key generator on add()
  mutationId: string;
  vaultId: string;
  staged: 0 | 1;
  mutation: Mutation;
  /** M2 (additive, LOCAL-ONLY — never pushed): the durable pre-edit snapshot.
   *  Absent on rows written before the field existed (schemaless — no migration). */
  preEdit?: QueuedPreEdit;
}

type HeldRow = HeldVaultRecord & { vaultId: string };

function factory(): IDBFactory | undefined {
  try {
    // Access can THROW in some privacy modes, not just be undefined (§B.5).
    return (globalThis as { indexedDB?: IDBFactory }).indexedDB ?? undefined;
  } catch {
    return undefined;
  }
}

/** Feature-detect (§B.5): absent/blocked IndexedDB ⇒ the caller runs on NullCache. */
export function idbSupported(): boolean {
  return factory() !== undefined;
}

function req<T>(r: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error ?? new Error("IndexedDB request failed"));
  });
}

function txDone(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error ?? new Error("IndexedDB transaction aborted"));
    // A failed request aborts the tx (we never preventDefault) — onabort settles it.
  });
}

/** deleteDatabase that never rejects (wipe is an ATTEMPT, §D.1/§E.4). It waits
 *  out `blocked`: §D.5.3 — every sibling connection self-closes on versionchange,
 *  so completion is prompt. */
function deleteDb(f: IDBFactory, name: string): Promise<void> {
  return new Promise((resolve) => {
    let r: IDBOpenDBRequest;
    try {
      r = f.deleteDatabase(name);
    } catch {
      resolve();
      return;
    }
    r.onsuccess = () => resolve();
    r.onerror = () => resolve();
  });
}

/**
 * Opens [name] as it is, never creating it: null when it does not exist (the create that `open` would begin is
 * aborted, so nothing is minted). Rejects when an existing database cannot be opened. The handle closes itself on
 * a sibling's versionchange, so it never blocks a wipe.
 */
function openExisting(f: IDBFactory, name: string): Promise<IDBDatabase | null> {
  return new Promise((resolve, reject) => {
    let missing = false;
    let r: IDBOpenDBRequest;
    try {
      r = f.open(name);
    } catch (e) {
      reject(e instanceof Error ? e : new Error("IndexedDB open failed"));
      return;
    }
    r.onupgradeneeded = () => {
      missing = true;
      try {
        r.transaction?.abort();
      } catch {
        /* already aborting */
      }
    };
    r.onsuccess = () => {
      const db = r.result;
      db.onversionchange = () => db.close();
      resolve(db);
    };
    r.onerror = () => (missing ? resolve(null) : reject(r.error ?? new Error("IndexedDB open failed")));
  });
}

/** What waits in a copy, read without changing it (see {@link readWaiting}). */
export type WaitingRead =
  /** This browser keeps no copy of the account. */
  | { readonly kind: "none" }
  /** A copy exists and cannot be read (another schema, another owner, a broken store, a failed read). */
  | { readonly kind: "unreadable" }
  /** The queue's rows not yet refused ([pending], in order), the rows the server refused for their vault ([staged]),
   *  the number of changes parked with vaults held back, and whether the copy carries its own stop after a jump of the
   *  server's counter ([stopped], vault/restorestop.ts), and its cursor ([cursor]: 0 where none is kept, null where the
   *  row holds something that is not a whole number of at least 0). [conflictCopies]: how many conflict copies of items
   *  with files wait in it for the server (each one change not sent; counted by their rows, without any key). Where asked
   *  for ({@link readWaitingFlagged}), the items whose live row the copy keeps with the server's conflict flag ([flagged]). */
  | {
      readonly kind: "read";
      readonly pending: Mutation[];
      readonly staged: Mutation[];
      readonly parked: number;
      readonly stopped: boolean;
      readonly cursor: number | null;
      readonly conflictCopies: number;
      readonly flagged?: ReadonlySet<string>;
    };

/**
 * The changes that wait in [userId]'s copy, and whether it carries its own stop, read in one read-only transaction over
 * the copy as it is: nothing is made (no copy is created by asking), repaired or deleted (a copy that exists and cannot
 * be opened stays, and reads as `unreadable`, never as empty). Never rejects.
 */
export function readWaiting(userId: string): Promise<WaitingRead> {
  return readWaitingWith(userId, false);
}

/**
 * {@link readWaiting}, with the items whose live row the copy keeps with the server's conflict flag ([flagged]) read in
 * the same transaction, as the store counts a row flagged when it loads the copy. A change waiting over such a row keeps
 * the flag with its row (the store writes it so), and a flag a push answer told reaches the row with that answer
 * ({@link VaultCache.keepItemAtRest}), so this is what a reload of the copy would know. Never rejects.
 */
export function readWaitingFlagged(userId: string): Promise<WaitingRead> {
  return readWaitingWith(userId, true);
}

async function readWaitingWith(userId: string, withFlags: boolean): Promise<WaitingRead> {
  const f = factory();
  if (!f) return { kind: "none" };
  let db: IDBDatabase | null;
  try {
    db = await openExisting(f, vaultDbName(userId));
  } catch {
    return { kind: "unreadable" };
  }
  if (db === null) return { kind: "none" };
  try {
    if (!knownVersion(db) || !hasAllStores(db)) return { kind: "unreadable" };
    // A version 1 copy (not opened by this build yet) holds no conflict copy.
    const withCopies = db.objectStoreNames.contains(STORE_CONFLICT_COPIES);
    const stores = withCopies ? [STORE_KV, STORE_QUEUE, STORE_HELD, STORE_CONFLICT_COPIES] : [STORE_KV, STORE_QUEUE, STORE_HELD];
    const tx = db.transaction(withFlags ? [...stores, STORE_ITEMS] : stores, "readonly");
    const [owner, rows, held, stopRow, cursorRow, copyRows, items] = await Promise.all([
      req(tx.objectStore(STORE_KV).get("userId")),
      req(tx.objectStore(STORE_QUEUE).getAll()) as Promise<unknown[]>,
      req(tx.objectStore(STORE_HELD).getAll()) as Promise<unknown[]>,
      req(tx.objectStore(STORE_KV).get(KV_RESTORE_STOP)),
      req(tx.objectStore(STORE_KV).get("cursor")),
      withCopies ? (req(tx.objectStore(STORE_CONFLICT_COPIES).getAll()) as Promise<unknown[]>) : Promise.resolve([] as unknown[]),
      withFlags ? (req(tx.objectStore(STORE_ITEMS).getAll()) as Promise<unknown[]>) : Promise.resolve(null),
    ]);
    if (kvValue(owner) !== userId) return { kind: "unreadable" };
    // Only the copies kept for this account count as its changes (a row of another account, or of no owner, is nobody's here).
    const conflictCopies = copyRows.filter((r) => (r as { owner?: unknown } | null)?.owner === userId).length;
    const pending: Mutation[] = [];
    const staged: Mutation[] = [];
    for (const row of rows) {
      const q = row as Partial<QueueRow> | null;
      if (!q || typeof q !== "object" || !q.mutation || typeof q.mutation !== "object" || typeof q.mutation.mutationId !== "string") return { kind: "unreadable" };
      if (q.staged === 0) pending.push(q.mutation);
      else if (q.staged === 1) staged.push(q.mutation);
      else return { kind: "unreadable" };
    }
    let parked = 0;
    for (const h of held) {
      const p = (h as { parked?: unknown } | null)?.parked;
      if (p === undefined) continue;
      if (!Array.isArray(p)) return { kind: "unreadable" };
      parked += p.length;
    }
    const c = cursorRow === undefined ? 0 : kvValue(cursorRow);
    const cursor = typeof c === "number" && Number.isSafeInteger(c) && c >= 0 ? c : null;
    const read = { kind: "read", pending, staged, parked, stopped: readRestoreStop(kvValue(stopRow)) !== null, cursor, conflictCopies } as const;
    if (items === null) return read;
    const flagged = new Set<string>();
    for (const row of items) {
      const w = row as Partial<WireItem> | null;
      if (w !== null && typeof w === "object" && typeof w.itemId === "string" && !w.deleted && Boolean(w.conflict)) flagged.add(w.itemId);
    }
    return { ...read, flagged };
  } catch {
    return { kind: "unreadable" };
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/**
 * The rows at rest of the conflict copies [userId]'s copy owes: each `item.copysource.` row by its key (the id of its
 * copy's mark), as it is kept (the caller reads it as a page loading the copy would), and each mark of a copy's put that
 * reads as one, by mark id ({@link copyPutKey}). Read in one read-only transaction over the copy as it is: nothing is
 * made, repaired or deleted. Null where this browser keeps no copy of the account, or one that cannot be read. Never
 * rejects.
 */
export async function owedCopyRowsAtRest(userId: string): Promise<{ readonly sources: ReadonlyMap<string, unknown>; readonly marks: ReadonlyMap<string, CopyPutMark> } | null> {
  const f = factory();
  if (!f) return null;
  let db: IDBDatabase | null;
  try {
    db = await openExisting(f, vaultDbName(userId));
  } catch {
    return null;
  }
  if (db === null) return null;
  try {
    if (!knownVersion(db) || !hasAllStores(db)) return null;
    const kv = db.transaction([STORE_KV], "readonly").objectStore(STORE_KV);
    const [owner, rows] = await Promise.all([req(kv.get("userId")), req(kv.getAll()) as Promise<KvRow[]>]);
    if (kvValue(owner) !== userId) return null;
    const sourcePrefix = itemCounterRowKey("item.copysource.", "");
    const sources = new Map<string, unknown>();
    const marks = new Map<string, CopyPutMark>();
    for (const row of rows) {
      if (row.key.startsWith(sourcePrefix)) sources.set(row.key.slice(sourcePrefix.length), row.value);
      if (!row.key.startsWith(COPY_PUT_PREFIX)) continue;
      const mark = copyPutMarkOf(row.value);
      if (mark !== null) marks.set(row.key.slice(COPY_PUT_PREFIX.length), mark);
    }
    return { sources, marks };
  } catch {
    return null;
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/**
 * Writes the stop after a jump of the server's counter (vault/restorestop.ts) into [userId]'s copy at rest, where no
 * store of this tab holds it: the copy's own mark, as a store's sync writes it. Nothing is made (no copy is created by
 * it), and nothing else of the copy is read or changed; a copy of another owner or schema is left as it is. Returns
 * whether the mark was written. Never rejects.
 */
export async function markCopyStopped(userId: string, mark: RestoreStopMark): Promise<boolean> {
  const f = factory();
  if (!f) return false;
  let db: IDBDatabase | null;
  try {
    db = await openExisting(f, vaultDbName(userId));
  } catch {
    return false;
  }
  if (db === null) return false;
  try {
    if (!knownVersion(db) || !hasAllStores(db)) return false;
    const tx = db.transaction([STORE_KV], "readwrite");
    const kv = tx.objectStore(STORE_KV);
    if (kvValue(await req(kv.get("userId"))) !== userId) {
      tx.abort();
      return false;
    }
    kv.put({ key: KV_RESTORE_STOP, value: { at: mark.at, cursor: mark.cursor, served: mark.served } } satisfies KvRow);
    return await new Promise<boolean>((resolve) => {
      tx.oncomplete = () => resolve(true);
      tx.onerror = () => resolve(false);
      tx.onabort = () => resolve(false);
    });
  } catch {
    return false;
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/** A copy as it is (see {@link readCopyAsItIs}). */
export type CopyAsItIs =
  /** This browser keeps no copy of the account (no IndexedDB, no database). */
  | { readonly kind: "none" }
  /** A copy exists and cannot be read (an open or a read that fails, another schema, another owner, a row that is not what it should be). */
  | { readonly kind: "unreadable" }
  /** What the copy holds of the stop after a jump of the server's counter, its account keys, and its pending wraps. */
  | { readonly kind: "read"; readonly stop: RestoreStopMark | null; readonly keys: AccountKeysV2 | null; readonly pending: PendingWrap[] };

/**
 * [userId]'s copy as it is, in one read-only transaction, for the screens of a copy that may have stopped after a jump
 * of the server's counter (vault/restorestop.ts): nothing is made (no copy is created by asking), repaired or deleted
 * in any branch, so a copy that cannot be read stays, and reads as `unreadable`, never as none. The stop's mark, the
 * account keys and the pending wraps are decoded as the store's own reads decode them; a keys row that is there and is
 * not a usable key set is a copy that cannot be read. Never rejects.
 */
export async function readCopyAsItIs(userId: string): Promise<CopyAsItIs> {
  const f = factory();
  if (!f) return { kind: "none" };
  let db: IDBDatabase | null;
  try {
    db = await openExisting(f, vaultDbName(userId));
  } catch {
    return { kind: "unreadable" };
  }
  if (db === null) return { kind: "none" };
  try {
    if (!knownVersion(db) || !hasAllStores(db)) return { kind: "unreadable" };
    const kv = db.transaction([STORE_KV], "readonly").objectStore(STORE_KV);
    const [owner, keysRow, pendingRow, stopRow] = await Promise.all([req(kv.get("userId")), req(kv.get(KV_ACCOUNT_KEYS_V2)), req(kv.get(KV_PENDING_WRAPS)), req(kv.get(KV_RESTORE_STOP))]);
    if (kvValue(owner) !== userId) return { kind: "unreadable" };
    const k = kvValue(keysRow);
    if (keysRow !== undefined && !isCachedKeysV2(k)) return { kind: "unreadable" };
    const p = kvValue(pendingRow);
    const pending = Array.isArray(p) ? p.filter(isPendingWrap).map((w) => ({ kdfSalt: w.kdfSalt, kdfParams: { ...w.kdfParams }, wrappedUvk: w.wrappedUvk, ...(atOf(w.at) !== undefined ? { at: atOf(w.at) } : {}) })) : [];
    return { kind: "read", stop: readRestoreStop(kvValue(stopRow)), keys: isCachedKeysV2(k) ? k : null, pending };
  } catch {
    return { kind: "unreadable" };
  } finally {
    try {
      db.close();
    } catch {
      /* already closed */
    }
  }
}

/** How a wipe of a copy ended (see {@link deleteCopy}). */
export type CopyDeletion = "gone" | "blocked" | "failed" | "not_carried";

/**
 * Deletes [userId]'s copy and says whether it is gone: `gone` only when the browser said the database was deleted (or
 * there is no IndexedDB at all, so no copy); `failed` when it refused; `blocked` when it was not done within [waitMs]
 * (a connection that does not close holds it). A blocked deletion stays asked: when what blocked it ends, the browser
 * completes it and [later] is called with whether it is gone then.
 *
 * The copy's held copies (its holding area: removed, left, deleted or withheld vaults' copies, and items set aside) are
 * not deleted with it: right before the deletion they are kept in the account's held store apart from the copy
 * ({@link carryHeld}), as sealed as they were, with their days. Where they cannot be kept there, nothing is deleted
 * (`not_carried`: the caller seals the copy until its removal is made). [carry] false: a deletion of the copy this tab asked for earlier still waits, so they were kept then (an open of the copy would wait behind that deletion).
 */
export async function deleteCopy(userId: string, waitMs: number, later?: (gone: boolean) => void, carry = true): Promise<CopyDeletion> {
  const f = factory();
  if (!f) return "gone";
  if (carry && (await carryHeld(userId, null)) === null) return "not_carried";
  return new Promise((resolve) => {
    let settled = false;
    const settle = (d: CopyDeletion): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(d);
    };
    let r: IDBOpenDBRequest;
    try {
      r = f.deleteDatabase(vaultDbName(userId));
    } catch {
      resolve("failed");
      return;
    }
    const timer = setTimeout(() => settle("blocked"), waitMs);
    r.onsuccess = () => (settled ? later?.(true) : settle("gone"));
    r.onerror = () => (settled ? later?.(false) : settle("failed"));
  });
}

// ---- the held store: held copies kept apart from a copy a server's rule removed ----

/**
 * The database where [userId]'s held copies are kept once a server's rule that forbids the offline copy removed the
 * copy itself: the held copies only (ciphertext, as the copy's holding area keeps them), never the account keys, the
 * live rows or the queue. It goes with the account's own ends (a sign-out, a deletion, a forgetting).
 */
export const heldDbName = (userId: string): string => `andvari-held-${userId}`;

const HELD_DB_VERSION = 1;

/** Opens [userId]'s held store: as it is ([make] false: null where there is none, nothing made), or made where missing. */
async function openHeldDb(f: IDBFactory, userId: string, make: boolean): Promise<IDBDatabase | null> {
  const db = make
    ? await new Promise<IDBDatabase>((resolve, reject) => {
        let r: IDBOpenDBRequest;
        try {
          r = f.open(heldDbName(userId), HELD_DB_VERSION);
        } catch (e) {
          reject(e instanceof Error ? e : new Error("IndexedDB open failed"));
          return;
        }
        r.onupgradeneeded = () => {
          const d = r.result;
          if (!d.objectStoreNames.contains(STORE_KV)) d.createObjectStore(STORE_KV, { keyPath: "key" });
          if (!d.objectStoreNames.contains(STORE_HELD)) d.createObjectStore(STORE_HELD, { keyPath: "vaultId" });
          r.transaction?.objectStore(STORE_KV).put({ key: "userId", value: userId } satisfies KvRow);
        };
        r.onsuccess = () => {
          r.result.onversionchange = () => r.result.close();
          resolve(r.result);
        };
        r.onerror = () => reject(r.error ?? new Error("IndexedDB open failed"));
      })
    : await openExisting(f, heldDbName(userId));
  if (db === null) return null;
  try {
    if (db.version !== HELD_DB_VERSION || !db.objectStoreNames.contains(STORE_KV) || !db.objectStoreNames.contains(STORE_HELD)) throw new Error("andvari held store: not this schema");
    const owner = kvValue(await req(db.transaction([STORE_KV], "readonly").objectStore(STORE_KV).get("userId")));
    if (owner !== userId) throw new Error("andvari held store: not this account's");
    return db;
  } catch (e) {
    db.close();
    throw e;
  }
}

function closeQuietly(db: IDBDatabase | null): void {
  try {
    db?.close();
  } catch {
    /* already closed */
  }
}

/** The records of [userId]'s held store; none where there is no store. Nothing is made. Rejects where it cannot be read. */
async function readHeldStore(userId: string): Promise<HeldVaultRecord[]> {
  const f = factory();
  if (!f) return [];
  const db = await openHeldDb(f, userId, false);
  if (db === null) return [];
  try {
    return ((await req(db.transaction([STORE_HELD], "readonly").objectStore(STORE_HELD).getAll())) as HeldRow[]).map(fromHeldRow);
  } finally {
    closeQuietly(db);
  }
}

/** One write to [userId]'s held store, made where missing for a record put; whether it landed. */
async function writeHeldStore(userId: string, ops: readonly ({ put: HeldVaultRecord & { cachedName?: string } } | { remove: string })[]): Promise<boolean> {
  if (ops.length === 0) return true;
  const f = factory();
  if (!f) return false;
  const db = await openHeldDb(f, userId, ops.some((o) => "put" in o));
  if (db === null) return true; // only removals, and no store: nothing to remove
  try {
    const tx = db.transaction([STORE_HELD], "readwrite");
    const st = tx.objectStore(STORE_HELD);
    for (const o of ops) {
      if ("remove" in o) {
        st.delete(o.remove);
        continue;
      }
      const row = toHeldRow(o.put);
      // A record kept here already never loses days.
      const was = (await req(st.get(row.vaultId))) as HeldRow | undefined;
      st.put(was !== undefined && was.expungeAt > row.expungeAt ? { ...row, expungeAt: was.expungeAt } : row);
    }
    await txDone(tx);
    return true;
  } finally {
    closeQuietly(db);
  }
}

/** Whether [userId] has a held store here. Nothing is made; one that cannot be opened counts as there. */
export async function heldStoreExists(userId: string): Promise<boolean> {
  const f = factory();
  if (!f) return false;
  try {
    const db = await openExisting(f, heldDbName(userId));
    closeQuietly(db);
    return db !== null;
  } catch {
    return true;
  }
}

/** Deletes [userId]'s held store (an account's own end). Never rejects. */
export async function deleteHeldStore(userId: string): Promise<void> {
  const f = factory();
  if (f) await deleteDb(f, heldDbName(userId));
}

/**
 * Every held copy of [userId] at rest in this browser, wherever it is kept: the copy's holding area and the held store
 * apart from it. Read without the account's keys and without making anything. Never rejects (what cannot be read is
 * left out).
 */
export async function heldCopiesAtRest(userId: string): Promise<HeldVaultRecord[]> {
  const out: HeldVaultRecord[] = [];
  const f = factory();
  if (!f) return out;
  let db: IDBDatabase | null = null;
  try {
    db = await openExisting(f, vaultDbName(userId));
    if (db !== null && knownVersion(db) && hasAllStores(db)) {
      const tx = db.transaction([STORE_KV, STORE_HELD], "readonly");
      const [owner, rows] = await Promise.all([req(tx.objectStore(STORE_KV).get("userId")), req(tx.objectStore(STORE_HELD).getAll()) as Promise<HeldRow[]>]);
      if (kvValue(owner) === userId) out.push(...rows.map(fromHeldRow));
    }
  } catch {
    /* the copy cannot be read: what it holds is not listed */
  } finally {
    closeQuietly(db);
  }
  try {
    out.push(...(await readHeldStore(userId)));
  } catch {
    /* the held store cannot be read */
  }
  return out;
}

/** Whether [userId]'s copy holds a shared vault's row at rest. Nothing is made; a copy that cannot be read holds none. */
export async function sharedVaultAtRest(userId: string): Promise<boolean> {
  const f = factory();
  if (!f) return false;
  let db: IDBDatabase | null = null;
  try {
    db = await openExisting(f, vaultDbName(userId));
    if (db === null || !knownVersion(db) || !hasAllStores(db)) return false;
    const tx = db.transaction([STORE_KV, STORE_VAULTS], "readonly");
    const [owner, vaults] = await Promise.all([req(tx.objectStore(STORE_KV).get("userId")), req(tx.objectStore(STORE_VAULTS).getAll()) as Promise<WireVault[]>]);
    return kvValue(owner) === userId && vaults.some((v) => v.type !== "personal");
  } catch {
    return false;
  } finally {
    closeQuietly(db);
  }
}

/** The vaults a server no longer serves to the account, as a policy's run learned it before the copy is removed. */
export interface HoldAtWipe {
  /** Whether the server named [vaultId] as no longer served to the account. */
  readonly gone: (vaultId: string) => boolean;
  /** The day a copy held from now on is kept until. */
  readonly expungeAt: number;
}

/** What {@link carryHeld} kept in the held store: how many held copies, the changes parked in them, and which queued changes went with them. */
export interface HeldCarried {
  readonly held: number;
  readonly parked: number;
  readonly moved: ReadonlySet<string>;
}

/**
 * Keeps [userId]'s held copies in the held store apart from the copy, before a server's rule removes the copy: every
 * record of the copy's holding area as it is, and, with [hold], each shared vault of the copy the server named as no
 * longer served that is not held yet, as the copy keeps it (its sealed rows, its grant, and its queued changes parked
 * with it, never sent), for the days [hold] gives. A copy that is not there, or is not this account's copy of this
 * schema, keeps nothing (as before), and so does a copy that cannot be opened at all. Null where a read inside the copy
 * that opened fails, or the held store could not be written: then the copy must not be removed.
 */
export async function carryHeld(userId: string, hold: HoldAtWipe | null): Promise<HeldCarried | null> {
  const none: HeldCarried = { held: 0, parked: 0, moved: new Set() };
  const f = factory();
  if (!f) return none;
  let db: IDBDatabase | null;
  try {
    db = await openExisting(f, vaultDbName(userId));
  } catch {
    return none; // a copy that cannot be opened at all keeps nothing apart, as before
  }
  if (db === null) return none;
  const records: HeldVaultRecord[] = [];
  const moved = new Set<string>();
  try {
    if (!knownVersion(db) || !hasAllStores(db)) return none;
    const tx = db.transaction([STORE_KV, STORE_HELD, STORE_VAULTS, STORE_GRANTS, STORE_ITEMS, STORE_QUEUE], "readonly");
    if (kvValue(await req(tx.objectStore(STORE_KV).get("userId"))) !== userId) return none;
    const rows = ((await req(tx.objectStore(STORE_HELD).getAll())) as HeldRow[]).map(fromHeldRow);
    records.push(...rows);
    if (hold !== null) {
      const heldIds = new Set(rows.filter((r) => r.setAside !== true).map((r) => r.vault.vaultId));
      for (const vault of (await req(tx.objectStore(STORE_VAULTS).getAll())) as WireVault[]) {
        if (vault.type === "personal" || heldIds.has(vault.vaultId) || !hold.gone(vault.vaultId)) continue;
        const grant = ((await req(tx.objectStore(STORE_GRANTS).get(vault.vaultId))) as WireGrant | undefined) ?? null;
        const items = ((await req(tx.objectStore(STORE_ITEMS).index("vaultId").getAll(vault.vaultId))) as WireItem[]).filter((i) => !i.deleted);
        const queued = (await req(tx.objectStore(STORE_QUEUE).index("vaultId").getAll(vault.vaultId))) as QueueRow[];
        const parked = queued.map((q) => q.mutation);
        for (const m of parked) moved.add(m.mutationId);
        records.push({ vault, grant, items, reason: "removed", verified: false, parked, expungeAt: hold.expungeAt });
      }
    }
  } catch {
    return null; // a read inside the copy that opened failed: nothing is kept apart, so nothing may be removed
  } finally {
    closeQuietly(db);
  }
  try {
    // A held copy the held store keeps already under the same key is kept as one with the copy's: no parked change and no
    // item of either is dropped (as at bringing them back). A held store that cannot be read is not written over.
    const there = records.length === 0 ? new Map<string, HeldVaultRecord>() : new Map((await readHeldStore(userId)).map((h) => [heldRowKey(h.vault.vaultId, h.setAside === true), h] as const));
    const puts = records.map((r) => {
      const was = there.get(heldRowKey(r.vault.vaultId, r.setAside === true));
      return { put: was === undefined ? r : mergeHeld(r, was) };
    });
    if (!(await writeHeldStore(userId, puts))) return null;
  } catch {
    return null;
  }
  return { held: records.length, parked: records.reduce((n, r) => n + r.parked.length, 0), moved };
}

/**
 * The copy opened while it is on brings back the held copies kept apart while a server's rule had removed it: each is
 * put into the copy's holding area. Where the copy already holds one under the same key, the two are merged: no parked
 * change and no item of either is dropped (one change is kept once, by its id; one item once, at its newer rev), and the
 * later day stays. A held copy leaves the held store only once the copy reads it back with every item (at its rev or a
 * newer one) and every change parked in it; the held store goes once all of them did. Never rejects; what is not
 * brought back stays in the held store.
 */
export async function bringHeldBack(userId: string, cache: VaultCache): Promise<void> {
  let kept: HeldVaultRecord[];
  try {
    kept = await readHeldStore(userId);
    if (kept.length === 0) {
      if (await heldStoreExists(userId)) await deleteHeldStore(userId);
      return;
    }
  } catch {
    return; // the held store cannot be read: it stays as it is
  }
  const key = (h: HeldVaultRecord): string => heldRowKey(h.vault.vaultId, h.setAside === true);
  const back: string[] = [];
  try {
    const there = new Map((await cache.heldVaults()).map((h) => [key(h), h] as const));
    for (const h of kept) {
      const own = there.get(key(h));
      try {
        await cache.putHeld(own === undefined ? h : mergeHeld(own, h));
      } catch {
        /* not brought back: it stays in the held store */
      }
    }
    const now = new Map((await cache.heldVaults()).map((h) => [key(h), h] as const));
    for (const h of kept) {
      const read = now.get(key(h));
      if (
        read !== undefined &&
        h.parked.every((m) => read.parked.some((p) => p.mutationId === m.mutationId)) &&
        h.items.every((i) => read.items.some((r) => r.itemId === i.itemId && r.rev >= i.rev)) &&
        (h.givenUp ?? []).every((g) => (read.givenUp ?? []).some((r) => sameGivenUp(r, g)))
      )
        back.push(key(h));
    }
  } catch {
    /* what was not read back stays in the held store */
  }
  try {
    if (back.length === kept.length) await deleteHeldStore(userId);
    else if (back.length > 0) await writeHeldStore(userId, back.map((remove) => ({ remove })));
  } catch {
    /* kept in the held store */
  }
}

/** Whether two given-up versions kept with a held copy are one version: the same item, sealed as the same envelope. */
function sameGivenUp(a: HeldGivenUp, b: HeldGivenUp): boolean {
  return a.itemId === b.itemId && a.source.blob === b.source.blob;
}

/**
 * One held copy of a vault kept in two places, as one: [own]'s record, with every parked change and item of [other] it
 * lacks, an item both hold at its newer rev ([own]'s where the revs are equal), every given-up version of [other] it
 * lacks (each version once, [own]'s; two versions of one item are two), and the later day.
 */
function mergeHeld(own: HeldVaultRecord, other: HeldVaultRecord): HeldVaultRecord {
  const changes = new Set(own.parked.map((m) => m.mutationId));
  const newer = new Map(other.items.map((i) => [i.itemId, i] as const));
  const items = new Set(own.items.map((i) => i.itemId));
  const ownGivenUp = own.givenUp ?? [];
  const givenUp = [...ownGivenUp, ...(other.givenUp ?? []).filter((g) => !ownGivenUp.some((o) => sameGivenUp(o, g)))];
  return {
    ...own,
    parked: [...own.parked, ...other.parked.filter((m) => !changes.has(m.mutationId))],
    items: [...own.items.map((i) => ((newer.get(i.itemId)?.rev ?? -Infinity) > i.rev ? newer.get(i.itemId)! : i)), ...other.items.filter((i) => !items.has(i.itemId))],
    expungeAt: Math.max(own.expungeAt, other.expungeAt),
    ...(givenUp.length > 0 ? { givenUp } : {}),
  };
}

/** Every row of [userId]'s held store as it is at rest; null where there is none. Nothing is made. Rejects where it cannot be read. */
async function heldStoreRows(f: IDBFactory, userId: string): Promise<HeldRow[] | null> {
  const db = await openHeldDb(f, userId, false);
  if (db === null) return null;
  try {
    return (await req(db.transaction([STORE_HELD], "readonly").objectStore(STORE_HELD).getAll())) as HeldRow[];
  } finally {
    closeQuietly(db);
  }
}

/**
 * The ids of the changes [userId]'s copy holds itself: those waiting in its queue and those parked in its own holding
 * area; none where there is no copy or it cannot be read.
 */
async function copyChangeIds(userId: string): Promise<Set<string>> {
  const out = new Set<string>();
  const f = factory();
  if (!f) return out;
  let db: IDBDatabase | null = null;
  try {
    db = await openExisting(f, vaultDbName(userId));
    if (db === null || !knownVersion(db) || !hasAllStores(db)) return out;
    const tx = db.transaction([STORE_KV, STORE_HELD, STORE_QUEUE], "readonly");
    const [owner, rows, queued] = await Promise.all([
      req(tx.objectStore(STORE_KV).get("userId")),
      req(tx.objectStore(STORE_HELD).getAll()) as Promise<HeldRow[]>,
      req(tx.objectStore(STORE_QUEUE).getAll()) as Promise<Partial<QueueRow>[]>,
    ]);
    if (kvValue(owner) !== userId) return out;
    for (const r of rows) for (const m of Array.isArray(r.parked) ? r.parked : []) out.add(m.mutationId);
    for (const q of queued) if (typeof q?.mutation?.mutationId === "string") out.add(q.mutation.mutationId);
  } catch {
    /* the copy cannot be read: its own count says so (readWaiting) */
  } finally {
    closeQuietly(db);
  }
  return out;
}

/**
 * What [userId]'s held store keeps at rest: how many held copies, and how many changes parked with them that the copy
 * does not hold too, in its queue or its own holding area (one change is counted once, wherever it is kept). Null where
 * there is no held store. Nothing is made. Rejects where the held store cannot be read. The held store and the copy are
 * read side by side, not one after the other.
 */
export async function heldStoreCount(userId: string): Promise<{ readonly held: number; readonly parked: number } | null> {
  const f = factory();
  if (!f) return null;
  const [rows, inCopy] = await Promise.all([heldStoreRows(f, userId), copyChangeIds(userId)]);
  if (rows === null) return null;
  const parked = new Set<string>();
  for (const r of rows) {
    if (!Array.isArray(r.parked)) throw new Error("andvari held store: not this schema");
    for (const m of r.parked) if (!inCopy.has(m.mutationId)) parked.add(m.mutationId);
  }
  return { held: rows.length, parked: parked.size };
}

/**
 * The ids of the changes parked in [userId]'s held store; none where there is no held store, or it cannot be read (then
 * nothing is taken as kept there). Nothing is made. Never rejects.
 */
export async function heldStoreParkedIds(userId: string): Promise<Set<string>> {
  const out = new Set<string>();
  const f = factory();
  if (!f) return out;
  try {
    for (const r of (await heldStoreRows(f, userId)) ?? []) for (const m of Array.isArray(r.parked) ? r.parked : []) out.add(m.mutationId);
  } catch {
    /* the held store cannot be read: nothing is taken as kept there */
  }
  return out;
}

/**
 * Removes from [userId]'s held store every held copy [ended] says has ended, and the held store itself once it holds
 * nothing. Nothing is made; a held store that is not there, or cannot be read, is left as it is. Never rejects.
 */
export async function endHeldCopies(userId: string, ended: (h: HeldVaultRecord) => boolean): Promise<void> {
  try {
    const all = await readHeldStore(userId);
    const gone = all.filter(ended);
    // A held store left with nothing in it (a run that ended its last held copy and stopped before deleting the store)
    // goes now.
    if (gone.length === 0) {
      if (all.length === 0 && (await heldStoreExists(userId))) await deleteHeldStore(userId);
      return;
    }
    if (!(await writeHeldStore(userId, gone.map((h) => ({ remove: heldRowKey(h.vault.vaultId, h.setAside === true) }))))) return;
    if ((await readHeldStore(userId)).length === 0) await deleteHeldStore(userId);
  } catch {
    /* left as it is */
  }
}

/** The accounts that have a held store in this browser, where the browser can list its databases (none where it cannot). Never rejects. */
export async function heldStoreOwners(): Promise<string[]> {
  const f = factory();
  if (!f || typeof f.databases !== "function") return [];
  const prefix = heldDbName("");
  try {
    return (await f.databases())
      .map((d) => d.name ?? "")
      .filter((n) => n.startsWith(prefix) && n.length > prefix.length)
      .map((n) => n.slice(prefix.length));
  } catch {
    return [];
  }
}

/** Open (creating v1 with the FULL §B.2 schema + owner stamp on fresh create). */
function openDb(f: IDBFactory, name: string, userId: string): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    let r: IDBOpenDBRequest;
    try {
      r = f.open(name, DB_VERSION);
    } catch (e) {
      reject(e instanceof Error ? e : new Error("IndexedDB open failed"));
      return;
    }
    r.onupgradeneeded = (ev: IDBVersionChangeEvent) => {
      const db = r.result;
      // The §B.2 stores of version 1 are made only on a fresh create: an upgrade of a version 1 copy that lacks one of
      // them does not mend it, so the open-time coherence below still judges that copy as it judged it before (§B.4 ii).
      if (ev.oldVersion === 0) makeVersionOneStores(db);
      // Version 2 (also the upgrade of a version 1 copy in place, which keeps every row it holds).
      if (!db.objectStoreNames.contains(STORE_CONFLICT_COPIES)) db.createObjectStore(STORE_CONFLICT_COPIES, { keyPath: "copyId" });
      if (!db.objectStoreNames.contains(STORE_CONFLICT_BODIES)) db.createObjectStore(STORE_CONFLICT_BODIES, { keyPath: "key" });
      // Fresh create only (0→2): stamp the owner inside the version-change tx (§B.4 i). An upgrade keeps the owner it
      // has, so that the owner check after the open still judges it.
      const tx = r.transaction;
      if (tx && ev.oldVersion === 0) {
        const kv = tx.objectStore(STORE_KV);
        kv.put({ key: "userId", value: userId } satisfies KvRow);
        kv.put({ key: "createdAt", value: Date.now() } satisfies KvRow);
      }
    };
    r.onsuccess = () => {
      // §D.5.3 (review): bind self-close the MOMENT the connection exists — not later in
      // IdbVaultCache's constructor. A sibling tab's wipe()/deleteDatabase can land during the
      // open window (this success → verifyOwner's tx → the constructor), and versionchange fires
      // exactly ONCE at delete-request time; a handler attached afterwards never sees it, so the
      // connection would never self-close and the sibling's deleteDatabase (no onblocked, by
      // design) would hang forever — wedging sign-out + every future open. The constructor
      // re-points this to () => this.close() once the instance exists.
      r.result.onversionchange = () => r.result.close();
      resolve(r.result);
    };
    r.onerror = () => reject(r.error ?? new Error("IndexedDB open failed"));
  });
}

/** The §B.2 stores of version 1, made in a fresh copy's version-change transaction. */
function makeVersionOneStores(db: IDBDatabase): void {
  if (!db.objectStoreNames.contains(STORE_KV)) db.createObjectStore(STORE_KV, { keyPath: "key" });
  if (!db.objectStoreNames.contains(STORE_ITEMS)) {
    db.createObjectStore(STORE_ITEMS, { keyPath: "itemId" }).createIndex("vaultId", "vaultId", { unique: false });
  }
  if (!db.objectStoreNames.contains(STORE_GRANTS)) db.createObjectStore(STORE_GRANTS, { keyPath: "vaultId" });
  if (!db.objectStoreNames.contains(STORE_VAULTS)) db.createObjectStore(STORE_VAULTS, { keyPath: "vaultId" });
  if (!db.objectStoreNames.contains(STORE_QUEUE)) {
    const q = db.createObjectStore(STORE_QUEUE, { keyPath: "seq", autoIncrement: true });
    q.createIndex("mutationId", "mutationId", { unique: true });
    q.createIndex("vaultId", "vaultId", { unique: false });
  }
  if (!db.objectStoreNames.contains(STORE_HELD)) db.createObjectStore(STORE_HELD, { keyPath: "vaultId" });
  if (!db.objectStoreNames.contains(STORE_CONSUMED)) db.createObjectStore(STORE_CONSUMED, { keyPath: "deleteId" });
  if (!db.objectStoreNames.contains(STORE_TRANSFER)) db.createObjectStore(STORE_TRANSFER, { keyPath: "vaultId" });
}

function hasAllStores(db: IDBDatabase): boolean {
  return ALL_STORES.every((name) => db.objectStoreNames.contains(name));
}

/** Whether [db] has the stores version 2 added (a copy opened as it is may be a version 1 one, which has none). */
function hasConflictStores(db: IDBDatabase): boolean {
  return CONFLICT_STORES.every((name) => db.objectStoreNames.contains(name));
}

/** The keys of every kept body of [copyId]: `<copyId>:` and anything after it (";" is the character after ":"). */
function conflictBodyRange(copyId: string): IDBKeyRange {
  return IDBKeyRange.bound(`${copyId}:`, `${copyId};`, false, true);
}

/**
 * Whether [db] may hold changes not yet sent: a row in its queue, its holding area or its waiting conflict copies, or a
 * count that failed.
 */
async function holdsWaiting(db: IDBDatabase): Promise<boolean> {
  const stores = [STORE_QUEUE, STORE_HELD, STORE_CONFLICT_COPIES].filter((s) => db.objectStoreNames.contains(s));
  if (stores.length === 0) return false;
  try {
    const tx = db.transaction(stores, "readonly");
    const counts = await Promise.all(stores.map((s) => req(tx.objectStore(s).count())));
    return counts.some((n) => n !== 0);
  } catch {
    return true; // cannot be counted: kept
  }
}

const kvValue = (row: unknown): unknown => (row && typeof row === "object" ? (row as KvRow).value : undefined);

const KV_ACCOUNT_KEYS_V2 = "accountKeys.v2";
const KV_PENDING_WRAPS = "pendingWraps";
const KV_HALF_MADE_DUE = "halfMadeDue";
/** The stop after a jump of the server's counter (vault/restorestop.ts): outside what the 410 resync's clear removes. */
const KV_RESTORE_STOP = "restoreStop";

/** A kept stop mark as read back; a row that is there and is not one reads as a mark with no numbers. */
function readRestoreStop(v: unknown): RestoreStopMark | null {
  if (v === undefined) return null;
  const r = (v && typeof v === "object" ? v : {}) as Partial<RestoreStopMark>;
  const n = (x: unknown): number => (typeof x === "number" && Number.isFinite(x) ? x : 0);
  return { at: n(r.at), cursor: n(r.cursor), served: n(r.served) };
}

/** A half-made vault due for deletion, with the copies its move made in it ({@link VaultCache.halfMadeDue}). */
export interface HalfMadeDueRow {
  readonly vaultId: string;
  /** Each copy's item id and its revision at the server (null: not known); null when no record of the copies is kept. */
  readonly copies: readonly (readonly [string, number | null])[] | null;
}

/** One kept entry: a bare id (kept before the copies were: not known) or an id with its copies; null when it is neither. */
function parseHalfMadeDueRow(v: unknown): HalfMadeDueRow | null {
  if (typeof v === "string") return v === "" ? null : { vaultId: v, copies: null };
  if (typeof v !== "object" || v === null) return null;
  const r = v as { vaultId?: unknown; copies?: unknown };
  if (typeof r.vaultId !== "string" || r.vaultId === "") return null;
  if (r.copies === null) return { vaultId: r.vaultId, copies: null };
  if (!Array.isArray(r.copies)) return null;
  const copies: (readonly [string, number | null])[] = [];
  for (const c of r.copies as unknown[]) {
    if (!Array.isArray(c) || c.length !== 2 || typeof c[0] !== "string" || (c[1] !== null && !Number.isSafeInteger(c[1]))) return null;
    copies.push([c[0], c[1] as number | null]);
  }
  return { vaultId: r.vaultId, copies };
}

/** One pending wrap as kept: the salt, cost and wrapped UVK a password change sent (vault/sessionwrap.ts SessionKeys). */
export interface PendingWrap {
  readonly kdfSalt: string;
  readonly kdfParams: AccountKeys["kdfParams"];
  readonly wrappedUvk: string;
  /**
   * When this browser first kept the wrap (ms since the epoch): the day of the change that sent it, for the unlock that
   * finds the change never reached the server. Stamped when the wrap is first written; absent in rows kept before.
   */
  readonly at?: number;
}

const atOf = (v: unknown): number | undefined => (typeof v === "number" && Number.isFinite(v) && v > 0 ? v : undefined);

function isPendingWrap(v: unknown): v is PendingWrap {
  if (!v || typeof v !== "object") return false;
  const w = v as Partial<PendingWrap>;
  return typeof w.kdfSalt === "string" && typeof w.wrappedUvk === "string" && floorGood(w as unknown as AccountKeys);
}

/** A cached post-cut-over key set worth keeping: floor-good KDF parameters and a genesis to check at offline unlock. */
function isCachedKeysV2(v: unknown): v is AccountKeysV2 {
  if (!v || typeof v !== "object") return false;
  const k = v as Partial<AccountKeysV2>;
  return typeof k.genesis === "string" && k.genesis !== "" && typeof k.kdfSalt === "string" && typeof k.wrappedUvk === "string" &&
    typeof k.encryptedIdentitySeed === "string" && typeof k.identityPub === "string" && floorGood(k as unknown as AccountKeys);
}

/** §D.2c/breaker #5: a payload is floor-good iff kdfParams is present AND
 *  passes the H1 fence (same assert as the online path in client.ts). */
function floorGood(keys: AccountKeys | null | undefined): boolean {
  if (!keys || typeof keys !== "object" || !keys.kdfParams) return false;
  try {
    assertServerKdfParams(keys.kdfParams);
    return true;
  } catch {
    return false;
  }
}

/** A2: strip the plaintext `cachedName` and stamp the top-level key (§B.2 keyPath). */
function toHeldRow(held: HeldVaultRecord & { cachedName?: string }): HeldRow {
  const { cachedName: _dropped, ...rec } = held;
  return { vaultId: heldRowKey(rec.vault.vaultId, rec.setAside === true), ...rec };
}

function fromHeldRow(row: HeldRow): HeldVaultRecord {
  const { vaultId: _key, ...rec } = row;
  return rec;
}

// ---- in-transaction op helpers (shared by standalone methods and applyPull) ----

/** One row of the per-item counter's state under [key] written ([value]) or taken out (null), in [tx]. */
function putItemCounterRowIn(tx: IDBTransaction, prefix: ItemCounterPrefix, key: string, value: string | WireItem | null): void {
  if (!ITEM_COUNTER_PREFIXES.includes(prefix)) throw new Error("not a prefix of the item counter's state");
  const kv = tx.objectStore(STORE_KV);
  if (value === null) kv.delete(itemCounterRowKey(prefix, key));
  else kv.put({ key: itemCounterRowKey(prefix, key), value } satisfies KvRow);
}

async function clearIn(tx: IDBTransaction, keep: ReadonlySet<string> = new Set()): Promise<void> {
  // §D.1 ENUMERATED contract (breaker #2): items/grants/vaults + kv:cursor ONLY.
  // queue/held/consumedDeleteIds/transferSeq and kv:accountKeys/userId/policy/
  // lastSyncAt/restoreStop are deliberately untouched.
  const items = tx.objectStore(STORE_ITEMS);
  const grants = tx.objectStore(STORE_GRANTS);
  const vaults = tx.objectStore(STORE_VAULTS);
  // The rows of a kept vault are read first and put back as they were, in the same transaction.
  const kept: { items: unknown[]; grants: unknown[]; vaults: unknown[] } = { items: [], grants: [], vaults: [] };
  for (const vaultId of keep) {
    kept.items.push(...((await req(items.index("vaultId").getAll(vaultId))) as unknown[]));
    const g = (await req(grants.get(vaultId))) as unknown;
    if (g !== undefined) kept.grants.push(g);
    const v = (await req(vaults.get(vaultId))) as unknown;
    if (v !== undefined) kept.vaults.push(v);
  }
  items.clear();
  grants.clear();
  vaults.clear();
  for (const r of kept.items) items.put(r);
  for (const r of kept.grants) grants.put(r);
  for (const r of kept.vaults) vaults.put(r);
  tx.objectStore(STORE_KV).put({ key: "cursor", value: 0 } satisfies KvRow);
}

async function dropVaultIn(tx: IDBTransaction, vaultId: string): Promise<void> {
  const items = tx.objectStore(STORE_ITEMS);
  const keys = await req(items.index("vaultId").getAllKeys(vaultId));
  for (const k of keys) items.delete(k);
  tx.objectStore(STORE_GRANTS).delete(vaultId);
  tx.objectStore(STORE_VAULTS).delete(vaultId);
}

async function enqueueIn(tx: IDBTransaction, mutation: Mutation, preEdit?: QueuedPreEdit): Promise<void> {
  // INSERT OR REPLACE parity: a re-enqueue (reinstate replay) deletes the old
  // row and adds a fresh one — staged resets to 0 (pushable) and the row moves
  // to the queue tail with a new monotonic seq, exactly like SQLite. A fresh
  // row also carries only the CALLER's preEdit (a replay enqueue passes none —
  // parked mutations shed their snapshot when they were parked).
  const store = tx.objectStore(STORE_QUEUE);
  const existing = await req(store.index("mutationId").getKey(mutation.mutationId));
  if (existing !== undefined) store.delete(existing);
  const row: QueueRow = { mutationId: mutation.mutationId, vaultId: mutation.vaultId, staged: 0, mutation };
  if (preEdit !== undefined) row.preEdit = preEdit;
  store.add(row);
}

async function dequeueIn(tx: IDBTransaction, mutationId: string): Promise<void> {
  const store = tx.objectStore(STORE_QUEUE);
  const key = await req(store.index("mutationId").getKey(mutationId));
  if (key !== undefined) store.delete(key);
}

async function dropPendingIn(tx: IDBTransaction, vaultId: string): Promise<void> {
  const store = tx.objectStore(STORE_QUEUE);
  const keys = await req(store.index("vaultId").getAllKeys(vaultId));
  for (const k of keys) store.delete(k);
}

async function markStagedDeniedIn(tx: IDBTransaction, mutationId: string): Promise<void> {
  const store = tx.objectStore(STORE_QUEUE);
  const row = (await req(store.index("mutationId").get(mutationId))) as QueueRow | undefined;
  if (row) store.put({ ...row, staged: 1 } satisfies QueueRow);
}

// ---- the durable impl ---------------------------------------------------------

export class IdbVaultCache implements VaultCache {
  readonly durable = true;
  onClosed?: (how: CacheClosed) => void;
  private closed = false;
  private pullFailures = 0;

  private constructor(
    private readonly db: IDBDatabase,
    private readonly f: IDBFactory,
    private readonly name: string,
    /** The account whose copy this is: while its copy is sealed (vault/copyseal.ts), nothing is written into it. */
    private readonly userId: string,
  ) {
    // §D.5.3: a sibling tab's wipe() (deleteDatabase) fires versionchange here —
    // self-close so the wipe completes promptly; §D.2a turns our in-flight and
    // later calls into caught no-ops. CR-01: also notify the live store (onClosed)
    // so it demotes off this now-dead handle instead of letting durable=true linger
    // and black-hole the next save()/remove().
    // The store is told first, while this connection is still open: what it moves out of the copy as it lets go goes in
    // a transaction it makes then, which the close below lets finish before the deletion or the newer version goes on.
    this.db.onversionchange = (e: IDBVersionChangeEvent) => {
      try {
        this.onClosed?.(e.newVersion === null ? "deleting" : "upgrading");
      } finally {
        this.close();
      }
    };
    // Browser-forced close (eviction, corruption): same guarded posture + notify.
    this.db.onclose = () => {
      this.closed = true;
      this.onClosed?.("forced");
    };
  }

  /**
   * Open + §B.4 coherence. Throws on unrecoverable open-time errors — the
   * public `openVaultCache` wrapper translates that into a NullCache and leaves
   * the copy as it is (§B.4 iii). Missing stores get ONE wipe-and-recreate
   * attempt (§B.4 ii), only where no queue or holding row waits in the copy; a
   * foreign/absent kv:userId wipes every store in-place, queue included (§B.4 i,
   * SqliteVaultCache.init parity).
   */
  static async open(f: IDBFactory, userId: string): Promise<IdbVaultCache> {
    const name = vaultDbName(userId);
    let db = await openDb(f, name, userId);
    if (!hasAllStores(db) || !hasConflictStores(db)) {
      // A copy that may hold changes not yet sent (rows in its queue or its holding area, or rows that cannot be
      // counted) is never deleted for its shape: the open fails and the copy stays as it is.
      const waiting = await holdsWaiting(db);
      db.close();
      if (waiting) throw new Error("andvari cache: stores missing in a copy that may hold unsent changes");
      // A copy stopped after a jump of the server's counter (vault/restorestop.ts) is never deleted for its shape: the
      // open fails, and the wrapper answers the cache-less session without a deletion either.
      if (restoreStopped(userId)) throw new Error("andvari cache: stores missing in a stopped copy");
      await deleteDb(f, name);
      db = await openDb(f, name, userId);
      if (!hasAllStores(db) || !hasConflictStores(db)) {
        db.close();
        throw new Error("andvari cache: schema incoherent after recreate");
      }
    }
    try {
      await IdbVaultCache.verifyOwner(db, userId);
    } catch (e) {
      db.close();
      throw e;
    }
    return new IdbVaultCache(db, f, name, userId);
  }

  /**
   * Opens [userId]'s copy as it is, never making one: null where no database of it exists (the create an open would
   * begin is aborted). Nothing is repaired or deleted: a copy of another schema or another owner throws, and is left as
   * it is. For the opening of a stopped copy where the gate is otherwise closed (ui/opensession.ts).
   */
  static async openExisting(f: IDBFactory, userId: string): Promise<IdbVaultCache | null> {
    const name = vaultDbName(userId);
    const db = await openExisting(f, name);
    if (db === null) return null;
    try {
      if (!knownVersion(db) || !hasAllStores(db)) throw new Error("andvari cache: not this schema");
      const owner = kvValue(await req(db.transaction([STORE_KV], "readonly").objectStore(STORE_KV).get("userId")));
      if (owner !== userId) throw new Error("andvari cache: another owner");
    } catch (e) {
      db.close();
      throw e;
    }
    return new IdbVaultCache(db, f, name, userId);
  }

  /** §B.4 (i) in ONE readwrite tx over every store: read kv:userId; a missing
   *  or foreign owner clears ALL stores (queue included) and re-stamps. */
  private static async verifyOwner(db: IDBDatabase, userId: string): Promise<void> {
    const stores = [...ALL_STORES, ...CONFLICT_STORES.filter((s) => db.objectStoreNames.contains(s))];
    const tx = db.transaction(stores, "readwrite");
    const kv = tx.objectStore(STORE_KV);
    const row = await req(kv.get("userId"));
    const owner = kvValue(row);
    if (owner !== userId) {
      for (const store of stores) tx.objectStore(store).clear();
      kv.put({ key: "userId", value: userId } satisfies KvRow);
      kv.put({ key: "createdAt", value: Date.now() } satisfies KvRow);
    }
    await txDone(tx);
  }

  consecutiveCommitFailures(): number {
    return this.pullFailures;
  }

  // -- guarded plumbing (§D.2a) --

  private async read<T>(stores: string[], fallback: T, body: (tx: IDBTransaction) => Promise<T>): Promise<T> {
    if (this.closed) return fallback;
    let tx: IDBTransaction;
    try {
      tx = this.db.transaction(stores, "readonly");
    } catch (e) {
      if (this.closed) return fallback;
      throw e;
    }
    try {
      return await body(tx);
    } catch (e) {
      if (this.closed) return fallback;
      throw e;
    }
  }

  private async write(stores: string[], body: (tx: IDBTransaction) => void | Promise<void>): Promise<void> {
    if (this.closed) return; // §D.2a: caught no-op once close has begun
    // A sealed copy (its removal could not move the held copies out first, and is owed: vault/copyseal.ts) takes no
    // write from any store of the account, in any tab: the write is a no-op, as on a closed copy, and a queueing says it
    // did not land (enqueue), so the store sends the change or refuses it instead of keeping it in a copy that goes.
    if (copySealed(this.userId)) return;
    let tx: IDBTransaction;
    try {
      tx = this.db.transaction(stores, "readwrite");
    } catch (e) {
      if (this.closed) return;
      throw e;
    }
    try {
      await body(tx);
      await txDone(tx);
    } catch (e) {
      if (this.closed) return; // close()/versionchange raced the write — no-op, no rejection
      // A browser-FORCED close (eviction/corruption) aborts the in-flight tx (txDone rejects with
      // AbortError) BEFORE the connection's onclose task fires — so this.closed may not be set yet
      // (review, §D.2a). Yield one task to let onclose land, then re-check: a forced-close abort on a
      // fire-and-forget write (the §D.2a post-push persist) must resolve as a caught no-op, never an
      // unhandled rejection. A genuine commit failure (quota) leaves this.closed false ⇒ it still
      // throws and applyPull counts a strike.
      if (e instanceof DOMException && e.name === "AbortError") {
        await new Promise((r) => setTimeout(r, 0));
        if (this.closed) return;
      }
      try {
        tx.abort();
      } catch {
        /* already aborted or committed */
      }
      throw e;
    }
  }

  // -- cursor + kv --

  cursor(): Promise<number> {
    return this.read([STORE_KV], 0, async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get("cursor")));
      return typeof v === "number" ? v : 0;
    });
  }

  setCursor(rev: number): Promise<void> {
    return this.write([STORE_KV], (tx) => {
      tx.objectStore(STORE_KV).put({ key: "cursor", value: rev } satisfies KvRow);
    });
  }

  lastSyncAt(): Promise<number | null> {
    return this.read([STORE_KV], null, async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get("lastSyncAt")));
      return typeof v === "number" ? v : null;
    });
  }

  // -- items (wire envelopes only) --

  upsertItem(wire: WireItem, carried: readonly string[] = []): Promise<void> {
    return this.write([STORE_ITEMS, STORE_KV], (tx) => {
      tx.objectStore(STORE_ITEMS).put(wire);
      tx.objectStore(STORE_KV).delete(`${KV_SERVED_LIST}${wire.itemId}`);
      if (carried.length > 0) tx.objectStore(STORE_KV).put({ key: `${KV_CARRIED}${wire.itemId}`, value: [...carried] } satisfies KvRow);
      else tx.objectStore(STORE_KV).delete(`${KV_CARRIED}${wire.itemId}`);
    });
  }

  deleteItem(itemId: string): Promise<void> {
    return this.write([STORE_ITEMS], (tx) => {
      tx.objectStore(STORE_ITEMS).delete(itemId);
    });
  }

  envelopes(): Promise<WireItem[]> {
    return this.read([STORE_ITEMS], [], async (tx) => (await req(tx.objectStore(STORE_ITEMS).getAll())) as WireItem[]);
  }

  envelopesWithCarried(): Promise<{ items: WireItem[]; carried: Map<string, string[]> }> {
    return this.read([STORE_ITEMS, STORE_KV], { items: [], carried: new Map<string, string[]>() }, async (tx) => {
      const items = (await req(tx.objectStore(STORE_ITEMS).getAll())) as WireItem[];
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      const carried = new Map<string, string[]>();
      for (const r of rows) {
        if (!r.key.startsWith(KV_CARRIED) || !Array.isArray(r.value)) continue;
        carried.set(r.key.slice(KV_CARRIED.length), r.value.filter((id): id is string => typeof id === "string"));
      }
      return { items, carried };
    });
  }

  servedLists(): Promise<Map<string, ServedListMark>> {
    return this.read([STORE_KV], new Map<string, ServedListMark>(), async (tx) => {
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      const out = new Map<string, ServedListMark>();
      for (const r of rows) {
        if (!r.key.startsWith(KV_SERVED_LIST) || !r.value || typeof r.value !== "object") continue;
        const v = r.value as Partial<ServedListMark>;
        if (typeof v.rev === "number" && typeof v.updatedAt === "number") out.set(r.key.slice(KV_SERVED_LIST.length), { rev: v.rev, updatedAt: v.updatedAt });
      }
      return out;
    });
  }

  // -- grants + vaults --

  upsertGrant(grant: WireGrant): Promise<void> {
    return this.write([STORE_GRANTS], (tx) => {
      tx.objectStore(STORE_GRANTS).put(grant);
    });
  }

  grants(): Promise<WireGrant[]> {
    return this.read([STORE_GRANTS], [], async (tx) => (await req(tx.objectStore(STORE_GRANTS).getAll())) as WireGrant[]);
  }

  upsertVault(vault: WireVault): Promise<void> {
    return this.write([STORE_VAULTS], (tx) => {
      tx.objectStore(STORE_VAULTS).put(vault);
    });
  }

  vaults(): Promise<WireVault[]> {
    return this.read([STORE_VAULTS], [], async (tx) => (await req(tx.objectStore(STORE_VAULTS).getAll())) as WireVault[]);
  }

  dropVault(vaultId: string): Promise<void> {
    return this.write([STORE_ITEMS, STORE_GRANTS, STORE_VAULTS], (tx) => dropVaultIn(tx, vaultId));
  }

  // -- clear + applyPull (§D.1) --

  clear(): Promise<void> {
    return this.write([STORE_ITEMS, STORE_GRANTS, STORE_VAULTS, STORE_KV], (tx) => clearIn(tx));
  }

  async applyPull(fn: (batch: PullBatch) => void): Promise<void> {
    const ops: Array<(tx: IDBTransaction) => void | Promise<void>> = [];
    const batch: PullBatch = {
      setCursor: (rev) =>
        ops.push((tx) => {
          tx.objectStore(STORE_KV).put({ key: "cursor", value: rev } satisfies KvRow);
        }),
      setLastSyncAt: (at) =>
        ops.push((tx) => {
          tx.objectStore(STORE_KV).put({ key: "lastSyncAt", value: at } satisfies KvRow);
        }),
      upsertItem: (wire, served) =>
        ops.push((tx) => {
          tx.objectStore(STORE_ITEMS).put(wire);
          const mark = `${KV_SERVED_LIST}${wire.itemId}`;
          if (served === true) tx.objectStore(STORE_KV).put({ key: mark, value: { rev: wire.rev, updatedAt: wire.updatedAt } } satisfies KvRow);
          else tx.objectStore(STORE_KV).delete(mark);
          tx.objectStore(STORE_KV).delete(`${KV_CARRIED}${wire.itemId}`); // a row a pull writes holds no queued change
        }),
      deleteItem: (itemId) =>
        ops.push((tx) => {
          tx.objectStore(STORE_ITEMS).delete(itemId);
        }),
      upsertGrant: (grant) =>
        ops.push((tx) => {
          tx.objectStore(STORE_GRANTS).put(grant);
        }),
      upsertVault: (vault) =>
        ops.push((tx) => {
          tx.objectStore(STORE_VAULTS).put(vault);
        }),
      dropVault: (vaultId) => ops.push((tx) => dropVaultIn(tx, vaultId)),
      clear: (keep) => ops.push((tx) => clearIn(tx, keep)),
      enqueue: (mutation) => ops.push((tx) => enqueueIn(tx, mutation)),
      dequeue: (mutationId) => ops.push((tx) => dequeueIn(tx, mutationId)),
      dropPending: (vaultId) => ops.push((tx) => dropPendingIn(tx, vaultId)),
      markStagedDenied: (mutationId) => ops.push((tx) => markStagedDeniedIn(tx, mutationId)),
      putHeld: (held) => {
        const row = toHeldRow(held); // sanitize at buffer time (A2)
        ops.push((tx) => {
          tx.objectStore(STORE_HELD).put(row);
        });
      },
      removeHeld: (vaultId) =>
        ops.push((tx) => {
          tx.objectStore(STORE_HELD).delete(vaultId);
        }),
      addConsumedDeleteId: (deleteId) =>
        ops.push((tx) => {
          tx.objectStore(STORE_CONSUMED).put({ deleteId });
        }),
      setLastVerifiedTransferSeq: (vaultId, seq) =>
        ops.push((tx) => {
          tx.objectStore(STORE_TRANSFER).put({ vaultId, seq });
        }),
      setItemHome: (itemId, vaultId) =>
        ops.push((tx) => {
          tx.objectStore(STORE_KV).put({ key: `${KV_ITEM_HOME}${itemId}`, value: vaultId } satisfies KvRow);
        }),
      addQuarantined: (item) =>
        ops.push((tx) => {
          // One row per itemId (the newest refusal): bounded by the homes this device holds, whatever the server sends.
          tx.objectStore(STORE_KV).put({ key: `${KV_QUARANTINE}${item.itemId}`, value: item } satisfies KvRow);
        }),
      setLogRecord: (rec) =>
        ops.push((tx) => {
          tx.objectStore(STORE_KV).put({ key: `${KV_LOG_RECORD}${rec.vaultId}`, value: { addSeq: rec.addSeq, carried: rec.carried } } satisfies KvRow);
        }),
      removeLogRecord: (vaultId) =>
        ops.push((tx) => {
          tx.objectStore(STORE_KV).delete(`${KV_LOG_RECORD}${vaultId}`);
        }),
      setItemCounterRow: (prefix, key, value) => ops.push((tx) => putItemCounterRowIn(tx, prefix, key, value)),
    };
    fn(batch); // pure buffering — a throw here commits nothing and is not a storage strike
    if (this.closed) return; // §D.2a
    try {
      await this.write([...ALL_STORES], async (tx) => {
        for (const op of ops) await op(tx);
      });
      if (!this.closed) this.pullFailures = 0;
    } catch (e) {
      this.pullFailures++; // breaker #6: one stuck-cache strike per failed commit
      throw e;
    }
  }

  // -- outbound queue --

  async enqueue(mutation: Mutation, preEdit?: QueuedPreEdit): Promise<boolean> {
    if (this.closed) return false; // §D.2a: a closed handle black-holes writes — report it (CR-01)
    let landed = false;
    await this.write([STORE_QUEUE], async (tx) => {
      await enqueueIn(tx, mutation, preEdit);
      // CR-01 VERIFIABILITY (the setAccountKeys pattern): re-read the mutationId INSIDE this tx.
      // A force-close/versionchange abort resolves write() as a caught no-op with `landed` never
      // set; a genuine commit failure re-throws (fail-loud, not silent). Only a row actually
      // present after the write earns `true` — never a black-holed enqueue reported as success.
      const key = await req(tx.objectStore(STORE_QUEUE).index("mutationId").getKey(mutation.mutationId));
      landed = key !== undefined;
    });
    return landed && !this.closed;
  }

  pending(): Promise<Mutation[]> {
    return this.read([STORE_QUEUE], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_QUEUE).getAll())) as QueueRow[]; // primary-key (seq) order = FIFO
      return rows.filter((r) => r.staged === 0).map((r) => r.mutation);
    });
  }

  queuedPreEdits(): Promise<{ mutationId: string; itemId: string; vaultId: string; preEdit: QueuedPreEdit }[]> {
    return this.read([STORE_QUEUE], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_QUEUE).getAll())) as QueueRow[];
      return rows
        .filter((r) => r.preEdit != null) // pre-M2 rows read back undefined — omitted, no migration
        .map((r) => ({ mutationId: r.mutationId, itemId: r.mutation.itemId, vaultId: r.vaultId, preEdit: r.preEdit! }));
    });
  }

  dequeue(mutationId: string): Promise<void> {
    return this.write([STORE_QUEUE], (tx) => dequeueIn(tx, mutationId));
  }

  dropPending(vaultId: string): Promise<void> {
    return this.write([STORE_QUEUE], (tx) => dropPendingIn(tx, vaultId));
  }

  markStagedDenied(mutationId: string): Promise<void> {
    return this.write([STORE_QUEUE], (tx) => markStagedDeniedIn(tx, mutationId));
  }

  stagedDenied(): Promise<Mutation[]> {
    return this.read([STORE_QUEUE], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_QUEUE).getAll())) as QueueRow[];
      return rows.filter((r) => r.staged === 1).map((r) => r.mutation);
    });
  }

  // -- holding area + replay floors (spec 03 §11) --

  putHeld(held: HeldVaultRecord & { cachedName?: string }): Promise<void> {
    const row = toHeldRow(held);
    return this.write([STORE_HELD], (tx) => {
      tx.objectStore(STORE_HELD).put(row);
    });
  }

  getHeld(vaultId: string): Promise<HeldVaultRecord | null> {
    return this.read([STORE_HELD], null, async (tx) => {
      const row = (await req(tx.objectStore(STORE_HELD).get(vaultId))) as HeldRow | undefined;
      return row ? fromHeldRow(row) : null;
    });
  }

  heldVaults(): Promise<HeldVaultRecord[]> {
    return this.read([STORE_HELD], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_HELD).getAll())) as HeldRow[];
      return rows.map(fromHeldRow);
    });
  }

  removeHeld(vaultId: string): Promise<void> {
    return this.write([STORE_HELD], (tx) => {
      tx.objectStore(STORE_HELD).delete(vaultId);
    });
  }

  addConsumedDeleteId(deleteId: string): Promise<void> {
    return this.write([STORE_CONSUMED], (tx) => {
      tx.objectStore(STORE_CONSUMED).put({ deleteId });
    });
  }

  isConsumedDeleteId(deleteId: string): Promise<boolean> {
    return this.read([STORE_CONSUMED], false, async (tx) => (await req(tx.objectStore(STORE_CONSUMED).getKey(deleteId))) !== undefined);
  }

  consumedDeleteIds(): Promise<string[]> {
    return this.read([STORE_CONSUMED], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_CONSUMED).getAll())) as { deleteId: string }[];
      return rows.map((r) => r.deleteId);
    });
  }

  lastVerifiedTransferSeq(vaultId: string): Promise<number> {
    return this.read([STORE_TRANSFER], 0, async (tx) => {
      const row = (await req(tx.objectStore(STORE_TRANSFER).get(vaultId))) as { vaultId: string; seq: number } | undefined;
      return typeof row?.seq === "number" ? row.seq : 0;
    });
  }

  setLastVerifiedTransferSeq(vaultId: string, seq: number): Promise<void> {
    return this.write([STORE_TRANSFER], (tx) => {
      tx.objectStore(STORE_TRANSFER).put({ vaultId, seq });
    });
  }

  itemCounterRows(prefix: ItemCounterPrefix): Promise<Map<string, unknown>> {
    return this.read([STORE_KV], new Map<string, unknown>(), async (tx) => {
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      const out = new Map<string, unknown>();
      for (const r of rows) if (r.key.startsWith(prefix)) out.set(r.key.slice(prefix.length), r.value);
      return out;
    });
  }

  setItemCounterRow(prefix: ItemCounterPrefix, key: string, value: string | WireItem | null): Promise<void> {
    return this.write([STORE_KV], (tx) => putItemCounterRowIn(tx, prefix, key, value));
  }

  keepItemAtRest(itemId: string, rows: readonly (readonly [ItemCounterPrefix, string | WireItem | null, string?])[], flagged: boolean | null): Promise<void> {
    return this.write(flagged === null ? [STORE_KV] : [STORE_KV, STORE_ITEMS], async (tx) => {
      for (const [prefix, value, key] of rows) putItemCounterRowIn(tx, prefix, key ?? itemId, value);
      if (flagged === null) return;
      // Read and written in this transaction: the row as kept now, with the flag the answer told.
      const items = tx.objectStore(STORE_ITEMS);
      const row = (await req(items.get(itemId))) as WireItem | undefined;
      if (row !== undefined && !row.deleted && Boolean(row.conflict) !== flagged) items.put({ ...row, conflict: flagged });
    });
  }

  async keepCopyPut(markId: string, mark: CopyPutMark): Promise<CopyPutMark | null> {
    let kept: CopyPutMark | null = null;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      const key = copyPutKey(markId);
      // A mark kept already stays as it is; a row there that does not read as one is replaced.
      if (copyPutMarkOf(kvValue(await req(kv.get(key)))) === null) kv.put({ key, value: mark } satisfies KvRow);
      // Read back in this transaction, and answered only once it commits: a closed copy's write is a no-op, and an
      // aborted one keeps nothing.
      const there = copyPutMarkOf(kvValue(await req(kv.get(key))));
      tx.addEventListener("complete", () => (kept = there));
    });
    return kept;
  }

  async takeCopyPut(markId: string, to: "said" | "given-up" = "said", given?: CopyPutMark): Promise<boolean | null> {
    let taken: boolean | null = null;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      const key = copyPutKey(markId);
      const mark = copyPutMarkOf(kvValue(await req(kv.get(key))));
      // A copy given up with no mark kept for it yet keeps the one it was given, as given up.
      const from = mark ?? (to === "given-up" && given !== undefined ? { ...given, state: "put" as const } : null);
      const take = from !== null && from.state === "put";
      if (from !== null && take) {
        const next: CopyPutMark = { ...from, state: to };
        kv.put({ key, value: next } satisfies KvRow);
      }
      // Known only once the transaction commits: a closed copy's write is a no-op, and an aborted one takes nothing.
      tx.addEventListener("complete", () => (taken = take));
    });
    return taken;
  }

  copyPutMarks(): Promise<Map<string, CopyPutMark>> {
    return this.read([STORE_KV], new Map<string, CopyPutMark>(), async (tx) => {
      const out = new Map<string, CopyPutMark>();
      for (const row of (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[]) {
        if (!row.key.startsWith(COPY_PUT_PREFIX)) continue;
        const mark = copyPutMarkOf(row.value);
        if (mark !== null) out.set(row.key.slice(COPY_PUT_PREFIX.length), mark);
      }
      return out;
    });
  }

  moveCopyRecords(markIds: ReadonlySet<string>, stays: boolean): Promise<CopyRecordsMoved> {
    if (this.closed) return Promise.resolve({ kind: "closed" });
    // A copy that goes is only read: what it holds goes with it. So is a copy sealed for its removal, which takes no
    // write and is removed before it is opened again.
    const removing = stays && !copySealed(this.userId);
    let tx: IDBTransaction;
    try {
      // Made now, at the call: a close that follows lets it finish.
      tx = this.db.transaction([STORE_KV], removing ? "readwrite" : "readonly");
    } catch {
      return Promise.resolve({ kind: this.closed ? "closed" : "failed" });
    }
    return this.moveIn(tx, markIds, removing);
  }

  /** {@link moveCopyRecords}'s work in [tx], the transaction its call made. */
  private async moveIn(tx: IDBTransaction, markIds: ReadonlySet<string>, removing: boolean): Promise<CopyRecordsMoved> {
    try {
      const kv = tx.objectStore(STORE_KV);
      const marks = new Map<string, CopyPutMark>();
      for (const row of (await req(kv.getAll())) as KvRow[]) {
        if (!row.key.startsWith(COPY_PUT_PREFIX)) continue;
        const markId = row.key.slice(COPY_PUT_PREFIX.length);
        const mark = copyPutMarkOf(row.value);
        if (mark === null || !markIds.has(markId)) continue;
        marks.set(markId, mark);
      }
      // The sources go, and the marks stay, each one not taken yet closed here as a taken one is: the page that moves it
      // holds it now with its source, and alone sends that copy again and says its line. A page that still uses the copy,
      // or is loaded over it later, finds the mark taken: it sends nothing of that copy and says nothing.
      if (removing) {
        for (const markId of markIds) kv.delete(itemCounterRowKey("item.copysource.", markId));
        for (const [markId, mark] of marks) {
          if (mark.state === "put") kv.put({ key: copyPutKey(markId), value: { ...mark, state: "said" } satisfies CopyPutMark } satisfies KvRow);
        }
      }
      await txDone(tx);
      return { kind: "moved", marks, removed: removing };
    } catch {
      try {
        tx.abort();
      } catch {
        /* it has ended already */
      }
      return { kind: "failed" };
    }
  }

  transferSeqs(): Promise<{ vaultId: string; seq: number }[]> {
    return this.read([STORE_TRANSFER], [], async (tx) => (await req(tx.objectStore(STORE_TRANSFER).getAll())) as { vaultId: string; seq: number }[]);
  }

  itemHomes(): Promise<{ itemId: string; vaultId: string }[]> {
    return this.read([STORE_KV], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      return rows
        .filter((r) => r.key.startsWith(KV_ITEM_HOME) && typeof r.value === "string")
        .map((r) => ({ itemId: r.key.slice(KV_ITEM_HOME.length), vaultId: r.value as string }));
    });
  }

  quarantined(): Promise<WireItem[]> {
    return this.read([STORE_KV], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      return rows.filter((r) => r.key.startsWith(KV_QUARANTINE) && r.value && typeof r.value === "object").map((r) => r.value as WireItem);
    });
  }

  logRecords(): Promise<VaultLogRecord[]> {
    return this.read([STORE_KV], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_KV).getAll())) as KvRow[];
      const out: VaultLogRecord[] = [];
      for (const r of rows) {
        if (!r.key.startsWith(KV_LOG_RECORD)) continue;
        const v = r.value as { addSeq?: unknown; carried?: unknown } | null;
        // A record that does not read is no record: hydrate decides that vault as a copy from before records were kept.
        if (v && typeof v === "object" && typeof v.addSeq === "number" && Number.isSafeInteger(v.addSeq) && typeof v.carried === "boolean") {
          out.push({ vaultId: r.key.slice(KV_LOG_RECORD.length), addSeq: v.addSeq, carried: v.carried });
        }
      }
      return out;
    });
  }

  // -- web-only accountKeys + policy (§A rows 6+8, design D5) --

  accountKeys(): Promise<AccountKeys | null> {
    return this.read([STORE_KV], null, async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get("accountKeys")));
      return v && typeof v === "object" ? (v as AccountKeys) : null;
    });
  }

  async setAccountKeys(keys: AccountKeys): Promise<boolean> {
    if (this.closed) return false;
    let written = false;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      if (!floorGood(keys)) {
        // §D.2c (breaker #5): never let an absent/sub-floor/over-ceiling payload
        // displace a good one — a hostile server refusing offline unlock later
        // must not get that for free. Read+decide+write in ONE tx.
        const current = kvValue(await req(kv.get("accountKeys"))) as AccountKeys | undefined;
        if (floorGood(current ?? null)) return; // keep old
      }
      kv.put({ key: "accountKeys", value: keys } satisfies KvRow);
      written = true;
    });
    return written && !this.closed;
  }

  /** The post-cut-over account keys with their genesis (spec 02 §8): what an offline unlock opens with openAccount. */
  accountKeysV2(): Promise<AccountKeysV2 | null> {
    return this.read([STORE_KV], null, async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get(KV_ACCOUNT_KEYS_V2)));
      return isCachedKeysV2(v) ? v : null;
    });
  }

  hasAccountKeysV2Row(): Promise<boolean> {
    return this.read([STORE_KV], false, async (tx) => (await req(tx.objectStore(STORE_KV).get(KV_ACCOUNT_KEYS_V2))) !== undefined);
  }

  /** As {@link setAccountKeys}: a copy without a genesis, or outside the KDF fence, never displaces a good one. */
  async setAccountKeysV2(keys: AccountKeysV2): Promise<boolean> {
    if (this.closed) return false;
    let written = false;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      if (!isCachedKeysV2(keys)) {
        if (isCachedKeysV2(kvValue(await req(kv.get(KV_ACCOUNT_KEYS_V2))))) return; // keep old
      }
      kv.put({ key: KV_ACCOUNT_KEYS_V2, value: keys } satisfies KvRow);
      written = true;
    });
    return written && !this.closed;
  }

  pendingWraps(): Promise<PendingWrap[]> {
    return this.read([STORE_KV], [], async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get(KV_PENDING_WRAPS)));
      return Array.isArray(v) ? v.filter(isPendingWrap).map((w) => ({ kdfSalt: w.kdfSalt, kdfParams: { ...w.kdfParams }, wrappedUvk: w.wrappedUvk, ...(atOf(w.at) !== undefined ? { at: atOf(w.at) } : {}) })) : [];
    });
  }

  async setPendingWraps(wraps: readonly PendingWrap[]): Promise<boolean> {
    if (this.closed) return false;
    let written = false;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      if (wraps.length === 0) kv.delete(KV_PENDING_WRAPS);
      else {
        // A wrap kept again keeps the day it was first kept; a new one is stamped now.
        const held = kvValue(await req(kv.get(KV_PENDING_WRAPS)));
        const firstKept = (w: PendingWrap): number => atOf(w.at) ?? (Array.isArray(held) ? held.filter(isPendingWrap).map((h) => (h.wrappedUvk === w.wrappedUvk ? atOf(h.at) : undefined)).find((a) => a !== undefined) : undefined) ?? Date.now();
        kv.put({ key: KV_PENDING_WRAPS, value: wraps.map((w) => ({ kdfSalt: w.kdfSalt, kdfParams: { ...w.kdfParams }, wrappedUvk: w.wrappedUvk, at: firstKept(w) })) } satisfies KvRow);
      }
      written = true;
    });
    return written && !this.closed;
  }

  halfMadeDue(): Promise<HalfMadeDueRow[]> {
    return this.read([STORE_KV], [], async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get(KV_HALF_MADE_DUE)));
      return Array.isArray(v) ? v.map(parseHalfMadeDueRow).filter((r): r is HalfMadeDueRow => r !== null) : [];
    });
  }

  async setHalfMadeDue(rows: readonly HalfMadeDueRow[]): Promise<boolean> {
    if (this.closed) return false;
    let written = false;
    await this.write([STORE_KV], async (tx) => {
      const kv = tx.objectStore(STORE_KV);
      if (rows.length === 0) kv.delete(KV_HALF_MADE_DUE);
      else kv.put({ key: KV_HALF_MADE_DUE, value: rows.map((r) => ({ vaultId: r.vaultId, copies: r.copies === null ? null : r.copies.map(([id, rev]) => [id, rev]) })) } satisfies KvRow);
      written = true;
    });
    return written && !this.closed;
  }

  async clearAccountKeys(): Promise<void> {
    if (this.closed) return;
    await this.write([STORE_KV], async (tx) => {
      tx.objectStore(STORE_KV).delete(KV_ACCOUNT_KEYS_V2);
      tx.objectStore(STORE_KV).delete("accountKeys");
    });
  }

  policy(): Promise<CachePolicy | null> {
    return this.read([STORE_KV], null, async (tx) => {
      const v = kvValue(await req(tx.objectStore(STORE_KV).get("policy")));
      return v && typeof v === "object" ? (v as CachePolicy) : null;
    });
  }

  setPolicy(policy: CachePolicy): Promise<void> {
    return this.write([STORE_KV], (tx) => {
      tx.objectStore(STORE_KV).put({ key: "policy", value: policy } satisfies KvRow);
    });
  }

  restoreStop(): Promise<RestoreStopMark | null> {
    return this.read([STORE_KV], null, async (tx) => readRestoreStop(kvValue(await req(tx.objectStore(STORE_KV).get(KV_RESTORE_STOP)))));
  }

  async setRestoreStop(mark: RestoreStopMark): Promise<boolean> {
    if (this.closed) return false;
    let written = false;
    await this.write([STORE_KV], (tx) => {
      tx.objectStore(STORE_KV).put({ key: KV_RESTORE_STOP, value: { at: mark.at, cursor: mark.cursor, served: mark.served } } satisfies KvRow);
      written = true;
    });
    return written && !this.closed;
  }

  // -- conflict copies of items with files that wait for the server (version 2) --

  async conflictCopyJobs(): Promise<KeptConflictCopy[]> {
    if (!hasConflictStores(this.db)) return [];
    return this.read([STORE_CONFLICT_COPIES], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_CONFLICT_COPIES).getAll())) as unknown[];
      const out: KeptConflictCopy[] = [];
      for (const row of rows) {
        const r = row as { copyId?: unknown; sealed?: unknown; owner?: unknown } | null;
        if (r && typeof r.copyId === "string" && r.sealed instanceof Uint8Array) out.push({ copyId: r.copyId, sealed: r.sealed, ...ownerField(typeof r.owner === "string" ? r.owner : undefined) });
      }
      return out;
    });
  }

  async putConflictCopyJob(copyId: string, sealed: Uint8Array, owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean> {
    if (this.closed || !hasConflictStores(this.db)) return false;
    let written = false;
    await this.write([STORE_CONFLICT_COPIES], async (tx) => {
      const jobs = tx.objectStore(STORE_CONFLICT_COPIES);
      if (stands !== undefined) {
        const had = (await req(jobs.get(copyId))) as { copyId?: unknown; sealed?: unknown; owner?: unknown } | undefined;
        if (had && typeof had.copyId === "string" && had.sealed instanceof Uint8Array && stands({ copyId: had.copyId, sealed: had.sealed, ...ownerField(typeof had.owner === "string" ? had.owner : undefined) })) return;
      }
      jobs.put({ copyId, sealed, ...ownerField(owner) });
      written = true;
    });
    return written && !this.closed;
  }

  async conflictCopyBodies(copyId: string): Promise<KeptConflictBody[]> {
    if (!hasConflictStores(this.db)) return [];
    return this.read([STORE_CONFLICT_BODIES], [], async (tx) => {
      const rows = (await req(tx.objectStore(STORE_CONFLICT_BODIES).getAll(conflictBodyRange(copyId)))) as unknown[];
      const out: KeptConflictBody[] = [];
      for (const row of rows) {
        const r = row as { copyId?: unknown; newId?: unknown; sealed?: unknown; owner?: unknown } | null;
        if (r && r.copyId === copyId && typeof r.newId === "string" && r.sealed instanceof Uint8Array) {
          out.push({ newId: r.newId, sealed: r.sealed, ...ownerField(typeof r.owner === "string" ? r.owner : undefined) });
        }
      }
      return out;
    });
  }

  async putConflictCopyBodies(copyId: string, bodies: readonly KeptConflictBody[], owner?: string): Promise<boolean> {
    if (this.closed || !hasConflictStores(this.db)) return false;
    let written = false;
    await this.write([STORE_CONFLICT_BODIES], (tx) => {
      const s = tx.objectStore(STORE_CONFLICT_BODIES);
      for (const b of bodies) s.put({ key: `${copyId}:${b.newId}`, copyId, newId: b.newId, sealed: b.sealed, ...ownerField(owner) });
      written = true;
    });
    return written && !this.closed;
  }

  async putConflictCopyFresh(copyId: string, sealed: Uint8Array, bodies: readonly KeptConflictBody[], owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean> {
    if (this.closed || !hasConflictStores(this.db)) return false;
    let written = false;
    await this.write([...CONFLICT_STORES], async (tx) => {
      const jobs = tx.objectStore(STORE_CONFLICT_COPIES);
      const kept = tx.objectStore(STORE_CONFLICT_BODIES);
      if (stands !== undefined) {
        const had = (await req(jobs.get(copyId))) as { copyId?: unknown; sealed?: unknown; owner?: unknown } | undefined;
        if (had && typeof had.copyId === "string" && had.sealed instanceof Uint8Array && stands({ copyId: had.copyId, sealed: had.sealed, ...ownerField(typeof had.owner === "string" ? had.owner : undefined) })) return;
      }
      // The bodies kept before for this owner go; a body of another account, or of no owner where one is named, stays.
      const before = (await req(kept.getAll(conflictBodyRange(copyId)))) as unknown[];
      for (const row of before) {
        const r = row as { key?: unknown; owner?: unknown } | null;
        if (r && typeof r.key === "string" && r.owner === owner) kept.delete(r.key);
      }
      jobs.put({ copyId, sealed, ...ownerField(owner) });
      for (const b of bodies) kept.put({ key: `${copyId}:${b.newId}`, copyId, newId: b.newId, sealed: b.sealed, ...ownerField(owner) });
      written = true;
    });
    return written && !this.closed;
  }

  async dropConflictCopy(copyId: string, owner?: string): Promise<void> {
    if (!hasConflictStores(this.db)) return;
    await this.write([...CONFLICT_STORES], async (tx) => {
      const jobs = tx.objectStore(STORE_CONFLICT_COPIES);
      const bodies = tx.objectStore(STORE_CONFLICT_BODIES);
      if (owner === undefined) {
        jobs.delete(copyId);
        bodies.delete(conflictBodyRange(copyId));
        return;
      }
      // Only this owner's rows: a row of another account, or of no owner, is never removed here.
      const [job, kept] = await Promise.all([req(jobs.get(copyId)), req(bodies.getAll(conflictBodyRange(copyId))) as Promise<unknown[]>]);
      if ((job as { owner?: unknown } | undefined)?.owner === owner) jobs.delete(copyId);
      for (const row of kept) {
        const r = row as { key?: unknown; owner?: unknown } | null;
        if (r && typeof r.key === "string" && r.owner === owner) bodies.delete(r.key);
      }
    });
  }

  // -- lifecycle --

  async wipe(): Promise<void> {
    this.close();
    await deleteDb(this.f, this.name);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    try {
      this.db.close();
    } catch {
      /* already closed */
    }
  }
}

// ---- the no-op impl -------------------------------------------------------------

const NOOP_BATCH: PullBatch = {
  setCursor: () => {},
  setLastSyncAt: () => {},
  upsertItem: () => {},
  deleteItem: () => {},
  upsertGrant: () => {},
  upsertVault: () => {},
  dropVault: () => {},
  clear: () => {},
  enqueue: () => {},
  dequeue: () => {},
  dropPending: () => {},
  markStagedDenied: () => {},
  putHeld: () => {},
  removeHeld: () => {},
  addConsumedDeleteId: () => {},
  setLastVerifiedTransferSeq: () => {},
  setItemHome: () => {},
  addQuarantined: () => {},
  setLogRecord: () => {},
  removeLogRecord: () => {},
  setItemCounterRow: () => {},
};

/**
 * The cache-less impl (§B.3/§B.4): per-device opt-out, unsupported/blocked
 * IndexedDB, org policy `offlineCacheAllowed=false`, and the §D.1 stuck-cache
 * demotion all run on this so `store.ts` has ONE code shape. Deliberately
 * EMPTY (not memory-backed): when nothing may persist, hydrate must see a cold
 * start and `VaultStore` keeps its own in-memory working set exactly as today.
 */
export class NullCache implements VaultCache {
  readonly durable = false;

  /** [unopened]: this stands in for a copy that exists or was asked for and did not open ({@link VaultCache.unopened}). */
  constructor(readonly unopened: boolean = false) {}

  async cursor(): Promise<number> {
    return 0;
  }
  async setCursor(_rev: number): Promise<void> {}
  async lastSyncAt(): Promise<number | null> {
    return null;
  }

  async upsertItem(_wire: WireItem, _carried?: readonly string[]): Promise<void> {}
  async deleteItem(_itemId: string): Promise<void> {}
  async envelopes(): Promise<WireItem[]> {
    return [];
  }
  async envelopesWithCarried(): Promise<{ items: WireItem[]; carried: Map<string, string[]> }> {
    return { items: [], carried: new Map() };
  }
  async servedLists(): Promise<Map<string, ServedListMark>> {
    return new Map();
  }

  async upsertGrant(_grant: WireGrant): Promise<void> {}
  async grants(): Promise<WireGrant[]> {
    return [];
  }
  async upsertVault(_vault: WireVault): Promise<void> {}
  async vaults(): Promise<WireVault[]> {
    return [];
  }
  async dropVault(_vaultId: string): Promise<void> {}

  async clear(): Promise<void> {}
  async applyPull(fn: (batch: PullBatch) => void): Promise<void> {
    fn(NOOP_BATCH); // uniform shape: the caller's buffering closure still runs
  }
  consecutiveCommitFailures(): number {
    return 0;
  }

  async enqueue(_mutation: Mutation, _preEdit?: QueuedPreEdit): Promise<boolean> {
    return false; // nothing persisted — honest (setAccountKeys parity); the caller does the real send
  }
  async pending(): Promise<Mutation[]> {
    return [];
  }
  async queuedPreEdits(): Promise<{ mutationId: string; itemId: string; vaultId: string; preEdit: QueuedPreEdit }[]> {
    return [];
  }
  async dequeue(_mutationId: string): Promise<void> {}
  async dropPending(_vaultId: string): Promise<void> {}
  async markStagedDenied(_mutationId: string): Promise<void> {}
  async stagedDenied(): Promise<Mutation[]> {
    return [];
  }

  async putHeld(_held: HeldVaultRecord & { cachedName?: string }): Promise<void> {}
  async getHeld(_vaultId: string): Promise<HeldVaultRecord | null> {
    return null;
  }
  async heldVaults(): Promise<HeldVaultRecord[]> {
    return [];
  }
  async removeHeld(_vaultId: string): Promise<void> {}

  async addConsumedDeleteId(_deleteId: string): Promise<void> {}
  async isConsumedDeleteId(_deleteId: string): Promise<boolean> {
    return false;
  }
  async consumedDeleteIds(): Promise<string[]> {
    return [];
  }
  async lastVerifiedTransferSeq(_vaultId: string): Promise<number> {
    return 0;
  }
  async setLastVerifiedTransferSeq(_vaultId: string, _seq: number): Promise<void> {}
  async transferSeqs(): Promise<{ vaultId: string; seq: number }[]> {
    return [];
  }
  async itemHomes(): Promise<{ itemId: string; vaultId: string }[]> {
    return [];
  }
  async quarantined(): Promise<WireItem[]> {
    return [];
  }
  async logRecords(): Promise<VaultLogRecord[]> {
    return [];
  }

  async itemCounterRows(_prefix: ItemCounterPrefix): Promise<Map<string, unknown>> {
    return new Map();
  }

  async setItemCounterRow(_prefix: ItemCounterPrefix, _key: string, _value: string | WireItem | null): Promise<void> {}

  async keepItemAtRest(_itemId: string, _rows: readonly (readonly [ItemCounterPrefix, string | WireItem | null, string?])[], _flagged: boolean | null): Promise<void> {}

  async keepCopyPut(_markId: string, _mark: CopyPutMark): Promise<CopyPutMark | null> {
    return null; // nothing kept: where nothing may persist, the store keeps such a mark in memory itself
  }

  async takeCopyPut(_markId: string, _to?: "said" | "given-up", _mark?: CopyPutMark): Promise<boolean | null> {
    return null;
  }

  async copyPutMarks(): Promise<Map<string, CopyPutMark>> {
    return new Map(); // nothing is kept at rest here
  }

  async moveCopyRecords(_markIds: ReadonlySet<string>, _stays: boolean): Promise<CopyRecordsMoved> {
    return { kind: "moved", marks: new Map(), removed: false }; // nothing is kept at rest here
  }

  async accountKeys(): Promise<AccountKeys | null> {
    return null;
  }
  async setAccountKeys(_keys: AccountKeys): Promise<boolean> {
    return false; // nothing persisted — honest
  }
  async accountKeysV2(): Promise<AccountKeysV2 | null> {
    return null;
  }
  async hasAccountKeysV2Row(): Promise<boolean> {
    return false;
  }
  async setAccountKeysV2(_keys: AccountKeysV2): Promise<boolean> {
    return false;
  }
  async pendingWraps(): Promise<PendingWrap[]> {
    return [];
  }
  async setPendingWraps(_wraps: readonly PendingWrap[]): Promise<boolean> {
    return false; // no copy here, so nothing to keep beside it
  }
  async halfMadeDue(): Promise<HalfMadeDueRow[]> {
    return [];
  }
  async setHalfMadeDue(_rows: readonly HalfMadeDueRow[]): Promise<boolean> {
    return false; // no copy here: the session's own memory keeps the list
  }
  async clearAccountKeys(): Promise<void> {} // nothing cached to clear
  async policy(): Promise<CachePolicy | null> {
    return null;
  }
  async setPolicy(_policy: CachePolicy): Promise<void> {}
  async restoreStop(): Promise<RestoreStopMark | null> {
    return null; // no copy, nothing to stop: a browser without its copy starts every session at zero
  }
  async setRestoreStop(_mark: RestoreStopMark): Promise<boolean> {
    return false;
  }

  // A conflict copy of an item with files that waits, and its file bodies, sealed as at rest: kept in this session's
  // memory only, so the copy can still be sent from them after the server swept the originals while the page stays open.
  // They go with the session (a lock, a sign-out, a reload, a closed tab).
  private readonly jobs = new Map<string, KeptConflictCopy>();
  private readonly bodies = new Map<string, Map<string, KeptConflictBody>>();

  async conflictCopyJobs(): Promise<KeptConflictCopy[]> {
    return [...this.jobs.values()];
  }
  async putConflictCopyJob(copyId: string, sealed: Uint8Array, owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean> {
    const had = this.jobs.get(copyId);
    if (had !== undefined && stands !== undefined && stands(had)) return false;
    this.jobs.set(copyId, { copyId, sealed, ...ownerField(owner) });
    return true;
  }
  async conflictCopyBodies(copyId: string): Promise<KeptConflictBody[]> {
    return [...(this.bodies.get(copyId)?.values() ?? [])];
  }
  async putConflictCopyBodies(copyId: string, bodies: readonly KeptConflictBody[], owner?: string): Promise<boolean> {
    const kept = this.bodies.get(copyId) ?? new Map<string, KeptConflictBody>();
    for (const b of bodies) kept.set(b.newId, { newId: b.newId, sealed: b.sealed, ...ownerField(owner) });
    this.bodies.set(copyId, kept);
    return true;
  }
  async putConflictCopyFresh(copyId: string, sealed: Uint8Array, bodies: readonly KeptConflictBody[], owner?: string, stands?: (kept: KeptConflictCopy) => boolean): Promise<boolean> {
    const had = this.jobs.get(copyId);
    if (had !== undefined && stands !== undefined && stands(had)) return false;
    this.jobs.set(copyId, { copyId, sealed, ...ownerField(owner) });
    const kept = new Map<string, KeptConflictBody>();
    for (const [newId, b] of this.bodies.get(copyId) ?? []) if (b.owner !== owner) kept.set(newId, b);
    for (const b of bodies) kept.set(b.newId, { newId: b.newId, sealed: b.sealed, ...ownerField(owner) });
    this.bodies.set(copyId, kept);
    return true;
  }
  async dropConflictCopy(copyId: string, owner?: string): Promise<void> {
    if (owner === undefined || this.jobs.get(copyId)?.owner === owner) this.jobs.delete(copyId);
    const kept = this.bodies.get(copyId);
    if (kept === undefined) return;
    for (const [newId, b] of kept) if (owner === undefined || b.owner === owner) kept.delete(newId);
    if (kept.size === 0) this.bodies.delete(copyId);
  }

  async wipe(): Promise<void> {
    this.jobs.clear();
    this.bodies.clear();
  }
  close(): void {}
}

/**
 * What the vault's opening runs on while a server's rule forbids the offline copy of an account that chose one here:
 * nothing of the live copy is kept (no rows, no queue, no account keys: an unlock without the server finds nothing), and
 * the held copies are read from and written to the account's held store, sealed as the copy's holding area keeps them.
 * A held copy made while the rule stands is at rest at once. Nothing is made by reading.
 */
export class HeldOnlyCache extends NullCache {
  constructor(private readonly userId: string) {
    super();
  }

  override async putHeld(held: HeldVaultRecord & { cachedName?: string }): Promise<void> {
    if (!(await writeHeldStore(this.userId, [{ put: held }]))) throw new Error("andvari held store: not written");
  }
  override async getHeld(vaultId: string): Promise<HeldVaultRecord | null> {
    return (await this.heldVaults()).find((h) => heldRowKey(h.vault.vaultId, h.setAside === true) === vaultId) ?? null;
  }
  override async heldVaults(): Promise<HeldVaultRecord[]> {
    try {
      return await readHeldStore(this.userId);
    } catch {
      return [];
    }
  }
  override async removeHeld(vaultId: string): Promise<void> {
    await writeHeldStore(this.userId, [{ remove: vaultId }]);
  }
  override async applyPull(fn: (batch: PullBatch) => void): Promise<void> {
    const ops: ({ put: HeldVaultRecord & { cachedName?: string } } | { remove: string })[] = [];
    fn({ ...NOOP_BATCH, putHeld: (held) => void ops.push({ put: held }), removeHeld: (vaultId) => void ops.push({ remove: vaultId }) });
    if (!(await writeHeldStore(this.userId, ops))) throw new Error("andvari held store: not written");
  }
}

/**
 * Public factory. Feature-detects IndexedDB (§B.5) and runs the §B.4 open-time
 * coherence story. On ANY open-time failure (a copy written by a newer build, a
 * passing error of the browser's store, a full disk) the copy is left as it is,
 * since it may hold changes not yet sent, and the answer is a NullCache marked
 * `unopened`: the session runs without its copy and says so (VaultStore
 * cacheDemoted). Only an open made to delete the copy ([forDeletion]: the
 * person's own sign-out or removal of the copy, wipeVaultCache) still deletes
 * one that does not open; a copy known to be stopped after a jump of the
 * server's counter is not deleted even then.
 */
export async function openVaultCache(userId: string, opts: { readonly forDeletion?: boolean } = {}): Promise<VaultCache> {
  const f = factory();
  if (!f) return new NullCache();
  try {
    return await IdbVaultCache.open(f, userId);
  } catch {
    if (!opts.forDeletion) return new NullCache(true);
    // Where this account's copy is known to have stopped after a jump of the server's counter (the localStorage mark,
    // read synchronously: vault/restorestop.ts), a failure of the browser's own store deletes nothing of it: no copy goes
    // without its person. Where the browser refused that mark this cannot be known before
    // the copy opens.
    if (!restoreStopped(userId)) await deleteDb(f, vaultDbName(userId)); // never rejects
    return new NullCache(true);
  }
}

/**
 * [userId]'s copy opened as it is ({@link IdbVaultCache.openExisting}): it makes, repairs and deletes nothing, so a
 * deletion of the copy by another tab just before this open leaves no database behind. NullCache where no copy exists,
 * or where it does not open as this account's copy of this schema.
 */
export async function openExistingVaultCache(userId: string): Promise<VaultCache> {
  const f = factory();
  if (!f) return new NullCache();
  try {
    return (await IdbVaultCache.openExisting(f, userId)) ?? new NullCache();
  } catch {
    return new NullCache();
  }
}
