import CoreImage
import Foundation
import Synchronization
import SwiftUI
import Testing
import WhispCore

@testable import Whisp

/// Behavior the content contract (docs/native/content-contract.md) asks of
/// both apps.
@Suite @MainActor struct NeedsAttentionTests {
  private func item(_ id: String, _ status: OutboxStatus, to ids: [String] = ["u-omar"], group: String? = nil)
    -> OutboxItem
  {
    OutboxItem(jobId: id, mediaKind: .photo, recipientIds: ids, createdAt: .now, status: status, groupId: group)
  }

  @Test func pausedAndFailedSendsNeedAttentionInOutboxOrder() {
    let model = makeModel(StubCore())
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
      outbox: [
        item("j-sending", .sending(lastError: nil)),
        item("j-paused", .blocked(reason: "signed out", failure: .signedOut)),
        item("j-sent", .sent),
        item("j-failed", .failed(reason: "expired", failure: .expired), to: ["u-ava"]),
        item("j-update", .failed(reason: "keys", failure: .recipientUpdateRequired), to: ["u-lena"]),
      ])

    let cards = model.needsAttention
    #expect(cards.map(\.item.jobId) == ["j-paused", "j-failed", "j-update"])
    #expect(cards.map(\.action) == [.retry, .dismiss, .gotIt])
    #expect(cards.map(\.title) == ["To Omar Haddad", "To Ava Thompson", "To Lena Fischer"])
    #expect(cards[0].message == "Sign in again to finish sending this whisp.")
    #expect(cards[1].message == "This whisp expired before it could send. Take it again.")
    #expect(cards[2].message == "Lena Fischer needs to update whisp before they can get encrypted whisps.")
  }

  /// Paused waits on you, failed is red, needs-update is the friend's to fix
  /// (no ring, dimmed, the download badge), as in design.md's state table.
  @Test func eachCardWearsItsOwnRingAndNamesWhoItWasFor() {
    let model = makeModel(StubCore())
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()),
      outbox: [
        item("j-paused", .blocked(reason: "offline", failure: .offline)),
        item("j-failed", .failed(reason: "expired", failure: .expired), to: ["u-ava"]),
        item("j-update", .failed(reason: "keys", failure: .recipientUpdateRequired), to: ["u-lena"]),
      ])

    let cards = model.needsAttention
    #expect(
      cards.map(\.ring) == [
        RingState(ring: .paused, badge: .paused), RingState(ring: .failed, badge: .failed),
        RingState(ring: .none, badge: .needsUpdate, isDimmed: true),
      ])
    #expect(
      cards.map(\.actionLabel) == [
        "Retry sending to Omar Haddad", "Dismiss the whisp to Ava Thompson", "Got it, whisp to Lena Fischer",
      ])
  }

  @Test func aGroupCardNamesTheGroup() {
    let model = makeModel(StubCore())
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account),
      outbox: [item("j-g", .blocked(reason: "offline", failure: .offline), to: [], group: "g-climb")],
      groups: PreviewData.groups())
    #expect(model.needsAttention.map(\.title) == ["To Climbing crew"])
  }

  @Test func tapToRetryRetriesEveryPausedSend() async throws {
    let core = RecordingRetryCore()
    let sends = RecordedSends()
    let model = AppModel(
      core: core, sends: sends, camera: CameraModel(source: .sample), directories: nil,
      preferences: .ephemeral(onboarded: true))
    let paused = OutboxStatus.blocked(reason: "offline", failure: .offline)
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account),
      outbox: [
        item("j-a", paused), item("j-b", .sending(lastError: nil)), item("j-g", paused, to: [], group: "g-climb"),
        item("j-c", .failed(reason: "x", failure: .expired)),
      ])

    try await model.retryPausedSends()

    #expect(core.retried == ["j-a", "j-g"])
    #expect(sends.runs == [["j-a", "j-g"]])
  }
}

