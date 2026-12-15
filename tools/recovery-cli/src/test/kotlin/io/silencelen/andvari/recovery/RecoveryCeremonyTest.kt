package io.silencelen.andvari.recovery

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.IdentityCheck
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Proves the escrow ceremony end-to-end using the same :core primitives recovery-cli
 * uses (keygen → seal UVK → canary → open the escrow offline). What `assist` does with the
 * opened UVK is covered by AssistRotateTest; no temporary password exists (spec 04 §7).
 */
class RecoveryCeremonyTest {
    private val crypto = createCryptoProvider()

    @Test
    fun canaryMakeAndVerifyRoundTrip() {
        val seed = crypto.randomBytes(32)
        val kp = crypto.boxKeypairFromSeed(seed)
        val sealed = Escrow.sealCanary(crypto, kp.publicKey)
        // Verify from a freshly-reconstructed keypair (simulating typing the printed seed).
        val fromSheet = crypto.boxKeypairFromSeed(seed)
        Escrow.openCanary(crypto, fromSheet, sealed) // throws unless it is exactly the fixed canary
    }

    @Test
    fun escrowOpensOffline_toTheAccountsOwnUvk() {
        // The copy a client seals now (spec 04 §3: version 3, the hybrid seal to both keys of the sheet). Enrolment no
        // longer seals one (the old line refuses a recovery key), so the copy is sealed as the clients seal it.
        val recovery = randomSheet(crypto)
        val m = Member(crypto, recovery, "m@x.com")
        val sealed = Bytes.fromB64(m.sealed)

        // Unseal offline, bound to the named account, its anchor (its own account ID) and its identity file with the
        // account's stored genesis beside it.
        val (accountId, genesis) = accountIdAndGenesis(crypto, m.uvk.copyOf(), m.userId, m.download.encryptedIdentitySeed)
        val opened = Escrow.open(
            crypto, recovery.box, recovery.kem, sealed, m.userId, accountId.take(32),
            IdentityCheck(m.download.encryptedIdentitySeed, m.download.identityPub, genesis),
        )
        assertEquals(m.userId, opened.userId)
        assertContentEquals(m.uvk, opened.uvk, "the escrow opens to the account's own UVK")
    }

    @Test
    fun wrongSheetCannotRecover() {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val sealed = Escrow.sealCanary(crypto, recovery.publicKey)
        val wrong = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        assertFailsWith<Exception> { Escrow.openCanary(crypto, wrong, sealed) }
    }

    @Test
    fun noNetworkClassesOnClasspath() {
        // The offline guarantee (spec 04 §5): no HTTP client must be reachable.
        for (cls in listOf(
            "io.ktor.client.HttpClient",
            "java.net.http.HttpClient",
            "okhttp3.OkHttpClient",
        )) {
            // java.net.http is in the JDK, so only assert the 3rd-party HTTP stacks are absent.
            if (cls.startsWith("java.")) continue
            val present = runCatching { Class.forName(cls) }.isSuccess
            assertTrue(!present, "$cls must NOT be on the recovery-cli classpath (offline tool)")
        }
    }

    @Test
    fun theTemporaryPasswordCommandIsGone() {
        // Spec 04 §7: no temporary password at any point. The command, its bundle and its writer are deleted.
        val main = Class.forName("io.silencelen.andvari.recovery.MainKt")
        val names = main.declaredMethods.map { it.name }
        for (gone in listOf("recover", "recoveryBundle", "writeBundleOwnerOnly", "humanTempPassword")) {
            assertTrue(names.none { it == gone || it.startsWith("$gone\$") }, "$gone must not exist: $names")
        }
    }
}
