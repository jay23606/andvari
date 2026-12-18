package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.CalendarDay
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemRefusal
import io.silencelen.andvari.core.client.items.VaultClosedReason
import io.silencelen.andvari.core.client.items.Written
import kotlinx.datetime.TimeZone

/**
 * What the vault's content says. The sentences the old controller and `HouseholdCopy` said are kept word for word
 * (several are pinned byte-equal with the web client); they are copied here, not referenced, because those files go
 * with the old stack. A sentence marked NEW has no old twin: the old stack had no such state.
 */
object ContentCopy {
    // ---- kept word for word ----

    const val UNREACHABLE = "Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again."
    const val SOMETHING_WENT_WRONG = "Something went wrong — please try again."
    const val SERVER_PROBLEM = "The server had a problem answering — try again in a moment."
    const val SESSION_EXPIRED = "Session expired — sign in again."
    const val TOO_MANY_REQUESTS = "Too many requests — please wait a bit and try again."
    const val UPGRADE_REQUIRED = "This andvari server requires a newer version of the app — update andvari, then try again."
    const val SAVE_OFFLINE = "Offline — your save is queued and will finish when you're connected."
    const val SAVE_FAILED_OFFLINE = "Offline — this couldn't be saved. Try again when you're connected."
    const val SAVE_REJECTED_ATTACHMENT = "The server refused this save — an attachment it references is no longer there. Remove that attachment, then save again."
    const val SAVE_FAILED = "Could not save — try again."
    const val ITEM_CHANGED_VAULTS = "This item changed vaults; reopen it."
    const val NO_PERSONAL_VAULT = "Choose a vault for this item."
    const val SYNC_OFFLINE = "Can't reach the server right now — showing what's synced on this device."
    const val SYNC_FAILED = "Sync didn't finish — please try again."
    const val SYNCED = "Synced."
    const val NAME_REQUIRED = "Give the login a name."
    const val CARD_NAME_REQUIRED = "Give the card a name."
    const val NOTE_NAME_REQUIRED = "Give the note a name."
    const val TOTP_INVALID = "That one-time code key isn't valid base32 or an otpauth:// link."
    const val ITEM_GONE = "This item is no longer here."
    const val CARD_EXPIRY_INVALID = "That expiry date can't be read. Use a month and a year, like 07 and 2031."
    const val CARD_NUMBER_TOO_LONG = "A card number has at most 19 digits. Check the number."
    const val CARD_NUMBER_UNUSUAL = "This number doesn't pass the usual check for card numbers. You can still save it."
    const val READ_ONLY = "You can only view this vault, so this can't be changed here."
    const val VAULT_NOT_WRITABLE = "You can't add items to that vault."
    const val MOVE_DENIED = "You don't have permission to add items to that vault, so nothing was moved."
    const val MOVE_CHANGED = "This item changed while it was being moved. Review it and try again."
    /** A copy not confirmed where the press that made it is not known here ([forRefusal]): it names no press. */
    const val MOVE_RETRY = "That didn't finish. Try again: it won't make a duplicate."

    /** A copy of one item into another vault that did not finish: the same press again replays the same ids. */
    const val MOVE_RETRY_COPY = "That didn't finish. Press Copy here again: it won't make a duplicate."

    /** A move of one item into another vault that did not finish: the same press again replays the same ids. */
    const val MOVE_RETRY_MOVE = "That didn't finish. Press Move here again: it won't make a duplicate."

    /** A copy of a vault's items into the personal vault that did not finish: the same press again reuses the plan of the copy not confirmed. */
    const val MOVE_RETRY_COPY_TO_PERSONAL = "That didn't finish. Press Copy its items to your personal vault again: it won't make a duplicate."

    /**
     * NEW, draft words until approved ones replace them: a move of a login with a passkey out of the personal vault,
     * refused before anything was written (spec 08 §10, [ItemRefusal.PASSKEY_STAYS_MOVE]).
     */
    const val PASSKEY_STAYS_MOVE = "This login has a passkey, and passkeys stay in your personal vault, so it can't be moved to another vault. Keep it where it is, or add a new login for the same site in the other vault."

    /**
     * NEW, draft words until approved ones replace them: the same for a copy, and for a copy out of a held vault
     * ([ItemRefusal.PASSKEY_STAYS_COPY]).
     */
    const val PASSKEY_STAYS_COPY = "This login has a passkey, and passkeys stay in your personal vault, so it can't be copied to another vault. You can add a new login for the same site in the other vault."

    /** The line for a copy or move of one item that did not finish, naming the press: a move when [move], else a copy. */
    fun moveRetry(move: Boolean): String = if (move) MOVE_RETRY_MOVE else MOVE_RETRY_COPY
    const val TRASH_RESTORED = "Item restored."

    /** A restore from the trash that left one file out: the server no longer holds it for this account (`403 no_grant`). */
    const val TRASH_RESTORED_FILES_LEFT_OUT_ONE = "The item is restored, but 1 attached file was left out: the server no longer holds it for you."

    /** The same with several files left out, {0} their number. */
    const val TRASH_RESTORED_FILES_LEFT_OUT_MANY = "The item is restored, but {0} attached files were left out: the server no longer holds them for you."

    /** What a restore from the trash says: [TRASH_RESTORED], or, where it left [leftOut] files out, how many. */
    fun trashRestored(leftOut: Int): String = when {
        leftOut <= 0 -> TRASH_RESTORED
        leftOut == 1 -> TRASH_RESTORED_FILES_LEFT_OUT_ONE
        else -> fillText(TRASH_RESTORED_FILES_LEFT_OUT_MANY, number(leftOut))
    }

    /**
     * A restore from the server's trash that left out files the deleted item named and the server no longer holds (an
     * older server removed them when it deleted the item): {0} the item's name. Only where the item named exactly one
     * file and it was left out.
     */
    const val TRASH_RESTORED_WITHOUT_FILE_ONE = "Restored “{0}” without its attached file: it was removed when the item was deleted."

    /** The same in every other case, {1} how many of its files were left out. */
    const val TRASH_RESTORED_WITHOUT_FILES_MANY = "Restored “{0}” without {1} of its attached files: they were removed when the item was deleted."

    /**
     * What a restore from the server's trash says that left out [leftOut] of the [named] files the deleted item named,
     * by the item's name [itemName]: the one-file form only where the item named one file and it was left out.
     */
    fun trashRestoredWithoutFiles(itemName: String?, leftOut: Int, named: Int): String =
        if (named == 1 && leftOut == 1) fillText(TRASH_RESTORED_WITHOUT_FILE_ONE, trashItem(itemName))
        else fillText(TRASH_RESTORED_WITHOUT_FILES_MANY, trashItem(itemName), number(leftOut))
    const val TRASH_PURGED = "Item deleted for good."
    /** A deleted shared vault whose name this device cannot read (it holds no key for it). */
    const val DELETED_VAULT_UNNAMED = "Shared vault"
    const val TRASH_GONE = "That item is no longer in the trash. Open the trash again."
    const val TRASH_UNREADABLE = "No readable version of this item is left, so it can only be deleted for good."

    /** NEW: the server's deleted-items list did not come to an end ([io.silencelen.andvari.core.client.items.ItemTransport.TRASH_INCOMPLETE]). */
    const val TRASH_LIST_INCOMPLETE = "andvari couldn't load the whole trash from the server, so it isn't shown. Try again later, and tell the server's admin if it keeps happening."
    const val TRASH_EXPLANATION = "Deleted items are kept for 30 days, then removed automatically. " +
        "Restoring an item brings its attached files back too." +
        " \"Delete forever\" removes one now."
    const val HISTORY_GONE = "That version is no longer listed. Open the history again."
    const val VERSION_RESTORED = "Restored that version. The one it replaced is in the history."
    const val FILE_GONE = "This file is no longer in the item."
    const val FILE_READ_FAILED = "Couldn't read that file — try choosing it again."
    val FILE_TOO_LARGE_TO_OPEN =
        "This file is larger than ${io.silencelen.andvari.core.app.AttachmentRules.size(io.silencelen.andvari.core.app.AttachmentRules.MAX_FILE_BYTES)}, more than this app opens. Open it in andvari on a computer."
    const val STALE_META ="This vault changed somewhere else — reload and try the rename again."
    const val NOT_VAULT_OWNER = "Only the vault's owner can do that."

