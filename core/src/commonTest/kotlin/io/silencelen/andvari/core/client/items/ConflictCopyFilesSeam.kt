package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem

/**
 * The names the tests of a conflict copy of an item with files take from the item engine. Only the right-hand side of an
 * entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes without a
 * written review (old -> new). An entry never filters, retries, sends or repairs anything: what the engine did is its
 * answer.
 */
object ConflictCopyFilesSeam {
    /**
     * 1. Whether the engine tells the person, for [vaultId], that a conflict copy has not reached the server yet and is
     * kept on this device: the structure the screens read (a notice's kind, or a conflict state the engine keeps), never
     * its words. A notice whose meaning is that a change was dropped or could never be applied does not count: the copy
     * is not dropped. PLACEHOLDER: nothing says it today.
     */
    fun toldCopyWaits(engine: ItemEngine, vaultId: String): Boolean =
        engine.notices().any { it.kind == ItemNotice.CONFLICT_COPY_WAITS && it.vaultId == vaultId }

    /**
     * 2. Every version of an item this device keeps to send again, or keeps set aside, opened whole: the puts waiting in
     * its queue and the changes the server refused that it keeps. Where the change keeps a losing version that waits for
     * its copy somewhere else (a record of its own, the displaced row as served), that place is added here, opened the
     * same way. Today: the queue and the kept refusals.
     */
    fun versionsKept(rig: ConflictFilesRig): List<ItemDoc> {
        val queued = rig.r.cache.pending().filter { it.op == MutationOp.PUT }.mapNotNull { m ->
            val up = m.item ?: return@mapNotNull null
            runCatching { rig.open(SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }.getOrNull()
        }
        return queued + rig.engine.openRefusedChanges().map { it.doc } + rig.engine.openWaitingConflictCopies().map { it.doc }
    }

    /**
     * 3. Every body this device keeps at rest for a conflict copy that has not landed: the stored form of the losing
     * version's files (whatever record the engine keeps them in, read as it is stored, never opened), so that the copy
     * can be uploaded from them after the server has swept the originals. Today: nothing is kept. PLACEHOLDER.
     */
    fun fileBodiesKept(rig: ConflictFilesRig): List<ByteArray> =
        rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX).map { io.silencelen.andvari.core.crypto.Bytes.fromB64(it.second) }

    /**
     * 4. The line the person is told, once, when the engine gives up a conflict copy of the item named [itemName] because
     * the server refused the copy for good: the approved wording that says the copy could not be saved and that the change
     * is still in the item's history, as the engine's notices word it (the same call the apps use). The tests match the
     * engine's lines against this, never against a literal. PLACEHOLDER: no such line today.
     */
    fun givenUpLine(itemName: String): String? =
        io.silencelen.andvari.core.app.content.ContentCopy.notice(
            ItemNotice("", "", "", ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_REFUSED, itemName = itemName, road = ItemNotice.ROAD_PUSH),
        ).first

    /**
     * 5. The words of every notice the engine holds for [vaultId], as the screens say them: each notice turned into its
     * line by the same call the apps use. PLACEHOLDER: nothing is turned into words here today.
     */
    fun linesSaid(engine: ItemEngine, vaultId: String): List<String> =
        engine.notices().filter { it.vaultId == vaultId }.map { io.silencelen.andvari.core.app.content.ContentCopy.notice(it).first }
}
