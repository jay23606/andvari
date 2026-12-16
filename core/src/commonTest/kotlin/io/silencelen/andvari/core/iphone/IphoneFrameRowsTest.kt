package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lines that stand above every screen, drawn in front of each screen's own rows: what was said on the screen on
 * show, the update notice, a contained fault with its close, in the order the phone stacks them, over the built screens
 * and the not-drawn line alike, each close acting only on what it was drawn for.
 */
class IphoneFrameRowsTest {
    private fun ids(b: RowsBed, l: IphoneRowList): List<String> = b.all(l).map { it.id }

    private fun frameIds(b: RowsBed, l: IphoneRowList): List<String> = ids(b, l).filter { it.startsWith("frame.") }

    /** The close of the contained fault's line in [l]. */
    private fun faultClose(b: RowsBed, l: IphoneRowList): IphoneRow.Press =
        b.all(l).filterIsInstance<IphoneRow.Press>().single { it.id.startsWith("frame.wentWrong") }

    /** How many lines of [l] say [p]. */
    private fun linesOf(b: RowsBed, l: IphoneRowList, p: IphonePlaceholder): Int =
        b.all(l).count { it is IphoneRow.Line && (it.text as? IphoneText.Ph)?.placeholder == p }

    /** Attack: a line said on one screen is not drawn there, or follows the person onto the next screen. */
    @Test
    fun aLineSaidOnOneScreenStandsInFrontOfThatScreenOnly() {
        val b = RowsBed(FakeScene.SIGN_IN_CHOICE)
        val choice = assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry, "the bed: the sign-in choice is on show")
        b.m.say(ModelLine.LOCK_OVERTOOK)
        assertNotNull(b.m.saidOn(b.api.snapshot), "the bed: said on this screen")
        val here = b.screens.rows
        val first = assertIs<IphoneRow.Line>(here.rows.first(), "the said line stands first: ${ids(b, here)}")
        assertEquals("frame.said", first.id)
        assertEquals(IphonePlaceholder.LOCK_OVERTOOK, assertIs<IphoneText.Ph>(first.text).placeholder, "the line that was said")
        assertEquals(1, linesOf(b, here, IphonePlaceholder.LOCK_OVERTOOK), "said once")
        assertEquals("signInChoice.mark", here.rows[1].id, "then the screen's own rows")

