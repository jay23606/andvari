package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.F3Verdict
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.server.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Operator-assisted recovery end to end, with the real server, the command-line tool on every side and the real offline
 * `recovery-cli assist`, anchored on the account ID the person reads from their own kit (spec 04 §4 step 2, §7 step 3;
 * spec 01 §5, §5.6):
 *
 * - the kit's account ID is the short form of F3, computed here from the server's STORED genesis (`identityKey` and
 *   `kemKey`, `IdentityF3.fromEkHash`), never the old `SHA-256(identityPub)`; the escrow download names the same key;
 * - `assist` anchored on the old form, 32 or 64 hex, is refused `identity_fp_mismatch` and produces nothing;
 * - `assist` anchored on the kit's ID as the person reads it out (grouped) and on all 64 hex of F3 produces an answer;
 *   the kit-anchored answer is uploaded, the fresh device shows the same account ID to confirm, the recovery commits, and
 *   the new kit names that same ID.
 *
 * The existing journeys that run `assist` anchored on the kit's ID (`AssistedRecoveryCommandsTest`, `AssistedCommitTest`,
 * `J7OperatorRecoveryTest`) must stay as they are and pass with it. Change an assertion only with a written security
 * review.
 */
class AssistF3AnchorJourneyTest {
    private val crypto = createCryptoProvider()
    private val seed = crypto.randomBytes(32)
    private val pub = TestRecoveryKey(crypto, seed)
    private val newPw = "recovered by the Operator 77"

    private fun pw(p: String): (String) -> String? = { if (it == "ANDVARI_PASSWORD") p else null }

