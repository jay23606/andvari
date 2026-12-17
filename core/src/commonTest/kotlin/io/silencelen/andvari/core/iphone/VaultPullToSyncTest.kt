package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The vault list's pull to sync, in place of its Sync now press: a pull starts the sync Sync now started, and the end of
 * that sync is said once to the callback Swift awaits.
 */
class VaultPullToSyncTest {
    /** The fake, handing its open content with a sync this bed answers, and a state and a snapshot this bed can set. */
    private class Syncing(val fake: FakeAppApi) : AppApi by fake {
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
            override val state: ContentState get() = inner.state.with(syncing, stateBusy)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(syncing, stateBusy)) }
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

        /** Hands the state as it stands now, as the engine hands a new one. */
        fun handState() {
            handed?.hand()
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
    }

    /** How often a pull's end was said. */
    private class Ends {
        var count = 0
        val done: () -> Unit = { count++ }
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
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        /** The pull the list on show offers, as Swift keeps it. */
        fun pull(): (() -> Unit) -> Unit = assertNotNull(VaultPullSeam.pull(screens.rows), "the list offers a pull: ${ids()}")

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

        fun seedNote(): String {
            val id = assertNotNull(api.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-note", "k9-body")
            seen()
            return id
        }
    }

    private companion object {
        const val SYNC_NOW = "vault.syncNow"
        const val SAID = "vault.syncNow.said"
        const val TRASH = "vault.trash"

        fun ContentState.with(isSyncing: Boolean, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing || isSyncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Attack: the Sync now press still drawn, the pull missing on the list, or offered on a page that is not the list. */
    @Test
    fun theListOffersAPullInPlaceOfTheSyncNowPressAndNoOtherPageDoes() {
        val b = Bed()
        b.pull()
        val syncNow = assertIs<IphoneRow.Press>(b.all().single { it.id == SYNC_NOW }, "Sync now stands at rest: ${b.ids()}")
        assertEquals(IphonePressPlace.BAR_TRAILING, syncNow.place, "Sync now stands in the bar, not among the rows")
        assertTrue(TRASH in b.ids(), "the bed: the list's other presses stand: ${b.ids()}")
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "an item's page" to { c -> c.actions.openItem(c.seedNote()) },
            "a new login" to { c ->
                c.actions.openAddingItem("login")
            },
            "Settings" to { c -> c.actions.openSettings() },
            "the Trash" to { c -> c.actions.openTrash {} },
            "the lock screen" to { c -> c.actions.lock() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val c = Bed()
            c.pull()
            road(c)
            c.seen()
            assertTrue(TRASH !in c.ids(), "$name: the bed: the list no longer stands: ${c.ids()}")
            assertNull(VaultPullSeam.pull(c.screens.rows), "$name: no pull")
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: a pull asking no sync or two, its end said before the sync ended, twice, or never. */
    @Test
    fun aPullStartsOneSyncAndItsEndIsSaidOnceWhenThatSyncEnds() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        val e = Ends()
        b.pull()(e.done)
        assertEquals(1, b.api.refreshes, "one sync asked")
        assertEquals(0, e.count, "not ended while the sync runs")
        b.seen()
        b.screens.rows
        assertEquals(0, e.count, "a read of the list ends nothing")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(1, e.count, "ended once the sync ended")
        b.seen()
        b.screens.rows
        assertEquals(1, e.count, "said once")
        assertNull(b.saidText(), "a done sync draws nothing: ${b.ids()}")
        assertEquals(emptyList(), b.saidLines, "a done sync says nothing")

        val f = Ends()
        b.pull()(f.done)
        assertEquals(2, b.api.refreshes, "a later pull asks again")
        assertEquals(1, f.count, "its sync ended at once: said once")
        b.crashes.none()
    }

    /** Attack: a failed sync leaving the pull waiting, or its failure drawn otherwise than the Sync now press drew it. */
    @Test
    fun aFailedSyncEndsThePullAndItsFailureIsDrawnAsBefore() {
        for (answer in listOf<ActionResult>(ActionResult.Failed("k9-sync-failed"), ActionResult.NotDone("k9-sync-failed"))) {
            val b = Bed()
            val g = CompletableDeferred<ActionResult>()
            b.api.gate = g
            val e = Ends()
            b.pull()(e.done)
            assertEquals(0, e.count, "$answer: not ended while the sync runs")
            b.api.gate = null
            g.complete(answer)
            assertEquals(1, e.count, "$answer: ended once the sync failed")
            b.seen()
            assertEquals("k9-sync-failed", b.saidText(), "$answer: the engine's message drawn: ${b.ids()}")
            val ids = b.ids()
            assertEquals(1, ids.count { it == SAID }, "$answer: once: $ids")
            assertEquals(ids.indexOf("vault.search") - 1, ids.indexOf(SAID), "$answer: at the top of the list, directly before the search: $ids")
            assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(b.all().single { it.id == SAID }).look, "$answer: in the error look")
            assertEquals(emptyList(), b.saidLines, "$answer: nothing said by the model")

            val f = Ends()
            val h = CompletableDeferred<ActionResult>()
            b.api.gate = h
            b.pull()(f.done)
            assertNull(b.saidText(), "$answer: gone at the next pull, before its answer: ${b.ids()}")
            b.api.gate = null
            h.complete(ActionResult.Ok)
            assertEquals(1, f.count, "$answer: the next pull ended")
            b.crashes.none()
        }
    }

    /** Attack: a contained fault of the sync leaving the pull waiting, said twice, or drawn as an empty line. */
    @Test
    fun aContainedFaultEndsThePullAndIsSaidOnce() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.api.throwing = true
        val e = Ends()
        b.pull()(e.done)
        assertEquals(0, e.count, "the bed: not ended while the sync runs")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(1, e.count, "ended at the fault")
        b.seen()
        assertNull(b.saidText(), "no empty line: ${b.ids()}")
        assertEquals(1, b.saidLines.size, "said once: ${b.saidLines}")
        b.api.throwing = false
        val f = Ends()
        b.pull()(f.done)
        assertEquals(2, b.api.refreshes, "a pull after a fault asks again")
        assertEquals(1, f.count, "and ends")
        b.crashes.none()
    }

    /** Attack: a lock, a new opening or the model's end leaving the pull waiting for an answer that may never come. */
    @Test
    fun aLockOrTheModelsEndDuringTheSyncEndsThePullAtOnce() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a lock" to { b -> b.lock() },
            "the model's close" to { b -> b.m.close() },
            "the watcher's close" to { b -> b.screens.close() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            val g = CompletableDeferred<ActionResult>()
            b.api.gate = g
            val e = Ends()
            b.pull()(e.done)
            assertEquals(0, e.count, "$name: the bed: not ended while the sync runs")
            road(b)
            assertEquals(1, e.count, "$name: ended at once, before the engine answers")
            b.api.gate = null
            g.complete(ActionResult.Failed("k9-late"))
            assertEquals(1, e.count, "$name: the late answer says nothing more")
            assertNull(b.m.syncNowSaid, "$name: nothing held")
            assertEquals(emptyList(), b.saidLines, "$name: nothing said")
            if (name == "a lock") {
                b.unlock()
                val f = Ends()
                b.pull()(f.done)
                assertEquals(2, b.api.refreshes, "$name: the new opening's pull asks")
                assertEquals(1, f.count, "$name: and ends")
            }
            b.crashes.none()
        }
    }

    /** Attack: a second sync started by a second pull, or a joined pull ended before the sync it joined, or never. */
    @Test
    fun aSecondPullWhileTheSyncRunsStartsNoneAndEndsWithIt() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        val first = Ends()
        val kept = b.pull()
        kept(first.done)
        b.seen()
        val second = Ends()
        b.pull()(second.done)
        val third = Ends()
        kept(third.done)
        val answers = ArrayList<ActionResult?>()
        b.actions.syncNow { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers, "the road itself starts no second sync")
        assertEquals(1, b.api.refreshes, "one sync asked in all")
        assertEquals(listOf(0, 0, 0), listOf(first.count, second.count, third.count), "none ended while the sync runs")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(listOf(1, 1, 1), listOf(first.count, second.count, third.count), "each ended once, with the sync")
        b.crashes.none()
    }

    /** Attack: a pull starting a sync beside the engine's own, or ending before that one ended, or never. */
    @Test
    fun aPullWhileTheEnginesOwnSyncRunsStartsNoneAndEndsWithIt() {
        val b = Bed()
        b.api.syncing = true
        b.api.handState()
        b.seen()
        val e = Ends()
        b.pull()(e.done)
        assertEquals(0, b.api.refreshes, "nothing asked beside the engine's own sync")
        assertEquals(0, e.count, "not ended while the engine's sync runs")
        b.api.handState()
        assertEquals(0, e.count, "a state that still says a sync runs ends nothing")
        b.api.syncing = false
        b.api.handState()
        assertEquals(1, e.count, "ended once the state says the sync ended")
        b.api.handState()
        assertEquals(1, e.count, "said once")
        b.crashes.none()
    }

    /** Attack: a pull asking a sync while Sync now could not, or leaving Swift waiting for a sync that never started. */
    @Test
    fun whileBusyAPullStartsNothingAndEndsAtOnceAsSyncNowDid() {
        for (snapshot in listOf(true, false)) {
            val b = Bed()
            b.api.snapshotBusy = snapshot
            b.api.stateBusy = !snapshot
            b.seen()
            val e = Ends()
            b.pull()(e.done)
            assertEquals(0, b.api.refreshes, "snapshot=$snapshot: nothing asked")
            assertEquals(1, e.count, "snapshot=$snapshot: ended at once")
            b.api.snapshotBusy = false
            b.api.stateBusy = false
            b.seen()
            val f = Ends()
            b.pull()(f.done)
            assertEquals(1, b.api.refreshes, "snapshot=$snapshot: free again: asked")
            assertEquals(1, f.count, "snapshot=$snapshot: and ended")
            b.crashes.none()
        }
    }

    /** Attack: a pull kept from the list acting after a lock, in the next opening, or on a page that is not the list. */
    @Test
    fun aPullKeptFromTheListStartsNothingOnceTheListIsGoneAndEndsAtOnce() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "locked" to { b -> b.lock() },
            "the next opening" to { b ->
                b.lock()
                b.unlock()
            },
            "an item's page" to { b -> b.actions.openItem(b.seedNote()) },
            "Settings" to { b -> b.actions.openSettings() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            val kept = b.pull()
            road(b)
            b.seen()
            b.screens.rows
            val e = Ends()
            kept(e.done)
            assertEquals(0, b.api.refreshes, "$name: nothing asked")
            assertEquals(1, e.count, "$name: ended at once")
            b.crashes.none()
        }
    }

    /** Attack: a fault of the callback Swift handed thrown into the model's scope or into Swift. */
    @Test
    fun aCallbackThatThrowsIsContainedAndSaidOnce() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.pull()({ throw IllegalStateException("k9-callback") })
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(1, b.api.refreshes, "the bed: asked")
        assertEquals(1, b.saidLines.size, "said once: ${b.saidLines}")
        b.pull()({ throw IllegalStateException("k9-callback-at-once") })
        assertEquals(2, b.api.refreshes, "the next pull asks")
        b.crashes.none()
    }
}
