package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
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
import kotlin.test.assertTrue

/**
 * The backup screen of a copy stopped at a jump of the server's change counter: the shared code's line says what the
 * backup holds, and the attached files' tick is not drawn, as a stopped copy fetches no file from its server. Only for
 * this stop: a forked or offline copy keeps the tick.
 */
class RestoredStopBackupTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** The lock screen, then the master password: the vault is open, with one item and its attached file. */
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val (api, m) = at(FakeScene.LOCKED)
        unlock(api, m)
        val fake = assertNotNull(api.fakeContent)
        val id = fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        fake.seedAttachment(id, "a.bin", byteArrayOf(1, 2, 3))
        return api to m
    }

    private fun unlock(api: FakeAppApi, m: TrustModel) {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
    }

    private fun FakeAppApi.stops(m: TrustModel) {
        script.jumpStopsTheCopy()
        m.onSnapshot(snapshot)
    }

    /** The backup screen opens, as Settings' button opens it. */
    private fun backup(m: TrustModel): Pair<VaultContent, ExportView> {
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        return c to assertNotNull(c.state.exporting)
    }

    /** Whether the panel draws the files tick, as the account on show tells it. */
    private fun tick(api: FakeAppApi, v: ExportView): Boolean = backupFilesTickShown(v, restoredStopHolds(assertNotNull(api.snapshot.account)))

    /** The backup file is made and saved: what the screen then says. */
    private fun made(c: VaultContent): String {
        val file = assertNotNull(runBlocking { c.backupFileChars("correct horse battery staple".toCharArray(), "correct horse battery staple".toCharArray()) })
        file.bytes.fill(0)
        c.exportSaved(file.fileName, "")
        return assertNotNull(c.state.exporting?.done)
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theBackupScreenOfAStoppedCopySaysItsLineAndDrawsNoFilesTick() {
        val (plain, pm) = unlocked()
        val (_, open) = backup(pm)
        assertTrue(tick(plain, open), "a copy that is not stopped draws the tick")
        assertNotEquals(CopyKey.RESTORED_EXPORT_NOTE.english, open.offlineNote)

        val (api, m) = unlocked()
        api.stops(m)
        val (_, v) = backup(m)
        assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, v.offlineNote, "the shared code's line of a stopped copy")
        assertFalse(tick(api, v), "no files tick")
        assertTrue(restoredStopHolds(assertNotNull(api.snapshot.account)), "the app provides the stop")
    }

    @Test
    fun aForkedCopyKeepsTheTick() {
        val (api, m) = unlocked()
        api.script.cardForked()
        m.act { lock() }
        unlock(api, m)
        assertIs<InstanceCardState.Stopped>(api.snapshot.instance?.card)
        assertTrue(assertNotNull(m.content.value).state.serverStopped, "the copy opens read-only under the fork")
        assertFalse(restoredStopHolds(assertNotNull(api.snapshot.account)))
        val (_, v) = backup(m)
        assertNotEquals(CopyKey.RESTORED_EXPORT_NOTE.english, v.offlineNote)
        assertTrue(tick(api, v))
    }

    @Test
    fun anOfflineCopyKeepsTheTick() {
        val (api, m) = unlocked()
        assertNotNull(api.fakeContent).setOffline(true)
        runBlocking { assertNotNull(m.content.value).refresh() }
        val (_, v) = backup(m)
        assertNotEquals(CopyKey.RESTORED_EXPORT_NOTE.english, v.offlineNote)
        assertTrue(tick(api, v))
    }

    /**
     * The tick set before the stop came: the panel no longer draws it (nor the names left out under it), the export
     * session keeps it set, and the file made then leaves the attached file out and names it so; the same backup of a
     * copy that is not stopped holds it.
     */
    @Test
    fun aTickSetBeforeTheStopIsNotDrawnAndTheFileIsLeftOut() {
        val (plain, pm) = unlocked()
        val (pc, pv) = backup(pm)
        pc.setExportAttachments(true)
        assertTrue(assertNotNull(pc.state.exporting).includeAttachments)
        assertTrue(tick(plain, pv))
        assertFalse(ExportCopy.filesSkipped(listOf("a.bin")) in made(pc), "a copy that is not stopped holds the file")

        val (api, m) = unlocked()
        val (c, _) = backup(m)
        c.setExportAttachments(true)
        api.stops(m)
        val v = assertNotNull(c.state.exporting)
        assertTrue(v.includeAttachments, "the export session keeps the tick as set")
        assertFalse(tick(api, v), "the panel draws it no longer")
        assertTrue(made(c).endsWith(ExportCopy.filesSkipped(listOf("a.bin"))), "the file is left out, and said so")
    }

    @Test
    fun theExportBodyAsksTheFunctionBeforeItDrawsTheTickAndTheAppProvidesTheStop() {
        val body = src("VaultTransferScreens.kt").substringAfter("private fun ExportBody(").substringBefore("\n}\n")
        val asked = body.indexOf("if (backupFilesTickShown(v, copyStopped)) {")
        val tick = body.indexOf("Checkbox(checked = v.includeAttachments")
        // No names under the tick: a streamed backup leaves no file out for its size.
        assertFalse("v.attachmentsLeftOut" in body, "no left-out list under the tick")
        assertTrue(asked > 0 && asked < tick, "the tick, only where the function says")
        assertTrue(body.indexOf("SecretField(UiText.ph(Placeholder.EXPORT_PASSPHRASE)") > tick, "the passphrase fields stay")
        val panel = src("VaultTransferScreens.kt").substringAfter("internal fun ExportPanel(").substringBefore("\n}\n")
        assertTrue("copyStopped: Boolean = LocalRestoredStop.current" in panel)
        assertTrue("ExportBody(c, v, copyStopped," in panel)
        val app = src("TrustApp.kt").substringAfter("AppPhase.UNLOCKED -> s.account?.let {").substringBefore("LinkNameDialog(")
        assertTrue("CompositionLocalProvider(LocalRestoredStop provides restoredStopHolds(it)) { AccountShell(model, s, it) }" in app)
    }
}
