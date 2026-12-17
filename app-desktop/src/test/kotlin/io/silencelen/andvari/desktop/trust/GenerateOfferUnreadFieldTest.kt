package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password saves the login again through its kept form: the notes and the two-step secret
 * are written back as stored, never read, so the offer saves even where the ask would not hand a value out, and it records
 * no use. A kept form that cannot be opened, or a password it could not make, stops it: the offer fails with the
 * went-wrong line and saves nothing. An empty password is never saved over the login's own and said to be saved.
 */
class GenerateOfferUnreadFieldTest {
    /** A login with notes and a two-step secret, and vault health's offer of a new password standing for it. */
    private class Bed {
        val fake = FakeVaultContent()
        val bank: String = fake.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", notes = NOTES, login = LoginData(username = "ana", password = OLD_PW, uris = listOf("https://bank.example"), totp = TOTP)),
        )

        init {
            fake.openHealth()
            fake.startCheckRun(false)
            assertEquals(bank, fake.state.health?.run?.itemId, "bed: the check run starts on the login")
            val r = runBlocking { fake.recordCheck(bank, "bad") }
            assertFalse(r is ActionResult.Failed, "bed: the answer that the site refused the password is recorded: $r")
            assertEquals(bank, fake.state.health?.offerBad?.itemId, "bed: vault health offers a new password for the login")
        }

        /** The uses recorded before the offer is taken. */
        val usesBefore: List<String> = fake.recordedUses.toList()
    }

    /**
     * [inner] where, with [askCloses], the ask does not pass (every road that hands out a secret's value answers nothing,
     * as outside a grace with no yes given; each asking is counted in [asked]); with [noForm], no kept form is handed out;
     * and every password made blank where [blank]. Its login saves are kept in [saves].
     */
    private class Faulty(private val inner: VaultContent, private val askCloses: Boolean, private val noForm: Boolean, private val blank: Boolean) : VaultContent by inner {
        val saves = ArrayList<LoginInput>()
        val asked = ArrayList<String>()

        override fun revealSecret(itemId: String, field: SecretField): String? {
            if (!askCloses) return inner.revealSecret(itemId, field)
            asked += "show $field"
            return null
        }

        override fun previousPassword(itemId: String, index: Int): String? {
            if (!askCloses) return inner.previousPassword(itemId, index)
            asked += "earlier password"
            return null
        }

        override fun oneTimeCode(itemId: String): io.silencelen.andvari.core.app.OneTimeCode? {
            if (!askCloses) return inner.oneTimeCode(itemId)
            asked += "code"
            return null
        }

        override fun keptLoginForm(itemId: String): LoginInput? = if (noForm) null else inner.keptLoginForm(itemId)

        override fun generatePassword(settings: GeneratorSettings): String = if (blank) "" else inner.generatePassword(settings)

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            saves += input
            return inner.saveLogin(itemId, input, vaultId)
        }
    }

    /** The offer taken over a fresh bed through [Faulty]: what it showed, and the bed and the content after it. */
    private fun take(askCloses: Boolean = false, noForm: Boolean = false, blank: Boolean = false): Triple<List<NewPasswordShown>, Bed, Faulty> {
        val bed = Bed()
        assertTrue(bed.fake.itemDetail(bed.bank)?.hasTotp == true, "control: the login has a two-step secret")
        val c = Faulty(bed.fake, askCloses, noForm, blank)
        val shown = ArrayList<NewPasswordShown>()
        runBlocking { takeNewPasswordOffer(c, bed.bank) { shown += it } }
        return Triple(shown, bed, c)
    }

    private fun assertFailedAndUntouched(shownBedContent: Triple<List<NewPasswordShown>, Bed, Faulty>, what: String) {
        val (shown, bed, c) = shownBedContent
        assertEquals(listOf(NewPasswordStep.FAILED), shown.map { it.step }, "$what: the offer fails")
        assertEquals(UiText.ph(Placeholder.SOMETHING_WENT_WRONG).shown(), shown.single().failure, "$what: with the went-wrong line, no new words")
        assertNull(shown.single().password, "$what: no new password is held for the editor")
        assertTrue(c.saves.isEmpty(), "$what: nothing is saved: ${c.saves.size} saves")
        assertEquals(OLD_PW, bed.fake.revealSecret(bed.bank, SecretField.PASSWORD), "$what: the password is kept")
        assertEquals(NOTES, bed.fake.revealSecret(bed.bank, SecretField.NOTES), "$what: the notes are kept")
        assertEquals(TOTP, bed.fake.revealSecret(bed.bank, SecretField.TOTP_SECRET), "$what: the two-step secret is kept")
    }

    @Test
    fun aKeptFormThatCannotBeOpenedFailsTheOfferAndSavesNothing() = assertFailedAndUntouched(take(noForm = true), "no kept form")

    @Test
    fun aBlankNewPasswordFailsTheOfferAndSavesNothing() = assertFailedAndUntouched(take(blank = true), "a blank new password")

    @Test
    fun withAnAskThatDoesNotPassTheOfferSavesKeepsNotesAndTheTwoStepSecretAndRecordsNoUse() {
        val (shown, bed, c) = take(askCloses = true)
        assertEquals(listOf(NewPasswordStep.SAVED_THEN_SITE), shown.map { it.step }, "the offer saves where the ask would hand out nothing")
        assertEquals(emptyList(), c.asked, "the offer asks for no secret's value")
        // Read before any check below reads a value (each such read is a use).
        assertEquals(bed.usesBefore, bed.fake.recordedUses, "the offer records no use")
        val made = c.saves.single().password
        assertTrue(made.isNotEmpty(), "control: the save carries the new password")
        assertEquals(made, bed.fake.revealSecret(bed.bank, SecretField.PASSWORD), "the new password is saved")
        assertEquals(NOTES, bed.fake.revealSecret(bed.bank, SecretField.NOTES), "the notes are kept byte for byte")
        assertEquals(TOTP, bed.fake.revealSecret(bed.bank, SecretField.TOTP_SECRET), "the two-step secret is kept byte for byte")
    }

    @Test
    fun withEveryFieldReadTheOfferStillSavesAndKeepsThem() {
        val (shown, bed, c) = take()
        assertEquals(listOf(NewPasswordStep.SAVED_THEN_SITE), shown.map { it.step }, "control: the offer saves")
        assertEquals(1, c.saves.size, "one save")
        assertEquals(NOTES, bed.fake.revealSecret(bed.bank, SecretField.NOTES), "the notes are kept")
        assertEquals(TOTP, bed.fake.revealSecret(bed.bank, SecretField.TOTP_SECRET), "the two-step secret is kept")
    }

    private companion object {
        const val OLD_PW = "old-pw-fake"
        const val NOTES = "door code 4417"
        /** In the form a save keeps it in, so a kept secret reads the same after a save. */
        const val TOTP = "otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP"
    }
}