@Suite struct ContractCopyTests {
  @Test func needsUpdateSaysEncryptedWhisps() {
    #expect(FailureCopy.needsUpdate(["Noah"]) == "Noah needs to update whisp before they can get encrypted whisps.")
    #expect(
      FailureCopy.needsUpdate(["Noah", "Lena"])
        == "Noah and Lena need to update whisp before they can get encrypted whisps.")
  }

  @Test func friendsSubtitleCountsNewWhisps() {
    #expect(FriendsScreen.subtitle(unread: 0) == nil)
    #expect(FriendsScreen.subtitle(unread: 1) == "1 new whisp")
    #expect(FriendsScreen.subtitle(unread: 3) == "3 new whisps")
  }

  @Test func aPartialDeliveryNoticeSaysItWasDelivered() {
    var feedback = SendFeedback()
    let names: (String) -> String? = { ["u-noah": "Noah", "u-sam": "Sam"][$0] }
    func item(_ status: OutboxStatus, _ deliveries: [RecipientDelivery] = []) -> OutboxItem {
      OutboxItem(
        jobId: "j", mediaKind: .photo, recipientIds: ["u-sam", "u-noah"], createdAt: .now, status: status,
        recipients: deliveries)
    }
    _ = feedback.update([item(.sending(lastError: nil))], names: names)
    let notice = feedback.update(
      [item(.sent, [.init(userId: "u-sam", status: .delivered), .init(userId: "u-noah", status: .skipped)])],
      names: names)
    #expect(notice?.text == "Delivered. Noah needs to update whisp before they can get encrypted whisps.")
  }
}

/// Records `retrySend` calls.
final class RecordingRetryCore: StubCore, @unchecked Sendable {
  private let calls = Mutex<[String]>([])
  var retried: [String] { calls.withLock { $0 } }

  override func retrySend(jobId: String) async throws {
    calls.withLock { $0.append(jobId) }
  }
}

@MainActor
final class RecordedSends: SendScheduling {
  private(set) var runs: [[String]?] = []
  func runNow(jobIds: [String]?) { runs.append(jobIds) }
}

@Suite @MainActor struct SendRefusalTests {
  private func prompt(for status: SafetyStatus) async throws -> SendGate.Prompt? {
    let gate = SendGate(core: SafetyCore([.success(status)]))
    let result = Task { await gate.confirm() }
    try await waitUntil { gate.prompt != nil }
    let prompt = gate.prompt
    gate.cancel()
    _ = await result.value
    return prompt
  }

  @Test func anUnverifiedAccountIsOfferedSignInAgain() async throws {
    #expect(
      try await prompt(for: .unavailable)
        == .unavailable(
          title: "Couldn't verify your account", message: "Sign in again before sending. Nothing was sent.",
          recovery: .signInAgain))
  }

  @Test func aSuspendedAccountCanLearnMore() async throws {
    guard case .unavailable("Sharing is suspended", _, .learnMore)? = try await prompt(for: .suspended) else {
      Issue.record("expected the suspension prompt with Learn more")
      return
    }
  }
}

@Suite @MainActor struct ViewerContractTests {
  private let maya = Person(id: "u-maya", name: "Maya Chen", imageURL: nil)

  @Test func aRetryableFailureOffersTryAgainAndOpensAgain() async throws {
    let core = GatedOpenCore()
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya)), core: core)
    let first = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.fail("d-1")
    await first.value
    #expect(viewer.canRetry)

    let retrying = Task { await viewer.retry() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    #expect(viewer.phase == .opening)
    core.resolve("d-1")
    await retrying.value
    guard case .showing = viewer.phase else {
      Issue.record("expected the whisp after Try again, got \(viewer.phase)")
      return
    }
    await viewer.close()
  }

  @Test func aVideoOpenedBeforeItsRowKnowsTheKindShowsProgress() async throws {
    var item = PreviewData.inbox()[0]
    item.mediaKind = nil
    let core = GatedOpenCore()
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: item, sender: maya)), core: core)
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    #expect(!viewer.showsFuse)
    core.resolve("d-1")
    await opening.value
    #expect(viewer.showsFuse)
    await viewer.close()
  }

  @Test func anAlreadyOpenedWhispCannotBeRetried() async throws {
    let viewer = ViewerModel(
      request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: maya)), core: AlreadyOpenedCore())
    await viewer.open()
    #expect(
      viewer.phase
        == .failed(
          Problem(
            kind: .failure, title: "Already opened",
            message: "You already saw this whisp. Each whisp can be viewed once.")))
    #expect(!viewer.canRetry)
  }

  @Test func replyGoesOnlyWhereTheSenderCanReceive() throws {
    let direct = ViewerEntry(item: PreviewData.inbox()[0], sender: maya)
    #expect(direct.replyTarget(friendIds: ["u-maya"]) == .friends(["u-maya"]))
    #expect(direct.replyTarget(friendIds: []) == nil, "a stranger can't get whisps from you")
    let item = try #require(PreviewData.groupInbox()["g-climb"]?.first)
    let group = ViewerEntry(item: item, sender: maya)
    #expect(group.replyTarget(friendIds: []) == .group("g-climb"))
  }
}

