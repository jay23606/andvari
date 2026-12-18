package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One request for the new master password: the screen it was asked for and the text handed in. */
private class ReplaceAsked(val screen: EntryScreen.ReplacePassword, val typed: String)

/** The engine's fake, keeping each request for the new master password and each start over; it may hold the call open, answer in the fake's place, or fail. */
private class ReplaceRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<ReplaceAsked>()
    var startedOver = 0
    var hold: CompletableDeferred<Unit>? = null
    var reply: ReplacePasswordResult? = null
    var fault = false

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun chooseReplacementPassword(screen: EntryScreen.ReplacePassword, password: String): ReplacePasswordResult {
            asked += ReplaceAsked(screen, password)
            hold?.await()
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.entry.chooseReplacementPassword(screen, password)
        }

        override fun startOver() {
            startedOver++
            inner.entry.startOver()
        }
    }
}

/** The iPhone's model and screens over the screen that sets a new master password after a recovery. */
private class ReplaceBed(scene: FakeScene = FakeScene.REPLACE_PASSWORD) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = ReplaceRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun shown(): EntryScreen.ReplacePassword = assertIs(api.snapshot.entry, "the bed: the new master password's screen is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The rows of the shown screen under a snapshot that is [busy] or not, under the list's key. */
    fun made(busy: Boolean): IphoneRowList {
        val s = api.snapshot
        val key = screens.rows.screenKey
        val snap = AppSnapshot(AppPhase.ENTRY, shown(), null, null, s.instance, s.oldData, busy)
        return IphoneEntryRows.replacePassword(screens.form, key, { snap }, screens.actions)
    }

    /** What Swift hands at the main press: the two passwords as typed. */
    fun typed(first: String, second: String): Map<String, String> = mapOf(NEW to first, AGAIN to second)

    companion object {
        const val PREFIX = "replacePassword."
        const val TITLE = "replacePassword.title"
        const val INSTANCE = "replacePassword.instance"
        const val ORIGIN = "replacePassword.origin"
        const val SELF_NAMED = "replacePassword.selfNamed"
        const val NEW = "replacePassword.new"
        const val AGAIN = "replacePassword.again"
        const val GAP = "replacePassword.gap"
        const val CONTINUE = "replacePassword.continue"
        const val START_OVER = "replacePassword.startOver"
    }
}

/**
 * The screen that sets a new master password after a recovery, drawn as rows: the account's address, the server, the
 * new master password twice, and the two presses; the main press asking once with the password as typed, never with
 * two that differ, and letting both go at every answer.
 */
class IphoneReplacePasswordRowsTest {
    private val typedNew = "  correct horse  "
    private val marker = "correct horse"
    private val scenes = listOf(FakeScene.REPLACE_PASSWORD, FakeScene.REPLACE_PASSWORD_AFTER_HELP)

    private fun expectedIds(screen: EntryScreen.ReplacePassword): List<String> {
        val ids = arrayListOf("replacePassword.mark", ReplaceBed.TITLE)
        if (screen.instance.name.isNotEmpty()) ids += ReplaceBed.INSTANCE
        ids += ReplaceBed.ORIGIN
        if (screen.instance.selfNamed) ids += ReplaceBed.SELF_NAMED
        ids += listOf(ReplaceBed.NEW, ReplaceBed.AGAIN, ReplaceBed.GAP, ReplaceBed.CONTINUE, ReplaceBed.START_OVER)
        return ids
    }

    /** Every text a row carries, its id too, as shown. */
    private fun words(r: IphoneRow): List<String> = listOf(r.id) + when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Tick -> listOf(r.label.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        else -> emptyList()
    }

