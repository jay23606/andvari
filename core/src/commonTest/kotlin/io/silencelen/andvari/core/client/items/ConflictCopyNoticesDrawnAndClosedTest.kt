package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneForm
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneScreens
import io.silencelen.andvari.core.iphone.IphoneText
import io.silencelen.andvari.core.iphone.IphoneVaultRows
import io.silencelen.andvari.core.iphone.fake as iphoneFake
import io.silencelen.andvari.core.iphone.model as iphoneModel
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Each of the four notices about a conflict copy (given up, files left out, saved over, waiting), raised by the engine
 * on its own road, stands in the open content's vault notices in [ContentCopy]'s words, and putting it away removes it.
 * The iPhone's list over that same content draws it as a line in those words with its own close, and the close puts it
 * away on the content, after which the list no longer draws it. No test seam raises a notice here: the engine does.
 */
class ConflictCopyNoticesDrawnAndClosedTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** The iPhone's fake with a vault open, handing [real] as its open content: the list draws the engine's own state. */
    private class Hands(val fake: FakeAppApi, val real: VaultContent) : AppApi by fake {
        override val content: VaultContent? get() = if (fake.content != null) real else null
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** An opening of the rig's account over the rig's engine as it stands now. */
    private fun open(rig: ConflictFilesRig): EngineVaultContent {
        val stores = ContentStores(rig.r.crypto, null, InMemorySaveQueue())
        return EngineVaultContent(rig.engine, rig.r.crypto, TestHost(rig.r), stores.keeping(unlock(rig.r), ORIGIN, true))
    }

    private fun words(n: ItemNotice): String = ContentCopy.notice(n).let { (text, _) -> text }

    private fun rows(screens: IphoneScreens): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    private fun leaseRef(rig: ConflictFilesRig, x: String) =
        rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }

    private fun leaseFaults(rig: ConflictFilesRig, x: String) {
        val lease = leaseRef(rig, x)
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }

    /** A copy whose lease the server no longer holds lands without it: the files left out. */
    private fun leftOut(): ConflictFilesRig {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = leaseRef(rig, x)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 403 to WireErrors.NO_GRANT else null }
        }
        p.rig.settle()
        return p.rig
    }

    /** A copy that waits on a faulting lease, then its vault turns reader-only: given up. */
    private fun givenUp(): ConflictFilesRig {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        p.rig.r.keys.put(p.rig.shared, p.rig.r.sharedKey, VaultAccess.ROLE_READER)
        p.rig.settle(1)
        return p.rig
    }

    /** A copy that waits on a faulting lease: the waiting notice. */
    private fun waits(): ConflictFilesRig = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }.rig

    /** The kept value is put once over a change made elsewhere under the copy's id: saved over. */
    private fun savedOver(): ConflictFilesRig {
        val p = playConflict(ConflictShape.BOTH_KEPT_THE_SAME_FILE, beforeSave = { rig, _ -> rig.server.offlineAfterConflict = true })
        val rig = p.rig
        val copyId = ConflictCopy.id(rig.r.crypto, p.itemId, rig.r.server.itemRows.getValue(p.itemId).rev)
        val other = p.losing.copy(name = "${p.losing.name} (conflict 2026-12-01)", attachments = listOf(rig.peerFile(copyId, FILE_PASSPORT)))
        rig.peerWrites(copyId, other)
        rig.r.server.itemRows[p.itemId] = rig.r.server.itemRows.getValue(p.itemId).copy(conflict = false)
        rig.peerWrites(copyId, other.copy(notes = "edited on the other device"))
        val planted = p.losing.copy(name = "written elsewhere", notes = "planted", attachments = emptyList())
        rig.server.refuseRow = { m ->
            if (m.itemId !in rig.r.server.itemRows) rig.peerWrites(m.itemId, planted)
            null
        }
        rig.server.offline = false
        rig.settle(4)
        return rig
    }

    private val raised: List<Pair<String, () -> ConflictFilesRig>> = listOf(
        ItemNotice.CONFLICT_COPY_GIVEN_UP to { givenUp() },
        ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT to { leftOut() },
        ItemNotice.CONFLICT_COPY_SAVED_OVER to { savedOver() },
        ItemNotice.CONFLICT_COPY_WAITS to { waits() },
    )

    @Test
    fun eachCopyNotice_standsInTheContentsNoticesInItsWords_andPuttingItAwayRemovesIt() {
        for ((kind, scene) in raised) {
            val rig = scene()
            val n = rig.engine.notices().single { it.kind == kind }
            assertTrue(words(n).isNotEmpty(), "$kind: the notice has words")
            val c = open(rig)
            assertEquals(1, c.state.vaultNotices.count { it.id == n.id && it.text == words(n) }, "$kind: said in its words: ${c.state.vaultNotices}")
            c.dismissVaultNotice(n.id)
            assertTrue(c.state.vaultNotices.none { it.id == n.id }, "$kind: put away: ${c.state.vaultNotices}")
            c.close()
            rig.engine.close()
        }
    }

    @Test
    fun eachCopyNotice_isDrawnOnTheIphoneListInItsWordsWithItsClose_andTheClosePutsItAway() {
        for ((kind, scene) in raised) {
            val rig = scene()
            val n = rig.engine.notices().single { it.kind == kind }
            val c = open(rig)
            val crashes = Crashes()
            val api = Hands(iphoneFake(FakeScene.VAULTS), c)
            val m = iphoneModel(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            m.onSnapshot(api.snapshot)
            val id = IphoneVaultRows.NOTICE + "." + n.id
            val drawn = rows(screens)
            val line = assertIs<IphoneRow.Line>(drawn.single { it.id == id }, "$kind: drawn on the list: ${drawn.map { it.id }}")
            assertEquals(words(n), assertIs<IphoneText.Plain>(line.text).text, "$kind: drawn in its words")
            assertIs<IphoneRow.Press>(drawn.single { it.id == "$id.close" }, "$kind: with its own close").tap.press(emptyMap())
            assertTrue(c.state.vaultNotices.none { it.id == n.id }, "$kind: the close put it away on the content: ${c.state.vaultNotices}")
            assertTrue(rows(screens).none { it.id == id || it.id == "$id.close" }, "$kind: no longer drawn")
            crashes.none()
            c.close()
            rig.engine.close()
        }
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
    }
}