private final class AlreadyOpenedCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    throw CoreError.Server(operation: "open_whisp", status: 409, reason: "viewed", failure: .alreadyViewed)
  }
}

@Suite @MainActor struct NotificationSettingsTests {
  @Test func aFailedLoadSaysSoAndTryAgainLoads() async {
    let core = PreferencesCore(loads: [.failure(.Network(reason: "offline")), .success(.init(messages: true, friendActivity: false))])
    let settings = NotificationSettingsModel(core: core)
    await settings.load()
    #expect(settings.preferences.problem?.title == "Couldn't load notification settings")

    await settings.load()
    #expect(settings.preferences == .loaded(NotificationPreferences(messages: true, friendActivity: false)))
  }

  @Test func aFailedWriteRevertsAndSaysSoInline() async {
    let core = PreferencesCore(
      loads: [.success(.init(messages: true, friendActivity: true))], write: .failure(.Network(reason: "offline")))
    let settings = NotificationSettingsModel(core: core)
    await settings.load()

    await settings.set(\.messages, to: false)

    #expect(settings.preferences == .loaded(NotificationPreferences(messages: true, friendActivity: true)))
    #expect(settings.writeError == "Couldn't save that change. Check your connection and try again. Anything queued is kept.")
  }
}

private final class PreferencesCore: StubCore, @unchecked Sendable {
  private let loads: Mutex<[Result<NotificationPreferences, CoreError>]>
  private let write: Result<Void, CoreError>

  init(loads: [Result<NotificationPreferences, CoreError>], write: Result<Void, CoreError> = .success(())) {
    self.loads = Mutex(loads)
    self.write = write
  }

  override func notificationPreferences() async throws -> NotificationPreferences {
    let next = loads.withLock { $0.isEmpty ? nil : $0.removeFirst() }
    guard let next else { throw stub("notification_preferences") }
    return try next.get()
  }

  override func setNotificationPreferences(preferences: NotificationPreferences) async throws {
    try write.get()
  }
}

@Suite @MainActor struct SettingsContractTests {
  @Test func theResetConfirmationCountsWhatIsLost() {
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 0) == "No unsent whisps will be lost. This can't be undone.")
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 1) == "1 unsent whisp will be deleted. This can't be undone.")
    #expect(EncryptionRecoveryScreen.confirmation(unsent: 3) == "3 unsent whisps will be deleted. This can't be undone.")
  }

  @Test func deletingTheAccountNeedsDELETETyped() {
    #expect(!AccountScreen.confirms(""))
    #expect(!AccountScreen.confirms("delete"))
    #expect(AccountScreen.confirms("DELETE"))
    #expect(AccountScreen.confirms(" DELETE "))
  }

  @Test func unblockingIsImmediateAndUndoBlocksAgain() async throws {
    let core = BlockingCore()
    let blocked = BlockedAccountsModel(core: core)
    await blocked.load()
    let user = BlockedUser(id: "u-spam", name: "Definitely Not Spam", imageUrl: nil)

    try await blocked.unblock(user)
    #expect(core.calls == ["unblock u-spam"])
    #expect(blocked.undo == .init(user: user))
    #expect(blocked.users.value?.isEmpty == true)

    try await blocked.undoUnblock()
    #expect(core.calls == ["unblock u-spam", "block u-spam"])
    #expect(blocked.undo == nil)
  }
}

private final class BlockingCore: StubCore, @unchecked Sendable {
  private let state = Mutex<(blocked: [BlockedUser], calls: [String])>(
    ([BlockedUser(id: "u-spam", name: "Definitely Not Spam", imageUrl: nil)], []))
  var calls: [String] { state.withLock { $0.calls } }

  override func blockedUsers() async throws -> [BlockedUser] { state.withLock { $0.blocked } }
  override func unblockUser(userId: String) async throws {
    state.withLock {
      $0.calls.append("unblock \(userId)")
      $0.blocked.removeAll { $0.id == userId }
    }
  }
  override func blockUser(userId: String) async throws {
    state.withLock {
      $0.calls.append("block \(userId)")
      $0.blocked.append(BlockedUser(id: userId, name: "Definitely Not Spam", imageUrl: nil))
    }
  }
}

