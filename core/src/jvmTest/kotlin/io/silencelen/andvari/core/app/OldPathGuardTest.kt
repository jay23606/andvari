package io.silencelen.andvari.core.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The old session path (the old sync engine, the session classes that build it, the old Android controller and unlock,
 * the old iPhone controller and its autofill vault) is still compiled into the apps, but nothing a shipped build runs
 * may construct or call it. This guard reads every shipped source set as text and fails on any file outside the old
 * path's own files that names one of its constructors or entry points.
 *
 * Shipped source sets: core's main source sets (common, JVM, Android, iPhone and the code JVM and Android share), the
 * Android app's main and release sets with its manifest and resources, the desktop app, the server, the command-line
 * tools, and the iPhone app's Swift (the app and both extensions) outside the blocks only a DEBUG build compiles. Kotlin
 * and Swift are read without their comments; text in quotes is kept, so a class named for reflection counts too.
 * Manifests, property lists, the iPhone project file and service registrations are read for the names as well.
 *
 * Beyond the old path's entry points, nothing DECLARED in an old file may be named outside the old files, except the
 * short [ALLOWED] list. The declarations are read from the old files themselves, so a helper added to one is forbidden
 * at once: every class, object, interface, type alias, function and property at a file's top level (private ones
 * aside, which nothing else can reach), each file's class of top-level functions as Java and Swift name it (`…Kt`),
 * and each nested type of the shared code under the joined name Swift gives it. Kotlin is read by package: a name
 * counts where the file sees the old declaration (its own package, an import of it, a star import of its package) or
 * spells its full name. A member is never reached without naming its owner, or a value only an old declaration gives.
 *
 * It runs in core's JVM tests (`:core:jvmTest`); the shipped source folders are declared inputs of that task, so a
 * change in any of them runs it again.
 */
internal object OldPathGuard {
    /** The old path's constructors and entry points. */
    val OLD_NAMES = listOf(
        "SyncEngine", "SessionBinder", "UnlockLadder", "SessionController", "IosSessionController", "IosAutofill",
        "AndvariViewModel", "AutofillVault", "AutofillUnlock", "VaultSession",
    )

    /** The old path's own files. They name each other; nothing else may name them. */
    val OLD_FILES = listOf(
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/SyncEngine.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/SessionController.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/AutofillVault.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/SaveImporter.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/PersonalVaultFlow.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/LifecycleNoticeCopy.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/session/SessionBinder.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/session/SessionEntry.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/session/UnlockLadder.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/session/VaultSession.kt",
        "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/session/RecoveryCapture.kt",
        "core/src/iosMain/kotlin/io/silencelen/andvari/core/ios/IosSessionController.kt",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/AndvariViewModel.kt",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/UsageRecorder.kt",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/VaultSession.kt",
        "app-android/src/main/kotlin/io/silencelen/andvari/app/autofill/AutofillUnlock.kt",
    ) + ONLY_OLD_USERS

    /**
     * Files that are old because only the old files use them: they take the old engine only as a parameter's type, so
     * [namesIn] finds nothing in them, but nothing else may name what they declare.
     */
    val ONLY_OLD_USERS: List<String>
        get() = listOf("core/src/commonMain/kotlin/io/silencelen/andvari/core/app/VaultMoves.kt")

    /** Declarations of the old files that shipped code may still name, in [onlyIn] (when it is empty: anywhere), and why. */
    class Allowed(val names: List<String>, val why: String, val onlyIn: List<String> = emptyList())

    private const val APP = "app-android/src/main/kotlin/io/silencelen/andvari/app/"
    private const val CORE = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"
    private const val IOS = "core/src/iosMain/kotlin/io/silencelen/andvari/core/ios/"

    /**
     * The written exceptions. The old engine's batch size and the iPhone extensions' sentences are reached through
     * their owner's name, so they are kept by [harmless] instead.
     */
    val ALLOWED = listOf(
        Allowed(listOf("FillLogin", "FillCard", "FillCredential"), "the plain values a fill hands over; the new fill code builds and returns them"),
        Allowed(listOf("AndroidClocks"), "the device's clocks, which the app and its trust seam read the time from", listOf("${APP}AndvariApplication.kt", "${APP}trust/TrustSeam.kt")),
        Allowed(listOf("authenticatorLink"), "builds an authenticator link from a two-step secret, text only", listOf("${CORE}app/engine/EngineTwoStep.kt")),
        Allowed(listOf("ReauthFailedException", "ReauthStaleSessionException"), "the account's own password check throws them", listOf("${CORE}client/Account.kt")),
        Allowed(listOf("MemberNotVerifiedException", "NoPersonalVaultException"), "the household words turn them into sentences", listOf("${CORE}client/HouseholdCopy.kt")),
        Allowed(listOf("PersonalVaultView"), "a field's type in the app state", listOf("${CORE}app/AppState.kt")),
        Allowed(
            listOf("IosStorageConfig", "IOS_APP_GROUP", "IOS_APP_SERVER_KEY"), "where the iPhone's earlier stores lie, read to move them",
            listOf("${IOS}IosOldStores.kt"),
        ),
        Allowed(listOf("IosStorageConfig"), "the project file's note on what the app group holds names it", listOf("app-ios/project.yml")),
        Allowed(listOf("IosHttpClients"), "the iPhone's maker of HTTP clients", listOf("${IOS}IosAppSeam.kt")),
        Allowed(listOf("IosBiometricHost"), "the reason shown with the iPhone's biometric prompt", listOf("${IOS}IosQuickUnlockKeys.kt")),
        Allowed(listOf("ExportData", "AttachmentFile"), "the iPhone's values for an exported file and an opened attachment", listOf("${IOS}IosAppFiles.kt")),
    )

    /**
     * A top-level declaration of an old file: its package and name, whether it extends a type, whether Swift sees it,
     * and whether it is a [type] (a class, object, interface or type alias; not a function or property).
     */
    data class Declared(val pkg: String, val name: String, val extension: Boolean, val shared: Boolean, val type: Boolean)

    /** What the old files declare: [declared] by package, and [plainNames] (facades, Swift's nested type names) as they are. */
    class Forbidden(val declared: List<Declared>, val plainNames: Set<String>)

    private fun packageOf(code: String) = Regex("""(?m)^[ \t]*package[ \t]+([\w.]+)""").find(code)?.groupValues?.get(1).orEmpty()

    private val readBefore = HashMap<List<String?>, Forbidden>()

    /** Read from the old files in [sources]. The old path's entry points are left to [OLD_NAMES], which counts them anywhere. */
    fun forbidden(sources: Map<String, String>): Forbidden =
        readBefore.getOrPut(OLD_FILES.map { sources[it] }) { readForbidden(sources) }

