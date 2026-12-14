package io.silencelen.andvari.server

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/**
 * Structured audit trail to stdout (→ journald → Alloy → Loki). One JSON object per
 * line under the "andvari.audit" logger; DB copy (audit table) feeds the admin API.
 * NEVER log secret material — types + ids + coarse metadata only (spec 02 §5).
 */
object AuditLog {
    private val logger = LoggerFactory.getLogger("andvari.audit")

    /**
     * Prints one audit record. Unless [whole] (`ANDVARI_AUDIT_LOG_IDS`), the line is only `{"audit":true,"type":...}`, for
     * every kind of record: the account id, the device id, the address and the details stay in the database row alone,
     * which is pruned after 365 days and renamed when the account is deleted, while a printed line is kept for as long
     * as the log is. With [whole] the line carries them all, as it always did.
     */
    fun log(type: String, userId: String?, deviceId: String?, ip: String?, meta: String?, whole: Boolean) {
        val line = buildJsonObject {
            put("audit", true)
            put("type", type)
            if (whole) {
                if (userId != null) put("userId", userId)
                if (deviceId != null) put("deviceId", deviceId)
                if (ip != null) put("ip", ip)
                if (meta != null) put("meta", meta)
            }
        }
        logger.info(line.toString())
    }
}
