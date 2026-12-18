package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.MoveNote
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.ServerPolicy
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.AccountStorage
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ContentVault
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.SpaceVerdict
import io.silencelen.andvari.core.app.content.StorageMeter
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.trust.LinkUrl

/**
 * The rows of the open vault ([AppPhase.UNLOCKED], none of the account's own screens open), in the phone's order: the
 * large title ([TITLE]), what needs the person wherever they are ([above]), the account's lines above the items
 * ([accountLines]), the content's own notice ([contentNoticeRows]), what the content's state says ([stateLines]), the
 * search, the items as the engine's state gives them, cut and ordered as the sort and the filters hold ([listView]) (or,
 * where none stands, the empty diamond over one line: that the vault holds nothing yet, or that nothing matches the
 * search or the filter), and the bar: Sort and filter ([sortFilterMenu]), Settings, the lock, and New while something
 * can be saved ([canAdd], [newMenu]). While the model holds an item on show ([IphoneTrustModel.itemOnShow]) and the content still has
 * it, that item's own page ([IphoneItemRows]) stands in place of the search and the items, under the same key; while a
 * new item's editor stands ([IphoneTrustModel.addingItem]), that editor ([IphoneItemNewRows]) stands there in the same
 * way; else, while the content holds its Trash open ([ContentState.trash]), the Trash's page ([trashRows]); else, while the
 * model holds the Password health page of this content ([IphoneTrustModel.healthOnShow]) and the content its health view
 * ([ContentState.health]), that page ([IphoneHealthRows]); else, while the model holds the import's first page of this
 * content ([IphoneTrustModel.importSourceOnShow]), that page ([IphoneImportRows.sourceRows]); else, while the model holds
 * the Sharing page of this content ([IphoneTrustModel.sharingOnShow]), that page ([IphoneSharingRows]); else, while the
 * model holds the Settings page of this content ([IphoneTrustModel.settingsOnShow]), that page ([settingsRows]). A page
 * drawn before Settings while Settings stands is drawn inside Settings' sheet ([sheetOf]): Settings' first section opens
 * Sharing, Password health, the Trash and the import's first page there. Each of those pages, the import's and the export's too, stands under the same rows
 * the list has above its search ([above], [openVaultLines]). Only what the engine's summary of an item gives is drawn ([ItemSummary]), never a secret, and
 * only while the vault is open: the content the model hands goes at a lock, a sign-out or a session's end, and so does
 * everything this list drew of it. The list's key carries the number of the vault's opening ([keyMark]), so that a search
 * typed, or a press kept, in one opening is never read or acted on in the next.
 */
internal object IphoneVaultRows {
    const val SEARCH = "vault.search"
    const val ITEMS = "vault.items"
    const val EMPTY = "vault.empty"
    const val LOCK = "vault.lock"

    /** The system symbol that stands for the list's Settings in its top bar ([IphoneRow.Press.symbol]). */
    const val SYMBOL_SETTINGS = "gearshape"

    /** The system symbol that stands for the list's Lock in its top bar ([IphoneRow.Press.symbol]). */
    const val SYMBOL_LOCK = "lock"

    /** The system symbol that stands for the list's Sync now in its top bar ([IphoneRow.Press.symbol]). */
    const val SYMBOL_SYNC_NOW = "arrow.triangle.2.circlepath"

    /** The quick-unlock question in front of the list ([quickFrontRows]), next after the list's title, and the ids of its parts. */
    const val QUICK_FRONT = "vault.quickFront"
    const val QUICK_FRONT_LATER = "$QUICK_FRONT.later"
    const val QUICK_FRONT_YES = "$QUICK_FRONT.yes"
    const val QUICK_FRONT_NO = "$QUICK_FRONT.no"

    /** What the question's Turn on answered, said in the question's place once it went ([quickFrontRows]). */
    const val QUICK_FRONT_SAID = "$QUICK_FRONT.said"

    /** The id the list's quiet line of what it did not draw had; the list now draws everything Android's does, and no row takes it. */
    const val MORE = "vault.more.notDrawn"
    const val CARD = "vault.card"

    /** The line while live updates are not connected ([accountLines]). */
    const val LIVE_UPDATES = "vault.liveUpdates"

    /** The first part of the lines of vaults read only here ([accountLines]), a dot and the line's place among them. */
    const val READ_ONLY = "vault.readOnly"

    /** The first part of every row of the content's own notice ([contentNoticeRows]), a dot and the notice's token. */
    const val CONTENT_NOTICE = "vault.contentNotice"

    /** What stands for the notice's token where the content hands none (it hands one with every notice). */
    const val NO_NOTICE_MARK = -1L

    /**
     * The line of the bad-password offer's next step on its login's page ([offerStepRows]); its Close is this, ".close",
     * a dot and the login's id.
     */
    const val OFFER_STEP = "vault.item.offerStep"

    /** The announce key of the offer's next step: a status line, said once as it appears. */
    const val OFFER_STEP_ANNOUNCED = "offerStep"

    /**
     * The line of the bad-password offer's next step said where the login's page that asked for it was gone before its
     * save answered ([offerSavedRows]); its Close is this, ".close", a dot and the login's id.
     */
    const val OFFER_SAVED = "vault.offerSaved"

    /** The first part of that line's announce key, then a dot and the step's own number: a status line, said once as it appears. */
    const val OFFER_SAVED_ANNOUNCED = "offerSaved"

    /**
     * "Forget this server" on the card of a stopped or damaged server, and of a server moved to an address this device
     * already holds, every id of it under this one.
     */
    const val CARD_FORGET = "vault.card.forget"

    /** "Forget the server at the new address" on the card of a server moved to an address this device already holds. */
    const val CARD_FORGET_OTHER = "vault.card.forgetOther"

    /** The press that follows a move on the card of a moved server, its id this one, a dot and the move's mark ([moveMark]). */
    const val CARD_FOLLOW = "vault.card.follow"

    /** The line of a followed move whose data on this device has not reached the new address yet, in place of the card. */
    const val CARD_MOVE_LINE = "vault.card.move.line"

    /** The press under [CARD_MOVE_LINE] that tries the move again ([IphoneActions.finishMove]). */
    const val CARD_MOVE_FINISH = "vault.card.move.finish"
    const val STOPPED = "vault.stopped"
    const val RESTORED = "vault.restored"
    const val LINK_NOT_USED = "vault.linkNotUsed"
    const val LINK_NOT_USED_DISMISS = "vault.linkNotUsed.dismiss"
    /**
     * The id the quiet line for the kinds above the pages not drawn yet had. Every kind is drawn now, so no row carries
     * it; it stays named so that the cases hold that none does.
     */
    const val ABOVE_MORE = "vault.above.notDrawn"

    /** The card of a recovery kit due after a server's move ([kitAfterMoveRows]), every id of it under this one. */
    const val KIT_AFTER_MOVE = "vault.above.kitAfterMove"

    /** The offers to finish an unfinished move ([unfinishedMoveRows]), each under this one, a dot and its number. */
    const val UNFINISHED_MOVE = "vault.above.unfinishedMove"

    /** The prompt to finish a server's setup, its one line under this one, a dot and its place among such prompts. */
    const val FINISH_SETUP_PROMPT = "vault.above.prompts.finishSetup"
    const val MOVE_STORED = "vault.above.moveStored"
    const val MOVE_NOTE = "vault.above.moveNote"
    const val WAITING = "vault.above.waiting"
    const val PROMPTS_TITLE = "vault.above.prompts.title"
    const val KEY_CHANGED = "vault.above.prompts.key"
    const val RECOVERY_PROMPT = "vault.above.prompts.recovery"
    const val RECOVERY_KEY_PROMPT = "vault.above.prompts.recoveryKey"
    const val KEEP_OPERATOR_PROMPT = "vault.above.prompts.keepOperator"
    const val PEOPLE_PROMPT = "vault.above.prompts.people"
    const val PERSON_PROMPT = "vault.above.prompts.newPerson"
    const val CONNECTION_PROMPT = "vault.above.prompts.connection"
    /**
     * The ids the list's Add, its kinds' cancel, its sort, its kind, its kinds' cancel and its vault presses had, before the
     * bar's menus ([NEW], [SORT_FILTER]) took their place. No row takes them; they stay named so that the cases hold that
     * none does.
     */
    const val ADD = "vault.add"
    const val ADD_CANCEL = "vault.add.cancel"
    const val SORT = "vault.sort"
    const val KIND = "vault.kind"
    const val KIND_CANCEL = "vault.kind.cancel"
    const val VAULT_IN = "vault.in"

    const val SYNC = "vault.sync"
    const val ERROR = "vault.error"
    const val ERROR_CLOSE = "vault.error.close"
    const val SPACE = "vault.space"
    const val NOTICE = "vault.notice"

    /** The list's large title, its first row ([IphonePlaceholder.VAULT_TITLE]). */
    const val TITLE = "vault.title"

    /** The bar's New press and its menu ([newMenu]): its items are this id, a dot and a kind of [IphoneItemNewRows.KINDS]. */
    const val NEW = "vault.new"

    /** The system symbols of the bar's New press and of its three items, by kind. */
    const val SYMBOL_NEW = "plus"
    val SYMBOL_NEW_KIND = mapOf("login" to "key", "card" to "creditcard", "note" to "note.text")

    /**
     * The bar's Sort and filter press and its menu ([sortFilterMenu]): its items are this id, a dot, the group
     * ([SORT_FILTER_SORT], [SORT_FILTER_KIND], [SORT_FILTER_VAULT]), a dot and the choice; its gaps this id, ".gap.", the
     * group they lead.
     */
    const val SORT_FILTER = "vault.sortFilter"
    const val SORT_FILTER_SORT = "sort"
    const val SORT_FILTER_KIND = "kind"
    const val SORT_FILTER_VAULT = "vault"

    /** The sort's two choices, by name and by the last change. */
    const val SORT_NAME = "name"
    const val SORT_RECENT = "recent"

    /** The system symbol of the bar's Sort and filter press. */
    const val SYMBOL_SORT_FILTER = "line.3.horizontal.decrease.circle"

    /** Every kind, for the filter by kind. */
    const val KIND_ALL = "all"

    /** The filter's choices, in Android's order: every kind, then one of the three. */
    val KIND_CHOICES = listOf(KIND_ALL, "login", "note", "card")

    const val VAULT_IN_CLOSED_LINE = "vault.in.closedLine"
    const val TRASH = "vault.trash"
    const val TRASH_SAID = "vault.trash.said"
    const val TRASH_BACK = "vault.trash.back"
    const val TRASH_TITLE = "vault.trash.title"
    const val TRASH_EXPLANATION_LINE = "vault.trash.explanation"
    const val TRASH_EMPTY = "vault.trash.empty"
    const val PENDING = "vault.saves.pending"
    const val PENDING_TITLE = "vault.saves.pending.title"
    const val PENDING_SAID = "vault.saves.pending.said"
    const val APPLIED = "vault.saves.applied"
    const val APPLIED_TITLE = "vault.saves.applied.title"
    /** The id of the list's pull to sync and of its run, once the id of the Sync now press it replaced ([syncNowRows]). */
    const val SYNC_NOW = "vault.syncNow"
    const val SYNC_NOW_SAID = "vault.syncNow.said"
    const val HEALTH = "vault.health"
    const val SHARING = "vault.sharing"
    const val SETTINGS = "vault.settings"
    const val SETTINGS_BACK = "vault.settings.back"
    const val SETTINGS_TITLE = "vault.settings.title"
    const val SETTINGS_EMAIL = "vault.settings.email"
    /** The account ID's field row; its value's id is [SETTINGS_ACCOUNT_ID_VALUE], its copy press [SETTINGS_ACCOUNT_ID_COPY]. */
    const val SETTINGS_ACCOUNT_ID = "vault.settings.accountId"
    const val SETTINGS_ACCOUNT_ID_LINE = "vault.settings.accountId.line"
    const val SETTINGS_ACCOUNT_ID_VALUE = "$SETTINGS_ACCOUNT_ID.value"
    const val SETTINGS_ACCOUNT_ID_COPY = "$SETTINGS_ACCOUNT_ID.copy"

    /** The line of a copy of the account ID, directly after its field while the copy's sign stands. */
    const val SETTINGS_ACCOUNT_ID_SAID = "$SETTINGS_ACCOUNT_ID_COPY.said"
    const val SETTINGS_SERVER = "vault.settings.server"
    const val SETTINGS_SERVER_TITLE = "vault.settings.server.title"
    const val SETTINGS_SERVER_KEY_LABEL = "vault.settings.server.keyLabel"
    const val SETTINGS_SERVER_KEY = "vault.settings.server.key"
    const val SETTINGS_SERVER_CARD = "vault.settings.server.card"
    const val SETTINGS_SERVER_HASH_LABEL = "vault.settings.server.hashLabel"
    const val SETTINGS_SERVER_HASH = "vault.settings.server.hash"
    const val SETTINGS_SERVER_FORGET = "vault.settings.server.forget"
    /** Appearance's segmented choice ([IphoneRow.Pick.segments]): Auto, Light and Dark. */
    const val SETTINGS_APPEARANCE = "vault.settings.appearance"
    const val SETTINGS_APPEARANCE_TITLE = "vault.settings.appearance.title"
    const val SETTINGS_APPEARANCE_LINE = "vault.settings.appearance.line"
    const val SETTINGS_APPEARANCE_AUTO = "vault.settings.appearance.auto"
    const val SETTINGS_APPEARANCE_LIGHT = "vault.settings.appearance.light"
    const val SETTINGS_APPEARANCE_DARK = "vault.settings.appearance.dark"
    const val SETTINGS_ASKING_LEFT_OUT = "vault.settings.askingLeftOut"
    const val SETTINGS_POLICY = "vault.settings.policy"
    const val SETTINGS_BACKUP_TITLE = "vault.settings.backup.title"
    const val SETTINGS_BACKUP_SAID = "vault.settings.backup.said"
    const val SETTINGS_BACKUP_BACKUP = "vault.settings.backup.backup"
    const val SETTINGS_BACKUP_CSV = "vault.settings.backup.csv"
    const val SETTINGS_STORAGE = "vault.settings.storage"
    const val SETTINGS_STORAGE_TITLE = "$SETTINGS_STORAGE.title"
    const val SETTINGS_STORAGE_BYTES = "$SETTINGS_STORAGE.bytes"
    const val SETTINGS_STORAGE_ITEMS = "$SETTINGS_STORAGE.items"
    const val SETTINGS_STORAGE_SHARED_VAULTS = "$SETTINGS_STORAGE.sharedVaults"
    const val SETTINGS_STORAGE_LINKS = "$SETTINGS_STORAGE.links"
    const val SETTINGS_PRIVACY = "vault.settings.privacy"
    const val SETTINGS_OLD_DATA = "vault.settings.oldData"
    const val SETTINGS_OLD_DATA_TRY_AGAIN = "vault.settings.oldData.tryAgain"
    const val SETTINGS_LOCK = "vault.settings.lock"
    const val SETTINGS_SIGN_OUT = "vault.settings.signOut"
    const val SETTINGS_SIGN_OUT_ASK = "vault.settings.signOutAsk"

    /**
     * Settings' first section ([pagesRows]): the presses that open the Sharing page, Password health, the Trash and the
     * import's first page inside Settings' sheet, each this id, a dot and its page; the line after the Trash's press where
     * its last open did not open it, that press's id and ".said"; the gap that closes the section this id and ".gap".
     */
    const val SETTINGS_PAGES = "vault.settings.pages"
    const val SETTINGS_PAGES_SHARING = "$SETTINGS_PAGES.sharing"
    const val SETTINGS_PAGES_HEALTH = "$SETTINGS_PAGES.health"
    const val SETTINGS_PAGES_TRASH = "$SETTINGS_PAGES.trash"
    const val SETTINGS_PAGES_TRASH_SAID = "$SETTINGS_PAGES_TRASH.said"
    const val SETTINGS_PAGES_IMPORT = "$SETTINGS_PAGES.import"
    const val SETTINGS_PAGES_GAP = "$SETTINGS_PAGES.gap"

    /** The system symbols that lead the words of Settings' first section's presses ([IphoneRow.Press.symbol]), one each. */
    const val SYMBOL_PAGES_SHARING = "person.2"
    const val SYMBOL_PAGES_HEALTH = "checkmark.shield"
    const val SYMBOL_PAGES_TRASH = "trash"
    const val SYMBOL_PAGES_IMPORT = "square.and.arrow.down"

    /** The first part of every row of the copies of vaults no longer shared with this account ([heldRows]). */
    const val HELD = "vault.held"

    /** What stands for the name of such a copy that can no longer be named, as on Android. */
    const val HELD_NO_NAME = "—"

    /** Every vault, for the filter by vault. */
    const val VAULT_ALL = "all"

