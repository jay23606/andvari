package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/** A server set up with a recovery key whose text begins with two dashes still offers operator recovery. */
class OfferWithDashesKeyTest {
    @Test fun aKeyThatBeginsWithTwoDashesStillMakesTheOffer() {
        val bytes = ByteArray(32) { (it * 5 + 1).toByte() }
        bytes[0] = 0xFB.toByte()
        bytes[1] = 0xEF.toByte()
        val key = Bytes.toB64(bytes) + "." + TestRecoveryKey.random(createCryptoProvider()).text.substringAfter('.')
        assertTrue(key.startsWith("--"), key)
        TestServer(extraSetup = listOf("--recovery-pubkey", key)).use { s ->
            val tmp = Files.createTempDirectory("andvari-cli").toFile()
            val op = File(tmp, "operator")
            CliRun.run(s, op, "operator", "enrol", s.setupLink, "--email", "op@example.org", "--kit-out", File(tmp, "op-kit.txt").path).ok()
            val card0 = Regex("card0Hash:\\s+([0-9a-f]{64})").find(CliRun.run(s, op, "card", "show").ok())!!.groupValues[1]
            val home = File(tmp, "ann")
            CliRun.run(s, home, "enrol", Steps.enrolLink(s, "ann@example.org"), "--email", "ann@example.org",
                "--kit-out", File(tmp, "ann-kit.txt").path, "--trust-card", card0).ok()
            CliRun.run(s, home, "recovery", "operator", "--i-understand").ok()
        }
    }
}
