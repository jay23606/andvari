package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two values the working set keeps closed and that are opened only when a person uses them: a passkey's private key,
 * opened from the sealed login for one signature, and the earlier passwords a kept duplicate collects, opened when the
 * person asks for one. Neither is ever in the working set or the cache. Over the real content controller and item engine.
 */
class OpenedForOneUseTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val keyDer = "S0VZLUJZVEVTLU5PVC1QUklOVEVE"

    private fun record() = PasskeyRecord(
        credentialId = cred, rpId = "example.com", rpName = "Example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = keyDer, createdAt = 1_000L,
    )

    private fun heldTexts(r: ItemRig): List<String> =
        r.cache.allItems().map { it.doc.toString() } + r.engine.items().map { it.doc.toString() }

    @Test
    fun aSignature_isGivenTheRealPrivateKey_openedFromTheSealedLogin_whileTheWorkingSetKeepsNone() = runBlocking<Unit> {
        val r = ItemRig(keepClosed = true)
        val id = r.id()
        val row = r.itemRow(id, r.personal, r.personalKey, ItemDoc(type = "login", name = "Site", login = LoginData(username = "ana", password = "pw-1", uris = listOf("https://example.com"), passkey = record())), rev = 20)
        r.server.itemRows[id] = row
        r.server.queue.add(r.response(50L, items = listOf(row)))
        assertTrue(r.engine.sync() is ItemResult.Ok)
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        assertEquals(ActionResult.Ok, c.syncQuietly())

        assertEquals("", assertNotNull(r.engine.item(id)).doc.login?.passkey?.privateKey, "the working set keeps no private key")
        val signing = assertNotNull(c.passkeyForSigning(id, cred), "the login's passkey is handed to a signature")
        assertEquals(cred, signing.credentialId)
        assertEquals(keyDer, signing.privateKey, "the signature is given the real private key")
        assertTrue(r.cache.allItems().isNotEmpty(), "the cache holds the login")
        for (t in heldTexts(r)) assertFalse(keyDer in t, "nothing held keeps the private key: $t")
        for (i in r.engine.items()) assertTrue(ItemClosed.isClosed(i.doc), "the working set stays closed after the signature")
    }

    @Test
    fun keepingOneDuplicate_writesTheOthersPasswordToHistory_readOnlyWhenAskedFor() = runBlocking<Unit> {
        val r = ItemRig(keepClosed = true)
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        c.syncQuietly()
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Old", "me", "pw-old1", listOf("https://keep.test"), "", "", false), null))
        r.now += 60_000L
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("New", "me", "pw-new1", listOf("https://keep.test"), "", "", false), null))
        val newId = c.state.items.single { it.name == "New" }.itemId
        assertTrue(c.passwordHistory(newId).isEmpty(), "no history before the keep")

        c.openHealth()
        val cluster = assertNotNull(c.state.health).duplicates.single()
        assertFalse(cluster.exact, "two copies with different passwords are not exact duplicates")
        assertEquals(ActionResult.Ok, c.keepDuplicate(cluster.signature, newId))

        assertEquals(listOf("New"), c.state.items.map { it.name }, "the other copy went to the trash")
        assertEquals(1, c.passwordHistory(newId).size, "the other copy's password went into the history")
        assertEquals("pw-old1", c.previousPassword(newId, 0), "the earlier password opens when asked for")
        assertEquals(1, c.itemDetail(newId)?.previousPasswords, "the detail counts it")

        for (i in r.engine.items()) {
            assertTrue(ItemClosed.isClosed(i.doc), "${i.doc.name} is closed in the working set")
            assertTrue(i.doc.login?.passwordHistory.orEmpty().isEmpty(), "${i.doc.name} keeps no history in the working set")
        }
        for (i in r.cache.allItems()) assertTrue(i.doc.login?.passwordHistory.orEmpty().isEmpty(), "cache row ${i.doc.name} keeps no history")
        for (t in heldTexts(r)) {
            assertFalse("pw-old1" in t, "nothing held keeps the earlier password: $t")
            assertFalse("pw-new1" in t, "nothing held keeps the password: $t")
        }
    }
}
