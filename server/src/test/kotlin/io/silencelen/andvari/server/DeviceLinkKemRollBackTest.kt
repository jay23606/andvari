package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import io.silencelen.andvari.server.DeviceLinkHybridServerSeam as S
import io.silencelen.andvari.server.DeviceLinkKemCatchUpSeam as K

/**
 * The claim's nKem is kept in a table of its own, `device_link_kems` (seam [DeviceLinkKemCatchUpSeam.KEM_TABLE]), never in a
 * new column of `device_links`, so that the server one version back starts on a database this change has run on: a
 * roll-back of the server stays possible (spec 02 section 5.1).
 *
 * **The version before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the key
 * table's statement, and the first test holds the derived schema to exactly that one statement dropped. Its start-up step
 * is [BaselineCatchUp.differences] against that schema, the same code this build runs: it takes a database as it is
 * exactly when that list is empty, and does not look at tables it does not name. What it writes is done here in SQL,
 * statement for statement as its device-link routes run them, none of it touching the key table (its audit row and its
 * notification touch neither table and are left out). That the start-up check is the one both builds shipped is held by
 * `RollBackCheckSourceTest`, which pins the source of `BaselineCatchUp.kt`; this test relies on it. The real previous
 * build is run once in a release rehearsal, outside these tests.
 *
 * - On a database this change ran on (one link claimed, one approved, each with its key row), the version before finds no
 *   difference. It cancels the approved link (one delete, the key table unknown to it, foreign keys on: nothing blocks
 *   it), then starts a new link and takes its claim, as its routes do. It still takes the database, and `device_links` is
 *   exactly the table it knows, column for column and in its constraints.
 * - Back on this change, the start adds nothing and finds its own layout. The key row the version before left behind is
 *   never served: the cancelled link is unknown, and the new link, claimed with no key row, is served no nKem, before
 *   and after the janitor. One janitor sweep removes the left row and keeps the live link's, whose key is still served.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class DeviceLinkKemRollBackTest {
    private val post = HttpMethod.Post
    private val crypto = TestKit.crypto
    private fun b32() = Bytes.toB64(crypto.randomBytes(32))
    private fun id() = Bytes.toB64(crypto.randomBytes(16))
    private fun kem(): String = Bytes.toB64(crypto.randomBytes(1_184))
    private val name = Grammar.nameOf("Pixel 9")!!

    private val mentionsKemTable = Regex("""\b${Regex.escape(K.KEM_TABLE)}\b""")

    /** The version before: this build's schema without the key table's statement(s). */
    private val versionBefore: List<String> = Db.SCHEMA.filterNot { mentionsKemTable.containsMatchIn(it) }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path").also {
        it.createStatement().use { st -> st.execute("PRAGMA foreign_keys=ON") }
    }

    /** Every row of the key table: link id to nKem. */
    private fun kemRows(c: Connection): Map<String, String> =
        c.queryAll("SELECT ${K.KEM_KEY_COLUMN}, ${K.KEM_COLUMN} FROM ${K.KEM_TABLE}") { it.getString(1) to it.getString(2) }.toMap()

    /** Every `device_links` row, column name to value, by link id. */
    private fun linkRows(c: Connection): Map<String, Map<String, String?>> =
        c.queryAll("SELECT * FROM device_links") { rs -> (1..rs.metaData.columnCount).associate { rs.metaData.getColumnName(it) to rs.getString(it) } }
            .associateBy { it.getValue("linkId")!! }

    /** `device_links` as stored is exactly the table the version before defines: column for column, and its constraints. */
    private fun assertDeviceLinksIsTheShapeTheVersionBeforeKnows(c: Connection) {
        val known = BaselineCatchUp.tablesOf(versionBefore).single { it.name == "device_links" }
        val stored = assertNotNull(c.queryOne("SELECT sql FROM sqlite_master WHERE type='table' AND name='device_links'") { it.getString(1) })
        val have = BaselineCatchUp.parse("device_links", stored)
        assertEquals(known.columns, have.columns, "device_links, column for column, as the version before defines it")
        assertEquals(known.constraints, have.constraints, "device_links' table constraints, as the version before defines them")
    }

    private fun claimJson(kem: String): String =
        """{"nPub":"${b32()}","${S.CLAIM_KEM_FIELD}":"$kem","name":"$name","platform":"android","commitN":"${"c".repeat(64)}","mac":"${b32()}"}"""

    private suspend fun claimedLink(c: HttpClient, clock: MutableClock, e: Me, k: String): String {
        val linkId = id()
        assertEquals(201, c.call(post, "/api/v1/device-links", """{"linkId":"$linkId","expiresAt":${clock.now() + 300_000}}""", e.token).status.value)
        val r = c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(k))
        assertEquals(200, r.status.value, r.bodyAsText())
        return linkId
    }

    /** The nKem E's view serves for [linkId]: null when the view has no claim, or a claim with no nKem (absent or null). */
    private fun servedKem(view: String): String? {
        val claim = Json.parseToJsonElement(view).jsonObject["claim"] as? JsonObject ?: return null
        val k = claim[S.CLAIM_KEM_FIELD]
        return if (k == null || k is JsonNull) null else k.jsonPrimitive.content
    }

    @Test
    fun theVersionBefore_isThisSchemaWithoutTheKemTable() {
        val dropped = Db.SCHEMA.filter { it !in versionBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(listOf("CREATE TABLE ${K.KEM_TABLE}"), dropped, "exactly the key table's statement is dropped, and it has no index of its own")
        assertFalse(versionBefore.any { mentionsKemTable.containsMatchIn(it) }, "the version before names no key table")
    }

    @Test
    fun aDatabaseThisChangeRanOn_isTakenByTheVersionBefore_andWhatThatVersionLeavesIsNeverServedAndSweptWhenThisChangeReturns() {
        val clock = MutableClock()
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        val claimedKem = kem()
        val approvedKem = kem()
        var claimed = ""
        var approved = ""
        var e: Me? = null
        var f: Me? = null
        // This change runs: one link claimed (in flight), one approved, each with its key row.
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            application { andvariModule(s) }
            val c = client
            Flow.finishSetup(c, s)
            val ee = Flow.member(c, s, "e@example.com").also { e = it }
            val ff = Flow.member(c, s, "f@example.com").also { f = it }
            claimed = claimedLink(c, clock, ee, claimedKem)
            approved = claimedLink(c, clock, ff, approvedKem)
            val proof = b32()
            assertEquals(200, c.call(post, "/api/v1/device-links/$approved/poll", """{"proof":"$proof"}""").status.value)
            assertEquals(200, c.call(post, "/api/v1/device-links/$approved/nonce", """{"nonceE":"${b32()}","proofHash":"${sha256Hex(proof)}"}""", ff.token).status.value)
            assertEquals(200, c.call(post, "/api/v1/device-links/$approved/reveal", """{"nonceN":"${b32()}","proof":"$proof"}""").status.value)
            assertEquals(200, c.proved(post, "/api/v1/device-links/$approved/approve", """{"currentAuthKey":"${ff.authKey}","outer":"${Bytes.toB64(crypto.randomBytes(6))}","inner":"${Bytes.toB64(crypto.randomBytes(48))}","approveMac":"${b32()}"}""", ff.token).status.value)
            s.db.close()
        }

        // The version before, on the database this change ran on.
        val fresh = id()
        raw(path).use { c ->
            val ran = kemRows(c)
            assertEquals(mapOf(claimed to claimedKem, approved to approvedKem), ran, "the positive signal: both links have their key rows")
            assertEquals(mapOf(claimed to "claimed", approved to "approved"), linkRows(c).mapValues { it.value["state"] })
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before takes a database this change ran on")
            assertDeviceLinksIsTheShapeTheVersionBeforeKnows(c)

            val now = clock.now()
            // As the version before writes. Its cancel of the approved link: a read of the link's account, then one delete.
            val (userId, deviceId) = assertNotNull(c.queryOne("SELECT userId, deviceId FROM device_links WHERE linkId=?", approved) { it.getString(1) to it.getString(2) })
            assertEquals(1, c.exec("DELETE FROM device_links WHERE linkId=?", approved), "nothing blocks its delete")
            // Its start of a new link of the same account: the id is free, the account's other links go, the new one is open.
            assertEquals(null, c.queryOne("SELECT 1 FROM device_links WHERE linkId=?", fresh) { 1 })
            c.exec("DELETE FROM device_links WHERE userId=?", userId)
            c.exec(
                "INSERT INTO device_links(linkId,userId,deviceId,state,expiresAt,createdAt) VALUES(?,?,?,'open',?,?)",
                fresh, userId, deviceId, now + DeviceLinks.STATE_TTL_MS, now,
            )
            // Its claim of that link, from a new device that sends a key it does not know.
            assertEquals(
                1,
                c.exec(
                    "UPDATE device_links SET state='claimed', nPub=?, claimName=?, claimPlatform=?, commitN=?, claimMac=?, claimedAt=? WHERE linkId=? AND state='open'",
                    b32(), name, "android", "c".repeat(64), b32(), now, fresh,
                ),
            )

            assertEquals(ran, kemRows(c), "the version before touched no key row: the approved link's row is left behind")
            assertEquals(mapOf(claimed to "claimed", fresh to "claimed"), linkRows(c).mapValues { it.value["state"] })
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before still takes the database after its writes")
            assertDeviceLinksIsTheShapeTheVersionBeforeKnows(c)
        }

        // Back on this change.
        val ee = e!!
        val ff = f!!
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            assertEquals(emptyList(), s.db.addedAtStart, "this change takes the database back, adding nothing")
            assertEquals(emptyList(), s.db.read { c -> BaselineCatchUp.differences(c) }, "this change finds its own layout")
            application { andvariModule(s) }
            val c = client

            // The left row is never served: the cancelled link is unknown, the new link (claimed, no key row) has no nKem.
            assertEquals(404, c.call(HttpMethod.Get, "/api/v1/device-links/$approved", token = ff.token).status.value, "the cancelled link is not served")
            val before = c.call(HttpMethod.Get, "/api/v1/device-links/$fresh", token = ff.token)
            assertEquals(200, before.status.value, before.bodyAsText())
            val beforeBody = before.bodyAsText()
            assertNotNull(Json.parseToJsonElement(beforeBody).jsonObject["claim"] as? JsonObject, "the positive signal: the new link is served with its claim")
            assertEquals(null, servedKem(beforeBody), "a link claimed with no key row is served no nKem")
            assertFalse(beforeBody.contains(approvedKem), "the left row's key is in no part of the view")

            // One janitor sweep removes the row the version before left behind and keeps the live link's.
            Janitor(s).sweep()
            assertEquals(mapOf(claimed to claimedKem), s.db.read { db -> kemRows(db) }, "the left row goes, the live link's stays")
            val after = c.call(HttpMethod.Get, "/api/v1/device-links/$fresh", token = ff.token).bodyAsText()
            assertEquals(null, servedKem(after), "after the sweep, still no nKem for the new link")
            assertFalse(after.contains(approvedKem))
            assertEquals(claimedKem, servedKem(c.call(HttpMethod.Get, "/api/v1/device-links/$claimed", token = ee.token).bodyAsText()), "the live link's key is served as before")
            s.db.close()
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before takes the database again")
            assertDeviceLinksIsTheShapeTheVersionBeforeKnows(c)
        }
    }
}