    /** `quota_exceeded` (spec 03 §14.4): the shared vaults' approved line ([io.silencelen.andvari.core.app.CopyKey.OWNER_OUT_OF_SPACE]). */
    const val OUT_OF_SPACE = "This vault's owner is out of space on this server."

    /**
     * A large copy the check before it stopped ([SpaceVerdict.NOT_ENOUGH]): the approved refusal line, then which limit and by
     * how much ([SpaceCheck.line]). It starts with [OUT_OF_SPACE], so [isOutOfSpace] reads it as a refusal for space.
     */
    fun outOfSpace(check: SpaceCheck): String = OUT_OF_SPACE + (check.line?.let { " " + it.english } ?: "")

    /** A failure sentence that is a refusal for space, whichever line about whose space follows it. */
    fun isOutOfSpace(message: String): Boolean = message.startsWith(OUT_OF_SPACE)
    const val WRONG_VAULT_NOTICE = "The server sent an item under the wrong vault. andvari kept the item where it was and ignored the other copy. Tell your admin — the server may be misbehaving."
    const val BAD_ID_NOTICE = "The server sent records with malformed ids. andvari ignored them and kept your vaults as they were. Tell your admin — the server may be misbehaving."

    // ---- NEW: states the old stack did not have ----

    /** NEW. Design §4.4: the server's card chain forked on this device; the vault is readable and nothing can be saved. */
    const val SERVER_STOPPED = "This server is stopped on this device, so nothing can be saved. What you see is this device's copy."

    /** NEW. Spec 05 T1: a sync answered with an older state than this device has seen. */
    const val ROLLBACK = "The server sent an older copy of your vault than this device has already seen, so andvari kept what it has. Tell your admin — the server may be misbehaving."

    /**
     * NEW: changes a lock overtook before this device kept them ([UnsavedAtLock]).
     * [names] are the items whose save was lost, one entry per item (already cut to a label; blank for an item with no
     * name): two items of the same name are two changes. [importKept] and [importLost] what an import the lock stopped
     * came to.
     */
    fun unsavedAtLock(names: List<String>, importKept: Int, importLost: Int): String {
        val parts = ArrayList<String>()
        if (names.isNotEmpty()) {
            val shown = names.take(3).map { if (it.isBlank()) Slot("an item with no name", named = false) else said(it) }
            val more = names.size - shown.size
            parts += when {
                more > 0 -> fillNames(CopyKey.UNSAVED_AT_LOCK_MORE, shown[0], shown[1], shown[2], number(more))
                shown.size == 3 -> fillNames(CopyKey.UNSAVED_AT_LOCK_THREE, shown[0], shown[1], shown[2])
                shown.size == 2 -> fillNames(CopyKey.UNSAVED_AT_LOCK_TWO, shown[0], shown[1])
                else -> fillNames(CopyKey.UNSAVED_AT_LOCK_ONE, shown[0])
            }
        }
        if (importLost > 0) {
            // [importKept] can be 1: a batch the server refuses as too large is split, and single items land on their own.
            parts += when {
                importKept == 1 && importLost == 1 -> fillNames(CopyKey.LOCK_CUT_IMPORT_KEPT_ONE_LOST_ONE)
                importKept == 1 -> fillNames(CopyKey.LOCK_CUT_IMPORT_KEPT_ONE_LOST_MANY, number(importLost))
                importLost == 1 -> fillNames(CopyKey.LOCK_CUT_IMPORT_KEPT_MANY_LOST_ONE, number(importKept))
                else -> fillNames(CopyKey.LOCK_CUT_IMPORT_KEPT_MANY_LOST_MANY, number(importKept), number(importLost))
            }
        }
        return parts.joinToString(" ")
    }

    /**
     * NEW: [count] saves a lock overtook in an earlier run of the app, told from the record at rest, which keeps their
     * number and no name ([UnsavedAtLock]).
     */
    fun unsavedAtRest(count: Int): String =
        if (count == 1) fillNames(CopyKey.UNSAVED_AT_REST_ONE) else fillNames(CopyKey.UNSAVED_AT_REST, number(count))

    /**
     * An import cut short with nothing of it kept to send: [saved] items are on the server and [notSaved] are not, and
     * those are not sent later. [why] the refusal's own sentence when the import cannot simply be tried again (it comes
     * first), null when Retry imports the rest. Null when [saved] or [notSaved] is 0: the plain line says it then.
     */
    fun importStopped(saved: Int, notSaved: Int, why: String?): String? {
        if (saved <= 0 || notSaved <= 0) return null
        val counts = when {
            saved == 1 && notSaved == 1 -> fillNames(CopyKey.IMPORT_STOPPED_SAVED_ONE_NOT_ONE)
            saved == 1 -> fillNames(CopyKey.IMPORT_STOPPED_SAVED_ONE_NOT_MANY, number(notSaved))
            notSaved == 1 -> fillNames(CopyKey.IMPORT_STOPPED_SAVED_MANY_NOT_ONE, number(saved))
            else -> fillNames(CopyKey.IMPORT_STOPPED_SAVED_MANY_NOT_MANY, number(saved), number(notSaved))
        }
        return if (why != null) "$why $counts" else counts + " " + fillNames(CopyKey.IMPORT_RETRY_THE_REST)
    }

    /**
     * What a save or a deletion kept on this device to be sent later says ([Written.waits]): no answer is the queued line,
     * and a refusal for now says why it waits and when it goes. Null when it was not kept (it reached the server).
     */
    fun kept(how: io.silencelen.andvari.core.client.items.Written): String? = when (how) {
        io.silencelen.andvari.core.client.items.Written.APPLIED -> null
        io.silencelen.andvari.core.client.items.Written.QUEUED -> SAVE_OFFLINE
        io.silencelen.andvari.core.client.items.Written.KEPT_SESSION_ENDED -> fillNames(CopyKey.SAVE_KEPT_SESSION_ENDED)
        io.silencelen.andvari.core.client.items.Written.KEPT_TOO_MANY_REQUESTS -> fillNames(CopyKey.SAVE_KEPT_TOO_MANY)
        io.silencelen.andvari.core.client.items.Written.KEPT_SERVER_FAULT -> fillNames(CopyKey.SAVE_KEPT_SERVER_FAULT)
        io.silencelen.andvari.core.client.items.Written.KEPT_VERSIONS_REFUSED -> fillNames(CopyKey.SAVE_KEPT_VERSIONS_REFUSED)
        io.silencelen.andvari.core.client.items.Written.KEPT_RESEAL_REFUSED -> fillNames(CopyKey.SAVE_KEPT_RESEAL_REFUSED)
    }

    /**
     * NEW (placeholder). An import that is done, [n] items added to [vault], whose items the list shows only after the
     * next sync (the last pull got no answer): it says when they show, and not to import the file again before then.
     */
    fun importDoneListedLater(n: Int, vault: String): String {
        val into = if (vault.isBlank()) Slot("a vault", named = false) else Slot(vault, named = true)
        return if (n == 1) fillNames(CopyKey.IMPORT_DONE_LISTED_LATER_ONE, into) else fillNames(CopyKey.IMPORT_DONE_LISTED_LATER, number(n), into)
    }

    /** [importDoneListedLater] for an import the server took only part of: [n] the rows it took; the refused rows' line follows. */
    fun importDoneListedLaterSomeRefused(n: Int, vault: String): String {
        val into = if (vault.isBlank()) Slot("a vault", named = false) else Slot(vault, named = true)
        return if (n == 1) fillNames(CopyKey.IMPORT_DONE_LISTED_LATER_SOME_REFUSED_ONE, into)
        else fillNames(CopyKey.IMPORT_DONE_LISTED_LATER_SOME_REFUSED, number(n), into)
    }

