import AndvariCore
import Combine
import SwiftUI
import UIKit

#if DEBUG
/// Whether a Debug build draws the new engine's screens: only when it is started with `-AndvariNewEngine`. A Release
/// build compiles none of this: it always draws them and reads no launch argument.
enum NewEngineSwitch {
    static let argument = "-AndvariNewEngine"

    static var isOn: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }
}

/// Whether a Debug build draws the new engine's screens over a made-up app interface in place of the real one, for the
/// app's pictures: started with `-AndvariDemoVault`, over the demo vault, signed in and open; started with
/// `-AndvariDemoFirstRun`, over the made-up first run, signed out; started with `-AndvariDemoKitInSettings`, over a
/// recovery kit just made in Settings, signed in, its page on show over the open vault; started with
/// `-AndvariDemoKitAfterSignUp`, over a new account's first kit right after sign-up, its page on show before the vault
/// opens; started with `-AndvariDemoKitAfterRecovery`, over the new kit right after a recovery with the kit, its page on
/// show before the vault opens. Started with
/// `-AndvariDemoQuickQuestion` beside `-AndvariDemoVault`, the demo vault is built with quick unlock off and the
/// quick-unlock question asked in front of its list, as after the vault's first opening on a phone; without
/// `-AndvariDemoVault` that argument does nothing. Started with `-AndvariDemoOffline` beside `-AndvariDemoVault`, the
/// demo vault is the same, but its pretend server answers nothing from the start, so a save made in it waits to be sent
/// (a UI test pictures an entry that waits so); without `-AndvariDemoVault` that argument does nothing. Started with
/// `-AndvariDemoSessionEnded` beside `-AndvariDemoVault`, the demo vault's session is ended by its pretend server before
/// anything is drawn, so the app opens on the lock screen with the line of that end; without `-AndvariDemoVault` that
/// argument does nothing. Started with `-AndvariDemoSyncHeld` beside `-AndvariDemoVault`, the demo vault is the same,
/// but every sync its pretend server is asked for runs on and never ends, so a pull or Sync now leaves a sync running
/// (a UI test pictures the pull's spinner and the sync mark so); without `-AndvariDemoVault` that argument does nothing.
/// Started with `-AndvariDemoCodeNearZero` beside `-AndvariDemoVault`, the demo vault's own clock, which stands still
/// on the demo's day, stands 26 s on, so a one-time code of a 30 s period has 4 s left (a UI test pictures a code near
/// its period's end so); without `-AndvariDemoVault` that argument does nothing. Started with
/// `-AndvariDemoFirstRunNotice`, over the made-up first run with one notice on its
/// first screen (a recovery that stopped), signed out. Where
/// the bridge hands out no interface (the release framework, which every build that leaves the project links), nothing
/// changes and the app starts as it always does.
/// The choice is made once, before the screen model is built, and holds for the whole process. A Release build compiles
/// none of this.
enum DemoSwitch {
    static let vaultArgument = "-AndvariDemoVault"
    static let firstRunArgument = "-AndvariDemoFirstRun"
    static let kitInSettingsArgument = "-AndvariDemoKitInSettings"
    static let kitAfterSignUpArgument = "-AndvariDemoKitAfterSignUp"
    static let kitAfterRecoveryArgument = "-AndvariDemoKitAfterRecovery"
    static let quickQuestionArgument = "-AndvariDemoQuickQuestion"
    static let offlineArgument = "-AndvariDemoOffline"
    static let sessionEndedArgument = "-AndvariDemoSessionEnded"
    static let syncHeldArgument = "-AndvariDemoSyncHeld"
    static let firstRunNoticeArgument = "-AndvariDemoFirstRunNotice"
    static let codeNearZeroArgument = "-AndvariDemoCodeNearZero"

    /// How far the demo vault's clock stands on with `-AndvariDemoCodeNearZero`: 26 s into a 30 s period.
    static let codeNearZeroMs: Int64 = 26_000

