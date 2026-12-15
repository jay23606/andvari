package io.silencelen.andvari.server

import java.security.MessageDigest
import java.sql.Connection

/**
 * What ties a database to the server it belongs to, checked by the server's start and by `andvari admin restored`
 * before either uses the database. A backup of another server, or this server's own database under other settings,
 * served at this server's address would show every device a different card 0, and each would mark the address as
 * forked for good: putting the right file back later would not undo that on any device.
 *
 * Two checks, in this order:
 * - The newest stored card names the origin, the kind and the recovery key that `andvari.env` sets
 *   (`ANDVARI_CANONICAL_ORIGIN`, `ANDVARI_INSTANCE_KIND`, `ANDVARI_RECOVERY_FINGERPRINT`); a refusal names the one
 *   setting that differs and the value the card holds. A recovery key a stored rotation moved to counts as the card's.
 * - The tie kept in `meta` ([ServerCrypto.instanceTie] of `ANDVARI_ENUM_SECRET` and the origin) equals the one this
 *   server works out from `andvari.env`. A database made before the tie existed has none: it gets the card check only,
 *   and is tied by the first start or the first `andvari admin restored` that accepts it ([store]). After a move of the
 *   server's address the tie follows, under the conditions [judge] names.
 *
 * Neither the secret nor the tie is ever printed.
 */
object InstanceTie {
    /** The key in `meta` that holds the tie. */
    internal const val META_KEY = "instanceTie"

    /** The words of the refusal when the tie differs. */
    const val ANOTHER_SERVER = "this database belongs to another server"

    /** The words of the refusal when the newest stored server card cannot be read. */
    const val CARD_UNREADABLE = "the newest server card in this database can't be read: put back a backup of this server"

    /** The refusal when the stored tie differs from the one `andvari.env` gives. */
    val TIE_DIFFERS = "$ANOTHER_SERVER: it was set up for another server, or with another ANDVARI_ENUM_SECRET than " +
        "andvari.env holds now. Put back a backup of this server, or the andvari.env this server was set up with"

    /** The tie this server's settings give. */
    fun of(config: Config): String = ServerCrypto.instanceTie(config.enumSecret, config.canonicalOrigin)

    /** The tie the database open on [c] keeps, or null where it keeps none. */
    fun stored(c: Connection): String? = c.queryOne("SELECT value FROM meta WHERE key=?", META_KEY) { it.getString(1) }

    /**
     * Ties a database that has no tie yet to this server ([of]); a database already tied is left as it is. `andvari
     * setup` calls it on its new database, and [keep] on a database made before the tie existed.
     */
    fun store(c: Connection, config: Config) {
        if (stored(c) != null) return
        c.exec("INSERT INTO meta(key,value) VALUES(?,?)", META_KEY, of(config))
    }

    /**
     * What [judge] found, by reading only: [refusal], the one line why the database is not this server's, or null; when
     * it is this server's, whether it has no tie yet, and the earlier card whose origin its tie is made over (after a move).
     */
    class Verdict internal constructor(val refusal: String?, internal val untied: Boolean = false, internal val movedFrom: ParsedCard? = null)

    /**
     * Whether the database open on [c] belongs to the server [config] describes, by reading it only: the server's start
     * runs it before the start-up step brings the database up to the baseline, and `andvari admin restored` before it
     * changes anything, so a refused database is left byte for byte as it was. What it accepts is kept by [keep].
     *
     * First the newest card is compared with `andvari.env` ([cardRefusal]); only once that passes is the tie looked at.
     * A database without a tie is accepted, to be tied by [keep]. A stored tie that differs from this server's is accepted
     * only as the tie of an address this server had before a move (a new card names the new address, then `andvari.env`
     * does): it must equal the tie, under this server's own `ANDVARI_ENUM_SECRET`, of an origin that a card of this
     * database's own chain names, the whole chain verified card by card ([verifiedChain]). A stored tie of an origin no
     * verified card names is refused.
     */
    fun judge(c: Connection, config: Config, trust: TrustVerifiers): Verdict {
        cardRefusal(c, config, trust)?.let { return Verdict(it) }
        val kept = stored(c)?.encodeToByteArray() ?: return Verdict(null, untied = true)
        if (MessageDigest.isEqual(kept, of(config).encodeToByteArray())) return Verdict(null)
        val chain = verifiedChain(c, trust) ?: return Verdict(TIE_DIFFERS)
        val earlier = chain.firstOrNull { MessageDigest.isEqual(kept, ServerCrypto.instanceTie(config.enumSecret, it.origin).encodeToByteArray()) }
            ?: return Verdict(TIE_DIFFERS)
        return Verdict(null, movedFrom = earlier)
    }