    private fun readForbidden(sources: Map<String, String>): Forbidden {
        val declared = mutableListOf<Declared>()
        val plain = sortedSetOf<String>()
        for (path in OLD_FILES) {
            val text = sources[path] ?: continue
            val shared = path.startsWith("core/")
            val pkg = packageOf(SourceText.code(text, swift = false, blankStrings = true))
            for (d in KotlinDeclarations.read(text)) {
                if (d.topLevel) declared += Declared(pkg, d.name, d.extension, shared, d.type)
                else if (shared && d.type && d.owners.none { it == null }) plain += d.owners.joinToString("") + d.name
            }
            plain += Regex("""@file:JvmName\("(\w+)"\)""").find(text)?.groupValues?.get(1) ?: (File(path).nameWithoutExtension + "Kt")
        }
        return Forbidden(declared.filter { it.name !in OLD_NAMES }.distinct(), plain)
    }

    private val identifier = Regex("""(?<![\w$])[A-Za-z_]\w*(?![\w$])""")

    /** Each whole word of [code] that is one of [names] (read word by word, so the cost does not grow with the names). */
    private fun anyOf(names: Collection<String>, code: String): Sequence<MatchResult> {
        val set = names.toSet()
        return identifier.findAll(code).filter { it.value in set }
    }

    private val importOrPackage = Regex("""^[ \t]*(import|package)[ \t]""")
    private val importLine = Regex("""^[ \t]*import[ \t]+(?:static[ \t]+)?([\w.]+(?:\.\*)?)[ \t]*;?[ \t]*$""", RegexOption.MULTILINE)

    /** Each place [code] (of [path], read as [kind]) names a declaration of an old file that [ALLOWED] does not let it name. */
    fun declaredUsesIn(path: String, code: String, kind: Kind?, forbidden: Forbidden): List<String> {
        val allowed = ALLOWED.filter { it.onlyIn.isEmpty() || path in it.onlyIn }.flatMap { it.names }.toSet()
        val lines = code.split('\n')
        val lineStarts = IntArray(lines.size)
        for (i in 1 until lines.size) lineStarts[i] = lineStarts[i - 1] + lines[i - 1].length + 1
        fun lineOf(at: Int): Int = lineStarts.binarySearch(at).let { if (it >= 0) it else -it - 2 }
        val found = sortedMapOf<Int, String>()
        fun add(at: Int, name: String) {
            val line = lineOf(at)
            found.putIfAbsent(at, "$path:${line + 1}: $name (${lines[line].trim().take(160)})")
        }
        fun lineAt(at: Int) = lines[lineOf(at)]
        val plain = forbidden.plainNames
        anyOf(plain, code).forEach { add(it.range.first, it.value) }
        val candidates = forbidden.declared.filter { it.name !in allowed }
        when (kind) {
            Kind.KOTLIN -> {
                val pkg = packageOf(code)
                val imports = importLine.findAll(code).map { it.groupValues[1] }.toSet()
                val byName = candidates.groupBy { it.name }
                for (m in anyOf(byName.keys, code)) {
                    val at = m.range.first
                    // Walked back over the name's qualifier; spaces and line breaks around a '.' belong to it. Two
                    // dots side by side are the range operator (`..`, and `..<` which starts with it), never part of
                    // a qualifier: the walk ends there.
                    var q = at
                    while (q > 0) {
                        val c = code[q - 1]
                        if (c == '.' && q >= 2 && code[q - 2] == '.') break
                        if (c.isLetterOrDigit() || c == '_' || c == '.') { q--; continue }
                        if (!c.isWhitespace()) break
                        var w = q - 1
                        while (w > 0 && code[w - 1].isWhitespace()) w--
                        if ((q < at && code[q] == '.') || (w > 0 && code[w - 1] == '.')) q = w else break
                    }
                    val qualifier = code.substring(q, at).filterNot { it.isWhitespace() }
                    val line = lineAt(at)
                    for (d in byName.getValue(m.value)) {
                        val full = "${d.pkg}.${d.name}"
                        val counts = if (qualifier == "${d.pkg}.") {
                            importLine.matchEntire(line)?.groupValues?.get(1) != full
                        } else if (qualifier.isNotEmpty() && !d.extension) {
                            false
                        } else if (importOrPackage.containsMatchIn(line)) {
                            false
                        } else {
                            // An explicit import of a same-named type hides the old one. A function or property is
                            // chosen by its arguments too, so a same-named import hides nothing.
                            val shadowed = d.type && imports.any { it.endsWith(".${d.name}") && it != full }
                            full in imports || (!shadowed && (pkg == d.pkg || "${d.pkg}.*" in imports))
                        }
                        if (counts) add(at, d.name)
                    }
                }
            }
            Kind.SWIFT -> {
                anyOf(candidates.filter { it.shared }.map { it.name }, code).forEach { add(it.range.first, it.value) }
            }
            Kind.XML, Kind.TEXT, null -> {
                anyOf(candidates.map { it.name }.filter { it.first().isUpperCase() }, code).forEach { add(it.range.first, it.value) }
            }
        }
        return found.values.toList()
    }

    private val names = OLD_NAMES.joinToString("|")
    private val oldName = Regex("""(?<![\w$])($names)(?![\w$])""")

    /** Uses of an old name that neither construct nor call anything of the old path. */
    private val harmless = listOf(
        // An import by itself runs nothing (an import under another name is not harmless: the new name is not looked for).
        Regex("""^[ \t]*import[ \t]+[\w.]+\.($names)[ \t]*$""", RegexOption.MULTILINE),
        // The size of one server batch, which the time limits of the bounded operations are counted in.
        Regex("""\bSyncEngine\.SERVER_BATCH_MAX\b"""),
        // The iPhone extensions' sentences, kept as constants of the old autofill vault's companion.
        Regex("""\bAutofillVault\.(NO_SNAPSHOT|NOT_ENROLLED|EXPIRED|POLICY_UNSEEN|FORBIDDEN|NO_BIOMETRIC|USE_APP)\b(?!\s*\()"""),
        // A parameter's or a property's type: an instance can only come from a constructor or an accessor this guard
        // looks for (the old engine is built by the old session classes; the old open vault is the Android app's
        // object of that name, named wherever it is used).
        Regex(""":[ \t]*(SyncEngine|VaultSession)(?=[ \t]*[?,)=]|[ \t]*\n)"""),
    )

    enum class Kind { KOTLIN, SWIFT, XML, TEXT }

    fun kindOf(path: String): Kind? = when {
        path.contains("/META-INF/services/") -> Kind.TEXT
        path.endsWith(".kt") || path.endsWith(".kts") || path.endsWith(".java") -> Kind.KOTLIN
        path.endsWith(".swift") -> Kind.SWIFT
        path.endsWith(".xml") -> Kind.XML
        path.endsWith(".plist") || path.endsWith(".entitlements") || path.endsWith(".yml") -> Kind.TEXT
        else -> null
    }

