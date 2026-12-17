package io.silencelen.andvari.core.crypto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The raw ML-KEM-768 engine and the provider's accessor for it are reached only from core's crypto code: everything
 * else goes through [MlKem768], which checks every input before an engine sees it. Kotlin's `internal` keeps other
 * modules out, but every package of core (and a module compiled as core's friend, or a Java file, which sees internal
 * names as public) could still call them, so this test reads every Kotlin (.kt, .kts) and Java file of the repository
 * and fails on any file outside the allowed places that names the engine or its accessor. Bouncy Castle's engine
 * object may be named only by its own file, the provider that holds it and its test. Bouncy Castle itself, in any
 * form, may be named in even fewer places: the engine's file, its test, the separate vector maker, and the build's
 * pin, which may name only the library's group. Outside them the matcher also refuses ML-KEM, X-Wing and hybrid KEM
 * class names, and the JCA road that names no Bouncy Castle class at all: any `getInstance(` asked by a literal
 * algorithm name for ML-KEM, Kyber or X-Wing in any case, in a plain or a raw string, whatever class name (an alias,
 * or none after a static import) stands before it; ML-KEM's object identifiers in any literal; a service loader
 * asked for security providers, which hands out Bouncy Castle's provider without its name; and the JDK's own KEM
 * class, which newer JDKs back with an ML-KEM of their own.
 *
 * Every file is read after its backslash-u escapes are decoded, as the Java compiler reads a Java file, so a name
 * escaped in a Java file or in a Kotlin string is still seen.
 *
 * This guard is a fence against ordinary and accidental use, not proof against someone who sets out to hide a call:
 * that is caught by review. Out of its reach, among others: a class or algorithm name built as a string at run time
 * (by concatenation or a string template) or held in a constant and passed on; reflection; a provider or a service
 * loader's class asked for under another name; a comment put between the parts of a name; a literal name or object
 * identifier inside the other source guards' string literals or comments (see [otherGuards]); and code in other languages (the
 * iPhone app's Swift and the web's TypeScript are left to guards of their own).
 *
 * The names are put together below, so that this file does not name them itself.
 */
class KemEngineReachGuardTest {
    private val engineName = "MlKem" + "Engine"
    private val accessorName = "mlKem" + "768"
    private val bcEngine = "BouncyCastle" + "MlKem"
    private val bcPrefix = "ML" + "KEM"
    private val bcKeyClass = bcPrefix + "PrivateKeyParameters"
    private val bcPackage = "org." + "bouncycastle"
    private val bcProvider = "BouncyCastle" + "Provider"
    private val xWing = "X" + "Wing"
    private val hybridKem = "Hybrid" + "KEM"
    private val jdkKem = "javax.crypto." + "KEM"
    private val bare = "get" + "Instance("
    private val get = ".$bare"
    private val esc = "\\" + "u"
    private val loader = "Service" + "Loader"
    private val mlKemOid = "2.16.840." + "1.101.3.4.4."

    /** The engine and its accessor. */
    private val reference = Regex("\\b$engineName\\b|\\b$accessorName\\b")

    /** Bouncy Castle's engine object, or any name made from it. */
    private val bcEngineReference = Regex("\\b$bcEngine\\w*")

    /** ML-KEM's object identifiers (512, 768, 1024), with no digit after the last one. */
    private val oidRule = mlKemOid.replace(".", "\\.") + "[123](?![\\d])"

    /** The algorithm names asked of the JCA that mean ML-KEM, Kyber or X-Wing in any case, or ML-KEM's identifiers. */
    private val jcaNames = "(?:(?i:ml[-_ ]?kem|kyber|x[-_ ]?wing)|$oidRule)"

    /** `getInstance(` with any class name or none before it, asked by a literal (any run of quotes) for [jcaNames]. */
    private val jcaCall = Regex("\\b${bare.dropLast(1)}\\s*\\(\\s*\"+[^\"]*$jcaNames")

