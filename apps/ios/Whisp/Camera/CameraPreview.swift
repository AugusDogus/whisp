@preconcurrency import AVFoundation
import SwiftUI

/// Full-bleed live viewfinder. A single tap focuses and meters there
/// (Expo `useCameraFocus`), reported in capture-device coordinates.
struct CameraPreview: UIViewRepresentable {
  let session: AVCaptureSession
  var onFocus: (CGPoint) -> Void = { _ in }

  func makeUIView(context: Context) -> PreviewView {
    let view = PreviewView()
    view.previewLayer.videoGravity = .resizeAspectFill
    view.previewLayer.session = session
    view.isAccessibilityElement = true
    view.accessibilityTraits = .image
    view.accessibilityLabel = "Camera viewfinder"
    let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
    // Leave double taps to SwiftUI (they flip the camera).
    tap.cancelsTouchesInView = false
    view.addGestureRecognizer(tap)
    return view
  }

  func updateUIView(_ view: PreviewView, context: Context) {
    context.coordinator.onFocus = onFocus
  }

  func makeCoordinator() -> Coordinator { Coordinator(onFocus: onFocus) }

  @MainActor
  final class Coordinator: NSObject {
    var onFocus: (CGPoint) -> Void

    init(onFocus: @escaping (CGPoint) -> Void) {
      self.onFocus = onFocus
    }

    @objc func tapped(_ recognizer: UITapGestureRecognizer) {
      guard let view = recognizer.view as? PreviewView else { return }
      let point = view.previewLayer.captureDevicePointConverted(fromLayerPoint: recognizer.location(in: view))
      onFocus(point)
    }
  }

  final class PreviewView: UIView {
    override static var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }

    /// Keeps the picture upright as the interface turns (iPad).
    override func layoutSubviews() {
      super.layoutSubviews()
      guard let connection = previewLayer.connection, let scene = window?.windowScene else { return }
      let angle = CameraRotation.angle(for: scene.effectiveGeometry.interfaceOrientation)
      if connection.isVideoRotationAngleSupported(angle), connection.videoRotationAngle != angle {
        connection.videoRotationAngle = angle
      }
    }

    var previewLayer: AVCaptureVideoPreviewLayer {
      // `layerClass` guarantees the layer type.
      guard let layer = layer as? AVCaptureVideoPreviewLayer else {
        preconditionFailure("PreviewView.layerClass must be AVCaptureVideoPreviewLayer")
      }
      return layer
    }
  }
}

/// The capture connection's rotation that keeps pictures upright in the
/// current interface orientation. iPhone is portrait only (90); iPad turns
/// with the device. Same mapping as `AVCaptureVideoOrientation`.
enum CameraRotation {
  static func angle(for orientation: UIInterfaceOrientation) -> CGFloat {
    switch orientation {
    case .landscapeRight: 0
    case .portraitUpsideDown: 270
    case .landscapeLeft: 180
    case .portrait, .unknown: 90
    @unknown default: 90
    }
  }

  /// For the scene on screen; portrait when there is none.
  @MainActor static func current() -> CGFloat {
    let scene = UIApplication.shared.connectedScenes.lazy.compactMap { $0 as? UIWindowScene }
      .first { $0.activationState == .foregroundActive }
    return angle(for: scene?.effectiveGeometry.interfaceOrientation ?? .portrait)
  }
}
