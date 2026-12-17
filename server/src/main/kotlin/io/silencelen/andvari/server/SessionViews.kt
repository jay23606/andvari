package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireErrors
import java.sql.Connection

/**
 * `AccountKeys` (spec 03 §3): the server always sends both `personalWrap` and `genesis`, and `identityStep` only when the
 * account took the operator account's identity step (spec 01 §5.7), byte for byte as stored.
 */
fun accountKeys(c: Connection, userId: String): AccountKeys =
    c.queryOne(
        """SELECT u.kdfSalt,u.kdfParams,u.wrappedUvk,u.encryptedIdentitySeed,u.identityPub,u.recoveryConfirmed,u.genesis,
                  pw.vaultId AS pwVault, pw.wrappedVk AS pwWrap, st.step AS identityStep
           FROM users u LEFT JOIN personal_wrap pw ON pw.userId=u.userId LEFT JOIN identity_steps st ON st.userId=u.userId
           WHERE u.userId=?""",
        userId,
    ) { rs ->
        AccountKeys(
            kdfSalt = rs.getString("kdfSalt"),
            kdfParams = decodeParams(rs.getString("kdfParams")),
            wrappedUvk = rs.getString("wrappedUvk"),
            encryptedIdentitySeed = rs.getString("encryptedIdentitySeed"),
            identityPub = rs.getString("identityPub"),
            recoveryConfirmed = rs.bool("recoveryConfirmed"),
            personalWrap = rs.getString("pwVault")?.let { PersonalWrap(it, rs.getString("pwWrap")) },
            genesis = rs.getString("genesis"),
            identityStep = rs.getString("identityStep"),
        )
    } ?: unauthorized(WireErrors.INVALID_CREDENTIALS)

/** `SessionResponse` (spec 03 §2) for a session just minted. */
fun sessionResponse(c: Connection, config: Config, userId: String, issued: IssuedSession, recoveryPieceId: String? = null): SessionResponse {
    val (role, totp) = c.queryOne("SELECT role,totpSecret FROM users WHERE userId=?", userId) { it.getString(1) to (it.getString(2) != null) }
        ?: unauthorized()
    return SessionResponse(
        userId = userId,
        deviceId = issued.deviceId,
        accessToken = issued.accessToken,
        refreshToken = issued.refreshToken,
        accountKeys = accountKeys(c, userId),
        role = role,
        totpEnrolled = totp,
        mustEnrollTotp = config.totpRequired && !totp,
        recoveryPieceId = recoveryPieceId,
    )
}

/** hex SHA-256 of the decoded 32 bytes of a `deviceSecret` (spec 03 §0.3); null when it is not a `b64_32`. */
fun deviceSecretHash(deviceSecret: String): String? =
    Grammar.b64Bytes(deviceSecret, 32, 32)?.let { sha256Hex(it) }

/** Global rev (spec 03 §4): every create/update/delete of any object bumps it through `changes`. */
fun nextRev(c: Connection, kind: String, entityId: String, vaultId: String?, nowMs: Long): Long {
    c.exec("INSERT INTO changes(kind,entityId,vaultId,at) VALUES(?,?,?,?)", kind, entityId, vaultId, nowMs)
    return c.queryOne("SELECT last_insert_rowid()") { it.getLong(1) }!!
}

fun currentRev(c: Connection): Long = c.queryOne("SELECT COALESCE(MAX(rev),0) FROM changes") { it.getLong(1) } ?: 0L

/**
 * The account ID of [userId] for notices: the short form of F3 from the stored genesis, or from the stored identity step
 * for an operator account that took one ([Mail.accountId]).
 */
fun accountIdOf(c: Connection, userId: String): String? =
    c.queryOne("SELECT u.genesis, st.step FROM users u LEFT JOIN identity_steps st ON st.userId=u.userId WHERE u.userId=?", userId) {
        Mail.accountId(it.getString(1), it.getString(2))
    }

/** The operator account's identity step as stored (spec 02 §5, `identity_steps`): the exact characters posted, or null. */
fun storedStep(c: Connection, userId: String): String? =
    c.queryOne("SELECT step FROM identity_steps WHERE userId=?", userId) { it.getString(1) }

/** How many identity steps are stored for [userId]: 0 or 1 (the primary key holds at most one). */
fun storedStepCount(c: Connection, userId: String): Int =
    c.queryOne("SELECT COUNT(*) FROM identity_steps WHERE userId=?", userId) { it.getInt(1) } ?: 0
