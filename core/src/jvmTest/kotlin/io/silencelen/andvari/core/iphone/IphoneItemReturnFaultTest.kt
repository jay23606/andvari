package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Attack: a fault that does reach the item step at the return (the snapshot read after the engine is told). */
class IphoneItemReturnFaultTest {
    private class Throwing(val fake: FakeAppApi) : AppApi by fake, io.silencelen.andvari.core.app.AskAgainApi by fake {
        var armed = false
        var returns = 0
        var thrown = 0
        override val snapshot: AppSnapshot
            get() {
                if (armed) {
                    armed = false
                    thrown++
                    throw IllegalStateException("the engine throws at the snapshot")
                }
                return fake.snapshot
            }

        override fun returnedToForeground() {
            returns++
            fake.returnedToForeground()
            armed = true
        }
    }

    @Test
    fun aFaultReachingTheStepKeepsTheRestOfTheReturn() {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = Throwing(fake(FakeScene.VAULTS))
        val m = model(api, crashes, clock.read)
        val f = assertNotNull(api.fake.fakeContent)
        val id = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "a-word-of-the-bed", listOf("https://bank.example"), "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP")))
        // The ask is off, so the code's Show answers at once; these cases are of the return, not of the ask.
        api.fake.askOff()
        m.onSnapshot(api.fake.snapshot)
        m.openItem(id)
        assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page is on show")
        m.showCode(id)
        assertNotNull(m.itemOnShow.value?.code, "the bed: the code is shown")
        m.tick()
        val keepBefore = m.keepScreenOn.value
        m.wentAway()
        f.nowMs += 30_000L
        clock.now += 30_000L
        val beat = m.codeBeat.value
        m.returnedToForeground()
        assertEquals(1, api.thrown, "the fault reached the step's snapshot read")
        assertEquals(1, api.returns, "the engine was told of the return")
        assertEquals(beat, m.codeBeat.value, "no beat: the step faulted")
        assertEquals(keepBefore, m.keepScreenOn.value, "keep-screen-on refreshed after the fault")
        assertEquals(AppPhase.UNLOCKED, api.fake.snapshot.phase)
        clock.now += 1_000L
        f.nowMs += 1_000L
        m.tick()
        assertTrue(m.codeBeat.value != beat, "the next tick beats as before")
        crashes.none()
    }
}
