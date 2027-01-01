import AVFoundation
import Foundation
import ImageIO
import SwiftUI
import Synchronization
import Testing
import UIKit
import WhispCore

@testable import Whisp

@Suite @MainActor struct SendGateTests {
  @Test func allowedResolvesWithoutPrompting() async {
    let gate = SendGate(core: SafetyCore([.success(.allowed)]))
    #expect(await gate.confirm())
    #expect(gate.prompt == nil)
  }

  @Test func acceptanceRequiredPromptsThenAcceptsAndRechecks() async throws {
    let core = SafetyCore([.success(.acceptanceRequired(policyVersion: contentPolicyVersion())), .success(.allowed)])
    let gate = SendGate(core: core)
    let result = Task { await gate.confirm() }
    try await waitUntil { gate.prompt == .terms(saving: false, error: nil) }

    await gate.accept()

    #expect(await result.value)
    #expect(core.acceptCount == 1)
    #expect(gate.prompt == nil)
  }

  @Test func suspensionDuringAcceptanceStillBlocks() async throws {
    let core = SafetyCore([.success(.acceptanceRequired(policyVersion: "v")), .success(.suspended)])
    let gate = SendGate(core: core)
    let result = Task { await gate.confirm() }
    try await waitUntil { gate.prompt != nil }

    await gate.accept()

    guard case .unavailable(_, _, let recovery)? = gate.prompt else {
      Issue.record("expected the suspension prompt")
      return
    }
    #expect(recovery == .learnMore)
    gate.cancel()
    #expect(await result.value == false)
  }

  @Test func failedCheckOffersRetry() async throws {
    let gate = SendGate(core: SafetyCore([.failure(.Network(reason: "offline")), .success(.allowed)]))
    let result = Task { await gate.confirm() }
    try await waitUntil { gate.prompt != nil }
    guard case .unavailable(_, _, .retry)? = gate.prompt else {
      Issue.record("expected a retryable prompt")
      return
    }
    await gate.retry()
    #expect(await result.value)
  }

  @Test func failedAcceptanceKeepsTheTermsPromptWithAnError() async throws {
    let core = SafetyCore(
      [.success(.acceptanceRequired(policyVersion: "v"))], accept: .failure(.Network(reason: "offline")))
    let gate = SendGate(core: core)
    let result = Task { await gate.confirm() }
    try await waitUntil { gate.prompt != nil }
    await gate.accept()
    guard case .terms(saving: false, let error?)? = gate.prompt else {
      Issue.record("expected the terms prompt with an error")
      return
    }
    #expect(error.contains("Nothing was sent"))
    gate.cancel()
    _ = await result.value
  }

  @Test func sendStopsWhenTermsAreDeclined() async throws {
    let core = PreviewCore(safety: .acceptanceRequired(policyVersion: "v"), latency: .zero)
    let model = makeModel(core)
    await model.start()
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)

    model.autoSaveSent = true
    let sending = Task {
      try await model.send(capture, to: .friends(["u-maya"])) { _ in
        Issue.record("Cancelled sends must not save to Photos")
      }
    }
    try await waitUntil { model.sendGate.prompt != nil }
    model.sendGate.cancel()

    #expect(try await sending.value == false)
    #expect(model.camera.capture == capture, "the capture stays for another try")
    #expect(try await core.outbox().isEmpty)
  }
}

@Suite @MainActor struct GroupAndRoutingTests {
  /// Dragging a friend's row mounts their history beside Friends before the swipe settles.
  @Test func historyMountsOnceADragBegins() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    let navigation = model.router.history
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    let host = UIHostingController(
      rootView: Color.clear.modifier(HistoryPages(navigation: navigation)).environment(model).environment(model.router))
    window.rootViewController = host
    window.isHidden = false
    defer { window.isHidden = true }
    host.view.layoutIfNeeded()
    func scrolls(_ view: UIView) -> Bool { view is UIScrollView || view.subviews.contains(where: scrolls) }
    #expect(!scrolls(host.view))

