package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.net.NoAnswerKind

/** What an [ItemEngine] operation came to. A failure is always a value here, never a swallowed exception. */
sealed class ItemResult<out T> {
    data class Ok<T>(val value: T) : ItemResult<T>()
    data class Failed(val why: ItemFailure) : ItemResult<Nothing>()

    fun valueOrNull(): T? = (this as? Ok<T>)?.value
}

/** Why an operation did not complete. */
sealed class ItemFailure {
    /** No usable answer (offline, a timeout, a proxy's page). A write's outcome is unknown; queued rows stay queued. */
    data class Unreachable(val kind: NoAnswerKind) : ItemFailure()

    /** The server refused with [code] (spec 03 §0.1). For a write the server could never apply, [code] is its `rejected` reason. */
    data class Refused(val code: String, val status: Int, val retryAfterSeconds: Long? = null) : ItemFailure()

    /**
     * The server went backwards (spec 05 T1, spec 03 §4): a non-full answer below the cursor, or a full snapshot
     * nobody asked for. Nothing was applied and local state is kept.
     */
    data class Rollback(val unsolicitedFull: Boolean) : ItemFailure()

    /** The engine is halted for a fork of the origin's card chain (design §4.4): nothing was sent, accepted or written. */
    data object Halted : ItemFailure()

    /** This device refused before anything was sent. */
    data class NotAllowed(val reason: ItemRefusal) : ItemFailure()

    /**
     * The cycle completed, and the server DENIED [count] of this device's own writes in a vault that is still this
     * account's (a role change, spec 03 §5 `denied`): those rows were dropped for good. Never silent.
     */
    data class Denied(val count: Int) : ItemFailure()

    /** An attachment failed its own checks (spec 02 §6): a MAC, a truncation, a size that is not the ref's. */
    data class Corrupt(val what: String) : ItemFailure()
}

/**
 * [ItemEngine.versionDocForRestore] could not tell which files of the version the server still holds (no answer, or a
 * refusal other than `403 no_grant`): the restore stops and nothing is sent. [why] is the check's failure.
 */
class VersionRestoreStopped(val why: ItemFailure) : Exception("the version restore stopped before anything was sent")

enum class ItemRefusal {
    /** No personal vault is in force (design §5.3) and no destination was named: "Choose a vault for this item." */
    NO_PERSONAL_VAULT,

    /** The vault is not one this account may read now (not accepted, removed, never verified here). */
    VAULT_NOT_OPEN,

    /** The vault's status or this account's role forbids the write (design §3.6: frozen, failed, withheld, or a reader). */
    VAULT_READ_ONLY,

    /** The item is no longer here: removed, or its vault went away mid-edit. Never re-targeted. */
    ITEM_GONE,

    /** INV-EDIT, INV-SEAL (spec 02 §7.2): the item lives in another vault than the one named. "Reopen it." */
    ITEM_CHANGED_VAULTS,

    /** An edit did not name the vault its editor opened on. */
    EDIT_UNBOUND,

    /** A move's source changed since it was read: nothing was deleted. */
    ITEM_CHANGED,

    /** The destination denied the copy: the source is untouched. */
    COPY_DENIED,

    /** The copy could not be confirmed: nothing was moved. */
    COPY_UNCONFIRMED,

    /** The copy was made, and the source could not be deleted: the item is in both vaults. */
    SOURCE_DELETE_DENIED,

    /** An id that is not a canonical UUID. */
    BAD_ID,

    /**
     * The app interface closed the vault for writing on this device ([ItemEngine.markClosedForWriting], with a
     * [VaultClosedReason]): nothing is put into it or changed in it, and nothing was sealed. A copy out is allowed.
     */
    VAULT_CLOSED_FOR_WRITING,

    /**
     * Spec 08 §10: a move of a login whose typed passkey record would leave the personal vault for another vault.
     * Refused when it is planned, before anything is written; the source keeps its record.
     */
    PASSKEY_STAYS_MOVE,

    /** Spec 08 §10: the same for a copy, and for a copy out of a vault's held copy ([ItemEngine.bringHeldInto]). */
    PASSKEY_STAYS_COPY,
}

/** Why the app interface closed a vault for writing on this device ([ItemEngine.markClosedForWriting]). */
enum class VaultClosedReason {
    /** The vault's deletion (the last step of a move of everything) is signed and waits for the server. */
    DELETION_WAITING,

