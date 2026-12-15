package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `operator fulfil` given a version-3 answer token (`andvari-answer:3:...`, made by a recovery-cli from before the hybrid
 * answer, every other part in its grammar; spec 04 section 7 step 3): the shared reader's own refusal, said as its
 * whole sentence ALONE (no "operator fulfil:" head, no "; nothing was sent" tail), exit 2, BEFORE the password is asked,
 * and nothing is sent. The sentence is the approved wording, byte for byte, typed here (not taken from the tool).
 */
class OldAnswerTokenFulfilTest {
    private val crypto = createCryptoProvider()
    private fun b64(n: Int) = Bytes.toB64(crypto.randomBytes(n))
    private val rKem = Bytes.toB64(TestRecoveryKey(crypto, ByteArray(32) { 9 }).kem.publicKey)

    private val oldAnswerLine = "This answer was made by an earlier version of recovery-cli and can't be used. " +
        "If the request can still be answered, answer it again with the current recovery-cli."

    private fun row(email: String, requestId: String, rPub: String): JsonObject = buildJsonObject {
        put("requestId", JsonPrimitive(requestId)); put("userId", JsonPrimitive("11111111-2222-4333-8444-555555555555")); put("email", JsonPrimitive(email))
        put("accountId", JsonPrimitive("0123456789abcdef0123456789abcdef")); put("rPub", JsonPrimitive(rPub)); put("platform", JsonPrimitive("android"))
        put("rKem", JsonPrimitive(rKem))
        put("createdAt", JsonPrimitive(1_700_000_000_000)); put("verifiedAt", JsonPrimitive(1_700_000_100_000)); put("holdEndsAt", JsonPrimitive(1_700_604_900_000))
        put("state", JsonPrimitive("awaiting_operator"))
    }

    @Test fun aVersion3TokenIsRefusedWithTheEarlierRecoveryCliSentenceAloneExit2BeforeThePasswordAndNothingIsSent() {
        TestServer(extraSetup = TestRecoveryKey(crypto, ByteArray(32) { 7 }).setup).use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val requestId = b64(16)
            val rPub = b64(32)
            p.lie = mapOf(WireRoute.ADMIN_RECOVERY_REQUESTS to { _ -> JsonArray(listOf(row("current@example.org", requestId, rPub))) })
            // The listed request's own id and key, a commit hash and a sealed part in their grammar: only the version is old.
            val token = "andvari-answer:3:$requestId:$rPub:${"cd".repeat(32)}:${b64(1700)}"
            val oldToken = File(w.tmp, "old-answer.txt").apply { writeText("$token\n") }
            // Every command signs in, which reads the password once; fulfil's own password step would read it a second time.
            var reads = 0
            val env: (String) -> String? = { if (it == "ANDVARI_PASSWORD") { reads++; Steps.PASSWORD } else null }
            val r = w.run(w.op, "operator", "fulfil", requestId, "--sealed-file", oldToken.path, env = env, dial = p.address)
            assertEquals(2, r.code, r.out + r.err)
            assertEquals(1, reads, "the password was read for the sign-in only, never for the upload")
            assertTrue(r.err.lines().contains("andvari-cli: $oldAnswerLine"), "the sentence alone, no key, on its own line: ${r.err}")
            assertTrue(!r.err.contains("operator fulfil:") && !r.err.contains("nothing was sent"), "no head or tail around it: ${r.err}")
            assertTrue(p.seen.none { it.contains("/fulfil") }, "nothing sent: ${p.seen}")
        } }
    }
}
