package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.iphone.IphoneProjectYml.Mapping
import io.silencelen.andvari.core.iphone.IphoneProjectYml.NotUnderstood
import io.silencelen.andvari.core.iphone.IphoneProjectYml.Scalar
import io.silencelen.andvari.core.iphone.IphoneProjectYml.Sequence
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app is built and checked for the iPhone only. Its lock on leaving, its idle lock, its pasteboard expiry
 * and its screenshot handling were never checked on an Apple-silicon Mac or on Vision Pro, where an iPhone app runs
 * unchanged unless the build opts out, and Xcode's default for both opt-outs is YES (the app is offered there).
 *
 * So, in the project file XcodeGen builds the Xcode project from (`app-ios/project.yml`):
 * 1. every target that ships (the app and both extensions; every target that is not a test bundle) resolves
 *    `SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD` and `SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD` to NO in every configuration,
 *    and no conditional variant of either says otherwise;
 * 2. `TARGETED_DEVICE_FAMILY`, wherever it is set, names only the iPhone (1) or the iPad (2).
 *
 * A setting resolves as XcodeGen and Xcode resolve it: the target's settings for that configuration, then the target's
 * base, then the project's settings for that configuration, then the project's base; unset is Xcode's default (YES).
 * A configuration's entry applies to every configuration whose name holds the entry's name, in any case, as XcodeGen
 * matches them. Settings this check cannot see (setting groups, xcconfig files, templates, includes) fail it until
 * the check reads them too.
 *
 * Swift and the Xcode project cannot be built here, so this reads the project file as text, like the other checks of
 * it in this folder. The App Store Connect switches for Mac and Vision Pro availability are a release-day step, not
 * something a test can see.
 */
class IphoneNoMacVisionTest {
    private val optOuts = listOf("SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD", "SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD")
    private val family = "TARGETED_DEVICE_FAMILY"
    private val shippingNames = listOf("Andvari", "AndvariSafari", "AndvariAutoFill")

