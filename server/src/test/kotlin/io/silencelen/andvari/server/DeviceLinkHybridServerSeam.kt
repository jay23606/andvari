package io.silencelen.andvari.server

/*
 * THE DEVICE LINK'S HYBRID SEAL: THE TEST SEAM (server). The one file of the server's device-link tests that names a server
 * constant the change sets. Whoever builds the change replaces the RIGHT-HAND SIDE of a placeholder with the real name and
 * changes nothing else.
 */
object DeviceLinkHybridServerSeam {
    /**
     * PLACEHOLDER (the server's outer cap; EXISTS TODAY as 1,400): the one cap of the approval's `outer`, in unpadded base64url
     * characters (spec 03 section 16.6, spec 01 section 6.9): 2,851 with the hybrid seal.
     */
    val OUTER_MAX: Int get() = DeviceLinks.OUTER_MAX

    /** spec 03 section 16.4: the claim's member that holds the new device's ML-KEM key (the spec's name, not a guess). */
    const val CLAIM_KEM_FIELD = "nKem"
}

/*
 * ADDENDUM (appended; nothing above changed): where the server keeps the claim's nKem. Not a column of `device_links`: a
 * server one version back refuses a column it does not know on a table it knows (spec 02 section 5.1, "a roll-back stays
 * possible"), so the key lives in a table of its own, which the start-up step creates on an older database, the baseline's
 * marker unchanged. Each entry says what it must MEAN, what it holds NOW (at the base the change starts from), and what it
 * MUST BECOME.
 */
object DeviceLinkKemCatchUpSeam {
    /**
     * PLACEHOLDER (the table). MEANING: the table of its own that holds a claim's nKem as the new device sent it, one row
     * per link claimed with a key, keyed by the link's id, with no reference to `device_links` (nothing in it may block a
     * delete of the version before); a claimed link with no row is one claimed before the change. The start-up step
     * creates it on an older database. NOW: no such table. MUST BECOME: the table's name in `Db.SCHEMA`.
     */
    const val KEM_TABLE = "device_link_kems"

    /**
     * PLACEHOLDER (its key). MEANING: the table's one key column, the link's id as `device_links.linkId` holds it (its
     * PRIMARY KEY). NOW: no such table. MUST BECOME: the key column's name in `Db.SCHEMA`.
     */
    const val KEM_KEY_COLUMN = "linkId"

    /** PLACEHOLDER (the key's declared type, as SQLite's table_info reports it). NOW: no such table. MUST BECOME: the declared type. */
    const val KEM_KEY_TYPE = "TEXT"

    /**
     * PLACEHOLDER (the key's column). MEANING: the column that holds the claim's nKem text byte for byte as the claim sent
     * it; NOT NULL, no default (a row exists only with a key). NOW: no such table. MUST BECOME: the column's name in
     * `Db.SCHEMA`.
     */
    const val KEM_COLUMN = "nKem"

    /** PLACEHOLDER (that column's declared type, as SQLite's table_info reports it). NOW: no such table. MUST BECOME: the declared type. */
    const val KEM_COLUMN_TYPE = "TEXT"
}
