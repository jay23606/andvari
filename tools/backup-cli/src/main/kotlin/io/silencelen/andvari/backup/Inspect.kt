package io.silencelen.andvari.backup

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupException
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.TerminalText
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * spec 07 §3 — the offline reader of record for `.andvari` backups, built on the :core
 * reference impl ([Backup.open]). OFFLINE like everything here: input is a file, no
 * network (enforced by the classpath-guard test), nothing written except by `extract`.
 * All logic lives in this object so tests drive it directly; Main.kt only does IO.
 */

/** One manifest entry's verification outcome (tag checked via [Backup.OpenedBackup.readAttachment]). */
data class AttachmentCheck(
    val entry: BackupAttachmentEntry,
    /** Owning item's name, or the itemId if the manifest points at no item in the file. */
    val itemName: String,
    val pass: Boolean,
    val detail: String,
)

data class VerifyReport(
    val opened: Backup.OpenedBackup,
    /** Display label → item count, declared vaults first (0-count vaults included),
     *  then any vaultId that items reference but `vaults[]` never declared. */
    val itemsPerVault: List<Pair<String, Int>>,
    val checks: List<AttachmentCheck>,
    /** Non-null when the file's section count disagrees with the manifest (extra
     *  unlisted sections — a section the manifest can't vouch for). */
    val framingMismatch: String?,
    /** [itemsPerVault] with each vault given by its id instead of its name (the default report). */
    val itemsPerVaultById: List<Pair<String, Int>> = itemsPerVault,
) {
    val pass: Boolean get() = framingMismatch == null && checks.all { it.pass }
}

object BackupInspect {
    /** The standard item Json config (mirrors Backup/Account) — dump must render docs
     *  through the exact serializers the vault uses, unknown-field overlay included. */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val pretty = Json { prettyPrint = true }

    /**
     * `verify`: [Backup.open] (the full §2.2 validation ladder + section-0 AEAD), then
     * check EVERY manifest entry's attachment section — tag via readAttachment, plus a
     * plaintext-size-vs-manifest cross-check — and that the file carries no attachment
     * sections the manifest doesn't list. Open failures propagate as [BackupException]
     * with the spec error code; per-attachment failures are collected, never fatal, so
     * the summary names everything that is wrong in one pass.
     */
    fun verify(crypto: CryptoProvider, passphrase: String, file: ByteArray): VerifyReport = verified(Backup.open(crypto, passphrase, file))

    /** [verify] over a file read part by part ([io.silencelen.andvari.core.client.BackupSource]): no whole-file bound, one part in memory at a time. */
    fun verify(crypto: CryptoProvider, passphrase: String, source: io.silencelen.andvari.core.client.BackupSource): VerifyReport =
        verified(Backup.open(crypto, passphrase, source))

    private fun verified(opened: Backup.OpenedBackup): VerifyReport {
        val payload = opened.payload

        val byVault = payload.items.groupingBy { it.vaultId }.eachCount()
        val declared = payload.vaults.map { it.vaultId }.toSet()
        val undeclared = byVault.filterKeys { it !in declared }.map { (vaultId, n) ->
            "$vaultId (not declared in vaults[])" to n
        }
        val itemsPerVault = payload.vaults.map { v ->
            "${v.name} (${v.type}, ${v.role})" to (byVault[v.vaultId] ?: 0)
        } + undeclared
        val itemsPerVaultById = payload.vaults.map { v ->
            "${v.vaultId} (${v.type}, ${v.role})" to (byVault[v.vaultId] ?: 0)
        } + undeclared

        val checks = payload.attachments.map { entry ->
            val itemName = itemName(payload, entry.itemId)
            try {
                val plain = opened.readAttachment(entry)
                val size = plain.size.toLong()
                plain.fill(0) // verify never keeps plaintext
                if (size == entry.size) {
                    AttachmentCheck(entry, itemName, true, "tag ok, $size bytes")
                } else {
                    AttachmentCheck(entry, itemName, false, "decrypts, but $size bytes != manifest size ${entry.size}")
                }
            } catch (e: BackupException) {
                AttachmentCheck(entry, itemName, false, "${e.code}: ${e.message}")
            }
        }

        val framingMismatch = if (opened.attachmentSectionCount != payload.attachments.size) {
            "file has ${opened.attachmentSectionCount} attachment section(s) but the manifest lists ${payload.attachments.size}"
        } else {
            null
        }
        return VerifyReport(opened, itemsPerVault, checks, framingMismatch, itemsPerVaultById)
    }

