package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.fake.DemoVault
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The demo's one-time code reads the demo's own clock, which stands still on the demo's day so that its pictures are
 * the same at every run: a code shown by its Show press, through the ask, has the whole period left however long the
 * phone's clock ran before that press. Once shown, it runs down by the phone's clock as every shown code does. A picture
 * of a code near its period's end moves the demo's clock itself, 26 s in, where a code shown then has 4 s left.
 */
class IphoneDemoCodeClockTest {
    /** Attack: a demo code run down by the phone's clock before its Show, so a picture waits on it; or a move of 26 s not showing 4 s. */
    @Test
    fun theDemosCodeStandsStillTillItsOwnClockIsMoved() {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val built = DemoVault.build(FakeAppApi(AppPlatform.IOS, null), now = DEMO_DAY_MS)
        val m = model(built.api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun press(id: String) {
            assertIs<IphoneRow.Press>(rows().single { it.id == id }, "the bed: the press $id").tap.press(emptyMap())
            m.onSnapshot(built.api.snapshot)
        }
        m.onSnapshot(built.api.snapshot)
        val github = built.itemId("GitHub")
        assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == github }.tap.press(emptyMap())
        m.onSnapshot(built.api.snapshot)
        // The code stands hidden behind its Show press, which asks for the demo's master password unless a yes of the
        // last 30 s still stands.
        fun showCode() {
            press("${IphoneItemRows.CODE}.show.$github")
            if (built.api.snapshot.ask is AskState.Asking) {
                m.answerAsk(DEMO_MASTER_WORD)
                m.onSnapshot(built.api.snapshot)
            }
            assertNull(built.api.snapshot.ask as? AskState.Asking, "the bed: no ask stands once answered")
        }
        fun code(): IphoneRow.Code = assertIs(rows().single { it.id == "${IphoneItemRows.CODE}.value" }, "the bed: GitHub's code")

        repeat(3) {
            clock.now += 1_000
            m.tick()
        }
        press("${IphoneItemRows.CODE}.show.$github")
        assertIs<AskState.Asking>(built.api.snapshot.ask, "the bed: the first Show press asks")
        m.answerAsk(DEMO_MASTER_WORD)
        m.onSnapshot(built.api.snapshot)
        assertEquals<Int>(30, code().periodSeconds, "the bed: a 30 s period")
        assertEquals<Int>(30, code().secondsLeft, "the phone's clock 3 s on before the Show: the demo's code still has its whole period")
        clock.now += 1_000
        m.tick()
        assertEquals<Int>(29, code().secondsLeft, "shown, the code runs down by the phone's clock")

        press("${IphoneItemRows.CODE}.hide.$github")
        built.content.nowMs += 26_000
        m.tick()
        showCode()
        assertEquals<Int>(4, code().secondsLeft, "the demo's clock 26 s into the period: the code shown has 4 s left")
        crashes.none()
    }

    private companion object {
        /** The demo's day, as the phone's demo builds it. */
        const val DEMO_DAY_MS = 1_777_968_000_000L

        /** The demo's master password, as the demo builds its account and as its pictures answer the ask. */
        const val DEMO_MASTER_WORD = "a made-up master password for the demo"
    }
}
