package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A new recovery key without a rotation statement. The shared code takes it only while the pinned card names no
 * recovery key; from a card that names one it refuses the change. So the step says that, offers no send the shared
 * code would refuse, and offers the existing action that stops operator recovery first.
 */
class RecoveryKeyUnsignedChangeTest {
    private fun src(name: String): String = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    @Test
    fun theLineCarriesTheApprovedWordsByteForByte() {
        val approved = "Without a rotation statement, the old key doesn't vouch for the new one, so andvari sets it only when the server offers no operator recovery: stop offering it first. Everyone who chose operator recovery before is then asked whether to keep it, with turning it off as the default."
        val words = Placeholder.OP_ROTATION_UNSIGNED.words
        assertEquals(approved, words)
        assertTrue(approved.toByteArray(Charsets.UTF_8).contentEquals(words!!.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun aKeyWithoutAStatementIsSentOnlyWhileTheCardNamesNone() {
        val named = "ab".repeat(32)
        assertTrue(cardNamesRecoveryKey(named))
        assertFalse(recoveryKeySendable(named, ""))
        assertFalse(recoveryKeySendable(named, "  \n "))
        assertTrue(recoveryKeySendable(named, "rotation statement"))
        assertFalse(cardNamesRecoveryKey("none"))
        assertTrue(recoveryKeySendable("none", ""))
        // No pin read: the shared code decides, as for every other card change.
        assertFalse(cardNamesRecoveryKey(null))
        assertTrue(recoveryKeySendable(null, ""))
    }

    @Test
    fun fromACardThatNamesAKeyTheStepOffersNoSendWithoutAStatement() {
        val step = src("OperatorScreens.kt").substringAfter("OperatorModel.Action.RECOVERY_SET -> {").substringBefore("OperatorModel.Action.RECOVERY_REMOVE -> {")
        // Next is offered only for what the shared code takes: a statement, or a card that names no key.
        assertTrue(step.contains("next, fingerprint.isNotBlank() && recoveryKeySendable(c.pinnedRecoveryFp, statement) && !s.busy, cancel"), step)
        // The line stays, and the existing action that stops operator recovery is offered beside it.
        assertTrue(step.contains("Quiet(UiText.ph(Placeholder.OP_ROTATION_UNSIGNED))"), step)
        assertTrue(step.contains("if (cardNamesRecoveryKey(c.pinnedRecoveryFp)) Quieter(UiText.ph(Placeholder.OP_RECOVERY_REMOVE, stepTarget(chosen)), enabled = !s.busy) { op.chooseForServer(OperatorModel.Action.RECOVERY_REMOVE) }"), step)
        // Its step is not built, and nothing is sent, from the model either.
        val model = src("OperatorModel.kt")
        val check = model.substringAfter("fun checkRecoverySet(").substringBefore("\n    }\n")
        val send = model.substringAfter("fun changeRecoveryKey(").substringBefore("\n    }\n")
        for (body in listOf(check, send)) {
            val guard = body.indexOf("if (!recoveryKeySendable(api.operatorApi.console?.pinnedRecoveryFp, rotationStatement))")
            assertTrue(guard >= 0, body)
            assertTrue(guard < body.indexOf("operatorApi.changeRecoveryKey").let { if (it < 0) body.indexOf("changeRecoveryKey(fp, rotationStatement") else it }, body)
        }
    }

    private fun recoverySetStep(): String =
        src("OperatorScreens.kt").substringAfter("OperatorModel.Action.RECOVERY_SET -> {").substringBefore("OperatorModel.Action.RECOVERY_REMOVE -> {")

    @Test
    fun theLineIsPlainInkWhileTheCardNamesAKeyAndQuietOtherwise() {
        val step = recoverySetStep()
        // While the card names a key the line says what to do first; with no key named it explains.
        val tone = "if (cardNamesRecoveryKey(c.pinnedRecoveryFp)) Say(UiText.ph(Placeholder.OP_ROTATION_UNSIGNED), Modifier.padding(vertical = 4.dp)) else Quiet(UiText.ph(Placeholder.OP_ROTATION_UNSIGNED))"
        assertTrue(step.contains(tone), step)
        // The line is drawn in that one place only.
        assertEquals(2, Regex("Placeholder\\.OP_ROTATION_UNSIGNED").findAll(step).count(), step)
        // Say with no colour of its own is the plain ink; Quiet is the quiet tone.
        val ui = src("TrustUi.kt")
        assertTrue(ui.contains("internal fun Quiet(text: UiText) = Say(text, Modifier.padding(vertical = 4.dp), MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)"))
        assertTrue(ui.contains("    color: Color = Color.Unspecified,\n) {"))
    }

    @Test
    fun theStopPressIsDrawnAfterTheFieldsJustAboveTheButtons() {
        val step = recoverySetStep()
        // Drawn in the order Tab walks them: the two fields, the slot for what the step says, then the press, last
        // before the step's buttons. The walk itself is RecoveryKeyStepWalkTest.
        val drawn = listOf(
            "Field(UiText.ph(Placeholder.OP_RECOVERY_FP), fingerprint, mono = true) { fingerprint = it }",
            "StatementField(statement) { statement = it }",
            "said()",
            "if (cardNamesRecoveryKey(c.pinnedRecoveryFp)) Quieter(UiText.ph(Placeholder.OP_RECOVERY_REMOVE, stepTarget(chosen)), enabled = !s.busy) { op.chooseForServer(OperatorModel.Action.RECOVERY_REMOVE) }",
        ).map { step.indexOf(it) }
        assertTrue(drawn.all { it >= 0 } && drawn == drawn.sorted(), "$drawn\n$step")
        assertEquals(1, Regex("Quieter\\(").findAll(step).count(), step)
        // No special focus rule is left, and Quieter takes no modifier of its own again.
        val screens = src("OperatorScreens.kt")
        assertFalse(screens.contains("pressAfterTheFields") || screens.contains("canFocus"), screens)
        assertTrue(src("TrustUi.kt").contains("internal fun Quieter(text: UiText, enabled: Boolean = true, onClick: () -> Unit) {\n    val (source, mark) = focusMark(text.shown())\n    TextButton(onClick = guarded(onClick = onClick), enabled = enabled, modifier = mark, interactionSource = source) { Say(text) }"))
        // The statement field is the one place where Tab and Shift+Tab move the focus instead of typing a tab.
        val field = screens.substringAfter("internal fun StatementField(").substringBefore("\n}\n")
        assertTrue(field.contains("Key.Tab") && field.contains("FocusDirection.Next") && field.contains("FocusDirection.Previous"), field)
        assertTrue(field.contains("Field(UiText.ph(Placeholder.OP_ROTATION_STATEMENT), statement, mono = true, lines = 2, maxLines = 2, modifier = tabMoves, onChange = onChange)"), field)
    }

    @Test
    fun aPinThatComesToNameAKeyWhileThePasswordIsAskedKeepsTheLine() {
        val model = src("OperatorModel.kt")
        val confirm = model.substringAfter("fun confirm(step: Step, password: String): Job? {").substringBefore("\n    }\n")
        // The send's own check says the line in place and sends nothing; confirm keeps that line, and says the
        // generic one only when nothing of the send said why.
        val before = confirm.indexOf("val before = answerFlow.value")
        assertTrue(before >= 0 && before < confirm.indexOf("step.send(password)"), confirm)
        assertTrue(confirm.contains("val saidWhy = step.action == Action.RECOVERY_SET && answerFlow.value.let { it != null && it !== before && it.result == null && it.action == Action.RECOVERY_SET }"), confirm)
        assertTrue(confirm.contains("if (!saidWhy) sayAt(Area.CONSOLE, null, UiText.ph(Placeholder.OP_STEP_GONE), step.action)"), confirm)
        assertTrue(confirm.contains("stepFlow.value = null"), confirm)
        val send = model.substringAfter("fun changeRecoveryKey(").substringBefore("\n    }\n")
        assertTrue(send.contains("sayAt(Area.CARD, CARD_RECOVERY, UiText.ph(Placeholder.OP_ROTATION_UNSIGNED), Action.RECOVERY_SET)\n            return null"), send)
    }
}
