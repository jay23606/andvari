package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.AutofillSitesRig.ACME
import io.silencelen.andvari.core.app.AutofillSitesRig.ACMEDEV
import io.silencelen.andvari.core.app.AutofillSitesRig.COUK
import io.silencelen.andvari.core.app.AutofillSitesRig.EXAMPLE
import io.silencelen.andvari.core.app.AutofillSitesRig.HTTP_ONLY
import io.silencelen.andvari.core.app.AutofillSitesRig.IP
import io.silencelen.andvari.core.app.AutofillSitesRig.Login
import io.silencelen.andvari.core.app.AutofillSitesRig.SIBLING
import io.silencelen.andvari.core.app.AutofillSitesRig.TENANT
import io.silencelen.andvari.core.app.AutofillSitesRig.USER
import io.silencelen.andvari.core.app.AutofillSitesRig.XAPP
import io.silencelen.andvari.core.app.AutofillSitesSeam.AppIdSave
import io.silencelen.andvari.core.app.AutofillSitesSeam.Kind
import io.silencelen.andvari.core.app.AutofillSitesSeam.Site
import io.silencelen.andvari.core.client.autofill.SavedUri
import io.silencelen.andvari.core.client.autofill.UriMatch
import io.silencelen.andvari.core.ios.IosExtensionWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A service identifier of kind App ID (`TEAMID.bundle.id`) names an app, never a web site. A team id is ten letters and
 * digits, which is a valid DNS label, and bundle ids often end in a label that is a real top-level domain (`app`, `bank`,
 * `dev`), so read as a host an App ID lands on a registrable web domain nobody checked belongs to the app:
 * `ABCDE12345.com.acme.bank` reads as a host under `acme.bank`. So:
 *
 *  1. On the fill side, an App ID is never a site: no login is "for this site" because of it, and core's matcher given
 *     it matches no web login, whatever its last labels are.
 *  2. On the save side, a save from an App ID never creates or changes a web login: it is refused (the choice the seam
 *     states, [AutofillSitesSeam.APP_ID_SAVE]), so the app's next read of the queue finds nothing from it.
 *  3. Controls: a domain identifier and a web address identifier match exactly as today (registrable domain, siblings,
 *     plain http, IP literals, private-section suffixes), and a save from either is saved as today.
 */
class AppIdIsNeverAWebSiteTest {

    private fun app(v: String) = Site(Kind.APP, v)
    private fun domain(v: String) = Site(Kind.DOMAIN, v)
    private fun url(v: String) = Site(Kind.URL, v)

    /** Each App ID and the web login it would land on if it were read as a host. */
    private val appIds: List<Pair<String, Login>> = listOf(
        "ABCDE12345.com.acme.bank" to ACME,
        "abcde12345.com.acme.bank" to ACME,
        "ABCDE12345.com.x.app" to XAPP,
        "ABCDE12345.com.acme.dev" to ACMEDEV,
        "ABCDE12345.login.example.com" to EXAMPLE,
    )

    // ---- 1: fill side ----

    @Test
    fun anAppIdIsNeverASiteAndNoLoginIsForThisSiteBecauseOfIt() {
        val b = AutofillSitesRig.OpenFill()
        for ((appId, login) in appIds) {
            val sites = listOf(app(appId))
            val offered = AutofillSitesSeam.logins(b.ext, sites)
            assertTrue(offered.isNotEmpty(), "rig: the open fill lists its logins")
            assertEquals(emptyList(), offered.filter { it.matches }.map { it.name }, "$appId: a login is listed for this site")
            assertFalse(AutofillSitesSeam.matches(b.ext, login.id, sites), "$appId: core matched it to the web login ${login.uris}")
        }
    }

