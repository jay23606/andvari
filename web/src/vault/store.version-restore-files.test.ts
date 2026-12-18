// A restore of an archived version over the live item (spec 02 §6, §7; spec 03 §4, §9), over the real VaultStore
// against a fake server that keeps the real server's rules for the files a version names (trashfiles.testkit.ts). The
// server keeps every file a version in the history names, for as long as that version is kept (the newest ten), and
// each of those files is bound to the item itself. So a version restore keeps every file the version named that the
// server still holds; a file the live item still names stays; and nothing is sent that the server must refuse (a file
// it no longer holds, which only a version archived by a build that kept no file list can name). The restore is the
// page's own steps (trashRestoreFilesSeam.ts).
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { openAskGrace } from "./askanswer.testkit";
import type { Browser } from "./fakesyncserver.testkit";
import { restoreVersion } from "./trashRestoreFilesSeam";
import {
  DAY_MS,
  LOCKER,
  openInBrowser,
  openRow,
  plainOnServer,
  saveWithFiles,
  T_LEASE,
  T_PASSPORT,
  T_RECEIPT,
  type TrashFamily,
  trashFamily,
  trashRefFor,
} from "./trashfiles.testkit";

beforeAll(async () => {
  await initSodium();
});

const revOf = (f: TrashFamily, itemId: string): number => f.server.items.get(itemId)!.rev;

/** An item Bob saved three times: first with the passport, then the receipt added, then the receipt removed and the text changed. */
async function history() {
  const f = await trashFamily();
  await openAskGrace(f.bob.store);
  const first = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT]);
  const itemId = first.itemId;
  const passport = first.doc.attachments![0]!;
  const receipt = trashRefFor(T_RECEIPT);
  const second: ItemDoc = { ...LOCKER, notes: "the second save, with the receipt", attachments: [passport, receipt] };
  await f.bob.store.save(itemId, second, [{ id: receipt.id, data: T_RECEIPT.bytes() }], undefined, f.vaultId);
  await f.bob.store.sync();
  const secondRev = revOf(f, itemId);
  const third: ItemDoc = { ...LOCKER, login: { username: "locker-admin", password: "pw-c" }, notes: "the third save, receipt removed", attachments: [passport] };
  await f.bob.store.save(itemId, third, [], undefined, f.vaultId);
  await f.bob.store.sync();
  const thirdRev = revOf(f, itemId);
  expect(f.server.items.get(itemId)!.attachmentIds, "the live item names the passport only").toEqual([passport.id]);
  return { ...f, itemId, passport, receipt, second, secondRev, thirdRev };
}

const PLAIN = new Map([
  [T_PASSPORT.name, T_PASSPORT.bytes()],
  [T_RECEIPT.name, T_RECEIPT.bytes()],
]);

function expectNothingRefused(f: TrashFamily, who: Browser, from: number, why: string): void {
  const since = f.server.trail.slice(from);
  expect(since.filter((e) => e.endsWith(":rejected")), `nothing was sent that the server refused (${why})`).toEqual([]);
  expect(since.filter((e) => e.startsWith("upload:")), `no file was uploaded again (${why})`).toEqual([]);
  expect(who.store.notices().map((n) => n.kind), `nothing was refused (${why})`).not.toContain("write-rejected");
}

