import SwiftUI

/// Emotes and styled text use the same layout for review, thumbnail
/// and export. Scaling changes an object's size without rewrapping its text.
struct Stamp: Equatable, Identifiable, Sendable {
  enum Style: String, CaseIterable, Sendable {
    case bold = "Bold", italic = "Italic", mono = "Mono"

    func font(size: CGFloat) -> UIFont {
      switch self {
      case .bold: .systemFont(ofSize: size, weight: .black)
      case .italic: .italicSystemFont(ofSize: size)
      case .mono: .monospacedSystemFont(ofSize: size * 0.84, weight: .semibold)
      }
    }
  }

  enum Content: Equatable, Sendable {
    case text(String, Style, Markup.Ink)
    case emote(Emote)
  }

  let id: UUID
  var content: Content
  var center: CGPoint
  var scale: CGFloat
  private(set) var rotation: CGFloat = 0
  private(set) var pending: SevenTV.CatalogEmote?

  init(emote: SevenTV.CatalogEmote, preview: Emote, client: SevenTV = .shared) {
    let full = client.cachedImage(for: emote)
    self.init(content: .emote(full ?? preview))
    if full == nil { pending = emote }
  }

  mutating func finishUpgrade(_ full: Emote?) {
    if let full { content = .emote(full) }
    pending = nil
  }

  init(id: UUID = UUID(), content: Content, center: CGPoint = CGPoint(x: 0.5, y: 0.5), scale: CGFloat = 1) {
    self.id = id
    self.content = content
    self.center = center
    self.scale = scale
  }

  var isEmote: Bool {
    if case .emote = content { return true }
    return false
  }

  var duration: TimeInterval {
    if case .emote(let image) = content { return image.duration }
    return 0
  }

  var label: String {
    switch content {
    case .text(let text, _, _): text
    case .emote: "Emote"
    }
  }

  private nonisolated(unsafe) static let textCache: NSCache<NSString, TextLayoutCache> = {
    let cache = NSCache<NSString, TextLayoutCache>()
    cache.countLimit = 64
    return cache
  }()

  private final class TextLayoutCache: NSObject, @unchecked Sendable {
    let attributed: NSAttributedString
    let baseSize: CGSize
    init(attributed: NSAttributedString, baseSize: CGSize) {
      self.attributed = attributed
      self.baseSize = baseSize
    }
  }

