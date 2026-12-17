// The world of the backup reseal tests, over the rigs the removal tests already use: `removal.testkit.ts` (alice owns
// "Family" with "bank" and "Garden gate"; bob, a writer of it, has the vault screen drawn over a real store and the fake
// sync server), `fakesyncserver.testkit.ts` and `dom.testkit.ts`. Not a seam: what it names of the product exists today
// and is not what the change moves (the seam file holds that).
//
// Two attached files are always in the world: bob's own "Passport scan" with "passport.pdf" (70,000 bytes, so more
// than one chunk) and alice's "Shed code" in Family with "shed.jpg" (3,000 bytes). Both are random bytes, uploaded
// through the real store's save, so the server holds them sealed under their file keys as it holds any file.
import { expect } from "vitest";
import type { ItemDoc } from "../api/types";
import { decryptAttachment, HEADER_BYTES } from "../crypto/attachments";
import { fromB64, toB64 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { openBackup } from "../export/export";
import { BOB, type Browser, listed } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, settle } from "./dom.testkit";
import { backupPanel, filesWritten, opened, type Opened, removeBob } from "./removal.testkit";
import * as Seam from "./backupreseal.seam.testkit";
import { sealing } from "./backupreseal.hook.testkit";
import { answerExportAsk } from "./exportask.testkit";

/** The backup's passphrase, joined from short words (the same one the removal tests use). */
export const PW = ["violet", "harbour", "quartz", "1987", "ledger", "sunrise"].join("-");

/** One attached file of the world, with what the test knows of it. */
export interface FileRow {
  itemName: string;
  itemId: string;
  vaultId: string;
  attachmentId: string;
  fileName: string;
  /** The file's key as the item names it (base64url). */
  fileKey: string;
  /** The bytes uploaded (a copy kept by the test). */
  plain: Uint8Array;
}

export interface World {
  f: Opened;
  files: FileRow[];
  /** Every shared vault of bob's by name ("Family" and each spare), to its id. */
  vaults: Map<string, string>;
  personal: string;
}

export const allZero = (b: Uint8Array): boolean => b.every((x) => x === 0);

export const sameBytes = (a: Uint8Array, b: Uint8Array): boolean => a.length === b.length && a.every((x, i) => x === b[i]);

/** The SHA-256 of [b], as lower-case hex. */
export async function digestHex(b: Uint8Array): Promise<string> {
  const d = new Uint8Array(await globalThis.crypto.subtle.digest("SHA-256", b.slice()));
  return [...d].map((x) => x.toString(16).padStart(2, "0")).join("");
}

/** The server serves bob's own vault's row (as a real server does), so that the backup lists the own vault. */
async function servePersonalRow(f: Opened): Promise<void> {
  const personal = f.bob.account.personalVaultId!;
  f.server.tamper = (r, _since, userId) =>
    userId === BOB ? { ...r, vaults: [...r.vaults, { vaultId: personal, type: "personal", rev: r.rev, metaBlob: "", createdAt: 0 } as (typeof r.vaults)[number]] } : r;
  await f.screen.bell();
}

/** Another shared vault of alice's, with one item without a file, that bob was added to and said yes to. */
async function anotherShared(f: Opened, name: string): Promise<string> {
  const v = await f.alice.store.createSharedVault(name);
  await f.alice.store.addVaultMember(v, BOB, "writer");
  await f.alice.store.save(null, { type: "login", name: `${name} item`, login: { username: "a", password: "pw-two" } }, [], undefined, v);
  await f.bob.store.sync();
  const ask = f.bob.shared.pendingAsks().find((a) => a.vaultId === v)!;
  expect((await f.bob.shared.answer(ask, true)).kind).toBe("adopted");
  await f.bob.store.sync();
  expect(listed(f.bob.store, v)).toBe(true);
  await f.screen.bell();
  return v;
}

