package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What `account identity-step` keeps on the device, and what it does when the device's own record of the account's key
 * differs (spec 01 §5.7.1 step 2, §5.7.2 step 11). Built on the command tests' world ([IdentityStepWorld], [StepProxy]).
 */
class IdentityStepKeptRecordTest {

    /** After the first accepted step, the pair kept beside the step's hash is the pinned card's (operator, operatorSignKey), byte for byte. */
    @Test fun theKeptPairIsThePinnedCardsOperatorPair_byteForByte() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            StepProxy(s).use { p ->
                s.advance(61_000)
                t.command(t.w.op, op, p).exits(0, "the identity step on the operator's own device")
                assertEquals(1, p.steps.get(), "one step sent")
            }
            val state = CliRun.home(t.w.op).deviceState()
            val pin = Json.parseToJsonElement(assertNotNull(state.get("ovh.pin|${s.origin}"), "the pinned card")).jsonObject
            val pinOperator = pin["operator"]!!.jsonPrimitive.content
            val pinKey = Bytes.fromB64(pin["operatorSignKey"]!!.jsonPrimitive.content)
            assertEquals(userId, pinOperator, "the pinned card names the account as operator")
            assertContentEquals(t.card0OperatorKey(), pinKey, "the pinned card's operatorSignKey is the stored card 0's")
            val records = Host.keptStepRecords(s.origin, userId)
            val pairRecord = "${Host.CLI_IDENTITY_STEP_KEY}${s.origin}|$pinOperator"
            assertTrue(pairRecord in records, "the kept pair is kept under the operator's id: $records")
            val keptKey = Bytes.fromB64(assertNotNull(state.get(pairRecord), "the kept pair's key"))
            assertContentEquals(pinKey, keptKey, "the kept pair's key is the pinned card's operatorSignKey, byte for byte")
            assertNotNull(Host.keptStepHashIn(records.associateWith { state.get(it)!! }, s.origin, userId), "the step's hash is kept beside it")
        }
    }

    /**
     * A device whose own record of the account's identity key differs from the key the master password opens: the
     * identity fault `self_identity_mismatch`, nothing sent to the step's route, nothing kept, and the session the
     * command's sign-in opened is ended at the server.
     */
    @Test fun aDeviceWhoseIdentityRecordDiffersSendsNoStep_keepsNothing_andEndsTheSession() {
        TestServer().use { s ->
            val t = IdentityStepWorld(s)
            val op = t.opEmail
            val k = t.seedOf(t.w.op, op)
            t.plantVersion2(op, k)
            val userId = t.stored(op).userId
            val other = t.crypto.boxKeypairFromSeed(ByteArray(32) { 7 }).let { it.privateKey.fill(0); it.publicKey }
            assertNotEquals(k.identityKey, Bytes.toB64(other))
            CliRun.home(t.w.op).deviceState().set("${Host.CLI_IDENTITY}${s.origin}|$userId", Bytes.toB64(other))
            fun sessions(where: String) = s.services.db.read { c -> c.queryOne("SELECT COUNT(*) FROM sessions WHERE userId=?$where", userId) { it.getInt(1) } }!!
            val allBefore = sessions("")
            StepProxy(s).use { p ->
                s.advance(61_000)
                val r = t.command(t.w.op, op, p)
                assertNotEquals(0, r.code, "a non-zero exit: ${r.out}${r.err}")
                assertTrue((r.out + r.err).contains(AccountIdentityStepSeam.fault("self_identity_mismatch")), r.out + r.err)
                assertEquals(0, p.steps.get(), "nothing sent to the step's route")
                assertEquals(allBefore + 1, sessions(""), "the command's sign-in opened one session")
                assertEquals(0, sessions(" AND revokedAt IS NULL"), "and that session was ended at the server")
                t.assertNothingStoredOrKept(t.w.op, userId, "a device whose identity record differs")
            }
        }
    }
}
