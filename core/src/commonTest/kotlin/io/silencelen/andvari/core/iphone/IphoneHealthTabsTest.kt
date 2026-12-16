package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DuplicateClusterView
import io.silencelen.andvari.core.app.DuplicateMemberView
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Password health page's tabs: Passwords, Duplicates and Last checked as one segmented choice under the checks,
 * only the chosen part drawn under them; the part kept while the page stands and Passwords again wherever it goes.
 */
class IphoneHealthTabsTest {
    /**
     * The fake, handing its open content while the page is open with a health view of one login with a password and one
     * group of two copies, so that each tab's part has rows of its own.
     */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        val view: HealthView = HealthView(
            HealthTilesView(1, 0, 0, 0, null, 0, 0, 0),
            listOf(login("p1")),
            listOf(group("s1", listOf(member("d1"), member("d2")))),
            emptyList(), emptyList(), false, false, null, false, null, null, null, null,
        )
        var stateBusy = false
        var refreshes = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null, stateBusy)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null, stateBusy)) }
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

            override fun refreshHealth() {
                refreshes++
            }
        }

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        fun handNow() {
            handed?.hand()
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Healthy(fake(FakeScene.VAULTS))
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

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == id }, id)

        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(HEALTH)
            assertTrue(BACK in ids(), "the bed: the page: ${ids()}")
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun choose(tab: String) {
            pick(tab).tap.press(emptyMap())
            seen()
        }

        /** The tab drawn chosen; fails where none or more than one is. */
        fun chosen(): String {
            val marked = TABS.filter { pick(it).chosen }
            assertEquals(1, marked.size, "exactly one tab chosen: $marked")
            return marked.single()
        }

        /** The page's rows after its tabs. */
        fun part(): List<String> {
            val ids = ids()
            val at = ids.indexOf(TABS.last())
            assertTrue(at >= 0, "the tabs: $ids")
            return ids.subList(at + 1, ids.size)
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
        const val HEALTH = "vault.health"
        const val BACK = "vault.health.back"
        const val TITLE = "vault.health.title"
        const val CHECK = "vault.health.checkBreaches"
        const val REFRESH = "vault.health.refresh"
        const val TAB_GROUP = "vault.health.tabs"
        const val PASSWORDS = "vault.health.tabs.passwords"
        const val DUPLICATES = "vault.health.tabs.duplicates"
        const val CHECKED = "vault.health.tabs.checked"
        val TABS = listOf(PASSWORDS, DUPLICATES, CHECKED)
        val TILES = (0 until 7).map { "vault.health.tile.$it" }

        /**
         * Each part's rows on the bed's view, with no title of its own: Passwords' login and its line; Duplicates' group,
         * each copy with Keep this one, then Merge and Not duplicates; Last checked's line and switch (no login listed).
         */
        val PARTS = mapOf(
            PASSWORDS to listOf("vault.health.password.p1", "vault.health.password.p1.line"),
            DUPLICATES to listOf(
                "vault.health.duplicate.s1",
                "vault.health.duplicate.s1.member.d1", "vault.health.duplicate.s1.member.d1.keep",
                "vault.health.duplicate.s1.member.d2", "vault.health.duplicate.s1.member.d2.keep",
                "vault.health.duplicate.s1.merge", "vault.health.duplicate.s1.notDuplicates",
            ),
            CHECKED to listOf("vault.health.checked.line", "vault.health.checked.showSnoozed"),
        )
        val WORDS = mapOf(
            PASSWORDS to IphonePlaceholder.HEALTH_TAB_PASSWORDS,
            DUPLICATES to IphonePlaceholder.HEALTH_TAB_DUPLICATES,
            CHECKED to IphonePlaceholder.HEALTH_TAB_STALENESS,
        )

        fun login(id: String) = HealthPasswordView(id, "k9-name-$id", "k9-strength", false, 0, false, null)

        fun member(id: String) = DuplicateMemberView(id, "k9-name-$id", "k9-user-$id", "k9-vault-$id", "k9-keep-$id", null)

        fun group(signature: String, members: List<DuplicateMemberView>) =
            DuplicateClusterView(signature, "k9-sites-$signature", true, members, "k9-merge-$signature", null)

        fun ContentState.with(h: HealthView?, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Attack: the tabs missing, out of place or order, in other words or a choice of their own; a part drawn beside Passwords. */
    @Test
    fun thePageOpensOnPasswordsUnderItsThreeTabs() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertEquals(listOf(BACK, TITLE) + TILES + listOf(CHECK, REFRESH) + TABS + PARTS.getValue(PASSWORDS), ids.subList(at, ids.size))
        for (t in TABS) {
            val p = b.pick(t)
            assertEquals(TAB_GROUP, segmentsOf(p), "$t: a segment of the tabs")
            assertEquals(WORDS.getValue(t), assertIs<IphoneText.Ph>(p.label, t).placeholder, "$t: today's tab words")
            assertTrue(p.enabled, "$t: enabled")
            assertFalse(p.onOff, "$t: one of several")
        }
        assertEquals(PASSWORDS, b.chosen(), "Passwords first")
        b.crashes.none()
    }

    /** Attack: a tab that shows another part, two parts, or none; a tab that asks the engine anything; a mark that stays. */
    @Test
    fun eachTabShowsItsPartAlone() {
        val rows = PARTS.values.flatten()
        assertTrue(PARTS.values.none { it.isEmpty() } && rows.distinct() == rows, "the bed: each part has rows of its own, none shared: $PARTS")
        val b = Bed()
        b.open()
        for (t in listOf(DUPLICATES, CHECKED, PASSWORDS, CHECKED, DUPLICATES)) {
            b.choose(t)
            assertEquals(t, b.chosen(), "$t: chosen")
            assertEquals(PARTS.getValue(t), b.part(), "$t: its part alone")
        }
        assertEquals(0, b.api.refreshes, "a tab asks the engine nothing")
        b.crashes.none()
    }

    /** Attack: the part going back to Passwords at a drawing, a check again, or while something is busy. */
    @Test
    fun theTabIsKeptWhileThePageStands() {
        val b = Bed()
        b.open()
        b.choose(CHECKED)
        b.seen()
        b.api.handNow()
        b.seen()
        assertEquals(CHECKED, b.chosen(), "kept across drawings")
        b.tap(REFRESH)
        assertEquals(1, b.api.refreshes, "the bed: checked again")
        assertEquals(CHECKED, b.chosen(), "kept across a check again")
        b.api.stateBusy = true
        b.api.handNow()
        b.seen()
        assertEquals(CHECKED, b.chosen(), "kept while busy")
        assertTrue(TABS.all { b.pick(it).enabled }, "the tabs stay enabled while busy")
        b.choose(DUPLICATES)
        assertEquals(DUPLICATES, b.chosen(), "a tab chosen while busy")
        assertEquals(PARTS.getValue(DUPLICATES), b.part())
        b.crashes.none()
    }

    /** Attack: the last part shown again after the way back and a new opening, or after a lock. */
    @Test
    fun thePageOpensOnPasswordsAgainWhereverItWent() {
        val b = Bed()
        b.open()
        b.choose(CHECKED)
        b.back()
        assertFalse(BACK in b.ids(), "the bed: the page went")
        b.open()
        assertEquals(PASSWORDS, b.chosen(), "after the way back")
        assertEquals(PARTS.getValue(PASSWORDS), b.part())

        b.choose(DUPLICATES)
        b.lock()
        b.unlock()
        b.open()
        assertEquals(PASSWORDS, b.chosen(), "after a lock")
        assertEquals(PARTS.getValue(PASSWORDS), b.part())
        b.crashes.none()
    }

    /** Attack: a tab's tap kept from an earlier page choosing a part after the page went, so a new opening shows it. */
    @Test
    fun aTabKeptFromAPageThatWentChoosesNothing() {
        val b = Bed()
        b.open()
        val kept = b.pick(DUPLICATES).tap
        b.back()
        kept.press(emptyMap())
        b.seen()
        assertFalse(BACK in b.ids(), "the page stays gone")
        b.open()
        assertEquals(PASSWORDS, b.chosen(), "a kept tab chose nothing")
        b.crashes.none()
    }
}
