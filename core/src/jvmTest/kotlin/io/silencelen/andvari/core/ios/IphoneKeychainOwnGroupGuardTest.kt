package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Source guards for the iPhone's session-grade Keychain item (the session's tokens, a waiting operator-help request key
 * and the sealed vault-key record), read from the shipped sources as text:
 *
 * 1. Every Keychain caller in the iPhone's shipped code is a known one, with a stated role ([KNOWN]). A new file that
 *    calls the Keychain is red until it is placed here.
 * 2. The session store ([Role.SESSION_STORE]): the query of every read, update and add names `kSecAttrAccessGroup`
 *    directly, with a value that is not the App Group; an update's changes never name a group (that would move the
 *    item). The delete may stay broad. The nullable `*owned.group(...)` spread does not count: with null it names
 *    nothing.
 * 3. Every place that makes the session store hands it the app's own group as a named `ownGroup =` argument, never the
 *    App Group.
 * 4. The seam the store calls through ([Role.SEAM]) only forwards: it builds and changes no dictionary.
 * 5. The old path's Keychain stores (the ungrouped `KeychainSecrets` and its quick-unlock keys) are made only by the old
 *    path's own files, so the new path never keeps a token there.
 *
 * A net for the commonest slips, read with patterns, not a proof. Each scanner is first run on planted text, so a
 * scanner that finds nothing because it is broken goes red.
 *
 * It runs in core's JVM tests (`:core:jvmTest`), whose declared inputs include core's main source sets and the iPhone
 * app's Swift.
 */
class IphoneKeychainOwnGroupGuardTest {
    enum class Role { SESSION_STORE, SEAM, GROUP_PROBE, SHARED_KEYS, OLD_PATH }

    private val pkg: String = IphoneKeychainOwnGroupGuardTest::class.java.packageName.replace('.', '/')
    private val ios: String = "core/src/iosMain/kotlin/$pkg/"

    /** Every file of the iPhone's shipped code that may call the Keychain, and why it may. */
    private val known: Map<String, Role> = mapOf(
        // The session-grade store: tokens, a request key and the sealed vault-key record. The app's own group only.
        "${ios}IosAppStores.kt" to Role.SESSION_STORE,
        // The seam the session store calls through: forwards, builds nothing.
        "${ios}KeychainItemCalls.kt" to Role.SEAM,
        // The probe that learns the app's own group: one throwaway item with no secret, added and deleted at once.
        "${ios}KeychainOwnGroup.kt" to Role.GROUP_PROBE,
        // The Face ID keys of the Secure Enclave: in the App Group by design, so both extensions can open the fill.
        "${ios}IosSecureEnclave.kt" to Role.SHARED_KEYS,
        // The old path's stores, compiled in but never run by a shipped build.
        "${ios}IosStorage.kt" to Role.OLD_PATH,
        "${ios}IosQuickUnlockKeys.kt" to Role.OLD_PATH,
        "${ios}IosOldStores.kt" to Role.OLD_PATH,
    )

    /** The old path's files that may make its ungrouped Keychain stores. */
    private val oldMakers: Set<String> = setOf(
        "${ios}IosStorage.kt",
        "${ios}IosQuickUnlockKeys.kt",
        "${ios}IosOldStores.kt",
        "${ios}IosSessionController.kt",
    )

    private val keychainCall = Regex("""\b(SecItemCopyMatching|SecItemUpdate|SecItemAdd|SecItemDelete|itemCopyMatching|itemUpdate|itemAdd|itemDelete)\s*\(""")
    private val storeCall = Regex("""\b(SecItemCopyMatching|SecItemUpdate|SecItemAdd|itemCopyMatching|itemUpdate|itemAdd)\s*\(""")

    /** A value that names the shared group, or where it is kept. */
    private val sharedGroup = Regex("""APP_GROUP|"group\.|groupSuite|groupDir|sharedSuite|sharedGroup""")

