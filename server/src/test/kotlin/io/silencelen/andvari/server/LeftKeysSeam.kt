package io.silencelen.andvari.server

/**
 * The one place where the left-member key tests meet a value the change decides. The tests in `LeftKeys*Test.kt` and
 * the support in `LeftKeysWorld.kt` read only what is here and the existing test kit.
 *
 * Nothing here is a placeholder: the change adds no new name. The entries say what a blanked grant row holds, and the
 * values are the ones the vault purge already writes (`AccountDelete.kt`, the purge's `UPDATE grants SET wrappedVk='',
 * signedGrant=NULL`), so that a row a remove or a leave blanked looks exactly like a row a purge blanked.
 *
 * Rules for this file: replace only the value of an entry, and keep what its comment says the entry MEANS. An entry
 * never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object LeftKeysSeam {
    /**
     * The `wrappedVk` of a grant row once its member was removed or left: the empty text. The column is NOT NULL, the
     * add already writes the empty text for a member who has not put a self-wrap yet, and the purge blanks to it.
     */
    const val BLANK_WRAP: String = ""

    /** The `signedGrant` of a grant row once its member was removed or left: none (SQL NULL), as the purge blanks it. */
    val BLANK_GRANT: String? = null

    /**
     * The `revokedReason` the server writes for each way out. Not changed by the change: the row stays, with its reason,
     * because the cut-off member still reads the log up to the entry that cut them off (spec 03 section 10.6) and is
     * told why the vault went (`removedGrantsInfo`, spec 03 section 4); both read this row.
     */
    const val REASON_REMOVED: String = "member_remove"
    const val REASON_LEFT: String = "member_leave"
}
