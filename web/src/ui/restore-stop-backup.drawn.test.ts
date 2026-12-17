// The backup panel of a browser whose copy stopped after a jump of the server's counter (vault/restorestop.ts): a backup file can be made from it, holding its items and not their attached files, which would
// have to be fetched from the server the copy asks nothing of. Over the real store and its real IndexedDB copy, drawn
// by React into a happy-dom page. A server that serves another page is out of reach of every case here.
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { openBackup } from "../export/export";
import { ALICE, type Browser, FakeSyncServer, freshDb } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage, settle, type } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { filesWritten } from "./removal.testkit";
import { aliceAfterBackup, drawAsApp, markFromAnotherTab, RESTORE_JUMP, stoppedByMarks, webStorage } from "./restorestop.testkit";
import type { DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  freshDb();
  vi.stubGlobal("localStorage", webStorage());
});
afterEach(() => {
  vi.unstubAllGlobals();
});
afterAll(async () => {
  await closePage();
});

const PW = "violet-harbour-quartz-1987-ledger-sunrise";

/**
 * A fake server that counts the attached files asked of it, and serves each person's own vault's row as a real server
 * does (so that a backup lists the own vault).
 */
class CountingFilesServer extends FakeSyncServer {
  downloads = 0;
  constructor() {
    super();
    this.tamper = (r, _since, userId) => {
      const own = [...this.personals].filter(([, u]) => u === userId).map(([vaultId]) => ({ vaultId, type: "personal", rev: r.rev, metaBlob: "", createdAt: 0 }) as (typeof r.vaults)[number]);
      return { ...r, vaults: [...r.vaults.filter((v) => !own.some((o) => o.vaultId === v.vaultId)), ...own] };
    };
  }
  override wireFor(userId: string) {
    const wire = super.wireFor(userId);
    const download = wire.downloadAttachment.bind(wire);
    wire.downloadAttachment = async (id: string) => {
      this.downloads++;
      return download(id);
    };
    return wire;
  }
}

/** Saves an item with one attached file into [who]'s own vault. */
async function saveWithFile(who: Browser, name: string): Promise<void> {
  const file = { id: crypto.randomUUID(), data: utf8(`the file of ${name}`) };
  const doc: ItemDoc = { type: "note", name, notes: "with a file", attachments: [{ id: file.id, name: `${name}.pdf`, size: file.data.length, fileKey: toB64(randomBytes(32)) }] };
  await who.store.save(null, doc, [file]);
}

/** The panel's option of attached files ([] when it is not offered). */
const fileOption = (screen: DrawnVault): HTMLInputElement[] =>
  [...screen.page.querySelectorAll("label.check")].filter((l) => (l.textContent ?? "").startsWith("Include attachment files")).map((l) => l.querySelector("input") as HTMLInputElement);