    let friend = try #require(PreviewData.friends().first)
    try #require(navigation.begin(friend))
    navigation.track(0.4)
    try await waitUntil { scrolls(host.view) }
  }

  @Test func groupAvatarKeepsTwoKnownFacesInTheSameOrderAfterRefresh() {
    let people = [
      Person(id: "0", name: "Someone", imageURL: nil, isUnknown: true),
      Person(id: "3", name: "Chris", imageURL: nil),
      Person(id: "1", name: "Alice", imageURL: nil),
      Person(id: "2", name: "Bob", imageURL: nil),
    ]
    for members in [people, Array(people.reversed())] {
      #expect(GroupAvatar(members: members).shown.map(\.id) == ["1", "2"])
    }
  }

  @Test func historyCanPeekCancelOpenAndReturnWithoutAdvancingToCamera() async throws {
    let router = Router()
    router.tab = .friends
    let person = try #require(PreviewData.friends().first)
    let history = router.history
    try #require(history.begin(person))
    history.track(0.4)
    #expect(history.progress == 0.4)
    #expect(!history.isOpen)
    #expect(router.swipeDestination(from: .friends, forward: true) == nil)
    history.settle(open: false, animated: false)
    try await waitUntil { history.friend == nil }
    #expect(router.swipeDestination(from: .friends, forward: true) == .camera)

    history.open(person, animated: false)
    #expect(history.friend == person)
    try #require(history.begin(nil))
    history.track(0.25)
    #expect(history.progress == 0.75)
    history.settle(open: false, animated: false)
    try await waitUntil { history.friend == nil }
    #expect(router.tab == .friends)
    #expect(router.viewer == nil)
    #expect(router.target == nil)
  }

  @Test func profileFilterDoesNotCarryOverToTheNextSwipe() throws {
    let history = HistoryNavigation()
    let friend = try #require(PreviewData.friends().first)
    for filter in [HistoryFilter.sent, .received] {
      history.open(friend, filter: filter, animated: false)
      #expect(history.initialFilter == filter)
      history.reset()
      #expect(history.begin(friend))
      #expect(history.initialFilter == .all)
      history.reset()
    }
  }

  @Test func historyCameraAddressesOnlyThatFriendAndCancelRestoresHistory() throws {
    let router = Router()
    router.tab = .friends
    let friend = try #require(PreviewData.friends().first)
    router.history.open(friend, animated: false)
    router.composeFromHistory()
    #expect(router.tab == .camera)
    #expect(router.target == .friends([friend.id]))
    #expect(router.viewer == nil)
    #expect(router.isComposingFromHistory)
    #expect(router.swipeDestination(from: .camera, forward: true) == nil)

    router.cancelHistoryCamera()
    #expect(router.tab == .friends)
    #expect(router.target == nil)
    #expect(router.history.friend == friend)
    #expect(router.history.isOpen)
    #expect(router.history.progress == 1)

    router.composeFromHistory()
    router.clearTarget()
    #expect(router.tab == .camera)
    #expect(router.history.friend == nil)
    #expect(router.target == nil)
    #expect(router.swipeDestination(from: .camera, forward: true) == .profile)
  }

  @Test func interactiveTabSwipeCanCancelThenFinishOnTheSameScreen() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    let router = model.router
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    let host = UIHostingController(rootView: MainTabView().environment(model).environment(router))
    window.rootViewController = host
    window.isHidden = false
    defer { window.isHidden = true }
    try await waitUntil { UITabBarController.all(under: host).first?.selectedIndex == 1 }
    let tabs = try #require(UITabBarController.all(under: host).first)
    // SwiftUI uses viewControllers on iOS 26 and tabs on iOS 27.
    #expect((tabs.viewControllers?.count ?? tabs.tabs.count) == 3)
    let camera = try #require(tabs.selectedViewController?.view)
    let delegate = tabs.delegate
    let drag = PageDrag(width: tabs.view.bounds.width, left: false)
    func swipe(hold: Bool, finish: Bool) async throws {
      let slide = TabSlide(drag: drag, destination: .friends)
      slide.begin(in: tabs, forward: false, router: router, source: .camera)
      try #require(slide.started)
      slide.track(.drag(0.5))
      #expect(tabs.delegate === delegate)
      #expect(router.tab == .camera)
      #expect(router.selectedTab == .friends)
      if hold {
        // While the touch is still down the camera should be half a screen to the right.
        try await waitUntil {
          guard let frame = camera.layer.presentation()?.frame else { return false }
          return abs(frame.minX - drag.width / 2) < 2
        }
      }
      slide.track(.end(progress: 0.5, velocity: finish ? 2400 : -1200, commit: finish))
      try await waitUntil { router.swipeTarget == nil && tabs.transitionCoordinator == nil }
      #expect(tabs.selectedIndex == (finish ? 0 : 1))
      #expect(router.tab == (finish ? .friends : .camera))
    }
    try await swipe(hold: false, finish: false)
    try await swipe(hold: true, finish: false)
    try await swipe(hold: true, finish: true)
  }

  @Test func tabDragFollowsTheFingerAndClampsAtThePageEdges() {
    let left = PageDrag(width: 400, left: true)
    #expect(left.progress(-100) == 0.25)
    #expect(left.progress(-300) == 0.75)
    #expect(left.progress(-40) == 0.1)
    #expect(left.progress(40) == 0)
    #expect(left.progress(-420) == 1)
    #expect(PageDrag(width: 400, left: false).progress(200) == 0.5)
  }

  @Test func tabDragSettlesWithDistanceOrAFlickAndCancelsWhenReversed() {
    let right = PageDrag(width: 400, left: false)
    #expect(!right.commits(translation: 80, velocity: 0))
    #expect(right.commits(translation: 180, velocity: 0))
    #expect(right.commits(translation: 40, velocity: 600))
    #expect(!right.commits(translation: 180, velocity: -600))
    #expect(!right.commits(translation: -100, velocity: -800))
    #expect(PageDrag(width: 400, left: true).commits(translation: -40, velocity: -600))
  }

  @Test func tabGlideCarriesReleaseVelocityInBothDirections() {
    for left in [false, true] {
      let drag = PageDrag(width: 400, left: left)
      for commit in [false, true] {
        let distance = commit ? 300.0 : 100.0
        let sign: CGFloat = left == commit ? -1 : 1
        var previousDuration = TimeInterval.infinity
        for speed: CGFloat in [0, 900, 3600, 5400] {
          let glide = drag.settling(progress: 0.25, velocity: sign * speed, commit: commit)
          let duration = PageDrag.duration * distance / drag.width / glide.speed
          let initialSpeed = distance / duration * glide.firstPoint.y / glide.firstPoint.x
          #expect(abs(initialSpeed - speed) < 0.01)
          #expect(duration <= previousDuration)
          #expect(glide.firstPoint.y <= 1)
          previousDuration = duration
        }
        let edge = drag.settling(progress: commit ? 1 : 0, velocity: sign * 3000, commit: commit)
        #expect(edge.speed.isFinite && edge.speed > 0)
      }
    }
  }

  @Test func swipingMovesOneTabWithoutWrapping() {
    let router = Router()
    #expect(router.swipeDestination(from: .camera, forward: false) == .friends)
    #expect(router.swipeDestination(from: .camera, forward: true) == .profile)
    router.tab = .profile
    #expect(router.swipeDestination(from: .profile, forward: true) == nil)
    #expect(router.swipeDestination(from: .profile, forward: false) == .camera)
    router.tab = .friends
    #expect(router.swipeDestination(from: .friends, forward: false) == nil)
    #expect(router.swipeDestination(from: .friends, forward: true) == .camera)
  }

  @Test func swipingLeavesDetailsSheetsAndTheViewerAlone() {
    let router = Router()
    router.tab = .profile
    router.profilePath = [.devices]
    #expect(router.swipeDestination(from: .profile, forward: false) == nil)
    router.tab = .friends
    router.friendsPath = [.group("friends")]
    #expect(router.swipeDestination(from: .friends, forward: true) == nil)
    router.friendsPath = []
    router.friendsSheet = .addFriends
    #expect(router.swipeDestination(from: .friends, forward: true) == nil)
    router.friendsSheet = nil
    router.isViewerUp = true
    #expect(router.swipeDestination(from: .friends, forward: true) == nil)
    router.isViewerUp = false
    #expect(router.swipeDestination(from: .friends, forward: true) == .camera)
    #expect(router.swipeDestination(from: .camera, forward: true) == nil)
  }

  @Test func groupSendsUseTheGroupJournal() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)
    model.router.target = .group("g-climb")

    #expect(try await model.send(capture, to: .group("g-climb")))

    let queued = try #require(try await core.outbox().first)
    #expect(queued.groupId == "g-climb")
    #expect(queued.recipientIds.isEmpty)
    #expect(model.router.target == nil)
  }

  @Test func whispNotificationOpensThatSendersUnreadWhisps() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { !model.inbox.isEmpty && model.friends.value != nil }
    model.router.friendsPath = [.group("g-fam")]

    await model.open(.whisp(senderId: "u-maya", deliveryId: "d-2"))?.value

    #expect(model.router.tab == .friends)
    #expect(model.router.friendsPath.isEmpty)
    #expect(model.router.viewer?.entries.map(\.item.deliveryId) == ["d-1", "d-2"])
    #expect(model.router.viewer?.entries.first?.sender.name == "Maya Chen")
  }

  /// The camera's hearth pill counts what the Friends badge counts, so a tap
  /// opens group whisps too, everything oldest first.
  @Test func hearthPillOpensDirectAndGroupWhispsOldestFirst() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { !model.inbox.isEmpty && model.groups.contains { $0.unreadCount > 0 } }

    await model.openAllWhisps(source: "camera-hearth")

    #expect(model.router.viewer?.entries.map(\.item.deliveryId) == ["d-3", "gd-2", "d-1", "gd-1", "d-2"])
    #expect(model.router.viewerSource == "camera-hearth")
  }

  /// Who's waiting names people by first name and groups whole, newest
  /// person first (the hearth pill's label, iPad's empty detail).
  @Test func waitingNamesKeepGroupNamesWhole() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { !model.inbox.isEmpty && model.groups.contains { $0.unreadCount > 0 } }

    #expect(model.waitingNames == "Maya, Priya and Climbing crew")
    #expect(model.waitingFaces.map(\.id) == ["u-maya", "u-priya", "g-climb"])
  }

  /// A tap that cold-launches the app arrives before the session is restored.
  @Test func notificationTappedBeforeRestoreOpensOnceSignedIn() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    #expect(model.session == .unknown)

    await model.open(.whisp(senderId: "u-maya", deliveryId: "d-2"))?.value
    #expect(model.router.viewer == nil)
    await model.start()

    try await waitUntil { model.router.viewer != nil }
    #expect(model.router.tab == .friends)
    #expect(model.router.viewer?.entries.map(\.item.deliveryId) == ["d-1", "d-2"])
  }

  @Test func notificationTappedWhileSignedOutIsDropped() async throws {
    let core = PreviewCore(storedSession: .signedOut, latency: .zero)
    let model = makeModel(core)
    await model.open(.groupWhisp(groupId: "g-climb"))?.value
    await model.start()
    try await waitUntil { model.session == .signedOut }

    #expect(model.router.friendsPath.isEmpty)
  }

  @Test func groupAndRequestNotificationsNavigate() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.account != nil }

    await model.open(.groupWhisp(groupId: "g-climb"))?.value
    #expect(model.router.friendsPath == [.group("g-climb")])

    await model.open(.friendRequest(requestId: nil))?.value
    #expect(model.router.friendsSheet == .addFriends)
    #expect(model.router.friendsPath.isEmpty)
  }

  @Test func friendLinksOpenAddFriendsSearchingForThatUsername() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.account != nil }

    model.open(friendLink: try #require(URL(string: "whisp://add/bea")))
    #expect(model.router.tab == .friends)
    #expect(model.router.friendsSheet == .addFriend(username: "bea"))

    model.router.friendsSheet = nil
    model.open(friendLink: try #require(URL(string: "whisp://auth/callback?cookie=x")))
    #expect(model.router.friendsSheet == nil)
  }

  @Test func friendLinkOpenedWhileLaunchingOpensOnceSignedIn() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    model.open(friendLink: try #require(URL(string: "whisp://add/%40bea")))
    #expect(model.router.friendsSheet == nil)

    await model.start()
    try await waitUntil { model.router.friendsSheet != nil }
    #expect(model.router.friendsSheet == .addFriend(username: "bea"))
  }

  @Test func whispNotificationForABlockedSenderOpensNothing() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { !model.inbox.isEmpty }

    try await model.block("u-maya")
    try await waitUntil { !model.inbox.contains { $0.senderId == "u-maya" } }
    await model.open(.whisp(senderId: "u-maya", deliveryId: "d-1"))?.value

    #expect(model.router.viewer == nil)
  }

  @Test func blockingTheSenderClosesTheirViewer() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { !model.inbox.isEmpty && model.friends.value != nil }
    model.openWhisps(from: "u-priya")
    #expect(model.router.viewer != nil)

    try await model.block("u-priya")

    #expect(model.router.viewer == nil)
    try await waitUntil { model.friends.value?.contains { $0.id == "u-priya" } == false }
  }

  @Test func tappingAnUnreadFriendOpensOnlyTheirDirectWhisps() throws {
    let maya = try #require(PreviewData.friends().first { $0.id == "u-maya" })
    let model = PreviewEnvironment.signedIn.makeModel()
    var group = try #require(PreviewData.inbox().first)
    group.groupId = "group"
    group.deliveryId = "group-delivery"
    model.seedForPreview(session: .signedIn(account: PreviewData.account), friends: .loaded([maya]), inbox: [group] + PreviewData.inbox())
    model.select(maya)
    let viewer = try #require(model.router.viewer)
    #expect(viewer.entries.map(\.item.deliveryId) == ["d-1", "d-2"])
    #expect(!model.router.history.isOpen)
  }

  @Test func tappingAFriendWithoutWhispsStartsAReply() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.friends.value != nil && !model.inbox.isEmpty }
    let lena = try #require(model.friends.value?.first { $0.id == "u-lena" })

    model.select(lena)

    #expect(model.router.tab == .camera)
    #expect(model.router.target == .friends(["u-lena"]))
  }
}

