package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A content that is closed hands out nothing of the opening it belonged to. A screen may keep the object it was handed
 * past a lock, a sign-out, a sign-in to another account, or the removal of its copy for the server's policy; after the
 * close its state, its flow of states and a new
 * listener give no item, no vault and no line of that opening, and a listener registered before the close is handed
 * nothing more. Over the engine's own content, at a pretend server in memory.
 */
class EngineClosedContentTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val PHRASE = "correct horse battery staple"

    private class Files : VaultCacheFiles {
        override fun open(fileName: String, userId: String): VaultCache = InMemoryVaultCache()
        override fun delete(fileName: String): Boolean = true
    }

    /** Copies kept at rest, one durable cache per file, as a device keeps them: what the policy's removal removes. */
    private class KeptFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
        override fun rename(from: String, to: String): Boolean {
            caches.remove(from)?.let { caches[to] = it }
            return true
        }
    }

    /**
     * The item routes (sync and push) answered here, each account's items in its own personal vault; every other route
     * through [instance], the server's policy too unless [forbids] is set: then a policy that allows (false) or forbids
     * (true) a copy on the device.
     */
    private class ItemServer(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var account: String = "alice@example.com"
        var forbids: Boolean? = null
        private var rev = 1L
        private val items = ArrayList<SyncItem>()

        private fun policy(forbid: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbid, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> forbids?.let { WireResult.Ok(decode(policy(it)), 200) } ?: instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val vault = instance.accounts[account]?.personalWrap?.vaultId
                    val vaults = vault?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since && it.vaultId == vault }, emptyList(), emptyList(), 0, 0)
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
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private lateinit var server: ItemServer

    private fun app(files: VaultCacheFiles = Files()): EngineAppApi {
        val instance = FakeInstance(crypto)
        server = ItemServer(instance)
        val transport = BearerTransport(mapOf(instance.origin to server))
        return EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = null),
        ).also { it.start() }
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up of [email], kit: the vault is open. */
    private suspend fun signUp(a: EngineAppApi, email: String) {
        server.account = email
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        // A server this device knows already asks no Trust Gate again.
        if (a.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        // Opened again, the server's policy now read: the vault takes saves.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
    }

    private val bank = LoginInput("Bank", "me", "pw-bank", listOf("https://bank.example"), "the branch is on Main Street", "JBSWY3DPEHPK3PXP", false)

    /** An open vault with one login, Bank, in it: the content the screen keeps, and the item's id. */
    private suspend fun opened(a: EngineAppApi): Pair<VaultContent, String> {
        signUp(a, "alice@example.com")
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank, null))
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "it could: the open vault lists Bank: ${names(c.state)}").itemId
        return c to id
    }

    private fun names(s: ContentState): List<String> = s.items.map { it.name + "/" + it.username + "/" + it.host } + s.vaults.map { it.name }

    /** The three ways a kept content's opening ends here. */
    private enum class End { LOCK, SIGN_OUT, ANOTHER_ACCOUNT }

    private suspend fun end(a: EngineAppApi, how: End) {
        when (how) {
            End.LOCK -> {
                a.lock()
                assertEquals(AppPhase.LOCKED, a.snapshot.phase)
            }
            End.SIGN_OUT -> {
                assertEquals(PlainResult.DONE, a.signOutConfirmed(assertNotNull(a.signOutCheck())))
                assertEquals(AppPhase.ENTRY, a.snapshot.phase)
            }
            End.ANOTHER_ACCOUNT -> {
                assertEquals(PlainResult.DONE, a.signOutConfirmed(assertNotNull(a.signOutCheck())))
                signUp(a, "bob@example.com")
                val other = assertNotNull(a.content, "the other account's vault is open")
                assertEquals(ActionResult.Ok, other.saveLogin(null, LoginInput("Mail", "bob", "pw-mail", listOf("https://mail.example"), "", "", false), null))
            }
        }
        assertNull(a.vault?.takeIf { it.closed }, "no closed vault is held as the open one")
    }

    /** The state a closed content hands out: nothing of any opening. */
    private fun assertNothing(s: ContentState, what: String) {
        assertEquals(emptyList(), names(s), "$what: items and vaults")
        assertEquals(emptyList(), s.vaultNotices.map { it.text }, "$what: the vaults' notices")
        assertEquals(emptyList(), s.held.map { it.name }, "$what: recently removed")
        assertNull(s.notice, "$what: the notice")
        assertNull(s.noticeKind, "$what: the notice's kind")
        assertEquals(emptyList(), s.lockCut, "$what: what a lock cut short")
        assertNull(s.error, "$what: the error")
        assertEquals("", s.query, "$what: the search")
        assertNull(s.trash, "$what: the trash")
        assertNull(s.history, "$what: an item's history")
        assertNull(s.attachmentDraft, "$what: an editor's files")
        assertNull(s.upload, "$what: an upload")
        assertNull(s.copying, "$what: a copy")
        assertNull(s.csvImport, "$what: an import")
        assertNull(s.exporting, "$what: an export")
        assertNull(s.health, "$what: vault health")
        assertEquals(emptyList(), s.pendingSaves, "$what: captured logins")
        assertEquals(emptyList(), s.appliedSaves, "$what: saved logins")
        assertNull(s.deletedVaults, "$what: recently deleted")
        assertNull(s.space, "$what: the space check")
        assertNull(s.storage, "$what: the account's storage")
        assertNull(s.removingLine, "$what: the removal's line")
        assertEquals(0, s.queued, "$what: the count waiting")
        assertFalse(s.busy || s.syncing || s.serverStopped, "$what: busy, syncing or stopped")
        // Not "synced": a host that waits for the first sync of an opening does not take a closed content for one.
        assertEquals(VaultSyncState.NOT_YET, s.sync, "$what: the sync")
    }

    // ---- the state ----

    private fun theStateIsEmptyAfter(how: End) = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        kept.setQuery("ban")
        assertEquals("ban", kept.state.query, "it could")
        end(a, how)
        assertNothing(kept.state, "after the $how the kept content's state")
    }

    @Test fun afterALockTheKeptContentsStateIsEmpty() = theStateIsEmptyAfter(End.LOCK)

    @Test fun afterASignOutTheKeptContentsStateIsEmpty() = theStateIsEmptyAfter(End.SIGN_OUT)

    @Test fun afterASignInToAnotherAccountTheKeptContentsStateIsEmpty() = theStateIsEmptyAfter(End.ANOTHER_ACCOUNT)

    // ---- the flow ----

    private fun theFlowHoldsTheEmptyStateAfter(how: End) = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        val flow = kept.states
        assertTrue(flow.value.items.any { it.name == "Bank" }, "it could")
        end(a, how)
        assertNothing(flow.value, "after the $how the flow a screen kept")
        assertNothing(kept.states.value, "after the $how the kept content's flow")
    }

    @Test fun afterALockTheKeptContentsFlowHoldsTheEmptyState() = theFlowHoldsTheEmptyStateAfter(End.LOCK)

    @Test fun afterASignOutTheKeptContentsFlowHoldsTheEmptyState() = theFlowHoldsTheEmptyStateAfter(End.SIGN_OUT)

    @Test fun afterASignInToAnotherAccountTheKeptContentsFlowHoldsTheEmptyState() = theFlowHoldsTheEmptyStateAfter(End.ANOTHER_ACCOUNT)

    // ---- a listener registered before the close ----

    /**
     * A listener is let go at the close, not told an empty state: a screen that still stands keeps what it drew until its
     * host takes it away, and reads no empty vault into it (no "every item is gone", no lost "busy" of a change the lock
     * overtook).
     */
    private fun aListenerFromBeforeIsHandedNothingMoreAfter(how: End) = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        val seen = ArrayList<ContentState>()
        kept.observe { seen += it }
        assertTrue(seen.isNotEmpty() && seen.last().items.any { it.name == "Bank" }, "it could")
        seen.clear()
        end(a, how)
        kept.setQuery("ban")
        kept.dismissNotice()
        assertEquals(emptyList(), seen.map { names(it) }, "after the $how a listener from before the close was handed")
    }

    @Test fun afterALockAListenerFromBeforeIsHandedNothingMore() = aListenerFromBeforeIsHandedNothingMoreAfter(End.LOCK)

    @Test fun afterASignOutAListenerFromBeforeIsHandedNothingMore() = aListenerFromBeforeIsHandedNothingMoreAfter(End.SIGN_OUT)

    @Test fun afterASignInToAnotherAccountAListenerFromBeforeIsHandedNothingMore() = aListenerFromBeforeIsHandedNothingMoreAfter(End.ANOTHER_ACCOUNT)

    // ---- a listener registered after the close ----

    private fun aNewListenerIsHandedNothingAfter(how: End) = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        end(a, how)
        val seen = ArrayList<ContentState>()
        val sub = kept.observe { seen += it }
        kept.setQuery("ban")
        sub.close()
        assertEquals(emptyList(), seen.map { names(it) }, "after the $how a new listener was handed")
    }

    @Test fun afterALockANewListenerIsHandedNothing() = aNewListenerIsHandedNothingAfter(End.LOCK)

    @Test fun afterASignOutANewListenerIsHandedNothing() = aNewListenerIsHandedNothingAfter(End.SIGN_OUT)

    @Test fun afterASignInToAnotherAccountANewListenerIsHandedNothing() = aNewListenerIsHandedNothingAfter(End.ANOTHER_ACCOUNT)

    // ---- beside the state: what else of the opening a kept content could give ----

    @Test fun aClosedContentHandsNoDetailNoSecretAndNoFileName() = runBlocking<Unit> {
        val a = app()
        val (kept, id) = opened(a)
        assertEquals("Bank", kept.itemDetail(id)?.name, "it could")
        a.showForSetup(id, SecretField.PASSWORD, strong)
        assertEquals("pw-bank", kept.revealSecret(id, SecretField.PASSWORD), "it could")
        end(a, End.LOCK)
        assertNull(kept.itemDetail(id), "the detail, with its files' names")
        for (f in SecretField.entries) assertNull(kept.revealSecret(id, f), "the secret $f")
        assertEquals(emptyList(), kept.passwordHistory(id), "the earlier passwords")
        assertNull(kept.previousPassword(id, 0), "an earlier password")
        assertNull(kept.oneTimeCode(id), "the one-time code")
    }

    /**
     * An export's yes ends with its opening: after a lock, a sign-out or a sign-in to another account its file answers
     * nothing, and the export of the next opening asks again.
     */
    @Test fun anExportsYesEndsWithItsOpening() = runBlocking<Unit> {
        for (how in End.entries) {
            val a = app()
            val (kept, _) = opened(a)
            assertEquals(ActionResult.Ok, kept.openExport(ExportKind.BACKUP), "$how: the export opens")
            assertIs<AskState.Asking>(a.snapshot.ask, "$how: the export asks")
            a.answerAskWithPassword(strong.toCharArray())
            assertNull(a.snapshot.ask, "$how: the yes")
            assertNotNull(kept.backupFile(PHRASE, PHRASE), "$how: it could")
            end(a, how)
            assertNull(kept.backupFile(PHRASE, PHRASE), "$how: the yes ended with its opening")
            if (how == End.LOCK) assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked), strong))
            val next = a.content ?: continue
            assertEquals(ActionResult.Ok, next.openExport(ExportKind.BACKUP), "$how: the next opening's export opens")
            assertIs<AskState.Asking>(a.snapshot.ask, "$how: and asks again")
            assertNull(next.backupFile(PHRASE, PHRASE), "$how: nothing before its own yes")
        }
    }

    @Test fun aClosedContentOffersNothingToFill() = runBlocking<Unit> {
        val a = app()
        val (kept, id) = opened(a)
        assertTrue(kept.fillLogins(listOf("bank.example")).isNotEmpty(), "it could")
        end(a, End.LOCK)
        assertEquals(emptyList(), kept.fillLogins(listOf("bank.example")), "the logins to fill")
        assertNull(kept.fillCredential(id), "the credential")
        assertNull(kept.fillCredentialUnrecorded(id), "the credential, unrecorded")
        assertFalse(kept.fillMatches(id, listOf("bank.example")), "a match")
        assertEquals(emptyList(), kept.fillCards(), "the cards to fill")
        assertEquals(emptyList(), kept.credentialIdentities(), "the identities")
    }

    @Test fun aClosedContentGivesNoHealthLineNoAgeAndNoVaultName() = runBlocking<Unit> {
        val a = app()
        val (kept, id) = opened(a)
        val personal = kept.state.vaults.first { it.personal }.vaultId
        assertTrue(id in kept.itemHealth().keys, "it could")
        assertEquals(kept.state.vaults.first { it.personal }.name, kept.vaultName(personal), "it could")
        end(a, End.LOCK)
        assertEquals(emptyMap(), kept.itemHealth(), "the health lines")
        assertEquals(emptyMap(), kept.loginAges(), "the logins' ages")
        assertNull(kept.vaultName(personal), "the vault's name")
        assertEquals(emptyList(), kept.heldItems(personal), "a held vault's items")
        assertEquals(emptyList(), kept.vaultsForNewItems(), "the vaults to save into")
    }

    @Test fun aSearchInAClosedContentFindsNothing() = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        end(a, End.LOCK)
        kept.setQuery("bank")
        assertNothing(kept.state, "a search after the close")
    }

    @Test fun aClosedContentSaysNoLineOfItsOpening() = runBlocking<Unit> {
        val a = app()
        val (kept, _) = opened(a)
        assertEquals(ActionResult.Ok, kept.refresh())
        assertNotNull(kept.state.notice, "it could: the sync says so")
        end(a, End.LOCK)
        assertNull(kept.state.notice, "the notice")
        assertNull(kept.state.error, "the error")
        assertEquals(emptyList(), kept.state.vaultNotices, "the vaults' notices")
    }

    // ---- an opening ended by the server's policy ----

    /**
     * A policy read while the account is open forbids the copy on this device: the copy is removed and the account is
     * composed again, open, over a new content. The kept content is closed by then and hands out nothing of its opening.
     */
    @Test fun afterThePolicysRemovalTheKeptContentIsEmptyAndTheNextIsANewOne() = runBlocking<Unit> {
        val a = app(KeptFiles())
        val (kept, _) = opened(a)
        val flow = kept.states
        kept.setQuery("ban")
        assertEquals("ban", kept.state.query, "it could")
        assertTrue(assertNotNull(a.vault).keptAtRest, "it could: the copy is kept at rest")
        server.forbids = true
        a.policies.fetch(a.clientFor(server.instance.origin), server.instance.now)
        a.policyWipe.running?.join()
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the account stays open")
        val now = assertNotNull(a.content, "the removal composed the account again")
        assertTrue(now !== kept, "a new content after the removal")
        assertNull(a.vault?.takeIf { it.closed }, "no closed vault is held as the open one")
        assertNothing(kept.state, "after the policy's removal the kept content's state")
        assertNothing(flow.value, "after the policy's removal the flow a screen kept")
    }
}