    /** The plain scalars YAML reads as false, which XcodeGen writes as NO. */
    private val yamlFalse = setOf("NO", "No", "no", "false", "False", "FALSE", "off", "Off", "OFF")

    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml above ${File("").absolutePath}")
    }

    private val projectText: String by lazy { File(root, "app-ios/project.yml").readText() }

    // ------------------------------------------------------------------ the check

    /** One settings block: its base, and its per-configuration entries by the name they are written under. */
    private class Settings(val base: Mapping, val configs: Map<String, Mapping>)

    private fun mapping(node: IphoneProjectYml.Node?, where: String, problems: MutableList<String>): Mapping? = when (node) {
        null -> null
        is Mapping -> node
        is Scalar -> if (node.text.isEmpty() && !node.quoted) null else null.also { problems += "$where is not a mapping" }
        else -> null.also { problems += "$where is not a mapping" }
    }

    private fun settings(node: IphoneProjectYml.Node?, where: String, problems: MutableList<String>): Settings {
        val empty = Mapping(LinkedHashMap())
        val m = mapping(node, where, problems) ?: return Settings(empty, emptyMap())
        if ("groups" in m.entries) problems += "$where uses setting groups, which this check does not read"
        val structured = "base" in m.entries || "configs" in m.entries || "groups" in m.entries
        if (!structured) return Settings(m, emptyMap())
        val base = mapping(m["base"], "$where.base", problems) ?: empty
        val configs = LinkedHashMap<String, Mapping>()
        mapping(m["configs"], "$where.configs", problems)?.entries?.forEach { (name, value) ->
            mapping(value, "$where.configs.$name", problems)?.let { configs[name] = it }
        }
        return Settings(base, configs)
    }

    private fun isNo(node: IphoneProjectYml.Node?): Boolean =
        node is Scalar && (if (node.quoted) node.text == "NO" else node.text in yamlFalse)

    private fun show(node: IphoneProjectYml.Node?): String = when (node) {
        null -> "unset (Xcode's default, YES)"
        is Scalar -> if (node.quoted) "\"${node.text}\"" else node.text
        else -> "not a scalar"
    }

    /** The configuration entries of [s] that apply to [config], as XcodeGen matches them. */
    private fun entriesFor(s: Settings, config: String): List<Pair<String, Mapping>> =
        s.configs.filter { (name, _) -> config.lowercase().contains(name.lowercase()) }.toList()

    /** Every problem the project file [text] has against both rules; empty when it keeps them. */
    fun problems(text: String): List<String> {
        val problems = ArrayList<String>()
        val doc = try {
            IphoneProjectYml.parse(text)
        } catch (e: NotUnderstood) {
            return listOf("project.yml is not understood: ${e.message}")
        }
        for (unseen in listOf("include", "targetTemplates", "settingGroups", "configFiles")) {
            if (unseen in doc.entries) problems += "project.yml uses $unseen, which this check does not read"
        }
        val project = settings(doc["settings"], "settings", problems)
        val configNames = (mapping(doc["configs"], "configs", problems)?.entries?.keys?.toList()).orEmpty().ifEmpty { listOf("Debug", "Release") }
        val targets = mapping(doc["targets"], "targets", problems) ?: return problems + "project.yml has no targets"

        val allSettings = ArrayList<Pair<String, Settings>>()
        allSettings += "settings" to project
        val shipping = ArrayList<Pair<String, Settings>>()
        for ((name, node) in targets.entries) {
            val target = mapping(node, "targets.$name", problems) ?: continue
            for (unseen in listOf("templates", "configFiles")) {
                if (unseen in target.entries) problems += "targets.$name uses $unseen, which this check does not read"
            }
            val type = (target["type"] as? Scalar)?.text
            if (type == null) problems += "targets.$name has no type"
            val s = settings(target["settings"], "targets.$name.settings", problems)
            allSettings += "targets.$name.settings" to s
            if (type != null && !type.startsWith("bundle.")) shipping += name to s
        }
        for (name in shippingNames) {
            if (shipping.none { it.first == name }) problems += "project.yml has no shipping target $name"
        }

        // Rule 1: both opt-outs resolve to NO for every shipping target, in every configuration.
        for ((name, s) in shipping) {
            for (config in configNames) {
                for (key in optOuts) {
                    val layers = listOf(
                        entriesFor(s, config).map { "targets.$name.settings.configs.${it.first}" to it.second },
                        listOf("targets.$name.settings.base" to s.base),
                        entriesFor(project, config).map { "settings.configs.${it.first}" to it.second },
                        listOf("settings.base" to project.base),
                    )
                    var value: IphoneProjectYml.Node? = null
                    for (layer in layers) {
                        val set = layer.filter { key in it.second.entries }
                        if (set.isEmpty()) continue
                        val values = set.map { show(it.second[key]) }.distinct()
                        if (values.size > 1) problems += "$name ($config): $key is set differently by ${set.joinToString { it.first }}"
                        value = set.first().second[key]
                        break
                    }
                    if (!isNo(value)) problems += "$name ($config): $key is ${show(value)}, not NO"
                }
            }
        }

        // Rule 1, conditional variants (KEY[sdk=...], KEY[arch=...]): none may say anything but NO, wherever it is set.
        for ((where, s) in allSettings) {
            val blocks = listOf("$where.base" to s.base) + s.configs.map { "$where.configs.${it.key}" to it.value }
            for ((at, block) in blocks) {
                for ((key, value) in block.entries) {
                    val baseName = key.substringBefore('[').trim()
                    if (baseName in optOuts && key.contains('[') && !isNo(value)) problems += "$at: $key is ${show(value)}, not NO"
                    // Rule 2: the device family names the iPhone or the iPad only.
                    if (baseName == family) {
                        val parts = (value as? Scalar)?.text?.split(',')?.map { it.trim() }
                        if (parts == null || parts.isEmpty() || parts.any { it != "1" && it != "2" }) {
                            problems += "$at: $key is ${show(value)}: only 1 (iPhone) and 2 (iPad) may be named"
                        }
                    }
                }
            }
        }
        return problems
    }

    // ------------------------------------------------------------------ the project file as it is

    @Test
    fun everyShippingTargetOptsOutOfMacAndVisionProInEveryConfiguration() {
        val found = problems(projectText)
        assertEquals(emptyList(), found, "app-ios/project.yml:\n" + found.joinToString("\n"))
    }

    // ------------------------------------------------------------------ planted copies

    /** The project file as it is, with both opt-outs taken out wherever they are set. */
    private val stripped: String by lazy {
        projectText.lines().filterNot { line -> optOuts.any { line.trim().startsWith(it) } }.joinToString("\n")
    }

    @Test
    fun aCopyOfTheProjectFileWithoutTheSettingsFails() {
        val found = problems(stripped)
        for (name in shippingNames) {
            for (config in listOf("Debug", "Release")) {
                for (key in optOuts) {
                    assertTrue(found.contains("$name ($config): $key is unset (Xcode's default, YES), not NO"), "missing: $name $config $key in\n" + found.joinToString("\n"))
                }
            }
        }
        assertTrue(found.none { it.startsWith("AndvariTests ") || it.startsWith("AndvariUITests ") }, "test bundles never ship")
    }

    @Test
    fun aCopyOfTheProjectFileWithBothSettingsInTheProjectsBasePasses() {
        val lines = stripped.lines().toMutableList()
        val settingsAt = lines.indexOf("settings:")
        assertTrue(settingsAt >= 0 && lines[settingsAt + 1] == "  base:", "the project file has settings with a base")
        lines.add(settingsAt + 2, "    SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: NO")
        lines.add(settingsAt + 2, "    SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: NO")
        assertEquals(emptyList(), problems(lines.joinToString("\n")))
    }

    /** A small project in the same shape, with [app], [safari] and [autofill] put into each target's base settings. */
    private fun small(
        app: String = both,
        safari: String = both,
        autofill: String = both,
        project: String = "",
        family: String = "\"1\"",
        safariConfigs: String = "",
    ): String = """
        name: Andvari
        options:
          deploymentTarget:
            iOS: "17.0"
        settings:
          base:
            SWIFT_VERSION: "5.0" # a comment
            EXCLUDED_ARCHS[sdk=iphonesimulator*]: none
        PROJECT
        schemes:
          AndvariTests:
            test:
              commandLineArguments:
                "-AndvariNewEngine": true
              targets:
                - AndvariTests
        targets:
          Andvari:
            type: application
            platform: iOS
            sources:
              - path: Andvari
                excludes: ["Andvari.entitlements", "Andvari-Debug.entitlements"]
            info:
              properties:
                UILaunchScreen: {}
                NSCameraUsageDescription: andvari scans a member's code # not part of the text
            settings:
              base:
                TARGETED_DEVICE_FAMILY: KINDS
        APP
              configs:
                Debug:
                  CODE_SIGN_ENTITLEMENTS: Andvari/Andvari-Debug.entitlements
                Release:
                  CODE_SIGN_ENTITLEMENTS: Andvari/Andvari.entitlements
          AndvariSafari:
            type: app-extension
            platform: iOS
            postBuildScripts:
              - name: No test host in a Release build
                script: |
                  if [ "CONF" = "Release" ]; then
                    SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: YES
                    echo "x: y # not a comment"
                  fi
            settings:
              base:
                TARGETED_DEVICE_FAMILY: "1"
        SAFARI
        SAFARICONFIGS
          AndvariAutoFill:
            type: app-extension
            platform: iOS
            settings:
              base:
                TARGETED_DEVICE_FAMILY: "1"
        AUTOFILL
          AndvariTests:
            type: bundle.unit-test
            platform: iOS
            settings:
              base:
                TARGETED_DEVICE_FAMILY: "1"
    """.trimIndent()
        .replace("KINDS", family)
        .replace("PROJECT\n", project)
        .replace("APP\n", app.replace("~", "        "))
        .replace("SAFARICONFIGS\n", safariConfigs)
        .replace("SAFARI\n", safari.replace("~", "        "))
        .replace("AUTOFILL\n", autofill.replace("~", "        "))

    private val both = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: NO\n~SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: NO\n"
    private val macOnly = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: NO\n"

    @Test
    fun theSmallProjectWithBothSettingsOnEveryShippingTargetPasses() {
        assertEquals(emptyList(), problems(small()))
        val quoted = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: \"NO\"\n~SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: false\n"
        assertEquals(emptyList(), problems(small(app = quoted)), "a quoted NO and YAML's false are both NO")
        assertEquals(emptyList(), problems(small(family = "\"1,2\"")), "iPhone and iPad")
    }

    @Test
    fun onlyTheAppOptedOutLeavesBothExtensionsRed() {
        val found = problems(small(safari = "", autofill = ""))
        assertEquals(8, found.size, found.joinToString("\n"))
        assertTrue(found.all { it.startsWith("AndvariSafari (") || it.startsWith("AndvariAutoFill (") }, found.joinToString("\n"))
    }

    @Test
    fun aMissingVisionProSettingIsRed() {
        assertEquals(
            listOf(
                "AndvariAutoFill (Debug): SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD is unset (Xcode's default, YES), not NO",
                "AndvariAutoFill (Release): SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD is unset (Xcode's default, YES), not NO",
            ),
            problems(small(autofill = macOnly)),
        )
    }

    @Test
    fun aYesOrAQuotedLowercaseNoIsRed() {
        val yes = problems(small(app = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: YES\n~SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: NO\n"))
        assertEquals(2, yes.size, yes.joinToString("\n"))
        assertTrue(yes.all { it.endsWith("SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD is YES, not NO") })
        val text = problems(small(safari = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: \"no\"\n~SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: NO\n"))
        assertEquals(2, text.size, text.joinToString("\n"))
    }

    @Test
    fun aConfigurationThatTurnsItBackOnIsRed() {
        val configs = "      configs:\n        release:\n          SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: YES\n"
        assertEquals(
            listOf("AndvariSafari (Release): SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD is YES, not NO"),
            problems(small(safariConfigs = configs)),
            "a configuration's entry matches its configuration in any case",
        )
    }

    @Test
    fun aConditionalVariantThatSaysYesIsRed() {
        val conditional = both + "~SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD[sdk=xros*]: YES\n"
        assertEquals(
            listOf("targets.Andvari.settings.base: SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD[sdk=xros*] is YES, not NO"),
            problems(small(app = conditional)),
        )
    }

    @Test
    fun theProjectLevelSettingCountsUntilATargetSaysOtherwise() {
        val project = "    SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: NO\n    SUPPORTS_XR_DESIGNED_FOR_IPHONE_IPAD: NO\n"
        assertEquals(emptyList(), problems(small(app = "", safari = "", autofill = "", project = project)))
        val overridden = problems(small(app = "", safari = "~SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD: YES\n", autofill = "", project = project))
        assertEquals(
            listOf(
                "AndvariSafari (Debug): SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD is YES, not NO",
                "AndvariSafari (Release): SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD is YES, not NO",
            ),
            overridden,
        )
    }

    @Test
    fun aDeviceFamilyBeyondTheIphoneAndTheIpadIsRed() {
        for (bad in listOf("\"1,6\"", "\"7\"", "\"1,2,7\"", "\"\"", "3")) {
            val found = problems(small(family = bad))
            assertEquals(1, found.size, "$bad: " + found.joinToString("\n"))
            assertTrue(found.single().startsWith("targets.Andvari.settings.base: TARGETED_DEVICE_FAMILY is "), found.single())
        }
    }

    @Test
    fun aMissingExtensionTargetIsRed() {
        val renamed = small().replace("  AndvariAutoFill:", "  AndvariFill:")
        assertTrue(problems(renamed).contains("project.yml has no shipping target AndvariAutoFill"))
    }

    @Test
    fun whatTheCheckCannotSeeFailsIt() {
        val groups = small(project = "  groups: [shared]\n")
        assertTrue(problems(groups).any { "setting groups" in it }, problems(groups).joinToString("\n"))
        val files = small().replace("\ntargets:\n", "\nconfigFiles:\n  Debug: debug.xcconfig\ntargets:\n")
        assertTrue(problems(files).contains("project.yml uses configFiles, which this check does not read"))
        val anchor = small().replace("    type: application", "    type: &kind application")
        assertTrue(problems(anchor).single().startsWith("project.yml is not understood:"), problems(anchor).joinToString("\n"))
        val tab = small().replace("    type: application", "\ttype: application")
        assertTrue(problems(tab).single().startsWith("project.yml is not understood:"))
    }

    @Test
    fun theReaderKeepsBlocksCommentsAndQuotesApart() {
        val doc = IphoneProjectYml.parse(small())
        val safari = doc["targets"].let { it as Mapping }["AndvariSafari"] as Mapping
        val script = ((safari["postBuildScripts"] as Sequence).items.single() as Mapping)["script"] as Scalar
        assertTrue(script.text.contains("echo \"x: y # not a comment\""), script.text)
        val settings = (safari["settings"] as Mapping)["base"] as Mapping
        assertTrue("SUPPORTS_MAC_DESIGNED_FOR_IPHONE_IPAD" in settings.entries, "the script's text is never read as a setting")
        val app = (doc["targets"] as Mapping)["Andvari"] as Mapping
        val props = ((app["info"] as Mapping)["properties"] as Mapping)
        assertEquals("andvari scans a member's code", (props["NSCameraUsageDescription"] as Scalar).text)
        assertEquals(0, (props["UILaunchScreen"] as Mapping).entries.size)
        val excludes = (((app["sources"] as Sequence).items.single() as Mapping)["excludes"] as Sequence).items.map { (it as Scalar).text }
        assertEquals(listOf("Andvari.entitlements", "Andvari-Debug.entitlements"), excludes)
        val base = (doc["settings"] as Mapping)["base"] as Mapping
        assertEquals("5.0", (base["SWIFT_VERSION"] as Scalar).text)
        assertTrue("EXCLUDED_ARCHS[sdk=iphonesimulator*]" in base.entries)
        val args = (((doc["schemes"] as Mapping)["AndvariTests"] as Mapping)["test"] as Mapping)["commandLineArguments"] as Mapping
        assertEquals("true", (args["-AndvariNewEngine"] as Scalar).text)
    }

    @Test
    fun theReaderTakesTheRealProjectFile() {
        val doc = IphoneProjectYml.parse(projectText)
        val targets = doc["targets"] as Mapping
        for (name in shippingNames) assertTrue(name in targets.entries, "the project file has the target $name")
    }
}
