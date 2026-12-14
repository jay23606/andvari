package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.DeviceInfo
import io.silencelen.andvari.core.model.MemberRecoveryBlock
import io.silencelen.andvari.core.model.PersonalVaultUpload
import io.silencelen.andvari.core.model.RecoveryCommitRequest
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.AccountDeleteRequest
import io.silencelen.andvari.core.model.LoginRequest
import io.silencelen.andvari.core.model.PasswordChangeRequest
import io.silencelen.andvari.core.model.PersonalWrapPut
import io.silencelen.andvari.core.model.RecoverySelfSetupRequest
import io.silencelen.andvari.core.model.RecoveryUpload
import io.silencelen.andvari.core.model.RecoveryVerifyRequest
import io.silencelen.andvari.core.model.TotpSetupRequest
import io.silencelen.andvari.core.model.wire.AccountDisableRequest
import io.silencelen.andvari.core.model.wire.AccountRecoveryPut
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AdminPolicy
import io.silencelen.andvari.core.model.wire.AdminPolicyPut
import io.silencelen.andvari.core.model.wire.AdminSignupPolicy
import io.silencelen.andvari.core.model.wire.DeviceLinkPickupRequest
import io.silencelen.andvari.core.model.wire.InstanceCardPut
import io.silencelen.andvari.core.model.wire.InstanceRotationPut
import io.silencelen.andvari.core.model.wire.NewDevice
import io.silencelen.andvari.core.model.wire.OperatorDeleteRequest
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.model.wire.PickupDevice
import io.silencelen.andvari.core.model.wire.Quota
import io.silencelen.andvari.core.model.wire.QuotaPut
import io.silencelen.andvari.core.model.wire.ReauthRequest
import io.silencelen.andvari.core.model.wire.RecoveryChoice
import io.silencelen.andvari.core.model.wire.RecoveryFulfilRequest
import io.silencelen.andvari.core.model.wire.RecoveryPosture
import io.silencelen.andvari.core.model.wire.RecoveryRequestCommit
import io.silencelen.andvari.core.model.wire.RegisterAuth
import io.silencelen.andvari.core.model.wire.RequireLinkPut
import io.silencelen.andvari.core.model.wire.TotpDisableRequest
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WirePlatform
import io.silencelen.andvari.core.model.wire.AccountDeleteRequest as WAccountDeleteRequest
import io.silencelen.andvari.core.model.wire.LoginRequest as WLoginRequest
import io.silencelen.andvari.core.model.wire.MemberRecoveryBlock as WMemberRecoveryBlock
import io.silencelen.andvari.core.model.wire.PasswordChangeRequest as WPasswordChangeRequest
import io.silencelen.andvari.core.model.wire.PersonalVaultUpload as WPersonalVaultUpload
import io.silencelen.andvari.core.model.wire.RecoveryCommitRequest as WRecoveryCommitRequest
import io.silencelen.andvari.core.model.wire.RecoverySelfSetupRequest as WRecoverySelfSetupRequest
import io.silencelen.andvari.core.model.wire.RecoveryVerifyRequest as WRecoveryVerifyRequest
import io.silencelen.andvari.core.model.wire.RegisterRequest as WRegisterRequest
import io.silencelen.andvari.core.model.wire.TotpSetupRequest as WTotpSetupRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The server refuses a body that NAMES an old sign-in field, even with a JSON null value. The client
 * encodes defaults, so an unset old field must be left out of the body, never sent as null. These
 * cases send the real requests through the client and read every key of the bytes it put on the wire.
 */
class OldSignInFieldsOmittedTest {

    private val family = setOf("authKey", "newAuthKey", "recoveryAuthKey", "currentAuthKey", "tempAuthKey")

    private fun keysOf(e: JsonElement, into: MutableSet<String>) {
        when (e) {
            is JsonObject -> e.forEach { (k, v) -> into += k; keysOf(v, into) }
            is JsonArray -> e.forEach { keysOf(it, into) }
            else -> Unit
        }
    }

