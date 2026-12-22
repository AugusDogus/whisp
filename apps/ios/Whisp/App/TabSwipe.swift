import SwiftUI
import WhispCore

/// Attached only to the root lists and viewfinder, outside the shutter controls.
struct TabSwipe: ViewModifier {
  let page: AppTab
  @Environment(Router.self) private var router
  @Environment(AppModel.self) private var model
  @Environment(\.horizontalSizeClass) private var sizeClass
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.layoutDirection) private var direction

  init(_ page: AppTab) { self.page = page }

  func body(content: Content) -> some View {
    let enabled = sizeClass == .compact && !model.camera.isCapturing
      && !model.camera.isRecording && model.camera.capture == nil
    content.gesture(PagePan(enabled: enabled, page: page, router: router, direction: direction, reduceMotion: reduceMotion))
  }
}

/// Distances and velocities are signed in the initial direction of travel.
struct PageDrag {
  let width: CGFloat
  let left: Bool

  func progress(_ translation: CGFloat) -> CGFloat {
    min(1, max(0, (left ? -translation : translation) / width))
  }

  func commits(translation: CGFloat, velocity: CGFloat) -> Bool {
    let speed = left ? -velocity : velocity
    let distance = left ? -translation : translation
    return distance >= 24 && (speed > 500 || (distance >= width / 3 && speed > -500))
  }

  static let duration: TimeInterval = 0.32

  /// A cubic with evenly spaced x coordinates starts at 3 * y1 and
  /// ends at rest. Match the pan's speed toward the chosen edge. For
  /// fast flicks, use constant deceleration over the remaining distance.
  func settling(progress: CGFloat, velocity: CGFloat, commit: Bool) -> (speed: CGFloat, firstPoint: CGPoint) {
    let remaining = commit ? 1 - progress : progress
    guard remaining > 0 else { return (1, .zero) }
    let distance = width * remaining
    let towardEdge = max(0, left == commit ? -velocity : velocity)
    let glide = Self.duration * sqrt(remaining)
    let duration = towardEdge > 0 ? min(glide, 2 * distance / towardEdge) : glide
    let slope = towardEdge * duration / distance
    return (remaining * Self.duration / duration, CGPoint(x: 1 / 3, y: slope / 3))
  }
}

private struct PagePan: UIGestureRecognizerRepresentable {
  let enabled: Bool
  let page: AppTab
  let router: Router
  let direction: LayoutDirection
  let reduceMotion: Bool

  func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

