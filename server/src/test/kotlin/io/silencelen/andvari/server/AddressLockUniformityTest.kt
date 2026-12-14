package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A stranger sees no difference.
 *
 * Checking a known device before the address back-off must not become a way to learn whether an address has an
 * account, or whether a device id belongs to it. The same walk of wrong sign-ins is sent, in step, at six addresses:
 * a member's address and an unknown one naming no device; a made-up device id; the member's own real device id with a
 * wrong secret; another account's real device with its own right secret; and an unknown address naming that borrowed
 * device. At every step every one of them gets the same status, the same body byte for byte, the same content type and
 * the same Retry-After; costs the server the same (one credential check when checked, none when refused by the lock,
 * never any other hashing); writes the same number of audit rows; and no mail goes out. A refused try names the fixed
 * 60 seconds, never the lock's real wait.
 */
class AddressLockUniformityTest {
    private val k = AddressLockKit

    private class Subject(val name: String, val send: suspend () -> HttpResponse)

    private data class Seen(val answer: AddressLockKit.Answer, val cost: AddressLockKit.Cost, val auditRows: Long)

    @Test
    fun aStrangersAnswers_areTheSame_forAMemberAnUnknownAddressAndAnyDeviceNamed() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = k.member(c, s, "a@example.com")
        val b = k.member(c, s, "b@example.com")
        val own = k.member(c, s, "own@example.com")
        val d = k.member(c, s, "d@example.com")
        val lender = k.member(c, s, "lender@example.com")

        val subjects = listOf(
            Subject("a member's address, no device") { k.strangerTry(c, s, a.email) },
            Subject("an unknown address, no device") { k.strangerTry(c, s, "nobody@example.com") },
            Subject("a member's address, a made-up device id") { k.strangerTry(c, s, b.email, deviceId = uuid()) },
            Subject("a member's address, its own real device id with a wrong secret") {
                k.strangerTry(c, s, own.email, deviceId = own.first.deviceId)
            },
            Subject("a member's address, another account's device with its own right secret") {
                k.strangerTry(c, s, d.email, deviceId = lender.first.deviceId, deviceSecret = lender.first.secret)
            },
            Subject("an unknown address, a member's device with its own right secret") {
                k.strangerTry(c, s, "nobody2@example.com", deviceId = lender.first.deviceId, deviceSecret = lender.first.secret)
            },
        )
        // The clock moves before each step: a burst into the lock, the first short locks, then the long ones.
        val steps = listOf(
            0L, 0L, 0L, 0L, 0L, 0L, 0L, 1_000L, 0L, 2_000L, 0L, 4_000L,
            60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L,
            15 * 60_000L, 0L, 15 * 60_000L + 1_000L, 0L,
        )
        val mailsBefore = Flow.sink(s).size
        val seen = subjects.map { ArrayList<Seen>() }
        for (advance in steps) {
            clock.advance(advance)
            for ((j, subject) in subjects.withIndex()) {
                val id0 = k.lastAuditId(s)
                val (answer, cost) = k.measured { k.answer(subject.send()) }
                // A failure of a caller who proved nothing is counted in memory; written out here, each try's record shows.
                s.failureRows.flush()
                seen[j] += Seen(answer, cost, k.lastAuditId(s) - id0)
            }
        }
        assertEquals(mailsBefore, Flow.sink(s).size, "no stranger's try sends a mail")

        // The reference walk has the expected shape: checked tries, then refusals by the lock with the fixed wait.
        val ref = seen[0]
        assertTrue(ref.any { it.answer.status == 401 } && ref.any { it.answer.status == 429 }, "the walk reached the lock: ${ref.map { it.answer.status }}")
        for ((i, x) in ref.withIndex()) {
            when (x.answer.status) {
                401 -> {
                    assertTrue("\"invalid_credentials\"" in x.answer.body, "step $i: ${x.answer.body}")
                    assertNull(x.answer.retryAfter, "step $i: a checked refusal names no wait")
                    assertEquals(AddressLockKit.CHECKED, x.cost, "step $i: a checked try costs one check")
                    assertEquals(1L, x.auditRows, "step $i: a checked try writes one row")
                }
                429 -> {
                    assertEquals(AddressLockSpec.UNPROVEN_RETRY_AFTER, x.answer.retryAfter, "step $i: the fixed wait")
                    assertEquals(AddressLockKit.NOT_CHECKED, x.cost, "step $i: a refused try costs nothing")
                    assertTrue(x.auditRows <= 1L, "step $i: at most one row for a refused try")
                }
                else -> throw AssertionError("step $i: ${x.answer}")
            }
        }
        // Every other subject is the reference, step by step.
        for (j in 1 until subjects.size) {
            for (i in steps.indices) {
                val what = "step $i, ${subjects[j].name} vs ${subjects[0].name}"
                assertEquals(ref[i].answer, seen[j][i].answer, "$what: the answer")
                assertEquals(ref[i].cost, seen[j][i].cost, "$what: the cost")
                assertEquals(ref[i].auditRows, seen[j][i].auditRows, "$what: the audit rows")
            }
        }
    }
}
