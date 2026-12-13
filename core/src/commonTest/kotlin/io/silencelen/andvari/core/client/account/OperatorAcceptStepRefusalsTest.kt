package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * What the accept step refuses besides a chain that does not verify: an account the verified head already names as the
 * operator, and on a public instance an account that owns shared vaults (the server's own reason to refuse it as the
 * new operator). Its window is 24 hours.
 */
class OperatorAcceptStepRefusalsTest {
    private val crypto = createCryptoProvider()

    @Test fun theOperatorItselfGetsNoAcceptance() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val r = OperatorAcceptStep.make(crypto, e.session.account, e.trust, e.instance.origin, { e.instance.now })
        assertEquals(OperatorAcceptResult.AlreadyOperator, r)
    }

    @Test fun onAPublicInstanceAnAccountThatOwnsSharedVaultsGetsNoAcceptance() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto, InstanceKind.PUBLIC)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        suspend fun make(owned: Long?): OperatorAcceptResult {
            val account = heir.opened(e.instance.instanceId)
            try {
                return OperatorAcceptStep.make(crypto, account, e.instance.pinnedTrust(MemoryDeviceState()), e.instance.origin, { e.instance.now }, owned)
            } finally {
                account.wipe()
            }
        }
        assertEquals(OperatorAcceptResult.OwnsSharedVaults, make(1))
        assertIs<OperatorAcceptResult.Made>(make(0))
        assertIs<OperatorAcceptResult.Made>(make(null), "an unknown count is left to the server's own refusal")
    }

    @Test fun onAPrivateInstanceOwnedSharedVaultsDoNotStopTheStep() = runBlocking<Unit> {
        val e = AcceptRig.operator(crypto)
        val heir = AcceptPerson(crypto, AcceptRig.HEIR)
        val account = heir.opened(e.instance.instanceId)
        val now = e.instance.now
        val made = try {
            assertIs<OperatorAcceptResult.Made>(OperatorAcceptStep.make(crypto, account, e.instance.pinnedTrust(MemoryDeviceState()), e.instance.origin, { now }, 3))
        } finally {
            account.wipe()
        }
        assertEquals(now, made.fields.issuedAt)
        assertEquals(now + 86_400_000L, made.fields.expiresAt, "a window of 24 hours")
        assertEquals(heir.userId, made.fields.operator)
    }
}
