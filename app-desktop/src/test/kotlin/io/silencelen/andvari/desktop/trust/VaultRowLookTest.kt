package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.desktop.ThemeMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A row of the vault list and the tile at its start, drawn the same in every app. The tile is a rounded plate lit by a
 * radial gradient between two gold tones, with a fine edge, holding a login's first letter, a card symbol or a note
 * symbol in a bright gold. The row drops its kind word ("Login", "Card") and keeps the name of the shared vault the item
 * is in. The tile is hidden from screen readers, so a row reads its name and never a lone letter. The tile's four
 * colours are the web vault's own, light and dark, and the bar opens Health with a shield that holds a check.
 */
class VaultRowLookTest {
    private class Row(val name: String, val type: String, val lines: List<String>)

    /** The demo vault's list as drawn, by row: each row's item and the lines a screen reader reads for it. */
    private fun drawnRows(): List<Row> {
        val window = LookWindow(ThemeMode.Dark, 1600, 1000)
        try {
            window.frames()
            val types = assertNotNull(window.model.content.value).state.items.associate { it.name to it.type }
            return window.nodes(merged = true)
                .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
                .mapNotNull { n ->
                    val lines = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                    lines.firstOrNull { it in types }?.let { name -> Row(name, types.getValue(name), lines) }
                }
        } finally {
            window.close()
        }
    }

    @Test
    fun loginAndCardRowsShowNoKindWordAndRowsInASharedVaultStillShowItsName() {
        val rows = drawnRows()
        val names = rows.map { it.name }
        assertTrue(rows.any { it.type == "login" } && rows.any { it.type == "card" }, "the list draws logins and a card: $names")
        // The demo vault keeps these three items in its shared vault (DemoVault.build).
        val inHome = rows.filter { it.name in setOf("Netflix", "Disney+", "Alarm code") }
        assertTrue(inHome.isNotEmpty(), "the list draws items of the shared vault: $names")
        val unnamed = inHome.filter { DemoVault.HOME !in it.lines }
        assertTrue(unnamed.isEmpty(), "a row in the shared vault no longer shows its name ${DemoVault.HOME}: ${unnamed.map { it.lines }}")
        val login = UiText.ph(Placeholder.KIND_LOGIN).shown()
        val card = UiText.ph(Placeholder.KIND_CARD).shown()
        val worded = rows.filter { (it.type == "login" && login in it.lines) || (it.type == "card" && card in it.lines) }
        assertTrue(worded.isEmpty(), "a login or card row still shows its kind word ($login, $card): ${worded.map { it.lines }}")
    }

    @Test
    fun aLoginRowReadsItsNameAndNeverItsFirstLetterAlone() {
        val logins = drawnRows().filter { it.type == "login" }
        assertTrue(logins.isNotEmpty(), "the list draws logins")
        val lettered = logins.filter { it.name.first().uppercase() in it.lines }
        assertTrue(lettered.isEmpty(), "a login row reads its name's first letter on its own: ${lettered.map { it.lines }}")
    }

    @Test
    fun theRowNoLongerCallsKindWordWhileTheItemsOwnViewStillDoes() {
        val items = src("VaultItemsScreens.kt")
        val view = items.substringAfter("private fun ItemDetailView(", "").substringBefore("\n}\n")
        assertTrue("kindWord(" in view, "the item's own view names its kind with kindWord(")
        val row = items.substringAfter("private fun ItemRow(", "").substringBefore("\n}\n")
        assertTrue(row.isNotEmpty(), "VaultItemsScreens.kt draws a list row in ItemRow")
        assertFalse("kindWord(" in row, "ItemRow still calls kindWord(, so the row shows its kind word")
    }

    @Test
    fun theTileDrawsACardSymbolANoteSymbolAndARadialGradientPlate() {
        val main = mainSources()
        val missing = listOfNotNull(
            "Icons.Default.CreditCard (a card)".takeIf { "Icons.Default.CreditCard" !in main },
            "Icons.Default.Description (a note)".takeIf { "Icons.Default.Description" !in main },
            "a radial gradient brush (the plate)".takeIf { "radialGradient(" !in main && "RadialGradientShader(" !in main },
        )
        assertTrue(missing.isEmpty(), "the desktop's sources do not draw the tile yet, missing: $missing")
    }

    @Test
    fun theTilesFourColoursMatchTheWebVaultsInTheLightAndTheDarkTheme() {
        val css = repoFile("web/src/ui/styles.css").readText()
        // The dark values are the file's first :root block; the light ones are in its light colour-scheme query.
        val dark = css.substringAfter(":root {", "").substringBefore("}")
        val light = css.substringAfter("@media (prefers-color-scheme: light)", "").substringAfter(":root {", "").substringBefore("}")
        val main = mainSources().uppercase()
        val missing = ArrayList<String>()
        for (token in listOf("--glyph-hi", "--glyph-lo", "--edge-strong", "--gold-bright")) {
            for ((theme, block) in listOf("light" to light, "dark" to dark)) {
                val found = assertNotNull(Regex("$token:\\s*#([0-9a-fA-F]{6});").find(block), "styles.css gives $token a $theme value")
                val hex = found.groupValues[1].uppercase()
                if ("COLOR(0XFF$hex)" !in main) missing += "$token $theme Color(0xFF$hex)"
            }
        }
        assertTrue(missing.isEmpty(), "the desktop's colours do not hold the web vault's tile tokens, missing: $missing")
    }

    @Test
    fun theBarsHealthButtonIsTheShieldWithACheck() {
        val shell = src("AccountScreens.kt")
        assertTrue("private fun SignedInTopBar(" in shell, "AccountScreens.kt draws the bar in SignedInTopBar")
        val bar = shell.substringAfter("private fun SignedInTopBar(").substringBefore("/** A toolbar icon")
        val health = bar.lines().filter { "Placeholder.HEALTH," in it }.map { it.trim() }
        assertTrue("Icons.Default.VerifiedUser" in bar && "HealthAndSafety" !in bar, "the bar's Health button is not the shield with a check: $health")
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    /** Every Kotlin source of the desktop app, as one text. */
    private fun mainSources(): String {
        val text = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }
            .joinToString("\n") { it.readText() }
        assertTrue("fun AndvariDesktopTheme(" in text, "the desktop's sources are read from src/main/kotlin")
        return text
    }

    /** A file of the repository, found from the folder the test runs in upward. */
    private fun repoFile(path: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, path)
            if (f.isFile) return f
            dir = dir.parentFile
        }
        fail("$path is not in this tree")
    }
}