    private fun captured(send: suspend (AndvariApi) -> Unit): List<String> {
        val bodies = mutableListOf<String>()
        val engine = MockEngine { request ->
            bodies += request.body.toByteArray().decodeToString()
            respond("""{"error":"bad_request","message":"x"}""", HttpStatusCode.BadRequest,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val api = AndvariApi("http://fake", HttpClient(engine))
        runBlocking { assertFailsWith<ApiException> { send(api) } }
        api.close()
        return bodies
    }

    private fun assertNoFamilyKey(bodies: List<String>) {
        assertEquals(1, bodies.size, "exactly one request was sent")
        val keys = mutableSetOf<String>()
        keysOf(Json.parseToJsonElement(bodies.single()), keys)
        assertTrue(keys.isNotEmpty(), "the body was read")
        assertTrue((keys intersect family).isEmpty(), "no old sign-in key in the body: $keys")
    }

    @Test
    fun registerBodyNamesNoOldSignInKey() {
        val req = RegisterRequest(
            inviteToken = "inv-1",
            userId = "00000000-0000-4000-8000-000000000001",
            email = "a@example.com",
            displayName = "A",
            kdfSalt = "c2FsdA",
            kdfParams = KdfParams(),
            wrappedUvk = "d3JhcA",
            identityPub = "aWQ",
            encryptedIdentitySeed = "c2VlZA",
            memberRecovery = MemberRecoveryBlock(recoveryWrappedUvk = "cmVj", recoverySignPub = "cHVi"),
            personalVault = PersonalVaultUpload("00000000-0000-4000-8000-000000000002", "d2s", "bWV0YQ"),
            device = DeviceInfo("android", "phone"),
            authPub = "YXV0aA",
        )
        val bodies = captured { it.register(req) }
        assertNoFamilyKey(bodies)
        assertTrue(bodies.single().contains("\"authPub\""), "the signing form is what goes out")
        assertTrue(bodies.single().contains("\"recoverySignPub\""), "the kit block goes out in the signing form")
    }

    @Test
    fun recoveryCommitBodyNamesNoOldSignInKey() {
        val req = RecoveryCommitRequest(
            recoveryTicket = "t-1",
            newKdfSalt = "c2FsdA",
            newKdfParams = KdfParams(),
            newWrappedUvk = "d3JhcA",
            newAuthPub = "YXV0aA",
        )
        val bodies = captured { it.recoverySelfCommit(req) }
        assertNoFamilyKey(bodies)
        assertTrue(bodies.single().contains("\"newAuthPub\""), "the new sign-in key goes out in the signing form")
    }

    /** The client encoder that writes every default, and the shared wire encoder that leaves defaults out. */
    private val encoders = listOf(
        "defaults written" to Json { ignoreUnknownKeys = true; encodeDefaults = true },
        "shared wire" to WireJson.json,
    )

    @Suppress("UNCHECKED_CAST")
    private fun encode(json: Json, case: FamilyCase): String =
        json.encodeToString(case.serializer as KSerializer<Any>, case.build())

    private fun familyElements(s: KSerializer<*>): List<Int> =
        (0 until s.descriptor.elementsCount).filter { s.descriptor.getElementName(it) in family }

    @Test
    fun everyRequestTypeWithAnOldSignInFieldLeavesItOutWhenUnset() {
        val leaks = mutableListOf<String>()
        for (case in OMITTED) for ((label, json) in encoders) {
            val text = encode(json, case)
            val keys = mutableSetOf<String>()
            keysOf(Json.parseToJsonElement(text), keys)
            if ((keys intersect family).isNotEmpty()) leaks += "${case.serializer.descriptor.serialName} ($label): $text"
        }
        assertTrue(leaks.isEmpty(), "an unset old sign-in field is named in the bytes:\n" + leaks.joinToString("\n"))
    }

    @Test
    fun everyListedTypeCarriesAFieldOfTheFamily() {
        for (case in OMITTED + KEY_REQUIRED) {
            assertTrue(familyElements(case.serializer).isNotEmpty(), "${case.serializer.descriptor.serialName} holds a field of the family")
        }
        assertEquals(LISTED_NAMES.size, (OMITTED + KEY_REQUIRED).size, "each type is listed once")
    }

    @Test
    fun theTypesThatCannotBeBuiltWithoutTheKeyRequireIt() {
        for (case in KEY_REQUIRED) {
            val d = case.serializer.descriptor
            assertTrue(familyElements(case.serializer).any { !d.isElementOptional(it) },
                "${d.serialName}: the old key is required here, so the type belongs in the list of types that leave it out once it is optional")
        }
        for (case in OMITTED) {
            val d = case.serializer.descriptor
            assertTrue(familyElements(case.serializer).all { d.isElementOptional(it) }, "${d.serialName}: every old field can be left unset")
        }
    }

    class FamilyCase(val serializer: KSerializer<*>, val build: () -> Any)

    companion object {
        private const val U1 = "0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e"
        private val B32 = "A".repeat(43)
        private val KDF = KdfParams()
        private fun device() = NewDevice(WirePlatform.IOS, "phone", B32)

        /** Every request type with an old sign-in field that a client may build: a minimal build of each sends none. */
        val OMITTED: List<FamilyCase> = listOf(
            FamilyCase(MemberRecoveryBlock.serializer()) { MemberRecoveryBlock(recoveryWrappedUvk = "rw") },
            FamilyCase(RegisterRequest.serializer()) {
                RegisterRequest(inviteToken = "inv-1", userId = U1, email = "a@example.com", displayName = "A", kdfSalt = "salt",
                    kdfParams = KDF, wrappedUvk = "wuvk", identityPub = B32, encryptedIdentitySeed = "eis",
                    personalVault = PersonalVaultUpload(U1, "wvk", "meta"), device = DeviceInfo("android", "phone"))
            },
            FamilyCase(LoginRequest.serializer()) { LoginRequest(email = "a@example.com", device = DeviceInfo("android", "phone")) },
            FamilyCase(PersonalWrapPut.serializer()) { PersonalWrapPut(vaultId = U1, wrappedVk = "wvk") },
            FamilyCase(RecoveryCommitRequest.serializer()) {
                RecoveryCommitRequest(recoveryTicket = "t-1", newKdfSalt = "salt", newKdfParams = KDF, newWrappedUvk = "wuvk")
            },
            FamilyCase(RecoverySelfSetupRequest.serializer()) { RecoverySelfSetupRequest(memberRecovery = MemberRecoveryBlock(recoveryWrappedUvk = "rw")) },
            FamilyCase(TotpSetupRequest.serializer()) { TotpSetupRequest() },
            FamilyCase(AccountDeleteRequest.serializer()) { AccountDeleteRequest(confirmEmail = "a@example.com") },
            FamilyCase(WPasswordChangeRequest.serializer()) { WPasswordChangeRequest(newKdfSalt = "salt", newKdfParams = KDF, newWrappedUvk = "wuvk") },
            FamilyCase(AccountRecoveryPut.serializer()) { AccountRecoveryPut(posture = RecoveryPosture.PRIVATE, accountState = AccountStatePut("env", 2)) },
            FamilyCase(RequireLinkPut.serializer()) { RequireLinkPut(enabled = true) },
            FamilyCase(WAccountDeleteRequest.serializer()) { WAccountDeleteRequest(confirmEmail = "a@example.com", leaves = emptyList()) },
            FamilyCase(WRecoveryVerifyRequest.serializer()) { WRecoveryVerifyRequest(email = "a@example.com") },
            FamilyCase(WRecoveryCommitRequest.serializer()) {
                WRecoveryCommitRequest(recoveryTicket = "t-1", newKdfSalt = "salt", newKdfParams = KDF, newWrappedUvk = "wuvk", device = device())
            },
            FamilyCase(WRecoverySelfSetupRequest.serializer()) { WRecoverySelfSetupRequest() },
            FamilyCase(InstanceCardPut.serializer()) { InstanceCardPut(card = "card") },
            FamilyCase(InstanceRotationPut.serializer()) { InstanceRotationPut(statement = "st") },
            FamilyCase(WRegisterRequest.serializer()) {
                WRegisterRequest(auth = RegisterAuth.Ticket(B32), email = "a@example.com", displayName = "A", userId = U1, kdfSalt = "salt",
                    kdfParams = KDF, wrappedUvk = "wuvk", identityPub = B32, encryptedIdentitySeed = "eis", genesis = "gen",
                    personalVault = WPersonalVaultUpload(U1, "wvk", "meta"), personalWrap = PersonalWrap(U1, "wvk"),
                    recovery = RecoveryChoice(RecoveryPosture.PRIVATE), ageConfirmed = true, device = device())
            },
            FamilyCase(WMemberRecoveryBlock.serializer()) { WMemberRecoveryBlock(recoveryWrappedUvk = "rw") },
            FamilyCase(WTotpSetupRequest.serializer()) { WTotpSetupRequest() },
            FamilyCase(TotpDisableRequest.serializer()) { TotpDisableRequest(code = "123456") },
            FamilyCase(ReauthRequest.serializer()) { ReauthRequest() },
            FamilyCase(DeviceLinkPickupRequest.serializer()) { DeviceLinkPickupRequest(proof = B32, device = PickupDevice(B32)) },
            FamilyCase(RecoveryRequestCommit.serializer()) {
                RecoveryRequestCommit(pollSecret = B32, newKdfSalt = "salt", newKdfParams = KDF, newWrappedUvk = "wuvk", device = device())
            },
            FamilyCase(AccountDisableRequest.serializer()) { AccountDisableRequest(reason = "r") },
            FamilyCase(OperatorDeleteRequest.serializer()) { OperatorDeleteRequest() },
            FamilyCase(QuotaPut.serializer()) { QuotaPut(null, null, null, null) },
            FamilyCase(AdminPolicyPut.serializer()) {
                AdminPolicyPut.of(AdminPolicy(mapOf("ios" to "1.0.0"), KDF, 300, 30, true, 3600, 30, 1, 2, Quota(1, 2, 3, 4), AdminSignupPolicy(null, 100)))
            },
            FamilyCase(RecoveryFulfilRequest.serializer()) { RecoveryFulfilRequest(sealed = "s") },
        )

        /**
         * The types of the shared code that cannot be built without the old key. No client builds one (the source guard
         * holds that). The command-line tool's one upgrade request is its own type, kept in that tool alone.
         */
        val KEY_REQUIRED: List<FamilyCase> = listOf(
            FamilyCase(PasswordChangeRequest.serializer()) { error("never built") },
            FamilyCase(RecoveryVerifyRequest.serializer()) { error("never built") },
            FamilyCase(RecoveryUpload.serializer()) { error("never built") },
            FamilyCase(WLoginRequest.serializer()) { error("never built") },
        )

        /** The names the source scan compares with every declared type that holds a field of the family. */
        val LISTED_NAMES: Set<String> = (OMITTED + KEY_REQUIRED).map { it.serializer.descriptor.serialName }.toSet()
    }
}
