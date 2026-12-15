package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupException
import io.silencelen.andvari.core.client.FileBackupSource
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreEvent
import io.silencelen.andvari.core.client.restore.RefusedItem
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOut
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason
import io.silencelen.andvari.core.client.restore.RestoreFileAccount
import io.silencelen.andvari.core.client.restore.RestoreFileOwed
import io.silencelen.andvari.core.client.restore.RestoreHost
import io.silencelen.andvari.core.client.restore.RestoreIncomingPasskey
import io.silencelen.andvari.core.client.restore.RestoreLeftOut
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.client.restore.RestoreRecords
import io.silencelen.andvari.core.client.restore.RestoreResult
import io.silencelen.andvari.core.client.restore.RestoreStop
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File

/**
 * `andvari-cli restore --backup FILE [--vaults personal|all|<id>,…] [--dry-run]` (spec 07 §3, design §14.1).
 *
 * The restore itself is the shared code's ([BackupRestore]), as every app runs it; this command reads the file and the
 * passphrase, says the preview and what happens, and keeps the restore's record as a file of this device's home
 * (`restore-<file id>-<account>-<digest of the file>.json`, owner-only).
 */
class Restore(private val c: Ctx, private val s: AccountSession) {
    /** `--json`: the preview and progress lines go to standard error, and standard output carries the one document. */
    private val asJson = c.a.has("json")

    /** A preview or progress line: standard output, or standard error under `--json`. */
    private fun line(text: String) = if (asJson) Term.note(text) else c.term.say(text)

    /** The account on this device as the shared restore asks for it; its record as a file of the tool's home. */
    private val host = object : RestoreHost {
        override val crypto get() = s.host.crypto
        override val origin get() = s.origin
        override val userId get() = s.userId
        override val account get() = s.held.session.account
        override val items get() = s.items
        override val logs get() = s.logs
        override val records = RecordFiles(c.home.dir)

        override suspend fun sync() {
            s.sync()
        }

        override fun now(): Long = c.clock()
    }