  private func cachedLayout(_ text: String, style: Style, ink: Markup.Ink, canvas: CGSize) -> TextLayoutCache {
    let key = "\(style.rawValue)|\(ink.rawValue)|\(Int(canvas.width.rounded()))x\(Int(canvas.height.rounded()))|\(text)" as NSString
    if let hit = Self.textCache.object(forKey: key) { return hit }
    let attr = attributed(text, style: style, ink: ink, canvas: canvas)
    let bounds = attr.boundingRect(
      with: CGSize(width: canvas.width * 0.89, height: .greatestFiniteMagnitude),
      options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
    let base = CGSize(width: ceil(bounds.width) + 2, height: ceil(bounds.height) + 2)
    let entry = TextLayoutCache(attributed: attr, baseSize: base)
    Self.textCache.setObject(entry, forKey: key)
    return entry
  }

  private func attributed(_ text: String, style: Style, ink: Markup.Ink, canvas: CGSize) -> NSAttributedString {
    let paragraph = NSMutableParagraphStyle()
    paragraph.alignment = .center
    let font = style.font(size: 34 * min(canvas.width, canvas.height) / 390)
    return NSAttributedString(string: text, attributes: [.font: font, .foregroundColor: ink.color, .paragraphStyle: paragraph])
  }

  private func baseSize(in canvas: CGSize) -> CGSize {
    switch content {
    case .emote(let image):
      let factor = min(canvas.width, canvas.height) * 0.27 / max(1, image.size.width, image.size.height)
      return CGSize(width: image.size.width * factor, height: image.size.height * factor)
    case .text(let text, let style, let ink):
      return cachedLayout(text, style: style, ink: ink, canvas: canvas).baseSize
    }
  }

  private func limitedScale(_ requested: CGFloat, canvas: CGSize, base: CGSize) -> CGFloat {
    min(4, max(0.3, requested), canvas.width / max(1, base.width), canvas.height / max(1, base.height))
  }

  func frame(in canvas: CGSize) -> CGRect {
    let base = baseSize(in: canvas)
    let factor = limitedScale(scale, canvas: canvas, base: base)
    let width = base.width * factor, height = base.height * factor
    if case .emote = content {
      // Keep the closest canvas point inside the rotated image, even at a corner.
      let x = center.x * canvas.width, y = center.y * canvas.height
      let edge = CGPoint(x: min(canvas.width, max(0, x)), y: min(canvas.height, max(0, y)))
      let outside = CGPoint(x: x - edge.x, y: y - edge.y)
      let local = outside.applying(CGAffineTransform(rotationAngle: -rotation))
      func overhang(_ length: CGFloat) -> CGFloat {
        max(.leastNonzeroMagnitude, length / 2 - min(length / 4, min(canvas.width, canvas.height) * 0.04))
      }
      let excess = max(1, abs(local.x) / overhang(width), abs(local.y) / overhang(height))
      return CGRect(
        x: edge.x + outside.x / excess - width / 2, y: edge.y + outside.y / excess - height / 2,
        width: width, height: height)
    }
    // Fit the rotated text without rewrapping it or permanently changing its scale.
    let coverage = CGRect(x: 0, y: 0, width: width, height: height)
      .applying(CGAffineTransform(rotationAngle: rotation))
    let fit = min(1, canvas.width / max(1, coverage.width), canvas.height / max(1, coverage.height))
    let halfWidth = coverage.width * fit / 2, halfHeight = coverage.height * fit / 2
    let x = min(canvas.width - halfWidth, max(halfWidth, canvas.width * center.x))
    let y = min(canvas.height - halfHeight, max(halfHeight, canvas.height * center.y))
    return CGRect(x: x - width * fit / 2, y: y - height * fit / 2, width: width * fit, height: height * fit)
  }

  func paintedBounds(in canvas: CGSize) -> CGRect {
    let rect = frame(in: canvas)
    guard rotation != 0 else { return rect }
    return rect.offsetBy(dx: -rect.midX, dy: -rect.midY)
      .applying(CGAffineTransform(rotationAngle: rotation))
      .offsetBy(dx: rect.midX, dy: rect.midY)
  }

  func hit(_ point: CGPoint, in canvas: CGSize, pinching: Bool) -> Bool {
    let rect = frame(in: canvas)
    let local = CGPoint(x: point.x - rect.midX, y: point.y - rect.midY)
      .applying(CGAffineTransform(rotationAngle: -rotation))
    let width = pinching ? rect.width + 36 : max(44, rect.width)
    let height = pinching ? rect.height + 36 : max(44, rect.height)
    return abs(local.x) <= width / 2 && abs(local.y) <= height / 2
  }

  func adjusted(by delta: CGSize = .zero, magnification: CGFloat = 1, rotation turn: CGFloat = 0, canvas: CGSize) -> Stamp {
    guard canvas.width > 0, canvas.height > 0 else { return self }
    var next = self
    let old = frame(in: canvas)
    next.center = CGPoint(x: (old.midX + delta.width) / canvas.width, y: (old.midY + delta.height) / canvas.height)
    next.scale = limitedScale(scale * magnification, canvas: canvas, base: baseSize(in: canvas))
    next.rotation = (rotation + turn).truncatingRemainder(dividingBy: 2 * .pi)
    let result = next.frame(in: canvas)
    next.center = CGPoint(x: result.midX / canvas.width, y: result.midY / canvas.height)
    return next
  }

  func draw(in canvas: CGSize, at time: TimeInterval = 0) {
    guard let context = UIGraphicsGetCurrentContext() else { return }
    let frame = frame(in: canvas)
    context.saveGState()
    defer { context.restoreGState() }
    context.translateBy(x: frame.midX, y: frame.midY)
    context.rotate(by: rotation)
    let local = CGRect(x: -frame.width / 2, y: -frame.height / 2, width: frame.width, height: frame.height)
    switch content {
    case .emote(let image):
      let uiImage = image.frame(at: time)
      if let cgImage = uiImage.cgImage {
        context.scaleBy(x: 1, y: -1)
        context.draw(cgImage, in: local)
      } else {
        uiImage.draw(in: local)
      }
    case .text(let text, let style, let ink):
      let cached = cachedLayout(text, style: style, ink: ink, canvas: canvas)
      let base = cached.baseSize
      guard base.width > 0, base.height > 0 else { return }
      context.translateBy(x: local.minX, y: local.minY)
      context.scaleBy(x: frame.width / base.width, y: frame.height / base.height)
      context.setShadow(offset: CGSize(width: 0, height: 1), blur: 4, color: UIColor.black.cgColor)
      cached.attributed.draw(
        with: CGRect(origin: .zero, size: base), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
    }
  }
}

extension MarkupEditor {
  // Look up the current placement after the load. Never restore a deleted emote
  // or replace a new position with the one that was on screen when it started.
  func upgrade(_ id: UUID, client: SevenTV = .shared) async {
    guard let item = stamps.first(where: { $0.id == id })?.pending else { return }
    let full = try? await client.image(item)
    guard !Task.isCancelled, let index = stamps.firstIndex(where: { $0.id == id }) else { return }
    stamps[index].finishUpgrade(full)
  }

  /// Only a completed drag can remove an emote. The attraction never changes
  /// the committed position or size when the user pulls away.
  func finishDrag(_ id: UUID, delta: CGSize, magnification: CGFloat = 1, rotation: CGFloat = 0,
    trash: EmoteTrash, canvas: CGSize) {
    guard let index = stamps.firstIndex(where: { $0.id == id }) else { return }
    if stamps[index].isEmote && trash == .snapped {
      stamps.remove(at: index)
    } else {
      stamps[index] = stamps[index].adjusted(by: delta, magnification: magnification, rotation: rotation, canvas: canvas)
    }
  }

  /// While editing, a floating text item keeps its identity in the caption
  /// field. Converting it to a band or deleting its last character removes it.
  func finishText(_ caption: Caption) {
    let index = stamps.firstIndex(where: { $0.id == caption.id })
    guard !caption.isEmpty, let style = caption.style else {
      if let index { stamps.remove(at: index) }
      return
    }
    let content = Stamp.Content.text(caption.text, style, caption.ink)
    if let index {
      stamps[index].content = content
    } else {
      stamps.append(Stamp(id: caption.id, content: content, center: CGPoint(x: 0.5, y: caption.y)))
    }
  }
}

struct TextStyleControls: View {
  @Binding var caption: Caption

  var keyboardLift: CGFloat = 0
  var onDone: (() -> Void)?

  var body: some View {
    Group {
      if let onDone {
        let bend: CGFloat = keyboardLift > 0 ? 0 : 1
        EditorArc(bend: bend) { buttons }
          .overlay(alignment: .bottom) {
            ArcAction(bend: bend) { EditorDone(label: "Done editing caption", action: onDone) }
          }
          .padding(.bottom, keyboardLift)
      } else {
        HStack(spacing: 0) { buttons }
          .padding(3)
          .glassEffect(.regular, in: .capsule)
      }
    }
    .font(.system(size: 18, weight: .semibold))
    .foregroundStyle(.white)
    .buttonStyle(.plain)
  }

  @ViewBuilder
  private var buttons: some View {
    style(nil, label: "Caption", symbol: "captions.bubble")
    style(.bold, label: "Bold", symbol: "bold")
    style(.italic, label: "Italic", symbol: "italic")
    style(.mono, label: "Mono", symbol: "textformat.123")
    Menu {
      ForEach(Markup.Ink.allCases, id: \.self) { ink in
        Button {
          caption.ink = ink
          if caption.style == nil { caption.style = .bold }
        } label: {
          Label(ink.name, systemImage: caption.ink == ink ? "checkmark.circle.fill" : "circle.fill")
            .foregroundStyle(Color(uiColor: ink.color))
        }
      }
    } label: {
      Circle().fill(Color(uiColor: caption.style == nil ? .white : caption.ink.color))
        .overlay(Circle().strokeBorder(.white.opacity(0.65), lineWidth: 1))
        .frame(width: 24, height: 24)
        .frame(width: 44, height: 44)
        .contentShape(.circle)
    }
    .accessibilityLabel("Text color")
  }

  private func style(_ style: Stamp.Style?, label: String, symbol: String) -> some View {
    Button { caption.style = style } label: {
      Image(systemName: symbol)
        .frame(width: 44, height: 44)
        .background(.white.opacity(caption.style == style ? 0.22 : 0), in: .circle)
        .contentShape(.circle)
    }
    .accessibilityLabel(label)
    .accessibilityAddTraits(caption.style == style ? .isSelected : [])
  }
}

/// The finger controls entry and escape, independent of the attracted preview.
enum EmoteTrash: Equatable {
  case hidden, dragging, snapped

  func moved(distance: CGFloat) -> Self {
    distance <= (self == .snapped ? 78 : 54) ? .snapped : .dragging
  }

  func preview(_ free: Stamp, distance: CGFloat, target: CGPoint, canvas: CGSize) -> Stamp {
    guard self != .hidden, canvas.width > 0, canvas.height > 0 else { return free }
    let pull = min(1, max(0, (96 - distance) / 42))
    let fraction = self == .snapped ? 1 : 0.5 * pull * pull
    var next = free
    next.center.x += (target.x / canvas.width - next.center.x) * fraction
    next.center.y += (target.y / canvas.height - next.center.y) * fraction
    if self == .snapped { next.scale = 0.3 }
    return next
  }
}

/// Catch pinches on the full review area. Both fingers can land outside a
/// small emote as long as their midpoint is on it.
struct StampLayer: View {
  let editor: MarkupEditor
  let canvas: CGSize
  let editing: UUID?
  let edit: (Stamp) -> Void
  let tapEmpty: (CGPoint) -> Void
  @State private var drag: StampMovement?
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @State private var origin: CGPoint = .zero

  private var trash: EmoteTrash { drag?.trash ?? .hidden }

  private var bin: CGPoint? {
    editor.sendCenter.map { CGPoint(x: $0.x - origin.x, y: $0.y - origin.y) }
  }

  var body: some View {
    let visible = editor.stamps.filter { $0.id != editing }.map { stamp in
      guard let drag, drag.id == stamp.id else { return stamp }
      let free = stamp.adjusted(by: drag.delta, magnification: drag.magnification, rotation: drag.rotation, canvas: canvas)
      guard let bin else { return free }
      return trash.preview(free, distance: drag.distance, target: bin, canvas: canvas)
    }
    // Group consecutive static and animated stamps into z-ordered runs so static text
    // stamps never redraw at 30Hz while an animated emote plays on screen.
    let runs = StampRun.split(visible)
    ZStack(alignment: .topLeading) {
      Color.clear.contentShape(.rect)
        .onTapGesture { point in tapEmpty(point) }
        .accessibilityHidden(true)
      ForEach(runs) { run in
        if run.animated {
          // Each emote ticks in its own small view, so a frame change redraws only
          // that emote's pixels, never a full-screen canvas.
          ForEach(run.stamps) { stamp in
            AnimatedStamp(stamp: stamp, canvas: canvas)
          }
          .allowsHitTesting(false)
        } else {
          Canvas { context, size in
            context.withCGContext { cg in
              UIGraphicsPushContext(cg)
              defer { UIGraphicsPopContext() }
              for stamp in run.stamps { stamp.draw(in: size, at: 0) }
            }
          }
          .allowsHitTesting(false)
        }
      }
      if editing == nil {
        ForEach(visible) { stamp in
          target(stamp)
            .task(id: stamp.id) { await editor.upgrade(stamp.id) }
        }
      }
    }
    .overlay(alignment: .topLeading) {
      if trash != .hidden, let bin {
        let snapped = trash == .snapped
        Image(systemName: snapped ? "trash.fill" : "trash")
          .font(.system(size: 24, weight: .semibold))
          .foregroundStyle(.white)
          .frame(width: 64, height: 64)
          .background(snapped ? Color(red: 0.81, green: 0.15, blue: 0.2) : .black.opacity(0.72), in: .circle)
          .overlay(Circle().strokeBorder(.white.opacity(0.35), lineWidth: 1))
          .scaleEffect(snapped ? 1.16 : 1)
          .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: snapped)
          .position(bin)
          .accessibilityLabel(snapped ? "Release to remove emote" : "Drag here to remove emote")
          .allowsHitTesting(false)
      }
    }
    .onGeometryChange(for: CGPoint.self, of: { $0.frame(in: .global).origin }) { origin = $0 }
    .gesture(StampGesture(editor: editor, canvas: canvas, origin: origin, enabled: editing == nil, movement: $drag))
    .onChange(of: trash) { _, phase in editor.draggingEmote = phase != .hidden }
    .onDisappear { editor.draggingEmote = false }
    .sensoryFeedback(.impact(weight: .medium), trigger: trash) { _, phase in phase == .snapped }
  }

  @ViewBuilder
  private func target(_ stamp: Stamp) -> some View {
    let frame = stamp.frame(in: canvas)
    Color.clear
      .frame(width: max(44, frame.width), height: max(44, frame.height))
      .contentShape(.rect)
      .onTapGesture { if case .text = stamp.content { edit(stamp) } }
      .accessibilityElement()
      .accessibilityLabel(stamp.label)
      .accessibilityAddTraits(stamp.isEmote ? .isImage : .isButton)
      .accessibilityHint(stamp.isEmote ? "Drag to move or drop on trash to remove. Pinch to resize and twist to rotate." : "Drag to move. Pinch to resize and twist to rotate.")
      .accessibilityAction(named: "Delete") { remove(stamp.id) }
      .accessibilityAdjustableAction { direction in
        resize(stamp.id, magnification: direction == .increment ? 1.2 : 1 / 1.2)
      }
      .rotationEffect(.radians(stamp.rotation))
      .position(x: frame.midX, y: frame.midY)
  }

  private func resize(_ id: UUID, magnification: CGFloat) {
    guard let index = editor.stamps.firstIndex(where: { $0.id == id }) else { return }
    editor.stamps[index] = editor.stamps[index].adjusted(magnification: magnification, canvas: canvas)
  }

  private func remove(_ id: UUID) {
    editor.stamps.removeAll { $0.id == id }
  }
}

/// Consecutive static or animated stamps sharing one rendering cadence while preserving exact z-order.
/// One animated stamp at its frame, drawn like `Stamp.draw(in:at:)`.
private struct AnimatedStamp: View {
  let stamp: Stamp
  let canvas: CGSize

