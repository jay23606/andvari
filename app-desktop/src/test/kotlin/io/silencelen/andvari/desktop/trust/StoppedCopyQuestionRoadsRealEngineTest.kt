package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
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
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Over the real engine and this computer's real stores: the forgetting's backup on an open stopped copy, every road through
 * the questions before the copy is forgotten or "Keep me signed in" goes off (the restored server is sent nothing on any of
 * them), and the recovery alert over a stopped copy with a request standing.
 */
class StoppedCopyQuestionRoadsRealEngineTest {
    private companion object {
        const val RESTORED_STOP = "restore.stopped"
        const val EMAIL = "alice@example.com"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var rev = 1L
        var lastJumpRev: Long? = null

        /** The sync's count of recovery requests. */
        var requests = 0
        val items = ArrayList<SyncItem>()
        val seen = ArrayList<WireRoute>()
        val answers = HashMap<WireRoute, WireResult<String>>()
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
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, requests, lastJumpRev = lastJumpRev)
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

    private class Run(val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer, val instance: FakeInstance)

    private fun newRun(name: String): Run {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-stopped-roads-$name").toFile()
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
        return Run(home, api, m, files, server, instance)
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

    private fun partsOf(ask: io.silencelen.andvari.core.app.KeepOffCheck, contentOpen: Boolean): List<Any> =
        keepOffParts(ask, contentOpen).map { if (it is KeepOffPart.Said) it.line.key else it }

    private fun Run.held(): List<Any> = server.items.map { it.itemId to it.rev }

    /** The restored server was sent nothing of the waiting change: no push now, none after a sync, and holds what it held. */
    private fun Run.nothingPushed(held: List<Any>, road: String) {
        m.onSnapshot(api.snapshot)
        assertFalse(WireRoute.PUSH in server.seen, "$road: no push: ${server.seen}")
        assertEquals(held, held(), "$road: the server holds what it held")
        m.syncNow()
        m.onSnapshot(api.snapshot)
        assertFalse(WireRoute.PUSH in server.seen, "$road: no push after a sync: ${server.seen}")
        assertEquals(held, held(), "$road: still what it held")
    }

    private fun Run.drawn(content: @androidx.compose.runtime.Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    // ---- the forgetting's backup on an OPEN stopped copy ----

    @Test
    fun forgettingOnAnOpenStoppedCopyOffersTheBackupWhichDeletesNothingAndTheForgettingStillWorks() = runBlocking<Unit> {
        val r = newRun("f-open")
        r.copyAtRest(stopped = false)
        val named = assertNotNull(r.files.last)
        r.server.answers[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["${r.server.personalVault()}"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        r.server.answers[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        r.server.during[WireRoute.ACCOUNT_DELETE] = {
            r.server.rev += 1_000_000_000L
            r.server.lastJumpRev = r.server.rev
            assertNotNull(r.api.content).syncQuietly()
        }
        r.m.run({ settings.openDeletion() })
        r.m.onSnapshot(r.api.snapshot)
        var answer: DeletionResult? = null
        r.m.deleteAccount(assertNotNull(r.api.snapshot.account?.deletion), EMAIL, strong, null) { answer = it }
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answer)
        assertEquals(3, assertNotNull(r.api.snapshot.account).restoredStop.size, "stopped")
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "open")
        val offer = assertNotNull(r.m.forgetUnknownCheck(), "the forgetting is offered while open")
        assertTrue(offer.restoredStop, "the engine's check carries the stop while open")
        assertEquals(
            listOf(UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT).shown(), UiText.of(offer.confirmLine).shown(), UiText.of(offer.unsentLine).shown()),
            forgetUnknownConfirmLines(offer).map { it.shown() },
        )
        assertTrue(forgetUnknownBackupOffered(r.m, offer))
        r.m.askToForgetAfterUnknownDeletion(offer)
        r.server.seen.clear()
        val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
        val d = RestoreTestKit.Drawn { ForgetUnknownDeletionOffer(r.m, r.api.snapshot) }
        try {
            assertTrue(d.press(backup), d.lines().toString())
        } finally {
            d.close()
        }
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.home.vaultFileOnDisk(), "nothing deleted")
        assertNotNull(markAt(r.home, named), "the mark stays")
        assertNotNull(r.api.snapshot.account, "nothing forgotten")
        assertNotNull(r.m.content.value?.state?.exporting, "backup panel open")
        assertNull(r.m.forgetUnknownAsked.value)
        assertFalse(WireRoute.ACCOUNT_DELETE in r.server.seen || WireRoute.PUSH in r.server.seen, "nothing sent: ${r.server.seen}")
        val again = assertNotNull(r.m.forgetUnknownCheck(), "still offered")
        r.m.askToForgetAfterUnknownDeletion(again)
        assertSame(again, r.m.forgetUnknownAsked.value, "the second step again")
        assertNotNull(r.m.forgetAfterUnknownDeletion(again))
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.ENTRY, r.api.snapshot.phase)
        assertFalse(r.home.vaultFileOnDisk(), "the stopped copy goes at the forgetting")
        assertNull(markAt(r.home, named))
        r.api.close()
    }

