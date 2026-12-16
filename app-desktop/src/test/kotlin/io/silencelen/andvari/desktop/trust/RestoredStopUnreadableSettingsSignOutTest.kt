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
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.Backup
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
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A settings file this computer cannot read, over a copy at rest stopped at a jump of the server's change counter; the
 * person signs in with the password from the first screen, then signs out. Over the real engine and the computer's real
 * stores. The vault that sign-in opens is the stopped copy itself, as under "Keep me signed in": its lines, what it
 * sends, the sign-out's question and backup, and the answered sign-out are that copy's. Beside it, the switch off, a copy
 * that is not stopped, a mark that cannot be read, and another account's stopped copy.
 */
class RestoredStopUnreadableSettingsSignOutTest {
    private companion object {
        const val RESTORED_STOP = "restore.stopped"
        const val EMAIL = "alice@example.com"
        const val OTHER = "bob@example.com"
        const val PASSPHRASE = "correct horse battery staple"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** [instance] with an item plane that keeps what is pushed and answers every pull at [rev]. */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val seen = ArrayList<WireRoute>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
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

    /** The real cache files, recording the copy last opened as (file name, user id). */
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

    /** The stop written into the copy at rest while it is closed, as the item engine writes it. */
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

    /** The mark of the copy [named], read from its file; null where the file or the mark is not there. */
    private fun markAt(home: DesktopHome, named: Pair<String, String>): String? {
        if (!File(home.cacheDir, named.first).exists()) return null
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(named.first, named.second)
        try {
            return cache.clientState(RESTORED_STOP)
        } finally {
            cache.close()
        }
    }

    /** "Keep me signed in" on (in a file: no key store here), "Bank" saved and synced, then the copy stopped by its mark. */
    private suspend fun Run.stoppedCopyAtRest() = copyAtRest(stopped = true)

    /** As [stoppedCopyAtRest]; where not [stopped], the copy at rest holds "Bank" and no mark. */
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
        writeMark()
        unlock()
        assertEquals(3, assertNotNull(api.snapshot.account).restoredStop.size, "the stopped copy is open")
    }

    /** A new computer's home in a new folder, its account's copy at rest as [copyAtRest] leaves it; the copy's (file name, user id). */
    private suspend fun bed(prefix: String, stopped: Boolean): Pair<Run, Pair<String, String>> {
        val instance = FakeInstance(crypto)
        val r = start(java.nio.file.Files.createTempDirectory(prefix).toFile(), ItemServer(instance), instance)
        r.copyAtRest(stopped)
        return r to assertNotNull(r.files.last)
    }

    /** The copy closed, the restored server without "Bank", [settings] done to this computer's files, and the app started again. */
    private fun Run.restart(settings: Run.() -> Unit): Run {
        lock()
        server.items.clear()
        api.close()
        settings()
        return start(dir, server, instance)
    }

    private fun Run.damageSettings() = File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")

    /** The password sign-in from the first screen. */
    private suspend fun Run.signIn(email: String = EMAIL) {
        api.entry.openSignIn(api.at())
        api.entry.openPasswordSignIn(api.at())
        assertEquals(ServerResult.DONE, api.entry.chooseOwnServer(api.at(), instance.origin))
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { api.entry.confirmTrustGate(it) }
        assertEquals(SignInAnswer.DONE, api.entry.submitSignIn(api.at(), email, strong))
        m.onSnapshot(api.snapshot)
    }

    /** What a course meets from the moment its vault is open to the end of its answered sign-out. */
    private data class Course(
        val names: List<String>, val restoredStop: Int, val stopLines: Int, val saved: ActionResult, val onServer: Int,
        val asked: CopyKey?, val offered: Boolean, val backup: List<String>, val second: Boolean,
        val phase: AppPhase, val fileLeft: Boolean, val markLeft: Boolean, val stoppedAtRest: Boolean, val routes: List<WireRoute>,
    )