    /// Whether the launch asks for any of the demos: the root then leaves out its Debug marks (the engine's phase and the
    /// control that opens the gallery of rows), so the app's pictures show only what a Release build shows.
    static var isOn: Bool {
        let arguments = ProcessInfo.processInfo.arguments
        return arguments.contains(vaultArgument) || arguments.contains(firstRunArgument) || arguments.contains(kitInSettingsArgument)
            || arguments.contains(kitAfterSignUpArgument) || arguments.contains(kitAfterRecoveryArgument)
            || arguments.contains(firstRunNoticeArgument)
    }

    /// Tell the shared code to build the screen model over the interface the launch asks for, where the bridge hands one.
    @MainActor
    static func apply() {
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains(firstRunArgument) {
            if let app = AndvariBridge.shared.fakeApp(scene: FakeScene.firstRun) {
                _ = IphoneApp.shared.drawOver(app: app)
            }
        } else if arguments.contains(firstRunNoticeArgument) {
            if let app = AndvariBridge.shared.fakeApp(scene: FakeScene.firstRunRecoveryStopped) {
                _ = IphoneApp.shared.drawOver(app: app)
            }
        } else if arguments.contains(kitInSettingsArgument) {
            if let app = AndvariBridge.shared.fakeApp(scene: FakeScene.kitInSettings) {
                _ = IphoneApp.shared.drawOver(app: app)
            }
        } else if arguments.contains(kitAfterSignUpArgument) {
            if let app = AndvariBridge.shared.fakeApp(scene: FakeScene.kitReveal) {
                _ = IphoneApp.shared.drawOver(app: app)
            }
        } else if arguments.contains(kitAfterRecoveryArgument) {
            if let app = AndvariBridge.shared.fakeApp(scene: FakeScene.kitAfterRecovery) {
                _ = IphoneApp.shared.drawOver(app: app)
            }
        } else if arguments.contains(vaultArgument) {
            let asked = arguments.contains(quickQuestionArgument)
            if let app = AndvariBridge.shared.demoApp(samShares: true, quickAskInFront: asked) {
                if arguments.contains(offlineArgument) {
                    app.fakeContent?.setOffline(offline: true)
                }
                if arguments.contains(syncHeldArgument) {
                    app.fakeContent?.holdSyncs(on: true)
                }
                if arguments.contains(codeNearZeroArgument), let content = app.fakeContent {
                    content.nowMs += codeNearZeroMs
                }
                if arguments.contains(sessionEndedArgument) {
                    app.script.sessionEndedByServer()
                }
                _ = IphoneApp.shared.drawOver(app: app)
            }
        }
    }
}
#endif

/// The new engine's root: what the iPhone's screen model in the shared code hands, drawn as it is. On every screen it
/// shows the rows of the screen on show, drawn by `RowListView`; a list drawn in a sheet stands in a sheet over its
/// frozen base, and the sheet carries the privacy cover of its own (`RowSheetHost`). The rows are read from the shared code again on every
/// pass of this view, so every change the model reports (its `revision` grows) draws them anew; no list is kept here.
/// Where the model could not be built, the shared code's one line for that is shown. The app's events (its scene's
/// phases, every touch in the window, a link it is opened with, its protected data becoming readable, its end) go to
/// the model as they come. Whenever the scene is not active, the privacy cover hides everything drawn here, in every
/// build, so the app switcher never shows the vault. A Debug build also shows the engine's phase and, under the line
/// for a model that could not be built, why; a symbol control opens the gallery of rows in its place (and a start with
/// `-AndvariRowGallery` opens on it). Started over a demo, it shows neither the phase nor that control. A Release build
/// has none of these.
struct NewRootView: View {
    @StateObject private var model = IphoneModel.shared
    @Environment(\.scenePhase) private var scenePhase
    #if DEBUG
    @State private var showingRows = RowGallerySwitch.isOn
    #endif

