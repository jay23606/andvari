package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An `add` checks the connection first (spec 03 section 10.3 step 8). An owner with no connection to an account id is
 * told only that: whether the id is an account, whether it is active and what key it holds stay unknown to them, and
 * nothing is stored.
 */
class MemberAddConnectedFirstTest {

    @Test
    fun aNotConnectedAdd_ofAnUnknownOrInactiveOrActiveId_answersNotConnected_whateverItsKey() = memberKeyTest {
        val owner = member("owner@example.com")
        val inactive = member("inactive@example.com")
        val active = member("active@example.com")
        val v = sharedVault(owner)
        s.db.tx { it.exec("UPDATE users SET status='disabled' WHERE userId=?", inactive.userId) }
        val unknownId = java.util.UUID.randomUUID().toString()
        val cases = listOf(
            Triple("an id no account has", unknownId, TestKit.Identity().identityPubB64),
            Triple("an inactive account under its own key", inactive.userId, inactive.identity.identityPubB64),
            Triple("an inactive account under another key", inactive.userId, TestKit.Identity().identityPubB64),
            Triple("an active account under another key", active.userId, TestKit.Identity().identityPubB64),
        )
        for ((what, id, key) in cases) {
            val logBefore = logCount(v.vaultId)
            val entry = LogEntry.Add(v.vaultId, v.next, v.head, v.owner.userId, v.at, id, key, MemberRole.WRITER, grantId())
            val r = v.append(v.owner, entry, ""","grant":"AAAA"""")
            assertEquals(409, r.status.value, "$what: ${r.bodyAsText()}")
            assertEquals("not_connected", r.errorCode(), "$what: only the missing connection is told")
            assertEquals(logBefore, logCount(v.vaultId), "$what: nothing is appended")
        }

        // Control: once connected, the same adds are told their own causes.
        connect(owner, inactive)
        connect(owner, active)
        assertEquals("bad_member_key", postAdd(v, active, TestKit.Identity().identityPubB64).errorCode(), "a connected add under another key")
        assertEquals("member_limit", postAdd(v, inactive, inactive.identity.identityPubB64).errorCode(), "a connected add of an inactive account")
    }
}
