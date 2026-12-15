package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.silencelen.andvari.server.DeviceLinkHybridServerSeam as S
import io.silencelen.andvari.server.DeviceLinkKemCatchUpSeam as K

/**
 * The claim's nKem lives in a table of its own (spec 02 section 5.1), so the server keeps it in step with `device_links`
 * itself: a row of the key table exists exactly while its link is claimed with a key.
 *
 * - A claim the server takes stores its nKem under the link's id, byte for byte. A claim it refuses stores nothing: a
 *   malformed nKem (`400`), a link id it does not know (`404`), a link past its time (`410`), one call too many from the
 *   address (`429`), and a second claim on a claimed link, with another nKem (`409 link_claimed`), which leaves the first
 *   row as it was and the first key served.
 * - Every way a link ends removes its key row with it: a cancel, a new link of the account, the pickup, a revoke of the
 *   device that made the link, the account's deletion, and the janitor's expiry.
 * - A key row whose link is gone (a server one version back deletes links without knowing the table) is never served: a
 *   link made later under the same id is served with no nKem until its own claim, then with that claim's; and the janitor
 *   removes such rows while it keeps the rows of live links.
 * - Every server file that deletes `device_links` rows deletes their key rows too.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class DeviceLinkKemStoreTest {
    private val post = HttpMethod.Post
    private val crypto = TestKit.crypto
    private fun b32() = Bytes.toB64(crypto.randomBytes(32))
    private fun id() = Bytes.toB64(crypto.randomBytes(16))
    private fun kem(): String = Bytes.toB64(crypto.randomBytes(1_184))
    private val name = Grammar.nameOf("Pixel 9")!!

    /** An approval: the server cannot open `outer` or `inner`, so random bytes stand for them. */
    private fun approval(key: String): String =
        """{"currentAuthKey":"$key","outer":"${Bytes.toB64(crypto.randomBytes(6))}","inner":"${Bytes.toB64(crypto.randomBytes(48))}","approveMac":"${b32()}"}"""

    private fun claimJson(kem: String): String =
        """{"nPub":"${b32()}","${S.CLAIM_KEM_FIELD}":"$kem","name":"$name","platform":"android","commitN":"${"c".repeat(64)}","mac":"${b32()}"}"""

    /** Every row of the key table: link id to nKem. */
    private fun kemRows(s: Services): Map<String, String> =
        s.db.read { c -> c.queryAll("SELECT ${K.KEM_KEY_COLUMN}, ${K.KEM_COLUMN} FROM ${K.KEM_TABLE}") { it.getString(1) to it.getString(2) }.toMap() }

    private fun linkRowExists(s: Services, linkId: String): Boolean =
        s.db.read { c -> c.queryOne("SELECT 1 FROM device_links WHERE linkId=?", linkId) { true } } ?: false

    private suspend fun create(c: HttpClient, clock: MutableClock, e: Me, linkId: String = id()): String {
        val r = c.call(post, "/api/v1/device-links", """{"linkId":"$linkId","expiresAt":${clock.now() + 300_000}}""", e.token)
        assertEquals(201, r.status.value, r.bodyAsText())
        return linkId
    }

    private suspend fun view(c: HttpClient, e: Me, linkId: String): JsonObject =
        Json.parseToJsonElement(c.call(HttpMethod.Get, "/api/v1/device-links/$linkId", token = e.token).bodyAsText()).jsonObject

    /** The nKem E's view serves for [linkId]: null when the view has no claim, or a claim with no nKem (absent or null). */
    private suspend fun servedKem(c: HttpClient, e: Me, linkId: String): String? {
        val claim = view(c, e, linkId)["claim"] as? JsonObject ?: return null
        val k = claim[S.CLAIM_KEM_FIELD]
        return if (k == null || k is JsonNull) null else k.jsonPrimitive.content
    }

    /** A link of [e] claimed with a fresh nKem; the positive signal: its key row holds exactly that nKem. */
    private suspend fun claimed(c: HttpClient, s: Services, clock: MutableClock, e: Me): Pair<String, String> {
        val linkId = create(c, clock, e)
        val k = kem()
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(k)).status.value)
        assertEquals(k, kemRows(s)[linkId], "the claim stored its key row")
        return linkId to k
    }

    @Test
    fun aClaimStoresItsKemRow_andEveryClaimThatFails_leavesNone() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val e = Flow.member(c, s, "e@example.com")
        val late = Flow.member(c, s, "late@example.com")

        // A link past its time: 410, nothing stored.
        val expired = create(c, clock, late)
        clock.advance(DeviceLinks.STATE_TTL_MS + 1_000)
        val r410 = c.call(post, "/api/v1/device-links/$expired/claim", claimJson(kem()))
        assertEquals(410, r410.status.value, r410.bodyAsText())
        assertEquals(emptyMap(), kemRows(s), "a claim on a link past its time stores no key")

        val linkId = create(c, clock, e)
        // A malformed nKem: 400, nothing stored.
        val r400 = c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(Bytes.toB64(crypto.randomBytes(1_183))))
        assertEquals(400, r400.status.value, r400.bodyAsText())
        assertEquals(emptyMap(), kemRows(s), "a refused claim stores no key")
        // A link id the server does not know: 404, nothing stored.
        val unknown = id()
        val r404 = c.call(post, "/api/v1/device-links/$unknown/claim", claimJson(kem()))
        assertEquals(404, r404.status.value, r404.bodyAsText())
        assertEquals(emptyMap(), kemRows(s), "a claim on an unknown link stores no key")
        // One call too many from one address: the eleventh, a good claim, is 429 and stores nothing.
        val busy = "198.51.100.47"
        repeat(10) { i ->
            assertEquals(400, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson("short$i"), ip = busy).status.value, "call ${i + 1}")
        }
        val r429 = c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kem()), ip = busy)
        assertEquals(429, r429.status.value, r429.bodyAsText())
        assertEquals(emptyMap(), kemRows(s), "a claim refused for too many calls stores no key")
        assertEquals(null, view(c, e, linkId)["claim"]?.takeIf { it is JsonObject }, "the link is still open")

        // The claim the server takes stores its nKem under the link's id, byte for byte, and E is served exactly that.
        val first = kem()
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(first)).status.value)
        assertEquals(mapOf(linkId to first), kemRows(s), "exactly one key row, the claim's, under the link's id")
        assertEquals(first, servedKem(c, e, linkId))

        // A second claim on the claimed link, with another nKem: refused, and the first row is as it was.
        val second = kem()
        val again = c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(second))
        assertEquals(409, again.status.value, again.bodyAsText())
        assertEquals("link_claimed", again.errorCode())
        assertEquals(mapOf(linkId to first), kemRows(s), "the first claim's key row is unchanged")
        assertEquals(first, servedKem(c, e, linkId), "E is still served the first claim's key")
    }

    @Test
    fun everyWayALinkEnds_removesItsKemRow() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)

        // A cancel by E.
        val a = Flow.member(c, s, "a@example.com")
        val (cancelled, _) = claimed(c, s, clock, a)
        assertEquals(200, c.call(HttpMethod.Delete, "/api/v1/device-links/$cancelled", token = a.token).status.value)
        assertFalse(linkRowExists(s, cancelled))
        assertFalse(cancelled in kemRows(s), "a cancel removes the key row")

        // A new link of the same account replaces the claimed one.
        val b = Flow.member(c, s, "b@example.com")
        val (replaced, _) = claimed(c, s, clock, b)
        create(c, clock, b)
        assertFalse(linkRowExists(s, replaced))
        assertFalse(replaced in kemRows(s), "a link replaced by a new one loses its key row")

        // The pickup.
        val p = Flow.member(c, s, "p@example.com")
        val (picked, _) = claimed(c, s, clock, p)
        val proof = b32()
        assertEquals(200, c.call(post, "/api/v1/device-links/$picked/nonce", """{"nonceE":"${b32()}","proofHash":"${sha256Hex(proof)}"}""", p.token).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$picked/reveal", """{"nonceN":"${b32()}","proof":"$proof"}""").status.value)
        assertEquals(200, c.proved(post, "/api/v1/device-links/$picked/approve", approval(p.authKey), p.token).status.value)
        assertTrue(picked in kemRows(s), "an approved link keeps its key row until it ends")
        val pk = c.pickUp(post, "/api/v1/device-links/$picked/pickup","""{"proof":"$proof","authKey":"${p.authKey}","device":{"deviceSecret":"${b32()}"}}""")
        assertEquals(200, pk.status.value, pk.bodyAsText())
        assertFalse(linkRowExists(s, picked))
        assertFalse(picked in kemRows(s), "the pickup removes the key row")

        // A revoke, from another device of the account, of the device that made the link.
        val r = Flow.member(c, s, "r@example.com")
        val (revoked, _) = claimed(c, s, clock, r)
        val second = WireJson.json.decodeFromString(SessionResponse.serializer(), c.signIn(r.loginBody(), s).bodyAsText())
        assertEquals(200, c.proved(post, "/api/v1/account/devices/${r.deviceId}/revoke", """{"currentAuthKey":"${r.authKey}"}""", second.accessToken).status.value)
        assertFalse(linkRowExists(s, revoked))
        assertFalse(revoked in kemRows(s), "revoking the link's device removes the key row")

        // The account's deletion.
        val d = Flow.member(c, s, "d@example.com")
        val (deleted, _) = claimed(c, s, clock, d)
        val del = c.proved(post, "/api/v1/account/delete", """{"confirmEmail":"${d.email}","currentAuthKey":"${d.authKey}","leaves":[]}""", d.token)
        assertEquals(200, del.status.value, del.bodyAsText())
        assertFalse(linkRowExists(s, deleted))
        assertFalse(deleted in kemRows(s), "an account's deletion removes the key row")

        // The janitor's expiry of a claimed link past its time.
        val j = Flow.member(c, s, "j@example.com")
        val (expired, _) = claimed(c, s, clock, j)
        clock.advance(DeviceLinks.STATE_TTL_MS + 1_000)
        Janitor(s).sweep()
        assertFalse(linkRowExists(s, expired), "the janitor removed the link")
        assertFalse(expired in kemRows(s), "the janitor's expiry removes the key row")
        assertEquals(emptyMap(), kemRows(s), "no key row outlives its link")
    }

    @Test
    fun aKemRowWhoseLinkIsGone_isNeverServed_andTheJanitorRemovesIt() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val e = Flow.member(c, s, "e@example.com")
        val o = Flow.member(c, s, "o@example.com")

        // A link the version before deleted: its delete, statement for statement, does not know the key table.
        val (gone, _) = claimed(c, s, clock, e)
        s.db.tx { db -> db.exec("DELETE FROM device_links WHERE linkId=?", gone) }
        // A key row left under an id that a link takes later.
        val reused = id()
        val leftKem = kem()
        s.db.tx { db -> db.exec("INSERT INTO ${K.KEM_TABLE}(${K.KEM_KEY_COLUMN}, ${K.KEM_COLUMN}) VALUES(?,?)", reused, leftKem) }
        // A live claimed link of another account, which the janitor must keep.
        val (live, liveKem) = claimed(c, s, clock, o)
        assertEquals(setOf(gone, reused, live), kemRows(s).keys, "the positive signal: both rows without a link are there")

        assertEquals(404, c.call(HttpMethod.Get, "/api/v1/device-links/$gone", token = e.token).status.value, "the deleted link is not served")
        // A link made under the left row's id: before its claim nothing of that row is served, after it the claim's own key.
        create(c, clock, e, reused)
        val open = c.call(HttpMethod.Get, "/api/v1/device-links/$reused", token = e.token).bodyAsText()
        assertFalse(open.contains(leftKem), "the left row's key is not served for the open link")
        assertEquals(null, servedKem(c, e, reused))
        val ownKem = kem()
        assertEquals(200, c.call(post, "/api/v1/device-links/$reused/claim", claimJson(ownKem)).status.value, "the link is claimed as any other")
        assertEquals(ownKem, servedKem(c, e, reused), "the claim's own key is served, never the left row's")
        assertEquals(ownKem, kemRows(s)[reused])

        Janitor(s).sweep()
        assertEquals(mapOf(reused to ownKem, live to liveKem), kemRows(s), "the janitor removes the row whose link is gone and keeps the live links' rows")
        assertEquals(liveKem, servedKem(c, o, live))
    }

    /** Where the server deletes `device_links` rows by its own SQL, the same file deletes their key rows. */
    @Test
    fun everyServerFileThatDeletesDeviceLinks_alsoDeletesTheirKemRows() {
        val root = listOf("src/main/kotlin", "server/src/main/kotlin").map { File(it) }.first { it.isDirectory }
        val deletesLinks = Regex("""DELETE\s+FROM\s+device_links\b""", RegexOption.IGNORE_CASE)
        val deletesKems = Regex("""DELETE\s+FROM\s+${Regex.escape(K.KEM_TABLE)}\b""", RegexOption.IGNORE_CASE)
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { deletesLinks.containsMatchIn(it.readText()) }.toList()
        assertTrue(files.any { it.name == "DeviceLinks.kt" }, "the positive signal: the device-link routes are among the files found: $files")
        val missing = files.filter { !deletesKems.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList(), missing, "files that delete device_links rows and never their key rows")
    }
}
