package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.WireJson
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery request's ML-KEM key is kept in a table of its own, `recovery_request_kems` (spec 02 sections 5 and 5.1,
 * spec 03 section 18.1): written with the request in one step, decoys too; a refused request writes no row; every
 * delete of a request deletes its key row first, in the same step; the janitor sweeps a key row whose request is gone;
 * read by a join, so a request with no key row has no rKem, is listed with rKem null, and cannot be answered.
 *
 * **The version before** is the server as it stood just before the table: `Db.SCHEMA` without the key table's statement
 * (the first case holds that), and its start-up check is [BaselineCatchUp.differences] against that schema, the same
 * code this build runs. What it writes is done here in SQL, as its routes and janitor run it, never touching the key table.
 */
class RecoveryRequestKemTest {
    private val post = HttpMethod.Post
    private val crypto = TestKit.crypto
    private fun b32() = Bytes.toB64(crypto.randomBytes(32))
    private val versionBefore: List<String> = Db.SCHEMA.filterNot { Assisted.KEM_TABLE in it }

    private fun body(email: String, rKem: String? = TestKit.rKem(), raw: String? = null) =
        """{"email":"$email","rPub":"${b32()}",""" + (raw ?: rKem?.let { "\"rKem\":\"$it\"," } ?: "") +
            """"pollHash":"${sha256Hex(crypto.randomBytes(32))}","platform":"android"}"""

    private fun kems(s: Services): Map<String, String> =
        s.db.read { c -> c.queryAll("SELECT requestId, rKem FROM ${Assisted.KEM_TABLE}") { it.getString(1) to it.getString(2) }.toMap() }

