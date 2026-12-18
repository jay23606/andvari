package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DevicesScreen
import io.silencelen.andvari.core.app.HowDeviceJoined
import io.silencelen.andvari.core.app.content.ItemText

/**
 * Settings' card Your devices, in Android's order. Closed, it is one quiet press that asks the engine to open the devices
 * screen ([IphoneActions.openDevices]); its answer is said where the model says an answer. Open, it is the title; the
 * engine's line on what signing a device out does; per device, this device first and the rest in the engine's order, one
 * entry of its name and how it joined, with, for every device but this one, the press of its menu that signs it out
 * ([IphoneActions.revokeDevice]), then whether it is signed in; the one hidden password field those presses send; the setting that new devices must
 * be linked, its name, what it does, how it stands as this device knows it, and a press per choice that sends the same
 * field ([IphoneActions.setRequireLink]); while no device link stands, Add a device, which starts one
 * ([IphoneActions.startDeviceLink]) and sends no field; and Close last ([IphoneActions.closeDevices]). The link's own
 * page is [IphoneDeviceLinkRows].
 */
internal object IphoneDevicesRows {
    const val ROOT = "vault.settings.devices"
    const val OPEN = "$ROOT.open"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "iphone"
    const val TITLE = "$ROOT.title"
    const val REVOKE_LINE = "$ROOT.revokeLine"
    const val ADD = "$ROOT.add"
    const val PASSWORD_FIELD = "$ROOT.password"
    const val REVOKE = "$ROOT.revoke"
    const val CLOSE = "$ROOT.close"
    const val LINK_TITLE = "$ROOT.requireLink.title"
    const val LINK_BODY = "$ROOT.requireLink.body"
    const val LINK_STATE = "$ROOT.requireLink.state"
    const val LINK_ON = "$ROOT.requireLink.on"
    const val LINK_OFF = "$ROOT.requireLink.off"

    /** What stands between the parts of a device's name line, as Android joins them. */
    private const val PARTS = "  ·  "

    /** The card is offered as Android offers it: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = account.restoredStop.isEmpty()

    /** The closed card's press is enabled: neither the engine nor the content is busy and no open is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the devices screen [screen] of the snapshot [s]. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: DevicesScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> =
        card(form, screen, s.busy, contentBusy, model.devicesOpenAwaited, actions, s.account?.deviceLink != null)

    fun card(form: IphoneForm, screen: DevicesScreen?, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, actions: IphoneActions, linkStands: Boolean = false): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.DEVICES), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openDevices { run.done() }
            }
            return rows
        }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.DEVICES), true, false)
        rows += IphoneRow.Line(REVOKE_LINE, IphoneSentences.line(screen.revokeLine), IphoneLineLook.QUIET)
        // Each device is one entry of a row of its own, both of the model's number for the device, never its id, name or
        // version: its name line, how it joined as its second line, and its menu; its state line stands after it, its id
        // holding its place in the drawn order. A second row with a device id already drawn only says, under an id of its
        // own, so that no entry or press stands twice.
        val drawn = HashSet<String>()
        inOrder(screen).forEachIndexed { n, row ->
            val number = actions.deviceNumber(row)
            val title = IphoneText.Plain(nameLine(row))
            if (drawn.add(row.deviceId)) {
                val at = "$ROOT.device.$number"
                val entry = number.toString()
                val menu = if (row.current) emptyList() else listOf(revokePress(form, at, entry, number, appBusy, awaited, actions))
                rows += form.many(at, listOf(form.menuEntry(at, entry, title, joinedLine(row), menu = menu)))
            } else {
                val at = "$ROOT.device.$number.$n"
                rows += form.many(at, listOf(form.shownEntry(at, "$number.$n", title, joinedLine(row))))
            }
            rows += IphoneRow.Line("$ROOT.device.$n.state", stateLine(row), IphoneLineLook.QUIET)
        }
        rows += form.input(PASSWORD_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, null)
        // The setting's name, what it does, then how it stands as this device knows it, then a press per choice.
        rows += IphoneRow.Title(LINK_TITLE, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_REQUIRE_LINK_TITLE), true, false)
        rows += IphoneRow.Line(LINK_BODY, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_REQUIRE_LINK_BODY), IphoneLineLook.QUIET)
        rows += IphoneRow.Line(LINK_STATE, IphoneSentences.placeholder(requireLinkState(screen)), IphoneLineLook.QUIET)
        for (next in requireLinkChoices(screen)) rows += requireLinkPress(form, next, appBusy, awaited, actions)
        if (!linkStands) rows += addPress(form, appBusy, awaited, actions)
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy, false, emptyList()) { _, run ->
            actions.closeDevices()
            run.done()
        }
        return rows
    }

    /**
     * Sign this device out for the device of number [number] ([IphoneActions.deviceNumber]), the one press of the menu of
     * its entry [entry] in the row [at], marked destructive: its id carries the number, so that a press drawn before the
     * list changed still means that device. It asks no question first, as on Android: the dialog of the device's menu,
     * titled with the device, is its step. It sends the card's password field, so that it signs out nothing while the
     * field is empty, and is enabled while the engine is not busy and no ask of the card is awaited. The field forgets its
     * text when the work ends, whatever its end.
     */
    private fun revokePress(form: IphoneForm, at: String, entry: String, number: Long, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): IphoneRow.Press {
        val sent = listOf(PASSWORD_FIELD)
        return form.menuPress(at, entry, "$REVOKE.$number", IphoneSentences.placeholder(IphonePlaceholder.DEVICE_REVOKE), true, !appBusy && !awaited, sent) { texts, run ->
            actions.revokeDevice(number, texts[PASSWORD_FIELD].orEmpty()) { run.answered(sent) }
        }
    }

