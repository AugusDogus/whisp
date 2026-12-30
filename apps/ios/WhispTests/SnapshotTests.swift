import SwiftUI
import Testing
import UIKit
import WhispCore

@testable import Whisp

/// Renders key screens in a real window of the test host, on the shared
/// fixture (docs/native/fixtures.json, its clock fixed), and compares each with
/// its committed reference in `WhispTests/__Snapshots__/` (see
/// `SnapshotComparison`). Every render is also written at 2x to
/// `apps/ios/Snapshots/` (gitignored) for review. Rendering through a window,
/// not `ImageRenderer`, keeps UIKit-backed views (lists, tab bars, sheets,
/// Liquid Glass) intact.
@Suite(.serialized) @MainActor struct SnapshotTests {
  init() {
    // A previous sign-in test may have left its account's accent active.
    // Personalized snapshots set their own color after this reset.
    PersonalSignal.shared.signedOut()
    // "2m ago" on every run, as on Android.
    AppClock.fix(PreviewData.clock)
  }

  /// A photo with captions, as the review screen shows it.
  private struct CaptionEditorPreview: View {
    @State var captions: [Caption]
    @State private var editing: Caption.ID?

    var body: some View {
      SampleArtwork.Scene(seed: 2)
        .overlay { CaptionEditor(captions: $captions, editing: $editing) }
        .ignoresSafeArea()
    }
  }

  static let phoneSize = CGSize(width: 402, height: 874)  // iPhone 17 Pro points

  /// Signed out as a release build is: no developer sign-in (only
  /// `developer-sign-in` shows it).
  private func signedOut(migrationNotices: [MigrationNotice] = []) -> AppModel {
    let model = makeModel(PreviewCore(storedSession: .signedOut))
    model.seedForPreview(session: .signedOut, migrationNotices: migrationNotices)
    return model
  }

  @Test func friendHistory() async throws {
    let url = AvatarFixtures.url("lotus")
    AvatarImages.shared.insert(try AvatarFixtures.image("lotus"), for: url)
    let friend = Friend(id: "u-maya", name: "Maya Chen", imageUrl: url.absoluteString, streak: 12, unreadCount: 1)
    let cases: [(String, UIUserInterfaceStyle, HistoryFilter)] = [
      ("friend-history", .light, .all), ("friend-history-dark", .dark, .all),
      ("friend-history-sent", .dark, .sent), ("friend-history-received", .light, .received),
    ]
    for (name, style, filter) in cases {
      try await render(name, style: style, capturing: .whenStill) {
        FriendHistory(friend: friend, filter: filter)
          .environment(makeModel(PreviewCore(latency: .zero)))
      }
    }
  }

  @Test func friendHistoryScrolled() async throws {
    let friend = Friend(id: "u-maya", name: "Maya Chen", imageUrl: nil, streak: 12, unreadCount: 0)
    try await render("friend-history-scrolled", style: .dark, capturing: .whenStill) {
      FriendHistory(friend: friend).environment(makeModel(LongHistoryCore()))
    }
  }

  @Test func signIn() async throws {
    try await render("sign-in") {
      let model = signedOut()
      return SignInView().environment(model).environment(model.router)
    }
  }

  @Test func signInLargeText() async throws {
    try await render("sign-in-ax5") {
      let model = signedOut(migrationNotices: [.signInAgain])
      return SignInView().environment(model).environment(model.router).dynamicTypeSize(.accessibility5)
    }
  }

  /// Sign-in failed: the inline card with the cause and Try again.
  @Test func signInFailure() async throws {
    try await render("sign-in-failure", capturing: .whenStill) {
      let model = signedOut()
      model.signInProblem = Problem(CoreError.Network(reason: "offline"))
      return SignInView().environment(model).environment(model.router)
    }
  }

  /// Restoring the session failed: Sign out and Try again.
  @Test func startupFailure() async throws {
    try await render("startup-failure", settle: .seconds(1.5)) {
      let model = makeModel(PreviewCore())
      model.seedForPreview(session: .unknown, startupProblem: Problem(CoreError.Network(reason: "offline")))
      return LaunchView().environment(model).environment(model.router)
    }
  }

  @Test func developerSignIn() async throws {
    try await render("developer-sign-in", style: .dark, settle: .seconds(3), capturing: .whenStill) {
      Color.black
        .sheet(isPresented: .constant(true)) { DeveloperSignInSheet() }
        .previewEnvironment(.signedOut)
    }
  }

  /// The Expo sign-in did not carry over.
  @Test func signInAfterUpdate() async throws {
    try await render("sign-in-after-update") {
      let model = signedOut(migrationNotices: [.signInAgain])
      return SignInView().environment(model).environment(model.router)
    }
  }

