package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DuplicateClusterView
import io.silencelen.andvari.core.app.DuplicateMemberView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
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

/** The Password health page's copies: Keep this one and Merge asked again in place, Not duplicates, Put back, and their answer. */
class IphoneHealthDuplicatesTest {
    /** The fake, handing its open content with a health view this bed sets; each of the four actions waits for an answer the bed gives. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(emptyList(), emptyList())
        var stateBusy = false
        var snapshotBusy = false
        var stopped = false
        var throwAtAct = false
        val asked = ArrayList<String>()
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
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The second press of the question open at [prefix]: the one press whose id goes on from it. */
        fun yes(prefix: String): IphoneRow.Press =
            assertIs<IphoneRow.Press>(all().single { it.id.startsWith("$prefix.") && it is IphoneRow.Press }, prefix)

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
        const val MARKED_TITLE = "vault.health.marked.title"
        const val MARKED = "vault.health.marked."
        const val SEP = "  ·  "

        val TILES = (0 until 7).map { "$TILE$it" }
        val TABS = listOf("vault.health.tabs.passwords", "vault.health.tabs.duplicates", "vault.health.tabs.checked")

        /** The three part titles that once stood under the tabs: none is drawn, as the chosen tab names its part. */
        val GONE_TITLES = listOf("vault.health.passwords.title", "vault.health.duplicates.title", "vault.health.checked.title")

        fun tiles() = HealthTilesView(2, 0, 0, null, null, 0, 0, 0)

        fun view(duplicates: List<DuplicateClusterView>, marked: List<DuplicateClusterView>) =
            HealthView(tiles(), emptyList(), duplicates, marked, emptyList(), false, false, null, false, null, null, null, null)

        fun member(id: String, name: String = "k9-name-$id", keepConfirm: String? = "k9-keep-$id", keepRefusal: String? = null) =
            DuplicateMemberView(id, name, "k9-user-$id", "k9-vault-$id", keepConfirm, keepRefusal)

        fun group(signature: String, members: List<DuplicateMemberView>, mergeConfirm: String? = "k9-merge-$signature", mergeRefusal: String? = null) =
            DuplicateClusterView(signature, "k9-sites-$signature", mergeRefusal == null && mergeConfirm != null, members, mergeConfirm, mergeRefusal)

        /** Two groups (one with a member that cannot be kept, one that cannot be merged) and one marked as not duplicates. */
        fun standard() = view(
            listOf(
                group("s1", listOf(member("a"), member("b", keepRefusal = "k9-refused-b"))),
                group("s2", listOf(member("c"), member("d")), mergeConfirm = null, mergeRefusal = "k9-mr"),
            ),
            listOf(group("s3", listOf(member("e"), member("f")))),
        )

