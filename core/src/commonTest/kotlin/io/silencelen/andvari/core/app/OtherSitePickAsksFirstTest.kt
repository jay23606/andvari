package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AutofillSitesRig.ACME
import io.silencelen.andvari.core.app.AutofillSitesRig.EXAMPLE
import io.silencelen.andvari.core.app.AutofillSitesRig.SIBLING
import io.silencelen.andvari.core.app.AutofillSitesSeam.Kind
import io.silencelen.andvari.core.app.AutofillSitesSeam.Pick
import io.silencelen.andvari.core.app.AutofillSitesSeam.Site
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login picked from a part of the list that does not match the request's site ("Other logins", "All logins", a
 * search result) is never released on the tap alone, neither its password nor its one-time code. A phishing page with
 * no match heads the list "All logins", which looks like any other day; the person searches, taps the real login, and
 * the real password (then a live code) goes to the page. So a confirm comes first, naming the request's site and the
 * login's site; only its yes releases. A request that names no web site (only App IDs, or the suggestion path, which
 * names no page) asks first for every login, naming the login's site alone. A login for the request's site keeps its
 * one tap.
 *
 * The confirm is drawn from copy keys only (the seam names them); the words are the wording owner's.
 */
class OtherSitePickAsksFirstTest {

    private val phishing = listOf(Site(Kind.URL, "https://examp1e.com/login?next=1"))
    private val genuine = listOf(Site(Kind.URL, "https://example.com/login"))
    private val appOnly = listOf(Site(Kind.APP, "ABCDE12345.login.example.com"))
    private val noSite = emptyList<Site>()

    private fun asksFirst(case: String, pick: Pick, line: String, values: List<String>) {
        val a = assertIs<Pick.AsksFirst>(pick, "$case: released on the tap alone ($pick)")
        assertEquals(AutofillSitesSeam.KEY_TITLE, a.title, "$case: the confirm's title")
        assertEquals(line, a.line, "$case: the confirm's line")
        assertEquals(values, a.values, "$case: the confirm names the sites")
        assertEquals(AutofillSitesSeam.KEY_FILL, a.fill, "$case: the control that fills")
        assertEquals(AutofillSitesSeam.KEY_CANCEL, a.cancel, "$case: the control that does not")
    }

    @Test
    fun aPasswordFromAnotherSiteAsksFirstNamingBothSites() {
        val b = AutofillSitesRig.OpenFill()
        asksFirst("password, phishing page", AutofillSitesSeam.pick(b.ext, EXAMPLE.id, phishing, oneTimeCode = false), AutofillSitesSeam.KEY_LINE, listOf("examp1e.com", "example.com"))
        asksFirst("password, another bank", AutofillSitesSeam.pick(b.ext, ACME.id, genuine, oneTimeCode = false), AutofillSitesSeam.KEY_LINE, listOf("example.com", "acme.bank"))
    }

    @Test
    fun aOneTimeCodeFromAnotherSiteAsksFirstOrIsNotOffered() {
        val b = AutofillSitesRig.OpenFill()
        val pick = AutofillSitesSeam.pick(b.ext, EXAMPLE.id, phishing, oneTimeCode = true)
        if (pick !is Pick.NotOffered) {
            asksFirst("code, phishing page", pick, AutofillSitesSeam.KEY_LINE, listOf("examp1e.com", "example.com"))
        }
    }

    @Test
    fun withoutTheYesNothingIsReleased() {
        val b = AutofillSitesRig.OpenFill()
        for (code in listOf(false, true)) {
            assertNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, phishing, code, confirmed = false), "code $code: released to another site with no yes")
            assertNull(AutofillSitesSeam.release(b.ext, ACME.id, genuine, code, confirmed = false), "code $code: another login released with no yes")
        }
    }

    @Test
    fun theYesReleasesTheLoginPicked() {
        val b = AutofillSitesRig.OpenFill()
        assertEquals(EXAMPLE.password, AutofillSitesSeam.release(b.ext, EXAMPLE.id, phishing, oneTimeCode = false, confirmed = true), "the yes releases the password")
        val code = assertNotNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, phishing, oneTimeCode = true, confirmed = true), "the yes releases the code")
        assertTrue(code.length == 6 && code.all { it in '0'..'9' }, "a code: $code")
    }

    @Test
    fun aLoginForTheRequestsSiteKeepsOneTap() {
        val b = AutofillSitesRig.OpenFill()
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, EXAMPLE.id, genuine, oneTimeCode = false), "a matching password asks first")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, EXAMPLE.id, genuine, oneTimeCode = true), "a matching code asks first")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, SIBLING.id, listOf(Site(Kind.URL, "https://b.example.net/")), oneTimeCode = false), "a sibling host of the same site asks first")
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, ACME.id, listOf(Site(Kind.DOMAIN, "acme.bank")), oneTimeCode = false), "a domain identifier's login asks first")
        assertEquals(EXAMPLE.password, AutofillSitesSeam.release(b.ext, EXAMPLE.id, genuine, oneTimeCode = false, confirmed = false), "a matching password needs no yes")
        assertNotNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, genuine, oneTimeCode = true, confirmed = false), "a matching code needs no yes")
    }

    @Test
    fun aRequestThatNamesOnlyAnAppIdAsksFirstForEveryLoginAndNamesNoSiteForTheRequest() {
        val b = AutofillSitesRig.OpenFill()
        asksFirst("App ID request", AutofillSitesSeam.pick(b.ext, EXAMPLE.id, appOnly, oneTimeCode = false), AutofillSitesSeam.KEY_LINE_NO_SITE, listOf("example.com"))
        assertNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, appOnly, oneTimeCode = false, confirmed = false), "released to an app on the tap alone")
        assertNull(AutofillSitesSeam.release(b.ext, EXAMPLE.id, appOnly, oneTimeCode = true, confirmed = false), "a code released to an app on the tap alone")
    }

    @Test
    fun aRequestThatNamesNoSiteAsksFirstForEveryLogin() {
        val b = AutofillSitesRig.OpenFill()
        asksFirst("no site", AutofillSitesSeam.pick(b.ext, ACME.id, noSite, oneTimeCode = false), AutofillSitesSeam.KEY_LINE_NO_SITE, listOf("acme.bank"))
        assertNull(AutofillSitesSeam.release(b.ext, ACME.id, noSite, oneTimeCode = false, confirmed = false), "released with no site and no yes")
    }

    @Test
    fun theConfirmsKeysAreKeysOfTheSharedCopy() {
        val names = CopyKey.entries.map { it.name }.toSet()
        val keys = listOf(AutofillSitesSeam.KEY_TITLE, AutofillSitesSeam.KEY_LINE, AutofillSitesSeam.KEY_LINE_NO_SITE, AutofillSitesSeam.KEY_FILL, AutofillSitesSeam.KEY_CANCEL)
        for (k in keys) assertTrue(k in names, "no copy key named $k")
        assertEquals(keys.size, keys.toSet().size, "each part of the confirm has its own key")
        assertNotEquals(AutofillSitesSeam.KEY_LINE, AutofillSitesSeam.KEY_LINE_NO_SITE)
    }
}
