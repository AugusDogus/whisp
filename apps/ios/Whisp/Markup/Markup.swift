import UIKit

/// The review canvas is the coordinate space for drawing, hit testing and both exports.
/// Store points relative to its bounds, never in camera pixels or zoomed screen points.
enum Markup: Equatable, Sendable {
  case stroke(Stroke)
  #if DEBUG
    case stamp(Stamp)
  #endif

  enum Ink: Int, CaseIterable, Sendable {
    case white = 0xFFFFFF, black = 0x000000, red = 0xFF453A, orange = 0xFF9F0A
    case yellow = 0xFFD60A, green = 0x30D158, blue = 0x0A84FF, purple = 0xBF5AF2

    var color: UIColor {
      UIColor(
        red: CGFloat(rawValue >> 16) / 255, green: CGFloat((rawValue >> 8) & 255) / 255,
        blue: CGFloat(rawValue & 255) / 255, alpha: 1)
    }
  }

  enum Weight: Int, CaseIterable, Sendable {
    case thin = 2, medium = 5, thick = 10
  }

  struct Stroke: Equatable, Sendable {
    enum Kind: String, CaseIterable, Sendable {
      case pen = "Pen", highlighter = "Highlighter", arrow = "Arrow", rectangle = "Rectangle", ellipse = "Ellipse"
    }

    let kind: Kind
    let ink: Ink
    let weight: Weight
    let start: CGPoint
    private(set) var points: [CGPoint] = []

    mutating func extend(to point: CGPoint) {
      switch kind {
      case .pen, .highlighter: points.append(point)
      case .arrow, .rectangle, .ellipse: points = [point]
      }
    }

    func width(in canvas: CGSize) -> CGFloat {
      CGFloat(weight.rawValue) * min(canvas.width, canvas.height) / 390 * (kind == .highlighter ? 3 : 1)
    }

    func path(in canvas: CGSize) -> CGPath {
      let path = CGMutablePath()
      let a = start.inCanvas(canvas)
      let b = (points.last ?? start).inCanvas(canvas)
      path.move(to: a)
      switch kind {
      case .pen, .highlighter:
        // Join consecutive midpoints with quadratics. A tap is a round dot.
        var previous = a
        for point in points {
          let p = point.inCanvas(canvas)
          path.addQuadCurve(to: CGPoint(x: (p.x + previous.x) / 2, y: (p.y + previous.y) / 2), control: previous)
          previous = p
        }
        path.addLine(to: b)
      case .arrow:
        path.addLine(to: b)
        let angle = atan2(b.y - a.y, b.x - a.x)
        let length = min(hypot(b.x - a.x, b.y - a.y) * 0.45, max(width(in: canvas) * 4, 12))
        for delta in [-CGFloat.pi / 6, CGFloat.pi / 6] {
          path.move(to: b)
          path.addLine(to: CGPoint(x: b.x - length * cos(angle + delta), y: b.y - length * sin(angle + delta)))
        }
      case .rectangle, .ellipse:
        let rect = CGRect(x: a.x, y: a.y, width: b.x - a.x, height: b.y - a.y).standardized
        if kind == .rectangle { path.addRect(rect) } else { path.addEllipse(in: rect) }
      }
      return path
    }
    var opacity: CGFloat { kind == .highlighter ? 0.4 : 1 }

    func draw(in context: CGContext, canvas: CGSize) {
      context.setStrokeColor(ink.color.withAlphaComponent(opacity).cgColor)
      Self.stroke(path(in: canvas), in: context, width: width(in: canvas))
    }

    /// Part of a stroke at full ink opacity; its layer applies `opacity` once.
    static func strokeOpaque(_ path: CGPath, in context: CGContext, ink: Ink, width: CGFloat) {
      context.setStrokeColor(ink.color.cgColor)
      stroke(path, in: context, width: width)
    }

    private static func stroke(_ path: CGPath, in context: CGContext, width: CGFloat) {
      context.setLineWidth(width)
      context.setLineCap(.round)
      context.setLineJoin(.round)
      context.addPath(path)
      context.strokePath()
    }
  }

  func contains(_ point: CGPoint, in canvas: CGSize, tolerance: CGFloat) -> Bool {
    switch self {
    case .stroke(let stroke):
      let width = stroke.width(in: canvas) + 2 * tolerance
      let path = stroke.path(in: canvas)
      guard path.boundingBox.insetBy(dx: -width, dy: -width).contains(point) else { return false }
      return path.copy(strokingWithWidth: width, lineCap: .round, lineJoin: .round, miterLimit: 1).contains(point)
    #if DEBUG
      case .stamp: return false
    #endif
    }
  }

  /// Canvas points this item can paint, including stroke caps and text shadows.
  func bounds(in canvas: CGSize) -> CGRect {
    switch self {
    case .stroke(let stroke):
      let reach = stroke.width(in: canvas) / 2 + 1
      return stroke.path(in: canvas).boundingBoxOfPath.insetBy(dx: -reach, dy: -reach)
    #if DEBUG
      case .stamp(let stamp):
        return stamp.frame(in: canvas).insetBy(dx: -8, dy: -8)
    #endif
    }
  }

  /// UIKit supplies the same top-left origin in the editor and in the export renderer.
  func draw(in context: CGContext, canvas: CGSize) {
    switch self {
    case .stroke(let stroke):
      stroke.draw(in: context, canvas: canvas)
    #if DEBUG
      case .stamp(let stamp):
        stamp.draw(in: canvas)
    #endif
    }
  }
}

extension CGPoint {
  fileprivate func inCanvas(_ size: CGSize) -> CGPoint {
    CGPoint(x: x * size.width, y: y * size.height)
  }
}

/// A drag, including a sweep with the eraser, is one undo step. Point buffers
/// are shared between snapshots, and old undo history is bounded.
struct MarkupHistory {
  private(set) var items: [Markup] = []
  private var past: [[Markup]] = []
  private var future: [[Markup]] = []
  var canUndo: Bool { !past.isEmpty }
  var canRedo: Bool { !future.isEmpty }

  mutating func commit(_ changed: [Markup]) {
    guard changed != items else { return }
    past.append(items)
    if past.count > 64 { past.removeFirst() }
    items = changed
    future.removeAll()
  }

  mutating func undo() {
    guard let previous = past.popLast() else { return }
    future.append(items)
    items = previous
  }

  mutating func redo() {
    guard let next = future.popLast() else { return }
    past.append(items)
    items = next
  }
}
