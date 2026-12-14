import AndvariCore
import AVFoundation
import SwiftUI
import VisionKit

/// Whether this phone's camera may be opened to read a QR code. It may where the phone has a data scanner and the
/// camera is either not asked for yet (the system asks at the first opening) or granted with the scanner free to run.
/// Denied, restricted, no scanner (as on the simulator) or a scanner that may not run now: it may not.
@MainActor
enum RowScanCamera {
    static func access() -> AVAuthorizationStatus {
        AVCaptureDevice.authorizationStatus(for: .video)
    }

    static func usable(_ access: AVAuthorizationStatus) -> Bool {
        #if DEBUG
        if CameraStandIn.isOn { return true }
        #endif
        guard DataScannerViewController.isSupported else { return false }
        switch access {
        case .notDetermined:
            return true
        case .authorized:
            return DataScannerViewController.isAvailable
        default:
            return false
        }
    }

    /// The line that says why the camera may not be opened, exactly where [usable] says it may not. No data scanner, a
    /// granted camera whose scanner may not run now, a camera the system restricts for this app (the person cannot
    /// change that in Settings) and a state this code does not know all give the no-camera line: it promises nothing
    /// the person cannot do. A camera denied gives the not-allowed line. A camera not asked for yet gives nil, as does
    /// a granted camera whose scanner may run: the camera may be opened.
    static func refusal(_ access: AVAuthorizationStatus) -> IphonePlaceholder? {
        #if DEBUG
        if CameraStandIn.isOn { return nil }
        #endif
        guard DataScannerViewController.isSupported else { return IphonePlaceholder.scanNoCamera }
        switch access {
        case .notDetermined:
            return nil
        case .authorized:
            return DataScannerViewController.isAvailable ? nil : IphonePlaceholder.scanNoCamera
        case .denied:
            return IphonePlaceholder.scanNotAllowed
        default:
            return IphonePlaceholder.scanNoCamera
        }
    }
}

#if DEBUG
/// A Debug build started with `-AndvariCameraStandIn` on a phone with no data scanner (every simulator) opens the
/// camera's sheet over a stand-in for the camera's PICTURE, so that the UI tests can reach what the sheet draws around
/// and over it: the press is on, the sheet opens without asking for the camera, and `RowScanSheet` draws
/// `CameraStandInPicture` where `RowScanReader` would stand. Only the picture is replaced: the cover over it while the
/// screen is captured, its accessibility and the capture source are the Release code. It reads nothing and hands
/// nothing on. Where the phone has a data scanner the argument does nothing. A Release build compiles none of this.
enum CameraStandIn {
    static let argument = "-AndvariCameraStandIn"

    @MainActor
    static var isOn: Bool {
        !DataScannerViewController.isSupported && ProcessInfo.processInfo.arguments.contains(argument)
    }
}

/// The stand-in for the camera's picture: a plain dark field with a camera symbol, the size the picture takes. Its field
/// is the same kind of view as the real scanner's root view, a `RowUnreadView`, whose whole subtree stays out of the
/// accessibility tree; the UI tests read that on this view, not on VisionKit's own views, which no simulator has. Round 91
/// found the symbol listed, labelled Screenshot, under SwiftUI's `.accessibilityHidden(true)`, and round 92 found it
/// still listed under a plain UIView's two hiding flags. The symbol keeps the identifier the capture test looks for, so
/// that test still sees it if the hiding ever fails.
struct CameraStandInPicture: UIViewRepresentable {
    func makeUIView(context: Context) -> UIView {
        let field = RowUnreadView()
        field.backgroundColor = .black
        let symbol = UIImageView(image: UIImage(systemName: "camera.viewfinder"))
        symbol.accessibilityIdentifier = "camera.viewfinder"
        symbol.tintColor = .gray
        symbol.preferredSymbolConfiguration = UIImage.SymbolConfiguration(textStyle: .largeTitle)
        symbol.translatesAutoresizingMaskIntoConstraints = false
        field.addSubview(symbol)
        NSLayoutConstraint.activate([
            symbol.centerXAnchor.constraint(equalTo: field.centerXAnchor),
            symbol.centerYAnchor.constraint(equalTo: field.centerYAnchor),
        ])
        return field
    }

    func updateUIView(_ field: UIView, context: Context) {}
}
#endif

