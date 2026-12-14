package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy stopped at a jump of the server's change counter, over the shared code's real engine and this computer's real
 * stores ([DesktopHome]) as [TrustSeam] wires them: only its person's own end deletes it.
 * The answers to the computer's other questions and a server's policy leave it at rest with its mark; the switch "Keep
 * me signed in" stays as it was, and nothing says that a copy was removed. Each case shows first that the same answer
 * deletes a copy that is not stopped.
 */
class RestoredStopRealStoresTest {
    private companion object {
        /** The copy's client-state key of a stop, as the item engine writes it. */
        const val RESTORED_STOP = "restore.stopped"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The test server: an honest item plane, a policy it can turn to forbid copies, and the pushes it was sent. */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val pushed = ArrayList<String>()

        private fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy(forbid)), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    pushed += b.mutations.map { it.mutationId }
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

    /** The real cache files, with the last file opened recorded (its name and the account it was opened for). */
    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    private class Run(val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording)

    /** One start of the app over [dir], as [TrustSeam] builds it, on a computer with no key store. */
    private fun start(dir: File, server: ItemServer, instance: FakeInstance): Run {
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(home, api, m, files)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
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
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** The stop written into the copy at rest while locked, as the item engine writes it. */
    private fun Run.writeMark() {
        val (name, user) = assertNotNull(files.last)
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(name, user)
        try {
            val cursor = cache.cursor()
            cache.setClientState(RESTORED_STOP, "$cursor ${cursor + 1_000_000_000L}")
        } finally {
            cache.close()
        }
    }

    /** The mark read from the copy's file, or null (no file, or not stopped). */
    private fun markAt(home: DesktopHome, named: Pair<String, String>): String? {
        if (!File(home.cacheDir, named.first).exists()) return null
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(named.first, named.second)
        try {
            return cache.clientState(RESTORED_STOP)
        } finally {
            cache.close()
        }
    }

    /**
     * Signed up, "Keep me signed in" on (in a file only this account can read), "Bank" saved, the copy at rest; with
     * [stopped], stopped by its mark: open.
     */
    private suspend fun Run.copyAtRest(stopped: Boolean) {
        signUp(api)
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        assertTrue(home.vaultFileOnDisk(), "the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        lock()
        if (stopped) writeMark()
        unlock()
        assertEquals(if (stopped) 3 else 0, assertNotNull(api.snapshot.account).restoredStop.size, "stopped: $stopped")
    }

    private fun temp(name: String): File = java.nio.file.Files.createTempDirectory("andvari-e3b-$name").toFile()

    private fun prefsFile(dir: File) = File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json")

    /**
     * A restart into the lock screen of a computer whose kept sign-in an earlier build wrote unwrapped (no key store
     * here), [stopped] or not; the no-key-store question stands above the lock screen, and the run is handed back with
     * the copy's file named.
     */
    private suspend fun restartWithTheNoKeyStoreQuestion(name: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = temp(name)
        val r = start(dir, server, instance)
        r.copyAtRest(stopped)
        val named = assertNotNull(r.files.last)
        r.lock()
        r.api.close()
        // The settings as an earlier build wrote them (no "wraps"): its unwrapped sign-in is read once as its migration.
        val keptFor = Regex("\"keptFor\":\"([^\"]*)\"").find(prefsFile(dir).readText())?.groupValues?.get(1)
        prefsFile(dir).writeText(if (keptFor != null) "{\"keepSignIn\":true,\"keptFor\":\"$keptFor\"}" else "{\"keepSignIn\":true}")
        val s = start(dir, server, instance)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase)
        assertTrue(s.m.noKeyStoreQuestion.value, "the question stands above the lock screen")
        assertTrue(s.m.keepSignIn.value)
        return s to named
    }

    /** Locked, "do not keep me signed in" to the no-key-store question: a stopped copy at rest stays, and so does the switch. */
    @Test
    fun lockedTheNoKeyStoreAnswerLeavesTheStoppedCopyAndTheSwitch() = runBlocking<Unit> {
        val (twin, _) = restartWithTheNoKeyStoreQuestion("nokey-twin", stopped = false)
        twin.m.answerNoKeyStore(false)
        twin.m.onSnapshot(twin.api.snapshot)
        assertFalse(twin.home.vaultFileOnDisk(), "the same answer deletes a copy that is not stopped")
        assertFalse(twin.m.keepSignIn.value)
        twin.api.close()

        val (s, named) = restartWithTheNoKeyStoreQuestion("nokey", stopped = true)
        assertNotNull(markAt(s.home, named), "the stopped copy is at rest")
        val said = s.m.said.value
        s.m.answerNoKeyStore(false)
        s.m.onSnapshot(s.api.snapshot)
        assertTrue(s.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(s.home, named), "the copy keeps its mark")
        assertTrue(s.m.keepSignIn.value, "the switch stays on: it cannot go off without deleting the copy")
        assertEquals(said, s.m.said.value, "nothing is said")
        assertNull(s.api.snapshot.policyWipe)
        s.api.close()
    }

    /**
     * A start whose settings file cannot be read, a stopped copy at rest: "no" to the question leaves the copy at rest with
     * its mark, and the settings as they were (the question stays).
     */
    @Test
    fun unreadableSettingsTheNoAnswerLeavesTheStoppedCopy() = runBlocking<Unit> {
        suspend fun restart(name: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
            val instance = FakeInstance(crypto)
            val server = ItemServer(instance)
            val dir = temp(name)
            val r = start(dir, server, instance)
            r.copyAtRest(stopped)
            val named = assertNotNull(r.files.last)
            r.lock()
            r.api.close()
            prefsFile(dir).writeText("{damaged")
            val s = start(dir, server, instance)
            assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
            return s to named
        }
        val (twin, _) = restart("unknown-twin", stopped = false)
        twin.m.answerKeepUnknown(false)
        twin.m.onSnapshot(twin.api.snapshot)
        assertFalse(twin.home.vaultFileOnDisk(), "the same answer deletes a copy that is not stopped")
        twin.api.close()

        val (s, named) = restart("unknown", stopped = true)
        assertNotNull(markAt(s.home, named), "the stopped copy is at rest")
        s.m.answerKeepUnknown(false)
        s.m.onSnapshot(s.api.snapshot)
        assertTrue(s.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(s.home, named), "the copy keeps its mark")
        assertTrue(s.m.keepUnknown.value, "the question stays: the answer could not be written without deleting the copy")
        assertTrue(prefsFile(s.home.root).exists(), "the settings file is as it was, not set aside")
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, (s.m.said.value?.text as? UiText.Ph)?.placeholder, "why is said")
        s.api.close()
    }

