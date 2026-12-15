package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.APK
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.INSTALLED
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Where the notice points. Available's address is the signed list's own address for android, only when it passes the
 * desktop's banner check: an absolute https address with no user name or port of its own, on the publisher's hosts
 * (`andvaripass.com`, or the project's GitHub releases). Anything else gives the project's releases page. So the
 * notice never points at a non-https address, at the relaying server's origin, at an address off the list, or at
 * another platform's download. The check fetches the two list files and never the download itself.
 */
class DownloadAddressTest {
    /** The phone attached to [origin], which relays a genuine list whose newer android entry carries [url]. */
    private fun bed(url: String, origin: String = SERVER): UpdateBed {
        val raw = list(seq = 9, android = entry(NEWER, url))
        return UpdateBed(attachedOrigin = origin, answers = serve(origin, raw, sign(raw)))
    }

    private fun offered(url: String, origin: String = SERVER): String {
        val state = bed(url, origin).check()
        return assertIs<State.Available>(state, "\"$url\": a genuine newer android entry is offered").downloadUrl
    }

    @Test
    fun theSignedListsOwnAddressOnThePublishersHostsIsTheOneOffered() {
        for (good in listOf(APK, "https://github.com/silencelen/andvari/releases/download/v1.0.1/andvari-1.0.1.apk")) {
            val b = bed(good)
            assertEquals(State.Available(NEWER, good, FRESH), b.check(), "the list's own address on the publisher's hosts is the one offered")
            assertEquals(listOf("$SERVER/downloads/manifest.json", "$SERVER/downloads/manifest.json.sig"), b.net.urls, "the check asks the two list files and never fetches the download")
        }
    }

    @Test
    fun anyOtherAddressGivesTheProjectsReleasesPage() {
        val bad = listOf(
            "http://andvaripass.com/downloads/andvari.apk",
            "/downloads/andvari.apk",
            "downloads/andvari.apk",
            "https://vault.example/downloads/andvari.apk",
            "https://andvaripass.com.evil.example/andvari.apk",
            "https://user@" + "andvaripass.com/andvari.apk",
            "https://andvaripass.com" + "@evil.example/andvari.apk",
            "https://andvaripass.com:8443/andvari.apk",
            "https://evil.andvaripass.com/andvari.apk",
            "https://github.com/someone-else/andvari/releases/download/v1/andvari.apk",
            "https://github.com/silencelen/andvari/issues/1",
            "https://github.com/silencelen/andvari/releases/../../evil/repo/releases/download/v1/andvari.apk",
            "https://github.com/silencelen/andvari/releases/%2e%2e/%2E%2E/evil/repo/releases/download/v1/andvari.apk",
            "https://github.com/silencelen/andvari/releases/..%2f..%2fevil/andvari.apk",
            "intent://andvaripass.com/andvari.apk#Intent;scheme=https;end",
            "market://details?id=com.andvaripass.app",
            "file:///sdcard/Download/andvari.apk",
            "content://downloads/public_downloads/1",
            "javascript:alert(1)",
            "",
            "not an address",
        )
        for (url in bad) {
            assertEquals(RELEASES_PAGE, offered(url), "\"$url\": an address that does not pass gives the project's releases page")
        }
    }

    @Test
    fun theRelayingServersOwnOriginIsNeverOffered() {
        for (origin in listOf(SERVER, "https://vault.andvaripass.com")) {
            assertEquals(RELEASES_PAGE, offered("$origin/downloads/andvari.apk", origin), "$origin relays the list: an address on its own origin gives the releases page")
        }
    }

    @Test
    fun anotherPlatformsAddressIsNeverTheOneOffered() {
        val raw = list(
            seq = 9,
            android = "{\"version\":\"$NEWER\",\"sha256\":\"aa\"}",
            windows = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.msi"),
            linux = entry(INSTALLED, "https://andvaripass.com/downloads/andvari.deb"),
        )
        val state = UpdateBed(answers = serve(SERVER, raw, sign(raw))).check()
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), state, "an android entry with no address gives the releases page, never another platform's address")
    }
}
