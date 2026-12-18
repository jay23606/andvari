package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gallery's press that gives a clip, on its page of presses: the gallery's own text and time, made only at a tap,
 * and each clip said on the page's line with the count of clips made.
 */
class IphoneGalleryClipPressTest {
    private val pressesPage = 2

    private fun ids(b: RowsBed, page: Int): List<String> = b.all(b.screens.gallery(page)).map { it.id }

    private fun clipRow(b: RowsBed): IphoneRow.Press = b.row(b.screens.gallery(pressesPage), "presses.clip")

    private fun said(b: RowsBed): IphoneRow.Line? = b.all(b.screens.gallery(pressesPage)).filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == "presses.said" }

    private fun saidArgs(b: RowsBed): List<String> = (assertNotNull(said(b), "the page's said line").text as IphoneText.Plain).text.split(IphoneGallery.PARTS)

    private val before = listOf(
        listOf("words.mark", "words.mark.compact", "words.empty.mark", "words.empty", "words.title", "words.title.small", "words.title.shrink", "words.line.plain", "words.line.quiet", "words.line.mono", "words.line.error", "words.line.caution", "words.moment", "words.gap", "words.code.numbered", "words.code.large", "words.back"),
        listOf("notices.title", "notices.plain", "notices.plain.dismiss", "notices.plain.action", "notices.caution", "notices.caution.dismiss", "notices.caution.action", "notices.error", "notices.error.dismiss", "notices.error.action", "notices.bare", "notices.again", "notices.gap", "notices.waiting.spinner", "notices.waiting.percent", "notices.waiting.line"),
        listOf("presses.title", "presses.main", "presses.second", "presses.quiet", "presses.danger", "presses.choice", "presses.under", "presses.disabled", "presses.busy", "presses.bar.leading", "presses.bar.trailing", "presses.bar.disabled", "presses.slow", "presses.slow.answer", "presses.file", "presses.gap", "presses.pick.one", "presses.pick.two", "presses.pick.three", "presses.pick.disabled", "presses.pick.line", "presses.fileAfterRun"),
        listOf("inputs.echo.title", "inputs.echo", "inputs.kind.plain", "inputs.kind.name", "inputs.kind.email", "inputs.kind.username", "inputs.kind.address", "inputs.kind.number", "inputs.kind.one_time_code", "inputs.kind.password", "inputs.kind.new_password", "inputs.kind.master_password", "inputs.kind.new_master_password", "inputs.kind.no_learn", "inputs.kind.search", "inputs.gap.three", "inputs.three.a", "inputs.three.b", "inputs.three.c", "inputs.three.send", "inputs.gap.reset", "inputs.reset", "inputs.reset.answer", "inputs.reset.fault", "inputs.gap.chain", "inputs.chain.first", "inputs.chain.second", "inputs.chain.go", "inputs.gap.start", "inputs.start", "inputs.gap.empty", "inputs.empty.a", "inputs.empty.send", "inputs.gap.lines", "inputs.lines", "inputs.gap.tick", "inputs.tick", "inputs.tick.line", "inputs.tick.disabled", "inputs.scan", "inputs.scan.disabled", "inputs.picture", "inputs.picture.none"),
        listOf("asks.title", "asks.inPlace", "asks.inPlace.line", "asks.inPlace.notice", "asks.inPlace.more", "asks.inPlace.yes", "asks.inPlace.no", "asks.over.open"),
        listOf("lists.title", "lists.many", "lists.field.plain", "lists.field.plain.clip", "lists.field.masked", "lists.field.masked.eye", "lists.field.masked.clip", "lists.field.shown", "lists.field.shown.eye", "lists.field.shown.clip", "lists.header.login", "lists.header.card", "lists.header.note", "lists.header.none"),
        // The two pages of the bar's presses drawn as their words, after the long list (IphoneGalleryBarPressTest).
        listOf("barItem.title", "barItem.bar.edit"),
        listOf("barEditor.title", "barEditor.bar.cancel", "barEditor.bar.save"),
        // The two pages of a sheet's way out drawn as its words, after those (IphoneGalleryWayOutTest).
        listOf("backCancel.title", "backCancel.back"),
        listOf("backDone.title", "backDone.back"),
    )

    // ---- 1: where it stands, and what it is ----

    @Test
    fun thePressesPageHoldsTheClipPressDirectlyAfterTheFilePress() {
        val b = RowsBed()
        val now = ids(b, pressesPage)
        assertEquals(now.indexOf("presses.file") + 1, now.indexOf("presses.clip"), "directly after the file press")
        assertEquals(before[pressesPage], now.filter { it != "presses.clip" && it != "presses.fileAsked" && it != "presses.fileEnd" }, "every id of before, in the same order")
        assertEquals(1, now.count { it == "presses.clip" })
        val row = clipRow(b)
        assertTrue(row.givesClip, "it gives a clip")
        assertFalse(row.returnsFile, "it returns no file")
        assertTrue(row.enabled)
        assertNotNull(row.label)
        b.crashes.none()
    }

    // ---- 2: the gallery's text and time, made only at a tap ----

    @Test
    fun aTapGivesTheGallerysTextAndTimeAndAReadMakesNothing() {
        val b = RowsBed()
        repeat(10) { clipRow(b) }
        assertNull(said(b), "reads make no clip and say nothing")
        val clip = assertNotNull(clipRow(b).tap.clip(), "a tap gives a clip")
        assertEquals(IphoneGallery.CLIP_TEXT, clip.text)
        assertEquals(IphoneGallery.CLIP_MS, clip.goneAfterMs)
        repeat(10) { clipRow(b) }
        assertEquals("1", saidArgs(b).last(), "the reads before and after made no clip")
        b.crashes.none()
    }

    // ---- 3: each clip is said on the page at once ----

    @Test
    fun eachClipIsToldToTheListenerAndSaidWithTheCount() {
        val b = RowsBed()
        val tap = clipRow(b).tap
        b.calls = 0
        assertNotNull(tap.clip())
        assertTrue(b.calls > 0, "the listener is told of the clip without another tap")
        val first = saidArgs(b)
        assertEquals("1", first.last())
        val callsAfterFirst = b.calls
        assertNotNull(clipRow(b).tap.clip())
        assertTrue(b.calls > callsAfterFirst, "the listener is told of the second clip too")
        val second = saidArgs(b)
        assertEquals("2", second.last())
        assertNotEquals(first, second, "a second clip changes the line")
        b.crashes.none()
    }

    // ---- 4: its press and its file do nothing ----

    @Test
    fun itsPressAndItsFileMakeNoClipAndSayNothing() {
        val b = RowsBed()
        val tap = clipRow(b).tap
        b.calls = 0
        tap.press(emptyMap())
        assertNull(tap.file(emptyMap()), "no file")
        assertEquals(0, b.calls, "nothing told")
        assertNull(said(b), "nothing said")
        assertFalse(b.form.running("presses.clip"), "no run started")
        assertNotNull(clipRow(b).tap.clip())
        assertEquals("1", saidArgs(b).last(), "neither call made a clip")
        b.crashes.none()
    }

    // ---- 5: a tap kept from before the page was left ----

    @Test
    fun aTapKeptFromBeforeThePageWasLeftGivesNothingAndSaysNothing() {
        val b = RowsBed()
        val kept = clipRow(b).tap
        b.screens.gallery(pressesPage + 1)
        assertNull(said(b), "the page read again says nothing")
        assertNull(kept.clip(), "the kept tap gives no clip")
        assertNull(said(b), "the kept tap said nothing")
        assertNotNull(clipRow(b).tap.clip())
        assertEquals("1", saidArgs(b).last(), "the kept tap made no clip")
        b.crashes.none()
    }

    // ---- 6: the other pages ----

    @Test
    fun theOtherPagesKeepTheirIdsAndEveryPageBuilds() {
        val b = RowsBed()
        for (page in 0 until IphoneGallery.PAGES) {
            if (page == pressesPage) continue
            assertEquals(before[page], ids(b, page), "page $page")
        }
        for (l in b.pages()) assertTrue(b.all(l).isNotEmpty(), "${l.screenKey} builds")
        assertNull(b.m.wentWrong.value, "no build faulted")
        b.crashes.none()
    }
}
