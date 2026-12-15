import SwiftUI

struct MarkupControls: View {
  let editor: MarkupEditor
  var useArc = false
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  private enum Panel { case tools, colors }
  @State private var panel: Panel?

  var body: some View {
    VStack(spacing: 8) {
      Spacer(minLength: 0)
      if let panel {
        Group {
          switch panel {
          case .tools: tools
          case .colors: InkPalette(editor: editor) { self.panel = nil }
          }
        }
        .padding(4)
        .glassEffect(.regular, in: .rect(cornerRadius: 26))
        .transition(.opacity)
      }
      #if DEBUG
        if useArc {
          EditorArc {
            drawingButtons
            icon("eraser", "Stroke eraser", selected: editor.tool == .eraser) {
              select(editor.tool == .eraser ? .brush(editor.lastBrush) : .eraser)
            }
          }
          .overlay(alignment: .bottom) {
            ArcAction(bend: 1) { EditorDone(label: "Done drawing", action: editor.finish) }
          }
        } else {
          toolbar
        }
      #else
        toolbar
      #endif
    }
    .buttonStyle(.plain)
    .foregroundStyle(.white)
    .font(.system(size: 19, weight: .medium))
    .padding(.horizontal, 12)
    .padding(.top, 8)
    .padding(.bottom, useArc ? 12 : 8)
    .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: panel)
    .sensoryFeedback(.selection, trigger: editor.tool)
  }

  @ViewBuilder
  private var drawingButtons: some View {
    icon("arrow.uturn.backward", "Undo") { editor.history.undo() }
      .disabled(!editor.history.canUndo)
    icon("arrow.uturn.forward", "Redo") { editor.history.redo() }
      .disabled(!editor.history.canRedo)
    if !useArc { Divider().frame(height: 22).padding(.horizontal, 4) }
    icon(currentTool.symbol, "Drawing tool", selected: panel == .tools) {
      panel = panel == .tools ? nil : .tools
    }
    .accessibilityValue(currentTool.name)
    Button {
      panel = panel == .colors ? nil : .colors
    } label: {
      InkSwatch(ink: editor.ink)
        .frame(width: 44, height: 44)
        .background(.white.opacity(panel == .colors ? 0.22 : 0), in: .circle)
        .contentShape(.circle)
    }
    .accessibilityLabel("Drawing color")
    .accessibilityValue(editor.ink.name)
  }

  private var toolbar: some View {
    HStack(spacing: 8) {
      HStack(spacing: 0) { drawingButtons }
        .padding(4)
        .glassEffect(.regular, in: .capsule)
      Button(action: editor.finish) {
        Image(systemName: "checkmark")
          .font(.headline)
          .foregroundStyle(Theme.onMediaAction)
          .frame(width: 28, height: 28)
      }
      .accessibilityLabel("Done drawing")
      .buttonStyle(.glassProminent)
      .buttonBorderShape(.circle)
      .tint(Theme.mediaAction)
    }
  }

  private var currentTool: (symbol: String, name: String) {
    if useArc {
      let kind = editor.lastBrush
      return (kind.symbol, "\(kind.rawValue), \(editor.weight.name)")
    }
    return switch editor.tool {
    case .brush(let kind): (kind.symbol, "\(kind.rawValue), \(editor.weight.name)")
    case .eraser: ("eraser", "Stroke eraser")
    }
  }

  private var tools: some View {
    VStack(spacing: 0) {
      HStack(spacing: 0) {
        ForEach(Markup.Stroke.Kind.allCases, id: \.self) { kind in
          icon(kind.symbol, kind.rawValue, selected: editor.tool == .brush(kind)) { select(.brush(kind)) }
        }
        if !useArc { icon("eraser", "Stroke eraser", selected: editor.tool == .eraser) { select(.eraser) } }
      }
      HStack(spacing: 0) {
        ForEach(Markup.Weight.allCases, id: \.self) { weight in
          let selected = editor.weight == weight && editor.tool != .eraser
          Button {
            editor.weight = weight
            if editor.tool == .eraser { editor.tool = .brush(editor.lastBrush) }
            panel = nil
          } label: {
            Capsule()
              .frame(width: 26, height: CGFloat(weight.rawValue))
              .frame(width: 72, height: 44)
              .background(.white.opacity(selected ? 0.22 : 0), in: .capsule)
              .contentShape(.capsule)
          }
          .accessibilityLabel("Line width, \(weight.name)")
          .accessibilityAddTraits(selected ? .isSelected : [])
        }
      }
    }
  }

  private func icon(_ name: String, _ label: String, selected: Bool = false, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Image(systemName: name)
        .frame(width: 44, height: 44)
        .background(.white.opacity(selected ? 0.22 : 0), in: .circle)
        .contentShape(.circle)
    }
    .accessibilityLabel(label)
    .accessibilityAddTraits(selected ? .isSelected : [])
  }

  private func select(_ tool: MarkupEditor.Tool) {
    panel = nil
    editor.tool = tool
  }
}

extension Markup.Stroke.Kind {
  fileprivate var symbol: String {
    switch self {
    case .pen: "pencil.tip"
    case .highlighter: "highlighter"
    case .arrow: "arrow.up.right"
    case .rectangle: "rectangle"
    case .ellipse: "circle"
    }
  }
}

extension Markup.Ink {
  var name: String { String(describing: self).capitalized }
}

extension Markup.Weight {
  fileprivate var name: String { String(describing: self).capitalized }
}

private struct InkSwatch: View {
  let ink: Markup.Ink
  var body: some View {
    Circle().fill(Color(uiColor: ink.color))
      .overlay(Circle().strokeBorder(.white.opacity(0.65), lineWidth: 1))
      .frame(width: 24, height: 24)
  }
}

struct InkPalette: View {
  let editor: MarkupEditor
  let didChoose: () -> Void

  var body: some View {
    ViewThatFits(in: .horizontal) {
      HStack(spacing: 0) { swatches(Markup.Ink.allCases) }
      VStack(spacing: 0) {
        HStack(spacing: 0) { swatches(Array(Markup.Ink.allCases.prefix(4))) }
        HStack(spacing: 0) { swatches(Array(Markup.Ink.allCases.suffix(4))) }
      }
    }
  }

  private func swatches(_ inks: [Markup.Ink]) -> some View {
    ForEach(inks, id: \.self) { ink in
      let selected = editor.ink == ink
      Button {
        editor.ink = ink
        if editor.tool == .eraser { editor.tool = .brush(editor.lastBrush) }
        didChoose()
      } label: {
        InkSwatch(ink: ink)
          .padding(4)
          .overlay(Circle().stroke(.white, lineWidth: selected ? 2 : 0))
          .frame(width: 44, height: 44)
          .contentShape(.circle)
      }
      .buttonStyle(.plain)
      .accessibilityLabel(ink.name)
      .accessibilityAddTraits(selected ? .isSelected : [])
    }
  }
}
