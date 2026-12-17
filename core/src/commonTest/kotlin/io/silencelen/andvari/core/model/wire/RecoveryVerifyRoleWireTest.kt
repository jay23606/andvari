package io.silencelen.andvari.core.model.wire

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Spec 03 §12: the verify's answer ([RecoveryVerifyResponse]) carries the account's role, optional on the wire.
 * 1. The role is carried through a decode and an encode, as a server sends it and a client reads it.
 * 2. An answer without it (a server from before the field) decodes and encodes as before: no role is made up (a control).
 * 3. A client built before the field decodes the new answer unchanged: the unknown key is ignored (a control: such a
 *    client's classes never had the field, so this holds on a tree without it too).
 */
class RecoveryVerifyRoleWireTest {
    private val five = "\"recoveryTicket\":\"t\",\"userId\":\"11111111-1111-4111-8111-111111111111\",\"recoveryWrappedUvk\":\"rw\"," +
        "\"encryptedIdentitySeed\":\"eis\",\"identityPub\":\"ip\""

    /** The answer's class as a client built before the field has it. */
    @Serializable
    private data class BeforeTheField(
        val userId: String,
        val recoveryTicket: String,
        val recoveryWrappedUvk: String,
        val encryptedIdentitySeed: String,
        val identityPub: String,
    )

    private fun roundTrip(text: String): JsonObject = WireJson.json.parseToJsonElement(
        WireJson.json.encodeToString(RecoveryVerifyResponse.serializer(), WireJson.json.decodeFromString(RecoveryVerifyResponse.serializer(), text)),
    ).jsonObject

    @Test fun theRoleIsCarriedThroughADecodeAndAnEncode() {
        for (role in listOf("operator", "member")) {
            val back = roundTrip("{$five,\"role\":\"$role\"}")
            assertEquals(role, back["role"]?.jsonPrimitive?.content, "the role $role is carried: $back")
        }
    }

    @Test fun anAnswerWithoutTheRoleDecodesAndEncodesAsBefore_control() {
        val back = roundTrip("{$five}")
        assertFalse("role" in back, "no role is made up: $back")
        assertEquals(WireJson.json.parseToJsonElement("{$five}").jsonObject, back, "the five fields as they were")
    }

    @Test fun aClientBuiltBeforeTheFieldDecodesTheAnswerUnchanged_control() {
        // The legacy client's own reader (AndvariApi): unknown keys ignored.
        val legacy = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        for (role in listOf("operator", "member")) {
            val withRole = "{$five,\"role\":\"$role\"}"
            assertEquals(
                WireJson.json.decodeFromString(BeforeTheField.serializer(), "{$five}"), WireJson.json.decodeFromString(BeforeTheField.serializer(), withRole),
                "the wire classes of a client before the field",
            )
            assertEquals(
                legacy.decodeFromString(io.silencelen.andvari.core.model.RecoveryVerifyResponse.serializer(), "{$five}"),
                legacy.decodeFromString(io.silencelen.andvari.core.model.RecoveryVerifyResponse.serializer(), withRole),
                "the legacy client's class",
            )
        }
    }
}
