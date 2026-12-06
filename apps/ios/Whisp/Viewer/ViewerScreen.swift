import SwiftUI
import WhispCore

/// Full-screen, view-once whisps, story style. Tap to go to the next one (or
/// close after the last); leaving the app closes the viewer, and moving on
/// or closing deletes the decrypted file.
struct ViewerScreen: View {
  @State var model: ViewerModel
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var scenePhase
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?

  var body: some View {
    ZStack {
      Color.black.ignoresSafeArea()
      content
      scrims
    }
    .overlay(alignment: .top) { header }
    .overlay(alignment: .bottom) { footer }
    .contentShape(.rect)
    .onTapGesture { next() }
    .accessibilityAction(.escape) { close() }
    .task { await model.open() }
    .onChange(of: scenePhase) { _, phase in
      if phase != .active { close() }
    }
    .onDisappear { Task { await model.close() } }
    .statusBarHidden()
    .persistentSystemOverlays(.hidden)
    .environment(\.colorScheme, .dark)
    .sensoryFeedback(.selection, trigger: model.index)
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in close() }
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
    case .showing(.photo(let image)):
      Color.clear
        .overlay {
          Image(uiImage: image)
            .resizable()
            .scaledToFill()
        }
        .clipped()
        .ignoresSafeArea()
        .accessibilityElement()
        .accessibilityLabel("Photo from \(model.current.sender.name)")
        .accessibilityAddTraits(.isImage)
        // The image was decoded before this view exists, so appearing means
        // it is being displayed. Acknowledge only now.
        .onAppear { Task { await model.didDisplay() } }
        .id(model.current.item.deliveryId)
    case .showing(.video(let url, _)):
      LoopingVideo(
        url: url, isPlaying: scenePhase == .active && reporting == nil && blocking == nil,
        onReadyForDisplay: { Task { await model.didDisplay() } },
        onProgress: { model.updateProgress($0) }
      )
      .ignoresSafeArea()
      .accessibilityElement()
      .accessibilityLabel("Video from \(model.current.sender.name)")
      .accessibilityAddTraits(.startsMediaSession)
      .id(model.current.item.deliveryId)
    case .failed(let problem):
      ProblemCard(problem: problem) {
        Button(model.isLast ? "Close" : "Next") { next() }.buttonStyle(.glassProminent)
      }
      .padding()
    case .closed:
      EmptyView()
    }
  }

  /// Keeps the header and footer legible over bright media.
  private var scrims: some View {
    VStack(spacing: 0) {
      LinearGradient(
        stops: [.init(color: .black.opacity(0.6), location: 0), .init(color: .black.opacity(0.35), location: 0.6), .init(color: .clear, location: 1)],
        startPoint: .top, endPoint: .bottom
      )
      .frame(height: 220)
      Spacer(minLength: 0)
      LinearGradient(colors: [.clear, .black.opacity(0.45)], startPoint: .top, endPoint: .bottom)
        .frame(height: 140)
    }
    .ignoresSafeArea()
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  private var header: some View {
    VStack(spacing: 10) {
      if model.request.entries.count > 1 || model.current.item.mediaKind == .video {
        progressBars
      }
      GlassEffectContainer(spacing: 12) {
        HStack(spacing: 12) {
          HStack(spacing: 10) {
            Avatar(name: model.current.sender.name, imageURL: model.current.sender.imageURL, size: 32)
            VStack(alignment: .leading, spacing: 0) {
              Text(model.current.sender.name)
                .font(.subheadline.weight(.semibold))
              Text(model.current.item.receivedAt, format: .relative(presentation: .named))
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
          Menu {
            let subject = SafetySubject(id: model.current.sender.id, name: model.current.sender.name)
            Button("Report", systemImage: "flag") { reporting = subject }
            Button("Block", systemImage: "hand.raised", role: .destructive) { blocking = subject }
          } label: {
            Image(systemName: "ellipsis")
              .font(.system(size: 17, weight: .semibold))
              .frame(width: 28, height: 28)
          }
          .buttonStyle(.glass)
          .buttonBorderShape(.circle)
          .accessibilityLabel("More options for \(model.current.sender.name)")
          GlassIconButton(systemImage: "xmark", label: "Close", size: 44) { close() }
        }
      }
    }
    .padding(.horizontal, 16)
    .padding(.top, 8)
    .foregroundStyle(.white)
  }

  private var progressBars: some View {
    HStack(spacing: 4) {
      ForEach(Array(model.request.entries.indices), id: \.self) { index in
        Capsule()
          .fill(.white.opacity(0.28))
          .overlay(alignment: .leading) {
            GeometryReader { proxy in
              Capsule()
                .fill(.white)
                .frame(width: proxy.size.width * fill(for: index))
            }
          }
          .frame(height: 3)
      }
    }
    .accessibilityElement()
    .accessibilityLabel("Whisp \(model.index + 1) of \(model.request.entries.count)")
  }

  private func fill(for index: Int) -> Double {
    if index < model.index { return 1 }
    if index > model.index { return 0 }
    return max(0.06, model.progress)
  }

  @ViewBuilder
  private var footer: some View {
    if case .showing = model.phase {
      Label(model.isLast ? "Viewing once · tap to close" : "Viewing once · tap for next", systemImage: "eye")
        .font(.footnote.weight(.medium))
        .foregroundStyle(.white.opacity(0.8))
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .glassEffect(.regular, in: .capsule)
        .padding(.bottom, 12)
        .accessibilityHidden(true)
    }
  }

  private func next() {
    Task {
      if await !model.advance() { close() }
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
      .previewEnvironment(.signedIn)
  }

  #Preview("Viewer, failed") {
    ViewerScreen(model: PreviewEnvironment.notImplemented.viewerModel())
      .previewEnvironment(.signedIn)
  }
#endif
