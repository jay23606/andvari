// A fake server with the real server's rules for the files of an item in the trash and in its history, and the people
// around one shared vault, for the tests of a restore of an item with files over the real VaultStore
// (store.trash-restore-files.test.ts, store.version-restore-files.test.ts).
//
// The fake sync server of fakesyncserver.testkit.ts restores whatever a restore names, keeps no file list with a
// version, binds no upload to an item and has no sweep. A test of a restore with files would mean nothing there.
// TrashFilesServer keeps, as the real server does (spec 02 §6, §7; spec 03 §5, §5.1, §9; the server's
// AttachmentStore.namedBy, tracking and sweepOrphans, Items.archive, and its restore and purge routes):
// - every overwrite and every delete keeps the row it replaced as a version WITH the file ids that row named; only the
//   newest ten versions of an item stay, and a version that leaves the history names nothing any more;
// - a delete keeps the item's files: the version kept at the delete names them;
// - a file is held while the live item or a version in the history names it; when the last of these stops naming it,
//   its day starts (its release), and the sweep removes it only a day after the later of its release and its upload;
//   a file sent again while nothing names it starts its day again;
// - a restore is refused, thrown, as the route refuses it: an unknown or purged item 403 no_grant, a live item 400
//   item_not_deleted, an id twice 400 duplicate_attachment, a file not held (or held for another vault) 400
//   unknown_attachment, a file bound to another item 400 attachment_mismatch; a restore keeps no version;
// - a put is refused per row for its files as push refuses it (`rejected`, the same reasons); a put over an older
//   revision or over a deletion is graded `conflict` as the server grades it;
// - an upload is bound to the item and vault it was sent for; the same id for another item is attachment_id_taken,
//   for another vault no_grant;
// - a purge removes the item and its versions; their files are released then, and go at the sweep a day later.
// It records in `trail`, in order: `download:<id>`, `upload:<id>:<itemId>`, `<op>:<itemId>:<status>` per row of a
// push, `restore:<itemId>:<ids joined by ,>` for a restore it took, `refused-restore:<itemId>:<code>`, and
// `purge:<itemId>`.
import { expect } from "vitest";
import { ApiError } from "../api/client";
import type { AttachmentMeta, AttachmentRef, ItemDoc, Mutation, MutationResult, PushResponse, WireItem } from "../api/types";
import { decryptAttachment, fileKeyOf, HEADER_BYTES } from "../crypto/attachments";
import { copyOfBytes, toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { ALICE, BOB, browser, type Browser, contact, FakeSyncServer, freshDb, listed, person } from "./fakesyncserver.testkit";
import { openVaultCache } from "./idbcache";
import type { PendingUpload } from "./store";

/** The real server keeps a file nothing names for a day (AttachmentStore.orphanTtlMs). */
export const DAY_MS = 24 * 60 * 60 * 1000;
/** The server keeps the newest ten versions of an item (spec 02 §7). */
export const VERSIONS_KEPT = 10;

export class TrashFilesServer extends FakeSyncServer {
  /** Every file the server holds: the item and vault it is bound to, and when it landed (on [clock]). */
  readonly bound = new Map<string, { itemId: string; vaultId: string; at: number }>();
  /** The file ids each kept version named, by item id, then by the version's rev. A version with no entry names nothing. */
  readonly versionFiles = new Map<string, Map<number, string[]>>();
  /** When each file stopped being named (its release), on [clock]. */
  readonly releasedAt = new Map<string, number>();
  /** Every restore the server took: the item, and the file ids its request named, in order. */
  readonly restores: { itemId: string; attachmentIds: string[] }[] = [];
  /** The server's clock, for uploads, releases and the sweep; a test moves it. */
  clock = Date.UTC(2026, 10, 15, 12);
  readonly trail: string[] = [];

  constructor() {
    super();
    this.keepsTrash = true;
  }

  writerOf(userId: string, vaultId: string): boolean {
    if (this.personals.get(vaultId) === userId) return true;
    const g = this.grants.get(vaultId)?.get(userId);
    return g !== undefined && !g.revoked && g.role !== "reader";
  }

  readerOf(userId: string, vaultId: string): boolean {
    return this.personals.get(vaultId) === userId || this.grants.get(vaultId)?.get(userId)?.revoked === false;
  }

  /** The reason the server refuses [ids] named for [itemId] in [vaultId], in the server's order; null when none. */
  fileReason(itemId: string, vaultId: string, ids: readonly string[]): string | null {
    if (new Set(ids).size !== ids.length) return "duplicate_attachment";
    for (const id of ids) {
      const b = this.bound.get(id);
      if (b === undefined || !this.attachments.has(id) || b.vaultId !== vaultId) return "unknown_attachment";
      if (b.itemId !== itemId) return "attachment_mismatch";
    }
    return null;
  }

  /** The file ids the stored things of [itemId] name: the live row's list and the list of each version still kept. */
  namedBy(itemId: string): Set<string> {
    const out = new Set<string>();
    const row = this.items.get(itemId);
    if (row !== undefined && !row.deleted) for (const id of row.attachmentIds) out.add(id);
    const kept = new Set((this.versions.get(itemId) ?? []).map((v) => v.rev));
    for (const [rev, ids] of this.versionFiles.get(itemId) ?? []) if (kept.has(rev)) for (const id of ids) out.add(id);
    return out;
  }

  named(id: string): boolean {
    const b = this.bound.get(id);
    return b !== undefined && this.namedBy(b.itemId).has(id);
  }

  namedNow(): Set<string> {
    return new Set([...this.bound.keys()].filter((id) => this.named(id)));
  }

  /** Runs [block], a change, and keeps each file's release true, as the server's `tracking` does. */
  tracking<T>(block: () => T): T {
    const before = this.namedNow();
    const out = block();
    const after = this.namedNow();
    for (const id of before) if (!after.has(id)) this.releasedAt.set(id, this.clock);
    for (const id of after) this.releasedAt.delete(id);
    return out;
  }

  /** Keep [prev] as a version of its item with the files it named, then cap the history, as Items.archive does. */
  archive(prev: WireItem): void {
    if (prev.deleted || prev.blob === null) return;
    const list = [{ rev: prev.rev, blob: prev.blob, formatVersion: prev.formatVersion, archivedAt: this.clock }, ...(this.versions.get(prev.itemId) ?? []).filter((v) => v.rev !== prev.rev)];
    list.sort((a, b) => b.rev - a.rev);
    this.versions.set(prev.itemId, list.slice(0, VERSIONS_KEPT));
    const files = this.versionFiles.get(prev.itemId) ?? new Map<number, string[]>();
    files.set(prev.rev, [...prev.attachmentIds]);
    const kept = new Set(this.versions.get(prev.itemId)!.map((v) => v.rev));
    for (const rev of [...files.keys()]) if (!kept.has(rev)) files.delete(rev);
    this.versionFiles.set(prev.itemId, files);
  }

  /**
   * The version [rev] of [itemId] as a build that kept no file list archived it: it names no file from now on, so a file
   * only it named is released now and goes at the sweep a day later (spec 02 §6, Items.archive).
   */
  forgetVersionFiles(itemId: string, rev: number): void {
    this.tracking(() => this.versionFiles.get(itemId)?.delete(rev));
  }

  private applyPut(m: Mutation, prev: WireItem | undefined): MutationResult {
    const up = m.item!;
    const conflict = prev !== undefined && (m.baseItemRev < prev.rev || prev.deleted);
    const marked = conflict && prev !== undefined && !prev.deleted;
    if (prev !== undefined) this.archive(prev);
    const rev = ++this.rev;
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
    return { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem: { ...prev, attachmentIds: [...prev.attachmentIds] } };
  }

  private applyDelete(m: Mutation, prev: WireItem | undefined): MutationResult {
    if (prev === undefined || prev.deleted) return { mutationId: m.mutationId, status: "applied" };
    if (m.baseItemRev < prev.rev) return { mutationId: m.mutationId, status: "conflict", newItemRev: prev.rev, serverItem: { ...prev } };
    this.archive(prev);
    const rev = ++this.rev;
    // The item's files stay: the version just kept names them (spec 02 §7).
    this.items.set(m.itemId, { ...prev, rev, updatedAt: rev, deleted: true, conflict: false, blob: null, attachmentIds: [] });
    return { mutationId: m.mutationId, status: "applied", newItemRev: rev };
  }

  /** The real server's hourly sweep (AttachmentStore.sweepOrphans), at [clock]. The ids removed. */
  sweepAsTheServerDoes(): string[] {
    const cutoff = this.clock - DAY_MS;
    const gone: string[] = [];
    for (const [id, b] of [...this.bound]) {
      const dayFrom = Math.max(this.releasedAt.get(id) ?? 0, b.at);
      if (dayFrom >= cutoff || this.named(id)) continue;
      this.bound.delete(id);
      this.attachments.delete(id);
      this.releasedAt.delete(id);
      gone.push(id);
    }
    return gone;
  }

  override wireFor(userId: string) {
    const base = super.wireFor(userId);
    const s = this;
    return {
      ...base,
      async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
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
          const reason = m.op === "put" ? (s.fileReason(m.itemId, m.vaultId, m.item?.attachmentIds ?? []) ?? s.rejectRow?.(m) ?? null) : null;
          if (reason !== null) {
            results.push({ mutationId: m.mutationId, status: "rejected", reason });
            s.trail.push(`${m.op}:${m.itemId}:rejected`);
            continue;
          }
          const r = s.tracking(() => (m.op === "delete" ? s.applyDelete(m, prev) : s.applyPut(m, prev)));
          s.pushed.set(m.mutationId, r);
          results.push(r);
          s.trail.push(`${m.op}:${m.itemId}:${r.status}`);
        }
        return { rev: s.rev, results };
      },
      async restoreItem(itemId: string, upload: { formatVersion: number; attachmentIds: string[]; blob: string }): Promise<{ rev: number }> {
        const prev = s.items.get(itemId);
        s.writes.push(`restore:${prev?.vaultId ?? ""}`);
        const refuse = (status: number, code: string): never => {
          s.trail.push(`refused-restore:${itemId}:${code}`);
          throw new ApiError(status, code, code);
        };
        if (prev === undefined || !s.writerOf(userId, prev.vaultId)) return refuse(403, "no_grant");
        if (!prev.deleted) return refuse(400, "item_not_deleted");
        const reason = s.fileReason(itemId, prev.vaultId, upload.attachmentIds);
        if (reason !== null) return refuse(400, reason);
        const rev = ++s.rev;
        s.tracking(() =>
          s.items.set(itemId, { ...prev, rev, updatedAt: rev, deleted: false, conflict: false, formatVersion: upload.formatVersion, attachmentIds: [...upload.attachmentIds], blob: upload.blob }),
        );
        s.restores.push({ itemId, attachmentIds: [...upload.attachmentIds] });
        s.trail.push(`restore:${itemId}:${upload.attachmentIds.join(",")}`);
        return { rev };
      },
      async purgeItem(itemId: string): Promise<void> {
        const prev = s.items.get(itemId);
        s.writes.push(`purge:${prev?.vaultId ?? ""}`);
        if (prev === undefined || !s.writerOf(userId, prev.vaultId)) throw new ApiError(403, "no_grant", "no grant");
        if (!prev.deleted) throw new ApiError(400, "item_not_deleted", "item not deleted");
        s.tracking(() => {
          s.items.delete(itemId);
          s.versions.delete(itemId);
          s.versionFiles.delete(itemId);
        });
        s.trail.push(`purge:${itemId}`);
      },
      async uploadAttachment(id: string, itemId: string, vaultId: string, body: Uint8Array): Promise<AttachmentMeta> {
        s.writes.push(`upload:${vaultId}`);
        if (!s.writerOf(userId, vaultId)) throw new ApiError(403, "no_grant", "no grant");
        const bytes = copyOfBytes(body);
        if (bytes === null) throw new ApiError(400, "bad_request", "the body is not bytes");
        const had = s.bound.get(id);
        if (had !== undefined && had.vaultId !== vaultId) throw new ApiError(403, "no_grant", "no grant");
        const held = s.attachments.get(id)?.body;
        const same = held !== undefined && held.length === bytes.length && held.every((x, i) => x === bytes[i]);
        if (had !== undefined && (had.itemId !== itemId || !same)) throw new ApiError(400, "attachment_id_taken", "attachment id taken");
        if (had === undefined) {
          s.attachments.set(id, { vaultId, body: bytes });
          s.bound.set(id, { itemId, vaultId, at: s.clock });
          s.releasedAt.delete(id);
        } else if (!s.named(id)) {
          // The same file sent again while nothing names it: its day starts again now, never earlier.
          s.releasedAt.set(id, Math.max(s.releasedAt.get(id) ?? 0, s.clock));
        }
        s.trail.push(`upload:${id}:${itemId}`);
        return { attachmentId: id, itemId, vaultId, size: bytes.length, sha256: "", createdAt: had?.at ?? s.clock };
      },
      async downloadAttachment(id: string): Promise<Uint8Array> {
        s.trail.push(`download:${id}`);
        const a = s.attachments.get(id);
        if (a === undefined || !s.readerOf(userId, a.vaultId)) throw new ApiError(403, "no_grant", "no grant");
        return a.body.slice();
      },
    };
  }
}