@Suite @MainActor struct ViewerQueueTests {
  @Test func advancingReleasesThePreviousWhispAndOpensTheNext() async throws {
    let core = PreviewCore(latency: .zero)
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)

    await viewer.open()
    let first = try await core.openWhisp(deliveryId: "d-1")
    await viewer.didDisplay("d-1")
    #expect(await viewer.advance())

    #expect(viewer.index == 1)
    #expect(!FileManager.default.fileExists(atPath: first.plaintextPath), "moving on deletes the previous plaintext")
    #expect(try await core.refreshInbox().map(\.deliveryId) == ["d-2", "d-3"], "the second is unread until displayed")
    #expect(await viewer.advance() == false, "no more whisps")
  }

  @Test func aVideoThatIsFadingOutLeavesTheNextPhotosProgressAlone() async throws {
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[2], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: PreviewCore(latency: .zero))

    await viewer.open()
    await viewer.didDisplay("d-3")
    viewer.updateProgress(0.5, for: "d-3")
    #expect(viewer.progress == 0.5)
    #expect(await viewer.advance())
    await viewer.didDisplay("d-2")
    viewer.updateProgress(0.7, for: "d-3")

    #expect(viewer.progress == 1)
    await viewer.close()
  }

  @Test func tapsWaitForTheFirstFrameAndNeverQueueAnAdvance() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    var claimed: [String] = []
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core, onClaimed: { claimed.append($0) })

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    #expect(await viewer.advance() == false)
    core.resolve("d-1")
    await first.value
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    #expect(await viewer.advance() == false)
    #expect(claimed == ["d-1"])
    await viewer.didDisplay("d-1")
    #expect(await viewer.advance())
    #expect(claimed == ["d-1", "d-2"])
    #expect(core.acknowledged == ["d-1"])
    await viewer.close()
    #expect(Set(core.released) == ["d-1", "d-2"])
  }

  @Test func anOfflineRetryAfterALostClaimNeverPromisesAnotherView() async throws {
    let core = GatedOpenCore { throw CoreError.Network(reason: "offline") }
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya)), core: core)
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await opening.value
    #expect(!viewer.canSkipForNow)
    let retry = Task { await viewer.retry() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.fail("d-1")
    await retry.value
    #expect(!viewer.canSkipForNow)
    #expect(viewer.phase == .failed(FailureCopy.open(CoreError.Network(reason: "offline"), claiming: true)))
    await viewer.close()
  }

  @Test func failedDownloadRequiresExplicitSkipAndClaimsOnlyTheNextWhisp() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    var claimed: [String] = []
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core, onClaimed: { claimed.append($0) })
    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.fail("d-1")
    await first.value
    #expect(viewer.canSkipForNow)
    #expect(await viewer.advance() == false)
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    #expect(await viewer.skipFailed())
    #expect(claimed == ["d-2"])
    #expect(await viewer.skipFailed() == false)
    await viewer.close()
  }

  /// The next whisp decrypts while the current one shows, so a tap never
  /// waits on it; opening ahead marks nothing read.
  @Test func theNextWhispOpensAheadAndShowsAtOnce() async throws {
    let core = GatedOpenCore()
    var dismissed: [String] = []
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core, onClaimed: { dismissed.append($0) })

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    await viewer.didDisplay("d-1")
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    try await Task.sleep(for: .milliseconds(50))
    #expect(core.acknowledged == ["d-1"], "opening ahead marks nothing read")
    #expect(dismissed == ["d-1"], "the next whisp keeps its alert until claimed")

    let advancing = Task { await viewer.advance() }
    try await waitUntil { viewer.index == 1 }
    guard case .showing = viewer.phase else {
      Issue.record("expected the next whisp at once, got \(viewer.phase)")
      return
    }
    #expect(await advancing.value)
    #expect(dismissed == ["d-1", "d-2"])
    await viewer.close()
    #expect(Set(core.released) == ["d-1", "d-2"])
  }

  /// View once across the account: a whisp opened ahead that another
  /// device viewed meanwhile is never shown.
  @Test func aWhispOpenedAheadButViewedElsewhereIsNotShown() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    await viewer.didDisplay("d-1")
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    try await Task.sleep(for: .milliseconds(50))
    core.viewedElsewhere.withLock { _ = $0.insert("d-2") }

    #expect(await viewer.advance())
    #expect(viewer.phase == .failed(FailureCopy.alreadyOpened))
    await viewer.didDisplay("d-2")
    #expect(core.acknowledged == ["d-1"], "the second whisp was never shown here")
    #expect(core.released.contains("d-2"), "its plaintext is deleted")
  }

  @Test func firstWhispLostToAnotherDeviceNeverAppears() async throws {
    let core = GatedOpenCore()
    var dismissed: [String] = []
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya), []), core: core,
      onClaimed: { dismissed.append($0) })
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.viewedElsewhere.withLock { _ = $0.insert("d-1") }
    core.resolve("d-1")
    await opening.value
    #expect(viewer.phase == .failed(FailureCopy.alreadyOpened))
    #expect(core.released == ["d-1"])
    #expect(core.acknowledged.isEmpty)
    #expect(dismissed.isEmpty)
  }

  @Test func closingDuringASuccessfulClaimStillDismissesTheAlert() async throws {
    let (gate, continuation) = AsyncStream<Void>.makeStream()
    let core = GatedOpenCore { for await _ in gate {} }
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    var dismissed: [String] = []
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya)), core: core,
      onClaimed: { dismissed.append($0) })
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    try await waitUntil { viewer.isClaiming }
    await viewer.close()
    #expect(dismissed.isEmpty)
    continuation.finish()
    await opening.value
    #expect(dismissed == ["d-1"])
    #expect(core.released == ["d-1"])
  }

  @Test func aSecondTapWhileClaimingCannotSkipTheWhisp() async throws {
    let (gate, continuation) = AsyncStream<Void>.makeStream()
    let core = GatedOpenCore { for await _ in gate {} }
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    try await waitUntil { viewer.isClaiming }
    #expect(await viewer.advance() == false)
    continuation.finish()
    await opening.value
    #expect(viewer.index == 0)
    #expect(!viewer.isClaiming)
    try await waitUntil { core.pendingOpens == ["d-2"] }
    await viewer.close()
    core.resolve("d-2")
    try await waitUntil { Set(core.released) == ["d-1", "d-2"] }
  }

  @Test func aVideoThatWontPlayRetriesOnlyWithinTheSameClaim() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), []), core: core)
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await opening.value

    viewer.videoFailed("d-1")
    #expect(viewer.phase == .failed(FailureCopy.unplayable))
    #expect(!viewer.canSkipForNow)
    #expect(viewer.canRetry)
    await viewer.didDisplay("d-1")
    #expect(core.acknowledged.isEmpty, "never seen, so never marked read")

    await viewer.retry()
    #expect(core.pendingOpens.isEmpty)
    #expect(core.released.isEmpty, "keep the claimed copy until the viewer closes")
    guard case .showing(.video) = viewer.phase else {
      Issue.record("expected the video again, got \(viewer.phase)")
      return
    }
    await viewer.close()
    #expect(core.released == ["d-1"])
  }

  /// A blip while the next whisp opens ahead is not final: the tap opens it
  /// again instead of showing the stale failure.
  @Test func aFailedOpenAheadIsRetriedByTheTap() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    await viewer.didDisplay("d-1")
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.fail("d-2")
    try await Task.sleep(for: .milliseconds(50))

    let advancing = Task { await viewer.advance() }
    try await waitUntil { core.pendingOpens == ["d-2"] }
    #expect(viewer.phase == .opening)
    core.resolve("d-2")
    #expect(await advancing.value)
    guard case .showing = viewer.phase else {
      Issue.record("expected the retried whisp, got \(viewer.phase)")
      return
    }
    await viewer.close()
  }

  /// Closing while the next whisp waits ahead deletes its plaintext too.
  @Test func closingReleasesTheWhispOpenedAhead() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    try await waitUntil { core.pendingOpens == ["d-2"] }
    await viewer.close()
    core.resolve("d-2")
    try await waitUntil { Set(core.released) == ["d-1", "d-2"] }
    #expect(core.acknowledged.isEmpty)
  }

  /// A repeated display callback never acknowledges the replacement.
  @Test func aLateDisplayCallbackAcknowledgesTheWhispItCameFrom() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)

    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    await viewer.didDisplay("d-1")
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    try await Task.sleep(for: .milliseconds(50))
    #expect(await viewer.advance())

    await viewer.didDisplay("d-1")

    #expect(core.acknowledged == ["d-1"])
    await viewer.close()
  }

  /// Leaving the app right as a photo appears closes the viewer before its
  /// display callback runs. It was on screen, so it is still marked read.
  @Test func closingBeforeTheDisplayCallbackRunsStillAcknowledgesTheShownWhisp() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya)), core: core)
    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value

    await viewer.close()
    await viewer.didDisplay("d-1")

    #expect(core.acknowledged == ["d-1"])
    #expect(core.released == ["d-1"])
  }

  /// Only what this viewer put on screen counts: a whisp opened ahead, or
  /// an unknown ID, is never marked read.
  @Test func aWhispOpenedAheadIsNeverAcknowledgedByADisplayCallback() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)
    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    try await Task.sleep(for: .milliseconds(50))

    await viewer.didDisplay("d-2")
    await viewer.didDisplay("d-9")

    #expect(core.acknowledged.isEmpty)
    await viewer.close()
  }

  /// Tapping and closing at once while the acknowledgment is in flight: the
  /// shown whisp is marked read once and every plaintext is released.
  @Test func advancingAndClosingAtOnceAcknowledgeOnceAndReleaseEverything() async throws {
    let core = GatedOpenCore()
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let inbox = PreviewData.inbox()
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)]),
      core: core)
    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await first.value
    try await waitUntil { core.pendingOpens == ["d-2"] }
    core.resolve("d-2")
    try await Task.sleep(for: .milliseconds(50))

    async let displayed: Void = viewer.didDisplay("d-1")
    async let advanced = viewer.advance()
    async let closed: Void = viewer.close()
    _ = await (displayed, advanced, closed)
    await viewer.didDisplay("d-1")

    #expect(core.acknowledged == ["d-1"])
    #expect(Set(core.released) == ["d-1", "d-2"])
  }

  @Test func videosOpenAsVideo() async throws {
    let core = PreviewCore(latency: .zero)
    let item = PreviewData.inbox()[2]
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-priya", name: "Priya", imageURL: nil))),
      core: core)

    await viewer.open()

    guard case .showing(.video(let url)) = viewer.phase else {
      Issue.record("expected a video, got \(viewer.phase)")
      return
    }
    #expect(FileManager.default.fileExists(atPath: url.path(percentEncoded: false)))
    #expect(AVAudioSession.sharedInstance().category == .playback, "sound plays with the silent switch on")
    await viewer.close()
    #expect(!FileManager.default.fileExists(atPath: url.path(percentEncoded: false)))
    #expect(AVAudioSession.sharedInstance().category == .ambient, "other apps' audio can mix again")
  }
}