    @Test
    fun inARequestWithAnAppIdAndADomainOnlyTheDomainCounts() {
        val b = AutofillSitesRig.OpenFill()
        val sites = listOf(app("ABCDE12345.com.acme.bank"), domain("example.com"))
        val matching = AutofillSitesSeam.logins(b.ext, sites).filter { it.matches }.map { it.name }
        assertEquals(listOf(EXAMPLE.name), matching, "only the domain's login is for this site")
        assertFalse(AutofillSitesSeam.matches(b.ext, ACME.id, sites), "the App ID matched the bank's web login")
        assertTrue(AutofillSitesSeam.matches(b.ext, EXAMPLE.id, sites), "the domain still matches")
    }

    // ---- 3: controls, the fill side as today ----

    /** (site, login, matches) exactly as core matches today. */
    private val today: List<Triple<Site, Login, Boolean>> = listOf(
        Triple(domain("acme.bank"), ACME, true),
        Triple(domain("login.acme.bank"), ACME, true),
        Triple(url("https://www.acme.bank/sign-in"), ACME, true),
        Triple(domain("x.app"), XAPP, true),
        Triple(domain("acme.dev"), ACMEDEV, true),
        // A domain whose first label looks like a team id is still a domain.
        Triple(domain("abcde12345.example.com"), EXAMPLE, true),
        Triple(domain("example.org"), EXAMPLE, false),
        Triple(url("https://b.example.net/"), SIBLING, true),
        Triple(url("http://router.example.org/"), HTTP_ONLY, true),
        Triple(url("http://example.com/"), EXAMPLE, false),
        Triple(url("https://192.168.1.20/"), IP, true),
        Triple(url("https://192.168.1.21/"), IP, false),
        Triple(url("https://alice.github.io/notes"), TENANT, true),
        Triple(url("https://bob.github.io/"), TENANT, false),
        Triple(domain("example.co.uk"), COUK, true),
    )

    @Test
    fun domainAndWebAddressIdentifiersMatchExactlyAsToday() {
        val b = AutofillSitesRig.OpenFill()
        for ((site, login, expected) in today) {
            assertEquals(expected, AutofillSitesSeam.matches(b.ext, login.id, listOf(site)), "$site and ${login.uris}")
            val row = AutofillSitesSeam.logins(b.ext, listOf(site)).single { it.itemId == login.id }
            assertEquals(expected, row.matches, "$site and ${login.uris}: the list's mark")
        }
    }

    // ---- 2: save side ----

    private fun assertNoWebLoginFromIt(case: String, bed: AutofillSitesRig.SaveBed, seeded: String, seededPassword: String, web: String) {
        val c = bed.content
        assertEquals(1, c.state.items.size, "$case: a login was added: ${c.state.items.map { it.name }}")
        assertEquals(seededPassword, c.revealSecret(seeded, SecretField.PASSWORD), "$case: the web login's password changed")
        assertEquals(emptyList(), c.state.appliedSaves.map { it.host }, "$case: listed as saved by itself")
        assertEquals(emptyList(), c.state.pendingSaves.map { it.host }, "$case: listed as waiting to be saved")
        assertEquals(listOf(seeded), c.fillLogins(listOf(web)).filter { it.matches }.map { it.itemId }, "$case: another login is offered on $web")
    }

