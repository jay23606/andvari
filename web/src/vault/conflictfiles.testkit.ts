// A fake server with the real server's rules for attached files and conflicts, and the people around one shared vault,
// for the tests of a conflict copy of an item with files over the real VaultStore (store.conflict-copy-files.test.ts,
// store.conflict-copy-refused.test.ts).
//
// The fake sync server of fakesyncserver.testkit.ts applies every put: it grades no conflict, binds no upload to an item,
// and checks no file a put names. A test of a conflict copy of an item with files would be green there on a copy that
// names the original's files. ConflictFilesServer keeps, as the real server does (spec 03 §5, §9; the server's
// Items.attachmentRefReason, applyPut and AttachmentStore):
// - a put conflicts when its base revision is below the stored row's (or the row is a deletion); the stored row then
//   carries the new value and the conflict mark, and the answer hands back the displaced row;
// - an upload is bound to the item and vault it was sent for; the same id sent again for another item is
//   `attachment_id_taken`, for another vault `no_grant`;
// - a put naming a file the server does not hold, or holds in another vault, is `rejected` `unknown_attachment`; one
//   naming a file bound to ANOTHER item is `rejected` `attachment_mismatch`;
// - sweepAsTheServerDoes removes every upload older than a day that the item it is bound to does not name while live.
// It records in `trail`, in order: `download:<id>`, `upload:<id>:<itemId>`, `<op>:<itemId>:<status>` per row of a
// push, and `unmarked:<itemId>` where a push took the conflict mark off a row. Its switches refuse the copy at each step.
import { expect } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentMeta, AttachmentRef, ItemDoc, Mutation, MutationResult, PushResponse, SyncResponse, WireItem } from "../api/types";
import { decryptAttachment, fileKeyOf, HEADER_BYTES } from "../crypto/attachments";
import { copyOfBytes, toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import type { PendingUpload } from "./store";

/** The real server keeps an upload no item names for a day (AttachmentStore.orphanTtlMs). */
export const ORPHAN_TTL_MS = 24 * 60 * 60 * 1000;
export const HOUR_MS = 60 * 60 * 1000;

const sameBytes = (a: Uint8Array | undefined, b: Uint8Array): boolean => a !== undefined && a.length === b.length && a.every((x, i) => x === b[i]);

export class ConflictFilesServer extends FakeSyncServer {
  /** Every file the server holds: the item and vault it is bound to, and when it landed (on [clock]). */
  readonly bound = new Map<string, { itemId: string; vaultId: string; at: number }>();
  /** The server's clock, for when an upload landed and for the sweep; a test moves it. */
  clock = Date.UTC(2026, 10, 15, 12);
  readonly trail: string[] = [];
  /** Every request fails as a fetch that got no answer while true. */
  offline = false;
  /** Answer the next push that holds a `conflict`, then go [offline]. */
  offlineAfterConflict = false;
  /** A reason the server refuses a put row for good with, after the file rules (null: none). */
  refuseRowFor: ((m: Mutation) => string | null) | null = null;
  /** A whole push refused with this error (null: none). */
  refusePush: ((ms: Mutation[]) => ApiError | null) | null = null;
  /** An upload for this item refused with this error (null: none). */
  refuseUpload: ((itemId: string) => ApiError | null) | null = null;
  /**
   * A conflicting put's answer leaves the displaced row out (`serverItemOmitted`), as the real server does past its
   * answer's limits; the row is then read from the item's history, which this server then keeps (keepsTrash).
   */
  omitDisplaced = false;

  private writerOf(userId: string, vaultId: string): boolean {
    if (this.personals.get(vaultId) === userId) return true;
    const g = this.grants.get(vaultId)?.get(userId);
    return g !== undefined && !g.revoked && g.role !== "reader";
  }

  /** The real server's per-row refusal of a put for its files, then the switches. */
  refusal(m: Mutation): string | null {
    if (m.op !== "put") return null;
    const ids = m.item?.attachmentIds ?? [];
    if (new Set(ids).size !== ids.length) return "duplicate_attachment";
    for (const id of ids) {
      const b = this.bound.get(id);
      if (b === undefined || !this.attachments.has(id) || b.vaultId !== m.vaultId) return "unknown_attachment";
      if (b.itemId !== m.itemId) return "attachment_mismatch";
    }
    return this.refuseRowFor?.(m) ?? this.rejectRow?.(m) ?? null;
  }

  private archive(prev: WireItem, at: number): void {
    if (prev.deleted || prev.blob === null) return;
    this.versions.set(prev.itemId, [{ rev: prev.rev, blob: prev.blob, formatVersion: prev.formatVersion, archivedAt: at }, ...(this.versions.get(prev.itemId) ?? [])]);
  }

  private applyPut(m: Mutation, prev: WireItem | undefined): MutationResult {
    const up = m.item!;
    const rev = ++this.rev;
    const conflict = prev !== undefined && (m.baseItemRev < prev.rev || prev.deleted);
    const marked = conflict && prev !== undefined && !prev.deleted;
    if (prev !== undefined) this.archive(prev, rev);
    this.items.set(m.itemId, {
      itemId: m.itemId,
      vaultId: m.vaultId,
      rev,
      createdAt: prev?.createdAt ?? 0,
      updatedAt: rev,
      deleted: false,
      conflict: marked,
      formatVersion: up.formatVersion,
      attachmentIds: [...up.attachmentIds],
      blob: up.blob,
    });
    if (!conflict || prev === undefined) return { mutationId: m.mutationId, status: "applied", newItemRev: rev };
    if (this.omitDisplaced && !prev.deleted) return { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItemOmitted: true };
    return { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem: { ...prev, attachmentIds: [...prev.attachmentIds] } };
  }

  private applyDelete(m: Mutation, prev: WireItem | undefined): MutationResult {
    if (prev === undefined || prev.deleted) return { mutationId: m.mutationId, status: "applied" };
    if (m.baseItemRev < prev.rev) return { mutationId: m.mutationId, status: "conflict", newItemRev: prev.rev, serverItem: { ...prev } };
    const rev = ++this.rev;
    this.archive(prev, rev);
    this.items.set(m.itemId, { ...prev, rev, updatedAt: rev, deleted: true, conflict: false, blob: null, attachmentIds: [] });
    for (const [id, b] of [...this.bound]) {
      if (b.itemId !== m.itemId) continue;
      this.bound.delete(id);
      this.attachments.delete(id);
    }
    return { mutationId: m.mutationId, status: "applied", newItemRev: rev };
  }

  /** The real server's hourly sweep (AttachmentStore.sweepOrphans), at [clock]. The ids removed. */
  sweepAsTheServerDoes(): string[] {
    const cutoff = this.clock - ORPHAN_TTL_MS;
    const gone: string[] = [];
    for (const [id, b] of [...this.bound]) {
      const it = this.items.get(b.itemId);
      const named = it !== undefined && !it.deleted && it.attachmentIds.includes(id);
      if (b.at >= cutoff || named) continue;
      this.bound.delete(id);
      this.attachments.delete(id);
      gone.push(id);
    }
    return gone;
  }

  override wireFor(userId: string) {
    const base = super.wireFor(userId);
    const s = this;
    return {
      ...base,
      async sync(since: number): Promise<SyncResponse> {
        if (s.offline) throw new TypeError("Failed to fetch");
        return base.sync(since);
      },
      async itemVersions(itemId: string) {
        if (s.offline) throw new TypeError("Failed to fetch");
        return base.itemVersions(itemId);
      },
      async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
        if (s.offline) throw new TypeError("Failed to fetch");
        const refused = s.refusePush?.(mutations) ?? null;
        if (refused !== null) {
          s.trail.push(`refused-push:${refused.status}`);
          throw refused;
        }
        if (s.beforePush) await s.beforePush();
        const results: MutationResult[] = [];
        for (const m of mutations) {
          s.writes.push(`push:${m.vaultId}`);
          const done = s.pushed.get(m.mutationId);
          if (done) {
            results.push(done);
            continue;
          }
          const prev = s.items.get(m.itemId);
          if (!s.writerOf(userId, m.vaultId) || s.denyRow?.(m) === true || (prev !== undefined && prev.vaultId !== m.vaultId)) {
            results.push({ mutationId: m.mutationId, status: "denied" });
            continue;
          }
          const reason = s.refusal(m);
          if (reason !== null) {
            results.push({ mutationId: m.mutationId, status: "rejected", reason });
            s.trail.push(`${m.op}:${m.itemId}:rejected`);
            continue;
          }
          const r = m.op === "delete" ? s.applyDelete(m, prev) : s.applyPut(m, prev);
          s.pushed.set(m.mutationId, r);
          results.push(r);
          s.trail.push(`${m.op}:${m.itemId}:${r.status}`);
          if (prev?.conflict === true && s.items.get(m.itemId)?.conflict === false) s.trail.push(`unmarked:${m.itemId}`);
        }
        if (s.offlineAfterConflict && results.some((r) => r.status === "conflict")) {
          s.offlineAfterConflict = false;
          s.offline = true;
        }
        return { rev: s.rev, results };
      },
      async uploadAttachment(id: string, itemId: string, vaultId: string, body: Uint8Array): Promise<AttachmentMeta> {
        if (s.offline) throw new TypeError("Failed to fetch");
        const refused = s.refuseUpload?.(itemId) ?? null;
        if (refused !== null) {
          s.trail.push(`refused-upload:${id}:${itemId}`);
          throw refused;
        }
        s.writes.push(`upload:${vaultId}`);
        if (!s.writerOf(userId, vaultId)) throw new ApiError(403, "no_grant", "no grant");
        const bytes = copyOfBytes(body);
        if (bytes === null) throw new ApiError(400, "bad_request", "the body is not bytes");
        const had = s.bound.get(id);
        if (had !== undefined && had.vaultId !== vaultId) throw new ApiError(403, "no_grant", "no grant");
        if (had !== undefined && (had.itemId !== itemId || !sameBytes(s.attachments.get(id)?.body, bytes))) throw new ApiError(400, "attachment_id_taken", "attachment id taken");
        if (had === undefined) {
          s.attachments.set(id, { vaultId, body: bytes });
          s.bound.set(id, { itemId, vaultId, at: s.clock });
        }
        s.trail.push(`upload:${id}:${itemId}`);
        return { attachmentId: id, itemId, vaultId, size: bytes.length, sha256: "", createdAt: had?.at ?? s.clock };
      },
      async downloadAttachment(id: string): Promise<Uint8Array> {
        if (s.offline) throw new TypeError("Failed to fetch");
        s.trail.push(`download:${id}`);
        return base.downloadAttachment(id);
      },
    };
  }
}