    /**
     * Bouncy Castle in any form (its package, with spaces or quoted names around the dot; any of its providers), a
     * name that holds the ML-KEM, X-Wing or hybrid KEM class names anywhere inside it, the JDK's KEM class, the JCA
     * asked by a literal name for ML-KEM, Kyber or X-Wing (also when the call itself sits in a string, its quotes
     * escaped), ML-KEM's object identifiers anywhere, and a service loader asked for security providers.
     */
    private val bouncyCastle = Regex(
        listOf(
            "\\borg`?\\s*\\.\\s*`?bouncy" + "castle\\b",
            "BouncyCastle" + "\\w*Provider",
            bcPrefix,
            xWing,
            hybridKem,
            "\\bjavax\\s*\\.\\s*crypto\\s*\\.\\s*" + "KEM",
            "\\b${bare.dropLast(1)}\\s*\\(\\s*\\\\?\"+[^\"]*$jcaNames",
            "(?<![\\d])$oidRule",
            "\\b$loader\\b[^;]{0,160}\\bProvider\\b",
        ).joinToString("|"),
    )

    /** Kotlin or Java string literals (raw, plain) and character literals, which the other source guard's planted texts sit in. */
    private val stringLiteral = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\u[0-9a-fA-F]{4}|\\\\.|[^'\\\\\\n])'")

    /**
     * The other source guard's string literals and comments, matched in one pass from the left so that a quote inside a
     * comment or a comment mark inside a string is read as what it sits in. Its comments describe the names it guards.
     */
    private val literalOrComment = Regex("${stringLiteral.pattern}|//[^\\n]*|/\\*[\\s\\S]*?\\*/")

    /** The build's pin of the jar, which may name Bouncy Castle's group as a string and nothing else of it. */
    private val pinFile = "gradle/bcprov-pin.gradle.kts"
    private val pinGroup = "\"" + bcPackage + "\""

    private val crypto = "io/silencelen/andvari/core/crypto/"

    /**
     * Other source guards, whose planted texts name the engine, its accessor, Bouncy Castle's engine object and
     * Bouncy Castle's classes on purpose, and whose comments describe them: the hybrid seal's guard in core's JVM tests
     * and the sign-in verify guard in the server's tests. Each is read the same way. First, a `getInstance(` asked by a
     * literal (an unescaped quote) for ML-KEM anywhere in its text is refused, even inside one of its literals. Then
     * its string and character literals and its comments are left out before the other rules are applied, so its own
     * code is read like any other file's: a real Bouncy Castle import there is still refused. What else it holds
     * inside a literal or a comment is not read: test-only files, never shipped, whose planted texts must be free to
     * name what they guard against.
     */
    private val otherGuards = setOf(
        "core/src/jvmTest/kotlin/${crypto}HybridSealSourceGuardTest.kt",
        "server/src/test/kotlin/io/silencelen/andvari/server/Ed25519VerifySourceGuardTest.kt",
    )
    private val allowedFolders = listOf(
        "core/src/commonMain/kotlin/$crypto",
        "core/src/jvmShared/kotlin/$crypto",
        "core/src/commonTest/kotlin/$crypto",
    )
    private val iosCrypto = "core/src/iosMain/kotlin/$crypto"
    private val allowedFiles = setOf(
        "${iosCrypto}SodiumCryptoProvider.kt",
        "core/src/iosTest/kotlin/io/silencelen/andvari/core/ios/IosMlKemEngineTest.kt",
        "core/src/jvmTest/kotlin/$crypto${bcEngine}WipeTest.kt",
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/client/onboard/KeysAccountIdRig.kt",
        "core/src/jvmTest/kotlin/io/silencelen/andvari/core/client/onboard/KeysAccountIdSourceGuardTest.kt",
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/client/onboard/GenesisV3OpenRig.kt",
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/trust/LinksV3Rig.kt",
        "core/src/commonTest/kotlin/io/silencelen/andvari/core/client/onboard/OperatorStepRig.kt",
    )

    /** The only files that may name Bouncy Castle's engine object: its own file, the provider that holds it, its test. */
    private val bcEngineFiles = setOf(
        "core/src/jvmShared/kotlin/$crypto$bcEngine.kt",
        "core/src/jvmShared/kotlin/${crypto}LazySodiumCryptoProvider.kt",
        "core/src/jvmTest/kotlin/$crypto${bcEngine}WipeTest.kt",
    )

    /**
     * The only files that may name Bouncy Castle at all: the engine's own file, its test, and the separate Java
     * programs that make the test vectors (the ML-KEM ones and the sign-in ones), which no module of the build
     * compiles or links.
     */
    private val bcAllowedFiles = setOf(
        "core/src/jvmShared/kotlin/$crypto$bcEngine.kt",
        "core/src/jvmTest/kotlin/$crypto${bcEngine}WipeTest.kt",
        "tools/pq-vectors/jvm/PqVectors.java",
        "tools/signin-vectors/jvm/SigninVectors.java",
    )

    /** Whether [path] (from the repository's root, with `/`) may name the engine or its accessor. */
    private fun allowed(path: String): Boolean {
        if (path in allowedFiles) return true
        if (path.startsWith(iosCrypto)) {
            val name = path.removePrefix(iosCrypto)
            if ('/' !in name && name.startsWith("CryptoProvider.") && name.endsWith(".kt")) return true
        }
        // Files directly in an allowed folder, not in a folder below it.
        return allowedFolders.any { path.startsWith(it) && '/' !in path.removePrefix(it) }
    }

    /** The guard's matcher: true when [source], the content of the file at [path], names the engine where it may not. */
    private fun refused(path: String, source: String): Boolean {
        val decoded = javaUnicodeDecoded(source)
        if (path in otherGuards && jcaCall.containsMatchIn(decoded)) return true
        val text = if (path in otherGuards) decoded.replace(literalOrComment, "\"\"") else decoded
        if (!allowed(path) && reference.containsMatchIn(text)) return true
        if (path !in bcEngineFiles && bcEngineReference.containsMatchIn(text)) return true
        if (path in bcAllowedFiles) return false
        return bouncyCastle.containsMatchIn(if (path == pinFile) text.replace(pinGroup, "") else text)
    }

    /**
     * [text] with its backslash-u escapes decoded, as the Java compiler reads a source file before anything else: a
     * backslash that follows an odd number of backslashes starts no escape, and an escape may hold more than one u.
     */
    private fun javaUnicodeDecoded(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var backslashes = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && backslashes % 2 == 0 && i + 1 < text.length && text[i + 1] == 'u') {
                var j = i + 1
                while (j < text.length && text[j] == 'u') j++
                val hex = text.substring(j, minOf(j + 4, text.length))
                if (hex.length == 4 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                    out.append(hex.toInt(16).toChar())
                    i = j + 4
                    backslashes = 0
                    continue
                }
            }
            backslashes = if (c == '\\') backslashes + 1 else 0
            out.append(c)
            i++
        }
        return out.toString()
    }

    @Test
    fun theMatcherFlagsAPlantedReferenceAndPassesTheAllowedPlaces() {
        val call = "val kem = crypto.$accessorName()"
        val type = "class Spy : $engineName {"
        assertTrue(refused("app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/Planted.kt", call))
        assertTrue(refused("core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Planted.kt", type))
        assertTrue(refused("core/src/commonMain/kotlin/io/silencelen/andvari/core/client/Planted.kt", "val f = CryptoProvider::$accessorName"))
        assertTrue(refused("core/src/commonMain/kotlin/${crypto}deeper/Planted.kt", type), "a folder below crypto is not crypto")
        assertTrue(refused("core/src/iosMain/kotlin/${crypto}Planted.kt", call))
        assertTrue(refused("core/src/jvmTest/kotlin/${crypto}Planted.kt", call))
        assertTrue(refused("tools/andvari-cli/src/test/kotlin/Planted.kt", type))

        assertFalse(refused("core/src/commonMain/kotlin/${crypto}MlKem768.kt", type))
        assertFalse(refused("core/src/jvmShared/kotlin/${crypto}${bcEngine}.kt", type))
        assertFalse(refused("core/src/iosMain/kotlin/${crypto}SodiumCryptoProvider.kt", call))
        assertFalse(refused("core/src/iosMain/kotlin/${crypto}CryptoProvider.ios.kt", call))
        assertFalse(refused("core/src/commonTest/kotlin/${crypto}MlKem768VectorTest.kt", type))
        assertFalse(refused("core/src/iosTest/kotlin/io/silencelen/andvari/core/ios/IosMlKemEngineTest.kt", call))
        // The checked wrapper is what everything else calls.
        assertFalse(refused("app-desktop/src/main/kotlin/Planted.kt", "MlKem768.encaps(crypto, ek)"))
        assertFalse(refused("app-desktop/src/main/kotlin/Planted.kt", "val engineName = \"mlKemSomething\""))
    }

    @Test
    fun theMatcherFlagsTheBouncyCastleEngineOutsideCoresCryptoCode() {
        val call = "val ss = $bcEngine.decaps(dk, ct)"
        assertTrue(refused("core/src/jvmMain/kotlin/io/silencelen/andvari/core/vault/Planted.kt", call), "a core package that is not crypto")
        assertTrue(refused("core/src/jvmShared/kotlin/io/silencelen/andvari/core/client/Planted.kt", call))
        assertTrue(refused("tools/hostile-harness/src/test/kotlin/io/silencelen/andvari/harness/Planted.kt", call), "a friend module")
        assertTrue(refused("server/src/main/java/io/silencelen/andvari/server/Planted.java", "byte[] ss = $bcEngine.INSTANCE.decaps(dk, ct);"), "a Java file")
        assertTrue(refused("core/src/jvmMain/kotlin/io/silencelen/andvari/core/vault/Planted.kt", "val e = ${bcEngine}Engine { it }"), "a name made from it")

        assertFalse(refused("core/src/jvmShared/kotlin/${crypto}LazySodiumCryptoProvider.kt", "MlKemEngineAccess($bcEngine)"))
        assertFalse(refused("core/src/jvmTest/kotlin/$crypto${bcEngine}WipeTest.kt", call))
    }

    @Test
    fun theMatcherFlagsTheBouncyCastleEngineElsewhereInTheCryptoFolder() {
        val call = "val ss = $bcEngine.decaps(dk, ct)"
        assertTrue(refused("core/src/jvmShared/kotlin/${crypto}SodiumHelpers.kt", call), "another file of the engine's folder")
        assertTrue(refused("core/src/commonMain/kotlin/${crypto}Planted.kt", "val e = ${bcEngine}Engine { it }"))
        assertTrue(refused("core/src/commonTest/kotlin/${crypto}Planted.kt", call))

        assertFalse(refused("core/src/jvmShared/kotlin/$crypto$bcEngine.kt", call))
        assertFalse(refused("core/src/jvmShared/kotlin/${crypto}LazySodiumCryptoProvider.kt", "lazy { MlKemEngineAccess($bcEngine) }"))
        // The engine and the accessor keep the folder rule.
        assertFalse(refused("core/src/jvmShared/kotlin/${crypto}SodiumHelpers.kt", "val kem = crypto.$accessorName().engine as $engineName"))
    }

    @Test
    fun theMatcherFlagsBouncyCastlesMlKemClassesOutsideTheEngineFile() {
        val use = "val key = $bcKeyClass(params, seed)"
        assertTrue(refused("core/src/jvmMain/kotlin/io/silencelen/andvari/core/vault/Planted.kt", use))
        assertTrue(refused("core/src/jvmShared/kotlin/${crypto}LazySodiumCryptoProvider.kt", use), "the crypto folder is not the engine's file")
        assertTrue(refused("tools/hostile-harness/src/test/kotlin/Planted.kt", "import $bcPackage.crypto.kems.${bcPrefix}Extractor"))
        assertTrue(refused("app-desktop/src/main/java/Planted.java", "new ${bcPrefix}Generator(random)"))
        assertTrue(refused("server/src/main/kotlin/Planted.kt", "val p = ${bcPrefix}Parameters.ml_kem_768"))
        assertTrue(refused("server/src/main/kotlin/Planted.kt", "${bcPrefix}PublicKeyParameters(p, ek)"))
        // The class-name rule has no word boundary before the name, so a name that holds it inside is refused too.
        assertTrue(refused("server/src/main/kotlin/Planted.kt", "// the hybrid group X25519${bcPrefix}768 of TLS 1.3"))

        assertFalse(refused("core/src/jvmShared/kotlin/${crypto}${bcEngine}.kt", use))
        assertFalse(refused("core/src/jvmTest/kotlin/${crypto}${bcEngine}WipeTest.kt", use))
        assertFalse(refused("tools/pq-vectors/jvm/PqVectors.java", "new $bcKeyClass(P, seed);"))
        // The product's own spelling of the scheme is not a Bouncy Castle name.
        assertFalse(refused("server/src/main/kotlin/Planted.kt", "val pair = MlKem768.keypairFromSeed(crypto, seed) // ML-KEM-768 of FIPS 203"))
        assertFalse(refused("server/src/main/kotlin/Planted.kt", "throw CryptoException(\"ML-KEM-768 is not available\")"))
    }

    @Test
    fun theMatcherFlagsEveryBouncyCastleNameOutsideItsFiles() {
        val desktop = "app-desktop/src/main/kotlin/Planted.kt"
        assertTrue(refused(desktop, "val k = key as BC${bcPrefix}PrivateKey"), "a key class with the name inside")
        assertTrue(refused(desktop, "fun f(k: BC${bcPrefix}PublicKey) = k.encoded"))
        assertTrue(refused(desktop, "import $bcPackage.jcajce.provider.asymmetric.mlkem.*"), "the JCA provider's package")
        assertTrue(refused(desktop, "import $bcPackage.crypto.digests.SHA3Digest"), "any class of the library")
        assertTrue(refused(desktop, "val k = $bcPackage.crypto.hpke.${xWing}KEM()"))
        assertTrue(refused(desktop, "val k: ${xWing}KEM = make()"), "X-Wing without its package")
        assertTrue(refused(desktop, "val p = ${hybridKem}PrivateKeyParameters(a, b)"), "the hybrid key without its package")
        assertTrue(refused(desktop, "Security.addProvider($bcProvider())"))
        assertTrue(refused(desktop, "import `org`." + "bouncycastle.crypto.kems.Planted"), "a quoted package name")
        assertTrue(refused("server/src/main/java/Planted.java", "org ." + " bouncycastle.crypto.params.Planted p;"), "spaces around the dot")
        assertTrue(refused("gradle/bcprov-pin.gradle.kts", "import $bcPackage.crypto.digests.SHA3Digest"), "the pin file names only the group")

        // The pin file may name Bouncy Castle's group, and nothing else of it.
        assertFalse(refused("gradle/bcprov-pin.gradle.kts", "componentFilter { id -> id.group == \"$bcPackage\" }"))
        assertFalse(refused(desktop, "// Bouncy Castle, the library behind ML-KEM-768 on the JVM"))
    }

    @Test
    fun theMatcherFlagsTheJcaRoadToMlKem() {
        val desktop = "app-desktop/src/main/kotlin/Planted.kt"
        assertTrue(refused(desktop, "val g = KeyPairGenerator$get\"ML-KEM-768\")"))
        assertTrue(refused(desktop, "val g = java.security.KeyPairGenerator$get\"ml-kem\", provider)"))
        assertTrue(refused(desktop, "val g = KeyGenerator$get \"ML-KEM\", p).apply { init(spec) }"))
        assertTrue(refused(desktop, "val f = KeyFactory$get\"Kyber768\")"))
        assertTrue(refused(desktop, "val c = Cipher$get\"X-Wing\")"))
        assertTrue(refused("server/src/main/java/Planted.java", "KEM kem = KEM$get\"ml_kem_768\");"))
        assertTrue(refused(desktop, "import $jdkKem"), "the JDK's own KEM class")
        assertTrue(refused("server/src/main/java/Planted.java", "var k = $jdkKem$get\"DHKEM\");"))

        // Other algorithms on the same road are not refused.
        assertFalse(refused(desktop, "val g = KeyPairGenerator$get\"EC\")"))
        assertFalse(refused(desktop, "val c = Cipher$get\"AES/GCM/NoPadding\")"))
    }

    @Test
    fun theMatcherReadsJavaUnicodeEscapes() {
        val java = "server/src/main/java/io/silencelen/andvari/server/Planted.java"
        assertTrue(refused(java, "byte[] ss = ${esc}0042${bcEngine.drop(1)}.INSTANCE.decaps(dk, ct);"), "an escaped engine object")
        assertTrue(refused(java, "Object x = new ${esc}uu004D${bcPrefix.drop(1)}Extractor(key);"), "an escape with more than one u")
        assertTrue(refused(java, "var k = ${esc}006Frg.bouncycastle.crypto.Planted.make();"))
        // An escaped backslash is not an escape: Java reads it as two characters.
        assertFalse(refused(java, "String s = \"\\" + "${esc}0042${bcEngine.drop(1)}\";"))
    }

    @Test
    fun theMatcherFlagsTheJcaRoadWithoutAClassName() {
        val desktop = "app-desktop/src/main/kotlin/Planted.kt"
        val java = "server/src/main/java/Planted.java"
        val planted = listOf(
            desktop to "val oid = \"${mlKemOid}1\"",
            desktop to "val oid = \"${mlKemOid}2\"",
            desktop to "val oid = \"${mlKemOid}3\"",
            desktop to "val c = javax.crypto.Cipher$get\"${mlKemOid}2\", bc)",
            desktop to "import javax.crypto.Cipher as C\nval c = C$get\"ML-KEM-768\", bc)",
            desktop to "typealias G = java.security.KeyPairGenerator\nval g = G$get\"ML-KEM-768\", bc)",
            java to "import static javax.crypto.Cipher.getInstance;\nCipher c = $bare\"ML-KEM-768\", bc);",
            desktop to "val c = Cipher$get\"\"\"ML-KEM-768\"\"\", bc)",
            desktop to "val g = $bare \"mlkem768\")",
            desktop to "val c = Cipher$get\"${esc}004DL-KEM-768\", bc)",
            desktop to "val bc = $loader.load(java.security.Provider::class.java).first { it.name == \"BC\" }",
            java to "for (Provider p : $loader.load(Provider.class)) use(p);",
            desktop to "val all: $loader<Provider> = $loader\n    .load(Provider::class.java)",
        )
        assertEquals(emptyList(), planted.filterNot { (path, text) -> refused(path, text) }, "planted texts not refused")

        val ordinary = listOf(
            desktop to "val c = Cipher$get\"AES/GCM/NoPadding\")",
            desktop to "val g = KeyPairGenerator$get\"EC\")",
            desktop to "val d = MessageDigest$get\"SHA-256\")",
            java to "MessageDigest d = $bare\"SHA-256\");",
            desktop to "val oid = \"2.16.840.1.101.3.4.2.1\"",
            desktop to "val w = $loader.load(Watch::class.java).firstOrNull() ?: return provider",
        )
        assertEquals(emptyList(), ordinary.filter { (path, text) -> refused(path, text) }, "ordinary texts refused")
    }

    @Test
    fun anotherSourceGuardIsReadOutsideItsStringLiterals() {
        val guard = "core/src/jvmTest/kotlin/${crypto}HybridSealSourceGuardTest.kt"
        val sibling = "core/src/jvmTest/kotlin/${crypto}HybridSealPlanted.kt"
        val texts = listOf(
            "val p = \"crypto.$accessorName()\"",
            "val p = \"class Spy : $engineName\"",
            "val p = \"$bcEngine.decaps(dk, ct)\"",
            "val p = \"import $bcPackage.crypto.kems.${bcPrefix}Extractor\"",
            "val p = \"val g = KeyPairGenerator$get\\\"ML-KEM-768\\\")\"",
            "val p = \"\"\"$loader.load(Provider::class.java)\"\"\"",
            "val q = '\"'\nval p = \"crypto.$accessorName()\"",
            "/** Nothing outside core's crypto package names `$engineName` or `$accessorName()`. */\nval x = 1",
            "// ---- 1. $engineName / $accessorName()\nval x = 1",
            "val u = \"a // b\" // and crypto.$accessorName()",
        )
        // Its own code, outside its string literals, is read like any other file's.
        val code = listOf(
            "val kem = crypto.$accessorName()",
            "import $bcPackage.crypto.kems.${bcPrefix}Extractor",
            "val g = KeyPairGenerator$get\"ML-KEM-768\")",
            "val all = $loader.load(Provider::class.java)",
            "val s = \"/*\" ; val kem = crypto.$accessorName()",
            "/* a comment */ val kem = crypto.$accessorName()",
        )
        assertEquals(emptyList(), code.filterNot { refused(guard, it) }, "code of the other source guard not refused")
        for (t in texts) {
            assertFalse(refused(guard, t), "the other source guard: $t")
            assertTrue(refused(sibling, t), "a sibling file of that guard: $t")
        }
    }

    @Test
    fun theSignInVerifySourceGuardIsReadOutsideItsLiteralsAndComments() {
        val guard = "server/src/test/kotlin/io/silencelen/andvari/server/Ed25519VerifySourceGuardTest.kt"
        val sibling = "server/src/test/kotlin/io/silencelen/andvari/server/Ed25519VerifyPlanted.kt"
        // Its planted texts and its comments name Bouncy Castle on purpose.
        val texts = listOf(
            "val p = \"import $bcPackage.crypto.signers.Ed25519Signer\\nval v = Ed25519Signer()\"",
            "val p = \"val ok = $bcPackage.math.ec.rfc8032.Ed25519 . verifyPrehash(sig, 0, pk, 0, null, ph)\"",
            "/** No product source may verify with Bouncy Castle (`$bcPackage.math.ec.rfc8032.Ed25519.verify*`). */\nval x = 1",
            "// never $bcPackage.crypto.signers.Ed25519Signer\nval x = 1",
        )
        // A real Bouncy Castle import or call in its own code is still refused: the file is no blanket allow.
        val code = listOf(
            "import $bcPackage.crypto.signers.Ed25519Signer",
            "val v = $bcPackage.crypto.signers.Ed25519Signer()",
            "val p = \"a literal\"\nimport $bcPackage.crypto.params.Ed25519PublicKeyParameters",
            "/* a comment */ val kem = crypto.$accessorName()",
            "val g = KeyPairGenerator$get\"ML-KEM-768\")",
        )
        assertEquals(emptyList(), code.filterNot { refused(guard, it) }, "code of the sign-in verify guard not refused")
        for (t in texts) {
            assertFalse(refused(guard, t), "the sign-in verify guard: $t")
            assertTrue(refused(sibling, t), "a sibling file of that guard: $t")
        }
    }

    @Test
    fun theSignInVectorMakerMayNameBouncyCastleAndNoProductFileMay() {
        val maker = "tools/signin-vectors/jvm/SigninVectors.java"
        val texts = listOf(
            "import $bcPackage.crypto.signers.Ed25519Signer;",
            "import $bcPackage.crypto.generators.Argon2BytesGenerator;",
            "Ed25519PrivateKeyParameters k = new $bcPackage.crypto.params.Ed25519PrivateKeyParameters(seed, 0);",
        )
        for (t in texts) {
            assertFalse(refused(maker, t), "the sign-in vector maker: $t")
            assertTrue(refused("core/src/jvmMain/java/io/silencelen/andvari/core/client/SigninVectors.java", t), "core main: $t")
            assertTrue(refused("core/src/jvmShared/kotlin/io/silencelen/andvari/core/client/SigninVectors.java", t), "core shared: $t")
            assertTrue(refused("server/src/main/java/io/silencelen/andvari/server/SigninVectors.java", t), "server main: $t")
            assertTrue(refused("tools/signin-vectors/jvm/Other.java", t), "another file beside it: $t")
        }
        // The engine and its accessor stay refused in that file too.
        assertTrue(refused(maker, "var kem = crypto.$accessorName();"))
        assertTrue(refused(maker, "var e = $bcEngine.INSTANCE;"))
    }

    @Test
    fun onlyAModulesOwnOutputFolderIsSkipped() {
        for (name in listOf("build", ".gradle", ".kotlin", ".idea", "node_modules")) {
            assertTrue(skippedFolder(name) { it == "build.gradle.kts" }, "$name beside a module's build file")
            assertTrue(skippedFolder(name) { it == "settings.gradle.kts" }, "$name at the root")
        }
        // A source package named build, in a folder that holds no build file, is read.
        assertFalse(skippedFolder("build") { it == "Planted.kt" })
        assertFalse(skippedFolder("node_modules") { false })
        assertTrue(skippedFolder(".git") { false })
        assertFalse(skippedFolder("crypto") { it == "build.gradle.kts" })
    }

    /** Whether the walk leaves out the folder [name], whose parent folder holds the files for which [parentHolds] is true. */
    private fun skippedFolder(name: String, parentHolds: (String) -> Boolean): Boolean = when (name) {
        ".git" -> true
        // A module's output, cache or install folder: its parent is the module (or the root), which holds its build file.
        "build", ".gradle", ".kotlin", ".idea", "node_modules" ->
            listOf("build.gradle.kts", "settings.gradle.kts", "package.json").any(parentHolds)
        else -> false
    }

    /** The repository's root: the nearest folder above the test's working folder that holds settings.gradle.kts and core/. */
    private fun repositoryRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val d = dir ?: fail("no repository root above ${System.getProperty("user.dir")}")
            if (File(d, "settings.gradle.kts").isFile && File(d, "core/src/commonMain").isDirectory) return d
            dir = d.parentFile
        }
        fail("no repository root within 8 folders above ${System.getProperty("user.dir")}")
    }

    @Test
    fun noSourceOutsideCoresCryptoCodeNamesTheEngine() {
        val root = repositoryRoot()
        val seen = mutableMapOf<String, Int>()
        val refusedPaths = mutableListOf<String>()
        var files = 0
        val walk = root.walkTopDown().onEnter { dir -> dir == root || !skippedFolder(dir.name) { File(dir.parentFile, it).isFile } }
        for (f in walk) {
            if (!f.isFile || !(f.name.endsWith(".kt") || f.name.endsWith(".kts") || f.name.endsWith(".java"))) continue
            files++
            if (files > 200_000) fail("more than 200,000 source files under $root: the walk left the repository")
            val path = f.relativeTo(root).invariantSeparatorsPath
            seen.merge(path.substringBefore('/'), 1, Int::plus)
            if (refused(path, f.readText())) refusedPaths += path
        }
        // The walk reached every module that could call the engine.
        for (top in listOf("core", "server", "app-android", "app-desktop", "tools")) {
            assertTrue((seen[top] ?: 0) > 0, "the walk found no source file under $top/ (root $root)")
        }
        assertEquals(emptyList(), refusedPaths, "only core's crypto code may name the raw ML-KEM engine or its accessor")
    }
}