    /**
     * The tick unticked over a stopped copy at rest, with no answer: the switch stays on and the copy stays. The person's
     * answer to the shared code's question, then the switch-off: the copy goes, the stop is over, the switch is off.
     */
    @Test
    fun keepMeSignedInOffGoesOnlyAfterTheAnswer() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val r = start(temp("keepoff"), server, instance)
        r.copyAtRest(stopped = true)
        val named = assertNotNull(r.files.last)
        r.m.setKeepSignIn(false)
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepSignIn.value, "unanswered: the switch stays on")
        assertNotNull(markAt(r.home, named), "and the stopped copy stays")
        assertTrue(r.home.stoppedCopyAtRest(), "the screens can tell why")

        assertNotNull(r.api.keepOffCheck(), "the question")
        r.m.keepOffConfirmed()
        assertFalse(r.home.stoppedCopyAtRest())
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.m.keepSignIn.value, "answered: the switch goes off")
        assertFalse(r.home.vaultFileOnDisk(), "the copy is gone")
        assertEquals(0, assertNotNull(r.api.snapshot.account).restoredStop.size, "the stop is over")
        assertEquals(listOf("Bank"), assertNotNull(r.api.content).state.items.map { it.name }, "the vault goes on from the server")
        r.api.close()
    }

    /**
     * A server's policy that now forbids copies, at the unlock of a copy at rest: one that is not stopped is removed and
     * its notice is set; a stopped one stays at rest with its mark, and no notice says that it went.
     */
    @Test
    fun aForbiddingPolicyAtTheUnlockLeavesTheStoppedCopy() = runBlocking<Unit> {
        suspend fun forbidAtUnlock(name: String, stopped: Boolean): Triple<Run, ItemServer, Pair<String, String>> {
            val instance = FakeInstance(crypto)
            val server = ItemServer(instance)
            val r = start(temp(name), server, instance)
            r.copyAtRest(stopped)
            val named = assertNotNull(r.files.last)
            r.lock()
            server.forbid = true
            server.pushed.clear()
            r.unlock()
            r.m.onSnapshot(r.api.snapshot)
            return Triple(r, server, named)
        }
        val (twin, _, _) = forbidAtUnlock("policy-twin", stopped = false)
        assertFalse(twin.home.vaultFileOnDisk(), "a copy that is not stopped is removed")
        assertNotNull(twin.api.snapshot.policyWipe, "and its notice is set")
        twin.api.close()

        val (r, _, named) = forbidAtUnlock("policy", stopped = true)
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the stopped copy keeps its mark")
        assertNull(r.api.snapshot.policyWipe, "no notice says that a copy was removed")
        r.api.close()
    }
}
