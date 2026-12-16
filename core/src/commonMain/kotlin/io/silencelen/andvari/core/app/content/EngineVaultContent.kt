package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.AttachmentLimitsView
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams

/**
 * [VaultContent] over the item engine of the new session. The app API makes one per unlock, from the engine it
 * composed for that session (`ItemEngine(WireItemTransport(...), SessionVaultKeys(...), PinnedOriginGate(...), cache,
 * userId, crypto, clock)`, as the command-line tool's `AccountSession` does), and drops it on lock. The engine is the
 * host's: this class never closes it and never deletes its cache.
 */
class EngineVaultContent private constructor(private val controller: ContentController) : VaultContent by controller {
    /** Nothing is kept across a lock: an unfinished move or a save with files a lock cut short goes with this instance. */
    constructor(engine: ItemEngine, crypto: CryptoProvider, host: ContentHost) : this(ContentController(EngineContentSource(engine), crypto, host, null))

    /**
     * What a lock cuts short is kept in [keeping], sealed to its account, and finished by the next unlock's instance:
     * a move or copy that did not finish (Try again replays the same ids), a save with new files (finished after the
     * first sync).
     */
    constructor(engine: ItemEngine, crypto: CryptoProvider, host: ContentHost, keeping: ContentKeeping) :
        this(ContentController(EngineContentSource(engine), crypto, host, keeping))

    /** Whether the key of health's keyed hashes of passwords is held; [close] wipes it. */
    internal val healthKeyHeld: Boolean get() = controller.healthKeyHeld

    /** Every document the open history and the open trash hold between two uses. */
    internal val heldHistoryAndTrashDocs: List<ItemDoc> get() = controller.heldHistoryAndTrashDocs

    /** Whether the key of the notes word index is held: from the first list after the unlock until the lock. */
    internal val noteWordsHeld: Boolean get() = controller.noteWordsHeld

    /** The keyed marks the notes word index holds, item by item: no word of a note in the clear. */
    internal val heldNoteMarks: List<Set<String>> get() = controller.heldNoteMarks

    /**
     * Show what changed outside this object's own intents (the host ran a vault-log action and synced the engine
     * itself, or the engine's notices changed): a new [state] is published, and the iPhone's AutoFill snapshot is written
     * again from what the content holds now (or deleted when there is nothing to offer).
     */
    fun reload() {
        controller.writeFillSnapshot()
        controller.publish()
    }

    /** A new [state] only (the host's standing changed: the copy is being removed); nothing is written anywhere. */
    internal fun republish() = controller.publish()

    /** [ContentController.keptChangesForAttempt]. */
    internal fun keptChangesForAttempt() = controller.keptChangesForAttempt()

    /** [ContentController.giveBackUnseen]. */
    internal fun giveBackUnseen() = controller.giveBackUnseen()

    /** [ContentController.editorAtLock]: called on the lock's road only. */
    internal fun editorAtLock() = controller.editorAtLock()

    /** [ContentController.settled]. */
    internal suspend fun settled() = controller.settled()

    /** How many opens of kept forms this content holds a record of; [close] wipes them. */
    internal val keptOpensHeld: Int get() = controller.keptOpensHeld

    /** Whether the key of the kept opens' digests is held; [close] wipes it. */
    internal val keptKeyHeld: Boolean get() = controller.keptKeyHeld

    /** [ContentController.asked]: the one reader the engine's ask hands values from. */
    internal val asked: ContentController.Asked get() = controller.asked

    /** [ContentController.gate]: the engine's ask, which this content's roads that hand out a secret go through. */
    internal var gate: ContentGate?
        get() = controller.gate
        set(value) {
            controller.gate = value
        }
}

/** Why the removal of this device's copy that the server's rules owe has not happened yet. */
enum class PolicyRemovalWait {
    /** Its run is under way: what waits is sent once, then the copy is removed. */
    RUNNING,

    /** Its one try waits for the server's card to verify; nothing is counted or removed until then, however long. */
    HELD,

    /**
     * Its run could not finish checking with the server: the read of the rules got no answer, the copy's stop could not
     * be read, or the jump of the server's counter could not be told. It is tried again at the next opening, start or
     * read of the rules.
     */
    UNCHECKED,
}

/** What the vault's content needs from the session that made it. Each is read when it is needed, never kept. */
interface ContentHost {
    /** The wall clock, unix milliseconds (the session's `Clocks.wallMs`): one-time codes, dates. */
    fun wallMs(): Long

    /**
     * What one file and one item's files may come to: `AttachmentRules.limits(policy.attachmentMaxBytes,
     * policy.itemAttachmentsMaxBytes)` of the client policy the session last read.
     */
    fun attachmentLimits(): AttachmentLimitsView

