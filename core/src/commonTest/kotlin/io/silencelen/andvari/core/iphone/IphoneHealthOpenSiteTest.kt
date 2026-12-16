package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CheckRunView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.StalenessView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The check run's site of the login on show: the rule that decides whether it opens, the refusal line or the press that
 * hands Swift the address made at the tap, and nothing of the address anywhere else.
 */
class IphoneHealthOpenSiteTest {
    /** The fake, handing its open content with a health view this bed sets; the run's own calls are only noted. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake {
        var view: HealthView = view(null)
        var stateBusy = false
        val asked = ArrayList<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.withHealth(if (open) view else null, stateBusy)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.withHealth(if (open) view else null, stateBusy)) }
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

            override fun skipCheck() {
                asked += "skip"
            }

            override fun stopCheckRun() {
                asked += "stop"
            }

            override fun revealSecret(itemId: String, field: SecretField): String? {
                asked += "reveal:$itemId"
                return null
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
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun opening(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.opensAddress }

        fun open() {
            press(HEALTH).tap.press(emptyMap())
            seen()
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

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        const val HEALTH = "vault.health"
        const val BACK = "vault.health.back"
        const val RUN = "vault.health.run."
        const val REFUSED = "(refused)"
        const val NONE = "(none)"
        const val PLAIN_SITE = "https://example.org/login"
        const val BARE_SITE = "example.org"
        const val USER_SITE = "https://name@example.org"
        const val OTHER_SITE = "https://other.example/login"
        const val THIRD_SITE = "https://third.example"

        fun at(position: Int, itemId: String) = "$RUN$position.$itemId"

        fun view(run: CheckRunView?) = HealthView(
            HealthTilesView(2, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(),
            listOf(StalenessView("x", "k9-name-x", "k9-user-x", "k9-state-x", false, "", false, false)),
            false, false, null, false, null, null, null, run,
        )

        fun on(id: String, position: Int = 1, site: String?) = CheckRunView(id, "k9-run-$id", "k9-runuser-$id", site, true, position, 3)

        fun outcome(site: String): String = when (val o = IphoneSiteOpening.of(site)) {
            IphoneSiteOpen.Refused -> REFUSED
            IphoneSiteOpen.None -> NONE
            is IphoneSiteOpen.Address -> o.address
        }

        fun ContentState.withHealth(h: HealthView?, isBusy: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    /**
     * Attack: an address Android would not open opened here, or one Android opens made into another. Each outcome is
     * the one Android's check run gives: its `carriesUserInfo` first (the refusal, a backslash also ending the host),
     * then its `webAddress` (a backslash anywhere: nothing; otherwise the shared `ItemText.openableAddress`).
     */
    @Test
    fun theRuleGivesAndroidsOutcomeForEveryKindOfAddress() {
        val control = Char(7).toString()
        val format = Char(0x200B).toString()
        val turn = Char(0x202E).toString()
        val table = listOf(
            PLAIN_SITE to PLAIN_SITE,
            BARE_SITE to "https://example.org",
            "example.org/login?x=1" to "https://example.org/login?x=1",
            "http://example.org" to "http://example.org",
            "HTTPS://Example.org" to "HTTPS://Example.org",
            "  https://example.org  " to "https://example.org",
            "https://name:word@example.org" to REFUSED,
            USER_SITE to REFUSED,
            "HTTPS://name@example.org/login" to REFUSED,
            "name@example.org" to REFUSED,
            "https://example.org@evil.example/login" to REFUSED,
            "https://na me@example.org" to REFUSED,
            "javascript:name@example.org" to REFUSED,
            "https://good.example\\@evil.example" to NONE,
            "https://example.org\\login" to NONE,
            "example.org\\login" to NONE,
            "\\\\evil.example" to NONE,
            "http:/x//name@evil.example" to NONE,
            "javascript:alert(1)" to NONE,
            "javascript://example.org/%0aalert(1)" to NONE,
            "file:///etc/hosts" to NONE,
            "tel:+15550100" to NONE,
            "data:text/html,x" to NONE,
            "andvari://open" to NONE,
            "/login" to NONE,
            "//evil.example" to NONE,
            "https://exa mple.org" to NONE,
            "https://example.org/" + control + "x" to NONE,
            "https://example.org/" + format + "x" to NONE,
            "https://example.org" + turn + "gro.live" to NONE,
            "" to NONE,
            "   " to NONE,
            "http://" to NONE,
            "https://" to NONE,
        )
        assertTrue(table.size < 100, "the bed: a bounded table")
        for ((site, expected) in table) assertEquals(expected, outcome(site), "the site [$site]")
    }

