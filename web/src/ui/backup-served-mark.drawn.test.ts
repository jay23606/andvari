// A backup binds a file only from a file list that is marked as served: the list the server served for the item's row
// (or the list of this device's own save the server took). A co-member plants an item in a second shared vault whose
// document names the first vault's file; the server binds that file to no item of the second vault. A list that comes
// from anywhere else (an older build's queued edit whose saved snapshot was made from the document, an edit shown
// before the server answered, with no snapshot to undo it) binds no file, until the row is served again.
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
type Bed = Fam & { plan: AttachmentRef; alpha: string; copyId: string; gateId: string };

/**
 * Alice's "Family" holds the gate with its plan; her second shared vault "Alpha", which bob joined, holds "Alpha copy",
 * whose document names Family's plan. The server binds the plan to no item of Alpha: bob is served Alpha's rows with
 * no file, and the gate's row with the plan.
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
  const gate = fam.bob.store.list().find((i) => i.doc.name === GATE.name)!;
  expect(gate.attachmentIds, "the gate's served row lists the plan").toEqual([PLAN_ID]);
  // From here on bob's pulls are answered as the real server answers a pull from a cursor: only rows changed since it,
  // so a row nobody changed is not served again (this fake serves every row at every pull otherwise).
  fam.server.tamper = (r, since, userId) => {
    const t = served(r, userId);
    return userId === BOB && since > 0 ? { ...t, items: t.items.filter((i) => i.rev > since) } : t;
  };
  return { ...fam, plan, alpha, copyId: copy.itemId, gateId: gate.itemId };
}

/** Bob's browser opened again over the same kept rows. */
const reload = async (f: Bed, sync = true): Promise<Browser> =>
  browser(f.server, f.bob.person, f.bob.contacts, { cache: await openVaultCache(BOB), again: f.bob.profile, sync });

/** Runs [fn] with [who]'s sends failing as a request with no answer. */
async function offline<T>(who: Browser, fn: () => Promise<T>): Promise<T> {
  const wire = wireOf(who) as unknown as { pushMutations: (...a: unknown[]) => Promise<unknown> };
  const send = wire.pushMutations;
  wire.pushMutations = () => Promise.reject(new TypeError("offline"));
  try {
    return await fn();
  } finally {
    wire.pushMutations = send;
  }
}

/** Bob's edit of [itemId] in [vaultId] (its document unchanged but for the name), queued while his sends fail. */
async function queuedEdit(f: Bed, itemId: string, vaultId: string): Promise<void> {
  vi.stubGlobal("navigator", { storage: { persisted: async () => true } });
  await offline(f.bob, async () => {
    await openAskGrace(f.bob.store);
    const doc: ItemDoc = { ...f.bob.store.openItem(itemId)!.doc, name: `${f.bob.store.get(itemId)!.doc.name}, edited` };
    await f.bob.store.save(itemId, doc, [], undefined, vaultId);
  });
  vi.unstubAllGlobals();
  expect(f.bob.store.get(itemId)?.doc.name, "the edit is shown, waiting").toMatch(/, edited$/);
}

/**
 * The one queued row of [itemId] written again as another build left it: with [pre] as its saved snapshot's file list,
 * or with no snapshot at all where [pre] is null.
 */