    @Test fun theOperatorAnchorsOnTheKitsF3AccountId_andTheOldFormIsRefused() {
        TestServer(extraSetup = pub.setup).use { s ->
            val instanceId = s.setup["instanceId"]!!.toString().trim('"')
            val tmp = Files.createTempDirectory("andvari-cli").toFile()
            val op = File(tmp, "operator")
            CliRun.run(s, op, "operator", "enrol", s.setupLink, "--email", "op@example.org", "--kit-out", File(tmp, "op-kit.txt").path).ok()
            val card0 = Regex("card0Hash:\\s+([0-9a-f]{64})").find(CliRun.run(s, op, "card", "show").ok())!!.groupValues[1]
            val alice = File(tmp, "alice")
            val aliceKit = File(tmp, "alice-kit.txt")
            CliRun.run(s, alice, "enrol", Steps.enrolLink(s, "alice@example.org"), "--email", "alice@example.org", "--kit-out", aliceKit.path, "--trust-card", card0).ok()
            val accountId = Regex("account ([0-9a-f]{32})").find(aliceKit.readLines().first())!!.groupValues[1]
            assertTrue(CliRun.onceTheOfferComes(s, alice, "recovery", "operator", "--i-understand").ok().contains("recovery: operator"))

            // A fresh device asks for help; the hold passes; the operator lists the request and downloads the copy.
            val d = File(tmp, "new phone")
            val seen = Steps.mailCount(s, "alice@example.org", "recovery_request_code")
            val asked = CliRun.run(s, d, "recover", "assist", "--email", "alice@example.org", "--trust-card", card0, env = pw(newPw),
                stdin = { Steps.awaitCode(s, "alice@example.org", "recovery_request_code", seen) })
            asked.exits(0)
            val requestCode = Regex("request code: ([A-Za-z0-9 -]+?)\\s{3}").find(asked.out)!!.groupValues[1].trim()
            s.advance(7 * 86_400_000L + 60_000)
            val listed = CliRun.run(s, op, "operator", "recovery-requests").ok()
            val m = Regex("^(\\S+)\\s+for alice@example.org\\s+request key (\\S+)\\s+user (\\S+)", RegexOption.MULTILINE).find(listed)!!
            val (requestId, rPub, userId) = m.destructured
            val escrow = File(tmp, "escrow.json")
            CliRun.run(s, op, "operator", "escrow", "alice@example.org", "--out", escrow.path).ok()

            // F3 from the stored genesis, outside the product's account ID code: the kit names it, not the old form.
            val genesisB64 = assertNotNull(s.services.db.read { c -> c.queryOne("SELECT genesis FROM users WHERE userId=?", userId) { it.getString(1) } })
            val frame = Bytes.fromB64(genesisB64)
            val statement = frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()
            assertTrue(statement.startsWith("{\"v\":3,\"purpose\":\"account-genesis\","), "the stored genesis is version 3: $statement")
            val identityKey = Regex("\"identityKey\":\"([A-Za-z0-9_-]{43})\"").find(statement)!!.groupValues[1]
            val kemKey = Regex("\"kemKey\":\"([0-9a-f]{64})\"").find(statement)!!.groupValues[1]
            val f3 = Bytes.toHexLower(
                assertIs<F3Verdict.Value>(IdentityF3.fromEkHash(crypto, Bytes.fromB64(identityKey), assertNotNull(Bytes.fromHexLower(kemKey)), IdentityF3.EMPTY_PLACE)).f3,
            )
            val old = Escrow.fingerprint(crypto, Bytes.fromB64(identityKey))
            assertEquals(f3.take(32), accountId, "the kit's account ID is the short form of F3 from the stored genesis")
            assertNotEquals(old.take(32), accountId, "never the old form")
            val download = Json.parseToJsonElement(escrow.readText()).jsonObject
            assertEquals(identityKey, download["identityPub"]!!.jsonPrimitive.content, "the download names the key the genesis names")

            fun assist(anchor: String) = runCatching {
                s.recoveryCli(
                    listOf("assist", "--instance", instanceId, "--request", requestId, "--request-key", rPub, "--request-code", requestCode,
                        "--email", "alice@example.org", "--user", userId, "--identity-fp", anchor, "--identity-file", escrow.path),
                    Bytes.toB64(seed) + "\n" + "RECOVER ${userId.take(8)}\n",
                )
            }

            // The old form, 32 and 64 hex: refused at the anchor, nothing produced.
            for (anchor in listOf(old.take(32), old)) {
                val why = assist(anchor).exceptionOrNull()?.message.orEmpty()
                assertTrue("REFUSED (identity_fp_mismatch)" in why, "the old form '$anchor' is refused: $why")
                assertTrue("andvari-answer" !in why, "nothing produced: $why")
            }
            // All of F3: an answer.
            assertTrue(assist(f3).getOrThrow().trim().lines().last().startsWith("andvari-answer:4:$requestId:${rPub.substringBefore('.')}:"), "the full F3 anchors")
            // The kit's ID as the person reads it out, in groups: the answer that is uploaded.
            val out = assist(accountId.chunked(4).joinToString(" ")).getOrThrow()
            assertTrue(out.trim().lines().last().startsWith("andvari-answer:4:$requestId:${rPub.substringBefore('.')}:"), out)
            val sealed = File(tmp, "answer.txt").apply { writeText(out) }
            CliRun.run(s, op, "operator", "fulfil", requestId, "--sealed-file", sealed.path).ok()

            // The fresh device confirms the same account ID, commits, and its new kit names it.
            val check = CliRun.run(s, d, "recover", "assist", env = pw(newPw)).exits(2)
            assertTrue(check.out.contains("account ID $accountId"), check.out)
            val newKit = File(tmp, "new-kit.txt")
            val done = CliRun.run(s, d, "recover", "assist", "--account-id", accountId, "--kit-out", newKit.path, env = pw(newPw)).exits(0)
            assertTrue(done.out.contains("recovered: alice@example.org"), done.out)
            assertTrue(newKit.readText().startsWith("andvari recovery kit for account $accountId"), newKit.readText().lines().first())
        }
    }
}