    /**
     * A change of the vault waits on this device that it cannot read (a frame that does not parse, or a kept record of
     * the move that cannot be read), and it may be the vault's signed deletion: this device cannot tell, so the vault is
     * closed as if it were, and the line says that it may be.
     */
    DELETION_MAY_BE_WAITING,
}

/** How a save or a delete ended. */
enum class Written {
    /** The server answered and the reconcile pull ran (or only that pull is missing; a later sync trues up). */
    APPLIED,

    /** The server was unreachable; the write sits in a DURABLE queue and [ItemEngine.items] already shows it. */
    QUEUED,

    /**
     * The server refused it for now because the session ended (`401`): the write sits in a DURABLE queue, already shown,
     * and goes at the next sign-in (design §4.4).
     */
    KEPT_SESSION_ENDED,

    /** The server asked this device to wait (`429`): the write sits in a DURABLE queue, already shown, and goes later by itself. */
    KEPT_TOO_MANY_REQUESTS,

    /** The server had a fault (`5xx`): the write sits in a DURABLE queue, already shown, and goes when the server answers again. */
    KEPT_SERVER_FAULT,

    /**
     * A put over an item changed in two places waits because the server refused (`403`) to let this device read the
     * item's earlier versions it goes above: the write sits in a DURABLE queue, already shown, and is tried again at later
     * syncs by itself.
     */
    KEPT_VERSIONS_REFUSED,

    /**
     * A put over an item changed in two places waits because its vault refused to seal it again above the item's earlier
     * versions: the write sits in a DURABLE queue, already shown, and is tried again at later syncs by itself.
     */
    KEPT_RESEAL_REFUSED,
    ;

    /** Not on the server yet: kept on this device to be sent later. */
    val waits: Boolean get() = this != APPLIED

    companion object {
        /**
         * How a write the failure [why] left in a DURABLE queue waits there: no answer, the session's end, a rate limit or
         * a fault of the server. Null for any other failure, which is said as the failure it is.
         */
        fun keptFor(why: ItemFailure): Written? = when {
            why is ItemFailure.Unreachable -> QUEUED
            why !is ItemFailure.Refused -> null
            why.status == 401 -> KEPT_SESSION_ENDED
            why.status == 429 || why.code == io.silencelen.andvari.core.model.wire.WireErrors.RATE_LIMITED -> KEPT_TOO_MANY_REQUESTS
            why.status >= 500 -> KEPT_SERVER_FAULT
            else -> null
        }
    }
}

/**
 * What a save came to. [sealed]: the envelope of the put this save sealed and sent, where the server applied it (null
 * otherwise): the item as the server holds it is this save's own row while its envelope is that one. [queued]: the id of
 * the durable queue row this save's put made, where the put was handed to the queue and not applied (null otherwise),
 * and [queuedSealed] the envelope that row carries: that row, and no other row of the item, is this save's change.
 * [earlier]: the put went under a change id the server had already taken (an earlier send of the same save landed), and
 * the server answered with that earlier revision, which this device already holds or passed: nothing was applied now.
 */
class SavedItem(
    val itemId: String,
    val outcome: Written,
    val sealed: String? = null,
    val queued: String? = null,
    val queuedSealed: String? = null,
    val earlier: Boolean = false,
)

/**
 * An import that did not land whole ([ItemEngine.importAll]): [saved] of its items the server took; [keptToSend] sealed
 * and kept in a DURABLE queue, sent at a later sync ([kept] says how they wait, null when none do); [notSaved] neither
 * (never sealed, or taken out of a queue that dies with the session: nothing of them is sent later).
 */
class ImportStopped internal constructor(val saved: Int, val keptToSend: Int, val notSaved: Int, val kept: Written?)

/**
 * One completed sync cycle. [quota] is the account's own use and limits as this cycle's pull served them (spec 03 §14.4):
 * null when the server sent none or sent something that cannot be meters. [QuotaCheck.room] reads it.
 */
class SyncReport(val rev: Long, val full: Boolean, val quota: io.silencelen.andvari.core.model.wire.QuotaUse? = null)

/** A vault the account may read, for pickers, badges and the sharing screens. */
data class VaultView(
    val vaultId: String,
    /** `personal` or `shared`, DERIVED from the account genesis, never the served label (spec 02 §4). */
    val type: String,
    val name: String,
    val role: String,
    val standing: VaultStanding,
    val writable: Boolean,
    /** Set while the app interface holds the vault closed for writing on this device; [writable] is then false. */
    val closedFor: VaultClosedReason? = null,
)

