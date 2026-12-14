package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.LoginDevice
import io.silencelen.andvari.core.model.wire.LoginRequest
import io.silencelen.andvari.core.model.wire.MemberRecoveryBlock
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * The stand-in server that the shared code's tests sign in against answers as the real one does: a sign-in without a
 * proof is refused, even one that carries the very key the account was made with. Only a liar built on purpose
 * ([FakeInstance.takesAnySignIn]) opens an account on a proof it did not check.
 */
class FakeInstanceRefusesOldSignInTest {
    private val crypto = createCryptoProvider()
    private val email = "alice@example.com"
    private val oldKey = "k-old"

    private fun withAccount(instance: FakeInstance): FakeInstance = instance.also {
        it.accounts[email] = FakeInstance.Account(
            "11111111-1111-4111-8111-111111111111", oldKey, "salt", KdfParams.DEFAULT, "wrapped", "seed", "identity", null, null,
            MemberRecoveryBlock("piece"), "22222222-2222-4222-8222-222222222222",
        )
    }

    private fun unsignedSignIn(): String =
        WireJson.json.encodeToString(LoginRequest.serializer(), LoginRequest(email, oldKey, LoginDevice("linux", "Desk", "dev-a1")))

    @Test fun theDefaultStandInRefusesASignInWithoutAProofEvenWithTheAccountsOldKey() = runBlocking<Unit> {
        val instance = withAccount(FakeInstance(crypto))
        assertFalse(instance.takesAnySignIn, "the stand-in checks every proof unless a test builds the liar")
        val r = instance.call(WireRoute.LOGIN, bodyJson = unsignedSignIn(), decode = { it })
        val refused = assertIs<WireResult.Refused>(r, "an unsigned sign-in opens nothing")
        assertEquals(401, refused.status)
    }
}
