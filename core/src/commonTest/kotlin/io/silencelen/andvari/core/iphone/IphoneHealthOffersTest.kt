package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CheckRunView
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.StalenessView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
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

/** The Password health page's two offers after an answer: Keep it and Move to trash, Later and Open the item. */
class IphoneHealthOffersTest {
    /** The fake, handing its open content with a health view this bed sets; each written answer waits for an answer the bed gives. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(emptyList())
        var stateBusy = false
        var snapshotBusy = false
        var stopped = false
        val asked = ArrayList<String>()
        val waiting = ArrayList<CompletableDeferred<ActionResult>>()
        /** Where set, each close of the view is noted with what it gives at that moment. */
        var atClose: (() -> String)? = null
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
                atClose?.let { asked += "close:" + it() }
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override fun skipCheck() {
                asked += "skip"
            }

            override fun stopCheckRun() {
                asked += "stop"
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
        /** The press [id]; for a press of the offers, the one drawn now, whose id holds its login's. */
        fun press(id: String): IphoneRow.Press =
            assertIs<IphoneRow.Press>(all().single { if (id in PRESSES) it.id.startsWith("$id.") else it.id == id }, id)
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

        /** Both offers: the login [gone] marked as gone, the login [bad] marked as refusing its password. */
        fun offers(gone: String?, bad: String?) {
            api.view = api.view.copy(
                offerDelete = gone?.let { HealthOfferView(it, "k9-gone-$it") },
                offerBad = bad?.let { HealthOfferView(it, "k9-bad-$it") },
            )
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

        /** The id of an item the vault holds, seeded once. */
        fun held(): String {
            val c = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            if (c.state.items.isEmpty()) c.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-held", "k9-body")
            seen()
            return c.state.items.single().itemId
        }

        fun said(): String? = all().singleOrNull { it.id == SAID }?.let { assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(it).text).text }
    }