extension RowLook {
    /// The frame of the camera's place on a page: its corner radius and the width of its gold border.
    static let scanFrameRadius: CGFloat = 12
    static let scanFrameBorder: CGFloat = 2
}

/// The scan row's press: a symbol in a gold frame that opens the camera in a sheet. It is drawn off while the row is off, while the
/// system's question about the camera is up, and wherever the camera may not be opened. The first QR code the camera
/// reads in one opening is handed once to [read], on the main thread, and the sheet closes; a code read after that, a
/// code read once the sheet has closed or once the row is off, reaches nobody. Closing the sheet hands nothing. What is
/// read is never logged, kept, copied or shown: it passes from the scanner to [read] as a local. Under the press, one
/// quiet line says why the camera cannot be used while that holds: not allowed, no camera andvari can use, or, after an
/// opening whose scanner refused to start, a camera that did not start, until the next press. While the camera may be
/// opened and has not failed, nothing stands there.
struct RowScanPress: View {
    /// The words a screen reader says for the press: the row's own label.
    let label: String
    let enabled: Bool
    /// What the camera reads is a recovery kit: its sheet covers the camera's picture while the screen is captured.
    var kitCode = false
    let read: (String) -> Void

    @State private var access = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var open = false
    @State private var asking = false
    @State private var onScreen = false
    @State private var on = false
    @State private var failed = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button {
                press()
            } label: {
                Image(systemName: "qrcode.viewfinder")
                    .font(.title2)
                    .foregroundStyle(Palette.ink)
                    .frame(maxWidth: .infinity, minHeight: 32)
                    .padding(12)
                    .overlay(
                        RoundedRectangle(cornerRadius: RowLook.scanFrameRadius, style: .continuous)
                            .strokeBorder(Palette.gold, lineWidth: RowLook.scanFrameBorder)
                    )
                    .contentShape(Rectangle())
                    .opacity(canOpen ? 1 : 0.5)
            }
            .buttonStyle(.plain)
            .disabled(!canOpen)
            .accessibilityLabel(label)
            .sheet(isPresented: $open) {
                RowScanSheet(kitCode: kitCode, found: { text in handed(text) }, unable: {
                    open = false
                    failed = true
                }, stop: {
                    open = false
                })
            }
            if let why = why {
                RowWords(text: IphoneSentences.shared.placeholder(placeholder: why), font: .footnote, color: Palette.inkDim)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .onAppear {
            onScreen = true
            on = enabled
            access = RowScanCamera.access()
        }
        .onDisappear {
            // The row left the screen: the sheet closes, and with it the camera.
            onScreen = false
            open = false
        }
        .onChange(of: enabled) { _, now in
            on = now
            if !now {
                open = false
            }
        }
    }

    private var canOpen: Bool {
        enabled && !asking && RowScanCamera.usable(access)
    }

    /// The line under the press: why the camera may not be opened, else a camera that did not start, else none.
    private var why: IphonePlaceholder? {
        if let refused = RowScanCamera.refusal(access) {
            return refused
        }
        return failed ? IphonePlaceholder.scanCameraFailed : nil
    }

    /// Opens the sheet where the camera is granted. Where it was never asked for, the system asks first, and the sheet
    /// opens only if it was granted while the row is still on the screen and on. A press takes away the line of a camera
    /// that did not start.
    private func press() {
        guard on, onScreen, !asking, !open else { return }
        failed = false
        #if DEBUG
        if CameraStandIn.isOn {
            open = true
            return
        }
        #endif
        access = RowScanCamera.access()
        switch access {
        case .authorized:
            if RowScanCamera.usable(access) {
                open = true
            }
        case .notDetermined:
            asking = true
            Task { @MainActor in
                let granted = await AVCaptureDevice.requestAccess(for: .video)
                asking = false
                access = RowScanCamera.access()
                if granted, on, onScreen, RowScanCamera.usable(access) {
                    open = true
                }
            }
        default:
            break
        }
    }

    /// The first code of an opening. The sheet is marked closed before the hand, so a second code of the same opening,
    /// even one that came while the row's reader runs, finds it closed and is dropped.
    private func handed(_ text: String) {
        guard open else { return }
        open = false
        guard on, onScreen else { return }
        read(text)
    }
}