@Suite @MainActor struct CameraPreferenceTests {
  /// Exercise the first render of the review controls on the device's main stack.
  /// Model-only tests don't build the SwiftUI hierarchy that opens after capture.
  @Test func cameraReturnsFromPhotoAndVideoReview() async throws {
    let model = PreviewEnvironment.signedIn.makeModel(latency: .zero)
    let camera = model.camera
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    let tabs = MainTabView().environment(model).environment(model.router).environment(\.scenePhase, .active)
    window.rootViewController = UIHostingController(rootView: tabs)
    window.isHidden = false
    defer {
      window.isHidden = true
      camera.discard()
    }

    try await waitUntil { camera.status == .running }
    try await camera.shoot()
    try await waitUntil { camera.status == .idle }
    #expect(camera.capture?.kind == .photo)
    camera.discard()

    try await waitUntil { camera.status == .running }
    model.router.compose(to: .friends(["u-maya"]))
    try await camera.startRecording()
    await camera.stopRecording()
    try await waitUntil { camera.status == .idle }
    #expect(camera.capture?.kind == .video)
    #expect(model.router.target == .friends(["u-maya"]))
    camera.discard()
    try await waitUntil { camera.status == .running }
  }

  @Test func reviewingACaptureKeepsTheLivePreviewAttached() async throws {
    func preview(in view: UIView) -> CameraPreview.PreviewView? {
      if let preview = view as? CameraPreview.PreviewView { return preview }
      for child in view.subviews {
        if let found = preview(in: child) { return found }
      }
      return nil
    }

    let camera = CameraModel(source: .live(CaptureEngine()))
    let model = makeModel(PreviewCore(), camera: camera)
    // Exercise the real preview layer without starting the hardware or requesting permission.
    let screen = CameraScreen().environment(model).environment(model.router).environment(\.scenePhase, .background)
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    window.rootViewController = UIHostingController(rootView: screen)
    window.isHidden = false
    defer { window.isHidden = true }
    try await waitUntil { preview(in: window) != nil }
    let original = try #require(preview(in: window))

    let file = try TestImages.jpeg(width: 120, height: 160, orientation: 1)
    let photo = try #require(UIImage(contentsOfFile: file.path(percentEncoded: false)))
    camera.present(Capture(fileURL: file, media: .photo(photo)))
    try await Task.sleep(for: .milliseconds(500))
    #expect(preview(in: window) === original)
    camera.discard()
    try await Task.sleep(for: .milliseconds(500))
    #expect(preview(in: window) === original)
  }

  /// The last used camera comes back on the next launch (Expo `camera.preferredPosition`).
  @Test func theLastUsedCameraIsRemembered() async throws {
    let name = "whisp.tests.camera.\(UUID().uuidString)"
    let defaults = try #require(UserDefaults(suiteName: name))
    defer { defaults.removePersistentDomain(forName: name) }

    let first = CameraModel(source: .sample, preferences: defaults)
    #expect(first.position == .back)
    await first.flip()

    #expect(CameraModel(source: .sample, preferences: defaults).position == .front)
    #expect(CameraModel(source: .sample).position == .back, "no store, no memory")
  }

  /// The sample camera (Simulator demo) captures the frame its viewfinder
  /// shows, and shows the next one once the capture is discarded.
  @Test func aSamplePhotoIsTheFrameTheViewfinderShowed() async throws {
    let camera = CameraModel(source: .sample)
    await camera.start()

    for _ in 0..<2 {
      let shown = try #require(SampleArtwork.photo(seed: camera.sampleSeed))
      try await camera.shoot()
      let capture = try #require(camera.capture)
      #expect(try Data(contentsOf: capture.fileURL) == shown)
      camera.discard()
    }
  }

