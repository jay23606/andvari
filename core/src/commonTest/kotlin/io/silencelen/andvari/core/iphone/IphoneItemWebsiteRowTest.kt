package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ClientPolicyClamps
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Website row of an item's own page on the iPhone: one field row with its copy at the far right and, only where the
 * iPhone's rule for an opened address gives one, the press that opens it to the copy's left; the refusal line under a
 * refused site; the address made at the tap only, and never one the press was not drawn for.
 */
class IphoneItemWebsiteRowTest {
    /** The fake, handing a content whose details answer [sites] in place of the stored sites where they are set. */
    private class Sites(val fake: FakeAppApi) : AppApi by fake {
        var sites: List<String>? = null
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String): ItemDetail? {
                val d = inner.itemDetail(itemId) ?: return null
                val s = sites ?: return d
                return if (d.type == "login") d.copy(uris = s) else d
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
        val clock = HandClock()
        val api = Sites(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        var login = ""
        var other = ""

        init {
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "w5-word", SITES)))
            other = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "w5-other", listOf(PLAIN))))
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(rows(list).single { it.id == id }, id)
        fun field(id: String, list: IphoneRowList = screens.rows): IphoneRow.Field = assertIs(rows(list).single { it.id == id }, id)

        fun show(id: String): IphoneRowList {
            screens.actions.openItem(id)
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }
    }

    private fun row(n: Int) = "${IphoneItemRows.ADDRESS}.$n"
    private fun open(n: Int, item: String) = "${row(n)}.open.$item"
    private fun copy(n: Int, item: String) = "${row(n)}.copy.$item"
    private fun ph(t: IphoneText, what: String): IphoneText.Ph = assertIs(t, what)

    /** Attack: an open press on a refused or an unopenable site, a refusal on an openable one, the value cut or marked, a press out of order. */
    @Test
    fun eachSiteIsOneFieldWithItsCopyAndOpensOnlyAsTheRuleSays() {
        val b = Bed()
        val l = b.show(b.login)
        val ids = b.ids(l)
        assertEquals(ids.toSet().size, ids.size, "no id twice: $ids")
        SITES.forEachIndexed { n, site ->
            val f = b.field(row(n), l)
            assertEquals(IphonePlaceholder.ITEM_ADDRESS, ph(f.label, site).placeholder)
            assertEquals(site, assertIs<IphoneText.Plain>(f.value).text, "[$site]: the address whole, as saved")
            assertTrue(f.mono, "[$site]: fixed-width")
            assertFalse(f.masked, "[$site]: never hidden")
            assertNull(f.eyePress, "[$site]: no eye")
            assertNull(f.spoken, "[$site]: read as written")
            val clip = assertNotNull(f.clipPress, "[$site]: a copy")
            assertEquals(copy(n, b.login), clip.id)
            assertEquals(IphonePlaceholder.ITEM_COPY, ph(clip.label, site).placeholder)
            assertTrue(clip.givesClip && clip.enabled, "[$site]: a copy press")
            assertFalse(f.clipDone)
            val at = ids.indexOf(row(n))
            when (val o = IphoneSiteOpening.of(site)) {
                is IphoneSiteOpen.Address -> {
                    val p = assertNotNull(f.openPress, "[$site]: an open press")
                    assertEquals(open(n, b.login), p.id)
                    assertTrue(p.opensAddress, "[$site]: it opens an address")
                    assertFalse(p.givesClip || p.returnsFile || p.asksFile || p.printsPage, "[$site]: no other road")
                    assertEquals(IphonePressStyle.QUIET, p.style)
                    assertEquals(IphonePlaceholder.ITEM_OPEN_WEBSITE, ph(p.label, site).placeholder)
                    assertTrue(ph(p.label, site).args.isEmpty(), "[$site]: the words hold nothing of the site")
                    assertTrue(p.enabled, "[$site]: enabled")
                    assertNull(p.under)
                    assertEquals(listOf(row(n), open(n, b.login), copy(n, b.login)), ids.subList(at, at + 3), "[$site]: open, then copy")
                    assertFalse("${row(n)}.refused" in ids, "[$site]: no refusal")
                    assertEquals(o.address, p.tap.address(), "[$site]: the rule's address")
                }
                IphoneSiteOpen.Refused -> {
                    assertNull(f.openPress, "[$site]: no open press")
                    assertEquals(listOf(row(n), copy(n, b.login), "${row(n)}.refused"), ids.subList(at, at + 3), "[$site]: the refusal under the row")
                    val line = assertIs<IphoneRow.Line>(b.rows(l).single { it.id == "${row(n)}.refused" })
                    assertEquals(IphoneLineLook.QUIET, line.look)
                    val said = ph(line.text, site)
                    assertEquals(IphonePlaceholder.OPEN_SITE_REFUSED, said.placeholder)
                    assertTrue(said.args.isEmpty(), "[$site]: the refusal holds nothing of the site")
                }
                IphoneSiteOpen.None -> {
                    assertNull(f.openPress, "[$site]: no open press")
                    assertFalse("${row(n)}.refused" in ids, "[$site]: no line")
                    assertEquals(copy(n, b.login), ids[at + 1], "[$site]: the copy alone")
                }
            }
        }
        val opens = b.rows(l).filterIsInstance<IphoneRow.Press>().filter { it.opensAddress }.map { it.id }
        assertEquals(SITES.indices.filter { IphoneSiteOpening.of(SITES[it]) is IphoneSiteOpen.Address }.map { open(it, b.login) }, opens, "an open press for each address only")
        assertEquals(2, opens.size, "the bed: two sites open")
        b.crashes.none()
    }

    /** Attack: the copy gives what the list was built with, marks another row, or its line lands below the refusal. */
    @Test
    fun theCopyGivesTheSiteAsReadAtTheTapAndItsLineStandsDirectlyAfterTheRow() {
        val b = Bed()
        val l = b.show(b.login)
        val time = b.m.clipboardClearMs().coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L)
        val refused = SITES.indexOf(USER)
        val clip = assertNotNull(b.press(copy(refused, b.login), l).tap.clip(), "a clip")
        assertEquals(USER, clip.text, "the site as saved")
        assertEquals(time, clip.goneAfterMs)
        val after = b.screens.rows
        assertTrue(b.field(row(refused), after).clipDone, "done on the copied row")
        assertEquals(listOf(row(refused)), b.rows(after).filterIsInstance<IphoneRow.Field>().filter { it.clipDone }.map { it.id }, "on no other row")
        val ids = b.ids(after)
        val at = ids.indexOf(row(refused))
        assertEquals(listOf(row(refused), copy(refused, b.login), "${row(refused)}.copy.said", "${row(refused)}.refused"), ids.subList(at, at + 4), "the copy's line, then the refusal")

        val first = b.press(copy(0, b.login))
        b.api.sites = listOf(LATER) + SITES.drop(1)
        assertEquals(LATER, first.tap.clip()?.text, "the site the content answers at the tap")
        b.api.sites = emptyList()
        assertNull(first.tap.clip(), "a site that has gone gives no clip")
        b.crashes.none()
    }

    /** Attack: a kept open press opening an address the page no longer shows, a refused one, another item's, or after a lock. */
    @Test
    fun aKeptOpenPressAnswersOnlyTheAddressItWasDrawnFor() {
        val b = Bed()
        val l = b.show(b.login)
        val kept = b.press(open(0, b.login), l)
        assertEquals(PLAIN, kept.tap.address(), "the bed: drawn and answered")
        assertEquals(PLAIN, b.m.siteToOpen(b.login, assertNotNull(b.m.itemOnShow.value).opening) { it.itemDetail(b.login)?.uris?.firstOrNull() })

        b.api.sites = listOf(LATER) + SITES.drop(1)
        assertEquals(LATER, b.press(open(0, b.login)).tap.address(), "the bed: the new site opens from its own press")
        assertNull(kept.tap.address(), "the site changed since the press was drawn")
        b.api.sites = listOf(USER) + SITES.drop(1)
        assertNull(kept.tap.address(), "the site became a refused one")
        assertFalse(open(0, b.login) in b.ids(), "and its press is gone")
        b.api.sites = null

        val again = b.press(open(0, b.login))
        b.show(b.other)
        assertNull(again.tap.address(), "on another item's page")
        assertEquals(PLAIN, b.press(open(0, b.other)).tap.address(), "the bed: the other page opens its own")
        assertNull(b.m.siteToOpen(b.login, Any()) { it.itemDetail(b.login)?.uris?.firstOrNull() }, "the model: not the item on show")

        b.show(b.login)
        val beforeLock = b.press(open(0, b.login))
        b.press(IphoneVaultRows.LOCK).tap.press(emptyMap())
        b.seen()
        assertNull(beforeLock.tap.address(), "locked")
        b.unlock()
        b.show(b.login)
        assertNull(beforeLock.tap.address(), "in the next opening")
        assertEquals(PLAIN, b.press(open(0, b.login)).tap.address(), "the bed: the new page opens")
        b.crashes.none()
    }

    /** Attack: the open press is enabled while the page is busy, as its copy is not. */
    @Test
    fun busyOffersNoOpen() {
        val b = Bed()
        val s = b.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        b.screens.actions.openItem(b.login)
        val page = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertFalse(b.press(open(0, b.login), page).enabled, "busy: no open")
        assertFalse(b.press(copy(0, b.login), page).enabled, "busy: no copy")
        val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.press(open(0, b.login), free).enabled, "free")
        b.crashes.none()
    }

    /** Attack: the open press's spoken words differ from the approved words. */
    @Test
    fun theOpenPressSaysVoicesWords() {
        assertEquals("Open website", IphonePlaceholder.ITEM_OPEN_WEBSITE.words)
        assertEquals("Open website", IphoneSentences.placeholder(IphonePlaceholder.ITEM_OPEN_WEBSITE).shown())
    }

    private companion object {
        const val PLAIN = "https://accounts.bank.example/sign-in/with/a/rather/long/path?and=a&query=string"
        const val BARE = "bank.example"
        const val USER = "https://name:word@bank.example"
        const val NOTHING = "javascript:alert(1)"
        const val LATER = "https://later.bank.example"
        val SITES = listOf(PLAIN, BARE, USER, NOTHING)
    }
}
