package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemCounter
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.crypto.LifecycleProof
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PendingTransfer
import io.silencelen.andvari.core.model.RemovedGrantInfo
import io.silencelen.andvari.core.model.TransferAcceptRequest
import io.silencelen.andvari.core.model.TransferOfferRequest
import io.silencelen.andvari.core.model.VaultDeleteRequest
import io.silencelen.andvari.core.model.VaultMetaUpdateRequest
import io.silencelen.andvari.core.model.VaultRestoreRequest
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.GrantReissueRequest
import io.silencelen.andvari.core.model.UserLookupResponse
import io.silencelen.andvari.core.model.VaultMemberAdd
import io.silencelen.andvari.core.model.VaultMemberSummary
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException

/** A newly attached file awaiting upload: the doc's AttachmentRef + plaintext bytes. */
class PendingUpload(val ref: AttachmentRef, val data: ByteArray)

/**
 * The put path's refusal of a conflict copy [copyId] that names a file of the version it copies: raised before anything
 * is sealed, queued or sent (the server binds each file to one item).
 */
class ConflictCopyGuardException(val copyId: String) : IllegalArgumentException("a conflict copy never names a file of the version it copies")

/** The server's answer to a conflict copy's put: its row [status] and, for a refusal, its [reason]. */
class ConflictCopyPutAnswer(val status: String, val reason: String?, val newItemRev: Long?, val serverItem: WireItem?, val sent: Mutation)

// A conflict copy's job and bodies kept at rest by SyncEngine: `sync.ccjob.<copyId>@<owner>` and
// `sync.ccbody.<copyId>.<newId>@<owner>`, each sealed with the account's local seal for its own purpose.
private const val COPY_JOB_PREFIX = "sync.ccjob."
private const val COPY_BODY_PREFIX = "sync.ccbody."

// Beside a job record, in the clear: only whether it is a held-newer copy's, `sync.ccroad.<copyId>@<owner>`, read only
// where the record does not open.
private const val COPY_ROAD_PREFIX = "sync.ccroad."
private const val COPY_JOB_KIND = "conflict-copy-job"
private const val COPY_BODY_KIND = "conflict-copy-body"
private const val LOCAL_SYNC_CONFLICT_COPY = "sync-conflict-copy"

/**
 * Whether [e], a refusal of a conflict copy's upload or put, can never pass, by the one rule every engine keeps
 * ([ConflictCopyFiles.refusal]): for good, given up at that answer.
 */
private fun refusedForGood(e: ApiException): Boolean = ConflictCopyFiles.refusal(e.status, e.code) == ConflictCopyFiles.Refusal.FOR_GOOD

/**
 * Whether [e], by the same rule, is an answer that can mean the vault was lost: the copy is given up in a run after a
 * pull that started after it, in the form the vault takes as that pull showed it.
 */
private fun refusedForGrant(e: ApiException): Boolean = ConflictCopyFiles.refusal(e.status, e.code) == ConflictCopyFiles.Refusal.GRANT

/**
 * How a save/remove ended (audit 2026-09-13 H18 — the web store's success-as-QUEUED twin).
 * [APPLIED]: the server answered and the reconcile pull ran (or the write landed and only
 * the reconcile pull failed — a later sync trues up; the write itself is safe). [QUEUED]: the
 * server was unreachable, the mutation sits in a DURABLE queue ([VaultCache.durable]) and
 * [SyncEngine.items] already projects it, so the editor may close exactly like the online
 * path — the user must not be left with an open editor and a sentence that says "queued"
 * while the list shows nothing (re-saving lands duplicates: G23's half-landed state). A
 * non-durable engine never returns QUEUED: it throws the transport failure instead.
 * [KEPT_TOO_MANY_REQUESTS], [KEPT_SERVER_FAULT] and [KEPT_VERSIONS_REFUSED]: a put over an item changed in two places
 * waits in the DURABLE queue, already projected, because the server asked this device to wait (`429`), had a fault
 * (`5xx`) or refused (`403`) when the item's archived versions were read; a later sync reads them again and sends it.
 */
enum class SaveOutcome {
    APPLIED,
    QUEUED,

    /** Kept in the DURABLE queue: the server asked this device to wait (`429`) when the item's archived versions were read. */
    KEPT_TOO_MANY_REQUESTS,

    /** Kept in the DURABLE queue: the server had a fault (`5xx`) when the item's archived versions were read. */
    KEPT_SERVER_FAULT,

    /** Kept in the DURABLE queue: the server refused (`403`) to show the item's archived versions. */
    KEPT_VERSIONS_REFUSED,
    ;

    /** Not on the server yet: kept on this device to be sent later. */
    val waits: Boolean get() = this != APPLIED
}

/** A vault we hold the key for — for pickers, badges, and the sharing screens. */
data class VaultInfo(
    val vaultId: String,
    val type: String,
    val name: String,
    val role: String?,
)

/**
 * A lifecycle notice the UI renders (spec 03 §11 / design §11). Fired ONLY for vaults held
 * locally before the pull — never on since=0 / fresh-device pulls. Attribution ("by its
 * owner") is EARNED by a verified proof; unverified events get calm/anomaly wording.
 */
data class LifecycleNotice(
    val id: String,
    val vaultId: String,
    val vaultName: String,
    /** deleted | removed | left | anomaly | restored | added | transfer-complete |
     *  transfer-anomaly | replay-denied | write-rejected. `added` (H71) and `write-rejected`
     *  (H03/H19) are the web store's twins: "You were added to X" for a genuinely new
     *  non-owner grant, and "N offline changes to X couldn't be applied — <reason>" for
     *  queue rows the server definitively refused and the drain durably dropped.
     *  `vk-mismatch` / `key-unreadable` (security review 2026-10, root cause A §3.1): a grant row
     *  carried a seal whose key differs from our own UVK wrap (ours was kept), or our UVK wrap is
     *  present and does not open (no seal fallback; the vault stays keyless).
     *  `wrong-vault` (root cause A §5.1 INV-HOME, branch A1b): the server sent an item under another vault than the
     *  one this device holds it in (or a conflict row that disagrees about its vault); the row was NOT applied. One
     *  per pull; [vaultId] is the first offending row's vault and [parkedCount] how many rows were refused.
     *  `bad-id` (security review 2026-10 plugin scan F1, A10): the server sent rows whose ids are not UUIDs; they were
     *  dropped at the wire. [vaultId] and [vaultName] are "" (no id of theirs is trusted), [reason] the endpoint,
     *  [parkedCount] how many ids were refused.
     *  `item-delete-refused` (the item engine's kind too,
     *  [io.silencelen.andvari.core.client.items.ItemNotice.ITEM_DELETE_REFUSED]): deletes of this device the server
     *  refused in the vault, the item changed elsewhere first; [parkedCount] how many, [itemName] where one. */
    val kind: String,
    /** verified delete: the server-erase deadline (for the "kept sealed until…" line). */
    val purgeAt: Long? = null,
    /** verified delete: N of the member's edits parked for replay on restore (F21).
     *  Doubles as the count for "replay-denied", "write-rejected" and "item-delete-refused" (deletes the server
     *  refused in the vault, the item changed elsewhere first). */
    val parkedCount: Int? = null,
    /** write-rejected: the server's refusal reason for the (first) dropped row —
     *  `unknown_attachment` / `attachment_mismatch` (the referenced attachment is gone),
     *  `item_attachment_quota` / `body_too_large` (too large), else unspecified. Picks the
     *  explanation clause in [HouseholdCopy.writeRejectedNotice]. */
    val reason: String? = null,
    /** transfer-complete/-anomaly: who now owns the vault, and whether that is us. */
    val newOwnerUserId: String? = null,
    val becameMine: Boolean = false,
    /** `added` from a VERIFIED v2 grant (root cause A §1.6): the label of the PINNED contact who signed it, for
     *  "You were added to <vault> by <contact>". Null for a legacy add (no sender was authenticated). */
    val byLabel: String? = null,
    /**
     * `item-replay` ([io.silencelen.andvari.core.client.items.ItemCounter.NOTICE_KIND]) with the reason `older`:
     * the rows were set aside, as nothing newer was held here to keep. [reason] is `older`, `deleted` or
     * `older-won` and [parkedCount] how many items; false for every other notice.
     */
    val setAside: Boolean = false,
    /**
     * `item-replay`: the item's name where the notice counts one item and this engine opened it (never for rows set
     * aside), as the item engine's notice names it; `item-delete-refused`
     * ([io.silencelen.andvari.core.client.items.ItemNotice.ITEM_DELETE_REFUSED]): the item's name where the notice counts
     * one delete and the name is known. Null otherwise, and for every other notice.
     */
    val itemName: String? = null,
)

/** §1.6: a v2 grant from someone this account has not verified (or not on this device). The vault is NOT
 *  adopted and its name is not shown (it would decrypt under a key nobody authenticated). [fromUserId] is
 *  unverified routing data: whom the human should verify. */
data class PendingInvitation(val vaultId: String, val fromUserId: String, val grantIdB64: String)

/** §8.2 "Review your shared vaults": a vault readable only through a v1 seal nobody vouched for yet. The name
 *  decrypts under that unauthenticated key, so the card badges it "not yet verified". */
data class LegacyVaultReview(val vaultId: String, val name: String?, val itemCount: Int)

/** The owner's add-member flow refused a member who is not pinned (or not current) on this device (§1.5):
 *  run "Verify a household member" first. */
class MemberNotVerifiedException(val userId: String) :
    Exception("verify this member before sharing with them (their identity code is not confirmed on this device)")

/** A11 (q00): the server answered the typed email with an account this device verified under ANOTHER email (or another
 *  pin records the typed email). Never added, whatever the human confirms. */
class MemberIdentityMismatchException(val userId: String) :
    Exception("the server answered that email with an account you verified as someone else: don't add them, check with your admin")

/** A11 (q00; review LOW-1, fail closed): a pin made before the email was recorded. Its label was the server's display
 *  name at pin time, so no confirmation of it is an identity check: the add is refused until the human runs the
 *  verification ceremony again for the typed email, which records it (the add then resolves to a match). */
class LegacyPinReverifyRequiredException(val userId: String) :
    Exception("you verified this person before andvari recorded their email: verify them again to add them")

/** A6b: an owner-only signing action on a vault this account has no evidence of owning (the server's `role=owner`
 *  label is not evidence). The UI asks "You own <vault>?" ([SyncEngine.confirmOwnership]) first. */
class OwnershipNotConfirmedException(val vaultId: String) :
    Exception("confirm that you own this vault first (this device has no record that you created it or accepted it)")

/** The old way of adding a member or re-sharing (a grant posted on the member's row) is gone: members are added through
 *  the vault's log. Thrown before anything is sent; the message is for logs only. */
class OldGrantLineRemovedException(val vaultId: String) :
    Exception("adding a member this way was removed; nothing was sent")

/** "Accept" on a vault that is not awaiting review (a row keyed by the account's own wrap never is). Thrown before
 *  anything is recorded or sent; an [IllegalStateException], so the apps answer it as before. */
class VaultNotAwaitingReviewException(val vaultId: String) :
    IllegalStateException("vault $vaultId is not awaiting review")

/** A6b review MEDIUM-1: the vault's key reached this device as a MEMBER; claiming it needs the human's explicit
 *  "This vault's owner transferred it to me" on top of the password. */
class OwnershipTransferAckRequiredException(val vaultId: String) :
    Exception("this device received this vault as a member: confirm that its owner transferred it to you")

/**
 * What "You own <vault>?" shows (A6b review MEDIUM-1), like A5b's personal-vault choice. [reportedOwner],
 * [lastTransferTo]/[lastTransferSeq], [coHolders] and [origin] are AS REPORTED BY THE SERVER; [receivedAsMember] is
 * this device's own record that it first got the key as a member (then the dialog asks for the transfer acknowledgement).
 */
data class OwnershipClaim(
    val vaultId: String,
    val vaultName: String?,
    val reportedOwner: CoHolder?,
    val lastTransferTo: CoHolder?,
    val lastTransferSeq: Long?,
    val coHolders: List<CoHolder>,
    val origin: PersonalChoiceInfo.Origin,
    val receivedAsMember: Boolean,
)

/** A6b: the master password given for a reauth does not open this account's key. */
class ReauthFailedException : Exception("that master password isn't right")

/** A9 review LOW-2: a save, import or copy with no explicit destination while no personal vault is in force. */
class NoPersonalVaultException : Exception(HouseholdCopy.NO_PERSONAL_VAULT)

/**
 * A6b carry-forward (A1b): the reauth could not be checked because this session unlocked with a salt the account no
 * longer has (a password change or a KDF upgrade since this unlock). The message is the copy; web twin
 * `ReauthStaleSessionError`, byte-identical.
 */
class ReauthStaleSessionException : Exception(HouseholdCopy.REAUTH_STALE_SESSION)

/**
 * One row of the "Legacy grants" list (§8.2 step 4, A6b). Everything but [verifiedLabel] and [pinState] is what the
 * SERVER reports: the list itself comes from the server, so the owner confirms each row ("Re-share <vault> with
 * <member>?"), and only that confirmation signs.
 */
data class LegacyGrantRow(
    val vaultId: String,
    /** Decrypted under the held key (null when it does not decrypt). */
    val vaultName: String?,
    val userId: String,
    /** Server-reported. */
    val displayName: String,
    /** Server-reported. */
    val email: String,
    /** The key the server serves for the member; must equal the pin for a confirmation. */
    val identityPub: String,
    /** The label of this device's CURRENT pin for the member (a human verified it); null when not pinned here. */
    val verifiedLabel: String?,
    val pinState: SyncEngine.MemberPinState,
    /** False when this account has no evidence of owning the vault yet ("You own <vault>?" first). */
    val ownershipConfirmed: Boolean,
    /**
     * A9 (M-3): when this account's issued-grants record says it once signed this vault to this member, the time it did
     * (ms), for the hint "you shared this vault with them on …". DISPLAY ONLY: it pre-ticks nothing and never re-issues;
     * every signing is the owner's tap on the row. Null when there is no record, or when THIS device removed the member
     * (its own durable tombstone outranks a record a rolled-back account state brought back).
     */
    val previouslySharedAt: Long? = null,
)

/** A5b review LOW-1/LOW-2 (closed in A6): what "Use the new personal vault" would mean, loaded BEFORE it is
 *  offered. The co-holder lists and origin are what the SERVER reports. */
data class PersonalChangeDetails(
    val currentVaultId: String,
    val currentName: String?,
    val servedVaultId: String,
    val servedName: String?,
    /** Who else the server reports holding the NEW vault (the lookup must succeed for "Use new" to be offered). */
    val servedCoHolders: List<CoHolder>,
    val servedOrigin: PersonalChoiceInfo.Origin,
)

/** A restorable in-grace deleted vault (GET /vaults/deleted), name decrypted locally. */
data class DeletedVaultInfo(
    val vaultId: String,
    val name: String,
    val deletedAt: Long,
    val purgeAt: Long,
    val deleteId: String,
)

/** A verified incoming ownership offer TO this user — the accept consent screen renders
 *  only after the offer proof verifies under the held VK (spec 03 §11). */
data class IncomingTransfer(
    val vaultId: String,
    val vaultName: String,
    val offerId: String,
    val seq: Long,
    val expiresAt: Long,
)

/** One holding-area entry for the "Recently removed" surface (name re-derived, never stored). */
data class HeldVaultInfo(
    val vaultId: String,
    val name: String,
    val reason: String,
    val verified: Boolean,
    val purgeAt: Long?,
    val expungeAt: Long,
    /** How its proof checked ([HeldVaultRecord.proof]); null for an entry kept before that was recorded. */
    val proof: String? = null,
)

/** One attachment of a move/copy gesture: fresh id + fresh fileKey minted at gesture time. */
@kotlinx.serialization.Serializable
data class GestureAttachment(
    val oldId: String,
    val newId: String,
    val newFileKey: String,
    val name: String,
    val size: Long,
)

/** A move/copy gesture (F19, design §8). Minted ONCE (fresh newItemId + per-attachment fresh
 *  fileKeys); a RETRY of the SAME gesture converges via server mutation-dedup — never a fresh
 *  gesture, which would collide-or-duplicate. [sourceRev] is the rev of the content copied,
 *  so the delete leg's baseItemRev catches a source that changed mid-move. Serializable so a
 *  try that did not finish can be kept, sealed, across a lock (round-6 review L5, VaultMoves). */
@kotlinx.serialization.Serializable
data class MoveGesture(
    val gestureId: String,
    val sourceItemId: String,
    val sourceVaultId: String,
    val sourceRev: Long,
    val targetVaultId: String,
    val newItemId: String,
    val del: Boolean, // true = move (copy then delete source); false = copy only
    val attachments: List<GestureAttachment>,
)

/** F19: the target vault denied the copy — source untouched, gesture aborted (design §8). */
class CopyDeniedException :
    ApiException(403, "copy_denied", "The copy to the target vault was denied — you may not have write access there.")

/** F19: the copy was made, but the source could not be deleted (access to its vault changed): the item is in both
 *  vaults (round-6 review L5: told apart from a copy that was never made). */
class SourceDeleteDeniedException :
    ApiException(403, "denied", "The source item could not be deleted — your access may have changed. The copy was made.")

/** F19: the source changed since we read it — the move is aborted, nothing deleted (design §8). */
class ItemChangedException :
    ApiException(409, "item_changed", "This item changed while moving — review and retry.")

/**
 * Client sync engine (sibling of web/src/vault/store.ts). Pulls deltas since the
 * cursor, decrypts into the cache, materializes conflict copies client-side (the
 * server can't re-encrypt — spec 03 §5), and pushes mutations with stable ids. The
 * offline queue in [VaultCache] makes pushes crash-durable and retry-idempotent.
 *
 * 0.5.0 adds the shared-vault lifecycle (spec 03 §11): proof-verified tri-state
 * handling of removedGrants with a holding area (durable where the cache is), parked
 * denied mutations replayed on restore (F21), verified transfer offers/completions,
 * delete/restore/leave/transfer/rename actions, and the F19 move/copy gesture engine.
 */