/** [who] saves a new item named [itemName] with one random file of [size] bytes into [vaultId] (the personal vault when undefined). */
async function saveWithFile(f: Opened, who: Browser, vaultId: string | undefined, itemName: string, fileName: string, size: number): Promise<FileRow> {
  const attachmentId = crypto.randomUUID();
  const fileKey = toB64(randomBytes(32));
  const plain = randomBytes(size);
  plain[0] = 0x5a; // never a file of zeros, whatever the random bytes are
  const doc: ItemDoc = {
    type: "login",
    name: itemName,
    login: { username: "bob", password: "pw-one" },
    attachments: [{ id: attachmentId, name: fileName, size, fileKey }],
  };
  await who.store.save(null, doc, [{ id: attachmentId, data: plain.slice() }], undefined, vaultId);
  await who.store.sync();
  await f.bob.store.sync();
  await f.screen.bell();
  const item = f.bob.store.list().find((i) => i.doc.name === itemName);
  expect(item, `${itemName} reached bob's browser`).toBeDefined();
  // Only a file list the server served binds a file to a backup: the world's file must be one the panel fetches.
  expect({ served: item!.listServed, files: item!.attachmentIds }, `${itemName}'s served row`).toEqual({ served: true, files: [attachmentId] });
  return { itemName, itemId: item!.itemId, vaultId: item!.vaultId, attachmentId, fileName, fileKey, plain };
}

/**
 * The world: the Family of `removal.testkit.ts`, bob's own vault served, the two attached files, and one more shared vault
 * per name in [spare] (each with one item without a file; a name also in [withFile] gets a second item, "<name> file
 * item", with "<name>.txt" of 500 bytes). Checks that the server holds each file as uploaded.
 */
export async function world(opts: { spare?: readonly string[]; withFile?: readonly string[] } = {}): Promise<World> {
  const f = await opened();
  await servePersonalRow(f);
  const personal = f.bob.account.personalVaultId!;
  const files: FileRow[] = [];
  files.push(await saveWithFile(f, f.bob, undefined, "Passport scan", "passport.pdf", 70_000));
  files.push(await saveWithFile(f, f.alice, f.old, "Shed code", "shed.jpg", 3_000));
  const vaults = new Map<string, string>([["Family", f.old]]);
  for (const name of opts.spare ?? []) {
    const v = await anotherShared(f, name);
    vaults.set(name, v);
    if (opts.withFile?.includes(name)) files.push(await saveWithFile(f, f.alice, v, `${name} file item`, `${name}.txt`, 500));
  }
  const w: World = { f, files, vaults, personal };
  expect({ passport: files[0]!.vaultId === personal, shed: files[1]!.vaultId === f.old }, "each file's vault").toEqual({ passport: true, shed: true });
  for (const row of files) expect(sameBytes(serverHolds(w, row), row.plain), `the server holds ${row.fileName} as uploaded`).toBe(true);
  return w;
}

/** What the server holds of [row]: its stored body, opened with the file's key. */
export function serverHolds(w: World, row: FileRow): Uint8Array {
  const body = w.f.server.attachments.get(row.attachmentId)?.body;
  if (body === undefined) throw new Error(`the server holds no ${row.fileName}`);
  return decryptAttachment(fromB64(row.fileKey), body.subarray(0, HEADER_BYTES), body.subarray(HEADER_BYTES));
}

/** Opens the backup panel, ticks "attachments" and types the passphrase twice. */
export async function panelWithFiles(w: World): Promise<void> {
  const screen = w.f.screen;
  await backupPanel(screen, PW);
  const withFiles = [...screen.page.querySelectorAll('input[type="checkbox"]')].find((c) => (c.closest("label")?.textContent ?? "").toLowerCase().includes("attachment"));
  expect(withFiles, screen.text().slice(0, 800)).toBeDefined();
  await click(withFiles!);
  expect((withFiles as HTMLInputElement).checked, "attachments ticked").toBe(true);
}

/** Has the panel ended its run, with a backup made or not made? */
export const runEnded = (w: World): boolean => Seam.madeShown(w.f.screen.text()) || Seam.notMadeShown(w.f.screen.text());

/**
 * The longest one wait for a backup run may last in all: a run of the most seals on a busy host keeps completing seals
 * for longer than a settle's usual total, and that is pace, not a fault. Under the longest test's own limit (300 s). The
 * other bound of a settle stays as it is for every wait here: work that completes nothing for its bound still fails.
 */
const RUN_TOTAL_MS = 240_000;