/** A file's name and its bytes, made afresh at each call (a caller never holds the array another test reads). */
export interface TrashedFile {
  name: string;
  bytes: () => Uint8Array;
}
const fileOf = (name: string, n: number, a: number, b: number): TrashedFile => ({ name, bytes: () => Uint8Array.from({ length: n }, (_, i) => (i * a + b) & 0xff) });

/** One file over one 64 KiB chunk, and two small ones; no two alike. */
export const T_PASSPORT = fileOf("passport-scan.pdf", 70_000, 7, 3);
export const T_LEASE = fileOf("lease.pdf", 5_000, 13, 1);
export const T_RECEIPT = fileOf("receipt.png", 1_234, 31, 17);

export const LOCKER: ItemDoc = { type: "login", name: "Locker", login: { username: "locker-admin", password: "pw-a" }, notes: "the code is on the card" };
export const GARAGE: ItemDoc = { type: "login", name: "Garage", login: { username: "garage", password: "pw-g" } };

/** A fresh reference for [f]: a new id and a new file key. */
export const trashRefFor = (f: TrashedFile): AttachmentRef => ({ id: crypto.randomUUID(), name: f.name, size: f.bytes().length, fileKey: toB64(randomBytes(32)) });

/**
 * Alice owns "Family"; Bob is a writer of it who accepted. Bob's browser keeps a copy at rest. A fresh IndexedDB.
 */