    /** An import cut short whose [kept] items wait on this device, sent later as [how] says ([Written.keptFor]). */
    fun importKept(kept: Int, how: io.silencelen.andvari.core.client.items.Written): String =
        if (how == io.silencelen.andvari.core.client.items.Written.KEPT_SESSION_ENDED) counted(kept, CopyKey.IMPORT_KEPT_UNTIL_SIGN_IN_ONE, CopyKey.IMPORT_KEPT_UNTIL_SIGN_IN_MANY)
        else counted(kept, CopyKey.IMPORT_KEPT_ONE, CopyKey.IMPORT_KEPT_MANY)

    /** A number in a slot: plain words, never quoted. */
    private fun number(n: Int) = Slot(n.toString(), named = false)

    /** [one] when [n] is 1, else [many] with {0} the number. */
    private fun counted(n: Int, one: CopyKey, many: CopyKey) = if (n == 1) fillNames(one) else fillNames(many, number(n))

    /**
     * Restores ([restored] true) and deletes for good the server answered as done that the next read of the trash shows
     * did not happen, by the item's name where this device knows it (null: it does not).
     */
    fun trashNotDone(missed: List<Pair<Boolean, String?>>): String = missed.joinToString(" ") { (restored, name) ->
        fillNames(if (restored) CopyKey.TRASH_RESTORE_NOT_DONE else CopyKey.TRASH_PURGE_NOT_DONE, trashItem(name))
    }

    /** Items restored or deleted for good here that a later deletion put in the trash again, by name where known. */
    fun trashInAgain(names: List<String?>): String = names.joinToString(" ") { fillNames(CopyKey.TRASH_IN_AGAIN, trashItem(it)) }

    /**
     * The notice after a restore of [kind] of the item named [name] that named [filesNamed] files, of which [filesLeftOut]
     * were left out; null when none was. The one-file form only where the restore named one file and it was left out. A
     * restore from the trash has one line only, the trash's own ([trashRestoredWithoutFiles]).
     */
    fun restoreLeftOut(kind: RestoreKind, name: String?, filesNamed: Int, filesLeftOut: Int): String? {
        if (filesLeftOut < 1) return null
        val one = filesNamed == 1 && filesLeftOut == 1
        return when (kind) {
            RestoreKind.TRASH -> trashRestoredWithoutFiles(name, filesLeftOut, filesNamed)
            RestoreKind.VERSION -> fillNames(if (one) CopyKey.VERSION_RESTORE_FILE_LEFT_OUT else CopyKey.VERSION_RESTORE_FILES_LEFT_OUT, trashItem(name), number(filesLeftOut))
        }
    }

    private fun trashItem(name: String?): Slot = when {
        name == null -> Slot("an item", named = false)
        name.isBlank() -> Slot("an item with no name", named = false)
        else -> Slot(ItemText.label(name), named = true)
    }

    /** What goes into one slot of a sentence: a name someone chose ([named]), or the plain words that stand where none is known. */
    internal class Slot(val text: String, val named: Boolean)

    private fun said(text: String) = Slot(text, named = true)

    /**
     * Fills [key]'s slots where some hold names. A sentence that has its words quotes a name's slot itself (“{0}”), so a
     * name goes in as it is and is quoted once, by the sentence. Where no name is known, the plain words stand there and
     * the sentence's quotes around that slot go: "an item with no name" is not a name to quote. A key still in draft
     * text has no quotes in its gloss, and both kinds go in as they are. One pass over the template, as
     * [CopyKey.fill] makes it, so a name that itself reads "{0}" is copied and never filled in again.
     */
    internal fun fillNames(key: CopyKey, vararg slots: Slot): String = fillText(key.english, *slots)

    /** [fillNames] over a template made of a key's words, a part of them swapped for another key's. */
    internal fun fillText(t: String, vararg slots: Slot): String {
        val out = StringBuilder(t.length + 32)
        var i = 0
        while (i < t.length) {
            val quoted = t[i] == '“' && i + 1 < t.length && t[i + 1] == '{'
            val open = if (quoted) i + 1 else i
            val close = if (t[open] == '{') t.indexOf('}', open) else -1
            val slot = (if (close > open + 1) t.substring(open + 1, close).toIntOrNull() else null)?.let { slots.getOrNull(it) }
            if (slot == null) {
                out.append(t[i])
                i++
                continue
            }
            val closed = quoted && close + 1 < t.length && t[close + 1] == '”'
            if (closed && !slot.named) {
                out.append(slot.text)
                i = close + 2
            } else {
                if (quoted) out.append('“')
                out.append(slot.text)
                i = close + 1
            }
        }
        return out.toString()
    }

    /**
     * What a lock cut short, one sentence ([LockCut.line]); SAVE and IMPORT are said by [unsavedAtLock]. One told from
     * the record at rest alone ([LockCut.named] false) is said without a name: by its counts (a save, an import), with
     * "a vault" (the copies of a vault's items), or by its kind.
     */
    fun lockCut(c: LockCut): String {
        if (!c.named) when (c.kind) {
            LockCutKind.SAVE -> return unsavedAtRest(c.total)
            LockCutKind.MOVE -> return fillNames(CopyKey.LOCK_CUT_MOVE_AT_REST)
            LockCutKind.ITEM_COPY -> return fillNames(CopyKey.LOCK_CUT_COPY_ITEM_AT_REST)
            LockCutKind.ITEM_DELETE -> return fillNames(CopyKey.LOCK_CUT_DELETE_AT_REST)
            LockCutKind.FILE -> return fillNames(CopyKey.LOCK_CUT_FILE_AT_REST)
            LockCutKind.RESTORE -> return fillNames(CopyKey.LOCK_CUT_RESTORE_AT_REST)
            LockCutKind.VERSION -> return fillNames(CopyKey.LOCK_CUT_VERSION_AT_REST)
            LockCutKind.EDIT -> return counted(maxOf(c.total, 1), CopyKey.LOCK_CUT_EDIT_AT_REST_ONE, CopyKey.LOCK_CUT_EDIT_AT_REST)
            LockCutKind.CSV_IMPORT, LockCutKind.VAULT_COPY, LockCutKind.PERSONAL_COPY, LockCutKind.ADDING -> Unit
        }
        fun q(s: String) = if (s.isBlank()) Slot("an item with no name", named = false) else Slot(s, named = true)
        fun v(s: String) = if (s.isBlank()) Slot("a vault", named = false) else Slot(s, named = true)
        fun f(s: String) = if (s.isBlank()) Slot("a file with no name", named = false) else Slot(s, named = true)
        return when (c.kind) {
            LockCutKind.SAVE -> unsavedAtLock(listOf(c.name), 0, 0)
            LockCutKind.CSV_IMPORT -> unsavedAtLock(emptyList(), c.done, c.total - c.done)
            LockCutKind.VAULT_COPY ->
                if (c.done == 1) fillNames(CopyKey.LOCK_CUT_COPY_ONE, v(c.name), v(c.target), number(c.total))
                else fillNames(CopyKey.LOCK_CUT_COPY, v(c.name), v(c.target), said(c.done.toString()), said(c.total.toString()))
            LockCutKind.PERSONAL_COPY ->
                if (c.done == 1) fillNames(CopyKey.LOCK_CUT_COPY_TO_PERSONAL_ONE, v(c.name), v(c.target), number(c.total))
                else fillNames(CopyKey.LOCK_CUT_COPY_TO_PERSONAL, v(c.name), v(c.target), said(c.done.toString()), said(c.total.toString()))
            LockCutKind.MOVE -> fillNames(CopyKey.LOCK_CUT_MOVE, q(c.name), v(c.target))
            LockCutKind.ITEM_COPY -> fillNames(CopyKey.LOCK_CUT_COPY_ITEM, q(c.name), v(c.target))
            LockCutKind.ITEM_DELETE -> fillNames(CopyKey.LOCK_CUT_DELETE, q(c.name))
            LockCutKind.FILE -> fillNames(CopyKey.LOCK_CUT_FILE, f(c.name))
            LockCutKind.RESTORE -> fillNames(CopyKey.LOCK_CUT_RESTORE, q(c.name))
            LockCutKind.VERSION -> fillNames(CopyKey.LOCK_CUT_VERSION, q(c.name))
            LockCutKind.EDIT -> fillNames(CopyKey.LOCK_CUT_EDIT, q(c.name))
            // A new item has no name: one or many, named or told from the record at rest, it reads the same.
            LockCutKind.ADDING -> counted(maxOf(c.total, 1), CopyKey.LOCK_CUT_NEW_ITEM, CopyKey.LOCK_CUT_NEW_ITEMS)
        }
    }

