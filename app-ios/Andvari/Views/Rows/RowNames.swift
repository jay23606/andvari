import AndvariCore
import Foundation

/// Every name of the shared code's rows that the row views use and whose Swift spelling is not certain, behind one
/// accessor each: the views name the shared code's rows through here, so that where Kotlin/Native exports a name in
/// another spelling, one line here is corrected and nothing else. Beside each accessor, a comment gives the other
/// likely spelling.
enum RowNames {
    // MARK: - A row's identity

    /// A row's id, unique within its list. Kotlin's `id`; it crosses as `id`, as another class's `id` already does.
    static func id(_ row: IphoneRow) -> String {
        row.id
    }

    // MARK: - Words

    /// The words of a text as the shared code shows them; a placeholder already carries its marks.
    static func words(_ text: IphoneText) -> String {
        text.shown()
    }

    /// Whether the words are a placeholder that is drawn marked.
    static func isPlaceholder(_ text: IphoneText) -> Bool {
        text.isPlaceholder
        // Other likely spelling: text.isPlaceholder() (a getter crossing as a method)
    }

    // MARK: - Looks, tones, styles and kinds

    static var lookQuiet: IphoneLineLook { IphoneLineLook.quiet }
    static var lookMono: IphoneLineLook { IphoneLineLook.mono }
    static var lookError: IphoneLineLook { IphoneLineLook.error }
    static var lookCaution: IphoneLineLook { IphoneLineLook.caution }

    static var toneCaution: IphoneTone { IphoneTone.caution }
    static var toneError: IphoneTone { IphoneTone.error }

    /// The tones of a count drawn as a tile. Kotlin's `GOOD`, `BAD` and `UNKNOWN`; a `NEUTRAL` count is drawn as every
    /// tone not named here, so it needs no accessor.
    static var tileGood: IphoneTileTone { IphoneTileTone.good }
    static var tileBad: IphoneTileTone { IphoneTileTone.bad }
    static var tileUnknown: IphoneTileTone { IphoneTileTone.unknown }

    static var styleMain: IphonePressStyle { IphonePressStyle.main }
    static var styleSecond: IphonePressStyle { IphonePressStyle.second }
    static var styleQuiet: IphonePressStyle { IphonePressStyle.quiet }
    static var styleDanger: IphonePressStyle { IphonePressStyle.danger }
    static var styleChoice: IphonePressStyle { IphonePressStyle.choice }

    /// Where a press stands: in the top bar at its leading or its trailing edge. Kotlin's `BAR_LEADING` and
    /// `BAR_TRAILING`; other likely spelling: `.bar_leading`, `.bar_trailing`.
    static var placeBarLeading: IphonePressPlace { IphonePressPlace.barLeading }
    static var placeBarTrailing: IphonePressPlace { IphonePressPlace.barTrailing }

    /// What a press drawn as its words in the top bar is, and so where the system puts it: Cancel, a confirming Save or
    /// Done, and Edit. Kotlin's `CANCEL`, `CONFIRM` and `PRIMARY`; no other spelling is likely.
    static var barRoleCancel: IphoneBarRole { IphoneBarRole.cancel }
    static var barRoleConfirm: IphoneBarRole { IphoneBarRole.confirm }
    static var barRolePrimary: IphoneBarRole { IphoneBarRole.primary }

    /// The input kind for a person's name. Kotlin's `NAME`; it may cross as `.name_`, beside the enum's own `name`.
    static var kindName: IphoneInputKind {
        IphoneInputKind.name
        // Other likely spelling: IphoneInputKind.name_
    }

    static var kindEmail: IphoneInputKind { IphoneInputKind.email }
    static var kindUsername: IphoneInputKind { IphoneInputKind.username }
    static var kindAddress: IphoneInputKind { IphoneInputKind.address }
    static var kindNumber: IphoneInputKind { IphoneInputKind.number }
    /// Kotlin's `ONE_TIME_CODE`; other likely spelling: `.one_time_code`.
    static var kindOneTimeCode: IphoneInputKind { IphoneInputKind.oneTimeCode }
    static var kindPassword: IphoneInputKind { IphoneInputKind.password }
    /// Kotlin's `NEW_PASSWORD`: the generated header names it `theNewPassword`, because a name that begins with `new` is renamed for Objective-C.
    static var kindNewPassword: IphoneInputKind { IphoneInputKind.theNewPassword }
    /// Kotlin's `MASTER_PASSWORD`: the master password; other likely spelling: `.master_password`.
    static var kindMasterPassword: IphoneInputKind { IphoneInputKind.masterPassword }
    /// Kotlin's `NEW_MASTER_PASSWORD`: a new master password; named `theNewMasterPassword` as `NEW_PASSWORD` is `theNewPassword`.
    static var kindNewMasterPassword: IphoneInputKind { IphoneInputKind.theNewMasterPassword }
    /// Kotlin's `NO_LEARN`; other likely spelling: `.no_learn`.
    static var kindNoLearn: IphoneInputKind { IphoneInputKind.noLearn }
    /// Kotlin's `SEARCH`: what is typed to find something.
    static var kindSearch: IphoneInputKind { IphoneInputKind.search }

