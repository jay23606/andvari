package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.client.autofill.FieldKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [fillRequester]: who a fill unlock binds its one fill to. The package is the one the system reported for the
 * request; the domain is the web domain of the field in focus, a login field or a card field; anything else gives the
 * package alone.
 *
 * No test in this module parses a real structure (StructureParser.parse takes a platform AssistStructure), so these
 * forms are built directly. The step from the structure's activity component to [FormOf.appPackage], and the unlock
 * window's taking of its form from the service's bake alone, are held by the sources themselves (the last test).
 */
class FillRequesterOfTest {
    private val shop = "shop.example.com"
    private val login = "login.example.net"
    private val pay = "pay.example.org"
    private val browser = "com.android.chrome"

    private fun field(id: String, kind: FieldKind, webDomain: String?) = FieldOf(id = id, kind = kind, webDomain = webDomain)

    @Test
    fun thePackageIsTheOneTheSystemReportedForTheRequest() {
        val form = FormOf(fields = listOf(field("user", FieldKind.USERNAME, null)), appPackage = "com.example.notes", focusedId = "user")
        assertEquals(FillRequester("com.example.notes", null), fillRequester(form))
    }

    @Test
    fun aFocusedWebFieldGivesItsDomain() {
        val form = FormOf(
            fields = listOf(field("user", FieldKind.USERNAME, shop), field("pw", FieldKind.PASSWORD, login)),
            appPackage = browser,
            focusedId = "pw",
        )
        assertEquals(FillRequester(browser, login), fillRequester(form), "the field in focus, not the first field")
    }

    @Test
    fun aFocusedFieldWithNoWebDomainGivesThePackageAlone() {
        for (domain in listOf(null, "", " ")) {
            val form = FormOf(fields = listOf(field("user", FieldKind.USERNAME, domain)), appPackage = "com.example.bank", focusedId = "user")
            assertEquals(FillRequester("com.example.bank", null), fillRequester(form), "domain [$domain]")
        }
    }

    @Test
    fun aFocusedCardFieldGivesItsFramesDomain() {
        val form = FormOf(
            fields = listOf(field("user", FieldKind.USERNAME, shop)),
            appPackage = browser,
            ccFields = listOf(field("number", FieldKind.CC_NUMBER, pay), field("csc", FieldKind.CC_CSC, pay)),
            focusedId = "number",
        )
        assertEquals(FillRequester(browser, pay), fillRequester(form), "the card field's frame")
    }

    @Test
    fun anUnknownFocusGivesThePackageAlone() {
        for (focus in listOf(null, "search")) {
            val form = FormOf(
                fields = listOf(field("user", FieldKind.USERNAME, shop)),
                appPackage = browser,
                ccFields = listOf(field("number", FieldKind.CC_NUMBER, pay)),
                focusedId = focus,
            )
            assertEquals(FillRequester(browser, null), fillRequester(form), "focus $focus")
        }
    }

    /**
     * The package comes from the structure the service parsed, and the unlock window reads it only from the service's
     * bake. StructureParser sets appPackage in exactly one place, from the structure's activity component. The unlock
     * window takes its form only through FillBinding.resolve and reads no package of its own. FillBinding.resolve still
     * checks the bake against the package of any structure the requesting app sends along.
     */
    @Test
    fun thePackageComesFromTheParsedStructure_andTheWindowReadsItOnlyFromTheBake() {
        val parser = source("StructureParser.kt")
        val sets = Regex("""(?<![\w.])appPackage\s*=(?!=)""").findAll(parser).map { parser.substring(it.range.first).substringBefore('\n').trim() }.toList()
        assertEquals(listOf("appPackage = structure.activityComponent?.packageName ?: \"\""), sets, "StructureParser sets appPackage once, from the structure's activity component")

        val window = source("AutofillUnlockActivity.kt")
        assertEquals(1, Regex("""FillBinding\.resolve\(intent\)""").findAll(window).count(), "the unlock window takes its form from the bake, once")
        for (read in listOf("activityComponent", "packageName", "callingPackage", "getCallingActivity", "referrer", "getStringExtra", ".extras")) {
            assertFalse(read in window, "the unlock window reads no package of its own: $read")
        }

        val binding = source("FillBinding.kt")
        assertTrue("intent.assistStructure()?.activityComponent?.packageName" in binding, "FillBinding reads the package of the structure the requesting app sends")
        assertTrue(
            "AutofillAuthGate.resolve(bakedForm = baked, bakedPackage = baked?.appPackage, injectedPackage = injectedPkg)" in binding,
            "and checks the bake against it",
        )
    }

    private fun source(name: String): String = File("src/main/kotlin/io/silencelen/andvari/app/autofill/$name").readText()
}