/** A file's name and its bytes, made afresh at each call (a caller never holds the array another test reads). */
export interface ConflictFile {
  name: string;
  bytes: () => Uint8Array;
}
const fileOf = (name: string, n: number, a: number, b: number): ConflictFile => ({ name, bytes: () => Uint8Array.from({ length: n }, (_, i) => (i * a + b) & 0xff) });

/** More than one 64 KiB chunk, and two small ones; no two alike. RECEIPT_OTHER has RECEIPT's name and other bytes. */
export const PASSPORT = fileOf("passport-scan.pdf", 70_000, 7, 3);
export const LEASE = fileOf("lease.pdf", 5_000, 13, 1);
export const RECEIPT = fileOf("receipt.png", 1_234, 31, 17);
export const RECEIPT_OTHER = fileOf("receipt.png", 2_345, 5, 101);

/** The item before the conflict, the losing side's version (Alice's) and the winning side's (Bob's). */
export const BASE_DOC: ItemDoc = { type: "login", name: "Safe deposit", login: { username: "fam", password: "base-pw" } };
export const LOSING_DOC: ItemDoc = { ...BASE_DOC, login: { username: "alice-new", password: "alice-pw" }, notes: "changed by Alice" };
export const WINNING_DOC: ItemDoc = { ...BASE_DOC, login: { username: "fam", password: "bob-pw" } };
export const carriesLosingText = (d: ItemDoc): boolean => d.login?.username === "alice-new" && d.login?.password === "alice-pw" && d.notes === "changed by Alice";
export const carriesWinningText = (d: ItemDoc): boolean => d.login?.username === "fam" && d.login?.password === "bob-pw";