    /** The open vault read, a save tried, the sign-out's question, the backup it offers made and read, the sign-out answered. */
    private suspend fun Run.course(named: Pair<String, String>): Course {
        val from = server.seen.size
        val c = assertNotNull(m.content.value, "a vault is open")
        val account = assertNotNull(api.snapshot.account)
        val names = c.state.items.map { it.name }.sorted()
        val lines = restoredStopLines(api.snapshot, account).size
        val saved = c.saveLogin(null, LoginInput("Card", "me", "pw-Card", listOf("https://Card.test"), "", "", false), null)
        c.syncQuietly()
        val onServer = server.items.size
        val ask = SignOutAsk(m, SignOutAct.SignOut) {}
        val asked = ask.check?.restoredLine?.key
        val offered = backupOffered(m, ask)
        m.openBackup()
        m.onSnapshot(api.snapshot)
        // The export asks first: the yes typed into the app's ask covers this export's file.
        m.answerAsk(strong.toCharArray())
        assertNull(api.snapshot.ask, "the yes took the export's ask away")
        val open = assertNotNull(m.content.value)
        assertNotNull(open.state.exporting, "the backup's panel is open")
        val file = assertNotNull(open.backupFile(PASSPHRASE, PASSPHRASE), "the backup file is made")
        open.closeExport()
        val backup = Backup.open(crypto, PASSPHRASE, file.bytes).payload.items.map { it.doc.name }.sorted()
        val out = SignOutAsk(m, SignOutAct.SignOut) {}
        out.proceed()
        val second = out.second
        if (second) out.confirmLoss()
        m.onSnapshot(api.snapshot)
        return Course(
            names, account.restoredStop.size, lines, saved, onServer, asked, offered, backup, second, api.snapshot.phase,
            File(home.cacheDir, named.first).exists(), markAt(home, named) != null, home.stoppedCopyAtRest(), server.seen.drop(from),
        )
    }

