package io.silencelen.andvari.core.crypto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the recovery copies sealed with the hybrid seal (spec 04 sections 1, 3, 4 and 7; spec 01 sections
 * 6.7 and 6.8):
 *
 * 1. The files that seal or open a recovery copy or an answer call no X25519-only sealed box (`Sealed.seal`,
 *    `Sealed.open`, `Sealed.isKnown`, `sealTo`, `sealOpen`), except the canary's own maker and opener in `Escrow.kt`,
 *    which keeps its fixed format (spec 04 section 4).
 * 2. The copy's file names the purpose `recovery-copy` and no other; the answer's file names `recovery-answer` and no
 *    other; neither takes a purpose from text.
 * 3. The server opens nothing: no file under server/src/main calls a recovery copy's or an answer's opener, the hybrid
 *    opener or `crypto_box_seal_open`. It stores the sealed copy as bytes it cannot read.
 * 4. The fingerprint over the X25519 key alone is called nowhere a key is chosen or served: `Escrow.fingerprint(` has no
 *    caller in a product file (its definition may stay for the old vectors' tests only). The one call allowed is the
 *    test-vector tool's writer of the old one-key file (`seal.json`), which writes those old vectors and nothing else.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted
 * text, so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written review.
 */
class RecoveryCopySourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel) ||
            rel.contains("/src/jvmTripwire/")

    private fun productSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        repo.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val rel = f.relativeTo(repo).invariantSeparatorsPath
            if (!isTestPath(rel)) out[rel] = f.readText()
        }
        assertTrue(out.size > 200, "the walk found the product sources (${out.size} files)")
        assertTrue(out.keys.any { it.endsWith("core/crypto/Escrow.kt") }, "the walk reached core's crypto package")
        assertTrue(out.keys.any { it.startsWith("server/src/main/") }, "the walk reached the server")
        assertTrue(out.keys.any { it.startsWith("tools/recovery-cli/src/main/") }, "the walk reached the offline tool")
        return out
    }

    /** [text] without comments: a name in a comment is not a call. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    private val coreMain = "core/src/commonMain/kotlin/io/silencelen/andvari/core"

    /** The files that seal or open a recovery copy or an answer, or choose the key one is sealed to. */
    private val copyFiles = listOf(
        "$coreMain/crypto/Escrow.kt",
        "$coreMain/trust/Recovery.kt",
        "$coreMain/client/recovery/WireAssistedRecovery.kt",
        "$coreMain/client/recovery/RecoveryFlows.kt",
        "$coreMain/client/account/WireRecoverySettings.kt",
        "$coreMain/client/onboard/OperatorRecovery.kt",
        "$coreMain/client/onboard/WireOnboarding.kt",
    )

    private fun isCopyFile(rel: String) = rel in copyFiles || rel.startsWith("tools/recovery-cli/src/main/")

    // ------------------------------------------------------------------ 1. no X25519-only sealed box

    private val oldBox = Regex("""\bSealed\s*\.\s*(seal|open|isKnown)\s*\(|\bsealTo\s*\(|\bsealOpen\s*\(""")
    private val canaryFun = Regex("""\bfun\s+(sealCanary|openCanary)\s*\(""")
    private val anyFun = Regex("""\bfun\s+\w+\s*\(""")

    /** Each hit as "file:function", where the function is the nearest one declared above the hit. */
    private fun oldBoxHits(files: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        for ((rel, text) in files) {
            if (!isCopyFile(rel)) continue
            val lines = code(text).lines()
            for ((i, line) in lines.withIndex()) {
                if (!oldBox.containsMatchIn(line)) continue
                val owner = (i downTo 0).firstOrNull { anyFun.containsMatchIn(lines[it]) }?.let { lines[it] } ?: ""
                val allowed = rel.endsWith("/crypto/Escrow.kt") && canaryFun.containsMatchIn(owner)
                if (!allowed) out += "$rel:${i + 1}"
            }
        }
        return out
    }

    @Test
    fun theSealedBoxScannerFindsPlantedCallsAndAllowsOnlyTheCanary() {
        val planted = mapOf(
            "$coreMain/crypto/Escrow.kt" to listOf(
                "object Escrow {",
                "    fun sealCanary(c: CryptoProvider, pub: ByteArray): ByteArray = Sealed.seal(c, pub, x)",
                "    fun openCanary(c: CryptoProvider, kp: KeyPairBytes, b: ByteArray) {",
                "        val p = Sealed.open(c, kp.publicKey, kp.privateKey, b)",
                "    }",
                "    fun seal(c: CryptoProvider) = Sealed.seal(c, pub, frame)",
                "    // Sealed.open(c, a, b, d) in a comment is not a call",
                "}",
            ).joinToString("\n"),
            "$coreMain/trust/Recovery.kt" to "fun seal(c: CryptoProvider) = c.sealTo(rPub, frame)\n",
            "tools/recovery-cli/src/main/kotlin/io/silencelen/andvari/recovery/Planted.kt" to "fun x() { Sealed.isKnown(b) }\n",
            "$coreMain/client/Elsewhere.kt" to "fun y() = c.sealOpen(a, b, d)\n",
        )
        assertEquals(
            listOf("$coreMain/crypto/Escrow.kt:6", "$coreMain/trust/Recovery.kt:1", "tools/recovery-cli/src/main/kotlin/io/silencelen/andvari/recovery/Planted.kt:1"),
            oldBoxHits(planted),
        )
    }

    @Test
    fun noFileThatSealsOrOpensARecoveryCopyCallsTheX25519OnlySealedBox() {
        assertEquals(emptyList(), oldBoxHits(productSources()))
    }

    // ------------------------------------------------------------------ 2. each file names its own purpose only

    private val purposeRef = Regex("""\bHybridPurpose\s*\.\s*(\w+)""")

    private fun purposeFaults(files: Map<String, String>): List<String> {
        val own = mapOf("$coreMain/crypto/Escrow.kt" to "RECOVERY_COPY", "$coreMain/trust/Recovery.kt" to "RECOVERY_ANSWER")
        val out = ArrayList<String>()
        for ((rel, want) in own) {
            val text = code(files[rel] ?: continue)
            val named = purposeRef.findAll(text).map { it.groupValues[1] }.toSet()
            if (want !in named) out += "$rel: does not name $want"
            for (n in named - want) out += "$rel: names $n"
            if (Regex("""\bHybridSeal\s*\.\s*seal\s*\(""").find(text) == null) out += "$rel: no hybrid seal"
            if (Regex("""\bHybridSeal\s*\.\s*open\s*\(""").find(text) == null) out += "$rel: no hybrid open"
        }
        return out
    }

    @Test
    fun thePurposeScannerFindsPlantedFaults() {
        val planted = mapOf(
            "$coreMain/crypto/Escrow.kt" to "val a = HybridSeal.seal(c, HybridPurpose.GRANT, p, e, h, f)\nval b = HybridSeal.open(c, HybridPurpose.fromAscii(t)!!, s, p, d, e, x)\n",
            "$coreMain/trust/Recovery.kt" to "val a = HybridSeal.seal(c, HybridPurpose.RECOVERY_ANSWER, p, e, h, f)\nval b = HybridSeal.open(c, HybridPurpose.RECOVERY_ANSWER, s, p, d, e, x)\n",
        )
        assertEquals(listOf("$coreMain/crypto/Escrow.kt: does not name RECOVERY_COPY", "$coreMain/crypto/Escrow.kt: names GRANT", "$coreMain/crypto/Escrow.kt: names fromAscii"), purposeFaults(planted))
    }

    @Test
    fun theCopyAndTheAnswerEachSealAndOpenUnderTheirOwnPurposeOnly() {
        val files = productSources()
        assertTrue("$coreMain/crypto/Escrow.kt" in files && "$coreMain/trust/Recovery.kt" in files)
        assertEquals(emptyList(), purposeFaults(files))
    }

    // ------------------------------------------------------------------ 3. the server opens nothing

    private val opener = Regex(
        """\bEscrow\s*\.\s*(open|openForAssist|openForFleet|openCanary)\s*\(|\bHybridSeal\s*\.\s*open\s*\(|\bsealOpen\s*\(|\bAssistedRecovery\s*\.\s*open\w*\s*\(|\bMemberRecovery\s*\.\s*openUvk\s*\(""",
    )

    private fun serverOpenHits(files: Map<String, String>): List<String> =
        files.filter { (rel, text) -> rel.startsWith("server/src/main/") && opener.containsMatchIn(code(text)) }.keys.toList()

    @Test
    fun theServerScannerFindsPlantedOpeners() {
        val planted = mapOf(
            "server/src/main/kotlin/io/silencelen/andvari/server/A.kt" to "val o = Escrow.open(c, kp, s, u, null, i)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/B.kt" to "val o = AssistedRecovery.openV4(c)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/C.kt" to "val n = EscrowCopy.sealedBytes(e) // Escrow.open( is not called here\n",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/crypto/D.kt" to "val o = Escrow.open(c)\n",
        )
        assertEquals(listOf("server/src/main/kotlin/io/silencelen/andvari/server/A.kt", "server/src/main/kotlin/io/silencelen/andvari/server/B.kt"), serverOpenHits(planted))
    }

    @Test
    fun theServerOpensNoRecoveryCopyAndNoAnswer() {
        assertEquals(emptyList(), serverOpenHits(productSources()))
    }

    // ------------------------------------------------------------------ 4. no fingerprint over the X25519 key alone

    private val oneKeyFp = Regex("""\bEscrow\s*\.\s*fingerprint\s*\(""")

    /**
     * The test-vector tool's writer of the old one-key file (`seal.json`, kept as committed for the readers that pin it):
     * it writes old vectors only, and no app, server or tool that people run includes it. Only that one function of that
     * one file is allowed; a call anywhere else in the tool, or in a function of the same name in another file, counts.
     */
    private val oldVectorsFile = "tools/vector-gen/src/main/kotlin/io/silencelen/andvari/tools/vectorgen/Main.kt"
    private val oldVectorsWriter = Regex("""\bfun\s+seal\s*\(""")

    /** Each file with a call of [oneKeyFp] (a call may span lines) that is not inside the old vectors' writer. */
    private fun oneKeyFpHits(files: Map<String, String>): List<String> =
        files.filter { (rel, text) ->
            val src = code(text)
            val lines = src.lines()
            oneKeyFp.findAll(src).any { m ->
                val at = src.substring(0, m.range.first).count { it == '\n' }
                val owner = (at downTo 0).firstOrNull { anyFun.containsMatchIn(lines[it]) }?.let { lines[it] } ?: ""
                !(rel == oldVectorsFile && oldVectorsWriter.containsMatchIn(owner))
            }
        }.keys.toList()

    @Test
    fun theOneKeyFingerprintScannerAllowsOnlyTheOldVectorsWriter() {
        val writer = listOf(
            "private fun seal(): JsonObject = buildJsonObject {",
            "    val recovery = crypto.boxKeypairFromSeed(recoverySeed.copyOf())",
            "    put(\"fingerprint\", Escrow.fingerprint(crypto, recovery.publicKey))",
            "}",
        ).joinToString("\n", postfix = "\n")
        assertEquals(emptyList(), oneKeyFpHits(mapOf(oldVectorsFile to writer)), "the old vectors' writer is allowed")
        val anotherFunction = writer + listOf(
            "private fun statement(): JsonObject = buildJsonObject {",
            "    put(\"fp\", Escrow",
            "        .fingerprint(crypto, key))",
            "}",
        ).joinToString("\n", postfix = "\n")
        val sameNameElsewhere = "tools/recovery-cli/src/main/kotlin/io/silencelen/andvari/recovery/Main.kt"
        assertEquals(
            listOf(oldVectorsFile, sameNameElsewhere),
            oneKeyFpHits(mapOf(oldVectorsFile to anotherFunction, sameNameElsewhere to writer)),
            "a call in another function of the tool (over two lines), and a writer of the same name in another file",
        )
    }

    @Test
    fun theOneKeyFingerprintScannerFindsPlantedCalls() {
        val planted = mapOf(
            "$coreMain/client/onboard/OperatorRecovery.kt" to "return key.takeIf { Escrow.fingerprint(crypto, it) == fp }\n",
            "tools/recovery-cli/src/main/kotlin/io/silencelen/andvari/recovery/Main.kt" to "println(Escrow.fingerprint (crypto, pub))\n",
            "$coreMain/crypto/Escrow.kt" to "fun fingerprint(crypto: CryptoProvider, publicKey: ByteArray): String = x\n",
        )
        assertEquals(listOf("$coreMain/client/onboard/OperatorRecovery.kt", "tools/recovery-cli/src/main/kotlin/io/silencelen/andvari/recovery/Main.kt"), oneKeyFpHits(planted))
    }

    @Test
    fun noProductFileChoosesOrShowsAKeyByTheOneKeyFingerprint() {
        assertEquals(emptyList(), oneKeyFpHits(productSources()))
    }
}