/** A fresh reference for [f]: a new id and a new file key. */
export const refFor = (f: ConflictFile): AttachmentRef => ({ id: crypto.randomUUID(), name: f.name, size: f.bytes().length, fileKey: toB64(randomBytes(32)) });
const uploadOf = (ref: AttachmentRef, f: ConflictFile): PendingUpload => ({ id: ref.id, data: f.bytes() });

/**
 * Alice owns "Family"; Bob is a writer of it who accepted. Bob's browser keeps a copy at rest unless [durable] is false
 * (then his conflict copies wait in memory). A fresh IndexedDB.
 */
export async function conflictFamily(opts: { durable?: boolean } = {}) {
  freshDb();
  const server = new ConflictFilesServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], opts.durable === false ? {} : { cache: await openVaultCache(BOB) });
  const vaultId = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(vaultId, BOB, "writer");
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, vaultId)).toBe(true);
  return { server, alice, bob, vaultId };
}
export type ConflictFamily = Awaited<ReturnType<typeof conflictFamily>>;

/** The files of the item at each side of the conflict (core ConflictShape's twin). */
export type Shape = "loser-added-a-file" | "loser-removed-a-file" | "both-kept-the-same-file" | "winner-removed-a-file" | "both-added-one-name";
export const SHAPES: readonly Shape[] = ["loser-added-a-file", "loser-removed-a-file", "both-kept-the-same-file", "winner-removed-a-file", "both-added-one-name"];

