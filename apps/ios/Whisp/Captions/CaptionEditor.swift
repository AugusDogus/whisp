import SwiftUI

/// Caption editing over a capture (port of Expo `caption-editor.tsx`): tap
/// empty space to add a caption there, tap a caption to edit it, drag one to
/// move it. An empty caption is removed when editing ends.
struct CaptionEditor: View {
  @Binding var captions: [Caption]
  @Binding var editing: Caption.ID?
  @FocusState private var focused: Caption.ID?
  @State private var drag: (id: Caption.ID, offset: CGFloat)?

  var body: some View {
    GeometryReader { proxy in
      let canvas = proxy.size
      ZStack(alignment: .topLeading) {
        Color.clear
          .contentShape(.rect)
          .onTapGesture { location in tapEmpty(at: location, canvas: canvas) }
          .accessibilityHidden(true)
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

  // SwiftUI can read or write the field as it resigns focus, after its
  // caption was removed. The old array index may now belong to another bar.
  func binding(for caption: Caption) -> Binding<Caption> {
    Binding(
      get: { captions.first { $0.id == caption.id } ?? caption },
      set: { updated in
        guard let index = captions.firstIndex(where: { $0.id == caption.id }) else { return }
        captions[index] = updated
      })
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
    .font(.system(size: CaptionStyle.fontSize))
    .dynamicTypeSize(.large)
    .foregroundStyle(.white)
    .tint(.white)
    .multilineTextAlignment(.center)
    .padding(.horizontal, CaptionStyle.horizontalPadding)
    .padding(.vertical, CaptionStyle.verticalPadding)
    .frame(width: canvas.width, alignment: .center)
    .frame(minHeight: height)
    .background(.black.opacity(CaptionStyle.backgroundOpacity))
    .contentShape(.rect)
    .offset(y: value.y * canvas.height + offset)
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
    captions.removeAll(where: \.isEmpty)
    editing = nil
    focused = nil
  }

  private func remove(_ id: Caption.ID) {
    captions.removeAll { $0.id == id }
    if editing == id { editing = nil }
  }
}