    /** The server's origin, as a backup records it. */
    fun origin(): String

    /** The account's user id, as a backup records it. */
    fun userId(): String

    /** "Your account ID": the identity fingerprint's short form, as a backup records it. */
    fun accountId(): String

    /** The client policy's KDF cost, for a backup's passphrase; null when no policy was read (the default is used). */
    fun backupKdfParams(): KdfParams?

    /**
     * The client policy's `offlineCacheAllowed`, as the session last read it. While it is false (and until a host says
     * otherwise: false is the default, the safer reading) the extensions' save queue is emptied and not read, no key is
     * published for it, and [VaultContent.credentialIdentities] is empty, so the host clears the system's copy.
     */
    fun offlineCacheAllowed(): Boolean = false

    /** This device's time zone: the day a line of Recently removed names to the person is named in it. */
    fun timeZone(): kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.currentSystemDefault()

    /**
     * The name of the open invitation to [vaultId] on this device, as its prompt shows it (decrypted only after the
     * offered key matched the vault log's commitment); null where this device knows no open invitation of that vault now.
     * Read for a held copy that does not open because its person was added again and has not answered.
     */
    fun openInvitationName(vaultId: String): String? = null

    /**
     * The owner of the shared vault [vaultId] as the vault's verified log names them, named by this device's own records
     * (the same as the Sharing rows' owner): a current contact for that very owner key, this account, or someone this
     * device cannot name. Null where no verified log of the vault is held here (the default), which a choice shows as
     * an owner who is not a contact.
     */
    fun vaultOwner(vaultId: String): io.silencelen.andvari.core.app.PersonName? = null

    /**
     * The key of this unlock's notes word index ([io.silencelen.andvari.core.client.NoteWords.key] of the account's
     * UVK), a fresh copy the content wipes at the lock; null when the host has none, and search then finds nothing
     * inside notes.
     */
    fun noteWordKey(): ByteArray? = null

    /**
     * This copy is being removed for the server's policy (its wipe is owed): nothing new is taken into it, and a change
     * the person makes is refused with [ContentCopy.COPY_BEING_REMOVED] (the item engine is halted meanwhile).
     */
    fun removingForPolicy(): Boolean = false

    /** While [removingForPolicy]: why the removal waits, which the vault's line and each refusal say. */
    fun policyRemovalWait(): PolicyRemovalWait = PolicyRemovalWait.RUNNING

    /**
     * The usage ledger's store (spec 02 §8.2), for Health's "last used": the session's
     * [io.silencelen.andvari.core.client.items.SessionUsage] over its client and vault keys. Null (the default) where the
     * session has none; then nothing is ranked by use and every login says "Last used not recorded".
     */
    fun usageLedger(): io.silencelen.andvari.core.client.UsageRecorderCore.Transport? = null

    /**
     * The content recorded a use of [itemId] at [atMs] (spec 02 §8.2): it released the item's login or card to a fill
     * ([VaultContent.fillCredential], [VaultContent.fillCardField]), or the person revealed or copied one of its secrets
     * ([VaultContent.revealSecret], [VaultContent.previousPassword]). A release of the same item within a minute of the
     * last one is the same use and is not recorded again; a refused fill or a reveal that found nothing records nothing.
     *
     * The session batches and sends the ledger: `UsageRecorderCore.record(itemId, atMs)` over the same store as
     * [usageLedger], flushed by its debounce, before a lock and after a completed sync. Called on the caller's thread
     * while a secret is being handed out, so it only buffers: it must return at once and must not throw. The default
     * records nothing (a host with no ledger).
     */
    fun recordUse(itemId: String, atMs: Long) {}

    /**
     * True once the session that opened this content ended and its account's keys were wiped: the content then builds
     * and hands out nothing more (not even an empty list) until its host closes it. The default: never.
     */
    fun keysWiped(): Boolean = false

    /**
     * A line for the host's own technical log: [event] is a fixed code and [detail] the name of the call, never
     * anything of the account or its items. The default writes nothing.
     */
    fun diagnose(event: String, detail: String) {}
}

/**
 * The owner core hands with the vault [vaultId] wherever the vault is chosen or listed to choose from (a new item, a move
 * or copy, an import, the vaults an export holds): [ContentHost.vaultOwner] for a shared vault, as
 * [io.silencelen.andvari.core.app.VaultChoiceOwner.of] names it; the [personal] vault is the person's own. The one
 * lookup every such place uses, so each names the same owner the same way.
 */
internal fun ContentHost.vaultChoiceOwner(vaultId: String, personal: Boolean): io.silencelen.andvari.core.app.VaultChoiceOwner =
    io.silencelen.andvari.core.app.VaultChoiceOwner.of(personal, if (personal) null else vaultOwner(vaultId))
