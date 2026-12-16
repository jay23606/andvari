package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.AttachmentLimitsView
import io.silencelen.andvari.core.app.AttachmentView
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.RoleInVault.OWNER as TOP_ROLE
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ContentState

/**
 * THE SEAM OF THE TESTS OF ENTRY MENUS: the only test file of this set that whoever makes the change may edit, and only
 * to align a name (a function, a parameter, a class, a field, a key, a road to a page) with the code the change adds.
 * The tests were written ahead of the change, from a written review; no assertion, fixture value or test step outside
 * this file changes without that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on a press, a page or a role, no filter): the rule is the product's. An entry that
 * cannot keep its meaning with the real code is a question for the written review, not an edit.
 *
 * What the tests hold, in short: an entry of the Sharing page's members, of the devices, of the people, of an editor's
 * files and of the Trash carries its own presses as a menu. Swift opens that menu as a dialog when the entry is tapped
 * and as a context menu on a long press; both draw the same presses and call the same taps. A press acts on the entry it
 * was drawn for, by the entry's id, and only while the newest list of its screen offers that press for that entry. Each
 * press keeps today's level of asking. A press that asks today (Remove a member, the press that hands a vault over,
 * Change role, Delete forever) still asks, in an alert that names the entry, with today's words, and only the alert's
 * yes acts. A losing press that asks nothing today (Remove from the list, Remove this person, Remove a file in an
 * editor, Sign this device out with its master password) gets no new question: the dialog is its second step, so the
 * dialog's title names the entry, the press is marked destructive, and the press acts at once, on that entry only.
 * A menu offers exactly the presses the entry's rows offer today, under the same conditions. A lock ends the menu and
 * the alert, and nothing kept from before it acts.
 */
internal object EntryMenusSeam {

    // ---- an entry's menu ----

    /**
     * One press of an entry's menu as the tests read it: its words ([label]); whether it is marked [destructive] (Swift
     * draws it with the destructive role in the dialog and in the context menu); whether it is drawn [enabled]; the
     * inputs whose typed text it hands on ([sends], [mayBeEmpty], as [IphoneRow.Press] says them); and its [tap], the one
     * Swift calls from the dialog and from the context menu alike.
     */
    class MenuPress(
        val label: IphoneText,
        val destructive: Boolean,
        val enabled: Boolean,
        val sends: List<String>,
        val mayBeEmpty: List<String>,
        val tap: IphoneTap,
    ) {
        override fun toString(): String = label.shown()
    }

    /**
     * PLACEHOLDER. MEANING: the presses of [entry]'s menu, in the order Swift draws them in the dialog and in the context
     * menu; empty for an entry with no menu. Each is read from the product's own press, field by field, with no press
     * left out and none added.
     *
     * TODAY: empty: an entry has no menu ([IphoneEntry] holds an id, a title, a detail and one tap). MUST BECOME: the
     * product's menu of the entry, each press mapped one to one, for example
     * `entry.menu.orEmpty().map { MenuPress(it.label, it.style == IphonePressStyle.DANGER, it.enabled, it.sends, it.mayBeEmpty, it.tap) }`.
     */
    @Suppress("UNUSED_PARAMETER")
    fun menu(entry: IphoneEntry): List<MenuPress> = entry.menu.map { MenuPress(it.label, it.style == IphonePressStyle.DANGER, it.enabled, it.sends, it.mayBeEmpty, it.tap) }

    /**
     * PLACEHOLDER. MEANING: the words Swift draws, always shown, as the title of [entry]'s dialog and of its context
     * menu; null for an entry with no menu.
     *
     * TODAY: null: an entry has no menu, so no dialog. MUST BECOME: the product's title of the entry's dialog, read as
     * it is handed to Swift, for example `entry.menuTitle`, or `entry.title` where the product states that Swift titles
     * the dialog with the entry's own title.
     */
    @Suppress("UNUSED_PARAMETER")
    fun dialogTitle(entry: IphoneEntry): IphoneText? = entry.menuTitle

    /**
     * One press asked of [entryWithMenu]: its [id] among the presses of its entry, its words ([label]), whether it is
     * [destructive], whether it is [enabled], and its [action], which ends its run as any press's action does.
     */
    class MenuSpec(
        val id: String,
        val label: IphoneText,
        val destructive: Boolean,
        val enabled: Boolean,
        val action: (IphoneRun) -> Unit,
    )

