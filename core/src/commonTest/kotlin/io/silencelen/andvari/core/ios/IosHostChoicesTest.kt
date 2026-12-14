package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.client.items.ItemStore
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The iPhone host's choices ([IosHostChoices]), on the engine they are handed to. The iPhone app of 1.0.0 installs under
 * a new app id beside the app of today, and nothing of the old app is deleted (decided on 24 November 2026): so the
 * first-launch wipe finds every old store gone and touches nothing, and the new path names nothing of the old app's.
 * After a restore of the server the iPhone takes what the server holds.
 */
class IosHostChoicesTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    // ---- the first-launch wipe under a new id ----

    private fun started(stores: PreCutoverStores, state: MemoryDeviceState): EngineAppApi {
        val server = FakeInstance(crypto)
        return EngineAppApi(
            AppEngine(AppPlatform.IOS, "iPhone", BearerTransport(mapOf(server.origin to server)), state, MemoryDeviceState(), crypto, { server.now },
                baked = null, storeBuild = false, stores = stores, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also { it.start() }
    }

    /**
     * (O1) An app under a new id cannot reach the old app's stores, so a wipe that tried would at best find nothing and
     * at worst reach something it must not: the answer is "gone" for every store and touches nothing (it is an object
     * with no reference to any store). An engine started with it shows no old-data notice and sets the format marker. In
     * the same bed, an answer that says one store is still there shows the notice, so the notice could have come.
     */
    @Test fun anAppUnderANewIdFindsNoOldStoreAndShowsNoNotice() {
        assertSame(NothingOfTheOldAppUnderANewId, IosHostChoices.oldStores)
        for (store in PreCutoverStore.entries) assertTrue(IosHostChoices.oldStores.wipe(store), "$store: gone")
        val asked = ArrayList<Pair<PreCutoverStore, Boolean>>()
        val recorded = object : PreCutoverStores {
            override fun wipe(store: PreCutoverStore): Boolean = IosHostChoices.oldStores.wipe(store).also { asked += store to it }
        }
        val state = MemoryDeviceState()
        val a = started(recorded, state)
        assertEquals(PreCutoverStore.entries.map { it to true }, asked, "every store asked once, every answer gone")
        assertNull(a.snapshot.oldData, "no old-data notice")
        assertEquals(EngineAppApi.FORMAT, state.get(EngineAppApi.FORMAT_KEY), "the format marker is set")
        a.close()

        val stillThere = object : PreCutoverStores {
            override fun wipe(store: PreCutoverStore): Boolean = store != PreCutoverStore.SAVED_SESSIONS
        }
        val other = MemoryDeviceState()
        val b = started(stillThere, other)
        assertEquals(listOf(PreCutoverStore.SAVED_SESSIONS), assertNotNull(b.snapshot.oldData, "the notice comes for a store that stays").stores)
        assertNotEquals(EngineAppApi.FORMAT, other.get(EngineAppApi.FORMAT_KEY))
        b.close()
    }

    /**
     * (O2) The new path names nothing of the old app's: its App Group is the one named after the new app id, not the old
     * app's, and its Keychain service is none of the old app's. The old names are spelt here as the record of the old
     * app (its own code keeps them).
     */
    @Test fun theNewPathNamesNothingOfTheOldApps() {
        val oldAppGroup = "group.com.silencelen.andvari"
        val oldKeychainServices = setOf("io.silencelen.andvari", "io.silencelen.andvari.quickunlock")
        assertEquals("group.com.andvaripass.app", IosHostChoices.APP_GROUP)
        assertNotEquals(oldAppGroup, IosHostChoices.APP_GROUP)
        assertEquals("io.silencelen.andvari.ovh", IosHostChoices.KEYCHAIN_SERVICE)
        assertFalse(IosHostChoices.KEYCHAIN_SERVICE in oldKeychainServices)
    }

    // ---- the words of the Face ID prompts ----

    /** A reason as the engine could hand one over, built here at run time, with a right-to-left override inside it. */
    private fun engineReason(): String = buildString {
        append("device ")
        append(Char(0x202E))
        append(" 7")
    }

    private fun everyPrompt(): List<FaceIdPrompt> =
        listOf(FaceIdPrompt.Consent, FaceIdPrompt.Unlock, FaceIdPrompt.Confirm(engineReason()), FaceIdPrompt.ConfirmWithoutReason)

    /** Every prompt has a reason the system shows, and every one offers the same way back to the master password. */
    @Test fun everyFaceIdPromptHasAReasonAndOneSameFallbackButton() {
        val words = everyPrompt().map(IosHostChoices::faceIdWords)
        for (w in words) assertTrue(w.reason.isNotBlank(), "a blank reason shows no prompt")
        val fallback = words.first().fallbackButton
        assertTrue(fallback.isNotBlank(), "the fallback button is shown")
        for (w in words) assertEquals(fallback, w.fallbackButton, "one fallback button for every prompt")
    }

    /** A confirmation shows what the engine names, unchanged, a direction control included. */
    @Test fun aConfirmationShowsTheEnginesReasonUnchanged() {
        val plain = engineReason().filter { it != Char(0x202E) }
        assertEquals(plain, IosHostChoices.faceIdWords(FaceIdPrompt.Confirm(plain)).reason)
        val marked = engineReason()
        assertTrue(marked.contains(Char(0x202E)))
        assertEquals(marked, IosHostChoices.faceIdWords(FaceIdPrompt.Confirm(marked)).reason)
    }

    /** The three fixed reasons differ, and a confirmation never reads as an unlock. */
    @Test fun theFixedReasonsDifferAndAConfirmationNeverSaysUnlock() {
        val consent = IosHostChoices.faceIdWords(FaceIdPrompt.Consent).reason
        val unlock = IosHostChoices.faceIdWords(FaceIdPrompt.Unlock).reason
        val confirm = IosHostChoices.faceIdWords(FaceIdPrompt.ConfirmWithoutReason).reason
        assertEquals(3, setOf(consent, unlock, confirm).size, "three different reasons")
        assertTrue(unlock.isNotBlank())
        assertFalse(confirm.contains(unlock), "the confirmation does not hold the unlock's words")
        assertFalse(unlock.contains(confirm), "nor the unlock the confirmation's")
    }

    /** Turning quick unlock on and unlocking each show their own title, never the other's. */
    @Test fun theConsentAndTheUnlockAreNeverSwapped() {
        assertTrue(IosHostChoices.faceIdWords(FaceIdPrompt.Consent).reason.startsWith("Enable"))
        assertTrue(IosHostChoices.faceIdWords(FaceIdPrompt.Unlock).reason.startsWith("Unlock"))
    }

    // ---- after a restore: the rig of EngineRestoredTakeTest ----

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** [instance] with an honest item plane that keeps what is pushed. */
    private class Server(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        var lastJumpRev: Long? = null
        val items = ArrayList<SyncItem>()
        val pullsSince = ArrayList<Long>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.LINK_ACK -> WireResult.Ok(decode("{}"), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    pullsSince += since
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
                        items += SyncItem(
                            m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob,
                        )
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /**
     * (H1) The iPhone's choice after a restore is to take what the server holds, and an engine built with it does: the
     * sync that meets the restore takes the server's list, and the vault stays writable with no line of the stop. That
     * the iPhone's seam passes this value is read on the Mac (an iPhone test of the seam).
     */
    @Test fun theIphoneTakesWhatTheServerHoldsAfterARestore() = runBlocking<Unit> {
        assertEquals(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS, IosHostChoices.afterRestore)
        val instance = FakeInstance(crypto)
        val server = Server(instance)
        val files = Files()
        val engine = AppEngine(AppPlatform.IOS, "iPhone", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = IosHostChoices.oldStores, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, Records(), InMemorySaveQueue()), afterRestore = IosHostChoices.afterRestore)
        assertEquals(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS, engine.afterRestore)
        val a = EngineAppApi(engine).also { it.start() }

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
        // The next opening keeps the copy at rest.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val c = assertNotNull(a.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val backup = ArrayList(server.items)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Only here"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())

        // The server is put back from the backup: its counter jumps and its number is served.
        server.items.clear()
        server.items.addAll(backup)
        server.rev += 1_000_000_000L
        server.lastJumpRev = server.rev
        val pulls = server.pullsSince.size
        assertEquals(ActionResult.Ok, c.syncQuietly(), "the sync that met the restore")
        assertEquals(0L, server.pullsSince.drop(pulls).last(), "the full list was asked for")
        val v = assertNotNull(a.vault)
        assertFalse(v.items.halted || v.items.stoppedAtJump, "not halted")
        val st = assertNotNull(a.content).state
        assertFalse(st.serverStopped, "it can be saved")
        assertEquals(listOf("Bank"), st.items.map { it.name }.sorted(), "the server's items")
        assertEquals(emptyList(), assertNotNull(a.snapshot.account).restoredStop, "no line of the stop")
        for (copy in files.caches.values) assertNull(copy.clientState(ItemStore.RESTORED_STOP), "no mark in the copy")
        a.close()
    }
}
