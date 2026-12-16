/*
 * THE TEST SEAM of the conflict-copy-with-files tests (copywithfiles.harness.test.ts): the ONE file that names what the
 * change adds before it exists.
 *
 * Every entry marked PLACEHOLDER is a guess. Whoever builds the change replaces the RIGHT-HAND SIDE of an entry with
 * one call that keeps what the entry says it MEANS, and changes nothing else, in this file or any other. A real shape
 * that cannot keep that meaning is a question for a written review (old -> new), not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Nothing here decides an outcome: no entry writes, saves, drops, filters, retries or repairs anything. They only
 *   read what the worker holds or answers. The one exception is sendConflictCopy, which IS the put it names, sent once.
 * - The words come from the same call the popup uses to word a notice, never from a literal written here.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 */
import type { CopyRig, Doc } from "./copyfilesrig.ts";
// The module that words the save's result lines; at the base it has no line for this, so it is read as a namespace.
import * as saveoffer from "../saveoffer.ts";
// The module that names conflict copies, read as a namespace like the one above.
import * as conflictcopy from "../conflictcopy.ts";

/** The worker as the harness drives it (testing/bgharness.ts World.start). */
export type Worker = { popup: (m: { type: string; [k: string]: unknown }) => Promise<any> };

/**
 * PLACEHOLDER. Whether the worker tells the person that a conflict copy has not reached the server yet and is kept in
 * this browser, waiting to be sent: the structure the popup reads (a field of the status answer, a notice's kind), never
 * its words. A save-failure line, or a notice whose meaning is that a change was dropped or can never be applied, does
 * not count: the copy is not dropped. Today: nothing says it.
 */
export async function toldCopyWaits(w: Worker): Promise<boolean> {
  void w;
  return ((await w.popup({ type: "status" })).conflictCopiesWaiting ?? 0) > 0;
}

/**
 * PLACEHOLDER. Every version of an item the worker keeps to send again as a conflict copy, opened whole, wherever it
 * keeps it (memory, session storage, local storage, IndexedDB). Today: the worker keeps none.
 */
export async function versionsKept(w: Worker): Promise<Doc[]> {
  void w;
  return ((await (w as any).keptCopyDocs()) ?? []) as Doc[];
}

/**
 * PLACEHOLDER. The line the person is told when a conflict copy of the item named [itemName] was saved without the
 * files named [leftOutNames] (every name known), in the approved wording, as the popup words that notice. The tests
 * match the worker's lines against this, never against a literal. Today: no such line.
 */
export function filesLeftOutLine(itemName: string, leftOutNames: string[]): string | null {
  void saveoffer;
  void itemName;
  void leftOutNames;
  return saveoffer.copyLeftOutLine("save", itemName, leftOutNames);
}

/**
 * PLACEHOLDER. The line the person is told, once, when the worker gives up a conflict copy of the item named [itemName]
 * because the server refused it for good (the approved wording that says the copy could not be saved and that the change
 * is still in the item's history), as the popup words that notice. The tests match the worker's lines against this,
 * never against a literal. Today: no such line.
 */
export function givenUpLine(itemName: string): string | null {
  void itemName;
  return saveoffer.copyNoticeLine({ kind: "save", itemName, fileNames: [], dropped: "reader" });
}

/**
 * PLACEHOLDER. The words of every notice the worker gives the popup now, each turned into its line by the same call the
 * popup uses. Today: nothing is turned into words here.
 */
export async function linesSaid(w: Worker): Promise<string[]> {
  void w;
  return saveoffer.copyNoticeLines((await w.popup({ type: "status" })).copyNotices);
}

/**
 * The put the worker sends a conflict copy through: [doc] as a new item in the rig's vault, a copy of a version that
 * names the files [copyOf]. Sent once, with no retry and nothing repaired; it throws (or rejects with) what the put path
 * throws. Today: the worker's only copy put, the conflict road itself (the rig's copyThroughTheRoad), which puts a copy
 * of the displaced version naming its files exactly as that version names them, and knows nothing of [copyOf].
 */
export async function sendConflictCopy(rig: CopyRig, doc: Doc, copyOf: string[]): Promise<void> {
  void copyOf;
  await (rig.w as any).sendConflictCopy(rig.vaultId, doc, copyOf);
}

/**
 * PLACEHOLDER. Whether [e] is the put path's own refusal of a conflict copy that names a file of the version it copies
 * (one of copyOf), raised before anything of the copy is sealed or sent. Today: no such refusal.
 */
export function isCopyGuardRefusal(e: unknown): boolean {
  void e;
  return e instanceof Error && e.name === "ConflictCopyNamesSourceFile";
}

/**
 * The id under which the worker, and every other client of the account, writes the conflict copy of the version that a
 * put of the item [itemId] displaced, the server having applied that put at revision [rev]. Every writer takes this one
 * id, so a race between them meets under it. Today: conflictCopyId of conflictcopy.ts, which the worker's copy takes.
 */
export function copyIdOf(itemId: string, rev: number): string {
  return conflictcopy.conflictCopyId(itemId, rev);
}
