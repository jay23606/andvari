package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An ask by fingerprint on the open vault: the system prompt answers it; when the key is gone the master password ask
 * that takes its place says so, and its yes is followed by the offer to turn the fingerprint ask on again. When the
 * prompt sends the ask to the master password, the dialog asks with no line and no offer follows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FingerprintAskOfferTest {
    @Test
    fun anAskByFingerprintIsAnsweredByThePrompt() {
        val r = FingerprintAskRig()
        r.signer.makeKey(r.alias)
        r.showSecret()
        assertEquals(1, r.prompt.shown, "the prompt is shown once")
        assertNull(r.api.snapshot.ask, "its signed answer is the yes")
        assertEquals(1, r.shown, "what the ask waited for is done")
        assertFalse(r.road.state.value.keyGone)
        assertFalse(r.road.state.value.offer, "nothing is offered after a fingerprint yes")
    }

    @Test
    fun theDialogWaitsWhileThePromptIsUp() {
        val r = FingerprintAskRig()
        r.signer.makeKey(r.alias)
        val answer = CompletableDeferred<AskPromptOutcome>()
        r.prompt.outcome = { throw IllegalStateException("not used") }
        val held = FingerprintAsk(r.signer, { _, _ -> answer.await() })
        r.road.attach(r.owner, held, r.switch)
        r.showSecret()
        assertTrue(r.road.state.value.promptUp, "the prompt is up")
        val dialog = FingerprintAskRig.main("AskAgainScreens.kt").substringAfter("internal fun AskAgainDialog(").substringBefore("\n}\n")
        assertTrue("if (fingerprint.promptUp) return" in dialog, "the password dialog is not drawn meanwhile")
        answer.complete(AskPromptOutcome.UseMasterPassword)
        r.see()
        assertFalse(r.road.state.value.promptUp, "the prompt is down")
        assertEquals(AskMethod.PASSWORD, r.asking().method, "the ask is by master password now")
    }

    @Test
    fun theKeyGoneLineStandsWithTheMasterPasswordAsk_thenTheOfferFollowsItsYes() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        assertEquals(AskMethod.PASSWORD, r.asking().method, "the master password ask takes the fingerprint's place")
        assertEquals(0, r.prompt.shown, "no prompt over a key that is gone")
        assertTrue(r.road.state.value.keyGone, "the key-gone line stands with it")
        assertNull(r.api.kept, "the app interface forgot the key")
        assertTrue(r.signer.deleted.contains(r.alias), "and the phone deleted it")
        r.answer("pw-bad")
        assertTrue(r.road.state.value.keyGone, "the line stays with that ask after a wrong answer")
        r.model.cancelAsk()
        r.see()
        assertFalse(r.road.state.value.keyGone, "and goes with it")

        val s = FingerprintAskRig()
        s.askWithTheKeyGone()
        s.answer(FakeScenes.PASSWORD)
        assertEquals(1, s.shown, "what the ask waited for is done first")
        assertFalse(s.road.state.value.keyGone, "the line goes with the ask")
        assertTrue(s.road.state.value.offer, "then the offer")
        s.road.offerTurnOn()
        assertEquals(1, s.keysMade, "Turn on makes the key")
        assertTrue(s.signer.keys.containsKey(s.alias))
        assertEquals(true, s.road.switchState(s.api.snapshot), "and Settings reads it on")
    }

    @Test
    fun byPasswordMakesNoOffer_andSaysNoLine() {
        for (outcome in listOf(AskPromptOutcome.UseMasterPassword, AskPromptOutcome.Failed)) {
            val r = FingerprintAskRig()
            r.signer.makeKey(r.alias)
            r.prompt.outcome = { outcome }
            r.showSecret()
            assertEquals(AskMethod.PASSWORD, r.asking().method, "$outcome: falls back to the master password ask")
            assertFalse(r.road.state.value.keyGone, "$outcome: no key-gone line")
            r.answer(FakeScenes.PASSWORD)
            assertEquals(1, r.shown)
            assertFalse(r.road.state.value.offer, "$outcome: no offer")
            assertTrue(r.signer.keys.containsKey(r.alias), "$outcome: the key stays")
            assertEquals(1, r.keysMade, "$outcome: no new key")
        }
    }

    @Test
    fun aCancelledPromptCancelsTheAsk() {
        val r = FingerprintAskRig()
        r.signer.makeKey(r.alias)
        r.prompt.outcome = { AskPromptOutcome.Cancelled }
        r.showSecret()
        assertNull(r.api.snapshot.ask)
        assertEquals(0, r.shown, "nothing is opened")
        assertFalse(r.road.state.value.offer)
    }

    @Test
    fun noOfferWhereAYesWouldNotMakeFingerprintAsks() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.fake.script.quickUnlock = false
        r.fake.script.changed()
        r.see()
        r.answer(FakeScenes.PASSWORD)
        assertFalse(r.road.state.value.offer, "quick unlock off: a new key would make no fingerprint ask")
    }

    @Test
    fun aFillIsNotPromptedHere() {
        val r = FingerprintAskRig()
        r.signer.makeKey(r.alias)
        r.fake.useSecret("item-1", SecretUse.FILL) {}
        r.see()
        assertEquals(0, r.prompt.shown, "the autofill window asks for a fill")
    }

    @Test
    fun theOfferIsDrawnInTheApprovedShape_overTheOpenVault() {
        val body = FingerprintAskRig.main("FingerprintAskScreens.kt").substringAfter("internal fun FingerprintAskOfferBody(").substringBefore("\n}\n")
        assertTrue("UiText.ph(Placeholder.ASK_FINGERPRINT_OFFER)" in body, "the question")
        assertTrue("UiText.ph(Placeholder.QUICK_UNLOCK_OFFER_CHANGE_LATER)" in body, "the line under it")
        assertTrue("Button(onClick = onTurnOn" in body && "Say(UiText.ph(Placeholder.TURN_ON))" in body, "Turn on, the main press")
        assertTrue("TextButton(onClick = onNotNow" in body && "Say(UiText.ph(Placeholder.NOT_NOW))" in body, "Not now, the quiet one")
        assertTrue(body.indexOf("ASK_FINGERPRINT_OFFER") < body.indexOf("QUICK_UNLOCK_OFFER_CHANGE_LATER"), "the line under the question")
        val offer = FingerprintAskRig.main("FingerprintAskScreens.kt").substringAfter("internal fun FingerprintAskOffer(").substringBefore("\n}\n")
        assertTrue("onDismissRequest = { road.offerNotNow() }" in offer, "a swipe down or a tap outside is Not now")
        val app = FingerprintAskRig.main("TrustApp.kt")
        assertTrue(app.indexOf("AskAgainDialog(model, s)") < app.indexOf("FingerprintAskOffer(model, s)"), "drawn over the open vault, after the ask")
        val dialog = FingerprintAskRig.main("AskAgainScreens.kt").substringAfter("internal fun AskPasswordDialog(").substringBefore("\n}\n")
        assertTrue("if (keyGone) {\n                    Say(UiText.ph(Placeholder.ASK_KEY_GONE)" in dialog, "the key-gone line first in the password ask")
    }
}