describe("a version restore keeps the files the version named", () => {
  it("restoring an archived version keeps every file it named that the server holds, and each opens", async () => {
    const h = await history();
    // Two days pass and the server's sweep runs: the receipt only the second version names is kept (spec 02 §6).
    h.server.clock += 2 * DAY_MS;
    expect(h.server.sweepAsTheServerDoes(), "the receipt is kept while a version in the history names it").not.toContain(h.receipt.id);

    const from = h.server.trail.length;
    await restoreVersion(h.bob, h.itemId, h.vaultId, h.secondRev);
    await h.bob.store.sync();

    const row = h.server.items.get(h.itemId)!;
    const doc = openRow(h, row);
    expect(doc.notes, "the item holds the restored version's text").toBe(h.second.notes);
    expect(doc.login, "the item holds the restored version's login").toEqual(h.second.login);
    expect(row.attachmentIds, "the restored item names every file the version named").toEqual([h.passport.id, h.receipt.id]);
    expect(doc.attachments, "every file ref of the version, as it was").toEqual(h.second.attachments);
    for (const ref of doc.attachments ?? []) {
      expect(h.server.bound.get(ref.id)?.itemId, `${ref.name} is bound to the item`).toBe(h.itemId);
      expect(await openInBrowser(h.bob, h.itemId, ref.id), `${ref.name} opens in the browser`).toEqual(PLAIN.get(ref.name));
    }
    expectNothingRefused(h, h.bob, from, "version restore");

    h.server.clock += 2 * DAY_MS;
    const gone = h.server.sweepAsTheServerDoes();
    for (const ref of doc.attachments ?? []) {
      expect(gone, `${ref.name} outlives the next sweep`).not.toContain(ref.id);
      expect(plainOnServer(h, ref), `${ref.name} still opens`).toEqual(PLAIN.get(ref.name));
    }
  });

  it("the page's version restore does not drop the version's files by the live item's", () => {
    // The page holds the version restore's steps itself today, and they keep only the files the live item names. Read
    // without comments: no restore of an opened version may filter that version's files.
    const src = readFileSync(fileURLToPath(new URL("../ui/Vault.tsx", import.meta.url)), "utf8");
    const code = src
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .split("\n")
      .filter((l) => !l.trim().startsWith("//"))
      .join("\n");
    expect(code, "no set of the live item's file ids to filter a version by").not.toMatch(/\bliveIds\b/);
    let at = code.indexOf("restoreItemVersion(");
    expect(at, "the page restores a version through the store").toBeGreaterThanOrEqual(0);
    while (at >= 0) {
      const after = code.slice(at, at + 600);
      expect(after, "an opened version's files are not filtered").not.toMatch(/attachments\s*\??\s*\.\s*filter\s*\(/);
      at = code.indexOf("restoreItemVersion(", at + 1);
    }
  });
});

describe("guards: green today, and they must stay green", () => {
  it("a file only the live item named stays on the server, named by the version the restore replaced", async () => {
    const f = await trashFamily();
    await openAskGrace(f.bob.store);
    const first = await saveWithFiles(f, f.bob, LOCKER, [T_PASSPORT]);
    const firstRev = revOf(f, first.itemId);
    const passport = first.doc.attachments![0]!;
    const lease: AttachmentRef = trashRefFor(T_LEASE);
    await f.bob.store.save(first.itemId, { ...LOCKER, notes: "the lease added", attachments: [passport, lease] }, [{ id: lease.id, data: T_LEASE.bytes() }], undefined, f.vaultId);
    await f.bob.store.sync();

    const from = f.server.trail.length;
    await restoreVersion(f.bob, first.itemId, f.vaultId, firstRev);
    await f.bob.store.sync();
    const row = f.server.items.get(first.itemId)!;
    expect(openRow(f, row).notes, "the item holds the first version's text").toBe(LOCKER.notes);
    expect(row.attachmentIds, "the restored item names the first version's file").toEqual([passport.id]);
    expectNothingRefused(f, f.bob, from, "the live item's file");

    f.server.clock += 2 * DAY_MS;
    expect(f.server.sweepAsTheServerDoes(), "the lease is kept: the version the restore replaced names it").not.toContain(lease.id);
    expect(plainOnServer(f, lease), "the lease still opens").toEqual(T_LEASE.bytes());
    expect(await openInBrowser(f.bob, first.itemId, passport.id), "the passport opens").toEqual(T_PASSPORT.bytes());
  });

  it("a version naming a file the server no longer holds is never sent for the server to refuse, and keeps every file it holds", async () => {
    const h = await history();
    h.server.forgetVersionFiles(h.itemId, h.secondRev);
    h.server.clock += 2 * DAY_MS;
    expect(h.server.sweepAsTheServerDoes(), "the receipt only that version named, with no file list, went at the sweep").toContain(h.receipt.id);

    const from = h.server.trail.length;
    const failed = await restoreVersion(h.bob, h.itemId, h.vaultId, h.secondRev).then(
      () => null,
      (e: unknown) => e,
    );
    await h.bob.store.sync().catch(() => undefined);
    expectNothingRefused(h, h.bob, from, "a file the server no longer holds");

    const row = h.server.items.get(h.itemId)!;
    if (row.rev === h.thirdRev) {
      expect(failed, "a restore that did not land says so").not.toBeNull();
    } else {
      expect(openRow(h, row).notes, "the item holds the restored version's text").toBe(h.second.notes);
    }
    expect(row.attachmentIds, "the item names every file of the version the server holds, and none it no longer holds").toEqual([h.passport.id]);
    expect(await openInBrowser(h.bob, h.itemId, h.passport.id), "the passport opens").toEqual(T_PASSPORT.bytes());
  });
});

describe("controls: green today; a red control means the rig is wrong, not the product", () => {
  it("restoring a version of an item with no files lands its text", async () => {
    const f = await trashFamily();
    const first = await saveWithFiles(f, f.bob, LOCKER, []);
    const firstRev = revOf(f, first.itemId);
    await f.bob.store.save(first.itemId, { ...LOCKER, notes: "changed later", attachments: [] }, [], undefined, f.vaultId);
    await f.bob.store.sync();
    const from = f.server.trail.length;
    await restoreVersion(f.bob, first.itemId, f.vaultId, firstRev);
    await f.bob.store.sync();
    const row = f.server.items.get(first.itemId)!;
    expect(openRow(f, row).notes, "the item holds the first version's text").toBe(LOCKER.notes);
    expect(row.attachmentIds).toEqual([]);
    expectNothingRefused(f, f.bob, from, "no files");
  });
});
