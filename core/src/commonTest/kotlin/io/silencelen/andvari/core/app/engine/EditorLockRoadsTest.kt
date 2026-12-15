package io.silencelen.andvari.core.app.engine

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
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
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
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An editor a lock closed, over the engine: only a lock notes an open editor that held work not saved yet ([VaultContent.editorUnsaved]).
 * The lock's road is [EngineAppApi.lock] (pressed, idle, the app leaving the screen and a policy's time all call it);
 * a sign-out, a switch to another account (a sign-out, then the other account), the policy's removal of the copy and
 * the app's own close each end the opening without a word of it. The app started again while locked says the line
 * from the record at rest, which holds a kind and a count only.
 */
class EditorLockRoadsTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val secret = "pw-bank-very-secret"

    /** Copies kept at rest, one durable cache per file. */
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

    /** The platform's files of the content's kept records. */
    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = InMemoryBlobs()
    }

    /** Items in each account's personal vault; the policy as [forbids] says (null: the instance's own). */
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

    /** One device: its state, files and kept records outlive each process ([start]). */
    private inner class Device {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val files = KeptFiles()
        val disk = Disk()
        lateinit var app: EngineAppApi

        /** A process of the app over this device. */
        fun start(): EngineAppApi = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = ContentStores(crypto, disk), keepsAtRest = { true }),
        ).also {
            it.start()
            app = it
        }

        fun unsavedName(origin: String, userId: String) = ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Sign-up of [email], kit, and opened again with the server's policy read: the vault takes saves. */
    private suspend fun signUp(d: Device, email: String) {
        val a = d.app
        d.server.account = email
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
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
        lockAndUnlock(d)
    }

    private suspend fun lockAndUnlock(d: Device): VaultContent {
        d.app.lock()
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, d.app.unlock(assertNotNull(d.app.snapshot.locked), strong))
        return assertNotNull(d.app.content)
    }

    /** Alice's open vault with the login Bank, and Bank's editor open holding unsaved work: the item's id. */
    private suspend fun editing(d: Device): String {
        signUp(d, "alice@example.com")
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", secret, listOf("https://bank.example"), "safe box 12", "", false), null))
        val id = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }).itemId
        c.openAttachmentDraft(id)
        c.editorUnsaved(true)
        return id
    }

    private fun assertNothingSaid(c: VaultContent, what: String) {
        assertNull(c.state.notice, "$what: ${c.state.notice}")
        assertEquals(emptyList(), c.state.lockCut.map { it.kind }, what)
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(120_000) { body() } }

    @Test
    fun aLockNotesTheEditorAndTheNextUnlockSaysItOnceByTheItemsName() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val next = lockAndUnlock(d)
        assertEquals(ContentNoticeKind.LOCK, next.state.noticeKind)
        val cut = next.state.lockCut.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertEquals("Bank", cut.name)
        assertEquals(CopyKey.LOCK_CUT_EDIT.english.replace("{0}", "Bank"), next.state.notice)
        assertFalse(next.state.notice!!.contains(secret))
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "after it was shown")
    }

    @Test
    fun aLockNotesANewItemsEditorWithoutAName() = bounded {
        val d = Device()
        d.start()
        signUp(d, "alice@example.com")
        val c = assertNotNull(d.app.content)
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        val cut = lockAndUnlock(d).state.lockCut.single()
        assertEquals(LockCutKind.ADDING, cut.kind)
        assertEquals("", cut.name)
        assertEquals(CopyKey.LOCK_CUT_NEW_ITEM.english, cut.line)
    }

    @Test
    fun aLockWithNoUnsavedWorkNotesNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        assertNotNull(d.app.content).editorUnsaved(false)
        assertNothingSaid(lockAndUnlock(d), "unsaved false")
    }

    @Test
    fun aSignOutNotesNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertEquals(AppPhase.ENTRY, d.app.snapshot.phase)
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted for the next sign-in")
        assertNull(d.disk.records[d.unsavedName(s.origin, s.userId)]?.read(), "nothing at rest")
    }

    @Test
    fun aSignOutAfterTheLockTakesTheEditorsRecord() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        d.app.lock()
        assertNotNull(d.disk.records[d.unsavedName(s.origin, s.userId)]?.read(), "it could: noted at rest by the lock")
        assertTrue(d.app.stores.holdsUnsaved(s.origin, s.userId), "it could: noted in memory")
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "the sign-out took it")
        assertNull(d.disk.records[d.unsavedName(s.origin, s.userId)]?.read(), "nothing at rest")
    }

    @Test
    fun aSwitchToAnotherAccountNotesNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val alice = assertNotNull(d.app.keeper.session)
        // One account at a time on a device: the switch is a sign-out, then the other account.
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(assertNotNull(d.app.signOutCheck())))
        signUp(d, "bob@example.com")
        assertNothingSaid(assertNotNull(d.app.content), "the other account")
        assertFalse(d.app.stores.holdsUnsaved(alice.origin, alice.userId), "nothing noted for the first account")
        assertNull(d.disk.records[d.unsavedName(alice.origin, alice.userId)]?.read(), "nothing at rest")
    }

    @Test
    fun thePolicysRemovalOfTheCopyNotesNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val kept = assertNotNull(d.app.content)
        val s = assertNotNull(d.app.keeper.session)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "it could: the copy is kept at rest")
        d.server.forbids = true
        d.app.policies.fetch(d.app.clientFor(d.instance.origin), d.instance.now)
        d.app.policyWipe.running?.join()
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "the account stays open")
        val now = assertNotNull(d.app.content)
        assertTrue(now !== kept, "it could: the removal composed a new content")
        assertNothingSaid(now, "after the removal")
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted")
        assertNothingSaid(lockAndUnlock(d), "the next unlock")
    }

    @Test
    fun theAppsOwnCloseNotesNothing() = bounded {
        val d = Device()
        d.start()
        editing(d)
        val s = assertNotNull(d.app.keeper.session)
        d.app.close()
        assertFalse(d.app.stores.holdsUnsaved(s.origin, s.userId), "nothing noted")
        assertNull(d.disk.records[d.unsavedName(s.origin, s.userId)]?.read(), "nothing at rest")
        val again = d.start()
        assertEquals(VaultUnlockResult.DONE, again.unlock(assertNotNull(again.snapshot.locked), strong))
        assertNothingSaid(assertNotNull(again.content), "the next start's unlock")
    }

    @Test
    fun startedAgainWhileLockedTheNextUnlockSaysTheNamelessLine_andNothingAtRestNamesTheItemOrHoldsAValue() = bounded {
        val d = Device()
        d.start()
        val id = editing(d)
        val s = assertNotNull(d.app.keeper.session)
        d.app.lock()
        val text = assertNotNull(d.disk.records[d.unsavedName(s.origin, s.userId)]?.read(), "noted at rest").decodeToString()
        for (gone in listOf("Bank", id, secret, "alice-at-bank", "safe box", "bank.example")) {
            assertFalse(text.contains(gone), "\"$gone\" at rest: $text")
        }
        assertTrue(text.replace(Regex("\"[^\"]*\""), "").all { it in "{}[],:0123456789" }, text)
        // The app is ended while locked and started again.
        d.app.close()
        val again = d.start()
        assertEquals(VaultUnlockResult.DONE, again.unlock(assertNotNull(again.snapshot.locked), strong))
        val next = assertNotNull(again.content)
        val cut = next.state.lockCut.single()
        assertEquals(LockCutKind.EDIT, cut.kind)
        assertEquals("", cut.name)
        assertEquals(CopyKey.LOCK_CUT_EDIT_AT_REST_ONE.english, next.state.notice)
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertNothingSaid(lockAndUnlock(d), "said once")
    }
}