@Suite @MainActor struct ProfileRefreshTests {
  @Test func tabVisitsKeepTheLoadedProfileUntilSignOut() async throws {
    let model = makeModel(PreviewCore(latency: .zero))
    await model.start()
    try await waitUntil { model.account != nil }
    let account = try #require(model.account)
    let first = model.profileForAccount(account)
    await first.load()
    let loaded = try #require(first.profile.value)
    let returning = model.profileForAccount(account)
    #expect(returning === first)
    #expect(returning.profile.value == loaded)
    try await model.signOut()
    try await waitUntil { model.account == nil }
    #expect(model.ownProfile == nil)
  }

  @Test func freshProfileNeedsNoRequestAndStaleProfileRefreshes() async {
    let core = ProfileCore()
    let profile = DiscordProfileModel(userId: "u-me", core: core)
    profile.seedIfNeeded(DiscordProfile(name: "Saved", username: nil, avatarUrl: nil, cosmetics: nil, needsRefresh: true))
    await profile.load()
    await profile.load()
    #expect(core.modes == [.ifStale])
    #expect(profile.profile.value?.name == "Alex Rivera")
  }

  @Test func lateSignInCannotReplaceARefreshedProfile() async throws {
    let profile = DiscordProfileModel(userId: "u-me", core: ProfileCore())
    try await profile.refresh()
    profile.seedIfNeeded(PreviewData.profile(for: "u-me", name: "Older"))
    #expect(profile.profile.value?.name == "Alex Rivera")
  }

  @Test func pullingProfileForcesARefreshFromDiscord() async throws {
    let core = ProfileCore()
    let profile = DiscordProfileModel(userId: "u-me", core: core)
    try await profile.refresh()
    #expect(core.modes == [.force])
    #expect(profile.profile.value?.name == "Alex Rivera")
  }

  @Test func aFailedRefreshSaysWhy() async {
    let core = ProfileCore(fails: true)
    let profile = DiscordProfileModel(userId: "u-me", core: core)
    await #expect(throws: Problem.self) { try await profile.refresh() }
  }
}

private final class ProfileCore: StubCore, @unchecked Sendable {
  private let recorded = Mutex<[ProfileRefresh]>([])
  let fails: Bool
  init(fails: Bool = false) { self.fails = fails }
  var modes: [ProfileRefresh] { recorded.withLock { $0 } }

  override func refreshDiscordProfile(userId: String, mode: ProfileRefresh) async throws -> DiscordProfile {
    recorded.withLock { $0.append(mode) }
    if fails { throw CoreError.Network(reason: "offline") }
    return await MainActor.run { PreviewData.profile(for: userId, name: "Alex Rivera") }
  }
}

@Suite struct AddFriendsContractTests {
  @Test func theFieldTakesAUsernameWithOrWithoutTheAt() {
    #expect(AddFriendsSheet.username(from: "  @maya ") == "maya")
    #expect(AddFriendsSheet.username(from: "maya") == "maya")
    #expect(AddFriendsSheet.username(from: "@") == "")
  }

  /// The code as the sheet draws it (dots, eyes, the flame) reads back as the
  /// exact link, as a scanner would read it.
  @MainActor @Test func yourCodeReadsBackAsYourFriendLink() throws {
    for link in try ["maya.chen_1", String(repeating: "a", count: 32)].map({ try #require(addFriendLink(username: $0)) }) {
      let code = try #require(FriendQR(link: link))
      let renderer = ImageRenderer(content: FriendQRCode(code: code).frame(width: 300, height: 300).background(.white))
      renderer.scale = 2
      let image = try #require(renderer.cgImage)
      let detector = try #require(CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: nil))
      #expect(detector.features(in: CIImage(cgImage: image)).compactMap { ($0 as? CIQRCodeFeature)?.messageString } == [link])
    }
  }

  /// A photo with a whisp code in it, as the camera saves one, reads as its username.
  @MainActor @Test func aPhotoOfAWhispCodeReadsAsItsUsername() async throws {
    let link = try #require(addFriendLink(username: "maya.chen"))
    let code = try #require(FriendQR(link: link))
    let renderer = ImageRenderer(
      content: FriendQRCode(code: code).frame(width: 300, height: 300).background(.white).padding(200).background(.gray))
    let image = try #require(renderer.uiImage?.jpegData(compressionQuality: 0.8))
    let url = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).jpeg")
    try image.write(to: url)
    defer { try? FileManager.default.removeItem(at: url) }
    let photo = try #require(await CaptureStore.decodeForDisplay(url))
    let pixels = try #require(photo.cgImage)
    #expect(await FriendCodeReader.username(in: pixels) == "maya.chen")
  }

