package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AutofillSitesRig.EXAMPLE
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
 * A login saved for no web site is for no request's site: an Android app's login, whose only address names the app
 * (`androidapp://`), or a login with no address at all. The list's search can reach it, so a tap on it is never
 * released on the tap alone: a confirm comes first, as for another site's login. That confirm has no site of the
 * login's to name, so it has lines of its own: one naming the request's site alone, or, for a request that names no web
 * site either, one naming nothing. Core tells such a login by its addresses, never by its words: the login with no
 * address here is named like the request's site, and still asks first with the line that names no site of its own.
 *
 * An App ID is never an Android app's name either: an iOS app whose bundle id spells an Android package gets no match
 * for that package's login (anyone can give an app any bundle id under their own team).
 */
class NoWebsiteLoginPickAsksFirstTest {

    /** Saved for an Android app only, with a one-time code. */
    private val androidApp = Login("10000000-0000-4000-8000-00000000000d", "Bank app", listOf("androidapp://com.example.bank"), "pwand", totp = true)

    /** Saved with no address; its name looks like a web site's, which must change nothing. */
    private val noAddress = Login("10000000-0000-4000-8000-00000000000e", "example.com", emptyList(), "pwnoad")

    private val noWebsite = listOf(androidApp, noAddress)

    /** The extension's fill over the set's usual logins and the two above. */
    private fun open() = AutofillSitesRig.OpenFill(AutofillSitesRig.ALL + noWebsite)

    /** Requests that name a web site, each with the site its confirm names (core's host form). */
    private val namingASite: List<Pair<List<Site>, String>> = listOf(
        listOf(Site(Kind.URL, "https://example.com/login")) to "example.com",
        listOf(Site(Kind.URL, "https://examp1e.com/login?next=1")) to "examp1e.com",
        listOf(Site(Kind.DOMAIN, "acme.bank")) to "acme.bank",
    )

    /** Requests that name no web site: an App ID whose bundle id spells the Android login's package, and none at all. */
    private val namingNoSite: List<List<Site>> = listOf(
        listOf(Site(Kind.APP, "ABCDE12345.com.example.bank")),
        emptyList(),
    )

    private fun asksFirst(case: String, pick: Pick, line: String, values: List<String>) {
        val a = assertIs<Pick.AsksFirst>(pick, "$case: released on the tap alone ($pick)")
        assertEquals(AutofillSitesSeam.KEY_TITLE, a.title, "$case: the confirm's title")
        assertEquals(line, a.line, "$case: the confirm's line")
        assertEquals(values, a.values, "$case: the sites the confirm names")
        assertEquals(AutofillSitesSeam.KEY_FILL, a.fill, "$case: the control that fills")
        assertEquals(AutofillSitesSeam.KEY_CANCEL, a.cancel, "$case: the control that does not")
    }

    @Test
    fun aLoginSavedForNoWebSiteAsksFirstNamingTheRequestsSiteAlone() {
        val b = open()
        for (login in noWebsite) for ((sites, site) in namingASite) {
            val pick = AutofillSitesSeam.pick(b.ext, login.id, sites, oneTimeCode = false)
            asksFirst("${login.uris} on $sites", pick, AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE, listOf(site))
        }
    }

    @Test
    fun whenTheRequestNamesNoWebSiteEitherTheConfirmNamesNothing() {
        val b = open()
        for (login in noWebsite) for (sites in namingNoSite) {
            val pick = AutofillSitesSeam.pick(b.ext, login.id, sites, oneTimeCode = false)
            asksFirst("${login.uris} on $sites", pick, AutofillSitesSeam.KEY_LINE_NEITHER_SITE, emptyList())
        }
    }

