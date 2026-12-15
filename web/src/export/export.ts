import type { ItemDoc } from "../api/types";
import { adExport } from "../crypto/ad";
import {
  FILE_KEY_BYTES,
  HEADER_BYTES as ATTACHMENT_HEADER_BYTES,
  decryptAttachment,
  encryptAttachment,
  fileKeyOf,
} from "../crypto/attachments";
import { allZero } from "../crypto/keyfloor";
import { fromB64, fromUtf8, toB64, utf8 } from "../crypto/bytes";
import { open as envelopeOpen, seal as envelopeSeal, sealWithNonce } from "../crypto/envelope";
import { hkdfSha256 } from "../crypto/hkdf";
import { KDF_SALT_BYTES, KEY_BYTES, masterKey, type KdfParams } from "../crypto/keys";
import { CryptoError } from "../crypto/sodium";

/**
 * spec 07 — export & backup (the TS twin of core/.../client/Export.kt, the Kotlin
 * REFERENCE that emits spec/test-vectors/export.json). Both impls must write
 * byte-identical CSVs and produce/open byte-identical backup containers — keep the two
 * files in lockstep.
 *
 * Pure and platform-free by design: no clock (exportedAt is caller-supplied), no DOM,
 * no HTTP (attachment plaintext arrives via caller suppliers). The UI drives these
 * entry points with already-decrypted docs and feeds the returned parts to `new Blob`.
 */

// ---------------------------------------------------------------------------
// §1 — CSV export (plaintext, lossy — the migration escape hatch)
// ---------------------------------------------------------------------------

/** Chrome superset: browsers ignore the extra totp column; andvari's importer maps it. */
export const CSV_HEADER = "name,url,username,password,note,totp";

/**
 * spec 07 §1 writer — byte-identical across impls (vector-pinned).
 *
 * [items] must arrive PRE-ORDERED by the caller: vault order, then `updatedAt` order
 * within a vault (ItemDoc carries neither, the caller's wire metadata does). The
 * writer itself only filters to login items and preserves the given order.
 *
 * Rules: UTF-8 (callers encode without BOM), CRLF record terminator (header row
 * included), a field is quoted iff it contains `,` `"` CR or LF with `"` escaped as
 * `""`, CRLF/lone-CR inside values normalized to LF before writing, no trimming, no
 * formula-injection mangling (leading =+-@ verbatim — mangling would corrupt real secrets;
 * the compensating control is [CsvWarnings.formulaRisk] + [CSV_FORMULA_WARNING] in the UI,
 * which is what audit F08 found missing). Rows with empty username AND password are still
 * WRITTEN (only a reimport skips them, spec 06 §1); non-login items (notes AND cards — CSV
 * has no card columns) are skipped (enumerate them via [csvWarnings]).
 */
export function writeCsv(items: ItemDoc[]): string {
  let out = CSV_HEADER + "\r\n";
  for (const doc of items) {
    if (doc.type !== "login") continue;
    const login = doc.login;
    const fields = [
      doc.name,
      login?.uris?.[0] ?? "",
      login?.username ?? "",
      login?.password ?? "",
      doc.notes ?? "",
      login?.totp ?? "",
    ];
    out += fields.map(csvField).join(",") + "\r\n";
  }
  return out;
}

/** What a CSV export drops, BY NAME (spec 07 §1 — the UI must enumerate names, never
 *  counts). Categories are independent: one item may appear in several lists. */
export interface CsvWarnings {
  /** Non-login, non-card (note-type) items — not written at all. */
  noteItems: string[];
  /** Card-type items — not written at all (only a `.andvari` backup carries them);
   *  split out of [noteItems] so the UI can point at the backup path specifically. */
  cardItems: string[];
  /** Items carrying attachments — attachments are not representable in CSV. */
  withAttachments: string[];
  /** Login items with more than one URI — the tail is dropped (only uris[0] exports). */
  extraUris: string[];
  /** Login items with empty username AND password — written, but a reimport skips them. */
  emptyUsernameAndPassword: string[];
  /** Audit F08: login items with ANY written cell (name, url, username, password, note, totp)
   *  that leads with a spreadsheet formula character. The no-mangling rule above is only safe
   *  because the UI says so — this is that warning's input. */
  formulaRisk: string[];
  /** Security review 2026-10, A14 (F6): the same risk, one entry per CELL (row order, then column
   *  order), so the warning can name "Password of “…”" rather than only the item name an attacker
   *  chose. The UI renders these with [formulaCellLabel] and gates Download on them. */
  formulaCells: FormulaCell[];
}

/** The six written CSV columns, by the header's own names (spec 07 §1). */
export type CsvColumn = "name" | "url" | "username" | "password" | "note" | "totp";

/** One cell a spreadsheet would evaluate. `item` is the item's (possibly attacker-chosen) name. */
export interface FormulaCell {
  item: string;
  column: CsvColumn;
}

/** The label each column is named by in the warning — byte-twin of core `ExportCsv.CsvColumn.label`. */
const COLUMN_LABEL: Record<CsvColumn, string> = {
  name: "Name",
  url: "Website",
  username: "Username",
  password: "Password",
  note: "Note",
  totp: "One-time code",
};

/** The line and paragraph separators and the bidi controls (A14 review Wc/N9): a renderer takes the
 *  first two as a line break and the rest as a reordering of what follows them. */
const BIDI_AND_SEPARATORS = new Set([
  0x061c, 0x200e, 0x200f, 0x2028, 0x2029, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2066, 0x2067, 0x2068, 0x2069,
]);

/** C0 (tab and newlines included), DEL, C1, U+2028/U+2029 and the bidi controls as a visible
 *  `\u001B`-style escape — byte-twin of core `TerminalText.escape`, so a label is one line, in its
 *  own order, on every client. */
