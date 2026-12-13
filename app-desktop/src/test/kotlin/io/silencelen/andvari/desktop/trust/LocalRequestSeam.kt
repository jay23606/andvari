package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.JsonDeviceState
import java.io.File

/**
 * The one file of these tests whose bodies may change to meet the product's names. Each entry keeps what its comment
 * says it MEANS; the assertions, the rig and the meanings do not change.
 */
internal object LocalRequestSeam {
    /**
     * MEANS: this computer's app home as the app makes it at a start on [os]: the person's home folder [userHome]
     * (`user.home`, on Windows the profile that roams), the environment [env] (on Windows, LOCALAPPDATA among it), the
     * home at its usual place (`<userHome>/.andvari-desktop`) and the key store [keyStore]. Making it is a start:
     * whatever the app does once when it starts (a move of a record left at an earlier place included) has happened when
     * this returns.
     *
     * TODAY: the constructor, with the kit's folder and the request's folder taken from the same environment; the move
     * of a record left in the state folder runs in the constructor.
     */
    fun homeAtStart(os: HeldKitPlace.Os, userHome: File, env: Map<String, String>, keyStore: OsKeyStore): DesktopHome {
        val root = File(userHome, DesktopHome.ROOT_NAME)
        return DesktopHome(
            root = root,
            keyStore = keyStore,
            log = {},
            keyStorePause = {},
            heldDir = HeldKitPlace.forHome(root, os, env::get, userHome.path),
            osName = osNameOf(os),
            requestDir = HeldKitPlace.requestFolder(root, os, env::get, userHome.path),
        )
    }

    /**
     * MEANS: the store the engine keeps assisted recovery's requests in (the app interface's request store) over [home],
     * as the app's composition root builds it.
     *
     * TODAY: the same expression as the composition root.
     */
    fun requestStore(home: DesktopHome): DeviceState = JsonDeviceState(home.requestFile)

    /**
     * MEANS: every desktop store that writes a secret of the assisted-recovery request (its request key and its poll
     * secret) or of the recovery kit kept for a day, as the folder guard finds it in the code (see [StorePlaceScan.Marker]).
     * A store that keeps its name keeps its entry; a renamed one has its needle changed here, never dropped.
     */
    val SECRET_STORES: List<StorePlaceScan.Marker> = listOf(
        StorePlaceScan.Marker("request store", "\"assist-requests.json\"", folderArg = 0),
        StorePlaceScan.Marker("kit kept for a day", "HeldKitApartState.over(", folderArg = 1),
        StorePlaceScan.Marker("kit file", "HeldKitFile(", folderArg = 0, passThrough = setOf("over")),
    )

    /**
     * MEANS: the names of the values that hold a local, never roaming, folder; each must be made by one of
     * [LOCAL_HELPER_CALLS] wherever it is declared.
     *
     * TODAY: the kit's folder and the request's folder.
     */
    val LOCAL_FOLDER_NAMES: Set<String> = setOf("heldDir", "requestDir")

    /**
     * MEANS: the calls that answer the local, never roaming, folder of this computer (on Windows under LOCALAPPDATA).
     *
     * TODAY: the kit's place and the request's place.
     */
    val LOCAL_HELPER_CALLS: Set<String> = setOf("HeldKitPlace.forHome(", "HeldKitPlace.folder(", "HeldKitPlace.requestFolder(")

    /**
     * MEANS: the functions that may name the request store's earlier, roaming place, because they only move a record
     * found there once to the local place (read it, write the new copy, then remove the old one).
     *
     * TODAY: the move run at each start.
     */
    val ONE_TIME_MOVERS: Set<String> = setOf("moveRequestRecordFromStateFolder")
}

/** The `os.name` the JVM reports on each system, as the app reads it. */
private fun osNameOf(os: HeldKitPlace.Os): String = when (os) {
    HeldKitPlace.Os.MAC -> "Mac OS X"
    HeldKitPlace.Os.WINDOWS -> "Windows 11"
    HeldKitPlace.Os.OTHER -> "Linux"
}
