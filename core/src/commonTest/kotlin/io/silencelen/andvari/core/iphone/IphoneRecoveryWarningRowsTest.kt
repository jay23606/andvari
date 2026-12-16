package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One call of the warning's two answers: which one, the screen it was asked for, and the tick as handed in (null for keep private). */
private class WarningAsked(val accept: Boolean, val screen: EntryScreen.RecoveryWarning, val understood: Boolean?)

/** The engine's fake, keeping each answer to the warning. */
private class WarningRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<WarningAsked>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun acceptOperatorRecovery(screen: EntryScreen.RecoveryWarning, understood: Boolean): Boolean {
            asked += WarningAsked(true, screen, understood)
            return inner.entry.acceptOperatorRecovery(screen, understood)
        }

        override fun keepRecoveryPrivate(screen: EntryScreen.RecoveryWarning) {
            asked += WarningAsked(false, screen, null)
            inner.entry.keepRecoveryPrivate(screen)
        }
    }
}

/** The iPhone's model and screens over the warning shown before the operator's recovery can be chosen. */
private class WarningBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.RECOVERY_WARNING))
    val api = WarningRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.RecoveryWarning = assertIs(api.snapshot.entry, "the bed: the warning is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** From the warning back to the account's own screen, without reading a list. */
    fun leave(): EntryScreen.CreateAccount {
        screens.actions.back()
        seen()
        return assertIs(api.snapshot.entry, "the bed: the account's screen")
    }

    /** From the account's screen to the warning again, in the same journey. */
    fun review(create: EntryScreen.CreateAccount) {
        faulty.fake.entry.reviewOperatorRecovery(create)
        seen()
        shown()
    }

    /** Back to the first screen, then a new journey by the same invitation, to its warning. */
    fun anotherJourney() {
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openInviteEntry(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        val invite = assertIs<EntryScreen.InviteEntry>(api.snapshot.entry, "the bed: the invitation's screen")
        val family = assertNotNull(faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN), "the bed: the family server")
        val link = faulty.fake.script.invitation(family, "Bo")
        crashes.scope.launch { faulty.fake.entry.submitInvite(invite, link, PayloadSource.SCANNED) }
        seen()
        review(assertIs(api.snapshot.entry, "the bed: the account's screen of the new journey"))
    }

    /** The rows of a warning made with the given parts, under a key of the case's own. */
    fun rowsWith(kind: ServerKind, takeover: Boolean): Pair<EntryScreen.RecoveryWarning, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val label = InstanceLabel("Somewhere", "https://somewhere.example", kind, false)
        val screen = EntryScreen.RecoveryWarning(assertNotNull(on.flow, "the bed: a journey"), OperatorRecoveryWarning(label, takeover))
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        return screen to IphoneEntryRows.recoveryWarning(screens.form, "case", { snap }, screens.actions)
    }

    companion object {
        const val PREFIX = "recoveryWarning."
        const val TITLE = "recoveryWarning.title"
        const val TAKEOVER = "recoveryWarning.takeover"
        const val TAKEOVER_BODY = "recoveryWarning.takeoverBody"
        const val UNDERSTAND = "recoveryWarning.understand"
        const val GAP = "recoveryWarning.gap"
        const val KEEP = "recoveryWarning.keepPrivate"
        const val TURN_ON = "recoveryWarning.turnOn"
    }
}

class IphoneRecoveryWarningRowsTest {
    private fun expectedIds(paragraphs: Int, takeover: Boolean): List<String> =
        listOf("recoveryWarning.mark", WarningBed.TITLE) +
            (if (takeover) listOf(WarningBed.TAKEOVER, WarningBed.TAKEOVER_BODY) else emptyList()) +
            (0 until paragraphs).map { "recoveryWarning.p.$it" } +
            listOf(WarningBed.UNDERSTAND, WarningBed.GAP, WarningBed.KEEP, WarningBed.TURN_ON)