    var body: some View {
        Group {
            #if DEBUG
            if showingRows {
                RowGalleryView(model: model) {
                    showingRows = false
                }
                // The root's screen is drawn again in the gallery's place: the model hears it once, as at a start.
                .onDisappear {
                    model.drawn()
                }
            } else {
                root
            }
            #else
            root
            #endif
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityHidden(model.kitCovered)
        .overlay {
            if model.kitCovered {
                Color(uiColor: .systemBackground)
                    .ignoresSafeArea()
                    .accessibilityIdentifier("new-root-kit-cover")
            }
        }
        // Over the kit's cover and everything else, whenever the scene is not active, as the earlier root did.
        .privacyShield()
        .background {
            // Every touch in the window, in sheets too, counts as use; the watcher takes part in none of them.
            ActivityWatcher(onActivity: { model.touched() })
        }
        .onAppear {
            drawnUnlessGallery()
        }
        .onChange(of: model.revision) { _, _ in
            drawnUnlessGallery()
        }
        .onChange(of: scenePhase) { old, new in
            model.sceneChanged(from: old, to: new)
        }
        .onOpenURL { url in
            model.opened(url)
        }
        .onReceive(
            NotificationCenter.default
                .publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)
                .receive(on: DispatchQueue.main)
        ) { _ in
            model.protectedDataBecameAvailable()
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willTerminateNotification)) { _ in
            model.close()
        }
    }

    /// The model hears that its screen was drawn, and what it asks by itself follows from that (a quick unlock asked of
    /// a face on the lock screen, above all). A Debug build that shows the gallery of rows in the root's place has drawn
    /// none of the model's screens, so it says nothing: a quick unlock asked over the gallery made the scene inactive,
    /// and the privacy cover then stood over the gallery and took its touches (round 89, N9fSecretTypingTests, after a
    /// test that left the vault locked with quick unlock on). The gallery's closing says it, as above.
    private func drawnUnlessGallery() {
        #if DEBUG
        if showingRows { return }
        #endif
        model.drawn()
    }

    private var root: some View {
        // The rows are read once on this pass, never kept: the list's own view forgets typed texts under a new screen
        // key, and a list drawn in a sheet stands over its frozen base (`RowSheetHost`).
        let shown = model.rowScreens.map { (screens: $0, list: RowNames.rows($0)) }
        #if DEBUG
        // While a sheet stands, nothing live is left in the root under it: the Debug marks go with the base's inputs.
        let sheetStands = shown.map { RowNames.sheet($0.list) != nil } ?? false
        #endif
        return VStack(spacing: 0) {
            if let line = model.notBuilt {
                VStack(spacing: 8) {
                    Text(verbatim: line)
                        .accessibilityIdentifier("new-root-not-built-line")
                    #if DEBUG
                    if let reason = model.notBuiltReason {
                        Text(verbatim: reason)
                            .font(.footnote.monospaced())
                            .accessibilityIdentifier("new-root-not-built")
                    }
                    #endif
                }
                .padding()
            } else {
                #if DEBUG
                if !DemoSwitch.isOn && !sheetStands {
                    if let phase = model.phaseName {
                        Text(verbatim: phase)
                            .font(.footnote.monospaced())
                            .accessibilityIdentifier("new-root-phase")
                            .padding(.vertical, 8)
                    }
                }
                #endif
                if let shown {
                    RowSheetHost(list: shown.list, screens: shown.screens, kitCovered: model.kitCovered)
                } else {
                    Spacer()
                }
                #if DEBUG
                if !DemoSwitch.isOn && !sheetStands {
                    Button {
                        showingRows = true
                    } label: {
                        Image(systemName: "rectangle.grid.1x2")
                    }
                    .accessibilityIdentifier("new-root-rows-gallery")
                    .padding(.vertical, 12)
                }
                #endif
            }
        }
    }
}