    /// The kinds whose text is a secret: it is never echoed to the shared code, whatever a row says.
    static func isSecret(_ kind: IphoneInputKind) -> Bool {
        kind == kindOneTimeCode || kind == kindPassword || kind == kindNewPassword || kind == kindNoLearn
            || kind == kindMasterPassword || kind == kindNewMasterPassword
    }

    // MARK: - What Swift hands to the shared code

    /// A press of a press, a back or a pick, with the typed texts of exactly the inputs its row sends.
    static func press(_ tap: IphoneTap, typed: [String: String]) {
        tap.press(typed: typed)
    }

    /// The file a press that returns a file makes, as bytes Swift can save; nil when it made none.
    static func file(_ tap: IphoneTap, typed: [String: String]) -> RowFile? {
        guard let made = tap.file(typed: typed) else { return nil }
        return saved(made)
    }

    /// The file a run handed the form, taken once from the list on show; nil when none waits for this list. Kotlin's
    /// `takeFile()`, a function with no argument.
    static func takeFile(_ list: IphoneRowList) -> RowFile? {
        guard let made = list.takeFile() else { return nil }
        return saved(made)
    }

    /// The most bytes the phone may read for a press that asks a file; 0 where its tap may not act. Kotlin's
    /// `fileRoom(): Long`, whose `Long` crosses as `Int64`.
    static func fileRoom(_ tap: IphoneTap) -> Int64 {
        tap.fileRoom()
    }

    /// A chosen file read whole, handed to the shared code once, which may overwrite it with zeros. Kotlin's
    /// `fileChosen(name: String, bytes: ByteArray)`; the bytes cross as a `KotlinByteArray`, filled here byte by byte.
    static func fileChosen(_ tap: IphoneTap, name: String, data: Data) {
        guard data.count <= Int(Int32.max) else {
            fileTooLarge(tap, size: Int64(data.count))
            return
        }
        let bytes = KotlinByteArray(size: Int32(data.count))
        var index: Int32 = 0
        for byte in data {
            bytes.set(index: index, value: Int8(bitPattern: byte))
            index += 1
        }
        tap.fileChosen(name: name, bytes: bytes)
    }

    /// The chosen file is larger than the room. Kotlin's `fileTooLarge(size: Long)`, whose `Long` crosses as `Int64`.
    static func fileTooLarge(_ tap: IphoneTap, size: Int64) {
        tap.fileTooLarge(size: size)
    }

    /// The chosen file could not be read. Kotlin's `fileNotRead()`, a function with no argument.
    static func fileNotRead(_ tap: IphoneTap) {
        tap.fileNotRead()
    }

    /// The number of files the list's form was handed by runs; it changes each time one begins to wait. Kotlin's `Int`
    /// crosses as `Int32`.
    static func fileMark(_ list: IphoneRowList) -> Int32 {
        list.fileMark
    }

    /// A file of the shared code as bytes Swift can save.
    private static func saved(_ made: IphoneFile) -> RowFile {
        let bytes = made.bytes
        // KotlinByteArray: `size` is an Int32, `get(index:)` an Int8. Other likely spelling: bytes.get(index_: ...).
        let count = Int(bytes.size)
        var data = Data(count: count)
        var index = 0
        while index < count {
            data[index] = UInt8(bitPattern: bytes.get(index: Int32(index)))
            index += 1
        }
        made.copied()
        return RowFile(data: data, name: made.name, made: made)
    }

