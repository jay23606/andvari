package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A conflict copy's notice that is said once (given up, files left out, saved over), said in an opening that a lock
 * closed before the person's list showed it, is said again at the next opening of the same account in the same process,
 * in the same words, after each lock until the person puts it away: only its own Close counts as seen, so one that stood
 * with a notice the app reported shown is still said again, and one the person put away is not. The waiting notice
 * keeps its own saying at each opening, once; and a sign-out, the account's removal, forgetting the
 * server or a policy's removal of the copy drops what was carried. A process is one [ContentStores]; an opening is an
 * [EngineVaultContent] over the rig's engine, and the next one is over a new engine on the same cache.
 */
class ConflictCopyNoticesCarriedTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class Opened(val c: EngineVaultContent, val engine: ItemEngine, val account: OpenedAccount)

    /** An opening of the rig's account over the rig's engine as it stands now, with the process's [stores]. */
    private fun open(rig: ConflictFilesRig, stores: ContentStores): Opened {
        val account = unlock(rig.r)
        return Opened(EngineVaultContent(rig.engine, rig.r.crypto, TestHost(rig.r), stores.keeping(account, ORIGIN, true)), rig.engine, account)
    }

    /** A lock, in the order the vault's close takes it: what was not shown is given back, then the content, the engine and the keys go. */
    private fun lock(o: Opened) {
        o.c.giveBackUnseen()
        o.c.close()
        o.engine.close()
        o.account.wipe()
    }

    /** The next unlock of the same account in the same process: a new engine over the same cache, opened with the same stores. */
    private fun reopen(rig: ConflictFilesRig, stores: ContentStores): Opened {
        rig.restart()
        return open(rig, stores)
    }

    private fun process(rig: ConflictFilesRig) = ContentStores(rig.r.crypto, null, InMemorySaveQueue())

    private fun words(n: ItemNotice): String = ContentCopy.notice(n).let { (text, _) -> text }

    /** How many of the opening's vault notices are [n], by its id and in its words. */
    private fun said(o: Opened, n: ItemNotice): Int = o.c.state.vaultNotices.count { it.id == n.id && it.text == words(n) }

    private fun one(rig: ConflictFilesRig, kind: String): ItemNotice = rig.engine.notices().single { it.kind == kind }

    private fun leaseRef(rig: ConflictFilesRig, x: String) =
        rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }

    private fun leaseFaults(rig: ConflictFilesRig, x: String) {
        val lease = leaseRef(rig, x)
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }

    /** A copy whose lease the server no longer holds lands without it: the files left out, said once. */
    private fun leftOut(): ConflictFilesRig {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = leaseRef(rig, x)
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 403 to WireErrors.NO_GRANT else null }
        }
        p.rig.settle()
        return p.rig
    }

    /** A copy that waits on a faulting lease, then its vault turns reader-only: given up, said once. */
    private fun givenUp(): ConflictFilesRig {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }
        p.rig.r.keys.put(p.rig.shared, p.rig.r.sharedKey, VaultAccess.ROLE_READER)
        p.rig.settle(1)
        return p.rig
    }

    /** A copy that waits on a faulting lease: the waiting notice. */
    private fun waits(): ConflictFilesRig = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x -> leaseFaults(rig, x) }.rig

    /**
     * Another device's copy of the displaced version, edited there, under the copy's id, on a server that answers conflict
     * to every put: the kept value is put once over a change made elsewhere, saved over, said once.
     */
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

    private val saidOnce: List<Pair<String, () -> ConflictFilesRig>> = listOf(
        ItemNotice.CONFLICT_COPY_GIVEN_UP to { givenUp() },
        ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT to { leftOut() },
        ItemNotice.CONFLICT_COPY_SAVED_OVER to { savedOver() },
    )

    @Test
    fun eachSaidOnceCopyNotice_saidInAnOpeningThatLockedBeforeTheListShowedIt_isSaidAtTheNextOpening() {
        for ((kind, scene) in saidOnce) {
            val rig = scene()
            val stores = process(rig)
            val n = one(rig, kind)
            val first = open(rig, stores)
            assertEquals(1, said(first, n), "$kind: said in the opening: ${first.c.state.vaultNotices}")
            lock(first)
            val next = reopen(rig, stores)
            assertEquals(1, said(next, n), "$kind: said again at the next opening, in the same words: ${next.c.state.vaultNotices}")
            lock(next)
            val after = reopen(rig, stores)
            assertEquals(1, said(after, n), "$kind: still not shown, so said at the opening after that too")
        }
    }

    @Test
    fun aNoticeThePersonPutAway_isNotSaidAgain() {
        for ((kind, scene) in saidOnce) {
            val rig = scene()
            val stores = process(rig)
            val n = one(rig, kind)
            val first = open(rig, stores)
            first.c.dismissVaultNotice(n.id)
            assertEquals(0, said(first, n), "$kind: put away")
            lock(first)
            val next = reopen(rig, stores)
            assertTrue(next.c.state.vaultNotices.none { it.id == n.id }, "$kind: not said again: ${next.c.state.vaultNotices}")
        }
    }

    @Test
    fun aNoticeThatStoodWithANoticeReportedShown_isStillSaidAtTheNextOpening() {
        val rig = leftOut()
        val stores = process(rig)
        val n = one(rig, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT)
        // A save a lock overtook earlier: this opening says it as its own notice, and the copy's notice stands with it.
        stores.keeping(unlock(rig.r), ORIGIN, true).unsaved.save("Router")
        val first = open(rig, stores)
        val token = assertNotNull(first.c.state.noticeToken, "the opening says its own notice")
        assertEquals(1, said(first, n), "the copy's notice stands in the same state")
        // The opening's own notice is reported shown, as its Close on a page that draws no copy notice reports it.
        first.c.noticeShown(token)
        lock(first)
        val next = reopen(rig, stores)
        assertEquals(1, said(next, n), "only its own Close counts as seen, so it is said again: ${next.c.state.vaultNotices}")
        assertTrue(next.c.state.noticeKind != ContentNoticeKind.LOCK, "the opening's own notice, reported shown, is not said again")
        next.c.dismissVaultNotice(n.id)
        lock(next)
        val after = reopen(rig, stores)
        assertTrue(after.c.state.vaultNotices.none { it.id == n.id }, "closed, so not said again: ${after.c.state.vaultNotices}")
    }

    @Test
    fun aSignOutTheAccountsRemovalForgettingTheServerAndAPolicysRemoval_dropWhatWasCarried() {
        val roads = listOf(CopyDeletion.SIGNED_OUT, CopyDeletion.ACCOUNT_DELETED, CopyDeletion.FORGOT_SERVER, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        for (why in roads) {
            val rig = givenUp()
            val stores = process(rig)
            val n = one(rig, ItemNotice.CONFLICT_COPY_GIVEN_UP)
            lock(open(rig, stores))
            stores.drop(ORIGIN, rig.r.userId, why)
            val next = reopen(rig, stores)
            assertTrue(next.c.state.vaultNotices.none { it.id == n.id }, "$why drops it: ${next.c.state.vaultNotices}")
        }
    }

    @Test
    fun theWaitingNotice_isSaidByEachOpeningItself_once() {
        val rig = waits()
        val stores = process(rig)
        assertEquals(1, rig.engine.notices().count { it.kind == ItemNotice.CONFLICT_COPY_WAITS }, "rig: the copy waits")
        lock(open(rig, stores))
        val next = reopen(rig, stores)
        rig.settle(1)
        next.c.reload()
        val waiting = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_WAITS }
        assertEquals(1, waiting.size, "one waiting notice for the vault: $waiting")
        assertEquals(1, next.c.state.vaultNotices.count { it.text == words(waiting.single()) }, "said once: ${next.c.state.vaultNotices}")
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
    }
}
