package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * What is NOT a known device gets exactly the stranger's path.
 *
 * A device revoked through the route (its secret cleared with it), a revoked row whose secret hash was left in place
 * (as an older or restored database may hold it), a device whose secret a recovery's commit cleared (the commit clears
 * every earlier row of the account: Recovery.kt), and the known device of a disabled account: none of them is known.
 * Presented with its own old secret and the right password, each is answered under the address lock exactly as a
 * stranger is (the same bytes, the fixed wait, no check run), is counted on the address like a stranger, and with the
 * address clear signs in as a NEW device (a new row and the new-device mail), never on its old row. The disabled
 * account is refused whatever it presents.
 */
class NotAKnownDeviceTest {
    private val k = AddressLockKit

    @Test
    fun revokedClearedAndDisabled_getExactlyTheStrangersPath() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val m = k.member(c, s, "member@example.com")
        val viaRoute = k.newDevice(c, s, m)
        val revokedHashKept = k.newDevice(c, s, m)
        val cleared = k.newDevice(c, s, m)

        val rv = c.proved(HttpMethod.Post, "/api/v1/account/devices/${viaRoute.deviceId}/revoke", "{\"currentAuthKey\":\"${m.authKey}\"}", m.token, s = s)
        assertEquals(200, rv.status.value, "the revoke route: ${rv.bodyAsText()}")
        s.db.tx { it.exec("UPDATE devices SET revokedAt=? WHERE deviceId=?", clock.now(), revokedHashKept.deviceId) }
        s.db.tx { it.exec("UPDATE devices SET deviceSecretHash=NULL WHERE deviceId=?", cleared.deviceId) }
        s.db.read { db ->
            assertEquals(1L, db.count("SELECT COUNT(*) FROM devices WHERE deviceId=? AND revokedAt IS NOT NULL AND deviceSecretHash IS NOT NULL", revokedHashKept.deviceId), "the revoked row keeps its hash")
            assertEquals(1L, db.count("SELECT COUNT(*) FROM devices WHERE deviceId=? AND revokedAt IS NULL AND deviceSecretHash IS NULL", cleared.deviceId), "the cleared row is not revoked")
        }
        val off = k.member(c, s, "off@example.com")
        s.db.tx { it.exec("UPDATE users SET status='disabled' WHERE userId=?", off.userId) }

        class Case(val name: String, val acct: AddressLockKit.Member, val d: AddressLockKit.Device)
        val cases = listOf(
            Case("a device revoked through the route", m, viaRoute),
            Case("a revoked row whose secret hash was left in place", m, revokedHashKept),
            Case("a device whose secret a recovery cleared", m, cleared),
            Case("the known device of a disabled account", off, off.first),
        )

        // 1. Under the lock: each, with its own old secret and the right password, is the stranger's refusal, byte for byte.
        k.armAddressLock(c, s, clock, off.email)
        k.armAddressLock(c, s, clock, m.email)
        k.ensureLocked(c, s, clock, off.email)
        val reference = k.answer(k.strangerTry(c, s, m.email))
        assertEquals(429, reference.status, reference.body)
        assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, reference.retryAfter)
        for (x in cases) {
            val (a, cost) = k.measured { k.answer(k.signIn(c, s, k.loginBody(x.acct.email, x.acct.authKey, x.d.secret, x.d.deviceId))) }
            assertEquals(reference, a, "${x.name}: the stranger's refusal under the lock")
            assertEquals(AddressLockKit.NOT_CHECKED, cost, "${x.name}: refused before any check")
        }

        // 2. Counted on the address like a stranger: once the lock lapses, one try naming the device is checked and
        // locks the address again (the address has long passed its free tries). A wrong password for the three rows of
        // the active account; the RIGHT one for the disabled account, which is refused all the same.
        for (x in cases) {
            val until = AddressLockSeam.addressLockedUntil(s, x.acct.email)
            if (until > clock.now()) clock.ms = until
            val key = if (x.acct === off) off.authKey else k.b32()
            val (a, cost) = k.measured { k.answer(k.signIn(c, s, k.loginBody(x.acct.email, key, x.d.secret, x.d.deviceId))) }
            assertEquals(401, a.status, "${x.name}: ${a.body}")
            assertTrue("\"invalid_credentials\"" in a.body, "${x.name}: ${a.body}")
            assertEquals(AddressLockKit.CHECKED, cost, x.name)
            assertTrue(k.locked(s, clock, x.acct.email), "${x.name}: the try was counted on the address, which is locked again")
        }

        // 3. With the address clear, the right password naming a row that is not known signs in as a NEW device.
        for (x in cases.filter { it.acct === m }) {
            AddressLockSeam.addressReset(s, m.email)
            val mails = k.mailsTo(s, m.email, "new_device")
            val r = k.signIn(c, s, k.loginBody(m.email, m.authKey, x.d.secret, x.d.deviceId))
            assertEquals(200, r.status.value, "${x.name}: ${r.bodyAsText()}")
            assertNotEquals(x.d.deviceId, k.session(r.bodyAsText()).deviceId, "${x.name}: never the old row")
            assertEquals(mails + 1, k.mailsTo(s, m.email, "new_device"), "${x.name}: the new-device mail")
        }
        AddressLockSeam.addressReset(s, off.email)
        val offAnswer = k.signIn(c, s, k.loginBody(off.email, off.authKey, off.first.secret, off.first.deviceId))
        assertEquals(401, offAnswer.status.value, "the disabled account's own known device: ${offAnswer.bodyAsText()}")
    }
}
