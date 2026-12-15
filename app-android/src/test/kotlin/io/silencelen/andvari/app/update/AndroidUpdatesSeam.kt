package io.silencelen.andvari.app.update

/**
 * THE SEAM OF THE TESTS of this set: the only test file that whoever makes the change may edit, and only to align a
 * name (a function, a parameter, a class, a field, a path) with the code the change adds. The tests were written ahead
 * of the change, from a written review; no assertion, fixture value or rig step outside this file changes without
 * that review's written yes.
 *
 * Each entry says what it must MEAN. The right-hand side is today's code. Entries marked PLACEHOLDER stand in for
 * something today's code does not have: today they compile against the real code and do not do what they mean, so the
 * tests that need them fail; the change replaces the body with a call to the product's own code of that meaning. A body
 * holds no rule of its own (no `if` on a state, no version test, no address test, no floor test): the rule is the
 * product's. A body may map: the test's types to the product's and back, one to one. An entry that cannot keep its
 * meaning with the real code is a question for the written review, not an edit.
 */
internal object AndroidUpdatesSeam {

    /**
     * What the app knows about a newer version after a check: the test's mirror of the product's state, one entry per
     * state of the product, by meaning.
     */
    sealed class State {
        /** Nothing was asked: no server yet (the phone holds no account on one), or an install from Google Play. */
        data object NotAsked : State()

        /** Only core's test key is pinned: the whole check is off, and nothing is asked. */
        data object Disabled : State()

        /**
         * A verified list whose "android" entry is strictly newer than the installed version: the notice shows [version]
         * and opens [downloadUrl] in the browser. [signedAt] is the list's own signed date, as the list carries it.
         */
        data class Available(val version: String, val downloadUrl: String, val signedAt: String) : State()

        /** A verified list, nothing newer for this phone, signed within the freshness window. */
        data class UpToDate(val signedAt: String) : State()

        /** A verified list, nothing newer, but signed longer ago than the window, or with no readable signed date. */
        data class Stale(val signedAt: String) : State()

        /** An answer came but no list verified: a bad or missing signature, a list that does not parse, a replay. */
        data object Unverified : State()

        /** No source answered with a list. */
        data object Unreachable : State()
    }

    /** What asking for one file came to: the test's mirror of the product's answer to a fetch, one to one. */
    sealed class Answer {
        /** The file, read whole within its byte cap. */
        class Body(val bytes: ByteArray) : Answer() {
            override fun toString(): String = "Body(${bytes.size} bytes)"
        }

        /** The source answered and has no such file (or answered something other than 200). */
        data object Missing : Answer()

        /** Larger than its cap, or a redirect that may not be followed. */
        data object Refused : Answer()

        /** No answer: the network, a timeout, a name that does not resolve, a closed port. */
        data object Failed : Answer()
    }

    /** The app's update notice as a test holds it: its state now, and its one action. */
    class Updates(private val stateNow: () -> State, private val open: () -> Boolean) {
        fun state(): State = stateNow()

        fun openDownload(): Boolean = open()
    }

    // ---- one check ----

    /**
     * PLACEHOLDER. MEANING: one update check as the app runs it, and what it keeps.
     * - The sources are the product's sources for [attachedOrigin] (the server this phone holds an account on; null for
     *   none), by the desktop's rule: the server's two list files, then GitHub's; none before there is a server.
     * - Each file is asked through [fetch], with the address and the byte cap it is read under.
     * - Each list is checked by [verify] over its raw bytes and its signature's bytes, before anything is read from it.
     * - [pinned] is the key set the build pins, passed whole to the product: both its on/off and [verify] read it.
     * - The floor is read from [kept] and held to core's `UpdateVerify.MIN_SEQ` at least. After a list verified, the
     *   product raises it in [kept] when the list's seq is higher. Everything else the check keeps across starts goes
     *   through [kept] too.
     * - [installedVersion] is this app's version; [isPlayInstall] whether Google Play installed it.
     * - The check's clock is the real one.
     *
     * Returns the state the app then shows, mapped one to one.
     *
     * TODAY: the app has no update check; nothing is asked and nothing is known: [State.NotAsked] for every phone.
     * MUST BECOME: the product's pure check over the product's sources for [attachedOrigin], with [fetch] and [verify]
     * mapped to its parameters (for example `enabled = UpdateVerify.updatesEnabled(pinned)` when it takes the on/off as
     * the desktop's check does), then the product's own step that keeps the floor, with [kept] as its store.
     */
    fun check(
        attachedOrigin: String?,
        fetch: (url: String, cap: Int) -> Answer,
        verify: (raw: ByteArray, signature: ByteArray) -> Boolean,
        pinned: List<String>,
        kept: Kept,
        installedVersion: String,
        isPlayInstall: Boolean,
    ): State = toState(
        runUpdateCheck(
            attachedOrigin, KeptStore(kept), toFetch(fetch), verify, io.silencelen.andvari.core.client.UpdateVerify.updatesEnabled(pinned),
            installedVersion, isPlayInstall,
        ),
    )

    /** The test's store as the product's, one to one: the floor through [Kept.keepFloor], anything else through keepOther. */
    private class KeptStore(private val kept: Kept) : AndroidUpdateStore {
        override val floor: Long get() = kept.floor

        override fun keepFloor(seq: Long) = kept.keepFloor(seq)

        override val lastCheckMs: Long? get() = null

        override fun keepLastCheck(atMs: Long) = kept.keepOther("lastCheck", atMs.toString())
    }

