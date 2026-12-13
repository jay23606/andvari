package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.ios.KeychainOwnGroupRule.Refusal
import io.silencelen.andvari.core.iphone.IphoneProjectYml
import io.silencelen.andvari.core.iphone.IphoneProjectYml.Mapping
import io.silencelen.andvari.core.iphone.IphoneProjectYml.Scalar
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * How the iPhone app learns its own Keychain access group for the session-grade store ([KeychainOwnGroup], run only on
 * an iPhone), checked here from the rule, the project file, the entitlements files and the probe's source:
 *
 * 1. The probe's add asks for the added item's attributes itself (`kSecReturnAttributes` on the add) and nothing reads
 *    the group anywhere else: no read at all.
 * 2. The probe's item: the fixed service `IosHostChoices.KEYCHAIN_SERVICE + ".group-probe"`, a random account, no
 *    value, the store's class `AfterFirstUnlockThisDeviceOnly`, deleted by its service and account; only add and delete.
 * 3. The rule refuses no group, an empty one, the shared App Group and every group an extension holds, as the
 *    extensions' entitlements files (both configurations) and the project file name them.
 * 4. The app's entitlements (both configurations): the system's default group is the app's own. With
 *    `keychain-access-groups`, its first entry must be `$(AppIdentifierPrefix)<the app's id>`; without it (today) the
 *    default is the app's application-identifier, `<team prefix>.<the app's id>`, which signing supplies, so no file may
 *    set it to anything else.
 *
 * The iPhone tests of the probe itself (KeychainOwnGroupProbeTest) run only on the Mac.
 */
class IphoneKeychainGroupProbeTest {
    private val pkg: String = IphoneKeychainGroupProbeTest::class.java.packageName.replace('.', '/')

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

    private val project: Mapping by lazy { IphoneProjectYml.parse(File(root, "app-ios/project.yml").readText()) }

    private fun target(name: String): Mapping = (project["targets"] as Mapping)[name] as? Mapping ?: fail("project.yml has no target $name")

    private fun appId(name: String): String =
        (((target(name)["settings"] as Mapping)["base"] as Mapping)["PRODUCT_BUNDLE_IDENTIFIER"] as? Scalar)?.text ?: fail("$name has no app id")

    /** The entitlements file of each configuration of [name], as the project file names it. */
    private fun entitlementsFiles(name: String): Map<String, File> {
        val configs = (target(name)["settings"] as Mapping)["configs"] as? Mapping ?: fail("$name has no configurations")
        val out = configs.entries.mapValues { (config, node) ->
            val path = ((node as Mapping)["CODE_SIGN_ENTITLEMENTS"] as? Scalar)?.text ?: fail("$name ($config) names no entitlements")
            File(root, "app-ios/$path").also { assertTrue(it.isFile, "$it") }
        }
        assertEquals(setOf("Debug", "Release"), out.keys, "$name: both configurations")
        return out
    }

    // ------------------------------------------------------------------ a plist reader (test machinery, no rule)

    /** The top dictionary of a property list: strings, booleans and arrays of strings; anything else is refused. */
    private fun plist(text: String): Map<String, Any> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isValidating = false
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val doc = factory.newDocumentBuilder().parse(text.byteInputStream())
        fun elements(e: Element): List<Element> = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }
        val dict = elements(doc.documentElement).singleOrNull { it.tagName == "dict" } ?: fail("no top dict")
        val items = elements(dict)
        val out = LinkedHashMap<String, Any>()
        var i = 0
        while (i < items.size) {
            val key = items[i]
            if (key.tagName != "key" || i + 1 >= items.size) fail("a plist dict out of order at ${key.tagName}")
            val value = items[i + 1]
            out[key.textContent.trim()] = when (value.tagName) {
                "string" -> value.textContent.trim()
                "true" -> true
                "false" -> false
                "array" -> elements(value).map { if (it.tagName == "string") it.textContent.trim() else fail("a non-string in ${key.textContent}") }
                else -> fail("a plist value this reader does not take: ${value.tagName}")
            }
            i += 2
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun strings(p: Map<String, Any>, key: String): List<String>? = p[key] as? List<String>

    private val keychainGroups = "keychain-access-groups"
    private val appGroups = "com.apple.security.application-groups"
    private val appIdentifierKeys = listOf("application-identifier", "com.apple.application-identifier")

    /** A group as written in an entitlements file, with the team prefix's variable read as a stand-in prefix. */
    private fun resolved(group: String): String =
        group.replace("\$(AppIdentifierPrefix)", "TEAMPREFIX.").replace("\$(TeamIdentifierPrefix)", "TEAMPREFIX.")

    // ------------------------------------------------------------------ 3. the rule

    @Test
    fun theRuleTakesTheAppsOwnGroupAndRefusesNothingEmptyAndTheSharedGroup() {
        assertNull(KeychainOwnGroupRule.refusal("TEAMPREFIX.com.andvaripass.app"), "the app's own group")
        assertEquals(Refusal.NO_GROUP, KeychainOwnGroupRule.refusal(null))
        assertEquals(Refusal.EMPTY, KeychainOwnGroupRule.refusal(""))
        assertEquals(Refusal.EMPTY, KeychainOwnGroupRule.refusal("  "))
        assertEquals(Refusal.SHARED_GROUP, KeychainOwnGroupRule.refusal(IosHostChoices.APP_GROUP))
        assertEquals(Refusal.SHARED_GROUP, KeychainOwnGroupRule.refusal("group.any.other"), "any App Group")
        assertEquals(Refusal.EXTENSION_GROUP, KeychainOwnGroupRule.refusal("TEAMPREFIX.com.andvaripass.app.autofill"))
        assertEquals(Refusal.EXTENSION_GROUP, KeychainOwnGroupRule.refusal("TEAMPREFIX.com.andvaripass.app.safari"))
    }

    @Test
    fun theRuleRefusesEveryGroupAnExtensionHoldsInEitherConfiguration() {
        val held = LinkedHashSet<String>()
        for (ext in listOf("AndvariSafari", "AndvariAutoFill")) {
            for ((config, file) in entitlementsFiles(ext)) {
                val p = plist(file.readText())
                val groups = strings(p, appGroups) ?: fail("$ext ($config) holds no App Group")
                held += groups
                // Keychain groups an extension may name explicitly are refused too, whatever they are.
                for (g in strings(p, keychainGroups).orEmpty()) {
                    assertTrue(KeychainOwnGroupRule.refusal(resolved(g)) != null, "$ext ($config): its keychain group $g is not refused")
                }
            }
            val id = appId(ext)
            assertTrue(id in KeychainOwnGroupRule.EXTENSION_APP_IDS, "the rule does not know the extension id $id")
            assertEquals(Refusal.EXTENSION_GROUP, KeychainOwnGroupRule.refusal("TEAMPREFIX.$id"), "$ext's own group")
        }
        assertEquals(held, KeychainOwnGroupRule.EXTENSION_APP_GROUPS, "the rule's App Groups are the ones the extensions' entitlements name")
        for (g in held) assertTrue(KeychainOwnGroupRule.refusal(g) != null, "$g is not refused")
        assertEquals(setOf(appId("AndvariSafari"), appId("AndvariAutoFill")), KeychainOwnGroupRule.EXTENSION_APP_IDS)
    }

    // ------------------------------------------------------------------ 4. the app's default group

    enum class DefaultFrom { KEYCHAIN_ACCESS_GROUPS, APPLICATION_IDENTIFIER }

    class DefaultGroup(val from: DefaultFrom, val problems: List<String>)

    /** Where the system's default group of an app with id [appId] and entitlements [p] comes from, and what is wrong. */
    private fun defaultGroup(where: String, p: Map<String, Any>, appId: String): DefaultGroup {
        val problems = ArrayList<String>()
        val own = "\$(AppIdentifierPrefix)$appId"
        if (KeychainOwnGroupRule.refusal(resolved(own)) != null) problems += "$where: the app's own group $own is refused by the rule"
        for (key in appIdentifierKeys) {
            val v = p[key] ?: continue
            if (v != own) problems += "$where: $key is set to $v, not $own"
        }
        if (keychainGroups !in p) return DefaultGroup(DefaultFrom.APPLICATION_IDENTIFIER, problems)
        val groups = strings(p, keychainGroups)
        val first = groups?.firstOrNull()
        when {
            first == null -> problems += "$where: $keychainGroups is empty or not a list"
            first != own -> problems += "$where: the first $keychainGroups entry, the default group, is $first, not $own"
        }
        return DefaultGroup(DefaultFrom.KEYCHAIN_ACCESS_GROUPS, problems)
    }

    @Test
    fun theAppsDefaultKeychainGroupIsItsOwnInBothConfigurations() {
        val appId = appId("Andvari")
        assertEquals("com.andvaripass.app", appId)
        for ((config, file) in entitlementsFiles("Andvari")) {
            val found = defaultGroup("Andvari ($config)", plist(file.readText()), appId)
            assertEquals(emptyList(), found.problems)
            // Today: no keychain-access-groups, so the default is the application-identifier signing supplies.
            assertEquals(DefaultFrom.APPLICATION_IDENTIFIER, found.from, "Andvari ($config)")
        }
    }

    private fun planted(extra: String): Map<String, Any> = plist(
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>com.apple.security.application-groups</key>
            <array><string>group.com.andvaripass.app</string></array>
            $extra
        </dict>
        </plist>
        """.trimIndent(),
    )

    @Test
    fun theDefaultGroupCheckRefusesASharedOrForeignFirstEntry() {
        val app = "com.andvaripass.app"
        fun kag(vararg g: String) = "<key>keychain-access-groups</key><array>" + g.joinToString("") { "<string>$it</string>" } + "</array>"
        val none = defaultGroup("p", planted(""), app)
        assertEquals(DefaultFrom.APPLICATION_IDENTIFIER, none.from)
        assertEquals(emptyList(), none.problems)

        val ownFirst = defaultGroup("p", planted(kag("\$(AppIdentifierPrefix)com.andvaripass.app", "group.com.andvaripass.app")), app)
        assertEquals(DefaultFrom.KEYCHAIN_ACCESS_GROUPS, ownFirst.from)
        assertEquals(emptyList(), ownFirst.problems)

        for (first in listOf("group.com.andvaripass.app", "\$(AppIdentifierPrefix)com.andvaripass.app.autofill")) {
            val bad = defaultGroup("p", planted(kag(first, "\$(AppIdentifierPrefix)com.andvaripass.app")), app)
            assertEquals(1, bad.problems.size, bad.problems.joinToString("\n"))
            assertTrue(bad.problems.single().contains("the default group, is $first"), bad.problems.single())
        }
        assertEquals(1, defaultGroup("p", planted("<key>keychain-access-groups</key><array></array>"), app).problems.size)
        val renamed = defaultGroup("p", planted("<key>application-identifier</key><string>TEAM.com.andvaripass.app.safari</string>"), app)
        assertEquals(1, renamed.problems.size, renamed.problems.joinToString("\n"))
    }

    // ------------------------------------------------------------------ 1, 2. the probe's source

    private val probePath = "core/src/iosMain/kotlin/$pkg/KeychainOwnGroup.kt"

    /** [text] with its comments blanked (line breaks kept); the probe's file holds no string with a comment mark. */
    private fun uncommented(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)) { m -> m.value.map { if (it == '\n') '\n' else ' ' }.joinToString("") }
            .replace(Regex("""//[^\n]*"""), "")

    /** The text between the brackets of the first `<name> = owned.dictionary(` or `<call>(owned.dictionary(` after [marker]. */
    private fun dictionaryAfter(code: String, marker: Regex): String? {
        val at = marker.find(code) ?: return null
        val open = code.indexOf("dictionary(", at.range.first).takeIf { it >= 0 }?.let { it + "dictionary".length } ?: return null
        var depth = 0
        for (k in open until code.length) {
            when (code[k]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return code.substring(open + 1, k)
                }
            }
        }
        return null
    }

    private fun probeProblems(text: String): List<String> {
        val code = uncommented(text)
        val problems = ArrayList<String>()
        val calls = Regex("""\b(itemCopyMatching|itemUpdate|itemAdd|itemDelete|SecItem\w+)\s*\(""").findAll(code).map { it.groupValues[1] }.toList()
        if (calls.sorted() != listOf("itemAdd", "itemDelete")) problems += "the probe makes $calls, not one add and one delete"
        if (!Regex("""const\s+val\s+PROBE_SERVICE\s*:\s*String\s*=\s*IosHostChoices\.KEYCHAIN_SERVICE\s*\+\s*"\.group-probe"""").containsMatchIn(code)) {
            problems += "the probe's service is not IosHostChoices.KEYCHAIN_SERVICE + \".group-probe\""
        }
        if (!Regex("""account\s*:\s*String\s*=\s*NSUUID\(\)\.UUIDString""").containsMatchIn(code)) problems += "the probe's account is not a new random one"
        val add = dictionaryAfter(code, Regex("""\bval\s+add\s*="""))
        if (add == null) {
            problems += "the probe's add is not a dictionary built in the file"
        } else {
            val want = listOf(
                "kSecClass to kSecClassGenericPassword",
                "kSecAttrService to owned.retain(PROBE_SERVICE)",
                "kSecAttrAccount to owned.retain(account)",
                "kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly",
                "kSecReturnAttributes to kCFBooleanTrue",
            )
            for (w in want) if (!add.contains(w)) problems += "the probe's add lacks $w"
            for (never in listOf("kSecAttrAccessGroup", "kSecValueData", "kSecReturnData", "kSecAttrSynchronizable")) {
                if (add.contains(never)) problems += "the probe's add names $never"
            }
            if (!Regex("""itemAdd\s*\(\s*add\s*,\s*out\.ptr\s*\)""").containsMatchIn(code)) problems += "the add does not hand back its answer"
        }
        val delete = dictionaryAfter(code, Regex("""\bitemDelete\s*\("""))
        if (delete == null || !delete.contains("kSecAttrService to owned.retain(PROBE_SERVICE)") || !delete.contains("kSecAttrAccount to owned.retain(account)")) {
            problems += "the probe's delete does not name its service and account"
        }
        return problems
    }

    @Test
    fun theProbeAddsOneThrowawayItemAsksTheAddForItsGroupAndDeletesIt() {
        val text = File(root, probePath).readText()
        assertEquals(emptyList(), probeProblems(text))
    }

    @Test
    fun theProbeScannerRefusesAReadAValueAGroupAndAnAddWithoutItsAnswer() {
        val text = File(root, probePath).readText()
        val withRead = text.replace("val status = calls.itemAdd(add, out.ptr)", "val status = calls.itemAdd(add, out.ptr)\n calls.itemCopyMatching(add, out.ptr)")
        assertTrue(probeProblems(withRead).any { it.startsWith("the probe makes") }, "a read")
        val noAnswer = text.replace("                kSecReturnAttributes to kCFBooleanTrue,\n", "")
        assertEquals(listOf("the probe's add lacks kSecReturnAttributes to kCFBooleanTrue"), probeProblems(noAnswer))
        val withValue = text.replace("kSecReturnAttributes to kCFBooleanTrue,", "kSecReturnAttributes to kCFBooleanTrue, kSecValueData to owned.retain(secret),")
        assertEquals(listOf("the probe's add names kSecValueData"), probeProblems(withValue))
        val withGroup = text.replace("kSecReturnAttributes to kCFBooleanTrue,", "kSecReturnAttributes to kCFBooleanTrue, kSecAttrAccessGroup to owned.retain(x),")
        assertEquals(listOf("the probe's add names kSecAttrAccessGroup"), probeProblems(withGroup))
        val fixedAccount = text.replace("account: String = NSUUID().UUIDString", "account: String = \"probe\"")
        assertEquals(listOf("the probe's account is not a new random one"), probeProblems(fixedAccount))
        val comment = text.replace("val status = calls.itemAdd(add, out.ptr)", "val status = calls.itemAdd(add, out.ptr) // calls.itemUpdate(add, add)")
        assertEquals(emptyList(), probeProblems(comment), "a comment never counts")
    }
}
