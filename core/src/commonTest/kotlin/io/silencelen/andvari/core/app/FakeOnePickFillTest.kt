package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake's one pick of a fill on an Android phone ([FillOnePick]), on the engine's rules: a fill unlock is the yes for
 * ONE fill, at once, bound to the app and the site it was started for. A second pick, a pick from another app or site, a
 * pick after a lock and a pick after a plain unlock all ask, and hand the values once after the yes; a cancelled ask
 * hands null once and a wrong password hands nothing. A card pick takes the same road. A requester whose package is
 * blank binds nothing, while a fill unlock for an app's own form hands that form's pick at once.
 */
class FakeOnePickFillTest {
    private val shop = FillRequester("com.example.shop", "shop.example")

    /** An open vault on an Android phone: one of its logins and one of its cards, with the values each holds. */
    private class World(val app: FakeAppApi, val loginId: String, val login: FillCredential, val cardId: String, val card: CardData)

    private fun world(): World {
        val app = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val c = assertNotNull(app.fakeContent, "the scene opened the vault")
        // One login and one card, seeded with values the test knows; the cases pick them by the ids the seeding hands back.
        val vault = io.silencelen.andvari.core.app.content.FakeVaultContent.PERSONAL_VAULT_ID
        val login = FillCredential("me", "pw")
        val number = "4111111111111111"
        val loginId = c.seedLogin(vault, "Shop", login.username, login.password, "https://shop.example")
        val cardId = c.seedCard(vault, "Visa", number, "07", "31")
        assertEquals(login, c.fillCredential(loginId), "the seeded login fills with the user name and password it was seeded with")
        val f = listOf("name", "number", "expMonth", "expYear", "cvv", "postal").associateWith { c.fillCardField(cardId, it) }
        assertEquals(listOf(number, "07", "31"), listOf(f["number"], f["expMonth"], f["expYear"]), "the seeded card fills with its number")
        val card = CardData(
            cardholderName = f["name"], number = f["number"], expMonth = f["expMonth"], expYear = f["expYear"],
            securityCode = f["cvv"], postalCode = f["postal"],
        )
        return World(app, loginId, login, cardId, card)
    }

