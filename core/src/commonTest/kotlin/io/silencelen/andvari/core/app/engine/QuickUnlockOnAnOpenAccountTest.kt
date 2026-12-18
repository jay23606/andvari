package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.UnlockForFilling
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A quick-unlock prompt that is answered while the account is already open (the password opened it meanwhile) wipes
 * nothing: the open account keeps its keys, nothing more opens, nothing is sent, and quick unlock stays set up. Both
 * surfaces that start a quick unlock (the app's own and the one that only fills) answer alike.
 */
class QuickUnlockOnAnOpenAccountTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The engine's work dispatcher: runs in place, or holds what is sent to it until [release]. */
    private class Gate : CoroutineDispatcher() {
        var held = false
        private val queue = ArrayList<Runnable>()
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = held
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (held) queue += block else block.run()
        }
        fun release() {
            held = false
            val q = queue.toList()
            queue.clear()
            for (b in q) b.run()
        }
    }

    /** The onboarding fake with the item plane of an honest server: the personal vault's row and every push applied. */
    private class ItemPlane(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        private var rev = 1L
        private val items = ArrayList<SyncItem>()
        val pushed = ArrayList<Mutation>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val vaults = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        pushed += m
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private class Env(val server: FakeInstance, val plane: ItemPlane, val transport: BearerTransport, val wrap: TestKeyWrap, val gate: Gate, val app: EngineAppApi)

    private fun env(gated: Boolean = false): Env {
        val server = FakeInstance(crypto)
        val plane = ItemPlane(server)
        val transport = BearerTransport(mapOf(server.origin to plane))
        val wrap = TestKeyWrap()
        val gate = Gate()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.now }, baked = null, storeBuild = false,
                stores = null, main = Dispatchers.Unconfined, work = if (gated) gate else Dispatchers.Unconfined, keyWrap = wrap, clocks = TestClocks(wall = server.now)),
        ).also { it.start() }
        return Env(server, plane, transport, wrap, gate, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun lockedDevice(gated: Boolean = false): Env {
        val e = env(gated)
        val a = e.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertEquals(QuickEnrolResult.DONE, a.settings.turnOnQuickUnlock(assertNotNull(a.snapshot.account).quickUnlock), "bed: quick unlock on")
        a.lock()
        return e
    }

    private fun interface Member {
        suspend fun ask(a: EngineAppApi, screen: LockedScreen): QuickUnlockResult
    }

    private val viaApp = Member { a, s -> a.quickUnlock(s) }
    private val viaFilling = Member { a, s -> (a as UnlockForFilling).quickUnlockForFilling(s, null) }
    private val members = listOf("the app's own quick unlock" to viaApp, "the quick unlock for filling" to viaFilling)

    private fun bounded(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    private fun Result<QuickUnlockResult>.said(): String = fold({ it.name }, { "threw ${it::class.simpleName}" })

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private data class Seen(
        val answer: String, val phase: AppPhase, val sameVault: Boolean, val sameSession: Boolean, val keysWiped: Boolean,
        val sentOnConsent: List<String>, val beforeKept: Boolean, val saved: String, val saveSent: Boolean, val destroyed: Int,
        val handedZeroed: Boolean,
    )

    /** The prompt is up; the password opens the account; then the prompt consents (with the enrolled key, or a wrong one). */
    private suspend fun passwordThenConsent(member: Member, wrongKey: Boolean = false, handed: MutableList<ByteArray>? = null): Seen {
        val e = lockedDevice()
        val a = e.app
        val up = CompletableDeferred<Unit>()
        e.wrap.openUp = up
        return coroutineScope {
            val locked = assertNotNull(a.snapshot.locked)
            val r = async(start = CoroutineStart.UNDISPATCHED) { runCatching { member.ask(a, locked) } }
            assertEquals(VaultUnlockResult.DONE, a.unlock(locked, strong), "bed: the password opens while the prompt is up")
            val vault = assertNotNull(a.vault)
            val session = assertNotNull(a.keeper.established)
            assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("before"), null), "bed: a save before the consent")
            if (wrongKey) {
                val k = e.wrap.keys.values.single()
                k[0] = (k[0].toInt() xor 1).toByte()
            }
            val sent = e.transport.sent.size
            up.complete(Unit)
            val answer = r.await()
            val key = e.wrap.released.last()
            handed?.add(key.copyOf())
            val zeroed = key.all { it == 0.toByte() }
            val sentOnConsent = e.transport.sent.drop(sent).map { it.route.name }
            val beforeKept = runCatching { a.content?.state?.items?.any { it.name == "before" } == true }.getOrDefault(false)
            val atSave = e.plane.pushed.size
            val saved = runCatching { a.content?.saveLogin(null, login("after"), null) }.fold({ it.toString() }, { "threw ${it::class.simpleName}" })
            val saveSent = e.plane.pushed.size > atSave
            Seen(
                answer.said(), a.snapshot.phase, a.vault === vault, a.keeper.established === session, session.account.isWiped, sentOnConsent,
                beforeKept, saved, saveSent, e.wrap.destroyed.size, zeroed,
            )
        }
    }

    private val keptOpen = Seen(
        answer = "STALE", phase = AppPhase.UNLOCKED, sameVault = true, sameSession = true, keysWiped = false, sentOnConsent = emptyList(),
        beforeKept = true, saved = ActionResult.Ok.toString(), saveSent = true, destroyed = 0, handedZeroed = true,
    )

    /** The check's course: the password opens, then the prompt consents. Nothing throws, the open account stays as it is. */
    @Test fun aConsentAfterThePasswordOpenedKeepsTheOpenAccountThroughBoth() = bounded {
        for ((name, member) in members) {
            assertEquals(keptOpen, passwordThenConsent(member), name)
        }
    }

    /** Quick unlock stays set up: after a lock, the same kept key opens the account, once. */
    @Test fun quickUnlockStaysSetUpAfterAConsentOnAnOpenAccount() = bounded {
        for ((name, member) in members) {
            val e = lockedDevice()
            val a = e.app
            val up = CompletableDeferred<Unit>()
            e.wrap.openUp = up
            coroutineScope {
                val locked = assertNotNull(a.snapshot.locked)
                val r = async(start = CoroutineStart.UNDISPATCHED) { runCatching { member.ask(a, locked) } }
                assertEquals(VaultUnlockResult.DONE, a.unlock(locked, strong))
                up.complete(Unit)
                assertEquals("STALE", r.await().said(), name)
            }
            a.lock()
            assertEquals(QuickUnlockResult.DONE, member.ask(a, assertNotNull(a.snapshot.locked)), "$name: the kept key still opens")
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, name)
            assertEquals(emptyList(), e.wrap.destroyed, "$name: the kept key was never forgotten")
        }
    }

    /** The key the prompt handed over is zeroed on the road of an open account: its bytes, read at the answer. */
    @Test fun theHandedKeyIsZeroedOnAnOpenAccount() = bounded {
        for ((name, member) in members) {
            val handed = ArrayList<ByteArray>()
            passwordThenConsent(member, handed = handed)
            val key = handed.single()
            assertTrue(key.isNotEmpty(), name)
            assertEquals(List(key.size) { 0.toByte() }, key.toList(), "$name: the handed key is zeroed")
        }
    }

    /**
     * A wrong key while the account is open wipes nothing, and answers as the right key does there: the key is not tried
     * against an open account, so the answer says nothing that the open vault on screen does not.
     */
    @Test fun aWrongKeyOnAnOpenAccountWipesNothingAndAnswersAsTheRightOne() = bounded {
        for ((name, member) in members) {
            assertEquals(keptOpen, passwordThenConsent(member, wrongKey = true), name)
        }
    }

    /** Open, then a lock, then the consent: an ordinary quick unlock, once, sending what an ordinary one sends. */
    @Test fun openThenLockThenConsentIsAnOrdinaryQuickUnlock() = bounded {
        for ((name, member) in members) {
            // The ordinary course: the password opens, a lock, then a quick unlock.
            val o = lockedDevice()
            assertEquals(VaultUnlockResult.DONE, o.app.unlock(assertNotNull(o.app.snapshot.locked), strong))
            o.app.lock()
            val oSent = o.transport.sent.size
            assertEquals(QuickUnlockResult.DONE, member.ask(o.app, assertNotNull(o.app.snapshot.locked)), name)
            val ordinary = o.transport.sent.drop(oSent).map { it.route.name }

            val e = lockedDevice()
            val a = e.app
            val up = CompletableDeferred<Unit>()
            e.wrap.openUp = up
            val prompts = e.wrap.prompts
            coroutineScope {
                val locked = assertNotNull(a.snapshot.locked)
                val r = async(start = CoroutineStart.UNDISPATCHED) { runCatching { member.ask(a, locked) } }
                assertEquals(VaultUnlockResult.DONE, a.unlock(locked, strong))
                val first = assertNotNull(a.keeper.established)
                a.lock()
                assertEquals(AppPhase.LOCKED, a.snapshot.phase)
                assertTrue(first.account.isWiped, "bed: the lock wiped the password's opening")
                val sent = e.transport.sent.size
                up.complete(Unit)
                assertEquals("DONE", r.await().said(), name)
                assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, name)
                assertEquals(ordinary, e.transport.sent.drop(sent).map { it.route.name }, "$name: what an ordinary quick unlock sends, once")
                assertEquals(1, e.wrap.prompts - prompts, name)
                assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("after"), null), name)
            }
        }
    }

    /** Two prompts up on a locked account, both consent: the first opens, the second is stale and changes nothing. */
    @Test fun twoConsentsOnALockedAccountOpenOnce() = bounded {
        for ((name, member) in members) {
            val e = lockedDevice()
            val a = e.app
            coroutineScope {
                val locked = assertNotNull(a.snapshot.locked)
                val up1 = CompletableDeferred<Unit>()
                e.wrap.openUp = up1
                val r1 = async(start = CoroutineStart.UNDISPATCHED) { runCatching { member.ask(a, locked) } }
                val up2 = CompletableDeferred<Unit>()
                e.wrap.openUp = up2
                val r2 = async(start = CoroutineStart.UNDISPATCHED) { runCatching { member.ask(a, assertNotNull(a.snapshot.locked)) } }
                up1.complete(Unit)
                assertEquals("DONE", r1.await().said(), "$name: the first consent opens")
                val session = assertNotNull(a.keeper.established)
                val vault = assertNotNull(a.vault)
                val sent = e.transport.sent.size
                up2.complete(Unit)
                assertEquals("STALE", r2.await().said(), "$name: the second is stale")
                assertSame(session, a.keeper.established, name)
                assertSame(vault, a.vault, name)
                assertTrue(!session.account.isWiped, name)
                assertEquals(emptyList(), e.transport.sent.drop(sent).map { it.route.name }, "$name: nothing more is sent")
                assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("after"), null), name)
                assertEquals(emptyList(), e.wrap.destroyed, name)
            }
        }
    }

    /**
     * The other order: the password unlock is under way, the prompt consents and opens first, then the password's
     * answer arrives. The quick unlock opens as an ordinary one does. What the password's late answer does after it is
     * the password unlock's own road, which this change leaves as it is: it is printed here, not pinned.
     */
    @Test fun theConsentOpeningFirstThenThePasswordAnswer() = bounded {
        for ((name, member) in members) {
            val e = lockedDevice(gated = true)
            val a = e.app
            coroutineScope {
                val locked = assertNotNull(a.snapshot.locked)
                e.gate.held = true
                val p = async(start = CoroutineStart.UNDISPATCHED) { runCatching { a.unlock(locked, strong) } }
                val q = runCatching { member.ask(a, assertNotNull(a.snapshot.locked)) }
                val quickSession = a.keeper.established
                val quickVault = a.vault
                e.gate.release()
                val pw = p.await().fold({ it.name }, { "threw ${it::class.simpleName}" })
                val seen = listOf(
                    "quick=${q.said()}", "password=$pw", "phase=${a.snapshot.phase}", "sameSession=${quickSession != null && a.keeper.established === quickSession}",
                    "quickKeysWiped=${quickSession?.account?.isWiped}", "sameVault=${quickVault != null && a.vault === quickVault}",
                    "save=${runCatching { a.content?.saveLogin(null, login("after"), null) }.fold({ it.toString() }, { "threw ${it::class.simpleName}" })}",
                )
                println("other order, $name: $seen")
                assertEquals("DONE", q.said(), "$name: $seen")
                assertEquals(1, e.wrap.released.size, "$name: one prompt, one key")
            }
        }
    }
}
