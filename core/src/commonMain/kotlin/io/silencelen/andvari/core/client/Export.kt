package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Hkdf
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.Keys
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * spec 07 — export & backup (the Kotlin REFERENCE implementation; tools/vector-gen emits
 * export.json from this code and the web TS twin must produce/open identically).
 *
 * Pure and platform-free by design: no clock (exportedAt is caller-supplied), no IO
 * (output goes to a caller sink), no HTTP (attachment plaintext arrives via caller
 * suppliers), no AndvariApi/SyncEngine coupling — every client plus tools/backup-cli
 * drives these entry points with already-decrypted docs.
 */

// ---------------------------------------------------------------------------
// §1 — CSV export (plaintext, lossy — the migration escape hatch)
// ---------------------------------------------------------------------------

object ExportCsv {
    /** Chrome superset: browsers ignore the extra totp column; andvari's importer maps it. */
    const val HEADER = "name,url,username,password,note,totp"

    /**
     * spec 07 §1 writer — byte-identical across impls (vector-pinned).
     *
     * [items] must arrive PRE-ORDERED by the caller: vault order, then `updatedAt` order
     * within a vault (ItemDoc carries neither, the caller's wire metadata does). The
     * writer itself only filters to login items and preserves the given order, so output
     * is deterministic for a given input list.
     *
     * Rules: UTF-8 (callers encode without BOM), CRLF record terminator (header row
     * included), a field is quoted iff it contains `,` `"` CR or LF with `"` escaped as
     * `""`, CRLF/lone-CR inside values normalized to LF before writing, no trimming, no
     * formula-injection mangling (leading =+-@ verbatim — mangling would corrupt real
     * secrets; the compensating control is [Warnings.formulaRisk] + [FORMULA_WARNING] in the
     * UI, which is what audit F08 found missing). Rows with empty username AND password are
     * still WRITTEN (only a reimport skips them, spec 06 §1); non-login items (notes AND
     * cards — CSV has no card columns) are skipped (enumerate them via [warnings]).
     */
    fun write(items: List<ItemDoc>): String {
        val sb = StringBuilder()
        sb.append(HEADER).append("\r\n")
        for (doc in items) {
            if (doc.type != "login") continue
            val login = doc.login
            val fields = listOf(
                doc.name,
                login?.uris?.firstOrNull() ?: "",
                login?.username ?: "",
                login?.password ?: "",
                doc.notes ?: "",
                login?.totp ?: "",
            )
            fields.joinTo(sb, ",") { field(it) }
            sb.append("\r\n")
        }
        return sb.toString()
    }

    /** What a CSV export drops, BY NAME (spec 07 §1 — the UI must enumerate names, never
     *  counts). Categories are independent: one item may appear in several lists. */
    data class Warnings(
        /** Non-login, non-card (note-type) items — not written at all. */
        val noteItems: List<String>,
        /** Card-type items — not written at all (only a `.andvari` backup carries them);
         *  split out of [noteItems] so the UI can point at the backup path specifically. */
        val cardItems: List<String>,
        /** Items carrying attachments — attachments are not representable in CSV. */
        val withAttachments: List<String>,
        /** Login items with more than one URI — the tail is dropped (only uris[0] exports). */
        val extraUris: List<String>,
        /** Login items with empty username AND password — written, but a reimport skips them. */
        val emptyUsernameAndPassword: List<String>,
        /** Audit F08: login items with ANY written cell (name, url, username, password, note,
         *  totp) that leads with a spreadsheet formula character. The no-mangling rule above is
         *  only safe because the UI says so — this is that warning's input. */
        val formulaRisk: List<String>,
        /** Security review 2026-10, A14 (F6): the same risk, one entry per CELL (row order, then
         *  column order), so the warning names "Password of “…”" rather than only the item name an
         *  attacker chose. The UIs render these with [formulaCellLabel] and gate the write on
         *  [formulaAckSatisfied]. */
        val formulaCells: List<FormulaCell> = emptyList(),
    )

    /** The six written CSV columns and the label the warning names each by — byte-twin of web
     *  `CsvColumn` + its `COLUMN_LABEL` table. */
    enum class CsvColumn(val label: String) {
        NAME("Name"),
        WEBSITE("Website"),
        USERNAME("Username"),
        PASSWORD("Password"),
        NOTE("Note"),
        TOTP("One-time code"),
    }

    /** One cell a spreadsheet would evaluate. [item] is the item's (possibly attacker-chosen) name. */
    data class FormulaCell(val item: String, val column: CsvColumn)

    /** "Password of “GitHub”": OUR field label first, then the item's name in quotes, escaped onto
     *  one line ([TerminalText.escape]) so a newline or control character in the name cannot start
     *  a line of its own. Byte-twin of web `formulaCellLabel`. */
    fun formulaCellLabel(cell: FormulaCell): String = "${cell.column.label} of \u201C${TerminalText.escape(cell.item)}\u201D"

    /** The acknowledgement beside the formula warning — byte-twin of web `CSV_FORMULA_ACK`. */
    const val FORMULA_ACK = "I understand that a spreadsheet would run these cells as formulas"

    /** The acknowledgement counts only for the cells it was given for: nothing risky needs none; a
     *  vault re-included after the tick brings new cells and needs a fresh one. Twin of web
     *  `formulaAckSatisfied`. */
    fun formulaAckSatisfied(cells: List<FormulaCell>, acked: List<FormulaCell>?): Boolean =
        cells.isEmpty() || acked == cells

    /** What a native CSV write does with the docs it is about to write ([gatedWrite]). */
    sealed class GatedWrite {
        /** [csv] is [write] of exactly the docs that were checked. */
        class Ready(val csv: String, val loginCount: Int) : GatedWrite()

