package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KemFaultProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.trust.PinAsHeld
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * A fault of the platform's ML-KEM engine through the vault-log engine, over [SentPlaceBed]'s trimmed server, with a
 * provider whose ML-KEM fails while every other call is the real one:
 *
 * - at an addition, an engine that throws while it encapsulates (the contact's keys passed every check), and a platform
 *   with no ML-KEM engine, end as the generic failure, never as "connect again": no entry, no grant, nothing held. Once
 *   the engine works again, the same addition goes through;
 * - at adoption, a platform with no ML-KEM engine is the refused grant, as an engine that throws while it decapsulates
 *   is: no key is taken, nothing is posted or signed, and asking again gives the same answer.
 */
class HybridGrantEngineFaultTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 60_000L
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val MEMBER = "22222222-2222-4222-8222-222222222222"

        /** The log engine's reason for an addition whose seal failed for a cause that is not the contact's keys. */
        const val SEAL_FAILED = "seal_failed"
        const val ENGINE_THROWS = "the engine throws"
        const val NO_ENGINE = "no ML-KEM engine on this platform"
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    private val owner = Person(crypto, OWNER, 41)
    private val member = Person(crypto, MEMBER, 42)
    private fun kemOf(seed: Int): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed.toByte() })
    private val ownerKem = kemOf(41)
    private val memberKem = kemOf(42)

    private fun pinOf(p: Person, kem: KeyPairBytes) = PinAsHeld(p.pub, true, kem.publicKey, crypto.sha256(kem.publicKey))

    private fun engineOf(server: Server, p: Person, kem: KeyPairBytes, pins: Map<String, PinAsHeld?>, provider: CryptoProvider = crypto): StoredVaultLogs =
        S.engine(
            p.userId, p.sign, p.box, kem, p.uvk, server.client(p.userId), provider, MemoryDeviceState(), SharedState(),
            S.host({ v -> server.grants[v to p.userId] }, { u -> pins[u] }), { now },
        )

    @Test
    fun anEngineFaultInTheAddsSeal_isTheGenericFailure_neverConnectAgain_andNothingIsSignedSentOrHeld() = bounded {
        for (fault in listOf(ENGINE_THROWS, NO_ENGINE)) {
            val server = Server()
            val kem = KemFaultProvider(crypto)
            val a = engineOf(server, owner, ownerKem, mapOf(MEMBER to pinOf(member, memberKem)), kem)
            val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
            now += 1000
            if (fault == ENGINE_THROWS) kem.encapsThrows = true else kem.noEngine = true
            val appends = server.appends
            val calls = kem.encapsCalls

            val out = a.append(v, LogAction.Add(MEMBER, "writer"))
            assertEquals(SEAL_FAILED, assertIs<AppendOutcome.NotAllowed>(out, "$fault: refused on the device").reason, "$fault: the generic failure")
            if (fault == ENGINE_THROWS) assertEquals(calls + 1, kem.encapsCalls, "$fault: the contact's keys passed every check and the engine was reached")
            assertEquals(appends, server.appends, "$fault: no request was sent")
            assertEquals(1, server.logs.getValue(v).size, "$fault: the log holds the genesis only")
            assertNull(server.grants[v to MEMBER], "$fault: no grant row")
            assertNull(a.heldChange(v), "$fault: nothing is held to be sent later")

            // The engine works again: the same addition goes through, so the contact's keys were never the cause.
            kem.encapsThrows = false
            kem.noEngine = false
            assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(MEMBER, "writer")), "$fault: added once the engine works")
        }
    }

    @Test
    fun adoptionOnAPlatformWithNoMlKemEngine_isTheRefusedGrant_asAnEngineFaultIs_andNothingIsKept() = bounded {
        for (fault in listOf(ENGINE_THROWS, NO_ENGINE)) {
            val server = Server()
            val a = engineOf(server, owner, ownerKem, mapOf(MEMBER to pinOf(member, memberKem)))
            val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
            now += 1000
            assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(MEMBER, "writer")))

            val kem = KemFaultProvider(crypto)
            val b = engineOf(server, member, memberKem, mapOf(OWNER to pinOf(owner, ownerKem)), kem)
            assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
            if (fault == ENGINE_THROWS) kem.decapsThrows = true else kem.noEngine = true
            val appends = server.appends
            val wraps = server.selfWraps

            for (look in 1..2) {
                val adoption = b.adoption(v)
                assertEquals("grant_refused", S.adoptionCode(adoption), "$fault, look $look: $adoption")
            }
            assertNull(b.keyFor(v), "$fault: no key is taken")
            assertEquals(wraps, server.selfWraps, "$fault: no copy of the key is posted")
            assertEquals(appends, server.appends, "$fault: nothing is signed into the log")
        }
    }
}
