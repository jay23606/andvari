package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CheckRunView
import io.silencelen.andvari.core.app.DuplicateClusterView
import io.silencelen.andvari.core.app.DuplicateMemberView
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.StalenessView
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

/** The Password health page's logins by when they were last checked: the choice to show snoozed logins, Stop snoozing and its answer. */
class IphoneHealthCheckedTest {
    /** The fake, handing its open content with a health view this bed sets; each action waits for an answer the bed gives. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(emptyList())
        var stateBusy = false
        var snapshotBusy = false
        var stopped = false
        var throwAtAct = false
        val asked = ArrayList<String>()
        val shows = ArrayList<Boolean>()
        var checks = 0
        val waiting = ArrayList<CompletableDeferred<ActionResult>>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null, stateBusy, stopped)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null, stateBusy, stopped)) }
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

            override fun setHealthShowSnoozed(show: Boolean) {
                shows += show
            }

            override fun startCheckRun(neverCheckedOnly: Boolean) {
                asked += "run:$neverCheckedOnly"
            }

            override fun checkLogin(itemId: String) {
                asked += "check:$itemId"
            }

            private suspend fun act(what: String): ActionResult {
                asked += what
                if (throwAtAct) throw IllegalStateException("k9-fault")
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }

            override suspend fun checkBreaches(): ActionResult {
                checks++
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }

            override suspend fun unsnoozeLogin(itemId: String): ActionResult = act("unsnooze:$itemId")
            override suspend fun keepDuplicate(signature: String, keepId: String): ActionResult = act("keep:$signature:$keepId")
            override suspend fun mergeDuplicates(signature: String): ActionResult = act("merge:$signature")
            override suspend fun markNotDuplicates(signature: String): ActionResult = act("mark:$signature")
            override suspend fun restoreDuplicates(signature: String): ActionResult = act("restore:$signature")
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
            api.view = standard()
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
        fun choice(): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == SHOW }, SHOW)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(HEALTH)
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
            assertFalse(d.isCompleted, "the bed: an action waits")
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
        const val HEALTH = "vault.health"
        const val BACK = "vault.health.back"
        const val TITLE = "vault.health.title"
        const val TILE = "vault.health.tile."
        const val REFRESH = "vault.health.refresh"
        const val SAID = "vault.health.said"
        const val CHECK = "vault.health.checkBreaches"
        const val GROUP = "vault.health.duplicate."
        const val CHECKED = "vault.health.checked."
        const val CHECKED_LINE = "vault.health.checked.line"
        const val SHOW = "vault.health.checked.showSnoozed"
        const val ALL = "vault.health.checked.allSnoozed"
        const val SEP = "  ·  "

        val TILES = (0 until 7).map { "$TILE$it" }
        val TABS = listOf("vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked")
        val HEAD = listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS

        /** The three part titles that once stood under the tabs: none is drawn, as the chosen tab names its part. */
        val GONE_TITLES = listOf("vault.health.passwords.title", "vault.health.duplicates.title", "vault.health.checked.title")

        fun tiles() = HealthTilesView(2, 0, 0, null, null, 0, 0, 0)

        fun view(
            staleness: List<StalenessView>,
            showSnoozed: Boolean = false,
            allSnoozed: Boolean = false,
            duplicates: List<DuplicateClusterView> = emptyList(),
            passwords: List<HealthPasswordView> = emptyList(),
            run: CheckRunView? = null,
        ) = HealthView(tiles(), passwords, duplicates, emptyList(), staleness, showSnoozed, allSnoozed, null, false, null, null, null, run)

        fun stale(
            id: String,
            name: String = "k9-name-$id",
            username: String = "k9-user-$id",
            failing: Boolean = false,
            dates: String = "k9-dates-$id",
            snoozed: Boolean = false,
            neverChecked: Boolean = false,
        ) = StalenessView(id, name, username, "k9-state-$id", failing, dates, snoozed, neverChecked)

        /** Three logins: one whose last check failed, one snoozed, one with no username and no dates. */
        fun standard() = view(listOf(stale("x", failing = true), stale("y", snoozed = true), stale("z", username = "", dates = "")))

        fun group(signature: String, ids: List<String>) = DuplicateClusterView(
            signature, "k9-sites-$signature", true,
            ids.map { DuplicateMemberView(it, "k9-name-$it", "k9-user-$it", "k9-vault-$it", "k9-keep-$it", null) }, "k9-merge-$signature", null,
        )

