package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.KitUpgradeSteps.upgrade
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The upgrade (row 96) and the account's kit state (spec 03 §2.2, §12): an old-form kit stops working with the old
 * sign-in, so the account no longer reads as having a confirmed kit; a kit already in the signing form keeps working
 * and stays confirmed.
 */
class KitConfirmedAfterUpgradeTest {
    private fun confirm(s: Services, userId: String) {
        s.db.tx { it.exec("UPDATE users SET recoveryConfirmed=1 WHERE userId=?", userId) }
    }

    private fun confirmedOf(s: Services, userId: String): Boolean =
        s.db.read { c -> c.queryOne("SELECT recoveryConfirmed FROM users WHERE userId=?", userId) { it.bool("recoveryConfirmed") } }!!

    private fun kitVerifierOf(s: Services, userId: String): String? =
        s.db.read { c -> c.queryOne("SELECT recoveryVerifier FROM member_recovery WHERE userId=?", userId) { it.getString(1) } }

    private fun servedConfirmed(body: String): Boolean =
        WireJson.json.decodeFromString(SessionResponse.serializer(), body).accountKeys.recoveryConfirmed

    @Test
    fun anOldFormKit_isRetiredAtTheUpgrade_andTheAccountReadsAsHavingNoConfirmedKit() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "old-kit-confirmed@example.org")
        SigninKit.legacyKit(s, a.userId)
        confirm(s, a.userId)
        val none = SigninKit.seedLegacy(s, "no-kit-at-all@example.org")
        val served = upgrade(c, s, a)
        val servedNoKit = upgrade(c, s, none)
        assertEquals(VerifierForm.RETIRED, kitVerifierOf(s, a.userId), "the old-form kit row is retired")
        assertFalse(confirmedOf(s, a.userId), "the retired kit no longer counts as confirmed")
        assertFalse(servedConfirmed(served), "the upgrade's session answer reads no confirmed kit")
        assertEquals(servedConfirmed(servedNoKit), servedConfirmed(served), "the same kit state as an account that never had a kit")
        assertEquals(confirmedOf(s, none.userId), confirmedOf(s, a.userId), "stored the same as an account that never had a kit")
    }

    @Test
    fun aKitAlreadyInTheSigningForm_keepsItsVerifierAndStaysConfirmed() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "signing-kit-confirmed@example.org")
        SigninKit.signingKit(s, a.userId)
        confirm(s, a.userId)
        val kitBefore = kitVerifierOf(s, a.userId)
        val served = upgrade(c, s, a)
        assertEquals(kitBefore, kitVerifierOf(s, a.userId), "a signing-form kit row is kept as it was")
        assertTrue(confirmedOf(s, a.userId), "a signing-form kit stays confirmed")
        assertTrue(servedConfirmed(served), "the upgrade's session answer reads the kit as confirmed")
    }
}
