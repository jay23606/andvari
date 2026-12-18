// A restore from the trash of an item with files (spec 03 §5.1, POST /items/{id}/restore; spec 02 §6, §7), over the
// real VaultStore and the real log layer against a fake server that keeps the real server's rules for a trashed item's
// files (trashfiles.testkit.ts). The server keeps a deleted item's files while it is in the trash (the version kept at
// the delete names them), so a restore that names them binds them again: the restored item names the same files, the
// restore request names them, the server binds them, and each file opens byte for byte through the store's own
// download, also after the server's sweep ran while the item was in the trash. The restore never uploads a file again.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import { FakeSyncServer } from "./fakesyncserver.testkit";
import {
  DAY_MS,
  expectRestoredWithFiles,
  GARAGE,
  LOCKER,
  openInBrowser,
  othersThan,
  plainOnServer,
  reopenBob,
  restoreFromTrash,
  saveWithFiles,
  T_LEASE,
  T_PASSPORT,
  T_RECEIPT,
  trashFamily,
  trashRefFor,
  type TrashedFile,
} from "./trashfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

const FILE_SETS: TrashedFile[][] = [[T_PASSPORT], [T_PASSPORT, T_LEASE]];
const label = (files: TrashedFile[]) => `${files.length} file(s)`;

describe("a restore from the trash keeps the item's files", () => {
  for (const files of FILE_SETS) {
    it(`${label(files)}: deleted then restored, the item names the same files, bound and opening, and nothing else changes`, async () => {
      const f = await trashFamily();
      await openAskGrace(f.bob.store);
      await saveWithFiles(f, f.bob, GARAGE, [T_RECEIPT]);
      const item = await saveWithFiles(f, f.bob, LOCKER, files);
      await f.bob.store.remove(item.itemId);
      await f.bob.store.sync();
      expect(f.server.items.get(item.itemId)?.deleted, "the item is in the trash").toBe(true);
      for (const ref of item.doc.attachments ?? []) expect(f.server.attachments.has(ref.id), `${ref.name} stays on the server while the item is in the trash`).toBe(true);

      const others = othersThan(f, item.itemId);
      const from = f.server.trail.length;
      await restoreFromTrash(f.bob, item.itemId);
      await f.bob.store.sync();
      await expectRestoredWithFiles(f, f.bob, item.itemId, item.doc, item.plain, from, label(files));
      expect(othersThan(f, item.itemId), "nothing else in the vault changed").toEqual(others);
    });

    it(`${label(files)}: the files stay through the server's sweep while the item is in the trash, and the restore after it binds them`, async () => {
      const f = await trashFamily();
      await openAskGrace(f.bob.store);
      const item = await saveWithFiles(f, f.bob, LOCKER, files);
      await f.bob.store.remove(item.itemId);
      await f.bob.store.sync();
      f.server.clock += 2 * DAY_MS;
      const gone = f.server.sweepAsTheServerDoes();
      for (const ref of item.doc.attachments ?? []) expect(gone, `${ref.name} is kept while the item is in the trash`).not.toContain(ref.id);

      const from = f.server.trail.length;
      await restoreFromTrash(f.bob, item.itemId);
      await f.bob.store.sync();
      await expectRestoredWithFiles(f, f.bob, item.itemId, item.doc, item.plain, from, `${label(files)}, after a sweep in the trash`);

      f.server.clock += 2 * DAY_MS;
      const goneAfter = f.server.sweepAsTheServerDoes();
      for (const ref of item.doc.attachments ?? []) {
        expect(goneAfter, `${ref.name} is kept once the item is live again`).not.toContain(ref.id);
        expect(await openInBrowser(f.bob, item.itemId, ref.id), `${ref.name} still opens`).toEqual(item.plain.get(ref.name));
      }
    });

    it(`${label(files)}: a restore after a reload, over the same kept copy, still keeps the files`, async () => {
      const f = await trashFamily();
      await openAskGrace(f.bob.store);
      const item = await saveWithFiles(f, f.bob, LOCKER, files);
      await f.bob.store.remove(item.itemId);
      await f.bob.store.sync();
      const again = await reopenBob(f);
      await openAskGrace(again.store);
      await again.store.sync();

      const from = f.server.trail.length;
      await restoreFromTrash(again, item.itemId);
      await again.store.sync();
      await expectRestoredWithFiles(f, again, item.itemId, item.doc, item.plain, from, `${label(files)}, after a reload`);
    });
  }

  it("a writer restores an item another member gave a file and deleted, and that member opens the file afterwards", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    await openAskGrace(f.alice.store);
    const item = await saveWithFiles(f, f.alice, LOCKER, [T_RECEIPT]);
    await f.bob.store.sync();
    expect(f.bob.store.get(item.itemId), "Bob holds Alice's item").toBeDefined();
    await f.alice.store.remove(item.itemId);
    await f.alice.store.sync();
    await f.bob.store.sync();

    const from = f.server.trail.length;
    await restoreFromTrash(f.bob, item.itemId);
    await f.bob.store.sync();
    await expectRestoredWithFiles(f, f.bob, item.itemId, item.doc, item.plain, from, "a member's file");

    await f.alice.store.sync();
    const ref = item.doc.attachments![0]!;
    expect(await openInBrowser(f.alice, item.itemId, ref.id), "the member who gave the file opens it in her browser").toEqual(T_RECEIPT.bytes());
  });
});