        /** The docs carry formula cells the acknowledgement does not cover: nothing is written, and the
         *  caller shows [warnings] again (its [Warnings.formulaCells] is the list to acknowledge). */
        class NeedsAcknowledgement(val warnings: Warnings, val loginCount: Int) : GatedWrite()
    }

    /**
     * Security review 2026-10, A14 review N3: the acknowledgement re-checked against the docs a native
     * write ACTUALLY writes. The desktop and Android dialogs gate their save button on the cells the
     * preflight showed, but the write re-reads the vault after the file chooser, and a sync can land in
     * between (desktop's poll runs during the chooser, Android's RESUMED loop during the SAF picker),
     * bringing a cell nobody acknowledged. The cells are recomputed here from [docs], and the write
     * goes ahead only when [acknowledged] covers exactly them ([formulaAckSatisfied]). Web needs no
     * twin: its download handler writes the very items the render that enabled the button computed.
     */
    fun gatedWrite(docs: List<ItemDoc>, acknowledged: List<FormulaCell>?): GatedWrite {
        val w = warnings(docs)
        val logins = docs.count { it.type == "login" }
        if (!formulaAckSatisfied(w.formulaCells, acknowledged)) return GatedWrite.NeedsAcknowledgement(w, logins)
        return GatedWrite.Ready(write(docs), logins)
    }

    /** F08 — the sentence the UI must render for [Warnings.formulaRisk], byte-twin of web
     *  `CSV_FORMULA_WARNING`. Ends in a colon: the caller appends the names, exactly like the
     *  other five categories. The advice is "not in a spreadsheet at all" rather than "beware
     *  these cells" because the writer deliberately mangles nothing, in ANY column. */
    const val FORMULA_WARNING =
        "These start with a character a spreadsheet reads as a formula — open this file in a text editor, or import it straight into the other password manager, rather than in Excel or Sheets:"

    /** Leading characters Excel/Sheets/LibreOffice treat as the start of a formula (OWASP's
     *  set: a tab or CR ahead of one of them is the same vector, so both count on their own). */
    private const val FORMULA_LEAD = "=+-@\t\r"

    /** Leading characters a spreadsheet skips before deciding a cell is a formula — a value is
     *  still dangerous behind them, so they don't clear the check. */
    private const val FORMULA_LEAD_SKIP = " \n\uFEFF"

    /** True when [value] would be parsed as a formula by a spreadsheet that opens the CSV. */
    fun startsWithFormulaChar(value: String): Boolean {
        var i = 0
        while (i < value.length && value[i] in FORMULA_LEAD_SKIP) i++
        return i < value.length && value[i] in FORMULA_LEAD
    }

    fun warnings(items: List<ItemDoc>): Warnings {
        val notes = ArrayList<String>()
        val cards = ArrayList<String>()
        val attach = ArrayList<String>()
        val uris = ArrayList<String>()
        val empty = ArrayList<String>()
        val formula = ArrayList<String>()
        val formulaCells = ArrayList<FormulaCell>()
        for (doc in items) {
            // Cards interact with the other lists exactly as notes always have: still eligible
            // for [Warnings.withAttachments] (that check is type-blind), never for the login-only lists.
            if (doc.type == "card") cards.add(doc.name)
            else if (doc.type != "login") notes.add(doc.name)
            if (doc.attachments.isNotEmpty()) attach.add(doc.name)
            if (doc.type == "login") {
                if ((doc.login?.uris?.size ?: 0) > 1) uris.add(doc.name)
                if (doc.login?.username.isNullOrEmpty() && doc.login?.password.isNullOrEmpty()) empty.add(doc.name)
                // Login-only because only login rows are WRITTEN: a note's name never reaches the
                // file. EVERY written cell is scanned (security review 2026-10): in a shared vault a
                // co-member authors the password and totp cells too, and a formula there reads the
                // OTHER rows — the exporter's own passwords. The old exemption (a generated password
                // may begin `-` or `@`) made the warning silent on exactly the cell an attacker
                // would pick; a name that occasionally appears for an honest password costs less.
                val written = listOf(
                    CsvColumn.NAME to doc.name, CsvColumn.WEBSITE to (doc.login?.uris?.firstOrNull() ?: ""),
                    CsvColumn.USERNAME to (doc.login?.username ?: ""), CsvColumn.PASSWORD to (doc.login?.password ?: ""),
                    CsvColumn.NOTE to (doc.notes ?: ""), CsvColumn.TOTP to (doc.login?.totp ?: ""),
                )
                val risky = written.filter { startsWithFormulaChar(it.second) }
                if (risky.isNotEmpty()) {
                    formula.add(doc.name)
                    risky.forEach { formulaCells.add(FormulaCell(doc.name, it.first)) }
                }
            }
        }
        return Warnings(notes, cards, attach, uris, empty, formula, formulaCells)
    }

    private fun field(value: String): String {
        // CR-normalization first (spec 07 §1): CRLF and lone CR → LF inside values, so
        // the spec 06 §4.3 parser round-trips exactly by construction.
        val n = buildString(value.length) {
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\r') {
                    append('\n')
                    if (i + 1 < value.length && value[i + 1] == '\n') i++
                } else {
                    append(c)
                }
                i++
            }
        }
        return if (n.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + n.replace("\"", "\"\"") + "\""
        } else {
            n
        }
    }
}

// ---------------------------------------------------------------------------
// §2 — backup container (`.andvari`) — binary-framed, encrypted
// ---------------------------------------------------------------------------