    /** Attack: a row missing, out of order, twice, or in words other than the warning's own. */
    @Test
    fun theLists() {
        val shownBed = WarningBed()
        val shownWarning = shownBed.shown().warning
        assertEquals(expectedIds(shownWarning.paragraphs.size, shownWarning.takeoverTitle != null), shownBed.ids(), "the warning on show")
        shownBed.crashes.none()

        for (kind in listOf(ServerKind.PRIVATE_SERVER, ServerKind.PUBLIC_SERVER)) {
            for (takeover in listOf(false, true)) {
                val b = WarningBed()
                val (screen, list) = b.rowsWith(kind, takeover)
                val w = screen.warning
                val expected = if (kind == ServerKind.PRIVATE_SERVER) 1 else 3
                assertEquals(expected, w.paragraphs.size, "the bed: $kind's paragraphs")
                val ids = b.ids(list)
                assertEquals(expectedIds(expected, takeover), ids, "$kind, takeover $takeover: the ids in order")
                assertEquals(ids.size, ids.toSet().size, "$kind, takeover $takeover: no id twice")
                assertEquals(IphoneSentences.line(w.title).shown(), b.row<IphoneRow.Title>(WarningBed.TITLE, list).text.shown(), "the title")
                if (takeover) {
                    val t = b.row<IphoneRow.Line>(WarningBed.TAKEOVER, list)
                    assertEquals(IphoneSentences.line(assertNotNull(w.takeoverTitle)).shown(), t.text.shown(), "the takeover's title")
                    assertEquals(IphoneLineLook.ERROR, t.look, "the takeover in the error look")
                    assertEquals(IphoneText.of(CopyKey.RECOVERY_KEY_CHANGED_BODY).shown(), b.row<IphoneRow.Line>(WarningBed.TAKEOVER_BODY, list).text.shown(), "the takeover's body")
                }
                w.paragraphs.forEachIndexed { i, p ->
                    assertEquals(IphoneSentences.line(p).shown(), b.row<IphoneRow.Line>("recoveryWarning.p.$i", list).text.shown(), "paragraph $i")
                }
                assertEquals(IphoneText.of(w.understand).shown(), b.row<IphoneRow.Tick>(WarningBed.UNDERSTAND, list).label.shown(), "the tick")
                val keep = b.row<IphoneRow.Press>(WarningBed.KEEP, list)
                assertEquals(IphoneText.of(w.keepPrivate).shown(), keep.label.shown(), "keep private")
                assertEquals(IphonePressStyle.SECOND, keep.style, "keep private is the second press")
                val on = b.row<IphoneRow.Press>(WarningBed.TURN_ON, list)
                assertEquals(IphoneText.of(w.turnOn).shown(), on.label.shown(), "turn on")
                assertEquals(IphonePressStyle.MAIN, on.style, "turn on is the main press")
                b.crashes.none()
            }
        }
    }

    /** Attack: the recovery turned on, or asked at all, while the tick is off. */
    @Test
    fun neverWithoutTheTick() {
        val b = WarningBed()
        val off = b.row<IphoneRow.Press>(WarningBed.TURN_ON)
        assertFalse(off.enabled, "the main press is not enabled with the tick off")
        assertFalse(off.busy, "the main press is never drawn busy")
        off.tap.press(emptyMap())
        off.tap.press(emptyMap())
        b.screens.tick(WarningBed.UNDERSTAND, true)
        val kept = b.row<IphoneRow.Press>(WarningBed.TURN_ON)
        assertTrue(kept.enabled, "the bed: enabled once ticked")
        b.screens.tick(WarningBed.UNDERSTAND, false)
        assertFalse(b.row<IphoneRow.Press>(WarningBed.TURN_ON).enabled, "not enabled once the tick is off again")
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked with the tick off: ${b.api.asked.size}")
        b.shown()
        b.crashes.none()

        val c = WarningBed()
        c.screens.rows
        c.screens.tick(WarningBed.UNDERSTAND, true)
        val ticked = c.row<IphoneRow.Press>(WarningBed.TURN_ON)
        c.screens.tick(WarningBed.UNDERSTAND, false)
        c.holdBusy()
        c.screens.rows
        ticked.tap.press(emptyMap())
        assertTrue(c.api.asked.none { it.accept && it.understood == true }, "never turned on with the tick off while busy")
        assertTrue(c.api.asked.isEmpty(), "nothing asked")
        c.crashes.none()
    }

    /** Attack: the recovery turned on twice or without true, keep private called by the main press, or the reverse. */
    @Test
    fun theTwoPresses() {
        val b = WarningBed()
        val screen = b.shown()
        b.screens.rows
        b.screens.tick(WarningBed.UNDERSTAND, true)
        val on = b.row<IphoneRow.Press>(WarningBed.TURN_ON)
        assertTrue(on.enabled, "enabled with the tick on")
        on.tap.press(emptyMap())
        on.tap.press(emptyMap())
        b.seen()
        val asked = b.api.asked.single()
        assertTrue(asked.accept, "the main press turns the recovery on")
        assertEquals(true, asked.understood, "with the tick handed in as on")
        assertSame(screen, asked.screen, "for the screen at the tap")
        b.crashes.none()

        for (tick in listOf(false, true)) {
            val c = WarningBed()
            val at = c.shown()
            c.screens.rows
            c.screens.tick(WarningBed.UNDERSTAND, tick)
            val keep = c.row<IphoneRow.Press>(WarningBed.KEEP)
            assertTrue(keep.enabled, "tick $tick: keep private enabled")
            keep.tap.press(emptyMap())
            keep.tap.press(emptyMap())
            c.seen()
            val kept = c.api.asked.single()
            assertFalse(kept.accept, "tick $tick: keep private, never the other")
            assertSame(at, kept.screen, "tick $tick: for the screen at the tap")
            c.crashes.none()
        }
    }