    /** The folder that holds the whole tree, found from wherever the tests run. */
    fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "core/src/commonMain").isDirectory &&
                File(dir, "app-android").isDirectory && File(dir, "app-ios").isDirectory
            ) return dir
            dir = dir.parentFile
        }
        fail("no folder above ${System.getProperty("user.dir")} holds the whole tree")
    }

    /** Every shipped source file, by its path from the tree's root, with its text. */
    fun shippedSources(root: File): Map<String, String> {
        val roots = buildList {
            File(root, "core/src").listFiles().orEmpty()
                .filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") }
                .forEach { add(it) }
            add(File(root, "app-android/src/main"))
            add(File(root, "app-android/src/release"))
            add(File(root, "app-desktop/src/main"))
            add(File(root, "server/src/main"))
            File(root, "tools").listFiles().orEmpty().filter { it.isDirectory }.forEach { add(File(it, "src/main")) }
            for (target in listOf("Andvari", "AndvariAutoFill", "AndvariSafari")) add(File(root, "app-ios/$target"))
        }
        val files = sortedMapOf<String, String>()
        for (dir in roots.filter { it.isDirectory }) {
            dir.walkTopDown()
                .onEnter { it.name !in setOf("build", ".gradle", "node_modules") }
                .filter { it.isFile }
                .forEach { f ->
                    val path = f.relativeTo(root).invariantSeparatorsPath
                    if (kindOf(path) != null) files[path] = f.readText()
                }
        }
        val project = File(root, "app-ios/project.yml")
        if (project.isFile) files["app-ios/project.yml"] = project.readText()
        return files
    }

    /** Each place a shipped file outside [OLD_FILES] names the old path, as `path:line: name (the line)`. */
    fun wirings(sources: Map<String, String>): List<String> {
        val found = mutableListOf<String>()
        val forbidden = forbidden(sources)
        for ((path, text) in sources) {
            if (path in OLD_FILES) continue
            found += judgedBefore.getOrPut(Judged(path, text, forbidden)) { findingsIn(path, text, forbidden) }
        }
        return found
    }

    /**
     * A file's findings depend only on its path, its text and what the old files declare (one [Forbidden] per text of
     * the old files), so they are kept by those three: a planted copy of the tree reads again only the changed files.
     */
    private data class Judged(val path: String, val text: String, val forbidden: Forbidden)

    private val judgedBefore = HashMap<Judged, List<String>>()

    private fun findingsIn(path: String, text: String, forbidden: Forbidden): List<String> {
        val found = mutableListOf<String>()
        val visible = visible(path, text) { line, why -> found += "$path:$line: $why" }
        found += namesIn(path, visible)
        found += declaredUsesIn(path, visible, kindOf(path), forbidden)
        return found
    }

    /**
     * [text] of [path] as the guard reads it: Kotlin and Swift without comments, Swift without the blocks only a DEBUG
     * build compiles (a directive with nothing to close goes to [problem]), XML without comments, the rest as it is.
     */
    fun visible(path: String, text: String, problem: (line: Int, why: String) -> Unit): String = when (kindOf(path)) {
        Kind.KOTLIN -> SourceText.code(text, swift = false)
        Kind.SWIFT -> SourceText.releaseOnly(
            SourceText.code(text, swift = true),
            SourceText.code(text, swift = true, blankStrings = true),
            problem,
        )
        Kind.XML -> SourceText.withoutXmlComments(text)
        Kind.TEXT, null -> text
    }

    /** The old names [code] uses in a way that may construct or call the old path. */
    fun namesIn(path: String, code: String): List<String> {
        val harmlessRanges = harmless.flatMap { r -> r.findAll(code).map { it.range }.toList() }
        val lines = code.split('\n')
        return oldName.findAll(code)
            .filter { m -> harmlessRanges.none { m.range.first >= it.first && m.range.last <= it.last } }
            .map { m ->
                val line = code.substring(0, m.range.first).count { it == '\n' }
                "$path:${line + 1}: ${m.value} (${lines[line].trim().take(160)})"
            }
            .toList()
    }
}

/** The declarations of a Kotlin file that code outside it can name. */
internal object KotlinDeclarations {
    /**
     * A declaration [name]d in a file's declaration scope (its top level, or a class, object or interface body at any
     * depth): [topLevel] when outside every body and parameter list, [type] for a class, object, interface or type alias,
     * [extension] when it extends a type, and [owners] the bodies around it (null for one with no name).
     */
    class Found(val name: String, val topLevel: Boolean, val type: Boolean, val extension: Boolean, val owners: List<String?>)

    private val keyword = Regex("""(?<![\w$:.])(class|interface|object|fun|val|var|typealias)(?![\w$])""")
    private val typeKeyword = Regex("""(?<![\w$:.])(class|interface|object)(?![\w$])""")
    private val hidden = Regex("""(?<![\w$])(private|override)(?![\w$])""")
    private val charLiteral = Regex("""'(?:\\.|[^'\\\n]){1,8}'""")

    /** Declarations a private or overriding modifier keeps out are left out; so is anything inside a function's body. */
    fun read(text: String): List<Found> {
        val code = charLiteral.replace(SourceText.code(text, swift = false, blankStrings = true)) { " ".repeat(it.value.length) }
        class Frame(val type: Boolean, val name: String?, val parens: Int)
        val stack = ArrayDeque<Frame>()
        val starts = keyword.findAll(code).associateBy { it.range.first }
        val found = mutableListOf<Found>()
        var parens = 0
        var header = 0
        for (i in code.indices) {
            val m = starts[i]
            if (m != null && stack.all { it.type }) {
                nameOf(code, m)?.let { (name, extension) ->
                    found += Found(name, stack.isEmpty() && parens == 0, m.value != "fun" && m.value != "val" && m.value != "var", extension, stack.map { it.name })
                }
            }
            when (code[i]) {
                '(' -> parens++
                ')' -> parens--
                '{' -> {
                    val head = code.substring(header, i)
                    val type = parens == (stack.lastOrNull()?.parens ?: 0) && isTypeHeader(head)
                    stack.addLast(Frame(type, if (type) typeName(head) else null, parens))
                    header = i + 1
                }
                '}' -> { stack.removeLastOrNull(); header = i + 1 }
                ';' -> if (parens == (stack.lastOrNull()?.parens ?: 0)) header = i + 1
            }
        }
        return found
    }

    /** True when [head], the text before a `{`, opens the body of a class, object or interface. */
    private fun isTypeHeader(head: String): Boolean {
        val last = typeKeyword.findAll(head).lastOrNull() ?: return false
        var rest = head.substring(last.range.last + 1)
        for (round in 0 until 50) {
            val next = rest.replace(Regex("""\([^()]*\)"""), "")
            if (next == rest) break
            rest = next
        }
        return !Regex("""=|->|(?<![\w$])(fun|val|var)(?![\w$])""").containsMatchIn(rest)
    }

    private fun typeName(head: String): String? {
        val last = typeKeyword.findAll(head).lastOrNull() ?: return null
        return Regex("""^\s+([A-Za-z_]\w*)""").find(head.substring(last.range.last + 1))?.groupValues?.get(1)
    }

