package io.silencelen.andvari.app.passkey

import androidx.credentials.PublicKeyCredential
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The passkey provider is registered the way Android 14+ finds one, and it ships switched off: the manifest takes
 * `android:enabled` from `@bool/passkeys_enabled`, which is false below Android 14 whatever the build says and, from
 * Android 14 on, is the build's PASSKEYS_ENABLED switch, false in every build that is not given the testing property on
 * its command line. So the APK behaves as it did before the service.
 * Read off the debug manifest exactly as the build merged it, off the debug AND release builds' own resource values,
 * and off every manifest and values folder of every source set, so that no build type, overlay or configuration
 * folder can turn the service on in the APK people install while the debug build still says off.
 */
class PasskeyProviderManifestTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val serviceName = "io.silencelen.andvari.app.passkey.AndvariPasskeyService"
    private val switchNames = listOf("passkeys_enabled", "passkeys_switch")

    private fun moduleFile(relative: String): File =
        listOf(File(relative), File("app-android/$relative")).firstOrNull { it.exists() }
            ?: error("could not locate $relative from ${File(".").absolutePath}")

    private fun parse(file: File) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)

    private fun builtFile(property: String): File {
        val path = System.getProperty(property) ?: fail("the test task names no $property")
        return File(path).also { assertTrue(it.isFile, "the built file is missing: $path") }
    }

    private fun elements(parent: Element, tag: String): List<Element> {
        val nodes = parent.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The value of `<bool name=...>` in a values file, or null when the file does not declare it. */
    private fun boolIn(file: File, name: String): String? =
        elements(parse(file).documentElement, "bool").firstOrNull { it.getAttribute("name") == name }?.textContent?.trim()

    private fun theService(variant: String): Element {
        val doc = parse(builtFile("andvari.${variant}Manifest"))
        val matches = elements(doc.documentElement, "service").filter { it.getAttributeNS(androidNs, "name") == serviceName }
        assertEquals(1, matches.size, "the built $variant manifest registers the passkey provider once")
        return matches.single()
    }

    /** The release variant's resource values as `type.name=value` lines, written by the build for the tests. */
    private fun releaseValues(): Map<String, String> =
        builtFile("andvari.releaseResValues").readLines().filter { "=" in it }
            .associate { it.substringBefore("=") to it.substringAfter("=") }

    @Test
    fun theProviderIsRegisteredTheWayAndroidFindsOne() {
        val service = theService("debug")
        assertEquals("android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE", service.getAttributeNS(androidNs, "permission"),
            "only the system may bind the provider")
        assertEquals("true", service.getAttributeNS(androidNs, "exported"), "the system binds it from outside the app")
        val actions = elements(service, "action").map { it.getAttributeNS(androidNs, "name") }
        assertEquals(listOf("android.service.credentials.CredentialProviderService"), actions)
        val meta = elements(service, "meta-data").associate { it.getAttributeNS(androidNs, "name") to it.getAttributeNS(androidNs, "resource") }
        assertEquals(mapOf("android.credentials.provider" to "@xml/passkey_provider"), meta)
    }

    /**
     * The value of `-Pandvari.passkeysForTesting` on the command line of the build that ran these tests, as the test
     * task reports it: empty when the build was given none, which is every ordinary build.
     */
    private fun testingPropertyGiven(): String =
        System.getProperty("andvari.passkeysForTestingGiven") ?: fail("the test task names no andvari.passkeysForTestingGiven")

    /**
     * Off in the debug and the release build unless the build's own command line says `-Pandvari.passkeysForTesting=true`;
     * on in both when it does. An ordinary run of these tests gives no property and so pins the default, off.
     */
    @Test
    fun theSwitchIsOffUnlessTheBuildIsGivenTheTestingProperty() {
        val given = testingPropertyGiven()
        assertTrue(given in listOf("", "false", "true"), "the build takes only true or false for the property, not '$given'")
        val expected = (given == "true").toString()
        println("passkeys testing property given: '$given'; both switches expected: $expected")
        assertEquals(expected, boolIn(builtFile("andvari.debugResValues"), "passkeys_switch"), "the debug build's switch (property '$given')")
        assertEquals(expected, releaseValues()["bool.passkeys_switch"], "the release build's switch (property '$given')")
    }

    @Test
    fun theProviderTakesItsStateFromTheSwitchInTheManifest() {
        assertEquals("@bool/passkeys_enabled", theService("debug").getAttributeNS(androidNs, "enabled"),
            "the service takes its on or off from the one switch resource")
        val debugValues = builtFile("andvari.debugResValues")
        assertEquals(null, boolIn(debugValues, "passkeys_enabled"), "the debug build sets no value of its own for the service")
        val release = releaseValues()
        assertEquals(null, release["bool.passkeys_enabled"], "the release build sets no value of its own for the service")
        assertEquals("false", boolIn(moduleFile("src/main/res/values/passkeys.xml"), "passkeys_enabled"),
            "below Android 14 there is no provider to be: always off")
        assertEquals("@bool/passkeys_switch", boolIn(moduleFile("src/main/res/values-v34/passkeys.xml"), "passkeys_enabled"),
            "from Android 14 on the build's switch decides")
    }

    /**
     * Every values folder of every source set (main, debug, release and any other), every file in it whatever it is
     * called: only the two files above may name either switch resource, so no overlay or configuration folder can
     * give the service another value.
     */
    @Test
    fun noOtherResourceFileNamesTheSwitch() {
        val sourceSets = moduleFile("src").listFiles().orEmpty().filter { it.isDirectory }
        val naming = sourceSets.flatMap { set ->
            File(set, "res").listFiles().orEmpty()
                .filter { it.isDirectory && it.name.startsWith("values") }
                .flatMap { dir -> dir.listFiles().orEmpty().filter { it.isFile } }
                .filter { file -> file.readText().let { text -> switchNames.any { it in text } } }
                .map { "${set.name}/res/${it.parentFile.name}/${it.name}" }
        }.sorted()
        assertEquals(listOf("main/res/values-v34/passkeys.xml", "main/res/values/passkeys.xml"), naming,
            "no other resource file may turn the provider on")
    }

    /**
     * Every source set's manifest (main, debug, release and any other): only main declares the service, with its
     * on or off from the switch resource and no merge rule of its own, so no build type's manifest can override it.
     */
    @Test
    fun onlyTheMainManifestDeclaresTheProvider() {
        val toolsNs = "http://schemas.android.com/tools"
        val declaring = moduleFile("src").listFiles().orEmpty().filter { it.isDirectory }
            .filter { set -> File(set, "AndroidManifest.xml").let { it.isFile && "AndvariPasskeyService" in it.readText() } }
            .map { it.name }.sorted()
        assertEquals(listOf("main"), declaring, "no other source set's manifest may name the provider")
        val service = elements(parse(moduleFile("src/main/AndroidManifest.xml")).documentElement, "service")
            .single { it.getAttributeNS(androidNs, "name").endsWith("AndvariPasskeyService") }
        assertEquals("@bool/passkeys_enabled", service.getAttributeNS(androidNs, "enabled"))
        val attributes = service.attributes
        val toolsRules = (0 until attributes.length).map { attributes.item(it) }.filter { it.namespaceURI == toolsNs }.map { it.nodeName }
        assertEquals(emptyList(), toolsRules, "the service carries no merge rule")
    }

    @Test
    fun theProviderOffersPasskeysAndNothingElse() {
        val doc = parse(moduleFile("src/main/res/xml/passkey_provider.xml"))
        assertEquals("credential-provider", doc.documentElement.tagName)
        val capabilities = elements(doc.documentElement, "capability").map { it.getAttribute("name") }
        assertEquals(listOf(PublicKeyCredential.TYPE_PUBLIC_KEY_CREDENTIAL), capabilities,
            "the one capability is the passkey type that Credential Manager's requests carry")
    }

    @Test
    fun theOldestAndroidTheAppRunsOnIsUnchanged() {
        val doc = parse(builtFile("andvari.debugManifest"))
        val usesSdk = elements(doc.documentElement, "uses-sdk").single()
        assertEquals("29", usesSdk.getAttributeNS(androidNs, "minSdkVersion"))
    }
}