    private fun requests(s: Services): Set<String> = s.db.read { c -> c.queryAll("SELECT requestId FROM recovery_requests") { it.getString(1) }.toSet() }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path").also {
        it.createStatement().use { st -> st.execute("PRAGMA foreign_keys=ON") }
    }

    @Test
    fun theVersionBefore_isThisSchemaWithoutTheKemTable_andTheTableIsTheLastOne() {
        val dropped = Db.SCHEMA.filter { it !in versionBefore }
        assertEquals(listOf("CREATE TABLE recovery_request_kems(requestId TEXT PRIMARY KEY, rKem TEXT NOT NULL)"), dropped)
        assertEquals(listOf("recovery_request_kems", "identity_steps"), BaselineCatchUp.tablesOf(Db.SCHEMA).takeLast(2).map { it.name }, "the last tables the start-up step creates: this one, then the identity steps' table added after it")
    }

    @Test
    fun aBadRKem_isRefusedBeforeAnyRow_andAGoodOneIsKeptWithTheRequest_decoysToo() = testApplication {
        val s = TestKit.services(TestKit.config(recoveryKey = TestKit.Identity().curvePub))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val good = TestKit.rKem()
        val notMod = Bytes.toB64(ByteArray(1_184) { -1 })
        for ((what, raw) in listOf(
            "rKem null" to "\"rKem\":null,", "rKem a number" to "\"rKem\":7,", "rKem of 1,183 bytes" to "\"rKem\":\"${Bytes.toB64(Bytes.fromB64(good).copyOf(1_183))}\",",
            "rKem padded" to "\"rKem\":\"$good=\",", "rKem failing the modulus check" to "\"rKem\":\"$notMod\",",
        )) {
            val r = s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body("nobody@example.com", raw = raw)) }
            assertEquals(400, r.status.value, what)
            assertTrue("bad_r_kem" in r.bodyAsText(), "$what: ${r.bodyAsText()}")
        }
        assertEquals(400, s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body("nobody@example.com", rKem = null)) }.status.value, "rKem absent")
        assertEquals(emptySet(), requests(s), "a refused request writes no request row")
        assertEquals(emptyMap(), kems(s), "and no key row")
        val r = s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body("nobody@example.com", rKem = good)) }
        assertEquals(202, r.status.value, r.bodyAsText())
        val id = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), r.bodyAsText()).requestId
        assertEquals(mapOf(id to good), kems(s), "the decoy's key row, written with its request")
        assertEquals(good, s.db.read { c2 -> Assisted.row(c2, id)!!.rKem })
    }

    @Test
    fun everyDeleteOfARequestDeletesItsKeyRow_andTheJanitorSweepsALeftRow() = testApplication {
        val key = TestKit.Identity().curvePub
        val clock = MutableClock()
        val s = TestKit.services(TestKit.config(recoveryKey = key), clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Me("ann@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        val mine = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body(me.email)) }.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" }.third)
        assertEquals(200, c.call(post, "/api/v1/recovery/requests/$mine/verify", """{"code":"$code"}""").status.value)
        val decoy = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body("nobody@example.com")) }.bodyAsText()).requestId
        assertEquals(setOf(mine, decoy), kems(s).keys)
        // The account's deletion deletes its verified request and that request's key row in one step; the decoy keeps its own.
        s.db.tx { tx -> AccountDeletion.deleteRows(s, tx, me.userId, me.deviceId, null, clock.now()) }
        assertEquals(setOf(decoy), requests(s))
        assertEquals(setOf(decoy), kems(s).keys)
        // A key row whose request a server of the version before deleted: one janitor pass removes it, keeps the live one.
        s.db.tx { tx -> tx.exec("INSERT INTO ${Assisted.KEM_TABLE}(requestId, rKem) VALUES('left', ?)", TestKit.rKem()) }
        Janitor(s).sweep()
        assertEquals(setOf(decoy), kems(s).keys, "the left row swept, the live request's kept")
        // The decoy's expiry: the prune deletes it with its key row (the purge time moves at most two days a sweep).
        clock.advance(2 * Clock.DAY_MS)
        for (i in 0 until 3) Janitor(s).sweep()
        assertEquals(emptySet(), requests(s))
        assertEquals(emptyMap(), kems(s))
    }

    @Test
    fun aRequestWithNoKeyRow_isListedWithRKemNull_andCannotBeAnswered() = testApplication {
        val key = TestKit.Identity().curvePub
        val clock = MutableClock()
        val s = TestKit.services(TestKit.config(recoveryKey = key), clock)
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("ann@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        val rKem = TestKit.rKem()
        val created = s.limiter.clear().let { c.call(post, "/api/v1/recovery/requests", body(me.email, rKem = rKem)) }
        val id = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), created.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" }.third)
        assertEquals(200, c.call(post, "/api/v1/recovery/requests/$id/verify", """{"code":"$code"}""").status.value)
        clock.advance(Assisted.HOLD_MS)
        val token = RecoveryCopyServerSeam.fresh(s, op)
        val listed = c.call(HttpMethod.Get, "/api/v1/admin/recovery-requests", token = token).bodyAsText()
        assertTrue(""""rKem":"$rKem"""" in listed, listed)
        // As a request made before the table: no key row.
        s.db.tx { tx -> tx.exec("DELETE FROM ${Assisted.KEM_TABLE} WHERE requestId=?", id) }
        val listedBefore = c.call(HttpMethod.Get, "/api/v1/admin/recovery-requests", token = RecoveryCopyServerSeam.fresh(s, op)).bodyAsText()
        assertTrue(""""rKem":null""" in listedBefore && """"requestId":"$id"""" in listedBefore, listedBefore)
        val rPub = s.db.read { c2 -> Assisted.row(c2, id)!!.rPub }
        val sealed = Bytes.toB64(crypto.randomBytes(Assisted.answerBytes(me.email)))
        val r = RecoveryCopyServerSeam.reauthed(
            c, post, "/api/v1/admin/recovery-requests/$id/fulfil",
            """{"sealed":"$sealed","requestKey":"$rPub","commitHash":"${"a".repeat(64)}","currentAuthKey":"${op.authKey}"}""",
            RecoveryCopyServerSeam.fresh(s, op),
        )
        assertEquals(409, r.status.value, r.bodyAsText())
        assertTrue("request_state" in r.bodyAsText(), r.bodyAsText())
        assertNull(s.db.read { c2 -> Assisted.row(c2, id)!!.sealed }, "nothing stored")
    }

    @Test
    fun aDatabaseThisChangeRanOn_isTakenByTheVersionBefore_andWhatItLeavesIsSweptWhenThisChangeReturns() {
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var kept = ""
        var gone = ""
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir, recoveryKey = TestKit.Identity().curvePub))
            application { andvariModule(s) }
            Flow.finishSetup(client, s)
            suspend fun open() = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), s.limiter.clear().let { client.call(post, "/api/v1/recovery/requests", body("nobody@example.com")) }.bodyAsText()).requestId
            kept = open()
            gone = open()
            s.db.close()
        }
        // The version before: it takes the database, deletes a request as its janitor does (foreign keys on, nothing
        // blocks it), and stores a new one in its own form, with no key row.
        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before takes a database this change ran on")
            c.exec("DELETE FROM recovery_requests WHERE requestId=?", gone)
            c.exec(
                "INSERT INTO recovery_requests(requestId,userId,emailHash,rPub,pollHash,platform,codeMac,codeExpiresAt,attempts,state,createdAt) VALUES('old',NULL,'h',?,?,'android',NULL,1,0,'unverified',1)",
                b32(), "a".repeat(64),
            )
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "and still takes it after its writes")
        }
        // Back on this change: the start adds nothing; the request it stored has no rKem; one janitor pass sweeps the left row.
        Db(path, durable = false).use { db -> assertEquals(emptyList(), db.addedAtStart) }
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir, recoveryKey = TestKit.Identity().curvePub))
            application { andvariModule(s) }
            assertNull(s.db.read { c -> Assisted.row(c, "old")!!.rKem }, "a request of the version before reads rKem null")
            assertTrue(gone in kems(s).keys)
            Janitor(s).sweep()
            assertEquals(setOf(kept), kems(s).keys, "the left row swept, the live request's kept")
            assertFalse(s.db.read { c -> BaselineCatchUp.differences(c) }.isNotEmpty())
            s.db.close()
        }
        raw(path).use { c -> assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before takes it again") }
    }
}