    private companion object {
        const val BACK = "vault.health.back"
        const val TITLE = "vault.health.title"
        const val SAID = "vault.health.said"
        const val CHECKED = "vault.health.checked."
        const val RUN = "vault.health.run."
        const val GONE_LINE = "vault.health.offer.gone.line"
        const val KEEP = "vault.health.offer.gone.keep"
        const val TRASH = "vault.health.offer.gone.trash"
        const val BAD_LINE = "vault.health.offer.bad.line"
        const val LATER = "vault.health.offer.bad.later"
        const val OPEN = "vault.health.offer.bad.open"
        const val NEW = "vault.health.offer.bad.new"

        val PRESSES = listOf(KEEP, TRASH, LATER, OPEN)

        /** The rows of both offers in Android's order, for the login [gone] marked as gone and [bad] refusing its password. */
        fun offerIds(gone: String?, bad: String?): List<String> =
            (if (gone == null) emptyList() else listOf(GONE_LINE, "$KEEP.$gone", "$TRASH.$gone")) +
                (if (bad == null) emptyList() else listOf(BAD_LINE, "$LATER.$bad", "$OPEN.$bad", "$NEW.$bad"))

        fun offerRows(ids: List<String>): List<String> = ids.filter { it.startsWith("vault.health.offer.") }

        fun view(staleness: List<StalenessView>) =
            HealthView(HealthTilesView(2, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), staleness, false, false, null, false, null, null, null, null)

        fun stale(id: String, snoozed: Boolean = false) = StalenessView(id, "k9-name-$id", "k9-user-$id", "k9-state-$id", false, "", snoozed, false)

        /** Two logins, one snoozed. */
        fun standard() = view(listOf(stale("x"), stale("y", snoozed = true)))

        fun on(id: String) = CheckRunView(id, "k9-run-$id", "k9-runuser-$id", "k9-site-$id", true, 1, 2)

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

    private fun page(b: Bed): List<String> {
        val ids = b.ids()
        val from = ids.indexOf(BACK)
        assertTrue(from >= 0, "the way back: $ids")
        return ids.subList(from, ids.size)
    }

    /** Every press of both offers, tapped as drawn now, and every call of them asked directly for [gone] and [bad]. */
    private fun pressAll(b: Bed, kept: List<IphoneRow.Press>, gone: String, bad: String) {
        assertTrue(kept.size < 50, "the bed: a bounded walk")
        for (p in kept) p.tap.press(emptyMap())
        b.actions.keepGoneLogin(gone) {}
        b.actions.trashGoneLogin(gone) {}
        b.actions.declineBadOffer(bad) {}
        b.actions.openBadOffer(bad)
    }

    /** Attack: an offer drawn after the run or before what was said, a press out of Android's order, Move to trash enabled while nothing can be saved, rows with no offer. */
    @Test
    fun theOffersStandAtAndroidsPlaceInAndroidsOrder() {
        val b = Bed()
        b.open()
        assertTrue(b.ids().none { it.startsWith("vault.health.offer.") }, "no offer: ${b.ids()}")
        b.api.view = standard().copy(run = on("y"))
        b.offers("x", "y")
        val run = b.ids().filter { it.startsWith(RUN) }
        assertTrue(run.isNotEmpty(), "the bed: a run: ${b.ids()}")
        val both = offerIds("x", "y")
        assertEquals(listOf(BACK, TITLE) + both + run, page(b).subList(0, 2 + both.size + run.size))

        val gone = ph(b.line(GONE_LINE).text, "gone")
        assertEquals(IphonePlaceholder.HEALTH_OFFER_GONE, gone.placeholder)
        assertEquals(listOf(ItemText.label("k9-gone-x")), gone.args.toList())
        val bad = ph(b.line(BAD_LINE).text, "bad")
        assertEquals(IphonePlaceholder.HEALTH_OFFER_BAD, bad.placeholder)
        assertEquals(listOf(ItemText.label("k9-bad-y")), bad.args.toList())
        assertEquals(IphonePlaceholder.HEALTH_KEEP_IT, ph(b.press(KEEP).label, "keep").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_TO_TRASH, ph(b.press(TRASH).label, "trash").placeholder)
        assertEquals(IphonePlaceholder.LATER, ph(b.press(LATER).label, "later").placeholder)
        assertEquals(IphonePlaceholder.HEALTH_OPEN_ITEM, ph(b.press(OPEN).label, "open").placeholder)
        for (p in PRESSES) assertTrue(b.press(p).enabled, p)

        val shapes: List<Pair<String, (Bed, Boolean) -> Unit>> = listOf(
            "stopped" to { x, on -> x.api.stopped = on },
            "content busy" to { x, on -> x.api.stateBusy = on },
            "engine busy" to { x, on -> x.api.snapshotBusy = on },
        )
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((name, set) in shapes) {
            set(b, true)
            b.seen()
            assertFalse(b.press(TRASH).enabled, "$name: Move to trash")
            for (p in listOf(KEEP, LATER, OPEN)) assertTrue(b.press(p).enabled, "$name: $p")
            set(b, false)
            b.seen()
        }

        b.tap(TRASH)
        b.answer(ActionResult.NotDone("k9-not"))
        val ids = b.ids()
        assertTrue(SAID in ids && ids.indexOf(SAID) < ids.indexOf(GONE_LINE), "what was said, then the offers: $ids")

        b.offers("x", null)
        assertEquals(offerIds("x", null), offerRows(b.ids()))
        b.offers(null, "y")
        assertEquals(offerIds(null, "y"), offerRows(b.ids()))
        b.offers(null, null)
        assertTrue(b.ids().none { it.startsWith("vault.health.offer.") }, "no offer: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a press asking twice, a press asking while another action of the page waits, Move to trash's answer said elsewhere than Stop snoozing's, the mark kept after an answer. */
    @Test
    fun keepTrashAndLaterAskOnceByThePagesOneRoad() {
        val b = Bed()
        b.open()
        b.tab("checked")
        b.offers("x", "y")
        b.tap(KEEP)
        assertEquals(listOf("offer:keep"), b.api.asked)
        assertFalse(b.actions.healthBreachesRuns, "Keep it waits for nothing")
        b.tap(LATER)
        assertEquals(listOf("offer:keep", "offer:bad:false"), b.api.asked, "each once")
        assertFalse(b.actions.healthBreachesRuns, "Later waits for nothing")

        b.tap(TRASH)
        assertEquals(listOf("offer:keep", "offer:bad:false", "offer:trash"), b.api.asked)
        assertTrue(b.actions.healthBreachesRuns, "Move to trash waits")
        assertFalse(b.press(TRASH).enabled, "while it waits")
        val kept = PRESSES.map { b.press(it) }
        pressAll(b, kept, "x", "y")
        b.press("${CHECKED}y.unsnooze").tap.press(emptyMap())
        b.actions.unsnoozeLogin("y") {}
        b.seen()
        assertEquals(listOf("offer:keep", "offer:bad:false", "offer:trash"), b.api.asked, "while one waits: nothing asked")
        assertNull(b.m.itemOnShow.value, "while one waits: nothing opened")

        b.answer(ActionResult.Ok)
        assertFalse(b.actions.healthBreachesRuns, "an answer lets the mark go")
        b.tap(TRASH)
        assertEquals(2, b.api.asked.count { it == "offer:trash" }, "after an answer: asked again")
        b.answer(ActionResult.NotDone("k9-not"))
        val trashSaid = assertNotNull(b.said(), "the answer said")

        val c = Bed()
        c.open()
        c.tab("checked")
        c.tap("${CHECKED}y.unsnooze")
        c.answer(ActionResult.NotDone("k9-not"))
        assertEquals(c.said(), trashSaid, "said as Stop snoozing's answer is")

        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a fault" to { x ->
                x.api.waiting.last().completeExceptionally(IllegalStateException("k9-fault"))
                x.seen()
            },
            "a lock" to { x ->
                x.actions.lock()
                x.seen()
                x.unlock()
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
            x.offers("x", "y")
            x.tap(TRASH)
            road(x)
            assertFalse(x.actions.healthBreachesRuns, "$name: the mark let go")
            if (BACK !in x.ids()) x.open()
            x.offers("x", "y")
            x.tap(KEEP)
            x.tap(LATER)
            x.actions.trashGoneLogin("x") {}
            x.seen()
            assertEquals(listOf("offer:trash", "offer:keep", "offer:bad:false", "offer:trash"), x.api.asked, "$name: each asks again")
        }
    }

    /** Attack: the page opened before the answer, health left standing under the item, the item opened without the answer. */
    @Test
    fun openTheItemAnswersThenLeavesHealthAndOpensTheLogin() {
        val b = Bed()
        b.open()
        val id = b.held()
        b.offers(null, id)
        b.api.atClose = { b.m.itemOnShow.value?.itemId ?: "none" }
        b.tap(OPEN)
        assertEquals(listOf("offer:bad:true", "close:none"), b.api.asked, "the answer, then health let go, then the page")
        assertEquals(id, b.m.itemOnShow.value?.itemId, "the login's page")
        assertFalse(b.m.healthOnShow(), "health left")
        assertFalse(BACK in b.ids(), "${b.ids()}")
        assertFalse(b.actions.healthBreachesRuns)
        b.crashes.none()
    }

    /** Attack: a press kept from an offer for another login, or from an offer that went, asking anything. */
    @Test
    fun aPressKeptFromAnotherOfferAsksNothing() {
        val b = Bed()
        b.open()
        val id = b.held()
        b.offers("x", id)
        val kept = PRESSES.map { b.press(it) }
        b.offers("y", "k9-other")
        pressAll(b, kept, "x", id)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "an offer for another login: nothing asked")
        assertNull(b.m.itemOnShow.value, "nothing opened")
        assertTrue(BACK in b.ids(), "health stands")

        b.offers(null, null)
        pressAll(b, kept, "x", id)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "no offer: nothing asked")
        assertNull(b.m.itemOnShow.value, "nothing opened")

        b.offers("y", "k9-other")
        b.tap(KEEP)
        assertEquals(listOf("offer:keep"), b.api.asked, "the offer standing now")
        b.crashes.none()
    }

