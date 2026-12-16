package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.RecoveryScreen

/**
 * What the desktop tests of the open warning in the not-confirmed state need that the code does not have yet. Today
 * both are null, so the tests compile and are red by assertion.
 *
 * BUILDER:
 * - [wayOut]: the label Settings > Recovery draws on the warning's way out, for a screen and its open warning.
 * - [drawsOnlyMe]: whether Settings > Recovery draws the Only me press for a screen.
 */
internal object NotConfirmedWarningDesktopSeam {
    val wayOut: ((RecoveryScreen, OperatorRecoveryWarning) -> UiText)? = ::warningWayOut
    val drawsOnlyMe: ((RecoveryScreen) -> Boolean)? = ::onlyMeDrawn
}