    /**
     * The restore; its status for the caller: 0 when it ended with nothing the server refused, 1 when it ended with
     * items the server refused (kept, and tried again by the next run). A stop, a file that does not open and a wrong
     * argument are thrown, each with its own status.
     */
    suspend fun run(): Int {
        val path = c.a.opt("backup") ?: throw CliError("--backup FILE is required", 2)
        val source = File(path).takeIf { it.isFile } ?: throw CliError("$path is not a readable file")
        // Read part by part, never whole. Its header and its parts' lengths are read before the passphrase is asked: a file
        // too large for any backup (its items part, or one file in it) is refused unread past them.
        val backup = try {
            FileBackupSource(source)
        } catch (e: Exception) {
            throw CliError("$path is not a readable file")
        }
        try {
            Backup.frame(backup, partsCutShort = true)
        } catch (e: BackupException) {
            if (e.code == Backup.ERR_TOO_LARGE) throw CliError("the backup does not open: ${Backup.ERR_TOO_LARGE}")
        }
        val pass = c.secrets.read("backup-passphrase", "ANDVARI_BACKUP_PASSPHRASE", "Backup passphrase: ")
        val file = try {
            when (val o = BackupRestore.open(s.host.crypto, String(pass), backup)) {
                is RestoreOpening.Opened -> o.file
                is RestoreOpening.NotOpened -> throw CliError("the backup does not open: ${o.code}")
                RestoreOpening.IdRefused -> throw CliError(FILE_ID_REFUSED)
            }
        } finally {
            pass.fill('\u0000')
        }
        val opened = file.opened
        // A `--vaults` id the file does not hold is a wrong argument: said before the preview, which syncs and may write
        // the record, so that nothing of the restore is sent, written or printed.
        val asked = (c.a.opt("vaults") ?: "personal").split(',').map { it.trim() }.toSet()
        val ids = opened.payload.vaults.mapTo(HashSet()) { it.vaultId }
        val unknown = asked.filter { it != "personal" && it != "all" && it !in ids }
        if (unknown.isNotEmpty()) throw CliError(vaultsNotInFile(unknown), 2)
        val restore = BackupRestore(host)
        val preview = restore.preview(file)
        line("Backup made ${java.time.Instant.ofEpochMilli(preview.exportedAt)} (authenticated) from ${preview.origin.ifEmpty { "an unnamed server" }}")
        // Every line below is read off the shared restore's one description: what is left of each vault, whether it can be
        // chosen, what is known of an earlier restore of it, and the counts.
        for (v in preview.vaults) {
            val earlier = v.restoredAt?.let { "; restored into this account on ${java.time.Instant.ofEpochMilli(it)}" } ?: ""
            line(
                "  ${v.type} vault “${v.name}”: ${count(v.items, "item", "items")}" + (if (v.personal) "" else if (v.owned) "; you owned it" else "; you were a member") +
                    when {
                        v.items == 0 -> "; it holds no item, so nothing is made for it"
                        v.left == 0 -> "$earlier; every item of it is in this account already"
                        v.left < v.items || v.restoredAt != null || v.started -> "$earlier; ${v.left} of them are not in this account yet, and only those are restored"
                        else -> ""
                    },
            )
        }
        line("  attachments in the file: ${preview.attachments} (re-encrypted under fresh keys and uploaded before their items)")
        if (preview.attachmentsOverCap.isNotEmpty()) line("  over the 64 MiB total, to re-attach by hand: ${preview.attachmentsOverCap.size}")
        if (preview.undecryptable > 0) line("  items the exporting device could not open: ${preview.undecryptable}")
        line("  not in any backup: server two-step sign-in, item version history and trash")
        // Only the items that did not come from this file's restore on this device: those a restore puts beside.
        if (preview.accountItemsBeside == 1) {
            line("  this account already holds 1 item that no restore of this file on this device stored; a restore adds the backup's items beside it and replaces nothing, so an item in both will be there twice")
        } else if (preview.accountItemsBeside > 0) {
            line("  this account already holds ${preview.accountItemsBeside} items that no restore of this file on this device stored; a restore adds the backup's items beside them and replaces nothing, so an item in both will be there twice")
        }
        // In the desktop's words, with "chosen" where the desktop says "ticked".
        if (preview.refused.isNotEmpty()) line("  Refused by the server in an earlier restore: ${names(preview.refused)}. Where their vault can be chosen, the restore tries them again.")
        leftOutLines(preview.leftOut).forEach(::line)
        fileLines(preview.filesLeftOut, preview.filesOwed).forEach(::line)
        passkeyLines(preview.fileAccount, preview.incomingPasskeys, preview.alreadyHeldPasskeys).forEach(::line)

        val p = opened.payload
        val choice = preview.choose(
            preview.vaults.filter { v -> v.personal && ("personal" in asked || "all" in asked) || !v.personal && ("all" in asked || v.vaultId in asked) }.mapTo(HashSet()) { it.vaultId },
        )
        if (preview.vaults.any { !it.personal } && "all" !in asked) line("  shared vaults are skipped unless chosen (--vaults all); restoring one someone else owns would duplicate it")
        if (choice.filesNotInFile > 0) line("  attached files the items to restore name that are not in the file: ${choice.filesNotInFile} (those items are restored without them)")
        line(if (choice.items == 0) "  nothing of the chosen vaults is left to restore into this account" else "  to restore: ${count(choice.items, "item", "items")}")
        // `--json`: the preview, and what was restored (null on a dry run), as one document.
        fun document(restored: JsonObject?) = buildJsonObject {
            put("exportedAt", JsonPrimitive(p.exportedAt))
            put("origin", JsonPrimitive(p.origin))
            put("vaults", JsonArray(preview.vaults.map { v ->
                buildJsonObject {
                    put("vaultId", JsonPrimitive(v.vaultId)); put("name", JsonPrimitive(v.name)); put("type", JsonPrimitive(v.type))
                    put("items", JsonPrimitive(v.items)); put("chosen", JsonPrimitive(v.vaultId in choice.vaults)); put("left", JsonPrimitive(v.left))
                    put("role", JsonPrimitive(v.role)); put("owned", JsonPrimitive(v.owned))
                    put("restoredAt", JsonPrimitive(v.restoredAt)); put("offered", JsonPrimitive(v.offered))
                }
            }))
            put("leftOut", leftOutDocument(preview.leftOut))
            put("incomingPasskeys", passkeysDocument(broughtIn(preview.incomingPasskeys, preview.alreadyHeldPasskeys)))
            put("alreadyHeldPasskeys", passkeysDocument(preview.alreadyHeldPasskeys))
            put("attachments", JsonPrimitive(preview.attachments))
            put("attachmentsOverCap", JsonPrimitive(p.skipped.attachmentsOverCap.size))
            put("undecryptable", JsonPrimitive(p.skipped.undecryptable.size))
            put("accountItems", JsonPrimitive(preview.accountItems)); put("accountItemsBeside", JsonPrimitive(preview.accountItemsBeside))
            put("refusedBefore", refusedDocument(preview.refused))
            put("restored", restored ?: JsonNull)
        }
        if (c.a.has("dry-run")) {
            if (asJson) c.term.json(document(null).toString())
            return 0
        }

        val result = restore.restore(file, choice) { e ->
            when (e) {
                RestoreEvent.RoomUnknown -> Term.note("The server gave no usage figures for this account, so the restore starts and the server decides what fits.")
                is RestoreEvent.Waiting -> line(if (e.vaultCreation) "  shared-vault creation is paced: waiting ${e.seconds} s" else "  rate limited: waiting ${e.seconds} s")
                is RestoreEvent.Refused -> line("  not stored: ${count(e.count, "item", "items")} the server refused")
                is RestoreEvent.Progress -> {}
            }
        }
        val done = when (result) {
            is RestoreResult.Done -> result
            is RestoreResult.NoRoom -> {
                // Spec 03 §14.4: nothing was written; which limit and by how much (with `--json`, as a document).
                if (asJson) c.term.json(Quotas.shortDocument(result.limits).toString())
                throw Quotas.shortError(result.limits, "the restore")
            }
            is RestoreResult.Stopped -> throw stopped(result.stop)
            is RestoreResult.Changed -> throw CliError(CHANGED)
        }
        if (done.refused.isNotEmpty()) line("  not stored, kept to try again (run the same command again): ${names(done.refused)}")
        leftOutLines(done.leftOut).forEach(::line)
        fileLines(done.filesLeftOut, done.filesOwed).forEach(::line)
        passkeyLines(done.fileAccount, done.incomingPasskeys, done.alreadyHeldPasskeys).forEach(::line)
        // Items the server refused: the run did not do all it was asked, and a script can tell.
        val status = if (done.refused.isEmpty()) 0 else 1
        if (asJson) {
            c.term.json(document(buildJsonObject {
                put("items", JsonPrimitive(done.stored)); put("vaults", JsonPrimitive(done.vaults)); put("refused", JsonPrimitive(done.refused.size))
                put("leftOut", leftOutDocument(done.leftOut))
                put("incomingPasskeys", passkeysDocument(broughtIn(done.incomingPasskeys, done.alreadyHeldPasskeys)))
                put("alreadyHeldPasskeys", passkeysDocument(done.alreadyHeldPasskeys))
                put("refusedItems", refusedDocument(done.refused))
                put("attachmentsCarried", JsonPrimitive(done.carried)); put("attachmentsStripped", JsonPrimitive(done.stripped))
            }).toString())
            return status
        }
        line(
            if (done.vaults == 0) "nothing of the chosen vaults was left to restore: nothing was sent"
            else "restored ${count(done.stored, "item", "items")} into ${count(done.vaults, "vault", "vaults")}" +
                (if (done.carried > 0) "; ${count(done.carried, "attachment", "attachments")} carried" else "") +
                (if (done.stripped > 0) "; ${count(done.stripped, "attachment", "attachments")} not in the file, stripped (re-attach by hand)" else ""),
        )
        return status
    }