    /**
     * `verify`'s printed report. Operators paste it from restore drills, so by default it holds
     * counts, ids, sizes and states only: vaults by id, attachments by item id and attachment id,
     * a skipped file by item id and its index in that item's attachments (or, when no item's
     * attachment carries that name, by its place in the skip list), and no origin. With
     * [showNames] the vault names, the origin, and the "<title>-<file name>" rows print instead.
     *
     * Every string that came out of the payload — names, origin, userId, ids, per-check detail —
     * goes through [TerminalText.escape] first: co-members author those names, and a terminal would
     * run their escape sequences (erase-line + cursor-up over the FAIL rows, OSC 52 into the
     * clipboard). The only line breaks in the result are the renderer's own. [path] is the
     * operator's argument.
     */
    fun renderVerify(path: String, report: VerifyReport, showNames: Boolean = false): String = buildString {
        val t = TerminalText::escape
        val payload = report.opened.payload
        appendLine("andvari backup — ${t(path)}")
        appendLine("  fileId        ${t(report.opened.header.fileId)}")
        appendLine("  exportedAt    ${java.time.Instant.ofEpochMilli(payload.exportedAt)} (authenticated)")
        if (showNames && payload.origin.isNotEmpty()) appendLine("  origin        ${t(payload.origin)} (advisory)")
        if (payload.userId.isNotEmpty()) appendLine("  userId        ${t(payload.userId)} (advisory)")
        appendLine()

        appendLine("Items per vault (${payload.items.size} total):")
        val vaultRows = if (showNames) report.itemsPerVault else report.itemsPerVaultById
        for ((label, count) in vaultRows) appendLine("  %-52s %d".format(t(label), count))
        appendLine()

        if (report.checks.isEmpty()) {
            appendLine("Attachments: none embedded (items-only backup)")
        } else {
            appendLine("Attachments (${report.checks.size} in manifest):")
            appendLine("  %-44s %-6s %s".format("item-attachment", "result", "detail"))
            for (c in report.checks) {
                val label = if (showNames) "${c.itemName}-${c.entry.name}" else "${c.entry.itemId} ${c.entry.attachmentId}"
                appendLine("  %-44s %-6s %s".format(t(label), if (c.pass) "OK" else "FAIL", t(c.detail)))
            }
        }
        report.framingMismatch?.let { appendLine("  FRAMING FAIL: ${t(it)}") }
        appendLine()

        val s = payload.skipped
        if (s.undecryptable.isEmpty() && s.attachmentsOverCap.isEmpty() && s.attachmentFetchFailed.isEmpty()) {
            appendLine("Skips recorded in file: none")
        } else {
            appendLine("Skips recorded in file (by the exporting client — these are NOT in the backup):")
            val (overCap, fetchFailed) = if (showNames) s.attachmentsOverCap to s.attachmentFetchFailed else skippedFilePlaces(payload)
            if (s.undecryptable.isNotEmpty()) appendLine("  undecryptable items:     ${s.undecryptable.joinToString { t(it.itemId) }}")
            if (overCap.isNotEmpty()) appendLine("  attachments over cap:    ${overCap.joinToString { t(it) }}")
            if (fetchFailed.isNotEmpty()) appendLine("  attachment fetch failed: ${fetchFailed.joinToString { t(it) }}")
        }
    }