        fun ContentState.with(h: HealthView?, isBusy: Boolean, isStopped: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped || isStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun m(signature: String, id: String) = "$GROUP$signature.member.$id"
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)
    private fun plain(text: IphoneText, what: String): String = assertIs<IphoneText.Plain>(text, what).text

    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        return ids.subList(at, ids.size)
    }

    /** Attack: a row out of Android's order, a press where the engine refuses, the marked groups missing, rows standing with no group. */
    @Test
    fun theRowsStandInAndroidsOrder() {
        val b = Bed()
        b.open()
        b.tab("duplicates")
        val groups = listOf(
            "${GROUP}s1", m("s1", "a"), m("s1", "a") + ".keep", m("s1", "b"), m("s1", "b") + ".refusal", "${GROUP}s1.merge", "${GROUP}s1.notDuplicates",
            "${GROUP}s2", m("s2", "c"), m("s2", "c") + ".keep", m("s2", "d"), m("s2", "d") + ".keep", "${GROUP}s2.mergeRefusal", "${GROUP}s2.notDuplicates",
            MARKED_TITLE, "${MARKED}s3", "${MARKED}s3.putBack",
        )
        assertEquals(listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS + groups, page(b))
        assertTrue(GONE_TITLES.none { it in b.ids() }, "no part title stands under the tabs: ${b.ids()}")
        val head = ph(b.line("${GROUP}s1").text, "group")
        assertEquals(IphonePlaceholder.HEALTH_DUPLICATES, head.placeholder)
        assertEquals(listOf("k9-sites-s1"), head.args)
        assertEquals("k9-name-a" + SEP + "k9-user-a" + SEP + "k9-vault-a", plain(b.line(m("s1", "a")).text, "member"))
        assertEquals("k9-refused-b", plain(b.line(m("s1", "b") + ".refusal").text, "refusal"))
        assertEquals("k9-mr", plain(b.line("${GROUP}s2.mergeRefusal").text, "merge refusal"))
        assertEquals(IphonePlaceholder.HEALTH_KEEP_THIS, ph(b.press(m("s1", "a") + ".keep").label, "keep").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_MERGE, ph(b.press("${GROUP}s1.merge").label, "merge").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_NOT_DUPLICATES, ph(b.press("${GROUP}s1.notDuplicates").label, "not").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_MARKED_NOT_DUPLICATES, ph(b.line(MARKED_TITLE).text, "marked").placeholder)
        assertEquals("k9-sites-s3" + SEP + "k9-name-e, k9-name-f", plain(b.line("${MARKED}s3").text, "marked group"))
        assertEquals(IphonePlaceholder.HEALTH_PUT_BACK, ph(b.press("${MARKED}s3.putBack").label, "put back").placeholder)
        b.crashes.none()

        val none = Bed()
        none.api.view = view(emptyList(), emptyList())
        none.open()
        none.tab("duplicates")
        assertEquals(listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS, page(none))
        none.crashes.none()
    }

    /** Attack: the first press acting, the question missing its sentence or its way back, the second press asking otherwise or twice. */
    @Test
    fun keepAndMergeAskAgainInPlaceAndOnlyTheSecondPressActs() {
        val b = Bed()
        b.open()
        b.tab("duplicates")
        val a = m("s1", "a")
        b.tap("$a.keep")
        assertEquals(emptyList(), b.api.asked, "the first press asks nothing")
        assertEquals("k9-keep-a", plain(b.line("$a.confirm").text, "confirm"))
        val ids = page(b)
        val at = ids.indexOf(a)
        assertEquals(listOf(a, "$a.confirm", "$a.back"), ids.subList(at, at + 3))
        assertTrue(ids[at + 3].startsWith("$a.keep."), "${ids[at + 3]}")
        assertFalse("$a.keep" in ids, "the first press stands no more")
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(b.press("$a.back").label, "back").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_KEEP_THIS, ph(b.yes("$a.keep").label, "yes").placeholder)
        b.tap("$a.back")
        assertEquals(emptyList(), b.api.asked, "Back asks nothing")
        assertTrue("$a.keep" in b.ids() && "$a.confirm" !in b.ids(), "Back closes it: ${b.ids()}")

        b.tap("$a.keep")
        b.yes("$a.keep").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("keep:s1:a"), b.api.asked, "the second press asks once")
        assertTrue("$a.confirm" !in b.ids(), "the question closed")
        b.answer(ActionResult.Ok)

        val g = "${GROUP}s1"
        b.tap("$g.merge")
        assertEquals(listOf("keep:s1:a"), b.api.asked, "the first press of Merge asks nothing")
        assertEquals("k9-merge-s1", plain(b.line("$g.mergeConfirm").text, "merge confirm"))
        assertFalse("$g.notDuplicates" in b.ids(), "the question stands in place of the group's presses")
        b.tap("$g.back")
        assertEquals(listOf("keep:s1:a"), b.api.asked, "Back asks nothing")
        assertTrue("$g.merge" in b.ids() && "$g.notDuplicates" in b.ids(), "${b.ids()}")
        b.tap("$g.merge")
        b.yes("$g.merge").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("keep:s1:a", "merge:s1"), b.api.asked, "the second press of Merge asks once")
        b.answer(ActionResult.Ok)
        b.crashes.none()
    }

    /** Attack: two questions open, a kept tap of a closed question acting, a yes for a question that is not open acting. */
    @Test
    fun oneQuestionAtATimeAndAClosedQuestionCannotAct() {
        val b = Bed()
        b.open()
        b.tab("duplicates")
        val a = m("s1", "a")
        val c = m("s2", "c")
        b.tap("$a.keep")
        val kept = b.yes("$a.keep")
        val first = assertNotNull(b.actions.healthDuplicateAsked)
        b.tap("$c.keep")
        assertTrue("$a.confirm" !in b.ids() && "$c.confirm" in b.ids(), "the second closes the first: ${b.ids()}")
        kept.tap.press(emptyMap())
        b.seen()
        b.actions.confirmDuplicateQuestion(first) {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "a closed question asks nothing")
        assertTrue("$c.confirm" in b.ids(), "the open one stays")

        b.tap("${GROUP}s1.merge")
        assertTrue("$c.confirm" !in b.ids(), "Merge closes the open keep")
        val merge = assertNotNull(b.actions.healthDuplicateAsked)
        b.tap("${GROUP}s1.back")
        b.actions.confirmDuplicateQuestion(merge) {}
        b.actions.confirmDuplicateQuestion(Any()) {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "no question open: nothing asked")

        b.tap("$a.keep")
        val again = b.yes("$a.keep")
        assertFalse(again.id == kept.id, "a new question, a new id")
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "the earlier look's tap asks nothing")
        b.tap(again.id)
        assertEquals(listOf("keep:s1:a"), b.api.asked)
        b.answer(ActionResult.Ok)

        b.tap("$a.keep")
        b.tap(REFRESH)
        assertTrue("$a.confirm" !in b.ids(), "another press of the page closes it")
        b.crashes.none()
    }

    /** Attack: a question staying when its group goes, at the way back, a lock or a new content, or coming back in the next opening. */
    @Test
    fun theQuestionClosesWhenItsGroupOrThePageGoes() {
        val a = m("s1", "a")
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the group goes" to { b ->
                b.api.view = view(listOf(group("s2", listOf(member("c"), member("d")))), emptyList())
                b.seen()
                assertNull(b.actions.healthDuplicateAsked, "the group goes: closed")
                b.api.view = standard()
                b.seen()
            },
            "the member goes" to { b ->
                b.api.view = view(listOf(group("s1", listOf(member("b")))), emptyList())
                b.seen()
                assertNull(b.actions.healthDuplicateAsked, "the member goes: closed")
                b.api.view = standard()
                b.seen()
            },
            "the way back" to { b -> b.back() },
            "a lock" to { b ->
                b.actions.lock()
                b.seen()
                b.unlock()
            },
            "a new content" to { b ->
                b.api.renew()
                b.seen()
            },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            b.open()
            b.tab("duplicates")
            b.tap("$a.keep")
            assertTrue("$a.confirm" in b.ids(), name)
            val kept = b.yes("$a.keep")
            road(b)
            if (BACK !in b.ids()) {
                b.open()
                b.tab("duplicates")
            }
            assertNull(b.actions.healthDuplicateAsked, "$name: no question")
            assertTrue("$a.confirm" !in b.ids() && "$a.keep" in b.ids(), "$name: ${b.ids()}")
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "$name: nothing asked")
            b.crashes.none()
        }
    }

    /**
     * Attack: a Keep or Merge question staying open, unseen, while another tab is on show, and standing again on the way
     * back to Duplicates, where its yes can lose logins; a yes kept from it acting after. Android drops the question with
     * its tab (the cluster's `remember` in VaultHealthScreens.kt is composed only under the Duplicates tab). The tab on
     * show chosen again is no change, and its question stays.
     */
    @Test
    fun aChangeOfTabClosesAnOpenQuestion() {
        val a = m("s1", "a")
        val g = "${GROUP}s1"
        for ((press, other) in listOf("$a.keep" to "passwords", "$a.keep" to "checked", "$g.merge" to "passwords", "$g.merge" to "checked")) {
            val name = "$press, then $other"
            val b = Bed()
            b.open()
            b.tab("duplicates")
            b.tap(press)
            assertNotNull(b.actions.healthDuplicateAsked, "$name: the bed: a question open")
            val kept = b.yes(press)
            b.tab(other)
            assertNull(b.actions.healthDuplicateAsked, "$name: the change of tab closes the question")
            b.tab("duplicates")
            assertNull(b.actions.healthDuplicateAsked, "$name: no question on the way back")
            assertTrue(press in b.ids(), "$name: the first press stands again: ${b.ids()}")
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(emptyList(), b.api.asked, "$name: nothing asked")
            b.crashes.none()
        }
        val b = Bed()
        b.open()
        b.tab("duplicates")
        b.tap("$a.keep")
        b.tab("duplicates")
        assertNotNull(b.actions.healthDuplicateAsked, "the tab on show chosen again keeps its question")
        b.crashes.none()
    }

    /** Attack: Not duplicates or Put back asking later or twice, a press enabled when nothing can be saved or while busy or running. */
    @Test
    fun notDuplicatesAndPutBackActAtOnceAndEveryPressWaitsForAFreeVault() {
        val b = Bed()
        b.open()
        b.tab("duplicates")
        b.tap("${GROUP}s1.notDuplicates")
        assertEquals(listOf("mark:s1"), b.api.asked)
        val presses = listOf(m("s1", "a") + ".keep", "${GROUP}s1.merge", "${GROUP}s1.notDuplicates", "${MARKED}s3.putBack")
        for (p in presses) assertFalse(b.press(p).enabled, "running: $p")
        b.tap("${MARKED}s3.putBack")
        b.actions.restoreDuplicates("s3") {}
        b.actions.markNotDuplicates("s2") {}
        b.actions.askKeepDuplicate("s1", "a")
        b.seen()
        assertNull(b.actions.healthDuplicateAsked, "running: no question")
        assertEquals(listOf("mark:s1"), b.api.asked, "running: nothing else asked")
        b.answer(ActionResult.Ok)
        for (p in presses) assertTrue(b.press(p).enabled, "free: $p")
        b.tap("${MARKED}s3.putBack")
        assertEquals(listOf("mark:s1", "restore:s3"), b.api.asked)
        b.answer(ActionResult.Ok)

        b.tap(m("s1", "a") + ".keep")
        val shapes: List<Pair<String, (Bed, Boolean) -> Unit>> = listOf(
            "stopped" to { x, on -> x.api.stopped = on },
            "content busy" to { x, on -> x.api.stateBusy = on },
            "engine busy" to { x, on -> x.api.snapshotBusy = on },
        )
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((name, set) in shapes) {
            set(b, true)
            b.seen()
            for (p in presses.drop(1)) assertFalse(b.press(p).enabled, "$name: $p")
            assertFalse(b.yes(m("s1", "a") + ".keep").enabled, "$name: the second press")
            b.actions.confirmDuplicateQuestion(assertNotNull(b.actions.healthDuplicateAsked, name)) {}
            b.actions.markNotDuplicates("s1") {}
            b.actions.restoreDuplicates("s3") {}
            b.actions.askMergeDuplicates("s1")
            b.seen()
            assertEquals(listOf("mark:s1", "restore:s3"), b.api.asked, "$name: nothing asked")
            set(b, false)
            b.seen()
            if (b.actions.healthDuplicateAsked == null) b.tap(m("s1", "a") + ".keep")
        }
        b.crashes.none()
    }

    /** Attack: an action's failure not said, a done answer leaving it, a contained fault setting a line, a late answer said. */
    @Test
    fun theAnswerIsThePagesOneLine() {
        val b = Bed()
        b.open()
        b.tab("duplicates")
        b.tap("${GROUP}s1.notDuplicates")
        b.answer(ActionResult.Failed("k9-failed"))
        assertEquals("k9-failed", b.said())
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        b.tap("${MARKED}s3.putBack")
        b.answer(ActionResult.Ok)
        assertNull(b.said(), "done clears it")
        b.tap("${GROUP}s1.merge")
        b.yes("${GROUP}s1.merge").tap.press(emptyMap())
        b.seen()
        b.answer(ActionResult.NotDone("k9-not"))
        assertEquals("k9-not", b.said())
        b.tap(CHECK)
        assertNull(b.said(), "the breach check's press clears it")
        b.answer(ActionResult.Failed("k9-breach"))
        assertEquals("k9-breach", b.said())
        b.tap("${GROUP}s1.notDuplicates")
        assertNull(b.said(), "an action's press clears it")
        b.answer(ActionResult.NotDone(null))
        assertNull(b.said(), "no message: nothing")

        b.api.throwAtAct = true
        b.tap("${MARKED}s3.putBack")
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "the model's line")
        assertNull(b.said(), "a contained fault sets nothing")
        assertFalse(b.actions.healthBreachesRuns, "the run ended")
        assertTrue(b.press("${MARKED}s3.putBack").enabled, "the press again")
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
            x.tab("duplicates")
            x.tap("${GROUP}s1.notDuplicates")
            road(x)
            assertFalse(x.actions.healthBreachesRuns, "$name: the run ended")
            if (name == "a lock") x.unlock()
            if (name != "the model's close") {
                x.open()
                x.tab("duplicates")
            }
            x.api.waiting.single().complete(ActionResult.Failed("k9-late"))
            x.seen()
            assertNull(x.actions.healthBreachesSaid, "$name: nothing said")
            assertFalse(x.actions.healthBreachesRuns, "$name: no run")
            if (name != "the model's close") {
                assertFalse(SAID in x.ids(), "$name: ${x.ids()}")
                assertTrue(x.press("${GROUP}s1.notDuplicates").enabled, "$name: the press again")
            }
            x.crashes.none()
        }
    }

    /** Attack: a co-member's name, username, vault name or sites with a direction override and a line break, drawn as written. */
    @Test
    fun aCopysLinesAndAMarkedGroupsLineAreSafeLabels() {
        val over = Char(0x202E).toString()
        val brk = Char(10).toString()
        fun hostile(tag: String) = "k9-$tag" + over + "evil" + brk + "x"
        val mbr = DuplicateMemberView("a", hostile("name"), hostile("user"), hostile("vault"), "k9-keep-a", null)
        val shown = DuplicateClusterView("s1", "k9-sites-s1", true, listOf(mbr, member("b")), "k9-merge-s1", null)
        val markedSites = hostile("sites")
        val markedFirst = hostile("marked")
        val marked = DuplicateClusterView(
            "s3", markedSites, true,
            listOf(DuplicateMemberView("e", markedFirst, "k9-user-e", "k9-vault-e", "k9-keep-e", null), member("f")), "k9-merge-s3", null,
        )
        val b = Bed()
        b.api.view = view(listOf(shown), listOf(marked))
        b.open()
        b.tab("duplicates")
        assertTrue(mbr.name != ItemText.label(mbr.name), "the bed: the name is changed by the label")
        assertTrue(markedSites != ItemText.label(markedSites), "the bed: the sites are changed by the label")
        assertEquals(
            ItemText.label(mbr.name) + SEP + ItemText.label(mbr.username) + SEP + ItemText.label(mbr.vaultName),
            plain(b.line(m("s1", "a")).text, "copy"),
        )
        assertEquals(
            ItemText.label(markedSites) + SEP + ItemText.label(markedFirst) + ", " + ItemText.label("k9-name-f"),
            plain(b.line(MARKED + "s3").text, "marked group"),
        )
        b.crashes.none()
    }

    /** Pins: an open question is closed by Check for breaches, Not duplicates, Put back and the message's Close. */
    @Test
    fun everyOtherPressOfThePageClosesAnOpenQuestion() {
        val presses = listOf(CHECK, "${GROUP}s2.notDuplicates", "${MARKED}s3.putBack", "vault.health.message.close")
        assertTrue(presses.size < 10, "the bed: a bounded walk")
        for (p in presses) {
            val b = Bed()
            b.api.view = standard().copy(message = "k9-message")
            b.seen()
            b.open()
            b.tab("duplicates")
            b.tap(m("s1", "a") + ".keep")
            assertNotNull(b.actions.healthDuplicateAsked, p)
            b.tap(p)
            if (p == presses.last()) {
                assertEquals(emptyList(), b.api.asked, "$p asks nothing")
            } else {
                b.answer(ActionResult.Ok)
            }
            assertNull(b.actions.healthDuplicateAsked, "$p closes the question")
            b.crashes.none()
        }
    }

    /** Attack: a new call with no row in the fault table, an id twice, one outside the vault's, or a row holding text of its own. */
    @Test
    fun everyNewCallHasItsFaultRowAndTheRowsHoldOnlyNamesSentencesAndPlaceholders() {
        val names = faultRows.map { it.name }
        val calls = listOf(
            "askKeepDuplicate", "askMergeDuplicates", "closeDuplicateQuestion", "confirmDuplicateQuestion", "markNotDuplicates",
            "restoreDuplicates", "healthDuplicateAsked",
        )
        for (call in calls) assertEquals(1, names.count { it == "actions.$call" }, call)

        val b = Bed()
        b.api.view = view(
            listOf(
                group("s1", listOf(member("a", name = "k9-same"), member("b", name = "k9-same"))),
                group("s2", listOf(member("c", name = "k9-same"), member("d", name = "k9-same", keepRefusal = "k9-refused")), mergeConfirm = null, mergeRefusal = "k9-mr"),
            ),
            listOf(group("s3", listOf(member("e", name = "k9-same")))),
        )
        b.open()
        b.tab("duplicates")
        b.tap(m("s1", "a") + ".keep")
        b.tap("${GROUP}s1.notDuplicates")
        b.answer(ActionResult.Failed("k9-said"))
        b.tap(m("s1", "b") + ".keep")
        val own = setOf("k9-said", "k9-refused", "k9-mr", "k9-keep-b", "k9-sites-s3" + SEP + "k9-same")
        val memberLines = listOf("a", "b", "c", "d").map { "k9-same" + SEP + "k9-user-$it" + SEP + "k9-vault-$it" }.toSet()
        // The page draws one part at a time under its tabs: every sweep of the page runs under each of the three.
        // Duplicates first, the tab on show chosen again: a change of tab closes the open question, so only this pass meets it.
        for (part in listOf("duplicates", "passwords", "checked")) {
            b.tab(part)
            val ids = b.ids()
            if (part == "duplicates") assertTrue(m("s1", "b") + ".confirm" in ids, "the bed: the question stands under Duplicates: $ids")
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
            val pageIds = page(b)
            for (row in b.all().filter { it.id in pageIds && it.id.startsWith(HEALTH + ".d") || it.id.startsWith(HEALTH + ".m") || it.id == SAID }) {
                val text = when (row) {
                    is IphoneRow.Line -> row.text
                    is IphoneRow.Title -> row.text
                    is IphoneRow.Press -> row.label
                    else -> null
                }
                when (text) {
                    is IphoneText.Ph -> {}
                    is IphoneText.Plain -> assertTrue(text.text in own || text.text in memberLines, "$part: ${row.id}: ${text.text}")
                    null -> error("$part: a row of another kind: ${row.id}")
                }
            }
        }
        b.crashes.none()
    }
}
