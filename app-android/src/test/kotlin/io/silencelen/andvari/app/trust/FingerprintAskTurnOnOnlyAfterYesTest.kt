package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeScenes
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A new fingerprint key is made only straight after a master-password yes to an ask that was on show, in the same
 * flow: on the offer after the ask whose key was gone, and through the Settings switch's own ask. That ask may end with
 * the right master password after wrong ones. A cancel, an ask that ends without a yes, a lock, a sign-out, another ask
 * in its place, or a yes from an earlier flow makes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FingerprintAskTurnOnOnlyAfterYesTest {
    /** The ask whose key is gone, answered by the right master password: the offer stands. */
    private fun FingerprintAskRig.offerStands() {
        askWithTheKeyGone()
        answer(FakeScenes.PASSWORD)
        assertTrue(road.state.value.offer, "the offer follows the yes")
    }

    @Test
    fun theOffersTurnOnMakesTheKeyStraightAfterThePasswordYes_once() {
        val r = FingerprintAskRig()
        r.offerStands()
        assertEquals(1, r.shown, "what the ask waited for is done first")
        r.assertNothingMade("before Turn on")
        r.road.offerTurnOn()
        assertEquals(1, r.keysMade, "one key made")
        assertNotNull(r.api.kept, "its public key is kept")
        assertFalse(r.road.state.value.offer, "the offer is gone")
        r.road.offerTurnOn()
        assertEquals(1, r.keysMade, "a second Turn on makes nothing")
    }

    @Test
    fun notNowMakesNothing() {
        val r = FingerprintAskRig()
        r.offerStands()
        r.road.offerNotNow()
        r.road.offerTurnOn()
        r.assertNothingMade("Not now")
    }

    @Test
    fun aCancelOfTheAskMakesNothing() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.model.cancelAsk()
        r.see()
        assertFalse(r.road.state.value.offer, "no offer after a cancel")
        r.road.offerTurnOn()
        r.assertNothingMade("a cancel")
    }

    @Test
    fun theAskEndingWithTheRightMasterPassword_afterWrongOnes_stillOffers() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.answer("pw-bad")
        assertNotNull(r.api.snapshot.ask, "the ask stays after a wrong answer")
        assertEquals(1, r.asking().wrongTries, "the wrong answer is counted")
        assertFalse(r.road.state.value.offer, "no offer while the ask stands")
        r.answer("pw-bad-again")
        r.answer(FakeScenes.PASSWORD)
        assertNull(r.api.snapshot.ask, "the right one answers the ask")
        assertEquals(1, r.shown)
        assertTrue(r.road.state.value.offer, "the ask ended with a yes: the offer follows")
        r.assertNothingMade("before Turn on")
        r.road.offerTurnOn()
        assertEquals(1, r.keysMade, "Turn on makes the key")
        assertNotNull(r.api.kept)
    }

    @Test
    fun aWrongAnswerThenACancelOffersNothing() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.answer("pw-bad")
        r.model.cancelAsk()
        r.see()
        assertNull(r.api.snapshot.ask)
        assertEquals(0, r.shown)
        assertFalse(r.road.state.value.offer, "the ask ended without a yes")
        r.road.offerTurnOn()
        r.assertNothingMade("a wrong answer, then a cancel")
    }

    @Test
    fun aWrongAnswerThenALockOffersNothing() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.answer("pw-bad")
        r.lock()
        r.unlock()
        assertFalse(r.road.state.value.offer)
        r.road.offerTurnOn()
        r.assertNothingMade("a wrong answer, then a lock")
    }

    @Test
    fun theLastWrongAnswerLocksTheVault_andNothingIsOffered() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        repeat(5) { r.answer("pw-bad-$it") }
        assertEquals(AppPhase.LOCKED, r.api.snapshot.phase, "the tries limit locked the vault")
        r.unlock()
        assertNull(r.api.snapshot.ask)
        assertEquals(0, r.shown)
        assertFalse(r.road.state.value.offer, "an ask that ended in the tries limit offers nothing")
        assertNull(r.road.offeredYes())
        r.road.offerTurnOn()
        r.assertNothingMade("the tries limit")
    }

    @Test
    fun aWrongAnswerThenAnotherAskInItsPlaceOffersNothing() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.answer("pw-bad")
        r.signer.place(r.alias)
        r.prompt.outcome = { AskPromptOutcome.UseMasterPassword }
        r.fake.useSecret("item-2", io.silencelen.andvari.core.app.SecretUse.CLIPBOARD_COPY) {}
        r.see()
        assertEquals("item-2", r.asking().itemId)
        r.answer(FakeScenes.PASSWORD)
        assertFalse(r.road.state.value.offer, "the yes was to another ask")
        r.assertNothingMade("a wrong answer, then another ask")
    }

    @Test
    fun aLockWhileTheAskIsOnShowMakesNothing() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        r.lock()
        r.unlock()
        assertFalse(r.road.state.value.offer)
        r.road.offerTurnOn()
        r.assertNothingMade("a lock while asking")
    }

    @Test
    fun aLockAfterTheYesTakesTheOfferAway() {
        val r = FingerprintAskRig()
        r.offerStands()
        val yes = assertNotNull(r.road.offeredYes())
        r.lock()
        assertFalse(r.road.state.value.offer, "the offer goes with the lock")
        r.unlock()
        assertFalse(r.road.turnOnWith(yes), "the yes from before the lock makes nothing")
        r.road.offerTurnOn()
        r.assertNothingMade("a lock after the yes")
    }

    @Test
    fun aSignOutTakesTheAccountAndTheOfferAway() {
        val r = FingerprintAskRig()
        r.offerStands()
        val yes = assertNotNull(r.road.offeredYes())
        r.signOut()
        assertFalse(r.road.state.value.offer)
        assertFalse(r.road.turnOnWith(yes), "the yes of an account that is gone makes nothing")
        r.assertNothingMade("a sign-out")
    }

    @Test
    fun aYesFromAnEarlierFlowMakesNothing() {
        val r = FingerprintAskRig()
        r.offerStands()
        val earlier = assertNotNull(r.road.offeredYes())
        r.road.offerNotNow()
        assertFalse(r.road.turnOnWith(earlier), "put away: it makes nothing")
        // The 30 seconds after that yes end with a lock, so the next show is asked again.
        r.lock()
        r.unlock()
        r.offerStands()
        val now = assertNotNull(r.road.offeredYes())
        assertTrue(now !== earlier, "each flow has its own yes")
        assertFalse(r.road.turnOnWith(earlier), "the earlier flow's yes makes nothing beside a new offer")
        r.assertNothingMade("an earlier yes")
        assertTrue(r.road.state.value.offer, "the new offer still stands")
        r.road.offerTurnOn()
        assertEquals(1, r.keysMade, "only the yes on offer makes the key")
    }

    @Test
    fun aYesMadeElsewhereMakesNothing() {
        val r = FingerprintAskRig()
        r.offerStands()
        assertFalse(r.road.turnOnWith(AskKeyYes(r.accountId)), "a yes the road did not offer")
        r.assertNothingMade("a yes made elsewhere")
    }

    @Test
    fun anOrdinaryPasswordYesOffersNothing() {
        val r = FingerprintAskRig()
        r.signer.place(r.alias)
        r.prompt.outcome = { AskPromptOutcome.UseMasterPassword }
        r.showSecret()
        r.answer(FakeScenes.PASSWORD)
        assertEquals(1, r.shown)
        assertFalse(r.road.state.value.offer, "a yes with the key still there offers nothing")
        assertNull(r.road.offeredYes())
        r.road.offerTurnOn()
        r.assertNothingMade("an ordinary yes")
    }

    @Test
    fun anotherAskInItsPlaceEndsTheChance() {
        val r = FingerprintAskRig()
        r.askWithTheKeyGone()
        // The ask that takes its place is answered by the master password too, with no key gone this time.
        r.signer.place(r.alias)
        r.prompt.outcome = { AskPromptOutcome.UseMasterPassword }
        r.fake.useSecret("item-2", io.silencelen.andvari.core.app.SecretUse.CLIPBOARD_COPY) {}
        r.see()
        assertEquals("item-2", r.asking().itemId)
        r.answer(FakeScenes.PASSWORD)
        assertFalse(r.road.state.value.offer, "the yes was to another ask")
        r.assertNothingMade("another ask in its place")
    }

    @Test
    fun theSettingsSwitchTurnsOnOnlyThroughItsOwnAsk_neverByMakingAKeyItself() {
        val r = FingerprintAskRig()
        r.switch.askAnswers = { false }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertEquals(listOf("askThenTurnOn"), r.switch.calls, "on goes through the switch's own ask")
        r.assertNothingMade("the switch's ask had no yes")
        assertEquals(false, r.road.switchState(r.api.snapshot), "the switch reads off")
        r.switch.askAnswers = { true }
        r.road.turnOnFromSettings(r.api.snapshot)
        assertEquals(1, r.keysMade, "made inside the switch's own ask, on its yes")
        assertEquals(true, r.road.switchState(r.api.snapshot))
    }

    /** The code of a source, comments and strings left out. */
    private fun code(text: String): String = FingerprintAskRig.codeOnly(text)

    @Test
    fun theScreensMakeAKeyAtOneSiteOnly_theOffersYes() {
        val callers = FingerprintAskRig.mainSources().flatMap { f ->
            Regex("""\.turnOn\(""").findAll(code(f.readText())).map { f.name }.toList()
        }
        assertEquals(listOf("FingerprintAskRoad.kt"), callers, "the one site that makes a key from the screens")
        val road = code(FingerprintAskRig.main("FingerprintAskRoad.kt"))
        val site = road.substringAfter("internal fun turnOnWith(yes: AskKeyYes): Boolean {").substringBefore("\n    }\n")
        assertTrue(".turnOn(" in site, "inside the function that takes the yes")
        assertTrue(site.trimStart().startsWith("if (yes !== offered) return false"), "which first checks it is the yes on offer")
        val keepers = FingerprintAskRig.mainSources().filter { "keepAskPublicKey(" in code(it.readText()) }.map { it.name }
        assertEquals(listOf("FingerprintAsk.kt"), keepers, "the public key is handed over by the fingerprint ask only")
        val settingsOn = FingerprintAskRig.mainSources().filter { ".askThenTurnOn(" in code(it.readText()) }.map { it.name }.sorted()
        assertEquals(listOf("FingerprintAskRoad.kt"), settingsOn, "the switch's own ask is called from the road only")
        assertFalse(".turnOn(" in road.substringAfter("fun turnOnFromSettings(").substringBefore("\n    }\n"), "the switch never makes a key itself")
    }
}