    /// The bytes a picture's row reads at this call, as `Data` for one drawing; nil when it has none to show. Kotlin's
    /// `read: () -> ByteArray?`, a property of a function type, crosses as a block called with no argument; its bytes
    /// cross as a `KotlinByteArray`, read byte by byte as in `saved`. The property crosses as `read`, as the scan row's
    /// does; the block is called as a Swift closure, so no other spelling is likely.
    static func picture(_ row: IphoneRow.Picture) -> Data? {
        guard let bytes = row.read() else { return nil }
        let count = Int(bytes.size)
        var data = Data(count: count)
        var index = 0
        while index < count {
            data[index] = UInt8(bitPattern: bytes.get(index: Int32(index)))
            index += 1
        }
        return data
    }

    /// The clip a press that gives one makes at this call: its text and the seconds after which the copy must be gone;
    /// nil when it made none. `goneAfterMs` is an Int64 of milliseconds.
    static func clip(_ tap: IphoneTap) -> (text: String, goneAfter: TimeInterval)? {
        guard let made = tap.clip() else { return nil }
        return (text: made.text, goneAfter: TimeInterval(made.goneAfterMs) / 1000)
    }

    /// The clip a copy of a stored secret handed the list's form after its ask, taken once from the list on show: its
    /// text, the seconds after which the copy must be gone, and the clip itself, which is told once the text is written;
    /// nil when none waits for this list. Kotlin's `takeClip()`, a function with no argument; `goneAfterMs` is an Int64
    /// of milliseconds, as a press's clip has it.
    static func takeClip(_ list: IphoneRowList) -> (text: String, goneAfter: TimeInterval, clip: IphoneClip)? {
        guard let made = list.takeClip() else { return nil }
        return (text: made.text, goneAfter: TimeInterval(made.goneAfterMs) / 1000, clip: made)
    }

    /// The text of a clip taken from the list is on the pasteboard: the page it was copied on may now say so. Kotlin's
    /// `written()`, a function with no argument.
    static func written(_ clip: IphoneClip) {
        clip.written()
    }

    /// The number of clips the list's form was handed by copies through the ask; it changes each time one begins to
    /// wait. Kotlin's `Int` crosses as `Int32`.
    static func clipMark(_ list: IphoneRowList) -> Int32 {
        list.clipMark
    }

    /// A code the camera read, handed to the scan row's reader.
    static func read(_ row: IphoneRow.Scan, text: String) {
        row.read.read(text: text)
    }

    /// A tick was ticked or cleared: its row's own tap carries the new state.
    static func tick(_ row: IphoneRow.Tick, on: Bool) {
        row.tap.tick(on: on)
    }

    /// A change of an echoed input's text: its row's own tap carries it. An input that is not echoed has no tap.
    static func typed(_ row: IphoneRow.Input, text: String) {
        row.tap?.typed(text: text)
    }

    /// A change of any input's text, handed with nothing of the text: an editor's input tells its editor that it holds
    /// work not saved yet; any other input does nothing. Kotlin's `changed()`, a function with no argument.
    static func changed(_ row: IphoneRow.Input) {
        row.changed()
    }

    /// The text an input starts with, made by the shared code at this call; nil where the input has no start or its
    /// screen has moved on. An input without a start has no tap for it.
    static func start(_ row: IphoneRow.Input) -> String? {
        row.start?.start()
    }

    // MARK: - The screen on show

    /// The rows of the screen on show. Reading them asks the engine nothing, so the root reads them on every pass.
    static func rows(_ screens: IphoneScreens) -> IphoneRowList {
        screens.rows
    }

    /// The key of the sheet a list is drawn in, or nil where it is drawn in none. Kotlin's `sheet: String?`, which
    /// crosses as an optional `String`; no other spelling is likely.
    static func sheet(_ list: IphoneRowList) -> String? {
        list.sheet
    }

    /// The page under a list's sheet, drawn by Kotlin with every shown value hidden; nil exactly while the list is drawn
    /// in no sheet. Kotlin's `sheetBase: IphoneRowList?`; no other spelling is likely.
    static func sheetBase(_ list: IphoneRowList) -> IphoneRowList? {
        list.sheetBase
    }

    // MARK: - The gallery

    /// How many pages the gallery has. Kotlin's `Int` crosses as `Int32`.
    static func galleryPages(_ screens: IphoneScreens) -> Int {
        Int(screens.galleryPages)
    }

    /// One page of the gallery; the shared code takes a page out of range as the nearest one.
    static func gallery(_ screens: IphoneScreens, page: Int) -> IphoneRowList {
        screens.gallery(page: Int32(page))
    }
}
