import SwiftUI
import WhispCore

/// Signed-in shell: friends, camera, and profile on a Liquid Glass tab bar
/// (a sidebar on iPad), plus the view-once viewer over everything, zooming
/// out of the avatar that opened it.
struct MainTabView: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Namespace private var viewerNamespace
  @Environment(\.horizontalSizeClass) private var sizeClass
  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.scenePhase) private var scenePhase
  @State private var isLandscape = false

  // The shell stays mounted when the camera tab disappears, so even a quick
  // switch away can stop the session while it is starting.
  private var cameraShouldRun: Bool {
    router.tab == .camera && router.viewer == nil && model.camera.capture == nil
      && scenePhase != .background && model.onboardingComplete
  }

  /// Capture review and recording are full bleed: the camera hides the tab
  /// bar itself, and the iPad sidebar with it (`TabSidebarHidden`).
  private var cameraIsFullBleed: Bool {
    router.tab == .camera && (model.camera.capture != nil || model.camera.isRecording)
  }

  /// Send notices sit just above the tab bar (and the outbox accessory), clear
  /// of the title and toolbar. The camera shows them itself, in the hearth
  /// pill's place.
  private var noticeBottomClearance: CGFloat {
    // iPad's tab bar is at the top.
    guard sizeClass == .compact else { return 16 }
    let accessory = model.activeSends > 0 || model.outbox.contains(where: \.isPaused)
    return 70 + (accessory ? 56 : 0)
  }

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
      Tab(value: AppTab.profile) {
        ProfileScreen()
      } label: {
        Label {
          Text("Profile")
        } icon: {
          profileIcon
        }
      }
      Tab(value: AppTab.search, role: .search) {
        SearchScreen()
      }
    }
    .tabViewStyle(.sidebarAdaptable)
    // iPad in landscape starts with the sidebar; portrait keeps the bar.
    .defaultAdaptableTabBarPlacement(isLandscape ? .sidebar : .tabBar)
    .onGeometryChange(for: Bool.self, of: { $0.size.width > $0.size.height }) { isLandscape = $0 }
    .background { TabSidebarHidden(isHidden: cameraIsFullBleed, isLandscape: isLandscape) }
    .task(id: cameraShouldRun) {
      if cameraShouldRun { await model.camera.start() } else { await model.camera.stop() }
    }
    .onDisappear {
      Task { await model.camera.stop() }
    }
    .background {
      EmberTabBadges(tab: router.tab, hidden: cameraIsFullBleed, count: model.unreadCount, signal: UIColor(Theme.signal))
    }
    // The camera always shows the whole bar: its Friends badge is the way to
    // new whisps, and a bar minimized on Friends must not strand it.
    .tabBarMinimizeBehavior(router.tab == .camera ? .never : .onScrollDown)
    .modifier(OutboxAccessory())
    .environment(\.viewerNamespace, viewerNamespace)
    .overlay(alignment: .bottom) {
      if router.tab != .camera {
        ToastView(toast: $model.sendNotice, edge: .bottom)
          .padding(.horizontal, 16)
          .padding(.bottom, noticeBottomClearance)
      }
    }
    .fullScreenCover(
      item: $router.viewer,
      onDismiss: {
        router.viewerSource = nil
        router.isViewerUp = false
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

extension MainTabView {
  /// Your own face as the Profile tab's icon, ringed while Profile is open.
  /// Tab bar items draw images, so the face is rendered to one.
  @MainActor fileprivate var profileIcon: Image {
    guard let account = model.account else { return Image(systemName: "person.crop.circle.fill") }
    let renderer = ImageRenderer(
      content: ProfileTabFace(person: model.person(for: account.id), selected: router.tab == .profile)
        .environment(\.colorScheme, colorScheme))
    renderer.scale = 3
    guard let image = renderer.uiImage else { return Image(systemName: "person.crop.circle.fill") }
    return Image(uiImage: image.withRenderingMode(.alwaysOriginal))
  }
}

/// A 26 pt face; selected, a ring in the label color around it.
private struct ProfileTabFace: View {
  let person: Person
  let selected: Bool

  var body: some View {
    Avatar(person, size: selected ? 22 : 26)
      .padding(selected ? 2 : 0)
      .overlay { if selected { Circle().strokeBorder(Color.primary, lineWidth: 1.5) } }
      .frame(width: 28, height: 28)
  }
}

/// SwiftUI replaces the badge appearance when the camera's dark bar arrives.
/// Recheck once after selection settles, cancelling work for an abandoned tab.
private struct EmberTabBadges: UIViewRepresentable {
  let tab: AppTab
  let hidden: Bool
  let count: Int
  let signal: UIColor

  final class Coordinator {
    var pending: Task<Void, Never>?
  }

  func makeCoordinator() -> Coordinator { Coordinator() }

  func makeUIView(context: Context) -> UIView {
    let view = UIView()
    view.isUserInteractionEnabled = false
    view.isAccessibilityElement = false
    return view
  }

  func updateUIView(_ view: UIView, context: Context) {
    context.coordinator.pending?.cancel()
    guard count > 0, !hidden else { return }
    context.coordinator.pending = Task { @MainActor [weak view] in
      guard !Task.isCancelled else { return }
      tintBadges(in: view?.window)
      do { try await Task.sleep(for: .milliseconds(600)) } catch { return }
      tintBadges(in: view?.window)
    }
  }

  private func tintBadges(in window: UIWindow?) {
    guard let root = window?.rootViewController else { return }
    for controller in UITabBarController.all(under: root) {
      let bar = controller.tabBar
      if let tinted = tinted(bar.standardAppearance) { bar.standardAppearance = tinted }
      if let tinted = tinted(bar.scrollEdgeAppearance) { bar.scrollEdgeAppearance = tinted }
      // The selected item's appearance can style the entire bar, including
      // the Friends badge while Camera is selected.
      for item in bar.items ?? [] {
        if item.badgeColor != signal {
          item.badgeColor = signal
          item.setBadgeTextAttributes([.foregroundColor: UIColor.white], for: .normal)
        }
        if let tinted = tinted(item.standardAppearance) { item.standardAppearance = tinted }
        if let tinted = tinted(item.scrollEdgeAppearance) { item.scrollEdgeAppearance = tinted }
      }
    }
  }

  /// Never replace unchanged appearances during the glass transition.
  private func tinted(_ appearance: UITabBarAppearance?) -> UITabBarAppearance? {
    guard let appearance, appearance.stackedLayoutAppearance.normal.badgeBackgroundColor != signal else { return nil }
    let copy = appearance.copy()
    for layout in [copy.stackedLayoutAppearance, copy.inlineLayoutAppearance, copy.compactInlineLayoutAppearance] {
      for state in [layout.normal, layout.selected] {
        state.badgeBackgroundColor = signal
        state.badgeTextAttributes = [.foregroundColor: UIColor.white]
      }
    }
    return copy
  }
}

extension UITabBarController {
  /// The tab bar controllers SwiftUI's `TabView` built, at or under `controller`.
  static func all(under controller: UIViewController) -> [UITabBarController] {
    let own = (controller as? UITabBarController).map { [$0] } ?? []
    return own + controller.children.flatMap(all(under:))
  }
}

/// Hides iPad's tab sidebar while `isHidden`, and shows it again after, if
/// this hid it (a sidebar the person closed stays closed). The sidebar
/// ignores `toolbarVisibility(.hidden, for: .tabBar)`, which hides only the
/// bar, so without this a capture review or recording in landscape kept the
/// sidebar over the photo.
private struct TabSidebarHidden: UIViewRepresentable {
  let isHidden: Bool
  /// Rotation can bring the sidebar back: hide it again.
  let isLandscape: Bool

  final class Coordinator {
    var hid: Set<ObjectIdentifier> = []
  }

  func makeCoordinator() -> Coordinator { Coordinator() }

  func makeUIView(context: Context) -> UIView {
    let view = UIView()
    view.isUserInteractionEnabled = false
    view.isAccessibilityElement = false
    return view
  }

  func updateUIView(_ view: UIView, context: Context) {
    let coordinator = context.coordinator
    let isHidden = isHidden
    // After this update, once SwiftUI has applied the placement for the
    // current orientation.
    Task { @MainActor in
      guard let root = view.window?.rootViewController else { return }
      for controller in UITabBarController.all(under: root) {
        let id = ObjectIdentifier(controller)
        if isHidden, !controller.sidebar.isHidden {
          controller.sidebar.isHidden = true
          coordinator.hid.insert(id)
        } else if !isHidden, coordinator.hid.remove(id) != nil {
          controller.sidebar.isHidden = false
        }
      }
    }
  }
}

/// Attached only to the root lists and viewfinder, outside the shutter controls.
struct TabSwipe: ViewModifier {
  let page: AppTab
  @Environment(Router.self) private var router
  @Environment(AppModel.self) private var model
  @Environment(\.horizontalSizeClass) private var sizeClass
  @Environment(\.layoutDirection) private var direction

  init(_ page: AppTab) { self.page = page }

  func body(content: Content) -> some View {
    let enabled = sizeClass == .compact && !model.camera.isCapturing
      && !model.camera.isRecording && model.camera.capture == nil
    content.gesture(PagePan(enabled: enabled) { left in
      let forward = direction == .leftToRight ? left : !left
      if let destination = router.swipeDestination(from: page, forward: forward) {
        router.tab = destination
      }
    })
  }
}

private struct PagePan: UIGestureRecognizerRepresentable {
  let enabled: Bool
  let swipe: (Bool) -> Void

  func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

  func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
    let pan = UIPanGestureRecognizer()
    pan.isEnabled = enabled
    pan.maximumNumberOfTouches = 1
    pan.delegate = context.coordinator
    return pan
  }

  func updateUIGestureRecognizer(_ pan: UIPanGestureRecognizer, context: Context) {
    pan.isEnabled = enabled
  }

  func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
    guard pan.state == .ended else { return }
    let delta = pan.translation(in: nil)
    guard abs(delta.x) > abs(delta.y) * 1.5,
      abs(delta.x) >= 60 || (abs(delta.x) >= 24 && abs(pan.velocity(in: nil).x) > 500)
    else { return }
    swipe(delta.x < 0)
  }

  final class Coordinator: NSObject, UIGestureRecognizerDelegate {
    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
      guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
      let velocity = pan.velocity(in: nil)
      return abs(velocity.x) > abs(velocity.y) * 1.5
    }

    // The New rail owns its horizontal gestures, including at either end.
    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
      var view = touch.view
      while let current = view {
        if let scroll = current as? UIScrollView,
          scroll.alwaysBounceHorizontal || scroll.contentSize.width > scroll.bounds.width + 1 { return false }
        view = current.superview
      }
      return true
    }

    func gestureRecognizer(
      _ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer
    ) -> Bool {
      other.view is UIScrollView
    }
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
        .onChange(of: model.outbox) { old, new in
          if new.allSent(after: old) { showsDone = true }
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

  /// Who the sends in flight (or paused) go to, with a short name each: a
  /// person's first name, a group's whole name.
  private var recipients: [(person: Person, label: String)] {
    let sending = model.outbox.filter { if case .sending = $0.status { true } else { false } }
    let active = sending.isEmpty ? model.outbox.filter(\.isPaused) : sending
    var seen = Set<String>()
    var people: [(person: Person, label: String)] = []
    for item in active {
      let ids = item.groupId.map { [$0] } ?? item.recipientIds
      for id in ids where seen.insert(id).inserted {
        if let groupId = item.groupId, id == groupId {
          let name = model.groupName(for: groupId)
          people.append((Person(id: groupId, name: name, imageURL: nil), name))
        } else {
          let person = model.person(for: id)
          people.append((person, person.firstName))
        }
      }
    }
    return people
  }

  private var title: String {
    if isDone { return "Sent" }
    if paused { return "Paused · Tap to retry" }
    return "Sending to \(RecipientSummary.text(recipients.map(\.label)))"
  }

  var body: some View {
    Button {
      if paused {
        // "Tap to retry" retries; Sending is one tap away on Profile.
        Task {
          do {
            try await model.retryPausedSends()
          } catch {
            model.sendNotice = Toast(text: Problem(error).message, systemImage: "exclamationmark.circle", tone: .failure)
          }
        }
      } else {
        router.tab = .profile
        router.profilePath = [.outbox]
      }
    } label: {
      HStack(spacing: 10) {
        FacePile(people: recipients.prefix(3).map(\.person), size: 24)
        if placement != .inline {
          Text(title)
            .font(.subheadline.weight(.semibold))
            .lineLimit(1)
            .truncationMode(.tail)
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
    .accessibilityHint(paused ? "Retries the paused whisps" : "Shows what's sending")
  }
}

extension OutboxItem {
  var isPaused: Bool {
    if case .blocked = status { true } else { false }
  }

  var isSending: Bool {
    if case .sending = status { true } else { false }
  }
}

extension [OutboxItem] {
  /// Whether this snapshot finishes `old`'s sends: something was sending,
  /// and every one of those jobs is now sent (or already dismissed), with
  /// nothing sending or paused. A failed send never reads as sent.
  func allSent(after old: [OutboxItem]) -> Bool {
    let finishing = Set(old.filter(\.isSending).map(\.jobId))
    guard !finishing.isEmpty, !contains(where: { $0.isSending || $0.isPaused }) else { return false }
    return allSatisfy { !finishing.contains($0.jobId) || $0.status == .sent }
  }
}

/// Up to three overlapping faces, newest first. Each face behind is cut away
/// 1.5 pt around the one in front, so overlaps read cleanly on any surface,
/// glass included.
struct FacePile: View {
  let people: [Person]
  var size: CGFloat = 24
  /// A thin ring around every face in this color, or none.
  var ring: Color?

  private var diameter: CGFloat { size + (ring == nil ? 0 : 3) }
  private static let gap: CGFloat = 1.5

  var body: some View {
    let overlap = diameter / 3
    HStack(spacing: -overlap) {
      ForEach(Array(people.enumerated()), id: \.element.id) { index, person in
        face(person)
          .mask {
            if index > 0 {
              // Knock out the face in front, plus a hairline gap.
              Rectangle()
                .overlay {
                  Circle()
                    .frame(width: diameter + 2 * Self.gap, height: diameter + 2 * Self.gap)
                    .offset(x: -(diameter - overlap))
                    .blendMode(.destinationOut)
                }
                .compositingGroup()
            } else {
              Rectangle()
            }
          }
          .zIndex(Double(people.count - index))
      }
    }
    .accessibilityHidden(true)
  }

  @ViewBuilder
  private func face(_ person: Person) -> some View {
    if let ring {
      Avatar(person, size: size)
        .padding(1.5)
        .overlay { Circle().strokeBorder(ring, lineWidth: 1.5) }
    } else {
      Avatar(person, size: size)
    }
  }
}

/// A small primary arc spinning on a faint track: work in flight.
struct SpinnerRing: View {
  var size: CGFloat = 16
  var lineWidth: CGFloat = 2.5

  var body: some View {
    ZStack {
      Circle().stroke(.secondary.opacity(0.3), lineWidth: lineWidth)
      AmbientClock { t in
        Circle()
          .trim(from: 0, to: 0.3)
          .stroke(Theme.primary, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
          .rotationEffect(.radians(t / 1.1 * 2 * .pi - .pi / 2))
      }
    }
    .frame(width: size, height: size)
    .accessibilityHidden(true)
  }
}
