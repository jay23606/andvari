package io.silencelen.andvari.core.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The 0x0C upgrade statement against the written record: the key hierarchy spec's purpose table names 0x0C as
 * `auth-key-upgrade`, and the code that reads an upgrade statement goes through the shared frame split and statement
 * parser, never a reader of its own.
 */
class AuthKeyUpgradeSpecRowTest {
    private val root: File = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).absoluteFile.parentFile.parentFile

    @Test
    fun theSpecPurposeTableListsTheUpgradeCode() {
        val spec = File(root, "spec/01-key-hierarchy.md").readText()
        val row = Regex("""^\|\s*0x0C\s*\|\s*`([^`]+)`\s*\|""", RegexOption.MULTILINE).findAll(spec).map { it.groupValues[1] }.toList()
        assertTrue(row == listOf(AuthKeyUpgrade.LITERAL), "spec 01's purpose table row for 0x0C: $row")
    }

    @Test
    fun theUpgradeCheckUsesTheSharedReaders() {
        val src = File(root, "core/src/commonMain/kotlin/io/silencelen/andvari/core/trust/AuthKeyUpgrade.kt").readText()
        val code = src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { it.replace(Regex("""//.*$"""), "") }
        for (used in listOf("SignedFrame.splitCode(", "StatementCodec.parseUpgrade(", "StatementCodec.encodeUpgrade(", "SignedFrame.signCode(", "SignedFrame.signatureValid(", "SignedFrame.signerMapsTo(")) {
            assertTrue(used in code, "AuthKeyUpgrade calls $used")
        }
        for (own in listOf("copyOfRange(", "signVerifyDetached(", "signDetached(", "substringAfter", "ed25519PkToCurve25519(")) {
            assertTrue(own !in code, "AuthKeyUpgrade reads or checks the frame itself: $own")
        }
    }
}