    private fun code(why: ItemFailure) = AccountSession.code(why)

    /** [n] and its noun: [one] for a count of one, [more] for none and for more. */
    private fun count(n: Int, one: String, more: String) = "$n ${if (n == 1) one else more}"

    /** Refused items by name, with the server's reason. */
    private fun names(items: List<RefusedItem>) = items.joinToString(", ") { "“${it.name}”" + (it.reason?.let { r -> " ($r)" } ?: "") }

    /** What of the file is left out, one line per kind with its count: the line for one at a count of one. */
    private fun leftOutLines(l: RestoreLeftOut): List<String> = listOfNotNull(
        leftOut(l.vaultsTwice, LEFT_OUT_VAULTS_TWICE_ONE, LEFT_OUT_VAULTS_TWICE),
        leftOut(l.itemsTwice, LEFT_OUT_ITEMS_TWICE_ONE, LEFT_OUT_ITEMS_TWICE),
        leftOut(l.itemsUnderNoVault, LEFT_OUT_ITEMS_UNDER_NO_VAULT_ONE, LEFT_OUT_ITEMS_UNDER_NO_VAULT),
        leftOut(l.filesUnderNoItem, LEFT_OUT_FILES_UNDER_NO_ITEM_ONE, LEFT_OUT_FILES_UNDER_NO_ITEM),
        leftOut(l.sectionsUnnamed, LEFT_OUT_SECTIONS_UNNAMED_ONE, LEFT_OUT_SECTIONS_UNNAMED),
    )

