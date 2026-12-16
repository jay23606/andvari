package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.GuardedKey
import io.silencelen.andvari.core.client.onboard.KeyGuard
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.ALL
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.HEX
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.U
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.recoveryKeys
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.text
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Every write of the account state that the store makes (spec 03 §3) keeps a recovery record this build cannot read:
 * a write made for another reason, the write-back after a read, the sign-up's record write (a fill of a missing record).
 * Only a Save of a choice in Settings replaces it. A write the size rule cannot fit without dropping it is refused.
 */
class O1UnreadableRecoveryStoreTest {
    private val v = "22222222-2222-4222-8222-222222222222"
    private val w = "33333333-3333-4333-8333-333333333333"
    private val friend = "44444444-4444-4444-8444-444444444444"
    private val other = "55555555-5555-4555-8555-555555555555"
    private val dev = "66666666-6666-4666-8666-666666666666"
    private val ga = "c".repeat(64)
    private val hc = "d".repeat(64)
    private val he = "e".repeat(64)
    private val crypto = createCryptoProvider()
    private val uvk = crypto.randomBytes(32)

    private fun contactJson(id: String) =
        "{\"userId\":\"$id\",\"identityPub\":\"${"A".repeat(43)}\",\"label\":\"QWxpY2U\",\"method\":\"link\",\"verifiedAt\":5,\"compared\":true,\"madeOn\":\"$dev\"}"

    /** The four maps of the served copy: one contact, one vault record, one accepted record. */
    private val maps = "\"contacts\":{\"$friend\":${contactJson(friend)}},\"contactTombstones\":{}," +
        "\"vaults\":{\"$v\":{\"genesisHash\":\"$ga\",\"seq\":4,\"hash\":\"$hc\"}}," +
        "\"accepted\":{\"$v\":{\"owner\":\"$U\",\"addSeq\":1,\"at\":7,\"decision\":\"accept\"}}"

    private fun seal(t: String): String = Envelope.sealB64(crypto, uvk, t.encodeToByteArray(), Ad.accountState(U))
    private fun opened(sealed: String?): String = Envelope.openB64(crypto, uvk, sealed!!, Ad.accountState(U)).decodeToString()

    private fun device(server: Server, limits: AccountLimits = AccountLimits.DEFAULT) =
        StoredAccountState(U, GuardedKey(uvk.copyOf(), KeyGuard()), server, crypto, MemoryDeviceState(), limits = limits)

    /** A server holding the account's document with the recovery value [raw]. */
    private fun serving(raw: String?, seq: Long = 1, m: String = maps): Server = Server().also { it.sealed = seal(text(raw, seq = seq, maps = m)); it.cas = seq }

    private fun keepsOnServer(server: Server, raw: String, why: String) {
        val t = opened(server.sealed)
        assertTrue("\"recovery\":$raw" in t, "$why: the record as it came: $t")
        assertEquals(1, recoveryKeys(t), "$why: one recovery key")
    }

    private val reasons: List<Pair<String, (AccountDocument) -> AccountDocument>> = listOf(
        "a contact added" to { d: AccountDocument -> d.copy(contacts = d.contacts + (other to ContactRecord(other, "A".repeat(43), "QWxpY2U", verifiedAt = 9, compared = false, madeOn = dev))) },
        "a contact removed" to { d: AccountDocument -> AccountMerge.removeContact(d, friend, 100) },
        "a vault entry changed" to { d: AccountDocument -> d.copy(vaults = d.vaults + (v to d.vaults.getValue(v).copy(seq = 6, hash = he))) },
        "a vault entry added" to { d: AccountDocument -> d.copy(vaults = d.vaults + (w to VaultRecord(w, ga, 0, ga))) },
        "an accepted decision" to { d: AccountDocument -> d.copy(accepted = d.accepted + (w to AcceptedRecord(w, U, 1, 9, AcceptedRecord.DECLINE))) },
    )

    // ---- rule 1: every write made for another reason keeps it ----

    @Test fun everyWriteForAnotherReasonKeepsTheRecord() = runBlocking<Unit> {
        for ((name, raw) in ALL) for ((why, change) in reasons) {
            val server = serving(raw)
            assertIs<AccountStateWrite.Written>(device(server).update(change), "$name, $why")
            keepsOnServer(server, raw, "$name, $why")
        }
    }

    @Test fun aWriteMergedWithAServedCopyThatHoldsTheRecordKeepsIt() = runBlocking<Unit> {
        for ((name, raw) in ALL) {
            // This device wrote first, with no recovery record at all; then another device's copy holds the record.
            val server = Server()
            val a = device(server)
            assertIs<AccountStateWrite.Written>(a.update { it.copy(contacts = it.contacts + (other to ContactRecord(other, "A".repeat(43), "QWxpY2U", verifiedAt = 9, compared = false, madeOn = dev))) })
            server.sealed = seal(text(raw, seq = 5, maps = maps))
            server.cas += 1
            assertIs<AccountStateWrite.Written>(a.update { d -> d.copy(vaults = d.vaults + (w to VaultRecord(w, ga, 0, ga))) }, name)
            keepsOnServer(server, raw, "$name, merged with the served copy")
        }
    }