class SyncEngine(
    private val api: AndvariApi,
    private val account: Account,
    private val cache: VaultCache,
    /** ux-error--4: where anti-replay diagnostics go. Defaults to [CoreLog.Silent] — a host
     *  that wires nothing behaves exactly as before. */
    private val log: CoreLog = CoreLog.Silent,
    /**
     * Where the personal wrap this device last authenticated, and the vault id it pinned, are kept (security
     * review 2026-10, root cause A, A5b, M-1). Native hosts pass a [FileDeviceState] in the (origin, user)
     * namespace, which no cache policy or purge removes; null falls back to [VaultCache.clientState], which
     * is only as durable as the cache.
     */
    private val deviceState: DeviceState? = null,
    /**
     * This engine's clock, in milliseconds since the epoch: every time the engine stamps, the bound a save waits for its
     * conflict copies ([runCopyJobsForSave]), and the spacing of the held-newer copies' runs ([ConflictCopyFiles.HeldRuns])
     * read it. The system clock unless the caller passes its own.
     */
    private val clock: () -> Long = { kotlinx.datetime.Clock.System.now().toEpochMilliseconds() },
) {
    companion object {
        const val SERVER_BATCH_MAX = 200 // server rejects a push batch larger than this (Service.push)
        /**
         * H19 (audit 2026-09-13): the server refuses a POST /sync/push body over 8 MiB
         * (App.kt BODY_CAP_PUSH_BYTES) with a pre-handler 413 — nothing in the batch is
         * applied, and before this bound a durably-queued 200-row import chunk whose
         * ciphertext summed past the cap was re-sent by EVERY later sync until sign-out.
         * The drain now also bounds a batch by its approximate encoded size: rows are added
         * while the running total stays under this (well below the server's cap — base64
         * blobs plus JSON framing are counted, the rest of the envelope is small), and a
         * single row is always sent alone. A lone row that STILL exceeds the cap is the
         * one poison shape that remains, and [flushQueue]'s whole-batch-refusal path drops
         * it durably with a notice instead of wedging the queue.
         */
        const val PUSH_BODY_SOFT_CAP_BYTES = 6L * 1024 * 1024
        const val DAY_MS = 86_400_000L
        /** The name every surface shows when a vault's own name is unavailable (undecryptable
         *  meta, or a row we hold no VK for). Web twin: the same literal in store.ts, which
         *  also carries [vaultInfos]'s sentinel compare against it — so a vault a user
         *  genuinely NAMED "(vault)" is relabelled Personal/Shared on both engines alike.
         *  Dropping that sentinel is a two-engine change; the constant is not. */
        const val VAULT_NAME_FALLBACK = "(vault)"

        // Root cause A §8.2 (branch A6), in the cache's client state (which survives a resync).
        /** v1-only vault keys this device vouches for (pre-upgrade evidence, or the human's Accept): the vouch covers
         *  that exact key, not whatever the server serves next. A [TrustRecords.Vouch] JSON record (A10; the pre-A10
         *  `vaultId|tag|kind` lines migrate on first read). */
        internal const val LEGACY_AUTHORIZED_KEY = "grant.legacy.authorized"
        /** Set once the §8.2 freeze ran (or was ruled out) on this cache: later v1 grants are never frozen. */
        internal const val FREEZE_DONE_KEY = "grant.freeze.done"
        /** grantIds of pending invitations the human declined ([TrustRecords] token set). */
        internal const val DECLINED_KEY = "grant.declined"
        /** [LifecycleNotice.reason] on a `left` notice whose leave carried no proof (in-window, §8.6): the copy adds
         *  "Didn't do this? Tell your admin". */
        const val LEFT_UNPROVEN = "unproven"
        /** [LifecycleNotice.reason] on a `replay-denied` notice raised by a consumed removal nonce (§6.3 step 5), as
         *  opposed to the recovered-edits refusal that kind also covers. */
        const val REMOVAL_REPLAY = "removal"
        /** [LifecycleNotice.reason] on a `removed` / `left` notice whose nonce another of this user's devices already
         *  consumed (found only in account state, A7 review MEDIUM-2): calm, "already recorded on another device". */
        const val ALREADY_RECORDED = "already-recorded"
        /** [LifecycleNotice.reason] on a `removed` notice attributed by a v1 (legacy) proof, in-window (A7 review LOW-3). */
        const val REMOVED_LEGACY = "legacy"
        /** Branch A7: the per-vault held-key memory, a [TrustRecords.HeldKey] JSON record beside the vouches (A10). */
        internal const val HELD_KEYS_KEY = "grant.held.keys"

        /** A6b review MEDIUM-1: vaults this device first adopted a key for as a MEMBER (durable provenance; a
         *  [TrustRecords] id set). */
        internal const val MEMBER_GRANTED_KEY = "grant.member.granted"

        /** A9 (M-3): one [TrustRecords.Tombstone] per member THIS device removed (durable device state). */
        internal const val ISSUED_TOMBSTONES_KEY = "grant.issued.tombstones"

        /** Sharing review 2026-11 (finding 1): this device's own record of the offers it made ([OwnOffer] JSON list). */
        internal const val OWN_OFFERS_KEY = "transfer.own.offers"

        /** [LifecycleNotice.reason] on a `transfer-anomaly` whose proof checks under the vault's key, for an offer this
         *  account did not make or had cancelled (finding 1): the ownership record is kept. */
        const val TRANSFER_NOT_OFFERED = "not-offered"

        /** [HeldVaultRecord.proof] for a delete (sharing review 2026-11, item 6); a removal or leave records its
         *  [io.silencelen.andvari.core.crypto.RemovalProof.Verdict] name. */
        const val PROOF_VALID = "VALID"
        const val PROOF_ANOMALY = "ANOMALY"

        /** The removal and leave verdicts that verified (item 6): the held copy reads as verified. */
        internal val VERIFIED_REMOVAL_PROOFS = setOf("VALID", "VALID_LEGACY", "ALREADY_RECORDED")

        /**
         * The marked revision an item's flag was seen at, at the last sync ([markSeenBefore]), in the cache's client state:
         * `item.markseen.<itemId>`. A revision only: nothing of the item's content.
         */
        private const val MARK_SEEN_PREFIX = "item.markseen."

        /**
         * The bound: how many times one item's clear goes again after a conflict that displaced only another clear, in
         * one sync ([clearAgain]). Past it, the flagged row's pass decides at a later sync.
         */
        private const val CLEARS_AGAIN = 2

        /** The bound: how many times one item's delete goes again past a clean-up in one sync ([cleanUpOnly]). */
        private const val DELETES_AGAIN = 2
    }

    // ---- vault lifecycle state (spec 03 §11); session-scoped — the durable halves
    // (holding area, consumed deleteIds, verified transfer seqs, STAGED-DENIED queue rows)
    // live in [VaultCache].
    /** Notices awaiting the UI banner. */
    private val noticeList = mutableListOf<LifecycleNotice>()
    /** "kind|vaultId" key anomalies already surfaced this engine (root cause A §3.1: show once). */
    private val keyAnomaliesShown = mutableSetOf<String>()
    /** Vaults this device just deleted/left — drop them cleanly on the reconcile pull (no
     *  banner). One-shot AND scoped to the action's own reconcile (removed in a finally
     *  there), so a failed reconcile can never leave a stale entry that would misread a
     *  LATER genuine removal as self-initiated and bypass the holding area. */
    private val suppressDrop = mutableSetOf<String>()

    /** One denied mutation awaiting its park-vs-genuine verdict. [stagedBefore] is the
     *  pull-start counter at staging time: only a pull that STARTED later may classify it.
     *  [wasReplay] marks an edit that was itself a restore-replay (F21), so a GENUINE denial
     *  of it drains into the calm "recovered edits refused" notice instead of throwing.
     *  Not durable: a restart reloads it as false (LC-1 comment on [hydrate]) — that costs a
     *  harsher notice at worst, never the edit. */
    private class StagedDenial(val mutation: Mutation, val stagedBefore: Long, val wasReplay: Boolean = false)

    /** Denied mutations staged between flush and the fresh pull that reveals their vault's
     *  fate (F21). In-memory INDEX only — the durable truth is the queue's staged-denied
     *  state ([VaultCache.markStagedDenied]), reloaded here by [hydrate] after a restart. */
    private val preParkedByVault = mutableMapOf<String, MutableList<StagedDenial>>()

    /**
     * Serializes every flush→pull→classify cycle. Without it, a concurrent caller's pull —
     * whose snapshot may PREDATE a vault's deletion — could classify another cycle's staged
     * denial as "genuine" off stale state and drop a parkable edit. The epoch guard below
     * ([pullStartCounter]/[freshestCompletedPullStart]) is the belt for the same hazard.
     */
    private val syncMutex = Mutex()
    /** Monotonic id handed to each pull as it STARTS. */
    private var pullStartCounter = 0L
    /** The largest start-id among COMPLETED pulls — "a pull started at X has finished". */
    private var freshestCompletedPullStart = 0L
    /**
     * The largest start-id among pulls that have ENDED: their own steps run (the conflict copies they found among them).
     * A conflict copy refused for its grant is given up only by a run after such a pull ([runCopyJob]), never by the
     * pull's own run, so the person is told it waits first.
     */
    private var freshestEndedPullStart = 0L

    /** mutationIds re-enqueued by a reinstate replay: a denial of one of these on a LIVE
     *  vault is a calm one-time notice ("recovered edits couldn't be applied"), never a
     *  thrown sync failure — the member's role may simply have changed across the grace. */
    private val replayedMutationIds = mutableSetOf<String>()
    /** vaultId → count of replayed mutations denied this cycle (drained into a notice). */
    private val replayDeniedByVault = mutableMapOf<String, Int>()

    /** Verified incoming ownership offers TO us, recomputed every pull from vault rows. */
    private val incomingByVault = mutableMapOf<String, IncomingTransfer>()
    /** Bulk-copy gestures memoized per (source vault | item | target) so a RETRY after a
     *  mid-run failure reuses the SAME gestureId/newItemId/fileKeys (design §8). */
    private val bulkGestures = mutableMapOf<String, MoveGesture>()

    /** H71: vaults an "added" notice already fired for — once per engine lifetime, so an
     *  idempotent re-delivery of the same grant never re-announces (web `addedNoticed`). */
    private val addedNoticed = mutableSetOf<String>()

    /** A11 (q56): this vault's key is one this account sealed for itself (its own UVK wrap) and did not receive as a
     *  member: no signed grant, no legacy seal, not member-granted. Provenance only; no server label is read. */
    private fun isOwnCreatedKey(vaultId: String): Boolean {
        val src = account.keySource(vaultId)
        return account.keyFromOwnUvkWrap(vaultId) && !receivedAsMember(vaultId) &&
            src != Account.KeySource.SIGNED_GRANT && src != Account.KeySource.LEGACY_SEAL
    }
    /** H71: "added" notices minted INSIDE the pull tx, emitted only after it commits. */
    private val pendingAddedNotices = mutableListOf<LifecycleNotice>()

    /** H03/H19: queue rows the server DEFINITIVELY refused this drain (per-row `rejected`,
     *  or a whole-batch 400/413 isolated to one row by bisection) — durably dropped in
     *  [flushQueue]; keyed by mutationId → reason so a direct save can learn its own
     *  fate and throw the honest editor error, and grouped per vault for the notice. */
    private val rejectedMutationIds = mutableMapOf<String, String>()
    private val rejectedByVault = mutableMapOf<String, MutableList<String>>()

    /** H18: decrypted view of a QUEUED put, keyed by mutationId — memoized because
     *  [items] is a hot read and the queue's ciphertext would otherwise be re-opened on
     *  every list refresh. Pruned to the live queue on each read; never persisted. */
    private val pendingDocCache = mutableMapOf<String, VaultItem?>()

    /**
     * The live working set: the cache's server-confirmed items OVERLAID with the outbound
     * queue (H18, audit 2026-09-13 — the web store's optimistic apply + `pendingSyncItemIds`
     * twin). Before this the natives fed their list from the cache alone, so an offline save
     * the copy called "queued" was invisible until it flushed: the user re-created the entry
     * or re-tapped Save, and the queue then landed both. A queued put replaces (or adds) the
     * row with the queued doc; a queued delete hides the row. Rows are keyed by itemId, later
     * queue entries win (FIFO ⇒ the newest edit of an item is what the user last saved).
     * The overlay reads the cache's own rev for an edited item (the reconcile pull trues it
     * up), rev 0 for a brand-new one, and stamps updatedAt with the local clock (R36; web
     * parity). Never fed to [saveWithUploads]'s base-rev read — that consults the cache, or
     * (H37) the base the item's own queued burst was minted against, so LWW stays
     * server-relative and a projected rev can never masquerade as one the server issued.
     */
    fun items(): List<VaultItem> = overlayPending(cache.allItems()).sortedBy { it.doc.name.lowercase() }
    fun item(itemId: String): VaultItem? {
        val base = cache.getItem(itemId)
        val overlay = overlayPending(listOfNotNull(base), only = itemId)
        return overlay.firstOrNull()
    }

    /**
     * The whole document of [itemId] for one use: every read of a password, one-time code key, note, card field, password
     * history, passkey key or file key goes through here, never through [items] or [item]. The working set still holds
     * whole documents today, so this answers [item]; once it keeps them closed, this is the one place that opens one.
     */
    fun open(itemId: String): VaultItem? = item(itemId)

    /**
     * The cached row of [itemId] whole, as the server last served it (no queued change over it), for one move, copy or
     * save: this engine's own reads of a cached document go through here, beside [open].
     */
    private fun openCached(itemId: String): VaultItem? = cache.getItem(itemId)

    /** H18: itemIds with a queued (unflushed) put or delete — the list's "pending sync" mark. */
    fun pendingSyncItemIds(): Set<String> = cache.pending().mapTo(LinkedHashSet()) { it.itemId }
    fun hasPendingSync(itemId: String): Boolean = cache.pending().any { it.itemId == itemId }

    private fun overlayPending(base: List<VaultItem>, only: String? = null): List<VaultItem> {
        val pending = cache.pending()
        if (pending.isEmpty()) { pendingDocCache.clear(); return base }
        val live = pending.mapTo(HashSet()) { it.mutationId }
        pendingDocCache.keys.retainAll(live)
        val byId = LinkedHashMap<String, VaultItem>(base.size)
        for (it in base) byId[it.itemId] = it
        for (m in pending) {
            if (only != null && m.itemId != only) continue
            when (m.op) {
                "delete" -> byId.remove(m.itemId)
                "put" -> {
                    val decrypted = pendingDocCache.getOrPut(m.mutationId) {
                        val up = m.item ?: return@getOrPut null
                        if (!account.hasVault(m.vaultId)) return@getOrPut null
                        val prior = byId[m.itemId] ?: cache.getItem(m.itemId)
                        runCatching {
                            // R36: updatedAt is the LOCAL clock at first projection (≈ the commit —
                            // save() refreshes at once), the way web's queued write stamps it. The
                            // old `prior?.updatedAt ?: 0` gave a brand-new offline item the epoch
                            // ("last changed: 56 years ago", ranked worst-stale) and a queued edit
                            // its pre-edit time. Cached per mutationId, so the stamp is stable until
                            // the server's own time replaces it on the reconcile pull. `rev` stays
                            // the prior rev: LWW must remain server-relative (pinned).
                            val wire = WireItem(m.itemId, m.vaultId, prior?.rev ?: 0, 0, nowMs(), false, false, up.formatVersion, up.attachmentIds, up.blob)
                            VaultItem(m.itemId, m.vaultId, wire.rev, wire.updatedAt, account.decryptItem(wire))
                        }.getOrNull()
                    }
                    if (decrypted != null) byId[m.itemId] = decrypted
                }
            }
        }
        return byId.values.toList()
    }

    // ---- read-only cache pass-throughs (F82) ----
    // The spec 07 export planner and the F20 undecryptable-grant count enumerate raw wire
    // rows. Exposing them here keeps [cache] private — the natives used to carry the
    // engine's own cache instance for these reads, a close-ordering hazard.

    /** Persisted item envelopes (ciphertext rows), tombstones included. */
    fun envelopes(): List<WireItem> = cache.envelopes()

    /**
     * The usage-ledger prune keep-set after a landed full sync (audit G04, corrected by H36):
     * every live envelope's id, DECRYPTABLE OR NOT. Built from [envelopes], never from [items] —
     * [items] is the working set and silently omits a newer-formatVersion envelope and every
     * item in a vault whose key has not arrived; pruning against it erased those live items'
     * usage on every sync of the older device. The rule and its twins are on
     * [UsageLedger.liveItemIds]; this is the engine-level accessor the natives hand to
     * `UsageRecorderCore.flushWithPrune`.
     */
    fun liveItemIds(): Set<String> = UsageLedger.liveItemIds(cache.envelopes())

    /** Persisted vault rows as delivered — [vaultInfos] is the decrypted/filtered view. */
    fun vaultRows(): List<WireVault> = cache.vaults()

    /** Persisted grant rows as delivered, openable or not (a sealed grant still counts). */
    fun grants(): List<WireGrant> = cache.grants()

    /**
     * Guided importers (design 2026-07-09, amendment A8): the DESTINATION vault's light
     * projections for the vault-aware import plan — the one engine-owned entry point all
     * native clients use, so no call site ever maps raw item lists (the web twin is
     * `store.importProjections()`). Callers gate on the vault being present/hydrated
     * FIRST (refuse-not-degrade); an empty working set here plans as if the vault were
     * empty, which is only correct once that gate has passed.
     *
     * S2: [vaultId] is the import destination — null keeps
     * the personal-vault behavior. The SAME vaultId MUST feed [importAll], or the F75
     * dedupe fingerprints against one vault while the rows land in another.
     */
    fun importProjections(vaultId: String? = null): CsvImport.ImportProjections {
        val target = vaultId ?: personalVaultOrRefuse()
        return CsvImport.projections(items().filter { it.vaultId == target }.map { (open(it.itemId) ?: it).doc })
    }

    /**
     * Item history (feature): fetch this item's archived versions (server keeps the last 10) and
     * decrypt each under the held VK, newest rev first. Versions that don't decrypt — e.g. sealed
     * under a superseded VK after a rotation — are dropped (bounded history, resets at VK rotation;
     * see the design doc). Restore a chosen version with [save] — an ordinary put over the live item.
     */
    /**
     * H03 (audit 2026-09-13): the doc to put when the user restores an archived [version] of
     * [itemId] — every attachment ref the LIVE item no longer carries is stripped. A history
     * version is verbatim ciphertext from its day; an attachment removed since (and swept
     * server-side) makes a verbatim put a `rejected` row (spec 03 §5) — and, on a pre-H03
     * server, the batch-wide 400 that wedged the queue. The Trash restore already strips ALL
     * refs (the delete dropped the rows); history keeps the ones that still exist. Web twin:
     * Vault.tsx History.restore. Falls back to the version as-is when the live item is gone
     * (the save guard reports that case itself).
     */
    fun versionDocForRestore(itemId: String, version: ItemDoc): ItemDoc {
        val live = item(itemId)?.doc ?: return version
        val liveIds = live.attachments.mapTo(HashSet()) { it.id }
        return version.copy(attachments = version.attachments.filter { it.id in liveIds })
    }

    suspend fun itemVersions(itemId: String, vaultId: String): List<DecryptedItemVersion> =
        api.itemVersions(itemId).mapNotNull { v ->
            runCatching { DecryptedItemVersion(v.rev, v.archivedAt, account.decryptItemVersion(vaultId, itemId, v)) }.getOrNull()
        }

    /**
     * Item undelete (feature): the user's tombstoned items, each named from its last archived version
     * (a tombstone's own blob is null). doc=null when there's no readable version → surfaced unnamed
     * but restorable by identity. Restore a chosen one with [restoreDeleted].
     */
    suspend fun deletedItems(): List<DeletedItemView> {
        val served = api.deletedItems().map { d ->
            val doc = runCatching {
                api.itemVersions(d.itemId).firstOrNull()?.let { account.decryptItemVersion(d.vaultId, d.itemId, it) }
            }.getOrNull()
            DeletedItemView(d.itemId, d.vaultId, d.deletedAt, doc)
        }
        // Items kept deleted here while the server holds a live row of them (spec 02 section 3, the trash rule): the
        // server's trash leaves them out, yet they are in this device's trash, opened from what this device kept.
        val kept = keptDeletedForTrash(served.mapTo(HashSet()) { it.itemId }).map { row ->
            val doc = keptEnvelopeOf(row.itemId, row.vaultId)?.let { w -> runCatching { account.decryptItem(w) }.getOrNull() }
            DeletedItemView(row.itemId, row.vaultId, row.updatedAt, doc)
        }
        if (kept.isEmpty()) return served
        return (served + kept).sortedWith(compareByDescending<DeletedItemView> { it.deletedAt }.thenByDescending { it.itemId })
    }

    /**
     * The live rows of the items this device keeps deleted while the server holds a live row of them ([applyCounted]), as
     * rows of its trash: those the server's list [served] leaves out (its list serves only deleted rows), in a vault this
     * account reads, whose mark still stands deleted. A row's time ([WireItem.updatedAt]) orders the trash only.
     */
    private fun keptDeletedForTrash(served: Set<String>): List<WireItem> =
        cache.itemsKeptDeleted().filter {
            it.itemId !in served && io.silencelen.andvari.core.trust.TrustGrammar.isUuid(it.itemId) && account.hasVault(it.vaultId) &&
                ItemCounter.markOf(cache, it.itemId)?.deleted == true
        }

    /**
     * The envelope a trash row of [itemId] in [vaultId] that this device keeps deleted opens from with no call: the one a
     * trash kept in this cache when the item was deleted here (the item engine keeps them), else the live row kept deleted
     * (a version at or below the mark, so never newer than what was deleted).
     */
    private fun keptEnvelopeOf(itemId: String, vaultId: String): WireItem? {
        val trashed = io.silencelen.andvari.core.client.items.ItemStore(cache).trashed(itemId)?.takeIf { it.vaultId == vaultId }
            ?.let { WireItem(it.itemId, it.vaultId, it.rev, it.createdAt, it.updatedAt, it.deleted, it.conflict, it.formatVersion, it.attachmentIds, it.blob) }
        return trashed ?: cache.itemKeptDeleted(itemId)?.takeIf { it.vaultId == vaultId }
    }

    /**
     * Item undelete (feature): restore a tombstoned item by re-encrypting the chosen doc under the
     * current VK and POSTing to the dedicated restore route, then sync so it reappears live. Attachment
     * refs are DROPPED — a deleted item's attachment blobs were hard-unlinked at tombstone (design doc).
     * An item this device keeps deleted while the server holds a live row of it is restored here instead
     * ([restoreKeptDeleted]): the server's route refuses a live row.
     */
    suspend fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc) {
        // Each restore counts its own files left out ([keptDeletedFilesLeftOut]); one by the server's route leaves none out.
        keptDeletedFilesLeftOut = 0
        if (cache.itemKeptDeleted(itemId)?.vaultId == vaultId && ItemCounter.markOf(cache, itemId)?.deleted == true) {
            restoreKeptDeleted(itemId, vaultId, doc)
            return
        }
        // INV-SEAL (a): the doc was decrypted from this item's archived envelope under [vaultId]; INV-HOME: only at home.
        // Sealed first, so a restore the seal refuses reads and sends nothing. The restore goes above the item's archived
        // versions (spec 02 section 3), so it is above what any device saw last (one that saw the version deleted keeps a
        // deleted mark at its counter): it is sealed again above them when the first seal is not. A read of them that
        // fails throws before anything is sent, and the item stays in the trash, as when the restore itself gets no answer.
        val bare = doc.copy(attachments = emptyList())
        val first = sealFor(SealProvenance.Envelope(vaultId), itemId, bare)
        val top = archivedTop(itemId, vaultId)
        val firstV = account.itemCounterOf(vaultId, itemId, first.formatVersion, first.blob)
        api.restoreItem(itemId, if (firstV != null && firstV > top) first else sealFor(SealProvenance.Envelope(vaultId), itemId, bare, top))
        sync()
    }

    /**
     * How many files the last restore from this device's trash ([restoreDeleted]) left out because the server no longer
     * holds them (`403 no_grant`): only the restore of an item this device kept deleted leaves any out. 0 before any.
     */
    @Volatile
    var keptDeletedFilesLeftOut: Int = 0
        private set

    /**
     * Restore from this device's trash an item it keeps deleted while the server holds a live row of it (the trash rule):
     * an ordinary edit of that live row, from its rev, sealed one above the mark like every push seal (and above the
     * archived versions when the row carries the conflict flag, [sealQueuedAboveArchived]); sealed and queued under the
     * sync lock, so no pull raises the mark between the seal and the queue. A put the server takes raises the mark and
     * lifts the item's standing as deleted here; the sync after it serves the row. While the put waits for the archived
     * versions, the restore throws that read's failure and the put stays queued, as one that got no answer does.
     */
    private suspend fun restoreKeptDeleted(itemId: String, vaultId: String, doc: ItemDoc) {
        // The files go as a version restore's do: each the live row kept here names is held; each other is checked with the
        // server first (its bytes dropped unread), left out and counted when it answers 403 no_grant, and any other answer
        // stops the restore before anything is queued.
        val keptRow = cache.itemKeptDeleted(itemId)?.takeIf { it.vaultId == vaultId }
            ?: throw ApiException(409, "vault_state_changed", "the kept row of this item changed")
        val liveIds = runCatching { account.decryptItem(keptRow) }.getOrNull()?.attachments.orEmpty().mapTo(HashSet()) { it.id }
        val refs = doc.attachments.filter { ref ->
            if (ref.id in liveIds) return@filter true
            try {
                api.downloadAttachment(ref.id, Attachments.wireLength(ref.size)).fill(0)
                true
            } catch (e: ApiException) {
                if (e.status == 403 && e.code == io.silencelen.andvari.core.model.wire.WireErrors.NO_GRANT) false else throw e
            }
        }
        val m = syncMutex.withLock {
            val row = cache.itemKeptDeleted(itemId)?.takeIf { it.vaultId == vaultId }
                ?: throw ApiException(409, "vault_state_changed", "the kept row of this item changed")
            keptDeletedFilesLeftOut = doc.attachments.size - refs.size
            putMutation(SealProvenance.Envelope(vaultId), itemId, doc.copy(attachments = refs), row.rev).also { cache.enqueue(it) }
        }
        sync()
        floorWaits[itemId]?.let { e -> if (cache.pending().any { it.mutationId == m.mutationId }) throw e }
    }

    /**
     * Item undelete (F49): "Delete forever", a hard delete of a tombstoned item and its versions on the server. An item
     * this device keeps deleted while the server holds a live row of it is this device's own entry: the server's purge refuses a
     * live row, so its kept live row (and any envelope a trash kept of it here) goes, and nothing is sent; the mark stays
     * deleted, so an older version served again is still kept off.
     */
    suspend fun purgeDeleted(itemId: String) {
        if (cache.itemKeptDeleted(itemId) != null && ItemCounter.markOf(cache, itemId)?.deleted == true) {
            cache.atomically {
                cache.setItemKeptDeleted(itemId, null)
                io.silencelen.andvari.core.client.items.ItemStore(cache).forgetTrashed(listOf(itemId))
            }
            return
        }
        api.purgeItem(itemId)
    }

    /**
     * Vaults whose key we hold, personal first then shared by name (mirrors web vaults()).
     *
     * [VaultInfo.type] is DERIVED, not copied (security review 2026-10, root cause A §4.3): "personal"
     * iff the vault is [Account.personalVaultId], which only a UVK-authenticated personal wrap sets: one the
     * server served, one this device cached, or one minted from the human's confirmed choice (there is no
     * automatic migration pick any more). The server's plaintext `type` label is ignored for every decision this feeds:
     * the default destination, the "(shared)" tag, copy-to-Personal, the import target and the sort.
     */
    fun vaultInfos(): List<VaultInfo> = cache.vaults()
        .filter { account.hasVault(it.vaultId) }
        .map { v ->
            val name = account.decryptVaultName(v.vaultId, v.metaBlob)
            val personal = v.vaultId == account.personalVaultId
            VaultInfo(
                vaultId = v.vaultId,
                type = if (personal) "personal" else "shared",
                name = if (!name.isNullOrEmpty() && name != VAULT_NAME_FALLBACK) name else if (personal) "Personal" else "Shared",
                role = account.roleFor(v.vaultId),
            )
        }
        .sortedWith(compareBy({ it.type != "personal" }, { it.name.lowercase() }))

    // ---- personal vault identity + account state (security review 2026-10, root cause A §4, §8.5) ----

    /** The account-state blob (contact pins). Refreshed best-effort on every [sync]. */
    val accountState: AccountStateSync = AccountStateSync(api, account, cache, deviceState = deviceState)

    init {
        // A10: a served row with a malformed id was dropped at the wire ([WireIds]); say so once per pull.
        api.onRefusedIds = { endpoint, refused ->
            pushNotice(LifecycleNotice(account.newItemId(), "", "", "bad-id", parkedCount = refused.size, reason = endpoint))
        }
        // The vouches are bound to the exact key vouched for: a row with no tag is no vouch (the strict decode has none).
        for (v in persistedVouches()) account.authorizeLegacyKey(v.vaultId, v.tag, frozen = v.kind == "frozen")
        loadHeldKeys()
    }

    // ---- device-local trust records (security review 2026-10, plugin scan F1; branch A10) ----
    // Every record is a [TrustRecords] JSON record with a strict decode; a pre-A10 line record migrates on first read.

    private fun persistedVouches(): List<TrustRecords.Vouch> =
        TrustRecords.load(LEGACY_AUTHORIZED_KEY, cache::clientState, cache::setClientState, TrustRecords::decodeVouches, TrustRecords::encodeVouches)

    private fun persistVouches(rows: List<TrustRecords.Vouch>) = cache.setClientState(LEGACY_AUTHORIZED_KEY, TrustRecords.encodeVouches(rows))

    private fun persistedHeldKeys(): List<TrustRecords.HeldKey> =
        TrustRecords.load(HELD_KEYS_KEY, cache::clientState, cache::setClientState, TrustRecords::decodeHeldKeys, TrustRecords::encodeHeldKeys)

    private fun persistHeldKeyRows(rows: List<TrustRecords.HeldKey>) = cache.setClientState(HELD_KEYS_KEY, TrustRecords.encodeHeldKeys(rows))

    private fun persistedMemberGranted(): Set<String> =
        TrustRecords.load(MEMBER_GRANTED_KEY, cache::clientState, cache::setClientState, TrustRecords::decodeIdSet, TrustRecords::encodeIdSet).toSet()

    private fun persistedDeclined(): Set<String> =
        TrustRecords.load(DECLINED_KEY, cache::clientState, cache::setClientState, TrustRecords::decodeTokenSet, TrustRecords::encodeTokenSet).toSet()

    // ---- per-vault held-key memory (security review 2026-10, root cause A, branch A7; R15(g)) ----

    /** Push the persisted held-key tags into the account (the durable record wins). */
    private fun loadHeldKeys() {
        for (h in persistedHeldKeys()) account.rememberHeldKey(h.vaultId, h.tag)
    }

    /** Persist the tag of every vault the account adopted a key for and this device has no tag for yet. A recorded
     *  tag is never overwritten here; only [hardDropLocal] removes one, with the vault. */
    private fun persistHeldKeys() {
        val persisted = persistedHeldKeys()
        val known = persisted.mapTo(HashSet()) { it.vaultId }
        val added = account.heldKeyTagsSnapshot().filterKeys { it !in known }.map { (v, t) -> TrustRecords.HeldKey(v, t) }
        if (added.isNotEmpty()) persistHeldKeyRows(persisted + added)
        persistMemberGranted()
    }

    // ---- removal proofs v2 (security review 2026-10, root cause A §6; branch A7) ----

    /**
     * §6.3 `liveSince`: stamp every vault this device now holds a key for, outside the holding area, that has no
     * stamp yet, with the DEVICE clock. Cleared when the vault leaves the live view ([hardDropLocal]), so a re-add
     * this device sees moves it past every proof minted before the re-add. Never set from a server value.
     */
    private fun markLiveVaults() {
        val now = nowMs()
        for (v in cache.vaults()) {
            val id = v.vaultId
            if (!account.hasVault(id) || cache.getHeld(id) != null || cache.liveSince(id) != null) continue
            cache.setLiveSince(id, now)
        }
        for (g in cache.grants()) {
            val id = g.vaultId
            if (!account.hasVault(id) || cache.getHeld(id) != null || cache.liveSince(id) != null) continue
            cache.setLiveSince(id, now)
        }
    }

    /** §6.3 step 5: THIS device's consumed nonces for [vaultId]. */
    private fun consumedFor(vaultId: String): Set<String> = cache.consumedNonces()[vaultId].orEmpty().mapTo(HashSet()) { it.nonce }

    /** A7 review MEDIUM-2: the account state's consumed nonces for [vaultId] (other devices of this user). */
    private fun accountConsumedFor(vaultId: String): Set<String> = accountState.doc.consumedNonces[vaultId].orEmpty().mapTo(HashSet()) { it.nonce }

    /** A13 (c10): when each of those was consumed (v2: its issuedAt; v1: the consuming device's clock). */
    private fun accountConsumedAtFor(vaultId: String): Map<String, Long> =
        accountState.doc.consumedNonces[vaultId].orEmpty().associate { it.nonce to it.issuedAt }

    /** Called after a personal wrap is stored server-side, so a native host can update its cached
     *  `AccountKeys` (an offline cold start then knows the personal vault without the network). */
    var onPersonalWrapStored: ((io.silencelen.andvari.core.model.PersonalWrap) -> Unit)? = null

    /** Non-null while the human must answer "Which vault is your Personal vault?" (no wrap anywhere). */
    var personalVaultChoices: List<PersonalVaultMigration.Candidate>? = null
        private set

    private val lastPersonalKey = "personal.last"
    private val wrapCacheKey = "personal.wrap"
    private val wrapJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    // A5b M-1: the device's personal memory lives in [deviceState] when the host gives one (it outlives the
    // cache); it is mirrored into the cache's client state so a host without one behaves as before.
    private fun personalGet(key: String): String? = deviceState?.get(key) ?: cache.clientState(key)
    private fun personalSet(key: String, value: String?) {
        deviceState?.set(key, value)
        cache.setClientState(key, value)
    }

    /** The wrap this device cached the last time it authenticated one (UVK-sealed; null if none). */
    private fun cachedPersonalWrap(): io.silencelen.andvari.core.model.PersonalWrap? = personalGet(wrapCacheKey)?.let {
        runCatching { wrapJson.decodeFromString(io.silencelen.andvari.core.model.PersonalWrap.serializer(), it) }.getOrNull()
    }

    private fun rememberPersonalWrap(wrap: io.silencelen.andvari.core.model.PersonalWrap) {
        personalSet(wrapCacheKey, wrapJson.encodeToString(io.silencelen.andvari.core.model.PersonalWrap.serializer(), wrap))
        personalSet(lastPersonalKey, wrap.vaultId)
    }

    /** A9 (M-2): record the designation in this device's account-state copy now; [sync] writes it to the server. */
    private var designationDirty = false

    private fun recordDesignationLocally(vaultId: String) {
        runCatching { accountState.updateLocal { AccountState.withPersonal(it, vaultId, nowMs()) } }.onSuccess { designationDirty = true }
    }

    /** The account's own personal-vault designation (account state, A9), or null when none was ever recorded. */
    fun designatedPersonalVaultId(): String? = accountState.doc.personal?.vaultId

    /** A9 review LOW-2: the default destination, or [NoPersonalVaultException] while no personal vault is in force (§4.3:
     *  no default destination), so the refusal says "Choose a vault for this item." instead of reaching the seal with an
     *  empty vault id (which surfaced as "wrong master password"). */
    private fun personalVaultOrRefuse(): String = account.personalVaultId.ifEmpty { throw NoPersonalVaultException() }

    /** The question's choices, from the cached rows and this client's own key provenance. The server's
     *  `type` label and `role` are not read. */
    fun personalCandidates(): List<PersonalVaultMigration.Candidate> {
        val grants = cache.grants().associateBy { it.vaultId }
        val counts = items().groupingBy { it.vaultId }.eachCount()
        return cache.vaults().filter { account.hasVault(it.vaultId) }.map { v ->
            val g = grants[v.vaultId]
            PersonalVaultMigration.Candidate(
                vaultId = v.vaultId,
                // Our OWN row, key from our UVK wrap, no seal anywhere on the row, and not received as a member.
                ownUvkWrap = account.keyFromOwnUvkWrap(v.vaultId) && g != null && g.userId == account.userId &&
                    g.sealedVk.isNullOrEmpty() && !receivedAsMember(v.vaultId),
                name = account.decryptVaultName(v.vaultId, v.metaBlob),
                itemCount = counts[v.vaultId] ?: 0,
            )
        }
    }

    /**
     * Root cause A §4.3 as amended by the A5 review (H-1) and re-review (A5b), local only, never minting:
     *  - CONFIRMED (a served wrap opened): if this device cached a wrap for a DIFFERENT vault, the device does
     *    not switch: the cached wrap stays in force and the change waits for the human
     *    ([Account.PersonalStatus.CHANGED], [personalChange]; also covers an older wrap replayed, L-2).
     *    Otherwise cache the served wrap (it is UVK-sealed) and remember its vault;
     *  - ABSENT with a cached wrap: the server WITHHELD it, an anomaly; the cached wrap stands; no question;
     *  - ABSENT with nothing cached: ask the human ([personalVaultChoices]); nothing is picked;
     *  - UNREADABLE with a cached wrap that opens: the junk does not discard it
     *    ([Account.PersonalStatus.UNREADABLE_CACHED], L-1);
     *  - UNREADABLE with nothing usable cached: no personal vault; only a re-designation replaces it.
     * A9 (M-2) adds the account's own designation (account state `personal`, UVK-sealed, newest wins): a served wrap it
     * names is CONFIRMED on any device; a served wrap nothing vouches for (no cache and no designation, or a designation
     * for another vault) is a PROPOSAL ([Account.PersonalStatus.PROPOSED]) until the human confirms it or re-designates.
     * The registering device designates the wrap it minted at its first decision.
     */
    private fun decidePersonalLocally() {
        val cached = cachedPersonalWrap()
        val designation = accountState.doc.personal?.vaultId
        when (account.personalStatus) {
            Account.PersonalStatus.CONFIRMED -> {
                personalVaultChoices = null
                val served = account.personalWrap ?: return
                when {
                    // A9 (M-2): the registering device minted this wrap itself: it is the designation from day one.
                    account.personalWrapMintedHere -> {
                        account.personalWrapMintedHere = false
                        recordDesignationLocally(served.vaultId)
                        rememberPersonalWrap(served)
                    }
                    // A9 review LOW-4: a device that never confirmed a personal vault (no cached wrap) asks ONCE, whatever
                    // the designation says: on such a device the account state is as replayable as the wrap (no
                    // high-water mark can tell an older authentic blob from the current one), so a matching designation
                    // proves nothing. The human's confirmation is what makes the device established.
                    cached == null -> account.holdPersonalProposal(designation)
                    // The cached wrap and the served one agree, and the designation (if any) does too: unchanged.
                    cached.vaultId == served.vaultId && (designation == null || designation == served.vaultId) -> rememberPersonalWrap(served)
                    // A5b: the cached wrap stays in force; the served one waits for the human (also a replayed older wrap).
                    // A11 (c01, fail closed): a designation that moves AWAY from the cached vault to the served one is a
                    // notice too, never a silent switch, merged state or not. A high-water mark only detects a blob BELOW
                    // it: a genuine but superseded designation at an intermediate seq above it (re-designated to S, then
                    // repaired to P, and the server serves the S state and wrap) is not detectable as a rollback. Cost:
                    // one tap per device after a genuine re-designation elsewhere. A cached blob that no longer opens
                    // vouches for nothing: the served wrap is then a proposal, not adopted.
                    cached.vaultId != served.vaultId && (designation == null || designation == cached.vaultId || designation == served.vaultId) ->
                        if (!account.holdPersonalChange(cached)) account.holdPersonalProposal(designation)
                    // A9 (M-2): nothing on this device vouches for the served wrap (a designation for a third vault, or
                    // one this device has not merged state for): a proposal, never a silent adoption. Nothing is in force.
                    else -> account.holdPersonalProposal(designation)
                }
            }
            // A9 review LOW-4: a proposal is resolved only by the human ([acceptPersonalChange] after the co-holders were
            // shown, or a reauthed re-designation); a designation arriving later never confirms it on their behalf. It is
            // described against the designation as it stands now, though: one held at hydrate on a first sign-in was held
            // before any account state was read.
            Account.PersonalStatus.PROPOSED -> {
                personalVaultChoices = null
                account.describeProposalAgainst(designation)
            }
            Account.PersonalStatus.WITHHELD, Account.PersonalStatus.CHANGED, Account.PersonalStatus.UNREADABLE_CACHED ->
                personalVaultChoices = null
            // A11 (c00): the cached wrap is checked against the designation here too: withholding the wrap, or serving
            // junk, must not put in force what serving the cached wrap itself would only propose.
            Account.PersonalStatus.UNREADABLE -> {
                if (cached != null) account.applyCachedPersonalWrap(cached, designation)
                personalVaultChoices = if (account.personalStatus == Account.PersonalStatus.UNREADABLE_CACHED ||
                    account.personalStatus == Account.PersonalStatus.PROPOSED) null else emptyList()
            }
            Account.PersonalStatus.ABSENT -> {
                if (cached != null) {
                    account.applyCachedPersonalWrap(cached, designation)
                    personalVaultChoices = if (account.personalStatus == Account.PersonalStatus.WITHHELD ||
                        account.personalStatus == Account.PersonalStatus.PROPOSED) null else emptyList()
                    return
                }
                personalVaultChoices = PersonalVaultMigration.choices(personalCandidates(), personalGet(lastPersonalKey))
            }
        }
    }

    // ---- A5b (M-2): an informed, confirmed choice ----

    private val coHoldersByVault = HashMap<String, List<CoHolder>>()
    private var pendingProposal: PersonalVaultProposal? = null

    /** The vault this device already had as personal: its cached wrap, else the last one it used (L-1). */
    fun devicePersonalVaultId(): String? = cachedPersonalWrap()?.vaultId ?: personalGet(lastPersonalKey)

    private fun originOf(vaultId: String): PersonalChoiceInfo.Origin =
        if (cache.vaults().firstOrNull { it.vaultId == vaultId }?.lastTransfer?.newOwnerUserId == account.userId) {
            PersonalChoiceInfo.Origin.RECEIVED_BY_TRANSFER
        } else PersonalChoiceInfo.Origin.CREATED

    /** One vault as the question and the Settings list show it. [PersonalChoiceInfo.coHolders] is null until
     *  [refreshPersonalChoiceDetails] (or a proposal) loaded it. */
    fun personalChoiceInfo(vaultId: String): PersonalChoiceInfo {
        val row = cache.vaults().firstOrNull { it.vaultId == vaultId }
        return PersonalChoiceInfo(
            vaultId = vaultId,
            name = row?.let { account.decryptVaultName(vaultId, it.metaBlob) }?.takeIf { it != VAULT_NAME_FALLBACK },
            itemCount = items().count { it.vaultId == vaultId },
            origin = originOf(vaultId),
            coHolders = coHoldersByVault[vaultId],
            onThisDevice = vaultId == devicePersonalVaultId(),
        )
    }

    private suspend fun loadCoHolders(vaultId: String): List<CoHolder> {
        val list = api.vaultMembers(vaultId).filter { it.userId != account.userId }
            .map { CoHolder(it.userId, it.displayName, it.email, it.role) }
        coHoldersByVault[vaultId] = list
        return list
    }

    /** Best effort: load who else holds each of [vaultIds] for the lists (an unreachable server leaves null). */
    suspend fun refreshPersonalChoiceDetails(vaultIds: Collection<String>) {
        for (id in vaultIds) runCatching { loadCoHolders(id) }
    }

    /**
     * Step 1 of a designation (the first-time question, a Settings re-designation, or keeping the current vault
     * over a [PersonalChange]): describe the chosen vault for the confirmation. Mints NOTHING and sends nothing
     * but the member lookup. Refuses a vault not keyed from our own UVK wrap, and fails if the co-holders cannot
     * be loaded: the confirmation must be able to name them. Supersedes any earlier proposal.
     */
    suspend fun proposePersonalVault(vaultId: String): PersonalVaultProposal {
        pendingProposal = null
        if (!account.keyFromOwnUvkWrap(vaultId)) throw CryptoException("vault $vaultId is not wrapped under this account's key")
        if (receivedAsMember(vaultId)) throw CryptoException("vault $vaultId came to this account as a member")
        val coHolders = loadCoHolders(vaultId)
        val info = personalChoiceInfo(vaultId)
        return PersonalVaultProposal(vaultId, info.name, info.origin, coHolders, account.personalVaultId.ifEmpty { null })
            .also { pendingProposal = it }
    }

    /** Drop a proposal the human cancelled. */
    fun cancelPersonalProposal() { pendingProposal = null }

    /**
     * Step 2: the human confirmed [proposal] (after reading its name and co-holders). Only the pending proposal
     * this engine issued is accepted, once; anything else throws [IllegalStateException] and mints nothing.
     * A first designation passes a null [signSecret] and sends no proof. A non-null [signSecret] asks for a
     * proved REPLACEMENT of an existing wrap, a road that is closed: [AndvariApi.putPersonalWrapProved] refuses it
     * before anything is sent, so nothing is installed. No password key is ever in the body.
     */
    suspend fun confirmPersonalVault(proposal: PersonalVaultProposal, signSecret: ByteArray?) {
        check(proposal === pendingProposal) { "that personal-vault choice was not confirmed here (or is stale)" }
        // The plain road uses the choice up at once; the proved road only once its own check has passed, so its
        // refusal leaves the choice pending.
        if (signSecret == null) pendingProposal = null
        val wrap = account.buildPersonalWrap(proposal.vaultId)
        val put = io.silencelen.andvari.core.model.PersonalWrapPut(wrap.vaultId, wrap.wrappedVk)
        if (signSecret == null) {
            api.putPersonalWrap(put)
        } else {
            api.putPersonalWrapProved(put, signSecret, account.userId)
            pendingProposal = null
        }
        rememberPersonalWrap(wrap) // before applying, so the new wrap is never mistaken for a change
        account.installDesignatedPersonalWrap(wrap) // the human named it: in force now, whatever was before
        // A9 (M-2): the human's choice is the account's designation, for every device (local first; the refresh writes it).
        runCatching { accountState.update { AccountState.withPersonal(it, wrap.vaultId, nowMs()) } }
        decidePersonalLocally() // clears the question
        onPersonalWrapStored?.invoke(wrap)
    }

    /** Vaults a re-designation may offer: held, keyed from our own UVK wrap (never a seal), and not received as a member. */
    fun redesignationChoices(): List<VaultInfo> = vaultInfos().filter { account.keyFromOwnUvkWrap(it.vaultId) && !receivedAsMember(it.vaultId) }

    /**
     * The old Settings road "This is my personal vault" with a master-password reauth. The road is closed: it refuses
     * with [UnsupportedOperationException] before the account keys are fetched or any key is derived, sends nothing,
     * and leaves the designation, the pending proposal and everything stored as they were. [password] is not read.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun redesignatePersonalVault(proposal: PersonalVaultProposal, password: String) {
        throw UnsupportedOperationException("the personal-vault re-designation road is closed")
    }

    /**
     * Non-null while a served wrap waits for the human: CHANGED (it names another vault than this device's, which stays
     * in force: [PersonalChange.currentVaultId]) or PROPOSED (A9: nothing is in force; `currentVaultId` is the account's
     * designation the served wrap contradicts, or empty when the account has none).
     */
    fun personalChange(): PersonalChange? {
        val served = account.pendingPersonalChange ?: return null
        return when (account.personalStatus) {
            Account.PersonalStatus.CHANGED -> PersonalChange(account.personalVaultId, served.vaultId)
            Account.PersonalStatus.PROPOSED -> PersonalChange(account.proposedAgainstDesignation ?: "", served.vaultId)
            else -> null
        }
    }

    /**
     * The human confirmed the change named by [personalChange]: the served wrap (authenticated under our UVK)
     * is now in force and cached. Mints nothing. Keeping the current vault instead is a re-designation
     * ([proposePersonalVault] + [redesignatePersonalVault]), which replaces the server's copy.
     */
    fun acceptPersonalChange() {
        val change = personalChange()
        check(change != null && personalChangeDescribed == change.servedVaultId) {
            "\"Use the new personal vault\" is offered only after its co-holders were loaded (describePersonalChange)"
        }
        personalChangeDescribed = null
        account.acceptPersonalChange()
        account.personalWrap?.let {
            rememberPersonalWrap(it) // before deciding, or it would read as a change again
            recordDesignationLocally(it.vaultId) // A9 (M-2): the human's confirmation is the account's designation
        }
        decidePersonalLocally()
    }

    // ---- signed grants (security review 2026-10, root cause A §1.4–§1.6, §3.2, §8.2; branch A6) ----

    /**
     * §8.2 step 3, once per cache: a v1-only key is FROZEN (self-wrapped silently) when this cache already held
     * the vault's grant row AND an item that decrypted under it before this release ran here. The server would
     * have had to forge the grant before the upgrade: the trust-on-first-use the household already had. Every
     * v1-only vault that arrives later is legacy-read-only until the human accepts it (or the owner re-issues).
     */
    private fun freezeOnce(decryptedVaults: Set<String>) {
        if (cache.clientState(FREEZE_DONE_KEY) != null) return
        val evidence = cache.grants()
            .filter { g ->
                g.userId == account.userId && g.vaultId in decryptedVaults &&
                    account.keySource(g.vaultId) == Account.KeySource.LEGACY_SEAL
            }
            .map { it.vaultId }
        for (id in evidence) vouchLegacy(id, frozen = true)
        cache.setClientState(FREEZE_DONE_KEY, "1")
    }

    /** Persist and apply a §8.2 vouch for the key [vaultId] holds NOW (bound to that key's tag). */
    private fun vouchLegacy(vaultId: String, frozen: Boolean) {
        val tag = account.legacyKeyTag(vaultId) ?: return
        val others = persistedVouches().filterNot { it.vaultId == vaultId }
        persistVouches(others + TrustRecords.Vouch(vaultId, tag, if (frozen) "frozen" else "confirmed"))
        account.authorizeLegacyKey(vaultId, tag, frozen)
    }

    /** Re-run the key precedence for cached rows whose key is not held; decrypt the cached items of any vault that
     *  became readable. */
    private fun reevaluateGrants() {
        val newlyHeld = HashSet<String>()
        for (g in cache.grants()) {
            if (g.userId != account.userId) continue
            val held = account.hasVault(g.vaultId)
            if (held || cache.getHeld(g.vaultId) != null) continue
            runCatching { account.addGrant(g) }
            if (!held && account.hasVault(g.vaultId)) newlyHeld.add(g.vaultId)
        }
        if (newlyHeld.isEmpty()) return
        for (w in cache.envelopes()) {
            if (w.deleted || w.vaultId !in newlyHeld) continue
            // INV-HOME (A13, c05; the hydrate twin): a kept row is admitted against home(itemId) and HOMES the item once
            // it is applied here. Without the home, the next row for this itemId under another held vault took NEW_HOME
            // and quarantined this genuine one.
            if (!admitHome(w)) {
                // The row goes, and its landed copy sources with it, in one transaction.
                cache.atomically {
                    cache.deleteItem(w.itemId)
                    dropLandedIfUnflagged(w.itemId)
                }
                continue
            }
            runCatching {
                cache.upsertItem(w, VaultItem(w.itemId, w.vaultId, w.rev, w.updatedAt, account.decryptItem(w)))
                homeApplied(w)
            }
        }
    }

    /** §1.4 anomalies, once per vault per engine ("the server may be misbehaving — tell your admin"). */
    private fun surfaceGrantStates() {
        for ((vaultId, verdict) in account.grantAnomalies()) {
            if (!keyAnomaliesShown.add("grant-anomaly|$vaultId|${verdict.code}")) continue
            pushNotice(LifecycleNotice(account.newItemId(), vaultId, "", "grant-anomaly", reason = verdict.code))
        }
    }

    private val selfWrapsPosted = mutableSetOf<String>()

    /** §3.2: post the member self-wrap for every held key [Account.selfWrapAuthorized] vouches for. Best effort. */
    private suspend fun postAuthorizedSelfWraps() {
        for (g in cache.grants()) postSelfWrapIfAuthorized(g)
    }

    private suspend fun postSelfWrapIfAuthorized(g: WireGrant): Boolean {
        if (g.vaultId in selfWrapsPosted || !account.needsSelfWrap(g) || !account.selfWrapAuthorized(g.vaultId)) return false
        return runCatching {
            api.putGrantSelfWrap(g.vaultId, io.silencelen.andvari.core.model.SelfWrapRequest(account.buildSelfWrap(g.vaultId)))
            selfWrapsPosted.add(g.vaultId)
        }.isSuccess
    }

    /** Pending invitations the human has not declined. */
    fun pendingInvitations(): List<PendingInvitation> {
        val declined = persistedDeclined()
        // A vault held only through an unvouched legacy seal whose row now carries a pending v2 grant is listed
        // too: verifying the sender confirms the key (it is off the review card, A6 review LOW-2).
        return account.pendingGrants().filter {
            it.grantIdB64 !in declined && (!account.hasVault(it.vaultId) || account.isLegacyReadOnly(it.vaultId))
        }
            .map { PendingInvitation(it.vaultId, it.fromUserId, it.grantIdB64) }
    }

    /** Who the SERVER says sent [inv] (display name + the key a human must verify). Untrusted. */
    suspend fun invitationSender(inv: PendingInvitation): UserLookupResponse = api.userIdentity(inv.fromUserId)

    /**
     * Accept [inv] (§1.6): run the verification ceremony for its sender (the human TYPED the sender's 32-hex code,
     * read from THEIR screen), then re-run §1.4. True only when the grant now verifies and the vault is adopted.
     * A wrong code pins nothing and adopts nothing.
     */
    suspend fun acceptInvitation(inv: PendingInvitation, typedCode: String): Boolean {
        val served = api.userIdentity(inv.fromUserId)
        if (served.userId != inv.fromUserId) return false
        verifyMemberTyped(served, typedCode) ?: return false
        return afterInvitationPin(inv)
    }

    /** As [acceptInvitation], with a scan of the sender's identity QR (full-length compare). */
    suspend fun acceptInvitationQr(inv: PendingInvitation, qrPayload: String): Boolean {
        val served = api.userIdentity(inv.fromUserId)
        if (served.userId != inv.fromUserId) return false
        verifyMemberQr(served, qrPayload) ?: return false
        return afterInvitationPin(inv)
    }

    private suspend fun afterInvitationPin(inv: PendingInvitation): Boolean {
        reevaluateGrants()
        surfaceGrantStates()
        val adopted = account.hasVault(inv.vaultId) && account.keySource(inv.vaultId) == Account.KeySource.SIGNED_GRANT
        if (adopted) cache.grants().firstOrNull { it.vaultId == inv.vaultId }?.let { postSelfWrapIfAuthorized(it) }
        return adopted
    }

    /** "Decline": hide [inv] on this device (by grantId, so a re-issued grant asks again). */
    fun declineInvitation(inv: PendingInvitation) {
        cache.setClientState(DECLINED_KEY, TrustRecords.encodeTokenSet(persistedDeclined() + inv.grantIdB64))
    }

    /** §8.2 "Review your shared vaults": the vaults readable only through an unconfirmed v1 seal. */
    fun legacyReviewVaults(): List<LegacyVaultReview> {
        // A6 review LOW-2: vaults whose v2 field failed or awaits verification are not offered for trust on first use.
        val ids = (account.legacyReadOnlyVaultIds() - account.grantAnomalies().keys - account.pendingGrants().map { it.vaultId }.toSet())
            .filterNot { account.heldKeyContradictsVouch(it) }.toSet() // the vouch gate
        if (ids.isEmpty()) return emptyList()
        val counts = items().groupingBy { it.vaultId }.eachCount()
        return cache.vaults().filter { it.vaultId in ids }.map { v ->
            LegacyVaultReview(v.vaultId, account.decryptVaultName(v.vaultId, v.metaBlob)?.takeIf { it != VAULT_NAME_FALLBACK }, counts[v.vaultId] ?: 0)
        }.sortedBy { it.vaultId }
    }

    /** The owner the SERVER reports for [vaultId] (the review card labels it as server-reported). */
    suspend fun reportedOwner(vaultId: String): CoHolder? =
        api.vaultMembers(vaultId).firstOrNull { it.role == "owner" }?.let { CoHolder(it.userId, it.displayName, it.email, it.role) }

    /**
     * The human pressed "Accept" on the review card (Q7, trust on first use): this device vouches for the v1-only
     * key of [vaultId]. Persisted, the read-only state lifts, and the self-wrap is posted.
     */
    suspend fun acceptLegacyVault(vaultId: String) {
        if (!account.isLegacyReadOnly(vaultId)) throw VaultNotAwaitingReviewException(vaultId)
        // A6 review LOW-2: a row whose v2 field failed or awaits verification is never an "Accept anyway".
        check(!account.heldKeyContradictsVouch(vaultId)) { "vault $vaultId holds a key this device's earlier vouch contradicts" }
        check(vaultId !in account.grantAnomalies() && account.pendingGrants().none { it.vaultId == vaultId }) {
            "vault $vaultId has a grant that failed verification or awaits it; it cannot be accepted on trust"
        }
        vouchLegacy(vaultId, frozen = false)
        // Sharing review 2026-11 (item 3): its key's proofs count from now on, so the offers and handovers under it are
        // looked at again (quietly: what they say was already seen).
        cache.vaults().firstOrNull { it.vaultId == vaultId }?.let { v -> runCatching { applyTransferState(v, noticeable = false) } }
        cache.grants().firstOrNull { it.vaultId == vaultId }?.let { postSelfWrapIfAuthorized(it) }
    }

    // ---- owner side (§1.5, §8.2 step 4) ----

    /** How a served identity relates to this device's pins, for the add-member flow (§1.5, §7.2). */
    enum class MemberPinState {
        /** Pinned, current on this device, and the served key is the pinned key: no fingerprint step. */
        PINNED,

        /** Pinned (here, or on another device of this account: item 9), but the server now serves ANOTHER key for them:
         *  refuse, and verify again in person. */
        KEY_CHANGED,

        /** Not pinned here (or the pin is not current on this device, L-3): run the verification ceremony. */
        NEEDS_VERIFICATION,
    }

    fun memberPinState(served: UserLookupResponse): MemberPinState = memberPinState(served.userId, served.identityPub)

    /**
     * Who an add for [userId] (the lookup's answer to [typedEmail]) would reach, by this account's pins (security review
     * 2026-10, branch A11, q00): Match (the pin records the typed email), Legacy (a pin with no recorded email: REFUSED,
     * the host offers the verification ceremony again with the typed email, which records it; review LOW-1), Mismatch
     * (refused), Unpinned (no pin current here). A host's
     * confirm screen renders from this, never from the lookup's `displayName`; [addVaultMember] re-checks it.
     */
    fun addMemberIdentity(typedEmail: String, userId: String): ContactPin.AddIdentity {
        val c = ContactPin.addIdentity(userId, typedEmail, accountState.contacts())
        return when (c) {
            is ContactPin.AddIdentity.Match -> if (accountState.isCurrent(c.pin)) c else ContactPin.AddIdentity.Unpinned
            is ContactPin.AddIdentity.Legacy -> if (accountState.isCurrent(c.pin)) c else ContactPin.AddIdentity.Unpinned
            else -> c
        }
    }

    fun memberPinState(userId: String, servedIdentityPub: String): MemberPinState {
        val state = ContactPin.pinState(accountState.doc, ServedIdentity(userId, servedIdentityPub))
        val pin = accountState.currentPin(userId)
            // Sharing review 2026-11 (item 9): a pin another device of this account made, not yet confirmed here, still
            // records the key that was verified. A served key that differs from it shows as changed, never as merely
            // unverified; either way nothing is done for them here until they are verified on this device.
            ?: return if (state == ContactPin.PinState.PINNED_MISMATCH) MemberPinState.KEY_CHANGED else MemberPinState.NEEDS_VERIFICATION
        return when (state) {
            ContactPin.PinState.PINNED_MATCH -> if (pin.userId == userId) MemberPinState.PINNED else MemberPinState.NEEDS_VERIFICATION
            ContactPin.PinState.PINNED_MISMATCH -> MemberPinState.KEY_CHANGED
            ContactPin.PinState.UNPINNED -> MemberPinState.NEEDS_VERIFICATION
        }
    }

    // ---- grant authority (security review 2026-10, root cause A, branch A6b) ----
    //
    // THE INVARIANT: this client never signs or seals a vault key to a user unless (a) a human on this device
    // confirmed that (vault, user) pair now ([addVaultMember] from the add-member screen, [confirmReissue] from the
    // "Legacy grants" list), or (b) the pair is in this account's UVK-authenticated issued-grants record for the SAME
    // identity key ([reissueGrant]). And no owner-only signing action (add member, re-issue, transfer offer) runs on
    // the strength of the server's `role=owner` label: it needs this account's own owned-vaults record ([ownsVault]),
    // written at creation, at transfer accept, or by a password-reauthed "You own <vault>?" ([confirmOwnership]).
    // The server's member list and `legacyGrant` flag only decide what is SHOWN.

    /** True when this account's own evidence (account state, UVK-authenticated) says it owns [vaultId]. */
    fun ownsVault(vaultId: String): Boolean = accountState.owns(vaultId)

    /**
     * The server reports this account as [vaultId]'s owner, but this account has no evidence of it: the vault was
     * created before A6b, or on a device whose record never synced. The first owner action asks "You own <vault>?".
     */
    fun ownershipNeedsConfirmation(vaultId: String): Boolean =
        account.hasVault(vaultId) && account.serverRoleFor(vaultId) == "owner" && !ownsVault(vaultId) &&
            vaultId != account.personalVaultId

    private fun requireOwned(vaultId: String) {
        if (!ownsVault(vaultId)) throw OwnershipNotConfirmedException(vaultId)
    }

    private var pendingOwnershipClaim: OwnershipClaim? = null

    /** A6b review MEDIUM-1: this device first adopted [vaultId]'s key as a MEMBER (a seal, a v2 grant, a non-owner
     *  row), now or in an earlier session (the durable record; the in-memory bit is rebuilt from served rows). */
    fun receivedAsMember(vaultId: String): Boolean =
        account.keyArrivedByMemberGrant(vaultId) || vaultId in persistedMemberGranted() ||
            accountState.doc.receivedAsMember(vaultId)

    private fun persistMemberGranted() {
        val persisted = persistedMemberGranted()
        val added = cache.vaults().map { it.vaultId }.filter { it !in persisted && account.keyArrivedByMemberGrant(it) }
        if (added.isNotEmpty()) cache.setClientState(MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(persisted + added))
    }

    /**
     * A6b carry-forward LOW-R (A1b): every vault THIS device recorded as received-as-member joins the account state too
     * (UVK-sealed, union-merged, add-only), so a fresh device of the same account whose first served row is
     * owner-shaped still asks for the transfer acknowledgement. Best effort: a failed write is retried next sync.
     */
    private suspend fun flushMemberReceived() {
        val local = persistedMemberGranted().filter { !accountState.doc.receivedAsMember(it) }
        if (local.isEmpty()) return
        val at = nowMs()
        runCatching { accountState.update { d -> AccountState.withMemberReceived(d, local, at) } }
    }

    /**
     * Step 1 of "You own <vault>?" (A6b review MEDIUM-1): what the confirmation must show, loaded BEFORE it is offered.
     * Everything but [OwnershipClaim.receivedAsMember] is what the SERVER reports (who it lists as owner, its last
     * completed transfer, the co-holders); it informs, it decides nothing. Mints nothing. Refuses a vault whose key
     * does not come from this account's own UVK wrap, and THROWS when the members cannot be loaded (the dialog must
     * name them). Supersedes any earlier claim.
     */
    suspend fun describeOwnership(vaultId: String): OwnershipClaim {
        pendingOwnershipClaim = null
        if (!account.hasVault(vaultId) || !account.keyFromOwnUvkWrap(vaultId) || account.isLegacyReadOnly(vaultId) ||
            account.heldKeyContradictsVouch(vaultId)
        ) throw VaultKeyNotVerifiedException(vaultId)
        val members = api.vaultMembers(vaultId).map { CoHolder(it.userId, it.displayName, it.email, it.role) }
        val row = cache.vaults().firstOrNull { it.vaultId == vaultId }
        val lt = row?.lastTransfer
        return OwnershipClaim(
            vaultId = vaultId,
            vaultName = row?.let { account.decryptVaultName(vaultId, it.metaBlob) }?.takeIf { it != VAULT_NAME_FALLBACK },
            reportedOwner = members.firstOrNull { it.role == "owner" },
            lastTransferTo = lt?.let { t -> members.firstOrNull { it.userId == t.newOwnerUserId } ?: CoHolder(t.newOwnerUserId, "", "", "") },
            lastTransferSeq = lt?.seq,
            coHolders = members.filter { it.userId != account.userId },
            origin = originOf(vaultId),
            receivedAsMember = receivedAsMember(vaultId),
        ).also { pendingOwnershipClaim = it }
    }

    /** Drop a claim the human cancelled. */
    fun cancelOwnershipClaim() { pendingOwnershipClaim = null }

    /**
     * Step 2, "You own <vault>?" confirmed (A6b): only the claim this engine described ([describeOwnership]) and still
     * holds; a fresh master-password reauth checked on this device against the UVK this session holds
     * ([Account.verifyPassword]); and, for a vault this device received as a MEMBER, the human's explicit second
     * acknowledgement [transferredToMe] ("This vault's owner transferred it to me": a genuine owner whose vault was
     * transferred to them before A6b is in exactly this state, so it is not refused outright). Records [vaultId] as owned.
     */
    suspend fun confirmOwnership(claim: OwnershipClaim, password: String, transferredToMe: Boolean = false) {
        check(claim === pendingOwnershipClaim) { "that ownership confirmation was not described here (or is stale)" }
        val vaultId = claim.vaultId
        if (!account.hasVault(vaultId) || !account.keyFromOwnUvkWrap(vaultId) || account.isLegacyReadOnly(vaultId) ||
            account.heldKeyContradictsVouch(vaultId)
        ) throw VaultKeyNotVerifiedException(vaultId)
        if (receivedAsMember(vaultId) && !transferredToMe) throw OwnershipTransferAckRequiredException(vaultId)
        val keys = api.accountKeys()
        // A6b carry-forward (A1b): a salt this session did not unlock with (a password change or KDF upgrade since) can
        // never verify; say how to recover instead of "that master password isn't right".
        if (!account.sessionSaltCurrent(keys)) throw ReauthStaleSessionException()
        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { account.verifyPassword(password, keys) }
        if (!ok) throw ReauthFailedException()
        pendingOwnershipClaim = null
        accountState.update { AccountState.withOwned(it, vaultId, nowMs()) }
    }

    /** Create a shared vault (owner): this account's own evidence that it owns it is recorded at once. */
    suspend fun createSharedVault(name: String): String {
        val nv = account.buildCreateSharedVault(name)
        try {
            api.createVault(nv.request)
        } catch (e: Throwable) {
            account.removeVault(nv.vaultId) // roll back the optimistic local registration
            throw e
        }
        runCatching { accountState.update { AccountState.withOwned(it, nv.vaultId, nowMs()) } }
        reconcileSync()
        return nv.vaultId
    }

    private fun keyHash(identityPubB64: String): String = Bytes.toHexLower(account.cryptoProvider().sha256(Bytes.fromB64(identityPubB64)))

    private suspend fun recordIssued(vaultId: String, pin: Contact) {
        runCatching { accountState.update { AccountState.withIssued(it, vaultId, pin.userId, keyHash(pin.identityPub), nowMs()) } }
    }

    private val legacyRowsByVault = HashMap<String, List<LegacyGrantRow>>()

    /** Vaults a verified transfer moved away from this account during a pull; tombstoned at the end of [sync]. */
    private val ownershipReleases = LinkedHashSet<String>()

    private suspend fun flushOwnershipReleases() {
        if (ownershipReleases.isEmpty()) return
        val ids = ownershipReleases.toList()
        // A9 (LOW): the set is cleared only once the record took (locally at least); a release the write could not even
        // adopt (a newer client owns the format) stays queued for the next sync instead of silently never retrying.
        runCatching { accountState.update { d -> ids.fold(d) { acc, id -> AccountState.withoutOwned(acc, id, nowMs()) } } }
            .onSuccess { ownershipReleases.removeAll(ids.toSet()) }
    }

    /**
     * The "Legacy grants" list for [vaultId] (§8.2 step 4, A6b): the members the SERVER lists as still holding only a
     * v1 grant (a hint), each with the vault name and, when pinned and current here, the member's VERIFIED label.
     * Loading it signs NOTHING (security review 2026-10, A9, M-3): every re-issue is the owner's per-row confirmation
     * ([confirmReissue]). The former rule (b), a prompt-free renewal of pairs in the issued-grants record, is gone: the
     * record is UVK-authentic but relayed by the server, which can withhold the removal tombstone from a device that
     * never saw it and then list the removed member, so "in the record" was not "the owner still wants this". The record
     * now only annotates the row ([LegacyGrantRow.previouslySharedAt]). Never called by [sync]. Throws when the member
     * list cannot be loaded.
     */
    suspend fun loadLegacyGrants(vaultId: String): List<LegacyGrantRow> {
        legacyRowsByVault.remove(vaultId)
        if (!account.hasVault(vaultId) || account.isLegacyReadOnly(vaultId)) return emptyList()
        val members = api.vaultMembers(vaultId)
        val name = cache.vaults().firstOrNull { it.vaultId == vaultId }?.let { account.decryptVaultName(vaultId, it.metaBlob) }
            ?.takeIf { it != VAULT_NAME_FALLBACK }
        val owned = ownsVault(vaultId)
        val rows = mutableListOf<LegacyGrantRow>()
        for (m in members) {
            if (m.legacyGrant != true || m.role == "owner" || m.userId == account.userId) continue
            val state = memberPinState(m.userId, m.identityPub)
            val pin = accountState.currentPin(m.userId)
            val sharedAt = accountState.issued(vaultId, m.userId)?.at?.takeIf { it > (issuedTombstoneHere(vaultId, m.userId) ?: -1L) }
            rows.add(LegacyGrantRow(vaultId, name, m.userId, m.displayName, m.email, m.identityPub, pin?.label?.takeIf { state == MemberPinState.PINNED }, state, owned, sharedAt))
        }
        legacyRowsByVault[vaultId] = rows
        return rows
    }

    // ---- A9 (M-3): the removing device's own durable tombstones ----

    /** The ms at which THIS device removed [userId] from [vaultId] (durable device state), or null. */
    private fun issuedTombstonesHere(): List<TrustRecords.Tombstone> =
        TrustRecords.load(ISSUED_TOMBSTONES_KEY, ::personalGet, ::personalSet, TrustRecords::decodeTombstones, TrustRecords::encodeTombstones)

    private fun issuedTombstoneHere(vaultId: String, userId: String): Long? =
        issuedTombstonesHere().filter { it.vaultId == vaultId && it.userId == userId }.maxOfOrNull { it.at }

    private fun recordIssuedTombstoneHere(vaultId: String, userId: String, at: Long) {
        val rows = issuedTombstonesHere().filterNot { it.vaultId == vaultId && it.userId == userId }
        personalSet(ISSUED_TOMBSTONES_KEY, TrustRecords.encodeTombstones(rows + TrustRecords.Tombstone(vaultId, userId, at)))
    }

    // ---- sharing review 2026-11 (finding 1): the offers this account made to hand a vault over ----
    //
    // A transfer's proofs are MACs under the vault's key, which every member holds, so a proof that checks says only
    // that some member, with the server, made it. An owner's handover is recognised by this account's own record of the
    // offers it made: written before an offer is sent and marked cancelled before a cancel is sent, on this device and in
    // the account state every device of the account reads.

    private val offersJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val offersSerializer = kotlinx.serialization.builtins.ListSerializer(OwnOffer.serializer())

    /** This device's own record of the offers it made ([OWN_OFFERS_KEY]). */
    private fun ownOffersHere(): List<OwnOffer> = personalGet(OWN_OFFERS_KEY)?.let { raw ->
        runCatching { offersJson.decodeFromString(offersSerializer, raw) }.getOrNull()
    }.orEmpty()

    /** Every offer this account made, by its account state and this device's record; a cancel in either one wins. */
    fun ownOffers(): List<OwnOffer> = AccountState.mergeOffers(accountState.doc.ownOffers + ownOffersHere())

    /** True when [offerId] is an offer this account made, for [vaultId] to [toUserId], and has not cancelled. */
    fun isOwnLiveOffer(vaultId: String, offerId: String, toUserId: String): Boolean =
        ownOffers().any { it.offerId == offerId && it.vaultId == vaultId && it.toUserId == toUserId && it.cancelledAt == null }

    /** Put [offers] on record: this device first, then account state (local first there too, so in force here even when
     *  the write fails; the next sync writes it back). */
    private suspend fun recordOwnOffers(offers: List<OwnOffer>) {
        val valid = offers.filter { AccountState.isOwnOffer(it) }
        if (valid.isEmpty()) return
        personalSet(OWN_OFFERS_KEY, offersJson.encodeToString(offersSerializer, AccountState.mergeOffers(ownOffersHere() + valid)))
        runCatching { accountState.update { AccountState.withOwnOffers(it, valid) } }
    }

    /** Mark this account's offers that [which] picks as cancelled now, wherever they were recorded. */
    private suspend fun cancelOwnOffers(which: (OwnOffer) -> Boolean) {
        val at = nowMs()
        recordOwnOffers(ownOffers().filter { it.cancelledAt == null && which(it) }.map { it.copy(cancelledAt = at) })
    }

    /**
     * Sharing review 2026-11 (item 3): proofs under a vault's key count only when this device trusts that key, which it
     * does not for a vault awaiting review (only an unconfirmed v1 seal vouches for its key) nor for one whose held key
     * contradicts this device's earlier vouch. Under such a key no offer is listed and no proof verifies.
     */
    private fun lifecycleKeyTrusted(vaultId: String): Boolean = !account.isLegacyReadOnly(vaultId) && !account.heldKeyContradictsVouch(vaultId)

    /** The rows the last [loadLegacyGrants] for [vaultId] returned (empty until one ran). */
    fun legacyGrantRows(vaultId: String): List<LegacyGrantRow> = legacyRowsByVault[vaultId].orEmpty()

    /**
     * The owner tapped "Re-share <vault> with <member>" on [row]. The old way of re-sharing (a grant re-issued on the
     * member's row) is gone; members are added through the vault's log. Refused before anything is sent.
     */
    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    suspend fun confirmReissue(row: LegacyGrantRow): Unit = throw OldGrantLineRemovedException(row.vaultId)

    // ---- A5b review LOW-1 / LOW-2: "Use the new personal vault" only once its co-holders loaded ----

    private var personalChangeDescribed: String? = null

    /**
     * Load what "Use the new personal vault" would mean: the new vault's co-holders (as the server reports them)
     * and origin. THROWS when the member lookup fails, and then [acceptPersonalChange] stays refused: the human
     * may only switch to a vault whose co-holders they were shown. Keeping the current vault needs nothing.
     */
    suspend fun describePersonalChange(): PersonalChangeDetails {
        personalChangeDescribed = null
        val change = personalChange() ?: throw IllegalStateException("no personal-vault change is pending")
        val coHolders = loadCoHolders(change.servedVaultId)
        val nameOf = { id: String ->
            cache.vaults().firstOrNull { it.vaultId == id }?.let { account.decryptVaultName(id, it.metaBlob) }?.takeIf { it != VAULT_NAME_FALLBACK }
        }
        personalChangeDescribed = change.servedVaultId
        return PersonalChangeDetails(change.currentVaultId, nameOf(change.currentVaultId), change.servedVaultId, nameOf(change.servedVaultId), coHolders, originOf(change.servedVaultId))
    }

    // ---- "Verify a household member" (root cause A §7.2), shared by the native screens ----

    /** This account's identity QR payload, over the SEED-DERIVED key (never a server value). */
    fun identityQrPayload(): String = IdentityQr.compose(account.cryptoProvider(), account.userId, account.identityPub)

    /** Find a member by email. The returned key is UNTRUSTED until [verifyMemberTyped]/[verifyMemberQr]. */
    suspend fun lookupMember(email: String): io.silencelen.andvari.core.model.UserLookupResponse = api.lookupUser(email)

    /**
     * Pin [served] iff the human-typed [typed] (their 32 hex, read from THEIR screen) matches SHA-256 of the
     * key the server serves for them. Null (nothing pinned) on a mismatch.
     */
    suspend fun verifyMemberTyped(served: io.silencelen.andvari.core.model.UserLookupResponse, typed: String, verifiedEmail: String? = null): Contact? {
        // A11 (q00): [verifiedEmail] is the address the human typed to find them (recorded on the pin), never a served one.
        val c = ContactPin.fromTyped(account.cryptoProvider(), typed, ServedIdentity(served.userId, served.identityPub), served.displayName, nowMs(), verifiedEmail) ?: return null
        accountState.pin(c)
        return c
    }

    /** Pin [served] iff a scanned identity QR matches the served key at FULL length. */
    suspend fun verifyMemberQr(served: io.silencelen.andvari.core.model.UserLookupResponse, qrPayload: String, verifiedEmail: String? = null): Contact? {
        val c = ContactPin.fromQr(account.cryptoProvider(), qrPayload, ServedIdentity(served.userId, served.identityPub), served.displayName, nowMs(), verifiedEmail) ?: return null
        accountState.pin(c)
        return c
    }

    /** One-tap pin from a members list (§8.2 step 6): the same typed comparison, against the key the member row
     *  carries. Nothing is pinned on a mismatch. */
    suspend fun verifyMemberTyped(member: VaultMemberSummary, typed: String): Contact? =
        verifyMemberTyped(UserLookupResponse(member.userId, member.displayName, member.identityPub), typed)

    /** Remove a pin (tombstoned). */
    suspend fun unpinMember(userId: String) = accountState.unpin(userId)

    /**
     * Held envelopes this build cannot decrypt because their formatVersion is newer than
     * [Account.ITEM_FORMAT_VERSION] (fail-closed, spec 02 §3) — items that exist but
     * silently vanish from [items]. Excludes tombstones and vaults whose VK is missing
     * (those aren't an app-version problem). Drives the "N items need an app update"
     * banner on the native clients.
     */
    fun needsUpdateCount(): Int = cache.envelopes().count {
        !it.deleted && account.hasVault(it.vaultId) && it.formatVersion > Account.ITEM_FORMAT_VERSION
    }

    /**
     * Push any queued mutations first (crash recovery), then pull deltas, THEN surface
     * denied writes — a denied flush must never abort the pull that delivers
     * `removedGrants` (F21, spec 03 §4): the purge/notice and the denied verdict land in
     * ONE cycle, and denials whose vault the pull revealed as in-grace are PARKED
     * (replayable on restore), not surfaced as failures.
     *
     * The whole cycle is [syncMutex]-serialized: concurrent callers (the 5-min poll, a
     * user refresh, a save's reconcile) must never interleave, or one cycle's stale pull
     * could classify another cycle's staged denial (see [surfaceStagedDenials]).
     */
    suspend fun sync() = syncMutex.withLock {
        // A new sync: a conflict copy's file that does not open counts once in it (ConflictCopyFiles.run).
        copyPass = account.newItemId()
        pruneHolding()
        rejectedMutationIds.clear() // H03: per-row verdicts are consumed by the save that sent them; a background cycle starts clean
        // The bounds of one sync: a clear sent again after a conflict, and a delete sent again past a clean-up.
        clearedAgain.clear()
        deletedAgain.clear()
        flushQueue()
        pull()
        surfaceStagedDenials()
        // §4.2: best effort, never fails the sync. Then root cause A §4.3 (A5 review H-1): local, never mints — and since
        // A9 (M-2) it reads the account's designation, so the refresh comes FIRST; a designation this device recorded
        // (register, an accepted change) is written back by one more refresh.
        // A11 (c01): the decision no longer reads whether this device merged account state before the refresh; a
        // designation moving away from the cached vault is always the human's call.
        // Finding 1: a handover held back for this account's record of its own offers is decided once the record was read.
        if (runCatching { accountState.refresh() }.isSuccess) decideHeldHandovers()
        decidePersonalLocally()
        if (designationDirty) {
            designationDirty = false
            runCatching { accountState.refresh() }
        }
        // Root cause A (branch A6). Pins may have changed: re-run §1.4 for rows not yet adopted (pending
        // invitations, legacy keys an owner re-issued). Then the member self-wrap (§3.2), minted ONLY for a key
        // from a verified v2 grant or a v1 key this device froze or the human confirmed (never for a key only an
        // unconfirmed v1 seal vouches for: the A1 laundering bug). The owner's §8.2 step 4 re-issue is NOT run here
        // (A6b): it needs the owner's confirmation, or the issued-grants record, through the "Legacy grants" list.
        reevaluateGrants()
        persistHeldKeys()
        markLiveVaults()
        surfaceGrantStates()
        postAuthorizedSelfWraps()
        flushOwnershipReleases()
        flushMemberReceived()
    }

    /**
     * Rebuild the account + decrypted working set from the durable cache — called once
     * after Account.unlock, before the first sync(). Grants/vaults are pull DELTAS
     * (spec 03 §4): once the cursor moved past them they never re-send, so cold start
     * MUST reconstruct keys purely from persisted rows. Undecryptable envelopes are
     * retried here on every launch (e.g. after an upgrade or a later-opened grant).
     */
    fun hydrate() {
        loadHeldKeys() // A7: the durable record first (a rolled-back pull re-hydrates through here too)
        for (g in cache.grants()) {
            runCatching { account.addGrant(g) } // role applies unconditionally; key opens if missing
        }
        // Root cause A §4.3 (A5 H-1, A5b): the served personal wrap was judged at unlock; here it is checked
        // against the wrap this device cached (withheld, junk, or naming another vault). With no wrap anywhere
        // the human is asked; nothing is picked automatically and the server's `type` label is not an input.
        decidePersonalLocally()
        val decryptedVaults = HashSet<String>()
        // What the per-item counter keeps off while the cache is read: said once, at the end.
        val replays = ItemCounter.ReplayTally()
        seedDeletedMarks()
        for (w in cache.envelopes()) {
            // INV-HOME (A1b): rebuild/confirm the home from the cached rows (an upgraded cache records its homes here);
            // a cached row that contradicts a recorded home is quarantined, never decrypted into the working set.
            if (!admitHome(w)) {
                // The row goes, and its landed copy sources with it, in one transaction.
                cache.atomically {
                    cache.deleteItem(w.itemId)
                    dropLandedIfUnflagged(w.itemId)
                }
                continue
            }
            if (w.deleted || !account.hasVault(w.vaultId)) continue
            runCatching {
                val (doc, itemV) = account.decryptItemCounted(w)
                decryptedVaults.add(w.vaultId)
                // Judged against the mark before it is shown: a row stored while it could not be judged is caught here.
                if (shownAfterJudging(w, doc, itemV, replays)) {
                    cache.upsertItem(w, VaultItem(w.itemId, w.vaultId, w.rev, w.updatedAt, doc))
                    homeApplied(w)
                    // The mark rises from what the cache holds (an upgraded device seeds its marks here); never lowered.
                    ItemCounter.seeded(cache, w.itemId, itemV)
                }
            }
        }
        judgeUnjudged(replays)
        tellReplays(replays)
        freezeOnce(decryptedVaults)
        // Reload durably staged denials (F21): a process death between a denial and the
        // pull that classifies it must not destroy the edit. stagedBefore=0 → the first
        // completed pull after this restart is fresh enough to classify them.
        // LC-1: `wasReplay` is an in-memory nicety (it only picks the NOTICE wording for a
        // genuine refusal), so reloading it as false is safe — the park-vs-drop verdict is
        // taken from the vault's held state, never from this flag. Worst case after a crash:
        // a recovered edit refused on a live vault surfaces as a normal denial, not a calm one.
        for (m in cache.stagedDenied()) {
            preParkedByVault.getOrPut(m.vaultId) { mutableListOf() }.add(StagedDenial(m, 0))
        }
        // Rebuild incoming-transfer state (spec 03 §11): a pending-offer row is NOT
        // re-delivered while the offer merely pends (only cancel/expiry/re-designate/
        // accept re-deliver it), so the verified consent surface must be recomputed from
        // the cached rows or a restart mid-offer loses the offer until the owner acts.
        // noticeable=false: rebuilding must never re-fire completion/anomaly notices for
        // rows already seen before the restart. Idempotent per row (it starts by clearing
        // the vault's entry), and a verified-completion sighting still advances the
        // durable seq floor — an apply-time verification skip is retried here.
        for (v in cache.vaults()) {
            runCatching { applyTransferState(v, noticeable = false) }
        }
        persistHeldKeys()
        markLiveVaults()
        surfaceKeyAnomalies()
        // A copy source of the earlier form, kept under its item's id, moves to its mark id first, one transaction each,
        // with the copy id kept beside it: its copy keeps its id and its job, and its landing still counts.
        moveCopySources()
        // The conflict copies that waited when the last session ended, resumed from where they stopped.
        runCatching { loadCopyJobs() }
        // A hydrate over an unflagged row at rest writes no row, so no drop beside a write runs: every item that
        // keeps a copy source is looked at once, after the jobs load (so a source's copy id is its job's), in one
        // transaction. This engine keeps no stopped-origin state to check; its hydrate's own writes check none.
        cache.atomically {
            for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) {
                dropLandedIfUnflagged(sourceItemId)
            }
        }
    }

    /** Close the underlying cache (must precede deleting its DB file — Windows file locks). */
    fun close() = cache.close()

    /** Whether this engine's cache is a durable file it holds open ([VaultCache.durable]). An
     *  in-memory engine holds no file, so a deletion never has to wait for it. */
    val holdsDurableCache: Boolean get() = cache.durable

    private suspend fun pull() {
        // §8.2 (A6 re-review LOW-D): evidence is what THIS cache held before the upgrade. Every pull (sync, an
        // import, a write's reconcile) marks the freeze as done FIRST, so if no hydrate looked at the cache, nothing
        // this engine pulls from now on can count as pre-upgrade evidence.
        if (cache.clientState(FREEZE_DONE_KEY) == null) cache.setClientState(FREEZE_DONE_KEY, "1")
        // Epoch guard (#0 belt): stamp the START of this pull before anything is fetched.
        // surfaceStagedDenials only classifies denials staged BEFORE a completed pull's
        // start — i.e. verdicts always come from a snapshot fetched after the denial.
        val myStart = ++pullStartCounter
        val since = cache.cursor()
        // Capture the vaults we HOLD THE KEY FOR before applying this pull, with their
        // decrypted names (spec 03 §11: notices fire ONLY for locally-held vaults, and the
        // pre-purge name drives the copy). Empty on a since=0 / fresh-device pull.
        val prePullNames = HashMap<String, String>()
        for (v in cache.vaults()) {
            if (account.hasVault(v.vaultId)) prePullNames[v.vaultId] = account.decryptVaultName(v.vaultId, v.metaBlob) ?: VAULT_NAME_FALLBACK
        }
        var resyncing = false
        val resp = try {
            api.sync(since)
        } catch (e: ApiException) {
            if (e.status == 410) {
                // Fetch the replacement snapshot FIRST; the durable cache is wiped only
                // once the full response is in hand (a failed fetch must not leave an
                // empty cache behind — that would regress offline durability).
                resyncing = true
                api.sync(0)
            } else throw e
        }

        // Rollback guards BEFORE anything is applied (spec 05 T1: warn, never delete or
        // overwrite local newer state; spec 03 §4). A non-full response below our cursor,
        // or an unsolicited full snapshot, is a server rollback / replay signal.
        if (!resp.full && resp.rev < since) {
            throw ApiException(409, "rev_regression", "server rev went backwards — possible rollback; local state kept")
        }
        if (resp.full && since > 0 && !resyncing) {
            throw ApiException(409, "rev_regression", "unsolicited full snapshot — possible rollback; local state kept")
        }

        val reinstated: List<ReinstatedVault>
        // What the per-item counter kept off in this pull: said once the pull's transaction holds.
        val replays = ItemCounter.ReplayTally()
        try {
            reinstated = applyPull(resp, resyncing, since, prePullNames, replays)
        } catch (t: Throwable) {
            // The DB tx rolled back to a consistent state, but the in-memory working set +
            // Account key map were mutated eagerly. Rebuild them from the (rolled-back)
            // durable rows so the live session matches disk (data is intact; the next sync
            // re-applies the delta since the cursor also rolled back).
            runCatching { cache.evictDecrypted(); hydrate() }
            pendingAddedNotices.clear() // H71: nothing this tx minted is true after the rollback
            wrongVault = ItemHome.Tally() // the refused rows rolled back with the tx; the next pull refuses them again
            throw t
        }

        if (myStart > freshestCompletedPullStart) freshestCompletedPullStart = myStart

        // H71: "You were added to X" — minted inside the tx (the name decrypts under the
        // freshly-opened key there), surfaced only now that the tx committed, so a rolled-
        // back pull never announces a grant the cache does not hold.
        for (n in pendingAddedNotices) pushNotice(n)
        pendingAddedNotices.clear()
        tellReplays(replays)

        // Reinstate replay (spec 03 §11 / #3): the parked mutations were durably
        // RE-ENQUEUED inside the pull tx (crash-safe — death here replays them on the next
        // launch); flush them now through the ordinary queue path with their ORIGINAL
        // mutationIds (server dedup + the never-cache-denied rule make this converge).
        for (r in reinstated) {
            pushNotice(LifecycleNotice(account.newItemId(), r.vaultId, r.cachedName, "restored"))
        }
        if (reinstated.isNotEmpty()) {
            runCatching { flushQueue() } // offline replay failure ≠ pull failure; rows stay queued
        }
        drainReplayDenied()

        val copiesFromHeld = ItemCounter.ReplayTally()
        try {
            makeHeldConflictCopies(copiesFromHeld)
        } finally {
            tellReplays(copiesFromHeld)
        }
        materializeOutstandingConflicts()
        surfaceKeyAnomalies()
        surfaceWrongVault()
        if (myStart > freshestEndedPullStart) freshestEndedPullStart = myStart
    }

    /**
     * INV-HOME (security review 2026-10, root cause A §5.1; branch A1b): admit one served or cached row against
     * `home(itemId)`. The first row for an itemId records its home; a later row (live or tombstone) under another
     * vault is NOT applied: it is quarantined and counted for this pull's single "wrong vault" anomaly.
     */
    private fun admitHome(item: WireItem): Boolean =
        when (ItemHome.admit(cache.itemHome(item.itemId), item.vaultId, applies = !item.deleted && item.blob != null && account.hasVault(item.vaultId))) {
            // A9 (L-1): the home is recorded by [homeApplied] once the row IS applied (it decrypted), never at admission:
            // a row that cannot be applied here (SKIP) records nothing and a later genuine row takes the home.
            ItemHome.Admit.NEW_HOME, ItemHome.Admit.SKIP, ItemHome.Admit.HOME -> true
            ItemHome.Admit.QUARANTINE -> {
                cache.quarantine(item)
                wrongVault.note(item.vaultId)
                false
            }
        }

    /** INV-HOME (A9 L-1): [item] was just APPLIED (decrypted into the working set): the first such row is the home. */
    private fun homeApplied(item: WireItem) {
        if (cache.itemHome(item.itemId) == null) cache.setItemHome(item.itemId, item.vaultId)
    }

    /** INV-HOME / INV-CONFLICT: this pull's refusals, as ONE "the server sent an item under the wrong vault" notice. */
    private var wrongVault = ItemHome.Tally()

    private fun surfaceWrongVault() {
        val t = wrongVault
        wrongVault = ItemHome.Tally()
        if (t.anomalies() == 0) return
        pushNotice(LifecycleNotice(account.newItemId(), t.firstVaultId ?: "", "", "wrong-vault", parkedCount = t.refused))
    }

    /** Rows refused by INV-HOME on this device (ciphertext, never applied), for diagnosis. */
    fun quarantinedItems(): List<WireItem> = cache.quarantined()

    /**
     * INV-SEAL (root cause A §5.1; branch A1b): the ONE item seal for a push. [provenance] names where the plaintext
     * came from, and so the only vault it may be sealed under; the item must live there (its home), or have no home yet
     * (a fresh id: a copy, an import row, a new item), which this seal then records. [Account.sealItem] adds
     * INV-WRITE-KEY. A refusal throws [ItemChangedVaultsException]; nothing is re-targeted. [above]: the highest counter
     * among the item's archived versions that open here ([archivedTop]), for a seal over a flagged row or a restore
     * through the server's trash route; the seal then goes above it as well.
     */
    private fun sealFor(provenance: SealProvenance, itemId: String, doc: ItemDoc, above: Long? = null): io.silencelen.andvari.core.model.ItemUpload {
        val home = cache.itemHome(itemId)
        if (ItemHome.seal(home, provenance.vaultId) == ItemHome.Seal.REFUSE) throw ItemChangedVaultsException()
        // Every push leaves out a passkey record that cannot sign (a conflict copy, an undelete, a move or copy, an import);
        // a closed form goes on as it is, for the seal to refuse.
        // The counter ([ItemCounter]): one above this device's mark, the version held and the puts still waiting; a fresh
        // id starts at one above its own mark (none: 1).
        val itemV = if (home == null) {
            ItemCounter.nextFor(cache, itemId, null, above)
        } else {
            val vaultId = provenance.vaultId
            val held = cache.envelope(itemId)?.takeIf { !it.deleted && it.vaultId == vaultId }
                ?.let { account.itemCounterOf(vaultId, itemId, it.formatVersion, it.blob) }
            val queued = cache.pending().filter { it.itemId == itemId && it.vaultId == vaultId }
                .mapNotNull { m -> m.item?.let { account.itemCounterOf(vaultId, itemId, it.formatVersion, it.blob) } }
                .maxOrNull()
            ItemCounter.nextFor(cache, itemId, held, listOfNotNull(queued, above).maxOrNull())
        }
        val upload = account.sealItem(provenance, itemId, PasskeyBlankKey.withoutDead(doc), itemV)
        if (home == null) cache.setItemHome(itemId, provenance.vaultId)
        return upload
    }

    /**
     * Canonical-key precedence, the surfacing half (security review 2026-10, root cause A §3.1):
     * [Account.addGrant] already kept our own UVK-wrapped key and refused the seal, or refused a
     * damaged wrap outright; this turns those verdicts into the house "server may be misbehaving"
     * signal, ONCE per vault per engine. The key verdicts are rebuilt from the cached rows on
     * every hydrate, so a server that keeps serving the bad row is reported again next session.
     */
    private fun surfaceKeyAnomalies() {
        for (vaultId in account.vkMismatchVaultIds()) {
            if (!keyAnomaliesShown.add("vk-mismatch|$vaultId")) continue
            val name = cache.vaults().firstOrNull { it.vaultId == vaultId }
                ?.let { account.decryptVaultName(vaultId, it.metaBlob) } ?: VAULT_NAME_FALLBACK
            pushNotice(LifecycleNotice(account.newItemId(), vaultId, name, "vk-mismatch"))
        }
        for (vaultId in account.keyUnreadableVaultIds()) {
            if (!keyAnomaliesShown.add("key-unreadable|$vaultId")) continue
            // No key, so the name cannot be decrypted: the copy falls back to "a vault".
            pushNotice(LifecycleNotice(account.newItemId(), vaultId, "", "key-unreadable"))
        }
    }

    private class ReinstatedVault(val vaultId: String, val cachedName: String)

    /** Replayed-then-denied edits (#6): the vault is live again but our role no longer
     *  allows the write (e.g. re-added as reader) — a calm one-time notice, never a thrown
     *  sync failure, and the rows were already durably dropped in [flushQueue]. */
    private fun drainReplayDenied() {
        if (replayDeniedByVault.isEmpty()) return
        for ((vid, n) in replayDeniedByVault) {
            val name = cache.vaults().find { it.vaultId == vid }
                ?.let { account.decryptVaultName(vid, it.metaBlob) } ?: VAULT_NAME_FALLBACK
            pushNotice(LifecycleNotice(account.newItemId(), vid, name, "replay-denied", parkedCount = n))
        }
        replayDeniedByVault.clear()
    }

    private fun applyPull(
        resp: io.silencelen.andvari.core.model.SyncResponse,
        resyncing: Boolean,
        since: Long,
        prePullNames: Map<String, String>,
        replays: ItemCounter.ReplayTally,
    ): List<ReinstatedVault> {
        val reinstated = mutableListOf<ReinstatedVault>()
        cache.atomically {
            // The rows this device holds, read BEFORE a resync clears them: a server can answer 410 whenever it
            // likes, so the whole list's rows are judged against what was held, as a delta's are.
            val heldBeforeResync: Map<String, WireItem> = if (resyncing) cache.envelopes().associateBy { it.itemId } else emptyMap()
            if (resyncing) cache.clear() // resets cursor + rows; PRESERVES the queue + holding area (spec 03 §4/§11)
            // A LIVE grant re-arriving for a vault in the holding area is a reinstate
            // signal (restore / owner re-add) — collected here, acted on after items apply.
            val reinstatedIds = mutableSetOf<String>()
            val newlyAdded = mutableSetOf<String>() // H71: grants for vaults not held before this pull
            for (grant in resp.grants) {
                // Persist UNCONDITIONALLY (ciphertext rows; deltas never re-send) — the
                // in-memory key-open below may fail/skip, hydrate() retries from disk.
                cache.upsertGrant(grant)
                val heldBefore = account.hasVault(grant.vaultId) // BEFORE addGrant opens the key
                // addGrant applies role changes even when the VK is already held (a role
                // change re-delivers the grant precisely for this).
                runCatching {
                    account.addGrant(grant)
                    if (cache.getHeld(grant.vaultId) != null) reinstatedIds.add(grant.vaultId)
                    else if (!heldBefore && since > 0 && !resyncing) newlyAdded.add(grant.vaultId) // a genuine add
                }
            }
            for (delivered in resp.vaults) {
                // spec 02 §4 warn-and-keep-newer: a delivered metaBlob whose metaV
                // regressed keeps the newer local blob (rev/lifecycle fields still apply).
                val vault = keepNewerMeta(delivered)
                cache.upsertVault(vault)
                // Consumed-deleteId marker (spec 03 §11): a live vault that WAS restored
                // carries restoreProof over the deleteId it undid. Verifying it durably
                // marks the deleteId consumed, so a later replayed old tombstone bearing it
                // is recognized as stale — even on a device offline across the whole
                // delete→restore cycle.
                val rp = vault.restoreProof
                val did = vault.deleteId
                if (rp != null && did != null && account.hasVault(vault.vaultId)) {
                    runCatching {
                        val key = account.lifecycleKeyFor(vault.vaultId)
                        val expected = LifecycleProof.restore(account.cryptoProvider(), key, vault.vaultId, did)
                        if (LifecycleProof.verify(expected, rp)) cache.addConsumedDeleteId(did)
                    }
                }
                // Transfer state: recompute the verified incoming offer + surface a
                // completion notice for a newly-seen accepted transfer.
                runCatching {
                    applyTransferState(vault, noticeable = prePullNames.containsKey(vault.vaultId) && since > 0 && !resyncing)
                }
            }
            // H71 (web F20 twin, store.ts newlyAdded): a calm "you were added to <vault>" notice
            // for each vault whose key we did NOT hold before this pull but now do. Never on a
            // since=0 / resync pull (newlyAdded is empty then — notices fire only for verifiable
            // NEW state), never for a reinstated (restored / re-added held) vault (that path
            // emits "restored"), never for a personal vault, never for a vault we OWN (an owner
            // grant is our OWN wrappedVk, so a second device of this account sees a vault it just
            // created as a brand-new grant — "you were added" would be a lie there; ownership
            // handed TO us arrives on a vault we already held and emits transfer-complete), and
            // once per vault for the engine's lifetime. Computed AFTER vaults apply so the name
            // decrypts under the freshly-opened key. Transparency for honest servers only — a
            // lying server can equally omit the grant; this is not an F16 defense.
            for (vaultId in newlyAdded) {
                if (vaultId in reinstatedIds || vaultId in addedNoticed) continue
                val v = cache.vaults().find { it.vaultId == vaultId } ?: continue
                if (vaultId == account.personalVaultId || !account.hasVault(vaultId)) continue
                // Security review 2026-10, branch A11 (q56; web store.ts twin): decided by KEY PROVENANCE, never the
                // served row's `role` label (the server chooses it, and "owner" used to make a verified adoption
                // silent): quiet only when the key opened from our own UVK wrap and did not arrive by a member grant.
                if (isOwnCreatedKey(vaultId)) continue
                addedNoticed.add(vaultId)
                val name = account.decryptVaultName(vaultId, v.metaBlob) ?: VAULT_NAME_FALLBACK
                // §1.6: a verified grant names the PINNED contact who signed it; a legacy add names no one.
                val by = account.signedGrantSender(vaultId)?.let { accountState.doc.contact(it)?.label }
                pendingAddedNotices.add(LifecycleNotice(account.newItemId(), vaultId, name, "added", byLabel = by))
            }
            for (item in resp.items) {
                // INV-HOME first: a row under another vault than this item's home is not applied at all (not even a
                // tombstone), and never reaches the cache, the working set, export or autofill. A9 (L-1): an unhomed row
                // homes the item only once it is applied below (a tombstone or an unheld row records no home).
                if (!admitHome(item)) continue
                if (item.deleted) {
                    // The tombstone keeps the item's highest counter: the mark stands deleted.
                    val was = (if (resyncing) heldBeforeResync[item.itemId] else cache.envelope(item.itemId))
                        ?.takeIf { !it.deleted && it.blob != null && it.vaultId == item.vaultId }
                    // On the pull road: a clear of the item's flag the sync queued on its own never goes over the
                    // deletion; it leaves the queue with the flagged row it was made over. A change of the person's own
                    // stays, and goes as any put over a deletion does. Where the account holds no key for the vault, the
                    // flagged row is kept aside and the puts made over it wait until it does ([dropOwnClears]).
                    was?.let { dropOwnClears(it) }
                    ItemCounter.deleted(cache, item.itemId, was?.let { account.itemCounterOf(it.vaultId, it.itemId, it.formatVersion, it.blob) })
                    // A later row of the item passes any row that waited to be judged.
                    if (cache.itemUnjudged(item.itemId) != null) cache.setItemUnjudged(item.itemId, null)
                    cache.deleteItem(item.itemId)
                    continue
                }
                // Envelope persists even when the VK is missing or decrypt fails — the
                // rev has passed the cursor and will never re-send; hydrate() retries. It is parked
                // instead when storing it would replace what the mark keeps ([parkUnjudged]).
                val counted = if (account.hasVault(item.vaultId)) runCatching { account.decryptItemCounted(item) }.getOrNull() else null
                val heldRow = if (resyncing) heldBeforeResync[item.itemId] else cache.envelope(item.itemId)
                // On the pull road: a live row of the item served at another revision, flagged or not, replaces the
                // flagged row this device holds of it. A clear of that flag the sync queued on its own leaves the
                // queue with it, as at a served deletion above ([dropOwnClears]); where the row served carries the
                // flag, the flagged-row pass plans a clear of it anew ([materializeOutstandingConflicts]). Where the
                // account holds no key for the vault, the row served is parked (or stored unopened) below, the flagged
                // row is kept aside, and the puts made over it wait until the key is held, when the clears leave the
                // queue before a parked row is judged ([settleReplacedFlagged]).
                heldRow?.takeIf { it.vaultId == item.vaultId && it.rev != item.rev }?.let { dropOwnClears(it) }
                if (counted == null) {
                    if (!parkUnjudged(item, heldRow, resyncing)) cache.upsertItem(item, null)
                    continue
                }
                if (cache.itemUnjudged(item.itemId) != null) cache.setItemUnjudged(item.itemId, null)
                applyCounted(item, counted.first, counted.second, heldRow, replays)
            }
            // Rows that waited to be judged, of every vault this account reads now.
            judgeUnjudged(replays)
            // Reinstate (spec 03 §11): runs AFTER items apply so the backfill row wins and
            // the held-ciphertext rehydration below only fills gaps.
            for (vaultId in reinstatedIds) {
                val held = cache.getHeld(vaultId) ?: continue
                // Durable-first (#3): the parked mutations re-enter the crash-durable queue
                // BEFORE the holding record is dropped — all inside this tx, so a process
                // death anywhere after commit still replays them (ordinary flushQueue path,
                // ORIGINAL mutationIds preserved).
                for (m in held.parked) {
                    cache.enqueue(m)
                    replayedMutationIds.add(m.mutationId) // a denial of these is a calm notice (#6)
                }
                cache.removeHeld(vaultId)
                held.deleteId?.let { cache.addConsumedDeleteId(it) }
                // Belt: rehydrate any held ciphertext item the backfill did not re-deliver.
                for (wi in held.items) {
                    if (cache.getItem(wi.itemId) != null || !admitHome(wi)) continue
                    runCatching {
                        cache.upsertItem(wi, VaultItem(wi.itemId, vaultId, wi.rev, wi.updatedAt, account.decryptItem(wi)))
                        homeApplied(wi)
                    }
                }
                val name = prePullNames[vaultId]
                    ?: held.grant?.let { account.peekVaultName(it, held.vault.metaBlob) }
                    ?: VAULT_NAME_FALLBACK
                reinstated.add(ReinstatedVault(vaultId, name))
            }
            // Revoked memberships (spec 03 §11 tri-state). F21: this MUST NOT throw — a bad
            // proof or holding failure can never abort the pull that delivered removedGrants.
            val infoByVault = HashMap<String, RemovedGrantInfo>()
            for (info in resp.removedGrantsInfo) infoByVault[info.vaultId] = info
            for (vaultId in resp.removedGrants) {
                runCatching {
                    handleRemovedGrant(vaultId, infoByVault[vaultId], prePullNames[vaultId], since, resyncing)
                }.onFailure {
                    hardDropLocal(vaultId) // still ensure the vault leaves the live view
                }
            }
            markLiveVaults()
            persistHeldKeys()
            // Every row this pull wrote is in: an item left unflagged (a clear, a deletion, a vault that left)
            // loses its landed copy sources in this transaction, before the cursor passes the rows that did it.
            for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) {
                dropLandedIfUnflagged(sourceItemId)
            }
            cache.setCursor(resp.rev)
        }
        return reinstated
    }

    // ==== the per-item counter (spec 02 §3 `itemV`): the same guard as ItemEngine's, through ItemCounter ====

    /**
     * The guard for one served live row [item] that opened here as [doc] carrying the counter [itemV], judged by
     * [ItemCounter.judge] against this device's mark and the counter of [heldRow] (the cache's row, or on a resync the row
     * held before the clear). apply and conflict-copy-held: the row is the item (for the second, [heldRow] is kept as
     * the source of the conflict copy, [makeHeldConflictCopies]); keep-held: the held envelope stays the item with its own
     * conflict flag, under the delivered rev and time when that rev is higher, never a lower one (what AutoFill copies, so
     * it fills the newer version); set-aside: the row is kept aside, never applied; keep-deleted: the item stays deleted,
     * the row kept. A row kept off is told once per item and rev.
     */
    private fun applyCounted(item: WireItem, doc: ItemDoc, itemV: Long, heldRow: WireItem?, replays: ItemCounter.ReplayTally) {
        val held = heldRow?.takeIf { !it.deleted && it.blob != null && it.vaultId == item.vaultId }
        val heldOpen = held?.let { h -> runCatching { account.decryptItemCounted(h) }.getOrNull() }
        val verdict = ItemCounter.judge(cache, item.itemId, heldOpen?.second, itemV, item.conflict, log)
        when (verdict) {
            ItemCounter.Verdict.KEEP_HELD -> {
                val h = held ?: return
                val heldDoc = heldOpen?.first ?: return
                // The held row keeps its own conflict flag (a flagged row whose copy is still owed stays flagged), and is
                // never moved to a lower rev: an older list after a resync leaves it at the rev it had.
                val kept = if (item.rev > h.rev) h.copy(rev = item.rev, updatedAt = item.updatedAt) else h
                cache.upsertItem(kept, VaultItem(kept.itemId, kept.vaultId, kept.rev, kept.updatedAt, heldDoc))
                homeApplied(kept)
                // A row at any other rev than the held one is new here and said; the same rev served again is not.
                if (item.rev != h.rev) replays.add(item.vaultId, ItemCounter.REASON_OLDER, heldDoc.name)
            }
            ItemCounter.Verdict.SET_ASIDE -> {
                val prior = cache.itemAside(item.itemId)
                cache.setItemAside(item.itemId, item)
                if (prior == null || item.rev > prior.rev) replays.add(item.vaultId, ItemCounter.REASON_OLDER, null, setAside = true)
            }
            ItemCounter.Verdict.KEEP_DELETED -> {
                val prior = cache.itemKeptDeleted(item.itemId)
                cache.setItemKeptDeleted(item.itemId, item)
                if (prior == null || item.rev > prior.rev) replays.add(item.vaultId, ItemCounter.REASON_DELETED, doc.name)
            }
            else -> {
                // The held newer version is kept as a copy source of its own under the flagged row's rev, which names the
                // copy, with its own time, which dates it, beside every source the item keeps ([keepDisplacedVersion]).
                if (verdict == ItemCounter.Verdict.CONFLICT_COPY_HELD && held != null) keepDisplacedVersion(held.copy(rev = item.rev), heldOpen?.second)
                cache.upsertItem(item, VaultItem(item.itemId, item.vaultId, item.rev, item.updatedAt, doc))
                ItemCounter.applied(cache, item.itemId, itemV)
                homeApplied(item)
            }
        }
    }

    /**
     * Say what the per-item counter kept off: one notice of [ItemCounter.NOTICE_KIND] per vault and reason
     * among this engine's notices (the screens' list, never only a log line), counting the items, and naming the item
     * where it counts one this engine opened, as the item engine's notice names it ([LifecycleNotice.itemName]). A notice
     * of the same vault and reason still listed is replaced. Nothing is sent again for it.
     */
    private fun tellReplays(replays: ItemCounter.ReplayTally) {
        for (g in replays.groups()) {
            log.warn(CoreLog.EVENT_ITEM_REPLAY, "vault ${g.vaultId}: ${g.count} item row(s) below this device's mark (${g.reason})")
            val name = cache.vaults().find { it.vaultId == g.vaultId }?.let { v -> runCatching { account.decryptVaultName(g.vaultId, v.metaBlob) }.getOrNull() } ?: ""
            noticeList.removeAll { it.vaultId == g.vaultId && it.kind == ItemCounter.NOTICE_KIND && it.reason == g.reason && it.setAside == g.setAside }
            noticeList.add(LifecycleNotice(account.newItemId(), g.vaultId, name, ItemCounter.NOTICE_KIND, parkedCount = g.count, reason = g.reason, setAside = g.setAside, itemName = g.itemName))
        }
    }

    /** The rows set aside: served below this device's mark while it held no version; never applied or filled. */
    fun setAsideItems(): List<WireItem> = cache.itemsAside()

    /**
     * The conflict copies the per-item counter owes, as ItemEngine's: for each flagged row that became the item while
     * this device held a newer version ([applyCounted] kept that version as the copy's source), the copy of that held
     * version, with files or without, made as a job of the held-newer road ([makeHeldJob]) under `ConflictCopy.id(itemId,
     * flagged rev)`, or under a fresh id where this device holds a row under that id that is not the version held
     * ([heldJobId]). A new job runs at once; one that waits runs again at every drain ([runCopyJobs]). It waits on every
     * refusal, fault, no answer or missing key, and is given up only when nothing can save it, its source with it
     * ([giveUpCopyJob]). Only this device's own answer that the server kept the copy's put ends its job ([copyIo]): a row
     * under the copy's id, served or held, ends nothing. Once the copy is on the server, in this order: its landing was
     * recorded with the job's end ([VaultCache.heldCopyLanding]); older-won is said once ([said]), never for a copy that
     * landed without some of its files (its files-left-out notice tells it); the source stays while a live flagged row of
     * the item is held here ([settleLandedSource]); and the item's flag clear may go once every source the item keeps in
     * that vault landed, the landed sources going with it ([materializeOutstandingConflicts]). Each displaced version is a
     * source of its own ([keepDisplacedVersion]), worked in kept order. A landing, and a mark that a copy was given up
     * ([VaultCache.heldCopyGivenUp]), count for a source only where they are bound to its own held version
     * ([heldVersionOf]); one made for another version, or for none, is a row that is not this version. The records of an
     * item that no longer carries the flag here, and has no source, go.
     */
    private suspend fun makeHeldConflictCopies(said: ItemCounter.ReplayTally) {
        if (!copyJobsLoaded) loadCopyJobs()
        // Every source in kept order: an item's versions in the order they were displaced. One that waits goes on to the
        // next; none holds up another.
        for (src in keptCopySources()) {
            val held = src.row
            val itemId = held.itemId
            val vaultId = held.vaultId
            val version = heldVersionOf(held)
            // The id its job keeps; before a job is made, the id the item and the flagged rev give.
            var copyId = heldCopyIdOf(src)
            var landed = cache.heldCopyLanding(copyId, version)
            if (landed == null) {
                // A copy of this version given up is not made again: it was said when it was given up, and its source
                // goes, that version only; another version's source stays and is worked. A job made before runs at the
                // drain, unless its vault now leaves nothing that can save it.
                if (cache.heldCopyGivenUpFor(copyId, version)) {
                    cache.dropItemCopySource(src.key)
                    continue
                }
                val waiting = heldCopyJob(copyId, held)
                if (waiting != null) {
                    givenUpForVault(waiting)
                    continue
                }
                val job = makeHeldJob(src) ?: continue
                copyId = job.copyId
                runCopyJob(job)
                landed = cache.heldCopyLanding(copyId, version) ?: continue
            }
            if (landed == VaultCache.COPY_LANDED) said.add(vaultId, ItemCounter.REASON_OLDER_WON, cache.getItem(itemId)?.doc?.name)
            settleLandedSource(src, copyId, version)
        }
        val recorded = cache.heldCopyLandings().map { it.itemId } + cache.heldCopyGivenUps().map { it.itemId }
        for (itemId in recorded.toSet()) {
            if (cache.itemCopySource(itemId) != null || flaggedHere(itemId)) continue
            // A write here took the landed source before any pass said its line (a restart may lie between). A source
            // still kept is said only by the loop above, which marks its landing said first ([settleLandedSource]), so a
            // landing still COPY_LANDED here owes its line: it is said in its copy's vault, read from the copy's own row,
            // and dropped in the same transaction. A copy whose row is gone or deleted here is said by nothing.
            cache.atomically {
                for (l in cache.heldCopyLandings()) {
                    if (l.itemId != itemId || l.state != VaultCache.COPY_LANDED) continue
                    val copyVault = cache.envelope(l.copyId)?.takeIf { !it.deleted }?.vaultId ?: continue
                    said.add(copyVault, ItemCounter.REASON_OLDER_WON, cache.getItem(itemId)?.doc?.name)
                }
                dropHeldRecords(itemId)
            }
        }
    }

    /** The held version [row] (a copy source, or a job's kept version) is, as its records are bound ([ConflictCopyFiles.heldVersion]). */
    private fun heldVersionOf(row: WireItem): String = ConflictCopyFiles.heldVersion(account.cryptoProvider(), row.blob)

    /** The mark id of the held version [row] (a copy source, or a job's kept version): its source's key ([ConflictCopy.markId]). */
    private fun markIdOf(row: WireItem): String = ConflictCopy.markId(account.cryptoProvider(), row.itemId, row.blob)

    /** Whether this engine moved the sources of the earlier form to their mark ids ([moveCopySources]). */
    private var copySourcesMoved = false

    /**
     * Each conflict copy source a build that kept one source per item left under the item's id moved to its mark id, one
     * transaction each ([VaultCache.moveItemCopySources]): at hydrate, and before the first read of an engine that has not
     * hydrated. A record that does not read stays where it is; the reads below take a source under either key.
     */
    private fun moveCopySources() {
        copySourcesMoved = true
        runCatching { cache.moveItemCopySources(::markIdOf) }
    }

    /** Every conflict copy source kept, in kept order ([VaultCache.itemCopySourcesKept]); those of the earlier form moved first. */
    private fun keptCopySources(): List<KeptCopySource> {
        if (!copySourcesMoved) moveCopySources()
        return cache.itemCopySourcesKept()
    }

    /** The conflict copy sources [itemId] keeps ([keptCopySources]), in kept order. */
    private fun keptCopySourcesOf(itemId: String): List<KeptCopySource> = keptCopySources().filter { it.row.itemId == itemId }

    /**
     * Keep [source], the version of its item this device held when a flagged row displaced it, as a copy source of its own
     * under its mark id ([markIdOf]), beside every source the item keeps. None is kept where that very version is kept
     * already, or where a source the item keeps opens here with a counter above [heldV], the held version's: a version
     * older by counter than one kept is older content, never copied. A kept source that does not open stops nothing, and
     * a held version whose counter is not known is kept. This device's own edits are sealed above every version it held
     * ([ItemCounter]), so none of them is left out here. The item's landings and given-up marks made for a version it no
     * longer keeps go in the same transaction ([VaultCache.setNewItemCopySource]).
     */
    private fun keepDisplacedVersion(source: WireItem, heldV: Long?) {
        val markId = markIdOf(source)
        val kept = keptCopySourcesOf(source.itemId)
        if (kept.any { markIdOf(it.row) == markId }) return
        if (heldV != null && kept.any { s -> runCatching { account.decryptItemCounted(s.row).second }.getOrNull()?.let { it > heldV } == true }) return
        cache.setNewItemCopySource(source.itemId, markId, source, kept.mapTo(HashSet()) { heldVersionOf(it.row) } + heldVersionOf(source))
    }

    /**
     * The landed copy [copyId] of the source [src] marked said ([VaultCache.COPY_SAID]), and in the same transaction the
     * source kept or dropped: a landed source stays, sealed in this cache beside the item's own rows, while a live flagged
     * row of its item is held here, so that [keepDisplacedVersion]'s counter check still sees it until the flag's clear is
     * taken ([materializeOutstandingConflicts]); once no such row is held here it goes, that version only. Its landing,
     * bound to it, keeps it from being copied again.
     */
    private fun settleLandedSource(src: KeptCopySource, copyId: String, version: String) = cache.atomically {
        if (cache.heldCopyLanding(copyId, version) != VaultCache.COPY_SAID) cache.setHeldCopyLanding(copyId, src.row.itemId, version, VaultCache.COPY_SAID)
        if (!flaggedHere(src.row.itemId)) cache.dropItemCopySource(src.key)
    }

    /**
     * The flag's clear of [itemId] taken in [vaultId] ([materializeOutstandingConflicts]): its sources there, each landed,
     * go, and the item's landings and given-up marks with them, in one transaction; a source of the item that has not
     * landed, and the records bound to it, stay.
     */
    private fun dropClearedSources(itemId: String, vaultId: String) = cache.atomically {
        val left = HashSet<String>()
        for (s in keptCopySourcesOf(itemId)) {
            val version = heldVersionOf(s.row)
            if (s.row.vaultId == vaultId && cache.heldCopyLanding(heldCopyIdOf(s), version) != null) cache.dropItemCopySource(s.key) else left += version
        }
        cache.dropHeldCopyRecords(itemId, left)
    }

    /**
     * A write here took [itemId]'s flag off, or took its row: each copy source of the item whose copy has landed
     * goes, in that write's transaction (this opens none of its own). A source whose copy has not landed stays, and
     * so do the item's landings and given-up marks; under a live flagged row of the item nothing goes. Sources kept
     * in any vault count, so an item whose live row moved to another vault is covered too. The item engine's twin.
     */
    private fun dropLandedIfUnflagged(itemId: String) {
        if (flaggedHere(itemId)) return
        for (s in keptCopySourcesOf(itemId)) {
            if (cache.heldCopyLanding(heldCopyIdOf(s), heldVersionOf(s.row)) != null) cache.dropItemCopySource(s.key)
        }
    }

    /** The id the copy of [src] (a copy source) takes as far as it is chosen: the one kept ([keptHeldCopyId]), else the id the item and the flagged rev give. */
    private fun heldCopyIdOf(src: KeptCopySource): String = keptHeldCopyId(src) ?: deterministicCopyId(src.row.itemId, src.row.rev)

    /**
     * The id kept for the copy of [held] (a copy source), read against the job records, which are the truth where the key
     * is present: the id of the held-newer job this engine holds for that very version (its item, its rev and its kept
     * bytes), with the clear record ([VaultCache.heldCopyId]) dropped and that job's id kept in its place where they
     * disagree; else the clear record's id, unless it names a job of another item, road or version, or a landing or a
     * given-up mark kept for another version, or for none: then the clear record is dropped and decides nothing. Null
     * where no id is kept.
     */
    private fun keptHeldCopyId(src: KeptCopySource): String? {
        val held = src.row
        val version = heldVersionOf(held)
        val own = copyLocked { copyJobs.values.toList() }.firstOrNull { job ->
            job.road == ConflictCopyFiles.Road.HELD_NEWER && job.itemId == held.itemId && job.row.rev == held.rev && heldVersionOf(job.row.toWire()) == version
        }
        val kept = cache.heldCopyId(src.key, held.rev)
        if (own != null) {
            if (kept != own.copyId) cache.setHeldCopyId(src.key, held.rev, own.copyId)
            return own.copyId
        }
        if (kept == null) return null
        val landing = cache.heldCopyLandingRecord(kept)
        val mark = cache.heldCopyGivenUp(kept)
        if (copyJob(kept) != null || (landing != null && landing.version != version) || (mark != null && mark.version != version)) {
            cache.dropHeldCopyId(src.key)
            return null
        }
        return kept
    }

    /**
     * The held-newer job for the copy of [held] (a copy source): made from that envelope and its document, under the id
     * chosen for it ([heldJobId]), and named from its own time ([makeCopyJob]). Null while it cannot be made now: its
     * home disagrees, the key for its vault is not held, or its format is newer than this build. A vault no longer held,
     * or a version that does not open under the key held, leaves nothing that can save the copy: it is given up, its
     * source with it ([giveUpCopyJob]).
     */
    private fun makeHeldJob(src: KeptCopySource): ConflictCopyFiles.Job? {
        val held = src.row
        if (ItemHome.conflict(cache.getItem(held.itemId)?.vaultId, held.vaultId, cache.itemHome(held.itemId)) == ItemHome.Conflict.ABORT) {
            wrongVault.note(held.vaultId)
            return null
        }
        val kept = heldCopyIdOf(src)
        return when (val opened = openKeptCopy(held)) {
            is ConflictCopyFiles.Opened.Doc -> makeCopyJob(heldJobId(src, opened.doc), held, opened.doc, ConflictCopyFiles.Road.HELD_NEWER, sourceKey = src.key)
            ConflictCopyFiles.Opened.Waits -> {
                if (vaultGone(held.vaultId)) giveUpCopyJob(kept, null, ItemNotice.GIVEN_UP_GONE, heldNewer = true, of = held)
                null
            }
            ConflictCopyFiles.Opened.Unreadable -> {
                giveUpCopyJob(kept, null, ItemNotice.GIVEN_UP_UNREADABLE, heldNewer = true, of = held)
                null
            }
        }
    }

    /**
     * The id the copy of [held] (whose document is [doc]) takes, chosen once, before its put leaves, and kept with its job
     * ([makeCopyJob]): the one kept already, as the job records allow it ([keptHeldCopyId]); else the id the item and the
     * flagged rev give, where this device keeps no row under it ([ConflictCopyFiles.rowUnder]), no job of it and no landing
     * or given-up mark under it (each made for another version, or for none, or this road would not have come here), or
     * where the row it holds there is a live row of the vault that opens to the version held
     * ([ConflictCopyFiles.sameVersion]: another device's copy of it); else a fresh one. So the copy never goes over a row
     * this device cannot open, one that holds another document, or an id a record of another version stands under.
     */
    private fun heldJobId(src: KeptCopySource, doc: ItemDoc): String {
        val held = src.row
        keptHeldCopyId(src)?.let { return it }
        val computed = deterministicCopyId(held.itemId, held.rev)
        if (copyJob(computed) != null || copyGivenUpAnyUnder(computed) || cache.heldCopyLandingRecord(computed) != null) return account.newItemId()
        if (!ConflictCopyFiles.rowUnder(cache, computed)) return computed
        return if (sameVersionHeld(computed, held.vaultId, doc) != null) computed else account.newItemId()
    }

    /**
     * The rev of the live row of [copyId] in [vaultId] this device holds, where it opens to the version [doc] holds
     * ([ConflictCopyFiles.sameVersion]); null where it holds none, or one that does not open or holds another document.
     */
    private fun sameVersionHeld(copyId: String, vaultId: String, doc: ItemDoc): Long? {
        val row = cache.envelope(copyId)?.takeIf { !it.deleted && it.blob != null && it.vaultId == vaultId } ?: return null
        val opened = openKeptCopy(row) as? ConflictCopyFiles.Opened.Doc ?: return null
        return row.rev.takeIf { ConflictCopyFiles.sameVersion(opened.doc, doc) }
    }

    /**
     * The waiting held-newer job of the copy of [held] (a copy source) under [copyId]; null where none, or where the job of
     * that id is another item's or another version's.
     */
    private fun heldCopyJob(copyId: String, held: WireItem): ConflictCopyFiles.Job? = copyJob(copyId)?.takeIf {
        it.road == ConflictCopyFiles.Road.HELD_NEWER && it.itemId == held.itemId && heldVersionOf(it.row.toWire()) == heldVersionOf(held)
    }

    /**
     * The source ([VaultCache.itemCopySourcesKept]) the held-newer copy [copyId] is made from, dropped with the copy id
     * kept beside it: of [itemId] where known, and of the held version [version] where known (the job's, or the one no job
     * was made for). A give-up drops that version only; every other version's source stays and is worked. With the
     * version not known (a record that does not open), only the id kept for a source's own copy ([keptHeldCopyId]) names
     * it: the id the item and the flagged rev give is the same for every version served under that rev, so it could name
     * another version's source. Answers each source dropped.
     */
    private fun dropHeldSource(copyId: String, itemId: String?, version: String?): List<WireItem> {
        val sources = keptCopySources().filter { (itemId == null || it.row.itemId == itemId) && (version == null || heldVersionOf(it.row) == version) }
        val dropped = ArrayList<WireItem>()
        for (s in sources) {
            if ((version != null && copyId == deterministicCopyId(s.row.itemId, s.row.rev)) || copyId == keptHeldCopyId(s)) {
                cache.dropItemCopySource(s.key)
                dropped += s.row
            }
        }
        return dropped
    }

    /**
     * The landings and given-up marks kept for [itemId]'s held-newer copies ([VaultCache.dropHeldCopyRecords]) dropped: its
     * flag is gone here.
     */
    private fun dropHeldRecords(itemId: String) = cache.dropHeldCopyRecords(itemId)

    /**
     * Whether this device keeps a landing of a held-newer copy of [itemId], of any version ([VaultCache.heldCopyLandings]):
     * read where the item has no source. A landing does not go with its source ([dropLandedIfUnflagged] drops sources
     * only); it goes with the item's held records ([VaultCache.dropHeldCopyRecords]). So a landing counted here can be one
     * kept from an earlier flag of the item, not one of the version flagged now.
     */
    private fun heldCopyLanded(itemId: String): Boolean = cache.heldCopyLandings().any { it.itemId == itemId }

    /** Whether this device holds a live row of [itemId] that carries the conflict flag. */
    private fun flaggedHere(itemId: String): Boolean = cache.envelope(itemId)?.let { it.conflict && !it.deleted } == true

    /**
     * Seed a deleted mark ([ItemCounter.seededDeleted]) for each item whose envelope a trash kept in this cache (the item
     * engine keeps them; this engine keeps none of its own, so only a cache that engine also used holds any), when this
     * device keeps no mark for it and holds no live row of it: an item deleted before this device kept marks is then not
     * taken as first seen when an older version of it is served live again.
     */
    private fun seedDeletedMarks() {
        val trash = io.silencelen.andvari.core.client.items.ItemStore(cache)
        for (id in trash.trashedIds()) {
            if (ItemCounter.markOf(cache, id) != null || ItemCounter.unreadable(cache, id)) continue
            val row = trash.trashed(id) ?: continue
            if (!account.hasVault(row.vaultId) || cache.envelope(id)?.deleted == false) continue
            val v = account.itemCounterOf(row.vaultId, id, row.formatVersion, row.blob) ?: continue
            ItemCounter.seededDeleted(cache, id, v)
        }
    }

    /**
     * Judge the cached row [w], opened as [doc] carrying [itemV], before it is shown: it is shown only when
     * [ItemCounter.judge] applies it as the version held (a mark that does not read is read as its counter). Below a
     * live mark it is set aside; at or below a deleted mark it stays deleted; either leaves the cache's rows and is said
     * once ([replays]).
     */
    private fun shownAfterJudging(w: WireItem, doc: ItemDoc, itemV: Long, replays: ItemCounter.ReplayTally): Boolean {
        val verdict = ItemCounter.judge(cache, w.itemId, itemV, itemV, w.conflict, log)
        if (verdict == ItemCounter.Verdict.APPLY) return true
        cache.atomically {
            cache.deleteItem(w.itemId)
            if (verdict == ItemCounter.Verdict.KEEP_DELETED) {
                val prior = cache.itemKeptDeleted(w.itemId)
                cache.setItemKeptDeleted(w.itemId, w)
                if (prior == null || w.rev > prior.rev) replays.add(w.vaultId, ItemCounter.REASON_DELETED, doc.name)
            } else {
                val prior = cache.itemAside(w.itemId)
                cache.setItemAside(w.itemId, w)
                if (prior == null || w.rev > prior.rev) replays.add(w.vaultId, ItemCounter.REASON_OLDER, null, setAside = true)
            }
            // The row left the cache's rows, so its landed copy sources go with it, in this transaction.
            dropLandedIfUnflagged(w.itemId)
        }
        return false
    }

    /**
     * A served live row [item] that cannot be opened here now (no key for its vault, or the open failed), so it cannot be
     * judged against this device's mark; [heldRow] is the row this device holds (on a resync, the one held before the
     * clear). When the device keeps a mark for the item, and either the item stands deleted here or a held envelope of it
     * would be replaced (one that opens, or one that cannot be tried while the vault's key is missing), the row is parked
     * as served ([VaultCache.setItemUnjudged]) and the held envelope stays the item; it is judged when the vault reads
     * again ([judgeUnjudged]). Answers whether it parked the row; if not, the row is stored as before, and judged before it
     * is shown ([shownAfterJudging]).
     */
    private fun parkUnjudged(item: WireItem, heldRow: WireItem?, resyncing: Boolean): Boolean {
        // A mark that does not read stands live, read as the held version's counter.
        val mark = ItemCounter.markOf(cache, item.itemId) ?: ItemCounter.Mark(0, false).takeIf { ItemCounter.unreadable(cache, item.itemId) } ?: return false
        val held = heldRow?.takeIf { !it.deleted && it.blob != null && it.vaultId == item.vaultId }
        val heldDoc = held?.takeIf { account.hasVault(it.vaultId) }?.let { h -> runCatching { account.decryptItem(h) }.getOrNull() }
        if (!mark.deleted) {
            if (held == null) return false
            if (account.hasVault(held.vaultId) && heldDoc == null) return false
        }
        val prior = cache.itemUnjudged(item.itemId)
        if (prior == null || item.rev >= prior.rev) cache.setItemUnjudged(item.itemId, item)
        // A resync's clear took the held row with it: it is put back, so it stays the item.
        if (resyncing && held != null && cache.envelope(item.itemId) == null) {
            cache.upsertItem(held, heldDoc?.let { VaultItem(held.itemId, held.vaultId, held.rev, held.updatedAt, it) })
            // Where the row put back is unflagged, its landed copy sources go, in the pull's transaction.
            dropLandedIfUnflagged(held.itemId)
        }
        return true
    }

    /**
     * Judge the rows that waited ([parkUnjudged]) of each vault this account reads now, as a pull judges its rows
     * ([applyCounted]); a row that still does not open keeps waiting. One that a later row of the item has passed since
     * (this device holds a higher rev of it) is dropped with nothing said: the server no longer serves it.
     *
     * First, before any row is judged and applied, the replaced flagged rows are settled ([settleReplacedFlagged]): a
     * clear the sync queued on its own over a flagged row that a row parked here replaced leaves the queue before that
     * row takes the flagged row's place.
     */
    private fun judgeUnjudged(replays: ItemCounter.ReplayTally) {
        settleReplacedFlagged()
        for (u in cache.itemsUnjudged()) {
            if (!account.hasVault(u.vaultId)) continue
            val counted = runCatching { account.decryptItemCounted(u) }.getOrNull() ?: continue
            cache.atomically {
                cache.setItemUnjudged(u.itemId, null)
                val now = cache.envelope(u.itemId)
                if ((now == null || now.rev <= u.rev) && admitHome(u)) {
                    applyCounted(u, counted.first, counted.second, now, replays)
                    // The apply can take the flag off (at hydrate too), so its landed copy sources go here.
                    dropLandedIfUnflagged(u.itemId)
                }
            }
        }
    }

    /** The version a conflict displaced, opened for this device's copy: the mark rises to its counter. */
    private fun noteDisplaced(losing: WireItem) {
        account.itemCounterOf(losing.vaultId, losing.itemId, losing.formatVersion, losing.blob)?.let { ItemCounter.displaced(cache, losing.itemId, it) }
    }

    // ==== vault lifecycle: sync-time handling (spec 03 §11) ====

    /**
     * spec 02 §4 warn-and-keep-newer: the metaBlob plaintext carries the monotonic `metaV`
     * counter (bumped by every rename write), and a DELIVERED blob whose counter regresses
     * below the locally-held one is a replayed/rolled-back row — warn and keep the newer
     * local blob, never silently apply (the metaBlob-level sibling of [pull]'s rev rollback
     * guards; an absent or non-integral metaV reads as 0, the pre-rename floor, matching
     * [Account.buildRenameMeta] — see [metaV]). Comparable only when the VK is held, a previous row
     * exists (never on a since=0 / resync pull — the cache was just cleared), and BOTH
     * blobs decrypt; anything unverifiable applies the delivered row as-is (this guard is
     * anti-replay, not availability). ONLY the metaBlob is kept — rev and the lifecycle
     * fields always apply. Web twin: store.ts keepNewerMeta.
     */
    private fun keepNewerMeta(delivered: WireVault): WireVault {
        if (!account.hasVault(delivered.vaultId)) return delivered
        val held = cache.vaults().find { it.vaultId == delivered.vaultId } ?: return delivered
        if (held.metaBlob == delivered.metaBlob) return delivered
        return runCatching {
            val heldV = metaV(held)
            val deliveredV = metaV(delivered)
            if (deliveredV < heldV) {
                log.warn(
                    CoreLog.EVENT_VAULT_META_REPLAY,
                    "vault ${delivered.vaultId} delivered metaV $deliveredV regressed below held $heldV" +
                        " — replayed metaBlob; keeping the newer local one",
                )
                delivered.copy(metaBlob = held.metaBlob)
            } else delivered
        }.getOrDefault(delivered)
    }

    /** The row's plaintext `metaV` (spec 02 §4): counts ONLY as a non-negative integer ≤ 2^53
     *  (JS Number.MAX_SAFE_INTEGER), else 0 — via the SINGLE [Account.parseMetaV] rule that must
     *  read identically on every client (the same read [Account.buildRenameMeta] uses), or one
     *  impl pins while another applies, forking the fleet in exactly the adversarial anti-replay
     *  path this guard exists for. Web twin: store.ts metaVOf (Number.isSafeInteger). */
    private fun metaV(v: WireVault): Long {
        val meta = account.decryptVaultMeta(v.vaultId, v.metaBlob)
        val p = meta["metaV"] as? kotlinx.serialization.json.JsonPrimitive ?: return 0L
        if (p.isString) return 0L // "999999" is not a counter
        return Account.parseMetaV(p.content)
    }

    /**
     * One removedGrants entry, tri-state (spec 03 §4/§11):
     *  - vault NOT held before the pull → unverifiable / unknown → silent no-op (no banner);
     *  - a replayed tombstone whose deleteId is already consumed → recognized, kept live, no warn;
     *  - this device initiated the delete/leave → drop cleanly, no banner;
     *  - held VK → verify the relayed proof: VALID → soft-hide + attributed notice; INVALID or a
     *    bare revocation → soft-hide + anomaly warning; 'left' → soft-hide + calm "you left".
     * Never hard-purges before purgeAt even on a valid proof (bounds tombstone-replay to a
     * self-healing ≤7d soft-hide). The vault always leaves the LIVE view; holding retains it.
     */
    private fun handleRemovedGrant(
        vaultId: String,
        info: RemovedGrantInfo?,
        cachedName: String?,
        since: Long,
        resyncing: Boolean,
    ) {
        // One-shot self-initiation marker (#4): consumed on the FIRST removedGrant processed
        // for this vault, no matter which branch runs below — a stale entry must never
        // linger to misread a LATER genuine removal as self-initiated and bypass holding.
        val selfInitiated = suppressDrop.remove(vaultId)

        // A stale/replayed tombstone of an already-restored vault: keep it live, do not re-warn.
        val deleteId = info?.deleteId
        if (info?.reason == "deleted" && deleteId != null && cache.isConsumedDeleteId(deleteId)) return

        // Unverifiable: the VK was not held before this pull (fresh device, hidden grant, or a
        // since=0 / resync pull) → silent no-op. Drop any stray unusable row.
        if (cachedName == null || since == 0L || resyncing) {
            hardDropLocal(vaultId, forgetKeyMemory = selfInitiated)
            return
        }

        // This device initiated the delete/leave — drop cleanly, no banner (design §4/§13). The user's own action is
        // the one drop that clears this device's key memory for the vault (A7 review MEDIUM-1).
        if (selfInitiated) {
            hardDropLocal(vaultId, forgetKeyMemory = true)
            return
        }

        val reason = info?.reason ?: "removed"
        if (reason == "removed" || reason == "left") {
            handleRemovalOrLeave(vaultId, reason, info, cachedName)
            return
        }
        val verdict = if (verifyRemoval(vaultId, reason, info)) "valid" else "anomaly"

        // Snapshot ciphertext + move to holding BEFORE forgetting the VK.
        val parkedCount = moveToHolding(vaultId, reason, info, verdict == "valid", proof = if (verdict == "valid") PROOF_VALID else PROOF_ANOMALY)

        when {
            verdict == "anomaly" -> pushNotice(LifecycleNotice(account.newItemId(), vaultId, cachedName, "anomaly"))
            reason == "deleted" -> pushNotice(
                LifecycleNotice(
                    account.newItemId(), vaultId, cachedName, "deleted",
                    purgeAt = info?.purgeAt, parkedCount = parkedCount.takeIf { it > 0 },
                ),
            )
            else -> pushNotice(LifecycleNotice(account.newItemId(), vaultId, cachedName, "removed"))
        }
    }

    /**
     * `removed` / `left` on a vault this device held, not self-initiated (security review 2026-10, root cause A §6.3,
     * §8.6; branch A7). [io.silencelen.andvari.core.crypto.RemovalProof.decide] runs the verification order against
     * the held VK, this device's `liveSince` and the consumed set (device ∪ account state); its verdict picks the
     * banner. A valid verdict's `(vaultId, nonce, issuedAt)` is consumed in the SAME transaction that moves the vault
     * to the holding area (this runs inside [applyPull]'s [VaultCache.atomically]). The data handling is the same for
     * every verdict: holding area, 30 days.
     */
    private fun handleRemovalOrLeave(vaultId: String, reason: String, info: RemovedGrantInfo?, cachedName: String) {
        // Sharing review 2026-11 (item 3): under a key this device does not trust, no removal proof verifies.
        val decision = if (!lifecycleKeyTrusted(vaultId)) {
            io.silencelen.andvari.core.crypto.RemovalProof.Decision(io.silencelen.andvari.core.crypto.RemovalProof.Verdict.ANOMALY, "untrusted key")
        } else runCatching {
            io.silencelen.andvari.core.crypto.RemovalProof.decide(
                crypto = account.cryptoProvider(),
                lifecycleKey = account.lifecycleKeyFor(vaultId),
                vaultId = vaultId,
                myUserId = account.userId,
                reason = reason,
                proofV = info?.proofV,
                proof = info?.removeProof,
                nonce = info?.removeNonce,
                issuedAt = info?.issuedAt,
                consumed = consumedFor(vaultId),
                consumedAccount = accountConsumedFor(vaultId),
                consumedAccountAt = accountConsumedAtFor(vaultId),
                liveSince = cache.liveSince(vaultId),
                now = nowMs(),
            )
        }.getOrElse { io.silencelen.andvari.core.crypto.RemovalProof.Decision(io.silencelen.andvari.core.crypto.RemovalProof.Verdict.ANOMALY, "error") }
        // Consume first, then snapshot + move to holding BEFORE forgetting the VK: one transaction.
        val consumeNonce = decision.consumeNonce
        val consumeAt = decision.consumeIssuedAt
        if (consumeNonce != null && consumeAt != null) cache.addConsumedNonce(vaultId, consumeNonce, consumeAt)
        // Item 6: the verdict is kept with the held copy, so "Recently removed" says what this device found.
        moveToHolding(vaultId, reason, info, verifiedDelete = false, proof = decision.verdict.name)
        val n = when (decision.verdict) {
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.VALID ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, if (reason == "left") "left" else "removed")
            // A7 review LOW-3: a v1 proof is qualified ("sent by an older app version"), never shown as fully genuine.
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.VALID_LEGACY ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, "removed", reason = REMOVED_LEGACY)
            // A7 review MEDIUM-2: another of this user's devices already consumed this genuine proof. Calm.
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.ALREADY_RECORDED ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, if (reason == "left") "left" else "removed", reason = ALREADY_RECORDED)
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.LEFT_UNPROVEN ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, "left", reason = LEFT_UNPROVEN)
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.REPLAY_DENIED ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, "replay-denied", reason = REMOVAL_REPLAY)
            io.silencelen.andvari.core.crypto.RemovalProof.Verdict.ANOMALY ->
                LifecycleNotice(account.newItemId(), vaultId, cachedName, "anomaly")
        }
        pushNotice(n)
    }

    /** Verify the relayed delete proof under the still-held VK (spec 03 §11). `removed` / `left` go through
     *  [handleRemovalOrLeave] instead (branch A7). */
    private fun verifyRemoval(vaultId: String, reason: String, info: RemovedGrantInfo?): Boolean {
        if (info == null || reason != "deleted") return false // a bare revocation of a held vault is never "valid"
        if (!lifecycleKeyTrusted(vaultId)) return false // sharing review 2026-11 (item 3)
        return runCatching {
            val key = account.lifecycleKeyFor(vaultId)
            val crypto = account.cryptoProvider()
            val proof = info.deleteProof ?: return false
            val id = info.deleteId ?: return false
            LifecycleProof.verify(LifecycleProof.delete(crypto, key, vaultId, id), proof)
        }.getOrDefault(false)
    }

    /**
     * Move a removed vault's rows into the ciphertext-only holding area (design §6), then
     * drop it from the live view. Parked = this cycle's staged denials (F21) + any not-yet-
     * flushed queued mutations for the vault (they would only be denied) + anything already
     * held. Returns the parked count for the notice. The item snapshot reuses the cache's
     * ciphertext envelopes verbatim — nothing is re-encrypted, nothing plaintext at rest.
     * The pre-pull name is NOT taken: the holding record stores no plaintext name, and the
     * "Recently removed" surface re-derives it from the retained grant ([heldVaults]).
     */
    private fun moveToHolding(
        vaultId: String,
        reason: String,
        info: RemovedGrantInfo?,
        verifiedDelete: Boolean,
        proof: String,
    ): Int {
        val items = cache.envelopes().filter { it.vaultId == vaultId && !it.deleted }
        val staged = preParkedByVault.remove(vaultId)?.map { it.mutation } ?: emptyList()
        val queued = cache.pending().filter { it.vaultId == vaultId }
        val parked = ((cache.getHeld(vaultId)?.parked ?: emptyList()) + staged + queued).distinctBy { it.mutationId }
        // Verified deletes expunge at purgeAt (the server erases then); everything else at +30d.
        val expungeAt = if (verifiedDelete && reason == "deleted" && info?.purgeAt != null) info.purgeAt else nowMs() + 30 * DAY_MS
        cache.putHeld(
            HeldVaultRecord(
                vault = cache.vaults().find { it.vaultId == vaultId } ?: WireVault(vaultId, "shared", 0, "", 0),
                grant = cache.grants().find { it.vaultId == vaultId }, // retained (normative, design §6)
                items = items,
                reason = reason,
                // Item 6: a removal or leave whose proof verified is verified too (it used to read as unverified).
                verified = verifiedDelete || proof in VERIFIED_REMOVAL_PROOFS,
                purgeAt = info?.purgeAt,
                deleteId = info?.deleteId,
                parked = parked,
                expungeAt = expungeAt,
                proof = proof,
            ),
        )
        hardDropLocal(vaultId)
        return parked.size
    }

    /**
     * Drop a vault from the LIVE view: rows, queued mutations, key/role, incoming offer, and this device's liveSince.
     *
     * A7 review MEDIUM-1: the device's KEY MEMORY for the vault (the §8.2 vouch and the held-key tag) survives every
     * server-driven drop — every removal verdict, the silent resync drop — because the server could otherwise reset
     * it and re-add the vault under a key it chose (no step of root cause A re-keys a vault, so a genuine re-add
     * carries the same key). Only a drop the USER initiated on this device ([forgetKeyMemory]: their own leave or
     * delete) clears it, which keeps "leave it and ask its owner to add you again" a working recovery for vk_mismatch.
     */
    private fun hardDropLocal(vaultId: String, forgetKeyMemory: Boolean = false) {
        // The vault's rows go, so every item left unflagged loses its landed copy sources, in one transaction:
        // the pull's when a vault leaves on a pull, else one opened here (this device's own leave or delete).
        cache.atomically {
            cache.dropVault(vaultId)
            for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) {
                dropLandedIfUnflagged(sourceItemId)
            }
        }
        // Its rows that waited to be judged go with it: the vault is no longer read here.
        cache.dropItemsUnjudgedIn(vaultId)
        cache.dropPending(vaultId)
        account.removeVault(vaultId)
        incomingByVault.remove(vaultId)
        cache.setLiveSince(vaultId, null)
        if (forgetKeyMemory) {
            account.forgetKeyMemory(vaultId)
            persistVouches(persistedVouches().filterNot { it.vaultId == vaultId })
            persistHeldKeyRows(persistedHeldKeys().filterNot { it.vaultId == vaultId })
        }
    }

    /**
     * Expunge holding-area entries past their deadline (purgeAt / +30d, design §6), but only those with nothing of the
     * person's parked in them: a copy that holds changes not saved elsewhere stays, past the date and through any jump of
     * the clock, until they are replayed or saved elsewhere or the person removes it (as the item engine's own expiry).
     */
    private fun pruneHolding() {
        val now = nowMs()
        for (h in cache.heldVaults()) if (h.expungeAt <= now && h.parked.isEmpty()) cache.removeHeld(h.vault.vaultId)
    }

    /**
     * Recompute transfer state for one vault row (spec 03 §11). A pending offer TO us
     * surfaces ONLY after its proof verifies under the held VK, is unexpired, and its seq
     * beats the last VERIFIED one (replay floor). A completed transfer is verified via the
     * relayed wrapHash; only a VERIFIED completion advances the seen-seq chain — an
     * unverifiable row must not suppress the notice when the genuine wrapHash arrives on a
     * later pull, nor (via a fabricated huge seq) mute future offers. A verified completion
     * also retracts any earlier transfer-anomaly warning for the vault.
     *
     * Sharing review 2026-11: under a key this device does not trust no offer is listed and no completion verifies (item
     * 3, [lifecycleKeyTrusted]); and a completion away from this account, while its own record says it owns the vault,
     * is believed only for an offer this account made and did not cancel (finding 1, [decideHeldHandovers]).
     */
    private fun applyTransferState(vault: WireVault, noticeable: Boolean) {
        val vaultId = vault.vaultId
        if (!account.hasVault(vaultId)) return
        // Incoming offer: recomputed each pull, so a cancel/expiry/re-designate (all
        // re-deliver the row) clears a stale banner.
        incomingByVault.remove(vaultId)
        val crypto = account.cryptoProvider()
        val seenSeq = cache.lastVerifiedTransferSeq(vaultId)
        val keyTrusted = lifecycleKeyTrusted(vaultId)
        val pt = vault.pendingTransfer
        if (keyTrusted && pt != null && pt.toUserId == account.userId && pt.expiresAt > nowMs() && pt.seq > seenSeq) {
            runCatching {
                val key = account.lifecycleKeyFor(vaultId)
                val expected = LifecycleProof.offer(crypto, key, vaultId, pt.offerId, pt.toUserId, pt.expiresAt, pt.seq)
                if (LifecycleProof.verify(expected, pt.proof)) {
                    incomingByVault[vaultId] = IncomingTransfer(
                        vaultId = vaultId,
                        vaultName = account.decryptVaultName(vaultId, vault.metaBlob) ?: VAULT_NAME_FALLBACK,
                        offerId = pt.offerId,
                        seq = pt.seq,
                        expiresAt = pt.expiresAt,
                    )
                }
            } // no key / bad proof — no consent screen (spec 03 §11)
        }
        val lt = vault.lastTransfer
        if (lt != null && lt.seq > seenSeq) {
            val wrapHash = lt.wrapHash
            val verified = keyTrusted && wrapHash != null && runCatching {
                val key = account.lifecycleKeyFor(vaultId)
                val expected = LifecycleProof.acceptFromHash(crypto, key, vaultId, lt.offerId, lt.newOwnerUserId, lt.seq, wrapHash)
                LifecycleProof.verify(expected, lt.acceptProof)
            }.getOrDefault(false)
            val name = account.decryptVaultName(vaultId, vault.metaBlob) ?: VAULT_NAME_FALLBACK
            // Finding 1: any member can make a proof that checks. Away from this account while its record says it owns
            // the vault, the handover waits until this device has read the account's record of its own offers.
            if (verified && lt.newOwnerUserId != account.userId && ownsVault(vaultId) && !isOwnLiveOffer(vaultId, lt.offerId, lt.newOwnerUserId)) {
                heldHandovers[vaultId] = noticeable || heldHandovers[vaultId] == true
                return
            }
            heldHandovers.remove(vaultId)
            if (verified) {
                cache.setLastVerifiedTransferSeq(vaultId, lt.seq)
                // A6b: a verified transfer to someone else ends this account's ownership evidence (only ever removes).
                if (lt.newOwnerUserId != account.userId && ownsVault(vaultId)) ownershipReleases.add(vaultId)
                // A verified completion supersedes any earlier unverified-sighting warning.
                noticeList.removeAll { it.vaultId == vaultId && it.kind == "transfer-anomaly" }
                if (noticeable) {
                    pushNotice(
                        LifecycleNotice(
                            account.newItemId(), vaultId, name, "transfer-complete",
                            newOwnerUserId = lt.newOwnerUserId, becameMine = lt.newOwnerUserId == account.userId,
                        ),
                    )
                }
            } else if (noticeable) {
                // Invalid proof / missing wrapHash on a locally-held vault: retain-and-warn
                // (design §4 TRANSFER 5) — the ownership change couldn't be verified.
                pushNotice(LifecycleNotice(account.newItemId(), vaultId, name, "transfer-anomaly", newOwnerUserId = lt.newOwnerUserId))
            }
        }
    }

    private fun pushNotice(n: LifecycleNotice) {
        // Collapse a repeat notice for the same vault+kind (idempotent re-pulls).
        noticeList.removeAll { it.vaultId == n.vaultId && it.kind == n.kind }
        noticeList.add(n)
    }

    /** Finding 1: vaults whose handover away from this account [applyTransferState] held back (vaultId → noticeable). */
    private val heldHandovers = LinkedHashMap<String, Boolean>()

    /**
     * Finding 1: decide the handovers [applyTransferState] held back, once this device has read the account's record (run
     * after a successful account-state read in [sync]). An offer this account made and did not cancel, or a vault its
     * record no longer says it owns: the handover is applied as any other. Anything else is a `transfer-anomaly`
     * ([TRANSFER_NOT_OFFERED]), and the account's ownership record is kept, so its devices go on treating the vault as its
     * own; the transfer's seq is not taken as verified.
     */
    private fun decideHeldHandovers() {
        for ((vaultId, noticeable) in heldHandovers.toList()) {
            heldHandovers.remove(vaultId)
            val vault = cache.vaults().find { it.vaultId == vaultId } ?: continue
            val lt = vault.lastTransfer ?: continue
            if (!account.hasVault(vaultId)) continue
            if (isOwnLiveOffer(vaultId, lt.offerId, lt.newOwnerUserId) || !ownsVault(vaultId)) {
                applyTransferState(vault, noticeable)
                continue
            }
            if (noticeable) {
                val name = account.decryptVaultName(vaultId, vault.metaBlob) ?: VAULT_NAME_FALLBACK
                pushNotice(LifecycleNotice(account.newItemId(), vaultId, name, "transfer-anomaly", newOwnerUserId = lt.newOwnerUserId, reason = TRANSFER_NOT_OFFERED))
            }
        }
    }

    // ==== vault lifecycle: read surfaces ====

    /** The pending lifecycle notices for the UI banner (spec 03 §11). */
    fun notices(): List<LifecycleNotice> = noticeList.toList()

    fun dismissNotice(id: String) {
        noticeList.removeAll { it.id == id }
    }

    fun clearNotices() = noticeList.clear()

    /** Vaults soft-hidden in the holding area (the "Recently removed" surface). The name is
     *  re-derived from the retained grant + metaBlob on each read — never persisted. */
    fun heldVaultInfos(): List<HeldVaultInfo> {
        pruneHolding()
        return cache.heldVaults().map { h ->
            HeldVaultInfo(
                vaultId = h.vault.vaultId,
                name = h.grant?.let { account.peekVaultName(it, h.vault.metaBlob) } ?: VAULT_NAME_FALLBACK,
                reason = h.reason,
                verified = h.verified,
                purgeAt = h.purgeAt,
                expungeAt = h.expungeAt,
                proof = h.proof,
            )
        }
    }

    /** Verified incoming ownership offers TO us — the accept consent screen renders per entry. */
    fun incomingTransfers(): List<IncomingTransfer> = incomingByVault.values.toList()

    /** The pending offer on a vault (for the owner's "Ownership offer to …" chip), or null. */
    fun pendingTransferFor(vaultId: String): PendingTransfer? =
        cache.vaults().find { it.vaultId == vaultId }?.pendingTransfer

    /**
     * Whether the pending offer on [vaultId] is this account's own (sharing review 2026-11, item 5): its proof checks under
     * the vault's key, one this device trusts, and it is an offer this account made and did not cancel. Otherwise it is
     * only what the server reports, and a screen must not say "You asked".
     */
    fun pendingTransferIsOwn(vaultId: String): Boolean {
        val pt = pendingTransferFor(vaultId) ?: return false
        if (!lifecycleKeyTrusted(vaultId) || !isOwnLiveOffer(vaultId, pt.offerId, pt.toUserId)) return false
        return runCatching {
            val expected = LifecycleProof.offer(account.cryptoProvider(), account.lifecycleKeyFor(vaultId), vaultId, pt.offerId, pt.toUserId, pt.expiresAt, pt.seq)
            LifecycleProof.verify(expected, pt.proof)
        }.getOrDefault(false)
    }

    // ==== vault lifecycle: actions (spec 03 §11) ====

    /**
     * Reconcile sync after a lifecycle op COMMITTED server-side (#1). Transport/offline
     * failures are swallowed — the op itself succeeded, a later sync trues up ([onFailure]
     * lets the caller clean its local view first). But a genuine-denial ApiException from
     * the same cycle is real user-facing information about a DIFFERENT edit being dropped
     * (e.g. a queued reader edit on an unrelated vault) — it must propagate, never be
     * silently swallowed with the edit.
     */
    private suspend fun reconcileSync(onFailure: (() -> Unit)? = null) {
        try {
            sync()
        } catch (e: Throwable) {
            onFailure?.invoke()
            if (e is ApiException && e.code == "denied") throw e
        }
    }

    /** DELETE (soft, 7d grace). Mints a fresh deleteId + delete proof under the held VK.
     *  This device initiated it, so the reconcile pull drops the vault cleanly (no banner);
     *  the owner restores it from Recently deleted. Returns the server-erase deadline. */
    suspend fun deleteSharedVault(vaultId: String): Long {
        val deleteId = account.newItemId()
        val key = account.lifecycleKeyFor(vaultId)
        val proof = LifecycleProof.delete(account.cryptoProvider(), key, vaultId, deleteId)
        val resp = api.deleteVault(vaultId, VaultDeleteRequest(deleteId, proof))
        suppressDrop.add(vaultId)
        try {
            reconcileSync(onFailure = { hardDropLocal(vaultId, forgetKeyMemory = true) })
        } finally {
            suppressDrop.remove(vaultId) // #4: never outlives the action's own reconcile
        }
        return resp.purgeAt
    }

    /** The caller's own in-grace deleted vaults — re-opens each VK from the wrappedVk it
     *  already owned so the name shows AND restore can mint its proof (ZK-clean). */
    suspend fun listDeleted(): List<DeletedVaultInfo> = api.deletedVaults().map { d ->
        var name = VAULT_NAME_FALLBACK
        runCatching {
            account.addGrant(WireGrant(d.vaultId, account.userId, "owner", d.wrappedVk, 0, null))
            name = account.decryptVaultName(d.vaultId, d.metaBlob) ?: VAULT_NAME_FALLBACK
        } // can't open — placeholder; restore will fail loudly if truly lost
        DeletedVaultInfo(d.vaultId, name, d.deletedAt, d.purgeAt, d.deleteId)
    }

    /** RESTORE (within grace). Requires the VK held (listDeleted re-opened it). */
    suspend fun restoreSharedVault(vaultId: String, deleteId: String) {
        val key = account.lifecycleKeyFor(vaultId)
        val proof = LifecycleProof.restore(account.cryptoProvider(), key, vaultId, deleteId)
        api.restoreVault(vaultId, VaultRestoreRequest(deleteId, proof))
        cache.addConsumedDeleteId(deleteId)
        reconcileSync() // restore committed; a failed reconcile trues up later
    }

    /** LEAVE (self-removal). This device initiated it → drop cleanly (no "you left" banner here). Carries a v2
     *  leave proof (root cause A §6.2, branch A7) so this member's OTHER devices can verify the leave. */
    suspend fun leaveSharedVault(vaultId: String) {
        val nonce = LifecycleProof.newNonce(account.cryptoProvider())
        val issuedAt = nowMs()
        val proof = LifecycleProof.leave(account.cryptoProvider(), account.lifecycleKeyFor(vaultId), vaultId, account.userId, nonce, issuedAt)
        api.leaveVault(vaultId, io.silencelen.andvari.core.model.VaultLeaveRequest(proofV = 2, proof = proof, nonce = nonce, issuedAt = issuedAt))
        // A6b: leaving ends this account's ownership evidence for the vault (if it had any).
        if (ownsVault(vaultId)) runCatching { accountState.update { AccountState.withoutOwned(it, vaultId, nowMs()) } }
        suppressDrop.add(vaultId)
        try {
            reconcileSync(onFailure = { hardDropLocal(vaultId, forgetKeyMemory = true) })
        } finally {
            suppressDrop.remove(vaultId) // #4: never outlives the action's own reconcile
        }
    }

    /**
     * REMOVE a member (owner; root cause A §6.2, branch A7): mints a v2 removal proof under the held VK — a fresh
     * 16-byte nonce and this device's clock — and sends it with the DELETE, so the removed member's devices can
     * attribute the removal and refuse a replay. Web twin: store.ts `removeVaultMember`.
     */
    suspend fun removeVaultMember(vaultId: String, userId: String) {
        val nonce = LifecycleProof.newNonce(account.cryptoProvider())
        val issuedAt = nowMs()
        val proof = LifecycleProof.removeV2(account.cryptoProvider(), account.lifecycleKeyFor(vaultId), vaultId, userId, nonce, issuedAt)
        // A9 (M-3): this device's own durable record of the removal, written BEFORE the request so no later rollback of
        // account state can make this device offer the pair as "previously shared" again.
        recordIssuedTombstoneHere(vaultId, userId, issuedAt)
        api.removeVaultMember(vaultId, userId, io.silencelen.andvari.core.model.VaultMemberRemoveRequest(proof = proof, nonce = nonce, proofV = 2, issuedAt = issuedAt))
        // A6b: a removed member's pair leaves the issued-grants record (tombstoned) on every device of the owner.
        runCatching { accountState.update { AccountState.withoutIssued(it, vaultId, userId, nowMs()) } }
        reconcileSync()
    }

    /**
     * TRANSFER offer. seq = the vault's last completed transfer seq + 1 (= transferSeq+1). Sharing review 2026-11: only to
     * a member verified on this device whose key the server still serves (item 4; [MemberNotVerifiedException] otherwise),
     * and the offer is on this account's record before it is sent (finding 1); one the server refuses is marked cancelled.
     */
    suspend fun offerTransfer(vaultId: String, toUserId: String) {
        requireOwned(vaultId) // A6b: an owner-only action, never on the server's role label alone
        val target = api.vaultMembers(vaultId).firstOrNull { it.userId == toUserId } ?: throw MemberNotVerifiedException(toUserId)
        if (memberPinState(toUserId, target.identityPub) != MemberPinState.PINNED) throw MemberNotVerifiedException(toUserId)
        val seq = (cache.vaults().find { it.vaultId == vaultId }?.lastTransfer?.seq ?: 0L) + 1
        val offerId = account.newItemId()
        val expiresAt = nowMs() + 14 * DAY_MS
        val key = account.lifecycleKeyFor(vaultId)
        val proof = LifecycleProof.offer(account.cryptoProvider(), key, vaultId, offerId, toUserId, expiresAt, seq)
        recordOwnOffers(listOf(OwnOffer(vaultId, offerId, toUserId, nowMs())))
        try {
            api.offerTransfer(vaultId, TransferOfferRequest(toUserId, offerId, expiresAt, proof))
        } catch (e: ApiException) {
            // Refused: the offer does not stand, so a handover of it later is never taken for this account's own.
            cancelOwnOffers { it.offerId == offerId }
            throw e
        }
        reconcileSync()
    }

    /**
     * TRANSFER cancel (owner) or decline (target). The owner's offers for the vault are on record as cancelled before the
     * cancel is sent (finding 1): the server can keep serving the offer and complete it, and this account's devices then
     * warn instead of taking it for a handover this account made.
     */
    suspend fun cancelTransfer(vaultId: String) {
        cancelOwnOffers { it.vaultId == vaultId }
        api.cancelTransfer(vaultId)
        incomingByVault.remove(vaultId)
        reconcileSync()
    }

    /**
     * TRANSFER accept (design §4 TRANSFER 3) of the offer [offerId] shown to the person. Re-verifies the offer proof under
     * the held VK BEFORE acting, mints + round-trip-verifies the owner wrap (same construction as vault creation), and
     * posts acceptProof over sha256(wrappedVk). Fails loudly rather than post an unopenable wrap.
     */
    suspend fun acceptTransfer(vaultId: String, offerId: String) {
        val pt = cache.vaults().find { it.vaultId == vaultId }?.pendingTransfer
        if (pt == null || pt.toUserId != account.userId) {
            throw ApiException(409, "transfer_not_pending", "no ownership offer pending for you")
        }
        // Sharing review 2026-11 (item 2): only the offer the person was shown ([incomingTransfers]), and only one newer
        // than the last handover this device verified.
        if (pt.offerId != offerId || incomingByVault[vaultId]?.offerId != offerId) {
            throw ApiException(409, "transfer_not_pending", "this ownership offer is no longer the one shown")
        }
        if (pt.seq <= cache.lastVerifiedTransferSeq(vaultId)) throw ApiException(409, "transfer_not_pending", "this ownership offer was already used")
        if (pt.expiresAt <= nowMs()) throw ApiException(409, "transfer_not_pending", "this ownership offer has expired")
        if (!lifecycleKeyTrusted(vaultId)) throw ApiException(400, "not_transfer_target", "the offer could not be verified with the vault's key")
        val key = account.lifecycleKeyFor(vaultId)
        val crypto = account.cryptoProvider()
        val expected = LifecycleProof.offer(crypto, key, vaultId, pt.offerId, pt.toUserId, pt.expiresAt, pt.seq)
        if (!LifecycleProof.verify(expected, pt.proof)) {
            throw ApiException(400, "not_transfer_target", "the offer could not be verified with the vault's key")
        }
        val wrappedVk = account.buildOwnerWrap(vaultId) // throws if it fails round-trip
        val proof = LifecycleProof.accept(crypto, key, vaultId, pt.offerId, account.userId, pt.seq, wrappedVk)
        api.acceptTransfer(vaultId, TransferAcceptRequest(pt.offerId, wrappedVk, proof))
        incomingByVault.remove(vaultId)
        // A6b: this account accepted the vault, verified under its key: its own evidence of ownership.
        runCatching { accountState.update { AccountState.withOwned(it, vaultId, nowMs()) } }
        reconcileSync()
    }

    /** RENAME. Read-modify-write metaBlob (name only, unknown fields preserved, metaV bumped),
     *  with the current vault rev as the stale-write guard. A 409 stale_meta (a concurrent
     *  change) auto-resyncs and retries ONCE on top of the fresh row (never a silent
     *  last-write-wins). */
    suspend fun renameVault(vaultId: String, newName: String, retry: Boolean = true) {
        val vault = cache.vaults().find { it.vaultId == vaultId } ?: throw CryptoException("vault not found")
        val metaBlob = account.buildRenameMeta(vaultId, vault.metaBlob, newName)
        try {
            api.updateVaultMeta(vaultId, VaultMetaUpdateRequest(metaBlob, vault.rev))
        } catch (e: ApiException) {
            if (retry && e.code == "stale_meta") {
                sync() // pull the newer row, then rebuild the rename on top of it
                return renameVault(vaultId, newName, retry = false)
            }
            throw e
        }
        reconcileSync()
    }

    // ==== F19: move / copy an item into another vault (design §8) ====

    /** Mint a move/copy gesture: fresh newItemId + per-attachment fresh fileKeys, captured
     *  ONCE. A retry MUST reuse the SAME gesture (server dedup converges); a new deliberate
     *  copy gets a fresh one. [del]=true = move (copy then delete source); false = copy. */
    fun newMoveGesture(itemId: String, targetVaultId: String, del: Boolean): MoveGesture {
        val src = openCached(itemId) ?: throw CryptoException("the item to move is no longer here")
        return MoveGesture(
            gestureId = account.newItemId(),
            sourceItemId = itemId,
            sourceVaultId = src.vaultId,
            sourceRev = src.rev, // the rev of the content copied — the delete leg's stale-write guard
            targetVaultId = targetVaultId,
            newItemId = account.newItemId(),
            del = del,
            attachments = src.doc.attachments.map {
                GestureAttachment(
                    oldId = it.id,
                    newId = account.newItemId(),
                    newFileKey = Bytes.toB64(account.newFileKey()), // FRESH — breaks the sha256(ciphertext) linkage
                    name = it.name,
                    size = it.size,
                )
            },
        )
    }

    /** UUIDv4-shaped id from sha256("gesture|gestureId|leg") — a retry of the same gesture
     *  replays the same mutationIds (server dedup key = deviceId+mutationId). Shaping is the
     *  ONE shared [Bytes.uuidV4FromBytes] (also behind ConflictCopy + Account ids). */
    private fun gestureMutationId(gestureId: String, leg: String): String =
        Bytes.uuidV4FromBytes(account.cryptoProvider().sha256("gesture|$gestureId|$leg".encodeToByteArray()))

    /**
     * Run a move/copy gesture (design §8 safe shape): COPY LEG FIRST (fresh ids, attachments
     * re-encrypted under fresh fileKeys), wait for a POSITIVE `applied`/`conflict`, THEN —
     * for a move — delete the SOURCE with the baseRev of the content actually copied. Copy
     * denied → [CopyDeniedException], source untouched. A missing/unknown copy status is NOT
     * a durable copy — abort with the source untouched. Delete conflict (source changed) →
     * resync + [ItemChangedException], never a blind retry. Idempotent per gesture
     * (mutationIds derive from gestureId; the server replays stored results verbatim).
     * Pushed DIRECTLY (never queued): the gate must inspect this leg's own result.
     */
    suspend fun runGesture(g: MoveGesture, onProgress: ((done: Int, total: Int) -> Unit)? = null, finalSync: Boolean = true) {
        val src = openCached(g.sourceItemId)
            ?: throw CryptoException("The item to move is no longer here — it may have changed or been removed.")
        // INV-HOME: the gesture was minted for the source in its vault; it never runs against another vault's copy.
        if (src.vaultId != g.sourceVaultId) throw ItemChangedVaultsException()

        // --- COPY LEG ---
        var newDoc = src.doc
        if (g.attachments.isNotEmpty()) {
            val newRefs = ArrayList<AttachmentRef>(g.attachments.size)
            var done = 0
            onProgress?.invoke(0, g.attachments.size)
            for (a in g.attachments) {
                val srcRef = src.doc.attachments.find { it.id == a.oldId }
                    ?: throw CryptoException("an attachment vanished from the source item")
                val plain = downloadAttachment(srcRef)
                val enc = Attachments.encrypt(account.cryptoProvider(), Bytes.fromB64(a.newFileKey), plain)
                try {
                    api.uploadAttachment(a.newId, g.newItemId, g.targetVaultId, enc.header + enc.ciphertext)
                } catch (e: ApiException) {
                    // Gesture RETRY (memo reused while the source rev is unchanged): this
                    // attempt's re-encryption carries a fresh random secretstream header, so a
                    // copy leg that partially landed before the failure now trips the server's
                    // sha-matched dedup on its own once-minted id. Ours-by-construction: skip.
                    if (e.code != "attachment_id_taken") throw e
                }
                newRefs.add(AttachmentRef(id = a.newId, name = a.name, size = a.size, fileKey = a.newFileKey))
                onProgress?.invoke(++done, g.attachments.size)
            }
            newDoc = newDoc.copy(attachments = newRefs)
        }
        // The copy's row kept here is what is sent: without a passkey record that cannot sign ([sealFor] leaves it out).
        newDoc = PasskeyBlankKey.withoutDead(newDoc)
        // INV-SEAL (c): the destination the user chose; the fresh id takes it as its home.
        val upload = sealFor(SealProvenance.Chosen(g.targetVaultId), g.newItemId, newDoc)
        val copyResp = api.push(
            PushRequest(listOf(Mutation(gestureMutationId(g.gestureId, "copy"), "put", g.newItemId, g.targetVaultId, 0, upload))),
        )
        val copyResult = copyResp.results.firstOrNull()
        if (copyResult?.status == "denied") throw CopyDeniedException() // ABORT — source untouched
        // POSITIVE confirmation required (design §8): only `applied`, or `conflict` (put-over-
        // existing on a crash-window retry: our copy won, content is present), may proceed to
        // the delete leg. A missing result or an unknown/future status is NOT a durable copy.
        if (copyResult?.status != "applied" && copyResult?.status != "conflict") {
            throw ApiException(0, "copy_unconfirmed", "The copy could not be confirmed — nothing was moved. Try again.")
        }
        if (account.hasVault(g.targetVaultId)) {
            val now = nowMs()
            val wire = WireItem(
                itemId = g.newItemId, vaultId = g.targetVaultId, rev = copyResult.newItemRev ?: 1,
                createdAt = now, updatedAt = now, deleted = false, conflict = false,
                formatVersion = upload.formatVersion, attachmentIds = upload.attachmentIds, blob = upload.blob,
            )
            // The copy's row is written without the flag: its item's landed sources go in the same transaction, opened here
            // (this leg holds none of its own). The item engine's twin.
            cache.atomically {
                cache.upsertItem(wire, VaultItem(g.newItemId, g.targetVaultId, wire.rev, now, newDoc))
                dropLandedIfUnflagged(g.newItemId)
            }
        }

        // --- DELETE LEG (move only) ---
        if (g.del) {
            val delResp = api.push(
                PushRequest(listOf(Mutation(gestureMutationId(g.gestureId, "delete"), "delete", g.sourceItemId, g.sourceVaultId, g.sourceRev, null))),
            )
            when (delResp.results.firstOrNull()?.status) {
                "conflict" -> {
                    // Resync so the user sees the newer source; a genuine-denial the resync
                    // surfaces (an UNRELATED dropped edit, #1) rides along as suppressed —
                    // the item-changed verdict stays the primary error.
                    val changed = ItemChangedException()
                    try {
                        sync()
                    } catch (e: Throwable) {
                        if (e is ApiException && e.code == "denied") changed.addSuppressed(e)
                    }
                    throw changed
                }
                "denied" -> throw SourceDeleteDeniedException()
                // The source's row goes, and its landed copy sources with it, in one transaction.
                else -> cache.atomically {
                    cache.deleteItem(g.sourceItemId)
                    dropLandedIfUnflagged(g.sourceItemId)
                }
            }
        }

        if (finalSync) {
            reconcileSync() // move/copy committed; offline reconcile trues up later; genuine denials surface (#1)
        }
    }

    /**
     * Bulk "copy all to Personal" (design §8) — the delete dialog's rescue step. COPY LEGS
     * ONLY: originals are NEVER deleted (abort mid-bulk is non-destructive; the vault delete
     * itself ends access, and grace-retains the originals so a restore genuinely returns
     * everything). Gestures are memoized per source item, so a RETRY after a mid-run failure
     * reuses the same ids and converges on server dedup instead of double-writing.
     */
    suspend fun copyAllToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)? = null): Int {
        // A11 (c04): with no personal vault in force there is no "Personal" to copy into: refuse with the §4.3 copy
        // ("Choose a vault for this item.") instead of sealing under vault "" (which surfaced as a crypto error).
        val personal = personalVaultOrRefuse()
        val items = cache.allItems().filter { it.vaultId == vaultId }
        var copied = 0
        for (it in items) {
            val gKey = "$vaultId|${it.itemId}|$personal"
            var g = bulkGestures[gKey]
            if (g == null || g.sourceRev != it.rev) {
                // New gesture only for a first attempt or when the source content changed
                // since the memoized attempt (a different rev IS different content).
                g = newMoveGesture(it.itemId, personal, del = false)
                bulkGestures[gKey] = g
            }
            runGesture(g, onProgress = null, finalSync = false)
            copied++
            onProgress?.invoke(copied, items.size)
        }
        reconcileSync()
        return copied
    }

    // ==== conflict materialization (spec 03 §5) ====

    /**
     * Conflict copies derive from PERSISTED state, not a transient in-loop list: a crash
     * between cursor-advance and materialization must not bury a displaced version
     * forever (spec 03 §5). The copy's itemId is deterministic over (itemId, rev) so
     * concurrent/restarted materializers converge on one copy; an already-present copy
     * means someone (possibly us, pre-crash) materialized — skip, the flag-clear is
     * theirs to land.
     *
     * On the pull road: no clear is planned over an item held deleted here, nor while a delete of it waits in
     * the queue (that delete goes first). A marked row whose document equals the version it displaced (another
     * writer's clear landed over the first) is never copied and nothing is said; its mark is cleared only on a later
     * sync of this device that meets the same marked revision, kept at rest as a revision only ([MARK_SEEN_PREFIX]).
     */
    private suspend fun materializeOutstandingConflicts() {
        val envelopes = cache.envelopes()
        val known = envelopes.mapTo(HashSet()) { it.itemId }
        // The copy ids whose flagged job this pass reached for a marked row.
        val reached = HashSet<String>()
        for (item in envelopes) {
            if (!item.conflict || item.deleted) continue
            // A delete of the item waiting in the queue goes before any clear of it, and no clear goes after it.
            if (cache.pending().any { it.itemId == item.itemId && it.op == "delete" }) continue
            // A copy of the newer version this device held is owed ([makeHeldConflictCopies]): until this device's own answer
            // put it on the server (its landing, bound to that version), no copy of the flagged content in its place and no
            // flag clear, whatever row is served or held under the copy's id; once its landing is kept, the flag is only
            // cleared.
            // With several versions kept, the clear waits until every source the item keeps in this row's vault has its own
            // landing, bound to its version; while one has none, no clear and no copy in its place. The flagged road
            // below, the equal-content rule included, is reached only when no source of the item waits.
            val sources = keptCopySourcesOf(item.itemId).filter { it.row.vaultId == item.vaultId }
            val owedCopyTaken = if (sources.isNotEmpty()) {
                sources.all { cache.heldCopyLanding(heldCopyIdOf(it), heldVersionOf(it.row)) != null }
            } else {
                heldCopyLanded(item.itemId)
            }
            if (sources.isNotEmpty() && !owedCopyTaken) continue
            // A put over this flagged row already waits for the item's archived versions ([floorWaits]): the clear would
            // wait for the same read, so none is added.
            if (item.itemId in floorWaits) continue
            // A reader must not materialize (its push would be denied, spec 03 §5) — the
            // flag waits for a writer/owner on some other device. INV-WRITE-KEY: nor under a key we may not seal with.
            if (account.roleFor(item.vaultId) == "reader" || !account.canSealUnder(item.vaultId)) continue
            // INV-CONFLICT (root cause A §5.1, A1b): the twin and the home must agree with the flagged row's vault, or
            // nothing is pushed and the pull raises its wrong-vault anomaly. (INV-HOME already keeps such a row out of
            // the cache; this is the second lock, and it no longer depends on the cache being keyed by itemId.)
            val twin = cache.getItem(item.itemId)
            if (ItemHome.conflict(twin?.vaultId, item.vaultId, cache.itemHome(item.itemId)) == ItemHome.Conflict.ABORT) {
                wrongVault.note(item.vaultId)
                continue
            }
            // BOTH mutations come from decrypt(flagged), sealed under flagged.vaultId (provenance (a)).
            val doc = runCatching { account.decryptItem(item) }.getOrNull() ?: continue // undecryptable → wait
            val provenance = SealProvenance.Envelope(item.vaultId)
            val copyId = deterministicCopyId(item.itemId, item.rev)
            // PDD-1: the CORRECT copy is built from the DISPLACED (losing) value by the pushing
            // client (materializeConflictFromServerItem); this path is the FALLBACK + flag
            // clearer. If the copy is already present (push side, a peer, or a prior pass), skip
            // re-creating it and just clear the flag. If it is absent (the conflict was caused by a
            // client that didn't materialize) preserve at least this value so clearing the flag
            // doesn't erase the only trace.
            // A1b review LOW-1 (availability; web twin: the pull's per-row try/catch around materializeConflict): the
            // copy id is deterministic, so a server can pre-claim home(copyId) under another vault and make this seal
            // refuse. The refusal is right, but it is THIS ROW's verdict: count it for the wrong-vault notice and
            // carry on, never let it escape and fail this sync and every later one while the flag stands.
            try {
                val mutations = mutableListOf<Mutation>()
                // A copy given up ([giveUpCopyJob]) is not made again: the mark is only cleared, also where the copy of the very
                // version this road would put was given up under that id before a restart (a mark kept bound to that
                // version, [copyGivenUpUnder]); a mark kept for another version stops nothing. Nor is a marked conflict copy
                // ever copied (a copy put applied over another device's copy): its mark is only cleared. Once the owed copy
                // of the held version is taken, nothing more is copied.
                // A row already under the copy id (opening here or not) does not end the copy: the copy's run compares it
                // with the version it would copy ([ConflictCopyFiles.run]).
                val rowUnder = copyId in known || cache.getItem(copyId) != null
                val landed = copyLocked { copyId in landedCopies }
                val copyNeeded = !owedCopyTaken && !landed && !copyGivenUp(copyId) && !ConflictCopyFiles.isCopyName(doc.name) && !keptCopyValue(item.itemId)
                // A copy of a document with files goes by its job ([runCopyJob]): one made from the displaced value, or one
                // made here (the flagged road). The mark stays until that copy has landed.
                var job = copyJob(copyId)
                if (job == null && copyNeeded) {
                    // Every marked row, with files or none, is copied from the DISPLACED version, read from the item's
                    // history (the newest version kept below the mark): one with files as a job whose files go up under
                    // fresh ids of its own, one without as it is. The marked value, text only, only when the history
                    // answered and keeps no such version. No answer, a fault, a 404 or a 403: no copy now, and the mark
                    // stays for a later pull.
                    val versions = try {
                        api.itemVersions(item.itemId)
                    } catch (e: Exception) {
                        if (e is KeysGoneException || e is kotlin.coroutines.cancellation.CancellationException) throw e
                        null
                    } ?: continue
                    val v = versions.filter { it.rev < item.rev && it.blob.isNotEmpty() }.maxByOrNull { it.rev }
                    val row = v?.let { WireItem(item.itemId, item.vaultId, it.rev, 0, it.archivedAt, false, false, it.formatVersion, emptyList(), it.blob) }
                    val shown = row?.let { r -> runCatching { account.decryptItem(r) }.getOrNull() }
                    when {
                        // The marked row's document equals the displaced version, apart from the seal, the
                        // item counter and the log head (a second clear of the flag landed over the first): nothing to copy
                        // and nothing is said. Cleared only on a later sync that meets the same marked revision; the writer
                        // whose own clear was answered with the conflict clears again at once ([settleOwnClear]).
                        shown != null && ItemCodec.sameContent(shown, doc) -> if (!markSeenBefore(item)) continue
                        // A copy of the version this road would put (the displaced one, else the marked value) given up
                        // under the copy id before a restart, its mark kept bound to that very version: none is made, and
                        // the mark is only cleared.
                        copyGivenUpUnder(copyId, row?.blob ?: item.blob) -> {}
                        // The marked value, text only, only under a copy id that holds no row.
                        row == null -> if (!rowUnder) mutations += queuedCopyPut(provenance, copyId, item.itemId, doc.copy(name = "${doc.name} (conflict ${isoDate(item.updatedAt)})", attachments = emptyList()), idsOf(doc))
                        // A kept version that does not open here makes nothing, says nothing and records nothing: the mark
                        // stays for a later pull, as when the history read gets no answer. That version stays on the server
                        // for every device of the vault, and another device may open it.
                        shown == null -> continue
                        shown.attachments.isEmpty() && !rowUnder -> mutations += queuedCopyPut(provenance, copyId, item.itemId, shown.copy(name = "${shown.name} (conflict ${isoDate(row.updatedAt)})"), emptySet())
                        // With files, or over a row already under the copy id: a job, whose run settles that row.
                        else -> job = makeCopyJob(copyId, row, shown, ConflictCopyFiles.Road.FLAGGED)
                    }
                }
                if (job != null) reached += copyId
                // A save's run still going holds the copies: the row keeps its mark until a later pull finds that run ended.
                if (job != null && copyRunning) continue
                if (job != null && !runFlaggedCopyJob(job) && !copyGivenUpUnder(copyId, job.row.blob)) continue
                mutations += putMutation(provenance, item.itemId, doc, item.rev) // clears the flag
                push(mutations)
                forgetMarkSeen(item.itemId)
                copyLocked { landedCopies.remove(copyId) }
                // The clear taken: the landed sources go with it, and the item's records ([dropClearedSources]). A clear
                // refused leaves the flagged row held here, and the sources with it.
                if (owedCopyTaken && !flaggedHere(item.itemId)) dropClearedSources(item.itemId, item.vaultId)
            } catch (e: ItemChangedVaultsException) {
                wrongVault.note(item.vaultId)
            } catch (e: VaultKeyNotVerifiedException) {
                wrongVault.note(item.vaultId)
            }
        }
        // The record of a marked revision seen goes once the item carries no flag here.
        for ((key, _) in cache.clientStates(MARK_SEEN_PREFIX)) {
            val id = key.removePrefix(MARK_SEEN_PREFIX)
            if (!flaggedHere(id)) forgetMarkSeen(id)
        }
        // Every other flagged job still waiting runs in this pass too, whether or not its row came back marked (another
        // device may have cleared the mark): no flagged job waits from one pull to the next without being run.
        if (!copyRunning) {
            if (!copyJobsLoaded) loadCopyJobs()
            val rest = copyLocked { copyJobs.values.filter { it.road == ConflictCopyFiles.Road.FLAGGED && it.copyId !in reached } }
            if (saveReconciling) runInSaveBound { holdingCopyRun { for (job in rest) runCopyJob(job) } } else for (job in rest) runCopyJob(job)
        }
        // A job made or run here for a flagged row is said as every waiting copy is.
        noteCopiesWaiting()
    }

    /**
     * Materialize the conflict copy from the server-returned LOSING version (spec 03 §5, PDD-1).
     * The pushing client is the ONLY party that receives the displaced value (MutationResult
     * .serverItem); the pull side sees only the winner. Creates just the copy — the conflict
     * flag is cleared by [materializeOutstandingConflicts] on the reconcile pull, which holds
     * the live winner. The copy id is deterministic over (itemId, winnerRev), the same
     * derivation the pull side uses, so an already-present copy is a no-op.
     */
    private suspend fun materializeConflictFromServerItem(d: Displaced) {
        val losing = d.losing
        if (account.roleFor(losing.vaultId) == "reader" || !account.canSealUnder(losing.vaultId)) return // a reader's push would be denied
        // INV-CONFLICT (A1b): the displaced value must be the item we wrote, in the vault we wrote it to and its home.
        // Its AD vault is then the vault the copy is sealed under (provenance (a)).
        if (ItemHome.serverItem(d.pushedVaultId, losing.vaultId, cache.itemHome(losing.itemId)) == ItemHome.ServerItem.ABORT) {
            wrongVault.note(losing.vaultId)
            return
        }
        val losingDoc = runCatching { account.decryptItem(losing) }.getOrNull() ?: return // held key → skip
        noteDisplaced(losing)
        val copyId = deterministicCopyId(losing.itemId, d.winnerRev)
        // A row already held under the copy id is no reason to stop: the copy's put goes over it, and that put's conflict
        // answer compares what stood there with the copy ([settleCopyConflict]), keeping a value that differs.
        // A losing version with files is copied by a job, run after the drain ([runCopyJobs]): its files go up under ids
        // and keys of the copy's own before the copy is put. One without files is put as it always was.
        if (losingDoc.attachments.isNotEmpty()) {
            if (copyJob(copyId) == null && !copyGivenUpUnder(copyId, losing.blob)) makeCopyJob(copyId, losing, losingDoc, ConflictCopyFiles.Road.PUSH)
            return
        }
        val copyDoc = losingDoc.copy(name = "${losingDoc.name} (conflict ${isoDate(losing.updatedAt)})")
        push(listOf(queuedCopyPut(SealProvenance.Envelope(losing.vaultId), copyId, losing.itemId, copyDoc, idsOf(losingDoc))))
    }

    /** The item each queued copy put of this session was made from, by copy id ([queuedCopyPut]), in memory. */
    private val queuedCopySources = HashMap<String, String>()

    /** The id derived from [text] as the copy's other ids are: the UUID-shaped sha256 of it. */
    private fun copyDerivedId(text: String): String = Bytes.uuidV4FromBytes(account.cryptoProvider().sha256(text.encodeToByteArray()))

    /**
     * The queued put of a conflict copy without files: [doc] as the new item [copyId], copied from [sourceId]. Its mutation
     * id is derived from the copy id, which marks it as a copy's own put ([isCopyPut]) after a restart too; its conflict
     * answer is settled as a copy job's put is, never copied again ([settleQueuedCopyPut]).
     */
    private fun queuedCopyPut(provenance: SealProvenance, copyId: String, sourceId: String, doc: ItemDoc, copyOf: Set<String>): Mutation {
        val m = putMutation(provenance, copyId, doc, 0, copyOf, mutationId = copyDerivedId("conflict copy|$copyId"))
        copyLocked { queuedCopySources[copyId] = sourceId }
        return m
    }

    /** Whether [m] is a conflict copy's own put, queued ([queuedCopyPut]) or a job's: its mutation id is derived from its item id. */
    private fun isCopyPut(m: Mutation): Boolean =
        m.op == "put" && (m.mutationId == copyDerivedId("conflict copy|${m.itemId}") || m.mutationId == copyDerivedId("conflict|${m.itemId}"))

    /**
     * The queued put [m] of a copy without files answered conflict ([r]): what it went over is compared with the copy as
     * put, as for a copy job's put ([settleCopyConflict]), and nothing is copied from it. The item it was copied from is
     * known in the session that made it; after a restart the live-value check finds no item, and a differing value is kept.
     * False where a read gets a fault or no answer: the row stays queued, and its put sent again is answered again.
     */
    private suspend fun settleQueuedCopyPut(m: Mutation, r: io.silencelen.andvari.core.model.MutationResult): Boolean {
        val up = m.item ?: return true
        val row = WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)
        val asPut = copyOpenedOrNull(row) ?: return true
        val source = copyLocked { queuedCopySources[m.itemId] } ?: ""
        val job = ConflictCopyFiles.Job(m.itemId, source, m.vaultId, row.toSync(), asPut.name, emptyList())
        if (!settleCopyConflict(job, asPut, ConflictCopyPutAnswer(r.status, r.reason, r.newItemRev, r.serverItem, m))) return false
        copyLocked { queuedCopySources.remove(m.itemId) }
        return true
    }

    /** PDD-1: a server-returned displaced value, the winner's rev, and the vault the losing put was pushed to. */
    private class Displaced(val losing: WireItem, val winnerRev: Long, val pushedVaultId: String)

    /** UUIDv4-shaped id derived from sha256("conflict|itemId|rev") — stable across retries.
     *  Delegates to the vector-pinned shared derivation (spec/test-vectors/conflictcopy.json). */
    private fun deterministicCopyId(itemId: String, rev: Long): String =
        ConflictCopy.id(account.cryptoProvider(), itemId, rev)

    /**
     * A put sealed through [sealFor] (INV-SEAL / INV-HOME / INV-WRITE-KEY): the vault IS the provenance's. A conflict copy
     * passes the files of the version it copies as [copyOf]: one that names any of them is refused
     * ([ConflictCopyGuardException]) before it is sealed. [above]: as [sealFor] takes it. [mutationId]: the change id it
     * goes under; a new one where none is given.
     */
    private fun putMutation(
        provenance: SealProvenance,
        itemId: String,
        doc: ItemDoc,
        baseItemRev: Long,
        copyOf: Set<String> = emptySet(),
        above: Long? = null,
        mutationId: String? = null,
    ): Mutation {
        if (doc.attachments.any { it.id in copyOf }) throw ConflictCopyGuardException(itemId)
        return Mutation(
            mutationId = mutationId ?: account.newItemId(),
            op = "put",
            itemId = itemId,
            vaultId = provenance.vaultId,
            baseItemRev = baseItemRev,
            item = sealFor(provenance, itemId, doc, above),
        )
    }

    // ---- conflict copies of documents with files (spec 03 §5, §9) ----

    /*
     * A conflict copy of a version with files goes by a job ([ConflictCopyFiles.Job]) run by the one shared helper
     * ([ConflictCopyFiles.run]) through this engine's io ([copyIo]): each file goes up again under an id and a key of the
     * copy's own before the copy is put, and the copy never names a file of its source. The job is kept at rest from the
     * moment it is made, sealed whole with the account's local seal ([Account.sealLocalRecord]) with its owner named beside
     * the seal and in its header; so are the copy's upload-ready bodies, before anything goes up, so every retry sends the
     * same bytes under the same ids. Until the copy is on the server the job waits and the conflict mark stays.
     */
    private val copyLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val copyJobs = LinkedHashMap<String, ConflictCopyFiles.Job>()
    private val copyJobsAtRest = HashSet<String>()

    /**
     * The copy ids given up in this session ([giveUpCopyJob]) on the push and flagged roads, and those of a held-newer copy
     * whose held version is not known. A held-newer copy whose held version is known is marked in the cache instead, bound
     * to that version ([VaultCache.heldCopyGivenUp]).
     */
    private val copiesGivenUp = HashSet<String>()
    private val copyNoticeList = ArrayList<ItemNotice>()
    private val copyWaitReasons = HashMap<String, String>()

    /**
     * Copy ids whose copy landed in this session (a flagged row's possibly under a fresh id) while the row may still be
     * marked: the pull's pass clears that mark and copies nothing again.
     */
    private val landedCopies = HashSet<String>()

    /** [job]'s copy landed: its row's mark is cleared by the pull's pass, and nothing is copied again. */
    private fun noteCopyLanded(job: ConflictCopyFiles.Job) {
        copyLocked { landedCopies.add(job.copyId) }
    }

    /**
     * [job]'s copy is on the server by this device's own answer to its put (as put: [doc]): its job, record and bodies end
     * together, and a held-newer copy's landing is recorded in the same transaction, whole or without some of its files,
     * bound to the held version the job kept.
     */
    private fun copyPutLanded(job: ConflictCopyFiles.Job, doc: ItemDoc) {
        cache.atomically {
            if (job.road == ConflictCopyFiles.Road.HELD_NEWER) {
                val state = if (doc.attachments.size < job.files.size) VaultCache.COPY_LANDED_LEFT_OUT else VaultCache.COPY_LANDED
                cache.setHeldCopyLanding(job.copyId, job.itemId, heldVersionOf(job.row.toWire()), state)
            }
            endCopyJob(job.copyId)
        }
        noteCopyLanded(job)
    }
    private val copyUnknownAnswers = HashMap<String, Int>()

    /** Copies refused by an answer that can mean the vault was lost, each with the pull count at the refusal ([runCopyJob]). */
    private val copyGrantRefusals = HashMap<String, Long>()
    private var copyJobsLoaded = false
    private var copyRunning = false

    /**
     * A put the server took in a drain ([flushQueue]): the revision it stored the put at, and the put as sent. Core applies
     * nothing at once, so until the pull after that drain the cache still holds the value from before the put.
     */
    private class TakenPut(val rev: Long, val sent: Mutation)

    /** The puts the server took in the drain going now, by item id; null between drains. A drain run inside it adds to it. */
    private var drainTaken: MutableMap<String, TakenPut>? = null

    /** The puts the server took in the drain whose copy run is going ([runCopyJobs]), by item id; empty outside such a run. */
    private var copyRunTaken: Map<String, TakenPut> = emptyMap()
    private var copyPass: String = ""

    /** The spacing of the held-newer copies' runs in this engine ([ConflictCopyFiles.HeldRuns]). */
    private val heldRuns = ConflictCopyFiles.HeldRuns()
    private val copyJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private fun <T> copyLocked(block: () -> T): T = kotlinx.atomicfu.locks.synchronized(copyLock, block)

    private fun copyJob(copyId: String): ConflictCopyFiles.Job? = copyLocked { copyJobs[copyId] }

    private fun copyGivenUp(copyId: String): Boolean = copyLocked { copyId in copiesGivenUp }

    /**
     * Whether the copy under [copyId] of the version sealed as [blob] was given up, as the push and flagged roads read it
     * for the version they would put: in this session ([copyGivenUp]), or as the copy of a held version bound to that very
     * version ([VaultCache.heldCopyGivenUpFor]), kept across a restart. Such a copy is not made again under that id; the
     * item's mark is only cleared. A kept mark bound to another version stops nothing here, and where the version is not
     * known ([blob] null) no kept mark does: the copy is made, a duplicate at worst.
     */
    private fun copyGivenUpUnder(copyId: String, blob: String?): Boolean =
        copyGivenUp(copyId) || (blob != null && cache.heldCopyGivenUpFor(copyId, ConflictCopyFiles.heldVersion(account.cryptoProvider(), blob)))

    /**
     * Whether a copy under [copyId] was given up, of whatever version: in this session ([copyGivenUp]), or kept
     * ([VaultCache.heldCopyGivenUp]). Read only where a held-newer copy chooses its id ([heldJobId]): such a mark is
     * something else under that id, so the copy takes a fresh one.
     */
    private fun copyGivenUpAnyUnder(copyId: String): Boolean = copyGivenUp(copyId) || cache.heldCopyGivenUp(copyId) != null

    private fun idsOf(doc: ItemDoc): Set<String> = doc.attachments.mapTo(HashSet()) { it.id }

    private fun WireItem.toSync() = SyncItem(itemId, vaultId, rev, createdAt, updatedAt, deleted, conflict, formatVersion, attachmentIds, blob)

    private fun SyncItem.toWire() = WireItem(itemId, vaultId, rev, createdAt, updatedAt, deleted, conflict, formatVersion, attachmentIds, blob)

    /** The notices about conflict copies of documents with files: the kinds and fields ItemEngine raises, worded alike. */
    fun conflictCopyNotices(): List<ItemNotice> = copyLocked { copyNoticeList.toList() }

    fun dismissConflictCopyNotice(id: String) {
        copyLocked { copyNoticeList.removeAll { it.id == id } }
    }

    /** How many conflict copies of documents with files wait on this device for the server, each one change not sent. */
    fun conflictCopiesWaiting(): Int = copyLocked { copyJobs.size }

    /** Each waiting conflict copy's kept version, opened whole (the files it names are the source's until it is sent). */
    fun waitingConflictCopyDocs(): List<ItemDoc> =
        copyLocked { copyJobs.values.toList() }.mapNotNull { job -> runCatching { account.decryptItem(job.row.toWire()) }.getOrNull() }

    /**
     * The conflict copy [doc] put as the new item [copyId] in [vaultId], directly and never queued, sent once: a copy of a
     * version that names the files [copyOf], refused ([ConflictCopyGuardException]) before anything is sealed or sent when
     * it names one of them. Answers the server's word on the put; throws what the push throws. [changeId]: the change id
     * it goes under (derived from [copyId] where none is given); [baseItemRev]: the rev of the row it goes over (0: none).
     */
    suspend fun putConflictCopy(copyId: String, vaultId: String, doc: ItemDoc, copyOf: Set<String>, changeId: String? = null, baseItemRev: Long = 0): ConflictCopyPutAnswer? {
        // The copy's one mutation id, derived from the copy id as the item engine derives it, where no change id is given: a
        // run after a lost answer or a restart sends the same id, and the server answers a repeat from its journal, so
        // nothing is applied twice.
        val putId = changeId ?: Bytes.uuidV4FromBytes(account.cryptoProvider().sha256("conflict|$copyId".encodeToByteArray()))
        val m = putMutation(SealProvenance.Envelope(vaultId), copyId, doc, baseItemRev, copyOf, mutationId = putId)
        val r = api.push(PushRequest(listOf(m))).results.firstOrNull { it.mutationId == m.mutationId } ?: return null
        return ConflictCopyPutAnswer(r.status, r.reason, r.newItemRev, r.serverItem, m)
    }

    /**
     * The job for a copy of [row] (whose document is [doc]) as [copyId], come by [road]; kept at rest at once, with its
     * put's one change id on every road ([ConflictCopyFiles.Job.changeId]); a held-newer job's copy id is also kept beside
     * its source, under the source's key [sourceKey] (else the mark id of [row]) ([VaultCache.heldCopyId]), in the same
     * transaction, before its put leaves.
     */
    private fun makeCopyJob(copyId: String, row: WireItem, doc: ItemDoc, road: ConflictCopyFiles.Road, sourceKey: String? = null): ConflictCopyFiles.Job {
        val crypto = account.cryptoProvider()
        val heldNewer = road == ConflictCopyFiles.Road.HELD_NEWER
        // The flagged road's files take fresh ids: the derived ones are the pushing device's, whose copy may be on its way.
        val newId: (String) -> String =
            if (road == ConflictCopyFiles.Road.FLAGGED) { _ -> account.newItemId() } else { srcId -> Bytes.uuidV4FromBytes(crypto.sha256("conflict-file|$copyId|$srcId".encodeToByteArray())) }
        val made = ConflictCopyFiles.makeJob(
            copyId, row.toSync(), doc, "${doc.name} (conflict ${isoDate(row.updatedAt)})",
            newId,
            { crypto.randomBytes(32) },
            road,
            changeId = ConflictCopyFiles.changeIdFor(crypto, copyId),
        )
        var added = false
        val job = copyLocked { copyJobs.getOrPut(copyId) { added = true; made } }
        if (added) {
            cache.atomically {
                if (heldNewer) cache.setHeldCopyId(sourceKey ?: markIdOf(row), job.row.rev, job.copyId)
                keepCopyJob(job)
            }
        }
        return job
    }

    private fun copyOwner(): String? = account.userId.takeIf { it.isNotEmpty() }

    /** [job] sealed whole for this account, its header naming the whole record key (kind, owner, copy), kept at rest. */
    private fun keepCopyJob(job: ConflictCopyFiles.Job) {
        val owner = copyOwner() ?: return
        val sealed = sealedCopyJob(owner, job)
        cache.atomically {
            cache.setClientState("$COPY_JOB_PREFIX${job.copyId}@$owner", sealed)
            cache.setClientState("$COPY_ROAD_PREFIX${job.copyId}@$owner", if (job.road == ConflictCopyFiles.Road.HELD_NEWER) ConflictCopyFiles.Road.HELD_NEWER.wire else null)
        }
        if (cache.durable) copyLocked { copyJobsAtRest.add(job.copyId) }
    }

    /** [job]'s record for [owner], sealed whole as [keepCopyJob] keeps it. */
    private fun sealedCopyJob(owner: String, job: ConflictCopyFiles.Job): String {
        val plain = "$COPY_JOB_KIND|$owner|${job.copyId}|".encodeToByteArray() +
            copyJson.encodeToString(ConflictCopyFiles.Job.serializer(), job).encodeToByteArray()
        val sealed = try {
            account.sealLocalRecord(LOCAL_SYNC_CONFLICT_COPY, plain)
        } finally {
            plain.fill(0)
        }
        return Bytes.toB64(sealed)
    }

    /**
     * [job], moved to its fresh ids, kept at rest in one transaction with [bodies] (sealed as [keepCopyBodies] seals them)
     * and with the kept bodies of the [dropped] file ids removed: the job record and its bodies never name two sets of
     * file ids at once.
     */
    private fun keepFreshCopyJob(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>, dropped: List<String>) {
        val owner = copyOwner() ?: return
        val record = sealedCopyJob(owner, job)
        val records = bodies.map { (newId, body) ->
            newId to Bytes.toB64(account.sealLocalRecord(LOCAL_SYNC_CONFLICT_COPY, "$COPY_BODY_KIND|$owner|${job.copyId}|$newId|".encodeToByteArray() + body))
        }
        cache.atomically {
            cache.setClientState("$COPY_JOB_PREFIX${job.copyId}@$owner", record)
            for ((newId, sealed) in records) cache.setClientState("$COPY_BODY_PREFIX${job.copyId}.$newId@$owner", sealed)
            for (old in dropped) cache.setClientState("$COPY_BODY_PREFIX${job.copyId}.$old@$owner", null)
        }
        if (cache.durable) copyLocked { copyJobsAtRest.add(job.copyId) }
    }

    /** The first [n] `|`-ended fields of a kept record's header, and where the rest begins; null where it holds fewer. */
    private fun copyHeader(plain: ByteArray, n: Int): Pair<List<String>, Int>? {
        val fields = ArrayList<String>(n)
        var start = 0
        while (fields.size < n) {
            var end = start
            while (end < plain.size && plain[end] != '|'.code.toByte()) end++
            if (end >= plain.size) return null
            fields += plain.decodeToString(start, end)
            start = end + 1
        }
        return fields to start
    }

    /**
     * Every job kept at rest for this account taken into memory. A record of another account, or one that names no owner,
     * is left as it is. One of this account that does not open, or whose header names this owner with another kind or
     * copy, is given up as unreadable; one whose header names another owner is left as it is.
     */
    private fun loadCopyJobs() {
        val owner = copyOwner() ?: return
        for ((key, text) in cache.clientStates(COPY_JOB_PREFIX)) {
            val rest = key.removePrefix(COPY_JOB_PREFIX)
            if (rest.substringAfter('@', "") != owner) continue
            val copyId = rest.substringBefore('@')
            if (copyJob(copyId) != null) continue
            val plain = runCatching { Bytes.fromB64(text) }.getOrNull()?.let { account.openLocalRecord(LOCAL_SYNC_CONFLICT_COPY, it) }
            if (plain == null) {
                // Only here is the road kept in the clear beside the record read: a held-newer record that does not open is
                // given up as one, with its held version, its item not known.
                val heldNewer = cache.clientState("$COPY_ROAD_PREFIX$copyId@$owner") == ConflictCopyFiles.Road.HELD_NEWER.wire
                giveUpCopyJob(copyId, null, ItemNotice.GIVEN_UP_UNREADABLE, heldNewer = heldNewer)
                continue
            }
            val header = copyHeader(plain, 3)
            if (header != null && header.first[1] != owner) {
                plain.fill(0)
                continue
            }
            if (header == null || header.first != listOf(COPY_JOB_KIND, owner, copyId)) {
                plain.fill(0)
                giveUpCopyJob(copyId, null, ItemNotice.GIVEN_UP_UNREADABLE)
                continue
            }
            val job = try {
                runCatching { copyJson.decodeFromString(ConflictCopyFiles.Job.serializer(), plain.decodeToString(header.second, plain.size)) }.getOrNull()
            } finally {
                plain.fill(0)
            } ?: continue
            if (job.copyId != copyId) {
                giveUpCopyJob(copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
                continue
            }
            if (job.row.itemId != job.itemId || job.row.vaultId != job.vaultId) continue
            copyLocked {
                copyJobs.getOrPut(copyId) { job }
                if (cache.durable) copyJobsAtRest.add(copyId)
            }
        }
        copyJobsLoaded = true
    }

    /** A kept body whose header names this account and another kind, copy or file: its copy is given up as unreadable. */
    private class MisfiledCopyBody : Exception()

    /** A refusal of the copy's put or uploads that can never pass: the copy is given up. */
    private class CopyRefusedForGood : Exception()

    /** A refusal of the copy's put or uploads that can mean the vault was lost: given up in a run after a later pull. */
    private class CopyRefusedGrant : Exception()

    /** The upload-ready bodies of [job]'s files kept for this account, by the copy's file id; another owner's are never read. */
    private fun keptCopyBodies(job: ConflictCopyFiles.Job): Map<String, ByteArray> {
        val owner = copyOwner() ?: return emptyMap()
        val out = LinkedHashMap<String, ByteArray>()
        for (f in job.files) {
            val record = cache.clientState("$COPY_BODY_PREFIX${job.copyId}.${f.newId}@$owner")?.let { runCatching { Bytes.fromB64(it) }.getOrNull() } ?: continue
            val plain = account.openLocalRecord(LOCAL_SYNC_CONFLICT_COPY, record) ?: continue
            val header = copyHeader(plain, 4)
            when {
                header != null && header.first[1] != owner -> {}
                header != null && header.first == listOf(COPY_BODY_KIND, owner, job.copyId, f.newId) -> out[f.newId] = plain.copyOfRange(header.second, plain.size)
                // A held-newer copy is given up only when nothing can save it: such a body is absent there, never used,
                // and made again from its source in its place.
                job.road == ConflictCopyFiles.Road.HELD_NEWER -> {}
                else -> {
                    plain.fill(0)
                    for (b in out.values) b.fill(0)
                    throw MisfiledCopyBody()
                }
            }
            plain.fill(0)
        }
        return out
    }

    /** [bodies] (upload-ready, by the copy's file id) sealed for this account and kept beside any kept, in one transaction. */
    private fun keepCopyBodies(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>) {
        val owner = copyOwner() ?: return
        val records = bodies.map { (newId, body) ->
            newId to Bytes.toB64(account.sealLocalRecord(LOCAL_SYNC_CONFLICT_COPY, "$COPY_BODY_KIND|$owner|${job.copyId}|$newId|".encodeToByteArray() + body))
        }
        cache.atomically { for ((newId, record) in records) cache.setClientState("$COPY_BODY_PREFIX${job.copyId}.$newId@$owner", record) }
    }

    /**
     * This account's record of [copyId], what is kept beside it and its kept bodies out of the cache, in one transaction;
     * another account's stay.
     */
    private fun dropCopyRecords(copyId: String) {
        val owner = copyOwner() ?: return
        cache.atomically {
            cache.setClientState("$COPY_JOB_PREFIX$copyId@$owner", null)
            cache.setClientState("$COPY_ROAD_PREFIX$copyId@$owner", null)
            for ((key, _) in cache.clientStates("$COPY_BODY_PREFIX$copyId.")) if (key.substringAfter('@', "") == owner) cache.setClientState(key, null)
        }
    }

    /** The copy [copyId] is on the server: its job, record and bodies end together. */
    private fun endCopyJob(copyId: String) {
        dropCopyRecords(copyId)
        copyLocked {
            copyJobs.remove(copyId)
            copyJobsAtRest.remove(copyId)
            copyWaitReasons.remove(copyId)
            copyUnknownAnswers.remove(copyId)
            copyGrantRefusals.remove(copyId)
        }
    }

    /**
     * The copy [copyId] given up for [reason]: retrying stops, its job and records go, and the notice is raised once per
     * copy. A held-newer copy ([heldNewer]: its job's road, or else what is kept in the clear beside its record) also drops
     * the held version it is made from ([dropHeldSource]) in the same transaction, so nothing can make the copy again; [of]
     * is that version where no job was made for it, which names its vault and item. A held-newer copy's given-up mark is
     * kept in the cache, bound to each held version it is for (the job's, [of], and each source dropped), under the copy's
     * id and under the id the item and the flagged rev give ([VaultCache.heldCopyGivenUp]), so it holds across a restart
     * and counts for that version only, on every road: the push and flagged roads still copy another version under that
     * id ([copyGivenUpUnder]), the flagged content included, a duplicate at worst. Its notice is raised once per copy and
     * version.
     */
    private fun giveUpCopyJob(
        copyId: String,
        job: ConflictCopyFiles.Job?,
        reason: String,
        heldNewer: Boolean = job?.road == ConflictCopyFiles.Road.HELD_NEWER,
        of: WireItem? = null,
    ) {
        var bound = false
        var markedNow = false
        cache.atomically {
            if (heldNewer) {
                // Read before the job leaves memory, so its own id is still known for its source.
                val given = job?.row?.toWire() ?: of
                val versions = (listOfNotNull(given) + dropHeldSource(copyId, job?.itemId ?: of?.itemId, given?.let { heldVersionOf(it) })).distinctBy { it.itemId to heldVersionOf(it) }
                bound = versions.isNotEmpty()
                for (v in versions) {
                    val version = heldVersionOf(v)
                    for (id in linkedSetOf(copyId, deterministicCopyId(v.itemId, v.rev))) {
                        if (cache.heldCopyGivenUpFor(id, version)) continue
                        cache.setHeldCopyGivenUp(id, v.itemId, version)
                        if (id == copyId) markedNow = true
                    }
                }
            }
            endCopyJob(copyId)
        }
        // The flagged road's copy says nothing in any state: every line belongs to the pushing device's copy.
        if (!(if (bound) markedNow else copyLocked { copiesGivenUp.add(copyId) }) || job?.road == ConflictCopyFiles.Road.FLAGGED) return
        val vaultOf = job?.vaultId ?: of?.vaultId
        val itemName = (job?.itemId ?: of?.itemId)?.let { id -> runCatching { cache.getItem(id)?.doc?.name }.getOrNull() }
        val notice = ItemNotice(
            account.newItemId(), vaultOf ?: "", vaultOf?.let { copyVaultName(it) } ?: "", ItemNotice.CONFLICT_COPY_GIVEN_UP,
            reason = reason, itemName = itemName, road = job?.road?.wire ?: if (heldNewer) ConflictCopyFiles.Road.HELD_NEWER.wire else null, copyId = copyId,
        )
        copyLocked { if (bound || copyNoticeList.none { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && it.copyId == copyId }) copyNoticeList.add(notice) }
    }

    /** Whether [vaultId] is no longer this account's: no key for it is held and the cache lists it no more. */
    private fun vaultGone(vaultId: String): Boolean = !account.hasVault(vaultId) && cache.vaults().none { it.vaultId == vaultId }

    /**
     * Whether [job]'s vault leaves nothing that can save its copy now, as the last pull shows it: reader-only for this
     * account, or no longer its own. Then the copy is given up ([giveUpCopyJob]).
     */
    private fun givenUpForVault(job: ConflictCopyFiles.Job): Boolean {
        if (account.roleFor(job.vaultId) == "reader") {
            giveUpCopyJob(job.copyId, job, ItemNotice.GIVEN_UP_READER)
            return true
        }
        if (vaultGone(job.vaultId)) {
            giveUpCopyJob(job.copyId, job, ItemNotice.GIVEN_UP_GONE)
            return true
        }
        return false
    }

    /** [row], a version kept for a conflict copy, opened whole, or why not ([ConflictCopyFiles.Opened]). */
    private fun openKeptCopy(row: WireItem): ConflictCopyFiles.Opened = try {
        ConflictCopyFiles.Opened.Doc(account.decryptItem(row))
    } catch (e: KeysGoneException) {
        throw e
    } catch (e: Exception) {
        // The key for its vault is held and the version does not open under it: nothing can be sent. No key held, or a
        // format newer than this build: it waits.
        if (!account.hasVault(row.vaultId) || row.formatVersion > io.silencelen.andvari.core.client.items.ItemCodec.ITEM_FORMAT_VERSION) ConflictCopyFiles.Opened.Waits else ConflictCopyFiles.Opened.Unreadable
    }

    private fun copyVaultName(vaultId: String): String =
        runCatching { cache.vaults().find { it.vaultId == vaultId }?.let { account.decryptVaultName(vaultId, it.metaBlob) } }.getOrNull() ?: VAULT_NAME_FALLBACK

    /**
     * Runs every waiting job of the push and held-newer roads ([runCopyJob]) once; one that does not land waits for the
     * next drain. A flagged row's job never runs here: only the pull's own pass runs it, once the store holds the server's
     * rows ([materializeOutstandingConflicts]). [taken] holds the puts the server took in the drain that started this run,
     * for the live-value check of its copies ([liveValueOf]).
     */
    private suspend fun runCopyJobs(taken: Map<String, TakenPut>) {
        if (copyRunning) return
        copyRunning = true
        copyRunTaken = taken
        try {
            if (!copyJobsLoaded) loadCopyJobs()
            for (job in inKeptOrder(copyLocked { copyJobs.values.filter { it.road != ConflictCopyFiles.Road.FLAGGED } })) runCopyJob(job)
        } finally {
            copyRunTaken = emptyMap()
            copyRunning = false
            noteCopiesWaiting()
        }
    }

    /**
     * [jobs] with the held-newer ones in the kept order of their sources, read from each job's own kept version (the
     * flagged rev, then the held time, then the mark id), not in the order the jobs were made or read back from rest; every
     * other job keeps its place. Each copy's runs are spaced on their own, so one that waits never holds up another.
     */
    private fun inKeptOrder(jobs: List<ConflictCopyFiles.Job>): List<ConflictCopyFiles.Job> {
        val held = jobs.filter { it.road == ConflictCopyFiles.Road.HELD_NEWER }
        if (held.size < 2) return jobs
        val ordered = held.sortedWith(compareBy<ConflictCopyFiles.Job>({ it.row.rev }, { it.row.updatedAt }, { markIdOf(it.row.toWire()) })).iterator()
        return jobs.map { if (it.road == ConflictCopyFiles.Road.HELD_NEWER) ordered.next() else it }
    }

    /**
     * One conflict copy of a document with files, run by [ConflictCopyFiles.run] through [copyIo]. Answers whether the copy
     * is on the server. A vault now reader-only, or no longer held, gives the copy up; one whose key cannot seal now waits.
     * A version that does not open under the key held gives it up as unreadable; a refusal that can never pass gives it
     * up (the gone form where the vault is no longer held), except a held-newer copy's, which may be the only copy of its
     * version and waits. A refusal that can mean the vault was lost leaves a copy of another road waiting, not sent again,
     * until a pull that started after that refusal has shown the vault; the first run after that gives it up in the form
     * the vault then takes. Anything else waits, the job and its bodies kept. A held-newer copy's runs are spaced
     * ([ConflictCopyFiles.HeldRuns]): one that may not start yet waits, as it would after a failed run. A row this device
     * holds under the copy's id never ends a job by itself: a held-newer copy's job ends only on this device's own answer
     * to its put, and a flagged row's copy also where that row opens to the version it would copy.
     */
    private suspend fun runCopyJob(job: ConflictCopyFiles.Job): Boolean {
        if (copyJob(job.copyId) == null) {
            // Ended already: landed, or given up. A held-newer copy landed only where its landing for the version its job
            // kept is kept.
            return if (job.road == ConflictCopyFiles.Road.HELD_NEWER) cache.heldCopyLanding(job.copyId, heldVersionOf(job.row.toWire())) != null else !copyGivenUp(job.copyId)
        }
        // A job ends on the answer to its own put, sent again under the job's one change id ([putConflictCopy]); the
        // pushing device's put that never landed is applied over another device's copy. A flagged row's copy ends on a row
        // under its copy id only where that row opens to the version it would copy ([ConflictCopyFiles.run]).
        if (givenUpForVault(job)) return false
        // Said to wait meanwhile; the pull's own run of a flagged row never gives it up (the save that met the refusal
        // pulls at once, and would give it up unsaid).
        val refusedBefore = copyLocked { copyGrantRefusals[job.copyId] }
        if (refusedBefore != null) {
            if (freshestEndedPullStart > refusedBefore) {
                giveUpCopyJob(job.copyId, job, if (account.hasVault(job.vaultId)) ItemNotice.GIVEN_UP_REFUSED else ItemNotice.GIVEN_UP_GONE)
            }
            return false
        }
        if (!account.canSealUnder(job.vaultId)) return false
        // A held-newer copy waits on every refusal: its runs are spaced ([heldRuns]), and each that does not land counts.
        val spaced = job.road == ConflictCopyFiles.Road.HELD_NEWER
        if (spaced && !heldRuns.start(job.copyId, clock())) return false
        val landed = try {
            when (val result = ConflictCopyFiles.run(account.cryptoProvider(), job, copyIo, copyPass)) {
                ConflictCopyFiles.Result.Waits -> false
                ConflictCopyFiles.Result.Landed -> true
                // Another device's copy of the same version stands under the copy id: nothing sent, nothing said.
                ConflictCopyFiles.Result.Stands -> {
                    endCopyJob(job.copyId)
                    true
                }
                ConflictCopyFiles.Result.Unreadable -> {
                    giveUpCopyJob(job.copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
                    false
                }
                is ConflictCopyFiles.Result.LandedWithLeftOut -> {
                    val notice = ItemNotice(
                        account.newItemId(), job.vaultId, copyVaultName(job.vaultId), ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, result.count,
                        itemName = job.name, fileNames = result.names, unopenableNames = result.unopenable, road = job.road.wire,
                        copyId = job.copyId, sourceName = runCatching { cache.getItem(job.itemId)?.doc?.name }.getOrNull(),
                    )
                    copyLocked { copyNoticeList.add(notice) }
                    true
                }
            }
        } catch (e: MisfiledCopyBody) {
            giveUpCopyJob(job.copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
            false
        } catch (e: CopyRefusedForGood) {
            if (job.road != ConflictCopyFiles.Road.HELD_NEWER) {
                giveUpCopyJob(job.copyId, job, if (account.hasVault(job.vaultId)) ItemNotice.GIVEN_UP_REFUSED else ItemNotice.GIVEN_UP_GONE)
            }
            false
        } catch (e: CopyRefusedGrant) {
            // A held-newer copy is never given up for a refusal: it waits ([givenUpForVault] still gives it up once the
            // vault is no longer this account's).
            copyLocked {
                if (job.road != ConflictCopyFiles.Road.HELD_NEWER) copyGrantRefusals.getOrPut(job.copyId) { pullStartCounter }
                copyWaitReasons.remove(job.copyId)
            }
            false
        } catch (e: ItemChangedVaultsException) {
            wrongVault.note(job.vaultId)
            false
        } catch (e: VaultKeyNotVerifiedException) {
            wrongVault.note(job.vaultId)
            false
        } catch (e: Exception) {
            if (e is KeysGoneException || e is kotlin.coroutines.cancellation.CancellationException) throw e
            if (e is ApiException) copyLocked { copyWaitReasons[job.copyId] = e.code }
            false
        }
        // Landed or given up, its spacing goes with it; still waiting, one more failed run in a row.
        if (spaced) heldRuns.ended(job.copyId, landed || copyJob(job.copyId) == null)
        return landed
    }

    /** This engine's io for a conflict copy's run ([ConflictCopyFiles.run]). */
    private val copyIo = object : ConflictCopyFiles.Io {
        override suspend fun open(job: ConflictCopyFiles.Job): ConflictCopyFiles.Opened = openKeptCopy(job.row.toWire())

        override suspend fun keepJob(job: ConflictCopyFiles.Job) {
            val still = copyLocked {
                if (copyJobs.containsKey(job.copyId)) {
                    copyJobs[job.copyId] = job
                    true
                } else {
                    false
                }
            }
            if (still) keepCopyJob(job)
        }

        override suspend fun keptBodies(job: ConflictCopyFiles.Job): Map<String, ByteArray> = keptCopyBodies(job)

        override suspend fun rowUnderCopyId(job: ConflictCopyFiles.Job, asPut: ItemDoc): ConflictCopyFiles.RowUnder {
            // Every row held, whether or not it opens here.
            if (cache.envelopes().none { it.itemId == job.copyId }) return ConflictCopyFiles.RowUnder.NONE
            val theirs = cache.getItem(job.copyId)?.doc ?: return ConflictCopyFiles.RowUnder.OTHER
            return if (sameAsCopy(job, theirs, asPut)) ConflictCopyFiles.RowUnder.SAME else ConflictCopyFiles.RowUnder.OTHER
        }

        override fun freshId(): String = account.newItemId()

        override fun freshFileKey(): ByteArray = account.cryptoProvider().randomBytes(32)

        override suspend fun keepFreshId(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>, dropped: List<String>): Boolean {
            if (!copyLocked { copyJobs.containsKey(job.copyId) }) return false
            // At rest first, in one write: a write that throws leaves the job and its bodies as they were, and nothing is sent.
            keepFreshCopyJob(job, bodies, dropped)
            return copyLocked {
                if (copyJobs.containsKey(job.copyId)) {
                    copyJobs[job.copyId] = job
                    true
                } else {
                    false
                }
            }
        }

        override suspend fun keepBodies(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>) = keepCopyBodies(job, bodies)

        override suspend fun fetch(ref: AttachmentRef): ConflictCopyFiles.Fetch = try {
            ConflictCopyFiles.Fetch.Plain(downloadAttachment(ref))
        } catch (e: KeysGoneException) {
            throw e
        } catch (e: ApiException) {
            ConflictCopyFiles.Fetch.Refused(e.status, e.code)
        } catch (e: CryptoException) {
            // Downloaded and does not open: counted per sync, then left out (ConflictCopyFiles.run).
            ConflictCopyFiles.Fetch.Unopenable
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            ConflictCopyFiles.Fetch.Failed
        }

        override suspend fun upload(job: ConflictCopyFiles.Job, newId: String, body: ByteArray) {
            try {
                api.uploadAttachment(newId, job.putId, job.vaultId, body)
            } catch (e: ApiException) {
                if (refusedForGood(e)) throw CopyRefusedForGood()
                if (refusedForGrant(e)) throw CopyRefusedGrant()
                throw e
            }
        }

        override suspend fun put(job: ConflictCopyFiles.Job, doc: ItemDoc, sourceIds: Set<String>): Boolean {
            // Every try goes under the one change id the job keeps ([ConflictCopyFiles.putChangeId]), so a put whose answer
            // was lost is answered from the server's journal. A held-newer copy goes over a row of its id only where that
            // row holds the same version (another device's copy of it), from that row's rev, so they stay one row.
            val heldNewer = job.road == ConflictCopyFiles.Road.HELD_NEWER
            val changeId = ConflictCopyFiles.putChangeId(account.cryptoProvider(), job)
            val base = if (heldNewer) sameVersionHeld(job.copyId, job.vaultId, doc) ?: 0 else 0
            val answer = try {
                putConflictCopy(job.putId, job.vaultId, doc, sourceIds, changeId, base)
            } catch (e: ApiException) {
                if (refusedForGood(e)) throw CopyRefusedForGood()
                if (refusedForGrant(e)) throw CopyRefusedGrant()
                throw e
            } ?: return false
            return when (answer.status) {
                "applied" -> {
                    copyPutLanded(job, doc)
                    true
                }
                // The put went over a value already under the copy's id: settled by what that value is, before this job
                // ends ([settleCopyConflict]), on every road: a held-newer copy's put over another row that came under its id
                // after its job was made keeps that row once. A fault reading it waits.
                "conflict" -> {
                    if (!settleCopyConflict(job, doc, answer)) return false
                    copyPutLanded(job, doc)
                    true
                }
                "denied" -> throw CopyRefusedGrant()
                "rejected" -> {
                    val reason = answer.reason ?: "rejected"
                    val how = ConflictCopyFiles.rowRefusal(reason)
                    if (how == ConflictCopyFiles.Refusal.FOR_GOOD) throw CopyRefusedForGood()
                    if (how == ConflictCopyFiles.Refusal.GRANT) throw CopyRefusedGrant()
                    // An unknown file is uploaded once more by the next run; a second such answer can never pass.
                    if (reason == "unknown_attachment" && copyLocked { (copyUnknownAnswers[job.copyId] ?: 0).also { copyUnknownAnswers[job.copyId] = it + 1 } } >= 1) throw CopyRefusedForGood()
                    copyLocked { copyWaitReasons[job.copyId] = reason }
                    false
                }
                else -> false
            }
        }
    }

    /** What a copy put's conflict answer says the put went over: [row], or null where neither the answer nor the history holds it. */
    private class CopyWentOver(val row: WireItem?)

    /**
     * The value a put under [itemId] in [vaultId] went over: the answer's [served] item or, where the answer leaves it out
     * (a put sent again and answered from the server's journal included), the newest version below [putRev], the revision
     * the server stored the put at, in the item's history. Null where that read gets a fault or no answer.
     */
    private suspend fun copyWentOver(itemId: String, vaultId: String, served: WireItem?, putRev: Long): CopyWentOver? {
        if (served != null) return CopyWentOver(served)
        val versions = try {
            api.itemVersions(itemId)
        } catch (e: Exception) {
            if (e is KeysGoneException || e is kotlin.coroutines.cancellation.CancellationException) throw e
            return null
        }
        val v = versions.filter { it.rev < putRev && it.blob.isNotEmpty() }.maxByOrNull { it.rev } ?: return CopyWentOver(null)
        return CopyWentOver(WireItem(itemId, vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob))
    }

    /** [row] opened under the key held for its vault; null where no key is held or it does not open under it. */
    private fun copyOpenedOrNull(row: WireItem): ItemDoc? = try {
        account.decryptItem(row)
    } catch (e: KeysGoneException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * The put of [job]'s copy (as put: [asPut]) answered conflict ([answer]): it went over a value already under the copy's
     * id ([copyWentOver]), which may be a person's edit of a copy. An answer and a history that hold neither end the copy as
     * landed, with nothing kept or said; so does a deletion, as any put over one. A kept value's or a moved copy's own put
     * ends as landed, and nothing is kept or moved from it again ([settleOwnCopyPut]). A newer app's value (a format above
     * what this build reads) is put back as it is, and the copy's own value kept ([moveCopyOff]). A value that does not open
     * under the key held, that equals the copy as put ([sameAsCopy]), or that is the live value of the item the copy was
     * made from ([isLiveValueOfCopiedItem]) keeps nothing and says nothing. Any other value is kept once
     * ([keepCopyValue]), its record at rest before the copy's job ends. False when a read gets a fault or no answer: the
     * job waits, and its put sent again is answered again.
     */
    private suspend fun settleCopyConflict(job: ConflictCopyFiles.Job, asPut: ItemDoc, answer: ConflictCopyPutAnswer): Boolean {
        val putRev = answer.newItemRev ?: return true
        val displaced = (copyWentOver(job.putId, job.vaultId, answer.serverItem, putRev) ?: return false).row ?: return true
        if (displaced.itemId != job.putId || displaced.vaultId != job.vaultId || displaced.deleted) return true
        if (job.keep) {
            settleOwnCopyPut(job, displaced, asPut, putRev, asPut.name)
            return true
        }
        // The keep's id follows the copy-id rule: the id the copy was put under, and the revision of the put that went over
        // its value.
        val keepId = deterministicCopyId(job.putId, putRev)
        if (displaced.formatVersion > io.silencelen.andvari.core.client.items.ItemCodec.ITEM_FORMAT_VERSION) {
            return moveCopyOff(job, asPut, answer.sent, displaced, keepId, putRev)
        }
        val shown = copyOpenedOrNull(displaced) ?: return true
        if (sameAsCopy(job, shown, asPut) || isLiveValueOfCopiedItem(job, shown)) return true
        keepCopyValue(displaced, shown, keepId)
        return true
    }

    /**
     * A put that ends as landed whatever its conflict answer says it went over ([displaced]): a kept value's or a moved
     * copy's own put ([asPut] as put), or a newer app's value put back (null: it does not open here). Where [displaced]
     * opens here and differs from what was put, one notice says so ([noteCopySavedOver]) naming [name]; otherwise nothing
     * is said.
     */
    private suspend fun settleOwnCopyPut(job: ConflictCopyFiles.Job, displaced: WireItem, asPut: ItemDoc?, putRev: Long, name: String?) {
        if (displaced.deleted || displaced.formatVersion > io.silencelen.andvari.core.client.items.ItemCodec.ITEM_FORMAT_VERSION) return
        val shown = copyOpenedOrNull(displaced) ?: return
        if (asPut != null && sameAsCopy(job, shown, asPut)) return
        noteCopySavedOver(job.vaultId, displaced.itemId, putRev, name)
    }

    /**
     * [displaced], a newer app's value under the copy's id (it can be neither compared nor sealed again here), put back as
     * it is over the copy's put at [putRev], after the copy's own value (as [sent] put it: [asPut]) is kept under [keepId]
     * by a job of its own, at rest first. True once the put back is answered: it landed, went over yet another change (said
     * as [settleOwnCopyPut] says it, nothing more moved), or was refused (the newer value stays in the copy's history).
     * False where it gets no answer: the copy's job waits.
     */
    private suspend fun moveCopyOff(job: ConflictCopyFiles.Job, asPut: ItemDoc, sent: Mutation, displaced: WireItem, keepId: String, putRev: Long): Boolean {
        val blob = displaced.blob ?: return true
        val up = sent.item ?: return true
        keepCopyValue(WireItem(job.putId, job.vaultId, putRev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob), asPut, keepId)
        val back = Mutation(
            Bytes.uuidV4FromBytes(account.cryptoProvider().sha256("put back|${sent.mutationId}".encodeToByteArray())),
            "put", job.putId, job.vaultId, putRev,
            up.copy(formatVersion = displaced.formatVersion, attachmentIds = displaced.attachmentIds, blob = blob),
        )
        val pushed = try {
            api.push(PushRequest(listOf(back)))
        } catch (e: ApiException) {
            if (e.status in 400..499) return true
            throw e
        }
        val a = pushed.results.firstOrNull { it.mutationId == back.mutationId } ?: return false
        if (a.status != "conflict") return true
        val backRev = a.newItemRev ?: return true
        val over = (copyWentOver(job.putId, job.vaultId, a.serverItem, backRev) ?: return false).row ?: return true
        settleOwnCopyPut(job, over, null, backRev, null)
        return true
    }

    /** [doc] as two values are compared: its name apart from a conflict mark at its end, and no log head. */
    private fun copyComparable(doc: ItemDoc): ItemDoc =
        io.silencelen.andvari.core.client.items.ItemCodec.stamped(doc, null).let { it.copy(name = ConflictCopyFiles.nameApartFromMark(it.name)) }

    /**
     * Whether [theirs], a value a copy's put went over, is the live value of the item the copy was made from ([liveValueOf]),
     * apart from the conflict mark at the end of either name and the vault's log head: another device's copy of the value
     * the person still has. Where [theirs] has no file, its text alone is compared: such a copy may have left its files out.
     */
    private fun isLiveValueOfCopiedItem(job: ConflictCopyFiles.Job, theirs: ItemDoc): Boolean {
        val live = liveValueOf(job.itemId, job.vaultId) ?: return false
        val a = copyComparable(theirs)
        val b = copyComparable(live)
        return a == b || (theirs.attachments.isEmpty() && a == b.copy(attachments = emptyList()))
    }

    /**
     * The value of [itemId] in [vaultId] as this device holds it: the newer, by revision, of the cached row and the put of
     * that item the server took in the drain whose copy run is going ([copyRunTaken]). A copy run in the drain that sent the
     * item's own put would otherwise find the value from before that put, as the cache holds it until the pull. Null where
     * neither is held; the cached row where the taken put does not open here.
     */
    private fun liveValueOf(itemId: String, vaultId: String): ItemDoc? {
        val cached = cache.getItem(itemId)?.takeIf { it.vaultId == vaultId }
        val taken = copyRunTaken[itemId]?.takeIf { it.sent.vaultId == vaultId && (cached == null || it.rev > cached.rev) } ?: return cached?.doc
        val up = taken.sent.item ?: return cached?.doc
        return copyOpenedOrNull(WireItem(itemId, vaultId, taken.rev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) ?: cached?.doc
    }

    /**
     * Whether [theirs], a value a copy's put went over, equals the copy as put ([ours]): the names apart from the conflict
     * mark only where both end in one, every other field alike but the vault's log head, and the files alike by name and
     * size and, where their ids differ, by content (the displaced file read and opened, against the copy's body kept for
     * that file). The ids and keys of the files are left out. A file that cannot be read or opened, or whose body is not
     * kept, is a difference.
     */
    private suspend fun sameAsCopy(job: ConflictCopyFiles.Job, theirs: ItemDoc, ours: ItemDoc): Boolean {
        val names = if (ConflictCopyFiles.isCopyName(theirs.name) && ConflictCopyFiles.isCopyName(ours.name)) {
            ConflictCopyFiles.nameApartFromMark(theirs.name) == ConflictCopyFiles.nameApartFromMark(ours.name)
        } else {
            theirs.name == ours.name
        }
        val codec = io.silencelen.andvari.core.client.items.ItemCodec
        if (!names || codec.stamped(theirs, null).copy(name = "", attachments = emptyList()) != codec.stamped(ours, null).copy(name = "", attachments = emptyList())) return false
        if (theirs.attachments.size != ours.attachments.size) return false
        val order = compareBy<AttachmentRef>({ it.name }, { it.size })
        val a = theirs.attachments.sortedWith(order)
        val b = ours.attachments.sortedWith(order)
        if (a.indices.any { a[it].name != b[it].name || a[it].size != b[it].size }) return false
        if (a.indices.all { a[it].id == b[it].id }) return true
        val kept = try {
            keptCopyBodies(job)
        } catch (e: MisfiledCopyBody) {
            return false
        }
        try {
            for (i in a.indices) {
                if (a[i].id == b[i].id) continue
                val body = kept[b[i].id] ?: return false
                if (!sameCopyFileContent(a[i], b[i], body)) return false
            }
            return true
        } finally {
            for (body in kept.values) body.fill(0)
        }
    }

    /** Whether the file [theirs], read and opened, holds what the copy's kept upload-ready [body] of [ours] opens to. */
    private suspend fun sameCopyFileContent(theirs: AttachmentRef, ours: AttachmentRef, body: ByteArray): Boolean {
        val key = io.silencelen.andvari.core.client.items.ItemCodec.fileKeyOf(ours) ?: return false
        if (body.size < Attachments.HEADER_BYTES) return false
        val mine = try {
            Attachments.decrypt(account.cryptoProvider(), key, body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
        } catch (e: KeysGoneException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        val other = try {
            downloadAttachment(theirs)
        } catch (e: Exception) {
            mine.fill(0)
            if (e is KeysGoneException || e is kotlin.coroutines.cancellation.CancellationException) throw e
            return false
        }
        return try {
            mine.contentEquals(other)
        } finally {
            mine.fill(0)
            other.fill(0)
        }
    }

    /** Ids of the values kept from a copy's conflict answer in this session ([keepCopyValue]): never copied again. */
    private val keptCopyIds = HashSet<String>()

    private fun keptCopyValue(itemId: String): Boolean = copyLocked { itemId in keptCopyIds }

    /**
     * [doc] ([row] opened, under the copy's id) kept once as an item of its own under [keepId], its name as it is, and its
     * files sealed again under ids and keys of its own by a job of its own, kept at rest at once and run as every copy's job
     * is ([runCopyJob]). The keep id is derived from the copy and the revision the server stored the copy's put at, so an
     * answer from the server's journal (a run after a restart) makes the same item. The job is a keep
     * ([ConflictCopyFiles.Job.keep]): its own put answered conflict ends as landed.
     */
    private fun keepCopyValue(row: WireItem, doc: ItemDoc, keepId: String) {
        copyLocked { keptCopyIds.add(keepId) }
        if (cache.getItem(keepId) != null || copyJob(keepId) != null || copyGivenUp(keepId)) return
        val crypto = account.cryptoProvider()
        val made = ConflictCopyFiles.makeJob(
            keepId, row.toSync(), doc, doc.name, { _ -> account.newItemId() }, { crypto.randomBytes(32) }, ConflictCopyFiles.Road.PUSH, keep = true,
            changeId = ConflictCopyFiles.changeIdFor(crypto, keepId),
        )
        var added = false
        val keep = copyLocked { copyJobs.getOrPut(keepId) { added = true; made } }
        if (added) keepCopyJob(keep)
    }

    /** The puts already said to have gone over a change made elsewhere ([noteCopySavedOver]), by item and revision. */
    private val copySavedOverSaid = HashSet<String>()

    /**
     * A put under [itemId] stored at [putRev] went over a change made elsewhere that differs from it: said once per put,
     * in one notice per vault that counts them ([ItemNotice.CONFLICT_COPY_SAVED_OVER]), naming the item as saved ([name])
     * where it is the vault's only one. A vault whose name cannot be read is left out of the line.
     */
    private fun noteCopySavedOver(vaultId: String, itemId: String, putRev: Long, name: String?) {
        if (!copyLocked { copySavedOverSaid.add("$itemId|$putRev") }) return
        val vaultName = runCatching { cache.vaults().find { it.vaultId == vaultId }?.let { account.decryptVaultName(vaultId, it.metaBlob) } }.getOrNull() ?: ""
        copyLocked {
            val prior = copyNoticeList.firstOrNull { it.vaultId == vaultId && it.kind == ItemNotice.CONFLICT_COPY_SAVED_OVER }
            if (prior != null) copyNoticeList.remove(prior)
            val count = (prior?.count ?: 0) + 1
            copyNoticeList.add(ItemNotice(account.newItemId(), vaultId, vaultName, ItemNotice.CONFLICT_COPY_SAVED_OVER, count, itemName = if (count == 1) name else null))
        }
    }

    /**
     * The notice that conflict copies wait on this device ([ItemNotice.CONFLICT_COPY_WAITS]) made true again: one per vault,
     * road and where the copies wait (kept at rest, or in memory only), counting them, naming the item where one waits; its
     * [ItemNotice.reason] is `quota_exceeded` while that was the last refusal of one of them.
     */
    private fun noteCopiesWaiting() {
        // A held-newer copy waits where the held version it is made from waits: in the cache, kept across a restart by a
        // durable one even where its job record could not be sealed.
        val groups = copyLocked {
            copyJobs.values.filter { it.road != ConflictCopyFiles.Road.FLAGGED }.groupBy {
                val memoryOnly = if (it.road == ConflictCopyFiles.Road.HELD_NEWER) !cache.durable else it.copyId !in copyJobsAtRest
                Triple(it.vaultId, it.road.wire, memoryOnly)
            }
        }
        val wanted = groups.map { (at, jobs) ->
            val name = if (jobs.size == 1) runCatching { cache.getItem(jobs.single().itemId)?.doc?.name }.getOrNull() else null
            val full = copyLocked { jobs.any { copyWaitReasons[it.copyId] == "quota_exceeded" } }
            ItemNotice(
                account.newItemId(), at.first, copyVaultName(at.first), ItemNotice.CONFLICT_COPY_WAITS, count = jobs.size,
                reason = if (full) "quota_exceeded" else null, itemName = name, road = at.second, memoryOnly = at.third,
                spaceYours = full && (at.first == account.personalVaultId || account.roleFor(at.first) == "owner"),
            )
        }
        copyLocked {
            val kept = copyNoticeList.filter { p -> p.kind == ItemNotice.CONFLICT_COPY_WAITS && wanted.any { it.copy(id = p.id, vaultName = p.vaultName) == p } }
            copyNoticeList.removeAll { it.kind == ItemNotice.CONFLICT_COPY_WAITS && it !in kept }
            for (w in wanted) if (kept.none { it.vaultId == w.vaultId && it.road == w.road && it.memoryOnly == w.memoryOnly }) copyNoticeList.add(w)
        }
    }

    fun deleteMutation(itemId: String, vaultId: String, baseItemRev: Long): Mutation =
        Mutation(account.newItemId(), "delete", itemId, vaultId, baseItemRev, null)

    // ---- a seal over a flagged row goes above the item's archived versions (spec 02 section 3) ----

    /**
     * The row a put of [itemId] into [vaultId] from [baseItemRev] is made over, when that row carries the conflict flag:
     * the live row this device holds, or the live row it keeps deleted ([VaultCache.itemKeptDeleted]), at that rev. Null
     * when the base row is not flagged (or is not that row).
     */
    private fun flaggedBase(itemId: String, vaultId: String, baseItemRev: Long): WireItem? {
        val row = cache.envelope(itemId)?.takeIf { !it.deleted } ?: cache.itemKeptDeleted(itemId)
        return row?.takeIf { it.conflict && it.vaultId == vaultId && it.rev == baseItemRev && it.blob != null }
    }

    /**
     * The highest counter among [itemId]'s archived versions that open under [vaultId]'s key, over every version the
     * server serves for the item (its versions route serves them all in one answer): what a seal over a flagged row, and a
     * restore through the server's trash route, go above. A version that does not open does not count (a server can
     * serve genuine versions again, never raise them); none served, or none that opens, answers 0, so the seal is what it
     * is without them. Used for a seal only, never for the mark. A read that fails throws ([IOException] with no answer,
     * [ApiException] for the server's refusal): the seal waits for a later read. An answer that does not decode is no
     * answer, as the item engine reads it: an [IOException] too, so only the seal that read it waits.
     */
    private suspend fun archivedTop(itemId: String, vaultId: String): Long {
        val versions = try {
            api.itemVersions(itemId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw IOException("the item's versions did not decode", e)
        }
        return versions.maxOfOrNull { v ->
            val row = WireItem(itemId, vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob)
            runCatching { account.decryptItemCounted(row).second }.getOrNull() ?: 0L
        } ?: 0L
    }

    /**
     * The items whose put over a flagged row could not be sealed above the archived versions at the last drain, because
     * the versions could not be read, with that read's failure: the put waits in the queue, kept and shown as an offline
     * put is, and is not sent by the drain ([nextBatch]); a later drain reads the versions again.
     */
    private val floorWaits = HashMap<String, Exception>()

    /**
     * How a put waiting in a durable queue on its item's archived versions ([floorWaits], the read's failure [e]) is
     * answered: a rate limit (`429`), a fault of the server (`5xx`) or its refusal (`403`) to show the versions as such;
     * anything else as queued.
     */
    private fun floorOutcome(e: Exception): SaveOutcome = when {
        e is ApiException && (e.status == 429 || e.code == io.silencelen.andvari.core.model.wire.WireErrors.RATE_LIMITED) -> SaveOutcome.KEPT_TOO_MANY_REQUESTS
        e is ApiException && e.status >= 500 -> SaveOutcome.KEPT_SERVER_FAULT
        e is ApiException && e.status == 403 -> SaveOutcome.KEPT_VERSIONS_REFUSED
        else -> SaveOutcome.QUEUED
    }

    /** The puts in the queue already known to go above the archived versions of their item, in this engine's run. */
    private val aboveArchived = HashSet<String>()

    /**
     * Before a drain: each queued put made over a flagged row ([flaggedBase]) goes above the highest counter among its
     * item's archived versions ([archivedTop]). A put sealed at or below it is sealed again above it, under the same
     * change id (it never left this device: until this check passes it is not sent), and takes its place in the queue.
     * A put whose versions cannot be read waits ([floorWaits]).
     *
     * First the replaced flagged rows are settled ([settleReplacedFlagged]): the clears the sync queued on its own over one
     * whose vault key the account holds now leave the queue before anything is sent. A put made over one whose key is
     * still not held ([madeOver]) waits ([floorWaits], as the missing key's [CryptoException]) with every row of its item
     * after it ([drain]), whether or not it already went above the archived versions: until its content can be compared
     * with the kept row, it is neither sent nor dropped.
     */
    private suspend fun sealQueuedAboveArchived() {
        floorWaits.clear()
        settleReplacedFlagged()
        for (row in cache.itemsReplacedFlagged()) {
            if (!account.hasVault(row.vaultId) && cache.pending().any { madeOver(it, row) }) {
                floorWaits.getOrPut(row.itemId) { CryptoException("no key for vault ${row.vaultId}") }
            }
        }
        for (m in cache.pending()) {
            if (m.op != "put" || m.mutationId in aboveArchived || m.itemId in floorWaits) continue
            val up = m.item ?: continue
            val base = flaggedBase(m.itemId, m.vaultId, m.baseItemRev) ?: continue
            val top = try {
                archivedTop(m.itemId, m.vaultId)
            } catch (e: IOException) {
                floorWaits[m.itemId] = e
                continue
            } catch (e: ApiException) {
                floorWaits[m.itemId] = e
                continue
            }
            val own = account.itemCounterOf(m.vaultId, m.itemId, up.formatVersion, up.blob)
            if (own != null && own <= top) {
                val row = WireItem(m.itemId, m.vaultId, base.rev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)
                val doc = runCatching { account.decryptItem(row) }.getOrNull() ?: continue
                val resealed = try {
                    m.copy(item = sealFor(SealProvenance.Envelope(m.vaultId), m.itemId, doc, top))
                } catch (e: ItemChangedVaultsException) {
                    floorWaits[m.itemId] = e
                    continue
                } catch (e: VaultKeyNotVerifiedException) {
                    floorWaits[m.itemId] = e
                    continue
                }
                cache.enqueue(resealed)
                pendingDocCache.remove(m.mutationId)
            }
            aboveArchived += m.mutationId
        }
    }

    /** Create or update an item, then reconcile. New items go to [vaultId] (default personal); an edit passes the vault
     *  its editor opened on as [vaultId] (INV-EDIT, required). */
    suspend fun save(itemId: String?, doc: ItemDoc, vaultId: String? = null) = saveWithUploads(itemId, doc, emptyList(), vaultId)

    /**
     * Blob-first save (spec 02 §6): encrypt + upload every new attachment under the
     * (possibly fresh) itemId, THEN push the item that references them. An EXISTING item
     * never changes vaults (its blob AD binds to the vault; the server enforces
     * vault_mismatch): an edit names the vault its editor was bound to when it opened
     * ([vaultId], INV-EDIT), and a home that differs now refuses the save with
     * [ItemChangedVaultsException] instead of re-targeting it.
     *
     * F21: a save denied because its vault just went in-grace (an owner's accidental
     * delete) is PARKED for replay on restore — [surfaceStagedDenials] runs after the
     * reconcile pull, whose verdict is guaranteed fresh: the whole flush→pull→classify
     * cycle is [syncMutex]-serialized against every other caller, and the epoch guard
     * additionally refuses to classify off any pull that started before the denial
     * (the native equivalent of the web store's second-sync review fix).
     *
     * F71: [onProgress] mirrors [runGesture]'s per-upload (done, total) callback — fires
     * only when there are uploads. Call sites MUST pass it NAMED: a trailing lambda binds
     * to the LAST parameter, which stops being onProgress the day one is appended (the
     * exact runGesture mistake that shipped once).
     */
    suspend fun saveWithUploads(
        itemId: String?,
        given: ItemDoc,
        uploads: List<PendingUpload>,
        vaultId: String? = null,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        newItemId: String? = null,
        baseItemRev: Long? = null,
    ): SaveOutcome {
        // [newItemId] (F71 review): a RETRY of a failed NEW-item save must reuse the id the
        // first attempt minted — attachments committed by that attempt are bound to it, and
        // a fresh mint would trip the push's attachment_mismatch validation forever. Used
        // only when [itemId] is null (an edit's identity is the itemId); callers keep one
        // draft id per editor session and clear it on success/cancel.
        val existing = itemId?.let { openCached(it) }
        // H18: an edit to an item that exists ONLY as a queued, never-sent put (an offline
        // new-item save the list now projects). It is still the SAME new item: the server has
        // never seen it, so the newer doc simply supersedes the queued one. H37 generalizes
        // that to EVERY item with unsent queued puts — see [queuedPutsToFold].
        val queuedOnly = if (itemId != null && existing == null) item(itemId) else null
        // Save guard (design §6): an edit to an itemId we no longer hold must NOT silently
        // teleport into the personal vault — the item's vault may have been deleted or its
        // grant revoked mid-edit. Fail loudly; the server-side skeletal fence is the belt.
        if (itemId != null && existing == null && queuedOnly == null) {
            throw ApiException(409, "vault_state_changed", "This item is no longer here — it may have been removed or its vault deleted.")
        }
        // A passkey record that cannot sign is never added and no passkey is changed into one: refused before anything is
        // uploaded, sealed or queued, as a document that cannot be sealed is. One the stored item already holds is dropped.
        val doc = if (ItemClosed.isClosed(given)) {
            given
        } else {
            // The stored item as the working set shows it, a queued change over it included, as ItemEngine's save reads it.
            requireNotNull(PasskeyBlankKey.ruled(given, itemId?.let { open(it) }?.doc)) { "a passkey record without its private key is not saved" }
        }
        // INV-EDIT / INV-SEAL (root cause A §5.1, A1b). An EDIT is sealed under the vault its editor was bound to when it
        // OPENED ([vaultId], provenance (b)); it is never looked up by itemId here. If the item's home is another vault
        // now, the save is refused ("reopen it"), never re-targeted. A NEW item goes to the destination the user chose
        // ([vaultId], default the personal vault, provenance (c)).
        val provenance: SealProvenance = if (itemId != null) {
            val home = cache.itemHome(itemId) ?: existing?.vaultId ?: queuedOnly?.vaultId
            when (ItemHome.edit(home, vaultId)) {
                ItemHome.Edit.UNBOUND -> throw IllegalArgumentException("an edit must name the vault its editor opened on")
                ItemHome.Edit.CHANGED_VAULTS -> throw ItemChangedVaultsException()
                ItemHome.Edit.OK -> SealProvenance.Editor(vaultId!!)
            }
        } else {
            SealProvenance.Chosen(vaultId ?: personalVaultOrRefuse())
        }
        val effectiveVault = provenance.vaultId
        val id = itemId ?: newItemId ?: account.newItemId()
        if (uploads.isNotEmpty()) {
            var done = 0
            onProgress?.invoke(0, uploads.size)
            for (u in uploads) {
                val enc = Attachments.encrypt(account.cryptoProvider(), Bytes.fromB64(u.ref.fileKey), u.data)
                try {
                    api.uploadAttachment(u.ref.id, id, effectiveVault, enc.header + enc.ciphertext)
                } catch (e: ApiException) {
                    // Retry after a PARTIAL failure (F71: the editor stays open and the user
                    // re-clicks Save with the same once-minted refs): this attempt re-encrypted
                    // from plaintext, and secretstream's random header makes the bytes differ
                    // from what the earlier attempt committed — the server's sha-matched dedup
                    // then refuses the id. The id is a UUID this editor session minted, so
                    // "taken" can only mean OUR earlier attempt landed: continue, don't wedge.
                    if (e.code != "attachment_id_taken") throw e
                }
                onProgress?.invoke(++done, uploads.size)
            }
        }
        return syncMutex.withLock {
            // H37: the queued burst's ORIGINAL base rev wins over the cache's — see below.
            // Round-9 review 3: a put sent from a revision of its own ([baseItemRev], a kept save) never folds the item's
            // unsent puts: they may be newer than it, and folding would drop them.
            val folded = if (baseItemRev != null) null else queuedPutsToFold(id)
            // A13 review RF4 (web q54's core twin): the seal is the step that can still refuse here — INV-WRITE-KEY, a
            // home that moved, or a key a pull dropped during the upload awaits above. The folded rows are dequeued only
            // once it has succeeded, so a refusal leaves the item's offline backlog queued exactly as it was.
            // [baseItemRev]: a save finished after a lock goes from the revision it was edited from,
            // so a change someone made since is kept as a conflict copy, as a queued offline put's would be (H37).
            val m = putMutation(provenance, id, doc, folded?.base ?: baseItemRev ?: existing?.rev ?: 0)
            if (folded != null) dequeueFolded(folded)
            sendOrQueue(m)?.let { return@withLock it }
            reconcileAfterWrite(m)
        }
    }

    /**
     * Upload one attachment already encrypted under its own key (the header and the ciphertext, as [saveWithUploads]
     * sends it) for [itemId] in [vaultId]: what a kept save sends after a lock cut it short.
     * The id was minted once, so "taken" can only mean an earlier attempt of this same save landed: that is success.
     */
    suspend fun uploadEncryptedAttachment(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray) {
        try {
            api.uploadAttachment(attachmentId, itemId, vaultId, sealed)
        } catch (e: ApiException) {
            if (e.code != "attachment_id_taken") throw e
        }
    }

    /** The item's unsent queued puts that [saveWithUploads] folds away, and the base rev the new put carries. */
    private class FoldedPuts(val base: Long, val mutationIds: List<String>)

    /**
     * H18 + H37 (audit 2026-09-13, spec 03 §5 "Queue coalescing"): fold this item's UNSENT
     * queued puts into the one the caller is about to enqueue, and answer the base rev that
     * one must carry. Web twin: store.ts coalesceQueuedPuts (which instead undoes its fold when
     * the seal refuses, R32/q54).
     *
     * WHY (H37, the bug this exists to kill). The server's conflict test is
     * `baseItemRev < existing.rev` (Service.applyPut) against a GLOBALLY monotonic rev —
     * `nextRev` is the rowid of the `changes` table, not a per-item counter. So when two
     * puts for one item sit in the queue, both minted against the same pre-offline rev r,
     * the drain lands the first at some fresh global rev G ≫ r and the second is stale BY
     * CONSTRUCTION: the server answers `conflict` and hands back the displaced value — which
     * is the user's OWN intermediate draft — and the client dutifully materializes it as
     * "<name> (conflict YYYY-MM-DD)". Editing one login twice on a train ride, or creating an
     * entry and fixing a typo before reconnecting, therefore came back as a duplicate that
     * reads to the user as a corrupt vault, and then fed Vault Health's duplicates cluster.
     * Nothing was lost — but nothing was in conflict either. Coalescing removes the false
     * premise instead of teaching the client to recognize its own drafts.
     *
     * The base rev deliberately comes from the OLDEST dropped row, NOT from the cache. If a
     * PEER's edit landed in the cache between the two offline saves, the cache's rev is that
     * peer's — sending at it would silently overwrite their change with no copy at all. The
     * original base preserves the genuine conflict (peer vs. us) while dropping the false one
     * (us vs. us).
     *
     * A fresh mutationId, never the dropped row's: reusing it would let the server's dedup
     * window replay the OLD stored result verbatim (spec 03 §5) and report `applied` for
     * content we never sent — trading a junk copy for silent loss of the newest draft.
     *
     * Scope. Only `put` rows, and only when NO queued `delete` for the same item is in the
     * way — a delete between two puts is an ordering the drain must keep as written. Staged-
     * denied rows are invisible to [VaultCache.pending] and so are never folded away: their
     * fate is F21's to decide. The residual window is the crash/lost-response one — a row
     * that actually landed but whose response we never saw is dropped here and re-sent at the
     * old base, which degrades to exactly today's conflict copy, never to loss. Called under
     * [syncMutex], so a drain cannot be sending these rows meanwhile.
     *
     * Two halves since the A13 review (RF4): [queuedPutsToFold] only READS what will be folded, and [dequeueFolded]
     * drops it once the new put is sealed. A seal that refuses in between (INV-WRITE-KEY, a home that moved, a vault
     * key dropped during the upload awaits) therefore leaves the backlog queued; it used to have been dequeued already.
     *
     * @return the rows to fold and the oldest one's baseItemRev, or null when nothing would be folded.
     */
    private fun queuedPutsToFold(itemId: String): FoldedPuts? {
        val rows = cache.pending().filter { it.itemId == itemId }
        if (rows.isEmpty()) return null
        if (rows.any { it.op != "put" }) return null // a queued delete — never reorder around it
        return FoldedPuts(rows.first().baseItemRev, rows.map { it.mutationId })
    }

    /** Drop the rows [queuedPutsToFold] chose, AFTER the put that supersedes them was sealed (A13 review RF4). */
    private fun dequeueFolded(folded: FoldedPuts) {
        for (id in folded.mutationIds) {
            cache.dequeue(id)
            pendingDocCache.remove(id)
        }
    }

    /**
     * H18 (audit 2026-09-13): the ONE offline verdict for a save/remove. Enqueue [m] and
     * drain. A transport failure ([IOException]) from the drain means the server never
     * answered — on a DURABLE cache the row is safely queued and already projected by
     * [items], so the write is reported as [SaveOutcome.QUEUED] and the caller closes the
     * editor exactly like the online path (the web store's success-as-QUEUED). On a
     * NON-durable cache (H17: desktop before cache consent, org-forbid mode on both
     * natives) the queue is process memory that the next lock, quit or background-lock
     * frees, so "queued" would be a false safety claim: the row is dequeued (no ghost
     * that a later same-session flush could land AFTER the user re-saved it by hand) and
     * the failure propagates for [HouseholdCopy.forSaveError]'s honest "couldn't be saved"
     * line. A server ANSWER ([ApiException]) is never an offline verdict and propagates
     * as before. Returns the outcome when the write is queued, null when it was sent.
     *
     * Where [m] is taken out of a non-durable queue, the earlier unsent puts of its item that it folded ([folded], a
     * delete's) go back as they were, in the same transaction: the change that failed is the latest one only.
     */
    private suspend fun sendOrQueue(m: Mutation, folded: List<Mutation> = emptyList()): SaveOutcome? {
        try {
            push(listOf(m), forSave = true)
            // A put over a flagged row waits while its item's archived versions cannot be read ([floorWaits]): it is kept
            // in the queue, so it is answered as kept on a durable cache, never as failed ([floorOutcome]), except a
            // session the server ended or an upgrade it asks for, which goes on as that answer to a push does.
            floorWaits[m.itemId]?.let { e ->
                if (cache.pending().none { it.mutationId == m.mutationId }) return@let
                if (e is IOException || e is UpgradeRequiredException || (e is ApiException && e.status == 401)) throw e
                if (cache.durable) return floorOutcome(e)
                takeOut(m, folded)
                throw e
            }
        } catch (e: IOException) {
            if (cache.durable && cache.pending().any { it.mutationId == m.mutationId }) return SaveOutcome.QUEUED
            takeOut(m, folded)
            throw e
        }
        return null
    }

    /** [m] leaves the queue, and the rows it folded ([folded]) go back as they were, in one transaction. */
    private fun takeOut(m: Mutation, folded: List<Mutation>) {
        val back = folded.takeIf { cache.pending().any { it.mutationId == m.mutationId } }.orEmpty()
        cache.atomically {
            cache.dequeue(m.mutationId)
            back.forEach { cache.enqueue(it) }
        }
    }

    /**
     * After a SENT write: the reconcile pull + denial classification, then the H03 verdict
     * for this very mutation. A transport failure of the reconcile pull is swallowed (web
     * twin: "save committed but the reconcile pull failed — local apply kept") — the write
     * landed or is staged/queued, and reporting it as "couldn't be saved" would invite the
     * duplicate re-save G23 exists to prevent; the next sync trues up. A server answer
     * from the pull (409 rev_regression, 401, …) still propagates. If the server REJECTED
     * this mutation (dangling attachment ref / over cap — dropped durably by the drain,
     * notice minted), the editor must learn it: rethrown as an [ApiException] carrying the
     * server's reason code, AFTER the pull so the list already shows the server's truth.
     */
    private suspend fun reconcileAfterWrite(m: Mutation): SaveOutcome {
        // The save's one bound covers the copy runs of its reconcile pull too ([runInSaveBound]).
        saveReconciling = true
        try {
            pull()
            surfaceStagedDenials()
        } catch (e: IOException) {
            // The write itself is settled; only the reconcile is missing. Never fail the save.
        } finally {
            saveReconciling = false
        }
        rejectedMutationIds.remove(m.mutationId)?.let { reason ->
            val status = if (reason == "item_attachment_quota" || reason == "body_too_large") 413 else 400
            throw ApiException(status, reason, "the server refused this write: $reason")
        }
        return SaveOutcome.APPLIED
    }

    /**
     * Bulk import into the personal vault (spec 06): chunked pushes at the server batch
     * cap, one pull at the end. Each [PlannedItem] carries an itemId minted at plan time,
     * and the push mutationId is derived from it, so re-running the SAME plan after an
     * interruption replays idempotently (server key = deviceId+mutationId) instead of
     * duplicating. With the durable cache (spec 02 §8) the queue also survives a crash.
     */
    suspend fun importAll(
        items: List<CsvImport.PlannedItem>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        vaultId: String? = null,
    ) = syncMutex.withLock {
        // S2: the destination vault — must be the SAME vault the plan's projections came
        // from (importProjections), or the dedupe verdicts are meaningless. Null = personal.
        @Suppress("NAME_SHADOWING") val vaultId = vaultId ?: personalVaultOrRefuse()
        var done = 0
        for (chunk in items.chunked(SERVER_BATCH_MAX)) {
            push(chunk.map {
                Mutation(
                    mutationId = it.itemId, // stable id → idempotent retry of the same plan
                    op = "put", itemId = it.itemId, vaultId = vaultId, baseItemRev = 0,
                    // INV-SEAL (c): the import destination the user chose; each fresh id takes it as its home.
                    item = sealFor(SealProvenance.Chosen(vaultId), it.itemId, it.doc),
                )
            })
            done += chunk.size
            onProgress?.invoke(done, items.size)
        }
        pull()
        surfaceStagedDenials()
    }

    /** Download + decrypt one attachment (hard failure on any corruption, spec 02 §6). */
    suspend fun downloadAttachment(ref: AttachmentRef): ByteArray {
        // ref.size is the item author's claim (a co-member's, in a shared vault — security review
        // 2026-10). The body must be exactly the length that claim implies, and the API stops
        // reading past it, so the claim callers budget with (the backup cap, the desktop transfer
        // bound) is the bytes actually held — and the plaintext is exactly ref.size bytes.
        val bytes = api.downloadAttachment(ref.id, Attachments.wireLength(ref.size))
        if (bytes.size <= Attachments.HEADER_BYTES) throw CryptoException("attachment response truncated")
        // Spec 02 §6: a file key is a per-file random 32-byte key, inside the item's ciphertext, so any writer of a
        // shared vault chooses it. One of zeros is no file's key: the item is damaged, and the file is refused as any
        // corrupt one is (the hard failure of §6), never decrypted under it.
        val fileKey = Bytes.fromB64(ref.fileKey)
        if (io.silencelen.andvari.core.crypto.KeyFloor.allZero(fileKey)) throw CryptoException("attachment ${ref.id} has an all-zero file key")
        return Attachments.decrypt(
            account.cryptoProvider(),
            fileKey,
            bytes.copyOfRange(0, Attachments.HEADER_BYTES),
            bytes.copyOfRange(Attachments.HEADER_BYTES, bytes.size),
        )
    }

    /** Delete an item, then reconcile — [saveWithUploads]'s twin, same offline verdict
     *  (H18: QUEUED on a durable cache, [items] already hides the row). */
    suspend fun remove(itemId: String): SaveOutcome {
        val existing = cache.getItem(itemId)
        if (existing == null) {
            // H18: a queued, never-sent NEW item — the server has nothing to delete; dropping
            // the queued put(s) is the whole removal (and the projected row disappears).
            if (item(itemId) != null) syncMutex.withLock { queuedPutsToFold(itemId)?.let { dequeueFolded(it) } }
            return SaveOutcome.APPLIED
        }
        return syncMutex.withLock {
            // The item's unsent puts (the person's edits, and a clear the sync queued on its own) fold into the
            // delete, as the item engine's delete folds them. Sent ahead of it instead, the first would move the item's
            // revision past the delete's base and the server would keep the item over the delete; a clear left queued
            // would go over the deletion. They are put back as they were where the delete is not kept
            // ([sendOrQueue]).
            // The delete goes from the revision held here at the delete, never from an older folded put's base. A put
            // whose send got no answer may carry a base older than a revision a pull brought since; from there the server
            // would refuse the delete for this device's own edit. A newer revision from elsewhere that this device has not
            // pulled still makes the server refuse it, and that is then said.
            val folded = queuedPutsToFold(itemId)
            val foldedRows = folded?.let { f -> cache.pending().filter { it.mutationId in f.mutationIds } }.orEmpty()
            val m = deleteMutation(itemId, existing.vaultId, existing.rev)
            if (folded != null) dequeueFolded(folded)
            sendOrQueue(m, foldedRows)?.let { return@withLock it }
            reconcileAfterWrite(m)
        }
    }

    /** Enqueue durably, attempt to send; a failure leaves it queued for flushQueue(). A save's push waits for its copies only so long. */
    private suspend fun push(mutations: List<Mutation>, forSave: Boolean = false) {
        // The save's one bound starts at its copy run ([runCopyJobsForSave]); here where its drain ends before one.
        if (forSave) saveBoundStart = nowMs()
        mutations.forEach { cache.enqueue(it) }
        flushQueue(forSave)
    }

    /**
     * H19: the next batch to send — at most [SERVER_BATCH_MAX] rows AND, past the first row,
     * at most [PUSH_BODY_SOFT_CAP_BYTES] of approximate encoded size (a put's base64 blob plus
     * framing; a delete is framing only). The first row is always taken, so a lone over-cap
     * row is sent alone and refused alone — where [flushQueue] can drop exactly it.
     */
    private fun nextBatch(pending: List<Mutation>): List<Mutation> {
        val out = ArrayList<Mutation>()
        var bytes = 0L
        for (m in pending) {
            if (out.size >= SERVER_BATCH_MAX) break
            val size = approxEncodedBytes(m)
            if (out.isNotEmpty() && bytes + size > PUSH_BODY_SOFT_CAP_BYTES) break
            out.add(m)
            bytes += size
        }
        return out
    }

    private fun approxEncodedBytes(m: Mutation): Long =
        (m.item?.blob?.length?.toLong() ?: 0L) + (m.item?.attachmentIds?.size ?: 0) * 40L + 256L

    /**
     * H03/H19: is this thrown push answer a DEFINITIVE refusal of the batch as a whole — one
     * that re-sending identically can never cure? 400 (`bad_request` shapes the client itself
     * minted; on a pre-H03 server also `unknown_attachment` / `attachment_mismatch`, which
     * that server still throws batch-wide) and 413 (`body_too_large` — fired BEFORE the
     * handler, so nothing in the batch was applied; on a pre-H03 server also
     * `item_attachment_quota`). Everything else is transient or session-level and keeps the
     * rows queued: transport, 401/426 (the session/version gate), 403/409/410, 429, 5xx.
     * Both listed statuses roll back or never start the batch, so re-sending the halves is
     * safe and the server's dedup window makes it idempotent.
     */
    private fun isWholeBatchRefusal(e: ApiException): Boolean = e.status == 400 || e.status == 413

    /**
     * Drain the queue in server-cap-sized batches. A `denied` mutation is durably marked
     * STAGED-DENIED (#2 — it survives process death; [VaultCache.pending] stops returning
     * it so it is never blindly re-pushed) and indexed in [preParkedByVault]: the following
     * fresh pull either folds it into the holding area (its vault went in-grace → PARKED
     * for restore replay, F21) or [surfaceStagedDenials] concludes a genuine permission
     * denial and durably drops it. A denial of a reinstate-REPLAYED mutation on a live
     * vault is a calm notice instead (#6). NEVER throws for denied — a denied flush must
     * not abort the pull that delivers removedGrants.
     */
    private suspend fun flushQueue(forSave: Boolean = false): Int {
        // The puts the server takes in this drain, held in memory for the copies run at its end ([TakenPut]); a drain run
        // inside it (a copy's own push while it materializes) adds to it.
        val outer = drainTaken == null
        val taken = drainTaken ?: mutableMapOf<String, TakenPut>().also { drainTaken = it }
        return try {
            drain(forSave, taken)
        } finally {
            if (outer) drainTaken = null
        }
    }

    /** One drain of [flushQueue]: the puts the server takes in it go into [taken]. */
    private suspend fun drain(forSave: Boolean, taken: MutableMap<String, TakenPut>): Int {
        var deniedCount = 0
        val displaced = mutableListOf<Displaced>() // PDD-1: (losing serverItem, winner newRev, pushed vault)
        sealQueuedAboveArchived()
        while (true) {
            // A put over a flagged row whose archived versions could not be read waits, and so does every row of its item
            // after it ([floorWaits]).
            val chunk = nextBatch(cache.pending().filter { it.itemId !in floorWaits }) // H19: count- AND byte-bounded
            if (chunk.isEmpty()) break
            val outcome = pushBatch(chunk, displaced, taken)
            deniedCount += outcome.denied
            if (!outcome.progressed) break // defensive: no results matched (server returns one per mutation)
        }
        mintRejectedNotices()
        // Materialize AFTER draining — a re-entrant push here recurses into flushQueue; each
        // copy is a fresh item (baseRev 0) that applies cleanly, so the recursion is bounded.
        for (d in displaced) materializeConflictFromServerItem(d)
        // This device's clears that displaced only another clear of the same content go again, bounded per sync.
        clearAgain()
        // Conflict copies of documents with files: made above or waiting from before, each run once per drain, a flagged
        // row's copy left to the pull's pass ([runCopyJobs]). A save waits for that run only so long ([runCopyJobsForSave]).
        when {
            forSave -> runCopyJobsForSave(taken)
            saveReconciling -> runInSaveBound { runCopyJobs(taken) }
            else -> runCopyJobs(taken)
        }
        return deniedCount
    }

    /** True while a save's reconcile pull runs ([reconcileAfterWrite]): every copy run inside it goes by the save's one bound. */
    private var saveReconciling = false

    /** When the save going now began to wait for its copies, on this engine's clock: the start of its one bound. */
    private var saveBoundStart = 0L

    /**
     * [block], a copy run inside a save's reconcile pull, waited for only until the save's one bound has passed since
     * [saveBoundStart]. Answers whether it ended within it. A run still going then goes on by itself where the save ran,
     * as a save's own run past the bound does, with each copy said to wait; while one goes ([copyRunning]), nothing more
     * runs here. A fault of a run that ended within the bound is thrown here.
     */
    private suspend fun runInSaveBound(block: suspend () -> Unit): Boolean {
        if (copyRunning) return false
        val run = ConflictCopyFiles.startApart(block)
        if (!ConflictCopyFiles.waitBounded(run, ::nowMs, saveBoundStart)) {
            noteCopiesWaiting()
            return false
        }
        run.await()
        return true
    }

    /** [block] run as the one copy run going ([copyRunning]): a drain meanwhile does not run the copies beside it. */
    private suspend fun holdingCopyRun(block: suspend () -> Unit) {
        if (copyRunning) return
        copyRunning = true
        try {
            block()
        } finally {
            copyRunning = false
            noteCopiesWaiting()
        }
    }

    /** A flagged row's [job], run in the pull's pass: inside a save's reconcile pull, within the save's one bound. Whether it landed. */
    private suspend fun runFlaggedCopyJob(job: ConflictCopyFiles.Job): Boolean {
        if (!saveReconciling) return runCopyJob(job)
        var landed = false
        return runInSaveBound { holdingCopyRun { landed = runCopyJob(job) } } && landed
    }

    /**
     * A save's run of the conflict copies ([runCopyJobs]), waited for at most [ConflictCopyFiles.SAVE_WAIT_BOUND_MS] on
     * this engine's clock. A run still going past the bound leaves the save as its own put's answer made it, with each
     * copy said to wait ([noteCopiesWaiting]), and goes on by itself where the save ran; a drain meanwhile does not run the
     * copies beside it ([copyRunning]). A run that ended within the bound answers as it did before.
     */
    private suspend fun runCopyJobsForSave(taken: Map<String, TakenPut>) {
        saveBoundStart = nowMs()
        // A run still going holds the copies: this save's copy waits for a later run, and is said to wait at once.
        if (copyRunning) {
            noteCopiesWaiting()
            return
        }
        val run = ConflictCopyFiles.startApart { runCopyJobs(taken) }
        if (!ConflictCopyFiles.waitBounded(run, ::nowMs, saveBoundStart)) {
            noteCopiesWaiting()
            return
        }
        run.await()
    }

    private class BatchOutcome(var denied: Int = 0, var progressed: Boolean = false)

    /**
     * Send ONE batch and settle each row's queue fate. H03/H19 (audit 2026-09-13): a
     * DEFINITIVE whole-batch refusal ([isWholeBatchRefusal]) is no longer allowed to leave
     * the batch at the head of the queue — before this, one row the server could never
     * accept (a put whose attachment rows a peer's delete had dropped; a 200-row import
     * chunk over the 8 MiB body cap) made every later sync throw at the same batch BEFORE
     * its pull, so the device stopped receiving anything until a sign-out that also wiped
     * every other queued edit. The batch is BISECTED instead: each half is re-sent (nothing
     * of a refused batch was applied, and the dedup window makes re-sends idempotent), so
     * healthy rows land in ≤ log2(n) extra requests and the refusal narrows to single rows,
     * each of which is dropped durably via [rejectRow]. A per-row `rejected` status (the
     * H03 server amendment, spec 03 §5) takes the same drop path with no bisection at all.
     */
    private suspend fun pushBatch(chunk: List<Mutation>, displaced: MutableList<Displaced>, taken: MutableMap<String, TakenPut>): BatchOutcome {
        val out = BatchOutcome()
        val resp = try {
            api.push(PushRequest(chunk))
        } catch (e: ApiException) {
            if (!isWholeBatchRefusal(e)) throw e
            if (chunk.size == 1) {
                rejectRow(chunk[0], e.code)
                out.progressed = true
                return out
            }
            val mid = chunk.size / 2
            val a = pushBatch(chunk.subList(0, mid), displaced, taken)
            val b = pushBatch(chunk.subList(mid, chunk.size), displaced, taken)
            out.denied = a.denied + b.denied
            out.progressed = a.progressed || b.progressed
            return out
        }
        val byId = resp.results.associateBy { it.mutationId }
        for (m in chunk) {
            val r = byId[m.mutationId] ?: continue
            val wasReplay = replayedMutationIds.remove(m.mutationId)
            if (r.status == "rejected") {
                // H03: the server answered for THIS row alone — it can never apply as sent
                // (its attachment refs are gone, or it is over quota). Drop it durably, tell
                // the user via the notice; the sibling rows and the pull proceed.
                rejectRow(m, r.reason ?: "rejected")
                out.progressed = true
                continue
            }
            if (r.status == "denied") {
                out.denied++
                // LC-1 (P2, data loss): a REPLAYED edit used to be dequeued right here, on the
                // assumption that a denial could only mean "the vault is live again and my role
                // changed". But a denial equally means "the vault went in-grace AGAIN" — an
                // owner re-deleting during (or just after) the restore. Dropping it then
                // destroyed the member's parked offline edit and defeated the very F21
                // protection the replay exists to provide. Every denial — replayed or not —
                // now stages and lets surfaceStagedDenials decide against the vault's ACTUAL
                // fate after a fresh pull: held → re-park (survives the next restore);
                // live → durable drop (calm notice for a replay, thrown denial otherwise).
                cache.markStagedDenied(m.mutationId)
                preParkedByVault.getOrPut(m.vaultId) { mutableListOf() }.add(StagedDenial(m, pullStartCounter, wasReplay))
            } else {
                // PDD-1: on a conflicting PUT the server keeps OUR value live (LWW) and
                // returns the DISPLACED (losing) version as serverItem. Capture it and
                // materialize the conflict copy from THAT after the drain (spec 03 §5) — the
                // pull side sees only the winner and would copy the wrong (surviving) value.
                // Guard on op=="put": a DELETE that loses to a newer edit (edit-beats-delete)
                // ALSO returns conflict+serverItem, but there serverItem is the SURVIVING
                // winner, not a losing value — materializing it would spawn a spurious copy.
                val si = r.serverItem
                val nr = r.newItemRev
                // A copy's own put answered conflict is settled by what it went over, before its row leaves the queue,
                // and never copied ([settleQueuedCopyPut]). A fault reading that keeps the row queued.
                val ownCopy = r.status == "conflict" && m.op == "put" && si?.deleted != true && isCopyPut(m)
                if (ownCopy && !settleQueuedCopyPut(m, r)) {
                    if (wasReplay) replayedMutationIds.add(m.mutationId)
                    continue
                }
                val conflictPut = r.status == "conflict" && m.op == "put"
                // Whether the put is this device's own clear of a flag, read while the cache still holds the flagged row
                // it was made over (the answer is written below).
                val ownClear = conflictPut && !ownCopy && isOwnClear(m)
                // A delete beaten only by a write of the content it was made on goes again from the item's current
                // revision; read before the row leaves, while the cache holds what the delete was made on.
                val deleteFrom = if (r.status == "conflict" && m.op == "delete") cleanUpOnly(m, r) else null
                // This device's own clear answered with a deletion brought the item back; the delete stands again,
                // from the answer's revision, in this drain, and nothing is said.
                val deleteAgain = if (ownClear && si?.deleted == true) nr?.takeIf { it > 0 } else null
                if (ownClear) {
                    // What this clear displaced is compared with what it carried ([settleOwnClear]).
                    if (si?.deleted != true) settleOwnClear(m, r, displaced)
                } else if (!ownCopy && conflictPut && si != null && nr != null) {
                    displaced += Displaced(si, nr, m.vaultId)
                }
                // A put the server took, applied or over another value, is the item's live value from here on: held for the
                // copies run at the end of this drain, the newest put of the item kept.
                if ((r.status == "applied" || r.status == "conflict") && m.op == "put" && m.item != null && nr != null && nr > 0) {
                    if ((taken[m.itemId]?.rev ?: 0L) < nr) taken[m.itemId] = TakenPut(nr, m)
                }
                val tookPut = m.op == "put" && (r.status == "applied" || r.status == "conflict")
                // Any other definitive outcome removes it (idempotent replay returns
                // the original result). A put the server took raises the mark to that put's own counter in the same
                // transaction (spec 02 section 3 `itemV`), as ItemEngine's does: the next seal goes above it even when the pull
                // after this push fails; a seal alone never raises it. The version it took is held in the cache at once
                // ([takenAtOnce]), so what a start before that pull judges is the version this device really holds.
                cache.atomically {
                    if (tookPut) takenAtOnce(m, nr, r.status == "conflict" && si?.deleted != true)
                    cache.dequeue(m.mutationId)
                    // The delete sent again (either case above) takes the answered row's place in the same transaction.
                    (deleteAgain ?: deleteFrom)?.let { from -> cache.enqueue(deleteMutation(m.itemId, m.vaultId, from)) }
                }
                pendingDocCache.remove(m.mutationId)
                if (r.status == "conflict" && m.op == "delete") {
                    // A delete a real change beat is said, once, in its vault; the item stays live, and the pull after
                    // this drain shows it as it stands on the server.
                    if (deleteFrom != null) deletedAgain[m.itemId] = (deletedAgain[m.itemId] ?: 0) + 1 else noteDeleteRefused(m)
                }
            }
            out.progressed = true
        }
        return out
    }

    // ---- a delete made while a sync writes on its own, and two clears of one flag ----

    /**
     * Whether [m] is a clear of [held]'s conflict flag that this device made on its own: a put into its vault from the
     * flagged row's revision that holds that row's document, apart from the seal, the item counter and the log head
     * ([ItemCodec.sameContent]). The flagged road's clear and a clear sent again after a conflict are such puts; a change
     * the person made over the flagged row holds other content. Read by content and revision, never by change id, so it
     * holds after a restart too.
     */
    private fun ownClearOver(m: Mutation, held: WireItem): Boolean {
        if (m.op != "put" || held.deleted || !held.conflict || held.rev != m.baseItemRev || held.vaultId != m.vaultId) return false
        val up = m.item ?: return false
        val mine = runCatching { account.decryptItem(WireItem(m.itemId, m.vaultId, m.baseItemRev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }.getOrNull() ?: return false
        val theirs = runCatching { account.decryptItem(held) }.getOrNull() ?: return false
        return ItemCodec.sameContent(mine, theirs)
    }

    /** [ownClearOver] for [m] and the row this device holds of its item. */
    private fun isOwnClear(m: Mutation): Boolean = cache.envelope(m.itemId)?.let { ownClearOver(m, it) } == true

    /**
     * Pull road: the clears of [held]'s conflict flag that this device queued on its own ([ownClearOver]) leave the
     * queue, in the pull's transaction, when the pull replaces that flagged row: when it serves the item deleted, or
     * a live row of it at another revision, flagged or not. Such a clear was planned over the flagged row, from its
     * revision. Once another row stands in that row's place, nothing holds the clear back (a put waits for the
     * archived versions only over a flagged base row, [sealQueuedAboveArchived]) and nothing knows it as this
     * device's own ([isOwnClear] reads the row held now): sent, it would go over the row that took the flagged
     * row's place, bringing back an item deleted since, copying another writer's clear of the same content, or
     * reverting a newer edit. Any other queued change of the item stays.
     *
     * Where the account holds no key for [held]'s vault ([Account.hasVault]), no put can be opened, so a clear of the
     * sync's own cannot be told from a change of the person's made over the same row, and nothing leaves the queue.
     * While a put made over [held] waits in the queue ([madeOver]), [held] is kept as a replaced flagged row instead
     * ([VaultCache.setItemReplacedFlagged]: under its revision, beside any other row of the item kept), in the pull's
     * transaction: each put made over it waits while the key is not held ([sealQueuedAboveArchived]; the drain sends a
     * vault's puts whether or not its key is held), and once it is, the clears are told by content against the kept row
     * and leave the queue ([settleReplacedFlagged]) before any of them is sent and before a row parked in its place
     * ([parkUnjudged]) is judged.
     */
    private fun dropOwnClears(held: WireItem) {
        if (held.deleted || !held.conflict || held.blob == null) return
        if (!account.hasVault(held.vaultId)) {
            if (cache.pending().any { madeOver(it, held) }) cache.setItemReplacedFlagged(held.itemId, held)
            return
        }
        for (m in cache.pending().filter { it.itemId == held.itemId && ownClearOver(it, held) }) {
            cache.dequeue(m.mutationId)
            pendingDocCache.remove(m.mutationId)
            aboveArchived.remove(m.mutationId)
        }
    }

    /** Whether [m] is a put of [row]'s item into [row]'s vault made over [row]: from its revision. */
    private fun madeOver(m: Mutation, row: WireItem): Boolean =
        m.op == "put" && m.itemId == row.itemId && m.vaultId == row.vaultId && m.baseItemRev == row.rev

    /**
     * Settle the replaced flagged rows ([dropOwnClears], [VaultCache.itemsReplacedFlagged]), each in a transaction of its
     * own. Where the account holds the row's vault key now, the clears of its flag the sync queued on its own leave the
     * queue ([dropOwnClears] over the kept row: told by content and revision, [ownClearOver]), as the pull would have
     * taken them out had the key been held then; a change of the person's made over the row holds other content and
     * stays. A row is kept while a put made over it ([madeOver]) waits, in the queue or parked with a held copy of its
     * vault (such a put comes back to the queue with the copy, after the pull's judgment, and is then settled before it
     * is sent, at the start of the next drain, as any other); it goes once none waits, on its own
     * ([VaultCache.dropItemReplacedFlagged]): another row of the same item, kept at another revision, stays until no put
     * made over that one waits.
     */
    private fun settleReplacedFlagged() {
        for (row in cache.itemsReplacedFlagged()) {
            cache.atomically {
                if (account.hasVault(row.vaultId)) dropOwnClears(row)
                val waits = cache.pending().any { madeOver(it, row) } ||
                    cache.heldVaults().any { h -> h.vault.vaultId == row.vaultId && h.parked.any { madeOver(it, row) } }
                if (!waits) cache.dropItemReplacedFlagged(row.itemId, row.rev)
            }
        }
    }

    /**
     * The delete [m] the server refused because the item had been changed elsewhere first (spec 03 section 5: a delete
     * at a stale base is not applied, and the server keeps the item as it stands) is said once, in one notice per vault
     * that counts them ([LifecycleNotice.parkedCount]) and names the item where it is the only one, of the same kind as the
     * item engine's ([ItemNotice.ITEM_DELETE_REFUSED]). Told after the row left the queue: the item shows again as this
     * device holds it, and the pull after the drain shows it as it stands on the server. A delete beaten only by a
     * clean-up never comes here ([cleanUpOnly]).
     */
    private fun noteDeleteRefused(m: Mutation) {
        if (!refusedSaid.add(m.mutationId)) return
        val prior = noticeList.firstOrNull { it.vaultId == m.vaultId && it.kind == ItemNotice.ITEM_DELETE_REFUSED }
        val count = (prior?.parkedCount ?: 0) + 1
        val itemName = if (count == 1) runCatching { item(m.itemId)?.let { it.doc.name } }.getOrNull() else null
        val vaultName = cache.vaults().find { it.vaultId == m.vaultId }?.let { v -> runCatching { account.decryptVaultName(m.vaultId, v.metaBlob) }.getOrNull() } ?: ""
        pushNotice(LifecycleNotice(account.newItemId(), m.vaultId, vaultName, ItemNotice.ITEM_DELETE_REFUSED, parkedCount = count, itemName = itemName))
    }

    /** The change ids of the deletes said refused ([noteDeleteRefused]), in memory: one delete is said once. */
    private val refusedSaid = HashSet<String>()

    /** How many times each item's delete went again past a clean-up ([cleanUpOnly]) in this sync. */
    private val deletedAgain = HashMap<String, Int>()

    /**
     * The revision to send the refused delete [m] again from, where what beat it is only a clean-up: the item as
     * the answer [r] serves it holds the content the delete was made on ([madeOn]), apart from the seal, the item counter
     * and the log head ([ItemCodec.sameContent]); the delete then goes again from the served revision, silently. Null
     * where a real change landed first: the content differs, the served item is left out or does not open here, what
     * the delete was made on cannot be read, or the delete already went again [DELETES_AGAIN] times in this sync.
     */
    private suspend fun cleanUpOnly(m: Mutation, r: io.silencelen.andvari.core.model.MutationResult): Long? {
        val si = r.serverItem?.takeIf { !it.deleted && it.blob != null && it.itemId == m.itemId && it.vaultId == m.vaultId } ?: return null
        if ((deletedAgain[m.itemId] ?: 0) >= DELETES_AGAIN) return null
        val now = runCatching { account.decryptItem(si) }.getOrNull() ?: return null
        val before = madeOn(m) ?: return null
        return if (ItemCodec.sameContent(now, before)) si.rev else null
    }

    /**
     * The document the delete [m] was made on: the row this device holds at the delete's revision (a delete goes from the
     * revision held, [remove]), else the version at that revision read from the item's history; null where neither is
     * found or opens here.
     */
    private suspend fun madeOn(m: Mutation): ItemDoc? {
        val held = cache.envelope(m.itemId)?.takeIf { !it.deleted && it.vaultId == m.vaultId && it.rev == m.baseItemRev }
        if (held != null) return runCatching { account.decryptItem(held) }.getOrNull()
        val versions = try {
            api.itemVersions(m.itemId)
        } catch (e: Exception) {
            if (e is KeysGoneException || e is kotlin.coroutines.cancellation.CancellationException) throw e
            return null
        }
        val v = versions.firstOrNull { it.rev == m.baseItemRev && it.blob.isNotEmpty() } ?: return null
        return runCatching { account.decryptItem(WireItem(m.itemId, m.vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob)) }.getOrNull()
    }

    /** A clear of a flag to send again from [rev], the revision the server stored this device's clear at, flagged ([settleOwnClear]). */
    private class ClearAgain(val itemId: String, val vaultId: String, val rev: Long)

    /** The clears to send again once the drain that answered them ends ([clearAgain]). */
    private val clearsAgain = ArrayList<ClearAgain>()

    /** How many times each item's clear went again in this sync ([clearAgain]). */
    private val clearedAgain = HashMap<String, Int>()

    /**
     * On the push-answer road: this device's own clear [m] of a flag was answered with a conflict ([r]); the
     * server kept it, flagged, over another write, whose version the answer serves. That version is compared with what
     * the clear carried, apart from the seal, the item counter and the log head ([ItemCodec.sameContent]). The same
     * (another clear of the flag): no copy, nothing said, and the clear goes again from the answer's revision once the
     * drain ends ([clearAgain]). Another content (a real edit), or one that does not open here: kept as a conflict copy,
     * as any displaced version is, made once. An answer that serves no version: nothing now; the flagged row's pass
     * decides at the pull.
     */
    private fun settleOwnClear(m: Mutation, r: io.silencelen.andvari.core.model.MutationResult, displaced: MutableList<Displaced>) {
        val nr = r.newItemRev?.takeIf { it > 0 } ?: return
        val si = r.serverItem ?: return
        val up = m.item
        val mine = up?.let { runCatching { account.decryptItem(WireItem(m.itemId, m.vaultId, m.baseItemRev, 0, 0, false, false, it.formatVersion, it.attachmentIds, it.blob)) }.getOrNull() }
        val theirs = runCatching { account.decryptItem(si) }.getOrNull()
        if (mine != null && theirs != null && ItemCodec.sameContent(mine, theirs)) {
            noteDisplaced(si)
            clearsAgain += ClearAgain(m.itemId, m.vaultId, nr)
        } else {
            displaced += Displaced(si, nr, m.vaultId)
        }
    }

    /**
     * The clears [settleOwnClear] found displacing only another clear go again, each from the revision the server
     * stored this device's clear at, sealed above the item's archived versions as any put over a flagged row
     * ([sealQueuedAboveArchived]); at most [CLEARS_AGAIN] times for one item in one sync, after which the flagged row's
     * pass decides. None goes where the row held is no longer that flagged clear (a deletion, a newer row), and
     * none while any change of the item waits in the queue (a delete goes first; a change of the person's goes over the
     * flag itself).
     */
    private suspend fun clearAgain() {
        if (clearsAgain.isEmpty()) return
        val due = clearsAgain.toList()
        clearsAgain.clear()
        for (c in due) {
            val held = cache.envelope(c.itemId)?.takeIf { !it.deleted && it.conflict && it.rev == c.rev && it.vaultId == c.vaultId } ?: continue
            if (cache.pending().any { it.itemId == c.itemId }) continue
            val sent = clearedAgain[c.itemId] ?: 0
            if (sent >= CLEARS_AGAIN || account.roleFor(c.vaultId) == "reader" || !account.canSealUnder(c.vaultId)) continue
            val doc = runCatching { account.decryptItem(held) }.getOrNull() ?: continue
            clearedAgain[c.itemId] = sent + 1
            try {
                push(listOf(putMutation(SealProvenance.Envelope(c.vaultId), c.itemId, doc, c.rev)))
            } catch (e: ItemChangedVaultsException) {
                wrongVault.note(c.vaultId)
            } catch (e: VaultKeyNotVerifiedException) {
                wrongVault.note(c.vaultId)
            }
        }
    }

    /** The sync ([copyPass]) in which this engine set each item's record of a marked revision seen ([markSeenBefore]). */
    private val markSeenIn = HashMap<String, String>()

    /**
     * Whether this device saw [item]'s marked revision on an earlier sync of its own. Where it did not, the
     * record at rest ([MARK_SEEN_PREFIX], the revision only) is set to it now, so that a later sync that meets the same
     * marked revision clears it. A record set in this same sync, by an earlier pull of it, is not an earlier sync.
     */
    private fun markSeenBefore(item: WireItem): Boolean {
        val seen = cache.clientState(MARK_SEEN_PREFIX + item.itemId)?.toLongOrNull()
        if (seen == item.rev) return markSeenIn[item.itemId] != copyPass
        cache.setClientState(MARK_SEEN_PREFIX + item.itemId, item.rev.toString())
        markSeenIn[item.itemId] = copyPass
        return false
    }

    /** The record of [itemId]'s marked revision seen ([markSeenBefore]) dropped: its clear went, or its flag is gone here. */
    private fun forgetMarkSeen(itemId: String) {
        if (cache.clientState(MARK_SEEN_PREFIX + itemId) != null) cache.setClientState(MARK_SEEN_PREFIX + itemId, null)
        markSeenIn.remove(itemId)
    }

    /**
     * The put [m] the server took at [newItemRev], held in the cache as the next pull would hold it, as the item engine's
     * own does: its sealed envelope at its own counter under the answered rev, the conflict flag the server stored it with
     * ([flagged]: a conflict it kept the put through, unless the put brought a deletion back), and the mark raised to that
     * counter. A row the cache already holds at that rev or later stays as it is (the mark still rises). Without it, a
     * start before the next pull would judge the version this device held before the put against a mark the put raised.
     */
    private fun takenAtOnce(m: Mutation, newItemRev: Long?, flagged: Boolean) {
        val up = m.item ?: return
        val v = account.itemCounterOf(m.vaultId, m.itemId, up.formatVersion, up.blob) ?: return
        ItemCounter.applied(cache, m.itemId, v)
        val rev = newItemRev?.takeIf { it > 0 } ?: return
        if ((cache.envelope(m.itemId)?.rev ?: -1L) >= rev) return
        val now = nowMs()
        val row = WireItem(m.itemId, m.vaultId, rev, now, now, false, flagged, up.formatVersion, up.attachmentIds, up.blob)
        val doc = runCatching { account.decryptItem(row) }.getOrNull() ?: return
        cache.upsertItem(row, VaultItem(row.itemId, row.vaultId, row.rev, row.updatedAt, doc))
        // A put taken without the flag (the drain's clear among them) takes it off here, so the item's landed
        // copy sources go in this same transaction (pushBatch's), not at the next sync's pass.
        dropLandedIfUnflagged(m.itemId)
    }

    /**
     * H03/H19: durably drop ONE definitively-refused queue row. Recorded per vault for the
     * "write-rejected" notice ([mintRejectedNotices]) and per mutationId so a direct save
     * can throw the honest editor error for its own row ([reconcileAfterWrite]). There is
     * no local revert to do here — unlike the web store, core applies nothing optimistically
     * (the [items] overlay reads the queue, so dropping the row IS the revert), and the
     * pull that follows the drain delivers the server's truth for the item.
     */
    private fun rejectRow(m: Mutation, reason: String) {
        cache.dequeue(m.mutationId)
        replayedMutationIds.remove(m.mutationId)
        pendingDocCache.remove(m.mutationId)
        rejectedMutationIds[m.mutationId] = reason
        rejectedByVault.getOrPut(m.vaultId) { mutableListOf() }.add(reason)
    }

    /** One "write-rejected" notice per vault for the rows [rejectRow] dropped this drain —
     *  the durable user-facing surface: the throw a direct save raises is often swallowed
     *  by a background sync, and a background drain has no editor to throw into. */
    private fun mintRejectedNotices() {
        if (rejectedByVault.isEmpty()) return
        for ((vid, reasons) in rejectedByVault) {
            val name = cache.vaults().find { it.vaultId == vid }
                ?.let { account.decryptVaultName(vid, it.metaBlob) } ?: VAULT_NAME_FALLBACK
            pushNotice(LifecycleNotice(account.newItemId(), vid, name, "write-rejected", parkedCount = reasons.size, reason = reasons.first()))
        }
        rejectedByVault.clear()
    }

    /**
     * After the pull: staged denials whose vault landed in the holding area were parked
     * (folded in by [moveToHolding]; late arrivals for an already-held vault append here) —
     * those are NOT failures, the deletion notice explains them. Anything else is a genuine
     * permission denial and surfaces exactly like the pre-0.5.0 behavior, just AFTER the
     * pull (F21). Epoch guard (#0): an entry may be classified ONLY once a pull that
     * STARTED after it was staged has completed — a verdict must never come from a stale
     * snapshot that predates the denial (a too-fresh entry stays durably staged for the
     * next cycle).
     */
    private fun surfaceStagedDenials() {
        if (preParkedByVault.isEmpty()) return
        var genuine = 0
        val iter = preParkedByVault.entries.iterator()
        while (iter.hasNext()) {
            val (vaultId, entries) = iter.next()
            val (ripe, tooFresh) = entries.partition { freshestCompletedPullStart > it.stagedBefore }
            if (ripe.isEmpty()) continue
            val held = cache.getHeld(vaultId)
            if (held != null) {
                cache.atomically {
                    cache.putHeld(held.copy(parked = (held.parked + ripe.map { it.mutation }).distinctBy { it.mutationId }))
                    ripe.forEach { cache.dequeue(it.mutation.mutationId) } // queue → held.parked, atomically
                }
            } else {
                // Vault is LIVE: a genuine refusal. LC-1 — a replayed edit refused here (the
                // member's role changed across the grace) stays a CALM notice, never a throw;
                // only a first-hand denial is escalated to the caller.
                val (replays, firstHand) = ripe.partition { it.wasReplay }
                if (replays.isNotEmpty()) {
                    replayDeniedByVault[vaultId] = (replayDeniedByVault[vaultId] ?: 0) + replays.size
                }
                genuine += firstHand.size
                ripe.forEach { cache.dequeue(it.mutation.mutationId) } // definitive durable drop
            }
            if (tooFresh.isEmpty()) {
                iter.remove()
            } else {
                entries.clear()
                entries.addAll(tooFresh)
            }
        }
        // LC-1: the calm "recovered edits refused" notices are now MINTED here (the verdict moved
        // out of flushQueue), and pull()'s drain already ran before this — so drain again, and do
        // it BEFORE the throw below: a first-hand denial must not swallow the replay notices.
        drainReplayDenied()
        if (genuine > 0) throw ApiException(403, "denied", "write denied for $genuine mutation(s)")
    }

    private fun nowMs(): Long = clock()

    private fun isoDate(epochMillis: Long): String {
        val instant = kotlinx.datetime.Instant.fromEpochMilliseconds(epochMillis)
        return instant.toString().substring(0, 10)
    }
}