        fun ContentState.with(h: HealthView?, isBusy: Boolean, isStopped: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped || isStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)
    private fun plain(text: IphoneText, what: String): String = assertIs<IphoneText.Plain>(text, what).text

    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** Attack: a row out of Android's order, dates drawn empty, a Stop snoozing where the login is not snoozed, a state in the wrong look. */
    @Test
    fun theRowsStandInAndroidsOrder() {
        val b = Bed()
        b.open()
        b.tab("checked")
        val logins = listOf(
            "${CHECKED}x", "${CHECKED}x.state", "${CHECKED}x.dates", "${CHECKED}x.check",
            "${CHECKED}y", "${CHECKED}y.state", "${CHECKED}y.dates", "${CHECKED}y.check", "${CHECKED}y.unsnooze",
            "${CHECKED}z", "${CHECKED}z.state", "${CHECKED}z.check",
        )
        assertEquals(HEAD + listOf(CHECKED_LINE, SHOW, "${CHECKED}runAll") + logins, page(b))
        assertTrue(GONE_TITLES.none { it in b.ids() }, "no part title stands under the tabs: ${b.ids()}")
        assertEquals(IphonePlaceholder.HEALTH_STALENESS, ph(b.line(CHECKED_LINE).text, "line").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_SHOW_SNOOZED, ph(b.choice().label, "choice").placeholder)
        assertEquals("k9-name-x" + SEP + "k9-user-x", plain(b.line("${CHECKED}x").text, "name x"))
        assertEquals("k9-name-z", plain(b.line("${CHECKED}z").text, "name z"))
        assertEquals("k9-state-x", plain(b.line("${CHECKED}x.state").text, "state x"))
        assertEquals(IphoneLineLook.ERROR, b.line("${CHECKED}x.state").look)
        assertEquals(IphoneLineLook.QUIET, b.line("${CHECKED}y.state").look)
        assertEquals(IphoneLineLook.QUIET, b.line("${CHECKED}z.state").look)
        assertEquals("k9-dates-y", plain(b.line("${CHECKED}y.dates").text, "dates y"))
        assertEquals(IphoneLineLook.QUIET, b.line("${CHECKED}y.dates").look)
        assertEquals(IphonePlaceholder.HEALTH_UNSNOOZE, ph(b.press("${CHECKED}y.unsnooze").label, "unsnooze").placeholder)
        b.crashes.none()

        val none = Bed()
        none.api.view = view(emptyList())
        none.open()
        none.tab("checked")
        assertEquals(HEAD + listOf(CHECKED_LINE, SHOW), page(none))
        none.crashes.none()

        val all = Bed()
        all.api.view = view(emptyList(), allSnoozed = true)
        all.open()
        all.tab("checked")
        assertEquals(HEAD + listOf(CHECKED_LINE, SHOW, ALL), page(all))
        assertEquals(IphonePlaceholder.HEALTH_ALL_SNOOZED, ph(all.line(ALL).text, "all snoozed").placeholder)
        all.crashes.none()
    }

    /** Attack: the choice keeping a state of its own, saying other than the view, asking the same as the view or twice. */
    @Test
    fun theChoiceSaysTheViewAndAsksTheOpposite() {
        val b = Bed()
        b.open()
        b.tab("checked")
        assertFalse(b.choice().chosen, "off as the view says")
        assertTrue(b.choice().enabled)
        val kept = b.choice()
        b.choice().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(true), b.api.shows, "asked once with the opposite")
        assertFalse(b.choice().chosen, "the row follows the view, not the press")

