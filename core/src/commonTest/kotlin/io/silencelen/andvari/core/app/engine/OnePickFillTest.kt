package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.CardData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The one pick of a phone's fill ([io.silencelen.andvari.core.app.FillOnePick]): a fill asks (fingerprint or master
 * password) before any value goes, unless the fill unlock for that pick, or the grace, covers it; a refused or cancelled
 * ask hands out nothing. A fill unlock is the yes for ONE fill, at once, bound to the app and the site it was started
 * for: a second pick, a pick from another app or site, a pick after a lock and a pick after the grace all ask. A card
 * pick takes the same road, and the one fill covers the first pick of either kind.
 */
class OnePickFillTest {
    private val shop = FillRequester("com.example.shop", "shop.example")

    private suspend fun world(): Pair<AskWorld, AskWorld.Seeded> {
        val w = AskWorld(AppPlatform.ANDROID)
        w.start()
        w.signUp()
        return w to w.seed()
    }

    /** Locked, then opened by a fill unlock started for a fill in [shop]. */
    private suspend fun openedForTheShop(): Pair<AskWorld, AskWorld.Seeded> {
        val (w, s) = world()
        w.app.lock()
        val fill = assertNotNull(w.app as? UnlockForFilling)
        assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, requester = shop))
        return w to s
    }

    /** Locked, then opened by a plain unlock: no grace, no one fill. */
    private suspend fun openedPlainly(): Pair<AskWorld, AskWorld.Seeded> {
        val (w, s) = world()
        w.app.lock()
        w.unlock()
        return w to s
    }

    /** What one login pick by [by] handed over, in order. */
    private fun AskWorld.pickLogin(itemId: String, by: FillRequester = shop): List<FillCredential?> =
        ArrayList<FillCredential?>().also { got -> app.fillOnePick(itemId, by) { got += it } }

    /** What one card pick by [by] handed over, in order. */
    private fun AskWorld.pickCard(itemId: String, by: FillRequester = shop): List<CardData?> =
        ArrayList<CardData?>().also { got -> app.fillOneCardPick(itemId, by) { got += it } }

    private fun AskWorld.asksAFill(why: String) = assertEquals(SecretUse.FILL, asking().use, why)

    @Test fun aFillUnlockHandsItsOnePickAtOnce_withNoAsk() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        val got = w.pickLogin(s.loginId)
        w.noAsk("the fill unlock is the yes for its one pick")
        assertEquals(AskCanary.PASSWORD, got.single()?.password, "the login's values, at once")
    }

    @Test fun aSecondPickAfterTheOneFillAsks_andHandsTheValuesOnceAfterTheYes() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        assertEquals(AskCanary.PASSWORD, w.pickLogin(s.loginId).single()?.password, "the one fill")
        val second = w.pickLogin(s.loginId)
        assertTrue(second.isEmpty(), "a second pick hands nothing before a yes")
        w.asksAFill("a second pick asks")
        w.yes()
        assertEquals(AskCanary.PASSWORD, second.single()?.password, "after the yes, once")
    }

    @Test fun aPickFromAnotherAppOrSiteAsks_andLeavesTheOneFillToItsOwn() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        for (other in listOf(FillRequester("com.example.other", "shop.example"), FillRequester("com.example.shop", "other.example"))) {
            val got = w.pickLogin(s.loginId, other)
            assertTrue(got.isEmpty(), "a pick by $other hands nothing before a yes")
            w.asksAFill("a pick by $other asks")
            w.gate.cancelAsk()
            assertEquals(listOf<FillCredential?>(null), got, "the cancel hands null, once")
        }
        val own = w.pickLogin(s.loginId)
        w.noAsk("the one fill is still there for the requester it was started for")
        assertEquals(AskCanary.PASSWORD, own.single()?.password)
    }

    @Test fun aLockBetweenTheFillUnlockAndThePickVoidsItsYes() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        w.app.lock()
        w.unlock()
        val got = w.pickLogin(s.loginId)
        assertTrue(got.isEmpty(), "the lock voided the fill unlock's yes")
        w.asksAFill("the pick asks")
    }

    @Test fun afterAPlainUnlockAPickAsks_andHandsTheValuesOnceAfterTheYes() = runBlocking<Unit> {
        val (w, s) = openedPlainly()
        val got = w.pickLogin(s.loginId)
        assertTrue(got.isEmpty(), "nothing before the yes")
        w.asksAFill("a plain unlock is no yes for a fill")
        w.yes()
        assertEquals(AskCanary.PASSWORD, got.single()?.password, "after the yes, once")
    }

    @Test fun aCancelledAskHandsNullOnce_andAWrongPasswordHandsNothing() = runBlocking<Unit> {
        val (w, s) = openedPlainly()
        val cancelled = w.pickLogin(s.loginId)
        w.asksAFill("the pick asks")
        w.gate.cancelAsk()
        assertEquals(listOf<FillCredential?>(null), cancelled, "a cancel hands null, once")
        w.noAsk()

        val refused = w.pickLogin(s.loginId)
        w.asksAFill("the next pick asks")
        w.wrong()
        assertTrue(refused.isEmpty(), "a wrong master password hands nothing")
        w.asksAFill("the ask stays on show after a wrong password")
        w.gate.cancelAsk()
        assertEquals(listOf<FillCredential?>(null), refused, "then a cancel hands null, once")
    }

    @Test fun aFillUnlockHandsItsOneCardPickAtOnce_withNoAsk() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        val got = w.pickCard(s.cardId)
        w.noAsk("the fill unlock is the yes for its one pick, a card's too")
        val card = assertNotNull(got.single(), "the whole card, at once")
        assertEquals(AskCanary.CARD_NUMBER, card.number)
        assertEquals(AskCanary.CARD_CODE, card.securityCode)
    }

    @Test fun withNoGraceACardPickAsks_theYesHandsTheCardOnce_andACancelHandsNull() = runBlocking<Unit> {
        val (w, s) = openedPlainly()
        val got = w.pickCard(s.cardId)
        assertTrue(got.isEmpty(), "nothing before the yes")
        w.asksAFill("a card pick asks")
        w.yes()
        assertEquals(AskCanary.CARD_NUMBER, got.single()?.number, "after the yes, the card, once")

        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        val cancelled = w.pickCard(s.cardId)
        w.asksAFill("past the grace a card pick asks again")
        w.gate.cancelAsk()
        assertEquals(listOf<CardData?>(null), cancelled, "a cancel hands null, once")
    }

    @Test fun aFillUnlocksOneFillLapsesAfterTheGrace() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
        val got = w.pickLogin(s.loginId)
        assertTrue(got.isEmpty(), "a pick past the grace hands nothing before a yes")
        w.asksAFill("a pick past the grace asks")
    }

    @Test fun aCardPickTakesTheOneFill_andALoginPickRightAfterItAsks() = runBlocking<Unit> {
        val (w, s) = openedForTheShop()
        assertEquals(AskCanary.CARD_NUMBER, w.pickCard(s.cardId).single()?.number, "the card pick takes the one fill")
        w.noAsk()
        val got = w.pickLogin(s.loginId)
        assertTrue(got.isEmpty(), "the one fill is taken")
        w.asksAFill("a login pick right after it asks")
    }

    @Test fun aFillUnlockNamingNoRequesterAsksAtTheShopsPick_theSameUnlockBoundToTheShopGoesAtOnce() = runBlocking<Unit> {
        // One world and one unlock road; only the requester the fill unlock names differs. Before each fresh unlock the
        // clock passes the grace, so no earlier yes covers the pick that follows it.
        val (w, s) = world()
        suspend fun fillUnlock(requester: FillRequester?) {
            w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
            w.app.lock()
            val fill = assertNotNull(w.app as? UnlockForFilling)
            assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, requester = requester))
        }

        // The twin: an unlock bound to the shop hands the shop's login pick at once.
        fillUnlock(shop)
        val twin = w.pickLogin(s.loginId)
        w.noAsk("an unlock bound to the shop is the yes for the shop's one pick")
        assertEquals(AskCanary.PASSWORD, twin.single()?.password, "bound to the shop: the values, at once")

        // Bound to no requester, as a passkey unlock is: the shop's pick within the grace asks first.
        fillUnlock(null)
        val login = w.pickLogin(s.loginId)
        assertTrue(login.isEmpty(), "bound to no requester: nothing before the yes")
        w.asksAFill("bound to no requester: the shop's pick asks")
        w.yes()
        assertEquals(AskCanary.PASSWORD, login.single()?.password, "after the yes, the values once")

        // The same for a card pick, after a fresh unlock each time.
        fillUnlock(shop)
        assertEquals(AskCanary.CARD_NUMBER, w.pickCard(s.cardId).single()?.number, "bound to the shop: the card, at once")
        w.noAsk("an unlock bound to the shop is the yes for the shop's one card pick")
        fillUnlock(null)
        val card = w.pickCard(s.cardId)
        assertTrue(card.isEmpty(), "bound to no requester: no card before the yes")
        w.asksAFill("bound to no requester: the shop's card pick asks")
        w.yes()
        assertEquals(AskCanary.CARD_NUMBER, card.single()?.number, "after the yes, the card, once")
    }

    @Test fun aBlankPackageBindsNothing_aPickByTheSameBlankRequesterAsks_whileAnAppsOwnFormGoesAtOnce() = runBlocking<Unit> {
        // One world and one unlock road; only the package the fill unlock names differs. Before each fresh unlock the
        // clock passes the grace, so no earlier yes covers the pick that follows it.
        val (w, s) = world()
        suspend fun fillUnlock(requester: FillRequester) {
            w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
            w.app.lock()
            val fill = assertNotNull(w.app as? UnlockForFilling)
            assertEquals(VaultUnlockResult.DONE, fill.unlockForFilling(assertNotNull(w.app.snapshot.locked), RestoredStopRig.STRONG, requester = requester))
        }

        // The twin: an app's own form (a package, no site) binds that app; its pick goes at once.
        val app = FillRequester("com.example.shop", null)
        fillUnlock(app)
        assertEquals(AskCanary.PASSWORD, w.pickLogin(s.loginId, app).single()?.password, "bound to the app: the values, at once")
        w.noAsk("an unlock bound to the app is the yes for the app's one pick")

        // A blank package (a structure that named no app) binds nothing, not even a pick by the same blank requester.
        val blank = FillRequester("", null)
        fillUnlock(blank)
        val got = w.pickLogin(s.loginId, blank)
        assertTrue(got.isEmpty(), "a blank package binds nothing: nothing before the yes")
        w.asksAFill("a pick by a blank package asks, even after an unlock that named the same blank package")
        w.yes()
        assertEquals(AskCanary.PASSWORD, got.single()?.password, "after the yes, the values once")
    }
}