    @Test fun theWriteBackAfterAReadKeepsTheRecord() = runBlocking<Unit> {
        for ((name, raw) in ALL) {
            val server = serving(raw)
            val first = server.sealed
            val a = device(server)
            assertIs<AccountStateWrite.Written>(a.update { d -> d.copy(vaults = d.vaults + (v to d.vaults.getValue(v).copy(parted = 2))) })
            // The server serves the first copy again: the read gains the mark and writes the merged document back once.
            server.sealed = first
            server.puts = 0
            assertIs<AccountStateRead.Ok>(a.read(), name)
            assertEquals(1, server.puts, "$name: one write-back")
            keepsOnServer(server, raw, "$name, written back")
        }
    }

    // ---- rule 3: the sign-up's record write is a fill, and finds a record there ----

    @Test fun theSignUpRecordWriteLeavesTheRecordAndSendsNothing() = runBlocking<Unit> {
        for ((name, raw) in ALL) for (rec in listOf(RecoveryRecord("private", "none", 1_000), RecoveryRecord("operator", HEX, 1_000))) {
            val server = serving(raw)
            val before = server.sealed
            val wrote = device(server).update(O1UnreadableRecoverySeam.signUpRecordChange(rec))
            assertIs<AccountStateWrite.Unchanged>(wrote, "$name, ${rec.posture}: a record is there")
            assertEquals(0, server.puts, "$name, ${rec.posture}: nothing sent")
            assertEquals(before, server.sealed, "$name, ${rec.posture}")
        }
    }

    @Test fun theSignUpRecordWriteAfterAnotherWriteStillFindsTheRecord() = runBlocking<Unit> {
        for ((name, raw) in ALL) {
            val server = serving(raw)
            val a = device(server)
            assertIs<AccountStateWrite.Written>(a.update(reasons.first().second))
            server.puts = 0
            assertIs<AccountStateWrite.Unchanged>(a.update(O1UnreadableRecoverySeam.signUpRecordChange(RecoveryRecord("private", "none", 1_000))), name)
            assertEquals(0, server.puts, name)
            keepsOnServer(server, raw, name)
        }
    }

    // ---- rule 4: a Save of a choice in Settings replaces it ----

    @Test fun aChoiceInSettingsReplacesTheRecord() = runBlocking<Unit> {
        for ((name, raw) in ALL) for (rec in listOf(RecoveryRecord("private", "none", 1_000), RecoveryRecord("operator", HEX, 1_000))) {
            val server = serving(raw)
            val a = device(server)
            val wrote = assertIs<AccountStateWrite.Written>(a.update(O1UnreadableRecoverySeam.settingsChoiceChange(rec)), "$name, ${rec.posture}")
            assertEquals(rec.posture to rec.fp, wrote.document.recovery?.let { it.posture to it.fp }, "$name: the chosen record")
            val t = opened(server.sealed)
            assertFalse("\"recovery\":$raw" in t, "$name: replaced: $t")
            assertTrue("\"recovery\":{\"posture\":\"${rec.posture}\",\"fp\":\"${rec.fp}\"," in t, "$name: the choice written: $t")
            assertEquals(1, recoveryKeys(t), name)
        }
    }

    // ---- rule 6: a write that fits only without the record is refused ----

    @Test fun aWriteThatFitsOnlyWithoutTheRecordIsRefusedAndTheServedCopyKeepsIt() = runBlocking<Unit> {
        val big = "{\"posture\":\"org\",\"fp\":\"none\",\"at\":5,\"pad\":\"${"x".repeat(20_000)}\"}"
        val server = serving(big)
        val before = server.sealed
        val wrote = device(server, AccountLimits(sealedChars = 8_000)).update(reasons.first().second)
        assertEquals(AccountStateWrite.Refused(StoredAccountState.FULL), wrote)
        assertEquals(0, server.puts, "nothing sent")
        assertEquals(before, server.sealed)
    }

    private class Server : WireClient {
        override val origin = "https://h.example"
        var sealed: String? = null
        var cas = 0L
        var puts = 0
        override var stopped = false

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val enc = { WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, cas)) }
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> WireResult.Ok(decode(enc()), 200)
                WireRoute.ACCOUNT_STATE_PUT -> {
                    puts++
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    if (put.baseSeq != cas) return WireResult.Refused(409, WireError("stale_state", "m"))
                    sealed = put.sealedState
                    cas++
                    WireResult.Ok(decode(enc()), 200)
                }
                else -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
        }
    }
}
