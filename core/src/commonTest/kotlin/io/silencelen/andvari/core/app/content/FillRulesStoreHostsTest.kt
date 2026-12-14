package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.FillSite
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The parts of the iPhone's AutoFill rules beside the acceptance tests: the hosts the suggestion store may hold leave out a
 * host that is itself a public suffix, and need a user name; a site of a kind core does not read as a host is never one;
 * a login's site for the confirm is its first web address.
 */
class FillRulesStoreHostsTest {
    private fun login(vararg uris: String, username: String? = "ann@example.com") = LoginData(username = username, password = "pw", uris = uris.toList())

    private fun item(id: String, doc: ItemDoc) = VaultItem(id, "30000000-0000-4000-8000-0000000000ff", 1L, 0L, doc)

    @Test
    fun aHostThatIsItselfAPublicSuffixIsNoSuggestion() {
        assertEquals(emptyList(), FillRules.storeHosts(login("https://co.uk/", "https://github.io/")))
        assertEquals(listOf("example.co.uk"), FillRules.storeHosts(login("https://co.uk/", "https://example.co.uk/")))
    }

    @Test
    fun aLoginWithNoUserNameHasNoSuggestion() {
        assertEquals(emptyList(), FillRules.storeHosts(login("https://example.com/", username = null)))
        assertEquals(emptyList(), FillRules.storeHosts(login("https://example.com/", username = "")))
    }

    @Test
    fun anIntranetHostStaysASuggestionAsBefore() {
        assertEquals(listOf("nas.local"), FillRules.storeHosts(login("https://nas.local/")))
    }

    @Test
    fun theLoginsSiteIsItsFirstWebAddress() {
        assertEquals("example.com", FillRules.loginSite(login("androidapp://com.example.app", "https://www.example.com/login", "https://other.example.net/")))
        assertNull(FillRules.loginSite(login("androidapp://com.example.app")))
        assertNull(FillRules.loginSite(login()))
    }

    @Test
    fun onlyADomainOrAWebAddressIsReadAsAHost() {
        val sites = listOf(FillSite.app("ABCDE12345.com.example"), FillSite.domain("example.com"), FillSite.url("https://www.example.net/a"))
        assertEquals(listOf("example.com", "https://www.example.net/a"), FillSite.webValues(sites))
        assertEquals("example.com", FillSite.requestSite(sites))
        assertNull(FillSite.requestSite(listOf(FillSite.app("ABCDE12345.com.example"))))
        assertNull(FillSite.requestSite(emptyList()))
    }

    @Test
    fun aPlainHttpPageIsNamedWithItsSchemeSoTheConfirmNeverNamesOneHostTwice() {
        // A login saved for the secure site, or with no scheme, is not for a plain-http page of the same host.
        for (saved in listOf("https://www.example.com/login", "example.com")) {
            val example = item("30000000-0000-4000-8000-000000000003", ItemDoc(type = "login", name = "Example", login = login(saved)))
            val ask = assertNotNull(FillRules.pick(example, listOf(FillSite.url("http://example.com/")), oneTimeCode = false).ask, saved)
            assertEquals(CopyKey.FILL_OTHER_SITE_LINE_NOT_SECURE, ask.line, saved)
            assertEquals(listOf("http://example.com", "example.com"), ask.values, saved)
        }
        val router = item("30000000-0000-4000-8000-000000000004", ItemDoc(type = "login", name = "Router", login = login("https://192.168.1.20/")))
        val routerAsk = assertNotNull(FillRules.pick(router, listOf(FillSite.url("http://192.168.1.20/")), oneTimeCode = false).ask)
        assertEquals(CopyKey.FILL_OTHER_SITE_LINE_NOT_SECURE, routerAsk.line)
        assertEquals(listOf("http://192.168.1.20", "192.168.1.20"), routerAsk.values)
        // A secure page keeps the bare host form, as every pinned case shows it.
        assertEquals(listOf("examp1e.com", "example.com"), assertNotNull(FillRules.pick(item("30000000-0000-4000-8000-000000000005", ItemDoc(type = "login", name = "Example", login = login("https://www.example.com/login"))), listOf(FillSite.url("https://examp1e.com/login")), oneTimeCode = false).ask).values)
    }

    @Test
    fun aLongSiteIsNeverCutSoTheDomainThatOwnsItStaysInTheConfirm() {
        // A look-alike of example.com whose own domain, example.net, stands at its very end.
        val host = "login.example.com.sign-in." + "a".repeat(60) + "." + "b".repeat(60) + "." + "c".repeat(50) + ".example.net"
        assertTrue(host.length in 201..253, "a host longer than a label's usual cut, and still a host: ${host.length}")
        val example = item("30000000-0000-4000-8000-000000000007", ItemDoc(type = "login", name = "Example", login = login("https://www.example.com/login")))
        assertEquals(listOf(host, "example.com"), assertNotNull(FillRules.pick(example, listOf(FillSite.url("https://$host/login")), oneTimeCode = false).ask).values)
        assertEquals("http://$host", assertNotNull(FillRules.pick(example, listOf(FillSite.url("http://$host/")), oneTimeCode = false).ask).values[0])
    }

    @Test
    fun aPlainHttpIpv6PageIsWrittenWithItsBrackets() {
        val nas = item("30000000-0000-4000-8000-000000000008", ItemDoc(type = "login", name = "Nas", login = login("https://[2001:db8::5]/")))
        assertEquals("http://[2001:db8::5]", assertNotNull(FillRules.pick(nas, listOf(FillSite.url("http://[2001:db8::5]/")), oneTimeCode = false).ask).values[0])
    }

    @Test
    fun aSiteGoesIntoTheConfirmAsALabelWithNoLineBreakOfItsOwn() {
        val planted = item("30000000-0000-4000-8000-000000000006", ItemDoc(type = "login", name = "Planted", login = login("https://acme.bank\n\nany text:x")))
        val ask = assertNotNull(FillRules.pick(planted, listOf(FillSite.url("https://example.com/")), oneTimeCode = false).ask)
        for (value in ask.values) assertFalse(value.any { it == '\n' || it == '\r' } || value.contains("  "), "a line break or a run of space reached the confirm: $value")
    }

    @Test
    fun aRowThatIsNotALoginIsNeverOffered() {
        val note = item("30000000-0000-4000-8000-000000000001", ItemDoc(type = "note", name = "example.com"))
        assertFalse(FillRules.pick(note, listOf(FillSite.domain("example.com")), oneTimeCode = false).offered)
        assertFalse(FillRules.pick(null, listOf(FillSite.domain("example.com")), oneTimeCode = false).offered)
        val noCode = item("30000000-0000-4000-8000-000000000002", ItemDoc(type = "login", name = "Example", login = login("https://example.com/")))
        assertTrue(FillRules.pick(noCode, listOf(FillSite.domain("example.com")), oneTimeCode = false).offered)
        assertFalse(FillRules.pick(noCode, listOf(FillSite.domain("example.com")), oneTimeCode = true).offered, "a login with no code in the list of codes")
    }
}