    /** The form's flag of a search field whose text the engine's query holds while an item's page is drawn. */
    private const val SEARCH_HELD = "vault.search.held"

    /** What a key of this list carries after its screen's own key. */
    private const val MARK = "@vault"

    /** What stands between the parts of an entry's second line. */
    private const val PARTS = " · "

    /**
     * Every look of [shows] but the device link: the vault is open on an account and none of the account's own screens
     * but a device link is. The page of a device link ([IphoneDeviceLinkRows.alone]) is drawn by these same looks. The
     * contacts hide the pages only where no members screen stands: under one, the Sharing page's press for a new member
     * opened them.
     */
    internal fun showsButForDeviceLink(place: Place, snapshot: AppSnapshot): Boolean {
        val a = snapshot.account ?: return false
        return vaultOpen(place, snapshot) && !accountScreenStands(a, deviceLink = false)
    }

    /**
     * The list draws [snapshot]: the vault is open on an account and none of the account's own screens is. The deletion's
     * screen is drawn by Settings' card ([IphoneDeletionRows]), so it never hides the list; so are the two-step screen
     * ([IphoneTwoStepRows]), the devices screen ([IphoneDevicesRows]) and the recovery screen ([IphoneRecoveryRows]);
     * a vault's members are drawn by the Sharing page ([IphoneSharingRows]). The model asks this same look before a press
     * of the Sharing page asks the engine anything.
     */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean {
        val a = snapshot.account ?: return false
        return vaultOpen(place, snapshot) && !accountScreenStands(a)
    }