    private fun nameOf(code: String, m: MatchResult): Pair<String, Boolean>? {
        val from = code.lastIndexOfAny(charArrayOf('\n', ';', '{', '}', '(', ','), m.range.first - 1) + 1
        if (hidden.containsMatchIn(code.substring(from, m.range.first))) return null
        val after = code.substring(m.range.last + 1, minOf(code.length, m.range.last + 1 + 400))
        return when (m.value) {
            "fun" -> Regex("""^([^(={}]*?)([A-Za-z_]\w*)\s*\(""").find(after)?.let { it.groupValues[2] to it.groupValues[1].contains('.') }
            "val", "var" -> Regex("""^\s+(?:<[^>]*>\s*)?([\w<>?, ]+\.)?([A-Za-z_]\w*)""").find(after)?.let { it.groupValues[2] to it.groupValues[1].isNotEmpty() }
            else -> Regex("""^\s+([A-Za-z_]\w*)""").find(after)?.let { it.groupValues[1] to false }
        }
    }
}

/** Source text with what a compiler does not read taken out. Every result has the input's length and line breaks. */
internal object SourceText {
    /**
     * [text] with its comments blanked (nested block comments included). Text in quotes is kept, or blanked as well
     * with [blankStrings]; the code inside a string template (`${…}` in Kotlin, `\(…)` in Swift) is read as code.
     */
    fun code(text: String, swift: Boolean, blankStrings: Boolean = false): String =
        Lexer(text, swift, blankStrings).run()

    fun withoutXmlComments(text: String): String =
        Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(text) { m -> m.value.map { if (it == '\n') '\n' else ' ' }.joinToString("") }

    /**
     * The lines of Swift [code] a Release build compiles: a line inside a branch of `#if` that only a DEBUG build takes
     * (`#if DEBUG`, `#if DEBUG && …`, the `#else` of `#if !DEBUG`, at any depth) is blanked; every other branch
     * (`#else` of `#if DEBUG`, `#if os(…)`, `#if DEBUG || …`) counts as shipped. The directives are read from
     * [directives], the same code with its strings blanked, so a `#if` inside a string opens nothing. A directive
     * with nothing to close, or an `#if` never closed, is reported through [problem].
     */
    fun releaseOnly(code: String, directives: String, problem: (line: Int, why: String) -> Unit): String {
        class Frame(var debugOnly: Boolean, var afterNotDebug: Boolean)
        val directive = Regex("""^[ \t]*#(if|elseif|else|endif)\b(.*)$""")
        val stack = ArrayDeque<Frame>()
        val codeLines = code.split('\n')
        val directiveLines = directives.split('\n')
        val out = codeLines.mapIndexed { i, line ->
            val d = directive.matchEntire(directiveLines[i])
            if (d == null) {
                if (stack.any { it.debugOnly }) " ".repeat(line.length) else line
            } else {
                val cond = d.groupValues[2]
                when (d.groupValues[1]) {
                    "if" -> stack.addLast(Frame(impliesDebug(cond), negatesDebug(cond)))
                    "elseif" -> stack.lastOrNull()?.let { f ->
                        f.debugOnly = f.afterNotDebug || impliesDebug(cond)
                        f.afterNotDebug = f.afterNotDebug || negatesDebug(cond)
                    } ?: problem(i + 1, "#elseif with no #if")
                    "else" -> stack.lastOrNull()?.let { f -> f.debugOnly = f.afterNotDebug } ?: problem(i + 1, "#else with no #if")
                    else -> if (stack.removeLastOrNull() == null) problem(i + 1, "#endif with no #if")
                }
                " ".repeat(line.length)
            }
        }
        if (stack.isNotEmpty()) problem(codeLines.size, "an #if is never closed")
        return out.joinToString("\n")
    }

    private fun term(t: String) = t.trim().removePrefix("(").removeSuffix(")").trim()

    /** True when [cond] can only hold in a DEBUG build: `DEBUG`, or `DEBUG && …` (an `||` anywhere: not known). */
    private fun impliesDebug(cond: String): Boolean =
        !cond.contains("||") && cond.split("&&").any { term(it) == "DEBUG" }

    /** True when every DEBUG build makes [cond] false, so the branches after it run only in DEBUG: `!DEBUG`, `!DEBUG || …`. */
    private fun negatesDebug(cond: String): Boolean =
        !cond.contains("&&") && cond.split("||").any { term(it) == "!DEBUG" }

    private class Lexer(private val s: String, private val swift: Boolean, private val blankStrings: Boolean) {
        private val out = StringBuilder(s.length)
        private var i = 0

        fun run(): String {
            code(closer = null)
            // A closer with nothing open (code only a compiler would refuse) is kept as code, and reading goes on.
            while (i < s.length) { keep(); code(closer = null) }
            return out.toString()
        }

        private fun at(token: String) = s.startsWith(token, i)
        private fun keep() { out.append(s[i]); i++ }
        private fun blank() { out.append(if (s[i] == '\n') '\n' else ' '); i++ }
        private fun content() = if (blankStrings) blank() else keep()

        /** Code up to an unmatched [closer] (left unread), or to the end. */
        private fun code(closer: Char?) {
            val opener = when (closer) { '}' -> '{'; ')' -> '('; else -> null }
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == closer && depth == 0 -> return
                    c == closer -> { depth--; keep() }
                    c == opener -> { depth++; keep() }
                    at("//") -> while (i < s.length && s[i] != '\n') blank()
                    at("/*") -> blockComment()
                    at("\"\"\"") -> string(triple = true, hashes = 0)
                    c == '"' -> string(triple = false, hashes = 0)
                    swift && c == '#' -> rawStringOrCode()
                    !swift && c == '\'' -> charLiteral()
                    else -> keep()
                }
            }
        }

        private fun blockComment() {
            var depth = 0
            while (i < s.length) {
                when {
                    at("/*") -> { depth++; blank(); blank() }
                    at("*/") -> { depth--; blank(); blank(); if (depth == 0) return }
                    else -> blank()
                }
            }
        }

        private fun rawStringOrCode() {
            var n = 0
            while (i + n < s.length && s[i + n] == '#') n++
            if (i + n < s.length && s[i + n] == '"') {
                repeat(n) { keep() }
                string(triple = s.startsWith("\"\"\"", i), hashes = n)
            } else {
                repeat(n) { keep() }
            }
        }

        private fun string(triple: Boolean, hashes: Int) {
            val delimiter = (if (triple) "\"\"\"" else "\"") + "#".repeat(hashes)
            repeat(if (triple) 3 else 1) { keep() }
            while (i < s.length) {
                val c = s[i]
                when {
                    at(delimiter) -> { repeat(delimiter.length) { keep() }; return }
                    !triple && c == '\n' -> return
                    swift && hashes == 0 && at("\\(") -> { keep(); keep(); code(closer = ')'); if (i < s.length) keep() }
                    !swift && at("\${") -> { keep(); keep(); code(closer = '}'); if (i < s.length) keep() }
                    c == '\\' && hashes == 0 && !(triple && !swift) && i + 1 < s.length && s[i + 1] != '\n' -> { content(); content() }
                    else -> content()
                }
            }
        }

        private fun charLiteral() {
            keep()
            var n = 0
            while (i < s.length && s[i] != '\'' && s[i] != '\n' && n < 10) {
                if (s[i] == '\\' && i + 1 < s.length) keep()
                keep(); n++
            }
            if (i < s.length && s[i] == '\'') keep()
        }
    }
}