  @Test func restartingKeepsZoomAndFlippingResetsIt() async {
    let camera = CameraModel(source: .sample)
    await camera.start()
    camera.setZoom(2.5)
    await camera.stop()
    #expect(camera.status == .idle)
    await camera.start()
    #expect(camera.zoom == 2.5)
    await camera.flip()
    #expect(camera.zoom == 1)
  }

  @Test func zoomStaysWithinTheOfferedRange() {
    let camera = CameraModel(source: .sample)
    camera.setZoom(40)
    #expect(camera.zoom == CameraModel.maxZoom)
    camera.setZoom(0.2)
    #expect(camera.zoom == 1)
  }
}

@Suite @MainActor struct VideoCaptureTests {
  @Test func holdingTheShutterRecordsAVideoForReview() async throws {
    let camera = CameraModel(source: .sample)
    await camera.start()

    try await camera.startRecording()
    #expect(camera.isRecording)
    await camera.stopRecording()

    #expect(!camera.isRecording)
    let capture = try #require(camera.capture)
    #expect(capture.kind == .video)
    guard case .video(let duration, let size) = capture.media else {
      Issue.record("expected a video capture")
      return
    }
    #expect(duration > .seconds(1))
    #expect(size == SampleArtwork.videoSize)
    camera.discard()
    #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path(percentEncoded: false)))
  }

  /// Lifting the finger while the start is still in flight (microphone
  /// prompt, camera hop) must not leave a recording running.
  @Test func releasingBeforeRecordingStartsRecordsNothing() async throws {
    let camera = CameraModel(source: .sample)
    await camera.start()

    // Run up to the sample camera's first suspension, then release on the
    // same actor before the start can resume.
    let starting = Task.immediate { try await camera.startRecording() }
    try #require(camera.isCapturing && !camera.isRecording)
    await camera.stopRecording()
    try await starting.value

    #expect(!camera.isRecording)
    #expect(camera.capture == nil)
    try await camera.startRecording()
    #expect(camera.isRecording, "the next hold still records")
    await camera.stopRecording()
    camera.discard()
  }

  /// The core copies captures into its job as `source`, with no extension.
  @Test func videosWithoutAnExtensionCompress() async throws {
    let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let recorded = directory.appending(path: "capture.mov")
    try await SampleArtwork.writeVideo(to: recorded, seed: 2)
    let source = directory.appending(path: "source")
    try FileManager.default.moveItem(at: recorded, to: source)
    let output = directory.appending(path: "compressed")

    try await MediaCompressor.compress(.video, from: source.path(percentEncoded: false), to: output.path(percentEncoded: false))

    let asset = AVURLAsset(url: output, options: [AVURLAssetOverrideMIMETypeKey: "video/mp4"])
    #expect(try await asset.load(.duration).seconds > 1)
  }
}

@Suite @MainActor struct CaptionTests {
  @Test func endingEditingCannotReadOrOverwriteAnotherCaption() {
    let empty = Caption(y: 0.2)
    let next = Caption(text: "keep me", y: 0.6)
    var captions = [empty, next]
    let binding = Binding(get: { captions }, set: { captions = $0 })
    let field = binding.field(for: empty).text
    let survivingField = binding.field(for: next).text

    captions.removeAll(where: \.isEmpty)
    #expect(field.wrappedValue == "")
    field.wrappedValue = "late edit"
    #expect(captions == [next])

    survivingField.wrappedValue = "still editable"
    #expect(captions.first?.text == "still editable")
    captions.removeAll()
    #expect(survivingField.wrappedValue == next.text)
    survivingField.wrappedValue = "late edit"
    #expect(captions.isEmpty)
  }

  @Test func visibleRectIsTheAspectFillCrop() {
    // A 1000x1000 photo filling a 100x200 canvas shows its middle 500x1000.
    let rect = CaptionRenderer.visibleRect(media: CGSize(width: 1000, height: 1000), canvas: CGSize(width: 100, height: 200))
    #expect(rect == CGRect(x: 250, y: 0, width: 500, height: 1000))
  }

  @Test func captionsStayInsideTheMargins() {
    let canvas = CGSize(width: 400, height: 800)
    #expect(CaptionStyle.clampedY(-1, text: "hi", canvas: canvas) == CaptionStyle.margin / 800)
    let bottom = CaptionStyle.clampedY(2, text: "hi", canvas: canvas) * 800
    #expect(bottom + CaptionStyle.barHeight(for: "hi", width: 400) == 800 - CaptionStyle.margin)
  }

  @Test func longCaptionsWrapToTallerBars() {
    let one = CaptionStyle.barHeight(for: "short", width: 300)
    let many = CaptionStyle.barHeight(for: String(repeating: "a long caption ", count: 12), width: 300)
    #expect(one == CaptionStyle.minimumHeight)
    #expect(many > one * 2)
  }