    /**
     * The over-cap and fetch-failed files without their names: each as `<itemId> attachments[<i>]`,
     * the first not yet given attachment of an item (in payload order) whose shown file name is the
     * recorded one and that the manifest does not embed; a recorded name no such attachment carries
     * as its place in the skip list (`attachmentsOverCap[<k>]`, `attachmentFetchFailed[<k>]`).
     */
    internal fun skippedFilePlaces(payload: BackupPayload): Pair<List<String>, List<String>> {
        val embedded = payload.attachments.map { it.attachmentId }.toSet()
        val taken = HashSet<Pair<Int, Int>>()
        fun place(name: String, list: String, k: Int): String {
            payload.items.forEachIndexed { n, item ->
                item.doc.attachments.forEachIndexed { i, ref ->
                    if (ref.id !in embedded && (n to i) !in taken && AttachmentRules.safeFileName(ref.name) == name) {
                        taken.add(n to i)
                        return "${item.itemId} attachments[$i]"
                    }
                }
            }
            return "$list[$k]"
        }
        val s = payload.skipped
        val overCap = s.attachmentsOverCap.mapIndexed { k, name -> place(name, "attachmentsOverCap", k) }
        val fetchFailed = s.attachmentFetchFailed.mapIndexed { k, name -> place(name, "attachmentFetchFailed", k) }
        return overCap to fetchFailed
    }

    /** The CLI's one-line error report: exception detail can quote payload text (a JSON decode
     *  error shows the input), so it is escaped like everything else verify prints. */
    fun errorLine(code: String?, message: String?): String =
        if (code == null) "error: ${TerminalText.escape(message.orEmpty())}" else "error [${TerminalText.escape(code)}]: ${TerminalText.escape(message.orEmpty())}"

    /**
     * `dump`: the authenticated payload as pretty JSON. Unless [secrets], only the fields
     * on [Redact]'s allowlist print and every other value is masked (the file's owner may
     * need the raw values for actual recovery, hence the flag).
     *
     * Either way the text goes through [TerminalText.escape] line by line, as verify's does. The
     * JSON encoder escapes only C0 inside a string, so a C1 control, DEL, a line separator or a
     * bidi control in a shown value or key would otherwise reach the terminal raw. The encoder's
     * own line breaks are the only raw ones left, and the escape is JSON's own, so the output
     * still parses to the same values.
     */
    fun dumpJson(payload: BackupPayload, secrets: Boolean): String {
        val tree = json.encodeToJsonElement(BackupPayload.serializer(), payload)
        val text = pretty.encodeToString(JsonElement.serializer(), if (secrets) tree else Redact.tree(tree))
        return text.split('\n').joinToString("\n") { TerminalText.escape(it) }
    }

    // ---- extract ----

    data class ExtractedFile(val file: File, val bytes: Long)

    /**
     * `extract`: write each embedded attachment to `outDir/<itemName>-<attachmentName>`
     * (names sanitized — path separators and control chars become `_`, so nothing can
     * escape [outDir]). Targets are PRE-FLIGHTED before any byte is written: an existing
     * file or two entries mapping to the same name refuses the whole extract — this tool
     * never overwrites anything. "The same name" is judged as a case-insensitive filesystem
     * would (macOS by default, Windows): case-folded, NFC-normalised, trailing dots/spaces
     * dropped (security review 2026-10, q45) — and each file is created with CREATE_NEW, so a
     * name that appears between the pre-flight and the write is refused, not replaced.
     */
    /**
     * Called by [extract] with the path of its output folder and of each file, at once after the call that created it
     * returns, before anything else is done to it (no change of permissions, no byte). A no-op; a test watches through it.
     */
    @Volatile
    internal var onCreate: (java.nio.file.Path) -> Unit = {}

    /** Makes [extract]'s output folder owner-only (rwx------); throws as the system does when it cannot. One function, so a test can stand in for a file system that ignores it. */
    @Volatile
    internal var makeFolderOwnerOnly: (java.nio.file.Path) -> Unit = { p -> java.nio.file.Files.setPosixFilePermissions(p, OWNER_ONLY_DIR) }