describe("controls: green today; a red control means the rig is wrong, not the product", () => {
  it("an item with no files, deleted then restored, comes back with its text", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, []);
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();
    const others = othersThan(f, item.itemId);
    const from = f.server.trail.length;
    await restoreFromTrash(f.bob, item.itemId);
    await f.bob.store.sync();
    await expectRestoredWithFiles(f, f.bob, item.itemId, item.doc, item.plain, from, "no files");
    expect(othersThan(f, item.itemId), "nothing else in the vault changed").toEqual(others);
  });

  it("an item deleted forever is restorable no more", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT]);
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();
    const entry = (await f.bob.store.deletedItems()).find((d) => d.itemId === item.itemId)!;
    const whole = f.bob.store.deletedItemDoc(item.itemId, entry.vaultId)!;
    await f.bob.store.purgeDeleted(item.itemId, entry.vaultId);

    expect((await f.bob.store.deletedItems()).map((d) => d.itemId), "the trash no longer lists it").not.toContain(item.itemId);
    await expect(f.bob.store.restoreDeleted(item.itemId, entry.vaultId, whole), "a restore of an item deleted forever is refused").rejects.toBeInstanceOf(ApiError);
    expect(f.server.items.has(item.itemId), "the server holds no row of it").toBe(false);
    expect(f.server.restores.filter((r) => r.itemId === item.itemId), "the server took no restore of it").toEqual([]);

    f.server.clock += 2 * DAY_MS;
    const gone = f.server.sweepAsTheServerDoes();
    for (const ref of item.doc.attachments ?? []) expect(gone, `${ref.name} goes at the sweep after a purge`).toContain(ref.id);
  });

  it("the rig refuses a restore naming a file bound to another item (attachment_mismatch) and of a live item, where the plain fake server takes both", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const holder = await saveWithFiles(f, f.alice, GARAGE, [T_PASSPORT]);
    const trashed = await saveWithFiles(f, f.alice, LOCKER, []);
    await f.alice.store.remove(trashed.itemId);
    await f.alice.store.sync();
    const file = holder.doc.attachments![0]!;
    const sealed = f.alice.account.encryptItem(f.vaultId, trashed.itemId, { ...LOCKER, attachments: [file] });
    const body = { formatVersion: sealed.formatVersion, attachmentIds: [file.id], blob: sealed.blob };
    const wire = f.server.wireFor(f.alice.person.userId);

    await expect(wire.restoreItem(trashed.itemId, body)).rejects.toMatchObject({ status: 400, code: "attachment_mismatch" });
    expect(f.server.items.get(trashed.itemId)?.deleted, "the item stays in the trash").toBe(true);
    await expect(wire.restoreItem(holder.itemId, body)).rejects.toMatchObject({ status: 400, code: "item_not_deleted" });

    const lax = new FakeSyncServer();
    lax.personals.set(f.vaultId, f.alice.person.userId);
    lax.items.set(trashed.itemId, { ...f.server.items.get(trashed.itemId)! });
    lax.items.set(holder.itemId, { ...f.server.items.get(holder.itemId)! });
    const laxWire = lax.wireFor(f.alice.person.userId);
    await expect(laxWire.restoreItem(trashed.itemId, body), "the plain fake server takes the mismatched restore").resolves.toBeDefined();
    await expect(laxWire.restoreItem(holder.itemId, body), "and the restore of a live item: the rig is what makes these tests mean something").resolves.toBeDefined();
  });

  it("the rig keeps a trashed item's file through its sweep, and removes an upload nothing names a day after it landed", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.alice, LOCKER, [T_PASSPORT]);
    await f.alice.store.remove(item.itemId);
    await f.alice.store.sync();
    const orphan = trashRefFor(T_LEASE);
    await f.server.wireFor(f.alice.person.userId).uploadAttachment(orphan.id, crypto.randomUUID(), f.vaultId, T_LEASE.bytes());
    f.server.clock += 2 * DAY_MS;
    const gone = f.server.sweepAsTheServerDoes();
    expect(gone, "the trashed item's file is kept").not.toContain(item.doc.attachments![0]!.id);
    expect(gone, "an upload nothing names goes").toContain(orphan.id);
    expect(plainOnServer(f, item.doc.attachments![0]!)).toEqual(T_PASSPORT.bytes());
  });
});