function escapeControls(s: string): string {
  let out = "";
  for (const ch of s) {
    const c = ch.codePointAt(0)!;
    const control = c < 0x20 || (c >= 0x7f && c <= 0x9f) || BIDI_AND_SEPARATORS.has(c);
    out += control ? "\\u" + c.toString(16).toUpperCase().padStart(4, "0") : ch;
  }
  return out;
}

/** "Password of “GitHub”": OUR field label first, then the item's name in quotes, on one line.
 *  Twin of core `ExportCsv.formulaCellLabel`. */
export function formulaCellLabel(cell: FormulaCell): string {
  return `${COLUMN_LABEL[cell.column]} of \u201C${escapeControls(cell.item)}\u201D`;
}

/** The acknowledgement sentence beside the formula warning — byte-twin of core `ExportCsv.FORMULA_ACK`. */
export const CSV_FORMULA_ACK = "I understand that a spreadsheet would run these cells as formulas";

/** The acknowledgement counts only for the cells it was given for: nothing risky needs none; a
 *  vault re-included after the tick brings new cells and needs a fresh one. Twin of core
 *  `ExportCsv.formulaAckSatisfied`. */
export function formulaAckSatisfied(cells: readonly FormulaCell[], acked: readonly FormulaCell[] | null): boolean {
  if (cells.length === 0) return true;
  if (acked === null || acked.length !== cells.length) return false;
  return cells.every((c, i) => c.item === acked[i]!.item && c.column === acked[i]!.column);
}

/** The CSV Download gate (spec 06 plaintext warning + A14 formula acknowledgement). */
export function csvDownloadAllowed(g: {
  plaintextAck: boolean;
  loginCount: number;
  cells: readonly FormulaCell[];
  formulaAcked: readonly FormulaCell[] | null;
}): boolean {
  return g.plaintextAck && g.loginCount > 0 && formulaAckSatisfied(g.cells, g.formulaAcked);
}

/** F08 — the sentence the UI must render for [CsvWarnings.formulaRisk], byte-twin of core
 *  `ExportCsv.FORMULA_WARNING`. Ends in a colon: the caller appends the names, exactly like
 *  the other five categories. The advice is "not in a spreadsheet at all" rather than "beware
 *  these cells" because the writer deliberately mangles nothing, in ANY column. */
export const CSV_FORMULA_WARNING =
  "These start with a character a spreadsheet reads as a formula — open this file in a text editor, or import it straight into the other password manager, rather than in Excel or Sheets:";

/** Leading characters Excel/Sheets/LibreOffice treat as the start of a formula (OWASP's set:
 *  a tab or CR ahead of one of them is the same vector, so both count on their own). */
const FORMULA_LEAD = "=+-@\t\r";

/** Leading characters a spreadsheet skips before deciding a cell is a formula — a value is
 *  still dangerous behind them, so they don't clear the check. */
const FORMULA_LEAD_SKIP = " \n\uFEFF";

/** True when [value] would be parsed as a formula by a spreadsheet that opens the CSV. */
export function startsWithFormulaChar(value: string): boolean {
  let i = 0;
  while (i < value.length && FORMULA_LEAD_SKIP.includes(value[i]!)) i++;
  return i < value.length && FORMULA_LEAD.includes(value[i]!);
}

export function csvWarnings(items: ItemDoc[]): CsvWarnings {
  const noteItems: string[] = [];
  const cardItems: string[] = [];
  const withAttachments: string[] = [];
  const extraUris: string[] = [];
  const emptyUsernameAndPassword: string[] = [];
  const formulaRisk: string[] = [];
  const formulaCells: FormulaCell[] = [];
  for (const doc of items) {
    // Cards interact with the other lists exactly as notes always have: still eligible
    // for [withAttachments] (that check is type-blind), never for the login-only lists.
    if (doc.type === "card") cardItems.push(doc.name);
    else if (doc.type !== "login") noteItems.push(doc.name);
    if ((doc.attachments?.length ?? 0) > 0) withAttachments.push(doc.name);
    if (doc.type === "login") {
      if ((doc.login?.uris?.length ?? 0) > 1) extraUris.push(doc.name);
      if (!doc.login?.username && !doc.login?.password) emptyUsernameAndPassword.push(doc.name);
      // Login-only because only login rows are WRITTEN: a note's name never reaches the file.
      // EVERY written cell is scanned (security review 2026-10): in a shared vault a co-member
      // authors the password and totp cells too, and a formula there reads the OTHER rows — the
      // exporter's own passwords. The old exemption (a generated password may begin `-` or `@`)
      // made the warning silent on exactly the cell an attacker would pick. Core twin.
      const written: [CsvColumn, string][] = [
        ["name", doc.name],
        ["url", doc.login?.uris?.[0] ?? ""],
        ["username", doc.login?.username ?? ""],
        ["password", doc.login?.password ?? ""],
        ["note", doc.notes ?? ""],
        ["totp", doc.login?.totp ?? ""],
      ];
      const risky = written.filter(([, v]) => startsWithFormulaChar(v));
      if (risky.length > 0) {
        formulaRisk.push(doc.name);
        for (const [column] of risky) formulaCells.push({ item: doc.name, column });
      }
    }
  }
  return { noteItems, cardItems, withAttachments, extraUris, emptyUsernameAndPassword, formulaRisk, formulaCells };
}

