package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.ScanProgressView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Password health page's breach check, with its line while it runs and its answer, and the logins with a password. */
class IphoneHealthBreachesTest {
    /** The fake, handing its open content with a health view this bed sets; each breach check waits for an answer the bed gives. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(emptyList())
        var stateBusy = false
        var snapshotBusy = false
        var checks = 0
        var throwAtCheck = false
        val waiting = ArrayList<CompletableDeferred<ActionResult>>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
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
                open = true
                hand()
            }

            override fun closeHealth() {
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override suspend fun checkBreaches(): ActionResult {
                checks++
                if (throwAtCheck) throw IllegalStateException("k9-fault")
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (!snapshotBusy) s else AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
            }

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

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

        fun answer(r: ActionResult) {
            val d = api.waiting.last()
            assertFalse(d.isCompleted, "the bed: a check waits")
            d.complete(r)
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun said(): String? = all().singleOrNull { it.id == SAID }?.let { assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(it).text).text }
    }

    private companion object {
        const val BACK = "vault.health.back"
        const val TITLE = "vault.health.title"
        const val TILE = "vault.health.tile."
        const val REFRESH = "vault.health.refresh"
        const val SAID = "vault.health.said"
        const val SCAN = "vault.health.scan"
        const val CHECK = "vault.health.checkBreaches"
        const val LOGIN_ROW = "vault.health.password."
        const val SEP = "  ·  "

        val TILES = (0 until 7).map { "$TILE$it" }
        val TABS = listOf("vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked")

        /** The three part titles that once stood under the tabs: none is drawn, as the chosen tab names its part. */
        val GONE_TITLES = listOf("vault.health.passwords.title", "vault.health.duplicates.title", "vault.health.checked.title")

        fun tiles() = HealthTilesView(2, 0, 0, null, null, 0, 0, 0)

        fun view(passwords: List<HealthPasswordView>, scan: ScanProgressView? = null) =
            HealthView(tiles(), passwords, emptyList(), emptyList(), emptyList(), false, false, scan, false, null, null, null, null)

        fun login(id: String, name: String, strength: String = "k9-strength", reused: Int = 0, breaches: Long? = null) =
            HealthPasswordView(id, name, strength, false, reused, false, breaches)

