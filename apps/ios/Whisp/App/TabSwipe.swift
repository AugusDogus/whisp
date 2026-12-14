import SwiftUI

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
    pan.isEnabled = enabled
    pan.maximumNumberOfTouches = 1
    pan.delegate = context.coordinator
    return pan
  }

  func updateUIGestureRecognizer(_ pan: UIPanGestureRecognizer, context: Context) {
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
        let view = pan.view, let root = view.window?.rootViewController,
        let tabs = UITabBarController.all(under: root).first(where: { view.isDescendant(of: $0.view) }),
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
        slide.track(commit ? .finish : .cancel)
      } else if commit {
        router.tab = slide.destination
      }
    default: break
    }
  }

  final class Coordinator: NSObject, UIGestureRecognizerDelegate {
    var slide: TabSlide?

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

/// Let UIKit move the actual tab controllers under the system glass bar.
/// SwiftUI owns the delegate again as soon as UIKit has requested the transition.
@MainActor
final class TabSlide: UIPercentDrivenInteractiveTransition, UITabBarControllerDelegate, UIViewControllerAnimatedTransitioning {
  enum Input { case drag(CGFloat), finish, cancel }

  let drag: PageDrag
  let destination: AppTab
  private(set) var started = false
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
    case .finish: finish()
    case .cancel: cancel()
    }
  }

  init(drag: PageDrag, destination: AppTab) {
    self.drag = drag
    self.destination = destination
    super.init()
    completionCurve = .easeOut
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

  func transitionDuration(using transitionContext: (any UIViewControllerContextTransitioning)?) -> TimeInterval { 0.32 }

  func animateTransition(using context: any UIViewControllerContextTransitioning) {
    guard let from = context.view(forKey: .from), let to = context.view(forKey: .to) else {
      context.completeTransition(false)
      completed?(false)
      return
    }
    let shift = CGAffineTransform(translationX: drag.left ? drag.width : -drag.width, y: 0)
    to.frame = from.frame
    to.transform = shift
    context.containerView.addSubview(to)
    UIView.animate(withDuration: transitionDuration(using: context), delay: 0, options: .curveLinear) {
      from.transform = shift.inverted()
      to.transform = .identity
    } completion: { _ in
      let finished = !context.transitionWasCancelled
      context.completeTransition(finished)
      from.transform = .identity
      to.transform = .identity
      self.completed?(finished)
    }
    Task { @MainActor in
      guard let input = pending else { return }
      pending = nil
      track(input)
    }
  }
}
