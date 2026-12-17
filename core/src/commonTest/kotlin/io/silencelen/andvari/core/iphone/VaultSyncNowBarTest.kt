package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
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

/**
 * Sync now as a press in the vault list's bar, first of its trailing items, beside the pull that starts the same sync;
 * the sync mark stands in its place while a sync runs.
 */
class VaultSyncNowBarTest {
    /** The fake, handing its open content with a sync this bed answers, and a state and a snapshot this bed can set. */
    private class Syncing(val fake: FakeAppApi) : AppApi by fake {
        var syncing = false
        var stateBusy = false
        var snapshotBusy = false
        var answer: ActionResult = ActionResult.Ok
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

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override suspend fun refresh(): ActionResult {
                refreshes++
                val g = gate
                return if (g != null) g.await() else answer
            }
        }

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
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        /** The presses of the bar's trailing edge, in the list's order (the order Swift draws them in). */
        fun trailing(): List<IphoneRow.Press> = list().rows.filterIsInstance<IphoneRow.Press>().filter { it.place == IphonePressPlace.BAR_TRAILING }

        fun syncNow(): IphoneRow.Press? = all().filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == SYNC_NOW }

        fun tapSyncNow() {
            assertNotNull(syncNow(), "the bed: Sync now stands: ${ids()}").tap.press(emptyMap())
            seen()
        }

        fun saidText(): String? = all().singleOrNull { it.id == SAID }?.let { (it as IphoneRow.Line).text.shown() }
    }

    private companion object {
        const val SYNC_NOW = "vault.syncNow"
        const val SAID = "vault.syncNow.said"
        const val SEARCH = "vault.search"
        const val SYMBOL = "arrow.triangle.2.circlepath"

        fun ContentState.with(isSyncing: Boolean, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing || isSyncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Attack: Sync now missing from the bar, among the rows, out of first place, with another symbol or other words. */
    @Test
    fun atRestSyncNowIsTheFirstOfTheBarsTrailingPresses() {
        val b = Bed()
        val press = assertNotNull(b.syncNow(), "Sync now stands: ${b.ids()}")
        assertEquals(IphonePressPlace.BAR_TRAILING, press.place, "in the bar, at its trailing edge")
        assertEquals(SYMBOL, press.symbol, "its symbol")
        assertEquals(IphonePlaceholder.SYNC_NOW, assertIs<IphoneText.Ph>(press.label).placeholder, "the existing Sync now words")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.SYNC_NOW).shown(), press.label.shown())
        assertTrue(press.enabled && !press.busy, "enabled at rest")
        assertEquals(SYNC_NOW, b.trailing().first().id, "first of the trailing presses: ${b.trailing().map { it.id }}")
        assertEquals(1, b.ids().count { it == SYNC_NOW }, "once: ${b.ids()}")
        assertFalse(VaultSyncMarkSeam.syncing(b.list()), "at rest: no mark")
        assertNotNull(b.list().refresh, "the pull stays")
        b.crashes.none()
    }

    /** Attack: a press that asks no sync, a second sync beside the pull's, or a press offered while its sync runs. */
    @Test
    fun aTapStartsTheSyncThePullStartsAndNeitherStartsASecond() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.tapSyncNow()
        assertEquals(1, b.api.refreshes, "one sync asked")
        val ends = IntArray(1)
        assertNotNull(b.list().refresh, "the pull stays while it runs").pull { ends[0]++ }
        assertEquals(1, b.api.refreshes, "the pull joins the press's sync")
        assertEquals(0, ends[0], "the pull waits for it")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        assertEquals(1, ends[0], "and ends with it")
        b.seen()
        b.tapSyncNow()
        assertEquals(2, b.api.refreshes, "a later tap asks again")
        b.crashes.none()
    }

    /** Attack: the press left in the bar while a sync runs, the bar shifting when the mark comes, or the press not coming back. */
    @Test
    fun whileASyncRunsTheMarkStandsInThePressPlace() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a tap" to { b -> b.tapSyncNow() },
            "a pull" to { b -> assertNotNull(b.list().refresh).pull {} },
            "the engine's own sync" to { b ->
                b.api.syncing = true
                b.api.handState()
            },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            val atRest = b.trailing().map { it.id }
            assertEquals(SYNC_NOW, atRest.firstOrNull(), "$name: the bed: Sync now first at rest: $atRest")
            val g = CompletableDeferred<ActionResult>()
            b.api.gate = g
            road(b)
            assertTrue(VaultSyncMarkSeam.syncing(b.list()), "$name: marked while the sync runs")
            assertNull(b.syncNow(), "$name: no Sync now press while the sync runs: ${b.ids()}")
            assertEquals(atRest.drop(1), b.trailing().map { it.id }, "$name: the other trailing presses keep their order, the mark first in Sync now's place")
            b.api.gate = null
            g.complete(ActionResult.Ok)
            b.api.syncing = false
            b.api.handState()
            b.seen()
            assertFalse(VaultSyncMarkSeam.syncing(b.list()), "$name: no mark once it ended")
            assertEquals(atRest, b.trailing().map { it.id }, "$name: Sync now back first")
            b.crashes.none()
        }
    }

    /** Attack: the press offered while something is busy, as the press before it never was. */
    @Test
    fun whileBusyThePressIsDrawnDisabledAndAsksNothing() {
        for (snapshot in listOf(true, false)) {
            val b = Bed()
            assertTrue(assertNotNull(b.syncNow(), "snapshot=$snapshot: the bed: Sync now stands").enabled, "snapshot=$snapshot: the bed: enabled")
            b.api.snapshotBusy = snapshot
            b.api.stateBusy = !snapshot
            b.seen()
            val press = assertNotNull(b.syncNow(), "snapshot=$snapshot: still drawn while busy: ${b.ids()}")
            assertFalse(press.enabled, "snapshot=$snapshot: disabled")
            press.tap.press(emptyMap())
            b.seen()
            assertEquals(0, b.api.refreshes, "snapshot=$snapshot: nothing asked")
            assertFalse(VaultSyncMarkSeam.syncing(b.list()), "snapshot=$snapshot: busy is no sync: no mark")
            b.crashes.none()
        }
    }

    /** Attack: a failed Sync now unsaid, said elsewhere than at the top of the list, or outliving the next press. */
    @Test
    fun aFailedSyncNowIsSaidAtTheTopOfTheList() {
        for (answer in listOf<ActionResult>(ActionResult.Failed("k9-sync-failed"), ActionResult.NotDone("k9-sync-failed"))) {
            val b = Bed()
            b.api.answer = answer
            b.tapSyncNow()
            assertEquals(1, b.api.refreshes, "$answer: the bed: asked")
            assertEquals("k9-sync-failed", b.saidText(), "$answer: said: ${b.ids()}")
            val ids = b.ids()
            assertEquals(1, ids.count { it == SAID }, "$answer: once: $ids")
            assertEquals(ids.indexOf(SEARCH) - 1, ids.indexOf(SAID), "$answer: at the top of the list, directly before the search: $ids")
            assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(b.all().single { it.id == SAID }).look, "$answer: in the error look")
            b.api.answer = ActionResult.Ok
            b.tapSyncNow()
            assertNull(b.saidText(), "$answer: gone at the next press: ${b.ids()}")
            b.crashes.none()
        }
    }

    /** Attack: Sync now drawn without an open vault. */
    @Test
    fun noSyncNowWithoutAnOpenVault() {
        val b = Bed()
        assertNotNull(b.syncNow(), "the bed: Sync now stands")
        b.actions.lock()
        b.seen()
        assertNull(b.syncNow(), "none on the lock screen: ${b.ids()}")
        assertFalse(VaultSyncMarkSeam.syncing(b.list()), "no mark there")
        b.crashes.none()
    }
}