    /** The vault is open: the place and the snapshot are both unlocked and no entry screen stands. */
    private fun vaultOpen(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null

    /**
     * One of the account's own screens that hide the vault's pages stands in [account]: the recovery kit, an opened
     * invitation or link, comparing codes, the contacts where no members screen stands, the links, a move of a vault, and
     * where [deviceLink] the device link. The one rule both [shows] and [showsButForDeviceLink] read. Without [deviceLink],
     * an opened link and a comparison of codes do not count while a device link stands: that link is drawn in front of
     * them, as on Android.
     */
    internal fun accountScreenStands(account: AccountSnapshot, deviceLink: Boolean = true): Boolean =
        account.kit != null || (account.opened != null && (deviceLink || account.deviceLink == null)) ||
            (account.comparing != null && (deviceLink || account.deviceLink == null)) ||
            (account.contacts != null && account.members == null) || account.links != null || account.moving != null ||
            (deviceLink && account.deviceLink != null)

    /**
     * The mark of the vault's opening on show for a key of this list, as [model] numbers openings, and while an export is
     * open the number of its opening ([IphoneTrustModel.exportOpeningNow]): what the form keeps for one export (its tick,
     * a press kept) is never read or acted on in the next.
     */
    fun keyMark(model: IphoneTrustModel): String {
        val export = model.exportOpeningNow()?.let { EXPORT_MARK + it }.orEmpty()
        return MARK + (model.openingNow()?.toString() ?: "-") + export
    }

    /** What a key of this list carries after the vault's mark while an export is open. */
    private const val EXPORT_MARK = "+export"

    /**
     * The search typed into [form] reaches the open content's query once per change: the engine is asked only when the
     * text differs from the query it holds. Nothing is asked unless [form] is this list's, nor while the query holds the
     * field's text ([searchHeld]).
     */
    fun search(form: IphoneForm, model: IphoneTrustModel) {
        if (form.key?.contains(MARK) != true || searchHeld(form)) return
        val content = model.content.value ?: return
        val typed = form.echoed(SEARCH)
        if (content.state.query != typed) content.setQuery(typed)
    }

    /**
     * The list, built over [form] under [key]. The server's card is read once here, at the list read: the card's presses
     * act only while the card on show at a tap is that very object ([cardRows]).
     */
    fun open(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList {
        val read = now().instance?.card
        val list = form.list(key, false, false, false) {
            val own = frame(rows(form, model, now, actions, read))
            // A page drawn in a sheet carries the page under it, built with every shown value hidden and no frame.
            sheetOf(model, actions)?.let { sheet -> form.sheet(sheet) { rows(form, model, now, actions, read, base = sheet) } }
            own
        }
        searchBack(form, model)
        return list
    }

    /**
     * The sheet the page on show is drawn in, as the model holds the pages after the page's build: Settings, with every
     * page opened inside it; else an item's editor; else a new item's editor; null for none.
     */
    private fun sheetOf(model: IphoneTrustModel, actions: IphoneActions): IphoneSheet? = when {
        model.content.value == null -> null
        model.settingsOnShow() -> IphoneSheet.SETTINGS
        actions.itemOnShow?.editor != null -> IphoneSheet.EDIT
        model.addingOnShow() != null -> IphoneSheet.NEW
        else -> null
    }

    /**
     * The frame of a page another row builder draws at [place] over the open vault, [framed] putting the rows above every
     * screen in front of the page's own. While Settings stands under that page, the page is drawn inside Settings' sheet
     * ([IphoneSheet.SETTINGS], the page keeping its own mark) over the vault's list with every shown value hidden, as [open] draws
     * the pages it builds itself ([IphoneForm.sheet]). The vault's own pages ([shows]) and a place where no vault is open
     * keep [framed] as it is, and so does every page while Settings does not stand.
     */
    fun inSettings(
        form: IphoneForm,
        model: IphoneTrustModel,
        place: Place,
        snapshot: AppSnapshot,
        now: () -> AppSnapshot,
        actions: IphoneActions,
        framed: (List<IphoneRow>) -> List<IphoneRow>,
    ): (List<IphoneRow>) -> List<IphoneRow> {
        if (!vaultOpen(place, snapshot) || shows(place, snapshot)) return framed
        return { own ->
            val drawn = framed(own)
            if (model.settingsOnShow()) form.sheet(IphoneSheet.SETTINGS) { rows(form, model, now, actions, now().instance?.card, base = IphoneSheet.SETTINGS) }
            drawn
        }
    }

    /**
     * The search field's text is held by the engine's query while an item's page stands in its place ([SEARCH_HELD],
     * raised at an entry's tap): the form keeps no text of a field it does not draw.
     */
    private fun searchHeld(form: IphoneForm): Boolean = form.flag(SEARCH_HELD) && SEARCH !in form.keptTexts

    /** The list drawn again after an item's page: its field gets back the query it held, so the engine's query stays. */
    private fun searchBack(form: IphoneForm, model: IphoneTrustModel) {
        if (!searchHeld(form)) return
        val query = model.content.value?.state?.query.orEmpty()
        if (query.isNotEmpty()) form.typed(SEARCH, query)
    }

    /**
     * How a page of the open vault draws the presses of the server's card ([cardRows]): as the list draws them; drawn off
     * where the person types an item's fields, so that no press of the card can drop what was typed there; or, in
     * Settings, without the card's "Forget this server" where the server section draws that press itself.
     */
    private enum class CardPresses { ON, OFF, SETTINGS }

    /**
     * The rows of the page on show; with [base], the sheet that page is drawn in, the rows of the page under
     * that sheet instead ([IphoneRowList.sheetBase]): an item's page with its editor closed under an item's editor, else the
     * vault's list, each with every shown value hidden. A base asks the engine nothing of its own (the search's text is
     * not handed to the query), shows no captured login's password and no one-time code.
     */
    private fun rows(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions, read: InstanceCardState?, base: IphoneSheet? = null): List<IphoneRow> {
        val s = now()
        val content = model.content.value
        // Every page draws the server's card over the content's state read here, for the card read at the list read.
        val handed = content?.state
        fun top(presses: CardPresses = CardPresses.ON): List<IphoneRow> = above(form, model, s, actions, presses, handed, read)
        // The item's page, read from the content at every build: an item that is gone draws the list again.
        val onShow = model.itemOnShowDetail()
        // The list's opening while the list is the page on show; on any other page what its captured logins showed goes.
        val pendingOpening = if (base != null) null else model.pendingSavesOpening()
        val rows = ArrayList<IphoneRow>()
        // The import the content holds open stands first, in place of every other page of the open vault.
        val csvImport = content?.state?.csvImport
        if (base == null && content != null && csvImport != null) {
            form.page("import")
            rows += top()
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += IphoneImportRows.rows(form, content.state, csvImport, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The export the content holds open stands next, in place of every other page of the open vault.
        val exporting = content?.state?.exporting
        if (base == null && content != null && exporting != null) {
            form.page("export")
            rows += top()
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += IphoneExportRows.rows(form, exporting, model.exportOpeningNow(), model.exportFileMaking, model.exportFileRuns, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        if (content != null && onShow != null && (base == null || base == IphoneSheet.EDIT)) {
            // An item's page with its editor open: the person types the item's fields there. Under the editor's sheet, the
            // page with its editor closed.
            val editing = base == null && actions.itemOnShow?.takeIf { it.itemId == onShow.itemId }?.editor != null
            // One mark for the page of every item, and one for every item's editor: no item's id is in a mark.
            form.page(if (editing) "item.editor" else "item")
            rows += top(if (editing) CardPresses.OFF else CardPresses.ON)
            rows += openVaultLines(form, model, s, content.state, actions, onShow = base == null)
            // The offer's next step, under the content's notice, on its login's own page while no editor stands there.
            val page = actions.itemOnShow?.takeIf { it.itemId == onShow.itemId }
            if (base == null && !editing && page != null) rows += offerStepRows(form, model, page)
            // While the offer's save runs, the page waits as it does while the engine is busy.
            val waits = s.busy || page?.offer == IphoneTrustModel.OfferStep.SAVING
            rows += IphoneItemRows.rows(form, content, onShow, waits, actions, hidden = base != null)
            rows += lockPress(form, s, actions)
            return rows
        }
        // A new item's editor of this opening stands in place of the search, the items and the list's bar presses.
        val adding = model.addingOnShow()
        if (base == null && content != null && adding != null) {
            form.page("item.new")
            rows += top(CardPresses.OFF)
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += IphoneItemNewRows.rows(form, content, adding, s.busy, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The Trash the content holds open stands in place of the search, the items and the list's bar presses.
        val trash = content?.state?.trash
        if (base == null && content != null && trash != null) {
            form.page("trash")
            rows += top()
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += trashRows(form, model, content.state, trash, s, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The Password health page of this content stands in place of the search, the items and the list's bar presses, while the
        // content holds its health view.
        val health = content?.state?.health
        if (base == null && content != null && health != null && model.healthOnShow()) {
            form.page("health")
            rows += top()
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += IphoneHealthRows.rows(form, content.state, health, s, actions)
            return rows
        }
        // The import's first page of this content stands in place of the search, the items and the list's bar presses, and
        // over Settings, inside its sheet, where Settings' first section opened it.
        if (base == null && content != null && model.importSourceOnShow()) {
            form.page("import.source")
            rows += top()
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += IphoneImportRows.sourceRows(form, model.importHelpOpen, model.importSourceSaid, s.busy, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The Sharing page of this content stands in place of the search, the items and the list's bar presses, drawn from this snapshot,
        // and over Settings, inside its sheet, where Settings' first section opened it.
        val account = s.account
        if (base == null && content != null && account != null && model.sharingOnShow()) {
            form.page("sharing")
            rows += top()
            // As Android's Sharing screen: a read-only vault is said in its own block on this page, not above it.
            rows += openVaultLines(form, model, s, content.state, actions, readOnlyAbove = false)
            rows += IphoneSharingRows.rows(form, account, actions)
            rows += lockPress(form, s, actions)
            return rows
        }
        // The Settings page of this content stands in place of the search, the items and the list's bar presses.
        if (base == null && content != null && account != null && model.settingsOnShow()) {
            form.page("settings")
            rows += top(CardPresses.SETTINGS)
            rows += openVaultLines(form, model, s, content.state, actions)
            rows += settingsRows(form, model, account, s, content.state, model.backupSaid, actions)
            return rows
        }
        form.page("list")
        // The field is what the query is: a list built after the form was dropped (an account's screen came and went)
        // shows an empty field, and the engine's query follows it. A base hands the engine nothing.
        if (base == null) search(form, model)
        val state = model.content.value?.state
        val searched = state?.items.orEmpty()
        val vault = effectiveVault(model.listVault, state?.vaults.orEmpty())
        val items = listView(searched, model.listByRecent, model.listKind, vault)
        val aboveRows = above(form, model, s, actions, CardPresses.ON, state, read)
        // The list's large title is its first row; the bar draws it.
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.VAULT_TITLE), false, false)
        // The quick-unlock question stands next, and comes only while nothing else stands above the list.
        rows += quickFrontRows(form, model, s, aboveRows.isEmpty(), actions)
        rows += aboveRows
        rows += openVaultLines(form, model, s, state, actions, onShow = base == null)
        if (state != null) rows += stateLines(form, model, state, rows.any { it.id == STOPPED }, s, actions)
        // Where the last sync now was not done, the engine's message stands at the top of the list, after the state's lines.
        if (state != null) model.syncNowSaid?.let { rows += IphoneRow.Line(SYNC_NOW_SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        // The search stands in the page's top bar, as the system's search field; it keeps its place among the rows.
        rows += form.input(SEARCH, IphoneSentences.placeholder(IphonePlaceholder.VAULT_SEARCH), IphoneInputKind.SEARCH, false, false, false, true, null, inBar = true)
        // The closed line of the vault in force stays where the vault's press stood, above the items.
        if (state != null) state.vaults.firstOrNull { it.vaultId == vault }?.closedLine?.let {
            rows += IphoneRow.Line(VAULT_IN_CLOSED_LINE, IphoneText.Plain(it), IphoneLineLook.QUIET)
        }
        if (items.isEmpty()) {
            // Nothing matches a search or a filter that leaves nothing of the items; else the vault holds nothing yet.
            val filtering = searched.isNotEmpty() && (model.listKind != KIND_ALL || vault != VAULT_ALL)
            val words = if (state?.query.orEmpty().isNotBlank() || filtering) IphonePlaceholder.VAULT_NO_MATCH else IphonePlaceholder.VAULT_EMPTY
            // The empty diamond over either line, as Android draws its sigil over both.
            rows += IphoneRow.Mark("$EMPTY.mark", IphoneMarkVariant.EMPTY)
            rows += IphoneRow.Line(EMPTY, IphoneSentences.placeholder(words), IphoneLineLook.QUIET)
        } else {
            // An entry's tap opens its item's page; the field's text is then held by the engine's query.
            rows += form.many(
                ITEMS,
                items.map { item ->
                    form.entry(
                        ITEMS, item.itemId, IphoneText.Plain(item.name), detail(item)?.let { IphoneText.Plain(it) }, !s.busy, spoken(item)?.let { IphoneText.Plain(it) },
                        kind = IphoneEntryKind.of(item.type), mark = sharedVaultMark(item), waiting = item.pendingSync,
                    ) { run ->
                        model.trashSaidGoes()
                        run.setFlag(SEARCH_HELD, true)
                        actions.openItem(item.itemId)
                        run.done()
                    }
                },
            )
        }
        if (state != null) rows += savesSaidRows(model, state, pendingOpening)
        if (state != null) rows += appliedSaveRows(form, model, state, pendingOpening, s, actions)
        if (state != null) rows += pendingSaveRows(form, model, state, pendingOpening, s, actions)
        if (state != null) rows += heldRows(form, model, state, actions)
        // The import, Password health, the Trash and Sharing have no press here: Settings' first section is their road.
        if (state != null) rows += syncNowRows(form, model, state, s, actions)
        // The plain list's bar: Settings at the leading edge; at the trailing edge, in this order, Sync now (drawn above,
        // or the sync mark in its place while a sync runs), Sort and filter, Lock and New, each a symbol, the two menus
        // with their items.
        if (state != null) rows += sortFilterMenu(form, model, state, vault, s, actions)
        if (state != null) rows += settingsPress(form, model, state, s, actions, IphonePressPlace.BAR_LEADING)
        rows += lockPress(form, s, actions, place = IphonePressPlace.BAR_TRAILING)
        if (state != null && canAdd(state)) rows += newMenu(form, model, s, actions)
        return rows
    }

    /**
     * What Android draws above every screen of the open vault, after the lines of [above]: the account's lines
     * ([accountLines]), then the content's own notice with its Close ([contentNoticeRows]) where a content's [state]
     * stands, then the offer's step said for a login whose page was gone before its save answered ([offerSavedRows]), on
     * the page on show ([onShow]) and never in the page under a sheet. The list and every other page of the open vault
     * draw these same rows under the same ids: a notice that arrives while any page stands is drawn on that page. The
     * pages share the list's key, yet a Close drawn on one page does nothing once another page of the open vault was read,
     * or an item's page or an editor opened or closed, since it was drawn ([IphoneForm]); Swift draws the Close again
     * from the fresh rows. The Sharing page alone leaves out the read-only vaults' lines ([readOnlyAbove] false): it says
     * each in that vault's own block.
     */
    private fun openVaultLines(
        form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, state: ContentState?, actions: IphoneActions, readOnlyAbove: Boolean = true, onShow: Boolean = true,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>(accountLines(s, readOnlyAbove))
        if (state != null) rows += contentNoticeRows(form, model, state, actions)
        if (state != null && onShow) rows += offerSavedRows(form, model)
        return rows
    }

    /**
     * The account's lines Android draws above the open vault's screens, after the lines of [above], each one quiet line in
     * the shared code's words: while live updates are not connected, the line the shared code hands for it
     * ([io.silencelen.andvari.core.app.LiveUpdates.line]); then, in the vaults' order, the line of each vault that is
     * read only here while a move's deletion of it waits ([io.silencelen.andvari.core.app.SharedVaultRow.readOnlyLine]),
     * its id numbered by its place among those lines, never the vault's id or name; those only where [readOnly] holds.
     */
    private fun accountLines(s: AppSnapshot, readOnly: Boolean): List<IphoneRow> {
        val a = s.account ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        a.liveUpdates.line?.let { rows += IphoneRow.Line(LIVE_UPDATES, IphoneSentences.line(it), IphoneLineLook.QUIET) }
        if (readOnly) a.vaults.mapNotNull { it.readOnlyLine }.forEachIndexed { i, line ->
            rows += IphoneRow.Line("$READ_ONLY.$i", IphoneSentences.line(line), IphoneLineLook.QUIET)
        }
        return rows
    }

    /**
     * What the content's own notice says, as Android draws it ([ContentState.notice]): for what a lock cut short (kind
     * [ContentNoticeKind.LOCK]), each thing on its own line in the shared code's order and sentence
     * ([ContentState.lockCut]); else the notice; nothing with no notice.
     */
    internal fun noticeLines(state: ContentState): List<String> {
        val notice = state.notice ?: return emptyList()
        if (state.noticeKind == ContentNoticeKind.LOCK && state.lockCut.isNotEmpty()) return state.lockCut.map { it.line }
        return listOf(notice)
    }

    /**
     * A notice is drawn as information when it says something went well, waits, was finished from what this device kept,
     * or is in the trash again after a later deletion elsewhere; as a warning otherwise, a notice of no known kind too
     * (the safer reading), as Android draws them.
     */
    internal fun noticeWarns(kind: ContentNoticeKind?): Boolean = when (kind) {
        ContentNoticeKind.DONE, ContentNoticeKind.QUEUED, ContentNoticeKind.KEPT_SAVE, ContentNoticeKind.IN_TRASH_AGAIN -> false
        else -> true
    }

    /**
     * The content's own notice ([noticeLines]) in the error look where it [noticeWarns], else the plain one, then its quiet
     * Close, always enabled as Android's is. Every id carries the notice's token ([ContentState.noticeToken]) and the
     * Close hands that token on ([IphoneActions.dismissContentNotice]): a Close kept from one notice finds no row once
     * another stands, and puts that other one away neither.
     */
    private fun contentNoticeRows(form: IphoneForm, model: IphoneTrustModel, state: ContentState, actions: IphoneActions): List<IphoneRow> {
        val lines = noticeLines(state)
        if (lines.isEmpty()) return emptyList()
        val mark = state.noticeToken ?: NO_NOTICE_MARK
        val at = "$CONTENT_NOTICE.$mark"
        val look = if (noticeWarns(state.noticeKind)) IphoneLineLook.ERROR else IphoneLineLook.PLAIN
        val rows = ArrayList<IphoneRow>()
        lines.forEachIndexed { i, text -> rows += IphoneRow.Line("$at.$i", IphoneText.Plain(text), look) }
        rows += form.press("$at.close", IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            model.trashSaidGoes()
            actions.dismissContentNotice(mark)
            run.done()
        }
        return rows
    }

    /**
     * What the bad-password offer says on its login's [page] once its save answered done, as Android draws it over the
     * login's detail: that the new password is saved and to change it on the site now; for a save that waits on this
     * device, whose waiting the content's own notice above says, the site step alone. A status line, said once as it
     * appears, then its quiet Close ([IphoneTrustModel.closeOfferStep]), always enabled as Android's is. Nothing while the
     * save runs, and nothing for a page with no such step.
     */
    private fun offerStepRows(form: IphoneForm, model: IphoneTrustModel, page: IphoneTrustModel.ItemOnShow): List<IphoneRow> {
        val words = when (page.offer) {
            IphoneTrustModel.OfferStep.SAVED -> IphonePlaceholder.HEALTH_NEW_PASSWORD_SAVED
            IphoneTrustModel.OfferStep.WAITING -> IphonePlaceholder.HEALTH_NEW_PASSWORD_SITE_STEP
            IphoneTrustModel.OfferStep.SAVING, null -> return emptyList()
        }
        val itemId = page.itemId
        val line = IphoneRow.Line(OFFER_STEP, IphoneSentences.placeholder(words), IphoneLineLook.PLAIN, announceKey = OFFER_STEP_ANNOUNCED)
        val close = form.press("$OFFER_STEP.close.$itemId", IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            model.closeOfferStep(itemId)
            run.done()
        }
        return listOf(line, close)
    }

    /**
     * What the bad-password offer says where its save answered done once the login's page that asked for it was gone (a
     * lock took it while the save ran), as the web says it on its vault page: that the new password for the login, named
     * by the name the vault holds as one safe line, is saved and to change it on the site now; for a login whose name
     * shows nothing, the same for a login with no name. A status line, said once as it appears, then its quiet Close
     * ([IphoneTrustModel.closeOfferSaved]), always enabled. Nothing where no such step stands
     * ([IphoneTrustModel.offerSavedOnShow]).
     */
    private fun offerSavedRows(form: IphoneForm, model: IphoneTrustModel): List<IphoneRow> {
        val (step, stored) = model.offerSavedOnShow() ?: return emptyList()
        val itemId = step.itemId
        val name = ItemText.label(stored)
        val text = if (name.isBlank()) {
            IphoneText.ph(IphonePlaceholder.GENERATE_SAVED_ELSEWHERE_UNNAMED)
        } else {
            IphoneText.ph(IphonePlaceholder.GENERATE_SAVED_ELSEWHERE, name)
        }
        val line = IphoneRow.Line(OFFER_SAVED, text, IphoneLineLook.PLAIN, announceKey = "$OFFER_SAVED_ANNOUNCED.${step.number}")
        val close = form.press("$OFFER_SAVED.close.$itemId", IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            model.closeOfferSaved(itemId)
            run.done()
        }
        return listOf(line, close)
    }

    /**
     * The items on show, as Android's list: the content's items (already searched and in name order), cut to [kind]
     * unless it is every kind and to [vault] unless it is every vault, then by the last change, newest first, where
     * [recent] holds; a stable sort, so items changed at the same time keep their name order. [vault] is the vault in
     * force ([effectiveVault]).
     */
    internal fun listView(items: List<ItemSummary>, recent: Boolean, kind: String, vault: String = VAULT_ALL): List<ItemSummary> {
        var out = items
        if (kind != KIND_ALL) out = out.filter { it.type == kind }
        if (vault != VAULT_ALL) out = out.filter { it.vaultId == vault }
        if (recent) out = out.sortedByDescending { it.updatedAt }
        return out
    }

    /**
     * The vault filter in force, as Android's: [held], unless it names a vault [vaults] no longer lists, which counts as
     * every vault ([VAULT_ALL]), never a silently empty list.
     */
    internal fun effectiveVault(held: String, vaults: List<ContentVault>): String =
        if (held != VAULT_ALL && vaults.none { it.vaultId == held }) VAULT_ALL else held

    /**
     * The bar's Sort and filter press ([SORT_FILTER]), drawn as [SYMBOL_SORT_FILTER] at the trailing edge, and its menu in
     * groups parted by gaps: the sort's two choices (by name, by the last change); the four choices of the filter by kind;
     * and, only where the content lists more than one vault, every vault and then each listed vault by its name in the
     * content's order, a vault closed for writing with its closed line as its second line, as Android's menu entry carries
     * it. In each group the choice in force is the chosen one: the sort and the kind the model holds, and the vault in
     * force ([vault]). A choice's tap holds what it names, as the model checks it at the tap. Enabled only while the engine
     * is not busy.
     */
    private fun sortFilterMenu(form: IphoneForm, model: IphoneTrustModel, state: ContentState, vault: String, s: AppSnapshot, actions: IphoneActions): IphoneRow {
        val enabled = !s.busy
        val items = ArrayList<IphoneRow>()
        fun at(group: String, choice: String) = "$SORT_FILTER.$group.$choice"
        for ((choice, recent) in listOf(SORT_NAME to false, SORT_RECENT to true)) {
            val words = if (recent) IphonePlaceholder.LIST_SORT_RECENT else IphonePlaceholder.LIST_SORT_NAME
            items += form.choice(at(SORT_FILTER_SORT, choice), IphoneSentences.placeholder(words), null, model.listByRecent == recent, enabled) {
                model.trashSaidGoes()
                if (model.listByRecent != recent) actions.toggleListSort()
            }
        }
        items += IphoneRow.Gap("$SORT_FILTER.gap.$SORT_FILTER_KIND")
        for (kind in KIND_CHOICES) {
            items += form.choice(at(SORT_FILTER_KIND, kind), IphoneSentences.placeholder(kindFilterWords(kind)), null, model.listKind == kind, enabled) {
                model.trashSaidGoes()
                actions.chooseListKind(kind)
            }
        }
        if (state.vaults.size >= 2) {
            items += IphoneRow.Gap("$SORT_FILTER.gap.$SORT_FILTER_VAULT")
            items += form.choice(at(SORT_FILTER_VAULT, VAULT_ALL), IphoneSentences.placeholder(IphonePlaceholder.LIST_ALL_VAULTS), null, vault == VAULT_ALL, enabled) {
                model.trashSaidGoes()
                actions.chooseListVault(VAULT_ALL)
            }
            for (v in state.vaults) {
                val vaultId = v.vaultId
                val closed = v.closedLine?.let { IphoneText.Plain(it) }
                items += form.choice(at(SORT_FILTER_VAULT, vaultId), IphoneText.Plain(v.name), closed, vault == vaultId, enabled) {
                    model.trashSaidGoes()
                    actions.chooseListVault(vaultId)
                }
            }
        }
        val label = IphoneSentences.placeholder(IphonePlaceholder.VAULT_SORT_FILTER)
        return form.barMenu(SORT_FILTER, label, IphonePressStyle.QUIET, enabled, IphonePressPlace.BAR_TRAILING, SYMBOL_SORT_FILTER, items)
    }

    /** The words of the filter by kind: one of the three kinds, else every kind. */
    private fun kindFilterWords(kind: String): IphonePlaceholder = when (kind) {
        "login" -> IphonePlaceholder.LIST_LOGINS
        "note" -> IphonePlaceholder.LIST_NOTES
        "card" -> IphonePlaceholder.LIST_CARDS
        else -> IphonePlaceholder.LIST_ALL_TYPES
    }

    /** Anything can be saved at all, as Android offers its Add and its Save: the server is not stopped, nor the sync. */
    fun canAdd(state: ContentState): Boolean = !state.serverStopped && state.sync != VaultSyncState.STOPPED

    /**
     * The bar's New press ([NEW]), drawn as [SYMBOL_NEW] at the trailing edge where Android offers its Add on the plain
     * list, and its menu: one press per kind of a new item, in the order of [IphoneItemNewRows.KINDS], each with its words
     * ([newWords]) and its symbol ([SYMBOL_NEW_KIND]). A kind's press opens the new item's editor
     * ([IphoneActions.openAddingItem]); the search field's text is then held by the engine's query, as at an entry's tap.
     * Enabled only while the engine is not busy.
     */
    private fun newMenu(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): IphoneRow {
        val enabled = !s.busy
        val items = IphoneItemNewRows.KINDS.map { kind ->
            form.menuPress("$NEW.$kind", IphoneSentences.placeholder(newWords(kind)), enabled, SYMBOL_NEW_KIND.getValue(kind)) { _, run ->
                model.trashSaidGoes()
                run.setFlag(SEARCH_HELD, true)
                actions.openAddingItem(kind)
                run.done()
            }
        }
        val label = IphoneSentences.placeholder(IphonePlaceholder.NEW_ITEM)
        return form.barMenu(NEW, label, IphonePressStyle.QUIET, enabled, IphonePressPlace.BAR_TRAILING, SYMBOL_NEW, items)
    }

    /**
     * The words of a new item of [kind], the same in the New menu and as the title of its editor: New login, New card,
     * New note; any other kind is a new item.
     */
    internal fun newWords(kind: String): IphonePlaceholder = when (kind) {
        "login" -> IphonePlaceholder.NEW_LOGIN
        "card" -> IphonePlaceholder.NEW_CARD
        "note" -> IphonePlaceholder.NEW_NOTE
        else -> IphonePlaceholder.NEW_ITEM
    }

    /**
     * The Lock, enabled only while the engine is not busy. It stands in the page's rows, or in its top bar where [place]
     * says so, drawn there as [SYMBOL_LOCK].
     */
    private fun lockPress(form: IphoneForm, s: AppSnapshot, actions: IphoneActions, id: String = LOCK, place: IphonePressPlace = IphonePressPlace.LIST): IphoneRow {
        val label = IphoneSentences.placeholder(IphonePlaceholder.LOCK)
        val action: (Map<String, String>, IphoneRun) -> Unit = { _, run ->
            actions.lock()
            run.done()
        }
        if (place != IphonePressPlace.LIST) return form.barPress(id, label, IphonePressStyle.SECOND, !s.busy, place, SYMBOL_LOCK, action)
        return form.press(id, label, null, IphonePressStyle.SECOND, !s.busy, false, emptyList(), action)
    }

    /**
     * Sharing, the quiet press [id] led by its [symbol] in Settings' first section ([pagesRows]), enabled only while
     * neither the engine nor the content is busy: its page of the shared vaults, read only, stands over Settings inside
     * its sheet ([IphoneActions.openSharing], [IphoneSharingRows]). It asks the engine nothing.
     */
    private fun sharingPress(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        s: AppSnapshot,
        actions: IphoneActions,
        id: String,
        symbol: String,
    ): IphoneRow =
        form.press(id, IphoneSentences.placeholder(IphonePlaceholder.SHARING), null, IphonePressStyle.QUIET, !s.busy && !state.busy, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            model.trashSaidGoes()
            // The field's text is held by the engine's query while the page stands, as for an item's page; over Settings,
            // Settings' own press holds it already.
            if (!model.settingsOnShow()) run.setFlag(SEARCH_HELD, true)
            actions.openSharing()
            run.done()
        }

    /**
     * Settings, a quiet press on the list, enabled only while neither the engine nor the content is busy: its page stands
     * in place of the list ([IphoneActions.openSettings]). It stands in the list's rows, or in its top bar where [place]
     * says so, drawn there as [SYMBOL_SETTINGS].
     */
    private fun settingsPress(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        s: AppSnapshot,
        actions: IphoneActions,
        place: IphonePressPlace = IphonePressPlace.LIST,
    ): IphoneRow {
        val label = IphoneSentences.placeholder(IphonePlaceholder.SETTINGS)
        val enabled = !s.busy && !state.busy
        val action: (Map<String, String>, IphoneRun) -> Unit = { _, run ->
            model.trashSaidGoes()
            // The field's text is held by the engine's query while the page stands, as for an item's page.
            run.setFlag(SEARCH_HELD, true)
            actions.openSettings()
            run.done()
        }
        if (place != IphonePressPlace.LIST) return form.barPress(SETTINGS, label, IphonePressStyle.QUIET, enabled, place, SYMBOL_SETTINGS, action)
        return form.press(SETTINGS, label, null, IphonePressStyle.QUIET, enabled, false, emptyList(), action)
    }

    /**
     * The Settings page, in Android's order: its way out to the list, Done in the bar as Settings' sheet has it
     * ([IphoneForm.backWords], [IphoneActions.closeSettings]), and its title; its first section, the presses that open
     * the Sharing page, Password health, the Trash and the import's first page inside Settings' sheet ([pagesRows]); the
     * account's email; the account ID as one field row under its title, in groups of four ([accountIdGroups]), with its
     * copy press, which after a copy draws the check and the line of the copy as an item field's does, then its line;
     * while a server is on
     * show, its section ([serverRows]); the part Appearance ([appearanceRows]); on a copy stopped at
     * a jump of the server's counter, the note that the settings that ask the server are left out; the server's policy
     * ([policyLines]); the section Vault backup: its title, the answer of its last press [said] where there is one, in the
     * error look, and its two presses, enabled as [backupEnabled] says; the account's space on its server ([storageRows]),
     * only while the content's [state] holds meters the server served; the card AutoFill ([IphoneAutofillRows]); the cards
     * that follow it up to the account's recovery; a press that opens the product's privacy page in the system's browser
     * ([LinkUrl.PRIVACY_PAGE]), always enabled; the account's deletion ([IphoneDeletionRows]); the note that old data is still on this device with its Try again ([oldDataRows]); a Lock as the
     * list's; and the lock screen's sign-out ([IphoneLockRows.signOut]), its press or its question, enabled
     * only while neither the engine nor the content ([state]) is busy.
     */
    private fun settingsRows(form: IphoneForm, model: IphoneTrustModel, account: AccountSnapshot, s: AppSnapshot, state: ContentState, said: IphoneText?, actions: IphoneActions): List<IphoneRow> {
        val contentBusy = state.busy
        val rows = ArrayList<IphoneRow>()
        // Leaving the page asks nothing of the engine: the way back is held only while the account's deletion is under way
        // ([IphoneTrustModel.deletionUnderWay]) or a change of the master password is awaited
        // ([IphoneTrustModel.passwordChangeUnderWay]), so that neither runs out of sight.
        val held = model.deletionUnderWay || model.passwordChangeUnderWay
        rows += form.backWords(SETTINGS_BACK, IphoneBarWord.DONE, !held) { actions.closeSettings() }
        rows += IphoneRow.Title(SETTINGS_TITLE, IphoneSentences.placeholder(IphonePlaceholder.SETTINGS), false, false)
        rows += pagesRows(form, model, state, s, actions)
        rows += IphoneRow.Line(SETTINGS_EMAIL, IphoneText.Plain(account.email), IphoneLineLook.PLAIN)
        // The account ID as one field row, its title as the label, with its copy press: the copy gives the ID as the
        // account holds it, with no space or line break, for the model's clipboard time. The press and the line of a
        // copy come by an item field's road ([IphoneItemRows.clipParts]): while the copy's sign stands, the field draws
        // the check, the press reads the copied word, and the line stands directly after the field.
        val accountId = account.accountId
        val signed = model.settingsCopiedMark() == SETTINGS_ACCOUNT_ID_COPY
        val (idCopy, idSaid) = IphoneItemRows.clipParts(form, SETTINGS_ACCOUNT_ID_COPY, SETTINGS_ACCOUNT_ID_SAID, signed, false, { model.clipboardClearMs() }) {
            model.signSettingsCopy(SETTINGS_ACCOUNT_ID_COPY, accountId)
        }
        rows += form.field(SETTINGS_ACCOUNT_ID, IphoneSentences.placeholder(IphonePlaceholder.ACCOUNT_ID_TITLE), IphoneText.Plain(accountIdGroups(accountId)), true, idCopy, signed)
        idSaid?.let { rows += it }
        rows += IphoneRow.Line(SETTINGS_ACCOUNT_ID_LINE, IphoneSentences.placeholder(IphonePlaceholder.ACCOUNT_ID_LINE), IphoneLineLook.QUIET)
        s.instance?.let { rows += serverRows(form, it, s, state, actions) }
        rows += appearanceRows(form, model, actions)
        // As Android's: the note stands where the sections that ask the server are left out.
        if (account.restoredStop.isNotEmpty()) {
            rows += IphoneRow.Line(SETTINGS_ASKING_LEFT_OUT, IphoneSentences.placeholder(IphonePlaceholder.SETTINGS_ASKING_LEFT_OUT), IphoneLineLook.QUIET)
        }
        policyLines(account.policy).forEachIndexed { n, text -> rows += IphoneRow.Line("$SETTINGS_POLICY.$n", text, IphoneLineLook.QUIET) }
        rows += IphoneRow.Title(SETTINGS_BACKUP_TITLE, IphoneSentences.placeholder(IphonePlaceholder.VAULT_BACKUP), true, false)
        said?.let { rows += IphoneRow.Line(SETTINGS_BACKUP_SAID, it, IphoneLineLook.ERROR) }
        val backup = backupEnabled(s.busy, state)
        // Two quiet rows that open the export page; Settings draws no main press.
        rows += exportPress(form, SETTINGS_BACKUP_BACKUP, IphonePlaceholder.EXPORT_BACKUP, IphonePressStyle.QUIET, backup, ExportKind.BACKUP, actions, SYMBOL_EXPORT_BACKUP)
        rows += exportPress(form, SETTINGS_BACKUP_CSV, IphonePlaceholder.EXPORT_CSV, IphonePressStyle.QUIET, backup, ExportKind.CSV, actions)
        state.storage?.let { rows += storageRows(it) }
        rows += IphoneAutofillRows.rows(form, model, s.busy, contentBusy, actions)
        rows += IphoneQuickUnlockRows.rows(form, model, account.quickUnlock, s, contentBusy, actions)
        // The ask before a secret is shown or copied, in the section with quick unlock, where the engine asks.
        rows += IphoneAskAgainRows.setting(form, model, s)
        if (IphoneTwoStepRows.offered(account)) rows += IphoneTwoStepRows.rows(form, model, account.twoStep, s, contentBusy, actions)
        if (IphoneDevicesRows.offered(account)) rows += IphoneDevicesRows.rows(form, model, account.devices, s, contentBusy, actions)
        if (model.passwordChangeOffered(account)) rows += IphonePassChangeRows.rows(form, model, s, actions)
        if (IphoneRecoveryRows.offered(account)) rows += IphoneRecoveryRows.rows(form, model, account.recovery, s, contentBusy, actions)
        // Asks nothing of the engine or the server: drawn in every state of the page, a stopped copy's too.
        rows += form.addressPress(SETTINGS_PRIVACY, IphoneSentences.placeholder(IphonePlaceholder.PRIVACY_POLICY), null, IphonePressStyle.QUIET, true) { LinkUrl.PRIVACY_PAGE }
        if (IphoneDeletionRows.offered(account)) rows += IphoneDeletionRows.rows(form, model, account.deletion, s, contentBusy, actions)
        rows += oldDataRows(form, s, actions)
        rows += lockPress(form, s, actions, SETTINGS_LOCK)
        rows += IphoneLockRows.signOut(form, SETTINGS_SIGN_OUT, SETTINGS_SIGN_OUT_ASK, !s.busy && !contentBusy, actions, state, s.busy)
        return rows
    }

    /**
     * Where Android's Settings draws it, after its sections and before the Lock: while old stores the first-launch wipe
     * could not delete are still there ([AppSnapshot.oldData]) and the person was told already (not [io.silencelen.andvari.core.app.OldDataLeft.tellNow]),
     * the note that says so, plain, and its quiet Try again ([IphoneActions.retryOldDataRemoval]), enabled only while the
     * engine is not busy. Nothing otherwise.
     */
    private fun oldDataRows(form: IphoneForm, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val old = s.oldData ?: return emptyList()
        if (old.tellNow) return emptyList()
        return listOf(
            IphoneRow.Line(SETTINGS_OLD_DATA, IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_TITLE), IphoneLineLook.PLAIN),
            form.press(SETTINGS_OLD_DATA_TRY_AGAIN, IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.QUIET, !s.busy, false, emptyList()) { _, run ->
                actions.retryOldDataRemoval()
                run.done()
            },
        )
    }

    /**
     * Settings' section about the server [instance], in Android's order: its title; its name and address as the sign-in
     * names it ([IphoneEntryRows.instanceRows]); the operator key's label and its short form in groups of four,
     * monospaced; the identity card's number, quiet; the first card's hash as this phone pinned it, under its own label
     * and in groups of four, only while a pin is held; and "Forget this server" with its quiet press
     * ([IphoneAskRows.forgetServer], drawn for Settings over the content's [state]), not drawn while the card is stopped
     * or damaged.
     */
    private fun serverRows(form: IphoneForm, instance: InstanceSnapshot, s: AppSnapshot, state: ContentState, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val details = instance.details
        rows += IphoneRow.Title(SETTINGS_SERVER_TITLE, IphoneSentences.placeholder(IphonePlaceholder.SERVER_SECTION), true, false)
        rows += IphoneEntryRows.instanceRows(SETTINGS_SERVER, instance.label)
        rows += IphoneRow.Line(SETTINGS_SERVER_KEY_LABEL, IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_KEY), IphoneLineLook.QUIET)
        rows += IphoneRow.Line(SETTINGS_SERVER_KEY, IphoneText.Plain(details.operatorKeyShort.chunked(4).joinToString(" ")), IphoneLineLook.MONO)
        rows += IphoneRow.Line(SETTINGS_SERVER_CARD, IphoneText.ph(IphonePlaceholder.CARD_SEQ, details.cardSeq.toString()), IphoneLineLook.QUIET)
        if (details.pinnedCard0Hash.isNotEmpty()) {
            rows += IphoneRow.Line(SETTINGS_SERVER_HASH_LABEL, IphoneText.of(details.pinnedCard0Label), IphoneLineLook.QUIET)
            rows += IphoneRow.Line(SETTINGS_SERVER_HASH, IphoneText.Plain(details.pinnedCard0Hash.chunked(4).joinToString(" ")), IphoneLineLook.MONO)
        }
        if (instance.card !is InstanceCardState.Stopped && instance.card !is InstanceCardState.Damaged) {
            rows += IphoneAskRows.forgetServer(instance, s, SETTINGS_SERVER_FORGET, form, actions, quiet = true, settings = state)
        }
        return rows
    }

    /**
     * Settings' part Appearance, where Android's Settings draws it, after the server's card: its title; its line, quiet;
     * then Auto, Light and Dark as the three segments of one segmented choice ([SETTINGS_APPEARANCE]), the one this
     * device keeps marked ([IphoneTrustModel.appearanceKept], read once for the part). A press hands its choice to the
     * phone ([IphoneActions.chooseAppearance]); it asks the engine nothing, so the choices are enabled while the engine or
     * the content is busy too, as Android's.
     */
    private fun appearanceRows(form: IphoneForm, model: IphoneTrustModel, actions: IphoneActions): List<IphoneRow> {
        val kept = model.appearanceKept()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(SETTINGS_APPEARANCE_TITLE, IphoneSentences.placeholder(IphonePlaceholder.APPEARANCE), true, false)
        rows += IphoneRow.Line(SETTINGS_APPEARANCE_LINE, IphoneSentences.placeholder(IphonePlaceholder.APPEARANCE_LINE), IphoneLineLook.QUIET)
        for ((id, choice, words) in listOf(
            Triple(SETTINGS_APPEARANCE_AUTO, IphoneAppearance.AUTO, IphonePlaceholder.APPEARANCE_AUTO),
            Triple(SETTINGS_APPEARANCE_LIGHT, IphoneAppearance.LIGHT, IphonePlaceholder.APPEARANCE_LIGHT),
            Triple(SETTINGS_APPEARANCE_DARK, IphoneAppearance.DARK, IphonePlaceholder.APPEARANCE_DARK),
        )) {
            rows += form.choice(id, IphoneSentences.placeholder(words), null, choice == kept, true, segments = SETTINGS_APPEARANCE) { actions.chooseAppearance(choice) }
        }
        return rows
    }

    /** The section Vault backup's presses are enabled, as Android's: nothing is busy and no export is open. */
    internal fun backupEnabled(appBusy: Boolean, state: ContentState): Boolean = !appBusy && !state.busy && state.exporting == null && state.csvImport == null

    /**
     * Settings' section about the account's space on its server, as Android's card: its title, then the four meters in
     * Android's order (what it stores, its items, the shared vaults it owns, its open links), each a line of used and
     * limit as the freshest sync served them. The bytes are written as a size ([IphoneItemRows.sizeText]), the rest as
     * plain numbers; nothing is clamped, so a use above its limit or a limit of zero stands as served.
     */
    private fun storageRows(storage: AccountStorage): List<IphoneRow> {
        fun meter(id: String, words: IphonePlaceholder, m: StorageMeter, text: (Long) -> String) =
            IphoneRow.Line(id, IphoneText.ph(words, text(m.used), text(m.limit)), IphoneLineLook.PLAIN)
        val count: (Long) -> String = { it.toString() }
        return listOf(
            IphoneRow.Title(SETTINGS_STORAGE_TITLE, IphoneSentences.placeholder(IphonePlaceholder.STORAGE), true, false),
            meter(SETTINGS_STORAGE_BYTES, IphonePlaceholder.STORAGE_BYTES, storage.accountBytes, IphoneItemRows::sizeText),
            meter(SETTINGS_STORAGE_ITEMS, IphonePlaceholder.STORAGE_ITEMS, storage.items, count),
            meter(SETTINGS_STORAGE_SHARED_VAULTS, IphonePlaceholder.STORAGE_SHARED_VAULTS, storage.ownedSharedVaults, count),
            meter(SETTINGS_STORAGE_LINKS, IphonePlaceholder.STORAGE_LINKS, storage.openLinks, count),
        )
    }

    /** The system symbol that leads the words of the section Vault backup's backup press ([IphoneRow.Press.symbol]). */
    const val SYMBOL_EXPORT_BACKUP = "square.and.arrow.up"

    /**
     * A press of the section Vault backup: it asks the engine to open an export of [kind] ([IphoneActions.openExport]).
     * [symbol]: the system symbol that leads its words, null for none.
     */
    private fun exportPress(form: IphoneForm, id: String, words: IphonePlaceholder, style: IphonePressStyle, enabled: Boolean, kind: ExportKind, actions: IphoneActions, symbol: String? = null): IphoneRow =
        form.press(id, IphoneSentences.placeholder(words), null, style, enabled, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            actions.openExport(kind) { run.done() }
        }

    /** The account ID in groups of four, four groups a line, as Android writes it. */
    internal fun accountIdGroups(id: String): String = id.chunked(4).chunked(4).joinToString("\n") { it.joinToString(" ") }

    /**
     * The server's policy as Android's Settings says it: the auto-lock and the clipboard's windows, the line that the
     * policy was not read yet where it was not, then the shared code's line about caught logins kept sealed, as handed.
     */
    internal fun policyLines(p: ServerPolicy): List<IphoneText> = listOfNotNull(
        counted(p.autoLockSeconds.toLong(), IphonePlaceholder.POLICY_AUTO_LOCK, IphonePlaceholder.POLICY_AUTO_LOCK_ONE),
        counted(p.clipboardClearSeconds.toLong(), IphonePlaceholder.POLICY_CLIPBOARD, IphonePlaceholder.POLICY_CLIPBOARD_ONE),
        if (!p.known) IphoneSentences.placeholder(IphonePlaceholder.POLICY_NOT_READ) else null,
        p.capturesKeptLine?.let { IphoneSentences.line(it) },
    )

    /**
     * Import, the quiet press [id] led by its [symbol] in Settings' first section ([pagesRows]), drawn only where
     * something can be saved ([canAdd]) and enabled only while neither the engine nor the content is busy: the import's
     * first page stands over Settings inside its sheet ([IphoneActions.openImportSource], [IphoneImportRows.sourceRows]).
     * It asks the engine nothing.
     */
    private fun importPress(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        s: AppSnapshot,
        actions: IphoneActions,
        id: String,
        symbol: String,
    ): IphoneRow =
        form.press(id, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_CSV), null, IphonePressStyle.QUIET, !s.busy && !state.busy, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            model.trashSaidGoes()
            // The field's text is held by the engine's query while the page stands, as for an item's page; over Settings,
            // Settings' own press holds it already.
            if (!model.settingsOnShow()) run.setFlag(SEARCH_HELD, true)
            actions.openImportSource()
            run.done()
        }

    /**
     * Password health, the quiet press [id] led by its [symbol] in Settings' first section ([pagesRows]), enabled only
     * while neither the engine nor the content is busy: its page stands over Settings inside its sheet
     * ([IphoneActions.openHealth], [IphoneHealthRows]).
     */
    private fun healthPress(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        s: AppSnapshot,
        actions: IphoneActions,
        id: String,
        symbol: String,
    ): IphoneRow =
        form.press(id, IphoneSentences.placeholder(IphonePlaceholder.HEALTH), null, IphonePressStyle.QUIET, !s.busy && !state.busy, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            model.trashSaidGoes()
            // The field's text is held by the engine's query while the page stands, as for an item's page; over Settings,
            // Settings' own press holds it already.
            if (!model.settingsOnShow()) run.setFlag(SEARCH_HELD, true)
            actions.openHealth()
            run.done()
        }

    /**
     * Sync now and its sync mark in the list's bar, and the list's pull to sync. Both run the one sync now
     * ([IphoneActions.syncNow]) under the one id [SYNC_NOW], so one run is in flight for both, and both may start it
     * only while neither the engine nor the content is busy, no sync of the engine's own runs and no sync now runs.
     *
     * Sync now is a quiet press at the bar's trailing edge ([SYMBOL_SYNC_NOW]), drawn where it stands in the rows: before
     * every other trailing press of the list, so first of them. While a sync runs ([IphoneTrustModel.syncRuns]) the list
     * draws no Sync now and says it syncs ([IphoneForm.syncing]): Swift draws the sync mark in its place. The pull
     * ([IphoneForm.refresh]) stands always; one made while a sync runs waits for that one ([IphoneForm.pull]). A done sync
     * is said by the state's lines; one not done by the engine's message at the top of the list ([SYNC_NOW_SAID]).
     */
    private fun syncNowRows(form: IphoneForm, model: IphoneTrustModel, state: ContentState, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val enabled = !s.busy && !state.busy && !state.syncing && !model.syncNowRuns
        val action: (Map<String, String>, IphoneRun) -> Unit = { _, run ->
            actions.syncNow { run.done() }
        }
        val syncing = model.syncRuns
        form.syncing(syncing)
        if (!syncing) {
            rows += form.barPress(
                SYNC_NOW, IphoneSentences.placeholder(IphonePlaceholder.SYNC_NOW), IphonePressStyle.QUIET, enabled,
                IphonePressPlace.BAR_TRAILING, SYMBOL_SYNC_NOW, action,
            )
        }
        form.refresh(SYNC_NOW, enabled, action)
        return rows
    }

    /**
     * The Trash's quiet press [id] led by its [symbol] in Settings' first section ([pagesRows]), enabled only while the
     * engine is not busy: the engine reads the Trash ([IphoneActions.openTrash]), whose page stands over Settings inside
     * its sheet. Where its last open did not open it, the engine's message is said directly after it in the error look
     * ([IphoneTrustModel.trashSaid]), under [said]; the vault's list never draws that line.
     */
    private fun trashPress(
        form: IphoneForm,
        model: IphoneTrustModel,
        s: AppSnapshot,
        actions: IphoneActions,
        id: String,
        said: String,
        symbol: String,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.press(id, IphoneSentences.placeholder(IphonePlaceholder.TRASH), null, IphonePressStyle.QUIET, !s.busy, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            actions.openTrash { run.done() }
        }
        model.trashSaid?.let { rows += IphoneRow.Line(said, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        return rows
    }

    /**
     * Settings' first section, right after its title: a quiet press for each of the Sharing page, Password health, the
     * Trash and, only where something can be saved ([canAdd]), the import's first page, each under its page's words and
     * led by its symbol, then the gap that closes the section. Each opens its page over Settings, inside Settings' sheet;
     * that page's own way back brings Settings again. This section is those pages' one road: the vault's list draws no
     * press for any of them.
     */
    private fun pagesRows(form: IphoneForm, model: IphoneTrustModel, state: ContentState, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += sharingPress(form, model, state, s, actions, SETTINGS_PAGES_SHARING, SYMBOL_PAGES_SHARING)
        rows += healthPress(form, model, state, s, actions, SETTINGS_PAGES_HEALTH, SYMBOL_PAGES_HEALTH)
        rows += trashPress(form, model, s, actions, SETTINGS_PAGES_TRASH, SETTINGS_PAGES_TRASH_SAID, SYMBOL_PAGES_TRASH)
        if (canAdd(state)) rows += importPress(form, model, state, s, actions, SETTINGS_PAGES_IMPORT, SYMBOL_PAGES_IMPORT)
        rows += IphoneRow.Gap(SETTINGS_PAGES_GAP)
        return rows
    }

    /**
     * The Trash's page, as Android's: a way back that closes it ([IphoneActions.closeTrash]), enabled only while the engine
     * is not busy; its title; the engine's explanation, quiet; then the empty diamond and the entry of an empty vault where nothing is listed,
     * else each deleted item in the state's order ([trashItemRows]). The engine's message of a restore or a delete forever
     * that was not done stands after the explanation in the error look ([IphoneTrustModel.trashPageSaid]).
     */
    private fun trashRows(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        trash: List<TrashItemView>,
        s: AppSnapshot,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // While a restore or a delete forever of the page runs, nothing else of the page can be pressed.
        val acting = model.trashActs
        rows += form.back(TRASH_BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), !s.busy && !acting) { actions.closeTrash() }
        rows += IphoneRow.Title(TRASH_TITLE, IphoneSentences.placeholder(IphonePlaceholder.TRASH), false, false)
        rows += IphoneRow.Line(TRASH_EXPLANATION_LINE, IphoneText.Plain(TRASH_EXPLANATION), IphoneLineLook.QUIET)
        model.trashPageSaid?.let { rows += IphoneRow.Line(TRASH_SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        if (trash.isEmpty()) {
            rows += IphoneRow.Mark("$TRASH_EMPTY.mark", IphoneMarkVariant.EMPTY)
            rows += IphoneRow.Line(TRASH_EMPTY, IphoneSentences.placeholder(IphonePlaceholder.VAULT_EMPTY), IphoneLineLook.QUIET)
        } else {
            val opening = model.trashOpeningOnShow()
            val step = model.trashPurgeAsked
            // As the list's New menu: only where something can be saved, and while nothing is busy.
            val enabled = opening != null && canAdd(state) && !state.busy && !s.busy && !acting
            val asked = opening ?: Any()
            for (t in trash) rows += trashItemRows(form, t, asked, step == t.itemId, enabled, actions)
        }
        return rows
    }

    /**
     * One deleted item, its id in every id: one entry ([IphoneForm.menuEntry]) of its name (or that it is not read yet,
     * or that no version of it can be read), its detail and vault as its second line where either is known, its kind as
     * its tile, and its menu, as Android's: Restore where its view allows it ([IphoneActions.restoreFromTrash]), and
     * Delete forever, marked destructive, where its view allows it ([IphoneActions.askPurgeFromTrash]); then when it was
     * deleted; and, quiet, that it is view only where it cannot be deleted for good. While its second step stands
     * ([stepping]), Delete forever is left out of the menu and the step is drawn over the page as the system's alert,
     * titled with the item's name as its entry is: its yes, the press that deletes it forever
     * ([IphoneActions.purgeFromTrash]), and its back ([IphoneActions.keepInTrash]). Every press of [opening], enabled
     * only where [enabled].
     */
    private fun trashItemRows(form: IphoneForm, t: TrashItemView, opening: Any, stepping: Boolean, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val id = "$TRASH.${t.itemId}"
        val rows = ArrayList<IphoneRow>()
        val name = t.name?.let { IphoneText.Plain(it) } ?: IphoneSentences.placeholder(
            if (t.notReadYet) IphonePlaceholder.TRASH_NOT_READ_YET else IphonePlaceholder.TRASH_UNREADABLE,
        )
        val at = "$id.name"
        val menu = ArrayList<IphoneRow.Press>()
        if (t.canRestore) {
            menu += form.menuPress(at, t.itemId, "$id.restore", IphoneSentences.placeholder(IphonePlaceholder.TRASH_RESTORE), false, enabled, emptyList()) { _, run ->
                actions.restoreFromTrash(t.itemId, opening) { run.done() }
            }
        }
        if (t.canPurge && !stepping) {
            menu += form.menuPress(at, t.itemId, "$id.purge", IphoneSentences.placeholder(IphonePlaceholder.TRASH_PURGE), true, enabled, emptyList()) { _, run ->
                actions.askPurgeFromTrash(t.itemId, opening)
                run.done()
            }
        }
        // One entry of the item: its name, its detail and vault as its second line, its kind as its tile, its presses as
        // its menu.
        val detail = listOfNotNull(t.detail, t.vault).takeIf { it.isNotEmpty() }?.let { IphoneText.Plain(it.joinToString(PARTS)) }
        rows += form.many(at, listOf(form.menuEntry(at, t.itemId, name, detail, IphoneEntryKind.of(t.type), menu = menu)))
        rows += IphoneRow.Moment("$id.deleted", IphoneText.ph(IphonePlaceholder.TRASH_DELETED_ON, ""), t.deletedAtMs)
        if (!t.canPurge) rows += IphoneRow.Line("$id.viewOnly", IphoneSentences.placeholder(IphonePlaceholder.ITEM_VIEW_ONLY), IphoneLineLook.QUIET)
        if (!t.canPurge || !stepping) return rows
        val back = form.press("$id.purge.back", IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.keepInTrash(t.itemId)
            run.done()
        }
        val yes = form.press("$id.purge.confirm", IphoneSentences.placeholder(IphonePlaceholder.TRASH_PURGE_CONFIRM), null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
            actions.purgeFromTrash(t.itemId, opening) { run.done() }
        }
        rows += IphoneRow.Ask("$id.purge.ask", name, emptyList(), yes, back, true)
        return rows
    }

    /**
     * The logins autofill captured and could not save by themselves ([ContentState.pendingSaves]), after the items and the
     * logins saved by themselves ([appliedSaveRows]) as Android places them; nothing while none is listed or the list is
     * not on show ([opening] null). The group's title; then per login, the list's mark
     * ([IphoneTrustModel.pendingListMark], taken at every build, also while the group stands empty or hidden) and its
     * position in every id, so that a press kept from an older list finds no press of any login: the host and the
     * username as labels ([loginName]); the
     * detail, quiet; the login it would replace; that the page was not secure, in the error look; the reason; the shown
     * password ([IphoneTrustModel.pendingSaveShown], by the login's id); Show its password while it is not shown
     * ([IphoneActions.showPendingSavePassword]), enabled while no save or discard runs, busy or not, since it only reads;
     * Save it ([IphoneActions.confirmPendingSave]), enabled only where something can be saved ([canAdd]); and Don't save
     * it ([IphoneActions.discardPendingSave]). Every press is of [opening]; Save it and Don't save it are enabled only
     * while neither the engine nor the content is busy and no save or discard runs.
     */
    private fun pendingSaveRows(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        opening: Any?,
        s: AppSnapshot,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val pending = state.pendingSaves
        val mark = model.pendingListMark(pending.map { it.id })
        if (pending.isEmpty() || opening == null) return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(PENDING_TITLE, IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVES), true, false)
        val reads = !model.pendingSaveActs
        val free = !s.busy && !state.busy && reads
        pending.forEachIndexed { i, p ->
            val id = "$PENDING.$mark.$i"
            rows += IphoneRow.Line("$id.name", IphoneText.Plain(loginName(p.host, p.username)), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line("$id.detail", IphoneText.Plain(p.detail), IphoneLineLook.QUIET)
            p.replaces?.let {
                rows += IphoneRow.Line("$id.replaces", IphoneText.ph(IphonePlaceholder.PENDING_SAVE_REPLACES, ItemText.label(it)), IphoneLineLook.QUIET)
            }
            if (p.plainHttp) rows += IphoneRow.Line("$id.http", IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVE_HTTP), IphoneLineLook.ERROR)
            p.reason?.let { rows += IphoneRow.Line("$id.reason", IphoneText.Plain(it), IphoneLineLook.QUIET) }
            val shownWord = model.pendingSaveShown(p.id, opening)
            if (shownWord != null) {
                rows += IphoneRow.Line("$id.shown", IphoneText.Plain(shownWord), IphoneLineLook.MONO)
            } else {
                rows += form.press("$id.show", IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVE_SHOW), null, IphonePressStyle.QUIET, reads, false, emptyList()) { _, run ->
                    actions.showPendingSavePassword(p.id, opening)
                    run.done()
                }
            }
            rows += form.press("$id.save", IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVE_SAVE), null, IphonePressStyle.QUIET, free && canAdd(state), false, emptyList()) { _, run ->
                actions.confirmPendingSave(p.id, opening) { run.done() }
            }
            rows += form.press("$id.discard", IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVE_DISCARD), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.discardPendingSave(p.id, opening) { run.done() }
            }
        }
        return rows
    }

    /**
     * The logins autofill saved by themselves at unlock ([ContentState.appliedSaves]), before the logins to check as
     * Android places them; nothing while none is listed or the list is not on show ([opening] null). The group's title;
     * then per login, the list's mark ([IphoneTrustModel.appliedListMark], taken at every build, also while the group
     * stands empty or hidden) and its position in every id, so that a press kept from an older list finds no press of
     * any login: the host and the username as labels ([loginName]); the login whose
     * password it replaced, quiet; that the page was not secure, quiet as on Android; and Undo
     * ([IphoneActions.undoAppliedSave]); after the last login, Undo all ([IphoneActions.undoAllAppliedSaves]) and Done
     * ([IphoneActions.dismissAppliedSaves]). Every press is of [opening] and enabled only while neither the engine nor the
     * content is busy and no save, discard or undo of the list runs.
     */
    private fun appliedSaveRows(
        form: IphoneForm,
        model: IphoneTrustModel,
        state: ContentState,
        opening: Any?,
        s: AppSnapshot,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val applied = state.appliedSaves
        val mark = model.appliedListMark(applied.map { it.id })
        if (applied.isEmpty() || opening == null) return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(APPLIED_TITLE, IphoneSentences.placeholder(IphonePlaceholder.APPLIED_SAVES), true, false)
        val free = !s.busy && !state.busy && !model.pendingSaveActs
        applied.forEachIndexed { i, a ->
            val id = "$APPLIED.$mark.$i"
            rows += IphoneRow.Line("$id.name", IphoneText.Plain(loginName(a.host, a.username)), IphoneLineLook.PLAIN)
            a.replaced?.let {
                rows += IphoneRow.Line("$id.replaced", IphoneText.ph(IphonePlaceholder.APPLIED_SAVE_REPLACED, ItemText.label(it)), IphoneLineLook.QUIET)
            }
            if (a.plainHttp) rows += IphoneRow.Line("$id.http", IphoneSentences.placeholder(IphonePlaceholder.PENDING_SAVE_HTTP), IphoneLineLook.QUIET)
            rows += form.press("$id.undo", IphoneSentences.placeholder(IphonePlaceholder.APPLIED_SAVE_UNDO), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.undoAppliedSave(a.id, opening) { run.done() }
            }
        }
        rows += form.press("$APPLIED.$mark.undoAll", IphoneSentences.placeholder(IphonePlaceholder.APPLIED_SAVES_UNDO_ALL), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.undoAllAppliedSaves(opening) { run.done() }
        }
        rows += form.press("$APPLIED.$mark.done", IphoneSentences.placeholder(IphonePlaceholder.APPLIED_SAVES_DISMISS), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.dismissAppliedSaves(opening) { run.done() }
        }
        return rows
    }

    /**
     * The one line that says the engine's message of a save, a discard or an undo of the list that was not done, in the
     * error look ([IphoneTrustModel.pendingSaid]), above both groups of autofill's logins as Android says it; nothing
     * while neither group is drawn.
     */
    private fun savesSaidRows(model: IphoneTrustModel, state: ContentState, opening: Any?): List<IphoneRow> {
        if (opening == null || (state.appliedSaves.isEmpty() && state.pendingSaves.isEmpty())) return emptyList()
        val said = model.pendingSaid(opening) ?: return emptyList()
        return listOf(IphoneRow.Line(PENDING_SAID, IphoneText.Plain(said), IphoneLineLook.ERROR))
    }

    /**
     * The copies of vaults no longer shared with this account that this device keeps for a while ([ContentState.held]),
     * after the items as Android places them, directly before Sync now; nothing while none is held or the bare list is not
     * the page on show ([IphoneTrustModel.heldListOnShow], the one gate the presses' acts read too). The title; the
     * engine's message of the last copy or removal that was not done, in the error look
     * ([IphoneTrustModel.heldSaid]); while a copy runs, how far it got. Per copy, every id by the copy's own vault id: its
     * name, its line and the count of its items; then either Copy its items to your personal vault (only for a readable
     * copy where something can be added) and Remove from this device, each of which asks first, or, while the question
     * stands for this copy, the question's line, Back and its yes. While a copy of the list runs every press is off.
     */
    private fun heldRows(form: IphoneForm, model: IphoneTrustModel, state: ContentState, actions: IphoneActions): List<IphoneRow> {
        if (state.held.isEmpty() || model.heldListOnShow() == null) return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$HELD.title", IphoneSentences.placeholder(IphonePlaceholder.RECENTLY_REMOVED), true, false)
        model.heldSaid()?.let { rows += IphoneRow.Line("$HELD.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        state.copying?.let {
            rows += IphoneRow.Line("$HELD.copying", IphoneText.ph(IphonePlaceholder.COPYING, it.done.toString(), it.total.toString()), IphoneLineLook.QUIET)
        }
        val free = !model.heldCopyRuns
        for (h in state.held) {
            val vaultId = h.vaultId
            val at = "$HELD.${IphoneImportRows.idPart(vaultId)}"
            rows += IphoneRow.Line("$at.name", IphoneText.Plain(ItemText.label(h.name).ifEmpty { HELD_NO_NAME }), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line("$at.line", IphoneText.Plain(h.line), IphoneLineLook.QUIET)
            rows += IphoneRow.Line("$at.count", IphoneText.ph(IphonePlaceholder.HELD_ITEM_COUNT, h.itemCount.toString()), IphoneLineLook.QUIET)
            val asked = model.heldAsked(vaultId)
            if (asked != null) {
                val lost = h.lostWithCopy
                val ask = if (asked) IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY) else IphoneSharingRows.removeQuestion(lost)
                rows += IphoneRow.Line("$at.ask.line", ask, IphoneLineLook.PLAIN)
                rows += form.press("$at.ask.back", IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                    actions.backFromHeldVaultAsk(vaultId)
                    run.done()
                }
                if (asked) {
                    val enabled = free && canAdd(state) && !state.busy
                    rows += form.press("$at.ask.yes", IphoneSentences.placeholder(IphonePlaceholder.HELD_COPY_TO_PERSONAL), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                        actions.saveHeldVaultItems(vaultId) { run.done() }
                    }
                } else {
                    rows += form.press(IphoneSharingRows.removeYesId("$at.ask", lost), IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE), null, IphonePressStyle.DANGER, free, false, emptyList()) { _, run ->
                        actions.removeHeldVaultCopy(vaultId, lost)
                        run.done()
                    }
                }
                continue
            }
            if (h.readable && canAdd(state)) {
                rows += form.press("$at.copy", IphoneSentences.placeholder(IphonePlaceholder.HELD_COPY_TO_PERSONAL), null, IphonePressStyle.QUIET, free && !state.busy, false, emptyList()) { _, run ->
                    actions.askHeldVaultSave(vaultId)
                    run.done()
                }
            }
            rows += form.press("$at.remove", IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE), null, IphonePressStyle.QUIET, free && !state.busy, false, emptyList()) { _, run ->
                actions.askHeldVaultRemove(vaultId)
                run.done()
            }
        }
        return rows
    }

    /** A login's host and, with a username, the username, both as labels, joined as Android joins them. */
    private fun loginName(host: String, username: String): String =
        ItemText.label(host) + (if (username.isEmpty()) "" else "  ·  " + ItemText.label(username))

    /**
     * The quick-unlock question in front of the list, next after the list's title, while the model holds it there
     * ([IphoneTrustModel.quickFrontOnList], with [aboveFree] saying that nothing else stands above the list): one question
     * drawn in place, naming the biometric the phone said ([quickFrontQuestion]), the quiet line that Settings changes it
     * any time, Turn on ([IphoneActions.turnOnQuickUnlockInFront]) and Not now ([IphoneActions.quickUnlockNotNowInFront]),
     * both drawn off while an ask of quick unlock is awaited or the engine or the content is busy
     * ([IphoneTrustModel.quickFrontFree]). Once the question went, what its Turn on answered is said in its place, in the
     * error look, until the next thing the person asks.
     */
    private fun quickFrontRows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, aboveFree: Boolean, actions: IphoneActions): List<IphoneRow> {
        if (!model.quickFrontOnList(s, aboveFree)) {
            val said = model.saidIn(s, SaidSection.QUICK_UNLOCK_FRONT)?.let { IphoneSentences.said(it) } ?: return emptyList()
            return listOf(IphoneRow.Line(QUICK_FRONT_SAID, said, IphoneLineLook.ERROR))
        }
        val free = model.quickFrontFree()
        val yes = form.press(QUICK_FRONT_YES, IphoneSentences.placeholder(IphonePlaceholder.TURN_ON), null, IphonePressStyle.MAIN, free, false, emptyList()) { _, run ->
            actions.turnOnQuickUnlockInFront { run.done() }
        }
        val no = form.press(QUICK_FRONT_NO, IphoneSentences.placeholder(IphonePlaceholder.NOT_NOW), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.quickUnlockNotNowInFront()
            run.done()
        }
        val body = listOf(IphoneRow.Line(QUICK_FRONT_LATER, IphoneSentences.placeholder(IphonePlaceholder.QUICK_UNLOCK_FRONT_LATER), IphoneLineLook.QUIET))
        return listOf(IphoneRow.Ask(QUICK_FRONT, IphoneSentences.placeholder(quickFrontQuestion(model.quickUnlockKind)), body, yes, no, false))
    }

    /**
     * The question in front of the list for the biometric [kind] the phone said, which Settings' offer asks too
     * ([IphoneQuickUnlockRows.card]); where it said none, the one naming no kind.
     */
    internal fun quickFrontQuestion(kind: IphoneBiometryKind): IphonePlaceholder = when (kind) {
        IphoneBiometryKind.FACE_ID -> IphonePlaceholder.QUICK_UNLOCK_FRONT_FACE_ID
        IphoneBiometryKind.TOUCH_ID -> IphonePlaceholder.QUICK_UNLOCK_FRONT_TOUCH_ID
        IphoneBiometryKind.UNKNOWN -> IphonePlaceholder.QUICK_UNLOCK_OFFER
    }

    /**
     * What needs the person above the search, in the phone's order: the server's card ([cardRows], its presses drawn as
     * [presses] says, for the content's state [handed] and the card [read] at the list read, whose presses act only on
     * that card); the line of a stopped server ([stoppedLine]); the lines of a copy stopped at a jump of the server's change counter, where
     * [restoredStopSaid] holds; the line of a link this account could not use, with the quiet press that puts it away
     * ([IphoneActions.dismissLinkNotUsed]), enabled only while the engine is not busy; the card of a kit due after a
     * server's move ([kitAfterMoveRows]) and the offers to finish unfinished moves, in the snapshot's order
     * ([unfinishedMoveRows]), as Android draws them there; the notices of moves stored outside them ([moveStoredRows]),
     * the notes of moves ([moveNoteRows]) and the notices of changes that waited ([waitingNoticeRows]); and the section
     * of prompts ([promptRows]).
     */
    private fun above(
        form: IphoneForm,
        model: IphoneTrustModel,
        s: AppSnapshot,
        actions: IphoneActions,
        presses: CardPresses,
        handed: ContentState?,
        read: InstanceCardState?,
    ): List<IphoneRow> {
        val a = s.account ?: return emptyList()
        val instance = s.instance
        val card = instance?.card
        val rows = ArrayList<IphoneRow>()
        if (instance != null) rows += cardRows(form, model, instance, s, actions, presses, handed, read)
        stoppedLine(model, s, a)?.let { rows += IphoneRow.Line(STOPPED, it, IphoneLineLook.ERROR) }
        if (restoredStopSaid(a.serverStopped, a.signedOutByServer, card)) {
            a.restoredStop.forEachIndexed { i, line -> rows += IphoneRow.Line("$RESTORED.$i", IphoneSentences.line(line), IphoneLineLook.ERROR) }
        }
        a.inviteNotUsed?.let { line ->
            rows += IphoneRow.Line(LINK_NOT_USED, IphoneSentences.line(line), IphoneLineLook.PLAIN)
            // The id holds a mark of this notice, so that a press read for one notice finds no row once another stands.
            val id = LINK_NOT_USED_DISMISS + "." + line.key.name + "." + line.hashCode()
            rows += form.press(id, IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, !s.busy, false, emptyList()) { _, run ->
                model.trashSaidGoes()
                actions.dismissLinkNotUsed(line)
                run.done()
            }
        }
        // The notices' presses are drawn off where their acts would act on nothing: no content handed, or (for an undo and a
        // copy) another undo or copy that runs.
        val acts = model.aboveNoticesAct
        val free = acts && !model.noticeActRuns
        a.kitAfterMove?.let { rows += kitAfterMoveRows(form, model, it, s, actions, acts) }
        if (a.unfinishedMoves.isNotEmpty()) {
            val finishFree = model.unfinishedMoveFree()
            for (move in a.unfinishedMoves) rows += unfinishedMoveRows(form, move, s, actions, acts, finishFree)
        }
        for (n in a.movesStoredOutside) rows += moveStoredRows(form, model, n, s, actions, acts, free)
        for (note in a.moveNotes) rows += moveNoteRows(form, note, s, actions, acts)
        for (n in a.waitingNotices) rows += waitingNoticeRows(form, model, n, s, actions, acts, free)
        rows += promptRows(form, model, a, actions)
        return rows
    }

    /**
     * The card of a recovery kit due after a server's move, as Android draws it above every page: its title, small; the
     * server as the sign-in names it ([IphoneEntryRows.instanceRows]); Make a new kit in the second look, which leads to
     * Settings' card Recovery ([IphoneActions.openKitAfterMove]), where the kit is made with the master password typed
     * there, so no field stands here; and Later, quiet ([IphoneActions.kitAfterMoveLater]), which the engine keeps until the
     * next unlock. Make a new kit is enabled by the look its act takes at the tap ([IphoneTrustModel.kitAfterMoveFree]);
     * Later wherever the notices act and the engine is not busy. Every id is the card's own: one card stands at a time.
     */
    private fun kitAfterMoveRows(
        form: IphoneForm,
        model: IphoneTrustModel,
        prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt,
        s: AppSnapshot,
        actions: IphoneActions,
        acts: Boolean,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$KIT_AFTER_MOVE.title", IphoneSentences.placeholder(IphonePlaceholder.KIT_AFTER_MOVE), true, false)
        rows += IphoneEntryRows.instanceRows(KIT_AFTER_MOVE, prompt.instance)
        rows += form.press("$KIT_AFTER_MOVE.make", IphoneSentences.placeholder(IphonePlaceholder.KIT_AFTER_MOVE_MAKE), null, IphonePressStyle.SECOND, model.kitAfterMoveFree(prompt), false, emptyList()) { _, run ->
            actions.openKitAfterMove(prompt) { run.done() }
        }
        rows += form.press("$KIT_AFTER_MOVE.later", IphoneSentences.placeholder(IphonePlaceholder.LATER), null, IphonePressStyle.QUIET, acts && !s.busy, false, emptyList()) { _, run ->
            actions.kitAfterMoveLater(prompt)
            run.done()
        }
        return rows
    }

    /**
     * The offer to finish an unfinished move of a vault, as Android draws it above every page: the shared code's own line
     * in the error look; Finish in the second look, which opens the move's page for that move's vault
     * ([IphoneActions.finishUnfinishedMove]), enabled by [finishFree]; and Later, quiet ([IphoneActions.unfinishedMoveLater]),
     * enabled wherever the notices act and the engine is not busy. The ids carry the move's own number
     * ([IphoneActions.unfinishedMoveNumber]), never a vault's id or name.
     */
    private fun unfinishedMoveRows(
        form: IphoneForm,
        move: io.silencelen.andvari.core.app.UnfinishedVaultMove,
        s: AppSnapshot,
        actions: IphoneActions,
        acts: Boolean,
        finishFree: Boolean,
    ): List<IphoneRow> {
        val n = actions.unfinishedMoveNumber(move)
        val at = "$UNFINISHED_MOVE.$n"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.line", IphoneSentences.line(move.line), IphoneLineLook.ERROR)
        rows += form.press("$at.finish", IphoneSentences.placeholder(IphonePlaceholder.MOVE_FINISH), null, IphonePressStyle.SECOND, finishFree, false, emptyList()) { _, run ->
            actions.finishUnfinishedMove(n) { run.done() }
        }
        rows += form.press("$at.later", IphoneSentences.placeholder(IphonePlaceholder.LATER), null, IphonePressStyle.QUIET, acts && !s.busy, false, emptyList()) { _, run ->
            actions.unfinishedMoveLater(n)
            run.done()
        }
        return rows
    }

    /**
     * The prompts that wait for the person's answer, as Android draws them on its account page: only while one stands,
     * one title, then each prompt in the snapshot's order, an offered vault
     * as [IphoneSharingRows.incomingRows] draws it, a changed key as [keyChangedRows] draws it, a recovery request as
     * [recoveryRequestRows] draws it, and a changed recovery key and Keep that as [recoveryKeyChangedRows] and
     * [keepOperatorRows] draw them, a list of people as [peopleListRows] draws it, and a person another device made as
     * [personRows] draws it, and a connection whose answer was not posted as [connectionRows] draws it, and the prompt to
     * finish a server's setup as its one line with no press, as Android draws it (that setup is finished on a computer),
     * its id the prompt's place among such prompts. Built in [above], so
     * the section stands on the vault's list and on every page of the open vault, the Sharing page among them, and on no
     * page of the account that hides those pages. Every press is enabled by the look its act takes at the tap: an
     * offered vault's by the one look of the section's answers ([IphoneTrustModel.promptsFree]), a changed key's by that
     * look with no warning before a share standing ([IphoneTrustModel.keyChangedFree]).
     */
    private fun promptRows(form: IphoneForm, model: IphoneTrustModel, a: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val drawn = a.prompts
        if (drawn.isEmpty()) return emptyList()
        val free = model.promptsFree()
        val keyFree = model.keyChangedFree()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(PROMPTS_TITLE, IphoneSentences.placeholder(IphonePlaceholder.PROMPTS), true, false)
        var setups = 0
        for (p in drawn) {
            when (p) {
                is AccountPrompt.IncomingVault -> rows += IphoneSharingRows.incomingRows(form, p, free, actions)
                is AccountPrompt.KeyChanged -> rows += keyChangedRows(form, model, p, keyFree, actions)
                is AccountPrompt.RecoveryRequest -> rows += recoveryRequestRows(form, model, p, actions)
                is AccountPrompt.RecoveryKeyChanged -> rows += recoveryKeyChangedRows(form, model, p, actions)
                is AccountPrompt.KeepOperatorRecovery -> rows += keepOperatorRows(form, model, p, actions)
                is AccountPrompt.PeopleList -> rows += peopleListRows(form, model, p, actions)
                is AccountPrompt.NewPerson -> rows += personRows(form, model, p, actions)
                is AccountPrompt.ConnectionNotMade -> rows += connectionRows(form, model, p, actions)
                is AccountPrompt.FinishServerSetup -> rows += IphoneRow.Line("$FINISH_SETUP_PROMPT.${setups++}", IphoneText.of(p.label), IphoneLineLook.PLAIN)
            }
        }
        return rows
    }

    /**
     * A person another of the account's devices made, asked here as Use on this device, as Android draws this prompt: the
     * engine's own line (the device that made the contact where it can be named, and the person's label, each as one
     * safe line); the refusal of the last Use of this very object in the error look ([IphoneTrustModel.personPromptSaid]);
     * the approved hint, quiet; Use on this device in the second look ([IphoneActions.useOnThisDevice]) and Don't use,
     * quiet ([IphoneActions.dontUseOnThisDevice]). Both presses are enabled by the look their acts take at the tap
     * ([IphoneTrustModel.personPromptFree]). The ids carry the object's own number ([IphoneActions.personPromptNumber]),
     * never an account's id, a label or a device's name.
     */
    private fun personRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.NewPerson, actions: IphoneActions): List<IphoneRow> {
        val at = "$PERSON_PROMPT.${actions.personPromptNumber(p)}"
        val free = model.personPromptFree(p)
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.line", IphoneSharingRows.line(p.line), IphoneLineLook.PLAIN)
        model.personPromptSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        rows += IphoneRow.Line("$at.hint", IphoneText.Plain(IphoneApproved.PERSON_FROM_OTHER_DEVICE_HINT), IphoneLineLook.QUIET)
        rows += form.press("$at.use", IphoneText.Plain(IphoneApproved.PERSON_USE_ON_THIS_DEVICE), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.useOnThisDevice(p) { run.done() }
        }
        rows += form.press("$at.dontUse", IphoneText.Plain(IphoneApproved.PERSON_DONT_USE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.dontUseOnThisDevice(p) { run.done() }
        }
        return rows
    }

    /**
     * A connection this account was made for whose answer could not be posted, as Android draws this prompt: its line
     * (by whether the answer can be sent again, with the person as one safe line; its words have no place for why);
     * what the last Try again of this very object answered, in the error look ([IphoneTrustModel.connectionPromptSaid]);
     * Try again in the second look, only where the answer can be sent again ([IphoneActions.retryConnection], which asks
     * the name first where this phone keeps none); and the quiet press that drops it ([IphoneActions.dropConnection]).
     * Both presses are enabled by the look their acts take at the tap ([IphoneTrustModel.connectionPromptFree]). The ids
     * carry the object's own number ([IphoneActions.connectionPromptNumber]), never the person's name.
     */
    private fun connectionRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.ConnectionNotMade, actions: IphoneActions): List<IphoneRow> {
        val at = "$CONNECTION_PROMPT.${actions.connectionPromptNumber(p)}"
        val free = model.connectionPromptFree(p)
        val rows = ArrayList<IphoneRow>()
        val line = if (p.canRetry) IphonePlaceholder.CONNECTION_NOT_MADE_RETRY else IphonePlaceholder.CONNECTION_NOT_MADE
        rows += IphoneRow.Line("$at.line", IphoneText.ph(line, ItemText.label(p.from)), IphoneLineLook.PLAIN)
        model.connectionPromptSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        if (p.canRetry) {
            rows += form.press("$at.tryAgain", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.retryConnection(p) { run.done() }
            }
        }
        rows += form.press("$at.drop", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.dropConnection(p) { run.done() }
        }
        return rows
    }

    /**
     * The people this account connected with on another device, offered at one tap, as Android draws this prompt: its
     * title line and its body; the refusal of the last Use to this very object in the error look
     * ([IphoneTrustModel.peopleListSaid]); one tick row per person in the list's order with the person's label as one
     * safe line, ticked as the model keeps the ticks of that object ([IphoneTrustModel.peopleTicked]: every person at
     * first); then Use these on this device in the second look ([IphoneActions.usePeople]), on only while a person is
     * ticked, and Later, quiet ([IphoneActions.peopleLater]). Ticks and presses are enabled by the look their acts take
     * at the tap ([IphoneTrustModel.peopleListFree]); a tick the row holds is handed to the model only then
     * ([IphoneTrustModel.peopleTick]). The ids carry the object's own number ([IphoneActions.peopleListNumber]) and each
     * person's place in the list, never an account's id or a label.
     */
    private fun peopleListRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.PeopleList, actions: IphoneActions): List<IphoneRow> {
        val at = "$PEOPLE_PROMPT.${actions.peopleListNumber(p)}"
        val free = model.peopleListFree(p)
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.title", IphoneSentences.key(CopyKey.PEOPLE_TITLE), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line("$at.body", IphoneSentences.key(p.body), IphoneLineLook.PLAIN)
        model.peopleListSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        p.people.forEachIndexed { place, person ->
            val tick = form.tickRow("$at.$place.tick", IphoneText.Plain(ItemText.label(person.label)), free, model.peopleTicked(p, place))
            if (free) model.peopleTick(p, place, tick.on)
            rows += tick
        }
        val any = p.people.indices.any { model.peopleTicked(p, it) }
        rows += form.press("$at.use", IphoneSentences.key(CopyKey.PEOPLE_USE), null, IphonePressStyle.SECOND, free && any, false, emptyList()) { _, run ->
            actions.usePeople(p) { run.done() }
        }
        rows += form.press("$at.later", IphoneSentences.key(CopyKey.PEOPLE_LATER), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.peopleLater(p) { run.done() }
        }
        return rows
    }

    /**
     * The server's recovery key changed with nothing signed by the old key to cover it, as Android draws this prompt: its
     * title and its body; on a stopped copy the stopped line; the refusal of the last answer to this very object in the
     * error look ([IphoneTrustModel.operatorPromptSaid]); then, only where the copy is not stopped, the master password
     * field (Settings' card Recovery puts nothing above its own), Turn off in the main look and Keep
     * ([IphoneActions.answerRecoveryKeyChanged], keep false and true), each sending that field and drawn off by the form
     * while it is empty; and Later, quiet, which sends nothing ([IphoneActions.recoveryKeyChangedLater]). The field is
     * emptied when the work of either press ends, whatever its end. The ids carry the object's own number
     * ([IphoneActions.operatorPromptNumber]) and never the server's name or address, so a text typed under one object
     * never counts under another.
     */
    private fun recoveryKeyChangedRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.RecoveryKeyChanged, actions: IphoneActions): List<IphoneRow> {
        val at = "$RECOVERY_KEY_PROMPT.${actions.operatorPromptNumber(p)}"
        val free = model.recoveryPromptFree()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$at.title", IphoneSentences.line(p.title), true, false)
        rows += IphoneRow.Line("$at.body", IphoneSentences.key(p.body), IphoneLineLook.PLAIN)
        p.stoppedLine?.let { rows += IphoneRow.Line("$at.stopped", IphoneSentences.key(it), IphoneLineLook.PLAIN) }
        model.operatorPromptSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        if (p.stoppedLine == null) {
            val field = "$at.field"
            val sent = listOf(field)
            rows += operatorField(form, field)
            rows += form.press("$at.turnOff", IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_TURN_OFF), null, IphonePressStyle.MAIN, free, false, sent) { texts, run ->
                actions.answerRecoveryKeyChanged(p, false, texts[field].orEmpty()) { run.answered(sent) }
            }
            rows += form.press("$at.keep", IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_KEEP), null, IphonePressStyle.SECOND, free, false, sent) { texts, run ->
                actions.answerRecoveryKeyChanged(p, true, texts[field].orEmpty()) { run.answered(sent) }
            }
        }
        rows += form.press("$at.later", IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_LATER), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.recoveryKeyChangedLater(p) { run.done() }
        }
        return rows
    }

