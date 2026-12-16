package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sign of a copy on the Password health page's check run is drawn once Swift wrote the clip handed over through the
 * ask ([IphoneClip.written]), as an item field's stored secret is: the phone draws a page again only when the watcher
 * tells it a part changed ([IphoneScreens]), so the copy's sign is a watched part of its own. Its start and its end each
 * tell that part, and every way the page goes tells it as the sign goes.
 */
class IphoneHealthCopiedSignTest {
    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = fake(FakeScene.VAULTS)
        val parts = ArrayList<IphoneScreenPart>()
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        var coded = ""

        init {
            val f = assertNotNull(api.fakeContent, "the bed: the vault is open")
            coded = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Forum", login = LoginData("rowan-s", "q9-held-word", listOf("https://forum.example"))))
            // The copy of a stored secret reads through the ask only; off here, so that it answers at once.
            api.askOff()
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        /** The id of the run's copy press, for the seeded login at the run's first place. */
        val mark: String get() = "${IphoneHealthRows.RUN}.1.$coded.copy"

        /** The Password health page, with the check run standing on the seeded login. */
        fun runOnTheLogin() {
            assertIs<IphoneRow.Press>(row(IphoneVaultRows.HEALTH)).tap.press(emptyMap())
            seen()
            assertTrue(m.healthOnShow(), "the bed: the page")
            screens.actions.checkLogin(coded)
            seen()
            assertTrue(mark in ids(), "the bed: the run's copy press: ${ids()}")
        }

        fun copy(): IphoneRow.Press = assertIs<IphoneRow.Press>(row(mark))

        /**
         * A copy of the run's password as Swift makes it: the stored secret is asked through the ask (off in this bed,
         * answered at once), and its clip taken once from the list and told written ([copyStored]).
         */
        fun give(): IphoneClip? = screens.copyStored(copy().tap)

        /** Both clocks moved on: the engine's wall clock, while a content is open, and the model's own. */
        fun move(ms: Long) {
            api.fakeContent?.let { it.nowMs += ms }
            clock.now += ms
        }

        /** Whether [part] is a watched flow that holds the sign of the copy at [mark] now. */
        fun holdsSign(part: IphoneScreenPart): Boolean =
            (screens.watched.firstOrNull { it.first == part }?.second?.value as? IphoneTrustModel.HealthCopySign)?.mark == mark

        /** The watched part whose flow holds the sign of the copy now; null where none does. */
        fun signPart(): IphoneScreenPart? = screens.watched.firstOrNull { holdsSign(it.first) }?.first

        /** Whether any watched flow holds a sign of the page's copy. */
        fun anySignHeld(): Boolean = screens.watched.any { it.second.value is IphoneTrustModel.HealthCopySign }

        /** Whether the page on show draws the copy's sign: the copied word on the press and the line after it. */
        fun signed(): Boolean {
            val all = rows()
            val press = all.singleOrNull { it.id == mark } as? IphoneRow.Press ?: return false
            return label(press) == IphonePlaceholder.ITEM_COPIED && all.any { it.id == "$mark.said" }
        }

        fun stillOpen() = assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault stays open")
    }

    private companion object {
        const val COPIED_MS = 3_500L

        fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder
    }

    /** Attack: the copy sets its sign and tells no part, so the phone draws the check and the line only at a later redraw. */
    @Test
    fun aCopyTellsItsOwnPartAtTheTap() {
        val b = Bed()
        b.runOnTheLogin()
        assertFalse(b.signed(), "the bed: no sign before the copy")
        b.parts.clear()
        val clip = assertNotNull(b.give(), "a clip")
        assertEquals("q9-held-word", clip.text, "the login's password")
        val told = b.parts.filter { b.holdsSign(it) }
        assertEquals(1, told.size, "the copy tells its own watched part once, so the phone draws the sign at the tap: ${b.parts}")
        val part = told.single()
        assertTrue(part != IphoneScreenPart.FORM, "a part of the model's own")
        assertTrue(b.signed(), "the rows the phone draws then show the sign")

        // A copy again is a new sign with its own time: the part is told again.
        b.move(1_000L)
        b.parts.clear()
        assertNotNull(b.give(), "a clip again")
        assertEquals(listOf(part), b.parts.filter { it == part }, "a copy again tells the part again, once")
        assertTrue(b.signed(), "the sign stands")
        b.stillOpen()
        b.crashes.none()
    }

    /** Attack: the sign's end at its tick tells no part, so the check and the line stay drawn on the phone after their time. */
    @Test
    fun theSignsEndTellsItsPartAtTheTick() {
        val b = Bed()
        b.runOnTheLogin()
        assertNotNull(b.give(), "the bed: a clip")
        val part = assertNotNull(b.signPart(), "the copy's sign is a watched part of its own: ${b.parts}")
        b.move(COPIED_MS - 100L)
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertTrue(b.signed(), "3,400 ms on: the sign stands")
        assertFalse(part in b.parts, "3,400 ms on: its part is not told: ${b.parts}")
        b.move(100L)
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertEquals(listOf(part), b.parts.filter { it == part }, "3,500 ms on, at the tick: the end tells the part once")
        assertFalse(b.anySignHeld(), "the part holds no sign now")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy()), "the press reads the copy word again")
        assertFalse("${b.mark}.said" in b.ids(), "the line is gone")
        b.crashes.none()
    }

    /** Attack: the page goes and its part is not told, or a watched flow still holds the sign after the page went. */
    @Test
    fun everyWayThePageGoesTellsThePartAsTheSignGoes() {
        val ways: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { x ->
                assertIs<IphoneRow.Back>(x.row(IphoneHealthRows.BACK)).tap.press(emptyMap())
                x.seen()
            },
            "a lock" to { x ->
                x.screens.actions.lock()
                x.seen()
                assertEquals(AppPhase.LOCKED, x.api.snapshot.phase, "the bed: locked")
            },
            "a sign-out" to { x ->
                x.m.run({ signOut() })
                x.seen()
            },
        )
        assertTrue(ways.size < 10, "the bed: a bounded walk")
        for ((name, way) in ways) {
            val x = Bed()
            x.runOnTheLogin()
            assertNotNull(x.give(), "$name: the bed: a clip")
            val part = assertNotNull(x.signPart(), "$name: the copy's sign is a watched part of its own: ${x.parts}")
            x.parts.clear()
            way(x)
            assertFalse(x.m.healthOnShow(), "$name: the page went")
            assertEquals(listOf(part), x.parts.filter { it == part }, "$name: the sign's going tells its part once")
            assertFalse(x.anySignHeld(), "$name: no watched flow holds the sign")
            if (name == "a lock") {
                x.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
                x.seen()
                assertFalse(x.anySignHeld(), "$name: none after the unlock either")
            }
            x.crashes.none()
        }

        val c = Bed()
        c.runOnTheLogin()
        assertNotNull(c.give(), "the bed: a clip")
        assertNotNull(c.signPart(), "the copy's sign is a watched part of its own: ${c.parts}")
        c.m.close()
        assertFalse(c.anySignHeld(), "the model's close: no watched flow holds the sign")
        c.crashes.none()
    }
}
