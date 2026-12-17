package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The page mark of a row list: it differs between two pages a person would call different, and stays the same for
 * every drawing of one page, whatever is typed, ticked, said or asked on it.
 */
class IphonePageMarkTest {
    /** The content as handed, its items changed by [change] where one is set. */
    private class PageMarkChanged(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }
    }

    /** The fake, handing its open content through [PageMarkChanged], the same object for the same content. */
    private class PageMarkHands(val fake: FakeAppApi) : AppApi by fake {
        var handed: PageMarkChanged? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else PageMarkChanged(c).also { handed = it }
            }
    }

    private class PageMarkBed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = PageMarkHands(fake)
        var now = 1_000_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        /** Every mark this bed read, in order. */
        val marks = ArrayList<String>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun list(): IphoneRowList = screens.rows.also { marks += it.pageMark }
        fun mark(): String = list().pageMark
        fun key(): String = screens.rows.screenKey
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun choose(id: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun back(id: String) {
            assertIs<IphoneRow.Back>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun tickAfter(ms: Long) {
            now += ms
            m.tick()
            seen()
        }

        fun items(list: List<ItemSummary>?) {
            val h = assertNotNull(api.handed, "the bed: a content is handed")
            h.change = list?.let { l -> { s: ContentState -> s.withItems(l) } }
            seen()
        }

        fun openSettings() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val SETTINGS_BACK = "vault.settings.back"
        const val KIND = "vault.sortFilter.kind"
        const val SORT = "vault.sortFilter.sort"
        const val TWO_STEP_OPEN = "vault.settings.twoStep.open"
        const val TWO_STEP_CLOSE = "vault.settings.twoStep.close"
        const val TURN_ON_FIELD = "vault.settings.twoStep.turnOnPassword"
        const val TURN_ON = "vault.settings.twoStep.turnOn"
        const val TYPED_WORD = "k9-typed-pagemark"
        const val FIND = "k9-find-pagemark"

        fun ContentState.withItems(list: List<ItemSummary>): ContentState = ContentState(
            revision = revision, items = list, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun item(id: String, type: String, at: Long) = ItemSummary(id, "k9-name-$id", type, null, null, false, false, false, updatedAt = at)

        val THREE = listOf(item("a", "login", 5), item("b", "note", 9), item("c", "card", 5))
    }

    /** Attack: the list and Settings share one mark (they share one screen key), or the way back gives another mark. */
    @Test
    fun theListAndItsSettingsPageMarkDifferUnderOneKeyAndBackGivesTheListsMarkAgain() {
        val b = PageMarkBed()
        val listKey = b.key()
        val list = b.mark()
        assertTrue(list.isNotEmpty(), "a mark")
        b.openSettings()
        assertEquals(listKey, b.key(), "the bed: one screen key for both")
        val settings = b.mark()
        assertNotEquals(list, settings, "Settings is another page")
        b.back(SETTINGS_BACK)
        assertFalse(b.m.settingsOnShow(), "the bed: back on the list")
        assertEquals(list, b.mark(), "back: the list's mark again")
        b.openSettings()
        assertEquals(settings, b.mark(), "Settings again: its own mark again")
        b.crashes.none()
    }

    /** Attack: the list's mark moves while a person searches, filters, sorts, waits, or the items come and go. */
    @Test
    fun theListsPageMarkHoldsWhileSearchingFilteringTickingAndItemsComeAndGo() {
        val b = PageMarkBed()
        val list = b.mark()
        val key = b.key()
        b.marks.clear()

        // Typing into the search, a letter at a time, then clearing it.
        val letters = FIND.indices.map { FIND.substring(0, it + 1) } + ""
        assertTrue(letters.size < 100, "bounded")
        for (t in letters) {
            b.screens.typed(IphoneVaultRows.SEARCH, t)
            b.seen()
            b.mark()
        }
        // A kind filter, chosen and changed, and the sort turned, from the bar's Sort and filter menu.
        b.choose("$KIND.login")
        b.mark()
        b.choose("$SORT.recent")
        b.mark()
        b.choose("$KIND.all")
        b.mark()
        // The clock.
        repeat(5) {
            b.tickAfter(1000)
            b.mark()
        }
        // A new snapshot, items added and removed, one seeded by the engine.
        b.seen()
        b.mark()
        b.items(THREE)
        b.mark()
        b.items(THREE.take(1))
        b.mark()
        b.items(emptyList())
        b.mark()
        b.items(null)
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.mark()

        assertTrue(b.marks.size in 10..1000, "bounded: ${b.marks.size}")
        for (m in b.marks) assertEquals(list, m, "one page, one mark")
        assertEquals(key, b.key(), "the bed: one screen")
        assertFalse(b.m.settingsOnShow(), "the bed: the list still")
        b.crashes.none()
    }

    /** Attack: Settings' mark moves as its two-step card opens, its password is typed and sent, a setup starts, the clock ticks. */
    @Test
    fun settingsPageMarkHoldsWhileTheTwoStepCardOpensIsTypedIntoAndStartsASetup() {
        val b = PageMarkBed()
        val list = b.mark()
        b.openSettings()
        val settings = b.mark()
        b.marks.clear()

        b.tap(TWO_STEP_OPEN)
        val screen = assertNotNull(assertNotNull(b.api.snapshot.account).twoStep, "the bed: the card is open")
        b.mark()
        b.screens.typed(TURN_ON_FIELD, TYPED_WORD)
        b.mark()
        // Turn on pressed with a word the engine refuses: an answer is said on the card.
        b.press(TURN_ON).tap.press(mapOf(TURN_ON_FIELD to TYPED_WORD))
        b.seen()
        b.mark()
        b.tickAfter(1000)
        b.mark()
        // A setup started.
        b.m.run({ b.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
        b.seen()
        assertNotNull(b.api.snapshot.account?.twoStep?.enrolment, "the bed: a setup")
        b.mark()
        repeat(3) {
            b.tickAfter(1000)
            b.mark()
        }
        // The card closed and opened again.
        b.tap(TWO_STEP_CLOSE)
        assertNull(b.api.snapshot.account?.twoStep, "the bed: closed")
        b.mark()
        b.tap(TWO_STEP_OPEN)
        b.mark()

        assertTrue(b.marks.size in 8..1000, "bounded: ${b.marks.size}")
        for (m in b.marks) assertEquals(settings, m, "one page, one mark")
        assertTrue(b.m.settingsOnShow(), "the bed: Settings still")
        assertNotEquals(list, settings)
        b.crashes.none()
    }

    /** Attack: an item's page, its editor, a new item's editor, the Trash or Sharing drawn under the list's mark or one another's. */
    @Test
    fun anItemsPageItsEditorTheTrashAndSharingEachHaveAMarkOfTheirOwn() {
        val b = PageMarkBed()
        val item = b.fakeContent().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user", "k9-unseen-word", "https://bank.example")
        b.seen()
        val list = b.mark()

        b.screens.actions.openItem(item)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
        val page = b.mark()
        b.tickAfter(1000)
        assertEquals(page, b.mark(), "the item's page, drawn again")

        b.screens.actions.openItemEditor(item)
        b.seen()
        assertNotNull(b.screens.actions.itemOnShow?.editor, "the bed: the editor")
        val editor = b.mark()
        b.tickAfter(1000)
        assertEquals(editor, b.mark(), "the editor, drawn again")
        b.screens.actions.closeItem()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: closed")
        assertEquals(list, b.mark(), "the list again")

        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        b.seen()
        val editorNumber = assertNotNull(b.m.addingOnShow(), "the bed: a new item's editor").number
        val adding = b.mark()
        b.tickAfter(1000)
        assertEquals(adding, b.mark(), "the new item's editor, drawn again")
        b.screens.actions.askLeaveAddingItem(editorNumber)
        b.seen()
        assertEquals(adding, b.mark(), "the question for leaving asked over the new item's editor")
        b.screens.actions.leaveAddingItem(editorNumber)
        b.seen()
        assertNull(b.m.addingOnShow(), "the bed: the new item's editor closed")

        b.screens.actions.openTrash {}
        b.seen()
        assertNotNull(b.fakeContent().state.trash, "the bed: the Trash")
        val trash = b.mark()
        b.tickAfter(1000)
        assertEquals(trash, b.mark(), "the Trash, drawn again")
        b.screens.actions.closeTrash()
        b.seen()
        assertEquals(list, b.mark(), "the list again after the Trash")

        b.screens.actions.openSharing()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: Sharing")
        val sharing = b.mark()
        b.screens.actions.closeSharing()
        b.seen()

        b.openSettings()
        val settings = b.mark()

        val marks = listOf(list, page, editor, adding, trash, sharing, settings)
        assertEquals(marks.size, marks.toSet().size, "each page its own mark: $marks")
        b.crashes.none()
    }

    /** Attack: a screen before sign-in changes its mark at a redraw, or two such screens share one. */
    @Test
    fun eachScreenBeforeSignInKeepsOneMarkAndTwoScreensDiffer() {
        val scenes = listOf(FakeScene.FIRST_RUN, FakeScene.OWN_SERVER, FakeScene.INVITE_ENTRY, FakeScene.ADDRESS_MISMATCH, FakeScene.LOCKED)
        assertTrue(scenes.size < 50, "bounded")
        val byKey = HashMap<String, String>()
        for (scene in scenes) {
            val b = PageMarkBed(scene)
            val key = b.key()
            val first = b.mark()
            assertTrue(first.isNotEmpty(), "$scene: a mark")
            b.seen()
            assertEquals(first, b.mark(), "$scene: a new snapshot")
            b.tickAfter(1000)
            assertEquals(first, b.mark(), "$scene: a tick")
            // Whatever echoed input the screen draws, typed into.
            val inputs = b.all().filterIsInstance<IphoneRow.Input>().map { it.id }
            assertTrue(inputs.size < 100, "bounded")
            for (id in inputs) {
                b.screens.typed(id, TYPED_WORD)
                b.seen()
                assertEquals(first, b.mark(), "$scene: typed into $id")
            }
            assertEquals(key, b.key(), "the bed: $scene stands")
            val seenBefore = byKey[key]
            if (seenBefore != null) assertEquals(seenBefore, first, "one key, one mark")
            byKey[key] = first
            b.crashes.none()
        }
        assertTrue(byKey.size >= 2, "the bed: two screens at least: ${byKey.keys}")
        assertEquals(byKey.size, byKey.values.toSet().size, "two screens, two marks: $byKey")
    }

    /** Attack: a mark that carries an item's id or name, or the text typed into the search. */
    @Test
    fun noPageMarkHoldsAnItemsIdOrNameOrATypedText() {
        val b = PageMarkBed()
        val item = b.fakeContent().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user", "k9-unseen-word", "https://bank.example")
        b.seen()
        b.screens.typed(IphoneVaultRows.SEARCH, FIND)
        b.seen()
        b.mark()
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        b.seen()
        b.mark()
        b.screens.typed(IphoneVaultRows.SEARCH, "")
        b.seen()
        b.screens.actions.openItem(item)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
        b.mark()
        b.screens.actions.openItemEditor(item)
        b.seen()
        b.mark()
        b.screens.actions.closeItem()
        b.seen()
        b.mark()

        assertTrue(b.marks.size in 5..100, "bounded: ${b.marks.size}")
        for (m in b.marks) {
            assertFalse(item in m, "an item's id: $m")
            for (held in listOf(FIND, "Ban", "Bank", "k9-user", "bank.example")) assertFalse(held in m, "a typed or held text: $m")
        }
        b.crashes.none()
    }

    /** Attack: the gallery's pages no longer build. */
    @Test
    fun theGalleryStillBuildsEveryPageWithAPageMark() {
        val b = RowsBed()
        assertTrue(IphoneGallery.PAGES < 50, "bounded")
        for (p in 0 until IphoneGallery.PAGES) {
            val list = b.screens.gallery(p)
            assertTrue(list.rows.isNotEmpty(), "page $p")
            assertTrue(list.pageMark.isNotEmpty(), "page $p: a mark")
            assertTrue(b.all(list).none { it.id.startsWith("drawFailed.") }, "page $p built")
        }
        b.crashes.none()
    }
}
