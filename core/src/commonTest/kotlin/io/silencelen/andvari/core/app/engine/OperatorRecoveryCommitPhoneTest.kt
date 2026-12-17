package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spec 01 §5.7.3 on a recovery's commit: a phone refuses the operator account before anything of it is opened, whatever its
 * genesis, where only the commit's own answer names the account as operator (no card this phone verified names it, and the
 * verify's answer carries no role, as a server's from before that field: so the kit is taken and the commit is sent; the
 * answer is the after-commit outcome, the new password in force). The account's genesis here is its version-2 form with no identity step: an open
 * run first would end in the identity fault, so the operator refusal proves that none ran. The session the commit opened
 * is ended at the server, nothing else is sent with it, and nothing of the account is kept.
 */
class OperatorRecoveryCommitPhoneTest {
    private val base = createCryptoProvider()

    /** Keeps a copy of every 32-byte seed the X25519 key maker is handed: the registration's identity seed is one of them. */
    private class SeedCatch(private val inner: CryptoProvider) : CryptoProvider by inner {
        val seeds = ArrayList<ByteArray>()

        override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
            if (seed.size == 32) seeds += seed.copyOf()
            return inner.boxKeypairFromSeed(seed)
        }
    }

    private val caught = SeedCatch(base)
    private val k = SweepSteps(caught)

    /** A signed-statement frame of [statement] under [purpose], signed by [signing] (spec 01 §5.1). */
    private fun frame(signing: KeyPairBytes, statement: String, purpose: Int): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    private fun x25519Of(seed: ByteArray): String {
        val pair = base.boxKeypairFromSeed(seed.copyOf())
        pair.privateKey.fill(0)
        return Bytes.toB64(pair.publicKey)
    }

    /** The account of [email] at [server] served from now on with its honest version-2 genesis, signed by its own key. */
    private fun plantVersion2(server: FakeInstance, email: String) {
        val acct = server.account(email)
        val seed = assertNotNull(caught.seeds.firstOrNull { x25519Of(it) == acct.identityPub }, "the fixture: the registration's identity seed")
        caught.seeds.remove(seed) // wiped below: the next platform's search must never make a key from a wiped seed
        val signing = base.signKeypairFromSeed(seed.copyOf())
        seed.fill(0)
        val vaultId = assertNotNull(acct.personalWrap, "the fixture: the personal wrap").vaultId
        acct.genesis = Bytes.toB64(frame(signing,
            "{\"v\":2,\"purpose\":\"account-genesis\",\"userId\":\"${acct.userId}\",\"identityKey\":\"${acct.identityPub}\"," +
                "\"instanceId\":\"${server.instanceId}\",\"personalVaultId\":\"$vaultId\",\"createdAt\":$CREATED}",
            GENESIS_PURPOSE))
        signing.privateKey.fill(0)
    }

    @Test fun aKitRecoveryCommitOfTheOperatorAccountOnAPhoneIsRefusedBeforeAnythingOpens_theSessionEnded() = runBlocking<Unit> {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val server = FakeInstance(caught)
            val (userId, kit) = k.registerKeepingKit(k.otherDevice(server), "h.example", k.alice)
            plantVersion2(server, k.alice)
            // The server's answers give the account the operator role; no card of the chain names it.
            server.operatorUserId = userId
            val transport = BearerTransport(mapOf(server.origin to server))
            val a = EngineAppApi(
                AppEngine(platform, "phone", transport, MemoryDeviceState(), MemoryDeviceState(), base, { server.now }, baked = null,
                    storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
            ).also {
                it.linkPollMs = Long.MAX_VALUE
                it.start()
            }
            a.entry.openSignIn(k.at(a))
            a.entry.openForgot(k.at(a))
            a.entry.openKitEntry(k.at(a))
            assertEquals(KitScanResult.DONE, a.entry.submitKit(k.at(a), kit.qrPayload, PayloadSource.SCANNED), "$platform")
            (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
            assertEquals(KitRecoverResult.DONE, a.entry.confirmKitRecovery(k.at(a)), "$platform: no card names the account, so the kit is taken")
            val answer = a.entry.chooseReplacementPassword(k.at(a), "a brand new Master password 7")

            assertEquals(ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER, answer, "$platform: refused as the operator account, never the identity fault")
            assertNotEquals(AppPhase.UNLOCKED, a.snapshot.phase, "$platform: the vault does not open")
            assertNull(a.content, "$platform: no vault")
            assertNull(a.keeper.session, "$platform: no session kept")
            assertNull(a.keeper.established, "$platform: no key of the account kept")
            assertNull(a.keeper.knownIdentity(userId), "$platform: no identity record kept")
            // The commit's session is ended with its own token, or by its refresh token; nothing else goes with it.
            val sent = transport.sent
            val commit = sent.indexOfLast { it.route == WireRoute.RECOVERY_SELF_COMMIT }
            assertTrue(commit >= 0, "$platform: the fixture: the commit was sent")
            val after = sent.drop(commit + 1)
            val withSession = after.filter { it.bearer != null }.map { it.route }
            assertTrue(WireRoute.LOGOUT in withSession || after.any { it.route == WireRoute.END_SESSION }, "$platform: the session is ended: ${after.map { it.route }}")
            assertEquals(emptyList(), withSession.filter { it != WireRoute.LOGOUT }, "$platform: nothing else is sent with the session")
            a.close()
        }
    }

    private companion object {
        const val GENESIS_PURPOSE = 5
        const val CREATED = 1_794_744_000_000L
    }
}