        b.api.view = standard().copy(showSnoozed = true)
        b.seen()
        assertTrue(b.choice().chosen, "a view that changes changes the row")
        b.choice().tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(true, false), b.api.shows, "on: asked with off")
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(true, false, false), b.api.shows, "a tap of an earlier list asks what the view says now")
        assertEquals(emptyList(), b.api.asked, "nothing else asked")

        b.back()
        b.actions.setHealthShowSnoozed(true)
        b.seen()
        assertEquals(listOf(true, false, false), b.api.shows, "no page: nothing asked")
        b.crashes.none()
    }

    /** Attack: Stop snoozing asking twice or another login, enabled when nothing can be saved, while busy or while another action runs. */
    @Test
    fun stopSnoozingAsksOnceAndWaitsForAFreeVault() {
        val b = Bed()
        b.open()
        b.tab("checked")
        val un = "${CHECKED}y.unsnooze"
        assertTrue(b.press(un).enabled, "free")
        b.tap(CHECK)
        assertFalse(b.press(un).enabled, "a breach check runs")
        b.actions.unsnoozeLogin("y") {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "a breach check runs: nothing asked")
        b.answer(ActionResult.Ok)
        assertTrue(b.press(un).enabled, "free again")

        b.tap(un)
        assertEquals(listOf("unsnooze:y"), b.api.asked, "asked once with its id")
        assertFalse(b.press(un).enabled, "running")
        b.actions.unsnoozeLogin("y") {}
        b.tap(CHECK)
        b.seen()
        assertEquals(listOf("unsnooze:y"), b.api.asked, "running: nothing else asked")
        assertEquals(1, b.api.checks, "running: no second breach check")
        b.answer(ActionResult.Ok)

        b.actions.unsnoozeLogin("x") {}
        b.actions.unsnoozeLogin("k9-gone") {}
        b.seen()
        assertEquals(listOf("unsnooze:y"), b.api.asked, "a login that is not snoozed or not listed: nothing asked")

        val shapes: List<Pair<String, (Bed, Boolean) -> Unit>> = listOf(
            "stopped" to { x, on -> x.api.stopped = on },
            "content busy" to { x, on -> x.api.stateBusy = on },
            "engine busy" to { x, on -> x.api.snapshotBusy = on },
        )
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((name, set) in shapes) {
            set(b, true)
            b.seen()
            assertFalse(b.press(un).enabled, name)
            b.actions.unsnoozeLogin("y") {}
            b.seen()
            assertEquals(listOf("unsnooze:y"), b.api.asked, "$name: nothing asked")
            set(b, false)
            b.seen()
            assertTrue(b.press(un).enabled, "$name: free again")
        }
        b.crashes.none()
    }

    /** Attack: a failure not said, a done answer leaving it, a contained fault setting a line, a late answer said, a run left open. */
    @Test
    fun theAnswerIsThePagesOneLine() {
        val un = "${CHECKED}y.unsnooze"
        val b = Bed()
        b.open()
        b.tab("checked")
        b.tap(un)
        b.answer(ActionResult.Failed("k9-failed"))
        assertEquals("k9-failed", b.said())
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        b.tap(un)
        assertNull(b.said(), "the press clears it")
        b.answer(ActionResult.Ok)
        assertNull(b.said(), "done: nothing")
        b.tap(un)
        b.answer(ActionResult.NotDone("k9-not"))
        assertEquals("k9-not", b.said())
        b.tap(un)
        b.answer(ActionResult.Ok)
        assertNull(b.said(), "a later done clears it")

        b.api.throwAtAct = true
        b.tap(un)
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "the model's line")
        assertNull(b.said(), "a contained fault sets nothing")
        assertFalse(b.actions.healthBreachesRuns, "the run ended")
        assertTrue(b.press(un).enabled, "the press again")
        b.crashes.none()

        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { x -> x.back() },
            "a lock" to { x ->
                x.actions.lock()
                x.seen()
            },
            "a new content" to { x ->
                x.api.renew()
                x.seen()
            },
            "the model's close" to { x -> x.m.close() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val x = Bed()
            x.open()
            x.tab("checked")
            x.tap(un)
            road(x)
            assertFalse(x.actions.healthBreachesRuns, "$name: the run ended")
            if (name == "a lock") x.unlock()
            if (name != "the model's close") {
                x.open()
                x.tab("checked")
            }
            x.api.waiting.single().complete(ActionResult.Failed("k9-late"))
            x.seen()
            assertNull(x.actions.healthBreachesSaid, "$name: nothing said")
            assertFalse(x.actions.healthBreachesRuns, "$name: no run")
            if (name != "the model's close") {
                assertFalse(SAID in x.ids(), "$name: ${x.ids()}")
                assertTrue(x.press(un).enabled, "$name: the press again")
            }
            x.crashes.none()
        }
    }

    /** Attack: a name or a username with a direction override and a line break drawn as written. */
    @Test
    fun aLoginsNameLineIsSafeLabels() {
        val over = Char(0x202E).toString()
        val brk = Char(10).toString()
        fun hostile(tag: String) = "k9-$tag" + over + "evil" + brk + "x"
        val name = hostile("name")
        val user = hostile("user")
        val b = Bed()
        b.api.view = view(listOf(stale("x", name = name, username = user)))
        b.open()
        b.tab("checked")
        assertTrue(name != ItemText.label(name), "the bed: the name is changed by the label")
        assertTrue(user != ItemText.label(user), "the bed: the username is changed by the label")
        assertEquals(ItemText.label(name) + SEP + ItemText.label(user), plain(b.line("${CHECKED}x").text, "name line"))
        b.crashes.none()
    }

    /**
     * Pins: an open question of the copies is closed by the choice and by Stop snoozing. A change of tab closes it first
     * (IphoneHealthDuplicatesTest.aChangeOfTabClosesAnOpenQuestion), and a press kept from Last checked acts nothing while
     * Duplicates is on show (the form acts a tap only as the same row of the list on show), so the question is opened
     * by Keep this one's own call while Last checked is on show, and the press is the one drawn there.
     */
    @Test
    fun aPressOfThisListClosesAnOpenQuestion() {
        val keep = "${GROUP}s1.member.a.keep"
        val presses = listOf(SHOW, "${CHECKED}y.unsnooze")
        assertTrue(presses.size < 10, "the bed: a bounded walk")
        for (p in presses) {
            val b = Bed()
            b.api.view = standard().copy(duplicates = listOf(group("s1", listOf("a", "b"))))
            b.seen()
            b.open()
            b.tab("duplicates")
            b.tap(keep)
            assertNotNull(b.actions.healthDuplicateAsked, "$p: the bed: a question open")
            b.tab("checked")
            assertNull(b.actions.healthDuplicateAsked, "$p: the change of tab closes it")

            val held = if (p == SHOW) b.choice().tap else b.press(p).tap
            b.tab("duplicates")
            b.tap(keep)
            assertNotNull(b.actions.healthDuplicateAsked, p)
            held.press(emptyMap())
            b.seen()
            assertNotNull(b.actions.healthDuplicateAsked, "$p: a press kept from Last checked acts nothing while Duplicates is on show")
            assertEquals(emptyList(), b.api.shows, "$p: nothing told")
            assertEquals(emptyList(), b.api.asked, "$p: nothing asked")

            b.tab("checked")
            b.actions.askKeepDuplicate("s1", "a")
            b.seen()
            assertNotNull(b.actions.healthDuplicateAsked, "$p: the bed: a question open while Last checked is on show")
            if (p == SHOW) {
                b.choice().tap.press(emptyMap())
                b.seen()
            } else {
                b.tap(p)
                b.answer(ActionResult.Ok)
            }
            assertNull(b.actions.healthDuplicateAsked, "$p closes the question")
            b.crashes.none()
        }
    }

    /** Attack: a new call with no fault row, an id twice, one outside the vault's, a row of text of its own, a press of a check run. */
    @Test
    fun everyNewCallHasItsFaultRowAndTheRowsHoldOnlyNamesTextsAndPlaceholders() {
        val names = faultRows.map { it.name }
        val calls = listOf("setHealthShowSnoozed", "unsnoozeLogin")
        for (call in calls) assertEquals(1, names.count { it == "actions.$call" }, call)

        val b = Bed()
        val run = CheckRunView("x", "k9-run-name", "k9-run-user", "k9-run-site", true, 1, 2)
        b.api.view = view(
            listOf(
                stale("x", name = "k9-same", failing = true, neverChecked = true),
                stale("y", name = "k9-same", snoozed = true),
                stale("z", name = "k9-same", username = "", dates = ""),
            ),
            allSnoozed = true,
            passwords = listOf(HealthPasswordView("x", "k9-same", "k9-strong", false, 0, false, null)),
            run = run,
        )
        b.open()
        b.tab("checked")
        b.tap("${CHECKED}y.unsnooze")
        b.answer(ActionResult.Failed("k9-said"))

        val own = setOf("k9-said", "k9-same" + SEP + "k9-user-x", "k9-same" + SEP + "k9-user-y", "k9-same") +
            listOf("x", "y", "z").map { "k9-state-$it" } + listOf("x", "y").map { "k9-dates-$it" }
        // The page draws one part at a time under its tabs: every sweep of the page runs under each of the three.
        val drawn = HashMap<String, List<String>>()
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
            drawn[part] = ids
            val rows = b.all().filter { it.id.startsWith(CHECKED) || it.id == SAID }
            assertTrue(rows.size < 100, "$part: the bed: a bounded walk")
            for (row in rows) {
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Title -> row.text
                    is IphoneRow.Press -> row.label
                    is IphoneRow.Pick -> row.label
                    else -> null
                }
                when (text) {
                    is IphoneText.Ph -> {}
                    is IphoneText.Plain -> assertTrue(text.text in own, "$part: ${row.id}: ${text.text}")
                    null -> error("$part: a row of another kind: ${row.id}")
                }
            }
            for (row in b.all()) {
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Press -> row.label
                    else -> null
                }
                if (text is IphoneText.Plain && text.text.contains("k9-run")) assertTrue(row.id.startsWith("vault.health.run."), "$part: ${row.id}: only the run's own rows")
            }
        }
        // Last checked is on show again (the loop's last tab): the reads of its own list below.
        val passwordIds = drawn.getValue("passwords")
        val ids = b.ids()
        assertTrue("vault.health.password.x" in passwordIds && "${CHECKED}x" in ids, "a login in both lists: $passwordIds $ids")
        val rows = b.all().filter { it.id.startsWith(CHECKED) || it.id == SAID }
        val presses = rows.filterIsInstance<IphoneRow.Press>()
        assertEquals(listOf("${CHECKED}y.unsnooze"), presses.map { it.id }, "the only press of the list")
        assertFalse(b.api.asked.any { it.startsWith("run:") || it.startsWith("check:") }, "${b.api.asked}")
        b.crashes.none()
    }
}
