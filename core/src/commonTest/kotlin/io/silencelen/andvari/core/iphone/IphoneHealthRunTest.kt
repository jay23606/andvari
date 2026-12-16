package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.CheckRunView
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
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

/** The Password health page's check run: the presses that start it, the login it stands on, its copy, the four answers, Skip and Stop. */
class IphoneHealthRunTest {
    /** The fake, handing its open content with a health view this bed sets; each written answer waits for an answer the bed gives. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view(emptyList())
        var stateBusy = false
        var snapshotBusy = false
        var stopped = false
        val asked = ArrayList<String>()
        val reads = ArrayList<String>()

        /** The secrets asked through the ask, with their use. */
        val asks = ArrayList<SecretUse>()

        /** The ask is answered at once in this bed, with the content's read, as the engine reads at a yes. */
        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            asks += use
            onResult(content?.revealSecret(itemId, field))
        }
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

            override fun startCheckRun(neverCheckedOnly: Boolean) {
                asked += "run:$neverCheckedOnly"
            }

            override fun checkLogin(itemId: String) {
                asked += "check:$itemId"
            }

            override fun skipCheck() {
                asked += "skip"
            }

            override fun stopCheckRun() {
                asked += "stop"
            }

            override fun revealSecret(itemId: String, field: SecretField): String? {
                reads += "$itemId:$field"
                return word(itemId)
            }

            private suspend fun act(what: String): ActionResult {
                asked += what
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }

            override suspend fun recordCheck(itemId: String, result: String): ActionResult = act("record:$itemId:$result")
            override suspend fun unsnoozeLogin(itemId: String): ActionResult = act("unsnooze:$itemId")
            override suspend fun trashGoneLogin(): ActionResult = act("offer:trash")

            override fun keepGoneLogin() {
                asked += "offer:keep"
            }

            override fun answerBadOffer(opening: Boolean) {
                asked += "offer:bad:$opening"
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

        fun runOn(r: CheckRunView?) {
            api.view = api.view.copy(run = r)
            seen()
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
        const val CHECKED = "vault.health.checked."
        const val CHECKED_LINE = "vault.health.checked.line"
        const val SHOW = "vault.health.checked.showSnoozed"
        const val RUN_ALL = "vault.health.checked.runAll"
        const val RUN_NEVER = "vault.health.checked.runNever"
        const val RUN = "vault.health.run."
        const val SEP = "  ·  "

        val WORDS = listOf("ok", "bad", "gone", "blocked")
        val TILES = (0 until 7).map { "$TILE$it" }
        val TABS = listOf("vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked")
        val TAIL = TILES + listOf(CHECK, REFRESH) + TABS + listOf(CHECKED_LINE, SHOW)

        fun word(itemId: String) = "k9-word-$itemId"

        /** The entry an answer's press is drawn with: one of its own for each code, found by its name. */
        fun verdictLine(code: String): IphonePlaceholder =
            assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == "HEALTH_VERDICT_" + code.uppercase() }, "an entry for $code")

        fun at(position: Int, itemId: String) = "$RUN$position.$itemId"

        fun tiles() = HealthTilesView(2, 0, 0, null, null, 0, 0, 0)

        fun view(
            staleness: List<StalenessView>,
            passwords: List<HealthPasswordView> = emptyList(),
            run: CheckRunView? = null,
            offerDelete: HealthOfferView? = null,
            offerBad: HealthOfferView? = null,
        ) = HealthView(tiles(), passwords, emptyList(), emptyList(), staleness, false, false, null, false, null, offerDelete, offerBad, run)

        fun stale(
            id: String,
            name: String = "k9-name-$id",
            username: String = "k9-user-$id",
            snoozed: Boolean = false,
            neverChecked: Boolean = false,
        ) = StalenessView(id, name, username, "k9-state-$id", false, "", snoozed, neverChecked)

        /** Three logins, one snoozed, one never checked. */
        fun standard() = view(listOf(stale("x"), stale("y", snoozed = true), stale("z", neverChecked = true)))

        fun on(id: String, position: Int = 1, total: Int = 3, site: String? = "k9-site-$id", has: Boolean = true) =
            CheckRunView(id, "k9-run-$id", "k9-runuser-$id", site, has, position, total)

        /** The run's rows; [site]: the login has a site the rule opens (each `on` site is a bare host), so its press stands under it. */
        fun runRows(position: Int, itemId: String, site: Boolean, copy: Boolean): List<String> {
            val a = at(position, itemId)
            return listOfNotNull("$a.position", "$a.name", "$a.site".takeIf { site }, "$a.site.open".takeIf { site }, "$a.copy".takeIf { copy }) +
                WORDS.map { "$a.answer.$it" } + listOf("$a.skip", "$a.stop")
        }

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
        val from = ids.indexOf(BACK)
        assertTrue(from >= 0, "the way back: $ids")
        return ids.subList(from, ids.size)
    }

    private fun shapes(): List<Pair<String, (Bed, Boolean) -> Unit>> = listOf(
        "stopped" to { x, on -> x.api.stopped = on },
        "content busy" to { x, on -> x.api.stateBusy = on },
        "engine busy" to { x, on -> x.api.snapshotBusy = on },
    )

    /** Attack: a start press drawn while a run is on or with nothing listed, Check only those never checked with none such, asking twice, enabled while nothing can be saved. */
    @Test
    fun theStartPressesStandAsAndroidsAndAskOnce() {
        val b = Bed()
        b.open()
        b.tab("checked")
        val logins = listOf(
            "${CHECKED}x", "${CHECKED}x.state", "${CHECKED}x.check",
            "${CHECKED}y", "${CHECKED}y.state", "${CHECKED}y.check", "${CHECKED}y.unsnooze",
            "${CHECKED}z", "${CHECKED}z.state", "${CHECKED}z.check",
        )
        assertEquals(listOf(BACK, TITLE) + TAIL + listOf(RUN_ALL, RUN_NEVER) + logins, page(b))
        assertEquals(IphonePlaceholder.HEALTH_RUN_ALL, ph(b.press(RUN_ALL).label, "all").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_RUN_NEVER_CHECKED, ph(b.press(RUN_NEVER).label, "never").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_CHECK_THIS, ph(b.press("${CHECKED}x.check").label, "this").placeholder)

        b.tap(RUN_ALL)
        assertEquals(listOf("run:false"), b.api.asked)
        b.tap(RUN_NEVER)
        assertEquals(listOf("run:false", "run:true"), b.api.asked)
        b.tap("${CHECKED}y.check")
        assertEquals(listOf("run:false", "run:true", "check:y"), b.api.asked, "each once with its argument")
        b.api.asked.clear()

        b.api.view = view(listOf(stale("x"), stale("y")))
        b.seen()
        assertTrue(RUN_ALL in b.ids(), "a list: ${b.ids()}")
        assertFalse(RUN_NEVER in b.ids(), "none never checked: ${b.ids()}")
        b.actions.startCheckRun(true)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "none never checked: nothing asked")

        b.api.view = view(emptyList())
        b.seen()
        assertFalse(RUN_ALL in b.ids() || RUN_NEVER in b.ids(), "an empty list: ${b.ids()}")
        b.actions.startCheckRun(false)
        b.actions.checkLogin("x")
        b.seen()
        assertEquals(emptyList(), b.api.asked, "an empty list: nothing asked")

        b.api.view = standard().copy(run = on("x"))
        b.seen()
        val ids = b.ids()
        assertTrue(ids.none { it == RUN_ALL || it == RUN_NEVER || it.endsWith(".check") }, "a run on: $ids")
        b.actions.startCheckRun(false)
        b.actions.startCheckRun(true)
        b.actions.checkLogin("y")
        b.seen()
        assertEquals(emptyList(), b.api.asked, "a run on: nothing asked")

        b.runOn(null)
        val presses = listOf(RUN_ALL, RUN_NEVER, "${CHECKED}x.check")
        val walk = shapes()
        assertTrue(walk.size < 50, "the bed: a bounded walk")
        for ((name, set) in walk) {
            set(b, true)
            b.seen()
            for (p in presses) assertFalse(b.press(p).enabled, "$name: $p")
            b.actions.startCheckRun(false)
            b.actions.checkLogin("x")
            b.seen()
            assertEquals(emptyList(), b.api.asked, "$name: nothing asked")
            set(b, false)
            b.seen()
            for (p in presses) assertTrue(b.press(p).enabled, "$name: $p again")
        }
        b.tap("${CHECKED}y.unsnooze")
        for (p in presses) assertFalse(b.press(p).enabled, "an action runs: $p")
        b.answer(ActionResult.Ok)
        b.crashes.none()
    }

    /** Attack: a row of the run out of Android's order or place, a site or a copy drawn where the login has none, a word not Android's. */
    @Test
    fun theRunsRowsStandInAndroidsOrder() {
        val b = Bed()
        b.open()
        b.tab("checked")
        b.tap("${CHECKED}y.unsnooze")
        b.answer(ActionResult.Failed("k9-failed"))
        b.runOn(on("x", position = 2, total = 5))
        val logins = listOf(
            "${CHECKED}x", "${CHECKED}x.state",
            "${CHECKED}y", "${CHECKED}y.state", "${CHECKED}y.unsnooze",
            "${CHECKED}z", "${CHECKED}z.state",
        )
        assertEquals(listOf(BACK, TITLE, SAID) + runRows(2, "x", site = true, copy = true) + TAIL + logins, page(b))
        val a = at(2, "x")
        val pos = ph(b.line("$a.position").text, "position")
        assertEquals(IphonePlaceholder.HEALTH_RUN_POSITION, pos.placeholder)
        assertEquals(listOf("2", "5"), pos.args)
        assertEquals("k9-run-x" + SEP + "k9-runuser-x", plain(b.line("$a.name").text, "name"))
        assertEquals(ItemText.label("k9-site-x"), plain(b.line("$a.site").text, "site"))
        assertIs<IphoneRow.Line>(b.all().single { it.id == "$a.site" }, "the site is a line, not a press")
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(b.press("$a.copy").label, "copy").placeholder)
        for (w in WORDS) {
            val v = ph(b.press("$a.answer.$w").label, w)
            assertEquals(verdictLine(w), v.placeholder, w)
            assertEquals(emptyList<String>(), v.args, w)
            assertTrue(b.press("$a.answer.$w").enabled, w)
        }
        assertEquals(IphonePlaceholder.HEALTH_SKIP, ph(b.press("$a.skip").label, "skip").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_STOP, ph(b.press("$a.stop").label, "stop").placeholder)

        b.runOn(CheckRunView("z", "k9-run-z", "", null, false, 1, 1))
        assertEquals(listOf(BACK, TITLE, SAID) + runRows(1, "z", site = false, copy = false) + TAIL + logins, page(b))
        assertEquals("k9-run-z", plain(b.line("${at(1, "z")}.name").text, "a name with no username"))
        b.crashes.none()
    }

    /**
     * Attack: an answer drawn with another answer's words, with its code as a slot, with no words or with a placeholder's
     * mark; the four out of order; a press recording another code than its own; an entry of the one shared line kept.
     */
    @Test
    fun eachAnswerSaysItsOwnWordsAndRecordsItsOwnCode() {
        assertTrue(IphonePlaceholder.entries.none { it.name == "HEALTH_VERDICT" }, "no entry of the one shared line")
        assertEquals(listOf("ok", "bad", "gone", "blocked"), WORDS, "the bed: the codes in their order")
        val b = Bed()
        b.open()
        b.runOn(on("x"))
        val a = at(1, "x")
        val answers = b.ids().filter { it.startsWith("$a.answer.") }
        assertEquals(WORDS.map { "$a.answer.$it" }, answers, "the four in their order")
        val shown = ArrayList<String>()
        for (w in WORDS) {
            val line = verdictLine(w)
            val words = assertNotNull(line.words, "$w: its entry has words")
            val label = ph(b.press("$a.answer.$w").label, w)
            assertEquals(line, label.placeholder, "$w: its own entry")
            assertEquals(emptyList<String>(), label.args, "$w: no slot")
            val text = label.shown()
            assertEquals(words, text, "$w: exactly its entry's words")
            assertFalse(label.isPlaceholder, "$w: not a placeholder")
            assertFalse(text.contains('⟦') || text.contains('⟧') || text.contains('{'), "$w: no mark and no open slot in $text")
            assertFalse(text.endsWith(": $w"), "$w: the code is not shown as a value")
            shown += text
        }
        assertEquals(WORDS.size, shown.toSet().size, "four different texts: $shown")
        assertEquals(WORDS, IphoneHealthRows.VERDICTS, "the codes the rows draw")
        b.actions.recordCheck("x", 1, "k9-fifth") {}
        b.seen()
        assertEquals(emptyList<String>(), b.api.asked.toList(), "a fifth code asks nothing")
        assertTrue(b.ids().none { it.endsWith(".k9-fifth") }, "a fifth code is not drawn")
        b.crashes.none()

        for (w in WORDS) {
            val c = Bed()
            c.open()
            c.runOn(on("x"))
            c.tap("$a.answer.$w")
            assertEquals(listOf("record:x:$w"), c.api.asked, "$w: its own code")
            c.answer(ActionResult.Ok)
            c.crashes.none()
        }
    }

    /** Attack: an answer asking twice, another login or another word; a second answer, a kept tap or a direct call while one is awaited; enabled while nothing can be saved. */
    @Test
    fun eachAnswerAsksOnceAndWaitsForItsAnswer() {
        assertTrue(WORDS.size < 10, "the bed: a bounded walk")
        for (w in WORDS) {
            val b = Bed()
            b.open()
            b.runOn(on("x"))
            val a = at(1, "x")
            val kept = b.press("$a.answer.$w")
            b.tap("$a.answer.$w")
            assertEquals(listOf("record:x:$w"), b.api.asked, w)
            for (o in WORDS) assertFalse(b.press("$a.answer.$o").enabled, "$w awaited: $o")
            for (o in WORDS) b.press("$a.answer.$o").tap.press(emptyMap())
            kept.tap.press(emptyMap())
            for (o in WORDS) b.actions.recordCheck("x", 1, o) {}
            b.seen()
            assertEquals(listOf("record:x:$w"), b.api.asked, "$w awaited: nothing else asked")
            b.answer(ActionResult.Failed("k9-failed-$w"))
            assertEquals("k9-failed-$w", b.said(), "$w: the answer is the page's line")
            assertFalse(b.actions.healthBreachesRuns, "$w: the run of the road ended")
            b.crashes.none()
        }

        val b = Bed()
        b.open()
        b.runOn(on("x"))
        val a = at(1, "x")
        b.actions.recordCheck("x", 1, "k9-other") {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "a word that is not Android's: nothing asked")
        val walk = shapes()
        assertTrue(walk.size < 50, "the bed: a bounded walk")
        for ((name, set) in walk) {
            set(b, true)
            b.seen()
            for (o in WORDS) assertFalse(b.press("$a.answer.$o").enabled, "$name: $o")
            assertTrue(b.press("$a.skip").enabled && b.press("$a.stop").enabled, "$name: Skip and Stop stay")
            b.actions.recordCheck("x", 1, "ok") {}
            b.seen()
            assertEquals(emptyList(), b.api.asked, "$name: nothing asked")
            set(b, false)
            b.seen()
        }
        b.crashes.none()
    }

    /** Attack: an answer kept from the login before writing on the next one, on its own a second time, or after the run ended. */
    @Test
    fun anAnswerKeptFromAnotherLoginWritesNothing() {
        val b = Bed()
        b.open()
        b.runOn(on("x", position = 1))
        val kept = b.press("${at(1, "x")}.answer.ok")
        b.tap("${at(1, "x")}.answer.bad")
        b.answer(ActionResult.Ok)
        assertEquals(listOf("record:x:bad"), b.api.asked)
        b.runOn(on("y", position = 2))
        kept.tap.press(emptyMap())
        b.actions.recordCheck("x", 1, "ok") {}
        b.actions.recordCheck("x", 2, "ok") {}
        b.actions.recordCheck("y", 1, "ok") {}
        b.seen()
        assertEquals(listOf("record:x:bad"), b.api.asked, "kept from the login before: nothing written")

        b.tap("${at(2, "y")}.answer.gone")
        b.answer(ActionResult.Ok)
        assertEquals(listOf("record:x:bad", "record:y:gone"), b.api.asked, "the login the run stands on")

        b.runOn(null)
        b.actions.recordCheck("y", 2, "ok") {}
        b.seen()
        assertEquals(listOf("record:x:bad", "record:y:gone"), b.api.asked, "the run ended: nothing written")
        b.crashes.none()
    }

    /**
     * Attack: a copy read twice, past the ask or of another login, the copied word in a row, a copy press where the login
     * has no password, a kept copy giving a word.
     */
    @Test
    fun theCopyReadsOnceThroughTheAskAndTheWordIsNoRow() {
        val b = Bed()
        b.open()
        b.runOn(on("x"))
        val a = at(1, "x")
        val press = b.press("$a.copy")
        assertTrue(press.enabled)
        assertFalse(press.givesClip, "the text is handed over through the press's run")
        val clip = assertNotNull(b.screens.copyStored(press.tap), "a clip")
        assertEquals(word("x"), clip.text)
        assertEquals(IphoneForm.clipTime(b.m.clipboardClearMs()), clip.goneAfterMs, "the model's clipboard time")
        assertEquals(listOf(SecretUse.CLIPBOARD_COPY), b.api.asks, "asked once through the ask, for a copy")
        assertEquals(listOf("x:${SecretField.PASSWORD}"), b.api.reads, "read once, at the ask's answer")
        b.seen()
        assertEquals(IphonePlaceholder.ITEM_COPIED, ph(b.press("$a.copy").label, "the sign").placeholder)
        assertTrue("$a.copy.said" in b.ids(), "the line of the copy: ${b.ids()}")
        // The page draws one part at a time under its tabs: the sweep runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val rows = b.all()
            assertTrue(rows.size < 500, "$part: the bed: a bounded walk")
            for (row in rows) {
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Press -> row.label
                    is IphoneRow.Title -> row.text
                    else -> null
                }
                when (text) {
                    is IphoneText.Plain -> assertFalse(text.text.contains(word("x")), "$part: ${row.id}")
                    is IphoneText.Ph -> assertFalse(text.args.any { it.contains(word("x")) }, "$part: ${row.id}")
                    else -> {}
                }
            }
        }

        b.runOn(on("y", position = 2))
        assertNull(b.screens.copyStored(press.tap), "kept from the login before: no clip")
        assertEquals(1, b.api.reads.size, "kept: nothing read")

        b.runOn(on("z", position = 3, has = false))
        assertFalse(b.ids().any { it.endsWith(".copy") }, "no password: no copy: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: Skip or Stop asking twice; a kept press of the run asking after the page went; a late answer said. */
    @Test
    fun skipAndStopAskOnceAndNothingAfterThePageWent() {
        val b = Bed()
        b.open()
        b.runOn(on("x"))
        b.tap("${at(1, "x")}.skip")
        assertEquals(listOf("skip"), b.api.asked)
        b.tap("${at(1, "x")}.stop")
        assertEquals(listOf("skip", "stop"), b.api.asked, "each once")
        b.back()
        b.actions.skipCheck()
        b.actions.stopCheckRun()
        b.seen()
        assertEquals(listOf("skip", "stop"), b.api.asked, "no page: nothing asked")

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
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val x = Bed()
            x.open()
            x.runOn(on("x"))
            val a = at(1, "x")
            val kept = (runRows(1, "x", site = true, copy = true) - listOf("$a.position", "$a.name", "$a.site")).map { x.press(it) }
            x.tap("$a.answer.gone")
            road(x)
            assertFalse(x.actions.healthBreachesRuns, "$name: the run of the road ended")
            assertTrue(x.ids().none { it.startsWith(RUN) }, "$name: nothing of a run: ${x.ids()}")
            for (p in kept) {
                if (p.id.endsWith(".copy")) assertNull(x.screens.copyStored(p.tap), "$name: ${p.id}") else p.tap.press(emptyMap())
            }
            x.actions.skipCheck()
            x.actions.stopCheckRun()
            x.actions.recordCheck("x", 1, "ok") {}
            val handed = ArrayList<IphoneClip?>()
            x.actions.healthPasswordToCopy("x", 1, "$a.copy") { handed += it }
            assertEquals(listOf<IphoneClip?>(null), handed, "$name: a copy handed directly gives nothing, once")
            assertTrue(x.api.asks.isEmpty(), "$name: nothing asked through the ask")
            x.seen()
            assertEquals(listOf("record:x:gone"), x.api.asked, "$name: nothing more asked")
            assertTrue(x.api.reads.isEmpty(), "$name: nothing read")
            if (name == "a lock") x.unlock()
            x.open()
            x.api.waiting.single().complete(ActionResult.Failed("k9-late"))
            x.seen()
            assertNull(x.actions.healthBreachesSaid, "$name: nothing said")
            assertFalse(SAID in x.ids(), "$name: ${x.ids()}")
            x.crashes.none()
        }
    }

    /** Attack: a new call with no fault row, an id twice or outside the vault's, a name drawn raw, an offer drawn in the run's rows or asked by them. */
    @Test
    fun everyNewCallHasItsFaultRowAndTheRunsRowsAreSafe() {
        val names = faultRows.map { it.name }
        val calls = listOf("startCheckRun", "checkLogin", "healthPasswordToCopy", "recordCheck", "skipCheck", "stopCheckRun")
        for (call in calls) assertEquals(1, names.count { it == "actions.$call" }, call)

        val over = Char(0x202E).toString()
        val brk = Char(10).toString()
        fun hostile(tag: String) = "k9-$tag" + over + "evil" + brk + "x"
        val b = Bed()
        b.api.view = view(
            listOf(stale("x", name = "k9-same"), stale("y", name = "k9-same", neverChecked = true)),
            passwords = listOf(HealthPasswordView("x", "k9-same", "k9-strong", false, 0, false, null)),
            run = CheckRunView("x", hostile("name"), hostile("user"), hostile("site"), true, 1, 2),
            offerDelete = HealthOfferView("x", "k9-offer-gone"),
            offerBad = HealthOfferView("y", "k9-offer-bad"),
        )
        b.seen()
        b.open()
        // The page draws one part at a time under its tabs: every sweep of the page runs under each of the three.
        val drawn = HashMap<String, List<String>>()
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
            drawn[part] = ids
            val rows = b.all()
            assertTrue(rows.size < 500, "$part: the bed: a bounded walk")
            for (row in rows) {
                if (row.id.startsWith("vault.health.offer.")) continue
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Press -> row.label
                    is IphoneRow.Title -> row.text
                    else -> null
                }
                if (text is IphoneText.Plain) assertFalse(text.text.contains("k9-offer"), "$part: ${row.id}: no offer")
                if (text is IphoneText.Ph) assertFalse(text.args.any { it.contains("k9-offer") }, "$part: ${row.id}: no offer")
            }
        }
        // Last checked is on show again (the loop's last tab).
        val passwordIds = drawn.getValue("passwords")
        val ids = b.ids()
        assertTrue("vault.health.password.x" in passwordIds && "${CHECKED}x" in ids && "${at(1, "x")}.name" in ids, "the run's login in both lists: $passwordIds $ids")
        val a = at(1, "x")
        assertTrue(hostile("name") != ItemText.label(hostile("name")), "the bed: the label changes the name")
        assertEquals(ItemText.label(hostile("name")) + SEP + ItemText.label(hostile("user")), plain(b.line("$a.name").text, "name"))
        assertEquals(ItemText.label(hostile("site")), plain(b.line("$a.site").text, "site"))
        for (w in WORDS) b.tap("$a.answer.$w").also { if (b.api.waiting.isNotEmpty() && !b.api.waiting.last().isCompleted) b.answer(ActionResult.Ok) }
        b.tap("$a.skip")
        b.tap("$a.stop")
        assertFalse(b.api.asked.any { it.startsWith("offer:") }, "${b.api.asked}")
        b.crashes.none()
    }
}