    /** Attack: a kept press asking after the page went, the mark kept, a late answer said or opening a page. */
    @Test
    fun afterThePageWentNoPressAsksAndALateAnswerSaysNothing() {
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
            val id = x.held()
            x.offers("x", id)
            val kept = PRESSES.map { x.press(it) }
            x.tap(TRASH)
            road(x)
            assertFalse(x.actions.healthBreachesRuns, "$name: the mark let go")
            pressAll(x, kept, "x", id)
            assertEquals(listOf("offer:trash"), x.api.asked, "$name: nothing more asked")
            assertNull(x.m.itemOnShow.value, "$name: nothing opened")
            if (name == "the model's close") {
                x.api.waiting.single().complete(ActionResult.Failed("k9-late"))
                assertNull(x.actions.healthBreachesSaid, "$name: nothing said")
                continue
            }
            if (name == "a lock") x.unlock()
            x.open()
            x.api.waiting.single().complete(ActionResult.Failed("k9-late"))
            x.seen()
            assertNull(x.actions.healthBreachesSaid, "$name: nothing said")
            assertFalse(SAID in x.ids(), "$name: ${x.ids()}")
            assertNull(x.m.itemOnShow.value, "$name: nothing opened")
            x.crashes.none()
        }
    }

    /** Attack: an empty page standing where the login left the vault, a line said that is not true. */
    @Test
    fun openTheItemOfALoginThatLeftTheVaultLeavesNoEmptyPage() {
        val b = Bed()
        b.open()
        b.offers(null, "k9-left")
        b.tap(OPEN)
        assertEquals(listOf("offer:bad:true"), b.api.asked, "the answer, as Android gives it")
        assertNull(b.m.itemOnShow.value, "no page of a login that is not there")
        assertFalse(b.m.healthOnShow(), "health left")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the vault's list stands: ${b.ids()}")
        assertNull(b.actions.healthBreachesSaid, "nothing said")
        assertFalse(SAID in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** A call of one kind for a login offered only by the other kind, or for another login, asks nothing. */
    @Test
    fun aCallOfTheOtherKindOrForAnotherLoginAsksNothing() {
        val b = Bed()
        b.open()
        b.offers("x", null)
        b.actions.declineBadOffer("x") {}
        b.actions.openBadOffer("x")
        b.seen()
        assertEquals(emptyList(), b.api.asked, "bad calls for a login offered as gone")
        assertNull(b.m.itemOnShow.value, "nothing opened")
        assertTrue(b.m.healthOnShow(), "health stands")
        b.offers(null, "x")
        b.actions.keepGoneLogin("x") {}
        b.actions.trashGoneLogin("x") {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "gone calls for a login offered as bad")
        b.offers("x", null)
        b.actions.keepGoneLogin("z") {}
        b.actions.trashGoneLogin("z") {}
        b.seen()
        assertEquals(emptyList(), b.api.asked, "gone calls for another login")
        b.actions.trashGoneLogin("x") {}
        b.seen()
        assertEquals(listOf("offer:trash"), b.api.asked, "the login offered")
        b.crashes.none()
    }

    /** Attack: a new call with no fault row, an id twice or outside the vault's, a name that turns the reading of its line. */
    @Test
    fun everyNewCallHasItsFaultRowAndTheOffersRowsAreSafe() {
        val names = faultRows.map { it.name }
        val calls = listOf("keepGoneLogin", "trashGoneLogin", "declineBadOffer", "openBadOffer")
        for (call in calls) assertEquals(1, names.count { it == "actions.$call" }, call)

        val hostile = "k9-" + Char(0x202E).toString() + "evil"
        val b = Bed()
        b.open()
        b.api.view = standard().copy(
            run = on("x"),
            offerDelete = HealthOfferView("x", hostile),
            offerBad = HealthOfferView("x", hostile),
        )
        b.seen()
        // The page draws one part at a time under its tabs: the sweep runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val drawn = b.ids()
            assertEquals(drawn.distinct(), drawn, "$part: $drawn")
            for (id in drawn) assertTrue(id.startsWith("vault."), "$part: $id")
        }
        val ids = b.ids()
        assertEquals(offerIds("x", "x"), offerRows(ids))
        assertTrue(ids.any { it.startsWith(RUN) }, "$ids")
        assertTrue(hostile != ItemText.label(hostile), "the bed: the label changes the name")
        assertEquals(listOf(ItemText.label(hostile)), ph(b.line(GONE_LINE).text, "gone").args.toList())
        assertEquals(listOf(ItemText.label(hostile)), ph(b.line(BAD_LINE).text, "bad").args.toList())
        b.crashes.none()
    }
}
