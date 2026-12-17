package io.silencelen.andvari.core.iphone

/**
 * THE SEAM OF THE TESTS OF THE VAULT LIST'S SYNC MARK: the only test file of this set that whoever makes the change may
 * edit, and only to align a name (a function, a parameter, a class, a field) with the code the change adds. The tests
 * were written ahead of the change; no assertion, fixture value or test step outside this file changes without a written
 * yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real calls and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own: the rule is the product's.
 *
 * What the tests hold, in short: the vault list says whether a sync runs, so that Swift draws a small spinner among the
 * bar's trailing items while one does: a sync a pull started, or the engine's own. It says none at rest, and none once
 * that sync ended, failed, or was cut by a lock or the model's end. A screen reader hears the spinner as the approved
 * word "Syncing".
 */
internal object VaultSyncMarkSeam {

    /**
     * PLACEHOLDER. MEANING: [list] says a sync runs now (Swift draws the sync mark in its bar).
     *
     * TODAY: false: no list says so. MUST BECOME: the product's flag of the list, for example `list.syncing`.
     */
    fun syncing(list: IphoneRowList): Boolean = list.syncing

    /**
     * PLACEHOLDER. MEANING: what a screen reader hears on the sync mark of [list]; null where no mark is drawn.
     *
     * TODAY: null. MUST BECOME: the product's spoken words of the mark, for example `list.syncingSaid`.
     */
    fun syncingSaid(list: IphoneRowList): IphoneText? = list.syncingSaid
}