    @Test
    fun itsOneTimeCodeAsksFirstOrIsNotOffered() {
        val b = open()
        for ((sites, site) in namingASite) {
            val pick = AutofillSitesSeam.pick(b.ext, androidApp.id, sites, oneTimeCode = true)
            if (pick !is Pick.NotOffered) asksFirst("code on $sites", pick, AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE, listOf(site))
        }
        for (sites in namingNoSite) {
            val pick = AutofillSitesSeam.pick(b.ext, androidApp.id, sites, oneTimeCode = true)
            if (pick !is Pick.NotOffered) asksFirst("code on $sites", pick, AutofillSitesSeam.KEY_LINE_NEITHER_SITE, emptyList())
        }
    }

    @Test
    fun withoutTheYesNothingIsReleased() {
        val b = open()
        for (sites in namingASite.map { it.first } + namingNoSite) {
            for (login in noWebsite) {
                assertNull(AutofillSitesSeam.release(b.ext, login.id, sites, oneTimeCode = false, confirmed = false), "${login.uris} on $sites: the password released with no yes")
            }
            assertNull(AutofillSitesSeam.release(b.ext, androidApp.id, sites, oneTimeCode = true, confirmed = false), "on $sites: the code released with no yes")
        }
    }

    @Test
    fun theYesReleasesTheLoginPicked() {
        val b = open()
        assertEquals(androidApp.password, AutofillSitesSeam.release(b.ext, androidApp.id, namingASite[0].first, oneTimeCode = false, confirmed = true), "the yes releases the Android app's password")
        assertEquals(noAddress.password, AutofillSitesSeam.release(b.ext, noAddress.id, namingNoSite[1], oneTimeCode = false, confirmed = true), "the yes releases the password of the login with no address")
        val code = assertNotNull(AutofillSitesSeam.release(b.ext, androidApp.id, namingNoSite[0], oneTimeCode = true, confirmed = true), "the yes releases the code")
        assertTrue(code.length == 6 && code.all { it in '0'..'9' }, "a code: $code")
    }

    @Test
    fun noRequestIsForALoginSavedForNoWebSite() {
        val b = open()
        val requests = namingASite.map { it.first } + listOf(namingNoSite[0], listOf(Site(Kind.APP, "abcde12345.com.example.bank")))
        for (sites in requests) {
            for (login in noWebsite) assertFalse(AutofillSitesSeam.matches(b.ext, login.id, sites), "${login.uris} matched $sites")
            val listedForTheSite = AutofillSitesSeam.logins(b.ext, sites).filter { it.matches }.map { it.itemId }
            for (login in noWebsite) assertFalse(login.id in listedForTheSite, "${login.uris} listed for this site on $sites")
        }
    }

    @Test
    fun controlTheSitesOwnLoginIsAsBefore() {
        val b = open()
        val genuine = namingASite[0].first
        assertEquals(Pick.OneTap, AutofillSitesSeam.pick(b.ext, EXAMPLE.id, genuine, oneTimeCode = false), "the site's own login asks first")
        assertEquals(EXAMPLE.password, AutofillSitesSeam.release(b.ext, EXAMPLE.id, genuine, oneTimeCode = false, confirmed = false), "the site's own login needs a yes")
        assertEquals(listOf(EXAMPLE.id), AutofillSitesSeam.logins(b.ext, genuine).filter { it.matches }.map { it.itemId }, "the logins listed for this site")
    }

    @Test
    fun theTwoLinesAreKeysOfTheSharedCopyEachItsOwn() {
        val names = CopyKey.entries.map { it.name }.toSet()
        for (k in listOf(AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE, AutofillSitesSeam.KEY_LINE_NEITHER_SITE)) assertTrue(k in names, "no copy key named $k")
        val lines = listOf(AutofillSitesSeam.KEY_LINE, AutofillSitesSeam.KEY_LINE_NO_SITE, AutofillSitesSeam.KEY_LINE_NO_LOGIN_SITE, AutofillSitesSeam.KEY_LINE_NEITHER_SITE)
        assertEquals(lines.size, lines.toSet().size, "each line of the confirm has its own key")
    }
}
