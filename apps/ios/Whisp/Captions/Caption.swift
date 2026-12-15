import CoreGraphics
import Foundation
import UIKit

/// A full-width caption bar over a capture, as in the Expo caption editor:
/// white 18 pt text, centered, on a 60% black bar. Captions are drawn into
/// the photo or video pixels before sending (`CaptionRenderer`).
struct Caption: Identifiable, Hashable, Sendable {
  let id: UUID
  var text: String
  /// Top edge as a fraction of the canvas height (0 = top).
  var y: CGFloat
  #if DEBUG
    var style: Stamp.Style?
    var ink: Markup.Ink = .white
  #endif

  init(id: UUID = UUID(), text: String = "", y: CGFloat) {
    self.id = id
    self.text = text
    self.y = y
  }

  var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

  /// The bar on `canvas` (points), as `CaptionRenderer.overlay` draws it.
  func bar(in canvas: CGSize) -> CGRect {
    CGRect(
      x: 0, y: y * canvas.height, width: canvas.width,
      height: CaptionStyle.barHeight(for: text, width: canvas.width))
  }
}

/// The one caption look, shared by the editor and the renderer so what you
/// see while editing is what gets drawn in.
enum CaptionStyle {
  static let fontSize: CGFloat = 18
  static let horizontalPadding: CGFloat = 12
  static let verticalPadding: CGFloat = 6
  static let backgroundOpacity: CGFloat = 0.6
  static let maxLength = 280
  /// Captions keep this far from the top and bottom edges.
  static let margin: CGFloat = 20

  static var font: UIFont { .systemFont(ofSize: fontSize) }

  static var minimumHeight: CGFloat { (font.lineHeight + verticalPadding * 2).rounded(.up) }

  /// Bar height for `text` on a canvas `width` points wide.
  static func barHeight(for text: String, width: CGFloat) -> CGFloat {
    let textWidth = max(1, width - horizontalPadding * 2)
    let bounds = attributed(text.isEmpty ? " " : text).boundingRect(
      with: CGSize(width: textWidth, height: .greatestFiniteMagnitude),
      options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
    return max(minimumHeight, (bounds.height + verticalPadding * 2).rounded(.up))
  }

  static func attributed(_ text: String) -> NSAttributedString {
    let paragraph = NSMutableParagraphStyle()
    paragraph.alignment = .center
    paragraph.lineBreakMode = .byWordWrapping
    return NSAttributedString(
      string: text, attributes: [.font: font, .foregroundColor: UIColor.white, .paragraphStyle: paragraph])
  }

  /// Clamps a caption's top edge so its bar stays inside the canvas margins.
  static func clampedY(_ y: CGFloat, text: String, canvas: CGSize) -> CGFloat {
    guard canvas.height > 0 else { return y }
    let height = barHeight(for: text, width: canvas.width)
    let top = min(max(y * canvas.height, margin), max(margin, canvas.height - height - margin))
    return top / canvas.height
  }
}