/** Raised by [Backup] with a stable [code]; AEAD failure is deliberately the combined
 *  `wrong_passphrase_or_corrupt` (indistinguishable by design, spec 07 §2.2). */
class BackupException(val code: String, message: String = code) : Exception(message)

/**
 * Header kdfParams (spec 07 §2.2). NOTE the key is `opsLimit` — the backup header shape —
 * not spec 01's wire `ops`. Unlike the typed core [KdfParams], this class decodes foreign
 * alg/v values without throwing, so [Backup.open] can reject them with `unsupported_kdf`
 * instead of a parse error (the §2.2 ladder).
 */
@Serializable
data class BackupKdfParams(
    val v: Int,
    val alg: String,
    val opsLimit: Long,
    val memBytes: Long,
)

/** Plaintext header (spec 07 §2.2). Field declaration order IS the canonical key order
 *  (spec 00 canonical JSON + the §2.2 listing) — the container vectors pin the exact
 *  bytes, so both impls must emit `format,v,fileId,kdfSalt,kdfParams{v,alg,opsLimit,
 *  memBytes}` compactly, in this order. All fields required on decode (no silent
 *  defaulting of a missing `format`/`v`). */
@Serializable
data class BackupHeader(
    val format: String,
    val v: Int,
    val fileId: String,
    val kdfSalt: String,
    val kdfParams: BackupKdfParams,
)

// --- §2.4 payload model. Serialized with the SAME Json config as Account's item docs
// (ignoreUnknownKeys=true, encodeDefaults=true); the nested ItemDoc rides the
// ExtrasOverlaySerializer, so unknown doc fields at every level survive build→open.
// Restore tolerates unknown payload-level keys (ignoreUnknownKeys) without preserving
// them — preservation is a doc-level guarantee (spec 02 §3), not a payload one.

@Serializable
data class BackupVault(
    val vaultId: String,
    val type: String,
    val name: String,
    val role: String,
)

@Serializable
data class BackupItem(
    val itemId: String,
    val vaultId: String,
    val formatVersion: Int,
    /** Informational only (spec 07 §3) — restore mints fresh server revisions/timestamps. */
    val updatedAt: Long,
    val doc: ItemDoc,
)

/** Manifest entry: `fileKey` is a FRESH per-attachment key for THIS file's own section —
 *  the docs' own attachments[] refs keep their original (server-blob) fileKeys verbatim. */
@Serializable
data class BackupAttachmentEntry(
    val section: Int,
    val attachmentId: String,
    val itemId: String,
    val name: String,
    val size: Long,
    val fileKey: String,
)

@Serializable
data class BackupSkippedItem(val itemId: String, val vaultId: String, val formatVersion: Int)

/** §2.4 skips — the CALLER decides these (undecryptable items, over-cap or fetch-failed
 *  attachments); Backup just serializes them so restore can enumerate by name. */
@Serializable
data class BackupSkipped(
    val undecryptable: List<BackupSkippedItem> = emptyList(),
    val attachmentsOverCap: List<String> = emptyList(),
    val attachmentFetchFailed: List<String> = emptyList(),
)

@Serializable
data class BackupPayload(
    val v: Int = 1,
    /** Unix ms, CALLER-supplied (no clock in here) — the only authenticated creation time. */
    val exportedAt: Long,
    val origin: String = "",
    val userId: String = "",
    val identityFingerprint: String = "",
    val vaults: List<BackupVault> = emptyList(),
    val items: List<BackupItem> = emptyList(),
    val attachments: List<BackupAttachmentEntry> = emptyList(),
    val skipped: BackupSkipped = BackupSkipped(),
)

object Backup {
    const val FORMAT = "andvari-backup"
    const val VERSION = 1
    val MAGIC: ByteArray = "ANDVBK01".encodeToByteArray()

    // §2.2 ceilings/caps — an attacker-supplied file must not OOM the client. There is
    // deliberately NO strength floor (a weakened header only breaks that file's own tag);
    // the sub-libsodium-minimum guard below rejects params argon2id cannot even run.
    /** The whole-file bound of the IN-MEMORY reader only ([open] over bytes: the iPhone's road until its file source
     *  lands, the vectors and the tests). A backup read from a file ([open] over a [BackupSource]) has no whole-file
     *  bound: [MAX_ITEMS_PART_BYTES] and [MAX_FILE_PART_BYTES] bound what is ever held in memory. */
    const val MAX_FILE_BYTES = 256L * 1024 * 1024
    const val MAX_HEADER_BYTES = 64 * 1024
    const val MAX_KDF_MEM_BYTES = 256L * 1024 * 1024
    const val MAX_KDF_OPS = 16L

    /** Section 0, the items part: it is parsed as JSON in memory, so it is bounded before a byte of it is read
     *  (`too_large`), and a writer never makes a larger one. */
    const val MAX_ITEMS_PART_BYTES = 256L * 1024 * 1024

    /** The shortest file part a writer makes: its 24-byte secretstream header and one 17-byte tag. A shorter part is
     *  `truncated` while framing, so a crafted file needs at least 49 bytes (with its length) per part. */
    const val MIN_FILE_PART_BYTES = Attachments.HEADER_BYTES + Attachments.STREAM_ABYTES

    /** The longest file part: the wire length of 32,759 full chunks (24 + 32,759 x 65,553 bytes, a file of just under
     *  2 GiB), so the part and the file it holds each fit one array. Checked from the part's length before it is read
     *  (`too_large`); a writer never makes a longer one. */
    const val MAX_FILE_PART_BYTES = 2_147_450_751L

