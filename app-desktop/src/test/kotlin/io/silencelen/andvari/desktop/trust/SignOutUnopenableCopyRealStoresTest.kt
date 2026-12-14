package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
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
import io.silencelen.andvari.desktop.trust.RestoreTestKit.Drawn
import kotlinx.coroutines.CompletableDeferred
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out question over a copy that cannot be opened, with the shared code's real engine and this computer's real
 * stores: a sign-in whose opening of the copy fails leaves the engine unlocked without a vault, its keys in memory, so
 * the first answer calls the engine. A stopped copy is kept at rest and the settings are unreadable, so the next
 * sign-in finds the copy held; the cache files fail to open while a switch is on.
 */
class SignOutUnopenableCopyRealStoresTest {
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

    /** The real cache files, with the last file opened recorded and a switch that makes every opening fail. */
    private class Switched(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        var failing = false
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            if (failing) throw IllegalStateException("this cache file cannot be opened now")
            return inner.open(fileName, userId)
        }
    }

    /** The real engine behind the screens' model, every call the question may make counted; a try can be held. */
    private class Spy(val api: EngineDesktopAppApi) : DesktopAppApi by api {
        var tries = 0
        var signOuts = 0
        var confirmed = 0
        var holdTry: CompletableDeferred<Unit>? = null

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            tries++
            holdTry?.await()
            return api.tryOpeningAgain(check)
        }

        override suspend fun signOut(): PlainResult {
            signOuts++
            return api.signOut()
        }

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            confirmed++
            return api.signOutConfirmed(check)
        }
    }

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val spy: Spy, val m: TrustModel, val files: Switched, val server: ItemServer, val instance: FakeInstance) {
        var closed = 0
        fun drawn() = Drawn { SignOutQuestion(m, null, api.snapshot) { closed++ } }
        fun file(name: String) = File(home.cacheDir, name)
    }

    private fun start(dir: File, server: ItemServer, instance: FakeInstance): Run {
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Switched(home.cacheFiles)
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
        val spy = Spy(api)
        val m = TrustModel(spy, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(dir, home, api, spy, m, files, server, instance)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun Run.signUp() {
        val a = api
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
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

    private fun prefs(r: Run) = File(File(r.dir, DesktopHome.NEW_DIR), "desktop-prefs.json")

    /**
     * The sign-in dead end: a stopped copy at rest, the app started again with its settings unreadable (so signed out,
     * the copy still held), and a sign-in whose opening of the copy fails. The engine is unlocked, holds its keys, and
     * has no vault. Returns the run and the copy's file name.
     */
    private suspend fun deadEnd(prefix: String): Pair<Run, String> {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory(prefix).toFile()
        val first = start(dir, server, instance)
        first.stoppedCopyAtRest()
        val name = assertNotNull(first.files.last).first
        first.lock()
        first.api.close()
        prefs(first).writeText("{damaged")
        val r = start(dir, server, instance)
        assertTrue(File(r.home.cacheDir, name).exists(), "the copy is held")
        r.files.failing = true
        r.api.entry.openSignIn(r.api.at())
        r.api.entry.openPasswordSignIn(r.api.at())
        assertEquals(ServerResult.DONE, r.api.entry.chooseOwnServer(r.api.at(), instance.origin))
        (r.api.snapshot.entry as? EntryScreen.TrustGate)?.let { r.api.entry.confirmTrustGate(it) }
        val failure = runCatching { r.api.entry.submitSignIn(r.api.at(), EMAIL, strong) }
        assertTrue(failure.isFailure, "the sign-in's opening fails: ${failure.getOrNull()}")
        assertIs<IllegalStateException>(failure.exceptionOrNull())
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "signed in")
        assertNull(r.api.content, "no vault")
        assertTrue(r.file(name).exists(), "the copy stays")
        return r to name
    }

    private fun shown(key: CopyKey) = UiText.of(key).shown()
    private fun shown(p: Placeholder) = UiText.ph(p).shown()
    private val unopenable get() = shown(CopyKey.SIGN_OUT_COPY_UNOPENABLE)
    private val tryAgain get() = shown(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN)
    private val delete get() = shown(CopyKey.SIGN_OUT_UNOPENABLE_DELETE)
    private val wayOut get() = shown(Placeholder.STAY_SIGNED_IN)

    /** The check says what the dead end of the sign-in says: the copy cannot be opened, and the first answer calls the engine. */
    private fun Run.assertDeadEndCheck(): SignOutCheck {
        val check = assertNotNull(api.signOutCheck())
        assertTrue(check.unopenableCopy, "the copy cannot be opened")
        assertFalse(check.unlockTriesAgain, "the keys are held: the first answer calls the engine")
        return check
    }

    private fun assertQuestionDrawn(lines: List<String>, what: String) {
        assertEquals(1, lines.count { it == unopenable }, "$what: the line, once: $lines")
        for (b in listOf(wayOut, tryAgain, delete)) assertEquals(1, lines.count { it == b }, "$what: '$b' once: $lines")
    }

    // ---- a. DONE ----

    @Test
    fun theFirstAnswerAfterTheFileHealedClosesTheQuestionOpensTheVaultAndDeletesNothing() = runBlocking<Unit> {
        val (r, name) = deadEnd("sou-done")
        try {
            r.assertDeadEndCheck()
            val d = r.drawn()
            try {
                assertQuestionDrawn(d.lines(), "before")
                r.files.failing = false
                assertTrue(d.press(tryAgain))
                assertEquals(Triple(1, 0, 0), Triple(r.spy.tries, r.spy.signOuts, r.spy.confirmed))
                assertEquals(1, r.closed, "the question closes")
                assertNotNull(r.api.content, "the vault is open")
                assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
                assertTrue(r.file(name).exists(), "nothing was deleted")
                assertFalse(assertNotNull(r.api.signOutCheck()).unopenableCopy, "the copy opens now")
            } finally {
                d.close()
            }
        } finally {
            r.api.close()
        }
    }

    // ---- b. FAILED ----

    @Test
    fun theFirstAnswerWhileTheFileIsStillBadLeavesTheSameQuestionAndSaysNothingNew() = runBlocking<Unit> {
        val (r, name) = deadEnd("sou-failed")
        try {
            val check = r.assertDeadEndCheck()
            val d = r.drawn()
            try {
                val before = d.lines()
                assertQuestionDrawn(before, "before")
                assertTrue(d.press(tryAgain))
                assertEquals(1, r.spy.tries)
                assertEquals(0, r.closed, "the question stands")
                assertEquals(before, d.lines(), "nothing new is said")
                assertSame(check, r.api.signOutCheck(), "the same check")
                assertEquals(false, d.disabled(tryAgain))
                assertEquals(false, d.disabled(delete))
                assertEquals(false, d.disabled(wayOut))
                assertNull(r.api.content)
                assertTrue(r.file(name).exists(), "nothing was deleted")
                assertEquals(Pair(0, 0), Pair(r.spy.signOuts, r.spy.confirmed))
                assertTrue(d.press(tryAgain), "and it can be pressed again")
                assertEquals(2, r.spy.tries)
                assertTrue(d.press(delete), "and so can the deletion")
                assertEquals(1, r.spy.confirmed)
            } finally {
                d.close()
            }
        } finally {
            r.api.close()
        }
    }

    // ---- c. STALE ----

    @Test
    fun theFirstAnswerOnACheckThatIsNoLongerThePresentOneTakesAFreshCheckAndDrawsTheOrdinaryQuestion() = runBlocking<Unit> {
        val (r, name) = deadEnd("sou-stale")
        try {
            val check = r.assertDeadEndCheck()
            val d = r.drawn()
            try {
                assertQuestionDrawn(d.lines(), "before")
                // The copy heals and opens by another road while the question stands on its old check.
                r.files.failing = false
                assertEquals(PlainResult.DONE, r.api.tryOpeningAgain(check))
                assertNotNull(r.api.content)
                assertTrue(d.press(tryAgain), "the old question takes the press")
                assertEquals(1, r.spy.tries)
                val lines = d.lines()
                assertFalse(unopenable in lines || tryAgain in lines || delete in lines, "the ordinary question is drawn: $lines")
                assertTrue(wayOut in lines, "with its way out: $lines")
                assertEquals(0, r.closed, "the question stands, as the ordinary one")
                assertTrue(r.file(name).exists(), "nothing was deleted")
                assertEquals(Pair(0, 0), Pair(r.spy.signOuts, r.spy.confirmed))
            } finally {
                d.close()
            }
        } finally {
            r.api.close()
        }
    }

    // ---- d. the second answer, the way out ----

    @Test
    fun theSecondAnswerDeletesTheCopyAndSignsOutWithNoSecondConfirmation() = runBlocking<Unit> {
        val (r, name) = deadEnd("sou-delete")
        try {
            r.assertDeadEndCheck()
            val d = r.drawn()
            try {
                d.lines()
                assertTrue(d.press(delete))
                assertEquals(Triple(0, 0, 1), Triple(r.spy.tries, r.spy.signOuts, r.spy.confirmed), "one press, one confirmed sign-out")
                assertFalse(r.file(name).exists(), "the copy is deleted")
                assertEquals(AppPhase.ENTRY, r.api.snapshot.phase, "signed out")
            } finally {
                d.close()
            }
        } finally {
            r.api.close()
        }
    }

    @Test
    fun theWayOutPressedWhileATryIsHeldClosesAndTheLateAnswerOpensNothing() = runBlocking<Unit> {
        val (r, name) = deadEnd("sou-wayout")
        try {
            r.assertDeadEndCheck()
            val hold = CompletableDeferred<Unit>()
            r.spy.holdTry = hold
            val d = r.drawn()
            try {
                d.lines()
                assertTrue(d.press(tryAgain))
                assertEquals(1, r.spy.tries)
                assertEquals(true, d.disabled(tryAgain))
                assertEquals(true, d.disabled(delete))
                assertEquals(false, d.disabled(wayOut), "the way out is never disabled")
                assertTrue(d.press(wayOut))
                assertEquals(1, r.closed, "the question closes")
                assertEquals(Pair(0, 0), Pair(r.spy.signOuts, r.spy.confirmed))
                assertTrue(r.file(name).exists())
                assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "nobody is signed out")
                // The try answers late, on a healed file: the engine opens the vault, the screen does nothing more.
                r.files.failing = false
                hold.complete(Unit)
                assertEquals(1, r.closed, "the late answer closes nothing more")
                assertEquals(Pair(0, 0), Pair(r.spy.signOuts, r.spy.confirmed))
                assertTrue(r.file(name).exists(), "nothing was deleted")
                assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
            } finally {
                d.close()
            }
        } finally {
            r.api.close()
        }
    }
}
