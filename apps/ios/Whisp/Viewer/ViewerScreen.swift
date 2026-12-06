import SwiftUI
import WhispCore

/// Full-screen, view-once photo. Tap anywhere to close; leaving the app
/// closes it too, and closing deletes the decrypted file.
struct ViewerScreen: View {
  @State var model: ViewerModel
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var scenePhase

  var body: some View {
    ZStack {
      Color.black.ignoresSafeArea()
      content
    }
    .overlay(alignment: .top) { header }
    .overlay(alignment: .bottom) { footer }
    .contentShape(.rect)
    .onTapGesture { close() }
    .accessibilityAction(.escape) { close() }
    .task { await model.open() }
    .onChange(of: scenePhase) { _, phase in
      if phase != .active { close() }
    }
    .onDisappear { Task { await model.close() } }
    .statusBarHidden()
    .persistentSystemOverlays(.hidden)
    .environment(\.colorScheme, .dark)
  }

  @ViewBuilder
  private var content: some View {
    switch model.phase {
    case .opening:
      VStack(spacing: 14) {
        ProgressView().controlSize(.large).tint(.white)
        Text("Decrypting…")
          .font(.subheadline.weight(.medium))
          .foregroundStyle(.white.opacity(0.7))
      }
      .accessibilityElement(children: .combine)
    case .showing(let image):
      Color.clear
        .overlay {
          Image(uiImage: image)
            .resizable()
            .scaledToFill()
        }
        .clipped()
        .ignoresSafeArea()
        .accessibilityElement()
        .accessibilityLabel("Photo from \(model.request.senderName)")
        .accessibilityAddTraits(.isImage)
        // The image was decoded before this view exists, so appearing means
        // it is being displayed. Acknowledge only now.
        .onAppear { Task { await model.didDisplay() } }
    case .failed(let problem):
      ProblemCard(problem: problem) {
        Button("Close") { close() }.buttonStyle(.glassProminent)
      }
      .padding()
    case .closed:
      EmptyView()
    }
  }

  private var header: some View {
    GlassEffectContainer(spacing: 12) {
      HStack(spacing: 12) {
        HStack(spacing: 10) {
          Avatar(name: model.request.senderName, imageURL: model.request.senderImageURL, size: 32)
          VStack(alignment: .leading, spacing: 0) {
            Text(model.request.senderName)
              .font(.subheadline.weight(.semibold))
            Text(model.request.item.receivedAt, format: .relative(presentation: .named))
              .font(.caption)
              .foregroundStyle(.secondary)
          }
        }
        .padding(.leading, 6)
        .padding(.trailing, 16)
        .padding(.vertical, 6)
        .glassEffect(.regular, in: .capsule)
        .accessibilityElement(children: .combine)
        Spacer()
        GlassIconButton(systemImage: "xmark", label: "Close", size: 44) { close() }
      }
    }
    .padding(.horizontal, 16)
    .padding(.top, 8)
  }

  @ViewBuilder
  private var footer: some View {
    if case .showing = model.phase {
      Label("Viewing once · tap to close", systemImage: "eye")
        .font(.footnote.weight(.medium))
        .foregroundStyle(.white.opacity(0.8))
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .glassEffect(.clear, in: .capsule)
        .padding(.bottom, 12)
        .accessibilityHidden(true)
    }
  }

  private func close() {
    Task { await model.close() }
    dismiss()
  }
}

#if DEBUG
  #Preview("Viewer") {
    ViewerScreen(model: PreviewEnvironment.signedIn.viewerModel())
  }

  #Preview("Viewer, failed") {
    ViewerScreen(model: PreviewEnvironment.notImplemented.viewerModel())
  }
#endif