    /** Audit F34: the §2.2 ladder capped file size, header size and KDF params but never the
     *  SECTION COUNT, and a zero-length section advances the cursor by only its 8 length bytes —
     *  so a file of zeroes framed tens of millions of empty sections into the heap before the
     *  first Argon2 cost gate could apply. Mirrors web `MAX_SECTIONS`. A container is section 0
     *  plus one per file; with no total on the files, 65,536 holds the largest real backup, and
     *  with [MIN_FILE_PART_BYTES] a crafted file needs about 3 MiB to reach it, while framing
     *  holds at most 1 MiB of offsets. [build] refuses to exceed it rather than writing a file
     *  [open] would reject. */
    const val MAX_SECTIONS = 65_536

    /**
     * The deepest nesting of arrays and objects [open] reads in the payload, the payload's own object counted as one;
     * a deeper payload is `bad_payload`, refused before the parser descends into it. The platform parser recurses once
     * per level with no limit of its own, so a payload of some ten thousand `[` (about 20 KB) overflowed the stack: a
     * `StackOverflowError`, which no `catch (e: Exception)` takes, and on Kotlin/Native a crash.
     *
     * The deepest payload an andvari writer makes is 7 levels: the payload, its items, an item, its document, `login`,
     * `passwordHistory`, one entry of it. The margin up to 64 leaves room for fields a later document format may nest
     * (a document keeps the fields it does not know), while staying far below any depth that troubles a small stack.
     */
    const val MAX_PAYLOAD_DEPTH = 64
    private const val MIN_KDF_MEM_BYTES = 8L * 1024 // libsodium crypto_pwhash minima,
    private const val MIN_KDF_OPS = 1L //              not a policy floor

    /** §2.5: the total file PLAINTEXT of the IN-MEMORY writer only (the iPhone's road until its file sink lands: it keeps
     *  a phone backup in memory). Files past it are left out by name ([BackupSkipped.attachmentsOverCap]). The
     *  streaming writers have no total. */
    const val MAX_TOTAL_ATTACHMENT_PLAINTEXT = 64L * 1024 * 1024

    const val ERR_UNKNOWN_FORMAT = "unknown_format"
    const val ERR_UNKNOWN_VERSION = "unknown_version"
    const val ERR_UNSUPPORTED_KDF = "unsupported_kdf"
    const val ERR_TOO_LARGE = "too_large"
    const val ERR_TRUNCATED = "truncated"
    const val ERR_WRONG_PASSPHRASE_OR_CORRUPT = "wrong_passphrase_or_corrupt"
    const val ERR_BAD_PAYLOAD = "bad_payload"

    private val INFO_EXPORT = "andvari/v1/export".encodeToByteArray()

    /** The standard item Json config (mirrors Account) — payload docs must (de)serialize
     *  through the exact same shape the vault uses. */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** One attachment section source. [plaintext] is invoked exactly once, when its
     *  section is written — sections stream one at a time (bounded memory, §2 rationale);
     *  the returned buffer is zeroed after encryption (best-effort). */
    class AttachmentSection(val fileKey: ByteArray, val plaintext: () -> ByteArray)

    /**
     * One file's part, sealed once ([sealFilePart]) and kept where the writer put it: [length] bytes, which [copyTo]
     * hands to the sink it is given, in runs, in order. The streaming writers' part source: no plaintext is held.
     */
    class SealedPart(val length: Long, val copyTo: (sink: (ByteArray) -> Unit) -> Unit)

    /**
     * Seal one file for its own part under its fresh [fileKey] (spec 07 §2.4): the part's bytes, its secretstream header
     * then its ciphertext, exactly the bytes [build] writes for an [AttachmentSection]. CONSUMES [plain]: it is zeroed,
     * whatever happens.
     */
    fun sealFilePart(crypto: CryptoProvider, fileKey: ByteArray, plain: ByteArray): ByteArray {
        val enc = try {
            Attachments.encrypt(crypto, fileKey, plain)
        } finally {
            plain.fill(0)
        }
        return enc.header + enc.ciphertext
    }

    // ---- build ----

    /**
     * Produce a `.andvari` container (spec 07 §2), emitting byte runs to [sink] in file
     * order. The passphrase is taken AS TYPED (spec 01 §1 — no normalization; UI warns on
     * non-ASCII and enforces the strength floor). [kdfSalt] must be 16 fresh random
     * bytes and [fileId] a fresh UUIDv4 per export — both caller-minted so this stays
     * deterministic under test. [attachments] must line up 1:1, in order, with
     * `payload.attachments` (manifest section i+1 ↔ attachments[i]; fileKeys FRESH per
     * attachment and equal to the manifest's).
     *
     * MKx, exportKey and the serialized payload buffer are zeroed after sealing
     * (best-effort — the JVM may have copied; passphrase strings are immutable and
     * explicitly out of scope, spec 07 §2.3).
     *
     * [envelopeNonce] is the vector/test hook (fixed section-0 nonce); production callers
     * leave it null for a random nonce.
     */
    fun build(
        crypto: CryptoProvider,
        passphrase: String,
        fileId: String,
        kdfSalt: ByteArray,
        kdfParams: KdfParams,
        payload: BackupPayload,
        attachments: List<AttachmentSection> = emptyList(),
        envelopeNonce: ByteArray? = null,
        sink: (ByteArray) -> Unit,
    ) {
        require(payload.attachments.size == attachments.size) {
            "manifest lists ${payload.attachments.size} attachments but ${attachments.size} sections were supplied"
        }
        payload.attachments.forEachIndexed { i, entry ->
            require(entry.section == i + 1) { "manifest section numbers must be 1..N in order (got ${entry.section} at index $i)" }
            require(entry.fileKey == Bytes.toB64(attachments[i].fileKey)) { "manifest fileKey mismatch for section ${entry.section}" }
        }
        val payloadUtf8 = json.encodeToString(BackupPayload.serializer(), payload).encodeToByteArray()
        buildWithPayloadBytes(crypto, passphrase, fileId, kdfSalt, kdfParams, payloadUtf8, attachments, envelopeNonce, sink)
    }

