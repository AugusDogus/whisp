import AVFoundation
import CoreImage.CIFilterBuiltins
import SwiftUI
import VisionKit
import WhispCore

/// Your whisp code: a QR of `whisp://add/<username>` that a friend scans in
/// whisp to find you.
struct FriendCodeSheet: View {
  let username: String
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      ScrollView {
        FriendCodeCard(username: username, image: addFriendLink(username: username).flatMap(Self.qrImage))
          .padding(.horizontal, 32)
          .padding(.vertical, 24)
      }
      .navigationTitle("My Code")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(role: .close) { dismiss() }
        }
      }
    }
  }

  /// Black modules on white, one pixel per module; draw it without interpolation.
  nonisolated static func qrImage(for link: String) -> CGImage? {
    let filter = CIFilter.qrCodeGenerator()
    filter.message = Data(link.utf8)
    filter.correctionLevel = "M"
    guard let output = filter.outputImage else { return nil }
    return CIContext().createCGImage(output, from: output.extent)
  }
}

/// The code on a white card (scanners read dark on light, in either theme),
/// then the @username and what it's for.
struct FriendCodeCard: View {
  let username: String
  let image: CGImage?

  var body: some View {
    VStack(spacing: 20) {
      Group {
        if let image {
          Image(decorative: image, scale: 1).interpolation(.none).resizable().scaledToFit()
        } else {
          Color.white
        }
      }
      .padding(16)
      .aspectRatio(1, contentMode: .fit)
      .frame(maxWidth: 280)
      .background(.white, in: .rect(cornerRadius: 28))
      .accessibilityElement()
      .accessibilityLabel("Your whisp code for @\(username)")
      .accessibilityAddTraits(.isImage)
      VStack(spacing: 4) {
        Text("@\(username)").font(.title2.weight(.bold)).lineLimit(1)
        Text("Friends scan this in whisp to add you.")
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
      }
    }
    .frame(maxWidth: .infinity)
  }
}

/// Scans a friend's whisp code with the camera. Calls `found` with their
/// username and closes; any other code says so and keeps looking.
struct FriendCodeScanner: View {
  let found: (String) -> Void
  @Environment(\.dismiss) private var dismiss
  @Environment(\.openURL) private var openURL
  @State private var state: ScannerState = .checking
  @State private var notACode = false

  enum ScannerState: Equatable {
    case checking, scanning, denied, unavailable
  }

  var body: some View {
    NavigationStack {
      content
        .navigationTitle("Scan Code")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button(role: .close) { dismiss() }
          }
        }
    }
    .task { state = await Self.prepare() }
    .sensoryFeedback(.warning, trigger: notACode) { _, new in new }
  }

  @ViewBuilder
  private var content: some View {
    switch state {
    case .checking:
      Color.black.ignoresSafeArea()
    case .scanning:
      CodeScannerView { payload in
        if let username = parseAddFriendLink(link: payload) {
          found(username)
          dismiss()
        } else {
          withAnimation { notACode = true }
        }
      } failed: {
        state = .unavailable
      }
      .ignoresSafeArea()
      .overlay(alignment: .bottom) {
        if notACode {
          Text("That's not a whisp code")
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .glassEffect(.regular, in: .capsule)
            .padding(.bottom, 32)
            .transition(.opacity)
            .accessibilityAddTraits(.updatesFrequently)
        }
      }
    case .denied:
      EmptyState(
        systemImage: "camera.fill", title: "whisp needs your camera",
        message: "Allow camera access in Settings to scan codes."
      ) {
        Button("Open Settings") {
          if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        .buttonStyle(.glass)
      }
      .padding(32)
    case .unavailable:
      EmptyState(
        systemImage: "qrcode.viewfinder", title: "Couldn't open the scanner",
        message: "Type their @username instead."
      ) { EmptyView() }
      .padding(32)
    }
  }

  /// Asks for the camera the first time; the capture permission string covers it.
  private static func prepare() async -> ScannerState {
    guard DataScannerViewController.isSupported else { return .unavailable }
    switch AVCaptureDevice.authorizationStatus(for: .video) {
    case .authorized: break
    case .notDetermined:
      guard await AVCaptureDevice.requestAccess(for: .video) else { return .denied }
    default: return .denied
    }
    return DataScannerViewController.isAvailable ? .scanning : .unavailable
  }
}

/// VisionKit's live QR scanner. Reports each new code's text once.
private struct CodeScannerView: UIViewControllerRepresentable {
  let scanned: (String) -> Void
  let failed: () -> Void

  func makeUIViewController(context: Context) -> DataScannerViewController {
    let scanner = DataScannerViewController(
      recognizedDataTypes: [.barcode(symbologies: [.qr])], qualityLevel: .balanced,
      recognizesMultipleItems: false, isHighFrameRateTrackingEnabled: false, isHighlightingEnabled: true)
    scanner.delegate = context.coordinator
    return scanner
  }

  func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {
    context.coordinator.parent = self
    guard !scanner.isScanning, !context.coordinator.didStart else { return }
    context.coordinator.didStart = true
    do {
      try scanner.startScanning()
    } catch {
      // Not during this view update: it changes the parent's state.
      let failed = failed
      Task { failed() }
    }
  }

  static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
    scanner.stopScanning()
  }

  func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

  @MainActor
  final class Coordinator: NSObject, DataScannerViewControllerDelegate {
    var parent: CodeScannerView
    var didStart = false

    init(parent: CodeScannerView) { self.parent = parent }

    func dataScanner(
      _ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]
    ) {
      for case .barcode(let code) in addedItems {
        if let payload = code.payloadStringValue { parent.scanned(payload) }
      }
    }

    func dataScanner(_ dataScanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
      parent.failed()
    }
  }
}
