package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import io.silencelen.andvari.cli.AccountIdentityStepSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `andvari-cli account identity-step` against the real server (spec 01 section 5.7.1): the one command that makes and
 * sends the operator account's identity step, on a device whose pinned card names the account as operator.
 *
 * 1. On the operator's own device, with its version-2 genesis and no step: the command sends exactly one step, and the
 *    step the server stores passes every check the account's devices run on it (signer, signature, `genesisHash`,
 *    `userId`, `identityKey`, `kemKey`, the template). So a step its devices would refuse is never stored: the command
 *    checks its own frame before it sends it, and a stored step can never be replaced. It then opens the account with
 *    the served step, and the device keeps H(step) beside the account's identity record. It exits zero.
 * 2. A device whose pinned card does not name the account (a member whose stored genesis is version 2) sends nothing:
 *    the identity fault (`bad_statement`), nothing stored, nothing kept, a non-zero exit.
 * 3. A version-3 genesis sends nothing: no step is needed, the account opens, nothing is kept, exit zero.
 * 4. A step already stored: served before the command sends one, it sends none; stored by another device while the
 *    command sends its own (`409 step_taken`), it sends no second one. Either way it opens the account with the stored
 *    step, keeps that step's hash, and exits zero.
 * 5. Any other answer to its step stops the command: nothing kept, the account not opened, a non-zero exit.
 * 6. Right after `upgrade-sign-in` in the same home (the order of release day: `upgrade-sign-in`, then
 *    `account identity-step`, then `account kit`), the command takes the step, and the kit is made after it.
 *
 * Exit codes: zero only for success. The lines come from `AccountIdentityStepSeam`, never from this file. Every run goes
 * through a listener that counts the requests to the step's route; what the server stores is read back from the account
 * keys it serves (`identityStep`, the specification's name). Change an assertion only with a written security review.
 */
class AccountIdentityStepTest {

    /**
     * PROVES: on the operator's own device the command sends exactly one step, the server stores a step that passes the
     * devices' checks, the account opens with it, and the device keeps its hash; exit zero.
     * RED TODAY: yes, at the exit code (no such command).
     */
    @Test fun theOperatorsDeviceSendsExactlyOneStep_aStepItsDevicesTake_opensWithIt_andKeepsItsHash() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            val genesis = t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            StepProxy(s).use { p ->
                s.advance(61_000)
                val r = t.command(t.w.op, op, p).exits(0, "the identity step on the operator's own device")
                assertEquals(1, p.steps.get(), "exactly one step sent")
                val step = assertNotNull(t.servedStep(userId), "the server stores the step and serves it with the account keys")
                t.assertTakenByItsDevices(step, userId, k, genesis)
                assertTrue((r.out + r.err).contains(Seam.taken(op)), r.out + r.err)
                assertEquals(t.hashOf(step), Seam.keptStepHash(t.w.op, s.origin, userId), "the device keeps H(step) beside its identity record")
            }
        }
    }

    /**
     * PROVES: on a device whose pinned card does not name the account (a member, its stored genesis version 2), the
     * command sends nothing, says the member's own line and never the identity fault's, stores and keeps nothing, and
     * exits non-zero.
     * RED TODAY: yes, at the member's line (no such command, so it is not said).
     */
    @Test fun aDeviceWhosePinnedCardDoesNotNameTheAccountSendsNothing() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val bob = "bob@example.com"
            val home = t.w.account(bob)
            val k = t.seedOf(home, bob)
            t.plantVersion2(bob, k)
            val userId = t.stored(bob).userId
            StepProxy(s).use { p ->
                s.advance(61_000)
                val r = t.command(home, bob, p)
                assertNotEquals(0, r.code, "a non-zero exit: ${r.out}${r.err}")
                assertTrue((r.out + r.err).contains(Seam.member(bob)), r.out + r.err)
                assertFalse((r.out + r.err).contains(Seam.fault("bad_statement")), "a member is never told the identity fault: ${r.out}${r.err}")
                assertEquals(0, p.steps.get(), "nothing sent to the step's route")
                t.assertNothingStoredOrKept(home, userId, "a device whose pinned card does not name the account")
            }
        }
    }

    /**
     * PROVES: for the operator's version-3 genesis the command sends nothing, says no step is needed, opens the account,
     * keeps nothing, and exits zero.
     * RED TODAY: yes, at the exit code (no such command).
     */
    @Test fun aVersion3GenesisSendsNothing_andTheAccountOpens() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val userId = t.stored(op).userId
            StepProxy(s).use { p ->
                s.advance(61_000)
                val r = t.command(t.w.op, op, p).exits(0, "a version-3 genesis needs no step")
                assertTrue((r.out + r.err).contains(Seam.notNeeded(op)), r.out + r.err)
                assertEquals(0, p.steps.get(), "nothing sent to the step's route")
                t.assertNothingStoredOrKept(t.w.op, userId, "a version-3 genesis")
            }
        }
    }

    /**
     * PROVES: a step another device of the account stored before the command runs is served to it: it sends none, opens
     * the account with the stored step, keeps that step's hash, and exits zero.
     * RED TODAY: yes, at the other device's step (no route: 404).
     */
    @Test fun aStepServedBeforeItSendsOne_noSecondStep_andItOpensWithTheServedStep() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            val genesis = t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            val earlier = t.honestStep(userId, k, genesis, s.now() - 60_000)
            val (status, body) = t.storeThroughTheRoute(userId, earlier)
            assertEquals(Seam.STORED, status, "another device of the account stores its step first: $body")
            StepProxy(s).use { p ->
                s.advance(61_000)
                val r = t.command(t.w.op, op, p).exits(0, "a step is already served")
                assertTrue((r.out + r.err).contains(Seam.alreadyTaken(op)), r.out + r.err)
                assertEquals(0, p.steps.get(), "no step sent: the keys served one")
                assertEquals(earlier, t.servedStep(userId), "the stored step is unchanged")
                assertEquals(t.hashOf(earlier), Seam.keptStepHash(t.w.op, s.origin, userId), "the device keeps the stored step's hash")
            }
        }
    }

    /**
     * PROVES: when another device stores its step while the command sends its own, the command's step is answered
     * `409 step_taken`; it sends no second step, opens the account with the stored step, keeps that step's hash, and
     * exits zero.
     * RED TODAY: yes, at the step count (no such command: nothing is sent).
     */
    @Test fun aStepStoredWhileItSendsItsOwnIsStepTaken_noSecondStep_andItOpensWithTheStoredStep() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            val genesis = t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            val other = t.honestStep(userId, k, genesis, s.now() - 60_000)
            StepProxy(s).use { p ->
                val raced = AtomicReference<Pair<Int, String>?>(null)
                val answered = AtomicReference<Pair<Int, String?>?>(null)
                p.onStep = { _, passOn ->
                    raced.set(t.storeThroughTheRoute(userId, other))
                    passOn().also { (status, bytes) ->
                        val code = runCatching { Json.parseToJsonElement(bytes.decodeToString()).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
                        answered.set(status to code)
                    }
                }
                s.advance(61_000)
                val r = t.command(t.w.op, op, p)
                assertEquals(1, p.steps.get(), "the command sent its one step, and no second one: ${r.out}${r.err}")
                assertEquals(Seam.STORED, raced.get()?.first, "the other device's step was stored first: ${raced.get()?.second}")
                assertEquals(409 to "step_taken", answered.get(), "the server answered the command's step")
                r.exits(0, "a step was stored while it sent its own")
                assertTrue((r.out + r.err).contains(Seam.alreadyTaken(op)), r.out + r.err)
                assertEquals(other, t.servedStep(userId), "the stored step is the other device's")
                assertEquals(t.hashOf(other), Seam.keptStepHash(t.w.op, s.origin, userId), "the device keeps the stored step's hash")
            }
        }
    }

    /**
     * PROVES: any other answer to the command's step (a refusal or a server error) stops it: it keeps nothing, does not
     * open the account with a step, and exits non-zero.
     * RED TODAY: yes, at the step count of the first answer (no such command: nothing is sent).
     */
    @Test fun anyOtherAnswerToItsStepStopsTheCommand_keepingNothing_andExitingNonZero() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            val answers = listOf(
                "400 bad_step" to (400 to """{"error":"bad_step","message":"refused"}"""),
                "403 not_operator" to (403 to """{"error":"not_operator","message":"refused"}"""),
                "403 operator_web_refused" to (403 to """{"error":"operator_web_refused","message":"refused"}"""),
                "502 with no body" to (502 to ""),
            )
            StepProxy(s).use { p ->
                for ((what, answer) in answers) {
                    p.steps.set(0)
                    p.onStep = { _, _ -> answer.first to answer.second.encodeToByteArray() }
                    s.advance(61_000)
                    val r = t.command(t.w.op, op, p)
                    assertTrue(p.steps.get() >= 1, "$what: the command sent its step: ${r.out}${r.err}")
                    assertNotEquals(0, r.code, "$what: a non-zero exit: ${r.out}${r.err}")
                    t.assertNotOpenedWithAStep(r, op, what)
                    t.assertNothingStoredOrKept(t.w.op, userId, what)
                }
            }
        }
    }

    /**
     * PROVES: in the order of release day, right after `upgrade-sign-in` in the same home, the command sends one step,
     * the server stores a step the devices take, the device keeps its hash, and `account kit` then makes the kit.
     * RED TODAY: yes, at the command's exit code (no such command); `upgrade-sign-in` moves the account today.
     */
    @Test fun rightAfterUpgradeSignInInTheSameHome_theCommandTakesTheStep_andTheKitIsMadeAfter() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            val genesis = t.plantVersion2(op, k)
            t.makeLegacy(op)
            val userId = t.stored(op).userId
            s.advance(61_000)
            t.w.run(t.w.op, "upgrade-sign-in", "--email", op, "--trust-card", t.w.card0).ok()
            StepProxy(s).use { p ->
                s.advance(61_000)
                t.command(t.w.op, op, p).exits(0, "the identity step right after upgrade-sign-in, in the same home")
                assertEquals(1, p.steps.get(), "exactly one step sent")
                val step = assertNotNull(t.servedStep(userId), "the server stores the step")
                t.assertTakenByItsDevices(step, userId, k, genesis)
                assertEquals(t.hashOf(step), Seam.keptStepHash(t.w.op, s.origin, userId), "the device keeps H(step)")
            }
            s.advance(61_000)
            t.w.run(t.w.op, "account", "kit", "--kit-out", File(t.w.tmp, "op-kit-after-step.txt").path).ok()
        }
    }
}