  /// The account's Expo identity could not be carried over.
  @Test func friendsOlderWhispsLocked() async throws {
    try await render("friends-older-whisps-locked", settle: .seconds(1.5)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
        inbox: PreviewData.inbox(), groups: PreviewData.groups(),
        migrationNotices: [.olderWhispsLocked(userId: PreviewData.account.id)])
      return FriendsScreen().environment(model).environment(model.router)
    }
  }

  /// Opening a whisp while the Expo import is still pending.
  @Test func viewerFinishingUpdate() async throws {
    try await render("viewer-finishing-update", capturing: .whenStill) {
      let item = PreviewData.inbox()[0]
      let request = ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil)))
      return ViewerScreen(model: ViewerModel(request: request, core: PendingImportCore())).previewEnvironment(.signedIn)
    }
  }

  @Test func launchLocked() async throws {
    try await render("launch-locked") { LaunchView().previewEnvironment(.locked) }
  }

  @Test func onboardingSteps() async throws {
    for step in [OnboardingView.Step.camera, .microphone, .notifications] {
      try await render("onboarding-\(step)") { OnboardingView(initialStep: step).previewEnvironment(.signedIn) }
    }
  }

  @Test func contentPolicy() async throws {
    try await render("onboarding-terms", settle: .seconds(1.5)) {
      ZStack {
        AmbientBackground()
        ContentPolicyView {}
      }
      .preferredColorScheme(.dark)
      .environment(PreviewEnvironment.termsRequired.makeModel())
    }
  }

  /// The account check failed: Try again, Not now, and the later hint.
  @Test func onboardingTermsCheckFailed() async throws {
    try await render("onboarding-terms-check-failed", settle: .seconds(1.5)) {
      let model = makeModel(OfflineCore())
      model.seedForPreview(session: .signedIn(account: PreviewData.account))
      return ZStack {
        AmbientBackground()
        ContentPolicyView {}
      }
      .preferredColorScheme(.dark)
      .environment(model)
    }
  }

  @Test func camera() async throws {
    try await render("camera", settle: .seconds(3)) { MainTabView().previewEnvironment(.signedIn) }
  }

  /// A send's notice on the camera takes the hearth pill's place instead of
  /// covering it.
  @Test func cameraSendNotice() async throws {
    try await render("camera-send-notice", settle: .seconds(1.5)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.sendNotice = Toast(text: "Sending to Maya and Theo", systemImage: "paperplane.fill")
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// The shell on Friends, dark, with a send in flight above the tab bar.
  @Test func shellFriendsDark() async throws {
    try await render("shell-friends-dark", style: .dark) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.router.tab = .friends
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// The release review keeps editing tools and Send together at the bottom.
  @Test func cameraReview() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    try await renderReview("camera-review", model, layout: .inline)
  }

  @Test func autoSavePrompt() async throws {
    for style in [UIUserInterfaceStyle.light, .dark] {
      let name = style == .dark ? "auto-save-dark" : "auto-save-light"
      try await render(name, style: style, settle: .seconds(1.5), capturing: .whenStill) {
        SampleArtwork.Scene(seed: 0)
          .ignoresSafeArea()
          .sheet(isPresented: .constant(true)) { AutoSavePrompt(enable: {}, settings: {}) }
          .tint(Theme.primary)
      }
    }
  }

  @Test func cameraReviewTopRight() async throws {
    try await renderLayout(.topRight, named: "camera-review-top-right")
  }

  @Test func cameraReviewRadial() async throws {
    try await renderReview("camera-review-arc", PreviewEnvironment.signedIn.makeModel())
    try await renderLayout(.arc, named: "camera-review-arc-friend", target: .friends(["u-maya"]))
    try await renderLayout(.arc, named: "camera-review-arc-target", target: .friends(["u-maya", "u-theo"]))
    try await renderLayout(.wheel, named: "camera-review-wheel")
  }

  @Test func cameraArcStates() async throws {
    try await render("camera-arc-states") {
      ZStack {
        SampleArtwork.Scene(seed: 2).ignoresSafeArea()
        GlassEffectContainer(spacing: 8) {
          VStack(spacing: 36) {
            ForEach(0..<3) { index in
              ReviewArc(
                opened: .constant(index != 2), availableWidth: 370, recipient: nil as EmptyView?,
                saved: index == 1, saving: index == 0, select: { _ in }
              ) {
                Image(systemName: "paperplane.fill")
                  .font(.headline.bold())
                  .foregroundStyle(Theme.onMediaAction)
                  .frame(width: 64, height: 64)
                  .glassEffect(.regular.tint(Theme.mediaAction), in: .capsule)
              }
            }
          }
        }
      }
      .environment(\.colorScheme, .dark)
    }
  }

  @Test func cameraReviewAlternatives() async throws {
    try await renderLayout(.vertical, named: "camera-review-vertical")
    try await renderLayout(.rail, named: "camera-review-rail")
    try await renderLayout(.split, named: "camera-review-split")
  }

  private func renderLayout(_ layout: CameraScreen.ReviewLayout, named name: String, target: SendTarget? = nil) async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    model.router.target = target
    try await renderReview(name, model, layout: layout)
  }

  /// Present a capture after the camera settles, then wait for the review transition.
  private func renderReview(
    _ name: String, _ model: AppModel, friendCode: String? = nil, layout: CameraScreen.ReviewLayout? = nil
  ) async throws {
    try await render(
      name, settle: .seconds(1.5), capturing: .whenStill,
      interact: { _ in model.camera.present(PreviewData.capture, friendCode: friendCode) }
    ) {
      let tabs = MainTabView().environment(model).environment(model.router)
      if let layout {
        tabs.environment(\.reviewLayout, layout)
      } else {
        tabs
      }
    }
  }

  /// A whisp code in the viewfinder: Add them, above the shutter.
  @Test func viewfinderFriendCode() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    try await render(
      "viewfinder-friend-code", capturing: .whenStill,
      // Held in view: the camera reports it a few times a second.
      interact: { _ in
        Task { @MainActor in
          for _ in 0..<40 {
            model.camera.codeInView("whisp://add/maya.chen")
            try? await Task.sleep(for: .milliseconds(250))
          }
        }
      }
    ) {
      MainTabView().environment(model).environment(model.router)
    }
  }

  @Test func cameraReplyTarget() async throws {
    try await render("camera-reply-target", capturing: .whenStill) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.router.target = .group("g-climb")
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// Recording: the stop square inside the ember-to-red fuse ring.
  /// Starts on the idle camera (which records the shutter's line), then
  /// records: the shutter must not move when the tab bar hides.
  @Test func cameraRecording() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    await model.camera.start()
    defer { Task { await model.camera.stopRecording() } }
    try await render("camera-recording", settle: .seconds(3)) {
      Task {
        try await Task.sleep(for: .milliseconds(700))
        try await model.camera.startRecording()
      }
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// Review with a reply target: the send capsule names who gets it.
  @Test func reviewTarget() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    model.router.target = .friends(["u-maya", "u-theo"])
    try await renderReview("review-target", model, layout: .inline)
  }

  /// A photo of someone's whisp code: Add them, above Send.
  @Test func reviewFriendCode() async throws {
    try await renderReview("review-friend-code", PreviewEnvironment.signedIn.makeModel(), friendCode: "maya.chen")
  }

  /// A photo part way through burning away: over the next whisp, and (the
  /// last one) over the sender's darkened colors.
  @Test func burnFrame() async throws {
    let capture = PreviewData.capture
    for (name, next) in [("burn-frame", true), ("burn-frame-last", false)] {
      try await render(name) {
        ZStack {
          Avatar.mesh(Avatar.palettes[1]).blur(radius: 60).overlay(Theme.Ink.deep.opacity(0.7))
          if next { SampleArtwork.Scene(seed: 3) }
          Color.clear
            .overlay { Image(uiImage: capture.displayImage).resizable().scaledToFill() }
            .clipped()
            .modifier(BurnDissolve(progress: 0.45))
        }
        .ignoresSafeArea()
      }
    }
  }

  /// The burn a quarter, half and three quarters through, over a plain warm
  /// ink backdrop (as Android draws it), to compare with Android's `burn_*` frames.
  @Test func burnProgress() async throws {
    let capture = PreviewData.capture
    let image = DemoMedia.photo(seed: 0).flatMap { UIImage(contentsOfFile: $0.path()) } ?? capture.displayImage
    for progress in [25, 50, 75] {
      try await render("burn-\(progress)") {
        ZStack {
          RadialGradient(colors: [Color(hex: 0x541F0D), Color(hex: 0x0B0B0E)], center: .center, startRadius: 0, endRadius: 201)
          Color.clear
            .overlay { Image(uiImage: image).resizable().scaledToFill() }
            .clipped()
            .modifier(BurnDissolve(progress: Double(progress) / 100))
        }
        .ignoresSafeArea()
      }
    }
  }

  @Test func captionEditor() async throws {
    try await render("caption-editor") {
      CaptionEditorPreview(captions: [
        Caption(text: "golden hour at the crag", y: 0.18),
        Caption(text: "send it!!", y: 0.62),
      ])
    }
  }

  /// Friends inside the tab shell, as it ships: search at the top.
  private func shell(_ model: AppModel) -> some View {
    model.router.tab = .friends
    return MainTabView().environment(model).environment(model.router)
  }

  // Allow the tab bar's glass and badge color to settle on a busy simulator.
  @Test func friends() async throws {
    try await render("friends", settle: .seconds(3)) { shell(PreviewEnvironment.signedIn.makeModel()) }
  }

  @Test func friendsDark() async throws {
    try await render("friends-dark", style: .dark, settle: .seconds(3)) { shell(PreviewEnvironment.signedIn.makeModel()) }
  }

  /// Paused (tap to retry), failed, and needs-update friend rows.
  @Test func friendRowStatuses() async throws {
    let friends = PreviewData.friends().filter { ["u-omar", "u-ava", "u-lena"].contains($0.id) } + [
      Friend(
        id: "u-bea", name: "Bea Alvarez", imageUrl: nil, streak: 0,
        activity: .sendFailed(mediaKind: .photo, failure: .recipientUpdateRequired)),
      // Unread whisps waiting while the latest activity is your own send:
      // the row still reads "New whisp".
      Friend(
        id: "u-maya", name: "Maya Chen", imageUrl: nil, streak: 0, unreadCount: 3,
        activity: .sent(mediaKind: .photo, at: .now.addingTimeInterval(-53 * 60), opened: false)),
    ]
    try await render("friend-row-statuses") {
      List {
        ForEach(friends, id: \.id) { friend in
          FriendRowView(row: .init(friend: friend, isFriend: true), retry: {}) {}
        }
      }
      .previewEnvironment(.signedIn)
    }
  }

  /// Every friend row state, light and dark.
  @Test func friendRowsAll() async throws {
    for (name, style) in [("friend-rows-all", UIUserInterfaceStyle.light), ("friend-rows-all-dark", .dark)] {
      try await render(name, style: style) {
        List {
          Section("Friends") {
            ForEach(PreviewData.friends(), id: \.id) { friend in
              FriendRowView(row: .init(friend: friend, isFriend: true), retry: {}) {}
            }
          }
        }
        .listStyle(.insetGrouped)
        .previewEnvironment(.signedIn)
      }
    }
  }

  /// Three friends: the footer card fills the space under the list. Tall
  /// enough to show the whole card above the tab bar.
  @Test func friendsFew() async throws {
    for (name, style) in [("friends-few", UIUserInterfaceStyle.light), ("friends-few-dark", .dark)] {
      try await render(name, style: style, phoneHeight: 1080) {
        let model = PreviewEnvironment.signedIn.makeModel()
        let friends = PreviewData.friends().filter { ["u-maya", "u-jordan", "u-noah"].contains($0.id) }
        model.seedForPreview(
          session: .signedIn(account: PreviewData.account), friends: .loaded(friends),
          inbox: PreviewData.inbox().filter { $0.senderId == "u-maya" })
        return shell(model)
      }
    }
  }

  /// Nothing unread: no rail, and the hearth is calm.
  @Test func friendsNothingUnread() async throws {
    try await render("friends-nothing-unread") {
      let model = PreviewEnvironment.signedIn.makeModel()
      let friends = PreviewData.friends().map { friend in
        var friend = friend
        friend.unreadCount = 0
        if case .received(let kind, let at, true)? = friend.activity {
          friend.activity = .received(mediaKind: kind, at: at, unread: false)
        }
        return friend
      }
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(friends),
        groups: PreviewData.groups().map { group in
          var group = group
          group.unreadCount = 0
          return group
        })
      return shell(model)
    }
  }

  /// The inbox couldn't refresh: the titled card above the list.
  @Test func friendsRefreshProblem() async throws {
    try await render("friends-refresh-problem", settle: .seconds(1.5)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
        inbox: PreviewData.inbox(), requests: PreviewData.requests, groups: PreviewData.groups(),
        inboxProblem: Problem(CoreError.Network(reason: "offline")))
      return FriendsScreen().environment(model).environment(model.router)
    }
  }

  /// The + menu open: Add Friends (with the request count) and New Group.
  @Test func friendsAddMenu() async throws {
    try await render(
      "friends-add-menu", settle: .seconds(3),
      interact: { window in
        // The + is the screen's only bar button.
        let add = Self.controls(in: window).first { String(describing: type(of: $0)) == "_UIButtonBarButton" }
        #expect(add != nil, "the + menu button is on screen")
        add?.performPrimaryAction()
      }
    ) { shell(PreviewEnvironment.signedIn.makeModel()) }
  }

  @Test func friendsLoading() async throws {
    try await render("friends-loading") { FriendsScreen().previewEnvironment(.loadingFriends) }
    try await render("friends-loading-dark", style: .dark) { FriendsScreen().previewEnvironment(.loadingFriends) }
  }

  @Test func friendsEmpty() async throws {
    try await render("friends-empty") { FriendsScreen().previewEnvironment(.empty) }
    try await render("friends-empty-dark", style: .dark) { FriendsScreen().previewEnvironment(.empty) }
  }

  @Test func friendsNotAvailable() async throws {
    try await render("friends-not-available") { FriendsScreen().previewEnvironment(.notImplemented) }
  }

  @Test func friendsLargeText() async throws {
    try await render("friends-ax-large-text") {
      FriendsScreen()
        .previewEnvironment(.signedIn)
        .dynamicTypeSize(.accessibility5)
    }
  }

  @Test func addFriends() async throws {
    try await render("add-friends", settle: .seconds(1.5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { AddFriendsSheet() }
        .previewEnvironment(.signedIn)
    }
  }

  /// A pending search shows placeholder rows.
  @Test func addFriendsSearching() async throws {
    let model = makeModel(SlowSearchCore())
    model.seedForPreview(session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()))
    try await render("add-friends-searching", settle: .seconds(2)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { AddFriendsSheet(initialQuery: "maya") }
        .environment(model)
        .environment(model.router)
    }
  }

  @Test func friendActions() async throws {
    let friend = try #require(PreviewData.friends().first)
    try await render("friend-actions", style: .dark, settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) {
          FriendActionsSheet(row: .init(friend: friend, isFriend: true))
        }
        .previewEnvironment(.signedIn)
    }
  }

  @Test func friendProfile() async throws {
    try await render("friend-profile", settle: .seconds(5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) {
          FriendProfileSheet(person: Person(id: "u-maya", name: "Maya Chen", imageURL: nil))
            .presentationDetents([.large])
        }
        .previewEnvironment(.signedIn, latency: .zero)
    }
  }

  /// A direct conversation downgraded from post-quantum by the friend's device.
  @Test func friendProfileDowngraded() async throws {
    try await render("friend-profile-downgraded", settle: .seconds(5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) {
          FriendProfileSheet(person: Person(id: "u-noah", name: "Noah Kim", imageURL: nil))
            .presentationDetents([.large])
        }
        .previewEnvironment(.signedIn, latency: .zero)
    }
  }

  @Test func createGroup() async throws {
    try await render("create-group", settle: .seconds(1.5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { CreateGroupSheet() }
        .previewEnvironment(.signedIn)
    }
  }

  /// New Group, step 2: the faces, the name field, and who is in it.
  /// The field focuses itself, but the render drops focus before the capture:
  /// the keyboard is never drawn, and whether it shows (and lifts the iPad form
  /// sheet) depends on the simulator's hardware keyboard setting, so it and the
  /// blinking caret would only add motion and noise.
  @Test func createGroupName() async throws {
    try await render(
      "create-group-name", settle: .seconds(1.5), capturing: .whenStill, interact: { $0.endEditing(true) }
    ) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) {
          NavigationStack {
            NameGroupStep(members: PreviewData.friends().filter { ["u-maya", "u-theo"].contains($0.id) }.map(Person.init)) {
              _ in
            }
          }
        }
        .previewEnvironment(.signedIn)
    }
  }

  @Test func group() async throws {
    try await render("group", settle: .seconds(2)) {
      NavigationStack { GroupScreen(groupId: "g-climb") }.previewEnvironment(.signedIn, latency: .zero)
    }
  }

  @Test func groupEmpty() async throws {
    try await render("group-empty", settle: .seconds(2)) {
      NavigationStack { GroupScreen(groupId: "g-fam") }.previewEnvironment(.signedIn)
    }
  }

  @Test func groupSettings() async throws {
    try await render("group-settings", settle: .seconds(2)) {
      NavigationStack { GroupSettingsScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
    }
  }

  /// The group's whisps still loading: skeleton rows under the hero.
  @Test func groupLoading() async throws {
    try await render("group-loading", settle: .seconds(1.5)) {
      let model = makeModel(PreviewCore(latency: .seconds(60)))
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
        groups: PreviewData.groups())
      return NavigationStack { GroupScreen(groupId: "g-climb") }.environment(model).environment(model.router)
    }
  }

  /// Every friend is already in the group.
  @Test func addMembersEveryone() async throws {
    try await render("group-add-members-everyone", settle: .seconds(2)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      let members = Set(PreviewData.groupDetails["g-climb"]?.members.map(\.id) ?? [])
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account),
        friends: .loaded(PreviewData.friends().filter { members.contains($0.id) }), groups: PreviewData.groups())
      return NavigationStack { AddMembersScreen(groupId: "g-climb") }.environment(model).environment(model.router)
    }
  }

  @Test func addMembers() async throws {
    try await render("group-add-members", settle: .seconds(2)) {
      NavigationStack { AddMembersScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
    }
  }

  @Test func sendSheet() async throws {
    let capture = PreviewData.capture
    try await render("send-sheet", settle: .seconds(3)) {
      Image(uiImage: capture.displayImage)
        .resizable()
        .scaledToFill()
        .ignoresSafeArea()
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialTarget: .friends(["u-maya", "u-theo"])) { _ in true }
            .presentationDetents([.large])
        }
        .previewEnvironment(.signedIn)
    }
  }

  /// A reply preselecting a friend who needs to update whisp: no chip for
  /// them, and their row is dimmed with "Needs update".
  @Test func sendSheetNeedsUpdate() async throws {
    let capture = PreviewData.capture
    let model = PreviewEnvironment.signedIn.makeModel()
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account),
      friends: .loaded(PreviewData.friends().filter { ["u-lena", "u-noah", "u-maya", "u-theo"].contains($0.id) }))
    try await render("send-sheet-needs-update", settle: .seconds(3)) {
      captureBackdrop(capture)
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialTarget: .friends(["u-lena", "u-noah"])) { _ in true }
            .presentationDetents([.large])
        }
        .environment(model)
        .environment(model.router)
    }
  }

  @Test func sendNotice() async throws {
    try await render("send-notice", settle: .seconds(1)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.router.tab = .friends
      model.sendNotice = Toast(
        text: FailureCopy.needsUpdate(["Noah Kim"]), systemImage: "exclamationmark.circle")
      return MainTabView().environment(model).environment(model.router)
    }
  }

  @Test func sendSheetGroup() async throws {
    let capture = PreviewData.capture
    try await render("send-sheet-group", settle: .seconds(3), capturing: .whenStill) {
      captureBackdrop(capture)
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialTarget: .group("g-climb")) { _ in true }
        }
        .previewEnvironment(.signedIn)
    }
  }

  /// Nothing chosen yet: Recent first, and the bar is one capsule.
  @Test func sendSheetRecent() async throws {
    let capture = PreviewData.capture
    try await render("send-sheet-recent", settle: .seconds(3)) {
      Image(uiImage: capture.displayImage)
        .resizable()
        .scaledToFill()
        .ignoresSafeArea()
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialTarget: nil) { _ in true }
            .presentationDetents([.large])
        }
        .previewEnvironment(.signedIn)
    }
  }

  /// No friends: an Add Friends action instead of a dead end.
  @Test func sendSheetEmpty() async throws {
    let capture = PreviewData.capture
    try await render("send-sheet-empty", settle: .seconds(3)) {
      captureBackdrop(capture)
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialTarget: nil) { _ in true }
        }
        .previewEnvironment(.empty)
    }
  }

  /// The capture behind a send sheet, as on the camera.
  private func captureBackdrop(_ capture: Capture) -> some View {
    Image(uiImage: capture.displayImage).resizable().scaledToFill().ignoresSafeArea()
  }

  /// Sending while sharing is suspended: the prompt with Learn more.
  @Test func sendSheetSuspended() async throws {
    let model = makeModel(PreviewCore(safety: .suspended))
    model.seedForPreview(session: .signedIn(account: PreviewData.account))
    let pending = Task { await model.sendGate.confirm() }
    defer {
      model.sendGate.cancel()
      pending.cancel()
    }
    try await render("send-sheet-suspended", settle: .seconds(1.5)) {
      captureBackdrop(PreviewData.capture).sendGatePrompt(model.sendGate).environment(model)
    }
  }

  @Test func termsPrompt() async throws {
    let model = PreviewEnvironment.termsRequired.makeModel()
    let pending = Task { await model.sendGate.confirm() }
    defer {
      model.sendGate.cancel()
      pending.cancel()
    }
    try await render("terms-prompt", settle: .seconds(1.5)) {
      Color.black.sendGatePrompt(model.sendGate).environment(model)
    }
  }

  @Test func report() async throws {
    try await render("report", settle: .seconds(1.5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { ReportSheet(subject: SafetySubject(id: "u-sam", name: "Sam Okafor")) }
        .previewEnvironment(.signedIn)
    }
  }

  @Test func profile() async throws {
    try await render("profile", settle: .seconds(3)) { ProfileScreen().previewEnvironment(.signedIn) }
  }

  /// The other Profile state: terms still to accept, with Discord cosmetics.
  @Test func profileTerms() async throws {
    try await render("profile-terms", settle: .seconds(3)) { ProfileScreen().previewEnvironment(.termsRequired) }
  }

  /// Sharing suspended: the notice under the hero.
  @Test func profileSuspended() async throws {
    try await render("profile-suspended", settle: .seconds(3)) {
      let model = makeModel(PreviewCore(safety: .suspended))
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
        groups: PreviewData.groups())
      return ProfileScreen().environment(model).environment(model.router)
    }
  }

  @Test func profileDark() async throws {
    try await render("profile-dark", style: .dark, settle: .seconds(1.5)) {
      ProfileScreen().previewEnvironment(.signedIn)
    }
  }

  @Test func settingsScreens() async throws {
    try await render("account") { NavigationStack { AccountScreen() }.previewEnvironment(.signedIn) }
    try await render("blocked-accounts", settle: .seconds(1.5)) {
      NavigationStack { BlockedAccountsScreen() }.previewEnvironment(.signedIn)
    }
    try await render("blocked-accounts-empty", settle: .seconds(1)) {
      let model = makeModel(NoBlockedUsersCore())
      model.seedForPreview(session: .signedIn(account: PreviewData.account))
      return NavigationStack { BlockedAccountsScreen() }.environment(model).environment(model.router)
    }
    try await render("devices", settle: .seconds(2)) {
      NavigationStack { DevicesScreen() }.previewEnvironment(.signedIn)
    }
    try await render("encryption-recovery") {
      NavigationStack { EncryptionRecoveryScreen() }.previewEnvironment(.signedIn)
    }
    try await render("notifications", settle: .seconds(1.5)) {
      NavigationStack { NotificationSettingsScreen(initialPermission: .authorized) }.previewEnvironment(.signedIn)
    }
    try await render("notifications-off", settle: .seconds(1.5)) {
      NavigationStack { NotificationSettingsScreen(initialPermission: .denied) }.previewEnvironment(.signedIn)
    }
    try await render("outbox") { NavigationStack { OutboxScreen() }.previewEnvironment(.signedIn) }
    try await render("outbox-empty") { NavigationStack { OutboxScreen() }.previewEnvironment(.termsRequired) }
    try await render("devices-failure", settle: .seconds(1.5)) {
      let model = makeModel(OfflineCore())
      model.seedForPreview(session: .signedIn(account: PreviewData.account))
      return NavigationStack { DevicesScreen() }.environment(model).environment(model.router)
    }
    try await render("encryption-confirm", settle: .seconds(1.5)) {
      NavigationStack { EncryptionRecoveryScreen(preview: EncryptionResetPreview(deviceId: "dev-1", unsentWhisps: 2)) }
        .previewEnvironment(.signedIn)
    }
    try await render("encryption-done") {
      NavigationStack { EncryptionRecoveryScreen(phase: .done) }.previewEnvironment(.signedIn)
    }
  }

  /// An inline Friends search with results and with no matches.
  @Test func search() async throws {
    for (name, style, query) in [("search", UIUserInterfaceStyle.light, "ma"), ("search-dark", .dark, "zzzz")] {
      try await render(name, style: style, settle: .seconds(1.5), capturing: .whenStill) {
        FriendsScreen(query: query).previewEnvironment(.signedIn)
      }
    }
  }

  /// Searching: a stranger to add, a friend to send to, a request already
  /// out; and nobody by that username.
  @Test func addFriendsResults() async throws {
    for (name, results, query) in [
      ("add-friends-results", PreviewData.directory, "a"), ("add-friends-no-results", [], "zed"),
    ] {
      let model = makeModel(DirectoryCore(results))
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
        requests: PreviewData.requests)
      try await render(name, settle: .seconds(2)) {
        Color(.systemBackground)
          .sheet(isPresented: .constant(true)) { AddFriendsSheet(initialQuery: query) }
          .environment(model)
          .environment(model.router)
      }
    }
  }

  /// Add Friends with no requests: the invitation and your username.
  @Test func addFriendsEmpty() async throws {
    let model = PreviewEnvironment.signedIn.makeModel()
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()), inbox: PreviewData.inbox(),
      groups: PreviewData.groups())
    try await render("add-friends-empty", settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { AddFriendsSheet() }
        .environment(model)
        .environment(model.router)
    }
  }

  /// Your own @username in the field (typed or scanned): it's you, with Show My Code.
  @Test func addFriendsYourself() async throws {
    try await render("add-friends-yourself", settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { AddFriendsSheet(initialQuery: "alexr") }
        .previewEnvironment(.signedIn)
    }
  }

  /// My Code, dark so the code's white card shows.
  @Test func friendCodeDark() async throws {
    try await render("friend-code-dark", style: .dark, settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { FriendCodeSheet(username: "alexr") }
    }
  }

  /// New Group with no friends yet: a way to add some instead of a blank list.
  @Test func createGroupEmpty() async throws {
    try await render("create-group-empty", settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { CreateGroupSheet() }
        .previewEnvironment(.empty)
    }
  }

  /// The rollout screens at the largest accessibility text size.
  @Test func rolloutScreensLargeText() async throws {
    try await render("profile-ax5", settle: .seconds(1.5)) {
      ProfileScreen().previewEnvironment(.signedIn).dynamicTypeSize(.accessibility5)
    }
    try await render("group-ax5", settle: .seconds(2)) {
      NavigationStack { GroupScreen(groupId: "g-climb") }.previewEnvironment(.signedIn, latency: .zero).dynamicTypeSize(.accessibility5)
    }
    try await render("add-friends-ax5", settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { AddFriendsSheet().dynamicTypeSize(.accessibility5) }
        .previewEnvironment(.signedIn)
    }
    try await render("onboarding-ax5") {
      OnboardingView(initialStep: .microphone).previewEnvironment(.signedIn).dynamicTypeSize(.accessibility5)
    }
  }

  /// The rollout screens in dark.
  @Test func rolloutScreensDark() async throws {
    try await render("group-dark", style: .dark, settle: .seconds(2)) {
      NavigationStack { GroupScreen(groupId: "g-climb") }.previewEnvironment(.signedIn, latency: .zero)
    }
    try await render("group-empty-dark", style: .dark, settle: .seconds(2)) {
      NavigationStack { GroupScreen(groupId: "g-fam") }.previewEnvironment(.signedIn)
    }
    try await render("group-settings-dark", style: .dark, settle: .seconds(2)) {
      NavigationStack { GroupSettingsScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
    }
    try await render("group-add-members-dark", style: .dark, settle: .seconds(2)) {
      NavigationStack { AddMembersScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
    }
    try await render("create-group-dark", style: .dark, settle: .seconds(1.5), capturing: .whenStill) {
      Color(.systemBackground).sheet(isPresented: .constant(true)) { CreateGroupSheet() }.previewEnvironment(.signedIn)
    }
    try await render("add-friends-dark", style: .dark, settle: .seconds(1.5)) {
      Color(.systemBackground).sheet(isPresented: .constant(true)) { AddFriendsSheet() }.previewEnvironment(.signedIn)
    }
    try await render("friend-profile-dark", style: .dark, settle: .seconds(5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) {
          FriendProfileSheet(person: Person(id: "u-maya", name: "Maya Chen", imageURL: nil)).presentationDetents([.large])
        }
        .previewEnvironment(.signedIn, latency: .zero)
    }
    try await render("report-dark", style: .dark, settle: .seconds(1.5), capturing: .whenStill) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { ReportSheet(subject: SafetySubject(id: "u-sam", name: "Sam Okafor")) }
        .previewEnvironment(.signedIn)
    }
    try await render("account-dark", style: .dark) { NavigationStack { AccountScreen() }.previewEnvironment(.signedIn) }
    try await render("blocked-accounts-dark", style: .dark, settle: .seconds(1.5)) {
      NavigationStack { BlockedAccountsScreen() }.previewEnvironment(.signedIn)
    }
    try await render("devices-dark", style: .dark, settle: .seconds(2)) {
      NavigationStack { DevicesScreen() }.previewEnvironment(.signedIn)
    }
    try await render("encryption-recovery-dark", style: .dark) {
      NavigationStack { EncryptionRecoveryScreen() }.previewEnvironment(.signedIn)
    }
    try await render("notifications-dark", style: .dark, settle: .seconds(1.5)) {
      NavigationStack { NotificationSettingsScreen(initialPermission: .authorized) }.previewEnvironment(.signedIn)
    }
    try await render("outbox-dark", style: .dark) { NavigationStack { OutboxScreen() }.previewEnvironment(.signedIn) }
  }

  @Test func viewer() async throws {
    try await render("viewer", settle: .seconds(1.5)) {
      ViewerScreen(model: PreviewEnvironment.signedIn.viewerModel()).previewEnvironment(.signedIn)
    }
  }

  @Test func viewerVideo() async throws {
    // The video plays, so its frame drifts between runs (up to about 10% of
    // the pixels); the limit still catches lost or moved chrome over it.
    let model = PreviewEnvironment.signedIn.videoViewerModel()
    try await render(
      "viewer-video", settle: .zero, changeThreshold: 0.2,
      check: { _ in
        // Generating the movie can take several seconds on CI. Wait for
        // actual playback, so the snapshot never captures the loading screen.
        try await waitUntil(timeout: .seconds(15)) { model.progress >= 0.5 }
      }
    ) {
      ViewerScreen(model: model).previewEnvironment(.signedIn)
    }
  }

  @Test func viewerFailed() async throws {
    try await render("viewer-not-available") {
      ViewerScreen(model: PreviewEnvironment.notImplemented.viewerModel()).previewEnvironment(.signedIn)
    }
  }

  /// Offline before the claim. Try again leads, followed by Skip for now.
  @Test func viewerFailedOffline() async throws {
    try await render("viewer-failed") {
      let maya = Person(id: "u-maya", name: "Maya Chen", imageURL: nil)
      let inbox = PreviewData.inbox()
      let request = ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)])
      return ViewerScreen(model: ViewerModel(request: request, core: OfflineOpenCore())).previewEnvironment(.signedIn)
    }
  }

  /// Decrypting: the sender's face in a turning ring, never a bare spinner.
  @Test func viewerOpening() async throws {
    try await render("viewer-opening") {
      let item = PreviewData.inbox()[0]
      let request = ViewerRequest(
        ViewerEntry(item: item, sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil)),
        [ViewerEntry(item: PreviewData.inbox()[1], sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil))])
      return ViewerScreen(model: ViewerModel(request: request, core: PreviewCore(latency: .seconds(30))))
        .previewEnvironment(.signedIn)
    }
  }

  /// Already opened elsewhere: a spent ember, Next or Close, and Reply.
  @Test func viewerAlreadyOpened() async throws {
    try await render("viewer-already-opened") {
      let item = PreviewData.inbox()[0]
      let request = ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil)))
      return ViewerScreen(model: ViewerModel(request: request, core: AlreadyViewedCore()))
        .previewEnvironment(.signedIn)
    }
  }

  /// A group whisp: the header names the group.
  @Test func viewerGroup() async throws {
    try await render("viewer-group", settle: .seconds(1.5)) {
      let item = PreviewData.groupInbox()["g-climb"]?.first ?? PreviewData.inbox()[0]
      let request = ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-theo", name: "Theo Park", imageURL: nil)))
      return ViewerScreen(model: ViewerModel(request: request, core: PreviewCore(latency: .zero)))
        .previewEnvironment(.signedIn)
    }
  }

  /// iPad, landscape: a landscape photo fits over a blurred fill of itself
  /// instead of black bars.
  @Test func viewerLandscapePhoto() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render("viewer-landscape", landscape: true, settle: .seconds(2)) {
      let item = PreviewData.inbox()[0]
      let request = ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil)))
      return ViewerScreen(model: ViewerModel(request: request, core: LandscapePhotoCore())).previewEnvironment(.signedIn)
    }
  }

  /// iPad, landscape: a portrait photo fits over a blurred fill of itself,
  /// never cropped to a sliver.
  @Test func viewerLandscapePortraitPhoto() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render("viewer-landscape-portrait", landscape: true, settle: .seconds(2)) {
      ViewerScreen(model: PreviewEnvironment.signedIn.viewerModel()).previewEnvironment(.signedIn)
    }
  }

  /// iPad, landscape: Friends beside the group it opened, in the sidebar
  /// layout.
  @Test func friendsListDetail() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render("friends-list-detail", landscape: true, settle: .seconds(4)) {
      let model = PreviewEnvironment.signedIn.makeModel(latency: .zero)
      model.router.tab = .friends
      model.router.friendsPath = [.group("g-climb")]
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// iPad, landscape: Friends with nothing open beside it; the detail says
  /// what's waiting and opens it.
  @Test func friendsDetailWaiting() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render("friends-detail-waiting", landscape: true, settle: .seconds(3)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.router.tab = .friends
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// iPad, landscape: nothing waiting; the detail offers the camera.
  @Test func friendsDetailCaughtUp() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render("friends-detail-caught-up", landscape: true, settle: .seconds(3)) {
      let model = PreviewEnvironment.signedIn.makeModel()
      let friends = PreviewData.friends().map { friend in
        var friend = friend
        friend.unreadCount = 0
        if case .received(let kind, let at, true)? = friend.activity {
          friend.activity = .received(mediaKind: kind, at: at, unread: false)
        }
        return friend
      }
      model.seedForPreview(
        session: .signedIn(account: PreviewData.account), friends: .loaded(friends),
        groups: PreviewData.groups().map { group in
          var group = group
          group.unreadCount = 0
          return group
        })
      model.router.tab = .friends
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// iPad, landscape: the camera with the adaptable tab bar.
  @Test func cameraLandscape() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render(
      "camera-landscape", landscape: true,
      check: { #expect(Self.sidebarIsHidden(in: $0) == false, "the idle camera keeps the tab sidebar") }
    ) { MainTabView().previewEnvironment(.signedIn) }
  }

  /// Landscape review hides the sidebar and centers the controls at the bottom.
  @Test func cameraReviewLandscape() async throws {
    guard UIDevice.current.userInterfaceIdiom == .pad else { return }
    try await render(
      "camera-review-landscape", landscape: true, capturing: .whenStill,
      check: { #expect(Self.sidebarIsHidden(in: $0) == true, "review hides the tab sidebar") }
    ) {
      let model = PreviewEnvironment.signedIn.makeModel()
      model.router.target = .friends(["u-maya", "u-theo"])
      model.camera.present(PreviewData.capture)
      return MainTabView().environment(model).environment(model.router)
    }
  }

  /// Every control in `view`'s hierarchy.
  private static func controls(in view: UIView) -> [UIControl] {
    ((view as? UIControl).map { [$0] } ?? []) + view.subviews.flatMap(controls(in:))
  }

  /// Whether every tab sidebar in `window` is hidden; `nil` with no tab bar
  /// controller.
  private static func sidebarIsHidden(in window: UIWindow) -> Bool? {
    guard let root = window.rootViewController else { return nil }
    let controllers = UITabBarController.all(under: root)
    return controllers.isEmpty ? nil : controllers.allSatisfy(\.sidebar.isHidden)
  }

  /// When `render` captures.
  enum Capturing {
    /// A fixed time after the window shows (`settle`), and 1.5 s after `interact`.
    case afterSettle
    /// After `settle` (and `interact`), once the window draws the same pixels
    /// `stillFrames` times in a row: every presentation, keyboard move, fade and
    /// glass morph has finished, however long that took on this run.
    case whenStill
  }

  static let stillFrames = 5
  static let stillTimeout: Duration = .seconds(10)

  /// The window drawn at 2x, as references are rendered.
  private static func draw(_ window: UIWindow) -> UIImage {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 2
    return UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
      _ = window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
    }
  }

  /// Returns once `window` draws identical pixels `stillFrames` times in a row,
  /// 100 ms apart. Records an issue (and returns) if it is still changing after
  /// `stillTimeout`: something on screen loops and must be frozen in snapshots.
  private static func waitUntilStill(_ window: UIWindow, name: String) async throws {
    let clock = ContinuousClock()
    let deadline = clock.now + stillTimeout
    var previous: Data?
    var matches = 1
    while clock.now < deadline {
      let frame = draw(window).cgImage?.dataProvider?.data as Data?
      if let frame, frame == previous {
        matches += 1
        if matches == stillFrames { return }
      } else {
        matches = 1
      }
      previous = frame
      try await Task.sleep(for: .milliseconds(100))
    }
    Issue.record(
      "\(name): the screen was still changing after \(stillTimeout), so the capture may be mid-animation. Freeze whatever loops (see `motionFrozen`) or drop `.whenStill`."
    )
  }

  func render(
    _ name: String, style: UIUserInterfaceStyle = .light, landscape: Bool = false, phoneHeight: CGFloat? = nil,
    settle: Duration = .seconds(1), capturing: Capturing = .afterSettle,
    changeThreshold: Double = SnapshotComparison.changeThreshold,
    check: (UIWindow) async throws -> Void = { _ in }, interact: ((UIWindow) -> Void)? = nil,
    @ViewBuilder _ content: () -> some View
  ) async throws {
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    // On an iPad host, render at its full screen (whisp runs full screen there)
    // into Snapshots/iPad, so iPad layouts can be reviewed beside the iPhone ones.
    let isPad = scene.traitCollection.userInterfaceIdiom == .pad
    let screen = scene.screen.bounds.size
    let padSize =
      landscape
      ? CGSize(width: max(screen.width, screen.height), height: min(screen.width, screen.height)) : screen
    let phone = CGSize(width: Self.phoneSize.width, height: phoneHeight ?? Self.phoneSize.height)
    window.frame = CGRect(origin: .zero, size: isPad ? padSize : phone)
    window.overrideUserInterfaceStyle = style
    // A bare hosting controller reports `.background`; screens here are on screen.
    // Ambient motion (rings, glows, sparks) holds still so renders are stable.
    window.rootViewController = UIHostingController(
      rootView: content().environment(\.scenePhase, .active).environment(\.motionFrozen, true))
    window.makeKeyAndVisible()
    defer {
      window.isHidden = true
      window.rootViewController = nil
    }
    try await Task.sleep(for: settle)
    // Something to open (a menu) before the capture, then let it land.
    if let interact {
      interact(window)
      if case .afterSettle = capturing { try await Task.sleep(for: .seconds(1.5)) }
    }
    if case .whenStill = capturing { try await Self.waitUntilStill(window, name: name) }
    try await check(window)

    let image = Self.draw(window)
    let data = try #require(image.pngData())
    #expect(data.count > 20_000, "\(name) rendered almost nothing")

    let tests = URL(filePath: #filePath).deletingLastPathComponent()
    let directory = tests.deletingLastPathComponent()
      .appending(path: isPad ? "Snapshots/iPad" : "Snapshots", directoryHint: .isDirectory)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    try data.write(to: directory.appending(path: "\(name).png"))

    try SnapshotComparison.verify(
      try #require(image.cgImage), named: name,
      references: tests.appending(path: "__Snapshots__/\(isPad ? "iPad" : "iPhone")", directoryHint: .isDirectory),
      failures: directory.appending(path: "Failures", directoryHint: .isDirectory), changeThreshold: changeThreshold)
  }
}

private final class LongHistoryCore: StubCore, @unchecked Sendable {
  override func cachedFriendHistory(friendId: String) -> FriendHistoryPage? {
    let now = Calendar.current.startOfDay(for: PreviewData.clock).addingTimeInterval(6 * 3600)
    let entries = (0..<40).map { i in
      FriendHistoryEntry(id: String(i), sentByMe: i.isMultiple(of: 2),
        sentAt: now.addingTimeInterval(-60 * Double(i)), openedAt: i == 0 ? nil : now)
    }
    return FriendHistoryPage(sent: 20, received: 20, entries: entries, nextCursor: nil)
  }
}

/// Every open finds the whisp already viewed.
private final class AlreadyViewedCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    throw CoreError.Server(operation: "open_whisp", status: 409, reason: "already viewed", failure: .alreadyViewed)
  }
}

/// Every open returns a landscape crop of a demo photo (a drawn sample
/// without demo media).
private final class LandscapePhotoCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    let data = try #require(await MainActor.run { SampleArtwork.photo(seed: 4) })
    let image = try #require(UIImage(data: data)?.cgImage)
    let height = image.width * 9 / 16
    let crop = try #require(
      image.cropping(to: CGRect(x: 0, y: (image.height - height) / 2, width: image.width, height: height)))
    let jpeg = try #require(UIImage(cgImage: crop).jpegData(compressionQuality: 0.9))
    let file = URL.temporaryDirectory.appending(path: "\(deliveryId)-landscape.jpg")
    try jpeg.write(to: file, options: .atomic)
    return OpenedWhisp(
      deliveryId: deliveryId, messageId: "m-\(deliveryId)", senderId: "u-maya", mediaKind: .photo,
      plaintextPath: file.path(percentEncoded: false), durationMs: nil, groupId: nil)
  }
}