    /**
     * [build] with pre-serialized payload bytes — the vector path (pinned payloadUtf8 →
     * byte-exact container) and an escape hatch for producers that stream their own
     * payload. CONSUMES [payloadUtf8]: the buffer is zeroed after sealing.
     */
    fun buildWithPayloadBytes(
        crypto: CryptoProvider,
        passphrase: String,
        fileId: String,
        kdfSalt: ByteArray,
        kdfParams: KdfParams,
        payloadUtf8: ByteArray,
        attachments: List<AttachmentSection> = emptyList(),
        envelopeNonce: ByteArray? = null,
        sink: (ByteArray) -> Unit,
    ) {
        container(crypto, passphrase, fileId, kdfSalt, kdfParams, payloadUtf8, attachments.size, envelopeNonce, sink) {
            for (a in attachments) {
                val plain = a.plaintext()
                val enc = try {
                    Attachments.encrypt(crypto, a.fileKey, plain)
                } finally {
                    plain.fill(0)
                }
                sink(u64le((enc.header.size + enc.ciphertext.size).toLong()))
                sink(enc.header)
                sink(enc.ciphertext)
            }
        }
    }

    /**
     * [build] over files already sealed ([sealFilePart]), each kept where the writer put it ([SealedPart]): the
     * streaming writers' road, so no file's plaintext is held while the container is written. [parts] line up 1:1, in
     * order, with `payload.attachments`. Every part's length is checked before it is written: a part shorter than
     * [MIN_FILE_PART_BYTES] or longer than [MAX_FILE_PART_BYTES], or one whose bytes do not come to its length, is
     * refused, so no writer makes a file its own [open] would refuse.
     */
    fun build(
        crypto: CryptoProvider,
        passphrase: String,
        fileId: String,
        kdfSalt: ByteArray,
        kdfParams: KdfParams,
        payload: BackupPayload,
        parts: Array<SealedPart>,
        envelopeNonce: ByteArray? = null,
        sink: (ByteArray) -> Unit,
    ) {
        require(payload.attachments.size == parts.size) {
            "manifest lists ${payload.attachments.size} attachments but ${parts.size} parts were supplied"
        }
        payload.attachments.forEachIndexed { i, entry ->
            require(entry.section == i + 1) { "manifest section numbers must be 1..N in order (got ${entry.section} at index $i)" }
        }
        for (p in parts) require(p.length in MIN_FILE_PART_BYTES..MAX_FILE_PART_BYTES) { "a file part of ${p.length} bytes is one no reader takes" }
        val payloadUtf8 = json.encodeToString(BackupPayload.serializer(), payload).encodeToByteArray()
        container(crypto, passphrase, fileId, kdfSalt, kdfParams, payloadUtf8, parts.size, envelopeNonce, sink) {
            for (p in parts) {
                sink(u64le(p.length))
                var written = 0L
                p.copyTo { run ->
                    written += run.size
                    check(written <= p.length) { "a file part ran past its length" }
                    sink(run)
                }
                check(written == p.length) { "a file part ended short of its length" }
            }
        }
    }

    /**
     * The container every [build] writes: the magic, the header, section 0 sealed from [payloadUtf8] (CONSUMED: zeroed
     * after sealing), then [writeParts] writes the [partCount] file parts. Section 0 above [MAX_ITEMS_PART_BYTES] and
     * more parts than [MAX_SECTIONS] allows are refused before anything is written.
     */
    private fun container(
        crypto: CryptoProvider,
        passphrase: String,
        fileId: String,
        kdfSalt: ByteArray,
        kdfParams: KdfParams,
        payloadUtf8: ByteArray,
        partCount: Int,
        envelopeNonce: ByteArray?,
        sink: (ByteArray) -> Unit,
        writeParts: () -> Unit,
    ) {
        // F34: never write a file our own [open] would refuse — section 0 plus one per
        // attachment must fit under the same ceiling the parser enforces.
        require(1 + partCount <= MAX_SECTIONS) {
            "a backup may hold at most ${MAX_SECTIONS - 1} attachment sections (got $partCount)"
        }
        // The items part is read whole and parsed in memory: never written larger than [open] takes it (its seal adds
        // under 64 bytes, so the plain payload is held a margin below).
        if (payloadUtf8.size.toLong() > MAX_ITEMS_PART_BYTES - 64) {
            payloadUtf8.fill(0)
            throw IllegalArgumentException("the items part of a backup may hold at most ${MAX_ITEMS_PART_BYTES - 64} bytes")
        }
        val header = BackupHeader(
            format = FORMAT,
            v = VERSION,
            fileId = fileId,
            kdfSalt = Bytes.toB64(kdfSalt),
            kdfParams = BackupKdfParams(v = kdfParams.v, alg = kdfParams.alg, opsLimit = kdfParams.ops, memBytes = kdfParams.memBytes),
        )
        val headerBytes = json.encodeToString(BackupHeader.serializer(), header).encodeToByteArray()
        sink(MAGIC.copyOf())
        sink(u32le(headerBytes.size))
        sink(headerBytes)

        val exportKey = deriveExportKey(crypto, passphrase, kdfSalt, kdfParams)
        try {
            val envelope = if (envelopeNonce != null) {
                Envelope.sealWithNonce(crypto, exportKey, envelopeNonce, payloadUtf8, Ad.export(VERSION, fileId))
            } else {
                Envelope.seal(crypto, exportKey, payloadUtf8, Ad.export(VERSION, fileId))
            }
            payloadUtf8.fill(0)
            sink(u64le(envelope.size.toLong()))
            sink(envelope)
            writeParts()
        } finally {
            exportKey.fill(0)
        }
    }

