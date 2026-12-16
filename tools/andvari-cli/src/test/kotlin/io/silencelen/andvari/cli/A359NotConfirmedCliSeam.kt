package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.account.RecoveryPostureView
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * What `recovery show` prints for a posture read, as the not-confirmed tests need it. Today both are inline in
 * `Commands.recoveryPosture`; the bodies below are that inline code, copied, so the tests compile and run now (and are
 * red by assertion).
 *
 * BUILDER: factor the posture line and the `--json` object out of `recoveryPosture` into named functions that the
 * command itself calls, and make these CALL them. A copy of the product's code here proves nothing; the source check in
 * the test also requires the inline form gone.
 */
internal object A359NotConfirmedCliSeam {
    fun postureLine(p: RecoveryPostureView): String =
        RecoveryPostureLines.line(p)

    fun postureJson(p: RecoveryPostureView): JsonObject = RecoveryPostureLines.json(p)
}
