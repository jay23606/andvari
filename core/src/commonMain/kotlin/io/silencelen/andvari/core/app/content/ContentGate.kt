package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.SecretUse

/**
 * The engine's ask as the content's roads see it ([ContentController.gate]): a road that hands out a secret's value
 * answers only while [passes] says so, and an export's files only under the yes its opening asked for. The values
 * themselves are read through the content's one reader ([ContentController.Asked]) and nowhere else.
 */
internal interface ContentGate {
    /**
     * A use [use] of a secret may go ahead now with no ask: inside the grace, with the setting off, or a fill this
     * platform does not ask. False while the vault is not open.
     */
    fun passes(use: SecretUse): Boolean

    /**
     * An export's ask: on show at once, even inside a grace, since an export is every item at once. [onAnswer] hears true
     * once after its yes, which opens no grace, and false when it goes without one (a cancel, a lock, a later ask in its
     * place); true at once with the setting off.
     */
    fun askForExport(onAnswer: (Boolean) -> Unit)

    /**
     * The ask for a show of [itemId] whose road waits on the answer (opening or saving a file): [onAnswer] hears true at
     * once inside the grace or with the setting off, true once after the yes (which opens the grace, as every ask's yes
     * does), and false when it goes without one (a cancel, a lock, the fifth wrong answer, a later ask in its place) or
     * while the vault is not open.
     */
    fun askToShow(itemId: String, onAnswer: (Boolean) -> Unit)

    /** The engine's monotonic clock, in milliseconds: how long an export's yes has lasted. */
    fun monotonicMs(): Long
}