class OldPathGuardTest {
    companion object {
        /** The tree as it is, read once for every case. */
        private val real: Map<String, String> by lazy { OldPathGuard.shippedSources(OldPathGuard.repoRoot()) }
    }

    private fun firstShipped(prefix: String, suffix: String = ".kt"): String =
        real.keys.firstOrNull { it.startsWith(prefix) && it.endsWith(suffix) && it !in OldPathGuard.OLD_FILES }
            ?: fail("no shipped file under $prefix")

    /** The findings when [path] is changed by [plant], the rest of the tree as it is. Nothing is written to disk. */
    private fun plantedIn(path: String, plant: (String) -> String): List<String> {
        val text = real[path] ?: fail("$path is not a shipped file")
        return OldPathGuard.wirings(real + (path to plant(text)))
    }

    private fun appended(line: String): (String) -> String = { it.trimEnd() + "\n" + line + "\n" }

    /** The findings when each file of [plants] is changed by its plant, the rest of the tree as it is. */
    private fun plantedIn(vararg plants: Pair<String, (String) -> String>): List<String> {
        val changed = plants.associate { (path, plant) -> path to plant(real[path] ?: fail("$path is not a shipped file")) }
        return OldPathGuard.wirings(real + changed)
    }

    /** [line] appended, with `import [import]` put under the file's package line. */
    private fun withImport(import: String, line: String): (String) -> String = { text ->
        val pkg = Regex("""(?m)^package[ \t]+[\w.]+[ \t]*$""").find(text) ?: fail("no package line")
        appended(line)(text.replaceRange(pkg.range, pkg.value + "\nimport " + import))
    }

    private val mainActivity = "app-android/src/main/kotlin/io/silencelen/andvari/app/MainActivity.kt"
    private val datasetBuilder = "app-android/src/main/kotlin/io/silencelen/andvari/app/autofill/DatasetBuilder.kt"
    private val autofillUnlock = "app-android/src/main/kotlin/io/silencelen/andvari/app/autofill/AutofillUnlock.kt"
    private val syncEngine = "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/SyncEngine.kt"
    private val newRootView = "app-ios/Andvari/Views/NewRootView.swift"

    private fun assertCaught(findings: List<String>, path: String, name: String, case: String) {
        assertTrue(findings.any { it.startsWith("$path:") && it.contains(": $name (") }, "$case: caught in $path; found $findings")
    }

    @Test
    fun noShippedBuildNamesTheOldPath() {
        assertEquals(emptyList(), OldPathGuard.wirings(real), "shipped files that construct or call the old path")
    }

    @Test
    fun everyShippedSourceSetIsRead() {
        fun count(prefix: String, suffix: String) = real.keys.count { it.startsWith(prefix) && it.endsWith(suffix) }
        assertTrue(count("core/src/commonMain/", ".kt") > 100, "core's common code")
        assertTrue(count("core/src/jvmMain/", ".kt") > 0, "core's JVM code")
        assertTrue(count("core/src/jvmShared/", ".kt") > 0, "the code JVM and Android share")
        assertTrue(count("core/src/androidMain/", ".kt") > 0, "core's Android code")
        assertTrue(count("core/src/iosMain/", ".kt") > 0, "core's iPhone code")
        assertTrue(count("app-android/src/main/", ".kt") > 50, "the Android app")
        assertTrue(count("app-android/src/release/", ".kt") > 0, "the Android release build's own code")
        assertTrue("app-android/src/main/AndroidManifest.xml" in real, "the Android manifest")
        assertTrue(count("app-desktop/src/main/", ".kt") > 10, "the desktop app")
        assertTrue(count("tools/andvari-cli/src/main/", ".kt") > 5, "the command-line tool")
        assertTrue(count("server/src/main/", ".kt") > 5, "the server")
        assertTrue(count("app-ios/Andvari/", ".swift") > 20, "the iPhone app")
        assertTrue(count("app-ios/AndvariAutoFill/", ".swift") > 0, "the iPhone fill extension")
        assertTrue(count("app-ios/AndvariSafari/", ".swift") > 0, "the iPhone Safari extension")
        assertTrue(
            real.keys.none { it.contains("/src/test") || it.contains("/src/debug/") || it.contains("/build/") || it.startsWith("app-ios/AndvariUITests/") },
            "no test, debug-only or build output is read",
        )
    }

    @Test
    fun eachAllowedFileIsAnOldFileThatNamesTheOldPath() {
        val oldName = Regex("""(?<![\w$])(${OldPathGuard.OLD_NAMES.joinToString("|")})(?![\w$])""")
        for (path in OldPathGuard.ONLY_OLD_USERS) {
            val text = real[path] ?: fail("$path is gone: take it off the old path's files")
            assertTrue(oldName.containsMatchIn(SourceText.code(text, swift = false)), "$path names nothing of the old path any more: take it off the old path's files")
            val pkg = Regex("""(?m)^package[ \t]+([\w.]+)""").find(text)?.groupValues?.get(1) ?: fail("$path has no package line")
            val own = KotlinDeclarations.read(text).filter { it.topLevel }.map { it.name }
            assertTrue(own.isNotEmpty(), "$path declares nothing")
            assertTrue(
                (OldPathGuard.OLD_FILES - path).any { other ->
                    val code = SourceText.code(real.getValue(other), swift = false)
                    own.any { Regex("""(?<![\w$])$it(?![\w$])""").containsMatchIn(code) } && (code.contains("package $pkg\n") || code.contains("$pkg."))
                },
                "no other old file uses what $path declares: take it off the old path's files",
            )
        }
        for (path in OldPathGuard.OLD_FILES - OldPathGuard.ONLY_OLD_USERS.toSet()) {
            val text = real[path] ?: fail("$path is gone: take it off the old path's files")
            assertTrue(
                OldPathGuard.namesIn(path, SourceText.code(text, swift = false)).isNotEmpty(),
                "$path names nothing of the old path any more: take it off the old path's files",
            )
        }
    }