  @Test func photoCaptionsAreDrawnWhereTheyWereShown() async throws {
    let source = try TestImages.jpeg(width: 400, height: 800, orientation: 1)
    let image = try #require(UIImage(contentsOfFile: source.path(percentEncoded: false)))
    let capture = Capture(fileURL: source, media: .photo(image))
    let canvas = CGSize(width: 200, height: 400)

    let rendered = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "hello", y: 0.1), Caption(text: "  ", y: 0.5)], canvas: canvas)

    #expect(rendered.fileURL != capture.fileURL)
    let output = try #require(UIImage(contentsOfFile: rendered.fileURL.path(percentEncoded: false))?.cgImage)
    #expect(output.width == 400 && output.height == 800)
    // Bar at 10% (pixel row 80 + a few), photo untouched at 50%.
    #expect(try brightness(output, x: 5, y: 90) < 0.6 * brightness(output, x: 5, y: 400))
  }

  @Test func nothingToDrawKeepsTheOriginal() async throws {
    let source = try TestImages.jpeg(width: 40, height: 80, orientation: 1)
    let capture = Capture(fileURL: source, media: .photo(UIImage()))
    let rendered = try await CaptionRenderer.render(capture, captions: [Caption(y: 0.3)], canvas: CGSize(width: 20, height: 40))
    #expect(rendered == capture)
  }

  @Test func hiddenPhotoEdgesAreRemovedBeforeSavingAndCompressing() async throws {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let image = UIGraphicsImageRenderer(size: CGSize(width: 400, height: 400), format: format).image { context in
      UIColor.black.setFill()
      context.fill(CGRect(x: 0, y: 0, width: 400, height: 400))
      UIColor.white.setFill()
      context.fill(CGRect(x: 100, y: 0, width: 200, height: 400))
    }
    let source = try CaptureStore.save(try #require(image.pngData()), fileExtension: "png")
    defer { CaptureStore.remove(source) }
    let capture = Capture(fileURL: source, media: .photo(image))
    for captions in [[], [Caption(text: "hello", y: 0.4)]] {
      let rendered = try await CaptionRenderer.render(capture, captions: captions, canvas: CGSize(width: 200, height: 400))
      defer { if rendered.fileURL != source { CaptureStore.remove(rendered.fileURL) } }
      let compressed = try CaptureStore.newFile(extension: "jpeg")
      defer { CaptureStore.remove(compressed) }
      try await MediaCompressor.compress(.photo, from: rendered.fileURL.path, to: compressed.path)
      for file in [rendered.fileURL, compressed] {
        let output = try #require(UIImage(contentsOfFile: file.path)?.cgImage)
        #expect(output.width == 200 && output.height == 400)
        #expect(try brightness(output, x: 0, y: 20) > 0.9)
        #expect(try brightness(output, x: output.width - 1, y: 20) > 0.9)
        #expect((try brightness(output, x: 4, y: 165) < 0.6) == !captions.isEmpty)
      }
    }
  }

  @Test func photoFramingUsesTheUprightOriginalAndRequiresLayout() async throws {
    let source = try TestImages.jpeg(width: 3200, height: 2400, orientation: 6)
    defer { CaptureStore.remove(source) }
    let review = try #require(await CaptureStore.decodeForDisplay(source))
    let capture = Capture(fileURL: source, media: .photo(review))
    await #expect(throws: CaptionRenderer.Failure.self) {
      try await CaptionRenderer.render(capture, captions: [], canvas: .zero)
    }
    let rendered = try await CaptionRenderer.render(capture, captions: [], canvas: CGSize(width: 600, height: 400))
    defer { if rendered.fileURL != source { CaptureStore.remove(rendered.fileURL) } }
    let output = try #require(UIImage(contentsOfFile: rendered.fileURL.path)?.cgImage)
    #expect(output.width == 2400 && output.height == 1600)
  }

  @Test func uncaptionedVideosKeepOnlyTheReviewedFrameThroughCompression() async throws {
    let source = try CaptureStore.newFile(extension: "mov")
    defer { CaptureStore.remove(source) }
    try await SampleArtwork.writeVideo(to: source, seed: 0, size: CGSize(width: 640, height: 360))
    let capture = Capture(fileURL: source, media: try await CaptureStore.videoMedia(source))
    await #expect(throws: CaptionRenderer.Failure.missingFrame) {
      try await CaptionRenderer.render(capture, captions: [], canvas: .zero)
    }
    let unchanged = try await CaptionRenderer.render(capture, captions: [], canvas: capture.displaySize)
    #expect(unchanged == capture)
    let rendered = try await CaptionRenderer.render(capture, captions: [], canvas: CGSize(width: 200, height: 400))
    defer { if rendered.fileURL != source { CaptureStore.remove(rendered.fileURL) } }
    let compressed = try CaptureStore.newFile(extension: "mp4")
    defer { CaptureStore.remove(compressed) }
    try await MediaCompressor.compress(.video, from: rendered.fileURL.path, to: compressed.path)
    for url in [rendered.fileURL, compressed] {
      let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
      generator.appliesPreferredTrackTransform = true
      generator.requestedTimeToleranceAfter = .zero
      generator.requestedTimeToleranceBefore = .zero
      // The sun starts near the left edge of the recording, then fills the crop one second in.
      let first = try await generator.image(at: .zero).image
      let middle = try await generator.image(at: CMTime(seconds: 1, preferredTimescale: 600)).image
      #expect(first.width == 180 && first.height == 360)
      // A squeezed copy of the full recording would still show the sun at 20% width.
      #expect(try brightness(first, x: first.width / 5, y: first.height / 2) < 0.4)
      for x in [5, middle.width - 6] {
        #expect(try brightness(middle, x: x, y: middle.height / 2) > 0.5)
      }
    }
  }

  /// Sends render once, straight at the send size, and the compressor keeps
  /// those exact bytes. Library saves keep full resolution.
  @Test func photoSendsRenderOnceAtTheSendSizeWithTheReviewedFraming() async throws {
    let source = try TestImages.jpeg(width: 3200, height: 2400, orientation: 6)
    defer { CaptureStore.remove(source) }
    let review = try #require(await CaptureStore.decodeForDisplay(source))
    let capture = Capture(fileURL: source, media: .photo(review))
    let canvas = CGSize(width: 600, height: 400)
    let library = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "hello", y: 0.1)], canvas: canvas, for: .library)
    defer { CaptureStore.remove(library.fileURL) }
    let sent = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "hello", y: 0.1)], canvas: canvas, for: .send)
    defer { CaptureStore.remove(sent.fileURL) }
    let full = try #require(UIImage(contentsOfFile: library.fileURL.path)?.cgImage)
    #expect(full.width == 2400 && full.height == 1600)
    let small = try #require(UIImage(contentsOfFile: sent.fileURL.path)?.cgImage)
    #expect(max(small.width, small.height) <= MediaCompressor.maxPhotoPixelSize)
    #expect(max(small.width, small.height) >= MediaCompressor.maxPhotoPixelSize - 2)
    #expect(abs(Double(small.width) / Double(small.height) - 1.5) < 0.01)
    // Same picture: the caption bar at the top, the photo below.
    #expect(try brightness(small, x: 5, y: small.height * 12 / 100) < 0.6 * brightness(small, x: 5, y: small.height / 2))
    // No metadata leaves the device.
    let properties = try #require(
      CGImageSourceCreateWithURL(sent.fileURL as CFURL, nil).flatMap { CGImageSourceCopyPropertiesAtIndex($0, 0, nil) }
        as? [CFString: Any])
    #expect(properties[kCGImagePropertyGPSDictionary] == nil)
    #expect((properties[kCGImagePropertyOrientation] as? Int ?? 1) == 1)

    let compressed = try CaptureStore.newFile(extension: "jpeg")
    defer { CaptureStore.remove(compressed) }
    try await MediaCompressor.compress(.photo, from: sent.fileURL.path, to: compressed.path)
    #expect(try Data(contentsOf: compressed) == Data(contentsOf: sent.fileURL))
    // A file the renderer did not export for a send is compressed as before.
    let recompressed = try CaptureStore.newFile(extension: "jpeg")
    defer { CaptureStore.remove(recompressed) }
    try await MediaCompressor.compress(.photo, from: library.fileURL.path, to: recompressed.path)
    let shrunk = try #require(UIImage(contentsOfFile: recompressed.path)?.cgImage)
    #expect(max(shrunk.width, shrunk.height) == MediaCompressor.maxPhotoPixelSize)
    // The digest is per kind: the same bytes queued as a video are not trusted.
    #expect(!SendArtifacts.shared.contains(sent.fileURL, kind: .video))
  }

  @Test func videoSendsExportOnceInTheSendFormat() async throws {
    let source = try CaptureStore.newFile(extension: "mov")
    defer { CaptureStore.remove(source) }
    try await SampleArtwork.writeVideo(to: source, seed: 0, size: CGSize(width: 640, height: 360))
    let capture = Capture(fileURL: source, media: try await CaptureStore.videoMedia(source))
    let sent = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "top", y: 0.05)], canvas: CGSize(width: 200, height: 400), for: .send)
    defer { CaptureStore.remove(sent.fileURL) }
    #expect(sent.fileURL.pathExtension == "mp4")
    let compressed = try CaptureStore.newFile(extension: "mp4")
    defer { CaptureStore.remove(compressed) }
    try await MediaCompressor.compress(.video, from: sent.fileURL.path, to: compressed.path)
    #expect(try Data(contentsOf: compressed) == Data(contentsOf: sent.fileURL))
    let asset = AVURLAsset(url: compressed)
    #expect(try await asset.load(.metadata).isEmpty)
    let generator = AVAssetImageGenerator(asset: asset)
    generator.appliesPreferredTrackTransform = true
    let first = try await generator.image(at: .zero).image
    #expect(first.width == 180 && first.height == 360)
    #expect(try brightness(first, x: 10, y: first.height * 7 / 100) < 0.6 * brightness(first, x: 10, y: 300))
  }

  /// A large video is composited straight at the send size, so the export
  /// never scales it again, and resampling adds no dark edge.
  @Test func largeVideoSendsCompositeAtTheSendSizeWithoutAddedEdges() async throws {
    let source = try CaptureStore.newFile(extension: "mov")
    defer { CaptureStore.remove(source) }
    try await SampleArtwork.writeVideo(to: source, seed: 0, size: CGSize(width: 1920, height: 1080))
    let capture = Capture(fileURL: source, media: try await CaptureStore.videoMedia(source))
    let sent = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "top", y: 0.05)], canvas: CGSize(width: 400, height: 200), for: .send)
    defer { CaptureStore.remove(sent.fileURL) }
    #expect(SendArtifacts.shared.contains(sent.fileURL, kind: .video))
    let asset = AVURLAsset(url: sent.fileURL)
    let track = try #require(try await asset.loadTracks(withMediaType: .video).first)
    #expect(try await track.load(.naturalSize) == CGSize(width: 1280, height: 640))
    let generator = AVAssetImageGenerator(asset: asset)
    generator.appliesPreferredTrackTransform = true
    let frame = try await generator.image(at: CMTime(seconds: 0.5, preferredTimescale: 600)).image
    #expect(frame.width == 1280 && frame.height == 640)
    for (edge, inside) in [
      ((0, 400), (4, 400)), ((1279, 400), (1275, 400)), ((640, 639), (640, 635)),
    ] {
      let outer = try brightness(frame, x: edge.0, y: edge.1)
      #expect(outer > 0.85 * (try brightness(frame, x: inside.0, y: inside.1)), "edge \(edge)")
    }
  }

  /// Recorded videos carry their rotation in the track transform.
  @Test(arguments: [160, 180]) func videoCaptionsFollowTheDisplayOrientation(width: Int) async throws {
    let source = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).mov")
    defer { CaptureStore.remove(source) }
    // Landscape pixels rotated to portrait, like the camera's movie output.
    try await SampleArtwork.writeVideo(
      to: source, seed: 0, size: CGSize(width: 640, height: 360),
      transform: CGAffineTransform(a: 0, b: 1, c: -1, d: 0, tx: 360, ty: 0))
    let capture = Capture(fileURL: source, media: try await CaptureStore.videoMedia(source))
    #expect(capture.displaySize == CGSize(width: 360, height: 640))

    let rendered = try await CaptionRenderer.render(
      capture, captions: [Caption(text: "top", y: 0.05)], canvas: CGSize(width: width, height: 320))
    defer { CaptureStore.remove(rendered.fileURL) }

    let generator = AVAssetImageGenerator(asset: AVURLAsset(url: rendered.fileURL))
    generator.appliesPreferredTrackTransform = true
    let frame = try await generator.image(at: .zero).image
    #expect(frame.width == 2 * width && frame.height == 640)
    // Bar near the top-left of the displayed frame; the sun is right of center.
    #expect(try brightness(frame, x: 10, y: 45) < 0.6 * brightness(frame, x: 10, y: 600))
  }

  private func brightness(_ image: CGImage, x: Int, y: Int) throws -> Double {
    var pixel = [UInt8](repeating: 0, count: 4)
    let context = try #require(
      CGContext(
        data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
    context.draw(image, in: CGRect(x: -x, y: -(image.height - 1 - y), width: image.width, height: image.height))
    return (Double(pixel[0]) + Double(pixel[1]) + Double(pixel[2])) / (3 * 255)
  }
}