async function openBackupPanel(screen: DrawnVault): Promise<void> {
  await click([...screen.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Export")!);
  await click(buttonNamed(screen.page, "Back up vault…"));
  await settle(20);
  const inputs = [...screen.page.querySelectorAll('input[type="password"]')] as HTMLInputElement[];
  await type(inputs[0]!, PW);
  await type(inputs[1]!, PW);
}

/**
 * Whether [text] was drawn on [screen]'s page at any moment while [during] ran: every node React added is looked at as
 * it was added, so a line drawn and taken away again between two looks is seen too.
 */
async function everDrawn(screen: DrawnVault, text: string, during: () => Promise<void>): Promise<boolean> {
  const win = screen.page.ownerDocument.defaultView as unknown as Window & typeof globalThis;
  let seen = false;
  const look = (records: MutationRecord[]) => {
    for (const r of records) {
      for (const n of r.addedNodes) if ((n.textContent ?? "").includes(text)) seen = true;
      if (r.type === "characterData" && (r.target.textContent ?? "").includes(text)) seen = true;
    }
  };
  const observer = new win.MutationObserver(look);
  observer.observe(screen.page, { childList: true, subtree: true, characterData: true });
  try {
    await during();
  } finally {
    look(observer.takeRecords());
    observer.disconnect();
  }
  return seen || screen.text().includes(text);
}

/** Opens the backup panel from the vault's Export menu, and says whether its sync line was drawn on the way. */
async function syncLineOnOpening(screen: DrawnVault): Promise<boolean> {
  await click([...screen.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Export")!);
  const seen = await everDrawn(screen, SYNCING, async () => {
    await click(buttonNamed(screen.page, "Back up vault…"));
    await settle(20);
  });
  expect(screen.text()).toContain("Create encrypted backup");
  return seen;
}

const SYNCING = "Syncing your vault…";

async function backUp(screen: DrawnVault): Promise<Blob[]> {
  return filesWritten(screen, async () => {
    await click(buttonNamed(screen.page, "Create encrypted backup"));
    await answerExportAsk(screen.page);
    for (let i = 0; i < 120 && !screen.text().includes("Done"); i++) await settle(20);
  });
}

describe("the backup panel of a stopped copy", () => {
  it("offers no attached files (the same panel before the stop offers them)", async () => {
    const server = new CountingFilesServer();
    const { alice } = await aliceAfterBackup(server);
    await saveWithFile(alice, "plan");
    await alice.store.sync();
    const before = await drawAsApp(alice);
    await openBackupPanel(before);
    expect(fileOption(before).length).toBe(1);
    await before.unmount();

    const stopped = await stoppedByMarks(server, alice);
    expect(stopped.store.readOnlyCopyReason()).toBe("restored");
    const screen = await drawAsApp(stopped);
    await openBackupPanel(screen);
    expect(fileOption(screen)).toEqual([]);
    expect(screen.text()).toContain("Create encrypted backup");
  }, 120_000);

  it("after the stop's own course: the file holds the item saved after the server's backup was taken, and the server is asked nothing", async () => {
    const server = new CountingFilesServer();
    const { alice, backup } = await aliceAfterBackup(server);
    await saveWithFile(alice, "plan");
    await alice.store.sync();
    server.restoreTo(backup, RESTORE_JUMP);
    await alice.store.sync().catch(() => {});
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    const asked = { syncs: server.syncs, writes: server.writes.length };
    const screen = await drawAsApp(alice);
    await openBackupPanel(screen);
    expect(fileOption(screen)).toEqual([]);
    const written = await backUp(screen);
    expect(written.length, screen.text().slice(0, 400)).toBe(1);
    const o = await openBackup(PW, new Uint8Array(await written[0]!.arrayBuffer()));
    expect(o.payload.items.map((i: { doc: ItemDoc }) => i.doc.name).sort()).toEqual(["one", "plan", "three", "two"]);
    expect(o.payload.attachments).toEqual([]);
    expect({ syncs: server.syncs, writes: server.writes.length, downloads: server.downloads }).toEqual({ ...asked, downloads: 0 });
  }, 120_000);

  it("the option ticked before the stop (another tab's), then the backup: no file is fetched and none is said to have failed", async () => {
    const server = new CountingFilesServer();
    const { alice, cursor } = await aliceAfterBackup(server);
    await saveWithFile(alice, "plan");
    await alice.store.sync();
    const screen = await drawAsApp(alice);
    await openBackupPanel(screen);
    const [option] = fileOption(screen);
    await click(option!);
    expect(option!.checked).toBe(true);
    await markFromAnotherTab(screen.page, ALICE, cursor);
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    expect(fileOption(screen)).toEqual([]);
    const written = await backUp(screen);
    expect(written.length, screen.text().slice(0, 400)).toBe(1);
    const o = await openBackup(PW, new Uint8Array(await written[0]!.arrayBuffer()));
    expect(o.payload.items.map((i: { doc: ItemDoc }) => i.doc.name)).toContain("plan");
    expect({ attachments: o.payload.attachments, failed: o.payload.skipped.attachmentFetchFailed }).toEqual({ attachments: [], failed: [] });
    expect(server.downloads).toBe(0);
  }, 120_000);

  it("never draws its sync line, which would say a sync is made (the same panel before the stop draws it while it syncs)", async () => {
    const server = new CountingFilesServer();
    const { alice } = await aliceAfterBackup(server);
    const before = await drawAsApp(alice);
    expect(await syncLineOnOpening(before), "the panel before the stop").toBe(true);
    await before.unmount();

    const stopped = await stoppedByMarks(server, alice);
    expect(stopped.store.readOnlyCopyReason()).toBe("restored");
    const syncs = server.syncs;
    const screen = await drawAsApp(stopped);
    expect(await syncLineOnOpening(screen)).toBe(false);
    expect(server.syncs).toBe(syncs);
  }, 120_000);

  it("after the stop's own course: the panel never draws its sync line", async () => {
    const server = new CountingFilesServer();
    const { alice, backup } = await aliceAfterBackup(server);
    server.restoreTo(backup, RESTORE_JUMP);
    await alice.store.sync().catch(() => {});
    expect(alice.store.readOnlyCopyReason()).toBe("restored");
    const syncs = server.syncs;
    const screen = await drawAsApp(alice);
    expect(await syncLineOnOpening(screen)).toBe(false);
    expect(server.syncs).toBe(syncs);
  }, 120_000);
});