    /**
     * PLACEHOLDER. MEANING: an entry of the [IphoneRow.Many] of id [row], of id [id] and title [title], built over [form]
     * by the product's own builder of an entry with a menu (inside a list's build; built outside one, as any tap, its
     * presses are never offered): one press per spec of [presses], in their order, each with its words, its mark, drawn
     * enabled only where its spec is, and running its spec's action when its tap acts. The entry's own tap (on which
     * Swift opens the dialog) runs none of those actions.
     *
     * TODAY: [IphoneForm.entry] with no menu: [presses] are dropped. MUST BECOME: the product's builder, every spec passed
     * whole.
     */
    @Suppress("UNUSED_PARAMETER")
    fun entryWithMenu(form: IphoneForm, row: String, id: String, title: IphoneText, presses: List<MenuSpec>): IphoneEntry =
        form.menuEntry(row, id, title, null, menu = presses.map { p -> form.menuPress(row, id, p.id, p.label, p.destructive, p.enabled, emptyList()) { _, run -> p.action(run) } })

    /**
     * MEANING: [ask] is drawn as the system's alert over the page: not in place among the rows, and not as a sheet.
     *
     * TODAY: [IphoneRow.Ask.over] without [IphoneRow.Ask.sheet]. MUST BECOME: unchanged, or the flag the change adds for
     * an alert.
     */
    fun isAlert(ask: IphoneRow.Ask): Boolean = ask.over && !ask.sheet

    /**
     * THE CHOICE, made explicit: the menu of a file in an editor offers no Open. Changes only by a written review.
     *
     * Why: today a file in an editor has one press, Remove. An Open would be a new press, and a new road by which a
     * file's content leaves the app for the phone, from a page that today hands nothing out; the rule of these tests is
     * that a menu offers nothing the rows do not offer today. Should a written review add it, this turns true and
     * [EDITOR_FILE_OPEN_WORDS] names its words.
     */
    const val EDITOR_FILE_OPEN: Boolean = false

    /** The words of Open on a file in an editor, where [EDITOR_FILE_OPEN] is true; none otherwise. */
    val EDITOR_FILE_OPEN_WORDS: String? = null

    // ---- the roads to the pages ----

    /**
     * MEANING: the Sharing page opens over the open vault. TODAY: [IphoneActions.openSharing]. MUST BECOME: unchanged,
     * or the road the change gives the page.
     */
    fun openSharing(actions: IphoneActions) {
        actions.openSharing()
    }

    /**
     * MEANING: the page of the account's people opens; [seen] hands the model the snapshot after each step. TODAY: the
     * Sharing page, then its press People ([IphoneActions.openPeople]). MUST BECOME: unchanged, or the road the change
     * gives the page.
     */
    fun openPeople(actions: IphoneActions, seen: () -> Unit) {
        actions.openSharing()
        seen()
        actions.openPeople {}
        seen()
    }

    /**
     * MEANING: the Settings page stands with the card of the account's devices open. TODAY: [IphoneActions.openSettings],
     * then [IphoneActions.openDevices]. MUST BECOME: unchanged, or the road the change gives the page.
     */
    fun openDevices(actions: IphoneActions, seen: () -> Unit) {
        actions.openSettings()
        seen()
        actions.openDevices {}
        seen()
    }

    /** MEANING: the Trash opens. TODAY: [IphoneActions.openTrash]. MUST BECOME: unchanged, or the road the change gives it. */
    fun openTrash(actions: IphoneActions, seen: () -> Unit) {
        actions.openTrash {}
        seen()
    }

    /**
     * MEANING: the editor of the item [itemId] stands, its files drawn. TODAY: the item's page, then its editor
     * ([IphoneActions.openItem], [IphoneActions.openItemEditor]). MUST BECOME: unchanged, or the road the change gives it.
     */
    fun openEditor(actions: IphoneActions, itemId: String, seen: () -> Unit) {
        actions.openItem(itemId)
        seen()
        actions.openItemEditor(itemId)
        seen()
    }

    // ---- fixtures: today's constructors, so that a field a change adds is aligned here once ----

    /**
     * MEANING: a member of the shared vault [vaultId]: the person [label] as a contact (this account where [label] is
     * null), their [role], and whether the operator deleted their account. TODAY and MUST BECOME: the constructor as it
     * stands, a field the change adds taking the value that changes nothing.
     */
    fun member(vaultId: String, userId: String, label: String?, role: RoleInVault, deletedByOperator: Boolean): MemberRow =
        MemberRow(vaultId, userId, if (label == null) PersonName.You() else PersonName.Contact(label), role, deletedByOperator)

