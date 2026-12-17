package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore from the trash and a restore of an earlier version over the real item engine: each file the server still
 * holds comes back with the item; a file the server answers `403 no_grant` for is left out, and the state and the
 * notice say how many and of which restore. Any other answer to a file's check stops the restore and sends nothing.
 */
class RestoreFilesLeftOutTest {
    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, Host(r))
    }

    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private fun login(name: String, pw: String = "pw") = LoginInput(name, "me", pw, listOf("https://example.com"), "", "", false)

    private fun trashOne(name: String) = "Restored “$name” without its attached file: it was removed when the item was deleted."
    private fun trashMany(name: String, n: Int) = "Restored “$name” without $n of its attached files: they were removed when the item was deleted."
    private fun versionOne(name: String) = "Restored that version of “$name” without its attached file: the server no longer holds it for you."
    private fun versionMany(name: String, n: Int) = "Restored that version of “$name” without $n of its attached files: the server no longer holds them for you."

    /** A new item named [name] with one file per name in [files]; its id and each file's id by name. */
    private suspend fun itemWithFiles(c: EngineVaultContent, name: String, files: List<String>): Pair<String, Map<String, String>> {
        c.openAttachmentDraft(null)
        for (f in files) assertEquals(ActionResult.Ok, c.addAttachment(f, f.encodeToByteArray()))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login(name), null))
        val id = c.state.items.single { it.name == name }.itemId
        return id to c.itemDetail(id)!!.attachments.associate { it.name to it.id }
    }

    /** [id] deleted, the server's files of [gone] removed (an item deleted on an older server), and the trash read. */
    private suspend fun deletedLosing(r: ItemRig, c: EngineVaultContent, id: String, gone: List<String>) {
        assertEquals(ActionResult.Ok, c.deleteItem(id))
        gone.forEach { r.server.attachments.remove(it) }
        assertEquals(ActionResult.Ok, c.openTrash())
        assertTrue(c.state.trash!!.any { it.itemId == id }, "the item is in the trash")
    }

    /** The live item named [id] drops every file and its password changes; the server's files of [gone] are removed. */
    private suspend fun versionLosing(r: ItemRig, c: EngineVaultContent, id: String, name: String, files: Map<String, String>, gone: List<String>): Long {
        c.openAttachmentDraft(id)
        files.values.forEach { c.removeAttachment(it) }
        assertEquals(ActionResult.Ok, c.saveLogin(id, login(name, "pw2"), null))
        gone.forEach { r.server.attachments.remove(it) }
        assertEquals(ActionResult.Ok, c.openItemHistory(id))
        return c.state.history!!.versions.single().rev
    }

    @Test
    fun theTrashExplanation_saysAnItemsFilesComeBack() {
        assertTrue(TRASH_EXPLANATION.contains("Restoring an item brings its attached files back too."), TRASH_EXPLANATION)
        assertFalse(TRASH_EXPLANATION.contains("not its attachments"), TRASH_EXPLANATION)
    }

    @Test
    fun aTrashRestore_leavingOutTheOneFileTheItemNamed_saysSo_andCountsIt() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Locker", listOf("scan.pdf"))
        deletedLosing(r, c, id, listOf(files.getValue("scan.pdf")))
        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
        assertEquals(trashOne("Locker"), c.state.notice)
        assertEquals(1, RestoreLeftOutSeam.count(c.state))
        assertEquals("trash", RestoreLeftOutSeam.kind(c.state))
        assertEquals(emptyList<String>(), r.server.restored.last().second.attachmentIds, "the restore names no file the server no longer holds")
        assertEquals(listOf("Locker"), c.state.items.map { it.name })
    }

    @Test
    fun aTrashRestore_leavingOutSomeFiles_saysHowMany_andKeepsTheRest() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Locker", listOf("a.txt", "b.txt", "c.txt"))
        deletedLosing(r, c, id, listOf(files.getValue("a.txt"), files.getValue("c.txt")))
        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
        assertEquals(trashMany("Locker", 2), c.state.notice)
        assertEquals(2, RestoreLeftOutSeam.count(c.state))
        assertEquals("trash", RestoreLeftOutSeam.kind(c.state))
        assertEquals(listOf(files.getValue("b.txt")), r.server.restored.last().second.attachmentIds)
        assertEquals(listOf("b.txt"), c.itemDetail(id)!!.attachments.map { it.name })
    }

    @Test
    fun aTrashRestore_leavingOutOneOfTwoFiles_usesTheCountedForm() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Locker", listOf("a.txt", "b.txt"))
        deletedLosing(r, c, id, listOf(files.getValue("a.txt")))
        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
        assertEquals(trashMany("Locker", 1), c.state.notice)
        assertEquals(1, RestoreLeftOutSeam.count(c.state))
    }

    @Test
    fun aTrashRestore_leavingNothingOut_saysOnlyThatItRestored() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Locker", listOf("a.txt", "b.txt"))
        deletedLosing(r, c, id, emptyList())
        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
        assertEquals(ContentCopy.TRASH_RESTORED, c.state.notice)
        assertEquals(0, RestoreLeftOutSeam.count(c.state))
        assertNull(RestoreLeftOutSeam.kind(c.state))
        assertEquals(files.values.toSet(), r.server.restored.last().second.attachmentIds.toSet())
    }

    @Test
    fun aTrashRestore_whoseFileCheckGetsAnyOtherAnswer_stopsAndSendsNothing() = runBlocking<Unit> {
        for ((status, code) in listOf(500 to "server_error", 403 to "forbidden")) {
            val r = ItemRig()
            val c = content(r)
            val (id, _) = itemWithFiles(c, "Locker", listOf("a.txt"))
            deletedLosing(r, c, id, emptyList())
            r.server.refuseDownload = { status to code }
            val sent = r.server.restored.size
            assertTrue(c.restoreFromTrash(id) is ActionResult.Failed, "$status $code: the restore stops")
            assertEquals(sent, r.server.restored.size, "$status $code: nothing was sent")
            assertEquals(0, RestoreLeftOutSeam.count(c.state))
            assertNull(RestoreLeftOutSeam.kind(c.state))
            assertTrue(c.state.notice.orEmpty().startsWith("Restored “").not(), "$status $code: no left-out line")
        }
    }

    /**
     * A lock that lands while a trash restore waits on a file's check: the content closes, the engine closes and the
     * keys go, then the check answers. The restore sends nothing (no restore and no push reach the server), the item
     * stays in Deleted items, no left-out count or notice is set, and the restore answers as one a lock stopped.
     */
    @Test
    fun aLockWhileATrashRestoreChecksItsFiles_sendsNothing_andSaysNothingLeftOut() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Locker", listOf("a.txt", "b.txt"))
        deletedLosing(r, c, id, listOf(files.getValue("b.txt")))
        val restores = r.server.restored.size
        val pushes = r.server.pushes.size
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var held = false
        r.server.hold = { route ->
            if (route == "download" && !held) {
                held = true
                entered.complete(Unit)
                release.await()
            }
        }
        val answer = withTimeout(60_000) {
            coroutineScope {
                val run = async { c.restoreFromTrash(id) }
                entered.await()
                c.close()
                r.engine.close()
                r.keys.locked = true
                release.complete(Unit)
                run.await()
            }
        }
        r.server.hold = null
        assertTrue(held, "the restore checked a file")
        assertEquals(ActionResult.NotDone(null), answer, "the lock stopped the restore")
        assertEquals(restores, r.server.restored.size, "no restore was sent")
        assertEquals(pushes, r.server.pushes.size, "no change was pushed")
        assertTrue(r.server.itemRows.getValue(id).deleted, "the item stays in Deleted items")
        assertEquals(0, RestoreLeftOutSeam.count(c.state))
        assertNull(RestoreLeftOutSeam.kind(c.state))
        assertTrue(c.state.notice != ContentCopy.TRASH_RESTORED, "no restored line")
        assertTrue(c.state.notice.orEmpty().startsWith("Restored “").not(), "no left-out line")
    }

    @Test
    fun aVersionRestore_leavingOutTheOneFileTheVersionNamed_saysSo_andCountsIt() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Doc", listOf("gone.txt"))
        val rev = versionLosing(r, c, id, "Doc", files, listOf(files.getValue("gone.txt")))
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, rev))
        assertEquals(versionOne("Doc"), c.state.notice)
        assertEquals(1, RestoreLeftOutSeam.count(c.state))
        assertEquals("version", RestoreLeftOutSeam.kind(c.state))
    }

    @Test
    fun aVersionRestore_leavingOutSomeFiles_saysHowMany_andKeepsTheRest() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Doc", listOf("a.txt", "b.txt", "c.txt"))
        val rev = versionLosing(r, c, id, "Doc", files, listOf(files.getValue("a.txt"), files.getValue("b.txt")))
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, rev))
        assertEquals(versionMany("Doc", 2), c.state.notice)
        assertEquals(2, RestoreLeftOutSeam.count(c.state))
        assertEquals("version", RestoreLeftOutSeam.kind(c.state))
        assertEquals(listOf("c.txt"), c.itemDetail(id)!!.attachments.map { it.name })
    }

    @Test
    fun aVersionRestore_leavingNothingOut_saysOnlyThatItRestored() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Doc", listOf("a.txt"))
        val rev = versionLosing(r, c, id, "Doc", files, emptyList())
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, rev))
        assertEquals(ContentCopy.VERSION_RESTORED, c.state.notice)
        assertEquals(0, RestoreLeftOutSeam.count(c.state))
        assertNull(RestoreLeftOutSeam.kind(c.state))
    }

    @Test
    fun aVersionRestore_whoseFileCheckGetsAnyOtherAnswer_stopsAndSendsNothing() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        val (id, files) = itemWithFiles(c, "Doc", listOf("a.txt"))
        val rev = versionLosing(r, c, id, "Doc", files, emptyList())
        r.server.refuseDownload = { 500 to "server_error" }
        val pushed = r.server.pushes.size
        assertTrue(c.restoreItemVersion(id, rev) is ActionResult.Failed, "the restore stops")
        assertEquals(pushed, r.server.pushes.size, "nothing was sent")
        assertEquals(0, RestoreLeftOutSeam.count(c.state))
        assertNull(RestoreLeftOutSeam.kind(c.state))
    }
}