export interface Played extends ConflictFamily {
  itemId: string;
  losing: ItemDoc;
  winning: ItemDoc;
  /** Each file's plaintext by name, as the losing side and the winning side hold it. */
  losingPlain: Map<string, Uint8Array>;
  winningPlain: Map<string, Uint8Array>;
  /** Every file id either side named, and the base. */
  idsSeen: Set<string>;
  /** The stored bytes of each file of the winning version that was on the server before Bob saved. */
  winningStored: Map<string, Uint8Array>;
  /** What Bob's save threw, or null: not what these tests judge (a refused copy may fail it). */
  saved: unknown;
}

/**
 * Plays [shape]: Alice creates the item with its base files and Bob pulls it; Alice saves her version (it lands first and
 * loses); [beforeSave] arms the server; Bob saves his version from the revision he holds, and wins.
 */
export async function playConflict(
  shape: Shape,
  opts: { durable?: boolean; omitDisplaced?: boolean; beforeSave?: (f: ConflictFamily, itemId: string) => void } = {},
): Promise<Played> {
  const f = await conflictFamily({ durable: opts.durable });
  if (opts.omitDisplaced === true) {
    f.server.omitDisplaced = true;
    f.server.keepsTrash = true;
  }
  const { server, alice, bob, vaultId } = f;
  const baseFiles: ConflictFile[] = shape === "loser-removed-a-file" || shape === "winner-removed-a-file" ? [PASSPORT, LEASE] : shape === "both-kept-the-same-file" ? [PASSPORT] : [];
  const baseRefs = baseFiles.map(refFor);
  await alice.store.save(null, { ...BASE_DOC, attachments: baseRefs }, baseFiles.map((file, i) => uploadOf(baseRefs[i]!, file)), undefined, vaultId);
  const itemId = alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await bob.store.sync();
  expect(bob.store.get(itemId), "Bob holds the item before the conflict").toBeDefined();

  const fileOfRef = new Map<string, ConflictFile>(baseRefs.map((r, i) => [r.id, baseFiles[i]!]));
  const aliceNew = shape === "loser-added-a-file" || shape === "both-added-one-name" ? [refFor(RECEIPT)] : [];
  for (const r of aliceNew) fileOfRef.set(r.id, RECEIPT);
  const losingRefs = shape === "loser-removed-a-file" ? baseRefs.slice(0, 1) : [...baseRefs, ...aliceNew];
  const losing: ItemDoc = { ...LOSING_DOC, attachments: losingRefs };
  await alice.store.save(itemId, losing, aliceNew.map((r) => uploadOf(r, RECEIPT)), undefined, vaultId);

  const bobNew = shape === "both-added-one-name" ? [refFor(RECEIPT_OTHER)] : [];
  for (const r of bobNew) fileOfRef.set(r.id, RECEIPT_OTHER);
  const winningRefs = shape === "winner-removed-a-file" ? baseRefs.slice(0, 1) : [...baseRefs, ...bobNew];
  const winning: ItemDoc = { ...WINNING_DOC, attachments: winningRefs };
  const plainOf = (refs: AttachmentRef[]) => new Map(refs.map((r) => [r.name, fileOfRef.get(r.id)!.bytes()]));
  const winningStored = new Map<string, Uint8Array>();
  for (const r of winningRefs) {
    const held = server.attachments.get(r.id);
    if (held !== undefined) winningStored.set(r.id, held.body.slice());
  }

  opts.beforeSave?.(f, itemId);
  const saved = await bob.store.save(itemId, winning, bobNew.map((r) => uploadOf(r, RECEIPT_OTHER)), undefined, vaultId).then(
    () => null,
    (e: unknown) => e,
  );
  const idsSeen = new Set([...baseRefs, ...losingRefs, ...winningRefs].map((r) => r.id));
  return { ...f, itemId, losing, winning, losingPlain: plainOf(losingRefs), winningPlain: plainOf(winningRefs), idsSeen, winningStored, saved };
}

