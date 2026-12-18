package io.silencelen.andvari.app.autofill

import android.Manifest
import android.content.Context
import io.silencelen.andvari.app.signedInHere
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Collections
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A phone updated in place from the old line keeps that line's session store on disk: the "andvari" preferences with
 * its server address, its session's origin, its account and its tokens. The app never reads, dials with or offers
 * anything from it: the autofill service, the save confirm and the status screen read only the app's own session, and
 * with none of those they are signed out. The old file stays on disk, byte for byte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class OldLineSessionIgnoredTest {
    /** Every address any HTTP stack of this process asks for a route to; each is sent to a closed local port. */
    private class RecordingRoutes : ProxySelector() {
        val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun select(uri: URI?): List<Proxy> {
            asked += uri?.host ?: uri.toString()
            return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 1)))
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    private val routes = RecordingRoutes()
    private var routesBefore: ProxySelector? = null
    private val builtField = TrustSeam::class.java.getDeclaredField("built").also { it.isAccessible = true }

    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    /** A documentation name: the app ignores an old stored session whatever server it names. */
    private val oldHost = "old.example.com"

    /** The old line's store as its build wrote it: address, origin, account and both tokens. */
    private val oldStore = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <map>
            <string name="baseUrl">https://$oldHost</string>
            <string name="sessionOrigin">https://$oldHost</string>
            <string name="userId">old-user-1</string>
            <string name="email">old-account@example.com</string>
            <string name="accessToken">old-access-a</string>
            <string name="refreshToken">old-refresh-r</string>
            <boolean name="baseUrlMigratedPublic" value="true" />
        </map>
    """.trimIndent() + "\n"

    private fun oldFile(): File = File(ctx.dataDir, "shared_prefs/andvari.xml")

    @Before
    fun aPhoneUpdatedInPlace() {
        routesBefore = ProxySelector.getDefault()
        ProxySelector.setDefault(routes)
        builtField.set(TrustSeam, null)
        // The manifest's own grant (the save confirm hides other apps' overlays), which the unit tests do not merge.
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        oldFile().parentFile?.mkdirs()
        oldFile().writeText(oldStore)
    }

    @After
    fun putBack() {
        ProxySelector.setDefault(routesBefore)
        builtField.set(TrustSeam, null)
    }

    /** The app's own session at [scene], installed as this process's one model (no 1.0.0 session at FIRST_RUN). */
    private fun appSession(scene: FakeScene): TrustModel {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        builtField.set(TrustSeam, m)
        return m
    }

    private fun code(path: String) = File("src/main/kotlin/io/silencelen/andvari/app/$path").readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.substringBefore("//") }

    private fun mainSources(): List<File> =
        File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()

    private fun stripped(f: File) = f.readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun autofillOffersNothingFromTheOldStoreAndAsksNoHost() {
        appSession(FakeScene.FIRST_RUN)
        assertIs<ContentFillSession.Access.SignedOut>(ContentFillSession.access(ctx), "no row at all, never an unlock against the old session")
        assertEquals(AutofillSave.Outcome.NOT_SIGNED_IN, AutofillSave.session(ctx).refusedAs, "a capture meets nobody signed in")
        assertFalse(AutofillSave.takesSaves(ctx))
        assertEquals(emptyList(), routes.asked.toList(), "no request to any host")
    }

    @Test
    fun theSaveConfirmIsSignedOutAndNeverTouchesTheOldStore() {
        appSession(FakeScene.FIRST_RUN)
        val activity = Robolectric.buildActivity(SaveConfirmActivity::class.java).create().get()
        assertTrue(activity.isFinishing, "nothing is drawn: nobody is signed in here")
        assertEquals(emptyList(), routes.asked.toList())
        assertContentEquals(oldStore.toByteArray(), oldFile().readBytes())
    }

    @Test
    fun nothingTheAppRunsReadsTheOldStore() {
        // The old store's one reader is SessionStore; nothing in the app makes one, and the old controller that
        // takes one is made by nobody either.
        val makers = mainSources().filter { f -> f.name != "Session.kt" && stripped(f).contains("SessionStore(") }.map { it.name }
        assertEquals(emptyList(), makers, "files that make the old session store")
        val prefsReaders = mainSources().filter { f -> f.name != "Session.kt" && Regex("""getSharedPreferences\(\s*"andvari"\s*,""").containsMatchIn(stripped(f)) }
        assertEquals(emptyList(), prefsReaders.map { it.name }, "files that open the old preferences by name")
        val vmMakers = mainSources().filter { f -> Regex("""(?<!class )AndvariViewModel\(""").containsMatchIn(stripped(f)) }
        assertEquals(emptyList(), vmMakers.map { it.name }, "files that make the old controller")
        val unlocks = mainSources().filter { f -> f.name != "AutofillUnlock.kt" && stripped(f).contains("AutofillUnlock.") }
        assertEquals(emptyList(), unlocks.map { it.name }, "files that unlock through the old ladder")
    }

    @Test
    fun onlyTheAppModelAndTheAutofillUnlockMakeSessionParts() {
        val parts = Regex("""(?<!class )\b(SessionBinder|UnlockLadder|SessionEntry|SyncEngine|AutofillVault|SessionController)\(""")
        val app = File("src/main/kotlin/io/silencelen/andvari/app")
        val makers = mainSources().filter { f -> parts.containsMatchIn(stripped(f)) }.map { it.relativeTo(app).invariantSeparatorsPath }
        assertTrue("AndvariViewModel.kt" in makers, "the check reads the app's own sources")
        assertEquals(emptyList(), makers - setOf("AndvariViewModel.kt", "autofill/AutofillUnlock.kt"), "other main files that make a session part")
    }

    @Test
    fun theStatusScreenReadsTheAppsOwnSession() {
        val screen = code("AutofillStatusScreen.kt")
        assertFalse(screen.contains("SessionStore"), "the status screen names no old store")
        assertTrue(screen.contains("signedInHere(ctx)"), "its signed-in row reads the app's own session")
        appSession(FakeScene.FIRST_RUN)
        assertFalse(signedInHere(ctx), "the old account is not shown as signed in")
        assertEquals(emptyList(), routes.asked.toList())
        assertContentEquals(oldStore.toByteArray(), oldFile().readBytes())
    }

    @Test
    fun theOldFileStaysOnDiskByteForByte() {
        appSession(FakeScene.FIRST_RUN)
        ContentFillSession.access(ctx)
        AutofillSave.session(ctx)
        Robolectric.buildActivity(SaveConfirmActivity::class.java).create()
        assertTrue(oldFile().isFile)
        assertContentEquals(oldStore.toByteArray(), oldFile().readBytes())
    }

    @Test
    fun aSessionOfThisAppWorksAsBefore() {
        val m = appSession(FakeScene.LOCKED)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, m.api.snapshot.phase)
        val open = assertIs<ContentFillSession.Access.Open>(ContentFillSession.access(ctx), "autofill offers this app's vault")
        assertNotNull(open.content)
        assertNotEquals(AutofillSave.Outcome.NOT_SIGNED_IN, AutofillSave.session(ctx).refusedAs)
        assertTrue(signedInHere(ctx), "the status screen says signed in")
        assertEquals(emptyList(), routes.asked.filter { it == oldHost }, "never the old host")
        assertContentEquals(oldStore.toByteArray(), oldFile().readBytes())
    }
}