    /**
     * The choices of the setting that new devices must be linked, as Android offers them: only the other state where
     * this device set it in this session ([DevicesScreen.requireLinkKnown]), else both, on first, since the server
     * serves no read of the setting.
     */
    fun requireLinkChoices(screen: DevicesScreen): List<Boolean> = when {
        !screen.requireLinkKnown -> listOf(true, false)
        screen.requireLink -> listOf(false)
        else -> listOf(true)
    }

    /** How the setting stands as this device knows it: not known, on, or off. */
    fun requireLinkState(screen: DevicesScreen): IphonePlaceholder = when {
        !screen.requireLinkKnown -> IphonePlaceholder.DEVICE_REQUIRE_LINK_UNKNOWN
        screen.requireLink -> IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_ON
        else -> IphonePlaceholder.DEVICE_REQUIRE_LINK_IS_OFF
    }

    /**
     * Turn on or Turn off, as [next] says, in Android's second look ([IphoneActions.setRequireLink]). It sends the
     * card's password field, is drawn off by the form while the field is empty, and is enabled while the engine is not
     * busy and no ask of the card is awaited. The field forgets its text when the work ends, whatever its end.
     */
    private fun requireLinkPress(form: IphoneForm, next: Boolean, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): IphoneRow {
        val sent = listOf(PASSWORD_FIELD)
        val id = if (next) LINK_ON else LINK_OFF
        val label = if (next) IphonePlaceholder.DEVICE_REQUIRE_LINK_ON else IphonePlaceholder.DEVICE_REQUIRE_LINK_OFF
        return form.press(id, IphoneSentences.placeholder(label), null, IphonePressStyle.SECOND, !appBusy && !awaited, false, sent) { texts, run ->
            actions.setRequireLink(next, texts[PASSWORD_FIELD].orEmpty()) { run.answered(sent) }
        }
    }

    /**
     * Add a device, in Android's second look ([IphoneActions.startDeviceLink]): it sends no field, and is enabled while
     * the engine is not busy and no ask of the card is awaited. Its answer, where it is not done, is said where the
     * card's other answers are.
     */
    private fun addPress(form: IphoneForm, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): IphoneRow =
        form.press(ADD, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_ADD), null, IphonePressStyle.SECOND, !appBusy && !awaited, false, emptyList()) { _, run ->
            actions.startDeviceLink { run.done() }
        }

    /** This device first, then the rest in the engine's order, as Android lists them. */
    fun inOrder(screen: DevicesScreen): List<DeviceRow> = screen.devices.sortedByDescending { it.current }

    /**
     * The device's name, its platform and, for this device, the mark that it is this one, joined as Android joins them.
     * The name, which the device chose, is drawn as one safe line ([ItemText.label]).
     */
    private fun nameLine(row: DeviceRow): String {
        val mark = if (row.current) PARTS + IphoneText.ph(IphonePlaceholder.DEVICE_THIS_ONE).shown() else ""
        return ItemText.label(row.name) + PARTS + row.platform.wireName + mark
    }

    /** How the device joined, as Android's words choose; a linked device names the device it was linked from. */
    private fun joinedLine(row: DeviceRow): IphoneText = when (row.how) {
        HowDeviceJoined.REGISTERED -> IphoneSentences.placeholder(IphonePlaceholder.DEVICE_JOINED_REGISTERED)
        HowDeviceJoined.PASSWORD -> IphoneSentences.placeholder(IphonePlaceholder.DEVICE_JOINED_PASSWORD)
        HowDeviceJoined.LINKED -> IphoneText.ph(IphonePlaceholder.DEVICE_JOINED_LINKED, ItemText.label(row.linkedFrom))
        HowDeviceJoined.RECOVERED -> IphoneSentences.placeholder(IphonePlaceholder.DEVICE_JOINED_RECOVERED)
        HowDeviceJoined.NOT_KNOWN -> IphoneSentences.placeholder(IphonePlaceholder.DEVICE_JOINED_NOT_KNOWN)
    }

    /** Signed in or not, with the day it was added, the day it was last seen and its client version. */
    private fun stateLine(row: DeviceRow): IphoneText = IphoneText.ph(
        if (row.live) IphonePlaceholder.DEVICE_LIVE else IphonePlaceholder.DEVICE_NOT_LIVE,
        daySlot(row.addedAtMs),
        daySlot(row.lastSeenAtMs),
        ItemText.label(row.clientVersion),
    )
}