    /**
     * The account's record lets the operator restore it and this device has no record that the person chose that here,
     * as Android draws this question: the question; on a stopped copy the stopped line; the refusal of the last answer
     * to this very object in the error look ([IphoneTrustModel.operatorPromptSaid]); Not now in the main look, which
     * sends nothing ([IphoneActions.keepOperatorRecoveryNotNow]); then, only where the copy is not stopped, the master
     * password field, Keep and a quiet Turn off ([IphoneActions.answerKeepOperatorRecovery], keep true and false), each
     * sending that field, drawn off by the form while it is empty and emptying it when its work ends. The ids carry the
     * object's own number ([IphoneActions.operatorPromptNumber]).
     */
    private fun keepOperatorRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.KeepOperatorRecovery, actions: IphoneActions): List<IphoneRow> {
        val at = "$KEEP_OPERATOR_PROMPT.${actions.operatorPromptNumber(p)}"
        val free = model.recoveryPromptFree()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.question", IphoneSentences.line(p.question), IphoneLineLook.PLAIN)
        p.stoppedLine?.let { rows += IphoneRow.Line("$at.stopped", IphoneSentences.key(it), IphoneLineLook.PLAIN) }
        model.operatorPromptSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        rows += form.press("$at.notNow", IphoneSentences.key(CopyKey.KEEP_OPERATOR_NOT_NOW), null, IphonePressStyle.MAIN, free, false, emptyList()) { _, run ->
            actions.keepOperatorRecoveryNotNow(p) { run.done() }
        }
        if (p.stoppedLine == null) {
            val field = "$at.field"
            val sent = listOf(field)
            rows += operatorField(form, field)
            rows += form.press("$at.keep", IphoneSentences.key(CopyKey.KEEP_OPERATOR_KEEP), null, IphonePressStyle.SECOND, free, false, sent) { texts, run ->
                actions.answerKeepOperatorRecovery(p, true, texts[field].orEmpty()) { run.answered(sent) }
            }
            rows += form.press("$at.turnOff", IphoneSentences.key(CopyKey.KEEP_OPERATOR_TURN_OFF), null, IphonePressStyle.QUIET, free, false, sent) { texts, run ->
                actions.answerKeepOperatorRecovery(p, false, texts[field].orEmpty()) { run.answered(sent) }
            }
        }
        return rows
    }

    /** The master password field of one of the two operator prompts, as Settings' card Recovery draws its own: hidden, no return key. */
    private fun operatorField(form: IphoneForm, id: String): IphoneRow =
        form.input(id, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, null)

    /**
     * Somebody asked the server to recover this account, as Android draws this prompt: the alert's line in the error
     * look; on a stopped copy, the line that Cancel still goes; where a request could not be read, that line in the
     * error look, and under it, only where the prompt offers it and Settings' card Recovery is not open, the way to that
     * card in the second look ([IphoneActions.openRecoveryFromPrompt], enabled by
     * [IphoneTrustModel.recoverySettingsFree]); per request its line (as Settings' card Recovery writes it, [IphoneRecoveryRows.requestLine]), its
     * flag lines in the error look ([IphoneRecoveryRows.flagKeys]) and Cancel
     * ([IphoneActions.cancelPromptedRecoveryRequest]); then, once, where there are requests, This was me
     * ([IphoneActions.recoveryRequestWasMe]). The refusal of a Cancel is said under the alert's lines in the error look
     * ([IphoneTrustModel.recoveryPromptSaid]). The alert's line, the stopped line, the unreadable line and This was me
     * are the prompt's own and are drawn whether or not Settings' card Recovery is open; only a request the card draws
     * itself with its own Cancel ([IphoneTrustModel.recoveryCardRequestIds]) is left to the card, so that no request is
     * drawn with two Cancels on one page. Every press is enabled by the look its act takes at the tap
     * ([IphoneTrustModel.recoveryPromptFree]). The ids carry the numbers of the prompt object and of each row object
     * ([IphoneActions.recoveryPromptNumber], [IphoneActions.recoveryPromptRowNumber]) and never a request's id.
     */
    private fun recoveryRequestRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.RecoveryRequest, actions: IphoneActions): List<IphoneRow> {
        val at = "$RECOVERY_PROMPT.${actions.recoveryPromptNumber(p)}"
        val free = model.recoveryPromptFree()
        val onCard = model.recoveryCardRequestIds()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.alert", IphoneSentences.key(p.line), IphoneLineLook.ERROR)
        p.stoppedLine?.let { rows += IphoneRow.Line("$at.stopped", IphoneSentences.key(it), IphoneLineLook.PLAIN) }
        p.unreadableLine?.let { rows += IphoneRow.Line("$at.unreadable", IphoneSentences.key(it), IphoneLineLook.ERROR) }
        if (p.offersRecoverySettings && !model.recoveryCardOpen()) {
            rows += form.press("$at.settings.${model.recoverySettingsNumber()}",IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS), null, IphonePressStyle.SECOND, model.recoverySettingsFree(p), false, emptyList()) { _, run ->
                // The field's text is held by the engine's query while the Settings page stands, as for Settings' own press.
                if (!model.settingsOnShow()) run.setFlag(SEARCH_HELD, true)
                actions.openRecoveryFromPrompt(p) { run.done() }
            }
        }
        model.recoveryPromptSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        for (r in p.requests) {
            if (r.requestId in onCard) continue
            val row = "$at.${actions.recoveryPromptRowNumber(r)}"
            rows += IphoneRow.Line("$row.line", IphoneRecoveryRows.requestLine(r), IphoneLineLook.QUIET)
            IphoneRecoveryRows.flagKeys(r).forEachIndexed { i, key -> rows += IphoneRow.Line("$row.flag.$i", IphoneSentences.key(key), IphoneLineLook.ERROR) }
            rows += form.press("$row.cancel", IphoneSentences.key(CopyKey.CANCEL), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.cancelPromptedRecoveryRequest(p, r) { run.done() }
            }
        }
        if (p.requests.isNotEmpty()) {
            rows += form.press("$at.wasMe", IphoneSentences.key(p.wasMe), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.recoveryRequestWasMe(p) { run.done() }
            }
        }
        return rows
    }

    /**
     * A contact's changed key, as Android draws this prompt: its line (the contact's label as one safe line); the refusal
     * of the last opening of its comparison for this very object said under it in the error look
     * ([IphoneTrustModel.keyChangedSaid]), as the notices above say theirs; and Compare codes ([IphoneActions.compareNewKey]),
     * which opens the comparison for the very prompt object it was drawn from, enabled by [free]
     * ([IphoneTrustModel.keyChangedFree]). The ids carry the object's own number
     * ([IphoneActions.keyChangedNumber]) and never the person's id.
     */
    private fun keyChangedRows(form: IphoneForm, model: IphoneTrustModel, p: AccountPrompt.KeyChanged, free: Boolean, actions: IphoneActions): List<IphoneRow> {
        val at = "$KEY_CHANGED.${actions.keyChangedNumber(p)}"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.line", IphoneSharingRows.line(p.line), IphoneLineLook.PLAIN)
        model.keyChangedSaid(p)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        rows += form.press("$at.compare", IphoneText.of(CopyKey.COMPARE_CODES), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.compareNewKey(p) { run.done() }
        }
        return rows
    }

    /**
     * A move's deletion of its old vault that the server stored outside the move, as Android draws the notice: its line,
     * the lines of the deletions carried and kept where the engine gives them, the line after a copy, quiet; the refusal
     * of a copy said under it ([IphoneTrustModel.moveStoredSaid]); the quiet press that copies the late items while the
     * notice offers it ([IphoneActions.bringLateIntoMove]), and Close ([IphoneActions.dismissMoveStored]), both enabled while
     * nothing is busy, a content is handed ([acts]) and, for the copy, no undo or copy of a notice runs ([free]). The ids
     * carry the notice's own number ([IphoneActions.moveStoredNumber]), never its place.
     */
    private fun moveStoredRows(form: IphoneForm, model: IphoneTrustModel, n: MoveStoredNotice, s: AppSnapshot, actions: IphoneActions, acts: Boolean, free: Boolean): List<IphoneRow> {
        val number = actions.moveStoredNumber(n)
        val at = "$MOVE_STORED.$number"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.line", IphoneText.of(n.line), IphoneLineLook.PLAIN)
        n.carriedLine?.let { rows += IphoneRow.Line("$at.carried", IphoneText.of(it), IphoneLineLook.PLAIN) }
        n.keptLine?.let { rows += IphoneRow.Line("$at.kept", IphoneText.of(it), IphoneLineLook.PLAIN) }
        n.copiedLine?.let { rows += IphoneRow.Line("$at.copied", IphoneText.of(it), IphoneLineLook.QUIET) }
        model.moveStoredSaid(n)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        if (n.canCopy && n.copiedLine == null) {
            rows += form.press("$at.copy", IphoneSentences.placeholder(IphonePlaceholder.MOVE_STORED_COPY), null, IphonePressStyle.QUIET, !s.busy && free, false, emptyList()) { _, run ->
                actions.bringLateIntoMove(number) { run.done() }
            }
        }
        rows += form.press("$at.close", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, !s.busy && acts, false, emptyList()) { _, run ->
            actions.dismissMoveStored(number)
            run.done()
        }
        return rows
    }

    /**
     * A move's note, as Android draws it: every line in order, plain; directly after a line that says the member the move
     * removes still holds a half-made vault, that member as the Sharing page names a person; then Close
     * ([IphoneActions.dismissMoveNote]), enabled while nothing is busy and a content is handed ([acts]). The ids carry the
     * note's own number ([IphoneActions.moveNoteNumber]) and each line's place inside this note.
     */
    private fun moveNoteRows(form: IphoneForm, note: MoveNote, s: AppSnapshot, actions: IphoneActions, acts: Boolean): List<IphoneRow> {
        val number = actions.moveNoteNumber(note)
        val at = "$MOVE_NOTE.$number"
        val rows = ArrayList<IphoneRow>()
        note.lines.forEachIndexed { i, line ->
            rows += IphoneRow.Line("$at.line.$i", IphoneText.of(line), IphoneLineLook.PLAIN)
            val member = note.member
            if (member != null && line.key in MEMBER_HOLDS) {
                rows += IphoneRow.Line("$at.member.$i", IphoneText.Plain(IphoneSharingRows.personLine(member)), IphoneLineLook.PLAIN)
            }
        }
        rows += form.press("$at.close", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, !s.busy && acts, false, emptyList()) { _, run ->
            actions.dismissMoveNote(number)
            run.done()
        }
        return rows
    }

    /**
     * A notice of a change that waited, as Android draws it: its line and the member it names, plain; where the engine
     * offers no acts on these notices ([IphoneTrustModel.waitingActs]), nothing more. Otherwise the refusal of an undo
     * said under it ([IphoneTrustModel.waitingNoticeSaid]); where Android draws an undo ([undoDrawn]), the quiet press of a
     * restore or of an offer's cancel ([IphoneActions.undoWaitingNotice]), which acts at once as on Android, or of a
     * member's removal or role back, which only asks ([IphoneActions.askWaitingUndo]) and whose question then stands in
     * the press's place ([waitingUndoAskRow]); of the addition back, which acts at once as on Android, from the bare
     * vault list alone ([IphoneTrustModel.waitingMemberUndoOpens]); and Close
     * ([IphoneActions.dismissWaitingNotice]). The presses are enabled while nothing is busy, a content is handed and no
     * undo or copy of a notice runs ([free]). The ids carry the notice's own number
     * ([IphoneActions.waitingNoticeNumber]), never its place.
     */
    private fun waitingNoticeRows(form: IphoneForm, model: IphoneTrustModel, n: WaitingNotice, s: AppSnapshot, actions: IphoneActions, acts: Boolean, free: Boolean): List<IphoneRow> {
        val number = actions.waitingNoticeNumber(n)
        val at = "$WAITING.$number"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$at.line", IphoneText.of(n.line), IphoneLineLook.PLAIN)
        n.names?.let { rows += IphoneRow.Line("$at.person", IphoneText.Plain(IphoneSharingRows.personLine(it)), IphoneLineLook.PLAIN) }
        if (model.waitingActs() == null) return rows
        model.waitingNoticeSaid(n)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line("$at.said", it, IphoneLineLook.ERROR) }
        val undo = n.undo
        if (undo != null && undoDrawn(n)) {
            // Every kind has its label, with no fallback: a new kind does not compile until it has one.
            val label = when (undo) {
                WaitingUndo.RESTORE_VAULT -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_RESTORE)
                WaitingUndo.CANCEL_OFFER -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_CANCEL_OFFER)
                WaitingUndo.REMOVE_MEMBER -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER)
                WaitingUndo.CHANGE_ROLE_BACK -> IphoneSentences.placeholder(IphonePlaceholder.ROLE_CHANGE_CONFIRM)
                WaitingUndo.ADD_MEMBER -> IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, n.names?.let { IphoneSharingRows.personLine(it) } ?: CopyKey.MEMBER_UNVERIFIED.english)
            }
            val asks = undo == WaitingUndo.REMOVE_MEMBER || undo == WaitingUndo.CHANGE_ROLE_BACK
            // The undos on a member, the addition back among them, act only from the bare vault list.
            val onMember = asks || undo == WaitingUndo.ADD_MEMBER
            if (asks && model.waitingUndoAsked(n)) {
                rows += waitingUndoAskRow(form, n, "$at.undo.ask", label, number, actions, !s.busy && free)
            } else {
                rows += form.press("$at.undo", label, null, IphonePressStyle.QUIET, !s.busy && free && (!onMember || model.waitingMemberUndoOpens()), false, emptyList()) { _, run ->
                    if (asks) {
                        actions.askWaitingUndo(number)
                        run.done()
                    } else {
                        actions.undoWaitingNotice(number) { run.done() }
                    }
                }
            }
        }
        rows += form.press("$at.close", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, !s.busy && free, false, emptyList()) { _, run ->
            actions.dismissWaitingNotice(number)
            run.done()
        }
        return rows
    }

    /**
     * The question an undo on a member asks first, as Android asks it, in the place of the undo's press, its id [at]: for
     * a removal the person [n] names with the engine's warning as a plain line under it, for a role back the person [n] names and the role it names with what that role
     * allows, as the Sharing page asks them; its yes with the undo's own [label] ([IphoneActions.confirmWaitingUndo]),
     * enabled by [free], and its Cancel ([IphoneActions.cancelWaitingUndo]).
     */
    private fun waitingUndoAskRow(form: IphoneForm, n: WaitingNotice, at: String, label: IphoneText, number: Long, actions: IphoneActions, free: Boolean): IphoneRow {
        val back = n.roleBack
        val removing = n.undo != WaitingUndo.CHANGE_ROLE_BACK || back == null
        val yes = form.press("$at.${IphoneSharingRows.COPY_YES}", label, null, if (removing) IphonePressStyle.DANGER else IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.confirmWaitingUndo(number) { run.done() }
        }
        val no = form.press("$at.${IphoneSharingRows.COPY_NO}", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            actions.cancelWaitingUndo(number)
            run.done()
        }
        val who = n.names?.let { IphoneSharingRows.personLine(it) } ?: CopyKey.MEMBER_UNVERIFIED.english
        if (removing) {
            val (removal, warning) = IphoneSharingRows.memberRemoveQuestion(who, "$at.${IphoneSharingRows.REMOVE_WARNING}")
            return IphoneRow.Ask(at, removal, listOf(warning), yes, no, false)
        }
        val (question, allows) = IphoneSharingRows.roleChangeQuestion(who, back, "$at.${IphoneSharingRows.ROLE_ALLOWS}")
        return IphoneRow.Ask(at, question, listOf(allows), yes, no, false)
    }

    /**
     * Whether Android draws an undo for [n]: where it offers one, and, for an act on a member, where it names the member,
     * and for a change of role back, a role a member can be given.
     */
    private fun undoDrawn(n: WaitingNotice): Boolean = when (n.undo) {
        null -> false
        WaitingUndo.RESTORE_VAULT, WaitingUndo.CANCEL_OFFER -> true
        WaitingUndo.REMOVE_MEMBER, WaitingUndo.ADD_MEMBER -> n.memberId != null
        WaitingUndo.CHANGE_ROLE_BACK -> n.memberId != null && (n.roleBack == RoleInVault.WRITER || n.roleBack == RoleInVault.READER)
    }

    /** The lines of a move's note after which the member it names is drawn. */
    private val MEMBER_HOLDS = setOf(CopyKey.MOVE_HALF_MADE_KEPT_MEMBER_HOLDS, CopyKey.MOVE_HALF_MADE_FROZEN_MEMBER_HOLDS)

    /**
     * What the content's state says directly before the search, in the phone's order: how the last sync went ([syncText]),
     * the content's error with a quiet close, the line of a copy that went on although it may not fit, and the notices
     * about vaults, each with a quiet close. A close's id carries a mark of what it puts away, so that a press read for one
     * error or notice finds no row once another stands. The closes are enabled only while the engine is not busy.
     */
    private fun stateLines(form: IphoneForm, model: IphoneTrustModel, state: ContentState, stoppedSaid: Boolean, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val enabled = !s.busy
        syncText(state, stoppedSaid)?.let { rows += IphoneRow.Line(SYNC, it, IphoneLineLook.QUIET) }
        state.error?.let { error ->
            rows += IphoneRow.Line(ERROR, IphoneText.Plain(error), IphoneLineLook.ERROR)
            val id = ERROR_CLOSE + "." + error.hashCode()
            rows += form.press(id, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                model.trashSaidGoes()
                actions.dismissContentError()
                run.done()
            }
        }
        val space = state.space
        val spaceLine = space?.line
        if (space != null && spaceLine != null && space.verdict == SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES) {
            rows += IphoneRow.Line(SPACE, IphoneSentences.line(spaceLine), IphoneLineLook.QUIET)
        }
        for (notice in state.vaultNotices) {
            val id = NOTICE + "." + notice.id
            rows += IphoneRow.Line(id, IphoneText.Plain(notice.text), if (notice.warning) IphoneLineLook.ERROR else IphoneLineLook.PLAIN)
            rows += form.press("$id.close", IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                model.trashSaidGoes()
                actions.dismissVaultNotice(notice.id)
                run.done()
            }
        }
        return rows
    }

    /**
     * How the last sync went, as the phone says it: a copy being removed says its own line first; then a stop (not where
     * the stopped line already stands on the list, [stoppedSaid]), an older vault refused, a sync refused, offline with
     * the changes waiting, changes waiting, not synced yet; nothing when all is well.
     */
    private fun syncText(state: ContentState, stoppedSaid: Boolean): IphoneText? = when {
        state.removingLine != null -> IphoneText.Plain(state.removingLine)
        state.serverStopped || state.sync == VaultSyncState.STOPPED -> if (stoppedSaid) null else IphoneText.ph(IphonePlaceholder.SYNC_STOPPED)
        state.sync == VaultSyncState.ROLLBACK -> IphoneText.ph(IphonePlaceholder.SYNC_ROLLBACK)
        state.sync == VaultSyncState.REFUSED -> IphoneText.ph(IphonePlaceholder.SYNC_REFUSED)
        state.sync == VaultSyncState.OFFLINE -> IphoneText.ph(IphonePlaceholder.SYNC_OFFLINE, state.queued.toString())
        state.queued > 0 -> IphoneText.ph(IphonePlaceholder.SYNC_QUEUED, state.queued.toString())
        state.sync == VaultSyncState.NOT_YET -> IphoneText.ph(IphonePlaceholder.SYNC_NOT_YET)
        else -> null
    }

    /**
     * The server's card as the changed server's screen draws it, its titles, bodies and lines, with the same texts and
     * looks, and its presses, as Android draws them above every page of the open vault: for a card that is stopped or damaged,
     * "Forget this server" with its question ([IphoneAskRows.forgetServer], over the content's state [handed]), its press
     * enabled only where the question would open ([IphoneTrustModel.forgetServerOpens]); for a move to an address this
     * device already holds, after its title and body, "Forget the server at the new address"
     * ([IphoneAskRows.forgetOtherServer]) and "Forget this server" as the changed server's screen draws them, each
     * enabled only where its question would open ([IphoneTrustModel.forgetOtherOpens],
     * [IphoneTrustModel.forgetServerOpens]) and, like their questions' presses, only while neither the engine nor the
     * content is busy; for a move this device can follow, the main press that follows it ([IphoneActions.followMove]),
     * its id carrying the move's mark ([moveMark]) so that a tap kept from a list that showed another address finds no
     * row, enabled only while neither the engine nor the content is busy and drawn busy while the engine is; for a
     * change of kind, the gate as that screen draws it ([IphoneServerRows.kindChangeRows]), its "answer now" held for one
     * round of put-off cards ([IphoneTrustModel.putOffRound]). These presses act only while the card on show is the very
     * object [read] at the list read: a tap made after the engine put another card in its place asks nothing, and the
     * list is read again. Where [presses] is [CardPresses.OFF] (a page on which the person types an item's fields) every
     * press stands drawn off and no question of the card is drawn open, so that nothing typed there can be lost by a press
     * of the card; where it is [CardPresses.SETTINGS] the card leaves "Forget this server" of a move to Settings' server
     * section, which draws that press itself, so that one question and one yes stand on the page. While a followed move
     * of [instance] has not finished ([InstanceSnapshot.unfinishedMove]), its line in the error look with the old and
     * the new address and its main press that tries again ([IphoneActions.finishMove]) stand in place of the card, the
     * press enabled where the follow's would be.
     */
    private fun cardRows(
        form: IphoneForm,
        model: IphoneTrustModel,
        instance: InstanceSnapshot,
        s: AppSnapshot,
        actions: IphoneActions,
        presses: CardPresses,
        handed: ContentState?,
        read: InstanceCardState?,
    ): List<IphoneRow> {
        val card = instance.card
        val origin = instance.label.origin
        val round = model.putOffRound(s)
        val off = presses == CardPresses.OFF
        val rows = ArrayList<IphoneRow>()
        // A followed move whose data has not reached the new address stands in place of the card, which reads "not
        // verified" meanwhile; its press is off where the follow's would be.
        instance.unfinishedMove?.let { move ->
            rows += IphoneRow.Line(CARD_MOVE_LINE, IphoneText.ph(IphonePlaceholder.MOVE_UNFINISHED, move.fromOrigin, origin), IphoneLineLook.ERROR)
            val enabled = !off && !s.busy && handed?.busy != true
            rows += form.press(CARD_MOVE_FINISH, IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                actions.finishMove(move) { run.done() }
            }
            return rows
        }
        when (card) {
            is InstanceCardState.Withheld -> rows += cardLine(IphoneText.of(card.line))
            is InstanceCardState.NotVerified -> rows += cardLine(IphoneText.Plain(IphoneApproved.CARD_NOT_VERIFIED))
            is InstanceCardState.UpdateAndvari -> rows += cardLine(IphoneText.of(card.sentence))
            is InstanceCardState.Moved -> {
                rows += cardLine(IphoneSentences.line(card.line))
                if (card.alreadyPinnedThere) {
                    rows += IphoneRow.Title("$CARD.title", IphoneText.Plain(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_TITLE), false, false)
                    rows += IphoneRow.Line("$CARD.body", IphoneText.approved(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_BODY, card.toOrigin), IphoneLineLook.PLAIN)
                    val same = card === read && !off
                    rows += IphoneAskRows.forgetOtherServer(card, s, CARD_FORGET_OTHER, form, actions, content = handed, opens = same && model.forgetOtherOpens(card), off = off)
                    if (presses != CardPresses.SETTINGS) {
                        rows += IphoneAskRows.forgetServer(instance, s, CARD_FORGET, form, actions, quiet = false, settings = handed, opens = same && model.forgetServerOpens(instance), off = off)
                    }
                } else {
                    val enabled = !off && !s.busy && handed?.busy != true && card === read
                    rows += form.press("$CARD_FOLLOW.${moveMark(card)}", IphoneSentences.placeholder(IphonePlaceholder.FOLLOW_MOVE), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                        actions.followMove(card) { run.done() }
                    }
                }
            }
            is InstanceCardState.KindChanged -> rows += IphoneServerRows.kindChangeRows(form, actions, card, card === read && !off, s.busy, CARD, ".$round")
            is InstanceCardState.Stopped -> rows += IphoneRow.Line("$CARD.line", IphoneText.of(CopyKey.CARD_FORK), IphoneLineLook.ERROR)
            is InstanceCardState.Damaged -> {
                rows += IphoneRow.Title("$CARD.title", IphoneText.Plain(IphoneApproved.CARD_RECORD_DAMAGED_TITLE), false, false)
                rows += IphoneRow.Line("$CARD.body", IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, origin), IphoneLineLook.PLAIN)
            }
            else -> Unit
        }
        if (card is InstanceCardState.Stopped || card is InstanceCardState.Damaged) {
            rows += IphoneAskRows.forgetServer(instance, s, CARD_FORGET, form, actions, quiet = false, settings = handed, opens = card === read && !off && model.forgetServerOpens(instance), off = off)
        }
        return rows
    }

    private fun cardLine(text: IphoneText): IphoneRow = IphoneRow.Line("$CARD.line", text, IphoneLineLook.PLAIN)

    /**
     * A short mark of the move [card]: its old origin and its new one, 64-bit FNV-1a over the characters (each part, then
     * a line break), written in base 36, as the gate's mark is made ([IphoneEntryRows.gateMark]).
     */
    internal fun moveMark(card: InstanceCardState.Moved): String {
        var hash = 0xcbf29ce484222325uL
        for (text in listOf(card.from.origin, card.toOrigin)) {
            for (c in text + "\n") hash = (hash xor c.code.toULong()) * 0x100000001b3uL
        }
        return hash.toString(36)
    }

    /**
     * The line of a server stopped on this device: a session the server ended says so, with the account's own end line
     * where it has one; anything else is a fork, unless the server's card already says it.
     */
    private fun stoppedLine(model: IphoneTrustModel, s: AppSnapshot, account: AccountSnapshot): IphoneText? = when {
        !account.serverStopped -> null
        model.openedSignedOutByServer(s) -> account.endLine?.let { IphoneText.of(it) } ?: IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER_OPEN)
        s.instance?.card is InstanceCardState.Stopped -> null
        else -> IphoneText.of(CopyKey.CARD_FORK)
    }

    /**
     * Where several stops hold, a fork is said first, then a session the server ended, then the stop at a jump of the
     * counter: its lines are drawn only where none of the others holds.
     */
    internal fun restoredStopSaid(serverStopped: Boolean, signedOutByServer: Boolean, card: InstanceCardState?): Boolean = when {
        serverStopped -> false
        signedOutByServer -> false
        card is InstanceCardState.Stopped -> false
        card is InstanceCardState.Damaged -> false
        else -> true
    }

    /**
     * An entry's second line: the item's own line ([secondLine]); none where it has none. The kind is the tile's, the
     * wait for the server the waiting mark's and the shared vault the entry's mark, never this line's.
     */
    private fun detail(item: ItemSummary): String? = secondLine(item)

    /**
     * What a screen reader says in place of [detail]: for a card with its last four, the card's own part in words (its
     * network as [secondLine] shows it, or none known, and its last four) in place of the dots; null for every other
     * item, which is heard as drawn.
     */
    private fun spoken(item: ItemSummary): String? {
        if (item.type != "card") return null
        val last = item.cardLastFour?.takeIf { it.isNotEmpty() } ?: return null
        val brand = item.cardBrand
        return if (brand != null) IphoneText.ph(IphonePlaceholder.ITEM_CARD_IDENTITY_SPOKEN, brand, last).shown()
        else IphoneText.ph(IphonePlaceholder.ITEM_CARD_IDENTITY_UNKNOWN_SPOKEN, last).shown()
    }

    /**
     * A login's username, else its address; a card's brand (none where none is known) and its last four digits; none for
     * any other item, or where neither is known. Never the kind's words: the tile shows the kind. No more of a card's
     * number than the last four.
     */
    private fun secondLine(item: ItemSummary): String? = when (item.type) {
        "login" -> item.username?.takeIf { it.isNotBlank() } ?: item.host?.takeIf { it.isNotBlank() }
        "card" -> item.cardLastFour?.takeIf { it.isNotEmpty() }?.let { last -> item.cardBrand?.let { "$it \u2022\u2022$last" } ?: "\u2022\u2022$last" }
        else -> null
    }

    /** The shared vault's name (its own words where this device holds no name); none for the personal vault. */
    private fun sharedVaultMark(item: ItemSummary): IphoneText? =
        if (!item.sharedVault) null
        else item.vaultName?.takeIf { it.isNotBlank() }?.let { IphoneText.Plain(it) } ?: IphoneText.ph(IphonePlaceholder.LIST_SHARED_VAULT)

    internal fun kindWords(type: String): String = words(kindPlaceholder(type))

    /** The words of an item's kind, as the engine's detail names the kind. */
    private fun kindPlaceholder(type: String): IphonePlaceholder = when (type) {
        "login" -> IphonePlaceholder.KIND_LOGIN
        "card" -> IphonePlaceholder.KIND_CARD
        "note" -> IphonePlaceholder.KIND_NOTE
        else -> IphonePlaceholder.KIND_OTHER
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()
}