    /**
     * A save or upload refused for space (`quota_exceeded`): the approved line, then whose space it is, as the shared
     * vaults' rows say it (approved entries 27 and 28): [yours] for the personal vault and a vault this account owns.
     */
    fun outOfSpaceWhose(yours: Boolean): String =
        OUT_OF_SPACE + " " + (if (yours) CopyKey.OWNER_OUT_OF_SPACE_YOURS else CopyKey.OWNER_OUT_OF_SPACE_THEIRS).english

    /** NEW: a sync answer claimed the personal vault away; nothing changed. */
    const val PERSONAL_KEPT = "The server said your personal vault was taken away. A personal vault belongs to you alone and can't be removed, so andvari kept it on this device, unchanged. Tell your admin — the server may be misbehaving."

    /** NEW. Spec 03 §5 `denied`: the server refused this device's own changes in a vault that is still this account's. */
    fun denied(count: Int): String =
        if (count == 1) "The server refused one of your changes — your access to that vault may have changed. Reopen the item to see what it holds now."
        else "The server refused $count of your changes — your access to that vault may have changed. Reopen those items to see what they hold now."

    /** NEW. The vault is not open on this device (not accepted, removed, or never verified here). */
    const val VAULT_NOT_OPEN = "That vault isn't open on this device."

    /** NEW. A move whose copy landed and whose original could not be deleted. */
    const val SOURCE_KEPT = "The copy was made, but the original couldn't be deleted, so the item is in both vaults."

    /** NEW. Spec 02 §6: an attachment that failed its own checks. */
    const val ATTACHMENT_DAMAGED = "This attachment is damaged and can't be opened."

    // ---- moves, copies and the holding area ----

    const val VAULT_NAME_REQUIRED = "Give the vault a name."
    const val COPY_RUNNING = "Wait for the copy into your personal vault to finish first."

    /** The target vault of a move, by name, or the plain words ([CopyKey.NAME_THE_OTHER_VAULT]) when it cannot be read. */
    private fun targetVault(name: String?) = name?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot(CopyKey.NAME_THE_OTHER_VAULT.english, named = false)

    /** The vault an item is in, by name, or the plain words ([CopyKey.NAME_ITS_VAULT]). */
    private fun itsVault(name: String?) = name?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot(CopyKey.NAME_ITS_VAULT.english, named = false)

    /** An item of a move's lines, by name, or the plain words ([CopyKey.NAME_THIS_ITEM]) when it has none. */
    private fun movedItem(name: String?) = name?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot(CopyKey.NAME_THIS_ITEM.english, named = false)

    /** [target] null or blank: a vault whose name this device cannot read, said in plain words, unquoted. */
    fun moved(target: String?) = fillNames(CopyKey.ITEM_MOVED_TO, targetVault(target))
    fun copied(target: String?) = fillNames(CopyKey.ITEM_COPIED_TO, targetVault(target))
    fun copiedToPersonal(count: Int) = counted(count, CopyKey.COPIED_TO_PERSONAL_ONE, CopyKey.COPIED_TO_PERSONAL_MANY)

    /** NEW. A held vault's items copied out; [filesLeftOut] files the server no longer hands over. */
    fun copiedOutOfHeld(count: Int, filesLeftOut: Int) =
        counted(count, CopyKey.COPIED_OUT_OF_HELD_ONE, CopyKey.COPIED_OUT_OF_HELD_MANY) + filesNotHandedOver(filesLeftOut)

    /**
     * [VaultContent.bringHeldItemsInto] with files the server no longer handed over: said by this content, never silently.
     * [target] null or blank: a vault whose name this device cannot read, said as "a vault", unquoted.
     */
    fun broughtInto(target: String?, count: Int, filesLeftOut: Int): String {
        val into = target?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot("a vault", named = false)
        val line = if (count == 1) fillNames(CopyKey.BROUGHT_INTO_ONE, into) else fillNames(CopyKey.BROUGHT_INTO_MANY, number(count), into)
        return line + filesNotHandedOver(filesLeftOut)
    }

    private fun filesNotHandedOver(filesLeftOut: Int) =
        if (filesLeftOut == 0) "" else " " + counted(filesLeftOut, CopyKey.FILES_NOT_HANDED_OVER_ONE, CopyKey.FILES_NOT_HANDED_OVER_MANY)

    /** NEW. A move whose copy landed and whose original stayed; a name that cannot be read is said in plain words. */
    fun inBothVaults(name: String?, target: String?, source: String?) =
        fillNames(CopyKey.ITEM_IN_BOTH_VAULTS, movedItem(name), targetVault(target), itsVault(source))

    /**
     * An export saved (the old `ExportCopy` sentences, word for word when [folder] is named). A picker that names no
     * folder (Android's document picker) passes "" and the sentence leaves the folder out: "Saved “x.csv”: 3 logins…".
     */
    fun csvSaved(fileName: String, folder: String, logins: Int): String =
        exportSaved(fileName, folder, counted(logins, CopyKey.EXPORT_CSV_HOLDS_ONE, CopyKey.EXPORT_CSV_HOLDS_MANY))

    fun backupSaved(fileName: String, folder: String, items: Int, vaults: Int, files: Int): String {
        val i = Slot(counted(items, CopyKey.COUNT_ITEMS_ONE, CopyKey.COUNT_ITEMS_MANY), named = false)
        val v = Slot(counted(vaults, CopyKey.COUNT_VAULTS_ONE, CopyKey.COUNT_VAULTS_MANY), named = false)
        val holds = if (files > 0) {
            fillNames(CopyKey.EXPORT_BACKUP_HOLDS_FILES, i, v, Slot(counted(files, CopyKey.COUNT_FILES_ONE, CopyKey.COUNT_FILES_MANY), named = false))
        } else {
            fillNames(CopyKey.EXPORT_BACKUP_HOLDS, i, v)
        }
        return exportSaved(fileName, folder, holds)
    }

    /**
     * Follows [backupSaved], before the line on files left out: [unopened] items of the chosen vaults that this device
     * can't open (a newer item format, a vault whose key doesn't open here), which the file only lists. "" for none.
     */
    fun backupUnopened(unopened: Int): String =
        if (unopened <= 0) "" else " " + counted(unopened, CopyKey.EXPORT_BACKUP_UNOPENED_ONE, CopyKey.EXPORT_BACKUP_UNOPENED)

    /** "Saved “file” to folder: …", the folder left out where the picker names none. */
    private fun exportSaved(fileName: String, folder: String, holds: String): String {
        val what = Slot(holds, named = false)
        return if (folder.isBlank()) fillNames(CopyKey.EXPORT_SAVED, said(fileName), what)
        else fillNames(CopyKey.EXPORT_SAVED_TO, said(fileName), Slot(folder.trim(), named = false), what)
    }

