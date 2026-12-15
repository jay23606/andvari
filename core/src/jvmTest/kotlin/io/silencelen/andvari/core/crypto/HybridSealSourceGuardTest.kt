package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.HybridSealTestSeam as H
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the hybrid seal (spec 01 §6.7, §6.8):
 *
 * 1. Nothing outside core's crypto package names `MlKemEngine` or `mlKem768()`: every other caller goes through the
 *    shared `MlKem768`, with its input checks and its one refusal. Kotlin `internal` is not enough: it is module-wide.
 * 2. No product file that names a hybrid purpose calls the X25519-only sealed box (`Sealed.seal`/`open`,
 *    `crypto_box_seal` through `sealTo`/`sealOpen`): these purposes are sealed only as 0x02, opened only as 0x02.
 * 3. The X25519-only sealed box gains no new caller: its callers are a closed list, which only shrinks (the grant, recovery and device-link
 *    changes move the hybrid purposes off it; the local records stay, spec 01 §6.7 "Not covered").
 * 4. The sealer that takes a fixed eph and ML-KEM message is test-only: `internal`, named by no other product file.
 * 5. The hybrid sealer has no way to write 0x01: it calls no X25519-only sealer, its seal and open take the closed
 *    purpose type (never a string), and no public function of it takes an algorithm id; `Sealed` names no hybrid purpose.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on a planted
 * file, so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin the seal's required boundaries; change one only with a written security review.
 */
class HybridSealSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    /**
     * A test or test-machinery source set: a directory under `src/` whose name holds "test" (any case), a directory
     * named `...Tests` (the iPhone app's test targets), or the zero-key tripwire.
     */
    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel) ||
            rel.contains("/src/jvmTripwire/")

    /** Every product Kotlin and Swift file in the repository, by its path relative to the repository. */
    private fun productSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        repo.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension == "kt" || it.extension == "swift") }
            .forEach { f ->
                val rel = f.relativeTo(repo).invariantSeparatorsPath
                if (!isTestPath(rel)) out[rel] = f.readText()
            }
        assertTrue(out.size > 200, "the walk found the product sources (${out.size} files)")
        assertTrue(out.keys.any { it.endsWith("core/crypto/MlKem768.kt") }, "the walk reached core's crypto package")
        return out
    }

    /** [text] without comments: a name in a comment is not a call. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    // ------------------------------------------------------------------ 1. MlKemEngine / mlKem768()

    /** Core's crypto package itself, in any source set (the iOS SodiumCryptoProvider included); not its subpackages. */
    private fun inCoreCrypto(rel: String) = Regex("""^core/src/[^/]+/kotlin/io/silencelen/andvari/core/crypto/[^/]+\.kt$""").matches(rel)

    private val engineNames = Regex("""\bMlKemEngine\b|\bmlKem768\s*\(""")

    private fun engineHits(files: Map<String, String>): List<String> =
        files.filter { (rel, text) -> !inCoreCrypto(rel) && engineNames.containsMatchIn(code(text)) }.keys.toList()

    @Test
    fun theEngineScannerFindsAPlantedReference() {
        val planted = mapOf(
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Planted.kt" to "val e = crypto.mlKem768()\n",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/crypto/passkey/Planted.kt" to "class X : MlKemEngine\n",
            "app-ios/andvari/Planted.swift" to "let e = crypto.mlKem768 ()\n",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Comment.kt" to "// never call mlKem768() here\n",
            "core/src/jvmShared/kotlin/io/silencelen/andvari/core/crypto/Allowed.kt" to "override fun mlKem768(): MlKemEngine = e\n",
        )
        assertEquals(
            listOf(
                "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Planted.kt",
                "core/src/commonMain/kotlin/io/silencelen/andvari/core/crypto/passkey/Planted.kt",
                "app-ios/andvari/Planted.swift",
            ),
            engineHits(planted),
        )
    }

    @Test
    fun nothingOutsideCoreCryptoNamesTheEngine() {
        assertEquals(emptyList(), engineHits(productSources()), "names MlKemEngine or mlKem768() outside core's crypto package")
    }

    // ------------------------------------------------------------------ 2. no X25519-only seal beside a hybrid purpose

    /** `Sealed.seal(` / `Sealed.open(` (Swift: `Sealed.shared.seal(`), and `crypto_box_seal` through `sealTo(` / `sealOpen(`. */
    private val oldSealer = Regex("""\bSealed\s*\.\s*(?:shared\s*\.\s*)?(seal|open)\s*\(|\.\s*sealTo\s*\(|\.\s*sealOpen\s*\(""")

    /** A file names a hybrid purpose: the closed type, or one of the purposes' distinctive texts. */
    private fun namesAHybridPurpose(code: String): Boolean =
        Regex("""\b${H.PURPOSE_TYPE_NAME}\b""").containsMatchIn(code) ||
            HybridSpec.PURPOSES.filter { it != "grant" }.any { "\"$it\"" in code }

    private fun mixHits(files: Map<String, String>): List<String> =
        files.filter { (_, text) -> code(text).let { namesAHybridPurpose(it) && oldSealer.containsMatchIn(it) } }.keys.toList()

    @Test
    fun theMixScannerFindsAPlantedMix() {
        val p = H.PURPOSE_TYPE_NAME
        val planted = mapOf(
            "a.kt" to "val b = Sealed.seal(crypto, pk, frame) // for $p.GRANT\nval x = $p.GRANT\n",
            "b.kt" to "val s = \"recovery-copy\"\nval b = crypto.sealTo(pk, x)\n",
            "c.kt" to "val s = \"device-link-outer\"\nval b = Sealed.open(crypto, pk, sk, x)\n",
            "d.kt" to "val b = Sealed.seal(crypto, pk, frame)\n", // no purpose: not this check's
            "e.kt" to "val x = $p.GRANT\nval b = HybridSeal.seal(crypto, x, pkX, ek, a, frame)\n", // the right sealer
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt"), mixHits(planted))
    }

    @Test
    fun noFileThatNamesAHybridPurposeCallsTheX25519OnlySealedBox() {
        val files = productSources()
        assertTrue(files.any { (_, t) -> namesAHybridPurpose(code(t)) }, "the purpose type exists and is named somewhere")
        assertEquals(emptyList(), mixHits(files), "a file names a hybrid purpose and calls the X25519-only sealed box")
    }

    // ------------------------------------------------------------------ 3. the X25519-only sealed box: a closed list

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core"

    /** The local records and device queues: not covered by spec 01 §6.7; they may stay. */
    private val notCovered = setOf(
        "$core/app/PasskeyQueue.kt", "$core/app/SaveQueue.kt", "$core/app/UseQueue.kt",
        "$core/client/Account.kt", "$core/client/onboard/AccountOpen.kt",
        "app-android/src/debug/kotlin/io/silencelen/andvari/app/PhoneCryptoCheck.kt", // debug build's crypto self-check
        "tools/vector-gen/src/main/kotlin/io/silencelen/andvari/tools/vectorgen/Main.kt", // writes the old vectors
        "$core/crypto/Sealed.kt", // the 0x01 form itself
    )

    /** Hybrid purposes still on the X25519-only form: each leaves with the change named, and none joins. */
    private val hybridStillOnTheOldForm = setOf(
        "$core/trust/VaultGrant.kt", "$core/crypto/SignedGrant.kt", "$core/crypto/SharedGrant.kt", // grant
    )

    /** The canary keeps its own older form for good (spec 04 section 4): it names no hybrid purpose and holds no one's key. */
    private val canaryOwnOlderForm = setOf("$core/crypto/Canary.kt")

    @Test
    fun theX25519OnlySealedBoxGainsNoCaller() {
        val callers = productSources().filter { (_, t) -> oldSealer.containsMatchIn(code(t)) }.keys
        val added = callers - notCovered - hybridStillOnTheOldForm - canaryOwnOlderForm
        assertEquals(emptySet(), added, "a new caller of the X25519-only sealed box")
        assertTrue(H.SEALER_SOURCE !in callers, "the hybrid sealer never calls the X25519-only sealed box")
    }

    // ------------------------------------------------------------------ 4. the deterministic sealer is test-only

    @Test
    fun theDeterministicSealerIsInternalAndNoProductFileCallsIt() {
        val files = productSources()
        val sealer = code(requireNotNull(files[H.SEALER_SOURCE]) { "no ${H.SEALER_SOURCE}" })
        val name = Regex.escape(H.DETERMINISTIC_SEAL_NAME)
        val decls = Regex("""(?m)^\s*((?:@[\w.]+(?:\([^)]*\))?\s+)*)((?:public|internal|private|protected)\s+)?fun\s+$name\b""").findAll(sealer).toList()
        assertEquals(1, decls.size, "one declaration of ${H.DETERMINISTIC_SEAL_NAME}")
        assertEquals("internal", decls.single().groupValues[2].trim(), "${H.DETERMINISTIC_SEAL_NAME} is internal: only core's tests reach it")
        val callers = files.filter { (rel, t) -> rel != H.SEALER_SOURCE && Regex("""\b$name\b""").containsMatchIn(code(t)) }.keys
        assertEquals(emptySet(), callers, "no product file calls the sealer that takes a fixed eph and message")
        // The ML-KEM message-taking entry stays test-only too: named only in MlKem768.kt and the hybrid sealer.
        val withMessage = files.filter { (rel, t) ->
            rel != H.SEALER_SOURCE && !rel.endsWith("core/crypto/MlKem768.kt") && Regex("""\bencapsWithMessage\b""").containsMatchIn(code(t))
        }.keys
        assertEquals(emptySet(), withMessage, "encapsWithMessage is named outside MlKem768.kt and the hybrid sealer's file")
    }

    // ------------------------------------------------------------------ 5. only 0x02 for the hybrid purposes

    @Test
    fun theHybridSealerHasNoWayToWrite01() {
        val files = productSources()
        val sealer = code(requireNotNull(files[H.SEALER_SOURCE]))
        assertTrue(!oldSealer.containsMatchIn(sealer), "the hybrid sealer calls no X25519-only sealed box")
        // seal and open take the closed purpose type, never a string.
        val sigs = Regex("""(?s)\bfun\s+(seal|open|${Regex.escape(H.DETERMINISTIC_SEAL_NAME)})\s*\((.*?)\)\s*:""").findAll(sealer).toList()
        assertTrue(sigs.map { it.groupValues[1] }.containsAll(listOf("seal", "open")), "seal and open are declared in ${H.SEALER_SOURCE}")
        for (s in sigs) {
            val params = s.groupValues[2]
            assertTrue(Regex(""":\s*${H.PURPOSE_TYPE_NAME}\b""").containsMatchIn(params), "${s.groupValues[1]} takes a ${H.PURPOSE_TYPE_NAME}: $params")
            assertTrue(!Regex("""\bpurpose\s*:\s*String\b""").containsMatchIn(params), "${s.groupValues[1]} takes no purpose string")
        }
        // No non-private function of the sealer takes an algorithm id.
        val public = Regex("""(?m)^\s*(?!private)(?:(?:public|internal)\s+)?fun\s+\w+\s*\(([^)]*)\)""").findAll(sealer)
        for (f in public) {
            assertTrue(!Regex("""\b(id|alg|algorithm|algorithmId|form|version)\s*:""").containsMatchIn(f.groupValues[1]),
                "a function of the hybrid sealer takes an algorithm id: ${f.value}")
        }
        // The 0x01 form knows nothing of the hybrid purposes, and its sealer (while it exists) takes no purpose and no id.
        files["$core/crypto/Sealed.kt"]?.let { code(it) }?.let { old ->
            assertTrue(!namesAHybridPurpose(old), "Sealed.kt names no hybrid purpose")
            val seals = Regex("""(?s)\bfun\s+seal\s*\((.*?)\)\s*:""").findAll(old).map { it.groupValues[1].replace(Regex("""\s+"""), " ").trim() }.toList()
            for (sig in seals) {
                assertEquals("crypto: CryptoProvider, recipientPublicKey: ByteArray, plaintext: ByteArray", sig,
                    "Sealed.seal keeps its one form: no purpose and no id")
            }
        }
    }
}
