package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The way out of the warning before operator recovery is turned on, as Android and the desktop label it: Cancel while
 * not confirmed, since nothing proves the account private then (the server may still hold a recovery copy); the
 * warning's own "keep it private" where the account is private.
 */
class IphoneWarningWayOutTest {
    private fun wayOut(who: WhoCanRecover, kind: ServerKind): IphoneRow.Press {
        val crashes = Crashes()
        val m = model(fake(FakeScene.VAULTS), crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val label = InstanceLabel("Home", "https://home.example", kind, false)
        val warning = OperatorRecoveryWarning(label, false)
        val screen = RecoveryScreen(who, RecoveryQuestion(label, false), warning, emptyList())
        val rows = IphoneRecoveryRows.card(IphoneForm(m, null, {}, {}), screen, false, false, false, null, screens.actions)
        // A warning the model does not hold takes a new number at every ask, so the row is found by the stem of its id.
        val stem = "${IphoneRecoveryRows.WARNING_KEEP_PRIVATE}."
        crashes.none()
        return assertIs<IphoneRow.Press>(rows.single { it.id.startsWith(stem) }, stem)
    }

    @Test fun whileNotConfirmedTheWarningsWayOutReadsCancel() {
        for (kind in listOf(ServerKind.PRIVATE_SERVER, ServerKind.PUBLIC_SERVER)) {
            assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), wayOut(WhoCanRecover.NOT_CONFIRMED, kind).label.shown(), "$kind: not confirmed")
            assertEquals(IphoneSentences.key(CopyKey.RECOVERY_KEEP_PRIVATE).shown(), wayOut(WhoCanRecover.ONLY_ME, kind).label.shown(), "$kind: only me")
        }
    }
}
