package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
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
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A line that says a change was not saved counts as told only while the app draws it where it cannot be scrolled out
 * of view: the vault's list while it stands at its very top. Drawn through the app's own list and trash, with the
 * model counting the time.
 */
class NoticeCountsOnlyAtTheListsTopTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L
        var onPush: (() -> WireResult<Nothing>?)? = null

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    onPush?.let { hook -> onPush = null; hook()?.let { return it } }
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), alice, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun linesOf(c: VaultContent?): List<String> = c?.state?.lockCut.orEmpty().map {
        when (it.kind) {
            LockCutKind.CSV_IMPORT -> "import ${it.done}/${it.total}"
            LockCutKind.SAVE -> "save ${it.name}"
            else -> "${it.kind}"
        }
    }

    private fun csv(n: Int, prefix: String) = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..n) append("$prefix$i,https://$prefix$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    private val clock = LongArray(1)
    private val reports = ArrayList<Long>()

    private fun recording(api: DesktopAppApi): DesktopAppApi = object : DesktopAppApi by api {
        private var last: Pair<VaultContent, VaultContent>? = null
        override val content: VaultContent?
            get() {
                val raw = api.content ?: return null
                last?.let { if (it.first === raw) return it.second }
                val wrapped = object : VaultContent by raw {
                    override fun noticeShown(token: Long) {
                        reports += token
                        raw.noticeShown(token)
                    }
                }
                last = raw to wrapped
                return wrapped
            }
    }

    private fun model(api: DesktopAppApi): TrustModel =
        TrustModel(recording(api), CoroutineScope(Dispatchers.Unconfined), { clock[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    private fun TrustModel.seconds(n: Int) {
        repeat(n) {
            clock[0] += 1000
            tick()
        }
    }

    private fun computer(server: Server, transport: BearerTransport): EngineDesktopAppApi = EngineDesktopAppApi(
        AppEngine(
            TrustSeam.desktopPlatform(), "test", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = Files(), keepsAtRest = { false },
        ),
    )

    private class Computer(val model: TrustModel, val content: VaultContent, val token: Long)

    /** The vault open on a notice that says an import was cut short by a lock, its token known. */
    private fun withTheNoticeOnShow(course: suspend Computer.() -> Unit) = runBlocking<Unit> {
        val server = Server(FakeInstance(crypto))
        val transport = BearerTransport(mapOf(server.instance.origin to server))
        val api = computer(server, transport)
        try {
            api.start()
            val m = model(api)
            register(api)
            m.onSnapshot(api.snapshot)
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            val c0 = assertNotNull(m.content.value, "bed: the model holds the opening")
            assertEquals(ActionResult.Ok, c0.refresh())
            assertEquals(ActionResult.Ok, c0.importCsv(csv(201, "I")))
            server.onPush = { api.lock(); WireResult.NoAnswer(NoAnswerKind.TRANSPORT) }
            runCatching { c0.confirmImport() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: the lock cut the import")
            m.onSnapshot(api.snapshot)
            assertEquals(emptyList(), reports, "bed: nothing reported yet")
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong))
            m.onSnapshot(api.snapshot)
            assertEquals(listOf("import 200/201"), linesOf(m.content.value), "bed: told at the unlock")
            val c = assertNotNull(m.content.value)
            // A list state that is not attached makes a scroll wait for a layout that never comes: the case turns red.
            withTimeout(60_000) { Computer(m, c, assertNotNull(c.state.noticeToken)).course() }
        } finally {
            runCatching { api.close() }
        }
    }

    /** A window short enough that the list scrolls whatever its rows. */
    private fun listScene(m: TrustModel, c: VaultContent, list: LazyListState, drawnScrolled: ((Boolean) -> Unit)? = null) =
        ImageComposeScene(480, 240, Density(1f)) {
            // Tells, after each composition that is applied, whether that composition saw the list scrolled: the list's
            // own reads sit in the same composition, so its line has been drawn as told or not told by then.
            if (drawnScrolled != null) {
                val scrolled = list.canScrollBackward
                SideEffect { drawnScrolled(scrolled) }
            }
            MaterialTheme { VaultItemsList(m, c, c.state, header = {}, onNew = {}, onOpen = {}, listState = list) }
        }

    /**
     * The scene learns of a changed list state on its own time, so one frame after a scroll may still show the line as
     * before: frames are drawn until the scene has drawn the state as it now stands, each wait bounded.
     */
    private fun ImageComposeScene.renderUntil(what: String, drawn: () -> Boolean) {
        val giveUpAt = System.nanoTime() + 30_000_000_000L
        render()
        var frames = 0
        while (!drawn()) {
            assertTrue(frames++ < 20_000 && System.nanoTime() < giveUpAt, what)
            Thread.sleep(1)
            render()
        }
    }

    @Test fun aListScrolledByAnyAmountWithinTenSecondsNeverReportsAndBackAtTheTopReportsAfterItsOwnTenSeconds() = withTheNoticeOnShow {
        val list = LazyListState()
        var drawnScrolled = false
        val scene = listScene(model, content, list) { drawnScrolled = it }
        try {
            scene.render()
            model.seconds(6)
            list.scrollBy(1f)
            scene.renderUntil("bed: the list is drawn as scrolled") { drawnScrolled }
            assertTrue(list.canScrollBackward, "bed: scrolled by one pixel")
            model.seconds(30)
            assertEquals(emptyList(), reports, "scrolled at all: no report however long it stands")
            list.scrollToItem(0)
            scene.renderUntil("bed: the list is drawn at the top") { !drawnScrolled }
            assertTrue(!list.canScrollBackward, "bed: back at the top")
            model.seconds(9)
            assertEquals(emptyList(), reports, "the count starts anew at zero")
            model.seconds(2)
            assertEquals(listOf(token), reports, "reported after its own ten seconds")
            model.seconds(30)
            assertEquals(listOf(token), reports, "once")
        } finally {
            scene.close()
        }
    }

    @Test fun aListScrolledToItsLinesItemNeverReports() = withTheNoticeOnShow {
        val list = LazyListState()
        var drawnScrolled = false
        val scene = listScene(model, content, list) { drawnScrolled = it }
        try {
            scene.render()
            list.scrollToItem(2, 5)
            scene.renderUntil("bed: the list is drawn as scrolled") { drawnScrolled }
            val lines = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "lines" }
            assertNotNull(lines, "bed: the lines item is still laid out under the held search box")
            model.seconds(12)
            assertEquals(emptyList(), reports, "the lines item under the sticky header: no report")
        } finally {
            scene.close()
        }
    }

    @Test fun theListAtItsTopReportsAfterTenSecondsOnce() = withTheNoticeOnShow {
        val list = LazyListState()
        val scene = listScene(model, content, list)
        try {
            scene.render()
            model.seconds(9)
            assertEquals(emptyList(), reports, "under ten seconds: no report")
            model.seconds(2)
            assertEquals(listOf(token), reports, "reported at ten seconds")
            model.seconds(20)
            assertEquals(listOf(token), reports, "once")
        } finally {
            scene.close()
        }
    }

    @Test fun theTrashDrawsTheLineAndNeverReportsAndTheListAtItsTopReportsAfterTen() = withTheNoticeOnShow {
        val list = LazyListState()
        var onList by mutableStateOf(false)
        var listDrawn = false
        val scene = ImageComposeScene(480, 240, Density(1f)) {
            MaterialTheme {
                if (onList) {
                    VaultItemsList(model, content, content.state, header = {}, onNew = {}, onOpen = {}, listState = list)
                    SideEffect { listDrawn = true }
                }
                else Column(Modifier.fillMaxSize().verticalScroll(ScrollState(0))) { TrashView(model, content, content.state, emptyList()) }
            }
        }
        try {
            scene.render()
            model.seconds(40)
            assertEquals(emptyList(), reports, "the trash: no report after any time")
            onList = true
            // The scene learns of the changed state on its own time: frames are drawn until the list is on show, so the
            // count starts at that frame and not before it; a list that never comes ends the wait with a failure.
            val giveUpAt = System.nanoTime() + 30_000_000_000L
            scene.render()
            while (!listDrawn) {
                assertTrue(System.nanoTime() < giveUpAt, "bed: the list is drawn after the trash")
                Thread.yield()
                scene.render()
            }
            model.seconds(9)
            assertEquals(emptyList(), reports, "on the list the count starts at zero")
            model.seconds(2)
            assertEquals(listOf(token), reports, "reported after ten seconds on the list")
        } finally {
            scene.close()
        }
    }

    @Test fun aTrashScrolledOutOfViewInItsColumnNeverReports() = withTheNoticeOnShow {
        val scroll = ScrollState(0)
        val scene = ImageComposeScene(480, 300, Density(1f)) {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    TrashView(model, content, content.state, emptyList())
                    Spacer(Modifier.height(3000.dp))
                }
            }
        }
        try {
            scene.render()
            scroll.scrollTo(2000)
            scene.render()
            assertTrue(scroll.value >= 2000, "bed: scrolled 2000 px down, the line above the 300 px window")
            model.seconds(12)
            assertEquals(emptyList(), reports, "a line out of view for twelve seconds: no report")
        } finally {
            scene.close()
        }
    }

    /**
     * As built: the count breaks when the list leaves its top (the line stops being drawn as told, so the model's
     * showing ends), and it does not go on when the list is back: it starts from zero, whatever time stood before.
     */
    @Test fun aListLeftAndComingBackToItsTopCountsFromZeroAndNeverGoesOnFromBefore() = withTheNoticeOnShow {
        val list = LazyListState()
        var drawnScrolled = false
        val scene = listScene(model, content, list) { drawnScrolled = it }
        try {
            scene.render()
            model.seconds(9)
            list.scrollBy(1f)
            scene.renderUntil("bed: the list is drawn as scrolled") { drawnScrolled }
            assertTrue(list.canScrollBackward, "bed: scrolled away")
            model.seconds(5)
            assertEquals(emptyList(), reports, "away from the top: nothing counts, nothing is reported")
            list.scrollToItem(0)
            scene.renderUntil("bed: the list is drawn at the top") { !drawnScrolled }
            assertTrue(!list.canScrollBackward, "bed: back at the top")
            model.seconds(2)
            assertEquals(emptyList(), reports, "nine seconds before plus two now do not make ten")
            model.seconds(7)
            assertEquals(emptyList(), reports, "nine seconds since the return")
            model.seconds(2)
            assertEquals(listOf(token), reports, "reported ten seconds after the return")
        } finally {
            scene.close()
        }
    }

    /**
     * A state that comes back scrolled answers canScrollBackward false until its first measure, so the first frame
     * draws the line as told; the second frame draws it as not told and ends that showing before any time passed.
     */
    @Test fun aStateThatComesBackScrolledOntoTheLinesNeverReportsOnceTwoFramesAreDrawn() = withTheNoticeOnShow {
        val list = LazyListState(2, 5)
        var drawnScrolled = false
        val scene = listScene(model, content, list) { drawnScrolled = it }
        try {
            scene.render()
            scene.renderUntil("bed: the list is drawn as scrolled") { drawnScrolled }
            assertTrue(list.canScrollBackward, "bed: the state stands scrolled after its measure")
            val lines = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "lines" }
            assertNotNull(lines, "bed: the lines item is laid out")
            model.seconds(12)
            assertEquals(emptyList(), reports, "nothing counted from the first frame")
        } finally {
            scene.close()
        }
    }

    /**
     * As built, the rule is "the list stands at its very top" (canScrollBackward false), not "the line is in view": a
     * line whose item begins at the window's lower edge counts after ten seconds although the window shows none of its text.
     */
    @Test fun theListAtItsTopWithTheLinesItemAtTheWindowsLowerEdgeStillCountsAsBuilt() = withTheNoticeOnShow {
        val list = LazyListState()
        var headerDp by mutableStateOf(0)
        val scene = ImageComposeScene(480, 600, Density(1f)) {
            MaterialTheme {
                VaultItemsList(model, content, content.state, header = { Spacer(Modifier.height(headerDp.dp)) }, onNew = {}, onOpen = {}, listState = list)
            }
        }
        try {
            scene.render()
            val base = assertNotNull(list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "lines" }, "bed: the lines item at no header").offset
            headerDp = 580 - base
            scene.render()
            scene.render()
            val lines = assertNotNull(list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "lines" }, "bed: the lines item is laid out")
            assertTrue(!list.canScrollBackward, "bed: at the top")
            assertTrue(lines.offset >= 575, "bed: the lines item begins at the lower edge of the 600 px window (${lines.offset})")
            model.seconds(9)
            assertEquals(emptyList(), reports, "under ten seconds: no report")
            model.seconds(2)
            assertEquals(listOf(token), reports, "counted at the top although the line lies at the window's edge")
        } finally {
            scene.close()
        }
    }

    /**
     * As built, nothing in the screen knows what is drawn over the list: an opaque layer over the whole window leaves
     * the count running (the model says as much of a covering window), so the line counts after ten seconds.
     */
    @Test fun aLayerDrawnOverTheWholeListDoesNotStopTheCountAsBuilt() = withTheNoticeOnShow {
        val list = LazyListState()
        val scene = ImageComposeScene(480, 240, Density(1f)) {
            MaterialTheme {
                Box {
                    VaultItemsList(model, content, content.state, header = {}, onNew = {}, onOpen = {}, listState = list)
                    Box(Modifier.fillMaxSize().background(Color.Black))
                }
            }
        }
        try {
            scene.render()
            model.seconds(9)
            assertEquals(emptyList(), reports, "under ten seconds: no report")
            model.seconds(2)
            assertEquals(listOf(token), reports, "counted under the layer")
        } finally {
            scene.close()
        }
    }

    /** As built, a dialog opened over the list does not stop the count either. */
    @Test fun aDialogOpenOverTheListDoesNotStopTheCountAsBuilt() = withTheNoticeOnShow {
        val list = LazyListState()
        val scene = ImageComposeScene(480, 240, Density(1f)) {
            MaterialTheme {
                VaultItemsList(model, content, content.state, header = {}, onNew = {}, onOpen = {}, listState = list)
                AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text("x") })
            }
        }
        try {
            scene.render()
            model.seconds(9)
            assertEquals(emptyList(), reports, "under ten seconds: no report")
            model.seconds(2)
            assertEquals(listOf(token), reports, "counted under the dialog")
        } finally {
            scene.close()
        }
    }

    /** Where the app draws the line is a short list: no new place can tell the model without being named here. */
    @Test fun theLineTellsTheModelOnlyFromTheListAndNothingElseDrawsItTelling() {
        val src = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt").readText()
        val calls = Regex("""ContentSaid\(model, c, state[^)]*\)""").findAll(src).map { it.value }.toList()
        assertEquals(
            listOf(
                "ContentSaid(model, c, state, told = false)",
                "ContentSaid(model, c, state, told = !listState.canScrollBackward)",
                "ContentSaid(model, c, state, told = false)",
            ),
            calls,
            "the list tells only at its top; the new password's waiting save and the trash never",
        )
    }
}
