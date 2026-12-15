package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A one-time code as one row: the code, the seconds it has left of its period, and its copy press, held by the row and
 * offered and reached as a field's presses are. Every other code row has none of these.
 */
class IphoneOneTimeCodeRowTest {
    private fun t(s: String) = IphoneText.Plain(s)

    /** Counts the texts the clip press made. */
    private class Counts {
        var clips = 0
    }

    private fun clip(f: IphoneForm, c: Counts, id: String = "c.clip", enabled: Boolean = true): IphoneRow.Press =
        f.clipPress(id, t("clip"), null, IphonePressStyle.QUIET, enabled, { 20_000L }) {
            c.clips++
            HELD
        }

    private fun plain(f: IphoneForm, id: String = "c.plain"): IphoneRow.Press =
        f.press(id, t("plain"), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run -> run.done() }

    /** Attack: the row drops the seconds or the period, writes the seconds another way, or draws the code small or numbered. */
    @Test
    fun theRowCarriesTheCodeItsSecondsItsPeriodAndItsPress() {
        val b = RowsBed()
        val c = Counts()
        val press = clip(b.form, c)
        val r = b.form.oneTimeCode("c", t("label"), listOf("733", "587"), 28, 30, press, false)
        assertTrue(r.oneTime, "a one-time code")
        assertEquals(listOf("733", "587"), r.groups)
        assertEquals("label", r.label.shown())
        assertTrue(r.large, "large")
        assertFalse(r.numbered, "not numbered")
        assertEquals(28, r.secondsLeft)
        assertEquals(30, r.periodSeconds)
        assertEquals("28s", assertIs<IphoneText.Plain>(r.seconds).text, "the seconds as the page has always written them")
        val spoken = assertIs<IphoneText.Ph>(r.secondsSpoken, "the seconds as a screen reader says them")
        assertEquals(IphonePlaceholder.DEVICE_LINK_TIME_LEFT, spoken.placeholder, "the existing words of the time left")
        assertEquals("28 seconds left", spoken.shown())
        assertSame(press, r.clipPress, "the row holds its press")
        assertFalse(r.clipDone)
        val last = b.form.oneTimeCode("c", t("label"), listOf("733"), 1, 30, press, true)
        assertTrue(last.clipDone, "done where the copy was made")
        assertEquals(IphonePlaceholder.DEVICE_LINK_TIME_LEFT_ONE, assertIs<IphoneText.Ph>(last.secondsSpoken).placeholder, "one second, said as one")
        assertEquals("1 second left", assertNotNull(last.secondsSpoken).shown())
        assertEquals("1s", assertNotNull(last.seconds).shown())
        assertEquals(0, c.clips, "the clip text is not made by building the row")
        b.crashes.none()
    }

    /** Attack: the maker takes a press that gives no clip as the copy press. */
    @Test
    fun theMakerRefusesAPlainPressAsTheCopyPress() {
        val b = RowsBed()
        assertFailsWith<IllegalArgumentException>("a plain press") { b.form.oneTimeCode("c", t("label"), listOf("733"), 5, 30, plain(b.form), false) }
        assertFailsWith<IllegalArgumentException>("a plain press, done") { b.form.oneTimeCode("c", t("label"), listOf("733"), 5, 30, plain(b.form), true) }
    }

    /** Attack: a code row of another kind (a kit, a link code, an account ID) gains seconds, a press or the one-time flag. */
    @Test
    fun everyOtherCodeRowHasNoSecondsAndNoPress() {
        val r = IphoneRow.Code("k", t("label"), listOf("ABCD", "EFGH"), true, false)
        assertFalse(r.oneTime)
        assertEquals(0, r.secondsLeft)
        assertEquals(0, r.periodSeconds)
        assertNull(r.seconds)
        assertNull(r.secondsSpoken)
        assertNull(r.clipPress)
        assertFalse(r.clipDone)
        val b = RowsBed()
        val gallery = b.pages().flatMap { b.all(it) }.filterIsInstance<IphoneRow.Code>()
        assertTrue(gallery.isNotEmpty(), "the bed: the gallery's code rows")
        for (g in gallery) {
            assertFalse(g.oneTime, "${g.id}: not one-time")
            assertNull(g.clipPress, "${g.id}: no press")
            assertNull(g.seconds, "${g.id}: no seconds")
        }
        b.crashes.none()
    }

    /** Attack: the press inside the row is not walked, walked before the row, or not offered, so a tap gives no clip. */
    @Test
    fun thePressInsideTheRowIsWalkedAfterItAndReachedOnceThroughTheForm() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val l = f.list("code:taps", false, false, false) { listOf(f.oneTimeCode("c", t("label"), listOf("733"), 9, 30, clip(f, c), false)) }
        assertEquals(listOf("c", "c.clip"), b.all(l).map { it.id }, "the row, then its press")
        val made = assertNotNull(b.row<IphoneRow.Press>(l, "c.clip").tap.clip(), "the press gives its text at the tap")
        assertEquals(HELD, made.text)
        assertEquals(1, c.clips, "the clip text was made once")
        val bare = f.list("code:taps", false, false, false) { listOf(IphoneRow.Code("k", t("label"), listOf("733"), false, true)) }
        assertEquals(listOf("k"), b.all(bare).map { it.id }, "a code with no press offers no press")
        b.crashes.none()
    }

    /** Attack: a press that is not enabled takes a tap because it stands inside a code row. */
    @Test
    fun anInnerPressThatIsNotEnabledGivesNoClip() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val l = f.list("code:off", false, false, false) { listOf(f.oneTimeCode("c", t("label"), listOf("733"), 9, 30, clip(f, c, enabled = false), false)) }
        assertNull(b.row<IphoneRow.Press>(l, "c.clip").tap.clip())
        assertEquals(0, c.clips, "no clip text made")
        b.crashes.none()
    }

    /** Attack: one press drawn inside two code rows of one id is offered, so a tap there may act for the other. */
    @Test
    fun twoCodesOfOneIdWithOnePressIdOfferNeither() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val twice = f.list("code:twice", false, false, false) {
            listOf(
                f.oneTimeCode("c", t("label"), listOf("733"), 9, 30, clip(f, c), false),
                f.oneTimeCode("c", t("label"), listOf("733"), 9, 30, clip(f, c), false),
            )
        }
        val inside = b.all(twice).filter { it.id == "c.clip" }
        assertEquals(2, inside.size, "the bed: the press is drawn twice")
        for (p in inside) assertNull(assertIs<IphoneRow.Press>(p).tap.clip(), "neither is offered")
        assertEquals(0, c.clips, "no clip text made")
        b.crashes.none()
    }

    private companion object {
        const val HELD = "held-word-n11"
    }
}
