// A restore from the trash of an item whose files the server no longer holds. An item deleted on an older server lost
// its file rows at the delete, so a restore that named them would be refused whole (unknown_attachment). The restore
// checks each file the deleted version names before it is sent, as the version restore does: a file the server still
// holds is kept; a file it answers 403 for is left out and counted; any other failure of a check restores nothing and
// sends nothing. Over the real VaultStore against a fake server with the real server's rules for a trashed item's files
// (trashfiles.testkit.ts).
import { beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { fill, TRASH_RESTORE_FILE_LEFT_OUT, trashRestoreLeftOutText } from "../ui/copy";
import { openAskGrace } from "./askanswer.testkit";
import { SessionClosedError } from "./sessionfence";
import { LOCKER, openInBrowser, openRow, saveWithFiles, T_LEASE, T_PASSPORT, type TrashFamily, trashFamily } from "./trashfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

/** The server loses [id]'s file row and its bytes, as an older server's delete removed them. */
function rowGone(f: TrashFamily, id: string): void {
  f.server.attachments.delete(id);
  f.server.bound.delete(id);
}

/** Bob's restore of [itemId] from his trash, as the page does it, with the store's answer. */
async function bobRestores(f: TrashFamily, itemId: string): Promise<{ filesLeftOut: number }> {
  const entry = (await f.bob.store.deletedItems()).find((d) => d.itemId === itemId);
  expect(entry, "the trash lists the item").toBeDefined();
  const whole = f.bob.store.deletedItemDoc(itemId, entry!.vaultId);
  expect(whole, "the deleted item opens whole").not.toBeNull();
  return f.bob.store.restoreDeleted(itemId, entry!.vaultId, whole!);
}

describe("a restore from the trash leaves out the files the server no longer holds", () => {
  it("one file held and one gone: the item comes back with the held file, and one file is counted as left out", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    const [passport, lease] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();
    expect(f.server.items.get(item.itemId)?.deleted, "the item is in the trash").toBe(true);
    rowGone(f, lease!.id);

    const from = f.server.trail.length;
    const answer = await bobRestores(f, item.itemId);
    expect(answer.filesLeftOut, "one file was left out").toBe(1);

    const restore = [...f.server.restores].reverse().find((r) => r.itemId === item.itemId);
    expect(restore?.attachmentIds, "the restore names the held file only").toEqual([passport!.id]);
    const row = f.server.items.get(item.itemId);
    expect(row?.deleted, "the item is live again").toBe(false);
    expect(row!.attachmentIds, "the server's row names the held file only").toEqual([passport!.id]);
    const doc = openRow(f, row!);
    const text = (d: typeof doc) => JSON.stringify([d.type, d.name, d.login ?? null, d.notes ?? null]);
    expect(text(doc), "the item's text is as deleted").toBe(text(item.doc));
    expect(doc.attachments, "the restored item names the held file, its ref as deleted").toEqual([passport]);

    await f.bob.store.sync();
    expect(await openInBrowser(f.bob, item.itemId, passport!.id), "the held file opens byte for byte").toEqual(item.plain.get(T_PASSPORT.name));
    const since = f.server.trail.slice(from);
    expect(since, "the gone file was checked").toContain(`download:${lease!.id}`);
    expect(since.filter((e) => e.startsWith("refused-restore:") || e.endsWith(":rejected")), "nothing the server refused was sent").toEqual([]);
    expect(since.filter((e) => e.startsWith("upload:")), "no file was uploaded again").toEqual([]);
    expect(f.bob.store.notices().map((n) => n.kind), "nothing was refused").not.toContain("write-rejected");
  });

  it("every file gone: the item comes back with no files, and each is counted", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();
    for (const ref of item.doc.attachments!) rowGone(f, ref.id);

    const answer = await bobRestores(f, item.itemId);
    expect(answer.filesLeftOut, "both files were left out").toBe(2);
    const restore = [...f.server.restores].reverse().find((r) => r.itemId === item.itemId);
    expect(restore?.attachmentIds, "the restore names no file").toEqual([]);
    const row = f.server.items.get(item.itemId);
    expect(row?.deleted, "the item is live again").toBe(false);
    expect(openRow(f, row!).attachments ?? [], "the restored item names no file").toEqual([]);
  });

  it("a check that fails other than with 403 restores nothing and sends nothing", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    const [passport] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();

    const held = f.server.attachments;
    const read = Map.prototype.get.bind(held);
    const spy = vi.spyOn(held, "get").mockImplementation((id: string) => {
      if (id === passport!.id) throw new ApiError(500, "internal", "the server failed");
      return read(id);
    });
    const restoresBefore = f.server.restores.length;
    const writesBefore = f.server.writes.length;
    const from = f.server.trail.length;
    try {
      const refused = await bobRestores(f, item.itemId).then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused, "the restore is refused with the check's own failure").toBeInstanceOf(ApiError);
      expect((refused as ApiError).status, "the check's failure, not a refusal of the restore").toBe(500);
    } finally {
      spy.mockRestore();
    }
    expect(f.server.restores.length, "the server took no restore").toBe(restoresBefore);
    expect(f.server.writes.slice(writesBefore).filter((w) => w.startsWith("restore:")), "no restore was sent").toEqual([]);
    expect(f.server.trail.slice(from).filter((e) => e.startsWith("restore:") || e.startsWith("refused-restore:")), "no restore reached the server").toEqual([]);
    expect(f.server.items.get(item.itemId)?.deleted, "the item is still in the trash").toBe(true);
    expect((await f.bob.store.deletedItems()).map((d) => d.itemId), "the trash still lists the item").toContain(item.itemId);
  });

  it("the one file it named gone: the item comes back with no files, and the one-file line is the one said", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_LEASE]);
    const [lease] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();
    rowGone(f, lease!.id);

    const answer = await bobRestores(f, item.itemId);
    expect(answer.filesLeftOut, "the one file was left out").toBe(1);
    const restore = [...f.server.restores].reverse().find((r) => r.itemId === item.itemId);
    expect(restore?.attachmentIds, "the restore names no file").toEqual([]);
    expect(f.server.items.get(item.itemId)?.deleted, "the item is live again").toBe(false);
    expect(trashRestoreLeftOutText(LOCKER.name, 1, answer.filesLeftOut), "the one-file form").toBe(fill(TRASH_RESTORE_FILE_LEFT_OUT, LOCKER.name));
  });

  it("every file still held: the item comes back with all of them, and nothing is counted or said", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();

    const answer = await bobRestores(f, item.itemId);
    expect(answer.filesLeftOut, "no file was left out").toBe(0);
    const restore = [...f.server.restores].reverse().find((r) => r.itemId === item.itemId);
    expect(restore?.attachmentIds, "the restore names both files").toEqual(item.doc.attachments!.map((a) => a.id));
    expect(f.server.items.get(item.itemId)?.deleted, "the item is live again").toBe(false);
    expect(trashRestoreLeftOutText(LOCKER.name, 2, answer.filesLeftOut), "nothing is said").toBeNull();
  });

  it("a check answered 404 restores nothing and sends nothing", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    const [, lease] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();

    const held = f.server.attachments;
    const read = Map.prototype.get.bind(held);
    const spy = vi.spyOn(held, "get").mockImplementation((id: string) => {
      if (id === lease!.id) throw new ApiError(404, "not_found", "no such file");
      return read(id);
    });
    const restoresBefore = f.server.restores.length;
    const from = f.server.trail.length;
    try {
      const refused = await bobRestores(f, item.itemId).then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused, "the restore is refused with the check's own failure").toBeInstanceOf(ApiError);
      expect((refused as ApiError).status, "a 404 is not a file left out").toBe(404);
    } finally {
      spy.mockRestore();
    }
    expect(f.server.restores.length, "the server took no restore").toBe(restoresBefore);
    expect(f.server.trail.slice(from).filter((e) => e.startsWith("restore:") || e.startsWith("refused-restore:")), "no restore reached the server").toEqual([]);
    expect(f.server.items.get(item.itemId)?.deleted, "the item is still in the trash").toBe(true);
  });

  it("a check answered 403 with a code other than no_grant restores nothing and sends nothing", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    const [, lease] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();

    const held = f.server.attachments;
    const read = Map.prototype.get.bind(held);
    const spy = vi.spyOn(held, "get").mockImplementation((id: string) => {
      if (id === lease!.id) throw new ApiError(403, "forbidden", "not allowed");
      return read(id);
    });
    const restoresBefore = f.server.restores.length;
    const from = f.server.trail.length;
    try {
      const refused = await bobRestores(f, item.itemId).then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused, "the restore is refused with the check's own failure").toBeInstanceOf(ApiError);
      expect((refused as ApiError).code, "only no_grant leaves a file out").toBe("forbidden");
    } finally {
      spy.mockRestore();
    }
    expect(f.server.restores.length, "the server took no restore").toBe(restoresBefore);
    expect(f.server.trail.slice(from).filter((e) => e.startsWith("restore:") || e.startsWith("refused-restore:")), "no restore reached the server").toEqual([]);
    expect(f.server.items.get(item.itemId)?.deleted, "the item is still in the trash").toBe(true);
  });

  it("a lock while the files are checked: nothing is sent", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const item = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT, T_LEASE]);
    const [, lease] = item.doc.attachments!;
    await f.bob.store.remove(item.itemId);
    await f.bob.store.sync();

    const held = f.server.attachments;
    const read = Map.prototype.get.bind(held);
    const spy = vi.spyOn(held, "get").mockImplementation((id: string) => {
      if (id === lease!.id) f.bob.store.close(); // the lock comes while the last file is checked
      return read(id);
    });
    const restoresBefore = f.server.restores.length;
    const from = f.server.trail.length;
    try {
      const refused = await bobRestores(f, item.itemId).then(
        () => null,
        (e: unknown) => e,
      );
      expect(refused, "the restore stops at the lock").toBeInstanceOf(SessionClosedError);
    } finally {
      spy.mockRestore();
    }
    expect(f.server.restores.length, "the server took no restore").toBe(restoresBefore);
    expect(f.server.trail.slice(from).filter((e) => e.startsWith("restore:") || e.startsWith("refused-restore:")), "no restore reached the server").toEqual([]);
    expect(f.server.items.get(item.itemId)?.deleted, "the item is still in the trash").toBe(true);
  });
});