/// Every username search finds `results`.
private final class DirectoryCore: StubCore, @unchecked Sendable {
  let results: [UserSearchResult]
  init(_ results: [UserSearchResult]) { self.results = results }
  override func searchUsers(query: String) async throws -> [UserSearchResult] { results }
  override func friendRequests() async throws -> [FriendRequest] { PreviewData.requests }
}

/// Every open fails as a dropped connection does.
private final class OfflineOpenCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    throw CoreError.Network(reason: "offline")
  }
}

/// Every network call fails as a dropped connection does.
private final class OfflineCore: StubCore, @unchecked Sendable {
  override func safetyStatus() async throws -> SafetyStatus { throw CoreError.Network(reason: "offline") }
  override func prepareDevice() async throws -> DeviceInfo { throw CoreError.Network(reason: "offline") }
}

/// A username search that doesn't come back while the render settles.
private final class SlowSearchCore: StubCore, @unchecked Sendable {
  override func searchUsers(query: String) async throws -> [UserSearchResult] {
    try await Task.sleep(for: .seconds(60))
    return []
  }
  override func friendRequests() async throws -> [FriendRequest] { [] }
}

/// Nobody is blocked.
private final class NoBlockedUsersCore: StubCore, @unchecked Sendable {
  override func blockedUsers() async throws -> [BlockedUser] { [] }
}

/// Opening fails as it does while the Expo import is still pending.
private final class PendingImportCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    throw CoreError.ProtocolFailure(operation: "encryption setup", reason: "pending import")
  }
}
