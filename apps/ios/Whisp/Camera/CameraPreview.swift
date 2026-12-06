@preconcurrency import AVFoundation
import SwiftUI

/// Full-bleed live viewfinder.
struct CameraPreview: UIViewRepresentable {
  let session: AVCaptureSession

  func makeUIView(context: Context) -> PreviewView {
    let view = PreviewView()
    view.previewLayer.videoGravity = .resizeAspectFill
    view.previewLayer.session = session
    view.isAccessibilityElement = true
    view.accessibilityTraits = .image
    view.accessibilityLabel = "Camera viewfinder"
    return view
  }

  func updateUIView(_ view: PreviewView, context: Context) {}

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
