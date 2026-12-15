package io.silencelen.andvari.app.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/** The installer name of Google Play. */
internal const val PLAY_INSTALLER = "com.android.vending"

/** The update check's floor and last check, in a preferences file of their own. Nothing of the vault or the account. */
internal class PrefsUpdateStore(context: Context) : AndroidUpdateStore {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override val floor: Long get() = prefs.getLong(FLOOR, 0L)

    override fun keepFloor(seq: Long) {
        prefs.edit().putLong(FLOOR, seq).apply()
    }

    override val lastCheckMs: Long? get() = prefs.getLong(LAST_CHECK, -1L).takeIf { it >= 0 }

    override fun keepLastCheck(atMs: Long) {
        prefs.edit().putLong(LAST_CHECK, atMs).apply()
    }

    private companion object {
        const val PREFS = "andvari_update_check"
        const val FLOOR = "floorSeq"
        const val LAST_CHECK = "lastCheckMs"
    }
}

/**
 * Whether Google Play installed this app: then the app never points at the direct download. When the installer cannot
 * be read, the answer is yes, the safer side: no direct link is offered.
 */
internal fun isPlayInstall(context: Context): Boolean = try {
    installerOf(context) == PLAY_INSTALLER
} catch (_: Exception) {
    true
}

/** API 30 and later: the install source's installing package. API 29: the same recorded value by the older call. */
private fun installerOf(context: Context): String? {
    val pm = context.packageManager
    return if (Build.VERSION.SDK_INT >= 30) {
        pm.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        pm.getInstallerPackageName(context.packageName)
    }
}

/** Opens [address] in the browser by a view intent; false when nothing on the phone takes it. */
internal fun openInBrowser(context: Context, address: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
