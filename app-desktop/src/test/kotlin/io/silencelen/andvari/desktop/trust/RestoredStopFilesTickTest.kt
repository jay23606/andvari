package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What is so, over the shared code's real engine and this computer's real stores: a backup panel opened with the files
 * ticked, then the copy stops at a jump of the server's change counter while the panel is open. The backup file made from
 * that panel asks the stopped server for no file, and says which files it left out.
 */
internal class RestoredStopFilesTickTest : RestoreTestKit() {
    /** The test server with every route asked recorded, whose next pulls answer a jump of its counter once [jump] is set. */
    private class Jumping(private val inner: KitServer) : WireClient by inner {
        val routes = ArrayList<WireRoute>()
        var jump = false

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            routes += route
            if (route != WireRoute.SYNC || !jump) return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated) { body ->
                val r = WireJson.json.decodeFromString(SyncResponse.serializer(), body)
                decode(WireJson.json.encodeToString(SyncResponse.serializer(), r.copy(lastJumpRev = r.rev)))
            }
        }

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            routes += route
            return inner.callBytes(route, pathParams, query, body, authenticated, decode)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> {
            routes += route
            return inner.fetchBytes(route, pathParams, query, authenticated)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean, maxBytes: Long?): WireResult<ByteArray> {
            routes += route
            return inner.fetchBytes(route, pathParams, query, authenticated, maxBytes)
        }
    }

    private class Bed(val server: KitServer, val wire: Jumping, val api: EngineDesktopAppApi, val m: TrustModel) {
        val c: VaultContent get() = assertNotNull(m.content.value)
    }

    /** Alice signed up, "Doc" saved with one attached file, sent; the backup panel open with the files ticked. */
    private fun ticked(name: String): Bed {
        val instance = FakeInstance(crypto)
        val server = KitServer(instance)
        val wire = Jumping(server)
        val home = DesktopHome(newDir(name), NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to wire)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        runBlocking { signUp(api, instance) }
        m.onSnapshot(api.snapshot)
        val b = Bed(server, wire, api, m)
        runBlocking {
            b.c.openAttachmentDraft(null)
            // One byte: the test server's policy allows files of one byte at most.
            assertEquals(ActionResult.Ok, b.c.addAttachment("a.bin", ByteArray(1) { 7 }))
            assertEquals(ActionResult.Ok, b.c.saveLogin(null, LoginInput("Doc", "me", "pw", listOf("https://doc.test"), "", "", false), null))
            assertEquals(ActionResult.Ok, b.c.syncQuietly())
            assertEquals(ActionResult.Ok, b.c.openExport(ExportKind.BACKUP))
        }
        // The export asks first: the yes typed into the app's ask covers this export's file.
        m.answerAsk(strong.toCharArray())
        assertNull(api.snapshot.ask, "the yes took the export's ask away")
        b.c.setExportAttachments(true)
        assertTrue(assertNotNull(b.c.state.exporting).includeAttachments)
        assertTrue(filesTickShown(api.snapshot.account), "the tick is drawn before the stop")
        return b
    }

    /** The backup file made from the panel on show, saved; the routes it asked, and the line the panel then says. */
    private fun Bed.made(): Pair<List<WireRoute>, String> {
        wire.routes.clear()
        assertNotNull(runBlocking { c.backupFileChars(pass.toCharArray(), pass.toCharArray()) }, "the file is made")
        val asked = wire.routes.toList()
        c.exportSaved("f.andvari", "here")
        return asked to assertNotNull(assertNotNull(c.state.exporting).done)
    }

    @Test
    fun aFilesTickSetBeforeTheStopMakesABackupThatAsksNoFileAndNamesItLeftOut() {
        val twin = ticked("tick-twin")
        val (twinAsked, _) = twin.made()
        assertTrue(WireRoute.ATTACHMENT_GET in twinAsked, "a copy that is not stopped asks for the file: $twinAsked")

        val b = ticked("tick")
        val c = b.c
        b.server.rev += 1_000_000_000L
        b.wire.jump = true
        runBlocking { c.syncQuietly() }
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        assertEquals(3, assertNotNull(b.api.snapshot.account).restoredStop.size, "the copy is stopped")
        val v = assertNotNull(c.state.exporting, "the panel stays open")
        assertTrue(v.includeAttachments, "the files stay asked for")
        assertFalse(filesTickShown(b.api.snapshot.account), "the tick is no longer drawn")
        assertNull(v.offlineNote, "the note is the one the panel was opened with")

        val (asked, said) = b.made()
        assertFalse(WireRoute.ATTACHMENT_GET in asked, "no file is asked of the stopped server: $asked")
        assertTrue(ExportCopy.filesSkipped(listOf("a.bin")) in said, "the file left out is named: $said")
    }
}