    // ------------------------------------------------------------------ reading source

    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    /** The iPhone's shipped code: core's iPhone main source sets, and the app's and extensions' Swift (no test target). */
    private fun shipped(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val src = File(root, "core/src")
        src.listFiles().orEmpty().filter { it.isDirectory && Regex("""ios\w*Main""").matches(it.name) }.forEach { set ->
            set.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { out[it.relativeTo(root).invariantSeparatorsPath] = it.readText() }
        }
        File(root, "app-ios").walkTopDown()
            .onEnter { it.name != "build" && !it.name.endsWith("Tests") && it.name != "DerivedData" }
            .filter { it.isFile && it.extension == "swift" }
            .forEach { out[it.relativeTo(root).invariantSeparatorsPath] = it.readText() }
        assertTrue(out.keys.any { it.endsWith("/IosAppStores.kt") }, "the walk reached the session store (${out.size} files)")
        assertTrue(out.keys.any { it.endsWith(".swift") }, "the walk reached the iPhone app's Swift")
        return out
    }

    /** [text] with its comments blanked (same length, line breaks kept). Strings stay. */
    private fun code(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        fun blank(until: Int) {
            while (i < until) {
                out.append(if (text[i] == '\n') '\n' else ' ')
                i++
            }
        }
        while (i < text.length) {
            val c = text[i]
            when {
                text.startsWith("//", i) -> blank(text.indexOf('\n', i).let { if (it < 0) text.length else it })
                text.startsWith("/*", i) -> {
                    var depth = 0
                    var j = i
                    while (j < text.length) {
                        if (text.startsWith("/*", j)) {
                            depth++
                            j += 2
                        } else if (text.startsWith("*/", j)) {
                            depth--
                            j += 2
                            if (depth == 0) break
                        } else {
                            j++
                        }
                    }
                    blank(minOf(j, text.length))
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                    out.append(text, i, end)
                    i = end
                }
                c == '"' -> {
                    val end = stringEnd(text, i)
                    out.append(text, i, end)
                    i = end
                }
                c == '\'' -> {
                    val end = charEnd(text, i)
                    out.append(text, i, end)
                    i = end
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** Where the one-line string that opens at [start] ends (just past its closing quote). */
    private fun stringEnd(text: String, start: Int): Int {
        var j = start + 1
        while (j < text.length && text[j] != '"' && text[j] != '\n') {
            if (text[j] == '\\') j++
            j++
        }
        return minOf(j + 1, text.length)
    }

    /** Where a character literal that opens at [start] ends; a lone quote is one character. */
    private fun charEnd(text: String, start: Int): Int {
        val close = text.indexOf('\'', start + 1)
        if (close < 0 || close - start > 8 || text.substring(start, close).contains('\n')) return start + 1
        return close + 1
    }

    /** [code] with every string's inside blanked, so brackets and names in strings count for nothing. */
    private fun masked(code: String): String {
        val out = StringBuilder(code)
        var i = 0
        while (i < code.length) {
            val end = when {
                code.startsWith("\"\"\"", i) -> code.indexOf("\"\"\"", i + 3).let { if (it < 0) code.length else it + 3 }
                code[i] == '"' -> stringEnd(code, i)
                code[i] == '\'' -> charEnd(code, i)
                else -> -1
            }
            if (end < 0) {
                i++
                continue
            }
            for (k in i + 1 until end - 1) if (out[k] != '\n') out.setCharAt(k, ' ')
            i = maxOf(end, i + 1)
        }
        return out.toString()
    }

    /** The bracket that closes the one at [open] in [m], or -1. */
    private fun closing(m: String, open: Int): Int {
        var depth = 0
        for (k in open until m.length) {
            when (m[k]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> {
                    depth--
                    if (depth == 0) return k
                }
            }
        }
        return -1
    }

    /** The top-level arguments between [open] and [close], as ranges of the text, blank ones dropped. */
    private fun arguments(m: String, open: Int, close: Int): List<IntRange> {
        val out = ArrayList<IntRange>()
        var depth = 0
        var start = open + 1
        for (k in open + 1 until close) {
            when (m[k]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) {
                    out += start until k
                    start = k + 1
                }
            }
        }
        out += start until close
        return out.filter { m.substring(it.first, it.last + 1).isNotBlank() }
    }

    private fun lineOf(text: String, at: Int): Int = text.substring(0, at).count { it == '\n' } + 1

    private fun IntRange.of(s: String): String = s.substring(first, last + 1).trim()

    /** Whether the name at [at] is declared there (`fun name(`, `class Name(`), not called. */
    private fun declaredAt(m: String, at: Int): Boolean =
        Regex("""\b(fun|class)\s+$""").containsMatchIn(m.substring(maxOf(0, at - 24), at))

    // ------------------------------------------------------------------ 1. every Keychain caller is known

    private fun callers(files: Map<String, String>): List<String> =
        files.filter { (_, text) -> keychainCall.containsMatchIn(masked(code(text))) }.keys.toList()

    private fun unknownCallers(files: Map<String, String>): List<String> = callers(files).filter { it !in known }

    @Test
    fun theCallerScannerFindsAPlantedCaller() {
        val planted = mapOf(
            "${ios}Planted.kt" to "val status = SecItemAdd(query, null)\n",
            "${ios}Comment.kt" to "// SecItemAdd(query, null) is never called here\nval x = 1\n",
            "${ios}Words.kt" to "val s = \"SecItemCopyMatching(query, out)\"\n",
            "app-ios/AndvariSafari/Planted.swift" to "let status = SecItemCopyMatching(query as CFDictionary, &out)\n",
            "${ios}IosSecureEnclave.kt" to "val status = SecItemCopyMatching(query, out.ptr)\n",
        )
        assertEquals(listOf("${ios}Planted.kt", "app-ios/AndvariSafari/Planted.swift"), unknownCallers(planted))
    }

    @Test
    fun everyKeychainCallerInTheIphonesShippedCodeIsKnown() {
        val files = shipped()
        assertTrue(callers(files).contains("${ios}IosAppStores.kt"), "the session store calls the Keychain")
        assertEquals(emptyList(), unknownCallers(files), "a Keychain caller with no stated role: add it to the known list, with why")
    }

    // ------------------------------------------------------------------ 2. the session store's queries

    class StoreReport(val problems: List<String>, val kinds: Set<String>)

    /** The arguments of the dictionary [arg] is, or names (`val name = owned.dictionary(...)` before [before]). */
    private fun dictionary(m: String, arg: IntRange, before: Int): List<IntRange>? {
        val text = arg.of(m)
        val inline = Regex("""^[\w.]*dictionary\s*\(""").find(text)
        val open = if (inline != null) {
            m.indexOf('(', arg.first + m.substring(arg.first, arg.last + 1).indexOf(text))
        } else {
            if (!Regex("""^\w+$""").matches(text)) return null
            val decl = Regex("""\bval\s+${Regex.escape(text)}\s*=\s*[\w.]*dictionary\s*\(""").findAll(m.substring(0, before)).lastOrNull() ?: return null
            decl.range.last
        }
        val close = closing(m, open)
        if (close < 0) return null
        return arguments(m, open, close)
    }

    /** The value of the dictionary's `kSecAttrAccessGroup to <value>` entry, or null when it has none. */
    private fun groupValue(c: String, entries: List<IntRange>): String? =
        entries.map { it.of(c) }.firstNotNullOfOrNull { Regex("""^kSecAttrAccessGroup\s+to\s+(.+)$""", RegexOption.DOT_MATCHES_ALL).find(it)?.groupValues?.get(1)?.trim() }

    private fun sessionStore(rel: String, text: String): StoreReport {
        val c = code(text)
        val m = masked(c)
        val problems = ArrayList<String>()
        val kinds = LinkedHashSet<String>()
        for (hit in storeCall.findAll(m)) {
            if (declaredAt(m, hit.range.first)) continue
            val name = hit.groupValues[1]
            val kind = when {
                name.endsWith("CopyMatching") -> "read"
                name.endsWith("Update") -> "update"
                else -> "add"
            }
            kinds += kind
            val at = "$rel:${lineOf(c, hit.range.first)}: the $kind ($name)"
            val open = hit.range.last
            val close = closing(m, open)
            if (close < 0) {
                problems += "$at: its arguments do not close"
                continue
            }
            val args = arguments(m, open, close)
            val query = args.firstOrNull()?.let { dictionary(m, it, hit.range.first) }
            if (query == null) {
                problems += "$at: its query is not a dictionary built in this file"
                continue
            }
            val group = groupValue(c, query)
            when {
                group == null -> problems += "$at names no kSecAttrAccessGroup"
                sharedGroup.containsMatchIn(group) -> problems += "$at names the shared group ($group)"
            }
            if (kind == "update") {
                val changes = args.getOrNull(1)?.let { dictionary(m, it, hit.range.first) }
                when {
                    changes == null -> problems += "$at: its changes are not a dictionary built in this file"
                    changes.any { Regex("""^kSecAttrAccessGroup\b""").containsMatchIn(it.of(c)) } -> problems += "$at moves the item to another group"
                }
            }
        }
        return StoreReport(problems, kinds)
    }

    /** Today's store, in the shape it is written, with GROUP where the fix names the group. The delete stays broad. */
    private val plantedStore = """
        internal class KeychainStateFile(private val service: String, private val account: String) : DeviceStateFile {
            private fun readOnce(): Got = memScoped {
                val owned = CfOwned()
                val query = owned.dictionary(
                    kSecClass to kSecClassGenericPassword,
                    kSecAttrService to owned.retain(service),
                    // kSecAttrAccessGroup to owned.retain(ownGroup),
                    kSecAttrAccount to owned.retain(account),GROUP
                    kSecReturnData to kCFBooleanTrue,
                    kSecMatchLimit to kSecMatchLimitOne,
                )
                val out = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, out.ptr)
                Got.None
            }

            override fun replace(text: String) {
                val owned = CfOwned()
                val match = owned.dictionary(
                    kSecClass to kSecClassGenericPassword,
                    kSecAttrService to owned.retain(service),
                    kSecAttrAccount to owned.retain(account),GROUP
                )
                val updated = SecItemUpdate(match, owned.dictionary(kSecValueData to owned.retain(data)CHANGES))
                if (updated == errSecSuccess) return
                val add = owned.dictionary(
                    kSecClass to kSecClassGenericPassword,
                    kSecAttrService to owned.retain(service),
                    kSecAttrAccount to owned.retain(account),GROUP
                    kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                    kSecValueData to owned.retain(data),
                )
                val added = SecItemAdd(add, null)
                check(added == errSecSuccess) { "the Keychain refused to add the session-grade store (SecItemAdd)" }
            }

            fun delete(): Boolean {
                val owned = CfOwned()
                val status = SecItemDelete(
                    owned.dictionary(kSecClass to kSecClassGenericPassword, kSecAttrService to owned.retain(service), kSecAttrAccount to owned.retain(account)),
                )
                return status == errSecSuccess || status == errSecItemNotFound
            }
        }
    """.trimIndent()

    private fun store(group: String, changes: String = "", seam: Boolean = false): String {
        val text = plantedStore.replace("GROUP", group).replace("CHANGES", changes)
        if (!seam) return text
        return text.replace("SecItemCopyMatching(", "calls.itemCopyMatching(").replace("SecItemUpdate(", "calls.itemUpdate(")
            .replace("SecItemAdd(", "calls.itemAdd(").replace("SecItemDelete(", "calls.itemDelete(")
    }

    private val own = "\n            kSecAttrAccessGroup to owned.retain(ownGroup),"

    @Test
    fun theStoreScannerFindsTodaysThreeQueriesAndPassesTheFix() {
        val today = sessionStore("planted.kt", store(""))
        assertEquals(setOf("read", "update", "add"), today.kinds)
        assertEquals(3, today.problems.size, today.problems.joinToString("\n"))
        assertTrue(today.problems.all { it.endsWith("names no kSecAttrAccessGroup") }, today.problems.joinToString("\n"))
        assertTrue(today.problems.none { "SecItemDelete" in it }, "the delete may stay broad")

        val fixed = sessionStore("planted.kt", store(own))
        assertEquals(emptyList(), fixed.problems)
        assertEquals(setOf("read", "update", "add"), fixed.kinds)

        assertEquals(3, sessionStore("planted.kt", store("", seam = true)).problems.size, "through the seam: the same three")
        assertEquals(emptyList(), sessionStore("planted.kt", store(own, seam = true)).problems, "through the seam, fixed")
    }

    @Test
    fun theStoreScannerRefusesTheSharedGroupTheNullableSpreadAndAMove() {
        val shared = sessionStore("planted.kt", store("\n kSecAttrAccessGroup to owned.retain(IosHostChoices.APP_GROUP),"))
        assertEquals(3, shared.problems.size, shared.problems.joinToString("\n"))
        assertTrue(shared.problems.all { "names the shared group" in it })

        val literal = sessionStore("planted.kt", store("\n kSecAttrAccessGroup to owned.retain(\"group.com.example\"),"))
        assertEquals(3, literal.problems.size, literal.problems.joinToString("\n"))

        val spread = sessionStore("planted.kt", store("\n *owned.group(ownGroup),"))
        assertEquals(3, spread.problems.size, "the nullable spread names nothing when it is null")

        val moved = sessionStore("planted.kt", store(own, changes = ", kSecAttrAccessGroup to owned.retain(other)"))
        assertEquals(1, moved.problems.size, moved.problems.joinToString("\n"))
        assertTrue(moved.problems.single().endsWith("moves the item to another group"))

        val elsewhere = sessionStore("planted.kt", "val status = SecItemCopyMatching(queryFromSomewhere(), out.ptr)\n")
        assertEquals(1, elsewhere.problems.size)
        assertTrue(elsewhere.problems.single().endsWith("its query is not a dictionary built in this file"))
    }

    @Test
    fun theSessionStoreNamesTheAppsOwnGroupOnReadUpdateAndAdd() {
        val files = shipped()
        val stores = known.filterValues { it == Role.SESSION_STORE }.keys
        val reports = stores.map { rel -> sessionStore(rel, files[rel] ?: fail("$rel is not in the shipped code")) }
        assertEquals(setOf("read", "update", "add"), reports.flatMap { it.kinds }.toSet(), "the store reads, updates and adds")
        assertEquals(emptyList(), reports.flatMap { it.problems }, "a session-store query that does not name the app's own group")
    }

    // ------------------------------------------------------------------ 3. every place that makes the store names the own group

    private fun constructions(files: Map<String, String>): List<String> {
        val problems = ArrayList<String>()
        for ((rel, text) in files) {
            if (!rel.endsWith(".kt")) continue
            val c = code(text)
            val m = masked(c)
            for (hit in Regex("""\bKeychainStateFile\s*\(""").findAll(m)) {
                if (declaredAt(m, hit.range.first)) continue
                val close = closing(m, hit.range.last)
                val at = "$rel:${lineOf(c, hit.range.first)}"
                if (close < 0) {
                    problems += "$at: the arguments do not close"
                    continue
                }
                val value = arguments(m, hit.range.last, close).map { it.of(c) }
                    .firstNotNullOfOrNull { Regex("""^ownGroup\s*=\s*(.+)$""", RegexOption.DOT_MATCHES_ALL).find(it)?.groupValues?.get(1) }
                when {
                    value == null -> problems += "$at makes the session store with no ownGroup ="
                    sharedGroup.containsMatchIn(value) -> problems += "$at hands the session store the shared group ($value)"
                }
            }
        }
        return problems
    }

    @Test
    fun theConstructionScannerFindsAPlantedStoreWithoutItsGroup() {
        val planted = mapOf(
            "a.kt" to "val secure = KeychainStateFile(layout.keychainService, IosAppLayout.SECURE_ACCOUNT)\n",
            "b.kt" to "val secure = KeychainStateFile(layout.keychainService, IosAppLayout.SECURE_ACCOUNT, ownGroup = layout.ownKeychainGroup)\n",
            "c.kt" to "val secure = KeychainStateFile(service, account, ownGroup = IosHostChoices.APP_GROUP)\n",
            "d.kt" to "internal class KeychainStateFile(\n    private val service: String,\n) : DeviceStateFile\n",
            "e.kt" to "// KeychainStateFile(service, account)\nval secure: KeychainStateFile = made\n",
        )
        val found = constructions(planted)
        assertEquals(2, found.size, found.joinToString("\n"))
        assertTrue(found[0].startsWith("a.kt:1 ") && found[0].endsWith("with no ownGroup ="), found[0])
        assertTrue(found[1].startsWith("c.kt:1 ") && "shared group" in found[1], found[1])
    }

    @Test
    fun everySessionStoreTheAppMakesIsHandedTheAppsOwnGroup() {
        assertEquals(emptyList(), constructions(shipped()), "the session store made without the app's own group")
    }

    // ------------------------------------------------------------------ 4. the seam only forwards

    private val builds = Regex("""\bkSecAttrAccessGroup\b|\bkSecClass\b|\bdictionary\s*\(|\bCFDictionary(AddValue|SetValue|RemoveValue|ReplaceValue|CreateMutable|CreateMutableCopy|Create)\b|\bNSMutableDictionary\b""")

    private fun seamProblems(rel: String, text: String): List<String> {
        val c = code(text)
        val m = masked(c)
        return builds.findAll(m).map { "$rel:${lineOf(c, it.range.first)}: the seam builds or changes a dictionary (${it.value.trim()})" }.toList()
    }

    @Test
    fun theSeamScannerFindsAPlantedRewrite() {
        val forwards = "override fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int = SecItemAdd(attributes, result)\n"
        val rewrites = "override fun itemAdd(attributes: CFDictionaryRef?, result: CPointer<CFTypeRefVar>?): Int {\n" +
            "    CFDictionaryRemoveValue(attributes, kSecAttrAccessGroup)\n    return SecItemAdd(attributes, result)\n}\n"
        assertEquals(emptyList(), seamProblems("s.kt", forwards))
        assertEquals(2, seamProblems("s.kt", rewrites).size)
        assertEquals(emptyList(), seamProblems("s.kt", "// kSecAttrAccessGroup is never touched here\n$forwards"))
    }

    @Test
    fun theSeamTheStoreCallsThroughOnlyForwards() {
        val files = shipped()
        val seams = known.filterValues { it == Role.SEAM }.keys
        for (rel in seams) {
            val text = files[rel] ?: fail("$rel is not in the shipped code: the session store calls the Keychain through it")
            assertEquals(emptyList(), seamProblems(rel, text))
        }
    }

    // ------------------------------------------------------------------ 5. the old path's ungrouped stores stay the old path's

    private fun oldStores(files: Map<String, String>): List<String> {
        val problems = ArrayList<String>()
        for ((rel, text) in files) {
            if (!rel.endsWith(".kt") || rel in oldMakers) continue
            val c = code(text)
            val m = masked(c)
            for (hit in Regex("""\b(KeychainSecrets|IosQuickUnlockKeys)\s*\(""").findAll(m)) {
                if (declaredAt(m, hit.range.first)) continue
                problems += "$rel:${lineOf(c, hit.range.first)} makes the old path's ${hit.groupValues[1]}"
            }
        }
        return problems
    }

    @Test
    fun theOldStoreScannerFindsAPlantedUse() {
        val planted = mapOf(
            "${ios}NewThing.kt" to "val tokens = KeychainSecrets(service, null)\n",
            "${ios}IosOldStores.kt" to "val tokens = KeychainSecrets(service, null)\n",
            "${ios}Other.kt" to "// KeychainSecrets(service, null)\nval keys: IosQuickUnlockKeys? = null\n",
        )
        assertEquals(listOf("${ios}NewThing.kt:1 makes the old path's KeychainSecrets"), oldStores(planted))
    }

    @Test
    fun theNewPathNeverMakesTheOldUngroupedStores() {
        assertEquals(emptyList(), oldStores(shipped()))
    }
}
