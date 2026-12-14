package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AutofillSitesRig.COUK
import io.silencelen.andvari.core.app.AutofillSitesRig.EXAMPLE
import io.silencelen.andvari.core.app.AutofillSitesRig.HTTP_ONLY
import io.silencelen.andvari.core.app.AutofillSitesRig.IP
import io.silencelen.andvari.core.app.AutofillSitesRig.IPV6
import io.silencelen.andvari.core.app.AutofillSitesRig.Login
import io.silencelen.andvari.core.app.AutofillSitesRig.NETLIFY
import io.silencelen.andvari.core.app.AutofillSitesRig.SHOPIFY
import io.silencelen.andvari.core.app.AutofillSitesRig.SIBLING
import io.silencelen.andvari.core.app.AutofillSitesRig.TENANT
import io.silencelen.andvari.core.app.AutofillSitesRig.USER
import io.silencelen.andvari.core.app.AutofillSitesSeam.Kind
import io.silencelen.andvari.core.app.AutofillSitesSeam.Site
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.FakeVaultContent.Companion.PERSONAL_VAULT_ID
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A suggestion above the keyboard is matched to the page by the system alone: the request that follows names only the
 * chosen identity, never the page, so core's own rules cannot be applied to the page on that path. Rules core applies on
 * the list path that the system's matching does not promise: a plain-http login matches only plain-http pages; a host
 * under a public suffix of the list's private section (`github.io` style) matches only itself, never a sibling tenant;
 * an IP literal matches only itself. So:
 *
 *  1. The suggestion store never holds a host whose core rule the system cannot apply: a login's plain-http address, a
 *     host under a private-section suffix, an IP literal. Those logins still fill from the list, where core sees the
 *     page.
 *  2. A chosen suggestion fills without the list only when it is an identity the store may hold for that login now;
 *     anything else (an identity an earlier store held, an App ID) goes to the list.
 *  3. Controls: an ordinary https login on a registrable domain is still in the store, under its host, and fills from
 *     its suggestion; so is a host under a multi-label suffix of the list's public (not private) section.
 */
class QuickTypeOnlyWhatCoreVouchesForTest {

    private fun content(vararg logins: Login): Pair<FakeVaultContent, Map<String, String>> {
        val c = FakeVaultContent(createCryptoProvider(), InMemorySaveQueue())
        val ids = logins.associate { l ->
            l.name to c.seed(PERSONAL_VAULT_ID, ItemDoc(type = "login", name = l.name, login = LoginData(username = USER, password = l.password, uris = l.uris)))
        }
        return c to ids
    }

    private fun hostsOf(c: FakeVaultContent, id: String): Set<String> =
        AutofillSitesSeam.identities(c).filter { it.itemId == id }.map { it.host }.toSet()

    // ---- 1: what the store holds ----

    @Test
    fun theStoreHoldsNoHostWhoseRuleTheSystemCannotApply() {
        val left = listOf(HTTP_ONLY, TENANT, SHOPIFY, NETLIFY, IP, IPV6)
        val (c, ids) = content(*left.toTypedArray())
        for (l in left) assertEquals(emptySet(), hostsOf(c, ids.getValue(l.name)), "${l.uris}: handed to the system's suggestions")
        // They still fill from the list, where core sees the page.
        assertTrue(c.fillLogins(listOf("https://alice.github.io/")).single { it.itemId == ids.getValue(TENANT.name) }.matches, "the tenant's login no longer fills from the list")
        assertTrue(c.fillLogins(listOf("http://router.example.org/")).single { it.itemId == ids.getValue(HTTP_ONLY.name) }.matches, "the plain-http login no longer fills from the list")
        assertTrue(c.fillLogins(listOf("https://192.168.1.20/")).single { it.itemId == ids.getValue(IP.name) }.matches, "the camera's login no longer fills from the list")
    }

    @Test
    fun aLoginWithASafeAndAnUnsafeAddressKeepsOnlyTheSafeOne() {
        val mixed = Login("20000000-0000-4000-8000-000000000001", "Mixed", listOf("https://www.example.com/", "https://alice.github.io/", "http://router.example.org/", "https://192.168.1.20/"), "pwmix")
        val (c, ids) = content(mixed)
        assertEquals(setOf("example.com"), hostsOf(c, ids.getValue("Mixed")), "only the registrable https host is a suggestion")
    }

    @Test
    fun controlAnOrdinaryHttpsLoginIsStillASuggestion() {
        val both = Login("20000000-0000-4000-8000-000000000002", "Both", listOf("https://shop.example.net/", "http://shop.example.net/"), "pwboth")
        val (c, ids) = content(EXAMPLE, SIBLING, COUK, both)
        assertEquals(setOf("example.com"), hostsOf(c, ids.getValue(EXAMPLE.name)), "an https login on a registrable domain")
        assertEquals(setOf("a.example.net"), hostsOf(c, ids.getValue(SIBLING.name)), "an https login on a subdomain")
        assertEquals(setOf("login.example.co.uk"), hostsOf(c, ids.getValue(COUK.name)), "a host under a public multi-label suffix")
        assertEquals(setOf("shop.example.net"), hostsOf(c, ids.getValue("Both")), "a host saved as https and as http is kept for its https address")
        assertEquals(1, AutofillSitesSeam.identities(c).count { it.itemId == ids.getValue("Both") }, "one suggestion per host")
    }

    // ---- 2: a chosen suggestion ----

    @Test
    fun aChosenSuggestionTheStoreMayNotHoldGoesToTheList() {
        val b = AutofillSitesRig.OpenFill()
        val cases = listOf(
            TENANT to "alice.github.io",
            SHOPIFY to "myshop.myshopify.com",
            HTTP_ONLY to "router.example.org",
            IP to "192.168.1.20",
            IPV6 to "2001:db8::5",
        )
        for ((login, host) in cases) {
            assertFalse(AutofillSitesSeam.quickTypeFillable(b.ext, login.id, Site(Kind.DOMAIN, host)), "${login.uris}: the suggestion $host fills without the list")
        }
        assertFalse(AutofillSitesSeam.quickTypeFillable(b.ext, EXAMPLE.id, Site(Kind.APP, "ABCDE12345.login.example.com")), "an App ID suggestion fills without the list")
    }

    @Test
    fun controlAChosenSuggestionForAnOrdinaryHttpsLoginFills() {
        val b = AutofillSitesRig.OpenFill()
        assertTrue(AutofillSitesSeam.quickTypeFillable(b.ext, EXAMPLE.id, Site(Kind.DOMAIN, "example.com")), "the store's own suggestion for an https login")
        assertTrue(AutofillSitesSeam.quickTypeFillable(b.ext, SIBLING.id, Site(Kind.DOMAIN, "a.example.net")), "an https login on a subdomain")
        assertTrue(AutofillSitesSeam.quickTypeFillable(b.ext, COUK.id, Site(Kind.DOMAIN, "login.example.co.uk")), "a host under a public multi-label suffix")
        assertFalse(AutofillSitesSeam.quickTypeFillable(b.ext, EXAMPLE.id, Site(Kind.DOMAIN, "example.org")), "a suggestion for a host the login no longer has")
    }
}
