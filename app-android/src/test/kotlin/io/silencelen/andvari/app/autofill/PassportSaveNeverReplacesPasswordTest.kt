package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.trust.AndroidSaveQueue
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A passport number typed on a booking page must never replace the stored password. Core replaces the stored
 * password of a login with the same site and user name by itself, from whatever the save queue holds, so the
 * service must offer no save from such a field and queue nothing from it; where the form also has a real password
 * field, what is queued is that field's value. Controls: a real password change, on a page and in an app, is still
 * offered and queued with the new password.
 */
class PassportSaveNeverReplacesPasswordTest {
    private val base = Files.createTempDirectory("pass-words").toFile()
    private val crypto = createCryptoProvider()
    private val keys = crypto.boxKeypairFromSeed(ByteArray(32) { 9 })

    @AfterTest
    fun cleanup() {
        base.deleteRecursively()
    }

    private fun queue(): AndroidSaveQueue = AndroidSaveQueue(File(Files.createTempDirectory(base.toPath(), "q").toFile(), "save-queue")).also { q ->
        q.publish("""{"v":2,"origin":"https://vault.example.com","userId":"user-one","identityPub":"${Bytes.toB64(keys.publicKey)}"}""".encodeToByteArray())
    }

    private class Ran(val offered: Boolean, val creds: SavedCredentials, val outcome: AutofillSave.Outcome, val queued: Int)

    /** The service's path for one submitted form: the save trigger, the extractor, then the queue. */
    private fun submit(case: String): Ran {
        val f = PassWordsRig.form(case)
        val pkg = if (f.isHtml) PassWordsRig.BROWSER_PACKAGE else PassWordsRig.APP_PACKAGE
        val offered = PassWordsSeam.saveRequired(PassWordsSeam.formOf(f.fields.map { it.row }, pkg)).isNotEmpty()
        val creds = PassWordsSeam.extract(f.fields.map { it.row to it.value }, pkg)
        val q = queue()
        val outcome = PassWordsSeam.queueCapture(q, crypto, creds, verifiedBrowser = f.isHtml)
        return Ran(offered, creds, outcome, q.entries().size)
    }

    @Test
    fun aBookingPageWithAPassportFieldOffersNoSaveAndQueuesNothing() {
        val r = submit("booking page")
        assertEquals(false, r.offered, "no Save to andvari: the form has no password field")
        assertNull(r.creds.password, "the passport number is not the password")
        assertEquals(AutofillSave.Outcome.REFUSED, r.outcome)
        assertEquals(0, r.queued, "nothing queued, so the stored password cannot be replaced")
    }

    @Test
    fun anAppsPassengerScreenOffersNoSaveAndQueuesNothing() {
        val r = submit("native passenger screen")
        assertEquals(false, r.offered)
        assertNull(r.creds.password)
        assertEquals(0, r.queued)
    }

    @Test
    fun aPassportFieldAboveTheRealPasswordIsNeverWhatIsCaptured() {
        for (case in listOf("passport above the password", "password with passport and passenger below")) {
            val r = submit(case)
            assertNotEquals("998877", r.creds.password, case)
            assertEquals("new-pw", r.creds.password, case)
            assertEquals(AutofillSave.Outcome.QUEUED, r.outcome, case)
        }
    }

    @Test
    fun aRealPasswordChangeIsStillOfferedAndQueuedWithTheNewPassword() {
        for (case in listOf("change password", "plain sign-in", "shown password with its hint", "native sign-in")) {
            val r = submit(case)
            assertTrue(r.offered, "$case: save offered")
            assertEquals("new-pw", r.creds.password, case)
            assertEquals("traveller@example.com", r.creds.username, case)
            assertEquals(AutofillSave.Outcome.QUEUED, r.outcome, case)
            assertEquals(1, r.queued, case)
        }
    }
}
