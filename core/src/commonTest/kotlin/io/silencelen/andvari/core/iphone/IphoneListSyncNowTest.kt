package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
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

class IphoneListSyncNowTest {
    /** The fake, handing its open content with a sync this bed answers, and a state and a snapshot this bed can set. */
    private class Syncing(val fake: FakeAppApi) : AppApi by fake {
        /** The sync outcome the state says; a change is handed at once to every listener, as the engine hands a new state. */
        var sync: VaultSyncState? = VaultSyncState.SYNCED
            set(value) {
                field = value
                handed?.hand()
            }
        var error: String? = null
        var queued: Int? = null
        var syncing = false
        var stateBusy = false
        var snapshotBusy = false

        /** What a sync answers, where no gate is set. */
        var answer: ActionResult = ActionResult.Ok

        /** While true, a sync throws inside the engine, after its gate where one is set. */
        var throwing = false
        var gate: CompletableDeferred<ActionResult>? = null
        var refreshes = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.with(sync, error, queued, syncing, stateBusy)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            /** Every state handed is the one [state] says, with what this bed set. */
            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(sync, error, queued, syncing, stateBusy)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            /** Hands every listener the state as it stands now. */
            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override suspend fun refresh(): ActionResult {
                refreshes++
                val g = gate
                val r = if (g != null) g.await() else answer
                if (throwing) throw IllegalStateException("k9-boom")
                return r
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
    }

    private class Bed {
        val crashes = Crashes()
        val api = Syncing(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        /** Every line the model said in place, in the order it was said. */
        val saidLines = ArrayList<Any>()

        init {
            crashes.scope.launch { m.said.collect { if (it != null) saidLines += it } }
            crashes.scope.launch { m.wentWrong.collect { if (it != null) saidLines += it } }
            seen()
            assertTrue(SYNC !in ids() && ERROR !in ids(), "the bed: no line of the state about a sync: ${ids()}")
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        /** The list on show offers its pull to sync. */
        fun offersPull(): Boolean = screens.rows.refresh != null

        /** A pull of the list on show would start a sync now: its tap is offered enabled, as the press was. */
        fun pullStarts(): Boolean = assertNotNull(screens.rows.refresh, "the list offers a pull: ${ids()}").tap.live

        /** The person pulls the list on show down, as they pressed Sync now. */
        fun pull() {
            assertNotNull(screens.rows.refresh, "the list offers a pull: ${ids()}").pull {}
            seen()
        }

        fun saidText(): String? =
            all().singleOrNull { it.id == SAID }?.let { (it as IphoneRow.Line).text.let { t -> (t as? IphoneText.Plain)?.text ?: t.toString() } }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            actions.lock()
            seen()
        }
    }

