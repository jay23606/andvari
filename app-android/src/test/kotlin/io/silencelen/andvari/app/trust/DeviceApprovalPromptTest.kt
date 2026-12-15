package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Approving a new device asks for the master password and shows no prompt of the phone's own: the fingerprint or face
 * approval, and its prompt titled for the device being added, are gone. The key store's confirmation prompt, which the
 * shared code still asks for its other confirmations, says the reason it is given and never "Unlock".
 */
class DeviceApprovalPromptTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun approvable(): Triple<FakeAppApi, TrustModel, DeviceLinkHost.Approvable> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_TYPE_DIGITS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        val typing = assertIs<DeviceLinkHost.TypeDigits>(assertNotNull(api.snapshot.account).deviceLink)
        m.run({ devices.submitDeviceDigits(typing, api.script.joiningDeviceCode) })
        return Triple(api, m, assertIs(assertNotNull(api.snapshot.account).deviceLink))
    }

    @Test
    fun theApprovalHasNoPromptTitleAndTheKeyStoreSaysTheReasonItIsGiven() {
        val screens = src("DevicesScreens.kt")
        assertFalse("deviceApprovalReason" in screens || "DEVICE_APPROVAL_PROMPT" in screens, "no prompt title for the approval: it takes the master password")
        val reason = "Add Pixel (android)?"
        assertEquals(reason, AndroidKeyWrap.confirmTitle(reason), "the key store's prompt says the reason it was given")
        assertFalse(AndroidKeyWrap.confirmTitle(reason).contains("Unlock"))
    }

    @Test
    fun withNoReasonThePromptStillSaysAnApprovalNeverAnUnlock() {
        for (r in listOf(null, "", "   ")) {
            val t = AndroidKeyWrap.confirmTitle(r)
            assertEquals(AndroidKeyWrap.CONFIRM_TITLE, t)
            assertFalse(t == AndroidKeyWrap.UNLOCK_TITLE || t.contains("Unlock"))
        }
    }

    @Test
    fun theConfirmationUsesTheUnlocksOneCipherFlowUnderItsOwnTitle() {
        val wrap = src("AndroidKeyWrap.kt")
        assertTrue(wrap.contains("override suspend fun open(slot: String, sealed: ByteArray, aad: ByteArray): KeyWrapOpen = openUnder(slot, sealed, aad, UNLOCK_TITLE)"))
        assertTrue(
            wrap.contains("override suspend fun openToConfirm(slot: String, sealed: ByteArray, aad: ByteArray, reason: String?): KeyWrapOpen =\n        openUnder(slot, sealed, aad, confirmTitle(reason))"),
            "the shared code's call is answered, not left to its default (which shows the unlock prompt)",
        )
        val flow = wrap.substringAfter("private suspend fun openUnder(").substringBefore("override fun destroy(")
        assertTrue(flow.contains("authenticate(a, cipher, title)"), "the prompt's title is the caller's")
        assertTrue(flow.contains("Cipher.DECRYPT_MODE") && flow.contains("auth.cipher.doFinal(parsed.second)"), "the same cipher opens the same sealed bytes")
        assertEquals(1, Regex("authenticate\\(a, cipher, UNLOCK_TITLE\\)").findAll(wrap).count() + Regex("authenticate\\(a, cipher, title\\)").findAll(wrap).count(), "one prompt for opening")
    }

    @Test
    fun theScreenOffersNoFingerprintOrFaceAndThePasswordApproves() {
        val (api, m, host) = approvable()
        assertTrue(host.biometricsOffered, "the fake's account has quick unlock")
        approveDeviceFromCard(m, ApproveCard().also { it.type(FakeScenes.PASSWORD) }, host, api.snapshot.busy)
        assertIs<DeviceLinkHost.Approved>(assertNotNull(api.snapshot.account).deviceLink)

        val view = src("DevicesScreens.kt").substringAfter("is DeviceLinkHost.Approvable ->").substringBefore("is DeviceLinkHost.Approved ->")
        assertFalse(view.contains("biometricsOffered"), "quick unlock does not change the card")
        assertFalse(view.contains("approveWithBiometrics"), "no fingerprint or face press")
        assertTrue(view.contains("approveDeviceFromCard(model, card, host, s.busy)"), "the password is the one way")
    }
}