    @Test
    fun aSaveFromAnAppIdNeverCreatesOrChangesAWebLogin() {
        for ((appId, login) in appIds) {
            val bed = AutofillSitesRig.SaveBed()
            val seeded = bed.seed(login.name, login.uris.single(), login.password)
            bed.tick()
            val web = login.uris.single()
            val answer = AutofillSitesSeam.queueSave(bed.ext, app(appId), "Acme", USER, "pwnew")
            when (AutofillSitesSeam.APP_ID_SAVE) {
                AppIdSave.REFUSED -> {
                    val reason = assertNotNull(answer, "$appId: the save from an App ID was queued")
                    assertEquals(AutofillSitesSeam.APP_ID_SAVE_REASON, reason.name, "$appId: refused for another reason")
                    assertTrue(bed.queue.entries().isEmpty(), "$appId: something was queued")
                }
                AppIdSave.KEPT_APART -> assertNull(answer, "$appId: kept apart means queued")
            }
            bed.read()
            when (AutofillSitesSeam.APP_ID_SAVE) {
                AppIdSave.REFUSED -> assertNoWebLoginFromIt(appId, bed, seeded, login.password, web)
                AppIdSave.KEPT_APART -> {
                    assertEquals(login.password, bed.content.revealSecret(seeded, SecretField.PASSWORD), "$appId: the web login's password changed")
                    for (item in bed.content.state.items.filter { it.itemId != seeded }) {
                        val uris = bed.content.fillLogins(emptyList()).single { it.itemId == item.itemId }.uris
                        assertEquals(emptyList(), uris.filter { UriMatch.parseSavedUri(it) is SavedUri.Web }, "$appId: kept as a web address")
                    }
                    assertEquals(listOf(seeded), bed.content.fillLogins(listOf(web)).filter { it.matches }.map { it.itemId }, "$appId: offered on $web")
                }
            }
        }
    }

    @Test
    fun theRefusalIsNoneOfTheReasonsWhoseSentenceWouldBeFalse() {
        if (AutofillSitesSeam.APP_ID_SAVE != AppIdSave.REFUSED) return
        val bed = AutofillSitesRig.SaveBed()
        bed.tick()
        val reason = assertNotNull(AutofillSitesSeam.queueSave(bed.ext, app("ABCDE12345.com.acme.bank"), "Acme", USER, "pwnew"), "the save from an App ID was queued")
        val misleading = listOf(SaveNotQueued.NO_PUBLISHED_KEY, SaveNotQueued.NOT_TAKEN, SaveNotQueued.QUEUE_FULL, SaveNotQueued.FAULT)
        assertFalse(reason in misleading, "refused as $reason, whose sentence says something else happened")
        // The page says the reason through its own key of the shared copy (the wording owner's words, or awaiting them).
        val key = IosExtensionWords.key(reason)
        assertFalse(key in misleading.map { IosExtensionWords.key(it) }, "the page would say another reason's sentence: $key")
    }

    @Test
    fun aSaveFromADomainOrAWebAddressIsSavedAsToday() {
        for ((site, host) in listOf(domain("shop.example.com") to "shop.example.com", url("https://shop.example.com/login") to "shop.example.com")) {
            val bed = AutofillSitesRig.SaveBed()
            bed.tick()
            assertNull(AutofillSitesSeam.queueSave(bed.ext, site, null, USER, "pwshop"), "$site: not queued")
            bed.read()
            assertEquals(listOf(host), bed.content.state.appliedSaves.map { it.host }, "$site: not saved by itself as today")
            val saved = bed.content.fillLogins(listOf("https://$host/")).filter { it.matches }
            assertEquals(1, saved.size, "$site: the new login is offered on its own site")
            assertEquals("pwshop", bed.content.fillCredentialUnrecorded(saved.single().itemId)?.password, "$site: the saved password")
        }
    }

    @Test
    fun rigCheckTheBedsAreWhatTheTestsSayTheyAre() {
        val open = AutofillSitesRig.OpenFill()
        assertEquals(AutofillSitesRig.ALL.size, AutofillSitesSeam.logins(open.ext, emptyList()).size, "rig: every login is in the open fill")
        assertEquals(ACME.password, open.ext.credential(ACME.id)?.password, "rig: a login releases its password")
        assertNotNull(open.ext.oneTimeCode(ACME.id), "rig: a login with a seed gives a code")
        val bed = AutofillSitesRig.SaveBed()
        val id = bed.seed("Acme Bank", "https://acme.bank/", "pwacme")
        assertEquals("pwacme", bed.content.revealSecret(id, SecretField.PASSWORD), "rig: the seeded login")
        if (bed.queue.entries().isNotEmpty()) fail("rig: the queue starts empty")
    }
}
