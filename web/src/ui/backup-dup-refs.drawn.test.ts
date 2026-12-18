// The web vault's backup over items a co-member of a shared vault planted with a modified client, drawn over the real
// store and the fake server: a document naming one file twice (its row lists the file once, as the server keeps a list),
// and a document in a second shared vault naming the first vault's file (its row lists nothing). The file the panel
// writes carries each (item, file) once, carries a file only under the item the server binds it to, passes the restore's
// check, and the done card names the file it left out. Another vault's file is fetched at most once, for its own item.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { AttachmentRef, ItemDoc } from "../api/types";
import { toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { arrangementProblem } from "../export/backupDupRefsSeam";
import { openBackup, type BackupPayload } from "../export/export";
import { openAskGrace } from "../vault/askanswer.testkit";
import { BOB, family, freshDb, listed } from "../vault/fakesyncserver.testkit";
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

const PW = "violet-harbour-quartz-1987-ledger-sunrise";

type Fam = Awaited<ReturnType<typeof family>>;

/** The family of the removal tests, with the plan's bytes and a reference to them that a document can name. */
async function bed(): Promise<Fam & { data: Uint8Array; plan: AttachmentRef }> {
  freshDb();
  const fam = await family(await openVaultCache(BOB));
  const data = utf8("the gate's plan, page 1");
  return { ...fam, data, plan: { id: PLAN_ID, name: "gate-plan.pdf", size: data.length, fileKey: toB64(randomBytes(32)) } };
}

/** Every attachment id bob's device downloads while the test runs. */
function downloadsOf(f: Fam): string[] {
  const wire = wireOf(f.bob) as unknown as Record<string, (...a: unknown[]) => Promise<unknown>>;
  const real = wire.downloadAttachment!.bind(wire);
  const asked: string[] = [];
  wire.downloadAttachment = (...a: unknown[]) => {
    asked.push(a[0] as string);
    return real(...a);
  };
  return asked;
}

/** The backup made from bob's panel with the attached files ticked: the payload, the parts' count, and the done card's text. */
async function backUpWithFiles(screen: DrawnVault): Promise<{ payload: BackupPayload; sections: number; done: string }> {
  await backupPanel(screen, PW);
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
  expect(at).toBeGreaterThanOrEqual(0);
  return { payload: o.payload, sections: o.attachmentSectionCount, done: text.slice(at) };
}

const entriesOf = (p: BackupPayload, fileId: string): string[] => p.attachments.filter((e) => e.attachmentId === fileId).map((e) => e.itemId);

describe("a backup over planted file references", () => {
  it("a document naming one file twice: the file goes in once, and the file passes the restore's check", async () => {
    const f = await bed();
    // The server keeps the file list of a row once per file; the planted document names the file twice.
    f.server.tamper = (r, _since, userId) => (userId === BOB ? { ...r, items: r.items.map((i) => ({ ...i, attachmentIds: [...new Set(i.attachmentIds)] })) } : r);
    const doc: ItemDoc = { ...GATE, attachments: [f.plan, f.plan] };
    await f.alice.store.save(null, doc, [{ id: PLAN_ID, data: f.data }], undefined, f.old);
    await f.bob.store.sync();
    const gate = f.bob.store.list().find((i) => i.doc.name === GATE.name)!;
    await openAskGrace(f.bob.store);
    expect(f.bob.store.openItem(gate.itemId)?.doc.attachments?.length, "the planted document reached bob as written").toBe(2);
    const screen = await drawVault(f.bob);
    const { payload, sections } = await backUpWithFiles(screen);
    expect(entriesOf(payload, PLAN_ID)).toEqual([gate.itemId]);
    expect(arrangementProblem(payload, sections)).toBeNull();
    await screen.unmount();
  }, 120_000);

  it("a document in another shared vault naming this vault's file: written only under its own item, fetched at most once, named", async () => {
    const f = await bed();
    await f.alice.store.save(null, { ...GATE, attachments: [f.plan] }, [{ id: PLAN_ID, data: f.data }], undefined, f.old);
    // A second shared vault of alice's, "Alpha", that bob was added to and said yes to; its planted item names Family's file.
    const alpha = await f.alice.store.createSharedVault("Alpha");
    await f.alice.store.addVaultMember(alpha, BOB, "writer");
    await f.alice.store.save(null, { type: "login", name: "Alpha copy", login: { username: "a", password: "pw-a" }, attachments: [f.plan] }, [], undefined, alpha);
    // The server binds the file to Family's item: the planted row lists no file.
    f.server.tamper = (r, _since, userId) => (userId === BOB ? { ...r, items: r.items.map((i) => (i.vaultId === alpha ? { ...i, attachmentIds: [] } : i)) } : r);
    await f.bob.store.sync();
    const ask = f.bob.shared.pendingAsks().find((a) => a.vaultId === alpha)!;
    expect((await f.bob.shared.answer(ask, true)).kind).toBe("adopted");
    await f.bob.store.sync();
    expect(listed(f.bob.store, alpha)).toBe(true);
    const gate = f.bob.store.list().find((i) => i.doc.name === GATE.name)!;
    const copy = f.bob.store.list().find((i) => i.doc.name === "Alpha copy")!;
    expect(copy.vaultId).toBe(alpha);

    const asked = downloadsOf(f);
    const screen = await drawVault(f.bob);
    const { payload, sections, done } = await backUpWithFiles(screen);
    expect(entriesOf(payload, PLAN_ID)).toEqual([gate.itemId]);
    expect(payload.items.some((i) => i.itemId === copy.itemId), "the planted item itself is in the file").toBe(true);
    expect(asked.filter((id) => id === PLAN_ID).length).toBeLessThanOrEqual(1);
    expect(arrangementProblem(payload, sections)).toBeNull();
    expect(done.includes("gate-plan.pdf"), done.slice(0, 600)).toBe(true);
    await screen.unmount();
  }, 120_000);
});
