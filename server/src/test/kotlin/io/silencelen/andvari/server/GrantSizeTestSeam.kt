package io.silencelen.andvari.server

/*
 * THE GRANTS' TEST SEAM (server): the one file of the server's grant tests that names a server constant the change sets.
 * Whoever builds the change replaces the RIGHT-HAND SIDE of a placeholder with the real name and changes nothing else.
 */
object GrantSizeTestSeam {
    /**
     * PLACEHOLDER (the server grant cap): the one cap of the `add`'s `grant` side data, in unpadded base64url
     * characters (spec 03 section 10.2, spec 01 section 6.9 row 1): 3,551 with the hybrid seal.
     */
    val GRANT_MAX: Int get() = VaultLogs.GRANT_MAX
}
