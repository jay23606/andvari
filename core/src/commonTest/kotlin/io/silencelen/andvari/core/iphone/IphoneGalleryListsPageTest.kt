package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The gallery's sixth page: one row of forty entries, each tap saying which entry was tapped. */
class IphoneGalleryListsPageTest {

    private val entryIds = (1..40).map { "e" + it.toString().padStart(2, '0') }

    private fun ids(b: RowsBed, page: Int): List<String> = b.all(b.screens.gallery(page)).map { it.id }

    private fun many(b: RowsBed): IphoneRow.Many = b.row(b.screens.gallery(5), "lists.many")

    private fun entry(b: RowsBed, id: String): IphoneEntry = many(b).entries.single { it.id == id }

    private fun said(b: RowsBed): IphoneRow.Line? = b.all(b.screens.gallery(5)).filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == "lists.said" }

    private fun saidArgs(b: RowsBed): List<String> = (assertNotNull(said(b)).text as IphoneText.Plain).text.split(IphoneGallery.PARTS)

    @Test
    fun theSixthPageHoldsTheLongList() {
        val b = RowsBed()
        // Ten since the two pages of the bar's presses drawn as their words (IphoneGalleryBarPressTest) and the two of a
        // sheet's way out drawn as its words (IphoneGalleryWayOutTest) came after this one.
        assertEquals(10, IphoneGallery.PAGES)
        assertEquals(listOf("lists.title", "lists.many", "lists.field.plain", "lists.field.plain.clip", "lists.field.masked", "lists.field.masked.eye", "lists.field.masked.clip", "lists.field.shown", "lists.field.shown.eye", "lists.field.shown.clip", "lists.header.login", "lists.header.card", "lists.header.note", "lists.header.none"), ids(b, 5))
        assertNull(said(b))
        val entries = many(b).entries
        assertEquals(entryIds, entries.map { it.id })
        for ((i, e) in entries.withIndex()) {
            assertNotNull(e.title)
            if ((i + 1) % 2 == 1) assertNotNull(e.detail, e.id) else assertNull(e.detail, e.id)
        }
    }

    @Test
    fun aTapNamesTheEntryTappedLast() {
        val b = RowsBed()
        entry(b, "e03").tap.press(emptyMap())
        val first = saidArgs(b)
        entry(b, "e05").tap.press(emptyMap())
        assertNotEquals(first, saidArgs(b))
    }

    @Test
    fun theSecondEntryIsNotEnabledAndItsTapDoesNothing() {
        val b = RowsBed()
        val e = entry(b, "e02")
        assertFalse(e.enabled)
        e.tap.press(emptyMap())
        assertNull(said(b))
        assertTrue(entry(b, "e01").enabled)
    }

    @Test
    fun aTapKeptFromAnEarlierReadStillActs() {
        val b = RowsBed()
        val kept = entry(b, "e07")
        entry(b, "e04").tap.press(emptyMap())
        val before = saidArgs(b)
        kept.tap.press(emptyMap())
        assertNotEquals(before, saidArgs(b))
    }

    @Test
    fun aPageIndexPastTheEndReadsAsTheLastPageAndTheFirstFiveAreAsBefore() {
        val b = RowsBed()
        // The long list is no longer the last page: the two pages of the bar's presses drawn as their words and the two of a
        // sheet's way out follow it, so that no page before them changes. An index past the end reads as the last of those.
        val last = IphoneGallery.PAGES - 1
        assertEquals(listOf("backDone.title", "backDone.back"), ids(b, last))
        assertEquals(ids(b, last), ids(b, last + 1))
        assertEquals(ids(b, last), ids(b, 99))
        val before = listOf(
            listOf("words.mark", "words.mark.compact", "words.empty.mark", "words.empty", "words.title", "words.title.small", "words.title.shrink", "words.line.plain", "words.line.quiet", "words.line.mono", "words.line.error", "words.line.caution", "words.moment", "words.gap", "words.code.numbered", "words.code.large", "words.back"),
            listOf("notices.title", "notices.plain", "notices.plain.dismiss", "notices.plain.action", "notices.caution", "notices.caution.dismiss", "notices.caution.action", "notices.error", "notices.error.dismiss", "notices.error.action", "notices.bare", "notices.again", "notices.gap", "notices.waiting.spinner", "notices.waiting.percent", "notices.waiting.line"),
            listOf("presses.title", "presses.main", "presses.second", "presses.quiet", "presses.danger", "presses.choice", "presses.under", "presses.disabled", "presses.busy", "presses.bar.leading", "presses.bar.trailing", "presses.bar.disabled", "presses.slow", "presses.slow.answer", "presses.file", "presses.clip", "presses.gap", "presses.pick.one", "presses.pick.two", "presses.pick.three", "presses.pick.disabled", "presses.pick.line", "presses.fileAfterRun", "presses.fileAsked", "presses.fileEnd"),
            listOf("inputs.echo.title", "inputs.echo", "inputs.kind.plain", "inputs.kind.name", "inputs.kind.email", "inputs.kind.username", "inputs.kind.address", "inputs.kind.number", "inputs.kind.one_time_code", "inputs.kind.password", "inputs.kind.new_password", "inputs.kind.master_password", "inputs.kind.new_master_password", "inputs.kind.no_learn", "inputs.kind.search", "inputs.gap.three", "inputs.three.a", "inputs.three.b", "inputs.three.c", "inputs.three.send", "inputs.gap.reset", "inputs.reset", "inputs.reset.answer", "inputs.reset.fault", "inputs.gap.chain", "inputs.chain.first", "inputs.chain.second", "inputs.chain.go", "inputs.gap.start", "inputs.start", "inputs.gap.empty", "inputs.empty.a", "inputs.empty.send", "inputs.gap.lines", "inputs.lines", "inputs.gap.tick", "inputs.tick", "inputs.tick.line", "inputs.tick.disabled", "inputs.scan", "inputs.scan.disabled", "inputs.picture", "inputs.picture.none"),
            listOf("asks.title", "asks.inPlace", "asks.inPlace.line", "asks.inPlace.notice", "asks.inPlace.more", "asks.inPlace.yes", "asks.inPlace.no", "asks.over.open"),
        )
        assertEquals(before, (0 until 5).map { ids(b, it) })
    }
}