    private fun mode(f: File): String = PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(f.toPath()))

    @Test fun theQuestionOverUnreadableSettingsSaysTheBeforeLineWhileACopyIsKeptAndTheAfterLineFromASignInOn() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val (r, _) = bed("andvari-line-$stopped", stopped)
            val s = r.restart { damageSettings() }
            assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
            assertEquals(Placeholder.KEEP_UNKNOWN_BEFORE_SIGN_IN, s.m.keepUnknownLine.value, "stopped=$stopped: a copy is kept, nobody has signed in")
            s.signIn()
            assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value, "stopped=$stopped: signed in")
            s.lock()
            assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value, "stopped=$stopped: locked")
            s.api.close()
        }
    }

    @Test fun aSignOutToTheFirstScreenAfterASignInLeavesTheAfterLine() = runBlocking<Unit> {
        val (r, _) = bed("andvari-line-signout", stopped = true)
        val s = r.restart { damageSettings() }
        assertEquals(Placeholder.KEEP_UNKNOWN_BEFORE_SIGN_IN, s.m.keepUnknownLine.value, "a copy is kept, nobody has signed in")
        s.signUp(OTHER)
        assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value, "signed in")
        val out = SignOutAsk(s.m, SignOutAct.SignOut) {}
        out.proceed()
        if (out.second) out.confirmLoss()
        s.m.onSnapshot(s.api.snapshot)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "signed out to the first screen")
        assertTrue(s.home.copyAtRest(), "a copy is still kept")
        assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value, "after a sign-in the line stays the after line")
        s.api.close()
    }

    @Test fun theQuestionSaysWhatRemovingRemovesOnlyWhileNoStoppedCopyIsKeptHere() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val (r, _) = bed("andvari-removes-$stopped", stopped)
            val s = r.restart { damageSettings() }
            assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
            assertEquals(!stopped, s.m.keepUnknownRemoves.value, "stopped=$stopped: before a sign-in")
            s.signIn()
            assertEquals(!stopped, s.m.keepUnknownRemoves.value, "stopped=$stopped: after a sign-in")
            s.api.close()
        }
    }

    @Test fun noCopyAtRestAndNoSignInUnderUnreadableSettingsStillSaysWhatRemovingRemoves() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val first = start(java.nio.file.Files.createTempDirectory("andvari-removes-none").toFile(), ItemServer(instance), instance)
        first.api.close()
        first.damageSettings()
        val s = start(first.dir, first.server, first.instance)
        assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
        assertFalse(s.home.copyAtRest(), "no copy is kept")
        assertTrue(s.m.keepUnknownRemoves.value)
        s.api.close()
    }

    @Test fun aCopyWhoseMarkCannotBeReadMeansTheLineIsNotSaid() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val (r, named) = bed("andvari-removes-mark-$stopped", stopped)
            val s = r.restart {
                damageSettings()
                File(home.cacheDir, named.first).writeText("not a database")
            }
            assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
            assertFalse(s.m.keepUnknownRemoves.value, "stopped=$stopped: a mark that cannot be read counts as stopped")
            s.api.close()
        }
    }

    @Test fun theLineIsTrueWhereItIsSaidRemovingTurnsTheSwitchOffAndTakesTheCopy() = runBlocking<Unit> {
        val (r, named) = bed("andvari-removes-answer", stopped = false)
        val s = r.restart { damageSettings() }
        assertTrue(s.m.keepUnknownRemoves.value, "the line is said")
        assertTrue(File(s.home.cacheDir, named.first).exists(), "a copy that is not stopped is kept")
        s.m.answerKeepUnknown(false)
        assertFalse(s.m.keepUnknown.value, "the question is answered")
        assertFalse(s.m.keepSignIn.value, "the switch is off")
        assertFalse(File(s.home.cacheDir, named.first).exists(), "the copy is gone")
        assertFalse(s.m.keepUnknownRemoves.value, "and the line with the question")
        s.api.close()
    }

    @Test fun overAStoppedCopyTheSecondAnswerStillChangesNothingAndTheLineIsNotSaid() = runBlocking<Unit> {
        val (r, named) = bed("andvari-removes-stopped", stopped = true)
        val s = r.restart { damageSettings() }
        assertFalse(s.m.keepUnknownRemoves.value, "the line is not said")
        s.m.answerKeepUnknown(false)
        assertTrue(s.m.keepUnknown.value, "the question stands")
        assertTrue(File(s.home.cacheDir, named.first).exists(), "the stopped copy stays")
        assertFalse(s.m.keepUnknownRemoves.value)
        s.api.close()
    }

    @Test fun noCopyAtRestUnderUnreadableSettingsSaysTheAfterLineFromTheStart() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val first = start(java.nio.file.Files.createTempDirectory("andvari-line-none").toFile(), ItemServer(instance), instance)
        first.api.close()
        first.damageSettings()
        val s = start(first.dir, first.server, first.instance)
        assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
        assertFalse(s.home.copyAtRest(), "no copy is kept")
        assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value)
        s.api.close()
    }

    @Test fun aSignUpUnderUnreadableSettingsCountsAsASignIn() = runBlocking<Unit> {
        val (r, _) = bed("andvari-line-signup", stopped = false)
        val s = r.restart { damageSettings() }
        assertEquals(Placeholder.KEEP_UNKNOWN_BEFORE_SIGN_IN, s.m.keepUnknownLine.value, "a copy is kept, nobody has signed in")
        s.signUp("bob@example.com")
        assertEquals(Placeholder.KEEP_UNKNOWN, s.m.keepUnknownLine.value)
        s.api.close()
    }

    @Test fun aSignInUnderUnreadableSettingsOpensTheStoppedCopyAsKeepMeSignedInDoes() = runBlocking<Unit> {
        // The same copy opened under "Keep me signed in": the course every stopped copy takes.
        val (k0, keptName) = bed("andvari-stopped-kept", stopped = true)
        val k = k0.restart {}
        assertFalse(k.m.keepUnknown.value)
        k.unlock()
        val kept = k.course(keptName)
        k.api.close()

        val (r, named) = bed("andvari-stopped-unreadable", stopped = true)
        val s = r.restart { damageSettings() }
        assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
        // Left readable by others since: the opening makes the folder and the database owner-only again.
        java.nio.file.Files.setPosixFilePermissions(s.home.cacheDir.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
        java.nio.file.Files.setPosixFilePermissions(File(s.home.cacheDir, named.first).toPath(), PosixFilePermissions.fromString("rw-r--r--"))
        s.signIn()
        assertEquals("rwx------", mode(s.home.cacheDir), "the folder is owner-only")
        assertEquals("rw-------", mode(File(s.home.cacheDir, named.first)), "the database is owner-only")
        val course = s.course(named)
        println("Keep me signed in: $kept")
        println("settings unreadable: $course")
        assertEquals(listOf("Bank"), course.names, "the stopped copy is the vault that opens")
        assertEquals(3, course.restoredStop, "the account carries the stop")
        assertEquals(3, course.stopLines, "the screen says the stop")
        assertTrue(course.saved != ActionResult.Ok, "a save is refused: ${course.saved}")
        assertEquals(0, course.onServer, "nothing of it reaches the restored server")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, course.asked, "the sign-out asks about a backup file")
        assertTrue(course.offered, "and offers it")
        assertEquals(listOf("Bank"), course.backup, "the backup holds what the copy holds")
        assertEquals(kept, course, "the same course as the copy opened under Keep me signed in")
        s.api.close()
    }

    @Test fun theCacheFilesHandTheFileUnderTheSwitchOrWhereItsMarkSaysStopped() {
        val root = java.nio.file.Files.createTempDirectory("andvari-optin-open").toFile()
        val dir = File(root, "vault-cache").apply { mkdirs() }
        fun copy(name: String, stopped: Boolean): File {
            val cache = SqliteVaultCacheFiles(dir.absolutePath) { true }.open(name, "u")
            try {
                cache.setClientState("probe", "at rest")
                if (stopped) cache.setClientState(RESTORED_STOP, "1 1000000001")
            } finally {
                cache.close()
            }
            return File(dir, name)
        }
        fun open(keep: Keep, name: String): String? {
            val cache = OptInCacheFiles(dir, root) { keep }.open(name, "u")
            try {
                return cache.clientState("probe")
            } finally {
                cache.close()
            }
        }
        for (keep in listOf(Keep.UNKNOWN, Keep.OFF)) {
            val stopped = copy("stopped-$keep.db", stopped = true)
            java.nio.file.Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
            java.nio.file.Files.setPosixFilePermissions(stopped.toPath(), PosixFilePermissions.fromString("rw-r--r--"))
            assertEquals("at rest", open(keep, stopped.name), "$keep: a stopped copy is its file")
            assertEquals("rwx------", mode(dir), "$keep: the folder made owner-only")
            assertEquals("rw-------", mode(stopped), "$keep: the database made owner-only")
            assertTrue(stopped.exists(), "$keep: and stays")

            val plain = copy("plain-$keep.db", stopped = false)
            assertNull(open(keep, plain.name), "$keep: a copy that is not stopped is not opened")
            assertEquals(keep == Keep.UNKNOWN, plain.exists(), "$keep: deleted with the switch off only")

            val unread = File(dir, "unread-$keep.db").apply { writeText("not a database") }
            assertNull(open(keep, unread.name), "$keep: a mark that cannot be read opens nothing")
            assertEquals("not a database", unread.readText(), "$keep: and deletes nothing")
        }
    }

    @Test fun unreadableSettingsOverACopyThatIsNotStoppedOpenNothingOfItFromDisk() = runBlocking<Unit> {
        val (r, named) = bed("andvari-unstopped-unreadable", stopped = false)
        val s = r.restart { damageSettings() }
        assertTrue(s.m.keepUnknown.value)
        val db = File(s.home.cacheDir, named.first)
        val bytes = db.readBytes()
        s.signIn()
        val c = assertNotNull(s.m.content.value, "a vault is open")
        assertEquals(emptyList(), c.state.items.map { it.name }, "in memory, from the restored server")
        assertEquals(0, assertNotNull(s.api.snapshot.account).restoredStop.size)
        // Not opened by this computer; the shared code's own composition in memory, where this computer does not keep
        // copies at rest and the policy allows one, then deletes it, after taking what it held queued into memory.
        assertTrue(bytes.isNotEmpty())
        assertFalse(db.exists(), "the copy that is not stopped goes by the shared code's own deletion")
        s.api.close()
    }

    @Test fun theSwitchOffOverAStoppedCopyOpensItAndDeletesNothing() = runBlocking<Unit> {
        val (r, named) = bed("andvari-stopped-off", stopped = true)
        val mark = markAt(r.home, named)
        val s = r.restart { home.prefs.write(false, null) }
        assertFalse(s.m.keepUnknown.value)
        assertFalse(s.m.keepSignIn.value, "the switch is off")
        assertTrue(File(s.home.cacheDir, named.first).exists(), "the start deletes no stopped copy")
        if (s.api.snapshot.phase == AppPhase.LOCKED) s.unlock() else s.signIn()
        val c = assertNotNull(s.m.content.value, "a vault is open")
        assertEquals(listOf("Bank"), c.state.items.map { it.name }, "the stopped copy is the vault that opens")
        assertEquals(3, assertNotNull(s.api.snapshot.account).restoredStop.size)
        assertEquals(mark, markAt(s.home, named), "the copy and its mark stay")
        s.api.close()
    }

    @Test fun theSwitchOffOverACopyThatIsNotStoppedDeletesItAndOpensInMemory() = runBlocking<Unit> {
        val (r, named) = bed("andvari-unstopped-off", stopped = false)
        val s = r.restart { home.prefs.write(false, null) }
        assertFalse(s.m.keepSignIn.value, "the switch is off")
        if (s.api.snapshot.phase == AppPhase.LOCKED) s.unlock() else s.signIn()
        val c = assertNotNull(s.m.content.value, "a vault is open")
        assertEquals(emptyList(), c.state.items.map { it.name }, "in memory, from the restored server")
        assertEquals(0, assertNotNull(s.api.snapshot.account).restoredStop.size)
        assertFalse(File(s.home.cacheDir, named.first).exists(), "the copy is deleted")
        s.api.close()
    }

    @Test fun anotherAccountsStoppedCopyStaysWhileThisAccountSignsInInMemory() = runBlocking<Unit> {
        val (r, named) = bed("andvari-other-stopped", stopped = true)
        val db = File(r.home.cacheDir, named.first)
        val mark = markAt(r.home, named)
        val s = r.restart { damageSettings() }
        val bytes = db.readBytes()
        s.signUp(OTHER)
        val first = SignOutAsk(s.m, SignOutAct.SignOut) {}
        assertNull(first.check?.restoredLine, "the open account carries no stop")
        assertFalse(backupOffered(s.m, first), "no backup is offered")
        first.proceed()
        if (first.second) first.confirmLoss()
        s.m.onSnapshot(s.api.snapshot)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase)
        s.signIn(OTHER)
        val c = assertNotNull(s.m.content.value, "a vault is open")
        assertEquals(emptyList(), c.state.items.map { it.name }, "this account's vault, in memory")
        assertEquals(0, assertNotNull(s.api.snapshot.account).restoredStop.size)
        val ask = SignOutAsk(s.m, SignOutAct.SignOut) {}
        assertNull(ask.check?.restoredLine, "no backup line beside another account's stopped copy")
        assertFalse(backupOffered(s.m, ask), "and no backup offered")
        assertTrue(bytes.contentEquals(db.readBytes()), "the other account's copy is untouched")
        assertEquals(mark, markAt(s.home, named), "and keeps its mark")
        s.api.close()
    }

    @Test fun unreadableSettingsOverACopyWhoseMarkCannotBeReadNeitherOpenNorDeleteIt() = runBlocking<Unit> {
        val (r, named) = bed("andvari-unreadable-mark", stopped = true)
        val s = r.restart {
            damageSettings()
            File(home.cacheDir, named.first).writeText("not a database")
        }
        assertTrue(s.m.keepUnknown.value)
        val db = File(s.home.cacheDir, named.first)
        s.api.entry.openSignIn(s.api.at())
        s.api.entry.openPasswordSignIn(s.api.at())
        assertEquals(ServerResult.DONE, s.api.entry.chooseOwnServer(s.api.at(), s.instance.origin))
        (s.api.snapshot.entry as? EntryScreen.TrustGate)?.let { s.api.entry.confirmTrustGate(it) }
        val screen = s.api.at<EntryScreen.SignIn>()
        // As the sign-in screen asks it: a throw is said there as a fault.
        s.m.run({ entry.submitSignIn(screen, EMAIL, strong) })
        s.m.onSnapshot(s.api.snapshot)
        println("mark unreadable: phase=${s.api.snapshot.phase} entry=${s.api.snapshot.entry} content=${s.m.content.value != null} said=${s.m.said.value}")
        assertEquals("not a database", db.readText(), "the file is neither opened nor deleted")
        assertNull(s.m.content.value, "no vault opens as not stopped")
        assertNull(s.api.content, "nor in the shared code")
        assertNotNull(s.m.said.value, "the sign-in says that something went wrong")
        s.api.close()
    }

    @Test fun aSignInUnderUnreadableSettingsThenTheSignOutLeavesTheStoppedCopy() = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val r = start(java.nio.file.Files.createTempDirectory("andvari-unreadable-signout").toFile(), ItemServer(instance), instance)
        r.stoppedCopyAtRest()
        // The twin, in the same bed first: the stopped copy itself open, the sign-out asks about its backup file.
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, SignOutAsk(r.m, SignOutAct.SignOut) {}.check?.restoredLine?.key, "twin: the stopped copy open, the question")
        val named = assertNotNull(r.files.last)
        r.lock()
        // The restored server does not have "Bank": only the stopped copy holds it.
        r.server.items.clear()
        r.api.close()
        File(File(r.dir, DesktopHome.NEW_DIR), "desktop-prefs.json").writeText("{damaged")

        val s = start(r.dir, r.server, r.instance)
        assertTrue(s.m.keepUnknown.value, "the settings cannot be read")
        s.api.entry.openSignIn(s.api.at())
        s.api.entry.openPasswordSignIn(s.api.at())
        assertEquals(ServerResult.DONE, s.api.entry.chooseOwnServer(s.api.at(), s.instance.origin))
        (s.api.snapshot.entry as? EntryScreen.TrustGate)?.let { s.api.entry.confirmTrustGate(it) }
        assertEquals(SignInAnswer.DONE, s.api.entry.submitSignIn(s.api.at(), EMAIL, strong))
        s.m.onSnapshot(s.api.snapshot)
        val content = assertNotNull(s.m.content.value, "signed in, the stopped copy open")
        // The stopped copy open: the rule of what a stopped copy sends holds.
        val sent = s.server.seen.size
        content.syncQuietly()
        val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)
        assertEquals(emptyList(), s.server.seen.drop(sent).filter { it !in allowed }, "nothing but the allowed routes leaves")

        val ask = SignOutAsk(s.m, SignOutAct.SignOut) {}
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, ask.check?.restoredLine?.key, "the question about a backup file: the open vault is the stopped copy")
        ask.proceed()
        // The copy is stopped: the second confirmation comes first.
        if (ask.second) ask.confirmLoss()
        s.m.onSnapshot(s.api.snapshot)
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "signed out")
        assertNull(markAt(s.home, named), "the answered sign-out ends the stop: the copy and its mark go")
        assertFalse(s.home.stoppedCopyAtRest(), "no stopped copy is left at rest")
        s.api.close()
    }

    /** "Remove it from this computer" over the stopped copy at rest: the line says whose copy it is; nothing is written, the question stays. */
    private fun Run.removeKeepsTheCopyAndSays(expected: Placeholder, message: String) {
        assertTrue(m.keepUnknown.value, "$message: the settings cannot be read")
        m.answerKeepUnknown(false)
        assertEquals(expected, (m.said.value?.text as? UiText.Ph)?.placeholder, message)
        assertTrue(m.keepUnknown.value, "$message: the question stays")
        assertNull(m.keepOffAsked.value, "$message: the shared code's question is not raised")
        assertEquals("{damaged", File(File(dir, DesktopHome.NEW_DIR), "desktop-prefs.json").readText(), "$message: nothing is written")
    }

    @Test fun removeOverTheOpenAccountsOwnStoppedCopyUnderUnreadableSettingsSaysTheOwnForm() = runBlocking<Unit> {
        val (r, _) = bed("andvari-remove-own", stopped = true)
        val s = r.restart { damageSettings() }
        s.signIn()
        assertEquals(3, assertNotNull(s.api.snapshot.account).restoredStop.size, "the stopped copy is open")
        s.removeKeepsTheCopyAndSays(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, "open, own stopped copy")
        s.api.close()
    }

    @Test fun removeOverAnotherAccountsStoppedCopyUnderUnreadableSettingsSaysTheOtherForm() = runBlocking<Unit> {
        val (r, _) = bed("andvari-remove-other", stopped = true)
        val s = r.restart { damageSettings() }
        s.signUp(OTHER)
        assertEquals(0, assertNotNull(s.api.snapshot.account).restoredStop.size, "its own copy is not stopped")
        s.removeKeepsTheCopyAndSays(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, "open, another account's stopped copy")
        s.api.close()
    }

    @Test fun removeWithNobodySignedInOverAStoppedCopyUnderUnreadableSettingsSaysTheUnreadableForm() = runBlocking<Unit> {
        val (r, _) = bed("andvari-remove-nobody", stopped = true)
        val s = r.restart { damageSettings() }
        assertEquals(AppPhase.ENTRY, s.api.snapshot.phase, "the first screen")
        s.removeKeepsTheCopyAndSays(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, "nobody signed in")
        s.api.close()
    }
}