    /**
     * Each attached file the restore leaves out, one line each with its item's and its file's name and why (the entries
     * of one file named twice under one item make one line); then each file [owed] to an item already restored without
     * it, which the restore does not add. An item the file gives no name stands as [UNTITLED_ITEM], plain words, so the
     * line's quotes around it go.
     */
    private fun fileLines(files: List<RestoreFileLeftOut>, owed: List<RestoreFileOwed> = emptyList()): List<String> = files.distinctBy { Triple(it.itemId, it.fileName, it.reason) }.map { f ->
        val words = when (f.reason) {
            RestoreFileLeftOutReason.DUPLICATE -> FILE_LEFT_OUT_DUPLICATE
            RestoreFileLeftOutReason.OTHER_VAULT -> FILE_LEFT_OUT_OTHER_VAULT
            RestoreFileLeftOutReason.NOT_NAMED_BY_ITEM -> FILE_LEFT_OUT_NOT_NAMED_BY_ITEM
            // A part the file does not hold (no part named, or cut short): the contents are not in the backup to restore.
            RestoreFileLeftOutReason.NO_SECTION, RestoreFileLeftOutReason.SECTION_MISSING ->
                if (f.fileName.isNullOrEmpty()) FILE_LEFT_OUT_NO_SECTION_NO_NAME else FILE_LEFT_OUT_NO_SECTION
            // A part that is in the backup and does not read (damaged, or not the size its entry names).
            RestoreFileLeftOutReason.UNREADABLE_SECTION ->
                if (f.fileName.isNullOrEmpty()) FILE_LEFT_OUT_UNREADABLE_SECTION_NO_NAME else FILE_LEFT_OUT_UNREADABLE_SECTION
        }
        fileLine(words, f.itemName, f.fileName, noName = f.reason == RestoreFileLeftOutReason.UNREADABLE_SECTION)
    } + owed.distinctBy { it.itemId to it.fileName }.map { f ->
        // In this backup, and its item already restored without it: a restore never changes an item it already stored.
        fileLine(if (f.fileName.isNullOrEmpty()) FILE_LEFT_OUT_ALREADY_RESTORED_NO_NAME else FILE_LEFT_OUT_ALREADY_RESTORED, f.itemName, f.fileName, noName = true)
    }

    /**
     * One file line. An item with no name: where [noName], its first quoted slot, quotes and all, is [ITEM_NO_NAME] and
     * each later one [THAT_ITEM]; otherwise it stands as [UNTITLED_ITEM], unquoted.
     */
    private fun fileLine(words: String, itemName: String, fileName: String?, noName: Boolean = false): String = when {
        itemName.isNotEmpty() -> "  " + fill(words, itemName, fileName.orEmpty())
        noName -> "  " + fill(withNoName(words), "", fileName.orEmpty())
        else -> "  " + fill(words.replace("“{0}”", "{0}"), UNTITLED_ITEM, fileName.orEmpty())
    }