/**
 * The row of [itemId] as the real server leaves it when another device's put won a conflict and that device never made
 * the copy (spec 03 §5). Alice saves [displaced] over the row Bob holds ([uploads]: its new files), and Bob does not pull
 * it; then the row Bob holds is stored over it at a new revision, marked: the other device's put, made from the revision
 * before Alice's. The server keeps the displaced row in the item's history, newest first, as the real server does, and
 * serves that history (keepsTrash). Answers the displaced row and the marked one.
 */
export async function markOverADisplacedVersion(
  f: ConflictFamily,
  itemId: string,
  displaced: ItemDoc,
  uploads: PendingUpload[],
): Promise<{ displacedRow: WireItem; marked: WireItem }> {
  const held = f.server.items.get(itemId)!;
  await f.alice.store.save(itemId, displaced, uploads, undefined, f.vaultId);
  const displacedRow = f.server.items.get(itemId)!;
  expect(displacedRow.rev > held.rev && displacedRow.blob !== null, "rig: Alice's change landed over the row Bob holds").toBe(true);
  const rev = ++f.server.rev;
  f.server.versions.set(itemId, [
    { rev: displacedRow.rev, blob: displacedRow.blob!, formatVersion: displacedRow.formatVersion, archivedAt: rev },
    ...(f.server.versions.get(itemId) ?? []),
  ]);
  const marked: WireItem = { ...held, rev, updatedAt: rev, conflict: true };
  f.server.items.set(itemId, marked);
  f.server.keepsTrash = true;
  return { displacedRow, marked };
}

/** Syncs of [who] whose outcome these tests do not judge (a refused copy may fail them); the server says what landed. */
export async function settle(who: Browser, times = 2): Promise<void> {
  for (let i = 0; i < times; i++) await who.store.sync().catch(() => undefined);
}

export const liveRows = (f: ConflictFamily): WireItem[] => [...f.server.items.values()].filter((it) => !it.deleted && it.vaultId === f.vaultId);
/** [row] opened whole, as the vault's owner opens it. */
export const openRow = (f: ConflictFamily, row: WireItem): ItemDoc => f.alice.account.decryptItem(row);

/** The plaintext of [ref]'s file as the server holds it, opened with [ref]'s own file key; null when gone or it does not open. */
export function plainOnServer(f: ConflictFamily, ref: AttachmentRef): Uint8Array | null {
  const held = f.server.attachments.get(ref.id);
  const key = fileKeyOf(ref.fileKey);
  if (held === undefined || key === null) return null;
  try {
    return decryptAttachment(key, held.body.subarray(0, HEADER_BYTES), held.body.subarray(HEADER_BYTES));
  } catch {
    return null;
  }
}

/** Whether [needle]'s first [window] bytes (all of it when shorter) appear anywhere in [hay]: plaintext at rest. */
export function holdsPlain(hay: Uint8Array, needle: Uint8Array, window = 32): boolean {
  const n = needle.subarray(0, Math.min(window, needle.length));
  if (n.length === 0 || hay.length < n.length) return false;
  outer: for (let i = 0; i + n.length <= hay.length; i++) {
    for (let j = 0; j < n.length; j++) if (hay[i + j] !== n[j]) continue outer;
    return true;
  }
  return false;
}

/** Bob's browser after a reload: the same profile and the same kept cache, a new store; it does not sync on its own. */
export async function reopenBob(f: ConflictFamily): Promise<Browser> {
  return browser(f.server, f.bob.person, f.bob.contacts, { cache: await openVaultCache(BOB), again: f.bob.profile, sync: false });
}

/** A put of an item the server does not hold yet, in the vault, other than [itemId]: a conflict copy here. */
export const isNewItemPut = (f: ConflictFamily, m: Mutation, itemId: string): boolean =>
  m.op === "put" && m.vaultId === f.vaultId && m.itemId !== itemId && m.baseItemRev === 0 && !f.server.items.has(m.itemId);

