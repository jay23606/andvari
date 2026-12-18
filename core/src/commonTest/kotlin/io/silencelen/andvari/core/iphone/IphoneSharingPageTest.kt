package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.WaitingChange
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingKnown
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneSharingPageTest {
    /**
     * The fake, whose snapshot can say busy and list the shared vaults a case sets, whose content can be handed as a new
     * instance over the same vault, and which counts every reach for its shared vaults and its contacts.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var stateBusy = false
        var shared: List<SharedVaultRow>? = null
        var vaultsReached = 0
        var contactsReached = 0
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        override val vaults: SharedVaultsApi
            get() {
                vaultsReached++
                return fake.vaults
            }

        override val contacts: ContactsApi
            get() {
                contactsReached++
                return fake.contacts
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val rows = shared
                val account = s.account?.let { a -> if (rows == null) a else withVaults(a, rows) }
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other && !stateBusy) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all(drawn()).single { it.id == id }, id)

        /** The one entry of the row [id]: a vault's name and role line, drawn as one entry. */
        fun vaultEntry(id: String): IphoneEntry = assertIs<IphoneRow.Many>(all(drawn()).single { it.id == id }, id).entries.single()

        /** The list drawn from this bed's own snapshot, which lists the shared vaults a case sets and says busy as set. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun seedItem(): String {
            fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            seen()
            return fakeContent().state.items.single().itemId
        }

        fun trashOpen() {
            val id = seedItem()
            crashes.scope.launch { fakeContent().deleteItem(id) }
            seen()
            screens.actions.openTrash {}
            seen()
            assertNotNull(m.contentState.value?.trash, "the bed: the Trash")
        }

        /** The page's rows from its way back on. */
        fun page(): List<IphoneRow> {
            val rows = all(drawn()).filter { !it.id.startsWith("frame.") }
            val at = rows.indexOfFirst { it.id == BACK }
            assertTrue(at >= 0, "the way back: ${rows.map { it.id }}")
            return rows.subList(at, rows.size)
        }

        /** The ids of [vaultId]'s lines on the page, in their order, by what each says; the presses that end a membership or copy its items are left out. */
        fun vaultParts(vaultId: String): List<String> {
            val start = IphoneSharingRows.vaultRowId(vaultId, "")
            val ends = setOf(IphoneSharingRows.RESTORE, IphoneSharingRows.DELETE, IphoneSharingRows.LEAVE, IphoneSharingRows.COPY_ITEMS, IphoneSharingRows.MEMBERS)
            return page().map { it.id }.filter { it.startsWith(start) }.map { it.removePrefix(start) }.filter { it !in ends }
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val BACK = "vault.sharing.back"
        const val TITLE = "vault.sharing.title"
        const val VAULTS_TITLE = "vault.sharing.vaults.title"
        const val DAY_MS = 1_800_000_000_000L

        fun withVaults(a: AccountSnapshot, rows: List<SharedVaultRow>) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun row(
            id: String,
            name: String? = "Team",
            role: RoleInVault? = RoleInVault.WRITER,
            log: VaultLogState = VaultLogState.VERIFIED,
            owner: PersonName? = null,
            sharedBy: PersonName.Unverified? = null,
            historyHint: Boolean = false,
            ownerOutOfSpace: Boolean = false,
            purgeAtMs: Long = 0L,
            heldUntilMs: Long = 0L,
            removedByOwner: Boolean = false,
            offer: OwnershipOfferRow? = null,
            changeWaiting: Boolean = false,
            unfinishedMove: CopyLine? = null,
            readOnlyLine: CopyLine? = null,
            deleted: Boolean = false,
            waiting: WaitingChange? = null,
            heldKeepsUnsaved: Boolean = false,
        ) = SharedVaultRow(
            id, name, role, log, owner, sharedBy, null, historyHint, ownerOutOfSpace, purgeAtMs, heldUntilMs, removedByOwner, offer,
            changeWaiting, true, true, false, unfinishedMove = unfinishedMove, readOnlyLine = readOnlyLine, deleted = deleted,
            waiting = waiting, heldKeepsUnsaved = heldKeepsUnsaved,
        )

        fun waitingOf(vaultId: String) = WaitingChange(
            vaultId, WaitingKind.entries.first(), null, null, 1L, WaitingKnown.entries.first(), false, false, false, null, null, null, "h", Any(),
        )

        /** A text with a character that overrides the reading direction and a line break, built at run time. */
        fun hostile(start: String): String = start + Char(0x202E) + "x\ny"
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /** Attack: the press out of place, twice or loud; the page missing a part or drawn with a row of the list or of Settings; no way back. */
    @Test
    fun thePressStandsFirstInSettingsAndOpensThePageAlone() {
        val b = Bed()
        assertFalse(SHARING in b.ids(), "the list draws no Sharing press: ${b.ids()}")
        b.tap(IphoneVaultRows.SETTINGS)
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        val ids = b.ids()
        assertEquals(1, ids.count { it == IphoneVaultRows.SETTINGS_PAGES_SHARING }, "once: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_TITLE) + 1, ids.indexOf(IphoneVaultRows.SETTINGS_PAGES_SHARING), "directly after Settings' title: $ids")
        val p = b.press(IphoneVaultRows.SETTINGS_PAGES_SHARING)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled)
        assertEquals(IphonePlaceholder.SHARING, ph(p.label, "the words").placeholder)
        b.tap(IphoneVaultRows.SETTINGS_PAGES_SHARING)
        assertTrue(b.m.sharingOnShow(), "the page")
        val page = b.page().map { it.id }
        assertEquals(listOf(BACK, TITLE, VAULTS_TITLE), page.take(3), "$page")
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(assertIs<IphoneRow.Back>(b.page().first()).label, "back").placeholder)
        assertEquals(IphonePlaceholder.SHARING, ph(assertIs<IphoneRow.Title>(b.page()[1]).text, "title").placeholder)
        assertEquals(IphonePlaceholder.SHARED_VAULTS, ph(assertIs<IphoneRow.Title>(b.page()[2]).text, "section").placeholder)
        for (id in listOf(IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneVaultRows.EMPTY, IphoneVaultRows.ADD, IphoneVaultRows.SORT,
            IphoneVaultRows.KIND, IphoneVaultRows.MORE, IphoneVaultRows.TRASH, IphoneVaultRows.SETTINGS, SHARING)) {
            assertFalse(id in b.ids(), "$id: ${b.ids()}")
        }
        assertFalse(b.ids().any { it.startsWith(IphoneVaultRows.SETTINGS) }, "${b.ids()}")
        b.back()
        assertFalse(b.m.sharingOnShow(), "gone")
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids() && BACK !in b.ids(), "Settings again: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a vault missing, out of the snapshot's order, a head without its role line, or a line under no condition. */
    @Test
    fun twoVaultsInTheSnapshotsOrderWithTheirHeadsAndNoLineTheirFieldsDoNotCallFor() {
        val b = Bed()
        b.api.shared = listOf(row("v-2", name = "Zeta", role = RoleInVault.READER), row("v-1", name = "Alpha", role = null))
        b.seen()
        b.open()
        val page = b.page().map { it.id }
        val zeta = page.indexOf(IphoneSharingRows.vaultRowId("v-2", IphoneSharingRows.NAME))
        val alpha = page.indexOf(IphoneSharingRows.vaultRowId("v-1", IphoneSharingRows.NAME))
        assertTrue(zeta in 0 until alpha, "the snapshot's order: $page")
        assertEquals(listOf(IphoneSharingRows.NAME), b.vaultParts("v-2"), "nothing special")
        assertEquals(listOf(IphoneSharingRows.NAME), b.vaultParts("v-1"), "nothing special")
        val zetaEntry = b.vaultEntry(IphoneSharingRows.vaultRowId("v-2", IphoneSharingRows.NAME))
        assertEquals("Zeta", zetaEntry.title.shown())
        val sharedVault = IphoneText.ph(IphonePlaceholder.LIST_SHARED_VAULT).shown()
        assertEquals("$sharedVault \u00B7 reader", zetaEntry.detail?.shown(), "the role line is the entry's second line")
        assertEquals(sharedVault, b.vaultEntry(IphoneSharingRows.vaultRowId("v-1", IphoneSharingRows.NAME)).detail?.shown(), "no role")
        assertNull(zetaEntry.mark, "no mark")
        assertEquals(IphoneEntryKind.NONE, zetaEntry.kind, "no kind")
        assertFalse(zetaEntry.acts, "it only says: its presses stand after it")
        assertEquals(listOf(IphoneSharingRows.PEOPLE_OPEN, IphoneSharingRows.LINKS, IphoneVaultRows.LOCK), page.takeLast(3), "the people's press, the links' press, then the list's Lock: $page")
        assertTrue(page.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $page")
        b.crashes.none()
    }

    /** Attack: a page with no shared vault that invents a line, or loses its titles or its last line. */
    @Test
    fun noSharedVaultDrawsTheTitlesTheCreateAndTheLastLineOnly() {
        val b = Bed()
        b.api.shared = emptyList()
        b.seen()
        b.open()
        assertEquals(listOf(BACK, TITLE, VAULTS_TITLE, IphoneSharingRows.CREATE_NAME, IphoneSharingRows.CREATE, IphoneSharingRows.DELETED_OPEN, IphoneSharingRows.PEOPLE_OPEN, IphoneSharingRows.LINKS), b.page().map { it.id }.filter { it != IphoneVaultRows.LOCK })
        b.crashes.none()
    }

    /** Attack: each state line of the row under a condition other than Android's, in another order or another look. */
    @Test
    fun everyStateLineStandsUnderAndroidsConditionInAndroidsOrderAndLook() {
        val b = Bed()
        val move = CopyLine.of(CopyKey.MOVE_UNFINISHED)
        val readOnly = CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, "Old", "New")
        b.api.shared = listOf(
            row(
                "all", owner = PersonName.Contact("Kim"), log = VaultLogState.FAILED, historyHint = true, ownerOutOfSpace = true,
                deleted = true, purgeAtMs = DAY_MS, heldUntilMs = DAY_MS, changeWaiting = true, readOnlyLine = readOnly,
                offer = OwnershipOfferRow(PersonName.Contact("Lee"), toMe = false, expiresAtMs = DAY_MS), unfinishedMove = move,
            ),
            row("waits", changeWaiting = true, waiting = waitingOf("waits")),
            row("nodayDeleted", deleted = true),
            row("connect", name = null, log = VaultLogState.CONNECT_FIRST, sharedBy = PersonName.Unverified("Sam")),
            row("confirm", name = null, log = VaultLogState.CONFIRM_FIRST, sharedBy = PersonName.Unverified("Sam")),
            row("missing", name = null, log = VaultLogState.KEY_MISSING, owner = PersonName.You()),
            row("refused", name = null, log = VaultLogState.KEY_REFUSED),
            row("frozen", log = VaultLogState.FROZEN),
            row("byOwner", log = VaultLogState.REMOVED, removedByOwner = true, heldUntilMs = DAY_MS),
            row("unverified", log = VaultLogState.REMOVED),
            row("offeredMe", offer = OwnershipOfferRow(PersonName.Unverified(null), toMe = true, expiresAtMs = DAY_MS)),
            row("ownerOffer", role = RoleInVault.OWNER, ownerOutOfSpace = true, offer = OwnershipOfferRow(PersonName.Contact("Lee"), toMe = false, expiresAtMs = DAY_MS)),
            row("unchecked", log = VaultLogState.NOT_CHECKED_YET),
        )
        b.seen()
        b.open()
        val p = IphoneSharingRows
        assertEquals(
            listOf(p.NAME, p.LOG, p.HISTORY_HINT, p.OUT_OF_SPACE, p.OUT_OF_SPACE_WHOSE, p.DELETED, p.HELD_UNTIL, p.CHANGE_WAITING, p.READ_ONLY, p.OFFER, p.UNFINISHED_MOVE),
            b.vaultParts("all"),
        )
        fun line(v: String, part: String) = b.line(p.vaultRowId(v, part))
        fun ownerLine(v: String) = b.vaultEntry(p.vaultRowId(v, p.NAME)).detail?.shown()?.substringAfter("\n", "")
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_OWNER, "Kim").shown(), ownerLine("all"), "the owner is in the entry's second line, under its role line")
        assertEquals(IphoneSentences.vaultLogState(VaultLogState.FAILED)?.shown(), line("all", p.LOG).text.shown())
        assertEquals(IphoneLineLook.ERROR, line("all", p.LOG).look, "a failed history in the error look")
        assertEquals(IphoneText.of(CopyKey.VAULT_HISTORY_HINT).shown(), line("all", p.HISTORY_HINT).text.shown())
        assertEquals(IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE).shown(), line("all", p.OUT_OF_SPACE).text.shown())
        assertEquals(IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE_THEIRS).shown(), line("all", p.OUT_OF_SPACE_WHOSE).text.shown())
        assertEquals(IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE_YOURS).shown(), line("ownerOffer", p.OUT_OF_SPACE_WHOSE).text.shown())
        assertEquals(IphonePlaceholder.VAULT_DELETED_IN_GRACE, ph(line("all", p.DELETED).text, "deleted").placeholder)
        assertEquals(listOf(daySlot(DAY_MS)), ph(line("all", p.DELETED).text, "deleted").args)
        assertEquals(IphonePlaceholder.VAULT_HELD_UNTIL, ph(line("all", p.HELD_UNTIL).text, "held").placeholder)
        assertEquals(listOf(daySlot(DAY_MS)), ph(line("all", p.HELD_UNTIL).text, "held").args)
        assertEquals(IphoneApproved.VAULT_CHANGE_WAITING_MARK, line("all", p.CHANGE_WAITING).text.shown())
        assertEquals(IphoneText.of(readOnly).shown(), line("all", p.READ_ONLY).text.shown())
        assertEquals(IphoneLineLook.PLAIN, line("all", p.READ_ONLY).look)
        assertEquals(IphonePlaceholder.VAULT_OFFER, ph(line("all", p.OFFER).text, "offer").placeholder)
        assertEquals(listOf("Lee"), ph(line("all", p.OFFER).text, "offer").args)
        assertEquals(IphoneText.of(move).shown(), line("all", p.UNFINISHED_MOVE).text.shown())
        assertEquals(IphoneLineLook.ERROR, line("all", p.UNFINISHED_MOVE).look)

        assertEquals(listOf(p.NAME, p.WAITING_LINE), b.vaultParts("waits"), "a change it draws by its own lines: no mark")
        assertEquals(listOf(p.NAME, p.DELETED), b.vaultParts("nodayDeleted"))
        assertEquals(IphoneText.of(CopyKey.VAULT_DELETED_NO_DAY).shown(), line("nodayDeleted", p.DELETED).text.shown())

        assertEquals(listOf(p.NAME, p.NAME_ONCE_ACCEPTED, p.LOG), b.vaultParts("connect"))
        assertEquals(IphonePlaceholder.VAULT_NAME_NOT_KNOWN_TITLE, ph(b.vaultEntry(p.vaultRowId("connect", p.NAME)).title, "name").placeholder)
        assertEquals(IphonePlaceholder.VAULT_NAME_NOT_KNOWN, ph(line("connect", p.NAME_ONCE_ACCEPTED).text, "once").placeholder)
        assertEquals(IphoneText.of(CopyKey.INCOMING_CONNECT_FIRST, "Sam").shown(), line("connect", p.LOG).text.shown())
        assertEquals(IphoneLineLook.PLAIN, line("connect", p.LOG).look)
        assertEquals(listOf(p.NAME, p.NAME_ONCE_ACCEPTED, p.LOG), b.vaultParts("confirm"))
        assertEquals(IphoneText.approved(IphoneApproved.INCOMING_CONFIRM_FIRST, "Sam").shown(), line("confirm", p.LOG).text.shown())

        assertEquals(listOf(p.NAME, p.LOG), b.vaultParts("missing"))
        assertEquals(IphoneApproved.VAULT_KEY_MISSING_TITLE, b.vaultEntry(p.vaultRowId("missing", p.NAME)).title.shown())
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_OWNER, IphoneText.ph(IphonePlaceholder.VAULT_YOU).shown()).shown(), ownerLine("missing"))
        assertEquals(IphoneApproved.VAULT_KEY_MISSING, line("missing", p.LOG).text.shown())
        assertEquals(IphoneLineLook.PLAIN, line("missing", p.LOG).look)
        assertEquals(listOf(p.NAME, p.LOG), b.vaultParts("refused"), "no line of a name once accepted")
        assertEquals(IphonePlaceholder.VAULT_NAME_NOT_KNOWN_TITLE, ph(b.vaultEntry(p.vaultRowId("refused", p.NAME)).title, "name").placeholder)
        assertEquals(IphoneLineLook.ERROR, line("refused", p.LOG).look)
        assertEquals(IphoneApproved.VAULT_HISTORY_FORKED, line("frozen", p.LOG).text.shown())
        assertEquals(listOf(p.NAME, p.LOG, p.HELD_UNTIL), b.vaultParts("byOwner"))
        assertEquals(IphonePlaceholder.VAULT_REMOVED_BY_OWNER, ph(line("byOwner", p.LOG).text, "by owner").placeholder)
        assertEquals(IphonePlaceholder.VAULT_REMOVED_UNVERIFIED, ph(line("unverified", p.LOG).text, "unverified").placeholder)
        assertEquals(IphonePlaceholder.VAULT_OFFER_TO_YOU, ph(line("offeredMe", p.OFFER).text, "to me").placeholder)
        assertEquals(
            IphoneText.approvedNamed(IphoneApproved.OWNERSHIP_OFFER_NOTE, NameSlot.said("Lee"), NameSlot.said("Team"), NameSlot.said(daySlot(DAY_MS))).shown(),
            line("ownerOffer", p.OFFER).text.shown(),
        )
        assertEquals(IphoneSentences.vaultLogState(VaultLogState.NOT_CHECKED_YET)?.shown(), line("unchecked", p.LOG).text.shown())
        b.crashes.none()
    }

    /** Attack: a day drawn for a copy kept for its unsent changes, no day for one that keeps none, the other lines moved. */
    @Test
    fun aCopyKeptForItsUnsentChangesNamesNoDay() {
        val b = Bed()
        val move = CopyLine.of(CopyKey.MOVE_UNFINISHED)
        fun full(id: String, keeps: Boolean) = row(
            id, owner = PersonName.Contact("Kim"), log = VaultLogState.FAILED, historyHint = true, ownerOutOfSpace = true,
            deleted = true, purgeAtMs = DAY_MS, heldUntilMs = DAY_MS, changeWaiting = true,
            offer = OwnershipOfferRow(PersonName.Contact("Lee"), toMe = false, expiresAtMs = DAY_MS), unfinishedMove = move,
            heldKeepsUnsaved = keeps,
        )
        b.api.shared = listOf(
            row("keeps", log = VaultLogState.REMOVED, removedByOwner = true, heldUntilMs = DAY_MS, heldKeepsUnsaved = true),
            row("dated", log = VaultLogState.REMOVED, removedByOwner = true, heldUntilMs = DAY_MS),
            full("allKeeps", true),
            full("allDated", false),
        )
        b.seen()
        b.open()
        val p = IphoneSharingRows
        assertEquals(listOf(p.NAME, p.LOG), b.vaultParts("keeps"), "no day")
        assertEquals(listOf(p.NAME, p.LOG, p.HELD_UNTIL), b.vaultParts("dated"), "the day")
        val dated = ph(b.line(p.vaultRowId("dated", p.HELD_UNTIL)).text, "held")
        assertEquals(IphonePlaceholder.VAULT_HELD_UNTIL, dated.placeholder)
        assertEquals(listOf(daySlot(DAY_MS)), dated.args)
        val all = b.vaultParts("allDated")
        assertEquals(
            listOf(p.NAME, p.LOG, p.HISTORY_HINT, p.OUT_OF_SPACE, p.OUT_OF_SPACE_WHOSE, p.DELETED, p.HELD_UNTIL, p.CHANGE_WAITING, p.OFFER, p.UNFINISHED_MOVE),
            all,
        )
        assertEquals(all.filter { it != p.HELD_UNTIL }, b.vaultParts("allKeeps"), "only the day goes")
        assertTrue(b.ids().none { it == p.vaultRowId("keeps", p.HELD_UNTIL) || it == p.vaultRowId("allKeeps", p.HELD_UNTIL) })
        b.crashes.none()
    }

    /**
     * Attack: a press on the page beside the way back, a vault's own ends, the create and the Lock; the page reaching for
     * the shared vaults or the contacts while it is drawn.
     */
    @Test
    fun noPressButTheWayBackTheEndsTheCreateAndTheLockAndNoCallOfTheVaultsOrTheContacts() {
        val b = Bed()
        b.api.shared = listOf(
            row("a", offer = OwnershipOfferRow(PersonName.Unverified("Ann"), toMe = true, expiresAtMs = DAY_MS), changeWaiting = true, waiting = waitingOf("a")),
            row("c", name = null, log = VaultLogState.CONFIRM_FIRST, sharedBy = PersonName.Unverified("Sam")),
            row("o", role = RoleInVault.OWNER, deleted = true),
        )
        b.seen()
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.open()
        // A vault's name row is one entry that only says; its presses stand as rows of their own after it.
        val page = b.page()
        val saying = page.filter { it is IphoneRow.Many && it.entries.none { e -> e.acts } }
        assertEquals(listOf("a", "c", "o").map { IphoneSharingRows.vaultRowId(it, IphoneSharingRows.NAME) }, saying.map { it.id }, "the rows that only say")
        for (r in saying) {
            val e = assertIs<IphoneRow.Many>(r).entries.single()
            assertFalse(e.tap.live, "${r.id}: never offered")
        }
        val pressable = page.filter { it !is IphoneRow.Title && it !is IphoneRow.Line && it !in saying }
        val ends = listOf(
            IphoneSharingRows.vaultRowId("a", IphoneSharingRows.MEMBERS),
            IphoneSharingRows.vaultRowId("a", IphoneSharingRows.BECOME_OWNER) + "." + DAY_MS,
            IphoneSharingRows.vaultRowId("a", IphoneSharingRows.COPY_ITEMS),
            IphoneSharingRows.vaultRowId("a", IphoneSharingRows.LEAVE),
            IphoneSharingRows.vaultRowId("c", IphoneSharingRows.MEMBERS),
            IphoneSharingRows.vaultRowId("c", IphoneSharingRows.COPY_ITEMS),
            IphoneSharingRows.vaultRowId("c", IphoneSharingRows.LEAVE),
            IphoneSharingRows.vaultRowId("o", IphoneSharingRows.MEMBERS),
            IphoneSharingRows.vaultRowId("o", IphoneSharingRows.RESTORE),
            IphoneSharingRows.vaultRowId("o", IphoneSharingRows.COPY_ITEMS),
        )
        assertEquals(listOf(BACK) + ends + listOf(IphoneSharingRows.CREATE_NAME, IphoneSharingRows.CREATE, IphoneSharingRows.DELETED_OPEN, IphoneSharingRows.PEOPLE_OPEN, IphoneSharingRows.LINKS, IphoneVaultRows.LOCK), pressable.map { it.id }, "${b.page().map { it.id }}")
        assertIs<IphoneRow.Back>(pressable[0])
        for (i in 1..ends.size) assertIs<IphoneRow.Press>(pressable[i])
        assertIs<IphoneRow.Input>(pressable[ends.size + 1])
        assertIs<IphoneRow.Press>(pressable[ends.size + 2])
        assertIs<IphoneRow.Press>(pressable[ends.size + 3])
        assertIs<IphoneRow.Press>(pressable[ends.size + 4])
        b.seen()
        b.ids()
        b.back()
        b.open()
        b.screens.actions.closeSharing()
        b.seen()
        assertEquals(0, b.api.vaultsReached, "the shared vaults")
        assertEquals(0, b.api.contactsReached, "the contacts")
        b.crashes.none()
    }

    /** Attack: a chosen name that reverses the reading direction or breaks the row, as a head or inside a sentence. */
    @Test
    fun namesAreShownAsTheListShowsAnItemsName() {
        val b = Bed()
        val vault = hostile("Ops")
        val person = hostile("Kim")
        val server = hostile("Sam")
        b.api.shared = listOf(
            row("n", name = vault, role = RoleInVault.OWNER, owner = PersonName.Contact(person), offer = OwnershipOfferRow(PersonName.Contact(person), toMe = false, expiresAtMs = DAY_MS)),
            row("u", owner = PersonName.Unverified(server), offer = OwnershipOfferRow(PersonName.Unverified(server), toMe = false, expiresAtMs = DAY_MS)),
            row("c", name = null, log = VaultLogState.CONFIRM_FIRST, sharedBy = PersonName.Unverified(server)),
            row("k", name = null, log = VaultLogState.CONNECT_FIRST, sharedBy = PersonName.Unverified(server)),
            row("r", readOnlyLine = CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, vault, vault)),
        )
        b.seen()
        b.open()
        val p = IphoneSharingRows
        fun line(v: String, part: String) = b.line(p.vaultRowId(v, part))
        assertEquals(ItemText.label(vault), b.vaultEntry(p.vaultRowId("n", p.NAME)).title.shown())
        fun ownerLine(v: String) = b.vaultEntry(p.vaultRowId(v, p.NAME)).detail?.shown()?.substringAfter("\n", "")
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_OWNER, ItemText.label(person)).shown(), ownerLine("n"))
        assertEquals(
            IphoneText.approvedNamed(IphoneApproved.OWNERSHIP_OFFER_NOTE, NameSlot.said(ItemText.label(person)), NameSlot.said(ItemText.label(vault)), NameSlot.said(daySlot(DAY_MS))).shown(),
            line("n", p.OFFER).text.shown(),
        )
        val unverified = CopyKey.MEMBER_UNVERIFIED.english + ": " + ItemText.label(server)
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_OWNER, unverified).shown(), ownerLine("u"))
        assertEquals(listOf(unverified), ph(line("u", p.OFFER).text, "offer").args)
        assertEquals(IphoneText.approved(IphoneApproved.INCOMING_CONFIRM_FIRST, ItemText.label(server)).shown(), line("c", p.LOG).text.shown())
        assertEquals(IphoneText.of(CopyKey.INCOMING_CONNECT_FIRST, ItemText.label(server)).shown(), line("k", p.LOG).text.shown())
        assertEquals(IphoneText.of(CopyKey.MOVE_WAITING_READ_ONLY, ItemText.label(vault), ItemText.label(vault)).shown(), line("r", p.READ_ONLY).text.shown())
        val bad = Char(0x202E)
        for (row in b.page().take(200)) {
            val text = when (row) {
                is IphoneRow.Line -> row.text
                is IphoneRow.Title -> row.text
                else -> null
            } ?: continue
            val words = (text as? IphoneText.Ph)?.args?.joinToString("|") ?: text.shown()
            assertFalse(bad in words || '\n' in words, row.id)
        }
        b.crashes.none()
    }

    /** Attack: two vaults sharing a row id by their name or by an id the id-making folds together; an id outside the vault's. */
    @Test
    fun everyRowIdIsTheVaultsAndNoneStandsTwice() {
        val b = Bed()
        b.api.shared = listOf(
            row("a.b", name = "Same", owner = PersonName.Contact("Kim")),
            row("a_b", name = "Same", owner = PersonName.Contact("Kim")),
            row("a b", name = "Same", owner = PersonName.Contact("Kim")),
        )
        b.seen()
        b.open()
        val ids = b.ids(b.drawn())
        assertEquals(ids.distinct(), ids, "$ids")
        for (id in ids) assertTrue(id.startsWith("vault."), id)
        val names = listOf("a.b", "a_b", "a b").map { IphoneSharingRows.vaultRowId(it, IphoneSharingRows.NAME) }
        assertEquals(3, names.distinct().size, "$names")
        for (n in names) assertTrue(n in ids, "$n: $ids")
        b.crashes.none()
    }

    /** Attack: the page outliving a lock, a new content or the model's end; an open over another page or while busy; a vault kept after it left. */
    @Test
    fun thePageGoesAsSettingsGoesAndFollowsTheSnapshot() {
        val b = Bed()
        b.open()
        b.lock()
        assertFalse(b.m.sharingHeld, "the lock lets it go")
        b.unlock()
        assertFalse(b.m.sharingOnShow(), "after the unlock")
        assertTrue(IphoneVaultRows.SEARCH in b.ids() && BACK !in b.ids(), "the list: ${b.ids()}")

        val c = Bed()
        c.open()
        c.api.other = true
        c.seen()
        assertFalse(c.m.sharingHeld, "a new content lets it go")
        assertTrue(IphoneVaultRows.SEARCH in c.ids(), "the list: ${c.ids()}")

        val d = Bed()
        d.open()
        d.m.close()
        assertFalse(d.m.sharingHeld, "the end lets it go")

        val e = Bed()
        val id = e.seedItem()
        e.screens.actions.openItem(id)
        e.screens.actions.openSharing()
        assertFalse(e.m.sharingHeld, "the item's page")
        e.screens.actions.openItemEditor(id)
        e.seen()
        e.screens.actions.openSharing()
        assertFalse(e.m.sharingHeld, "the item's editor")
        e.screens.actions.closeItem()
        e.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(e.m.addingOnShow(), "the bed: the editor")
        e.screens.actions.openSharing()
        assertFalse(e.m.sharingHeld, "the new item's editor")

        val f = Bed()
        f.trashOpen()
        f.screens.actions.openSharing()
        assertFalse(f.m.sharingHeld, "the Trash")

        val g = Bed()
        g.screens.actions.openHealth()
        g.seen()
        assertTrue(g.m.healthOnShow(), "the bed: health")
        g.screens.actions.openSharing()
        assertFalse(g.m.sharingHeld, "health")
        val h = Bed()
        h.screens.actions.openSettings()
        assertTrue(h.m.settingsOnShow(), "the bed: Settings")
        h.screens.actions.openSharing()
        assertTrue(h.m.sharingOnShow(), "Settings: the page opens over it")
        assertTrue(h.m.settingsOnShow(), "Settings: still held under the page")
        val i = Bed()
        i.screens.actions.openImportSource()
        assertTrue(i.m.importSourceOnShow(), "the bed: the import's page")
        i.screens.actions.openSharing()
        assertFalse(i.m.sharingHeld, "the import's page")

        val j = Bed()
        // One content handed from here on, so that its busy state below turns without a new content: Settings stands only
        // for the content it was opened for.
        j.api.other = true
        j.seen()
        j.screens.actions.openSettings()
        j.seen()
        assertTrue(j.m.settingsOnShow(), "the bed: Settings")
        j.api.busy = true
        j.seen()
        assertFalse(j.press(IphoneVaultRows.SETTINGS_PAGES_SHARING, j.drawn()).enabled, "busy: not enabled")
        j.screens.actions.openSharing()
        assertFalse(j.m.sharingHeld, "busy")
        j.api.busy = false
        j.api.stateBusy = true
        j.seen()
        assertFalse(j.press(IphoneVaultRows.SETTINGS_PAGES_SHARING, j.drawn()).enabled, "the content busy: not enabled")
        j.screens.actions.openSharing()
        assertFalse(j.m.sharingHeld, "the content busy")
        j.api.stateBusy = false
        j.seen()
        j.screens.actions.openSharing()
        assertTrue(j.m.sharingOnShow(), "free again")

        val k = Bed()
        k.api.shared = listOf(row("stays", name = "Stays"), row("leaves", name = "Leaves"))
        k.seen()
        k.open()
        assertTrue(k.vaultParts("leaves").isNotEmpty(), "the bed: both")
        k.api.shared = listOf(row("stays", name = "Stays"))
        k.seen()
        assertTrue(k.vaultParts("leaves").isEmpty(), "gone at the next drawing: ${k.ids()}")
        assertTrue(k.vaultParts("stays").isNotEmpty())
        for (bed in listOf(b, c, d, e, f, g, h, i, j, k)) bed.crashes.none()
    }

    /** Attack: the model's close or a new content leaving the page for the next opening. */
    @Test
    fun theNextOpeningOfTheVaultStartsOnTheList() {
        val b = Bed()
        b.open()
        b.api.other = true
        b.seen()
        b.api.other = false
        b.seen()
        assertFalse(b.m.sharingOnShow(), "not there again")
        assertTrue(IphoneVaultRows.SEARCH in b.ids() && BACK !in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Three different days: each slot carries its own field's day, never another's. */
    @Test
    fun eachDaySlotCarriesItsOwnField() {
        val d1 = DAY_MS
        val d2 = d1 + 9L * 86_400_000L
        val d3 = d1 + 23L * 86_400_000L
        val b = Bed()
        b.api.shared = listOf(
            row(
                "d",
                role = RoleInVault.OWNER,
                deleted = true,
                purgeAtMs = d1,
                heldUntilMs = d2,
                offer = OwnershipOfferRow(PersonName.Contact("Lee"), toMe = false, expiresAtMs = d3),
            ),
        )
        b.seen()
        b.open()
        val p = IphoneSharingRows
        assertEquals(3, listOf(daySlot(d1), daySlot(d2), daySlot(d3)).distinct().size, "the bed: three days")
        assertEquals(listOf(daySlot(d1)), assertIs<IphoneText.Ph>(b.line(p.vaultRowId("d", p.DELETED)).text).args, "grace end")
        assertEquals(listOf(daySlot(d2)), assertIs<IphoneText.Ph>(b.line(p.vaultRowId("d", p.HELD_UNTIL)).text).args, "held until")
        assertEquals(
            IphoneText.approvedNamed(IphoneApproved.OWNERSHIP_OFFER_NOTE, NameSlot.said("Lee"), NameSlot.said("Team"), NameSlot.said(daySlot(d3))).shown(),
            b.line(p.vaultRowId("d", p.OFFER)).text.shown(),
        )
        b.crashes.none()
    }
}
