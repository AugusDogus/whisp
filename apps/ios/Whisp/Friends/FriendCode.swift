import AVFoundation
import CoreImage.CIFilterBuiltins
import ImageIO
import os
import SwiftUI
import Vision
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
        FriendCodeCard(username: username, code: addFriendLink(username: username).flatMap(FriendQR.init(link:)))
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
}

/// Finds a whisp code in a photo you took.
enum FriendCodeReader {
  /// The username of the first whisp code in the photo at `url`, read from a
  /// copy at most 2048 px on its long side; nil when there is none. A photo
  /// that can't be read has no code: the review simply offers none.
  nonisolated static func username(inPhotoAt url: URL) async -> String? {
    let options = [
      kCGImageSourceCreateThumbnailFromImageAlways: true,
      kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceThumbnailMaxPixelSize: 2048,
    ] as CFDictionary
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
      let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options)
    else { return nil }
    var request = DetectBarcodesRequest()
    request.symbologies = [.qr]
    do {
      let found = try await request.perform(on: image).lazy.compactMap { $0.payloadString.flatMap(parseAddFriendLink(link:)) }.first
      if let found { return found }
    } catch {
      Logger.camera.info("Vision couldn't read the photo: \(error.localizedDescription, privacy: .public)")
    }
    #if targetEnvironment(simulator)
      // Simulators lack Vision's barcode detector: some throw, others find nothing. Core Image's reads clear codes too.
      let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
      return detector?.features(in: CIImage(cgImage: image)).lazy
        .compactMap { ($0 as? CIQRCodeFeature)?.messageString.flatMap(parseAddFriendLink(link:)) }.first
    #else
      return nil
    #endif
  }
}

/// A whisp code's layout, in modules. Encoded at the highest error correction
/// so scanners recover the data under the flame; `dot(x:y:)` leaves out the
/// three eyes and that cleared center, which are drawn as shapes.
struct FriendQR: Equatable, Sendable {
  let size: Int
  private let bits: [Bool]

  /// White modules around the code, inside the white card.
  static let quiet = 2
  /// A dot's diameter, in modules.
  static let dot = 0.9
  private static let eye = 7

  /// The cleared center's width and height, tall like the flame and odd so it
  /// sits on the middle module.
  var holeWidth: Int { (size * 6 / 25) | 1 }
  var holeHeight: Int { (size * 11 / 25) | 1 }
  /// The flame's height, half a module clear of the hole's edge.
  var flame: Double { Double(holeHeight - 1) }
  /// The top-left module of each eye.
  var eyes: [(x: Int, y: Int)] { [(0, 0), (size - Self.eye, 0), (0, size - Self.eye)] }

  nonisolated init?(link: String) {
    let filter = CIFilter.qrCodeGenerator()
    filter.message = Data(link.utf8)
    filter.correctionLevel = "H"
    guard let output = filter.outputImage, let image = CIContext().createCGImage(output, from: output.extent) else {
      return nil
    }
    let width = image.width
    var pixels = [UInt8](repeating: 255, count: width * image.height)
    let drawn = pixels.withUnsafeMutableBytes { buffer in
      guard
        let context = CGContext(
          data: buffer.baseAddress, width: width, height: image.height, bitsPerComponent: 8, bytesPerRow: width,
          space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)
      else { return false }
      context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: image.height))
      return true
    }
    guard drawn else { return nil }
    // Core Image adds its own quiet border; the top-left eye's corner is the first dark module.
    guard let margin = (0..<width).first(where: { pixels[$0 * width + $0] < 128 }) else { return nil }
    let size = width - 2 * margin
    self.size = size
    bits = (0..<size * size).map { pixels[($0 / size + margin) * width + $0 % size + margin] < 128 }
  }

  func dot(x: Int, y: Int) -> Bool {
    let inHole = (0..<holeWidth).contains(x - (size - holeWidth) / 2) && (0..<holeHeight).contains(y - (size - holeHeight) / 2)
    let inEye = eyes.contains { (0..<Self.eye).contains(x - $0.x) && (0..<Self.eye).contains(y - $0.y) }
    return bits[y * size + x] && !inEye && !inHole
  }

  static func == (lhs: FriendQR, rhs: FriendQR) -> Bool { lhs.bits == rhs.bits }
}

/// A whisp code drawn black: dots for the data, rounded eyes and the flame in the center.
struct FriendQRCode: View {
  let code: FriendQR

  var body: some View {
    Canvas { context, canvas in
      let cell = canvas.width / Double(code.size + 2 * FriendQR.quiet)
      func at(_ modules: Double) -> Double { (modules + Double(FriendQR.quiet)) * cell }
      var dots = Path()
      for y in 0..<code.size {
        for x in 0..<code.size where code.dot(x: x, y: y) {
          let inset = (1 - FriendQR.dot) / 2
          dots.addEllipse(in: CGRect(x: at(Double(x) + inset), y: at(Double(y) + inset), width: cell * FriendQR.dot, height: cell * FriendQR.dot))
        }
      }
      context.fill(dots, with: .color(.black))
      for eye in code.eyes {
        let ring = CGRect(x: at(Double(eye.x) + 0.5), y: at(Double(eye.y) + 0.5), width: 6 * cell, height: 6 * cell)
        context.stroke(Path(roundedRect: ring, cornerRadius: 2 * cell), with: .color(.black), lineWidth: cell)
        let pupil = CGRect(x: at(Double(eye.x) + 2), y: at(Double(eye.y) + 2), width: 3 * cell, height: 3 * cell)
        context.fill(Path(roundedRect: pupil, cornerRadius: cell), with: .color(.black))
      }
      var mark = context.resolve(Image("WhispMark"))
      mark.shading = .color(.black)
      let height = code.flame * cell
      let width = height * mark.size.width / mark.size.height
      let center = at(Double(code.size) / 2)
      context.draw(mark, in: CGRect(x: center - width / 2, y: center - height / 2, width: width, height: height))
    }
  }
}

/// The code on a white card (scanners read dark on light, in either theme),
/// then the @username and what it's for.
struct FriendCodeCard: View {
  let username: String
  let code: FriendQR?

  var body: some View {
    VStack(spacing: 20) {
      Group {
        if let code { FriendQRCode(code: code) } else { Color.white }
      }
      .padding(12)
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