function csvField(value: string): string {
  // CR-normalization first (spec 07 §1): CRLF and lone CR → LF inside values, so the
  // spec 06 §4.3 parser round-trips exactly by construction.
  const n = value.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
  return /[",\n\r]/.test(n) ? '"' + n.replace(/"/g, '""') + '"' : n;
}

// ---------------------------------------------------------------------------
// §2 — backup container (`.andvari`) — binary-framed, encrypted
// ---------------------------------------------------------------------------

/** Raised with a stable [code]; AEAD failure is deliberately the combined
 *  `wrong_passphrase_or_corrupt` (indistinguishable by design, spec 07 §2.2). */
export class BackupError extends Error {
  readonly code: string;
  constructor(code: string, message: string = code) {
    super(message);
    this.name = "BackupError";
    this.code = code;
  }
}

export const BACKUP_FORMAT = "andvari-backup";
export const BACKUP_VERSION = 1;
export const MAGIC: Uint8Array = utf8("ANDVBK01");

// §2.2 ceilings/caps — an attacker-supplied file must not OOM the client. There is
// deliberately NO strength floor (a weakened header only breaks that file's own tag);
// the sub-libsodium-minimum guard below rejects params argon2id cannot even run.
/** The whole-file bound of the IN-MEMORY reader only ([openBackup] over a Uint8Array: the vectors and the tests). A
 *  backup read from a Blob ([openBackupSource]) has no whole-file bound: [MAX_ITEMS_PART_BYTES] and
 *  [MAX_FILE_PART_BYTES] bound what is ever held in memory. */
export const MAX_FILE_BYTES = 256 * 1024 * 1024;
export const MAX_HEADER_BYTES = 64 * 1024;
export const MAX_KDF_MEM_BYTES = 256 * 1024 * 1024;
export const MAX_KDF_OPS = 16;
/** Section 0, the items part: parsed as JSON in memory, so bounded before a byte of it is read (`too_large`); a writer
 *  never makes a larger one. Mirrors core `Backup.MAX_ITEMS_PART_BYTES`. */
export const MAX_ITEMS_PART_BYTES = 256 * 1024 * 1024;
/** The shortest file part a writer makes: its 24-byte secretstream header and one 17-byte tag. A shorter part is
 *  `truncated` while framing. Mirrors core `Backup.MIN_FILE_PART_BYTES`. */
export const MIN_FILE_PART_BYTES = 24 + 17;
/** The longest file part: the wire length of 32,759 full chunks (24 + 32,759 x 65,553 bytes, a file of just under
 *  2 GiB). Checked from the part's length before it is read (`too_large`). Mirrors core `Backup.MAX_FILE_PART_BYTES`. */
export const MAX_FILE_PART_BYTES = 2_147_450_751;
/** Audit F34: the §2.2 ladder capped file size, header size and KDF params but never the
 *  SECTION COUNT, and a zero-length section advances the cursor by only its 8 length bytes —
 *  so a file of zeroes framed 33.5 million empty sections into the heap before the first
 *  Argon2 cost gate could apply. Mirrors core `Backup.MAX_SECTIONS`. A container is section 0
 *  plus one per file; with no total on the files, 65,536 holds the largest real backup, and with
 *  [MIN_FILE_PART_BYTES] a crafted file needs about 3 MiB to reach it. The build path refuses to
 *  exceed it rather than writing a file open() would reject. */
export const MAX_SECTIONS = 65_536;
const MIN_KDF_MEM_BYTES = 8 * 1024; // libsodium crypto_pwhash minima,
const MIN_KDF_OPS = 1; //              not a policy floor

/** §2.5: total embedded attachment PLAINTEXT cap — enforced by the producing caller
 *  when planning sections (over-cap attachments are skipped by name). The web panel still
 *  builds its backup in memory, so it keeps this total. */
export const MAX_TOTAL_ATTACHMENT_PLAINTEXT = 64 * 1024 * 1024;

// Error codes — MUST match core Backup.ERR_* exactly (cross-impl contract).
export const ERR_UNKNOWN_FORMAT = "unknown_format";
export const ERR_UNKNOWN_VERSION = "unknown_version";
export const ERR_UNSUPPORTED_KDF = "unsupported_kdf";
export const ERR_TOO_LARGE = "too_large";
export const ERR_TRUNCATED = "truncated";
export const ERR_WRONG_PASSPHRASE_OR_CORRUPT = "wrong_passphrase_or_corrupt";
export const ERR_BAD_PAYLOAD = "bad_payload";

const INFO_EXPORT = utf8("andvari/v1/export");

/**
 * Header kdfParams (spec 07 §2.2). NOTE the key is `opsLimit` — the backup header
 * shape — not spec 01's wire `ops`. Foreign alg/v values decode without throwing so
 * [openBackup] can reject them with `unsupported_kdf` instead of a parse error.
 */
export interface BackupKdfParams {
  v: number;
  alg: string;
  opsLimit: number;
  memBytes: number;
}

/** Plaintext header (spec 07 §2.2). The §2.2 listing IS the canonical key order —
 *  the container vectors pin the exact bytes, so both impls must emit
 *  `format,v,fileId,kdfSalt,kdfParams{v,alg,opsLimit,memBytes}` compactly, in order
 *  (a JSON.stringify of an in-order literal matches — see buildBackupWithPayloadBytes). */
export interface BackupHeader {
  format: string;
  v: number;
  fileId: string;
  kdfSalt: string;
  kdfParams: BackupKdfParams;
}

// --- §2.4 payload model. Mirrors core's BackupPayload; unknown payload-level keys are
// tolerated (dropped) on open, doc-level unknowns are PRESERVED — docs stay the raw
// parsed JSON objects, the same guarantee Account.decryptItem gives (spec 02 §3).

export interface BackupVault {
  vaultId: string;
  type: string;
  name: string;
  role: string;
}

export interface BackupItem {
  itemId: string;
  vaultId: string;
  formatVersion: number;
  /** Informational only (spec 07 §3) — restore mints fresh server revisions/timestamps. */
  updatedAt: number;
  doc: ItemDoc;
}

/** Manifest entry: `fileKey` is a FRESH per-attachment key for THIS file's own section —
 *  the docs' own attachments[] refs keep their original (server-blob) fileKeys verbatim. */
export interface BackupAttachmentEntry {
  section: number;
  attachmentId: string;
  itemId: string;
  name: string;
  size: number;
  fileKey: string;
}

export interface BackupSkippedItem {
  itemId: string;
  vaultId: string;
  formatVersion: number;
}

/** §2.4 skips — the CALLER decides these (undecryptable items, over-cap or fetch-failed
 *  attachments); this module just serializes them so restore can enumerate by name. */
export interface BackupSkipped {
  undecryptable: BackupSkippedItem[];
  attachmentsOverCap: string[];
  attachmentFetchFailed: string[];
}

export interface BackupPayload {
  v: number;
  /** Unix ms, CALLER-supplied (no clock in here) — the only authenticated creation time. */
  exportedAt: number;
  origin: string;
  userId: string;
  identityFingerprint: string;
  vaults: BackupVault[];
  items: BackupItem[];
  attachments: BackupAttachmentEntry[];
  skipped: BackupSkipped;
}

/** One attachment section source. [plaintext] is invoked exactly once, when its
 *  section is written — sections stream one at a time (bounded memory, §2 rationale);
 *  the returned buffer is zeroed after encryption (best-effort). */
export interface AttachmentSection {
  fileKey: Uint8Array;
  plaintext: () => Uint8Array;
}

// ---- build ----

/**
 * Produce a `.andvari` container (spec 07 §2) as an ordered array of byte runs — the
 * UI hands them straight to `new Blob(parts)` (never one giant string, never base64).
 * The passphrase is taken AS TYPED (spec 01 §1 — no normalization; UI warns on
 * non-ASCII and enforces the strength floor). [kdfSalt] must be 16 fresh random bytes
 * and [fileId] a fresh UUIDv4 per export — both caller-minted so this stays
 * deterministic under test. [attachments] must line up 1:1, in order, with
 * `payload.attachments` (manifest section i+1 ↔ attachments[i]; fileKeys FRESH per
 * attachment and equal to the manifest's).
 *
 * MKx, exportKey and the serialized payload buffer are zeroed after sealing
 * (best-effort — the runtime may have copied; passphrase strings are immutable and
 * explicitly out of scope, spec 07 §2.3).
 *
 * [envelopeNonce] is the vector/test hook (fixed section-0 nonce); production callers
 * leave it undefined for a random nonce.
 */
export async function buildBackup(
  passphrase: string,
  fileId: string,
  kdfSalt: Uint8Array,
  kdfParams: KdfParams,
  payload: BackupPayload,
  attachments: AttachmentSection[] = [],
  envelopeNonce?: Uint8Array,
): Promise<Uint8Array[]> {
  if (payload.attachments.length !== attachments.length) {
    throw new Error(
      `manifest lists ${payload.attachments.length} attachments but ${attachments.length} sections were supplied`,
    );
  }
  payload.attachments.forEach((entry, i) => {
    if (entry.section !== i + 1) {
      throw new Error(`manifest section numbers must be 1..N in order (got ${entry.section} at index ${i})`);
    }
    if (entry.fileKey !== toB64(attachments[i]!.fileKey)) {
      throw new Error(`manifest fileKey mismatch for section ${entry.section}`);
    }
  });
  const payloadUtf8 = utf8(JSON.stringify(payload));
  return buildBackupWithPayloadBytes(passphrase, fileId, kdfSalt, kdfParams, payloadUtf8, attachments, envelopeNonce);
}

/**
 * [buildBackup] with pre-serialized payload bytes — the vector path (pinned payloadUtf8
 * → byte-exact container). CONSUMES [payloadUtf8]: the buffer is zeroed after sealing.
 */
export async function buildBackupWithPayloadBytes(
  passphrase: string,
  fileId: string,
  kdfSalt: Uint8Array,
  kdfParams: KdfParams,
  payloadUtf8: Uint8Array,
  attachments: AttachmentSection[] = [],
  envelopeNonce?: Uint8Array,
): Promise<Uint8Array[]> {
  const parts: Uint8Array[] = [];
  await writeContainer(passphrase, fileId, kdfSalt, kdfParams, payloadUtf8, attachments.length, envelopeNonce, (run) => parts.push(run), () => {
    for (const a of attachments) {
      const plain = a.plaintext();
      let enc;
      try {
        enc = encryptAttachment(a.fileKey, plain);
      } finally {
        plain.fill(0);
      }
      parts.push(u64le(enc.header.length + enc.ciphertext.length), enc.header, enc.ciphertext);
    }
  });
  return parts;
}

/** One file's part, sealed once ([sealFilePart]): its [length] in bytes and its bytes as a Blob, which the browser keeps. */
export interface SealedPart {
  length: number;
  blob: Blob;
}

/**
 * Seal one file for its own part under its fresh [fileKey] (spec 07 §2.4): the part's bytes (its secretstream header then
 * its ciphertext, exactly what [buildBackup] writes for an [AttachmentSection]) as a Blob. CONSUMES [plain]: it is
 * zeroed, whatever happens.
 */
export function sealFilePart(fileKey: Uint8Array, plain: Uint8Array): SealedPart {
  let enc;
  try {
    enc = encryptAttachment(fileKey, plain);
  } finally {
    plain.fill(0);
  }
  return { length: enc.header.length + enc.ciphertext.length, blob: new Blob([enc.header as BlobPart, enc.ciphertext as BlobPart]) };
}

/**
 * [buildBackup] over files already sealed ([sealFilePart]): the streaming writer's road, so no file's plaintext is held
 * while the container is made. The runs come back for `new Blob(runs)`; each part is its own Blob, never copied here.
 * [parts] line up 1:1, in order, with `payload.attachments`; a part outside [MIN_FILE_PART_BYTES]..[MAX_FILE_PART_BYTES]
 * is refused, so no writer makes a file its own open refuses.
 */
export async function buildBackupParts(
  passphrase: string,
  fileId: string,
  kdfSalt: Uint8Array,
  kdfParams: KdfParams,
  payload: BackupPayload,
  parts: SealedPart[],
  envelopeNonce?: Uint8Array,
): Promise<BlobPart[]> {
  if (payload.attachments.length !== parts.length) {
    throw new Error(`manifest lists ${payload.attachments.length} attachments but ${parts.length} parts were supplied`);
  }
  payload.attachments.forEach((entry, i) => {
    if (entry.section !== i + 1) throw new Error(`manifest section numbers must be 1..N in order (got ${entry.section} at index ${i})`);
  });
  for (const p of parts) {
    if (!(p.length >= MIN_FILE_PART_BYTES && p.length <= MAX_FILE_PART_BYTES) || p.blob.size !== p.length) {
      throw new Error(`a file part of ${p.length} bytes is one no reader takes`);
    }
  }
  const runs: BlobPart[] = [];
  await writeContainer(passphrase, fileId, kdfSalt, kdfParams, utf8(JSON.stringify(payload)), parts.length, envelopeNonce, (run) => runs.push(run as BlobPart), () => {
    for (const p of parts) runs.push(u64le(p.length) as BlobPart, p.blob);
  });
  return runs;
}

/**
 * The container every build writes: the magic, the header, section 0 sealed from [payloadUtf8] (CONSUMED: zeroed after
 * sealing), then [writeParts] writes the [partCount] file parts. Section 0 above [MAX_ITEMS_PART_BYTES] and more parts
 * than [MAX_SECTIONS] allows are refused before anything is written.
 */
async function writeContainer(
  passphrase: string,
  fileId: string,
  kdfSalt: Uint8Array,
  kdfParams: KdfParams,
  payloadUtf8: Uint8Array,
  partCount: number,
  envelopeNonce: Uint8Array | undefined,
  sink: (run: Uint8Array) => void,
  writeParts: () => void,
): Promise<void> {
  // F34: never write a file our own open() would refuse — section 0 plus one per attachment
  // must fit under the same ceiling the parser enforces.
  if (1 + partCount > MAX_SECTIONS) {
    throw new Error(`a backup may hold at most ${MAX_SECTIONS - 1} attachment sections (got ${partCount})`);
  }
  // The items part is read whole and parsed in memory: never written larger than open takes it (its seal adds under 64
  // bytes, so the plain payload is held a margin below).
  if (payloadUtf8.length > MAX_ITEMS_PART_BYTES - 64) {
    payloadUtf8.fill(0);
    throw new Error(`the items part of a backup may hold at most ${MAX_ITEMS_PART_BYTES - 64} bytes`);
  }
  // Canonical header bytes: compact JSON in the §2.2 key order — JSON.stringify emits
  // string keys in insertion order, so this in-order literal IS the pinned encoding.
  const headerBytes = utf8(
    JSON.stringify({
      format: BACKUP_FORMAT,
      v: BACKUP_VERSION,
      fileId,
      kdfSalt: toB64(kdfSalt),
      kdfParams: { v: kdfParams.v, alg: kdfParams.alg, opsLimit: kdfParams.ops, memBytes: kdfParams.memBytes },
    }),
  );
  sink(MAGIC.slice());
  sink(u32le(headerBytes.length));
  sink(headerBytes);

  const exportKey = await deriveExportKey(passphrase, kdfSalt, kdfParams);
  try {
    const ad = adExport(BACKUP_VERSION, fileId);
    const envelope = envelopeNonce
      ? sealWithNonce(exportKey, envelopeNonce, payloadUtf8, ad)
      : envelopeSeal(exportKey, payloadUtf8, ad);
    payloadUtf8.fill(0);
    sink(u64le(envelope.length));
    sink(envelope);
    writeParts();
  } finally {
    exportKey.fill(0);
  }
}

// ---- open ----

/** An opened container: validated header, authenticated payload, and on-demand
 *  attachment-section decryption (one section in memory at a time). */
export class OpenedBackup {
  constructor(
    readonly header: BackupHeader,
    readonly payload: BackupPayload,
    private readonly file: Uint8Array,
    /** [offset, length] per section, section 0 first. */
    private readonly sections: [number, number][],
  ) {}

  get attachmentSectionCount(): number {
    return this.sections.length - 1;
  }

  /** Decrypt attachment section [section] (1-based, manifest numbering) with the
   *  manifest's fresh [fileKey]. Fails hard (`wrong_passphrase_or_corrupt`) on any
   *  tag failure, truncation, or reorder — spec 02 §6 discipline. */
  readAttachmentSection(section: number, fileKey: Uint8Array): Uint8Array {
    if (!(section >= 1 && section < this.sections.length)) {
      throw new BackupError(ERR_TRUNCATED, `no such attachment section ${section} (file has ${this.attachmentSectionCount})`);
    }
    // Core Export.readAttachmentSection twin: a manifest file key that is no key (all zeros, the wrong length) is a
    // damaged backup, never a lock (the floor's KeysGoneError) and never decrypted.
    if (fileKey.length !== FILE_KEY_BYTES || allZero(fileKey)) {
      throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} has a damaged file key`);
    }
    const [off, len] = this.sections[section]!;
    if (len <= ATTACHMENT_HEADER_BYTES) {
      throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} too short`);
    }
    const header = this.file.subarray(off, off + ATTACHMENT_HEADER_BYTES);
    const ciphertext = this.file.subarray(off + ATTACHMENT_HEADER_BYTES, off + len);
    try {
      return decryptAttachment(fileKey, header, ciphertext);
    } catch (e) {
      if (e instanceof CryptoError) {
        throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} failed to decrypt`);
      }
      throw e;
    }
  }

  /** Convenience over [readAttachmentSection] driven by a §2.4 manifest entry. */
  readAttachment(entry: BackupAttachmentEntry): Uint8Array {
    const fileKey = fileKeyOf(entry.fileKey);
    if (fileKey === null) throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${entry.section} has a damaged file key`);
    try {
      return this.readAttachmentSection(entry.section, fileKey);
    } finally {
      fileKey.fill(0);
    }
  }
}