    /** [words] with its first quoted item slot as [ITEM_NO_NAME] and each later one as [THAT_ITEM]. */
    private fun withNoName(words: String): String {
        val slot = "“{0}”"
        val at = words.indexOf(slot)
        if (at < 0) return words
        return words.substring(0, at) + ITEM_NO_NAME + words.substring(at + slot.length).replace(slot, THAT_ITEM)
    }

    private fun leftOut(n: Int, one: String, more: String): String? = when {
        n <= 0 -> null
        n == 1 -> "  $one"
        else -> "  " + fill(more, n)
    }

    private fun leftOutDocument(l: RestoreLeftOut) = buildJsonObject {
        put("vaultsTwice", JsonPrimitive(l.vaultsTwice)); put("itemsTwice", JsonPrimitive(l.itemsTwice)); put("itemsUnderNoVault", JsonPrimitive(l.itemsUnderNoVault))
        put("filesUnderNoItem", JsonPrimitive(l.filesUnderNoItem)); put("sectionsUnnamed", JsonPrimitive(l.sectionsUnnamed))
    }

    /**
     * One line per passkey a file not of this account brings in ([RestoreFileAccount]): the item's name and the site id,
     * in the words for a file that names another account or for one that names none; none for this account's own file.
     * Then one line per passkey left out as the vault already holds its credential id ([alreadyHeld], a file of any
     * account), in its own words, and in no other line. An item the file gives no name stands as [PASSKEY_ITEM_NO_NAME],
     * the subject of its line, unquoted.
     */
    private fun passkeyLines(account: RestoreFileAccount, passkeys: List<RestoreIncomingPasskey>, alreadyHeld: List<RestoreIncomingPasskey>): List<String> {
        fun line(words: String, k: RestoreIncomingPasskey) =
            "  " + if (k.itemName.isEmpty()) fill(words.replace("“{0}”", PASSKEY_ITEM_NO_NAME), "", k.rpId) else fill(words, k.itemName, k.rpId)
        val words = when (account) {
            RestoreFileAccount.THIS_ACCOUNT -> null
            RestoreFileAccount.ANOTHER_ACCOUNT -> PASSKEY_FROM_ANOTHER_ACCOUNT
            RestoreFileAccount.NO_ACCOUNT -> PASSKEY_FROM_NO_ACCOUNT
        }
        val brought = if (words == null) emptyList() else broughtIn(passkeys, alreadyHeld).map { line(words, it) }
        return brought + alreadyHeld.map { line(PASSKEY_VAULT_HAS_ONE, it) }
    }

    /**
     * Of [passkeys], those the restore brings in: every one but a passkey it leaves out as the vault already holds its
     * credential id (in [alreadyHeld], by its item). The one rule for the passkey lines and for `--json`'s `incomingPasskeys`.
     */
    private fun broughtIn(passkeys: List<RestoreIncomingPasskey>, alreadyHeld: List<RestoreIncomingPasskey>): List<RestoreIncomingPasskey> {
        val leftOut = alreadyHeld.mapTo(HashSet()) { it.itemId }
        return passkeys.filter { it.itemId !in leftOut }
    }

    /** `--json`: passkeys a file brings in (or that a restore leaves out), each with its item's id and name in the file. */
    private fun passkeysDocument(passkeys: List<RestoreIncomingPasskey>) = JsonArray(passkeys.map {
        buildJsonObject { put("itemId", JsonPrimitive(it.itemId)); put("name", JsonPrimitive(it.itemName)); put("rpId", JsonPrimitive(it.rpId)) }
    })

    private fun refusedDocument(items: List<RefusedItem>) = JsonArray(items.map {
        buildJsonObject { put("itemId", JsonPrimitive(it.itemId)); put("name", JsonPrimitive(it.name)); put("vaultId", JsonPrimitive(it.vaultId)); put("reason", JsonPrimitive(it.reason)) }
    })

