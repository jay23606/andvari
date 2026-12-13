package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The screen-off guard over the app's own code: the model's own lock (the one the idle lock goes through) is reached
 * from a screen-off hook, not only through the idle clock, and a receiver for it is registered and unregistered. Its
 * scan is proved first on planted code, so a scan that sees nothing cannot pass for a wired app.
 */
class ScreenOffLockGuardTest {
    private val model = """
        |class TrustModel {
        |    fun tick() = contained { tickNow() }
        |    private fun tickNow() {
        |        if (idle >= autoLockMs()) lockNow()
        |    }
        |    fun lockAtScreenOff() = contained { if (locksNow(api.snapshot)) lockNow() }
        |    private fun lockNow() {
        |        api.lock()
        |    }
        |}
    """.trimMargin()

    private fun hook(onReceive: String, filter: String = "IntentFilter(Intent.ACTION_SCREEN_OFF)", register: Boolean = true, unregister: Boolean = true): String = """
        |object ScreenWatch {
        |    private val receiver = object : BroadcastReceiver() {
        |        override fun onReceive(context: Context, intent: Intent) {
        |            $onReceive
        |        }
        |    }
        |    fun watch(context: Context) {
        |        ${if (register) "context.registerReceiver(receiver, $filter)" else "val filter = $filter"}
        |    }
        |    fun stop(context: Context) {
        |        ${if (unregister) "context.unregisterReceiver(receiver)" else "Unit"}
        |    }
        |}
    """.trimMargin()

    private fun scanOf(vararg files: Pair<String, String>) =
        ScreenOffScan.scan(mapOf(*files), ScreenOffLockSeam.MODEL_LOCK, ScreenOffLockSeam.CONDITIONAL_LOCKS)

    @Test
    fun theScanFindsEveryPlantedCaseAndNothingElse() {
        val good = scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("model?.lockAtScreenOff()"))
        assertEquals(emptyList(), good.problems)
        assertEquals(listOf("ScreenWatch.kt: onReceive"), good.reaching)

        assertEquals(listOf("no screen-off hook: nothing hears ACTION_SCREEN_OFF or reads the keyguard's state"), scanOf("TrustModel.kt" to model).problems)
        val logs = scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("log(\"screen off\")"))
        assertEquals(listOf("no screen-off hook reaches lockNow, except through the idle clock"), logs.problems, "a hook that only logs")
        val ticks = scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("model?.tick()"))
        assertEquals(listOf("no screen-off hook reaches lockNow, except through the idle clock"), ticks.problems, "a tick locks only at the idle window")
        val named = scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("log(\"lockNow()\")"))
        assertEquals(1, named.problems.size, "a name inside a string is not a call")

        // Mentions that are no hook.
        val mentions = """
            |// IntentFilter(Intent.ACTION_SCREEN_OFF) -> model.lockAtScreenOff()
            |/** ACTION_SCREEN_OFF, isDeviceLocked */
            |object Words { val said = "ACTION_SCREEN_OFF isDeviceLocked" }
        """.trimMargin()
        assertEquals(emptyList(), scanOf("TrustModel.kt" to model, "Words.kt" to mentions).hooks)
        val screenOn = scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("model?.lockAtScreenOff()", filter = "IntentFilter(Intent.ACTION_SCREEN_ON)"))
        assertEquals(emptyList(), screenOn.hooks, "a receiver for the screen coming on is not a screen-off hook")

        // Two steps away, through the system's own action name, and a receiver class of its own in another file.
        val far = scanOf(
            "TrustModel.kt" to model,
            "Lock.kt" to "object Lock {\n    fun atScreenOff() {\n        TrustSeam.built?.lockAtScreenOff()\n    }\n}",
            "ScreenWatch.kt" to hook("Lock.atScreenOff()", filter = "IntentFilter(\"android.intent.action.SCREEN_OFF\")"),
        )
        assertEquals(emptyList(), far.problems)
        val apart = scanOf(
            "TrustModel.kt" to model,
            "OffReceiver.kt" to "class OffReceiver : BroadcastReceiver() {\n    override fun onReceive(context: Context, intent: Intent) {\n        model.lockAtScreenOff()\n    }\n}",
            "Watch.kt" to "object Watch {\n    val r = OffReceiver()\n    fun on(c: Context) = c.registerReceiver(r, IntentFilter(Intent.ACTION_SCREEN_OFF))\n    fun off(c: Context) = c.unregisterReceiver(r)\n}",
        )
        assertEquals(emptyList(), apart.problems)
        assertEquals(listOf("OffReceiver.kt: onReceive"), apart.reaching)

        // Registration.
        assertEquals(
            listOf("the screen-off receiver is never registered"),
            scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("model?.lockAtScreenOff()", register = false)).problems,
        )
        assertEquals(
            listOf("the screen-off receiver is registered and never unregistered"),
            scanOf("TrustModel.kt" to model, "ScreenWatch.kt" to hook("model?.lockAtScreenOff()", unregister = false)).problems,
        )

        // The keyguard read at a check of its own.
        val keyguard = scanOf(
            "TrustModel.kt" to model,
            "Check.kt" to "object Check {\n    fun run(km: KeyguardManager, m: TrustModel) {\n        if (km.isDeviceLocked) m.lockAtScreenOff()\n    }\n}",
        )
        assertEquals(emptyList(), keyguard.problems)
        assertEquals(listOf("Check.kt: run (keyguard)"), keyguard.reaching)
    }

    private fun mainSources(): Map<String, String> = File("src/main/kotlin")
        .walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.path to it.readText() }

    @Test
    fun theFillSessionsLockIsReachedFromAScreenOffHook() {
        val v = ScreenOffScan.scan(mainSources(), ScreenOffLockSeam.MODEL_LOCK, ScreenOffLockSeam.CONDITIONAL_LOCKS)
        assertEquals(emptyList(), v.problems, "hooks: ${v.hooks}, reaching: ${v.reaching}")
    }

    @Test
    fun theGuardSeesTheAppAndItsModelLock() {
        val main = mainSources()
        assertTrue(main.size > 50, "the app's code is read: ${main.size} files")
        assertTrue(main.keys.any { it.endsWith("TrustModel.kt") } && main.keys.any { it.endsWith("ContentFillSession.kt") })
        val declared = main.values.flatMap { s -> ScreenOffText.functions(ScreenOffText.blank(s).bare).map { it.name } }.toSet()
        assertTrue(ScreenOffLockSeam.MODEL_LOCK in declared, "the model's lock is a function of the app")
        for (c in ScreenOffLockSeam.CONDITIONAL_LOCKS) assertTrue(c in declared, "$c is a function of the app")
        val model = main.entries.single { it.key.replace('\\', '/').endsWith("trust/TrustModel.kt") }.value
        val tick = ScreenOffText.functions(ScreenOffText.blank(model).bare).single { it.name == "tickNow" }
        assertTrue(ScreenOffLockSeam.MODEL_LOCK + "()" in ScreenOffText.blank(model).bare.substring(tick.bodyStart, tick.end), "the idle lock goes through it")
    }
}
