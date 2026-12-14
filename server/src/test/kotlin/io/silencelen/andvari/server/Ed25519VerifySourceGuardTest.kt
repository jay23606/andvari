package io.silencelen.andvari.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The signing sign-in, test 2 (strict libsodium verification only): no product source may verify an Ed25519 signature with Bouncy Castle
 * (`Ed25519Signer` in verify mode or `verifySignature`, `org.bouncycastle.math.ec.rfc8032.Ed25519.verify*`,
 * `Ed25519PublicKeyParameters.verify`) or with JCA (`Signature.getInstance("Ed25519" | "EdDSA")`, or `initVerify` in a
 * file that names either algorithm). Bouncy Castle 1.87 accepts a small-order R that libsodium refuses; every verify
 * goes through libsodium's strict `crypto_sign_verify_detached`. Signing with Bouncy Castle is allowed (the bytes are
 * the same), and the vector tools are out of scope (tools/signin-vectors, tools/vector-gen).
 *
 * Scanned: every non-test source set of the product: server/src/main; core/src/<any>Main and core/src/jvmShared;
 * app-<any>/src/<any set without "test" in its name>; tools/<any>/src/<any set without "test" or "fixtures">. Comments
 * are stripped first (a KDoc may name what it forbids). The scanner's own patterns are proven on samples below, so a
 * guard that silently matches nothing fails.
 */
class Ed25519VerifySourceGuardTest {
    object Scan {
        val EXCLUDED_TOOLS = setOf("signin-vectors", "vector-gen")
        private val EXT = setOf("kt", "kts", "java")

        private val bcSigner = Regex("""\bEd25519(ph|ctx)?Signer\b""")
        private val bcVerifyMode = Regex("""\.init\s*\(\s*false\b""")
        private val bcVerifyCall = Regex("""\bverifySignature\s*\(""")
        private val rfc8032 = Regex("""\brfc8032\b""")
        private val rfc8032Verify = Regex("""\bEd25519\s*\.\s*verify\w*\s*\(""")
        private val bcPubParams = Regex("""\bEd25519PublicKeyParameters\b""")
        private val anyVerifyCall = Regex("""\.verify\s*\(""")
        private val jcaGetInstance = Regex("""\bSignature\s*\.\s*getInstance\s*\(\s*"(?i:ed25519|eddsa)"""")
        private val jcaAlgName = Regex(""""(?i:ed25519|eddsa)"""")
        private val jcaInitVerify = Regex("""\binitVerify\s*\(""")

        /** The source with block and line comments removed (not string-aware; good enough for a guard). */
        fun stripComments(src: String): String =
            src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { it.replace(Regex("""//.*$"""), "") }

        /** What [text] does that the rule forbids, one line per finding. */
        fun findings(where: String, text: String): List<String> {
            val src = stripComments(text)
            fun lineOf(r: Regex): Int = src.substring(0, r.find(src)!!.range.first).count { it == '\n' } + 1
            val out = ArrayList<String>()
            if (bcSigner.containsMatchIn(src)) {
                if (bcVerifyMode.containsMatchIn(src)) out += "$where:${lineOf(bcVerifyMode)}: Bouncy Castle Ed25519 signer initialised to VERIFY"
                if (bcVerifyCall.containsMatchIn(src)) out += "$where:${lineOf(bcVerifyCall)}: Bouncy Castle Ed25519Signer.verifySignature"
            }
            if (rfc8032.containsMatchIn(src) && rfc8032Verify.containsMatchIn(src)) out += "$where:${lineOf(rfc8032Verify)}: Bouncy Castle rfc8032 Ed25519.verify"
            if (bcPubParams.containsMatchIn(src) && anyVerifyCall.containsMatchIn(src)) out += "$where:${lineOf(anyVerifyCall)}: Bouncy Castle Ed25519PublicKeyParameters.verify"
            if (jcaGetInstance.containsMatchIn(src)) out += "$where:${lineOf(jcaGetInstance)}: JCA Signature.getInstance(\"Ed25519\"/\"EdDSA\")"
            if (jcaAlgName.containsMatchIn(src) && jcaInitVerify.containsMatchIn(src)) out += "$where:${lineOf(jcaInitVerify)}: JCA initVerify beside an Ed25519/EdDSA name"
            return out
        }

        fun repoRoot(): File = listOf(File(".."), File(".")).map { it.canonicalFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "server/src/main").isDirectory }
            ?: error("the repository root (settings.gradle.kts beside server/) is neither . nor ..")

        private fun nonTestSets(src: File): List<File> =
            src.listFiles()?.filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) && !it.name.contains("fixtures", ignoreCase = true) && !it.name.contains("StandIns") }.orEmpty()

