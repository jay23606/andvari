package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentContent
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.AttachmentLimitsView
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.AttachmentView
import io.silencelen.andvari.core.app.CardDetail
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CopyProgressView
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.UploadView
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.DecryptedItemVersion
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.PasskeyOffer
import io.silencelen.andvari.core.app.PasskeyView
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.VaultNoticeView
import io.silencelen.andvari.core.client.CalendarDay
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.CardDisplay
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyBlankKey
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.CardNormalize
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.autofill.UriMatch
import io.silencelen.andvari.core.client.passkey.isPlainSiteId
import io.silencelen.andvari.core.app.CredentialIdentity
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.client.items.CopySize
import io.silencelen.andvari.core.client.items.HeldCopied
import io.silencelen.andvari.core.client.items.HeldPick
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.QuotaCheck
import io.silencelen.andvari.core.client.items.SavedItem
import io.silencelen.andvari.core.client.items.TrashActionDone
import io.silencelen.andvari.core.client.items.VaultClosedReason
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.client.items.ItemRefusal
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.LockedBeforeKept
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.client.items.VaultView
import io.silencelen.andvari.core.client.items.VersionRestoreStopped
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.GeneratorOptions
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.crypto.PasswordGenerator
import io.silencelen.andvari.core.crypto.Totp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one implementation of [VaultContent]'s rules, over a [ContentSource]: [EngineVaultContent] gives it the item
 * engine, [FakeVaultContent] an in-memory source. Everything a screen can tell apart (validation, sentences, what is
 * writable, what the list shows) is decided here, once, so the fake behaves as the real thing does.
 *
 * [host] is the session's: the clock, the policy's limits, and what a backup records of the account.
 */