@Suite struct SettingsCopyTests {
  @Test func encryptionResetNamesUnsentWhisps() {
    // The contract leads with what is lost, then says it can't be undone.
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 0).hasPrefix("No unsent whisps will be lost."))
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 1).hasPrefix("1 unsent whisp will be deleted."))
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 3).hasPrefix("3 unsent whisps will be deleted."))
  }

  @Test func installationIdIsStablePerInstall() {
    let preferences = AppPreferences.ephemeral(onboarded: false)
    let first = preferences.installationId
    #expect(UUID(uuidString: first) != nil)
    #expect(preferences.installationId == first)
    #expect(first == first.lowercased())
  }

  @Test func everyReportReasonHasItsOwnLabel() {
    #expect(ReportReason.allCases.count == 6)
    #expect(Set(ReportReason.allCases.map(\.label)).count == 6)
  }
}

@Suite @MainActor struct GroupInboxTests {
  static let first = InboxItem(
    deliveryId: "gd-1", messageId: "gm-1", senderId: "u-theo", senderName: "Theo Park", receivedAt: .now,
    mediaKind: .photo, groupId: "g-climb")

  /// The inbox reads as people: one entry per sender, each opening oldest
  /// first, the most recent sender on top.
  @Test func groupsWhispsBySender() {
    let now = Date(timeIntervalSince1970: 1_000_000)
    func item(_ id: String, _ sender: String, _ minutesAgo: Double) -> InboxItem {
      InboxItem(
        deliveryId: id, messageId: "m-\(id)", senderId: sender, senderName: nil,
        receivedAt: now.addingTimeInterval(-minutesAgo * 60), mediaKind: .photo, groupId: "g")
    }
    let senders = GroupInboxSender.grouped([
      item("a", "theo", 60), item("b", "maya", 30), item("c", "theo", 240), item("d", "theo", 5),
    ])
    #expect(senders.map(\.id) == ["theo", "maya"])
    #expect(senders[0].items.map(\.deliveryId) == ["c", "a", "d"])
    #expect(senders[0].newest.deliveryId == "d")
  }

  @Test func followsTheCoreListenerInsteadOfReloading() async throws {
    let core = GroupInboxCore(items: [Self.first])
    let inbox = GroupInbox(groupId: "g-climb")
    let following = Task { await inbox.follow(core: core) }

    await inbox.load(core: core)
    try await waitUntil { inbox.items.value == [Self.first] }

    // An acknowledgment, a refresh, or leaving publishes without another load.
    core.publish([])
    try await waitUntil { inbox.items.value == [] }
    #expect(core.loads == 1)
    #expect(core.subscribedGroups == ["g-climb"])

    following.cancel()
    try await waitUntil { core.cancelled }
  }

  @Test func aFailedFirstLoadIsShownAndALaterOneKeepsTheList() async throws {
    let core = GroupInboxCore(items: [Self.first])
    let inbox = GroupInbox(groupId: "g-climb")
    core.failLoads = true
    await inbox.load(core: core)
    #expect(inbox.items.problem?.kind == .offline)

    core.failLoads = false
    await inbox.load(core: core)
    core.failLoads = true
    await inbox.load(core: core)
    #expect(inbox.items.value == [Self.first])
  }
}

/// A group inbox whose loads publish to the listener, like whisp-core.
private final class GroupInboxCore: StubCore, @unchecked Sendable {
  private struct State {
    var items: [InboxItem]
    var listener: (any GroupInboxListener)?
    var groups: [String] = []
    var loads = 0
    var failLoads = false
    var cancelled = false
  }

  private let state: Mutex<State>
  init(items: [InboxItem]) { state = Mutex(State(items: items)) }

  var loads: Int { state.withLock { $0.loads } }
  var subscribedGroups: [String] { state.withLock { $0.groups } }
  var cancelled: Bool { state.withLock { $0.cancelled } }
  var failLoads: Bool {
    get { state.withLock { $0.failLoads } }
    set { state.withLock { $0.failLoads = newValue } }
  }

  func publish(_ items: [InboxItem]) {
    let listener = state.withLock { state in
      state.items = items
      return state.listener
    }
    listener?.onGroupInboxChanged(items: items)
  }

  override func subscribeGroupInbox(groupId: String, listener: any GroupInboxListener) throws -> Subscription {
    state.withLock { state in
      state.listener = listener
      state.groups.append(groupId)
    }
    return CancellingSubscription { [weak self] in self?.state.withLock { $0.cancelled = true } }
  }

  override func groupInbox(groupId: String) async throws -> [InboxItem] {
    let (items, fail) = state.withLock { state in
      state.loads += 1
      return (state.items, state.failLoads)
    }
    if fail { throw CoreError.Network(reason: "offline") }
    publish(items)
    return items
  }
}

/// A `Subscription` that runs `onCancel` instead of calling into Rust.
final class CancellingSubscription: Subscription, @unchecked Sendable {
  private let onCancel: @Sendable () -> Void

  init(onCancel: @escaping @Sendable () -> Void) {
    self.onCancel = onCancel
    super.init(noHandle: Subscription.NoHandle())
  }

  required init(unsafeFromHandle handle: UInt64) {
    onCancel = {}
    super.init(unsafeFromHandle: handle)
  }

  override func cancel() { onCancel() }
}

@Suite struct SendSheetOrderTests {
  /// Sending changes streaks and activity; the sheet keeps the order it
  /// opened with while it dismisses.
  @Test func keepsTheOrderItOpenedWithAndPutsNewcomersLast() {
    let items = ["c", "a", "d", "b"]
    let ordered = SendSheet.ordered(items, by: ["a", "b", "c"], id: { $0 })
    #expect(ordered == ["a", "b", "c", "d"])
  }

  @Test func withoutAFrozenOrderKeepsTheLiveOne() {
    #expect(SendSheet.ordered(["b", "a"], by: nil, id: { $0 }) == ["b", "a"])
  }
}

@Suite struct OutboxSummaryTests {
  @Test func countsOnlyPendingWork() {
    let summary = OutboxSummary(PreviewData.outbox())
    #expect(summary.text == "1 sending, 1 paused, 1 failed")
  }

  @Test func deliveredSendsReadAsAllSent() {
    let sent = PreviewData.outbox().filter { if case .sent = $0.status { true } else { false } }
    #expect(OutboxSummary(sent).text == "All sent")
  }
}

@Suite struct OutboxAccessoryTests {
  private func job(_ id: String, _ status: OutboxStatus) -> OutboxItem {
    OutboxItem(jobId: id, mediaKind: .photo, recipientIds: ["u-maya"], createdAt: .now, status: status)
  }