    private fun toFetch(fetch: (url: String, cap: Int) -> Answer): (String, Int) -> UpdateAnswer = { url, cap -> toAnswer(fetch(url, cap)) }

    private fun toAnswer(a: Answer): UpdateAnswer = when (a) {
        is Answer.Body -> UpdateAnswer.Body(a.bytes)
        Answer.Missing -> UpdateAnswer.Missing
        Answer.Refused -> UpdateAnswer.Refused
        Answer.Failed -> UpdateAnswer.Failed
    }

    private fun fromAnswer(a: UpdateAnswer): Answer = when (a) {
        is UpdateAnswer.Body -> Answer.Body(a.bytes)
        UpdateAnswer.Missing -> Answer.Missing
        UpdateAnswer.Refused -> Answer.Refused
        UpdateAnswer.Failed -> Answer.Failed
    }

    private fun toState(s: AndroidUpdateState): State = when (s) {
        AndroidUpdateState.NotAsked -> State.NotAsked
        AndroidUpdateState.Disabled -> State.Disabled
        is AndroidUpdateState.Available -> State.Available(s.version, s.downloadUrl, s.signedAt)
        is AndroidUpdateState.UpToDate -> State.UpToDate(s.signedAt)
        is AndroidUpdateState.Stale -> State.Stale(s.signedAt)
        AndroidUpdateState.Unverified -> State.Unverified
        AndroidUpdateState.Unreachable -> State.Unreachable
    }

    /**
     * PLACEHOLDER. MEANING: one check as the app ships it: the product's own verify and its own key set (the defaults it
     * builds with), given only the network [fetch], the store [kept], [installedVersion] and the installer answer
     * [isPlayInstall], for a phone attached to [attachedOrigin]. Returns the state, mapped one to one.
     *
     * TODAY: [State.NotAsked]: nothing exists to run. MUST BECOME: the product's pure check with its shipped verify and
     * keys left at their defaults, then its step that keeps the floor, as in [check].
     */
    fun checkAsShipped(
        attachedOrigin: String?,
        fetch: (url: String, cap: Int) -> Answer,
        kept: Kept,
        installedVersion: String,
        isPlayInstall: Boolean,
    ): State = toState(
        runUpdateCheck(attachedOrigin, KeptStore(kept), toFetch(fetch), installedVersion = installedVersion, isPlayInstall = isPlayInstall),
    )

    // ---- the notice the app holds ----

    /**
     * PLACEHOLDER. MEANING: the app's update notice (the product's `AndroidUpdates`), built over the same parts as
     * [check], after one check has run to its end. Every address it hands the browser goes to [browser], which answers
     * whether it opened. [Updates.state] reads the notice's state now; [Updates.openDownload] calls its openDownload().
     *
     * TODAY: there is no notice: the state is [State.NotAsked] and nothing ever opens. MUST BECOME: the product's
     * `AndroidUpdates` built over these parts, with its browser opener mapped to [browser] (or, when it opens through a
     * Context, every address it starts in a view intent handed to [browser]), then one check run and awaited.
     */
    fun afterOneCheck(
        attachedOrigin: String?,
        fetch: (url: String, cap: Int) -> Answer,
        verify: (raw: ByteArray, signature: ByteArray) -> Boolean,
        pinned: List<String>,
        kept: Kept,
        installedVersion: String,
        isPlayInstall: Boolean,
        browser: Browser,
    ): Updates {
        val store = KeptStore(kept)
        val notice = AndroidUpdateNotice(
            store,
            { origin ->
                runUpdateCheck(
                    origin, store, toFetch(fetch), verify, io.silencelen.andvari.core.client.UpdateVerify.updatesEnabled(pinned),
                    installedVersion, isPlayInstall,
                )
            },
            browser::open,
        )
        notice.checkIfDue(attachedOrigin)
        return Updates({ toState(notice.state.value) }, notice::openDownload)
    }

    // ---- the fetch ----

    /**
     * PLACEHOLDER. MEANING: the fetch the app's check uses for one file, as the app builds it: [url] asked by a plain
     * GET and read under [cap] bytes, redirects followed hop by hop only as the desktop's fetch follows them (the same
     * host and port; from github.com, GitHub's own asset hosts), with the desktop's timeouts. Its answer, mapped one to
     * one. An `http` address of the loopback is the attached server's own origin here.
     *
     * TODAY: there is no fetch for the list: nothing is asked, [Answer.Failed]. MUST BECOME: the product's fetch, its
     * answer mapped to [Answer] (a suspending fetch run to its end).
     */
    fun fetchFile(url: String, cap: Int): Answer = fromAnswer(fetchUpdateFile(url, cap))

    // ---- the code the source guards read ----

    /**
     * PLACEHOLDER. MEANING: the file, from the module's root, that declares the app's update notice [UPDATES_NAME].
     *
     * TODAY: a path no file has. MUST BECOME: the path the change gives that file.
     */
    const val UPDATE_FILE: String = "src/main/kotlin/io/silencelen/andvari/app/update/AndroidUpdates.kt"

    /**
     * PLACEHOLDER. MEANING: the folder, from the module's root, that holds all of the update notice's own code (its
     * check, its fetch, its store, its notice).
     *
     * TODAY: a folder that does not exist. MUST BECOME: that folder.
     */
    const val UPDATE_FOLDER: String = "src/main/kotlin/io/silencelen/andvari/app/update"

    /**
     * PLACEHOLDER. MEANING: the name of the app's update notice, as [UPDATE_FILE] declares it.
     *
     * TODAY: a name nothing declares. MUST BECOME: that name.
     */
    const val UPDATES_NAME: String = "AndroidUpdates"
}
