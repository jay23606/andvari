package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AutofillSitesRig.ACME
import io.silencelen.andvari.core.app.AutofillSitesRig.EXAMPLE
import io.silencelen.andvari.core.app.AutofillSitesRig.HTTP_ONLY
import io.silencelen.andvari.core.app.AutofillSitesRig.IP
import io.silencelen.andvari.core.app.AutofillSitesRig.Login
import io.silencelen.andvari.core.app.AutofillSitesSeam.Kind
import io.silencelen.andvari.core.app.AutofillSitesSeam.Pick
import io.silencelen.andvari.core.app.AutofillSitesSeam.Site
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A plain-http page and a login for the secure version of its site. Core matches a plain-http page only with an address
 * saved as `http://`, so a login saved as `https://`, or with no scheme, is not for the page, and a tap on it asks
 * first. The page is not another site, so the line that asks whether the page belongs to the login's site would be
 * passed at once; the risk is the connection, which anyone on the way can read. So the confirm has a line of its own,
 * naming the page with its `http://` scheme and the host of the login's address that would be for the page if it were
 * secure: never another site's address that the same login also holds. Core tells it by the login's addresses only.
 * Another site's login on a plain-http page keeps the other-site line, a login saved for no web site keeps its own, and
 * a login saved as `http://` keeps one tap on its own page.
 */
class NotSecurePagePickAsksFirstTest {

    /** Saved with no scheme: core fills it on the secure site only. */
    private val noScheme = Login("10000000-0000-4000-8000-00000000000f", "Example, no scheme", listOf("example.com"), "pwbare")

    /** Its first address is another site's; its second is the secure site of the router's page. */
    private val twoSites = Login("10000000-0000-4000-8000-000000000010", "Two sites", listOf("https://acme.dev/", "https://router.example.org/"), "pwtwo", totp = true)

    /** Saved for an Android app only: no web site at all. */
    private val appOnly = Login("10000000-0000-4000-8000-000000000011", "Bank app", listOf("androidapp://com.example.bank"), "pwapp")

    /** The extension's fill over the set's usual logins and the three above. */
    private fun open() = AutofillSitesRig.OpenFill(AutofillSitesRig.ALL + listOf(noScheme, twoSites, appOnly))

    private fun url(value: String) = listOf(Site(Kind.URL, value))

    /** (login, plain-http page, the values the line names: the page with its scheme, then the login's host for it). */
    private val notSecure: List<Triple<Login, List<Site>, List<String>>> = listOf(
        Triple(EXAMPLE, url("http://example.com/"), listOf("http://example.com", "example.com")),
        Triple(EXAMPLE, url("HTTP://WWW.Example.com/login"), listOf("http://example.com", "example.com")),
        Triple(noScheme, url("http://example.com/"), listOf("http://example.com", "example.com")),
        Triple(IP, url("http://192.168.1.20/"), listOf("http://192.168.1.20", "192.168.1.20")),
        Triple(twoSites, url("http://router.example.org/"), listOf("http://router.example.org", "router.example.org")),
    )

    private fun asksFirst(case: String, pick: Pick, line: String, values: List<String>) {
        val a = assertIs<Pick.AsksFirst>(pick, "$case: released on the tap alone ($pick)")
        assertEquals(AutofillSitesSeam.KEY_TITLE, a.title, "$case: the confirm's title")
        assertEquals(line, a.line, "$case: the confirm's line")
        assertEquals(values, a.values, "$case: the values the confirm names")
        assertEquals(AutofillSitesSeam.KEY_FILL, a.fill, "$case: the control that fills")
        assertEquals(AutofillSitesSeam.KEY_CANCEL, a.cancel, "$case: the control that does not")
    }

    @Test
    fun aSecureLoginOnAPlainHttpPageOfItsSiteAsksFirstWithTheNotSecureLine() {
        val b = open()
        for ((login, sites, values) in notSecure) {
            asksFirst("${login.uris} on $sites", AutofillSitesSeam.pick(b.ext, login.id, sites, oneTimeCode = false), AutofillSitesSeam.KEY_LINE_NOT_SECURE, values)
        }
    }

    @Test
    fun itsOneTimeCodeAsksFirstTheSameWayOrIsNotOffered() {
        val b = open()
        for ((login, sites, values) in notSecure.filter { it.first.totp }) {
            val pick = AutofillSitesSeam.pick(b.ext, login.id, sites, oneTimeCode = true)
            if (pick !is Pick.NotOffered) asksFirst("code, ${login.uris} on $sites", pick, AutofillSitesSeam.KEY_LINE_NOT_SECURE, values)
        }
    }