    /** Why the restore stopped, as the tool says it. */
    private fun stopped(stop: RestoreStop): CliError = when (stop) {
        RestoreStop.ItemUnreadable -> CliError("an item in the backup does not read as an item: nothing was written")
        is RestoreStop.RoomCheckFailed -> CliError(
            "the account's space is checked on a fresh sync, which did not complete (${code(stop.why)}): nothing was written. Run the command again",
        )
        RestoreStop.NoPersonalVault -> CliError("this account has no personal vault in force")
        // These two say what is true whether or not anything reached the server.
        is RestoreStop.BatchRefused -> CliError("batch ${stop.batch} of “${stop.vaultName}” is not confirmed as stored in the account: ${stop.why?.let(::code) ?: "bad_item"} (run the same command again to resume)")
        is RestoreStop.AttachmentKeyUnopenable -> CliError("the restore plan's key for attachment “${stop.name}” does not open as this account's: nothing uploaded")
        is RestoreStop.AttachmentUnreadable -> CliError("attachment “${stop.name}” in the file does not open: ${stop.code}")
        is RestoreStop.AttachmentWrongSize -> CliError("attachment “${stop.name}” is not the size the file names: nothing uploaded")
        is RestoreStop.AttachmentRefused -> CliError("attachment “${stop.name}” is not confirmed as stored in the account: ${code(stop.why)} (run the same command again to resume)")
        is RestoreStop.OtherVaultAnswered -> CliError("the vault log answered another vault (${stop.answered}) for “${stop.name}”: nothing restored into it")
        is RestoreStop.VaultNotCreated -> CliError("could not recreate “${stop.name}”: ${stop.code}")
        is RestoreStop.VaultNotConfirmed -> CliError("the server did not confirm “${stop.name}” yet: run the same command again to resume (it keeps vault id ${stop.vaultId}, so no second vault is made)")
        is RestoreStop.KeyNotAdopted ->
            if (stop.refusal != null) CliError("the key of “${stop.name}” was not adopted (${stop.refusal}): nothing restored into it; run the same command again to resume")
            else CliError("the key of “${stop.name}” was not adopted (${stop.other}): nothing restored into it")
    }