export async function trashFamily() {
  freshDb();
  const server = new TrashFilesServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")], { cache: await openVaultCache(BOB) });
  const vaultId = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(vaultId, BOB, "writer");
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, vaultId)).toBe(true);
  return { server, alice, bob, vaultId };
}
export type TrashFamily = Awaited<ReturnType<typeof trashFamily>>;

/** An item saved with files: its id, the document as saved (whole, with its refs) and each file's bytes by name. */
export interface SavedWithFiles {
  itemId: string;
  doc: ItemDoc;
  plain: Map<string, Uint8Array>;
}

/** [who] saves a new item [doc] with [files] into the vault, uploads first. */
export async function saveWithFiles(f: TrashFamily, who: Browser, doc: ItemDoc, files: TrashedFile[]): Promise<SavedWithFiles> {
  const refs = files.map(trashRefFor);
  const whole: ItemDoc = { ...doc, attachments: refs };
  const uploads: PendingUpload[] = refs.map((r, i) => ({ id: r.id, data: files[i]!.bytes() }));
  await who.store.save(null, whole, uploads, undefined, f.vaultId);
  await who.store.sync();
  const itemId = who.store.list().find((i) => i.doc.name === doc.name && i.vaultId === f.vaultId)?.itemId;
  expect(itemId, `${doc.name} was saved`).toBeDefined();
  return { itemId: itemId!, doc: whole, plain: new Map(files.map((file) => [file.name, file.bytes()])) };
}

