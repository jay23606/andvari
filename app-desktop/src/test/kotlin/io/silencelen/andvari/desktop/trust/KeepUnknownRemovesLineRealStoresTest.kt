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
import kotlin.test.assertTrue

/**
 * Over the real engine and the computer's real stores, drawn by [TrustApp]: the line under "Remove it from this
 * computer" is drawn once, directly under that answer, where no copy is kept here or a copy that is not stopped is, and
 * is not drawn over a stopped copy or over a mark that cannot be read. The harness is the one of
 * [RestoredStopUnreadableSettingsSignOutTest].
 */
class KeepUnknownRemovesLineRealStoresTest {
    private companion object {
        const val RESTORED_STOP = "restore.stopped"
        const val EMAIL = "alice@example.com"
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

    /** The stop mark written into the copy [name] while it is closed, as the item engine writes it. */
    private fun markInto(home: DesktopHome, name: String, user: String) {
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(name, user)
        try {
            val cursor = cache.cursor()
            cache.setClientState(RESTORED_STOP, "$cursor ${cursor + 1_000_000_000L}")
        } finally {
            cache.close()
        }
    }

    /** A copy kept at rest by an account that signed in with "keep me signed in", stopped where [stopped]. */
    private suspend fun Run.copyAtRest(stopped: Boolean) {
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
        if (!stopped) return unlock()
        val (name, user) = assertNotNull(files.last)
        markInto(home, name, user)
        unlock()
    }

    private suspend fun bed(prefix: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
        val instance = FakeInstance(crypto)
        val r = start(java.nio.file.Files.createTempDirectory("kurl-$prefix").toFile(), ItemServer(instance), instance)
        r.copyAtRest(stopped)
        return r to assertNotNull(r.files.last)
    }

    /** The computer started again with its settings damaged, so that the question stands. */
    private fun Run.restartWithDamagedSettings(): Run {
        lock()
        server.items.clear()
        api.close()
        File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")
        return start(dir, server, instance)
    }

    private fun ph(p: Placeholder) = UiText.ph(p).shown()
    private val removes get() = ph(Placeholder.KEEP_UNKNOWN_NO_REMOVES)
    private val no get() = ph(Placeholder.KEEP_UNKNOWN_NO)

    private fun Run.lines(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** Whether the line is drawn; where it is, exactly once and directly under the second answer; the flow agrees. */
    private fun Run.drawn(what: String): Boolean {
        val l = lines()
        assertTrue(no in l, "$what: the question is drawn: $l")
        val n = l.count { it == removes }
        if (n > 0) {
            assertEquals(1, n, "$what: once: $l")
            assertEquals(l.indexOf(no) + 1, l.indexOf(removes), "$what: directly under the second answer: $l")
        }
        assertEquals(n > 0, m.keepUnknownRemoves.value, "$what: the flow agrees with the screen: $l")
        return n > 0
    }

    @Test
    fun withNoCopyKeptHereTheLineIsDrawnUnderTheSecondAnswer() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val first = start(java.nio.file.Files.createTempDirectory("kurl-none").toFile(), ItemServer(instance), instance)
        first.api.close()
        File(File(first.dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")
        val s = start(first.dir, first.server, first.instance)
        assertTrue(s.m.keepUnknown.value)
        assertFalse(s.home.copyAtRest())
        assertTrue(s.drawn("no copy"))
        s.api.close()
    }

    @Test
    fun withACopyThatIsNotStoppedTheLineIsDrawnUnderTheSecondAnswer() = runBlocking<Unit> {
        val (r, named) = bed("ns", stopped = false)
        val s = r.restartWithDamagedSettings()
        assertTrue(File(s.home.cacheDir, named.first).exists())
        assertTrue(s.drawn("not stopped"))
        s.api.close()
    }

    @Test
    fun withACopyThatIsNotStoppedAndASignInTheLineIsDrawnUnderTheSecondAnswer() = runBlocking<Unit> {
        val (r, _) = bed("si", stopped = false)
        val s = r.restartWithDamagedSettings()
        s.api.entry.openSignIn(s.api.at())
        s.api.entry.openPasswordSignIn(s.api.at())
        assertEquals(ServerResult.DONE, s.api.entry.chooseOwnServer(s.api.at(), s.instance.origin))
        (s.api.snapshot.entry as? EntryScreen.TrustGate)?.let { s.api.entry.confirmTrustGate(it) }
        assertEquals(SignInAnswer.DONE, s.api.entry.submitSignIn(s.api.at(), EMAIL, strong))
        s.m.onSnapshot(s.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase)
        assertTrue(s.drawn("signed in, not stopped"))
        s.api.close()
    }

    @Test
    fun withAStoppedCopyKeptHereTheLineIsNotDrawn() = runBlocking<Unit> {
        val (r, _) = bed("st", stopped = true)
        val s = r.restartWithDamagedSettings()
        assertFalse(s.drawn("stopped"))
        s.api.close()
    }

    @Test
    fun withACopyWhoseMarkCannotBeReadTheLineIsNotDrawn() = runBlocking<Unit> {
        val (r, named) = bed("um", stopped = false)
        r.lock()
        r.server.items.clear()
        r.api.close()
        File(File(r.dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")
        File(r.home.cacheDir, named.first).writeText("not a database")
        val s = start(r.dir, r.server, r.instance)
        assertFalse(s.drawn("unreadable mark"))
        s.api.close()
    }
}
