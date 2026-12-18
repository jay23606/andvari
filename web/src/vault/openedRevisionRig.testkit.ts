import { expect } from "vitest";
import { memoryStorage } from "../api/devicesecret";
import type { AttachmentRef, ItemDoc, Mutation, MutationResult, PushResponse, SyncResponse } from "../api/types";
import { toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { webAskGateOf } from "./askgate";
import { ALICE, browser, type Browser, FakeSyncServer, person } from "./fakesyncserver.testkit";
import { type KeptField, keptFields, withKeptList } from "./itemclosed";
import { addItem, copiesOf, openEditor, saveEdit, told } from "./openedRevisionSeam.testkit";
import type { VaultItem, VaultStore } from "./store";

/**
 * The bed of this set (no placeholder). One account in two browsers over one fake server ([GradingServer]) that grades a
 * put as the real server does (spec 03 §5): a put whose base revision is below the stored row's is a conflict, and the
 * server keeps the put and hands the displaced row back. [Rig.here] is the browser whose editor the tests drive;
 * [Rig.other] is the account's other browser, whose change reaches [Rig.here] by a sync. Each is the real VaultStore,
 * with no offline copy.
 */

/** [FakeSyncServer] that grades puts by their base revision, records every mutation it receives, and can be out of reach. */
export class GradingServer extends FakeSyncServer {
  /** While true, every sync and push fails as a request that got no answer. */
  offline = false;
  /** Every mutation received, in order. */
  received: Mutation[] = [];

  private writesTo(userId: string, vaultId: string): boolean {
    if (this.personals.get(vaultId) === userId) return true;
    const g = this.grants.get(vaultId)?.get(userId);
    return g !== undefined && !g.revoked && g.role !== "reader";
  }

  override wireFor(userId: string): ReturnType<FakeSyncServer["wireFor"]> {
    const base = super.wireFor(userId);
    const s = this;
    return {
      ...base,
      async sync(since: number): Promise<SyncResponse> {
        if (s.offline) throw new TypeError("offline");
        return base.sync(since);
      },
      async pushMutations(mutations: Mutation[]): Promise<PushResponse> {
        if (s.offline) throw new TypeError("offline");
        s.received.push(...mutations);
        const results: MutationResult[] = [];
        for (const m of mutations) {
          const prev = s.items.get(m.itemId);
          const up = m.item;
          if (!s.pushed.has(m.mutationId) && m.op === "put" && up !== undefined && prev !== undefined && !prev.deleted && m.baseItemRev < prev.rev && s.writesTo(userId, m.vaultId)) {
            // The server keeps this put (marked as a conflict) and answers the row it displaced.
            s.writes.push(`push:${m.vaultId}`);
            const rev = ++s.rev;
            if (prev.blob !== null) s.versions.set(m.itemId, [{ rev: prev.rev, blob: prev.blob, formatVersion: prev.formatVersion, archivedAt: rev }, ...(s.versions.get(m.itemId) ?? [])]);
            s.items.set(m.itemId, {
              itemId: m.itemId,
              vaultId: m.vaultId,
              rev,
              createdAt: prev.createdAt,
              updatedAt: rev,
              deleted: false,
              conflict: true,
              formatVersion: up.formatVersion,
              attachmentIds: up.attachmentIds,
              blob: up.blob,
            });
            const r: MutationResult = { mutationId: m.mutationId, status: "conflict", newItemRev: rev, serverItem: { ...prev } };
            s.pushed.set(m.mutationId, r);
            results.push(r);
            continue;
          }
          results.push(...(await base.pushMutations([m])).results);
        }
        return { rev: s.rev, results };
      },
    };
  }
}

/** One version of an item as a browser shows it: what the tests compare. */
export interface Shown {
  itemId: string;
  name: string;
  username: string | undefined;
  password: string | undefined;
  files: string[];
}

/** The editor's own copy of the document it opened on, as the vault's editor makes it (its kept list carried over). */
export function editorCopy(opened: VaultItem): ItemDoc {
  return withKeptList(structuredClone(opened.doc), keptFields(opened.doc));
}

/** [doc] with [field] typed into: off the kept list, so its value is the one the copy holds. */
export function typedInto(doc: ItemDoc, field: KeptField): ItemDoc {
  return withKeptList(doc, keptFields(doc).filter((f) => f !== field));
}

export interface Rig {
  server: GradingServer;
  here: Browser;
  other: Browser;
  /** The server's revision counter now: every revision a test looks at is at or below it. */
  top(): number;
  /** The revision of [itemId] the server holds now. */
  revOf(itemId: string): number;
  /** [doc] added in [here]; the other browser syncs it. Its id. */
  add(doc: ItemDoc): Promise<string>;
  /** The other browser opens its editor on [itemId], changes the copy by [change] and saves ([files]: new files). */
  otherEdits(itemId: string, change: (d: ItemDoc) => ItemDoc, files?: { ref: AttachmentRef; data: Uint8Array }[]): Promise<void>;
  /** Both browsers sync twice, so every copy, mark and clearing put has gone round. */
  settle(): Promise<void>;
  /** Every version of [itemId] the person can see in [store]: the item, then each conflict copy of it. */
  seen(store: VaultStore, itemId: string): Promise<Shown[]>;
  /** The bytes of every file named [name] that a version of [itemId] seen in [store] lists, as the store reads them. */
  filesNamed(store: VaultStore, itemId: string, name: string): Promise<Uint8Array[]>;
  /**
   * After a save over a change made meanwhile, and [settle]: in this browser and then in the other one, the version that
   * holds the other browser's change and the one that holds this browser's edit are both among what the person can see
   * (the item, or a conflict copy of it); one copy at most; and this browser tells the person ([told]).
   */
  expectNeitherLost(itemId: string, theirs: string, isTheirs: (v: Shown) => boolean, mine: string, isMine: (v: Shown) => boolean): Promise<void>;
  /** After a save with no change made meanwhile, and [settle]: in both browsers the item alone, holding [isMine]; nothing told. */
  expectPlainSave(itemId: string, mine: string, isMine: (v: Shown) => boolean): Promise<void>;
}

/** A new file for an editor to add: its entry in the document and its bytes. */
export function newFile(name: string, data: Uint8Array): { ref: AttachmentRef; data: Uint8Array } {
  return { ref: { id: crypto.randomUUID(), name, size: data.length, fileKey: toB64(randomBytes(32)) }, data };
}

export async function twoBrowsers(): Promise<Rig> {
  await initSodium();
  const server = new GradingServer();
  const p = person(ALICE);
  const here = await browser(server, p, []);
  // The same account in another browser: its own storage, the account's personal vault and key.
  const other = await browser(server, p, [], { again: { storage: memoryStorage(), personalVaultId: here.profile.personalVaultId, personalVk: here.profile.personalVk } });
  // The ask before a show is not the subject here: each browser's grace is opened through its real gate, as the base's
  // own two-browser rig does (itemcounter.testkit.ts).
  await openAskGrace(here.store);
  await openAskGrace(other.store);

  const top = () => server.rev;
  const revOf = (itemId: string): number => {
    const row = server.items.get(itemId);
    if (row === undefined) throw new Error("rig: the server holds no such item");
    return row.rev;
  };
  /**
   * [store], checked to hand out now: its ask's grace is open, so a read that finds nothing means the version is not
   * there, never that the ask was closed. It throws otherwise.
   */
  const readable = (store: VaultStore): VaultStore => {
    if (webAskGateOf(store)?.opensNow() !== true) throw new Error("rig: the page's ask is closed; open its grace (openAskGrace) before a read");
    return store;
  };
  const shown = (store: VaultStore, itemId: string): Shown | undefined => {
    const it = readable(store).openItem(itemId);
    if (it === undefined) return undefined;
    return { itemId, name: it.doc.name, username: it.doc.login?.username, password: it.doc.login?.password, files: (it.doc.attachments ?? []).map((a) => a.name) };
  };
  const seen = async (store: VaultStore, itemId: string): Promise<Shown[]> =>
    [itemId, ...(await copiesOf(store, itemId, top()))].map((id) => shown(store, id)).filter((v): v is Shown => v !== undefined);

  const rig: Rig = {
    server,
    here,
    other,
    top,
    revOf,
    async add(doc) {
      await addItem(here.store, doc);
      const id = here.store.list().find((i) => i.doc.name === doc.name)?.itemId;
      expect(id, "rig: the item is added").toBeDefined();
      await other.store.sync();
      expect(other.store.get(id!), "rig: the other browser holds the item").toBeDefined();
      return id!;
    },
    async otherEdits(itemId, change, files = []) {
      const before = revOf(itemId);
      const opened = openEditor(other.store, itemId);
      const copy = change(editorCopy(opened));
      const doc = files.length === 0 ? copy : withKeptList({ ...copy, attachments: [...(copy.attachments ?? []), ...files.map((f) => f.ref)] }, keptFields(copy));
      await saveEdit(other.store, opened, doc, files.map((f) => ({ id: f.ref.id, data: f.data.slice() })));
      expect(revOf(itemId), "rig: the server took the other browser's change").toBeGreaterThan(before);
    },
    async settle() {
      for (let i = 0; i < 2; i++) {
        await here.store.sync();
        await other.store.sync();
      }
    },
    seen,
    async filesNamed(store, itemId, name) {
      const out: Uint8Array[] = [];
      for (const id of [itemId, ...(await copiesOf(store, itemId, top()))]) {
        const it = store.get(id);
        if (it === undefined) continue;
        for (const ref of it.doc.attachments ?? []) if (ref.name === name) out.push(await readable(store).downloadAttachment(it, ref));
      }
      return out;
    },
    async expectNeitherLost(itemId, theirs, isTheirs, mine, isMine) {
      for (const [who, b] of [["this browser", here], ["the other browser", other]] as const) {
        const v = await seen(b.store, itemId);
        expect(v.some(isTheirs), `${who}: ${theirs} is lost (neither the item's nor in a copy it lists): ${JSON.stringify(v)}`).toBe(true);
        expect(v.some(isMine), `${who}: ${mine} is lost (neither the item's nor in a copy it lists): ${JSON.stringify(v)}`).toBe(true);
        expect((await copiesOf(b.store, itemId, top())).length, `${who}: one copy at most: ${JSON.stringify(v)}`).toBeLessThanOrEqual(1);
      }
      expect(await told(here.store, itemId, top()), "this browser tells the person, the way a conflict copy is told").toBe(true);
    },
    async expectPlainSave(itemId, mine, isMine) {
      for (const [who, b] of [["this browser", here], ["the other browser", other]] as const) {
        const v = await seen(b.store, itemId);
        expect(v.length, `${who}: the item alone, no copy: ${JSON.stringify(v)}`).toBe(1);
        expect(isMine(v[0]!), `${who}: the item holds ${mine}: ${JSON.stringify(v)}`).toBe(true);
      }
      expect(await told(here.store, itemId, top()), "nothing is told").toBe(false);
      expect([...server.items.values()].filter((r) => !r.deleted).length, "one item at the server").toBe(1);
    },
  };
  return rig;
}