    @Test
    fun aCallPlantedInEachKindOfShippedFileIsCaught() {
        val common = firstShipped("core/src/commonMain/")
        assertCaught(plantedIn(common, appended("private val planted = SyncEngine(api, account, cache)")), common, "SyncEngine", "Kotlin common")
        val jvm = firstShipped("core/src/jvmMain/")
        assertCaught(plantedIn(jvm, appended("private val planted = SessionController.create(seams)")), jvm, "SessionController", "Kotlin JVM")
        val ios = firstShipped("core/src/iosMain/")
        assertCaught(plantedIn(ios, appended("private val planted = IosAutofill(config, null, null)")), ios, "IosAutofill", "Kotlin iPhone")
        val android = "app-android/src/main/kotlin/io/silencelen/andvari/app/MainActivity.kt"
        assertCaught(plantedIn(android, appended("suspend fun planted(c: Context) = AutofillUnlock.unlock(c, store, session, pw)")), android, "AutofillUnlock", "Android main")
        val release = firstShipped("app-android/src/release/")
        assertCaught(plantedIn(release, appended("val planted = VaultSession.getIfFresh()?.engine")), release, "VaultSession", "Android release")
        val desktop = firstShipped("app-desktop/src/main/")
        assertCaught(plantedIn(desktop, appended("val planted = UnlockLadder(store, session, rules)")), desktop, "UnlockLadder", "desktop")
        val cli = firstShipped("tools/andvari-cli/src/main/")
        assertCaught(plantedIn(cli, appended("val planted = SessionBinder(store, session, rules)")), cli, "SessionBinder", "command line")
        val manifest = "app-android/src/main/AndroidManifest.xml"
        assertCaught(
            plantedIn(manifest) { it.replace("</application>", "<activity android:name=\".app.AndvariViewModel\" android:exported=\"false\" />\n</application>") },
            manifest, "AndvariViewModel", "manifest",
        )
        val swift = "app-ios/Andvari/Views/NewRootView.swift"
        assertCaught(plantedIn(swift, appended("let planted = IosSessionController.companion.create()")), swift, "IosSessionController", "Swift outside DEBUG")
        val autoFill = firstShipped("app-ios/AndvariAutoFill/", ".swift")
        assertCaught(plantedIn(autoFill, appended("let planted = AutofillVault(config: config)")), autoFill, "AutofillVault", "Swift fill extension")
        val project = "app-ios/project.yml"
        assertCaught(plantedIn(project, appended("          NSExtensionPrincipalClass: IosSessionController")), project, "IosSessionController", "iPhone project")
    }

    @Test
    fun theSameSwiftCallInsideADebugOnlyBlockIsNotShipped() {
        val swift = "app-ios/Andvari/Views/NewRootView.swift"
        val call = "let planted = IosSessionController.companion.create()"
        for (block in listOf(
            "#if DEBUG\n$call\n#endif",
            "#if DEBUG\n#if os(iOS)\n$call\n#endif\n#endif",
            "#if os(iOS)\n#if DEBUG\n$call\n#endif\n#endif",
            "#if DEBUG && targetEnvironment(simulator)\n$call\n#endif",
            "#if !DEBUG\nlet shipped = 1\n#else\n$call\n#endif",
            "#if !DEBUG\nlet shipped = 1\n#elseif os(iOS)\n$call\n#endif",
            "#if DEBUG\n    #if canImport(UIKit)\n    $call\n    #else\n    $call\n    #endif\n#endif",
            "// $call",
            "/* /* a nested comment */ $call */",
        )) {
            assertEquals(emptyList(), plantedIn(swift, appended(block)), "not compiled into a Release build: $block")
        }
    }

    @Test
    fun aSwiftCallInABranchAReleaseBuildTakesIsCaught() {
        val swift = "app-ios/Andvari/Views/NewRootView.swift"
        val call = "let planted = IosSessionController.companion.create()"
        for (block in listOf(
            "#if DEBUG\nlet debug = 1\n#else\n$call\n#endif",
            "#if DEBUG\nlet debug = 1\n#elseif os(iOS)\n$call\n#endif",
            "#if !DEBUG\n$call\n#endif",
            "#if os(iOS)\n$call\n#endif",
            "#if DEBUG || targetEnvironment(simulator)\n$call\n#endif",
            "#if DEBUG\n#if os(iOS)\nlet debug = 1\n#endif\n#endif\n$call",
            "/* #if DEBUG */\n$call",
            "let text = \"\"\"\n#if DEBUG\n\"\"\"\n$call",
            "let url = \"https://example.com\"; $call",
            "let text = \"\\(name) // not a comment\"; $call",
        )) {
            assertCaught(plantedIn(swift, appended(block)), swift, "IosSessionController", block)
        }
    }

    @Test
    fun anUnbalancedSwiftDirectiveIsReported() {
        val swift = "app-ios/Andvari/Views/NewRootView.swift"
        assertTrue(plantedIn(swift, appended("#if DEBUG")).any { it.startsWith("$swift:") && it.contains("never closed") })
        assertTrue(plantedIn(swift, appended("#endif")).any { it.startsWith("$swift:") && it.contains("#endif with no #if") })
        assertTrue(plantedIn(swift, appended("#else")).any { it.startsWith("$swift:") && it.contains("#else with no #if") })
    }

    @Test
    fun kotlinIsReadAsTheCompilerReadsIt() {
        val common = firstShipped("core/src/commonMain/")
        for (hidden in listOf(
            "// val planted = SyncEngine(api)",
            "/** A [SyncEngine] in a comment. */",
            "/* /* nested */ SyncEngine(api) */",
            "import io.example.core.client.SyncEngine",
            "private fun limit(rows: Int) = rows / SyncEngine.SERVER_BATCH_MAX",
            "private val words = AutofillVault.NO_SNAPSHOT",
            "private fun lines(engine: SyncEngine, account: Account): Int = 0",
            "private fun maybe(engine: SyncEngine?) = engine",
            "private class Rules(private val session: VaultSession)",
        )) {
            assertEquals(emptyList(), plantedIn(common, appended(hidden)), "neither constructs nor calls: $hidden")
        }
        for ((line, name) in listOf(
            "private val k = Class.forName(\"core.client.SyncEngine\")" to "SyncEngine",
            "private val u = \"https://example.com\"; private val e = SyncEngine(api)" to "SyncEngine",
            "private val t = \"\${SessionController.create(seams)}\"" to "SessionController",
            "private val c = '\"'; private val e = SyncEngine(api)" to "SyncEngine",
            "private val r = \"\"\"a // b\"\"\"; private val e = SyncEngine(api)" to "SyncEngine",
            "import io.example.core.client.SyncEngine as Engine" to "SyncEngine",
            "private val v = AutofillVault(snapshot)" to "AutofillVault",
            "private val v = AutofillVault.Companion" to "AutofillVault",
            "class Planted : SyncEngine(api)" to "SyncEngine",
            "private val q = SyncEngine.create(api)" to "SyncEngine",
            "private val s = VaultSession.getIfFresh()?.engine" to "VaultSession",
            "private val m = AndvariViewModel(app)" to "AndvariViewModel",
        )) {
            assertCaught(plantedIn(common, appended(line)), common, name, line)
        }
    }