    // ---- open ----

    /** An opened container: validated header, authenticated payload, and on-demand
     *  attachment-section decryption (one section in memory at a time). */
    class OpenedBackup internal constructor(
        val header: BackupHeader,
        val payload: BackupPayload,
        private val crypto: CryptoProvider,
        private val file: BackupSource,
        /** Where each section starts and how long it is, section 0 first. */
        private val sections: Frames,
    ) {
        val attachmentSectionCount: Int get() = sections.count - 1

        /** Where the items part (section 0) ends in the file: the header and the items part are the bytes before it. */
        internal val itemsPartEnd: Long get() = sections.offset(0) + sections.length(0)

        /** Decrypt attachment section [section] (1-based, manifest numbering) with the
         *  manifest's fresh [fileKey]. Fails hard (`wrong_passphrase_or_corrupt`) on any
         *  tag failure, truncation, or reorder — spec 02 §6 discipline. */
        fun readAttachmentSection(section: Int, fileKey: ByteArray): ByteArray {
            if (section !in 1 until sections.count) {
                throw BackupException(ERR_TRUNCATED, "no such attachment section $section (file has $attachmentSectionCount)")
            }
            val off = sections.offset(section)
            val len = sections.length(section)
            if (len <= Attachments.HEADER_BYTES) throw BackupException(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "attachment section $section too short")
            // Spec 07 §2.4: the manifest's file keys are fresh random keys for the file's own sections. One of zeros is a
            // damaged backup, refused with the section's own code, never decrypted under it.
            if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(fileKey)) {
                throw BackupException(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "attachment section $section has an all-zero file key")
            }
            // Only this part is read from the file; framing bounded its length (MAX_FILE_PART_BYTES), so it fits an array.
            val header = readAt(file, off, Attachments.HEADER_BYTES)
            val ciphertext = readAt(file, off + Attachments.HEADER_BYTES, (len - Attachments.HEADER_BYTES).toInt())
            return try {
                Attachments.decrypt(crypto, fileKey, header, ciphertext)
            } catch (e: CryptoException) {
                throw BackupException(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "attachment section $section failed to decrypt")
            }
        }

