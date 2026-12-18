// THE SEAM of the backup reseal tests: the ONE file of these tests that names how the backup panel seals a file, where
// it fetches a file's bytes, how many times it seals at most, and the lines that say whether a backup was made.
//
// Every entry exists today. A change that moves one of them (another sealer, another shape of a file's section, another
// fetch point, another most) updates the BODY of that entry here and nothing else, in this file or any other. Each
// entry says what it must MEAN; a change that cannot keep that meaning is a question for a written review, not an edit.
//
// Rules for the mappings below (they are part of the tests): nothing here may copy, compare, check, zero or repair a
// buffer, and nothing here catches. The hooks only pass on what the panel hands over and what the store hands back.
//
// This file imports only types from the export module: the tests mock that module, and the mock's factory loads the
// hook file, which loads this one.
import type { AttachmentRef } from "../api/types";
import type { AttachmentSection } from "../export/export";
import type { ExportYes } from "../export/exportask";
import type { VaultItem, VaultStore } from "../vault/store";

/**
 * The name under which `../export/export` exports the function the backup panel seals every backup with (each seal of
 * the panel's loop calls it once). Today: `buildBackup`.
 */
export const SEALER = "buildBackup";

/**
 * The files' sections among the sealer's arguments: one source per attached file the seal writes, in the order of the
 * manifest the seal writes. Today the sixth argument, an array of `AttachmentSection`.
 */
export function sectionsIn(args: readonly unknown[]): unknown[] {
  const s = args[5];
  return Array.isArray(s) ? s : [];
}

/** The sealer's arguments with [sections] in the place [sectionsIn] reads them from, every other argument as it was. */
export function withSections(args: readonly unknown[], sections: unknown[]): unknown[] {
  const out = [...args];
  out[5] = sections;
  return out;
}

/**
 * One section as the sealer will read it, with the bytes it reads passed through [give]: [give] receives the very buffer
 * the panel hands the sealer for this file (not a copy), and the sealer seals what [give] returns. [give] runs each time
 * the sealer reads the section's bytes. Today the section's `plaintext()`, which the sealer calls once and zeroes after
 * it has encrypted the buffer.
 */
export function handing(section: unknown, give: (bytes: Uint8Array) => Uint8Array): unknown {
  const s = section as AttachmentSection;
  return { ...s, plaintext: () => give(s.plaintext()) };
}

/**
 * Calls [seen] with every buffer of a file's plain bytes the backup panel fetches through [store], the buffer itself as
 * it is handed back to the panel (not a copy), and hands it on unchanged. Returns the undo. Today the panel fetches each
 * file with `store.downloadAttachment(item, ref)`, and only there.
 */
export function watchFetches(store: VaultStore, seen: (bytes: Uint8Array) => void): () => void {
  const real = store.downloadAttachment.bind(store);
  const own = store as unknown as { downloadAttachment: (item: VaultItem, ref: AttachmentRef, leave?: ExportYes) => Promise<Uint8Array> };
  own.downloadAttachment = async (item: VaultItem, ref: AttachmentRef, leave?: ExportYes) => {
    const bytes = await real(item, ref, leave);
    seen(bytes);
    return bytes;
  };
  return () => {
    Reflect.deleteProperty(own, "downloadAttachment");
  };
}

/**
 * The most times the panel seals one backup before it gives up and says that what it can read changed. Today the
 * panel's `MAX_SEALS` (not exported), 3.
 */
export const MOST_SEALS = 3;

/** The panel's text says a backup was made and its file saved (the done card). Today its first words. */
export const madeShown = (text: string): boolean => text.includes("Backup saved as");

/**
 * The panel's text says no backup was made and no file was saved. Today both such lines (a read that changed at every
 * seal, and a backup that failed) end in these words. If the change adds its own line for a file whose check found a
 * wrong file part, that line must say so too, or this entry names it beside these words.
 */
export const notMadeShown = (text: string): boolean => text.includes("no file was saved");
