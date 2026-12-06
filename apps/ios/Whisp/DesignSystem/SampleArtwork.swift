import SwiftUI
import UIKit

/// Rendered stand-in photos for the camera's sample source (previews, tests,
/// and the Simulator, which has no camera).
enum SampleArtwork {
  @MainActor
  static func photo(seed: Int) -> Data? {
    let renderer = ImageRenderer(content: Scene(seed: seed).frame(width: 1080, height: 1920))
    renderer.scale = 1
    return renderer.uiImage?.jpegData(compressionQuality: 0.9)
  }

  /// A dusk landscape whose palette shifts with `seed`.
  struct Scene: View {
    var seed = 0

    var body: some View {
      let palettes: [[Color]] = [
        [.init(red: 0.10, green: 0.11, blue: 0.30), .init(red: 0.95, green: 0.45, blue: 0.35), .init(red: 1.0, green: 0.78, blue: 0.45)],
        [.init(red: 0.05, green: 0.20, blue: 0.30), .init(red: 0.30, green: 0.70, blue: 0.75), .init(red: 0.95, green: 0.90, blue: 0.70)],
        [.init(red: 0.20, green: 0.08, blue: 0.25), .init(red: 0.75, green: 0.30, blue: 0.60), .init(red: 1.0, green: 0.60, blue: 0.50)],
      ]
      let colors = palettes[abs(seed) % palettes.count]
      return GeometryReader { proxy in
        let size = proxy.size
        ZStack {
          LinearGradient(colors: colors, startPoint: .top, endPoint: .bottom)
          Circle()
            .fill(.white.opacity(0.85))
            .frame(width: size.width * 0.32)
            .blur(radius: 6)
            .position(x: size.width * 0.62, y: size.height * 0.56)
          Ridge(height: 0.30, phase: 0.2)
            .fill(colors[0].opacity(0.75))
          Ridge(height: 0.20, phase: 1.4)
            .fill(colors[0])
        }
      }
    }
  }

  private struct Ridge: Shape {
    var height: CGFloat
    var phase: CGFloat

    func path(in rect: CGRect) -> Path {
      var path = Path()
      let base = rect.maxY - rect.height * height
      path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
      for step in stride(from: 0, through: 1, by: 0.02) {
        let x = rect.minX + rect.width * step
        let y = base - sin(step * 7 + phase) * rect.height * 0.035 - sin(step * 17 + phase * 2) * rect.height * 0.012
        path.addLine(to: CGPoint(x: x, y: y))
      }
      path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
      path.closeSubpath()
      return path
    }
  }
}

#Preview {
  SampleArtwork.Scene(seed: 0).ignoresSafeArea()
}