        // The engine moves on with the model's line still held: it was said on the screen before.
        b.api.entry.openForgot(choice)
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the forgotten password is on show")
        assertNotNull(b.m.said.value, "the bed: the model still holds the line")
        val next = b.screens.rows
        assertEquals(0, linesOf(b, next, IphonePlaceholder.LOCK_OVERTOOK), "not in front of the next screen: ${ids(b, next)}")
        assertTrue(frameIds(b, next).isEmpty(), "nothing above the next screen: ${ids(b, next)}")
        assertEquals("forgot.mark", next.rows.first().id)
        b.crashes.none()
    }

    /** Attack: the fault's line stands twice (said in place and above), or its close leaves one of them behind. */
    @Test
    fun theFaultsLineStandsOnceAndItsCloseTakesItAway() {
        val b = RowsBed(FakeScene.SIGN_IN_CHOICE)
        b.m.fault(null)
        b.m.say(ModelLine.WENT_WRONG)
        assertEquals(ModelLine.WENT_WRONG, b.m.wentWrong.value?.line, "the bed: the fault is held above")
        assertEquals(ModelLine.WENT_WRONG, b.m.saidOn(b.api.snapshot)?.words?.own, "the bed: and the same line is said here")
        val l = b.screens.rows
        assertEquals(1, linesOf(b, l, IphonePlaceholder.WENT_WRONG), "once, never twice: ${ids(b, l)}")
        val close = faultClose(b, l)
        assertTrue(close.enabled, "the close can be pressed")
        assertEquals(IphonePlaceholder.DISMISS, assertIs<IphoneText.Ph>(close.label).placeholder, "the close says so")
        close.tap.press(emptyMap())
        assertNull(b.m.wentWrong.value, "the close dismissed the fault")
        val after = b.screens.rows
        assertEquals(0, linesOf(b, after, IphonePlaceholder.WENT_WRONG), "nothing of it is left: ${ids(b, after)}")
        assertTrue(frameIds(b, after).isEmpty(), "no frame row is left: ${ids(b, after)}")
        b.crashes.none()
    }

    /** Attack: a close read for one fault dismisses another that took its place before the tap. */
    @Test
    fun aCloseReadForOneFaultLeavesTheNextOne() {
        val b = RowsBed(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: a vault is open")
        b.m.fault(null)
        assertEquals(ModelLine.WENT_WRONG, b.m.wentWrong.value?.line, "the bed: the general line")
        val kept = faultClose(b, b.screens.rows)
        b.m.fault("v1")
        val now = assertNotNull(b.m.wentWrong.value, "the bed: a fault is held")
        assertEquals(ModelLine.VAULT_WENT_WRONG, now.line, "the bed: the vault's line took its place")
        kept.tap.press(emptyMap())
        assertEquals(now, b.m.wentWrong.value, "the close read for the first fault leaves the second")
        // The close read now is the second's own, and dismisses it.
        faultClose(b, b.screens.rows).tap.press(emptyMap())
        assertNull(b.m.wentWrong.value, "the second's own close dismisses it")
        b.crashes.none()
    }

    /** Attack: a screen not drawn yet shows its one line without the lines above every screen. */
    @Test
    fun theNotDrawnListCarriesTheFrameToo() {
        val b = RowsBed(FakeScene.KIT_CONFIRM)
        val place = b.m.placeOf(b.api.snapshot)
        val screen = assertNotNull(place.screen, "the bed: a place with a screen")
        b.m.fault(null)
        val l = IphoneScreenRows.notDrawn(
            b.screens.form, place,
            { own -> IphoneFrameRows.inFront(b.screens.form, b.m, { b.api.snapshot }, b.screens.actions, own) },
            IphoneScreenRows.keyOf(b.screens.form, place, b.api.snapshot),
        )
        assertEquals(IphoneScreenRows.keyOf(b.screens.form, place, b.api.snapshot), l.screenKey, "the screen's key")
        assertEquals("frame.wentWrong", l.rows.first().id, "the fault's line first: ${ids(b, l)}")
        assertEquals(1, linesOf(b, l, IphonePlaceholder.WENT_WRONG), "the fault's line: ${ids(b, l)}")
        val last = assertIs<IphoneRow.Line>(l.rows.last(), "the not-drawn line last")
        assertEquals("notDrawn." + screen.simpleName, last.id)
        b.crashes.none()
    }

    /** Attack: a frame row after the screen's own, out of the phone's order, or under an id a built screen uses. */
    @Test
    fun theFrameStandsFirstInThePhonesOrderUnderItsOwnIds() {
        for (scene in listOf(FakeScene.SIGN_IN_CHOICE, FakeScene.FORGOT)) {
            val b = RowsBed(scene)
            val own = ids(b, b.screens.rows)
            assertTrue(own.isNotEmpty() && own.none { it.startsWith("frame.") }, "$scene, the bed: nothing above it yet: $own")
            b.m.fault(null)
            b.m.say(ModelLine.LOCK_OVERTOOK)
            val all = ids(b, b.screens.rows)
            val frame = all.take(all.size - own.size)
            assertEquals(own, all.drop(frame.size), "$scene: the screen's own rows follow, as they were")
            assertEquals(3, frame.size, "$scene: the fault, its close, the said line: $all")
            assertEquals("frame.wentWrong", frame[0], "$scene: the fault above the screen first")
            assertTrue(frame[1].startsWith("frame.wentWrong.dismiss"), "$scene: then its close: $frame")
            assertEquals("frame.said", frame[2], "$scene: then the line said on the screen")
            assertTrue(frame.none { it in own }, "$scene: no frame id is the screen's: $all")
            assertEquals(all.size, all.toSet().size, "$scene: no two rows share an id: $all")
            b.crashes.none()
        }

        val b = updateRequired()
        b.m.fault(null)
        val all = ids(b, b.screens.rows)
        assertEquals(listOf("frame.update", "frame.wentWrong"), all.take(2), "the update notice, then the fault: $all")
        assertTrue(all[2].startsWith("frame.wentWrong.dismiss"), "the fault's close: $all")
        assertEquals("frame.said", all[3], "then the line said on the screen: $all")
        assertTrue(all.drop(4).none { it.startsWith("frame.") }, "then the screen's own: $all")
        b.crashes.none()
    }

    /** A vault open on a server that has said this build is too old: the update notice is due, and its answer was said. */
    private fun updateRequired(): RowsBed = RowsBed(FakeScene.VAULTS).also { b ->
        val server = assertNotNull(b.api.fake.script.server(assertNotNull(b.api.snapshot.instance).label.origin))
        server.tooNewForThisBuild = true
        b.m.run({ vaults.createVault("Trips") })
        assertTrue(assertNotNull(b.api.snapshot.instance).updateRequired, "the bed: the instance says so")
        assertTrue(b.m.updateNoticeOn(b.api.snapshot), "the bed: the notice is due")
        assertNotNull(b.m.saidOn(b.api.snapshot), "the bed: the answer is said here")
    }

    /** Attack: the update notice stands where the model does not put it, on an entry screen, or not where it does. */
    @Test
    fun theUpdateNoticeStandsOnlyWhereTheModelPutsIt() {
        val b = updateRequired()
        val l = b.screens.rows
        assertEquals(1, ids(b, l).count { it == "frame.update" }, "above the open vault: ${ids(b, l)}")
        assertEquals(1, linesOf(b, l, IphonePlaceholder.UPDATE_REQUIRED), "in its own words")
        b.m.act { lock() }
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        assertTrue(b.m.updateNoticeOn(b.api.snapshot), "the bed: due on the lock screen")
        assertEquals(1, ids(b, b.screens.rows).count { it == "frame.update" }, "on the lock screen")

        var entries = 0
        for (scene in FakeScene.entries) {
            val each = RowsBed(scene)
            val s = each.api.snapshot
            val shown = "frame.update" in ids(each, each.screens.rows)
            assertEquals(each.m.updateNoticeOn(s), shown, "$scene: only where the model puts it")
            if (s.phase == AppPhase.ENTRY) {
                entries++
                assertFalse(shown, "$scene: never on an entry screen")
            }
            each.crashes.none()
        }
        assertTrue(entries > 0, "the bed: entry screens were seen")
    }

    /** Attack: a close read on one screen dismisses the fault after the screen moved on. */
    @Test
    fun aFramePressDoesNothingOnceTheScreenMoved() {
        val b = RowsBed(FakeScene.SIGN_IN_CHOICE)
        val choice = assertIs<EntryScreen.SignInChoice>(b.api.snapshot.entry)
        b.m.fault(null)
        val kept = faultClose(b, b.screens.rows)
        b.api.entry.openForgot(choice)
        assertIs<EntryScreen.Forgot>(b.api.snapshot.entry, "the bed: the screen moved")
        val held = assertNotNull(b.m.wentWrong.value, "the bed: the fault is still held")
        kept.tap.press(emptyMap())
        assertEquals(held, b.m.wentWrong.value, "the close read on the screen before does nothing")
        // The screen on show draws the fault with its own close.
        assertEquals(1, linesOf(b, b.screens.rows, IphonePlaceholder.WENT_WRONG), "the fault stands above the new screen")
        b.crashes.none()
    }
}