    /** Locked, then opened by a fill unlock started for a fill by [by]. */
    private suspend fun openedFor(by: FillRequester?): World {
        val w = world()
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlockForFilling(assertNotNull(w.app.snapshot.locked), PW, by))
        return w
    }

    /** Locked, then opened by a plain unlock: no grace, no one fill. */
    private suspend fun openedPlainly(): World {
        val w = world()
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), PW))
        return w
    }

    /**
     * What one login pick by [by] handed over, in order. The pick goes through [FillOnePick], cast when it runs, so this
     * file also builds where the fake does not take part in it, and fails there at the cast.
     */
    private fun FakeAppApi.pickLogin(itemId: String, by: FillRequester = shop): List<FillCredential?> {
        val app: Any = this
        return ArrayList<FillCredential?>().also { got -> (app as FillOnePick).fillOnePick(itemId, by) { got += it } }
    }

    /** What one card pick by [by] handed over, in order, through [FillOnePick] as [pickLogin] does. */
    private fun FakeAppApi.pickCard(itemId: String, by: FillRequester = shop): List<CardData?> {
        val app: Any = this
        return ArrayList<CardData?>().also { got -> (app as FillOnePick).fillOneCardPick(itemId, by) { got += it } }
    }

    private fun FakeAppApi.asksAFill(why: String) = assertEquals(SecretUse.FILL, assertIs<AskState.Asking>(snapshot.ask, why).use, why)

    /** The yes, by the master password: a phone asks by fingerprint until the person chooses the password. */
    private fun FakeAppApi.yes() {
        useMasterPasswordForAsk()
        answerAskWithPassword(PW.toCharArray())
    }

    @Test fun aFillUnlockHandsItsOnePickAtOnce_withNoAsk() = runBlocking<Unit> {
        val w = openedFor(shop)
        assertEquals(listOf<FillCredential?>(w.login), w.app.pickLogin(w.loginId), "the fill unlock is the yes for its one pick")
        assertNull(w.app.snapshot.ask, "nothing is asked")
    }

    @Test fun aSecondPickAfterTheOneFillAsks_andHandsTheValuesOnceAfterTheYes() = runBlocking<Unit> {
        val w = openedFor(shop)
        assertEquals(listOf<FillCredential?>(w.login), w.app.pickLogin(w.loginId), "the one fill")
        val got = w.app.pickLogin(w.loginId)
        assertEquals(emptyList(), got, "nothing before the yes")
        w.app.asksAFill("the second pick asks")
        w.app.yes()
        assertEquals(listOf<FillCredential?>(w.login), got, "the yes hands the values once")
        assertNull(w.app.snapshot.ask)
    }

    @Test fun aPickFromAnotherAppOrSiteAsks_andLeavesTheOneFillToItsOwn() = runBlocking<Unit> {
        val w = openedFor(shop)
        for (other in listOf(FillRequester("com.example.other", "shop.example"), FillRequester("com.example.shop", "other.example"))) {
            val got = w.app.pickLogin(w.loginId, other)
            assertEquals(emptyList(), got, "a pick by $other hands nothing before a yes")
            w.app.asksAFill("a pick by $other asks")
            w.app.cancelAsk()
            assertTrue(got.all { it == null }, "a cancelled ask for $other hands no values")
        }
        assertEquals(listOf<FillCredential?>(w.login), w.app.pickLogin(w.loginId), "the one fill is still the shop's, at once")
        assertNull(w.app.snapshot.ask)
    }

    @Test fun aLockBetweenTheFillUnlockAndThePickVoidsItsYes() = runBlocking<Unit> {
        val w = openedFor(shop)
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), PW))
        val got = w.app.pickLogin(w.loginId)
        assertEquals(emptyList(), got, "the lock voided the fill unlock's yes")
        w.app.asksAFill("after the lock the pick asks")
        w.app.yes()
        assertEquals(listOf<FillCredential?>(w.login), got, "the yes hands the values once")
    }

    @Test fun afterAPlainUnlockAPickAsks_andHandsTheValuesOnceAfterTheYes() = runBlocking<Unit> {
        val w = openedPlainly()
        val got = w.app.pickLogin(w.loginId)
        assertEquals(emptyList(), got, "nothing before the yes")
        w.app.asksAFill("a pick after a plain unlock asks")
        w.app.yes()
        assertEquals(listOf<FillCredential?>(w.login), got, "the yes hands the values once")
        assertNull(w.app.snapshot.ask)
    }

    @Test fun aCancelledAskHandsNullOnce_andAWrongPasswordHandsNothing() = runBlocking<Unit> {
        val w = openedPlainly()
        val got = w.app.pickLogin(w.loginId)
        w.app.useMasterPasswordForAsk()
        w.app.answerAskWithPassword("not the master password".toCharArray())
        assertEquals(emptyList(), got, "a wrong password hands nothing")
        w.app.asksAFill("the ask stays on show after a wrong password")
        w.app.cancelAsk()
        assertEquals(listOf<FillCredential?>(null), got, "a cancel hands null, once")
        assertNull(w.app.snapshot.ask)
    }

    @Test fun aFillUnlockHandsItsOneCardPickAtOnce_withNoAsk() = runBlocking<Unit> {
        val w = openedFor(shop)
        assertEquals(listOf<CardData?>(w.card), w.app.pickCard(w.cardId), "the fill unlock is the yes for its one pick, a card's too")
        assertNull(w.app.snapshot.ask, "nothing is asked")
    }

    @Test fun aBlankPackageBindsNothing_aPickByTheSameBlankRequesterAsks_whileAnAppsOwnFormGoesAtOnce() = runBlocking<Unit> {
        val blank = FillRequester("", null)
        val w = openedFor(blank)
        val got = w.app.pickLogin(w.loginId, blank)
        assertEquals(emptyList(), got, "a blank package binds nothing: its own pick hands nothing before a yes")
        w.app.asksAFill("a pick by the same blank requester asks")
        w.app.cancelAsk()
        // The plain twin, in the same rig: a fill unlock for an app's own form (its package, no site) hands its pick at once.
        val appsOwnForm = FillRequester("com.example.shop", null)
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlockForFilling(assertNotNull(w.app.snapshot.locked), PW, appsOwnForm))
        assertEquals(listOf<FillCredential?>(w.login), w.app.pickLogin(w.loginId, appsOwnForm), "an app's own form goes at once")
        assertNull(w.app.snapshot.ask)
    }
}
