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
import io.silencelen.andvari.core.client.session.KeptUnlock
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
 * A password's answer that arrives after a quick unlock opened the account (the password unlock was under way while
 * the prompt consented) wipes nothing: the quick unlock's opening stays the one the app holds, with its keys, nothing
 * throws, nothing more is sent or opened, and a save made afterwards reaches the server. A wrong password answers alike.
 */
class PasswordAnswerOnAnOpenAccountTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val wrong = "not the password at all"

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

    private fun <T> Result<T>.said(): String = fold({ it.toString() }, { "threw ${it::class.simpleName}" })

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private data class Seen(
        val password: String, val phase: AppPhase, val sameVault: Boolean, val sameSession: Boolean, val keysWiped: Boolean,
        val routes: List<String>, val phasesTold: Set<AppPhase>, val saved: String, val saveSent: Boolean, val prompts: Int, val destroyed: Int,
    )

    /**
     * The password unlock starts and waits on the engine's work; the prompt consents and opens; then the password's
     * answer ([password] given, or none for the course without it) arrives. What the app holds afterwards, and every
     * route sent from the consent on.
     */
    private suspend fun consentThenPassword(member: Member, password: String?): Seen {
        val e = lockedDevice(gated = true)
        val a = e.app
        return coroutineScope {
            val locked = assertNotNull(a.snapshot.locked)
            e.gate.held = true
            val p = password?.let { pw -> async(start = CoroutineStart.UNDISPATCHED) { runCatching { a.unlock(locked, pw) } } }
            val sent = e.transport.sent.size
            assertEquals("DONE", runCatching { member.ask(a, assertNotNull(a.snapshot.locked)) }.said(), "bed: the consent opens first")
            val vault = assertNotNull(a.vault)
            val session = assertNotNull(a.keeper.established)
            val told = LinkedHashSet<AppPhase>()
            val sub = a.observe { told += it.phase }
            e.gate.release()
            val answer = p?.await()?.said() ?: "none"
            sub.close()
            val routes = e.transport.sent.drop(sent).map { it.route.name }
            val atSave = e.plane.pushed.size
            val saved = runCatching { a.content?.saveLogin(null, login("after"), null) }.said()
            Seen(
                answer, a.snapshot.phase, a.vault === vault, a.keeper.established === session, session.account.isWiped, routes, told,
                saved, e.plane.pushed.size > atSave, e.wrap.released.size, e.wrap.destroyed.size,
            )
        }
    }

    /** The course of an ordinary quick unlock, with no password answer behind it: what each case is held to. */
    private suspend fun ordinary(member: Member): Seen {
        val o = consentThenPassword(member, null)
        val sane = Seen("none", AppPhase.UNLOCKED, true, true, false, o.routes, setOf(AppPhase.UNLOCKED), ActionResult.Ok.toString(), true, 1, 0)
        assertEquals(sane, o, "bed: an ordinary quick unlock")
        assertTrue(o.routes.contains(WireRoute.SYNC.name), "bed: the quick opening syncs")
        // A password's late answer leaves all of this as it is, and the screen it was typed on is gone: STALE.
        return o.copy(password = VaultUnlockResult.STALE.toString())
    }

    @Test fun aPasswordAnswerAfterTheConsentOpenedKeepsTheQuickOpeningThroughBoth() = bounded {
        for ((name, member) in members) {
            val want = ordinary(member)
            val seen = consentThenPassword(member, strong)
            assertEquals(want, seen, "$name: the password's late answer is stale and the quick opening stays as it is")
        }
    }

    @Test fun aWrongPasswordAfterTheConsentOpenedWipesNothingAndAnswersAsTheRightOne() = bounded {
        for ((name, member) in members) {
            val want = ordinary(member)
            val seen = consentThenPassword(member, wrong)
            assertEquals(want, seen, "$name: a wrong password on the open account answers STALE, as the right one does")
        }
    }

    @Test fun openThenLockThenPasswordIsAnOrdinaryUnlock() = bounded {
        for ((name, member) in members) {
            val e = lockedDevice()
            val a = e.app
            assertEquals(QuickUnlockResult.DONE, member.ask(a, assertNotNull(a.snapshot.locked)), name)
            a.lock()
            assertEquals(AppPhase.LOCKED, a.snapshot.phase, name)
            val sent = e.transport.sent.size
            assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked), strong), "$name: the password opens once")
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, name)
            val session = assertNotNull(a.keeper.established)
            assertTrue(!session.account.isWiped, name)
            assertTrue(e.transport.sent.drop(sent).map { it.route.name }.contains(WireRoute.SYNC.name), "$name: the opening syncs")
            val atSave = e.plane.pushed.size
            assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("after"), null), name)
            assertTrue(e.plane.pushed.size > atSave, "$name: the save reaches the server")
            assertEquals(1, e.wrap.released.size, "$name: one prompt, one key")
            assertEquals(emptyList(), e.wrap.destroyed, name)
        }
    }

    @Test fun thePasswordIsZeroedOnAnOpenAccount() = bounded {
        for ((name, member) in members) {
            val e = lockedDevice()
            val a = e.app
            assertEquals(QuickUnlockResult.DONE, member.ask(a, assertNotNull(a.snapshot.locked)), name)
            val session = assertNotNull(a.keeper.established)
            for (pw in listOf(strong, wrong)) {
                val asking = pw.toCharArray()
                assertEquals(KeptUnlock.Stale, a.keeper.unlockAsking(asking), "$name: the open account answers stale")
                assertTrue(asking.all { it == '\u0000' }, "$name: the password asked with is zeroed")
                val direct = pw.toCharArray()
                assertEquals(KeptUnlock.Stale, a.keeper.unlock(direct), name)
                assertTrue(direct.all { it == '\u0000' }, "$name: the password is zeroed")
                assertSame(session, a.keeper.established, "$name: nothing more opened")
                assertTrue(!session.account.isWiped, "$name: nothing wiped")
            }
            assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("after"), null), name)
        }
    }

    @Test fun twoPasswordAnswersOnALockedAccountOpenOnce() = bounded {
        val e = lockedDevice(gated = true)
        val a = e.app
        coroutineScope {
            val locked = assertNotNull(a.snapshot.locked)
            e.gate.held = true
            val p1 = async(start = CoroutineStart.UNDISPATCHED) { runCatching { a.unlock(locked, strong) } }
            val p2 = async(start = CoroutineStart.UNDISPATCHED) { runCatching { a.unlock(locked, strong) } }
            e.gate.release()
            assertEquals(listOf("DONE", "STALE"), listOf(p1.await().said(), p2.await().said()))
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
            val session = assertNotNull(a.keeper.established)
            assertTrue(!session.account.isWiped)
            val atSave = e.plane.pushed.size
            assertEquals(ActionResult.Ok, assertNotNull(a.content).saveLogin(null, login("after"), null))
            assertTrue(e.plane.pushed.size > atSave, "the save reaches the server")
        }
    }
}
