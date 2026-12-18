package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.TwoStepScreen
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every input that takes the master password, or a new master password and its repeat, is of a master-password kind,
 * which the iPhone never offers to keep in the system's passwords nor fills from them; and no screen that asks for it
 * holds an input of a password kind. The kinds are found by their names.
 */
class IphoneMasterPasswordKindTest {
    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api = fake(scene)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})
        val now: () -> AppSnapshot = { api.snapshot }

        fun seen() = m.onSnapshot(api.snapshot)

        fun shown(): List<IphoneRow> = screens.rows.rows
    }

    private fun kindNamed(name: String): IphoneInputKind? = IphoneInputKind.entries.firstOrNull { it.name == name }

    private fun inputs(rows: List<IphoneRow>): List<IphoneRow.Input> =
        ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows) { out += it } }.filterIsInstance<IphoneRow.Input>()

    /** [screen] holds an input of each kind of [kinds] and none of a password kind. */
    private fun assertMasterKinds(screen: String, rows: List<IphoneRow>, vararg kinds: String) {
        val inputs = inputs(rows)
        val seen = inputs.map { it.id + "=" + it.kind.name }
        for (kind in kinds) assertTrue(inputs.any { it.kind.name == kind }, "$screen: an input of $kind: $seen")
        assertTrue(inputs.none { it.kind == IphoneInputKind.PASSWORD || it.kind == IphoneInputKind.NEW_PASSWORD }, "$screen: no input of a password kind: $seen")
    }

    @Test
    fun theLockScreenAsksTheMasterPasswordKind() {
        val b = Bed(FakeScene.LOCKED)
        assertMasterKinds("lock", IphoneLockRows.locked(b.form, b.m, "case", b.now, b.screens.actions).rows, MASTER)
    }

    @Test
    fun theSignInAsksTheMasterPasswordKind() {
        assertMasterKinds("sign-in", Bed(FakeScene.SIGN_IN).shown(), MASTER)
    }

    @Test
    fun aLinkByPasswordAsksTheMasterPasswordKind() {
        assertMasterKinds("link by password", Bed(FakeScene.LINK_DEVICE_PASSWORD).shown(), MASTER)
    }

    @Test
    fun aNewPasswordAfterARecoveryIsOfTheNewMasterPasswordKind() {
        assertMasterKinds("new password after a recovery", Bed(FakeScene.REPLACE_PASSWORD).shown(), NEW_MASTER)
    }

    @Test
    fun aNewAccountsPasswordIsOfTheNewMasterPasswordKind() {
        assertMasterKinds("create account", Bed(FakeScene.CREATE_ACCOUNT).shown(), NEW_MASTER)
    }

    @Test
    fun aKitNotMadeAsksTheMasterPasswordKind() {
        assertMasterKinds("kit not made", Bed(FakeScene.KIT_NOT_MADE).shown(), MASTER)
    }

    @Test
    fun aDeviceLinkToApproveAsksTheMasterPasswordKind() {
        assertMasterKinds("device link to approve", Bed(FakeScene.HOST_LINK_APPROVABLE).shown(), MASTER)
    }

    @Test
    fun theOperatorPromptsAskTheMasterPasswordKind() {
        assertMasterKinds("recovery key changed", Bed(FakeScene.PROMPT_RECOVERY_KEY_CHANGED).shown(), MASTER)
        assertMasterKinds("keep the operator's recovery", Bed(FakeScene.PROMPT_KEEP_OPERATOR_RECOVERY).shown(), MASTER)
    }

    @Test
    fun theAskBeforeASecretIsShownAsksTheMasterPasswordKind() {
        val b = Bed(FakeScene.VAULTS)
        val content = assertNotNull(b.api.fakeContent, "the bed: the vault is open")
        val itemId = content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-a1", "https://bank.example")
        b.seen()
        b.api.requestSecret(itemId, SecretField.PASSWORD, SecretUse.SHOW) { }
        b.seen()
        val ask = assertNotNull(inputs(b.shown()).singleOrNull { it.id == IphoneAskAgainRows.FIELD }, "the bed: the ask stands: ${inputs(b.shown()).map { it.id }}")
        assertMasterKinds("the ask", listOf(ask), MASTER)
    }

    @Test
    fun aPasswordChangeAsksTheMasterPasswordAndTheNewOneKinds() {
        val b = Bed(FakeScene.VAULTS)
        assertMasterKinds("password change", IphonePassChangeRows.card(b.form, true, false, false, false, null, b.screens.actions), MASTER, NEW_MASTER)
    }

    @Test
    fun twoStepSettingsAskTheMasterPasswordKind() {
        val b = Bed(FakeScene.VAULTS)
        assertMasterKinds("two-step on", IphoneTwoStepRows.card(b.form, TwoStepScreen(true, null), false, false, false, null, b.screens.actions), MASTER)
        assertMasterKinds("two-step off", IphoneTwoStepRows.card(b.form, TwoStepScreen(false, null), false, false, false, null, b.screens.actions), MASTER)
    }

    @Test
    fun recoverySettingsAskTheMasterPasswordKind() {
        val b = Bed(FakeScene.VAULTS)
        val label = InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false)
        val warned = RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(label, false), OperatorRecoveryWarning(label, false), emptyList())
        val plain = RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, emptyList())
        assertMasterKinds("recovery with a warning", IphoneRecoveryRows.card(b.form, warned, false, false, false, null, b.screens.actions), MASTER)
        assertMasterKinds("recovery", IphoneRecoveryRows.card(b.form, plain, false, false, false, null, b.screens.actions), MASTER)
    }

    @Test
    fun deletingTheAccountAsksTheMasterPasswordKind() {
        val b = Bed(FakeScene.VAULTS)
        val screen = DeletionScreen("bo@example.org", DeletionPlan(listOf("vault-a"), listOf("vault-b"), emptyList(), false), false, false)
        assertMasterKinds("deletion", IphoneDeletionRows.card(b.form, screen, false, false, false, null, b.screens.actions, false, false), MASTER)
    }

    @Test
    fun revokingADeviceAsksTheMasterPasswordKind() {
        val b = Bed(FakeScene.DEVICES)
        val screen = assertNotNull(b.api.snapshot.account?.devices, "the bed: the devices")
        assertMasterKinds("devices", IphoneDevicesRows.card(b.form, screen, false, false, false, b.screens.actions), MASTER)
    }

    @Test
    fun aMasterKindIsHiddenWithItsEyeAndOfOneLine() {
        val b = Bed(FakeScene.VAULTS)
        for (name in listOf(MASTER, NEW_MASTER)) {
            val kind = assertNotNull(kindNamed(name), "the kind $name")
            assertTrue(kind.secret, "$name: a secret kind")
            val input = b.form.input("m", IphoneText.Plain("m"), kind, false, true, false, false, null, lines = true)
            assertFalse(input.lines, "$name: never of many lines")
            assertTrue(input.eye, "$name: the eye stands")
        }
    }

    private companion object {
        const val MASTER = "MASTER_PASSWORD"
        const val NEW_MASTER = "NEW_MASTER_PASSWORD"
    }
}
