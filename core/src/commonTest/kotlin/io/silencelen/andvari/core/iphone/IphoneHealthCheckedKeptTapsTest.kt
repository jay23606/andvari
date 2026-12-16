package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.StalenessView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Kept taps of the Last checked list, and Stop snoozing with two snoozed logins. */
class IphoneHealthCheckedKeptTapsTest {
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = v(emptyList())
        val asked = ArrayList<String>()
        val shows = ArrayList<Boolean>()
        val waiting = ArrayList<CompletableDeferred<ActionResult>>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false
            override val state: ContentState get() = inner.state.with(if (open) view else null)
            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0
            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null)) }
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
            override suspend fun unsnoozeLogin(itemId: String): ActionResult {
                asked += "unsnooze:$itemId"
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }
        }

        override val snapshot: AppSnapshot get() = fake.snapshot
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
        val api = Healthy(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun choice(): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == SHOW }, SHOW)
        fun open() {
            press("vault.health").tap.press(emptyMap())
            seen()
            assertTrue(all().any { it.id == "vault.health.back" }, "the bed: the page")
        }
        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }
        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == "vault.health.back" }).tap.press(emptyMap())
            seen()
        }
        fun lockAndUnlock() {
            actions.lock()
            seen()
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }
    }

    private companion object {
        const val CHECKED = "vault.health.checked."
        const val SHOW = "vault.health.checked.showSnoozed"
        fun v(staleness: List<StalenessView>, showSnoozed: Boolean = false) =
            HealthView(HealthTilesView(2, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), staleness, showSnoozed, false, null, false, null, null, null, null)
        fun st(id: String, snoozed: Boolean) = StalenessView(id, "k9-n-$id", "k9-u-$id", "k9-s-$id", false, "k9-d-$id", snoozed, false)
        fun two() = v(listOf(st("y", true), st("w", true)))
        fun ContentState.with(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    @Test
    fun theSecondSnoozedLoginAsksItsOwnId() {
        val b = Bed()
        b.api.view = two()
        b.seen()
        b.open()
        b.tab("checked")
        b.press("${CHECKED}w.unsnooze").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("unsnooze:w"), b.api.asked)
        b.crashes.none()
    }

    @Test
    fun aKeptStopSnoozingTapOfALoginNoLongerSnoozedOrGoneAsksNothing() {
        val b = Bed()
        b.api.view = two()
        b.seen()
        b.open()
        b.tab("checked")
        val kept = b.press("${CHECKED}y.unsnooze")
        b.api.view = v(listOf(st("y", false), st("w", true)))
        b.seen()
        kept.tap.press(emptyMap())
        b.seen()
        b.api.view = v(listOf(st("w", true)))
        b.seen()
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "not snoozed / gone")
        b.crashes.none()
    }

    @Test
    fun aKeptStopSnoozingTapPressedTwiceAsksOnce() {
        val b = Bed()
        b.api.view = two()
        b.seen()
        b.open()
        b.tab("checked")
        val kept = b.press("${CHECKED}y.unsnooze")
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.seen()
        kept.tap.press(emptyMap())
        b.press("${CHECKED}w.unsnooze").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("unsnooze:y"), b.api.asked, "twice / beside another")
        b.crashes.none()
    }

    @Test
    fun keptTapsAfterThePageWentAskNothing() {
        val b = Bed()
        b.open()
        b.tab("checked")
        val kept = b.choice()
        val keptUn = run {
            b.api.view = two()
            b.seen()
            b.press("${CHECKED}y.unsnooze")
        }
        b.back()
        kept.tap.press(emptyMap())
        keptUn.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.shows, "after the way back: choice")
        assertEquals(emptyList(), b.api.asked, "after the way back: unsnooze")
        b.open()
        b.tab("checked")
        val again = b.choice()
        val againUn = b.press("${CHECKED}y.unsnooze")
        b.lockAndUnlock()
        again.tap.press(emptyMap())
        againUn.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.shows, "across a lock, page gone: choice")
        assertEquals(emptyList(), b.api.asked, "across a lock, page gone: unsnooze")
        b.open()
        b.tab("checked")
        again.tap.press(emptyMap())
        again.tap.press(emptyMap())
        againUn.tap.press(emptyMap())
        b.seen()
        // A tap kept from before the lock asks nothing on the page opened again.
        assertEquals(listOf<Boolean>(), b.api.shows, "across a lock and a new opening: choice")
        assertEquals(emptyList(), b.api.asked, "across a lock and a new opening: unsnooze")
        b.crashes.none()
    }
}
