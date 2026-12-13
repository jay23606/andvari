package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.GenesisFields
import io.silencelen.andvari.core.trust.RecoveryKit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A kit written before its request, whose mark as not confirmed cannot be written afterwards (a full disk, a folder changed
 * since): the command still says what it says when the mark is written, the refusal and, where it is due, the line that the
 * kit may be the one in force. Never an unexpected error. The file stays as it was written, and is never deleted.
 */
class KitMarkWriteFailsTest {
    private val newPw: (String) -> String? = { when (it) { "ANDVARI_PASSWORD" -> Steps.PASSWORD; "ANDVARI_NEW_PASSWORD" -> "a brand new master password 77"; else -> null } }

    /** Runs [block] while every write of the mark fails as a full disk fails it. */
    private fun <T> withMarkWriteFailing(block: () -> T): T {
        val was = KitMark.write
        KitMark.write = { _, _ -> throw java.io.IOException("No space left on device") }
        try { return block() } finally { KitMark.write = was }
    }

    private fun assertNoWrapper(run: CliRun) {
        assertFalse(run.err.contains("unexpected error"), "no unexpected error: ${run.err}")
        assertFalse(run.err.contains("Exception"), "no class name: ${run.err}")
    }

    /**
     * The commit is taken by the server and answered with the known account under another key, which the device refuses:
     * with the mark failing, the refusal and the may-be-in-force line are both said, the exit is non-zero, and the kit is
     * kept, owner-only, as it was written.
     */
    @Test fun aRefusedAnswerWhoseMarkCannotBeWrittenStillSaysTheRefusalAndTheMayBeInForceLine() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "mark-fails@example.org"
                val a = w.account(me)
                val u = w.userId(me)
                val crypto = createCryptoProvider()
                val instanceId = s.setup["instanceId"]!!.toString().trim('"')
                val secret = RecoveryKit.parseQr(w.kit(me).readLines().map { it.trim() }.first { it.startsWith("andvari-kit:") })!!.secret
                var uvk: ByteArray? = null
                var committed = false
                p.answer = mapOf(
                    WireRoute.RECOVERY_SELF_VERIFY to { _, forward ->
                        val (status, body) = forward()
                        val o = Json.parseToJsonElement(String(body)).jsonObject
                        uvk = MemberRecovery.openUvk(crypto, secret, o["recoveryWrappedUvk"]!!.jsonPrimitive.content, u)
                        status to String(body)
                    },
                    WireRoute.RECOVERY_SELF_COMMIT to { _, forward ->
                        val (status, body) = forward()
                        assertEquals(200, status, "the server took the commit")
                        committed = true
                        val o = Json.parseToJsonElement(String(body)).jsonObject
                        val keys = o["accountKeys"]!!.jsonObject
                        val seed = crypto.randomBytes(32)
                        val q = crypto.boxKeypairFromSeed(seed).publicKey
                        val vault = keys["personalWrap"]!!.jsonObject["vaultId"]!!.jsonPrimitive.content
                        val genesis = AccountGenesis.sign(crypto, crypto.signKeypairFromSeed(seed), GenesisFields(u, Bytes.toB64(q),
                            AccountGenesis.kemKeyOf(crypto, AccountKem.fromIdentitySeed(crypto, seed).publicKey), instanceId, vault, s.now()))
                        val other = JsonObject(keys + mapOf(
                            "encryptedIdentitySeed" to JsonPrimitive(Bytes.toB64(Envelope.seal(crypto, uvk!!, seed, Ad.idkey(u)))),
                            "identityPub" to JsonPrimitive(Bytes.toB64(q)),
                            "genesis" to JsonPrimitive(Bytes.toB64(genesis)),
                        ))
                        status to JsonObject(o + ("accountKeys" to other)).toString()
                    },
                )
                val out = File(w.tmp, "mark-fails-kit")
                val r = withMarkWriteFailing {
                    w.run(a, "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", out.path, origin = null, env = newPw, dial = p.address)
                }
                p.answer = emptyMap()
                assertTrue(committed, "the commit reached the server")
                assertEquals(1, r.code, r.out + r.err)
                assertNoWrapper(r)
                assertTrue(r.err.contains("[$KEY_RECOVERY_KEY_REFUSED]: " + fill(RECOVERY_KEY_REFUSED_AFTER_COMMIT, s.origin, me)), "the refusal is said: ${r.err}")
                assertTrue(r.err.contains(fill(KIT_MAY_BE_IN_FORCE, out.path)), "the may-be-in-force line is said: ${r.err}")
                assertTrue(out.isFile, "the kit written before the commit is kept")
                assertEquals("rw-------", CliDiskRig.perms(out), "owner-only")
                assertNotEquals(KIT_NOT_IN_FORCE_MARK, out.readLines().first(), "the file stays as it was written (the mark could not be written)")
            }
        }
    }

    /**
     * The commit is refused by the server (a 400): the same run with the mark written (control) and with the mark failing
     * says the same refusal, and with the mark failing the kit is kept as it was written.
     */
    @Test fun aRefusalWhoseMarkCannotBeWrittenStillSaysTheRefusal() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "mark-fails-400@example.org"
                val a = w.account(me)
                p.answer = mapOf(WireRoute.RECOVERY_SELF_COMMIT to { _, _ -> 400 to """{"error":"bad_request","message":"refused"}""" })
                val control = File(w.tmp, "mark-fails-400-control-kit")
                val c = w.run(a, "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", control.path, origin = null, env = newPw, dial = p.address)
                assertNotEquals(0, c.code, c.out + c.err)
                assertEquals(KIT_NOT_IN_FORCE_MARK, control.readLines().first(), "control: the refused kit is marked")
                val refusal = c.err.lines().first { it.startsWith("andvari-cli") }

                val out = File(w.tmp, "mark-fails-400-kit")
                val r = withMarkWriteFailing {
                    w.run(a, "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", out.path, origin = null, env = newPw, dial = p.address)
                }
                p.answer = emptyMap()
                assertEquals(c.code, r.code, r.out + r.err)
                assertNoWrapper(r)
                assertTrue(r.err.contains(refusal), "the same refusal is said ($refusal): ${r.err}")
                assertTrue(out.isFile, "the kit written before the commit is kept")
                assertEquals("rw-------", CliDiskRig.perms(out), "owner-only")
                assertNotEquals(KIT_NOT_IN_FORCE_MARK, out.readLines().first(), "the file stays as it was written (the mark could not be written)")
            }
        }
    }
}
