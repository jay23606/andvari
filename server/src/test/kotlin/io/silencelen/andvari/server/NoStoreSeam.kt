package io.silencelen.andvari.server

/**
 * The one place where the tests of "the browser keeps no copy of an API answer" meet the server's own names. The tests
 * in `ApiAnswersNoStoreTest.kt`, `SignOutClearsCacheTest.kt` and `WebFilesKeepTheirCachingTest.kt`, and the rig in
 * `NoStoreWorld.kt`, read only what is here, the existing test kit and the server's routes, so a change that names
 * things differently changes this file alone.
 *
 * Rules for this file: replace only the body or value of an entry, and keep what its comment says the entry MEANS. An
 * entry never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object NoStoreSeam {
    /** The response header that tells the browser which of its stores for this origin to empty (a web standard). */
    const val CLEAR_SITE_DATA: String = "Clear-Site-Data"

    /**
     * The one type the sign-out's answer must name: the browser's HTTP cache, quoted as the standard writes every type
     * (an unquoted type is ignored by browsers).
     */
    const val CACHE_TYPE: String = "\"cache\""

    /**
     * Types the answer must never name. "storage" (and the wildcard, which includes it) would also empty this origin's
     * local storage and IndexedDB: the pin of the server, the self-identity records and the device record that spec 05
     * keeps through a sign-out on purpose, and every other account's offline copy on a shared browser.
     */
    val NEVER_TYPES: Set<String> = setOf("\"storage\"", "\"*\"")

    /**
     * PLACEHOLDER (a decision to record). Whether the answer that ends one tab's session (`POST /auth/end-session`, sent
     * by the lock of a browser that keeps no offline copy) carries [CLEAR_SITE_DATA] with [CACHE_TYPE] as well. The
     * sign-out and the account deletion must; this one is the change's choice. Today no answer carries the header, so
     * false. It must become the choice the change makes: true pins that the lock's answer carries it, false pins that
     * it does not. Either way it never names a type in [NEVER_TYPES].
     */
    const val endSessionClearsCache: Boolean = false

    /**
     * The `Cache-Control` the static route gives the web app's page (`/`, `/index.html`, a deep link) and its public
     * files. Today [STATIC_CACHE_REVALIDATE]. The server change for API answers leaves it as it is; only the web change
     * may change it, and then this follows the constant.
     */
    val pageCache: String get() = STATIC_CACHE_REVALIDATE

    /** The same for a hashed file under `assets/`. Today [STATIC_CACHE_IMMUTABLE]. */
    val hashedFileCache: String get() = STATIC_CACHE_IMMUTABLE

    /** The same for a missing file under `assets/` (a `404`, never the page). Today [STATIC_CACHE_NOSTORE]. */
    val missingFileCache: String get() = STATIC_CACHE_NOSTORE
}
