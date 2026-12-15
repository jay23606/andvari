package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.APK
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.github
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Who is never asked. An install from Google Play shows no direct-download link, so a Play user is never steered to a
 * side-load: NotAsked, nothing is asked, and openDownload() is false. Before the phone holds an account on a server,
 * nothing is asked of anyone, GitHub included: NotAsked. Each is shown against the same phone that is offered the
 * update, so a check that offers nothing at all cannot pass.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PlayInstallAndNoServerTest {
    private val raw = list(seq = 9, android = entry(NEWER, APK))
    private val answers = serve(SERVER, raw, sign(raw)) + github(raw, sign(raw))

    @Test
    fun aPlayInstallIsNotAskedAndOpensNothing() {
        assertEquals(State.Available(NEWER, APK, FRESH), UpdateBed(answers = answers).check(), "the same phone installed from the direct download is offered the update, so NotAsked below is the installer's doing")
        val play = UpdateBed(answers = answers, isPlayInstall = true)
        assertEquals(State.NotAsked, play.check(), "an install from Google Play is NotAsked: it shows no direct-download link")
        assertEquals(emptyList(), play.net.urls, "an install from Google Play asks nothing")
        assertEquals(emptyList(), play.kept.writes.toList(), "and keeps nothing")
        val held = UpdateBed(answers = answers, isPlayInstall = true)
        val app = held.afterOneCheck()
        assertEquals(State.NotAsked, app.state(), "the notice of a Play install stays NotAsked")
        assertFalse(app.openDownload(), "openDownload() is false for a Play install")
        assertEquals(emptyList(), held.browser.opened.toList(), "nothing is opened for a Play install")
    }

    @Test
    fun noServerYetIsNotAsked() {
        assertEquals(State.Available(NEWER, APK, FRESH), UpdateBed(answers = answers).check(), "the same phone attached to a server is offered the update, so NotAsked below is the missing server's doing")
        val none = UpdateBed(attachedOrigin = null, answers = answers)
        assertEquals(State.NotAsked, none.check(), "before the phone holds an account on a server, nothing is asked: NotAsked")
        assertEquals(emptyList(), none.net.urls, "not even GitHub is asked before there is a server")
        assertEquals(emptyList(), none.kept.writes.toList(), "and nothing is kept")
        val held = UpdateBed(attachedOrigin = null, answers = answers)
        val app = held.afterOneCheck()
        assertEquals(State.NotAsked, app.state(), "the notice with no server stays NotAsked")
        assertFalse(app.openDownload(), "openDownload() is false with no server")
        assertEquals(emptyList(), held.browser.opened.toList(), "nothing is opened with no server")
    }
}
