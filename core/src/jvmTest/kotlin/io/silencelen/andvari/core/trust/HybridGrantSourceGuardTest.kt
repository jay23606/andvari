package io.silencelen.andvari.core.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the hybrid-sealed grants and the end of the old grant forms, over every product Kotlin and Swift file (every source set that is
 * not a test set; the same walk as the hybrid seal's own guard):
 *
 * 1. The old forms' names: `LegacyGrant`, `IN_WINDOW`, and the account's `legacyMode` / `legacyVouched` that read them, are
 *    gone from every product file. (`LegacyGrantRow`, `LegacyGrantView` and `loadLegacyGrants`, the owner's list of
 *    members on the older kind of sharing, are other names and are not this guard's.)
 * 2. The promotion: no product line tests a key held from the v1 seal beside a signed grant (the promotion and its
 *    retry), no product line makes a key of source `LEGACY_SEAL`, and nothing opens a v1 grant (`SharedGrant.open`) but
 *    the debug build's crypto self-check.
 * 3. No grant reader opens the 0x01 form: `VaultGrant.kt`, `SignedGrant.kt` (while it exists) and `StoredVaultLogs.kt` call
 *    no `Sealed.open`, `Sealed.isKnown` or `sealOpen`; the server parses no grant at all; the command-line tool reads grants
 *    only through core.
 * 4. Grants are written only as 0x02: no product file but the old-vector writer and the debug self-check calls
 *    `SignedGrant.seal` or `SharedGrant.seal`; the grant sealer and the engine call no `Sealed.seal` or `sealTo`; the
 *    grant file seals and opens with the hybrid seal under purpose `grant` and names no other purpose.
 * 5. The vault key's copy in `GrantFields` is wiped: every product file that makes one binds it to a name and wipes it.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted files,
 * so a scanner that finds nothing because it is broken goes red.
 *
 * The lists and patterns pin required boundaries; change one only with a written security review.
 */
class HybridGrantSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    /** A test or test-machinery source set, as the hybrid seal's guard reads it. */
    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel) ||
            rel.contains("/src/jvmTripwire/")

    private fun productSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        repo.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension == "kt" || it.extension == "swift") }
            .forEach { f ->
                val rel = f.relativeTo(repo).invariantSeparatorsPath
                if (!isTestPath(rel)) out[rel] = f.readText()
            }
        assertTrue(out.size > 200, "the walk found the product sources (${out.size} files)")
        assertTrue(out.keys.any { it.endsWith("core/trust/VaultGrant.kt") }, "the walk reached core's trust package")
        assertTrue(out.keys.any { it.startsWith("server/src/main/") }, "the walk reached the server")
        assertTrue(out.keys.any { it.startsWith("tools/andvari-cli/src/main/") }, "the walk reached the command-line tool")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core"
    private val vaultGrantFile = "$core/trust/VaultGrant.kt"
    private val signedGrantFile = "$core/crypto/SignedGrant.kt"
    private val sharedGrantFile = "$core/crypto/SharedGrant.kt"
    private val engineFile = "$core/client/log/StoredVaultLogs.kt"
    private val debugSelfCheck = "app-android/src/debug/kotlin/io/silencelen/andvari/app/PhoneCryptoCheck.kt"
    private val oldVectorWriter = "tools/vector-gen/src/main/kotlin/io/silencelen/andvari/tools/vectorgen/Main.kt"

    // ------------------------------------------------------------------ 1. the old forms' names

    private val legacyNames = Regex("""\b(LegacyGrant|IN_WINDOW|legacyMode|legacyVouched)\b""")

    private fun legacyNameHits(files: Map<String, String>): List<String> =
        files.filter { (_, t) -> legacyNames.containsMatchIn(code(t)) }.keys.toList()

    @Test
    fun theLegacyNameScannerFindsPlantedNames() {
        val planted = mapOf(
            "a.kt" to "object LegacyGrant {\n    const val IN_WINDOW = true\n}\n",
            "b.kt" to "val m = LegacyGrant.decide(true, false, false)\n",
            "c.kt" to "if (SignedGrantKt.IN_WINDOW) open()\n",
            "d.kt" to "private fun legacyMode(vaultId: String, vk: ByteArray?): Int = 0\n",
            "e.kt" to "val ok = legacyVouched(id, vk)\n",
            "f.swift" to "let w = LegacyGrant.inWindow\n",
            "g.kt" to "data class LegacyGrantRow(val a: Int)\nval v: LegacyGrantView? = null\nsuspend fun loadLegacyGrants() = 1\nval IN_WINDOWS = 2\n",
            "h.kt" to "// LegacyGrant and IN_WINDOW were removed\n/* legacyMode too */\n",
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt", "e.kt", "f.swift"), legacyNameHits(planted))
    }

    @Test
    fun legacyGrantAndItsWindowAreGoneFromEveryProductFile() {
        assertEquals(emptyList(), legacyNameHits(productSources()), "LegacyGrant, IN_WINDOW, legacyMode or legacyVouched in a product file")
    }

    // ------------------------------------------------------------------ 2. the promotion and the v1 key

    /** A key held from the v1 seal, tested beside a signed grant on the same line: the promotion, or its retry. */
    private val promotion = Regex("""LEGACY_SEAL[^\n;]*\bsignedGrant\b|\bsignedGrant\b[^\n;]*LEGACY_SEAL""")

    /** `LEGACY_SEAL` given as a key's source: assigned, or passed as an argument (a comparison is not this). */
    private val legacyKeyMade = Regex("""(?:(?<![=!<>])=|,|\()[ \t]*(?:Account[ \t]*\.[ \t]*)?KeySource[ \t]*\.[ \t]*LEGACY_SEAL\b""")

    private val v1Read = Regex("""\bSharedGrant\s*\.\s*open\s*\(""")

    private fun promotionHits(files: Map<String, String>): List<String> = files.filter { (rel, t) ->
        code(t).let { c -> promotion.containsMatchIn(c) || legacyKeyMade.containsMatchIn(c) || (rel != sharedGrantFile && rel != debugSelfCheck && v1Read.containsMatchIn(c)) }
    }.keys.toList()

    @Test
    fun thePromotionScannerFindsPlantedPromotions() {
        val planted = mapOf(
            "a.kt" to "if (keySources[grant.vaultId] == KeySource.LEGACY_SEAL && !grant.signedGrant.isNullOrEmpty()) {\n",
            "b.kt" to "val retry = !held || (account.keySource(g.vaultId) == Account.KeySource.LEGACY_SEAL && !g.signedGrant.isNullOrEmpty())\n",
            "c.kt" to "return OpenedVk(vk, KeySource.LEGACY_SEAL, sealMismatch = false)\n",
            "d.kt" to "keySources[id] = KeySource.LEGACY_SEAL\n",
            "e.kt" to "val vk = SharedGrant.open(crypto, pub, priv, vaultId, sealed)\n",
            "f.kt" to "val p = src != Account.KeySource.SIGNED_GRANT && src != Account.KeySource.LEGACY_SEAL\n", // a comparison
            "g.kt" to "when (s) {\n    KeySource.LEGACY_SEAL -> false\n}\nval x = keySources[v] == KeySource.LEGACY_SEAL\n", // comparisons
            sharedGrantFile to "fun open(crypto: CryptoProvider): ByteArray = SharedGrant.open(crypto)\n", // its own file
            "h.kt" to "// keySources[x] = KeySource.LEGACY_SEAL when signedGrant\n", // a comment
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt", "e.kt"), promotionHits(planted))
    }

    @Test
    fun thePromotionAndTheV1KeyAreGoneFromEveryProductFile() {
        assertEquals(emptyList(), promotionHits(productSources()), "a v1 key promoted, made, or a v1 grant opened, in a product file")
    }

    // ------------------------------------------------------------------ 3. no reader opens the 0x01 form

    private val oldOpen = Regex("""\bSealed\s*\.\s*(?:shared\s*\.\s*)?(?:open|isKnown)\s*\(|\.\s*sealOpen\s*\(""")

    /** What a server file may not do with a grant: open anything sealed, or name the grant's purpose. */
    private val serverGrantRead = Regex("""\b(?:VaultGrant|SignedGrant|SharedGrant|HybridSeal|Sealed)\s*\.\s*open\s*\(|\.\s*sealOpen\s*\(|\bHybridPurpose\s*\.\s*GRANT\b""")

    /** What a command-line tool file may not do: read a grant itself instead of through core's engine. */
    private val cliGrantRead = Regex("""\b(?:VaultGrant|SignedGrant|SharedGrant)\s*\.\s*open\s*\(|\bHybridPurpose\s*\.\s*GRANT\b""")

    private fun readerHits(files: Map<String, String>): List<String> = files.filter { (rel, t) ->
        val c = code(t)
        when {
            rel == vaultGrantFile || rel == signedGrantFile || rel == engineFile -> oldOpen.containsMatchIn(c)
            rel.startsWith("server/src/main/") -> serverGrantRead.containsMatchIn(c)
            rel.startsWith("tools/andvari-cli/src/main/") -> cliGrantRead.containsMatchIn(c)
            else -> false
        }
    }.keys.toList()

    @Test
    fun theReaderScannerFindsPlantedReads() {
        val planted = mapOf(
            vaultGrantFile to "if (!Sealed.isKnown(sealed)) return refuse(x)\nval f = Sealed.open(crypto, pub, priv, sealed)\n",
            signedGrantFile to "val f = crypto.sealOpen(pub, priv, sealed.copyOfRange(1, sealed.size))\n",
            engineFile to "val g = Sealed.open(crypto, a, b, c)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/Planted.kt" to "val p = HybridPurpose.GRANT\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/Planted2.kt" to "val f = VaultGrant.open(crypto, a, b, c, d, e, f, g, h)\n",
            "tools/andvari-cli/src/main/kotlin/io/silencelen/andvari/cli/Planted.kt" to "val g = SignedGrant.open(crypto, a)\n",
            "tools/andvari-cli/src/main/kotlin/io/silencelen/andvari/cli/Fine.kt" to "val s = Sealed.algorithmOf(blob)\nval r = logs.adoption(v)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/Fine.kt" to "if (grant.length > GRANT_MAX) badRequest(x)\n",
            "$core/client/Elsewhere.kt" to "val f = Sealed.open(crypto, a, b, c)\n", // not a grant reader: not this check's
        )
        assertEquals(
            listOf(
                vaultGrantFile, signedGrantFile, engineFile,
                "server/src/main/kotlin/io/silencelen/andvari/server/Planted.kt",
                "server/src/main/kotlin/io/silencelen/andvari/server/Planted2.kt",
                "tools/andvari-cli/src/main/kotlin/io/silencelen/andvari/cli/Planted.kt",
            ),
            readerHits(planted),
        )
    }

    @Test
    fun noGrantReaderOpensThe01Form_theServerReadsNoGrant_andTheCliReadsGrantsOnlyThroughCore() {
        val files = productSources()
        assertTrue(vaultGrantFile in files, "the grant reader is where the tests look for it")
        assertTrue(engineFile in files, "the engine is where the tests look for it")
        assertEquals(emptyList(), readerHits(files), "a grant reader opens the 0x01 form, the server reads a grant, or the tool reads one itself")
    }

    // ------------------------------------------------------------------ 4. grants are written only as 0x02

    private val oldGrantWriter = Regex("""\b(?:SignedGrant|SharedGrant)\s*\.\s*seal\s*\(""")
    private val oldSeal = Regex("""\bSealed\s*\.\s*(?:shared\s*\.\s*)?seal\s*\(|\.\s*sealTo\s*\(""")
    private val writerAllowed = setOf(oldVectorWriter, debugSelfCheck)

    private fun writerHits(files: Map<String, String>): List<String> = files.filter { (rel, t) ->
        val c = code(t)
        (rel !in writerAllowed && oldGrantWriter.containsMatchIn(c)) ||
            ((rel == vaultGrantFile || rel == signedGrantFile || rel == engineFile) && oldSeal.containsMatchIn(c))
    }.keys.toList()

    @Test
    fun theWriterScannerFindsPlantedWriters() {
        val planted = mapOf(
            "$core/client/Account.kt" to "Bytes.toB64(SignedGrant.seal(crypto, pinKey, sign(st)))\n",
            "$core/client/Other.kt" to "val s = SharedGrant.seal(crypto, pub, vaultId, vk)\n",
            vaultGrantFile to "return Sealed.seal(crypto, memberKey, frame)\n",
            engineFile to "val g = crypto.sealTo(key, frame)\n",
            oldVectorWriter to "put(\"sealedB64\", b64(SharedGrant.seal(crypto, member.publicKey, vaultId, vk)))\n",
            "$core/app/SaveQueue.kt" to "val b = crypto.sealTo(pub, record)\n", // a local record: not a grant
        )
        assertEquals(listOf("$core/client/Account.kt", "$core/client/Other.kt", vaultGrantFile, engineFile), writerHits(planted))
    }

    @Test
    fun noProductFileWritesAGrantInTheOldForm() {
        assertEquals(emptyList(), writerHits(productSources()), "a grant written as 0x01 (or v1) by a product file")
    }

    @Test
    fun theGrantFileSealsAndOpensWithTheHybridSealUnderPurposeGrant_andNamesNoOtherPurpose() {
        val c = code(requireNotNull(productSources()[vaultGrantFile]))
        assertTrue(Regex("""\bHybridSeal\s*\.\s*seal\s*\(""").containsMatchIn(c), "VaultGrant.kt seals with the hybrid seal")
        assertTrue(Regex("""\bHybridSeal\s*\.\s*open\s*\(""").containsMatchIn(c), "VaultGrant.kt opens with the hybrid seal")
        assertTrue(Regex("""\bHybridPurpose\s*\.\s*GRANT\b""").containsMatchIn(c), "VaultGrant.kt names purpose grant")
        assertTrue(!Regex("""\bHybridPurpose\s*\.\s*(?:RECOVERY_COPY|RECOVERY_ANSWER|DEVICE_LINK_OUTER|fromAscii)\b""").containsMatchIn(c),
            "VaultGrant.kt names no other purpose and takes none from text")
    }

    // ------------------------------------------------------------------ 5. the vault key's copy in GrantFields is wiped

    private fun grantFieldsUnwiped(files: Map<String, String>): List<String> = files.filter { (rel, _) -> rel != vaultGrantFile }.mapNotNull { (rel, t) ->
        val c = code(t)
        val made = Regex("""\bGrantFields\s*\(""").findAll(c).count()
        if (made == 0) return@mapNotNull null
        val bound = Regex("""\bval\s+(\w+)\s*=\s*GrantFields\s*\(""").findAll(c).map { it.groupValues[1] }.toList()
        val wiped = bound.size == made && bound.all { n -> Regex("""\b${Regex.escape(n)}\s*\.\s*wipe\s*\(\s*\)""").containsMatchIn(c) }
        if (wiped) null else rel
    }

    @Test
    fun theGrantFieldsScannerFindsPlantedCopies() {
        val planted = mapOf(
            "a.kt" to "val frame = VaultGrant.sign(crypto, s, GrantFields(me, to, key, id, grantId, at, vk))\n",
            "b.kt" to "val fields = GrantFields(me, to, key, id, grantId, at, vk)\nval frame = VaultGrant.sign(crypto, s, fields)\n",
            "c.kt" to "val fields = GrantFields(me, to, key, id, grantId, at, vk)\ntry { sign(fields) } finally { fields.wipe() }\n",
            "d.kt" to "val f = GrantFields(a, b, c, d, e, 1, vk)\nf.wipe()\nval g = sign(GrantFields(a, b, c, d, e, 1, vk))\n",
            vaultGrantFile to "class GrantFields(\n    val from: String,\n)\n",
            "e.kt" to "import io.silencelen.andvari.core.trust.GrantFields\n",
        )
        assertEquals(listOf("a.kt", "b.kt", "d.kt"), grantFieldsUnwiped(planted))
    }

    @Test
    fun everyCopyOfAVaultKeyInGrantFieldsIsWiped() {
        assertEquals(emptyList(), grantFieldsUnwiped(productSources()), "a GrantFields (a copy of the vault key) that is never wiped")
    }
}