  @Test func successSaysWhatHappened() {
    #expect(AddFriendsSheet.Outcome.requested("Bea Alvarez").text == "Friend request sent to Bea Alvarez")
    #expect(AddFriendsSheet.Outcome.accepted("Riley Brooks").text == "You and Riley Brooks are now friends")
  }
}

@Suite struct OnboardingContractTests {
  @Test func theStepCountCountsOnlyMissingPermissions() {
    #expect(OnboardingView.progress(of: .microphone, in: [.camera, .microphone, .notifications]) == "Step 2 of 3")
    #expect(OnboardingView.progress(of: .notifications, in: [.microphone, .notifications]) == "Step 2 of 2")
    #expect(OnboardingView.progress(of: .camera, in: [.camera]) == nil, "one step needs no count")
  }
}

@MainActor @Suite struct ViewfinderCodeTests {
  @Test func aWhispCodeInViewIsOfferedAndOtherCodesAreNot() async {
    let camera = CameraModel(source: .sample)
    await camera.start()
    camera.codeInView("https://example.com")
    #expect(camera.viewfinderCode == nil)
    camera.codeInView("whisp://add/maya.chen")
    #expect(camera.viewfinderCode == "maya.chen")
  }

  @Test func reviewingAPhotoIgnoresCodesInView() async {
    let camera = CameraModel(source: .sample)
    await camera.start()
    camera.present(PreviewData.capture)
    camera.codeInView("whisp://add/maya.chen")
    #expect(camera.viewfinderCode == nil)
  }

  @Test func aCodeIsForgottenOnceItLeavesTheView() async throws {
    let camera = CameraModel(source: .sample)
    await camera.start()
    camera.codeInView("whisp://add/maya.chen")
    try await Task.sleep(for: .milliseconds(2200))
    #expect(camera.viewfinderCode == nil)
  }
}

@Suite struct CameraZoomTests {
  @Test func anUltraWideLensAddsTheHalfStop() {
    #expect(CameraModel.zoomStops(minZoom: 0.5) == [0.5, 1, 2])
    #expect(CameraModel.zoomStops(minZoom: 1) == [1, 2])
  }

  @Test func theActiveStopIsTheLastOneReached() {
    let stops: [CGFloat] = [0.5, 1, 2]
    #expect(CameraModel.activeStop(for: 0.7, in: stops) == 0.5)
    #expect(CameraModel.activeStop(for: 1, in: stops) == 1)
    #expect(CameraModel.activeStop(for: 1.6, in: stops) == 1)
    #expect(CameraModel.activeStop(for: 4, in: stops) == 2)
  }
}

@Suite struct SendSheetContractOrderTests {
  @Test func latestExchangeFirstNeedsUpdateLastThenName() {
    let now = Date(timeIntervalSince1970: 1_000_000)
    let friends = [
      Friend(id: "a", name: "Ava", imageUrl: nil, streak: 0),
      Friend(id: "l", name: "Lena", imageUrl: nil, streak: 0, encryptionReady: false),
      Friend(
        id: "m", name: "Maya", imageUrl: nil, streak: 0,
        activity: .received(mediaKind: .photo, at: now.addingTimeInterval(-60), unread: true)),
      Friend(id: "j", name: "Jordan", imageUrl: nil, streak: 0, activity: .sent(mediaKind: .photo, at: now, opened: true)),
      Friend(id: "b", name: "Bea", imageUrl: nil, streak: 0),
    ]
    #expect(SendSheet.friendOrder(friends).map(\.id) == ["j", "m", "a", "b", "l"])
  }
}

@Suite struct GroupContractTests {
  @Test func membersListYouThenTheCreatorThenByName() {
    let members = [
      GroupMember(id: "u-theo", name: "Theo Park", imageUrl: nil, discordId: nil),
      GroupMember(id: "u-noah", name: "Noah Kim", imageUrl: nil, discordId: nil),
      GroupMember(id: "u-me", name: "Alex Rivera", imageUrl: nil, discordId: nil),
      GroupMember(id: "u-ava", name: "Ava Thompson", imageUrl: nil, discordId: nil),
    ]
    #expect(GroupSettingsScreen.ordered(members, me: "u-me", creator: "u-noah").map(\.id) == ["u-me", "u-noah", "u-ava", "u-theo"])
  }

  @Test func addMembersButtonCountsFriends() {
    #expect(AddMembersScreen.addTitle(1) == "Add 1 friend")
    #expect(AddMembersScreen.addTitle(3) == "Add 3 friends")
  }
}
