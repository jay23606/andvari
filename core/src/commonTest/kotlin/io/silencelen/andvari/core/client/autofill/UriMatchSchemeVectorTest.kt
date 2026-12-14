package io.silencelen.andvari.core.client.autofill

import io.silencelen.andvari.core.app.content.FillRules
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Spec 02 section 3.1: only http, https (any letter case) or no scheme is a web address. A saved "iosapp://<id>",
 * "android://<hash>@<package>/" or any other scheme is not a web address and never matches a site: before this,
 * the scheme was stripped and "com.acme.app" was read as a host whose registrable domain is acme.app, so the
 * password was offered on a site the person never named. Consumes spec/test-vectors/urimatch-scheme.json, the SAME
 * file the web and extension twins grade.
 */
class UriMatchSchemeVectorTest {
    private val v: JsonObject = Json.parseToJsonElement(readVector("urimatch-scheme.json")).jsonObject

    private fun JsonObject.strOrNull(k: String) = this[k].let { if (it == null || it is JsonNull) null else it.jsonPrimitive.content }

    @Test
    fun onlyHttpHttpsOrNoSchemeIsAWebAddress() {
        val rows = v.getValue("parse").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 10, "the bed")
        for (row in rows) {
            val raw = row.getValue("savedUri").jsonPrimitive.content
            val parsed = UriMatch.parseSavedUri(raw)
            val web = row.getValue("web").jsonPrimitive.boolean
            assertEquals(web, parsed is SavedUri.Web, "web address? $raw -> $parsed")
            if (web) assertEquals(row.strOrNull("host"), (parsed as SavedUri.Web).host, "host of $raw")
        }
    }

    @Test
    fun anAddressThatIsNotAWebAddressNeverMatchesASite() {
        val rows = v.getValue("match").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 15, "the bed")
        for (row in rows) {
            val raw = row.getValue("savedUri").jsonPrimitive.content
            val target = FillTarget(row.strOrNull("webHost"), row.getValue("packageName").jsonPrimitive.content)
            val saved = UriMatch.parseSavedUri(raw)
            val actual = saved != null && UriMatch.matches(saved, target)
            assertEquals(row.getValue("expected").jsonPrimitive.boolean, actual, "match $raw @ ${target.webHost}/${target.packageName}")
            assertEquals(actual, UriMatch.matchLogins(listOf(raw), target), "matchLogins agrees for $raw")
        }
    }

    private fun login(id: String, vararg uris: String) =
        VaultItem(id, "v", 1, 0, ItemDoc(type = "login", name = id, login = LoginData(username = "anna", password = "pw", uris = uris.toList())))

    /**
     * The fill road the iPhone's AutoFill and the computer's extension reader share ([FillRules]): an app address from
     * another manager is never matched to a site, and never handed out among the login's web addresses (the iPhone
     * puts those in the system's identity store).
     */
    @Test
    fun theSharedFillRoadNeverOffersAnAppAddressOnASite() {
        val app = login("app", "iosapp://com.acme.app", "android://Jzj5T2E45Hb33D-lk_EHZVCrb7a064dEicTwrTYQYGXO99Jq==@com.acme.app/")
        val site = login("site", "https://acme.app/login")
        for (host in listOf("https://acme.app", "acme.app", "https://com.acme.app", "www.acme.app")) {
            assertFalse(FillRules.matchesAny(app.doc.login!!.uris, listOf(host)), "no app address matches $host")
            assertTrue(FillRules.matchesAny(site.doc.login!!.uris, listOf(host)), "control: the site's own address matches $host")
        }
        val offered = FillRules.logins(listOf(app, site), listOf("https://acme.app")).associateBy { it.itemId }
        assertFalse(offered.getValue("app").matches, "the app login is not offered as a match on acme.app")
        assertTrue(offered.getValue("app").uris.isEmpty(), "no app address is listed among the web addresses: ${offered.getValue("app").uris}")
        assertTrue(offered.getValue("site").matches, "control: the site login matches")
        assertEquals(listOf("https://acme.app/login"), offered.getValue("site").uris, "control: its web address is listed")
    }
}
