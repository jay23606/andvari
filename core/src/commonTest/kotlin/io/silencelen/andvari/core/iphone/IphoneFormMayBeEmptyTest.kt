package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A press that names, beside its sends, inputs that may be empty: its action gets each of them exactly as typed, the
 * empty text where nothing was typed, and no text of any other input. They never keep the press from running; the
 * inputs it sends still do. Each id must be an input of the list built at the tap, else nothing runs.
 */
class IphoneFormMayBeEmptyTest {
    private val inputsPage = 3

    private fun t(s: String) = IphoneText.Plain(s)

    private val secretKinds = listOf(IphoneInputKind.ONE_TIME_CODE, IphoneInputKind.PASSWORD, IphoneInputKind.NEW_PASSWORD, IphoneInputKind.MASTER_PASSWORD, IphoneInputKind.NEW_MASTER_PASSWORD, IphoneInputKind.NO_LEARN)

    /** A list of [inputs] (id to kind) and one press "p" that sends [sends] and takes [mayBeEmpty]; each run goes to [got]. */
    private fun read(
        b: RowsBed,
        inputs: List<Pair<String, IphoneInputKind>>,
        sends: List<String>,
        mayBeEmpty: List<String>,
        got: MutableList<Map<String, String>>,
    ): IphoneRowList =
        b.form.list("empty:own", false, false, false) {
            inputs.map { (id, kind) -> b.form.input(id, t(id), kind, false, false, false, !kind.secret, null) } +
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, sends, mayBeEmpty) { typed, run ->
                    got += typed
                    run.done()
                }
        }

    private fun press(b: RowsBed, list: IphoneRowList): IphoneTap = b.row<IphoneRow.Press>(list, "p").tap

    // ---- 1: the empty text, or the text as typed ----

    @Test
    fun anInputThatMayBeEmptyGetsTheEmptyTextOrItsTextAsTyped() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("b" to IphoneInputKind.PLAIN), emptyList(), listOf("b"), got)
        val row = b.row<IphoneRow.Press>(list, "p")
        assertEquals(listOf("b"), row.mayBeEmpty)
        assertEquals(emptyList(), row.sends)
        press(b, list).press(mapOf("b" to ""))
        press(b, list).press(mapOf("b" to "  x  "))
        press(b, list).press(mapOf("b" to "   "))
        assertEquals(listOf(mapOf("b" to ""), mapOf("b" to "  x  "), mapOf("b" to "   ")), got.toList())
        assertFalse(b.form.running("p"), "every run ended")
        b.crashes.none()
    }

    @Test
    fun anInputThatMayBeEmptyWithNoEntryAtAllStopsTheRun() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("b" to IphoneInputKind.PLAIN), emptyList(), listOf("b"), got)
        press(b, list).press(emptyMap())
        press(b, list).press(mapOf("other" to "x"))
        assertTrue(got.isEmpty(), "the action is not called")
        assertFalse(b.form.running("p"), "nothing in flight")
        press(b, list).press(mapOf("b" to ""))
        assertEquals(listOf(mapOf("b" to "")), got.toList())
        b.crashes.none()
    }

    @Test
    fun aTapOfAnOlderListRunsNothingWhereTheNewerListNamesAnotherInput() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        var wider = false
        val list = b.form.list("empty:wider", false, false, false) {
            listOf(
                b.form.input("a", t("a"), IphoneInputKind.PLAIN, false, false, false, true, null),
                b.form.input("b", t("b"), IphoneInputKind.PLAIN, false, false, false, true, null),
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, listOf("a"), if (wider) listOf("b") else emptyList()) { typed, run ->
                    got += typed
                    run.done()
                },
            )
        }
        val first = press(b, list)
        wider = true
        val second = press(b, list)
        first.press(mapOf("a" to "x"))
        assertTrue(got.isEmpty(), "the first list's row, pressed with an entry for a only, runs nothing")
        assertFalse(b.form.running("p"), "nothing in flight")
        second.press(mapOf("a" to "x", "b" to ""))
        assertEquals(listOf(mapOf("a" to "x", "b" to "")), got.toList())
        b.crashes.none()
    }

    // ---- 2: the inputs it sends are still asked for ----

    @Test
    fun theInputsItSendsStillHoldThePressBack() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("a" to IphoneInputKind.PLAIN, "b" to IphoneInputKind.PLAIN), listOf("a"), listOf("b"), got)
        press(b, list).press(mapOf("b" to "x"))
        press(b, list).press(mapOf("a" to "", "b" to "x"))
        press(b, list).press(mapOf("a" to "  ", "b" to "x"))
        assertTrue(got.isEmpty(), "a blank or missing sent input runs nothing")
        assertFalse(b.form.running("p"), "nothing in flight")
        press(b, list).press(mapOf("a" to "1", "b" to ""))
        assertEquals(listOf(mapOf("a" to "1", "b" to "")), got.toList())
    }

    // ---- 3: an id that is no input of the list; an id in both lists ----

    @Test
    fun anIdThatIsNoInputOfTheListRunsNothing() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val ghost = read(b, listOf("a" to IphoneInputKind.PLAIN), emptyList(), listOf("ghost"), got)
        press(b, ghost).press(mapOf("a" to "x", "ghost" to "y"))
        press(b, ghost).press(emptyMap())
        val both = read(b, listOf("a" to IphoneInputKind.PLAIN), listOf("a"), listOf("ghost"), got)
        press(b, both).press(mapOf("a" to "x", "ghost" to "y"))
        press(b, both).press(mapOf("a" to "x"))
        assertTrue(got.isEmpty(), "the action is not called")
        assertFalse(b.form.running("p"), "nothing in flight")
        b.crashes.none()
    }

    @Test
    fun theIdIsLookedForInTheListBuiltAtTheTap() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        var drawn = true
        val list = b.form.list("empty:drawn", false, false, false) {
            (if (drawn) listOf(b.form.input("b", t("b"), IphoneInputKind.PLAIN, false, false, false, true, null)) else emptyList()) +
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList(), listOf("b")) { typed, run ->
                    got += typed
                    run.done()
                }
        }
        val tap = press(b, list)
        drawn = false
        tap.press(mapOf("b" to "x"))
        assertTrue(got.isEmpty(), "the list built at the tap draws no such input")
        drawn = true
        tap.press(mapOf("b" to "x"))
        assertEquals(listOf(mapOf("b" to "x")), got.toList())
    }

    @Test
    fun anIdInBothListsIsAskedForAsASentOne() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val list = read(b, listOf("a" to IphoneInputKind.PLAIN), listOf("a"), listOf("a"), got)
        press(b, list).press(emptyMap())
        press(b, list).press(mapOf("a" to ""))
        press(b, list).press(mapOf("a" to " "))
        assertTrue(got.isEmpty(), "a blank or missing text runs nothing")
        press(b, list).press(mapOf("a" to " x"))
        assertEquals(listOf(mapOf("a" to " x")), got.toList())
    }

    // ---- 4: exactly the ids of the two lists ----

    @Test
    fun theActionGetsExactlyTheIdsOfTheTwoLists() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val inputs = listOf("a", "b", "c", "d").map { it to IphoneInputKind.PLAIN }
        val list = read(b, inputs, listOf("a"), listOf("b"), got)
        press(b, list).press(mapOf("a" to "1", "b" to "2", "c" to "3", "d" to "4", "z" to "5"))
        press(b, list).press(mapOf("a" to "1", "b" to "", "c" to "3", "d" to "4", "z" to "5"))
        assertEquals(listOf(mapOf("a" to "1", "b" to "2"), mapOf("a" to "1", "b" to "")), got.toList())
        for (one in got) assertEquals(setOf("a", "b"), one.keys)
    }

    // ---- 5: a hidden input that may be empty ----

    @Test
    fun aHiddenInputThatMayBeEmptyPassesEmptyOrAsTyped() {
        for (kind in secretKinds) {
            val b = RowsBed()
            val got = ArrayList<Map<String, String>>()
            val list = read(b, listOf("pw" to kind), emptyList(), listOf("pw"), got)
            press(b, list).press(mapOf("pw" to ""))
            press(b, list).press(mapOf("pw" to "   "))
            assertEquals(listOf(mapOf("pw" to ""), mapOf("pw" to "   ")), got.toList(), "$kind")
            assertFalse(b.form.running("p"), "$kind: every run ended")
            b.crashes.none()
        }
    }

    // ---- 6: every older press takes none and runs as before ----

    @Test
    fun everyOlderPressOfTheGalleryTakesNoneThatMayBeEmpty() {
        val b = RowsBed()
        val presses = b.pages().flatMap { b.all(it) }.filterIsInstance<IphoneRow.Press>()
        assertTrue(presses.size > 1, "the gallery draws presses")
        for (p in presses) {
            val want = if (p.id == "inputs.empty.send") listOf("inputs.empty.a") else emptyList()
            assertEquals(want, p.mayBeEmpty, p.id)
            assertEquals(want, p.tap.mayBeEmpty, p.id)
        }
    }

    @Test
    fun anOlderPressAndAFilePressRunAsBefore() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val files = ArrayList<Map<String, String>>()
        val list = b.form.list("empty:older", false, false, false) {
            listOf(
                b.form.input("a", t("a"), IphoneInputKind.PLAIN, false, false, false, true, null),
                b.form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, listOf("a")) { typed, run ->
                    got += typed
                    run.done()
                },
                b.form.filePress("f", t("f"), IphonePressStyle.MAIN, true, listOf("a")) { typed ->
                    files += typed
                    IphoneFile(byteArrayOf(1), "f.txt")
                },
            )
        }
        val p = b.row<IphoneRow.Press>(list, "p")
        val f = b.row<IphoneRow.Press>(list, "f")
        assertEquals(emptyList(), p.mayBeEmpty)
        assertEquals(emptyList(), f.mayBeEmpty)
        assertEquals(emptyList(), f.tap.mayBeEmpty)
        p.tap.press(mapOf("a" to "  ", "b" to "x"))
        p.tap.press(emptyMap())
        assertNull(f.tap.file(mapOf("a" to "")), "an empty sent input makes no file")
        assertTrue(got.isEmpty() && files.isEmpty(), "nothing runs")
        p.tap.press(mapOf("a" to " x", "b" to "y"))
        assertTrue(f.tap.file(mapOf("a" to " x", "b" to "y")) != null, "a file is made")
        assertEquals(listOf(mapOf("a" to " x")), got.toList())
        assertEquals(listOf(mapOf("a" to " x")), files.toList())
    }

    // ---- 7: the gallery ----

    @Test
    fun theGalleryDrawsTheThreeRowsOnceInTheirPlace() {
        val b = RowsBed()
        val ids = b.all(b.screens.gallery(inputsPage)).map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no id twice")
        val at = ids.indexOf("inputs.start")
        assertEquals(listOf("inputs.start", "inputs.gap.empty", "inputs.empty.a", "inputs.empty.send", "inputs.gap.lines"), ids.subList(at, at + 5))
        for (other in b.pages().filterIndexed { n, _ -> n != inputsPage }) {
            val there = b.all(other).map { it.id }
            assertFalse(there.any { it == "inputs.gap.empty" || it == "inputs.empty.a" || it == "inputs.empty.send" }, "only on the inputs' page")
        }
        val input = b.row<IphoneRow.Input>(b.screens.gallery(inputsPage), "inputs.empty.a")
        assertEquals(IphoneInputKind.PLAIN, input.kind)
        assertFalse(input.echo, "not echoed")
        assertNull(input.start, "no start")
        val send = b.row<IphoneRow.Press>(b.screens.gallery(inputsPage), "inputs.empty.send")
        assertEquals(listOf("inputs.start"), send.sends)
        assertEquals(listOf("inputs.empty.a"), send.mayBeEmpty)
        assertTrue(send.enabled, "enabled")
    }

    @Test
    fun theGallerysPressRunsWithNothingTypedIntoTheInputThatMayBeEmpty() {
        val b = RowsBed()
        val tap = b.row<IphoneRow.Press>(b.screens.gallery(inputsPage), "inputs.empty.send").tap
        tap.press(mapOf("inputs.empty.a" to "x"))
        assertNull(b.form.said, "nothing runs while the sent input is missing")
        tap.press(mapOf("inputs.start" to "s", "inputs.empty.a" to "", "inputs.three.a" to "y"))
        val said = b.row<IphoneRow.Line>(b.screens.gallery(inputsPage), "inputs.said")
        assertEquals(listOf("inputs.empty.a inputs.start"), assertIs<IphoneText.Plain>(said.text).text.split(IphoneGallery.PARTS).drop(1))
        b.crashes.none()
    }
}