    /** MEANING: the members of [vault] as the engine lists them, managed by this account where [canManage]. As [member]. */
    fun members(vault: SharedVaultRow, who: List<MemberRow>, canManage: Boolean): MembersScreen = MembersScreen(vault, who, false, canManage)

    /**
     * MEANING: a shared vault [vaultId] called [name], whose top role this account holds, read and checked, writable,
     * with nothing waiting and nothing offered. As [member]. The fifth value names nobody above this account.
     */
    fun sharedVault(vaultId: String, name: String): SharedVaultRow = SharedVaultRow(
        vaultId,
        name,
        TOP_ROLE,
        VaultLogState.VERIFIED,
        null,
        sharedBy = null,
        senderToConfirm = null,
        historyHint = false,
        ownerOutOfSpace = false,
        purgeAtMs = 0L,
        heldUntilMs = 0L,
        removedByOwner = false,
        offer = null,
        changeWaiting = false,
        writable = true,
        canSaveElsewhere = true,
        canRemoveFromDevice = true,
        deleted = false,
    )

    /** MEANING: [a] with the shared vaults [vaults] and the members screen [members] in place of its own. As [member]. */
    fun withMembers(a: AccountSnapshot, vaults: List<SharedVaultRow>, members: MembersScreen?): AccountSnapshot = AccountSnapshot(
        email = a.email,
        accountId = a.accountId,
        operatorAccount = a.operatorAccount,
        serverStopped = a.serverStopped,
        prompts = a.prompts,
        vaults = vaults,
        contacts = a.contacts,
        comparing = a.comparing,
        links = a.links,
        opened = a.opened,
        members = members,
        shareWarning = a.shareWarning,
        moving = a.moving,
        devices = a.devices,
        deviceLink = a.deviceLink,
        recovery = a.recovery,
        kit = a.kit,
        deletion = a.deletion,
        quickUnlock = a.quickUnlock,
        policy = a.policy,
        twoStep = a.twoStep,
        kitAfterMove = a.kitAfterMove,
        contentRevision = a.contentRevision,
        signedOutByServer = a.signedOutByServer,
        sessionNotConfirmed = a.sessionNotConfirmed,
        endLine = a.endLine,
        inviteNotUsed = a.inviteNotUsed,
        liveUpdates = a.liveUpdates,
        unfinishedMoves = a.unfinishedMoves,
        movesStoredOutside = a.movesStoredOutside,
        signInNotice = a.signInNotice,
        kitDueAtOpening = a.kitDueAtOpening,
        moveNotes = a.moveNotes,
        waitingNotices = a.waitingNotices,
        restoredStop = a.restoredStop,
    )

    /** MEANING: [s] with [account] in place of its own, and busy where [busy] or [s] is. As [member]. */
    fun snapshotWith(s: AppSnapshot, account: AccountSnapshot?, busy: Boolean): AppSnapshot =
        AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)

    /** MEANING: a deleted login of id [itemId] called [name], which may be restored or deleted forever as said. As [member]. */
    fun trashItem(itemId: String, name: String, canRestore: Boolean, canPurge: Boolean): TrashItemView = TrashItemView(
        itemId = itemId,
        name = name,
        type = "login",
        detail = null,
        vault = null,
        deletedAtMs = 1_000L,
        canRestore = canRestore,
        canPurge = canPurge,
        notReadYet = false,
    )

    /**
     * MEANING: [s] with [trash] and [draft] in place of its own, busy where [busy] or [s] is, and closed for changes
     * where [stopped] or [s] is. As [member].
     */
    fun stateWith(s: ContentState, trash: List<TrashItemView>?, draft: AttachmentDraftView?, busy: Boolean, stopped: Boolean): ContentState = ContentState(
        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
        queued = s.queued, serverStopped = s.serverStopped || stopped, syncing = s.syncing, busy = s.busy || busy, error = s.error,
        notice = s.notice, trash = trash, history = s.history, attachmentDraft = draft, upload = s.upload, held = s.held,
        copying = s.copying, csvImport = s.csvImport, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves,
        appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults, space = s.space, storage = s.storage,
        noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken, removingLine = s.removingLine,
    )

    /** MEANING: an editor's draft that keeps the files [files] (each its id and its name, ten bytes each). As [member]. */
    fun draft(files: List<Pair<String, String>>): AttachmentDraftView = AttachmentDraftView(
        files.map { AttachmentView(it.first, it.second, 10L) },
        emptyList(),
        10L * files.size,
        AttachmentLimitsView(1024L * 1024L, 4L * 1024L * 1024L),
    )
}