/**
 * [OpenedBackup] over a backup read part by part ([openBackupSource]): the same checks and errors, each file part read
 * from the source only when it is asked for, one at a time.
 */
export class OpenedBackupSource {
  constructor(
    readonly header: BackupHeader,
    readonly payload: BackupPayload,
    private readonly source: BackupBlobSource,
    /** [offset, length] per section, section 0 first. */
    private readonly sections: [number, number][],
  ) {}

  get attachmentSectionCount(): number {
    return this.sections.length - 1;
  }

  /** [OpenedBackup.readAttachmentSection], the part read from the source. */
  async readAttachmentSection(section: number, fileKey: Uint8Array): Promise<Uint8Array> {
    if (!(section >= 1 && section < this.sections.length)) {
      throw new BackupError(ERR_TRUNCATED, `no such attachment section ${section} (file has ${this.attachmentSectionCount})`);
    }
    if (fileKey.length !== FILE_KEY_BYTES || allZero(fileKey)) {
      throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} has a damaged file key`);
    }
    const [off, len] = this.sections[section]!;
    if (len <= ATTACHMENT_HEADER_BYTES) {
      throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} too short`);
    }
    // Only this part is read; framing bounded its length (MAX_FILE_PART_BYTES).
    const part = await readAt(this.source, off, len);
    try {
      return decryptAttachment(fileKey, part.subarray(0, ATTACHMENT_HEADER_BYTES), part.subarray(ATTACHMENT_HEADER_BYTES));
    } catch (e) {
      if (e instanceof CryptoError) {
        throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${section} failed to decrypt`);
      }
      throw e;
    }
  }

  /** [OpenedBackup.readAttachment], the part read from the source. */
  async readAttachment(entry: BackupAttachmentEntry): Promise<Uint8Array> {
    const fileKey = fileKeyOf(entry.fileKey);
    if (fileKey === null) throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, `attachment section ${entry.section} has a damaged file key`);
    try {
      return await this.readAttachmentSection(entry.section, fileKey);
    } finally {
      fileKey.fill(0);
    }
  }
}

/**
 * Open a container. Enforces the §2.2 validation ladder — every check BEFORE Argon2
 * runs — with distinct error codes (mirrors core Backup.open):
 *
 *  0. total size at most 256 MiB (`too_large`): this in-memory reader only; [openBackupSource] has no whole-file bound
 *  1. magic == ANDVBK01 (`unknown_format`)
 *  2. headerLen ≤ 64 KiB (`too_large`), header parses/shapes as backup JSON
 *     (`unknown_format`), `format` (`unknown_format`), `v` (`unknown_version` — fail
 *     closed, never downgrade-parse)
 *  3. kdfParams v/alg (`unsupported_kdf`), ceilings memBytes ≤ 256 MiB & opsLimit ≤ 16
 *     (`unsupported_kdf`); params below libsodium's own minima are also
 *     `unsupported_kdf` (argon2id cannot run them — not a policy floor)
 *  4. section framing complete, at most [MAX_SECTIONS] of them, section 0 present
 *     (`truncated`); a file part shorter than [MIN_FILE_PART_BYTES] is `truncated`; section 0
 *     over [MAX_ITEMS_PART_BYTES] and a file part over [MAX_FILE_PART_BYTES] are `too_large`,
 *     each from its length alone, before a byte of it is read
 *
 * then derives MKx/exportKey and opens section 0; ANY AEAD failure — wrong passphrase,
 * corruption, or an AD/fileId mismatch — is the single combined
 * `wrong_passphrase_or_corrupt` (indistinguishable by design). Key material and the
 * decrypted payload buffer are zeroed before return (best-effort).
 */
export async function openBackup(passphrase: string, file: Uint8Array): Promise<OpenedBackup> {
  if (file.length > MAX_FILE_BYTES) throw new BackupError(ERR_TOO_LARGE, "file exceeds 256 MiB");
  const o = await openFrom(passphrase, bytesSource(file));
  return new OpenedBackup(o.header, o.payload, file, o.sections);
}

/** Where a backup's bytes are read from, part by part (a Blob the browser keeps, [blobSource]; or bytes held in memory). */
export interface BackupBlobSource {
  readonly size: number;
  /** Exactly [length] bytes from [offset]; rejects when they cannot be read. */
  read(offset: number, length: number): Promise<Uint8Array>;
}

/** A source over [bytes] held in memory (views into them, no copy). */
function bytesSource(bytes: Uint8Array): BackupBlobSource {
  return {
    size: bytes.length,
    read: async (offset, length) => {
      if (offset < 0 || length < 0 || offset + length > bytes.length) throw new RangeError("read past the end of the backup");
      return bytes.subarray(offset, offset + length);
    },
  };
}

/** A source over [blob]: each read is one `slice().arrayBuffer()`, so only what is asked for is held. */
export function blobSource(blob: Blob): BackupBlobSource {
  return {
    size: blob.size,
    read: async (offset, length) => {
      if (offset < 0 || length < 0 || offset + length > blob.size) throw new RangeError("read past the end of the backup");
      return new Uint8Array(await blob.slice(offset, offset + length).arrayBuffer());
    },
  };
}

/**
 * [openBackup] over a backup read part by part ([BackupBlobSource]): the same ladder from step 1, with no whole-file
 * bound. Only the header, the 8 length bytes of each part and section 0 are read here; each file part is read when it
 * is asked for ([OpenedBackupSource.readAttachment]). A read that fails is `truncated`.
 */
export async function openBackupSource(passphrase: string, source: BackupBlobSource): Promise<OpenedBackupSource> {
  const o = await openFrom(passphrase, source);
  return new OpenedBackupSource(o.header, o.payload, source, o.sections);
}

/** [length] bytes of [source] from [offset]; a read that fails is `truncated`. */
async function readAt(source: BackupBlobSource, offset: number, length: number): Promise<Uint8Array> {
  let bytes: Uint8Array;
  try {
    bytes = await source.read(offset, length);
  } catch {
    throw new BackupError(ERR_TRUNCATED, "the file could not be read whole");
  }
  if (bytes.length !== length) throw new BackupError(ERR_TRUNCATED, "the file could not be read whole");
  return bytes;
}

/** The ladder of [openBackup] from step 1 over [source]: the header, the payload, and where each section lies. */
async function openFrom(passphrase: string, source: BackupBlobSource): Promise<{ header: BackupHeader; payload: BackupPayload; sections: [number, number][] }> {
  const size = source.size;
  if (size < MAGIC.length || !bytesEqual(await readAt(source, 0, MAGIC.length), MAGIC)) {
    throw new BackupError(ERR_UNKNOWN_FORMAT, "not an andvari backup (bad magic)");
  }
  if (size < MAGIC.length + 4) throw new BackupError(ERR_TRUNCATED, "file ends inside headerLen");
  const lenBytes = await readAt(source, MAGIC.length, 4);
  const headerLen = new DataView(lenBytes.buffer, lenBytes.byteOffset, 4).getUint32(0, true);
  if (headerLen > MAX_HEADER_BYTES) throw new BackupError(ERR_TOO_LARGE, "headerLen exceeds 64 KiB");
  const headerStart = MAGIC.length + 4;
  if (headerStart + headerLen > size) throw new BackupError(ERR_TRUNCATED, "file ends inside header");
  const headerBytes = await readAt(source, headerStart, headerLen);
  let header: BackupHeader;
  try {
    header = decodeBackupHeader(JSON.parse(fromUtf8(headerBytes)));
  } catch {
    throw new BackupError(ERR_UNKNOWN_FORMAT, "header is not valid backup JSON");
  }
  if (header.format !== BACKUP_FORMAT) throw new BackupError(ERR_UNKNOWN_FORMAT, `unknown format '${header.format}'`);
  if (header.v !== BACKUP_VERSION) throw new BackupError(ERR_UNKNOWN_VERSION, `unknown backup version ${header.v}`);
  const kp = header.kdfParams;
  if (kp.v !== 1 || kp.alg !== "argon2id13") throw new BackupError(ERR_UNSUPPORTED_KDF, `unsupported kdf ${kp.alg} v${kp.v}`);
  if (kp.memBytes > MAX_KDF_MEM_BYTES || kp.opsLimit > MAX_KDF_OPS) {
    throw new BackupError(ERR_UNSUPPORTED_KDF, "kdfParams exceed ceilings");
  }
  if (kp.memBytes < MIN_KDF_MEM_BYTES || kp.opsLimit < MIN_KDF_OPS) {
    throw new BackupError(ERR_UNSUPPORTED_KDF, "kdfParams below libsodium minima");
  }
  let kdfSalt: Uint8Array;
  try {
    kdfSalt = fromB64(header.kdfSalt);
  } catch {
    throw new BackupError(ERR_UNKNOWN_FORMAT, "kdfSalt is not base64url");
  }
  if (kdfSalt.length !== KDF_SALT_BYTES) throw new BackupError(ERR_UNSUPPORTED_KDF, `kdfSalt must be ${KDF_SALT_BYTES} bytes`);

  // Frame every section before any crypto: a tampered/truncated length fails here. Only the 8 length bytes of each
  // section are read; the offsets are kept as they are read. Lengths are u64 LE, read via BigInt so nothing is silently
  // rounded; any length that runs past EOF (incl. bit-63 garbage) is `truncated` before Number() narrowing.
  const sections: [number, number][] = [];
  let off = headerStart + headerLen;
  while (off < size) {
    if (off + 8 > size) throw new BackupError(ERR_TRUNCATED, "file ends inside a section length");
    const lb = await readAt(source, off, 8);
    const len = new DataView(lb.buffer, lb.byteOffset, 8).getBigUint64(0, true);
    if (BigInt(off) + 8n + len > BigInt(size)) throw new BackupError(ERR_TRUNCATED, "section extends past end of file");
    // F34: bound the COUNT too, inside the loop — a zero-length section advances `off` by
    // only 8, so without this a crafted file frames millions of them before section 0 is
    // ever opened.
    if (sections.length >= MAX_SECTIONS) throw new BackupError(ERR_TRUNCATED, `more than ${MAX_SECTIONS} sections`);
    // Each section's own bound, from its length alone, before any byte of it is read.
    if (sections.length === 0) {
      if (len > BigInt(MAX_ITEMS_PART_BYTES)) throw new BackupError(ERR_TOO_LARGE, "its items part is over 256 MiB, larger than andvari writes");
    } else {
      if (len < BigInt(MIN_FILE_PART_BYTES)) throw new BackupError(ERR_TRUNCATED, "a file part is shorter than its header and one tag");
      if (len > BigInt(MAX_FILE_PART_BYTES)) throw new BackupError(ERR_TOO_LARGE, "one attached file in it is larger than andvari writes (about 2 GiB)");
    }
    sections.push([off + 8, Number(len)]);
    off += 8 + Number(len);
  }
  if (sections.length === 0) throw new BackupError(ERR_TRUNCATED, "missing items section");

  const exportKey = await deriveExportKey(passphrase, kdfSalt, {
    v: kp.v,
    alg: kp.alg,
    ops: kp.opsLimit,
    memBytes: kp.memBytes,
  });
  let plain: Uint8Array;
  try {
    // Section 0's length was bounded while framing (MAX_ITEMS_PART_BYTES).
    const [s0off, s0len] = sections[0]!;
    const s0 = await readAt(source, s0off, s0len);
    plain = envelopeOpen(exportKey, s0, adExport(header.v, header.fileId));
  } catch (e) {
    if (e instanceof CryptoError) throw new BackupError(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "wrong passphrase or corrupted file");
    throw e;
  } finally {
    exportKey.fill(0);
  }
  let payload: BackupPayload;
  try {
    payload = decodeBackupPayload(JSON.parse(fromUtf8(plain)));
  } catch {
    throw new BackupError(ERR_BAD_PAYLOAD, "authenticated payload is not valid backup JSON");
  } finally {
    plain.fill(0);
  }
  return { header, payload, sections };
}

// ---- decode helpers (the TS stand-in for kotlinx typed decode) ----

function isObj(x: unknown): x is Record<string, unknown> {
  return typeof x === "object" && x !== null && !Array.isArray(x);
}
function str(x: unknown): string {
  if (typeof x !== "string") throw new Error("expected string");
  return x;
}
function int(x: unknown): number {
  if (typeof x !== "number" || !Number.isInteger(x)) throw new Error("expected integer");
  return x;
}

/** §2.2 header decode: all fields required, correct types, unknown keys tolerated —
 *  exactly what kotlinx gives the Kotlin reference. Throws plain Error; the caller
 *  maps it to `unknown_format`. */
function decodeBackupHeader(x: unknown): BackupHeader {
  if (!isObj(x)) throw new Error("header is not an object");
  const kp = x.kdfParams;
  if (!isObj(kp)) throw new Error("kdfParams is not an object");
  return {
    format: str(x.format),
    v: int(x.v),
    fileId: str(x.fileId),
    kdfSalt: str(x.kdfSalt),
    kdfParams: { v: int(kp.v), alg: str(kp.alg), opsLimit: int(kp.opsLimit), memBytes: int(kp.memBytes) },
  };
}

/**
 * §2.4 payload decode, mirroring core's `Json { ignoreUnknownKeys=true;
 * encodeDefaults=true }` semantics: `exportedAt` required; everything else defaults;
 * unknown payload-level keys tolerated but NOT preserved; each `doc` is kept as the
 * raw parsed object (unknown DOC fields are preserved — spec 02 §3). Exported for the
 * vector test (own-impl payload equality after open).
 */
export function decodeBackupPayload(x: unknown): BackupPayload {
  if (!isObj(x)) throw new Error("payload is not an object");
  const vaults = (x.vaults === undefined ? [] : arr(x.vaults)).map((e): BackupVault => {
    if (!isObj(e)) throw new Error("vault entry is not an object");
    return { vaultId: str(e.vaultId), type: str(e.type), name: str(e.name), role: str(e.role) };
  });
  const items = (x.items === undefined ? [] : arr(x.items)).map((e): BackupItem => {
    if (!isObj(e)) throw new Error("item entry is not an object");
    if (!isObj(e.doc)) throw new Error("item doc is not an object");
    return {
      itemId: str(e.itemId),
      vaultId: str(e.vaultId),
      formatVersion: int(e.formatVersion),
      updatedAt: int(e.updatedAt),
      doc: e.doc as unknown as ItemDoc, // verbatim — unknown doc fields survive (spec 02 §3)
    };
  });
  const attachments = (x.attachments === undefined ? [] : arr(x.attachments)).map((e): BackupAttachmentEntry => {
    if (!isObj(e)) throw new Error("attachment entry is not an object");
    return {
      section: int(e.section),
      attachmentId: str(e.attachmentId),
      itemId: str(e.itemId),
      name: str(e.name),
      size: int(e.size),
      fileKey: str(e.fileKey),
    };
  });
  let skipped: BackupSkipped = { undecryptable: [], attachmentsOverCap: [], attachmentFetchFailed: [] };
  if (x.skipped !== undefined) {
    if (!isObj(x.skipped)) throw new Error("skipped is not an object");
    const s = x.skipped;
    skipped = {
      undecryptable: (s.undecryptable === undefined ? [] : arr(s.undecryptable)).map((e): BackupSkippedItem => {
        if (!isObj(e)) throw new Error("skipped item is not an object");
        return { itemId: str(e.itemId), vaultId: str(e.vaultId), formatVersion: int(e.formatVersion) };
      }),
      attachmentsOverCap: (s.attachmentsOverCap === undefined ? [] : arr(s.attachmentsOverCap)).map(str),
      attachmentFetchFailed: (s.attachmentFetchFailed === undefined ? [] : arr(s.attachmentFetchFailed)).map(str),
    };
  }
  return {
    v: x.v === undefined ? 1 : int(x.v),
    exportedAt: int(x.exportedAt), // the only REQUIRED field (no default in the reference)
    origin: x.origin === undefined ? "" : str(x.origin),
    userId: x.userId === undefined ? "" : str(x.userId),
    identityFingerprint: x.identityFingerprint === undefined ? "" : str(x.identityFingerprint),
    vaults,
    items,
    attachments,
    skipped,
  };
}

function arr(x: unknown): unknown[] {
  if (!Array.isArray(x)) throw new Error("expected array");
  return x;
}

// ---- helpers ----

/** §2.3: MKx = Argon2id(passphrase as typed) → exportKey = HKDF(info="andvari/v1/export"). */
async function deriveExportKey(passphrase: string, kdfSalt: Uint8Array, params: KdfParams): Promise<Uint8Array> {
  const mkx = masterKey(passphrase, kdfSalt, params);
  try {
    return await hkdfSha256(mkx, new Uint8Array(0), INFO_EXPORT, KEY_BYTES);
  } finally {
    mkx.fill(0);
  }
}

function bytesEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

function u32le(v: number): Uint8Array {
  const b = new Uint8Array(4);
  new DataView(b.buffer).setUint32(0, v, true);
  return b;
}

function u64le(v: number): Uint8Array {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setBigUint64(0, BigInt(v), true);
  return b;
}
