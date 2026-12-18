package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The gallery of rows draws plain text: none of its texts is a line of the app's, so none is a placeholder that a
 * build's count of lines without words would hold. Its pages keep every row and every id they had.
 */
class IphoneGalleryPlainWordsTest {
    private val asksPage = 4

    /** Every id of [list]: its rows, those inside an ask and a notice, and the entries of a long list. */
    private fun ids(b: RowsBed, list: IphoneRowList): List<String> = b.all(list).flatMap { r ->
        listOf(r.id) + ((r as? IphoneRow.Many)?.entries?.map { r.id + "/" + it.id } ?: emptyList())
    }

    /** Every text [r] carries, an entry's too. */
    private fun textsOf(r: IphoneRow): List<IphoneText> = when (r) {
        is IphoneRow.Title -> listOf(r.text)
        is IphoneRow.Line -> listOf(r.text)
        is IphoneRow.Moment -> listOf(r.label)
        is IphoneRow.Notice -> listOf(r.text)
        is IphoneRow.Press -> listOfNotNull(r.label, r.under)
        is IphoneRow.Back -> listOf(r.label)
        is IphoneRow.Input -> listOf(r.label)
        is IphoneRow.Tick -> listOf(r.label)
        is IphoneRow.Pick -> listOfNotNull(r.label, r.detail)
        is IphoneRow.Waiting -> listOf(r.text)
        is IphoneRow.Code -> listOf(r.label)
        is IphoneRow.Field -> listOf(r.label, r.value)
        is IphoneRow.Scan -> listOf(r.label)
        is IphoneRow.Picture -> listOfNotNull(r.label)
        is IphoneRow.Ask -> listOf(r.question)
        is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title, it.detail, it.mark) }
        is IphoneRow.Header -> listOf(r.line)
        is IphoneRow.Mark, is IphoneRow.Gap -> emptyList()
    }

    /** Every page as a fresh bed draws it, then the asks page with its question over the screen open. */
    private fun pageIds(): Map<String, List<String>> {
        val b = RowsBed()
        val out = LinkedHashMap<String, List<String>>()
        for (p in 0 until b.screens.galleryPages) out[p.toString()] = ids(b, b.screens.gallery(p))
        b.row<IphoneRow.Press>(b.screens.gallery(asksPage), "asks.over.open").tap.press(emptyMap())
        out["$asksPage over"] = ids(b, b.screens.gallery(asksPage))
        return out
    }

    /** Attack: a row of the gallery gone, added or given another id. */
    @Test
    fun everyPageOfTheGalleryKeepsItsRowsAndTheirIds() {
        // Ten since the two pages of a sheet's way out drawn as its words came after the bar's presses; the eight before keep theirs.
        assertEquals(10, IphoneGallery.PAGES)
        assertEquals(EXPECTED, pageIds())
    }

    /** Attack: a text of the gallery drawn as a placeholder, or a page that does not build. */
    @Test
    fun noTextOfTheGalleryIsAPlaceholder() {
        val b = RowsBed()
        val rows = ArrayList<IphoneRow>()
        // A page's said line shows only until another page is read: each page is read again right after its press.
        for (p in 0 until b.screens.galleryPages) {
            val first = b.screens.gallery(p)
            val tap = when (p) {
                0 -> b.row<IphoneRow.Back>(first, "words.back").tap
                asksPage -> b.row<IphoneRow.Press>(first, "asks.over.open").tap
                else -> null
            }
            tap?.press(emptyMap())
            rows += b.all(if (tap == null) first else b.screens.gallery(p))
        }
        assertTrue(rows.any { it.id == "words.said" }, "the bed: a said line")
        assertTrue(rows.any { it.id == "asks.over" }, "the bed: the question over the screen")
        val texts = rows.flatMap { r -> textsOf(r).map { r.id to it } }
        assertTrue(texts.size > 100, "the walk reached the texts: ${texts.size}")
        for ((id, text) in texts) {
            assertTrue(text is IphoneText.Plain, "$id: ${text.shown()}")
            assertTrue(text.shown().isNotBlank(), "$id: a blank text")
        }
    }

    private companion object {
        val ASKS = listOf("asks.title", "asks.inPlace", "asks.inPlace.line", "asks.inPlace.notice", "asks.inPlace.more", "asks.inPlace.yes", "asks.inPlace.no", "asks.over.open")

        /** The ids every page had while its texts were still parts of one placeholder. */
        val EXPECTED: Map<String, List<String>> = linkedMapOf(
            "0" to listOf(
                "words.mark", "words.mark.compact", "words.empty.mark", "words.empty", "words.title", "words.title.small", "words.title.shrink", "words.line.plain", "words.line.quiet",
                "words.line.mono", "words.line.error", "words.line.caution", "words.moment", "words.gap", "words.code.numbered", "words.code.large", "words.back",
            ),
            "1" to listOf(
                "notices.title", "notices.plain", "notices.plain.dismiss", "notices.plain.action", "notices.caution",
                "notices.caution.dismiss", "notices.caution.action", "notices.error", "notices.error.dismiss", "notices.error.action",
                "notices.bare", "notices.again", "notices.gap", "notices.waiting.spinner", "notices.waiting.percent", "notices.waiting.line",
            ),
            "2" to listOf(
                "presses.title", "presses.main", "presses.second", "presses.quiet", "presses.danger", "presses.choice", "presses.under",
                "presses.disabled", "presses.busy", "presses.bar.leading", "presses.bar.trailing", "presses.bar.disabled", "presses.slow", "presses.slow.answer", "presses.file", "presses.clip", "presses.gap",
                "presses.pick.one", "presses.pick.two", "presses.pick.three", "presses.pick.disabled", "presses.pick.line",
                "presses.fileAfterRun", "presses.fileAsked", "presses.fileEnd",
            ),
            "3" to listOf(
                "inputs.echo.title", "inputs.echo", "inputs.kind.plain", "inputs.kind.name", "inputs.kind.email", "inputs.kind.username",
                "inputs.kind.address", "inputs.kind.number", "inputs.kind.one_time_code", "inputs.kind.password", "inputs.kind.new_password",
                "inputs.kind.master_password", "inputs.kind.new_master_password",
                "inputs.kind.no_learn", "inputs.kind.search", "inputs.gap.three", "inputs.three.a", "inputs.three.b", "inputs.three.c", "inputs.three.send",
                "inputs.gap.reset", "inputs.reset", "inputs.reset.answer", "inputs.reset.fault", "inputs.gap.chain", "inputs.chain.first",
                "inputs.chain.second", "inputs.chain.go", "inputs.gap.start", "inputs.start", "inputs.gap.empty", "inputs.empty.a",
                "inputs.empty.send", "inputs.gap.lines", "inputs.lines", "inputs.gap.tick", "inputs.tick", "inputs.tick.line",
                "inputs.tick.disabled", "inputs.scan", "inputs.scan.disabled", "inputs.picture", "inputs.picture.none",
            ),
            "4" to ASKS,
            "5" to listOf("lists.title", "lists.many") + (1..40).map { "lists.many/e" + it.toString().padStart(2, '0') } + listOf(
                "lists.field.plain", "lists.field.plain.clip",
                "lists.field.masked", "lists.field.masked.eye", "lists.field.masked.clip",
                "lists.field.shown", "lists.field.shown.eye", "lists.field.shown.clip",
                "lists.header.login", "lists.header.card", "lists.header.note", "lists.header.none",
            ),
            "6" to listOf("barItem.title", "barItem.bar.edit"),
            "7" to listOf("barEditor.title", "barEditor.bar.cancel", "barEditor.bar.save"),
            "8" to listOf("backCancel.title", "backCancel.back"),
            "9" to listOf("backDone.title", "backDone.back"),
            "4 over" to ASKS + listOf("asks.over", "asks.over.line", "asks.over.yes", "asks.over.no"),
        )
    }
}
