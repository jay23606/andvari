package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a press gets from a secret input: a secret may be made of spaces only (a master password is sent as typed, as
 * the Android app sends it), so a secret is refused only when it is missing or empty. Every other kind of input is
 * still refused when it is blank. The kind of each input is the one the list built at the tap draws.
 */
class IphoneFormSecretAsTypedTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private val secretKinds = listOf(IphoneInputKind.ONE_TIME_CODE, IphoneInputKind.PASSWORD, IphoneInputKind.NEW_PASSWORD, IphoneInputKind.MASTER_PASSWORD, IphoneInputKind.NEW_MASTER_PASSWORD, IphoneInputKind.NO_LEARN)
    private val plainKinds = listOf(IphoneInputKind.PLAIN, IphoneInputKind.ADDRESS, IphoneInputKind.EMAIL, IphoneInputKind.USERNAME)

    /** A list of the inputs [inputs] (id to kind) and one press "p" that sends [sends]; what each run got goes to [got]. */
    private fun read(b: RowsBed, inputs: List<Pair<String, IphoneInputKind>>, sends: List<String>, got: MutableList<Map<String, String>>): IphoneRowList =
        b.form.list("secret:own", false, false, false) {
            inputs.map { (id, kind) -> b.form.input(id, t(id), kind, false, false, false, !kind.secret, null) } +
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, sends) { typed, run ->
                    got += typed
                    run.done()
                }
        }

    private fun press(b: RowsBed, list: IphoneRowList): IphoneTap = b.row<IphoneRow.Press>(list, "p").tap

    @Test
    fun aSecretOfSpacesOnlyIsSentExactlyAsTyped() {
        for (kind in secretKinds) {
            val b = RowsBed()
            val got = ArrayList<Map<String, String>>()
            val list = read(b, listOf("pw" to kind), listOf("pw"), got)
            press(b, list).press(mapOf("pw" to "   "))
            assertEquals(listOf(mapOf("pw" to "   ")), got.toList(), "$kind: one run with the three spaces")
            assertFalse(b.form.running("p"), "$kind: the run ended")
            b.crashes.none()
        }
    }

    @Test
    fun aFileOfASecretOfSpacesOnlyIsMadeFromTheTextAsTyped() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = b.form.list("secret:file", false, false, false) {
            listOf(
                b.form.input("pw", t("pw"), IphoneInputKind.PASSWORD, false, false, false, false, null),
                b.form.filePress("f", t("f"), IphonePressStyle.MAIN, true, listOf("pw")) { typed ->
                    got += typed
                    IphoneFile(byteArrayOf(1), "f.txt")
                },
            )
        }
        val tap = b.row<IphoneRow.Press>(list, "f").tap
        assertTrue(tap.file(mapOf("pw" to "  ")) != null, "a file is made")
        assertEquals(listOf(mapOf("pw" to "  ")), got.toList())
        assertNull(tap.file(mapOf("pw" to "")), "an empty secret makes no file")
        assertEquals(1, got.size)
    }

    @Test
    fun anEmptyOrMissingSecretRunsNothingAndLeavesNothingBusy() {
        for (kind in secretKinds) {
            val b = RowsBed()
            val got = ArrayList<Map<String, String>>()
            val list = read(b, listOf("pw" to kind), listOf("pw"), got)
            press(b, list).press(mapOf("pw" to ""))
            press(b, list).press(emptyMap())
            press(b, list).press(mapOf("other" to "   "))
            assertTrue(got.isEmpty(), "$kind: nothing runs")
            assertFalse(b.form.running("p"), "$kind: nothing in flight")
            assertFalse(b.row<IphoneRow.Press>(read(b, listOf("pw" to kind), listOf("pw"), got), "p").busy, "$kind: the press is drawn free")
            b.crashes.none()
        }
    }

    @Test
    fun aPlainKindOfSpacesOnlyIsStillRefused() {
        for (kind in plainKinds) {
            val b = RowsBed()
            val got = ArrayList<Map<String, String>>()
            val list = read(b, listOf("i" to kind), listOf("i"), got)
            press(b, list).press(mapOf("i" to "   "))
            press(b, list).press(mapOf("i" to ""))
            assertTrue(got.isEmpty(), "$kind: a blank text runs nothing")
            assertFalse(b.form.running("p"), "$kind: nothing in flight")
            press(b, list).press(mapOf("i" to " a "))
            assertEquals(listOf(mapOf("i" to " a ")), got.toList(), "$kind: a text that is not blank is sent as typed")
        }
    }

    @Test
    fun aPlainInputAndASecretTogetherEachKeepTheirOwnRule() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("name" to IphoneInputKind.PLAIN, "pw" to IphoneInputKind.PASSWORD), listOf("name", "pw"), got)
        press(b, list).press(mapOf("name" to "  ", "pw" to "secret"))
        press(b, list).press(mapOf("name" to "  ", "pw" to "   "))
        press(b, list).press(mapOf("name" to "a", "pw" to ""))
        assertTrue(got.isEmpty(), "a blank plain text or an empty secret runs nothing")
        press(b, list).press(mapOf("name" to " a", "pw" to "   "))
        assertEquals(listOf(mapOf("name" to " a", "pw" to "   ")), got.toList(), "both sent as typed")
    }

    @Test
    fun anIdThatIsNoInputOfTheListIsRefused() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("pw" to IphoneInputKind.PASSWORD), listOf("pw", "ghost"), got)
        press(b, list).press(mapOf("pw" to "   ", "ghost" to "text"))
        press(b, list).press(mapOf("pw" to "secret", "ghost" to "   "))
        assertTrue(got.isEmpty(), "a sent id that no input of the list draws runs nothing")

        val none = ArrayList<Map<String, String>>()
        val bare = read(b, emptyList(), listOf("a"), none)
        press(b, bare).press(mapOf("a" to "text"))
        assertTrue(none.isEmpty(), "a press over a list without the input runs nothing")
        assertFalse(b.form.running("p"), "nothing in flight")
    }

    @Test
    fun theKindIsTheOneTheListBuiltAtTheTapDraws() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        var kind = IphoneInputKind.PASSWORD
        var drawn = true
        val list = b.form.list("secret:kind", false, false, false) {
            (if (drawn) listOf(b.form.input("pw", t("pw"), kind, false, false, false, false, null)) else emptyList()) +
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, listOf("pw")) { typed, run ->
                    got += typed
                    run.done()
                }
        }
        val tap = press(b, list)
        kind = IphoneInputKind.PLAIN
        tap.press(mapOf("pw" to "   "))
        assertTrue(got.isEmpty(), "the list built at the tap draws a plain input: spaces are refused")
        kind = IphoneInputKind.PASSWORD
        drawn = false
        tap.press(mapOf("pw" to "   "))
        assertTrue(got.isEmpty(), "the list built at the tap draws no such input: refused")
        drawn = true
        tap.press(mapOf("pw" to "   "))
        assertEquals(listOf(mapOf("pw" to "   ")), got.toList(), "a secret again: sent as typed")
    }

    @Test
    fun anIdDrawnAsASecretAndAsAPlainInputIsHeldToThePlainRule() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("pw" to IphoneInputKind.PASSWORD, "pw" to IphoneInputKind.PLAIN), listOf("pw"), got)
        press(b, list).press(mapOf("pw" to "   "))
        assertTrue(got.isEmpty(), "spaces are refused")
        press(b, list).press(mapOf("pw" to "x"))
        assertEquals(1, got.size)
    }

    @Test
    fun theSecretIsKeptNowhereByTheFormAfterThePress() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val secret = "   "
        val list = read(b, listOf("pw" to IphoneInputKind.PASSWORD, "name" to IphoneInputKind.PLAIN), listOf("pw", "name"), got)
        val input = b.row<IphoneRow.Input>(list, "pw")
        assertFalse(input.echo, "a secret is not echoed")
        assertNull(input.tap, "a secret hands no text to the form")
        b.form.typed("pw", secret)
        press(b, list).press(mapOf("pw" to secret, "name" to "n"))
        assertEquals(1, got.size, "the press ran")
        assertEquals("", b.form.echoed("pw"), "not echoed")
        assertFalse(b.form.keptTexts.containsKey("pw"), "not kept under its id")
        assertFalse(b.form.keptTexts.values.any { it == secret }, "not kept under another id")
        read(b, listOf("pw" to IphoneInputKind.PASSWORD, "name" to IphoneInputKind.PLAIN), listOf("pw", "name"), got)
        assertEquals("", b.form.echoed("pw"), "not echoed after a new read")
        assertFalse(b.form.keptTexts.values.any { it == secret }, "not kept after a new read")
        assertNull(b.form.said, "nothing is said")
    }
}
