// The web vault keeps, for each item, only the file list the server served for its row (or the list of this device's own
// save the server took). A co-member plants an item in a second shared vault whose document names the first vault's
// file; the server binds that file to no item of the second vault. Every road that puts an item back from its document
// (a refused edit undone, a queued edit undone after a reload, a refused removal undone, the next unlock reading the
// kept rows) keeps the served list, never one made from the document; so a backup of the second vault alone never binds
// or fetches the file, and names it as not attached.
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { AttachmentRef, ItemDoc, SyncResponse } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { openBackup, type BackupPayload } from "../export/export";
import { openAskGrace } from "../vault/askanswer.testkit";
import { BOB, browser, type Browser, family, freshDb, listed } from "../vault/fakesyncserver.testkit";
import { openVaultCache } from "../vault/idbcache";
import { buttonNamed, click, closePage, settle } from "./dom.testkit";
import { answerExportAsk } from "./exportask.testkit";
import { backupPanel, filesWritten, GATE, PLAN_ID, wireOf } from "./removal.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});
afterEach(() => {
  vi.unstubAllGlobals();
});

const PW = "violet-harbour-quartz-1987-ledger-sunrise";

type Fam = Awaited<ReturnType<typeof family>>;
type Bed = Fam & { plan: AttachmentRef; alpha: string; copyId: string };

/**
 * Alice's "Family" holds the gate with its plan; her second shared vault "Alpha", which bob joined, holds "Alpha copy",
 * whose document names Family's plan. The server binds the plan to no item of Alpha: bob is served Alpha's rows with
 * no file.
 */
async function bed(): Promise<Bed> {
  freshDb();
  const fam = await family(await openVaultCache(BOB));
  const data = utf8("the gate's plan, page 1");
  const plan: AttachmentRef = { id: PLAN_ID, name: "gate-plan.pdf", size: data.length, fileKey: toB64(randomBytes(32)) };
  await fam.alice.store.save(null, { ...GATE, attachments: [plan] }, [{ id: PLAN_ID, data }], undefined, fam.old);
  const alpha = await fam.alice.store.createSharedVault("Alpha");
  await fam.alice.store.addVaultMember(alpha, BOB, "writer");
  await fam.alice.store.save(null, { type: "login", name: "Alpha copy", login: { username: "a", password: "pw-a" }, attachments: [plan] }, [], undefined, alpha);
  const served = (r: SyncResponse, userId: string): SyncResponse =>
    userId === BOB ? { ...r, items: r.items.map((i) => (i.vaultId === alpha ? { ...i, attachmentIds: [] } : i)) } : r;
  fam.server.tamper = (r, _since, userId) => served(r, userId);
  // The server refuses a row of Alpha that names the plan: the plan is not a file of Alpha.
  fam.server.rejectRow = (m) => (m.vaultId === alpha && (m.item?.attachmentIds ?? []).includes(PLAN_ID) ? "unknown_attachment" : null);
  await fam.bob.store.sync();
  const ask = fam.bob.shared.pendingAsks().find((a) => a.vaultId === alpha)!;
  expect((await fam.bob.shared.answer(ask, true)).kind).toBe("adopted");
  await fam.bob.store.sync();
  expect(listed(fam.bob.store, alpha)).toBe(true);
  const copy = fam.bob.store.list().find((i) => i.doc.name === "Alpha copy")!;
  expect(copy.vaultId).toBe(alpha);
  expect(copy.attachmentIds, "the served row lists no file").toEqual([]);
  // From here on bob's pulls are answered as the real server answers a pull from a cursor: only rows changed since it,
  // so a row nobody changed is not served again (this fake serves every row at every pull otherwise).
  fam.server.tamper = (r, since, userId) => {
    const t = served(r, userId);
    return userId === BOB && since > 0 ? { ...t, items: t.items.filter((i) => i.rev > since) } : t;
  };
  return { ...fam, plan, alpha, copyId: copy.itemId };
}

/** Bob's edit of "Alpha copy" (its document still names the plan); the server refuses it. */
async function refusedEdit(f: Bed, who: Browser = f.bob): Promise<void> {
  await openAskGrace(who.store);
  const doc: ItemDoc = { ...who.store.openItem(f.copyId)!.doc, name: "Alpha copy, edited" };
  await expect(who.store.save(f.copyId, doc, [], undefined, f.alpha)).rejects.toThrow("the server refused this write: unknown_attachment");
}

/** Bob's browser opened again over the same kept rows. */
const reload = async (f: Bed, sync = true): Promise<Browser> =>
  browser(f.server, f.bob.person, f.bob.contacts, { cache: await openVaultCache(BOB), again: f.bob.profile, sync });

/** The file list of the item's row kept on this device. */
async function keptList(itemId: string): Promise<readonly string[] | undefined> {
  const rows = await (await openVaultCache(BOB)).envelopes();
  return rows.find((r) => r.itemId === itemId)?.attachmentIds;
}