  func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
    let pan = UIPanGestureRecognizer()
    context.coordinator.friendsLeading = page == .friends ? (direction == .leftToRight ? 1 : -1) : nil
    pan.isEnabled = enabled
    pan.maximumNumberOfTouches = 1
    pan.delegate = context.coordinator
    return pan
  }

  func updateUIGestureRecognizer(_ pan: UIPanGestureRecognizer, context: Context) {
    context.coordinator.friendsLeading = page == .friends ? (direction == .leftToRight ? 1 : -1) : nil
    pan.isEnabled = enabled
  }

  func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
    let coordinator = context.coordinator
    let x = pan.translation(in: nil).x
    let velocity = pan.velocity(in: nil).x
    if pan.state == .began {
      let left = velocity < 0
      let forward = direction == .leftToRight ? left : !left
      guard let destination = router.swipeDestination(from: page, forward: forward),
        let view = pan.view,
        let tabs = coordinator.tabBarController(containing: view),
        tabs.transitionCoordinator == nil, tabs.view.bounds.width > 0
      else { return }
      let drag = PageDrag(width: tabs.view.bounds.width, left: left)
      let slide = TabSlide(drag: drag, destination: destination)
      coordinator.slide = slide
      if !reduceMotion {
        slide.begin(in: tabs, forward: forward, router: router, source: page)
      }
    }
    guard let slide = coordinator.slide else { return }
    switch pan.state {
    case .began, .changed:
      if slide.started { slide.track(.drag(slide.drag.progress(x))) }
    case .ended, .cancelled, .failed:
      coordinator.slide = nil
      let commit = pan.state == .ended && slide.drag.commits(translation: x, velocity: velocity)
        && router.tab == page && router.viewer == nil
      if slide.started {
        slide.track(.end(progress: slide.drag.progress(x), velocity: velocity, commit: commit))
      } else if commit {
        router.tab = slide.destination
      }
    default: break
    }
  }

  final class Coordinator: NSObject, UIGestureRecognizerDelegate {
    var friendsLeading: CGFloat?
    var slide: TabSlide?
    private weak var cachedTabs: UITabBarController?

    @MainActor
    func tabBarController(containing view: UIView) -> UITabBarController? {
      if let cachedTabs, cachedTabs.view.window === view.window, view.isDescendant(of: cachedTabs.view) {
        return cachedTabs
      }
      guard let root = view.window?.rootViewController,
        let found = UITabBarController.all(under: root).first(where: { view.isDescendant(of: $0.view) })
      else { return nil }
      cachedTabs = found
      return found
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
      guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
      let velocity = pan.velocity(in: nil)
      if let friendsLeading, velocity.x * friendsLeading > 0 { return false }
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

/// Let UIKit move the actual tab controllers under the system glass bar.
/// SwiftUI owns the delegate again as soon as UIKit has requested the transition.
@MainActor
final class TabSlide: UIPercentDrivenInteractiveTransition, UITabBarControllerDelegate, UIViewControllerAnimatedTransitioning {
  enum Input { case drag(CGFloat), end(progress: CGFloat, velocity: CGFloat, commit: Bool) }

  let drag: PageDrag
  let destination: AppTab
  private(set) var started = false
  private var animator: UIViewPropertyAnimator?
  private var completed: ((Bool) -> Void)?
  // UIKit may ask for the interaction controller a frame before it starts
  // the animation. Keep the latest input, even if the finger already lifted.
  private var pending: Input? = .drag(0)

  func track(_ input: Input) {
    guard pending == nil else {
      pending = input
      return
    }
    switch input {
    case .drag(let progress): update(progress)
    case .end(let progress, let velocity, let commit):
      // A quick flick can end before UIKit starts the transition.
      update(progress)
      let settling = drag.settling(progress: progress, velocity: velocity, commit: commit)
      completionSpeed = settling.speed
      timingCurve = UICubicTimingParameters(controlPoint1: settling.firstPoint, controlPoint2: CGPoint(x: 2 / 3, y: 1))
      if commit { finish() } else { cancel() }
    }
  }

  init(drag: PageDrag, destination: AppTab) {
    self.drag = drag
    self.destination = destination
    super.init()
  }

  func begin(in controller: UITabBarController, forward: Bool, router: Router, source: AppTab) {
    let index = controller.selectedIndex
    // SwiftUI can populate only viewControllers on iOS 26 and only tabs on iOS 27.
    let indices = controller.viewControllers?.indices ?? controller.tabs.indices
    guard indices.contains(index) else { return }
    let next = index + (forward ? 1 : -1)
    guard indices.contains(next) else { return }
    let original = controller.delegate
    controller.delegate = self
    defer { controller.delegate = original }
    completed = { [destination] finished in
      if finished && router.tab == source && router.swipeTarget == destination { router.tab = destination }
      router.swipeTarget = nil
    }
    controller.selectedIndex = next
    // UIKit requests its animator on layout. Resolve it before restoring the delegate.
    controller.view.layoutIfNeeded()
    if started {
      router.swipeTarget = destination
    } else {
      controller.selectedIndex = index
    }
  }

  func tabBarController(
    _ tabBarController: UITabBarController, animationControllerForTransitionFrom fromVC: UIViewController,
    to toVC: UIViewController
  ) -> (any UIViewControllerAnimatedTransitioning)? { self }

  func tabBarController(
    _ tabBarController: UITabBarController,
    interactionControllerFor animationController: any UIViewControllerAnimatedTransitioning
  ) -> (any UIViewControllerInteractiveTransitioning)? {
    started = true
    return self
  }

  func transitionDuration(using transitionContext: (any UIViewControllerContextTransitioning)?) -> TimeInterval {
    PageDrag.duration
  }

  func animateTransition(using context: any UIViewControllerContextTransitioning) {
    interruptibleAnimator(using: context).startAnimation()
  }

  // UIKit honors a custom completion timing curve only for an interruptible animator.
  func interruptibleAnimator(using context: any UIViewControllerContextTransitioning) -> any UIViewImplicitlyAnimating {
    if let animator { return animator }
    let animator = UIViewPropertyAnimator(duration: PageDrag.duration, curve: .linear)
    self.animator = animator
    Task { @MainActor in
      guard let input = pending else { return }
      pending = nil
      track(input)
    }
    guard let from = context.view(forKey: .from), let to = context.view(forKey: .to) else {
      animator.addCompletion { _ in
        context.completeTransition(false)
        self.completed?(false)
        self.animator = nil
      }
      return animator
    }
    let shift = CGAffineTransform(translationX: drag.left ? drag.width : -drag.width, y: 0)
    to.frame = from.frame
    to.transform = shift
    context.containerView.addSubview(to)
    animator.addAnimations {
      from.transform = shift.inverted()
      to.transform = .identity
    }
    animator.addCompletion { _ in
      let finished = !context.transitionWasCancelled
      context.completeTransition(finished)
      from.transform = .identity
      to.transform = .identity
      self.completed?(finished)
      self.animator = nil
    }
    return animator
  }
}

/// History is adjacent to Friends only for the person the swipe started on.
/// Keep the page alive until the return animation finishes, including a cancelled peek.
@MainActor @Observable
final class HistoryNavigation {
  private(set) var initialFilter: HistoryFilter = .all
  private(set) var friend: Friend?
  private(set) var isOpen = false
  private(set) var progress: CGFloat = 0
  private var settling = false

  func reset() {
    friend = nil
    initialFilter = .all
    progress = 0
    isOpen = false
    settling = false
  }

  func open(_ person: Friend, filter: HistoryFilter = .all, animated: Bool) {
    guard friend == nil else { return }
    withAnimation(animated ? .snappy(duration: PageDrag.duration) : nil) {
      initialFilter = filter
      friend = person
      progress = 1
      isOpen = true
    }
  }

  func begin(_ person: Friend?) -> Bool {
    guard !settling else { return false }
    if let person {
      guard friend == nil else { return false }
      friend = person
    } else if !isOpen { return false }
    return true
  }

  func track(_ fraction: CGFloat) {
    progress = isOpen ? 1 - fraction : fraction
  }

  func settle(open: Bool, animated: Bool) {
    guard let person = friend else { return }
    settling = true
    isOpen = open
    withAnimation(animated ? .smooth(duration: 0.26) : nil, completionCriteria: .removed) {
      progress = open ? 1 : 0
    } completion: {
      guard self.friend?.id == person.id, self.isOpen == open else { return }
      self.settling = false
      if !open { self.reset() }
    }
  }
}

struct HistoryPages: ViewModifier {
  let navigation: HistoryNavigation
  var composing = false
  @Environment(\.layoutDirection) private var direction
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  func body(content: Content) -> some View {
    GeometryReader { geometry in
      let width = geometry.size.width * (direction == .leftToRight ? 1 : -1)
      let progress = composing ? 0 : navigation.progress
      content
        .accessibilityHidden(navigation.isOpen && !composing)
        .offset(x: progress * width)
      if let friend = navigation.friend {
        FriendHistory(friend: friend, filter: navigation.initialFilter)
          .id(friend.id)
          .modifier(HistorySwipe(friend: nil, returning: true))
          .accessibilityAction(.escape) { navigation.settle(open: false, animated: !reduceMotion) }
          .allowsHitTesting(!composing)
          .accessibilityHidden(composing)
          .offset(x: (progress - 1) * width)
          .transition(.move(edge: .leading))
      }
    }
  }
}

struct HistorySwipe: ViewModifier {
  let friend: Friend?
  var returning = false
  @Environment(Router.self) private var router
  @Environment(\.layoutDirection) private var direction
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  func body(content: Content) -> some View {
    if friend != nil || returning {
      content.gesture(HistoryPan(
        friend: friend, router: router, left: returning == (direction == .leftToRight), reduceMotion: reduceMotion))
    } else {
      content
    }
  }
}

private struct HistoryPan: UIGestureRecognizerRepresentable {
  let friend: Friend?
  let router: Router
  let left: Bool
  let reduceMotion: Bool

  final class Coordinator: NSObject, UIGestureRecognizerDelegate {
    var left = false
    var drag: PageDrag?

    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
      guard let pan = recognizer as? UIPanGestureRecognizer else { return false }
      let velocity = pan.velocity(in: nil)
      return (left ? -velocity.x : velocity.x) > abs(velocity.y) * 1.5
    }
  }

  func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

  func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
    let pan = UIPanGestureRecognizer()
    pan.maximumNumberOfTouches = 1
    pan.delegate = context.coordinator
    context.coordinator.left = left
    return pan
  }

  func updateUIGestureRecognizer(_ pan: UIPanGestureRecognizer, context: Context) {
    context.coordinator.left = left
  }

  func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
    let history = router.history
    if pan.state == .began {
      guard let width = pan.view?.window?.bounds.width, width > 0,
        router.tab == .friends, router.viewer == nil, router.friendsSheet == nil,
        history.begin(friend) else { return }
      context.coordinator.drag = PageDrag(width: width, left: left)
    }
    guard let drag = context.coordinator.drag, history.friend != nil else { return }
    let x = pan.translation(in: nil).x
    switch pan.state {
    case .began, .changed:
      if !reduceMotion { history.track(drag.progress(x)) }
    case .ended, .failed, .cancelled:
      context.coordinator.drag = nil
      let commit = pan.state == .ended && drag.commits(translation: x, velocity: pan.velocity(in: nil).x)
      history.settle(open: commit != (friend == nil), animated: !reduceMotion)
    default: break
    }
  }
}
