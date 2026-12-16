/**
 * Conflict-copy materialization — the pure half (spec 03 §5), H20 (2026-09-13 audit).
 *
 * The extension is a PUSHING client and therefore the only party that ever receives the losing
 * version of a conflicted put (`MutationResult.serverItem`, PDD-1). It used to treat status
 * "conflict" as a failure: no local rev update, no copy, and a red line saying the save did not
 * land — while the server HAD applied it. The peer's value then survived only in version history,
 * and web/core's pull-side fallback built the "(conflict)" copy from the WINNER, i.e. a duplicate
 * of the extension's own value. background.ts now lands a conflict as saved and pushes the copy;
 * these two helpers are its chrome-free, vector-pinned half.
 */
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";

/**
 * Deterministic conflict-copy id: UUIDv4-shaped, from the first 16 bytes of
 * sha256("conflict|" + itemId + "|" + rev) with the version/variant nibbles forced. Byte-twin of
 * core ConflictCopy.id / web store.ts conflictCopyId and pinned by spec/test-vectors/conflictcopy.json
 * — concurrent materializers (members, devices, our own retry, the pull-side fallback) converge on
 * ONE id, which the server's idempotent existing-item path absorbs. A divergence here would
 * silently double every conflict copy fleet-wide.
 */
export function conflictCopyId(itemId: string, rev: number): string {
  return uuidFromLabel(`conflict|${itemId}|${rev}`);
}

/** The copy's own id for the source file [srcId] of the copy [copyId]: the web/core twin's label
 *  "conflict-file|<copyId>|<srcId>", so every run of one copy uploads under the same ids. */
export function conflictCopyFileId(copyId: string, srcId: string): string {
  return uuidFromLabel(`conflict-file|${copyId}|${srcId}`);
}

/** The mutation id of the copy's put, the web twin's label "conflict-copy-put|<copyId>": a put sent again after its
 *  answer was lost is answered from the server's journal, so the copy is taken once. */
export function conflictCopyPutId(copyId: string): string {
  return uuidFromLabel(`conflict-copy-put|${copyId}`);
}

/** The id a copy's own value goes under when it is moved aside from the copy id [copyId] (a newer app's value put back
 *  there over the copy's put, stored at [rev]): a label of its own, so it never meets the id a value that put displaced
 *  is kept under (conflictCopyId of the same two), nor that id's put id. */
export function conflictMoveId(copyId: string, rev: number): string {
  return uuidFromLabel(`conflict-move|${copyId}|${rev}`);
}

/** The mutation id of the put that puts a value back under a copy's id, over the copy's put [copyPutId]: the same at
 *  every send, so a put back sent again is answered from the server's journal. */
export function putBackId(copyPutId: string): string {
  return uuidFromLabel(`conflict-put-back|${copyPutId}`);
}

/** The worker's own refusal of a conflict copy that names a file of the version it copies (the server binds each
 *  file to one item), thrown before anything of the copy is sealed or sent. */
export class ConflictCopyNamesSourceFile extends Error {
  constructor() {
    super("a conflict copy never names a file of the version it copies");
    this.name = "ConflictCopyNamesSourceFile";
  }
}

/** Whether a copy of a version naming the files [sourceIds] would name one of them, by its [attachments]. */
export function namesSourceFile(attachments: readonly { id: string }[] | undefined, sourceIds: Iterable<string>): boolean {
  const src = new Set(sourceIds);
  return (attachments ?? []).some((a) => src.has(a.id));
}

/** A UUIDv4-shaped id from the first 16 bytes of sha256([label]), the version and variant nibbles forced. */
function uuidFromLabel(label: string): string {
  const h = sha256(new TextEncoder().encode(label)).slice(0, 16);
  h[6] = (h[6]! & 0x0f) | 0x40; // version nibble 4
  h[8] = (h[8]! & 0x3f) | 0x80; // variant 10
  const hex = bytesToHex(h);
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** The copy's name, spec 03 §5 `"<name> (conflict YYYY-MM-DD)"` — the day the DISPLACED version
 *  was written (its `updatedAt`, ms since epoch, UTC), the web/core twin's exact stamp. */
export function conflictCopyName(name: string, updatedAtMs: number): string {
  const stamp = new Date(updatedAtMs).toISOString().slice(0, 10);
  return `${name} (conflict ${stamp})`;
}
