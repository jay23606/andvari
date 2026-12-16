package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.SecretUse

/**
 * A test's open gate: every use passes and every ask is a yes at once. It is for tests whose subject is not the ask, so
 * that their content's roads hand out what they read, as inside an open grace. It is never the engine's ask (the engine
 * sets its own on every content it builds), and it lives in the tests only.
 */
internal object TestOnlyOpenGate : ContentGate {
    override fun passes(use: SecretUse): Boolean = true

    override fun askForExport(onAnswer: (Boolean) -> Unit) = onAnswer(true)

    override fun askToShow(itemId: String, onAnswer: (Boolean) -> Unit) = onAnswer(true)

    override fun monotonicMs(): Long = 0L
}
