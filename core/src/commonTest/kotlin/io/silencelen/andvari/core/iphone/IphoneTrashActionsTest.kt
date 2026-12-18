package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneTrashActionsTest {
    /** The fake, handing its open content with a Trash this bed chooses, and recording every restore and delete forever. */
    private class Trashing(val fake: FakeAppApi) : AppApi by fake {
        var trash: List<TrashItemView>? = null
        var listed: List<TrashItemView> = emptyList()
        var stopped = false
        var stateBusy = false

        /** What a restore or a delete forever answers; a done one takes the entry off the Trash. */
        var answer: ActionResult = ActionResult.Ok

        /** While true, a restore or a delete forever throws inside the engine, after its gate where one is set. */
        var throwing = false
        var gate: CompletableDeferred<ActionResult>? = null
        val restores = ArrayList<String>()
        val purges = ArrayList<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.with(trash, stopped, stateBusy)

            override suspend fun openTrash(): ActionResult {
                trash = listed
                return ActionResult.Ok
            }

            override fun closeTrash() {
                trash = null
            }

            override suspend fun restoreFromTrash(itemId: String): ActionResult {
                restores += itemId
                return acted(itemId)
            }

            override suspend fun purgeFromTrash(itemId: String): ActionResult {
                purges += itemId
                return acted(itemId)
            }

            private suspend fun acted(itemId: String): ActionResult {
                val g = gate
                val r = if (g != null) g.await() else answer
                if (throwing) throw IllegalStateException("k9-boom")
                if (r == ActionResult.Ok) trash = trash?.filter { it.itemId != itemId }
                return r
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Trashing(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        /** Every line the model said in place, in the order it was said. */
        val saidLines = ArrayList<Any>()

        init {
            crashes.scope.launch { m.said.collect { if (it != null) saidLines += it } }
            crashes.scope.launch { m.wentWrong.collect { if (it != null) saidLines += it } }
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = rowsWithMenus(screens.rows)
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun saidText(): String? =
            all().singleOrNull { it.id == SAID }?.let { (it as IphoneRow.Line).text.let { t -> (t as? IphoneText.Plain)?.text ?: t.toString() } }

        fun opening(): Any = assertNotNull(m.trashOpeningOnShow(), "the bed: the Trash's opening")

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun openWith(items: List<TrashItemView>) {
            api.listed = items
            screens.actions.openTrash {}
            seen()
            assertNotNull(api.trash, "the bed: the Trash is open")
            assertTrue(BACK in ids(), "the bed: the page")
        }

        fun nothingAsked(what: String) {
            assertEquals(emptyList(), api.restores, "$what: no restore")
            assertEquals(emptyList(), api.purges, "$what: no delete forever")
        }
    }

    private companion object {
        const val TRASH = "vault.trash"
        const val SAID = "vault.trash.said"
        const val BACK = "vault.trash.back"

        fun ContentState.with(t: List<TrashItemView>?, stopped: Boolean, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped || stopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = t, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun entry(id: String, name: String?, canRestore: Boolean, canPurge: Boolean) = TrashItemView(
            itemId = id, name = name, type = if (name == null) null else "login", detail = null, vault = null, deletedAtMs = 1_000L,
            canRestore = canRestore, canPurge = canPurge, notReadYet = false,
        )

        /** Both actions; neither (view only); delete forever only; both again. */
        val FOUR = listOf(
            entry("x1", "k9-one", canRestore = true, canPurge = true),
            entry("x2", "k9-two", canRestore = false, canPurge = false),
            entry("x3", null, canRestore = false, canPurge = true),
            entry("x4", "k9-four", canRestore = true, canPurge = true),
        )

        fun restore(id: String) = "$TRASH.$id.restore"
        fun purge(id: String) = "$TRASH.$id.purge"
        fun purgeBack(id: String) = "$TRASH.$id.purge.back"
        fun purgeNow(id: String) = "$TRASH.$id.purge.confirm"

        fun actionIds(id: String) = listOf(restore(id), purge(id), purgeBack(id), purgeNow(id))
    }

    private fun assertNoTwice(ids: List<String>, what: String) = assertEquals(ids.distinct(), ids, "$what: $ids")

    /** Attack: an action offered where the view does not allow it, enabled where nothing may change, or two steps at once. */
    @Test
    fun theRowsOfferEachActionAsTheViewAllowsAndOneSecondStepAtATime() {
        val b = Bed()
        b.openWith(FOUR)
        var ids = b.ids()
        assertTrue(restore("x1") in ids && purge("x1") in ids, "x1: $ids")
        assertTrue(actionIds("x2").none { it in ids }, "x2: $ids")
        assertTrue(restore("x3") !in ids && purge("x3") in ids, "x3: $ids")
        assertTrue(listOf(purgeBack("x1"), purgeNow("x1"), purgeBack("x3"), purgeNow("x3")).none { it in ids }, "no second step: $ids")
        for (id in listOf(restore("x1"), purge("x1"), purge("x3"), restore("x4"))) assertTrue(b.press(id).enabled, "$id enabled")

        b.tap(purge("x1"))
        ids = b.ids()
        assertTrue(purgeBack("x1") in ids && purgeNow("x1") in ids && purge("x1") !in ids, "x1 in the second step: $ids")
        assertTrue(purge("x3") in ids && purgeNow("x3") !in ids && purge("x4") in ids, "the others: $ids")
        assertEquals(IphonePressStyle.QUIET, b.press(purgeBack("x1")).style, "a quiet back")
        assertEquals(IphonePressStyle.DANGER, b.press(purgeNow("x1")).style, "the second press, the alert's destructive yes")
        val step = b.all().filterIsInstance<IphoneRow.Ask>().single { it.id == "$TRASH.x1.purge.ask" }
        assertTrue(step.over && !step.sheet, "the second step is drawn over the page as the system's alert")
        assertEquals("k9-one", step.question.shown(), "titled with the item, as its entry is")
        assertEquals(listOf(purgeNow("x1"), purgeBack("x1")), listOf(step.yes.id, step.no.id))

        b.tap(purge("x3"))
        ids = b.ids()
        assertTrue(purgeBack("x3") in ids && purgeNow("x3") in ids, "the step moved: $ids")
        assertTrue(purge("x1") in ids && purgeNow("x1") !in ids && purgeBack("x1") !in ids, "x1 back to one press: $ids")
        assertEquals(1, ids.count { it.endsWith(".purge.confirm") }, "one entry in the step: $ids")
        b.nothingAsked("the rows")

        // Nothing is enabled where the vault cannot be changed, nor while busy.
        for (stopped in listOf(true, false)) {
            b.api.stopped = stopped
            b.api.stateBusy = !stopped
            b.seen()
            val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { p -> FOUR.any { p.id in actionIds(it.itemId) } }
            assertTrue(presses.size >= 4, "the bed: the presses stand: ${presses.map { it.id }}")
            for (p in presses) assertFalse(p.enabled, "${p.id} with stopped=$stopped")
        }
        b.crashes.none()
    }

    /** Attack: the first press of delete forever reaching the engine, the second asking twice or for another entry. */
    @Test
    fun deleteForeverAsksNothingAtTheFirstPressAndOnceAtTheSecond() {
        val b = Bed()
        b.openWith(FOUR)
        b.tap(purge("x4"))
        b.nothingAsked("the first press")
        b.tap(purgeNow("x4"))
        assertEquals(listOf("x4"), b.api.purges, "one delete forever, of that entry")
        assertEquals(emptyList(), b.api.restores, "no restore")
        assertNull(b.m.trashPurgeAsked, "the step is gone")
        assertNull(b.saidText(), "done says nothing: ${b.ids()}")
        assertTrue(b.ids().none { it.startsWith("$TRASH.x4.") }, "the entry is gone: ${b.ids()}")
        assertTrue(b.ids().none { it.endsWith(".purge.confirm") }, "no step: ${b.ids()}")
        assertEquals(emptyList(), b.saidLines, "nothing said")
        b.crashes.none()
    }

    /** Attack: a restore asking twice or for another entry, saying something when done, or its failure unsaid. */
    @Test
    fun restoreAsksOnceAndAFailureIsDrawnInTheTrashsSaidLine() {
        val b = Bed()
        b.openWith(FOUR)
        b.tap(restore("x1"))
        assertEquals(listOf("x1"), b.api.restores, "one restore, of that entry")
        assertEquals(emptyList(), b.api.purges, "no delete forever")
        assertNull(b.saidText(), "done says nothing")
        assertEquals(emptyList(), b.saidLines, "nothing said")

        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(restore("x4"))
        assertEquals(listOf("x1", "x4"), b.api.restores, "the second restore")
        assertEquals("k9-refused", b.saidText(), "drawn in the said line")
        assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(b.all().single { it.id == SAID }).look, "in the error look")

        b.api.answer = ActionResult.NotDone("k9-not-done")
        b.tap(purge("x4"))
        b.tap(purgeNow("x4"))
        assertEquals("k9-not-done", b.saidText(), "a delete forever not done")
        assertEquals(1, b.ids().count { it == SAID }, "one said line")
        assertEquals(emptyList(), b.saidLines, "nothing said by the model")
        b.crashes.none()
    }

    /** Attack: a press the model should refuse still reaching the engine. */
    @Test
    fun pressesTheModelRefusesAskNothingOfTheEngine() {
        // The second press for an entry whose first step was not asked.
        val b = Bed()
        b.openWith(FOUR)
        val o = b.opening()
        val answers = ArrayList<ActionResult?>()
        b.actions.purgeFromTrash("x1", o) { answers += it }
        b.tap(purge("x4"))
        b.actions.purgeFromTrash("x1", o) { answers += it }
        b.seen()
        assertEquals(listOf<ActionResult?>(null, null), answers, "refused, answered with nothing")
        b.nothingAsked("no first step for that entry")

        // A press kept from an earlier opening of the Trash: the calls carry that opening.
        b.back()
        b.openWith(FOUR)
        assertTrue(b.m.trashOpeningOnShow() !== o, "the bed: a new opening")
        b.actions.restoreFromTrash("x1", o) {}
        b.actions.askPurgeFromTrash("x1", o)
        b.seen()
        assertNull(b.m.trashPurgeAsked, "no step from an earlier opening")
        b.actions.purgeFromTrash("x1", o) {}
        b.nothingAsked("an earlier opening")

        // An entry no longer listed.
        val now = b.opening()
        b.actions.askPurgeFromTrash("x1", now)
        b.api.trash = FOUR.filter { it.itemId != "x1" }
        b.actions.restoreFromTrash("x1", now) {}
        b.actions.purgeFromTrash("x1", now) {}
        b.nothingAsked("no longer listed")
        assertNull(b.m.trashPurgeAsked, "the step of an entry no longer listed")
        b.api.trash = FOUR
        b.seen()

        // An entry whose view allows neither.
        b.actions.restoreFromTrash("x2", now) {}
        b.actions.askPurgeFromTrash("x2", now)
        assertNull(b.m.trashPurgeAsked, "no step for a view-only entry")
        b.actions.purgeFromTrash("x2", now) {}
        b.actions.restoreFromTrash("x3", now) {}
        b.nothingAsked("not allowed by the view")

        // Busy, the vault closed for change, or a try in flight.
        b.api.stateBusy = true
        b.actions.restoreFromTrash("x1", now) {}
        b.actions.askPurgeFromTrash("x1", now)
        b.api.stateBusy = false
        b.api.stopped = true
        b.actions.restoreFromTrash("x1", now) {}
        b.actions.askPurgeFromTrash("x4", now)
        b.api.stopped = false
        assertNull(b.m.trashPurgeAsked, "no step while busy or closed")
        b.nothingAsked("busy or closed")

        b.actions.askPurgeFromTrash("x4", now)
        b.api.stateBusy = true
        b.actions.purgeFromTrash("x4", now) {}
        b.api.stateBusy = false
        b.nothingAsked("the second press while busy")

        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.actions.restoreFromTrash("x1", now) {}
        assertEquals(listOf("x1"), b.api.restores, "the bed: a try in flight")
        b.actions.restoreFromTrash("x1", now) {}
        b.actions.purgeFromTrash("x4", now) {}
        assertEquals(listOf("x1"), b.api.restores, "no second restore in flight")
        assertEquals(emptyList(), b.api.purges, "no delete forever in flight")
        b.api.gate = null
        g.complete(ActionResult.Failed("k9-late"))
        b.seen()
        b.crashes.none()
    }

    /** Attack: the second step outliving the road that should end it, or standing again at a new opening. */
    @Test
    fun everyRoadLetsTheSecondStepGo() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "its back" to { b -> b.tap(purgeBack("x1")) },
            "the Trash left" to { b -> b.back() },
            "the engine's close" to { b -> b.api.trash = null; b.seen() },
            "a lock" to { b -> b.actions.lock(); b.seen(); b.unlock() },
            "an item opened" to { b -> b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId); b.seen() },
            "an editor opened" to { b -> b.actions.openAddingItem(IphoneItemNewRows.KINDS.first()); b.seen() },
            "the model's close" to { b -> b.m.close() },
            "no longer listed" to { b -> b.api.trash = FOUR.filter { it.itemId != "x1" }; b.seen() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            b.api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            b.seen()
            b.openWith(FOUR)
            b.tap(purge("x1"))
            assertEquals("x1", b.m.trashPurgeAsked, "$name: the bed")
            road(b)
            assertNull(b.m.trashPurgeAsked, "$name: let go")
            if (name == "no longer listed") {
                b.api.trash = FOUR
                b.seen()
                assertNull(b.m.trashPurgeAsked, "$name: listed again")
            }
            if (name != "the model's close") {
                b.m.itemOnShow.value?.let { b.actions.closeItem() }
                b.m.addingItem?.let { a -> b.actions.askLeaveAddingItem(a.number); b.actions.leaveAddingItem(a.number) }
                b.seen()
                if (b.api.trash == null) b.openWith(FOUR)
                assertTrue(b.ids().none { it.endsWith(".purge.confirm") }, "$name: no entry in the step: ${b.ids()}")
                assertTrue(purge("x1") in b.ids(), "$name: the first press again: ${b.ids()}")
            }
            b.nothingAsked(name)
            b.crashes.none()
        }
    }

    /** Attack: a contained fault drawn as an empty line or said twice; a late answer said on another opening. */
    @Test
    fun aContainedFaultIsSaidOnceAndALateAnswerSaysNothing() {
        for (purging in listOf(false, true)) {
            val b = Bed()
            b.openWith(FOUR)
            b.api.throwing = true
            if (purging) {
                b.tap(purge("x1"))
                b.tap(purgeNow("x1"))
            } else {
                b.tap(restore("x1"))
            }
            assertNull(b.saidText(), "purging=$purging: no empty line: ${b.ids()}")
            assertEquals(1, b.saidLines.size, "purging=$purging: said once: ${b.saidLines}")
            b.crashes.none()
        }

        val leaves: List<Pair<String, (Bed) -> Unit>> = listOf(
            // The page's way back is disabled while a try runs: the Trash is left through the model's own close.
            "the Trash left" to { b -> b.actions.closeTrash(); b.seen() },
            "a lock" to { b -> b.actions.lock(); b.seen(); b.unlock() },
            "another opening" to { b -> b.actions.closeTrash(); b.seen(); b.openWith(FOUR) },
        )
        for ((name, leave) in leaves) {
            for (fault in listOf(false, true)) {
                val b = Bed()
                b.openWith(FOUR)
                val g = CompletableDeferred<ActionResult>()
                b.api.gate = g
                b.api.throwing = fault
                b.tap(restore("x1"))
                leave(b)
                b.api.gate = null
                g.complete(ActionResult.Failed("k9-late"))
                b.seen()
                b.api.throwing = false
                if (b.api.trash == null) b.openWith(FOUR)
                assertNull(b.saidText(), "$name, fault=$fault: nothing drawn: ${b.ids()}")
                assertEquals(emptyList(), b.saidLines, "$name, fault=$fault: nothing said")
                b.crashes.none()
            }
        }
    }

    /** Attack: another entry's presses or a way back drawn as if they could be pressed while a try runs. */
    @Test
    fun whileATryRunsEveryOtherPressAndTheWayBackAreDisabled() {
        val b = Bed()
        b.openWith(listOf(FOUR[0], FOUR[3]))
        b.tap(purge("x4"))
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.tap(restore("x1"))
        assertEquals(listOf("x1"), b.api.restores, "the bed: a try in flight")
        val others = listOf(restore("x4"), purgeBack("x4"), purgeNow("x4"))
        for (id in others) assertFalse(b.press(id).enabled, "$id in flight")
        assertFalse(assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }).enabled, "the way back in flight")
        b.api.gate = null
        g.complete(ActionResult.Failed("k9-refused"))
        b.seen()
        for (id in others) assertTrue(b.press(id).enabled, "$id after the answer")
        assertTrue(assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }).enabled, "the way back after the answer")
        b.crashes.none()
    }

    /** Attack: two entries drawing one id twice, or an id outside the vault's. */
    @Test
    fun noIdStandsTwiceAndEveryIdIsTheVaults() {
        val b = Bed()
        b.openWith(listOf(FOUR[0], FOUR[3]))
        b.tap(purge("x1"))
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(restore("x4"))
        val ids = b.ids()
        assertNoTwice(ids, "the page")
        assertTrue(SAID in ids, "the bed: the said line")
        for (id in ids.filter { it.startsWith("$TRASH.x") }) assertTrue(id.startsWith("vault.trash."), id)
        assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
        assertTrue(listOf(purgeBack("x1"), purgeNow("x1"), purge("x4")).all { it in ids }, "$ids")
        b.crashes.none()
    }
}
