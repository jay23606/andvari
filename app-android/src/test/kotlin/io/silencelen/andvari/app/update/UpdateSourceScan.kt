package io.silencelen.andvari.app.update

import java.io.File

/**
 * The source guards' reading of the app's own files, as text. Kotlin and Java are read with their comments blanked
 * ([withoutComments]); string literals stay, since an address, a permission or a key is written in one. Every rule is
 * proved on planted text by the guard test before it reads the app.
 */
internal object UpdateSourceScan {
    /** [relative] from the module's root, whichever folder the tests run from; null when there is no such file. */
    fun moduleFile(relative: String): File? =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.exists() }

    /** The folders of the app's own code and resources: what ships in some build of the app. */
    private val APP_ROOTS = listOf("src/main", "src/debug", "src/release")

    /** Every file under the app's own folders, by its path from the module's root, with its text. */
    fun appFiles(): List<Pair<String, String>> =
        APP_ROOTS.mapNotNull { moduleFile(it) }.flatMap { root ->
            root.walkTopDown().filter { it.isFile }.map { it.path to String(it.readBytes(), Charsets.ISO_8859_1) }.toList()
        }.sortedBy { it.first }

    /** The app's own Kotlin and Java, comments blanked. */
    fun appCode(): List<Pair<String, String>> =
        appFiles().filter { it.first.endsWith(".kt") || it.first.endsWith(".java") }.map { it.first to withoutComments(it.second) }

    /** Every AndroidManifest.xml under the module's source folders, with its text. */
    fun sourceManifests(): List<Pair<String, String>> {
        val src = moduleFile("src") ?: return emptyList()
        return src.walkTopDown().filter { it.isFile && it.name == "AndroidManifest.xml" }.map { it.path to it.readText() }.toList().sortedBy { it.first }
    }

    // ---- Kotlin and Java as text ----

    /** [src] with every comment turned to spaces, line breaks kept; string and character literals stay as written. */
    fun withoutComments(src: String): String {
        val out = StringBuilder(src)
        var i = 0
        while (i < src.length) {
            i = when {
                src.startsWith("//", i) -> {
                    val e = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                    blank(out, i, e)
                    e
                }
                src.startsWith("/*", i) -> {
                    val e = endOfBlockComment(src, i)
                    blank(out, i, e)
                    e
                }
                src.startsWith("\"\"\"", i) -> endOfRawString(src, i)
                src[i] == '"' -> endOfString(src, i)
                src[i] == '\'' -> endOfChar(src, i)
                else -> i + 1
            }
        }
        return out.toString()
    }

    private fun blank(out: StringBuilder, from: Int, to: Int) {
        for (k in from until minOf(to, out.length)) if (out[k] != '\n') out.setCharAt(k, ' ')
    }

    private fun endOfBlockComment(s: String, start: Int): Int {
        var depth = 0
        var j = start
        while (j < s.length) {
            when {
                s.startsWith("/*", j) -> {
                    depth++
                    j += 2
                }
                s.startsWith("*/", j) -> {
                    depth--
                    j += 2
                    if (depth == 0) return j
                }
                else -> j++
            }
        }
        return s.length
    }

    private fun endOfRawString(s: String, start: Int): Int {
        var e = s.indexOf("\"\"\"", start + 3)
        if (e < 0) return s.length
        e += 3
        while (e < s.length && s[e] == '"') e++
        return e
    }

    /** The end (one past the closing quote) of the string literal that opens at [start]; templates are followed. */
    private fun endOfString(s: String, start: Int): Int {
        var j = start + 1
        while (j < s.length) {
            val c = s[j]
            when {
                c == '\\' -> j += 2
                c == '"' -> return j + 1
                c == '\n' -> return j
                s.startsWith("\${", j) -> {
                    j += 2
                    var depth = 1
                    while (j < s.length && depth > 0) {
                        when (s[j]) {
                            '"' -> {
                                j = endOfString(s, j)
                                continue
                            }
                            '{' -> depth++
                            '}' -> depth--
                        }
                        j++
                    }
                }
                else -> j++
            }
        }
        return s.length
    }

    private fun endOfChar(s: String, start: Int): Int {
        var j = start + 1
        if (j < s.length && s[j] == '\\') j += 2 else j += 1
        while (j < s.length && s[j] != '\'' && j - start < 12) j++
        return minOf(j + 1, s.length)
    }

    /** The argument text of every call [callee] matches in [code] (from its open parenthesis to the matching one). */
    fun callArguments(code: String, callee: Regex): List<String> = callee.findAll(code).map { m ->
        val open = code.indexOf('(', m.range.first)
        var depth = 0
        var j = open
        while (j < code.length) {
            when {
                code[j] == '"' -> {
                    j = endOfString(code, j)
                    continue
                }
                code[j] == '(' -> depth++
                code[j] == ')' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            j++
        }
        code.substring(open + 1, minOf(j, code.length))
    }.toList()

    /** The line of [offset] in [text], from 1. */
    fun lineOf(text: String, offset: Int): Int = text.substring(0, offset).count { it == '\n' } + 1

    // ---- the rules ----

    /** The permissions a manifest asks for; an element that removes a permission from the merge is no request. */
    fun permissions(xml: String): List<String> {
        val bare = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(xml, " ")
        return Regex("<uses-permission(?:-sdk-23)?\\b[^>]*>").findAll(bare)
            .filterNot { Regex("tools:node\\s*=\\s*\"remove\"").containsMatchIn(it.value) }
            .mapNotNull { Regex("android:name\\s*=\\s*\"([^\"]+)\"").find(it.value)?.groupValues?.get(1) }
            .toList()
    }

    /** The two permissions that let an app install packages. */
    val INSTALL_PERMISSIONS: Set<String> = setOf("android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.INSTALL_PACKAGES")

    /** The install permissions [xml] asks for, each named with [name]. */
    fun installPermissionFindings(name: String, xml: String): List<String> =
        permissions(xml).filter { it in INSTALL_PERMISSIONS }.map { "$name: asks for $it" }

    /**
     * The platform's ways to download or install a package: the installer session, the install and unknown-sources
     * intents, the package archive's type, the system download manager, and the permissions by name.
     */
    val INSTALL_PATH = Regex(
        "[Pp]ackageInstaller|ACTION_INSTALL_PACKAGE|ACTION_MANAGE_UNKNOWN_APP_SOURCES|canRequestPackageInstalls|" +
            "REQUEST_INSTALL_PACKAGES|\\bINSTALL_PACKAGES\\b|vnd\\.android\\.package-archive|DownloadManager",
    )

    /** Each install path in [code] (comments blanked), with its line. */
    fun installPathFindings(name: String, code: String): List<String> =
        INSTALL_PATH.findAll(code).map { "$name:${lineOf(code, it.range.first)}: ${it.value}" }.toList()

    /**
     * An Ed25519 verify other than core's update verifier: the crypto provider's own verify, libsodium's by either of
     * its names, or the platform's or a library's Ed25519 / EdDSA.
     */
    val SECOND_VERIFIER = Regex("signVerifyDetached|crypto_sign_verify_detached|cryptoSignVerifyDetached|Ed25519|EdDSA")

    /** Each second verifier in [code] (comments blanked), with its line. */
    fun secondVerifierFindings(name: String, code: String): List<String> =
        SECOND_VERIFIER.findAll(code).map { "$name:${lineOf(code, it.range.first)}: ${it.value}" }.toList()

    /** A call of core's update verifier or of its on/off. */
    val CORE_UPDATE_CALL = Regex("\\bUpdateVerify\\s*\\.\\s*(verify|updatesEnabled)\\s*\\(")

    /** A key list written into a call: a string literal, or a list, set or array built in place. */
    private val OWN_KEYS = Regex("\"|\\b(listOf|setOf|arrayOf|mutableListOf|arrayListOf|mutableSetOf|hashSetOf)\\s*\\(")

    /** Each call of core's update verifier or its on/off in [code] that is handed a key list written in the call. */
    fun ownKeyListFindings(name: String, code: String): List<String> =
        callArguments(code, CORE_UPDATE_CALL).filter { OWN_KEYS.containsMatchIn(it) }.map { "$name: UpdateVerify call given its own keys: ($it)" }

    /** A string literal with the shape of an Ed25519 public key: base64url (43), base64 (44, padded) or hex (64). */
    private val KEY_SHAPED = Regex("\"([A-Za-z0-9_-]{43}|[A-Za-z0-9+/]{43}=|[0-9a-fA-F]{64})\"")

    /** Each key-shaped string literal in [code] (comments blanked) whose letters and digits are mixed, with its line. */
    fun keyShapedFindings(name: String, code: String): List<String> = KEY_SHAPED.findAll(code)
        .filter { m -> val v = m.groupValues[1]; v.any { it.isDigit() } && v.any { it.isLetter() } }
        .map { "$name:${lineOf(code, it.range.first)}: a key-shaped literal" }.toList()

    /** Each of [forms] (a pinned key's written forms) that [text] holds, named with [name]. */
    fun keyCopyFindings(name: String, text: String, forms: List<String>): List<String> =
        forms.filter { it.isNotEmpty() && text.contains(it) }.map { "$name: holds a copy of a pinned update key" }
}
