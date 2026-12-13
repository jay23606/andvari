package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt

/**
 * The one name the incoming-vault tests need that the code does not have yet. The iPhone test uses it too.
 *
 * BUILDER: [saysUncompared] answers whether an [AccountPrompt.IncomingVault] says that its sender's comparison codes
 * were not compared on this account: a field or flag the prompt carries, or a key of its own for the prompt's line.
 * Replace the right-hand side only, with a read of the prompt object and nothing else (never the contact book, the
 * engine or the fake). Today the prompt carries no such state, so it answers false: every test that needs the state is
 * red by assertion, and the controls compile and run.
 */
internal object IncomingUncomparedSeam {
    @Suppress("UNUSED_PARAMETER")
    fun saysUncompared(p: AccountPrompt.IncomingVault): Boolean = !p.compared
}
