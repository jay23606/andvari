package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.DeletedVaultView
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.AttachmentContent
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.DuplicateClusterView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinkLifetimes
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.MoveNote
import io.silencelen.andvari.core.app.MoveNotes
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.WaitingChange
import io.silencelen.andvari.core.app.WaitingChanges
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingResult
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.NewAccountRememberedNotice
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.OwnNameResult
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.PendingShareRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepKey
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.app.fromNoEditor
import io.silencelen.andvari.core.crypto.platformSha256
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * The iPhone app's state holder: a thin layer over [AppApi], the twin of the Android app's, kept in the shared code so
 * that it is tested on the JVM against the engine's fake and the real engine, and the Swift screens only draw it. The
 * engine owns where the app is ([AppApi.snapshots]); this holds only what the engine leaves to the app:
 *
 * - **What an intent answered**, to show in place ([said]) on the screen it was answered on. It goes as soon as the
 *   screen changes, so a refusal never lingers on a screen it was not about.
 * - **The update notice**: where the engine's state says it shows ([updateNoticeOn]).
 * - **A tapped app link** ([openLink]). The engine holds no link across a lock or a start, so it is kept here and
 *   handed to [AppApi.openAppLink] once a person can see what it opens. Only `https://<join host>/l` is taken: a device
 *   link (`/d`) is never an app link.
 * - **Faults it contained** ([wentWrong]) and **the open vault's content**, every call on it contained ([content]).
 *
 * Every value it hands a screen is an engine value or one of its own ([Said], [WentWrong], [ModelLine]): it holds no
 * sentence, so nothing a server sends becomes a line here; the iPhone app puts words to each line.
 *
 * Unlike the Android app's model it keeps no autofill records: the iPhone has no browsers it trusts and no apps it
 * remembers for filling, so nothing here clears or owns such records. It takes no platform lifecycle either: the Swift
 * app calls [start], [returnedToForeground] and [networkReturned] as its own events come.
 *
 * @param joinBase the product origin whose `/l` path is this app's one app link.
 * @param monotonicMs a clock that keeps counting while the device sleeps and that the person cannot set.
 * @param sessionFileUnreadable the saved session is there but could not be opened (its key is gone), so the engine
 *   reads "no session": the person lands on the first screen, and [savedSignInUnreadable] says why.
 * @param sessionReplaced a new session opened ([AppPhase.UNLOCKED]): the unreadable file has been replaced and its kept
 *   copy may go.
 * @param keptAppearance the phone's read of the appearance this device keeps, as the plain value [IphoneAppearance.kept]
 *   names; null where it keeps none. Read at each drawing of Settings ([appearanceKept]), never kept here.
 * @param keepAppearance the phone's write of a new appearance, the plain value [IphoneAppearance.kept] of the choice
 *   ([chooseAppearance]). Nothing of it reaches the engine.
 */
class IphoneTrustModel(
    val api: AppApi,
    private val scope: CoroutineScope,
    private val joinBase: String,
    private val monotonicMs: () -> Long,
    private val sessionFileUnreadable: () -> Boolean = { false },
    private val sessionReplaced: () -> Unit = {},
    private val keptAppearance: () -> String? = { null },
    private val keepAppearance: (String) -> Unit = {},
) {
    private val unreadableFlow = MutableStateFlow(false)
    private var unreadableDismissed = false

    /** Show the first screen's "this device's saved sign-in could not be read". */
    val savedSignInUnreadable: StateFlow<Boolean> get() = unreadableFlow

    fun dismissSavedSignInNotice() {
        unreadableDismissed = true
        unreadableFlow.value = false
    }

    private val contentFlow = MutableStateFlow<VaultContent?>(null)

    /** The account (its email and id) whose opening [GuardedContent.opening] the content on show belongs to; null with none. */
    private var openingAccount: String? = null

    /**
     * The open vault's content: [AppApi.content], read again whenever a snapshot arrives, and null in every phase but
     * [AppPhase.UNLOCKED]. The engine makes a new instance at every unlock and closes the old one at a lock; a content
     * this model no longer hands is also retired here, so a screen that kept it gets nothing more from it.
     */
    val content: StateFlow<VaultContent?> get() = contentFlow

    private fun refreshContent(s: AppSnapshot) {
        if (s.phase != AppPhase.LOCKED) lockLeaves++
        // With no session standing, the offer's step kept for a page gone before its save answered goes unsaid.
        if (s.phase != AppPhase.LOCKED && s.phase != AppPhase.UNLOCKED) offerSaved = null
        // The vault open in front: a lock from here on is made in front of the person, and asks nothing by itself.
        if (s.phase == AppPhase.UNLOCKED && !away) quickMayAskByItself = false
        val now = if (!lockFailed(s) && s.phase == AppPhase.UNLOCKED) api.content else null
        val old = contentFlow.value as? GuardedContent
        // Every content [contentNow] handed over another than the open vault's is retired, as the flow's one is below.
        val gone = handedEarly.filter { it.inner !== now }
        handedEarly.removeAll(gone)
        for (g in gone) g.retire()
        if (old?.inner === now) return
        // The item on show was of the content that goes, and so was the new item's editor. The earlier
        // versions the old content read for its page are closed first, as the way back does ([letGoHistory]), and so is
        // the choices of another vault, with no cancel of their unfinished move or copy ([letGoMove]).
        letGoGenerated()
        contained { letGoMove(cancel = false) }
        contained { letGoHistory() }
        // The editor's draft of files is closed in the content it was opened in, before that content is retired.
        letGoEditorDraft()
        itemFlow.value = null
        letGoSettingsCopySign()
        listRecent = false
        listKindHeld = IphoneVaultRows.KIND_ALL
        listVaultHeld = IphoneVaultRows.VAULT_ALL
        trashSaidHeld = null
        trashOpening = null
        letGoTrash()
        trashActing = null
        closeHeldTrash(old)
        syncNowSaidHeld = null
        syncNowSaidOutcome = null
        syncNowRunning = null
        // The pulls to sync that wait end with the content they waited on: no end of its sync is awaited any more.
        endEverySyncWait()
        adding = null
        if (settingsFor != null) {
            settingsFor = null
            shutSettingsSignOutAsk()
            keepUnknownDeletion()
        }
        // A forget question of the server's card was drawn over the content that goes, on Settings or above the vault.
        shutVaultForgetServerAsk()
        letGoBackup()
        letGoDevicesOpen()
        letGoDeletionOpen()
        letGoTwoStepOpen()
        letGoPasswordChange()
        letGoRecovery()
        letGoQuickUnlock()
        letGoAutofillSettingsAsk()
        sharingFor = null
        sharingKeepsMembers = false
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
        memberNumbers.clear()
        // The numbers of the Links page's waiting shares were given in an opening of the content that goes.
        letGoLinksShareNumbers()
        importSource = null
        // The content that goes is asked to close the health view opened for it, before it is retired below.
        letGoHealth()
        // The offer's step said over the content that goes was said once: it is never said again in a later opening. One
        // not said yet waits for its account's open vault ([offerSavedOnShow]).
        if (offerSaved?.said == true) offerSaved = null
        // What a lock cut short is the next unlock's content's to say: the model keeps nothing of the closed content.
        // The opening goes on only where the vault was composed again with no lock between (the content never went to
        // null) for the same account: the policy's wipe of the copy, after which the account goes on from the server.
        val account = s.account?.accountId?.let { s.account.email + "|" + it }
        val opening = if (old != null && now != null && account != null && account == openingAccount) old.opening else Any()
        openingAccount = if (now != null) account else null
        contentFlow.value = now?.let { GuardedContent(it, opening, ::fault) }
        // The state's follower lets go of the old content first: retiring it can throw, and no item may stay in the flow then.
        followContentState(contentFlow.value as? GuardedContent)
        // Inside a two-step set-up the new content opens on Settings, as Android lands there after an unlock, so that
        // the card with its key stands where the person sees it. Nothing of the key is read for this.
        val landing = listedContent()
        val landingAccount = s.account
        if (landing != null && landingAccount != null && landingAccount.twoStep?.enrolment != null && IphoneTwoStepRows.offered(landingAccount)) {
            settingsFor = landing
            backupPageOpens()
        }
        old?.retire()
        // A fault said about the last unlock's content is not about this one.
        if (now != null) wentWrongFlow.value = null
    }

    private val contentStateFlow = MutableStateFlow<ContentState?>(null)

    /** The one subscription that feeds [contentState], to the content [content] hands now; null with none. */
    private var contentStateFeed: Subscription? = null

    /**
     * The state of the content [content] hands now (its items as the query filters them, the query, the sync): it moves
     * whenever that content's state changes, while [content] keeps the same object. Null while no vault is open; a
     * content no longer handed is let go of at once, so nothing of its state stays here.
     */
    val contentState: StateFlow<ContentState?> get() = contentStateFlow

    /**
     * Follow the state of [shown], the content handed now, and let go of the one followed before. Every state it hands
     * is taken here, whatever page stands, so a held message of sync now is let go here ([followSyncNowSaid]).
     */
    private fun followContentState(shown: GuardedContent?) {
        contentStateFeed?.close()
        contentStateFeed = null
        contentStateFlow.value = null
        if (shown == null) return
        contentStateFeed = shown.observe { st ->
            if (!shown.retired && contentFlow.value === shown) {
                followSyncNowSaid(st)
                followPendingShown(st)
                contentStateFlow.value = st
                // The engine's own sync ended: the pulls that waited for it end now.
                if (!st.syncing) endSyncWaits(ownSyncEnds)
            }
        }
    }

    /**
     * A new state [st] of the content handed now: a message of sync now that is held goes for good, with the outcome kept
     * beside it, once the state says another outcome than the one kept. A later state that says the kept outcome again
     * brings nothing back.
     */
    private fun followSyncNowSaid(st: ContentState) {
        if (syncNowSaidHeld == null) return
        if (st.sync != syncNowSaidOutcome) {
            syncNowSaidHeld = null
            syncNowSaidOutcome = null
        }
    }

    /**
     * The item whose own page is on show: its [itemId], and the opening of the vault it was opened in
     * ([GuardedContent.opening]). It holds no detail of the item: a page reads the content's detail at every build. The
     * secrets the person asked to see on that page are held here only ([shown]), so whatever lets go of the item lets go
     * of them with it; a show or a hide makes a new one. Its text, when printed, holds none of them. The page's sign that a
     * copy was made is held here too, as the mark of the press and a time ([copied], [copiedUntil]), never the copied text.
     * So is the delete of the page: its question standing ([deleteAsked]), a delete running ([deleting]) and the engine's
     * message of a delete that was not done ([deleteSaid]). So is the editor that stands on the page ([editor]), which goes
     * with the item. So is the bad-password offer's new password on the page ([offer]): its save running, or the next step
     * once it answered.
     */
    class ItemOnShow internal constructor(
        val itemId: String,
        internal val opening: Any,
        /** The secrets shown on the page, as the engine read them at the person's press; empty when the page opens. */
        internal val shown: Map<SecretField, String>,
        /** The model that holds this item, for what its page reads at a tap ([secretToCopy], [clipboardClearMs]). */
        internal val owner: IphoneTrustModel,
        /** The mark of the copy made last on the page: its press's id without the item's id; null when none stands. */
        internal val copied: String? = null,
        /** The model's clock time until which [copied] stands; the first tick at or after it takes the sign away. */
        internal val copiedUntil: Long = 0L,
        /** The question whether to delete the item stands on the page ([askDeleteItem]). */
        internal val deleteAsked: Boolean = false,
        /** The item's delete, launched from this page's question, has not answered yet ([deleteItemAnswering]). */
        internal val deleting: Boolean = false,
        /** The engine's message of a delete that was not done, said on the page; null for none. Never a secret. */
        internal val deleteSaid: String? = null,
        /** The editor standing on the page in place of its own rows ([openItemEditor]); null for none. */
        val editor: ItemEditor? = null,
        /** The question whether to restore an earlier version stands on the page, for that version ([askRestoreVersion]). */
        internal val versionAsk: VersionAsk? = null,
        /**
         * The passwords of earlier versions shown on the page, by the version's rev, as the engine read them at the
         * person's press ([showVersionPassword]); empty when the page opens and whenever its earlier versions are let go.
         */
        internal val versionShown: Map<Long, String> = emptyMap(),
        /** The engine's message of an open of the earlier versions or of a restore that was not done; null for none. */
        internal val historySaid: String? = null,
        /**
         * The choices of another vault to move or copy the item to stand open on the page ([openMoveChoices]): a token
         * made for this opening of them, which their presses carry; null while they are closed.
         */
        internal val moveOpen: Any? = null,
        /** A move or copy launched from the open choices has not answered yet ([moveOrCopyAnswering]). */
        internal val moving: Boolean = false,
        /** The engine's message of a move or copy that was not done, said above the choices; null for none. Never a secret. */
        internal val moveSaid: String? = null,
        /** What the page's files hold ([saveItemFileAnswering]): never a byte of a file. A page opened anew holds a new one. */
        internal val files: PageFiles = PageFiles(Any()),
        /** The question whether to remove the login's passkey stands on the page ([askRemovePasskey]). */
        internal val passkeyAsked: Boolean = false,
        /** The removal of the passkey, launched from this page's question, has not answered yet ([removePasskeyAnswering]). */
        internal val passkeyRemoving: Boolean = false,
        /** The content's message of a removal of the passkey that was not done, said on the page; null for none. Never a secret. */
        internal val passkeySaid: String? = null,
        /** The one-time code shown on the page, as the ask answered it ([showCode]); null while it is not shown. */
        internal val code: ShownCode? = null,
        /** The bad-password offer's new password on the page ([makeBadOfferPassword]); null for none. */
        internal val offer: OfferStep? = null,
    ) {
        /** This page made anew with [shown] and the sign of a copy, its delete, its editor and its earlier versions carried over. */
        internal fun remade(shown: Map<SecretField, String>, copied: String?, copiedUntil: Long): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with its delete as given, everything else carried over. */
        internal fun withDelete(asked: Boolean, running: Boolean, said: String?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, asked, running, said, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with [editor] standing on it (null for none), everything else carried over. */
        internal fun withEditor(editor: ItemEditor?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with the question of a restore and the message of its earlier versions as given, everything else carried over. */
        internal fun withVersions(ask: VersionAsk?, said: String?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, ask, versionShown, said, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with the earlier versions' passwords shown as given ([versionShown]), everything else carried over. */
        internal fun withVersionShown(versionShown: Map<Long, String>): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with its choices of another vault as given ([moveOpen], [moving], [moveSaid]), everything else carried over. */
        internal fun withMove(open: Any?, running: Boolean, said: String?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, open, running, said, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with what its files hold as given ([files]), everything else carried over. */
        internal fun withFiles(files: PageFiles): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with the removal of its passkey as given ([passkeyAsked], [passkeyRemoving], [passkeySaid]), everything else carried over. */
        internal fun withPasskey(asked: Boolean, running: Boolean, said: String?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, asked, running, said, code, offer)

        /** This page made anew with the one-time code shown as given ([code], null for none), everything else carried over. */
        internal fun withCode(code: ShownCode?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)

        /** This page made anew with the offer's new password as given ([offer], null for none), everything else carried over. */
        internal fun withOffer(offer: OfferStep?): ItemOnShow =
            ItemOnShow(itemId, opening, shown, owner, copied, copiedUntil, deleteAsked, deleting, deleteSaid, editor, versionAsk, versionShown, historySaid, moveOpen, moving, moveSaid, files, passkeyAsked, passkeyRemoving, passkeySaid, code, offer)
    }

    /**
     * The bad-password offer's new password on its login's own page ([makeBadOfferPassword]): its save runs and the page
     * waits for it ([SAVING]); or the save answered done and the page says the next step: saved on the server
     * ([SAVED]), or waiting on this device ([WAITING]), the content's own notice above saying so.
     */
    internal enum class OfferStep { SAVING, SAVED, WAITING }

    /**
     * The one-time code shown on an item's page, as the ask answered it at the person's press ([showCode]): its [text] and
     * the model's clock time until which it holds ([until]), counted from its seconds left at the answer; [periodMs] is its
     * period, so a clock that went back takes it off too. Its printed form holds no code.
     */
    class ShownCode internal constructor(internal val text: String, internal val until: Long, internal val periodMs: Long) {
        /** Whether it no longer holds at the model's clock time [now]. */
        internal fun over(now: Long): Boolean = now >= until || until - now > periodMs

        /** Its whole seconds left at [now], at least 1 while it holds. */
        internal fun secondsLeft(now: Long): Long = ((until - now + 999L) / 1_000L).coerceAtLeast(1L)

        override fun toString(): String = "ShownCode"
    }

    /**
     * What an item's page holds of its files: the mark of this opening of the page ([opening]), which its Save presses
     * carry; the mark of the read its press asked, while it runs ([asked]); the engine's message of a read that gave no
     * file ([said]) or the stopped copy's line ([stopped]), said under the label. It never holds a byte of a file.
     */
    class PageFiles internal constructor(
        internal val opening: Any,
        internal val asked: Any? = null,
        internal val said: String? = null,
        internal val stopped: Boolean = false,
    )

    /** The earlier version a restore question asks about: its [rev] and when it was archived ([archivedAtMs]). */
    class VersionAsk internal constructor(val rev: Long, val archivedAtMs: Long)

    /**
     * The editor standing on an item's page: its [number], never used twice in this model's life, which stands in the id
     * of each of its rows, so that nothing kept from one editor acts in another; and whether its question for leaving
     * stands ([leaveAsked]); a save of it running ([saving]) and the engine's message of a save that was not done
     * ([said]); and which fields' starts it handed out ([handedOut]). It holds nothing of the item.
     */
    class ItemEditor internal constructor(
        val number: Long,
        val leaveAsked: Boolean,
        /** Its save, launched by its press ([saveItemAnswering]), has not answered yet. */
        internal val saving: Boolean = false,
        /** The engine's message of a save that was not done, said in the editor; null for none. Never a secret. */
        internal val said: String? = null,
        /**
         * The fields whose start this editor handed out ([editorStart]): field names only, never a text. Not watched (a
         * mark draws nothing), and the same set through every remake of this editor, so that it belongs to this
         * editor's number alone; a new editor starts with none.
         */
        internal val handedOut: MutableSet<EditField> = HashSet(),
        /** The question of its Generate press over a typed password, where one stands: a mark of that text, never the text. */
        internal val generateAsk: GenerateAsk? = null,
        /** The password its Generate press made, until the password field's next ask; the same hold through every remake. */
        internal val generated: GeneratedHold = GeneratedHold(),
        /**
         * The stored secrets its Show presses brought through the ask ([showInItemEditor]): each held until that field's
         * next ask, which hands it out once and lets go of it, and the fields shown so far, which this editor no longer
         * keeps. The same hold through every remake; a new editor starts with none.
         */
        internal val revealed: RevealHold = RevealHold(),
    ) {
        /** This editor with its question for leaving as given, its save and its marks carried over. */
        internal fun asking(asked: Boolean): ItemEditor = ItemEditor(number, asked, saving, said, handedOut, generateAsk, generated, revealed)

        /** This editor with its save as given, its question and its marks carried over. */
        internal fun withSave(running: Boolean, message: String?): ItemEditor = ItemEditor(number, leaveAsked, running, message, handedOut, generateAsk, generated, revealed)

        /** This editor with the Generate press's question as given (null for none), everything else carried over. */
        internal fun withGenerateAsk(ask: GenerateAsk?): ItemEditor = ItemEditor(number, leaveAsked, saving, said, handedOut, ask, generated, revealed)
    }

    /**
     * What an editor's Show presses brought: the [texts] waiting for their field's next ask (each handed out once and let
     * go of then, and all let go of with the editor), and the fields [shown], which the editor no longer keeps: their
     * start was the stored secret, so what is typed there is saved as typed, the empty text too (it clears the secret).
     */
    internal class RevealHold {
        internal val texts: MutableMap<EditField, String> = HashMap()
        internal val shown: MutableSet<EditField> = HashSet()
    }

    /**
     * The question of an editor's Generate press over a password the person typed: a SHA-256 digest over a [salt] made
     * at this ask and that text. It tells only whether a text handed later is the same one; it never holds the text.
     */
    internal class GenerateAsk(internal val salt: ByteArray, internal val digest: ByteArray) {
        /** [text] is the text this question was asked over. */
        internal fun isOver(text: String): Boolean = digest.contentEquals(markOf(salt, text))

        internal companion object {
            /** A question over [text], with a fresh salt. */
            fun over(text: String): GenerateAsk {
                val salt = Random.Default.nextBytes(32)
                return GenerateAsk(salt, markOf(salt, text))
            }

            /** The digest of [salt] followed by [text]'s bytes; the joined bytes are wiped once the digest is made. */
            private fun markOf(salt: ByteArray, text: String): ByteArray {
                val bytes = text.encodeToByteArray()
                val joined = salt + bytes
                try {
                    return platformSha256(joined)
                } finally {
                    bytes.fill(0)
                    joined.fill(0)
                }
            }
        }
    }

    /**
     * The one password an editor's Generate press made, held from the press until the password field's next ask, which
     * hands it out once and lets go of it; let go too at every other press of that editor, at its leaving and with it. A
     * Generate press lets go of it only where it makes a password anew; one that only asks, or does nothing, keeps it.
     */
    internal class GeneratedHold {
        internal var text: String? = null
    }

    /**
     * The editor of a new item, standing in place of the vault's list: the item's [kind] as the engine's detail names it,
     * its [number], counted with the item editors' so that no number is used twice in this model's life; the [opening] of
     * the content it was opened in; the vault the person chose for it ([vaultId], null while none was chosen); whether its
     * question for leaving stands ([leaveAsked]); a save of it running ([saving]) and the engine's message of a save that
     * was not done ([said]). It holds nothing typed.
     */
    class AddingItem internal constructor(
        val kind: String,
        val number: Long,
        internal val opening: Any,
        /** The vault the person chose among those offered for a new item; null for none chosen. */
        internal val vaultId: String?,
        val leaveAsked: Boolean,
        /** Its save, launched by its press ([saveAddingItemAnswering]), has not answered yet. */
        internal val saving: Boolean,
        /** The engine's message of a save that was not done, said in the editor; null for none. */
        internal val said: String?,
        /** The question of its Generate press over a typed password, where one stands: a mark of that text, never the text. */
        internal val generateAsk: GenerateAsk? = null,
        /** The password its Generate press made, until the password field's next ask; the same hold through every remake. */
        internal val generated: GeneratedHold = GeneratedHold(),
    ) {
        /**
         * This editor with its vault, its question, its save and its Generate press's question as given, its kind,
         * number, opening and hold carried over.
         */
        internal fun with(
            vaultId: String? = this.vaultId,
            leaveAsked: Boolean = this.leaveAsked,
            saving: Boolean = this.saving,
            said: String? = this.said,
            generateAsk: GenerateAsk? = this.generateAsk,
        ): AddingItem = AddingItem(kind, number, opening, vaultId, leaveAsked, saving, said, generateAsk, generated)
    }

    /**
     * A field of the item editor after the name, as Android's editor draws them: a login's four, a card's six, and the
     * notes, which every kind has as its last field (a note's text).
     */
    enum class EditField { USERNAME, PASSWORD, ADDRESS, TOTP, CARDHOLDER, CARD_NUMBER, EXP_MONTH, EXP_YEAR, CARD_CODE, POSTAL_CODE, NOTES }

    private val itemFlow = MutableStateFlow<ItemOnShow?>(null)

    /**
     * The item whose own page is on show; null for none. It is let go of whenever the content this model hands changes
     * or goes (a lock, a sign-out, a session the server ended, a new opening), at [close], at the person's back, and
     * where the content no longer has the item.
     */
    val itemOnShow: StateFlow<ItemOnShow?> get() = itemFlow

    private val codeBeatFlow = MutableStateFlow(0L)

    /**
     * A number, never a code: the model's clock in whole seconds at the last [tick] that found a page with a one-time
     * code on show, the engine giving a code for it, or while the ask carries a wait. Each change asks the page to be built
     * again, and the build reads the engine's code of that moment; no tick moves it while neither stands.
     */
    val codeBeat: StateFlow<Long> get() = codeBeatFlow

    /**
     * Show the page of [itemId]: only while a content is open and its detail of that item is there, and no new item's
     * editor stands ([addingItem]) and no device link stands.
     */
    internal fun openItem(itemId: String) {
        if (closed || adding != null || snapshotOrNull()?.account?.deviceLink != null) return
        val shown = contentFlow.value as? GuardedContent ?: return
        if (shown.itemDetail(itemId) == null) return
        // The page stands over Settings where Settings is held, else over the vault's own page.
        shutVaultForgetServerAsk()
        trashPurgeHeld = null
        trashPageSaidHeld = null
        contained { letGoMove(cancel = true) }
        letGoEditorDraft()
        letGoHistory()
        pagesOpened++
        closeRemoveAskUnderCover()
        if (settingsOnShow()) shutSettingsAsks()
        letGoHeldAsk()
        itemFlow.value = ItemOnShow(itemId, shown.opening, emptyMap(), this)
    }

    /**
     * How many item pages this model opened ([openItem]): the number of the page on show, so that an answer the engine
     * gives late is taken only by the very page that asked, never by a page of the same item opened again since.
     */
    private var pagesOpened = 0L

    /**
     * Where the open vault's own pages stand, for the form of its rows ([IphoneForm]): how many item pages and editors
     * were opened, and whether an item's page, its editor and the new item's editor stand now. Each opening and each
     * closing of one of them changes it, and it never comes back to a value it had.
     */
    internal fun pageTurn(): List<Any> {
        val item = itemFlow.value
        return listOf(pagesOpened, editorsOpened, item != null, item?.editor != null, adding != null)
    }

    /**
     * Leave the item's page; the earlier versions read for it go with it ([letGoHistory]), and so does an unfinished move
     * or copy of its open choices ([letGoMove]).
     */
    internal fun closeItem() {
        itemFlow.value?.editor?.generated?.text = null
        contained { letGoMove(cancel = true) }
        if (itemFlow.value?.editor != null) letGoEditorDraft()
        letGoHistory()
        itemFlow.value = null
    }

    /**
     * The earlier versions the content handed now holds are closed in the engine ([VaultContent.closeItemHistory]), so
     * that nothing read for a page stays once the page is let go; nothing is asked where the state holds none. The
     * passwords of earlier versions shown on the page go first ([letGoVersionShown]). A fault while reading the state is
     * contained and said above, as [deletable] does; the close is then asked all the same, so that nothing read stays.
     */
    private fun letGoHistory() {
        letGoPendingSaves()
        letGoVersionShown()
        val shown = contentFlow.value as? GuardedContent ?: return
        if (shown.retired) return
        val holds = try {
            shown.state.history != null
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            true
        }
        if (holds) shown.closeItemHistory()
    }

    /**
     * The choices of another vault open on the page on show close. Where [cancel] (the person's own ways out, and the
     * item no more), the engine is also told once that their item's unfinished move or copy is cancelled
     * ([VaultContent.cancelMove]), through the content handed now while it is of the page's opening. A lock, the
     * model's close and a new content only close the choices and ask the engine nothing: a lock is not a cancel, and
     * the engine keeps an unfinished try's plan across it so that a try again after the unlock repeats the same ids
     * and never copies twice. Nothing is asked while the choices are closed, nor while a try of theirs runs: that try
     * runs on and its answer belongs to no page. They close first, so that a fault of the cancel leaves nothing open
     * and a second call asks nothing.
     */
    private fun letGoMove(cancel: Boolean) {
        val held = itemFlow.value ?: return
        if (held.moveOpen == null) return
        itemFlow.value = held.withMove(open = null, running = false, said = null)
        if (!cancel || held.moving) return
        val shown = contentFlow.value as? GuardedContent ?: return
        if (shown.retired || shown.opening !== held.opening) return
        shown.cancelMove(held.itemId)
    }

    /** Every password of an earlier version shown on the page on show is let go: the page is made anew without them. */
    private fun letGoVersionShown() {
        val held = itemFlow.value ?: return
        if (held.versionShown.isNotEmpty()) itemFlow.value = held.withVersionShown(emptyMap())
    }

    /** Every password a Generate press made and no ask handed out yet is let go, the editors standing or not. */
    private fun letGoGenerated() {
        itemFlow.value?.editor?.generated?.text = null
        adding?.generated?.text = null
    }

    /**
     * The item on show while it is [itemId] and the content this model hands is of its opening, with that content; null
     * otherwise.
     */
    private fun onShowIn(itemId: String): Pair<ItemOnShow, GuardedContent>? {
        if (closed) return null
        val held = itemFlow.value ?: return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        return if (held.itemId == itemId && shown.opening === held.opening && !shown.retired) held to shown else null
    }

    /**
     * As [onShowIn], while no editor stands on the page and no save of the offer's new password runs for it
     * ([OfferStep.SAVING]): the page's own calls act only then.
     */
    private fun pageIn(itemId: String): Pair<ItemOnShow, GuardedContent>? =
        onShowIn(itemId)?.takeIf { it.first.editor == null && it.first.offer != OfferStep.SAVING }

    /**
     * Show the secret [field] of [itemId] on its page: only while that item is on show in the opening of the content
     * handed now. The secret comes through the ask alone ([AskAgainApi.requestSecret] for [SecretUse.SHOW]): at once
     * inside the grace, otherwise after the yes. It is shown only where it answers a text and that same item's page of
     * that opening still stands with no editor; a cancel, a lock or any other end answers nothing and nothing is held.
     * Where the app has no ask, nothing is shown (fail closed).
     */
    internal fun showSecret(itemId: String, field: SecretField) {
        val (held, _) = pageIn(itemId) ?: return
        val gate = askAgain ?: return
        val opening = held.opening
        // The engine's own failure is the model's fault, as any call of the content's is: nothing is shown then.
        contained {
            gate.requestSecret(itemId, field, SecretUse.SHOW) { text ->
                if (text.isNullOrEmpty() || closed) return@requestSecret
                val (now, _) = pageIn(itemId) ?: return@requestSecret
                if (now.opening !== opening) return@requestSecret
                itemFlow.value = now.remade(now.shown + (field to text), now.copied, now.copiedUntil)
            }
        }
    }

    /** Hide the secret [field] of [itemId] again: the item on show is made anew without it. */
    internal fun hideSecret(itemId: String, field: SecretField) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || field !in held.shown) return
        itemFlow.value = held.remade(held.shown - field, held.copied, held.copiedUntil)
    }

    /**
     * The secret [field] of the item [itemId] for a copy, handed to [given] as a clip ([IphoneClip]) or as null: only
     * while that item's page is the one on show with no editor, of the same [opening]. The secret comes through the ask
     * alone ([AskAgainApi.requestSecret] for [SecretUse.CLIPBOARD_COPY]): at once inside the grace, otherwise after the
     * yes. A clip is given only where the ask answers a text and that same page (the same opening of it) still stands;
     * a cancel, a lock, a fault or an app with no ask gives null (fail closed). [given] is called once. Nothing of the
     * text is held here, and the page shows that it copied ([mark]) only once Swift wrote the clip
     * ([IphoneClip.written]) while that page still stands.
     */
    internal fun secretToCopy(itemId: String, opening: Any, field: SecretField, mark: String, given: (IphoneClip?) -> Unit) {
        val (held, _) = pageIn(itemId) ?: return given(null)
        if (held.opening !== opening) return given(null)
        val gate = askAgain ?: return given(null)
        val page = held.files.opening
        askClip({ answer -> gate.requestSecret(itemId, field, SecretUse.CLIPBOARD_COPY, answer) }, { copyPageStands(itemId, opening, page) }, { signWritten(itemId, opening, page, mark) }, given)
    }

    /**
     * Show the one-time code of [itemId] on its page: only while that item is on show with no editor in the opening of
     * the content handed now. The code comes through the ask alone ([AskAgainApi.requestOneTimeCode] for
     * [SecretUse.SHOW]): at once inside the grace, otherwise after the yes. It is shown only where the ask answers a code
     * and that same page (the same opening of it) still stands; an unreadable key, a cancel, a lock or any other end shows
     * nothing. Where the app has no ask, nothing is shown (fail closed). Once its period is over the code hides and
     * nothing is asked until the next press ([beatCode]).
     */
    internal fun showCode(itemId: String) {
        val (held, _) = pageIn(itemId) ?: return
        val gate = askAgain ?: return
        val opening = held.opening
        val page = held.files.opening
        // The engine's own failure is the model's fault, as any call of the content's is: nothing is shown then.
        contained {
            gate.requestOneTimeCode(itemId, SecretUse.SHOW) { answer ->
                val now = (answer as? OneTimeCodeAnswer.Code)?.code ?: return@requestOneTimeCode
                if (now.code.isEmpty() || closed || !copyPageStands(itemId, opening, page)) return@requestOneTimeCode
                val standing = itemFlow.value ?: return@requestOneTimeCode
                val at = clockNow()
                val period = now.periodSeconds.coerceAtLeast(1) * 1_000L
                itemFlow.value = standing.withCode(ShownCode(now.code, at + now.secondsRemaining.coerceAtLeast(1) * 1_000L, period))
            }
        }
    }

    /** Hide the one-time code of [itemId] again: the item on show is made anew without it. */
    internal fun hideCode(itemId: String) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.code == null) return
        itemFlow.value = held.withCode(null)
    }

    /**
     * The one-time code of the item [itemId] for a copy, handed to [given] as a clip ([IphoneClip]) or as null: only while
     * that item's page is the one on show with no editor, of the same [opening]. The code comes through the ask alone
     * ([AskAgainApi.requestOneTimeCode] for [SecretUse.CLIPBOARD_COPY]); a clip is given only where it answers a code and
     * that same page still stands. An unreadable key, a cancel, a lock, a fault or an app with no ask gives null (fail
     * closed). [given] is called once; the page shows that it copied ([mark]) only once Swift wrote the clip.
     */
    internal fun codeToCopy(itemId: String, opening: Any, mark: String, given: (IphoneClip?) -> Unit) {
        val (held, _) = pageIn(itemId) ?: return given(null)
        if (held.opening !== opening) return given(null)
        val gate = askAgain ?: return given(null)
        val page = held.files.opening
        askClip(
            { answer -> gate.requestOneTimeCode(itemId, SecretUse.CLIPBOARD_COPY) { code -> answer((code as? OneTimeCodeAnswer.Code)?.code?.code) } },
            { copyPageStands(itemId, opening, page) },
            { signWritten(itemId, opening, page, mark) },
            given,
        )
    }

    /** The page of [itemId] of [opening], opened as [page] ([PageFiles.opening]), stands with no editor. */
    private fun copyPageStands(itemId: String, opening: Any, page: Any): Boolean {
        val (now, _) = pageIn(itemId) ?: return false
        return now.opening === opening && now.files.opening === page
    }

    /** The sign of a copy written by Swift, at [mark], for [COPIED_LINE_MS] from now: only while its page still stands. */
    private fun signWritten(itemId: String, opening: Any, page: Any, mark: String) {
        if (closed || !copyPageStands(itemId, opening, page)) return
        val held = itemFlow.value ?: return
        itemFlow.value = held.remade(held.shown, mark, clockNow() + COPIED_LINE_MS)
    }

    /**
     * A secret asked for a clipboard copy by [ask] (one request of the ask for [SecretUse.CLIPBOARD_COPY], handed the
     * answer's text), handed to [given] once: a clip of the account's clipboard time ([clipboardClearMs]) where it
     * answers a text while [stands], null otherwise (a null or empty answer, the model closed, the page gone, or a fault
     * of the ask, said above). The clip carries [stands] and [wrote], the sign set once Swift wrote it; it carries nothing
     * else.
     */
    private fun askClip(ask: ((String?) -> Unit) -> Unit, stands: () -> Boolean, wrote: () -> Unit, given: (IphoneClip?) -> Unit) {
        var answered = false
        val answer = { clip: IphoneClip? ->
            if (!answered) {
                answered = true
                given(clip)
            }
        }
        var asked = false
        // The engine's own failure is the model's fault, as any call of the content's is: nothing is copied then.
        contained {
            ask { text ->
                if (text.isNullOrEmpty() || closed || !stands()) {
                    answer(null)
                } else {
                    answer(IphoneClip(text, IphoneForm.clipTime(clipboardClearMs()), stands, wrote))
                }
            }
            asked = true
        }
        if (!asked) answer(null)
    }

    /** The model's clock now, for the form's wait of a clip ([IphoneForm.CLIP_WAIT_MS]). */
    internal fun clipNow(): Long = clockNow()

    /**
     * A plain field of the item [itemId] for a copy, as [read] gives it from the content this model hands now: only while
     * that item is the one on show, of the same [opening]. Nothing of it is held, and the press that asks keeps only the
     * id, the opening and what it reads; where a text is given, the page holds the sign of the copy at [mark] ([signCopy]).
     */
    internal fun plainToCopy(itemId: String, opening: Any, read: (VaultContent) -> String?, mark: String): String? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening) return null
        return signCopy(held, mark, read(shown))
    }

    /**
     * The web address of a site of the item [itemId] to open, read now: [read] gives the site from the content this model
     * hands now, only while that item is the one on show, of the same [opening], and the address is the one the iPhone's
     * rule for an opened address gives ([IphoneSiteOpening]); null otherwise. Nothing is held, no secret is read, and no
     * sign of a copy is set.
     */
    internal fun siteToOpen(itemId: String, opening: Any, read: (VaultContent) -> String?): String? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening) return null
        val site = read(shown) ?: return null
        return (IphoneSiteOpening.of(site) as? IphoneSiteOpen.Address)?.address
    }

    /**
     * [text], as a copy is about to give it, after the item on show is made anew with the sign of that copy: the [mark] of
     * its press, standing for [COPIED_LINE_MS] from the clock's now. Only where [text] is a text to give, read already,
     * and [held] is still the item on show; otherwise nothing is set. The text itself is never held.
     */
    private fun signCopy(held: ItemOnShow, mark: String, text: String?): String? {
        if (text.isNullOrEmpty() || itemFlow.value !== held) return text
        itemFlow.value = held.remade(held.shown, mark, clockNow() + COPIED_LINE_MS)
        return text
    }

    /**
     * The sign of a copy taken off the page at the first tick at or after its time ([ItemOnShow.copiedUntil]): the item
     * on show is made anew without it. A clock that went back before the copy takes it off too.
     */
    private fun endCopySign(now: Long) {
        val held = itemFlow.value ?: return
        if (held.copied == null) return
        if (now < held.copiedUntil && held.copiedUntil - now <= COPIED_LINE_MS) return
        itemFlow.value = held.remade(held.shown, null, 0L)
    }

    /** The mark of the press of Settings' last copy, while its sign stands; null otherwise. Never the copied text. */
    private val settingsCopiedFlow = MutableStateFlow<String?>(null)

    /** The model's clock time until which [settingsCopiedFlow] stands, as the item page's [ItemOnShow.copiedUntil]. */
    private var settingsCopiedUntil = 0L

    /**
     * The sign of Settings' last copy, as a flow: its mark, never the copied text. Each change asks the page to be built
     * again, so the field's check and the line of the copy are drawn at the copy and go at the tick, as on an item's page.
     */
    internal val settingsCopied: StateFlow<String?> get() = settingsCopiedFlow

    /** The mark of Settings' last copy while Settings stands and its sign stands; null otherwise. */
    internal fun settingsCopiedMark(): String? = settingsCopiedFlow.value?.takeIf { settingsOnShow() }

    /**
     * [text], as Settings' copy at [mark] is about to give it, after Settings holds the sign of that copy, standing for
     * [COPIED_LINE_MS] from the clock's now, as an item's page holds it ([signCopy]). Only where [text] is a text to give
     * and Settings stands; otherwise nothing is set. The text itself is never held.
     */
    internal fun signSettingsCopy(mark: String, text: String?): String? {
        if (text.isNullOrEmpty() || closed || !settingsOnShow()) return text
        settingsCopiedUntil = clockNow() + COPIED_LINE_MS
        settingsCopiedFlow.value = mark
        return text
    }

    /** The sign of Settings' copy taken off at the first tick at or after its time, by the item page's rule ([endCopySign]). */
    private fun endSettingsCopySign(now: Long) {
        if (settingsCopiedFlow.value == null) return
        if (now < settingsCopiedUntil && settingsCopiedUntil - now <= COPIED_LINE_MS) return
        letGoSettingsCopySign()
    }

    /** The sign of Settings' copy goes: with the page, with the content, and with the model. */
    private fun letGoSettingsCopySign() {
        settingsCopiedFlow.value = null
        settingsCopiedUntil = 0L
    }

    /**
     * The beat of the one-time code ([codeBeat]) set to the clock's second now: while Settings' card Two-step sign-in is
     * drawn with a set-up under way ([twoStepSetUpDrawn]), so that its key is read again and leaves the page as soon as
     * the engine drops it; or while the page of the item on show (no editor, the content handed now) holds a code the ask
     * answered ([ItemOnShow.code]). Once that code's period is over it is taken off the page and nothing more: the page
     * shows its Show press again, and nothing is asked here, since an ask that comes up with no press of the person's
     * teaches people to answer asks they did not cause. The next code comes only at that press ([showCode]), through the
     * ask as any press: inside the grace at once, after it after a yes. Nothing is read from the content here. Otherwise
     * the beat is left as it is.
     *
     * Also while the ask in [s] carries a wait, on an engine that asks: its seconds are read again at each tick, and once
     * more after it has passed, so the answer can be given again. With no wait on the ask, or no ask, nothing moves here.
     */
    private fun beatCode(s: AppSnapshot, now: Long) {
        if (askAgain != null && (s.ask as? AskState.Asking)?.waitUntilMs != null) {
            codeBeatFlow.value = now / 1000
            return
        }
        if (twoStepSetUpDrawn()) {
            codeBeatFlow.value = now / 1000
            return
        }
        val itemId = itemFlow.value?.itemId ?: return
        val (held, _) = pageIn(itemId) ?: return
        val code = held.code ?: return
        // A code whose period is over only hides: no ask ever comes up without the person's press.
        if (code.over(now)) itemFlow.value = held.withCode(null)
        codeBeatFlow.value = now / 1000
    }

    /**
     * Settings stands with nothing over it and its card Two-step sign-in is offered and open on a screen that holds an
     * enrolment. Nothing of the key is read here.
     */
    private fun twoStepSetUpDrawn(): Boolean {
        settingsDrawn() ?: return false
        val account = snapshotOrNull()?.account ?: return false
        return IphoneTwoStepRows.offered(account) && account.twoStep?.enrolment != null
    }

    /**
     * The detail of the item on show, read now from the content this model hands; null where no item is on show. Where
     * that content is of another opening or no longer has the item, the item is let go of, with the earlier versions read
     * for it ([letGoHistory]), and null is answered. The passwords of earlier versions shown are kept only for the
     * versions the state's history of this item lists now ([keepListedVersionsShown]).
     */
    internal fun itemOnShowDetail(): ItemDetail? {
        val held = itemFlow.value ?: return null
        val shown = contentFlow.value as? GuardedContent
        val detail = if (shown != null && shown.opening === held.opening) shown.itemDetail(held.itemId) else null
        if (detail == null && itemFlow.value === held) {
            held.editor?.generated?.text = null
            try {
                contained { letGoMove(cancel = true) }
                if (held.editor != null) letGoEditorDraft()
                contained { letGoHistory() }
            } finally {
                itemFlow.value = null
            }
        }
        // A restore question whose version the state no longer holds goes.
        val ask = held.versionAsk
        if (detail != null && shown != null && ask != null && itemFlow.value === held && heldVersion(shown, held.itemId, ask.rev) == null) {
            itemFlow.value = held.withVersions(null, held.historySaid)
        }
        if (detail != null && shown != null) keepListedVersionsShown(shown)
        return detail
    }

    /**
     * The passwords of earlier versions shown on the page on show are cut to the versions the state of [shown] lists now
     * for that item, and all go where the state's history is not of it; a version listed again is then drawn masked. A
     * fault while reading the state is contained and said above, as [deletable] does; nothing shown is kept then.
     */
    private fun keepListedVersionsShown(shown: GuardedContent) {
        val held = itemFlow.value ?: return
        if (held.versionShown.isEmpty()) return
        val listed = try {
            shown.state.history?.takeIf { it.itemId == held.itemId }?.versions.orEmpty().map { it.rev }.toSet()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            emptySet()
        }
        val kept = held.versionShown.filterKeys { it in listed }
        if (kept.size != held.versionShown.size && itemFlow.value === held) itemFlow.value = held.withVersionShown(kept)
    }

    // ---- deleting the item on show, after a question on its own page ----

    /** A delete of an item is under way: one at a time for the whole model, whichever page asked. */
    private var deleteUnderWay = false

    /**
     * The item [itemId] may be deleted from its page now, as Android offers it ([IphoneItemRows.canDelete]), read from
     * [shown]: its detail and its state. A fault while reading is contained and said above; nothing may be deleted then.
     */
    private fun deletable(shown: GuardedContent, itemId: String): Boolean {
        val detail = shown.itemDetail(itemId) ?: return false
        return try {
            IphoneItemRows.canDelete(detail, shown.state)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            false
        }
    }

    /**
     * Delete on the page of [itemId]: the question opens on that page, once every other question has closed, and the
     * message of an earlier delete that was not done goes. Only while that item is on show in the content handed now, may
     * be deleted there, and no delete of it runs. Nothing is deleted.
     */
    internal fun askDeleteItem(itemId: String) {
        val (held, shown) = pageIn(itemId) ?: return
        if (held.deleteAsked || held.deleting || deleteUnderWay) return
        if (!deletable(shown, itemId)) return
        closeAsks()
        val now = itemFlow.value ?: return
        if (now.itemId != itemId || now.opening !== held.opening) return
        itemFlow.value = now.withDelete(asked = true, running = false, said = null)
    }

    /** Keep: the question on the page of [itemId] closes, and the item stays. Not while its delete runs. */
    internal fun keepItem(itemId: String) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || !held.deleteAsked || held.deleting) return
        itemFlow.value = held.withDelete(asked = false, running = false, said = held.deleteSaid)
    }

    /** The question of the page on show is taken away ([closeAsks]); a running delete's mark and a message stay. */
    private fun closeDeleteAsk() {
        val held = itemFlow.value ?: return
        if (held.deleteAsked) itemFlow.value = held.withDelete(asked = false, running = held.deleting, said = held.deleteSaid)
    }

    // ---- removing the passkey of the login on show, after a question on its own page ----

    /** A removal of a passkey is under way: one at a time for the whole model, whichever page asked. */
    private var passkeyUnderWay = false

    /**
     * The passkey of [itemId] may be removed from its page now: the login holds one and may be changed there, as Delete
     * is offered ([IphoneItemRows.canDelete]), read from [shown]. A fault while reading is contained and said above;
     * nothing may be removed then.
     */
    private fun passkeyRemovable(shown: GuardedContent, itemId: String): Boolean {
        val detail = shown.itemDetail(itemId) ?: return false
        if (detail.passkey == null) return false
        return deletable(shown, itemId)
    }

    /**
     * Remove passkey on the page of [itemId]: the question opens on that page, once every other question has closed, and
     * the message of an earlier removal that was not done goes. Only while that login is on show in the content handed
     * now, holds a passkey that may be removed there, and no removal or delete of it runs. Nothing is removed.
     */
    internal fun askRemovePasskey(itemId: String) {
        val (held, shown) = pageIn(itemId) ?: return
        if (held.passkeyAsked || held.passkeyRemoving || passkeyUnderWay || held.deleting) return
        if (!passkeyRemovable(shown, itemId)) return
        closeAsks()
        val now = itemFlow.value ?: return
        if (now.itemId != itemId || now.opening !== held.opening) return
        itemFlow.value = now.withPasskey(asked = true, running = false, said = null)
    }

    /** Keep: the passkey question on the page of [itemId] closes, and the passkey stays. Not while its removal runs. */
    internal fun keepPasskey(itemId: String) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || !held.passkeyAsked || held.passkeyRemoving) return
        itemFlow.value = held.withPasskey(asked = false, running = false, said = held.passkeySaid)
    }

    /** The passkey question of the page on show is taken away ([closeAsks]); a running removal's mark and a message stay. */
    private fun closePasskeyAsk() {
        val held = itemFlow.value ?: return
        if (held.passkeyAsked) itemFlow.value = held.withPasskey(asked = false, running = held.passkeyRemoving, said = held.passkeySaid)
    }

    // ---- the earlier versions of the item on show, and a restore after a question on its own page ----

    /**
     * The earlier version [rev] of [itemId] as the state of [shown] holds it now, while that state's history is of that
     * item; null otherwise.
     */
    private fun heldVersion(shown: GuardedContent, itemId: String, rev: Long): ItemVersionView? {
        val history = shown.state.history ?: return null
        if (history.itemId != itemId) return null
        return history.versions.firstOrNull { it.rev == rev }
    }

    /**
     * The earlier versions of the page of [itemId] built in [opening]: the engine reads them, once
     * ([VaultContent.openItemHistory]), through the guarded content handed now, and the message of an earlier open or
     * restore that was not done goes. Only where that item is on show in that opening; otherwise nothing is launched and
     * null is answered. The engine's answer is handed to [after], and taken by the page as a delete's is
     * ([historyAnswered]). Where the engine answers after that page was let go (the way back, another item, a lock, the
     * same item opened again), what it read for that item is closed in the engine at once, contained, and nothing is held
     * or said: the answer belongs to the page that asked ([pagesOpened]).
     */
    internal fun openItemHistoryAnswering(itemId: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening) return null
        val page = pagesOpened
        itemFlow.value = held.withVersions(held.versionAsk, null)
        return scope.launchOvertakable(onFault = { fault(null) }) {
            val r = shown.openItemHistory(itemId)
            val now = itemFlow.value
            if (closed || now == null || now.itemId != itemId || now.opening !== opening || pagesOpened != page) {
                // The page that asked is gone: the versions read for it are let go, never left held in the engine.
                val read = !shown.retired && try {
                    shown.state.history?.itemId == itemId
                } catch (t: Throwable) {
                    if (!Contained.isFault(t)) throw t
                    fault(null)
                    true
                }
                if (read) shown.closeItemHistory()
            } else {
                historyAnswered(itemId, opening, r)
            }
            after(r)
        }
    }

    /**
     * Hide the earlier versions on the page of [itemId]: the engine lets go of what it read
     * ([VaultContent.closeItemHistory]), and a restore question and the passwords of earlier versions shown go with them.
     */
    internal fun closeItemHistory(itemId: String) {
        val (held, shown) = pageIn(itemId) ?: return
        if (held.versionAsk != null) itemFlow.value = held.withVersions(null, held.historySaid)
        letGoVersionShown()
        shown.closeItemHistory()
    }

    /**
     * Restore on the page of [itemId], for its earlier version [rev]: the question opens on that page, for that version
     * and when it was archived, once every other question has closed. Only while that item is on show, the state's
     * history is of it, holds that version and allows a restore. Nothing is restored. A fault while reading the state is
     * contained and said above, as [deletable] does; nothing is asked then.
     */
    internal fun askRestoreVersion(itemId: String, rev: Long) {
        val (held, shown) = pageIn(itemId) ?: return
        val version = try {
            if (shown.state.history?.canRestore != true) null else heldVersion(shown, itemId, rev)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            null
        } ?: return
        closeAsks()
        val now = itemFlow.value ?: return
        if (now.itemId != itemId || now.opening !== held.opening) return
        itemFlow.value = now.withVersions(VersionAsk(version.rev, version.archivedAtMs), null)
    }

    /** The restore question's no on the page of [itemId]: it closes, and nothing is restored. */
    internal fun keepVersion(itemId: String) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.versionAsk == null) return
        itemFlow.value = held.withVersions(null, held.historySaid)
    }

    /** The restore question of the page on show is taken away ([closeAsks]). */
    private fun closeVersionAsk() {
        val held = itemFlow.value ?: return
        if (held.versionAsk != null) itemFlow.value = held.withVersions(null, held.historySaid)
    }

    /**
     * The restore question's yes on the page of [itemId] built in [opening], for the version [rev]: the question goes and
     * the engine restores that version, once ([VaultContent.restoreItemVersion]). Only where that item is on show in that
     * opening, its question stands for that very version, the state still holds it and allows a restore, a save can be
     * made ([IphoneItemRows.canRestoreNow]) and the engine is not busy; otherwise nothing is launched and null is
     * answered. The engine's answer is taken by the page as an open's is ([historyAnswered]). A fault while reading the
     * state is contained and said above, as [deletable] does; nothing is launched then.
     */
    internal fun restoreVersionAnswering(itemId: String, opening: Any, rev: Long, after: (ActionResult) -> Unit): Job? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening || held.versionAsk?.rev != rev) return null
        val restorable = try {
            val state = shown.state
            state.history?.canRestore == true && heldVersion(shown, itemId, rev) != null && IphoneItemRows.canRestoreNow(state)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            false
        }
        if (!restorable) return null
        itemFlow.value = held.withVersions(null, null)
        return scope.launchOvertakable(onFault = { fault(null) }) {
            val r = shown.restoreItemVersion(itemId, rev)
            // A restore done lets go of the earlier versions' passwords shown on that page.
            val now = itemFlow.value
            if (r == ActionResult.Ok && now != null && now.itemId == itemId && now.opening === opening) letGoVersionShown()
            historyAnswered(itemId, opening, r)
            after(r)
        }
    }

    /**
     * Show on the page of [itemId] the password its earlier version [rev] held: only while that item is on show with no
     * editor, the state's history is of it and lists that version as one with a password. The password comes through the
     * ask alone ([AskAgainApi.requestHistoryPassword] for [SecretUse.SHOW]): at once inside the grace, otherwise after the
     * yes. It is shown only where the ask answers a text while that same page (the same opening of it) still stands and
     * its history still lists that version with a password; a cancel, a lock or any other end shows nothing, and so does
     * an app with no ask (fail closed). A version the history no longer lists is not kept; a restore question stays as it
     * stands.
     */
    internal fun showVersionPassword(itemId: String, rev: Long) {
        val (held, shown) = pageIn(itemId) ?: return
        if (versionWithPassword(shown, itemId, rev) != true) return
        val gate = askAgain ?: return
        val opening = held.opening
        val page = held.files.opening
        // The engine's own failure is the model's fault, as any call of the content's is: nothing is shown then.
        contained {
            gate.requestHistoryPassword(itemId, rev, SecretUse.SHOW) { text ->
                if (text.isNullOrEmpty() || closed || !versionPageStands(itemId, opening, page, rev)) return@requestHistoryPassword
                val (now, nowShown) = pageIn(itemId) ?: return@requestHistoryPassword
                val listed = try {
                    nowShown.state.history?.versions.orEmpty().map { it.rev }.toSet()
                } catch (t: Throwable) {
                    if (!Contained.isFault(t)) throw t
                    fault(null)
                    return@requestHistoryPassword
                }
                itemFlow.value = now.withVersionShown(now.versionShown.filterKeys { it in listed } + (rev to text))
            }
        }
    }

    /**
     * The page of [itemId] of [opening], opened as [page], stands with no editor ([copyPageStands]) and its history still
     * lists the earlier version [rev] as one with a password, in the content handed now.
     */
    private fun versionPageStands(itemId: String, opening: Any, page: Any, rev: Long): Boolean {
        if (!copyPageStands(itemId, opening, page)) return false
        val (_, shown) = pageIn(itemId) ?: return false
        return versionWithPassword(shown, itemId, rev) == true
    }

    /**
     * Whether the state of [shown] lists the earlier version [rev] of [itemId] as one with a password; null where a fault
     * while reading the state was contained and said above, as [deletable] does.
     */
    private fun versionWithPassword(shown: GuardedContent, itemId: String, rev: Long): Boolean? = try {
        heldVersion(shown, itemId, rev)?.hasPassword == true
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        null
    }

    /** Hide the password of the earlier version [rev] on the page of [itemId] again: the page is made anew without it. */
    internal fun hideVersionPassword(itemId: String, rev: Long) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || rev !in held.versionShown) return
        itemFlow.value = held.withVersionShown(held.versionShown - rev)
    }

    /**
     * The password the earlier version [rev] of [itemId] held, for a copy, handed to [given] as a clip ([IphoneClip]) or
     * as null: only while that item is on show with no editor, of the same [opening], and the state's history is of it
     * and lists that version as one with a password. The password comes through the ask alone
     * ([AskAgainApi.requestHistoryPassword] for [SecretUse.CLIPBOARD_COPY]); a clip is given only where it answers a text
     * while that same page still stands and still lists the version. A cancel, a lock, a fault or an app with no ask
     * gives null (fail closed). [given] is called once; nothing of the text is held here, and the page shows that it
     * copied ([mark]) only once Swift wrote the clip.
     */
    internal fun versionPasswordToCopy(itemId: String, opening: Any, rev: Long, mark: String, given: (IphoneClip?) -> Unit) {
        val (held, shown) = pageIn(itemId) ?: return given(null)
        if (held.opening !== opening) return given(null)
        if (versionWithPassword(shown, itemId, rev) != true) return given(null)
        val gate = askAgain ?: return given(null)
        val page = held.files.opening
        askClip(
            { answer -> gate.requestHistoryPassword(itemId, rev, SecretUse.CLIPBOARD_COPY, answer) },
            { versionPageStands(itemId, opening, page, rev) },
            { signWritten(itemId, opening, page, mark) },
            given,
        )
    }

    // ---- moving or copying the item on show to another vault, from choices open on its own page ----

    /**
     * Something can be saved through [shown] now, as Android offers a move or copy ([IphoneVaultRows.canAdd]), and the
     * engine is not busy where [idle] asks it too. A fault while reading the state is contained and said above, as
     * [deletable] does; nothing can be saved then.
     */
    private fun movable(shown: GuardedContent, idle: Boolean): Boolean = try {
        val state = shown.state
        IphoneVaultRows.canAdd(state) && (!idle || (!state.busy && snapshotOrNull()?.busy != true))
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        false
    }

    /**
     * Move or copy on the page of [itemId]: its choices of another vault open there, for this opening of them only, and
     * the message of an earlier try goes. Only while that item is on show in the content handed now with no editor, its
     * Delete question does not stand, no delete of it runs, the choices are closed and something can be saved. Nothing
     * is asked of the engine.
     */
    internal fun openMoveChoices(itemId: String) {
        val (held, shown) = pageIn(itemId) ?: return
        if (held.moveOpen != null || held.deleteAsked || held.deleting) return
        if (!movable(shown, idle = false)) return
        if (itemFlow.value !== held) return
        itemFlow.value = held.withMove(open = Any(), running = false, said = null)
    }

    /**
     * Back on the choices [choices] of the page of [itemId]: the engine is told once that an unfinished move or copy of
     * the item is cancelled ([VaultContent.cancelMove]) and the choices close. Only while those very choices stand open
     * and no try of theirs runs.
     */
    internal fun closeMoveChoices(itemId: String, choices: Any) {
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.moveOpen !== choices || held.moving) return
        letGoMove(cancel = true)
    }

    /**
     * Copy or, where [move], move the item [itemId] to the vault [targetVaultId], from the choices [choices] open on its
     * page ([VaultContent.moveOrCopyItem]), once. Only where that item is on show in the content handed now with no
     * editor, those very choices stand open, no try of theirs runs, its Delete question does not stand, no delete runs,
     * something can be saved, neither the engine nor the app is busy, the engine offers that vault now and, for a move,
     * allows the item to move out; otherwise nothing is launched and null is answered. The engine's answer is handed to
     * [after], and taken by the page only while those same choices still stand with their try running ([moveAnswered]).
     */
    internal fun moveOrCopyAnswering(itemId: String, choices: Any, targetVaultId: String, move: Boolean, after: (ActionResult) -> Unit): Job? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.moveOpen !== choices || held.moving || held.deleteAsked || held.deleting) return null
        if (!movable(shown, idle = true)) return null
        if (shown.moveTargets(itemId).none { it.vaultId == targetVaultId }) return null
        if (move && !shown.canMoveOut(itemId)) return null
        if (itemFlow.value !== held) return null
        itemFlow.value = held.withMove(open = choices, running = true, said = null)
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.moveOrCopyItem(itemId, targetVaultId, move)
                    moveAnswered(itemId, choices, move, r)
                    after(r)
                } finally {
                    moveEnded(itemId, choices)
                }
            }
        } catch (t: Throwable) {
            moveEnded(itemId, choices)
            throw t
        }
    }

    /**
     * The engine's answer [r] to the move or copy asked from [choices] of the page of [itemId], taken only while those
     * choices stand with their try running: a copy done, the choices close and the page stays; a move done, the item is
     * no longer in this vault and the page is let go of, as a delete done lets it go ([deleteAnswered]); the model's own
     * contained failure, its line is said ([containedLine]) and the choices stay open; a message of the engine's, it is
     * held for the page above the choices, which stay open; no message, nothing is said.
     */
    private fun moveAnswered(itemId: String, choices: Any, move: Boolean, r: ActionResult) {
        if (closed) return
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.moveOpen !== choices || !held.moving) return
        val line = containedLine(r)
        when {
            r is ActionResult.Ok && move -> try {
                contained { letGoHistory() }
            } finally {
                itemFlow.value = null
            }
            r is ActionResult.Ok -> itemFlow.value = held.withMove(open = null, running = false, said = null)
            line != null -> {
                itemFlow.value = held.withMove(open = choices, running = false, said = null)
                say(line)
            }
            else -> {
                val message = when (r) {
                    is ActionResult.Failed -> r.message
                    is ActionResult.NotDone -> r.message
                    else -> null
                }
                itemFlow.value = held.withMove(open = choices, running = false, said = message?.takeIf { it.isNotEmpty() })
            }
        }
    }

    /** The mark of the one read of a file that runs ([saveItemFileAnswering]); null while none runs: one read at a time. */
    private var fileReading: Any? = null

    /** A read of a file runs now: every Save press of a page's files waits for its end. */
    internal val fileReadRuns: Boolean get() = fileReading != null

    /**
     * Save a copy of the file [attachmentId] of the item [itemId], from the opening [opening] of its page: the message of
     * an earlier Save goes. Only where that item is on show in the content handed now with no editor, that opening of its
     * page stands, its detail lists that file, no read of a file runs and neither the engine nor the app is busy;
     * otherwise nothing is launched and null is answered. A copy stopped using its server at a jump of its change counter
     * ([io.silencelen.andvari.core.app.AccountSnapshot.restoredStop], as Android reads it) reads nothing: the page says
     * the stopped copy's line and null is answered. Else the engine is asked once ([VaultContent.readAttachment]), and its
     * bytes go straight to [after] as one file under the name the detail lists, only where the page may still show it
     * ([fileAnswered]); otherwise they are zeroed and dropped. Nothing here keeps a byte of the file.
     */
    internal fun saveItemFileAnswering(itemId: String, opening: Any, attachmentId: String, after: (IphoneFile) -> Unit): Job? {
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.files.opening !== opening || held.files.asked != null || fileReading != null) return null
        // A snapshot that cannot be read is contained and said above, and nothing is asked.
        val s = try {
            api.snapshot
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return null
        }
        if (s.busy || !fileIdle(shown)) return null
        val file = shown.itemDetail(itemId)?.attachments?.firstOrNull { it.id == attachmentId } ?: return null
        if (itemFlow.value !== held) return null
        if (s.account?.restoredStop?.isNotEmpty() == true) {
            itemFlow.value = held.withFiles(PageFiles(opening, stopped = true))
            return null
        }
        val asked = Any()
        fileReading = asked
        itemFlow.value = held.withFiles(PageFiles(opening, asked))
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val got = shown.readAttachment(itemId, attachmentId)
                    val bytes = got.bytes
                    var handed = false
                    try {
                        if (fileAnswered(itemId, opening, asked, got) && bytes != null) {
                            handed = true
                            after(IphoneFile(bytes, file.name))
                        }
                    } finally {
                        if (!handed) bytes?.fill(0)
                    }
                } finally {
                    fileEnded(itemId, opening, asked)
                }
            }
        } catch (t: Throwable) {
            fileEnded(itemId, opening, asked)
            throw t
        }
    }

    /** Neither the engine nor its state is busy; a fault while reading is contained and said above, and counts as busy. */
    private fun fileIdle(shown: GuardedContent): Boolean = try {
        !shown.state.busy
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        false
    }

    /**
     * The engine's answer [got] to the read [asked] from the opening [opening] of the page of [itemId], taken only while
     * that read's page is on show with no editor in the content it was asked of: bytes, true is answered and nothing is
     * said; the model's own contained failure, its line is said ([containedLine]) and nothing stands on the page; a
     * message of the engine's, it is held for the page; no bytes and no message, nothing is said. False otherwise, and
     * then nothing is held or said.
     */
    private fun fileAnswered(itemId: String, opening: Any, asked: Any, got: AttachmentContent): Boolean {
        if (closed) return false
        val held = itemFlow.value ?: return false
        if (held.itemId != itemId || held.editor != null || held.files.opening !== opening || held.files.asked !== asked) return false
        val shown = contentFlow.value as? GuardedContent ?: return false
        if (shown.opening !== held.opening || shown.retired) return false
        val line = containedLine(got)
        val message = if (got.bytes == null && line == null) got.error?.takeIf { it.isNotEmpty() } else null
        itemFlow.value = held.withFiles(PageFiles(opening, null, message))
        if (line != null) say(line)
        return got.bytes != null
    }

    /**
     * The read [asked] ended, answered or not: one read may begin again, its mark is taken off its page where that page
     * still stands, and the page on show is drawn again so that its Save presses are enabled.
     */
    private fun fileEnded(itemId: String, opening: Any, asked: Any) {
        if (fileReading === asked) fileReading = null
        if (closed) return
        val held = itemFlow.value ?: return
        val files = held.files
        itemFlow.value = if (held.itemId == itemId && files.opening === opening && files.asked === asked) {
            held.withFiles(PageFiles(opening, null, files.said, files.stopped))
        } else {
            held.withFiles(files)
        }
    }

    // ---- the files of an open editor ----

    /**
     * The engine's draft of files that the editor [number] opened ([VaultContent.openAttachmentDraft]), in [content], the
     * one content that is asked to close it; [said] is the line about its files, as Android's editor holds one;
     * [changed]: the editor's work changed (an input, a made password, a file) and the content was told so ([editorChanged]).
     */
    private class EditorDraft(val number: Long, val content: GuardedContent, val said: String?, var changed: Boolean = false)

    /** The draft of files of the editor that stands, of an item or of a new item; null while no editor holds one. */
    private var editorDraft: EditorDraft? = null

    /** The line said about the files of the editor [number], where one is held; null otherwise. */
    internal fun editorFilesSaid(number: Long): String? = editorDraft?.takeIf { it.number == number }?.said

    /**
     * The editor [number] opened in [shown]: the engine's draft of the files of [itemId] (null: a new item) is opened, an
     * earlier draft closed first, so that one draft at most is open.
     */
    private fun openEditorDraft(number: Long, shown: GuardedContent, itemId: String?) {
        letGoEditorDraft()
        editorDraft = EditorDraft(number, shown, null)
        shown.openAttachmentDraft(itemId)
    }

    /**
     * The editor that holds a draft went: the draft is closed once, in the content it was opened in, and never again. A
     * content retired meanwhile takes the close quietly; a fault in it is contained and said above.
     */
    private fun letGoEditorDraft() {
        val held = editorDraft ?: return
        editorDraft = null
        held.content.closeAttachmentDraft()
    }

    /**
     * Remove of the file [attachmentId] in the editor [number] ([VaultContent.removeAttachment]): only while that editor
     * stands with its draft open in the content handed now, no save of an editor runs and the engine is not busy.
     */
    internal fun removeEditorFile(number: Long, attachmentId: String) {
        if (closed) return
        val held = editorDraft ?: return
        if (held.number != number) return
        val shown = contentFlow.value as? GuardedContent ?: return
        if (shown !== held.content || shown.retired || saveUnderWay) return
        val item = itemFlow.value?.editor?.takeIf { it.number == number }
        val fresh = adding?.takeIf { it.number == number }
        if (item == null && fresh == null) return
        if (item?.saving == true || fresh?.saving == true) return
        if (!fileIdle(shown)) return
        // A file the draft lists goes: work not saved yet, as a typed change is; any other id changes nothing.
        val listed = draftLists(shown, attachmentId)
        shown.removeAttachment(attachmentId)
        if (listed) editorChanged(number)
    }

    /** The draft in [shown] lists the file [attachmentId], kept or added; a fault while reading it is contained and said above. */
    private fun draftLists(shown: GuardedContent, attachmentId: String): Boolean = try {
        shown.state.attachmentDraft?.let { d -> d.kept.any { it.id == attachmentId } || d.added.any { it.id == attachmentId } } == true
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        false
    }

    /**
     * The content handed now while the editor [number] stands with its draft open in it; null otherwise: no editor of
     * that number, another content, a retired one, or the model closed.
     */
    private fun editorDraftIn(number: Long): GuardedContent? {
        if (closed) return null
        val held = editorDraft ?: return null
        if (held.number != number) return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        if (shown !== held.content || shown.retired) return null
        val item = itemFlow.value?.editor?.takeIf { it.number == number }
        val fresh = adding?.takeIf { it.number == number }
        if (item == null && fresh == null) return null
        return shown
    }

    /** The line about the files of the editor [number] becomes [said], while that editor still stands in [shown]. */
    private fun editorFilesSay(number: Long, shown: GuardedContent, said: String?) {
        if (editorDraftIn(number) !== shown) return
        editorDraft = EditorDraft(number, shown, said, editorDraft?.changed == true)
    }

    /**
     * A change of an input of the editor [number], as Swift tells it, never with the text, or a password its Generate
     * press made, or a file added to or taken off its draft: at the first, while that
     * editor stands with its draft open in the content handed now, the content hears that the editor holds work not
     * saved yet ([VaultContent.editorUnsaved]), so that a lock that closes it is said at the next unlock. A later change,
     * or one of an editor that went, tells nothing; a save, a cancel or a close lets the draft go, and its mark with it.
     */
    internal fun editorChanged(number: Long) {
        val shown = editorDraftIn(number) ?: return
        val held = editorDraft ?: return
        if (held.changed) return
        held.changed = true
        shown.editorUnsaved(true)
    }

    /**
     * Add a file read whole ([VaultContent.addAttachment]) to the editor [number], with [name] and [bytes], as Android's
     * editor adds a picked file: only while that editor stands with its draft open in the content handed now; otherwise
     * nothing is launched, null is answered and [bytes] are overwritten with zeros before this returns. The engine is
     * handed that same array once, and the array holds only zeros once the add ended, whatever its end. Its answer is
     * handed to [after], and said in place only while that editor still stands ([editorFileAdded]).
     */
    internal fun addEditorFileAnswering(number: Long, name: String, bytes: ByteArray, after: (ActionResult) -> Unit): Job? {
        var handed = false
        try {
            val shown = editorDraftIn(number) ?: return null
            val job = scope.launchOvertakable(onFault = { if (editorDraftIn(number) === shown) fault(null) }) {
                try {
                    if (editorDraftIn(number) !== shown) return@launchOvertakable
                    val r = shown.addAttachment(name, bytes)
                    editorFileAdded(number, shown, r)
                    after(r)
                } finally {
                    bytes.fill(0)
                }
            }
            handed = true
            // A launch that never ran its block leaves the bytes too: they are zeroed when the job ends.
            job.invokeOnCompletion { bytes.fill(0) }
            return job
        } finally {
            if (!handed) bytes.fill(0)
        }
    }

    /**
     * The engine's answer [r] to an add of the editor [number] in [shown], as Android's editor says it: taken only while
     * that editor stands there. The model's own contained failure, its line is said above ([containedLine]) and nothing
     * is set; a failure or a not-done with a message, it stands in the line about the files; anything else clears it.
     */
    private fun editorFileAdded(number: Long, shown: GuardedContent, r: ActionResult) {
        if (editorDraftIn(number) !== shown) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        editorFilesSay(number, shown, message?.takeIf { it.isNotEmpty() })
        // A file the engine took is work not saved yet, as a typed change is.
        if (r is ActionResult.Ok) editorChanged(number)
    }

    /**
     * The phone found the chosen file [size] bytes, past the room of the editor [number]: the engine is asked nothing and
     * the line about the files says why the draft cannot take it ([AttachmentRules.refusal]), or the not-read line where
     * the rules give no reason; only while that editor stands with its draft. A fault while reading the draft is
     * contained and said above.
     */
    internal fun editorFileTooLarge(number: Long, size: Long) {
        val shown = editorDraftIn(number) ?: return
        val draft = try {
            shown.state.attachmentDraft
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return
        } ?: return
        editorFilesSay(number, shown, AttachmentRules.refusal(size, draft.totalBytes, draft.limits) ?: notReadLine())
    }

    /** The phone could not read the chosen file: the not-read line about the files of the editor [number], while it stands. */
    internal fun editorFileNotRead(number: Long) {
        val shown = editorDraftIn(number) ?: return
        editorFilesSay(number, shown, notReadLine())
    }

    private fun notReadLine(): String = IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_NOT_READ).shown()

    /** The move or copy asked from [choices] of the page of [itemId] ended, answered or not: its mark is taken off. */
    private fun moveEnded(itemId: String, choices: Any) {
        val held = itemFlow.value ?: return
        if (held.itemId == itemId && held.moveOpen === choices && held.moving) {
            itemFlow.value = held.withMove(open = choices, running = false, said = held.moveSaid)
        }
    }

    /**
     * The engine's answer [r] to an open of the earlier versions or a restore of [itemId] asked in [opening], taken only
     * while that item of that opening is on show: the model's own contained failure, its line is said ([containedLine]);
     * a message of the engine's, it is held for the page; done or no message, nothing is said.
     */
    private fun historyAnswered(itemId: String, opening: Any, r: ActionResult) {
        if (closed) return
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.opening !== opening) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        itemFlow.value = held.withVersions(held.versionAsk, message?.takeIf { it.isNotEmpty() })
    }

    // ---- the editor of the item on show ----

    /** How many editors this model opened: the number of the newest, so that no number is used twice. */
    private var editorsOpened = 0L

    /**
     * The item [itemId] may be edited from its page now, as Android offers it ([IphoneItemRows.canEdit]), read from
     * [shown]. A fault while reading is contained and said above; nothing may be edited then.
     */
    private fun editable(shown: GuardedContent, itemId: String): Boolean {
        val detail = shown.itemDetail(itemId) ?: return false
        return try {
            IphoneItemRows.canEdit(detail, shown.state)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            false
        }
    }

    /**
     * Edit on the page of [itemId]: an editor of a new number stands on that page, once every other question has
     * closed. Only while that item is on show in the content handed now, may be edited there, no editor stands, no
     * delete of it runs, no save of the offer's new password runs for it ([OfferStep.SAVING]) and no ask stands
     * ([askStands]). Nothing of the item changes; the page lets go of the secrets it shows, so that they are hidden
     * again when the editor is left.
     */
    internal fun openItemEditor(itemId: String) {
        if (adding != null || askStands()) return
        val (held, shown) = onShowIn(itemId) ?: return
        if (held.editor != null || held.deleting || held.offer == OfferStep.SAVING) return
        if (!editable(shown, itemId)) return
        closeAsks()
        // The choices of another vault close with an unfinished move or copy of theirs ([letGoMove]).
        contained { letGoMove(cancel = true) }
        val now = itemFlow.value ?: return
        if (now.itemId != itemId || now.opening !== held.opening || now.editor != null || now.deleting) return
        trashPurgeHeld = null
        editorsOpened++
        itemFlow.value = now.remade(emptyMap(), now.copied, now.copiedUntil).withVersionShown(emptyMap()).withEditor(ItemEditor(editorsOpened, leaveAsked = false))
        // The page's files let go of their line and of a read that runs: its answer is no longer shown.
        itemFlow.value?.let { itemFlow.value = it.withFiles(PageFiles(it.files.opening)) }
        // The engine's draft of the item's files, as Android's editor opens it when it appears.
        openEditorDraft(editorsOpened, shown, itemId)
    }

    /** The item on show while it is [itemId] in the content handed now and its editor of [number] stands; null otherwise. */
    private fun editorIn(itemId: String, number: Long): ItemOnShow? {
        val (held, _) = onShowIn(itemId) ?: return null
        return held.takeIf { it.editor?.number == number }
    }

    /**
     * Leave the editor [number] on the page of [itemId]: its question opens at the editor's end, once every other
     * question has closed, and nothing closes.
     */
    internal fun askLeaveItemEditor(itemId: String, number: Long) {
        letGoGeneratedOf(itemId, number)
        val held = editorIn(itemId, number) ?: return
        if (held.editor?.leaveAsked == true) return
        closeAsks()
        val now = editorIn(itemId, number) ?: return
        val editor = now.editor ?: return
        itemFlow.value = now.withEditor(editor.asking(true))
    }

    /** Keep editing, the question's no: the question of the editor [number] on the page of [itemId] closes. */
    internal fun keepItemEditor(itemId: String, number: Long) {
        letGoGeneratedOf(itemId, number)
        val held = editorIn(itemId, number) ?: return
        val editor = held.editor ?: return
        if (!editor.leaveAsked) return
        itemFlow.value = held.withEditor(editor.asking(false))
    }

    /** The question's yes: the editor [number] on the page of [itemId] closes, while its question stands. */
    internal fun leaveItemEditor(itemId: String, number: Long) {
        letGoGeneratedOf(itemId, number)
        val held = editorIn(itemId, number) ?: return
        if (held.editor?.leaveAsked != true) return
        itemFlow.value = held.withEditor(null)
        letGoEditorDraft()
    }

    /** The password the Generate press of the editor [number] on the page of [itemId] made is let go, at any other press of it. */
    private fun letGoGeneratedOf(itemId: String, number: Long) {
        val editor = editorIn(itemId, number)?.editor ?: return
        editor.generated.text = null
        // A shown secret not yet handed out is let go too, and its field is kept again: never an empty field that clears.
        editor.revealed.shown -= editor.revealed.texts.keys
        editor.revealed.texts.clear()
    }

    /**
     * The Generate press of the editor [number] on the page of [itemId] built in [opening], with the password field's
     * text as handed ([typed]): only while that editor stands there on a login, no save of it runs, and the content is
     * of that opening. Over the text its question was asked over, the engine's standard password is made
     * ([generateFor]); over another text, or over an empty field while the editor keeps the login's stored password,
     * nothing is replaced and the question stands for that text, marked, never kept. Over an empty field where no
     * stored password is kept, the password is made at once. True only where a password was made and held for the
     * field's next ask.
     */
    internal fun generateInItemEditor(itemId: String, opening: Any, number: Long, typed: String): Boolean {
        val (held, shown) = onShowIn(itemId) ?: return false
        val editor = held.editor ?: return false
        if (held.opening !== opening || editor.number != number || editor.saving) return false
        if (shown.itemDetail(itemId)?.type != "login") return false
        val ask = editor.generateAsk
        // An empty field of a kept stored password asks too, as a typed text does: its field starts empty, so the empty
        // text is the one asked over, and the next press over that same empty text replaces the stored password.
        val keptEmpty = typed.isEmpty() && editorKeeps(itemId, EditField.PASSWORD) && EditField.PASSWORD !in editor.revealed.shown
        if ((typed.isNotEmpty() || keptEmpty) && (ask == null || !ask.isOver(typed))) {
            // A press that only asks keeps a held text: a fast second tap may hand the old text before the field asked
            // its start, and the held text is still handed out once at that ask.
            if (itemFlow.value === held) itemFlow.value = held.withEditor(editor.withGenerateAsk(GenerateAsk.over(typed)))
            return false
        }
        // Only a press that generates anew lets go of the text an earlier one made.
        editor.generated.text = null
        val made = generateFor(shown) ?: return false
        val now = itemFlow.value
        if (now !== held) return false
        editor.generated.text = made
        itemFlow.value = held.withEditor(editor.withGenerateAsk(null))
        // A made password is work not saved yet, as a typed change is.
        editorChanged(number)
        return true
    }

    /**
     * The engine's standard password made through [shown] ([VaultContent.generatePassword]); null where it answered the
     * empty text (a fault the content contained, or the content gone), and the model's line is then said as a save's
     * fault is ([containedLine]).
     */
    private fun generateFor(shown: GuardedContent): String? {
        val made = shown.generatePassword(GeneratorSettings.standard)
        if (made.isNotEmpty()) return made
        containedLine(Contained.FAILED)?.let { say(it) }
        return null
    }

    /** The question for leaving the editor on show is taken away ([closeAsks]); the editor stays. */
    private fun closeLeaveAsk() {
        val held = itemFlow.value ?: return
        val editor = held.editor ?: return
        if (editor.leaveAsked) itemFlow.value = held.withEditor(editor.asking(false))
    }

    /** A save of an item's editor is under way: one at a time for the whole model, whichever editor asked. */
    private var saveUnderWay = false

    /**
     * The press of the editor [number] on the page of [itemId] built in [opening], with [name] as typed: the engine saves
     * that item once ([VaultContent.saveLogin], [VaultContent.saveCard], [VaultContent.saveNote]) through the guarded
     * content handed now, with [name] and, for every other value, the item's own as its detail and its secrets give them
     * at this moment, into its own vault. Only where that item is on show in that opening with that editor standing, it
     * may be edited there, the name is not blank and no save runs; otherwise nothing is launched and null is answered.
     * The fields of [typed] count as [saveOf] says. Where a secret the detail says the item has cannot be read, or
     * a field whose start this editor handed out is missing from [typed], nothing is saved and the model's line is said
     * ([containedLine]). The engine's answer is handed to [after], and taken by the editor only while that same editor
     * still stands with its save running ([saveAnswered]).
     */
    internal fun saveItemAnswering(itemId: String, opening: Any, number: Long, name: String, typed: Map<EditField, String>, after: (ActionResult) -> Unit): Job? {
        letGoGeneratedOf(itemId, number)
        if (saveUnderWay || name.isBlank()) return null
        val (held, shown) = onShowIn(itemId) ?: return null
        val editor = held.editor ?: return null
        if (held.opening !== opening || editor.number != number || editor.saving) return null
        if (!editable(shown, itemId)) return null
        val detail = shown.itemDetail(itemId) ?: return null
        val save = saveOf(shown, detail, name, typed, editor.handedOut, editor.revealed.shown)
        if (itemFlow.value !== held) return null
        if (save == null) {
            containedLine(Contained.FAILED)?.let { say(it) }
            return null
        }
        saveUnderWay = true
        itemFlow.value = held.withEditor(editor.withSave(running = true, message = null))
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = save()
                    saveAnswered(itemId, opening, number, r)
                    after(r)
                } finally {
                    saveEnded(itemId, opening, number)
                }
            }
        } catch (t: Throwable) {
            saveEnded(itemId, opening, number)
            throw t
        }
    }

    /**
     * The engine's save of the item of [d] with [name], built on the item's KEPT form taken from [shown] now
     * ([VaultContent.keptLoginForm], [VaultContent.keptCardForm], [VaultContent.keptNoteForm]), by its kind as Android
     * builds it; null where the content gives no kept form (nothing may be saved then). No secret is read: a secret field
     * (a login's password, one-time key and notes, a card's number, security code and notes, a note's text) is replaced
     * by its typed text where that text is not empty, and is otherwise kept, written back by the engine as stored. So an
     * empty secret field keeps the stored secret. A secret the editor's Show press brought and handed out as the field's
     * start ([shownSecrets]) is no longer kept: its typed text is saved as typed, the empty text too, which clears it; and
     * where [typed] has no entry for it, nothing is saved.
     *
     * For a login its user name and address, and for a card its cardholder, month, year and postal code, are the text of
     * [typed] where the editor handed out its start ([handedOut]) or that text is not empty; otherwise the item's present
     * value. So a field whose start the person never saw is never saved empty over a value. A field handed out with no
     * entry in [typed] saves nothing. Where the address counts, it is the first address and the item's other addresses
     * follow, as Android keeps them. A typed text is saved exactly as typed, its line breaks too.
     */
    private fun saveOf(
        shown: GuardedContent,
        d: ItemDetail,
        name: String,
        typed: Map<EditField, String>,
        handedOut: Set<EditField>,
        shownSecrets: Set<EditField>,
    ): (suspend () -> ActionResult)? {
        var missing = false
        /**
         * The typed text of a secret field where it is not empty; null keeps the stored secret. A shown secret handed out
         * answers its typed text as it is, the empty text too; with no typed entry the save is refused ([missing]).
         */
        fun replaced(field: EditField): String? {
            val text = typed[field]
            if (field in shownSecrets && field in handedOut) {
                if (text == null) missing = true
                return text
            }
            return text?.takeIf { it.isNotEmpty() }
        }
        fun given(field: EditField): String? {
            val text = typed[field]
            if (field in handedOut) {
                if (text == null) missing = true
                return text
            }
            return text?.takeIf { it.isNotEmpty() }
        }
        val itemId = d.itemId
        val into = d.vaultId
        val notes = replaced(EditField.NOTES)
        val password = replaced(EditField.PASSWORD)
        val totp = replaced(EditField.TOTP)
        val number = replaced(EditField.CARD_NUMBER)
        val code = replaced(EditField.CARD_CODE)
        if (missing) return null
        val save: suspend () -> ActionResult = when (d.type) {
            "login" -> {
                val form = shown.keptLoginForm(itemId) ?: return null
                val username = given(EditField.USERNAME) ?: d.username ?: ""
                val address = given(EditField.ADDRESS)
                val uris = if (address != null) listOf(address) + d.uris.drop(1) else d.uris
                if (missing) return null
                val input = form.edited(
                    name = name, username = username, uris = uris, favorite = d.favorite,
                    password = password, notes = notes, totp = totp,
                )
                ({ shown.saveLogin(itemId, input, into) })
            }
            "card" -> {
                // A card whose detail gives no card fields cannot be read: nothing may be saved.
                val c = d.card ?: return null
                val form = shown.keptCardForm(itemId) ?: return null
                val cardholder = given(EditField.CARDHOLDER) ?: c.cardholder ?: ""
                val expMonth = given(EditField.EXP_MONTH) ?: c.expMonth ?: ""
                val expYear = given(EditField.EXP_YEAR) ?: c.expYear ?: ""
                val postalCode = given(EditField.POSTAL_CODE) ?: c.postalCode ?: ""
                if (missing) return null
                val input = form.edited(
                    name = name, cardholder = cardholder, expMonth = expMonth, expYear = expYear, postalCode = postalCode,
                    favorite = d.favorite, number = number, securityCode = code, notes = notes,
                )
                ({ shown.saveCard(itemId, input, into) })
            }
            "note" -> {
                val form = shown.keptNoteForm(itemId) ?: return null
                val input = form.edited(name = name, favorite = d.favorite, text = notes)
                ({ shown.saveNote(itemId, input, into) })
            }
            else -> return null
        }
        return save
    }

    /**
     * The engine's answer [r] to the save of the editor [number] on the page of [itemId] asked in [opening], taken only
     * while that editor stands there with its save running: done, the editor closes and the item's page is drawn; the
     * model's own contained failure, its line is said ([containedLine]); a message of the engine's, it is held for the
     * editor; no message, nothing is said. In the last three the editor stands.
     */
    private fun saveAnswered(itemId: String, opening: Any, number: Long, r: ActionResult) {
        if (closed) return
        val held = itemFlow.value ?: return
        val editor = held.editor ?: return
        if (held.itemId != itemId || held.opening !== opening || editor.number != number || !editor.saving) return
        val line = containedLine(r)
        when {
            r is ActionResult.Ok -> {
                itemFlow.value = held.withEditor(null)
                letGoEditorDraft()
            }
            line != null -> {
                itemFlow.value = held.withEditor(editor.withSave(running = false, message = null))
                say(line)
            }
            else -> {
                val message = when (r) {
                    is ActionResult.Failed -> r.message
                    is ActionResult.NotDone -> r.message
                    else -> null
                }
                itemFlow.value = held.withEditor(editor.withSave(running = false, message = message?.takeIf { it.isNotEmpty() }))
            }
        }
    }

    /** The save of the editor [number] on the page of [itemId] asked in [opening] ended, answered or not: its mark is taken off. */
    private fun saveEnded(itemId: String, opening: Any, number: Long) {
        saveUnderWay = false
        val held = itemFlow.value ?: return
        val editor = held.editor ?: return
        if (held.itemId == itemId && held.opening === opening && editor.number == number && editor.saving) {
            itemFlow.value = held.withEditor(editor.withSave(running = false, message = editor.said))
        }
    }

    // ---- a new item ----

    /**
     * The vault list's sort and its filter by kind, as Android's list holds them: by the last change or by name, and every
     * kind ([IphoneVaultRows.KIND_ALL]) or one. Fresh at each unlock: they go at a lock, a sign-out, a new opening or
     * [close].
     */
    private var listRecent = false
    private var listKindHeld = IphoneVaultRows.KIND_ALL

    /** The list is ordered by the last change, newest first; else by name. */
    internal val listByRecent: Boolean get() = listRecent

    /** The kind the list is cut to: [IphoneVaultRows.KIND_ALL] or one of [IphoneVaultRows.KIND_CHOICES]. */
    internal val listKind: String get() = listKindHeld

    /**
     * The vault list's filter by vault, as Android's list holds it: every vault ([IphoneVaultRows.VAULT_ALL]) or one
     * vault's id. Fresh at each unlock: it goes with the sort and the kind.
     */
    private var listVaultHeld = IphoneVaultRows.VAULT_ALL

    /** The vault the list is cut to, as held: [IphoneVaultRows.VAULT_ALL] or a vault's id ([IphoneVaultRows.effectiveVault]). */
    internal val listVault: String get() = listVaultHeld

    /**
     * What the engine said when the Trash did not open, said after the Trash's press in Settings' first section until the
     * next press of that section or of the list, Settings' own press, or a successful open; it goes at a lock, a sign-out,
     * a new opening and [close]. Whether an open runs now.
     */
    private var trashSaidHeld: String? = null
    private var trashOpening: Any? = null

    /** The engine's message of the last open of the Trash that did not open, while it is said in Settings; null otherwise. */
    internal val trashSaid: String? get() = trashSaidHeld

    /**
     * The opening of the Trash on show: a new mark at each open of it this model takes, gone when the Trash is left, at a
     * lock, with a new content and at [close]. The entry that stands in the second step of its delete forever, for that
     * opening only. The engine's message of a restore or a delete forever that was not done, said on the Trash's page.
     * Whether a restore or a delete forever runs now.
     */
    private var trashOpened: Any? = null
    private var trashPurgeHeld: String? = null
    private var trashPageSaidHeld: String? = null
    private var trashActing: Any? = null

    private var adding: AddingItem? = null

    /**
     * The new item's editor that stands in place of the vault's list; null for none. It goes whenever the content this
     * model hands changes or goes (a lock, a sign-out, a new opening), at [close], at its leaving's yes and at a done save.
     * No change of it is told by a flow of its own: it changes only at a press of the list, whose run tells the form's
     * change when it ends, and with the content, which is told as the content.
     */
    internal val addingItem: AddingItem? get() = adding

    /**
     * The new item's editor, while the content handed now is of its opening; null otherwise. A vault it holds that the
     * content no longer offers for a new item ([VaultContent.vaultsForNewItems]) is let go here, as the rows are built,
     * so that the personal one is shown chosen again.
     */
    internal fun addingOnShow(): AddingItem? {
        val held = adding ?: return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        if (shown.opening !== held.opening || shown.retired) return null
        val vaultId = held.vaultId ?: return held
        if (shown.vaultsForNewItems().any { it.vaultId == vaultId }) return held
        val now = held.with(vaultId = null)
        adding = now
        return now
    }

    /** The content handed now while something can be saved there ([IphoneVaultRows.canAdd]); null otherwise. */
    private fun addableContent(): GuardedContent? {
        if (closed) return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        if (shown.retired || !IphoneVaultRows.canAdd(shown.state)) return null
        return shown
    }

    /** The content handed now, while this model is not closed; null otherwise. */
    private fun listedContent(): GuardedContent? {
        if (closed) return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        return if (shown.retired) null else shown
    }

    /** The list's sort turns to the other one: by the last change, or by name. Only while a content is open. */
    internal fun toggleListSort() {
        listedContent() ?: return
        listRecent = !listRecent
    }

    /**
     * A kind's choice of the bar's Sort and filter menu: the list is cut to [kind]. Only while a content is open, no item's
     * page and no editor stands, and [kind] is one of [IphoneVaultRows.KIND_CHOICES].
     */
    internal fun chooseListKind(kind: String) {
        if (kind !in IphoneVaultRows.KIND_CHOICES) return
        listedContent() ?: return
        if (itemFlow.value != null || adding != null) return
        listKindHeld = kind
    }

    /**
     * A vault's choice of the bar's Sort and filter menu: the list is cut to [vaultId]. Only while a content is open that
     * lists more than one vault, no item's page and no editor stands, and [vaultId] is every vault or one the open content
     * lists.
     */
    internal fun chooseListVault(vaultId: String) {
        val shown = listedContent() ?: return
        if (itemFlow.value != null || adding != null) return
        if (shown.state.vaults.size < 2) return
        if (vaultId != IphoneVaultRows.VAULT_ALL && shown.state.vaults.none { it.vaultId == vaultId }) return
        listVaultHeld = vaultId
    }

    /** A press of the list or of Settings' first section: what the Trash's open said goes. */
    internal fun trashSaidGoes() {
        trashSaidHeld = null
    }

    /**
     * The Trash's press in Settings' first section: the engine reads it, once ([VaultContent.openTrash]), through the
     * guarded content handed now. Only while the list or Settings stands (no item's page, no editor), no ask stands
     * ([askStands]) and no open runs; otherwise nothing is launched and null is answered. What was said before goes
     * at the press; a message of the engine's that did not open it is held ([trashSaid]) while that content is still the
     * one handed. The engine's answer is handed to [after].
     */
    internal fun openTrashAnswering(after: (ActionResult) -> Unit): Job? {
        if (trashOpening != null) return null
        val shown = listedContent() ?: return null
        if (itemFlow.value != null || adding != null || askStands()) return null
        // The Trash stands over Settings where Settings is held, else over the vault's own page.
        shutVaultForgetServerAsk()
        trashSaidHeld = null
        val mark = Any()
        closeRemoveAskUnderCover()
        if (settingsOnShow()) shutSettingsAsks()
        letGoHeldAsk()
        trashOpening = mark
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.openTrash()
                    trashAnswered(shown, r)
                    after(r)
                } finally {
                    if (trashOpening === mark) trashOpening = null
                }
            }
        } catch (t: Throwable) {
            if (trashOpening === mark) trashOpening = null
            throw t
        }
    }

    /**
     * The answer [r] of the Trash's open on [shown]. Where this model no longer hands that content, or an item's page or
     * an editor stands now, a Trash the engine opened is closed again at once and nothing is said. Otherwise the model's
     * own contained failure is said by its line ([containedLine]) and holds none; a message of the engine's is held; no
     * message holds nothing.
     */
    private fun trashAnswered(shown: GuardedContent, r: ActionResult) {
        val current = !closed && contentFlow.value === shown && !shown.retired
        if (!current || itemFlow.value != null || adding != null) {
            if (r is ActionResult.Ok) closeOpenedTrash(shown)
            return
        }
        // A done open is a new opening of the Trash: nothing of an earlier one stands in it.
        if (r is ActionResult.Ok) {
            letGoTrash()
            trashOpened = Any()
        }
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        trashSaidHeld = message?.takeIf { it.isNotEmpty() }
    }

    /** The Trash the engine opened for [shown] is closed again, through the content's own close or, once it is retired, the engine's. */
    private fun closeOpenedTrash(shown: GuardedContent) {
        if (!shown.retired) {
            closeHeldTrash(shown)
            return
        }
        try {
            shown.inner.closeTrash()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
        }
    }

    /** [shown]'s Trash as its state lists it; null while it holds none or its state cannot be read. */
    private fun heldTrash(shown: GuardedContent): List<TrashItemView>? = try {
        shown.state.trash
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /** What stands for one opening of the Trash goes: its mark, the second step of its delete forever and its said line. */
    private fun letGoTrash() {
        trashOpened = null
        trashPurgeHeld = null
        trashPageSaidHeld = null
    }

    /**
     * The opening of the Trash on show: the mark this model gave the Trash at its open, or, for a Trash it had not marked,
     * a new one given here. Null while no content is handed or it holds no Trash; a Trash that is gone takes with it
     * what stood for its opening ([letGoTrash]).
     */
    internal fun trashOpeningOnShow(): Any? {
        val shown = listedContent() ?: return null
        if (heldTrash(shown) == null) {
            letGoTrash()
            return null
        }
        return trashOpened ?: Any().also { trashOpened = it }
    }

    /**
     * The entry of the Trash whose delete forever stands in its second step; null for none. A step whose entry the Trash
     * no longer lists, or whose Trash is gone, is let go here.
     */
    internal val trashPurgeAsked: String?
        get() {
            val held = trashPurgeHeld ?: return null
            val trash = listedContent()?.let { heldTrash(it) }
            if (trash == null || trash.none { it.itemId == held }) trashPurgeHeld = null
            return trashPurgeHeld
        }

    /** The engine's message of the last restore or delete forever of this opening that was not done; null otherwise. */
    internal val trashPageSaid: String? get() = trashPageSaidHeld

    /**
     * The content handed now and the entry [itemId] of its Trash, only where that Trash is of the opening [opening], no
     * item's page, no editor and none of the account's own pages that hide the vault ([vaultPagesHidden]) stands, no
     * restore or delete forever runs, the entry is listed, something can be saved ([IphoneVaultRows.canAdd]) and nothing
     * is busy; null otherwise. A second step held for an entry no longer listed goes.
     */
    private fun trashEntryIn(itemId: String, opening: Any): Pair<GuardedContent, TrashItemView>? {
        if (trashActing != null) return null
        val shown = listedContent() ?: return null
        if (itemFlow.value != null || adding != null || vaultPagesHidden()) return null
        val trash = heldTrash(shown) ?: return null
        if (trashOpeningOnShow() !== opening) return null
        val entry = trash.firstOrNull { it.itemId == itemId }
        if (entry == null) {
            if (trashPurgeHeld == itemId) trashPurgeHeld = null
            return null
        }
        val state = shown.state
        if (!IphoneVaultRows.canAdd(state) || state.busy || appBusy()) return null
        return shown to entry
    }

    /** Whether the engine's snapshot says it is busy; a snapshot that cannot be read counts as busy, said above once ([fault]). */
    private fun appBusy(): Boolean = try {
        api.snapshot.busy
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        true
    }

    /**
     * Delete forever on the Trash's entry [itemId] of the opening [opening]: its second step stands, in place of any other
     * entry's; nothing is asked of the engine. Only where [trashEntryIn] allows and the entry may be deleted forever.
     */
    internal fun askPurgeFromTrash(itemId: String, opening: Any) {
        val (_, entry) = trashEntryIn(itemId, opening) ?: return
        if (!entry.canPurge) return
        trashPageSaidHeld = null
        trashPurgeHeld = itemId
    }

    /** The second step's back: the step of [itemId] goes and nothing is asked of the engine. */
    internal fun keepInTrash(itemId: String) {
        if (trashPurgeHeld == itemId) trashPurgeHeld = null
    }

    /**
     * Restore on the Trash's entry [itemId] of the opening [opening]: the engine restores it, once
     * ([VaultContent.restoreFromTrash]), only where [trashEntryIn] allows and the entry's view allows a restore; otherwise
     * nothing is launched and null is answered. The answer is taken as [trashActAnswered] says and handed to [after].
     */
    internal fun restoreFromTrashAnswering(itemId: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        val (shown, entry) = trashEntryIn(itemId, opening) ?: return null
        if (!entry.canRestore) return null
        return trashAct(shown, opening, after) { it.restoreFromTrash(itemId) }
    }

    /**
     * The passwords of captured logins shown on the vault's list, by the login's id, and the opening they were read in;
     * held here only, never in an id, a key or a said line. They go with [letGoPendingSaves], which runs wherever the
     * item's shown secrets go ([letGoHistory]), and whenever the list is found not on show or a login no longer listed
     * ([pendingSavesOpening]). The engine's message of the last save or discard of the list that was not done, with its
     * opening. The content a save or a discard runs for now.
     */
    private var pendingShownHeld: Map<String, String> = emptyMap()
    private var pendingShownOpening: Any? = null
    private var pendingSaidHeld: String? = null
    private var pendingSaidOpening: Any? = null
    private var pendingActing: GuardedContent? = null

    /** How many passwords of captured logins the model holds now; never one of them. */
    internal val pendingShownCount: Int get() = pendingShownHeld.size

    /** Every shown password of a captured login goes, and so does the list's said line of a save or a discard. */
    private fun letGoPendingSaves() {
        pendingShownHeld = emptyMap()
        pendingShownOpening = null
        pendingSaidHeld = null
        pendingSaidOpening = null
    }

    /**
     * The content handed now while the vault's list is the page on show there: no item's page, no editor, no import or
     * export, no Trash, no Password health, Settings, import or Sharing page stands, and none of the account's own pages
     * that hide the vault (a recovery kit, a device link: [vaultPagesHidden]). A state that cannot be read counts as no
     * list.
     */
    private fun pendingListIn(): GuardedContent? {
        val shown = listedContent() ?: return null
        if (itemFlow.value != null || addingOnShow() != null) return null
        if (vaultPagesHidden()) return null
        val st = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (st.csvImport != null || st.exporting != null || st.trash != null) return null
        if (st.health != null && healthOnShow()) return null
        if (settingsOnShow() || importSourceOnShow() || sharingOnShow()) return null
        return shown
    }

    /**
     * The content handed now while the notices above the vault's list are on show: the rows draw them on every page of
     * the open vault (the list, an item's page, an editor, the import, the export, the Trash, Password health, Settings
     * and Sharing), so they stand wherever the vault's pages stand and a content is handed: unlocked, and none of the
     * account's own pages that hide the vault (a recovery kit, a device link, an opened link, a comparison:
     * [vaultPagesHidden]). The one gate of every act of those notices; null otherwise.
     */
    private fun aboveNoticesOnShow(): GuardedContent? {
        val shown = listedContent() ?: return null
        if (vaultPagesHidden()) return null
        return shown
    }

    /**
     * The question that stands before a copy of a vault no longer shared with this account is copied into the personal
     * vault ([copy]) or removed from this device: the copy's vault id, never its row object (every state hands new rows),
     * and the content it was asked on.
     */
    private class HeldAsk(val vaultId: String, val copy: Boolean, val content: GuardedContent)

    /** One copy into the personal vault that runs, for the content it was asked on. */
    private class HeldRun(val content: GuardedContent)

    /**
     * What the list of copies no longer shared holds: its question, the copy that runs ([HeldRun], held by the job alone),
     * and the engine's message of the last copy or removal that was not done, with the content it was said in. The
     * question goes in [followHeldVaults] and whenever the model itself puts another page in front of the list or locks
     * ([letGoHeldAsk]); the message in [followHeldVaults]; the run's mark only at the end of its own job.
     */
    private var heldAskNow: HeldAsk? = null
    private var heldRunning: HeldRun? = null
    private var heldSaidNow: String? = null
    private var heldSaidContent: GuardedContent? = null

    /** Whether the model keeps the message of a copy or a removal of the list; never the message itself. */
    internal val heldAnswerKept: Boolean get() = heldSaidNow != null

    /**
     * The content handed now while the list of copies no longer shared is drawn: the bare vault list is the page on
     * show ([pendingListIn]) and its state holds at least one copy. The one gate of the list's drawing and of every act
     * of its presses; null otherwise. A state that cannot be read counts as no list.
     */
    internal fun heldListOnShow(): GuardedContent? {
        val shown = pendingListIn() ?: return null
        val held = heldStateOf(shown)?.held ?: return null
        return if (held.isEmpty()) null else shown
    }

    /** The state of [shown]; null where it cannot be read. */
    private fun heldStateOf(shown: GuardedContent): ContentState? = try {
        shown.state
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /** Whether a copy of the list into the personal vault runs now for the content handed. */
    internal val heldCopyRuns: Boolean get() = heldRunning?.content?.let { it === contentFlow.value } == true

    /** Which question stands for the copy [vaultId] on the list on show: true before a copy, false before a removal, null for none. */
    internal fun heldAsked(vaultId: String): Boolean? {
        val ask = heldAskNow ?: return null
        val shown = heldListOnShow() ?: return null
        if (ask.content !== shown || ask.vaultId != vaultId) return null
        return ask.copy
    }

    /** The engine's message of the last copy or removal of the list that was not done, while the list on show is of its content. */
    internal fun heldSaid(): String? {
        val shown = heldListOnShow() ?: return null
        return if (heldSaidContent === shown) heldSaidNow else null
    }

    /**
     * Each snapshot: the question goes once its copy is no longer held, its content is no longer handed or the list is
     * no longer on show; the message goes once its content is no longer the one handed (a lock, a sign-out, a new
     * content), and is kept while a cover stands in front of the same content.
     */
    private fun followHeldVaults() {
        val listed = listedContent()
        if (heldSaidContent != null && heldSaidContent !== listed) {
            heldSaidNow = null
            heldSaidContent = null
        }
        val ask = heldAskNow ?: return
        val shown = heldListOnShow()
        val held = if (shown != null && ask.content === shown) heldStateOf(shown)?.held.orEmpty() else emptyList()
        if (held.none { it.vaultId == ask.vaultId }) heldAskNow = null
    }

    /**
     * The bare vault list leaves view by the model's own act (another page of the vault comes in front of it, the app goes
     * away, or the model locks), with no new snapshot to follow: the question of its list of copies no longer shared and
     * the question of an undo on a member of a notice above it ([waitingUndoAskNow]) go at once, so that neither stands
     * unseen nor comes back with the list, its yes ready to act.
     */
    private fun letGoHeldAsk() {
        heldAskNow = null
        waitingUndoAskNow = null
    }

    /** The content on show, its state and the copy of [vaultId] it holds. */
    private class HeldIn(val shown: GuardedContent, val state: ContentState, val row: io.silencelen.andvari.core.app.content.HeldVaultRow)

    /**
     * The content on show, its state and the copy [vaultId] it holds, only where the list is drawn ([heldListOnShow])
     * and no copy of the list runs; null otherwise.
     */
    private fun heldRowIn(vaultId: String): HeldIn? {
        if (heldCopyRuns) return null
        val shown = heldListOnShow() ?: return null
        val state = heldStateOf(shown) ?: return null
        val row = state.held.firstOrNull { it.vaultId == vaultId } ?: return null
        return HeldIn(shown, state, row)
    }

    /**
     * The question before the copy [vaultId] is copied into the personal vault: only where its Copy press is drawn and
     * enabled (a readable copy, something can be added, the content not busy). The message said before goes.
     */
    internal fun askHeldSave(vaultId: String) {
        val at = heldRowIn(vaultId) ?: return
        if (!at.row.readable || !IphoneVaultRows.canAdd(at.state) || at.state.busy) return
        heldSaidNow = null
        heldSaidContent = null
        heldAskNow = HeldAsk(vaultId, true, at.shown)
    }

    /** The question before the copy [vaultId] is removed from this device: only where its press is drawn and enabled. */
    internal fun askHeldRemove(vaultId: String) {
        val at = heldRowIn(vaultId) ?: return
        if (at.state.busy) return
        heldSaidNow = null
        heldSaidContent = null
        heldAskNow = HeldAsk(vaultId, false, at.shown)
    }

    /** Back on the question of the copy [vaultId]: it goes, and nothing is asked. */
    internal fun backFromHeldAsk(vaultId: String) {
        val at = heldRowIn(vaultId) ?: return
        val ask = heldAskNow ?: return
        if (ask.vaultId == vaultId && ask.content === at.shown) heldAskNow = null
    }

    /**
     * The yes of the question before a copy: the question goes and the content copies every item of [vaultId] into the
     * personal vault, once ([VaultContent.saveVaultItemsToPersonal]), only while that question stands for that copy on
     * the list drawn, something can be added and the content is not busy; otherwise nothing is launched and null is
     * answered. Every press of the list is off until the answer has come.
     */
    internal fun saveHeldVaultAnswering(vaultId: String, after: (ActionResult) -> Unit): Job? {
        val at = heldRowIn(vaultId) ?: return null
        val shown = at.shown
        val ask = heldAskNow ?: return null
        if (!ask.copy || ask.vaultId != vaultId || ask.content !== shown) return null
        if (!IphoneVaultRows.canAdd(at.state) || at.state.busy) return null
        heldAskNow = null
        val run = HeldRun(shown)
        heldRunning = run
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.saveVaultItemsToPersonal(vaultId)
                    heldAnswered(shown, r)
                    after(r)
                } finally {
                    if (heldRunning === run) heldRunning = null
                }
            }
        } catch (t: Throwable) {
            if (heldRunning === run) heldRunning = null
            throw t
        }
    }

    /**
     * The yes of the question before a removal: the question goes and the content drops this device's copy of
     * [vaultId], once ([VaultContent.removeFromDevice]), only while that question stands for that copy on the list drawn
     * and its row would lose no more changes than [lost], the count the question showed when the yes was drawn
     * ([lostNoMore]). Where more would be lost now, nothing is done and the question stays, drawn with the count that stands.
     */
    internal fun removeHeldVault(vaultId: String, lost: Int) {
        val at = heldRowIn(vaultId) ?: return
        val shown = at.shown
        val ask = heldAskNow ?: return
        if (ask.copy || ask.vaultId != vaultId || ask.content !== shown) return
        if (!lostNoMore(at.row.lostWithCopy, lost)) return
        heldAskNow = null
        heldAnswered(shown, shown.removeFromDevice(vaultId))
    }

    /**
     * The answer [r] of a copy or a removal of the list asked on [shown], taken only while that content is still the one
     * handed: the model's own contained failure is said by its line ([containedLine]); the message of a refusal or of
     * one not done is held for the list with that content; done holds nothing.
     */
    private fun heldAnswered(shown: GuardedContent, r: ActionResult) {
        if (closed || contentFlow.value !== shown || shown.retired) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }?.takeIf { it.isNotEmpty() } ?: return
        heldSaidNow = message
        heldSaidContent = shown
    }

    /**
     * The opening of the vault's list while it is the page on show ([pendingListIn]); null otherwise, and then whatever
     * was shown or said for its captured logins goes ([letGoPendingSaves]). A shown password of another opening, or of
     * a login the content no longer lists, goes here too.
     */
    internal fun pendingSavesOpening(): Any? {
        val shown = pendingListIn()
        if (shown == null) {
            letGoPendingSaves()
            return null
        }
        if (pendingShownOpening != null && pendingShownOpening !== shown.opening) {
            pendingShownHeld = emptyMap()
            pendingShownOpening = null
        }
        if (pendingSaidOpening != null && pendingSaidOpening !== shown.opening) {
            pendingSaidHeld = null
            pendingSaidOpening = null
        }
        if (pendingShownHeld.isNotEmpty()) {
            val listed = shown.state.pendingSaves.map { it.id }.toSet()
            pendingShownHeld = pendingShownHeld.filterKeys { it in listed }
        }
        return shown.opening
    }

    /**
     * A new state [st] of the content handed now: the shown password of a login it no longer lists goes, and so does
     * the said line when neither group of autofill's logins has a login left.
     */
    private fun followPendingShown(st: ContentState) {
        if (st.pendingSaves.isEmpty() && st.appliedSaves.isEmpty()) {
            pendingSaidHeld = null
            pendingSaidOpening = null
        }
        if (pendingShownHeld.isEmpty()) return
        val listed = st.pendingSaves.map { it.id }.toSet()
        pendingShownHeld = pendingShownHeld.filterKeys { it in listed }
    }

    /** The shown password of the captured login [id] of the list on show in [opening]; null otherwise. */
    internal fun pendingSaveShown(id: String, opening: Any): String? =
        if (pendingShownOpening === opening) pendingShownHeld[id] else null

    /** The engine's message of the last save or discard of the list on show in [opening] that was not done; null otherwise. */
    internal fun pendingSaid(opening: Any): String? = if (pendingSaidOpening === opening) pendingSaidHeld else null

    /** Whether a save or a discard of a captured login runs now for the content handed. */
    internal val pendingSaveActs: Boolean get() = pendingActing != null && pendingActing === contentFlow.value

    /**
     * The content handed now and its captured login [id], only where the vault's list of the opening [opening] is the
     * page on show, the content lists that login, no save or discard of the list runs, and, where [idle], neither the
     * content nor the engine is busy; null otherwise.
     */
    private fun pendingSaveIn(id: String, opening: Any, idle: Boolean = true): Pair<GuardedContent, PendingSaveView>? {
        if (pendingSaveActs) return null
        if (pendingSavesOpening() !== opening) return null
        val shown = pendingListIn() ?: return null
        val state = shown.state
        val entry = state.pendingSaves.firstOrNull { it.id == id } ?: return null
        if (idle && (state.busy || appBusy())) return null
        return shown to entry
    }

    /**
     * Show its password on the captured login [id] of the opening [opening]: only where [pendingSaveIn] allows and it is
     * not shown already. The password comes through the ask alone ([AskAgainApi.requestPendingSavePassword] for
     * [SecretUse.SHOW]): at once inside the grace, otherwise after the yes. It is held only where the ask answers a text
     * while the same content is handed, the list of that same opening stands and still lists that login, and it is not
     * shown already; a cancel, a lock or any other end shows nothing, and so does an app with no ask (fail closed). A
     * busy content or engine does not hold it back, as on Android: the read sends nothing and asks for no idle content.
     */
    internal fun showPendingSavePassword(id: String, opening: Any) {
        val (shown, _) = pendingSaveIn(id, opening, idle = false) ?: return
        if (pendingSaveShown(id, opening) != null) return
        val gate = askAgain ?: return
        // The engine's own failure is the model's fault, as any call of the content's is: nothing is shown then.
        contained {
            gate.requestPendingSavePassword(id, SecretUse.SHOW) { text ->
                if (text.isNullOrEmpty() || closed || contentFlow.value !== shown) return@requestPendingSavePassword
                val (now, _) = pendingSaveIn(id, opening, idle = false) ?: return@requestPendingSavePassword
                if (now !== shown || pendingSaveShown(id, opening) != null) return@requestPendingSavePassword
                pendingShownHeld = pendingShownHeld + (id to text)
                pendingShownOpening = opening
            }
        }
    }

    /**
     * Save it on the captured login [id] of the opening [opening]: its shown password goes and the content saves it, once
     * ([VaultContent.confirmPendingSave]), only where [pendingSaveIn] allows and something can be saved
     * ([IphoneVaultRows.canAdd]); otherwise nothing is launched and null is answered.
     */
    internal fun confirmPendingSaveAnswering(id: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        val (shown, _) = pendingSaveIn(id, opening) ?: return null
        if (!IphoneVaultRows.canAdd(shown.state)) return null
        return pendingAct(shown, id, opening, after) { it.confirmPendingSave(id) }
    }

    /**
     * Don't save it on the captured login [id] of the opening [opening]: its shown password goes and the content drops
     * it, once ([VaultContent.discardPendingSave]), only where [pendingSaveIn] allows; otherwise nothing is launched and
     * null is answered.
     */
    internal fun discardPendingSaveAnswering(id: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        val (shown, _) = pendingSaveIn(id, opening) ?: return null
        return pendingAct(shown, id, opening, after) { it.discardPendingSave(id) }
    }

    /**
     * One group of autofill's logins as it was last drawn, by the logins' ids, and a count that grows each time they
     * differ: ids, never a host, a name or a password. The count never goes back and never starts again while the model
     * lives, and says nothing of a login.
     */
    private class ListMark {
        private var drawn: List<String>? = null
        private var mark = 0

        /** The mark of the group whose ids are [ids], in order: a new one whenever they differ from the last drawn. */
        fun of(ids: List<String>): Int {
            if (ids != drawn) {
                drawn = ids
                mark++
            }
            return mark
        }
    }

    private val appliedMark = ListMark()
    private val pendingMark = ListMark()

    /**
     * The mark of the list of logins saved by themselves whose ids are [ids], in order: the same while they stay the
     * same, a new one as soon as a login leaves, comes or moves, and as soon as the list stood empty. A press of that
     * list carries it in its id beside the login's position, so that a press kept from before acts on no login now.
     */
    internal fun appliedListMark(ids: List<String>): Int = appliedMark.of(ids)

    /** As [appliedListMark], for the logins autofill captured to check, whose ids are [ids]. */
    internal fun pendingListMark(ids: List<String>): Int = pendingMark.of(ids)

    /**
     * The content handed now, only where the vault's list of the opening [opening] is the page on show, it lists a login
     * autofill saved by itself (that of [id], where [id] is given), no save, discard or undo of the list runs, and neither
     * the content nor the engine is busy; null otherwise.
     */
    private fun appliedSaveIn(id: String?, opening: Any): GuardedContent? {
        if (pendingSaveActs) return null
        if (pendingSavesOpening() !== opening) return null
        val shown = pendingListIn() ?: return null
        val state = shown.state
        if (state.appliedSaves.isEmpty()) return null
        if (id != null && state.appliedSaves.none { it.id == id }) return null
        if (state.busy || appBusy()) return null
        return shown
    }

    /**
     * Undo on the login [id] autofill saved by itself, of the opening [opening]: the content takes it back, once
     * ([VaultContent.undoAppliedSave]), only where [appliedSaveIn] allows; otherwise nothing is launched and null is answered.
     */
    internal fun undoAppliedSaveAnswering(id: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        val shown = appliedSaveIn(id, opening) ?: return null
        return pendingAct(shown, null, opening, after) { it.undoAppliedSave(id) }
    }

    /**
     * Undo all on the list of the opening [opening]: the content takes back every login it saved by itself, once
     * ([VaultContent.undoAllAppliedSaves]), only where [appliedSaveIn] allows; otherwise nothing is launched and null is answered.
     */
    internal fun undoAllAppliedSavesAnswering(opening: Any, after: (ActionResult) -> Unit): Job? {
        val shown = appliedSaveIn(null, opening) ?: return null
        return pendingAct(shown, null, opening, after) { it.undoAllAppliedSaves() }
    }

    /**
     * Done on the list of the opening [opening]: the content lets the list go, and its undo with it, once
     * ([VaultContent.dismissAppliedSaves]), only where [appliedSaveIn] allows; otherwise nothing is launched and null is answered.
     */
    internal fun dismissAppliedSavesAnswering(opening: Any, after: (ActionResult) -> Unit): Job? {
        val shown = appliedSaveIn(null, opening) ?: return null
        return pendingAct(shown, null, opening, after) { it.dismissAppliedSaves() }
    }

    /**
     * One save, discard or undo on [shown], asked in [opening], while no other runs; the shown password of the captured
     * login [id] goes, where one is named; its answer is handed to [after].
     */
    private fun pendingAct(shown: GuardedContent, id: String?, opening: Any, after: (ActionResult) -> Unit, ask: suspend (GuardedContent) -> ActionResult): Job? {
        if (id != null) pendingShownHeld = pendingShownHeld - id
        pendingSaidHeld = null
        pendingSaidOpening = null
        pendingActing = shown
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = ask(shown)
                    pendingActAnswered(shown, opening, r)
                    after(r)
                } finally {
                    if (pendingActing === shown) pendingActing = null
                }
            }
        } catch (t: Throwable) {
            if (pendingActing === shown) pendingActing = null
            throw t
        }
    }

    /**
     * The answer [r] of a save, a discard or an undo asked on [shown] in [opening], taken only while that content is
     * handed and its list of that opening is on show: the model's own contained failure is said by its line
     * ([containedLine]); a message of the engine's is held for the list, said once above both of its groups; done, or no
     * message, holds nothing, and nor does a message that comes once both groups of the state handed now are empty: it
     * would not be drawn then, and would stand above a later list.
     */
    private fun pendingActAnswered(shown: GuardedContent, opening: Any, r: ActionResult) {
        if (closed || contentFlow.value !== shown || shown.retired) return
        if (pendingListIn() !== shown || shown.opening !== opening) return
        val groupsEmpty = try {
            val state = shown.state
            state.pendingSaves.isEmpty() && state.appliedSaves.isEmpty()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }?.takeIf { it.isNotEmpty() } ?: return
        if (groupsEmpty) return
        pendingSaidHeld = message
        pendingSaidOpening = opening
    }

    /**
     * The second step's press for the entry [itemId] of the opening [opening]: the step goes and the engine deletes the
     * entry forever, once ([VaultContent.purgeFromTrash]). Only where that entry's second step stands, [trashEntryIn]
     * allows and the entry's view allows it; otherwise nothing is launched and null is answered.
     */
    internal fun purgeFromTrashAnswering(itemId: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        if (trashPurgeHeld != itemId) return null
        val (shown, entry) = trashEntryIn(itemId, opening) ?: return null
        if (!entry.canPurge) return null
        trashPurgeHeld = null
        return trashAct(shown, opening, after) { it.purgeFromTrash(itemId) }
    }

    /** One restore or delete forever on [shown], asked in [opening], while no other runs; its answer is handed to [after]. */
    private fun trashAct(shown: GuardedContent, opening: Any, after: (ActionResult) -> Unit, ask: suspend (GuardedContent) -> ActionResult): Job? {
        trashPageSaidHeld = null
        val mark = Any()
        trashActing = mark
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = ask(shown)
                    trashActAnswered(shown, opening, r)
                    after(r)
                } finally {
                    if (trashActing === mark) trashActing = null
                }
            }
        } catch (t: Throwable) {
            if (trashActing === mark) trashActing = null
            throw t
        }
    }

    /**
     * The answer [r] of a restore or a delete forever asked on [shown] in [opening], taken only while that content is
     * handed, its Trash of that opening stands and no item's page and no editor stands: the model's own contained failure
     * is said by its line ([containedLine]) and draws none; a message of the engine's is held for the Trash's page; done,
     * or no message, holds nothing.
     */
    private fun trashActAnswered(shown: GuardedContent, opening: Any, r: ActionResult) {
        if (closed || contentFlow.value !== shown || shown.retired) return
        if (itemFlow.value != null || adding != null) return
        if (heldTrash(shown) == null || trashOpened !== opening) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        trashPageSaidHeld = message?.takeIf { it.isNotEmpty() }
    }

    /**
     * The engine's message of the last sync now of the list that was not done, held for the content it was asked of, with
     * how the content's state said the last sync went when that answer came ([ContentState.sync]; the state holds no time
     * or count of the last sync). It goes at the next press of sync now, at a lock, with a new content, at [close], and for
     * good once a new state of the content says another outcome, whatever page stands then ([followSyncNowSaid]). Whether
     * a sync of the press runs.
     */
    private var syncNowSaidHeld: String? = null
    private var syncNowSaidOutcome: VaultSyncState? = null
    private var syncNowRunning: Any? = null

    /**
     * The engine's message of the last sync now that was not done, while it is held and the content's state still says
     * the outcome it said at the answer; null otherwise. Each new state of the content lets the message go once it says
     * another outcome ([followSyncNowSaid]); the same comparison here is a second guard. A state that cannot be read
     * draws nothing now and lets nothing go.
     */
    internal val syncNowSaid: String?
        get() {
            val held = syncNowSaidHeld ?: return null
            val shown = listedContent() ?: return null
            val outcome = try {
                shown.state.sync
            } catch (t: Throwable) {
                if (!Contained.isFault(t)) throw t
                return null
            }
            if (outcome != syncNowSaidOutcome) {
                syncNowSaidHeld = null
                syncNowSaidOutcome = null
                return null
            }
            return held
        }

    /** Whether a sync now of the list runs now. */
    internal val syncNowRuns: Boolean get() = syncNowRunning != null

    /**
     * The ends of the pulls to sync that wait ([whenSyncEnds]): those that wait for the sync now that runs
     * ([syncNowRunning]), called at its end, and those that wait for the engine's own sync ([ContentState.syncing]),
     * called at the first state of the content that says none runs. Both are called, and let go, when the content goes
     * (a lock, a sign-out, another account) and at [close].
     */
    private val syncNowEnds = ArrayList<() -> Unit>()
    private val ownSyncEnds = ArrayList<() -> Unit>()

    /**
     * A sync runs on the content handed now: a sync now of the list ([syncNowRuns]) or the engine's own
     * ([ContentState.syncing]). None without a content, and none where its state cannot be read.
     */
    internal val syncRuns: Boolean
        get() {
            if (syncNowRunning != null) return true
            val shown = listedContent() ?: return false
            return try {
                shown.state.syncing
            } catch (t: Throwable) {
                if (!Contained.isFault(t)) throw t
                false
            }
        }

    /**
     * [done] as the end of a pull to sync: whoever calls it, it calls [done] once in all, and a fault [done] throws is
     * said as the model says one ([fault]), never thrown on.
     */
    internal fun syncEnd(done: () -> Unit): () -> Unit {
        var called = false
        return {
            if (!called) {
                called = true
                try {
                    done()
                } catch (t: Throwable) {
                    if (!Contained.isFault(t)) throw t
                    fault(null)
                }
            }
        }
    }

    /**
     * [end] waits for the end of the sync that runs now ([syncRuns]): the sync now that runs, else the engine's own; it
     * is called at once where none runs.
     */
    internal fun whenSyncEnds(end: () -> Unit) {
        when {
            syncNowRunning != null -> syncNowEnds += end
            syncRuns -> ownSyncEnds += end
            else -> end()
        }
    }

    /** Every end of [ends] is let go and called once; one that throws (a cancellation) keeps none of the others from it. */
    private fun endSyncWaits(ends: MutableList<() -> Unit>) {
        if (ends.isEmpty()) return
        val now = ends.toList()
        ends.clear()
        var thrown: Throwable? = null
        for (e in now) {
            try {
                e()
            } catch (t: Throwable) {
                if (thrown == null) thrown = t
            }
        }
        thrown?.let { throw it }
    }

    /** Every pull to sync that waits ends now, whatever sync it waited for. */
    private fun endEverySyncWait() {
        try {
            endSyncWaits(syncNowEnds)
        } finally {
            endSyncWaits(ownSyncEnds)
        }
    }

    /** The sync now of [mark] ended: no sync now runs any more, and the pulls that waited for it end. */
    private fun syncNowEnded(mark: Any) {
        if (syncNowRunning !== mark) return
        syncNowRunning = null
        endSyncWaits(syncNowEnds)
    }

    /**
     * Sync now on the list: the engine syncs once ([VaultContent.refresh]) through the guarded content handed now. Only
     * while the list stands (no item's page, no editor), nothing is busy, no sync of the engine's own runs
     * ([ContentState.syncing]) and no other sync of the press runs; otherwise nothing is launched and null is answered.
     * What was held before goes at the press. The engine's answer is taken as [syncNowAnswered] says and handed to [after].
     */
    internal fun syncNowAnswering(after: (ActionResult) -> Unit): Job? {
        if (syncNowRunning != null) return null
        val shown = listedContent() ?: return null
        if (itemFlow.value != null || adding != null) return null
        val state = shown.state
        if (state.busy || state.syncing || appBusy()) return null
        syncNowSaidHeld = null
        syncNowSaidOutcome = null
        val mark = Any()
        syncNowRunning = mark
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.refresh()
                    syncNowAnswered(shown, r)
                    // The sync ended: it is told before the press's own answer, which ends the press's run.
                    syncNowEnded(mark)
                    after(r)
                } finally {
                    syncNowEnded(mark)
                }
            }
        } catch (t: Throwable) {
            syncNowEnded(mark)
            throw t
        }
    }

    /**
     * The answer [r] of a sync now asked of [shown], taken only while that content is still the one handed: the model's
     * own contained failure is said by its line ([containedLine]) and holds none; a message of the engine's is held for
     * the list ([syncNowSaid]) with the outcome the state says now; done, or no message, holds nothing. A state that
     * cannot be read now holds nothing.
     */
    private fun syncNowAnswered(shown: GuardedContent, r: ActionResult) {
        if (closed || contentFlow.value !== shown || shown.retired) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        val held = message?.takeIf { it.isNotEmpty() } ?: return
        val outcome = try {
            shown.state.sync
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        syncNowSaidHeld = held
        syncNowSaidOutcome = outcome
    }

    /** The content the Settings page of the open vault was opened for, while that page stands; null while the list stands. */
    private var settingsFor: GuardedContent? = null

    /** Whether this model holds a Settings page at all, of whatever content. */
    internal val settingsHeld: Boolean get() = settingsFor != null

    /**
     * Settings on the vault's list: its page stands in place of the list, for the content handed now. Only while the list
     * stands (no item's page, no editor, no new item's editor, no Trash held or being opened, and none of Password health,
     * the Sharing page or the import's first page, which Settings' first section opens over Settings), no ask stands
     * ([askStands]) and neither the engine nor the content is busy; otherwise nothing changes. Nothing is asked of the engine. Where the page opens, a call to the phone's AutoFill settings that has
     * not been answered is let go, so that its press asks again.
     */
    internal fun openSettings() {
        val shown = listedContent() ?: return
        if (itemFlow.value != null || adding != null || trashOpening != null || askStands()) return
        if (healthOnShow() || sharingOnShow() || importSourceOnShow()) return
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        if (state.trash != null || state.busy || appBusy()) return
        shutVaultForgetServerAsk()
        closeRemoveAskUnderCover()
        letGoHeldAsk()
        letGoSettingsCopySign()
        settingsFor = shown
        autofillSettingsOpening = false
        letGoRecoveryWarning()
        backupPageOpens()
    }

    /**
     * The Settings page's way back: the list stands again, its search, sort and filters as they were. The page's sign-out
     * question, where one is open, closes with the page, as a question drawn on a screen does when that screen goes; a
     * switch's question, drawn elsewhere, stays. So do the forget question of the card Delete account
     * ([keepUnknownDeletion]) and the question "Forget this server" ([shutVaultForgetServerAsk]): neither stands
     * undrawn and comes back with its hold spent.
     */
    internal fun closeSettings() {
        // The account's deletion under way ([deletionUnderWay]) and an awaited change of the master password
        // ([passwordChangeUnderWay]) hold the page in view.
        if (settingsFor == null || deletionAsking != null || passwordChangeUnderWay) return
        letGoPasswordChange()
        settingsFor = null
        letGoSettingsCopySign()
        backupPageGoes()
        shutSettingsAsks()
    }

    /**
     * Settings is no longer the page drawn: its way back, or another page drawn over it. The page's sign-out question and
     * the forget question of the card Delete account close, as a question drawn on a screen does when that screen goes,
     * so that neither stands undrawn under a cover and comes back with its hold spent; a switch's question stays. An ask
     * of the phone's AutoFill settings that Swift has not taken goes too ([letGoAutofillSettingsAsk]).
     */
    private fun shutSettingsAsks() {
        letGoAutofillSettingsAsk()
        shutSettingsSignOutAsk()
        shutVaultForgetServerAsk()
        keepUnknownDeletion()
    }

    /**
     * On a snapshot: where Settings stands for the content handed now while the vault stays open, but another page stands
     * over it (as [settingsDrawn] reads it, a page of the engine included), its questions close ([shutSettingsAsks]).
     */
    private fun followSettingsCovered(s: AppSnapshot) {
        if (s.phase != AppPhase.UNLOCKED || !settingsOnShow()) return
        if (settingsDrawn() == null) shutSettingsAsks()
    }

    /**
     * The content an ask of the import's page runs on, while one runs; null otherwise. Nothing of the import itself is
     * held: the page follows the content's state alone.
     */
    private var importAsking: GuardedContent? = null

    /** The content handed now with the import it holds open, while no ask of the import's page runs on it; null otherwise. */
    private fun importOpen(): Pair<GuardedContent, io.silencelen.andvari.core.app.CsvImportView>? {
        val shown = listedContent() ?: return null
        if (importAsking === shown) return null
        val view = try {
            shown.state.csvImport
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        } ?: return null
        return shown to view
    }

    /** The content the Sharing page of the open vault was opened for, while that page stands; null while the list stands. */
    private var sharingFor: GuardedContent? = null

    /** Whether this model holds a Sharing page at all, of whatever content. */
    internal val sharingHeld: Boolean get() = sharingFor != null

    /**
     * Sharing, from its press in Settings' first section: its page of the shared vaults, read only, stands over Settings
     * inside its sheet, or in place of the list where no Settings stands, for the content handed now. The vault's list
     * draws no press for it. Only while the list or Settings stands
     * (no item's page, no editor, no new item's editor, no Trash held or being opened, no Password health or import's
     * page), no ask stands ([askStands]) and neither the engine nor the content is busy; otherwise nothing changes. Over
     * Settings, Settings' questions close ([shutSettingsAsks]), as under every page drawn over it. Nothing is asked of the
     * engine: the page draws the shared vaults the snapshot lists at each drawing.
     */
    internal fun openSharing() {
        val shown = listedContent() ?: return
        if (itemFlow.value != null || adding != null || trashOpening != null || healthFor != null || importSourceIn() != null || askStands()) return
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        if (state.trash != null || state.csvImport != null || state.busy || appBusy()) return
        shutVaultForgetServerAsk()
        if (settingsOnShow()) shutSettingsAsks()
        letGoHeldAsk()
        sharingFor = shown
    }

    /**
     * The Sharing page's way back: the list stands again, its search, sort and filters as they were. A members screen of
     * the engine that stands while the page stands is closed with it ([SharedVaultsApi.closeMembers], as a plain act), so it
     * never stands unseen. The one exception is the list an addition back left open under contacts that stood before it
     * ([sharingKeepsMembers]): it is kept, while it and the contacts still stand and nothing closed or replaced it since.
     */
    internal fun closeSharing() {
        // Contacts that stood before an addition back keep its members list: closing it would leave the contacts alone and hide the list pages.
        val members = sharingOnShow() && membersStand() && !(sharingKeepsMembers && contactsStand())
        sharingKeepsMembers = false
        sharingFor = null
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
        // An ask of the page still awaited is answered to a page that is gone: its answer says nothing and empties nothing.
        sharingAsk?.left = true
        letGoDeletedVaultsOffPage()
        if (members) act { vaults.closeMembers() }
        // The page of the people stood over this page: its contacts close with it.
        contained { followPeopleAway() }
    }

    /** Whether the Sharing page stands: opened for the content handed now. */
    internal fun sharingOnShow(): Boolean {
        val held = sharingFor ?: return false
        return held === listedContent()
    }

    /**
     * An ask of the Sharing page (a create of a shared vault, among others) or an answer of the section of prompts above
     * the vault's pages ([promptRun]): the content it was asked in, whether it is a create, and whether the Sharing page
     * was left since, which an answer of the section does not read; [operator]: an answer to a changed recovery key or
     * to Keep that, which holds the asks of Settings' card Recovery off ([operatorPromptAsking]).
     */
    private class SharingAsk(val content: GuardedContent, val create: Boolean, val prompt: Boolean = false, val operator: Boolean = false) {
        var left = false
    }

    /**
     * The Sharing page's ask made last, while it runs; null once it ended. One runs at a time. A new ask lets go of what
     * the top of the page says for an earlier act ([sharingSaidAbove]).
     */
    private var sharingAsk: SharingAsk? = null
        set(value) {
            if (value != null) saidAbove.clear()
            field = value
        }

    /**
     * Whether an ask of the Sharing page runs for the content handed now: every press of the page that asks the engine
     * refuses meanwhile. An ask made in a content that went (a lock, a new content, the model's close) holds nothing.
     */
    internal fun sharingAsking(): Boolean {
        val running = sharingAsk ?: return false
        return running.content === listedContent()
    }

    /** Whether the ask of the Sharing page that runs for the content handed now is a create of a shared vault. */
    internal fun sharingCreating(): Boolean = sharingAsking() && sharingAsk?.create == true

    /**
     * Whether the ask that runs for the content handed now is an answer of the section of prompts above the vault's
     * pages ([promptRun]): Cancel on Settings' card Recovery refuses meanwhile, so that one request is never cancelled
     * twice at once from the section and from the card.
     */
    internal fun promptAsking(): Boolean = sharingAsking() && sharingAsk?.prompt == true

    /**
     * Whether the ask that runs for the content handed now is an answer to a changed recovery key or to Keep that
     * ([operatorAnswerRun]): every ask of Settings' card Recovery refuses meanwhile ([recoveryAwaited]), so that the
     * operator's power to restore the account is never changed from the section and from the card at once.
     */
    internal fun operatorPromptAsking(): Boolean = sharingAsking() && sharingAsk?.operator == true

    /**
     * Whether the Sharing page's presses that ask the engine (the create among them) may be pressed: the page stands
     * alone, nothing is busy and no ask of the page or of the prompts above it runs.
     */
    internal fun sharingCreateFree(): Boolean = !sharingAsking() && sharingAlone() != null

    /**
     * The content of the Sharing page while it stands with no other page over it ([pageOverSharing]; Settings, drawn
     * under it, is none), the rows would draw the vault's pages ([vaultPagesHidden]) and neither the engine nor the
     * content is busy; null otherwise.
     */
    private fun sharingAlone(): GuardedContent? {
        if (!sharingOnShow()) return null
        val shown = listedContent() ?: return null
        if (pageOverSharing()) return null
        if (vaultPagesHidden()) return null
        val busy = try {
            val state = shown.state
            state.trash != null || state.csvImport != null || state.busy || api.snapshot.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
        return if (busy) null else shown
    }

    /**
     * Whether a page is drawn over the Sharing page, read in the order the vault's pages are drawn in
     * ([IphoneVaultRows.open]): an item's page or a new item's editor, the Trash (open, or being opened), Password health,
     * the import's first page, or the content's own import or export. Settings is drawn under the Sharing page: Sharing
     * opened from Settings' first section stands over it, inside its sheet. A content whose state cannot be read counts as
     * covered.
     */
    private fun pageOverSharing(): Boolean {
        if (itemFlow.value != null || adding != null || trashOpening != null || healthFor != null || importSourceIn() != null) return true
        val shown = listedContent() ?: return true
        return try {
            val state = shown.state
            state.trash != null || state.csvImport != null || state.exporting != null
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
    }

    /** Whether [asked] is still the ask that runs, for the Sharing page that stands now as it stood when it was asked. */
    private fun sharingAskHolds(asked: SharingAsk): Boolean =
        sharingAsk === asked && !asked.left && sharingFor === asked.content && asked.content === listedContent()

    /**
     * Create a shared vault on the Sharing page: the engine creates one this account owns ([SharedVaultsApi.createVault]),
     * once, with [name] trimmed as Android trims it, by the road of every account's action ([sharingRun]). Only where the
     * page stands alone and nothing is busy ([sharingAlone]), the name is not blank and no ask of the page runs for this
     * content; otherwise nothing is launched and null is answered.
     */
    internal fun createSharedVaultAnswering(name: String, after: (VaultActionResult) -> Unit): Job? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        return sharingRun(shown, true, { vaults.createVault(trimmed) }, after)
    }

    /**
     * Answer, in the section of prompts above the vault's pages, the shared vault offered to this account by [prompt],
     * the very prompt object a press was drawn from: the engine accepts ([SharedVaultsApi.acceptIncoming], [accept] true)
     * or declines ([SharedVaultsApi.declineIncoming]) that object, once, by the road of the section's answers
     * ([promptRun]), said as every account's action is said. Only while the section may be answered ([promptsAlone]) and
     * that very object still stands in the snapshot's prompts; where it was answered meanwhile, taken back, asked anew,
     * or renewed by the engine with another line (a new object for the same asking), nothing is launched and null is
     * answered, so an answer always answers the line that was shown. No question comes before a decline, as on Android.
     */
    internal fun answerIncomingVaultAnswering(prompt: AccountPrompt.IncomingVault, accept: Boolean, after: (VaultActionResult) -> Unit): Job? {
        val shown = promptsAlone() ?: return null
        val prompts = try {
            api.snapshot.account?.prompts.orEmpty()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (prompts.none { it === prompt }) return null
        return promptRun(shown, { if (accept) vaults.acceptIncoming(prompt) else vaults.declineIncoming(prompt) }, { r -> wordsFor(r) }, after)
    }

    /**
     * Open, from the section of prompts above the vault's pages, the comparison of codes that would accept the new key
     * that [prompt] names ([ContactsApi.openCompareForNewKey]), with that very prompt object, once, by the road of the
     * section's answers ([promptRun]). Only while the press may be pressed ([keyChangedAlone]: the section may be answered
     * and no warning before a share stands), no comparison stands, and that very object still stands in the snapshot's
     * prompts; otherwise nothing is launched and null is answered, so a press kept from an earlier picture never opens a
     * comparison for a prompt the engine answered or renewed. The numbers of comparisons go as it is asked
     * ([letGoCompare]), so that the page it opens gets a new one. A refusal is said under that very prompt object
     * ([keyChangedSaid]), as the notices above the list say theirs, and only while the content it was asked in is still
     * handed; an answer that arrives once its object no longer stands is kept nowhere.
     */
    internal fun openCompareForNewKeyAnswering(prompt: AccountPrompt.KeyChanged, after: (PlainResult) -> Unit): Job? {
        val shown = keyChangedAlone() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.comparing != null) return null
        if (account.prompts.none { it === prompt }) return null
        keyChangedSaid.removeAll { it.prompt === prompt }
        letGoCompare()
        return promptRun(shown, { contacts.openCompareForNewKey(prompt) }, { null }) { r ->
            if (!r.done) {
                snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                    keyChangedSaid.removeAll { it.prompt === prompt }
                    keyChangedSaid += KeyChangedSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                }
            }
            after(r)
        }
    }

    /**
     * The content handed now while Compare codes of a contact's changed key may be pressed: the section's answers may be
     * given ([promptsAlone]), the snapshot reads, and no warning before a share stands, as the Sharing page's own
     * opening of a comparison asks ([openCompareAnswering]); null otherwise. The one gate of that press: the act takes it
     * at the tap and the rows draw the press by it ([keyChangedFree]). The offered vault's presses keep [promptsAlone].
     */
    private fun keyChangedAlone(): GuardedContent? {
        val shown = promptsAlone() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        return if (account.shareWarning != null) null else shown
    }

    /** Whether Compare codes of a contact's changed key may be pressed now ([keyChangedAlone]). */
    internal fun keyChangedFree(): Boolean = keyChangedAlone() != null

    /**
     * The content handed now while the prompts above the vault's pages may be answered: the pages that build that section
     * stand ([aboveNoticesOnShow]: the vault's list and every page of the open vault drawn in its place, the Sharing page
     * among them, and never a page of the account that hides them, such as a comparison of codes, the people, the links,
     * a move, an opened link or a kit), neither the engine nor the content is busy, and no ask of the Sharing page or of
     * the section runs for this content ([sharingAsking]); null otherwise. The one gate of every answer of the section
     * (a changed key's Compare codes also waits for no warning before a share: [keyChangedAlone]); the rows draw its
     * presses off by the same look ([promptsFree], [keyChangedFree]).
     */
    private fun promptsAlone(): GuardedContent? {
        if (sharingAsking()) return null
        val shown = aboveNoticesOnShow() ?: return null
        if (appBusy()) return null
        val busy = try {
            shown.state.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
        return if (busy) null else shown
    }

    /** Whether the presses of the section of prompts above the vault's pages may be pressed now ([promptsAlone]). */
    internal fun promptsFree(): Boolean = promptsAlone() != null

    /**
     * Run an answer of the section of prompts asked in [shown], marked as the one ask of the Sharing page and of the
     * section ([sharingAsk]), so that no other answer and no ask of the Sharing page is taken meanwhile: by the road of
     * every account's action ([runSaying]). [words] is said, and the answer handed to [after], only while the content it
     * was asked in is still the one handed and the model is open; the mark goes when the work ends, whatever the end.
     */
    private fun <R : IntentResult> promptRun(shown: GuardedContent, intent: suspend AppApi.() -> R, words: (R) -> Words?, after: (R) -> Unit): Job =
        promptRun(SharingAsk(shown, false, true), intent, words, after)

    /** As [promptRun], under the mark [asked], made for this one ask. */
    private fun <R : IntentResult> promptRun(asked: SharingAsk, intent: suspend AppApi.() -> R, words: (R) -> Words?, after: (R) -> Unit): Job {
        sharingAsk = asked
        val holds = { sharingAsk === asked && !closed && asked.content === listedContent() }
        val job = try {
            runSaying(intent, { r -> if (holds()) words(r) else null }) { r -> if (holds()) after(r) }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
        job.invokeOnCompletion { if (sharingAsk === asked) sharingAsk = null }
        return job
    }

    /** A refusal of the opening of a changed key's comparison: the prompt object it was asked for, its content, what is said. */
    private class KeyChangedSaid(val prompt: AccountPrompt.KeyChanged, val content: GuardedContent, val said: Said)

    /**
     * What is said under each contact's changed key, by the prompt object itself. A new object the engine hands for the
     * same person was never asked, so nothing is said under it. Let go once its object no longer stands in a snapshot
     * ([followPromptsStanding]), also while nothing of the section is drawn; at a new ask for that object; at the model's
     * lock; and on a read once its content is no longer handed.
     */
    private val keyChangedSaid = ArrayList<KeyChangedSaid>()

    /** What is said under [prompt], that very object, for an opening of its comparison that was refused; null where nothing is. */
    internal fun keyChangedSaid(prompt: AccountPrompt.KeyChanged): Said? {
        val held = keyChangedSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            keyChangedSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each changed key's prompt object, in the order the model first saw them stand. */
    private val keyChangedNumbers = ArrayList<Pair<AccountPrompt.KeyChanged, Long>>()

    /** The last number given to such a prompt object; never given twice in this model's life. */
    private var keyChangedCounted = 0L

    /**
     * The number of [prompt] for its rows' ids above the vault's pages, as [incomingNumber] numbers an offered vault: by
     * the object itself, from a counter never used twice, let go once the object no longer stands in the snapshot. A
     * renewed prompt for the same person is a new object, so it gets a new number and its rows new ids. The ids carry
     * this number and never the person's id.
     */
    internal fun keyChangedNumber(prompt: AccountPrompt.KeyChanged): Long {
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.KeyChanged>()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        keyChangedNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (keyChangedNumbers.none { it.first === p }) keyChangedNumbers += p to ++keyChangedCounted
        }
        return keyChangedNumbers.first { it.first === prompt }.second
    }

    /**
     * The numbers of the prompts drawn above the vault's pages that no longer stand in [s] go, also where nothing of the
     * section is drawn, so that an object that went and came back is numbered anew and no press kept from before it went
     * finds its row; and so does what is said under such an object ([keyChangedSaid]), so that it is never said again.
     */
    private fun followPromptsStanding(s: AppSnapshot) {
        val standing = s.account?.prompts.orEmpty()
        incomingNumbers.removeAll { n -> standing.none { it === n.first } }
        keyChangedNumbers.removeAll { n -> standing.none { it === n.first } }
        keyChangedSaid.removeAll { n -> standing.none { it === n.prompt } }
        recoveryPromptNumbers.removeAll { n -> standing.none { it === n.first } }
        val rows = standing.filterIsInstance<AccountPrompt.RecoveryRequest>().flatMap { it.requests }
        recoveryPromptRowNumbers.removeAll { n -> rows.none { it === n.first } }
        recoveryPromptSaid.removeAll { n -> standing.none { it === n.prompt } }
        operatorPromptNumbers.removeAll { n -> standing.none { it === n.first } }
        operatorPromptSaid.removeAll { n -> standing.none { it === n.prompt } }
        peopleListNumbers.removeAll { n -> standing.none { it === n.first } }
        // A locked snapshot holds no account: the ticks wait for the unlock, and go if their object does not stand then.
        if (s.locked == null) peopleTicks.removeAll { n -> standing.none { it === n.prompt } }
        peopleListSaid.removeAll { n -> standing.none { it === n.prompt } }
        personPromptNumbers.removeAll { n -> standing.none { it === n.first } }
        personPromptSaid.removeAll { n -> standing.none { it === n.prompt } }
        connectionPromptNumbers.removeAll { n -> standing.none { it === n.first } }
        connectionPromptSaid.removeAll { n -> standing.none { it === n.prompt } }
        // The fields of a changed recovery key and of Keep that are new once the section stands again: a text typed
        // before the section went never counts after it.
        contained { if (aboveNoticesOnShow() == null) letGoOperatorPrompts() }
    }

    /**
     * Cancel, above the vault's pages, the request [row] of the recovery request [prompt]
     * ([io.silencelen.andvari.core.app.RecoveryApi.cancelRecoveryRequest]), that very row object, once, by the road of
     * the section's answers ([promptRun]), with no question first, as Android asks it. Only while the presses of this
     * prompt may be pressed ([recoveryPromptAlone]), that very prompt object stands in the snapshot's prompts with that
     * very row object in it, and Settings' card Recovery does not draw that request itself ([recoveryCardRequestIds]);
     * otherwise nothing is launched and null is answered, so a press kept from an earlier picture never cancels a
     * request of a prompt the engine renewed or a row that went. A refusal is said under that very prompt object
     * ([recoveryPromptSaid]), only while the content it was asked in is still handed and the object still stands.
     */
    internal fun cancelPromptedRecoveryRequestAnswering(prompt: AccountPrompt.RecoveryRequest, row: RecoveryRequestRow, after: (PlainResult) -> Unit): Job? {
        val shown = recoveryPromptAlone() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.prompts.none { it === prompt }) return null
        if (prompt.requests.none { it === row }) return null
        if (row.requestId in recoveryCardRequestIds()) return null
        recoveryPromptSaid.removeAll { it.prompt === prompt }
        return promptRun(shown, { recovery.cancelRecoveryRequest(row) }, { null }) { r ->
            if (!r.done) {
                snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                    recoveryPromptSaid.removeAll { it.prompt === prompt }
                    recoveryPromptSaid += RecoveryPromptSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                }
            }
            after(r)
        }
    }

    /**
     * This was me on the recovery request [prompt] ([io.silencelen.andvari.core.app.RecoveryApi.recoveryRequestWasMe]),
     * that very prompt object, once, by the road of the section's answers ([promptRun]). Only while the presses of this
     * prompt may be pressed ([recoveryPromptAlone]: no ask of Settings' card Recovery runs), that very object stands
     * and it holds a request; otherwise nothing is asked and null is answered. Settings' card Recovery open or not, This
     * was me is the prompt's own: the card has no such press.
     */
    internal fun recoveryRequestWasMeAnswering(prompt: AccountPrompt.RecoveryRequest, after: (PlainResult) -> Unit): Job? {
        val shown = recoveryPromptAlone() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.prompts.none { it === prompt }) return null
        if (prompt.requests.isEmpty()) return null
        return promptRun(shown, {
            recovery.recoveryRequestWasMe(prompt)
            PlainResult.DONE
        }, { null }, after)
    }

    /**
     * The content handed now while the way to Settings' recovery screen under the recovery request [prompt] may be
     * pressed: the presses of that prompt may be pressed and that very object stands ([operatorPromptAlone]: no ask of
     * the section, of the Sharing page or of Settings' card Recovery runs), it offers that way
     * ([AccountPrompt.RecoveryRequest.offersRecoverySettings]: requests could not be read and the copy is not stopped),
     * the card is offered and not drawn open ([recoveryCardOpen]), and the person can stand on the Settings page with
     * nothing over it: it stands so already ([settingsDrawn]), or the list stands alone, with no other page of the
     * open vault held or being opened, so that Settings opens in its place ([openSettings]); null otherwise.
     */
    private fun recoverySettingsAlone(prompt: AccountPrompt.RecoveryRequest): GuardedContent? {
        val shown = operatorPromptAlone(prompt) ?: return null
        if (!prompt.offersRecoverySettings) return null
        return recoveryCardReachable(shown)
    }

    /**
     * [shown], while the way to Settings' card Recovery can be taken in it: the card is offered and not drawn open
     * ([recoveryCardOpen]), and the person can stand on the Settings page with nothing over it, as it stands already
     * ([settingsDrawn]) or as the list stands alone, with no other page of the open vault held or being opened, so that
     * Settings opens in its place; null otherwise.
     */
    private fun recoveryCardReachable(shown: GuardedContent): GuardedContent? {
        if (recoveryCardOpen()) return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneRecoveryRows.offered(account)) return null
        if (settingsDrawn()?.first === shown) return shown
        if (settingsOnShow() || sharingOnShow() || healthOnShow() || importSourceIn() != null) return null
        if (itemFlow.value != null || adding != null || trashOpening != null) return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (state.trash != null || state.csvImport != null || state.exporting != null) return null
        return shown
    }

    /** Whether the way to Settings' recovery screen under [prompt] may be pressed now ([recoverySettingsAlone]). */
    internal fun recoverySettingsFree(prompt: AccountPrompt.RecoveryRequest): Boolean = recoverySettingsAlone(prompt) != null

    /** The content [recoverySettingsCounted] was last given for; the number goes up when another content is handed. */
    private var recoverySettingsIn: GuardedContent? = null

    /** The last number given to the way to Settings' recovery screen; never given twice in this model's life. */
    private var recoverySettingsCounted = 0L

    /**
     * The number of the way to Settings' recovery screen for its row's id, beside the prompt's own number: a new one
     * each time another content is handed (an unlock among them), so that a press kept from before a lock or a new
     * content finds no row and asks nothing in the content handed since.
     */
    internal fun recoverySettingsNumber(): Long {
        val shown = listedContent()
        if (shown !== recoverySettingsIn) {
            recoverySettingsIn = shown
            recoverySettingsCounted++
        }
        return recoverySettingsCounted
    }

    /**
     * The way to Settings' recovery screen under the recovery request [prompt], that very object, as Android's press
     * under the unreadable line: the Settings page stands in place of the list where it did not ([openSettings]), and
     * the engine opens the recovery screen, once ([io.silencelen.andvari.core.app.RecoveryApi.openRecovery]), as the
     * card's own press asks it ([openRecoveryAnswering]): by [runIn] with the recovery section, so that a refusal is said
     * on the card, on the page the person now stands on. Unlike the card's own press it asks also where a recovery screen
     * read earlier still stands, as Android's press and the engine read the requests again then: the card the person
     * lands on is the one read at this tap, or says that this read failed. Only while [recoverySettingsAlone] reads;
     * otherwise nothing changes, nothing is asked and null is answered. The ask runs under the card's one mark ([askRecovery]) and
     * under a mark of the section's answers ([sharingAsk]), so that no other answer of the section, no ask of the
     * Sharing page and no ask of the card is taken meanwhile; both marks go when the work ends, whatever its end, also
     * when the call throws.
     */
    internal fun openRecoveryFromPromptAnswering(prompt: AccountPrompt.RecoveryRequest, after: (PlainResult) -> Unit): Job? {
        val shown = recoverySettingsAlone(prompt) ?: return null
        return openRecoveryCardFrom(shown, after)
    }

    /**
     * The way to Settings' card Recovery from above the vault's pages, asked in [shown] once its own look allowed it: the
     * Settings page stands in place of the list where it did not ([openSettings]), and the engine opens the recovery
     * screen once ([io.silencelen.andvari.core.app.RecoveryApi.openRecovery]) by [runIn] with the recovery section, under
     * the card's one mark ([askRecovery]) and a mark of the section's answers ([sharingAsk]); both marks go when the work
     * ends, whatever its end, also when the call throws. Null where Settings does not stand for [shown] after all.
     */
    private fun openRecoveryCardFrom(shown: GuardedContent, after: (PlainResult) -> Unit): Job? {
        if (!settingsOnShow()) {
            trashSaidGoes()
            openSettings()
        }
        if (settingsDrawn()?.first !== shown) return null
        val asked = SharingAsk(shown, false, true)
        sharingAsk = asked
        val job = try {
            askRecovery { runIn(SaidSection.RECOVERY, { recovery.openRecovery() }, after = after) }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
        job.invokeOnCompletion { if (sharingAsk === asked) sharingAsk = null }
        return job
    }

    /**
     * The content handed now while the presses of a recovery request above the vault's pages may be pressed: the
     * section's answers may be given ([promptsAlone]) and no ask of Settings' card Recovery runs ([recoveryAsking]);
     * null otherwise. The one gate of those presses: the acts take it at the tap and the rows draw them by it
     * ([recoveryPromptFree]).
     */
    private fun recoveryPromptAlone(): GuardedContent? {
        if (recoveryAsking != null) return null
        return promptsAlone()
    }

    /** Whether the presses of a recovery request above the vault's pages may be pressed now ([recoveryPromptAlone]). */
    internal fun recoveryPromptFree(): Boolean = recoveryPromptAlone() != null

    /**
     * The content handed now while Make a new kit on the card of a kit due after a server's move may be pressed: the
     * section's answers may be given and no ask of Settings' card Recovery runs ([recoveryPromptAlone]), [prompt] is that
     * very card of the snapshot now, and the way to Settings' card Recovery can be taken ([recoveryCardReachable]); null
     * otherwise. The one gate of that press: the act takes it at the tap and the rows draw the press by it.
     */
    private fun kitAfterMoveAlone(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt): GuardedContent? {
        val shown = recoveryPromptAlone() ?: return null
        if (snapshotOrNull()?.account?.kitAfterMove !== prompt) return null
        return recoveryCardReachable(shown)
    }

    /** Whether Make a new kit on the card of a kit due after a server's move may be pressed now ([kitAfterMoveAlone]). */
    internal fun kitAfterMoveFree(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt): Boolean = kitAfterMoveAlone(prompt) != null

    /**
     * Make a new kit on the card of a kit due after a server's move, for [prompt], that very card. Android's press makes
     * the kit with the master password typed on its card; the iPhone's leads to Settings' card Recovery, where the kit is
     * made with the password typed there ([openRecoveryCardFrom]), so no password is asked or kept above a page. Only while
     * [kitAfterMoveAlone] reads; otherwise nothing changes, nothing is asked and null is answered.
     */
    internal fun openKitAfterMoveAnswering(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt, after: (PlainResult) -> Unit): Job? {
        val shown = kitAfterMoveAlone(prompt) ?: return null
        return openRecoveryCardFrom(shown, after)
    }

    /**
     * Later on the card of a kit due after a server's move ([io.silencelen.andvari.core.app.RecoveryApi.kitAfterMoveLater]),
     * for [prompt], that very card, as Android's Later: only while the notices above the vault's pages are on show
     * ([aboveNoticesOnShow]), the engine is not busy and [prompt] is the snapshot's card now; otherwise nothing. The engine
     * puts the card off until the next unlock.
     */
    internal fun kitAfterMoveLater(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt) {
        if (aboveNoticesOnShow() == null || appBusy()) return
        if (snapshotOrNull()?.account?.kitAfterMove !== prompt) return
        act { recovery.kitAfterMoveLater(prompt) }
    }

    /** The number of each offer to finish an unfinished move, in the order the model first saw them stand. */
    private val unfinishedMoveNumbers = ArrayList<Pair<io.silencelen.andvari.core.app.UnfinishedVaultMove, Long>>()

    /** The last number given to such an offer; never given twice in this model's life. */
    private var unfinishedMoveCounted = 0L

    /**
     * The number of [move] for its offer's ids above the vault's pages, as [moveStoredNumber] numbers a notice: by the
     * object itself, from a counter never used twice, let go once the object no longer stands in the snapshot. So a press
     * drawn for one move never reaches another vault's move, also when the list of moves changed before the tap.
     */
    internal fun unfinishedMoveNumber(move: io.silencelen.andvari.core.app.UnfinishedVaultMove): Long {
        val standing = snapshotOrNull()?.account?.unfinishedMoves.orEmpty()
        unfinishedMoveNumbers.removeAll { n -> n.first !== move && standing.none { it === n.first } }
        for (n in standing + move) {
            if (unfinishedMoveNumbers.none { it.first === n }) unfinishedMoveNumbers += n to ++unfinishedMoveCounted
        }
        return unfinishedMoveNumbers.first { it.first === move }.second
    }

    /** The unfinished move of the number [number] while that very object stands in the snapshot now; null otherwise. */
    private fun unfinishedMoveAt(number: Long): io.silencelen.andvari.core.app.UnfinishedVaultMove? {
        val held = unfinishedMoveNumbers.firstOrNull { it.second == number }?.first ?: return null
        return snapshotOrNull()?.account?.unfinishedMoves.orEmpty().firstOrNull { it === held }
    }

    /**
     * The content handed now while Finish on an offer to finish an unfinished move may be pressed: the section's answers
     * may be given ([promptsAlone]) and no move asked from the move's page runs ([moveRun]); null otherwise.
     */
    private fun unfinishedMoveAlone(): GuardedContent? {
        if (moveRun != null) return null
        return promptsAlone()
    }

    /** Whether Finish on an offer to finish an unfinished move may be pressed now ([unfinishedMoveAlone]). */
    internal fun unfinishedMoveFree(): Boolean = unfinishedMoveAlone() != null

    /**
     * Finish on the offer of the number [number], as Android's: the engine opens the move's page for the old vault of the
     * unfinished move that stands now under that number ([io.silencelen.andvari.core.app.SharedVaultsApi.openMoveEverything]
     * with that move's own vault row), once, by the road of the section's answers ([promptRun]). Only while
     * [unfinishedMoveAlone] reads and that very object stands; otherwise nothing is asked and null is answered.
     */
    internal fun finishUnfinishedMoveAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val shown = unfinishedMoveAlone() ?: return null
        val move = unfinishedMoveAt(number) ?: return null
        return promptRun(shown, { vaults.openMoveEverything(move.vault) }, { wordsFor(it) }, after)
    }

    /**
     * Later on the offer of the number [number] ([io.silencelen.andvari.core.app.SharedVaultsApi.unfinishedMoveLater]), with
     * the move that stands now under that number, as Android's Later: only while the notices above the vault's pages are
     * on show and the engine is not busy; otherwise nothing. The engine puts that offer off until the next unlock.
     */
    internal fun unfinishedMoveLaterNumbered(number: Long) {
        if (aboveNoticesOnShow() == null || appBusy()) return
        val move = unfinishedMoveAt(number) ?: return
        act { vaults.unfinishedMoveLater(move) }
    }

    /**
     * Whether Settings' card Recovery is drawn open now, by the very look by which the vault's pages draw the Settings
     * page ([IphoneVaultRows.open]): the vault's pages are on show, Settings stands for the content handed now, that
     * content holds no import, export or Trash of its own and no Password health page on show, no Sharing page and no
     * import's first page stands over Settings, no item's page and no
     * new item's editor of its opening stands over Settings, and the card is offered with a recovery screen standing.
     * A Trash or an item still being opened hides nothing until its page stands, as on the page.
     */
    internal fun recoveryCardOpen(): Boolean {
        val shown = listedContent() ?: return false
        if (!settingsOnShow()) return false
        if (sharingOnShow() || importSourceOnShow()) return false
        val s = snapshotOrNull() ?: return false
        if (!IphoneVaultRows.shows(placeOf(s), s)) return false
        val account = s.account ?: return false
        if (account.recovery == null || !IphoneRecoveryRows.offered(account)) return false
        val item = itemFlow.value
        val add = adding
        try {
            val state = shown.state
            if (state.csvImport != null || state.exporting != null || state.trash != null) return false
            if (state.health != null && healthOnShow()) return false
            if (item != null && shown.opening === item.opening && shown.itemDetail(item.itemId) != null) return false
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return false
        }
        return add == null || shown.opening !== add.opening
    }

    /**
     * The ids of the requests that Settings' card Recovery draws now, each with its own Cancel; empty while the card is
     * not drawn open ([recoveryCardOpen]). The one look of the section of prompts at what the card draws: the section
     * draws no row and no Cancel of these, and its Cancel asks nothing for one of these, so that no request is drawn
     * with two Cancels on one page.
     */
    internal fun recoveryCardRequestIds(): Set<String> {
        if (!recoveryCardOpen()) return emptySet()
        return snapshotOrNull()?.account?.recovery?.requests.orEmpty().map { it.requestId }.toSet()
    }

    /** A refusal of a Cancel of a recovery request above the vault's pages: the prompt object it was asked for, its content, what is said. */
    private class RecoveryPromptSaid(val prompt: AccountPrompt.RecoveryRequest, val content: GuardedContent, val said: Said)

    /**
     * What is said under each recovery request prompt, by the prompt object itself, as under a changed key
     * ([keyChangedSaid]): let go once its object no longer stands ([followPromptsStanding]), at a new ask for that
     * object, at the model's lock, and on a read once its content is no longer handed.
     */
    private val recoveryPromptSaid = ArrayList<RecoveryPromptSaid>()

    /** What is said under [prompt], that very object, for a Cancel that was refused; null where nothing is. */
    internal fun recoveryPromptSaid(prompt: AccountPrompt.RecoveryRequest): Said? {
        val held = recoveryPromptSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            recoveryPromptSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each recovery request prompt object, and of each of its row objects, for their rows' ids. */
    private val recoveryPromptNumbers = ArrayList<Pair<AccountPrompt.RecoveryRequest, Long>>()
    private val recoveryPromptRowNumbers = ArrayList<Pair<RecoveryRequestRow, Long>>()

    /** The last number given to such a prompt or row object; never given twice in this model's life. */
    private var recoveryPromptCounted = 0L

    /** The recovery request prompts standing in the snapshot now; empty where it cannot be read. */
    private fun recoveryPromptsStanding(): List<AccountPrompt.RecoveryRequest> = try {
        api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.RecoveryRequest>()
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        emptyList()
    }

    /**
     * The number of [prompt] for its rows' ids above the vault's pages, as [keyChangedNumber] numbers a changed key: by
     * the object itself, from a counter never used twice, let go once the object no longer stands. A renewed prompt is
     * a new object, so its rows get new ids even where it holds the same requests.
     */
    internal fun recoveryPromptNumber(prompt: AccountPrompt.RecoveryRequest): Long {
        val standing = recoveryPromptsStanding()
        recoveryPromptNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (recoveryPromptNumbers.none { it.first === p }) recoveryPromptNumbers += p to ++recoveryPromptCounted
        }
        return recoveryPromptNumbers.first { it.first === prompt }.second
    }

    /**
     * The number of the request [row] for its rows' ids under its prompt: by the row object itself, from the same
     * counter, let go once no standing prompt holds it. The ids carry this number and never the request's id.
     */
    internal fun recoveryPromptRowNumber(row: RecoveryRequestRow): Long {
        val rows = recoveryPromptsStanding().flatMap { it.requests }
        recoveryPromptRowNumbers.removeAll { n -> n.first !== row && rows.none { it === n.first } }
        for (r in rows + row) {
            if (recoveryPromptRowNumbers.none { it.first === r }) recoveryPromptRowNumbers += r to ++recoveryPromptCounted
        }
        return recoveryPromptRowNumbers.first { it.first === row }.second
    }

    /**
     * Turn off ([keep] false) or Keep ([keep] true) on the changed recovery key [prompt] above the vault's pages
     * ([io.silencelen.andvari.core.app.RecoveryApi.answerRecoveryKeyChanged]), that very prompt object, with [password]
     * as typed in its own field, once, by the road of the section's answers ([operatorAnswerRun]). Only where the copy
     * is not stopped and [password] is not empty, and as [operatorAnswerRun] allows; otherwise nothing is launched and
     * null is answered. [password] is kept nowhere: only the engine's call gets it.
     */
    internal fun answerRecoveryKeyChangedAnswering(prompt: AccountPrompt.RecoveryKeyChanged, keep: Boolean, password: String, after: (RecoveryChangeResult) -> Unit): Job? {
        if (password.isEmpty() || prompt.stoppedLine != null) return null
        return operatorAnswerRun(prompt, { recovery.answerRecoveryKeyChanged(prompt, keep, password) }, after)
    }

    /**
     * Keep ([keep] true) or Turn off ([keep] false) on Keep that [prompt] above the vault's pages
     * ([io.silencelen.andvari.core.app.RecoveryApi.answerKeepOperatorRecovery]), by the same rule as
     * [answerRecoveryKeyChangedAnswering]. [password] is kept nowhere.
     */
    internal fun answerKeepOperatorRecoveryAnswering(prompt: AccountPrompt.KeepOperatorRecovery, keep: Boolean, password: String, after: (RecoveryChangeResult) -> Unit): Job? {
        if (password.isEmpty() || prompt.stoppedLine != null) return null
        return operatorAnswerRun(prompt, { recovery.answerKeepOperatorRecovery(prompt, keep, password) }, after)
    }

    /**
     * Later on the changed recovery key [prompt] ([io.silencelen.andvari.core.app.RecoveryApi.recoveryKeyChangedLater]):
     * nothing is sent; once, as [operatorQuietRun] allows, also on a stopped copy.
     */
    internal fun recoveryKeyChangedLaterAnswering(prompt: AccountPrompt.RecoveryKeyChanged, after: (PlainResult) -> Unit): Job? =
        operatorQuietRun(prompt, { recovery.recoveryKeyChangedLater(prompt) }, after)

    /**
     * Not now on Keep that [prompt] ([io.silencelen.andvari.core.app.RecoveryApi.keepOperatorRecoveryNotNow]): nothing is
     * sent; once, as [operatorQuietRun] allows, also on a stopped copy.
     */
    internal fun keepOperatorRecoveryNotNowAnswering(prompt: AccountPrompt.KeepOperatorRecovery, after: (PlainResult) -> Unit): Job? =
        operatorQuietRun(prompt, { recovery.keepOperatorRecoveryNotNow(prompt) }, after)

    /**
     * The content handed now while [prompt], that very object, stands in the snapshot's prompts and the presses of the
     * section that touch recovery may be pressed ([recoveryPromptAlone]: the section may be answered, no ask of the
     * section or of the Sharing page runs, and no ask of Settings' card Recovery runs); null otherwise.
     */
    private fun operatorPromptAlone(prompt: AccountPrompt): GuardedContent? {
        val shown = recoveryPromptAlone() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        return if (account.prompts.any { it === prompt }) shown else null
    }

    /**
     * Run an answer that changes who may restore the account, for [prompt], by the road of the section's answers
     * ([promptRun]) under a mark that also holds the asks of Settings' card Recovery off ([operatorPromptAsking]), with
     * nothing said above the page. Only while [operatorPromptAlone] reads; otherwise null. A refusal is said under that
     * very prompt object ([operatorPromptSaid]), only while the content it was asked in is still handed and the object
     * still stands, in the words Settings' card Recovery uses for the same result ([wordsFor]).
     */
    private fun operatorAnswerRun(prompt: AccountPrompt, intent: suspend AppApi.() -> RecoveryChangeResult, after: (RecoveryChangeResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        operatorPromptSaid.removeAll { it.prompt === prompt }
        return promptRun(SharingAsk(shown, false, true, true), intent, { null }) { r ->
            if (!r.done) {
                snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                    operatorPromptSaid.removeAll { it.prompt === prompt }
                    operatorPromptSaid += OperatorPromptSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                }
            }
            after(r)
        }
    }

    /** Run [act], an answer for [prompt] that sends nothing, as [operatorAnswerRun] runs its answers; DONE once the engine took it. */
    private fun operatorQuietRun(prompt: AccountPrompt, quiet: AppApi.() -> Unit, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        return promptRun(SharingAsk(shown, false, true, true), {
            quiet(this)
            PlainResult.DONE
        }, { null }, after)
    }

    /** A refusal of an answer to a changed recovery key or to Keep that: the prompt object it was asked for, its content, what is said. */
    private class OperatorPromptSaid(val prompt: AccountPrompt, val content: GuardedContent, val said: Said)

    /**
     * What is said under each changed recovery key and each Keep that, by the prompt object itself, as under a recovery
     * request ([recoveryPromptSaid]): let go once its object no longer stands ([followPromptsStanding]), at a new answer
     * for that object, at the model's lock, and on a read once its content is no longer handed.
     */
    private val operatorPromptSaid = ArrayList<OperatorPromptSaid>()

    /** What is said under [prompt], that very object, for an answer that was refused; null where nothing is. */
    internal fun operatorPromptSaid(prompt: AccountPrompt): Said? {
        val held = operatorPromptSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            operatorPromptSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each changed recovery key and each Keep that prompt object, for its rows' ids, given in [operatorPromptsIn]. */
    private val operatorPromptNumbers = ArrayList<Pair<AccountPrompt, Long>>()

    /** The content the numbers of [operatorPromptNumbers] were given in; they go when another content is handed. */
    private var operatorPromptsIn: GuardedContent? = null

    /** The last number given to such a prompt object; never given twice in this model's life. */
    private var operatorPromptCounted = 0L

    /** The numbers of the two operator prompts go, so that every field and press of theirs is new at the next drawing. */
    private fun letGoOperatorPrompts() {
        operatorPromptNumbers.clear()
        operatorPromptsIn = null
    }

    /**
     * The number of [prompt], a changed recovery key or a Keep that, for its rows' ids above the vault's pages, as
     * [recoveryPromptNumber] numbers a recovery request: by the object itself, from a counter never used twice, let go
     * once the object no longer stands, at the model's lock, when another content is handed and while the section does
     * not stand ([followPromptsStanding]). Its field's id carries this number, so a text typed under one object, before
     * a lock or before the section went never counts under another or after it. The ids never carry the server's name.
     */
    internal fun operatorPromptNumber(prompt: AccountPrompt): Long {
        val shown = listedContent()
        if (shown !== operatorPromptsIn) {
            operatorPromptNumbers.clear()
            operatorPromptsIn = shown
        }
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filter { it is AccountPrompt.RecoveryKeyChanged || it is AccountPrompt.KeepOperatorRecovery }
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        operatorPromptNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (operatorPromptNumbers.none { it.first === p }) operatorPromptNumbers += p to ++operatorPromptCounted
        }
        return operatorPromptNumbers.first { it.first === prompt }.second
    }

    /**
     * Use these on this device on the list of people [prompt] above the vault's pages
     * ([io.silencelen.andvari.core.app.ContactsApi.usePeople]), that very prompt object, once, by the road of the
     * section's answers ([promptRun]), with the ids of the people of that object's own list that are ticked now
     * ([peopleTicked]), in the list's order. Only while the presses of this list may be pressed ([operatorPromptAlone]:
     * the section may be answered, no ask of the section, of the Sharing page or of Settings' card Recovery runs, and
     * that very object stands) and at least one person is ticked; otherwise nothing is asked and null is answered. The
     * ids are taken at the tap, so a tick changed while the call runs changes nothing that is sent; the object's number
     * is renewed as it is asked ([renewPeopleListNumber]), so no row or press drawn before the ask counts after it. A
     * refusal is said under that very prompt object ([peopleListSaid]), only while the content it was asked in is still
     * handed and the object still stands.
     */
    internal fun usePeopleAnswering(prompt: AccountPrompt.PeopleList, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        val ids = prompt.people.filterIndexed { place, _ -> peopleTicked(prompt, place) }.map { it.userId }
        if (ids.isEmpty()) return null
        peopleListSaid.removeAll { it.prompt === prompt }
        renewPeopleListNumber(prompt)
        return promptRun(shown, { contacts.usePeople(prompt, ids) }, { null }) { r ->
            if (!r.done) {
                snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                    peopleListSaid.removeAll { it.prompt === prompt }
                    peopleListSaid += PeopleListSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                }
            }
            after(r)
        }
    }

    /**
     * Later on the list of people [prompt] ([io.silencelen.andvari.core.app.ContactsApi.peopleLater]): nothing becomes
     * current and no id is sent, whatever is ticked; once, by the rule of [usePeopleAnswering] but for the ticks. DONE
     * once the engine took it.
     */
    internal fun peopleLaterAnswering(prompt: AccountPrompt.PeopleList, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        renewPeopleListNumber(prompt)
        return promptRun(shown, {
            contacts.peopleLater(prompt)
            PlainResult.DONE
        }, { null }, after)
    }

    /** Whether the presses and the ticks of the list of people [prompt] may be pressed now ([operatorPromptAlone]). */
    internal fun peopleListFree(prompt: AccountPrompt.PeopleList): Boolean = operatorPromptAlone(prompt) != null

    /** The places in the list of [prompt], that very object, that the person unticked; every other place is ticked. */
    private class PeopleTicks(val prompt: AccountPrompt.PeopleList) {
        val unticked = HashSet<Int>()
    }

    /**
     * The ticks of each list of people, by the prompt object itself, as Android keeps them by the object: a new object
     * starts with every person ticked and takes nothing from another. They stand across a new picture of the same
     * object, a lock and a change of page, and go once their object no longer stands ([followPromptsStanding]).
     */
    private val peopleTicks = ArrayList<PeopleTicks>()

    /** Whether the person at [place] in the list of [prompt], that very object, is ticked: every person is at first. */
    internal fun peopleTicked(prompt: AccountPrompt.PeopleList, place: Int): Boolean =
        peopleTicks.firstOrNull { it.prompt === prompt }?.unticked?.contains(place) != true

    /**
     * Keep the tick [on] of the person at [place] in the list of [prompt], as the row of that place holds it now. Only
     * while the ticks may be changed ([peopleListFree]: that very object stands and no ask runs); otherwise nothing is
     * kept, so a tick changed while an answer runs never stands.
     */
    internal fun peopleTick(prompt: AccountPrompt.PeopleList, place: Int, on: Boolean) {
        if (place !in prompt.people.indices || !peopleListFree(prompt)) return
        val held = peopleTicks.firstOrNull { it.prompt === prompt } ?: PeopleTicks(prompt).also { peopleTicks += it }
        if (on) held.unticked.remove(place) else held.unticked.add(place)
    }

    /** A refusal of Use these on this device: the prompt object it was asked for, its content, what is said. */
    private class PeopleListSaid(val prompt: AccountPrompt.PeopleList, val content: GuardedContent, val said: Said)

    /**
     * What is said under each list of people, by the prompt object itself, as under a recovery request
     * ([recoveryPromptSaid]): let go once its object no longer stands ([followPromptsStanding]), at a new ask for that
     * object, at the model's lock, and on a read once its content is no longer handed.
     */
    private val peopleListSaid = ArrayList<PeopleListSaid>()

    /** What is said under [prompt], that very object, for a Use that was refused; null where nothing is. */
    internal fun peopleListSaid(prompt: AccountPrompt.PeopleList): Said? {
        val held = peopleListSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            peopleListSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each list of people prompt object, for its rows' ids. */
    private val peopleListNumbers = ArrayList<Pair<AccountPrompt.PeopleList, Long>>()

    /** The last number given to such a prompt object; never given twice in this model's life. */
    private var peopleListCounted = 0L

    /**
     * The number of [prompt], a list of people, for its rows' ids above the vault's pages, as [recoveryPromptNumber]
     * numbers a recovery request: by the object itself, from a counter never used twice, let go once the object no
     * longer stands ([followPromptsStanding]), and renewed at each ask for it ([renewPeopleListNumber]). A renewed prompt
     * is a new object, so its rows get new ids even where it holds the same people. The ids carry this number and the
     * person's place in the list, never an account's id or a label.
     */
    internal fun peopleListNumber(prompt: AccountPrompt.PeopleList): Long {
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.PeopleList>()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        peopleListNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (peopleListNumbers.none { it.first === p }) peopleListNumbers += p to ++peopleListCounted
        }
        return peopleListNumbers.first { it.first === prompt }.second
    }

    /**
     * A new number for [prompt] as an answer for it is asked: the ticks the rows drew before the ask are under ids no
     * longer drawn, so a tick changed while the answer runs is kept nowhere, and every row after it starts from the
     * ticks the model keeps ([peopleTicks]).
     */
    private fun renewPeopleListNumber(prompt: AccountPrompt.PeopleList) {
        peopleListNumbers.removeAll { it.first === prompt }
        peopleListNumbers += prompt to ++peopleListCounted
    }

    /**
     * Use on this device on a person another of the account's devices made, [prompt]
     * ([io.silencelen.andvari.core.app.ContactsApi.useOnThisDevice]), that very prompt object, once, by the road of the
     * section's answers ([promptRun]). Only while its presses may be pressed ([operatorPromptAlone]: the section may be
     * answered, no ask of the section, of the Sharing page or of Settings' card Recovery runs, and that very object
     * stands); otherwise nothing is asked and null is answered. The object's number is renewed as it is asked
     * ([renewPersonPromptNumber]), so no press drawn before the ask counts after it. A refusal is said under that very
     * prompt object ([personPromptSaid]), only while the content it was asked in is still handed and the object still
     * stands, in the words of the section's other answers.
     */
    internal fun useOnThisDeviceAnswering(prompt: AccountPrompt.NewPerson, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        personPromptSaid.removeAll { it.prompt === prompt }
        renewPersonPromptNumber(prompt)
        return promptRun(shown, { contacts.useOnThisDevice(prompt) }, { null }) { r ->
            if (!r.done) {
                snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                    personPromptSaid.removeAll { it.prompt === prompt }
                    personPromptSaid += PersonPromptSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                }
            }
            after(r)
        }
    }

    /**
     * Don't use on that person [prompt] ([io.silencelen.andvari.core.app.ContactsApi.dontUseOnThisDevice]): nothing is
     * sent; once, by the rule of [useOnThisDeviceAnswering]. DONE once the engine took it.
     */
    internal fun dontUseOnThisDeviceAnswering(prompt: AccountPrompt.NewPerson, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        personPromptSaid.removeAll { it.prompt === prompt }
        renewPersonPromptNumber(prompt)
        return promptRun(shown, {
            contacts.dontUseOnThisDevice(prompt)
            PlainResult.DONE
        }, { null }, after)
    }

    /** Whether the two presses of the person [prompt] may be pressed now ([operatorPromptAlone]). */
    internal fun personPromptFree(prompt: AccountPrompt.NewPerson): Boolean = operatorPromptAlone(prompt) != null

    /** A refusal of Use on this device: the prompt object it was asked for, its content, what is said. */
    private class PersonPromptSaid(val prompt: AccountPrompt.NewPerson, val content: GuardedContent, val said: Said)

    /**
     * What is said under each person another device made, by the prompt object itself: let go once its object no longer
     * stands ([followPromptsStanding]), at a new ask for that object, at the model's lock, and on a read once its
     * content is no longer handed.
     */
    private val personPromptSaid = ArrayList<PersonPromptSaid>()

    /** What is said under [prompt], that very object, for a Use on this device that was refused; null where nothing is. */
    internal fun personPromptSaid(prompt: AccountPrompt.NewPerson): Said? {
        val held = personPromptSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            personPromptSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each person prompt object, for its rows' ids, given in [personPromptsIn]. */
    private val personPromptNumbers = ArrayList<Pair<AccountPrompt.NewPerson, Long>>()

    /** The content the numbers of [personPromptNumbers] were given in; they go when another content is handed. */
    private var personPromptsIn: GuardedContent? = null

    /** The last number given to such a prompt object; never given twice in this model's life. */
    private var personPromptCounted = 0L

    /**
     * The number of [prompt], a person another device made, for its rows' ids above the vault's pages: by the object
     * itself, from a counter never used twice, let go once the object no longer stands ([followPromptsStanding]), at the
     * model's lock and when another content is handed, and renewed at each ask for it ([renewPersonPromptNumber]). So a
     * press kept from before a renewal of the prompt, a lock, a new content or an ask finds no row and asks nothing,
     * and a press drawn for one object never acts for another. The ids never carry an account's id, a label or a
     * device's name.
     */
    internal fun personPromptNumber(prompt: AccountPrompt.NewPerson): Long {
        val shown = listedContent()
        if (shown !== personPromptsIn) {
            personPromptNumbers.clear()
            personPromptsIn = shown
        }
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.NewPerson>()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        personPromptNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (personPromptNumbers.none { it.first === p }) personPromptNumbers += p to ++personPromptCounted
        }
        return personPromptNumbers.first { it.first === prompt }.second
    }

    /** A new number for [prompt] as an answer for it is asked: no press drawn before the ask counts after it. */
    private fun renewPersonPromptNumber(prompt: AccountPrompt.NewPerson) {
        personPromptNumbers.removeAll { it.first === prompt }
        personPromptNumbers += prompt to ++personPromptCounted
    }

    /** The numbers of the persons' prompts go, so that every press of theirs is new at the next drawing. */
    private fun letGoPersonPrompts() {
        personPromptNumbers.clear()
        personPromptsIn = null
    }

    /**
     * Try again on a connection whose answer could not be posted, [prompt], that very prompt object, by the road of
     * [linkAct] with [LinkAct.retryConnection]: where this phone keeps no name, the question for the name opens first
     * and nothing is posted until it is answered. Only where [prompt] can be sent again and its presses may be pressed
     * ([connectionRetryAlone]); otherwise nothing is asked and null is answered. The answer is posted by the road of the
     * section's answers ([promptRun]), so no other ask of the section, of the Sharing page or of Settings' card Recovery
     * is taken meanwhile; the object's number is renewed as it is posted ([renewConnectionPromptNumber]). An answer that
     * did not connect is said under that very prompt object ([connectionPromptSaid]), only while the content it was
     * asked in is still handed and the object still stands, in the words the model has for that result ([wordsFor]).
     */
    internal fun retryConnectionAnswering(prompt: AccountPrompt.ConnectionNotMade, after: (ConnectResult) -> Unit): Job? =
        startLinkAct(LinkAct.retryConnection(prompt), { r -> if (r is ConnectResult) after(r) }, true)

    /**
     * The content handed now while Try again of the prompt [act] names may be pressed: the act sends a connection's
     * answer again, that prompt can be sent again, and its presses may be pressed ([operatorPromptAlone]: the section
     * may be answered, no ask of the section, of the Sharing page or of Settings' card Recovery runs, and that very
     * object stands); null otherwise.
     */
    private fun connectionRetryAlone(act: LinkAct): GuardedContent? {
        val prompt = act.prompt?.takeIf { act.kind == LinkActKind.RETRY_CONNECTION && it.canRetry } ?: return null
        return operatorPromptAlone(prompt)
    }

    /**
     * Post the answer of the prompt [act] names, asked in [shown], by the road of the section's answers ([promptRun]),
     * with nothing said above the page: an engine that needs the name asks it for that act ([askName]); an answer that
     * did not connect is said under that very prompt object.
     */
    private fun connectionRetryRun(act: LinkAct, shown: GuardedContent, intent: suspend AppApi.() -> IntentResult, after: (IntentResult) -> Unit): Job? {
        val prompt = act.prompt ?: return null
        connectionPromptSaid.removeAll { it.prompt === prompt }
        renewConnectionPromptNumber(prompt)
        return promptRun(shown, intent, { null }) { r ->
            if (nameNeeded(r)) {
                val now = api.snapshot
                current(act, now)?.let { askName(it, after, now, true) }
            } else {
                if (!r.done) {
                    snapshotOrNull()?.takeIf { s -> s.account?.prompts.orEmpty().any { it === prompt } }?.let { s ->
                        connectionPromptSaid.removeAll { it.prompt === prompt }
                        connectionPromptSaid += ConnectionPromptSaid(prompt, shown, Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()))
                    }
                }
                after(r)
            }
        }
    }

    /**
     * Drop the connection [prompt] ([io.silencelen.andvari.core.app.LinksApi.dropConnection]): nothing is sent and the
     * prompt closes; once, by the road of the section's answers ([promptRun]), only while its presses may be pressed
     * ([operatorPromptAlone]); otherwise nothing is asked and null is answered. DONE once the engine took it.
     */
    internal fun dropConnectionAnswering(prompt: AccountPrompt.ConnectionNotMade, after: (PlainResult) -> Unit): Job? {
        val shown = operatorPromptAlone(prompt) ?: return null
        connectionPromptSaid.removeAll { it.prompt === prompt }
        renewConnectionPromptNumber(prompt)
        return promptRun(shown, {
            links.dropConnection(prompt)
            PlainResult.DONE
        }, { null }, after)
    }

    /** Whether the presses of the connection [prompt] may be pressed now ([operatorPromptAlone]). */
    internal fun connectionPromptFree(prompt: AccountPrompt.ConnectionNotMade): Boolean = operatorPromptAlone(prompt) != null

    /** An answer of Try again that did not connect: the prompt object it was posted for, its content, what is said. */
    private class ConnectionPromptSaid(val prompt: AccountPrompt.ConnectionNotMade, val content: GuardedContent, val said: Said)

    /**
     * What is said under each connection whose answer was not posted, by the prompt object itself: let go once its
     * object no longer stands ([followPromptsStanding]), at a new ask for that object, at the model's lock, and on a
     * read once its content is no longer handed.
     */
    private val connectionPromptSaid = ArrayList<ConnectionPromptSaid>()

    /** What is said under [prompt], that very object, for a Try again that did not connect; null where nothing is. */
    internal fun connectionPromptSaid(prompt: AccountPrompt.ConnectionNotMade): Said? {
        val held = connectionPromptSaid.firstOrNull { it.prompt === prompt } ?: return null
        val standing = snapshotOrNull()?.account?.prompts.orEmpty().any { it === prompt }
        if (held.content !== listedContent() || !standing) {
            connectionPromptSaid.remove(held)
            return null
        }
        return held.said
    }

    /** The number of each connection prompt object, for its rows' ids, given in [connectionPromptsIn]. */
    private val connectionPromptNumbers = ArrayList<Pair<AccountPrompt.ConnectionNotMade, Long>>()

    /** The content the numbers of [connectionPromptNumbers] were given in; they go when another content is handed. */
    private var connectionPromptsIn: GuardedContent? = null

    /** The last number given to such a prompt object; never given twice in this model's life. */
    private var connectionPromptCounted = 0L

    /**
     * The number of [prompt], a connection whose answer was not posted, for its rows' ids above the vault's pages, by
     * the rule of [personPromptNumber]: by the object itself, from a counter never used twice, let go once the object no
     * longer stands, at the model's lock and when another content is handed, and renewed at each ask for it. The ids
     * never carry the person's name.
     */
    internal fun connectionPromptNumber(prompt: AccountPrompt.ConnectionNotMade): Long {
        val shown = listedContent()
        if (shown !== connectionPromptsIn) {
            connectionPromptNumbers.clear()
            connectionPromptsIn = shown
        }
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.ConnectionNotMade>()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        connectionPromptNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (connectionPromptNumbers.none { it.first === p }) connectionPromptNumbers += p to ++connectionPromptCounted
        }
        return connectionPromptNumbers.first { it.first === prompt }.second
    }

    /** A new number for [prompt] as an answer for it is asked: no press drawn before the ask counts after it. */
    private fun renewConnectionPromptNumber(prompt: AccountPrompt.ConnectionNotMade) {
        connectionPromptNumbers.removeAll { it.first === prompt }
        connectionPromptNumbers += prompt to ++connectionPromptCounted
    }

    /** The numbers of the connections' prompts go, so that every press of theirs is new at the next drawing. */
    private fun letGoConnectionPrompts() {
        connectionPromptNumbers.clear()
        connectionPromptsIn = null
    }

    /** A copy of a stored move's late items that runs: the content it was asked in and the notice it was asked for. */
    private class MoveStoredCopy(val content: GuardedContent, val number: Long, val notice: MoveStoredNotice)

    /** The copy asked last, while it runs; null once it ended. One runs at a time, for every notice. */
    private var moveStoredCopy: MoveStoredCopy? = null

    /**
     * Copy, above the vault's list, the items added or changed in a move's old vault after its copies into the new vault
     * ([SharedVaultsApi.bringLateIntoMove]), for the notice of the number [number] ([moveStoredNumber]) as it stands in the
     * snapshot at this call: once, only while the notices above the list are on show ([aboveNoticesOnShow]), nothing is
     * busy, no other such copy and no undo of a notice of a change that waited ([undoWaitingNoticeAnswering]) runs, and
     * that notice still offers a copy. A refusal is said under the notice that stands for the same old vault when the
     * answer arrives ([moveStoredSaid]), also where the copy itself renewed the notice (it copied some items before it was
     * refused), and only while the content it was asked in is still handed; a late answer says nothing. Otherwise
     * nothing is launched and null is answered.
     */
    internal fun copyMoveStoredAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (noticeActRuns) return null
        val shown = aboveNoticesOnShow() ?: return null
        if (appBusy()) return null
        val notice = moveStoredAt(number) ?: return null
        if (!notice.canCopy || notice.copiedLine != null) return null
        moveStoredSaid.remove(notice.oldVaultId)
        val asked = MoveStoredCopy(shown, number, notice)
        moveStoredCopy = asked
        val job = try {
            runSaying({ vaults.bringLateIntoMove(notice) }, { null }) { r ->
                if (moveStoredCopyHolds(asked)) {
                    if (!r.done) snapshotOrNull()?.let { s -> moveStoredSaid[notice.oldVaultId] = shown to Said(placeOf(s), r, wordsFor(r) ?: Words.ofResult()) }
                    after(r)
                }
            }
        } catch (t: Throwable) {
            if (moveStoredCopy === asked) moveStoredCopy = null
            throw t
        }
        job.invokeOnCompletion { if (moveStoredCopy === asked) moveStoredCopy = null }
        return job
    }

    /**
     * Whether the content [asked] was asked in is still handed and a notice still stands for the old vault it was asked
     * for: the very notice, or the one the copy renewed.
     */
    private fun moveStoredCopyHolds(asked: MoveStoredCopy): Boolean =
        !closed && listedContent() === asked.content && moveStoredFor(asked.notice.oldVaultId) != null

    /** The notice of a move stored outside it that stands now for the old vault [oldVaultId]; null where none does. */
    private fun moveStoredFor(oldVaultId: String): MoveStoredNotice? =
        snapshotOrNull()?.account?.movesStoredOutside.orEmpty().firstOrNull { it.oldVaultId == oldVaultId }

    /** The number of each offered vault's prompt object, in the order the model first saw them stand. */
    private val incomingNumbers = ArrayList<Pair<AccountPrompt.IncomingVault, Long>>()

    /** The last number given to a prompt object; never given twice in this model's life. */
    private var incomingCounted = 0L

    /**
     * The number of [prompt] for its rows' ids above the vault's pages: every offered vault's prompt object that stands in
     * the snapshot now and has none gets the next number, in the snapshot's order, and [prompt] too where it was drawn
     * from a snapshot that no longer stands; an object that no longer stands is forgotten. A renewed prompt of the same
     * vault and asking is a new object, so it gets a new number and its rows new ids: a press drawn for the earlier one
     * is never reached by the new one's id.
     */
    internal fun incomingNumber(prompt: AccountPrompt.IncomingVault): Long {
        val standing = try {
            api.snapshot.account?.prompts.orEmpty().filterIsInstance<AccountPrompt.IncomingVault>()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            emptyList()
        }
        incomingNumbers.removeAll { n -> n.first !== prompt && standing.none { it === n.first } }
        for (p in standing + prompt) {
            if (incomingNumbers.none { it.first === p }) incomingNumbers += p to ++incomingCounted
        }
        return incomingNumbers.first { it.first === prompt }.second
    }

    /** The number of each notice of a move stored outside it, in the order the model first saw them stand. */
    private val moveStoredNumbers = ArrayList<Pair<MoveStoredNotice, Long>>()

    /** The last number given to such a notice; never given twice in this model's life. */
    private var moveStoredCounted = 0L

    /**
     * The number of [notice] for its rows' ids above the vault's list, as [incomingNumber] numbers a prompt: by the object
     * itself, from a counter never used twice, let go once the object no longer stands in the snapshot. The engine hands
     * a new object whenever anything the notice shows changes, so a press drawn for the earlier one finds no row. The
     * line said for an old vault that no notice stands for any more goes here.
     */
    internal fun moveStoredNumber(notice: MoveStoredNotice): Long {
        val standing = snapshotOrNull()?.account?.movesStoredOutside.orEmpty()
        moveStoredNumbers.removeAll { n -> n.first !== notice && standing.none { it === n.first } }
        for (n in standing + notice) {
            if (moveStoredNumbers.none { it.first === n }) moveStoredNumbers += n to ++moveStoredCounted
        }
        moveStoredSaid.keys.retainAll(standing.map { it.oldVaultId }.toSet())
        return moveStoredNumbers.first { it.first === notice }.second
    }

    /** The number of each move's note, in the order the model first saw them stand. */
    private val moveNoteNumbers = ArrayList<Pair<MoveNote, Long>>()

    /** The last number given to a move's note; never given twice in this model's life. */
    private var moveNoteCounted = 0L

    /** The number of [note] for its rows' ids above the vault's list, as [moveStoredNumber] numbers a notice. */
    internal fun moveNoteNumber(note: MoveNote): Long {
        val standing = snapshotOrNull()?.account?.moveNotes.orEmpty()
        moveNoteNumbers.removeAll { n -> n.first !== note && standing.none { it === n.first } }
        for (n in standing + note) {
            if (moveNoteNumbers.none { it.first === n }) moveNoteNumbers += n to ++moveNoteCounted
        }
        return moveNoteNumbers.first { it.first === note }.second
    }

    /** The number of each notice of a change that waited, in the order the model first saw them stand. */
    private val waitingNoticeNumbers = ArrayList<Pair<WaitingNotice, Long>>()

    /** The last number given to such a notice; never given twice in this model's life. */
    private var waitingNoticeCounted = 0L

    /**
     * The number of [notice] for its rows' ids above the vault's list, as [moveStoredNumber] numbers a notice: by the
     * object itself, from a counter never used twice, let go once the object no longer stands in the snapshot. The engine
     * hands the same object while its line, its values and its undo are unchanged, and a new one otherwise, so a press
     * drawn for the earlier one finds no row. The line said for a notice's id that no notice stands with any more goes
     * here.
     */
    internal fun waitingNoticeNumber(notice: WaitingNotice): Long {
        val standing = snapshotOrNull()?.account?.waitingNotices.orEmpty()
        waitingNoticeNumbers.removeAll { n -> n.first !== notice && standing.none { it === n.first } }
        for (n in standing + notice) {
            if (waitingNoticeNumbers.none { it.first === n }) waitingNoticeNumbers += n to ++waitingNoticeCounted
        }
        waitingNoticeSaid.keys.retainAll(standing.map { it.noticeId }.toSet())
        return waitingNoticeNumbers.first { it.first === notice }.second
    }

    /** The notice of a change that waited that stands now with the id [noticeId]; null where none does. */
    private fun waitingNoticeFor(noticeId: String): WaitingNotice? =
        snapshotOrNull()?.account?.waitingNotices.orEmpty().firstOrNull { it.noticeId == noticeId }

    /** The notice of a change that waited of the number [number] while that very object stands in the snapshot now. */
    private fun waitingNoticeAt(number: Long): WaitingNotice? {
        val held = waitingNoticeNumbers.firstOrNull { it.second == number }?.first ?: return null
        return snapshotOrNull()?.account?.waitingNotices.orEmpty().firstOrNull { it === held }
    }

    /** The acts on the notices of changes that waited, where the engine offers them; without them a notice is its lines only. */
    internal fun waitingActs(): WaitingChanges? = try {
        api.vaults as? WaitingChanges
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * What is said under a notice of a change that waited, by the notice's own id ([WaitingNotice.noticeId]): the content
     * it was asked in, and what is said. The engine hands a new object for the same id when an undo changed the vault
     * before it was refused, so the line stays under the notice that stands with that id. Let go as [moveStoredSaid] is:
     * when no notice stands with that id, at Close, at a new undo of it, at the model's lock, and on a read once that
     * content is no longer handed (a sign-out among them).
     */
    private val waitingNoticeSaid = HashMap<String, Pair<GuardedContent, Said>>()

    /** What is said under [notice] for an undo refused for its id; null where nothing is, or where [notice] no longer stands. */
    internal fun waitingNoticeSaid(notice: WaitingNotice): Said? {
        val id = notice.noticeId
        val held = waitingNoticeSaid[id] ?: return null
        val standing = waitingNoticeFor(id)
        if (held.first !== listedContent() || standing == null) {
            waitingNoticeSaid.remove(id)
            return null
        }
        return if (standing === notice) held.second else null
    }

    /** An undo of a notice of a change that waited that runs: the content it was asked in and the notice it was asked for. */
    private class WaitingUndoRun(val content: GuardedContent, val number: Long, val notice: WaitingNotice)

    /** The undo asked last, while it runs; null once it ended. One runs at a time, for every notice. */
    private var waitingUndoRun: WaitingUndoRun? = null

    /**
     * Whether an undo of a notice of a change that waited or a copy of a stored move runs now: while one does, no other
     * undo and no other copy is taken, and the rows draw their presses off by this same condition.
     */
    internal val noticeActRuns: Boolean get() = waitingUndoRun != null || moveStoredCopy != null

    /**
     * Whether the presses of the notices above the vault's list can act now: those notices are on show with a content
     * handed ([aboveNoticesOnShow]), the gate every act of theirs takes. The rows draw the presses off otherwise.
     */
    internal val aboveNoticesAct: Boolean get() = aboveNoticesOnShow() != null

    /**
     * Undo, above the vault's list, what a notice of a change that waited offers to undo where it is one act on a vault, as
     * Android undoes it: a deleted vault restored ([SharedVaultsApi.restoreVault]) or an ownership offer cancelled
     * ([SharedVaultsApi.cancelOffer]), on the row of the notice's vault that stands in the snapshot at this call, found by
     * the vault's id. Only for the notice of the number [number] ([waitingNoticeNumber]) as it stands now, while it still
     * offers that undo, the notices above the list are on show ([aboveNoticesOnShow]), nothing is busy, the engine offers
     * the acts on these notices ([waitingActs]), and no other such undo and no copy of a stored move runs. Where the
     * notice's vault is no longer on this device, nothing is sent: that is said under the notice, and null is answered. A
     * refusal is said under the notice that stands with the same id when the answer arrives ([waitingNoticeSaid]), also
     * where the undo itself renewed it, and only while the content it was asked in is still handed; a late answer says
     * nothing. The engine takes the notice away or changes it after an undo; nothing is dismissed here. The addition back
     * of a member acts at the tap too, by its own rules ([undoShareAgainAnswering]).
     */
    internal fun undoWaitingNoticeAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (waitingNoticeAt(number)?.undo == WaitingUndo.ADD_MEMBER) return undoShareAgainAnswering(number, after)
        if (noticeActRuns) return null
        val shown = aboveNoticesOnShow() ?: return null
        if (appBusy()) return null
        if (waitingActs() == null) return null
        val notice = waitingNoticeAt(number) ?: return null
        val undo = notice.undo
        if (undo != WaitingUndo.RESTORE_VAULT && undo != WaitingUndo.CANCEL_OFFER) return null
        val s = snapshotOrNull() ?: return null
        waitingUndoAskNow = null
        waitingNoticeSaid.remove(notice.noticeId)
        val row = s.account?.vaults?.firstOrNull { it.vaultId == notice.vaultId }
        if (row == null) {
            waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(s), null, Words.ph(IphonePlaceholder.WAITING_UNDO_VAULT_GONE))
            return null
        }
        val asked = WaitingUndoRun(shown, number, notice)
        waitingUndoRun = asked
        val job = try {
            runSaying({ if (undo == WaitingUndo.RESTORE_VAULT) vaults.restoreVault(row) else vaults.cancelOffer(row) }, { null }) { r ->
                if (waitingUndoHolds(asked)) {
                    if (!r.done) snapshotOrNull()?.let { now -> waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(now), r, wordsFor(r) ?: Words.ofResult()) }
                    after(r)
                }
            }
        } catch (t: Throwable) {
            if (waitingUndoRun === asked) waitingUndoRun = null
            throw t
        }
        job.invokeOnCompletion { if (waitingUndoRun === asked) waitingUndoRun = null }
        return job
    }

    /**
     * Whether the content [asked] was asked in is still handed and a notice still stands with the id of the one it was
     * asked for: that very notice, or the one the undo renewed.
     */
    private fun waitingUndoHolds(asked: WaitingUndoRun): Boolean =
        !closed && listedContent() === asked.content && waitingNoticeFor(asked.notice.noticeId) != null

    /**
     * The question an undo on a member asks first, as Android asks it: by the notice's own id, never its place or its
     * number alone, with the undo it offered, the member, the vault and (for a role) the role back it named, the content
     * it was asked in, and the model's clock when it opened (lowered where the clock went back since).
     */
    private class WaitingUndoAsk(
        val noticeId: String,
        val undo: WaitingUndo,
        val memberId: String?,
        val vaultId: String,
        val roleBack: RoleInVault?,
        val content: GuardedContent,
        var shownAtMs: Long,
    )

    /**
     * The press of an undo on a member may open its question now: only while the vault's own page stands with nothing
     * over it, as Android draws these undos on its vault list alone ([vaultPageDrawn]). The rows draw the press enabled
     * from this answer.
     */
    internal fun waitingMemberUndoOpens(): Boolean = vaultPageDrawn() != null

    /**
     * The one question of an undo on a member that stands, for every notice; null while none does. It goes at its Cancel,
     * at its notice's Close, when a run of a notice's undo starts, in [followWaitingUndoAsk], and whenever the model
     * itself takes the bare vault list out of view or locks ([letGoHeldAsk]).
     */
    private var waitingUndoAskNow: WaitingUndoAsk? = null

    /**
     * Whether [notice] offers an undo that asks first, as Android's: the member's removal or the change of their role back
     * to a role a member can be given, with the member named.
     */
    private fun memberUndoOffered(notice: WaitingNotice): Boolean = notice.memberId != null && when (notice.undo) {
        WaitingUndo.REMOVE_MEMBER -> true
        WaitingUndo.CHANGE_ROLE_BACK -> notice.roleBack == RoleInVault.WRITER || notice.roleBack == RoleInVault.READER
        else -> false
    }

    /**
     * The undo press of a notice whose undo asks first: the engine is asked nothing. Only for the notice of the number
     * [number] as it stands now, while the bare vault list is drawn ([vaultPageDrawn]), nothing is busy, the engine offers the acts
     * on these notices and no undo of a notice or copy of a stored move runs, its question opens in place of any other
     * such question, and its hold starts anew. The undo is asked only at its yes ([confirmWaitingUndoAnswering]).
     */
    internal fun askWaitingUndo(number: Long) {
        if (noticeActRuns) return
        val shown = vaultPageDrawn()?.first ?: return
        if (appBusy()) return
        if (waitingActs() == null) return
        val notice = waitingNoticeAt(number) ?: return
        val undo = notice.undo ?: return
        if (!memberUndoOffered(notice)) return
        waitingUndoAskNow = WaitingUndoAsk(notice.noticeId, undo, notice.memberId, notice.vaultId, notice.roleBack, shown, signOutHoldNow())
    }

    /**
     * Whether the question [ask] may stand: the model is not closed, the bare vault list is drawn in the content it was
     * asked in, and a notice stands with its id that still offers the same undo on the same member and vault (and for a
     * role, the same role back).
     */
    private fun waitingUndoAskStands(ask: WaitingUndoAsk): Boolean {
        if (closed) return false
        val shown = vaultPageDrawn()?.first ?: return false
        if (ask.content !== shown) return false
        val standing = waitingNoticeFor(ask.noticeId) ?: return false
        return standing.undo == ask.undo && memberUndoOffered(standing) &&
            standing.memberId == ask.memberId && standing.vaultId == ask.vaultId && standing.roleBack == ask.roleBack
    }

    /**
     * Whether the question of an undo on a member stands for [notice], the very notice that stands with its id now, while
     * no undo of a notice or copy of a stored move runs. A question that may no longer stand goes here.
     */
    internal fun waitingUndoAsked(notice: WaitingNotice): Boolean {
        val ask = waitingUndoAskNow ?: return false
        if (noticeActRuns || !waitingUndoAskStands(ask)) {
            waitingUndoAskNow = null
            return false
        }
        return ask.noticeId == notice.noticeId && waitingNoticeFor(ask.noticeId) === notice
    }

    /** Each snapshot: the question goes once its notice is closed, no longer stands with that id and that undo, or its content went. */
    private fun followWaitingUndoAsk() {
        val ask = waitingUndoAskNow ?: return
        if (!waitingUndoAskStands(ask)) waitingUndoAskNow = null
    }

    /** The question [ask] has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], as [memberRemoveAskHoldOver] counts it. */
    private fun waitingUndoAskHoldOver(ask: WaitingUndoAsk): Boolean {
        val t = signOutHoldNow()
        if (t < ask.shownAtMs) {
            ask.shownAtMs = t
            return false
        }
        return t - ask.shownAtMs >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /** The question's Cancel: the question of the notice of the number [number] closes, and nothing is asked. */
    internal fun cancelWaitingUndo(number: Long) {
        val ask = waitingUndoAskNow ?: return
        val notice = waitingNoticeAt(number) ?: return
        if (notice.noticeId == ask.noticeId) waitingUndoAskNow = null
    }

    /** The answer of an undo on a member that the members list of the notice's vault does not hold: nothing was sent. */
    private object MemberNotListed : IntentResult {
        override val done: Boolean get() = false
        override val trouble: Trouble? get() = null
        override val sentence: CopyKey? get() = null
    }

    /**
     * The question's yes: inside the hold it does nothing and leaves the question open. After the hold the question
     * closes, and the undo runs as Android runs it, in one run under [waitingUndoRun]: on the row of the notice's vault
     * that stands now, found by the vault's id (gone: said under the notice, nothing sent); the vault's members list is
     * opened where the engine holds none for that vault ([undoOnMember]), and the member it lists with the account id the
     * notice names is removed ([SharedVaultsApi.removeMember]) or given the role the notice names back
     * ([SharedVaultsApi.changeRole]), that very row object. Only for the notice of the number [number] as it stands now,
     * while the question stands for that notice ([waitingUndoAskStands]), nothing is busy, the engine offers the acts on
     * these notices and no other undo and no copy of a stored move runs. A member not listed and an answer not done are
     * said under the notice that stands with the same id, while the content it was asked in is still handed. Null is
     * answered wherever nothing is launched.
     */
    internal fun confirmWaitingUndoAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val ask = waitingUndoAskNow ?: return null
        val notice = waitingNoticeAt(number) ?: return null
        if (ask.noticeId != notice.noticeId) return null
        if (!waitingUndoAskStands(ask)) {
            waitingUndoAskNow = null
            return null
        }
        if (!waitingUndoAskHoldOver(ask)) return null
        if (noticeActRuns) return null
        val shown = vaultPageDrawn()?.first ?: return null
        if (appBusy()) return null
        if (waitingActs() == null) return null
        val memberId = notice.memberId ?: return null
        val back = when (notice.undo) {
            WaitingUndo.REMOVE_MEMBER -> null
            WaitingUndo.CHANGE_ROLE_BACK -> when (notice.roleBack) {
                RoleInVault.WRITER -> MemberRole.WRITER
                RoleInVault.READER -> MemberRole.READER
                else -> return null
            }
            else -> return null
        }
        val s = snapshotOrNull() ?: return null
        waitingUndoAskNow = null
        waitingNoticeSaid.remove(notice.noticeId)
        val row = s.account?.vaults?.firstOrNull { it.vaultId == notice.vaultId }
        if (row == null) {
            waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(s), null, Words.ph(IphonePlaceholder.WAITING_UNDO_VAULT_GONE))
            return null
        }
        val asked = WaitingUndoRun(shown, number, notice)
        waitingUndoRun = asked
        val job = try {
            runSaying<IntentResult>({ undoOnMember(row, memberId, back) }, { null }) { r ->
                if (waitingUndoHolds(asked)) {
                    val now = snapshotOrNull()
                    if (r === MemberNotListed) {
                        now?.let { waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(it), null, Words.ph(IphonePlaceholder.WAITING_UNDO_MEMBER_NOT_LISTED)) }
                    } else if (r is VaultActionResult) {
                        if (!r.done) now?.let { waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(it), r, wordsFor(r) ?: Words.ofResult()) }
                        after(r)
                    }
                }
            }
        } catch (t: Throwable) {
            if (waitingUndoRun === asked) waitingUndoRun = null
            throw t
        }
        job.invokeOnCompletion { if (waitingUndoRun === asked) waitingUndoRun = null }
        return job
    }

    /**
     * The undo on a member as Android's: the members list of [row]'s vault is opened where the engine holds none for that
     * vault (an answer not done ends it here); the member it lists with the account id [memberId] is removed, or given
     * the role [back] where one is named; none listed: [MemberNotListed], nothing sent. At the end, whatever the answer,
     * a list this run opened is closed again, unless the Sharing page is on show then: a list that stood before, or that
     * the Sharing page shows now, is never closed here.
     */
    private suspend fun AppApi.undoOnMember(row: SharedVaultRow, memberId: String, back: MemberRole?): IntentResult {
        val opened = snapshot.account?.members?.let { it.vault.vaultId } != row.vaultId
        if (opened) {
            val o = vaults.openMembers(row)
            if (!o.done) return o
        }
        try {
            val screen = snapshot.account?.members?.takeIf { it.vault.vaultId == row.vaultId }
            val member = screen?.members?.firstOrNull { it.userId == memberId } ?: return MemberNotListed
            return if (back == null) vaults.removeMember(member) else vaults.changeRole(member, back)
        } finally {
            if (opened && !sharingOnShow() && snapshot.account?.members != null) vaults.closeMembers()
        }
    }

    /** The answer of the addition back where the open contacts hold no contact with the notice's account id: nothing was sent. */
    private object ContactNotHere : IntentResult {
        override val done: Boolean get() = false
        override val trouble: Trouble? get() = null
        override val sentence: CopyKey? get() = null
    }

    /**
     * What a run of the addition back leaves for its end: whether it opened the members list itself, the warning the
     * engine raised in it where the contact's codes were never compared, and whether its end was taken.
     */
    private class ShareAgainRun(val vaultId: String, val memberId: String) {
        var membersOpened = false
        var warning: UncomparedShareWarning? = null
        var settled = false
    }

    /**
     * The addition back of a notice of a change that waited, as Android's: it acts at the tap, with no question, in one
     * run under [waitingUndoRun] ([shareAgain]), only for the notice of the number [number] as it stands now, while it
     * offers that undo and names a member, the bare vault list is drawn ([vaultPageDrawn]), nothing is busy, the engine
     * offers the acts on these notices and no other undo and no copy of a stored move runs. A vault gone is said under the
     * notice, and nothing is sent. Where the engine raised its warning before a share with a person whose codes were
     * never compared, the run's end puts the Sharing page in front ([openSharing]) with the members list kept open, so
     * that the warning is seen there with its two presses; where the page cannot be put in front then, the warning is
     * cancelled and what the run opened is closed ([letGoShareAgainWarning]), and that answer is said under the notice.
     * A contact not here and every other answer not done are said under the notice that stands with the same id, while
     * it names the same member and vault and the content it was asked in is still handed. Null is answered wherever
     * nothing is launched.
     */
    private fun undoShareAgainAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (noticeActRuns) return null
        val shown = vaultPageDrawn()?.first ?: return null
        if (appBusy()) return null
        if (waitingActs() == null) return null
        val notice = waitingNoticeAt(number) ?: return null
        if (notice.undo != WaitingUndo.ADD_MEMBER) return null
        val memberId = notice.memberId ?: return null
        val s = snapshotOrNull() ?: return null
        waitingUndoAskNow = null
        waitingNoticeSaid.remove(notice.noticeId)
        val row = s.account?.vaults?.firstOrNull { it.vaultId == notice.vaultId }
        if (row == null) {
            waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(s), null, Words.ph(IphonePlaceholder.WAITING_UNDO_VAULT_GONE))
            return null
        }
        val asked = WaitingUndoRun(shown, number, notice)
        val run = ShareAgainRun(row.vaultId, memberId)
        // A new run opens its own members list: whatever an earlier run left is no longer claimed.
        sharingKeepsMembers = false
        waitingUndoRun = asked
        val job = try {
            runSaying<IntentResult>({ shareAgain(row, memberId, run) }, { null }) { r ->
                val holds = waitingUndoHolds(asked)
                val inFront = run.warning != null && holds && shareAgainWarningInFront(run)
                if (run.warning != null && !inFront) letGoShareAgainWarning(run)
                if (inFront && contactsStand()) sharingKeepsMembers = true
                run.settled = true
                if (holds) {
                    val standing = waitingNoticeFor(notice.noticeId)
                    val same = standing != null && standing.memberId == memberId && standing.vaultId == notice.vaultId
                    if (same && !inFront && !r.done) snapshotOrNull()?.let { now ->
                        val words = when {
                            r === MemberNotListed -> Words.ph(IphonePlaceholder.WAITING_UNDO_MEMBER_NOT_LISTED)
                            r === ContactNotHere -> Words.ph(IphonePlaceholder.WAITING_UNDO_CONTACT_NOT_HERE)
                            else -> wordsFor(r) ?: Words.ofResult()
                        }
                        val result = if (r === MemberNotListed || r === ContactNotHere) null else r
                        waitingNoticeSaid[notice.noticeId] = shown to Said(placeOf(now), result, words)
                    }
                    if (r is VaultActionResult) after(r)
                }
            }
        } catch (t: Throwable) {
            if (waitingUndoRun === asked) waitingUndoRun = null
            throw t
        }
        job.invokeOnCompletion {
            if (waitingUndoRun === asked) waitingUndoRun = null
            // An end never taken (the run threw): a warning it raised does not stand unseen.
            if (!run.settled) {
                run.settled = true
                if (run.warning != null) letGoShareAgainWarning(run)
            }
        }
        return job
    }

    /**
     * The addition back as Android's: the members list of [row]'s vault is opened where the engine holds none for that
     * vault, and only then the contacts where they are closed, so that contacts never stand without a members list and
     * the vault's list pages stay drawn; the contact with the account id [memberId] is given the vault as a reader
     * ([SharedVaultsApi.addMember]); none there: [ContactNotHere], nothing sent. Whatever the answer, the contacts this
     * run opened are closed first, then the members list it opened, unless the engine raised its warning: that list is
     * then left to the run's end, where it is closed or, over contacts that stood before the run, kept open for that one
     * visit of the Sharing page.
     */
    private suspend fun AppApi.shareAgain(row: SharedVaultRow, memberId: String, run: ShareAgainRun): IntentResult {
        val opened = snapshot.account?.members?.let { it.vault.vaultId } != row.vaultId
        if (opened) {
            run.membersOpened = true
            val o = vaults.openMembers(row)
            if (!o.done) return o
        }
        var contactsOpened = false
        try {
            val screen = snapshot.account?.members?.takeIf { it.vault.vaultId == row.vaultId } ?: return MemberNotListed
            if (snapshot.account?.contacts == null) {
                contactsOpened = true
                val c = contacts.openContacts()
                if (!c.done) return c
            }
            val contact = snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == memberId } ?: return ContactNotHere
            val r = vaults.addMember(screen, contact, MemberRole.READER)
            if (r == VaultActionResult.NEEDS_UNCOMPARED_WARNING) run.warning = snapshot.account?.shareWarning
            return r
        } finally {
            if (contactsOpened && snapshot.account?.contacts != null) contacts.closeContacts()
            // Contacts that stood before the run keep a members list in front of them: closing it would hide the list pages.
            if (opened && run.warning == null && snapshot.account?.members != null && snapshot.account?.contacts == null) vaults.closeMembers()
        }
    }

    /** The warning that stands now names the vault and the person of [run]: that very object, or null. */
    private fun shareAgainWarning(run: ShareAgainRun): UncomparedShareWarning? =
        shareWarningNow()?.takeIf { it.vaultId == run.vaultId && it.userId == run.memberId }

    /**
     * The end of an addition back that raised the engine's warning: the Sharing page is put in front ([openSharing]) only
     * while the app is in the foreground, the warning still stands and the bare vault list is drawn with nothing over it
     * ([vaultPageDrawn]); whether the page stands now.
     */
    private fun shareAgainWarningInFront(run: ShareAgainRun): Boolean {
        if (away) return false
        shareAgainWarning(run) ?: return false
        vaultPageDrawn() ?: return false
        openSharing()
        return sharingOnShow()
    }

    /**
     * The warning [run] raised cannot be seen: the engine drops it ([SharedVaultsApi.cancelUncomparedShare]) with the
     * object that stands, and the members list the run opened is closed, so that nothing of the run stands unseen.
     */
    private fun letGoShareAgainWarning(run: ShareAgainRun) {
        // Only the very warning the run raised: one raised since by a press of the person is theirs.
        run.warning?.let { raised -> if (shareWarningNow() === raised) contained { api.vaults.cancelUncomparedShare(raised) } }
        if (!run.membersOpened) return
        val open = try {
            val a = api.snapshot.account
            a?.members?.vault?.vaultId == run.vaultId && a.contacts == null
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            false
        }
        if (open) contained { api.vaults.closeMembers() }
    }

    /**
     * Close the notice of a change that waited of the number [number] ([WaitingChanges.dismissWaitingNotice]), the object
     * that stands now, only while the notices above the list are on show ([aboveNoticesOnShow]); otherwise nothing.
     */
    internal fun dismissWaitingNoticeNumbered(number: Long) {
        if (noticeActRuns) return
        if (aboveNoticesOnShow() == null) return
        val notice = waitingNoticeAt(number) ?: return
        if (waitingActs() == null) return
        waitingNoticeSaid.remove(notice.noticeId)
        if (waitingUndoAskNow?.noticeId == notice.noticeId) waitingUndoAskNow = null
        act { (vaults as? WaitingChanges)?.dismissWaitingNotice(notice) }
    }

    /** The notice of the number [number] while that very object stands in the snapshot now; null otherwise. */
    private fun moveStoredAt(number: Long): MoveStoredNotice? {
        val held = moveStoredNumbers.firstOrNull { it.second == number }?.first ?: return null
        return snapshotOrNull()?.account?.movesStoredOutside.orEmpty().firstOrNull { it === held }
    }

    /** The note of the number [number] while that very object stands in the snapshot now; null otherwise. */
    private fun moveNoteAt(number: Long): MoveNote? {
        val held = moveNoteNumbers.firstOrNull { it.second == number }?.first ?: return null
        return snapshotOrNull()?.account?.moveNotes.orEmpty().firstOrNull { it === held }
    }

    /**
     * The refusal of a copy said under a notice, by the notice's old vault ([MoveStoredNotice.oldVaultId]): the content it
     * was asked in, and what is said. A copy that copied some items before it was refused renews the notice, so the line
     * stays under the notice that stands for that old vault. Let go when no notice stands for that old vault any more
     * ([moveStoredNumber]), at Close, at a new Copy of it, at the model's lock ([lockNow]), and whenever it is read once
     * that content is no longer handed (a sign-out among them, [moveStoredSaid]).
     */
    private val moveStoredSaid = HashMap<String, Pair<GuardedContent, Said>>()

    /** What is said under [notice] for a copy refused for its old vault; null where nothing is, or where [notice] no longer stands. */
    internal fun moveStoredSaid(notice: MoveStoredNotice): Said? {
        val vaultId = notice.oldVaultId
        val held = moveStoredSaid[vaultId] ?: return null
        val standing = moveStoredFor(vaultId)
        if (held.first !== listedContent() || standing == null) {
            moveStoredSaid.remove(vaultId)
            return null
        }
        return if (standing === notice) held.second else null
    }

    /**
     * Close the notice of the number [number] ([SharedVaultsApi.dismissMoveStored]), the object that stands now, only while
     * the notices above the list are on show ([aboveNoticesOnShow]); otherwise nothing.
     */
    internal fun dismissMoveStoredNumbered(number: Long) {
        if (aboveNoticesOnShow() == null) return
        val notice = moveStoredAt(number) ?: return
        moveStoredSaid.remove(notice.oldVaultId)
        act { vaults.dismissMoveStored(notice) }
    }

    /** Close the move's note of the number [number] ([dismissMoveNote]), as [dismissMoveStoredNumbered] closes a notice. */
    internal fun dismissMoveNoteNumbered(number: Long) {
        if (aboveNoticesOnShow() == null) return
        val note = moveNoteAt(number) ?: return
        dismissMoveNote(note)
    }

    /**
     * Restore, on the Sharing page, the deleted shared vault [vaultId] during its grace ([SharedVaultsApi.restoreVault]),
     * as [vaultEndAnswering] asks it, only while that vault's row offers it ([IphoneSharingRows.restoreOffered]).
     */
    internal fun restoreVaultAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? =
        vaultEndAnswering(vaultId, IphoneSharingRows::restoreOffered, after) { vaults.restoreVault(it) }

    /**
     * Delete, on the Sharing page, the shared vault [vaultId] this account owns ([SharedVaultsApi.deleteVault]), as
     * [vaultEndAnswering] asks it, only while that vault's row offers it ([IphoneSharingRows.deleteOffered]).
     */
    internal fun deleteVaultAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? =
        vaultEndAnswering(vaultId, IphoneSharingRows::deleteOffered, after) { vaults.deleteVault(it) }

    /**
     * Leave, on the Sharing page, the shared vault [vaultId] ([SharedVaultsApi.leaveVault]), as [vaultEndAnswering] asks
     * it, only while that vault's row offers it ([IphoneSharingRows.leaveOffered]). Only the yes of the question before
     * leaving asks it ([confirmLeaveVaultAnswering]): the press opens that question first ([leaveVault]).
     */
    private fun leaveVaultAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? =
        vaultEndAnswering(vaultId, IphoneSharingRows::leaveOffered, after) { vaults.leaveVault(it) }

    /**
     * Become the owner, on the Sharing page, of the shared vault [vaultId] ([SharedVaultsApi.acceptOwnership]), as
     * [vaultEndAnswering] asks it, only while that vault's row offers it ([IphoneSharingRows.becomeOwnerOffered]) and its
     * offer ends at [expiresAtMs]: an offer taken back and made anew is another offer, and its earlier press asks nothing.
     */
    internal fun acceptOwnershipAnswering(vaultId: String, expiresAtMs: Long, after: (VaultActionResult) -> Unit): Job? =
        vaultEndAnswering(vaultId, { IphoneSharingRows.becomeOwnerOffered(it) && it.offer?.expiresAtMs == expiresAtMs }, after) {
            vaults.acceptOwnership(it)
        }

    /**
     * Cancel, on the Sharing page, the ownership offer this account made for the shared vault [vaultId]
     * ([SharedVaultsApi.cancelOffer]), as [acceptOwnershipAnswering] accepts one, only while that vault's row offers it
     * ([IphoneSharingRows.cancelOfferOffered]) and its offer ends at [expiresAtMs].
     */
    internal fun cancelOfferAnswering(vaultId: String, expiresAtMs: Long, after: (VaultActionResult) -> Unit): Job? =
        vaultEndAnswering(vaultId, { IphoneSharingRows.cancelOfferOffered(it) && it.offer?.expiresAtMs == expiresAtMs }, after) {
            vaults.cancelOffer(it)
        }

    /**
     * The vault whose question before a copy of its items stands on the Sharing page ([saveItemsElsewhereAnswering]),
     * one at a time; null while none stands.
     */
    private var saveElsewhereAskFor: String? = null

    /** The row that stands in the snapshot now for [vaultId]; null where none does or the snapshot cannot be read. */
    private fun sharingRowNow(vaultId: String): SharedVaultRow? = try {
        api.snapshot.account?.vaults.orEmpty().firstOrNull { it.vaultId == vaultId }
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * The vault whose question before a copy stands, while it may: the Sharing page stands with no other page over it and
     * the row that stands for that vault still offers the copy. Otherwise the question closes here, and null is answered.
     */
    internal fun saveElsewhereAsked(): String? {
        val vaultId = saveElsewhereAskFor ?: return null
        val covered = pageOverSharing()
        if (!covered && sharingOnShow() && sharingRowNow(vaultId)?.canSaveElsewhere == true) return vaultId
        saveElsewhereAskFor = null
        return null
    }

    /**
     * Copy, on the Sharing page, the items of the shared vault [vaultId] into the personal vault
     * ([SharedVaultsApi.saveItemsElsewhere], with no destination, as Android asks it): with the row that stands in the
     * snapshot now for that vault, that very object, once, by the road of every account's action ([sharingRun]). Only
     * where the page stands alone and nothing is busy ([sharingAlone]), no ask of the page runs, such a row stands and it
     * offers the copy. Where Android asks first about that row ([IphoneSharingRows.warnBeforeSaving]), the engine is asked
     * nothing: the question opens for that vault, in place of any other one. Null is answered wherever nothing is launched.
     */
    internal fun saveItemsElsewhereAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val row = sharingRowNow(vaultId) ?: return null
        if (!row.canSaveElsewhere) return null
        if (IphoneSharingRows.warnBeforeSaving(row)) {
            saveElsewhereAskFor = vaultId
            removeAskFor = null
            removeAskShownAtMs = null
            letGoLeaveAsk()
            letGoRoleAsk()
            return null
        }
        return sharingRun(shown, false, { vaults.saveItemsElsewhere(row, null) }, after)
    }

    /**
     * The question's yes: the copy of [vaultId]'s items is asked as [saveItemsElsewhereAnswering] asks it, with the row
     * that stands now, only while the question stands open for that vault ([saveElsewhereAsked]), and the question closes
     * as the ask is launched, so a second tap of the same yes asks nothing. Null is answered wherever nothing is launched.
     */
    internal fun confirmSaveItemsElsewhereAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (saveElsewhereAsked() != vaultId) return null
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val row = sharingRowNow(vaultId) ?: return null
        if (!row.canSaveElsewhere) return null
        saveElsewhereAskFor = null
        return sharingRun(shown, false, { vaults.saveItemsElsewhere(row, null) }, after)
    }

    /** The question's cancel: the question before a copy of [vaultId]'s items closes, and nothing is asked. */
    internal fun cancelSaveItemsElsewhere(vaultId: String) {
        if (saveElsewhereAskFor == vaultId) saveElsewhereAskFor = null
    }

    /** The number of each change that waits on a shared vault's row, in the order the model first saw them stand. */
    private val waitingChangeNumbers = ArrayList<Pair<WaitingChange, Long>>()

    /** The last number given to such a change; never given twice in this model's life. */
    private var waitingChangeCounted = 0L

    /** The changes that wait on the rows of the snapshot now; empty where it cannot be read. */
    private fun waitingChangesNow(): List<WaitingChange> = snapshotOrNull()?.account?.vaults.orEmpty().mapNotNull { it.waiting }

    /**
     * The number of [change] for the ids of its presses on the Sharing page, as [waitingNoticeNumber] numbers a notice: by
     * the object itself, from a counter never used twice, let go once the object no longer stands on a row of the
     * snapshot. The engine hands a new object for another change of the same vault, so a press drawn for the earlier one
     * finds no row.
     */
    internal fun waitingChangeNumber(change: WaitingChange): Long {
        val standing = waitingChangesNow()
        waitingChangeNumbers.removeAll { n -> n.first !== change && standing.none { it === n.first } }
        for (c in standing + change) {
            if (waitingChangeNumbers.none { it.first === c }) waitingChangeNumbers += c to ++waitingChangeCounted
        }
        return waitingChangeNumbers.first { it.first === change }.second
    }

    /** The change of the number [number] while that very object stands on its vault's row in the snapshot now. */
    private fun waitingChangeAt(number: Long): WaitingChange? {
        val held = waitingChangeNumbers.firstOrNull { it.second == number }?.first ?: return null
        return sharingRowNow(held.vaultId)?.waiting?.takeIf { it === held }
    }

    /**
     * What the last act on a vault's change that waits said, by the vault's id: the content it was asked in, and what is
     * said. Let go when no row stands for that vault in a snapshot the model is told of, at a new act on that vault's
     * change, at the model's lock, and on a read once that content is no longer handed.
     */
    private val waitingChangeSaid = HashMap<String, Pair<GuardedContent, Said>>()

    /**
     * What an act on a vault's row said where that row went since (a vault deleted or withdrawn out of the list), by the
     * vault's id: the content it was asked in, and what is said. Drawn at the top of the Sharing page while that content
     * is handed; let go at the page's next ask, at the model's lock, and on a read once that content is no longer handed.
     */
    private val saidAbove = LinkedHashMap<String, Pair<GuardedContent, Said>>()

    /** What is said under [vaultId]'s row for the last act on its change that waits or its stopped move; null where nothing is. */
    internal fun waitingChangeSaid(vaultId: String): Said? {
        val held = waitingChangeSaid[vaultId] ?: return null
        if (held.first !== listedContent()) {
            waitingChangeSaid.remove(vaultId)
            return null
        }
        if (sharingRowNow(vaultId) == null) {
            waitingChangeSaid.remove(vaultId)
            saidAbove[vaultId] = held
            return null
        }
        return held.second
    }

    /** A snapshot told to the model: what is said for a vault that no row stands for in it moves to the top of the page. */
    private fun letGoWaitingChangeSaid(s: AppSnapshot) {
        if (waitingChangeSaid.isEmpty()) return
        val standing = s.account?.vaults.orEmpty().map { it.vaultId }.toSet()
        for (vaultId in waitingChangeSaid.keys.filter { it !in standing }) {
            waitingChangeSaid.remove(vaultId)?.let { saidAbove[vaultId] = it }
        }
    }

    /**
     * What the top of the Sharing page says, by vault id in the order it was said: an act's answer whose vault's row is
     * gone, only for the content handed now. A line still kept under a row that no longer stands moves here first.
     */
    internal fun sharingSaidAbove(): List<Pair<String, Said>> {
        for (vaultId in waitingChangeSaid.keys.toList()) {
            if (sharingRowNow(vaultId) == null) waitingChangeSaid.remove(vaultId)?.let { saidAbove[vaultId] = it }
        }
        val shown = listedContent()
        for (vaultId in saidAbove.keys.toList()) {
            if (saidAbove[vaultId]?.first !== shown) saidAbove.remove(vaultId)
        }
        return saidAbove.map { it.key to it.value.second }
    }

    /**
     * Withdraw, on the Sharing page, the change that waits of the number [number] ([WaitingChanges.withdrawWaiting]):
     * Withdraw, or Keep the vault for a deletion, as [waitingChangeAct] asks it, only where the row offers it
     * ([IphoneSharingRows.withdrawOffered]).
     */
    internal fun withdrawWaitingAnswering(number: Long, after: (WaitingResult) -> Unit): Job? =
        waitingChangeAct(number, IphoneSharingRows::withdrawOffered, after) { acts, change -> acts.withdrawWaiting(change) }

    /**
     * Delete it now, on the Sharing page, for the deletion that waits of the number [number]
     * ([WaitingChanges.deleteWaitingNow]), as [waitingChangeAct] asks it, only for a deletion whose row asks for the
     * person's word ([IphoneSharingRows.deleteNowOffered]).
     */
    internal fun deleteWaitingNowAnswering(number: Long, after: (WaitingResult) -> Unit): Job? =
        waitingChangeAct(number, IphoneSharingRows::deleteNowOffered, after) { acts, change -> acts.deleteWaitingNow(change) }

    /**
     * An act on a change that waits: with the very object of the number [number], once, only while that object stands on
     * its vault's row in the snapshot now and [offered] holds for it, the page stands alone and nothing is busy
     * ([sharingAlone]), no ask of the page runs, and the engine offers the acts on such a change ([waitingActs]). It is
     * marked as the page's one ask while it runs, so every other press of the page is off. The result's own sentence
     * (also where it means done), or a trouble's words, is said as [vaultRowAct] says it (under that vault, or at the
     * page's top once its row is gone) while the page still stands as it was asked; STALE says nothing. Null is answered wherever nothing is launched.
     */
    private fun waitingChangeAct(
        number: Long,
        offered: (WaitingChange) -> Boolean,
        after: (WaitingResult) -> Unit,
        act: suspend (WaitingChanges, WaitingChange) -> WaitingResult,
    ): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val acts = waitingActs() ?: return null
        val change = waitingChangeAt(number) ?: return null
        if (!offered(change)) return null
        return vaultRowAct(shown, change.vaultId, { act(acts, change) }, ::waitingResultWords, after)
    }

    /**
     * An act of a vault's row on the Sharing page, marked as the page's one ask while it runs. What [words] makes of the
     * answer is said, while the page still stands as it was asked: under that vault's row ([waitingChangeSaid]) while
     * the row stands, else at the top of the page ([sharingSaidAbove]).
     */
    private fun <R : IntentResult> vaultRowAct(
        shown: GuardedContent,
        vaultId: String,
        intent: suspend AppApi.() -> R,
        words: (R) -> Words?,
        after: (R) -> Unit,
    ): Job {
        waitingChangeSaid.remove(vaultId)
        val asked = SharingAsk(shown, false)
        sharingAsk = asked
        val job = try {
            runSaying(intent, { null }) { r ->
                if (sharingAskHolds(asked)) {
                    words(r)?.let { w ->
                        snapshotOrNull()?.let { now ->
                            val said = shown to Said(placeOf(now), r, w, retryAfterSeconds = api.retryAfterSeconds())
                            if (sharingRowNow(vaultId) == null) saidAbove[vaultId] = said else waitingChangeSaid[vaultId] = said
                        }
                    }
                    after(r)
                }
            }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
        job.invokeOnCompletion { if (sharingAsk === asked) sharingAsk = null }
        return job
    }

    /**
     * Close a move stopped on a frozen old vault, on the Sharing page ([WaitingChanges.closeFrozenMove]; nothing is sent):
     * once, with the row that stands for [vaultId] now, only while that row offers it
     * ([SharedVaultRow.frozenMoveClose]), the page stands alone and nothing is busy ([sharingAlone]), no ask of the page
     * runs, and the engine offers the acts on such a vault ([waitingActs]). As Android says it: nothing for DONE (the line
     * goes) and STALE (drawn again), else the result's words, under the vault. Null is answered wherever nothing is launched.
     */
    internal fun closeFrozenMoveAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val acts = waitingActs() ?: return null
        val row = sharingRowNow(vaultId)?.takeIf { it.frozenMoveClose != null } ?: return null
        return vaultRowAct(shown, vaultId, { acts.closeFrozenMove(row) }, ::frozenMoveCloseWords, after)
    }

    /** What closing a stopped move answered, as Android says it: nothing for DONE and STALE, else the result's words. */
    private fun frozenMoveCloseWords(r: VaultActionResult): Words? = when (r) {
        VaultActionResult.DONE, VaultActionResult.STALE -> null
        else -> r.sentence?.let { Words.key(it) } ?: Words.ofResult()
    }

    /**
     * Confirm on this device, on a vault's row of the Sharing page: the engine makes the sender the row names current here
     * ([ContactsApi.confirmOnThisDevice]) with the contact the row that stands for [vaultId] now holds, once, by the road
     * of the page's asks ([sharingPlainRun]), only while that row names the person [userId] the press was drawn for, the
     * page stands alone with nothing busy ([sharingAlone]) and no ask of the page runs. Null is answered wherever nothing
     * is launched.
     */
    internal fun confirmVaultSenderAnswering(vaultId: String, userId: String, after: (PlainResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val contact = sharingRowNow(vaultId)?.senderToConfirm?.takeIf { it.userId == userId } ?: return null
        return sharingPlainRun(shown, { contacts.confirmOnThisDevice(contact) }, {}, after)
    }

    /** What an act on a change that waits answered, as Android says it: the result's sentence, a trouble's words, nothing for STALE. */
    private fun waitingResultWords(r: WaitingResult): Words? = when {
        r == WaitingResult.STALE -> null
        else -> r.sentence?.let { Words.key(it) } ?: r.trouble?.let { Words.ofResult() }
    }

    /**
     * The press Remove from this device on the Sharing page: the engine is asked nothing. Only where the page stands alone
     * and nothing is busy ([sharingAlone]), no ask of the page runs, a row stands for [vaultId] and it offers the removal,
     * the question before the removal opens for that vault, in place of any question before a copy or before leaving, and its hold starts
     * anew ([removeAskHoldOver]). The copy goes only at the question's yes ([confirmRemoveFromThisDevice]): the copy this
     * device keeps can be the only one left, so one tap never drops it.
     */
    internal fun removeFromThisDevice(vaultId: String) {
        if (sharingAsking()) return
        sharingAlone() ?: return
        val row = sharingRowNow(vaultId) ?: return
        if (!row.canRemoveFromDevice) return
        saveElsewhereAskFor = null
        letGoLeaveAsk()
        letGoRoleAsk()
        removeAskFor = vaultId
        removeAskShownAtMs = signOutHoldNow()
        removeAskLost = maxOf(row.lostWithCopy, 0)
    }

    /** The question before a copy closes when the Sharing page is no longer alone on show or its row changed ([saveElsewhereAsked]). */
    private fun followSaveElsewhereAsk() {
        saveElsewhereAsked()
    }

    /** The vault whose question before a removal from this device stands on the Sharing page, one at a time; null while none stands. */
    private var removeAskFor: String? = null

    /**
     * The model's clock as it read when [removeAskFor]'s question was opened, or when the count it names last rose
     * (lowered where the clock went back since).
     */
    private var removeAskShownAtMs: Long? = null

    /** How many changes the row of [removeAskFor] would lose with its copy, as last read for the question (0 or more). */
    private var removeAskLost = 0

    /**
     * The vault whose question before a removal stands, while it may: the Sharing page stands with no other page over it
     * and the row that stands for that vault still offers the removal. Where that row would now lose more changes than
     * when last read, the question names the higher count and its hold starts again from now. Otherwise the question
     * closes here, and null is answered.
     */
    internal fun removeFromThisDeviceAsked(): String? {
        val vaultId = removeAskFor ?: return null
        val covered = pageOverSharing()
        val row = if (covered || !sharingOnShow()) null else sharingRowNow(vaultId)
        if (row != null && row.canRemoveFromDevice) {
            val lost = maxOf(row.lostWithCopy, 0)
            if (lost > removeAskLost) removeAskShownAtMs = signOutHoldNow()
            removeAskLost = lost
            return vaultId
        }
        removeAskFor = null
        removeAskShownAtMs = null
        return null
    }

    /**
     * The question before a removal has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from its opening,
     * so the second touch of a double tap on the press never says yes. A clock that reads less than the note is not over,
     * and the hold counts again from the lower reading.
     */
    private fun removeAskHoldOver(): Boolean {
        val since = removeAskShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            removeAskShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes: this device's copy of [vaultId] is removed ([SharedVaultsApi.removeFromThisDevice]) with the row
     * that stands in the snapshot now for that vault, that very object, once, as a plain act ([act]: a fault is contained
     * and said as such), and the question closes. Only while the question stands open for that vault
     * ([removeFromThisDeviceAsked]), the page stands alone and nothing is busy ([sharingAlone]), no ask of the page runs,
     * the row still offers the removal and the hold is over ([removeAskHoldOver]); a yes inside the hold does nothing and
     * leaves the question open. The row must also lose no more changes than [lost], the count the question showed when
     * this yes was drawn ([lostNoMore]): where more would be lost now, nothing is done, the question stays open, drawn
     * with the count that stands, and its hold starts again from now.
     */
    internal fun confirmRemoveFromThisDevice(vaultId: String, lost: Int) {
        if (removeFromThisDeviceAsked() != vaultId) return
        if (sharingAsking()) return
        sharingAlone() ?: return
        val row = sharingRowNow(vaultId) ?: return
        if (!row.canRemoveFromDevice) return
        if (!lostNoMore(row.lostWithCopy, lost)) {
            removeAskShownAtMs = signOutHoldNow()
            return
        }
        if (!removeAskHoldOver()) return
        removeAskFor = null
        removeAskShownAtMs = null
        act { vaults.removeFromThisDevice(row) }
    }

    /** The question's cancel: the question before a removal of [vaultId]'s copy closes, and nothing is asked. */
    internal fun cancelRemoveFromThisDevice(vaultId: String) {
        if (removeAskFor != vaultId) return
        removeAskFor = null
        removeAskShownAtMs = null
    }

    /** The vault whose question before leaving it stands on the Sharing page, one at a time; null while none stands. */
    private var leaveAskFor: String? = null

    /** The model's clock as it read when [leaveAskFor]'s question was opened (lowered where the clock went back since). */
    private var leaveAskShownAtMs: Long? = null

    /**
     * The press Leave this vault on the Sharing page: the engine is asked nothing. Only where the page stands alone and
     * nothing is busy ([sharingAlone]), no ask of the page runs, a row stands for [vaultId] and it offers leaving
     * ([IphoneSharingRows.leaveOffered]), the question before leaving opens for that vault, in place of any question
     * before a copy or a removal, and its hold starts anew ([leaveAskHoldOver]). The leave is asked only at the
     * question's yes ([confirmLeaveVaultAnswering]): leaving takes this account out of the vault on the server at once,
     * and only the vault's owner can add it back, so one tap never leaves.
     */
    internal fun leaveVault(vaultId: String) {
        if (sharingAsking()) return
        sharingAlone() ?: return
        val row = sharingRowNow(vaultId) ?: return
        if (!IphoneSharingRows.leaveOffered(row)) return
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoRoleAsk()
        leaveAskFor = vaultId
        leaveAskShownAtMs = signOutHoldNow()
    }

    /**
     * The vault whose question before leaving stands, while it may: the Sharing page stands with no other page over it
     * and the row that stands for that vault still offers leaving. Otherwise the question closes here, and null is
     * answered.
     */
    internal fun leaveVaultAsked(): String? {
        val vaultId = leaveAskFor ?: return null
        val covered = pageOverSharing()
        val row = if (covered || !sharingOnShow()) null else sharingRowNow(vaultId)
        if (row != null && IphoneSharingRows.leaveOffered(row)) return vaultId
        letGoLeaveAsk()
        return null
    }

    /**
     * The question before leaving has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from its opening,
     * as [removeAskHoldOver] counts it, so the second touch of a double tap on the press never says yes. A clock that
     * reads less than the note is not over, and the hold counts again from the lower reading.
     */
    private fun leaveAskHoldOver(): Boolean {
        val since = leaveAskShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            leaveAskShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes: [vaultId] is left as the press left it before the question came ([leaveVaultAnswering], with
     * the row that stands in the snapshot now, once, by the road of every account's action), and the question closes as
     * the leave is handed to the engine, so a second tap of the same yes asks nothing. Only while the question stands
     * open for that vault ([leaveVaultAsked]), the page stands alone and nothing is busy ([sharingAlone]), no ask of the
     * page runs, the row still offers leaving and the hold is over ([leaveAskHoldOver]); a yes inside the hold does
     * nothing and leaves the question open. Null is answered wherever nothing is launched.
     */
    internal fun confirmLeaveVaultAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (leaveVaultAsked() != vaultId) return null
        if (sharingAsking()) return null
        sharingAlone() ?: return null
        val row = sharingRowNow(vaultId) ?: return null
        if (!IphoneSharingRows.leaveOffered(row)) return null
        if (!leaveAskHoldOver()) return null
        letGoLeaveAsk()
        return leaveVaultAnswering(vaultId, after)
    }

    /** The question's cancel: the question before leaving [vaultId] closes, and nothing is asked. */
    internal fun cancelLeaveVault(vaultId: String) {
        if (leaveAskFor == vaultId) letGoLeaveAsk()
    }

    /** The question before leaving closes, whichever vault it stood for, and its hold with it. */
    private fun letGoLeaveAsk() {
        leaveAskFor = null
        leaveAskShownAtMs = null
    }

    /**
     * A removal's yes may act on a row that would lose [standing] changes with its copy: no more than [said], the count
     * its question showed when the yes was drawn. A count of 0 or less is none, on either side.
     */
    private fun lostNoMore(standing: Int, said: Int): Boolean = maxOf(standing, 0) <= maxOf(said, 0)

    /**
     * Another page comes to stand over the Sharing page: the question before a removal closes, whichever vault it stood
     * for, and its hold with it, so that no hold runs out unseen under that page; so does the question before leaving.
     * Nothing else changes.
     */
    private fun closeRemoveAskUnderCover() {
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
    }

    /**
     * Members, on the Sharing page, of the shared vault [vaultId] ([SharedVaultsApi.openMembers]), as [vaultEndAnswering]
     * asks it, only while that vault's row offers the press ([IphoneSharingRows.membersOffered]). No question comes first,
     * as on Android.
     */
    internal fun openMembersAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        sharingKeepsMembers = false
        return vaultEndAnswering(vaultId, IphoneSharingRows::membersOffered, after) { vaults.openMembers(it) }
    }

    /**
     * Close under a vault's members on the Sharing page: the engine's members screen closes ([SharedVaultsApi.closeMembers])
     * as a plain act ([act]), only where one stands and the page stands alone with nothing busy ([sharingAlone]);
     * otherwise nothing is asked. Contacts that are open close in the same act ([ContactsApi.closeContacts]).
     */
    internal fun closeMembersOnSharing() {
        sharingAlone() ?: return
        if (!membersStand()) return
        sharingKeepsMembers = false
        letGoRoleAsk()
        act {
            // The contacts opened under the list close with it, so that they never stand without it.
            if (snapshot.account?.contacts != null) contacts.closeContacts()
            vaults.closeMembers()
        }
    }

    /** Whether the engine's members screen stands in the snapshot now; false where the snapshot cannot be read. */
    private fun membersStand(): Boolean = try {
        api.snapshot.account?.members != null
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        false
    }

    /**
     * Set where an addition back put the Sharing page in front over contacts that stood before it: the members list it left
     * open belongs to that visit alone. Cleared when that list closes by any road, when another members list is opened, and
     * wherever the page itself is let go (a way back, a lock, a new content).
     */
    private var sharingKeepsMembers = false

    /** Drops the kept members list's claim once the engine's members screen no longer stands. */
    private fun followKeptMembers() {
        if (sharingKeepsMembers && !membersStand()) sharingKeepsMembers = false
    }

    private fun contactsStand(): Boolean = try {
        api.snapshot.account?.contacts != null
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        false
    }

    // ---- the Links page ----

    /** Whether the engine's links screen stands in the snapshot now; false where the snapshot cannot be read. */
    private fun linksStand(): Boolean = snapshotOrNull()?.account?.links != null

    /**
     * An ask of the Links page: the content it was asked in. One runs at a time. [remake] is set for an act that may wait
     * for the name ([linksLinkAct]): it reads the act again from what the page shows. [allowed] is what the act's own
     * tap checked of the snapshot beyond the page being free; the act after the name is made only while it still holds.
     */
    private class LinksAsk(
        val content: GuardedContent,
        val remake: (() -> LinkAct)? = null,
        val allowed: (AppSnapshot) -> Boolean = { true },
    )

    /** The Links page's ask made last, while it runs; null once it ended. */
    private var linksAsk: LinksAsk? = null

    /** Whether an ask of the Links page runs for the content handed now; one asked in a content that went holds nothing. */
    private fun linksAsking(): Boolean {
        val running = linksAsk ?: return false
        return running.content === listedContent()
    }

    /**
     * The content of the Links page while the rows draw it for the snapshot now ([IphoneLinksRows.shows]) and neither the
     * engine nor the content is busy; null otherwise.
     */
    private fun linksAlone(): GuardedContent? {
        val s = snapshotOrNull() ?: return null
        if (s.busy || !IphoneLinksRows.shows(placeOf(s), s)) return null
        val shown = listedContent() ?: return null
        val busy = try {
            shown.state.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
        return if (busy) null else shown
    }

    /**
     * Whether the Links page's presses may be pressed: the page stands alone, no ask of it or of the Sharing page runs,
     * and no act of it waits for the name ([linksNameWait]).
     */
    internal fun linksFree(): Boolean = linksClosable() && !linksNameHeld()

    /** Whether Close on the Links page may be pressed: as [linksFree], while an act of the page waits for the name too. */
    internal fun linksClosable(): Boolean = !linksAsking() && !sharingAsking() && linksAlone() != null

    /**
     * The Links page's act that waits for the name, while the question for it stands, and the account it was asked for.
     * It holds the page: from the tap until the question is cancelled or answered, nothing of the page that could change
     * or repeat what is sent may be pressed. The question belongs to the page: once the page is not drawn, the content
     * is another, another account is on show or the snapshot no longer passes what the act's tap checked
     * ([LinksAsk.allowed]), the question closes and nothing is made ([followLinksNameWait]).
     */
    private var linksNameWait: LinksAsk? = null
    private var linksNameWaitAccount: String? = null

    private fun linksNameHeld(): Boolean = linksNameWait != null && nameAskFlow.value != null

    /** Whether the act [wait] that waits for the name still belongs to the Links page drawn for [s]. */
    private fun linksWaitHolds(wait: LinksAsk, s: AppSnapshot?): Boolean {
        if (s == null || s.phase != AppPhase.UNLOCKED || !IphoneLinksRows.shows(placeOf(s), s) || !wait.allowed(s)) return false
        return wait.content === listedContent() && linksNameWaitAccount == s.account?.accountId
    }

    /** On every snapshot: the question for the name of a Links-page act closes once that act no longer belongs to the page drawn. */
    private fun followLinksNameWait(s: AppSnapshot) {
        val wait = linksNameWait ?: return
        if (nameAskFlow.value == null) {
            linksNameWait = null
            linksNameWaitAccount = null
        } else if (!linksWaitHolds(wait, s)) {
            closeAsks()
        }
    }

    /**
     * The Sharing page's press that opens the links: the engine opens its links screen ([LinksApi.openLinks]) once, by the
     * road of the page's asks ([sharingPlainRun]), only while the page stands alone, no ask of it runs and the links do
     * not stand yet. While they stand the rows draw the Links page in the Sharing page's place.
     */
    internal fun openLinksAnswering(after: (PlainResult) -> Unit): Job? {
        val shown = sharingAlone() ?: return null
        if (sharingAsking() || linksStand()) return null
        // A new opening: no number of an earlier one stands in it.
        letGoLinksShareNumbers()
        return sharingPlainRun(shown, { links.openLinks() }, {}, after)
    }

    /**
     * Run an ask of the Links page asked in [shown], marked as its one ask ([linksAsk]): by the road of every account's
     * action ([runSaying]), so that a refusal is said on the page with no new snapshot. The answer is said, and handed to
     * [after], only while the content it was asked in is still the one handed; the mark goes when the work ends.
     */
    private fun <R : IntentResult> linksRun(shown: GuardedContent, intent: suspend AppApi.() -> R, after: (R) -> Unit): Job {
        val asked = LinksAsk(shown)
        linksAsk = asked
        val holds = { linksAsk === asked && asked.content === listedContent() }
        val job = try {
            runSaying(intent, { r -> if (holds()) wordsFor(r) else null }) { r -> if (holds()) after(r) }
        } catch (t: Throwable) {
            if (linksAsk === asked) linksAsk = null
            throw t
        }
        job.invokeOnCompletion { if (linksAsk === asked) linksAsk = null }
        return job
    }

    /**
     * Revoke on the Links page: the engine revokes the open link of id [linkId] that the snapshot lists now
     * ([LinksApi.revokeLink]), once, only while the page's presses may be pressed ([linksFree]); a link no longer listed
     * asks nothing.
     */
    internal fun revokeLinkAnswering(linkId: String, after: (PlainResult) -> Unit): Job? {
        if (!linksFree()) return null
        val shown = linksAlone() ?: return null
        val link = snapshotOrNull()?.account?.links?.links?.firstOrNull { it.linkId == linkId } ?: return null
        return linksRun(shown, { links.revokeLink(link) }, after)
    }

    /**
     * A link someone sent, scanned or pasted on the Links page: the engine opens [payload] as from [source]
     * ([LinksApi.openInvite]), once, only while the page's presses may be pressed; a blank text asks nothing. Only an
     * invite is acted on: on DONE the snapshot's opened link is drawn in front of the page, and any other answer is said
     * in place. The text is handed on and kept nowhere here.
     */
    internal fun openSentLinkAnswering(payload: String, source: PayloadSource, after: (InviteResult) -> Unit): Job? {
        if (payload.isBlank() || !linksFree()) return null
        val shown = linksAlone() ?: return null
        return linksRun(shown, { links.openInvite(payload, source) }, after)
    }

    /**
     * The number of the Links page's opening drawn now, for the ids of the rows that open a link someone sent: it goes up
     * whenever the page stops being drawn, is opened, or shows another account, so that a press or a scan read kept from
     * an earlier drawing finds no row of its id and asks nothing. Never reset in this model's life.
     */
    private var linksOpening = 0L

    /** The account the Links page's opening was counted for; null while none was. */
    private var linksOpeningAccount: String? = null

    internal fun linksOpening(): Long = linksOpening

    /**
     * The numbers given to waiting shares, each by the share as a whole: its vault, its person and its role, for one
     * person can wait for two shares of one vault in two roles. A number binds to one opening of the Links page: they all
     * go whenever the page stops standing ([letGoLinksShareNumbers]), so that a press kept from an earlier opening shares
     * nothing. A number is never given twice in this model's life: the count is never reset.
     */
    private val linksShareNumbers = ArrayList<Pair<Triple<String, String, MemberRole>, Long>>()
    private var linksSharesCounted = 0L

    /**
     * Every number of the waiting shares goes, and with them the choices of a link to make ([letGoLinksChoices]), and the
     * number of the page's opening goes up ([linksOpening]): the opening of the Links page they were given in ended.
     */
    private fun letGoLinksShareNumbers() {
        linksShareNumbers.clear()
        letGoLinksChoices()
        linksOpening++
        linksOpeningAccount = null
    }

    /**
     * On every snapshot: while the Links page is not drawn (the links closed, another screen over them, a lock, a sign-out,
     * no vault open) the numbers of its waiting shares and the choices of a link to make go; the choices go too when the
     * account on show is another than the one they were made for, and the page's opening number goes up then as well.
     */
    private fun followLinksOnShow(s: AppSnapshot) {
        followLinksNameWait(s)
        if (!IphoneLinksRows.shows(placeOf(s), s)) {
            letGoLinksShareNumbers()
            return
        }
        if (linksChoicesAccount != null && linksChoicesAccount != s.account?.accountId) {
            letGoLinksChoices()
        }
        // The first drawing of an opening only notes its account; another account on show is another opening.
        val account = s.account?.accountId
        if (linksOpeningAccount == null) {
            linksOpeningAccount = account
        } else if (linksOpeningAccount != account) {
            linksOpening++
            linksOpeningAccount = account
        }
    }

    // ---- making a link on the Links page ----

    /** The lifetime chosen for a connect link, in minutes; the in-person one until another is chosen. */
    private var linksMinutes: Int = LinkLifetimes.IN_PERSON_MINUTES

    /**
     * The numbers given to the account's vaults on the Links page, for their rows' ids, by vault: never reset in this
     * model's life, let go with the opening they were given in, so that a tick kept from an earlier opening ticks nothing.
     */
    private val linksVaultNumbers = ArrayList<Pair<String, Long>>()
    private var linksVaultsCounted = 0L

    /**
     * The role each ticked vault would give, by its number, where it is not the reader's. Whether a vault is ticked is
     * the page's form's own ([IphoneLinksRows]), under an id that holds the vault's number; a role goes once its vault is
     * drawn unticked, so that a vault ticked again gives the reader's role.
     */
    private val linksRoles = HashMap<Long, MemberRole>()

    /** The account the choices were made for; null while none was. */
    private var linksChoicesAccount: String? = null

    /** The choices of a link to make go: the lifetime is the in-person one again, nothing is ticked, no number stands. */
    private fun letGoLinksChoices() {
        linksMinutes = LinkLifetimes.IN_PERSON_MINUTES
        linksVaultNumbers.clear()
        linksRoles.clear()
        linksChoicesAccount = null
    }

    /** The vaults of the account the snapshot shows now, once each, in its order; empty where it cannot be read. */
    private fun linksVaultsNow(): List<String> {
        val vaults = snapshotOrNull()?.account?.vaults.orEmpty()
        val seen = HashSet<String>()
        return vaults.map { it.vaultId }.filter { seen.add(it) }
    }

    /** The vault of number [number] while it is still among the account's vaults now; null otherwise. */
    private fun linksVaultOf(number: Long): String? {
        val vaultId = linksVaultNumbers.firstOrNull { it.second == number }?.first ?: return null
        return vaultId.takeIf { it in linksVaultsNow() }
    }

    /** The lifetime chosen on the Links page, in minutes. */
    internal fun linksMinutes(): Int = linksMinutes

    /** Choose [minutes] of the lifetimes the page offers ([IphoneLinksRows.lifetimes]), only while the page's presses may be pressed. */
    internal fun chooseLinksMinutes(minutes: Int) {
        if (minutes !in IphoneLinksRows.lifetimes || !linksFree()) return
        linksMinutes = minutes
    }

    /**
     * The model's own number of the vault [vaultId] on the Links page, for its rows' ids: the same while the vault stays
     * among the account's vaults and the page stays open, never the vault's id. Numbers of vaults that left go with their ticks.
     */
    internal fun linksVaultNumber(vaultId: String): Long {
        val account = snapshotOrNull()?.account?.accountId
        if (linksChoicesAccount != account) {
            letGoLinksChoices()
            linksChoicesAccount = account
        }
        val listed = linksVaultsNow().toSet()
        val left = linksVaultNumbers.filter { it.first != vaultId && it.first !in listed }
        for (l in left) linksRoles.remove(l.second)
        linksVaultNumbers.removeAll(left)
        linksVaultNumbers.firstOrNull { it.first == vaultId }?.let { return it.second }
        val n = ++linksVaultsCounted
        linksVaultNumbers += vaultId to n
        return n
    }

    /**
     * The role the vault of number [number] would give while the page's form draws it [ticked]: the reader's unless
     * switched; null where it is not ticked or no longer among the account's vaults, and then its switched role goes.
     */
    internal fun linksVaultRole(number: Long, ticked: Boolean): MemberRole? {
        if (!ticked || linksVaultOf(number) == null) {
            linksRoles.remove(number)
            return null
        }
        return linksRoles[number] ?: MemberRole.READER
    }

    /** Switch the role of the vault of number [number] between reader and writer, only while the page's presses may be pressed. */
    internal fun switchLinksVaultRole(number: Long) {
        if (!linksFree() || linksVaultOf(number) == null) return
        if (linksRoles.remove(number) == null) linksRoles[number] = MemberRole.WRITER
    }

    /**
     * The connect link the page shows now: of the lifetime chosen now, sharing each vault still among the account's
     * vaults whose number [ticked] answers true for, with its role, in the account's order ([LinkAct.makeConnectLink]).
     */
    private fun linksConnectAct(ticked: (Long) -> Boolean): LinkAct {
        val shares = linksVaultsNow().mapNotNull { id ->
            val number = linksVaultNumbers.firstOrNull { it.first == id }?.second ?: return@mapNotNull null
            if (!ticked(number)) null else ShareChoice(id, linksRoles[number] ?: MemberRole.READER)
        }
        return LinkAct.makeConnectLink(shares, linksMinutes)
    }

    /**
     * Make on the Links page: a connect link of what the page shows ([linksConnectAct]), [ticked] reading the form's
     * ticks by the vaults' numbers; by the model's own road ([linksLinkAct]), so that the name is asked first where this
     * phone keeps none, the page held meanwhile. Asked once, only while the page's presses may be pressed; once a link is
     * made every vault takes a new number, so that nothing stays ticked, and the lifetime stays.
     */
    internal fun makeConnectLinkAnswering(ticked: (Long) -> Boolean, after: (IntentResult) -> Unit): Job? {
        if (!linksFree()) return null
        val opening = linksOpening
        return linksLinkAct({ linksConnectAct(ticked) }) { r ->
            // The ticks of this opening go once the link is made; a later opening's are its own.
            if (r.done && linksOpening == opening) {
                linksVaultNumbers.clear()
                linksRoles.clear()
            }
            after(r)
        }
    }

    /**
     * The invitation on the Links page: an invitation of the in-person lifetime, whatever is chosen or ticked
     * ([LinkAct.makeInvitation]), by the model's own road, once, only while the page's presses may be pressed and the
     * links screen allows invitations. Where the name is asked first, the question closes once the links screen on show
     * no longer allows them, and nothing is made.
     */
    internal fun makeInvitationAnswering(after: (IntentResult) -> Unit): Job? {
        val allowed = { s: AppSnapshot -> s.account?.links?.invitationsAllowed == true }
        if (!linksFree() || snapshotOrNull()?.let(allowed) != true) return null
        return linksLinkAct({ LinkAct.makeInvitation(LinkLifetimes.IN_PERSON_MINUTES) }, allowed, after)
    }

    /**
     * The act [act] reads by the model's own road ([startLinkAct]), marked as the Links page's one ask while the engine
     * works on it. Where the name is asked first, the question holds the page ([linksNameWait]); the answer runs the act
     * read again from the page through here, under the same mark ([giveOwnName]), only while [allowed] still holds.
     */
    private fun linksLinkAct(act: () -> LinkAct, allowed: (AppSnapshot) -> Boolean = { true }, after: (IntentResult) -> Unit): Job? {
        val shown = linksAlone() ?: return null
        val asked = LinksAsk(shown, act, allowed)
        linksAsk = asked
        val clear = { if (linksAsk === asked) linksAsk = null }
        val job = try {
            startLinkAct(act(), after)
        } catch (t: Throwable) {
            clear()
            throw t
        }
        if (job == null) clear() else job.invokeOnCompletion { clear() }
        return job
    }

    /** What tells waiting share [share] from every other: its vault, its person and its role. */
    private fun linksShareKey(share: PendingShareRow): Triple<String, String, MemberRole> = Triple(share.vaultId, share.userId, share.role)

    /**
     * The model's own number of the waiting share [share], for its rows' ids: the same for the same vault, person and
     * role while that share stays listed, never a person's or a vault's id. Numbers of shares no longer listed are let go.
     */
    internal fun linksShareNumber(share: PendingShareRow): Long {
        val key = linksShareKey(share)
        val listed = snapshotOrNull()?.account?.links?.waitingShares.orEmpty().map { linksShareKey(it) }.toSet()
        linksShareNumbers.removeAll { it.first != key && it.first !in listed }
        linksShareNumbers.firstOrNull { it.first == key }?.let { return it.second }
        val n = ++linksSharesCounted
        linksShareNumbers += key to n
        return n
    }

    /**
     * Share now on the Links page: the engine shares the waiting share of number [number] as the snapshot lists it now
     * ([LinksApi.releaseShare]), once, only while the page's presses may be pressed; a share no longer listed asks
     * nothing. Where the answer raises the engine's warning before a share, the links close and the Sharing page, which
     * draws that warning, stands, so that the warning is never left unseen.
     */
    internal fun releaseShareAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (!linksFree()) return null
        val shown = linksAlone() ?: return null
        val key = linksShareNumbers.firstOrNull { it.second == number }?.first ?: return null
        val share = snapshotOrNull()?.account?.links?.waitingShares?.firstOrNull { linksShareKey(it) == key } ?: return null
        return linksRun(shown, { links.releaseShare(share) }) { r ->
            if (snapshotOrNull()?.account?.shareWarning != null && linksStand()) {
                letGoLinksShareNumbers()
                act { links.closeLinks() }
                if (!sharingOnShow()) openSharing()
            }
            after(r)
        }
    }

    /** Close on the Links page: the engine's links screen closes ([LinksApi.closeLinks]) as a plain act, only while the page's presses may be pressed. */
    internal fun closeLinksOnPage() {
        if (!linksClosable()) return
        // A question for the name that the page's act waits for goes with the page.
        if (linksNameWait != null) closeAsks()
        letGoLinksShareNumbers()
        act { links.closeLinks() }
    }

    /**
     * The text of the open link of id [linkId] the snapshot lists now, read from the engine for a picture or Copy, only
     * while the Links page is drawn ([IphoneLinksRows.shows]); null where there is none and while another screen stands
     * over the page.
     */
    internal fun ownLinkText(linkId: String): String? = try {
        val s = api.snapshot
        val link = if (IphoneLinksRows.shows(placeOf(s), s)) s.account?.links?.links?.firstOrNull { it.linkId == linkId } else null
        if (link == null) null else api.links.linkToShare(link)
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /** How long [link] still lives, as the engine counts it; 0 where it cannot be read. */
    internal fun ownLinkTimeLeftMs(link: OwnLinkRow): Long = try {
        api.links.linkTimeLeftMs(link)
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        0L
    }

    private val linksBeatFlow = MutableStateFlow(0L)

    /**
     * A number, never anything of a link: the model's clock in whole seconds at the last [tick] that found the Links page
     * drawn with an open link. Each change asks the page to be built again, and the build reads the engine's time left.
     */
    val linksBeat: StateFlow<Long> get() = linksBeatFlow

    /** The beat of the Links page set to the clock's second now: only while the page is drawn with a link and no lock is due. */
    private fun beatLinks(s: AppSnapshot) {
        if (idleLockDueInMs(s) == 0L) return
        if (!IphoneLinksRows.shows(placeOf(s), s)) return
        if (s.account?.links?.links.isNullOrEmpty()) return
        linksBeatFlow.value = clockNow() / 1000
    }

    /** At the model's own lock the links close with the page, so that they never stand unseen behind the lock; the beat goes. */
    private fun closeLinksAtLock() {
        linksBeatFlow.value = 0L
        letGoLinksShareNumbers()
        if (linksStand()) api.links.closeLinks()
    }

    /** The number of each member seen in the members list, as its vault id, its user id and the number, in the order first seen. */
    private val memberNumbers = ArrayList<Triple<String, String, Long>>()

    /** The last number given to a member; never given twice in this model's life. */
    private var membersCounted = 0L

    /**
     * The number of [row]'s member (its vault and its user together) for the ids of its press and question on the Sharing
     * page: every member of the list that stands now and has none gets the next number, in the list's order, and [row]'s
     * member too where it was drawn from a list that no longer stands; a member that no longer stands is forgotten. A press
     * keeps meaning the member it was drawn for, whatever place that member takes in a later list. The numbers go at a lock
     * and at [close].
     */
    internal fun memberNumber(row: MemberRow): Long {
        val standing = membersScreenNow()?.members.orEmpty()
        memberNumbers.removeAll { n ->
            !(n.first == row.vaultId && n.second == row.userId) && standing.none { it.vaultId == n.first && it.userId == n.second }
        }
        for (m in standing + row) {
            if (memberNumbers.none { it.first == m.vaultId && it.second == m.userId }) memberNumbers += Triple(m.vaultId, m.userId, ++membersCounted)
        }
        return memberNumbers.first { it.first == row.vaultId && it.second == row.userId }.third
    }

    /** The engine's members screen in the snapshot now; null where none stands or the snapshot cannot be read. */
    private fun membersScreenNow(): MembersScreen? = try {
        api.snapshot.account?.members
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * The member row of the list that stands now for [number], that very object: the first row of the member's user in the
     * list of the member's vault. Null where the number was never given, the list stands for another vault or none, or the
     * member is not in it.
     */
    private fun memberRowNow(number: Long): MemberRow? {
        val n = memberNumbers.firstOrNull { it.third == number } ?: return null
        val screen = membersScreenNow() ?: return null
        if (screen.vault.vaultId != n.first) return null
        return screen.members.firstOrNull { it.vaultId == n.first && it.userId == n.second }
    }

    /** The press Change role is offered for [m] in [screen], as on Android: the list can be managed, and [m] is not this account nor deleted by the operator. */
    private fun roleChangeOffered(screen: MembersScreen, m: MemberRow): Boolean =
        screen.canManage && m.who !is PersonName.You && !m.deletedByOperator

    /** The number of the member whose question before a role change stands on the Sharing page, one at a time; null while none stands. */
    private var roleAskFor: Long? = null

    /** The role [roleAskFor]'s question names: the one the member would hold. */
    private var roleAskNext: MemberRole? = null

    /** The member's role when [roleAskFor]'s question was opened. */
    private var roleAskFrom: RoleInVault? = null

    /** The model's clock as it read when [roleAskFor]'s question was opened (lowered where the clock went back since). */
    private var roleAskShownAtMs: Long? = null

    /**
     * The press Change role on the Sharing page: the engine is asked nothing. Only where the page stands alone and nothing
     * is busy ([sharingAlone]), no ask of the page runs, the members list stands and a member of number [number] stands in
     * it with the press offered ([roleChangeOffered]) and not an owner, the question before the change opens for that
     * member, with the other role of a writer or a reader, in place of any other question of the page, and its hold starts
     * anew. The change is asked only at the question's yes ([confirmRoleChangeAnswering]).
     */
    internal fun changeRoleOnSharing(number: Long) {
        if (sharingAsking()) return
        sharingAlone() ?: return
        val screen = membersScreenNow() ?: return
        val m = memberRowNow(number) ?: return
        if (!roleChangeOffered(screen, m) || m.role == RoleInVault.OWNER) return
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoMemberRemoveAsk()
        roleAskFor = number
        roleAskNext = if (m.role == RoleInVault.READER) MemberRole.WRITER else MemberRole.READER
        roleAskFrom = m.role
        roleAskShownAtMs = signOutHoldNow()
    }

    /**
     * The member's number and the role named by the question before a role change, while it may stand: the Sharing page
     * stands with no other page over it, the members list stands and that member stands in it with the press still offered.
     * Otherwise the question closes here, and null is answered.
     */
    internal fun roleChangeAsked(): Pair<Long, MemberRole>? {
        val number = roleAskFor ?: return null
        val next = roleAskNext
        val covered = pageOverSharing()
        val screen = membersScreenNow()
        val m = memberRowNow(number)
        if (next != null && !covered && sharingOnShow() && screen != null && m != null && roleChangeOffered(screen, m)) return number to next
        letGoRoleAsk(read = true)
        return null
    }

    /**
     * The question before a role change has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from its
     * opening, as the question before a removal counts it ([removeAskHoldOver]).
     */
    private fun roleAskHoldOver(): Boolean {
        val since = roleAskShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            roleAskShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes: inside the hold it does nothing and leaves the question open. After the hold the question
     * closes, and the engine is asked to give the member of number [number] the role the question named
     * ([SharedVaultsApi.changeRole]), with the member row that stands in the snapshot now, that very object, once, by the
     * road of every account's action ([sharingRun]), only while the page stands alone and nothing is busy
     * ([sharingAlone]), no ask of the page runs, the members list stands for the member's vault and can be managed, the
     * member is not this account nor deleted by the operator, and their role is still the one the question was opened
     * against, so that the named role is still the other one. Null is answered wherever nothing is launched.
     */
    internal fun confirmRoleChangeAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val asked = roleChangeAsked() ?: return null
        if (asked.first != number) return null
        if (!roleAskHoldOver()) return null
        val from = roleAskFrom
        letGoRoleAsk()
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val screen = membersScreenNow() ?: return null
        val m = memberRowNow(number) ?: return null
        if (!roleChangeOffered(screen, m)) return null
        if (m.role != from) return null
        val next = asked.second
        return sharingRun(shown, false, { vaults.changeRole(m, next) }, after)
    }

    /** The question's cancel: the question before a role change of the member of number [number] closes, and nothing is asked. */
    internal fun cancelRoleChange(number: Long) {
        if (roleAskFor == number) letGoRoleAsk()
    }

    /**
     * The question before a role change closes, whichever member it stood for, and its hold with it; so does the
     * question before a member's removal ([letGoMemberRemoveAsk]), as only one question stands on the page; where the
     * question merely closes as it is [read], a comparison of codes keeps its number and its awaited Verify.
     */
    private fun letGoRoleAsk(read: Boolean = false) {
        roleAskFor = null
        roleAskNext = null
        roleAskFrom = null
        roleAskShownAtMs = null
        letGoMemberRemoveAsk(read)
        letGoRename()
    }

    /** The number of the member whose question before a removal stands on the Sharing page, one at a time; null while none stands. */
    private var memberRemoveAskFor: Long? = null

    /** The model's clock as it read when [memberRemoveAskFor]'s question was opened (lowered where the clock went back since). */
    private var memberRemoveAskShownAtMs: Long? = null

    /**
     * The press Remove on the Sharing page: the engine is asked nothing. Only where the page stands alone and nothing is
     * busy ([sharingAlone]), no ask of the page runs, the members list stands and a member of number [number] stands in
     * it with the press offered (as Change role is, [roleChangeOffered], an owner too), the question before the removal
     * opens for that member in place of any other question of the page, and its hold starts anew. The removal is asked
     * only at the question's yes ([confirmRemoveMemberAnswering]).
     */
    internal fun removeMemberOnSharing(number: Long) {
        if (sharingAsking()) return
        sharingAlone() ?: return
        val screen = membersScreenNow() ?: return
        val m = memberRowNow(number) ?: return
        if (!roleChangeOffered(screen, m)) return
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
        memberRemoveAskFor = number
        memberRemoveAskShownAtMs = signOutHoldNow()
    }

    /**
     * The member's number of the question before a removal, while it may stand: the Sharing page stands with no other
     * page over it, the members list stands and that member stands in it with the press still offered. Otherwise the
     * question closes here, and null is answered.
     */
    internal fun memberRemoveAsked(): Long? {
        val number = memberRemoveAskFor ?: return null
        val covered = pageOverSharing()
        val screen = membersScreenNow()
        val m = memberRowNow(number)
        if (!covered && sharingOnShow() && screen != null && m != null && roleChangeOffered(screen, m)) return number
        letGoMemberRemoveAsk(read = true)
        return null
    }

    /** The question before a member's removal has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], as [roleAskHoldOver] counts it. */
    private fun memberRemoveAskHoldOver(): Boolean {
        val since = memberRemoveAskShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            memberRemoveAskShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes: inside the hold it does nothing and leaves the question open. After the hold the question
     * closes, and the engine is asked to remove the member of number [number] ([SharedVaultsApi.removeMember]), with the
     * member row that stands in the snapshot now, that very object, once, by the road of every account's action
     * ([sharingRun]), only while the page stands alone and nothing is busy ([sharingAlone]), no ask of the page runs, the
     * members list stands for the member's vault and can be managed, and the member is not this account nor deleted by
     * the operator. Null is answered wherever nothing is launched.
     */
    internal fun confirmRemoveMemberAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val asked = memberRemoveAsked() ?: return null
        if (asked != number) return null
        if (!memberRemoveAskHoldOver()) return null
        letGoMemberRemoveAsk()
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val screen = membersScreenNow() ?: return null
        val m = memberRowNow(number) ?: return null
        if (!roleChangeOffered(screen, m)) return null
        return sharingRun(shown, false, { vaults.removeMember(m) }, after)
    }

    /** The question's cancel: the question before the removal of the member of number [number] closes, and nothing is asked. */
    internal fun cancelRemoveMember(number: Long) {
        if (memberRemoveAskFor == number) letGoMemberRemoveAsk()
    }

    /**
     * Move everything to a new vault, from the question before the removal of the member of number [number], as Android
     * offers it beside Cancel: the engine opens the move's page for that member ([SharedVaultsApi.openMoveEverythingRemoving]),
     * which removes them on the old vault only when the move runs, and never adds them to the new one. Asked once, with
     * [drawn], the member row the question's press was drawn with, and only while that very object is the row that
     * stands in the snapshot now for [number]: where the list was replaced since (the member gone, another vault's list,
     * the same person as a new row) nothing is asked. Only while that question stands for [number], the page stands alone
     * and nothing is busy ([sharingAlone]), no ask of the page runs, no move asked from the move's page runs ([moveRun])
     * and the press is still offered for the member. No hold comes first: opening the page removes nobody. Where it is
     * asked, the question closes at once, before the engine answers, and the answer goes by the road of every account's
     * action ([sharingRun]): a refusal is said there, and nobody is removed. Null is answered wherever nothing is asked,
     * and the question then stands as it stood.
     */
    internal fun moveEverythingRemovingAnswering(number: Long, drawn: MemberRow, after: (VaultActionResult) -> Unit): Job? {
        if (memberRemoveAsked() != number) return null
        if (sharingAsking() || moveRun != null) return null
        val shown = sharingAlone() ?: return null
        val screen = membersScreenNow() ?: return null
        val m = memberRowNow(number) ?: return null
        if (m !== drawn || !roleChangeOffered(screen, m)) return null
        letGoMemberRemoveAsk()
        return sharingRun(shown, false, { vaults.openMoveEverythingRemoving(m) }, after)
    }

    /**
     * The question before a member's removal closes, whichever member it stood for, and its hold with it; so does the
     * question before an offer of the ownership ([letGoOwnershipOfferAsk]), as only one question stands on the page, and
     * so do the notes of the presses that add a contact ([letGoAddDrawn]), so that each of their holds starts anew, the
     * number of an opened link ([letGoOpened]) and, unless the question merely closed as it was [read], that of a
     * comparison of codes with the mark of its Verify ([letGoCompare]); the hold of Share now under the engine's warning
     * before a share starts anew too ([letGoWarningHold]), the warning itself stays.
     */
    private fun letGoMemberRemoveAsk(read: Boolean = false) {
        memberRemoveAskFor = null
        memberRemoveAskShownAtMs = null
        letGoAddDrawn()
        letGoOpened()
        if (!read) letGoCompare()
        letGoOwnershipOfferAsk()
        letGoWarningHold()
    }

    /**
     * Remove from the list for a member whose account the operator deleted, at one tap as on Android: no question and no
     * hold come first, for the dialog of the member's menu, titled with the member, is its step. The engine is asked to
     * remove the member of number [number] ([SharedVaultsApi.removeMember]) with the member row that stands in the
     * snapshot now, that very object, once, by the road of every account's action ([sharingRun]), only while the page
     * stands alone and nothing is busy ([sharingAlone]), no ask of the page runs, and that member still stands in the
     * list of its vault deleted by the operator. Null is answered wherever nothing is launched.
     */
    internal fun unlistMemberAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val m = memberRowNow(number) ?: return null
        if (!m.deletedByOperator) return null
        return sharingRun(shown, false, { vaults.removeMember(m) }, after)
    }

    /** The number of the member whose question before an offer of the ownership stands on the Sharing page, one at a time; null while none stands. */
    private var offerAskFor: Long? = null

    /** The model's clock as it read when [offerAskFor]'s question was opened (lowered where the clock went back since). */
    private var offerAskShownAtMs: Long? = null

    /**
     * The press Make owner on the Sharing page: the engine is asked nothing. Only where the page stands alone and nothing
     * is busy ([sharingAlone]), no ask of the page runs, the members list stands and a member of number [number] stands in
     * it with the press offered ([roleChangeOffered]) and not an owner, the question before the offer opens for that member
     * in place of any other question of the page, and its hold starts anew. The offer is asked only at the question's yes
     * ([confirmOwnershipOfferAnswering]).
     */
    internal fun makeOwnerOnSharing(number: Long) {
        if (sharingAsking()) return
        sharingAlone() ?: return
        val screen = membersScreenNow() ?: return
        val m = memberRowNow(number) ?: return
        if (!roleChangeOffered(screen, m) || m.role == RoleInVault.OWNER) return
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
        offerAskFor = number
        offerAskShownAtMs = signOutHoldNow()
    }

    /**
     * The member's number of the question before an offer of the ownership, while it may stand: the Sharing page stands
     * with no other page over it, the members list stands and that member stands in it with the press still offered.
     * Otherwise the question closes here, and null is answered.
     */
    internal fun ownershipOfferAsked(): Long? {
        val number = offerAskFor ?: return null
        val covered = pageOverSharing()
        val screen = membersScreenNow()
        val m = memberRowNow(number)
        if (!covered && sharingOnShow() && screen != null && m != null && roleChangeOffered(screen, m)) return number
        letGoOwnershipOfferAsk()
        return null
    }

    /** The question before an offer of the ownership has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], as [memberRemoveAskHoldOver] counts it. */
    private fun ownershipOfferAskHoldOver(): Boolean {
        val since = offerAskShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            offerAskShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes: inside the hold it does nothing and leaves the question open. After the hold the question
     * closes, and the engine is asked to offer the ownership to the member of number [number]
     * ([SharedVaultsApi.offerOwnership]), with the member row that stands in the snapshot now, that very object, once, by
     * the road of every account's action ([sharingRun]), only while the page stands alone and nothing is busy
     * ([sharingAlone]), no ask of the page runs, the members list stands for the member's vault and can be managed, and
     * the member is not this account, not deleted by the operator and not an owner. Null is answered wherever nothing is
     * launched.
     */
    internal fun confirmOwnershipOfferAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val asked = ownershipOfferAsked() ?: return null
        if (asked != number) return null
        if (!ownershipOfferAskHoldOver()) return null
        letGoOwnershipOfferAsk()
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val screen = membersScreenNow() ?: return null
        val m = memberRowNow(number) ?: return null
        if (!roleChangeOffered(screen, m)) return null
        if (m.role == RoleInVault.OWNER) return null
        return sharingRun(shown, false, { vaults.offerOwnership(m) }, after)
    }

    /** The question's cancel: the question before an offer of the ownership to the member of number [number] closes, and nothing is asked. */
    internal fun cancelOwnershipOffer(number: Long) {
        if (offerAskFor == number) letGoOwnershipOfferAsk()
    }

    /** The question before an offer of the ownership closes, whichever member it stood for, and its hold with it. */
    private fun letGoOwnershipOfferAsk() {
        offerAskFor = null
        offerAskShownAtMs = null
    }

    /** The number of each warning object before a share, in the order the model first saw them stand. */
    private val warningNumbers = ArrayList<Pair<UncomparedShareWarning, Long>>()

    /** The last number given to a warning object; never given twice in this model's life. */
    private var warningsCounted = 0L

    /** The number of the warning whose first drawing on the Sharing page is noted; null while none is. */
    private var warningDrawnFor: Long? = null

    /** The model's clock as it read at [warningDrawnFor]'s first drawing (lowered where the clock went back since). */
    private var warningDrawnAtMs: Long? = null

    /** The engine's warning before a share in the snapshot now; null where none stands or the snapshot cannot be read. */
    private fun shareWarningNow(): UncomparedShareWarning? = try {
        api.snapshot.account?.shareWarning
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * The number of [warning] for its rows' ids on the Sharing page: the warning object that stands in the snapshot now
     * gets the next number where it has none, and [warning] too where it was drawn from a snapshot that no longer stands;
     * an object that no longer stands is forgotten. A new warning is a new object, so it gets a new number and its rows
     * new ids: a press drawn for an earlier warning never reaches a later one.
     */
    internal fun warningNumber(warning: UncomparedShareWarning): Long {
        val standing = shareWarningNow()
        warningNumbers.removeAll { n -> n.first !== warning && n.first !== standing }
        for (w in listOfNotNull(standing, warning)) {
            if (warningNumbers.none { it.first === w }) warningNumbers += w to ++warningsCounted
        }
        return warningNumbers.first { it.first === warning }.second
    }

    /** The comparison the number was given to, that very object, held only while its page may stand; null while none has one. */
    private var compareNumberedScreen: CompareScreen? = null

    /** The number of the comparison on show; null while none has one. */
    private var compareNumberHeld: Long? = null

    /** The last number given to a comparison; never given twice in this model's life. */
    private var compareCounted = 0L

    /** The mark of the Verify that is awaited now; null while none is. */
    private var compareVerifying: Any? = null

    /** The number of the comparison on show now, as last given; null for none. */
    internal val compareNumberNow: Long? get() = compareNumberHeld

    /**
     * The number of the comparison [screen] for the key of its page and its presses: every comparison the engine
     * publishes as another object than the one numbered last gets the next number, and that very object keeps it, so
     * that no press kept from one comparison acts in another, even of the same contact (the engine publishes a new one
     * when the code or the key it replaces changes), and the page's key changes with it, which empties the typed text.
     * An opening or a close asked here, a lock and a real close of a question of the Sharing page let the number go
     * ([letGoCompare]).
     */
    internal fun compareNumber(screen: CompareScreen): Long {
        val held = compareNumberHeld
        if (held != null && compareNumberedScreen === screen) return held
        letGoCompare()
        compareNumberedScreen = screen
        return (++compareCounted).also { compareNumberHeld = it }
    }

    /** Whether a Verify of the comparison on show is awaited. */
    internal fun compareVerifyAwaited(): Boolean = compareVerifying != null

    /** The snapshot of now where the page of a comparison is drawn and nothing is busy; null otherwise. */
    private fun comparePageNow(): AppSnapshot? {
        val s = snapshotOrNull() ?: return null
        if (s.busy || !IphoneCompareRows.shows(placeOf(s), s)) return null
        return s
    }

    /**
     * The comparison of [userId] of number [number] stands in [s] now: that very contact's, and of the opening the
     * number was given to; null otherwise.
     */
    private fun comparisonOf(s: AppSnapshot, userId: String, number: Long): CompareScreen? {
        val c = s.account?.comparing ?: return null
        if (c.userId != userId || compareNumber(c) != number) return null
        return c
    }

    /** Six ASCII digits once every ASCII space is taken out: the only text Verify hands the engine, as Android's rule. */
    private fun compareDigitsReady(typed: String): Boolean {
        val digits = typed.filter { it != ' ' }
        return digits.length == 6 && digits.all { it in '0'..'9' }
    }

    /**
     * Compare codes on the Sharing page: the engine opens the comparison with the contact of number [number]
     * ([compareContactNumber], [ContactsApi.openCompare]) with the contact row that stands in the snapshot now, that very
     * object, once, by the road of the page's asks ([sharingPlainRun]), only while the page stands alone and nothing is
     * busy ([sharingAlone]), no ask of the page runs, no warning before a share stands, no comparison stands, and that
     * contact is listed with its comparison to open and its codes not compared. A number that names nobody now opens
     * nothing. The numbers are let go as it is asked, so that the page it opens gets a new one and no press kept from
     * before acts after it.
     * Null is answered wherever nothing is launched.
     */
    internal fun openCompareAnswering(number: Long, after: (PlainResult) -> Unit): Job? {
        val account = snapshotOrNull()?.account ?: return null
        if (account.shareWarning != null || account.comparing != null) return null
        if (sharingAsking()) return null
        // The page of the people draws the same press, over the Sharing page it was opened from.
        val shown = sharingAlone() ?: peopleAlone() ?: return null
        val userId = compareContactNumbers.firstOrNull { it.second == number }?.first ?: return null
        val contact = account.contacts?.contacts?.firstOrNull { it.userId == userId } ?: return null
        if (!contact.canCompare || contact.compared) return null
        letGoCompare()
        return sharingPlainRun(shown, { contacts.openCompare(contact) }, {}, after)
    }

    /**
     * The content of the Sharing page while the page of the people ([IphonePeopleRows]) stands over it with no other page
     * over them ([pageOverSharing]; Settings, drawn under the Sharing page, is none), the rows draw that page, and neither
     * the engine nor the content is busy; null otherwise.
     */
    private fun peopleAlone(): GuardedContent? {
        if (!sharingOnShow()) return null
        val shown = listedContent() ?: return null
        if (pageOverSharing()) return null
        val s = snapshotOrNull() ?: return null
        if (!IphonePeopleRows.shows(placeOf(s), s, this)) return null
        val busy = try {
            val state = shown.state
            state.trash != null || state.csvImport != null || state.busy || s.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            true
        }
        return if (busy) null else shown
    }

    /** Whether the presses of the page of the people may be pressed: it stands alone, nothing is busy and no ask of the page runs. */
    internal fun peopleFree(): Boolean = !sharingAsking() && peopleAlone() != null

    /**
     * The Sharing page's press People asked the engine to open the account's contacts: noted as the ask is launched,
     * whatever it answers or throws. It goes only once the contacts are seen closed while no opening ask is awaited
     * ([followPeopleAway]).
     */
    private var peopleAskedOpen = false

    /** The opening ask of the press People that is awaited now; null when none is. */
    private var peopleOpening: Any? = null

    /** A close of the contacts asked by [followPeopleAway] runs now, so that no second is asked meanwhile. */
    private var peopleClosing = false

    /**
     * The Sharing page's press People: the engine opens the account's contacts ([ContactsApi.openContacts]), once, by the
     * road of the page's asks ([sharingPlainRun]), only where neither the contacts nor a vault's members are open, no ask
     * of the page runs, and the page stands alone with nothing busy ([sharingAlone]). The contacts are then drawn as the
     * page of the people ([IphonePeopleRows]); the model notes that it opened them ([peopleAskedOpen]) so that they never
     * stand unseen ([followPeopleAway]). Null is answered wherever nothing is launched.
     */
    internal fun openPeopleAnswering(after: (PlainResult) -> Unit): Job? {
        val account = snapshotOrNull()?.account ?: return null
        if (account.contacts != null || account.members != null) return null
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val opening = Any()
        peopleAskedOpen = true
        peopleOpening = opening
        val job = try {
            sharingPlainRun(shown, { contacts.openContacts() }, {}, after)
        } catch (t: Throwable) {
            if (peopleOpening === opening) peopleOpening = null
            throw t
        }
        job.invokeOnCompletion {
            if (peopleOpening === opening) peopleOpening = null
            contained { followPeopleAway() }
        }
        return job
    }

    /**
     * The contacts the press People opened never stand unseen: where the note stands, the contacts are open with no
     * vault's members, and the Sharing page they stand over is gone (its way back, a lock, a new content, the session's
     * end), they close as a plain act ([ContactsApi.closeContacts]). A comparison or another screen of the account drawn
     * in front leaves them open: the page comes back once it ends. The note goes only once the contacts are seen closed,
     * by any road, while no opening ask is awaited; contacts opened by another road (no note) are never closed here.
     */
    private fun followPeopleAway() {
        if (!peopleAskedOpen) return
        val s = snapshotOrNull() ?: return
        val account = s.account
        if (account?.contacts == null) {
            if (peopleOpening == null) peopleAskedOpen = false
            return
        }
        if (account.members != null || peopleClosing) return
        if (s.phase == AppPhase.UNLOCKED && placeOf(s).screen == null && sharingOnShow()) return
        peopleClosing = true
        try {
            act { contacts.closeContacts() }
        } finally {
            peopleClosing = false
        }
    }

    /**
     * Contacts open with no vault's members while the links stand are drawn under the Links page ([IphoneLinksRows.shows]),
     * which takes that state: they close as a plain act ([ContactsApi.closeContacts]), whatever road opened them, so that
     * they never stand unseen behind it and the page's Close brings back the Sharing page. A members list over the
     * contacts, or another screen drawn in front of the links, leaves them open.
     */
    private fun closePeopleUnderLinks() {
        val s = snapshotOrNull() ?: return
        val account = s.account ?: return
        if (account.contacts == null || account.members != null || peopleClosing) return
        if (!IphoneLinksRows.shows(placeOf(s), s)) return
        peopleClosing = true
        try {
            act { contacts.closeContacts() }
        } finally {
            peopleClosing = false
        }
    }

    /** The row the open contacts list for the person [userId] now, that very object; null where none or the snapshot cannot be read. */
    private fun contactListed(userId: String): ContactRow? = try {
        api.snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == userId }
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * Confirm on this device, on the page of the people: the engine makes the person [userId] current here
     * ([ContactsApi.confirmOnThisDevice]) with the row the contacts list for that person now, once, by the road of the
     * page's asks ([sharingPlainRun]), only while that page stands alone with nothing busy ([peopleAlone]), no ask of the
     * page runs, and that person is listed and not current here. A person no longer listed asks nothing; null is
     * answered wherever nothing is launched.
     */
    internal fun confirmContactAnswering(userId: String, after: (PlainResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = peopleAlone() ?: return null
        val contact = contactListed(userId) ?: return null
        if (contact.currentHere) return null
        return sharingPlainRun(shown, { contacts.confirmOnThisDevice(contact) }, {}, after)
    }

    /**
     * Remove this person, on the page of the people: the engine removes the person [userId] from the account
     * ([ContactsApi.removeContact]; vaults already shared with them are not touched) with the row the contacts list for
     * that person now, once, at the tap, as on Android, under [confirmContactAnswering]'s rule but whatever that person's
     * state.
     */
    internal fun removeContactAnswering(userId: String, after: (PlainResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = peopleAlone() ?: return null
        val contact = contactListed(userId) ?: return null
        return sharingPlainRun(shown, { contacts.removeContact(contact) }, {}, after)
    }

    /**
     * Review the list, on the page of the people: the engine raises the list of people again
     * ([ContactsApi.reviewPeople]) with the contacts that stand now, that very object, as a plain act ([act]), only while
     * they say the people were not reviewed, the page stands alone with nothing busy and no ask of the page runs.
     */
    internal fun reviewPeopleOnPage() {
        if (sharingAsking()) return
        peopleAlone() ?: return
        val screen = try {
            api.snapshot.account?.contacts
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            null
        } ?: return
        if (!screen.peopleNotReviewed) return
        act { contacts.reviewPeople(screen) }
    }

    /**
     * Close on the page of the people: the engine closes the contacts ([ContactsApi.closeContacts]) as a plain act, only
     * while the page stands alone with nothing busy and no ask of the page runs; the Sharing page stands again.
     */
    internal fun closePeopleOnPage() {
        if (sharingAsking()) return
        peopleAlone() ?: return
        act { contacts.closeContacts() }
    }

    /**
     * Verify on the page of a comparison of codes: the engine is handed [digits] exactly as typed with the comparison that
     * stands in the snapshot now, that very object ([ContactsApi.submitComparison]), once, as the page's own ask, only
     * while the page is drawn now with nothing busy ([comparePageNow]), its comparison is the one of [userId] and of number
     * [number] ([comparisonOf]) with its codes ready, no Verify is awaited, and [digits] is six ASCII digits once its
     * spaces are taken out ([compareDigitsReady]); otherwise nothing is launched and null is answered. A mismatch whose
     * digits are this device's own code says so, as Android says it; every other answer as the app says it anywhere. The
     * mark of the Verify goes when the work ends, whatever its end, and with [letGoCompare].
     */
    internal fun verifyCompareAnswering(userId: String, number: Long, digits: String, after: (ComparisonResult) -> Unit): Job? {
        if (compareVerifying != null) return null
        val s = comparePageNow() ?: return null
        val ready = comparisonOf(s, userId, number) as? CompareScreen.Ready ?: return null
        if (!compareDigitsReady(digits)) return null
        val mark = Any()
        compareVerifying = mark
        val own = digits.filter { it in '0'..'9' } == ready.code.filter { it in '0'..'9' }
        val job = try {
            runSaying({ contacts.submitComparison(ready, digits) }, { r ->
                if (r == ComparisonResult.MISMATCH && own) Words.ph(IphonePlaceholder.COMPARE_OWN_CODE_REFUSED) else wordsFor(r)
            }, after)
        } catch (t: Throwable) {
            if (compareVerifying === mark) compareVerifying = null
            throw t
        }
        job.invokeOnCompletion { if (compareVerifying === mark) compareVerifying = null }
        return job
    }

    /**
     * Close on the page of a comparison of codes: the engine closes it ([ContactsApi.closeCompare]) as a plain act ([act]),
     * only while the page is drawn now with nothing busy and its comparison is the one of [userId] and of number [number];
     * the number goes with it.
     */
    internal fun closeCompareOnPage(userId: String, number: Long) {
        val s = comparePageNow() ?: return
        comparisonOf(s, userId, number) ?: return
        letGoCompare()
        act { contacts.closeCompare() }
    }

    /**
     * The comparison's number, the comparison it was given to and the mark of an awaited Verify go, so that the model
     * holds nothing of a code; so do the numbers of the Sharing page's Compare codes presses, so that no press kept from
     * before acts after.
     */
    private fun letGoCompare() {
        compareNumberedScreen = null
        compareNumberHeld = null
        compareVerifying = null
        compareContactNumbers.clear()
    }

    /**
     * No comparison stands in [s] (the engine ended it by itself, the vault open or not): the comparison's number and the
     * comparison it was given to go. The numbers of the Sharing page's Compare codes presses stay, so that its presses keep
     * their ids over the snapshots that follow.
     */
    private fun followCompareEnded(s: AppSnapshot) {
        if (s.account?.comparing != null) return
        compareNumberedScreen = null
        compareNumberHeld = null
    }

    /** The number of each contact the Sharing page offered Compare codes for, as the contact's user id and the number, in the order first seen. */
    private val compareContactNumbers = ArrayList<Pair<String, Long>>()

    /** The last number given to a contact offered Compare codes; never given twice in this model's life. */
    private var compareContactsCounted = 0L

    /**
     * The contacts the Sharing page offers Compare codes for now (the comparison can be opened and the codes were not
     * compared), in the contacts' order; null where the contacts are not open or the snapshot cannot be read.
     */
    private fun contactsToCompareNow(): List<ContactRow>? {
        val account = try {
            api.snapshot.account
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        val open = account?.contacts ?: return null
        return open.contacts.filter { it.canCompare && !it.compared }
    }

    /**
     * The number of [contact] for the id of its Compare codes press on the Sharing page: every contact offered now who
     * has none gets the next number, in the contacts' order, and [contact] too where it was drawn from a list that no
     * longer stands; one who is no longer offered is forgotten. A press keeps meaning the person it was drawn for,
     * whatever place that person takes in a later list, and a number never names another person.
     */
    internal fun compareContactNumber(contact: ContactRow): Long {
        val now = contactsToCompareNow().orEmpty().map { it.userId }
        compareContactNumbers.removeAll { n -> n.first != contact.userId && n.first !in now }
        for (u in now + contact.userId) {
            if (compareContactNumbers.none { it.first == u }) compareContactNumbers += u to ++compareContactsCounted
        }
        return compareContactNumbers.first { it.first == contact.userId }.second
    }

    /** The warning that stands in the snapshot now, that very object, with its number; null where none stands or it has no number yet. */
    private fun standingWarning(): Pair<UncomparedShareWarning, Long>? {
        val w = shareWarningNow() ?: return null
        return warningNumbers.firstOrNull { it.first === w }
    }

    /**
     * The warning of number [number] was drawn on the Sharing page: where it is the standing warning's and the page stands
     * with no other page over it, its first drawing is noted with the clock now; a drawing after that keeps the first
     * reading, so neither a drawing nor a tap shortens or restarts its hold.
     */
    internal fun warningDrawnOnSharing(number: Long) {
        val covered = pageOverSharing()
        if (covered || !sharingOnShow()) return
        val standing = standingWarning() ?: return
        if (standing.second != number || warningDrawnFor == number) return
        warningDrawnFor = number
        warningDrawnAtMs = signOutHoldNow()
    }

    /**
     * The standing warning of number [number] has been drawn for at least [SIGN_OUT_SECOND_YES_HOLD_MS] since its first
     * drawing, as [ownershipOfferAskHoldOver] counts it; false where its first drawing is not noted.
     */
    private fun warningHoldOver(number: Long): Boolean {
        if (warningDrawnFor != number) return false
        val since = warningDrawnAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            warningDrawnAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * Share now under the engine's warning before a share: inside the hold it does nothing. After the hold the engine is
     * asked to release the one share the warning names ([SharedVaultsApi.confirmUncomparedShare]) with the warning that
     * stands in the snapshot now, that very object, once, by the road of every account's action ([sharingRun]), only
     * while [number] is that warning's, no ask of the page runs, and the page stands alone with nothing busy
     * ([sharingAlone]). The hold starts anew as it is asked. Null is answered wherever nothing is launched.
     */
    internal fun confirmUncomparedShareAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        val (warning, standing) = standingWarning() ?: return null
        if (standing != number) return null
        if (!warningHoldOver(standing)) return null
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        letGoWarningHold()
        return sharingRun(shown, false, { vaults.confirmUncomparedShare(warning) }, after)
    }

    /**
     * Cancel under the engine's warning before a share: the engine drops the warning that stands in the snapshot now
     * ([SharedVaultsApi.cancelUncomparedShare]), that very object, as a plain act ([act]), at each tap, only while [number]
     * is that warning's, no ask of the page runs, and the page stands alone with nothing busy ([sharingAlone]). No hold
     * comes first, and nothing is answered.
     */
    internal fun cancelUncomparedShareOnSharing(number: Long) {
        val (warning, standing) = standingWarning() ?: return
        if (standing != number) return
        if (sharingAsking()) return
        sharingAlone() ?: return
        act { vaults.cancelUncomparedShare(warning) }
    }

    /** The note of the warning's first drawing goes, so that the hold of Share now starts anew at its next drawing. */
    private fun letGoWarningHold() {
        warningDrawnFor = null
        warningDrawnAtMs = null
    }

    /**
     * The Sharing page's press under the members asked the engine to open the account's contacts: noted as the ask is
     * launched, whatever it answers or throws, since the engine opens them before it reads the server. It goes only once
     * the contacts are seen closed while no opening ask of the page is awaited ([followContactsUnderMembers]).
     */
    private var contactsAskedOpen = false

    /** The page's opening ask that is awaited now; null when none is. */
    private var contactsOpening: Any? = null

    /** A close of the contacts asked by [followContactsUnderMembers] runs now, so that no second is asked meanwhile. */
    private var contactsClosing = false

    /**
     * The press under a vault's members on the Sharing page: the engine opens the account's contacts
     * ([ContactsApi.openContacts]), once, by the road of the page's asks ([sharingPlainRun]), only where the members list
     * stands and can be managed, the contacts are not open, no ask of the page runs, and the page stands alone with
     * nothing busy ([sharingAlone]). The model notes that this page asked to open the contacts ([contactsAskedOpen]) as
     * the ask is launched, and that the ask is awaited until its every end ([contactsOpening]), at which the contacts are
     * followed ([followContactsUnderMembers]). Null is answered wherever nothing is launched.
     */
    internal fun addSomeoneAnswering(after: (PlainResult) -> Unit): Job? {
        val account = try {
            api.snapshot.account
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        val screen = account?.members ?: return null
        if (!screen.canManage || account.contacts != null) return null
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val opening = Any()
        contactsAskedOpen = true
        contactsOpening = opening
        val job = try {
            sharingPlainRun(shown, { contacts.openContacts() }, {}, after)
        } catch (t: Throwable) {
            if (contactsOpening === opening) contactsOpening = null
            throw t
        }
        job.invokeOnCompletion {
            if (contactsOpening === opening) contactsOpening = null
            contained { followContactsUnderMembers() }
        }
        return job
    }

    /**
     * The contacts this page asked to open never stand without the members list: where the note stands, the contacts
     * are open and the engine's members screen went, the contacts close as a plain act ([ContactsApi.closeContacts]), so
     * that the vault's pages draw again; the note stays, so that a close that faulted is asked again at the next
     * snapshot, and no second close is asked while one runs. The note goes only once the contacts are seen closed, by
     * any road (a lock and the session's end included), while no opening ask of the page is awaited. Contacts opened by
     * another road (no note) are never closed here.
     */
    private fun followContactsUnderMembers() {
        if (!contactsAskedOpen) return
        val account = try {
            api.snapshot.account
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        if (account?.contacts == null) {
            if (contactsOpening == null) contactsAskedOpen = false
            return
        }
        if (account.members != null || contactsClosing) return
        contactsClosing = true
        try {
            act { contacts.closeContacts() }
        } finally {
            contactsClosing = false
        }
    }

    /** The number of each contact seen under a members list, as the list's vault id, the contact's user id and the number, in the order first seen. */
    private val contactNumbers = ArrayList<Triple<String, String, Long>>()

    /** The last number given to a contact under a members list; never given twice in this model's life. */
    private var contactsCounted = 0L

    /**
     * The members list that stands now and the contacts open now who are not members of its vault, in the contacts'
     * order; null where either does not stand or the snapshot cannot be read.
     */
    private fun contactsToAddNow(): Pair<MembersScreen, List<ContactRow>>? {
        val account = try {
            api.snapshot.account
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        val screen = account?.members ?: return null
        val open = account.contacts?.contacts ?: return null
        val inVault = screen.members.map { it.userId }.toSet()
        return screen to open.filter { it.userId !in inVault }
    }

    /**
     * The number of [contact] under the members list of vault [vaultId] (the vault and the contact's user together) for
     * the id of its press on the Sharing page: every contact who stands now to be added and has none gets the next
     * number, in the contacts' order, and [contact] too where it was drawn from a list that no longer stands; one who no
     * longer stands is forgotten. A press keeps meaning the person and the vault it was drawn for, whatever place that
     * person takes in a later list, and a number never names another person or another vault.
     */
    internal fun contactNumber(vaultId: String, contact: ContactRow): Long {
        val standing = contactsToAddNow()
        val now = standing?.let { (screen, open) -> open.map { screen.vault.vaultId to it.userId } }.orEmpty()
        contactNumbers.removeAll { n -> !(n.first == vaultId && n.second == contact.userId) && now.none { it.first == n.first && it.second == n.second } }
        for ((v, u) in now + (vaultId to contact.userId)) {
            if (contactNumbers.none { it.first == v && it.second == u }) contactNumbers += Triple(v, u, ++contactsCounted)
        }
        return contactNumbers.first { it.first == vaultId && it.second == contact.userId }.third
    }

    /**
     * Another page stands over the Sharing page ([pageOverSharing]: an item's page, an editor, the Trash, Password health,
     * the import's page, or the content's own import or export; Settings, drawn under it, is none), or a screen of the
     * account or of the entry that the rows draw in place of the vault's pages ([vaultPagesHidden]).
     */
    private fun sharingCovered(): Boolean = pageOverSharing() || vaultPagesHidden()

    /**
     * The rows would not draw the vault's pages, and with them the Sharing page, for the snapshot that stands now
     * ([IphoneVaultRows.shows]: an entry screen, or one of the account's own screens such as the links, comparing, a
     * move or a device link); a snapshot that cannot be read counts as hidden.
     */
    private fun vaultPagesHidden(): Boolean {
        val s = snapshotOrNull() ?: return true
        return !IphoneVaultRows.shows(placeOf(s), s)
    }

    /** The number of the opened link on show; null while none has one. */
    private var openedNumberHeld: Long? = null

    /** The opened link the number was given to. */
    private var openedNumberedFor: OpenedInvite? = null

    /** The last number given to an opened link; never given twice in this model's life. */
    private var openedCounted = 0L

    /** The number of the opened link on show now, as last given; null for none. */
    internal val openedNumberNow: Long? get() = openedNumberHeld

    /**
     * The number of the opened link [opened] for the key of its page: each object the engine publishes gets the next
     * number and keeps it while it stands, so that no press kept from one link acts on the next. No link lets the number
     * go, as a lock does ([letGoOpened]).
     */
    internal fun openedNumber(opened: OpenedInvite?): Long? {
        if (opened == null) {
            letGoOpened()
            return null
        }
        if (opened === openedNumberedFor) return openedNumberHeld
        openedNumberedFor = opened
        return (++openedCounted).also { openedNumberHeld = it }
    }

    /**
     * The number of the opened link and the link it was given to go, with every mark of the page: a connect, a confirm or
     * a switch awaited, and the switch's question held open for a link no longer on show.
     */
    private fun letGoOpened() {
        openedNumberHeld = null
        openedNumberedFor = null
        openedConnecting = null
        openedGateConfirming = null
        openedSwitching = null
        switchAskHeld()?.let { ask -> if (snapshotOrNull()?.account?.opened !== ask.opened) closeAsks() }
    }

    /** The snapshot of now where the page of an opened link stands and nothing is busy; null otherwise. */
    private fun openedPageNow(): AppSnapshot? {
        val s = snapshotOrNull() ?: return null
        if (s.busy || !IphoneOpenedRows.shows(placeOf(s), s)) return null
        return s
    }

    /** Continue on the page of an opened link: the engine is asked once, only while [opened] itself still stands there. */
    internal fun acknowledgeOpenedKeyChange(opened: OpenedInvite.KeyChanged) {
        val s = openedPageNow() ?: return
        if (s.account?.opened !== opened) return
        act { links.acknowledgeKeyChange(opened) }
    }

    /** The way out of the page of an opened link: the engine puts it away, only while [opened] itself still stands there. */
    internal fun dismissOpenedOnPage(opened: OpenedInvite) {
        val s = openedPageNow() ?: return
        if (s.account?.opened !== opened) return
        // The question for the name that this link's Connect opened ends with the page, its act not done.
        if (nameAskFlow.value?.act?.opened === opened) dropNameAsk()
        // So does the switch's question this link's page held open: nothing is signed out.
        signOutAskOpen?.takeIf { it.switching && it.opened === opened }?.close()
        act { links.dismissOpened() }
    }

    /** The opened link whose connect, asked from its page, is awaited; null while none is. */
    private var openedConnecting: OpenedInvite.Connect? = null

    /** Whether a connect of [opened] asked from its page is awaited. */
    internal fun openedConnectAwaited(opened: OpenedInvite.Connect): Boolean = openedConnecting === opened

    /** The opened link whose Trust Gate's confirm, asked from its page, is awaited; null while none is. */
    private var openedGateConfirming: OpenedInvite.TrustGate? = null

    /** Whether a confirm of the Trust Gate of [opened] asked from its page is awaited. */
    internal fun openedGateConfirmAwaited(opened: OpenedInvite.TrustGate): Boolean = openedGateConfirming === opened

    /**
     * Connect on the page of an opened link: [linkAct] with [opened], only while [opened] itself stands on its page,
     * nothing is busy and no connect of the page is awaited. Where this phone keeps no name, that opens the question for
     * the name and asks the engine nothing. [done] is called once: when the connect ended (also by a fault or a lock), at
     * once where the question opened or nothing was asked. The answer is said as a link act's answer is.
     */
    internal fun connectOpenedOnPage(opened: OpenedInvite.Connect, done: () -> Unit) {
        var ended = false
        val end = {
            if (!ended) {
                ended = true
                if (openedConnecting === opened) openedConnecting = null
                done()
            }
        }
        val s = openedPageNow()
        if (s == null || s.account?.opened !== opened || openedConnecting != null) return end()
        openedConnecting = opened
        val job = try {
            startLinkAct(LinkAct.connect(opened), {})
        } catch (t: Throwable) {
            end()
            throw t
        }
        if (job == null) end() else job.invokeOnCompletion { end() }
    }

    /** The person's name typed into the question for the name: given only while [ask] itself is open and nothing is busy. */
    internal fun giveOwnNameAsked(ask: NameAsk, name: String) {
        if (nameAskFlow.value !== ask) return
        val s = snapshotOrNull() ?: return
        if (s.busy) return
        giveOwnName(name)
    }

    /** Cancel on the question for the name: only while [ask] itself is open. */
    internal fun dropNameAskAsked(ask: NameAsk) {
        if (nameAskFlow.value === ask) dropNameAsk()
    }

    /**
     * The confirm of the Trust Gate on the page of an opened link: the engine pins that server and goes on, asked once,
     * only while [opened] itself stands on its page, nothing is busy and no confirm of the page is awaited. [done] is
     * called once: when the confirm ended (also by a fault or a lock), at once where nothing was asked. The answer is
     * said as a link act's answer is: nothing where it was done.
     */
    internal fun confirmOpenedGateOnPage(opened: OpenedInvite.TrustGate, done: () -> Unit) {
        var ended = false
        val end = {
            if (!ended) {
                ended = true
                if (openedGateConfirming === opened) openedGateConfirming = null
                done()
            }
        }
        val s = openedPageNow()
        if (s == null || s.account?.opened !== opened || openedGateConfirming != null) return end()
        openedGateConfirming = opened
        val job = try {
            runSaying({ links.confirmOpenedGate(opened) }, { r -> wordsFor(r) })
        } catch (t: Throwable) {
            end()
            throw t
        }
        job.invokeOnCompletion { end() }
    }

    /** The opened link whose switch, asked from its page, is under way; null while none is. */
    private var openedSwitching: OpenedInvite.OtherInstance? = null

    /** Whether a switch to the server of [opened], asked from its page, is under way. */
    internal fun openedSwitchAwaited(opened: OpenedInvite.OtherInstance): Boolean = openedSwitching === opened && endUnderWay

    /** The switch's question held open for [opened] itself, as it stands; null while none is held open for that link. */
    internal fun openedSwitchShown(opened: OpenedInvite.OtherInstance): SignOutAskState? {
        val ask = signOutAskOpen ?: return null
        if (!ask.switching || ask.opened !== opened) return null
        return signOutAskShownFlow.value.takeIf { it.step != SignOutStep.CLOSED }
    }

    /** The switch's question held open now, whichever link it was opened for; null while none is. */
    private fun switchAskHeld(): SignOutAsk? = signOutAskOpen?.takeIf { it.switching }

    /**
     * A press kept from the page of [opened] may act: [opened] itself is the link on show, its page is the one drawn
     * (unlocked, no recovery kit's page or device link's page in front, nothing busy), and no switch or other end of the
     * person's is under way.
     */
    private fun openedSwitchMayAct(opened: OpenedInvite.OtherInstance): Boolean {
        val s = openedPageNow() ?: return false
        return s.account?.opened === opened && !endUnderWay
    }

    /**
     * The page of a link for another server is on show ([onSnapshot]): the switch's question opens for that link, so that
     * what it says about changes not sent stands on the page before any tap. Only while no other question is open,
     * nothing is busy and no end is under way; one closed by its own answer (a refusal) opens again on the next snapshot.
     * The check is read again on every snapshot while it is open ([followAsks]).
     */
    private fun followSwitchOnShow(s: AppSnapshot) {
        val opened = s.account?.opened as? OpenedInvite.OtherInstance ?: return
        if (s.busy || endUnderWay || askKind != null || !IphoneOpenedRows.shows(placeOf(s), s)) return
        switchAsk(opened).open()
    }

    /**
     * The switch on the page of [opened], only while a press kept from it may act ([openedSwitchMayAct]). On the first
     * step of the switch's question: its yes ([SignOutAsk.confirm]), which switches where nothing waits and otherwise
     * opens the second step; nothing is sent to the other server before that. With no question open, it opens for
     * [opened] and goes on at this tap only where its check was read and has nothing to say (no change waits, no backup
     * question, a copy that opens), so that whatever it says is read before a tap can sign out. On the second step nothing: only
     * that step's own yes goes on.
     */
    internal fun switchOpenedOnPage(opened: OpenedInvite.OtherInstance) {
        if (!openedSwitchMayAct(opened)) return
        val ask = switchAskHeld()
        if (ask == null) {
            val fresh = switchAsk(opened)
            fresh.open()
            if (signOutAskOpen !== fresh) return
            val c = signOutAskShownFlow.value.check ?: return
            if (c.line != null || c.restoredLine != null || c.unopenableCopy) return
            goOnWithSwitch(opened, fresh)
            return
        }
        if (signOutAskShownFlow.value.step != SignOutStep.FIRST) return
        goOnWithSwitch(opened, ask)
    }

    /**
     * The yes of the switch's second question on the page of [opened]: only while a press kept from it may act
     * ([openedSwitchMayAct]), on the second step, once that step has been on show for its hold
     * ([signOutSecondYesHoldOver]). The confirmed switch goes on with the check that step shows.
     */
    internal fun confirmSwitchOnPage(opened: OpenedInvite.OtherInstance) {
        if (!openedSwitchMayAct(opened)) return
        val ask = switchAskHeld() ?: return
        if (signOutAskShownFlow.value.step != SignOutStep.SECOND || !signOutSecondYesHoldOver()) return
        goOnWithSwitch(opened, ask)
    }

    /** The way back from the switch's second question for [opened] itself: its first step again, nothing asked. */
    internal fun backFromSwitchOnPage(opened: OpenedInvite.OtherInstance) {
        if (snapshotOrNull()?.account?.opened !== opened) return
        val ask = switchAskHeld()?.takeIf { it.opened === opened } ?: return
        if (signOutAskShownFlow.value.step == SignOutStep.SECOND) ask.back()
    }

    /** [ask] goes on; a switch it started is marked as under way for [opened] until the end it started is over. */
    private fun goOnWithSwitch(opened: OpenedInvite.OtherInstance, ask: SignOutAsk) {
        ask.confirm()
        if (endUnderWay) openedSwitching = opened
    }

    /**
     * The act the question for the name waited for, once the name is kept: a connect of an opened link is marked as
     * awaited ([openedConnectAwaited]) as one asked from its page is, so that no Connect tap asks again meanwhile; a
     * Try again of the section of prompts above the vault's pages ([section]) goes on by that section's road.
     */
    private fun linkActAfterName(act: LinkAct, after: (IntentResult) -> Unit, section: Boolean = false) {
        if (section) {
            startLinkAct(act, after, true)
            return
        }
        val opened = act.opened?.takeIf { act.kind == LinkActKind.CONNECT && openedConnecting == null }
        if (opened == null) {
            linkAct(act, after)
            return
        }
        openedConnecting = opened
        val clear = { if (openedConnecting === opened) openedConnecting = null }
        val job = try {
            startLinkAct(act, after)
        } catch (t: Throwable) {
            clear()
            throw t
        }
        if (job == null) clear() else job.invokeOnCompletion { clear() }
    }

    /** The model's clock as it read when the press that adds a contact was first drawn, by the contact's number (lowered where the clock went back since). */
    private val addDrawnAtMs = HashMap<Long, Long>()

    /**
     * The presses that add a contact of one drawing of the members list, by their contacts' numbers: a number drawn for
     * the first time is noted with the clock now, a number noted before keeps its first reading, and the note of every
     * number not drawn this time goes, so that its hold starts anew at its next drawing. Drawn while the Sharing page
     * does not stand alone in view, every note goes.
     */
    internal fun addPressesDrawn(numbers: List<Long>) {
        if (sharingCovered() || !sharingOnShow()) return letGoAddDrawn()
        val t = signOutHoldNow()
        addDrawnAtMs.keys.retainAll(numbers.toSet())
        for (n in numbers) {
            if (!addDrawnAtMs.containsKey(n)) addDrawnAtMs[n] = t
        }
    }

    /**
     * The press that adds the contact of number [number] was drawn and has stood for at least
     * [SIGN_OUT_SECOND_YES_HOLD_MS] since its first drawing (lowered where the clock went back since); false where it was
     * not drawn.
     */
    private fun addHoldOver(number: Long): Boolean {
        val since = addDrawnAtMs[number] ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            addDrawnAtMs[number] = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /** Every note of a drawn press that adds a contact goes, so that each hold starts anew at the press's next drawing. */
    private fun letGoAddDrawn() {
        addDrawnAtMs.clear()
    }

    /**
     * The press under a vault's members that adds the contact of number [number] as a reader: inside the hold since the
     * press's first drawing ([addHoldOver]) nothing is asked and the hold is not restarted; a press touched while another
     * page stands over the Sharing page, or with the page gone, asks nothing and every such hold starts anew. Then the
     * engine is asked to add that person ([SharedVaultsApi.addMember]) with the members screen and the contact row that
     * stand in the snapshot now, those very objects, and the role reader, once, by the road of every account's action
     * ([sharingRun]), only while no ask of the page runs, the page stands alone and nothing is busy ([sharingAlone]), the
     * members list stands for the number's vault and can be managed, the contacts are open and hold that person, and the
     * person is not a member of the vault. The engine itself refuses a person whose codes were not compared and raises
     * its warning before a share instead. Null is answered wherever nothing is launched.
     */
    internal fun addContactAnswering(number: Long, after: (VaultActionResult) -> Unit): Job? {
        if (sharingCovered() || !sharingOnShow()) {
            letGoAddDrawn()
            return null
        }
        val n = contactNumbers.firstOrNull { it.third == number } ?: return null
        if (!addHoldOver(number)) return null
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val (screen, open) = contactsToAddNow() ?: return null
        if (!screen.canManage || screen.vault.vaultId != n.first) return null
        val contact = open.firstOrNull { it.userId == n.second } ?: return null
        return sharingRun(shown, false, { vaults.addMember(screen, contact, MemberRole.READER) }, after)
    }

    /** The shared vault whose name field stands open on the Sharing page, one at a time; null while none stands. */
    private var renameFor: String? = null

    /** What the content answered the open field's last Save name, when it was not done; null while nothing is said. */
    private var renameSaidHeld: ActionResult? = null

    /**
     * The vault whose name field stands open, while it may: the Sharing page stands and the row that stands for that
     * vault still offers the rename ([IphoneSharingRows.renameOffered]). Otherwise the field closes here with what was
     * said under it, and null is answered.
     */
    internal fun renameOpen(): String? {
        val vaultId = renameFor ?: return null
        val row = if (sharingOnShow()) sharingRowNow(vaultId) else null
        if (row != null && IphoneSharingRows.renameOffered(row)) return vaultId
        letGoRename()
        return null
    }

    /** What is said under the open name field ([renameSaidHeld]), only while a field stands open ([renameOpen]). */
    internal fun renameSaid(): ActionResult? = if (renameOpen() != null) renameSaidHeld else null

    /**
     * Rename on the Sharing page: the name field opens for [vaultId], in place of any other vault's, with nothing said
     * under it. Only where the page stands alone and nothing is busy ([sharingAlone]), the members list does not stand,
     * no ask of the page runs, and the row that stands for that vault offers the rename, as Android offers it to the
     * vault's owner while it is writable and not deleted. Nothing is asked of the content.
     */
    internal fun openRename(vaultId: String) {
        if (sharingAsking() || membersStand()) return
        sharingAlone() ?: return
        val row = sharingRowNow(vaultId) ?: return
        if (!IphoneSharingRows.renameOffered(row)) return
        renameFor = vaultId
        renameSaidHeld = null
    }

    /**
     * The way out of [vaultId]'s name field: it closes, and what was said under it goes with it. Not while an ask of the
     * page runs, as Android keeps it off while busy, so the answer of a Save awaited is still told under the field.
     */
    internal fun cancelRename(vaultId: String) {
        if (sharingAsking()) return
        if (renameFor == vaultId) letGoRename()
    }

    /**
     * Save name under the open field: the content renames [vaultId] to [name] ([VaultContent.renameSharedVault]), handed
     * as typed, as Android hands it, once, marked as the page's one ask. Only where [name] is not blank, the field open
     * is that vault's ([renameOpen], so its row still offers the rename), the members list does not stand, the page
     * stands alone and nothing is busy ([sharingAlone]), and no ask of the page runs; otherwise nothing is launched and
     * null is answered. The answer is taken, and handed to [after], only while the page and that field still stand as
     * they were asked: done closes the field and says nothing; not done and failed stay under the field, as Android's
     * rename says them. A contained fault is said above the screen, and the field stays.
     */
    internal fun renameVaultAnswering(vaultId: String, name: String, after: (ActionResult) -> Unit): Job? {
        if (name.isBlank()) return null
        if (renameOpen() != vaultId) return null
        if (sharingAsking() || membersStand()) return null
        val shown = sharingAlone() ?: return null
        val asked = SharingAsk(shown, false)
        sharingAsk = asked
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.renameSharedVault(vaultId, name)
                    if (sharingAskHolds(asked) && renameFor == vaultId) {
                        when {
                            r === Contained.FAILED -> fault(null)
                            r is ActionResult.Failed || r is ActionResult.NotDone -> renameSaidHeld = r
                            else -> letGoRename()
                        }
                        after(r)
                    }
                } finally {
                    if (sharingAsk === asked) sharingAsk = null
                }
            }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
    }

    /** The name field closes, whichever vault it stood for, and what was said under it with it. */
    private fun letGoRename() {
        renameFor = null
        renameSaidHeld = null
    }

    /** What the content said when it did not open the recently deleted list, and the content it said it in; null while nothing is said. */
    private var deletedSaidHeld: Pair<GuardedContent, String>? = null

    /**
     * The content of the Sharing page while it is the page drawn, for the list of recently deleted shared vaults: the page
     * stands with nothing over it (no item's page, editor, Trash, Password health or import's page, and none of
     * the account's own screens such as a recovery kit's page, a device link, an opened link, comparing or a move), the
     * members list does not stand and no name field is open; null otherwise, and while locked.
     */
    private fun deletedVaultsPage(): GuardedContent? {
        if (!sharingOnShow() || sharingCovered() || membersStand() || renameOpen() != null) return null
        return listedContent()
    }

    /** The open list of recently deleted shared vaults of the content the Sharing page stands for; null while it is closed or the page does not stand. */
    internal fun deletedVaultsShown(): List<DeletedVaultView>? {
        if (!sharingOnShow()) return null
        val shown = listedContent() ?: return null
        return try {
            shown.state.deletedVaults
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            null
        }
    }

    /** What the content said when it did not open the list, while the Sharing page stands for the content it was said in. */
    internal fun deletedVaultsSaid(): String? {
        letGoDeletedVaultsOffPage()
        return deletedSaidHeld?.second
    }

    /** Whether this device may restore a deleted shared vault, as Android offers Restore: the content's server is not stopped. */
    internal fun deletedVaultsRestoreOffered(): Boolean {
        val shown = listedContent() ?: return false
        return try {
            IphoneVaultRows.canAdd(shown.state)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            false
        }
    }

    /**
     * The press that reads the shared vaults this account deleted recently: the content reads them once
     * ([VaultContent.openDeletedVaults]), marked as the page's one ask. Only where the Sharing page is the page drawn
     * ([deletedVaultsPage]), it stands alone and nothing is busy ([sharingAlone]), no ask of the page runs and the list is
     * closed; otherwise nothing is launched and null is answered. The answer is taken, and handed to [after], only while
     * the page still stands as it was asked: what a failed or not-done answer says is held for the list's line; a
     * contained fault is said above the screen.
     */
    internal fun openDeletedVaultsAnswering(after: (ActionResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = deletedVaultsPage() ?: return null
        if (sharingAlone() !== shown) return null
        if (deletedVaultsShown() != null) return null
        val asked = SharingAsk(shown, false)
        sharingAsk = asked
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.openDeletedVaults()
                    if (sharingAskHolds(asked)) {
                        deletedSaidHeld = when {
                            r === Contained.FAILED -> null.also { fault(null) }
                            r is ActionResult.Failed -> shown to r.message
                            r is ActionResult.NotDone -> r.message?.let { shown to it }
                            else -> null
                        }
                        after(r)
                    }
                } finally {
                    if (sharingAsk === asked) sharingAsk = null
                }
            }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
    }

    /**
     * Back on the open list of recently deleted shared vaults: the content closes it ([VaultContent.closeDeletedVaults]),
     * only where the Sharing page is the page drawn ([deletedVaultsPage]) and the list is open. As on Android, it is not
     * held back by an answer the page awaits.
     */
    internal fun closeDeletedVaultsOnSharing() {
        val shown = deletedVaultsPage() ?: return
        if (deletedVaultsShown() == null) return
        shown.closeDeletedVaults()
    }

    /**
     * Restore on the open list of recently deleted shared vaults: the engine is handed the entry the list holds for
     * [vaultId] now, that very object ([SharedVaultsApi.restoreDeletedVault]), once, by the road of every account's action
     * ([sharingRun]). Only where the Sharing page is the page drawn ([deletedVaultsPage]), it stands alone and nothing is
     * busy ([sharingAlone]), no ask of the page runs, this device may save ([deletedVaultsRestoreOffered]) and the list
     * holds [vaultId]; otherwise nothing is launched and null is answered.
     */
    internal fun restoreDeletedVaultAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (sharingAsking()) return null
        val shown = deletedVaultsPage() ?: return null
        if (sharingAlone() !== shown) return null
        if (!deletedVaultsRestoreOffered()) return null
        val vault = deletedVaultsShown()?.firstOrNull { it.vaultId == vaultId } ?: return null
        return sharingRun(shown, false, { vaults.restoreDeletedVault(vault) }, after)
    }

    /**
     * What the model holds for the list of recently deleted shared vaults (what the content said when it did not open
     * it) goes once the Sharing page no longer stands for the content it was said in. The list itself stays as the
     * content holds it, as Android leaves it open when the person leaves the page; one ask of the page runs at a time
     * through the page's own mark, which the page's way back lets go.
     */
    private fun letGoDeletedVaultsOffPage() {
        val held = deletedSaidHeld ?: return
        if (sharingOnShow() && held.first === sharingFor) return
        deletedSaidHeld = null
    }

    /** The number of the opening of the move's page on show; null while none stands. */
    private var moveNumberHeld: Long? = null

    /** The vault the opening's number was given for. */
    private var moveNumberedFor: String? = null

    /** The last number given to an opening of the move's page; never given twice in this model's life. */
    private var moveCounted = 0L

    /**
     * The move asked from the move's page that runs now, whichever opening it was asked in: one at a time. It belongs to
     * the job, not to the opening: set when the job is launched and taken off only when that job has ended, so the page
     * stepping aside and coming back, a lock or a new number never lets a second move or a Close through while the
     * engine has not yet marked its own run. Null while none runs.
     */
    private var moveRun: Job? = null

    /** True while a move asked from the move's page runs ([moveRun]); its change redraws what the run drew off. */
    private val moveRunOutFlow = MutableStateFlow(false)

    /** Whether a move asked from the move's page runs: read-only; a change is a redraw where no snapshot follows. */
    val moveRunOut: StateFlow<Boolean> get() = moveRunOutFlow

    /**
     * The answer of a move asked from the move's page that left neither a stop nor a finish on the screen and came while
     * that page did not stand: kept by the vault the move was asked for, never by an opening's number, and said once
     * when the move's page next stands for that vault ([moveNumber]). It goes unsaid at a lock, once the vault is not
     * open or is another account's, when the page stands for another vault, and when a new move of that vault is asked.
     * Null while none is kept.
     */
    private var moveAnswerHeld: MoveAnswerHeld? = null

    /** A move's answer kept for its page: the vault, the vault's opening and account it came in, and what is said. */
    private class MoveAnswerHeld(val vaultId: String, val opening: Int?, val account: String?, val result: VaultActionResult, val words: Words)

    /** The number of the opening of the move's page as last given, without looking again; null for none. */
    internal val moveNumberNow: Long? get() = moveNumberHeld

    /**
     * The number of the opening of the move's page that stands now ([IphoneMoveRows.shows]): a new number whenever the
     * page comes to stand where none stood, or stands for another vault than before; kept while it stands. Where the page
     * no longer stands, the opening is let go ([letGoMoveEverything]) and null is answered; where the vault is not open
     * either, a move's answer kept for the page goes too. A new number is where the page's coming back is noticed, by
     * whatever looks first (the model's subscription or the rows): a move's answer kept for that vault is said there
     * ([sayHeldMoveAnswer]), with no further snapshot needed.
     */
    internal fun moveNumber(): Long? {
        val s = snapshotOrNull()
        val screen = s?.account?.moving
        if (s == null || screen == null || !IphoneMoveRows.shows(placeOf(s), s)) {
            letGoMoveEverything()
            if (s != null && s.phase != AppPhase.UNLOCKED) moveAnswerHeld = null
            return null
        }
        val vaultId = screen.vault.vaultId
        val held = moveNumberHeld
        if (held != null && moveNumberedFor == vaultId) return held
        moveNumberedFor = vaultId
        val number = ++moveCounted
        moveNumberHeld = number
        sayHeldMoveAnswer(s, screen)
        return number
    }

    /**
     * The move's page stands as a new opening of [screen]'s vault in [s]: a move's answer kept for that vault is said
     * above it, once, and let go; kept for another vault, or in an earlier opening of the vault or another account's, it
     * is let go unsaid. Where the screen now shows a stop or a finish of its own, that says it, and nothing more is said.
     */
    private fun sayHeldMoveAnswer(s: AppSnapshot, screen: io.silencelen.andvari.core.app.MoveEverythingScreen) {
        val held = moveAnswerHeld ?: return
        moveAnswerHeld = null
        if (held.vaultId != screen.vault.vaultId || held.account != accountKey(s) || held.opening != followOpening(s)) return
        if (screen.stopped != null || screen.finished != null) return
        saidFlow.value = Said(placeOf(s), held.result, held.words, journey = journeyOf(s))
    }

    /** Whether a move asked from the move's page runs now while that page stands, under whichever opening. */
    internal fun moveAsking(): Boolean = moveRun != null && moveNumber() != null

    /** Whether a move asked from the move's page runs now, its page standing or not. */
    internal fun moveRuns(): Boolean = moveRun != null

    /** The opening's number and the vault it was given for go together; a move that runs keeps its own mark ([moveRun]). */
    private fun letGoMoveEverything() {
        moveNumberHeld = null
        moveNumberedFor = null
    }

    /** The move's screen of now, where its page stands as the opening [number] and nothing is busy; null otherwise. */
    private fun movePageNow(number: Long): io.silencelen.andvari.core.app.MoveEverythingScreen? {
        val s = snapshotOrNull() ?: return null
        if (s.busy) return null
        val screen = s.account?.moving ?: return null
        if (moveNumber() != number) return null
        return screen
    }

    /**
     * Move everything to a new vault, from the Sharing page: the engine opens the move for the row that stands for
     * [vaultId] at the tap, as [vaultEndAnswering] asks it, only while that row offers it
     * ([IphoneSharingRows.moveEverythingOffered]), the members list does not stand, no name field is open and no move
     * asked from the move's page runs ([moveRun]).
     */
    internal fun openMoveEverythingAnswering(vaultId: String, after: (VaultActionResult) -> Unit): Job? {
        if (moveRun != null || membersStand() || renameOpen() != null) return null
        return vaultEndAnswering(vaultId, IphoneSharingRows::moveEverythingOffered, after) { vaults.openMoveEverything(it) }
    }

    /**
     * Close on the move's page: the engine closes it, only for the opening [number] and while no move runs, neither the
     * engine's own run nor one asked from the page ([moveRun]). The opening's number goes at once, so that a new opening
     * gets a new one even where nothing was read between.
     */
    internal fun closeMoveEverythingOnPage(number: Long) {
        val screen = movePageNow(number) ?: return
        if (screen.running || moveRun != null) return
        act { vaults.closeMoveEverything() }
        letGoMoveEverything()
    }

    /**
     * The main way on of the move's page, for the opening [number]: the name sent is the stop's own after a stop, else
     * [name] trimmed, and a blank one runs nothing, as on Android. Where the engine offers ticks, each member LISTED now
     * whose tick differs from [ticks] (the user ids the form held ticked at the tap) and who can be added is ticked or
     * cleared, the screen is read afresh, and the move runs only when its ticked members are exactly [ticks]; otherwise
     * nothing runs and the stale answer's words are said. Where ticks are not offered [ticks] is not read. One move at a
     * time ([moveRun]). What the engine answers is shown by the screen's own stop or finish, whenever its page stands
     * again; an answer that left neither is said above the screen where the move's page stands for that vault at the
     * answer, in the opening it was asked in or a later one, and is kept for the page's next standing where it does not
     * stand ([moveAnswerWords]). [after] is called only while the opening it was asked in still stands, read afresh at
     * the answer: a page that stepped aside meanwhile came back as a new opening.
     */
    internal fun moveEverythingAnswering(number: Long, name: String, ticks: Set<String>, after: (VaultActionResult) -> Unit): Job? {
        val screen = movePageNow(number) ?: return null
        if (moveRun != null || screen.running || screen.finished != null) return null
        val stop = screen.stopped
        if (stop == null && name.isBlank()) return null
        val sent = stop?.toVaultName ?: name.trim()
        val vaultId = screen.vault.vaultId
        if (screen.ticksOffered) {
            val listed = screen.members
            for (i in 0 until minOf(listed.size, MOVE_TICK_BOUND)) {
                val now = movePageNow(number) ?: break
                val m = now.members.firstOrNull { it.userId == listed[i].userId } ?: continue
                val wanted = m.userId in ticks
                if (m.ticked != wanted && m.canBeAdded) act { vaults.tickMember(now, m, wanted) }
            }
        }
        val fresh = movePageNow(number)
        val holds = fresh != null && fresh.vault.vaultId == vaultId && !fresh.running && fresh.finished == null &&
            (fresh.stopped?.toVaultName ?: sent) == sent &&
            (!fresh.ticksOffered || fresh.members.filter { it.ticked }.mapTo(HashSet()) { it.userId } == ticks)
        if (fresh == null || !holds) {
            val s = snapshotOrNull() ?: return null
            wordsFor(VaultActionResult.STALE)?.let { saidFlow.value = Said(placeOf(s), VaultActionResult.STALE, it, journey = journeyOf(s)) }
            return null
        }
        // A new move of the vault: an answer kept from its earlier one is not said over it.
        if (moveAnswerHeld?.vaultId == vaultId) moveAnswerHeld = null
        val job = runSaying({ vaults.moveEverything(fresh, sent) }, { r -> moveAnswerWords(number, vaultId, r) }) { r ->
            if (moveNumber() == number) after(r)
        }
        // The mark goes only when the job has ended; a job that ended already takes it off at once.
        moveRun = job
        moveRunOutFlow.value = true
        job.invokeOnCompletion {
            if (moveRun === job) {
                moveRun = null
                moveRunOutFlow.value = false
            }
        }
        return job
    }

    /**
     * What is said now of [r], the answer of the move of [vaultId] asked in the opening [number]: its words where the
     * move's page stands for that vault, as that opening or a later one; nothing where it stands for another vault. Where
     * the page does not stand while the vault is open, the words are kept for the page's next standing
     * ([moveAnswerHeld]) and nothing is said now. An answer the screen shows by its own stop or finish has no words.
     */
    private fun moveAnswerWords(number: Long, vaultId: String, r: VaultActionResult): Words? {
        val words = movedWords(r) ?: return null
        val now = moveNumber()
        if (now != null) return if (now == number || moveNumberedFor == vaultId) words else null
        val s = snapshotOrNull() ?: return null
        if (s.phase != AppPhase.UNLOCKED) return null
        moveAnswerHeld = MoveAnswerHeld(vaultId, followOpening(s), accountKey(s), r, words)
        return null
    }

    /** The words of a move's answer: none where the screen shows it by its own stop or finish. */
    private fun movedWords(r: VaultActionResult): Words? {
        val now = snapshotOrNull()?.account?.moving
        if (now != null && (now.stopped != null || now.finished != null)) return null
        return wordsFor(r)
    }

    /**
     * One of a shared vault's ends on the Sharing page: the engine is asked with the vault's row that stands in the
     * snapshot now for [vaultId], that very object, once, by the road of every account's action ([sharingRun]). Only
     * where the page stands alone and nothing is busy ([sharingAlone]), no ask of the page runs for this content, such a
     * row stands and [offered] still holds on it; where the vault went, or the role or the state changed so that the
     * press is no longer offered, nothing is launched and null is answered. No question comes first here, as on Android;
     * a leave comes here only from the yes of its own question ([confirmLeaveVaultAnswering]).
     */
    private fun vaultEndAnswering(
        vaultId: String,
        offered: (SharedVaultRow) -> Boolean,
        after: (VaultActionResult) -> Unit,
        ask: suspend AppApi.(SharedVaultRow) -> VaultActionResult,
    ): Job? {
        if (sharingAsking()) return null
        val shown = sharingAlone() ?: return null
        val standing = try {
            api.snapshot.account?.vaults.orEmpty()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        val row = standing.firstOrNull { it.vaultId == vaultId } ?: return null
        if (!offered(row)) return null
        return sharingRun(shown, false, { ask(row) }, after)
    }

    /**
     * Run an ask of the Sharing page asked in [shown]: by the road of every account's action ([runSaying], said as [run]
     * says it), marked as the page's one ask ([sharingAsk]). The answer is said, and handed to [after], only while the
     * page still stands as it was asked ([sharingAskHolds]); a late one is not handed to [after], and is said only as the
     * shared road says it: nothing after the way back or a new content, and, after a lock and a new opening of the same
     * account, an answer that was not done is said with the lock's line ([saidInLaterOpening]). The mark is let go when
     * the work ends, whatever the end; one asked in a content that went holds nothing.
     */
    private fun sharingRun(shown: GuardedContent, create: Boolean, intent: suspend AppApi.() -> VaultActionResult, after: (VaultActionResult) -> Unit): Job {
        val asked = SharingAsk(shown, create)
        sharingAsk = asked
        val job = try {
            runSaying(intent, { r -> if (sharingAskHolds(asked)) wordsFor(r) else null }) { r ->
                if (sharingAskHolds(asked)) after(r)
            }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
        job.invokeOnCompletion { if (sharingAsk === asked) sharingAsk = null }
        return job
    }

    /**
     * As [sharingRun], for an ask whose answer is a [PlainResult]: marked as the page's one ask, said and handed to
     * [after] only while the page still stands as it was asked. [ended] sees every answer, the page gone or not.
     */
    private fun sharingPlainRun(shown: GuardedContent, intent: suspend AppApi.() -> PlainResult, ended: (PlainResult) -> Unit, after: (PlainResult) -> Unit): Job {
        val asked = SharingAsk(shown, false)
        sharingAsk = asked
        val job = try {
            runSaying(intent, { r -> if (sharingAskHolds(asked)) wordsFor(r) else null }) { r ->
                ended(r)
                if (sharingAskHolds(asked)) after(r)
            }
        } catch (t: Throwable) {
            if (sharingAsk === asked) sharingAsk = null
            throw t
        }
        job.invokeOnCompletion { if (sharingAsk === asked) sharingAsk = null }
        return job
    }

    /**
     * A vault's choice on the import's page: the engine plans the import again for [vaultId], once
     * ([VaultContent.setImportVault]), only where the import is open, not busy, and offers that vault; otherwise nothing
     * is launched and null is answered. The answer sets nothing here and is handed to [after].
     */
    internal fun setImportVaultAnswering(vaultId: String, after: (ActionResult) -> Unit): Job? {
        val (shown, view) = importOpen() ?: return null
        if (view.busy || view.vaultChoices.none { it.vaultId == vaultId }) return null
        return importAsk(shown, after) { it.setImportVault(vaultId) }
    }

    /**
     * The import's run on its page: the engine sends the planned items, once ([VaultContent.confirmImport]), only where
     * the page offers its run enabled ([IphoneImportRows.canRun], [IphoneImportRows.runEnabled]); otherwise nothing is
     * launched and null is answered. The answer sets nothing here and is handed to [after].
     */
    internal fun confirmImportAnswering(after: (ActionResult) -> Unit): Job? {
        val (shown, view) = importOpen() ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (!IphoneImportRows.canRun(view) || !IphoneImportRows.runEnabled(state, view)) return null
        return importAsk(shown, after) { it.confirmImport() }
    }

    /** One ask of the import's page on [shown], while no other runs; a contained fault is said above the screen. */
    private fun importAsk(shown: GuardedContent, after: (ActionResult) -> Unit, ask: suspend (GuardedContent) -> ActionResult): Job? {
        importAsking = shown
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = ask(shown)
                    if (r === Contained.FAILED) fault(null)
                    after(r)
                } finally {
                    if (importAsking === shown) importAsking = null
                }
            }
        } catch (t: Throwable) {
            if (importAsking === shown) importAsking = null
            throw t
        }
    }

    /**
     * Cancel or Close on the import's page: the engine closes the import ([VaultContent.closeImport]), only where it is
     * open, not busy, and no ask of the page runs; otherwise nothing is asked.
     */
    internal fun closeImport() {
        val (shown, view) = importOpen() ?: return
        if (view.busy) return
        shown.closeImport()
    }

    /** One opening of the import's first page, for [content]: a later opening is another one, even for the same content. */
    private class ImportSourcePage(val content: GuardedContent) {
        /** Whether the export steps are open; closed at every opening. */
        var helpOpen = false

        /** The page's answer line: the engine's message, or why the chosen file was not handed; null where none. */
        var said: IphoneText? = null
    }

    /** The import's first page, while it stands for the content it was opened for; null while the list stands. */
    private var importSource: ImportSourcePage? = null

    /** The content a chosen file is handed to, while that runs; null otherwise. */
    private var importSourceAsking: GuardedContent? = null

    /**
     * Import, from its press in Settings' first section: the import's first page stands over Settings inside its sheet,
     * or in place of the list where no Settings stands, for the content handed now, its export steps closed and no answer
     * line. The vault's list draws no press for it. Only while
     * the list or Settings stands (no item's page, no editor, no new item's editor, no Trash held or being opened, no
     * Password health page) where something can be saved ([IphoneVaultRows.canAdd]), no import is open, no ask stands
     * ([askStands]) and neither the engine nor the content is busy; otherwise nothing changes. Over Settings, Settings'
     * questions close ([shutSettingsAsks]), as under every page drawn over it. Nothing is asked of the engine.
     */
    internal fun openImportSource() {
        val shown = listedContent() ?: return
        if (itemFlow.value != null || adding != null || trashOpening != null || healthFor != null || askStands()) return
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        if (state.trash != null || state.csvImport != null || state.busy || appBusy() || !IphoneVaultRows.canAdd(state)) return
        shutVaultForgetServerAsk()
        closeRemoveAskUnderCover()
        if (settingsOnShow()) shutSettingsAsks()
        letGoHeldAsk()
        importSource = ImportSourcePage(shown)
    }

    /** The first page's way back, or Cancel: the list stands again as it was, and the page's answer line goes with it. */
    internal fun closeImportSource() {
        importSource = null
    }

    /** Whether the import's first page stands: opened for the content handed now. */
    internal fun importSourceOnShow(): Boolean = importSourceIn() != null

    /** The opening of the first page on show, while it stands for the content handed now; null otherwise. */
    private fun importSourceIn(): ImportSourcePage? {
        val page = importSource ?: return null
        return if (page.content === listedContent()) page else null
    }

    /** Whether the export steps are open on the first page on show. */
    internal val importHelpOpen: Boolean get() = importSourceIn()?.helpOpen == true

    /** The answer line of the first page on show; null where none. */
    internal val importSourceSaid: IphoneText? get() = importSourceIn()?.said

    /** The press that opens and hides the export steps, only while the first page stands. */
    internal fun toggleImportHelp() {
        val page = importSourceIn() ?: return
        page.helpOpen = !page.helpOpen
    }

    /**
     * A file chosen on the import's first page, read whole: the engine reads it and plans its import, once
     * ([VaultContent.importCsv]), only while that page stands and no other file chosen there is being handed; otherwise
     * nothing is launched, null is answered and [bytes] are overwritten with zeros before this returns. The page's answer
     * line goes at once. The page is looked at again where the launched work starts: gone by then, the engine is asked
     * nothing. The array holds only zeros once the work ended, whatever its end. The answer is handed to [after], and
     * taken only while that same opening of the page still stands ([importSourceAnswered]).
     */
    internal fun importCsvAnswering(bytes: ByteArray, after: (ActionResult) -> Unit): Job? {
        var handed = false
        try {
            val page = importSourceIn() ?: return null
            val shown = page.content
            if (importSourceAsking === shown) return null
            page.said = null
            importSourceAsking = shown
            val job = try {
                scope.launchOvertakable(onFault = { if (importSourceIn() === page) fault(null) }) {
                    try {
                        if (importSourceIn() !== page) return@launchOvertakable
                        val r = shown.importCsv(bytes)
                        importSourceAnswered(page, r)
                        after(r)
                    } finally {
                        bytes.fill(0)
                        if (importSourceAsking === shown) importSourceAsking = null
                    }
                }
            } catch (t: Throwable) {
                if (importSourceAsking === shown) importSourceAsking = null
                throw t
            }
            handed = true
            // A launch that never ran its block leaves the bytes and the mark too: both go when the job ends.
            job.invokeOnCompletion {
                bytes.fill(0)
                if (importSourceAsking === shown) importSourceAsking = null
            }
            return job
        } finally {
            if (!handed) bytes.fill(0)
        }
    }

    /**
     * The engine's answer [r] to a file of [page], as Android says it: taken only while that opening still stands. The
     * model's own contained failure is said once above the screen; a failure or a not-done with a message stands in the
     * page's answer line; a done lets the page go, so the import's own page follows and the list after it.
     */
    private fun importSourceAnswered(page: ImportSourcePage, r: ActionResult) {
        if (importSourceIn() !== page) return
        if (r === Contained.FAILED) {
            fault(null)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        when {
            r is ActionResult.Ok -> importSource = null
            !message.isNullOrEmpty() -> page.said = IphoneText.Plain(message)
        }
    }

    /**
     * The phone found the chosen file past the import's room ([CsvImport.MAX_BYTES]): the engine is asked nothing and the
     * first page's answer line says the most the import takes, while that page stands and no file is being handed.
     */
    internal fun importTooLarge() {
        val page = importSourceChoosing() ?: return
        page.said = IphoneText.ph(IphonePlaceholder.IMPORT_TOO_LARGE, IphoneItemRows.sizeText(CsvImport.MAX_BYTES.toLong()))
    }

    /** The phone could not read the chosen file: the not-read line on the first page, while it stands and no file is being handed. */
    internal fun importNotRead() {
        val page = importSourceChoosing() ?: return
        page.said = IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_NOT_READ)
    }

    /** The first page on show, while no file chosen there is being handed; null otherwise. */
    private fun importSourceChoosing(): ImportSourcePage? {
        val page = importSourceIn() ?: return null
        return if (importSourceAsking === page.content) null else page
    }

    /**
     * The Settings page goes, by its way back or because its content was let go: a plain sign-out question open on it
     * closes with it, so it can never stand undrawn and come back at its second step; a switch's question stays.
     */
    private fun shutSettingsSignOutAsk() {
        if (askKind == AskKind.SIGN_OUT && signOutAskOpen?.switching == false) closeAsks()
    }

    /**
     * The page the question "Forget this server" or "Forget the server at the new address" is drawn on while the vault
     * is open (Settings, or, for a stopped or damaged server's card and for a move to an address this device already
     * holds, any page of the open vault on which the card draws it) stops being the page drawn by a step of this model's own, which need
     * not hand a new snapshot to follow, or the content it was drawn over goes: the question closes now, so that it never
     * stands undrawn and comes back with its hold spent. Every caller runs with the vault open or leaving it; the
     * server-changed screen before sign-in, which draws both questions too, is never under one of these steps.
     */
    private fun shutVaultForgetServerAsk() {
        if (askKind == AskKind.FORGET_SERVER || askKind == AskKind.FORGET_OTHER_SERVER) closeAsks()
    }

    /** One opening of the Settings page: a later opening is another one, even for the same content; null while none stands. */
    private var backupOpening: Any? = null

    /** The answer line of the section Vault backup, for [backupOpening]; null where none. */
    private var backupSaidHeld: IphoneText? = null

    /** The content an opening of an export is awaited on, from a press of the section Vault backup; null otherwise. */
    private var exportAsking: GuardedContent? = null

    /** The answer line of the section Vault backup, while the Settings page of this opening stands; null otherwise. */
    internal val backupSaid: IphoneText? get() = if (settingsOnShow()) backupSaidHeld else null

    /** A new opening of the Settings page: the section's answer line of an earlier one goes. */
    private fun backupPageOpens() {
        backupOpening = Any()
        backupSaidHeld = null
    }

    /** The Settings page goes, by its way back: its answer line goes, and an answer that comes later says nothing. */
    private fun backupPageGoes() {
        backupOpening = null
        backupSaidHeld = null
    }

    /** The content goes (a lock, a new content, the model's close): the page's opening, its answer line and the mark go. */
    private fun letGoBackup() {
        backupPageGoes()
        exportAsking = null
        letGoExport()
    }

    /**
     * A press of the section Vault backup: the engine opens an export of [kind], once ([VaultContent.openExport]), only
     * while the Settings page stands, neither the engine nor the content is busy, no export is open
     * ([IphoneVaultRows.backupEnabled]) and no other opening is awaited; otherwise nothing is launched and null is
     * answered. Also, for a backup file only, from the question "Forget this server" while it offers one over the vault's
     * own page with nothing over it ([backupFromForgetQuestion]). The answer is said in the section's line, as Android
     * says it, only while the same opening of the page stands for the same content; it is handed to [after]. The
     * question "Forget this server" closes at the press, as the export stands over its page. The mark that refuses a
     * second ask goes when the work ends, whatever its end, and with the content.
     */
    internal fun openExportAnswering(kind: io.silencelen.andvari.core.app.ExportKind, after: (ActionResult) -> Unit): Job? {
        if (exportAsking != null) return null
        val fromSettings = settingsOnShow()
        if (!fromSettings && !backupFromForgetQuestion(kind)) return null
        val shown = listedContent() ?: return null
        val opening = (if (fromSettings) backupOpening else Any()) ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (!IphoneVaultRows.backupEnabled(appBusy(), state)) return null
        shutVaultForgetServerAsk()
        // The export's page is drawn over Settings with no new snapshot: its questions go at the press.
        shutSettingsAsks()
        exportAsking = shown
        val job = try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.openExport(kind)
                    backupAnswered(shown, opening, r)
                    after(r)
                } finally {
                    if (exportAsking === shown) exportAsking = null
                }
            }
        } catch (t: Throwable) {
            if (exportAsking === shown) exportAsking = null
            throw t
        }
        // A launch that never ran its block leaves the mark too: it goes when the job ends.
        job.invokeOnCompletion { if (exportAsking === shown) exportAsking = null }
        return job
    }

    /**
     * The engine's answer [r] to a press of the section, as Android's: the model's own contained failure is said once
     * above the screen; else a failure's or a not-done's message stands in the section's line, and anything else clears
     * it. Taken only while [opening] of the Settings page still stands for [shown].
     */
    private fun backupAnswered(shown: GuardedContent, opening: Any, r: ActionResult) {
        if (r === Contained.FAILED) {
            fault(null)
            return
        }
        if (backupOpening !== opening || listedContent() !== shown) return
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        backupSaidHeld = if (message.isNullOrEmpty()) null else IphoneText.Plain(message)
    }

    /** The export the content handed now holds open, with that content; null where none. */
    private fun exportOpen(): Pair<GuardedContent, io.silencelen.andvari.core.app.ExportView>? {
        val shown = listedContent() ?: return null
        val view = try {
            shown.state.exporting
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        } ?: return null
        return shown to view
    }

    /**
     * A vault's choice on the export's page: the engine includes [vaultId] or leaves it out ([VaultContent.setExportVault]),
     * only where an export is open, not busy, and lists that vault as one that is not the personal vault; otherwise
     * nothing is asked.
     */
    internal fun setExportVault(vaultId: String, included: Boolean) {
        val (shown, view) = exportOpen() ?: return
        if (view.busy || view.vaults.none { it.vaultId == vaultId && !it.personal }) return
        shown.setExportVault(vaultId, included)
    }

    /**
     * Cancel on the export's page: the engine closes the export ([VaultContent.closeExport]), only where it is open, not
     * busy and no file of it is being made. A file of it the phone still holds is let go ([letGoExport]).
     */
    internal fun closeExport() {
        val (shown, view) = exportOpen() ?: return
        if (view.busy || exportFileMaking) return
        shown.closeExport()
        exportOpeningNow()
    }

    /**
     * One opening of the export, in the content [shown], numbered [number] by the model. [file] is the mark of the one
     * file of it that is being made or is with the phone, null while none; [handed] is that file once it was handed.
     */
    private class ExportOpening(val shown: GuardedContent, val number: Int) {
        var file: Any? = null
        var handed: IphoneFile? = null
    }

    /** The export's opening the model follows; null while no export is open. */
    private var exportOpening: ExportOpening? = null

    /** How many openings of an export the model has numbered. */
    private var exportOpenings = 0

    /**
     * The number of the export's opening on show: the same while the same export stays open in the content handed now,
     * a number never given before once it was seen closed or the content changed. Null while none is open. An opening
     * that is gone is let go of here ([letGoExport]).
     */
    internal fun exportOpeningNow(): Int? {
        val open = exportOpen()
        val held = exportOpening
        if (held != null && (open == null || held.shown !== open.first)) letGoExport()
        if (open == null) return null
        val now = exportOpening ?: ExportOpening(open.first, ++exportOpenings).also { exportOpening = it }
        return now.number
    }

    /** A file of the export's opening is being made: not yet handed to the phone. */
    internal val exportFileMaking: Boolean get() = exportOpening.let { it != null && it.file != null && it.handed == null }

    /** A file of the export's opening is being made, or is with the phone and its end has not come. */
    internal val exportFileRuns: Boolean get() = exportOpening?.file != null

    /**
     * The export's opening goes (closed, a lock, a new content, the model's close): its file, if one is with the phone, is
     * let go as not saved ([IphoneFile.notSaved]), which leaves only zeros in its bytes. The opening goes first, so that
     * this end tells the engine nothing.
     */
    private fun letGoExport() {
        val held = exportOpening ?: return
        exportOpening = null
        val file = held.handed
        held.file = null
        held.handed = null
        file?.notSaved()
    }

    /**
     * The save press of a CSV export: the engine makes the file once ([VaultContent.csvFile]) with [acknowledged] as the
     * cells' tick and [plaintextAcknowledged] as the plain-text warning's tick (without it the engine makes nothing), only
     * for the opening [opening] of a CSV export that stands, is not busy and has no file being made or with the phone;
     * otherwise nothing is launched and null is answered. A null file hands nothing and tells nothing (the view says why).
     * A file made while the same opening still stands goes to [after] once, with the engine's name; its end is told to the
     * engine once ([exportFileEnded]). A file not handed has its bytes zeroed.
     */
    internal fun exportCsvAnswering(acknowledged: Boolean, plaintextAcknowledged: Boolean, opening: Int, after: (IphoneFile) -> Unit): Job? =
        exportFileAnswering(io.silencelen.andvari.core.app.ExportKind.CSV, opening, after) { shown -> shown.csvFile(acknowledged, plaintextAcknowledged) }

    /**
     * The file of an export of [kind], made once by [make] in the content on show, for the opening [opening] of such an
     * export that stands, is not busy and has no file being made or with the phone; otherwise nothing is launched and
     * null is answered. A null file hands nothing and tells nothing (the view says why). A file made while the same
     * opening still stands goes to [after] once, with the engine's name; its end is told to the engine once
     * ([exportFileEnded]). A file not handed has its bytes zeroed.
     */
    private fun exportFileAnswering(
        kind: io.silencelen.andvari.core.app.ExportKind,
        opening: Int,
        after: (IphoneFile) -> Unit,
        make: suspend (GuardedContent) -> io.silencelen.andvari.core.app.ExportFile?,
    ): Job? {
        if (exportOpeningNow() != opening) return null
        val held = exportOpening ?: return null
        val (shown, view) = exportOpen() ?: return null
        if (held.file != null || view.kind != kind || view.busy) return null
        val mark = Any()
        held.file = mark
        val job = try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                var made: io.silencelen.andvari.core.app.ExportFile? = null
                var handed = false
                try {
                    if (exportStands(held, mark)) made = make(shown)
                    val got = made
                    if (got != null && exportStands(held, mark)) {
                        val file = IphoneFile(got.bytes, got.fileName) { end -> exportFileEnded(held, mark, end) }
                        held.handed = file
                        handed = true
                        after(file)
                    }
                } finally {
                    if (!handed) {
                        made?.bytes?.fill(0)
                        if (held.file === mark) held.file = null
                    }
                }
            }
        } catch (t: Throwable) {
            if (held.file === mark && held.handed == null) held.file = null
            throw t
        }
        // A launch that never ran its block leaves the mark too: it goes when the job ends.
        job.invokeOnCompletion { if (held.file === mark && held.handed == null) held.file = null }
        return job
    }

    /** The opening [held] still stands for the content handed now, and [mark] is still its file. */
    private fun exportStands(held: ExportOpening, mark: Any): Boolean =
        !closed && held.file === mark && exportOpeningNow() == held.number && exportOpening === held

    /**
     * What became of the file [mark] of the opening [held], told by the file once: saved under a name tells the engine
     * [VaultContent.exportSaved] with that name and no folder (the phone names none, as Android's picker does); not saved
     * tells [VaultContent.exportNotSaved] with nothing written. Only while that opening still stands for the content
     * handed now; otherwise the engine is told nothing. Either way the opening may make another file.
     */
    private fun exportFileEnded(held: ExportOpening, mark: Any, end: IphoneFileEnd) {
        if (held.file !== mark) return
        val stands = exportStands(held, mark)
        held.file = null
        held.handed = null
        if (!stands) return
        when (end) {
            is IphoneFileEnd.Saved -> held.shown.exportSaved(end.name, "")
            IphoneFileEnd.NotSaved -> held.shown.exportNotSaved(false)
        }
    }

    /**
     * A backup's tick for attached files: the engine puts them in or leaves them out ([VaultContent.setExportAttachments]),
     * only where a backup's export is open and not busy, and the copy is not stopped at a jump of the server's counter
     * (the tick is not drawn then, as on Android); otherwise nothing is asked. The engine holds the value.
     */
    internal fun setExportAttachments(include: Boolean) {
        val (shown, view) = exportOpen() ?: return
        if (view.busy || view.kind != io.silencelen.andvari.core.app.ExportKind.BACKUP || exportCopyStopped()) return
        shown.setExportAttachments(include)
    }

    /** The open account's copy is stopped at a jump of the server's counter, as the engine's snapshot says. */
    private fun exportCopyStopped(): Boolean = snapshots.value.account?.restoredStop?.isNotEmpty() == true

    /**
     * The save press of a backup: the file is made by the road of every export file ([exportFileAnswering]). The two
     * character arrays are made from [passphrase] and [confirm] exactly as typed only once the making starts, handed to
     * the engine once ([VaultContent.backupFileChars], which zeroes them), and zeroed here as well when the call ends,
     * whatever happened. Neither the texts nor the arrays are kept by the model.
     */
    internal fun exportBackupAnswering(passphrase: String, confirm: String, opening: Int, after: (IphoneFile) -> Unit): Job? =
        exportFileAnswering(io.silencelen.andvari.core.app.ExportKind.BACKUP, opening, after) { shown ->
            val typed = passphrase.toCharArray()
            val again = confirm.toCharArray()
            try {
                shown.backupFileChars(typed, again)
            } finally {
                typed.fill(Char(0))
                again.fill(Char(0))
            }
        }

    /** The mark of the deletion's open asked from Settings' card Delete account, while it is awaited; null otherwise. */
    private var deletionOpenAsking: Any? = null

    /** Whether an open of the deletion asked from Settings' card is awaited. */
    internal val deletionOpenAwaited: Boolean get() = deletionOpenAsking != null

    /** The mark of an awaited open goes: at a lock, with a new content and at the model's close. */
    private fun letGoDeletionOpen() {
        deletionOpenAsking = null
        deletionCodeAsked = false
    }

    /**
     * The press of Settings' card Delete account: the engine opens the deletion, once
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.openDeletion]), by [runIn] with the deletion's section, as
     * Android asks it. Only while the Settings page stands, the card is offered and closed, neither the engine nor the
     * content is busy and no other open is awaited; otherwise nothing is launched and null is answered. The mark that
     * refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun openDeletionAnswering(after: (PlainResult) -> Unit): Job? {
        if (deletionOpenAsking != null || !settingsOnShow()) return null
        val shown = listedContent() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.deletion != null || !IphoneDeletionRows.offered(account)) return null
        val contentBusy = try {
            shown.state.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (!IphoneDeletionRows.openEnabled(appBusy(), contentBusy, false)) return null
        val mark = Any()
        deletionOpenAsking = mark
        val job = try {
            runIn(SaidSection.DELETION, { settings.openDeletion() }, after = after)
        } catch (t: Throwable) {
            if (deletionOpenAsking === mark) deletionOpenAsking = null
            throw t
        }
        job.invokeOnCompletion { if (deletionOpenAsking === mark) deletionOpenAsking = null }
        return job
    }

    /**
     * Close on Settings' card Delete account: the engine closes the deletion, as Android's Close does, and the code
     * field asked by an answer goes with the card, and so does its forget question ([keepUnknownDeletion]). Nothing while
     * the deletion is under way ([deletionUnderWay]).
     */
    internal fun closeDeletion() {
        if (deletionAsking != null) return
        deletionCodeAsked = false
        keepUnknownDeletion()
        act { settings.closeDeletion() }
    }

    /** The mark of the deletion asked by the card's delete press, from the press until its answer was taken; null otherwise. */
    private var deletionAsking: Any? = null

    /**
     * The deletion asked by the card's delete press is under way, from the press until its answer was taken. Meanwhile
     * the Settings page stays in view: its way back is held ([closeSettings] does nothing), Close is held
     * ([closeDeletion] does nothing) and no second deletion is asked. This is the one page whose way back is held,
     * because a deletion that runs, or tries again by itself, out of sight could race what the person saves meanwhile.
     */
    internal val deletionUnderWay: Boolean get() = deletionAsking != null

    /**
     * The server asked for the two-step code ([DeletionResult.CODE_NEEDED] or [DeletionResult.WRONG_CODE]): the card's
     * code field stands from then on, as on Android, until Close, a lock, a new content or the model's close.
     */
    internal var deletionCodeAsked = false
        private set

    /** The card's code field stands for [plan]: the plan needs the code, or an answer asked for it. */
    internal fun deletionCodeDrawn(plan: DeletionPlan): Boolean = plan.codeNeeded || deletionCodeAsked

    /**
     * The card can be acted on now, read from what stands: the Settings page is on show for the content handed now with
     * no other page over it (an import, an export, an item's page, an editor, the Trash, Password health, the Sharing
     * page, the import's first page, a screen of the account), the card is offered, and neither the engine nor the
     * content is busy. A fault reading the content answers false.
     */
    private fun deletionCardFree(s: AppSnapshot, account: AccountSnapshot): Boolean {
        if (!settingsOnShow() || !IphoneVaultRows.shows(placeOf(s), s) || !IphoneDeletionRows.offered(account)) return false
        if (sharingOnShow() || importSourceOnShow()) return false
        val shown = listedContent() ?: return false
        return try {
            val state = shown.state
            !state.busy && !appBusy() && state.csvImport == null && state.exporting == null && state.trash == null &&
                !(state.health != null && healthOnShow()) && itemOnShowDetail() == null && addingOnShow() == null
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            false
        }
    }

    /**
     * The card's delete press: the account's deletion, asked once, as Android's press asks it. Only while all of this
     * holds now, read from what stands and not from what the press was drawn with: no deletion and no other of the
     * person's ends is under way; the card is free ([deletionCardFree]); the deletion screen stands with a plan that can
     * proceed; it is not retrying and its outcome is not unknown; the address typed is the account's as Android compares
     * them ([IphoneDeletionRows.typedEmailMatches]); [password] is not empty; and while the code field stands
     * ([deletionCodeDrawn]) [code] is not blank. An address that is not the account's asks nothing and sends nothing,
     * and says [DeletionResult.EMAIL_MISMATCH] in the deletion's section, as the server's answer would. Otherwise nothing
     * is launched and null is answered.
     *
     * The ask is the model's own deletion ([deleteAccount]: the person's own end of the session, by [runEndJob], said
     * with [deletionWords], answered to [deletionAnswered]) with the screen standing now, the address as typed,
     * [password], and [code] only while the code field stands (else null). An answer of [DeletionResult.CODE_NEEDED] or
     * [DeletionResult.WRONG_CODE] draws the code field from then on; then [after] gets the answer. The mark of
     * [deletionUnderWay] goes once the answer was taken, or when the work ends without one.
     */
    internal fun deleteAccountAnswering(typedEmail: String, password: String, code: String?, after: (DeletionResult) -> Unit): Job? {
        if (deletionAsking != null || endUnderWay) return null
        val s = snapshotOrNull() ?: return null
        val account = s.account ?: return null
        val screen = account.deletion ?: return null
        val plan = screen.plan ?: return null
        if (!plan.canProceed || screen.retrying || screen.outcomeUnknown) return null
        if (!deletionCardFree(s, account)) return null
        if (!IphoneDeletionRows.typedEmailMatches(screen.email, typedEmail)) {
            val words = deletionWords(DeletionResult.EMAIL_MISMATCH) ?: return null
            saidFlow.value = Said(placeOf(s), DeletionResult.EMAIL_MISMATCH, words, SaidSection.DELETION, journey = journeyOf(s))
            return null
        }
        val codeDrawn = deletionCodeDrawn(plan)
        if (password.isEmpty() || (codeDrawn && code.isNullOrBlank())) return null
        val sentCode = if (codeDrawn) code else null
        val mark = Any()
        deletionAsking = mark
        val job = try {
            runEndJob(true, SaidSection.DELETION, { settings.deleteAccount(screen, typedEmail, password, sentCode) }, { r -> deletionWords(r) }) { r ->
                if (r == DeletionResult.CODE_NEEDED || r == DeletionResult.WRONG_CODE) deletionCodeAsked = true
                deletionAnswered(r)
                if (deletionAsking === mark) deletionAsking = null
                after(r)
            }
        } catch (t: Throwable) {
            if (deletionAsking === mark) deletionAsking = null
            throw t
        }
        if (job == null) {
            if (deletionAsking === mark) deletionAsking = null
            return null
        }
        job.invokeOnCompletion { if (deletionAsking === mark) deletionAsking = null }
        return job
    }

    /**
     * The card's check after a deletion of unknown outcome: the engine asks the server whether the account still exists
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.checkDeletion]) with the screen standing now, once, by [runIn]
     * with the deletion's section, as Android's press asks it. Only while all of this holds now, read from what stands:
     * no ask of the card is awaited ([deletionUnderWay]) and none of the person's ends is under way; the deletion screen
     * stands and says its outcome is unknown; the card is free ([deletionCardFree]: Settings with nothing over it, and
     * neither the engine nor the content busy). Otherwise nothing is launched and null is answered. It never deletes.
     *
     * The ask holds the card's one mark, so the way back and Close are held as during a deletion; the mark goes once the
     * answer was taken, or when the work ends without one. The answer is said with [deletionCheckWords].
     */
    internal fun checkDeletionAnswering(after: (PlainResult) -> Unit): Job? {
        if (deletionAsking != null || endUnderWay) return null
        val s = snapshotOrNull() ?: return null
        val account = s.account ?: return null
        val screen = account.deletion ?: return null
        if (!screen.outcomeUnknown || !deletionCardFree(s, account)) return null
        val mark = Any()
        deletionAsking = mark
        val job = try {
            runIn(SaidSection.DELETION, { settings.checkDeletion(screen) }, { r -> deletionCheckWords(r) }) { r ->
                if (deletionAsking === mark) deletionAsking = null
                after(r)
            }
        } catch (t: Throwable) {
            if (deletionAsking === mark) deletionAsking = null
            throw t
        }
        job.invokeOnCompletion { if (deletionAsking === mark) deletionAsking = null }
        return job
    }

    /**
     * What the check answered, as Android chooses its words: done means the account is there and nothing was deleted;
     * [PlainResult.STALE] says nothing in the section (the session may have ended at the check, which cannot be told from
     * another end); every other result as the phone says it ([wordsFor]).
     */
    private fun deletionCheckWords(r: PlainResult): Words? = when {
        r.done -> Words.ph(IphonePlaceholder.DELETION_CHECKED_STILL_THERE)
        r == PlainResult.STALE -> null
        else -> wordsFor(r)
    }

    /** The mark of the devices screen's open asked from Settings' card Your devices, while it is awaited; null otherwise. */
    private var devicesAsking: Any? = null

    /** Whether an open of the devices screen asked from Settings' card is awaited. */
    internal val devicesOpenAwaited: Boolean get() = devicesAsking != null

    /** The mark of an awaited ask of the card and the devices' numbers go: at a lock, with a new content and at the model's close. */
    private fun letGoDevicesOpen() {
        devicesAsking = null
        deviceNumbers.clear()
        letGoDeviceLink()
    }

    /**
     * The press of Settings' card Your devices: the engine opens the devices screen, once
     * ([io.silencelen.andvari.core.app.DevicesApi.openDevices]), by [run], so that its answer is said where [run] says
     * one, as Android asks it. Only while the Settings page stands with nothing over it, the card is offered and closed,
     * neither the engine nor the content is busy and no other open is awaited; otherwise nothing is launched and null is
     * answered. The mark that refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new
     * content and at [close].
     */
    internal fun openDevicesAnswering(after: (PlainResult) -> Unit): Job? {
        if (devicesAsking != null) return null
        val (_, state) = settingsDrawn() ?: return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val account = s.account ?: return null
        if (account.devices != null || !IphoneDevicesRows.offered(account)) return null
        if (!IphoneDevicesRows.openEnabled(appBusy(), state.busy, false)) return null
        val mark = Any()
        devicesAsking = mark
        val job = try {
            run({ devices.openDevices() }, after)
        } catch (t: Throwable) {
            if (devicesAsking === mark) devicesAsking = null
            throw t
        }
        job.invokeOnCompletion { if (devicesAsking === mark) devicesAsking = null }
        return job
    }

    /**
     * Try again on the first notice that old data is still on this device, or on Settings' note of it: the engine
     * deletes the old stores once more ([AppApi.retryOldDataRemoval]) for the notice the snapshot holds now, as a plain
     * act, as Android's press calls it. Only while the engine is not busy and either the notice stands (the person is
     * still to be told, [io.silencelen.andvari.core.app.OldDataLeft.tellNow]: it is drawn above every screen) or the
     * Settings page stands with nothing over it and the snapshot holds old stores the person was told of already (the
     * note is drawn); otherwise nothing is asked.
     */
    internal fun retryOldData() {
        val s = snapshotOrNull() ?: return
        val old = s.oldData ?: return
        if (s.busy) return
        if (!old.tellNow) {
            settingsDrawn() ?: return
            if (!IphoneVaultRows.shows(placeOf(s), s)) return
        }
        act { retryOldDataRemoval(old) }
    }

    /** The notice of old data the engine took the person's Continue for: no second Continue is passed on for it. */
    private var oldDataAcknowledged: io.silencelen.andvari.core.app.OldDataLeft? = null

    /**
     * Continue on the first notice that old data is still on this device: the engine is told the person was told
     * ([AppApi.acknowledgeOldData]) of the notice the snapshot holds now, as a plain act, as Android's press calls it.
     * Only while that notice stands (the person is still to be told), it was not passed on already and the engine is not
     * busy; otherwise nothing is asked.
     */
    internal fun acknowledgeOldData() {
        val s = snapshotOrNull() ?: return
        val old = s.oldData ?: return
        if (!old.tellNow || s.busy || old === oldDataAcknowledged) return
        act {
            acknowledgeOldData(old)
            oldDataAcknowledged = old
        }
    }

    /**
     * Close on Settings' card Your devices: the engine closes the devices screen, as Android's Close does. Only while the
     * Settings page stands with nothing over it, the screen is open and the engine is not busy, as the press is enabled;
     * otherwise nothing is asked.
     */
    internal fun closeDevices() {
        settingsDrawn() ?: return
        val s = snapshotOrNull() ?: return
        if (!IphoneVaultRows.shows(placeOf(s), s)) return
        if (s.account?.devices == null || appBusy()) return
        act { devices.closeDevices() }
    }

    /** The number of each device id seen on the devices screen, in the order the model first saw them stand. */
    private val deviceNumbers = ArrayList<Pair<String, Long>>()

    /** The last number given to a device id; never given twice in this model's life. */
    private var devicesCounted = 0L

    /**
     * The number of [row]'s device for the id of its press on Settings' card Your devices: every device of the screen
     * that stands now and has none gets the next number, in the screen's order, and [row]'s device too where it was
     * drawn from a screen that no longer stands; a device that no longer stands is forgotten. A press keeps meaning the
     * device it was drawn for, whatever place that device takes in a later list. The numbers go where the mark of the
     * card's ask goes: at a lock, with a new content and at [close].
     */
    internal fun deviceNumber(row: DeviceRow): Long {
        val standing = snapshotOrNull()?.account?.devices?.devices.orEmpty()
        deviceNumbers.removeAll { n -> n.first != row.deviceId && standing.none { it.deviceId == n.first } }
        for (d in standing + row) {
            if (deviceNumbers.none { it.first == d.deviceId }) deviceNumbers += d.deviceId to ++devicesCounted
        }
        return deviceNumbers.first { it.first == row.deviceId }.second
    }

    /**
     * Sign this device out on Settings' card Your devices: the engine signs out the device whose number is [number]
     * ([deviceNumber]) with the master [password]
     * ([io.silencelen.andvari.core.app.DevicesApi.revokeDevice]), once, by [run], so that its answer is said where the
     * open's is, as Android asks it. The row handed to the engine is the one of the screen that stands now. Only while
     * no ask of the card is awaited, the Settings page stands with nothing over it, the card is offered and open, a
     * device of that number stands and is not this device, the engine is not busy and the password is not empty;
     * otherwise nothing is launched and null is answered. Nothing here keeps the password. The card's one mark refuses
     * a second ask and goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun revokeDeviceAnswering(number: Long, password: String, after: (ProofResult) -> Unit): Job? {
        if (devicesAsking != null) return null
        settingsDrawn() ?: return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val account = s.account ?: return null
        if (!IphoneDevicesRows.offered(account)) return null
        val screen = account.devices ?: return null
        val id = deviceNumbers.firstOrNull { it.second == number }?.first ?: return null
        val row = screen.devices.firstOrNull { it.deviceId == id } ?: return null
        if (row.current) return null
        if (appBusy()) return null
        if (password.isEmpty()) return null
        val mark = Any()
        devicesAsking = mark
        val job = try {
            run({ devices.revokeDevice(row, password) }, after)
        } catch (t: Throwable) {
            if (devicesAsking === mark) devicesAsking = null
            throw t
        }
        job.invokeOnCompletion { if (devicesAsking === mark) devicesAsking = null }
        return job
    }

    /**
     * Turn on or off, as [next] says, the setting that new devices must be linked, on Settings' card Your devices: the
     * engine sets it with the master [password] ([io.silencelen.andvari.core.app.DevicesApi.setRequireLink]), once, by
     * [run], so that its answer is said where the open's is, as Android asks it. Only while no ask of the card is
     * awaited, the Settings page stands with nothing over it, the card is offered and open, the standing screen offers
     * [next] ([IphoneDevicesRows.requireLinkChoices]), the engine is not busy and the password is not empty; otherwise
     * nothing is launched and null is answered. Nothing here keeps the password. The card's one mark refuses a second
     * ask and goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun setRequireLinkAnswering(next: Boolean, password: String, after: (ProofResult) -> Unit): Job? {
        if (devicesAsking != null) return null
        settingsDrawn() ?: return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val account = s.account ?: return null
        if (!IphoneDevicesRows.offered(account)) return null
        val screen = account.devices ?: return null
        if (next !in IphoneDevicesRows.requireLinkChoices(screen)) return null
        if (appBusy()) return null
        if (password.isEmpty()) return null
        val mark = Any()
        devicesAsking = mark
        val job = try {
            run({ devices.setRequireLink(next, password) }, after)
        } catch (t: Throwable) {
            if (devicesAsking === mark) devicesAsking = null
            throw t
        }
        job.invokeOnCompletion { if (devicesAsking === mark) devicesAsking = null }
        return job
    }

    /**
     * Add a device on Settings' card Your devices: the engine starts a device link, once
     * ([io.silencelen.andvari.core.app.DevicesApi.startDeviceLink]), by [run], so that an answer that is not done is said
     * where the card's other answers are, as Android asks it. Only while no ask of the card is awaited, the Settings page
     * stands with nothing over it and the vault's own pages but for a link are what the phone draws, the card is offered
     * and open, no link stands and the engine is not busy; otherwise nothing is launched and null is answered. The card's
     * one mark refuses a second ask and goes when the work ends, whatever its end, and at a lock, with a new content and
     * at [close].
     */
    internal fun startDeviceLinkAnswering(after: (PlainResult) -> Unit): Job? {
        if (devicesAsking != null) return null
        settingsDrawn() ?: return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneDeviceLinkRows.alone(placeOf(s), s)) return null
        val account = s.account ?: return null
        if (!IphoneDevicesRows.offered(account)) return null
        account.devices ?: return null
        if (account.deviceLink != null) return null
        if (appBusy()) return null
        val mark = Any()
        devicesAsking = mark
        val job = try {
            run({ devices.startDeviceLink() }, after)
        } catch (t: Throwable) {
            if (devicesAsking === mark) devicesAsking = null
            throw t
        }
        job.invokeOnCompletion { if (devicesAsking === mark) devicesAsking = null }
        return job
    }

    /** The number of the device link on show; null while none has one. It never holds anything of the link itself. */
    private var deviceLinkNumberHeld: Long? = null

    /** The link's first screen the number was given at, where that was its Shown state: a new Shown is a new link. */
    private var deviceLinkShownAt: DeviceLinkHost.Shown? = null

    /** The last number given to a device link; never given twice in this model's life. */
    private var deviceLinksCounted = 0L

    /** The mark of an awaited Cancel of the link's page, while it is awaited; null otherwise. */
    private var deviceLinkCancelling: Any? = null

    /** The mark of an awaited Verify of the link's page, while it is awaited; null otherwise. It holds no digits. */
    private var deviceLinkVerifying: Any? = null

    /** The mark of an awaited approval of the link's page, while it is awaited; null otherwise. It holds no password. */
    private var deviceLinkApproving: Any? = null

    private val deviceLinkBeatFlow = MutableStateFlow(0L)

    /**
     * A number, never anything of the link: the model's clock in whole seconds at the last [tick] that found a device
     * link's page drawn with the link running. Each change asks the page to be built again, and the build reads the
     * engine's time left of that moment; no tick moves it while no such page is drawn.
     */
    val deviceLinkBeat: StateFlow<Long> get() = deviceLinkBeatFlow

    /** The number of the device link on show now, as last given; null for none. */
    internal val deviceLinkNumberNow: Long? get() = deviceLinkNumberHeld

    /** Whether an approval of the device link on show is awaited, by the master password. */
    internal val deviceLinkApprovalAwaited: Boolean get() = deviceLinkApproving != null

    /** Whether a Verify of the device link's digits is awaited. */
    internal val deviceLinkVerifyAwaited: Boolean get() = deviceLinkVerifying != null

    /**
     * The number of the device link [host] for the key of its page: a link's first screen seen gets the next number, and
     * keeps it while it moves through its states; a new Shown state is a new link. No link lets the number go, as a lock
     * does ([letGoDeviceLink]).
     */
    internal fun deviceLinkNumber(host: DeviceLinkHost?): Long? {
        if (host == null) {
            letGoDeviceLink()
            return null
        }
        val held = deviceLinkNumberHeld
        if (held != null && (host !is DeviceLinkHost.Shown || host === deviceLinkShownAt)) return held
        deviceLinkShownAt = host as? DeviceLinkHost.Shown
        return (++deviceLinksCounted).also { deviceLinkNumberHeld = it }
    }

    /** The link of [number] stands on its page now; null otherwise. */
    private fun deviceLinkOnShow(number: Long): DeviceLinkHost? {
        val s = snapshotOrNull() ?: return null
        if (!IphoneDeviceLinkRows.shows(placeOf(s), s)) return null
        val host = s.account?.deviceLink ?: return null
        if (deviceLinkNumberHeld != number || deviceLinkNumber(host) != number) return null
        return host
    }

    /**
     * The link itself, read now from the engine for the Shown state of the link of [number] that stands
     * ([io.silencelen.andvari.core.app.DevicesApi.deviceLinkToShow]); null once that link moved on or went, and where the
     * engine faults. It is read for a build of the page and at Copy's tap only, and kept nowhere.
     */
    internal fun deviceLinkToShow(number: Long): String? {
        val host = deviceLinkOnShow(number) as? DeviceLinkHost.Shown ?: return null
        return try {
            api.devices.deviceLinkToShow(host)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            null
        }
    }

    /**
     * The bytes of the `otpauth://` URI of the key of the set-up [enrolment], for the picture to scan on Settings' card
     * Two-step sign-in, read now from the engine at each drawing of the picture: only while that very [enrolment] stands
     * as [twoStepKeyForBuild] asks it; null otherwise, once the key's time ran out, and where the engine faults. Nothing
     * here keeps the key, the URI or the bytes.
     */
    internal fun twoStepKeyUriToShow(enrolment: TwoStepEnrolment): ByteArray? = try {
        twoStepKeyForBuild(enrolment)?.uri?.encodeToByteArray()
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /** The time the running link has left, read now from the engine; 0 where the engine faults. */
    internal fun deviceLinkTimeLeftMs(): Long = try {
        api.devices.deviceLinkTimeLeftMs()
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        0L
    }

    /**
     * Cancel on the page of the device link of [number]: the engine cancels the running link, once
     * ([io.silencelen.andvari.core.app.DevicesApi.cancelDeviceLink]), by [runIn] under the link's section, so that an
     * answer that is not done is said on the page, as Android asks it. Only while that link's page stands, the link runs,
     * no Cancel is awaited and the engine is not busy; otherwise nothing is launched and null is answered.
     */
    internal fun cancelDeviceLinkAnswering(number: Long, after: (PlainResult) -> Unit): Job? {
        if (deviceLinkCancelling != null) return null
        val host = deviceLinkOnShow(number) ?: return null
        if (!IphoneDeviceLinkRows.running(host)) return null
        if (appBusy()) return null
        val mark = Any()
        deviceLinkCancelling = mark
        val job = try {
            runIn(SaidSection.DEVICE_LINK, { devices.cancelDeviceLink() }, null, after)
        } catch (t: Throwable) {
            if (deviceLinkCancelling === mark) deviceLinkCancelling = null
            throw t
        }
        job.invokeOnCompletion { if (deviceLinkCancelling === mark) deviceLinkCancelling = null }
        return job
    }

    /**
     * Done or Close on the page of the device link of [number]: the engine closes the approved or ended link
     * ([io.silencelen.andvari.core.app.DevicesApi.dismissDeviceLink]), as Android does. Only while that link's page
     * stands and the link is over; otherwise nothing is asked.
     */
    internal fun dismissDeviceLink(number: Long) {
        val host = deviceLinkOnShow(number) ?: return
        if (IphoneDeviceLinkRows.running(host)) return
        act { devices.dismissDeviceLink() }
    }

    /**
     * Verify on the page of the device link of [number]: the engine takes [digits], exactly as typed, for that very
     * state object of the link's standing step of the digits, once
     * ([io.silencelen.andvari.core.app.DevicesApi.submitDeviceDigits]), by [runIn] under the link's section, so that an answer is said on the page where Cancel's is, with Android's words:
     * digits that differ end the link and the ended lines say so, so that answer says nothing more; every other answer
     * that is not done says the result's own words. Only while no Verify is awaited, that link's page stands on its step
     * of the digits, the text is ready ([IphoneDeviceLinkRows.digitsReady]) and the engine is not busy; otherwise nothing
     * is launched and null is answered. The engine gives one try only, so a text that is not ready is never sent.
     * [digits] is kept in no state of this model.
     */
    internal fun submitDeviceDigitsAnswering(number: Long, digits: String, after: (DigitsResult) -> Unit): Job? {
        if (deviceLinkVerifying != null || deviceLinkApproving != null) return null
        val host = deviceLinkOnShow(number) as? DeviceLinkHost.TypeDigits ?: return null
        if (!IphoneDeviceLinkRows.digitsReady(digits)) return null
        if (appBusy()) return null
        val mark = Any()
        deviceLinkVerifying = mark
        val job = try {
            runIn(SaidSection.DEVICE_LINK, { devices.submitDeviceDigits(host, digits) }, { r -> if (r == DigitsResult.MISMATCH) null else Words.ofResult() }, after)
        } catch (t: Throwable) {
            if (deviceLinkVerifying === mark) deviceLinkVerifying = null
            throw t
        }
        job.invokeOnCompletion { if (deviceLinkVerifying === mark) deviceLinkVerifying = null }
        return job
    }

    /**
     * Approve on the page of the device link of [number]: the engine approves the new device with the master [password],
     * exactly as typed, for that very state object of the link's standing step of approval, once
     * ([io.silencelen.andvari.core.app.DevicesApi.approveWithPassword]), by [runIn] under the link's section, so that an
     * answer is said on the page with Android's words: a wrong password and a password changed on another device each
     * say their own line, and every other answer that is not done says the result's own words. Only while no Verify and
     * no approval is awaited, that link's page stands on its step of approval, [password] is not empty and the engine is
     * not busy; otherwise nothing is launched and null is answered. Fingerprint or face is never asked from here.
     * [password] is kept in no state of this model.
     */
    internal fun approveDeviceLinkAnswering(number: Long, password: String, after: (ProofResult) -> Unit): Job? {
        if (deviceLinkVerifying != null || deviceLinkApproving != null) return null
        val host = deviceLinkOnShow(number) as? DeviceLinkHost.Approvable ?: return null
        if (password.isEmpty()) return null
        if (appBusy()) return null
        val mark = Any()
        deviceLinkApproving = mark
        val job = try {
            runIn(SaidSection.DEVICE_LINK, { devices.approveWithPassword(host, password) }, { r -> deviceLinkProofWords(r) }, after)
        } catch (t: Throwable) {
            if (deviceLinkApproving === mark) deviceLinkApproving = null
            throw t
        }
        job.invokeOnCompletion { if (deviceLinkApproving === mark) deviceLinkApproving = null }
        return job
    }

    /** What an approval of the device link answered, in Android's words: two lines of their own, the result's otherwise. */
    private fun deviceLinkProofWords(r: ProofResult): Words = when (r) {
        ProofResult.WRONG_PASSWORD -> Words.ph(IphonePlaceholder.DEVICE_LINK_WRONG_PASSWORD)
        ProofResult.CHANGED_ELSEWHERE -> Words.ph(IphonePlaceholder.DEVICE_LINK_CHANGED_ELSEWHERE)
        else -> Words.ofResult()
    }

    /**
     * The beat of a device link's page ([deviceLinkBeat]) set to the clock's second now: only while the page is drawn
     * with the link running and no lock is due. Otherwise the beat is left as it is.
     */
    private fun beatDeviceLink(s: AppSnapshot) {
        if (idleLockDueInMs(s) == 0L) return
        if (!IphoneDeviceLinkRows.shows(placeOf(s), s)) return
        val host = s.account?.deviceLink ?: return
        if (!IphoneDeviceLinkRows.running(host)) return
        deviceLinkBeatFlow.value = clockNow() / 1000
    }

    /** The link's number, its awaited Cancel, Verify and approval and its beat go: with no link, at a lock, with a new content and at [close]. */
    private fun letGoDeviceLink() {
        deviceLinkNumberHeld = null
        deviceLinkShownAt = null
        deviceLinkCancelling = null
        deviceLinkVerifying = null
        deviceLinkApproving = null
        deviceLinkBeatFlow.value = 0L
    }

    /**
     * Whether the Settings page stands: opened for the content handed now. An item's page, an editor and the Trash are
     * drawn over it while they stand, as they are over the list, and so are Password health, the Sharing page and the
     * import's first page, which Settings' first section opens inside Settings' sheet.
     */
    internal fun settingsOnShow(): Boolean {
        val held = settingsFor ?: return false
        return held === listedContent()
    }

    /** Whether a restore or a delete forever of the Trash's page runs now. */
    internal val trashActs: Boolean get() = trashActing != null

    /** The Trash's way back: the engine lets go of what it read ([VaultContent.closeTrash]), only while it holds a Trash. */
    internal fun closeTrash() {
        letGoTrash()
        closeHeldTrash(listedContent())
    }

    /** The content Password health was opened for, while its page is held; null while the list stands. */
    private var healthFor: GuardedContent? = null

    /**
     * Password health, from its press in Settings' first section: its page stands over Settings inside its sheet, or in
     * place of the list where no Settings stands, for the content handed now, and the content opens its health view
     * ([VaultContent.openHealth]). The vault's list draws no press for it. Only while the list or Settings stands (no
     * item's page, no editor, no new item's editor, no Trash held or being opened, no Password health page already on
     * show), no ask stands ([askStands]) and neither
     * the engine nor the content is busy; otherwise nothing changes and nothing is asked. Over Settings, Settings'
     * questions close ([shutSettingsAsks]), as under every page drawn over it. An opening held for this content whose page never stood is
     * closed first, so every opening is closed once.
     */
    internal fun openHealth() {
        val shown = listedContent() ?: return
        if (itemFlow.value != null || adding != null || trashOpening != null || askStands()) return
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return
        }
        if (state.trash != null || state.busy || appBusy()) return
        if (healthFor === shown && state.health != null) return
        shutVaultForgetServerAsk()
        letGoHealth()
        closeRemoveAskUnderCover()
        if (settingsOnShow()) shutSettingsAsks()
        letGoHeldAsk()
        healthFor = shown
        healthOpenings++
        shown.openHealth()
    }

    /** The Password health page's way back: the content lets its view go ([letGoHealth]) and the list stands again as it was. */
    internal fun closeHealth() {
        letGoHealth()
    }

    /** The part of Password health on show, one at a time; Passwords until another is chosen. */
    private val healthTabFlow = MutableStateFlow(IphoneHealthTab.PASSWORDS)

    /**
     * The part of Password health on show, as a flow: each change asks the page to be built again. It stays while the
     * page stands, across every drawing, question and check, and goes back to Passwords wherever the page goes
     * ([letGoHealth]): its way back, a lock or another content, an item opened from it, and a new opening.
     */
    internal val healthTab: StateFlow<IphoneHealthTab> get() = healthTabFlow

    /**
     * Password health shows [tab]: only while its page stands for the content it was opened for; otherwise nothing
     * changes. Another tab than the one on show closes an open question of the copies (Keep this one or Merge), as
     * Android's question goes with its tab, so no question stays open unseen; the tab on show chosen again keeps it.
     */
    internal fun chooseHealthTab(tab: IphoneHealthTab) {
        if (closed || healthFor == null || healthFor !== listedContent()) return
        if (healthTabFlow.value != tab) healthAsking = null
        healthTabFlow.value = tab
    }

    /**
     * The opening of Password health goes: the content it was opened for is asked to close its view
     * ([VaultContent.closeHealth]) once, where that content is not retired; nothing is asked where none is held. What its
     * breach check said goes, and a check it still waits for is no longer its: that answer says nothing. The sign of
     * its last copy goes too, and its tab is Passwords again.
     */
    private fun letGoHealth() {
        healthAsking = null
        healthBreachesRunning = null
        healthBreachesSaidHeld = null
        healthCopySignFlow.value = null
        healthTabFlow.value = IphoneHealthTab.PASSWORDS
        val held = healthFor ?: return
        healthFor = null
        if (!held.retired) held.closeHealth()
    }

    /**
     * Whether the Password health page stands: opened for the content handed now. An item's page, an editor and the Trash
     * are drawn over it while they stand, as they are over the list.
     */
    internal fun healthOnShow(): Boolean {
        val held = healthFor ?: return false
        return held === listedContent()
    }

    /** The content of the Password health page on show, while neither the engine nor that content is busy; null otherwise. */
    private fun healthFree(): GuardedContent? {
        if (!healthOnShow()) return null
        val shown = listedContent() ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (state.health == null || state.busy || appBusy()) return null
        return shown
    }

    /** Check again on the Password health page: the content builds its view again ([VaultContent.refreshHealth]), only while it stands and nothing is busy. */
    internal fun refreshHealth() {
        healthAsking = null
        healthFree()?.refreshHealth()
    }

    /** The Close of the Password health page's message: the content lets it go ([VaultContent.dismissHealthMessage]), only while the page stands. */
    internal fun dismissHealthMessage() {
        healthAsking = null
        if (!healthOnShow()) return
        listedContent()?.dismissHealthMessage()
    }

    /** The mark of the action the page launched (the breach check or one of the copies'), while it waits for its answer; null otherwise. */
    private var healthBreachesRunning: Any? = null

    /** The engine's message of the page's last action that was not done, held for this opening of the page; null otherwise. */
    private var healthBreachesSaidHeld: String? = null

    /** The engine's message of the page's last breach check that was not done, while the page that asked stands; null otherwise. */
    internal val healthBreachesSaid: String? get() = healthBreachesSaidHeld?.takeIf { healthOnShow() }

    /** Whether a check of the page's press waits for its answer. */
    internal val healthBreachesRuns: Boolean get() = healthBreachesRunning != null

    /**
     * Check for breaches on the Password health page: the engine checks once ([VaultContent.checkBreaches]) through the
     * guarded content handed now. Only while the page stands, nothing is busy, the view has no scan running and no check
     * of this press waits for its answer; otherwise nothing is launched and null is answered. What was said before goes at
     * the press. The engine's answer is taken as [healthBreachesAnswered] says and handed to [after].
     */
    internal fun checkBreachesAnswering(after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        if (healthBreachesRunning != null) return null
        val shown = healthFree() ?: return null
        val scan = try {
            shown.state.health?.scan
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (scan != null) return null
        return healthRun(shown, after) { it.checkBreaches() }
    }

    /**
     * The answer [r] of the action [mark] asked of [shown], taken only while that action is still the one of the page
     * on show (the page did not go since, by its way back, a lock, a new content or the model's end) and that content is
     * still the one handed. The model's own contained failure is said by its line ([containedLine]) and holds none; a
     * message of the engine's, of a check that failed or was not done, is held for the page; any other answer holds none.
     */
    private fun healthBreachesAnswered(mark: Any, shown: GuardedContent, r: ActionResult) {
        if (healthBreachesRunning !== mark) return
        if (closed || contentFlow.value !== shown || shown.retired || !healthOnShow()) return
        val line = containedLine(r)
        if (line != null) {
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        healthBreachesSaidHeld = message?.takeIf { it.isNotEmpty() }
    }

    /**
     * One action of the Password health page asked of [shown], the page's only one at a time: what was said before goes
     * at the press, the answer is taken as [healthBreachesAnswered] says and handed to [after], and the run ends on every
     * road. The breach check and the four actions of the copies all go through here.
     */
    private fun healthRun(shown: GuardedContent, after: (ActionResult) -> Unit, ask: suspend (GuardedContent) -> ActionResult): Job? {
        if (healthBreachesRunning != null) return null
        healthBreachesSaidHeld = null
        val mark = Any()
        healthBreachesRunning = mark
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = ask(shown)
                    healthBreachesAnswered(mark, shown, r)
                    after(r)
                } finally {
                    if (healthBreachesRunning === mark) healthBreachesRunning = null
                }
            }
        } catch (t: Throwable) {
            if (healthBreachesRunning === mark) healthBreachesRunning = null
            throw t
        }
    }

    /**
     * A question of the copies the page holds open: Keep this one of [itemId] in the group [signature], or Merge of that
     * group where [itemId] is null. [number] tells one opening from the next, so the second press of an earlier one has
     * another id.
     */
    internal class DuplicateQuestion internal constructor(val signature: String, val itemId: String?, val number: Int)

    /** The question of the copies open on the page; null while none is. */
    private var healthAsking: DuplicateQuestion? = null

    /** How many questions of the copies were opened: the number of the next. */
    private var healthAskings = 0

    /**
     * The question of the copies open on the page, while the page stands and its group (and its member, for Keep this
     * one) is still in the view where it can be asked; a question whose group or member left the view closes here.
     */
    internal val healthDuplicateAsked: DuplicateQuestion?
        get() {
            val q = healthAsking ?: return null
            if (healthOnShow() && healthGroup(listedContent(), q.signature, q.itemId, marked = false) != null) return q
            healthAsking = null
            return null
        }

    /**
     * The group [signature] of [shown]'s health view, where it is in its copies ([marked] false) or in those marked as not
     * duplicates ([marked] true), and, for a member [itemId], where that member is in it and may be kept; for Merge (no
     * member) where the engine gives no merge refusal. Null otherwise, and where the state cannot be read.
     */
    private fun healthGroup(shown: GuardedContent?, signature: String, itemId: String?, marked: Boolean): DuplicateClusterView? {
        if (shown == null || shown.retired) return null
        val h = try {
            shown.state.health
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        } ?: return null
        val d = (if (marked) h.notDuplicates else h.duplicates).firstOrNull { it.signature == signature } ?: return null
        if (marked) return d
        return when (itemId) {
            null -> d.takeIf { it.mergeRefusal == null }
            else -> d.takeIf { g -> g.members.any { it.itemId == itemId && it.keepRefusal == null } }
        }
    }

    /** The content of the page on show while its copies can be acted on: nothing busy, nothing running, the vault can save. */
    private fun healthWritable(): GuardedContent? {
        if (healthBreachesRunning != null) return null
        val shown = healthFree() ?: return null
        val canSave = try {
            IphoneVaultRows.canAdd(shown.state)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        return shown.takeIf { canSave }
    }

    /**
     * Keep this one, its first press: the engine is asked nothing; the question opens in place of any other, only while
     * the copies can be acted on and that member of that group may be kept.
     */
    internal fun askKeepDuplicate(signature: String, itemId: String) {
        healthAsking = null
        val shown = healthWritable() ?: return
        if (healthGroup(shown, signature, itemId, marked = false) == null) return
        healthAsking = DuplicateQuestion(signature, itemId, ++healthAskings)
    }

    /** Merge, its first press: as [askKeepDuplicate], for a group the engine does not refuse to merge. */
    internal fun askMergeDuplicates(signature: String) {
        healthAsking = null
        val shown = healthWritable() ?: return
        if (healthGroup(shown, signature, null, marked = false) == null) return
        healthAsking = DuplicateQuestion(signature, null, ++healthAskings)
    }

    /** The Back of the open question: it closes, and nothing is asked. */
    internal fun closeDuplicateQuestion() {
        healthAsking = null
    }

    /**
     * The second press of [question]: only where it is the question open now, it closes and the engine keeps that copy
     * ([VaultContent.keepDuplicate]) or merges the group ([VaultContent.mergeDuplicates]) once, while the copies can be
     * acted on and the group is still in the view; otherwise nothing is asked and null is answered.
     */
    internal fun confirmDuplicateAnswering(question: Any, after: (ActionResult) -> Unit): Job? {
        val q = healthAsking
        if (q == null || q !== question) return null
        healthAsking = null
        val shown = healthWritable() ?: return null
        if (healthGroup(shown, q.signature, q.itemId, marked = false) == null) return null
        val itemId = q.itemId
        return healthRun(shown, after) { if (itemId == null) it.mergeDuplicates(q.signature) else it.keepDuplicate(q.signature, itemId) }
    }

    /** Not duplicates: at once, the engine marks the group ([VaultContent.markNotDuplicates]), as [confirmDuplicateAnswering] allows. */
    internal fun markNotDuplicatesAnswering(signature: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        val shown = healthWritable() ?: return null
        if (healthGroupListed(shown, signature) == null) return null
        return healthRun(shown, after) { it.markNotDuplicates(signature) }
    }

    /** Put back: at once, the engine puts a group marked as not duplicates back ([VaultContent.restoreDuplicates]). */
    internal fun restoreDuplicatesAnswering(signature: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        val shown = healthWritable() ?: return null
        if (healthGroup(shown, signature, null, marked = true) == null) return null
        return healthRun(shown, after) { it.restoreDuplicates(signature) }
    }

    /**
     * The choice to list the snoozed logins too: an open question of the copies closes, and the content is told [show]
     * ([VaultContent.setHealthShowSnoozed]) once, only while the page stands. The model keeps no state of it.
     */
    internal fun setHealthShowSnoozed(show: Boolean) {
        healthAsking = null
        if (!healthOnShow()) return
        listedContent()?.setHealthShowSnoozed(show)
    }

    /**
     * Stop snoozing: at once, the engine brings the login [itemId] back ([VaultContent.unsnoozeLogin]), only while nothing
     * is busy, no action of the page runs, the vault can save and that login stands snoozed in the view; its answer goes
     * the page's one road ([healthRun]).
     */
    internal fun unsnoozeLoginAnswering(itemId: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        val shown = healthWritable() ?: return null
        val snoozed = try {
            shown.state.health?.staleness?.any { it.itemId == itemId && it.snoozed } == true
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            false
        }
        if (!snoozed) return null
        return healthRun(shown, after) { it.unsnoozeLogin(itemId) }
    }

    /**
     * A check run's start: the content starts it over every listed login ([VaultContent.startCheckRun] with false) or
     * over those never checked (true), once, only while the copies could be acted on ([healthWritable]), no run is on and
     * the list holds a login (one never checked, for the second). The run is the engine's: the model keeps none of it.
     */
    internal fun startCheckRun(neverCheckedOnly: Boolean) {
        healthAsking = null
        val shown = healthWritable() ?: return
        val h = healthViewOf(shown) ?: return
        if (h.run != null || h.staleness.isEmpty()) return
        if (neverCheckedOnly && h.staleness.none { it.neverChecked }) return
        shown.startCheckRun(neverCheckedOnly)
    }

    /** Check this login: a run of the one login [itemId] ([VaultContent.checkLogin]), as [startCheckRun] allows, where it is listed. */
    internal fun checkLogin(itemId: String) {
        healthAsking = null
        val shown = healthWritable() ?: return
        val h = healthViewOf(shown) ?: return
        if (h.run != null || h.staleness.none { it.itemId == itemId }) return
        shown.checkLogin(itemId)
    }

    /**
     * The password of the login [itemId] for a copy, handed to [given] once as a clip or as null, by the item page's road
     * ([secretToCopy]): only while the page stands and the view's run stands on that login at [position] and says it has
     * a password, and only through the ask ([AskAgainApi.requestSecret] for [SecretUse.CLIPBOARD_COPY]); an app with no
     * ask gives null. A clip is given only where that same opening of the page, its content and its run on that login
     * at [position] still stand at the answer. Nothing of the text is held; once Swift wrote the clip
     * ([IphoneClip.written]) while all that still stands, the page holds the sign of the copy at [mark] for
     * [COPIED_LINE_MS], with the model's clipboard time of then ([clipboardClearMs]).
     */
    internal fun healthPasswordToCopy(itemId: String, position: Int, mark: String, given: (IphoneClip?) -> Unit) {
        if (closed || !healthOnShow()) return given(null)
        val shown = listedContent() ?: return given(null)
        val run = healthViewOf(shown)?.run ?: return given(null)
        if (run.itemId != itemId || run.position != position || !run.hasPassword) return given(null)
        val gate = askAgain ?: return given(null)
        val page = healthOpenings
        val stands = { healthRunStands(shown, page, itemId, position) }
        askClip({ answer -> gate.requestSecret(itemId, SecretField.PASSWORD, SecretUse.CLIPBOARD_COPY, answer) }, stands, { signHealthWritten(stands, mark) }, given)
    }

    /** The sign of the check run's copy written by Swift, at [mark], for [COPIED_LINE_MS] from now: only while it [stands]. */
    private fun signHealthWritten(stands: () -> Boolean, mark: String) {
        if (!stands()) return
        healthCopySignFlow.value = HealthCopySign(mark, clipboardClearMs(), clockNow() + COPIED_LINE_MS)
    }

    /** The Password health page opened as [page] on [shown] still stands, and its run on [itemId] at [position]. */
    private fun healthRunStands(shown: GuardedContent, page: Int, itemId: String, position: Int): Boolean {
        if (closed || !healthOnShow() || healthOpenings != page) return false
        if (listedContent() !== shown) return false
        val run = healthViewOf(shown)?.run ?: return false
        return run.itemId == itemId && run.position == position
    }

    /** The openings of the Password health page counted, so that a copy of one opening signs nothing in the next. */
    private var healthOpenings = 0

    /**
     * The web address of the check run's login to open, read now: only while the Password health page of the content
     * on show stands, its run stands on [itemId] at [position], and that login's site is one the iPhone's rule opens
     * ([IphoneSiteOpening]); null otherwise. Nothing is read of the login's secrets and nothing is asked of the engine.
     */
    internal fun healthSiteToOpen(itemId: String, position: Int): String? {
        if (closed || !healthOnShow()) return null
        val shown = listedContent() ?: return null
        val run = healthViewOf(shown)?.run ?: return null
        if (run.itemId != itemId || run.position != position) return null
        val site = run.site ?: return null
        return (IphoneSiteOpening.of(site) as? IphoneSiteOpen.Address)?.address
    }

    /** The sign of a copy of the Password health page: the [mark] of its press, its clipboard time, and when the sign goes. */
    internal class HealthCopySign internal constructor(val mark: String, val clearMs: Long, val until: Long)

    /** The sign of the page's last copy, while its time is not over; null otherwise. */
    private val healthCopySignFlow = MutableStateFlow<HealthCopySign?>(null)

    /**
     * The sign of the page's last copy, as a flow. Each change asks the page to be built again, so the press's copied word
     * and the line of the copy are drawn at the copy and go at the tick, as on an item's page.
     */
    internal val healthCopiedSign: StateFlow<HealthCopySign?> get() = healthCopySignFlow

    /** The sign of the check run's copy that the page shows, while the page stands; null otherwise. */
    internal val healthCopied: HealthCopySign? get() = healthCopySignFlow.value?.takeIf { healthOnShow() }

    /** The sign of the page's copy taken off at the first tick at or after its time, as the item page's ([endCopySign]). */
    private fun endHealthCopySign(now: Long) {
        val sign = healthCopySignFlow.value ?: return
        if (now < sign.until && sign.until - now <= COPIED_LINE_MS) return
        healthCopySignFlow.value = null
    }

    /**
     * An answer of the check run: the engine writes [result], one of the four answers, on the login [itemId]
     * ([VaultContent.recordCheck]) once, only while the copies could be acted on ([healthWritable], so never while another
     * action of the page runs) and the view's run stands on that login at [position] now; otherwise nothing is asked and
     * null is answered. Its answer goes the page's one road ([healthRun]).
     */
    internal fun recordCheckAnswering(itemId: String, position: Int, result: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        if (result !in IphoneHealthRows.VERDICTS) return null
        val shown = healthWritable() ?: return null
        val run = healthViewOf(shown)?.run ?: return null
        if (run.itemId != itemId || run.position != position) return null
        return healthRun(shown, after) { it.recordCheck(itemId, result) }
    }

    /** Skip of the check run: the content moves on without an answer ([VaultContent.skipCheck]), only while the page stands with a run. */
    internal fun skipCheck() {
        healthAsking = null
        healthWithRun()?.skipCheck()
    }

    /** Stop of the check run: the content ends it ([VaultContent.stopCheckRun]), only while the page stands with a run. */
    internal fun stopCheckRun() {
        healthAsking = null
        healthWithRun()?.stopCheckRun()
    }

    /** The content of the page on show while its view has a run on; null otherwise. */
    private fun healthWithRun(): GuardedContent? {
        if (closed || !healthOnShow()) return null
        val shown = listedContent() ?: return null
        return shown.takeIf { healthViewOf(it)?.run != null }
    }

    /** [shown]'s health view, where it holds one and its state can be read; null otherwise. */
    private fun healthViewOf(shown: GuardedContent): HealthView? {
        if (shown.retired) return null
        return try {
            shown.state.health
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            null
        }
    }

    /**
     * The content of the page on show while no action of the page waits for its answer and [shown]'s view offers the
     * login [itemId]: as gone ([HealthView.offerDelete]) where [bad] is false, as refusing its password
     * ([HealthView.offerBad]) where it is true. Null otherwise, so a press drawn for an offer that went asks nothing.
     */
    private fun healthOffer(itemId: String, bad: Boolean): GuardedContent? {
        if (closed || healthBreachesRunning != null || !healthOnShow()) return null
        val shown = listedContent() ?: return null
        val h = healthViewOf(shown) ?: return null
        val offer = if (bad) h.offerBad else h.offerDelete
        return shown.takeIf { offer?.itemId == itemId }
    }

    /** Keep it: the engine lets the offer of the login [itemId] marked as gone go ([VaultContent.keepGoneLogin]) once, by the page's one road ([healthRun]). */
    internal fun keepGoneLoginAnswering(itemId: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        val shown = healthOffer(itemId, bad = false) ?: return null
        return healthRun(shown, after) {
            it.keepGoneLogin()
            ActionResult.Ok
        }
    }

    /**
     * Move to trash: the engine moves the login [itemId] marked as gone to the trash ([VaultContent.trashGoneLogin])
     * once, only while the copies could be acted on ([healthWritable]) and the offer stands for that login; its answer
     * goes the page's one road ([healthRun]) and is said as every answer of the page is ([healthBreachesAnswered]).
     */
    internal fun trashGoneLoginAnswering(itemId: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        healthWritable() ?: return null
        val shown = healthOffer(itemId, bad = false) ?: return null
        return healthRun(shown, after) { it.trashGoneLogin() }
    }

    /** Later: the engine lets the offer of the login [itemId] that refused its password go ([VaultContent.answerBadOffer] with false) once, by the page's one road. */
    internal fun declineBadOfferAnswering(itemId: String, after: (ActionResult) -> Unit): Job? {
        healthAsking = null
        val shown = healthOffer(itemId, bad = true) ?: return null
        return healthRun(shown, after) {
            it.answerBadOffer(false)
            ActionResult.Ok
        }
    }

    /**
     * Open the item, in Android's order: the engine takes the offer of the login [itemId] that refused its password
     * ([VaultContent.answerBadOffer] with true) once, the page lets health go ([letGoHealth]) and that login's page opens
     * ([openItem]), only while the offer stands for that login and no action of the page waits. Where the login is no
     * longer in the vault, no page opens and the vault's list stands.
     */
    internal fun openBadOffer(itemId: String) {
        healthAsking = null
        val shown = healthOffer(itemId, bad = true) ?: return
        shown.answerBadOffer(true)
        if (closed || shown.retired || !healthOnShow()) return
        letGoHealth()
        openItem(itemId)
    }

    /**
     * Make a new password, saved first, in Android's order: the engine takes the offer of the login [itemId] that refused
     * its password ([VaultContent.answerBadOffer] with true) once, the page lets health go ([letGoHealth]), that login's
     * page opens ([openItem]), the engine's standard password is made once ([generateFor]) and saved to that login at once
     * ([VaultContent.saveLogin]), before anything else is shown. The save is built on the login's kept form
     * ([VaultContent.keptLoginForm]): every other field is the login's own, and its notes and one-time key are written
     * back as stored and never read, so only the password leaves the kept fields. It is no editor's Save: it takes no
     * file an editor added or took off, and keeps nothing to finish after a lock ([LoginInput.fromNoEditor]).
     *
     * While the save runs the page waits ([OfferStep.SAVING]): its presses and its way back are drawn off, its own calls
     * act on nothing ([pageIn]) and no editor of it opens. The answer is taken by that very page alone; where that page
     * was gone before it, a done answer's step is said once where the person is ([offerAnswered]).
     * Only while the vault can be written and nothing of the page is busy ([healthWritable]), the offer stands for that
     * login ([healthOffer]) and no editor stands. Where the login is no longer in the vault, nothing is made and the
     * vault's list stands; where it is there but cannot be edited, nothing is made and its page stands. Where no password
     * is made, or the kept form cannot be opened, nothing is saved and the model's line is said ([containedLine]).
     */
    internal fun makeBadOfferPassword(itemId: String) {
        healthAsking = null
        if (itemFlow.value?.editor != null) return
        healthWritable() ?: return
        val shown = healthOffer(itemId, bad = true) ?: return
        shown.answerBadOffer(true)
        if (closed || shown.retired || !healthOnShow()) return
        letGoHealth()
        openItem(itemId)
        val d = shown.itemDetail(itemId) ?: return
        if (d.type != "login" || !editable(shown, itemId)) return
        val (held, now) = pageIn(itemId) ?: return
        val made = generateFor(now) ?: return
        if (itemFlow.value !== held) return
        // An empty value is never saved over the login's own: a form that cannot be opened stops it with nothing saved.
        val form = now.keptLoginForm(itemId)
        if (form == null) {
            containedLine(Contained.FAILED)?.let { say(it) }
            return
        }
        // The content's notice before the save: a waiting notice this save raised says that it waits, an earlier one not.
        val before = try {
            now.state.noticeToken
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return
        }
        if (itemFlow.value !== held) return
        val opening = held.opening
        val page = pagesOpened
        // The account whose open vault asks: a done answer after its page was gone is said only in that account's vault.
        val account = snapshotOrNull()?.let { accountKey(it) }
        itemFlow.value = held.withOffer(OfferStep.SAVING)
        try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = now.saveLogin(itemId, form.edited(password = made).fromNoEditor(), d.vaultId)
                    offerAnswered(itemId, opening, page, account, made, before, r)
                } finally {
                    offerEnded(itemId, opening, page)
                }
            }
        } catch (t: Throwable) {
            offerEnded(itemId, opening, page)
            throw t
        }
    }

    /**
     * The engine's answer [r] to the offer's save of [made] for the login [itemId], asked from the page opened as [page] in
     * [opening] of the open vault of [account], taken by that very page while it stands with its save running. Done: the
     * page says the next step, the site step alone where the content says this save waits on this device
     * ([OfferStep.WAITING]: a waiting notice newer than [before]), else that it is saved ([OfferStep.SAVED]). Not done:
     * the login's editor opens holding [made] for the password field's next ask, as work not saved yet ([editorChanged]),
     * with the save's own words, or the model's line where the failure is the model's own contained one
     * ([containedLine]); never the site step. Where that page was gone before the answer (a lock took it), a done answer
     * keeps its step to be said once wherever the person is in that account's open vault, naming the login
     * ([offerSavedOnShow]); any other answer takes nothing.
     */
    private fun offerAnswered(itemId: String, opening: Any, page: Long, account: String?, made: String, before: Long?, r: ActionResult) {
        if (closed) return
        val standing = if (pagesOpened == page) onShowIn(itemId)?.takeIf { it.first.opening === opening } else null
        if (standing == null) {
            if (r is ActionResult.Ok && account != null) offerSaved = OfferSaved(itemId, account, ++offerSavedCount)
            return
        }
        val (held, shown) = standing
        if (held.offer != OfferStep.SAVING) return
        if (r is ActionResult.Ok) {
            val waits = try {
                val after = shown.state
                after.noticeKind == ContentNoticeKind.QUEUED && after.noticeToken != before
            } catch (t: Throwable) {
                if (!Contained.isFault(t)) throw t
                fault(null)
                false
            }
            itemFlow.value = held.withOffer(if (waits) OfferStep.WAITING else OfferStep.SAVED)
            return
        }
        itemFlow.value = held.withOffer(null)
        val line = containedLine(r)
        val message = if (line != null) null else when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        openItemEditor(itemId)
        val now = onShowIn(itemId)?.first
        val editor = now?.editor
        if (now != null && editor != null) {
            editor.generated.text = made
            itemFlow.value = now.withEditor(editor.withSave(running = false, message = message?.takeIf { it.isNotEmpty() }))
            editorChanged(editor.number)
        }
        line?.let { say(it) }
    }

    /**
     * The offer's save asked from the page opened as [page] in [opening] ended, answered or not: where that page still
     * waits for it, it waits no more, and nothing is said.
     */
    private fun offerEnded(itemId: String, opening: Any, page: Long) {
        if (pagesOpened != page) return
        val held = itemFlow.value ?: return
        if (held.itemId == itemId && held.opening === opening && held.offer == OfferStep.SAVING) itemFlow.value = held.withOffer(null)
    }

    /** The Close of the offer's next step on the page of [itemId]: the step goes, and the page stays. */
    internal fun closeOfferStep(itemId: String) {
        val (held, _) = onShowIn(itemId) ?: return
        if (held.offer == OfferStep.SAVED || held.offer == OfferStep.WAITING) itemFlow.value = held.withOffer(null)
    }

    /**
     * The next step of the offer's save of a new password for the login [itemId], done after the page that asked for it
     * was gone, for the open vault of [account] ([accountKey]). [number] counts these steps, so that each is a status
     * line's own appearance. [said] once it was handed to be drawn ([offerSavedOnShow]).
     */
    internal class OfferSaved(val itemId: String, internal val account: String, val number: Int) {
        internal var said = false
    }

    /** The offer's step to say, or said and standing, for a login whose page was gone before its save answered; null for none. */
    private var offerSaved: OfferSaved? = null

    /** How many such steps were kept ([OfferSaved.number]). */
    private var offerSavedCount = 0

    /**
     * The offer's step kept for a login whose page was gone before its save answered ([offerAnswered]), with the name the
     * vault holds for that login, while the open vault is the account's that asked; null otherwise. It is handed first
     * once the vault lists that login, and is then said ([OfferSaved.said]): it stands, on whatever page of the open vault
     * is on show, until its Close or the next content. A login whose change still waits on this device when it is first
     * listed says nothing more than the content's own lines, as the web says nothing more for a save that waits: its step
     * goes unsaid. A login the vault no longer holds once its step was said lets it go.
     */
    internal fun offerSavedOnShow(): Pair<OfferSaved, String>? {
        val saved = offerSaved ?: return null
        val shown = listedContent() ?: return null
        val s = snapshotOrNull() ?: return null
        if (accountKey(s) != saved.account) return null
        if (!saved.said) {
            val listed = shown.state.items.firstOrNull { it.itemId == saved.itemId } ?: return null
            if (listed.pendingSync) {
                offerSaved = null
                return null
            }
            saved.said = true
            return saved to listed.name
        }
        val detail = shown.itemDetail(saved.itemId)
        if (detail == null) {
            offerSaved = null
            return null
        }
        return saved to detail.name
    }

    /** The Close of the offer's step said for the login [itemId] whose page was gone before its save answered: it goes. */
    internal fun closeOfferSaved(itemId: String) {
        if (offerSaved?.itemId == itemId) offerSaved = null
    }

    /**
     * The one mark of every ask of Settings' card Two-step sign-in (its open, Turn off, Turn on, Verify and Get a new
     * key), while that ask is awaited; null otherwise.
     */
    private var twoStepAsking: Any? = null

    /** Whether an ask of Settings' card Two-step sign-in (its open, Turn off, Turn on, Verify or Get a new key) is awaited. */
    internal val twoStepOpenAwaited: Boolean get() = twoStepAsking != null

    /**
     * The mark of an awaited ask of the card goes, and the set-up enrolment counted for its Verify press is let go: at a
     * lock, with a new content and at the model's close.
     */
    private fun letGoTwoStepOpen() {
        twoStepAsking = null
        twoStepEnrolmentSeen = null
    }

    /**
     * The content handed now with its state, while the Settings page stands with no other page drawn over it (an item's
     * page, a new item's editor, the Trash, Password health, the Sharing page, the import's first page, an export or an
     * import) and no screen of the engine over the vault's own pages (as [deletionCardFree] reads it); null otherwise.
     */
    private fun settingsDrawn(): Pair<GuardedContent, ContentState>? {
        if (!settingsOnShow() || itemFlow.value != null || adding != null || trashOpening != null) return null
        if (sharingOnShow() || importSourceOnShow()) return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val shown = listedContent() ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (state.trash != null || state.csvImport != null || state.exporting != null) return null
        if (state.health != null && healthOnShow()) return null
        return shown to state
    }

    /**
     * The press of Settings' card Two-step sign-in: the engine opens the two-step screen, once
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.openTwoStep]), by [runIn] with the two-step section, as
     * Android asks it. Only while the Settings page stands with nothing over it, the card is offered and closed, neither
     * the engine nor the content is busy and no other open is awaited; otherwise nothing is launched and null is
     * answered. The mark that refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new
     * content and at [close].
     */
    internal fun openTwoStepAnswering(after: (PlainResult) -> Unit): Job? {
        if (twoStepAsking != null) return null
        val (_, state) = settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.twoStep != null || !IphoneTwoStepRows.offered(account)) return null
        if (!IphoneTwoStepRows.openEnabled(appBusy(), state.busy, false)) return null
        return askTwoStep { runIn(SaidSection.TWO_STEP, { settings.openTwoStep() }, after = after) }
    }

    /**
     * Close on Settings' card Two-step sign-in: the engine closes the two-step screen, as Android's Close does. Only while
     * the Settings page stands with nothing over it, the screen is open and the engine is not busy, as the press is
     * enabled; otherwise nothing is asked.
     */
    internal fun closeTwoStep() {
        settingsDrawn() ?: return
        if (snapshotOrNull()?.account?.twoStep == null || appBusy()) return
        act { settings.closeTwoStep() }
    }

    /**
     * Turn off on Settings' card Two-step sign-in: the engine turns two-step sign-in off with the [code] and the master
     * [password] ([io.silencelen.andvari.core.app.AccountSettingsApi.turnOffTwoStepWithPassword]) for the two-step screen
     * that stands now, once, by [runIn] with the two-step section, as Android asks it. Only while the Settings page stands
     * with nothing over it, the card is offered and open, the screen says on and holds no enrolment, the engine is not
     * busy, no ask of the card is awaited, the code is not blank and the password is not empty; otherwise nothing is
     * launched and null is answered. Nothing here keeps the code or the password. The mark that refuses a second ask goes
     * when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun turnOffTwoStepAnswering(code: String, password: String, after: (TwoStepResult) -> Unit): Job? {
        if (twoStepAsking != null) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneTwoStepRows.offered(account)) return null
        val screen = account.twoStep ?: return null
        if (!screen.enabled || screen.enrolment != null) return null
        if (appBusy()) return null
        if (code.isBlank() || password.isEmpty()) return null
        return askTwoStep { runIn(SaidSection.TWO_STEP, { settings.turnOffTwoStepWithPassword(screen, code, password) }, after = after) }
    }

    /**
     * Verify on Settings' card Two-step sign-in: the engine confirms the set-up [enrolment] with the first [code] from the
     * authenticator app ([io.silencelen.andvari.core.app.AccountSettingsApi.confirmTwoStep]), once, by [runIn] with the
     * two-step section, as Android asks it. Only while the Settings page stands with nothing over it, the card is offered
     * and open, the screen standing now holds that very [enrolment] (the same object, not an equal one), the engine is not
     * busy, no ask of the card is awaited and the code is not blank; otherwise nothing is launched and null is answered.
     * Nothing here keeps the code. The mark that refuses a second ask goes when the work ends, whatever its end, and at a
     * lock, with a new content and at [close].
     */
    internal fun confirmTwoStepAnswering(enrolment: TwoStepEnrolment, code: String, after: (TwoStepResult) -> Unit): Job? {
        if (twoStepAsking != null) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneTwoStepRows.offered(account)) return null
        val screen = account.twoStep ?: return null
        if (screen.enrolment !== enrolment) return null
        if (appBusy()) return null
        if (code.isBlank()) return null
        return askTwoStep { runIn(SaidSection.TWO_STEP, { settings.confirmTwoStep(enrolment, code) }, after = after) }
    }

    /**
     * The key for the authenticator app of the set-up [enrolment], read from the engine now, for the build of the card's
     * rows only ([IphoneTwoStepRows.rows]): only while the Settings page stands with nothing over it, the card is offered
     * and open, and the screen standing now holds that very [enrolment]; null otherwise, with nothing asked. Nothing here
     * keeps the key or anything made from it.
     */
    internal fun twoStepKeyForBuild(enrolment: TwoStepEnrolment): TwoStepKey? {
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneTwoStepRows.offered(account)) return null
        if (account.twoStep?.enrolment !== enrolment) return null
        return api.settings.twoStepKey(enrolment)
    }

    /**
     * Turn on on Settings' card Two-step sign-in: the engine starts a set-up with the master [password]
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.startTwoStep]) for the two-step screen that stands now, once,
     * by [runIn] with the two-step section, as Android asks it. Only while the Settings page stands with nothing over it,
     * the card is offered and open, the screen says off and holds no enrolment, the engine is not busy, no ask of the card
     * is awaited and the password is not empty; otherwise nothing is launched and null is answered. Nothing here keeps
     * the password. The mark that refuses a second ask goes when the work ends, whatever its end, and at a lock, with a
     * new content and at [close].
     */
    internal fun startTwoStepAnswering(password: String, after: (TwoStepResult) -> Unit): Job? {
        if (twoStepAsking != null) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneTwoStepRows.offered(account)) return null
        val screen = account.twoStep ?: return null
        if (screen.enabled || screen.enrolment != null) return null
        if (appBusy()) return null
        if (password.isEmpty()) return null
        return askTwoStep { runIn(SaidSection.TWO_STEP, { settings.startTwoStep(screen, password) }, after = after) }
    }

    /**
     * Get a new key on Settings' card Two-step sign-in: the engine starts a set-up of a new key with the [code] and the
     * master [password] ([io.silencelen.andvari.core.app.AccountSettingsApi.replaceTwoStepKey]) for the two-step screen
     * that stands now, once, by [runIn] with the two-step section, as Android asks it. Only while the Settings page stands
     * with nothing over it, the card is offered and open, the screen says on and holds no enrolment, the engine is not
     * busy, no ask of the card is awaited, the code is not blank and the password is not empty; otherwise nothing is
     * launched and null is answered. On done the screen holds the new enrolment while two-step sign-in stays on, and the
     * old key stays in force until the new one is confirmed. Nothing here keeps the code or the password. The mark that
     * refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun replaceTwoStepKeyAnswering(code: String, password: String, after: (TwoStepResult) -> Unit): Job? {
        if (twoStepAsking != null) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneTwoStepRows.offered(account)) return null
        val screen = account.twoStep ?: return null
        if (!screen.enabled || screen.enrolment != null) return null
        if (appBusy()) return null
        if (code.isBlank() || password.isEmpty()) return null
        return askTwoStep { runIn(SaidSection.TWO_STEP, { settings.replaceTwoStepKey(screen, code, password) }, after = after) }
    }

    /** The set-up enrolment object last counted on the standing two-step screen; null once let go. */
    private var twoStepEnrolmentSeen: TwoStepEnrolment? = null

    /** The number given to [twoStepEnrolmentSeen]. */
    private var twoStepEnrolmentSeenNumber = 0L

    /** The last number given to a set-up enrolment object; never given twice in this model's life. */
    private var twoStepEnrolmentCounted = 0L

    /**
     * The number of the set-up [enrolment] for its Verify press's id on Settings' card Two-step sign-in: the enrolment
     * standing on the two-step screen now gets the next number whenever it is another object than the one last counted
     * (by identity, not by equality), and keeps it while it stands; an [enrolment] that does not stand gets a number of
     * its own that nothing else holds. So a press drawn for one set-up is never reached by a newer one's id. The object
     * counted is let go at a lock, with a new content and at [close], so a set-up drawn again after them gets a new one.
     */
    internal fun twoStepEnrolmentNumber(enrolment: TwoStepEnrolment): Long {
        val standing = snapshotOrNull()?.account?.twoStep?.enrolment
        if (standing != null && standing !== twoStepEnrolmentSeen) {
            twoStepEnrolmentSeen = standing
            twoStepEnrolmentSeenNumber = ++twoStepEnrolmentCounted
        }
        if (enrolment === twoStepEnrolmentSeen) return twoStepEnrolmentSeenNumber
        return ++twoStepEnrolmentCounted
    }

    /** Whether Settings' card Change master password stands open. */
    internal var passwordChangeOpen = false
        private set

    /** Whether the open card stands in its done form, after a change that is done. */
    internal var passwordChangeDone = false
        private set

    /** The card's own mark while its ask is awaited; null otherwise. It holds no password. */
    private var passwordChangeAsking: Any? = null

    /**
     * The ask of Settings' card Change master password is awaited: true exactly while the card's mark stands. Meanwhile
     * the Settings page stays in view: its way back is held ([closeSettings] does nothing) and so is the card's Close, so
     * that a done change, after which this phone opens only with the new master password, is never answered out of
     * sight. A lock still lets it go.
     */
    internal val passwordChangeUnderWay: Boolean get() = passwordChangeAsking != null

    /**
     * Whether Settings' card Change master password is offered for [account] ([IphonePassChangeRows.offered]). Where it
     * is not, the card's open and done forms are let go, so that it never comes back later in the form it stood in; an
     * awaited ask keeps them until its answer was taken, and they go at the next such read after it.
     */
    internal fun passwordChangeOffered(account: AccountSnapshot): Boolean {
        if (IphonePassChangeRows.offered(account)) return true
        if (passwordChangeAsking == null) {
            passwordChangeOpen = false
            passwordChangeDone = false
        }
        return false
    }

    /**
     * Settings' card Change master password closes and forgets its done form, and the mark of an awaited ask goes: at a
     * lock, with a new content, at [close] and when Settings is left.
     */
    private fun letGoPasswordChange() {
        passwordChangeOpen = false
        passwordChangeDone = false
        passwordChangeAsking = null
    }

    /**
     * The closed press of Settings' card Change master password: the card opens in its open form. Nothing is asked of the
     * engine. Only while the Settings page stands with nothing over it, the card is offered and no ask of it is awaited.
     */
    internal fun openPasswordChange() {
        if (passwordChangeAsking != null) return
        settingsDrawn() ?: return
        val account = snapshotOrNull()?.account ?: return
        if (!IphonePassChangeRows.offered(account)) return
        passwordChangeOpen = true
        passwordChangeDone = false
    }

    /**
     * Close on Settings' card Change master password: the card closes and forgets its done form, as Android's. Nothing is
     * asked of the engine. Only while the Settings page stands with nothing over it and no ask of the card is awaited.
     */
    internal fun closePasswordChange() {
        if (passwordChangeAsking != null) return
        settingsDrawn() ?: return
        passwordChangeOpen = false
        passwordChangeDone = false
    }

    /**
     * The main press of Settings' card Change master password: the engine changes the master password from [current] to
     * [replacement] ([io.silencelen.andvari.core.app.AccountSettingsApi.changeMasterPassword]), once, by [runIn] with the
     * card's own section, so that its answer is said in the card by Android's line for it. Only while no ask of the card
     * is awaited, the Settings page stands with nothing over it, the card is offered, open and not in its done form, the
     * engine is not busy and neither password is empty; otherwise nothing is launched and null is answered. A done change
     * puts the card into its done form. Nothing here keeps either password beyond the one call. The mark that refuses a
     * second ask goes when the work ends, whatever its end, and at a lock, with a new content and at [close]; while it
     * stands the Settings page is held ([passwordChangeUnderWay]).
     */
    internal fun changeMasterPasswordAnswering(current: String, replacement: String, after: (PasswordChangeResult) -> Unit): Job? {
        if (passwordChangeAsking != null) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphonePassChangeRows.offered(account)) return null
        if (!passwordChangeOpen || passwordChangeDone) return null
        if (appBusy()) return null
        if (current.isEmpty() || replacement.isEmpty()) return null
        val mark = Any()
        passwordChangeAsking = mark
        val job = try {
            runIn(SaidSection.PASSWORD_CHANGE, { settings.changeMasterPassword(current, replacement) }, { r -> passwordChangeWords(r) }) { r ->
                if (r.done && passwordChangeAsking === mark) passwordChangeDone = true
                after(r)
            }
        } catch (t: Throwable) {
            if (passwordChangeAsking === mark) passwordChangeAsking = null
            throw t
        }
        job.invokeOnCompletion { if (passwordChangeAsking === mark) passwordChangeAsking = null }
        return job
    }

    /**
     * What a password change says in the card, as Android's words for it: nothing for a done change (the done form
     * follows); a wrong current password, a new one too weak, a change made elsewhere meanwhile, no answer, and a change
     * in force while this phone still opens with the previous one (never to try again), each in its own entry; every
     * other answer as the phone says it.
     */
    private fun passwordChangeWords(r: PasswordChangeResult): Words? = when (r) {
        PasswordChangeResult.DONE -> null
        PasswordChangeResult.WRONG_PASSWORD -> Words.ph(IphonePlaceholder.PASSWORD_CHANGE_WRONG)
        PasswordChangeResult.WEAK_PASSWORD -> Words.ph(IphonePlaceholder.PASSWORD_CHANGE_WEAK)
        PasswordChangeResult.CHANGED_ELSEWHERE -> Words.ph(IphonePlaceholder.PASSWORD_CHANGE_CHANGED_ELSEWHERE)
        PasswordChangeResult.UNREACHABLE -> Words.ph(IphonePlaceholder.PASSWORD_CHANGE_NO_ANSWER)
        PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE -> Words.ph(IphonePlaceholder.PASSWORD_CHANGED_PREVIOUS_OPENS_HERE)
        else -> r.sentence?.let { Words.key(it) } ?: Words.ofResult()
    }

    /** The one mark of every ask of Settings' card Recovery (its open and Cancel), while that ask is awaited; null otherwise. */
    private var recoveryAsking: Any? = null

    /**
     * Whether an ask of Settings' card Recovery (its open or a Cancel) is awaited, or an answer to a changed recovery key
     * or to Keep that runs above the vault's pages ([operatorPromptAsking]): every ask of the card refuses meanwhile and
     * the card draws its presses off by it.
     */
    internal val recoveryAwaited: Boolean get() = recoveryAsking != null || operatorPromptAsking()

    /** The number given to each live request's id on Settings' card Recovery, while it is held. */
    private val recoveryRequestNumbers = HashMap<String, Long>()

    /** The last number given on Settings' card Recovery; it only grows, so no number is ever given twice. */
    private var recoveryRequestsCounted = 0L

    /**
     * The press of Settings' card Recovery: the engine opens the recovery screen, once
     * ([io.silencelen.andvari.core.app.RecoveryApi.openRecovery]), by [runIn] with the recovery section, as Android asks
     * it. Only while no ask of the card is awaited, the Settings page stands with nothing over it, the card is offered and
     * no recovery screen stands, and neither the engine nor the content is busy; otherwise nothing is launched and null is
     * answered. The mark that refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new
     * content and at [close].
     */
    internal fun openRecoveryAnswering(after: (PlainResult) -> Unit): Job? {
        if (recoveryAwaited) return null
        val (_, state) = settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (account.recovery != null || !IphoneRecoveryRows.offered(account)) return null
        if (!IphoneRecoveryRows.openEnabled(appBusy(), state.busy, false)) return null
        return askRecovery { runIn(SaidSection.RECOVERY, { recovery.openRecovery() }, after = after) }
    }

    /**
     * Close on Settings' card Recovery: the engine closes the recovery screen, as Android's Close does. Only while the
     * Settings page stands with nothing over it, a recovery screen stands, the engine is not busy and no ask of the card
     * is awaited, as the press is enabled; otherwise nothing is asked.
     */
    internal fun closeRecovery() {
        if (recoveryAwaited) return
        settingsDrawn() ?: return
        if (snapshotOrNull()?.account?.recovery == null || appBusy()) return
        act { recovery.closeRecovery() }
    }

    /**
     * Cancel under a live request on Settings' card Recovery: the engine cancels the request that stands now under
     * [number] ([io.silencelen.andvari.core.app.RecoveryApi.cancelRecoveryRequest]), that very row of the screen, once, by
     * [runIn] with the recovery section, with no question first, as Android asks it. Only while no ask of the card is
     * awaited, the Settings page stands with nothing over it, the card is offered and open, a request standing on the
     * screen holds [number] and the engine is not busy; otherwise nothing is launched and null is answered. The mark that
     * refuses a second ask goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun cancelRecoveryRequestAnswering(number: Long, after: (PlainResult) -> Unit): Job? {
        if (recoveryAwaited || promptAsking()) return null
        settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneRecoveryRows.offered(account)) return null
        val screen = account.recovery ?: return null
        if (number <= 0) return null
        val request = screen.requests.firstOrNull { recoveryRequestNumbers[it.requestId] == number } ?: return null
        if (appBusy()) return null
        return askRecovery { runIn(SaidSection.RECOVERY, { recovery.cancelRecoveryRequest(request) }, after = after) }
    }

    /**
     * The number of the live request [request] for the ids of its rows on Settings' card Recovery: a request standing on
     * the recovery screen now gets the next number the first time its id is seen and keeps it while it is held; a
     * [request] that does not stand gets a number of its own that nothing else holds. So a press drawn for one request is
     * never reached by another's number. The numbers held are let go at a lock, with a new content and at [close], so a
     * request drawn again after them gets a new one.
     */
    internal fun recoveryRequestNumber(request: RecoveryRequestRow): Long {
        val standing = snapshotOrNull()?.account?.recovery?.requests?.any { it === request } == true
        if (!standing) return ++recoveryRequestsCounted
        return recoveryRequestNumbers.getOrPut(request.requestId) { ++recoveryRequestsCounted }
    }

    /** The mark of an awaited ask of Settings' card Recovery goes, and the numbers of its requests and its warning are let go. */
    private fun letGoRecovery() {
        recoveryAsking = null
        recoveryRequestNumbers.clear()
        letGoRecoveryWarning()
    }

    /**
     * The warning held on Settings' card Recovery and its number are let go: a warning that still stands gets a new
     * number at its next drawing, so its tick is off and its field empty, and a press kept from before asks nothing.
     */
    private fun letGoRecoveryWarning() {
        recoveryWarningHeld = null
        recoveryWarningHeldNumber = 0L
    }

    /** Launch [ask] under the recovery card's one mark; the mark goes when its work ends, whatever its end, or when it throws. */
    private fun askRecovery(ask: () -> Job): Job {
        val mark = Any()
        recoveryAsking = mark
        val job = try {
            ask()
        } catch (t: Throwable) {
            if (recoveryAsking === mark) recoveryAsking = null
            throw t
        }
        job.invokeOnCompletion { if (recoveryAsking === mark) recoveryAsking = null }
        return job
    }

    /**
     * Turn off on Settings' card Recovery: the engine turns recovery by the operator off
     * ([io.silencelen.andvari.core.app.RecoveryApi.turnOffOperatorRecovery]) for the very recovery screen that stands now,
     * with [password] as typed, once, by [runIn] with the recovery section, at one tap, as Android asks it: the master
     * password is what confirms it. Only while no ask of the card is awaited, the Settings page stands with nothing over
     * it, the card is offered and open, its screen holds no warning and says that the operator can recover the account,
     * neither the engine nor the content is busy and [password] is not empty; otherwise nothing is launched and null is
     * answered. [password] is kept nowhere: only the engine's call gets it.
     */
    internal fun turnOffOperatorRecoveryAnswering(password: String, after: (RecoveryChangeResult) -> Unit): Job? {
        if (recoveryAwaited) return null
        val (_, state) = settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneRecoveryRows.offered(account)) return null
        val screen = account.recovery ?: return null
        if (screen.warning != null) return null
        if (screen.whoCanRecover != WhoCanRecover.ME_OR_OPERATOR) return null
        if (appBusy() || state.busy || password.isEmpty()) return null
        return askRecovery { runIn(SaidSection.RECOVERY, { recovery.turnOffOperatorRecovery(screen, password) }, after = after) }
    }

    /**
     * Make a new kit on Settings' card Recovery: the engine makes a new recovery kit
     * ([io.silencelen.andvari.core.app.RecoveryApi.makeKit]) with [password] as typed, once, by [runIn] with the recovery
     * section, at one tap, as Android asks it. The old kit stops working once the server holds the new one; the new kit
     * then stands in the snapshot ([io.silencelen.andvari.core.app.AccountSnapshot.kit]) and its own page is drawn over
     * Settings, and a lock before it is confirmed leaves the next unlock on the kit to confirm. Only while no ask of the
     * card is awaited, the Settings page stands with nothing over it, the card is offered and open, its screen holds no
     * warning, neither the engine nor the content is busy and [password] is not empty; otherwise nothing is launched and
     * null is answered. [password] is kept nowhere: only the engine's call gets it.
     */
    internal fun makeRecoveryKitAnswering(password: String, after: (RecoveryChangeResult) -> Unit): Job? {
        if (recoveryAwaited) return null
        val (_, state) = settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneRecoveryRows.offered(account)) return null
        val screen = account.recovery ?: return null
        if (screen.warning != null) return null
        if (appBusy() || state.busy || password.isEmpty()) return null
        return askRecovery { runIn(SaidSection.RECOVERY, { recovery.makeKit(password) }, after = after) }
    }

    /** The warning on Settings' card Recovery that holds [recoveryWarningHeldNumber]; null when none is held. */
    private var recoveryWarningHeld: io.silencelen.andvari.core.app.OperatorRecoveryWarning? = null

    /** The number of [recoveryWarningHeld], while it is held. */
    private var recoveryWarningHeldNumber = 0L

    /**
     * The choice on Settings' card Recovery: the engine shows the warning that comes before operator recovery is turned
     * on ([io.silencelen.andvari.core.app.RecoveryApi.reviewOperatorRecovery]) for the very recovery screen that stands
     * now, as a plain act, as Android asks it. Only while no ask of the card is awaited, the Settings page stands with
     * nothing over it, the card is offered and open, its screen offers the choice and neither the engine nor the content
     * is busy; otherwise nothing is asked.
     */
    internal fun openOperatorRecoveryWarning() {
        if (recoveryAwaited) return
        val (_, state) = settingsDrawn() ?: return
        val account = snapshotOrNull()?.account ?: return
        if (!IphoneRecoveryRows.offered(account)) return
        val screen = account.recovery ?: return
        if (IphoneRecoveryRows.offer(screen) != IphoneRecoveryRows.Offer.CHOICE) return
        if (appBusy() || state.busy) return
        act { recovery.reviewOperatorRecovery(screen) }
    }

    /**
     * The number of the warning [warning] for the ids of its rows on Settings' card Recovery, by the object itself: the
     * warning standing on the recovery screen now gets the next number the first time it is seen and keeps it while it is
     * held; any other warning gets a number of its own that nothing else holds. Numbers come from the card's one count,
     * so none is given twice, and a tick or a password set under one warning never counts under another. The warning
     * held is let go at a lock, with a new content, at [close] and at every opening of Settings, so a tick set on an
     * earlier visit never counts on a new one.
     */
    internal fun recoveryWarningNumber(warning: io.silencelen.andvari.core.app.OperatorRecoveryWarning): Long {
        if (snapshotOrNull()?.account?.recovery?.warning !== warning) return ++recoveryRequestsCounted
        if (recoveryWarningHeld !== warning) {
            recoveryWarningHeld = warning
            recoveryWarningHeldNumber = ++recoveryRequestsCounted
        }
        return recoveryWarningHeldNumber
    }

    /**
     * The warning standing now on Settings' card Recovery, when it is the one held under [number], no ask of the card is
     * awaited, the Settings page stands with nothing over it, the card is offered and open, and neither the engine nor
     * the content is busy; null otherwise.
     */
    private fun standingRecoveryWarning(number: Long): io.silencelen.andvari.core.app.OperatorRecoveryWarning? {
        if (recoveryAwaited) return null
        val (_, state) = settingsDrawn() ?: return null
        val account = snapshotOrNull()?.account ?: return null
        if (!IphoneRecoveryRows.offered(account)) return null
        val warning = account.recovery?.warning ?: return null
        if (number <= 0 || warning !== recoveryWarningHeld || number != recoveryWarningHeldNumber) return null
        if (appBusy() || state.busy) return null
        return warning
    }

    /**
     * Turn on under the warning on Settings' card Recovery: the engine turns recovery by the operator on
     * ([io.silencelen.andvari.core.app.RecoveryApi.turnOnOperatorRecovery]) with the very warning that stands now under
     * [number], [understood] and [password] as typed, once, by [runIn] with the recovery section, as Android asks it.
     * Only with [understood] on (the tick at the tap), [password] not empty, and the warning standing as
     * [standingRecoveryWarning] reads it; otherwise nothing is launched and null is answered. [password] is kept nowhere.
     */
    internal fun turnOnOperatorRecoveryAnswering(number: Long, understood: Boolean, password: String, after: (RecoveryChangeResult) -> Unit): Job? {
        if (!understood) return null
        if (password.isEmpty()) return null
        val warning = standingRecoveryWarning(number) ?: return null
        return askRecovery { runIn(SaidSection.RECOVERY, { recovery.turnOnOperatorRecovery(warning, understood, password) }, after = after) }
    }

    /**
     * Keep it private under the warning on Settings' card Recovery: the engine closes the very warning that stands now
     * under [number] ([io.silencelen.andvari.core.app.RecoveryApi.keepRecoveryPrivate]), as a plain act with no answer,
     * only while [standingRecoveryWarning] reads it; otherwise nothing is asked.
     */
    internal fun closeOperatorRecoveryWarning(number: Long) {
        val warning = standingRecoveryWarning(number) ?: return
        act { recovery.keepRecoveryPrivate(warning) }
    }

    /** The one mark of the ask of Settings' card Quick unlock (its Turn on), while that ask is awaited; null otherwise. */
    private var quickUnlockAsking: Any? = null

    /** Whether the ask of Settings' card Quick unlock (its Turn on) is awaited. */
    internal val quickUnlockAwaited: Boolean get() = quickUnlockAsking != null

    /**
     * The quick unlock setting standing now in the snapshot, while no ask of the card is awaited, the Settings page stands
     * with nothing over it and neither the engine nor the content is busy; null otherwise.
     */
    private fun standingQuickUnlock(): io.silencelen.andvari.core.app.QuickUnlockSetting? {
        if (quickUnlockAsking != null) return null
        val (_, state) = settingsDrawn() ?: return null
        val setting = snapshotOrNull()?.account?.quickUnlock ?: return null
        if (!IphoneQuickUnlockRows.enabled(appBusy(), state.busy, false)) return null
        return setting
    }

    /**
     * Turn on on Settings' card Quick unlock: the engine turns quick unlock on
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.turnOnQuickUnlock]) with the setting that stands at the tap,
     * once, by [runIn] with the card's section, as Android asks it; the platform's prompt is the engine's. A done, a
     * cancelled prompt and a device that cannot have it say nothing, as on Android; every other answer is said at the
     * card in its own words. Only while that setting is off and [standingQuickUnlock] reads it; otherwise nothing is
     * launched and null is answered. The mark that refuses a second ask goes when the work ends, whatever its end, and at
     * a lock, with a new content and at [close].
     */
    internal fun turnOnQuickUnlockAnswering(after: (io.silencelen.andvari.core.app.QuickEnrolResult) -> Unit): Job? {
        val setting = standingQuickUnlock() ?: return null
        if (setting.state != io.silencelen.andvari.core.app.QuickUnlockState.OFF) return null
        val mark = Any()
        quickUnlockAsking = mark
        val job = try {
            runIn(SaidSection.QUICK_UNLOCK, { settings.turnOnQuickUnlock(setting) }, words = ::quickEnrolWords, after = after)
        } catch (t: Throwable) {
            if (quickUnlockAsking === mark) quickUnlockAsking = null
            throw t
        }
        job.invokeOnCompletion { if (quickUnlockAsking === mark) quickUnlockAsking = null }
        return job
    }

    /** What turning quick unlock on says at the card: nothing for a done, a cancelled prompt or a device that cannot have it. */
    private fun quickEnrolWords(r: io.silencelen.andvari.core.app.QuickEnrolResult): Words? = when (r) {
        io.silencelen.andvari.core.app.QuickEnrolResult.DONE,
        io.silencelen.andvari.core.app.QuickEnrolResult.CANCELLED,
        io.silencelen.andvari.core.app.QuickEnrolResult.NOT_AVAILABLE,
        -> null
        else -> Words.ofResult()
    }

    /**
     * Not now on Settings' card Quick unlock: the engine puts the offer off
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.quickUnlockNotNow]) with the setting standing now, as a plain act
     * with no answer, only while that setting is off and offered now and [standingQuickUnlock] reads it; otherwise nothing
     * is asked.
     */
    internal fun quickUnlockNotNow() {
        val setting = standingQuickUnlock() ?: return
        if (setting.state != io.silencelen.andvari.core.app.QuickUnlockState.OFF || !setting.offerNow) return
        act { settings.quickUnlockNotNow(setting) }
    }

    /**
     * Turn off on Settings' card Quick unlock: the engine turns quick unlock off
     * ([io.silencelen.andvari.core.app.AccountSettingsApi.turnOffQuickUnlock]) with the setting standing now, as a plain
     * act with no answer, only while that setting is on and [standingQuickUnlock] reads it; otherwise nothing is asked.
     */
    internal fun turnOffQuickUnlock() {
        val setting = standingQuickUnlock() ?: return
        if (setting.state != io.silencelen.andvari.core.app.QuickUnlockState.ON) return
        act { settings.turnOffQuickUnlock(setting) }
    }

    /**
     * The opening of the vault in which the quick-unlock question in front of the list was put on show and marked as shown
     * ([quickFrontHanded]); null while none was. The question is never put on show twice in one opening.
     */
    private var quickFrontAskedIn: Any? = null

    /**
     * The question stands up on the list of the opening [quickFrontAskedIn], held in memory only: the engine stops asking
     * in front as soon as the question is marked, so the list draws it from here. It goes at an answer, with the content
     * (a lock, a sign-out, another account) and at [close]; another page of the open vault leaves it standing.
     */
    private var quickFrontUp = false

    /**
     * Whether the quick-unlock question stands in front of the vault's list built now from [s], with [aboveFree] saying
     * that nothing else is drawn above that list: while the list is the page on show ([pendingListIn]) and the vault is
     * open, the question held up for the content handed now stands while quick unlock is off and nothing stands above
     * the list (one thing asks at a time: it stays held up meanwhile and stands again once that other thing is gone);
     * else it is due where the engine asks in front ([io.silencelen.andvari.core.app.QuickUnlockSetting.askInFront]) with
     * quick unlock off, nothing stands above the list, neither the engine nor the content is busy, and it was not put on
     * show in this opening yet. It changes nothing: the list that holds it marks it when it is handed out
     * ([quickFrontHanded]), and it is over once quick unlock is no longer off ([quickFrontEndsUnlessOff]).
     */
    internal fun quickFrontOnList(s: AppSnapshot, aboveFree: Boolean): Boolean {
        if (s.phase != AppPhase.UNLOCKED) return false
        val shown = pendingListIn() ?: return false
        if (quickFrontAskedIn === shown.opening) {
            return quickFrontUp && aboveFree && s.account?.quickUnlock?.state == io.silencelen.andvari.core.app.QuickUnlockState.OFF
        }
        if (!aboveFree || s.busy) return false
        return quickFrontDue(s, shown) != null
    }

    /**
     * The quick unlock setting of [s] while the engine asks in front of the vault and the question may come in [shown]: the
     * vault is open, quick unlock is off, neither the engine nor the content is busy and the question was not put on show
     * in that opening; null otherwise.
     */
    private fun quickFrontDue(s: AppSnapshot, shown: GuardedContent): io.silencelen.andvari.core.app.QuickUnlockSetting? {
        if (s.phase != AppPhase.UNLOCKED || quickFrontAskedIn === shown.opening) return null
        val setting = s.account?.quickUnlock ?: return null
        if (!setting.askInFront || setting.state != io.silencelen.andvari.core.app.QuickUnlockState.OFF) return null
        val busy = try {
            shown.state.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (busy || appBusy()) return null
        return setting
    }

    /**
     * A list was handed out to be drawn ([rows]): where it holds the quick-unlock question in front of the vault for the
     * first time in this opening, the question is held up here from now on and the engine is told, once, that it was
     * put on show ([io.silencelen.andvari.core.app.AccountSettingsApi.quickUnlockAskedInFront]) with the setting standing
     * now, the one the list was built from. A later list holds it from [quickFrontUp] and tells the engine nothing more.
     * Not the person's act: nothing said is cleared. A fault of the engine is contained and said above.
     */
    internal fun quickFrontHanded(rows: List<IphoneRow>) {
        if (closed || rows.none { it.id == IphoneVaultRows.QUICK_FRONT }) return
        contained {
            val shown = pendingListIn() ?: return
            val s = snapshotOrNull() ?: return
            val setting = quickFrontDue(s, shown) ?: return
            quickFrontAskedIn = shown.opening
            quickFrontUp = true
            try {
                api.settings.quickUnlockAskedInFront(setting)
            } catch (t: Throwable) {
                if (!Overtaken.isLock(t)) throw t
                lockOvertook()
            }
        }
    }

    /**
     * The quick unlock setting standing now, while the question in front of the vault's list stands up for the content
     * handed now, that list is the page on show, quick unlock is off, no ask of quick unlock is awaited and neither the
     * engine nor the content is busy; null otherwise.
     */
    private fun quickFrontStanding(): io.silencelen.andvari.core.app.QuickUnlockSetting? {
        if (!quickFrontUp || !quickFrontFree()) return null
        val shown = pendingListIn() ?: return null
        if (quickFrontAskedIn !== shown.opening) return null
        val s = snapshotOrNull() ?: return null
        if (s.phase != AppPhase.UNLOCKED) return null
        val setting = s.account?.quickUnlock ?: return null
        return setting.takeIf { it.state == io.silencelen.andvari.core.app.QuickUnlockState.OFF }
    }

    /**
     * Whether the presses of the question in front of the vault's list are drawn on: no ask of quick unlock is awaited
     * ([quickUnlockAwaited]), a content is handed and neither the engine nor that content is busy.
     */
    internal fun quickFrontFree(): Boolean {
        if (quickUnlockAsking != null) return false
        val shown = listedContent() ?: return false
        val busy = try {
            shown.state.busy
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return false
        }
        return IphoneQuickUnlockRows.enabled(appBusy(), busy, false)
    }

    /**
     * Turn on on the quick-unlock question in front of the vault's list: the question goes, and the engine turns quick
     * unlock on ([io.silencelen.andvari.core.app.AccountSettingsApi.turnOnQuickUnlock]) with the setting that stands at the
     * tap, once, by [runIn] with the question's own section, so that an answer is said on the list where the question
     * stood; a done, a cancelled prompt and a device that cannot have it say nothing ([quickEnrolWords]). It runs under
     * the mark of Settings' card ([quickUnlockAwaited]), so that the card asks nothing meanwhile. Only while
     * [quickFrontStanding] reads a setting; otherwise nothing changes, nothing is launched and null is answered. The mark
     * goes when the work ends, whatever its end, and at a lock, with a new content and at [close].
     */
    internal fun turnOnQuickUnlockInFrontAnswering(after: (io.silencelen.andvari.core.app.QuickEnrolResult) -> Unit): Job? {
        val setting = quickFrontStanding() ?: return null
        quickFrontUp = false
        val mark = Any()
        quickUnlockAsking = mark
        val job = try {
            runIn(SaidSection.QUICK_UNLOCK_FRONT, { settings.turnOnQuickUnlock(setting) }, words = ::quickEnrolWords, after = after)
        } catch (t: Throwable) {
            if (quickUnlockAsking === mark) quickUnlockAsking = null
            throw t
        }
        job.invokeOnCompletion { if (quickUnlockAsking === mark) quickUnlockAsking = null }
        return job
    }

    /**
     * Not now on the quick-unlock question in front of the vault's list: the question goes, and the engine puts the offer
     * off for good ([io.silencelen.andvari.core.app.AccountSettingsApi.quickUnlockNotNowInFront]) with the setting standing
     * now, as a plain act with no answer, only while [quickFrontStanding] reads it; otherwise nothing is asked.
     */
    internal fun quickUnlockNotNowInFront() {
        val setting = quickFrontStanding() ?: return
        quickFrontUp = false
        act { settings.quickUnlockNotNowInFront(setting) }
    }

    /**
     * The marks of an awaited ask of Settings' card Quick unlock and of the lock screen's quick unlock go, and so does the
     * question in front of the vault's list held up for the content that goes.
     */
    private fun letGoQuickUnlock() {
        quickUnlockAsking = null
        lockQuickAsking = null
        quickFrontUp = false
        quickFrontAskedIn = null
    }

    /**
     * The question in front of the vault's list held up is over for this opening once a snapshot [s] of the open vault
     * says that quick unlock is no longer off (turned on, no longer allowed or no longer available): the person dealt with
     * quick unlock otherwise, so the question does not come back when it is off again in the same opening. Nothing is
     * told to the engine. A lock, a sign-out and another account end it through [letGoQuickUnlock].
     */
    private fun quickFrontEndsUnlessOff(s: AppSnapshot) {
        if (!quickFrontUp || s.phase != AppPhase.UNLOCKED) return
        if (s.account?.quickUnlock?.state != io.silencelen.andvari.core.app.QuickUnlockState.OFF) quickFrontUp = false
    }

    private val quickUnlockKindFlow = MutableStateFlow(IphoneBiometryKind.UNKNOWN)

    /** Which biometric the phone unlocks with, as the phone last said it ([quickUnlockKindIs]); [IphoneBiometryKind.UNKNOWN] until then. */
    internal val quickUnlockKind: IphoneBiometryKind get() = quickUnlockKindFlow.value

    /**
     * The phone says which biometric it unlocks with ([kind]): the quick-unlock question in front of the vault's list, the
     * offer on Settings' quick unlock card and the lock screen's quick unlock press name it, the press with its symbol
     * too. Like [autofillProviderIs] it throws nothing in any state of the model: it reads no snapshot, asks the engine
     * nothing and only sets a flow's value. A closed model takes nothing. A fact of the phone, not of an account: a lock,
     * a sign-out and another account keep it.
     */
    fun quickUnlockKindIs(kind: IphoneBiometryKind) {
        if (closed) return
        quickUnlockKindFlow.value = kind
    }

    private val autofillProviderFlow = MutableStateFlow<Boolean?>(null)

    /**
     * Whether andvari is the phone's AutoFill provider, as the phone last said it ([autofillProviderIs]); null while it said
     * nothing yet. A fact of the phone, not of an account: a lock, a sign-out and another account keep it.
     */
    val autofillProvider: StateFlow<Boolean?> get() = autofillProviderFlow

    /**
     * The phone says whether andvari is its AutoFill provider ([on]). Swift calls it outside any coroutine, so it throws
     * nothing in any state of the model: it reads no snapshot, asks the engine nothing and only sets a flow's value. A
     * closed model takes nothing.
     */
    fun autofillProviderIs(on: Boolean) {
        if (closed) return
        // Switched on, or first known to be on: the system's list is handed again, as it was taken while off.
        val round = providerAndRoundFlow.value.second + (if (on && autofillProviderFlow.value != true) 1 else 0)
        systemLoginsFailing = false
        autofillProviderFlow.value = on
        providerAndRoundFlow.value = Pair(on, round)
    }

    /**
     * Whether andvari is the phone's AutoFill provider ([autofillProvider]) together with the round of the system's list
     * of logins ([IphoneSystemLogins.Hold.round]): what the screens' watcher follows as
     * [IphoneScreenPart.AUTOFILL_PROVIDER], so that a grown round makes the phone look again as a change of the provider
     * does.
     */
    private val providerAndRoundFlow = MutableStateFlow<Pair<Boolean?, Int>>(Pair(null, 0))

    internal val autofillProviderAndRound: StateFlow<Pair<Boolean?, Int>> get() = providerAndRoundFlow

    /** A write of the system's list was not taken, and nothing was taken nor the provider told since. */
    private var systemLoginsFailing = false

    /**
     * The phone says whether the system took its last write of the list of logins ([taken]), while andvari was the
     * provider. A write not taken grows the round once per streak of such writes, so that a store that keeps failing is
     * asked once more, not for ever; while the provider is known to be off it grows nothing (the switch-on does). A write
     * taken ends a streak. Like [autofillProviderIs] it throws nothing in any state, and a closed model takes nothing.
     */
    fun systemLoginsWritten(taken: Boolean) {
        if (closed) return
        if (taken) {
            systemLoginsFailing = false
            return
        }
        if (autofillProviderFlow.value == false || systemLoginsFailing) return
        systemLoginsFailing = true
        val (on, round) = providerAndRoundFlow.value
        providerAndRoundFlow.value = Pair(on, round + 1)
    }

    private val autofillSettingsAskFlow = MutableStateFlow(false)

    /**
     * An ask of the phone's own AutoFill settings stands: Swift takes it ([takeAutofillSettingsAsk]) and makes the
     * phone's call. A lock, a sign-out, the content's going and Settings' going drop an ask still standing
     * ([letGoAutofillSettingsAsk]), so that the phone's settings never open later with nobody asking.
     */
    val autofillSettingsAsked: StateFlow<Boolean> get() = autofillSettingsAskFlow

    /**
     * Swift took the ask and the phone has not answered yet: a new ask waits for that answer ([autofillSettingsAnswered]).
     * An answer that never comes must not leave the press dead, so the app's coming back to the foreground
     * ([returnedToForeground]) and Settings' being opened anew ([openSettings]) let the wait go; an answer that arrives
     * after that changes nothing.
     */
    private var autofillSettingsOpening = false

    /**
     * The press Open AutoFill settings: the phone is asked, the engine is not. Only while Settings stands, the phone said
     * andvari is not its provider, and no ask stands or waits for the phone's answer; otherwise nothing changes.
     */
    internal fun openAutofillSettings() {
        if (closed || settingsFor == null || autofillProviderFlow.value != false) return
        if (autofillSettingsAskFlow.value || autofillSettingsOpening) return
        autofillSettingsAskFlow.value = true
    }

    /**
     * Swift takes the ask that stands, once: true means the phone makes its call now and tells [autofillSettingsAnswered]
     * when it answered; false means nothing stands. It throws nothing: it reads no snapshot and asks the engine nothing.
     */
    fun takeAutofillSettingsAsk(): Boolean {
        if (closed || !autofillSettingsAskFlow.value) return false
        autofillSettingsAskFlow.value = false
        autofillSettingsOpening = true
        return true
    }

    /**
     * The phone answered the call that opens its AutoFill settings: a new press may ask again. It throws nothing, in any
     * state of the model, and an answer that comes after the wait was let go changes nothing that stands.
     */
    fun autofillSettingsAnswered() {
        autofillSettingsOpening = false
    }

    /**
     * An ask of the phone's AutoFill settings that Swift has not taken goes. One the phone is making waits for its answer,
     * until the app returns to the foreground or Settings is opened anew.
     */
    private fun letGoAutofillSettingsAsk() {
        autofillSettingsAskFlow.value = false
    }

    /**
     * The appearance this device keeps, read from the phone at this call ([keptAppearance]); a missing or unknown value is
     * Auto. The choice is the device's, not the account's: nothing of it is kept here or asked of the engine. A read that
     * throws is contained and said above the screen once, as every fault the model contains ([fault]), and reads as Auto,
     * so that Settings always draws one choice marked. A closed model reads nothing.
     */
    internal fun appearanceKept(): IphoneAppearance {
        if (closed) return IphoneAppearance.AUTO
        return try {
            IphoneAppearance.of(keptAppearance())
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            IphoneAppearance.AUTO
        }
    }

    /**
     * A choice of Settings' part Appearance: the phone keeps [choice] ([keepAppearance]), once, and the next drawing reads
     * it back. The choice that stands already writes nothing. The engine is asked nothing and no snapshot is read. A write
     * that throws is contained and said above the screen once ([fault]): the phone keeps what it kept, and the mark stays.
     */
    internal fun chooseAppearance(choice: IphoneAppearance) {
        if (closed || appearanceKept() == choice) return
        contained { keepAppearance(choice.kept) }
    }

    /** The one mark of the lock screen's quick unlock, while it is awaited; null otherwise. Each change is drawn ([lockQuickRunning]). */
    private var lockQuickAsking: Any? = null
        set(v) {
            field = v
            lockQuickRunningFlow.value = v != null
        }

    private val lockQuickRunningFlow = MutableStateFlow(false)

    /**
     * Whether the lock screen's quick unlock is awaited, as a flow: its start and its end draw the lock screen again, so
     * that its press is off while one is awaited and on again at the end, also for an ask the model made by itself.
     */
    internal val lockQuickRunning: StateFlow<Boolean> get() = lockQuickRunningFlow

    /**
     * Goes up at every snapshot the model reads in another phase than [AppPhase.LOCKED]: a lock screen read after it
     * moved came after the app left the lock. Only compared for change, so its wrap does no harm.
     */
    private var lockLeaves = 0

    /** Whether the lock screen's quick unlock is awaited. */
    internal val lockQuickAwaited: Boolean get() = lockQuickAsking != null

    /**
     * Quick unlock on the lock screen: the engine opens the vault with the platform's biometric
     * ([AppApi.quickUnlock]) for the lock screen that stands at the tap, once, as Android asks it. Only while no quick
     * unlock is awaited, the engine is not busy and [screen] is the lock screen on show; otherwise nothing is launched and
     * null is answered. Its answer is said where the lock screen's unlock answers are said, and only while the app is
     * still on the lock that asked: still locked, its mark still standing and [lockLeaves] unmoved since the ask. The
     * engine builds a new lock screen object when the answer itself changes the offer (quick unlock turned off), and that
     * lock screen still hears its answer; a lock screen after the app left the lock (an unlock by the master password,
     * then a new lock) hears nothing of it. A done and a cancelled prompt say nothing, as on Android, and the master
     * password's field is never read. The mark that refuses a second ask goes when the work ends, whatever its end, and
     * with [letGoQuickUnlock].
     */
    internal fun quickUnlockFromLock(screen: io.silencelen.andvari.core.app.LockedScreen, after: (io.silencelen.andvari.core.app.QuickUnlockResult) -> Unit): Job? {
        if (lockQuickAsking != null || appBusy()) return null
        val s = snapshotOrNull() ?: return null
        if (s.phase != AppPhase.LOCKED || s.locked !== screen) return null
        val mark = Any()
        val leaves = lockLeaves
        lockQuickAsking = mark
        // Any ask, pressed or not, spends the model's own: a prompt that ended is never followed by one the person did
        // not ask for, until the app comes back from the background.
        quickMayAskByItself = false
        val job = try {
            runSaying({ quickUnlock(screen) }, { r ->
                val onTheSameLock = lockQuickAsking === mark && lockLeaves == leaves && snapshotOrNull()?.phase == AppPhase.LOCKED
                if (onTheSameLock) lockQuickWords(r) else null
            }, after)
        } catch (t: Throwable) {
            if (lockQuickAsking === mark) lockQuickAsking = null
            throw t
        }
        job.invokeOnCompletion { if (lockQuickAsking === mark) lockQuickAsking = null }
        return job
    }

    /**
     * The model may still ask for quick unlock by itself ([quickUnlockByItself]). It stands from the model's start and
     * again only at [backgrounded]; any quick unlock launched from the lock screen spends it, whatever its end, and so
     * does the vault seen open while the app is in front ([refreshContent]), and so does every lock the model makes in
     * front ([lockNow]), even over a vault that opened while away: a lock made in front of the person (the Lock press,
     * the idle limit) is never met by a prompt. Leaving without going to the background ([wentAway]), as the
     * system's own prompt makes the app do, never sets it, and neither does a new lock screen object for the same lock.
     */
    private var quickMayAskByItself = true

    /**
     * Whether the model asks for quick unlock by itself at all ([quickUnlockByItself]); on for the app. Turned off only
     * where the screen model is tested for something else, so that a lock screen stays as it was drawn there.
     */
    internal var asksQuickByItself = true

    /**
     * Quick unlock asked for without a press, as the app comes to the front locked: the first time the lock screen [s]
     * that offers it is drawn in front, or at the return from the background, once per mark ([quickMayAskByItself]).
     * Never while the app is away or the engine busy, while one is awaited, over another screen than that lock screen
     * or without the offer, nor under an ask the model holds open over it ([askKind]: a sign-out's confirmation, or the
     * question before forgetting a damaged server): then nothing is asked and the mark stays for the next drawing or
     * return. The ask is [quickUnlockFromLock]'s: said there as a pressed one is, its press off while it is awaited and
     * drawn again at its end ([lockQuickRunning]).
     */
    private fun quickUnlockByItself(s: AppSnapshot) {
        if (!asksQuickByItself || closed || away || !quickMayAskByItself || askKind != null) return
        val locked = s.locked ?: return
        if (s.phase != AppPhase.LOCKED || !locked.quickUnlock || s.busy) return
        quickUnlockFromLock(locked) {}
    }

    /** What the lock screen's quick unlock says: nothing for a done or a cancelled prompt, else as any answer is said. */
    private fun lockQuickWords(r: io.silencelen.andvari.core.app.QuickUnlockResult): Words? = when (r) {
        io.silencelen.andvari.core.app.QuickUnlockResult.DONE,
        io.silencelen.andvari.core.app.QuickUnlockResult.CANCELLED,
        -> null
        io.silencelen.andvari.core.app.QuickUnlockResult.USE_PASSWORD -> Words.ph(IphonePlaceholder.QUICK_UNLOCK_USE_PASSWORD)
        io.silencelen.andvari.core.app.QuickUnlockResult.TURNED_OFF -> Words.ph(IphonePlaceholder.QUICK_UNLOCK_TURNED_OFF)
        else -> resultWords(r)
    }

    /** Launch [ask] under the card's one mark; the mark goes when its work ends, whatever its end, or when it throws. */
    private fun askTwoStep(ask: () -> Job): Job {
        val mark = Any()
        twoStepAsking = mark
        val job = try {
            ask()
        } catch (t: Throwable) {
            if (twoStepAsking === mark) twoStepAsking = null
            throw t
        }
        job.invokeOnCompletion { if (twoStepAsking === mark) twoStepAsking = null }
        return job
    }

    /** The group [signature] among [shown]'s copies, whether or not it may be merged. */
    private fun healthGroupListed(shown: GuardedContent, signature: String): DuplicateClusterView? = try {
        shown.state.health?.duplicates?.firstOrNull { it.signature == signature }
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /** [shown]'s Trash is closed where its state holds one; a state that cannot be read closes nothing. */
    private fun closeHeldTrash(shown: GuardedContent?) {
        if (shown == null || shown.retired) return
        val held = try {
            shown.state.trash
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            null
        }
        if (held != null) shown.closeTrash()
    }

    /**
     * A kind's press of the bar's New menu: the editor of a new item of [kind] ("login", "card" or "note"), of a new
     * number, stands in place of the list, once every other question has closed, with no vault chosen. Only while
     * something can be saved, no item's page, no editor and no Settings stands, and no ask stands ([askStands]): one
     * sheet at a time.
     */
    internal fun openAddingItem(kind: String) {
        if (kind !in IphoneItemNewRows.KINDS) return
        if (itemFlow.value != null || adding != null || settingsOnShow() || askStands()) return
        addableContent() ?: return
        closeAsks()
        val shown = addableContent() ?: return
        if (itemFlow.value != null || adding != null || settingsOnShow()) return
        trashPurgeHeld = null
        trashPageSaidHeld = null
        editorsOpened++
        closeRemoveAskUnderCover()
        letGoHeldAsk()
        adding = AddingItem(kind, editorsOpened, shown.opening, null, false, false, null)
        // The engine's draft of the new item's files: its id is minted now.
        openEditorDraft(editorsOpened, shown, null)
    }

    /** The new item's editor while it is [number] and the content handed now is of its opening, with that content; null otherwise. */
    private fun addingIn(number: Long): Pair<AddingItem, GuardedContent>? {
        if (closed) return null
        val held = adding ?: return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        return if (held.number == number && shown.opening === held.opening && !shown.retired) held to shown else null
    }

    /**
     * The choice of [vaultId] in the new item's editor [number]: it is held only while that editor stands, no save of it
     * runs and the vault is among those the content offers for a new item at this moment.
     */
    internal fun chooseAddingVault(number: Long, vaultId: String) {
        letGoAddingGenerated(number)
        val (held, shown) = addingIn(number) ?: return
        if (held.saving) return
        if (shown.vaultsForNewItems().none { it.vaultId == vaultId }) return
        if (adding !== held) return
        adding = held.with(vaultId = vaultId)
    }

    /**
     * Leave the new item's editor [number]: its question opens at the editor's end, once every other question has closed.
     * Nothing while its save runs.
     */
    internal fun askLeaveAddingItem(number: Long) {
        letGoAddingGenerated(number)
        val (held, _) = addingIn(number) ?: return
        if (held.leaveAsked || held.saving) return
        closeAsks()
        val now = addingIn(number)?.first ?: return
        if (now.saving) return
        adding = now.with(leaveAsked = true)
    }

    /** Keep editing, the question's no: the question of the new item's editor [number] closes. */
    internal fun keepAddingItem(number: Long) {
        letGoAddingGenerated(number)
        val (held, _) = addingIn(number) ?: return
        if (!held.leaveAsked) return
        adding = held.with(leaveAsked = false)
    }

    /**
     * The question's yes: the new item's editor [number] closes with nothing saved, while its question stands and no save
     * of it runs.
     */
    internal fun leaveAddingItem(number: Long) {
        letGoAddingGenerated(number)
        val (held, _) = addingIn(number) ?: return
        if (!held.leaveAsked || held.saving) return
        adding = null
        letGoEditorDraft()
    }

    /** The password the Generate press of the new item's editor [number] made is let go, at any other press of it. */
    private fun letGoAddingGenerated(number: Long) {
        adding?.takeIf { it.number == number }?.generated?.text = null
    }

    /**
     * The Generate press of the new item's editor [number] built in [opening], with the password field's text as handed
     * ([typed]), as [generateInItemEditor] does it for an item's editor: only while that editor of a login stands in
     * that opening and no save of it runs. True only where a password was made and held for the field's next ask.
     */
    internal fun generateInAddingItem(opening: Any, number: Long, typed: String): Boolean {
        val (held, shown) = addingIn(number) ?: return false
        if (held.opening !== opening || held.saving || held.kind != "login") return false
        val ask = held.generateAsk
        if (typed.isNotEmpty() && (ask == null || !ask.isOver(typed))) {
            // As in an item's editor: a press that only asks keeps a held text for the field's next ask.
            if (adding === held) adding = held.with(generateAsk = GenerateAsk.over(typed))
            return false
        }
        // Only a press that generates anew lets go of the text an earlier one made.
        held.generated.text = null
        val made = generateFor(shown) ?: return false
        if (adding !== held) return false
        held.generated.text = made
        adding = held.with(generateAsk = null)
        // A made password is work not saved yet, as a typed change is.
        editorChanged(number)
        return true
    }

    /**
     * The start of the password of the new item's editor [number] built in [opening]: the password its Generate press
     * made, once, let go in the same step; null where none is held or that editor does not stand in that opening.
     */
    internal fun addingPasswordStart(opening: Any, number: Long): String? {
        val (held, _) = addingIn(number) ?: return null
        if (held.opening !== opening) return null
        val made = held.generated.text ?: return null
        held.generated.text = null
        return made
    }

    /** The question for leaving the new item's editor is taken away ([closeAsks]); the editor stays. */
    private fun closeAddingLeaveAsk() {
        val held = adding ?: return
        if (held.leaveAsked) adding = held.with(leaveAsked = false)
    }

    /**
     * The press of the new item's editor [number] built in [opening], with [name] and the kind's fields [typed] as typed:
     * the engine saves a new item of the editor's kind once ([VaultContent.saveLogin], [VaultContent.saveCard],
     * [VaultContent.saveNote]) with no item id, [name], each field's text exactly as typed and the empty text for a field
     * not in [typed], not a favourite, a login's addresses as Android builds them: the list of the one typed address.
     * None of these texts is kept by the model.
     * Its vault: the one the person chose; where none was chosen, the personal vault among those the content offers for a
     * new item now; where none of those is personal, none. A shared vault is never handed that the person did not choose.
     * Only where that editor stands in that opening, something can be saved, the name is not blank and no save runs;
     * otherwise nothing is launched and null is answered. The engine's answer is handed to [after], and taken by the
     * editor only while that same editor still stands with its save running ([addingSaveAnswered]).
     */
    internal fun saveAddingItemAnswering(opening: Any, number: Long, name: String, typed: Map<EditField, String>, after: (ActionResult) -> Unit): Job? {
        letGoAddingGenerated(number)
        if (saveUnderWay || name.isBlank()) return null
        val (held, shown) = addingIn(number) ?: return null
        if (held.opening !== opening || held.saving) return null
        if (!IphoneVaultRows.canAdd(shown.state)) return null
        val into = held.vaultId ?: shown.vaultsForNewItems().firstOrNull { it.personal }?.vaultId
        if (adding !== held) return null
        fun t(field: EditField): String = typed[field].orEmpty()
        val save: suspend () -> ActionResult = when (held.kind) {
            "login" -> {
                // As Android's editor builds the addresses: the list of the one typed address.
                val input = LoginInput(name, t(EditField.USERNAME), t(EditField.PASSWORD), listOf(t(EditField.ADDRESS)), t(EditField.NOTES), t(EditField.TOTP), false)
                ({ shown.saveLogin(null, input, into) })
            }
            "card" -> {
                val input = CardInput(
                    name,
                    t(EditField.CARDHOLDER),
                    t(EditField.CARD_NUMBER),
                    t(EditField.EXP_MONTH),
                    t(EditField.EXP_YEAR),
                    t(EditField.CARD_CODE),
                    t(EditField.POSTAL_CODE),
                    t(EditField.NOTES),
                    false,
                )
                ({ shown.saveCard(null, input, into) })
            }
            "note" -> {
                val input = NoteInput(name, t(EditField.NOTES), false)
                ({ shown.saveNote(null, input, into) })
            }
            else -> return null
        }
        saveUnderWay = true
        adding = held.with(saving = true, said = null)
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = save()
                    addingSaveAnswered(opening, number, r)
                    after(r)
                } finally {
                    addingSaveEnded(opening, number)
                }
            }
        } catch (t: Throwable) {
            addingSaveEnded(opening, number)
            throw t
        }
    }

    /**
     * The engine's answer [r] to the save of the new item's editor [number] asked in [opening], taken only while that
     * editor stands with its save running: done, the editor closes and the list is drawn; the model's own contained
     * failure, its line is said ([containedLine]); a message of the engine's, it is held for the editor; no message,
     * nothing is said. In the last three the editor stands.
     */
    private fun addingSaveAnswered(opening: Any, number: Long, r: ActionResult) {
        if (closed) return
        val held = adding ?: return
        if (held.number != number || held.opening !== opening || !held.saving) return
        val line = containedLine(r)
        when {
            r is ActionResult.Ok -> {
                adding = null
                letGoEditorDraft()
            }
            line != null -> {
                adding = held.with(saving = false, said = null)
                say(line)
            }
            else -> {
                val message = when (r) {
                    is ActionResult.Failed -> r.message
                    is ActionResult.NotDone -> r.message
                    else -> null
                }
                adding = held.with(saving = false, said = message?.takeIf { it.isNotEmpty() })
            }
        }
    }

    /** The save of the new item's editor [number] asked in [opening] ended, answered or not: its mark is taken off. */
    private fun addingSaveEnded(opening: Any, number: Long) {
        saveUnderWay = false
        val held = adding ?: return
        if (held.number == number && held.opening === opening && held.saving) adding = held.with(saving = false)
    }

    /**
     * The name of the item [itemId] as the content handed now has it, for the name input of the editor [number] built in
     * [opening]: read at the ask only, and only while that editor stands on that item's page of that opening.
     */
    internal fun editorName(itemId: String, opening: Any, number: Long): String? {
        val held = editorIn(itemId, number) ?: return null
        if (held.opening !== opening) return null
        val shown = contentFlow.value as? GuardedContent ?: return null
        return shown.itemDetail(itemId)?.name
    }

    /**
     * The start of [field] in the editor [number] of the item [itemId] built in [opening], read at the ask only and only
     * while that editor stands on that item's page of that opening: a login's user name or first address as the detail
     * gives them, its password or one-time key, a card's cardholder, stored month, stored year or postal code as its
     * detail's card part gives them, its number or security code, or any item's notes, read from the content where the
     * detail says the item has them, the empty text where it has none; null for a field the item's kind does not have,
     * and for a card's field where its detail has no card part. Where it answers a text it marks [field] as handed out by that
     * editor; where the editor does not stand it answers null; where the editor stands and the start cannot be read, it
     * answers null and takes that field's mark off, so a field handed out at an earlier ask is not saved empty then.
     * Where the editor's Generate press made a password, the password's next ask answers that one instead, once, and lets
     * go of it ([GeneratedHold]).
     */
    internal fun editorStart(itemId: String, opening: Any, number: Long, field: EditField): String? {
        val held = editorIn(itemId, number) ?: return null
        if (held.opening !== opening) return null
        val editor = held.editor ?: return null
        // The password its Generate press made is handed out once, in place of the item's, and let go in the same step.
        if (field == EditField.PASSWORD) {
            val made = editor.generated.text
            if (made != null) {
                editor.generated.text = null
                editor.handedOut += field
                return made
            }
        }
        // The stored secret its Show press brought is handed out once, as the field's start, and let go in the same step.
        val shownText = editor.revealed.texts.remove(field)
        if (shownText != null) {
            editor.handedOut += field
            return shownText
        }
        // A field shown earlier whose text was handed out already starts again kept: an empty field never clears.
        editor.revealed.shown -= field
        val text = startOf(itemId, field)
        if (text == null) editor.handedOut -= field else editor.handedOut += field
        return text
    }

    /**
     * The Show press of the kept secret [field] in the editor [number] on the page of [itemId] built in [opening]: only
     * while that editor stands there, no save of it runs and the field is one the editor keeps. The secret comes through
     * the ask alone ([AskAgainApi.requestSecret] for [SecretUse.SHOW]); where it answers a text while that same editor
     * still stands, the text is held for the field's next ask ([editorStart]) and the field is no longer kept, and
     * [answered] hears true. Every other end (no ask in the app, a cancel, a lock, the editor gone, an empty answer)
     * holds nothing and [answered] hears false.
     */
    internal fun showInItemEditor(itemId: String, opening: Any, number: Long, field: EditField, answered: (Boolean) -> Unit) {
        letGoGeneratedOf(itemId, number)
        val secret = secretOf(field)
        val held = editorIn(itemId, number)
        val editor = held?.editor
        val gate = askAgain
        if (secret == null || editor == null || gate == null || held.opening !== opening || editor.saving ||
            !editorKeeps(itemId, field) || field in editor.revealed.shown) {
            answered(false)
            return
        }
        var told = false
        fun tell(ok: Boolean) {
            if (told) return
            told = true
            answered(ok)
        }
        var asked = false
        try {
            contained {
                gate.requestSecret(itemId, secret, SecretUse.SHOW) { text ->
                    val now = editorIn(itemId, number)?.editor
                    if (text.isNullOrEmpty() || closed || now !== editor || editorIn(itemId, number)?.opening !== opening || now.saving) {
                        tell(false)
                        return@requestSecret
                    }
                    now.revealed.texts[field] = text
                    now.revealed.shown += field
                    tell(true)
                }
                asked = true
            }
        } finally {
            // The ask's own failure (contained, or thrown on) ends the press as a cancel does; [tell] takes one answer
            // only, so an answer that still comes changes nothing then.
            if (!asked) tell(false)
        }
    }

    /** The stored secret behind an editor's [field]; null for a field that is not a secret. */
    private fun secretOf(field: EditField): SecretField? = when (field) {
        EditField.PASSWORD -> SecretField.PASSWORD
        EditField.TOTP -> SecretField.TOTP_SECRET
        EditField.CARD_NUMBER -> SecretField.CARD_NUMBER
        EditField.CARD_CODE -> SecretField.CARD_CODE
        EditField.NOTES -> SecretField.NOTES
        else -> null
    }

    /** The present value of [field] of the item [itemId] as [editorStart] answers it; null where it cannot be read. */
    private fun startOf(itemId: String, field: EditField): String? {
        val shown = contentFlow.value as? GuardedContent ?: return null
        val d = shown.itemDetail(itemId) ?: return null
        val login = d.type == "login"
        // A card's fields come from its detail's card part; a card without one has none to start from.
        val card = d.card?.takeIf { d.type == "card" }
        return when (field) {
            EditField.USERNAME -> if (login) d.username ?: "" else null
            EditField.ADDRESS -> if (login) d.uris.firstOrNull() ?: "" else null
            // A secret starts empty and KEPT: nothing of it is read; the save writes it back as stored ([saveOf]).
            EditField.PASSWORD -> if (!login) null else ""
            EditField.TOTP -> if (!login) null else ""
            EditField.CARDHOLDER -> card?.let { it.cardholder ?: "" }
            // The month and the year as stored, never split again from the shown expiry.
            EditField.EXP_MONTH -> card?.let { it.expMonth ?: "" }
            EditField.EXP_YEAR -> card?.let { it.expYear ?: "" }
            EditField.POSTAL_CODE -> card?.let { it.postalCode ?: "" }
            EditField.CARD_NUMBER -> if (card == null) null else ""
            EditField.CARD_CODE -> if (card == null) null else ""
            EditField.NOTES -> ""
        }
    }

    /**
     * Whether [field] of the item [itemId] is a stored secret the editor keeps: a secret field the detail says the item
     * holds. Its input is drawn kept (stand-in and hint, [IphoneRow.Input.kept]) and starts empty.
     */
    internal fun editorKeeps(itemId: String, field: EditField): Boolean {
        val shown = contentFlow.value as? GuardedContent ?: return false
        val d = shown.itemDetail(itemId) ?: return false
        val login = d.type == "login"
        val card = d.card?.takeIf { d.type == "card" }
        return when (field) {
            EditField.PASSWORD -> login && d.hasPassword
            EditField.TOTP -> login && d.hasTotp
            EditField.CARD_NUMBER -> card?.hasNumber == true
            EditField.CARD_CODE -> card?.hasCode == true
            EditField.NOTES -> d.hasNotes
            else -> false
        }
    }

    /**
     * The question's yes on the page of [itemId] built in [opening]: the engine deletes that item, once
     * ([VaultContent.deleteItem]), through the guarded content handed now. Only where that item is on show in that
     * opening, its question stands, it may be deleted there and no delete runs; otherwise nothing is launched and null is
     * answered. The engine's answer is handed to [after], and taken by the page only while that same item of that opening
     * is still on show with its delete running ([deleteAnswered]).
     */
    internal fun deleteItemAnswering(itemId: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        if (deleteUnderWay) return null
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening || !held.deleteAsked || held.deleting) return null
        if (!deletable(shown, itemId)) return null
        val now = itemFlow.value ?: return null
        if (now !== held) return null
        deleteUnderWay = true
        itemFlow.value = held.withDelete(asked = true, running = true, said = null)
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.deleteItem(itemId)
                    deleteAnswered(itemId, opening, r)
                    after(r)
                } finally {
                    deleteEnded(itemId, opening)
                }
            }
        } catch (t: Throwable) {
            deleteEnded(itemId, opening)
            throw t
        }
    }

    /**
     * The engine's answer [r] to the delete of [itemId] asked in [opening], taken only while that item of that opening is
     * on show with its delete running: done, the page is let go of and the items are drawn; the model's own contained
     * failure, its line is said ([containedLine]) and the question closes; a message of the engine's, it is held for the
     * page and the question closes; no message, the question closes and nothing is said.
     */
    private fun deleteAnswered(itemId: String, opening: Any, r: ActionResult) {
        if (closed) return
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.opening !== opening || !held.deleting) return
        val line = containedLine(r)
        when {
            // The item is gone: the earlier versions read for its page go with it, as the way back does ([letGoHistory]).
            r is ActionResult.Ok -> try {
                contained { letGoMove(cancel = true) }
                contained { letGoHistory() }
            } finally {
                itemFlow.value = null
            }
            line != null -> {
                itemFlow.value = held.withDelete(asked = false, running = false, said = null)
                say(line)
            }
            else -> {
                val message = when (r) {
                    is ActionResult.Failed -> r.message
                    is ActionResult.NotDone -> r.message
                    else -> null
                }
                itemFlow.value = held.withDelete(asked = false, running = false, said = message?.takeIf { it.isNotEmpty() })
            }
        }
    }

    /**
     * The passkey question's yes on the page of [itemId] built in [opening]: the content removes that login's passkey,
     * once ([VaultContent.removePasskey]), through the guarded content handed now. Only where that login is on show in
     * that opening, its question stands, its passkey may be removed there and no removal runs; otherwise nothing is
     * launched and null is answered. The content's answer is handed to [after], and taken by the page only while that
     * same item of that opening is still on show with its removal running ([passkeyAnswered]).
     */
    internal fun removePasskeyAnswering(itemId: String, opening: Any, after: (ActionResult) -> Unit): Job? {
        if (passkeyUnderWay) return null
        val (held, shown) = pageIn(itemId) ?: return null
        if (held.opening !== opening || !held.passkeyAsked || held.passkeyRemoving) return null
        if (!passkeyRemovable(shown, itemId)) return null
        val now = itemFlow.value ?: return null
        if (now !== held) return null
        passkeyUnderWay = true
        itemFlow.value = held.withPasskey(asked = true, running = true, said = null)
        return try {
            scope.launchOvertakable(onFault = { fault(null) }) {
                try {
                    val r = shown.removePasskey(itemId)
                    passkeyAnswered(itemId, opening, r)
                    after(r)
                } finally {
                    passkeyEnded(itemId, opening)
                }
            }
        } catch (t: Throwable) {
            passkeyEnded(itemId, opening)
            throw t
        }
    }

    /**
     * The content's answer [r] to the removal of the passkey of [itemId] asked in [opening], taken only while that item of
     * that opening is on show with its removal running: the question closes; the model's own contained failure, its line
     * is said ([containedLine]); a message of the content's, it is held for the page; done or no message, nothing is
     * said. The page holds no detail: its next build reads the login from the content, without the passkey once it is
     * removed.
     */
    private fun passkeyAnswered(itemId: String, opening: Any, r: ActionResult) {
        if (closed) return
        val held = itemFlow.value ?: return
        if (held.itemId != itemId || held.opening !== opening || !held.passkeyRemoving) return
        val line = containedLine(r)
        if (line != null) {
            itemFlow.value = held.withPasskey(asked = false, running = false, said = null)
            say(line)
            return
        }
        val message = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
        itemFlow.value = held.withPasskey(asked = false, running = false, said = message?.takeIf { it.isNotEmpty() })
    }

    /** The removal of the passkey of [itemId] asked in [opening] ended, answered or not: its marks are taken off. */
    private fun passkeyEnded(itemId: String, opening: Any) {
        passkeyUnderWay = false
        val held = itemFlow.value ?: return
        if (held.itemId == itemId && held.opening === opening && held.passkeyRemoving) {
            itemFlow.value = held.withPasskey(asked = held.passkeyAsked, running = false, said = held.passkeySaid)
        }
    }

    /** The delete of [itemId] asked in [opening] ended, answered or not: its marks are taken off. */
    private fun deleteEnded(itemId: String, opening: Any) {
        deleteUnderWay = false
        val held = itemFlow.value ?: return
        if (held.itemId == itemId && held.opening === opening && held.deleting) {
            itemFlow.value = held.withDelete(asked = held.deleteAsked, running = false, said = held.deleteSaid)
        }
    }

    private fun refreshUnreadable(s: AppSnapshot) {
        if (s.phase == AppPhase.UNLOCKED && sessionFileUnreadable()) sessionReplaced()
        unreadableFlow.value = !unreadableDismissed && s.entry is EntryScreen.FirstRun && sessionFileUnreadable()
    }

    /**
     * The idle auto-lock window: the account's [io.silencelen.andvari.core.app.ServerPolicy.autoLockSeconds] (already
     * clamped by the engine, so a server can only shorten it), or the default while no account is open.
     */
    fun autoLockMs(): Long = api.snapshot.account?.policy?.autoLockSeconds?.let { it * 1000L } ?: DEFAULT_AUTO_LOCK_MS

    /** How long a copied secret stays on the clipboard: the account's policy, else 30 s. */
    fun clipboardClearMs(): Long = (api.snapshot.account?.policy?.clipboardClearSeconds ?: DEFAULT_CLIPBOARD_CLEAR_S) * 1000L

    /** The engine's flow, taken once: its value is the last snapshot published, and reading it asks the engine nothing. */
    val snapshots: StateFlow<AppSnapshot> = api.snapshots

    private val saidFlow = MutableStateFlow<Said?>(null)

    /** What the last intent answered, and where ([Said]); null when nothing is said. */
    val said: StateFlow<Said?> get() = saidFlow

    /**
     * "Update required" is a notice, never a wall, on the lock screen and above the open vault (signed out, the entry
     * screen says it in place, as every answer). The engine keeps it per server
     * ([io.silencelen.andvari.core.app.InstanceSnapshot.updateRequired]); the model infers nothing from the answers.
     */
    fun updateNoticeOn(s: AppSnapshot): Boolean =
        (s.phase == AppPhase.LOCKED || s.phase == AppPhase.UNLOCKED) && s.instance?.updateRequired == true

    /** The place a snapshot shows: the phase and the kind of screen, not the screen object. */
    fun placeOf(s: AppSnapshot): Place = Place(s.phase, s.entry?.let { it::class } ?: s.locked?.let { it::class })

    /**
     * What was said on the screen [s] shows; null when it was said elsewhere or nothing was. A line said for work asked
     * in a journey is said only on a screen of that same journey ([Said.journey]).
     */
    fun saidOn(s: AppSnapshot): Said? = saidFlow.value?.takeIf { it.place == placeOf(s) && (it.journey == null || it.journey === journeyOf(s)) }

    /** The journey of the screen [s] shows ([EntryScreen.journey], compared by identity); null on a screen of no server. */
    private fun journeyOf(s: AppSnapshot): Any? = s.entry?.journey

    /**
     * Say [said] in place, unless it carries a journey that the screen on show now does not have: such a line could
     * never be shown, so it is let go at once and does not keep that journey alive. A snapshot that cannot be read
     * lets it go too.
     */
    private fun keepSaid(said: Said?) {
        val j = said?.journey
        saidFlow.value = if (j != null && snapshotOrNull()?.let { journeyOf(it) } !== j) null else said
    }

    /**
     * Say a contained fault of work asked on [asked] ([wentWrongWords]). It is the model's own line about work that
     * failed, not a server's answer: it is said in place on the screen on show now, with that screen's journey (none on
     * a screen of no journey), whatever journey the work was asked in, and it is never dropped. A snapshot that cannot
     * be read says it above the screen instead.
     */
    private fun sayFaultOnShow(asked: Place, section: SaidSection?) {
        val now = safeSnapshot() ?: return
        saidFlow.value = Said(placeOf(now), null, Words.own(wentWrongWords(asked)), section, journey = journeyOf(now))
    }

    /**
     * Follow [s]: a line said for work asked in a journey is let go once neither the snapshot followed nor the one on
     * show now has that journey (the person is on another journey, or on a screen of none).
     */
    private fun followSaid(s: AppSnapshot) {
        val j = saidFlow.value?.journey ?: return
        if (journeyOf(s) === j) return
        if (snapshotOrNull()?.let { journeyOf(it) } === j) return
        saidFlow.value = null
    }

    fun clearSaid() {
        saidFlow.value = null
    }

    /** Say one of the model's own lines in place, on the screen on show (a check the app makes before an intent). */
    fun say(line: ModelLine) {
        // A snapshot that cannot be read: nothing can be said in place, and the fault is said above.
        val s = snapshotOrNull() ?: return fault(null)
        saidFlow.value = Said(placeOf(s), null, Words.own(line), journey = journeyOf(s))
    }

    /** Run one intent. Its answer is shown in place on the screen it was asked on. [after] sees the result. */
    fun <R : IntentResult> run(intent: suspend AppApi.() -> R, after: (R) -> Unit = {}): Job = launchIntent(intent, null, after) ?: notLaunched()

    /**
     * As [runSaying], with the answer shown in place by the part of the screen [section], not under the screen's top.
     * [words] null: as [run] would say it.
     */
    fun <R : IntentResult> runIn(section: SaidSection, intent: suspend AppApi.() -> R, words: ((R) -> Words?)? = null, after: (R) -> Unit = {}): Job =
        launchIntent(intent, words, after, section) ?: notLaunched()

    /** What was said in place by [section] on the screen [s] shows; null otherwise. */
    fun saidIn(s: AppSnapshot, section: SaidSection): Said? = saidOn(s)?.takeIf { it.section == section }

    /** As [run], with the screen's own [words] for a result. [words] answering null says nothing. */
    fun <R : IntentResult> runSaying(intent: suspend AppApi.() -> R, words: (R) -> Words?, after: (R) -> Unit = {}): Job =
        launchIntent(intent, words, after) ?: notLaunched()

    /** The job an intent that was never launched answers with: done, and nothing of the intent ran. */
    private fun notLaunched(): Job = Job().also { it.complete() }

    /**
     * The one place where the model launches an intent. A lock can overtake it: the engine then answers STALE, or, on a
     * path it has not converted yet, throws "the keys are gone". Either is said as the lock it is, where the person now
     * is, never as a failure or a wrong password; the screen it was asked on is gone, and a screen still there keeps what
     * was typed ([after] is not called for a throw).
     *
     * The asking is contained too: a fault of the shared code before the intent is launched (the snapshot cannot be
     * read) is said above the screen, nothing is launched and nothing escapes; null is answered then, so that a caller's
     * mark of work under way is cleared at once.
     */
    private fun <R : IntentResult> launchIntent(intent: suspend AppApi.() -> R, words: ((R) -> Words?)?, after: (R) -> Unit, section: SaidSection? = null): Job? {
        // The model ended: nothing is sent.
        if (closed) return null
        val place: Place
        val journey: Any?
        val openingAtAsk: Int?
        val accountAtAsk: String?
        try {
            val asked = api.snapshot
            place = placeOf(asked)
            // The journey it is asked in: its answer is said only while that journey is on show.
            journey = journeyOf(asked)
            // The opening of the vault it is asked in, and whose it is; null when it is not asked in the open vault.
            openingAtAsk = followOpening(api.snapshot)
            accountAtAsk = openFor
        } catch (t: Throwable) {
            when {
                Overtaken.isLock(t) -> contained { lockOvertook() }
                Contained.isFault(t) -> fault(null)
                else -> throw t
            }
            return null
        }
        saidFlow.value = null
        // The refusal beside a kit on show when the kit's confirm was asked: said on the first screen once it is typed back.
        val refusalAtAsk = kitRefusalFlow.value
        val lockedAwayAtAsk = kitsLockedAway
        val endAsked = personAsks()
        val endsLandedAtAsk = personEndsLanded
        return scope.launch {
            val r = try {
                api.intent()
            } catch (t: Throwable) {
                // The person's own end whose act threw is not made: a later end by the server is never said as theirs.
                if (endAsked) personEndAnswered(false)
                answering(place, section, endsLandedAtAsk) {
                    when {
                        // Thrown into a later opening of the vault: said as that rule says, and nothing locks the new one.
                        (Overtaken.isLock(t) || Contained.isFault(t)) && saidInLaterOpening(openingAtAsk, accountAtAsk) != null -> Unit
                        Overtaken.isLock(t) -> lockOvertook(personEndsLanded != endsLandedAtAsk)
                        // Any other fault of the shared code is contained and said where the person now is, in place,
                        // without a word of the exception, on whatever screen is on show; [after] is not called, so a
                        // screen still there keeps what was typed, and the person can try again.
                        Contained.isFault(t) -> sayFaultOnShow(place, section)
                        else -> throw t
                    }
                }
                return@launch
            }
            answering(place, section, endsLandedAtAsk) {
                val later = saidInLaterOpening(openingAtAsk, accountAtAsk, r.done)
                if (later != null) {
                    // Answered in a later opening: the same account's runs its screen's step, as any overtaken work does.
                    if (later) after(r)
                    return@launch
                }
                if (overtakenByLock(place, r)) {
                    lockOvertook(personEndsLanded != endsLandedAtAsk)
                } else if (kitsLockedAway != lockedAwayAtAsk && movesWithPerson(r) && api.snapshot.entry !is EntryScreen.Kit) {
                    // The kit this answer came with arrived while the app was away and was locked away before it was drawn:
                    // what the result would say beside it is not so; the engine's notice says the kit is gone.
                    saidFlow.value = null
                    kitRefusalFlow.value = null
                } else if (r == KitConfirmResult.DONE && refusalAtAsk != null) {
                    kitTypedBack(refusalAtAsk, api.snapshot)
                } else {
                    val said = if (words != null) words(r) else wordsFor(r)
                    if (!landed(place, journey, r, said)) note(place, r, said, section, journey)
                }
                after(r)
            }
        }
    }

    /**
     * Say an intent's answer ([block]), contained as the asking is: a fault of the shared code while it is said (how long
     * to wait, the snapshot, the lock, the screen's own step) is said once in place as the model's ([wentWrongWords] of
     * [asked], in [section], on the screen on show: [sayFaultOnShow]), nothing escapes, and the model can act
     * afterwards. The keys being gone there is the lock, said as the lock; a cancellation goes on as before.
     */
    private inline fun answering(asked: Place, section: SaidSection?, endsLandedAtAsk: Int, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            when {
                Overtaken.isLock(t) -> contained { lockOvertook(personEndsLanded != endsLandedAtAsk) }
                Contained.isFault(t) -> sayFaultOnShow(asked, section)
                else -> throw t
            }
        }
    }

    /**
     * [r] moved the person from [asked] to another screen: it is said where the person now is, unless that screen
     * already says it itself. True when it was said here (or needs nothing more), false when [note] says it in place.
     * On a screen of a journey it is said only if that is still [journey], the one it was asked in; on a screen of no
     * journey (the first screen, the lock screen, the open vault) it is said as before.
     */
    private fun landed(asked: Place, journey: Any?, r: IntentResult, words: Words?): Boolean {
        if (!movesWithPerson(r)) return false
        val now = api.snapshot
        val here = placeOf(now)
        if (here == asked) return false
        val e = now.entry
        if (e is EntryScreen.Kit) {
            val line = e.kit.notKeptLine
            // A kit with a refusal: the result goes with the kit, on every step, and not under the screen's top; said once
            // where the kit's own line already is the result's sentence.
            if (line != null) {
                kitRefusalFlow.value = KitRefusal(r, if (r.sentence != null && r.sentence == line) null else words)
                saidFlow.value = null
                return true
            }
        }
        if (e is EntryScreen.OperatorHelp && operatorHelpStops(e)) {
            // The request's screen says why in place of the stage's line, with its way out: not said again above it.
            saidFlow.value = null
            return true
        }
        // Work asked on a screen of no journey that moved the person into one: the line goes with that journey.
        val heldTo = journeyOf(now)?.let { journey ?: it }
        keepSaid(words?.let { Said(here, r, it, retryAfterSeconds = api.retryAfterSeconds(), journey = heldTo) })
        return true
    }

    /**
     * STALE to an intent asked with the vault open, which is no longer open, or asked in the journey (a kit on show
     * holds the account's keys), which is now at the lock screen: a lock (or the session's end) overtook it.
     */
    internal fun overtakenByLock(asked: Place, r: IntentResult, now: AppSnapshot = api.snapshot): Boolean =
        r.trouble == Trouble.STALE &&
            ((asked.phase == AppPhase.UNLOCKED && now.phase != AppPhase.UNLOCKED) || (asked.phase == AppPhase.ENTRY && now.phase == AppPhase.LOCKED))

    // ---- the openings of the vault ----

    /** The openings of the vault, numbered by the model: a new number whenever the vault stops being open or shows another account. */
    private var opening = 0

    /** The account whose vault the opening on show is ([accountKey]); null while no vault is open. */
    private var openFor: String? = null

    /** The open vault's account in [s] (its server and its account id, which an email change keeps); null when no vault is open. */
    private fun accountKey(s: AppSnapshot): String? =
        if (s.phase != AppPhase.UNLOCKED) null else (s.instance?.label?.origin ?: "") + "|" + (s.account?.accountId ?: "")

    /** Follow [s]: a new opening once the vault is not open or shows another account. The opening on show, or null when none is. */
    private fun followOpening(s: AppSnapshot): Int? {
        val key = accountKey(s)
        if (openFor != null && key != openFor) opening++
        // The vault came open: the person's unlock (a password, Face ID) counts as their touch.
        if (openFor == null && key != null) unlockTouched()
        openFor = key
        return if (key != null) opening else null
    }

    /** The opening of the vault on show now, as the engine's state stands ([followOpening]); null when no vault is open. */
    internal fun openingNow(): Int? = followOpening(api.snapshot)

    // ---- the put-off gate of a changed kind ----

    /** How many times the server's card stopped being a put-off change of kind, in the snapshots followed. */
    private var putOffRounds = 0

    /** The card followed last was a put-off change of kind. */
    private var putOffFollowed = false

    /**
     * Follow [s]: a card that is no longer a put-off change of kind ends the round. The open vault's "answer now" holds
     * for one round, so that a later put-off card does not open its gate by itself. The round now.
     */
    internal fun putOffRound(s: AppSnapshot): Int {
        val putOff = (s.instance?.card as? InstanceCardState.KindChanged)?.putOff == true
        if (putOffFollowed && !putOff) putOffRounds++
        putOffFollowed = putOff
        return putOffRounds
    }

    /** The earlier opening whose overtaking was said in a later one: said once for it. */
    private var overtookSaidFor: Int? = null

    /**
     * An answer is said only in the opening of the vault it was asked in. [asked] is that opening ([followOpening] at the
     * ask; null when the intent was not asked in the open vault) and [account] its account. Null when the answer arrives
     * in that opening, or while no vault is open (then the rules before this one say it). Otherwise it arrives in a later
     * opening, and is overtaken. Of the same account, true is answered: an answer's screen's step then runs, as for any
     * overtaken work. What is said there follows [done]: work that was done says nothing (it was made, and doing it again
     * would make it twice), and anything else (an answer that is not done, a throw) is said as the lock that overtook it,
     * once for the earlier opening, where it lands, never with the result's own words; work that was done does not use up
     * that once. Of another account, nothing of it is said or shown, and false is answered (its screen's step does not run).
     */
    private fun saidInLaterOpening(asked: Int?, account: String?, done: Boolean = false): Boolean? {
        if (asked == null) return null
        val now = api.snapshot
        val on = followOpening(now) ?: return null
        if (on == asked) return null
        if (accountKey(now) != account) return false
        if (!done && overtookSaidFor != asked) {
            overtookSaidFor = asked
            saidFlow.value = Said(placeOf(now), null, Words.own(ModelLine.LOCK_OVERTOOK), journey = journeyOf(now))
        }
        return true
    }

    /**
     * Work a lock overtook: said on the screen on show now. Should the app still show the vault open, it locks: the
     * account's keys are gone, so the open vault could do nothing more anyway. It is the model's own lock: what it holds
     * of a kit and the content it hands go in this same call, not at the next snapshot.
     */
    private fun lockOvertook(personEndedSinceAsk: Boolean = false) {
        if (api.snapshot.phase == AppPhase.UNLOCKED) lockNow()
        val now = api.snapshot
        // Said about the lock where the person now is, so it goes with the journey on show there (none at the lock screen).
        saidFlow.value = Said(placeOf(now), null, Words.own(overtookWords(now, personEndedSinceAsk)), journey = journeyOf(now))
    }

    /**
     * What overtook the work, as the snapshot [now] shows it after the fact: the shared code's throw and its STALE are
     * the same for a lock and for the end of the session by its server, so only the screen the person is on tells them
     * apart. A lock screen of a session this phone still holds is a lock; the lock screen of a session its server ended
     * and the first screen (nothing to unlock) are the session's end; the person's own end is theirs.
     */
    internal fun overtookWords(now: AppSnapshot, personEndedSinceAsk: Boolean = false): ModelLine = when {
        now.phase == AppPhase.LOCKED && now.locked?.signedOutByServer != true -> ModelLine.LOCK_OVERTOOK
        // The person's own end put the app on the first screen: the server did not end anything. Work asked before that
        // end landed counts it even once the person has asked something since ([personEndedSinceAsk]).
        (personEnd != null || personEndedSinceAsk) && now.phase != AppPhase.LOCKED -> ModelLine.PERSON_ENDED_OVERTOOK
        else -> ModelLine.SESSION_ENDED_OVERTOOK
    }

    /** Where the person's own end of the session stands: asked (its answer not in yet), or landed on the journey. */
    private enum class PersonEnd { ASKED, LANDED }

    private var personEnd: PersonEnd? = null

    /**
     * The person confirmed an end of this session here: a sign-out, the account's deletion, "Forget this server", or
     * the switch to another server's invitation. Work still under way that it overtakes is said as not done by the
     * person's end ([ModelLine.PERSON_ENDED_OVERTOOK]), never as the server's.
     */
    internal fun personEnds() {
        personEnd = PersonEnd.ASKED
        endAskPending = true
    }

    /**
     * One of the person's ends is under way (a sign-out or the switch, the account's deletion, a forgetting, the removal
     * of the operator's account held here): one mark for the whole model, whichever screen or confirmation asked, so no
     * second end starts beside it and no sign-out's confirmation opens meanwhile.
     */
    internal var endUnderWay = false
        private set

    /**
     * Launch one of the person's ends ([endUnderWay]): nothing while one is under way. The mark is set before the launch
     * and cleared in the end's own `finally`, or at once when nothing was launched (a fault at the tap, said above), so no
     * throw can leave it set. [personsEnd]: the end of the session by the person ([personEnds]), undone as well when
     * nothing was launched. True when the end was launched.
     */
    internal fun <R : IntentResult> runEnd(
        personsEnd: Boolean,
        section: SaidSection?,
        intent: suspend AppApi.() -> R,
        words: ((R) -> Words?)?,
        after: (R) -> Unit,
    ): Boolean = runEndJob(personsEnd, section, intent, words, after) != null

    /** As [runEnd], answering the end's job: null when nothing was launched. */
    internal fun <R : IntentResult> runEndJob(
        personsEnd: Boolean,
        section: SaidSection?,
        intent: suspend AppApi.() -> R,
        words: ((R) -> Words?)?,
        after: (R) -> Unit,
    ): Job? {
        if (endUnderWay) return null
        endUnderWay = true
        if (personsEnd) personEnds()
        val job = try {
            launchIntent({
                try {
                    intent()
                } finally {
                    endUnderWay = false
                }
            }, words, after, section)
        } catch (t: Throwable) {
            endNotLaunched(personsEnd)
            throw t
        }
        if (job == null) endNotLaunched(personsEnd)
        return job
    }

    private fun endNotLaunched(personsEnd: Boolean) {
        endUnderWay = false
        if (personsEnd) {
            endAskPending = false
            personEndAnswered(false)
        }
    }

    /** As [runSaying], for the model's own helpers that must know whether anything was launched: null when nothing was. */
    internal fun <R : IntentResult> launchOrNull(intent: suspend AppApi.() -> R, words: ((R) -> Words?)?, after: (R) -> Unit): Job? =
        launchIntent(intent, words, after)

    /** [personEnds] was called and the intent that is the end itself has not been asked yet. */
    private var endAskPending = false

    /** How many of the person's ends landed on the journey: work asked before one of them counts it ([overtookWords]). */
    private var personEndsLanded = 0

    /**
     * The person asks something (an intent, a plain act): the first thing asked after their own end landed takes its
     * mark away, so that a later end by the server is not said as theirs. Answers whether this is the end itself.
     */
    private fun personAsks(): Boolean {
        val endAsked = endAskPending
        endAskPending = false
        if (!endAsked && personEnd == PersonEnd.LANDED) personEnd = null
        return endAsked
    }

    /**
     * What that end answered: one that did not end the session ([done] false, or its act threw) leaves nothing of it
     * here, also where it was asked on the journey and so counted as landed at once.
     */
    internal fun personEndAnswered(done: Boolean) {
        if (done) return
        if (personEnd == PersonEnd.LANDED) personEndsLanded--
        personEnd = null
    }

    /** The person's end lands on the journey; once a session is on show again (a lock screen, an open vault), it is over. */
    private fun followPersonEnd(s: AppSnapshot) {
        when {
            personEnd == null -> Unit
            s.phase == AppPhase.ENTRY -> {
                if (personEnd == PersonEnd.ASKED) personEndsLanded++
                personEnd = PersonEnd.LANDED
            }
            personEnd == PersonEnd.LANDED && (s.phase == AppPhase.LOCKED || s.phase == AppPhase.UNLOCKED) -> personEnd = null
        }
    }

    /**
     * What [r] says when the screen gives no words of its own: nothing when it was done; a kept-account refusal names
     * the account this phone keeps ([AppSnapshot.keptSignedOut]); the result's sentence where it carries one; otherwise
     * the result's own words.
     */
    internal fun wordsFor(r: IntentResult): Words? {
        val s = api.snapshot
        val kept = when (keptRefusal(r)) {
            KeptRefusal.SIGN_OUT_FIRST ->
                if (s.keptSignedOutNotConfirmed) ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED else ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST
            KeptRefusal.PASSWORD_IN_FORCE ->
                if (s.keptSignedOutNotConfirmed) ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED else ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE
            null -> null
        }
        if (kept != null) return Words(kept, null, null, s.keptSignedOut)
        if (r.done) return null
        return r.sentence?.let { Words.key(it) } ?: Words.ofResult()
    }

    /** Run a plain intent that answers nothing. A fault it throws is contained and said on the screen on show. */
    fun act(intent: AppApi.() -> Unit) {
        if (closed) return
        saidFlow.value = null
        // A snapshot that cannot be read is contained as an intent's fault is: the place cannot be read, so it is said
        // above the screen; the lock is said as the lock, and a cancellation leaves the call.
        val asked = try {
            api.snapshot
        } catch (t: Throwable) {
            when {
                Overtaken.isLock(t) -> contained { lockOvertook() }
                Contained.isFault(t) -> fault(null)
                else -> throw t
            }
            return
        }
        val place = placeOf(asked)
        personAsks()
        val endsLandedAtAsk = personEndsLanded
        try {
            api.intent()
        } catch (t: Throwable) {
            // Said as an answer is: a fault of the lock the model makes here is contained too; a cancellation is not.
            answering(place, null, endsLandedAtAsk) {
                when {
                    Overtaken.isLock(t) -> lockOvertook()
                    // Said on the screen on show, whatever journey it was asked in.
                    Contained.isFault(t) -> sayFaultOnShow(place, null)
                    else -> throw t
                }
            }
        }
        // A lock (or any end of what an ask is about) that this act made closes the asks in this same call.
        contained { snapshotOrNull()?.let { followAsks(it) } }
        // A confirmation of the forgetting this act brought on show (one the engine showed again by itself included) is
        // noted as seen now.
        contained { snapshotOrNull()?.let { followEarlierOnShow(it) } }
        // So is the check's second step this act brought on show.
        contained { snapshotOrNull()?.let { followCheckAccountOnShow(it) } }
    }

    /**
     * Work of a row's tap ([IphoneTap]) that a lock overtook: said where the person now is, as [act] says the lock it
     * meets before its intent.
     */
    internal fun sayLockOvertook() = contained { lockOvertook() }

    // ---- a fault the model contained ----

    /**
     * What a contained fault in an intent says. The vault's line only while a vault is open AND the fault names it
     * ([vaultId]): an intent is the account's, not one vault's, so it says the general line; so does every fault while
     * locked or unlocking, where nothing is open.
     */
    internal fun wentWrongWords(asked: Place, vaultId: String? = null): ModelLine =
        if (asked.phase == AppPhase.UNLOCKED && vaultId != null) ModelLine.VAULT_WENT_WRONG else ModelLine.WENT_WRONG

    /** The snapshot, or null if reading it failed (then nothing can be said in place, and the fault is said above). */
    private fun safeSnapshot(): AppSnapshot? = try {
        api.snapshot
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        null
    }

    private val wentWrongFlow = MutableStateFlow<WentWrong?>(null)

    /** The line above every screen for a fault the model contained in work that answers nothing in place; null when none. */
    val wentWrong: StateFlow<WentWrong?> get() = wentWrongFlow

    /**
     * Something the shared code threw was contained ([GuardedContent], the engine's scope, a redraw): say it once above
     * the screen. Nothing of the exception reaches here. [vaultId] is the vault it was about when the call named one.
     */
    fun fault(vaultId: String?) {
        // The vault's line only when the fault names a vault and a vault is open now; a snapshot that cannot be read
        // says the general line (and is not reported again: that would loop).
        val open = vaultId != null && try {
            api.snapshot.phase == AppPhase.UNLOCKED
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            false
        }
        val line = if (open) ModelLine.VAULT_WENT_WRONG else ModelLine.WENT_WRONG
        // The same line already on show stays: a fault that recurs on every call is said once, not once per call.
        val shown = wentWrongFlow.value
        if (shown != null && shown.vaultId == vaultId && shown.line == line) return
        wentWrongFlow.value = WentWrong(vaultId, line)
    }

    fun dismissWentWrong() {
        wentWrongFlow.value = null
    }

    /**
     * The line a screen says, in place, for a content's answer that is the model's own contained failure
     * ([Contained.FAILED]); null for every other answer, an engine's failure included (its message is the engine's).
     */
    fun containedLine(r: ActionResult): ModelLine? = if (r === Contained.FAILED) ModelLine.VAULT_WENT_WRONG else null

    /** As [containedLine], for an attachment's read the model contained. */
    fun containedLine(a: AttachmentContent): ModelLine? = if (a === Contained.ATTACHMENT_FAILED) ModelLine.VAULT_WENT_WRONG else null

    /** Run [block] for the model's own bookkeeping around the shared code; a fault there is contained and said above. */
    private inline fun contained(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
        }
    }

    /** The contents [contentNow] handed before the model followed the unlock: retired with their opening ([refreshContent]). */
    private val handedEarly = ArrayList<GuardedContent>()

    /** The open vault's content as the app reaches it, every call contained ([GuardedContent]); null when none is open. */
    fun contentNow(): VaultContent? {
        if (closed) return null
        // A lock that fell due is made before any content is handed; one that failed hands nothing.
        kitContained { lockIfDue(api.snapshot) }
        // And so is a vault that came open in the background.
        kitContained { lockIfOpenedInBackground(api.snapshot) }
        if (lockFailed(snapshotOrNull() ?: return null)) return null
        val raw = try {
            api.content
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return null
        }
        val shown = contentFlow.value as? GuardedContent
        return when {
            raw == null -> null
            shown != null && shown.inner === raw -> shown
            else -> handedEarly.firstOrNull { it.inner === raw } ?: GuardedContent(raw, onFault = ::fault).also { handedEarly += it }
        }
    }

    /** How many contents [contentNow] holds that the model does not follow yet. */
    internal fun handedEarlyCount(): Int = handedEarly.size

    /**
     * What the system's list of logins should hold now. It only reads: it makes no lock that fell due (that is the clock's
     * and [contentNow]'s to make), starts nothing, and keeps nothing, so it may be asked at every change. It reads the
     * content the model follows ([content]) and only while that is still the engine's open one; anything thrown while
     * reading, a fault, a cancellation or the lock overtaking the reading (the vault is being locked, and Leave is the
     * true answer then), answers [IphoneSystemLogins.Leave] and is said nowhere, because this is a plain function that
     * the phone's own code calls and nothing may be thrown out of it.
     */
    fun systemLogins(): IphoneSystemLogins {
        if (closed) return IphoneSystemLogins.Leave
        return try {
            val s = api.snapshot
            when {
                s.phase == AppPhase.ENTRY -> IphoneSystemLogins.Forget
                s.phase != AppPhase.UNLOCKED -> IphoneSystemLogins.Leave
                // A lock that is due or that failed: nothing of the vault is read, and the lock is not made here.
                lockFailedOver != null || idleLockDueInMs(s) == 0L -> IphoneSystemLogins.Leave
                // A vault open while the app is in the background is one to lock: nothing of it is read here either.
                inBackground -> IphoneSystemLogins.Leave
                else -> {
                    val shown = contentFlow.value as? GuardedContent
                    if (shown == null || shown.retired || shown.inner !== api.content) IphoneSystemLogins.Leave
                    else IphoneSystemLogins.Hold(
                        shown.inner.credentialIdentities(),
                        shown.inner.passkeyIdentities().mapNotNull { iphonePasskeyIdentity(it) },
                        providerAndRoundFlow.value.second,
                    )
                }
            }
        } catch (t: Throwable) {
            IphoneSystemLogins.Leave
        }
    }

    /**
     * andvari's own window came on show (not an extension's, which shares the engine). A vault an extension opened for
     * filling while the account's kit is not confirmed ([io.silencelen.andvari.core.app.AccountSnapshot.kitDueAtOpening])
     * is locked first, so the next unlock is with the master password and shows the fresh kit. Contained.
     */
    fun openedAsTheApp() = contained {
        val s = api.snapshot
        if (s.phase == AppPhase.UNLOCKED && s.account?.kitDueAtOpening == true) lockNow()
    }

    /**
     * The app came back to the foreground, contained. A lock that fell due while the app was away is made FIRST, and only
     * then is the shared code told that the app is back: told first, it would take a kit that was never drawn as seen.
     * After that an item's page is brought to now as a tick would ([followItemOnShow]), contained as a tick is, so that
     * the screen shows no code that ran out nor a copy's sign whose time is over until the next tick. A call to the phone's
     * AutoFill settings that has not been answered by now is let go, so that its press asks again.
     *
     * A kit kept through a trip to the background ([backgrounded]) is held against its own idle limit here: a suspended
     * app runs no timer, so this check at the return is the bound on the trip. Neither the trip nor the return moves
     * the limit; only the person's touch does.
     */
    fun returnedToForeground() {
        autofillSettingsOpening = false
        kitContained { lockIfDue(api.snapshot) }
        // A vault that came open during the trip and was not locked yet is locked before the app is back.
        kitContained { lockIfOpenedInBackground(api.snapshot) }
        inBackground = false
        away = false
        // A vault open in front at the return counts as seen in front: no lock after it asks by itself.
        if (snapshotOrNull()?.phase == AppPhase.UNLOCKED) quickMayAskByItself = false
        contained { api.returnedToForeground() }
        kitContained { followItemOnShow(api.snapshot) }
        kitContained { beatDeviceLink(api.snapshot) }
        kitContained { beatLinks(api.snapshot) }
        kitContained { refreshKeepScreenOn() }
        // Back from the background on a lock that offers quick unlock: asked once without a press.
        contained { quickUnlockByItself(api.snapshot) }
    }

    /** The platform says a network is back: live updates alone are told ([AppApi.networkReturned]). Contained. */
    fun networkReturned() = contained { api.networkReturned() }

    /** [AppApi.start] (idempotent), contained: a fault in it is said, and the app's screens still come up. */
    fun start() = contained { api.start() }

    /**
     * The words of [r] where nothing else chooses them, as the Android app's `UiText.forResult`: nothing when it was
     * done, the result's sentence where it carries one, otherwise the result's own words.
     */
    private fun resultWords(r: IntentResult): Words? {
        if (r.done) return null
        return r.sentence?.let { Words.key(it) } ?: Words.ofResult()
    }

    /**
     * Say [r] in place on [place], for work asked in [journey] (null: asked on a screen of no journey); let go at once
     * when that journey is no longer on show.
     */
    internal fun note(place: Place, r: IntentResult, words: Words? = resultWords(r), section: SaidSection? = null, journey: Any? = null) {
        keepSaid(words?.let { Said(place, r, it, section, api.retryAfterSeconds(), journey) })
    }

    // ---- the lock clock ----

    /** The highest reading of the model's clock so far; a lower one later is a clock that went back. */
    private var clockHigh: Long = Long.MIN_VALUE

    /**
     * The clock read lower than it read before. Such a clock cannot say how long anything was on show, so whatever is
     * under the lock clock is due at once; the mark goes when nothing is under the clock any more ([rebaseClock]).
     */
    private var clockWentBack = false

    /** The model's one reading of the time: the clock it was made with, and nothing else. */
    private fun clockNow(): Long {
        val t = monotonicMs()
        if (t < clockHigh) clockWentBack = true else clockHigh = t
        return t
    }

    /** After a clock that went back: count from now on, once nothing it counted is under the clock any more. */
    private fun rebaseClock() {
        if (!clockWentBack) return
        clockWentBack = false
        clockHigh = Long.MIN_VALUE
        lastActivityMs = clockNow()
        if (kitOnShowSinceMs != null) kitOnShowSinceMs = lastActivityMs
    }

    /** When the person last touched or typed, on the model's clock. */
    private var lastActivityMs: Long = clockNow()

    /** Nothing of the app is on show: set by [backgrounded] and [wentAway], cleared by [returnedToForeground]. */
    private var away = false

    /**
     * The app is in the background ([backgrounded]), not merely away ([wentAway]): set by [backgrounded], cleared by
     * [returnedToForeground] and [close]. A vault seen open while it stands is locked at once ([lockIfOpenedInBackground]).
     */
    private var inBackground = false

    /**
     * The vault in [s] is open while the app is in the background (an unlock that ended during the trip): it is locked
     * now, before anything of it is handed or drawn; true when it was.
     */
    private fun lockIfOpenedInBackground(s: AppSnapshot): Boolean {
        if (!inBackground || s.phase != AppPhase.UNLOCKED) return false
        lockNow()
        return true
    }

    /** The model ended ([close]): nothing of a kit is read or held from then on. */
    private var closed = false

    /** The model ended ([close]), by whatever road: read by the screens' watcher, which ends with it ([IphoneScreens]). */
    internal val isClosed: Boolean get() = closed

    /**
     * The person touched or typed. A touch while the app is away or over the cover is no touch of what is under the
     * clock, and one that comes once the lock is due revives nothing: the lock is made instead, away or covered too.
     */
    fun touched() = kitContained {
        val s = api.snapshot
        if (lockIfDue(s)) return@kitContained
        if (away || kitCoverFlow.value) return@kitContained
        if (!locksNow(s)) rebaseClock()
        lastActivityMs = clockNow()
        kitIdleWarningFlow.value = null
    }

    /**
     * The vault came open ([followOpening]): the unlock is the person's act, so the window counts from it, as from a
     * touch. Nothing was under the clock while it was locked, so a clock that went back is counted afresh from here.
     */
    private fun unlockTouched() {
        rebaseClock()
        lastActivityMs = clockNow()
        kitIdleWarningFlow.value = null
    }

    private val kitIdleWarningFlow = MutableStateFlow<CopyLine?>(null)

    /**
     * The engine's warning, its slot filled ([KitScreen.idleWarning]), while a kit is about to be locked away: from
     * [KitScreen.idleWarnBeforeMs] before its limit until the lock. A touch or a key ends it and starts the count again.
     */
    val kitIdleWarning: StateFlow<CopyLine?> get() = kitIdleWarningFlow

    /** When the kit on show came on show (by "a kit is on show", not by the screen object); null while none is. */
    private var kitOnShowSinceMs: Long? = null

    private fun followKitOnShow(s: AppSnapshot) {
        if (!kitOnShow(s)) {
            kitOnShowSinceMs = null
            kitIdleWarningFlow.value = null
            screenshotOf = null
        } else if (kitOnShowSinceMs == null) {
            kitOnShowSinceMs = clockNow()
        }
    }

    /** Call about once a second while the app is visible: locks what is under the clock at its limit. */
    fun tick() = kitContained { tickNow() }

    /** What the idle window and the background lock act on: an open vault, and the kit step (its keys are open). */
    internal fun locksNow(s: AppSnapshot): Boolean = s.phase == AppPhase.UNLOCKED || s.entry is EntryScreen.Kit

    /** A recovery kit is on show in [s]: the journey's kit step, or a kit made in Settings over the open vault. */
    internal fun kitOnShow(s: AppSnapshot): Boolean = kitUnderClock(s) != null

    /** The journey's kit step in [s] shows the kit itself (its groups, or the groups typed back): kept through a trip. */
    private fun entryKitShown(s: AppSnapshot): Boolean =
        (s.entry as? EntryScreen.Kit)?.kit?.step.let { it == KitStep.REVEAL || it == KitStep.CONFIRM }

    /** The kit on show in [s] whose own limit and warning the idle clock runs from: the journey's, or the Settings one. */
    private fun kitUnderClock(s: AppSnapshot): KitScreen? =
        (s.entry as? EntryScreen.Kit)?.kit ?: s.account?.kit?.takeIf { s.phase == AppPhase.UNLOCKED }

    /**
     * How long until the idle lock acts on what [s] shows (zero once it is due), or null where nothing is under the
     * lock clock ([locksNow]). A kit with a limit of its own counts it from the later of its coming on show and the last
     * touch or key; everything else counts the app's window ([autoLockMs]) from the last touch or key. A clock that
     * went back, or a count that cannot be made, is due at once.
     */
    internal fun idleLockDueInMs(s: AppSnapshot = api.snapshot): Long? {
        if (!locksNow(s)) return null
        val now = clockNow()
        if (clockWentBack) return 0L
        val kitLimit = kitUnderClock(s)?.idleLockAfterMs
        val since = if (kitLimit != null) maxOf(lastActivityMs, kitOnShowSinceMs ?: now) else lastActivityMs
        val elapsed = now - since
        if (elapsed < 0L) return 0L
        return ((kitLimit ?: autoLockMs()) - elapsed).coerceAtLeast(0L)
    }

    /** The engine's content open when the model's own lock failed ([unreadContent] when it could not be read); null with none. */
    private var lockFailedOver: Any? = null
    private val unreadContent = Any()

    /**
     * The lock is due over [s] and still not made, or the model's own lock failed over the vault still open (the
     * engine's lock threw): nothing of the vault is handed. That mark goes once the vault is seen closed or another
     * content is open (an unlock the model did not see); a content that cannot be read keeps it.
     */
    private fun lockFailed(s: AppSnapshot): Boolean {
        if (s.phase != AppPhase.UNLOCKED) lockFailedOver = null
        val over = lockFailedOver
        if (over != null && over !== unreadContent && over !== (try { api.content } catch (t: Throwable) { if (!Contained.isFault(t)) throw t; over })) lockFailedOver = null
        return s.phase == AppPhase.UNLOCKED && (lockFailedOver != null || idleLockDueInMs(s) == 0L)
    }

    /**
     * The item's page brought to the clock's now: the one-time code's beat ([beatCode]) and the end of a copy's sign
     * ([endCopySign]), that of the Password health page's copy too ([endHealthCopySign]). Not while a lock is due now
     * over [s]: nothing of an item is read for a vault that locks. Run at each tick and at the return to the foreground,
     * so the page is current at once, with no tick between.
     */
    private fun followItemOnShow(s: AppSnapshot) {
        if (idleLockDueInMs(s) == 0L) return
        val now = clockNow()
        beatCode(s, now)
        endCopySign(now)
        endHealthCopySign(now)
        endSettingsCopySign(now)
    }

    /** A lock that is due is made now, before anything else is done or handed; true when it was. */
    private fun lockIfDue(s: AppSnapshot): Boolean {
        if (!locksNow(s) || idleLockDueInMs(s) != 0L) return false
        kitIdleWarningFlow.value = null
        lockNow()
        return true
    }

    private fun tickNow() {
        val s = api.snapshot
        followKitOnShow(s)
        // Before the kit's count below can return early.
        followItemOnShow(s)
        beatDeviceLink(s)
        beatLinks(s)
        // Every kit carries the engine's limit and its warning: counted on this one timer from the later of the kit coming
        // on show and the last touch or key. At the limit the model locks; the lock wipes the kit. The app's own window
        // stays only for a kit that carries no limit.
        val kit = kitUnderClock(s)
        val kitLimit = kit?.idleLockAfterMs
        if (kit != null && kitLimit != null) {
            val left = idleLockDueInMs(s) ?: kitLimit
            val onKit = kitLimit - left
            val warnFrom = kitLimit - (kit.idleWarnBeforeMs ?: 0L)
            kitIdleWarningFlow.value = kit.idleWarning?.takeIf { onKit in warnFrom until kitLimit }
            if (left == 0L) {
                kitIdleWarningFlow.value = null
                lockNow()
            }
            refreshKeepScreenOn()
            return
        }
        kitIdleWarningFlow.value = null
        lockIfDue(s)
        // A verified recovery left unattended on its new-password screen is dropped; the engine runs no timer for it.
        if (s.entry is EntryScreen.ReplacePassword) {
            val idle = clockNow() - lastActivityMs
            if (clockWentBack || idle < 0L || idle >= RECOVERY_IDLE_MS) {
                api.entry.startOver()
                say(ModelLine.RECOVERY_IDLE_DROPPED)
            }
        }
        refreshKeepScreenOn()
    }

    /**
     * The app went to the background. A kit on show is covered first, whichever screen shows it, unless it stands on
     * its confirm step, which shows no kit and is left as it is so that it can be finished after the return
     * ([coversAtLeave]). Answers whether the kit is covered, in this same call, so that the screen draws the cover
     * before the system takes the picture of the app for its app switcher.
     *
     * The kit step before the vault opens (the sign-up kit, a kit made at an unlock, a kit after a recovery), while it
     * shows the kit itself (the kit on screen, or its confirm step), is taken as [wentAway] takes a leaving: nothing
     * locks now, so that the person may leave to read the kit they saved and come back to confirm it; a lock
     * already due is made. The kit's own idle limit keeps running while the app is away, and [returnedToForeground]
     * locks before anything is drawn when it ran out; a return in time shows the same kit behind the cover. The app
     * closes the print panel on every trip, so a print the person had not yet sent is started again from the kit, which
     * is still there.
     *
     * Every other trip locks at once: the kit step while its kit is still being made or was not made (nothing of the
     * person's is lost there, and neither the master password typed into it nor a kit nobody has seen waits in the
     * background), an open vault (a kit made in Settings with it), and a verified recovery's new-password step starts
     * over. The rule also holds for an unlock that ends during the trip: the vault it opens is
     * locked as soon as the model sees it open, until [returnedToForeground].
     */
    fun backgrounded(): Boolean {
        var covered = false
        // A real trip to the background: the return may ask for quick unlock by itself once more.
        quickMayAskByItself = true
        inBackground = true
        closeAsks()
        letGoHeldAsk()
        kitContained {
            away = true
            // The engine is told first, so that a kit it publishes from here on is known as never seen.
            contained { api.wentAway() }
            val s = snapshotOrNull()
            if (coversAtLeave(s)) covered = cover()
            if (s != null && entryKitShown(s)) {
                lockIfDue(s)
            } else {
                if (s != null && locksNow(s)) lockNow()
                // A verified recovery does not wait in the background.
                if (s?.entry is EntryScreen.ReplacePassword) api.entry.startOver()
            }
            refreshKeepScreenOn()
        }
        return covered || kitCoverFlow.value
    }

    /**
     * The app left the foreground in a way that does not lock now (an excursion such as a share sheet or the print
     * screen): nothing of it is on show, so a kit that comes on show from here on is locked away at once. A kit on show
     * is covered, and the answer says so in this same call ([backgrounded]); a lock already due is made. A kit on its
     * confirm step is neither covered nor let go, so that the person may leave to read the kit where they saved it and
     * finish the confirm after the return ([coversAtLeave]).
     */
    fun wentAway(): Boolean {
        var covered = false
        closeAsks()
        // The questions of the bare vault list go with every other ask.
        letGoHeldAsk()
        kitContained {
            away = true
            contained { api.wentAway() }
            val s = snapshotOrNull()
            if (coversAtLeave(s)) covered = cover()
            if (s != null) lockIfDue(s)
            refreshKeepScreenOn()
        }
        return covered || kitCoverFlow.value
    }

    /** The model's own subscription to the engine's snapshots ([followSnapshots]); ended by [close]. */
    private var following: Job? = null

    /** Whether a kit was on show in the last snapshot [followSnapshots] saw: a kit's arrival is the change to one. */
    private var kitWasOnShow = false

    /** How many kits came on show while the app was away and were locked away at once. */
    private var kitsLockedAway = 0

    private val kitCoverFlow = MutableStateFlow(false)

    /** A kit on show was covered when the app went away; it stays covered until [uncoverKit]. */
    val kitCovered: StateFlow<Boolean> get() = kitCoverFlow

    private val kitCoverByFaultFlow = MutableStateFlow(false)

    /**
     * The cover on show is the one a fault in the kit's own work made while the app stayed on screen ([kitContained]):
     * the kit was closed, so nothing shows it again ([uncoverKit] does nothing over it). False for the background's cover.
     */
    val kitCoveredByFault: StateFlow<Boolean> get() = kitCoverByFaultFlow

    /**
     * A leave of the app covers the kit on show in [s] (and an unknown state, to be safe), except a kit on its confirm
     * step: that step shows no kit, and it proves that the person can read the kit where they saved it, so they leave
     * to read it and come back to the same step, its typed groups and its idle count kept.
     */
    private fun coversAtLeave(s: AppSnapshot?): Boolean {
        if (s == null) return true
        val kit = kitUnderClock(s) ?: return false
        return kit.step != KitStep.CONFIRM
    }

    /** The kit on show is covered: out of the model's memory until the person uncovers it and it is read again. */
    private fun cover(): Boolean {
        kitCoverFlow.value = true
        kitHold.wipe()
        return true
    }

    /**
     * "Show the kit again" on the cover: the person's touch, so the kit's count starts again from it. Nothing while the
     * app is away or after the model ended: the cover stays for the person to see at the return. Nothing over the fault's
     * cover ([kitCoveredByFault]): the kit was closed, and the way on is the lock ([lock]), which leaves the kit's screen.
     */
    fun uncoverKit() {
        // The fault's cover: the kit was closed, and nothing shows it again.
        if (away || closed || kitCoverByFaultFlow.value) return
        kitCoverFlow.value = false
        kitCoverByFaultFlow.value = false
        touched()
        kitContained { refreshKeepScreenOn() }
    }

    // ---- the screen captured, and a screenshot of the kit ----

    /** The phone's screen is captured now, as the app's capture source said last ([screenCaptured]). */
    private var captured = false

    /** The kit a screenshot was taken of while it was drawn ([screenshotTaken]), by identity; null while none. */
    private var screenshotOf: KitScreen? = null

    /**
     * The phone's screen is captured ([captured] true: recorded, mirrored or shown over AirPlay) or no longer (false), as
     * the app's one capture source says it: once before anything is drawn, and at every change. While it is, the kit's
     * reveal is not built ([IphoneKitRows]): one line stands in its place, with no groups, no picture and no press that
     * prints the kit, and what the model holds of a reveal is wiped in this call. Once the capture ends, the same kit is
     * read again from the engine and shown with no press of the person's. A screenshot while it is says nothing
     * ([screenshotTaken]). The rows follow at the next drawing, which Swift asks for after this call. Contained; a
     * closed model takes nothing.
     */
    fun screenCaptured(captured: Boolean) {
        if (closed || this.captured == captured) return
        this.captured = captured
        kitContained {
            if (captured) kitHold.wipe()
            refreshKeepScreenOn()
        }
    }

    /** The phone's screen is captured now ([screenCaptured]): the kit's rows build no reveal. */
    internal val screenIsCaptured: Boolean get() = captured

    /**
     * The phone took a screenshot now. Where a kit stands on its reveal and is drawn (its reveal held, not covered, the
     * screen not captured, the app on show), that kit's reveal says from now on that the screenshot is a copy of the kit
     * ([IphoneKitRows]); a second screenshot of the same kit adds nothing. Anywhere else it does nothing: on a page with
     * no kit, on the kit's check (which shows no kit), over a cover, or while the screen is captured. The line goes with
     * the kit. Swift draws again after this call. Contained; a closed model takes nothing.
     */
    fun screenshotTaken() {
        if (closed || away || captured || kitCoverFlow.value) return
        kitContained {
            val kit = kitUnderClock(api.snapshot) ?: return@kitContained
            if (kit.step == KitStep.REVEAL && kitHold.shows(kit)) screenshotOf = kit
        }
    }

    /** A screenshot was taken of [kit] while it was drawn ([screenshotTaken]). */
    internal fun screenshotTakenOf(kit: KitScreen): Boolean = screenshotOf === kit

    private val keepScreenOnFlow = MutableStateFlow(false)

    /**
     * While a kit is on show (not covered, the app in the foreground), the phone's screen stays on until the kit's own
     * limit, so that the limit and its warning end it and not the phone's screen timeout. Nothing else keeps the
     * screen on, and this goes the moment no kit is on show, and on every way out.
     */
    val keepScreenOn: StateFlow<Boolean> get() = keepScreenOnFlow

    private fun refreshKeepScreenOn(s: AppSnapshot? = snapshotOrNull()) {
        keepScreenOnFlow.value = s != null && !closed && !away && !kitCoverFlow.value && !captured && kitOnShow(s) && (idleLockDueInMs(s) ?: 0L) > 0L
    }

    /** The model's own lock of what is under the clock: whatever is held of a kit goes with it, and so does the content. */
    private fun lockNow() {
        // Every ask of the person's closes with the lock, and what it held goes, in this same call.
        closeAsks()
        // The question of the list of copies no longer shared goes with them.
        letGoHeldAsk()
        kitHold.wipe()
        // A lock made in front of the person asks nothing by itself, whatever was read before.
        if (!away) quickMayAskByItself = false
        // A refusal said under a notice of a move stored outside it goes with the list it was said on.
        moveStoredSaid.clear()
        // And so does a refusal said under a notice of a change that waited, and under a contact's changed key.
        waitingNoticeSaid.clear()
        keyChangedSaid.clear()
        // And what was said under a vault's change that waits on the Sharing page, or at its top.
        waitingChangeSaid.clear()
        saidAbove.clear()
        recoveryPromptSaid.clear()
        // And so does a refusal said under a changed recovery key or Keep that, with their numbers: their fields are new
        // after the unlock, so a text typed before the lock never counts after it.
        operatorPromptSaid.clear()
        letGoOperatorPrompts()
        // And so does a refusal said under a list of people; its ticks stand, by their object, until it no longer stands.
        peopleListSaid.clear()
        // And so does a refusal said under a person another device made, with the numbers of those prompts, so that a
        // press kept from before the lock never counts after it.
        personPromptSaid.clear()
        letGoPersonPrompts()
        // And so does what is said under a connection whose answer was not posted, with the numbers of those prompts.
        connectionPromptSaid.clear()
        letGoConnectionPrompts()
        // The marks of a kit's retry awaited and of a kit moved on go too: an engine call of a kit from before the lock
        // never holds the press of a kit made after it.
        kitRetrying = null
        kitProceeded = null
        // A move's answer kept for its page is not said after the unlock.
        moveAnswerHeld = null
        // The earlier versions read for the page, and the choices of another vault, go before the content does. A lock is
        // not a cancel: the engine keeps an unfinished move or copy's plan for a try again after the unlock ([letGoMove]).
        contained { letGoMove(cancel = false) }
        contained { letGoHistory() }
        // The links close before the engine locks: the screen never stands unseen behind the lock.
        contained { closeLinksAtLock() }
        // The editor's draft of files is closed only after the engine locked, where the content goes ([refreshContent]):
        // closed first, it would make the engine give up a save it keeps over a lock, with the files set aside for it.
        try {
            try {
                api.lock()
            } catch (t: Throwable) {
                // The model's own lock failed: the vault open now hands nothing until it is closed ([lockFailed]).
                lockFailedOver = unreadContent
                contained { lockFailedOver = api.content ?: unreadContent }
                throw t
            }
            lockFailedOver = null
            kitHold.wipe()
            if (!locksNow(api.snapshot)) rebaseClock()
        } finally {
            // Also when the engine's lock throws: a lock that fell due and failed then hands nothing ([lockFailed]).
            contained { refreshContent(api.snapshot) }
        }
    }

    /**
     * The person's lock (the lock button, the lock screen's own), as Swift calls it: never the engine's lock directly.
     * It is the model's own lock: the kit it holds is wiped, the asks close and no content is handed, in this same call;
     * a fault of the engine's lock is said above the screen.
     */
    fun lock() = kitContained { lockNow() }

    /** The snapshot, or null when it cannot be read (the fault is said by whoever contains it). */
    private fun snapshotOrNull(): AppSnapshot? = try {
        api.snapshot
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        null
    }

    /**
     * Run [block] of the lock clock's and the kit's own work, contained. A fault there leaves the model unable to say
     * what is on show, so it ends the kit's screen: the kit is wiped, covered where it may still be on show, its warning
     * goes and the screen is let go.
     */
    private inline fun kitContained(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            kitHold.wipe()
            kitIdleWarningFlow.value = null
            val s = snapshotOrNull()
            if (s == null || kitOnShow(s)) {
                kitCoverFlow.value = true
                kitCoverByFaultFlow.value = true
            }
            keepScreenOnFlow.value = false
        }
    }

    // ---- the kit's refusal ----

    private val kitRefusalFlow = MutableStateFlow<KitRefusal?>(null)

    /** The refusal that came with the kit on show, if any ([KitRefusal]). */
    val kitRefusal: StateFlow<KitRefusal?> get() = kitRefusalFlow

    /** The kit with a refusal was typed back: the journey is at the first screen, which says the refusal's own line. */
    private fun kitTypedBack(refusal: KitRefusal, s: AppSnapshot) {
        if (s.entry is EntryScreen.Kit) return
        kitRefusalFlow.value = null
        if (s.entry is EntryScreen.FirstRun) {
            // No kit is left: the engine's reason line for the result, in place of its sentence (which says to save the
            // kit now); the result stays with it, for its way out.
            val words = KeptStops.lineWithoutKit(refusal.result)?.let { Words.key(it) } ?: refusal.words ?: Words.ofResult()
            saidFlow.value = Said(placeOf(s), refusal.result, words, retryAfterSeconds = api.retryAfterSeconds(), journey = journeyOf(s))
        }
    }

    /** The kit with a refusal is no longer on show: what stood beside it goes with it. */
    private fun followKitRefusal(s: AppSnapshot) {
        val kit = (s.entry as? EntryScreen.Kit)?.kit
        if (kit?.notKeptLine == null) kitRefusalFlow.value = null
    }

    // ---- the kit as the screens draw it ----

    /** What the kit screens draw from ([KitHold]): wiped on every road out of the kit. */
    val kitHold: KitHold = KitHold(
        read = { kit -> api.kit.kitDocument(kit) },
        mayRead = { kit -> !closed && !away && !kitCoverFlow.value && snapshotOrNull()?.let { kitUnderClock(it) } === kit },
    )

    /**
     * Confirm [kit] with the groups typed into [kitHold]: they are made into the engine's text at this call and handed
     * straight to it. Nothing is sent unless every field of [kit] holds something. The work under way keeps nothing of
     * that text: it is handed over and the work's own hold on it dropped in the same step, so a lock while the server is
     * asked leaves no typed group in the model's memory. Its answer is said by the check itself ([SaidSection.KIT_CHECK]),
     * under the check's tries line, not under the screen's top.
     */
    fun confirmTypedKit(kit: KitScreen, after: (KitConfirmResult) -> Unit = {}) {
        var typed: List<String>? = kitHold.typedGroups(kit) ?: return
        runIn(SaidSection.KIT_CHECK, {
            val handed = typed ?: return@runIn KitConfirmResult.STALE
            typed = null
            this.kit.confirmKit(kit, handed)
        }, after = after)
    }

    /** The retry of a kit that is awaited: a second one is not asked meanwhile. */
    private var kitRetrying: Any? = null

    /**
     * Make [kit] again on its step NOT_MADE ([io.silencelen.andvari.core.app.KitApi.retryKit]) with the master
     * [password] exactly as typed, once, by [run], so that its answer is said in place as every intent's is. Only while no
     * retry is awaited, [password] is not empty, [kit] stands on that step and is the very kit on show (the journey's or
     * the one with the vault open), and the engine is not busy; otherwise nothing is launched and null is answered.
     * [password] is kept in no state of this model.
     */
    internal fun retryKitAnswering(kit: KitScreen, password: String, after: (KitConfirmResult) -> Unit): Job? {
        if (kitRetrying != null) return null
        if (password.isEmpty()) return null
        if (kit.step != KitStep.NOT_MADE) return null
        if (appBusy()) return null
        val s = snapshotOrNull() ?: return null
        if (kitUnderClock(s) !== kit) return null
        val mark = Any()
        kitRetrying = mark
        val job = try {
            run({ this.kit.retryKit(kit, password) }, after)
        } catch (t: Throwable) {
            if (kitRetrying === mark) kitRetrying = null
            throw t
        }
        job.invokeOnCompletion { if (kitRetrying === mark) kitRetrying = null }
        return job
    }

    /** The kit this model last asked to go on to the confirming, by identity: a kit is asked for once. */
    private var kitProceeded: KitScreen? = null

    /**
     * From the reveal of [kit] to its confirming ([io.silencelen.andvari.core.app.KitApi.proceedToConfirm]), once per
     * kit object, and only while the model is neither ended nor away, the kit is not covered, no retry is awaited, the
     * engine is not busy, [kit] stands on its reveal and is the very kit under the clock. A fault of the call is contained as the kit's own
     * work is: the kit is let go and covered. The hold lets the groups go at the snapshot that leaves the reveal.
     */
    fun proceedKitToConfirm(kit: KitScreen) {
        if (closed || away || kitCoverFlow.value) return
        if (kitRetrying != null) return
        if (kit.step != KitStep.REVEAL) return
        if (kitProceeded === kit) return
        if (appBusy()) return
        val s = snapshotOrNull() ?: return
        if (kitUnderClock(s) !== kit) return
        kitProceeded = kit
        kitContained { api.kit.proceedToConfirm(kit) }
    }

    /**
     * From the confirming of [kit] back to its reveal ([io.silencelen.andvari.core.app.KitApi.showKitAgain]), once per
     * kit object, and only while the model is neither ended nor away, the kit is not covered, no retry is awaited, the
     * engine is not busy, [kit] stands on its confirm step and is the very kit under the clock. What was typed into the
     * hold for [kit] goes first. A fault of the call is contained as the kit's own work is: the kit is let go and
     * covered. The reveal is read again from the engine at its first drawing.
     */
    fun showKitAgain(kit: KitScreen) {
        if (closed || away || kitCoverFlow.value) return
        if (kitRetrying != null) return
        if (kit.step != KitStep.CONFIRM) return
        if (kitProceeded === kit) return
        if (appBusy()) return
        val s = snapshotOrNull() ?: return
        if (kitUnderClock(s) !== kit) return
        kitProceeded = kit
        kitContained {
            kitHold.wipe()
            api.kit.showKitAgain(kit)
        }
    }

    // ---- a sign-in's two-step code that the engine already used ----

    private val codeSpentFlow = MutableStateFlow(false)

    /**
     * The sign-in's two-step code was answered with anything but DONE (or the sending failed) while the screen still
     * asks for a code: the engine used up the step's pending code before it called the server, so every further code
     * would be refused as stale until the person went back. The code field gives way to the way back.
     */
    val signInCodeSpent: StateFlow<Boolean> get() = codeSpentFlow

    /** A code is being sent: a second one is not sent meanwhile. */
    private var codeSending = false

    private fun stillAsksForCode(): Boolean = try {
        (api.snapshot.entry as? EntryScreen.SignIn)?.codeNeeded == true
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        true
    }

    /**
     * Send the sign-in's two-step code ([io.silencelen.andvari.core.app.EntryApi.submitSignInCode]). Nothing is sent
     * while a code is spent or while one is being sent.
     */
    fun submitSignInCode(screen: EntryScreen.SignIn, code: String, after: () -> Unit = {}) {
        sendSignInCode(screen, code) { after() }
    }

    /**
     * As [submitSignInCode], with the engine's answer handed to [after], and the job that sends it: null when nothing
     * was sent (the code is spent, one is being sent, or a fault at the tap), so that a caller knows no answer comes.
     */
    internal fun sendSignInCode(screen: EntryScreen.SignIn, code: String, after: (SignInAnswer) -> Unit): Job? {
        if (codeSpentFlow.value || codeSending) return null
        codeSending = true
        val launched = launchIntent({
            try {
                entry.submitSignInCode(screen, code)
            } catch (t: Throwable) {
                codeSending = false
                if (stillAsksForCode()) codeSpentFlow.value = true
                throw t
            }
        }, null, { r ->
            codeSending = false
            if (!r.done && stillAsksForCode()) codeSpentFlow.value = true
            after(r)
        })
        // Nothing was sent (a fault at the tap, said above): the step is not left waiting for a code under way.
        if (launched == null) codeSending = false
        return launched
    }

    /**
     * The model ends: whatever it holds of a kit is wiped and nothing of one is read again, and the screen is let go.
     * From then on nothing is handed (no content), nothing is sent (no intent, no act, no link) and nothing is listened
     * to (its subscription to the engine's snapshots ends, and a drawn snapshot does nothing). The Swift app calls it
     * when it lets go of the model.
     */
    fun close() {
        closed = true
        inBackground = false
        following?.cancel()
        closeAsks()
        kitHold.wipe()
        kitIdleWarningFlow.value = null
        keepScreenOnFlow.value = false
        val shown = contentFlow.value as? GuardedContent
        letGoGenerated()
        // The earlier versions read for the page on show go before the content does, as the way back does, and so do the
        // choices of another vault, with no cancel of their unfinished move or copy ([letGoMove]).
        contained { letGoMove(cancel = false) }
        contained { letGoHistory() }
        letGoEditorDraft()
        itemFlow.value = null
        letGoSettingsCopySign()
        listRecent = false
        listKindHeld = IphoneVaultRows.KIND_ALL
        listVaultHeld = IphoneVaultRows.VAULT_ALL
        trashSaidHeld = null
        trashOpening = null
        letGoTrash()
        trashActing = null
        closeHeldTrash(shown)
        syncNowSaidHeld = null
        syncNowSaidOutcome = null
        syncNowRunning = null
        endEverySyncWait()
        adding = null
        settingsFor = null
        letGoBackup()
        letGoDevicesOpen()
        letGoDeletionOpen()
        letGoTwoStepOpen()
        letGoPasswordChange()
        letGoRecovery()
        letGoQuickUnlock()
        letGoAutofillSettingsAsk()
        sharingFor = null
        sharingKeepsMembers = false
        saveElsewhereAskFor = null
        removeAskFor = null
        removeAskShownAtMs = null
        letGoLeaveAsk()
        letGoRoleAsk()
        memberNumbers.clear()
        // The numbers of the Links page's waiting shares were given in an opening of the content that goes.
        letGoLinksShareNumbers()
        importSource = null
        letGoHealth()
        contentFlow.value = null
        followContentState(null)
        shown?.retire()
        for (g in handedEarly) g.retire()
        handedEarly.clear()
    }

    // ---- the person's ends and asks ----
    // Every ask the person answers (a sign-out or the switch, forgetting an account whose deletion got no answer, removing
    // the operator's account held here, the name before a link) is held here, not by a screen, so that the model can
    // close it: one at a time, at a lock, when the app goes away, at the model's end, and once what it is about is gone.
    // An answer to a closed ask does nothing. Each answer reads its facts again, and an end runs once.

    /**
     * What an ask is about, read at the ask: the phase, whose session, the vault's opening, and the server's end of it;
     * for a sign-out asked in the entry phase, also the entry screen it was asked over ([entry], told apart by identity).
     */
    private class AskSubject(val phase: AppPhase, val who: String?, val opening: Any?, val endedByServer: Boolean, val entry: Any?) {
        fun same(o: AskSubject): Boolean =
            phase == o.phase && who == o.who && opening == o.opening && endedByServer == o.endedByServer && entry === o.entry
    }

    /**
     * The subject [s] shows. The vault's opening is the model's own number of it ([followOpening]), the same one an
     * answer is said by: snapshots are conflated on their way to the screens, so a lock and an unlock between two
     * drawings are told by the number the model's own subscription keeps, not by a phase a drawing may never show. It
     * is read from the engine's state now, never from a drawn snapshot, which can be older. A state that cannot be read
     * is a new opening (the ask closes).
     *
     * A sign-out's confirmation asked in the entry phase is drawn in the place of a press of the entry screen on show,
     * so it is about that screen too: [kind] [AskKind.SIGN_OUT] there holds the snapshot's entry screen, and once
     * another one is on show (another kind of screen, or the same kind reached anew) the confirmation closes, and a
     * later ended link never shows its second step with its hold long over. The engine hands the same object while a
     * screen is unchanged, so a new drawing of the same screen keeps it open. Every other kind, and every other phase,
     * leaves the screen out.
     */
    private fun subjectOf(s: AppSnapshot, kind: AskKind? = null): AskSubject {
        val who = when (s.phase) {
            AppPhase.UNLOCKED -> s.account?.let { it.email + "|" + it.accountId }
            AppPhase.LOCKED -> s.locked?.prompt?.let { it.email + "|" + it.instance.origin }
            AppPhase.ENTRY -> s.keptSignedOut?.let { it.email + "|" + it.instance.origin }
            AppPhase.STARTING -> null
        }
        val opening: Any? = if (s.phase != AppPhase.UNLOCKED) {
            null
        } else {
            try {
                followOpening(api.snapshot)
            } catch (t: Throwable) {
                if (!Contained.isFault(t)) throw t
                Any()
            }
        }
        val entry: Any? = if ((kind == AskKind.SIGN_OUT || kind == AskKind.FORGET_SERVER || kind == AskKind.FORGET_OTHER_SERVER) && s.phase == AppPhase.ENTRY) s.entry else null
        return AskSubject(s.phase, who, opening, s.locked?.signedOutByServer == true || s.account?.signedOutByServer == true, entry)
    }

    private enum class AskKind { SIGN_OUT, FORGET_UNKNOWN, NAME, REMOVE_HELD, FORGET_SERVER, FORGET_OTHER_SERVER }

    /** The one ask open, if any, and what it is about. */
    private var askKind: AskKind? = null
    private var askSubject: AskSubject? = null

    /** How many times the asks were closed by something other than their own answer. */
    private var asksClosed = 0

    /** A new ask opens over [s]: every other ask closes first, and the engine's own second step goes back to its offer. */
    private fun openAsk(kind: AskKind, s: AppSnapshot) {
        closeAsks()
        contained { s.earlierAccount?.takeIf { it.confirming }?.let { api.entry.keepEarlierAccount(it) } }
        askKind = kind
        askSubject = subjectOf(s, kind)
    }

    /** The open ask still stands over the snapshot on show now. */
    private fun askHolds(kind: AskKind): Boolean {
        if (askKind != kind) return false
        val s = snapshotOrNull() ?: return false
        return askSubject?.same(subjectOf(s, kind)) == true
    }

    /** Close every ask, and drop what each held: the typed name and the act that waited for it, the checks. */
    private fun closeAsks() {
        asksClosed++
        signOutAskOpen?.let {
            signOutAskOpen = null
            it.shut()
        }
        showSignOutAsk(SignOutAsk.SIGN_OUT_ASK_CLOSED)
        forgetUnknownAskedFlow.value = null
        forgetUnknownShownAtMs = null
        nameAskFlow.value = null
        nameAskAfter = null
        linksNameWait = null
        linksNameWaitAccount = null
        removeHeldAskFlow.value = false
        removeHeldFor = null
        forgetServerAskFlow.value = null
        forgetServerShownAtMs = null
        forgetOtherAskFlow.value = null
        forgetOtherShownAtMs = null
        closeDeleteAsk()
        closePasskeyAsk()
        closeVersionAsk()
        closeLeaveAsk()
        closeAddingLeaveAsk()
        askKind = null
        askSubject = null
    }

    /**
     * The ask on show closes once what it is about is gone from [s]; a sign-out's check is read again when [s] is drawn
     * ([refresh]). The model's own subscription closes asks but reads no check: what the first step shows changes only
     * with a drawing, so a confirmation answered over a check that changed since it was drawn is asked again.
     */
    private fun followAsks(s: AppSnapshot, refresh: Boolean = true) {
        // The removal's confirmation lives on the first screen, while it holds the operator's account it was opened for:
        // another account held there closes it at once, so it is never drawn with a line of what is lost that it does
        // not stand for. The engine and the fake hand the same object while the account is unchanged, and the engine
        // removes only that object, so the account is told apart by identity, as at the answer.
        if (removeHeldAskFlow.value && (s.phase != AppPhase.ENTRY || (s.entry as? EntryScreen.FirstRun)?.let { it.heldAsOperator.let { h -> h == null || h !== removeHeldFor } } == true)) closeAsks()
        followNameAsk(s)
        followForgetUnknown(s)
        if (askKind == null) return
        if (askSubject?.same(subjectOf(s, askKind)) != true) {
            closeAsks()
            return
        }
        signOutAskOpen?.let { ask ->
            if (ask.opened != null && s.account?.opened !== ask.opened) closeAsks() else if (refresh) ask.refresh()
        }
        followForgetServer(s, refresh)
        followForgetOther(s, refresh)
    }

    // ---- the sign-out's confirmation and the switch ----

    private var signOutAskOpen: SignOutAsk? = null

    private val signOutAskShownFlow = MutableStateFlow(SignOutAsk.SIGN_OUT_ASK_CLOSED)

    /**
     * The sign-out's confirmation the model holds open, as it stands ([SignOutAsk.state]): its opening, each step, a send
     * or a try under way and its answer. Closed while none is open, whichever way the open one closed. An ask that is not
     * the one held open never changes it.
     */
    val signOutAskShown: StateFlow<SignOutAskState> get() = signOutAskShownFlow

    /** The sign-out's confirmation held open now, if any. */
    internal val signOutAskOpenNow: SignOutAsk? get() = signOutAskOpen

    /**
     * [ask] set its state to [state]: shown when [ask] is the one held open. A state no different from the one shown (a
     * check read again and found the same) changes nothing, so a drawing that reads the check again is not a change.
     */
    internal fun signOutAskSet(ask: SignOutAsk, state: SignOutAskState) {
        if (signOutAskOpen !== ask) return
        val now = if (state.step == SignOutStep.CLOSED) SignOutAsk.SIGN_OUT_ASK_CLOSED else state
        val shown = signOutAskShownFlow.value
        val same = shown.step == now.step && shown.check === now.check && shown.sendAnswer == now.sendAnswer &&
            shown.sending == now.sending && shown.switching == now.switching && shown.trying == now.trying
        if (!same) showSignOutAsk(now)
    }

    /**
     * The model's clock as it read when the shown state's step became the second ([SignOutStep.SECOND]); null while
     * another step is shown. Read on the model's own clock, apart from the lock clock.
     */
    private var signOutSecondShownAtMs: Long? = null

    /**
     * The holds' one reading of the time (the sign-out's second yes, the forgetting's second step): the clock the model
     * was made with, read apart from the lock clock.
     */
    private fun signOutHoldNow(): Long = monotonicMs()

    /** Show [state]: the clock is noted when the second step comes on show, and forgotten when it leaves. */
    private fun showSignOutAsk(state: SignOutAskState) {
        if (state.step != SignOutStep.SECOND) {
            signOutSecondShownAtMs = null
        } else if (signOutAskShownFlow.value.step != SignOutStep.SECOND) {
            signOutSecondShownAtMs = signOutHoldNow()
        }
        signOutAskShownFlow.value = state
    }

    /**
     * The second step's hold is over ([SIGN_OUT_SECOND_YES_HOLD_MS]): the shown step is the second, and the clock reads at
     * least the hold more than when it came on show. A clock that reads less than that is not over, and the hold counts
     * again from the lower reading.
     */
    internal fun signOutSecondYesHoldOver(): Boolean {
        if (signOutAskShownFlow.value.step != SignOutStep.SECOND) return false
        val since = signOutSecondShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            signOutSecondShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The confirmation of "Sign out" ([SignOutAsk]): in Settings, on the lock screen, and for the account this phone
     * keeps although its server signed it out (from the journey, after the warning). The copy is deleted, and the app
     * is back at the first screen; it is the person's own act.
     */
    fun signOutAsk(): SignOutAsk = SignOutAsk(this, { signOut() }, { signOutConfirmed(it) }, false, null)

    /**
     * The confirmation of the switch to another server's invitation, which signs out of this one ([SignOutAsk]). It
     * opens only for the engine's invitation on show ([io.silencelen.andvari.core.app.AccountSnapshot.opened]), whose
     * server the engine named; nothing is sent to that server before the person confirms.
     */
    fun switchAsk(opened: OpenedInvite.OtherInstance): SignOutAsk =
        SignOutAsk(this, { links.switchInstance(opened) }, { links.switchInstanceConfirmed(opened, it) }, true, opened)

    /** [ask] opens, as the one ask: false (nothing opens) for a switch whose invitation is not the one on show. */
    internal fun signOutAskOpens(ask: SignOutAsk): Boolean {
        if (endUnderWay) return false
        val s = snapshotOrNull() ?: return false
        if (ask.opened != null && (s.phase != AppPhase.UNLOCKED || s.account?.opened !== ask.opened)) return false
        var opened = false
        contained {
            openAsk(AskKind.SIGN_OUT, s)
            signOutAskOpen = ask
            opened = true
        }
        return opened
    }

    /** [ask] is the ask open, and what it is about is still on show. */
    internal fun signOutAskHolds(ask: SignOutAsk): Boolean {
        if (signOutAskOpen !== ask || !askHolds(AskKind.SIGN_OUT)) return false
        return ask.opened == null || snapshotOrNull()?.account?.opened === ask.opened
    }

    /** [ask] closed by its own answer or by the person. */
    internal fun signOutAskClosed(ask: SignOutAsk) {
        if (signOutAskOpen !== ask) return
        signOutAskOpen = null
        showSignOutAsk(SignOutAsk.SIGN_OUT_ASK_CLOSED)
        askKind = null
        askSubject = null
    }

    /** The engine's check now; a fault is said above, and reads as none. */
    internal fun signOutCheckNow(): SignOutCheck? = try {
        api.signOutCheck()
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        null
    }

    /** Where the asks stand now, for an end that may have to be asked again once it is answered ([mayAskAgain]). */
    private class AskMark(val subject: AskSubject?, val closings: Int)

    internal fun askSubjectNow(): Any = AskMark(snapshotOrNull()?.let { subjectOf(it) }, asksClosed)

    /** Nothing closed the asks since [at], what they are about is the same, and no other ask is open. */
    internal fun mayAskAgain(at: Any): Boolean {
        if (at !is AskMark || at.closings != asksClosed || askKind != null) return false
        val now = snapshotOrNull()?.let { subjectOf(it) } ?: return false
        return at.subject?.same(now) == true
    }

    // ---- the removal of this phone's operator account ----

    private val removeHeldAskFlow = MutableStateFlow(false)

    /** The first screen shows its confirmation to remove the operator's account held on this phone. */
    val removeHeldAsked: StateFlow<Boolean> get() = removeHeldAskFlow

    /** The held account the confirmation was opened for. */
    private var removeHeldFor: HeldOperatorAccount? = null

    /**
     * "Remove this account from this phone": from a stop on another screen, the journey goes to the first screen (only
     * it carries [EntryScreen.FirstRun.heldAsOperator]) and its confirmation opens there; on the first screen it opens
     * in place. Nothing is removed before the person confirms it ([removeHeldOperator]).
     */
    fun askRemoveHeldOperator() {
        if (snapshotOrNull()?.entry !is EntryScreen.FirstRun) act { entry.startOver() }
        val s = snapshotOrNull() ?: return
        val held = (s.entry as? EntryScreen.FirstRun)?.heldAsOperator ?: return
        contained {
            openAsk(AskKind.REMOVE_HELD, s)
            removeHeldFor = held
            removeHeldAskFlow.value = true
        }
    }

    /** The person backs out of the confirmation: nothing is removed. */
    fun keepHeldOperator() {
        if (removeHeldAskFlow.value) closeAsks()
    }

    /**
     * The confirmation's answer: this phone's copy of the held account is deleted, and nothing is sent. Only while the
     * confirmation is open and stands; a held account that changed under it closes the confirmation and is not
     * removed: the person asks again from the first screen, where the new account's line is shown. The change already
     * closes it when the model is given the snapshot ([followAsks]); this check stands for an answer that comes first.
     */
    fun removeHeldOperator() {
        removeHeldOperatorAnswering {}
    }

    /**
     * As [removeHeldOperator], with the engine's answer handed to [after], and the job that removes it: null when
     * nothing was asked of the engine (no confirmation stands, the held account changed or is gone, or a removal is
     * under way).
     */
    internal fun removeHeldOperatorAnswering(after: (PlainResult) -> Unit): Job? {
        if (!removeHeldAskFlow.value) return null
        if (!askHolds(AskKind.REMOVE_HELD)) {
            closeAsks()
            return null
        }
        val held = (snapshotOrNull()?.entry as? EntryScreen.FirstRun)?.heldAsOperator
        if (held == null) {
            closeAsks()
            return null
        }
        if (held !== removeHeldFor) {
            closeAsks()
            return null
        }
        closeAsks()
        return runEndJob(false, null, { entry.removeHeldOperatorAccount(held) }, null, after)
    }

    // ---- "Forget this server" for the server of the server-changed screen, of the lock screen over a damaged record, or of Settings ----
    // The question is opened by the person's press and sends nothing; its yes takes the engine's road once the state on
    // show (the question as opened, with the check it shows) has been on show for the sign-out's second-step hold.

    /**
     * The question "Forget this server" open for [instance], with the engine's check read for it ([check]; null where the
     * engine gave none). The model makes a new object at every opening and for every check it reads that is not the one
     * shown, so that the object on show is the very state the person reads, and the hold counts from its first sight.
     */
    class ForgetServerAsk internal constructor(
        val instance: InstanceSnapshot,
        val check: ForgetServerCheck?,
        /** The opened link whose page the question was opened from; null for every other place. */
        internal val link: OpenedInvite.ServerChanged? = null,
    )

    private val forgetServerAskFlow = MutableStateFlow<ForgetServerAsk?>(null)

    /** The question "Forget this server" on show, as it stands; null while it is closed. */
    val forgetServerAsked: StateFlow<ForgetServerAsk?> get() = forgetServerAskFlow

    /** The model's clock as it read when it first showed [forgetServerAsked]'s object (lowered where the clock went back since). */
    private var forgetServerShownAtMs: Long? = null

    /**
     * [instance] is the one of the question's screen [s] shows, told apart by identity: the server-changed screen in the
     * entry phase, or the lock screen while the record of that server's identity is damaged (where the lock screen draws
     * the question). An unlock, a sign-out or a card that is no longer damaged ends it, and the question closes. While the
     * vault is open: the server on show, while its page is the page drawn ([forgetServerPage], with no screen of the
     * account's in front of the vault's pages: Settings, or the vault's own page with nothing over it for a stopped or
     * damaged card and for a move to an address this device already holds); Back, another page, a lock, a sign-out or
     * another card ends it. Where [link] is given, the question belongs to the page of that opened link, whose server
     * changed: it stands only while that very link, with [instance] its server, is the page drawn
     * ([openedChangedOnShow]); a lock, the link put away or another link on show ends it.
     */
    private fun forgetServerOnShow(s: AppSnapshot, instance: InstanceSnapshot, link: OpenedInvite.ServerChanged?): Boolean = when (s.phase) {
        AppPhase.ENTRY -> link == null && (s.entry as? EntryScreen.ServerChanged)?.instance === instance
        AppPhase.LOCKED -> link == null && s.locked != null && s.instance === instance && instance.card is InstanceCardState.Damaged
        AppPhase.UNLOCKED -> if (link != null) {
            link.instance === instance && openedChangedOnShow(s) === link
        } else {
            s.instance === instance && IphoneVaultRows.shows(placeOf(s), s) && forgetServerPage(instance) != null
        }
        else -> false
    }

    /** The opened link whose server changed, while its page is the page drawn over [s]; null otherwise. */
    private fun openedChangedOnShow(s: AppSnapshot): OpenedInvite.ServerChanged? {
        if (s.phase != AppPhase.UNLOCKED || !IphoneOpenedRows.shows(placeOf(s), s)) return null
        return s.account?.opened as? OpenedInvite.ServerChanged
    }

    /** The opened link on show whose page draws [instance]'s card, where a question for [instance] opens on that page. */
    private fun openedLinkOf(s: AppSnapshot, instance: InstanceSnapshot): OpenedInvite.ServerChanged? =
        openedChangedOnShow(s)?.takeIf { it.instance === instance }

    /**
     * While the vault is open, the page "Forget this server" for [instance] is drawn on, with the content handed now and
     * its state: for a card that is stopped or damaged, and for a move to an address this device already holds, any page
     * of the open vault on which the card's presses act ([cardPageDrawn]: the card draws it there, or in Settings, for a
     * move, the server section); for any other card, the Settings page ([settingsDrawn]), whose server section draws it;
     * null while none of these is the page drawn.
     */
    private fun forgetServerPage(instance: InstanceSnapshot): Pair<GuardedContent, ContentState>? {
        val card = instance.card
        return when {
            card is InstanceCardState.Stopped || card is InstanceCardState.Damaged -> cardPageDrawn()
            card is InstanceCardState.Moved && card.alreadyPinnedThere -> cardPageDrawn()
            else -> settingsDrawn()
        }
    }

    /**
     * The content handed now with its state, while a page of the open vault stands on which the server's card draws its
     * presses on: the vault's own page or any page over it, with no screen of the engine over the vault's pages; null
     * while the person types an item's fields (a new item's editor, or an item's editor on its page), where the card's
     * presses are drawn off so that nothing typed there can be lost by one of them.
     */
    private fun cardPageDrawn(): Pair<GuardedContent, ContentState>? {
        if (adding != null || itemFlow.value?.editor != null) return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val shown = listedContent() ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        return shown to state
    }

    /**
     * The content handed now with its state, while the vault's own page stands with nothing over it: no item's page, no
     * new item's editor, no Trash held or being opened, no Settings, Sharing, Password health or import's first page held,
     * no export or import open in the content, and no screen of the engine over the vault's own pages; null otherwise.
     */
    private fun vaultPageDrawn(): Pair<GuardedContent, ContentState>? {
        if (itemFlow.value != null || adding != null || trashOpening != null) return null
        if (settingsOnShow() || sharingOnShow() || healthOnShow() || importSourceOnShow()) return null
        val s = snapshotOrNull() ?: return null
        if (!IphoneVaultRows.shows(placeOf(s), s)) return null
        val shown = listedContent() ?: return null
        val state = try {
            shown.state
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            return null
        }
        if (state.trash != null || state.csvImport != null || state.exporting != null) return null
        return shown to state
    }

    /**
     * While "Forget this server" offers a backup file over the vault's own page with nothing over it, the press to that
     * backup ([kind] a backup) may open the export from there.
     */
    private fun backupFromForgetQuestion(kind: io.silencelen.andvari.core.app.ExportKind): Boolean {
        if (kind != io.silencelen.andvari.core.app.ExportKind.BACKUP || askKind != AskKind.FORGET_SERVER) return false
        val asked = forgetServerAskFlow.value ?: return false
        if (asked.check?.backupOffered != true) return false
        val s = snapshotOrNull() ?: return false
        val state = cardPageDrawn()?.second ?: return false
        return s.phase == AppPhase.UNLOCKED && asked.link == null && forgetServerOnShow(s, asked.instance, null) && state.exporting == null && state.csvImport == null
    }

    /**
     * The press "Forget this server" for [instance] would open its question now ([askToForgetServer]): the rows draw the
     * press enabled from this answer.
     */
    internal fun forgetServerOpens(instance: InstanceSnapshot): Boolean {
        val s = snapshotOrNull() ?: return false
        return forgetServerOpens(s, instance)
    }

    private fun forgetServerOpens(s: AppSnapshot, instance: InstanceSnapshot): Boolean {
        val link = openedLinkOf(s, instance)
        return forgetServerOnShow(s, instance, link) && !forgetServerContentBusy(s, instance, link)
    }

    /** Show [ask] as the question's state: its first sight is noted with the clock now. */
    private fun showForgetServer(ask: ForgetServerAsk) {
        forgetServerAskFlow.value = ask
        forgetServerShownAtMs = signOutHoldNow()
    }

    /** The engine's check for [instance], read now; a fault is said above the screen, and closes the question. */
    private class ForgetServerRead(val check: ForgetServerCheck?)

    private fun readForgetServerCheck(instance: InstanceSnapshot): ForgetServerRead? = try {
        ForgetServerRead(api.instance.forgetServerCheck(instance))
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        if (askKind == AskKind.FORGET_SERVER) closeAsks()
        fault(null)
        null
    }

    /**
     * "Forget this server" pressed for [instance], the one of the question's screen on show: the question opens (every
     * other ask closes) with the engine's check read for it. Nothing is forgotten, and nothing is sent. Opened again, it
     * is a new state and its hold counts anew.
     */
    fun askToForgetServer(instance: InstanceSnapshot) {
        val s = snapshotOrNull() ?: return
        if (!forgetServerOpens(s, instance)) return
        val link = openedLinkOf(s, instance)
        val read = readForgetServerCheck(instance) ?: return
        contained {
            openAsk(AskKind.FORGET_SERVER, s)
            showForgetServer(ForgetServerAsk(instance, read.check, link))
        }
    }

    /**
     * With the vault open ([s]), the content the question's page for [instance] is drawn for ([forgetServerPage]) is busy,
     * or that page is not the one drawn: the question's presses wait for it, as the page's own presses do. The page of
     * an opened [link] draws no content: only the engine's own busy holds its presses there.
     */
    private fun forgetServerContentBusy(s: AppSnapshot, instance: InstanceSnapshot, link: OpenedInvite.ServerChanged?): Boolean =
        s.phase == AppPhase.UNLOCKED && link == null && forgetServerPage(instance)?.second?.busy != false

    /** The person backs out of the question: nothing is forgotten. */
    fun cancelForgetServer() {
        if (askKind == AskKind.FORGET_SERVER) closeAsks()
    }

    /**
     * The question follows [s]: it closes once its instance is no longer the one on show; while it stands, a drawing
     * ([refresh]) reads the check again, and a check object other than the one shown is shown as a new state.
     */
    private fun followForgetServer(s: AppSnapshot, refresh: Boolean) {
        val asked = forgetServerAskFlow.value ?: return
        if (askKind != AskKind.FORGET_SERVER || !forgetServerOnShow(s, asked.instance, asked.link)) {
            closeAsks()
            return
        }
        if (!refresh) return
        val read = readForgetServerCheck(asked.instance) ?: return
        if (read.check !== asked.check) showForgetServer(ForgetServerAsk(asked.instance, read.check, asked.link))
    }

    /**
     * The state on show has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from the model's first sight
     * of it. A clock that reads less than the note is not over, and the hold counts again from the lower reading.
     */
    private fun forgetServerHoldOver(): Boolean {
        val since = forgetServerShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            forgetServerShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes, for [ask], the state the person's row was drawn from: only while that is the state on show, its
     * instance is still the one on show, the check read now is the one it shows (another is shown as a new state and asks
     * nothing), the hold is over, with the vault open the content of the question's page is not busy, and, while the
     * vault is not open, no backup file could still be made ([ForgetServerCheck.backupOffered]: with the vault open a
     * press to the backup stands beside the yes, the other screens offer none). Then the engine's road: the check confirmed where it needs confirmation, the plain
     * forgetting otherwise, the person's end marked. An answer that the check no longer holds (STALE, or not confirmed)
     * forgets nothing: the question stays open with the check that holds now, as a new state. The engine's answer is
     * handed to [after]; the job is null when nothing was asked of the engine.
     */
    internal fun forgetServerAnswering(ask: ForgetServerAsk, after: (PlainResult) -> Unit): Job? {
        if (forgetServerAskFlow.value !== ask) {
            // A yes from rows drawn of a state no longer on show: the redraw it brings shows the state on show, whose
            // hold starts anew, so that its lines are in front of the person for the whole hold before its yes.
            if (forgetServerAskFlow.value != null) forgetServerShownAtMs = signOutHoldNow()
            return null
        }
        if (!askHolds(AskKind.FORGET_SERVER)) {
            closeAsks()
            return null
        }
        val s = snapshotOrNull() ?: return null
        val link = ask.link
        if (!forgetServerOnShow(s, ask.instance, link)) {
            closeAsks()
            return null
        }
        if (forgetServerContentBusy(s, ask.instance, link)) return null
        val read = readForgetServerCheck(ask.instance) ?: return null
        if (read.check !== ask.check) {
            showForgetServer(ForgetServerAsk(ask.instance, read.check, link))
            return null
        }
        if (!forgetServerHoldOver()) return null
        val check = read.check
        // The page of an opened link draws no backup press beside the yes, as the screens of a closed vault draw none.
        if (check != null && check.backupOffered && (s.phase != AppPhase.UNLOCKED || link != null)) return null
        val confirmed = check?.takeIf { it.needsConfirmation }
        val instance = ask.instance
        // Forgetting the server of an opened link leaves the session at its own server: not the person's own end.
        val personsEnd = link == null
        return runEndJob(personsEnd, null, {
            if (confirmed != null) this.instance.forgetServerConfirmed(confirmed) else this.instance.forgetServer(instance)
        }, { r -> if (SignOutAsk.notConfirmed(r)) null else wordsFor(r) }) { r ->
            if (personsEnd) personEndAnswered(r.done)
            if (r.done) {
                if (forgetServerAskFlow.value?.instance === instance) closeAsks()
            } else if (r == PlainResult.STALE || SignOutAsk.notConfirmed(r)) {
                forgetServerAgain(instance)
            }
            after(r)
        }
    }

    /** After a refusal: the question for [instance], where it is still open, shows the check that holds now as a new state. */
    private fun forgetServerAgain(instance: InstanceSnapshot) {
        val asked = forgetServerAskFlow.value ?: return
        if (askKind != AskKind.FORGET_SERVER || asked.instance !== instance) return
        val s = snapshotOrNull()
        if (s == null || !askHolds(AskKind.FORGET_SERVER) || !forgetServerOnShow(s, instance, asked.link)) {
            closeAsks()
            return
        }
        val read = readForgetServerCheck(instance) ?: return
        showForgetServer(ForgetServerAsk(instance, read.check, asked.link))
    }

    // ---- "Forget the server at the new address", for a move to an address this device already pins ----
    // This question forgets the OTHER server, the one pinned at the move's new address, never the one whose card is on
    // show; its yes is held as the question above is, from the moment this question came on show. It shows the engine's
    // check of what would go with the copies held there, as "Forget this server" shows its own, and confirms only that
    // very check.

    /**
     * The question "Forget the server at the new address" open for the move [card], with the engine's check read for the
     * server there ([check]; null where the engine gave none). The model makes a new object at every opening and for every
     * check it reads that is not the one shown, so that the object on show is the very state the person reads.
     */
    class ForgetOtherServerAsk internal constructor(
        val card: InstanceCardState.Moved,
        val check: ForgetServerCheck?,
        /** The opened link whose page the question was opened from; null for every other place. */
        internal val link: OpenedInvite.ServerChanged? = null,
    )

    private val forgetOtherAskFlow = MutableStateFlow<ForgetOtherServerAsk?>(null)

    /** The question "Forget the server at the new address" on show; null while it is closed. */
    val forgetOtherServerAsked: StateFlow<ForgetOtherServerAsk?> get() = forgetOtherAskFlow

    /** The model's clock as it read when [forgetOtherServerAsked]'s object came on show (lowered where the clock went back since). */
    private var forgetOtherShownAtMs: Long? = null

    /**
     * [card] is a move to an address this device pins, and the card on show, told apart by identity: of the
     * server-changed screen [s] shows in the entry phase; or, while the vault is open, of the server on show while the
     * vault's own page stands with nothing over it ([vaultPageDrawn]), where the card draws the question. Another page, a
     * lock, a sign-out or another card ends it. Where [link] is given, the question belongs to the page of that opened
     * link, whose server changed: it stands only while that very link, with [card] its server's card, is the page drawn
     * ([openedChangedOnShow]); a lock, the link put away or another link on show ends it.
     */
    private fun forgetOtherOnShow(s: AppSnapshot, card: InstanceCardState.Moved, link: OpenedInvite.ServerChanged?): Boolean = card.alreadyPinnedThere && when (s.phase) {
        AppPhase.ENTRY -> link == null && (s.entry as? EntryScreen.ServerChanged)?.instance?.card === card
        AppPhase.UNLOCKED -> if (link != null) {
            link.instance.card === card && openedChangedOnShow(s) === link
        } else {
            s.instance?.card === card && IphoneVaultRows.shows(placeOf(s), s) && cardPageDrawn() != null
        }
        else -> false
    }

    /** The opened link on show whose page draws [card], where the question for [card] opens on that page. */
    private fun openedLinkOf(s: AppSnapshot, card: InstanceCardState.Moved): OpenedInvite.ServerChanged? =
        openedChangedOnShow(s)?.takeIf { it.instance.card === card }

    /**
     * With the vault open ([s]), the content of the vault's own page is busy, or that page is not the one drawn: the
     * question's presses wait for it, as the page's own presses do. The page of an opened [link] draws no content: only
     * the engine's own busy holds its presses there.
     */
    private fun forgetOtherContentBusy(s: AppSnapshot, link: OpenedInvite.ServerChanged?): Boolean =
        s.phase == AppPhase.UNLOCKED && link == null && cardPageDrawn()?.second?.busy != false

    /**
     * The press "Forget the server at the new address" for [card] would open its question now
     * ([askToForgetOtherServer]): the rows draw the press enabled from this answer.
     */
    internal fun forgetOtherOpens(card: InstanceCardState.Moved): Boolean {
        val s = snapshotOrNull() ?: return false
        return forgetOtherOpens(s, card)
    }

    private fun forgetOtherOpens(s: AppSnapshot, card: InstanceCardState.Moved): Boolean {
        val link = openedLinkOf(s, card)
        return forgetOtherOnShow(s, card, link) && !forgetOtherContentBusy(s, link)
    }

    /** Show [ask] as that question's state: its first sight is noted with the clock now. */
    private fun showForgetOther(ask: ForgetOtherServerAsk) {
        forgetOtherAskFlow.value = ask
        forgetOtherShownAtMs = signOutHoldNow()
    }

    /** The engine's check for the server at [card]'s new address, read now; a fault is said above the screen, and closes the question. */
    private class ForgetOtherRead(val check: ForgetServerCheck?)

    private fun readForgetOtherCheck(card: InstanceCardState.Moved): ForgetOtherRead? = try {
        ForgetOtherRead(api.instance.forgetServerAtNewAddressCheck(card))
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        if (askKind == AskKind.FORGET_OTHER_SERVER) closeAsks()
        fault(null)
        null
    }

    /**
     * "Forget the server at the new address" pressed for [card], the card on show where the question is drawn
     * ([forgetOtherOnShow]: the server-changed screen, or the vault's own page with nothing over it, whose content is
     * not busy): the question opens (every other ask closes, "Forget this server" among them) with the engine's check
     * read for it. Nothing is forgotten, and nothing is sent. Opened again, it is a new state and its hold counts anew.
     */
    fun askToForgetOtherServer(card: InstanceCardState.Moved) {
        val s = snapshotOrNull() ?: return
        if (!forgetOtherOpens(s, card)) return
        val link = openedLinkOf(s, card)
        val read = readForgetOtherCheck(card) ?: return
        contained {
            openAsk(AskKind.FORGET_OTHER_SERVER, s)
            showForgetOther(ForgetOtherServerAsk(card, read.check, link))
        }
    }

    /** The person backs out of that question: nothing is forgotten. */
    fun cancelForgetOtherServer() {
        if (askKind == AskKind.FORGET_OTHER_SERVER) closeAsks()
    }

    /**
     * The question follows [s]: it closes once its card is no longer the one on show; while it stands, a drawing
     * ([refresh]) reads the check again, and a check object other than the one shown is shown as a new state.
     */
    private fun followForgetOther(s: AppSnapshot, refresh: Boolean) {
        val asked = forgetOtherAskFlow.value ?: return
        if (askKind != AskKind.FORGET_OTHER_SERVER || !forgetOtherOnShow(s, asked.card, asked.link)) {
            closeAsks()
            return
        }
        if (!refresh) return
        val read = readForgetOtherCheck(asked.card) ?: return
        if (read.check !== asked.check) showForgetOther(ForgetOtherServerAsk(asked.card, read.check, asked.link))
    }

    /** As [forgetServerHoldOver], for the state of this question. */
    private fun forgetOtherHoldOver(): Boolean {
        val since = forgetOtherShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            forgetOtherShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /**
     * The question's yes, for [ask], the state the person's row was drawn from: only while that is the state on show, its
     * card is still the one on show (told apart by identity: a card the engine renewed is another card, although the
     * engine would take the same check for it, and drawn where [forgetOtherOnShow] says), with the vault open the content
     * of its page is not busy, the check read now is the one it shows (another is shown as a new state and asks nothing)
     * and the hold is over. Then the engine forgets the server at the move's new address, once: the
     * check confirmed where it needs confirmation
     * ([io.silencelen.andvari.core.app.InstanceApi.forgetServerAtNewAddressConfirmed]), the plain forgetting otherwise
     * ([io.silencelen.andvari.core.app.InstanceApi.forgetServerAtNewAddress]). The session stays at its own server, so
     * this is not the person's own end. An answer that the check no longer holds (STALE, or not confirmed) forgets
     * nothing and says nothing: the question stays open with the check that holds now, as a new state; any other answer
     * closes it. The engine's answer is handed to [after]; the job is null when nothing was asked of the engine.
     */
    internal fun forgetOtherServerAnswering(ask: ForgetOtherServerAsk, after: (PlainResult) -> Unit): Job? {
        if (forgetOtherAskFlow.value !== ask) {
            // As for the server on show: the state on show starts its hold anew before the redraw shows its lines.
            if (forgetOtherAskFlow.value != null) forgetOtherShownAtMs = signOutHoldNow()
            return null
        }
        if (!askHolds(AskKind.FORGET_OTHER_SERVER)) {
            closeAsks()
            return null
        }
        val s = snapshotOrNull() ?: return null
        if (!forgetOtherOnShow(s, ask.card, ask.link)) {
            closeAsks()
            return null
        }
        if (forgetOtherContentBusy(s, ask.link)) return null
        val read = readForgetOtherCheck(ask.card) ?: return null
        if (read.check !== ask.check) {
            showForgetOther(ForgetOtherServerAsk(ask.card, read.check, ask.link))
            return null
        }
        if (!forgetOtherHoldOver()) return null
        val card = ask.card
        val confirmed = read.check?.takeIf { it.needsConfirmation }
        return runEndJob(false, null, {
            if (confirmed != null) instance.forgetServerAtNewAddressConfirmed(confirmed) else instance.forgetServerAtNewAddress(card)
        }, { r -> if (SignOutAsk.notConfirmed(r)) null else wordsFor(r) }) { r ->
            if (r == PlainResult.STALE || SignOutAsk.notConfirmed(r)) {
                forgetOtherAgain(card)
            } else if (forgetOtherAskFlow.value?.card === card) {
                closeAsks()
            }
            after(r)
        }
    }

    /** After a refusal: the question for [card], where it is still open, shows the check that holds now as a new state. */
    private fun forgetOtherAgain(card: InstanceCardState.Moved) {
        val asked = forgetOtherAskFlow.value ?: return
        if (askKind != AskKind.FORGET_OTHER_SERVER || asked.card !== card) return
        val s = snapshotOrNull()
        if (s == null || !askHolds(AskKind.FORGET_OTHER_SERVER) || !forgetOtherOnShow(s, card, asked.link)) {
            closeAsks()
            return
        }
        val read = readForgetOtherCheck(card) ?: return
        showForgetOther(ForgetOtherServerAsk(card, read.check, asked.link))
    }

    /**
     * From a device link's end whose line points to the sign-in with the master password: that sign-in, reached as the
     * person would reach it (the first screen, "Sign in", the password sign-in), each step only from the screen it is
     * asked on. Nothing is sent; the server is chosen there.
     */
    fun openPasswordSignInAfterLink(screen: EntryScreen.LinkDeviceEnded) = act {
        if (snapshot.entry !== screen) return@act
        entry.startOver()
        (snapshot.entry as? EntryScreen.FirstRun)?.let { entry.openSignIn(it) }
        (snapshot.entry as? EntryScreen.SignInChoice)?.let { entry.openPasswordSignIn(it) }
    }

    // ---- the notices the person dismisses ----
    // Each is passed on only while it is the notice on show; the model never dismisses one by itself.

    /** The person dismissed the notice that a kit was wiped ([AppSnapshot.kitWiped]), the one on show. */
    fun dismissKitWiped(notice: KitWipedNotice) = contained {
        if (api.snapshot.kitWiped === notice) api.dismissKitWiped(notice)
    }

    /** The person dismissed the notice that the server's policy removed this phone's copy ([AppSnapshot.policyWipe]). */
    fun dismissPolicyWipe(notice: PolicyWipeNotice) = contained {
        if (api.snapshot.policyWipe === notice) api.dismissPolicyWipe(notice)
    }

    /** The person dismissed a move's note ([io.silencelen.andvari.core.app.AccountSnapshot.moveNotes]), the one on show. */
    fun dismissMoveNote(note: MoveNote) = contained {
        if (api.snapshot.account?.moveNotes?.any { it === note } == true) (api.vaults as? MoveNotes)?.dismissMoveNote(note)
    }

    /** The notice that this phone now remembers the new account under the address: its dismiss. */
    fun dismissNewAccountRemembered(notice: NewAccountRememberedNotice) = contained {
        if (api.snapshot.rememberedNewAccount === notice) api.dismissNewAccountRemembered(notice)
    }

    // ---- "Forget the earlier account on this device" (decided on 2026-11-17) ----
    // Each step reads the offer from the snapshot at the person's tap: the model makes none and acts on none it kept (it
    // notes the confirmation on show only to time the second step's hold), so a lock,
    // a screen change or a restart (which the engine answers by taking the confirmation back) can never be crossed.

    /**
     * "Forget the earlier account on this device" on the offer on show: its second step. Nothing is forgotten yet. Where the
     * engine takes the ask, the confirmation it now shows is noted as seen ([followEarlierOnShow]).
     */
    fun askToForgetEarlierAccount() = contained {
        val offer = api.snapshot.earlierAccount?.takeIf { !it.confirming } ?: return@contained
        closeAsks()
        if (api.entry.askToForgetEarlierAccount(offer)) followEarlierOnShow(api.snapshot)
    }

    /**
     * The forgetting's confirmation the model last saw on show, told apart by identity: the engine shows a new object for
     * every confirmation, a new ask's and one it shows again by itself with what holds now when the one answered no longer
     * holds. Null while no confirmation is on show.
     */
    private var earlierOnShow: EarlierAccountKnown? = null

    /** The model's clock as it read when it first saw [earlierOnShow] (lowered where the clock went back since). */
    private var earlierOnShowAtMs: Long? = null

    /**
     * The model saw [s]: a confirmation of the forgetting that is not the one noted is noted with the clock now, the one
     * noted keeps its note, and no confirmation on show clears the note. The clock is read only for a new confirmation.
     */
    private fun followEarlierOnShow(s: AppSnapshot) {
        val confirmation = s.earlierAccount?.takeIf { it.confirming }
        if (confirmation == null) {
            earlierOnShow = null
            earlierOnShowAtMs = null
        } else if (confirmation !== earlierOnShow) {
            earlierOnShow = confirmation
            earlierOnShowAtMs = signOutHoldNow()
        }
    }

    /**
     * The forgetting's confirmation on show now has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from
     * when the model first saw that very object, the same hold as the sign-out's second yes: so the second touch of a
     * double tap never confirms what the person never read, a confirmation the engine showed again by itself included.
     * No confirmation on show: not over. One not seen before is noted now and is not over. A clock that reads less than
     * the note is not over, and the hold counts again from the lower reading.
     */
    internal fun earlierForgetHoldOver(): Boolean {
        val s = snapshotOrNull() ?: return false
        val confirmation = s.earlierAccount?.takeIf { it.confirming }
        if (confirmation == null || confirmation !== earlierOnShow) {
            followEarlierOnShow(s)
            return false
        }
        val since = earlierOnShowAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            earlierOnShowAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /** Cancel: from the second step back to the offer, from the offer away. */
    fun keepEarlierAccount() = contained {
        api.snapshot.earlierAccount?.let { api.entry.keepEarlierAccount(it) }
    }

    /**
     * The second step's button, from the person's own tap only: the confirmation on show now, never one kept from before.
     * Its result's line is said in place ([io.silencelen.andvari.core.app.EarlierAccountKnown.lineFor]). A call that
     * throws is said as a fault in place, the second step stays for the person's next tap, and the model never calls it
     * again by itself; a second tap while one is under way sends nothing.
     */
    fun forgetEarlierAccount() {
        val confirmation = snapshotOrNull()?.earlierAccount?.takeIf { it.confirming } ?: return
        runEnd(false, null, { entry.forgetEarlierAccount(confirmation) }, { r: ForgetEarlierResult -> confirmation.lineFor(r)?.let { Words.line(it) } }) {}
    }

    // ---- the second step of the check of a recovered account ----

    /**
     * The check's second step the model last saw on show ([EntryScreen.CheckAccount.confirming]), told apart by identity:
     * the engine shows a new object for every step it shows. Null while none is on show.
     */
    private var checkAccountOnShow: EntryScreen.CheckAccount? = null

    /** The model's clock as it read when it first saw [checkAccountOnShow] (lowered where the clock went back since). */
    private var checkAccountOnShowAtMs: Long? = null

    /**
     * The model saw [s]: a second step of the check that is not the one noted is noted with the clock now, the one noted
     * keeps its note, and no second step on show clears the note. The clock is read only for a new second step.
     */
    private fun followCheckAccountOnShow(s: AppSnapshot) {
        val confirming = (s.entry as? EntryScreen.CheckAccount)?.takeIf { it.confirming }
        if (confirming == null) {
            checkAccountOnShow = null
            checkAccountOnShowAtMs = null
        } else if (confirming !== checkAccountOnShow) {
            checkAccountOnShow = confirming
            checkAccountOnShowAtMs = signOutHoldNow()
        }
    }

    /**
     * [screen] is the check's second step on show now, and has been for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted
     * from when the model first saw that very object, whoever brought it on show: the same hold as the sign-out's second
     * yes. One not seen before is noted now and is not over; another object than the one on show is not over. A clock
     * that reads less than the note is not over, and the hold counts again from the lower reading.
     */
    internal fun checkAccountHoldOver(screen: EntryScreen.CheckAccount): Boolean {
        val s = snapshotOrNull() ?: return false
        val confirming = (s.entry as? EntryScreen.CheckAccount)?.takeIf { it.confirming }
        if (confirming == null || confirming !== checkAccountOnShow) {
            followCheckAccountOnShow(s)
            return false
        }
        if (confirming !== screen) return false
        val since = checkAccountOnShowAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            checkAccountOnShowAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    // ---- forgetting an account after a deletion whose outcome is not known ----
    // The offer, then the second step; each step reads the engine's check at the person's tap, the call is made only
    // from the second step's own tap, never again by the model, and a lock or a new check object closes the second step.

    private val forgetUnknownAskedFlow = MutableStateFlow<ForgetUnknownAsk?>(null)

    /** The second step on show, for the very check the engine handed out; null: the offer only. */
    val forgetUnknownAsked: StateFlow<ForgetUnknownAsk?> get() = forgetUnknownAskedFlow

    /** The model's clock as it read when it first showed [forgetUnknownAsked]'s object (lowered where the clock went back since). */
    private var forgetUnknownShownAtMs: Long? = null

    /**
     * The second step on show has been on show for at least [SIGN_OUT_SECOND_YES_HOLD_MS], counted from the model's first
     * sight of it, anew at every opening. A clock that reads less than the note is not over, and the hold counts again
     * from the lower reading.
     */
    private fun forgetUnknownHoldOver(): Boolean {
        val since = forgetUnknownShownAtMs ?: return false
        val t = signOutHoldNow()
        if (t < since) {
            forgetUnknownShownAtMs = t
            return false
        }
        return t - since >= SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /** The engine's offer to forget the account after a deletion of unknown outcome, read now; null where none. */
    fun forgetUnknownCheck(): ForgetUnknownDeletion? = try {
        api.forgetAfterUnknownDeletionCheck()
    } catch (t: Throwable) {
        if (!Contained.isFault(t)) throw t
        fault(null)
        null
    }

    /** The offer's tap: the second step, for the check on show now. Nothing is forgotten yet. */
    fun askToForgetUnknownDeletion() {
        val check = forgetUnknownCheck()
        val s = snapshotOrNull()
        if (check == null || s == null) {
            if (askKind == AskKind.FORGET_UNKNOWN) closeAsks()
            return
        }
        contained {
            openAsk(AskKind.FORGET_UNKNOWN, s)
            forgetUnknownAskedFlow.value = ForgetUnknownAsk(check)
            forgetUnknownShownAtMs = signOutHoldNow()
        }
    }

    /** Cancel at the second step: back to the offer. */
    fun keepUnknownDeletion() {
        if (askKind == AskKind.FORGET_UNKNOWN) closeAsks()
        forgetUnknownAskedFlow.value = null
        forgetUnknownShownAtMs = null
    }

    /**
     * The second step's button, from the person's own tap only: the check read now must be the one the step was opened
     * for, and what it is about must still stand; otherwise the step closes and the offer asks again. DONE lands where
     * the engine puts it (the first screen) and says nothing of its own; STALE closes the step; a throw is said in place
     * and the step stays. A second tap while one is under way sends nothing.
     */
    fun forgetUnknownDeletion(section: SaidSection? = null) {
        val asked = forgetUnknownAskedFlow.value?.check ?: return
        forgetUnknownJob(asked, section, { true }) {}
    }

    /**
     * The second step's yes for [ask], the state the person's row was drawn from: only while that is the state on show,
     * as [forgetUnknownDeletion] asks it, and only once that state has been on show for [SIGN_OUT_SECOND_YES_HOLD_MS]
     * ([forgetUnknownHoldOver]), so the second touch of a double tap forgets nothing. The answer is said where the model
     * says it today; the engine's answer is handed to [after]; the job is null when nothing was asked of the engine.
     */
    internal fun forgetUnknownAnswering(ask: ForgetUnknownAsk, after: (PlainResult) -> Unit): Job? {
        if (forgetUnknownAskedFlow.value !== ask) return null
        return forgetUnknownJob(ask.check, null, ::forgetUnknownHoldOver, after)
    }

    /** The forgetting for [asked], the check the second step on show was opened for, once [holdOver] says so. */
    private fun forgetUnknownJob(asked: ForgetUnknownDeletion, section: SaidSection?, holdOver: () -> Boolean, then: (PlainResult) -> Unit): Job? {
        if (!askHolds(AskKind.FORGET_UNKNOWN) || forgetUnknownCheck() !== asked) {
            closeAsks()
            return null
        }
        if (!holdOver()) return null
        val settled = { r: PlainResult -> r.done || r == PlainResult.STALE }
        val words = { r: PlainResult -> if (settled(r)) null else r.sentence?.let { Words.key(it) } ?: Words.ofResult() }
        val after = { r: PlainResult ->
            if (r.done) unknownDeletionForgotten()
            if (settled(r) && forgetUnknownAskedFlow.value?.check === asked) closeAsks()
            then(r)
        }
        // Said where the step is drawn: the deletion section's own place on the deletion screen, the screen's otherwise.
        return runEndJob(false, section, { forgetAfterUnknownDeletion(asked) }, words, after)
    }

    /**
     * The person forgot an account whose deletion got no answer: the outcome this phone could not tell is no longer its
     * to tell (the person was told so at the confirmation), so the first screen says nothing of it. The iPhone keeps no
     * autofill records, so nothing else is forgotten here.
     */
    private fun unknownDeletionForgotten() {
        deletionUnknownFor = null
    }

    private var lastPhase: AppPhase? = null

    /** A lock, or a check that is no longer the one the second step was opened for, closes the second step. */
    private fun followForgetUnknown(s: AppSnapshot) {
        val locked = s.phase == AppPhase.LOCKED && lastPhase != null && lastPhase != AppPhase.LOCKED
        lastPhase = s.phase
        val asked = forgetUnknownAskedFlow.value ?: return
        if (locked || forgetUnknownCheck() !== asked.check) closeAsks()
    }

    // ---- a device link made on this phone ----

    /**
     * The device-link screen was left (Back, or it left the screen for any other reason): a running link is cancelled at
     * the server, and closed where that ended it; an approved or ended one is closed. Nothing is said: the person left.
     * A cancel that came after the link's approval had left and did not drop the link leaves the approved step on show
     * with its own line, for the person to see when they come back; so does an approval that came in just before the
     * cancel took the link, which then sends nothing and the approval stands. A lock and the end of the session cancel
     * it in the engine, and the screen is gone by then, so this finds no link.
     */
    fun leaveDeviceLink() {
        val host = snapshotOrNull()?.account?.deviceLink ?: return
        if (deviceLinkRunning(host)) {
            // A lock overtaking the cancel: the engine cancels the link at the lock itself, and the screen is gone.
            scope.launchOvertakable(onFault = { fault(null) }) {
                val r = api.devices.cancelDeviceLink()
                when {
                    // Only an ended link is closed, never an approved one: an approved step that a late cancel left (the
                    // new device may be approved), or an approval that came in just before the cancel (no cancel was
                    // sent, so it stands), stays, so its line shows. A link that ended meanwhile is closed the same way.
                    r.done || r == PlainResult.STALE ->
                        if (api.snapshot.account?.deviceLink is DeviceLinkHost.Ended) api.devices.dismissDeviceLink()
                    // Never swallowed: the link is still on show, and the screen says why it was not cancelled.
                    else -> api.snapshot.let { now -> note(placeOf(now), r, wordsFor(r), SaidSection.DEVICE_LINK, journeyOf(now)) }
                }
            }
        } else {
            contained { api.devices.dismissDeviceLink() }
        }
    }

    /** The link is still running: leaving the screen cancels it. Approved and ended links are over here. */
    private fun deviceLinkRunning(host: DeviceLinkHost): Boolean =
        host is DeviceLinkHost.Shown || host is DeviceLinkHost.Claimed || host is DeviceLinkHost.TypeDigits || host is DeviceLinkHost.Approvable

    // ---- the account's deletion, and how it ended once its screen is gone ----
    // A deletion that is done is said by the engine's own first-screen notice (EntryScreen.FirstRun.accountDeleted).
    // Only an outcome nobody can tell yet is the model's own here.

    /**
     * The deletion screen's button ([io.silencelen.andvari.core.app.AccountSettingsApi.deleteAccount]) with what the
     * person typed: the person's own end of the session. Its answer is said in the deletion's section with the result
     * itself; DONE and an outcome nobody can tell say nothing there (the first screen's notice, and the deletion screen's
     * own state, say them). A second tap while one is under way sends nothing.
     */
    internal fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?) {
        runEnd(true, SaidSection.DELETION, { settings.deleteAccount(screen, typedEmail, password, code) }, { r -> deletionWords(r) }) { deletionAnswered(it) }
    }

    /**
     * What a deletion says in place: nothing for DONE and an outcome not known; the seven answers Android's screen says
     * in its own entries, in those entries; every other one as now. Never "deleted" for anything else.
     */
    private fun deletionWords(r: DeletionResult): Words? = when (r) {
        DeletionResult.DONE, DeletionResult.OUTCOME_UNKNOWN -> null
        DeletionResult.EMAIL_MISMATCH -> Words.ph(IphonePlaceholder.DELETION_EMAIL_MISMATCH)
        DeletionResult.WRONG_PASSWORD -> Words.ph(IphonePlaceholder.DELETION_WRONG_PASSWORD)
        DeletionResult.CODE_NEEDED -> Words.ph(IphonePlaceholder.DELETION_CODE_NEEDED)
        DeletionResult.WRONG_CODE -> Words.ph(IphonePlaceholder.DELETION_WRONG_CODE)
        DeletionResult.BLOCKED -> Words.ph(IphonePlaceholder.DELETION_BLOCKED)
        DeletionResult.STILL_CHANGING -> Words.ph(IphonePlaceholder.DELETION_STILL_CHANGING)
        DeletionResult.CHANGED_ELSEWHERE -> Words.ph(IphonePlaceholder.DELETION_CHANGED_ELSEWHERE)
        else -> r.sentence?.let { Words.key(it) } ?: Words.ofResult()
    }

    /** A deletion of this account ([io.silencelen.andvari.core.app.AccountSnapshot.accountId]) answered with no outcome. */
    private var deletionUnknownFor: String? = null

    /** Call with what a deletion answered. */
    fun deletionAnswered(r: DeletionResult) {
        personEndAnswered(r == DeletionResult.DONE || r == DeletionResult.OUTCOME_UNKNOWN)
        if (r == DeletionResult.DONE) deletionUnknownFor = null
        // The session may have ended before the answer was taken: the account it was asked for counts.
        if (r == DeletionResult.OUTCOME_UNKNOWN) deletionUnknownFor = snapshotOrNull()?.account?.accountId ?: lastAccountId
    }

    private var lastAccountId: String? = null

    /** The address and the server of the last account open here: the account a deletion with no outcome was for. */
    private var lastAccountAt: Pair<String, String?>? = null

    /**
     * Whether this phone still keeps a copy of the account whose deletion nobody can tell yet: on the lock screen (its
     * session is stored), and on the first screen only while the account kept there ([AppSnapshot.keptSignedOut]) is
     * that one.
     */
    fun deletionCopyKept(s: AppSnapshot = api.snapshot): Boolean {
        if (s.phase == AppPhase.LOCKED) return true
        val kept = s.keptSignedOut ?: return false
        val at = lastAccountAt ?: return false
        return kept.email.equals(at.first, ignoreCase = true) && (at.second == null || kept.instance.origin == at.second)
    }

    private fun followDeletion(s: AppSnapshot) {
        val account = s.account
        if (account != null) {
            lastAccountId = account.accountId
            lastAccountAt = account.email to s.instance?.label?.origin
        }
        val deletion = account?.deletion
        when {
            deletion?.outcomeUnknown == true -> deletionUnknownFor = account.accountId
            // Another account opened here: an earlier one's unknown outcome is not this one's.
            account != null && account.accountId != deletionUnknownFor -> deletionUnknownFor = null
            // The preview or a check answered with the account there: it was not deleted.
            account != null && deletion != null && deletion.plan != null -> deletionUnknownFor = null
        }
    }

    /**
     * The deletion's outcome is still unknown and the vault is no longer open: a lock, or the end of the session, which
     * after an unknown outcome cannot be told from the deletion's own. The lock screen and the first screen say andvari
     * cannot tell yet; never "deleted".
     */
    fun deletionCannotTell(s: AppSnapshot = api.snapshot): Boolean = deletionUnknownFor != null && s.phase != AppPhase.UNLOCKED

    // ---- the name this account goes by in its links ----

    private val nameAskFlow = MutableStateFlow<NameAsk?>(null)

    /**
     * The open question for the name, if any. Its [NameAsk.typed] is the person's own text, held here only, for the
     * field: it goes with the ask, at the lock and on every way out, and no line is ever made of it.
     */
    val nameAsk: StateFlow<NameAsk?> get() = nameAskFlow

    /** What the screen does once the act that waited for the name ran; dropped with the ask. */
    private var nameAskAfter: ((IntentResult) -> Unit)? = null

    /**
     * Whether the open question for the name was opened by Try again of the section of prompts above the vault's
     * pages: the act that waited then goes on by that road ([startLinkAct]). Set with every question.
     */
    private var nameAskForSection = false

    private fun askName(act: LinkAct, after: (IntentResult) -> Unit, s: AppSnapshot, section: Boolean = false) {
        openAsk(AskKind.NAME, s)
        nameAskFlow.value = NameAsk(act, null)
        nameAskAfter = after
        nameAskForSection = section
        // Asked by an act of the Links page drawn now: the question holds that page and goes with it.
        val links = linksAsk?.takeIf { it.remake != null && linksAsking() && IphoneLinksRows.shows(placeOf(s), s) }
        linksNameWait = links
        linksNameWaitAccount = if (links == null) null else s.account?.accountId
    }

    /**
     * Do [act]. The engine keeps no name for an account made on another device, and the server serves none, so when
     * [io.silencelen.andvari.core.app.LinksApi.ownName] is null, or the call answers `NAME_NEEDED` (nothing was made or
     * sent), the person is asked for it first ([nameAsk]); the model never fills one in. [after] sees the act's result.
     */
    fun linkAct(act: LinkAct, after: (IntentResult) -> Unit = {}) {
        startLinkAct(act, after)
    }

    /**
     * [linkAct], answering the job of the act it launched; null where it launched none (the name asked first, a fault).
     * [section]: Try again of the section of prompts above the vault's pages, taken only while [connectionRetryAlone]
     * reads and posted by [connectionRetryRun]; the question for the name it opens keeps that road for the answer.
     */
    private fun startLinkAct(act: LinkAct, after: (IntentResult) -> Unit, section: Boolean = false): Job? {
        val s = snapshotOrNull() ?: return null
        val shown = if (section) (connectionRetryAlone(act) ?: return null) else null
        val name = try {
            api.links.ownName()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return null
        }
        if (name == null) {
            contained { askName(act, after, s, section) }
            return null
        }
        val intent: suspend AppApi.() -> IntentResult = when (act.kind) {
            LinkActKind.MAKE_CONNECT_LINK -> { { links.createConnectLink(act.shares, act.minutes) } }
            LinkActKind.MAKE_INVITATION -> { { links.createInvitation(act.minutes) } }
            LinkActKind.CONNECT -> {
                val opened = act.opened ?: return null
                { links.connect(opened) }
            }
            LinkActKind.RETRY_CONNECTION -> {
                val prompt = act.prompt ?: return null
                { links.retryConnection(prompt) }
            }
        }
        if (shown != null) return connectionRetryRun(act, shown, intent, after)
        // NAME_NEEDED is said by the question itself, not as a refusal under the screen's top.
        return runSaying(intent, { r -> if (nameNeeded(r)) null else wordsFor(r) }) { r ->
            if (nameNeeded(r)) {
                val now = api.snapshot
                current(act, now)?.let { askName(it, after, now) }
            } else {
                after(r)
            }
        }
    }

    private fun nameNeeded(r: IntentResult): Boolean = r == LinkCreateResult.NAME_NEEDED || r == ConnectResult.NAME_NEEDED

    /**
     * The person's answer to the question for the name: kept exactly as typed
     * ([io.silencelen.andvari.core.app.LinksApi.setOwnName]), then the act that waited goes on. A name the engine refuses
     * keeps the question open with its key and the typed text for the field; nothing was kept. An answer to a question
     * whose subject is gone does nothing.
     */
    fun giveOwnName(name: String) {
        val ask = nameAskFlow.value ?: return
        val after = nameAskAfter ?: {}
        val section = nameAskForSection
        val links = linksNameWait
        if (!askHolds(AskKind.NAME) || snapshotOrNull()?.let { current(ask.act, it) } == null ||
            (links != null && !linksWaitHolds(links, snapshotOrNull()))
        ) {
            closeAsks()
            return
        }
        val asked = api.snapshot
        val place = placeOf(asked)
        val journey = journeyOf(asked)
        val r = try {
            api.links.setOwnName(name)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            fault(null)
            return
        }
        when {
            r == OwnNameResult.DONE -> {
                val linksHold = links != null && linksWaitHolds(links, snapshotOrNull())
                closeAsks()
                if (links != null) {
                    // The page that asked went while the name was kept: the name stays kept, and nothing is made.
                    if (linksHold) linksActAfterName(links, after)
                } else {
                    val act = current(ask.act, api.snapshot)
                    if (act != null) linkActAfterName(act, after, section)
                }
            }
            r == OwnNameResult.NOT_A_NAME -> nameAskFlow.value = NameAsk(ask.act, CopyKey.LINK_NAME_NOT_A_NAME, name)
            else -> {
                closeAsks()
                if (overtakenByLock(place, r)) lockOvertook() else note(place, r, wordsFor(r), journey = journey)
            }
        }
    }

    /**
     * The act of the Links page that waited for the name, once the name is kept: read again from what the page shows and
     * run under the page's own mark ([linksLinkAct]), only while the page that asked is still drawn and free of other asks.
     */
    private fun linksActAfterName(links: LinksAsk, after: (IntentResult) -> Unit) {
        val remake = links.remake ?: return
        if (linksAsking() || sharingAsking() || links.content !== listedContent()) return
        linksLinkAct(remake, links.allowed, after)
    }

    /** Close the question for the name: nothing is kept, and the act that waited is not done. */
    fun dropNameAsk() {
        if (askKind == AskKind.NAME) closeAsks()
        nameAskFlow.value = null
        nameAskAfter = null
        linksNameWait = null
        linksNameWaitAccount = null
    }

    /** The question for the name goes with the open vault, and with the opened link or the prompt its act was for. */
    private fun followNameAsk(s: AppSnapshot) {
        val ask = nameAskFlow.value ?: return
        if (current(ask.act, s) == null) closeAsks()
    }

    /**
     * [act] as it stands in [s]: null once the vault is closed, the opened link was put away, or no connection is owed
     * to that person any more. The prompt for an owed connection is republished when its reason changes, so it is found
     * again by the person it is for.
     */
    private fun current(act: LinkAct, s: AppSnapshot): LinkAct? {
        val account = s.account?.takeIf { s.phase == AppPhase.UNLOCKED } ?: return null
        return when (act.kind) {
            LinkActKind.CONNECT -> act.takeIf { account.opened === act.opened }
            LinkActKind.RETRY_CONNECTION -> account.prompts.filterIsInstance<AccountPrompt.ConnectionNotMade>()
                .firstOrNull { it.canRetry && it.from == act.prompt?.from }?.let { if (it === act.prompt) act else LinkAct.retryConnection(it) }
            else -> act
        }
    }

    // ---- the ask before a secret is shown or copied ----

    /** The ask's calls where the engine has them; null where it does not, and then nothing of the ask is drawn anywhere. */
    val askAgain: AskAgainApi? get() = api as? AskAgainApi

    /**
     * The ask stands over the page on show, as [IphoneAskAgainRows.panel] draws it: the engine asks and its snapshot holds
     * an asking that is not a fill's. No page drawn in a sheet (Settings, an item's editor, a new item's editor) opens
     * over it: the ask is answered or withdrawn first, so that it never stands under a sheet.
     */
    private fun askStands(): Boolean {
        if (askAgain == null) return false
        val ask = snapshotOrNull()?.ask as? AskState.Asking ?: return false
        return ask.use != io.silencelen.andvari.core.app.SecretUse.FILL
    }

    /** The count of wrong answers the ask on show had when the last answer was given to it; null before any answer. */
    private var askTriesAtAnswer: Int? = null

    /**
     * The phone's wall clock in unix milliseconds, handed in by the app, on which the seconds of the ask's wait are counted
     * ([AskState.Asking.waitUntilMs] is given on it); the model reads no clock of the system itself. Only for showing:
     * the engine enforces the wait on its own clock. Null until the app hands it in: a wait then counts as standing, so
     * Confirm stays off, and the sheet says the wrong-answer line in place of the seconds it cannot count.
     */
    var askWallClock: (() -> Long)? = null

    /**
     * The master password typed into the ask: it becomes characters at this call, the engine is asked with them, and they
     * are filled with zeros as soon as that call returns, whatever it answered, so no text of it stays in this model. An
     * ask by Face ID is answered by the master password here, as on the Android app: the phone's own key for that answer
     * is not built yet.
     */
    fun answerAsk(typed: String) {
        val chars = typed.toCharArray()
        try {
            val gate = askAgain ?: return
            val ask = api.snapshot.ask as? AskState.Asking ?: return
            askTriesAtAnswer = ask.wrongTries
            if (ask.method == AskMethod.BIOMETRIC) gate.useMasterPasswordForAsk()
            gate.answerAskWithPassword(chars)
        } finally {
            chars.fill(Char(0))
        }
    }

    /** Cancel on the ask: it goes, nothing is opened, and nothing is said. */
    fun cancelAsk() {
        askTriesAtAnswer = null
        askAgain?.cancelAsk()
    }

    /** The Settings switch: turning it off is asked first by the shared code; turning it on takes effect at once. */
    fun setAskAgain(on: Boolean) {
        askAgain?.setAskAgain(on)
    }

    /** Whether the ask on show in [s] follows a wrong answer to it: its wrong-answer line stands then. */
    fun askWrongShown(s: AppSnapshot): Boolean {
        val ask = s.ask as? AskState.Asking ?: return false
        val at = askTriesAtAnswer ?: return false
        return ask.wrongTries > at
    }

    // ---- app links ----

    private var pendingLink: String? = null

    /** The link kept for later, if any: the one the person tapped, never a line. */
    val heldLink: String? get() = pendingLink

    /** Whether [url] is this app's one app link: `https://<join host>/l`, with its fragment ([AppLinkRule]). */
    fun isAppLink(url: String): Boolean = AppLinkRule.isAppLink(url, joinBase)

    /**
     * A link the system handed to the app. Anything but the `/l` app link is dropped unopened. The link is opened at
     * once when a person can see what it opens, else kept and opened from [onSnapshot].
     */
    fun openLink(url: String) {
        if (closed || !isAppLink(url)) return
        pendingLink = url
        contained { tryPendingLink(api.snapshot) }
    }

    /** Call on every snapshot: a kept link is opened once the app can show it. */
    fun onSnapshot(shown: AppSnapshot) {
        // The model ended: a drawn snapshot hands, opens and follows nothing.
        if (closed) return
        // A lock that fell due is made before anything of this snapshot is handed; the rest follows the snapshot after it.
        var s = shown
        kitContained { if (lockIfDue(shown)) s = api.snapshot }
        // So is a vault that came open in the background: nothing of it is handed or drawn.
        kitContained { if (lockIfOpenedInBackground(s)) s = api.snapshot }
        // The cover stays for as long as a kit is on show, until the person uncovers it.
        if (!kitOnShow(s)) {
            kitCoverFlow.value = false
            kitCoverByFaultFlow.value = false
        }
        kitContained { followKitOnShow(s) }
        followKitRefusal(s)
        letGoWaitingChangeSaid(s)
        followSaid(s)
        kitHold.follow(if (kitCoverFlow.value) null else kitUnderClock(s))
        if ((s.entry as? EntryScreen.SignIn)?.codeNeeded != true) codeSpentFlow.value = false
        contained { followAsks(s) }
        contained { followSettingsCovered(s) }
        followCompareEnded(s)
        followPromptsStanding(s)
        putOffRound(s)
        contained { followSwitchOnShow(s) }
        contained { followEarlierOnShow(s) }
        contained { followCheckAccountOnShow(s) }
        contained { followSaveElsewhereAsk() }
        contained { removeFromThisDeviceAsked() }
        contained { leaveVaultAsked() }
        contained { roleChangeAsked() }
        contained { memberRemoveAsked() }
        contained { renameOpen() }
        contained { letGoDeletedVaultsOffPage() }
        contained { moveNumber() }
        contained { ownershipOfferAsked() }
        contained { followContactsUnderMembers() }
        contained { followPeopleAway() }
        contained { closePeopleUnderLinks() }
        contained { followLinksOnShow(s) }
        contained { followKeptMembers() }
        followDeletion(s)
        // Each step reaches the shared code; a fault in one is contained and the others still run.
        contained { refreshContent(s) }
        contained { followHeldVaults() }
        contained { followWaitingUndoAsk() }
        contained { refreshUnreadable(s) }
        contained { tryPendingLink(s) }
        // A lock screen that offers quick unlock drawn in front: asked once without a press.
        contained { quickUnlockByItself(s) }
        // An ask that is gone takes its wrong-answer line with it; the next ask starts without one.
        if (s.ask == null) askTriesAtAnswer = null
    }

    private var linkRunning = false

    private fun tryPendingLink(s: AppSnapshot) {
        val url = pendingLink ?: return
        if (linkRunning || s.busy || !canShowLink(s)) return
        linkRunning = true
        val place = placeOf(s)
        val journey = journeyOf(s)
        // A lock overtaking the opening keeps the link for the next chance, as STALE does.
        // A fault in the opening keeps the link, as a lock does, and leaves later links openable.
        scope.launchOvertakable(onLock = { linkRunning = false }, onFault = { linkRunning = false; fault(null) }) {
            val r = api.openAppLink(url)
            linkRunning = false
            // STALE: the app could not take it after all (a kit came up meanwhile); keep it for the next chance.
            if (r != InviteResult.STALE) {
                // Only the link answered goes: one tapped while it was opening is kept for the next chance.
                if (pendingLink == url) pendingLink = null
                // The already-signed-in refusal is said by the account screen in the engine's words (inviteNotUsed).
                if (r == InviteResult.NOT_USABLE_SIGNED_IN && api.snapshot.account?.inviteNotUsed != null) {
                    note(place, r, null)
                } else {
                    note(place, r, journey = journey)
                }
            }
        }
    }

    /** A link is acted on only when a person can see what it opens, and never over a screen that cannot be left. */
    private fun canShowLink(s: AppSnapshot): Boolean = when (s.phase) {
        AppPhase.UNLOCKED -> true
        AppPhase.ENTRY -> when (s.entry) {
            is EntryScreen.Kit, is EntryScreen.ServerSetup,
            is EntryScreen.LinkDeviceWaiting, is EntryScreen.LinkDeviceCode, is EntryScreen.LinkDevicePassword,
            null -> false
            else -> true
        }
        AppPhase.STARTING, AppPhase.LOCKED -> false
    }

    // ---- a session the server ended ----

    /** The open vault is the copy of a session the server ended, opened read-only: the account's own mark. */
    fun openedSignedOutByServer(s: AppSnapshot = api.snapshot): Boolean = signedOutCopy(s)

    /**
     * The model's own subscription to the engine's snapshots, whatever the app's state: where the person's own end
     * stands ([followPersonEnd]) and when a kit came on show are recorded here, as the engine publishes them. A kit that
     * comes on show while the app is away is locked at once, the ordinary one included (the lock wipes it and its keys;
     * the engine's notice or the next unlock then says what happened), and covered in case the lock leaves it in place.
     * Whatever the model holds of a kit no longer on show is wiped.
     */
    private fun followSnapshots(published: AppSnapshot) {
        // A vault that came open in the background is locked before anything of it is followed or handed.
        val s = if (lockIfOpenedInBackground(published)) api.snapshot else published
        followOpening(s)
        // An ask whose subject the engine just ended closes as the engine publishes it, not at the next drawing.
        contained { followAsks(s, refresh = false) }
        // A content whose opening the engine just ended is retired as the engine publishes it, not at the next drawing.
        contained { refreshContent(s) }
        // So is the question in front of the vault's list, once quick unlock is no longer off.
        quickFrontEndsUnlessOff(s)
        val onShow = kitOnShow(s)
        val arrived = onShow && !kitWasOnShow
        kitWasOnShow = onShow
        followKitOnShow(s)
        followPersonEnd(s)
        // A device link's number is given at its first screen the engine publishes, and goes when no link stands.
        deviceLinkNumber(s.account?.deviceLink)
        kitHold.follow(kitUnderClock(s))
        if (arrived && away) {
            cover()
            kitsLockedAway++
            lockNow()
        }
        refreshKeepScreenOn()
    }

    companion object {
        /** The default auto-lock window, used while no account's policy is open. */
        const val DEFAULT_AUTO_LOCK_MS: Long = 5L * 60 * 1000

        /** The default clipboard window, used while no account's policy is open. */
        const val DEFAULT_CLIPBOARD_CLEAR_S: Int = 30

        /** The most members a move's main way on ticks or clears at one tap. */
        private const val MOVE_TICK_BOUND = 256

        /** How long an item's page says that a copy was made, as Android's page says it: 3.5 seconds. */
        internal const val COPIED_LINE_MS: Long = 3_500L


        /** The idle limit on a verified recovery left on its new-password screen: 300 seconds. */
        const val RECOVERY_IDLE_MS: Long = 300L * 1000

        /**
         * How long the sign-out's second step stays held after it comes on show: longer than any double tap, shorter
         * than reading the question, so the second touch of a double tap never confirms the step that loses changes.
         */
        internal const val SIGN_OUT_SECOND_YES_HOLD_MS: Long = 1000
    }

    // Last in the class, so that everything it reaches is initialised: the subscription runs at once on an immediate
    // dispatcher, with the snapshot on show now.
    init {
        following = scope.launch {
            try {
                api.snapshots.collect { s -> kitContained { followSnapshots(s) } }
            } catch (t: Throwable) {
                if (!Contained.isFault(t)) throw t
                fault(null)
            }
        }
    }
}

/** The open vault is a copy the server signed out ([io.silencelen.andvari.core.app.AccountSnapshot.signedOutByServer]). */
fun signedOutCopy(s: AppSnapshot): Boolean = s.phase == AppPhase.UNLOCKED && s.account?.signedOutByServer == true
