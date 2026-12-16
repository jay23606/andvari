package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What a save over a flagged row answers while its put waits on the item's archived versions, and the line the apps say
 * for it: the server's refusal (403) to show the versions, or a seal again above them that the vault refused once they
 * were read. Neither is ever answered as offline, and a refused seal never says the server refused.
 */
class ItemEngineKeptSaveAnswersTest {
    /** The versions route refused ([refusedAs]) while set; else [onRead] runs and the route is served. */
    private class VersionsRead(private val d: ItemTransport) : ItemTransport by d {
        var refusedAs: Int? = 403
        var onRead: (() -> Unit)? = null

        override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> {
            refusedAs?.let { return WireResult.Refused(it, WireError("no_grant", "refused")) }
            onRead?.invoke()
            return d.versions(itemId)
        }
    }

    /** A device of the account on [transport], past its first pull (the whole list), with a durable cache of its own. */
    private fun deviceOn(rig: ItemCounterRig, transport: ItemTransport): ItemEngine {
        val engine = ItemEngine(transport, rig.r.keys, rig.r.gate, DurableCache(), rig.r.userId, rig.r.crypto, { rig.r.now })
        rig.r.server.queue.add(
            rig.r.response(
                rig.r.server.rev, full = true, vaults = listOf(rig.personalRow(), rig.sharedRow()),
                grants = listOf(rig.r.personalGrant, rig.r.grantRow(rig.shared, "writer")), items = rig.r.server.itemRows.values.toList(),
            ),
        )
        runBlocking { engine.sync().ok() }
        return engine
    }

    /** An item archived at 1 to 5 whose live row is version 2 with the flag, its copy already on the server. */
    private fun flaggedItem(rig: ItemCounterRig): String {
        val x = rig.itemSeenAt(1, 2, 3, 4, 5)
        val flagged = rig.peerWrites(x, itemAt(2), 2, conflict = true)
        rig.peerWrites(ConflictCopy.id(rig.r.crypto, x, flagged.rev), itemAt(5, "Router (conflict)"), 1)
        return x
    }

    @Test
    fun anEditOverAFlaggedRowWhoseVersionsTheServerRefuses_answersThatRefusal_andItsLine() {
        val rig = ItemCounterRig()
        val x = flaggedItem(rig)
        val carl = deviceOn(rig, VersionsRead(rig.r.server))
        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        val outcome = runBlocking { carl.save(x, edited, rig.shared) }.ok().outcome
        assertEquals(Written.KEPT_VERSIONS_REFUSED, outcome)
        assertEquals(CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, ContentCopy.kept(outcome))
        assertFalse(ContentCopy.kept(outcome) == ContentCopy.SAVE_OFFLINE, "never the offline line")
        assertTrue(rig.putsOf(x).isEmpty(), "nothing of x was sent")
    }

    @Test
    fun anEditOverAFlaggedRowWhoseSealAgainTheVaultRefuses_answersThatRefusal_neverTheServersRefusalOfTheVersions() {
        val rig = ItemCounterRig()
        val x = flaggedItem(rig)
        val t = VersionsRead(rig.r.server)
        val carl = deviceOn(rig, t)
        // The versions read; between it and the seal again above them, the vault turns read-only for this account.
        t.refusedAs = null
        t.onRead = { rig.r.keys.open.getValue(rig.shared).standing = VaultStanding.WITHHELD }
        val edited = assertNotNull(carl.open(x)).doc.copy(notes = "carl's change")
        val outcome = runBlocking { carl.save(x, edited, rig.shared) }.ok().outcome
        assertEquals(Written.KEPT_RESEAL_REFUSED, outcome)
        assertEquals(CopyKey.SAVE_KEPT_RESEAL_REFUSED.english, ContentCopy.kept(outcome))
        assertFalse(ContentCopy.kept(outcome) == CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, "never says the server refused the versions")
        assertTrue(rig.putsOf(x).isEmpty(), "nothing of x was sent")
    }
}