/** Presses "Create encrypted backup" and waits until the panel says the backup was made or not made: the files written. */
export async function backUp(w: World): Promise<Blob[]> {
  return filesWritten(w.f.screen, async () => {
    await click(buttonNamed(w.f.screen.page, "Create encrypted backup"), RUN_TOTAL_MS);
    await answerExportAsk(w.f.screen.page, { totalMs: RUN_TOTAL_MS });
    for (let i = 0; i < 200 && !runEnded(w); i++) await settle(20, RUN_TOTAL_MS);
  });
}

/** As [backUp], for a run a lock ends (the panel is gone): waits until [seals] seals have ended, then lets the run finish. */
export async function backUpLocked(w: World, seals: number): Promise<Blob[]> {
  return filesWritten(w.f.screen, async () => {
    await click(buttonNamed(w.f.screen.page, "Create encrypted backup"), RUN_TOTAL_MS);
    await answerExportAsk(w.f.screen.page, { totalMs: RUN_TOTAL_MS });
    for (let i = 0; i < 200 && sealing.ended < seals; i++) await settle(20, RUN_TOTAL_MS);
    await settle(40, RUN_TOTAL_MS);
  });
}

/** The removal of bob from [vault], carried out by bob's own real sync (what a bell during "Sealing backup" does). */
export const vaultGoes = (w: World, vault: string) => async (): Promise<void> => {
  const id = w.vaults.get(vault);
  if (id === undefined) throw new Error(`no vault ${vault}`);
  await removeBob(w.f.alice, id);
  await w.f.bob.store.sync();
};

/** Alice deletes the item named [itemName], and bob's own real sync carries the deletion in. */
export const itemGoes = (w: World, itemName: string) => async (): Promise<void> => {
  const it = w.f.alice.store.list().find((i) => i.doc.name === itemName);
  if (it === undefined) throw new Error(`alice holds no ${itemName}`);
  await w.f.alice.store.remove(it.itemId);
  await w.f.alice.store.sync();
  await w.f.bob.store.sync();
  expect(w.f.bob.store.get(it.itemId), `${itemName} is gone from bob's browser`).toBeUndefined();
};

/** A lock: the vault screen goes, then the store closes (as ui/App.tsx does). */
export const lockNow = (w: World) => async (): Promise<void> => {
  await w.f.screen.unmount();
  w.f.bob.store.close();
};

/** What a written backup file lists: item names, vault ids, the file names of its file parts (each sorted). */
export async function listedIn(file: Blob): Promise<{ items: string[]; vaults: string[]; files: string[] }> {
  const o = await openBackup(PW, new Uint8Array(await file.arrayBuffer()));
  return {
    items: o.payload.items.map((i) => i.doc.name).sort(),
    vaults: o.payload.vaults.map((v) => v.vaultId).sort(),
    files: o.payload.attachments.map((a) => a.name).sort(),
  };
}

/**
 * Every file part of a written backup against what the server holds: the names of the files in it (sorted), and, for
 * each part whose bytes, length or SHA-256 is not the server's (or whose entry names another size or item), why.
 */
export async function partsAgainstServer(w: World, file: Blob): Promise<{ inFile: string[]; differ: string[] }> {
  const o = await openBackup(PW, new Uint8Array(await file.arrayBuffer()));
  const inFile: string[] = [];
  const differ: string[] = [];
  for (const entry of o.payload.attachments) {
    inFile.push(entry.name);
    const row = w.files.find((r) => r.attachmentId === entry.attachmentId);
    if (row === undefined) {
      differ.push(`${entry.name}: a file the world does not hold`);
      continue;
    }
    const got = o.readAttachment(entry);
    const held = serverHolds(w, row);
    const why: string[] = [];
    if (got.length !== held.length) why.push(`length ${got.length}, the server's ${held.length}`);
    if (entry.size !== held.length) why.push(`size named ${entry.size}, the server's ${held.length}`);
    if ((await digestHex(got)) !== (await digestHex(held))) why.push("SHA-256 not the server's");
    if (!sameBytes(got, held)) why.push("bytes not the server's");
    if (allZero(got)) why.push("only zeros");
    if (entry.itemId !== row.itemId) why.push("under another item");
    if (why.length > 0) differ.push(`${entry.name}: ${why.join(", ")}`);
  }
  return { inFile: inFile.sort(), differ };
}

/** The sorted file names of the rows named. */
export const fileNames = (w: World, ...itemNames: string[]): string[] =>
  w.files.filter((r) => itemNames.includes(r.itemName)).map((r) => r.fileName).sort();
