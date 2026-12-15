package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.WireJson
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Spec 04 §3: the server's start returns a request answered with an answer of the old form to waiting for the operator
 * and drops that stored answer (spec 02 §5.1), then flushes and truncates the write-ahead file, so the dropped answer
 * can be carved from neither the live database file nor its write-ahead file. The last check reads the files with the
 * database still open, and the test makes no checkpoint of its own after the start: closing the last connection would
 * make one. The controls find the answer before the start, and after it the request returned and a text it keeps.
 */
class OldFormAnswerStartWalTest {
    private fun b32() = Bytes.toB64(TestKit.crypto.randomBytes(32))

    /** The live files of the database at [path] that hold [text]: a byte search, one byte per character. */
    private fun whereFound(path: String, text: String): List<String> =
        listOf(File(path), File("$path-wal"))
            .filter { it.isFile && String(it.readBytes(), Charsets.ISO_8859_1).contains(text) }
            .map { it.name }

    @Test
    fun afterTheStartDropsAnOldFormAnswerNeitherFileHoldsIt() {
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        val rPub = b32()
        var requestId = ""
        // A current server writes an operator, an operator-posture member and one request for the member.
        testApplication {
            val s = TestKit.services(TestKit.config(dir = dir, recoveryKey = TestKit.Identity().curvePub))
            application { andvariModule(s) }
            Flow.finishSetup(client, s)
            val me = Me("pat@example.com")
            Flow.register(client, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, s.config.recoveryFingerprint))
            val body = """{"email":"${me.email}","rPub":"$rPub","rKem":"${TestKit.rKem()}","pollHash":"${sha256Hex(TestKit.crypto.randomBytes(32))}","platform":"android"}"""
            requestId = WireJson.json.decodeFromString(
                RecoveryRequestCreated.serializer(), client.call(HttpMethod.Post, "/api/v1/recovery/requests", body).bodyAsText(),
            ).requestId
            s.db.close()
        }
        // As an older server left it: verified, its hold over, and answered with an answer of the old form (no commit hash).
        val start = MutableClock().ms
        val answer = Bytes.toB64(TestKit.crypto.randomBytes(300))
        DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
            val n = c.exec(
                "UPDATE recovery_requests SET state='fulfilled', codeMac=NULL, verifiedAt=?, holdEndsAt=?, sealed=?, commitHash=NULL WHERE requestId=?",
                start - Assisted.HOLD_MS - 1_000, start - 1_000, answer, requestId,
            )
            assertEquals(1, n, "the request is answered in the old form")
        }
        assertTrue(whereFound(path, answer).isNotEmpty(), "control: the old-form answer is in the files before the start")
        Db(path, durable = false).use { db ->
            assertEquals(
                listOf("returned 1 answered recovery request of the old form to waiting for the operator, the stored answer dropped"),
                db.addedAtStart,
                "control: the start returned the request",
            )
            val row = db.read { c ->
                c.queryOne("SELECT state, sealed FROM recovery_requests WHERE requestId=?", requestId) { listOf(it.getString(1), it.getString(2)) }
            }
            assertEquals(listOf("verified", null), row, "control: the request waits for the operator again, its answer dropped")
            assertTrue(whereFound(path, rPub).isNotEmpty(), "control: a text the start keeps is found after it")
            assertEquals(
                emptyList(), whereFound(path, answer),
                "the old-form answer is left in the live files after the start: ${whereFound(path, answer).joinToString()}",
            )
        }
    }
}
