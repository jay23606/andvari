package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.silencelen.andvari.server.DeviceLinkHybridServerSeam as S
import io.silencelen.andvari.server.DeviceLinkKemCatchUpSeam as K

/**
 * Where the server keeps the claim's nKem (spec 02 section 5.1, the rule at `Db.SCHEMA`): a table of its own, never a new
 * column of `device_links`, because the server one version back refuses a column it does not know on a table it knows. The
 * start-up step creates the table on an older database, so that database is caught up at start and never refused. The
 * baseline's marker does not move.
 *
 * - `Db.BASELINE` and `Db.EARLIER_BASELINES` are byte for byte what they were before the change: their values and their
 *   declarations in Db.kt, against SHA-256 constants taken at the base the change starts from.
 * - An older database (every table as now, without the new table) that holds a link claimed before the change starts: the
 *   step creates exactly the new table and its key, and says so; the table has two columns (the link's id as its key, the
 *   key text NOT NULL with no default), no reference to another table, no index but its key's; `device_links` is column for
 *   column, and row for row, what it was; nothing else differs from the baseline; a second start adds nothing; the marker
 *   is the same.
 * - The link claimed before the change has no row in the new table, and served after the start its claim reaches the
 *   existing device with no nKem (the member absent or null), never an empty text or a key the server made up: the existing
 *   device then ends the link as one made before the update.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class DeviceLinkKemCatchUpTest {
    private val post = HttpMethod.Post
    private val crypto = TestKit.crypto
    private val newDeviceIp = "198.51.100.46"
    private fun b32() = Bytes.toB64(crypto.randomBytes(32))
    private val kemText: String = Bytes.toB64(crypto.randomBytes(1_184))

    private fun hexOf(vararg groups: String): String = groups.joinToString("")

    /** SHA-256 of the two declarations' text in Db.kt, each line trimmed, joined by a newline, at the base. */
    private val declarationsSha256 = hexOf(
        "d04d", "7a60", "152d", "eb2b", "e6d1", "dea7", "4408", "5329", "6173", "fc01", "9517", "545b", "fcb2", "9907", "eea6", "56a6",
    )

    /** SHA-256 of the value of `Db.BASELINE` at the base. */
    private val baselineSha256 = hexOf(
        "82ae", "285b", "51af", "5c06", "807d", "fa21", "d3af", "0c0e", "8a29", "7d15", "d4e2", "6f8d", "700a", "f470", "6416", "35ce",
    )

    /** SHA-256 of the values of `Db.EARLIER_BASELINES`, sorted and joined by a newline, at the base. */
    private val earlierSha256 = hexOf(
        "e3b0", "c442", "98fc", "1c14", "9afb", "f4c8", "996f", "b924", "27ae", "41e4", "649b", "934c", "a495", "991b", "7852", "b855",
    )

    /** The columns `device_links` had at the base, before the change: it keeps exactly these. */
    private val olderColumns = setOf(
        "linkId", "userId", "deviceId", "state", "expiresAt", "nPub", "claimName", "claimPlatform", "commitN", "claimMac", "nonceE",
        "nonceN", "proofHash", "outer", "inner", "approveMac", "approvedBy", "createdAt", "claimedAt", "revealedAt", "approvedAt",
    )

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** What SQLite reads as each column of [table], in order: name to (type, notnull, default, pk). */
    private fun columnsOf(c: Connection, table: String): List<Pair<String, List<String?>>> =
        c.queryAll("PRAGMA table_info($table)") { rs ->
            rs.getString("name") to listOf(rs.getString("type"), rs.getString("notnull"), rs.getString("dflt_value"), rs.getString("pk"))
        }

    /** Every schema object of the database: (type, name, table it belongs to, its CREATE text or null). */
    private fun objects(c: Connection): Set<List<String?>> =
        c.queryAll("SELECT type, name, tbl_name, sql FROM sqlite_master") { rs -> listOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)) }.toSet()

    /** Every row of `device_links` as column to text, in linkId order. */
    private fun linkRows(c: Connection): List<Map<String, String?>> =
        c.queryAll("SELECT * FROM device_links ORDER BY linkId") { rs ->
            val md = rs.metaData
            (1..md.columnCount).associate { md.getColumnName(it) to rs.getString(it) }
        }

    private fun marker(c: Connection): String? = c.queryOne("SELECT value FROM meta WHERE key='baseline'") { it.getString(1) }

    private fun claimJson(kem: String): String =
        """{"nPub":"${b32()}","${S.CLAIM_KEM_FIELD}":"$kem","name":"${Grammar.nameOf("Pixel 9")!!}","platform":"android","commitN":"${"c".repeat(64)}","mac":"${b32()}"}"""

    private suspend fun create(c: HttpClient, clock: MutableClock, e: Me): String {
        val linkId = Bytes.toB64(crypto.randomBytes(16))
        assertEquals(201, c.call(post, "/api/v1/device-links", """{"linkId":"$linkId","expiresAt":${clock.now() + 300_000}}""", e.token).status.value)
        return linkId
    }

    @Test
    fun theBaselinesMarkers_areByteUnchanged() {
        assertEquals(baselineSha256, sha256Hex(Db.BASELINE), "Db.BASELINE's value")
        assertEquals(earlierSha256, sha256Hex(Db.EARLIER_BASELINES.sorted().joinToString("\n")), "Db.EARLIER_BASELINES' values")
        val source = listOf("src/main/kotlin/io/silencelen/andvari/server/Db.kt", "server/src/main/kotlin/io/silencelen/andvari/server/Db.kt")
            .map { File(it) }.first { it.isFile }.readText()
        val declarations = source.lines()
            .filter { Regex("""^\s*const val BASELINE = """).containsMatchIn(it) || Regex("""^\s*val EARLIER_BASELINES: """).containsMatchIn(it) }
            .map { it.trim() }
        assertEquals(2, declarations.size, "each marker is declared once, on one line: $declarations")
        assertEquals(declarationsSha256, sha256Hex(declarations.joinToString("\n")), "the two declarations in Db.kt: $declarations")
    }

    @Test
    fun anOlderDatabase_gainsExactlyTheKemTableAtStart_deviceLinksIsUnchanged_andAnInFlightClaimIsServedWithNoKem() {
        val table = K.KEM_TABLE
        assertFalse(table == "device_links", "the key has a table of its own")
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var e: Me? = null
        var linkId = ""
        // A current server takes a claim (with nKem) on a link of a member's device: the link is in flight.
        testApplication {
            val clock = MutableClock()
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            application { andvariModule(s) }
            val c = client
            Flow.finishSetup(c, s)
            val me = Flow.member(c, s, "e@example.com")
            linkId = create(c, clock, me)
            assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kemText), ip = newDeviceIp).status.value)
            e = me
            s.db.close()
        }
        // The positive signal: the baseline has the table, holding the claim's nKem under the link's id, and device_links has
        // exactly the columns it had before the change. Then the same database is made older: the table dropped, as a server
        // before the change had the database; device_links and its rows are left as they are.
        val before = raw(path).use { c ->
            assertEquals(
                mapOf(linkId to kemText),
                c.queryAll("SELECT ${K.KEM_KEY_COLUMN}, ${K.KEM_COLUMN} FROM $table") { it.getString(1) to it.getString(2) }.toMap(),
                "the claim's nKem is kept in $table under the link's id",
            )
            assertEquals(olderColumns, columnsOf(c, "device_links").map { it.first }.toSet(), "device_links has exactly the columns it had before the change")
            assertEquals(Db.BASELINE, marker(c))
            c.createStatement().use { it.execute("DROP TABLE $table") }
            assertEquals(listOf("table $table is missing"), BaselineCatchUp.differences(c), "the older database lacks only the table")
            Snapshot(objects(c), columnsOf(c, "device_links"), linkRows(c))
        }
        assertEquals(1, before.rows.size)
        assertEquals("claimed", before.rows.single()["state"])
        assertTrue(before.objects.none { it[2] == table }, "nothing of the table is left in the older database")

        // The start brings it up: exactly the table is created, and the marker stays.
        Db(path, durable = false).use { db -> assertEquals(listOf("created table $table"), db.addedAtStart, "the step says what it did, and nothing else") }
        raw(path).use { c ->
            val added = objects(c) - before.objects
            assertEquals(before.objects, objects(c) - added, "nothing that was there is changed or gone")
            val tableRow = added.singleOrNull { it[0] == "table" }
            assertEquals(listOf("table", table, table), tableRow?.take(3), "the one table added is $table: $added")
            for (o in added - setOf(tableRow!!)) {
                assertEquals(listOf("index", table), listOf(o[0], o[2]), "every other object added is an index of $table: $o")
                assertEquals(null, o[3], "and it is the key's own index, not one of a CREATE INDEX: $o")
            }
            assertEquals(
                listOf(K.KEM_KEY_COLUMN to K.KEM_KEY_TYPE, K.KEM_COLUMN to K.KEM_COLUMN_TYPE),
                columnsOf(c, table).map { it.first to it.second[0] },
                "the table has exactly the key and the nKem column, in that order",
            )
            val (key, kem) = columnsOf(c, table).let { cols -> cols.single { it.first == K.KEM_KEY_COLUMN }.second to cols.single { it.first == K.KEM_COLUMN }.second }
            assertEquals("1", key[3], "the link's id is the table's key")
            assertEquals(listOf("1", null, "0"), kem.drop(1), "nKem is NOT NULL, with no default, and not part of the key")
            assertEquals(0L, c.count("SELECT COUNT(*) FROM pragma_foreign_key_list('$table')"), "the table refers to no other table")
            val indexes = c.queryAll("PRAGMA index_list($table)") { rs -> rs.getString("origin") to rs.getString("unique") }
            assertEquals(listOf("pk" to "1"), indexes, "its one index is its key's, unique")
            assertEquals(before.deviceLinksColumns, columnsOf(c, "device_links"), "device_links is column for column what it was")
            assertEquals(before.rows, linkRows(c), "every value the rows had is kept")
            assertEquals(0L, c.count("SELECT COUNT(*) FROM $table"), "a link claimed before the change has no row in $table")
            assertEquals(emptyList(), BaselineCatchUp.differences(c), "nothing else differs from the baseline")
            assertEquals(Db.BASELINE, marker(c), "the marker did not move")
        }
        // A second start adds nothing.
        Db(path, durable = false).use { db -> assertEquals(emptyList(), db.addedAtStart) }
        // Served as it is: the existing device's view of the in-flight link carries the claim with no nKem.
        testApplication {
            val clock = MutableClock()
            val s = TestKit.services(TestKit.config(dir = dir), clock)
            application { andvariModule(s) }
            val res = client.call(HttpMethod.Get, "/api/v1/device-links/$linkId", token = e!!.token)
            assertEquals(200, res.status.value, "the row is served, not refused")
            val claim = Json.parseToJsonElement(res.bodyAsText()).jsonObject.getValue("claim").jsonObject
            val kem = claim[S.CLAIM_KEM_FIELD]
            assertTrue(kem == null || kem is JsonNull, "no nKem is served for a link that has none, never an empty or made-up key: $kem")
            assertEquals(before.rows.single()["nPub"], claim.getValue("nPub").jsonPrimitive.content, "the claim is the row's")
            assertEquals(0L, s.db.read { c -> c.count("SELECT COUNT(*) FROM $table") }, "serving it made no row")
            assertEquals(Db.BASELINE, s.db.read { c -> marker(c) })
            s.db.close()
        }
    }

    private class Snapshot(val objects: Set<List<String?>>, val deviceLinksColumns: List<Pair<String, List<String?>>>, val rows: List<Map<String, String?>>)
}