internal class ContentController(
    private val source: ContentSource,
    private val crypto: CryptoProvider,
    private val host: ContentHost,
    /** Where moves, saves with files and the save queue are kept across a lock; null keeps them for this instance only. */
    keeping: ContentKeeping?,
    /** Where a host without [keeping] holds what a lock cut short across its unlocks (the fake's); null: this instance only. */
    unsavedHolder: UnsavedAtLock? = null,
) : VaultContent {
    /** The account's seals for what is kept on this device; null with no host storage. */
    private val records: LocalRecords? = keeping?.let { LocalRecords(it.account, crypto) }

    /**
     * Changes a lock overtook before they were kept: this instance notes them as its intents end after the lock, and the
     * next unlock's instance (the same holder, from the process's [ContentStores]) says them as its [ContentState.notice].
     */
    private val unsaved: UnsavedAtLock = keeping?.unsaved ?: unsavedHolder ?: UnsavedAtLock()

    /** Moves and copies that did not finish, by item, target and kind: Try again replays the same ids. */
    private val moves = ContentMoves(
        if (keeping != null && records != null) ContentMoves.SealedStore(keeping.moves, records) { droppedEarlier(it) } else ContentMoves.MemoryStore(),
    )

    /** Saves with new files, kept until they are done. */
    private val kept: ContentKeptSaves =
        if (keeping != null && records != null) ContentKeptSaves(keeping.keptSaves, keeping.files, records) { droppedEarlier(it) } else ContentKeptSaves.inMemory()

    /** The iPhone's AutoFill snapshot, sealed under the account's vault key; null on a host with no extension that reads one. */
    private val fillWriter: FillSnapshotWriter? =
        keeping?.takeIf { it.fill !== io.silencelen.andvari.core.app.FillSnapshotStore.None }?.let { FillSnapshotWriter(it.fill, it.account, crypto) }

    /** Records an earlier version kept that this one could not carry over, removed: said once, counted. */
    private var droppedEarlierCount = 0

    private fun droppedEarlier(count: Int) {
        if (count <= 0) return
        droppedEarlierCount += count
        say(ContentCopy.earlierRecords(droppedEarlierCount), ContentNoticeKind.RECORDS)
    }

    /** The kept saves were looked at after this unlock's first sync. */
    private var keptResumed = false

    /** When this unlock last put each kept file on the server (wall clock): a drain soon after sends none again. */
    private val keptFileSentAt = HashMap<String, Long>()

    /** Asked before every drain of the queue: the files of a kept save whose change waits there go up again first. */
    private val drainHook: io.silencelen.andvari.core.client.items.BeforeDrain = { puts -> filesBeforeDrain(puts) }

    /** Told when a waiting row is sealed again under its own change id ([carrySealedAgain]). */
    private val sealedAgainHook: (String, String) -> Unit = { from, to -> carrySealedAgain(from, to) }

    init {
        source.beforeDrain = drainHook
        source.sealedAgainWatch = sealedAgainHook
    }

    /** The extensions' save queue and the list of automatic saves; null on a host that gave no storage. */
    private val saves: ContentSaves? = if (keeping != null && records != null) {
        ContentSaves(
            keeping.queue, keeping.applied, records, source, crypto, { host.wallMs() },
            write = { itemId, doc, vaultId, newItemId -> queueWrite(itemId, doc, vaultId, newItemId) },
            remove = { itemId -> if (source.halted) ItemResult.Failed(ItemFailure.Halted) else source.remove(itemId) },
            personalWritable = { source.personalVaultId?.let { writable(it) } == true },
            vaultName = { vaultName(it) },
            alive = { !closed },
            dropped = { droppedEarlier(it) },
        )
    } else {
        null
    }

    /** The uses the iPhone's AutoFill extension queued; null on a host with no such queue or no storage. */
    private val uses: ContentUses? =
        if (keeping != null && records != null && keeping.uses !== io.silencelen.andvari.core.app.SaveQueueStore.None) ContentUses(keeping.uses, records, crypto) else null

    /** The passkeys the iPhone's AutoFill extension made; null on a host with no such store or no storage. */
    private val passkeys: ContentPasskeys? =
        if (keeping != null && records != null && keeping.passkeys !== io.silencelen.andvari.core.app.SaveQueueStore.None) ContentPasskeys(keeping.passkeys, records) else null

    /**
     * Where the personal vault stands for the passkey [waiting]: held by one of its logins as the server took it,
     * held with a change still waiting on this device, or not held. A change that waits may live only in this process's
     * memory (a policy that forbids keeping data here), so only the server's copy lets a waiting passkey's entry go.
     * A login holds it only when it shows the same credential id with the same private key.
     */
    private fun passkeyHeld(waiting: PasskeyRecord): ContentPasskeys.Held {
        val personal = source.vaults().firstOrNull { it.type == "personal" }?.vaultId ?: return ContentPasskeys.Held.NO
        // The keys are compared whole: each login with the same credential id is opened for the comparison, and one that
        // does not open holds nothing (its closed form keeps no key).
        val holders = source.items().filter { it.vaultId == personal && shownPasskey(it.doc)?.credentialId == waiting.credentialId }
            .filter { shown -> samePasskey(source.open(shown.itemId)?.takeIf { it.vaultId == personal }?.doc?.let { shownPasskey(it) }, waiting) }
        if (holders.isEmpty()) return ContentPasskeys.Held.NO
        val waiting = source.pendingSyncItemIds()
        return if (holders.any { it.itemId !in waiting }) ContentPasskeys.Held.TAKEN else ContentPasskeys.Held.WAITING
    }

    /** [shown] is [waiting]'s credential id with the same private key, the keys compared in constant time. */
    private fun samePasskey(shown: PasskeyRecord?, waiting: PasskeyRecord): Boolean {
        if (shown == null || shown.credentialId != waiting.credentialId) return false
        val a = shown.privateKey.encodeToByteArray()
        val b = waiting.privateKey.encodeToByteArray()
        return try {
            Bytes.ctEquals(a, b)
        } finally {
            a.fill(0)
            b.fill(0)
        }
    }

    /** The write path of a save from the queue: the editors' rules (a stopped server writes nothing), the engine's save. */
    private suspend fun queueWrite(itemId: String?, doc: ItemDoc, vaultId: String, newItemId: String?): ItemResult<io.silencelen.andvari.core.client.items.SavedItem> {
        if (source.halted) return ItemResult.Failed(ItemFailure.Halted)
        if (!writable(vaultId)) return ItemResult.Failed(ItemFailure.NotAllowed(if (source.closedForWriting(vaultId) != null) ItemRefusal.VAULT_CLOSED_FOR_WRITING else ItemRefusal.VAULT_READ_ONLY))
        return source.save(itemId, doc, vaultId, emptyList(), null, newItemId, null)
    }

    private fun wallMs(): Long = host.wallMs()
    private fun limits(): AttachmentLimitsView = host.attachmentLimits()

    private var closed = false

    /**
     * What this content took from [unsaved] to say, each with the token of the notice that said it
     * ([ContentState.noticeToken]), until the app reports that notice shown ([noticeShown]): a content that closes before
     * that gives it back ([giveBackUnseen]), so the next opening says it again with the same counts. Declared before the
     * first state, which is built (and takes) as this object is made. Read and written where [build] runs, as the rest of
     * its state.
     */
    private val takenUnseen = ArrayList<Pair<Long, UnsavedAtLock.Taken>>()

    /**
     * A notice said once of a conflict copy ([CARRIED_KINDS]) that the person has not put away ([dismissVaultNotice]) is
     * carried across this content's close ([giveBackUnseen]) to the next opening of the account, which says it again,
     * after each lock until it is put away. Only its own Close counts as seen: a report that the content's notice stood
     * on the screen ([noticeShown]) marks none of them, as that notice can stand on a page that does not draw them.
     */
    private var noticesCarried = false
    private val CARRIED_KINDS = setOf(
        io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_GIVEN_UP,
        io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT,
        io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_SAVED_OVER,
    )
    private var opened = false
    private var revision = 0L
    private var query = ""
    private var sync = VaultSyncState.NOT_YET
    private var syncs = 0
    private var busyCount = 0

    /** The person's writes and the quiet syncs running now ([settled]). */
    private val writing = kotlinx.coroutines.flow.MutableStateFlow(0)

    /**
     * Returns once no write of the person's and no quiet sync is running in this content. A policy's one attempt that
     * counted a request one of them had out waits here before it removes the copy, so that write answers what became of
     * it (made, or not) instead of finding the content gone.
     */
    internal suspend fun settled() {
        writing.first { it == 0 }
    }

    private var error: String? = null
    private var notice: String? = null
    private var noticeKind: ContentNoticeKind? = null
    private var lockCut: List<LockCut> = emptyList()
    private var noticeToken = 0L

    /** With the notice of a restore: how many of the files it named it left out ([ContentState.restoreFilesLeftOut]), and of which restore. */
    private var restoreFilesLeftOut = 0
    private var restoreFilesLeftOutKind: RestoreKind? = null

    /** The restore of [kind] that left [count] files out: the state says so with the notice just said (nothing when 0). */
    private fun countLeftOut(kind: RestoreKind, count: Int) {
        restoreFilesLeftOut = count.coerceAtLeast(0)
        restoreFilesLeftOutKind = if (restoreFilesLeftOut > 0) kind else null
    }

    /**
     * [text] becomes the notice, of [kind] ([ContentState.noticeKind]); [cuts] only with [ContentNoticeKind.LOCK]. Each
     * notice gets a token of its own ([ContentState.noticeToken]), never given before in this process.
     */
    private fun say(text: String, kind: ContentNoticeKind, cuts: List<LockCut> = emptyList()) {
        notice = text
        noticeKind = kind
        lockCut = cuts
        noticeToken = nextNoticeToken()
        restoreFilesLeftOut = 0
        restoreFilesLeftOutKind = null
    }

    /** The editors whose save runs now, by item id ([NEW_ITEM] for a new one): a second tap is not a second save. */
    private val saving = HashSet<String>()

    /** The trash as last read, by item, while it is open. */
    private var trashRead: Map<String, DeletedItemView>? = null

    /** The open history: whose, and its versions decrypted. */
    private var historyRead: Pair<String, List<DecryptedItemVersion>>? = null

    /** Moved on by every open and close of a screen that reads as it opens: a read that finishes late assigns nothing. */
    private var trashToken = 0L
    private var historyToken = 0L
    private var deletedVaultsToken = 0L

    /** The owner's "Recently deleted" list as last read, while it is open. */
    private var deletedVaultsRead: List<io.silencelen.andvari.core.app.DeletedVaultView>? = null

    /** The open editor's files. */
    private var draft: Draft? = null
    private var upload: UploadView? = null

    /** A copy of a vault's items into the personal vault, while it runs: one at a time. */
    private var copying: CopyProgressView? = null

    /** The last check before a large copy that has something to say ([ContentState.space]). */
    private var space: SpaceCheck? = null

    /** Import and export, with their screens' sessions. */
    private val ports = ContentPorts(
        source, crypto, host, { vaultsForNewItems() }, { vaultName(it) }, { kept, lost -> unsaved.import(kept, lost) },
        owned = { ownedHere(it) }, checked = { said(it) }, keptForBackup = { keptForBackup() },
    )

    /** Vault health, its screen and the session's breach verdicts. */
    private val healthPart = ContentHealth(source, crypto, host, { roleForWrite(it) }, { id, doc -> healthSave(id, doc) }, { id -> healthRemove(id) })

    /** Whether the key of health's keyed hashes of passwords is held ([ContentHealth.hashKeyHeld]). */
    internal val healthKeyHeld: Boolean get() = healthPart.hashKeyHeld

    /** The notes word index of this unlock: search finds whole words of a note through it ([ContentNoteWords]). */
    private val noteWords = ContentNoteWords(source, crypto) { host.noteWordKey() }

    /** Whether the key of the notes word index is held. */
    internal val noteWordsHeld: Boolean get() = noteWords.keyHeld

    /** The keyed marks the notes word index holds, item by item. */
    internal val heldNoteMarks: List<Set<String>> get() = noteWords.heldMarks

    /** Every document the open history and the open trash hold between two uses. */
    internal val heldHistoryAndTrashDocs: List<ItemDoc>
        get() = historyRead?.second.orEmpty().map { it.doc } + trashRead?.values.orEmpty().mapNotNull { it.doc }

    init {
        // What an earlier opening of this account said once of its conflict copies, and closed before it was shown, is
        // said again from the first state on.
        unsaved.takeNotices().takeIf { it.isNotEmpty() }?.let { source.sayAgain(it) }
    }

    private val flow = MutableStateFlow(build())
    private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
    private var nextListener = 0

    override val state: ContentState get() = flow.value
    override val states: StateFlow<ContentState> get() = flow

    override fun observe(listener: (ContentState) -> Unit): Subscription {
        // Closed, the content hands nothing to a listener, not even the empty state: there is nothing more to follow.
        if (closed) return NO_SUBSCRIPTION
        val key = nextListener++
        listeners[key] = listener
        listener(flow.value)
        return object : Subscription {
            override fun close() {
                listeners.remove(key)
            }
        }
    }

    /**
     * A content that is closed hands out nothing of its opening: a screen that kept this object past a lock, a sign-out
     * or a sign-in to another account reads the empty state through [state] and [states] from now on. Its listeners are
     * let go without being told: a screen that still stands keeps what it drew until its host takes it away, and reads
     * no empty vault into it (no "every item is gone", no lost "busy" of a change the lock overtook).
     */
    override fun close() {
        closed = true
        flow.value = closedState()
        listeners.clear()
        draft?.wipe()
        draft = null
        trashRead = null
        historyRead = null
        // A history read still out answers after the close: its token no longer matches, so nothing of it is kept.
        historyToken++
        // A bin read still out answers after the close: its token no longer matches, so it keeps nothing and checks no record.
        trashToken++
        deletedVaultsRead = null
        usedAt.clear()
        // A lock is not a cancel: kept moves and kept saves stay in the host's storage for the next unlock.
        moves.forget()
        if (source.beforeDrain === drainHook) source.beforeDrain = null
        if (source.sealedAgainWatch === sealedAgainHook) source.sealedAgainWatch = null
        keptFileSentAt.clear()
        ports.close()
        healthPart.close()
        noteWords.close()
        // The records of the kept forms' opens and the key of their digests end with this opening.
        keptOpens.values.forEach { it.wipe() }
        keptOpens.clear()
        keptKey?.fill(0)
        keptKey = null
    }

    /**
     * The app reports that the notice of [token] stood on its screen: what that notice said of [unsaved] is told, and is
     * not said again. Only this marks it; reading the content, a step's return or a lock marks nothing. A token of an
     * earlier or a later notice, one never given, a second report, or a closed content: nothing is marked. It marks no
     * vault notice: one counts as seen only by its own Close ([dismissVaultNotice]).
     */
    override fun noticeShown(token: Long) {
        if (closed) return
        takenUnseen.filter { it.first == token }.forEach { unsaved.shown(it.second) }
        takenUnseen.removeAll { it.first == token }
    }

    /**
     * This content closes, or gives way to the next one: what it took to say and no notice of it was reported shown
     * waits again for the next opening. A second call gives nothing back twice.
     */
    internal fun giveBackUnseen() {
        takenUnseen.forEach { unsaved.giveBack(it.second) }
        takenUnseen.clear()
        // The copy notices said once that the list still holds, not put away, wait for the next opening; once per content.
        if (!noticesCarried) {
            noticesCarried = true
            unsaved.carryNotices(source.notices().filter { it.kind in CARRIED_KINDS })
        }
    }

    // ---- state ----

    private fun build(): ContentState {
        if (!closed) unsaved.taken()?.let {
            say(it.text, ContentNoticeKind.LOCK, it.cuts)
            takenUnseen += noticeToken to it
        }
        // Halted for the policy's wipe is not a stopped server: the writes stay offered and each says why it is refused.
        val removing = source.halted && host.removingForPolicy()
        val stopped = source.halted && !removing
        val pending = source.pendingSyncItemIds()
        val q = query.trim().lowercase()
        // The vaults are read once for the whole list (the engine decrypts each name on every read): a row looks its
        // vault up in this map, so a list of thousands costs no more reads than a list of one.
        val held = source.vaults()
        val byVault = held.associateBy { it.vaultId }
        val all = source.items()
        // The notes word index is made at the unlock and kept up with each change; a search reads notes only through it.
        noteWords.refresh(all)
        val inNotes = if (q.isEmpty()) emptySet() else noteWords.hits(q)
        val vaultNotices = source.notices().mapNotNull { n -> ContentCopy.notice(n).let { (text, warning) -> if (text.isEmpty()) null else VaultNoticeView(n.id, text, warning) } }
        return ContentState(
            revision = ++revision,
            items = all.filter { matches(it, q) || it.itemId in inNotes }.map { summaryOf(it, it.itemId in pending, byVault[it.vaultId], stopped) },
            query = query,
            vaults = held.map { contentVault(it, stopped) },
            vaultNotices = vaultNotices,
            sync = if (stopped) VaultSyncState.STOPPED else sync,
            queued = pending.size,
            serverStopped = stopped,
            syncing = syncs > 0,
            busy = busyCount > 0,
            error = error,
            notice = notice,
            noticeKind = if (notice == null) null else noticeKind,
            lockCut = if (notice == null) emptyList() else lockCut,
            noticeToken = if (notice == null) null else noticeToken,
            trash = trashRead?.let(::trashViews),
            history = historyRead?.let { (id, versions) -> historyView(id, versions) },
            attachmentDraft = draft?.let(::draftView),
            upload = upload,
            held = source.heldVaults().map { h ->
                // A copy closed because its person was added again cannot read its own name: the open invitation's is used.
                // Either name passes the server or a co-member: shown as one safe line, in the entry and in its line alike.
                val name = ItemText.label((if (h.addedAgain) host.openInvitationName(h.vaultId) else null) ?: h.name.orEmpty())
                // A copy that holds changes not saved elsewhere has no end date: its line names none.
                val line = ContentCopy.heldLine(h.reason, h.expungeAt, h.ownedHere, h.addedAgain, name, host.timeZone(), h.declinedAfterAccept, h.keepsUnsaved)
                HeldVaultRow(h.vaultId, name, line, h.itemCount, h.readable, h.expungeAt, h.lostWithCopy, h.keepsUnsaved)
            },
            copying = copying,
            csvImport = ports.importView(),
            exporting = ports.exportView(),
            health = healthPart.view(),
            pendingSaves = saves?.pendingViews().orEmpty(),
            appliedSaves = saves?.appliedViews().orEmpty(),
            deletedVaults = deletedVaultsRead,
            space = space,
            storage = AccountStorage.of(source.quota()),
            removingLine = if (removing) ContentCopy.removingLine(host.policyRemovalWait()) else null,
            restoreFilesLeftOut = if (notice == null) 0 else restoreFilesLeftOut,
            restoreFilesLeftOutKind = if (notice == null) null else restoreFilesLeftOutKind,
        )
    }

    /**
     * The state of a closed content: no item, no vault, no line and no screen of the opening. Its sync is NOT_YET, so a
     * host that waits for an opening's first sync never takes a closed content for a synced one. Its revision is the last
     * one: a closed content publishes nothing new.
     */
    private fun closedState(): ContentState = ContentState(
        revision = flow.value.revision,
        items = emptyList(),
        query = "",
        vaults = emptyList(),
        vaultNotices = emptyList(),
        sync = VaultSyncState.NOT_YET,
        queued = 0,
        serverStopped = false,
        syncing = false,
        busy = false,
        error = null,
        notice = null,
        trash = null,
        history = null,
        attachmentDraft = null,
        upload = null,
        held = emptyList(),
        copying = null,
        csvImport = null,
        exporting = null,
        health = null,
        pendingSaves = emptyList(),
        appliedSaves = emptyList(),
        deletedVaults = null,
        space = null,
        storage = null,
        noticeKind = null,
        lockCut = emptyList(),
        noticeToken = null,
        removingLine = null,
    )

    /** A new state, to the flow and every listener; nothing once closed. */
    internal fun publish() {
        if (closed) return
        // The server ended the session on this thread and the keeper wiped the account's keys: the app's end of the
        // session is posted to the main thread and closes this content next. Nothing is built from the wiped keys and
        // nothing is handed out meanwhile, not even an empty list; each state not built is one line of the host's log.
        if (host.keysWiped()) return host.diagnose(KEYS_WIPED_EVENT, "publish")
        val s = try {
            build()
        } catch (_: io.silencelen.andvari.core.client.AccountWipedException) {
            return host.diagnose(KEYS_WIPED_EVENT, "publish")
        }
        flow.value = s
        for (l in listeners.values.toList()) l(s)
    }

    private fun contentVault(v: VaultView, stopped: Boolean): ContentVault = ContentVault(
        v.vaultId, v.name, v.type == "personal", v.role,
        when {
            stopped -> ContentVaultState.STOPPED
            v.standing == VaultStanding.FROZEN -> ContentVaultState.FROZEN
            v.standing == VaultStanding.FAILED -> ContentVaultState.FAILED
            v.standing == VaultStanding.WITHHELD -> ContentVaultState.WITHHELD
            v.closedFor != null -> ContentVaultState.CLOSED_FOR_WRITING
            v.role == VaultAccess.ROLE_READER || !v.writable -> ContentVaultState.READER
            else -> ContentVaultState.WRITABLE
        },
        v.closedFor,
        v.closedFor?.let(ContentCopy::closedForWriting),
    )

    private fun writable(vaultId: String): Boolean = !source.halted && source.vaults().any { it.vaultId == vaultId && it.writable }

    // ---- the check before a large copy (spec 03 §14.4, design §3.13) ----

    /**
     * The account owns [vaultId] here (its personal vault, or a shared vault it owns): only then does a write into it
     * count against this account's own use, which is all a server tells it. Into another owner's vault the server decides.
     */
    private fun ownedHere(vaultId: String): Boolean =
        source.vaults().any { it.vaultId == vaultId && (it.type == "personal" || it.role == VaultAccess.ROLE_OWNER) }

    /** The policy's limit for one file: what caps a size an item's document declares. */
    private fun fileMax(): Long = limits().perFileBytes

    /** A check with something to say becomes [ContentState.space]; one with nothing (room, unknown) clears it. */
    private fun said(check: SpaceCheck?) {
        space = check?.takeIf { it.verdict == SpaceVerdict.NOT_ENOUGH || it.verdict == SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES }
    }

    /**
     * The check on a fresh sync ([ContentSource.roomFor]): null to go on (room, unknown, or short only on declared
     * sizes, which [ContentState.space] says), else the answer that stops the work before anything is sent: the
     * refusal for space with which limit and by how much, or the sync's own failure.
     */
    private suspend fun freshGate(size: CopySize, forWhat: SpaceFor, vaultId: String): ActionResult? =
        when (val r = source.roomFor(size)) {
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
            is ItemResult.Ok -> {
                val check = SpaceCheck.of(r.value, forWhat, vaultId)
                said(check)
                if (check.verdict == SpaceVerdict.NOT_ENOUGH) ActionResult.Failed(ContentCopy.outOfSpace(check)) else null
            }
        }

    /**
     * Run a person's intent: busy while it runs, a sentence for anything it throws, nothing at all once closed.
     *
     * Once started, an intent runs to its end even when its caller is cancelled ([readOnly] ones excepted): a screen
     * that leaves (its own scope cancelled, as a desktop detail view leaves the moment the item it shows is deleted)
     * must not cut a write short between the engine's queue and the server's answer. Cut there, the write stayed queued
     * unsaid, "changes waiting to send" showed until the next sync, and its notice was never set. A lock still ends an
     * intent: the content is closed and the intent answers nothing.
     *
     * The answer of an intent whose screen has left reaches nobody, so a refusal it carries (a save the server refused,
     * a move that left the item in both vaults, a delete that was denied) becomes the content's [ContentState.notice]:
     * the next screen says it. What went well is said there already, where it needs saying.
     */
    private suspend fun action(readOnly: Boolean = false, block: suspend () -> ActionResult): ActionResult {
        if (closed) return ActionResult.NotDone(null)
        busyCount++
        if (!readOnly) writing.update { it + 1 }
        error = null
        publish()
        val caller = currentCoroutineContext()[Job]
        return try {
            val r = if (readOnly) {
                block()
            } else {
                withContext(NonCancellable) {
                    block().also {
                        // A refusal for good this write's drain met is kept with its kept saves at once ([noteRefusedForGood]).
                        noteRefusedForGood()
                        if (caller?.isActive == false && !closed) leftBehind(it)
                        // The extension fills from what the person just changed, not from the last sync's copy.
                        writeFillSnapshot()
                    }
                }
            }
            if (closed) ActionResult.NotDone(null) else r
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // Not swallowed: the person is told, in the one neutral sentence (never raw exception text).
            if (closed) {
                ActionResult.NotDone(null)
            } else {
                ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG).also { if (!readOnly && caller?.isActive == false) leftBehind(it) }
            }
        } finally {
            busyCount--
            if (!readOnly) writing.update { it - 1 }
            publish()
        }
    }

    /**
     * [block], a write of the item named [name]: when a lock overtook it before this device kept it ([LockedBeforeKept])
     * and nothing else keeps it ([kept]), its name is noted for the next unlock to say. The lock still ends the intent.
     */
    private inline fun <T> notingUnkept(name: String, item: String?, kept: Boolean = false, kind: LockCutKind = LockCutKind.SAVE, block: () -> T): T = try {
        block()
    } catch (e: LockedBeforeKept) {
        if (!kept) {
            if (kind == LockCutKind.SAVE) unsaved.save(name, item) else unsaved.cut(kind, name)
        }
        throw e
    }

    /**
     * [block], one step of a person's change that a lock can cut short: when the lock closed this content before the
     * step finished (its answer is not Ok once the content is closed, or the lock's own exception ends it), [note] is
     * made for the next unlock to say ([UnsavedAtLock.cut]). A step that finished needs no word.
     */
    private inline fun <T> cutting(note: () -> Unit, block: () -> ItemResult<T>): ItemResult<T> {
        val r = try {
            block()
        } catch (e: KeysGoneException) {
            note()
            throw e
        }
        if (closed && r !is ItemResult.Ok) note()
        return r
    }

    /**
     * A write's failure as the person reads it; a refusal for space says whose space it is (the shared vaults' approved
     * lines): this account's for the personal vault and a vault it owns, the owner's otherwise.
     */
    private fun writeFailed(why: ItemFailure, during: ContentCopy.During, vaultId: String?): ActionResult {
        val r = failed(why, during)
        if ((r as? ActionResult.Failed)?.message != ContentCopy.OUT_OF_SPACE) return r
        val home = vaultId ?: source.personalVaultId
        return ActionResult.Failed(ContentCopy.outOfSpaceWhose(home != null && ownedHere(home)))
    }

    /** The answer of a write whose screen has left: a refusal or a "not done" with a sentence is kept as the notice. */
    private fun leftBehind(r: ActionResult) {
        when (r) {
            is ActionResult.Failed -> say(r.message, ContentNoticeKind.REFUSED)
            is ActionResult.NotDone -> r.message?.let { say(it, ContentNoticeKind.REFUSED) }
            else -> Unit
        }
    }

    // ---- the list ----

    override fun setQuery(query: String) {
        this.query = query
        publish()
    }

    /**
     * One item whole, opened for this use, of the live view or of a vault in the holding area that can still be read
     * (read-only there): the working set and the held copies keep it closed ([io.silencelen.andvari.core.client.ItemClosed]).
     */
    private fun findItem(itemId: String): VaultItem? = source.open(itemId)
        ?: source.heldVaults().asSequence().filter { it.readable }.firstNotNullOfOrNull { source.openHeldItem(it.vaultId, itemId) }

    private fun doc(itemId: String): ItemDoc? = if (closed) null else findItem(itemId)?.doc

    override fun itemDetail(itemId: String): ItemDetail? {
        if (closed) return null
        val item = findItem(itemId) ?: return null
        val doc = item.doc
        return ItemDetail(
            itemId = item.itemId, vaultId = item.vaultId, type = doc.type, name = doc.name,
            username = doc.login?.username?.ifEmpty { null }, uris = doc.login?.uris.orEmpty(),
            hasPassword = !doc.login?.password.isNullOrEmpty(), hasNotes = !doc.notes.isNullOrEmpty(),
            hasTotp = !doc.login?.totp.isNullOrEmpty(), favorite = doc.favorite, updatedAt = item.updatedAt,
            editable = doc.type in EDITABLE_TYPES && writable(item.vaultId),
            previousPasswords = minOf(doc.login?.passwordHistory?.size ?: 0, ContentSaves.HISTORY_MAX),
            card = doc.card?.takeIf { doc.type == "card" }?.let { c ->
                CardDetail(
                    summary = CardDisplay.subtitle(doc), cardholder = c.cardholderName?.ifEmpty { null },
                    expiry = listOfNotNull(c.expMonth?.ifEmpty { null }, c.expYear?.ifEmpty { null }).joinToString("/").ifEmpty { null },
                    postalCode = c.postalCode?.ifEmpty { null }, hasNumber = !c.number.isNullOrEmpty(), hasCode = !c.securityCode.isNullOrEmpty(),
                    expMonth = c.expMonth?.ifEmpty { null }, expYear = c.expYear?.ifEmpty { null },
                )
            },
            attachments = doc.attachments.map { AttachmentView(it.id, AttachmentRules.safeFileName(it.name), it.size) },
            passkey = shownPasskey(doc)?.let { pk ->
                PasskeyView(pk.rpId, pk.userName, pk.createdAt, usable = passkeyWinners()[pk.credentialId]?.itemId == item.itemId)
            },
        )
    }

    // ---- editors that read no secret: kept fields ----

    /**
     * One open of a kept form, by the form's own random id: the item, its revision then, and a keyed digest of each kept
     * field's value as stored. Memory only: a save drops its own, [close] wipes every one. No digest leaves this content.
     */
    private class KeptOpen(val itemId: String, val rev: Long, val digests: Map<SecretField, ByteArray>) {
        fun wipe() = digests.values.forEach { it.fill(0) }
    }

    private val keptOpens = HashMap<String, KeptOpen>()

    /**
     * The key of the kept opens' digests (HMAC-SHA-256): random, made at this unlock's first kept open, never stored or
     * sent, and wiped by [close] (a lock, a sign-out, a sign-in to another account). Never a plain hash: a card's code is
     * a few digits.
     */
    private var keptKey: ByteArray? = null

    /** How many opens of kept forms this content holds a record of. */
    internal val keptOpensHeld: Int get() = keptOpens.size

    /** Whether the key of the kept opens' digests is held. */
    internal val keptKeyHeld: Boolean get() = keptKey != null

    /** The digests the records of the kept opens hold, as copies. */
    internal val heldKeptDigests: List<ByteArray> get() = keptOpens.values.flatMap { o -> o.digests.values.map { it.copyOf() } }

    private fun keptDigest(value: String): ByteArray {
        val key = keptKey ?: crypto.randomBytes(32).also { keptKey = it }
        val bytes = value.encodeToByteArray()
        try {
            return crypto.hmacSha256(key, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun secretOf(doc: ItemDoc, field: SecretField): String? = when (field) {
        SecretField.PASSWORD -> doc.login?.password
        SecretField.NOTES -> doc.notes
        SecretField.TOTP_SECRET -> doc.login?.totp
        SecretField.CARD_NUMBER -> doc.card?.number
        SecretField.CARD_CODE -> doc.card?.securityCode
    }

    /**
     * The live item [itemId] of [type], opened whole inside the content for a kept form; null when closed, gone, held or
     * of another kind. Nothing of it is revealed: no use is recorded, no secret goes into the form.
     */
    private fun keptItem(itemId: String, type: String): VaultItem? = if (closed) null else source.open(itemId)?.takeIf { it.doc.type == type }

    /** [item]'s fields of [fields] that hold a value, recorded as one open with their digests: the open's id and the fields. */
    private fun recordOpen(item: VaultItem, fields: List<SecretField>): Pair<String, Set<SecretField>> {
        val held = fields.filterTo(LinkedHashSet()) { !secretOf(item.doc, it).isNullOrEmpty() }
        val openId = freshId(crypto)
        keptOpens[openId] = KeptOpen(item.itemId, item.rev, held.associateWith { keptDigest(secretOf(item.doc, it).orEmpty()) })
        return openId to held
    }

    override fun keptLoginForm(itemId: String): LoginInput? {
        val item = keptItem(itemId, "login") ?: return null
        val doc = item.doc
        val (openId, held) = recordOpen(item, listOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET))
        return LoginInput(doc.name, doc.login?.username.orEmpty(), "", doc.login?.uris.orEmpty(), "", "", doc.favorite).keptAt(itemId, item.rev, held, openId)
    }

    override fun keptCardForm(itemId: String): CardInput? {
        val item = keptItem(itemId, "card") ?: return null
        val c = item.doc.card ?: return null
        val (openId, held) = recordOpen(item, listOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE, SecretField.NOTES))
        return CardInput(item.doc.name, c.cardholderName.orEmpty(), "", c.expMonth.orEmpty(), c.expYear.orEmpty(), "", c.postalCode.orEmpty(), "", item.doc.favorite)
            .keptAt(itemId, item.rev, held, openId)
    }

    override fun keptNoteForm(itemId: String): NoteInput? {
        val item = keptItem(itemId, "note") ?: return null
        val (openId, held) = recordOpen(item, listOf(SecretField.NOTES))
        return NoteInput(item.doc.name, "", item.doc.favorite).keptAt(itemId, item.rev, held, openId)
    }

    /**
     * Before anything is opened, for a save with kept fields [kept]: [ActionResult.Failed] for a new item, for another item
     * than the form's, for a form no kept-form factory handed out ([openId] null), for a kept field the save fills or that
     * is not one of the form's kind ([typed]) or not recorded at its open; null when it may go on.
     */
    private fun keptBinding(itemId: String?, openedItemId: String?, openedRev: Long?, openId: String?, kept: Set<SecretField>, typed: Map<SecretField, String>): ActionResult? {
        if (kept.isEmpty()) return null
        val failed = ActionResult.Failed(ContentCopy.SAVE_FAILED)
        if (itemId == null || itemId != openedItemId || openedRev == null || openId == null) return failed
        if (kept.any { typed[it]?.isEmpty() != true }) return failed
        // No record (a save dropped it, a close wiped it): judged by [keptChanged] as a value not vouched for.
        val open = keptOpens[openId] ?: return null
        if (open.itemId != itemId || open.rev != openedRev || kept.any { it !in open.digests }) return failed
        return null
    }

    /**
     * With the item [existing] opened for the save: the existing "changed elsewhere" refusal when a kept field's value is
     * not the one it held at the open, or no record of the open is held; null when every kept value is as it was. The
     * values are judged, each in constant time: an edit not yet sent leaves the revision as it was, and a revision that
     * moved with every kept value as it was is no refusal.
     */
    private fun keptChanged(openId: String?, kept: Set<SecretField>, existing: VaultItem?): ActionResult? {
        if (kept.isEmpty()) return null
        val open = openId?.let { keptOpens[it] }
        val doc = existing?.doc
        val same = open != null && doc != null && !closed && kept.map { f ->
            val now = secretOf(doc, f)?.takeIf { it.isNotEmpty() }?.let(::keptDigest)
            val then = open.digests[f]
            try {
                now != null && then != null && Bytes.ctEquals(now, then)
            } finally {
                now?.fill(0)
            }
        }.all { it }
        return if (same) null else ActionResult.Failed(ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE))
    }

    /** A save of the open [openId] went through: its record goes. */
    private fun dropOpen(openId: String?) {
        openId?.let { keptOpens.remove(it)?.wipe() }
    }

    /** The one reader the engine's ask hands values from ([Asked]). */
    internal val asked = Asked()

    /**
     * The engine's ask ([ContentGate]): each road of this content that hands out a secret's value answers only while it
     * passes (an export's files only under that export's own yes) and reads through [asked]. The engine sets its ask on
     * every content it builds, and [FakeVaultContent] its own open gate. Without a gate the content fails closed: no road
     * hands out a value (no show, no fill, no file, no export's file).
     */
    internal var gate: ContentGate? = null

    private fun passes(use: SecretUse): Boolean = gate?.passes(use) ?: false

    /**
     * The one reader of a secret's value: the engine's ask hands values from it at its yes or inside its grace, and this
     * content's roads only while [gate] passes. It reads through the content's opening point, null when the vault is
     * closed or the item, field, version or save is gone.
     */
    internal inner class Asked {
        fun secret(itemId: String, field: SecretField): String? {
            val doc = doc(itemId) ?: return null
            return secretOf(doc, field)?.ifEmpty { null }?.also { used(itemId) }
        }

        fun previousPassword(itemId: String, index: Int): String? =
            history(itemId).getOrNull(index)?.password?.ifEmpty { null }?.also { used(itemId) }

        /** The current code of the stored key; null when none is stored or it makes no code. */
        fun code(itemId: String): OneTimeCode? {
            val uri = doc(itemId)?.login?.totp?.ifEmpty { null } ?: return null
            return try {
                val config = Totp.parseUri(Totp.normalize(uri))
                val nowSeconds = wallMs() / 1000
                val period = config.periodSeconds
                OneTimeCode(Totp.code(crypto, config, nowSeconds), (period - (nowSeconds % period)).toInt(), period)
            } catch (e: Exception) {
                null // a stored key this app cannot read shows no code, as before
            }
        }

        /** The current code, or [OneTimeCodeAnswer.Unreadable] when the stored key makes none; null when no key is stored. */
        fun oneTimeCode(itemId: String): OneTimeCodeAnswer? {
            if (closed || doc(itemId)?.login?.totp.isNullOrEmpty()) return null
            return code(itemId)?.let { OneTimeCodeAnswer.Code(it) } ?: OneTimeCodeAnswer.Unreadable
        }

        fun historyPassword(itemId: String, rev: Long): String? = if (closed) null else wholeVersion(itemId, rev)?.login?.password?.ifEmpty { null }

        fun pendingSavePassword(saveId: String): String? = if (closed) null else saves?.password(saveId)

        /** A login's values for a fill; [recorded]: the read is a pick, recorded as a use. */
        fun fillCredential(itemId: String, recorded: Boolean): FillCredential? =
            FillRules.credential(fillItem(itemId))?.also { if (recorded) used(itemId) }

        /** One field of a card for a fill; [recorded]: the read is a pick, recorded as a use. */
        fun cardField(itemId: String, field: String, recorded: Boolean): String? =
            FillRules.cardField(fillItem(itemId), field)?.also { if (recorded) used(itemId) }

        /**
         * A card's values for a fill, whole: each field the app fills, read as [cardField] reads it ("name", "number",
         * "expMonth", "expYear", "cvv", "postal"); null when [itemId] is no card or has none of them. [recorded]: the read
         * is a pick, recorded as one use.
         */
        fun fillCard(itemId: String, recorded: Boolean): CardData? {
            val item = fillItem(itemId)
            val field = listOf("name", "number", "expMonth", "expYear", "cvv", "postal").associateWith { FillRules.cardField(item, it) }
            if (field.values.all { it == null }) return null
            return CardData(
                cardholderName = field["name"],
                number = field["number"],
                expMonth = field["expMonth"],
                expYear = field["expYear"],
                securityCode = field["cvv"],
                postalCode = field["postal"],
            ).also { if (recorded) used(itemId) }
        }

        suspend fun attachment(itemId: String, attachmentId: String): AttachmentContent = openAttachment(itemId, attachmentId)

        fun csv(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
            if (closed) return null
            val f = ports.csvFile(acknowledged, plaintextAcknowledged)
            publish()
            return f
        }

        suspend fun backup(passphrase: String, confirm: String): ExportFile? = makeBackup(passphrase, confirm)
    }

    override fun revealSecret(itemId: String, field: SecretField): String? =
        if (passes(SecretUse.SHOW)) asked.secret(itemId, field) else null

    /**
     * The newest [ContentSaves.HISTORY_MAX] earlier passwords, newest first: what this app ever keeps. A longer history
     * (another writer's, perhaps hostile) is read no further.
     */
    private fun history(itemId: String) = doc(itemId)?.login?.passwordHistory.orEmpty().takeLast(ContentSaves.HISTORY_MAX).reversed()

    override fun passwordHistory(itemId: String): List<Long> = history(itemId).map { it.retiredAt }

    override fun previousPassword(itemId: String, index: Int): String? =
        if (passes(SecretUse.SHOW)) asked.previousPassword(itemId, index) else null

    /** When this unlock last recorded a use of each item ([used]). */
    private val usedAt = HashMap<String, Long>()

    /**
     * A use of [itemId] (spec 02 §8.2), recorded once here for every platform: a login or card released to a fill, or a
     * secret the person revealed or copied. A release of the same item within [USE_WINDOW_MS] of the last recorded one
     * is the same use (a card fill asks for each field; a reveal is often followed by a copy). Health shows it at once;
     * the session batches and sends it ([ContentHost.recordUse]).
     */
    private fun used(itemId: String, atMs: Long? = null) {
        if (closed) return
        val now = wallMs()
        // A pick the platform reports later is recorded at its own time; never after now (the ledger keeps the larger).
        val at = atMs?.coerceAtMost(now) ?: now
        val last = usedAt[itemId]
        if (last != null && (if (at >= last) at - last else last - at) < USE_WINDOW_MS) return
        usedAt[itemId] = if (last == null) at else maxOf(last, at)
        healthPart.used(itemId, at)
        host.recordUse(itemId, at)
    }

    override fun oneTimeCode(itemId: String): OneTimeCode? = if (passes(SecretUse.SHOW)) asked.code(itemId) else null

    override fun generatePassword(settings: GeneratorSettings): String {
        val options = GeneratorOptions(settings.length, settings.lower, settings.upper, settings.digits, settings.symbols, settings.avoidAmbiguous)
        return try {
            PasswordGenerator.generate(crypto, options)
        } catch (e: Exception) {
            // Settings no password can satisfy (every class off): the standard ones, at the asked length.
            PasswordGenerator.generate(crypto, GeneratorOptions(length = settings.length.coerceIn(8, 128)))
        }
    }

    // ---- the editors ----

    /** An editor's save asked for once a lock closed this content: its screen is going, so the next unlock says it. */
    private fun closedSave(name: String, itemId: String?): ActionResult? {
        if (!closed) return null
        if (name.isNotBlank()) unsaved.save(name, itemId ?: draft?.takeIf { it.itemId == null }?.newItemId)
        // That Save is told alone: the entry the lock noted for the same editor goes ([editorAtLock]).
        if (name.isNotBlank()) editorNoted?.takeIf { it.first == itemId }?.let { unsaved.forget(it.second) }
        return ActionResult.NotDone(null)
    }

    override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult = closedSave(input.name, itemId) ?: action {
        if (input.name.isBlank()) return@action ActionResult.Failed(ContentCopy.NAME_REQUIRED)
        val kept = input.keptFields
        val typed = mapOf(SecretField.PASSWORD to input.password, SecretField.NOTES to input.notes, SecretField.TOTP_SECRET to input.totp)
        keptBinding(itemId, input.openedItemId, input.openedRev, input.openId, kept, typed)?.let { return@action it }
        val totp = if (input.totp.isBlank()) "" else Totp.normalize(input.totp)
        if (totp.isNotEmpty() && runCatching { Totp.parseUri(totp) }.isFailure) return@action ActionResult.Failed(ContentCopy.TOTP_INVALID)
        val existing = itemId?.let { source.open(it) ?: return@action ActionResult.Failed(goneLine(it)) }
        keptChanged(input.openId, kept, existing)?.let { return@action it }
        // A copy of the existing document, never a rebuild: favorites, the password history, the passkey record (spec 08),
        // attachments and fields this client does not know survive the edit (spec 02 §3). A kept field stays as stored,
        // byte for byte: never reshaped, never read out.
        val base = existing?.doc ?: ItemDoc(type = "login", name = "")
        val doc = base.copy(
            name = input.name.trim(),
            notes = if (SecretField.NOTES in kept) base.notes else input.notes.ifBlank { null },
            favorite = input.favorite,
            login = (base.login ?: LoginData()).copy(
                username = input.username,
                password = if (SecretField.PASSWORD in kept) base.login?.password else input.password,
                uris = input.uris.map { it.trim() }.filter { it.isNotEmpty() },
                totp = if (SecretField.TOTP_SECRET in kept) base.login?.totp else totp.ifEmpty { null },
            ),
        )
        // A form from no editor ([LoginInput.fromNoEditor]) takes no open editor's files and keeps no save.
        write(
            itemId, existing, doc, vaultId, fromEditor = input.fromEditor,
            formRev = input.openedRev?.takeIf { itemId != null && input.openedItemId == itemId },
        ).also { if (it == ActionResult.Ok) dropOpen(input.openId) }
    }

    override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult = closedSave(input.name, itemId) ?: action {
        if (input.name.isBlank()) return@action ActionResult.Failed(ContentCopy.CARD_NAME_REQUIRED)
        val kept = input.keptFields
        val typed = mapOf(SecretField.CARD_NUMBER to input.number, SecretField.CARD_CODE to input.securityCode, SecretField.NOTES to input.notes)
        keptBinding(itemId, input.openedItemId, input.openedRev, input.openId, kept, typed)?.let { return@action it }
        val combined = if (input.expMonth.isNotBlank() && CardNormalize.padMonth(input.expMonth) == null && input.expYear.isBlank()) CardNormalize.parseExpiry(input.expMonth) else null
        val month = combined?.expMonth ?: CardNormalize.padMonth(input.expMonth)
        val year = combined?.expYear ?: CardNormalize.yearTo4(input.expYear)
        if ((input.expMonth.isNotBlank() && month == null) || (input.expYear.isNotBlank() && year == null)) return@action ActionResult.Failed(ContentCopy.CARD_EXPIRY_INVALID)
        val existing = itemId?.let { source.open(it) ?: return@action ActionResult.Failed(goneLine(it)) }
        if (existing != null && existing.doc.type != "card") return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        keptChanged(input.openId, kept, existing)?.let { return@action it }
        // No card number is longer than 19 digits (ISO/IEC 7812). A number already stored is kept as it is.
        val digits = CardNormalize.digitsOnly(input.number)
        if (digits.length > CARD_NUMBER_MAX_DIGITS && digits != existing?.doc?.card?.number) return@action ActionResult.Failed(ContentCopy.CARD_NUMBER_TOO_LONG)
        val base = existing?.doc ?: ItemDoc(type = "card", name = "", card = CardData())
        // A kept field stays as stored, byte for byte (a kept number keeps the brand worked out from it then).
        val doc = base.copy(
            name = input.name.trim(),
            notes = if (SecretField.NOTES in kept) base.notes else input.notes.ifBlank { null },
            favorite = input.favorite,
            card = (base.card ?: CardData()).copy(
                cardholderName = input.cardholder.trim().ifBlank { null },
                number = if (SecretField.CARD_NUMBER in kept) base.card?.number else digits.ifBlank { null },
                expMonth = month,
                expYear = year,
                securityCode = if (SecretField.CARD_CODE in kept) base.card?.securityCode else CardNormalize.digitsOnly(input.securityCode).ifBlank { null },
                postalCode = input.postalCode.trim().ifBlank { null },
                brand = if (SecretField.CARD_NUMBER in kept) base.card?.brand else CardNormalize.brand(input.number),
            ),
        )
        write(itemId, existing, doc, vaultId, formRev = input.openedRev?.takeIf { itemId != null && input.openedItemId == itemId })
            .also { if (it == ActionResult.Ok) dropOpen(input.openId) }
    }

    override fun cardNumberWarning(number: String): String? {
        val digits = CardNormalize.digitsOnly(number)
        return when {
            digits.length > CARD_NUMBER_MAX_DIGITS -> ContentCopy.CARD_NUMBER_TOO_LONG
            digits.length >= 12 && !CardNormalize.luhnValid(digits) -> ContentCopy.CARD_NUMBER_UNUSUAL
            else -> null
        }
    }

    override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult = closedSave(input.name, itemId) ?: action {
        if (input.name.isBlank()) return@action ActionResult.Failed(ContentCopy.NOTE_NAME_REQUIRED)
        val kept = input.keptFields
        keptBinding(itemId, input.openedItemId, input.openedRev, input.openId, kept, mapOf(SecretField.NOTES to input.text))?.let { return@action it }
        val existing = itemId?.let { source.open(it) ?: return@action ActionResult.Failed(goneLine(it)) }
        if (existing != null && existing.doc.type != "note") return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        keptChanged(input.openId, kept, existing)?.let { return@action it }
        val base = existing?.doc ?: ItemDoc(type = "note", name = "")
        // A kept body stays as stored, byte for byte, whitespace and all.
        val notes = if (SecretField.NOTES in kept) base.notes else input.text.ifBlank { null }
        val formRev = input.openedRev?.takeIf { itemId != null && input.openedItemId == itemId }
        write(itemId, existing, base.copy(name = input.name.trim(), notes = notes, favorite = input.favorite), vaultId, formRev = formRev)
            .also { if (it == ActionResult.Ok) dropOpen(input.openId) }
    }

    /**
     * The one save path of the editors. A new item goes to [vaultId] (a writable vault) or the personal vault; never to
     * a guessed one. An edit is sealed under the vault its editor opened on (INV-EDIT, spec 02 §7.2): [vaultId] when
     * the editor names it, else the vault the item is in now; an item that moved meanwhile is refused, never re-targeted.
     * A save that comes from no editor ([fromEditor] false: a passkey's) takes no open editor's files with it.
     * [mustReachServer]: the save is Ok only once the server took it; one that would wait in the queue fails instead
     * and leaves nothing waiting ([ContentSource.save]).
     *
     * An editor's save of an existing item goes from the revision the editor opened on: its draft's ([Draft.openedRev]),
     * or [formRev] (the revision its kept form was opened at) where that is older, since a needless conflict copy loses
     * nothing and a base too new loses a change. It is the put's base only where it differs from the revision held at
     * the save ([existing]): a change that reached this device since the opening then meets the server's conflict
     * handling, and the version the put displaces is kept as a conflict copy. A save with new files keeps it with its
     * record ([keepSave]).
     *
     * A save with new files uploads them before its put, and a sync may move the item while they go up. The item's
     * revision is read again once they are up, right before the engine's call, with nothing that suspends between that
     * read and the engine's own read of the item: where it moved since [existing] was read, the put goes from the older
     * of the opened revision and [existing]'s (the revision the document was built from), and no waiting put is folded
     * into it, so a change that came in while the files went up meets the conflict handling too. Where the item did not
     * move, before the save and while its files went up, no base is passed, and the engine folds the item's waiting puts
     * into this one as before. A save with no draft of its item, a new item and a save from no editor pass none.
     */
    private suspend fun write(
        itemId: String?,
        existing: VaultItem?,
        doc: ItemDoc,
        vaultId: String?,
        fromEditor: Boolean = true,
        mustReachServer: Boolean = false,
        formRev: Long? = null,
    ): ActionResult {
        if (source.halted) return ActionResult.Failed(stoppedLine)
        if (existing == null) newHomeRefusal(vaultId)?.let { return it }
        val key = itemId ?: if (fromEditor) NEW_ITEM else NEW_PASSKEY_LOGIN
        if (!saving.add(key)) return ActionResult.NotDone(null) // this editor's save runs already
        val d = if (fromEditor) draft?.takeIf { it.itemId == itemId } else null
        // The revision this editor opened on, as the put's base only where the item moved between the opening and the
        // save's read of it ([existing]); a move while the new files go up is read again before the engine's call.
        val openedBase = if (existing == null || d == null) null else listOfNotNull(d.openedRev, formRev).minOrNull()?.takeIf { it != existing.rev }
        try {
            val target = if (existing != null) vaultId ?: existing.vaultId else vaultId
            d?.saving = true
            val withFiles = if (d == null) doc else {
                // Files first (spec 02 §6): every new file goes up before the item that names it, under ids minted
                // once, so a retry converges on the uploads that landed.
                val home = target ?: source.personalVaultId ?: return ActionResult.Failed(ContentCopy.NO_PERSONAL_VAULT)
                if (d.uploadedTo != null && d.uploadedTo != home) d.rebind(crypto)
                d.uploadedTo = home
                val id = itemId ?: d.newItemId
                if (d.added.isNotEmpty()) keepSave(d, itemId, existing, doc, home, openedBase)?.let { return it }
                val pending = d.added.filter { it.id !in d.uploaded }
                var done = d.added.size - pending.size
                if (pending.isNotEmpty()) {
                    upload = UploadView(done, d.added.size)
                    publish()
                }
                for (ref in pending) {
                    // A copy goes to the transport: a lock while it sends wipes the draft's arrays ([close]), and the
                    // server must never hold, under this file's id, bytes that are not the ones sealed.
                    val r = source.uploadEncryptedAttachment(ref.id, id, home, d.sealed.getValue(ref.id).copyOf())
                    if (r is ItemResult.Failed) return writeFailed(r.why, ContentCopy.During.SAVE, home)
                    d.uploaded += ref.id
                    keptFileSentAt[ref.id] = wallMs()
                    upload = UploadView(++done, d.added.size)
                    publish()
                }
                doc.copy(attachments = doc.attachments.filter { it.id !in d.removed } + d.added)
            }
            val draftId = if (itemId == null) d?.newItemId else null
            val pendingBefore = source.pendingSyncItemIds()
            // A save with new files is kept ([keepSave]) and finished after the next unlock; any other is said there.
            var queuedHere = false
            // A save kept here goes under the change id written with it, so its record, taken again, never puts it twice.
            val changeId = if (d != null && d.added.isNotEmpty()) d.keptChange else null
            // Read again once the files are up: a sync while they went up may have moved the item past the revision the
            // document was built from, and a put from the revision held now would take this document over that change.
            // Moved: from the older of the opened revision and that one, never folded. Nothing suspends between this read
            // and the engine's own read of the item.
            val putBase = if (d != null && existing != null && itemId != null && source.item(itemId)?.rev != existing.rev) {
                listOfNotNull(d.openedRev, formRev, existing.rev).minOrNull()
            } else {
                openedBase
            }
            val r = notingUnkept(doc.name, itemId ?: draftId, kept = d?.keptId != null) {
                source.save(itemId, withFiles, target, emptyList(), null, draftId, putBase, { queuedHere = true }, changeId, mustReachServer)
            }
            // The copy closed for the policy's wipe while this save ran, with its change already in the copy's queue: the
            // policy's one try sends it, so it is not said as "not made" (it may or may not arrive; the notice tells). The
            // engine says whether it queued this save's change at all: one stopped before that is not made, also where
            // the item already had an earlier change waiting (which the item's ids alone cannot tell apart).
            if (r is ItemResult.Failed && r.why == ItemFailure.Halted && host.removingForPolicy() && queuedHere) {
                val now = source.pendingSyncItemIds()
                val id = itemId ?: draftId
                if (if (id != null) id in now else (now - pendingBefore).isNotEmpty()) return ActionResult.Failed(ContentCopy.IN_POLICY_ATTEMPT)
            }
            return when (r) {
                is ItemResult.Ok -> {
                    ContentCopy.kept(r.value.outcome)?.let { say(it, ContentNoticeKind.QUEUED) }
                    if (d != null) {
                        // The server has the item: the kept save and its files go. A change that waits in the durable
                        // queue has not landed: the save stays kept with its files until it has ([KeptSave.queuedAt]).
                        d.keptId?.let { if (r.value.outcome.waits) keepQueued(it) else kept.forget(it) }
                        d.keptId = null
                        d.keptChange = null
                        d.keptFiles.clear()
                    }
                    if (d != null && draft === d) {
                        // Sent: the encrypted bytes are let go, not zeroed, since a transport may still hold them.
                        d.sealed.clear()
                        // No app keeps its editor open after an Ok save: the draft goes with its editor, so no second Save needs its opened revision.
                        draft = null
                    }
                    ActionResult.Ok
                }
                is ItemResult.Failed -> writeFailed(r.why, ContentCopy.During.SAVE, target)
            }
        } finally {
            d?.saving = false
            upload = null
            saving.remove(key)
        }
    }

    /**
     * Keep the editor's save with its new files before anything is sent ([KeptSave]), so one a lock cuts short is
     * finished after the next unlock under the same ids ([resumeKeptSaves]), and a second Save of the same editor
     * replaces it. Each new file is set aside, encrypted as it already is. A failure answers what to say; null: kept.
     * [openedRev]: the revision the editor opened on where it differs from the one held now ([write]), kept as
     * [KeptSave.openedRev] beside the held one ([KeptSave.baseRev]) for the finish to put from.
     */
    private fun keepSave(d: Draft, itemId: String?, existing: VaultItem?, doc: ItemDoc, home: String, openedRev: Long?): ActionResult? {
        for (ref in d.added) {
            if (ref.id in d.keptFiles) continue
            val sealed = d.sealed[ref.id] ?: return ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE)
            if (!kept.putBlob(ref.id, sealed)) return ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE)
            d.keptFiles += ref.id
        }
        // What of its item waits in the queue now, refused or not: a row made later is told apart from these ([keptOlder]).
        val rows = itemId?.let { source.queueRowsOf(it) }.orEmpty()
        val keptId = d.keptId ?: freshId(crypto)
        // The other saves of its item kept to finish now: older than this one, whose landing does not make it the older.
        val earlier = if (itemId == null) emptyList() else when (val r = kept.load()) {
            is KeptRead.Read -> r.value.filter { it.newItemId == itemId && it.id != keptId }.map { it.id }
            KeptRead.Locked, KeptRead.Unreadable -> emptyList()
        }
        val save = KeptSave(
            id = keptId, itemId = itemId, newItemId = itemId ?: d.newItemId, vaultId = home,
            baseRev = existing?.rev ?: 0L, doc = doc.copy(attachments = doc.attachments.filter { it.id !in d.removed } + d.added),
            newFiles = d.added.map { it.id }, removedFiles = d.removed.toList(),
            before = rows.map { it.id }, beforeSeals = rows.mapNotNull { r -> r.sealed?.let(::sealDigest) },
            keptBefore = earlier,
            changeId = freshId(crypto),
            openedRev = openedRev,
        )
        when (kept.keep(save)) {
            ContentKeptSaves.Kept.KEPT -> Unit
            ContentKeptSaves.Kept.NOT_WRITTEN -> return ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE)
            ContentKeptSaves.Kept.UNREADABLE -> return ActionResult.Failed(ContentCopy.KEPT_SAVES_UNREADABLE)
        }
        d.keptId = save.id
        d.keptChange = save.changeId
        // Files an earlier try of this editor's save set aside and this one does not name (a vault changed: new ids).
        d.keptFiles.filter { it !in save.newFiles }.forEach {
            kept.dropBlob(it)
            d.keptFiles.remove(it)
        }
        return null
    }

    /** How finishing a kept save came out. */
    private sealed class KeptEnd {
        /**
         * Sent: only its new files went onto the item as it is now ([filesOnly]), and whether files it took off stayed.
         * [outcome] says whether the item's change reached the server or was kept in the durable queue to be sent later.
         */
        class Finished(val filesOnly: Boolean, val removalsNotKept: Boolean, val outcome: Written) : KeptEnd()

        class Failed(val why: ItemFailure) : KeptEnd()

        /** A file set aside for it is no longer on this device (or its record names a file it does not hold): it can never be sent as made. */
        data object FileMissing : KeptEnd()
    }

    /** The item's row as the server last served it to this device (never a change of it that waits in the queue). */
    private fun serverRow(itemId: String): SyncItem? = source.envelopes().firstOrNull { it.itemId == itemId }

    /**
     * The server has the item as [p] saves it: the item as the server holds it names every new file of it. A change that
     * only waits in the queue is not landed (the queue shows it, but the server may still refuse it).
     */
    private fun landed(p: KeptSave): Boolean = serverRow(p.newItemId)?.takeIf { !it.deleted }?.attachmentIds?.containsAll(p.newFiles) == true

    /**
     * A save whose change was handed to the durable queue ([KeptSave.queuedAt]) has landed: nothing of the item waits in
     * the queue any more, and the server holds it at a newer revision than when the change was queued (a later edit of the
     * person that took one of its files off counts: the item landed, as the person left it).
     */
    private fun queuedLanded(p: KeptSave, pending: Set<String>): Boolean {
        val at = p.queuedAt ?: return false
        if (p.newItemId in pending) return false
        val row = serverRow(p.newItemId) ?: return false
        return row.rev > at
    }

    /** The kept save [id]'s change was handed to the durable queue: it stays kept, with its files, until it has landed. */
    private fun keepQueued(id: String) {
        val p = (kept.load() as? KeptRead.Read)?.value?.firstOrNull { it.id == id } ?: return
        // Not written: it stays kept as it was, and is judged by its files ([landed]); nothing is lost either way.
        kept.keep(p.queued(serverRow(p.newItemId)?.rev ?: 0L))
    }

    /**
     * Before a drain of the queue ([io.silencelen.andvari.core.client.items.BeforeDrain]): the files of each kept save whose
     * change waits in it go up again, unless this unlock sent them a short while ago; the server removes an upload no
     * item names after a day, and would then refuse the change that names it. Uploading again what it still holds changes
     * nothing (the same id and bytes). A failure the drain would meet too stops it; any other is the change's to meet.
     */
    private suspend fun filesBeforeDrain(waitingPuts: Set<String>): ItemFailure? {
        if (closed) return null
        val all = (kept.load() as? KeptRead.Read)?.value ?: return null
        for (p in all) {
            // A save not handed to the queue yet sends its own files when it is finished: a waiting change of its item is
            // another's (an earlier save of it), and the file would go up twice.
            if (p.queuedAt == null || p.newItemId !in waitingPuts || p.newFiles.isEmpty() || landed(p)) continue
            for (id in p.newFiles) {
                val now = wallMs()
                val at = keptFileSentAt[id]
                if (at != null && now >= at && now - at < KEPT_FILE_RESEND_AFTER_MS) continue
                val sealed = (kept.blob(id) as? KeptRead.Read)?.value ?: continue
                when (val r = source.uploadEncryptedAttachment(id, p.newItemId, p.vaultId, sealed)) {
                    is ItemResult.Ok -> keptFileSentAt[id] = now
                    is ItemResult.Failed -> if (Written.keptFor(r.why) != null) return r.why
                }
                if (closed) return null
            }
        }
        return null
    }

    /**
     * After a sync (and before the kept saves are judged): a kept save whose change was handed to the queue, and which the
     * server then refused for good when a drain sent it ([ContentSource.takeRefusedForGood], judged as [givenUp] judges a
     * refusal), is let go with its files once, and said with the line that names what was lost. Never one whose item
     * still has a change waiting, or that the server holds with its files (a later change of it landed). A refusal of a
     * file the server no longer holds is not one of them: the files set aside here go up again when it is finished afresh.
     */
    private fun giveUpRefusedKeptSaves() {
        refusalSaid.clear()
        if (closed) return
        noteRefusedForGood()
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        if (all.none { it.refusal != null }) return
        val pending = source.pendingSyncItemIds()
        for (p in all) {
            val why = p.refusal?.failure() ?: continue
            // Not judged yet while its editor is open or a change of its item waits (a later save of the same item): the
            // refusal stays with its record, across a lock or a restart, until the save can be judged by it.
            if (draft?.keptId == p.id || p.newItemId in pending) continue
            val kept = landed(p) || !givenUp(why) ||
                (why is ItemFailure.Refused && why.code == io.silencelen.andvari.core.model.wire.WireErrors.UNKNOWN_ATTACHMENT)
            if (kept) {
                this.kept.keep(p.judged())
                continue
            }
            this.kept.forget(p.id)
            val line = ContentCopy.keptSaveGivenUp(p.doc.name.ifBlank { "An item" }, p.itemId == null, p.newFiles.size, ContentCopy.forFailure(why, ContentCopy.During.SAVE))
            say(line, ContentNoticeKind.KEPT_SAVE)
            if (line !in refusalSaid) refusalSaid += line
        }
    }

    /**
     * The refusals for good the engine holds ([ContentSource.takeRefusedForGood]) are taken, after every write and every
     * sync, and each is written with the record of every kept save of its item whose change waited in the queue then
     * ([KeptSave.refusal]), so that a lock or a restart before the save is judged loses nothing. A refusal stays in this
     * content's memory ([refusedUnjudged]) while the records cannot be read or written, and is written at the next chance;
     * one whose item has no such kept save goes. A kept save of the item made after the refusal was taken is not judged
     * by it. One that was already waiting when it was taken is, even where the refused change was not its own: a later
     * save whose change landed, from which a later edit took its own file off before the next sync, is then said as given
     * up rather than going silently (on the safe side).
     */
    private fun noteRefusedForGood() {
        if (closed) return
        refusedUnjudged.putAll(source.takeRefusedForGood())
        if (refusedUnjudged.isEmpty()) return
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        for (p in all) {
            if (p.queuedAt == null) continue
            val marked = refusedUnjudged[p.newItemId]?.let(p::refusedWith) ?: continue
            if (kept.keep(marked) != ContentKeptSaves.Kept.KEPT) return
        }
        refusedUnjudged.clear()
    }

    /** Refusals for good taken from the engine and not yet written with their kept saves ([noteRefusedForGood]). */
    private val refusedUnjudged = LinkedHashMap<String, ItemFailure>()

    /**
     * The lines of the kept saves this sync's [giveUpRefusedKeptSaves] gave up, in the order they were given up: the last
     * line of the finish that follows names them, and a line that a save is done never covers them.
     */
    private val refusalSaid = ArrayList<String>()

    /** After a sync: a kept save whose queued change has landed goes, with its files ([queuedLanded]). */
    private fun settleQueuedKeptSaves() {
        if (closed) return
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        if (all.none { it.queuedAt != null }) return
        val pending = source.pendingSyncItemIds()
        for (p in all) if (draft?.keptId != p.id && queuedLanded(p, pending)) kept.forget(p.id)
    }

    /** The person deleted [itemId]: a save kept for it is let go with its files, and never brings the item back. */
    private fun keptItemDeleted(itemId: String) {
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        for (p in all) if (p.newItemId == itemId && draft?.keptId != p.id) kept.forget(p.id)
    }

    /**
     * Whether [p] is older than what happened to its item since it was kept ([current]: the item as this device holds it),
     * judged alike by [finishKept], [keptChange] and [keptForBackup]: a row of its item made after it was kept is in the
     * queue, refused or not; or the item's revision moved by something other than a row that was there before it. A row
     * that was there before it is older than the save, which is then the later one. A record of a build before
     * [KeptSave.before] reads as before: any change of its item that waits, or a revision moved, makes the save the older.
     */
    private fun keptOlder(p: KeptSave, current: VaultItem?): Boolean {
        val itemId = p.itemId
        if (current == null || itemId == null) return false
        val before = p.before ?: return current.rev != p.baseRev || itemId in source.pendingSyncItemIds()
        if (source.queueRowsOf(itemId).any { it.id !in before }) return true
        return current.rev != p.baseRev && !movedByBefore(p)
    }

    /** The server holds [p]'s item as one of the rows that waited before [p] put it ([KeptSave.beforeSeals]). */
    private fun movedByBefore(p: KeptSave): Boolean {
        if (p.beforeSeals.isEmpty()) return false
        val sealed = serverRow(p.newItemId)?.blob ?: return false
        return sealDigest(sealed) in p.beforeSeals
    }

    /**
     * A row that waited in the queue was sealed again under its own change id, with a new envelope ([from] the one it
     * carried, [to] the one it carries now): each kept save that holds [from]'s digest among its [KeptSave.beforeSeals]
     * takes [to]'s too, so that the row, waiting or landed, is still one that waited before it ([movedByBefore]). A
     * record that cannot be read or written leaves the save as it was.
     */
    private fun carrySealedAgain(from: String, to: String) {
        if (closed) return
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        val old = sealDigest(from)
        val new = sealDigest(to)
        for (p in all) if (old in p.beforeSeals && new !in p.beforeSeals) kept.keep(p.afterSealedAgain(new))
    }

    /**
     * [p] landed: each other kept save of its item that was kept after it ([KeptSave.keptBefore]), and is among [to]
     * where that is given, takes the digest of the row [p] itself put ([sealed]: the envelope the device sealed and sent,
     * [SavedItem.sealed]) among its [KeptSave.beforeSeals], and stays the later one while the server holds the item so.
     * Never the row the device holds after the pull that follows the write: a change of another device that pull brought
     * in makes those saves the older ones. No envelope, or a record that cannot be written, leaves them the older ones.
     */
    private fun landedBefore(p: KeptSave, sealed: String?, to: Set<String>? = null) {
        if (sealed == null) return
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        val seal = sealDigest(sealed)
        for (q in all) {
            if (q.id == p.id || q.keptBefore?.contains(p.id) != true || (to != null && q.id !in to) || seal in q.beforeSeals) continue
            kept.keep(q.afterLanding(seal))
        }
    }

    /**
     * [p]'s change was handed to the durable queue: each other kept save of its item that was kept after it, and is among
     * [to] where that is given (the same saves as [landedBefore]), takes the row that change's put made ([saved]'s
     * [SavedItem.queued], as the put itself says it) among its [KeptSave.before], and the digest of the envelope it
     * carries among its [KeptSave.beforeSeals]: the person's own earlier save, waiting or landed later, does not make
     * those saves the older ones. Any other row of the item, an edit queued while the put ran included, is not taken for
     * it. A put that made no row passes nothing on. A record of a build before [KeptSave.before] reads as before.
     */
    private fun queuedBefore(p: KeptSave, saved: SavedItem, to: Set<String>? = null) {
        if (p.itemId == null) return
        val made = listOfNotNull(saved.queued?.let { io.silencelen.andvari.core.client.items.QueueRow(it, saved.queuedSealed) })
        if (made.isEmpty()) return
        val all = (kept.load() as? KeptRead.Read)?.value ?: return
        for (q in all) {
            if (q.id == p.id || q.keptBefore?.contains(p.id) != true || (to != null && q.id !in to)) continue
            val before = q.before ?: continue
            val rows = made.map { it.id }.filter { it !in before }
            val seals = made.mapNotNull { r -> r.sealed?.let(::sealDigest) }.filter { it !in q.beforeSeals }
            if (rows.isEmpty() && seals.isEmpty()) continue
            kept.keep(q.afterQueued(rows, seals))
        }
    }

    /**
     * The kept saves of [p]'s item kept after it that are not older than what happened to the item since ([keptOlder],
     * with [current] as the device holds it now): those that a files-only landing of [p] passes its seal on to. One that
     * is already the older one (another device's change is held) stays so.
     */
    private fun keptAfterAndLater(p: KeptSave, current: VaultItem): Set<String> {
        val all = (kept.load() as? KeptRead.Read)?.value ?: return emptySet()
        return all.filter { q -> q.id != p.id && q.keptBefore?.contains(p.id) == true && !keptOlder(q, current) }.mapTo(HashSet()) { it.id }
    }

    private fun sealDigest(sealed: String): String = Bytes.toHexLower(crypto.sha256(sealed.encodeToByteArray()))

    /**
     * Finish a save a lock cut short, after a sync: its new files go up under their ids, then the item. A save older than
     * what happened since ([keptOlder]) adds only its new files to the item as it is now; nothing else of it is applied,
     * the files it took off included.
     *
     * Older or not is judged by the revision held when it was kept ([KeptSave.baseRev]). The put of a later one goes from
     * the revision its editor opened on where the record holds one ([KeptSave.openedRev]: a change reached this device
     * between the opening and the save), so the server meets that change as a conflict and keeps it as a conflict copy;
     * otherwise as before.
     */
    private suspend fun finishKept(kept0: KeptSave): KeptEnd {
        // Its change id is written with it before anything is sent: one of a build before it gets one now, and waits for
        // a later try where it cannot be written (sent under an id the record does not hold, it could land twice).
        val p = if (kept0.changeId != null) kept0 else kept0.withChange(freshId(crypto)).takeIf { kept.keep(it) == ContentKeptSaves.Kept.KEPT }
            ?: return KeptEnd.Failed(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT))
        val refs = p.doc.attachments.associateBy { it.id }
        if (!landed(p)) {
            for (id in p.newFiles) {
                if (refs[id] == null) return KeptEnd.FileMissing
                val sealed = when (val b = kept.blob(id)) {
                    is KeptRead.Read -> b.value ?: return KeptEnd.FileMissing
                    // A file that could not be read now is not a file gone: the save waits (never given up for it).
                    KeptRead.Locked, KeptRead.Unreadable -> return KeptEnd.Failed(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT))
                }
                // Let go, not zeroed, once sent: it is encrypted, and a transport may still hold it.
                val r = source.uploadEncryptedAttachment(id, p.newItemId, p.vaultId, sealed)
                if (r is ItemResult.Failed) return KeptEnd.Failed(r.why)
                keptFileSentAt[id] = wallMs()
                if (closed) return KeptEnd.Failed(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT))
            }
        }
        if (landed(p)) return KeptEnd.Finished(filesOnly = false, removalsNotKept = false, outcome = Written.APPLIED)
        val current = p.itemId?.let { source.open(it) }
        val waiting = p.itemId != null && p.itemId in source.pendingSyncItemIds()
        return if (current != null && keptOlder(p, current)) {
            val added = p.doc.attachments.filter { it.id in p.newFiles }
            val files = current.doc.attachments.filter { it.id !in p.newFiles } + added
            val removalsNotKept = current.doc.attachments.any { it.id in p.removedFiles }
            // Judged before this put: the saves kept after it that are the later ones over the item as it is now.
            val later = keptAfterAndLater(p, current)
            when (val r = source.save(p.itemId, current.doc.copy(attachments = files), p.vaultId, emptyList(), null, null, null, null, p.changeId)) {
                // An earlier send of it landed (the server answered its change id from what it holds): done, as it landed.
                is ItemResult.Ok -> if (r.value.earlier) KeptEnd.Finished(filesOnly = false, removalsNotKept = false, outcome = Written.APPLIED) else {
                    // Landing with its files only, or waiting in the queue so, does not make the saves kept after it the older ones.
                    if (r.value.outcome == Written.APPLIED) landedBefore(p, r.value.sealed, later) else queuedBefore(p, r.value, later)
                    KeptEnd.Finished(filesOnly = true, removalsNotKept = removalsNotKept, outcome = r.value.outcome)
                }
                is ItemResult.Failed -> KeptEnd.Failed(r.why)
            }
        } else {
            // The later one: over the rows that waited before it (folded into this put), or over the revision one of them
            // moved the item to; from the revision it was edited from otherwise. From the revision its editor opened on
            // wherever the record holds one: a needless conflict copy loses nothing, a base too new loses a change.
            val moved = current != null && current.rev != p.baseRev
            // Moved, or waiting in the queue, by a change made before it: the files that change put on the item and this
            // save did not take off stay (an earlier save kept to finish, whose files this save's editor never saw).
            val doc = finishedDoc(p, current, older = false, keepHeld = overHeldChange(p, current))
            val r = source.save(
                p.itemId, doc, p.vaultId, emptyList(), null, if (p.itemId == null) p.newItemId else null,
                p.openedRev ?: if (p.itemId != null && !waiting && !moved) p.baseRev else null, null, p.changeId,
            )
            when (r) {
                is ItemResult.Ok -> if (r.value.earlier) KeptEnd.Finished(filesOnly = false, removalsNotKept = false, outcome = Written.APPLIED) else {
                    if (r.value.outcome == Written.APPLIED) landedBefore(p, r.value.sealed) else queuedBefore(p, r.value)
                    KeptEnd.Finished(filesOnly = false, removalsNotKept = false, outcome = r.value.outcome)
                }
                is ItemResult.Failed -> KeptEnd.Failed(r.why)
            }
        }
    }

    /**
     * After this unlock's first sync: the saves with files a lock cut short are finished under the ids they were given.
     * One the server refuses for good is let go and said; one that still cannot get through stays for the next unlock.
     * Files set aside for an editor the app was closed in go. Nothing is decided while the account is locked.
     */
    private suspend fun resumeKeptSaves() {
        if (keptResumed || closed) return
        keptResumed = true
        val all = when (val r = kept.load()) {
            is KeptRead.Read -> r.value
            KeptRead.Locked -> return
            KeptRead.Unreadable -> {
                // Unknown, never empty: nothing is finished, forgotten or swept; the next sync reads again.
                keptResumed = false
                say(ContentCopy.KEPT_SAVES_UNREADABLE, ContentNoticeKind.RECORDS)
                return
            }
        }
        kept.sweep(draft?.added?.mapTo(HashSet()) { it.id }.orEmpty())
        if (all.isEmpty() || source.halted) return
        var done = 0
        // The line of each save of this finish whose content was not kept or that was given up, in the order they ended,
        // each line once: the saves given up by a refusal at this same sync first.
        val lost = ArrayList<String>(refusalSaid)
        val lostBefore = lost.size
        fun lose(line: String) { if (line !in lost) lost += line }
        for (read in all) {
            if (closed) return
            // As kept now: an earlier save of its item that landed in this loop may have added to it ([landedBefore]).
            val p = (kept.load() as? KeptRead.Read)?.value?.let { now -> now.firstOrNull { it.id == read.id } ?: continue } ?: read
            if (draft?.keptId == p.id) continue // its editor is open: its own Save finishes it
            val name = p.doc.name.ifBlank { "An item" }
            if (p.queuedAt != null) {
                val pending = source.pendingSyncItemIds()
                if (queuedLanded(p, pending)) {
                    // Its change waited in the queue and has landed now: the save is done.
                    kept.forget(p.id)
                    done++
                    continue
                }
                if (p.newItemId in pending) {
                    // Still waiting (a vault this device cannot send to now): kept, with its files, for a later sync.
                    say(ContentCopy.savedLater(name), ContentNoticeKind.KEPT_SAVE)
                    continue
                }
                // Nothing of it waits any more, and the server does not hold it: finished afresh, as kept.
            }
            when (val r = finishKept(p)) {
                is KeptEnd.Finished -> {
                    if (closed) return
                    val waits = ContentCopy.kept(r.outcome)
                    if (waits != null) {
                        // Its files are on the server and its change waits in the durable queue: not "done". The save
                        // stays kept with its files until the item has landed, and the line says when it goes.
                        kept.keep(p.queued(serverRow(p.newItemId)?.rev ?: 0L))
                        say(waits, ContentNoticeKind.KEPT_SAVE)
                        // Handed to the queue with its files only: its content is not kept, said as for one answered.
                        if (r.filesOnly) lose(ContentCopy.filesOnly(name, r.removalsNotKept))
                    } else {
                        kept.forget(p.id)
                        if (r.filesOnly) lose(ContentCopy.filesOnly(name, r.removalsNotKept))
                        done++
                    }
                }
                KeptEnd.FileMissing -> {
                    if (closed) return
                    kept.forget(p.id)
                    val line = ContentCopy.keptSaveGivenUp(name, p.itemId == null, p.newFiles.size, ContentCopy.KEPT_FILE_NOT_ON_DEVICE)
                    say(line, ContentNoticeKind.KEPT_SAVE)
                    lose(line)
                }
                is KeptEnd.Failed -> {
                    if (closed) return
                    if (givenUp(r.why)) {
                        kept.forget(p.id)
                        val line = ContentCopy.keptSaveGivenUp(name, p.itemId == null, p.newFiles.size, ContentCopy.forFailure(r.why, ContentCopy.During.SAVE))
                        say(line, ContentNoticeKind.KEPT_SAVE)
                        lose(line)
                    } else {
                        say(ContentCopy.savedLater(name, r.why), ContentNoticeKind.KEPT_SAVE)
                    }
                }
            }
        }
        // The last line names every save of this finish whose content was not kept and every save given up (a refusal at
        // this same sync's included), joined in the order they ended: "done" never covers a save that was lost.
        if (done > 0 || lost.size > lostBefore) {
            say(
                when {
                    lost.isNotEmpty() -> lost.joinToString(" ")
                    done == 1 -> ContentCopy.KEPT_SAVE_DONE
                    else -> "$done ${ContentCopy.KEPT_SAVES_DONE}"
                },
                ContentNoticeKind.KEPT_SAVE,
            )
        }
    }

    /**
     * A failure no later try gets past: the server refused the change itself for good, or what the save needs is gone.
     * Never an answer that passes: the session the server ended (`401`: the account's next session finishes it, as the
     * older controller does), a request that timed out (`408`), too many requests (`429`), a fault of the server, no
     * answer, or a vault closed for writing while a change of it waits (the mark is cleared when that change settles,
     * and a vault that is then gone refuses as not open).
     */
    private fun givenUp(why: ItemFailure): Boolean = when (why) {
        is ItemFailure.NotAllowed -> why.reason != ItemRefusal.VAULT_CLOSED_FOR_WRITING
        is ItemFailure.Denied, is ItemFailure.Corrupt -> true
        // [Written.keptFor] names the refusals for now (the session's end, too many requests, a fault of the server).
        is ItemFailure.Refused -> Written.keptFor(why) == null && why.status in 400..499 && why.status != 408
        else -> false
    }

    /**
     * The files of the item an editor has open: the kept files it takes off, and the files it adds, each encrypted
     * under a key of its own as it is added (its plaintext zeroed then) and held, encrypted, in memory until the save.
     * A new item's id is minted when its editor opens, so every try of its save uses it. It lives while the editor is
     * open, never across a lock.
     *
     * [openedRev] is the revision of the item as this device held it when the editor opened ([openAttachmentDraft]): the
     * revision of the values the editor shows. Null for a new item, or an item this device did not hold then. The
     * editor's save goes from it where the item moved since ([write]): a put from the revision held at the save would
     * take the values the editor read at its opening over a change that reached this device meanwhile, with no conflict
     * for the server to meet and no copy kept.
     */
    private class Draft(val itemId: String?, val newItemId: String, val openedRev: Long?) {
        val removed = LinkedHashSet<String>()
        val added = ArrayList<AttachmentRef>()
        val sealed = HashMap<String, ByteArray>()
        val uploaded = HashSet<String>()

        /** The save this editor kept and has not finished ([KeptSave.id]), and the files set aside for it. */
        var keptId: String? = null

        /** The change id of the save this editor kept last ([KeptSave.changeId]): its put goes under it. */
        var keptChange: String? = null
        val keptFiles = LinkedHashSet<String>()

        /** The vault the uploads went to; a save into another vault sends them again under fresh ids. */
        var uploadedTo: String? = null
        var saving = false

        /** The editor holds work not saved yet ([editorUnsaved]): a lock that closes it notes it ([editorAtLock]). */
        var unsaved = false

        fun rebind(crypto: CryptoProvider) {
            for (i in added.indices) {
                val old = added[i]
                val fresh = freshId(crypto)
                sealed[fresh] = sealed.remove(old.id)!!
                added[i] = old.copy(id = fresh)
            }
            uploaded.clear()
        }

        fun wipe() {
            sealed.values.forEach { it.fill(0) }
            sealed.clear()
        }
    }

    // ---- attachments ----

    override fun attachmentLimits(): AttachmentLimitsView = limits()

    private fun keptFiles(d: Draft): List<AttachmentRef> = d.itemId?.let { source.item(it)?.doc?.attachments }.orEmpty().filter { it.id !in d.removed }

    private fun draftView(d: Draft): AttachmentDraftView {
        val kept = keptFiles(d)
        return AttachmentDraftView(
            kept = kept.map(::attachmentView),
            added = d.added.map(::attachmentView),
            totalBytes = kept.sumOf { it.size } + d.added.sumOf { it.size },
            limits = limits(),
        )
    }

    private fun attachmentView(ref: AttachmentRef) = AttachmentView(ref.id, AttachmentRules.safeFileName(ref.name), ref.size)

    /**
     * An editor opened. Its draft ([Draft]) also records the revision of its item as this device holds it now
     * ([Draft.openedRev]; null for a new item): the revision the editor's save goes from where the item moves before the
     * save ([write]). Every app calls this as its editor opens, so no app passes a revision of its own.
     */
    override fun openAttachmentDraft(itemId: String?) {
        if (closed) return
        draft?.takeIf { !it.saving }?.let(::giveUp)
        draft = Draft(itemId, itemId ?: freshId(crypto), itemId?.let { source.item(it)?.rev })
        publish()
    }

    override fun closeAttachmentDraft() {
        // A save that runs keeps its files until it is done; it wipes nothing it still needs.
        draft?.takeIf { !it.saving }?.let(::giveUp)
        draft = null
        publish()
    }

    /** The open editor's mark ([Draft.unsaved]); a new editor starts without one, and a kept Save lets its editor go. */
    override fun editorUnsaved(unsaved: Boolean) {
        if (closed) return
        draft?.unsaved = unsaved
    }

    /**
     * A lock closes this content now (only the lock's road calls this, before [close]): an open editor that holds work
     * not saved yet ([editorUnsaved]) is noted for the next unlock to say, once. An existing item's editor as
     * [LockCutKind.EDIT] with the item's name as this content holds it (never a name from the app), a new item's as
     * [LockCutKind.ADDING] with none. An editor whose save runs now is left to that save: kept, it needs no word, and
     * one the lock overtakes is noted by the save itself ([notingUnkept]). Only the kind, a count and that name are
     * noted; never a value, a password or a file. Never throws.
     */
    internal fun editorAtLock() {
        val d = draft ?: return
        if (closed || !d.unsaved || d.saving) return
        d.unsaved = false
        val itemId = d.itemId
        val cut = if (itemId == null) {
            unsaved.editor(LockCutKind.ADDING, "")
        } else {
            unsaved.editor(LockCutKind.EDIT, runCatching { source.item(itemId)?.doc?.name }.getOrNull().orEmpty())
        }
        editorNoted = itemId to cut
    }

    /** The editor [editorAtLock] noted, by its item (null: a new item): a Save of it pressed as the lock came is told alone. */
    private var editorNoted: Pair<String?, LockCut>? = null

    /**
     * The person closed an editor: a save of it that did not finish is given up (the editor is where it is tried
     * again), with the files set aside for it. Only a lock keeps it, for the next unlock.
     */
    private fun giveUp(d: Draft) {
        // A kept save that could not be forgotten (its record unreadable now) keeps its files: a record must never name
        // files that are gone, and the next unlock finishes it as kept.
        val forgotten = d.keptId?.let(kept::forget) ?: true
        if (forgotten) d.keptFiles.forEach(kept::dropBlob)
        d.keptId = null
        d.keptFiles.clear()
        d.wipe()
    }

    override suspend fun addAttachment(name: String, bytes: ByteArray): ActionResult {
        try {
            return action {
                val d = draft?.takeIf { !it.saving } ?: return@action ActionResult.NotDone(null)
                val held = keptFiles(d).sumOf { it.size } + d.added.sumOf { it.size }
                AttachmentRules.refusal(bytes.size.toLong(), held, limits())?.let { return@action ActionResult.Failed(it) }
                val key = crypto.randomBytes(32)
                val sealed = try {
                    withContext(Dispatchers.Default) { Attachments.encrypt(crypto, key, bytes).let { it.header + it.ciphertext } }
                } catch (e: CancellationException) {
                    key.fill(0)
                    throw e
                } catch (e: Exception) {
                    key.fill(0)
                    return@action ActionResult.Failed(ContentCopy.FILE_READ_FAILED)
                }
                val ref = AttachmentRef(id = freshId(crypto), name = AttachmentRules.safeFileName(name), size = bytes.size.toLong(), fileKey = Bytes.toB64(key))
                key.fill(0)
                if (closed || draft !== d || d.saving) {
                    // A lock took the editor while the file was being added: the next unlock says it was not.
                    if (closed) unsaved.cut(LockCutKind.FILE, ref.name)
                    sealed.fill(0)
                    return@action ActionResult.NotDone(null) // closed, or the editor closed, meanwhile
                }
                d.sealed[ref.id] = sealed
                d.added += ref
                ActionResult.Ok
            }
        } finally {
            bytes.fill(0)
        }
    }

    override fun removeAttachment(attachmentId: String) {
        val d = draft?.takeIf { !it.saving } ?: return
        val added = d.added.firstOrNull { it.id == attachmentId }
        if (added != null) {
            d.added.remove(added)
            d.sealed.remove(attachmentId)?.fill(0)
            d.uploaded.remove(attachmentId)
        } else if (keptFiles(d).any { it.id == attachmentId }) {
            d.removed += attachmentId
        }
        publish()
    }

    /**
     * Opening or saving a file is a show. Inside the grace (or with the setting off) the file is read at once. Outside it
     * the read waits on the ask and reads the file only after its yes; a cancel, a lock, the fifth wrong answer or a later
     * ask in its place ends it with nothing read. A file the item does not list answers as gone at once, with no ask: the
     * item's files are listed without one.
     */
    override suspend fun readAttachment(itemId: String, attachmentId: String): AttachmentContent {
        // With no gate nothing is read: the content fails closed.
        val g = gate ?: return AttachmentContent("", null, null)
        if (g.passes(SecretUse.SHOW)) return asked.attachment(itemId, attachmentId)
        if (!closed && itemDetail(itemId)?.attachments?.none { it.id == attachmentId } != false) {
            return AttachmentContent("", null, ContentCopy.FILE_GONE)
        }
        val yes = suspendCancellableCoroutine<Boolean> { k -> g.askToShow(itemId) { if (k.isActive) k.resume(it) } }
        return if (yes) asked.attachment(itemId, attachmentId) else AttachmentContent("", null, null)
    }

    private suspend fun openAttachment(itemId: String, attachmentId: String): AttachmentContent {
        if (closed) return AttachmentContent("", null, null)
        val ref = source.open(itemId)?.doc?.attachments?.firstOrNull { it.id == attachmentId }
            ?: return AttachmentContent("", null, ContentCopy.FILE_GONE)
        val name = AttachmentRules.safeFileName(ref.name)
        if (ref.size > AttachmentRules.MAX_FILE_BYTES) return AttachmentContent(name, null, ContentCopy.FILE_TOO_LARGE_TO_OPEN)
        return try {
            when (val r = source.downloadAttachment(ref)) {
                is ItemResult.Ok -> if (closed) {
                    r.value.fill(0)
                    AttachmentContent(name, null, null)
                } else AttachmentContent(name, r.value, null)
                is ItemResult.Failed -> AttachmentContent(name, null, if (closed) null else ContentCopy.forFailure(r.why, ContentCopy.During.OTHER))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            AttachmentContent(name, null, if (closed) null else ContentCopy.SOMETHING_WENT_WRONG)
        }
    }

    // ---- the trash ----

    /** A line about [doc] that tells it apart and is never a secret: a login's username, a card's brand and last four. */
    private fun safeDetail(doc: ItemDoc): String? = when (doc.type) {
        "login" -> doc.login?.username?.ifEmpty { null }
        "card" -> CardDisplay.subtitle(doc).ifEmpty { null }
        else -> null
    }

    private fun trashViews(read: Map<String, DeletedItemView>): List<TrashItemView> = read.values.sortedByDescending { it.deletedAt }.map { d ->
        val doc = d.doc
        TrashItemView(
            itemId = d.itemId, name = doc?.name, type = doc?.type, detail = doc?.let(::safeDetail), vault = vaultName(d.vaultId),
            deletedAtMs = d.deletedAt, canRestore = (doc != null || d.notRead) && writable(d.vaultId), canPurge = writable(d.vaultId),
            notReadYet = doc == null && d.notRead,
        )
    }

    /**
     * The names of the items restored or deleted for good in this session, for the check's sentence when the trash's
     * read cannot name one. Memory only: the kept record ([ContentSource.recordTrashAction]) holds no name.
     */
    private val trashDoneNames = HashMap<String, String?>()

    /**
     * [read] is a whole read of the trash. Each restore or delete for good the server answered as done since the last
     * whole read (kept where the account's data is kept, so a lock between does not lose it) is checked once against
     * it. An item it lists again is said, and the server is named only when this device can tell that its own action
     * was never stored: the trash lists the very deletion the device acted on (the same deletion time) and, for a
     * restore, the device was never served the item live again. Otherwise another device or member deleted it again
     * after the action, and the sentence says only that it is in the trash again.
     */
    private fun checkTrashDone(read: Map<String, DeletedItemView>) {
        val done = source.trashActionsDone()
        if (done.isEmpty()) return
        source.clearTrashActionsDone()
        val notStored = ArrayList<Pair<Boolean, String?>>()
        val again = ArrayList<String?>()
        for (d in done) {
            val row = read[d.itemId] ?: continue
            val name = row.doc?.name ?: trashDoneNames[d.itemId]
            if (row.deletedAt == d.deletedAt && !d.seenLive) notStored += d.restored to name else again += name
        }
        trashDoneNames.clear()
        val lines = listOfNotNull(
            notStored.takeIf { it.isNotEmpty() }?.let(ContentCopy::trashNotDone),
            again.takeIf { it.isNotEmpty() }?.let(ContentCopy::trashInAgain),
        )
        if (lines.isEmpty()) return
        say(lines.joinToString(" "), if (notStored.isNotEmpty()) ContentNoticeKind.NOT_DONE_ON_SERVER else ContentNoticeKind.IN_TRASH_AGAIN)
    }

    /** Keep [itemId]'s restore or delete for good, answered as done, for the next whole read of the trash. */
    private fun recordTrashDone(itemId: String, restored: Boolean, deleted: DeletedItemView, name: String?) {
        trashDoneNames[itemId] = name
        // After a restore the engine syncs at once: a restore the server stored is served live right then.
        val seenLive = restored && source.item(itemId) != null
        source.recordTrashAction(TrashActionDone(itemId, restored, deleted.deletedAt, seenLive))
    }

    override suspend fun openTrash(): ActionResult = action(readOnly = true) {
        val token = ++trashToken
        when (val r = source.deletedItems()) {
            is ItemResult.Ok -> {
                if (token != trashToken) return@action ActionResult.NotDone(null) // closed or opened again meanwhile
                val read = r.value.associateBy { it.itemId }
                trashRead = read
                checkTrashDone(read)
                ActionResult.Ok
            }
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
        }
    }

    override fun closeTrash() {
        trashToken++
        trashRead = null
        publish()
    }

    override suspend fun restoreFromTrash(itemId: String): ActionResult = action {
        val deleted = trashRead?.get(itemId) ?: return@action ActionResult.Failed(ContentCopy.TRASH_GONE)
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        if (!writable(deleted.vaultId)) return@action ActionResult.Failed(readOnlyLine(deleted.vaultId))
        // A row the trash's opening did not read is read now, on its own (one call), and the row says what it found; a
        // row held closed is opened whole for this one write, and stays closed in the trash.
        val held = deleted.doc
        val doc = if (held != null && !ItemClosed.isClosed(held)) {
            held
        } else if (held == null && !deleted.notRead) {
            return@action ActionResult.Failed(ContentCopy.TRASH_UNREADABLE)
        } else {
            when (val r = source.deletedItemDoc(deleted)) {
                is ItemResult.Ok -> {
                    if (held == null) trashRead = trashRead?.let { it + (itemId to deleted.copy(doc = r.value?.let(ItemClosed::close), notRead = false)) }
                    r.value ?: return@action ActionResult.Failed(ContentCopy.TRASH_UNREADABLE)
                }
                is ItemResult.Failed -> return@action failed(r.why, ContentCopy.During.OTHER)
            }
        }
        if (closed) return@action ActionResult.NotDone(null)
        when (val r = cutting({ unsaved.cut(LockCutKind.RESTORE, doc.name) }) { source.restoreDeleted(itemId, deleted.vaultId, doc) }) {
            is ItemResult.Ok -> {
                trashRead = trashRead?.minus(itemId)
                recordTrashDone(itemId, restored = true, deleted, doc.name)
                val removed = source.trashFilesLeftOut
                say(
                    if (removed > 0) ContentCopy.trashRestoredWithoutFiles(doc.name, removed, source.trashFilesNamed) else ContentCopy.trashRestored(source.keptDeletedFilesLeftOut),
                    ContentNoticeKind.DONE,
                )
                // The state counts the number the line just said names, from the same count.
                countLeftOut(RestoreKind.TRASH, if (removed > 0) removed else source.keptDeletedFilesLeftOut)
                ActionResult.Ok
            }
            is ItemResult.Failed -> writeFailed(r.why, ContentCopy.During.OTHER, deleted.vaultId)
        }
    }

    override suspend fun purgeFromTrash(itemId: String): ActionResult = action {
        val deleted = trashRead?.get(itemId) ?: return@action ActionResult.Failed(ContentCopy.TRASH_GONE)
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        if (!writable(deleted.vaultId)) return@action ActionResult.Failed(readOnlyLine(deleted.vaultId))
        when (val r = source.purgeDeleted(itemId, deleted.vaultId)) {
            is ItemResult.Ok -> {
                trashRead = trashRead?.minus(itemId)
                recordTrashDone(itemId, restored = false, deleted, deleted.doc?.name)
                say(ContentCopy.TRASH_PURGED, ContentNoticeKind.DONE)
                ActionResult.Ok
            }
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
        }
    }

    // ---- the owner's "Recently deleted" shared vaults ----

    override suspend fun openDeletedVaults(): ActionResult = action(readOnly = true) {
        val token = ++deletedVaultsToken
        when (val r = source.deletedVaults()) {
            is ItemResult.Ok -> {
                if (token != deletedVaultsToken) return@action ActionResult.NotDone(null)
                // Only what this device's verified log shows deleted by its owner: a served row alone lists nothing.
                deletedVaultsRead = r.value.filter { it.verified }.map {
                    // The day only where the server served one; the row's mark is the vault's own (the verified log).
                    io.silencelen.andvari.core.app.DeletedVaultView(it.vaultId, it.name ?: ContentCopy.DELETED_VAULT_UNNAMED, it.deletedAt, it.purgeAt.coerceAtLeast(0L), deleted = it.verified)
                }
                ActionResult.Ok
            }
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
        }
    }

    override fun closeDeletedVaults() {
        deletedVaultsToken++
        deletedVaultsRead = null
        publish()
    }

    // ---- an item's history ----

    private fun historyView(itemId: String, versions: List<DecryptedItemVersion>): ItemHistoryView {
        val vaultId = source.item(itemId)?.vaultId
        return ItemHistoryView(
            itemId = itemId,
            versions = versions.map { v -> ItemVersionView(v.rev, v.archivedAt, v.doc.name, safeDetail(v.doc), ItemClosed.hasPassword(v.doc)) },
            canRestore = vaultId != null && writable(vaultId),
        )
    }

    override suspend fun openItemHistory(itemId: String): ActionResult = action(readOnly = true) {
        val item = source.open(itemId) ?: return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        val token = ++historyToken
        when (val r = source.itemVersions(itemId, item.vaultId)) {
            is ItemResult.Ok -> {
                if (token != historyToken) return@action ActionResult.NotDone(null)
                historyRead = itemId to r.value
                ActionResult.Ok
            }
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
        }
    }

    override fun closeItemHistory() {
        historyToken++
        historyRead = null
        publish()
    }

    /**
     * The version [rev] of the open history of [itemId] whole, for one use: the history holds closed forms, so it is
     * opened through [ContentSource.openItemVersion]. Null when the open history does not list it or it does not open.
     */
    private fun wholeVersion(itemId: String, rev: Long): ItemDoc? {
        val listed = historyRead?.takeIf { it.first == itemId }?.second?.firstOrNull { it.rev == rev } ?: return null
        if (!ItemClosed.isClosed(listed.doc)) return listed.doc
        val vaultId = source.item(itemId)?.vaultId ?: return null
        return source.openItemVersion(itemId, vaultId, rev)
    }

    override fun historyPassword(itemId: String, rev: Long): String? =
        if (passes(SecretUse.SHOW)) asked.historyPassword(itemId, rev) else null

    override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult = action {
        val version = wholeVersion(itemId, rev) ?: return@action ActionResult.Failed(ContentCopy.HISTORY_GONE)
        val item = source.open(itemId) ?: return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        if (!writable(item.vaultId)) return@action ActionResult.Failed(readOnlyLine(item.vaultId))
        // An item's kind never changes: a version of another kind is not this item's.
        if (version.type != item.doc.type) return@action ActionResult.Failed(ContentCopy.HISTORY_GONE)
        // The version's files the server no longer holds are left out (each other one is checked first); when that
        // cannot be told, nothing is sent.
        val doc = try {
            source.versionDocForRestore(itemId, version)
        } catch (e: VersionRestoreStopped) {
            return@action writeFailed(e.why, ContentCopy.During.SAVE, item.vaultId)
        }
        val leftOut = (version.attachments.size - doc.attachments.size).coerceAtLeast(0)
        val token = historyToken
        when (val r = notingUnkept(item.doc.name, itemId, kind = LockCutKind.VERSION) { source.save(itemId, doc, item.vaultId, emptyList(), null, null, null) }) {
            is ItemResult.Ok -> {
                // A restore that waits says so; one that landed says which files it left out, where it left any.
                val line = ContentCopy.kept(r.value.outcome)
                    ?: ContentCopy.restoreLeftOut(RestoreKind.VERSION, version.name, version.attachments.size, leftOut)
                    ?: ContentCopy.VERSION_RESTORED
                say(line, if (r.value.outcome.waits) ContentNoticeKind.QUEUED else ContentNoticeKind.DONE)
                countLeftOut(RestoreKind.VERSION, leftOut)
            }
            is ItemResult.Failed -> return@action writeFailed(r.why, ContentCopy.During.SAVE, item.vaultId)
        }
        // The history again, best effort: the version just replaced is in it once the server has the restore.
        val fresh = (source.itemVersions(itemId, item.vaultId) as? ItemResult.Ok)?.value
        if (fresh != null && token == historyToken && historyRead?.first == itemId) historyRead = itemId to fresh
        ActionResult.Ok
    }

    /** Why a new item cannot go to [vaultId] (null: the personal vault), or null when it can. */
    private fun newHomeRefusal(vaultId: String?): ActionResult? = when {
        vaultId != null -> if (writable(vaultId)) null else ActionResult.Failed(notWritableTarget(vaultId))
        // A new item never goes to a guessed vault (design §5.3: no personal vault, no default destination).
        source.personalVaultId == null -> ActionResult.Failed(ContentCopy.NO_PERSONAL_VAULT)
        else -> null
    }

    override suspend fun deleteItem(itemId: String): ActionResult = action {
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        val existing = source.open(itemId) ?: return@action ActionResult.Failed(goneLine(itemId))
        if (!writable(existing.vaultId)) return@action ActionResult.Failed(readOnlyLine(existing.vaultId))
        when (val r = cutting({ unsaved.cut(LockCutKind.ITEM_DELETE, existing.doc.name) }) { source.remove(itemId) }) {
            is ItemResult.Ok -> {
                ContentCopy.kept(r.value)?.let { say(it, ContentNoticeKind.QUEUED) }
                // A save from the queue that added it has nothing left to undo, and never adds it again.
                saves?.itemDeleted(itemId)
                keptItemDeleted(itemId)
                ActionResult.Ok
            }
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.SAVE)
        }
    }

    // ---- AutoFill ----

    /**
     * The working set's rule: which standings of a vault are filled from. A frozen, failed or withheld vault is not: its
     * items are read, never offered for filling in nor released to a fill. A withheld vault's key is held on every device
     * of the account when the account's record of it stands above the served log, and the
     * older log a server serves then can carry rows of a member a later entry removed.
     */
    private fun fillsFrom(standing: VaultStanding): Boolean =
        standing != VaultStanding.FROZEN && standing != VaultStanding.FAILED && standing != VaultStanding.WITHHELD

    /** A vault of [ContentState.vaults] whose standing is filled from ([fillsFrom]). */
    private fun offered(vaultId: String): Boolean = source.vaults().any { it.vaultId == vaultId && fillsFrom(it.standing) }

    private fun workingSet(): List<VaultItem> {
        if (closed) return emptyList()
        val ok = source.vaults().filter { fillsFrom(it.standing) }.mapTo(HashSet()) { it.vaultId }
        return source.items().filter { it.vaultId in ok }
    }

    private fun fillItem(itemId: String): VaultItem? = if (closed) null else source.item(itemId)?.takeIf { offered(it.vaultId) }?.let { source.open(itemId) }

    override fun fillLogins(hosts: List<String>): List<FillLogin> = FillRules.logins(workingSet(), hosts)

    override fun fillMatches(itemId: String, identifiers: List<String>): Boolean = FillRules.matches(fillItem(itemId), identifiers)

    /** A fill's values: on a phone only inside the grace (FILL is asked there); elsewhere as the fill asks. */
    override fun fillCredential(itemId: String): FillCredential? =
        if (passes(SecretUse.FILL)) asked.fillCredential(itemId, recorded = true) else null

    override fun fillCards(): List<FillCard> = FillRules.cards(workingSet())

    override fun fillCardField(itemId: String, field: String): String? =
        if (passes(SecretUse.FILL)) asked.cardField(itemId, field, recorded = true) else null

    override fun fillCredentialUnrecorded(itemId: String): FillCredential? =
        if (passes(SecretUse.FILL)) asked.fillCredential(itemId, recorded = false) else null

    override fun fillCardFieldUnrecorded(itemId: String, field: String): String? =
        if (passes(SecretUse.FILL)) asked.cardField(itemId, field, recorded = false) else null

    override fun recordFillPicked(itemId: String): Boolean {
        val item = fillItem(itemId) ?: return false
        if (FillRules.credential(item) == null && item.doc.card == null) return false
        used(itemId)
        return true
    }

    override fun markVaultClosedForWriting(vaultId: String, reason: VaultClosedReason?) {
        if (closed || !TrustGrammar.isUuid(vaultId)) return
        source.markClosedForWriting(vaultId, reason)
        publish()
    }

    /** The line for a change refused because [vaultId] cannot be written here: why it is closed, or read-only. */
    private fun readOnlyLine(vaultId: String): String =
        if (source.vaultDeleted(vaultId)) ContentCopy.VAULT_DELETED_READ_ONLY
        else source.closedForWriting(vaultId)?.let(ContentCopy::closedForWriting) ?: ContentCopy.READ_ONLY

    /**
     * Why an item that is not among the vault's items cannot be changed: one held from a vault whose deletion stands (it
     * is still here, read-only, until the vault is restored or purged) says so; anything else is gone.
     */
    private fun goneLine(itemId: String): String =
        if (source.heldVaults().any { h -> source.vaultDeleted(h.vaultId) && source.heldItems(h.vaultId).any { it.itemId == itemId } }) {
            ContentCopy.VAULT_DELETED_READ_ONLY
        } else ContentCopy.ITEM_GONE

    /**
     * The line for a vault that cannot take what is put into it (a new item, a move or a copy into it): why it is
     * closed for writing on this device when it is, or the general refusal. A stopped server is said before this.
     */
    private fun notWritableTarget(vaultId: String): String =
        if (source.vaultDeleted(vaultId)) ContentCopy.VAULT_DELETED_READ_ONLY
        else source.closedForWriting(vaultId)?.takeIf { source.vaults().any { v -> v.vaultId == vaultId } }?.let(ContentCopy::closedForWriting)
            ?: ContentCopy.VAULT_NOT_WRITABLE

    override fun recordFillPickedAt(itemId: String, pickedAtMs: Long): Boolean {
        if (pickedAtMs < 0) return false
        val item = fillItem(itemId) ?: return false
        if (FillRules.credential(item) == null && item.doc.card == null) return false
        used(itemId, pickedAtMs)
        return true
    }

    /**
     * The iPhone's AutoFill snapshot of this content (design "Vaults left out of the AutoFill snapshot and the
     * extension"): the logins and cards of the working set only (never of a vault not accepted, frozen, failed or withheld).
     * Null, so the stored one is deleted, when the policy forbids keeping data on this device or there is no login or
     * card to offer. A server stopped on this device (a fork, or a session the server ended) still gets one: its copy is
     * "filled from" (design §4.4), and nothing served is in it since.
     */
    private fun currentFillSnapshot(): ContentFillSnapshot? {
        if (!host.offlineCacheAllowed()) return null
        // A login keeps its passkey record only when the content would offer that record (spec 08 §6, §8).
        val offered = passkeyWinners().values.mapTo(HashSet()) { it.itemId }
        // Each login and card is opened whole for the snapshot, which is sealed as a whole; nothing opened is kept here.
        val items = workingSet().mapNotNull { shown ->
            if (shown.doc.type != "login" && shown.doc.type != "card") return@mapNotNull null
            source.open(shown.itemId)?.let { ContentFillSnapshot.fillable(it, withPasskey = it.itemId in offered) }
        }
        if (items.isEmpty()) return null
        return ContentFillSnapshot(origin = host.origin(), userId = host.userId(), items = items, writtenAtMs = host.wallMs())
    }

    /**
     * Write (or delete) the snapshot from what this content holds now. Nothing before this unlock's copy was read (an
     * empty list then is not "nothing to offer"), once closed, or with no store for it.
     */
    internal fun writeFillSnapshot() {
        if (closed || !opened) return
        fillWriter?.write(currentFillSnapshot())
    }

    override fun credentialIdentities(): List<CredentialIdentity> {
        if (closed || !host.offlineCacheAllowed()) return emptyList()
        return workingSet().flatMap { item ->
            val login = item.doc.login?.takeIf { item.doc.type == "login" } ?: return@flatMap emptyList()
            val username = login.username?.takeIf { it.isNotEmpty() } ?: return@flatMap emptyList()
            // Web addresses only (an app-package address names an Android app, never a domain), and only hosts whose
            // core rule the system's own matching applies alike ([FillRules.storeHosts]).
            FillRules.storeHosts(login).map { CredentialIdentity(item.itemId, it, username, ItemClosed.hasTotp(item.doc)) }
        }
    }

    // ---- passkeys (spec 08) ----

    /** A login's typed passkey record, in any vault: what the detail and the row show. A kept value that is no record is none. */
    private fun shownPasskey(doc: ItemDoc): PasskeyRecord? = doc.login?.passkey?.takeIf { doc.type == "login" }

    /**
     * The record kept for each credential id among those that may be offered (spec 08 §6, §8): the typed ES256 records
     * of the logins of the working set's personal vault, told by the vault's kind (`type == "personal"`), never by its
     * name or id. Of two with one id: the record created last, then the item changed last, then the smaller item id.
     */
    private fun passkeyWinners(): Map<String, VaultItem> {
        if (closed || !opened) return emptyMap()
        val personal = source.vaults().filter { it.type == "personal" }.mapTo(HashSet()) { it.vaultId }
        val best = HashMap<String, VaultItem>()
        for (item in workingSet()) {
            if (item.vaultId !in personal) continue
            val pk = shownPasskey(item.doc)?.takeIf { it.alg == PASSKEY_ALG_ES256 } ?: continue
            // The working set holds no private key, so the login is opened to ask whether its record can sign: one whose
            // key is blank is no passkey, and never takes a credential id from a record that has its key.
            if (!signs(item.itemId, pk.credentialId)) continue
            val held = best[pk.credentialId]
            if (held == null || PASSKEY_ORDER.compare(item, held) < 0) best[pk.credentialId] = item
        }
        return best
    }

    /** Whether the login [itemId], opened, holds the record [credentialId] with a private key that is not blank. */
    private fun signs(itemId: String, credentialId: String): Boolean =
        source.open(itemId)?.let { shownPasskey(it.doc) }?.let { it.credentialId == credentialId && !PasskeyBlankKey.isDead(it) } == true

    override fun offerablePasskeys(rpId: String?): List<PasskeyOffer> =
        passkeyWinners().values.filter { rpId == null || it.doc.login!!.passkey!!.rpId == rpId }.sortedWith(PASSKEY_ORDER).map { item ->
            val pk = item.doc.login!!.passkey!!
            PasskeyOffer(item.itemId, pk.credentialId, pk.rpId, pk.userHandle, pk.userName, pk.userDisplayName, pk.createdAt)
        }

    override fun passkeyIdentities(): List<PasskeyOffer> {
        if (closed || !host.offlineCacheAllowed()) return emptyList()
        return offerablePasskeys(null)
    }

    override fun passkeyForSigning(itemId: String, credentialId: String): PasskeyRecord? =
        // The private key is closed in the working set: the winning login is opened for this one signature.
        passkeyWinners()[credentialId]?.takeIf { it.itemId == itemId }?.let { source.open(it.itemId) }
            ?.let { shownPasskey(it.doc) }?.takeIf { it.credentialId == credentialId && !PasskeyBlankKey.isDead(it) }

    override suspend fun removePasskey(itemId: String): ActionResult = action {
        val existing = source.open(itemId) ?: return@action ActionResult.Failed(goneLine(itemId))
        val login = existing.doc.login
        // Nothing to remove: no write. A kept value that is no record stays where it is ([LoginData.extras]).
        if (login?.passkey == null) return@action ActionResult.Ok
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        if (!writable(existing.vaultId)) return@action ActionResult.Failed(readOnlyLine(existing.vaultId))
        // A copy of the stored login without its record, through the editors' one save path: nothing else changes.
        write(itemId, existing, existing.doc.copy(login = login.copy(passkey = null)), null)
    }

    override fun passkeyExcludes(rpId: String): List<String> = offerablePasskeys(rpId).map { it.credentialId }

    override suspend fun savePasskey(record: PasskeyRecord, siteUrl: String?, mustReachServer: Boolean): ActionResult =
        // A locked content answers NotDone ([action]); nothing is written.
        action {
            if (source.halted) return@action ActionResult.Failed(stoppedLine)
            // Not yet read since the unlock: which login holds this account cannot be told, so nothing is written.
            if (!opened) return@action ActionResult.NotDone(null)
            // The personal vault by its kind (spec 08 §6), never a shared vault by its name.
            val personal = source.vaults().firstOrNull { it.type == "personal" }?.vaultId
                ?: return@action ActionResult.Failed(ContentCopy.NO_PERSONAL_VAULT)
            if (!writable(personal)) return@action ActionResult.Failed(readOnlyLine(personal))
            // Only a plain host name: a site id that could name one site and point at another is never written.
            if (!isPlainSiteId(record.rpId)) return@action ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG)
            // A login of the personal vault that holds this account at this site already: the one the lookup puts first.
            val held = workingSet()
                .filter { it.vaultId == personal }
                .filter { shownPasskey(it.doc)?.let { pk -> pk.rpId == record.rpId && pk.userHandle == record.userHandle } == true }
                .sortedWith(PASSKEY_ORDER)
                .firstOrNull()
                // The list holds closed forms: the login is written over as it is whole, opened for this one save.
                ?.let { shown -> source.open(shown.itemId)?.takeIf { it.vaultId == shown.vaultId } ?: return@action ActionResult.Failed(goneLine(shown.itemId)) }
            val doc = if (held != null) {
                held.doc.copy(login = held.doc.login!!.copy(passkey = record))
            } else {
                ItemDoc(
                    type = "login", name = record.rpId,
                    login = LoginData(username = record.userName, uris = listOf(passkeyAddress(record.rpId, siteUrl)), passkey = record),
                )
            }
            // Only a record the format reads back as given is written (a text UTF-8 cannot carry, a time past the integer rule).
            if (ItemCodec.readBack(doc)?.login?.passkey != record) return@action ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG)
            if (held != null) {
                write(held.itemId, held, doc, null, fromEditor = false, mustReachServer = mustReachServer)
            } else {
                write(null, null, doc, personal, fromEditor = false, mustReachServer = mustReachServer)
            }
        }

    /**
     * The address a new passkey login is saved with: [siteUrl] when it is `https://`, holds no white space, control
     * character or backslash, its authority is only ASCII letters, digits, dots and hyphens with at most one port of
     * one to five digits, and that host is [rpId] or a subdomain of it; otherwise `https://` and [rpId]. The host is
     * compared on the authority checked here, so no other parser's reading of the address decides it.
     */
    private fun passkeyAddress(rpId: String, siteUrl: String?): String {
        val fallback = "https://$rpId"
        val url = siteUrl ?: return fallback
        if (!url.startsWith("https://")) return fallback
        if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return fallback
        val rest = url.substring("https://".length)
        val authority = rest.substring(0, rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it })
        val colon = authority.indexOf(':')
        val hostPart = if (colon < 0) authority else authority.substring(0, colon)
        if (hostPart.isEmpty() || !hostPart.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' }) return fallback
        if (colon >= 0 && authority.substring(colon + 1).let { p -> p.length !in 1..5 || !p.all { it in '0'..'9' } || p.toInt() > 65535 }) return fallback
        // A second reading that can only refuse (a host too long to be real, among others); it never takes an address.
        if (UriMatch.normalizeHost(url) == null) return fallback
        val host = hostPart.lowercase()
        return if (host == rpId || host.endsWith(".$rpId")) url else fallback
    }

    /** Read the queue (after a sync, or when asked): what may be saved by itself is, through the write path above. */
    private suspend fun readQueue(): ContentSaves.QueueRead {
        val s = saves ?: return ContentSaves.QueueRead.NOT_DONE
        // Stopped here (a fork, or a session the server ended): the captures wait in the queue, untouched, for a sign-in.
        if (closed || source.halted) return ContentSaves.QueueRead.NOT_DONE
        // The list of caught logins is outside a policy that forbids keeping data: it is read, and
        // its key published, as without one; nothing but the person's answer, a sign-out or the account's removal empties it.
        val r = s.sync(host.origin(), allowed = true, apply = true)
        // The uses the AutoFill extension queued, on the road a fill picked on the device takes: never after now, one use
        // within the window, nothing for an item outside the working set.
        if (!closed && !source.halted) uses?.read(host.origin(), wallMs(), { !closed }) { itemId, at -> recordFillPickedAt(itemId, at) }
        // The passkeys the AutoFill extension made go into the personal vault, only once this unlock's copy has been read.
        if (!closed && !source.halted && opened) {
            passkeys?.read(host.origin(), { !closed && !source.halted }, { passkeyHeld(it) }) { record, site -> savePasskey(record, site, mustReachServer = false) }
        }
        if (!closed) {
            when (r) {
                ContentSaves.QueueRead.ENTRIES_REMOVED -> say(ContentSaves.removedLines(s.removedUnread, s.removedOld), ContentNoticeKind.RECORDS)
                ContentSaves.QueueRead.UNREADABLE -> say(ContentCopy.SAVES_LIST_UNREADABLE, ContentNoticeKind.RECORDS)
                ContentSaves.QueueRead.READ, ContentSaves.QueueRead.NOT_DONE -> Unit
            }
        }
        publish()
        return r
    }

    override suspend fun readSaveQueue(): ActionResult {
        if (saves == null || closed) return ActionResult.NotDone(null)
        if (source.halted) return ActionResult.Failed(stoppedLine)
        return action {
            when (readQueue()) {
                ContentSaves.QueueRead.UNREADABLE -> ActionResult.Failed(ContentCopy.SAVES_LIST_UNREADABLE)
                ContentSaves.QueueRead.NOT_DONE -> ActionResult.NotDone(null)
                ContentSaves.QueueRead.READ, ContentSaves.QueueRead.ENTRIES_REMOVED -> ActionResult.Ok
            }
        }
    }

    override fun pendingSavePassword(id: String): String? = if (passes(SecretUse.SHOW)) asked.pendingSavePassword(id) else null

    private fun outcome(r: SaveOutcome): ActionResult = when (r) {
        is SaveOutcome.Done -> {
            ContentCopy.kept(r.written)?.let { say(it, ContentNoticeKind.QUEUED) }
            ActionResult.Ok
        }
        SaveOutcome.Gone -> ActionResult.NotDone(null)
        is SaveOutcome.Failed -> ActionResult.Failed(r.message)
    }

    /**
     * One act on the queue or the list of automatic saves. Not while the server is stopped here (a fork, or a session
     * the server ended): the queue and the list are this device's, kept untouched for the next sign-in.
     */
    private suspend fun savesAct(block: suspend (ContentSaves) -> SaveOutcome): ActionResult {
        val s = saves ?: return ActionResult.NotDone(null)
        if (source.halted) return ActionResult.Failed(stoppedLine)
        return action { outcome(block(s)) }
    }

    override suspend fun confirmPendingSave(id: String): ActionResult = savesAct { it.confirm(id) }

    override suspend fun discardPendingSave(id: String): ActionResult = savesAct { it.discard(id) }

    override suspend fun undoAppliedSave(id: String): ActionResult = savesAct { it.undo(id) }

    override suspend fun undoAllAppliedSaves(): ActionResult = savesAct { it.undoAll() }

    override suspend fun dismissAppliedSaves(): ActionResult = savesAct { it.dismiss() }

    /**
     * Why nothing can be written while the item engine is halted: the policy's removal owed (under way, held for the
     * server's card, or not checked with the server yet), or a stopped server.
     */
    private val stoppedLine: String get() =
        if (host.removingForPolicy()) ContentCopy.removalRefusal(host.policyRemovalWait()) else ContentCopy.SERVER_STOPPED

    /** A failure as the person reads it; a sync state it reveals is kept too. */
    private fun failed(why: ItemFailure, during: ContentCopy.During): ActionResult {
        noteSyncFailure(why)
        // Halted for the policy's wipe: the refusal says why, not that the server is stopped.
        if (why == ItemFailure.Halted && host.removingForPolicy()) return ActionResult.Failed(ContentCopy.removalRefusal(host.policyRemovalWait()))
        return ActionResult.Failed(ContentCopy.forFailure(why, during))
    }

    // ---- vaults ----

    override fun vaultsForNewItems(): List<VaultChoiceView> {
        if (closed || source.halted) return emptyList()
        return source.vaults().filter { it.writable }.map(::choiceOf)
    }

    override fun vaultName(vaultId: String): String? = if (closed) null else source.vaults().firstOrNull { it.vaultId == vaultId }?.name

    override fun dismissVaultNotice(id: String) {
        if (closed) return
        source.dismissNotice(id)
        publish()
    }

    // ---- moving and copying ----

    /**
     * A vault an item can be put in, with its owner: every place that hands a choice (a new item, a move or copy, an
     * import) builds it here, so each of them names the same owner the same way.
     */
    private fun choiceOf(v: VaultView): VaultChoiceView {
        val personal = v.type == "personal"
        return VaultChoiceView(v.vaultId, v.name, personal, host.vaultChoiceOwner(v.vaultId, personal))
    }

    override fun moveTargets(itemId: String): List<VaultChoiceView> {
        if (closed || source.halted) return emptyList()
        val item = source.item(itemId) ?: return emptyList()
        return source.vaults().filter { it.writable && it.vaultId != item.vaultId }.map(::choiceOf)
    }

    override fun canMoveOut(itemId: String): Boolean = !closed && source.item(itemId)?.let { writable(it.vaultId) } == true

    override fun cancelMove(itemId: String) {
        if (closed) return
        moves.cancelled(itemId)
    }

    override suspend fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean): ActionResult =
        moveOrCopyItemWithId(itemId, targetVaultId, move).result

    override suspend fun moveOrCopyItemWithId(itemId: String, targetVaultId: String, move: Boolean): MoveMade {
        var planned: String? = null
        val r = moveOrCopy(itemId, targetVaultId, move) { planned = it }
        // The copy is named only when it is in the target as this device sees it now, whatever the answer says.
        val made = planned?.takeIf { !closed && source.item(it)?.vaultId == targetVaultId }
        return MoveMade(r, made)
    }

    private suspend fun moveOrCopy(itemId: String, targetVaultId: String, move: Boolean, planned: (String) -> Unit): ActionResult = action {
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        if (source.item(itemId) == null) return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        // What was kept must be read first: a plan kept but not read would be planned afresh, and copied twice.
        moves.unreadable()?.let { return@action notRead(it) }
        // A kept try is replayed only while its copy is in the target, as a sync just before shows it (round-7 review
        // M3): a replayed copy leg is answered from the server's journal, so a copy deleted since would let the delete
        // leg remove the only original. A sync that fails replays nothing unchecked.
        val keptTry = moves.kept(itemId, targetVaultId, move)
        if (keptTry != null) {
            val s = source.sync()
            if (s is ItemResult.Failed && s.why !is ItemFailure.Denied) {
                noteSyncFailure(s.why)
                return@action failed(s.why, ContentCopy.During.OTHER)
            }
        }
        val current = source.open(itemId) ?: return@action ActionResult.Failed(ContentCopy.ITEM_GONE)
        if (move && !writable(current.vaultId)) return@action ActionResult.Failed(readOnlyLine(current.vaultId))
        if (moveTargets(itemId).none { it.vaultId == targetVaultId }) return@action ActionResult.Failed(notWritableTarget(targetVaultId))
        // Null where this device cannot read a vault's name, blank for an item with none: each line says plain words
        // there ("the other vault", "its vault", "This item"), never inside quotation marks as if it were a name.
        val target = vaultName(targetVaultId)
        val from = vaultName(current.vaultId)
        val name = current.doc.name
        val copyInTarget = keptTry != null && source.item(keptTry.gesture.newItemId)?.vaultId == targetVaultId
        // Into a vault the account owns, the copy counts against its own space (spec 03 §14.4). The last use and limits
        // this device holds are read first, so a run of moves ("Move everything") costs no sync each; only a "short"
        // there is checked again on a fresh sync, and only a fresh "short" stops the move before anything is sent.
        if (!copyInTarget && ownedHere(targetVaultId)) {
            val size = source.copySize(listOf(current.doc), fileMax(), null)
            val last = SpaceCheck.of(QuotaCheck.room(source.quota(), size), SpaceFor.MOVE_OR_COPY, targetVaultId)
            when (last.verdict) {
                SpaceVerdict.NOT_ENOUGH -> freshGate(size, SpaceFor.MOVE_OR_COPY, targetVaultId)?.let { return@action it }
                SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES -> said(last)
                else -> Unit
            }
        }
        var planFailure: ItemFailure? = null
        val prepared = moves.prepare(itemId, current.rev, targetVaultId, move, copyInTarget) {
            when (val p = source.planMove(itemId, targetVaultId, move)) {
                is ItemResult.Ok -> p.value
                is ItemResult.Failed -> null.also { planFailure = p.why }
            }
        }
        planFailure?.let { return@action failed(it, ContentCopy.During.OTHER) }
        val plan = when (prepared) {
            ContentMoves.Prepared.NotPlanned -> return@action ActionResult.Failed(ContentCopy.moveRetry(move))
            ContentMoves.Prepared.Locked, ContentMoves.Prepared.Unreadable -> return@action notRead(prepared)
            is ContentMoves.Prepared.AlreadyCopied -> {
                keptTry?.let { planned(it.gesture.newItemId) }
                return@action ActionResult.Failed(ContentCopy.alreadyCopied(name, target, prepared.changedSince))
            }
            is ContentMoves.Prepared.Run -> prepared.plan
        }
        planned(plan.targetItemId)
        when (val r = cutting({ unsaved.cut(if (move) LockCutKind.MOVE else LockCutKind.ITEM_COPY, current.doc.name, target ?: "") }) { source.runMove(plan, null, true) }) {
            is ItemResult.Ok -> {
                moves.finished(itemId, targetVaultId, move)
                say(if (move) ContentCopy.moved(target) else ContentCopy.copied(target), ContentNoticeKind.DONE)
                ActionResult.Ok
            }
            is ItemResult.Failed -> {
                val why = r.why
                val refusal = (why as? ItemFailure.NotAllowed)?.reason
                when {
                    refusal == ItemRefusal.SOURCE_DELETE_DENIED -> {
                        // The copy was made and seen: a later try must find it still there (M3).
                        moves.copyMade(itemId, targetVaultId, move)
                        ActionResult.Failed(ContentCopy.inBothVaults(name, target, from))
                    }
                    refusal == ItemRefusal.ITEM_CHANGED -> {
                        // Before the copy (a file went) or after it (the original changed): a later try checks the target.
                        moves.copyMade(itemId, targetVaultId, move)
                        failed(why, ContentCopy.During.OTHER)
                    }
                    // A passkey's border (spec 08 §10) refuses a plan kept from before it for good: nothing was sent.
                    refusal == ItemRefusal.COPY_DENIED || refusal == ItemRefusal.ITEM_CHANGED_VAULTS || refusal == ItemRefusal.ITEM_GONE ||
                        refusal == ItemRefusal.PASSKEY_STAYS_MOVE || refusal == ItemRefusal.PASSKEY_STAYS_COPY ||
                        (why is ItemFailure.Refused && why.status == 403) -> {
                        moves.finished(itemId, targetVaultId, move)
                        failed(why, ContentCopy.During.OTHER)
                    }
                    // No answer, or a copy not confirmed: the plan is kept, so the same press again replays the same ids,
                    // and the line names that press.
                    refusal == ItemRefusal.COPY_UNCONFIRMED -> ActionResult.Failed(ContentCopy.moveRetry(move))
                    why is ItemFailure.Unreachable || why is ItemFailure.Refused -> {
                        noteSyncFailure(why)
                        ActionResult.Failed(ContentCopy.moveRetry(move))
                    }
                    else -> failed(why, ContentCopy.During.OTHER)
                }
            }
        }
    }

    /**
     * A copy of a vault's items into the personal vault that failed: a copy not confirmed names this press (the plan of
     * that copy is kept for the same press again); every other failure is said as any other.
     */
    private fun personalCopyFailed(why: ItemFailure): ActionResult =
        if ((why as? ItemFailure.NotAllowed)?.reason == ItemRefusal.COPY_UNCONFIRMED) {
            noteSyncFailure(why)
            ActionResult.Failed(ContentCopy.MOVE_RETRY_COPY_TO_PERSONAL)
        } else {
            failed(why, ContentCopy.During.OTHER)
        }

    /** What was kept about moves cannot be read now: locked (the content is closing, nothing to say) or unreadable. */
    private fun notRead(why: ContentMoves.Prepared): ActionResult =
        if (why == ContentMoves.Prepared.Locked) ActionResult.NotDone(null) else ActionResult.Failed(ContentCopy.MOVES_UNREADABLE)

    override suspend fun saveVaultItemsToPersonal(vaultId: String): ActionResult = action {
        if (copying != null) return@action ActionResult.Failed(ContentCopy.COPY_RUNNING)
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        val personal = source.personalVaultId ?: return@action ActionResult.Failed(ContentCopy.NO_PERSONAL_VAULT)
        val heldBefore = source.heldVaults().firstOrNull { it.vaultId == vaultId }
        // The personal vault is the account's own: the copy is checked on a fresh sync before anything is sent.
        // Of a held copy: what the copy makes (its items with the person's waiting changes, less those copied already).
        // Sized whole; an item that does not open is not counted, and the copy itself refuses it as changed.
        val docs = if (heldBefore != null) source.heldDocsToRescue(vaultId) else source.items().filter { it.vaultId == vaultId }.mapNotNull { source.open(it.itemId)?.doc }
        freshGate(source.copySize(docs, fileMax(), null), SpaceFor.INTO_PERSONAL, personal)?.let { return@action it }
        if (closed) return@action ActionResult.NotDone(null)
        // The kept copy as that sync left it. A sync that took the vault back (an accept stored after all, read at last)
        // took its copy with it: nothing is copied and nothing is said, and the vault is in the list again.
        val held = if (heldBefore != null) source.heldVaults().firstOrNull { it.vaultId == vaultId } else null
        if (heldBefore != null && held == null) return@action ActionResult.NotDone(null)
        copying = CopyProgressView(vaultId, 0, held?.itemCount ?: source.items().count { it.vaultId == vaultId })
        publish()
        val progress: (Int, Int) -> Unit = { done, total ->
            copying = CopyProgressView(vaultId, done, total)
            publish()
        }
        // A lock that cuts the copy short is said at the next unlock, with how many were copied at least, of how many.
        val from = held?.name ?: vaultName(vaultId) ?: ""
        val into = vaultName(personal) ?: ""
        val cut = { copying?.let { unsaved.cut(LockCutKind.PERSONAL_COPY, from, into, it.done, it.total) } ?: Unit }
        try {
            if (held != null) {
                when (val r = cutting(cut) { source.rescueHeldToPersonal(vaultId, progress) }) {
                    is ItemResult.Ok -> {
                        say(ContentCopy.copiedOutOfHeld(r.value.copied, r.value.filesLeftOut), ContentNoticeKind.DONE)
                        ActionResult.Ok
                    }
                    is ItemResult.Failed -> personalCopyFailed(r.why)
                }
            } else {
                when (val r = cutting(cut) { source.rescueToPersonal(vaultId, progress) }) {
                    is ItemResult.Ok -> {
                        say(ContentCopy.copiedToPersonal(r.value), ContentNoticeKind.DONE)
                        ActionResult.Ok
                    }
                    is ItemResult.Failed -> personalCopyFailed(r.why)
                }
            }
        } finally {
            copying = null
        }
    }

    override suspend fun bringHeldItemsInto(fromVaultId: String, targetVaultId: String, picks: List<HeldPick>): HeldBrought {
        val made = ArrayList<HeldCopied>()
        val deleted = ArrayList<io.silencelen.andvari.core.client.items.HeldDeleted>()
        val r = action {
            if (copying != null) return@action ActionResult.Failed(ContentCopy.COPY_RUNNING)
            if (source.halted) return@action ActionResult.Failed(stoppedLine)
            if (!writable(targetVaultId)) {
                val known = source.vaults().any { it.vaultId == targetVaultId }
                return@action ActionResult.Failed(if (known || source.vaultDeleted(targetVaultId)) readOnlyLine(targetVaultId) else ContentCopy.VAULT_NOT_WRITABLE)
            }
            // A fresh sync first: a copy an earlier run made, whose answer a restart lost, is found and not made again,
            // and into a vault the account owns, what is left to copy is checked on the use and limits it served.
            val s = source.sync()
            if (s is ItemResult.Failed && s.why !is ItemFailure.Denied) {
                noteSyncFailure(s.why)
                return@action failed(s.why, ContentCopy.During.OTHER)
            }
            if (closed) return@action ActionResult.NotDone(null)
            val docs = source.heldDocsToBring(fromVaultId, targetVaultId, picks)
            if (docs.isNotEmpty() && ownedHere(targetVaultId)) {
                val check = SpaceCheck.of(QuotaCheck.room(source.quota(), source.copySize(docs, fileMax(), null)), SpaceFor.MOVE_OR_COPY, targetVaultId)
                said(check)
                if (check.verdict == SpaceVerdict.NOT_ENOUGH) return@action ActionResult.Failed(ContentCopy.outOfSpace(check))
            }
            copying = CopyProgressView(fromVaultId, 0, picks.size)
            publish()
            val progress: (Int, Int) -> Unit = { done, total ->
                copying = CopyProgressView(fromVaultId, done, total)
                publish()
            }
            val from = source.heldVaults().firstOrNull { it.vaultId == fromVaultId }?.name ?: vaultName(fromVaultId) ?: ""
            // Blank where the name cannot be read: the lines say "a vault" there, unquoted.
            val into = vaultName(targetVaultId) ?: ""
            val cut = { copying?.let { unsaved.cut(LockCutKind.VAULT_COPY, from, into, it.done, it.total) } ?: Unit }
            try {
                when (val b = cutting(cut) { source.bringHeldInto(fromVaultId, targetVaultId, picks, { made += it }, progress, { deleted += it }) }) {
                    is ItemResult.Ok -> {
                        val leftOut = b.value.sumOf { it.filesLeftOut }
                        // The app interface says what was copied; only files left out are this content's to say, and
                        // the count is of the copies made: an item the person deleted is not one, nor one whose copy was
                        // deleted in the target since (it was not copied again).
                        if (leftOut > 0) say(ContentCopy.broughtInto(into, b.value.count { !it.deletedThere }, leftOut), ContentNoticeKind.DONE)
                        ActionResult.Ok
                    }
                    is ItemResult.Failed -> failed(b.why, ContentCopy.During.OTHER)
                }
            } finally {
                copying = null
            }
        }
        return HeldBrought(r, made.toList(), deleted.toList(), made.count { it.deletedThere })
    }

    override suspend fun spaceForMoveEverything(vaultId: String, newVaultName: String?, copiedItemIds: List<String>): SpaceCheck? {
        if (closed) return null
        val copied = copiedItemIds.toHashSet()
        val docs = source.items().filter { it.vaultId == vaultId && it.itemId !in copied }.mapNotNull { source.open(it.itemId)?.doc }
        val r = source.roomFor(source.copySize(docs, fileMax(), newVaultName))
        publish()
        if (closed) return null
        return (r as? ItemResult.Ok)?.let { SpaceCheck.of(it.value, SpaceFor.MOVE_EVERYTHING, null) }
    }

    override fun heldItems(vaultId: String): List<ItemSummary> =
        if (closed) {
            emptyList()
        } else {
            // A held copy is read only, in a vault the account no longer has: its name is the held row's, and no Edit.
            val name = source.heldVaults().firstOrNull { it.vaultId == vaultId }?.name?.let { ItemText.label(it) }?.ifEmpty { null }
            source.heldItems(vaultId).sortedBy { it.doc.name.lowercase() }.map { summaryOf(it, false, null, source.halted).copy(vaultName = name, sharedVault = true) }
        }

    override fun removeFromDevice(vaultId: String): ActionResult {
        if (closed) return ActionResult.NotDone(null)
        if (source.halted) return ActionResult.Failed(stoppedLine)
        val r = source.removeFromDevice(vaultId)
        publish()
        return when (r) {
            is ItemResult.Ok -> ActionResult.Ok
            is ItemResult.Failed ->
                if ((r.why as? ItemFailure.NotAllowed)?.reason == ItemRefusal.VAULT_READ_ONLY) ActionResult.Failed(ContentCopy.STILL_YOURS)
                else ActionResult.Failed(ContentCopy.forFailure(r.why, ContentCopy.During.OTHER))
        }
    }

    override suspend fun renameSharedVault(vaultId: String, name: String): ActionResult = action {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@action ActionResult.Failed(ContentCopy.VAULT_NAME_REQUIRED)
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        val v = source.vaults().firstOrNull { it.vaultId == vaultId && it.type == "shared" } ?: return@action ActionResult.Failed(ContentCopy.VAULT_NOT_OPEN)
        if (v.role != VaultAccess.ROLE_OWNER) return@action ActionResult.Failed(ContentCopy.NOT_VAULT_OWNER)
        if (!v.writable) return@action ActionResult.Failed(readOnlyLine(vaultId))
        when (val r = source.renameVault(vaultId, trimmed)) {
            is ItemResult.Ok -> ActionResult.Ok
            is ItemResult.Failed -> failed(r.why, ContentCopy.During.OTHER)
        }
    }

    // ---- vault health ----

    /** The role this device may act with in [vaultId]: a vault it cannot write counts as a reader's, so core's plans refuse it. */
    private fun roleForWrite(vaultId: String): String? {
        val v = source.vaults().firstOrNull { it.vaultId == vaultId } ?: return null
        return if (!source.halted && v.writable) v.role else VaultAccess.ROLE_READER
    }

    /** A health write: an ordinary save of the item in the vault it is in now (INV-EDIT). Null, or the failure's sentence. */
    private suspend fun healthSave(itemId: String, doc: ItemDoc): String? {
        if (source.halted) return stoppedLine
        val item = source.open(itemId) ?: return ContentCopy.ITEM_GONE
        return when (val r = notingUnkept(item.doc.name, itemId) { source.save(itemId, doc, item.vaultId, emptyList(), null, null, null) }) {
            is ItemResult.Ok -> {
                ContentCopy.kept(r.value.outcome)?.let { say(it, ContentNoticeKind.QUEUED) }
                null
            }
            is ItemResult.Failed -> {
                noteSyncFailure(r.why)
                ContentCopy.forFailure(r.why, ContentCopy.During.SAVE)
            }
        }
    }

    private suspend fun healthRemove(itemId: String): String? {
        if (source.halted) return stoppedLine
        return when (val r = source.remove(itemId)) {
            is ItemResult.Ok -> {
                keptItemDeleted(itemId)
                null
            }
            is ItemResult.Failed -> {
                noteSyncFailure(r.why)
                ContentCopy.forFailure(r.why, ContentCopy.During.SAVE)
            }
        }
    }

    override fun itemHealth(): Map<String, ItemHealthLine> =
        if (closed) emptyMap() else healthPart.lines(source.items(), source.pendingSyncItemIds())

    override fun loginAges(): Map<String, LoginAgeLine> = if (closed) emptyMap() else healthPart.ages(source.items())

    override fun cardExpiry(itemId: String): CardExpiryView? {
        if (closed) return null
        val card = source.open(itemId)?.doc?.takeIf { it.type == "card" }?.card ?: return null
        val label = CardDisplay.expiryLabel(card) ?: return null
        val today = CalendarDay.of(wallMs(), kotlinx.datetime.TimeZone.currentSystemDefault())
        return CardExpiryView(
            label,
            CardDisplay.isExpired(card.expMonth, card.expYear, today.year, today.monthNumber),
            CardNormalize.composeShortExpiry(card.expMonth ?: "", card.expYear ?: ""),
        )
    }

    override fun cardBrandOf(number: String): String? = CardDisplay.brandLabel(CardNormalize.brand(number))

    override fun openHealth() {
        if (closed) return
        healthPart.open()
        publish()
    }

    override fun closeHealth() {
        healthPart.health = null
        publish()
    }

    override fun refreshHealth() = publish()

    override fun setHealthShowSnoozed(show: Boolean) {
        healthPart.health?.showSnoozed = show
        publish()
    }

    override fun dismissHealthMessage() {
        healthPart.health?.message = null
        publish()
    }

    override suspend fun checkBreaches(): ActionResult = action(readOnly = true) {
        if (source.halted) return@action ActionResult.Failed(stoppedLine)
        healthPart.checkBreaches(::publish) { !closed }
    }

    override suspend fun mergeDuplicates(signature: String): ActionResult = action { healthPart.mergeDuplicates(signature) }

    override suspend fun keepDuplicate(signature: String, keepId: String): ActionResult = action { healthPart.keepDuplicate(signature, keepId) }

    override suspend fun markNotDuplicates(signature: String): ActionResult = action { healthPart.acknowledgeCluster(signature, restoring = false) }

    override suspend fun restoreDuplicates(signature: String): ActionResult = action { healthPart.acknowledgeCluster(signature, restoring = true) }

    override fun startCheckRun(neverCheckedOnly: Boolean) {
        val rows = healthPart.view()?.staleness.orEmpty().filter { !neverCheckedOnly || it.neverChecked }
        healthPart.beginRun(rows.map { it.itemId })
        publish()
    }

    override fun checkLogin(itemId: String) {
        healthPart.beginRun(listOf(itemId))
        publish()
    }

    override fun skipCheck() {
        healthPart.health?.let(healthPart::advanceRun)
        publish()
    }

    override fun stopCheckRun() {
        healthPart.health?.let {
            it.queue = emptyList()
            it.index = 0
        }
        publish()
    }

    override suspend fun recordCheck(itemId: String, result: String): ActionResult = action { healthPart.recordCheck(itemId, result) }

    override suspend fun unsnoozeLogin(itemId: String): ActionResult = action { healthPart.unsnoozeLogin(itemId) }

    override suspend fun trashGoneLogin(): ActionResult = action { healthPart.trashGoneLogin() }

    override fun keepGoneLogin() {
        healthPart.health?.offerDelete = null
        publish()
    }

    override fun answerBadOffer(opening: Boolean) {
        val h = healthPart.health ?: return
        h.offerBad = null
        if (opening) {
            h.offerDelete = null
            h.queue = emptyList()
            h.index = 0
        }
        publish()
    }

    // ---- import and export ----

    override suspend fun importCsv(bytes: ByteArray): ActionResult = try {
        action { ports.importCsv(bytes) }
    } finally {
        bytes.fill(0)
    }

    override suspend fun setImportVault(vaultId: String): ActionResult = action { ports.setImportVault(vaultId, ::publish) }

    override suspend fun confirmImport(): ActionResult = action { ports.confirmImport(::publish) }

    override fun closeImport() {
        ports.csv = null
        if (space?.forWhat == SpaceFor.CSV_IMPORT) space = null
        publish()
    }

    /**
     * When the open export got the yes its opening asked for, on the engine's monotonic clock; null while no export holds
     * one. That one yes covers this export's files until [closeExport], the content's close (a lock, a sign-out, a
     * switch) or [EXPORT_YES_MS]; it opens no grace for anything else. Memory only.
     */
    private var exportYesAt: Long? = null

    private fun exportCovered(): Boolean {
        // With no gate no export's file is handed out: the content fails closed.
        val g = gate ?: return false
        val at = exportYesAt ?: return false
        val now = g.monotonicMs()
        return !closed && now >= at && now - at < EXPORT_YES_MS
    }

    /** Each opening of an export: a yes counts only for the export whose opening asked for it. */
    private var exportOpenings = 0L

    /**
     * Every export asks when it opens, even inside a grace (it is every item at once), and an earlier export's yes ends
     * here. The ask goes on show and the export opens meanwhile; its files answer only after that ask's yes.
     */
    override suspend fun openExport(kind: ExportKind): ActionResult {
        exportYesAt = null
        val opening = ++exportOpenings
        gate?.askForExport { yes -> if (yes && opening == exportOpenings && !closed) exportYesAt = gate?.monotonicMs() }
        return openExportAsked(kind)
    }

    private suspend fun openExportAsked(kind: ExportKind): ActionResult = action(readOnly = true) {
        // An export holds what the server has (spec 07); offline or stopped, the copy as of the last sync, said so.
        val r = runSync()
        val offline = r !is ActionResult.Ok && (sync == VaultSyncState.OFFLINE || source.halted)
        if (r is ActionResult.Failed && !offline) return@action r // a refused sync is said, never exported over
        // A copy stopped at a jump of the server's counter says so, not that the server could not be reached.
        ports.openExport(kind, offline, restored = offline && source.restoredStop)
        ActionResult.Ok
    }

    override fun setExportVault(vaultId: String, included: Boolean) {
        ports.setExportVault(vaultId, included)
        publish()
    }

    override fun setExportAttachments(include: Boolean) {
        ports.setExportAttachments(include)
        publish()
    }

    override fun closeExport() {
        exportYesAt = null
        exportOpenings++
        ports.exporting = null
        publish()
    }

    override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? =
        if (exportCovered()) asked.csv(acknowledged, plaintextAcknowledged) else null

    override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? =
        if (exportCovered()) asked.backup(passphrase, confirm) else null

    private suspend fun makeBackup(passphrase: String, confirm: String): ExportFile? {
        if (closed) return null
        try {
            return ports.backupFile(passphrase, confirm, ::publish) { !closed }
        } finally {
            publish()
        }
    }

    override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? = try {
        backupFile(passphrase.concatToString(), confirm.concatToString())
    } finally {
        passphrase.fill(0.toChar())
        confirm.fill(0.toChar())
    }

    override suspend fun backupInto(passphrase: CharArray, confirm: CharArray, places: io.silencelen.andvari.core.client.BackupPlaces): io.silencelen.andvari.core.client.BackupScratch? {
        try {
            if (closed) return null
            return ports.backupInto(passphrase.concatToString(), confirm.concatToString(), places, ::publish) { !closed }
        } finally {
            passphrase.fill(0.toChar())
            confirm.fill(0.toChar())
            publish()
        }
    }

    override fun exportSaved(fileName: String, folder: String) {
        ports.exportSaved(fileName, folder)
        publish()
    }

    override fun exportNotSaved(written: Boolean) {
        ports.exportNotSaved(written)
        publish()
    }

    // ---- sync ----

    /** The first sync of this unlock shows this device's copy before it talks to the server. */
    private suspend fun openOnce() {
        if (opened) return
        opened = true
        source.hydrate()
        // What was kept is read now, so a record this version cannot read is said at once, not at the next move. Not
        // while the server is stopped here (a fork, or a session the server ended): the copy is read, nothing written.
        if (!source.halted) moves.check()
        // The unlock's snapshot, from this device's copy, before the server is asked anything.
        writeFillSnapshot()
        publish()
    }

    override suspend fun refresh(): ActionResult = action {
        val before = notice
        val r = runSync()
        // A line the sync itself set (a kept save finished) is not covered by "Synced.".
        if (r is ActionResult.Ok && notice === before) say(ContentCopy.SYNCED, ContentNoticeKind.DONE)
        r
    }

    override fun movesWaiting(): Int? = if (closed) null else moves.waiting()

    override fun keptSavesWaiting(): Int? {
        if (closed) return null
        val all = (kept.load() as? KeptRead.Read)?.value ?: return null
        // A save whose change waits in the durable queue is counted there, once.
        val pending = source.pendingSyncItemIds()
        return all.count { it.queuedAt == null || it.newItemId !in pending }
    }

    /**
     * One kept save as one change of a policy's one attempt before the copy is removed: its files, set aside encrypted,
     * which go up first, then its item's put, sealed now. [put] is null when it cannot be sent as it was made (a file of
     * it is not on this device or could not be read, or it could not be sealed: the account locked): counted as not sent.
     * [sealAbove] seals the same put again, under the same change id, above a top the attempt read (the highest counter
     * among the item's archived versions, for a put over a row that carries the conflict flag); null where it cannot.
     */
    internal class KeptChange(
        val itemId: String,
        val vaultId: String,
        val files: List<Pair<String, ByteArray>>,
        val put: io.silencelen.andvari.core.model.wire.Mutation?,
        val sealAbove: (Long) -> io.silencelen.andvari.core.model.wire.Mutation? = { null },
    )

    /**
     * The saves counted by [keptSavesWaiting], each as a [KeptChange], sealed while the account is open: what the attempt
     * then sends needs no key. A save the server already holds with its files is not one. Null when they cannot be read.
     * The put is built as [finishKept] builds it (a save older than what happened since adds only its files to the item
     * as it is now) under an id derived from the save, so a second attempt sends the same change, which the server takes
     * once.
     */
    internal fun keptChangesForAttempt(): List<KeptChange>? {
        if (closed) return null
        val all = (kept.load() as? KeptRead.Read)?.value ?: return null
        val pending = source.pendingSyncItemIds()
        return all.filter { (it.queuedAt == null || it.newItemId !in pending) && !landed(it) }.map { keptChange(it) }
    }

    private fun keptChange(p: KeptSave): KeptChange {
        val refs = p.doc.attachments.associateBy { it.id }
        val files = ArrayList<Pair<String, ByteArray>>()
        for (id in p.newFiles) {
            val sealed = if (refs[id] == null) null else (kept.blob(id) as? KeptRead.Read)?.value
            sealed ?: return KeptChange(p.newItemId, p.vaultId, emptyList(), null)
            files += id to sealed
        }
        val current = p.itemId?.let { source.open(it) }
        val older = keptOlder(p, current)
        val doc = finishedDoc(p, current, older, overHeldChange(p, current))
        // A later one goes from the revision its editor opened on where the record holds one ([KeptSave.openedRev]).
        val base = if (older) current!!.rev else p.openedRev ?: p.baseRev
        val mutationId = Bytes.uuidV4FromBytes(crypto.sha256("kept-save|${p.id}|$base".encodeToByteArray()))
        fun sealed(top: Long?) = try {
            (source.sealedPut(mutationId, p.newItemId, doc, p.vaultId, base, isNew = p.itemId == null, top = top) as? ItemResult.Ok)?.value
        } catch (e: KeysGoneException) {
            null // locked: nothing is sealed, and the save counts as not sent
        }
        return KeptChange(p.newItemId, p.vaultId, files, sealed(null)) { top -> sealed(top) }
    }

    /**
     * The item [p] would be finished as ([finishKept]): a save older than what happened since ([older], [keptOlder]) adds
     * only its new files to the item as it is now ([current]). A later one over an item that a change made before it
     * moved or has waiting in the queue ([keepHeld]) keeps the files [current] holds that it did not name or take off
     * (an earlier save kept to finish, whose files this save's editor never saw); its own document otherwise.
     */
    private fun finishedDoc(p: KeptSave, current: VaultItem?, older: Boolean, keepHeld: Boolean = false): ItemDoc = when {
        current == null -> p.doc
        older -> current.doc.copy(attachments = current.doc.attachments.filter { it.id !in p.newFiles } + p.doc.attachments.filter { it.id in p.newFiles })
        keepHeld -> {
            val named = p.doc.attachments.mapTo(HashSet()) { it.id }
            p.doc.copy(attachments = p.doc.attachments + current.doc.attachments.filter { it.id !in named && it.id !in p.removedFiles })
        }
        else -> p.doc
    }

    /** Whether a later save [p] goes over a change made before it ([finishedDoc]'s keepHeld): [current] moved, or a change of it waits. */
    private fun overHeldChange(p: KeptSave, current: VaultItem?): Boolean =
        current != null && (current.rev != p.baseRev || (p.itemId != null && p.itemId in source.pendingSyncItemIds()))

    /**
     * The saves kept to finish that a backup file holds (spec 07 §2.4): those counted by
     * [keptSavesWaiting] that the server does not hold with their files, each as the item it would be finished as, and the
     * files every kept save set aside here (a save whose change waits in the queue is in the items already; its files are
     * here too). Null when there are none, or they cannot be read now (locked, or a record this version cannot read).
     */
    private fun keptForBackup(): KeptForBackup? {
        if (closed) return null
        val all = (kept.load() as? KeptRead.Read)?.value ?: return null
        if (all.isEmpty()) return null
        val pending = source.pendingSyncItemIds()
        // The changes refused and set aside that a backup file takes (a stopped copy's only, as the file's own items).
        val refused by lazy { if (source.restoredStop) source.openRefusedChanges().associateBy { it.itemId } else emptyMap() }
        val waiting = all.filter { (it.queuedAt == null || it.newItemId !in pending) && !landed(it) }
        // Of several saves of one item, the one made last stands for the item (the others' files come in through
        // [withEarlierFiles]): never the last in the record, where a save kept again moves to the end. A record of a build
        // before [KeptSave.keptBefore] tells no order, and reads as before: the last in the record.
        val items = waiting.groupBy { it.newItemId }.values.map { saves ->
            saves.withIndex().maxWith(compareBy({ madeAfter(it.value, all) }, { it.index })).value
        }.map { p ->
            val current = p.itemId?.let { source.open(it) }
            val older = keptOlder(p, current)
            // The older one goes over the latest change of its item this device holds, a refused one included.
            val over = if (older && p.before != null) refused[p.newItemId] ?: current else current
            val doc = finishedDoc(p, over, older)
            // An older one also takes the files of the saves before it, each laid over the item as a finish lays them.
            VaultItem(p.newItemId, current?.vaultId ?: p.vaultId, current?.rev ?: 0L, current?.updatedAt ?: wallMs(), withEarlierFiles(p, doc, all, current))
        }
        val named = all.flatMapTo(HashSet()) { it.newFiles }
        val bound = all.groupBy { it.newItemId }.mapValues { (_, saves) -> saves.flatMapTo(HashSet()) { it.newFiles } }
        return KeptForBackup(items, bound) { id -> if (id in named) (kept.blob(id) as? KeptRead.Read)?.value else null }
    }

    /** How many of the other saves of [q]'s item in [all] were kept before it ([KeptSave.keptBefore]): its place in the order made. */
    private fun madeAfter(q: KeptSave, all: List<KeptSave>): Int =
        all.count { it.id != q.id && it.newItemId == q.newItemId && q.keptBefore?.contains(it.id) == true }

    /**
     * [doc], the later save [p] as a backup file holds it, with the new files of the earlier saves of its item kept to
     * finish ([KeptSave.keptBefore], in the order they were kept) that [p] did not name or take off, as [finishKept] gives
     * them to it after those saves finished: one that is not the older one keeps of the files before it those it names and
     * did not take off, and adds its own; an older one ([keptOlder], judged against [current]) only adds its own. [p] may
     * itself be the older one: its [doc] is then the item as this device holds it with [p]'s own files.
     */
    private fun withEarlierFiles(p: KeptSave, doc: ItemDoc, all: List<KeptSave>, current: VaultItem?): ItemDoc {
        val ids = p.keptBefore ?: return doc
        // In the order made, as the later save is picked: by [madeAfter] among the saves that still wait (a note's length
        // also counts saves given up long ago), the place in the record deciding a tie (the sort is stable).
        val earlier = all.filter { it.id in ids && it.newItemId == p.newItemId }.sortedBy { madeAfter(it, all) }
        var files = emptyList<AttachmentRef>()
        for (q in earlier) {
            val own = q.doc.attachments.filter { it.id in q.newFiles }
            files = if (keptOlder(q, current)) files.filter { it.id !in q.newFiles } + own else {
                val named = q.doc.attachments.mapTo(HashSet()) { it.id }
                val before = files.mapTo(HashSet()) { it.id }
                q.doc.attachments.filter { it.id in q.newFiles || it.id in before } + files.filter { it.id !in named && it.id !in q.removedFiles }
            }
        }
        val named = doc.attachments.mapTo(HashSet()) { it.id }
        val added = files.filter { it.id !in named && it.id !in p.removedFiles }
        return if (added.isEmpty()) doc else doc.copy(attachments = doc.attachments + added)
    }

    override suspend fun syncQuietly(): ActionResult {
        if (closed) return ActionResult.NotDone(null)
        writing.update { it + 1 }
        return try {
            val r = runSync()
            // A refusal of this device's own writes is never silent, even when nobody asked for the sync.
            if (r is ActionResult.Failed && lastSyncDenied) error = r.message
            if (closed) ActionResult.NotDone(null) else r
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (closed) ActionResult.NotDone(null) else ActionResult.Failed(ContentCopy.SYNC_FAILED)
        } finally {
            publish()
            writing.update { it - 1 }
        }
    }

    /** The last sync completed and the server denied some of this device's own writes ([ItemFailure.Denied]). */
    private var lastSyncDenied = false

    private suspend fun runSync(): ActionResult {
        lastSyncDenied = false
        openOnce()
        if (source.halted) return ActionResult.Failed(stoppedLine)
        syncs++
        publish()
        try {
            return when (val r = source.sync()) {
                is ItemResult.Ok -> {
                    sync = VaultSyncState.SYNCED
                    ports.lastSyncedAt = wallMs()
                    saves?.pulled()
                    // Pull first, then decide (round-10 review 5): a kept save is judged against the server's copy.
                    giveUpRefusedKeptSaves()
                    resumeKeptSaves()
                    settleQueuedKeptSaves()
                    readQueue()
                    writeFillSnapshot()
                    // "Last used" for Health: once per unlock, and after every sync while its screen is open.
                    if (healthPart.usageWanted && !closed) healthPart.readUsage()
                    ActionResult.Ok
                }
                is ItemResult.Failed -> {
                    lastSyncDenied = r.why is ItemFailure.Denied
                    // The cycle completed, with some of this device's writes refused: the snapshot follows what is held,
                    // and a save kept for a change the server refused for good is let go and said.
                    if (lastSyncDenied) {
                        giveUpRefusedKeptSaves()
                        writeFillSnapshot()
                    }
                    failed(r.why, ContentCopy.During.SYNC)
                }
            }
        } finally {
            syncs--
        }
    }

    /** What a failure says about the server, as [ContentState.sync] shows it. */
    private fun noteSyncFailure(why: ItemFailure) {
        sync = when (why) {
            is ItemFailure.Unreachable -> VaultSyncState.OFFLINE
            is ItemFailure.Rollback -> VaultSyncState.ROLLBACK
            // Halted for the policy's wipe is not a stopped server: the state stays as it was.
            ItemFailure.Halted -> if (host.removingForPolicy()) return else VaultSyncState.STOPPED
            is ItemFailure.Refused -> VaultSyncState.REFUSED
            // The cycle completed; only some of this device's own writes were refused.
            is ItemFailure.Denied -> VaultSyncState.SYNCED
            is ItemFailure.NotAllowed, is ItemFailure.Corrupt -> return
        }
    }

    override fun dismissError() {
        error = null
        space = null
        publish()
    }

    override fun dismissNotice() {
        notice = null
        noticeKind = null
        lockCut = emptyList()
        publish()
    }

    // ---- the list's rows ----

    /**
     * One row of a list. [vault] is the item's vault as this build read it (null: the device holds no such vault, as for
     * a held copy of one that went), so nothing here reads a vault, the server or a key per row.
     */
    private fun summaryOf(item: VaultItem, pending: Boolean, vault: VaultView?, stopped: Boolean): ItemSummary {
        val doc = item.doc
        val first = doc.login?.uris?.firstOrNull()
        // The brand is worked out from the number, never read from the stored field (another writer may have left it stale);
        // a closed form keeps the brand and the last four digits worked out so when it was closed.
        val isCard = doc.card != null && doc.type == "card"
        val lastFour = if (isCard) ItemClosed.cardLastFour(doc) else null
        // A list row shows what the item's writer chose: each part is one safe line ([ItemText.label]).
        return ItemSummary(
            itemId = item.itemId, name = ItemText.label(doc.name), type = doc.type,
            username = doc.login?.username?.let { ItemText.label(it) }?.ifEmpty { null },
            host = first?.let(::hostOf)?.let { ItemText.label(it) }?.ifEmpty { null },
            favorite = doc.favorite, hasTotp = ItemClosed.hasTotp(doc), pendingSync = pending,
            vaultId = item.vaultId,
            vaultName = vault?.name?.let { ItemText.label(it) }?.ifEmpty { null },
            sharedVault = vault != null && vault.type != "personal",
            cardBrand = lastFour?.let { CardDisplay.brandLabel(ItemClosed.cardBrand(doc)) },
            cardLastFour = lastFour,
            updatedAt = item.updatedAt,
            // The rule of [itemDetail]'s `editable`, from the same vault row.
            editable = !stopped && doc.type in EDITABLE_TYPES && vault?.writable == true,
            // The rule of [itemDetail]'s `passkey`.
            hasPasskey = shownPasskey(doc) != null,
        )
    }

    internal companion object {
        val EDITABLE_TYPES = setOf("login", "card", "note")

        /** The host's log code of a state not built because the account's keys were wiped; its detail is the call. */
        const val KEYS_WIPED_EVENT = "content.keys-wiped"

        /** COSE ES256, the only algorithm a passkey is used with (spec 08 §1). */
        const val PASSKEY_ALG_ES256 = -7L

        /** The order of passkey records (spec 08 §8): created last first, then the item changed last, then the smaller id. */
        val PASSKEY_ORDER: Comparator<VaultItem> =
            compareByDescending<VaultItem> { it.doc.login?.passkey?.createdAt ?: Long.MIN_VALUE }.thenByDescending { it.updatedAt }.thenBy { it.itemId }
        const val CARD_NUMBER_MAX_DIGITS = 19
        const val NEW_ITEM = "new"

        /** The [saving] key of a new login a passkey's save writes: never an editor's, so neither waits on the other. */
        const val NEW_PASSKEY_LOGIN = "new passkey login"

        /** What [observe] answers once closed: nothing was registered, so closing it does nothing. */
        private val NO_SUBSCRIPTION: Subscription = object : Subscription {
            override fun close() {}
        }

        /** Releases of one item closer together than this are one use ([used]). */
        const val USE_WINDOW_MS = 60_000L

        /** How long the yes an export's opening asked for covers its files at most, on the monotonic clock. */
        const val EXPORT_YES_MS = 10 * 60_000L

        private val tokens = kotlinx.atomicfu.locks.SynchronizedObject()
        private var lastNoticeToken = 0L

        /** A notice's token ([say]): one counter for every content of the process, so no two notices share one. */
        fun nextNoticeToken(): Long = kotlinx.atomicfu.locks.synchronized(tokens) { ++lastNoticeToken }

        /**
         * A kept file this unlock put on the server less than this long ago is not sent again before a drain: the server
         * keeps an upload no item names for a day, so half a day leaves the margin.
         */
        const val KEPT_FILE_RESEND_AFTER_MS = 12L * 60 * 60 * 1000

        /** A fresh canonical id (an item, an attachment). */
        fun freshId(crypto: CryptoProvider): String = Bytes.uuidV4FromBytes(crypto.randomBytes(16))

        /**
         * The name, the username, every web address and a card's brand and last four, on any part (parity with web,
         * desktop and Android). Notes are matched by whole words through the notes word index ([ContentNoteWords]).
         */
        fun matches(item: VaultItem, q: String): Boolean {
            if (q.isEmpty()) return true
            val d = item.doc
            return d.name.lowercase().contains(q) ||
                (d.login?.username ?: "").lowercase().contains(q) ||
                (d.login?.uris ?: emptyList()).any { it.lowercase().contains(q) } ||
                (d.type == "card" && CardDisplay.subtitle(d).lowercase().contains(q))
        }

        /** The host of a stored web address, for display: "https://user@login.example.com:8443/x" is login.example.com. */
        fun hostOf(uri: String): String? {
            val afterScheme = uri.substringAfter("://", uri)
            val authority = afterScheme.takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
            val host = if (authority.startsWith("[")) authority.substringBefore(']').plus("]") else authority.substringBefore(':')
            return host.lowercase().ifEmpty { null }
        }
    }
}