        /**
         * Convenience over [readAttachmentSection] driven by a §2.4 manifest entry.
         *
         * The manifest `fileKey` is a plain String the typed decoder cannot reject, so a key that
         * is not base64url at all (a buggy exporter, or a file crafted by whoever holds the
         * passphrase — the payload is AEAD-authenticated, nothing else can reach here) used to
         * throw [CryptoException] from the decode ONE FRAME OUTSIDE the section reader's
         * CryptoException→[BackupException] translation. backup-cli `verify` catches only
         * [BackupException] per entry, so that single bad entry aborted the whole verify with
         * "error: invalid base64url" instead of a FAIL row (audit H83) — for exactly the recovery
         * scenario where the reader of record must name EVERY attachment that will not restore.
         * A wrong-LENGTH key was already translated (it fails inside the guarded decrypt); the
         * wrong-ALPHABET key now is too, under the same combined code, mirroring how [open]
         * translates a malformed header kdfSalt.
         */
        fun readAttachment(entry: BackupAttachmentEntry): ByteArray {
            val fileKey = try {
                Bytes.fromB64(entry.fileKey)
            } catch (e: CryptoException) {
                throw BackupException(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "attachment section ${entry.section} manifest fileKey is not base64url")
            }
            return readAttachmentSection(entry.section, fileKey)
        }
    }

    /**
     * Open a container. Enforces the §2.2 validation ladder — every check BEFORE Argon2
     * runs — with distinct error codes:
     *
     *  0. total size at most 256 MiB (`too_large`): the IN-MEMORY reader only ([MAX_FILE_BYTES]); a file read through a
     *     [BackupSource] has no whole-file bound
     *  1. magic == ANDVBK01 (`unknown_format`)
     *  2. headerLen ≤ 64 KiB (`too_large`), header parses as JSON (`unknown_format`),
     *     `format` (`unknown_format`), `v` (`unknown_version` — fail closed, never
     *     downgrade-parse)
     *  3. kdfParams v/alg (`unsupported_kdf`), ceilings memBytes ≤ 256 MiB и opsLimit ≤ 16
     *     (`unsupported_kdf`); params below libsodium's own minima are also
     *     `unsupported_kdf` (argon2id cannot run them — not a policy floor)
     *  4. section framing complete, section 0 present (`truncated`), read from the 8 length
     *     bytes of each part alone, with 64-bit offsets kept as they are read (never sized from
     *     a claimed count): at most [MAX_SECTIONS] sections; a length that runs past the end
     *     (an offset sum that would overflow included) or bytes after the last part that are no
     *     whole part are `truncated`; a file part shorter than [MIN_FILE_PART_BYTES] is
     *     `truncated`; section 0 longer than [MAX_ITEMS_PART_BYTES] and a file part longer than
     *     [MAX_FILE_PART_BYTES] are `too_large`, each before a byte of it is read. With
     *     [partsCutShort] (a restore's salvage of a file cut short), a file that ends inside a
     *     part AFTER section 0 opens framed up to its last whole part: the part the cut runs
     *     through is not framed, and an entry naming it or a later part names a part the file
     *     does not hold. A cut inside the header or section 0 is `truncated` all the same.
     *
     * then derives MKx/exportKey and opens section 0; ANY AEAD failure — wrong
     * passphrase, corruption, or an AD/fileId mismatch — is the single combined
     * `wrong_passphrase_or_corrupt` (indistinguishable by design). Key material and the
     * decrypted payload buffer are zeroed before return (best-effort).
     *
     * This is the in-memory reader: [file] is opened through [BackupSource.of] after step 0.
     */
    fun open(crypto: CryptoProvider, passphrase: String, file: ByteArray, partsCutShort: Boolean = false): OpenedBackup {
        if (file.size.toLong() > MAX_FILE_BYTES) throw BackupException(ERR_TOO_LARGE, "file exceeds 256 MiB")
        return open(crypto, passphrase, BackupSource.of(file), partsCutShort)
    }

    /**
     * [open] over a file read part by part ([BackupSource]): the same ladder from step 1, with no whole-file bound. Only
     * the header, the 8 length bytes of each part and section 0 are read here; each file part is read when it is asked
     * for ([OpenedBackup.readAttachmentSection]). A read of the source that fails is `truncated`.
     */
    fun open(crypto: CryptoProvider, passphrase: String, source: BackupSource, partsCutShort: Boolean = false): OpenedBackup {
        val framed = frame(source, partsCutShort)
        val header = framed.header
        val kp = header.kdfParams
        val sections = framed.sections
        val exportKey = deriveExportKey(crypto, passphrase, framed.kdfSalt, KdfParams(v = kp.v, alg = kp.alg, ops = kp.opsLimit, memBytes = kp.memBytes))
        val plain = try {
            // Section 0's length was bounded while framing (MAX_ITEMS_PART_BYTES), so it fits an array.
            val s0 = readAt(source, sections.offset(0), sections.length(0).toInt())
            Envelope.open(crypto, exportKey, s0, Ad.export(header.v, header.fileId))
        } catch (e: CryptoException) {
            throw BackupException(ERR_WRONG_PASSPHRASE_OR_CORRUPT, "wrong passphrase or corrupted file")
        } finally {
            exportKey.fill(0)
        }
        val payload = try {
            if (nestedDeeperThan(plain, MAX_PAYLOAD_DEPTH)) throw BackupException(ERR_BAD_PAYLOAD, "the payload is nested deeper than $MAX_PAYLOAD_DEPTH")
            json.decodeFromString(BackupPayload.serializer(), plain.decodeToString())
        } catch (e: Exception) {
            throw BackupException(ERR_BAD_PAYLOAD, "authenticated payload is not valid backup JSON")
        } finally {
            plain.fill(0)
        }
        return OpenedBackup(header, payload, crypto, source, sections)
    }

    /** What [frame] read of a file: its header, its salt, and where each section lies. */
    class Framed internal constructor(val header: BackupHeader, internal val kdfSalt: ByteArray, internal val sections: Frames) {
        /** The sections framed, section 0 first. */
        val sectionCount: Int get() = sections.count
    }

    /**
     * Steps 1 to 4 of [open]'s ladder over [source], with no key derived and no part read: what a screen can say of a
     * picked file before a passphrase is asked (a file too large for any backup, say). Throws [BackupException] as [open].
     */
    fun frame(source: BackupSource, partsCutShort: Boolean = false): Framed {
        val size = source.size
        if (size < MAGIC.size || !readAt(source, 0, MAGIC.size).contentEquals(MAGIC)) {
            throw BackupException(ERR_UNKNOWN_FORMAT, "not an andvari backup (bad magic)")
        }
        if (size < MAGIC.size + 4) throw BackupException(ERR_TRUNCATED, "file ends inside headerLen")
        val headerLen = u32leAt(readAt(source, MAGIC.size.toLong(), 4), 0)
        if (headerLen > MAX_HEADER_BYTES) throw BackupException(ERR_TOO_LARGE, "headerLen exceeds 64 KiB")
        val headerStart = (MAGIC.size + 4).toLong()
        if (headerStart + headerLen > size) throw BackupException(ERR_TRUNCATED, "file ends inside header")
        val header = try {
            json.decodeFromString(BackupHeader.serializer(), readAt(source, headerStart, headerLen).decodeToString())
        } catch (e: Exception) {
            throw BackupException(ERR_UNKNOWN_FORMAT, "header is not valid backup JSON")
        }
        if (header.format != FORMAT) throw BackupException(ERR_UNKNOWN_FORMAT, "unknown format '${header.format}'")
        if (header.v != VERSION) throw BackupException(ERR_UNKNOWN_VERSION, "unknown backup version ${header.v}")
        val kp = header.kdfParams
        if (kp.v != 1 || kp.alg != "argon2id13") throw BackupException(ERR_UNSUPPORTED_KDF, "unsupported kdf ${kp.alg} v${kp.v}")
        if (kp.memBytes > MAX_KDF_MEM_BYTES || kp.opsLimit > MAX_KDF_OPS) throw BackupException(ERR_UNSUPPORTED_KDF, "kdfParams exceed ceilings")
        if (kp.memBytes < MIN_KDF_MEM_BYTES || kp.opsLimit < MIN_KDF_OPS) throw BackupException(ERR_UNSUPPORTED_KDF, "kdfParams below libsodium minima")
        val kdfSalt = try {
            Bytes.fromB64(header.kdfSalt)
        } catch (e: CryptoException) {
            throw BackupException(ERR_UNKNOWN_FORMAT, "kdfSalt is not base64url")
        }
        if (kdfSalt.size != KdfParams.SALT_BYTES) throw BackupException(ERR_UNSUPPORTED_KDF, "kdfSalt must be ${KdfParams.SALT_BYTES} bytes")

        // Frame every section before any crypto: a tampered/truncated length fails here. Only the 8 length bytes of
        // each section are read; the offsets are kept as they are read, so a crafted count costs nothing up front.
        val sections = Frames()
        var off = headerStart + headerLen
        while (off < size) {
            if (size - off < 8) {
                if (partsCutShort && sections.count > 0) break
                throw BackupException(ERR_TRUNCATED, "file ends inside a section length")
            }
            val len = u64leAt(readAt(source, off, 8), 0)
            // Compare against the remaining byte count (non-negative, since off+8 <= size was just checked) rather than
            // off+8+len: the latter overflows Long for a crafted length near 2^63 and slips past the guard.
            val remaining = size - off - 8
            if (len < 0 || len > remaining) {
                if (partsCutShort && sections.count > 0) break
                throw BackupException(ERR_TRUNCATED, "section extends past end of file")
            }
            // F34: bound the COUNT too, inside the loop, before the section is kept.
            if (sections.count >= MAX_SECTIONS) throw BackupException(ERR_TRUNCATED, "more than $MAX_SECTIONS sections")
            // Each section's own bound, from its length alone, before any byte of it is read.
            if (sections.count == 0) {
                if (len > MAX_ITEMS_PART_BYTES) throw BackupException(ERR_TOO_LARGE, "its items part is over 256 MiB, larger than andvari writes")
            } else {
                if (len < MIN_FILE_PART_BYTES) throw BackupException(ERR_TRUNCATED, "a file part is shorter than its header and one tag")
                if (len > MAX_FILE_PART_BYTES) throw BackupException(ERR_TOO_LARGE, "one attached file in it is larger than andvari writes (about 2 GiB)")
            }
            sections.add(off + 8, len)
            // No overflow: len <= remaining, so off + 8 + len <= size.
            off += 8 + len
        }
        if (sections.count == 0) throw BackupException(ERR_TRUNCATED, "missing items section")
        return Framed(header, kdfSalt, sections)
    }

    /**
     * Where each framed section starts and how long it is: two arrays of 64-bit numbers that grow as framing reads,
     * never sized from a count the file claims. At [MAX_SECTIONS] they hold 1 MiB.
     */
    internal class Frames {
        private var offsets = LongArray(16)
        private var lengths = LongArray(16)
        var count = 0
            private set

        fun add(offset: Long, length: Long) {
            if (count == offsets.size) {
                offsets = offsets.copyOf(count * 2)
                lengths = lengths.copyOf(count * 2)
            }
            offsets[count] = offset
            lengths[count] = length
            count++
        }

        fun offset(i: Int): Long = offsets[i]

        fun length(i: Int): Long = lengths[i]
    }

    /** [length] bytes of [source] from [offset]; a read that fails (the file shrank, could not be read) is `truncated`. */
    private fun readAt(source: BackupSource, offset: Long, length: Int): ByteArray {
        val bytes = try {
            source.read(offset, length)
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw BackupException(ERR_TRUNCATED, "the file could not be read whole")
        }
        if (bytes.size != length) throw BackupException(ERR_TRUNCATED, "the file could not be read whole")
        return bytes
    }

    // ---- helpers ----

    /**
     * True when the JSON text [utf8] opens more than [bound] arrays and objects inside one another. Brackets inside a
     * string are no nesting: a string runs from a quote to the next quote that no backslash escapes. In UTF-8 the bytes
     * of a quote, a backslash and a bracket never occur inside a character of several bytes, so the bytes are read as
     * they are. A closing bracket where nothing is open counts as too deep (refused). Other text that is no JSON at all
     * is left to the parser, which refuses it.
     */
    internal fun nestedDeeperThan(utf8: ByteArray, bound: Int): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (b in utf8) {
            val c = b.toInt()
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\'.code -> escaped = true
                    c == '"'.code -> inString = false
                }
                continue
            }
            when (c) {
                '"'.code -> inString = true
                '['.code, '{'.code -> if (++depth > bound) return true
                // A closer where nothing is open is no JSON: refused here, whatever the parser would say.
                ']'.code, '}'.code -> if (--depth < 0) return true
            }
        }
        return false
    }

    /** §2.3: MKx = Argon2id(passphrase as typed) → exportKey = HKDF(info="andvari/v1/export"). */
    private fun deriveExportKey(crypto: CryptoProvider, passphrase: String, kdfSalt: ByteArray, params: KdfParams): ByteArray {
        val mkx = Keys.masterKey(crypto, passphrase, kdfSalt, params)
        val exportKey = Hkdf.sha256(crypto, mkx, ByteArray(0), INFO_EXPORT, Keys.KEY_BYTES)
        mkx.fill(0)
        return exportKey
    }

    private fun u32le(v: Int): ByteArray =
        byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())

    private fun u64le(v: Long): ByteArray =
        ByteArray(8) { i -> ((v ushr (8 * i)) and 0xFF).toByte() }

    private fun u32leAt(b: ByteArray, off: Int): Int {
        var v = 0L
        for (i in 0 until 4) v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        if (v > Int.MAX_VALUE) throw BackupException(ERR_TOO_LARGE, "headerLen exceeds 64 KiB")
        return v.toInt()
    }

    /** Reads a u64 LE; values with bit 63 set come back negative and are rejected by the
     *  caller's bounds check (a real section can never approach 2^63 under the file cap). */
    private fun u64leAt(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}