    /** Attack: a press drawn for a refused or an unopenable site, a refusal drawn for an openable one, an address handed out that is not the rule's. */
    @Test
    fun eachOutcomeDrawsItsOwnRowAndThePressAnswersTheRulesAddress() {
        val b = Bed()
        b.open()
        val sites = listOf(PLAIN_SITE, BARE_SITE, USER_SITE, "javascript:alert(1)", "https://good.example\\@evil.example", "https://na me@example.org")
        assertTrue(sites.size < 50, "the bed: a bounded walk")
        sites.forEachIndexed { n, site ->
            b.runOn(on("x", position = n + 1, site = site))
            val a = at(n + 1, "x")
            val ids = b.ids()
            val next = ids[ids.indexOf("$a.site") + 1]
            when (val o = IphoneSiteOpening.of(site)) {
                is IphoneSiteOpen.Address -> {
                    assertEquals("$a.site.open", next, "[$site]: the press under the site")
                    val p = b.press("$a.site.open")
                    assertTrue(p.opensAddress, "[$site]: it opens an address")
                    assertFalse(p.givesClip || p.returnsFile || p.asksFile, "[$site]: no other road")
                    assertEquals(IphonePressStyle.QUIET, p.style, "[$site]: quiet")
                    assertEquals(IphonePlaceholder.HEALTH_OPEN_SITE, ph(p.label, site).placeholder)
                    assertTrue(p.enabled, "[$site]: enabled")
                    assertEquals(o.address, p.tap.address(), "[$site]: the rule's address")
                    assertFalse("$a.site.refused" in ids, "[$site]: no refusal")
                    b.api.stateBusy = true
                    b.seen()
                    assertTrue(b.press("$a.site.open").enabled, "[$site]: enabled while the page is busy, as Skip is")
                    b.api.stateBusy = false
                    b.seen()
                }
                IphoneSiteOpen.Refused -> {
                    assertEquals("$a.site.refused", next, "[$site]: the refusal under the site")
                    val said = ph(b.line("$a.site.refused").text, site)
                    assertEquals(IphonePlaceholder.OPEN_SITE_REFUSED, said.placeholder)
                    assertTrue(said.args.isEmpty(), "[$site]: the refusal holds nothing of the site")
                    for (part in listOf("passwords", "duplicates", "checked")) {
                        b.tab(part)
                        assertTrue(b.opening().isEmpty(), "[$site] $part: no press")
                    }
                }
                IphoneSiteOpen.None -> {
                    assertFalse("$a.site.refused" in ids || "$a.site.open" in ids, "[$site]: neither: $ids")
                    for (part in listOf("passwords", "duplicates", "checked")) {
                        b.tab(part)
                        assertTrue(b.opening().isEmpty(), "[$site] $part: no press")
                    }
                }
            }
        }
        b.crashes.none()
    }

