package io.silencelen.andvari.app.trust

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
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
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's file saved from its detail, drawn as the vault's section draws it and pressed at its real Save a copy, over
 * the shared code's REAL implementation ([EngineAppApi] over [AppEngine]) and a test server that keeps files as they go
 * up. The system's picker makes its new, empty document before the file is read; the read, outside the grace, puts the
 * ask to show on show, and the document is opened for writing, and written, only after a yes. A cancel or a lock while
 * asking opens nothing for writing, and the empty document the picker made goes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FileSaveAskDrawnTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing (the top bar's name) a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /**
     * The documents a picker's provider keeps: one file each under [dir], opened as the content resolver asks, and
     * removed by the documents call a removal sends. Every mode a document was opened in is kept, in order.
     */
    class TestDocuments : ContentProvider() {
        var dir: File? = null
        val modes = ArrayList<String>()

        private fun fileOf(uri: Uri): File = File(checkNotNull(dir), checkNotNull(uri.lastPathSegment))

        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            val f = fileOf(uri)
            if (!f.exists()) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "android:deleteDocument") return null
            @Suppress("DEPRECATION")
            val uri = checkNotNull(extras?.getParcelable<Uri>("uri"))
            if (!fileOf(uri).delete()) throw FileNotFoundException(uri.toString())
            return Bundle()
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    /** The system's picker as the screen meets it: each launch is kept, and answered with a new, empty document. */
    private class Picker(private val dir: File) : ActivityResultRegistryOwner {
        val asked = ArrayList<Any?>()
        var made: File? = null

        override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked += input
                val f = File(dir, "picked-" + asked.size)
                check(f.createNewFile())
                made = f
                val uri = Uri.parse("content://$AUTHORITY/" + f.name)
                // The picker answers once it has closed: on the main thread's next turn.
                Handler(Looper.getMainLooper()).post { dispatchResult(requestCode, uri) }
            }
        }
    }

    /** Cache files in memory that answer as durable (the copy is "at rest"), as the phone's database files are. */
    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    /** The content's kept records, in memory by name, as the phone's files are. */
    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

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
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = null)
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

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    /** The file's bytes: the document holds exactly these after a yes. */
    private val letter = "Dear bank, the letter in the file.".toByteArray()
    private val saveWord = UiText.ph(Placeholder.ATTACHMENT_SAVE).shown()

    private val engines = ArrayList<EngineAppApi>()
    private val windows = mutableListOf<ActivityController<ComponentActivity>>()

    /** Each window is closed and each engine shut before the test ends; no excursion stays armed for the next test. */
    @After
    fun closeEverything() {
        windows.forEach { it.pause().stop().destroy() }
        idle()
        engines.forEach { runCatching { it.close() } }
        ExternalExcursion.clear()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Turns the main thread until [what] holds, at most ten seconds: the shared code's work may end on its own threads. */
    private fun until(what: () -> Boolean): Boolean {
        val end = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < end) {
            idle()
            if (what()) return true
            Thread.sleep(10)
        }
        idle()
        return what()
    }

    private inner class World {
        val instance = FakeInstance(crypto)
        val server = FileServer(instance)
        val dir: File = java.nio.file.Files.createTempDirectory("andvari-picked").toFile()
        val docs: TestDocuments = Robolectric.setupContentProvider(TestDocuments::class.java, AUTHORITY).also { it.dir = dir }
        val picker = Picker(dir)
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = CacheFiles(), keepsAtRest = { true },
                contentStores = ContentStores(crypto, Records(), AndroidSaveQueue(File(java.nio.file.Files.createTempDirectory("andvari-file-saves").toFile(), "save-queue"))),
            ),
        ).also { engines += it }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        lateinit var activity: ComponentActivity
        lateinit var itemId: String

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "on ${api.snapshot.entry}")

        fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the intent ended without a result: ${m.wentWrong.value?.text}")
        }

        fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        val content: VaultContent get() = assertNotNull(api.content)

        /** A new account through the first screens, its kit typed back, then locked and opened again: the vault is open. */
        fun register() {
            step { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") })
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) })
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), alice, true) })
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") })
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) })
            val reveal = at<EntryScreen.Kit>().kit
            val doc = assertNotNull(api.kit.kitDocument(reveal))
            step { kit.proceedToConfirm(reveal) }
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            lockNow()
            assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked), strong) })
        }

        fun lockNow() {
            step { lock() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        }

        /** "Filed", a login with one file, saved through the editor's draft and sent up. */
        fun filed() {
            content.openAttachmentDraft(null)
            assertEquals(ActionResult.Ok, runBlocking { content.addAttachment("letter.txt", letter.copyOf()) })
            assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Filed", "me", "pw-filed", listOf("https://filed.test"), "", "", false), null) })
            itemId = content.state.items.single { it.name == "Filed" }.itemId
            assertEquals(listOf("letter.txt"), assertNotNull(content.itemDetail(itemId)).attachments.map { it.name })
            m.onSnapshot(api.snapshot)
        }

        /** The item's detail as the vault's section draws it, with the picker this test answers. */
        fun draw() {
            val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            windows += drawn
            activity = drawn.get()
            activity.setContent {
                CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalActivityResultRegistryOwner provides picker) {
                    MaterialTheme {
                        CompositionLocalProvider(LocalFirstVaultView provides FirstVaultView(open = itemId)) {
                            VaultItemsSection(m, header = {}, go = {})
                        }
                    }
                }
            }
            idle()
        }

        private fun rootOf(v: View): ViewRootForTest? {
            if (v is ViewRootForTest) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
            return null
        }

        fun nodes(): List<SemanticsNode> {
            idle()
            val root = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")
            return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        }

        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

        /** Presses what draws [text], as a tap on it does (its nearest node that takes a tap); false when none does. */
        fun press(text: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { idle() }
                n = n.parent
            }
            return false
        }

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

        /** The modes the picked document was opened in for writing. */
        fun writes(): List<String> = docs.modes.filter { 'w' in it }

        /** Save a copy pressed and the picker answered with its new document: the read now waits on the ask. */
        fun saveAsked(): File {
            assertTrue(press(saveWord), "the file's Save a copy is drawn: ${texts()}")
            assertEquals(listOf<Any?>("letter.txt"), picker.asked, "the picker opens once, with the file's name")
            val made = assertNotNull(picker.made, "the picker made its document")
            until { api.snapshot.ask != null || writes().isNotEmpty() }
            val asked = asking()
            assertEquals(SecretUse.SHOW, asked.use)
            assertEquals(itemId, asked.itemId)
            assertEquals(emptyList(), writes(), "nothing is opened for writing before the yes")
            assertEquals(0L, made.length(), "the document holds nothing before the yes")
            return made
        }
    }

    private fun world(): World = World().apply {
        register()
        filed()
        draw()
    }

    @Test
    fun theReadAsksFirstAndTheFileIsWrittenOnlyAfterAYes() {
        val w = world()
        val made = w.saveAsked()
        w.m.answerAsk(strong.toCharArray())
        assertNull(w.api.snapshot.ask, "the yes ends the ask")
        assertTrue(until { made.length() == letter.size.toLong() }, "the file is written after the yes: ${made.length()} bytes, ${w.texts()}")
        assertEquals(letter.toList(), made.readBytes().toList())
        assertTrue(w.writes().isNotEmpty(), "opened for writing after the yes")
    }

    @Test
    fun aCancelOpensNothingAndThePickersEmptyDocumentGoes() {
        val w = world()
        val made = w.saveAsked()
        w.m.cancelAsk()
        assertNull(w.api.snapshot.ask, "the cancel ends the ask")
        assertTrue(until { !made.exists() }, "the picker's empty document goes: ${w.docs.modes}")
        assertEquals(emptyList(), w.writes(), "nothing is opened for writing")
    }

    @Test
    fun aLockWhileAskingOpensNothingAndThePickersEmptyDocumentGoes() {
        val w = world()
        val made = w.saveAsked()
        w.lockNow()
        idle()
        assertNull(w.api.snapshot.ask, "the lock ends the ask")
        assertTrue(until { !made.exists() }, "the picker's empty document goes: ${w.docs.modes}")
        assertEquals(emptyList(), w.writes(), "nothing is opened for writing")
    }

    private companion object {
        const val AUTHORITY = "io.silencelen.andvari.test.documents"
    }
}