/** The server holds the winning version as Bob saved it, its files untouched and bound to it. */
export function expectWinnerKept(p: Played, why: string): void {
  const row = p.server.items.get(p.itemId);
  expect(row, why).toBeDefined();
  expect(row!.deleted, why).toBe(false);
  expect(carriesWinningText(openRow(p, row!)), `the item holds the winning text (${why})`).toBe(true);
  expect(row!.attachmentIds, `the item names its own files, and only them (${why})`).toEqual(p.winning.attachments!.map((r) => r.id));
  for (const ref of p.winning.attachments!) {
    expect(p.server.bound.get(ref.id)?.itemId, `${ref.name} is still bound to the item (${why})`).toBe(p.itemId);
    const before = p.winningStored.get(ref.id);
    if (before !== undefined) expect(sameBytes(p.server.attachments.get(ref.id)?.body, before), `${ref.name} is stored as it was (${why})`).toBe(true);
    expect(plainOnServer(p, ref), `${ref.name} opens to its bytes (${why})`).toEqual(p.winningPlain.get(ref.name));
  }
}

/**
 * The one conflict copy on the server: a new item of the vault carrying the losing text ([expectLosing]; else the
 * winning text), every file of [plain] under a FRESH id bound to the copy, each opening to the same bytes. Its row.
 */
export function expectCopyLanded(p: Played, plain: Map<string, Uint8Array>, expectLosing: boolean, why: string): WireItem {
  const others = liveRows(p).filter((r) => r.itemId !== p.itemId);
  expect(others.map((r) => openRow(p, r).name), `exactly one copy landed (${why})`).toHaveLength(1);
  const row = others[0]!;
  const doc = openRow(p, row);
  expect(doc.name.startsWith(`${BASE_DOC.name} (conflict `), `the copy is named as a conflict copy: ${doc.name} (${why})`).toBe(true);
  expect(expectLosing ? carriesLosingText(doc) : carriesWinningText(doc), `the copy carries the ${expectLosing ? "losing" : "flagged"} version's text (${why})`).toBe(true);
  const refs = doc.attachments ?? [];
  expect(refs.map((r) => r.name).sort(), `the copy carries every file of that version, and no other (${why})`).toEqual([...plain.keys()].sort());
  expect(row.attachmentIds, `the copy's row names exactly the files its document names (${why})`).toEqual(refs.map((r) => r.id));
  expect(new Set(refs.map((r) => r.id)).size, `no file id twice (${why})`).toBe(refs.length);
  for (const ref of refs) {
    expect(ref.id, `${ref.name}: a canonical id (${why})`).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
    expect(p.idsSeen.has(ref.id), `${ref.name}: a fresh id, not one the original or the winner named (${why})`).toBe(false);
    const b = p.server.bound.get(ref.id);
    expect(b?.itemId, `${ref.name}: bound to the copy itself (${why})`).toBe(row.itemId);
    expect(b?.vaultId, `${ref.name}: in the copy's vault (${why})`).toBe(p.vaultId);
    expect(ref.size, `${ref.name}: its size (${why})`).toBe(plain.get(ref.name)!.length);
    expect(plainOnServer(p, ref), `${ref.name}: byte for byte the version's file (${why})`).toEqual(plain.get(ref.name));
  }
  return row;
}

/**
 * The order on the wire: each file of the copy was read from the original, then uploaded bound to the copy, before the
 * copy's put; the copy was not put before its files were up; the mark came off only after the copy was applied; this
 * browser deleted nothing.
 */
export function expectCopyOrder(p: Played, copy: WireItem, source: ItemDoc, why: string): void {
  const t = p.server.trail;
  const put = t.indexOf(`put:${copy.itemId}:applied`);
  expect(put, `the copy's put was applied (${why}): ${t.join(" ")}`).toBeGreaterThanOrEqual(0);
  expect(t.slice(0, put).filter((e) => e.startsWith(`put:${copy.itemId}:`)), `the copy was not put before its files were up (${why})`).toEqual([]);
  expect(t.indexOf(`unmarked:${p.itemId}`), `the mark came off only after the copy was applied (${why}): ${t.join(" ")}`).toBeGreaterThan(put);
  for (const ref of openRow(p, copy).attachments ?? []) {
    const original = (source.attachments ?? []).find((r) => r.name === ref.name)!;
    const up = t.indexOf(`upload:${ref.id}:${copy.itemId}`);
    const read = t.indexOf(`download:${original.id}`);
    expect(read >= 0 && read < up, `${ref.name}: read from the original before its upload (${why}): ${t.join(" ")}`).toBe(true);
    expect(up < put, `${ref.name}: uploaded before the copy's put (${why})`).toBe(true);
  }
  expect(t.filter((e) => e.startsWith("delete:")), `this browser deleted nothing (${why})`).toEqual([]);
}
