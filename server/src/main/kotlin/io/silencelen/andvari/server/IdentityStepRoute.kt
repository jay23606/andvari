package io.silencelen.andvari.server

import io.ktor.server.routing.Route
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.IdentityStepPut
import io.silencelen.andvari.core.model.wire.IdentityStepStored
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.IdentityStep
import java.sql.Connection

private val stepCrypto = createCryptoProvider()

/** The `operatorSignKey` of every stored card that names [userId] as `operator` (spec 01 §5.7.4: every stored card counts). */
private fun operatorSignKeysNaming(s: Services, c: Connection, userId: String): List<ByteArray> =
    c.queryAll("SELECT frame FROM instance_cards WHERE operatorId=? ORDER BY seq", userId) { it.getString(1) }
        .mapNotNull { b64 -> frameBytesOrNull(b64)?.let { s.trust.parseCard(it) } }
        .filter { it.operator == userId }
        .map { it.operatorSignKey }

/** True when [genesisB64], a stored genesis, is a version-3 genesis (spec 01 §5.1: only version 3 parses as a genesis). */
fun storedGenesisIsVersion3(genesisB64: String?): Boolean =
    frameBytesOrNull(genesisB64)?.let { AccountGenesis.isVersion3(it) } ?: false

/**
 * Stores [step] for [userId] at [now] unless a step is stored for that account (the table's primary key): true only when
 * this call stored it, so a second insert, raced or not, is `409 step_taken` at the route.
 */
fun storeStep(c: Connection, userId: String, step: String, now: Long): Boolean =
    c.exec("INSERT INTO identity_steps(userId,step,storedAt) VALUES(?,?,?) ON CONFLICT(userId) DO NOTHING", userId, step, now) == 1

/**
 * `PUT /account/identity-step` (spec 03 §3, row 97; spec 01 §5.7.4), in this order: a web session is
 * `403 operator_web_refused` (the route's own check: a former operator, which only an earlier card names, may still take
 * its step, so the route cannot be an operator route); no stored card names the caller as `operator` is
 * `403 not_operator`, before the body is read; a stored step, or a stored genesis of version 3, is `409 step_taken`,
 * before the step is parsed; any failed check of the step is `400 bad_step`. The step is stored with its audit row in
 * the same transaction as the checks; the primary key turns a raced second insert into `409 step_taken`. No rev, no
 * change-feed row, no mail, no notice.
 */
fun Route.identityStepRoutes(s: Services) {
    api(WireRoute.ACCOUNT_IDENTITY_STEP, s) {
        val principal = p
        if (principal.webSession) forbidden(WireErrors.OPERATOR_WEB_REFUSED)
        val named = s.db.read { c -> operatorSignKeysNaming(s, c, principal.userId) }
        if (named.isEmpty()) forbidden(WireErrors.NOT_OPERATOR)
        val taken = s.db.read { c ->
            storedStep(c, principal.userId) != null ||
                storedGenesisIsVersion3(c.queryOne("SELECT genesis FROM users WHERE userId=?", principal.userId) { it.getString(1) })
        }
        if (taken) conflict(WireErrors.STEP_TAKEN)
        val req = runCatching { body<IdentityStepPut>() }.getOrElse { badRequest(WireErrors.BAD_STEP) }
        val frame = Bytes.fromB64Canonical(req.step) ?: badRequest(WireErrors.BAD_STEP)
        val stored = s.db.tx { c ->
            val keys = operatorSignKeysNaming(s, c, principal.userId)
            if (keys.isEmpty()) forbidden(WireErrors.NOT_OPERATOR)
            val (identityPub, genesis) = c.queryOne("SELECT identityPub,genesis FROM users WHERE userId=?", principal.userId) {
                it.getString(1) to it.getString(2)
            } ?: unauthorized()
            if (storedStep(c, principal.userId) != null || storedGenesisIsVersion3(genesis)) conflict(WireErrors.STEP_TAKEN)
            val identity = Bytes.fromB64Exact(identityPub, 32) ?: badRequest(WireErrors.BAD_STEP)
            val genesisFrame = frameBytesOrNull(genesis) ?: badRequest(WireErrors.BAD_STEP)
            if (!IdentityStep.checkAtServer(stepCrypto, frame, identity, keys, genesisFrame, principal.userId)) badRequest(WireErrors.BAD_STEP)
            if (!storeStep(c, principal.userId, req.step, now)) conflict(WireErrors.STEP_TAKEN)
            s.audit.on(c, "identity_step_stored", principal.userId, principal.deviceId, ip)
            IdentityStepStored()
        }
        respond(stored)
    }
}