/// The sheet of the camera. The camera runs only while the scene is in front; behind, it stops and a plain cover
/// hides the last picture, the line and the control from the app switcher, and in front again it runs again unless it
/// has read its code. A line above the camera's picture says where to point it; a control below the picture closes the
/// sheet and hands nothing, as a swipe down does. Neither stands over the picture, and a screen reader reads both.
/// Where the camera reads a recovery kit ([kitCode]), a kit held up to it is the kit on screen: while the screen is
/// captured (`ScreenCapture`), a plain cover with the kit's hidden line stands over the picture and the picture is out
/// of the accessibility tree; the camera goes on reading under it, since a read hands the code on and never draws it.
/// When the capture ends, the cover goes and the picture is back.
struct RowScanSheet: View {
    var kitCode = false
    let found: (String) -> Void
    let unable: () -> Void
    let stop: () -> Void

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var capture = ScreenCapture.shared

    var body: some View {
        VStack(spacing: 0) {
            RowWords(text: IphoneSentences.shared.placeholder(placeholder: IphonePlaceholder.scanPoint), font: .subheadline, color: Palette.inkDim)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
            picture
                // The picture itself is never in the accessibility tree. Its one image element, with its own spoken name
                // (so that UI tests see it by its identifier; an element with no label is not announced), is a view of
                // its own laid over it that exists only while the picture is not covered: on iOS 26 a hidden flag that
                // changes while the sheet stands did not take the picture out of the tree (round 90, the kit-capture
                // job: the picture and its symbol still listed 5 s after the cover). The scanner runs on underneath.
                .accessibilityHidden(true)
                .overlay {
                    if !covered {
                        // Touches pass through to the scanner beneath (its pinch to zoom, a tap on a highlighted code).
                        Color.clear
                            .allowsHitTesting(false)
                            .accessibilityElement()
                            .accessibilityLabel(RowNames.words(IphoneSentences.shared.placeholder(placeholder: IphonePlaceholder.scanCameraView)))
                            .accessibilityAddTraits(.isImage)
                            .accessibilityIdentifier("scan.preview")
                    }
                }
                .overlay {
                    if covered {
                        ZStack {
                            Palette.background
                            RowWords(text: IphoneSentences.shared.placeholder(placeholder: IphonePlaceholder.kitHiddenWhileCaptured), font: .body, color: Palette.ink)
                                .multilineTextAlignment(.center)
                                .padding(24)
                        }
                    }
                }
            Button {
                // The opening is marked closed first, so a code read while the sheet goes down is dropped.
                stop()
                dismiss()
            } label: {
                RowWords(text: IphoneSentences.shared.placeholder(placeholder: IphonePlaceholder.scanStop), font: .body.weight(.semibold), color: Palette.ink)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(RowPressLook(style: RowNames.styleSecond))
            .padding(16)
        }
        .background(Palette.background)
        .overlay {
            if scenePhase != .active {
                Palette.background
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
            }
        }
    }

    /// The camera's picture: VisionKit's scanner, or, in a Debug build with no data scanner started for the tests,
    /// its stand-in (`CameraStandIn`).
    @ViewBuilder
    private var picture: some View {
        #if DEBUG
        if CameraStandIn.isOn {
            CameraStandInPicture()
        } else {
            RowScanReader(running: scenePhase == .active, found: found, unable: unable)
        }
        #else
        RowScanReader(running: scenePhase == .active, found: found, unable: unable)
        #endif
    }

    /// The camera's picture is covered: it reads a recovery kit and the screen is captured.
    private var covered: Bool {
        kitCode && capture.isCaptured
    }
}

/// VisionKit's data scanner, set to QR codes only, one at a time. It scans while [running] says so and its code is not
/// read yet; it stops when the sheet closes. A scanner that refuses to start closes the sheet through [unable].
struct RowScanReader: UIViewControllerRepresentable {
    let running: Bool
    let found: (String) -> Void
    let unable: () -> Void

    func makeUIViewController(context: Context) -> RowScanHost {
        RowScanHost()
    }

    func updateUIViewController(_ host: RowScanHost, context: Context) {
        host.take(found: found, unable: unable)
        host.run(running)
    }
}

/// The camera's own controller. It owns VisionKit's scanner as its child and is the scanner's delegate: it takes the
/// first QR code that carries text, stops the scanner, and hands the text on once. It keeps no text. The scanner runs
/// only while it is asked to run, its code is not read yet and the host's view is in a window; it stops as soon as that
/// view leaves its window, as when the sheet closes, and while the view is out of a window it hands nothing. Back in a
/// window it runs again unless it has read its code. When the host itself goes, the scanner is stopped on the main
/// actor and, its delegate being weak, can reach nobody.
@MainActor
final class RowScanHost: UIViewController, DataScannerViewControllerDelegate {
    private let scanner: DataScannerViewController
    private var found: (String) -> Void = { _ in }
    private var unable: () -> Void = {}
    private var wanted = false
    private var shown = false
    private var done = false

