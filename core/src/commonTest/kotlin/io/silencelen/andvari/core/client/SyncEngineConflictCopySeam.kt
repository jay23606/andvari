package io.silencelen.andvari.core.client

/**
 * The names the tests of [SyncEngine]'s conflict copies of an item with files take from the engine. Only the right-hand
 * side of an entry may be replaced, by one call that keeps what the entry says it MEANS; nothing else in this file changes
 * without a written review (old -> new). An entry never filters, retries, sends or repairs anything: what the engine did
 * is its answer. The one exception is [putConflictCopy], which IS the put it names, sent once.
 */
internal object SyncEngineConflictCopySeam {
    /**
     * Whether the engine tells the person, for [vaultId], that a conflict copy has not reached the server yet and is
     * KEPT on this device (the form for an engine whose cache is durable, the offline copy on): the structure the screens
     * read (a notice's kind and form), never its words. A notice whose meaning is that a change was dropped or could never
     * be applied (`write-rejected`) does not count: the copy is not dropped. PLACEHOLDER: nothing says it today.
     */
    fun toldCopyWaitsKept(engine: SyncEngine, vaultId: String): Boolean =
        engine.conflictCopyNotices().any { it.kind == io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_WAITS && it.vaultId == vaultId && !it.memoryOnly }

    /**
     * The same as [toldCopyWaitsKept], in the form for an engine whose cache is in memory only (the offline copy off): the copy is HELD
     * in this session only, and a lock, a restart or a sign-out ends it. Never true where [toldCopyWaitsKept] is, and the other way round.
     * PLACEHOLDER: nothing says it today.
     */
    fun toldCopyWaitsHeld(engine: SyncEngine, vaultId: String): Boolean =
        engine.conflictCopyNotices().any { it.kind == io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_WAITS && it.vaultId == vaultId && it.memoryOnly }

    /**
     * Every version of an item this device keeps to send again, opened whole: the puts waiting in its queue and, where
     * the engine keeps a losing version that waits for its copy somewhere else (a record of its own, the displaced row as
     * served), that version too, opened the same way. Today: the queue only.
     */
    fun versionsKept(rig: SyncCopyRig): List<ItemDoc> = rig.queuedVersions() + rig.engine.waitingConflictCopyDocs()

    /**
     * The line the person is told when a conflict copy of the item named [itemName] was saved without the files named
     * [leftOutNames] (every name known), in the approved wording, as the engine's notices word it. The tests match the
     * engine's lines against this, never against a literal. PLACEHOLDER: no such line today.
     */
    fun filesLeftOutLine(itemName: String, leftOutNames: List<String>): String? =
        io.silencelen.andvari.core.app.content.ContentCopy.notice(
            io.silencelen.andvari.core.client.items.ItemNotice(
                "", "", "", io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, leftOutNames.size,
                fileNames = leftOutNames, road = io.silencelen.andvari.core.client.items.ItemNotice.ROAD_PUSH, sourceName = itemName,
            ),
        ).first

    /**
     * The line the person is told, once, when the engine gives up a conflict copy of the item named [itemName] because the
     * server refused the copy for good: the approved wording that says the copy could not be saved and that the change is
     * still in the item's history, as the engine's notices word it. The tests match the engine's lines against this, never
     * against a literal. PLACEHOLDER: no such line today.
     */
    fun givenUpLine(itemName: String): String? =
        io.silencelen.andvari.core.app.content.ContentCopy.notice(
            io.silencelen.andvari.core.client.items.ItemNotice(
                "", "", "", io.silencelen.andvari.core.client.items.ItemNotice.CONFLICT_COPY_GIVEN_UP,
                reason = io.silencelen.andvari.core.client.items.ItemNotice.GIVEN_UP_REFUSED, itemName = itemName,
                road = io.silencelen.andvari.core.client.items.ItemNotice.ROAD_PUSH,
            ),
        ).first

    /**
     * The words of every notice the engine holds for [vaultId], as the screens say them (each notice turned into its
     * line by the same call the apps use). PLACEHOLDER: nothing is turned into words here today.
     */
    fun linesSaid(engine: SyncEngine, vaultId: String): List<String> =
        engine.conflictCopyNotices().filter { it.vaultId == vaultId }.map { io.silencelen.andvari.core.app.content.ContentCopy.notice(it).first }

    /**
     * The put [SyncEngine] sends a conflict copy through: [doc] as the new item [copyId] in [vaultId], a copy of a
     * version that names the files [copyOf]. Sent once, with no retry and nothing repaired; it throws what the put path
     * throws. Today: the plain save path, which knows nothing of [copyOf].
     */
    suspend fun putConflictCopy(engine: SyncEngine, copyId: String, vaultId: String, doc: ItemDoc, copyOf: Set<String>) {
        engine.putConflictCopy(copyId, vaultId, doc, copyOf)
    }

    /**
     * Whether [e] is the put path's refusal of a conflict copy that names a file of the version it copies (one of
     * `copyOf`), raised before anything is sealed, queued or sent. PLACEHOLDER: no such refusal today.
     */
    fun isCopyGuardRefusal(e: Throwable): Boolean = e is ConflictCopyGuardException
}
