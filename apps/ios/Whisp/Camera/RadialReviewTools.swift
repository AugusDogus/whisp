#if DEBUG
  import SwiftUI

  /// Clockwise from the top. Sending and discarding are deliberately outside the wheel.
  enum ReviewTool: Int, CaseIterable {
    case text, draw, sticker, save

    var title: String {
      switch self {
      case .text: "Text"
      case .draw: "Draw"
      case .sticker: "Sticker"
      case .save: "Save"
      }
    }

    var icon: String {
      switch self {
      case .text: "textformat"
      case .draw: "pencil.tip"
      case .sticker: "face.smiling"
      case .save: "square.and.arrow.down"
      }
    }

    static func at(_ point: CGPoint, radius: CGFloat) -> Self? {
      let x = point.x - radius
      let y = point.y - radius
      let distance = hypot(x, y)
      guard distance >= radius * 0.4, distance <= radius else { return nil }
      // Leave a narrow gap between adjacent sectors.
      guard abs(abs(x) - abs(y)) > 3 else { return nil }
      if abs(x) > abs(y) { return x > 0 ? .draw : .save }
      return y > 0 ? .sticker : .text
    }
  }

  struct ToolArc: Shape {
    let flat: Bool
    let progress: CGFloat
    var bend: CGFloat = 1
    static let sendPadding: CGFloat = 44

    private static let halfSweepConstant: CGFloat = asin(0.6)
    private static let startAngleConstant: CGFloat = -.pi / 2 - halfSweepConstant
    private static let endAngleConstant: CGFloat = -.pi / 2 + halfSweepConstant
    private static let cosStart: CGFloat = cos(startAngleConstant)
    private static let sinStart: CGFloat = sin(startAngleConstant)
    private static let cosEnd: CGFloat = cos(endAngleConstant)
    private static let sinEnd: CGFloat = sin(endAngleConstant)
    /// Exact cubic Bézier handle factor for a circular/elliptical arc of span `halfSweepConstant` (~36.87°).
    private static let halfArcKappa: CGFloat = (4.0 / 3.0) * tan(halfSweepConstant / 4.0)

    private var radius: CGFloat { 36 + 144 * progress }
    private var halfSweep: CGFloat { Self.halfSweepConstant }
    private var cap: CGFloat { 16 + 12 * progress }
    var width: CGFloat { flat ? 224 : 2 * (radius * 0.6 + cap) }
    var height: CGFloat { flat ? 56 : radius * 0.2 * bend + 2 * cap }
    // The folded chevron sits at the center of the short arc's bounding box.
    var toggleY: CGFloat { height / 2 - progress * 18 * bend }
    var bottomInset: CGFloat { flat ? 0 : 104 + 10 * progress - (height - toggleY) }

    func position(_ tool: ReviewTool) -> CGPoint {
      if flat { return CGPoint(x: 28 + 56 * CGFloat(tool.rawValue), y: 28) }
      // Reserve the apex for the fold control.
      let slot = tool.rawValue < 2 ? tool.rawValue - 2 : tool.rawValue - 1
      return position(slot: slot)
    }

    func position(slot: Int) -> CGPoint {
      let angle = CGFloat(slot) * Self.halfSweepConstant / 2
      return CGPoint(x: width / 2 + radius * sin(angle), y: cap + radius * (1 - cos(angle)) * bend)
    }

    func path(in rect: CGRect) -> Path {
      if flat { return Capsule().path(in: rect) }
      if bend == 0 {
        let halfSpan = radius * 0.6 + cap
        let pill = CGRect(x: rect.midX - halfSpan, y: rect.minY, width: 2 * halfSpan, height: 2 * cap)
        return Capsule().path(in: pill)
      }
      if bend == 1 {
        // Exact analytic outline of the stroked circular arc (outer arc + endcap + inner arc + endcap):
        // avoids CPU-heavy CGPathCreateCopyByStrokingPath tessellation on every animation frame.
        let cx = rect.midX
        let cy = rect.minY + cap + radius
        let center = CGPoint(x: cx, y: cy)
        let rOut = radius + cap
        let rIn = radius - cap
        let a0 = Self.startAngleConstant
        let a1 = Self.endAngleConstant
        let endCapCenter = CGPoint(x: cx + radius * Self.cosEnd, y: cy + radius * Self.sinEnd)
        let startCapCenter = CGPoint(x: cx + radius * Self.cosStart, y: cy + radius * Self.sinStart)
        let cg = CGMutablePath()
        cg.addArc(center: center, radius: rOut, startAngle: a0, endAngle: a1, clockwise: false)
        cg.addArc(center: endCapCenter, radius: cap, startAngle: a1, endAngle: a1 + .pi, clockwise: false)
        cg.addArc(center: center, radius: rIn, startAngle: a1, endAngle: a0, clockwise: true)
        cg.addArc(center: startCapCenter, radius: cap, startAngle: a0 + .pi, endAngle: a0, clockwise: false)
        cg.closeSubpath()
        return Path(cg)
      }
      // Closed-form 2-cubic-Bézier parallel offset + semicircular round endcaps for compressed
      // elliptical arc (0 < bend < 1): zero loops and zero CGPathCreateCopyByStrokingPath tessellation.
      let cx = rect.midX
      let topY = rect.minY + cap
      let r = radius
      let b = bend
      let k = Self.halfArcKappa

      // At ends a0/a1: cos = ±0.6, sin = -0.8. Normal magnitude & tangent speed share one hypot().
      let b06 = 0.6 * b
      let endDenomSq = 0.64 + b06 * b06
      let endDenom = sqrt(endDenomSq)
      let invEndDenom = 1.0 / endDenom
      // Outward unit normal at right end (a1): (+0.6*b, -0.8) / endDenom; left end (a0) mirrors X.
      let nx = b06 * invEndDenom
      let ny = -0.8 * invEndDenom
      // Unit tangent at right end (a1): (0.8, +0.6*b) / endDenom; left end (a0) has (0.8, -0.6*b) / endDenom.
      let tx = 0.8 * invEndDenom
      let ty = b06 * invEndDenom

      let endDx = 0.6 * r
      let endY = topY + 0.2 * r * b
      let startCenter = CGPoint(x: cx - endDx, y: endY)
      let endCenter = CGPoint(x: cx + endDx, y: endY)

      // Offset-curve derivative magnitudes at ends and top apex for C2-accurate Hermite handles.
      let endCurvTerm = cap * b / endDenomSq
      let endSpeedBase = r * endDenom
      let outerEndH = k * (endSpeedBase + endCurvTerm)
      let innerEndH = k * max(0, endSpeedBase - endCurvTerm)
      let outerMidH = k * (r + cap * b)
      let innerMidH = k * max(0, r - cap * b)

      let capNx = cap * nx
      let capNy = cap * ny

      let outerStart = CGPoint(x: startCenter.x - capNx, y: startCenter.y + capNy)
      let outerMid = CGPoint(x: cx, y: topY - cap)
      let outerEnd = CGPoint(x: endCenter.x + capNx, y: endCenter.y + capNy)

      let innerEnd = CGPoint(x: endCenter.x - capNx, y: endCenter.y - capNy)
      let innerMid = CGPoint(x: cx, y: topY + cap)
      let innerStart = CGPoint(x: startCenter.x + capNx, y: startCenter.y - capNy)

      let endNormalAngle = atan2(ny, nx)
      let startNormalAngle = atan2(ny, -nx)

      let cg = CGMutablePath()
      cg.move(to: outerStart)
      cg.addCurve(
        to: outerMid,
        control1: CGPoint(x: outerStart.x + outerEndH * tx, y: outerStart.y - outerEndH * ty),
        control2: CGPoint(x: outerMid.x - outerMidH, y: outerMid.y))
      cg.addCurve(
        to: outerEnd,
        control1: CGPoint(x: outerMid.x + outerMidH, y: outerMid.y),
        control2: CGPoint(x: outerEnd.x - outerEndH * tx, y: outerEnd.y - outerEndH * ty))
      cg.addArc(center: endCenter, radius: cap, startAngle: endNormalAngle, endAngle: endNormalAngle + .pi, clockwise: false)
      cg.addCurve(
        to: innerMid,
        control1: CGPoint(x: innerEnd.x - innerEndH * tx, y: innerEnd.y - innerEndH * ty),
        control2: CGPoint(x: innerMid.x + innerMidH, y: innerMid.y))
      cg.addCurve(
        to: innerStart,
        control1: CGPoint(x: innerMid.x - innerMidH, y: innerMid.y),
        control2: CGPoint(x: innerStart.x + innerEndH * tx, y: innerStart.y - innerEndH * ty))
      cg.addArc(center: startCenter, radius: cap, startAngle: startNormalAngle + .pi, endAngle: startNormalAngle, clockwise: false)
      cg.closeSubpath()
      return Path(cg)
    }
  }

  /// Reveal the action only once the rising arch has cleared its hit target.
  struct ArcAction<Content: View>: View, Animatable {
    var bend: CGFloat
    @ViewBuilder let content: () -> Content

    nonisolated var animatableData: CGFloat {
      get { bend }
      set { bend = newValue }
    }

    var body: some View {
      let reveal = min(1, max(0, (bend - 0.65) / 0.35))
      if reveal > 0 {
        content()
          .scaleEffect(0.65 + 0.35 * reveal)
          .opacity(reveal)
          .allowsHitTesting(reveal > 0.95)
          .accessibilityHidden(reveal < 0.95)
          .padding(.bottom, ToolArc.sendPadding * bend)
      }
    }
  }

  struct EditorDone: View {
    let label: String
    let action: () -> Void

    var body: some View {
      Button(action: action) {
        Image(systemName: "checkmark")
          .font(.title3.bold())
          .foregroundStyle(Theme.onMediaAction)
          .frame(width: 64, height: 64)
          .contentShape(.circle)
      }
      .buttonStyle(.plain)
      .glassEffect(.regular.tint(Theme.mediaAction).interactive(), in: .circle)
      .accessibilityLabel(label)
    }
  }

  /// Draw and Text replace all five controls in place. The keyboard takes the
  /// space reserved for Send as the text controls straighten into a capsule.
  struct EditorArc<Content: View>: View, Animatable {
    var bend: CGFloat = 1
    @ViewBuilder let content: () -> Content

    nonisolated var animatableData: CGFloat {
      get { bend }
      set { bend = newValue }
    }

    var body: some View {
      let open = ToolArc(flat: false, progress: 1)
      let arc = ToolArc(flat: false, progress: 1, bend: bend)
      Group(subviews: content()) { buttons in
        ZStack {
          ForEach(buttons.indices, id: \.self) { index in
            buttons[index].position(arc.position(slot: index - 2))
          }
        }
        .frame(width: arc.width, height: arc.height)
        .glassEffect(.regular, in: arc)
        .glassEffectTransition(.identity)
      }
      .padding(.bottom, (ToolArc.sendPadding + open.bottomInset) * bend)
    }
  }

  // Drive the glass outline and the four tool positions with the same presentation value.
  private struct ReviewToolStrip: View, Animatable {
    var progress: CGFloat
    var bend: CGFloat
    let wide: Bool
    let opened: Bool
    let saved: Bool
    let saving: Bool
    let select: (ReviewTool) -> Void
    let toggle: () -> Void

    nonisolated var animatableData: AnimatablePair<CGFloat, CGFloat> {
      get { .init(progress, bend) }
      set { progress = newValue.first; bend = newValue.second }
    }

    var body: some View {
      let arc = ToolArc(flat: wide, progress: progress, bend: bend)
      let reveal = min(1, max(0, (progress - 0.25) / 0.6))
      return ZStack {
        ForEach(reveal > 0 ? ReviewTool.allCases : [], id: \.self) { tool in
          Group {
            if tool == .save && saving {
              ProgressView().tint(.white).accessibilityLabel("Saving to Photos")
            } else if tool == .save && saved {
              Image(systemName: "checkmark.circle.fill")
                .accessibilityLabel("Saved to Photos")
            } else {
              Button { select(tool) } label: {
                Image(systemName: tool.icon)
                  .frame(width: 48, height: 48)
                  .contentShape(.circle)
              }
              .buttonStyle(.plain)
              .accessibilityLabel(tool.title)
            }
          }
          .font(.system(size: 21, weight: .semibold))
          .scaleEffect(0.55 + 0.45 * reveal)
          .opacity(reveal)
          .position(arc.position(tool))
          .allowsHitTesting(opened && progress > 0.8)
          .accessibilityHidden(!opened)
        }
        // A sibling outside the glass can end up underneath it in GlassEffectContainer.
        if !wide { foldButton.position(x: arc.width / 2, y: arc.toggleY) }
      }
      .frame(width: arc.width, height: arc.height)
      .background(.black.opacity(0.58 * (1 - Double(progress))), in: arc)
      .glassEffect(.regular, in: arc)
      .glassEffectTransition(.identity)
      .padding(.bottom, ToolArc(flat: wide, progress: progress).bottomInset * bend)
      .frame(minHeight: wide ? 56 : 128, alignment: .bottom)
      .padding(.bottom, wide ? 0 : ToolArc.sendPadding * bend)
    }

    private var foldButton: some View {
      Button(action: toggle) {
        Image(systemName: "chevron.down")
          .font(.system(size: 18, weight: .heavy))
          .foregroundStyle(.white)
          .rotationEffect(.degrees(180 * (1 - Double(progress))))
          .frame(width: 34, height: 34)
          .background(.black.opacity(0.58 * Double(progress)), in: .circle)
          .frame(width: 76 - 28 * progress, height: 48)
          .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityLabel(opened ? "Collapse tools" : "Expand tools")
    }
  }

  struct ReviewArc<Recipient: View, Send: View>: View {
    @Binding var opened: Bool
    var keyboardLift: CGFloat = 0
    let availableWidth: CGFloat
    let recipient: Recipient?
    let saved: Bool
    let saving: Bool
    let select: (ReviewTool) -> Void
    @ViewBuilder let send: () -> Send
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var wide: Bool { availableWidth >= 588 }

    private var bend: CGFloat { keyboardLift > 0 && !wide ? 0 : 1 }

    private var tools: some View {
      ReviewToolStrip(
        progress: wide || opened ? 1 : 0, bend: bend, wide: wide, opened: opened,
        saved: saved, saving: saving, select: select, toggle: toggleTools)
    }

    private func toggleTools() {
      let animation: Animation = wide
        ? .easeOut(duration: opened ? 0.14 : 0.18)
        : .timingCurve(0.22, 0.08, 0.16, 1, duration: opened ? 0.2 : 0.24)
      withAnimation(reduceMotion ? nil : animation) { opened.toggle() }
    }

    private var toggle: some View {
      Button(action: toggleTools) {
        Image(systemName: "slider.horizontal.3")
          .font(.title3.weight(.semibold))
          .rotationEffect(.degrees(opened && !reduceMotion ? 90 : 0))
          .frame(width: 56, height: 56)
          .contentShape(.circle)
      }
      .buttonStyle(.plain)
      .glassEffect(.regular.interactive(), in: .circle)
      .accessibilityLabel(opened ? "Collapse tools" : "Expand tools")
    }

    var body: some View {
      if wide {
        let recipientWidth = min(264, availableWidth - 366)
        HStack(spacing: 10) {
          toggle
          if opened {
            tools.transition(reduceMotion ? .identity : .scale(scale: 0.8, anchor: .leading).combined(with: .opacity))
          }
          if let recipient { recipient.frame(maxWidth: recipientWidth) }
          send()
        }
        .frame(maxWidth: recipient == nil ? 356 : 366 + recipientWidth, alignment: .trailing)
      } else {
        tools
          .overlay(alignment: .bottom) { ArcAction(bend: bend) { send() } }
          .frame(maxWidth: .infinity)
          .padding(.bottom, keyboardLift)
      }
    }
  }

  struct ReviewWheel<Send: View>: View {
    let saved: Bool
    let select: (ReviewTool) -> Void
    @ViewBuilder let send: () -> Send
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false
    private struct Tracking: Equatable { let tool: ReviewTool? }
    @GestureState private var pointing: Tracking?
    private let radius: CGFloat = 98
    private let hub: CGFloat = 28

    private func choice(_ point: CGPoint) -> ReviewTool? {
      let tool = ReviewTool.at(point, radius: radius)
      return saved && tool == .save ? nil : tool
    }

    private var active: ReviewTool? { pointing?.tool }

    private var open: Bool { expanded || pointing != nil }

    private func choose(_ tool: ReviewTool) {
      expanded = false
      select(tool)
    }

    var body: some View {
      ZStack {
        wheel
        HStack(spacing: 12) {
          Button {
            select(.save)
          } label: {
            Image(systemName: saved ? "checkmark" : ReviewTool.save.icon)
              .font(.title3.weight(.semibold))
              .frame(width: hub * 2, height: hub * 2)
              .contentShape(.circle)
          }
          .buttonStyle(.plain)
          .glassEffect(.regular.interactive(), in: .circle)
          .accessibilityLabel(saved ? "Saved to Photos" : "Save to Photos")
          .disabled(saved)
          Color.clear.frame(width: hub * 2, height: 1).allowsHitTesting(false)
          send().frame(width: hub * 2)
        }
        .opacity(open ? 0 : 1)
        .allowsHitTesting(!open)
        .accessibilityHidden(open)
        .animation(open || reduceMotion ? nil : .easeOut(duration: 0.1), value: open)
      }
    }

    private var wheel: some View {
      ZStack {
        // Liquid Glass can remain visible at zero opacity. Remove the closed dial.
        ZStack {
          if open {
            ZStack {
              ForEach(ReviewTool.allCases, id: \.self) { tool in
                sector(tool)
              }
            }
            .frame(width: radius * 2, height: radius * 2)
            .glassEffect(.regular, in: .circle)
            .transition(reduceMotion ? .identity : .scale(scale: 0.78).combined(with: .opacity))
          }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: open ? 0.12 : 0.09), value: open)
        Circle()
          .fill(Theme.mediaAction)
          .frame(width: hub * 2, height: hub * 2)
          .overlay {
            if let active {
              Text(active.title).font(.caption.bold()).lineLimit(1).minimumScaleFactor(0.7)
                .padding(.horizontal, 5)
            } else {
              Image(systemName: "slider.horizontal.3").font(.title3.weight(.semibold))
            }
          }
          .scaleEffect(pointing != nil && !reduceMotion ? 0.92 : 1)
          .foregroundStyle(Theme.onMediaAction)
          .accessibilityElement(children: .ignore)
          .accessibilityLabel(expanded ? "Collapse tools" : "Expand tools")
          .accessibilityAddTraits(.isButton)
          .accessibilityAction { expanded.toggle() }
      }
      .frame(width: radius * 2, height: radius * 2)
      .contentShape(Circle().inset(by: expanded ? 0 : radius - hub))
      .gesture(
        DragGesture(minimumDistance: 0)
          .updating($pointing) { value, state, _ in
            let next = Tracking(tool: choice(value.location))
            if state != next { state = next }
          }
          .onEnded { value in
            if let tool = choice(value.location) { choose(tool) }
          }
          .simultaneously(
            with: SpatialTapGesture().onEnded { value in
              if hypot(value.location.x - radius, value.location.y - radius) < hub {
                expanded.toggle()
              }
            })
      )
      .sensoryFeedback(.selection, trigger: active) { _, new in new != nil }
    }

    private func sector(_ tool: ReviewTool) -> some View {
      let degrees = Double(tool.rawValue * 90 - 90)
      let selected = active == tool
      let done = tool == .save && saved
      return Image(systemName: done ? "checkmark" : tool.icon)
        .font(.system(size: 23, weight: .semibold))
        .foregroundStyle(selected ? Theme.onMediaAction : .white)
        .frame(width: 56, height: 56)
        .background(Theme.mediaAction.opacity(selected ? 1 : 0), in: .circle)
        .accessibilityLabel(done ? "Saved" : tool.title)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { if !done { choose(tool) } }
        .scaleEffect(selected && !reduceMotion ? 1.1 : 1)
        .offset(x: 66 * cos(degrees * .pi / 180), y: 66 * sin(degrees * .pi / 180))
        .opacity(done ? 0.5 : 1)
    }
  }
#endif
