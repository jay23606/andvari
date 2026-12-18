package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's Password health: the press on the list, its page with its counts, and every road that lets it go. */
class IphoneHealthPageTest {
    /** The fake, handing its open content with a health view this bed sets, counting every call of the page. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(tiles(1, 2, 3, 4, 5, 6, 7))
        var stateBusy = false
        var snapshotBusy = false
        var opens = 0
        var closes = 0
        var refreshes = 0
        var dismissals = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            /** Whether this content holds its health view open, as the engine's does between its open and its close. */
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null, stateBusy)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null, stateBusy)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override fun openHealth() {
                opens++
                open = true
                hand()
            }

            override fun closeHealth() {
                closes++
                open = false
                hand()
            }

            override fun refreshHealth() {
                refreshes++
            }

            override fun dismissHealthMessage() {
                dismissals++
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (!snapshotBusy) s else AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
            }

        /** The snapshots the rows draw: the bed hands each one over as it is seen. */
        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        /** The next read of the content hands a new instance over the same vault. */
        fun renew() {
            handed = null
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Healthy(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun open() {
            actions.openHealth()
            seen()
            assertTrue(BACK in ids(), "the bed: the page: ${ids()}")
        }

        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun seedItem(): String {
            fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            seen()
            return fakeContent().state.items.single().itemId
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun trashOpen() {
            val id = seedItem()
            crashes.scope.launch { fakeContent().deleteItem(id) }
            seen()
            actions.openTrash {}
            seen()
            assertNotNull(m.contentState.value?.trash, "the bed: the Trash")
        }
    }

    private companion object {
        const val HEALTH = "vault.health"
        const val PRESS = "vault.settings.pages.health"
        const val BACK = "vault.health.back"
        const val TITLE = "vault.health.title"
        const val MESSAGE = "vault.health.message"
        const val MESSAGE_CLOSE = "vault.health.message.close"
        const val TILE = "vault.health.tile."
        const val REFRESH = "vault.health.refresh"
        const val MORE = "vault.health.more.notDrawn"
        const val CHECK = "vault.health.checkBreaches"
        const val HINT = "k9-hint"

        val TILES = (0 until 7).map { "$TILE$it" }
        val TABS = listOf("vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked")
        val CHECKED = listOf("vault.health.checked.line", "vault.health.checked.showSnoozed")

        /** The rows of the list that never stand on the page. */
        val LIST_ONLY = listOf(
            IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneVaultRows.EMPTY, IphoneVaultRows.ADD, IphoneVaultRows.SORT,
            IphoneVaultRows.KIND, IphoneVaultRows.VAULT_IN, IphoneVaultRows.MORE, IphoneVaultRows.TRASH, IphoneVaultRows.SYNC_NOW,
            IphoneVaultRows.LOCK, IphoneVaultRows.SETTINGS, HEALTH,
        )

        /** Android's seven cards, in its order. */
        val LABELS = listOf(
            IphonePlaceholder.HEALTH_TILE_LOGINS, IphonePlaceholder.HEALTH_TILE_WEAK, IphonePlaceholder.HEALTH_TILE_REUSED,
            IphonePlaceholder.HEALTH_TILE_BREACHED, IphonePlaceholder.HEALTH_TILE_DUPLICATES, IphonePlaceholder.HEALTH_TILE_UNCHECKED,
            IphonePlaceholder.HEALTH_TILE_FAILING,
        )

        fun tiles(logins: Int, weak: Int, reused: Int, breached: Int?, duplicates: Int, unchecked: Int, failing: Int, hint: String? = null) =
            HealthTilesView(logins, weak, reused, breached, hint, duplicates, unchecked, failing)

        fun view(t: HealthTilesView, message: String? = null) =
            HealthView(t, emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, message, null, null, null)

        fun ContentState.with(h: HealthView?, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun shown(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /** The page's rows from its way back on. */
    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** Attack: the press out of place, twice, loud; the page missing a part, out of order, with a row of the list; the way back losing the list. */
    @Test
    fun thePressStandsInSettingsAfterSharingAndOpensThePageInAndroidsOrder() {
        val b = Bed()
        assertFalse(HEALTH in b.ids(), "the list draws no health press: ${b.ids()}")
        b.actions.openSettings()
        b.seen()
        val ids = b.ids()
        assertEquals(1, ids.count { it == PRESS }, "once: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_PAGES_SHARING) + 1, ids.indexOf(PRESS), "directly after Sharing's: $ids")
        val p = b.press(PRESS)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertEquals(IphonePlaceholder.HEALTH, ph(p.label, "label").placeholder)
        assertTrue(p.enabled, "free: enabled")
        assertEquals(0, b.api.opens, "nothing asked before the press")
        b.tap(PRESS)
        assertTrue(BACK in b.ids() && b.m.settingsOnShow(), "the page over Settings: ${b.ids()}")
        assertEquals(1, b.api.opens, "asked once")
        b.back()
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "Settings again: ${b.ids()}")
        b.actions.closeSettings()
        b.seen()

        b.open()
        assertEquals(2, b.api.opens, "asked once more")
        val head = listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS
        assertEquals(head, page(b))
        b.tab("duplicates")
        assertEquals(head, page(b))
        b.tab("checked")
        assertEquals(head + CHECKED, page(b))
        for (id in LIST_ONLY) assertFalse(id in b.ids(), "not on the page: $id")
        val back = assertIs<IphoneRow.Back>(b.all().single { it.id == BACK })
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(back.label, "back").placeholder)
        assertEquals(IphonePlaceholder.HEALTH, ph(assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE }).text, "title").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_REFRESH, ph(b.press(REFRESH).label, "refresh").placeholder)
        assertFalse(MORE in b.ids(), "every list is drawn: no quiet line for more")
        b.crashes.none()
    }

    /** Attack: the way back leaving the page, or the list coming back with its search and filters lost. */
    @Test
    fun theWayBackDrawsTheListAsItWas() {
        val b = Bed()
        b.seedItem()
        b.actions.toggleListSort()
        b.actions.chooseListKind("note")
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Pla")
        b.seen()
        assertEquals("Pla", b.m.contentState.value?.query, "the bed: searched")
        val before = b.ids()
        val kind = b.m.listKind
        val recent = b.m.listByRecent
        b.tap(IphoneVaultRows.SETTINGS)
        b.tap(PRESS)
        assertTrue(BACK in b.ids(), "the bed: the page: ${b.ids()}")
        b.back()
        assertIs<IphoneRow.Back>(b.all().single { it.id == IphoneVaultRows.SETTINGS_BACK }).tap.press(emptyMap())
        b.seen()
        assertFalse(BACK in b.ids(), "closed: ${b.ids()}")
        assertEquals(before, b.ids(), "the list as it was")
        assertEquals(kind, b.m.listKind)
        assertEquals(recent, b.m.listByRecent)
        assertEquals("Pla", b.m.contentState.value?.query)
        b.seen()
        b.screens.rows
        assertEquals("Pla", b.m.contentState.value?.query, "the field holds it too")
        b.crashes.none()
    }

    /** The page's seven lines as drawn: each text and look, in order. */
    private fun drawnTiles(b: Bed): List<Pair<String, IphoneLineLook>> = TILES.map { id ->
        val l = b.line(id)
        assertIs<IphoneText.Plain>(l.text, id).text to l.look
    }

    /** Attack: a count out of Android's order, its text built otherwise than Android's card says it, or a look that says another verdict. */
    @Test
    fun theSevenLinesAreBuiltAsAndroidBuildsItsCards() {
        val q = IphoneLineLook.QUIET
        val e = IphoneLineLook.ERROR
        val g = IphoneLineLook.PLAIN
        fun texts(vararg values: String) = LABELS.mapIndexed { i, p -> shown(p) + ": " + values[i] }
        val shapes: List<Triple<String, HealthTilesView, List<Pair<String, IphoneLineLook>>>> = listOf(
            Triple(
                "every count 0", tiles(0, 0, 0, 0, 0, 0, 0),
                texts("0", "0", "0", "0", "0", "0", "0").zip(listOf(q, g, g, g, g, g, g)),
            ),
            Triple(
                "every count 3", tiles(3, 3, 3, 3, 3, 3, 3),
                texts("3", "3", "3", "3", "3", "3", "3").zip(listOf(q, e, e, e, e, q, e)),
            ),
            Triple(
                "in Android's order", tiles(1, 2, 0, 4, 5, 0, 7),
                texts("1", "2", "0", "4", "5", "0", "7").zip(listOf(q, e, g, e, e, g, e)),
            ),
            Triple(
                "breached not known", tiles(3, 0, 3, null, 0, 3, 0),
                texts("3", "0", "3", "?", "0", "3", "0").zip(listOf(q, g, e, q, g, q, g)),
            ),
            Triple(
                "breached not known, a hint", tiles(3, 0, 3, null, 0, 3, 0, HINT),
                texts("3", "0", "3", "? · $HINT", "0", "3", "0").zip(listOf(q, g, e, q, g, q, g)),
            ),
            Triple(
                "breached 0, a hint", tiles(0, 0, 0, 0, 0, 0, 0, HINT),
                texts("0", "0", "0", "0 · $HINT", "0", "0", "0").zip(listOf(q, g, g, q, g, g, g)),
            ),
            Triple(
                "breached 3, a hint", tiles(0, 0, 0, 3, 0, 0, 0, HINT),
                texts("0", "0", "0", "3 · $HINT", "0", "0", "0").zip(listOf(q, g, g, e, g, g, g)),
            ),
        )
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((name, t, expected) in shapes) {
            val b = Bed()
            b.api.view = view(t)
            b.open()
            assertEquals(expected, drawnTiles(b), name)
            b.crashes.none()
        }
    }

    /** The page opened on a view with these counts. */
    private fun opened(t: HealthTilesView): Bed {
        val b = Bed()
        b.api.view = view(t)
        b.open()
        return b
    }

    /** The tiles the seven lines carry, in order; a line without one fails. */
    private fun cards(b: Bed): List<IphoneTile> = TILES.map { assertNotNull(b.line(it).tile, "a tile on $it") }

    /** The em dash a count not known yet shows, as one character. */
    private fun assertDash(value: String, what: String) {
        assertEquals(1, value.length, "$what: one character: $value")
        assertEquals(0x2014, value.single().code, "$what: the em dash: $value")
    }

    /** Attack: a nought shown as a fault or with no verdict, or the logins given one. */
    @Test
    fun everyCountAtNoughtIsGoodAndTheLoginsAreNeutral() {
        val b = opened(tiles(0, 0, 0, 0, 0, 0, 0))
        val c = cards(b)
        val good = IphoneTileTone.GOOD
        assertEquals(listOf(IphoneTileTone.NEUTRAL, good, good, good, good, good, good), c.map { it.tone })
        assertEquals(List(7) { "0" }, c.map { it.value })
        assertEquals(List(7) { null }, c.map { it.hint })
        b.crashes.none()
    }

    /** Attack: a count above nought shown as good, the logins judged, or a login not yet checked shown as a fault. */
    @Test
    fun everyCountAboveNoughtIsBadButTheLoginsAndNotCheckedAreNot() {
        val b = opened(tiles(3, 3, 3, 3, 3, 3, 3))
        val bad = IphoneTileTone.BAD
        assertEquals(listOf(IphoneTileTone.NEUTRAL, bad, bad, bad, bad, IphoneTileTone.UNKNOWN, bad), cards(b).map { it.tone })
        b.crashes.none()
    }

    /** Attack: a breached count not known yet shown as a question mark or a hyphen in its tile, given a verdict, losing its hint, or the line losing its words. */
    @Test
    fun aBreachedCountNotKnownIsADashOfUnknownToneWhileItsLineKeepsItsWords() {
        val label = shown(IphonePlaceholder.HEALTH_TILE_BREACHED)
        for (hint in listOf(null, HINT)) {
            val b = opened(tiles(3, 0, 3, null, 0, 3, 0, hint))
            val c = cards(b)[3]
            assertDash(c.value, "hint $hint")
            assertEquals(IphoneTileTone.UNKNOWN, c.tone, "hint $hint")
            assertEquals(hint, c.hint)
            val line = b.line(TILES[3])
            assertEquals(label + ": ?" + (hint?.let { " · $it" } ?: ""), assertIs<IphoneText.Plain>(line.text).text, "hint $hint")
            assertEquals(IphoneLineLook.QUIET, line.look, "hint $hint")
            b.crashes.none()
        }
    }

    /** Attack: a hint that qualifies a nought dropped or the nought still called good, a breach hidden by its hint, or a hint made up. */
    @Test
    fun aBreachedCountIsNeutralAtNoughtWithItsHintBadAboveAndGoodWithout() {
        val shapes = listOf(
            Triple(tiles(0, 0, 0, 0, 0, 0, 0, HINT), IphoneTileTone.NEUTRAL, HINT),
            Triple(tiles(0, 0, 0, 3, 0, 0, 0, HINT), IphoneTileTone.BAD, HINT),
            Triple(tiles(0, 0, 0, 0, 0, 0, 0), IphoneTileTone.GOOD, null),
        )
        for ((t, tone, hint) in shapes) {
            val b = opened(t)
            val c = cards(b)[3]
            assertEquals(tone, c.tone, "breached ${t.breached}, hint $hint")
            assertEquals(hint, c.hint, "breached ${t.breached}")
            assertEquals(t.breached.toString(), c.value)
            b.crashes.none()
        }
    }

    /** Attack: a login not yet checked drawn in the error look, or its nought not good. */
    @Test
    fun notCheckedIsNeverInTheErrorLook() {
        val some = opened(tiles(0, 0, 0, 0, 0, 3, 0))
        val line = some.line(TILES[5])
        assertEquals(IphoneLineLook.QUIET, line.look)
        assertEquals(IphoneTileTone.UNKNOWN, assertNotNull(line.tile).tone)
        some.crashes.none()
        val none = opened(tiles(0, 0, 0, 0, 0, 0, 0))
        val zero = none.line(TILES[5])
        assertEquals(IphoneLineLook.PLAIN, zero.look)
        assertEquals(IphoneTileTone.GOOD, assertNotNull(zero.tile).tone)
        none.crashes.none()
    }

    /** Attack: a tile with words of its own or another count's, a value other than the count, or the lines moved or reworded. */
    @Test
    fun eachTileHoldsItsLabelsWordsAndItsCountAndTheLinesStandAsBefore() {
        val b = opened(tiles(1, 2, 3, 4, 5, 6, 7, HINT))
        val c = cards(b)
        for ((i, p) in LABELS.withIndex()) {
            assertEquals(p, ph(c[i].words, "words $i").placeholder, "words $i")
            assertEquals(shown(p), c[i].words.shown(), "words $i")
            assertEquals((i + 1).toString(), c[i].value, "value $i")
        }
        val ids = page(b)
        val at = ids.indexOf(TILES[0])
        assertEquals(TILES, ids.subList(at, at + 7), "$ids")
        val texts = LABELS.mapIndexed { i, p -> shown(p) + ": " + (i + 1) + (if (i == 3) " · $HINT" else "") }
        assertEquals(texts, drawnTiles(b).map { it.first })
        b.crashes.none()
    }

    /** Attack: a tile on a row that is not one of the seven counts. */
    @Test
    fun onlyTheSevenCountsCarryATile() {
        val b = Bed()
        b.api.view = view(tiles(1, 2, 3, null, 5, 6, 7, HINT), "k9-message")
        b.open()
        // The page draws one part at a time under its tabs: the sweep runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val carrying = b.all().filter { it is IphoneRow.Line && it.tile != null }.map { it.id }
            assertEquals(TILES, carrying, part)
            for (row in b.all()) if (row is IphoneRow.Line && row.id !in TILES) assertNull(row.tile, "$part: ${row.id}")
        }
        b.crashes.none()
    }

    /** Attack: the message drawn where the view has none, its press missing, or the engine asked twice. */
    @Test
    fun theMessageStandsOnlyWhereTheViewHasOneAndItsCloseAsksOnce() {
        val b = Bed()
        b.open()
        assertFalse(MESSAGE in b.ids() || MESSAGE_CLOSE in b.ids(), "none: ${b.ids()}")

        b.api.view = view(tiles(1, 2, 3, 4, 5, 6, 7), "k9-message")
        b.seen()
        assertEquals(listOf(BACK, TITLE, MESSAGE, MESSAGE_CLOSE) + TILES + listOf(CHECK, REFRESH) + TABS, page(b))
        assertEquals("k9-message", assertIs<IphoneText.Plain>(b.line(MESSAGE).text).text)
        assertEquals(IphoneLineLook.PLAIN, b.line(MESSAGE).look)
        val close = b.press(MESSAGE_CLOSE)
        assertEquals(IphonePressStyle.QUIET, close.style)
        assertEquals(IphonePlaceholder.CLOSE, ph(close.label, "close").placeholder)
        b.tap(MESSAGE_CLOSE)
        assertEquals(1, b.api.dismissals, "asked once")
        assertEquals(0, b.api.closes, "the page stays open")
        b.crashes.none()
    }

    /** Attack: Check again asking twice, not at all, or while busy. */
    @Test
    fun checkAgainAsksOnceAndIsDisabledWhileBusy() {
        val b = Bed()
        b.open()
        assertTrue(b.press(REFRESH).enabled, "free: enabled")
        b.tap(REFRESH)
        assertEquals(1, b.api.refreshes, "asked once")
        for (snapshot in listOf(true, false)) {
            b.api.snapshotBusy = snapshot
            b.api.stateBusy = !snapshot
            b.seen()
            assertFalse(b.press(REFRESH).enabled, "snapshot=$snapshot: disabled")
            b.tap(REFRESH)
            b.actions.refreshHealth()
            assertEquals(1, b.api.refreshes, "snapshot=$snapshot: nothing asked")
        }
        b.api.snapshotBusy = false
        b.api.stateBusy = false
        b.seen()
        b.actions.refreshHealth()
        assertEquals(2, b.api.refreshes, "free again")
        b.crashes.none()
    }

    /**
     * Attack: the page opened over an item's page, an editor, the new item's editor or the Trash, or while busy.
     * Over Settings the open is not refused: Settings' first section opens the page inside Settings' sheet.
     */
    @Test
    fun anOpenIsRefusedWhileAnotherPageStandsOrWhileBusy() {
        val b = Bed()
        val id = b.seedItem()
        b.actions.openItem(id)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        b.actions.openHealth()
        assertEquals(0, b.api.opens, "the item's page")
        b.actions.openItemEditor(id)
        b.seen()
        b.actions.openHealth()
        assertEquals(0, b.api.opens, "the item's editor")
        b.actions.closeItem()

        b.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        b.actions.openHealth()
        assertEquals(0, b.api.opens, "the new item's editor")

        val c = Bed()
        c.trashOpen()
        c.actions.openHealth()
        assertEquals(0, c.api.opens, "the Trash")
        assertFalse(c.ids().any { it.startsWith(HEALTH) }, "${c.ids()}")

        val s = Bed()
        s.actions.openSettings()
        s.seen()
        assertTrue(s.m.settingsOnShow(), "the bed: Settings")
        s.actions.openHealth()
        s.seen()
        assertEquals(1, s.api.opens, "Settings: opened over it")
        assertTrue(BACK in s.ids(), "Settings: the page drawn: ${s.ids()}")
        assertTrue(s.m.settingsOnShow(), "Settings: still held under the page")

        for (snapshot in listOf(true, false)) {
            val d = Bed()
            d.actions.openSettings()
            d.seen()
            assertTrue(d.m.settingsOnShow(), "snapshot=$snapshot: the bed: Settings")
            d.api.snapshotBusy = snapshot
            d.api.stateBusy = !snapshot
            d.seen()
            assertFalse(d.press(PRESS).enabled, "snapshot=$snapshot: disabled")
            d.tap(PRESS)
            d.actions.openHealth()
            assertEquals(0, d.api.opens, "snapshot=$snapshot: busy")
            assertFalse(BACK in d.ids(), "snapshot=$snapshot: ${d.ids()}")
            d.api.snapshotBusy = false
            d.api.stateBusy = false
            d.seen()
            d.actions.openHealth()
            d.seen()
            assertEquals(1, d.api.opens, "snapshot=$snapshot: free again")
            d.crashes.none()
        }
        b.crashes.none()
        c.crashes.none()
        s.crashes.none()
    }

    /** Attack: a second open asking the engine again. */
    @Test
    fun aSecondOpenAsksNothing() {
        val b = Bed()
        b.actions.openHealth()
        b.actions.openHealth()
        assertEquals(1, b.api.opens, "a second open asks nothing")
        b.crashes.none()
    }

    /** Attack: the page outliving its Back, a lock, a new content or the model's end; the engine's close missing on one, or asked twice. */
    @Test
    fun everyRoadLetsThePageGoAndClosesOnce() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { b -> b.back() },
            "a lock" to { b -> b.lock() },
            "a new content" to { b ->
                b.api.renew()
                b.seen()
            },
            "the model's close" to { b -> b.m.close() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            b.open()
            road(b)
            assertEquals(1, b.api.closes, "$name: closed once")
            b.actions.closeHealth()
            b.actions.closeHealth()
            b.seen()
            assertEquals(1, b.api.closes, "$name: never twice")
            if (name == "a lock") b.unlock()
            if (name != "the model's close") {
                assertTrue(IphoneVaultRows.SEARCH in b.ids() && BACK !in b.ids(), "$name: the list: ${b.ids()}")
                b.actions.openSettings()
                b.seen()
                assertTrue(b.press(PRESS).enabled, "$name: the press again")
            }
            b.crashes.none()
        }
    }

    /** Attack: a second opening and its close not paired, one opening closed twice. */
    @Test
    fun eachOpeningIsClosedOnce() {
        val b = Bed()
        val bound = 3
        for (n in 1..bound) {
            b.open()
            b.back()
            assertEquals(n, b.api.opens, "opened $n")
            assertEquals(n, b.api.closes, "closed $n")
        }
        b.crashes.none()
    }

    /** Attack: a list action called with the page open leaving two pages drawn, or losing the page underneath. */
    @Test
    fun theListsActionsWithThePageOpenDrawOnePageAtATime() {
        val b = Bed()
        val id = b.seedItem()
        b.open()
        b.actions.openItem(id)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the item opens")
        assertFalse(b.ids().any { it.startsWith("$HEALTH.") }, "only the item's page: ${b.ids()}")
        b.actions.closeItem()
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")

        b.actions.syncNow {}
        b.seen()
        assertEquals(BACK, page(b).first(), "a sync leaves the page")

        b.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        val adding = assertNotNull(b.m.addingOnShow(), "the editor opens")
        assertFalse(b.ids().any { it.startsWith("$HEALTH.") }, "only the editor: ${b.ids()}")
        b.actions.askLeaveAddingItem(adding.number)
        b.actions.leaveAddingItem(adding.number)
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")

        b.actions.openTrash {}
        b.seen()
        assertNotNull(b.m.contentState.value?.trash, "the Trash opens")
        assertFalse(b.ids().any { it.startsWith("$HEALTH.") }, "only the Trash: ${b.ids()}")
        b.actions.closeTrash()
        b.seen()
        assertEquals(BACK, page(b).first(), "the page again")
        assertEquals(0, b.api.closes, "the engine's view kept")
        b.crashes.none()
    }

    /** Attack: a new call with no row in the fault table, an id twice, one outside the vault's, or a row holding text of its own. */
    @Test
    fun everyCallHasItsFaultRowAndThePageHoldsOnlyCountsSentencesAndPlaceholders() {
        val names = faultRows.map { it.name }
        for (call in listOf("openHealth", "closeHealth", "refreshHealth", "dismissHealthMessage")) {
            assertEquals(1, names.count { it == "actions.$call" }, call)
        }
        val b = Bed()
        b.api.view = view(tiles(1, 2, 3, null, 5, 6, 7, HINT), "k9-message")
        b.open()
        val labels = LABELS.map { shown(it) + ": " }
        // The page draws one part at a time under its tabs: every sweep of the page runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
            for (row in b.all().filter { it.id in page(b) }) {
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Title -> row.text
                    is IphoneRow.Press -> row.label
                    is IphoneRow.Back -> row.label
                    is IphoneRow.Pick -> row.label
                    else -> null
                }
                when (text) {
                    is IphoneText.Ph -> {}
                    is IphoneText.Plain -> assertTrue(text.text == "k9-message" || labels.any { text.text.startsWith(it) }, "$part: ${row.id}: ${text.text}")
                    null -> error("$part: a row of another kind: ${row.id}")
                }
            }
        }
        b.crashes.none()
    }
}
