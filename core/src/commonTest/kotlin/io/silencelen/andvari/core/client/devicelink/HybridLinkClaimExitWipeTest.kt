package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.ML_KEM_NOT_AVAILABLE
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The new device's claim step ends by a throw (the claim request cancelled, the ML-KEM key maker not available, the claim MAC
 * refusing its input): the link is dropped from the engine and its X25519 secret and ML-KEM decapsulation key read zero.
 * A claim that succeeds keeps its link and its secrets until the open; right after a successful open both secrets read zero.
 */
class HybridLinkClaimExitWipeTest {

    /** The claim request is cancelled while it is sent. */
    private fun cancelledClaim(inner: WireClient): WireClient = object : WireClient {
        override val origin: String get() = inner.origin

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> {
            if (route == WireRoute.DEVICE_LINK_CLAIM) throw CancellationException("the claim request was cancelled")
            return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
        }
    }

    private fun nEngine(w: LinkWorld, wrap: (WireClient) -> WireClient = { it }, kem: () -> KeyPairBytes = w.nKeys::ephemeralKem): WireDeviceLinks =
        HybridLinkTestSeam.engine(
            { wrap(tampered(w.server.client(null, it), w.nHooks)) }, w.instance.trust(w.nState), w.nState, w.nSpy, { w.instance.now }, { null },
            KnownDevices(w.nState, w.base), w.nSink, { _, _ -> }, "Pixel 9", "android",
            ephemeral = w.nKeys::ephemeral, ephemeralKem = kem, random = w.nDraws::draw,
        )

    /** The stop code the engine gives the first link it took up; "stale" when it holds no such link. */
    private suspend fun firstLinkHeld(w: LinkWorld, n: WireDeviceLinks): String? =
        n.advance(NewStep.Claimed(w.instance.origin, DeviceLinkToken("n1"))).stopCode()

    private fun assertDroppedAndWiped(w: LinkWorld, n: WireDeviceLinks, kem: List<KeyPairBytes>, how: String) = runBlocking<Unit> {
        assertEquals(1, w.nKeys.handedX.size, "$how: one X25519 pair was handed to the link")
        assertTrue(LinkBytes.allZero(w.nKeys.handedX.single().privateKey), "$how: the X25519 secret key is wiped")
        for (p in kem) assertTrue(LinkBytes.allZero(p.privateKey), "$how: the ML-KEM decapsulation key is wiped")
        assertEquals("stale", firstLinkHeld(w, n), "$how: the engine holds no link")
        assertEquals(0, w.calls(WireRoute.DEVICE_LINK_POLL), "$how: nothing was asked after the throw")
    }

    @Test
    fun aCancelledClaimRequest_dropsTheLinkAndWipesItsSecrets_andStaysACancellation() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = nEngine(w, wrap = ::cancelledClaim)
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        assertFailsWith<CancellationException> { n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN) }
        assertEquals(1, w.nKeys.handedKem.size, "one ML-KEM pair was handed to the link")
        assertDroppedAndWiped(w, n, w.nKeys.handedKem, "cancelled")
    }

    @Test
    fun anUnavailableKeyMaker_dropsTheLinkAndWipesItsSecrets() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = nEngine(w, kem = { throw CryptoException(ML_KEM_NOT_AVAILABLE) })
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        assertFailsWith<CryptoException> { n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN) }
        assertEquals(0, w.nKeys.handedKem.size, "no ML-KEM pair was made")
        assertDroppedAndWiped(w, n, emptyList(), "key maker not available")
    }

    @Test
    fun aClaimMacThatThrows_dropsTheLinkAndWipesItsSecrets() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        // A public key of the wrong length: the claim MAC's own argument check refuses the claim's nKem and throws.
        val handed = ArrayList<KeyPairBytes>()
        val n = nEngine(w, kem = { KeyPairBytes(ByteArray(10) { 1 }, w.nKeys.nDk).also { handed += it } })
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        assertFailsWith<IllegalArgumentException> { n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN) }
        assertEquals(1, handed.size, "one ML-KEM pair was handed to the link")
        assertDroppedAndWiped(w, n, handed, "claim MAC threw")
    }

    @Test
    fun aClaimThatSucceeds_keepsItsLinkAndItsSecrets() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = nEngine(w)
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        assertIs<NewStep.Claimed>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
        assertTrue(!LinkBytes.allZero(w.nKeys.handedX.single().privateKey), "the X25519 secret key is kept")
        assertTrue(!LinkBytes.allZero(w.nKeys.handedKem.single().privateKey), "the ML-KEM decapsulation key is kept")
        assertEquals(null, firstLinkHeld(w, n), "the engine holds the link")
    }

    @Test
    fun aSecondClaimOnOneLink_wipesTheFirstPairsSecrets() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        // A new device with no password pin: its Trust Gate, confirmed twice on the same step, claims twice on one link.
        val fresh = MemoryDeviceState()
        val n = HybridLinkTestSeam.engine(
            { tampered(w.server.client(null, it), w.nHooks) }, w.instance.trust(fresh), fresh, w.nSpy, { w.instance.now }, { null },
            KnownDevices(fresh, w.base), w.nSink, { _, _ -> }, "Pixel 9", "android",
            ephemeral = w.nKeys::ephemeral, ephemeralKem = w.nKeys::ephemeralKem, random = w.nDraws::draw,
        )
        val shown = assertIs<ExistingStep.Shown>(w.e.create())
        val gate = assertIs<NewStep.TrustGate>(n.start(shown.url, GateEntry.LINK_DEVICE_SCREEN))
        assertIs<NewStep.Claimed>(n.afterTrustGate(gate, true))
        n.afterTrustGate(gate, true)
        assertEquals(2, w.nKeys.handedX.size, "the link claimed twice: two X25519 pairs were handed to it")
        assertEquals(2, w.nKeys.handedKem.size, "the link claimed twice: two ML-KEM pairs were handed to it")
        assertTrue(LinkBytes.allZero(w.nKeys.handedX[0].privateKey), "the first pair's X25519 secret key is wiped")
        assertTrue(LinkBytes.allZero(w.nKeys.handedKem[0].privateKey), "the first pair's ML-KEM decapsulation key is wiped")
    }

    @Test
    fun aSuccessfulOpen_leavesBothSecretsWipedRightAfterIt() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (_, _, next) = w.approve(n)
        assertIs<NewStep.PasswordNeeded>(next)
        assertTrue(LinkBytes.allZero(w.nKeys.handedX.single().privateKey), "the X25519 secret key is wiped after the open")
        assertTrue(LinkBytes.allZero(w.nKeys.handedKem.single().privateKey), "the ML-KEM decapsulation key is wiped after the open")
    }

    @Test
    fun theShowCodeStepHandedBackAfterTheOpen_givesTheSamePasswordStep_withoutAskingOrOpeningAgain() = runBlocking<Unit> {
        val w = LinkWorld().setUp()
        val n = w.n()
        val (d, _, next) = w.approve(n)
        val need = assertIs<NewStep.PasswordNeeded>(next)
        val polls = w.calls(WireRoute.DEVICE_LINK_POLL)
        val again = assertIs<NewStep.PasswordNeeded>(n.advance(d.code), "the stale step gives the password step")
        assertEquals(listOf(need.email, need.origin, need.instanceName, need.token.id), listOf(again.email, again.origin, again.instanceName, again.token.id), "the same password step")
        assertEquals(polls, w.calls(WireRoute.DEVICE_LINK_POLL), "nothing was asked again")
    }
}