        fun ContentState.with(h: HealthView?, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun counted(n: Long, many: IphonePlaceholder, one: IphonePlaceholder): String =
            if (n == 1L) IphoneText.ph(one).shown() else IphoneText.ph(many, n.toString()).shown()
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** Attack: a row out of Android's order, the scan line or the answer line standing without their cause, a part title under the tabs with no login. */
    @Test
    fun thePageDrawsItsRowsInAndroidsOrder() {
        val plain = Bed()
        plain.open()
        assertEquals(listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS, page(plain))
        assertTrue(GONE_TITLES.none { it in plain.ids() }, "no part title stands under the tabs: ${plain.ids()}")
        assertEquals(IphonePlaceholder.HEALTH_CHECK_BREACHES, ph(plain.press(CHECK).label, "press").placeholder)
        assertEquals(IphonePressStyle.MAIN, plain.press(CHECK).style, "the page's one main press")
        assertEquals(IphonePressStyle.QUIET, plain.press(REFRESH).style, "Check again, a quiet row")
        plain.crashes.none()

        val b = Bed()
        b.api.view = view(listOf(login("a", "k9-one"), login("b", "k9-two")))
        b.open()
        b.tap(CHECK)
        b.answer(ActionResult.Failed("k9-said"))
        b.api.view = view(listOf(login("a", "k9-one"), login("b", "k9-two")), ScanProgressView(2, 5))
        b.seen()
        val logins = listOf("${LOGIN_ROW}a", "${LOGIN_ROW}b")
        assertEquals(listOf(BACK, TITLE, SAID) + TILES + listOf(SCAN, CHECK, REFRESH) + TABS + logins, page(b))
        val scan = ph(b.line(SCAN).text, "scan")
        assertEquals(IphonePlaceholder.HEALTH_CHECKING, scan.placeholder)
        assertEquals(listOf("2", "5"), scan.args)
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        b.crashes.none()
    }

    /** Attack: the press asking twice, asking while busy, while a scan runs, or while its own answer is awaited. */
    @Test
    fun thePressAsksOnceAndIsDisabledWhileBusyScanningOrAwaited() {
        val b = Bed()
        b.open()
        assertTrue(b.press(CHECK).enabled, "free: enabled")
        b.tap(CHECK)
        assertEquals(1, b.api.checks, "asked once")
        assertFalse(b.press(CHECK).enabled, "awaited: disabled")
        b.tap(CHECK)
        b.actions.checkBreaches {}
        assertEquals(1, b.api.checks, "awaited: nothing asked")
        b.answer(ActionResult.Ok)
        assertTrue(b.press(CHECK).enabled, "answered: enabled")

        for (snapshot in listOf(true, false)) {
            b.api.snapshotBusy = snapshot
            b.api.stateBusy = !snapshot
            b.seen()
            assertFalse(b.press(CHECK).enabled, "snapshot=$snapshot: disabled")
            b.tap(CHECK)
            b.actions.checkBreaches {}
            assertEquals(1, b.api.checks, "snapshot=$snapshot: nothing asked")
        }
        b.api.snapshotBusy = false
        b.api.stateBusy = false
        b.api.view = view(emptyList(), ScanProgressView(0, 3))
        b.seen()
        assertFalse(b.press(CHECK).enabled, "a scan: disabled")
        b.actions.checkBreaches {}
        assertEquals(1, b.api.checks, "a scan: nothing asked")
        b.api.view = view(emptyList())
        b.seen()
        b.actions.checkBreaches {}
        assertEquals(2, b.api.checks, "free again")
        b.crashes.none()
    }

    /** Attack: a failure not said, a done answer leaving it, a not-done with no message saying something, a contained fault setting a line. */
    @Test
    fun theAnswerIsSaidAsAndroidSaysIt() {
        val b = Bed()
        b.open()
        b.tap(CHECK)
        b.answer(ActionResult.Failed("k9-failed"))
        assertEquals("k9-failed", b.said())
        b.tap(CHECK)
        b.answer(ActionResult.Ok)
        assertNull(b.said(), "done clears it")

        b.tap(CHECK)
        b.answer(ActionResult.NotDone("k9-not"))
        assertEquals("k9-not", b.said())
        b.tap(CHECK)
        assertNull(b.said(), "the next press clears it")
        b.answer(ActionResult.NotDone(null))
        assertNull(b.said(), "no message: nothing")
        b.tap(CHECK)
        b.answer(ActionResult.NotDone(""))
        assertNull(b.said(), "an empty message: nothing")

        b.api.throwAtCheck = true
        b.tap(CHECK)
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "the model's line")
        assertNull(b.said(), "a contained fault sets nothing")
        assertFalse(b.actions.healthBreachesRuns, "the run ended")
        assertTrue(b.press(CHECK).enabled, "the press again")
        assertEquals(6, b.api.checks)
        b.crashes.none()
    }