    private companion object {
        /** What the account holds changed between the preview and the run: nothing was sent. */
        const val CHANGED = "what this account holds changed after the preview was made: nothing was sent; run the command again for what is left now"

        /** Ids given with `--vaults` that are no vault of the file, each as it was given, in quotes, parted by commas. */
        fun vaultsNotInFile(ids: List<String>) = fill(VAULTS_NOT_IN_FILE, ids.joinToString(", ") { "“$it”" })

        /** [vaultsNotInFile]'s line: `{0}` the ids. */
        const val VAULTS_NOT_IN_FILE =
            "Not among this backup's vaults, as given with --vaults: {0}. " +
            "Nothing was restored, and nothing of the backup was sent or written."

        /** The file's id is not the form an andvari app writes: refused before any record is read or written. */
        const val FILE_ID_REFUSED =
            "This file is refused: the id it carries is not in the form every andvari app writes. " +
            "Nothing was read or written."

        // What a file leaves out, one line per kind: `{0}` the count, two or more; the lines for one carry no count slot.
        const val LEFT_OUT_VAULTS_TWICE = "Left out, as the file names their id twice: {0} vaults."
        const val LEFT_OUT_ITEMS_TWICE = "Left out, as the file names their id twice: {0} items."
        const val LEFT_OUT_ITEMS_UNDER_NO_VAULT = "Left out, in no vault the file lists: {0} items."
        const val LEFT_OUT_FILES_UNDER_NO_ITEM = "Left out, of no item the file lists: {0} attached files."

        // One attached file's entry left out: `{0}` the item's name as the file gives it, `{1}` the file's.
        const val FILE_LEFT_OUT_DUPLICATE = "“{1}” is listed twice on “{0}” in the backup, so it isn't restored."
        const val FILE_LEFT_OUT_OTHER_VAULT = "“{1}” on “{0}” is also listed under an item in another vault in the backup, so it isn't restored."
        const val FILE_LEFT_OUT_NOT_NAMED_BY_ITEM = "A file stored with “{0}” in the backup isn't listed on that item, so it isn't restored."
        const val FILE_LEFT_OUT_NO_SECTION = "The backup doesn't hold the contents of “{1}” on “{0}”, so it isn't restored."
        const val FILE_LEFT_OUT_NO_SECTION_NO_NAME = "The backup doesn't hold the contents of a file on “{0}”, so it isn't restored."
        const val FILE_LEFT_OUT_UNREADABLE_SECTION = "“{1}” on “{0}” is damaged in the backup and can't be read, so it isn't restored."
        const val FILE_LEFT_OUT_UNREADABLE_SECTION_NO_NAME = "A file on “{0}” is damaged in the backup and can't be read, so it isn't restored."
        const val FILE_LEFT_OUT_ALREADY_RESTORED = "“{1}” on “{0}” is in this backup but isn't restored, because “{0}” was already restored without it. If you still have the file, add it to “{0}” yourself."
        const val FILE_LEFT_OUT_ALREADY_RESTORED_NO_NAME = "A file on “{0}” is in this backup but isn't restored, because “{0}” was already restored without it. If you still have that file, add it to the item yourself."

        /** An item the file gives no name: these words take the whole quoted slot of its name, quotes included. */
        const val UNTITLED_ITEM = "an item with no name"

        /** In a damaged-part or already-restored line, an item the file gives no name: its quoted slot, then each later one. */
        const val ITEM_NO_NAME = "an item with no name"
        const val THAT_ITEM = "that item"

        // A passkey a file not of this account brings in: `{0}` the item's name as the file gives it, `{1}` the site id.
        const val PASSKEY_FROM_ANOTHER_ACCOUNT = "“{0}” brings a passkey for {1}. This backup is from another account, or from this account at a server address it has since moved from. Whoever made it may still have that passkey."
        const val PASSKEY_FROM_NO_ACCOUNT = "“{0}” brings a passkey for {1}. This backup doesn't say which account made it, and whoever made it may still have that passkey."

        // A passkey a restore leaves out, as the vault already holds its credential id (a file of any account): `{0}` the
        // item's name as the file gives it, `{1}` the site id.
        const val PASSKEY_VAULT_HAS_ONE = "“{0}” in this backup brings a passkey for {1}, but your vault already has one there. Your vault's own passkey is kept, and the one in the backup isn't restored."

        /** The subject of a passkey line for an item the file gives no name: these words take its whole quoted slot. */
        const val PASSKEY_ITEM_NO_NAME = "An item with no name"
        const val LEFT_OUT_SECTIONS_UNNAMED = "Not read, as nothing in the file names them: {0} parts of the file."
        const val LEFT_OUT_VAULTS_TWICE_ONE = "Left out, as the file names its id twice: 1 vault."
        const val LEFT_OUT_ITEMS_TWICE_ONE = "Left out, as the file names its id twice: 1 item."
        const val LEFT_OUT_ITEMS_UNDER_NO_VAULT_ONE = "Left out, in no vault the file lists: 1 item."
        const val LEFT_OUT_FILES_UNDER_NO_ITEM_ONE = "Left out, of no item the file lists: 1 attached file."
        const val LEFT_OUT_SECTIONS_UNNAMED_ONE = "Not read, as nothing in the file names it: 1 part of the file."
    }
}

/**
 * A restore's records as files of the tool's home, owner-only (`<name>.json`). A name that is not made of lower-case
 * letters, digits and hyphens is refused here, before any path is made of it, whatever the caller checked before.
 */
class RecordFiles(private val dir: File) : RestoreRecords {
    private fun file(name: String): File {
        if (!BackupRestore.safeRecordName(name)) throw CliError("not a restore record's name: nothing was read or written")
        return File(dir, "$name.json")
    }

    override fun read(name: String): String? = file(name).takeIf { it.isFile }?.readText()

    override fun replace(name: String, text: String) = OwnerOnlyFile(file(name)).replace(text)

    override fun remove(name: String) {
        file(name).delete()
    }
}