/** Restore [itemId] from the trash as the page does it: read the trash, open the entry whole, hand it to the store. */
export async function restoreFromTrash(who: Browser, itemId: string): Promise<void> {
  const entry = (await who.store.deletedItems()).find((d) => d.itemId === itemId);
  expect(entry, "the trash lists the item").toBeDefined();
  const whole = who.store.deletedItemDoc(itemId, entry!.vaultId);
  expect(whole, "the deleted item opens whole").not.toBeNull();
  await who.store.restoreDeleted(itemId, entry!.vaultId, whole!);
}

/** [row] opened whole, as the vault's owner opens it. */
export const openRow = (f: TrashFamily, row: WireItem): ItemDoc => f.alice.account.decryptItem(row);

/** Every other row of the vault as the server holds it: its rev, its file ids and its blob. */
export const othersThan = (f: TrashFamily, itemId: string): Map<string, string> =>
  new Map([...f.server.items.values()].filter((it) => it.vaultId === f.vaultId && it.itemId !== itemId).map((it) => [it.itemId, JSON.stringify([it.rev, it.attachmentIds, it.blob])]));

/** The plaintext of [ref]'s file as the server holds it, opened with [ref]'s own file key; null when gone or it does not open. */
export function plainOnServer(f: TrashFamily, ref: AttachmentRef): Uint8Array | null {
  const held = f.server.attachments.get(ref.id);
  const key = fileKeyOf(ref.fileKey);
  if (held === undefined || key === null) return null;
  try {
    return decryptAttachment(key, held.body.subarray(0, HEADER_BYTES), held.body.subarray(HEADER_BYTES));
  } catch {
    return null;
  }
}

