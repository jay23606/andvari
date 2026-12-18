package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Settings' two questions that guard an act that cannot be taken back (the sign-out's second step, the forget question
 * after a deletion of unknown outcome) go at the press of Settings' first section, as they go at Back: the page opened
 * inside Settings' sheet stands over Settings, and no question stands undrawn under it. Once that page's way back brings
 * Settings again, neither question stands, and a yes kept from before acts on nothing, however long the page stood.
 */
class IphoneSettingsPagesQuestionsTest {
    private class Bed {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        var t = 5_000L
        val m = model(api, crashes, clock = { t })
        val screens = IphoneScreens(m, crashes.scope, {})
        val a = screens.actions

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back(id: String) {
            assertIs<IphoneRow.Back>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun settings() {
            a.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        /** Whether either question stands. */
        fun asked(): Boolean = a.signOutAskShown.step != SignOutStep.CLOSED || a.forgetUnknownAsked != null

        /** The sign-out's second step open on Settings, a change waiting: its yes as drawn. */
        fun signOutSecond(): IphoneRow.Press {
            api.fake.offlineSave("Bank")
            seen()
            settings()
            a.openSignOutAsk()
            seen()
            a.confirmSignOutAsk()
            seen()
            assertEquals(SignOutStep.SECOND, a.signOutAskShown.step, "the bed: the second step")
            return press(SIGN_OUT_YES)
        }

        /** The forget question of the card Delete account after a deletion of unknown outcome: its yes as drawn. */
        fun forgetAsked(): IphoneRow.Press {
            settings()
            val session = assertNotNull(api.fake.session, "the bed: a session")
            for (v in session.account.vaults) v.purgeAtMs = 1L
            session.account.isOperator = false
            tap(OPEN)
            assertNotNull(api.snapshot.account?.deletion, "the bed: the card open")
            session.deletionUnknown = true
            api.fake.script.deletionOutcomeUnknown = true
            api.fake.publish()
            seen()
            assertNotNull(m.forgetUnknownCheck(), "the bed: the engine's offer")
            tap(OFFER)
            assertNotNull(a.forgetUnknownAsked, "the bed: the question open")
            return press(YES)
        }

        /** A kept yes of either question, and the sign-out's yes by its action too, act on nothing. */
        fun keptYesDoesNothing(kept: IphoneRow.Press, what: String) {
            kept.tap.press(emptyMap())
            a.confirmSignOutAsk()
            assertEquals(0, api.count("signOut"), "$what: nobody signed out")
            assertEquals(0, api.count("forgetUnknown"), "$what: nothing forgotten")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$what: the vault stays open")
        }

        /** Settings is the page drawn again, with neither question and with both of their presses. */
        fun settingsWithNoQuestion(what: String, forget: Boolean) {
            assertTrue(m.settingsOnShow(), "$what: Settings again")
            assertFalse(asked(), "$what: no question stands")
            val ids = ids()
            assertTrue(IphoneVaultRows.SETTINGS_TITLE in ids, "$what: Settings is drawn: $ids")
            assertFalse(SIGN_OUT_ASK in ids, "$what: the sign-out question is not drawn")
            assertFalse(FORGET in ids, "$what: the forget question is not drawn")
            press(SIGN_OUT)
            if (forget) press(OFFER)
        }
    }

    private companion object {
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        const val SIGN_OUT = "vault.settings.signOut"
        const val SIGN_OUT_ASK = "vault.settings.signOutAsk"
        const val SIGN_OUT_YES = "vault.settings.signOutAsk.yes.second"
        const val OPEN = "vault.settings.deletion.open"
        const val FORGET = "vault.settings.deletion.forget"
        const val OFFER = "vault.settings.deletion.forget.offer"
        const val YES = "vault.settings.deletion.forget.yes"
        val QUESTIONS = listOf("signOut", "forget")
    }

    private fun ask(b: Bed, question: String): IphoneRow.Press = when (question) {
        "signOut" -> b.signOutSecond()
        "forget" -> b.forgetAsked()
        else -> error(question)
    }

    /** [page]'s press in Settings' first section with [question] open on Settings, the page standing a while, then its way back. */
    private fun atThePress(page: SettingsPage, question: String) {
        val what = "$question, ${page.what}"
        val b = Bed()
        val kept = ask(b, question)
        b.tap(page.press)
        assertFalse(b.asked(), "$what: gone at the press")
        val drawn = page.back in b.ids()
        // The Trash is read from the server, which may not answer in these beds: there only the question's end is read.
        if (page.press != IphoneVaultRows.SETTINGS_PAGES_TRASH) assertTrue(drawn, "$what: the page inside Settings: ${b.ids()}")
        b.t += HOLD * 2
        b.seen()
        assertFalse(b.asked(), "$what: still gone while the page stands")
        if (drawn) b.back(page.back)
        assertFalse(page.stands(b.m), "$what: the page left")
        b.settingsWithNoQuestion(what, question == "forget")
        b.keptYesDoesNothing(kept, what)
        b.crashes.none()
    }

    /** Attack: a question of Settings left standing under the Sharing page opened from Settings, its kept yes acting later. */
    @Test
    fun sharingsPressTakesSettingsQuestionsAndAKeptYesDoesNothing() {
        for (question in QUESTIONS) atThePress(SettingsPages.ALL[0], question)
    }

    /** Attack: a question of Settings left standing under Password health opened from Settings, its kept yes acting later. */
    @Test
    fun passwordHealthsPressTakesSettingsQuestionsAndAKeptYesDoesNothing() {
        for (question in QUESTIONS) atThePress(SettingsPages.ALL[1], question)
    }

    /** Attack: a question of Settings left standing under the Trash opened from Settings, its kept yes acting later. */
    @Test
    fun theTrashsPressTakesSettingsQuestionsAndAKeptYesDoesNothing() {
        for (question in QUESTIONS) atThePress(SettingsPages.ALL[2], question)
    }

    /** Attack: a question of Settings left standing under the import's first page opened from Settings, its kept yes acting later. */
    @Test
    fun theImportsPressTakesSettingsQuestionsAndAKeptYesDoesNothing() {
        for (question in QUESTIONS) atThePress(SettingsPages.ALL[3], question)
    }
}
