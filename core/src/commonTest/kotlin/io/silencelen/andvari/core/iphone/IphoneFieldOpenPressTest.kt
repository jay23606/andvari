package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A field row's third kind of press, the one that opens the address the row shows: held only by a plain field, never
 * beside an eye, reached through the form at its own place, and refused where it is no press that opens an address.
 */
class IphoneFieldOpenPressTest {
    private fun t(s: String) = IphoneText.Plain(s)

    /** Counts the addresses the open press made and the texts the clip press made. */
    private class Counts {
        var opens = 0
        var clips = 0
    }

    private fun openPress(f: IphoneForm, c: Counts, id: String = "f.open", enabled: Boolean = true, address: String = SITE): IphoneRow.Press =
        f.addressPress(id, t("open"), null, IphonePressStyle.QUIET, enabled) {
            c.opens++
            address
        }

    private fun clip(f: IphoneForm, c: Counts, id: String = "f.clip"): IphoneRow.Press =
        f.clipPress(id, t("clip"), null, IphonePressStyle.QUIET, true, { 20_000L }) {
            c.clips++
            SITE
        }

    /** Attack: an open press that is no press that opens an address, or one that gives a clip, taken as the open press. */
    @Test
    fun theMakerRefusesAPressThatOpensNoAddressAsTheOpenPress() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val plain = f.press("p.plain", t("plain"), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run -> run.done() }
        assertFailsWith<IllegalArgumentException>("a plain press as the open press") { f.field("p", t("label"), t("value"), true, null, false, plain) }
        assertFailsWith<IllegalArgumentException>("a clip press as the open press") { f.field("p", t("label"), t("value"), true, null, false, clip(f, c)) }
        val r = f.field("p", t("label"), t(SITE), true, clip(f, c), false, openPress(f, c))
        assertEquals("f.open", r.openPress?.id)
        assertEquals("f.clip", r.clipPress?.id)
        assertNull(r.eyePress)
        assertNull(f.field("q", t("label"), t("value"), true).openPress, "a field without one holds none")
        assertEquals(0, c.opens + c.clips, "building makes no address and no clip")
    }

    /** Attack: the open press is not reached, reached twice, out of its place, or runs the copy. */
    @Test
    fun theOpenPressIsReachedOnceAtItsPlaceBetweenTheRowAndItsCopy() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val l = f.list("field:open", false, false, false) {
            listOf(f.field("f", t("label"), t(SITE), true, clip(f, c), false, openPress(f, c)))
        }
        assertEquals(listOf("f", "f.open", "f.clip"), b.all(l).map { it.id }, "the row, then its open press, then its copy")
        assertEquals(SITE, b.row<IphoneRow.Press>(l, "f.open").tap.address(), "the address at the tap")
        assertEquals(1, c.opens, "made once")
        assertEquals(0, c.clips, "the open press made no clip")
        assertNull(b.row<IphoneRow.Press>(l, "f.open").tap.clip(), "the open press gives no clip")
        assertEquals(SITE, assertNotNull(b.row<IphoneRow.Press>(l, "f.clip").tap.clip()).text)
        assertNull(b.row<IphoneRow.Press>(l, "f.clip").tap.address(), "the copy opens nothing")
        b.crashes.none()
    }

    /** Attack: a disabled open press, or one whose maker answers an address the rule does not give back as it is, hands one out. */
    @Test
    fun aDisabledOrAnUnruledOpenPressHandsOutNothing() {
        val b = RowsBed()
        val f = b.form
        val c = Counts()
        val off = f.list("field:off", false, false, false) {
            listOf(f.field("f", t("label"), t(SITE), true, null, false, openPress(f, c, enabled = false)))
        }
        assertNull(b.row<IphoneRow.Press>(off, "f.open").tap.address(), "disabled")
        val bad = f.list("field:bad", false, false, false) {
            listOf(f.field("g", t("label"), t("x"), true, null, false, openPress(f, c, id = "g.open", address = "https://name@bank.example")))
        }
        assertNull(b.row<IphoneRow.Press>(bad, "g.open").tap.address(), "a user before the host is never handed out")
        b.crashes.none()
    }

    private companion object {
        const val SITE = "https://bank.example/sign-in"
    }
}
