package io.silencelen.andvari.desktop.trust

import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/**
 * Waits for a desktop test's window to draw a change made outside it (the model's snapshot, a script call, a press).
 * A change made on the test's thread reaches the drawing through Compose's global snapshot manager, which hands it on
 * from the window's thread; under load that thread can have taken the change and not yet told the drawing, and frames
 * drawn at once then show the screen as it was.
 */
internal object Settle {
    /** How long [screen] waits for a change to be drawn, and [windowThread] for the window's thread, before failing. */
    const val SETTLE_MS = 10_000L

    /**
     * Waits until the window's thread has done all it was given so far, as an empty invokeAndWait would, but for at most
     * [SETTLE_MS]: a stuck window thread fails the test with [what] instead of holding it until the build gives up.
     */
    fun windowThread(what: String) {
        if (EventQueue.isDispatchThread()) return
        val done = CountDownLatch(1)
        EventQueue.invokeLater { done.countDown() }
        assertTrue(done.await(SETTLE_MS, TimeUnit.MILLISECONDS), "$what: the window's thread did not answer within $SETTLE_MS ms")
    }

    /**
     * Waits for the screen to settle after a change: first [windowThread], then [render] and read [texts] until [ready]
     * holds of them, for at most [SETTLE_MS], failing with what was drawn if it never does; then up to 20 more renders
     * while [busy] says the scene still has work waiting.
     */
    fun screen(what: String, render: () -> Unit, texts: () -> List<String>, busy: () -> Boolean, ready: (List<String>) -> Boolean) {
        val giveUpAt = System.nanoTime() + SETTLE_MS * 1_000_000L
        while (true) {
            windowThread(what)
            render()
            val shown = texts()
            if (ready(shown)) break
            assertTrue(System.nanoTime() < giveUpAt, "$what: not drawn within $SETTLE_MS ms; drawn: $shown")
            Thread.sleep(5)
        }
        var frames = 0
        while (busy() && frames++ < 20) render()
    }
}
