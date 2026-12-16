package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The Mark on the first screens: the sigil over the wordmark stands as the first of the screen's own rows after any
 * notice of the screen (a notice is read first), at [IphoneMarkSize.FULL] on the first screen and the lock screen and
 * at [IphoneMarkSize.COMPACT] on every signed-out screen of the sign-in, the new account, the device links and the
 * recovery kit, and on the sign-in choice. Its id is the screen's own name with ".mark". No other screen draws the
 * app's Mark: not the server's card, the Trust Gate, the address mismatch, the check of a recovered account, the kit or
 * any page of the open vault.
 */
class IphoneScreenMarkTest {
    /** Each screen that draws the Mark: the name its rows' ids start with, and the Mark's size there. */
    private val marked: Map<KClass<*>, Pair<String, IphoneMarkSize>> = mapOf(
        EntryScreen.FirstRun::class to ("firstRun" to IphoneMarkSize.FULL),
        LockedScreen::class to ("lock" to IphoneMarkSize.FULL),
        EntryScreen.SignInChoice::class to ("signInChoice" to IphoneMarkSize.COMPACT),
        EntryScreen.SignIn::class to ("signIn" to IphoneMarkSize.COMPACT),
        EntryScreen.SignInServer::class to ("signInServer" to IphoneMarkSize.COMPACT),
        EntryScreen.OwnServer::class to ("ownServer" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkRequired::class to ("linkRequired" to IphoneMarkSize.COMPACT),
        EntryScreen.Forgot::class to ("forgot" to IphoneMarkSize.COMPACT),
        EntryScreen.SignUpEmail::class to ("signUpEmail" to IphoneMarkSize.COMPACT),
        EntryScreen.SignUpCode::class to ("signUpCode" to IphoneMarkSize.COMPACT),
        EntryScreen.CreateAccount::class to ("createAccount" to IphoneMarkSize.COMPACT),
        EntryScreen.AskOperator::class to ("askOperator" to IphoneMarkSize.COMPACT),
        EntryScreen.OperatorHelp::class to ("operatorHelp" to IphoneMarkSize.COMPACT),
        EntryScreen.RecoveryWarning::class to ("recoveryWarning" to IphoneMarkSize.COMPACT),
        EntryScreen.NotTakingAccounts::class to ("notTaking" to IphoneMarkSize.COMPACT),
        EntryScreen.JoinInvite::class to ("joinInvite" to IphoneMarkSize.COMPACT),
        EntryScreen.InviteEntry::class to ("inviteEntry" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkDeviceEntry::class to ("linkEntry" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkDeviceWaiting::class to ("linkWaiting" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkDeviceCode::class to ("linkCode" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkDevicePassword::class to ("linkPassword" to IphoneMarkSize.COMPACT),
        EntryScreen.LinkDeviceEnded::class to ("linkEnded" to IphoneMarkSize.COMPACT),
        EntryScreen.KitEntry::class to ("kitEntry" to IphoneMarkSize.COMPACT),
        EntryScreen.KitRecover::class to ("kitRecover" to IphoneMarkSize.COMPACT),
        EntryScreen.ReplacePassword::class to ("replacePassword" to IphoneMarkSize.COMPACT),
    )

    /** The rows of the list that are the screen's own: the rows above every screen left out. */
    private fun own(list: IphoneRowList): List<IphoneRow> = list.rows.filter { !it.id.startsWith("frame.") }

    /** The ids of a screen's own notices, and of what belongs to them, by their start: they stand above the Mark. */
    private val noticeStarts = listOf(
        "firstRun.notice", "firstRun.sessionNotConfirmed", "firstRun.heldOperator", "firstRun.kitWiped.",
        "firstRun.savedSignInUnreadable", "firstRun.lateRecovery", "firstRun.accountDeleted", "firstRun.deletionUnknown",
        "firstRun.deletionForget", "lock.end", "lock.deletion",
    )

    private fun isNotice(id: String): Boolean = noticeStarts.any { id == it || id.startsWith(if (it.endsWith(".")) it else "$it.") }

    /** Attack: the size missing, today's Mark no longer FULL, or a third size. */
    @Test
    fun theMarkHasTwoSizesAndTodaysMarkIsFull() {
        assertEquals(listOf(IphoneMarkSize.FULL, IphoneMarkSize.COMPACT), IphoneMarkSize.entries.toList(), "two sizes")
        val plain = IphoneRow.Mark("case.mark")
        assertEquals(IphoneMarkSize.FULL, plain.size, "no size named: FULL")
        assertEquals(IphoneMarkVariant.BRAND, plain.variant, "no variant named: the brand's")
        assertEquals(IphoneMarkSize.COMPACT, IphoneRow.Mark("case.mark", size = IphoneMarkSize.COMPACT).size)
        val gallery = RowsBed()
        assertEquals(IphoneMarkSize.FULL, gallery.row<IphoneRow.Mark>(gallery.screens.gallery(0), "words.mark").size, "the gallery's Mark: FULL")
        gallery.crashes.none()
    }

    /**
     * Attack: a first screen without its Mark, the Mark below a row of the screen's own that is no notice, at the wrong
     * size, under another id, twice, or on a screen that is not one of these.
     */
    @Test
    fun eachFirstScreenDrawsTheMarkFirstAtItsSizeAndNoOtherScreenDoesSo() {
        val met = HashSet<KClass<*>>()
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            b.m.onSnapshot(b.api.snapshot)
            val s = b.api.snapshot
            val screen = b.m.placeOf(s).screen
            val l = b.screens.rows
            val brand = b.all(l).filterIsInstance<IphoneRow.Mark>().filter { it.variant == IphoneMarkVariant.BRAND }
            val expected = marked[screen]
            if (expected == null) {
                assertTrue(brand.isEmpty(), "$scene ($screen): no brand's Mark: ${brand.map { it.id }}")
                b.crashes.none()
                continue
            }
            val (name, size) = expected
            met += screen!!
            val rows = own(l).dropWhile { isNotice(it.id) }
            val mark = assertIs<IphoneRow.Mark>(rows.firstOrNull(), "$scene: the Mark first of the screen's own rows after its notices: ${own(l).map { it.id }}")
            assertEquals("$name.mark", mark.id, "$scene: the Mark's id")
            assertEquals(IphoneMarkVariant.BRAND, mark.variant, "$scene: the brand's Mark")
            assertEquals(size, mark.size, "$scene: its size")
            assertEquals(listOf(mark.id), brand.map { it.id }, "$scene: one Mark on the screen")
            assertTrue(rows.drop(1).all { it.id.startsWith("$name.") }, "$scene: the screen's own rows follow it: ${rows.map { it.id }}")
            b.crashes.none()
        }
        assertEquals(marked.keys, met, "every screen that draws the Mark was met in a scene")
    }

    /** Attack: the first screen's notice standing under its Mark (a notice is read first). */
    @Test
    fun theFirstScreensNoticeStandsAboveItsMark() {
        val b = RowsBed(FakeScene.FIRST_RUN_RECOVERY_STOPPED)
        b.m.onSnapshot(b.api.snapshot)
        val ids = own(b.screens.rows).map { it.id }
        assertTrue("firstRun.notice" in ids, "the bed: the first screen's notice stands: $ids")
        assertEquals(listOf("firstRun.notice", "firstRun.mark"), ids.take(2), "the notice over the Mark: $ids")
        assertEquals(IphoneMarkSize.FULL, b.row<IphoneRow.Mark>(b.screens.rows, "firstRun.mark").size)
        b.crashes.none()
    }

    /** Attack: on the lock screen, anything between the Mark and the title that names the account. */
    @Test
    fun theLockScreensMarkStandsDirectlyOverItsTitle() {
        for (scene in listOf(FakeScene.LOCKED, FakeScene.LOCKED_SERVER_STOPPED)) {
            val b = RowsBed(scene)
            b.m.onSnapshot(b.api.snapshot)
            val ids = own(b.screens.rows).map { it.id }
            assertEquals(listOf("lock.mark", "lock.title"), ids.take(2), "$scene: the Mark, then the title: $ids")
            assertEquals(IphoneMarkSize.FULL, b.row<IphoneRow.Mark>(b.screens.rows, "lock.mark").size, "$scene: FULL")
            b.crashes.none()
        }
    }
}