    /** What a try says when an earlier try's copy is already in the target (the old `VaultMoves.alreadyCopiedLine`). */
    fun alreadyCopied(item: String?, target: String?, changedSince: Boolean): String =
        fillNames(if (changedSince) CopyKey.ITEM_ALREADY_COPIED_CHANGED else CopyKey.ITEM_ALREADY_COPIED, movedItem(item), targetVault(target))

    /** NEW. What this device keeps about unfinished moves could not be read: nothing was done. */
    const val MOVES_UNREADABLE =
        "andvari couldn't read what this device keeps about moves that did not finish, so nothing was moved or copied and nothing was changed. Try again in a moment."

    /** NEW. The kept saves with files could not be read: nothing was saved, removed or changed. */
    const val KEPT_SAVES_UNREADABLE =
        "andvari couldn't read the saves with files this device keeps, so nothing was saved and nothing kept was removed. Try again in a moment."

    /** NEW. The list of automatic saves (or the extensions' queue) could not be read. */
    const val SAVES_LIST_UNREADABLE =
        "andvari couldn't read the logins captured for it on this device, or its list of automatic saves, so nothing was saved, undone or removed. Try again in a moment."

    // ---- kept saves with files (the old `AttachmentCopy`, word for word) ----

    const val FILE_NOT_SET_ASIDE = "This file could not be set aside for the save. Try again."
    const val KEPT_SAVE_DONE = "A save with files that was cut short is done."
    const val KEPT_SAVES_DONE = "saves with files that were cut short are done."

    fun savedWithoutFiles(name: String, why: String) = fillNames(CopyKey.KEPT_SAVE_WITHOUT_FILES, said(name), said(why))

    fun savedLater(name: String) = fillNames(CopyKey.KEPT_SAVE_LATER, said(name))

    /** A kept save that could not be finished now, for [why]: one whose session the server ended waits for the next sign-in. */
    fun savedLater(name: String, why: ItemFailure): String =
        if (why is ItemFailure.Refused && Written.keptFor(why) == Written.KEPT_SESSION_ENDED) fillNames(CopyKey.KEPT_SAVE_LATER_SIGN_IN, said(name))
        else savedLater(name)

    /** NEW (placeholder). A change refused while this device's copy is being removed for the server's policy. */
    val COPY_BEING_REMOVED: String get() = fillNames(CopyKey.SAVE_COPY_BEING_REMOVED)

    /** NEW (placeholder). The state's line while this device's copy is being removed for the server's policy (not a refusal). */
    val REMOVING_LINE: String get() = fillNames(CopyKey.POLICY_COPY_BEING_REMOVED)

    /** The state's line while the removal's one try waits for the server's card to verify. */
    val REMOVAL_HELD_LINE: String get() = fillNames(CopyKey.POLICY_COPY_REMOVAL_HELD)

    /** The state's line while the removal waits because its run could not finish checking with the server. */
    val REMOVAL_UNCHECKED_LINE: String get() = fillNames(CopyKey.POLICY_COPY_REMOVAL_UNCHECKED)

    /** A change refused while the removal's one try waits for the server's card. */
    val COPY_REMOVAL_HELD: String get() = fillNames(CopyKey.SAVE_COPY_REMOVAL_HELD)

    /** A change refused while the removal waits to check with the server. */
    val COPY_REMOVAL_UNCHECKED: String get() = fillNames(CopyKey.SAVE_COPY_REMOVAL_UNCHECKED)

    /** The state's line of a removal owed for the server's policy, by why it waits. */
    fun removingLine(wait: PolicyRemovalWait): String = when (wait) {
        PolicyRemovalWait.RUNNING -> REMOVING_LINE
        PolicyRemovalWait.HELD -> REMOVAL_HELD_LINE
        PolicyRemovalWait.UNCHECKED -> REMOVAL_UNCHECKED_LINE
    }

    /** A change refused while a removal for the server's policy is owed, by why it waits. */
    fun removalRefusal(wait: PolicyRemovalWait): String = when (wait) {
        PolicyRemovalWait.RUNNING -> COPY_BEING_REMOVED
        PolicyRemovalWait.HELD -> COPY_REMOVAL_HELD
        PolicyRemovalWait.UNCHECKED -> COPY_REMOVAL_UNCHECKED
    }

    /** NEW (placeholder). A save already in the copy when its removal began: the policy's one try sends it (not "not made"). */
    val IN_POLICY_ATTEMPT: String get() = fillNames(CopyKey.SAVE_IN_POLICY_ATTEMPT)

    /** NEW (placeholder). A change into a shared vault whose deletion stands: refused on the device before anything is queued. */
    val VAULT_DELETED_READ_ONLY: String get() = fillNames(CopyKey.SAVE_VAULT_DELETED)

    /** NEW (placeholder). Caught logins the account could not open were removed: [n] of them, or an unknown number (n < 1). */
    fun capturesUnreadable(n: Int): String =
        if (n < 1) fillNames(CopyKey.CAPTURES_UNREADABLE_REMOVED)
        else counted(n, CopyKey.CAPTURES_UNREADABLE_REMOVED_ONE, CopyKey.CAPTURES_UNREADABLE_REMOVED_MANY)

    /** Caught logins removed because they waited 30 days unsaved: [n] of them (n of 1 or more). */
    fun capturesTooOld(n: Int): String = counted(n, CopyKey.CAPTURES_TOO_OLD_REMOVED_ONE, CopyKey.CAPTURES_TOO_OLD_REMOVED_MANY)

    /** NEW (placeholder). The reason a kept save is let go when a file set aside for it is no longer on this device. */
    val KEPT_FILE_NOT_ON_DEVICE: String get() = fillNames(CopyKey.KEPT_FILE_NOT_ON_DEVICE)

    /**
     * A kept save let go for good, for [why] (a sentence): it says that andvari stopped trying and names what was lost, the
     * new item ([newItem]) or the changes, and the [files] new files added with it.
     */
    fun keptSaveGivenUp(name: String, newItem: Boolean, files: Int, why: String): String =
        fillNames(
            if (newItem) CopyKey.KEPT_SAVE_GIVEN_UP_NEW else CopyKey.KEPT_SAVE_GIVEN_UP_EDIT,
            said(name), said(why), Slot(counted(files, CopyKey.COUNT_FILES_ONE, CopyKey.COUNT_FILES_MANY), named = false),
        )

    fun filesOnly(name: String, removalsNotKept: Boolean) =
        fillNames(if (removalsNotKept) CopyKey.KEPT_SAVE_FILES_ONLY_REMOVALS_KEPT else CopyKey.KEPT_SAVE_FILES_ONLY, said(name))

    /** Round-10 review 3: what an earlier version kept on this device and this one could not carry over, counted. */
    fun earlierRecords(count: Int) =
        (if (count == 1) "One thing an earlier version of andvari kept on this device" else "$count things an earlier version of andvari kept on this device") +
            " (a save with files that was cut short, a move that did not finish, or an entry in the list of automatic saves) could not be carried over to this version, so " +
            (if (count == 1) "it was" else "they were") + " removed. Check that your recent changes are there, and make again any that are missing."

    /** NEW. "Remove from this device" on a vault that is still open to this account. */
    const val STILL_YOURS = "This vault is still open to you. To stop having it, leave it under Shared vaults."