    /**
     * The output folder [dir] (given as [outDir]) made owner-only, the mode read back: a file system that keeps no such modes
     * (vfat, exfat) accepts the change and keeps the old mode, and then the extract is refused before any file is written.
     */
    private fun makeFolderOwnerOnlyOrRefuse(dir: java.nio.file.Path, outDir: File) {
        makeFolderOwnerOnly(dir)
        val now = java.nio.file.Files.getPosixFilePermissions(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        if (now != OWNER_ONLY_DIR) {
            throw IllegalStateException(FOLDER_NOT_MADE_OWNER_ONLY.replace("{0}", outDir.path).replace("{1}", java.nio.file.attribute.PosixFilePermissions.toString(now)))
        }
    }

    private val OWNER_ONLY_DIR = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")
    private val OWNER_ONLY_FILE = java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")

    /**
     * The decrypted files are the person's alone from the moment each exists: a folder [extract] makes is owner-only
     * (rwx------) from the call that creates it, and so is every file (rw-------), before a byte is written. An existing
     * folder that others can read, enter or write is made owner-only before the first file is created in it (a change the
     * system refuses, as for another user's folder, stops the extract with nothing written). An output folder given as a
     * link is refused: whoever can change the link would choose where the decrypted files land. On a file system without
     * POSIX permissions (Windows) the folder and the files are made as before.
     */
    fun extract(opened: Backup.OpenedBackup, outDir: File): List<ExtractedFile> {
        val entries = opened.payload.attachments
        if (entries.isEmpty()) return emptyList()
        val dir = outDir.toPath().toAbsolutePath()
        if (java.nio.file.Files.isSymbolicLink(dir)) throw IllegalStateException(OUT_DIR_IS_A_LINK.replace("{0}", outDir.path))
        var near: java.nio.file.Path? = dir
        while (near != null && !java.nio.file.Files.exists(near)) near = near.parent
        val posix = near != null && runCatching { java.nio.file.Files.getFileStore(near).supportsFileAttributeView("posix") }.getOrDefault(false)
        if (!posix) {
            if (!outDir.isDirectory && !outDir.mkdirs()) throw IllegalStateException("cannot create output directory $outDir")
        } else if (!java.nio.file.Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try {
                dir.parent?.let { java.nio.file.Files.createDirectories(it) }
                java.nio.file.Files.createDirectory(dir, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIR))
            } catch (e: java.io.IOException) {
                throw IllegalStateException("cannot create output directory $outDir", e)
            }
            onCreate(dir)
            if (java.nio.file.Files.getPosixFilePermissions(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS) != OWNER_ONLY_DIR) {
                makeFolderOwnerOnlyOrRefuse(dir, outDir)
            }
        } else if (!outDir.isDirectory) {
            throw IllegalStateException("cannot create output directory $outDir")
        }

        // Pre-flight every target so a refusal happens before ANY write.
        val existing = outDir.list().orEmpty().mapTo(HashSet()) { foldName(it) }
        val seen = HashMap<String, String>()
        val planned = entries.map { entry ->
            val name = sanitizeFileName("${itemName(opened.payload, entry.itemId)}-${entry.name}")
            val folded = foldName(name)
            seen.put(folded, name)?.let { prev ->
                throw IllegalStateException("two attachments map to the same output name '$name' (and '$prev' — one file on a case-insensitive filesystem) — extract to an empty directory per run")
            }
            val target = File(outDir, name)
            if (target.exists() || folded in existing) {
                throw IllegalStateException("refusing to overwrite existing file $target")
            }
            // Belt-and-braces: sanitized names contain no separators, so this cannot fire.
            check(target.canonicalFile.parentFile == outDir.canonicalFile) { "sanitized name escaped $outDir" }
            entry to target
        }

        // An existing folder that others can open is made owner-only before the first file is created in it; a change the
        // system refuses stops here, with nothing written.
        if (posix && java.nio.file.Files.getPosixFilePermissions(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS) != OWNER_ONLY_DIR) {
            makeFolderOwnerOnlyOrRefuse(dir, outDir)
        }

        return planned.map { (entry, target) ->
            val plain = opened.readAttachment(entry) // BackupException (spec code) propagates
            try {
                // CREATE_NEW: fails (FileAlreadyExistsException) instead of truncating whatever is there now. Owner-only from
                // the call that creates it, on a file system that keeps POSIX permissions.
                val options = setOf(java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
                val ch = if (posix) {
                    java.nio.channels.FileChannel.open(target.toPath(), options, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(OWNER_ONLY_FILE))
                } else {
                    java.nio.channels.FileChannel.open(target.toPath(), options)
                }
                ch.use {
                    onCreate(target.toPath())
                    if (posix && java.nio.file.Files.getPosixFilePermissions(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) != OWNER_ONLY_FILE) {
                        java.nio.file.Files.setPosixFilePermissions(target.toPath(), OWNER_ONLY_FILE)
                    }
                    val buf = java.nio.ByteBuffer.wrap(plain)
                    while (buf.hasRemaining()) it.write(buf)
                }
            } catch (e: java.nio.file.FileAlreadyExistsException) {
                throw IllegalStateException("refusing to overwrite existing file $target", e)
            } finally {
                plain.fill(0)
            }
            ExtractedFile(target, entry.size)
        }
    }

    /** How a case-insensitive filesystem compares names: NFC, trailing dots/spaces dropped (Windows), case-folded. */
    internal fun foldName(name: String): String =
        java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC).trimEnd('.', ' ').lowercase(java.util.Locale.ROOT)