    @Test
    fun theSecureLoginIsNotForThePlainHttpPage() {
        val b = open()
        for ((login, sites, _) in notSecure) {
            assertFalse(AutofillSitesSeam.matches(b.ext, login.id, sites), "${login.uris} matched $sites")
            assertFalse(AutofillSitesSeam.logins(b.ext, sites).single { it.itemId == login.id }.matches, "${login.uris} listed for this site on $sites")
        }
    }

    @Test
    fun withoutTheYesNothingIsReleased() {
        val b = open()
        for ((login, sites, _) in notSecure) {
            assertNull(AutofillSitesSeam.release(b.ext, login.id, sites, oneTimeCode = false, confirmed = false), "${login.uris} on $sites: the password released with no yes")
            if (login.totp) {
                assertNull(AutofillSitesSeam.release(b.ext, login.id, sites, oneTimeCode = true, confirmed = false), "${login.uris} on $sites: the code released with no yes")
            }
        }
    }

    @Test
    fun theYesReleasesTheLoginPicked() {
        val b = open()
        val page = url("http://example.com/")
        assertEquals(EXAMPLE.password, AutofillSitesSeam.release(b.ext, EXAMPLE.id, page, oneTimeCode = false, confirmed = true), "the yes releases the password")
        val code = assertNotNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, page, oneTimeCode = true, confirmed = true), "the yes releases the code")
        assertTrue(code.length == 6 && code.all { it in '0'..'9' }, "a code: $code")
        assertEquals(twoSites.password, AutofillSitesSeam.release(b.ext, twoSites.id, url("http://router.example.org/"), oneTimeCode = false, confirmed = true), "the yes releases the two-site login's password")
    }

    @Test
    fun anotherSitesLoginOnAPlainHttpPageKeepsTheOtherSiteLine() {
        val b = open()
        asksFirst("look-alike page", AutofillSitesSeam.pick(b.ext, EXAMPLE.id, url("http://examp1e.com/"), oneTimeCode = false), AutofillSitesSeam.KEY_LINE, listOf("http://examp1e.com", "example.com"))
        asksFirst("another bank", AutofillSitesSeam.pick(b.ext, ACME.id, url("http://example.com/"), oneTimeCode = false), AutofillSitesSeam.KEY_LINE, listOf("http://example.com", "acme.bank"))
    }

    @Test
    fun aLoginSavedForNoWebSiteKeepsItsOwnLine() {
        val b = open()
        asksFirst("app login", AutofillSitesSeam.pick(b.ext, appOnly.id, url("http://example.com/"), oneTimeCode = false), AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE, listOf("http://example.com"))
    }

    @Test
    fun controlOneTapStaysOneTap() {
        val b = open()
        val router = url("http://router.example.org/")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, HTTP_ONLY.id, router, oneTimeCode = false), "an http login on its own page asks first")
        assertEquals(HTTP_ONLY.password, AutofillSitesSeam.release(b.ext, HTTP_ONLY.id, router, oneTimeCode = false, confirmed = false), "an http login on its own page needs a yes")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, noScheme.id, url("https://example.com/"), oneTimeCode = false), "a login with no scheme asks first on the secure site")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, twoSites.id, url("https://router.example.org/"), oneTimeCode = false), "the two-site login asks first on the router's secure page")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, IP.id, url("https://192.168.1.20/"), oneTimeCode = false), "the camera's login asks first on its secure page")
    }

    @Test
    fun theLineIsAKeyOfTheSharedCopyOfItsOwn() {
        val names = CopyKey.entries.map { it.name }.toSet()
        assertTrue(AutofillSitesSeam.KEY_LINE_NOT_SECURE in names, "no copy key named ${AutofillSitesSeam.KEY_LINE_NOT_SECURE}")
        val lines = listOf(
            AutofillSitesSeam.KEY_LINE, AutofillSitesSeam.KEY_LINE_NO_SITE, AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE,
            AutofillSitesSeam.KEY_LINE_NEITHER_SITE, AutofillSitesSeam.KEY_LINE_NOT_SECURE,
        )
        assertEquals(lines.size, lines.toSet().size, "each line of the confirm has its own key")
    }
}