    /** Attack: a row missing or out of order, an id twice, a way back, a password field of a plain kind, without the eye or echoed. */
    @Test
    fun theLists() {
        for (scene in scenes) {
            val b = ReplaceBed(scene)
            val screen = b.shown()
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$scene: the screen's key")
            assertFalse(l.centred, "$scene: the rows stand at the top")
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$scene: no two rows share an id: $all")
            assertEquals(expectedIds(screen), b.ids(l), "$scene: the phone's order")
            assertTrue(b.all(l).none { it.id.startsWith(ReplaceBed.PREFIX) && it is IphoneRow.Back }, "$scene: no way back")
            assertEquals(screen.email, b.row<IphoneRow.Title>(ReplaceBed.TITLE, l).text.shown(), "$scene: the account's address as the title")
            for ((id, ph) in listOf(ReplaceBed.NEW to IphonePlaceholder.NEW_PASSWORD_FIELD, ReplaceBed.AGAIN to IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD)) {
                val field = b.row<IphoneRow.Input>(id, l)
                assertEquals(IphoneSentences.placeholder(ph).shown(), field.label.shown(), "$scene $id: the label")
                assertEquals(IphoneInputKind.NEW_MASTER_PASSWORD, field.kind, "$scene $id: a new password")
                assertTrue(field.kind.secret, "$scene $id: a secret kind")
                assertTrue(field.eye, "$scene $id: the eye")
                assertFalse(field.echo, "$scene $id: never echoed")
                assertEquals(id == ReplaceBed.NEW, field.strength, "$scene $id: the strength lines under the first only")
            }
            val go = b.row<IphoneRow.Press>(ReplaceBed.CONTINUE, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CONTINUE).shown(), go.label.shown(), "$scene: the main press's label")
            assertEquals(IphonePressStyle.MAIN, go.style, "$scene: the main press")
            assertTrue(go.enabled, "$scene: the main press enabled while not busy")
            assertFalse(go.busy, "$scene: not drawn busy")
            val over = b.row<IphoneRow.Press>(ReplaceBed.START_OVER, l)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.START_OVER).shown(), over.label.shown(), "$scene: the start over's label")
            assertEquals(IphonePressStyle.QUIET, over.style, "$scene: the start over quiet")
            assertTrue(over.enabled, "$scene: the start over enabled while not busy")
            b.crashes.none()
        }
    }

    /** Attack: the password changed (spaces trimmed), asked twice on a double tap, for another screen, or asked when empty. */
    @Test
    fun thePressAsksOnceWithThePasswordAsTyped() {
        for (scene in scenes) {
            val b = ReplaceBed(scene)
            val on = b.shown()
            b.api.hold = CompletableDeferred()
            b.api.reply = ReplacePasswordResult.WEAK_PASSWORD
            val kept = b.row<IphoneRow.Press>(ReplaceBed.CONTINUE)
            kept.tap.press(b.typed(typedNew, typedNew))
            kept.tap.press(b.typed(typedNew, typedNew))
            assertNotNull(b.api.hold).complete(Unit)
            b.seen()
            val one = b.api.asked.single()
            assertSame(on, one.screen, "$scene: the screen at the tap")
            assertEquals(typedNew, one.typed, "$scene: the password exactly as typed")
            b.crashes.none()
        }
        for ((first, second) in listOf("" to "", "" to typedNew, typedNew to "")) {
            val b = ReplaceBed()
            b.row<IphoneRow.Press>(ReplaceBed.CONTINUE).tap.press(b.typed(first, second))
            b.seen()
            assertTrue(b.api.asked.isEmpty(), "'$first' and '$second': an empty password asks nothing")
            b.crashes.none()
        }
    }

    /** Attack: two passwords that differ (also by one space at the end) reaching the engine, nothing said, or the fields let go. */
    @Test
    fun theTwoPasswords() {
        for ((first, second) in listOf(typedNew to "$typedNew ", typedNew to typedNew.trim(), "abc" to "abd", "abc" to "ABC")) {
            val b = ReplaceBed()
            val list = b.screens.rows
            val resetNew = b.row<IphoneRow.Input>(ReplaceBed.NEW, list).reset
            val resetAgain = b.row<IphoneRow.Input>(ReplaceBed.AGAIN, list).reset
            b.row<IphoneRow.Press>(ReplaceBed.CONTINUE, list).tap.press(b.typed(first, second))
            b.seen()
            assertTrue(b.api.asked.isEmpty(), "'$first' and '$second': nothing asked")
            assertEquals(ModelLine.PASSWORDS_DIFFER, b.m.saidOn(b.api.snapshot)?.words?.own, "'$first' and '$second': the model says so")
            assertEquals(resetNew, b.row<IphoneRow.Input>(ReplaceBed.NEW).reset, "'$first' and '$second': the first keeps what was typed")
            assertEquals(resetAgain, b.row<IphoneRow.Input>(ReplaceBed.AGAIN).reset, "'$first' and '$second': the second keeps what was typed")
            b.crashes.none()
        }
        val b = ReplaceBed()
        b.api.reply = ReplacePasswordResult.WEAK_PASSWORD
        b.row<IphoneRow.Press>(ReplaceBed.CONTINUE).tap.press(b.typed(typedNew, typedNew))
        b.seen()
        assertEquals(typedNew, b.api.asked.single().typed, "equal: asked once")
        b.crashes.none()
    }

    /** Attack: a password left in a field, in the form, in a row's text or id, or in the said line, after any answer or none. */
    @Test
    fun thePasswordDoesNotStay() {
        val answers: List<ReplacePasswordResult?> = ReplacePasswordResult.entries + null
        for (scene in scenes) for (answer in answers) {
            val what = "$scene, ${answer?.name ?: "no answer"}"
            val b = ReplaceBed(scene)
            if (answer == null) b.api.fault = true else b.api.reply = answer
            b.screens.rows
            b.screens.typed(ReplaceBed.NEW, typedNew)
            b.screens.typed(ReplaceBed.AGAIN, typedNew)
            val resetNew = b.screens.form.resetOf(ReplaceBed.NEW)
            val resetAgain = b.screens.form.resetOf(ReplaceBed.AGAIN)
            b.row<IphoneRow.Press>(ReplaceBed.CONTINUE).tap.press(b.typed(typedNew, typedNew))
            b.seen()
            assertEquals(1, b.api.asked.size, "$what: the bed: asked once")
            assertEquals(resetNew + 1, b.screens.form.resetOf(ReplaceBed.NEW), "$what: the first is let go")
            assertEquals(resetAgain + 1, b.screens.form.resetOf(ReplaceBed.AGAIN), "$what: the second is let go")
            val list = b.screens.rows
            if (b.api.snapshot.entry is EntryScreen.ReplacePassword) {
                assertEquals(resetNew + 1, b.row<IphoneRow.Input>(ReplaceBed.NEW, list).reset, "$what: the first drawn empty")
                assertEquals(resetAgain + 1, b.row<IphoneRow.Input>(ReplaceBed.AGAIN, list).reset, "$what: the second drawn empty")
            }
            assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "$what: kept nowhere")
            val texts = b.all(list).flatMap { words(it) }
            assertTrue(texts.none { it.contains(marker) }, "$what: in no row: $texts")
            assertFalse(b.screens.form.said?.shown().orEmpty().contains(marker), "$what: not in the said line")
            b.crashes.none()
        }
    }

    /** Attack: either press enabled or acting while the engine is busy, the main press not drawn busy. */
    @Test
    fun nothingWhileBusy() {
        val made = ReplaceBed()
        val list = made.made(busy = true)
        val go = made.row<IphoneRow.Press>(ReplaceBed.CONTINUE, list)
        val over = made.row<IphoneRow.Press>(ReplaceBed.START_OVER, list)
        assertFalse(go.enabled, "the main press disabled while busy")
        assertTrue(go.busy, "the main press drawn busy")
        assertFalse(over.enabled, "the start over disabled while busy")
        go.tap.press(made.typed(typedNew, typedNew))
        over.tap.press(emptyMap())
        assertTrue(made.api.asked.isEmpty(), "a made busy list asks nothing")
        assertEquals(0, made.api.startedOver, "a made busy list starts nothing over")
        made.crashes.none()

        val b = ReplaceBed()
        val kept = b.row<IphoneRow.Press>(ReplaceBed.CONTINUE)
        val keptOver = b.row<IphoneRow.Press>(ReplaceBed.START_OVER)
        assertTrue(kept.enabled, "the bed: the main press enabled before")
        b.holdBusy()
        val busy = b.row<IphoneRow.Press>(ReplaceBed.CONTINUE)
        assertFalse(busy.enabled, "the main press disabled while busy")
        assertTrue(busy.busy, "the main press drawn busy while busy")
        assertFalse(b.row<IphoneRow.Press>(ReplaceBed.START_OVER).enabled, "the start over disabled while busy")
        kept.tap.press(b.typed(typedNew, typedNew))
        busy.tap.press(b.typed(typedNew, typedNew))
        keptOver.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        assertEquals(0, b.api.startedOver, "nothing started over while busy")
        b.crashes.none()
    }

    /** Attack: start over asking for the password, or a press kept from this list acting on the first screen or another journey's same screen. */
    @Test
    fun startOverAndNothingElsewhere() {
        val b = ReplaceBed()
        val kept = b.row<IphoneRow.Press>(ReplaceBed.CONTINUE)
        val keptOver = b.row<IphoneRow.Press>(ReplaceBed.START_OVER)
        b.screens.typed(ReplaceBed.NEW, typedNew)
        b.screens.typed(ReplaceBed.AGAIN, typedNew)
        keptOver.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.startedOver, "start over asked once")
        assertTrue(b.api.asked.isEmpty(), "start over never asks for the password")
        val first = assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the bed: the first screen")
        b.screens.rows
        kept.tap.press(b.typed(typedNew, typedNew))
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked on the first screen")

        val fake = b.faulty.fake
        fake.entry.openSignIn(first)
        b.seen()
        fake.entry.openForgot(assertIs(b.api.snapshot.entry, "the bed: the sign-in choice"))
        b.seen()
        fake.entry.openKitEntry(assertIs(b.api.snapshot.entry, "the bed: the forgotten password's screen"))
        b.seen()
        val kitEntry = assertIs<EntryScreen.KitEntry>(b.api.snapshot.entry, "the bed: the kit's screen")
        val other = fake.script.publicInstance.addAccount("bo@example.com", "another one entirely")
        b.crashes.scope.launch { fake.entry.submitKit(kitEntry, fake.script.kitOf(other), PayloadSource.SCANNED) }
        b.seen()
        val recover = assertIs<EntryScreen.KitRecover>(b.api.snapshot.entry, "the bed: the kit recovers its account")
        b.crashes.scope.launch { fake.entry.confirmKitRecovery(recover) }
        b.seen()
        b.shown()
        val again = b.screens.rows
        kept.tap.press(b.typed(typedNew, typedNew))
        keptOver.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.asked.isEmpty(), "nothing asked on another journey's same screen")
        assertEquals(1, b.api.startedOver, "nothing started over from a kept press")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(marker) }, "nothing typed before kept")
        val texts = b.all(again).flatMap { words(it) }
        assertTrue(texts.none { it.contains(marker) }, "in no row: $texts")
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
                    if (shown == EntryScreen.ReplacePassword::class) shownHere++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 2, "the bed: scenes show the screen: $shownHere")
    }
}