    private companion object {
        const val SYNC_NOW = "vault.syncNow"
        const val SAID = "vault.syncNow.said"
        const val TRASH = "vault.trash"
        const val SYNC = "vault.sync"
        const val ERROR = "vault.error"

        fun ContentState.with(s: VaultSyncState?, e: String?, q: Int?, isSyncing: Boolean, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = s ?: sync,
            queued = q ?: queued, serverStopped = serverStopped, syncing = syncing || isSyncing, busy = busy || isBusy, error = e ?: error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Attack: the press missing, drawn twice, out of place, under another list's id, or drawn without a content. */
    @Test
    fun thePressStandsOnceInTheBarAndNotWithoutAContent() {
        val b = Bed()
        val ids = b.ids()
        assertTrue(b.offersPull(), "the list offers its pull: $ids")
        assertEquals(1, ids.count { it == SYNC_NOW }, "the press stands in the bar, once: $ids")
        assertEquals(IphonePressPlace.BAR_TRAILING, assertIs<IphoneRow.Press>(b.all().single { it.id == SYNC_NOW }).place, "in the bar")
        assertTrue(SYNC_NOW.startsWith("vault."), SYNC_NOW)
        assertFalse(TRASH in ids, "the Trash's press stands in Settings, not on the list: $ids")
        assertTrue(b.pullStarts(), "enabled")

        b.lock()
        assertNull(b.m.content.value, "the bed: no content")
        assertTrue(!b.offersPull(), "not offered without a content: ${b.ids()}")
        val answers = ArrayList<ActionResult?>()
        b.actions.syncNow { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers, "nothing launched without a content")
        assertEquals(0, b.api.refreshes, "nothing asked without a content")
        b.crashes.none()
    }

    /** Attack: a second sync asked while one runs, the press drawn enabled in flight, or left disabled after the answer. */
    @Test
    fun aPressAsksOnceAndASecondPressInFlightAsksNothing() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.pull()
        assertEquals(1, b.api.refreshes, "asked once")
        assertFalse(b.pullStarts(), "disabled in flight")
        b.pull()
        val answers = ArrayList<ActionResult?>()
        b.actions.syncNow { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers, "a second press launches nothing")
        assertEquals(1, b.api.refreshes, "a second press asks nothing")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        b.seen()
        assertTrue(b.pullStarts(), "enabled after the answer")
        b.pull()
        assertEquals(2, b.api.refreshes, "a later press asks again")
        b.crashes.none()
    }

    /** Attack: a sync asked while the engine is busy. */
    @Test
    fun whileBusyThePressIsDisabledAndAsksNothing() {
        for (snapshot in listOf(true, false)) {
            val b = Bed()
            b.api.snapshotBusy = snapshot
            b.api.stateBusy = !snapshot
            b.seen()
            assertFalse(b.pullStarts(), "snapshot=$snapshot: disabled")
            b.pull()
            b.actions.syncNow {}
            assertEquals(0, b.api.refreshes, "snapshot=$snapshot: nothing asked")
            b.api.snapshotBusy = false
            b.api.stateBusy = false
            b.seen()
            assertTrue(b.pullStarts(), "snapshot=$snapshot: enabled again")
            b.crashes.none()
        }
    }

    /** Attack: a done sync drawing a line, a failure the state leaves out going unsaid, or its line outliving the next press. */
    @Test
    fun aFailureTheStateLeavesOutIsDrawnAbovePressUntilTheNextPress() {
        val b = Bed()
        b.pull()
        assertEquals(1, b.api.refreshes, "the bed: asked")
        assertNull(b.saidText(), "done draws nothing: ${b.ids()}")
        assertEquals(emptyList(), b.saidLines, "done says nothing")

        b.api.answer = ActionResult.Failed("k9-sync-failed")
        b.pull()
        assertEquals("k9-sync-failed", b.saidText(), "drawn: ${b.ids()}")
        val ids = b.ids()
        assertEquals(1, ids.count { it == SAID }, "once: $ids")
        assertEquals(ids.indexOf("vault.search") - 1, ids.indexOf(SAID), "at the top of the list, directly before the search: $ids")
        assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(b.all().single { it.id == SAID }).look, "in the error look")
        assertEquals(emptyList(), b.saidLines, "nothing said by the model")

        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.pull()
        assertNull(b.saidText(), "gone at the next press, before the answer: ${b.ids()}")
        b.api.gate = null
        g.complete(ActionResult.NotDone("k9-not-done"))
        b.seen()
        assertEquals("k9-not-done", b.saidText(), "a not-done with a message")
        b.api.answer = ActionResult.NotDone(null)
        b.pull()
        assertNull(b.saidText(), "a not-done with no message: ${b.ids()}")
        assertEquals(emptyList(), b.saidLines, "nothing said by the model")
        b.crashes.none()
    }

    /** Attack: a failure hidden behind a sync line that words no failure (changes waiting, not synced yet). */
    @Test
    fun aFailureIsDrawnWhileChangesWaitAndWhileTheVaultIsNotYetSynced() {
        val roads: List<Pair<String, (Syncing) -> Unit>> = listOf(
            "changes waiting" to { api -> api.queued = 2 },
            "not synced yet" to { api -> api.sync = VaultSyncState.NOT_YET },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            road(b.api)
            b.api.answer = ActionResult.Failed("k9-sync-failed")
            b.pull()
            assertTrue(SYNC in b.ids(), "$name: the bed: the state's sync line: ${b.ids()}")
            assertEquals("k9-sync-failed", b.saidText(), "$name: drawn: ${b.ids()}")
            assertEquals(emptyList(), b.saidLines, "$name: nothing said by the model")
            b.crashes.none()
        }
    }