    @Test
    fun aHelperDeclaredInAnOldFileIsCaughtWhereverItIsCalled() {
        for ((plant, name) in listOf(
            withImport("io.silencelen.andvari.app.autofill.AutofillHardLock", "fun planted() = AutofillHardLock.arm()") to "AutofillHardLock",
            appended("fun planted() = io.silencelen.andvari.app.autofill.AutofillHardLock.arm()") to "AutofillHardLock",
            withImport("io.silencelen.andvari.app.autofill.AutofillHardLock as Lock", "fun planted() = Lock.arm()") to "AutofillHardLock",
            appended("suspend fun planted() = UsageRecorder.flush()") to "UsageRecorder",
            withImport("io.silencelen.andvari.app.UsageRecorder.peek", "fun planted() = peek()") to "UsageRecorder",
            appended("val planted = trustGateRender(\"https://example.com\")") to "trustGateRender",
            appended("fun planted(p: TrustGatePrompt) = p") to "TrustGatePrompt",
        )) {
            assertCaught(plantedIn(mainActivity, plant), mainActivity, name, "$name from the Android app")
        }
        val common = firstShipped("core/src/commonMain/")
        assertCaught(
            plantedIn(common, withImport("io.silencelen.andvari.core.client.session.RecoveryCapture", "private val planted = RecoveryCapture(session)")),
            common, "RecoveryCapture", "an old class from core",
        )
    }

    @Test
    fun aNewHelperAddedToAnOldFileIsForbiddenAtOnce() {
        assertCaught(
            plantedIn(
                autofillUnlock to appended("internal fun plantedOpener() = VaultSession.getIfFresh()"),
                mainActivity to withImport("io.silencelen.andvari.app.autofill.plantedOpener", "val planted = plantedOpener()"),
            ),
            mainActivity, "plantedOpener", "a new function of an old Android file",
        )
        val desktop = firstShipped("app-desktop/src/main/")
        assertCaught(
            plantedIn(
                syncEngine to appended("object PlantedHelper { fun open() = 1 }"),
                desktop to withImport("io.silencelen.andvari.core.client.PlantedHelper", "val planted = PlantedHelper.open()"),
            ),
            desktop, "PlantedHelper", "a new object of an old core file",
        )
    }

    @Test
    fun aSwiftCallOfAnOldFilesFacadeOrTypeIsCaught() {
        for ((line, name) in listOf(
            "let planted = SyncEngineKt.plantedHelper()" to "SyncEngineKt",
            "let planted = IosSessionControllerKt.groupSnapshotPath(group: \"g\")" to "IosSessionControllerKt",
            "let planted = AppGroupServerShare(suite: \"s\")" to "AppGroupServerShare",
            "let planted: CaptureSetupReady? = nil" to "CaptureSetupReady",
        )) {
            assertCaught(plantedIn(newRootView, appended(line)), newRootView, name, line)
        }
        val autoFill = firstShipped("app-ios/AndvariAutoFill/", ".swift")
        assertCaught(plantedIn(autoFill, appended("let planted = SessionControllerKt.plantedHelper()")), autoFill, "SessionControllerKt", "fill extension")
        assertCaught(plantedIn(mainActivity, appended("val planted = AutofillUnlockKt.plantedHelper()")), mainActivity, "AutofillUnlockKt", "a JVM facade")
        assertEquals(
            emptyList(),
            plantedIn(newRootView, appended("#if DEBUG\nlet planted = SyncEngineKt.plantedHelper()\n#endif")),
            "a facade call only a DEBUG build compiles",
        )
    }

    @Test
    fun anAllowedUseStaysAllowedOnlyWhereItIsAllowed() {
        assertEquals(emptyList(), plantedIn("app-android/src/main/kotlin/io/silencelen/andvari/app/AndvariApplication.kt", appended("private val planted = AndroidClocks")), "the clocks where they are allowed")
        val common = firstShipped("core/src/commonMain/")
        assertEquals(
            emptyList(),
            plantedIn(common, withImport("io.silencelen.andvari.core.app.FillLogin", "private fun planted(l: FillLogin): FillLogin = l")),
            "a fill value type, allowed anywhere",
        )
        assertCaught(
            plantedIn(datasetBuilder, withImport("io.silencelen.andvari.app.AndroidClocks", "private val planted = AndroidClocks")),
            datasetBuilder, "AndroidClocks", "the clocks outside the files that may use them",
        )
    }

    @Test
    fun theOldFilesDeclarationsAreReadFromTheFilesThemselves() {
        val forbidden = OldPathGuard.forbidden(real)
        val names = forbidden.declared.map { it.name }.toSet()
        for (name in listOf("AutofillHardLock", "UsageRecorder", "trustGateRender", "AndroidClocks", "RecoveryCapture", "AppGroupServerShare", "groupSnapshotPath")) {
            assertTrue(name in names, "$name is declared in an old file; found $names")
        }
        assertTrue(forbidden.declared.single { it.name == "AutofillHardLock" }.pkg == "io.silencelen.andvari.app.autofill", "read with its package")
        for (name in listOf("SyncEngineKt", "SessionControllerKt", "AutofillUnlockKt", "IosSessionControllerKt", "UsageRecorderKt", "CaptureSetupReady")) {
            assertTrue(name in forbidden.plainNames, "$name is a facade or nested type name; found ${forbidden.plainNames}")
        }
        val planted = OldPathGuard.forbidden(real + (autofillUnlock to appended("internal fun plantedOpener() = 1")(real.getValue(autofillUnlock))))
        assertTrue(planted.declared.any { it.name == "plantedOpener" }, "a helper added to an old file is forbidden with no other change")
    }

    @Test
    fun theDeclarationReaderReadsWhatOtherCodeCanName() {
        val text = """
            package p
            /** class InComment */
            class Top(val ctorProp: Int, private val hiddenProp: Int) {
                fun member() { val local = 1; class LocalType }
                class Nested { object Deeper }
                companion object { const val INNER = 1 }
                override fun toString() = "class InString"
            }
            fun topFun(x: Int = 1): Int { val k = Top::class; return x }
            fun <T> List<T>.extFun(): Int = size
            val String.extProp: Int get() = length
            internal const val TOP_CONST = 'x'.code
            private fun hiddenFun() = 1
            typealias Alias = Top
            object TopObject : Runnable { override fun run() {} }
            val anonymous = object : Runnable { override fun run() {} }
            sealed interface Shape { data class Round(val r: Int) : Shape }
        """.trimIndent()
        val found = KotlinDeclarations.read(text)
        assertEquals(
            setOf("Top", "topFun", "extFun", "extProp", "TOP_CONST", "Alias", "TopObject", "anonymous", "Shape"),
            found.filter { it.topLevel }.map { it.name }.toSet(),
        )
        assertEquals(setOf("extFun", "extProp"), found.filter { it.topLevel && it.extension }.map { it.name }.toSet())
        val nested = found.filter { !it.topLevel && it.type }.map { it.owners.joinToString("") + it.name }.toSet()
        assertEquals(setOf("TopNested", "TopNestedDeeper", "ShapeRound"), nested)
        val names = found.map { it.name }.toSet()
        for (absent in listOf("InComment", "InString", "local", "LocalType", "hiddenProp", "hiddenFun", "toString", "run", "k")) {
            assertTrue(absent !in names, "$absent is not a declaration other code can name; found $names")
        }
    }

