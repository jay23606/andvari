package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AskKeyApi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' switch for confirming with fingerprint or face: drawn only where the phone can ask by fingerprint, it reads
 * whether the key is kept; on goes through its own master password ask and reads off again on anything but a yes; off
 * goes at once, with no ask, and the app interface forgets the key even when the phone's delete fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FingerprintAskSwitchTest {
    @Test
    fun theSwitchIsDrawnOnlyWhereThePhoneCanAskByFingerprint() {
        val r = FingerprintAskRig()
        assertEquals(false, r.road.switchState(r.api.snapshot), "drawn, off: no key kept")
        r.fake.script.quickUnlock = false
        r.fake.script.changed()
        assertNull(r.road.switchState(r.api.snapshot), "not with quick unlock off: no ask is by fingerprint then")
        r.fake.script.quickUnlock = true
        r.fake.script.changed()
        r.road.detach(r.owner)
        assertNull(r.road.switchState(r.api.snapshot), "not with no prompt at hand")
        r.road.attach(r.owner, r.ask, null)
        assertNull(r.road.switchState(r.api.snapshot), "not without the app interface's calls for it")
        r.lock()
        r.road.attach(r.owner, r.ask, r.switch)
        assertNull(r.road.switchState(r.api.snapshot), "not with the vault locked")
    }

    @Test
    fun theSwitchReadsTheKeyKept_onBothHalves() {
        val r = FingerprintAskRig()
        r.switch.askAnswers = { true }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertEquals(true, r.road.switchState(r.api.snapshot), "on: kept by the app interface and on the phone")
        r.signer.keys.clear()
        assertEquals(false, r.road.switchState(r.api.snapshot), "off once the phone's key is gone")
    }

    @Test
    fun onAsksFirst_andReadsOffAgainWhenTheAskHasNoYes() {
        val r = FingerprintAskRig()
        val before = r.road.state.value.switchReads
        r.switch.askAnswers = { false }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertEquals(listOf("askThenTurnOn"), r.switch.calls, "the switch's own ask, every time")
        assertEquals(false, r.road.switchState(r.api.snapshot), "a cancel, a wrong answer or a lapsed ask: off again")
        assertTrue(r.road.state.value.switchReads > before, "the row reads its state again")
    }

    @Test
    fun aTurnOnThatFailsMidwayReadsOff() {
        val r = FingerprintAskRig()
        r.switch.askAnswers = { error("the ask ended in a fault") }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertEquals(false, r.road.switchState(r.api.snapshot))
        r.assertNothingMade("a fault in the ask")
    }

    @Test
    fun offGoesAtOnce_withNoAsk() {
        val r = FingerprintAskRig()
        r.switch.askAnswers = { true }
        r.road.turnOnFromSettings(r.api.snapshot)
        r.switch.calls.clear()
        val before = r.road.state.value.switchReads
        r.road.turnOffFromSettings(r.api.snapshot)
        assertEquals(listOf("turnOff"), r.switch.calls)
        assertNull(r.api.snapshot.ask, "nothing is asked")
        assertNull(r.api.kept, "the app interface forgot the key")
        assertTrue(r.signer.keys.isEmpty(), "the phone deleted it")
        assertEquals(false, r.road.switchState(r.api.snapshot), "the switch reads off at once")
        assertTrue(r.road.state.value.switchReads > before)
    }

    /** The real fingerprint ask's turning off behind the switch's call, over a key store whose delete fails. */
    private class RealOff(private val ask: FingerprintAsk, private val inner: StandInSwitch) : FingerprintSwitch by inner {
        override fun turnOff(keys: AskKeyApi, accountId: String) = ask.turnOff(keys, accountId)
    }

    @Test
    fun offLeavesAFingerprintAnswerRefused_evenWhenThePhonesDeleteFails() {
        val r = FingerprintAskRig()
        r.switch.askAnswers = { true }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertNotNull(r.api.kept)
        r.road.attach(r.owner, r.ask, RealOff(r.ask, r.switch))
        r.signer.failDelete = IllegalStateException("the key store did not answer")
        r.road.turnOffFromSettings(r.api.snapshot)
        assertNull(r.api.kept, "the app interface forgot the key, so no fingerprint answer verifies")
        assertTrue("askKeyGoneForGood" in r.api.calls)
        assertEquals(false, r.road.switchState(r.api.snapshot), "the switch reads off")
    }

    @Test
    fun theAppsSwitchIsTheFingerprintAsksOwnCalls() {
        val r = FingerprintAskRig()
        r.road.attach(r.owner, r.ask, FingerprintAskSwitch(r.ask))
        assertEquals(false, r.road.switchState(r.api.snapshot), "drawn, off: no key kept")
        r.road.turnOnFromSettings(r.api.snapshot)
        assertTrue("askToTurnOn" in r.api.calls, "on goes through the app interface's own ask")
        r.assertNothingMade("that ask had no yes")
        assertEquals(false, r.road.switchState(r.api.snapshot), "and the switch reads off")
        r.api.kept = ByteArray(1)
        assertEquals(false, r.road.switchState(r.api.snapshot), "the app interface's half alone is not on")
        r.signer.place(r.alias)
        assertEquals(true, r.road.switchState(r.api.snapshot), "on with both halves")
        r.road.turnOffFromSettings(r.api.snapshot)
        assertNull(r.api.kept, "off: the app interface forgot the key")
        assertTrue(r.signer.keys.isEmpty(), "and the phone deleted it")
        assertEquals(false, r.road.switchState(r.api.snapshot))
        val attach = FingerprintAskRig.main("FingerprintAskRoad.kt").substringAfter("internal fun attachFingerprintAsk(").substringBefore("\n}\n")
        assertTrue("model.fingerprint.attach(activity, ask, FingerprintAskSwitch(ask))" in attach, "the app's activity gets the switch")
    }

    @Test
    fun theRowReadsItsStateAgainWhenTheScreenComesBack() {
        val row = FingerprintAskRig.main("FingerprintAskScreens.kt").substringAfter("internal fun FingerprintAskSetting(").substringBefore("\n}\n")
        assertTrue("if (event == Lifecycle.Event.ON_RESUME) returns.intValue++" in row, "each return to the screen is counted")
        assertTrue("shown.switchReads, returns.intValue) { road.switchState(s) }" in row, "and the state is read again on it, and after each change")
        assertTrue("if (wanted) road.turnOnFromSettings(s) else road.turnOffFromSettings(s)" in row, "on and off by their own roads")
        assertTrue(
            "SettingsCard { QuickUnlockSection(model, s, account.quickUnlock); AskAgainSetting(model, s); FingerprintAskSetting(model, s) }" in
                FingerprintAskRig.main("SettingsScreens.kt"),
            "its own row, under the ask's row",
        )
    }
}