/** One vault in the holding area, for the "Recently removed" surface. */
data class HeldVaultView(
    val vaultId: String,
    /** Decrypted on each read when the trust engine still offers the key; never stored. */
    val name: String?,
    /** A [VaultDeparture.code]. */
    val reason: String,
    /** The items a copy into the personal vault would still make ([ItemEngine.rescueHeldToPersonal]). */
    val itemCount: Int,
    val parkedCount: Int,
    val expungeAt: Long,
    /** True while the held items can still be read and copied out on this device. */
    val readable: Boolean,
    /**
     * This account owned the vault when it left this device (its own grant said `owner`): a `deleted` or `purged`
     * departure is then the account's own delete, not "its owner's".
     */
    val ownedHere: Boolean = false,
    /**
     * The account was added to the vault again and this device holds an invitation it can answer now: the copy does not
     * open for that reason ([VaultKeySource.heldClosedAsMemberAgain]), until its person answers (an accept that takes the
     * vault back, a decline, an answer the server refused to record, or an accept whose outcome this device cannot tell),
     * the invitation ends or the day comes. False for a copy closed for any other reason, and for a copy open beside an
     * invitation that such an answer opened.
     */
    val addedAgain: Boolean = false,
    /**
     * The account left the vault by its own leave, signed for a decline, that reached the server after the person
     * accepted the same invitation ([VaultKeySource.declinedAfterAccept]). Nothing in this version sets it.
     */
    val declinedAfterAccept: Boolean = false,
    /** How many of the person's changes "Remove from this device" drops with this copy ([ItemEngine.lostWithCopy]). */
    val lostWithCopy: Int = 0,
    /**
     * The copy holds changes of the person's not saved elsewhere ([parkedCount] above 0): it has no end date. The expiry
     * keeps it until they are saved elsewhere or the person removes it, so [expungeAt] is not a day it goes and is never
     * shown as one while this is true.
     */
    val keepsUnsaved: Boolean = false,
)

/**
 * A restore ([restored] true) or a delete for good of [itemId] that the server answered as done, kept in the account's
 * cache until the next whole read of the trash checks it, so that a lock between the two does not lose the check.
 * [deletedAt] is the server's time of the deletion the device acted on; [seenLive] says whether this device was then
 * served the item live again (a restore that was stored). Together they tell a restore the server never stored (the
 * same deletion is listed, and the item was never served live) from a later deletion by another device or member.
 */
data class TrashActionDone(val itemId: String, val restored: Boolean, val deletedAt: Long, val seenLive: Boolean)

/**
 * One shared vault this account owned and deleted, in its grace (spec 03 §11.2): a row of the owner's "Recently
 * deleted" list. Restoring it is the owner's signed `restore`, a vault-log action, not the item engine's.
 */
data class DeletedVault(
    val vaultId: String,
    /** Decrypted with the key this device still holds for the vault; null when it holds none (the served wrap is never opened). */
    val name: String?,
    val deletedAt: Long,
    /** The end of the grace as the server served it; 0 where it served none (no day is known then). */
    val purgeAt: Long,
    /** The `delete` entry's id as served (`b64_16`): a hint for the restore, which the vault-log engine checks itself. */
    val deleteId: String,
    /** True when this device's verified log says the vault was deleted by its owner ([VaultDeparture.DELETED]). */
    val verified: Boolean,
)

/**
 * A notice the engine raises for the UI. Field names follow the old `LifecycleNotice`, so the notice copy keyed on
 * [kind] moves over unchanged.
 */
