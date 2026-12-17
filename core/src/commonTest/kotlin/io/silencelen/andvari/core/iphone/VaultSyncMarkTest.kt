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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The vault list's sync mark: a flag while a sync runs, heard as its approved word. */
class VaultSyncMarkTest {
    /** The fake, handing its open content with a sync this bed answers, and a state this bed can set. */
    private class Syncing(val fake: FakeAppApi) : AppApi by fake {
        var syncing = false

        /** While true, a sync throws inside the engine, after its gate where one is set. */
        var throwing = false
        var gate: CompletableDeferred<ActionResult>? = null
        var refreshes = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.with(syncing)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(syncing)) }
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

            override suspend fun refresh(): ActionResult {
                refreshes++
                val g = gate
                val r = if (g != null) g.await() else ActionResult.Ok
                if (throwing) throw IllegalStateException("k9-boom")
                return r
            }
        }

        /** Hands the state as it stands now, as the engine hands a new one. */
        fun handState() {
            handed?.hand()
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

    private class Bed {
        val crashes = Crashes()
        val api = Syncing(fake(FakeScene.VAULTS))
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

        fun list(): IphoneRowList = screens.rows
        fun ids(): List<String> = ArrayList<String>().also { out -> IphoneForm.walk(list().rows) { out += it.id } }
        fun marked(): Boolean = VaultSyncMarkSeam.syncing(list())

        /** The person pulls the list down; answers how often the pull's end was said so far, as it goes on. */
        fun pull(): IntArray {
            val ends = IntArray(1)
            assertNotNull(list().refresh, "the bed: the list offers a pull: ${ids()}").pull { ends[0]++ }
            return ends
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        const val TRASH = "vault.trash"

        fun ContentState.with(isSyncing: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing || isSyncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Attack: the mark missing while a pull's sync runs, drawn at rest, or left after the sync ended well. */
    @Test
    fun theListIsMarkedWhileAPullsSyncRunsAndNotAtRestNorAfterItEnded() {
        val b = Bed()
        assertTrue(TRASH in b.ids(), "the bed: the list stands")
        assertFalse(b.marked(), "at rest: no mark")
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        val ends = b.pull()
        assertEquals(1, b.api.refreshes, "the bed: one sync asked")
        assertTrue(b.marked(), "marked while the sync runs")
        b.seen()
        assertTrue(b.marked(), "still marked at a later read while it runs")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(1, ends[0], "the bed: the pull ended")
        assertFalse(b.marked(), "no mark once the sync ended")
        b.seen()
        assertFalse(b.marked(), "none at a later read")
        b.crashes.none()
    }

    /** Attack: the mark left standing after a sync that failed, was not done, or met a contained fault. */
    @Test
    fun theMarkGoesWhenTheSyncFails() {
        val roads: List<Pair<String, (Bed, CompletableDeferred<ActionResult>) -> Unit>> = listOf(
            "failed" to { _, g -> g.complete(ActionResult.Failed("k9-sync-failed")) },
            "not done" to { _, g -> g.complete(ActionResult.NotDone("k9-not-done")) },
            "a contained fault" to { b, g ->
                b.api.throwing = true
                g.complete(ActionResult.Ok)
            },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            val g = CompletableDeferred<ActionResult>()
            b.api.gate = g
            val ends = b.pull()
            assertTrue(b.marked(), "$name: marked while the sync runs")
            b.api.gate = null
            road(b, g)
            assertEquals(1, ends[0], "$name: the bed: the pull ended")
            b.seen()
            assertFalse(b.marked(), "$name: no mark once the sync ended")
            b.api.throwing = false
            b.crashes.none()
        }
    }

    /** Attack: the engine's own sync left unmarked, or its mark outliving it. */
    @Test
    fun theListIsMarkedWhileTheEnginesOwnSyncRuns() {
        val b = Bed()
        b.api.syncing = true
        b.api.handState()
        assertTrue(b.marked(), "marked while the engine's own sync runs")
        b.api.syncing = false
        b.api.handState()
        assertFalse(b.marked(), "no mark once it ended")
        b.crashes.none()
    }

    /** Attack: a mark that stays through a lock, comes back in the next opening, or outlives the model. */
    @Test
    fun aLockOrTheModelsEndLeavesNoMark() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a lock" to { b -> b.lock() },
            "the model's close" to { b -> b.m.close() },
            "the watcher's close" to { b -> b.screens.close() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            for (engines in listOf(false, true)) {
                val b = Bed()
                val g = CompletableDeferred<ActionResult>()
                if (engines) {
                    b.api.syncing = true
                    b.api.handState()
                } else {
                    b.api.gate = g
                    b.pull()
                }
                assertTrue(b.marked(), "$name, engine's own=$engines: the bed: marked while the sync runs")
                road(b)
                assertFalse(b.marked(), "$name, engine's own=$engines: no mark after it")
                assertNull(VaultSyncMarkSeam.syncingSaid(b.list()), "$name, engine's own=$engines: nothing heard")
                b.api.gate = null
                g.complete(ActionResult.Ok)
                if (name == "a lock") {
                    b.api.syncing = false
                    b.unlock()
                    assertFalse(b.marked(), "$name, engine's own=$engines: none in the next opening at rest")
                }
                b.crashes.none()
            }
        }
    }

    /** Attack: the mark heard in other words than the approved ones, heard while no sync runs, or drawn on another page. */
    @Test
    fun theMarkIsHeardAsTheApprovedWordOnlyOnTheListWhileASyncRuns() {
        val b = Bed()
        b.api.syncing = true
        b.api.handState()
        assertTrue(b.marked(), "the bed: marked")
        val said = assertNotNull(VaultSyncMarkSeam.syncingSaid(b.list()), "heard while marked")
        assertEquals("Syncing", said.shown(), "the approved word, byte for byte")
        assertFalse(said.isPlaceholder, "worded, not a stand-in")
        val itemId = assertNotNull(b.api.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-note", "k9-body")
        b.seen()
        b.actions.openItem(itemId)
        b.seen()
        assertTrue(TRASH !in b.ids(), "the bed: the item's page stands: ${b.ids()}")
        assertFalse(b.marked(), "the item's page has no mark")
        assertNull(VaultSyncMarkSeam.syncingSaid(b.list()), "nothing heard there")
        b.actions.closeItem()
        b.seen()
        assertTrue(b.marked(), "the list again: marked")
        b.api.syncing = false
        b.api.handState()
        assertNull(VaultSyncMarkSeam.syncingSaid(b.list()), "nothing heard at rest")
        b.crashes.none()
    }
}