    /**
     * NEW. The holding area's line for a vault, by why it left (design §3.11). [addedAgain]: the account was added to it
     * again and this device holds an invitation it can answer now, so its copy does not open; the line then says so, with
     * the vault's name ([vaultName], the plain words where it is not known here) and the day, in place of the reason and
     * the kept-until sentence. The day is named in [zone], this device's time zone as the content hands it in.
     * [declinedAfterAccept]: the account left by its own decline's leave, which reached the server after the person
     * accepted; that line stands in place of "You left" or "Your access was removed".
     * [keepsUnsaved]: the copy holds changes not saved elsewhere, so it has no end date and the line names no day
     * ([CopyKey.HELD_KEPT_UNSAVED] in place of [CopyKey.HELD_KEPT_UNTIL], [CopyKey.HELD_ADDED_AGAIN_UNSAVED] in place of
     * [CopyKey.HELD_ADDED_AGAIN]); [expungeAtMs] is then not read.
     */
    fun heldLine(
        reason: String, expungeAtMs: Long, ownedHere: Boolean = false, addedAgain: Boolean = false, vaultName: String = "",
        zone: TimeZone = TimeZone.UTC, declinedAfterAccept: Boolean = false, keepsUnsaved: Boolean = false,
    ): String {
        if (addedAgain) {
            // The name comes from the server's invitation: one safe line, whatever a caller hands in (ItemText.label).
            val name = ItemText.label(vaultName)
            val vault = if (name.isEmpty()) Slot("a vault", named = false) else said(name)
            if (keepsUnsaved) return fillNames(CopyKey.HELD_ADDED_AGAIN_UNSAVED, vault)
            return fillNames(CopyKey.HELD_ADDED_AGAIN, vault, said(day(expungeAtMs, zone)))
        }
        val kept = said(if (keepsUnsaved) fillNames(CopyKey.HELD_KEPT_UNSAVED) else fillNames(CopyKey.HELD_KEPT_UNTIL, said(day(expungeAtMs, zone))))
        val key = when (reason) {
            // The account's own delete is never "its owner's": it is the owner.
            ItemNotice.DELETED -> if (ownedHere) CopyKey.HELD_DELETED_BY_YOU else CopyKey.HELD_DELETED_BY_OWNER
            ItemNotice.PURGED -> if (ownedHere) CopyKey.HELD_PURGED_BY_YOU else CopyKey.HELD_PURGED_BY_OWNER
            ItemNotice.LEFT -> if (declinedAfterAccept) CopyKey.HELD_DECLINED_AFTER_ACCEPT else CopyKey.HELD_LEFT
            else -> if (declinedAfterAccept) CopyKey.HELD_DECLINED_AFTER_ACCEPT else CopyKey.HELD_ACCESS_REMOVED
        }
        return fillNames(key, kept)
    }

    // ---- failures ----

    /** What the failure is about, for the one row that differs: no answer from the server. */
    enum class During { SAVE, SYNC, OTHER }

    /** The sentence for [why]; never raw server or exception text. */
    fun forFailure(why: ItemFailure, during: During): String = when (why) {
        is ItemFailure.Unreachable -> when (during) {
            During.SAVE -> SAVE_FAILED_OFFLINE
            During.SYNC -> SYNC_OFFLINE
            During.OTHER -> UNREACHABLE
        }
        is ItemFailure.Refused -> forRefusal(why.code, why.status, during)
        is ItemFailure.Rollback -> ROLLBACK
        ItemFailure.Halted -> SERVER_STOPPED
        is ItemFailure.NotAllowed -> forRefusal(why.reason)
        is ItemFailure.Denied -> denied(why.count)
        is ItemFailure.Corrupt -> if (why.what == io.silencelen.andvari.core.client.items.ItemTransport.TRASH_INCOMPLETE) TRASH_LIST_INCOMPLETE else ATTACHMENT_DAMAGED
    }

    /** This device refused before anything was sent. */
    fun forRefusal(reason: ItemRefusal): String = when (reason) {
        ItemRefusal.NO_PERSONAL_VAULT -> NO_PERSONAL_VAULT
        ItemRefusal.VAULT_NOT_OPEN -> VAULT_NOT_OPEN
        ItemRefusal.VAULT_READ_ONLY -> READ_ONLY
        ItemRefusal.ITEM_GONE -> ITEM_GONE
        ItemRefusal.ITEM_CHANGED_VAULTS, ItemRefusal.EDIT_UNBOUND -> ITEM_CHANGED_VAULTS
        ItemRefusal.ITEM_CHANGED -> MOVE_CHANGED
        ItemRefusal.COPY_DENIED -> MOVE_DENIED
        ItemRefusal.COPY_UNCONFIRMED -> MOVE_RETRY
        ItemRefusal.SOURCE_DELETE_DENIED -> SOURCE_KEPT
        ItemRefusal.BAD_ID -> SOMETHING_WENT_WRONG
        ItemRefusal.VAULT_CLOSED_FOR_WRITING -> closedForWriting(VaultClosedReason.DELETION_WAITING)
        ItemRefusal.PASSKEY_STAYS_MOVE -> PASSKEY_STAYS_MOVE
        ItemRefusal.PASSKEY_STAYS_COPY -> PASSKEY_STAYS_COPY
    }

    /** A change refused because the app interface closed the vault for writing on this device, for [reason]. */
    fun closedForWriting(reason: VaultClosedReason): String = when (reason) {
        VaultClosedReason.DELETION_WAITING -> CopyKey.VAULT_CLOSED_DELETION_WAITING.fill(emptyList())
        VaultClosedReason.DELETION_MAY_BE_WAITING -> CopyKey.VAULT_CLOSED_DELETION_MAY_BE_WAITING.fill(emptyList())
    }

    /** The server's refusal, by its code first and its status after (the item-plane rows of `HouseholdCopy.apiCopy`). */
    fun forRefusal(code: String, status: Int, during: During): String = when (code) {
        "unknown_attachment", "attachment_mismatch" -> SAVE_REJECTED_ATTACHMENT
        "vault_deleted" -> "This vault was deleted. The owner can restore it for a few more days."
        "vault_gone" -> "The restore window has passed — this vault's data has been erased."
        "vault_state_changed" -> "This vault changed since you tried that — reload and try again."
        "stale_meta" -> STALE_META
        "not_vault_owner" -> NOT_VAULT_OWNER
        "quota_exceeded" -> OUT_OF_SPACE
        "rate_limited" -> TOO_MANY_REQUESTS
        "upgrade_required" -> UPGRADE_REQUIRED
        else -> when {
            status == 426 -> UPGRADE_REQUIRED
            status == 401 -> SESSION_EXPIRED
            status == 403 -> "You don't have permission to do that."
            status == 404 -> "The server couldn't find that — it may have been removed on another device."
            status == 409 -> "That changed somewhere else — sync, then try again."
            status == 410 -> "That's no longer available — it may have expired or been removed."
            status == 413 -> "The server refused that upload — it may be too large, or storage may be full."
            status == 429 -> TOO_MANY_REQUESTS
            status >= 500 -> if (during == During.SYNC) SYNC_FAILED else SERVER_PROBLEM
            status == 400 -> "The server couldn't accept that request — try again, and update andvari if it keeps happening."
            during == During.SAVE -> SAVE_FAILED
            during == During.SYNC -> SYNC_FAILED
            else -> SOMETHING_WENT_WRONG
        }
    }

    // ---- notices ----

