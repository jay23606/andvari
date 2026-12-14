package io.silencelen.andvari.cli

/**
 * What the command-line test of a shared vault's owner, shown on `vault list`, needs that the tool does not have yet.
 * The entry compiles today and leaves the test red by assertion.
 *
 * BUILDER: replace the right-hand side only, by a single value, and keep what the comment says the entry MEANS.
 */
internal object SharedVaultOwnerCliSeam {
    /**
     * The words `vault list` prints on the line of the person's own vault (the personal vault, or a shared vault this
     * account owns) in place of an owner's name: null where it prints none. Never anyone's name. Today: null.
     */
    val YOURS: String? = VAULT_LIST_YOURS
}