/** [who] opens the file [id] of [itemId] through the store's own download, as the item's page does. */
export async function openInBrowser(who: Browser, itemId: string, id: string): Promise<Uint8Array> {
  const held = who.store.get(itemId);
  expect(held, "the browser holds the item").toBeDefined();
  const shown = (held!.doc.attachments ?? []).find((r) => r.id === id);
  expect(shown, `the item names ${id} as the browser holds it`).toBeDefined();
  return who.store.downloadAttachment(held!, shown!);
}

/** Bob's browser after a reload: the same profile and the same kept cache, a new store; it does not sync on its own. */
export async function reopenBob(f: TrashFamily): Promise<Browser> {
  return browser(f.server, f.bob.person, f.bob.contacts, { cache: await openVaultCache(BOB), again: f.bob.profile, sync: false });
}

/**
 * The server and [who]'s browser hold [itemId] restored from the trash with every file of [deleted], the document as it
 * was deleted: the restore named exactly those ids, the server binds them to the item, the text is unchanged, each file
 * opens byte for byte through the store's own download, nothing was refused, and no file was uploaded again from trail
 * index [from] on (the restore binds the files again; it never re-sends them).
 */
export async function expectRestoredWithFiles(f: TrashFamily, who: Browser, itemId: string, deleted: ItemDoc, plain: Map<string, Uint8Array>, from: number, why: string): Promise<void> {
  const ids = (deleted.attachments ?? []).map((r) => r.id);
  const restore = [...f.server.restores].reverse().find((r) => r.itemId === itemId);
  expect(restore, `the server took a restore of the item (${why}): ${f.server.trail.slice(from).join(" ")}`).toBeDefined();
  expect(restore!.attachmentIds, `the restore names the item's files, every one and only them (${why})`).toEqual(ids);

  const row = f.server.items.get(itemId);
  expect(row?.deleted, `the item is live again (${why})`).toBe(false);
  expect(row!.attachmentIds, `the server's row names the item's files (${why})`).toEqual(ids);
  for (const id of ids) {
    expect(f.server.bound.get(id)?.itemId, `${id} is bound to the item (${why})`).toBe(itemId);
    expect(f.server.bound.get(id)?.vaultId, `${id} is in the item's vault (${why})`).toBe(f.vaultId);
    expect(f.server.namedBy(itemId).has(id), `${id} is named by the live item (${why})`).toBe(true);
  }

  const doc = openRow(f, row!);
  const text = (d: ItemDoc) => JSON.stringify([d.type, d.name, d.login ?? null, d.notes ?? null]);
  expect(text(doc), `the item's text is as deleted (${why})`).toBe(text(deleted));
  expect(doc.attachments ?? [], `every file ref (id, name, size, file key) is as deleted (${why})`).toEqual(deleted.attachments ?? []);

  for (const ref of deleted.attachments ?? []) {
    expect(await openInBrowser(who, itemId, ref.id), `${ref.name} opens in the browser, byte for byte (${why})`).toEqual(plain.get(ref.name));
    expect(plainOnServer(f, ref), `${ref.name} is on the server and opens with the item's file key (${why})`).toEqual(plain.get(ref.name));
  }

  expect(who.store.notices().map((n) => n.kind), `nothing was refused (${why})`).not.toContain("write-rejected");
  const since = f.server.trail.slice(from);
  expect(since.filter((e) => e.startsWith("upload:")), `no file was uploaded again (${why})`).toEqual([]);
  expect(since.filter((e) => e.startsWith("refused-restore:") || e.endsWith(":rejected")), `nothing the server refused was sent (${why})`).toEqual([]);
}
