package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery request made before the hybrid answer: no ML-KEM request key (`rKem` null, spec 03 §18.6, spec 04 §7 step 1).
 * - The operator listing shows the earlier-request row in place of the request key and the state, and no outgoing-key line.
 * - A row whose `rKem` is not a key (not canonical, not 1,184 bytes, refused by the FIPS 203 check) fails the row's check.
 * - `operator fulfil` on a row with no `rKem` stops with the console's stop BEFORE the answer file is read or the password
 *   asked, and sends nothing.
 * - The person's device that keeps such a request stops at its pick-up with the earlier-request sentence and drops it.
 * The sentences are the approved wording, byte for byte.
 */
class RequestWithoutKemTest {
    private val crypto = createCryptoProvider()
    private fun b64(n: Int) = Bytes.toB64(crypto.randomBytes(n))
    private val rKem = Bytes.toB64(TestRecoveryKey(crypto, ByteArray(32) { 9 }).kem.publicKey)

    private val earlierRow = "Made with an earlier version of andvari: can't be answered"
    private val earlierStop = "This request was made with an earlier version of andvari and can't be answered. If the person kept operator " +
        "recovery after the move, they can make a new request; otherwise only their recovery kit can get them back in."
    private val earlierDropped = "This request for help was made with an earlier version of andvari, so it can't be finished. " +
        "It's gone from this device. To get back in, use your recovery kit."

    private fun row(email: String, kem: String?, escrowFingerprint: String? = null, requestId: String = b64(16)): JsonObject = buildJsonObject {
        put("requestId", JsonPrimitive(requestId)); put("userId", JsonPrimitive("11111111-2222-4333-8444-555555555555")); put("email", JsonPrimitive(email))
        put("accountId", JsonPrimitive("0123456789abcdef0123456789abcdef")); put("rPub", JsonPrimitive(b64(32))); put("platform", JsonPrimitive("android"))
        kem?.let { put("rKem", JsonPrimitive(it)) }
        put("createdAt", JsonPrimitive(1_700_000_000_000)); put("verifiedAt", JsonPrimitive(1_700_000_100_000)); put("holdEndsAt", JsonPrimitive(1_700_604_900_000))
        put("state", JsonPrimitive("awaiting_operator"))
        escrowFingerprint?.let { put("escrowFingerprint", JsonPrimitive(it)) }
    }

