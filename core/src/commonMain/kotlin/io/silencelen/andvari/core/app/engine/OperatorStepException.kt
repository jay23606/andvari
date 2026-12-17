package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform

/**
 * Spec 01 §5.7.3: where the identity step's exception may apply, that is, where an open may be handed the chain's operator
 * pairs so that the version-2 genesis of an account a card names as operator can open: the desktop app (Windows, macOS,
 * Linux) and the command line only. The engine consults it for every open it hands pairs to; on every other platform the
 * operator account never opens.
 */
internal object OperatorStepException {
    fun mayApply(platform: AppPlatform): Boolean = when (platform) {
        AppPlatform.WINDOWS, AppPlatform.MACOS, AppPlatform.LINUX, AppPlatform.CLI -> true
        else -> false
    }
}
