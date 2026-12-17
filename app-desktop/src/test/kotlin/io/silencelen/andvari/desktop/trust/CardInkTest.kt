package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A card's words are drawn in the theme's full text colour (onSurface) in the light and the dark theme, and only an
 * aside that asks for it takes the quiet colour. Material gives a default card's words the colour it pairs with the
 * card's own colour, and in the light theme that colour is also the quiet plate's, so every card in the app takes its
 * colours from the one shared default, andvariCardColors, unless it chooses its own plate on purpose.
 */
class CardInkTest {
    private class Drawn(val ink: Color, val quiet: Color, val colours: Map<String, Color>)

    @OptIn(InternalComposeUiApi::class)
    private fun draw(mode: ThemeMode): Drawn {
        val c = FakeVaultContent()
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, NAME, "ana", "made-up-1", "https://bank.test")
        val row = c.state.items.single { it.name == NAME }
        val second = assertNotNull(rowSecondLine(row), "bed: the row has a second line").shown()
        val m = TrustModel(FakeScenes.desktopAt(FakeScene.LOCKED), CoroutineScope(Dispatchers.Unconfined), { 0L })
        val owners = LinkedHashSet<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}
                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext { override val platformContext: PlatformContext = platform }, {},
        )
        var ink: Color? = null
        var quiet: Color? = null
        scene.setContent {
            AndvariDesktopTheme(mode) {
                ink = MaterialTheme.colorScheme.onSurface
                quiet = MaterialTheme.colorScheme.onSurfaceVariant
                Surface {
                    Column(Modifier.fillMaxSize()) {
                        SectionCard { Text(SECTION_WORDS) }
                        Box(Modifier.height(600.dp)) { VaultItemsList(m, c, c.state, header = {}, onNew = {}, onOpen = {}) }
                    }
                }
            }
        }
        val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        try {
            var t = 0L
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            val nodes = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            fun says(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            fun colour(line: String): Color {
                val found = nodes.filter { says(it) == line }
                assertEquals(1, found.size, "$mode: one node draws \"$line\": ${nodes.map(::says)}")
                val layouts = ArrayList<TextLayoutResult>()
                val read = assertNotNull(found.single().config.getOrNull(SemanticsActions.GetTextLayoutResult), "$mode: \"$line\" is laid out").action
                assertEquals(true, read?.invoke(layouts), "$mode: the layout of \"$line\" was read")
                return layouts.single().layoutInput.style.color
            }
            return Drawn(assertNotNull(ink), assertNotNull(quiet), mapOf(NAME to colour(NAME), SECTION_WORDS to colour(SECTION_WORDS), SECOND to colour(second)))
        } finally {
            scene.close()
        }
    }

    private fun checkTheCards(d: Drawn, mode: ThemeMode) {
        assertNotEquals(d.ink, d.quiet, "$mode bed: the two colours differ")
        assertEquals(d.ink, d.colours[NAME], "$mode: an item's name on its card")
        assertEquals(d.ink, d.colours[SECTION_WORDS], "$mode: the words on a section card")
        assertEquals(d.quiet, d.colours[SECOND], "$mode: the second line stays the quiet colour")
    }

    @Test
    fun inTheLightThemeACardsWordsAreTheFullTextColour() {
        checkTheCards(draw(ThemeMode.Light), ThemeMode.Light)
    }

    @Test
    fun inTheDarkThemeACardsWordsStayTheFullTextColour() {
        val light = draw(ThemeMode.Light).ink
        val d = draw(ThemeMode.Dark)
        assertNotEquals(light, d.ink, "the dark theme was drawn")
        checkTheCards(d, ThemeMode.Dark)
    }

    @Test
    fun everyCardTakesTheSharedColoursOrChoosesItsOwnPlate() {
        val files = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.isNotEmpty(), "the module's sources were read")
        val cards = ArrayList<String>()
        for (f in files) {
            val text = f.readText()
            assertTrue("cardColors()" !in text, "${f.name}: a default card colour is no longer used")
            for (card in cardsIn(text, PLATES[f.name].orEmpty())) {
                cards += "${f.name}:${card.line}"
                assertNull(card.problem, "${f.name}:${card.line}: ${card.problem}")
            }
        }
        assertTrue(cards.size >= CARDS_IN_THE_APP, "the scan found ${cards.size} cards, fewer than the app's $CARDS_IN_THE_APP: $cards")
        val main = File("src/main/kotlin/io/silencelen/andvari/desktop/Main.kt").readText()
        assertTrue(SHARED_INK.containsMatchIn(main), "the shared default's words are onSurface")
    }

    @Test
    fun theScanFlagsEveryFormOfACardThatMissesItsColours() {
        val found = cardsIn(SAMPLE, listOf(SAMPLE_PLATE))
        assertEquals(SAMPLE_CARDS, found.map { it.label }, "every card in the sample was found")
        assertEquals(SAMPLE_FLAGGED, found.filter { it.problem != null }.map { it.label }.toSet(), "the cards the scan flags")
    }

    private companion object {
        /** A card the scan found: its line, the first words drawn on it, and what is wrong with its colours, if anything. */
        class Found(val line: Int, val label: String?, val problem: String?)

        const val WIDTH = 480
        const val HEIGHT = 1000
        const val NAME = "Bank"
        const val SECTION_WORDS = "Words on a section card"
        const val SECOND = "second line"

        /**
         * A call of Material's card, filled, elevated or outlined, by its short or its full name, with its arguments in
         * brackets or with only its trailing block.
         */
        val CARD_CALL = Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?(Outlined|Elevated)?Card\s*[({]""")

        /** The cards of Material in the app's own code today; a scan that finds fewer has stopped seeing some. */
        const val CARDS_IN_THE_APP = 7

        /** The shared default's words, onSurface and not a longer name that starts with it. */
        val SHARED_INK = Regex("""contentColor: Color = MaterialTheme\.colorScheme\.onSurface(?!\w)""")

        /** The shared colours, as a card passes them. */
        const val SHARED = "andvariCardColors()"

        /**
         * The plates a card may choose for itself, by file; such a card keeps the words Material pairs with its plate.
         * A prompt about the recovery key stands in the tertiary container, any other prompt in the shared colours.
         */
        val PLATES = mapOf(
            "TrustUi.kt" to listOf(
                "CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)",
                "CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)",
                "CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)",
            ),
            "PeopleScreens.kt" to listOf("CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)"),
            "VaultItemsScreens.kt" to listOf("androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)"),
        )

        /** The text between the bracket that opens at [open] and the one that closes it. */
        fun argumentsAt(text: String, open: Int): String {
            var depth = 0
            for (i in open until text.length) {
                when (text[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return text.substring(open + 1, i)
                }
            }
            return text.substring(open + 1)
        }

        /** Every card of Material in [text], each with what is wrong with its colours, given the file's own [plates]. */
        fun cardsIn(text: String, plates: List<String>): List<Found> = CARD_CALL.findAll(text).map { m ->
            Found(lineOf(text, m.range.first), labelAfter(text, m.range.first), problemOf(text, m, plates))
        }.toList()

        /**
         * Null when the card's colors are, in every branch, the shared colours or one of the file's [plates]. A colors
         * variable is followed to the value set above the card in the same text. An elevated or outlined card never
         * takes the shared colours: they are the filled card's, and would give it the filled card's plate.
         */
        fun problemOf(text: String, m: MatchResult, plates: List<String>): String? {
            val filled = m.groupValues[1].isEmpty()
            if (text[m.range.last] == '{') return "a card with no colours of its own takes Material's default"
            val args = argumentsAt(text, m.range.last)
            var colours = topLevelParts(args).firstNotNullOfOrNull { COLORS_ARG.matchEntire(it)?.groupValues?.get(1) }
                ?: return "a card with no colours of its own takes Material's default: ${flat(args)}"
            colours = flat(colours)
            if (IDENTIFIER.matches(colours)) {
                colours = valueSetAbove(text, colours, m.range.first)
                    ?: return "its colors come from $colours, which is not set above it in this file"
            }
            val choices = choicesOf(colours) ?: return "colors this scan cannot read: ${flat(colours)}"
            val allowed = plates.map(::flat) + if (filled) listOf(SHARED) else emptyList()
            val wrong = choices.filter { it !in allowed }
            return when {
                wrong.isEmpty() -> null
                !filled && SHARED in wrong -> "the shared colours are the filled card's and would give this card the filled card's plate"
                else -> "colors that are neither the shared colours nor a plate listed for this file: $wrong"
            }
        }

        val COLORS_ARG = Regex("""colors\s*=\s*(.+)""", RegexOption.DOT_MATCHES_ALL)
        val IDENTIFIER = Regex("""[A-Za-z_]\w*""")

        /** [s] on one line, with no space inside its brackets and no comma before a closing bracket. */
        fun flat(s: String): String =
            s.replace(Regex("""\s+"""), " ").replace("( ", "(").replace(" )", ")").replace(",)", ")").trim()

        /** The index of the bracket that closes the one at [open], counting (), {} and [] alike. */
        fun closing(s: String, open: Int): Int? {
            var depth = 0
            for (i in open until s.length) {
                when (s[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> if (--depth == 0) return i
                }
            }
            return null
        }

        /** [args] split at the commas that stand outside every bracket. */
        fun topLevelParts(args: String): List<String> {
            val parts = ArrayList<String>()
            var depth = 0
            var from = 0
            for (i in args.indices) {
                when (args[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> depth--
                    ',' -> if (depth == 0) { parts += args.substring(from, i).trim(); from = i + 1 }
                }
            }
            parts += args.substring(from).trim()
            return parts
        }

        /**
         * The value of the last `val` or `var` named [name] before [before]: from its `=` to the end of the line on
         * which every bracket it opened is closed, carried on while the next line starts with `else`.
         */
        fun valueSetAbove(text: String, name: String, before: Int): String? {
            val head = text.substring(0, before)
            val decl = Regex("""\bva[lr]\s+$name\s*(?::\s*CardColors\s*)?=""").findAll(head).lastOrNull() ?: return null
            val start = decl.range.last + 1
            var depth = 0
            var i = start
            while (i < head.length) {
                when (head[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> if (--depth < 0) return head.substring(start, i)
                    '\n' -> if (depth == 0 && !head.substring(i).trimStart().startsWith("else")) return head.substring(start, i)
                }
                i++
            }
            return head.substring(start)
        }

        /**
         * The colours [e] can give, one per branch of an `if`, each on one line; null when [e] has a shape this scan
         * does not read (a `when`, say), so that such colors are shown to a person rather than passed.
         */
        fun choicesOf(e: String): List<String>? {
            val s = unbraced(e.trim())
            val cond = Regex("""^if\s*\(""").find(s) ?: return listOf(flat(s))
            val shut = closing(s, cond.range.last) ?: return null
            var rest = s.substring(shut + 1).trim()
            val then: String
            if (rest.startsWith("{")) {
                val end = closing(rest, 0) ?: return null
                then = rest.substring(1, end)
                rest = rest.substring(end + 1).trim()
            } else {
                val at = Regex("""\belse\b""").findAll(rest).firstOrNull { outsideBrackets(rest, it.range.first) } ?: return null
                then = rest.substring(0, at.range.first)
                rest = rest.substring(at.range.first)
            }
            if (!rest.startsWith("else")) return null
            val other = choicesOf(rest.removePrefix("else")) ?: return null
            return listOf(flat(unbraced(then.trim()))) + other
        }

        fun unbraced(s: String): String = if (s.startsWith("{") && closing(s, 0) == s.lastIndex) s.substring(1, s.lastIndex).trim() else s

        fun outsideBrackets(s: String, at: Int): Boolean {
            var depth = 0
            for (i in 0 until at) {
                when (s[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> depth--
                }
            }
            return depth == 0
        }

        fun lineOf(text: String, at: Int): Int = text.substring(0, at).count { it == '\n' } + 1

        fun labelAfter(text: String, at: Int): String? = Regex("""Text\("([^"]*)"\)""").find(text, at)?.groupValues?.get(1)

        /** Sample source text, never compiled: each card says in its words what the scan must make of it. */
        val SAMPLE = """
            @Composable
            fun Shown(warn: Boolean) {
                Card { Text("no brackets") }
                Card(Modifier.fillMaxWidth()) { Text("no colours") }
                ElevatedCard { Text("elevated, no brackets") }
                OutlinedCard(colors = andvariCardColors()) { Text("the filled card's colours on an outlined card") }
                androidx.compose.material3.Card { Text("by its full name, no brackets") }
                val loose = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary)
                Card(colors = loose) { Text("a variable that holds a plate nobody listed") }
                val half = if (warn) {
                    andvariCardColors()
                } else {
                    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondary)
                }
                Card(colors = half) { Text("one branch is a plate nobody listed") }
                Card(colors = elsewhere) { Text("a variable this file does not set") }
                Card(Modifier.fillMaxWidth(), colors = andvariCardColors()) { Text("fine: the shared colours") }
                val chosen = if (warn) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else andvariCardColors()
                Card(colors = chosen) { Text("fine: each branch is the shared colours or a listed plate") }
                SettingsCard { Text("not Material's card") }
                FillRow.Card(1)
            }
        """

        const val SAMPLE_PLATE = "CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)"

        val SAMPLE_CARDS = listOf(
            "no brackets",
            "no colours",
            "elevated, no brackets",
            "the filled card's colours on an outlined card",
            "by its full name, no brackets",
            "a variable that holds a plate nobody listed",
            "one branch is a plate nobody listed",
            "a variable this file does not set",
            "fine: the shared colours",
            "fine: each branch is the shared colours or a listed plate",
        )

        val SAMPLE_FLAGGED = SAMPLE_CARDS.filterNot { it.startsWith("fine") }.toSet()
    }
}