    /**
     * What a notice of the item engine says, and whether it is a warning. The kinds the old `LifecycleNoticeCopy` knew
     * keep its sentences; `withheld`, `purged`, `meta-replay` and `rollback` are NEW.
     */
    fun notice(n: ItemNotice): Pair<String, Boolean> {
        val name = if (n.vaultName.isBlank()) Slot("a vault", named = false) else Slot(n.vaultName, named = true)
        val count = n.count ?: 0
        return when (n.kind) {
            ItemNotice.DELETED -> Pair(
                fillNames(CopyKey.NOTICE_VAULT_DELETED, name) +
                    (if (count > 1) " " + fillNames(CopyKey.NOTICE_EDITS_KEPT_MANY, said(count.toString()))
                    else if (count == 1) " " + fillNames(CopyKey.NOTICE_EDITS_KEPT_ONE) else ""),
                false,
            )
            ItemNotice.PURGED -> Pair(fillNames(CopyKey.NOTICE_VAULT_PURGED, name), false)
            ItemNotice.REMOVED -> Pair(fillNames(CopyKey.NOTICE_ACCESS_REMOVED, name), false)
            ItemNotice.LEFT -> Pair(fillNames(CopyKey.NOTICE_LEFT, name), false)
            ItemNotice.RESTORED -> Pair(fillNames(CopyKey.NOTICE_RESTORED, name), false)
            ItemNotice.ITEM_BROUGHT_BACK -> Pair(
                if (count <= 1) fillNames(CopyKey.NOTICE_ITEM_BROUGHT_BACK_ONE, n.itemName?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot("an item", named = false), name)
                else fillNames(CopyKey.NOTICE_ITEM_BROUGHT_BACK_MANY, said(count.toString()), name),
                false,
            )
            ItemNotice.ITEM_DELETE_REFUSED -> Pair(deleteRefused(n), false)
            ItemNotice.WITHHELD -> Pair(fillNames(CopyKey.NOTICE_WITHHELD, name), true)
            // "…while the vault was deleted" only where it was: a vault the server took away with no verified reason, or
            // one the account is a member of again after a removal or a departure, has a line of its own.
            ItemNotice.REPLAY_DENIED -> Pair(
                if (n.reason == ItemNotice.DELETED) {
                    if (count == 1) fillNames(CopyKey.NOTICE_REPLAY_DENIED_ONE, name)
                    else fillNames(CopyKey.NOTICE_REPLAY_DENIED_MANY, said(count.toString()), name)
                } else {
                    if (count == 1) fillNames(CopyKey.NOTICE_REPLAY_DENIED_BACK_ONE, name)
                    else fillNames(CopyKey.NOTICE_REPLAY_DENIED_BACK_MANY, said(count.toString()), name)
                },
                false,
            )
            ItemNotice.WRITE_REJECTED -> Pair(writeRejected(count, name, n.reason), true)
            ItemNotice.WRITE_DENIED -> Pair(writeDenied(count, n.itemName, n.vaultName), true)
            ItemNotice.WRONG_VAULT -> Pair(WRONG_VAULT_NOTICE, true)
            ItemNotice.BAD_ID -> Pair(BAD_ID_NOTICE, true)
            ItemNotice.META_REPLAY -> Pair(
                "The server sent an older name for one of your vaults than this device has already seen, so andvari kept the newer one. Tell your admin — the server may be misbehaving.",
                true,
            )
            // Item rows below this device's mark; shown on its vault, so the forms without a vault.
            io.silencelen.andvari.core.client.items.ItemCounter.NOTICE_KIND ->
                io.silencelen.andvari.core.client.HouseholdCopy.itemReplayNotice(n.reason, n.setAside, n.count ?: 1, n.itemName)
            ItemNotice.ROLLBACK -> Pair(ROLLBACK, true)
            ItemNotice.PERSONAL_KEPT -> Pair(PERSONAL_KEPT, true)
            ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP ->
                conflictCopy(n)?.let { Pair(it, false) } ?: Pair(fillNames(CopyKey.NOTICE_SOMETHING_CHANGED, name), true)
            ItemNotice.CONFLICT_COPY_SAVED_OVER -> Pair(savedOver(n), false)
            else -> Pair(fillNames(CopyKey.NOTICE_SOMETHING_CHANGED, name), true)
        }
    }

    /**
     * A conflict copy's notice, its words chosen by the copy's road ([ItemNotice.road]): a push answer's, a flagged row's,
     * or the newer version this device held (held-newer), each road's words for its own. Null for any other road (a copy
     * whose road is not known is said as none of them, apart from a kept record that no longer opened, given up as
     * unreadable).
     */
    internal fun conflictCopy(n: ItemNotice): String? {
        val road = when (n.road) {
            ItemNotice.ROAD_PUSH -> PUSH_WORDS
            ItemNotice.ROAD_FLAGGED -> FLAGGED_WORDS
            ItemNotice.ROAD_HELD_NEWER -> HELD_NEWER_WORDS
            // A kept record that no longer opened: no road, vault or item is known.
            null -> return if (n.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && n.reason == ItemNotice.GIVEN_UP_UNREADABLE) fillNames(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_UNOPENED) else null
            else -> return null
        }
        val vault = if (n.vaultName.isBlank()) Slot("a vault", named = false) else Slot(n.vaultName, named = true)
        return when (n.kind) {
            ItemNotice.CONFLICT_COPY_WAITS -> copyWaits(n, road, vault)
            ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT -> copyLeftOut(n, road)
            ItemNotice.CONFLICT_COPY_GIVEN_UP -> if (road === HELD_NEWER_WORDS) copyGivenUpHeldNewer(n) else copyGivenUp(n, road === FLAGGED_WORDS)
            else -> null
        }
    }

    /**
     * The words of one road of conflict copies: the waiting notice's openings ([waitsOne] named, [waitsUnnamed], [waitsMany])
     * and the left-out notice's part that names the item ([prefix], or [prefixUnknown] where its name is not known).
     */
    private class RoadWords(val waitsOne: CopyKey, val waitsUnnamed: CopyKey, val waitsMany: CopyKey, val prefix: CopyKey, val prefixUnknown: CopyKey)

    private val PUSH_WORDS = RoadWords(
        CopyKey.NOTICE_CONFLICT_COPY_WAITS_ONE, CopyKey.NOTICE_CONFLICT_COPY_WAITS_UNNAMED, CopyKey.NOTICE_CONFLICT_COPY_WAITS_MANY,
        CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_UNKNOWN,
    )

    private val FLAGGED_WORDS = RoadWords(
        CopyKey.NOTICE_CONFLICT_COPY_WAITS_FLAGGED_ONE, CopyKey.NOTICE_CONFLICT_COPY_WAITS_FLAGGED_UNNAMED, CopyKey.NOTICE_CONFLICT_COPY_WAITS_FLAGGED_MANY,
        CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_FLAGGED, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_FLAGGED_UNKNOWN,
    )

    private val HELD_NEWER_WORDS = RoadWords(
        CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_UNNAMED, CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_MANY,
        CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER_UNKNOWN,
    )

    /** The waiting notice: the opening by road and count, then the closing by where the copies wait. */
    private fun copyWaits(n: ItemNotice, road: RoadWords, vault: Slot): String {
        val count = n.count ?: 1
        val item = n.itemName?.takeIf { it.isNotBlank() }
        val opener = when {
            count > 1 -> fillNames(road.waitsMany, said(count.toString()), vault)
            item != null -> fillNames(road.waitsOne, said(item), vault)
            else -> fillNames(road.waitsUnnamed, vault)
        }
        val tail = when {
            n.memoryOnly -> if (count > 1) CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_MANY else CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_ONE
            else -> if (count > 1) CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_MANY else CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE
        }
        // While the copy's last refusal is quota_exceeded, a second line says whose space is out.
        val full = when {
            n.reason != "quota_exceeded" -> ""
            n.spaceYours -> "\n" + fillNames(CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_YOURS)
            else -> "\n" + fillNames(CopyKey.NOTICE_CONFLICT_COPY_WAITS_FULL_THEIRS)
        }
        return opener + " " + fillNames(tail) + full
    }

    /** [names], each in curly quotes, joined as “a”, “b” and “c”. */
    private fun quotedList(names: List<String>): String =
        names.mapIndexed { i, s -> (if (i == 0) "" else if (i == names.lastIndex) " and " else ", ") + "“" + s + "”" }.joinToString("")

