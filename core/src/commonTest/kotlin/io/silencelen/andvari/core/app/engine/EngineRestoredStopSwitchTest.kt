package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.link.CreateOutcome
import io.silencelen.andvari.core.client.link.LinkPerson
import io.silencelen.andvari.core.client.link.LinkServer
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Switch to …" another server's invitation is a sign-out: on a copy stopped at a jump of the server's change counter it
 * needs the person's confirmation of the check that asks about the backup file, as "Sign out" does, also with nothing
 * waiting to be sent.
 */
class EngineRestoredStopSwitchTest {
    private val crypto = createCryptoProvider()
    private val strong = RestoredStopRig.STRONG

    private class World(val home: LinkServer, val other: LinkServer, val alice: LinkPerson, val carol: LinkPerson, val files: RestoredStopRig.Files, val app: EngineAppApi)

    private suspend fun world(): World {
        val home = LinkServer(crypto)
        val other = LinkServer(crypto, FakeInstance(crypto, origin = "https://b.example"))
        val alice = LinkPerson(crypto, home, 1, "11111111-1111-4111-8111-111111111111", "Alice").start()
        val carol = LinkPerson(crypto, other, 3, "33333333-3333-4333-8333-333333333333", "Carol").start()
        var self: EngineAppApi? = null
        fun asApp(server: LinkServer) = object : WireClient {
            override val origin: String = server.instance.origin
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val caller = self?.keeper?.session?.takeIf { it.origin == server.instance.origin }?.userId
                return server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
        val files = RestoredStopRig.Files()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel",
                BearerTransport(mapOf(home.instance.origin to asApp(home), other.instance.origin to asApp(other))),
                MemoryDeviceState(), MemoryDeviceState(), crypto, { home.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files),
        ).also {
            self = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
        return World(home, other, alice, carol, files, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun link(p: LinkPerson): String =
        assertIs<CreateOutcome.Created>(p.flows.create("connect", 60 * 60 * 1000L, emptyList())).link.url

    /** Signed in at [World.home] through Alice's connect link; opened again so that the copy is at rest. */
    private suspend fun World.signedInAtHomeAtRest() {
        val a = app
        a.entry.openInviteEntry(a.at())
        assertEquals(InviteResult.DONE, a.entry.submitInvite(a.at(), link(alice), PayloadSource.SCANNED))
        assertEquals(ServerResult.DONE, a.entry.joinFromInvite(a.at()))
        assertEquals(io.silencelen.andvari.core.app.SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "bob@example.com", true))
        assertEquals(io.silencelen.andvari.core.app.CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(assertNotNull(a.vault).keptAtRest, "the copy is at rest")
    }

    @Test fun theSwitchFromAStoppedCopyNeedsTheConfirmationOfTheBackupQuestion() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        w.signedInAtHomeAtRest()
        val name = assertNotNull(a.keeper.session).let { EngineVault.cacheName(a, it.origin, it.userId) }
        a.lock()
        ItemStore(assertNotNull(w.files.caches[name])).setRestoredStop(1, 1 + RestoredStopRig.JUMP)
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(assertNotNull(a.vault).items.stoppedAtJump)
        w.files.deleted.clear()

        assertEquals(InviteResult.DONE, a.links.openInvite(link(w.carol), PayloadSource.SCANNED))
        val ask = assertIs<OpenedInvite.OtherInstance>(a.snapshot.account!!.opened)
        assertEquals(ServerResult.UNSENT_NOT_CONFIRMED, a.links.switchInstance(ask))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertNotNull(a.keeper.session, "still signed in here")
        assertNotNull(w.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the copy stays with its mark")
        assertEquals(emptyList(), w.files.deleted)

        val check = assertNotNull(a.signOutCheck())
        assertEquals(0, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(ServerResult.DONE, a.links.switchInstanceConfirmed(assertIs<OpenedInvite.OtherInstance>(a.snapshot.account!!.opened), check))
        assertNull(a.keeper.session, "signed out here")
        assertTrue(name in w.files.deleted, "the stopped copy is deleted with the switch")
    }
}