    // ---- every road through the question before "Keep me signed in" goes off sends the restored server nothing ----

    @Test
    fun theCancelRoadSendsNothingAndKeepsTheCopy() = runBlocking<Unit> {
        val r = newRun("k-cancel")
        r.stoppedWithAChangeWaiting()
        val held = r.held()
        r.m.setKeepSignIn(false)
        val ask = assertNotNull(r.m.keepOffAsked.value)
        assertEquals(listOf<Any>(CopyKey.RESTORED_KEEP_OFF_OPEN, KeepOffPart.Backup, CopyKey.RESTORED_UNSENT_ONE), partsOf(ask, true))
        r.server.seen.clear()
        r.m.keepOffStay()
        assertNull(r.m.keepOffAsked.value)
        assertTrue(r.m.keepSignIn.value)
        assertTrue(r.home.vaultFileOnDisk())
        r.nothingPushed(held, "cancel")
        r.lock()
        r.unlock()
        r.nothingPushed(held, "cancel, then a lock and an unlock")
        r.api.close()
    }

    @Test
    fun theBackupRoadSendsNothingKeepsTheCopyAndTurningItOffAfterwardsSendsNothing() = runBlocking<Unit> {
        val r = newRun("k-backup")
        r.stoppedWithAChangeWaiting()
        val held = r.held()
        r.m.setKeepSignIn(false)
        assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        r.m.keepOffBackup()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value)
        assertNotNull(r.m.content.value?.state?.exporting, "backup panel open")
        assertTrue(r.m.keepSignIn.value)
        assertTrue(r.home.vaultFileOnDisk())
        r.nothingPushed(held, "backup")
        r.m.setKeepSignIn(false)
        val again = assertNotNull(r.m.keepOffAsked.value, "asked again after the backup")
        assertEquals(1, again.unsentChanges)
        r.m.keepOffConfirmed()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.m.keepSignIn.value)
        assertFalse(r.home.vaultFileOnDisk())
        r.nothingPushed(held, "backup, then turn it off")
        r.api.close()
    }

    @Test
    fun aStaleAnswerThenTurningItOffOnTheNewQuestionSendsNothing() = runBlocking<Unit> {
        val r = newRun("k-stale")
        r.stoppedWithAChangeWaiting()
        val held = r.held()
        r.m.setKeepSignIn(false)
        val old = assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        r.api.lock()
        r.m.keepOffConfirmed()
        assertTrue(r.home.vaultFileOnDisk(), "stale: nothing deleted")
        val now = assertNotNull(r.m.keepOffAsked.value)
        assertNotSame(old, now)
        r.nothingPushed(held, "stale")
        assertSame(r.api.keepOffCheck(), r.m.keepOffAsked.value)
        r.m.keepOffConfirmed()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.home.vaultFileOnDisk(), "the locked answer deletes the copy")
        assertFalse(r.m.keepSignIn.value)
        r.nothingPushed(held, "stale, then turn it off locked")
        r.api.close()
    }

    /**
     * Nothing can be saved once the copy is stopped: a save tried after the question was raised is refused, and the
     * engine's check stays the same object.
     */
    @Test
    fun aSaveTriedAfterTheQuestionWasRaisedIsRefusedAndTheCheckStaysTheSame() = runBlocking<Unit> {
        val r = newRun("k-more")
        r.stoppedWithAChangeWaiting()
        val held = r.held()
        r.m.setKeepSignIn(false)
        val old = assertNotNull(r.m.keepOffAsked.value)
        r.server.seen.clear()
        val saved = assertNotNull(r.api.content).saveLogin(null, login("More"), null)
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(saved == ActionResult.Ok, "a stopped copy takes no save: $saved")
        assertSame(old, r.api.keepOffCheck(), "a refused save leaves the check as it was")
        assertTrue(r.home.vaultFileOnDisk())
        r.nothingPushed(held, "one more change")
        r.api.close()
    }

    // ---- "Forget this server" over a stopped copy with a change waiting ----

    @Test
    fun everyRoadThroughTheForgetQuestionSendsNothingAndOnlyTheConfirmationDeletes() = runBlocking<Unit> {
        val r = newRun("forget-roads")
        r.stoppedWithAChangeWaiting()
        val named = assertNotNull(r.files.last)
        val from = r.server.seen.size
        fun pushes() = r.server.seen.subList(from, r.server.seen.size).count { it == WireRoute.PUSH }
        fun kept(road: String) {
            assertTrue(r.home.vaultFileOnDisk(), "$road: the copy is still there")
            assertNotNull(markAt(r.home, named), "$road: and its mark")
            assertEquals(0, pushes(), "$road: nothing pushed")
        }
        val instance = assertNotNull(r.api.snapshot.instance)
        // Cancel: the question drawn and put away.
        val q = r.drawn { ForgetServerQuestion(r.m, instance) {} }
        assertTrue(UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET).shown() in q, q.toString())
        r.m.onSnapshot(r.api.snapshot)
        kept("cancel")
        // The backup.
        r.m.openBackup()
        r.m.onSnapshot(r.api.snapshot)
        kept("backup")
        // The plain call.
        r.m.forgetServer(instance)
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase)
        kept("plain")
        // A stale answer: the check read, a lock, the confirmation.
        val old = assertNotNull(r.m.forgetCheck(assertNotNull(r.api.snapshot.instance)))
        r.lock()
        var answered: PlainResult? = null
        r.m.forgetServerConfirmed(old) { answered = it }
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(PlainResult.STALE, answered, "stale")
        assertNull(r.m.said.value, "nothing said after STALE")
        kept("stale")
        r.unlock()
        kept("unlock after stale")
        assertTrue(r.m.keepSignIn.value)
        // The confirmation of the check read now.
        val now = assertNotNull(r.m.forgetCheck(assertNotNull(r.api.snapshot.instance)))
        assertTrue(now.needsConfirmation)
        r.m.forgetServerConfirmed(now)
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.ENTRY, r.api.snapshot.phase)
        assertFalse(r.home.vaultFileOnDisk(), "the copy is gone")
        assertNull(markAt(r.home, named), "and its mark")
        assertEquals(0, pushes(), "the restored server was sent none of the waiting changes")
        r.api.close()
    }

    // ---- the recovery alert over a stopped copy with a request standing ----

    private fun requestListed(now: Long) =
        """[{"requestId":"AAAAAAAAAAAAAAAAAAAAAA","state":"holding","createdAt":${now - 2_000},"verifiedAt":${now - 1_000},"holdEndsAt":${now - 1_000 + 7L * 86_400_000L},"platform":"ios"}]"""

    /** A copy at rest with a recovery request standing; [readable]: its list can be read. */
    private suspend fun alertRun(name: String, stopped: Boolean, readable: Boolean): Pair<Run, AccountPrompt.RecoveryRequest?> {
        val r = newRun(name)
        r.server.requests = 1
        r.server.answers[WireRoute.ACCOUNT_RECOVERY_REQUESTS] =
            if (readable) WireResult.Ok(requestListed(r.instance.now), 200) else WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        r.copyAtRest(stopped = false)
        if (stopped) {
            // The copy meets the jump while it is open: the stop is found in the sync that also counts the request.
            r.server.rev += 1_000_000_000L
            r.server.lastJumpRev = r.server.rev
        }
        assertNotNull(r.api.content).syncQuietly()
        r.m.onSnapshot(r.api.snapshot)
        if (stopped) assertEquals(3, assertNotNull(r.api.snapshot.account).restoredStop.size, "stopped")
        val prompts = assertNotNull(r.api.snapshot.account).prompts
        return r to prompts.filterIsInstance<AccountPrompt.RecoveryRequest>().firstOrNull()
    }

    private fun Run.alertLines(p: AccountPrompt.RecoveryRequest): List<String> = drawn { RecoveryRequestAlert(m, api.snapshot, p) {} }

    @Test
    fun onAStoppedCopyTheReadableAlertSendsOnlyTheCancelAndTheListRead() = runBlocking<Unit> {
        val (r, p0) = alertRun("alert-readable", stopped = true, readable = true)
        val p = assertNotNull(p0, "the alert is raised over the real engine")
        assertTrue(p.stopped)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, p.stoppedLine)
        assertNull(p.unreadableLine)
        assertFalse(p.offersRecoverySettings)
        val lines = r.alertLines(p)
        assertTrue(UiText.of(CopyKey.CANCEL).shown() in lines, "the Cancel stays")
        assertTrue(UiText.of(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP).shown() in lines)
        assertFalse(UiText.ph(Placeholder.RECOVERY_SETTINGS).shown() in lines)
        // The Cancel: the cancelling and the list read again, nothing else.
        val from = r.server.seen.size
        r.m.run({ recovery.cancelRecoveryRequest(p.requests.first()) }) {}
        r.m.onSnapshot(r.api.snapshot)
        val sent = r.server.seen.subList(from, r.server.seen.size).toList()
        assertEquals(emptyList(), sent.filter { it != WireRoute.RECOVERY_REQUEST_VETO && it != WireRoute.ACCOUNT_RECOVERY_REQUESTS }, "only the cancel and the list")
        r.api.close()
        // "This was me", on a fresh run: nothing sent.
        val (r2, q0) = alertRun("alert-wasme", stopped = true, readable = true)
        val q = assertNotNull(q0)
        val from2 = r2.server.seen.size
        r2.m.act { recovery.recoveryRequestWasMe(q) }
        r2.m.onSnapshot(r2.api.snapshot)
        assertEquals(emptyList(), r2.server.seen.subList(from2, r2.server.seen.size).toList(), "This was me sends nothing")
        r2.api.close()
    }

    @Test
    fun onAStoppedCopyTheUnreadableAlertOffersNothingAndSendsNothing() = runBlocking<Unit> {
        val (r, p0) = alertRun("alert-unreadable", stopped = true, readable = false)
        val p = assertNotNull(p0, "the unreadable alert is raised over the real engine")
        assertTrue(p.unreadable)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, p.unreadableLine)
        assertFalse(p.offersRecoverySettings)
        val lines = r.alertLines(p)
        assertTrue(UiText.of(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED).shown() in lines)
        assertFalse(UiText.ph(Placeholder.RECOVERY_SETTINGS).shown() in lines)
        assertFalse(UiText.of(CopyKey.CANCEL).shown() in lines)
        val from = r.server.seen.size
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(emptyList(), r.server.seen.subList(from, r.server.seen.size).toList(), "nothing sent while it stands")
        r.api.close()
        // Twin, not stopped: the way to Settings' recovery screen is drawn.
        val (t, tp0) = alertRun("alert-unreadable-twin", stopped = false, readable = false)
        val tp = assertNotNull(tp0)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, tp.unreadableLine)
        assertTrue(UiText.ph(Placeholder.RECOVERY_SETTINGS).shown() in t.alertLines(tp))
        t.api.close()
    }
}