async function rewriteQueuedRow(itemId: string, pre: string[] | null): Promise<void> {
  const cache = await openVaultCache(BOB);
  const m = (await cache.pending()).find((x) => x.itemId === itemId);
  expect(m, "the edit is queued").toBeTruthy();
  const snap = (await cache.queuedPreEdits()).find((r) => r.mutationId === m!.mutationId)?.preEdit;
  expect(snap?.pre, "the queued edit has its snapshot").toBeTruthy();
  expect(await cache.enqueue(m!, pre === null ? undefined : { ...snap!, pre: { ...snap!.pre!, attachmentIds: pre } })).toBe(true);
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

/** The backup made from the panel of a new screen over [who], with the vault named [leftOut] left out and the attached files ticked. */
async function backUpWithFiles(who: Browser, leftOut: string): Promise<{ payload: BackupPayload; done: string }> {
  const screen: DrawnVault = await drawVault(who);
  try {
    await backupPanel(screen, PW);
    const other = [...screen.page.querySelectorAll("label")].find((l) => l.textContent?.includes(leftOut))?.querySelector("input");
    expect(other, `the ${leftOut} tick is drawn`).toBeTruthy();
    await click(other!);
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
  } finally {
    await screen.unmount();
  }
}

/** The item ids the backup writes the plan under. */
const planUnder = (payload: BackupPayload): string[] => payload.attachments.filter((e) => e.attachmentId === PLAN_ID).map((e) => e.itemId);

describe("a backup binds files only from a file list marked as served", () => {
  it("an older build's queued edit whose snapshot lists the document's files, refused after the upgrade, then a reload: the item binds nothing", async () => {
    const f = await bed();
    await queuedEdit(f, f.copyId, f.alpha);
    await rewriteQueuedRow(f.copyId, [PLAN_ID]);
    const upgraded = await reload(f, false);
    await upgraded.store.sync();
    expect(upgraded.store.get(f.copyId)?.doc.name, "the refused edit is undone").toBe("Alpha copy");
    const again = await reload(f);
    expect(again.store.get(f.copyId)?.doc.name).toBe("Alpha copy");
    const asked = downloadsOf(again);
    const { payload, done } = await backUpWithFiles(again, "Family");
    expect(payload.items.some((i) => i.itemId === f.copyId), "the planted item itself is in the file").toBe(true);
    expect(planUnder(payload)).toEqual([]);
    expect(asked).not.toContain(PLAN_ID);
    expect(done.includes("gate-plan.pdf"), done.slice(0, 600)).toBe(true);
  }, 120_000);

  it("an edit shown before the server answered, the page opened again with no snapshot, then refused: the item binds nothing", async () => {
    const f = await bed();
    await queuedEdit(f, f.copyId, f.alpha);
    await rewriteQueuedRow(f.copyId, null);
    const again = await reload(f, false);
    await again.store.sync();
    expect(again.store.get(f.copyId)?.doc.name, "with no snapshot the refused edit stays shown").toBe("Alpha copy, edited");
    const asked = downloadsOf(again);
    const { payload, done } = await backUpWithFiles(again, "Family");
    expect(payload.items.some((i) => i.itemId === f.copyId), "the planted item itself is in the file").toBe(true);
    expect(planUnder(payload)).toEqual([]);
    expect(asked).not.toContain(PLAN_ID);
    expect(done.includes("gate-plan.pdf"), done.slice(0, 600)).toBe(true);
  }, 120_000);

  it("an edit shown before the server answered binds nothing after a reload with no snapshot, and binds the served list once its row is served", async () => {
    const f = await bed();
    await queuedEdit(f, f.gateId, f.old);
    await rewriteQueuedRow(f.gateId, null);
    const again = await reload(f, false);
    const before = await offline(again, () => backUpWithFiles(again, "Alpha"));
    expect(before.payload.items.some((i) => i.itemId === f.gateId), "the gate itself is in the file").toBe(true);
    expect(planUnder(before.payload), "not served yet: no file is bound").toEqual([]);
    await again.store.sync();
    expect(again.store.get(f.gateId)?.attachmentIds, "the row is served again").toEqual([PLAN_ID]);
    const asked = downloadsOf(again);
    const after = await backUpWithFiles(again, "Alpha");
    expect(planUnder(after.payload)).toEqual([f.gateId]);
    expect(asked).toContain(PLAN_ID);
  }, 120_000);

  it("rows served as they are still bind their files, also from the kept rows after a reload", async () => {
    const f = await bed();
    const inSession = await backUpWithFiles(f.bob, "Alpha");
    expect(planUnder(inSession.payload)).toEqual([f.gateId]);
    const again = await reload(f, false);
    const asked = downloadsOf(again);
    const kept = await offline(again, () => backUpWithFiles(again, "Alpha"));
    expect(planUnder(kept.payload)).toEqual([f.gateId]);
    expect(asked).toContain(PLAN_ID);
  }, 120_000);
});