    /**
     * The left-out notice, said once per copy: files the server no longer holds, files that would not open, or both; the
     * part that names the item swapped for the road's own ([RoadWords.prefix]), and where its name is not known. One file:
     * its name, or the no-name form; several: every name only when every one is known, else the count-only form.
     */
    private fun copyLeftOut(n: ItemNotice, road: RoadWords): String? {
        val gone = n.fileNames.orEmpty()
        val unopened = n.unopenableNames.orEmpty()
        val total = gone.size + unopened.size
        if (total == 0) return null
        val known = (gone + unopened).all { it.isNotBlank() }
        val key = when {
            gone.isNotEmpty() && unopened.isNotEmpty() -> if (known) CopyKey.NOTICE_CONFLICT_COPY_JOINED else CopyKey.NOTICE_CONFLICT_COPY_JOINED_UNNAMED
            gone.isNotEmpty() -> when {
                total == 1 -> if (known) CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE else CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE_UNNAMED
                else -> if (known) CopyKey.NOTICE_CONFLICT_COPY_GONE_MANY else CopyKey.NOTICE_CONFLICT_COPY_GONE_MANY_UNNAMED
            }
            else -> when {
                total == 1 -> if (known) CopyKey.NOTICE_CONFLICT_COPY_UNOPENED_ONE else CopyKey.NOTICE_CONFLICT_COPY_UNOPENED_ONE_UNNAMED
                else -> if (known) CopyKey.NOTICE_CONFLICT_COPY_UNOPENED_MANY else CopyKey.NOTICE_CONFLICT_COPY_UNOPENED_MANY_UNNAMED
            }
        }
        val item = n.sourceName?.takeIf { it.isNotBlank() }
        val prefix = if (item != null) road.prefix else road.prefixUnknown
        val template = key.english.replace(CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX.english, prefix.english)
        val second = if (total == 1) (gone + unopened).single() else total.toString()
        return fillText(template, said(item ?: ""), said(second), said(quotedList(gone.ifEmpty { unopened })), said(quotedList(unopened)))
    }

    /**
     * The given-up notice, said once per copy: reader-only or unreadable with the pointer to the item's history (push) or
     * "Nothing is lost" (flagged); gone without either. [ItemNotice.count] above 1 takes the MANY forms.
     */
    private fun copyGivenUp(n: ItemNotice, flagged: Boolean): String? {
        val gone = n.reason == ItemNotice.GIVEN_UP_GONE
        val count = n.count ?: 1
        val item = n.itemName?.takeIf { it.isNotBlank() }
        if (count > 1) {
            val key = when {
                flagged -> if (gone) CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_MANY else CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_MANY
                else -> if (gone) CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_GONE_MANY else CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_MANY
            }
            return fillNames(key, said(count.toString()))
        }
        if (flagged) {
            return when {
                item != null -> fillNames(if (gone) CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_ONE else CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_ONE, said(item))
                gone -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN)
                else -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_UNKNOWN)
            }
        }
        var template = (if (gone) CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_GONE_ONE else CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_ONE).english
        if (item == null) {
            template = template.replace(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_NAMED.english, CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_NAMED_UNKNOWN.english)
                .replace(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_POINTER.english, CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_POINTER_UNKNOWN.english)
        }
        return fillText(template, said(item ?: ""))
    }

    /**
     * The saved-over notice ([ItemNotice.CONFLICT_COPY_SAVED_OVER]), said once per vault: [ItemNotice.count] above 1 takes
     * the MANY forms; one names the item as saved where its name is known. A vault with no name to show is left out of
     * the line, never said as "a vault".
     */
    private fun savedOver(n: ItemNotice): String {
        val count = n.count ?: 1
        val vault = n.vaultName.takeIf { it.isNotBlank() }?.let { Slot(it, named = true) }
        val item = n.itemName?.takeIf { it.isNotBlank() }
        return when {
            count > 1 && vault != null -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_MANY, said(count.toString()), vault)
            count > 1 -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_MANY_NO_VAULT, said(count.toString()))
            item != null && vault != null -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_ONE, said(item), vault)
            item != null -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_ONE_NO_VAULT, said(item))
            vault != null -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_UNNAMED, vault)
            else -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_SAVED_OVER_UNNAMED_NO_VAULT)
        }
    }

    /**
     * The refused-delete notice ([ItemNotice.ITEM_DELETE_REFUSED]), said once per vault: [ItemNotice.count] above 1 takes
     * the MANY forms; one names the item where its name is known. A vault with no name to show takes the forms without a
     * vault. The sync engine's twin is [io.silencelen.andvari.core.client.HouseholdCopy.itemDeleteRefusedNotice].
     */
    private fun deleteRefused(n: ItemNotice): String {
        val count = n.count ?: 1
        val vault = n.vaultName.takeIf { it.isNotBlank() }?.let { Slot(it, named = true) }
        val item = n.itemName?.takeIf { it.isNotBlank() }
        return when {
            count > 1 && vault != null -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_MANY, said(count.toString()), vault)
            count > 1 -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME, said(count.toString()))
            item != null && vault != null -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_ONE, said(item), vault)
            item != null -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME, said(item))
            vault != null -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_UNNAMED, vault)
            else -> fillNames(CopyKey.NOTICE_ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME)
        }
    }

    /**
     * The given-up notice of a copy of the newer version this device held, one per copy (its count is not read):
     * reader-only or unreadable, or its vault gone, each with the item named or not known.
     */
    private fun copyGivenUpHeldNewer(n: ItemNotice): String {
        val gone = n.reason == ItemNotice.GIVEN_UP_GONE
        val item = n.itemName?.takeIf { it.isNotBlank() }
        return when {
            item != null -> fillNames(if (gone) CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE else CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, said(item))
            gone -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE_UNKNOWN)
            else -> fillNames(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN)
        }
    }

    /**
     * The notice of [count] items whose change the server denied for good: each item shows the server's version again
     * and the changed version is kept on this device, not sent ([ItemNotice.WRITE_DENIED]): [CopyKey.NOTICE_WRITE_DENIED_ONE] names the item ([itemName]; "an item" where it is
     * not known), [CopyKey.NOTICE_WRITE_DENIED_MANY] counts them; both name the vault ([vaultName]).
     */
    fun writeDenied(count: Int, itemName: String?, vaultName: String): String {
        val vault = if (vaultName.isBlank()) Slot("a vault", named = false) else Slot(vaultName, named = true)
        return if (count <= 1) fillNames(CopyKey.NOTICE_WRITE_DENIED_ONE, itemName?.takeIf { it.isNotBlank() }?.let(::said) ?: Slot("an item", named = false), vault)
        else fillNames(CopyKey.NOTICE_WRITE_DENIED_MANY, said(count.toString()), vault)
    }

    private fun writeRejected(count: Int, vault: Slot, reason: String?): String {
        val (one, many) = when (reason) {
            "unknown_attachment", "attachment_mismatch" -> CopyKey.NOTICE_WRITE_REJECTED_ATTACHMENT_ONE to CopyKey.NOTICE_WRITE_REJECTED_ATTACHMENT_MANY
            "item_attachment_quota", "body_too_large" -> CopyKey.NOTICE_WRITE_REJECTED_TOO_LARGE_ONE to CopyKey.NOTICE_WRITE_REJECTED_TOO_LARGE_MANY
            else -> CopyKey.NOTICE_WRITE_REJECTED_ONE to CopyKey.NOTICE_WRITE_REJECTED_MANY
        }
        return if (count == 1) fillNames(one, vault) else fillNames(many, said(count.toString()), vault)
    }

    private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    /**
     * "November 19": the day of the instant [ms] in [zone]. A line of Recently removed names the day in this device's
     * time zone, which the content takes from its host ([ContentHost.timeZone]) and hands in; the default, UTC, is only
     * for callers that name no zone. Every [ms] has a day: a time beyond the years [CalendarDay] names is named by the
     * day of that range's end.
     */
    fun day(ms: Long, zone: TimeZone = TimeZone.UTC): String {
        val date = CalendarDay.of(ms, zone)
        return "${MONTHS[date.monthNumber - 1]} ${date.dayOfMonth}"
    }
}

/**
 * The line under an item's history ([ContentState.history]) when it has no earlier versions: its own key
 * ([CopyKey.ITEM_HISTORY_EMPTY]), never the empty vault's "Nothing here yet.". Null when there are versions to list.
 */
val io.silencelen.andvari.core.app.ItemHistoryView.emptyLine: CopyKey?
    get() = if (versions.isEmpty()) CopyKey.ITEM_HISTORY_EMPTY else null
