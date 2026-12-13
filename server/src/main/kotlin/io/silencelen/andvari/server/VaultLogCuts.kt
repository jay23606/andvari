package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import java.sql.Connection
import java.util.concurrent.atomic.AtomicLong

/**
 * The stored cut-off of every account that a `remove` or a `leave` cut off from a shared vault (spec 03 section 10.6,
 * spec 02 section 5): the seq of that entry, kept in the table `vault_log_cuts`, so that the account's log fetch reads
 * it by key and never searches the vault's log.
 *
 * A row is written in the same transaction as the `remove` or the `leave` that ends the grant (also a leave while the
 * vault is deleted, and the leaves of an account deletion), an add again deletes it, and a restore leaves it as it is.
 * The table has no reference to another table, so that a server of the version before, which ignores tables it does
 * not know, starts on a database this one has run on. That server keeps no row, so a row counts only while the grant
 * is ended by a `remove` or a `leave` (it is read by key after the grant), and every start corrects the table from the
 * log ([fill]).
 */
object VaultLogCuts {
    private val crypto = createCryptoProvider()

    /** The reasons of a grant that a `remove` or a `leave` ended. */
    private const val ENDED = "('member_remove','member_leave')"

    /** The stored cut-off of [userId] in [vaultId], or null when none is stored. */
    fun stored(c: Connection, vaultId: String, userId: String): Long? =
        c.queryOne("SELECT cutSeq FROM vault_log_cuts WHERE vaultId=? AND userId=?", vaultId, userId) { it.getLong(1) }

    /**
     * The stored cut-off the log fetch uses for [userId] in [vaultId] ([VaultLogs.visibleUpto]): the stored row while a
     * `remove` or a `leave` ended the account's grant; null for an active member, a grant the vault's `delete` revoked,
     * no grant, or no row.
     */
    fun inForce(c: Connection, vaultId: String, userId: String): Long? {
        val g = VaultLogs.grant(c, userId, vaultId) ?: return null
        if (g.revokedAt == null || g.revokedReason == "vault_delete") return null
        return stored(c, vaultId, userId)
    }

    /** Stores [seq], the entry that ends [userId]'s grant, as its cut-off in [vaultId]. */
    fun store(c: Connection, vaultId: String, userId: String, seq: Long) {
        c.exec(
            "INSERT INTO vault_log_cuts(vaultId,userId,cutSeq) VALUES(?,?,?) ON CONFLICT(vaultId,userId) DO UPDATE SET cutSeq=excluded.cutSeq",
            vaultId, userId, seq,
        )
    }

    /** Drops the stored cut-off of [userId] in [vaultId] (an add again). */
    fun clear(c: Connection, vaultId: String, userId: String) {
        c.exec("DELETE FROM vault_log_cuts WHERE vaultId=? AND userId=?", vaultId, userId)
    }

    /**
     * The cut-off of every account in [vaultId] as the log gives it: the larger of the account's own latest `leave` and
     * the latest `remove` that names it. Accounts with neither are not in the map. It reads every `remove` frame of the
     * vault, so it runs only at the start ([fill]) and where no row is stored; [framesRead] counts the frames it reads.
     */
    fun fromLog(c: Connection, vaultId: String, framesRead: AtomicLong? = null): Map<String, Long> {
        val out = HashMap<String, Long>()
        c.queryAll("SELECT actor, MAX(seq) FROM vault_log WHERE vaultId=? AND kind='leave' GROUP BY actor", vaultId) { it.getString(1) to it.getLong(2) }
            .forEach { (userId, seq) -> out[userId] = seq }
        val removes = c.queryAll("SELECT seq,frame FROM vault_log WHERE vaultId=? AND kind='remove' ORDER BY seq DESC", vaultId) { it.getLong(1) to it.getString(2) }
        framesRead?.addAndGet(removes.size.toLong())
        val seen = HashSet<String>()
        for ((seq, frame) in removes) {
            val member = (VaultLog.parse(crypto, Bytes.fromB64(frame)).valueOrNull()?.entry as? LogEntry.Remove)?.member ?: continue
            if (!seen.add(member)) continue
            out[member] = maxOf(out[member] ?: seq, seq)
        }
        return out
    }

    /**
     * Brings the table up to the log, at every start and inside the start's transaction: drops the rows of accounts whose
     * grant is not ended by a `remove` or a `leave` (an add again, a delete's revocation, no grant at all), and gives
     * every grant so ended the cut-off the log gives, filling a missing row and correcting one that a server of the
     * version before left behind (it ends and restores grants without writing this table). A grant whose log gives no
     * cut-off (a purged vault whose log is gone) keeps no row.
     */
    fun fill(c: Connection) {
        c.exec(
            "DELETE FROM vault_log_cuts WHERE NOT EXISTS (SELECT 1 FROM grants g WHERE g.vaultId=vault_log_cuts.vaultId " +
                "AND g.userId=vault_log_cuts.userId AND g.revokedAt IS NOT NULL AND g.revokedReason IN $ENDED)",
        )
        val ended = c.queryAll(
            """SELECT g.vaultId, g.userId, k.cutSeq FROM grants g
               LEFT JOIN vault_log_cuts k ON k.vaultId=g.vaultId AND k.userId=g.userId
               WHERE g.revokedAt IS NOT NULL AND g.revokedReason IN $ENDED ORDER BY g.vaultId""",
        ) { Triple(it.getString(1), it.getString(2), it.longOrNull("cutSeq")) }
        for ((vaultId, grants) in ended.groupBy { it.first }) {
            val reading = fromLog(c, vaultId)
            for ((_, userId, stored) in grants) {
                val cut = reading[userId]
                when {
                    cut == null -> if (stored != null) clear(c, vaultId, userId)
                    cut != stored -> store(c, vaultId, userId, cut)
                }
            }
        }
    }
}