    /** [path]'s text as the guard reads it: Kotlin and Swift without comments, Swift without its DEBUG-only blocks. */
    private fun readAsTheGuard(path: String): String =
        OldPathGuard.visible(path, real[path] ?: fail("$path is not a shipped file")) { _, _ -> }

    @Test
    fun eachAllowedNameIsAnOldDeclarationStillUsedWhereItIsAllowed() {
        val forbidden = OldPathGuard.forbidden(real)
        fun uses(path: String, name: String) = Regex("""(?<![\w$])$name(?![\w$])""").containsMatchIn(readAsTheGuard(path))
        for (entry in OldPathGuard.ALLOWED) {
            assertTrue(entry.why.isNotBlank(), "${entry.names} says why")
            for (name in entry.names) {
                assertTrue(forbidden.declared.any { it.name == name }, "$name is declared at the top of an old file: take it off the list")
                val users = if (entry.onlyIn.isEmpty()) real.keys - OldPathGuard.OLD_FILES.toSet() else entry.onlyIn
                assertTrue(
                    users.any { path -> Regex("""(?<![\w$])$name(?![\w$])""").containsMatchIn(real[path] ?: fail("$path is not a shipped file")) },
                    "$name is no longer used where it is allowed: take it off the list",
                )
                // Pinned per name and file, on the text the guard reads: a comment alone keeps no name allowed.
                if (entry.onlyIn.isEmpty()) {
                    assertTrue(users.any { uses(it, name) }, "$name is used nowhere outside a comment: take it off the list")
                }
                for (path in entry.onlyIn) {
                    assertTrue(path !in OldPathGuard.OLD_FILES, "$path is an old file, which the guard does not read: take it off the list")
                    assertTrue(uses(path, name), "$path does not use $name outside a comment: take it off that name's list")
                }
            }
            for (path in entry.onlyIn) {
                assertTrue(entry.names.any { Regex("""(?<![\w$])$it(?![\w$])""").containsMatchIn(real.getValue(path)) }, "$path no longer uses ${entry.names}")
            }
        }
    }

    @Test
    fun anImportedFunctionOfTheSameNameDoesNotHideTheOldOne() {
        // A function or property is chosen among imports, the own package and star imports by its arguments too, so an
        // import of a same-named one does not tell which one a call reaches: the old one counts.
        val call = withImport("io.silencelen.andvari.core.client.session.trustGateRender", "val planted = trustGateRender(origin)")
        assertCaught(plantedIn(mainActivity, call), mainActivity, "trustGateRender", "the old one-argument function beside an imported one")
    }

    @Test
    fun aFullNameBrokenAcrossLinesIsCaught() {
        for (line in listOf(
            "fun planted() = io.silencelen.andvari.app.autofill\n    .AutofillHardLock.arm()",
            "fun planted() = io.silencelen.andvari.app.autofill.\n    AutofillHardLock.arm()",
            "fun planted() = io.silencelen.andvari.app\n    .autofill\n    .AutofillHardLock.arm()",
            "fun planted() = io . silencelen . andvari . app . autofill . AutofillHardLock.arm()",
        )) {
            assertCaught(plantedIn(mainActivity, appended(line)), mainActivity, "AutofillHardLock", line)
        }
    }

    @Test
    fun aRangeBeforeAHelperIsNotItsQualifier() {
        // `..` and `..<` are the range operator, one token each: the name after them is called, not reached through a
        // value, whatever spaces or line breaks stand around them.
        val forms = listOf(
            "fun planted() = 0 .. trustGateRender(\"https://example.com\").length",
            "fun planted() = 0..trustGateRender(\"https://example.com\").length",
            "fun planted(a: Int) = a ..\n    trustGateRender(\"https://example.com\").length",
            "fun planted(a: Int) = a\n    ..trustGateRender(\"https://example.com\").length",
            "fun planted(x: Int) = x ..< trustGateRender(\"https://example.com\").length",
            "fun planted(x: Int) = x..<trustGateRender(\"https://example.com\").length",
            "fun planted() = listOf(1).map { 0 .. trustGateRender(\"https://example.com\").length }",
        )
        val missed = forms.filterNot { line ->
            plantedIn(mainActivity, appended(line)).any { it.startsWith("$mainActivity:") && it.contains(": trustGateRender (") }
        }
        assertEquals(emptyList(), missed, "each form calls the old helper")
        for (line in forms) {
            assertCaught(plantedIn(mainActivity, appended(line)), mainActivity, "trustGateRender", line)
        }
        // A member reached through a value after a range stays that value's member.
        val member = "fun planted(other: Other) = 0 .. other.trustGateRender(\"https://example.com\").length"
        assertTrue(
            plantedIn(mainActivity, appended(member)).none { it.contains(": trustGateRender (") },
            "a member call after a range is not the old helper",
        )
    }

    @Test
    fun aFileOnlyTheOldFilesUseIsGuardedToo() {
        val desktop = firstShipped("app-desktop/src/main/")
        assertCaught(
            plantedIn(desktop, withImport("io.silencelen.andvari.core.app.VaultMoves", "private val planted = VaultMoves()")),
            desktop, "VaultMoves", "the old move rules from the desktop app",
        )
    }

    @Test
    fun anUnchangedFileIsJudgedAgainWhenAnOldFileChanges() {
        assertEquals(emptyList(), plantedIn(mainActivity) { it }, "the tree as it is")
        assertCaught(
            plantedIn("app-android/src/main/kotlin/io/silencelen/andvari/app/UsageRecorder.kt", appended("class MainActivity")),
            mainActivity, "MainActivity", "a declaration added to an old file of the same package",
        )
    }

    @Test
    fun aSameNamedDeclarationOfAnotherPackageIsNotTheOldOne() {
        val desktop = firstShipped("app-desktop/src/main/")
        assertEquals(
            emptyList(),
            plantedIn(desktop, withImport("io.silencelen.andvari.core.app.TrustGatePrompt", "private fun planted(p: TrustGatePrompt) = p")),
            "the shared code's own prompt type",
        )
        assertCaught(
            plantedIn(desktop, withImport("io.silencelen.andvari.app.TrustGatePrompt", "private fun planted(p: TrustGatePrompt) = p")),
            desktop, "TrustGatePrompt", "the old Android prompt type, imported",
        )
    }
}