    @Test fun aRowWithoutRKemShowsTheEarlierRequestRowAndNoOutgoingKeyLine() {
        TestServer(extraSetup = TestRecoveryKey(crypto, ByteArray(32) { 7 }).setup).use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val outgoing = "ab".repeat(32)
            // Both rows name a copy sealed to another key than the card's: only the answerable one may say so.
            p.lie = mapOf(WireRoute.ADMIN_RECOVERY_REQUESTS to { _ ->
                JsonArray(listOf(row("earlier@example.org", null, outgoing), row("current@example.org", rKem, outgoing)))
            })
            val out = w.run(w.op, "operator", "recovery-requests", dial = p.address).ok()
            val lines = out.lines()
            val i = lines.indexOfFirst { it.contains("  for earlier@example.org  ") }
            val earlier = lines[i]
            assertTrue(earlier.contains("  $earlierRow  "), out)
            assertFalse(earlier.contains("request key"), "no request key to copy: $out")
            assertFalse(earlier.contains("holding") || earlier.contains("waiting for the operator") || earlier.contains("answered ("), "no state words: $out")
            assertFalse(lines.getOrNull(i + 1).orEmpty().contains("recovery sheets"), "no outgoing-key line under it: $out")
            // Control: the row with rKem lists `<rPub>.<rKem>` and its outgoing-key line.
            val j = lines.indexOfFirst { it.contains("  for current@example.org  ") }
            assertTrue(lines[j].contains("request key ") && lines[j].contains(".$rKem  "), out)
            assertTrue(lines[j + 1].contains("both recovery sheets"), out)
            assertEquals(1, out.lines().count { it.contains(earlierRow) }, out)
            // --json: rKem null where the server sent none.
            val rows = Json.parseToJsonElement(w.run(w.op, "operator", "recovery-requests", "--json", dial = p.address).ok()) as JsonArray
            assertEquals(listOf(null, rKem), rows.map { (it.jsonObject["rKem"] as? JsonPrimitive)?.takeIf { v -> v.isString }?.content })
        } }
    }

    @Test fun aRowWithAnRKemThatIsNotAKeyFailsTheRowCheck() {
        TestServer(extraSetup = TestRecoveryKey(crypto, ByteArray(32) { 7 }).setup).use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val bad = listOf(
                "one byte short" to Bytes.toB64(ByteArray(1183) { 1 }),
                "one byte over" to Bytes.toB64(Bytes.fromB64(rKem) + byteArrayOf(0)),
                "padded base64" to "$rKem=",
                "white space around" to " $rKem",
                "refused by the FIPS 203 modulus check" to Bytes.toB64(ByteArray(1184) { 0xFF.toByte() }),
                "empty" to "",
            )
            for ((what, kem) in bad) {
                p.lie = mapOf(WireRoute.ADMIN_RECOVERY_REQUESTS to { _ -> JsonArray(listOf(row("ok@example.org", rKem), row("bad@example.org", kem))) })
                val lied = w.run(w.op, "operator", "recovery-requests", dial = p.address)
                assertEquals(EXIT_SERVER_ANSWER, lied.code, "$what: ${lied.out}${lied.err}")
                assertTrue(lied.err.contains("[server_row_refused]") && lied.err.contains("1 a recovery request"), "$what: ${lied.err}")
                assertFalse(lied.out.contains("bad@example.org"), "$what: ${lied.out}")
                assertTrue(lied.out.contains("  for ok@example.org  "), "$what: the good row is still shown: ${lied.out}")
            }
        } }
    }

    @Test fun operatorFulfilOnARowWithoutRKemStopsBeforeTheFileIsReadOrThePasswordAsked() {
        TestServer(extraSetup = TestRecoveryKey(crypto, ByteArray(32) { 7 }).setup).use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val requestId = b64(16)
            p.lie = mapOf(WireRoute.ADMIN_RECOVERY_REQUESTS to { _ -> JsonArray(listOf(row("earlier@example.org", null, requestId = requestId))) })
            // A file the answer reader would refuse (exit 2): reading it would say so instead of the stop.
            val notAnAnswer = File(w.tmp, "not-an-answer.txt").apply { writeText("not an answer\n") }
            // Every command signs in, which reads the password once; fulfil's own password step would read it a second time.
            var reads = 0
            val env: (String) -> String? = { if (it == "ANDVARI_PASSWORD") { reads++; Steps.PASSWORD } else null }
            val r = w.run(w.op, "operator", "fulfil", requestId, "--sealed-file", notAnAnswer.path, env = env, dial = p.address)
            assertEquals(1, r.code, r.out + r.err)
            assertEquals(1, reads, "the password was read for the sign-in only, never for the upload")
            assertTrue(r.err.contains("[old_seal]: $earlierStop"), r.err)
            assertTrue(p.seen.none { it.contains("/fulfil") }, "nothing sent: ${p.seen}")
        } }
    }

    @Test fun aKeptRequestWithoutRKemStopsAtThePickUpWithTheEarlierRequestSentenceAndIsDropped() {
        TestServer(extraSetup = TestRecoveryKey(crypto, ByteArray(32) { 7 }).setup).use { s ->
            val w = CliWorld(s)
            val ann = w.account("ann@example.org")
            w.onceTheOfferComes(ann, "recovery", "operator", "--i-understand").ok()
            val lost = File(w.tmp, "ann-lost")
            val seen = Steps.mailCount(s, "ann@example.org", "recovery_request_code")
            val asked = w.run(lost, "recover", "assist", "--email", "ann@example.org", "--trust-card", w.card0,
                stdin = { Steps.awaitCode(s, "ann@example.org", "recovery_request_code", seen) })
            assertEquals(0, asked.code, asked.out + asked.err)

            // The kept request as one made before this version keeps it: no ML-KEM key, no ML-KEM secret.
            val key = "ovh.assist|${s.origin}"
            val secure = CliRun.home(lost).secureState()
            val kept = Json.parseToJsonElement(assertNotNull(secure.get(key), "the request is kept")).jsonObject
            assertTrue(kept.containsKey("rKem"), "this version keeps rKem: $kept")
            secure.set(key, JsonObject(kept - "rKem" - "rKemSec").toString())

            val r = w.run(lost, "recover", "assist")
            assertEquals(1, r.code, r.out + r.err)
            assertTrue(r.err.contains("[old_seal]: $earlierDropped"), r.err)
            assertNull(CliRun.home(lost).secureState().get(key), "the kept request is gone from this device")
            val again = w.run(lost, "recover", "assist")
            // Nothing is kept any more: a run with no address is told to start a new request.
            assertTrue(again.code != 0 && again.err.contains("no request is kept for ${s.origin} on this device"), again.out + again.err)
        }
    }
}
