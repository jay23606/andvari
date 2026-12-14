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
import io.silencelen.andvari.core.app.SignInAnswer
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
 * Over the real engine and the computer's real stores, with the settings unreadable and a stopped copy kept at rest:
 * the answer "Remove it from this computer" while an account is signed in but locked says the line of whose copy it is
 * (the locked account's own, or another account's), writes nothing and leaves the copy and the question as they were.
 */
class RestoredStopOtherEndsLockedRealStoresTest {
    private companion object {
        const val RESTORED_STOP = "restore.stopped"
        const val EMAIL = "alice@example.com"
        const val OTHER = "bob@example.com"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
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
    }

    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer, val instance: FakeInstance)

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
        return Run(dir, home, api, m, files, server, instance)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun Run.signUp(email: String = EMAIL) {
        val a = api
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        m.onSnapshot(a.snapshot)
    }

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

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

    private fun markAt(home: DesktopHome, named: Pair<String, String>): String? {
        if (!File(home.cacheDir, named.first).exists()) return null
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(named.first, named.second)
        try {
            return cache.clientState(RESTORED_STOP)
        } finally {
            cache.close()
        }
    }

    private suspend fun Run.stoppedCopyAtRest() {
        signUp()
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "me", "pw-Bank", listOf("https://Bank.test"), "", "", false), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        lock()
        writeMark()
        unlock()
        assertEquals(3, assertNotNull(api.snapshot.account).restoredStop.size, "the stopped copy is open")
    }

    private suspend fun bed(prefix: String): Pair<Run, Pair<String, String>> {
        val instance = FakeInstance(crypto)
        val r = start(java.nio.file.Files.createTempDirectory(prefix).toFile(), ItemServer(instance), instance)
        r.stoppedCopyAtRest()
        return r to assertNotNull(r.files.last)
    }

    private fun Run.restart(settings: Run.() -> Unit): Run {
        lock()
        server.items.clear()
        api.close()
        settings()
        return start(dir, server, instance)
    }

    private fun prefs(r: Run) = File(File(r.dir, DesktopHome.NEW_DIR), "desktop-prefs.json")
    private fun Run.damageSettings() = prefs(this).writeText("{damaged")

    private suspend fun Run.signIn(email: String = EMAIL) {
        api.entry.openSignIn(api.at())
        api.entry.openPasswordSignIn(api.at())
        assertEquals(ServerResult.DONE, api.entry.chooseOwnServer(api.at(), instance.origin))
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { api.entry.confirmTrustGate(it) }
        assertEquals(SignInAnswer.DONE, api.entry.submitSignIn(api.at(), email, strong))
        m.onSnapshot(api.snapshot)
    }

    /** "Remove it" answered: [expected] said (by said and by saidOn), nothing written to the settings or to the copy, the question stays. */
    private fun Run.removeSays(expected: Placeholder, named: Pair<String, String>, msg: String) {
        assertTrue(m.keepUnknown.value, "$msg: the settings cannot be read")
        assertTrue(home.stoppedCopyAtRest(), "$msg: a stopped copy is at rest")
        val db = File(home.cacheDir, named.first)
        val before = db.readBytes()
        var thrown: Throwable? = null
        try {
            m.answerKeepUnknown(false)
        } catch (t: Throwable) {
            thrown = t
        }
        assertNull(thrown, "$msg: nothing escapes")
        assertEquals(expected, (m.said.value?.text as? UiText.Ph)?.placeholder, "$msg: said")
        assertEquals(expected, (m.saidOn(api.snapshot)?.text as? UiText.Ph)?.placeholder, "$msg: saidOn")
        assertTrue(m.keepUnknown.value, "$msg: the question stays")
        assertNull(m.keepOffAsked.value, "$msg: the shared code's question is not raised")
        assertEquals("{damaged", prefs(this).readText(), "$msg: settings not written")
        assertTrue(before.contentEquals(db.readBytes()), "$msg: the copy at rest untouched")
        assertNotNull(markAt(home, named), "$msg: its mark stays")
    }

    @Test
    fun lockedWithTheStoppedCopyBeingItsOwnTheLineSaysRemoveItCanBeChosenAfterTheSignOut() = runBlocking<Unit> {
        val (r, named) = bed("rsoe-locked-own")
        val s = r.restart { damageSettings() }
        s.signIn()
        s.lock()
        s.removeSays(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, named, "locked own")
        s.api.close()
    }

    @Test
    fun lockedWithTheStoppedCopyBeingAnotherAccountsTheLineSaysSo() = runBlocking<Unit> {
        val (r, named) = bed("rsoe-locked-other")
        val s = r.restart { damageSettings() }
        s.signUp(OTHER)
        s.lock()
        s.removeSays(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, named, "locked other")
        s.api.close()
    }
}