data class ItemNotice(
    val id: String,
    val vaultId: String,
    val vaultName: String,
    val kind: String,
    /** How many rows the notice is about (writes dropped, rows refused, edits parked). */
    val count: Int? = null,
    /** `write-rejected`: the server's reason for the first dropped row. `bad-id`: where the ids came from. */
    val reason: String? = null,
    /**
     * [ITEM_BROUGHT_BACK], [ITEM_DELETE_REFUSED] or [WRITE_DENIED] about one item: its name; null for several, or where it
     * is not known.
     */
    val itemName: String? = null,
    /**
     * [CONFLICT_COPY_FILES_LEFT_OUT]: the names of the files left out because the server no longer holds them (`403
     * no_grant`), as the version kept on this device names them.
     */
    val fileNames: List<String>? = null,
    /** [CONFLICT_COPY_FILES_LEFT_OUT]: the names of the files left out because they did not open on 3 separate syncs. */
    val unopenableNames: List<String>? = null,
    /** A conflict copy's notice: where the copy came from, [ROAD_PUSH], [ROAD_FLAGGED] or [ROAD_HELD_NEWER]; null where unknown. */
    val road: String? = null,
    /** [CONFLICT_COPY_FILES_LEFT_OUT] and [CONFLICT_COPY_GIVEN_UP]: the copy's id (one notice per copy). */
    val copyId: String? = null,
    /**
     * [CONFLICT_COPY_WAITS]: the copies wait in this engine's memory only (no durable cache, or nothing could be kept at
     * rest), so a lock or a restart ends them; false where each is kept at rest.
     */
    val memoryOnly: Boolean = false,
    /** [CONFLICT_COPY_FILES_LEFT_OUT]: the name of the item the copy was made of, as this device holds it; null where it holds none. */
    val sourceName: String? = null,
    /**
     * [CONFLICT_COPY_WAITS] whose [reason] is `quota_exceeded`: the vault is this account's personal vault or one it owns,
     * so the space that is out is this account's; false where the vault is someone else's.
     */
    val spaceYours: Boolean = false,
    /**
     * [ItemCounter.NOTICE_KIND] with the reason [ItemCounter.REASON_OLDER]: the rows were set aside, as nothing newer was
     * held here to keep, so the item's history is where its newer version is; false for every other notice.
     */
    val setAside: Boolean = false,
) {
    companion object {
        /**
         * Changes of this device brought back items that had been deleted elsewhere (the server's answer to a put over a
         * deletion, spec 03 §5): one notice per vault, [count] of them, and no copy was made.
         */
        const val ITEM_BROUGHT_BACK = "item-brought-back"

        /**
         * Deletes of this device the server refused because the item had been changed elsewhere first (spec 03 section
         * 5: a delete at a stale base is not applied, and the server keeps the item as it stands): one notice per vault,
         * [count] of them, [itemName] where it counts one. The item stays live as it stands on the server. Never said for
         * a delete beaten only by a write of the same content (a sync's own clean-up): that delete is sent again. The sync
         * engine's notice carries the same kind, its count in `parkedCount`.
         */
        const val ITEM_DELETE_REFUSED = "item-delete-refused"

        /** Queue rows the server could never apply were dropped (spec 03 §5 `rejected`, and a refused batch bisected to a row). */
        const val WRITE_REJECTED = "write-rejected"

        /**
         * Conflict copies of items with files have not reached the server yet and are kept on this device, to be sent again:
         * one notice per vault while any waits, [count] of them. Nothing was dropped (it is not [WRITE_REJECTED]); the
         * conflict mark stays on each item until its copy lands, and the notice goes once none waits.
         */
        const val CONFLICT_COPY_WAITS = "conflict-copy-waits"

        /**
         * A conflict copy of an item with files landed without some of them: the server no longer holds those files for
         * this account (`403 no_grant`) and this device kept no bytes of them. One notice per copy, raised once, after the
         * copy is on the server: [count] files left out, [fileNames] their names, [itemName] the copy's name.
         */
        const val CONFLICT_COPY_FILES_LEFT_OUT = "conflict-copy-files-left-out"

        /**
         * A conflict copy of an item with files that waited on this device was given up: nothing can send it. [reason]
         * [GIVEN_UP_READER] (its vault is now reader-only for this account), [GIVEN_UP_GONE] (the vault is no longer this
         * account's, for a verified reason) or [GIVEN_UP_UNREADABLE] (its record, or the version it keeps, no longer opens
         * under the key this device holds); [road] where known; [itemName] the item's name where this device holds it;
         * [copyId]. Its job and kept bodies were removed together; raised once per copy.
         */
        const val CONFLICT_COPY_GIVEN_UP = "conflict-copy-given-up"
        const val GIVEN_UP_READER = "reader"
        const val GIVEN_UP_GONE = "gone"
        const val GIVEN_UP_UNREADABLE = "unreadable"

        /**
         * [CONFLICT_COPY_GIVEN_UP]: the server refused the copy's put or one of its uploads in a way that can never pass
         * (too large, too many files, no write grant, a bad request), while the vault is still this account's. Said in the
         * same words as [GIVEN_UP_READER].
         */
        const val GIVEN_UP_REFUSED = "refused"

        /**
         * A value kept from a conflict copy's put, or a copy's own value moved off its id, was put and went over a change
         * made elsewhere under its id: this save stands, the other change stays in the item's history, and nothing more is
         * kept from it. Said only where that change opens here and differs from what was put: one notice per vault,
         * [count] of them, [itemName] the name as saved where one item's is known.
         */
        const val CONFLICT_COPY_SAVED_OVER = "conflict-copy-saved-over"

        /**
         * [CONFLICT_COPY_GIVEN_UP] on the [ROAD_HELD_NEWER] road: the one attempt before a server's policy removed this
         * device's copy did not land the copy of the newer version this device held, and it went with the copy, counted
         * as a change not sent. Said in the same words as [GIVEN_UP_READER].
         */
        const val GIVEN_UP_POLICY = "policy"

        /** A conflict copy's [road] (ConflictCopyFiles.Road). */
        const val ROAD_PUSH = "push"
        const val ROAD_FLAGGED = "flagged"
        const val ROAD_HELD_NEWER = "held-newer"

        /**
         * Changes of this device the server denied for good (the account may no longer write to the vault) were undone
         * here: one notice per vault, [count] items, and [itemName] when it is one. Raised beside a write the server
         * applied as well as at a sync; never for the change a write's own answer says it was refused.
         */
        const val WRITE_DENIED = "write-denied"

        /** The server sent an item under another vault than the one this device holds it in (spec 02 §7.2 INV-HOME). */
        const val WRONG_VAULT = "wrong-vault"

        /** The server sent rows whose ids are not UUIDs; they were dropped at the pull (spec 05 R18). */
        const val BAD_ID = "bad-id"

        /**
         * Edits recovered after a vault came back were refused (the role changed meanwhile). [ItemNotice.reason] says why
         * the vault had gone: [DELETED], [REMOVED] or [LEFT] (a held copy's reason), or [WITHHELD] (the server took it
         * away with no verified reason).
         */
        const val REPLAY_DENIED = "replay-denied"

        /** A vault left for a VERIFIED reason and moved to the holding area: `removed`, `left`, `deleted`, `purged`. */
        const val REMOVED = "removed"
        const val LEFT = "left"
        const val DELETED = "deleted"
        const val PURGED = "purged"

        /** The server stopped serving a vault with no verified reason: the copy stays, read-only (spec 02 §10.6). */
        const val WITHHELD = "withheld"

        /** A vault came back from the holding area. */
        const val RESTORED = "restored"

        /** A vault's metadata was served with an older `metaV` than this device holds: the newer one was kept. */
        const val META_REPLAY = "meta-replay"

        /** The server answered a sync with an older state than this device has seen (spec 05 T1): nothing was applied. */
        const val ROLLBACK = "rollback"

        /**
         * A sync answer claimed the personal vault away (named it removed, left or deleted, left it out of a whole
         * snapshot, or served it under another key). A personal vault has no members (design §3.10), so none of that can
         * be genuine: the vault, its key, its rows and its saves were kept unchanged.
         */
        const val PERSONAL_KEPT = "personal-kept"
    }
}

