package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ServerPolicy
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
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

/** The open vault's Settings: the press on the list, its page with a way back, and every road that lets the page go. */
class IphoneSettingsPageTest {
    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance over the same vault. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var stateBusy = false
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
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
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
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
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun seedItem(): String {
            fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            seen()
            return fakeContent().state.items.single().itemId
        }

        /** One item deleted and the Trash open through the list's press. */
        fun trashOpen() {
            val id = seedItem()
            crashes.scope.launch { fakeContent().deleteItem(id) }
            seen()
            tap(IphoneVaultRows.TRASH)
            assertNotNull(m.contentState.value?.trash, "the bed: the Trash")
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val TITLE = "vault.settings.title"
        const val EMAIL = "vault.settings.email"
        const val ID_FIELD = "vault.settings.accountId"
        const val ID_COPY = "vault.settings.accountId.copy"
        const val ID_LINE = "vault.settings.accountId.line"
        const val LEFT_OUT = "vault.settings.askingLeftOut"
        const val POLICY = "vault.settings.policy."
        const val MORE = "vault.settings.more.notDrawn"
        const val SERVER = "vault.settings.server."
        const val LOCK = "vault.settings.lock"
        const val SIGN_OUT = "vault.settings.signOut"
        val APPEARANCE = listOf(
            "vault.settings.appearance.title", "vault.settings.appearance.line", "vault.settings.appearance.auto",
            "vault.settings.appearance.light", "vault.settings.appearance.dark",
        )

        /** The rows of the list that never stand on the page. */
        val LIST_ONLY = listOf(
            IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneVaultRows.EMPTY, IphoneVaultRows.ADD, IphoneVaultRows.SORT,
            IphoneVaultRows.KIND, IphoneVaultRows.VAULT_IN, IphoneVaultRows.MORE, IphoneVaultRows.TRASH, IphoneVaultRows.SYNC_NOW,
            IphoneVaultRows.LOCK, SETTINGS,
        )

        fun policy(known: Boolean, lock: Int, clip: Int, kept: CopyLine?) = ServerPolicy(known, lock, clip, true, 0L, 0L, kept)
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /** The page's rows from its way back on. */
    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** Attack: the press out of place, twice, loud; the page missing a part, out of order, or with a row of the list. */
    @Test
    fun thePressStandsBeforeTheLockAndOpensThePageInAndroidsOrder() {
        val b = Bed()
        val ids = b.ids()
        assertEquals(1, ids.count { it == SETTINGS }, "once: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.LOCK) - 1, ids.indexOf(SETTINGS), "directly before the lock: $ids")
        val p = b.press(SETTINGS)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertEquals(IphonePlaceholder.SETTINGS, ph(p.label, "label").placeholder)
        assertTrue(p.enabled, "free: enabled")
        assertFalse(IphoneVaultRows.MORE in ids, "nothing of the list is left undrawn")
        assertFalse(b.busyList().let { l -> b.press(SETTINGS, l).enabled }, "busy: not enabled")

        b.open()
        val policyIds = b.ids().filter { it.startsWith(POLICY) }
        assertEquals((0 until policyIds.size).map { "$POLICY$it" }, policyIds, "numbered in order")
        assertTrue(policyIds.isNotEmpty(), "the policy's lines")
        val backup = listOf(IphoneVaultRows.SETTINGS_BACKUP_TITLE, IphoneVaultRows.SETTINGS_BACKUP_BACKUP, IphoneVaultRows.SETTINGS_BACKUP_CSV)
        val server = b.ids().filter { it.startsWith(SERVER) }
        assertTrue(server.isNotEmpty(), "the server's section")
        assertEquals(listOf(BACK, TITLE, EMAIL, ID_FIELD, ID_COPY, ID_LINE) + server + APPEARANCE + policyIds + backup + listOf(IphoneAutofillRows.TITLE, IphoneAutofillRows.LINE, IphoneQuickUnlockRows.TITLE, IphoneQuickUnlockRows.LINE, IphoneQuickUnlockRows.TURN_OFF, IphoneTwoStepRows.TITLE, IphoneTwoStepRows.OPEN, IphoneDevicesRows.OPEN, IphonePassChangeRows.OPEN, IphoneRecoveryRows.OPEN, IphoneVaultRows.SETTINGS_PRIVACY, IphoneDeletionRows.OPEN, LOCK, SIGN_OUT), page(b))
        for (id in LIST_ONLY) assertFalse(id in b.ids(), "not on the page: $id")

        val back = assertIs<IphoneRow.Back>(b.all().single { it.id == BACK })
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(back.label, "back").placeholder)
        assertEquals(IphonePlaceholder.SETTINGS, ph(assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE }).text, "title").placeholder)
        assertEquals(IphonePlaceholder.ACCOUNT_ID_TITLE, ph(assertIs<IphoneRow.Field>(b.all().single { it.id == ID_FIELD }).label, "id label").placeholder)
        assertEquals(IphonePlaceholder.ACCOUNT_ID_LINE, ph(b.line(ID_LINE).text, "id line").placeholder)
        assertFalse(MORE in page(b), "no line stands for something not drawn")
        for (id in policyIds) assertEquals(IphoneLineLook.QUIET, b.line(id).look, id)
        val lock = b.press(LOCK)
        assertEquals(IphonePlaceholder.LOCK, ph(lock.label, "lock").placeholder)
        b.crashes.none()
    }

    /** Attack: the way back leaving the page, or the list coming back with its search and filters lost. */
    @Test
    fun theWayBackDrawsTheListAsItWas() {
        val b = Bed()
        b.seedItem()
        b.screens.actions.toggleListSort()
        b.screens.actions.askListKinds()
        b.screens.actions.chooseListKind("note")
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Pla")
        b.seen()
        assertEquals("Pla", b.m.contentState.value?.query, "the bed: searched")
        val before = b.ids()
        val kind = b.m.listKind
        val recent = b.m.listByRecent
        b.open()
        b.back()
        assertFalse(b.m.settingsOnShow(), "closed")
        assertEquals(before, b.ids(), "the list as it was")
        assertEquals(kind, b.m.listKind)
        assertEquals(recent, b.m.listByRecent)
        assertEquals("Pla", b.m.contentState.value?.query)
        b.seen()
        b.screens.rows
        assertEquals("Pla", b.m.contentState.value?.query, "the field holds it too")
        b.crashes.none()
    }

    /** Attack: the ID grouped otherwise than Android groups it, at any length. */
    @Test
    fun theAccountIdIsGroupedAsAndroidGroupsIt() {
        val id32 = "0123456789abcdef0123456789abcdef"
        assertEquals("0123 4567 89ab cdef\n0123 4567 89ab cdef", IphoneVaultRows.accountIdGroups(id32))
        assertEquals("", IphoneVaultRows.accountIdGroups(""))
        assertEquals("abcd e", IphoneVaultRows.accountIdGroups("abcde"))
        assertEquals("0123 4567 89ab cdef\n0123 4567 89ab cdef\nz", IphoneVaultRows.accountIdGroups(id32 + "z"))

        val b = Bed()
        b.open()
        val account = assertNotNull(b.api.snapshot.account)
        assertEquals(IphoneVaultRows.accountIdGroups(account.accountId), assertIs<IphoneText.Plain>(assertIs<IphoneRow.Field>(b.all().single { it.id == ID_FIELD }).value).text)
        val email = b.line(EMAIL)
        assertEquals(account.email, assertIs<IphoneText.Plain>(email.text).text)
        assertEquals(IphoneLineLook.PLAIN, email.look)
        // Nothing else of the account is drawn: every other row is a placeholder or the policy's own lines (the server's
        // section draws the server's own values and is pinned by its own cases).
        val shown = assertNotNull(b.api.snapshot.account).policy
        val policyTexts = IphoneVaultRows.policyLines(shown).map { it.shown() }
        assertEquals(policyTexts, b.all().filter { it.id.startsWith(POLICY) }.map { assertIs<IphoneRow.Line>(it).text.shown() }, "the policy's lines")
        for (r in b.all().filter { it.id in page(b) && it.id != EMAIL && it.id != ID_FIELD &&!it.id.startsWith(POLICY) && !it.id.startsWith(SERVER) }) {
            val text = when (r) {
                is IphoneRow.Line -> r.text
                is IphoneRow.Title -> r.text
                is IphoneRow.Back -> r.label
                is IphoneRow.Press -> r.label
                is IphoneRow.Pick -> r.label
                else -> null
            }
            val t = assertNotNull(text, r.id)
            assertTrue(t is IphoneText.Ph, "${r.id}: a placeholder")
        }
        b.crashes.none()
    }

    /** Attack: the policy's lines built otherwise than Android builds them. */
    @Test
    fun thePolicyLinesAreBuiltAsAndroidBuildsThem() {
        val read = IphoneVaultRows.policyLines(policy(true, 300, 30, null))
        assertEquals(2, read.size)
        assertEquals(IphonePlaceholder.POLICY_AUTO_LOCK, ph(read[0], "lock").placeholder)
        assertEquals(listOf("300"), ph(read[0], "lock").args)
        assertEquals(IphonePlaceholder.POLICY_CLIPBOARD, ph(read[1], "clip").placeholder)
        assertEquals(listOf("30"), ph(read[1], "clip").args)

        val kept = CopyLine.of(CopyKey.POLICY_CAPTURES_KEPT_SEALED)
        val ones = IphoneVaultRows.policyLines(policy(false, 1, 1, kept))
        assertEquals(4, ones.size)
        assertEquals(IphonePlaceholder.POLICY_AUTO_LOCK_ONE, ph(ones[0], "lock").placeholder)
        assertEquals(IphonePlaceholder.POLICY_CLIPBOARD_ONE, ph(ones[1], "clip").placeholder)
        assertEquals(IphonePlaceholder.POLICY_NOT_READ, ph(ones[2], "not read").placeholder)
        assertEquals(IphoneSentences.line(kept).shown(), ones[3].shown())
    }

    /** Attack: the stopped note missing on a stopped copy, or standing on one that is not stopped. */
    @Test
    fun theStoppedNoteStandsExactlyWhileTheCopyIsStopped() {
        val b = Bed()
        b.open()
        assertTrue(assertNotNull(b.api.snapshot.account).restoredStop.isEmpty(), "the bed: not stopped")
        assertFalse(LEFT_OUT in b.ids(), "${b.ids()}")

        val c = Bed()
        c.fakeContent().stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        val ids = page(c)
        val server = ids.filter { it.startsWith(SERVER) }
        assertEquals(ids.indexOf(ID_LINE) + 1 + server.size + APPEARANCE.size, ids.indexOf(LEFT_OUT), "after the ID, the server's section and appearance: $ids")
        assertEquals(APPEARANCE, ids.subList(ids.indexOf(ID_LINE) + 1 + server.size, ids.indexOf(LEFT_OUT)), "appearance between: $ids")
        assertEquals(ids.indexOf(LEFT_OUT) + 1, ids.indexOf("${POLICY}0"), "before the policy: $ids")
        val note = c.line(LEFT_OUT)
        assertEquals(IphonePlaceholder.SETTINGS_ASKING_LEFT_OUT, ph(note.text, "note").placeholder)
        assertEquals(IphoneLineLook.QUIET, note.look)
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the page opened over an item's page, an editor, the new item's editor or the Trash, or while busy. */
    @Test
    fun anOpenIsRefusedWhileAnotherPageStandsOrWhileBusy() {
        val b = Bed()
        val id = b.seedItem()
        b.screens.actions.openItem(id)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        b.screens.actions.openSettings()
        assertFalse(b.m.settingsOnShow(), "the item's page")
        b.screens.actions.openItemEditor(id)
        b.seen()
        b.screens.actions.openSettings()
        assertFalse(b.m.settingsOnShow(), "the item's editor")
        b.screens.actions.closeItem()

        b.screens.actions.askAddKinds()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        b.screens.actions.openSettings()
        assertFalse(b.m.settingsOnShow(), "the new item's editor")

        val c = Bed()
        c.trashOpen()
        c.screens.actions.openSettings()
        assertFalse(c.m.settingsOnShow(), "the Trash")
        assertFalse(c.ids().any { it.startsWith(SETTINGS) }, "${c.ids()}")

        val d = Bed()
        d.api.busy = true
        d.seen()
        d.screens.actions.openSettings()
        assertFalse(d.m.settingsOnShow(), "busy")
        d.api.busy = false
        d.seen()
        d.screens.actions.openSettings()
        assertTrue(d.m.settingsOnShow(), "free again")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: the page opened while only the content is busy, the engine free. */
    @Test
    fun anOpenIsRefusedWhileOnlyTheContentIsBusy() {
        val b = Bed()
        b.api.stateBusy = true
        b.seen()
        assertFalse(b.api.snapshot.busy, "the bed: the engine free")
        assertTrue(assertNotNull(b.m.content.value).state.busy, "the bed: the content busy")
        assertFalse(b.press(SETTINGS).enabled, "drawn not enabled")
        b.screens.actions.openSettings()
        assertFalse(b.m.settingsOnShow(), "a direct call opens nothing")
        assertFalse(b.m.settingsHeld)
        assertFalse(b.ids().any { it.startsWith("$SETTINGS.") }, "${b.ids()}")
        b.api.stateBusy = false
        b.seen()
        b.screens.actions.openSettings()
        assertTrue(b.m.settingsOnShow(), "free again")
        b.crashes.none()
    }

    /** Attack: an open leaving the list's choices asked behind the page. */
    @Test
    fun anOpenClosesTheListsChoices() {
        val b = Bed()
        b.screens.actions.askListKinds()
        b.screens.actions.openSettings()
        assertFalse(b.m.listKindsAsked, "kinds")
        b.screens.actions.closeSettings()
        b.screens.actions.askAddKinds()
        b.screens.actions.openSettings()
        assertFalse(b.m.addKindsAsked, "kinds of a new item")
        b.crashes.none()
    }

    /** Attack: the page outliving a lock, a new content or the model's end; its lock not locking, or pressable while busy. */
    @Test
    fun aLockANewContentAndTheEndLetThePageGo() {
        val b = Bed()
        b.open()
        b.lock()
        assertFalse(b.m.settingsHeld, "the lock lets it go")
        b.unlock()
        assertFalse(b.m.settingsOnShow(), "after the unlock")
        assertTrue(IphoneVaultRows.SEARCH in b.ids() && BACK !in b.ids(), "the list: ${b.ids()}")

        val c = Bed()
        c.open()
        c.api.other = true
        c.seen()
        assertFalse(c.m.settingsHeld, "a new content lets it go")
        assertTrue(IphoneVaultRows.SEARCH in c.ids(), "the list: ${c.ids()}")

        val d = Bed()
        d.open()
        d.m.close()
        assertFalse(d.m.settingsHeld, "the end lets it go")

        val e = Bed()
        e.open()
        assertFalse(e.press(LOCK, e.busyList()).enabled, "busy: not enabled")
        assertTrue(e.press(LOCK).enabled, "free: enabled")
        e.tap(LOCK)
        assertEquals(AppPhase.LOCKED, e.api.snapshot.phase, "locked")
        assertFalse(e.m.settingsHeld, "let go")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
        e.crashes.none()
    }

    /** Attack: a list action called with the page open leaving two pages drawn, or losing the page underneath. */
    @Test
    fun theListsActionsWithThePageOpenDrawOnePageAtATime() {
        val b = Bed()
        val id = b.seedItem()
        b.open()
        b.screens.actions.openItem(id)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the item opens")
        assertFalse(b.ids().any { it.startsWith("$SETTINGS.") }, "only the item's page: ${b.ids()}")
        b.screens.actions.closeItem()
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")

        b.screens.actions.syncNow {}
        b.seen()
        assertTrue(b.m.settingsOnShow(), "a sync leaves the page")

        b.screens.actions.askAddKinds()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        val adding = assertNotNull(b.m.addingOnShow(), "the editor opens")
        assertFalse(b.ids().any { it.startsWith("$SETTINGS.") }, "only the editor: ${b.ids()}")
        b.screens.actions.askLeaveAddingItem(adding.number)
        b.screens.actions.leaveAddingItem(adding.number)
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")

        b.screens.actions.openTrash {}
        b.seen()
        assertNotNull(b.m.contentState.value?.trash, "the Trash opens")
        assertFalse(b.ids().any { it.startsWith("$SETTINGS.") }, "only the Trash: ${b.ids()}")
        assertTrue(IphoneVaultRows.TRASH_BACK in b.ids(), "${b.ids()}")
        b.screens.actions.closeTrash()
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")
        b.crashes.none()
    }

    /** Attack: an id twice, or one outside the vault's own. */
    @Test
    fun noIdStandsTwiceAndEveryIdIsTheVaults() {
        val b = Bed()
        b.fakeContent().stopAtJump()
        b.seen()
        b.open()
        val ids = b.ids()
        assertEquals(ids.distinct(), ids, "$ids")
        for (id in ids) assertTrue(id.startsWith("vault."), id)
        assertNull(ids.firstOrNull { it == IphoneVaultRows.LOCK }, "one lock")
        b.crashes.none()
    }
}
