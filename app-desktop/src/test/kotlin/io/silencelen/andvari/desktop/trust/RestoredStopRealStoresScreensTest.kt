package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceCardState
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
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The computer's screens over a copy stopped at a jump of the server's change counter, with the shared code's real
 * engine and this computer's real stores ([DesktopHome]) as [TrustSeam] wires them, a copy stopped by its mark. Each
 * case names what it attacks: a stopped copy goes only by its person's own end, after the question about the backup
 * file; every other road leaves it, and the switch, as they are, and says why. The stop holds only as far as the mark
 * in the copy holds.
 */
class RestoredStopRealStoresScreensTest {
    private companion object {
        /** The copy's client-state key of a stop, as the item engine writes it. */
        const val RESTORED_STOP = "restore.stopped"
        const val EMAIL = "alice@example.com"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /**
     * The test server: an honest item plane, a policy it can turn to forbid copies, answers set for a route, and every
     * route it was asked.
     */
    private class ItemServer(val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var rev = 1L

        /** The number of the server's last restoration jump, served with every pull. */
        var lastJumpRev: Long? = null
        val items = ArrayList<SyncItem>()
        val seen = ArrayList<WireRoute>()
        val answers = HashMap<WireRoute, WireResult<String>>()

        /** Run once, at the first request of its route, while that request is held (it has left, and is not answered yet). */
        val during = HashMap<WireRoute, suspend () -> Unit>()

        private fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        fun personalVault(): String = assertNotNull(instance.accounts.values.lastOrNull()?.personalWrap?.vaultId)

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            during.remove(route)?.invoke()
            answers[route]?.let { set ->
                return when (set) {
                    is WireResult.Ok -> WireResult.Ok(decode(set.value), set.status)
                    is WireResult.Refused -> set
                    is WireResult.NoAnswer -> set
                }
            }
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy(forbid)), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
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

    /** The real cache files, with the last file opened recorded (its name and the account it was opened for). */
    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    private class Run(val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val state: JsonDeviceState, val files: Recording, val server: ItemServer)

    /** One start of the app over [dir], as [TrustSeam] builds it, on a computer with no key store. */
    private fun start(dir: File, server: ItemServer, instance: FakeInstance): Run {
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val state = JsonDeviceState(home.stateFile())
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = state, secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(home, api, m, state, files, server)
    }

    private fun newRun(name: String): Run {
        val instance = FakeInstance(crypto)
        return start(temp(name), ItemServer(instance), instance)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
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
     * Signed up, "Keep me signed in" on (in a file only this account can read), "Bank" saved and sent, the copy at rest;
     * with [stopped], stopped by its mark: open.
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

    private fun temp(name: String): File = java.nio.file.Files.createTempDirectory("andvari-a2b-$name").toFile()

    private fun prefsFile(dir: File) = File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json")

    private fun saidPlaceholder(m: TrustModel): Placeholder? = (m.said.value?.text as? UiText.Ph)?.placeholder

    private fun ph(p: Placeholder): String = UiText.ph(p).shown()

    private fun Run.window(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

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

    /** A start whose settings file cannot be read, over a copy at rest, [stopped] or not; the run and the copy's file. */
    private suspend fun restartWithUnreadableSettings(name: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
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

    /**
     * A copy at rest unlocked after the server's rules turned to forbid a copy: the opening's read of the rules has left
     * and is served as forbidding, and the copy meets the server's jump at a pull of its own before that answer is taken.
     * The answer then owes the removal of a copy that is stopped; the run leaves it. Open, the copy's file named.
     */
    private suspend fun stoppedWhileItsRemovalIsOwed(name: String): Pair<Run, Pair<String, String>> {
        val r = newRun(name)
        r.copyAtRest(stopped = false)
        val named = assertNotNull(r.files.last)
        r.lock()
        r.server.forbid = true
        r.server.during[WireRoute.CLIENT_POLICY] = {
            r.server.rev += 1_000_000_000L
            r.server.lastJumpRev = r.server.rev
            assertNotNull(r.api.content).syncQuietly()
        }
        r.unlock()
        assertTrue(r.server.during.isEmpty(), "the copy met the jump while the read of the rules was held")
        return r to named
    }

    // ---- "do not keep me signed in", and "Turn it off" ----

    /**
     * Attack: a locked computer whose copy is stopped, "do not keep me signed in" to the no-key-store question. It asks
     * about the backup file first, and the switch and the copy stay; "Turn it off" then deletes the copy and ends the stop.
     */
    @Test
    fun lockedNotKeepingWithoutAKeyStoreAsksFirstThenTurnItOffDeletesTheStoppedCopy() = runBlocking<Unit> {
        val (twin, _) = restartWithTheNoKeyStoreQuestion("b1-twin", stopped = false)
        twin.m.answerNoKeyStore(false)
        twin.m.onSnapshot(twin.api.snapshot)
        assertNull(twin.m.keepOffAsked.value, "a copy that is not stopped: nothing asked")
        assertFalse(twin.home.vaultFileOnDisk(), "and the same answer deletes it at once")
        twin.api.close()

        val (s, named) = restartWithTheNoKeyStoreQuestion("b1", stopped = true)
        assertNotNull(markAt(s.home, named), "the stopped copy is at rest")
        s.m.answerNoKeyStore(false)
        s.m.onSnapshot(s.api.snapshot)
        val asked = assertNotNull(s.m.keepOffAsked.value, "the question is up on the lock screen")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_LOCKED, asked.line.key)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase)
        assertTrue(s.m.keepSignIn.value, "the switch is still on")
        assertTrue(s.home.vaultFileOnDisk(), "the copy is still there")
        // The kept sign-in is still the unwrapped one that raised it, so the no-key-store question stays up too, under the
        // keep-off question's window, which takes every click while it is up.
        assertTrue(s.m.noKeyStoreQuestion.value, "the no-key-store question stays up beneath it")

        s.m.keepOffConfirmed()
        s.m.onSnapshot(s.api.snapshot)
        assertNull(s.m.keepOffAsked.value)
        assertFalse(s.home.vaultFileOnDisk(), "Turn it off: the stopped copy is gone")
        assertFalse(s.m.keepSignIn.value, "and the switch is off")
        assertFalse(s.m.noKeyStoreQuestion.value, "with the switch off, the no-key-store question goes")
        s.unlock()
        assertEquals(emptyList(), assertNotNull(s.api.snapshot.account).restoredStop, "the next unlock is not stopped")
        assertEquals(listOf("Bank"), assertNotNull(s.api.content).state.items.map { it.name }, "it composes from the server")
        s.api.close()
    }

    /**
     * Attack: the tick unticked over an open stopped copy at rest, then "Turn it off" from its question. The copy is
     * deleted, the stop is over and the switch is off.
     */
    @Test
    fun turnItOffFromTheTickDeletesTheOpenStoppedCopyAndEndsTheStop() = runBlocking<Unit> {
        val r = newRun("a5")
        r.copyAtRest(stopped = true)
        val named = assertNotNull(r.files.last)
        r.m.setKeepSignIn(false)
        r.m.onSnapshot(r.api.snapshot)
        assertNotNull(r.m.keepOffAsked.value, "the question is up")
        assertNotNull(markAt(r.home, named), "the stopped copy is at rest")
        assertTrue(r.m.keepSignIn.value)

        r.m.keepOffConfirmed()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value)
        assertFalse(r.home.vaultFileOnDisk(), "the stopped copy is gone")
        assertEquals(emptyList(), assertNotNull(r.api.snapshot.account).restoredStop, "the stop is over")
        assertFalse(r.m.keepSignIn.value, "the switch is off")
        assertEquals(listOf("Bank"), assertNotNull(r.api.content).state.items.map { it.name }, "the vault goes on")
        r.api.close()
    }

    /**
     * An answer that reaches the shared code by another road than the model's own "Turn it off": until a snapshot comes,
     * the model's question stays on show and the tick waits for it; the snapshot that follows puts it away, and the next
     * untick switches off.
     */
    @Test
    fun anAnswerByAnotherRoadIsFollowedAtTheNextSnapshotAndTheNextUntickSwitchesOff() = runBlocking<Unit> {
        val r = newRun("other-road")
        r.copyAtRest(stopped = true)
        r.m.setKeepSignIn(false)
        r.m.onSnapshot(r.api.snapshot)
        val asked = assertNotNull(r.m.keepOffAsked.value, "the model's question is up")
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, r.api.keepOffConfirmed(asked))
        assertFalse(r.home.stoppedCopyAtRest(), "the stopped copy went by that answer")
        r.m.setKeepSignIn(false)
        assertTrue(r.m.keepSignIn.value, "before a snapshot the question on show still holds the tick")
        assertNotNull(r.m.keepOffAsked.value)

        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value, "the snapshot puts the question away")
        r.m.setKeepSignIn(false)
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.m.keepSignIn.value, "the next untick switches off")
        assertFalse(r.home.vaultFileOnDisk())
        assertEquals(0, assertNotNull(r.api.snapshot.account).restoredStop.size, "the stop is over")
        r.api.close()
    }

    // ---- the switch stays on and says why ----

    /**
     * Attack: a start whose settings cannot be read, over a stopped copy: "no" deletes nothing, the question stays, and
     * the person is told why the switch stays.
     */
    @Test
    fun unreadableSettingsTheNoAnswerKeepsTheStoppedCopyAndSaysWhy() = runBlocking<Unit> {
        val (twin, _) = restartWithUnreadableSettings("b2-twin", stopped = false)
        twin.m.answerKeepUnknown(false)
        twin.m.onSnapshot(twin.api.snapshot)
        assertFalse(twin.home.vaultFileOnDisk(), "a copy that is not stopped goes at once")
        assertKeepStaysForm(null, saidPlaceholder(twin.m), "and nothing says it stays")
        twin.api.close()

        val (s, named) = restartWithUnreadableSettings("b2", stopped = true)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "the first screen, with no session")
        assertIs<EntryScreen.FirstRun>(s.api.snapshot.entry)
        assertNull(s.api.signOutCheck(), "the shared code has no question to hand here")
        assertNull(s.api.keepOffCheck())
        assertNotNull(markAt(s.home, named), "the stopped copy is at rest")
        s.m.answerKeepUnknown(false)
        s.m.onSnapshot(s.api.snapshot)
        assertTrue(s.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(s.home, named), "the copy keeps its mark")
        assertTrue(s.m.keepUnknown.value, "the question stays")
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, saidPlaceholder(s.m), "and why is said under it")
        assertNotNull(s.m.saidOn(s.api.snapshot), "on the screen on show")
        s.api.close()
    }

    /**
     * Attack: a server's policy that now forbids copies, at the unlock of a stopped copy at rest. Nothing goes, nothing
     * untrue is said, and the switch waits for the person's own end, at the unlock and at the next snapshot.
     */
    @Test
    fun aForbiddingPolicyOverAStoppedCopyLeavesTheSwitchAndSaysNothingUntrue() = runBlocking<Unit> {
        val twin = newRun("b4-twin")
        twin.copyAtRest(stopped = false)
        twin.lock()
        twin.server.forbid = true
        twin.unlock()
        twin.m.onSnapshot(twin.api.snapshot)
        assertFalse(twin.home.vaultFileOnDisk(), "a copy that is not stopped is removed")
        assertFalse(twin.m.keepSignIn.value, "the switch goes off")
        assertEquals(Placeholder.KEEP_FORBIDDEN, saidPlaceholder(twin.m), "and the policy's line is said")
        twin.api.close()

        val (r, named) = stoppedWhileItsRemovalIsOwed("b4")
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepForbidden(), "the policy forbids a copy")
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the copy keeps its mark")
        assertNull(r.api.snapshot.policyWipe, "no notice says that a copy was removed")
        assertTrue(r.m.keepSignIn.value, "the switch stays on")
        assertNotEquals(Placeholder.KEEP_FORBIDDEN, saidPlaceholder(r.m), "nothing says the sign-in is not kept")
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepSignIn.value, "at the next snapshot too")
        assertNotEquals(Placeholder.KEEP_FORBIDDEN, saidPlaceholder(r.m))
        assertEquals(3, assertNotNull(r.api.snapshot.account).restoredStop.size, "the stop holds")
        r.api.close()
    }

    /**
     * Attack: a rule turned to forbid copies after the stop. A stopped copy reads no rules, so nothing is asked of the
     * server, the switch stays as it was, nothing about a forbidding is shown, and nothing is removed or owed.
     */
    @Test
    fun aRuleTurnedToForbidAfterTheStopIsNotReadOverAStoppedCopy() = runBlocking<Unit> {
        val r = newRun("b4-late")
        r.copyAtRest(stopped = true)
        val named = assertNotNull(r.files.last)
        r.lock()
        r.server.forbid = true
        r.server.seen.clear()
        r.unlock()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(WireRoute.CLIENT_POLICY in r.server.seen, "the rules are not read over a stopped copy: ${r.server.seen}")
        assertFalse(r.m.keepForbidden(), "the rule is not known")
        assertFalse(r.api.snapshot.policyWipeOwed, "nothing is owed")
        assertNull(r.api.snapshot.policyWipe, "no notice says that a copy was removed")
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the copy keeps its mark")
        assertTrue(r.m.keepSignIn.value, "the switch is as it was")
        assertNotEquals(Placeholder.KEEP_FORBIDDEN, saidPlaceholder(r.m), "nothing about a forbidding is said")
        assertEquals(3, assertNotNull(r.api.snapshot.account).restoredStop.size, "the stop holds")
        r.api.close()
    }

    /**
     * What is so: under a policy that forbids copies, the shared code counts the removal of a stopped copy as owed (it
     * waits for the sign-out), so the tick takes the owed removal's branch first: it says the policy's line, asks no
     * question about the backup file, and deletes nothing. The switch stays on; the copy goes by a sign-out.
     */
    @Test
    fun aForbiddingPolicyOverAStoppedCopyTheTickTakesTheOwedRemovalsBranch() = runBlocking<Unit> {
        val (r, _) = stoppedWhileItsRemovalIsOwed("b4-tick")
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepForbidden() && r.m.policyRemovalOwed(), "the removal is owed, and waits")
        assertNotNull(r.api.keepOffCheck(), "a question could be asked")
        r.m.setKeepSignIn(false)
        assertNull(r.m.keepOffAsked.value, "no question")
        assertTrue(r.m.keepSignIn.value, "the switch stays on")
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertEquals(Placeholder.KEEP_FORBIDDEN_STOPPED, saidPlaceholder(r.m), "the owed removal's line")
        assertNotNull(r.api.signOutCheck()?.restoredLine, "the sign-out asks about the backup file")
        r.api.close()
    }

    /**
     * After the answered sign-out (the stopped copy gone with it), a sign-in again: the tick switches off at once, and
     * nothing says that it stays on.
     */
    @Test
    fun afterTheAnsweredSignOutTheTickSwitchesOffAtOnce() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val r = start(temp("signed-out"), ItemServer(instance), instance)
        r.copyAtRest(stopped = true)
        assertTrue(r.home.stoppedCopyAtRest(), "before: a stopped copy at rest")
        val ask = SignOutAsk(r.m, SignOutAct.SignOut) {}
        assertNotNull(ask.check?.restoredLine, "the sign-out asks about the backup file")
        ask.proceed()
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.ENTRY, r.api.snapshot.phase)
        assertFalse(r.home.stoppedCopyAtRest(), "the copy went with the answered sign-out")

        r.api.entry.openSignIn(r.api.at())
        r.api.entry.openPasswordSignIn(r.api.at())
        assertEquals(ServerResult.DONE, r.api.entry.chooseOwnServer(r.api.at(), instance.origin))
        (r.api.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, r.api.entry.confirmTrustGate(it)) }
        assertEquals(io.silencelen.andvari.core.app.SignInAnswer.DONE, r.api.entry.submitSignIn(r.api.at(), EMAIL, strong))
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
        r.m.setKeepSignIn(true)
        r.m.answerNoKeyStore(true)
        assertTrue(r.m.keepSignIn.value)
        r.m.clearSaid()
        r.m.setKeepSignIn(false)
        assertNull(r.m.keepOffAsked.value, "nothing asked")
        assertFalse(r.m.keepSignIn.value, "off at once")
        assertKeepStaysForm(null, saidPlaceholder(r.m), "nothing says it stays")
        r.api.close()
    }

    // ---- a fork over a stopped copy ----

    /**
     * Attack: a server that serves a forked card over a stopped copy. The copy reads, and the backup is offered beside the
     * fork card: pressed, its panel opens on the vault page with the stopped copy's line, no files, and nothing is sent.
     */
    @Test
    fun aForkOverAStoppedCopyOffersTheBackupBesideTheForkCard() = runBlocking<Unit> {
        val r = newRun("b3")
        r.copyAtRest(stopped = true)
        r.lock()
        r.server.seen.clear()
        r.unlock()
        assertTrue(r.server.seen.isNotEmpty(), "the recorder sees the unlock's reads")
        r.lock()
        val pins = PinStore(r.state)
        val origin = assertNotNull(r.api.snapshot.instance).label.origin
        assertTrue(pins.markForked(assertNotNull(pins.get(origin))), "the fork is marked")
        r.unlock()
        val s = r.api.snapshot
        assertIs<InstanceCardState.Stopped>(assertNotNull(s.instance).card)
        assertTrue(forked(s), "a fork: Settings is not offered")
        assertEquals(3, assertNotNull(s.account).restoredStop.size, "the copy is still stopped")
        val c = assertNotNull(r.m.content.value, "the copy is open")
        assertTrue(c.state.items.any { it.name == "Bank" }, "and reads")

        val d = RestoreTestKit.Drawn { TrustApp(r.m, null, "log") }
        try {
            val before = d.lines()
            assertTrue(UiText.of(CopyKey.CARD_FORK).shown() in before, before.toString())
            r.server.seen.clear()
            assertTrue(d.press(ph(Placeholder.EXPORT_BACKUP)), "the backup is offered beside the fork card: $before")
            r.m.onSnapshot(r.api.snapshot)
            val v = assertNotNull(assertNotNull(r.m.content.value).state.exporting, "the panel opens")
            assertEquals(ExportKind.BACKUP, v.kind)
            assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, v.offlineNote, "the stopped copy's line")
            assertFalse(v.includeAttachments, "no files")
            assertFalse(filesTickShown(r.api.snapshot.account), "no files tick")
            val after = d.lines()
            assertTrue(ph(Placeholder.EXPORT_CHOOSE_PLACE) in after, "drawn on the vault page: $after")
            assertTrue(forked(r.api.snapshot))
            assertEquals(emptyList(), r.server.seen, "nothing is sent")
        } finally {
            d.close()
        }
        r.api.close()
    }

    /** The pin record of [origin] made unreadable, as a damaged record reads. */
    private fun Run.damagePin(origin: String) {
        state.set("ovh.pin|$origin", "{damaged")
    }

    /**
     * What is so: a damaged pin record over a stopped copy, locked, as the real engine has it. The unlock is refused; the
     * lock screen draws "Forget this server" and "Sign out", whose question says the backup line; no backup can be made
     * while the copy cannot be opened.
     */
    @Test
    fun aDamagedPinOverALockedStoppedCopyBlocksTheUnlockAndKeepsTheSignOut() = runBlocking<Unit> {
        val r = newRun("damaged-locked")
        r.copyAtRest(stopped = true)
        r.lock()
        r.damagePin(assertNotNull(r.api.snapshot.instance).label.origin)
        assertEquals(VaultUnlockResult.SERVER_BLOCKED, r.api.unlock(assertNotNull(r.api.snapshot.locked), strong))
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.LOCKED, r.api.snapshot.phase)
        assertIs<InstanceCardState.Damaged>(assertNotNull(r.api.snapshot.instance).card)
        val drawn = r.window()
        assertTrue(UiText.of(CopyKey.FORGET_THIS_SERVER).shown() in drawn, drawn.toString())
        assertTrue(ph(Placeholder.SIGN_OUT) in drawn, drawn.toString())
        assertFalse(ph(Placeholder.EXPORT_BACKUP) in drawn, drawn.toString())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, r.api.signOutCheck()?.restoredLine?.key, "the sign-out asks about the backup file")
        r.api.close()
    }

    /**
     * What is so: a pin record damaged while a stopped copy is open, as the real engine has it: the server is stopped on
     * this computer (a fork for the screens), the fork's line and "Forget this server" are drawn, and the backup beside them.
     */
    @Test
    fun aDamagedPinOverAnOpenStoppedCopyKeepsTheBackupBesideTheCard() = runBlocking<Unit> {
        val r = newRun("damaged-open")
        r.copyAtRest(stopped = true)
        r.damagePin(assertNotNull(r.api.snapshot.instance).label.origin)
        r.m.syncNow()
        r.m.onSnapshot(r.api.snapshot)
        val s = r.api.snapshot
        assertEquals(AppPhase.UNLOCKED, s.phase)
        assertIs<InstanceCardState.Damaged>(assertNotNull(s.instance).card)
        assertTrue(assertNotNull(s.account).serverStopped)
        assertTrue(forked(s))
        assertNotNull(r.m.content.value, "the copy is open")
        val drawn = r.window()
        assertTrue(UiText.of(CopyKey.CARD_FORK).shown() in drawn, drawn.toString())
        assertTrue(UiText.of(CopyKey.FORGET_THIS_SERVER).shown() in drawn, drawn.toString())
        assertTrue(ph(Placeholder.EXPORT_BACKUP) in drawn, drawn.toString())
        r.api.close()
    }

    // ---- what the round's roads send ----

    /**
     * Attack: the round's roads to the backup file on a stopped copy ask the stopped server nothing: the sign-out
     * question's backup button, the keep-off question's backup and Sync now.
     */
    @Test
    fun theRoadsToTheBackupOfAStoppedCopySendNothing() = runBlocking<Unit> {
        val r = newRun("a4")
        r.copyAtRest(stopped = true)
        r.lock()
        r.server.seen.clear()
        r.unlock()
        assertTrue(r.server.seen.isNotEmpty(), "the recorder sees the unlock's reads")
        val c = assertNotNull(r.m.content.value)

        r.server.seen.clear()
        val signOut = RestoreTestKit.Drawn { SignOutQuestion(r.m, null, r.api.snapshot) {} }
        try {
            assertTrue(signOut.press(ph(Placeholder.EXPORT_BACKUP)), "the sign-out question offers the backup")
        } finally {
            signOut.close()
        }
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(ExportKind.BACKUP, assertNotNull(c.state.exporting).kind)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
        assertEquals(emptyList(), r.server.seen, "the sign-out question's backup sends nothing")
        c.closeExport()

        r.m.setKeepSignIn(false)
        assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        val keepOff = RestoreTestKit.Drawn { TrustApp(r.m, null, "log") }
        try {
            assertTrue(keepOff.press(ph(Placeholder.EXPORT_BACKUP)), "the keep-off question offers the backup")
        } finally {
            keepOff.close()
        }
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(r.m.content.value).state.exporting).kind)
        assertTrue(r.m.keepSignIn.value)
        assertEquals(emptyList(), r.server.seen, "the keep-off question's backup sends nothing")

        r.server.seen.clear()
        r.m.syncNow()
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(emptyList(), r.server.seen, "Sync now sends nothing")
        r.api.close()
    }

    // ---- the other ends, as they are ----

    /** The deletion's preview as a server answers it, its one vault the personal one. */
    private fun Run.deletionPlanned() {
        server.answers[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["${server.personalVault()}"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
    }

    private fun Run.deleteTheAccount(): DeletionResult? {
        m.run({ settings.openDeletion() })
        m.onSnapshot(api.snapshot)
        var answer: DeletionResult? = null
        m.deleteAccount(assertNotNull(api.snapshot.account?.deletion), EMAIL, strong, null) { answer = it }
        m.onSnapshot(api.snapshot)
        return answer
    }

    /**
     * The account's deletion over a stopped copy, as the engine answers it: the stopped server's refusal (its line is
     * [CopyKey.RESTORED_NOT_ASKED]), nothing sent, and the copy and its mark stay. A copy that is not stopped goes with
     * the same deletion.
     */
    @Test
    fun theAccountsDeletionOverAStoppedCopyIsRefusedAsTheStoppedServersRefusalAndNothingLeaves() = runBlocking<Unit> {
        val twin = newRun("del-twin")
        twin.copyAtRest(stopped = false)
        twin.deletionPlanned()
        twin.server.answers[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(DeletionResult.DONE, twin.deleteTheAccount())
        assertFalse(twin.home.vaultFileOnDisk(), "a copy that is not stopped goes with the deletion")
        twin.api.close()

        val r = newRun("del")
        r.copyAtRest(stopped = true)
        val named = assertNotNull(r.files.last)
        r.deletionPlanned()
        r.server.answers[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        val sent = r.server.seen.size
        val answer = r.api.settings.openDeletion()
        assertEquals(PlainResult.SERVER_STOPPED, answer)
        assertEquals(CopyKey.RESTORED_NOT_ASKED, answer.sentence)
        val left = r.server.seen.drop(sent)
        assertTrue(WireRoute.ACCOUNT_DELETE_PREVIEW !in left && WireRoute.ACCOUNT_DELETE !in left, "nothing of the deletion leaves: $left")
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
        assertTrue(r.home.vaultFileOnDisk(), "the stopped copy stays at rest")
        assertNotNull(markAt(r.home, named), "with its mark")
        assertTrue(r.m.keepSignIn.value, "the switch cannot go off over the stopped copy")
        r.api.close()
    }

    /**
     * The forgetting after a deletion of unknown outcome whose request left before the copy stopped, as the engine answers
     * it: after its confirmation it is a stop's own end, DONE and the first screen, and the copy and its mark go. A copy
     * that is not stopped goes with the same forgetting.
     */
    @Test
    fun theForgettingAfterAnUnknownDeletionOfACopyThatStoppedAfterItEndsTheStopAndDeletesTheCopy() = runBlocking<Unit> {
        suspend fun forgotten(name: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
            val r = newRun(name)
            r.copyAtRest(stopped = false)
            val named = assertNotNull(r.files.last)
            r.deletionPlanned()
            r.server.answers[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            if (stopped) {
                r.server.during[WireRoute.ACCOUNT_DELETE] = {
                    r.server.rev += 1_000_000_000L
                    r.server.lastJumpRev = r.server.rev
                    assertNotNull(r.api.content).syncQuietly()
                }
            }
            assertEquals(DeletionResult.OUTCOME_UNKNOWN, r.deleteTheAccount())
            if (stopped) {
                assertTrue(r.server.during.isEmpty(), "the copy met the jump while the deletion's request was held")
                r.m.onSnapshot(r.api.snapshot)
                assertEquals(3, assertNotNull(r.api.snapshot.account).restoredStop.size, "the copy stopped after the request left")
                r.lock()
                assertNotNull(markAt(r.home, named), "with its mark")
            }
            val offer = assertNotNull(r.m.forgetUnknownCheck(), "the forgetting is offered")
            val lines = forgetUnknownConfirmLines(offer).map { it.shown() }
            if (stopped) {
                assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, assertNotNull(offer.restoredLine).key)
                assertEquals(UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT).shown(), lines.first(), "the second step starts with the backup line")
                assertEquals(3, lines.size)
            } else {
                assertNull(offer.restoredLine)
                assertEquals(2, lines.size)
            }
            r.m.askToForgetAfterUnknownDeletion(offer)
            assertNotNull(r.m.forgetAfterUnknownDeletion(offer))
            r.m.onSnapshot(r.api.snapshot)
            assertEquals(AppPhase.ENTRY, r.api.snapshot.phase)
            return r to named
        }
        val (twin, _) = forgotten("unk-twin", stopped = false)
        assertFalse(twin.home.vaultFileOnDisk(), "a copy that is not stopped goes with the forgetting")
        twin.api.close()

        val (r, named) = forgotten("unk", stopped = true)
        assertFalse(r.home.vaultFileOnDisk(), "the stopped copy is deleted")
        assertNull(markAt(r.home, named), "with its mark")
        assertIs<EntryScreen.FirstRun>(r.api.snapshot.entry)
        assertNull(r.api.snapshot.keptSignedOut)
        assertFalse(r.m.keepSignIn.value, "the stop's own end switches it off")
        r.api.close()
    }

    // ---- the question before "Keep me signed in" goes off draws the check as the engine hands it ----

    /**
     * A copy at rest with one change made here that the server does not have (made while it did not answer), then stopped
     * by its mark while locked, and open. Nothing can be saved once it is stopped.
     */
    private suspend fun Run.stoppedWithAChangeWaiting() {
        copyAtRest(stopped = false)
        server.answers[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(ActionResult.Ok, assertNotNull(api.content).saveLogin(null, login("Shop"), null))
        server.answers.remove(WireRoute.PUSH)
        lock()
        writeMark()
        unlock()
        assertEquals(3, assertNotNull(api.snapshot.account).restoredStop.size, "stopped")
        assertEquals(1, assertNotNull(api.keepOffCheck()).unsentChanges, "one change waits")
    }

    /**
     * "Forget this server" over an open stopped copy at rest with a change waiting: the question draws its check, the plain
     * call and the unanswered question delete nothing, and only the confirmation deletes the copy and its mark. The
     * restored server is sent none of the waiting changes.
     */
    @Test
    fun forgetThisServerOverAStoppedCopyAtRestDeletesOnlyAfterTheConfirmationAndSendsNothing() = runBlocking<Unit> {
        val r = newRun("b2-forget")
        r.stoppedWithAChangeWaiting()
        val named = assertNotNull(r.files.last)
        val instance = assertNotNull(r.api.snapshot.instance)
        val check = assertNotNull(r.m.forgetCheck(instance), "the engine hands the check")
        assertTrue(check.needsConfirmation)
        val parts = forgetParts(check, contentOpen = true).map { if (it is ForgetPart.Said) it.line.key else it }
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_SAVES_FORGET, ForgetPart.Backup, CopyKey.RESTORED_UNSENT_ONE), parts)
        val sent = r.server.seen.count { it == WireRoute.PUSH }

        r.m.forgetServer(instance)
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "the plain call forgets nothing")
        assertTrue(r.home.vaultFileOnDisk(), "the copy is still there")
        assertNotNull(markAt(r.home, named), "and its mark")
        assertTrue(r.m.keepSignIn.value)

        r.m.forgetServerConfirmed(check)
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.ENTRY, r.api.snapshot.phase)
        assertFalse(r.home.vaultFileOnDisk(), "the copy is gone")
        assertNull(markAt(r.home, named), "and its mark")
        assertFalse(r.m.keepSignIn.value, "a person's own end switches it off")
        assertEquals(sent, r.server.seen.count { it == WireRoute.PUSH }, "the restored server was sent none of the waiting changes")
        r.api.close()
    }

    /** The question's parts as keys, the way to the backup as its own marker. */
    private fun partsOf(ask: io.silencelen.andvari.core.app.KeepOffCheck, contentOpen: Boolean): List<Any> =
        keepOffParts(ask, contentOpen).map { if (it is KeepOffPart.Said) it.line.key else it }

    /** Locked: the locked line, then the line that it cannot be counted, and no way to the backup, whatever the content. */
    @Test
    fun theLockedKeepOffQuestionDrawsItsLineThenTheCannotCountLineAndNoBackup() = runBlocking<Unit> {
        val r = newRun("k1-locked")
        r.stoppedWithAChangeWaiting()
        r.lock()
        r.m.setKeepSignIn(false)
        r.m.onSnapshot(r.api.snapshot)
        val ask = assertNotNull(r.m.keepOffAsked.value, "the engine hands the question while locked")
        assertSame(r.api.keepOffCheck(), ask, "the question is the engine's own")
        val expected = listOf<Any>(CopyKey.RESTORED_KEEP_OFF_LOCKED, CopyKey.RESTORED_UNSENT_UNKNOWN)
        assertEquals(expected, partsOf(ask, contentOpen = false))
        assertEquals(expected, partsOf(ask, contentOpen = true))
        r.api.close()
    }

    /** Open with a change waiting: the open line, the way to the backup, then the count, which is last. */
    @Test
    fun theOpenKeepOffQuestionDrawsItsLineThenTheBackupThenTheCount() = runBlocking<Unit> {
        val r = newRun("k2-open")
        r.stoppedWithAChangeWaiting()
        r.m.setKeepSignIn(false)
        val ask = assertNotNull(r.m.keepOffAsked.value, "the engine hands the question while open")
        assertSame(r.api.keepOffCheck(), ask, "the question is the engine's own")
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_OPEN, KeepOffPart.Backup, CopyKey.RESTORED_UNSENT_ONE), partsOf(ask, contentOpen = true))
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_OPEN, CopyKey.RESTORED_UNSENT_ONE), partsOf(ask, contentOpen = false), "no vault content: nothing to export")
        r.api.close()
    }

    /** Open with nothing waiting: the open line and the way to the backup, no count line. */
    @Test
    fun theOpenKeepOffQuestionWithNothingWaitingDrawsNoCount() = runBlocking<Unit> {
        val r = newRun("k3-none")
        r.copyAtRest(stopped = true)
        r.m.setKeepSignIn(false)
        val ask = assertNotNull(r.m.keepOffAsked.value, "the engine hands the question while open")
        assertNull(ask.countLine)
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_OPEN, KeepOffPart.Backup), partsOf(ask, contentOpen = true))
        r.api.close()
    }

    /**
     * "Turn it off" from a check the engine no longer hands (a lock came in between): nothing is deleted, nothing is sent,
     * and the question then shown is the engine's new check, the locked one.
     */
    @Test
    fun turnItOffFromACheckBeforeALockDeletesNothingAndShowsTheNewCheck() = runBlocking<Unit> {
        val r = newRun("k4-lock")
        r.stoppedWithAChangeWaiting()
        val named = assertNotNull(r.files.last)
        r.m.setKeepSignIn(false)
        val old = assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        r.api.lock()
        r.m.keepOffConfirmed()
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the mark stays")
        assertTrue(r.m.keepSignIn.value, "the switch stays on")
        val now = assertNotNull(r.m.keepOffAsked.value, "asked again")
        assertNotSame(old, now)
        assertSame(r.api.keepOffCheck(), now, "the engine's new check")
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_LOCKED, CopyKey.RESTORED_UNSENT_UNKNOWN), partsOf(now, contentOpen = false))
        assertEquals(emptyList(), r.server.seen, "nothing is sent")
        r.api.close()
    }

    /**
     * The same the other way round: asked while locked, then the vault opens before the answer. The locked check is stale,
     * nothing is deleted or sent, and the question then shown is the engine's open check with the backup and the count.
     */
    @Test
    fun turnItOffFromALockedCheckBeforeTheUnlockDeletesNothingAndShowsTheOpenCheck() = runBlocking<Unit> {
        val r = newRun("k5-unlock")
        r.stoppedWithAChangeWaiting()
        r.lock()
        val named = assertNotNull(r.files.last)
        r.m.setKeepSignIn(false)
        val old = assertNotNull(r.m.keepOffAsked.value)
        assertTrue(old.locked)
        assertEquals(VaultUnlockResult.DONE, r.api.unlock(assertNotNull(r.api.snapshot.locked), strong))
        r.server.seen.clear()
        r.m.keepOffConfirmed()
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the mark stays")
        assertTrue(r.m.keepSignIn.value, "the switch stays on")
        val now = assertNotNull(r.m.keepOffAsked.value, "asked again")
        assertNotSame(old, now)
        assertSame(r.api.keepOffCheck(), now, "the engine's new check")
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_OPEN, KeepOffPart.Backup, CopyKey.RESTORED_UNSENT_ONE), partsOf(now, contentOpen = true))
        assertEquals(emptyList(), r.server.seen, "nothing is sent")
        r.api.close()
    }

    /**
     * "Turn it off" on an open copy with a change waiting: the copy goes and the switch goes off, and the restored server
     * is sent nothing (its record: the routes it was asked, [ItemServer.seen], and the items it holds, [ItemServer.items]),
     * not at the answer and not at the sync after it.
     */
    @Test
    fun turnItOffOverAWaitingChangeSendsTheRestoredServerNothing() = runBlocking<Unit> {
        val r = newRun("k6-send")
        r.stoppedWithAChangeWaiting()
        val held = r.server.items.map { it.itemId to it.rev }
        r.m.setKeepSignIn(false)
        assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        r.m.keepOffConfirmed()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value)
        assertFalse(r.m.keepSignIn.value, "the switch is off")
        assertFalse(r.home.vaultFileOnDisk(), "the copy is gone")
        assertFalse(WireRoute.PUSH in r.server.seen, "no push: ${r.server.seen}")
        assertEquals(held, r.server.items.map { it.itemId to it.rev }, "the server holds what it held")
        r.m.syncNow()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(WireRoute.PUSH in r.server.seen, "no push after a sync: ${r.server.seen}")
        assertEquals(held, r.server.items.map { it.itemId to it.rev }, "still what it held")
        r.api.close()
    }

    /**
     * "Keep me signed in" off, and the copy at rest owes its removal under a server's rule that forbids copies, but the
     * stop's mark in it cannot be read: the shared code opens it for the run through the computer's files, and the
     * switch's deletion leaves a copy whose mark cannot be read (it may be a stopped one). The sign-in goes on, the
     * file is still there, and no notice says that a copy was removed.
     */
    @Test
    fun aSignInUnderOffLeavesAnOwedCopyWhoseMarkCannotBeRead() = runBlocking<Unit> {
        val (r, named) = stoppedWhileItsRemovalIsOwed("off-unreadable-owed")
        r.lock()
        r.api.close()
        val copy = File(r.home.cacheDir, named.first)
        java.io.RandomAccessFile(copy, "rw").use { it.seek(0); it.write(ByteArray(16)) }
        prefsFile(r.home.root).writeText("{\"keepSignIn\":false}")
        val s = start(r.home.root, r.server, r.server.instance)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase)
        assertTrue(copy.exists(), "the copy is there at the start")
        s.api.entry.openSignIn(s.api.at())
        s.api.entry.openPasswordSignIn(s.api.at())
        assertEquals(ServerResult.DONE, s.api.entry.chooseOwnServer(s.api.at(), r.server.instance.origin))
        (s.api.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, s.api.entry.confirmTrustGate(it)) }
        assertEquals(io.silencelen.andvari.core.app.SignInAnswer.DONE, s.api.entry.submitSignIn(s.api.at(), EMAIL, strong))
        s.m.onSnapshot(s.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase)
        assertEquals(named.first, s.files.last?.first, "the shared code opened the copy through the computer's files")
        assertTrue(copy.exists(), "the copy whose mark cannot be read stays")
        assertNull(s.api.snapshot.policyWipe, "no notice says that a copy was removed")
        s.api.close()
    }

}