/**
 * A lock (or the end of the session) overtook a write before this device kept it: of the change, only the first [kept]
 * items were sealed and queued here (0 for a single save); nothing of the rest was sealed, queued or sent, and nothing
 * of it will be. It is still the lock ([io.silencelen.andvari.core.crypto.KeysGoneException]), so every caller that
 * answers a lock as "locked" goes on doing so; the content uses it to tell the person at the next unlock.
 */
class LockedBeforeKept(val kept: Int = 0) :
    io.silencelen.andvari.core.crypto.KeysGoneException("the vault locked before this change was kept: nothing more of it was sealed")

/** What copying a held vault's items into the personal vault came to: items copied, and files the server no longer handed over. */
class HeldRescue(val copied: Int, val filesLeftOut: Int)

/**
 * One item of a vault this device holds to bring into another vault ([ItemEngine.bringHeldInto]): [itemId] as it is
 * held, and [replaces], the copy an earlier run made of it in the target vault, which the new copy replaces (null when
 * there is none), with [replacesAtRev], the revision of that copy the replacement was decided against (the revision the
 * earlier run made it at: [HeldCopied.madeRev]). The earlier copy is deleted only while it stands at exactly that
 * revision with no change of this device waiting for it, and the deletion is sent at that revision, so a change made
 * since, here or by anyone else, keeps it ([HeldDeleted.KEPT_CHANGED]). A pick that names no revision deletes nothing
 * ([HeldDeleted.KEPT_NO_REVISION]).
 */