    /** `/`, `\` and control chars ([TerminalText.isControl]: C0, DEL and C1) → `_`;
     *  blank or dots-only results get a safe stand-in. Everything else (spaces, unicode, leading
     *  dots within a composite name) is kept — the output must stay recognizable next to the item
     *  it came from. */
    fun sanitizeFileName(raw: String): String {
        val cleaned = buildString(raw.length) {
            for (c in raw) append(if (c == '/' || c == '\\' || TerminalText.isControl(c)) '_' else c)
        }
        return if (cleaned.isBlank() || cleaned.all { it == '.' }) "unnamed-attachment" else cleaned
    }

    private fun itemName(payload: BackupPayload, itemId: String): String =
        payload.items.firstOrNull { it.itemId == itemId }?.doc?.name ?: itemId

    /**
     * `extract`'s output folder is a link: refused, nothing written through it.
     * `{0}` the folder as given.
     */
    const val OUT_DIR_IS_A_LINK = "refusing to extract into {0}: it's a link, and extract doesn't write through links. Nothing was written. Choose a folder that isn't a link."

    /**
     * `extract`'s output folder, whose change to owner-only did not take (a file system that keeps no such modes, as vfat
     * or exfat, accepts the change and keeps the old mode): refused before any file is written. The same line as
     * andvari-cli's. `{0}` the folder as given, `{1}` the mode it kept.
     */
    const val FOLDER_NOT_MADE_OWNER_ONLY = "couldn't make {0} private to you ({1}). Nothing was written."
}

/**
 * Dump redaction (spec 07 §3 tooling posture: the payload holds every password in
 * plaintext, so the DEFAULT output must be safe to scroll on a shared screen or paste
 * into a ticket). The rule is an ALLOWLIST of field paths over the serialized JSON tree:
 * a value prints only when its path is in [SHOWN], and an object or array is opened only
 * when its path is in [OPENED]. Everything else, nested values and unknown-field extras
 * included, prints as one of two fixed words: [MASK] for a value that is set, [EMPTY] for
 * JSON `null`, an empty text or an empty list or object. Neither says anything of the value's
 * length or kind. [ALWAYS_MASKED] fields print [MASK] whether set or not. A field a later
 * version adds is masked until it is listed here, whatever its key is called. What shows:
 * ids, the item type, a vault's id, kind and role, timestamps, counts (the length of an
 * opened list), sizes, an item's format version and an attachment's section number. Titles,
 * web addresses, vault names, user names, passkeys, card fields and note bodies never show.
 *
 * Paths are written from the payload's root: `key.key` for an object's member and `[]` for
 * any element of an array (`items[].doc.type`).
 */
