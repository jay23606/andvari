package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's list on the iPhone, over the engine's fake as the iPhone runs it. */
class IphoneVaultRowsTest {
    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val k = KitBed(scene)
        val parts = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(k.m, k.crashes.scope, { parts += it })
        val m: IphoneTrustModel get() = k.m

        fun fake(): FakeVaultContent = assertNotNull(k.fake.fakeContent, "the bed: the vault is open")
        fun state(): ContentState = assertNotNull(m.contentState.value, "the bed: a state is followed")
        fun seen() = k.seen()
        fun form(): IphoneForm = screens.form
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList): T = assertIs<T>(all(list).single { it.id == id }, id)

        /** Three items: a login, a card, a note. */
        fun seedThree() {
            val f = fake()
            f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
            f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
            f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, k.api.snapshot.phase, "the bed: opened again")
        }
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    /** Every text a list shows, as shown. */
    private fun texts(rows: List<IphoneRow>): List<String> = rows.flatMap { r ->
        when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Notice -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            is IphoneRow.Waiting -> listOf(r.text.shown())
            is IphoneRow.Many -> r.entries.flatMap { e ->
                listOfNotNull(e.title.shown(), e.detail?.shown(), e.mark?.shown(), e.kindSaid?.shown(), e.waitingSaid?.shown())
            }
            else -> emptyList()
        }
    }

    /** The second line: the item's own line alone; the kind is the tile's, the wait and the shared vault their own marks. */
    private fun expectedDetail(item: ItemSummary): String? = when (item.type) {
        "login" -> item.username?.takeIf { it.isNotBlank() } ?: item.host?.takeIf { it.isNotBlank() }
        "card" -> item.cardLastFour?.takeIf { it.isNotEmpty() }?.let { (item.cardBrand?.let { b -> "$b " } ?: "") + "\u2022\u2022" + it }
        else -> null
    }

    /** The mark at the entry's right: the shared vault's name, or its words where no name is held; none for the personal vault. */
    private fun expectedMark(item: ItemSummary): String? =
        if (!item.sharedVault) null else item.vaultName?.takeIf { it.isNotBlank() } ?: words(IphonePlaceholder.LIST_SHARED_VAULT)

    private fun expectedKind(item: ItemSummary): IphoneEntryKind = when (item.type) {
        "login" -> IphoneEntryKind.LOGIN
        "card" -> IphoneEntryKind.CARD
        "note" -> IphoneEntryKind.NOTE
        else -> IphoneEntryKind.NONE
    }

    private val seeded = listOf("Bank", "rowan-k", "bank.example", "Travel", "4242", "Plans")

    private fun holdsNothingSeeded(what: String, shown: List<String>) {
        for (s in seeded) assertTrue(shown.none { it.contains(s) }, "$what: nothing of the vault stays ($s)")
    }

    /** Attack: the open vault draws the not-drawn line, an item out of the engine's order, a wrong second line, or an id twice. */
    @Test
    fun threeItemsAreDrawnInTheEnginesOrderWithTheSearchTheLockAndTheLine() {
        val b = Bed()
        b.seedThree()
        val l = b.screens.rows
        val menus = listOf(IphoneVaultRows.SORT_FILTER + ".", IphoneVaultRows.NEW + ".")
        assertEquals(
            listOf(
                IphoneVaultRows.TITLE, IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneImportRows.ROOT, IphoneVaultRows.HEALTH, IphoneVaultRows.SYNC_NOW,
                IphoneVaultRows.TRASH, IphoneVaultRows.SHARING, IphoneVaultRows.SORT_FILTER, IphoneVaultRows.SETTINGS, IphoneVaultRows.LOCK, IphoneVaultRows.NEW,
            ),
            b.ids(l).filter { id -> id.startsWith("vault.") && id != IphoneVaultRows.SYNC && menus.none { id.startsWith(it) } },
        )
        assertEquals(b.ids(l).toSet().size, b.ids(l).size, "no id twice")
        val search = b.row<IphoneRow.Input>(IphoneVaultRows.SEARCH, l)
        assertTrue(search.echo && !search.kind.secret, "a plain echoed input")
        assertEquals(words(IphonePlaceholder.VAULT_SEARCH), search.label.shown())
        val items = b.state().items
        assertEquals(3, items.size, "the bed: three items")
        val many = b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, l)
        assertEquals(items.map { it.itemId }, many.entries.map { it.id }, "the engine's order")
        for ((e, item) in many.entries.zip(items)) {
            assertEquals(item.name, e.title.shown())
            assertEquals(expectedDetail(item), e.detail?.shown(), item.type)
            assertEquals(expectedMark(item), e.mark?.shown(), item.type)
            assertEquals(expectedKind(item), e.kind, item.type)
            assertEquals(item.pendingSync, e.waiting, item.type)
            assertTrue(e.enabled && e.acts, "enabled, and its tap acts")
        }
        assertEquals(setOf("login", "card", "note"), items.map { it.type }.toSet())
        val lock = b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, l)
        assertEquals(words(IphonePlaceholder.LOCK), lock.label.shown())
        assertEquals(IphonePressStyle.SECOND, lock.style)
        assertTrue(lock.enabled)
        assertTrue(b.all(l).none { it.id == IphoneVaultRows.MORE }, "nothing of the list is left undrawn")
        assertTrue(texts(b.all(l)).none { it.contains("k9-") }, "no secret and no note's body stands in any row")
        b.k.crashes.none()
    }

    /** Attack: an empty vault or a search that matches nothing draws the items' row, or the wrong line. */
    @Test
    fun anEmptyVaultAndASearchThatMatchesNothingDrawTheirLine() {
        val b = Bed()
        val l = b.screens.rows
        assertEquals(words(IphonePlaceholder.VAULT_EMPTY), b.row<IphoneRow.Line>(IphoneVaultRows.EMPTY, l).text.shown())
        assertTrue(IphoneVaultRows.ITEMS !in b.ids(l))
        b.seedThree()
        b.screens.typed(IphoneVaultRows.SEARCH, "zzzz-none")
        val n = b.screens.rows
        assertEquals(words(IphonePlaceholder.VAULT_NO_MATCH), b.row<IphoneRow.Line>(IphoneVaultRows.EMPTY, n).text.shown())
        assertTrue(IphoneVaultRows.ITEMS !in b.ids(n))
    }

    /** Attack: the typed text never reaches the engine, reaches it twice, or the list does not follow it. */
    @Test
    fun theSearchReachesTheEngineOncePerChange() {
        val b = Bed()
        b.seedThree()
        b.screens.rows
        val r0 = b.state().revision
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        assertEquals("Ban", b.state().query, "reached at the change")
        assertEquals(r0 + 1, b.state().revision, "once")
        val l = b.screens.rows
        b.screens.rows
        assertEquals(r0 + 1, b.state().revision, "a read asks nothing more")
        assertEquals(b.state().items.map { it.itemId }, b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, l).entries.map { it.id })
        assertEquals(listOf("Bank"), b.state().items.map { it.name })
        b.screens.typed(IphoneVaultRows.SEARCH, "Ba")
        assertEquals(r0 + 2, b.state().revision, "once for the next change")
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "")
        assertEquals("", b.state().query)
        assertEquals(3, b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, b.screens.rows).entries.size, "emptied: all again")
    }

    /** Attack: the list does not follow an item the content gained while the content object stayed the same. */
    @Test
    fun theListFollowsTheContentsState() {
        val b = Bed()
        b.screens.rows
        b.parts.clear()
        b.fake().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Later", "x")
        assertTrue(IphoneScreenPart.CONTENT_STATE in b.parts, "the state's part moved: ${b.parts}")
        assertTrue(IphoneScreenPart.CONTENT !in b.parts, "the content object is the same: ${b.parts}")
        assertEquals(listOf("Later"), b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, b.screens.rows).entries.map { it.title.shown() })
    }

    private fun afterLock(b: Bed, what: String) {
        assertEquals(AppPhase.LOCKED, b.k.api.snapshot.phase, "$what: locked")
        assertNull(b.m.contentState.value, "$what: no state")
        assertNull(b.m.content.value, "$what: no content")
        assertNull(b.screens.actions.contentState, "$what: no state handed")
        val l = b.screens.rows
        assertTrue(b.ids(l).none { it.startsWith("vault.") }, "$what: the lock screen's list")
        assertTrue(b.ids(l).any { it.startsWith("lock.") }, "$what: the lock screen's list")
        holdsNothingSeeded(what, texts(b.all(l)))
        val flows = watchedTexts(b.m)
        holdsNothingSeeded("$what, the model's flows", flows)
    }

    /** Attack: after a lock, by the press or by the idle clock, a list or a flow still holds what the vault held. */
    @Test
    fun afterALockNothingOfTheVaultStays() {
        val b = Bed()
        b.seedThree()
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        assertEquals("Ban", b.state().query, "the bed: searched")
        b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, b.screens.rows).tap.press(emptyMap())
        b.seen()
        afterLock(b, "the press")

        val c = Bed()
        c.seedThree()
        c.screens.rows
        c.k.clock.now += IphoneTrustModel.DEFAULT_AUTO_LOCK_MS + 1
        c.m.tick()
        c.seen()
        afterLock(c, "the idle lock")
        b.k.crashes.none()
        c.k.crashes.none()
    }

    /** After an end that is not a lock: no state, no content, no list the form builds and no flow holds the vault, and no search is kept. */
    private fun afterEnd(b: Bed, what: String) {
        assertTrue(b.k.api.snapshot.phase != AppPhase.UNLOCKED, "$what: ended")
        assertNull(b.m.contentState.value, "$what: no state")
        assertNull(b.m.content.value, "$what: no content")
        assertNull(b.screens.actions.contentState, "$what: no state handed")
        val l = b.screens.rows
        assertTrue(b.ids(l).none { it.startsWith("vault.") }, "$what: the vault's list is gone")
        holdsNothingSeeded(what, texts(b.all(l)))
        holdsNothingSeeded("$what, the model's flows", watchedTexts(b.m))
        assertEquals("", b.form().echoed(IphoneVaultRows.SEARCH), "$what: the form keeps no search")
        b.k.crashes.none()
    }

    /** Attack: after a sign-out, or after the server ended the session, a list, a flow or the search field still holds the vault. */
    @Test
    fun afterASignOutOrTheServersEndNothingOfTheVaultStays() {
        val b = Bed()
        b.seedThree()
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        assertEquals("Ban", b.state().query, "the bed: searched")
        b.m.run({ signOut() })
        b.seen()
        afterEnd(b, "the sign-out")

        val c = Bed()
        c.seedThree()
        c.screens.rows
        c.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        assertEquals("Ban", c.state().query, "the bed: searched")
        c.k.fake.script.sessionEndedByServer()
        c.seen()
        afterEnd(c, "the server's end")
    }

    /** A content whose subscriptions fail when they are closed, handed again for the same engine content. */
    private class FailsToLetGo(val inner: io.silencelen.andvari.core.app.content.VaultContent) :
        io.silencelen.andvari.core.app.content.VaultContent by inner {
        override fun observe(listener: (ContentState) -> Unit): io.silencelen.andvari.core.app.Subscription {
            val real = inner.observe(listener)
            return object : io.silencelen.andvari.core.app.Subscription {
                override fun close() {
                    real.close()
                    throw IllegalStateException("the subscription would not close")
                }
            }
        }
    }

    private class HandsFailing(val fake: io.silencelen.andvari.core.app.fake.FakeAppApi) : io.silencelen.andvari.core.app.AppApi by fake {
        private var handed: FailsToLetGo? = null

        override val content: io.silencelen.andvari.core.app.content.VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else FailsToLetGo(c).also { handed = it }
            }
    }

    private fun openFailing(): Triple<HandsFailing, IphoneTrustModel, Crashes> {
        val crashes = Crashes()
        val api = HandsFailing(fake(FakeScene.LOCKED))
        val m = model(api, crashes)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        assertNotNull(api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
        assertTrue(assertNotNull(m.contentState.value, "the bed: a state is followed").items.any { it.name == "Bank" }, "the bed: the item is in the flow")
        return Triple(api, m, crashes)
    }

    /** Attack: retiring the old content throws, and the flow of the state keeps the items of a vault that is closed. */
    @Test
    fun aRetiringThatThrowsLeavesNoItemsInTheFlow() {
        val (api, m, _) = openFailing()
        api.fake.lock()
        runCatching { m.onSnapshot(api.snapshot) }
        assertNull(m.content.value, "locked: no content")
        assertNull(m.contentState.value, "locked: no state although retiring threw")
        holdsNothingSeeded("locked, the model's flows", watchedTexts(m))

        val (api2, m2, _) = openFailing()
        assertNotNull(api2.content)
        runCatching { m2.close() }
        assertNull(m2.content.value, "closed: no content")
        assertNull(m2.contentState.value, "closed: no state although retiring threw")
        holdsNothingSeeded("closed, the model's flows", watchedTexts(m2))
    }

    /** Attack: a search or a press of one opening reaches the next. */
    @Test
    fun nothingOfOneOpeningReachesTheNext() {
        val b = Bed()
        b.seedThree()
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Ban")
        val first = b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, b.screens.rows)
        assertEquals("Ban", b.form().echoed(IphoneVaultRows.SEARCH), "the bed: typed")
        b.m.lock()
        b.seen()
        first.tap.press(emptyMap())
        assertEquals(AppPhase.LOCKED, b.k.api.snapshot.phase)
        // Opened again with no list read in between.
        b.unlock()
        assertEquals("", b.state().query, "the new content's query is blank")
        first.tap.press(emptyMap())
        assertEquals(AppPhase.UNLOCKED, b.k.api.snapshot.phase, "the kept press locks nothing")
        val l = b.screens.rows
        assertEquals("", b.state().query, "the first opening's text did not reach the second")
        assertEquals(3, b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, l).entries.size)
        first.tap.press(emptyMap())
        assertEquals(AppPhase.UNLOCKED, b.k.api.snapshot.phase, "still nothing")
        b.k.crashes.none()
    }

    /** Attack: a scene builds no list, an account's screen is covered by the vault's list, or the lock is pressable while busy. */
    @Test
    fun everySceneBuildsAndTheAccountsScreensKeepTheLine() {
        for (scene in FakeScene.entries) {
            val b = Bed(scene)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertTrue(b.ids(l).none { it.startsWith("drawFailed") }, "$scene: built")
            val s = b.k.api.snapshot
            val a = s.account
            if (s.phase == AppPhase.UNLOCKED && a != null && !drawsOpenVault(b.m.placeOf(s), s)) {
                assertTrue(b.ids(l).none { it.startsWith("vault.") }, "$scene: an account's screen keeps the not-drawn line")
            }
        }
        val b = Bed()
        val s = b.k.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val l = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertFalse(b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, l).enabled, "busy: not enabled")
        val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, free).enabled, "it could: free, enabled")
    }
}