    /** Attack: an answer that arrives after the page went, a lock or a new content saying its line, or the press staying marked as running. */
    @Test
    fun aLateAnswerSaysNothingAndTheRunEndsOnEveryRoad() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { b -> b.back() },
            "a lock" to { b ->
                b.actions.lock()
                b.seen()
            },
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
            b.tap(CHECK)
            road(b)
            assertFalse(b.actions.healthBreachesRuns, "$name: the run ended")
            if (name == "a lock") b.unlock()
            if (name != "the model's close") b.open()
            b.api.waiting.single().complete(ActionResult.Failed("k9-late"))
            b.seen()
            assertNull(b.actions.healthBreachesSaid, "$name: nothing said")
            assertFalse(b.actions.healthBreachesRuns, "$name: no run")
            if (name != "the model's close") {
                assertFalse(SAID in b.ids(), "$name: ${b.ids()}")
                assertTrue(b.press(CHECK).enabled, "$name: the press again")
            }
            b.crashes.none()
        }
    }

    /** Attack: an answer said before the page went staying in its next opening. */
    @Test
    fun theAnswerLineGoesWithThePage() {
        val b = Bed()
        b.open()
        b.tap(CHECK)
        b.answer(ActionResult.Failed("k9-said"))
        assertEquals("k9-said", b.said())
        b.back()
        b.open()
        assertNull(b.said(), "a new opening: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a login's line built otherwise than Android builds it: the counted texts, the separator, what is left out at 0 or unknown. */
    @Test
    fun aLoginsLineIsBuiltAsAndroidBuildsIt() {
        val s = "k9-strength"
        val r1 = counted(1, IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE)
        val r3 = counted(3, IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE)
        val b1 = counted(1, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE)
        val b5 = counted(5, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE)
        val shapes = listOf(
            login("p1", "k9-a") to s,
            login("p2", "k9-b", reused = 1) to s + SEP + r1,
            login("p3", "k9-c", reused = 3) to s + SEP + r3,
            login("p4", "k9-d", breaches = 1) to s + SEP + b1,
            login("p5", "k9-e", breaches = 5) to s + SEP + b5,
            login("p6", "k9-f", breaches = 0) to s,
            login("p7", "k9-g", breaches = null) to s,
            login("p8", "k9-h", reused = 3, breaches = 5) to s + SEP + r3 + SEP + b5,
        )
        assertTrue(r1 != r3 && b1 != b5, "the bed: counted texts differ")
        val b = Bed()
        b.api.view = view(shapes.map { it.first })
        b.open()
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((p, expected) in shapes) {
            val entry = loginEntry(b, p.itemId)
            assertEquals(p.name, assertIs<IphoneText.Plain>(entry.title).text, p.itemId)
            assertEquals(expected, assertIs<IphoneText.Plain>(entry.detail, p.itemId).text, "${p.itemId}: the line is the entry's second line")
        }
        b.crashes.none()
    }

    /** Attack: the rows sorted again by the page, or a login's row made a press. */
    @Test
    fun theRowsKeepTheViewsOrderAndNoneIsAPress() {
        val b = Bed()
        b.api.view = view(listOf(login("z", "k9-z"), login("a", "k9-a"), login("m", "k9-m")))
        b.open()
        val rows = b.all().filter { it.id.startsWith(LOGIN_ROW) }
        assertEquals(listOf("z", "a", "m").map { LOGIN_ROW + it }, rows.map { it.id })
        for (row in rows) {
            val entry = assertIs<IphoneRow.Many>(row, row.id).entries.single()
            assertFalse(entry.acts, row.id)
            assertTrue(entry.menu.isEmpty(), row.id)
        }
        b.crashes.none()
    }

    /** The one entry of the login [itemId]'s row. */
    private fun loginEntry(b: Bed, itemId: String): IphoneEntry =
        assertIs<IphoneRow.Many>(b.all().single { it.id == LOGIN_ROW + itemId }, itemId).entries.single()

    /** Attack: a login's name with a direction override and a line break, drawn as written. */
    @Test
    fun aLoginsNameIsASafeLabel() {
        val name = "k9-name" + Char(0x202E) + "evil" + Char(10) + "x"
        val b = Bed()
        b.api.view = view(listOf(login("a", name)))
        b.open()
        assertTrue(name != ItemText.label(name), "the bed: the name is changed by the label")
        assertEquals(ItemText.label(name), assertIs<IphoneText.Plain>(loginEntry(b, "a").title).text)
        b.crashes.none()
    }

    /** Attack: the page left and opened again while a check runs, then a second check started: the first one's end touches nothing of the second. */
    @Test
    fun anOldChecksEndNeitherEndsTheNewRunNorSaysAnything() {
        val orders = listOf(true, false)
        assertTrue(orders.size < 10, "the bed: a bounded walk")
        for (oldFirst in orders) {
            val b = Bed()
            b.open()
            b.tap(CHECK)
            b.back()
            b.open()
            assertFalse(b.actions.healthBreachesRuns, "oldFirst=$oldFirst: opened again, nothing runs")
            b.actions.checkBreaches {}
            b.seen()
            assertEquals(2, b.api.checks, "oldFirst=$oldFirst: a second check asked")
            assertTrue(b.actions.healthBreachesRuns, "oldFirst=$oldFirst: the second runs")
            val old = b.api.waiting[0]
            val new = b.api.waiting[1]
            if (oldFirst) {
                old.complete(ActionResult.Failed("k9-old"))
                b.seen()
                assertNull(b.said(), "the old answer says nothing")
                assertTrue(b.actions.healthBreachesRuns, "the old answer does not end the second run")
                assertFalse(b.press(CHECK).enabled, "the second is still awaited")
                new.complete(ActionResult.Failed("k9-new"))
                b.seen()
                assertEquals("k9-new", b.said())
            } else {
                new.complete(ActionResult.Failed("k9-new"))
                b.seen()
                assertEquals("k9-new", b.said())
                old.complete(ActionResult.Ok)
                b.seen()
                assertEquals("k9-new", b.said(), "an old done answer clears nothing")
            }
            assertFalse(b.actions.healthBreachesRuns, "oldFirst=$oldFirst: both ended")
            b.crashes.none()
        }
    }

    /** Attack: a new call with no row in the fault table, an id twice, one outside the vault's, or a row holding text of its own. */
    @Test
    fun everyNewCallHasItsFaultRowAndThePageHoldsOnlyNamesCountsSentencesAndPlaceholders() {
        val names = faultRows.map { it.name }
        for (call in listOf("checkBreaches", "healthBreachesSaid", "healthBreachesRuns")) {
            assertEquals(1, names.count { it == "actions.$call" }, call)
        }
        val b = Bed()
        val logins = listOf(login("a", "k9-one", "k9-weak", reused = 3, breaches = 5), login("b", "k9-two", "k9-strong", reused = 1, breaches = 1))
        b.api.view = view(logins)
        b.open()
        b.tap(CHECK)
        b.answer(ActionResult.Failed("k9-said"))
        b.api.view = view(logins, ScanProgressView(1, 2))
        b.seen()
        val tileLabels = listOf(
            IphonePlaceholder.HEALTH_TILE_LOGINS, IphonePlaceholder.HEALTH_TILE_WEAK, IphonePlaceholder.HEALTH_TILE_REUSED,
            IphonePlaceholder.HEALTH_TILE_BREACHED, IphonePlaceholder.HEALTH_TILE_DUPLICATES, IphonePlaceholder.HEALTH_TILE_UNCHECKED,
            IphonePlaceholder.HEALTH_TILE_FAILING,
        ).map { IphoneSentences.placeholder(it).shown() + ": " }
        val own = setOf("k9-said", "k9-one", "k9-two")
        val lineParts = setOf(
            "k9-weak", "k9-strong",
            counted(3, IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE),
            counted(1, IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE),
            counted(5, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE),
            counted(1, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE),
        )
        // The page draws one part at a time under its tabs: every sweep of the page runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
            val pageIds = page(b)
            for (row in b.all().filter { it.id in pageIds }) {
                val texts = when (row) {
                    is IphoneRow.Line -> listOf(row.text)
                    is IphoneRow.Title -> listOf(row.text)
                    is IphoneRow.Press -> listOf(row.label)
                    is IphoneRow.Back -> listOf(row.label)
                    is IphoneRow.Pick -> listOf(row.label)
                    is IphoneRow.Many -> row.entries.flatMap { listOfNotNull(it.title, it.detail, it.mark, it.spoken) }
                    else -> error("$part: a row of another kind: ${row.id}")
                }
                for (text in texts) {
                    when (text) {
                        is IphoneText.Ph -> {}
                        is IphoneText.Plain -> assertTrue(
                            text.text in own || tileLabels.any { text.text.startsWith(it) } || text.text.split(SEP).all { it in lineParts },
                            "$part: ${row.id}: ${text.text}",
                        )
                    }
                }
            }
        }
        b.crashes.none()
    }
}
