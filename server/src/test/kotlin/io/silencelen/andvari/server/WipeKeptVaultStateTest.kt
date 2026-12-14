package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.trust.VaultState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A vault that stays after the wipe, where wiped accounts were members, keeps its cached log state, and that state is
 * exactly what the vault's stored, signed log replays to: the wipe neither drops nor bends it. The server cannot rewrite
 * the signed history, so the cache is left as the replay would make it again.
 */
class WipeKeptVaultStateTest {

    @Test
    fun aKeptVaultsCachedState_equalsTheReplayOfItsSignedLog_afterTheWipe() {
        val w = WipeWorld.build()
        val cachedBefore = w.look { c -> VaultLogs.vault(c, w.keepVault)?.logState }
        assertNotNull(cachedBefore, "the kept vault has a cached state before the wipe, so this test is not vacuous")

        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())

        w.look { c ->
            val row = assertNotNull(VaultLogs.vault(c, w.keepVault))
            assertNull(row.purgedAt, "the kept vault is not purged")
            val cached = assertNotNull(row.logState?.let { VaultState.decode(it) }, "the cached state stays")
            assertEquals(row.logSeq, cached.head.seq, "the cache is at the stored head")
            val frames = c.queryAll("SELECT frame FROM vault_log WHERE vaultId=? ORDER BY seq", w.keepVault) { it.getString(1) }.map { Bytes.fromB64(it) }
            val replay = VaultLog.replay(TestKit.crypto, w.keepVault, frames, from = null, known = KnownHashes.NONE_HELD)
            assertNull(replay.verdict, "the stored log still verifies")
            assertEquals(assertNotNull(replay.state).encode(), cached.encode(), "the cache equals the replay of the signed log")
            assertEquals(cachedBefore, row.logState, "the wipe left the cache as it was")
        }
    }

    /** A vault that is purged takes no further entry, so no cached state of one names a wiped account. */
    @Test
    fun noPurgedVaultsCachedState_namesAWipedAccount() {
        val w = WipeWorld.build()
        val names = mapOf(
            w.oldOne.personalVaultId to "oldOne personal", w.oldTwo.personalVaultId to "oldTwo personal", w.oneVault to "oneVault",
            w.keepVault to "keepVault", w.threeVault to "threeVault", w.fourVault to "fourVault",
        )
        val r = w.wipe(listOf(w.name(w.oldOne), w.name(w.oldTwo)), act = true)
        assertEquals(0, r.code, r.toString())
        for (id in listOf(w.oldOne.userId, w.oldTwo.userId)) {
            val holding = w.look { c ->
                c.queryAll("SELECT vaultId, purgedAt, deletedAt FROM vaults WHERE purgedAt IS NOT NULL AND instr(logState, ?) > 0", id) {
                    "${names[it.getString(1)] ?: it.getString(1)} purgedAt=${it.getLong(2)} deletedAt=${it.getLong(3)}"
                }
            }
            assertEquals(emptyList(), holding, "purged vaults whose cached state names a wiped account")
        }
    }
}