object Redact {
    const val MASK = "•••"

    /** Printed in place of a value off the list that is null, an empty text, or an empty list or object. */
    const val EMPTY = "(empty)"

    /** Flags that help no triage: masked whole, so not even whether they are set shows. */
    val ALWAYS_MASKED: Set<String> = setOf("items[].doc.favorite", "items[].doc.dupeAck")

    /** Objects and arrays whose members are judged one by one; any other kind of value at these paths is masked. */
    val OPENED: Set<String> = setOf(
        "",
        "vaults", "vaults[]",
        "items", "items[]", "items[].doc",
        "items[].doc.login", "items[].doc.login.uris",
        "items[].doc.login.passwordHistory", "items[].doc.login.passwordHistory[]",
        "items[].doc.login.passkey",
        "items[].doc.attachments", "items[].doc.attachments[]",
        "items[].doc.check",
        "attachments", "attachments[]",
        "skipped", "skipped.undecryptable", "skipped.undecryptable[]",
        "skipped.attachmentsOverCap", "skipped.attachmentFetchFailed",
    )

    /** Plain values that print as they are; an object or array at one of these paths is masked whole. */
    val SHOWN: Set<String> = setOf(
        "exportedAt", "userId",
        "vaults[].vaultId", "vaults[].type", "vaults[].role",
        "items[].itemId", "items[].vaultId", "items[].formatVersion", "items[].updatedAt", "items[].doc.type",
        "items[].doc.login.passwordHistory[].retiredAt",
        "items[].doc.login.passkey.createdAt",
        "items[].doc.attachments[].id", "items[].doc.attachments[].size",
        "items[].doc.check.at", "items[].doc.check.okAt", "items[].doc.check.until",
        "attachments[].section", "attachments[].attachmentId", "attachments[].itemId", "attachments[].size",
        "skipped.undecryptable[].itemId", "skipped.undecryptable[].vaultId", "skipped.undecryptable[].formatVersion",
    )

    /**
     * A second net behind the allowlist: a key with one of these names is masked even on a
     * listed path, so a later entry in [SHOWN] cannot print a password, a TOTP seed, a file
     * key, a card number or security code or a note body by mistake.
     */
    val SECRET_KEYS = setOf("password", "totp", "fileKey", "number", "securityCode", "notes")

    /** The payload's JSON tree with every value off the allowlist replaced by [MASK] or [EMPTY]. */
    fun tree(element: JsonElement): JsonElement = judge(element, "", null)

    private fun judge(element: JsonElement, path: String, key: String?): JsonElement {
        if (key != null && key in SECRET_KEYS) return hidden(element, path)
        return when {
            path in OPENED && element is JsonObject -> JsonObject(
                element.entries.associate { (k, v) -> k to judge(v, if (path.isEmpty()) k else "$path.$k", k) },
            )
            path in OPENED && element is JsonArray -> JsonArray(element.map { judge(it, "$path[]", null) })
            path in SHOWN && element is JsonPrimitive -> element
            else -> hidden(element, path)
        }
    }

    /** The fixed word for a value that does not show: whether it is set, and nothing more. */
    private fun hidden(element: JsonElement, path: String): JsonPrimitive {
        val empty = when (element) {
            is JsonNull -> true
            is JsonPrimitive -> element.isString && element.content.isEmpty()
            is JsonArray -> element.isEmpty()
            is JsonObject -> element.isEmpty()
        }
        return JsonPrimitive(if (empty && path !in ALWAYS_MASKED) EMPTY else MASK)
    }
}
