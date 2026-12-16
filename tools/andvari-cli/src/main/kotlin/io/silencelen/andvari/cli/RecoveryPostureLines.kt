package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.account.RecoveryPostureView
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * What `recovery show` prints for a posture read. With no record this build can read in the account state (none at
 * all, or one it cannot read: the read then carries none), the posture is not confirmed yet, since the server may still
 * hold a recovery copy: the line says so and names `recovery private`, the one private-posture write, and `--json`
 * says `"unconfirmed"`, not recorded. Only a readable record is printed as its posture.
 */
internal object RecoveryPostureLines {
    const val NOT_CONFIRMED = "posture:  not confirmed yet: the server may still hold a recovery copy of your account. To make sure no copy is kept, run andvari-cli recovery private."

    fun line(p: RecoveryPostureView): String = p.record?.let { "posture:  ${it.posture}, key ${it.fp}" } ?: NOT_CONFIRMED

    fun json(p: RecoveryPostureView): JsonObject = buildJsonObject {
        put("posture", JsonPrimitive(p.record?.posture ?: "unconfirmed")); put("recorded", JsonPrimitive(p.record != null))
        put("fp", JsonPrimitive(p.record?.fp)); put("operatorOffered", JsonPrimitive(p.operatorOffered))
    }
}