        fun productSourceDirs(root: File): List<File> {
            val out = ArrayList<File>()
            out += File(root, "server/src/main")
            out += File(root, "core/src").listFiles()?.filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") }.orEmpty()
            for (app in root.listFiles()?.filter { it.isDirectory && it.name.startsWith("app-") }.orEmpty()) out += nonTestSets(File(app, "src"))
            for (tool in File(root, "tools").listFiles()?.filter { it.isDirectory && it.name !in EXCLUDED_TOOLS }.orEmpty()) out += nonTestSets(File(tool, "src"))
            return out.filter { it.isDirectory }
        }

        fun sourceFiles(dirs: List<File>): List<File> = dirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension in EXT }.toList() }
    }

    @Test
    fun noProductSource_verifiesEd25519_withBouncyCastleOrJca() {
        val root = Scan.repoRoot()
        val dirs = Scan.productSourceDirs(root)
        val names = dirs.map { it.relativeTo(root).path.replace('\\', '/') }
        for (must in listOf("server/src/main", "core/src/commonMain", "core/src/jvmMain")) assertTrue(must in names, "the guard must scan $must; it scans $names")
        assertTrue(names.none { it.startsWith("tools/signin-vectors") || it.startsWith("tools/vector-gen") }, "the vector tools are out of scope")
        val files = Scan.sourceFiles(dirs)
        assertTrue(files.size >= 50, "the guard found only ${files.size} source files under $names: the scan is not looking where the code is")
        val found = files.flatMap { f -> Scan.findings(f.relativeTo(root).path, f.readText()) }
        assertEquals(emptyList(), found, "Ed25519 verification outside libsodium (strict libsodium verification only); use the server's libsodium proof check")
    }

    /** The scanner bites: each forbidden form is found, signing with Bouncy Castle and a forbidden name in a comment are not. */
    @Test
    fun theScanner_findsEachForbiddenForm_andAllowsSigning() {
        val forbidden = mapOf(
            "bc signer verify mode" to "import org.bouncycastle.crypto.signers.Ed25519Signer\nval v = Ed25519Signer(); v.init(false, Ed25519PublicKeyParameters(pub, 0))",
            "bc verifySignature" to "val v = org.bouncycastle.crypto.signers.Ed25519Signer()\nval ok = v.verifySignature(sig)",
            "bc ph signer" to "val v = Ed25519phSigner(ByteArray(0))\nv.init( false , p)",
            "rfc8032 import" to "import org.bouncycastle.math.ec.rfc8032.Ed25519\nfun f() = Ed25519.verify(sig, 0, pk, 0, m, 0, m.size)",
            "rfc8032 fqn" to "val ok = org.bouncycastle.math.ec.rfc8032.Ed25519 . verifyPrehash(sig, 0, pk, 0, null, ph)",
            "bc public key params" to "val ok = Ed25519PublicKeyParameters(pk, 0).verify(Ed25519.Algorithm.Ed25519, null, m, 0, m.size, sig, 0)",
            "jca ed25519" to "val s = java.security.Signature.getInstance(\"Ed25519\")",
            "jca eddsa with provider" to "val s = Signature.getInstance( \"EdDSA\", \"BC\")",
            "jca lowercase" to "Signature.getInstance(\"ed25519\")",
            "jca via a constant" to "const val ALG = \"Ed25519\"\nfun f(s: java.security.Signature) { s.initVerify(pub) }",
        )
        for ((name, src) in forbidden) assertTrue(Scan.findings(name, src).isNotEmpty(), "the guard misses: $name")
        val allowed = mapOf(
            "bc signing" to "val s = Ed25519Signer(); s.init(true, Ed25519PrivateKeyParameters(seed, 0)); s.update(m, 0, m.size); val sig = s.generateSignature()",
            "rfc8032 signing" to "import org.bouncycastle.math.ec.rfc8032.Ed25519\nEd25519.sign(sk, 0, m, 0, m.size, sig, 0)",
            "a comment naming it" to "// never Ed25519Signer.verifySignature, never Signature.getInstance(\"Ed25519\")\n/* nor Ed25519.verify of rfc8032 */\nval x = 1",
            "libsodium verify" to "val ok = sodium.cryptoSignVerifyDetached(sig, m, m.size, pk)",
        )
        for ((name, src) in allowed) assertEquals(emptyList(), Scan.findings(name, src), "the guard must allow: $name")
    }
}
