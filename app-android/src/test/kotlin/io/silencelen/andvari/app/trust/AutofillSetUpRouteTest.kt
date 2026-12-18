package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The autofill set-up page is reached from Settings: the autofill card has a row that says whether andvari is the
 * phone's autofill service and opens the page, and the signed-in area routes that page, Back returning to Settings. The
 * page no longer hangs on the old line's view model, which nothing on the new path draws.
 */
class AutofillSetUpRouteTest {
    private fun src(path: String) = File("src/main/kotlin/io/silencelen/andvari/app/$path").readText()

    private fun body(text: String, head: String): String = text.substringAfter(head).substringBefore("\n}\n")

    @Test
    fun settingsAutofillCardOpensTheSetUpPage() {
        val card = body(src("trust/SettingsScreens.kt"), "internal fun AutofillTrustSection(")
        assertTrue("AutofillServiceRow(" in card, "the autofill card draws the row that opens the page")
        val shell = body(src("trust/AccountScreens.kt"), "internal fun AccountShell(")
        val route = shell.substringAfter("SignedInPage.AUTOFILL ->", "")
        assertTrue("AutofillStatusScreen(" in route, "the signed-in area routes the set-up page")
        assertTrue("LocalOpenAutofill provides" in shell, "Settings is handed the way to the page")
    }

    @Test
    fun backFromTheSetUpPageReturnsToSettings() {
        val shell = body(src("trust/AccountScreens.kt"), "internal fun AccountShell(")
        // A handler of its own, composed after the shell's: the later one is asked first while it is enabled.
        val own = "ActiveBackHandler(model, enabled = page == SignedInPage.AUTOFILL) { page = SignedInPage.SETTINGS }"
        assertTrue(own in shell, "Back on the page returns to Settings")
        assertTrue(shell.indexOf(own) > shell.indexOf("ActiveBackHandler(model, enabled = page != SignedInPage.VAULT)"), "after the shell's own handler")
        val route = shell.substringAfter("SignedInPage.AUTOFILL ->", "").substringBefore("\n")
        assertTrue("onBack = { page = SignedInPage.SETTINGS }" in route, "the page's own back arrow returns to Settings: $route")
    }

    @Test
    fun thePageTakesNoOldViewModel() {
        val screen = src("AutofillStatusScreen.kt")
        // The parameter list, up to the body's brace (a parameter's own type may hold brackets: "() -> Unit").
        val head = screen.substringAfter("fun AutofillStatusScreen(").substringBefore(") {")
        assertEquals(false, "AndvariViewModel" in head || "UiState" in head, "the page takes no old view model: $head")
        assertTrue("onBack: () -> Unit" in head, head)
    }

    @Test
    fun theLockReadoutsReadThisAppsOwnModel() {
        val screen = src("AutofillStatusScreen.kt")
        // "Vault unlocked" reads this app's own model; the auto-lock window and the idle time must come from there too,
        // never from the old line's session, which nothing on this path opens or touches.
        assertFalse("VaultSession." in screen, "the page reads nothing from the old line's session")
        val page = body(screen, "fun AutofillStatusScreen(")
        assertTrue("lockClockHere(ctx)" in page, "the readouts come from this app's own model")
    }
}
