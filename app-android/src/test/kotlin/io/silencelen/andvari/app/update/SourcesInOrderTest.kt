package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.Answer
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.State
import io.silencelen.andvari.app.update.UpdateLists.FRESH
import io.silencelen.andvari.app.update.UpdateLists.GITHUB_LIST
import io.silencelen.andvari.app.update.UpdateLists.GITHUB_SIG
import io.silencelen.andvari.app.update.UpdateLists.LIST_CAP
import io.silencelen.andvari.app.update.UpdateLists.NEWER
import io.silencelen.andvari.app.update.UpdateLists.RELEASES_PAGE
import io.silencelen.andvari.app.update.UpdateLists.SERVER
import io.silencelen.andvari.app.update.UpdateLists.SERVER_LIST
import io.silencelen.andvari.app.update.UpdateLists.SERVER_SIG
import io.silencelen.andvari.app.update.UpdateLists.SIG_CAP
import io.silencelen.andvari.app.update.UpdateLists.entry
import io.silencelen.andvari.app.update.UpdateLists.github
import io.silencelen.andvari.app.update.UpdateLists.list
import io.silencelen.andvari.app.update.UpdateLists.serve
import io.silencelen.andvari.app.update.UpdateLists.sign
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The sources, their order and their answers, as the desktop's check has them. The attached server's two list files
 * are asked first, then GitHub's, and nothing else; GitHub is not asked once the server gave a verified list. Each list
 * is read under the desktop's cap of 256 KiB and each signature under 1 KiB. No answer from any source is Unreachable
 * ("couldn't check"). A Refused answer (a body over its cap, or a redirect that may not be followed) is a source that
 * could not be verified: the next source is asked, and if none verifies, the outcome is Unverified ("couldn't verify").
 */
class SourcesInOrderTest {
    private val raw = list(seq = 9, android = entry(NEWER))
    private val sig = sign(raw)

    @Test
    fun noAnswerFromAnySourceIsUnreachable() {
        val failed = UpdateBed(answers = mapOf(SERVER_LIST to Answer.Failed, GITHUB_LIST to Answer.Failed))
        assertEquals(State.Unreachable, failed.check(), "no answer from any source: Unreachable (couldn't check), never up to date")
        assertEquals(listOf(SERVER_LIST, GITHUB_LIST), failed.net.urls, "each source's list asked once, the attached server first")
        assertEquals(emptyList(), failed.kept.writes.toList(), "nothing is kept")
        val none = UpdateBed(answers = emptyMap())
        assertEquals(State.Unreachable, none.check(), "no source serves a list: Unreachable")
        val silentSig = UpdateBed(answers = mapOf(SERVER_LIST to Answer.Body(raw), SERVER_SIG to Answer.Failed, GITHUB_LIST to Answer.Failed))
        assertEquals(State.Unreachable, silentSig.check(), "a list whose signature got no answer, and no other source: Unreachable")
    }

    @Test
    fun theAttachedServerIsAskedFirstThenGitHubEachUnderTheDesktopsCaps() {
        val fromGitHub = UpdateBed(answers = github(raw, sig))
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), fromGitHub.check(), "the server serves no list: GitHub's verified list is offered")
        assertEquals(listOf(SERVER_LIST, GITHUB_LIST, GITHUB_SIG), fromGitHub.net.urls, "the attached server's list first; then GitHub's list and its signature; nothing else")
        val other = list(seq = 9, android = entry("9.9.9"))
        val fromServer = UpdateBed(answers = serve(SERVER, raw, sig) + github(other, sign(other)))
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), fromServer.check(), "the attached server's verified list is the one read")
        assertEquals(listOf(SERVER_LIST, SERVER_SIG), fromServer.net.urls, "GitHub is not asked once the server gave a verified list")
        for (a in fromGitHub.net.asked + fromServer.net.asked) {
            assertEquals(if (a.url.endsWith(".sig")) SIG_CAP else LIST_CAP, a.cap, "${a.url}: the desktop's cap (256 KiB for a list, 1 KiB for a signature)")
        }
    }

    @Test
    fun onlyAPlainOriginIsAskedAsTheServer() {
        val slash = UpdateBed(attachedOrigin = "$SERVER/", answers = serve(SERVER, raw, sig))
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), slash.check(), "an origin written with a trailing slash is the same server")
        assertEquals(listOf(SERVER_LIST, SERVER_SIG), slash.net.urls, "its two list files, at the origin's own path")
        for (origin in listOf("$SERVER/elsewhere", "$SERVER/x?y=", "$SERVER#f", "$SERVER?q")) {
            val bed = UpdateBed(attachedOrigin = origin, answers = serve(SERVER, raw, sig) + github(raw, sig))
            assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), bed.check(), "$origin: GitHub's list is still read")
            assertEquals(listOf(GITHUB_LIST, GITHUB_SIG), bed.net.urls, "$origin carries a path, a query or a fragment: it is no origin, and nothing is asked of it")
        }
    }

    @Test
    fun aRefusedAnswerIsUnverifiedAndTheNextSourceIsAsked() {
        val next = UpdateBed(answers = mapOf(SERVER_LIST to Answer.Refused) + github(raw, sig))
        assertEquals(State.Available(NEWER, RELEASES_PAGE, FRESH), next.check(), "the server's list Refused: GitHub is asked, and its verified list is offered")
        assertEquals(9L, next.kept.floor, "the verified list from GitHub raises the floor")
        val refusedList = UpdateBed(answers = mapOf(SERVER_LIST to Answer.Refused, GITHUB_LIST to Answer.Failed))
        assertEquals(State.Unverified, refusedList.check(), "the server's list Refused and GitHub unanswered: Unverified (couldn't verify), not Unreachable")
        val refusedSig = UpdateBed(answers = mapOf(SERVER_LIST to Answer.Body(raw), SERVER_SIG to Answer.Refused, GITHUB_LIST to Answer.Failed))
        assertEquals(State.Unverified, refusedSig.check(), "the server's signature Refused: Unverified")
        val allRefused = UpdateBed(answers = listOf(SERVER_LIST, SERVER_SIG, GITHUB_LIST, GITHUB_SIG).associateWith { Answer.Refused })
        assertEquals(State.Unverified, allRefused.check(), "every answer Refused: Unverified")
        assertEquals(emptyList(), allRefused.kept.writes.toList(), "and nothing is kept")
    }
}