/** Runs [fn] with bob's sends failing as a request with no answer. */
async function offline(who: Browser, fn: () => Promise<unknown>): Promise<void> {
  const wire = wireOf(who) as unknown as { pushMutations: (...a: unknown[]) => Promise<unknown> };
  const send = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    await fn();
  } finally {
    wire.pushMutations = send;
  }
}

/** Every attachment id [who]'s device downloads while the test runs. */
function downloadsOf(who: Browser): string[] {
  const wire = wireOf(who) as unknown as Record<string, (...a: unknown[]) => Promise<unknown>>;
  const real = wire.downloadAttachment!.bind(wire);
  const asked: string[] = [];
  wire.downloadAttachment = (...a: unknown[]) => {
    asked.push(a[0] as string);
    return real(...a);
  };
  return asked;
}

/** The backup made from the panel with Family left out and the attached files ticked. */
async function backUpAlphaWithFiles(screen: DrawnVault): Promise<{ payload: BackupPayload; done: string }> {
  await backupPanel(screen, PW);
  const family = [...screen.page.querySelectorAll("label")].find((l) => l.textContent?.includes("Family"))?.querySelector("input");
  expect(family, "the Family tick is drawn").toBeTruthy();
  await click(family!);
  const tick = [...screen.page.querySelectorAll("label")].find((l) => l.textContent?.includes("Include attachment files"))?.querySelector("input");
  expect(tick, "the files tick is drawn").toBeTruthy();
  await click(tick!);
  const written = await filesWritten(screen, async () => {
    await click(buttonNamed(screen.page, "Create encrypted backup"));
    await answerExportAsk(screen.page);
    for (let i = 0; i < 120 && !screen.text().includes("Done"); i++) await settle(20);
  });
  expect(written.length, screen.text().slice(0, 800)).toBe(1);
  const o = await openBackup(PW, new Uint8Array(await written[0]!.arrayBuffer()));
  const text = screen.text();
  const at = text.indexOf("Backup saved as");
  expect(at, text.slice(0, 800)).toBeGreaterThanOrEqual(0);
  return { payload: o.payload, done: text.slice(at) };
}

describe("an item keeps only the file list its row was served with", () => {
  it("a refused edit undone, then a reload: a backup of the second vault alone never binds or fetches the file, and names it", async () => {
    const f = await bed();
    await refusedEdit(f);
    const again = await reload(f);
    expect(again.store.get(f.copyId)?.doc.name).toBe("Alpha copy");
    const asked = downloadsOf(again);
    const screen = await drawVault(again);
    const { payload, done } = await backUpAlphaWithFiles(screen);
    expect(payload.items.some((i) => i.itemId === f.copyId), "the planted item itself is in the file").toBe(true);
    expect(payload.attachments.filter((e) => e.attachmentId === PLAN_ID)).toEqual([]);
    expect(asked).not.toContain(PLAN_ID);
    expect(done.includes("gate-plan.pdf"), done.slice(0, 600)).toBe(true);
    await screen.unmount();
  }, 120_000);

  it("a refused edit undone: the item and its kept row keep the served list", async () => {
    const f = await bed();
    await refusedEdit(f);
    expect(f.bob.store.get(f.copyId)?.attachmentIds).toEqual([]);
    expect(await keptList(f.copyId)).toEqual([]);
  }, 60_000);

  it("an edit queued, the page opened again, then refused: the undone item and its kept row keep the served list", async () => {
    vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
    const f = await bed();
    await offline(f.bob, async () => {
      await openAskGrace(f.bob.store);
      await f.bob.store.save(f.copyId, { ...f.bob.store.openItem(f.copyId)!.doc, name: "Alpha copy, edited" }, [], undefined, f.alpha);
    });
    expect(f.bob.store.get(f.copyId)?.doc.name).toBe("Alpha copy, edited");
    const again = await reload(f, false);
    await again.store.sync();
    expect(again.store.get(f.copyId)?.doc.name, "the refused edit is undone").toBe("Alpha copy");
    expect(again.store.get(f.copyId)?.attachmentIds).toEqual([]);
    expect(await keptList(f.copyId)).toEqual([]);
  }, 60_000);

  it("a removal that could not be sent, undone: the item and its kept row keep the served list", async () => {
    const f = await bed();
    await offline(f.bob, async () => {
      await expect(f.bob.store.remove(f.copyId)).rejects.toThrow();
    });
    expect(f.bob.store.get(f.copyId)?.doc.name, "the item is back").toBe("Alpha copy");
    expect(f.bob.store.get(f.copyId)?.attachmentIds).toEqual([]);
    expect(await keptList(f.copyId)).toEqual([]);
  }, 60_000);

  it("the next unlock reads the kept row: after a refused edit, the item still lists no file", async () => {
    const f = await bed();
    await refusedEdit(f);
    const again = await reload(f, false);
    expect(again.store.get(f.copyId)?.doc.name).toBe("Alpha copy");
    expect(again.store.get(f.copyId)?.attachmentIds).toEqual([]);
  }, 60_000);
});
