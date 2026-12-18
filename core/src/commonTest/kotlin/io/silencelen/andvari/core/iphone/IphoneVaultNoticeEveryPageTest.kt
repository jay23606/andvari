package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.LiveUpdates
import io.silencelen.andvari.core.app.LiveUpdatesTrouble
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The live-updates line, the read-only vaults' lines and the content's own notice with its Close stand above every page
 * of the open vault, not on the list alone: the item's page, the editors, the Trash, Health, Settings, Sharing, the
 * import's pages and the export; the Sharing page says a read-only vault in that vault's own block instead of above
 * it. A notice that arrives while another page stands is drawn there, and its Close puts away
 * the notice drawn with it, from whichever page it is pressed.
 */
class IphoneVaultNoticeEveryPageTest {
    /** The content as handed, its state rebuilt by [change] where one is set, counting the closes of its notice. */
    private class Counting(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        var noticesPutAway = 0

        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }

        override fun dismissNotice() {
            noticesPutAway++
            inner.dismissNotice()
        }
    }

    /** The fake, handing its open content through [Counting] (the same object for the same content), its account with the live updates and the vaults a case sets. */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        var handed: Counting? = null
        var live: LiveUpdates? = null
        var shared: List<SharedVaultRow>? = null
        val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Counting(c).also { handed = it }
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account ?: return s
                if (live == null && shared == null) return s
                return AppSnapshot(s.phase, s.entry, s.locked, withAccount(a, shared ?: a.vaults, live ?: a.liveUpdates), s.instance, s.oldData, s.busy)
            }
    }

    /** What a case puts into the content's state: a notice, and an export or an import open. */
    private class Put(
        val notice: String? = null,
        val kind: ContentNoticeKind? = null,
        val mark: Long? = null,
        val exporting: ExportView? = null,
        val csvImport: CsvImportView? = null,
    )

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Hands(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        var put = Put()

        init {
            seen()
        }

        fun seen() {
            val s = api.snapshot
            api.followed.value = s
            m.onSnapshot(s)
        }

        fun content(): Counting = assertNotNull(api.handed, "the bed: a content is handed")
        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }

        /** Puts [p] into the content's state and reads the snapshot again. */
        fun put(p: Put) {
            put = p
            val now = p
            content().change = if (now.notice == null && now.exporting == null && now.csvImport == null) null else { s -> rebuilt(s, now) }
            seen()
        }

        /** The account's lines: live updates not connected, and two vaults of three read only here. */
        fun lines() {
            api.live = LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.BROKEN)
            api.shared = listOf(
                row(VAULT_ONE, CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, NAME_ONE, NAME_ONE)),
                row(VAULT_TWO, null),
                row(VAULT_THREE, CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, NAME_THREE, NAME_THREE)),
            )
            seen()
        }

        fun seedItem(): String {
            fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, ITEM_NAME, "k9-body")
            seen()
            return content().state.items.single().itemId
        }

        fun close(mark: Long): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == "$NOTICE_PREFIX$mark.close" }, "close $mark")
    }

    /** One page of the open vault: its name, the id of a row only it draws, and how a case opens it. */
    private class Page(val name: String, val mark: String, val open: (Bed) -> Unit)

    private val pages: List<Page> = listOf(
        Page("item", ITEM_BACK) { b -> b.actions.openItem(b.seedItem()) },
        Page("editor", EDITOR) { b ->
            val id = b.seedItem()
            b.actions.openItem(id)
            b.seen()
            b.actions.openItemEditor(id)
        },
        Page("new item", NEW_ITEM) { b ->
            b.actions.openAddingItem("login")
        },
        Page("trash", TRASH) { b -> b.actions.openTrash {} },
        Page("health", HEALTH) { b -> b.actions.openHealth() },
        Page("settings", SETTINGS) { b -> b.actions.openSettings() },
        Page("sharing", SHARING) { b -> b.actions.openSharing() },
        Page("import source", IMPORT_SOURCE) { b -> b.actions.openImportSource() },
        Page("import", IMPORT) { b -> b.put(Put(csvImport = importView())) },
        Page("export", EXPORT) { b -> b.put(Put(exporting = exportView())) },
    )

    /** Opens [page] on a fresh bed and checks that it stands. */
    private fun opened(page: Page): Bed {
        val b = Bed()
        page.open(b)
        b.seen()
        assertTrue(at(b.ids(), page.mark) >= 0, "the bed: ${page.name} stands: ${b.ids()}")
        return b
    }

    /** Where the row [mark] names, or the first row under it, stands in [ids]; -1 where none does. */
    private fun at(ids: List<String>, mark: String): Int = ids.indexOfFirst { it == mark || it.startsWith("$mark.") }

    private fun noticeIds(ids: List<String>): List<String> = ids.filter { it.startsWith(NOTICE_PREFIX) }

    /** Attack: a page of the open vault on which the three groups of lines are missing, out of order, or in other looks. */
    @Test
    fun everyPageOfTheOpenVaultDrawsTheLinesAndTheNoticeAbove() {
        for ((n, page) in pages.withIndex()) {
            val b = opened(page)
            b.lines()
            val mark = 60L + n
            b.put(Put(notice = "k9-notice-$n", kind = ContentNoticeKind.REFUSED, mark = mark, exporting = b.put.exporting, csvImport = b.put.csvImport))
            val rows = b.all()
            val ids = b.ids()
            assertTrue(at(ids, page.mark) >= 0, "${page.name}: still the page: $ids")
            // The Sharing page says a read-only vault in the vault's own block only, as Android's Sharing screen does.
            val readOnlyAbove = if (page.name == "sharing") emptyList() else listOf("${READ_ONLY_PREFIX}0", "${READ_ONLY_PREFIX}1")
            val trio = listOf(LIVE) + readOnlyAbove + listOf("$NOTICE_PREFIX$mark.0", "$NOTICE_PREFIX$mark.close")
            assertEquals(trio, ids.take(trio.size), "${page.name}: first, in Android's order: $ids")
            if (page.name == "sharing") assertTrue(ids.none { it.startsWith(READ_ONLY_PREFIX) }, "${page.name}: none above: $ids")
            assertTrue(at(ids, page.mark) > trio.size - 1,"${page.name}: the page's rows after them")
            assertEquals(ids.size, ids.toSet().size, "${page.name}: no id twice: $ids")
            // Health draws one part at a time under its tabs: the same check runs under each of the three.
            if (page.name == "health") {
                for (part in listOf("passwords", "duplicates", "checked")) {
                    b.tab(part)
                    val partIds = b.ids()
                    assertEquals(partIds.size, partIds.toSet().size, "${page.name} $part: no id twice: $partIds")
                }
            }

            val live = assertIs<IphoneRow.Line>(rows.single { it.id == LIVE }, page.name)
            assertEquals(IphoneLineLook.QUIET, live.look, page.name)
            assertEquals(IphoneSentences.line(assertNotNull(b.api.snapshot.account?.liveUpdates?.line)).shown(), live.text.shown(), page.name)
            val wanted = assertNotNull(b.api.shared).mapNotNull { it.readOnlyLine }
            for ((i, want) in (if (page.name == "sharing") emptyList() else wanted).withIndex()) {
                val l = assertIs<IphoneRow.Line>(rows.single { it.id == "$READ_ONLY_PREFIX$i" }, page.name)
                assertEquals(IphoneLineLook.QUIET, l.look, page.name)
                assertEquals(IphoneSentences.line(want).shown(), l.text.shown(), page.name)
            }
            val said = assertIs<IphoneRow.Line>(rows.single { it.id == "$NOTICE_PREFIX$mark.0" }, page.name)
            assertEquals("k9-notice-$n", assertIs<IphoneText.Plain>(said.text, page.name).text, page.name)
            assertEquals(IphoneLineLook.ERROR, said.look, page.name)
            val close = b.close(mark)
            assertEquals(IphonePressStyle.QUIET, close.style, page.name)
            assertEquals(IphonePlaceholder.CLOSE, assertIs<IphoneText.Ph>(close.label, page.name).placeholder, page.name)
            assertTrue(close.enabled, page.name)

            // An information notice in the plain look, and nothing else of the page moved by the lines.
            b.put(Put(notice = "k9-done-$n", kind = ContentNoticeKind.DONE, mark = mark + 100, exporting = b.put.exporting, csvImport = b.put.csvImport))
            val done = assertIs<IphoneRow.Line>(b.all().single { it.id == "$NOTICE_PREFIX${mark + 100}.0" }, page.name)
            assertEquals(IphoneLineLook.PLAIN, done.look, page.name)
            val withAll = b.ids()
            // The same vaults (the Sharing page marks a read-only vault in its own rows too), no live-updates line, no
            // notice: the page's own rows are the same either way.
            b.api.live = null
            b.put(Put(exporting = b.put.exporting, csvImport = b.put.csvImport))
            val without = b.ids()
            val pageOwn: (String) -> Boolean = { it != LIVE && !it.startsWith(READ_ONLY_PREFIX) && !it.startsWith(NOTICE_PREFIX) }
            assertTrue(without.none { it == LIVE || it.startsWith(NOTICE_PREFIX) }, "${page.name}: $without")
            assertEquals(without.filter(pageOwn), withAll.filter(pageOwn), "${page.name}: the page's own rows as they were")
            b.crashes.none()
        }
    }

    /** Attack: a refused write said while the item's page stands, replaced before the list is back, and so never drawn. */
    @Test
    fun aRefusedWriteSaidOnTheItemsPageIsDrawnThereAndSoIsTheNoticeThatReplacesIt() {
        val b = opened(pages.single { it.name == "item" })
        b.put(Put(notice = "k9-refused-one", kind = ContentNoticeKind.REFUSED, mark = 31L))
        val first = b.all()
        assertEquals(listOf("${NOTICE_PREFIX}31.0", "${NOTICE_PREFIX}31.close"), noticeIds(first.map { it.id }))
        assertEquals(1, first.count { it is IphoneRow.Line && it.text.shown() == "k9-refused-one" }, "drawn once")
        assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(first.single { it.id == "${NOTICE_PREFIX}31.0" }).look)
        assertTrue(ITEM_BACK in first.map { it.id }, "still the item's page")

        b.put(Put(notice = "k9-refused-two", kind = ContentNoticeKind.REFUSED, mark = 32L))
        val second = b.all()
        assertEquals(listOf("${NOTICE_PREFIX}32.0", "${NOTICE_PREFIX}32.close"), noticeIds(second.map { it.id }))
        assertEquals(1, second.count { it is IphoneRow.Line && it.text.shown() == "k9-refused-two" }, "drawn once")
        assertEquals(0, second.count { it is IphoneRow.Line && it.text.shown() == "k9-refused-one" }, "the first is gone with its notice")
        assertTrue(ITEM_BACK in second.map { it.id }, "still the item's page")
        b.crashes.none()
    }

    /** Attack: a Close on the item's page that reaches no content, or a Close kept from the list's earlier notice that puts away the newer one. */
    @Test
    fun closeOnTheItemsPagePutsAwayTheNoticeOnShowAndAKeptOlderCloseNothing() {
        val b = Bed()
        val id = b.seedItem()
        b.put(Put(notice = "k9-older", kind = ContentNoticeKind.REFUSED, mark = 41L))
        val kept = b.close(41L)

        b.put(Put(notice = "k9-newer", kind = ContentNoticeKind.REFUSED, mark = 42L))
        b.actions.openItem(id)
        b.seen()
        assertTrue(ITEM_BACK in b.ids(), "the bed: the item's page")
        kept.tap.press(emptyMap())
        b.actions.dismissContentNotice(41L)
        b.seen()
        assertEquals(0, b.content().noticesPutAway, "a Close of the older notice puts nothing away")
        assertEquals(42L, b.content().state.noticeToken, "the newer still stands")

        b.close(42L).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.content().noticesPutAway, "the item page's Close reaches the content once")
        b.crashes.none()
    }

    /**
     * Attack: a Close drawn on one page and pressed after an item's page opened or closed acting, or the same notice's
     * Close drawn on the new page acting on nothing. The pages of one opening share the list's key, but an item's page
     * that opens or closes makes every tap of a list drawn before it do nothing; the new page's own Close puts the
     * notice away, once.
     */
    @Test
    fun aCloseKeptAcrossAnItemsPageDoesNothingAndTheNewPagesCloseActs() {
        val b = Bed()
        val id = b.seedItem()
        b.put(Put(notice = "k9-kept", kind = ContentNoticeKind.REFUSED, mark = 51L))
        val fromList = b.close(51L)
        b.actions.openItem(id)
        b.seen()
        assertTrue(ITEM_BACK in b.ids(), "the bed: the item's page")
        fromList.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.content().noticesPutAway, "the list's Close, pressed on the item's page, does nothing")
        b.close(51L).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.content().noticesPutAway, "the item page's own Close puts its notice away")

        b.put(Put(notice = "k9-kept-again", kind = ContentNoticeKind.REFUSED, mark = 52L))
        val fromItem = b.close(52L)
        b.actions.closeItem()
        b.seen()
        assertTrue(SEARCH in b.ids(), "the bed: the list")
        fromItem.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.content().noticesPutAway, "the item page's Close, pressed on the list, does nothing")
        b.close(52L).tap.press(emptyMap())
        b.seen()
        assertEquals(2, b.content().noticesPutAway, "the list's own Close puts its notice away")
        b.crashes.none()
    }

    /** Attack: a page's rows changed by this piece where there is no notice and no line. */
    @Test
    fun withNothingToSayThePagesDrawWhatTheyDrewBefore() {
        val pinned = mapOf(
            "item" to ITEM_PAGE_IDS,
            "editor" to EDITOR_PAGE_IDS,
            "trash" to TRASH_PAGE_IDS,
            "health" to HEALTH_PAGE_IDS,
        )
        val got = pinned.mapValues { (name, _) ->
            val b = opened(pages.single { it.name == name })
            // A field's id, then its value's id, then the presses it holds.
            b.all().flatMap { r -> if (r is IphoneRow.Field) listOf(r.id, r.valueId) else listOf(r.id) }.filter { !it.startsWith("frame.") }.also { b.crashes.none() }
        }
        assertEquals(pinned, got)
        for (page in pages) {
            val b = opened(page)
            assertTrue(b.ids().none { it == LIVE || it.startsWith(READ_ONLY_PREFIX) || it.startsWith(NOTICE_PREFIX) }, page.name)
            b.crashes.none()
        }
    }

    /** Opens [page] with the live updates connected, no read-only vault and no notice. */
    private fun quietOpened(page: Page): Bed {
        val b = Bed()
        b.api.live = LiveUpdates(running = true, connected = true, trouble = null)
        b.seen()
        page.open(b)
        b.seen()
        assertTrue(at(b.ids(), page.mark) >= 0, "the bed: ${page.name} stands: ${b.ids()}")
        return b
    }

    /**
     * The page's row ids with each vault id of the scene replaced by a fixed mark: the Sharing page's rows hold the ids of
     * the account's vaults, in the order the scene lists them, and the export's rows hold the id of its vault.
     */
    private fun marked(b: Bed, name: String, ids: List<String>): List<String> {
        val swaps: List<Pair<String, String>> = when (name) {
            "sharing" -> assertNotNull(b.api.snapshot.account, "the bed: an account").vaults.mapIndexed { i, v -> v.vaultId to "<vault-${i + 1}>" }
            "export" -> listOf(exportView().vaults.single().vaultId to "<vault>")
            else -> emptyList()
        }
        return ids.map { id -> swaps.fold(id) { acc, (from, to) -> acc.replace(from, to) } }
    }

    /** Attack: one of the six other pages with a row dropped, added or moved where there is nothing to say. */
    @Test
    fun theSixOtherPagesDrawExactlyTheirOwnRowsWithNothingToSay() {
        val got = SIX_PAGE_IDS.mapValues { (name, _) ->
            val b = quietOpened(pages.single { it.name == name })
            marked(b, name, b.ids()).also { b.crashes.none() }
        }
        assertEquals(SIX_PAGE_IDS, got)
    }

    /** Attack: a notice drawn at two places of one of the six other pages, or a row of the page moved by it. */
    @Test
    fun theSixOtherPagesDrawTheNoticeAtOnePlaceAndNothingElseMoves() {
        for ((name, pinned) in SIX_PAGE_IDS) {
            val page = pages.single { it.name == name }
            val b = quietOpened(page)
            val mark = 80L + pinned.size
            b.put(Put(notice = "k9-six-$name", kind = ContentNoticeKind.REFUSED, mark = mark, exporting = b.put.exporting, csvImport = b.put.csvImport))
            val ids = marked(b, name, b.ids())
            val block = listOf("$NOTICE_PREFIX$mark.0", "$NOTICE_PREFIX$mark.close")
            val from = ids.indexOf(block[0])
            assertTrue(from >= 0, "$name: the notice stands: $ids")
            assertEquals(block, ids.subList(from, from + block.size), "$name: one block: $ids")
            assertEquals(block, noticeIds(ids), "$name: no notice row anywhere else: $ids")
            assertEquals(pinned, ids.subList(0, from) + ids.subList(from + block.size, ids.size), "$name: nothing else moved: $ids")
            assertEquals(pinned.toMutableList().also { it.addAll(from, block) }, ids, "$name: the pinned list with the block put in")
            b.crashes.none()
        }
    }

    /** Attack: the list page's rows, ids or order changed by the move of its lines. */
    @Test
    fun theListPageDrawsTheSameRowsInTheSameOrder() {
        val b = Bed()
        b.seedItem()
        b.lines()
        b.put(Put(notice = "k9-list-notice", kind = ContentNoticeKind.REFUSED, mark = 9L))
        assertEquals(LIST_PAGE_IDS, b.ids())
        b.crashes.none()
    }

    /** Attack: an id or a spoken line of these rows that gives away a vault, an item or a person. */
    @Test
    fun noIdAndNoSpokenLineHoldsAVaultAnItemOrAPerson() {
        val shape = Regex("^(${Regex.escape(LIVE)}|${Regex.escape(READ_ONLY_PREFIX)}[0-9]+|${Regex.escape(NOTICE_PREFIX)}[0-9]+\\.([0-9]+|close))$")
        val held = listOf(VAULT_ONE, VAULT_TWO, VAULT_THREE, NAME_ONE, NAME_THREE, ITEM_NAME, "k9-said", FakeVaultContent.PERSONAL_VAULT_ID)
        for (page in pages) {
            val b = opened(page)
            b.lines()
            b.put(Put(notice = "k9-said", kind = ContentNoticeKind.REFUSED, mark = 7L, exporting = b.put.exporting, csvImport = b.put.csvImport))
            val mine = b.all().filter { it.id == LIVE || it.id.startsWith(READ_ONLY_PREFIX) || it.id.startsWith(NOTICE_PREFIX) }
            assertEquals(if (page.name == "sharing") 3 else 5, mine.size, page.name)
            val email = b.api.snapshot.account?.email
            for (r in mine) {
                assertTrue(shape.matches(r.id), "${page.name}: ${r.id}")
                for (h in held + listOfNotNull(email)) assertFalse(h in r.id, "${page.name}: ${r.id} holds $h")
                if (r is IphoneRow.Press) assertNull(r.under, "${page.name}: ${r.id} says nothing more")
            }
            b.crashes.none()
        }
    }

    private companion object {
        const val NOTICE_PREFIX = "vault.contentNotice."
        const val LIVE = "vault.liveUpdates"
        const val READ_ONLY_PREFIX = "vault.readOnly."
        const val SEARCH = "vault.search"
        const val ITEM_BACK = "vault.item.back"
        /** The title of the first editor a fresh bed opens. */
        const val EDITOR = "vault.item.edit.1.title"
        const val NEW_ITEM = "vault.item.new"
        const val TRASH = "vault.trash.title"
        const val HEALTH = "vault.health.title"
        const val SETTINGS = "vault.settings.title"
        const val SHARING = "vault.sharing.title"
        const val IMPORT_SOURCE = "vault.import.source.title"
        const val IMPORT = "vault.import.title"
        const val EXPORT = "vault.export.title"
        const val VAULT_ONE = "k9-v1"
        const val VAULT_TWO = "k9-v2"
        const val VAULT_THREE = "k9-v3"
        const val NAME_ONE = "k9-vault-one"
        const val NAME_THREE = "k9-vault-three"
        const val ITEM_NAME = "k9-item-name"

        /** The id the fake gives the one item a case seeds. */
        const val ITEM_ID = "00000000-0000-4000-8000-000000000002"

        val ITEM_PAGE_IDS = listOf(
            "vault.item.back", "vault.item.name", "vault.item.kind", "vault.item.notes", "vault.item.notes.value",
            "vault.item.notes.show.$ITEM_ID", "vault.item.notes.copy.$ITEM_ID", "vault.item.history.open.$ITEM_ID",
            "vault.item.edit.$ITEM_ID", "vault.item.delete.$ITEM_ID", "vault.item.move.$ITEM_ID", "vault.lock",
        )
        // The note's text is a stored secret the editor keeps: its Show press stands directly under it.
        val EDITOR_PAGE_IDS = listOf(
            "vault.item.edit.1.back", "vault.item.edit.1.title", "vault.item.edit.1.name", "vault.item.edit.1.notes",
            "vault.item.edit.1.notes.show", "vault.editor.1.files", "vault.editor.1.files.limits", "vault.editor.1.files.add",
            "vault.item.edit.1.save", "vault.lock",
        )
        val TRASH_PAGE_IDS = listOf("vault.trash.back", "vault.trash.title", "vault.trash.explanation", "vault.trash.empty.mark", "vault.trash.empty", "vault.lock")
        val HEALTH_PAGE_IDS = listOf(
            "vault.health.back", "vault.health.title", "vault.health.tile.0", "vault.health.tile.1", "vault.health.tile.2",
            "vault.health.tile.3", "vault.health.tile.4", "vault.health.tile.5", "vault.health.tile.6", "vault.health.checkBreaches",
            "vault.health.refresh", "vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked",
        )
        /** The six other pages' rows with nothing to say; `<vault-1>`, `<vault-2>` and `<vault>` stand for the vault ids of the scene. */
        val SIX_PAGE_IDS: Map<String, List<String>> = mapOf(
            "new item" to listOf(
                "vault.item.new.1.back", "vault.item.new.1.title", "vault.item.new.1.name", "vault.item.new.1.username",
                "vault.item.new.1.password", "vault.item.new.1.generate", "vault.item.new.1.address", "vault.item.new.1.totp",
                "vault.item.new.1.notes", "vault.editor.1.files", "vault.editor.1.files.limits",
                "vault.editor.1.files.add", "vault.item.new.1.save", "vault.lock",
            ),
            "settings" to listOf(
                "vault.settings.back", "vault.settings.title", "vault.settings.pages.sharing", "vault.settings.pages.health",
                "vault.settings.pages.trash", "vault.settings.pages.import", "vault.settings.pages.gap",
                "vault.settings.email", "vault.settings.accountId",
                "vault.settings.accountId.copy", "vault.settings.accountId.line", "vault.settings.server.title",
                "vault.settings.server.instance", "vault.settings.server.origin", "vault.settings.server.keyLabel",
                "vault.settings.server.key", "vault.settings.server.card", "vault.settings.server.hashLabel",
                "vault.settings.server.hash", "vault.settings.server.forget.forget", "vault.settings.appearance.title",
                "vault.settings.appearance.line", "vault.settings.appearance.auto", "vault.settings.appearance.light",
                "vault.settings.appearance.dark", "vault.settings.policy.0",
                "vault.settings.policy.1", "vault.settings.backup.title", "vault.settings.backup.backup", "vault.settings.backup.csv",
                "vault.settings.autofill.title", "vault.settings.autofill.line", "vault.settings.quick.title",
                "vault.settings.quick.line", "vault.settings.quick.turnOff", "vault.settings.twoStep.title",
                "vault.settings.twoStep.open", "vault.settings.devices.open",
                "vault.settings.passChange.open", "vault.settings.recovery.open", IphoneVaultRows.SETTINGS_PRIVACY,
                "vault.settings.deletion.open",
                "vault.settings.lock", "vault.settings.signOut",
            ),
            "sharing" to listOf(
                "vault.sharing.back", "vault.sharing.title", "vault.sharing.vaults.title",
                "vault.sharing.vault.<vault-1>.name", "vault.sharing.vault.<vault-1>.owner",
                "vault.sharing.vault.<vault-1>.members", "vault.sharing.vault.<vault-1>.rename",
                "vault.sharing.vault.<vault-1>.moveEverything", "vault.sharing.vault.<vault-1>.copyItems",
                "vault.sharing.vault.<vault-1>.delete",
                "vault.sharing.vault.<vault-2>.name", "vault.sharing.vault.<vault-2>.owner",
                "vault.sharing.vault.<vault-2>.members", "vault.sharing.vault.<vault-2>.copyItems",
                "vault.sharing.vault.<vault-2>.leave",
                "vault.sharing.create.name", "vault.sharing.create", "vault.sharing.deleted.open", "vault.sharing.people",
                "vault.sharing.links", "vault.lock",
            ),
            "import source" to listOf(
                "vault.import.source.back", "vault.import.source.title", "vault.import.source.sources",
                "vault.import.source.plainText", "vault.import.source.help", "vault.import.source.choose", "vault.lock",
            ),
            "import" to listOf(
                "vault.import.title", "vault.import.source", "vault.import.vaultName", "vault.import.count", "vault.import.run",
                "vault.import.cancel", "vault.lock",
            ),
            "export" to listOf(
                "vault.export.title", "vault.export.vault.<vault>", "vault.export.count", "vault.export.plain", "vault.export.plain.ack",
                "vault.export.save", "vault.export.cancel", "vault.lock",
            ),
        )
        /** The bar's Sort and filter menu with its items, one vault listed. */
        val SORT_FILTER_ONE_VAULT = listOf(
            "vault.sortFilter", "vault.sortFilter.sort.name", "vault.sortFilter.sort.recent", "vault.sortFilter.gap.kind",
            "vault.sortFilter.kind.all", "vault.sortFilter.kind.login", "vault.sortFilter.kind.note", "vault.sortFilter.kind.card",
        )

        /** The bar's New menu with its items. */
        val NEW_MENU = listOf("vault.new", "vault.new.login", "vault.new.card", "vault.new.note")

        val LIST_PAGE_IDS = listOf(
            "vault.title", "vault.liveUpdates", "vault.readOnly.0", "vault.readOnly.1", "vault.contentNotice.9.0", "vault.contentNotice.9.close",
            "vault.sync", "vault.search", "vault.items", "vault.syncNow",
        ) + SORT_FILTER_ONE_VAULT + listOf("vault.settings", "vault.lock") + NEW_MENU

        fun rebuilt(s: ContentState, p: Put): ContentState = ContentState(
            revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
            queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error,
            notice = p.notice ?: s.notice, trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload,
            held = s.held, copying = s.copying, csvImport = p.csvImport ?: s.csvImport, exporting = p.exporting ?: s.exporting,
            health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
            space = s.space, storage = s.storage, noticeKind = if (p.notice != null) p.kind else s.noticeKind,
            lockCut = if (p.notice != null) emptyList() else s.lockCut, noticeToken = if (p.notice != null) p.mark else s.noticeToken,
            removingLine = s.removingLine,
        )

        fun exportView() = ExportView(
            kind = ExportKind.CSV, vaults = listOf(ExportVaultView("k9-export-v", "k9-export-name", true, 2, true)), offlineNote = null,
            count = 2, warnings = emptyList(), formulaCells = emptyList(), includeAttachments = false, attachmentBytes = 0L,
            attachmentsLeftOut = emptyList(), busy = false, error = null, done = null,
        )

        fun importView() = CsvImportView(
            source = "k9-source", vaultId = "k9-import-v", vaultName = "k9-import-name", vaultChoices = emptyList(), toImport = 1,
            counts = emptyList(), buckets = emptyList(), errors = emptyList(), note = null, progress = null, busy = false, error = null,
            retryable = true, done = null, kept = false,
        )

        fun withAccount(a: AccountSnapshot, rows: List<SharedVaultRow>, live: LiveUpdates) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            live, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun row(id: String, readOnlyLine: CopyLine?) = SharedVaultRow(
            id, "Team", RoleInVault.WRITER, VaultLogState.VERIFIED, null, null, null, false, false, 0L, 0L, false, null,
            false, true, true, false, readOnlyLine = readOnlyLine,
        )
    }
}
