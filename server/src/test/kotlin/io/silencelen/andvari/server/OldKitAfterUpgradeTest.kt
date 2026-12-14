package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.server.KitUpgradeSteps.assertInvalidTicket
import io.silencelen.andvari.server.KitUpgradeSteps.kitCommit
import io.silencelen.andvari.server.KitUpgradeSteps.kitTicket
import io.silencelen.andvari.server.KitUpgradeSteps.kitVerify
import io.silencelen.andvari.server.KitUpgradeSteps.upgrade
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The upgrade mail says the old recovery kit no longer works, and that holds (spec 03 §2.2, §12): after the upgrade
 * an old-form kit is refused at the kit's verify and at its commit, and it does not come back even if something later
 * writes the account's sign-in verifier in the old form again.
 */
class OldKitAfterUpgradeTest {
    @Test
    fun afterTheUpgrade_theOldKitIsRefusedAtVerifyAndCommit_evenIfTheVerifierGoesBackToTheOldForm() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "kit-after-upgrade@example.org")
        val rak = SigninKit.legacyKit(s, a.userId)
        val early = kitTicket(c, s, a.email, rak)
        upgrade(c, s, a)
        val r32 = kitVerify(c, s, a.email, rak)
        assertEquals(401, r32.status, "row 32 with the old kit after the upgrade: ${r32.body}")
        assertTrue("\"invalid_credentials\"" in r32.body, r32.body)
        assertInvalidTicket(kitCommit(c, s, early), "row 33 with the old kit's ticket after the upgrade")
        // Whatever writes an old-form sign-in verifier later, the old kit does not come back.
        SigninKit.setVerifier(s, a.userId, ServerCrypto.hashVerifier(a.authKey))
        val again = kitVerify(c, s, a.email, rak)
        assertEquals(401, again.status, "row 32 with the old kit once the verifier is in the old form again: ${again.body}")
        assertTrue("\"invalid_credentials\"" in again.body, again.body)
    }
}