    /** Attack: a failure hidden behind the state's failure line or its error row. */
    @Test
    fun aFailureIsDrawnBesideTheStatesFailureLineAndErrorRow() {
        val b = Bed()
        b.api.sync = VaultSyncState.OFFLINE
        b.api.answer = ActionResult.Failed("k9-sync-failed")
        b.pull()
        assertTrue(SYNC in b.ids(), "the bed: the state's sync line: ${b.ids()}")
        assertEquals("k9-sync-failed", b.saidText(), "drawn beside the sync line: ${b.ids()}")
        b.api.error = "k9-state-error"
        b.seen()
        assertTrue(ERROR in b.ids(), "the bed: the state's error row: ${b.ids()}")
        assertEquals("k9-sync-failed", b.saidText(), "drawn beside the error row: ${b.ids()}")
        assertEquals(1, b.ids().count { it == SAID }, "once: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a held failure outliving a newer sync outcome, or coming back once that outcome changes again. */
    @Test
    fun aNewerSyncOutcomeEndsTheHoldForGood() {
        val b = Bed()
        b.api.sync = VaultSyncState.OFFLINE
        b.api.answer = ActionResult.Failed("k9-sync-failed")
        b.pull()
        assertEquals("k9-sync-failed", b.saidText(), "the bed: drawn")
        b.api.sync = VaultSyncState.SYNCED
        b.seen()
        assertNull(b.saidText(), "gone once the outcome changed: ${b.ids()}")
        assertNull(b.m.syncNowSaid, "nothing held")
        b.api.sync = VaultSyncState.OFFLINE
        b.seen()
        assertNull(b.saidText(), "not back when the outcome changes again: ${b.ids()}")
        assertEquals(emptyList(), b.saidLines, "nothing said by the model")
        b.crashes.none()
    }

    /** Attack: a press asking a sync beside the engine's own sync. */
    @Test
    fun whileTheEnginesOwnSyncRunsThePressIsDisabledAndAsksNothing() {
        val b = Bed()
        b.api.syncing = true
        b.seen()
        assertFalse(b.pullStarts(), "disabled")
        b.pull()
        val answers = ArrayList<ActionResult?>()
        b.actions.syncNow { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers, "nothing launched")
        assertEquals(0, b.api.refreshes, "nothing asked")
        b.api.syncing = false
        b.seen()
        assertTrue(b.pullStarts(), "enabled again")
        b.crashes.none()
    }

    /** Attack: a contained fault drawn as an empty line or said twice. */
    @Test
    fun aContainedFaultIsSaidOnceAndDrawsNoLine() {
        val c = Bed()
        c.api.throwing = true
        c.pull()
        assertEquals(1, c.api.refreshes, "the bed: asked")
        assertNull(c.saidText(), "no empty line: ${c.ids()}")
        assertEquals(1, c.saidLines.size, "said once: ${c.saidLines}")
        assertTrue(c.pullStarts(), "enabled after a fault")
        c.crashes.none()
    }

    /** Attack: an answer that arrives after a lock, with a new content or after the close, drawn, said, or holding the press. */
    @Test
    fun aLateAnswerSaysNothingAndLeavesTheNewContentsPressEnabled() {
        val roads: List<Pair<String, (Bed, CompletableDeferred<ActionResult>) -> Unit>> = listOf(
            "a lock" to { b, g -> b.lock(); g.complete(ActionResult.Failed("k9-late")); b.seen(); b.unlock() },
            "a new content" to { b, g ->
                b.lock()
                b.unlock()
                assertTrue(b.pullStarts(), "a new content: enabled while the old answer is out")
                g.complete(ActionResult.Failed("k9-late"))
                b.seen()
            },
            "the model's close" to { b, g -> b.m.close(); g.complete(ActionResult.Failed("k9-late")) },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            for (fault in listOf(false, true)) {
                val b = Bed()
                val g = CompletableDeferred<ActionResult>()
                b.api.gate = g
                b.api.throwing = fault
                b.pull()
                assertEquals(1, b.api.refreshes, "$name, fault=$fault: the bed")
                b.api.gate = null
                road(b, g)
                b.api.throwing = false
                assertNull(b.m.syncNowSaid, "$name, fault=$fault: nothing held")
                assertEquals(emptyList(), b.saidLines, "$name, fault=$fault: nothing said")
                if (name != "the model's close") {
                    assertNull(b.saidText(), "$name, fault=$fault: nothing drawn: ${b.ids()}")
                    assertTrue(b.pullStarts(), "$name, fault=$fault: enabled")
                }
                b.crashes.none()
            }
        }
    }

    /** Attack: a held line outliving the content it was said for. */
    @Test
    fun theHeldLineGoesAtALockAndAtTheClose() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-sync-failed")
        b.pull()
        assertEquals("k9-sync-failed", b.saidText(), "the bed: drawn")
        b.lock()
        b.unlock()
        assertNull(b.m.syncNowSaid, "a lock: nothing held")
        assertNull(b.saidText(), "a lock: nothing drawn: ${b.ids()}")

        b.pull()
        assertEquals("k9-sync-failed", b.saidText(), "the bed: drawn again")
        b.m.close()
        assertNull(b.m.syncNowSaid, "the close: nothing held")
        b.crashes.none()
    }

    /** A bed with a refused outcome, a failure of the press held and drawn, and a note listed; answers the note's id. */
    private fun heldWithANote(b: Bed): String {
        b.api.sync = VaultSyncState.REFUSED
        b.seen()
        b.api.answer = ActionResult.Failed("k9-first-reason")
        b.pull()
        assertEquals("k9-first-reason", b.saidText(), "the bed: drawn")
        val itemId = assertNotNull(b.api.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-note", "k9-body")
        b.seen()
        assertEquals("k9-first-reason", b.saidText(), "the bed: still drawn")
        return itemId
    }

    /** The outcome moves away and back while the list is not drawn. */
    private fun awayAndBack(b: Bed) {
        b.api.sync = VaultSyncState.SYNCED
        b.seen()
        b.api.sync = VaultSyncState.REFUSED
        b.seen()
    }

    /** Attack: an outcome that changes and changes back while an item's page stands, bringing the old line back. */
    @Test
    fun anOutcomeThatChangesAndChangesBackWhileAnItemPageStandsEndsTheHold() {
        val b = Bed()
        val itemId = heldWithANote(b)
        b.actions.openItem(itemId)
        b.seen()
        assertFalse(b.offersPull(), "the bed: the item's page stands: ${b.ids()}")
        awayAndBack(b)
        b.actions.closeItem()
        b.seen()
        assertTrue(b.offersPull(), "the bed: the list again: ${b.ids()}")
        assertNull(b.saidText(), "not drawn after a newer outcome: ${b.ids()}")
        assertNull(b.m.syncNowSaid, "nothing held")
        b.crashes.none()
    }

    /** Attack: the same while the Trash stands. */
    @Test
    fun anOutcomeThatChangesAndChangesBackWhileTheTrashStandsEndsTheHold() {
        val b = Bed()
        heldWithANote(b)
        b.actions.openTrash {}
        b.seen()
        assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash opens")
        assertFalse(b.offersPull(), "the bed: the Trash stands: ${b.ids()}")
        awayAndBack(b)
        b.actions.closeTrash()
        b.seen()
        assertTrue(b.offersPull(), "the bed: the list again: ${b.ids()}")
        assertNull(b.saidText(), "not drawn after a newer outcome: ${b.ids()}")
        assertNull(b.m.syncNowSaid, "nothing held")
        b.crashes.none()
    }

    /** Attack: leaving the list alone dropping the hold although the outcome never moved. */
    @Test
    fun anItemPageOpenedAndClosedWithNoNewOutcomeKeepsTheLine() {
        val b = Bed()
        val itemId = heldWithANote(b)
        b.actions.openItem(itemId)
        b.seen()
        assertFalse(b.offersPull(), "the bed: the item's page stands: ${b.ids()}")
        b.actions.closeItem()
        b.seen()
        assertEquals("k9-first-reason", b.saidText(), "still drawn: ${b.ids()}")
        b.crashes.none()
    }
}
