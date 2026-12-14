package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertFails

/** The stand-in server's body check finds an old sign-in field at any depth, in objects and in arrays. */
class FakeProofsFieldCheckTest {
    private val proofs = FakeProofs(createCryptoProvider(),"https://vault.example.com")

    @Test
    fun aTopLevelOldFieldFails() {
        assertFails { proofs.assertNoAuthKeyField("""{"email":"a@example.com","authKey":"k1"}""") }
    }

    @Test
    fun aNestedOldFieldFails() {
        assertFails { proofs.assertNoAuthKeyField("""{"memberRecovery":{"recoveryAuthKey":"k1","recoverySignPub":"p"}}""") }
        assertFails { proofs.assertNoAuthKeyField("""{"outer":{"inner":{"newAuthKey":"k1"}}}""") }
    }

    @Test
    fun anOldFieldInsideAnArrayFails() {
        assertFails { proofs.assertNoAuthKeyField("""{"rows":[{"id":1},{"authKey":"k1"}]}""") }
        assertFails { proofs.assertNoAuthKeyField("""[{"a":[[{"AuthKey":"k1"}]]}]""") }
    }

    @Test
    fun aBodyWithNoOldFieldPasses() {
        proofs.assertNoAuthKeyField("""{"memberRecovery":{"recoverySignPub":"p"},"rows":[{"authPub":"q"}],"note":"authKey"}""")
        proofs.assertNoAuthKeyField(null)
    }
}
