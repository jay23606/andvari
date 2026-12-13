package io.silencelen.andvari.core.app

/**
 * [AppSnapshot.policyWipe]: the server's policy forbids a copy of the vault on devices, so this device tried once to
 * send what waited in its copy and then removed the copy. Shown only once the copy is gone, in
 * every phase (the lock screen too), as a notice above whatever screen is on show, until the person dismisses it
 * ([AppApi.dismissPolicyWipe]). It carries the server's name and numbers only, nothing of the content.
 *
 * Draw [lines] in order: the first says why the copy went and what was lost ("nothing", one, how many, or that it
 * cannot be told); a second, when there is one, says how many were sent with no answer in time; the last ones, when held
 * copies stayed, say how many and how many changes stay parked with them. Logins the phone caught
 * are not part of the copy and are not counted here: they stay until the person answers them.
 */
class PolicyWipeNotice internal constructor(
    /** The server whose policy it is (its address). */
    val origin: String,
    /** The server's name as this device knows it (its card's), or its address when it has none. */
    val serverName: String,
    /** Changes that could not be sent and are lost. */
    val notSent: Int,
    /** Changes that were sent with no answer in time: they may or may not have arrived. */
    val unsure: Int,
    /** Part of the copy could not be read: whether changes were lost cannot be told. Never said as "nothing lost". */
    val cannotTell: Boolean,
    /**
     * With [cannotTell]: the copy itself could not be opened to send what waited in it. False where only the saves kept
     * to be finished could not be read (then [notSent] counts what the copy's queue held, at least).
     */
    val unopened: Boolean = cannotTell,
    /**
     * "Move everything" runs this device started and had not finished when the copy went: each stands half-done at the
     * server, and its record on this device went with the copy. The changes they had queued are in the other numbers.
     */
    val unfinishedMoves: Int = 0,
    /**
     * Held copies (vaults under "Recently removed") this device kept through the removal: sealed at rest, each with the
     * day it already had, opened again only by an unlock that reaches the server. Never said as "nothing was lost".
     */
    val held: Int = 0,
    /**
     * Changes parked with those held copies: made here, never taken by the server, kept with their copy and not sent.
     * Never in [notSent]. With no held copy, changes kept for vaults still served, each for an item deleted meanwhile.
     */
    val parked: Int = 0,
) {
    /**
     * What the notice says, in order. Each line's values are {0} [notSent], {1} [serverName], {2} [unsure]; the moves'
     * line also {3} [unfinishedMoves]. A known number is never hidden behind "cannot tell": with [cannotTell] and [notSent] above 0 the
     * first line says "at least {0}, and more cannot be told". A last line, when there is one, says how many moves of
     * everything stand half-done.
     */
    val lines: List<CopyLine>
        get() {
            val v = arrayOf(notSent.toString(), serverName, unsure.toString())
            val first = when {
                cannotTell && notSent == 1 -> CopyKey.POLICY_COPY_REMOVED_LOST_AT_LEAST_ONE
                cannotTell && notSent > 1 -> CopyKey.POLICY_COPY_REMOVED_AT_LEAST_LOST
                cannotTell && unopened -> CopyKey.POLICY_COPY_REMOVED_CANNOT_TELL
                cannotTell -> CopyKey.POLICY_COPY_REMOVED_KEPT_UNREAD
                notSent == 1 -> CopyKey.POLICY_COPY_REMOVED_ONE_LOST
                notSent > 1 -> CopyKey.POLICY_COPY_REMOVED_LOST
                unsure > 0 -> CopyKey.POLICY_COPY_REMOVED_NONE_KNOWN_LOST
                // Held copies stay: never "nothing was lost". With changes parked with them, those did not sync, so only every
                // change for the vaults still served had; with none parked, every change of the removed copy had synced.
                held > 0 && parked > 0 -> CopyKey.POLICY_COPY_REMOVED_SYNCED_FOR_YOUR_VAULTS
                held > 0 -> CopyKey.POLICY_COPY_REMOVED_ALL_SYNCED
                // No held copy, but changes stay parked for vaults still served (each for an item deleted meanwhile):
                // never "nothing was lost", since those did not sync.
                parked > 0 -> CopyKey.POLICY_COPY_REMOVED_SYNCED_EXCEPT_PARKED
                else -> CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST
            }
            val second = when {
                unsure == 1 -> CopyKey.POLICY_COPY_REMOVED_UNSURE_ONE
                unsure > 1 -> CopyKey.POLICY_COPY_REMOVED_UNSURE
                else -> null
            }
            val moves = when {
                unfinishedMoves == 1 -> CopyKey.POLICY_COPY_REMOVED_MOVE_UNFINISHED_ONE
                unfinishedMoves > 1 -> CopyKey.POLICY_COPY_REMOVED_MOVES_UNFINISHED
                else -> null
            }
            // The held copies' lines come after every line above, each with its own number as {0}: the copies kept, then
            // (only when there are any) the changes parked with them.
            val kept = when {
                held == 1 -> CopyKey.POLICY_COPY_HELD_KEPT_ONE
                held > 1 -> CopyKey.POLICY_COPY_HELD_KEPT
                else -> null
            }
            // With no held copy, the parked changes are kept for vaults still served, not with anything kept: their own
            // lines, true after any first line.
            val unsent = when {
                held == 0 && parked == 1 -> CopyKey.POLICY_COPY_PARKED_DELETED_ONE
                held == 0 && parked > 1 -> CopyKey.POLICY_COPY_PARKED_DELETED
                parked == 1 -> CopyKey.POLICY_COPY_HELD_UNSENT_ONE
                parked > 1 -> CopyKey.POLICY_COPY_HELD_UNSENT
                else -> null
            }
            // The moves' line alone carries the fourth value.
            return listOfNotNull(first, second).map { CopyLine.of(it, *v) } + listOfNotNull(moves).map { CopyLine.of(it, *v, unfinishedMoves.toString()) } +
                listOfNotNull(kept).map { CopyLine.of(it, held.toString()) } + listOfNotNull(unsent).map { CopyLine.of(it, parked.toString()) }
        }

    internal companion object {
        /** For the fake and the tests of the apps' screens. */
        fun of(
            origin: String, serverName: String, notSent: Int, unsure: Int, cannotTell: Boolean, unopened: Boolean = cannotTell, unfinishedMoves: Int = 0,
            held: Int = 0, parked: Int = 0,
        ) = PolicyWipeNotice(origin, serverName, notSent, unsure, cannotTell, unopened, unfinishedMoves, held, parked)
    }
}