  var body: some View {
    let frame = stamp.paintedBounds(in: canvas)
    TimelineView(.animation(minimumInterval: 1 / 30)) { tick in
      Canvas { context, size in
        context.withCGContext { cg in
          UIGraphicsPushContext(cg)
          defer { UIGraphicsPopContext() }
          // Draw in canvas coordinates, shifted so only this stamp's rectangle is rendered.
          cg.translateBy(x: -frame.minX, y: -frame.minY)
          stamp.draw(in: canvas, at: tick.date.timeIntervalSinceReferenceDate)
        }
      }
    }
    .frame(width: frame.width, height: frame.height)
    .position(x: frame.midX, y: frame.midY)
  }
}

struct StampRun: Identifiable {
  let id: Int
  let animated: Bool
  let stamps: [Stamp]

  static func split(_ stamps: [Stamp]) -> [StampRun] {
    var runs: [StampRun] = []
    var current: [Stamp] = []
    var isAnimated = false
    for stamp in stamps {
      let anim = stamp.duration > 0
      if current.isEmpty {
        current = [stamp]
        isAnimated = anim
      } else if anim == isAnimated {
        current.append(stamp)
      } else {
        runs.append(StampRun(id: runs.count, animated: isAnimated, stamps: current))
        current = [stamp]
        isAnimated = anim
      }
    }
    if !current.isEmpty {
      runs.append(StampRun(id: runs.count, animated: isAnimated, stamps: current))
    }
    return runs
  }
}
