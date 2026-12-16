package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.CompositionLocalProvider
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's file saved from its detail, drawn as the vault's section draws it and pressed at its real Save a copy, over
 * the shared code's REAL engine and a test server that keeps files as they go up; the place a person picks in the
 * system's Save dialog is handed in ([LocalAttachmentSaveDialog]). The read, outside the grace, puts the ask to show on
 * show, and the file is written there only after a yes; a cancel or a lock while asking writes nothing.
 */
internal class FileSaveAskDrawnTest : RestoreTestKit() {
    /** [instance] with an item plane that keeps what is pushed, and files kept as they go up and served as kept. */
    private class FileServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val files = HashMap<String, ByteArray>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 4096L, 4096L, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.ATTACHMENT_UPLOAD) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val id = pathParams.getValue("attachmentId")
            files[id] = body.copyOf()
            val q = query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val sha = Bytes.toHexLower(createCryptoProvider().sha256(body))
            val meta = AttachmentMeta(id, q["itemId"].orEmpty(), q["vaultId"].orEmpty(), body.size.toLong(), sha, instance.now)
            return WireResult.Ok(decode(WireJson.json.encodeToString(AttachmentMeta.serializer(), meta)), 200)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> {
            if (route != WireRoute.ATTACHMENT_GET) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val kept = files[pathParams["attachmentId"]] ?: return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            return WireResult.Ok(kept.copyOf(), 200)
        }

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    /** The file's bytes: the place picked holds exactly these after a yes. */
    private val letter = "Dear bank, the letter in the file.".toByteArray()
    private val saveWord = UiText.ph(Placeholder.ATTACHMENT_SAVE).shown()

    /**
     * Alice signed up in a new folder over [FileServer], locked and opened again, with "Filed", a login with one file;
     * the vault's section drawn, the Save dialog answering with [dest].
     */
    private inner class Filed {
        val instance = FakeInstance(crypto)
        val server = FileServer(instance)
        val dir: File = newDir("file-save")
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        val m: TrustModel

        /** Where the person picks to save the file: a folder of its own, empty until a write. */
        val picked = File(dir, "picked").also { it.mkdirs() }
        val dest = File(picked, "letter.txt")
        lateinit var itemId: String
        lateinit var drawn: RestoreTestKit.Drawn

        init {
            home.consentWithdrawn = api::atRestConsentChanged
            m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
            m.start()
            m.onSnapshot(api.snapshot)
            runBlocking { signUp(api, instance) }
            m.onSnapshot(api.snapshot)
            api.lock()
            m.onSnapshot(api.snapshot)
            runBlocking { assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong)) }
            m.onSnapshot(api.snapshot)
            val c = assertNotNull(api.content)
            c.openAttachmentDraft(null)
            assertEquals(ActionResult.Ok, runBlocking { c.addAttachment("letter.txt", letter.copyOf()) })
            assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput("Filed", "me", "pw-filed", listOf("https://filed.test"), "", "", false), null) })
            c.closeAttachmentDraft()
            itemId = c.state.items.single { it.name == "Filed" }.itemId
            assertEquals(listOf("letter.txt"), assertNotNull(c.itemDetail(itemId)).attachments.map { it.name })
            m.onSnapshot(api.snapshot)
            drawn = RestoreTestKit.Drawn {
                CompositionLocalProvider(LocalAttachmentSaveDialog provides { _ -> FilePicker.SavePick.At(dest) }) { VaultItemsSection(m) }
            }
        }

        /** The item opened from the list and its Save a copy pressed: the read now waits on the ask. */
        fun saveAsked() {
            assertTrue(drawn.press("Filed"), "the item is listed: ${drawn.lines()}")
            assertTrue(drawn.press(saveWord), "the file's Save a copy is drawn: ${drawn.lines()}")
            assertTrue(until { api.snapshot.ask != null || dest.exists() }, "the press reached the read")
            val asked = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")
            assertEquals(SecretUse.SHOW, asked.use)
            assertEquals(itemId, asked.itemId)
            assertFalse(dest.exists(), "nothing is written before the yes")
        }

        /** Nothing was written into the place picked: no file there, nor anything beside it. */
        fun nothingWritten() {
            // The read ends on the answer's own thread; a short wait leaves room for any write that would follow it.
            Thread.sleep(300)
            drawn.lines()
            assertFalse(dest.exists(), "no file is written")
            assertEquals(emptyList(), picked.list().orEmpty().toList(), "nothing is written beside it")
        }
    }

    private fun <T> filed(body: Filed.() -> T): T {
        val f = Filed()
        try {
            return f.body()
        } finally {
            f.drawn.close()
        }
    }

    @Test
    fun theReadAsksFirstAndTheFileIsWrittenOnlyAfterAYes() = filed {
        saveAsked()
        m.answerAsk(strong.toCharArray())
        assertNull(api.snapshot.ask, "the yes ends the ask")
        assertTrue(until { dest.isFile && dest.length() == letter.size.toLong() }, "the file is written after the yes: ${drawn.lines()}")
        assertEquals(letter.toList(), dest.readBytes().toList())
    }

    @Test
    fun aCancelWritesNothing() = filed {
        saveAsked()
        m.cancelAsk()
        assertNull(api.snapshot.ask, "the cancel ends the ask")
        nothingWritten()
    }

    @Test
    fun aLockWhileAskingWritesNothing() = filed {
        saveAsked()
        api.lock()
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.ask, "the lock ends the ask")
        nothingWritten()
    }
}
