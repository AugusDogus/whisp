#if DEBUG
  import SwiftUI

  /// Stickers and styled text use the same layout for review, thumbnail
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
      case sticker(Emote)
    }

    let id: UUID
    var content: Content
    var center: CGPoint
    var scale: CGFloat

    init(id: UUID = UUID(), content: Content, center: CGPoint = CGPoint(x: 0.5, y: 0.5), scale: CGFloat = 1) {
      self.id = id
      self.content = content
      self.center = center
      self.scale = scale
    }

    var duration: TimeInterval {
      if case .sticker(let image) = content { return image.duration }
      return 0
    }

    var label: String {
      switch content {
      case .text(let text, _, _): text
      case .sticker: "Sticker"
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
      case .sticker(let image):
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
      return CGRect(
        x: min(canvas.width - width, max(0, canvas.width * center.x - width / 2)),
        y: min(canvas.height - height, max(0, canvas.height * center.y - height / 2)),
        width: width, height: height)
    }

    func adjusted(by delta: CGSize = .zero, magnification: CGFloat = 1, canvas: CGSize) -> Stamp {
      guard canvas.width > 0, canvas.height > 0 else { return self }
      var next = self
      let old = frame(in: canvas)
      next.center = CGPoint(x: (old.midX + delta.width) / canvas.width, y: (old.midY + delta.height) / canvas.height)
      next.scale = limitedScale(scale * magnification, canvas: canvas, base: baseSize(in: canvas))
      let result = next.frame(in: canvas)
      next.center = CGPoint(x: result.midX / canvas.width, y: result.midY / canvas.height)
      return next
    }

    func draw(in canvas: CGSize, at time: TimeInterval = 0) {
      switch content {
      case .sticker(let image):
        let frame = frame(in: canvas)
        let uiImage = image.frame(at: time)
        if let cgImage = uiImage.cgImage, let context = UIGraphicsGetCurrentContext() {
          context.saveGState()
          context.translateBy(x: frame.minX, y: frame.maxY)
          context.scaleBy(x: 1, y: -1)
          context.draw(cgImage, in: CGRect(origin: .zero, size: frame.size))
          context.restoreGState()
        } else {
          uiImage.draw(in: frame)
        }
      case .text(let text, let style, let ink):
        guard let context = UIGraphicsGetCurrentContext() else { return }
        let cached = cachedLayout(text, style: style, ink: ink, canvas: canvas)
        let base = cached.baseSize
        guard base.width > 0, base.height > 0 else { return }
        let factor = limitedScale(scale, canvas: canvas, base: base)
        let width = base.width * factor, height = base.height * factor
        let frame = CGRect(
          x: min(canvas.width - width, max(0, canvas.width * center.x - width / 2)),
          y: min(canvas.height - height, max(0, canvas.height * center.y - height / 2)),
          width: width, height: height)
        context.saveGState()
        defer { context.restoreGState() }
        context.translateBy(x: frame.minX, y: frame.minY)
        context.scaleBy(x: frame.width / base.width, y: frame.height / base.height)
        context.setShadow(offset: CGSize(width: 0, height: 1), blur: 4, color: UIColor.black.cgColor)
        cached.attributed.draw(
          with: CGRect(origin: .zero, size: base), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
      }
    }
  }

  extension MarkupEditor {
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

  /// Catch pinches on the full review area. Both fingers can land outside a
  /// small sticker as long as their midpoint is on it.
  struct StampLayer: View {
    let editor: MarkupEditor
    let canvas: CGSize
    let editing: UUID?
    let edit: (Stamp) -> Void
    let tapEmpty: (CGPoint) -> Void
    @GestureState private var drag: (id: UUID, delta: CGSize)?
    @GestureState private var pinch: (id: UUID, factor: CGFloat)?
    @State private var selected: UUID?

    var body: some View {
      let visible = editor.stamps.filter { $0.id != editing }.map { stamp in
        stamp.adjusted(
          by: drag?.id == stamp.id ? drag?.delta ?? .zero : .zero,
          magnification: pinch?.id == stamp.id ? pinch?.factor ?? 1 : 1, canvas: canvas)
      }
      // Group consecutive static and animated stamps into z-ordered runs so static text
      // stamps never redraw at 30Hz while an animated sticker plays on screen.
      let runs = StampRun.split(visible)
      ZStack(alignment: .topLeading) {
        Color.clear.contentShape(.rect)
          .onTapGesture { point in
            if selected != nil { selected = nil } else { tapEmpty(point) }
          }
          .accessibilityHidden(true)
        ForEach(runs) { run in
          if run.animated {
            // Each sticker ticks in its own small view, so a frame change redraws only
            // that sticker's pixels, never a full-screen canvas.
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
          }
        }
      }
      .simultaneousGesture(magnify, isEnabled: editing == nil)
      .onChange(of: editing) { selected = nil }
    }

    @ViewBuilder
    private func target(_ stamp: Stamp) -> some View {
      let frame = stamp.frame(in: canvas)
      let isSelected = selected == stamp.id && drag == nil && pinch == nil
      Color.clear
        .frame(width: max(44, frame.width), height: max(44, frame.height))
        .contentShape(.rect)
        .overlay { if isSelected { RoundedRectangle(cornerRadius: 8).stroke(.white, lineWidth: 1) } }
        .onTapGesture {
          switch stamp.content {
          case .text: edit(stamp)
          case .sticker: selected = isSelected ? nil : stamp.id
          }
        }
        .gesture(
          DragGesture(minimumDistance: 4, coordinateSpace: .global)
            .updating($drag) { value, state, _ in state = (stamp.id, value.translation) }
            .onEnded { value in adjust(stamp.id, by: value.translation) })
        .accessibilityElement()
        .accessibilityLabel(stamp.label)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Drag to move. Pinch to resize.")
        .accessibilityAction(named: "Delete") { remove(stamp.id) }
        .accessibilityAdjustableAction { direction in
          adjust(stamp.id, magnification: direction == .increment ? 1.2 : 1 / 1.2)
        }
        .position(x: frame.midX, y: frame.midY)
      if isSelected {
        GlassIconButton(systemImage: "trash", label: "Delete sticker", size: 44) { remove(stamp.id) }
          .position(x: min(canvas.width - 26, frame.maxX), y: max(80, frame.minY))
      }
    }

    private var magnify: some Gesture {
      MagnifyGesture()
        .updating($pinch) { gesture, state, _ in
          if let id = state?.id ?? target(at: gesture.startAnchor) {
            state = (id, gesture.magnification)
          }
        }
        .onEnded { gesture in
          if let id = target(at: gesture.startAnchor) { adjust(id, magnification: gesture.magnification) }
        }
    }

    private func target(at anchor: UnitPoint) -> UUID? {
      let point = CGPoint(x: anchor.x * canvas.width, y: anchor.y * canvas.height)
      return editor.stamps.last(where: {
        $0.frame(in: canvas).insetBy(dx: -18, dy: -18).contains(point)
      })?.id
    }

    private func adjust(_ id: UUID, by delta: CGSize = .zero, magnification: CGFloat = 1) {
      guard let index = editor.stamps.firstIndex(where: { $0.id == id }) else { return }
      editor.stamps[index] = editor.stamps[index].adjusted(by: delta, magnification: magnification, canvas: canvas)
    }

    private func remove(_ id: UUID) {
      editor.stamps.removeAll { $0.id == id }
      selected = nil
    }
  }

  /// Consecutive static or animated stamps sharing one rendering cadence while preserving exact z-order.
  /// One animated stamp at its frame, drawn like `Stamp.draw(in:at:)`.
  private struct AnimatedStamp: View {
    let stamp: Stamp
    let canvas: CGSize

    var body: some View {
      let frame = stamp.frame(in: canvas)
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
#endif
