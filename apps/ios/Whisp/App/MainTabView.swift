import SwiftUI
import WhispCore

/// Signed-in shell: friends, camera, and profile on a Liquid Glass tab bar
/// (a sidebar on iPad), plus the view-once viewer over everything, zooming
/// out of the avatar that opened it.
struct MainTabView: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Namespace private var viewerNamespace

  var body: some View {
    @Bindable var router = router
    @Bindable var model = model
    TabView(selection: $router.tab) {
      Tab("Friends", systemImage: "person.2.fill", value: AppTab.friends) {
        FriendsScreen()
      }
      .badge(model.unreadCount)
      Tab("Camera", systemImage: "camera.fill", value: AppTab.camera) {
        CameraScreen()
      }
      Tab("Profile", systemImage: "person.crop.circle.fill", value: AppTab.profile) {
        ProfileScreen()
      }
    }
    .tabViewStyle(.sidebarAdaptable)
    .tabBarMinimizeBehavior(.onScrollDown)
    .modifier(OutboxAccessory())
    .environment(\.viewerNamespace, viewerNamespace)
    .overlay(alignment: .top) { ToastView(toast: $model.sendNotice).padding(.horizontal, 16) }
    .fullScreenCover(
      item: $router.viewer,
      onDismiss: {
        router.viewerSource = nil
        Task { await model.refresh() }
      }
    ) { request in
      let viewer = ViewerScreen(model: ViewerModel(request: request, core: model.core))
      if let source = router.viewerSource {
        viewer.navigationTransition(.zoom(sourceID: source, in: viewerNamespace))
      } else {
        viewer
      }
    }
    .sensoryFeedback(.selection, trigger: router.tab)
  }
}

/// While whisps are sending, shows who they're going to above the tab bar,
/// then a checkmark for a moment once they're all sent.
private struct OutboxAccessory: ViewModifier {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var showsDone = false

  private var hasPaused: Bool { model.outbox.contains(where: \.isPaused) }

  func body(content: Content) -> some View {
    if #available(iOS 26.1, *) {
      content
        .tabViewBottomAccessory(isEnabled: (model.activeSends > 0 || showsDone || hasPaused) && router.tab != .camera) {
          OutboxAccessoryView(isDone: showsDone && model.activeSends == 0)
        }
        .onChange(of: model.activeSends) { old, new in
          if old > 0, new == 0, !model.outbox.contains(where: \.isPaused) { showsDone = true }
        }
        .task(id: showsDone) {
          guard showsDone else { return }
          do { try await Task.sleep(for: .seconds(1.2)) } catch { return }
          showsDone = false
        }
    } else {
      content
    }
  }
}

private struct OutboxAccessoryView: View {
  let isDone: Bool
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.tabViewBottomAccessoryPlacement) private var placement

  /// The newest send in flight, or a paused one waiting on a retry.
  private var paused: Bool { model.activeSends == 0 && model.outbox.contains(where: \.isPaused) }

  private var recipients: [Person] {
    let sending = model.outbox.filter { if case .sending = $0.status { true } else { false } }
    let active = sending.isEmpty ? model.outbox.filter(\.isPaused) : sending
    var seen = Set<String>()
    var people: [Person] = []
    for item in active {
      let ids = item.groupId.map { [$0] } ?? item.recipientIds
      for id in ids where seen.insert(id).inserted {
        if let groupId = item.groupId, id == groupId {
          people.append(Person(id: groupId, name: model.groupName(for: groupId), imageURL: nil))
        } else {
          people.append(model.person(for: id))
        }
      }
    }
    return people
  }

  private var title: String {
    if isDone { return "Sent" }
    if paused { return "Paused · Tap to retry" }
    let names = recipients.map { $0.name.split(separator: " ").first.map(String.init) ?? $0.name }
    return "Sending to \(RecipientSummary.text(names))"
  }

  var body: some View {
    Button {
      router.tab = .profile
      router.profilePath = [.outbox]
    } label: {
      HStack(spacing: 10) {
        FacePile(people: Array(recipients.prefix(3)), size: 24)
        if placement != .inline {
          Text(title)
            .font(.subheadline.weight(.semibold))
            .lineLimit(1)
            .contentTransition(.opacity)
        }
        Spacer(minLength: 0)
        Group {
          if isDone {
            Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
          } else if paused {
            Image(systemName: "pause.circle").foregroundStyle(Theme.ash)
          } else {
            SpinnerRing(size: 18)
          }
        }
        .font(.title3)
        .frame(width: 22, height: 22)
        .transition(.blurReplace)
      }
      .padding(.horizontal, 14)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .animation(.smooth(duration: 0.3), value: isDone)
    .sensoryFeedback(.success, trigger: isDone) { _, done in done }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(isDone ? "All whisps sent" : title)
    .accessibilityHint("Shows what's sending")
  }
}

extension OutboxItem {
  var isPaused: Bool {
    if case .blocked = status { true } else { false }
  }
}

/// Up to three overlapping faces, newest first.
struct FacePile: View {
  let people: [Person]
  var size: CGFloat = 24
  var ringColor: Color = Theme.ember
  var showsRings = false

  var body: some View {
    HStack(spacing: -size / 3) {
      ForEach(Array(people.enumerated()), id: \.element.id) { index, person in
        Avatar(person, size: size)
          .padding(showsRings ? 1.5 : 0)
          .overlay { if showsRings { Circle().strokeBorder(ringColor, lineWidth: 1.5) } }
          .zIndex(Double(people.count - index))
      }
    }
    .accessibilityHidden(true)
  }
}

/// A small ember arc spinning on a faint track: work in flight.
struct SpinnerRing: View {
  var size: CGFloat = 16
  var lineWidth: CGFloat = 2.5

  var body: some View {
    ZStack {
      Circle().stroke(.secondary.opacity(0.3), lineWidth: lineWidth)
      AmbientClock { t in
        Circle()
          .trim(from: 0, to: 0.3)
          .stroke(Theme.ember, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
          .rotationEffect(.radians(t / 1.1 * 2 * .pi - .pi / 2))
      }
    }
    .frame(width: size, height: size)
    .accessibilityHidden(true)
  }
}