    init() {
        scanner = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced,
            recognizesMultipleItems: false,
            isHighFrameRateTrackingEnabled: false,
            isHighlightingEnabled: true
        )
        super.init(nibName: nil, bundle: nil)
        scanner.delegate = self
    }

    required init?(coder: NSCoder) {
        return nil
    }

    deinit {
        // A deinitializer is not isolated to the main actor, so it touches no state of the host: it hands the scanner,
        // which belongs to the main actor and may cross to it, to the main actor to be stopped there.
        let scanner = scanner
        Task { @MainActor in
            scanner.stopScanning()
        }
    }

    override func loadView() {
        let frame = RowScanFrame()
        frame.host = self
        // Nothing of the camera's picture is in the accessibility tree, whatever SwiftUI makes of a hidden flag above it
        // (round 91: a picture under SwiftUI's `.accessibilityHidden(true)` was still listed) and whatever VisionKit puts
        // inside: the frame is a `RowUnreadView`, which reports no element and no child at all (round 92: a plain view's
        // two hiding flags still let a child be listed). The sheet's one image element, laid over the picture while it is
        // not covered, carries its spoken name.
        view = frame
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        addChild(scanner)
        let inner: UIView = scanner.view
        inner.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(inner)
        NSLayoutConstraint.activate([
            inner.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            inner.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            inner.topAnchor.constraint(equalTo: view.topAnchor),
            inner.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        scanner.didMove(toParent: self)
    }

    /// The newest hand for a read code and for a scanner that refuses to start.
    func take(found: @escaping (String) -> Void, unable: @escaping () -> Void) {
        self.found = found
        self.unable = unable
    }

    /// Whether the sheet wants the camera now.
    func run(_ wanted: Bool) {
        self.wanted = wanted
        apply()
    }

    /// Told by the host's view each time it enters or leaves a window.
    fileprivate func placed(inWindow: Bool) {
        shown = inWindow
        apply()
    }

    /// Scans while wanted, not read yet and in a window; otherwise stops if scanning. A start that throws is told by
    /// closing the sheet, after the current pass; nothing was read.
    private func apply() {
        if wanted, !done, shown {
            if !scanner.isScanning {
                do {
                    try scanner.startScanning()
                } catch {
                    let close = unable
                    DispatchQueue.main.async {
                        close()
                    }
                }
            }
        } else if scanner.isScanning {
            scanner.stopScanning()
        }
    }

    func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
        guard !done, shown else { return }
        for item in addedItems {
            if case let .barcode(barcode) = item, let payload = barcode.payloadStringValue {
                done = true
                dataScanner.stopScanning()
                found(payload)
                return
            }
        }
    }
}

/// The host's own view. UIKit tells every view when it enters or leaves a window; this one passes that on to its host,
/// which it does not keep alive. Nothing in it is ever read out (`RowUnreadView`).
final class RowScanFrame: RowUnreadView {
    weak var host: RowScanHost?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        host?.placed(inWindow: window != nil)
    }
}

/// A view whose whole subtree stays out of the accessibility tree, as the camera's picture must: it is no element itself,
/// hides its children, and, as an accessibility container, reports none at all, so neither a screen reader nor UI tests
/// can reach a view inside it, whatever sets its flags (SwiftUI's bridge for a UIKit view reads the container's answers;
/// round 92 found a child of a plain view with both hiding flags still listed). Setting either flag changes nothing.
class RowUnreadView: UIView {
    override var isAccessibilityElement: Bool {
        get { false }
        set {}
    }

    override var accessibilityElementsHidden: Bool {
        get { true }
        set {}
    }

    override var accessibilityElements: [Any]? {
        get { [] }
        set {}
    }

    override func accessibilityElementCount() -> Int {
        0
    }

    override func accessibilityElement(at index: Int) -> Any? {
        nil
    }

    override func index(ofAccessibilityElement element: Any) -> Int {
        NSNotFound
    }
}
