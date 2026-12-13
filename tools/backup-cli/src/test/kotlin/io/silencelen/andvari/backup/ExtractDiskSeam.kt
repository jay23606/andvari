package io.silencelen.andvari.backup

import java.nio.file.Path

/**
 * The seam of the disk tests of `backup-cli extract` ([ExtractOwnerOnlyTest]).
 *
 * The entry is a PLACEHOLDER: it does nothing today, and the fix gives it its meaning. The fix replaces only the
 * right-hand side and keeps what the comment says the entry MEANS. The entry never repairs, retries or filters anything:
 * it only lets a test look at what the tool made, at the moment it made it. Changing what the entry means, or an
 * assertion that uses it, needs a written security review.
 */
object ExtractDiskSeam {
    /**
     * Runs [block] while `extract` calls [onCreate] with the path of each folder and each file it creates, at once after
     * the call that created it returns and before anything else is done to that path: no change of permissions, no
     * byte written. The test reads the path's permissions and size inside [onCreate]; that is what anyone else on the
     * machine could have opened at that moment.
     *
     * The fix: `extract` creates its output folder and every file through calls of its own, and after each such call it
     * calls a hook that is a no-op unless set here. Set the hook to [onCreate] for the length of [block], and put back what
     * was there afterwards, also when [block] throws. An existing folder that `extract` uses but does not create is not
     * reported.
     *
     * Today: PLACEHOLDER. `extract` reports nothing; [block] runs as it is and [onCreate] is never called.
     */
    @Suppress("UNUSED_PARAMETER")
    fun <T> watchCreations(onCreate: (Path) -> Unit, block: () -> T): T {
        val was = BackupInspect.onCreate
        BackupInspect.onCreate = onCreate
        try { return block() } finally { BackupInspect.onCreate = was }
    }
}
