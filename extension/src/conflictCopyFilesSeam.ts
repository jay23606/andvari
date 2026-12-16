// The names the harness test of a conflict copy of a login with files takes from the extension's worker. Only the
// right-hand side of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this
// file changes without a written security review. An entry never filters, retries, sends or repairs anything: what the
// worker did is its answer.

/** The worker as the harness drives it (testing/bgharness.ts `World.start`). */
export type Worker = { popup: (m: { type: string; [k: string]: unknown }) => Promise<any> };

/** An item's document as the worker keeps it, opened. */
export type KeptDoc = { name?: string; notes?: string; login?: { username?: string; password?: string } };

/**
 * 1. Whether the worker tells the person that a conflict copy has not reached the server and is kept here: the
 * structure the popup reads (a field of a status answer, a notice's kind), never its words. A save failure line, or a
 * notice whose meaning is that a change was dropped, does not count: the copy is not dropped. PLACEHOLDER: nothing says
 * it today.
 */
export async function toldCopyWaits(w: Worker): Promise<boolean> {
  void w;
  return ((await w.popup({ type: "status" })).conflictCopiesWaiting ?? 0) > 0;
}

/**
 * 2. Every version of an item the worker keeps to send again, opened whole, wherever it keeps it (memory or storage).
 * Today: the worker keeps none. PLACEHOLDER.
 */
export async function versionsKept(w: Worker): Promise<KeptDoc[]> {
  void w;
  return ((await (w as any).keptCopyDocs()) ?? []) as KeptDoc[];
}

/**
 * 3. The worker's own sealing and opening of a file body (spec 02 §6: header, then the sealed chunks, under the file's
 * own key), for the test to build the originals and to open the copy's files. Null while the worker has none: a copy
 * that lands with files can then not be proven here, and that test fails. Today: null.
 */
export const fileCodec: null | {
  seal: (plain: Uint8Array, fileKey: Uint8Array) => Uint8Array;
  open: (body: Uint8Array, fileKey: Uint8Array) => Uint8Array | null;
} = await import("./filestream.ts").then((m) => ({ seal: m.sealFileBody, open: m.openFileBody }));
