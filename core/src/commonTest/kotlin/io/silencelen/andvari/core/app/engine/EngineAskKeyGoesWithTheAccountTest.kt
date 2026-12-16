package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256Spki
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ask key's public key goes with the account it was kept for: when the account is deleted from this device, and
 * when its server is forgotten, nothing of it stays in the device's secure state.
 */
class EngineAskKeyGoesWithTheAccountTest {
    private suspend fun phoneWithAKeptKey(): AskWorld {
        val w = AskWorld(AppPlatform.ANDROID, quick = true)
        w.start()
        w.signUp()
        val s = w.seed()
        w.turnOnQuickUnlock()
        assertTrue(w.app.keepAskPublicKey(P256Spki.write(P256.generate().publicKey)), "the ask key is kept")
        w.request(s.loginId)
        assertEquals(AskMethod.BIOMETRIC, w.asking().method, "with the key kept, the ask is by fingerprint")
        w.gate.cancelAsk()
        assertTrue(keptKeys(w).isNotEmpty(), "the kept key is in the device's secure state")
        return w
    }

    private fun keptKeys(w: AskWorld): List<String> = w.secure.keys().filter { it.startsWith(KEPT_KEY_PREFIX) }

    @Test fun deletingTheAccountTakesItsAskKey() = runBlocking<Unit> {
        val w = phoneWithAKeptKey()
        w.instance.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":[],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        w.instance.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, w.app.settings.openDeletion(), "the deletion screen opens")
        val account = assertNotNull(w.app.snapshot.account)
        assertEquals(DeletionResult.DONE, w.app.settings.deleteAccount(assertNotNull(account.deletion), RestoredStopRig.EMAIL, RestoredStopRig.STRONG, null))
        assertEquals(emptyList(), keptKeys(w), "the deleted account's ask key is gone")
    }

    @Test fun forgettingTheServerTakesTheAskKeyOfItsAccount() = runBlocking<Unit> {
        val w = phoneWithAKeptKey()
        val instance = assertNotNull(w.app.snapshot.instance)
        val check = w.app.instance.forgetServerCheck(instance)
        val result = if (check?.needsConfirmation == true) w.app.instance.forgetServerConfirmed(check) else w.app.instance.forgetServer(instance)
        assertEquals(PlainResult.DONE, result, "the server is forgotten")
        assertEquals(emptyList(), keptKeys(w), "the forgotten server's account has no ask key left")
    }

    private companion object {
        /** Where the engine keeps an account's ask key in the secure state. */
        const val KEPT_KEY_PREFIX = "askAgain.publicKey."
    }
}
