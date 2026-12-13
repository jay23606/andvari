package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the account's ML-KEM key (spec 01 §5, §5.6), over the main sources of core (every
 * source set that ships, the iPhone's included), the Android and desktop apps, the iPhone app's Swift targets, the
 * command-line tool and the server:
 *
 * 1. `AccountKem` (making an account's ML-KEM pair from a seed) is named only in core's crypto package, `AccountOpen.kt`
 *    and the seam's closed list ([Seam.ACCOUNT_KEM_SITES]).
 * 2. A decapsulation or a dk check (`decaps(`, `dkPasses(`, `MlKem768.keypairFromSeed(`) is named only in core's crypto
 *    package, `AccountOpen.kt` and [Seam.DECAPSULATION_SITES] (empty).
 * 3. The account's ML-KEM pair ([Seam.KEM_FIELD]) is read only in `AccountOpen.kt` and in each file of
 *    [Seam.KEM_FIELD_SITES], there by its one named expression, exactly once.
 * 4. No file of the apps, the iPhone app, the command-line tool, the server or core's iPhone-only code outside its crypto
 *    package names any of these, the engine, or a guarded key pair at all.
 * 5. `OpenedAccount` declares its ML-KEM pair once, not public, as a guarded pair, and keeps no constructor property of it.
 *
 * The account ID's own guard (no account ID made the old way) goes with the version-3 genesis, which moves the account ID
 * to F3: `AccountIdOldFormSourceGuardTest`.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted files,
 * so a scanner that finds nothing because it is broken goes red. Change a list, pattern or assertion only with a written
 * security review.
 */
class KeysAccountIdSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"
    private val accountOpen = core + "client/onboard/AccountOpen.kt"

    /** The main source roots scanned (every one must exist). */
    private val roots = listOf(
        "core/src/commonMain", "core/src/jvmMain", "core/src/jvmShared", "core/src/androidMain", "core/src/iosMain",
        "app-android/src/main", "app-desktop/src/main", "tools/andvari-cli/src/main", "server/src/main",
        "app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari",
    )

    /** Roots that may not exist in every checkout layout; scanned when they do. */
    private val optionalRoots = listOf("core/src/iosArm64Main", "core/src/iosSimulatorArm64Main")

    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    /** A test or test-machinery path, even inside a scanned root (the iPhone app's `...Tests` folders). */
    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel)

    /** Every scanned Kotlin and Swift file, by its path from the repository root. */
    private fun mainSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (r in roots + optionalRoots) {
            val dir = repo.resolve(r)
            if (r in roots) assertTrue(dir.isDirectory, "the scan found $r")
            if (!dir.isDirectory) continue
            dir.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension == "kt" || it.extension == "swift") }.forEach { f ->
                val rel = f.relativeTo(repo).invariantSeparatorsPath
                if (!isTestPath(rel)) out[rel] = f.readText()
            }
        }
        assertTrue(out.size > 300, "the walk found the main sources (${out.size} files)")
        assertTrue(accountOpen in out, "the walk reached AccountOpen.kt")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    /** Core's crypto package itself, in any source set; not its subpackages. */
    private fun inCoreCrypto(rel: String) = Regex("""^core/src/[^/]+/kotlin/io/silencelen/andvari/core/crypto/[^/]+\.kt$""").matches(rel)

    private fun hits(files: Map<String, String>, pattern: Regex, allowed: (String) -> Boolean): List<String> =
        files.filter { (rel, text) -> !allowed(rel) && pattern.containsMatchIn(code(text)) }.keys.toList()

    // ------------------------------------------------------------------ 1. AccountKem

    private val accountKem = Regex("""\bAccountKem\b""")

    private fun accountKemHits(files: Map<String, String>) =
        hits(files, accountKem) { inCoreCrypto(it) || it == accountOpen || it in Seam.ACCOUNT_KEM_SITES }

    @Test fun theAccountKemScannerFindsAPlantedUse() {
        val planted = mapOf(
            core + "client/session/Planted.kt" to "val p = AccountKem.fromIdentitySeed(crypto, seed)\n",
            "app-desktop/src/main/kotlin/Planted.kt" to "import io.silencelen.andvari.core.crypto.AccountKem\n",
            core + "client/session/Comment.kt" to "// AccountKem is not for this file\n",
            core + "crypto/IdentityF3.kt" to "object AccountKem {}\n",
            accountOpen to "val kem = AccountKem.fromIdentitySeed(crypto, seed)\n",
        )
        assertEquals(listOf(core + "client/session/Planted.kt", "app-desktop/src/main/kotlin/Planted.kt"), accountKemHits(planted))
    }

    @Test fun accountKemIsNamedOnlyWhereAnAccountsSeedIsOpened() {
        assertEquals(emptyList(), accountKemHits(mainSources()), "names AccountKem outside core's crypto package, AccountOpen.kt and the closed list")
    }

    // ------------------------------------------------------------------ 2. decapsulation and dk checks

    private val decapsulation = Regex("""\bdecaps\s*\(|\bdkPasses\s*\(|\bMlKem768\s*\.\s*keypairFromSeed\s*\(""")

    private fun decapsulationHits(files: Map<String, String>) =
        hits(files, decapsulation) { inCoreCrypto(it) || it == accountOpen || it in Seam.DECAPSULATION_SITES }

    @Test fun theDecapsulationScannerFindsAPlantedUse() {
        val planted = mapOf(
            core + "client/items/Planted.kt" to "val ss = MlKem768.decaps(crypto, dk, ct)\n",
            "server/src/main/kotlin/Planted.kt" to "if (MlKem768.dkPasses(dk)) x()\n",
            "tools/andvari-cli/src/main/kotlin/Planted.kt" to "val p = MlKem768 . keypairFromSeed(crypto, s)\n",
            core + "client/items/Fine.kt" to "val ok = MlKem768.ekPasses(ek)\n",
            "core/src/jvmShared/kotlin/io/silencelen/andvari/core/crypto/Engine.kt" to "override fun decaps(dk: ByteArray, ct: ByteArray) = x\n",
        )
        assertEquals(
            listOf(core + "client/items/Planted.kt", "server/src/main/kotlin/Planted.kt", "tools/andvari-cli/src/main/kotlin/Planted.kt"),
            decapsulationHits(planted),
        )
    }

    @Test fun nothingOutsideCoreCryptoDecapsulatesOrChecksADk() {
        assertEquals(emptyList(), decapsulationHits(mainSources()), "a decapsulation or dk check outside core's crypto package and AccountOpen.kt")
    }

    // ------------------------------------------------------------------ 3. the account's ML-KEM pair

    private val kemField = Regex("""\.\s*${Seam.KEM_FIELD}\b""")

    /**
     * Files that read the pair outside `AccountOpen.kt`, other than a file of [Seam.KEM_FIELD_SITES] whose one read is
     * its named expression, held exactly once.
     */
    private fun kemFieldHits(files: Map<String, String>): List<String> = files.filter { (rel, text) ->
        val c = code(text)
        val reads = kemField.findAll(c).count()
        val expression = Seam.KEM_FIELD_SITES[rel]
        when {
            rel == accountOpen || reads == 0 -> false
            expression == null -> true
            else -> reads != 1 || Regex("""(?<![\w.])${Regex.escape(expression)}\b""").findAll(c).count() != 1
        }
    }.keys.toList()

    @Test fun theKemFieldScannerFindsAPlantedRead() {
        val f = Seam.KEM_FIELD
        val (engineVault, storedLogs) = Seam.KEM_FIELD_SITES.keys.toList()
        val planted = mapOf(
            core + "app/engine/Planted.kt" to "val dk = open.account.$f.use { it.privateKey.size }\n",
            core + "client/link/Planted.kt" to "val ek = account\n    .$f.publicKey\n",
            core + "client/link/Other.kt" to "val k = record.${f}Key\n",
            accountOpen to "fun x() = this.$f.publicKey\n",
            // A named file with a second read beside its hand-over, and one whose read is not its named expression.
            engineVault to "val logs = StoredVaultLogs(account.$f)\nval n = account.$f.use { it.privateKey.size }\n",
            storedLogs to "val logs = StoredVaultLogs(open.account.$f)\n",
        )
        assertEquals(listOf(core + "app/engine/Planted.kt", core + "client/link/Planted.kt", engineVault, storedLogs), kemFieldHits(planted))
        val handOvers = mapOf(engineVault to "val logs = StoredVaultLogs(x, account.$f, y)\n", storedLogs to "f(account.$f)\n")
        assertEquals(emptyList(), kemFieldHits(handOvers), "the named hand-over, once, passes")
    }

    @Test fun theAccountsKemPairIsReadOnlyInTheAccountsOwnFile() {
        assertEquals(emptyList(), kemFieldHits(mainSources()), "reads the account's ML-KEM pair outside AccountOpen.kt")
    }

    // ------------------------------------------------------------------ 4. the apps, the iPhone app, the tool and the server

    private val outsideCoreNames = Regex(
        """\bAccountKem\b|\bMlKemEngine(?:Access)?\b|\bmlKem768\s*\(|\bdecaps\s*\(|\bdkPasses\s*\(|""" +
            """\bMlKem768\s*\.\s*(?:keypairFromSeed|encaps|decaps)\b|\bGuardedKeyPair\b|\.\s*${Seam.KEM_FIELD}\b""",
    )

    private fun outsideCore(rel: String): Boolean =
        rel.startsWith("app-android/") || rel.startsWith("app-desktop/") || rel.startsWith("app-ios/") || rel.startsWith("server/") ||
            rel.startsWith("tools/andvari-cli/") || (Regex("""^core/src/ios[^/]*Main/""").containsMatchIn(rel) && !inCoreCrypto(rel))

    private fun outsideCoreHits(files: Map<String, String>) = hits(files, outsideCoreNames) { !outsideCore(it) }

    @Test fun theOutsideScannerFindsAPlantedReach() {
        val f = Seam.KEM_FIELD
        val planted = mapOf(
            "app-android/src/main/kotlin/A.kt" to "val p: GuardedKeyPair = x\n",
            "app-ios/Andvari/B.swift" to "let ek = session.account.$f.publicKey\n",
            "server/src/main/kotlin/C.kt" to "val e = crypto.mlKem768 ()\n",
            "tools/andvari-cli/src/main/kotlin/D.kt" to "val p = AccountKem.fromIdentitySeed(c, s)\n",
            "core/src/iosMain/kotlin/io/silencelen/andvari/core/app/E.kt" to "val ss = MlKem768.decaps(c, dk, ct)\n",
            "core/src/iosMain/kotlin/io/silencelen/andvari/core/crypto/SodiumCryptoProvider.kt" to "override fun mlKem768(): MlKemEngineAccess = a\n",
            "server/src/main/kotlin/F.kt" to "val f3 = IdentityF3.fromEkHash(crypto, pub, h, IdentityF3.EMPTY_PLACE)\n",
            core + "client/G.kt" to "val p: GuardedKeyPair = x\n",
        )
        assertEquals(
            listOf(
                "app-android/src/main/kotlin/A.kt", "app-ios/Andvari/B.swift", "server/src/main/kotlin/C.kt",
                "tools/andvari-cli/src/main/kotlin/D.kt", "core/src/iosMain/kotlin/io/silencelen/andvari/core/app/E.kt",
            ),
            outsideCoreHits(planted),
        )
    }

    @Test fun noAppToolOrServerReachesTheAccountsMlKemKey() {
        assertEquals(emptyList(), outsideCoreHits(mainSources()), "an app, the iPhone app, the command-line tool or the server reaches the ML-KEM key")
    }

    // ------------------------------------------------------------------ 5. the declaration in OpenedAccount

    @Test fun theOpenedAccountDeclaresItsKemPairOnceNotPublicAndGuarded() {
        val text = repo.resolve(accountOpen).readText()
        val body = text.substringAfter("class OpenedAccount internal constructor(").substringBefore("\n/** What [AccountOpen.openWithPassword]")
        val f = Seam.KEM_FIELD
        val decl = Regex("""(?m)^\s*(?:(?:internal|private|public|protected)\s+)?(?:val|var)\s+$f\b[^\n]*""").findAll(code(body)).map { it.value.trim() }.toList()
        assertEquals(1, decl.size, "one declaration of $f in OpenedAccount: $decl")
        val d = decl.single()
        assertTrue(d.startsWith("internal ") || d.startsWith("private "), "OpenedAccount.$f is not public: $d")
        assertTrue("Guarded" in d, "OpenedAccount.$f is a guarded key pair, never a bare one: $d")
        val header = body.substringBefore(") {")
        assertTrue(Regex("""(?:val|var)\s+$f\s*:""").find(header) == null, "the constructor takes the pair but keeps none as a property: $header")
    }
}