    /** Attack: the tick kept when the warning is met again, carried to another journey's warning, or a kept press acting. */
    @Test
    fun theTickDoesNotTravel() {
        val b = WarningBed()
        b.screens.rows
        b.screens.tick(WarningBed.UNDERSTAND, true)
        val kept = b.row<IphoneRow.Press>(WarningBed.TURN_ON)
        assertTrue(kept.enabled, "the bed: ticked")
        val create = b.leave()
        b.screens.rows
        kept.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "a kept press on another screen asks nothing")
        assertSame(create, b.api.snapshot.entry, "the other screen stays on show")
        b.review(create)
        assertFalse(b.row<IphoneRow.Tick>(WarningBed.UNDERSTAND).on, "met again: the tick is off")
        assertFalse(b.row<IphoneRow.Press>(WarningBed.TURN_ON).enabled, "met again: the main press is not enabled")
        kept.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "a kept press on the warning met again asks nothing")
        b.crashes.none()

        val c = WarningBed()
        val first = c.shown()
        c.screens.rows
        c.screens.tick(WarningBed.UNDERSTAND, true)
        val keptOther = c.row<IphoneRow.Press>(WarningBed.TURN_ON)
        c.anotherJourney()
        assertNotSame(first.flow, c.shown().flow, "the bed: another journey")
        assertFalse(c.row<IphoneRow.Tick>(WarningBed.UNDERSTAND).on, "another journey: the tick is off")
        keptOther.tap.press(emptyMap())
        c.seen()
        assertTrue(c.api.asked.isEmpty(), "a kept press on another journey's warning asks nothing")
        c.crashes.none()
    }

    /** Attack: the tick or a press enabled or acting while the engine is busy. */
    @Test
    fun nothingWhileBusy() {
        val b = WarningBed()
        b.screens.rows
        val keptTick = b.row<IphoneRow.Tick>(WarningBed.UNDERSTAND)
        val keptKeep = b.row<IphoneRow.Press>(WarningBed.KEEP)
        b.holdBusy()
        val busy = b.screens.rows
        val tick = b.row<IphoneRow.Tick>(WarningBed.UNDERSTAND, busy)
        val keep = b.row<IphoneRow.Press>(WarningBed.KEEP, busy)
        val on = b.row<IphoneRow.Press>(WarningBed.TURN_ON, busy)
        assertFalse(tick.enabled, "the tick disabled while busy")
        assertFalse(keep.enabled, "keep private disabled while busy")
        assertFalse(on.enabled, "turn on disabled while busy")
        assertFalse(on.busy, "turn on never drawn busy")
        keptTick.tap.tick(true)
        tick.tap.tick(true)
        b.screens.tick(WarningBed.UNDERSTAND, true)
        assertFalse(b.screens.form.ticked(WarningBed.UNDERSTAND), "a tick tap while busy changes nothing")
        assertFalse(b.row<IphoneRow.Tick>(WarningBed.UNDERSTAND).on, "the tick stays off")
        keptKeep.tap.press(emptyMap())
        keep.tap.press(emptyMap())
        on.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        b.crashes.none()

        val c = WarningBed()
        c.screens.rows
        c.screens.tick(WarningBed.UNDERSTAND, true)
        val ticked = c.row<IphoneRow.Press>(WarningBed.TURN_ON)
        c.holdBusy()
        val busyTicked = c.row<IphoneRow.Press>(WarningBed.TURN_ON, c.screens.rows)
        assertFalse(busyTicked.enabled, "ticked: turn on disabled while busy")
        ticked.tap.press(emptyMap())
        busyTicked.tap.press(emptyMap())
        assertTrue(c.api.asked.isEmpty(), "ticked: nothing asked while busy")
        c.crashes.none()
    }

    /** Attack: a way back drawn where the phone draws none, or the system's own refused. */
    @Test
    fun noWayBack() {
        val b = WarningBed()
        val list = b.screens.rows
        assertTrue(b.all(list).none { it is IphoneRow.Back }, "no back row")
        assertFalse(list.backRefused, "the system's own way back is not refused")
        b.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = drawnEntryIds
        val prefixes = drawnEntryPrefixes
        var shownHere = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(keyWithVault(b.screens.form, place, s, l), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.RecoveryWarning::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 1, "the bed: a scene shows the screen: $shownHere")
    }
}
