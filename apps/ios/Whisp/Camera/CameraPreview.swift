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

    var previewLayer: AVCaptureVideoPreviewLayer {
      // `layerClass` guarantees the layer type.
      guard let layer = layer as? AVCaptureVideoPreviewLayer else {
        preconditionFailure("PreviewView.layerClass must be AVCaptureVideoPreviewLayer")
      }
      return layer
    }
  }
}