class HeldPick(val itemId: String, val replaces: String?, val replacesAtRev: Long? = null)

/**
 * What [ItemEngine.bringHeldInto] made of one [HeldPick]: [madeItemId], the copy in the target vault of [itemId] at
 * [rev] (made now, or found made by an earlier run), [filesLeftOut] of its files the server no longer handed over, and
 * [earlierKept]: the earlier copy it named was left in place on purpose (live, in the target vault, nothing sent for it);
 * name it no more. [keptBecause] says why ([HeldDeleted.KEPT_CHANGED]: changed in the target since, here or elsewhere,
 * or no longer there; [HeldDeleted.KEPT_REFUSED]: its deletion was denied or rejected; [HeldDeleted.KEPT_NO_REVISION]:
 * the pick named no revision to delete it at); null when [earlierKept] is false. False when no earlier copy was named,
 * or when it is gone. [madeRev] is the revision this device holds of the copy as the run made or found it (null when it
 * does not hold it): what a later pick that replaces this copy names as [HeldPick.replacesAtRev]. [deletedThere]: an
 * earlier run made this copy and it was deleted in the target since (by anyone there): it is not made again and is no
 * copy now, so it is never counted as copied; [madeRev] is then null.
 */
class HeldCopied(
    val itemId: String,
    val rev: Long,
    val madeItemId: String,
    val filesLeftOut: Int,
    val earlierKept: Boolean,
    val keptBecause: String? = null,
    val madeRev: Long? = null,
    val deletedThere: Boolean = false,
)

/**
 * A [HeldPick] that [ItemEngine.bringHeldInto] did not copy because the person deleted it on this device and that
 * deletion is still waiting ([ItemEngine.waitingDeletions]): [itemId] at [rev], the revision the deletion was made on.
 * [earlier] is the earlier copy the pick named (null: none). It was deleted from the target, its envelope kept so it is
 * in the target's trash, unless [earlierKept]: it was changed there since (someone's change is never deleted for a
 * copy) or the server denied its deletion; name it no more either way. A second run says the same and deletes nothing more.
 * [keptBecause] says which, so each has a sentence of its own: [KEPT_CHANGED] (changed there since, or no longer in the
 * target), [KEPT_REFUSED] (the server denied or rejected the deletion), [KEPT_NO_REVISION] (the pick named no revision
 * of the earlier copy, [HeldPick.replacesAtRev], and nothing is deleted without one); null when [earlierKept] is false.
 */
class HeldDeleted(val itemId: String, val rev: Long, val earlier: String?, val earlierKept: Boolean, val keptBecause: String? = null) {
    companion object {
        /** The earlier copy was changed in the target since (or is no longer there): someone's change is never deleted for a copy. */
        const val KEPT_CHANGED = "changed"

        /** The server denied or rejected the earlier copy's deletion. */
        const val KEPT_REFUSED = "refused"

        /** The pick named no revision of the earlier copy ([HeldPick.replacesAtRev]): nothing is deleted without one. */
        const val KEPT_NO_REVISION = "no-revision"
    }
}

/** A newly attached file awaiting upload: the item's [AttachmentRef] and the plaintext bytes. */
class NewAttachment(val ref: AttachmentRef, val data: ByteArray)

/** One attachment of a move or copy: a fresh id and a fresh file key, minted once. */
@kotlinx.serialization.Serializable
data class MovedAttachment(val oldId: String, val newId: String, val newFileKey: String, val name: String, val size: Long)

/**
 * A move or copy of one item into another vault, minted ONCE (a fresh item id, fresh attachment ids and file keys).
 * A retry re-runs the SAME plan and converges on the server's mutation dedup; a fresh plan would duplicate.
 * [sourceRev] is the rev of the content copied, so the delete leg catches a source that changed meanwhile.
 * Serializable so an unfinished move can be kept, sealed, across a lock.
 */
@kotlinx.serialization.Serializable
data class MovePlan(
    val planId: String,
    val sourceItemId: String,
    val sourceVaultId: String,
    val sourceRev: Long,
    val targetVaultId: String,
    val targetItemId: String,
    /** True for a move (copy, then delete the source); false for a copy. */
    val deleteSource: Boolean,
    val attachments: List<MovedAttachment>,
)
