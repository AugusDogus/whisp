import SwiftUI

/// Caption editing over a capture (port of Expo `caption-editor.tsx`): tap
/// empty space to add a caption there, tap a caption to edit it, drag one to
/// move it. An empty caption is removed when editing ends.
struct CaptionEditor: View {
  @Binding var captions: [Caption]
  @Binding var editing: Caption.ID?
  var markup: MarkupEditor?
  @FocusState private var focused: Caption.ID?
  @State private var drag: (id: Caption.ID, offset: CGFloat)?

  var body: some View {
    GeometryReader { proxy in
      let canvas = proxy.size
      ZStack(alignment: .topLeading) {
        background(canvas: canvas)
        ForEach(captions) { caption in
          bar(binding(for: caption), canvas: canvas)
        }
      }
    }
    .onChange(of: editing) { _, id in focused = id }
    .onChange(of: focused) { _, id in
      if id == nil, editing != nil { finishEditing() }
    }
    .accessibilityElement(children: .contain)
    .accessibilityAction(named: "Add caption") { add(at: 0.4) }
  }

  @ViewBuilder
  private func background(canvas: CGSize) -> some View {
    #if DEBUG
      if let markup, !markup.stamps.isEmpty {
        StampLayer(editor: markup, canvas: canvas, editing: editing) { stamp in
          guard case .text(let text, let style, let ink) = stamp.content else { return }
          var caption = Caption(id: stamp.id, text: text, y: stamp.center.y)
          caption.style = style
          caption.ink = ink
          captions.append(caption)
          editing = caption.id
        } tapEmpty: { point in
          tapEmpty(at: point, canvas: canvas)
        }
      } else {
        emptySpace(canvas: canvas)
      }
    #else
      emptySpace(canvas: canvas)
    #endif
  }

  private func emptySpace(canvas: CGSize) -> some View {
    Color.clear
      .contentShape(.rect)
      .onTapGesture { location in tapEmpty(at: location, canvas: canvas) }
      .accessibilityHidden(true)
  }

  func binding(for caption: Caption) -> Binding<Caption> {
    $captions.field(for: caption)
  }

  @ViewBuilder
  private func bar(_ caption: Binding<Caption>, canvas: CGSize) -> some View {
    let value = caption.wrappedValue
    let isEditing = editing == value.id
    let height = CaptionStyle.barHeight(for: value.text, width: canvas.width)
    let offset = drag?.id == value.id ? drag?.offset ?? 0 : 0
    Group {
      if isEditing {
        TextField("", text: caption.text, axis: .vertical)
          .focused($focused, equals: value.id)
          .submitLabel(.done)
          .onSubmit { finishEditing() }
          .onChange(of: value.text) { previous, text in
            // A vertical field can insert a newline at the cursor instead of submitting.
            if text.contains("\n"), text.filter({ $0 != "\n" }) == previous {
              caption.wrappedValue.text = previous
              finishEditing()
            } else {
              let trimmed = String(text.prefix(CaptionStyle.maxLength)).replacingOccurrences(of: "\n", with: " ")
              if trimmed != text { caption.wrappedValue.text = trimmed }
            }
          }
          .accessibilityLabel("Caption")
      } else {
        Text(value.text)
          .frame(maxWidth: .infinity)
          .accessibilityLabel("Caption: \(value.text)")
          .accessibilityAddTraits(.isButton)
          .accessibilityHint("Double-tap to edit")
          .accessibilityAdjustableAction { direction in
            let step: CGFloat = direction == .increment ? -0.05 : 0.05
            caption.wrappedValue.y = CaptionStyle.clampedY(value.y + step, text: value.text, canvas: canvas)
          }
          .accessibilityAction(named: "Delete") { remove(value.id) }
      }
    }
    #if DEBUG
      .font(value.style.map { Font($0.font(size: 30)) } ?? .system(size: CaptionStyle.fontSize))
      .foregroundStyle(value.style == nil ? Color.white : Color(uiColor: value.ink.color))
    #else
      .font(.system(size: CaptionStyle.fontSize))
      .foregroundStyle(.white)
    #endif
    .dynamicTypeSize(.large)
    .tint(.white)
    .multilineTextAlignment(.center)
    .padding(.horizontal, CaptionStyle.horizontalPadding)
    .padding(.vertical, CaptionStyle.verticalPadding)
    .frame(width: canvas.width, alignment: .center)
    .frame(minHeight: height)
    .background(.black.opacity(CaptionStyle.backgroundOpacity))
    .contentShape(.rect)
    .offset(y: (isEditing ? min(value.y, 0.4) : value.y) * canvas.height + offset)
    .onTapGesture { if !isEditing { startEditing(value.id) } }
    .gesture(
      DragGesture(minimumDistance: 6)
        .onChanged { gesture in
          guard editing == nil else { return }
          drag = (value.id, gesture.translation.height)
        }
        .onEnded { gesture in
          guard editing == nil else { return }
          let proposed = value.y + gesture.translation.height / canvas.height
          caption.wrappedValue.y = CaptionStyle.clampedY(proposed, text: value.text, canvas: canvas)
          drag = nil
        },
      isEnabled: editing == nil)
  }

  private func tapEmpty(at location: CGPoint, canvas: CGSize) {
    if editing != nil {
      finishEditing()
      return
    }
    add(at: CaptionStyle.clampedY(location.y / max(canvas.height, 1), text: "", canvas: canvas))
  }

  private func add(at y: CGFloat) {
    let caption = Caption(y: y)
    captions.append(caption)
    editing = caption.id
  }

  private func startEditing(_ id: Caption.ID) {
    if editing != nil { finishEditing() }
    editing = id
  }

  /// Stops editing and drops empty captions.
  func finishEditing() {
    Self.finishEditing(captions: &captions, editing: &editing, markup: markup)
    focused = nil
  }

  static func finishEditing(captions: inout [Caption], editing: inout Caption.ID?, markup: MarkupEditor?) {
    #if DEBUG
      if let editing, let caption = captions.first(where: { $0.id == editing }), let markup {
        markup.finishText(caption)
        if caption.style != nil { captions.removeAll { $0.id == editing } }
      }
    #endif
    captions.removeAll(where: \.isEmpty)
    editing = nil
  }

  private func remove(_ id: Caption.ID) {
    captions.removeAll { $0.id == id }
    if editing == id { editing = nil }
  }
}

extension Binding where Value == [Caption] {
  // SwiftUI can read or write the field as it resigns focus, after its
  // caption was removed. The old array index may now belong to another bar.
  func field(for caption: Caption) -> Binding<Caption> {
    Binding<Caption>(
      get: { wrappedValue.first { $0.id == caption.id } ?? caption },
      set: { updated in
        guard let index = wrappedValue.firstIndex(where: { $0.id == caption.id }) else { return }
        wrappedValue[index] = updated
      })
  }
}