    /** Attack: an address kept from an earlier drawing opening after the run moved on, ended, the vault locked, or another content came. */
    @Test
    fun theAddressIsMadeAtTheTapAndAKeptPressOfAnotherLoginAnswersNothing() {
        val b = Bed()
        b.open()
        b.runOn(on("x", position = 1, site = PLAIN_SITE))
        val a = at(1, "x")
        val kept = b.press("$a.site.open")
        assertEquals(PLAIN_SITE, kept.tap.address())
        b.runOn(on("x", position = 1, site = BARE_SITE))
        assertNull(kept.tap.address(), "the site changed since the press was drawn")
        b.runOn(on("x", position = 1, site = USER_SITE))
        assertNull(kept.tap.address(), "the site became one that is refused")
        assertNull(b.actions.healthSiteToOpen("x", 1), "refused: nothing from the model either")
        b.runOn(on("x", position = 1, site = PLAIN_SITE))
        val again = b.press("$a.site.open")
        b.runOn(on("y", position = 2, site = PLAIN_SITE))
        assertNull(again.tap.address(), "after Skip: the next login on show")
        assertNull(b.actions.healthSiteToOpen("x", 1), "the login before")
        assertNull(b.actions.healthSiteToOpen("y", 1), "the next login at another position")
        assertEquals(PLAIN_SITE, b.actions.healthSiteToOpen("y", 2), "the login on show")
        b.runOn(on("x", position = 3, site = PLAIN_SITE))
        assertNull(again.tap.address(), "the same login at another position")
        b.runOn(null)
        assertNull(again.tap.address(), "after Stop")
        assertNull(b.actions.healthSiteToOpen("x", 3), "after Stop: nothing from the model")
        b.crashes.none()

        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a lock" to { x ->
                x.actions.lock()
                x.seen()
            },
            "another content" to { x ->
                x.api.renew()
                x.seen()
            },
            "the way back" to { x ->
                assertIs<IphoneRow.Back>(x.all().single { it.id == BACK }).tap.press(emptyMap())
                x.seen()
            },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val x = Bed()
            x.open()
            x.runOn(on("x", position = 1, site = PLAIN_SITE))
            val press = x.press("$a.site.open")
            road(x)
            assertNull(press.tap.address(), "$name: the kept press")
            assertNull(x.actions.healthSiteToOpen("x", 1), "$name: the model")
            if (name == "a lock") x.unlock()
            x.runOn(on("y", position = 1, site = BARE_SITE))
            x.open()
            assertNull(press.tap.address(), "$name: the kept press, another login on show at its position")
            assertEquals("https://example.org", x.press("${at(1, "y")}.site.open").tap.address(), "$name: the press drawn now")
            assertTrue(x.api.asked.isEmpty(), "$name: nothing asked: ${x.api.asked}")
            x.crashes.none()
        }
    }

    /**
     * Attack: the login's site changed in the model and no new picture was read yet; a press kept from the drawing
     * opening the site as it is now, not the one it was drawn for.
     */
    @Test
    fun aKeptPressOpensOnlyTheAddressItWasDrawnFor() {
        val b = Bed()
        b.open()
        b.runOn(on("x", position = 1, site = PLAIN_SITE))
        val a = at(1, "x")
        val kept = b.press("$a.site.open")
        assertEquals(PLAIN_SITE, kept.tap.address(), "an unchanged site")
        b.runOn(on("x", position = 1, site = OTHER_SITE))
        assertEquals(OTHER_SITE, b.actions.healthSiteToOpen("x", 1), "the bed: the model holds the new site")
        assertNull(kept.tap.address(), "the kept press, before the next picture")
        val drawn = b.press("$a.site.open")
        assertEquals(OTHER_SITE, drawn.tap.address(), "the press of the new picture")
        assertNull(kept.tap.address(), "the kept press, after the new picture")
        b.runOn(on("x", position = 1, site = PLAIN_SITE))
        assertNull(drawn.tap.address(), "the press drawn for the other site")
        assertEquals(PLAIN_SITE, kept.tap.address(), "the press drawn for this very site")
        assertTrue(b.api.asked.isEmpty(), "nothing asked: ${b.api.asked}")
        b.crashes.none()
    }

    /** Attack: a press kept from one run of the same login, at the same position, opening that login's site in a new run. */
    @Test
    fun aKeptPressOfAnEarlierRunAnswersNothingForTheSameLoginWithAnotherSite() {
        val b = Bed()
        b.open()
        b.runOn(on("x", position = 1, site = PLAIN_SITE))
        val a = at(1, "x")
        val kept = b.press("$a.site.open")
        b.runOn(null)
        b.runOn(on("x", position = 1, site = THIRD_SITE))
        assertNull(kept.tap.address(), "a new run, no picture read since")
        b.runOn(null)
        assertFalse("$a.site.open" in b.ids(), "the bed: the stopped page has no press")
        b.runOn(on("x", position = 1, site = THIRD_SITE))
        val drawn = b.press("$a.site.open")
        assertNull(kept.tap.address(), "a new run, its picture read")
        assertEquals(THIRD_SITE, drawn.tap.address(), "the press of the new run")
        b.crashes.none()
    }

    /** Attack: a login with no site gaining a site line, a refusal or a press. */
    @Test
    fun aLoginWithNoSiteKeepsTheRowsItHad() {
        val b = Bed()
        b.open()
        b.runOn(on("x", site = null))
        val a = at(1, "x")
        val run = b.ids().filter { it.startsWith(RUN) }
        val expected = listOf("$a.position", "$a.name", "$a.copy") + listOf("ok", "bad", "gone", "blocked").map { "$a.answer.$it" } + listOf("$a.skip", "$a.stop")
        assertEquals(expected, run)
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            assertTrue(b.opening().isEmpty(), "$part: no press opens an address")
        }
        b.crashes.none()
    }

    /** Attack: a press that opens an address on any other page, on the page with no run, or for a login not on show. */
    @Test
    fun onlyTheRunsLoginOnShowHasAPressThatOpensAnAddress() {
        val rb = RowsBed()
        val lists = rb.pages() + listOf(FakeScene.FIRST_RUN, FakeScene.SIGN_IN, FakeScene.LOCKED, FakeScene.KIT_REVEAL, FakeScene.VAULTS).map { RowsBed(it).screens.rows }
        val presses = lists.flatMap { l -> rb.all(l).filterIsInstance<IphoneRow.Press>() }
        assertTrue(presses.isNotEmpty(), "the bed: there are presses to look at")
        for (p in presses) assertFalse(p.opensAddress, "${p.id}: opens no address")
        rb.crashes.none()

        val b = Bed()
        b.open()
        // The page draws one part at a time under its tabs: each sweep of its presses runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            assertTrue(b.opening().isEmpty(), "$part: the page with no run: ${b.ids()}")
        }
        b.runOn(on("x", position = 2, site = PLAIN_SITE))
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            assertEquals(listOf("${at(2, "x")}.site.open"), b.opening().map { it.id }, part)
        }
        b.crashes.none()
    }

    /** Attack: the address or a part of it in a row's id, in a row's words but the site's own safe line, in a said line, or in a printed press. */
    @Test
    fun noIdAndNoSaidLineHoldsTheAddress() {
        val parts = listOf("k9hostq", "k9pathq", "k9queryq", "k9userq")
        val sites = listOf("https://k9hostq.example/k9pathq?k9queryq=1", "https://k9userq@k9hostq.example/k9pathq")
        assertTrue(sites.size < 10, "the bed: a bounded walk")
        for (site in sites) {
            val b = Bed()
            b.open()
            b.runOn(on("x", site = site))
            val a = at(1, "x")
            b.opening().forEach { it.tap.address() }
            b.seen()
            assertEquals(ItemText.label(site), assertIs<IphoneText.Plain>(b.line("$a.site").text).text, "[$site]: the safe line, as before")
            // The page draws one part at a time under its tabs: the sweep runs under each of the three.
            for (onShow in listOf("passwords", "duplicates", "checked")) {
                b.tab(onShow)
                val rows = b.all()
                assertTrue(rows.size < 500, "[$site] $onShow: the bed: a bounded walk")
                for (row in rows) {
                    for (part in parts) assertFalse(row.id.contains(part), "[$site] $onShow: the id ${row.id}")
                    if (row.id == "$a.site") continue
                    val text = when (row) {
                        is IphoneRow.Line -> row.text
                        is IphoneRow.Press -> row.label
                        is IphoneRow.Title -> row.text
                        else -> null
                    }
                    val words = when (text) {
                        is IphoneText.Plain -> listOf(text.text)
                        is IphoneText.Ph -> text.args
                        else -> emptyList()
                    }
                    for (part in parts) assertFalse(words.any { it.contains(part) }, "[$site] $onShow: the words of ${row.id}")
                    if (row is IphoneRow.Press) for (part in parts) assertFalse(row.toString().contains(part), "[$site] $onShow: printed ${row.id}")
                }
            }
            assertNull(b.actions.healthBreachesSaid, "[$site]: nothing said")
            assertNull(b.m.wentWrong.value, "[$site]: no fault said")
            b.crashes.none()
        }
    }

    /** Attack: a press that opens an address running an action of the engine, reading a password, throwing, or giving a file or a clip. */
    @Test
    fun aPressThatOpensAnAddressRunsNothing() {
        val b = Bed()
        b.open()
        b.runOn(on("x", site = PLAIN_SITE))
        val a = at(1, "x")
        val p = b.press("$a.site.open")
        val pressed = runCatching { p.tap.press(emptyMap()) }
        assertTrue(pressed.isSuccess, "nothing thrown")
        b.seen()
        assertNull(p.tap.file(emptyMap()), "no file")
        assertNull(p.tap.clip(), "no clip")
        assertTrue(b.api.asked.isEmpty(), "nothing asked of the engine: ${b.api.asked}")
        val now = b.press("$a.site.open")
        assertTrue(now.enabled && !now.busy, "no run started")
        assertEquals(PLAIN_SITE, now.tap.address(), "the press still answers")
        assertTrue(b.api.asked.isEmpty(), "the answer asks nothing of the engine: ${b.api.asked}")
        assertNull(b.m.wentWrong.value, "no fault said")
        b.crashes.none()
    }
}