  /// The accessory's "Sent" check is only for sends that were delivered.
  @Test func finishesOnlyWhenEverySendThatWasSendingWasSent() {
    let sending = [job("j-1", .sending(lastError: nil)), job("j-2", .sending(lastError: nil))]
    #expect([job("j-1", .sent), job("j-2", .sent)].allSent(after: sending))
    #expect([job("j-1", .sent)].allSent(after: sending), "a sent job dismissed at once still counts")

    let failed = job("j-2", .failed(reason: "no keys", failure: .recipientUpdateRequired))
    #expect(![job("j-1", .sent), failed].allSent(after: sending))
    let paused = job("j-2", .blocked(reason: "signed out", failure: .signedOut))
    #expect(![job("j-1", .sent), paused].allSent(after: sending))
    #expect(![job("j-1", .sent), job("j-2", .sending(lastError: nil))].allSent(after: sending))
    #expect(![job("j-1", .sent)].allSent(after: []), "nothing was sending")
  }
}

@Suite @MainActor struct NewRailEntriesTests {
  /// One face per sender with whisps waiting, and one per unread group, by their newest whisp.
  @Test func listsWaitingSendersAndGroupsNewestFirst() {
    let now = Date(timeIntervalSinceReferenceDate: 0)
    func friend(_ id: String) -> Friend {
      Friend(id: id, name: id, imageUrl: nil, streak: 0, streakExpiresAt: nil, unreadCount: 0, activity: nil, encryptionReady: true)
    }
    func whisp(_ id: String, from sender: String, minutesAgo: Double, _ kind: MediaKind, group: String? = nil) -> InboxItem {
      InboxItem(
        deliveryId: id, messageId: id, senderId: sender, senderName: sender,
        receivedAt: now.addingTimeInterval(-60 * minutesAgo), mediaKind: kind, groupId: group)
    }
    func group(_ id: String, minutesAgo: Double, unread: UInt32) -> GroupSummary {
      GroupSummary(
        id: id, name: id, memberCount: 2, memberAvatars: [], lastMessageAt: now.addingTimeInterval(-60 * minutesAgo),
        lastSentByMe: false, unreadCount: unread)
    }
    let model = PreviewEnvironment.signedIn.makeModel()
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account), friends: .loaded(["maya", "theo", "sam"].map(friend)),
      inbox: [
        whisp("d1", from: "maya", minutesAgo: 9, .photo), whisp("d2", from: "maya", minutesAgo: 5, .video),
        whisp("d3", from: "theo", minutesAgo: 1, .photo), whisp("d4", from: "sam", minutesAgo: 0, .photo, group: "climb"),
      ],
      groups: [group("climb", minutesAgo: 3, unread: 2), group("family", minutesAgo: 0, unread: 0)])

    let rail = model.railEntries
    #expect(rail.map(\.id) == ["theo", "climb", "maya"])
    #expect(rail.map(\.count) == [1, 2, 2])
    #expect(rail.map(\.kind) == [.photo, .photo, .video])
  }
}

@Suite struct NewRailEntranceTests {
  /// Nothing shows before the rail exists; everything is in place once the
  /// entrance is over, however late the cell is first drawn.
  @Test func runsFromHiddenToInPlace() {
    for index in 0..<10 {
      #expect(NewRail.entrance(0, index: index) == 0)
      #expect(NewRail.entrance(NewRail.entranceDuration, index: index) == 1)
      #expect(NewRail.entrance(.infinity, index: index) == 1)
    }
  }

  /// Faces stagger by 40 ms, at most six deep; the header (index 0) comes in
  /// with the first face, never ahead of it.
  @Test func staggersTheFirstSixFaces() {
    let t = 0.1
    #expect(NewRail.entrance(t, index: 0) > NewRail.entrance(t, index: 1))
    #expect(NewRail.entrance(t, index: 1) > NewRail.entrance(t, index: 2))
    #expect(NewRail.entrance(t + 0.04, index: 1) == NewRail.entrance(t, index: 0))
    #expect(NewRail.entrance(t, index: 6) == NewRail.entrance(t, index: 9))
  }

  /// The entrance starts when the rail is first on screen, not when SwiftUI
  /// builds it: on iPad the list's first layout (and the Swift runtime's
  /// first look at every view type) can take a second on the simulator, and
  /// a clock started earlier would play the stagger before anyone saw it.
  @Test func startsWhenTheRailIsFirstOnScreen() {
    let built = Date(timeIntervalSinceReferenceDate: 0)
    let onScreen = built.addingTimeInterval(1.2)

    #expect(NewRail.elapsed(at: onScreen, onScreenSince: nil) == 0)
    #expect(NewRail.elapsed(at: onScreen, onScreenSince: onScreen) == 0)
    #expect(abs(NewRail.elapsed(at: onScreen.addingTimeInterval(0.1), onScreenSince: onScreen) - 0.1) < 1e-9)
  }
}

@Suite @MainActor struct CameraInterruptionTests {
  @Test func interruptionPausesCaptureStopsRecordingAndClearsOnEnd() async throws {
    let camera = CameraModel(source: .sample)
    await camera.start()
    try await camera.startRecording()
    #expect(camera.isRecording)

    await camera.handle(.interrupted)
    #expect(camera.isInterrupted)
    #expect(!camera.isRecording)

    camera.discard()
    try await camera.shoot()
    #expect(camera.capture == nil, "shutter must stay inactive while interrupted")

    await camera.handle(.interruptionEnded)
    #expect(!camera.isInterrupted)
    try await camera.shoot()
    #expect(camera.capture != nil, "shutter recovers after interruption ends")
  }
}

@Suite @MainActor struct ReplayFlowTests {
  final class ReplayCore: StubCore, @unchecked Sendable {
    let whisps: [OpenedWhisp]
    var openedSenders: [String] = []
    var acknowledged: [String] = []
    var claimed: [String] = []
    var released: [String] = []

    init(whisps: [OpenedWhisp]) { self.whisps = whisps }

    override func openReplay(senderId: String) async throws -> [OpenedWhisp] {
      openedSenders.append(senderId)
      return whisps
    }

    override func confirmUnviewed(deliveryId: String) async throws {
      claimed.append(deliveryId)
    }

    override func acknowledgeViewed(deliveryId: String) async throws {
      acknowledged.append(deliveryId)
    }

    override func releaseWhisp(deliveryId: String) async throws {
      released.append(deliveryId)
    }
  }

  @Test func replayViewerOpensBatchAdvancesAllAndReleasesWithoutAcknowledging() async throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: "replay-test-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: dir) }
    let f1 = dir.appending(path: "r1.jpg")
    let f2 = dir.appending(path: "r2.jpg")
    let data = try #require(SampleArtwork.photo(seed: 1))
    try data.write(to: f1)
    try data.write(to: f2)

    let core = ReplayCore(whisps: [
      OpenedWhisp(deliveryId: "d1", messageId: "m1", senderId: "hazel", mediaKind: .photo, plaintextPath: f1.path(percentEncoded: false)),
      OpenedWhisp(deliveryId: "d2", messageId: "m2", senderId: "hazel", mediaKind: .photo, plaintextPath: f2.path(percentEncoded: false)),
    ])
    let sender = Person(id: "hazel", name: "Hazel", imageURL: nil)
    let entries = [0, 1].map { i in
      ViewerEntry(
        item: InboxItem(deliveryId: "replay-\(i)", messageId: "replay-\(i)", senderId: "hazel", senderName: "Hazel", receivedAt: .now, mediaKind: .photo),
        sender: sender)
    }
    let request = try #require(ViewerRequest(entries: entries, replaySenderId: "hazel"))
    let viewer = ViewerModel(request: request, core: core)

    await viewer.open()
    #expect(core.openedSenders == ["hazel"])
    guard case .showing(.photo) = viewer.phase else {
      Issue.record("expected first replay photo, got \(viewer.phase)")
      return
    }
    await viewer.didDisplay("d1")
    #expect(await viewer.advance())
    #expect(viewer.index == 1)
    #expect(core.released == ["d1"])
    #expect(core.claimed.isEmpty)
    #expect(core.acknowledged.isEmpty)

    await viewer.didDisplay("d2")
    await viewer.close()
    #expect(Set(core.released) == ["d1", "d2"])
  }
}
