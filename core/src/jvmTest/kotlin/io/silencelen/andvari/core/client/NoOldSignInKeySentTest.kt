package io.silencelen.andvari.core.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every client signs: no request a client builds names a field of the old password-key family. The server keeps its
 * old road for an account not yet upgraded, but no client of this tree may feed it. The guard reads the source of every
 * client sender (the shared code, both apps and the command-line tools) and fails on a request field of that family
 * given by name, or on a read of the old key's encoded form that a positional argument would carry. A second net works
 * by the request TYPE: every construction or copy of a type declared with a field of that family fails when one of its
 * arguments, named or by position, fills such a field.
 *
 * One sender is sanctioned by the spec: the command-line tool's one-time upgrade of a legacy account proves that
 * account by its old key in the upgrade-verify request. The guard allows exactly that request, in exactly that one
 * file, once; and a second guard keeps the upgrade-verify request type out of every other client source.
 */
class NoOldSignInKeySentTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).absoluteFile.parentFile.parentFile

    private fun sources(): List<File> = roots.map { File(repo, it) }.flatMap { root ->
        assertTrue(root.isDirectory, "the guarded folder $root is there")
        root.walkTopDown().filter { it.isFile && it.extension == "kt" && "/build/" !in it.path }.toList()
    }

    private fun scanTree(scan: (String, String) -> List<String>): Pair<Int, List<String>> {
        val files = sources()
        return files.size to files.flatMap { f -> scan(f.relativeTo(repo).invariantSeparatorsPath, f.readText()) }
    }

    @Test fun theGuardReadsEveryPlatformSourceSetAndEveryBuildOfTheApps() {
        val coreMains = File(repo, "core/src").listFiles().orEmpty()
            .filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") }.map { "core/src/${it.name}" }
        val androidFolders = File(repo, "app-android/src").listFiles().orEmpty().filter { it.isDirectory }.map { it.name }
        val androidBuilds = androidFolders.filterNot(::isTestSourceSet).map { "app-android/src/$it" }
        assertTrue(coreMains.size >= 6 && "app-android/src/debug" in androidBuilds, "the folders are there ($coreMains, $androidBuilds)")
        val missing = coreMains.filter { it !in roots } + unguardedAndroidBuilds(androidFolders, roots)
        assertEquals(emptyList(), missing, "every client source folder is guarded")
    }

    @Test fun theFolderRuleLeavesOutTestSetsByKindAndCatchesEveryUnguardedBuild() {
        val folders = listOf("main", "debug", "release", "test", "testDebug", "testRelease", "testStandIns", "androidTest", "androidTestDebug")
        assertEquals(emptyList(), unguardedAndroidBuilds(folders, roots), "every test set left out by its kind; every build guarded")
        assertEquals(listOf("app-android/src/debug"), unguardedAndroidBuilds(folders, roots - "app-android/src/debug"),
            "a real build folder left out of the guard")
        assertEquals(listOf("app-android/src/staging"), unguardedAndroidBuilds(folders + "staging", roots),
            "a new build folder that the guard does not read")
        assertEquals(listOf("app-android/src/testnet"), unguardedAndroidBuilds(folders + "testnet", roots),
            "a build folder whose name begins with test but is no test folder (no capital letter after it)")
    }

    @Test fun noClientSenderNamesAFieldOfTheOldSignInKeyFamily() {
        val (count, hits) = scanTree(::oldKeyHits)
        assertTrue(count > 100, "the guard reads the client sources ($count files)")
        assertTrue(hits.isEmpty(), "a client still sends a field of the old sign-in key family:\n" + hits.joinToString("\n"))
    }

    @Test fun noClientSenderFillsAFieldOfTheFamilyByTheRequestType() {
        val decls = sources().map { declaredFields(it.readText()) }.fold(mapOf<String, List<List<String>>>()) { acc, m ->
            (acc.keys + m.keys).associateWith { acc[it].orEmpty() + m[it].orEmpty() }
        }
        assertTrue(decls.keys.any { familyTypes(decls).contains(it) }, "the guard found the request types of the family")
        assertTrue("RecoveryVerifyRequest" in familyTypes(decls), "the kit verify request is one of them")
        val (_, hits) = scanTree { path, text -> constructionHits(path, text, decls) }
        assertTrue(hits.isEmpty(), "a client still fills a field of the old sign-in key family:\n" + hits.joinToString("\n"))
    }

    @Test fun theOmittedFieldsListNamesEveryDeclaredTypeWithAFieldOfTheFamily() {
        val wide = setOf("authKey", "currentAuthKey", "newAuthKey", "recoveryAuthKey", "tempAuthKey")
        val declared = sources().flatMap { f ->
            val text = f.readText()
            val pkg = Regex("""(?m)^package\s+([\w.]+)""").find(text)?.groupValues?.get(1).orEmpty()
            declaredFields(text).filterValues { forms -> forms.any { form -> form.any { it in wide } } }.keys.map { "$pkg.$it" }
        }.toSet()
        assertTrue(declared.size > 10, "the scan found the request types of the family ($declared)")
        // The shared code's types are the omitted-fields list, exactly; the one more is the upgrade command's own request.
        assertEquals((OldSignInFieldsOmittedTest.LISTED_NAMES + "$NS_DOTS.cli.$UPGRADE_REQUEST_TYPE").sorted(), declared.sorted(),
            "a request type with an old sign-in field is missing from the omitted-fields list, or the list names one that is gone")
    }

    @Test fun noClientSourceButTheUpgradeCommandNamesTheUpgradeVerifyRequest() {
        val (_, hits) = scanTree(::upgradeTypeHits)
        assertTrue(hits.isEmpty(), "a client source other than the upgrade command names the upgrade-verify request:\n" + hits.joinToString("\n"))
        val wider = typeRoots().flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" && "/build/" !in it.path }.toList()
        }.flatMap { f -> upgradeTypeHits(f.relativeTo(repo).invariantSeparatorsPath, f.readText()) }
        assertTrue(wider.isEmpty(), "a main source of the shared code or of a tool names the upgrade-verify request:\n" + wider.joinToString("\n"))
    }

    @Test fun theUpgradeVerifyRequestIsDeclaredOnlyInTheUpgradeCommandFileAndOnlyThere() {
        val declaredIn = (sources() + typeRoots().flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension == "kt" && "/build/" !in f.path }.toList() })
            .distinct()
            .filter { UPGRADE_REQUEST_TYPE in declaredFields(it.readText()) }
            .map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(listOf(UPGRADE_COMMAND_FILE), declaredIn, "the upgrade-verify request is declared in the upgrade command file alone")
        val text = File(repo, UPGRADE_COMMAND_FILE).readText()
        assertTrue(Regex("""(?m)^internal data class $UPGRADE_REQUEST_TYPE\(val email: String, val $UPGRADE_REQUEST_FIELD: String, val totp: String\? = null\)$""").containsMatchIn(text),
            "the request is internal to the command-line tool, with its fields: email, the old key and the two-step code")
        assertEquals(1, Regex("""\b$UPGRADE_REQUEST_TYPE\(email = """).findAll(text).count(), "the command builds it once")
    }

    /** Every main source folder of the shared code (each platform's) and of every tool, for the type's whereabouts. */
    private fun typeRoots(): List<File> {
        val coreMains = File(repo, "core/src").listFiles().orEmpty().filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") }
        val toolMains = File(repo, "tools").listFiles().orEmpty().map { File(it, "src/main") }.filter { it.isDirectory }
        assertTrue(coreMains.any { it.name == "iosMain" } && toolMains.size > 3, "the wider roots are there ($coreMains, $toolMains)")
        return coreMains + toolMains
    }

    // The guards over fixed sample texts: what passes and what fails, without touching a real file.

    private val otherCli = "tools/andvari-cli/src/main/kotlin/$NS/cli/Commands.kt"
    private val core = "core/src/commonMain/kotlin/$NS/core/client/Sample.kt"
    private val android = "app-android/src/main/kotlin/$NS/app/Sample.kt"
    private val desktop = "app-desktop/src/main/kotlin/$NS/desktop/Sample.kt"
    private val allowedLine = "        val body = UpgradeVerifyRequest(email = emailNorm, authKey = keys.authKeyB64)"

    @Test fun theAllowedFormPassesInTheUpgradeCommandFileOnly() {
        assertEquals(emptyList(), oldKeyHits(UPGRADE_COMMAND_FILE, "fun upgrade() {\n$allowedLine\n}\n"), "the one sanctioned request")
        assertEquals(1, oldKeyHits(otherCli, "fun upgrade() {\n$allowedLine\n}\n").size, "the same request in another command-line file")
        assertEquals(1, oldKeyHits(core, "fun upgrade() {\n$allowedLine\n}\n").size, "the same request in the shared code")
        assertEquals(1, oldKeyHits(android, "fun upgrade() {\n$allowedLine\n}\n").size, "the same request in the Android app")
        assertEquals(1, oldKeyHits(desktop, "fun upgrade() {\n$allowedLine\n}\n").size, "the same request in the desktop app")
        assertEquals(1, oldKeyHits("tools/andvari-cli/src/main/kotlin/$NS/cli/upgrade/UpgradeSignIn.kt",
            "$allowedLine\n").size, "a file of the same name in another folder")
    }

    @Test fun theUpgradeCommandFileAllowsOneUseOfTheOneFieldAndNothingElse() {
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE, "$allowedLine\n$allowedLine\n").size, "a second upgrade-verify request")
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE, "$allowedLine\nval a = keys.authKeyB64\n").size, "a second read of the old key")
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE,
            "$allowedLine\nval b = PasswordChangeRequest(newAuthKey = k, newKdfSalt = s, newKdfParams = p, newWrappedUvk = w)\n").size,
            "another field of the family in the allowed file")
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE, "val b = UpgradeVerifyRequest(email = e, currentAuthKey = k)\n").size,
            "another field of the family in the upgrade-verify request")
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE, "val b = LoginRequest(email = e, authKey = k)\n").size,
            "the allowed field in another request type")
        assertEquals(1, oldKeyHits(UPGRADE_COMMAND_FILE,
            "val b = UpgradeVerifyRequest(email = e, authKey = k, authKey = k)\n").size, "the field twice in one request")
    }

    @Test fun theUpgradeVerifyRequestTypeIsNamedOnlyInTheUpgradeCommand() {
        assertEquals(emptyList(), upgradeTypeHits(UPGRADE_COMMAND_FILE, "$allowedLine\n"), "the upgrade command")
        assertEquals(emptyList(), upgradeTypeHits(UPGRADE_COMMAND_FILE,
            "internal data class UpgradeVerifyRequest(val email: String, val authKey: String)\n"), "its declaration in the upgrade command")
        assertEquals(1, upgradeTypeHits(TYPE_DECLARATION_FILE, "data class UpgradeVerifyRequest(val email: String, val authKey: String)\n").size,
            "a declaration in the shared wire types")
        assertEquals(1, upgradeTypeHits(ROUTE_TABLE_FILE, "    AUTH_UPGRADE_VERIFY(95, BodyShape.JSON, UpgradeVerifyRequest::class),\n").size,
            "the shared route table")
        assertEquals(1, upgradeTypeHits(TYPE_DECLARATION_FILE, "val x = UpgradeVerifyRequest(email = e, authKey = k)\n").size,
            "a sender in the shared wire types")
        assertEquals(1, upgradeTypeHits("core/src/iosMain/kotlin/$NS/core/Sample.kt", "val r: UpgradeVerifyRequest? = null\n").size, "the iPhone code")
        assertEquals(1, upgradeTypeHits("tools/recovery-cli/src/main/kotlin/$NS/recovery/Sample.kt", "val r: UpgradeVerifyRequest? = null\n").size,
            "another tool")
        assertEquals(1, upgradeTypeHits(android, "val r: UpgradeVerifyRequest? = null\n").size, "the Android app")
        assertEquals(1, upgradeTypeHits(desktop, "import $NS_DOTS.core.model.wire.UpgradeVerifyRequest\n").size, "the desktop app")
        assertEquals(1, upgradeTypeHits(core, "fun send(r: UpgradeVerifyRequest) = Unit\n").size, "the shared code")
        assertEquals(1, upgradeTypeHits(otherCli, "fun send(r: UpgradeVerifyRequest) = Unit\n").size, "another command-line file")
    }

    @Test fun aLocalKeyThatIsNeverSentPassesButEverySendStillFails() {
        val local = "fun prove() {\n    val authKey: ByteArray\n    try {\n        authKey = Keys.authKey(crypto, mk)\n    } finally {\n    }\n}\n"
        assertEquals(emptyList(), oldKeyHits(core, local), "a local assigned after its declaration")
        assertEquals(1, oldKeyHits(core, local + "val r = Req(\n    email = e,\n    authKey = Bytes.toB64(authKey),\n)\n").size,
            "a named argument on its own line, in the same file")
        assertEquals(1, oldKeyHits(core, local + "val r = Req(email = e, authKey = x)\n").size, "a named argument in one line")
        assertEquals(1, oldKeyHits(core, "val r = Req(\n    email = e,\n    authKey = x\n)\n").size, "a last named argument without its comma")
        assertEquals(1, oldKeyHits(core, "val r = Req(e, keys.authKeyB64)\n").size, "the encoded key given by position")
        assertEquals(1, oldKeyHits(core, "val r = Block(w, piece.recoveryAuthKey, pub)\n").size, "the kit key given by position")
        assertEquals(1, oldKeyHits(core, "    val authKey: String\n    authKey = x,\n").size, "a deferred local whose assignment is an argument")
        assertEquals(emptyList(), oldKeyHits(core, "// authKey = x\n * newAuthKey = y\n"), "comments")
    }

    private val sampleDecls = declaredFields(
        """
        /** A sample. */
        @Serializable
        data class RecoveryVerifyRequest(val email: String, val recoveryAuthKey: String? = null)
        data class UpgradeVerifyRequest(val email: String, val authKey: String)
        data class PreloginRequest(
            val email: String, // the address
        )
        """.trimIndent(),
    )

    private fun typeHits(path: String, text: String) = constructionHits(path, text, sampleDecls)

    @Test fun theTypeNetReadsTheDeclarations() {
        assertEquals(listOf(listOf("email", "recoveryAuthKey")), sampleDecls["RecoveryVerifyRequest"])
        assertEquals(listOf(listOf("email")), sampleDecls["PreloginRequest"])
        assertEquals(setOf("RecoveryVerifyRequest", "UpgradeVerifyRequest"), familyTypes(sampleDecls))
    }

    @Test fun theTypeNetCatchesTheFieldByPositionByNameThroughALocalAndThroughACopy() {
        assertEquals(1, typeHits(core, "val r = RecoveryVerifyRequest(email.trim(), authKey)\n").size, "by position")
        assertEquals(1, typeHits(core, "val r = RecoveryVerifyRequest(email = e, recoveryAuthKey = k)\n").size, "by name")
        assertEquals(1, typeHits(core, "val k = MemberRecovery.deriveAuthKey(crypto, secret)\nval r = RecoveryVerifyRequest(e, k)\n").size,
            "a derived key held in a local and given by position")
        assertEquals(1, typeHits(core, "val r = model.RecoveryVerifyRequest(\n    e,\n    k,\n)\n").size, "by position over lines, type qualified")
        assertEquals(1, typeHits(core, "val base = RecoveryVerifyRequest(e)\nval r = base.copy(e, k)\n").size, "a copy by position")
        assertEquals(1, typeHits(core, "val base = RecoveryVerifyRequest(e)\nval r = base.copy(recoveryAuthKey = k)\n").size, "a copy by name")
        assertEquals(1, typeHits(android, "fun send(req: RecoveryVerifyRequest) = api.post(req.copy(e, k))\n").size, "a copy of a parameter")
    }

    @Test fun theTypeNetPassesWhatFillsNoFieldOfTheFamily() {
        assertEquals(emptyList(), typeHits(core, "val r = RecoveryVerifyRequest(p.email)\n"), "the signed verify sends the address alone")
        assertEquals(emptyList(), typeHits(core, "val r = RecoveryVerifyRequest(e, null)\n"), "the literal null in the slot")
        assertEquals(1, typeHits(core, "val r = RecoveryVerifyRequest(e, nullKey)\n").size, "a value whose name starts with null")
        assertEquals(emptyList(), typeHits(core, "val r = RecoveryVerifyRequest(email = f(a, b))\n"), "a nested call is one argument")
        assertEquals(emptyList(), typeHits(desktop, "val r = RecoveryVerifyRequest(\"a, b\")\n"), "a comma inside a text is no argument break")
        assertEquals(emptyList(), typeHits(core, "val r = PreloginRequest(e)\nval s = r.copy(e)\n"), "a type outside the family")
        assertEquals(emptyList(), typeHits(core, "// RecoveryVerifyRequest(e, k)\n/* RecoveryVerifyRequest(e, k) */\n"), "comments")
        assertEquals(emptyList(), typeHits(core, "data class RecoveryVerifyRequest(val email: String, val recoveryAuthKey: String? = null)\n"),
            "a declaration")
    }

    @Test fun theTypeNetAllowsTheOneUpgradeRequestInTheUpgradeCommandFileOnly() {
        assertEquals(emptyList(), typeHits(UPGRADE_COMMAND_FILE, "$allowedLine\n"), "the one sanctioned request")
        assertEquals(1, typeHits(UPGRADE_COMMAND_FILE, "$allowedLine\n$allowedLine\n").size, "a second one")
        assertEquals(1, typeHits(UPGRADE_COMMAND_FILE, "val body = UpgradeVerifyRequest(emailNorm, keys.authKeyB64)\n").size, "by position")
        assertEquals(1, typeHits(UPGRADE_COMMAND_FILE, "val r = RecoveryVerifyRequest(e, k)\n").size, "another type of the family")
        assertEquals(1, typeHits(otherCli, "$allowedLine\n").size, "another command-line file")
        assertEquals(1, typeHits(core, "$allowedLine\n").size, "the shared code")
    }

    companion object {
        /** The project's package root, read from this class so the paths below name no organisation by hand. */
        private val NS_DOTS = NoOldSignInKeySentTest::class.java.packageName.substringBefore(".core.client")
        private val NS = NS_DOTS.replace('.', '/')

        /** The command-line tool's upgrade-sign-in command: the one file that may send the old key, once. */
        val UPGRADE_COMMAND_FILE = "tools/andvari-cli/src/main/kotlin/$NS/cli/UpgradeSignIn.kt"

        /** The one request type that file may send it in, and the one field. */
        const val UPGRADE_REQUEST_TYPE = "UpgradeVerifyRequest"
        const val UPGRADE_REQUEST_FIELD = "authKey"

        val TYPE_DECLARATION_FILE = "core/src/commonMain/kotlin/$NS/core/model/wire/WireAuth.kt"
        val ROUTE_TABLE_FILE = "core/src/commonMain/kotlin/$NS/core/model/wire/WireRoutes.kt"

        /** The client senders: the shared code with every platform part, the two apps with every Android build, and the command-line tools (tests left out). */
        val roots = listOf(
            "core/src/commonMain",
            "core/src/jvmMain",
            "core/src/jvmShared",
            "core/src/androidMain",
            "core/src/iosMain",
            "core/src/iosArm64Main",
            "core/src/iosSimulatorArm64Main",
            "app-android/src/main",
            "app-android/src/debug",
            "app-android/src/release",
            "app-desktop/src/main",
            "tools/andvari-cli/src/main",
            "tools/recovery-cli/src/main",
        )

        /**
         * A source folder of the Android app that holds tests, by its kind: "test" or "androidTest" alone, or either
         * followed by a capital letter, as Android names a build's test folders (testDebug, testRelease,
         * androidTestDebug, ...) and as testStandIns is named. No test folder sends a request; every other folder is a
         * build of the app and must be guarded, a build named like "testnet" or "testing" among them.
         */
        fun isTestSourceSet(name: String): Boolean =
            name == "test" || name == "androidTest" ||
                (name.length > 4 && name.startsWith("test") && name[4].isUpperCase()) ||
                (name.length > 11 && name.startsWith("androidTest") && name[11].isUpperCase())

        /** The Android app's build folders among [folderNames] that [guarded] does not list. */
        fun unguardedAndroidBuilds(folderNames: List<String>, guarded: List<String>): List<String> =
            folderNames.filterNot(::isTestSourceSet).map { "app-android/src/$it" }.filter { it !in guarded }

        /** The wire fields of the old family: each carried a password-derived or kit-derived key that proved by itself. */
        private val fields = listOf("authKey", "currentAuthKey", "newAuthKey", "recoveryAuthKey")

        /** A field given by name (`currentAuthKey = …`), not a comparison and not a declaration with its value. */
        private val named = Regex("""(?<![\w.])(?<!val )(?<!var )(${fields.joinToString("|")})\s*=(?!=)""")

        /** The old key's encoded form read where an argument is built (`keys.authKeyB64`, `piece.recoveryAuthKey`). */
        private val carried = Regex("""\.(authKeyB64|recoveryAuthKey)\b""")

        private fun isComment(code: String) = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")

        /**
         * A statement that gives a local its value after the local was declared without one (`val authKey: ByteArray`,
         * then `authKey = …` on its own line, a few lines on): a value kept on the device, not a request field. A line
         * ending in a comma, or followed by a closing parenthesis, is an argument and stays a hit.
         */
        private fun isLocalAssignment(lines: List<String>, i: Int, field: String): Boolean {
            val code = lines[i].trim()
            if (!code.startsWith("$field =") || code.endsWith(",")) return false
            if (lines.getOrNull(i + 1)?.trim()?.startsWith(")") == true) return false
            val declared = Regex("""^(val|var)\s+$field\s*:\s*[\w.<>?]+$""")
            return (maxOf(0, i - 10) until i).any { declared.matches(lines[it].trim()) }
        }

        /** The sanctioned line: one upgrade-verify request naming the one field once, and at most one read of the old key. */
        private fun isAllowedLine(code: String): Boolean {
            val names = named.findAll(code).map { it.groupValues[1] }.toList()
            val reads = carried.findAll(code).map { it.groupValues[1] }.toList()
            return "$UPGRADE_REQUEST_TYPE(" in code && names == listOf(UPGRADE_REQUEST_FIELD) && reads.all { it == "authKeyB64" } && reads.size <= 1
        }

        /** Every use of the old family in [text] (the file at repo-relative [path]) that the guard refuses. */
        fun oldKeyHits(path: String, text: String): List<String> {
            val lines = text.lines()
            var allowanceLeft = if (path == UPGRADE_COMMAND_FILE) 1 else 0
            val hits = ArrayList<String>()
            lines.forEachIndexed { i, line ->
                val code = line.trimStart()
                if (isComment(code)) return@forEachIndexed
                val names = named.findAll(code).map { it.groupValues[1] }.toList()
                val reads = carried.findAll(code).toList()
                if (names.isEmpty() && reads.isEmpty()) return@forEachIndexed
                if (allowanceLeft > 0 && isAllowedLine(code)) {
                    allowanceLeft--
                    return@forEachIndexed
                }
                val kept = names.filterNot { reads.isEmpty() && names.size == 1 && isLocalAssignment(lines, i, it) }
                if (kept.isNotEmpty() || reads.isNotEmpty()) hits += "$path:${i + 1}: $code"
            }
            return hits
        }

        /** Comments blanked to spaces, so offsets and line numbers stay those of the source. */
        private fun blankComments(text: String): String {
            val out = StringBuilder(text)
            var i = 0
            var inText = false
            while (i < out.length) {
                val c = out[i]
                if (inText) {
                    if (c == '\\') i++ else if (c == '"' || c == '\n') inText = false
                    i++
                    continue
                }
                when {
                    c == '"' -> { inText = true; i++ }
                    c == '/' && out.getOrNull(i + 1) == '*' -> {
                        val end = out.indexOf("*/", i + 2).let { if (it < 0) out.length else it + 2 }
                        for (j in i until end) if (out[j] != '\n') out.setCharAt(j, ' ')
                        i = end
                    }
                    c == '/' && out.getOrNull(i + 1) == '/' -> {
                        val end = out.indexOf("\n", i).let { if (it < 0) out.length else it }
                        for (j in i until end) out.setCharAt(j, ' ')
                        i = end
                    }
                    else -> i++
                }
            }
            return out.toString()
        }

        /** The arguments between the parenthesis at [open] and its match, split at top-level commas (texts skipped). */
        private fun argsAt(code: String, open: Int): List<String> {
            val args = ArrayList<String>()
            var depth = 0
            var start = open + 1
            var i = open
            var inText = false
            while (i < code.length) {
                val c = code[i]
                if (inText) {
                    if (c == '\\') i++ else if (c == '"') inText = false
                } else when (c) {
                    '"' -> inText = true
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> {
                        depth--
                        if (depth == 0) {
                            args += code.substring(start, i)
                            return args.map { it.trim() }.filter { it.isNotEmpty() }
                        }
                    }
                    ',' -> if (depth == 1) { args += code.substring(start, i); start = i + 1 }
                }
                i++
            }
            return args.map { it.trim() }.filter { it.isNotEmpty() }
        }

        /** Every `data class` in [text] with its constructor fields in order. */
        fun declaredFields(text: String): Map<String, List<List<String>>> {
            val code = blankComments(text)
            val out = LinkedHashMap<String, List<List<String>>>()
            Regex("""\bdata\s+class\s+(\w+)\s*\(""").findAll(code).forEach { m ->
                val names = argsAt(code, m.range.last).mapNotNull { Regex("""\b(?:val|var)\s+(\w+)\s*:""").find(it)?.groupValues?.get(1) }
                out[m.groupValues[1]] = out[m.groupValues[1]].orEmpty() + listOf(names)
            }
            return out
        }

        /** The declared types with a field of the old family. */
        fun familyTypes(decls: Map<String, List<List<String>>>): Set<String> =
            decls.filterValues { forms -> forms.any { f -> f.any { it in fields } } }.keys

        /** The type a name holds in [code], from `val name = Type(`, `val name: Type` or a parameter `name: Type`. */
        private fun typeOf(code: String, name: String, family: Set<String>): String? {
            val n = Regex.escape(name)
            return listOf(
                Regex("""\b(?:val|var)\s+$n\s*=\s*(?:\w+\.)*(\w+)\s*\("""),
                Regex("""(?<![\w.])$n\s*:\s*(?:\w+\.)*(\w+)"""),
            ).flatMap { r -> r.findAll(code).map { it.groupValues[1] }.toList() }.firstOrNull { it in family }
        }

        /**
         * Every construction or copy of a request type of the family in [text] whose arguments fill a field of the family,
         * by name or by position (the position read against every declaration of that type name); a literal null fills
         * nothing. The upgrade command
         * file may hold one upgrade-verify request that names its one field, once.
         */
        fun constructionHits(path: String, text: String, decls: Map<String, List<List<String>>>): List<String> {
            val code = blankComments(text)
            val family = familyTypes(decls)
            var allowanceLeft = if (path == UPGRADE_COMMAND_FILE) 1 else 0
            val hits = ArrayList<String>()
            fun check(type: String, open: Int, at: Int) {
                val args = argsAt(code, open)
                val filled = args.mapIndexedNotNull { i, arg ->
                    val named = Regex("""^(\w+)\s*=(?!=)""").find(arg)?.groupValues?.get(1)
                    when {
                        named != null -> named.takeIf { it in fields }
                        arg == "null" -> null // the literal null carries no key, and the body leaves it out
                        else -> decls[type].orEmpty().mapNotNull { it.getOrNull(i) }.firstOrNull { it in fields }?.let { "#$i" }
                    }
                }
                if (filled.isEmpty()) return
                if (allowanceLeft > 0 && type == UPGRADE_REQUEST_TYPE && filled == listOf(UPGRADE_REQUEST_FIELD)) {
                    allowanceLeft--
                    return
                }
                val line = code.substring(0, at).count { it == '\n' } + 1
                hits += "$path:$line: $type fills ${filled.joinToString()}"
            }
            Regex("""(?<!\w)(\w+)\s*\(""").findAll(code).forEach { m ->
                val type = m.groupValues[1]
                if (type !in family) return@forEach
                if (Regex("""\b(class|fun)\s*$""").containsMatchIn(code.substring(maxOf(0, m.range.first - 12), m.range.first))) return@forEach
                check(type, m.range.last, m.range.first)
            }
            Regex("""(?<![\w.])(\w+)\s*\.\s*copy\s*\(""").findAll(code).forEach { m ->
                val type = typeOf(code, m.groupValues[1], family) ?: return@forEach
                check(type, m.range.last, m.range.first)
            }
            return hits
        }

        /** Every naming of the upgrade-verify request type outside the upgrade command, the one file that declares and sends it. */
        fun upgradeTypeHits(path: String, text: String): List<String> {
            if (path == UPGRADE_COMMAND_FILE) return emptyList()
            return text.lines().mapIndexedNotNull { i, line ->
                val code = line.trimStart()
                if (isComment(code) || UPGRADE_REQUEST_TYPE !in code) null else "$path:${i + 1}: $code"
            }
        }
    }
}
