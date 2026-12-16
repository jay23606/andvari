package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.DemoVault
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The demo's one-time code reads the demo's own clock, which stands still on the demo's day so that its pictures are
 * the same at every run: the code's row says the whole period left however long the phone's clock runs. A picture of a
 * code near its period's end moves the demo's clock itself, 26 s in, where the row says 4 s.
 */
class IphoneDemoCodeClockTest {
    /** Attack: a picture that waits for the demo's code to run down, which it never does; or a move of 26 s not showing 4 s. */
    @Test
    fun theDemosCodeStandsStillTillItsOwnClockIsMoved() {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val built = DemoVault.build(FakeAppApi(AppPlatform.IOS, null), now = DEMO_DAY_MS)
        val m = model(built.api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        m.onSnapshot(built.api.snapshot)
        val github = built.itemId("GitHub")
        assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == github }.tap.press(emptyMap())
        m.onSnapshot(built.api.snapshot)
        fun code(): IphoneRow.Code = assertIs(rows().single { it.id == "${IphoneItemRows.CODE}.value" }, "the bed: GitHub's code")

        assertEquals<Int>(30, code().periodSeconds, "the bed: a 30 s period")
        assertEquals<Int>(30, code().secondsLeft, "the demo's day falls on a period's start")
        repeat(3) { n ->
            clock.now += 1_000
            m.tick()
            assertEquals<Int>(30, code().secondsLeft, "the phone's clock ${n + 1} s on: the demo's code stands still")
        }
        built.content.nowMs += 26_000
        m.tick()
        assertEquals<Int>(4, code().secondsLeft, "the demo's clock 26 s into the period: 4 s left")
        crashes.none()
    }

    private companion object {
        /** The demo's day, as the phone's demo builds it. */
        const val DEMO_DAY_MS = 1_777_968_000_000L
    }
}
