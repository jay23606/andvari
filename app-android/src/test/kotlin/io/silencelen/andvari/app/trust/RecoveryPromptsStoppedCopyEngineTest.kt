package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Over the shared code's REAL implementation and its own test server: a second device of an account whose record says
 * the operator may restore it asks "Keep that?", and the copy it keeps at rest then stops at a jump of the server's
 * change counter, with a request for the operator's help standing. What the question and the alert offer there, and
 * what each button offered sends to that server; and the one choice of the phone's attachment save that follows the
 * stop.
 */
class RecoveryPromptsStoppedCopyEngineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val jump = 1_000_000_000L
    private val recoveryKey = crypto.boxKeypairFromSeed(ByteArray(32) { 2 })
    private val recoveryKem = io.silencelen.andvari.core.crypto.RecoveryKeys.kemFromSeed(crypto, ByteArray(32) { 2 })
    private val fingerprint = Escrow.recoveryFingerprint(crypto, recoveryKey.publicKey, recoveryKem.publicKey)

    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** [instance] with an item plane answering every pull at [rev] and serving [lastJumpRev] once set; [seen] is every route that reached it. */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        var rev = 1L
        var lastJumpRev: Long? = null
        val items = ArrayList<SyncItem>()
        val override = HashMap<WireRoute, WireResult<String>>()
        val seen = ArrayList<WireRoute>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            override[route]?.let { r ->
                return when (r) {
                    is WireResult.Ok -> WireResult.Ok(decode(r.value), 200)
                    is WireResult.Refused -> r
                    is WireResult.NoAnswer -> r
                }
            }
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = lastJumpRev)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private val opened = ArrayList<EngineAppApi>()

    private fun walk(body: () -> Unit) = try {
        body()
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    private val requestListed = { now: Long ->
        """[{"requestId":"AAAAAAAAAAAAAAAAAAAAAA","state":"holding","createdAt":${now - 2_000},"verifiedAt":${now - 1_000},"holdEndsAt":${now - 1_000 + 7L * 86_400_000L},"platform":"ios"}]"""
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /**
     * The account's first device (no copy at rest) turns operator recovery on; the phone under test is the account's
     * second device, signed in with the password: it keeps a copy at rest and is asked "Keep that?".
     */
    private inner class Rig {
        val instance = FakeInstance(crypto, recoveryFp = fingerprint).also { it.recoveryPub = recoveryKey.publicKey; it.recoveryKem = recoveryKem.publicKey }
        val server = PlaneServer(instance)
        val files = CacheFiles()
        val records = Records()
        val queue = AndroidSaveQueue(File(java.nio.file.Files.createTempDirectory("andvari-recovery-prompts").toFile(), "save-queue"))
        val phone = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue),
            ),
        ).also { opened += it }
        val content: VaultContent get() = assertNotNull(phone.content)

        fun firstDeviceTurnsOperatorRecoveryOn() = runBlocking<Unit> {
            val a = EngineAppApi(
                AppEngine(AppPlatform.ANDROID, "Other", BearerTransport(mapOf(instance.origin to instance)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                    { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
            ).also { it.start(); opened += it }
            a.entry.openOwnServer(a.at())
            assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
            assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
            assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), alice, true))
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
            val kit = a.at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit))
            a.kit.proceedToConfirm(kit.kit)
            val confirm = a.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            a.recovery.openRecovery()
            a.recovery.reviewOperatorRecovery(assertNotNull(a.snapshot.account!!.recovery))
            assertEquals(RecoveryChangeResult.DONE, a.recovery.turnOnOperatorRecovery(assertNotNull(a.snapshot.account!!.recovery!!.warning), true, strong))
        }

        fun secondDeviceSignsInAndKeepsACopyAtRest() = runBlocking<Unit> {
            phone.start()
            phone.entry.openSignIn(phone.at())
            phone.entry.openPasswordSignIn(phone.at())
            assertEquals(ServerResult.DONE, phone.entry.chooseOwnServer(phone.at(), instance.origin))
            assertEquals(ServerResult.DONE, phone.entry.confirmTrustGate(phone.at<EntryScreen.TrustGate>()))
            assertEquals(SignInAnswer.DONE, phone.entry.submitSignIn(phone.at(), alice, strong))
            assertEquals(AppPhase.UNLOCKED, phone.snapshot.phase)
            lockAndUnlock()
            assertEquals(ActionResult.Ok, content.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null))
            assertEquals(ActionResult.Ok, content.syncQuietly())
        }

        fun lockAndUnlock() = runBlocking<Unit> {
            phone.lock()
            assertEquals(AppPhase.LOCKED, phone.snapshot.phase)
            assertEquals(VaultUnlockResult.DONE, phone.unlock(assertNotNull(phone.snapshot.locked), strong))
        }

        fun stops() = runBlocking<Unit> {
            server.rev += jump
            server.lastJumpRev = server.rev
            content.syncQuietly()
            assertTrue(restoredStopHolds(assertNotNull(phone.snapshot.account)), "the copy stopped")
        }

        fun question() = assertNotNull(phone.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeepOperatorRecovery>()?.singleOrNull(), "the question stands: ${phone.snapshot.account?.prompts}")

        fun alert() = assertNotNull(phone.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull(), "the alert stands: ${phone.snapshot.account?.prompts}")

        /** A stopped copy of the second device, a request standing, the question and the alert on show. */
        fun stoppedWithARequestStanding() {
            server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(requestListed(instance.now), 200)
            firstDeviceTurnsOperatorRecoveryOn()
            secondDeviceSignsInAndKeepsACopyAtRest()
            stops()
        }
    }

    private val allowedOverAStop = setOf(WireRoute.RECOVERY_REQUEST_VETO, WireRoute.ACCOUNT_RECOVERY_REQUESTS)

    /**
     * A stopped copy with a request for the operator's help standing and "Keep that?" on show: the question offers only
     * "Not now" under the stopped line, with no password field; the alert keeps its Cancel; and each button offered
     * sends nothing but the cancelling and the list's read.
     */
    @Test
    fun theKeepQuestionAndTheAlertOnAStoppedCopyOfferOnlyButtonsThatSendNothingButTheCancellingAndTheListsRead() = walk {
        for (button in listOf("not now", "cancel", "this was me")) {
            val r = Rig()
            r.stoppedWithARequestStanding()
            val question = r.question()
            assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, question.stoppedLine)
            val offer = keepOperatorOffer(question)
            assertEquals(listOf(CopyKey.KEEP_OPERATOR_NOT_NOW), offer.buttons)
            assertFalse(offer.passwordField)
            assertEquals(CopyKey.RECOVERY_ANSWER_AFTER_SIGN_IN, offer.line)
            val alert = r.alert()
            assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, alert.stoppedLine, "the Cancel of a request that could be read stays")
            assertEquals(1, alert.requests.size)
            r.server.seen.clear()
            when (button) {
                "not now" -> r.phone.recovery.keepOperatorRecoveryNotNow(question)
                "cancel" -> runBlocking { r.phone.recovery.cancelRecoveryRequest(alert.requests.single()) }
                else -> r.phone.recovery.recoveryRequestWasMe(alert)
            }
            val sent = r.server.seen.toSet()
            assertTrue(allowedOverAStop.containsAll(sent), "$button: reached the server with $sent")
            if (button == "not now") assertEquals(emptyList(), r.server.seen.toList(), "not now sends nothing")
            if (button == "cancel") assertEquals(listOf(WireRoute.RECOVERY_REQUEST_VETO, WireRoute.ACCOUNT_RECOVERY_REQUESTS), r.server.seen.toList())
        }
    }

    /** The question on the same second device before its copy stops: everything offered, as before. */
    @Test
    fun theKeepQuestionOnACopyNotStoppedOffersEverythingAndTheAttachmentSaveFollowsTheStop() = walk {
        val r = Rig()
        r.firstDeviceTurnsOperatorRecoveryOn()
        r.secondDeviceSignsInAndKeepsACopyAtRest()
        val question = r.question()
        assertEquals(null, question.stoppedLine)
        val offer = keepOperatorOffer(question)
        assertEquals(listOf(CopyKey.KEEP_OPERATOR_NOT_NOW, CopyKey.KEEP_OPERATOR_KEEP, CopyKey.KEEP_OPERATOR_TURN_OFF), offer.buttons)
        assertTrue(offer.passwordField)
        assertEquals(null, offer.line)
        assertTrue(attachmentSaveOpensPicker(restoredStopHolds(assertNotNull(r.phone.snapshot.account))), "twin: the picker opens on a copy not stopped")
        r.stops()
        assertFalse(attachmentSaveOpensPicker(restoredStopHolds(assertNotNull(r.phone.snapshot.account))), "stopped: no picker")
    }
}