    /**
     * Keeps what [judge] accepted ([verdict], which must hold no refusal), inside the caller's transaction on [c]: a
     * database without a tie is tied to this server ([store]); a tie over an earlier origin is moved to this server's
     * origin and an audit row is written (`instance_tie_moved`, the number of the card that named the old one). Returns
     * the line that says the tie moved, for the caller to print, or null.
     */
    fun keep(c: Connection, config: Config, audit: Audit, verdict: Verdict): String? {
        check(verdict.refusal == null) { "a refused database is never kept" }
        if (verdict.untied) store(c, config)
        val earlier = verdict.movedFrom ?: return null
        c.exec("UPDATE meta SET value=? WHERE key=?", of(config), META_KEY)
        audit.on(c, "instance_tie_moved", null, null, null, "seq=${earlier.seq}")
        return "the database was tied to ${earlier.origin} (server card ${earlier.seq}); it is now tied to ${config.canonicalOrigin}"
    }

    /**
     * The database's own card chain, oldest first, each card verified on the one before it as the server verified it when
     * it stored it ([TrustVerifiers.verifyCardStep]: the chain link, the signature, the instance id, the operator's key);
     * null where any card does not parse or verify, or the database has no setup row.
     */
    private fun verifiedChain(c: Connection, trust: TrustVerifiers): List<ParsedCard>? {
        val instanceId = c.queryOne("SELECT instanceId FROM instance_setup WHERE id=1") { it.getString(1) } ?: return null
        val rows = c.queryAll("SELECT seq,frame FROM instance_cards ORDER BY seq") { it.getLong(1) to it.getString(2) }
        val signKeyOf = { id: String ->
            c.queryOne("SELECT genesis FROM users WHERE userId=?", id) { it.getString(1) }?.let { frameBytesOrNull(it) }?.let { trust.genesisSigner(it) }
        }
        val out = ArrayList<ParsedCard>()
        for ((seq, b64) in rows) {
            val card = frameBytesOrNull(b64)?.let { trust.parseCard(it) } ?: return null
            if (card.seq != seq || card.seq != out.size.toLong() || card.instanceId != instanceId) return null
            if (!trust.verifyCardStep(out.lastOrNull(), card, instanceId, out.firstOrNull()?.hash, signKeyOf)) return null
            out += card
        }
        return out
    }

    private fun cardRefusal(c: Connection, config: Config, trust: TrustVerifiers): String? {
        val frame = c.queryOne("SELECT frame FROM instance_cards ORDER BY seq DESC LIMIT 1") { it.getString(1) } ?: return null
        // A frame whose text is not even its encoding is unreadable too: refused in the same one line, never thrown.
        val card = frameBytesOrNull(frame)?.let { trust.parseCard(it) }
            ?: return CARD_UNREADABLE
        if (card.origin != config.canonicalOrigin) return differs("ANDVARI_CANONICAL_ORIGIN", card.origin, config.canonicalOrigin)
        if (card.kind != config.instanceKind) return differs("ANDVARI_INSTANCE_KIND", card.kind, config.instanceKind)
        val rotated = c.queryOne("SELECT toFp FROM recovery_rotations ORDER BY id DESC LIMIT 1") { it.getString(1) }
        val inEnv = config.recoveryFpOrNone
        if (inEnv != card.recoveryFp && inEnv != rotated) {
            val held = rotated ?: card.recoveryFp
            return if (held == "none") {
                "the newest server card in this database names no recovery key, but andvari.env sets " +
                    "ANDVARI_RECOVERY_FINGERPRINT=$inEnv: take ANDVARI_RECOVERY_PUBKEY and ANDVARI_RECOVERY_FINGERPRINT out of " +
                    "andvari.env and start again. To offer operator recovery, sign a card that names this key, then put them back."
            } else {
                "the newest server card in this database names the recovery key $held, but andvari.env sets " +
                    "${if (inEnv == "none") "no ANDVARI_RECOVERY_FINGERPRINT" else "ANDVARI_RECOVERY_FINGERPRINT=$inEnv"}. " +
                    // The server cannot tell a move to the two-part key from any other mismatch.
                    "If you are moving this server to the two-part recovery key, the new cards must be signed first, with the " +
                    "previous version: put the previous version back with its old andvari.env (this refused start changed nothing), " +
                    "sign one card that removes the recovery key and then one that names the new fingerprint, then start this " +
                    "version again. Otherwise set ANDVARI_RECOVERY_PUBKEY and ANDVARI_RECOVERY_FINGERPRINT to the key the card " +
                    "names, or put back a backup of this server. Step by step: \"Moving a server with operator recovery to 1.0.0\" " +
                    "in docs/self-hosting.md."
            }
        }
        return null
    }

    private fun differs(setting: String, onCard: String, inEnv: String): String =
        "the newest server card in this database names $onCard, but andvari.env sets $setting=$inEnv: set $setting=$onCard " +
            "in andvari.env, or put back a backup of this server"
}
