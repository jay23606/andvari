package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.account.RecoveryPostureView
import io.silencelen.andvari.core.client.recovery.EscrowDecision
import io.silencelen.andvari.core.client.state.AccountDocumentCodec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `recovery show` over an account state whose recovery record this build cannot read: the document keeps that record
 * aside and holds no readable one, so the posture read carries no record, and the command says the posture is not
 * confirmed, in the line and as `"unconfirmed"` in `--json`, exactly as for a missing record.
 */
class NotConfirmedUnreadableCliTest {
    private val u = "11111111-1111-4111-8111-111111111111"
    private val hex = "ab".repeat(32)
    private val shapes = listOf(
        "{\"posture\":\"org\",\"fp\":\"$hex\",\"at\":5}",
        "{\"posture\":\"operator\",\"at\":5}",
        "{\"posture\":\"operator\",\"fp\":\"${"a".repeat(63)}\",\"at\":5}",
        "{\"posture\":\"private\",\"fp\":\"none\"}",
        "{\"posture\":\"private\",\"fp\":\"none\",\"at\":\"5\"}",
        "\"org\"",
        "[1,2]",
        "5",
    )

    @Test fun anUnreadableRecordIsUnconfirmedInTheLineAndInTheJson() {
        for (raw in shapes) {
            val text = "{\"v\":2,\"userId\":\"$u\",\"seq\":1,\"contacts\":{},\"contactTombstones\":{},\"vaults\":{},\"accepted\":{},\"recovery\":$raw}"
            val doc = assertNotNull(AccountDocumentCodec.decode(u, text), raw).document
            assertNull(doc.recovery, "$raw: never read as a record")
            assertNotNull(doc.unreadableRecovery, "$raw: kept aside as it came")
            for (offered in listOf(true, false)) {
                // The posture read carries the merged document's readable record, as the recovery settings read it.
                val view = RecoveryPostureView(doc.recovery, offered, EscrowDecision.None)
                val o = A359NotConfirmedCliSeam.postureJson(view)
                assertEquals("unconfirmed", (o["posture"] as JsonPrimitive).content, "$raw, offered $offered: $o")
                assertFalse((o["recorded"] as JsonPrimitive).boolean, "$raw, offered $offered: $o")
                assertEquals(A359NotConfirmedCliTest.LINE, A359NotConfirmedCliSeam.postureLine(view), "$raw, offered $offered")
            }
        }
    }
}
