import AuthenticationServices
import Foundation
import Observation
import os
import SwiftUI
import UIKit
import UserNotifications
import WhispCore

/// Owns the core for the UI: mirrors its observable channels (session, inbox,
/// outbox, friends, requests, groups, counts) into observable state and runs
/// the lifecycle in core-contract.md. Feature screens call the core through
/// this model or their own small view models.
@Observable @MainActor
final class AppModel {
  let core: any WhispCoreProtocol
  let sends: any SendScheduling
  let camera: CameraModel
  let router = Router()
  let sendGate: SendGate
  let preferences: AppPreferences
  /// Nil in previews and the demo runtime.
  let settings: BuildSettings?

  private(set) var session: SessionState {
    didSet { invalidateWaitingCache() }
  }
  /// Shared across tab visits. Sign-in reads this profile for the personal accent.
  private(set) var ownProfile: DiscordProfileModel?
  /// Why the session could not be restored (locked Keychain, unreadable record).
  private(set) var startupProblem: Problem?
  /// Server-driven minimum build requirement; `.supported` until proven otherwise.
  private(set) var updatePolicy: AppUpdatePolicy = .supported
  private(set) var isCheckingUpdate = false
  private(set) var friends: Loadable<[Friend]> = .loading {
    didSet {
      rebuildFriendIndex()
      // Every face's photo is in memory before a sheet or row shows it.
      AvatarImages.shared.prefetch((friends.value ?? []).compactMap { $0.imageUrl.flatMap(URL.init(string:)) })
    }
  }
  private(set) var inbox: [InboxItem] = [] {
    didSet {
      invalidateWaitingCache()
      invalidateFriendsListCaches()
    }
  }
  private(set) var inboxProblem: Problem?
  private(set) var outbox: [OutboxItem] = [] {
    didSet {
      updateOutboxFlags()
      cachedNeedsAttention = nil
    }
  }
  /// A send that just paused, failed, or skipped friends, announced once.
  var sendNotice: Toast?
  private(set) var requests: [FriendRequest] = []
  private(set) var replays: [String: ReplayableFriend] = [:]
  private(set) var groups: [GroupSummary] = [] {
    didSet {
      rebuildGroupIndex()
      cachedRailEntries = nil
      cachedNeedsAttention = nil
      AvatarImages.shared.prefetch(groups.flatMap(\.memberAvatars).compactMap { $0.imageUrl.flatMap(URL.init(string:)) })
    }
  }
  private var friendsById: [String: Friend] = [:]
  private var groupsById: [String: GroupSummary] = [:]
  private(set) var activeSendsCount: Int = 0
  private(set) var hasPausedSends: Bool = false
  @ObservationIgnored private var cachedWaitingPeople: [Person]?
  @ObservationIgnored private var cachedWaitingNames: String?
  @ObservationIgnored private var cachedFriendRows: FriendRows?
  @ObservationIgnored private var cachedRailEntries: [RailEntry]?
  @ObservationIgnored private var cachedNeedsAttention: [StalledSend]?
  private(set) var counts = InboxCounts(directUnread: 0, groupUnread: 0, friendRequests: 0)
  private(set) var isSigningIn = false
  /// False until permissions and terms were offered once on this install.
  private(set) var onboardingComplete: Bool
  var signInProblem: Problem?
  /// What the Expo import has to tell the person (see `MigrationNotice`).
  private(set) var migrationNotices: [MigrationNotice] = []

  @ObservationIgnored private let directories: AppDirectories?
  @ObservationIgnored private var sessionObserver: Task<Void, Never>?
  @ObservationIgnored private var accountObservers: [Task<Void, Never>] = []
  @ObservationIgnored private var started = false
  /// The core's foreground polling (`startLiveUpdates`), held while the app
  /// is in the foreground so whisps and requests appear without push.
  @ObservationIgnored private var liveUpdates: LiveUpdates = .stopped
  @ObservationIgnored private var sendFeedback = SendFeedback()
  /// Removes delivered jobs; only the running app has one, so previews keep
  /// their sample outbox.
  @ObservationIgnored private let janitor: SentJobJanitor?
  @ObservationIgnored private var notificationTask: Task<Void, Never>?
  @ObservationIgnored private var notificationActive = true
  /// The username of a friend link opened while signed out or launching;
  /// shown once signed in.
  @ObservationIgnored private var pendingFriendLink: String?
  /// Called after sign-in and every activation, to register for pushes.
  @ObservationIgnored var onActive: (@MainActor () -> Void)?
  /// Called with the unread total whenever counts change (app icon badge).
  @ObservationIgnored var onCountsChanged: (@MainActor (Int) -> Void)?
  /// Runs once before the session is first restored: the Expo data import.
  /// Returns its outcome, or nil when it could not run.
  @ObservationIgnored var beforeRestore: (@MainActor () async -> LegacyImportOutcome?)?

  init(
    core: any WhispCoreProtocol, sends: any SendScheduling, camera: CameraModel, directories: AppDirectories?,
    preferences: AppPreferences, settings: BuildSettings? = nil, janitor: SentJobJanitor? = nil
  ) {
    self.core = core
    self.janitor = janitor
    self.sends = sends
    self.camera = camera
    self.directories = directories
    self.preferences = preferences
    self.settings = settings
    sendGate = SendGate(core: core)
    onboardingComplete = preferences.onboardingComplete
    session = core.sessionState()
  }

  var account: Account? {
    if case .signedIn(let account) = session { account } else { nil }
  }

  var autoSaveSent: Bool {
    get {
      access(keyPath: \.autoSaveSent)
      return account.flatMap { preferences[autoSaveFor: $0.id] } ?? false
    }
    set {
      guard let account else { return }
      withMutation(keyPath: \.autoSaveSent) {
        preferences[autoSaveFor: account.id] = newValue
      }
    }
  }

  func consumeAutoSavePrompt() -> Bool {
    guard let account, preferences[autoSaveFor: account.id] == nil else { return false }
    // Swiping the prompt away or following Settings also counts as declining.
    autoSaveSent = false
    return true
  }

  var hasSeenReplayPrompt: Bool {
    account.map { preferences[seenReplayPromptFor: $0.id] } ?? true
  }

  func markReplayPromptSeen() {
    guard let account else { return }
    preferences[seenReplayPromptFor: account.id] = true
  }

  /// Unread direct and group whisps, for the tab badge.
  var unreadCount: Int { Int(counts.directUnread + counts.groupUnread) }

  // MARK: Lifecycle

  /// Foreground start: observe the core, purge crash leftovers, restore the session.
  func start() async {
    guard !started else { return }
    started = true
    observe()
    // Sweep crash leftovers during migration, before a restored session can create captures.
    async let versionCheck: Void = checkAppVersion()
    async let live: Void = resumeLiveUpdates()
    let dirs = directories
    let coreRef = core
    async let prepDirs: Void = Task.detached(priority: .userInitiated) {
      if let dirs {
        do { try dirs.prepare() } catch {
          Observability.recordLater(error, during: "prepare app directories")
          Logger.app.error("Preparing app directories failed: \(error.localizedDescription, privacy: .private)")
        }
      }
    }.value
    async let cleanup: Void = Task.detached(priority: .userInitiated) {
      CaptureStore.purge()
      do { try coreRef.purgePlaintext() } catch {
        Logger.app.error("Purging leftover plaintext failed: \(error.localizedDescription, privacy: .private)")
        await MainActor.run { Observability.record(error, during: "purge plaintext") }
      }
    }.value
    if let beforeRestore, let outcome = await beforeRestore() { showMigrationOutcome(outcome) }
    _ = await (prepDirs, cleanup)
    await restoreSession()
    await live
    await versionCheck
    #if DEBUG
      await signInFromLaunchArgument()
    #endif
  }

  /// Every later foreground activation. Also sweeps plaintext a viewer could
  /// not delete because the app was suspended mid-release.
  func activate() async {
    guard started else { return }
    async let versionCheck: Void = checkAppVersion()
    async let live: Void = resumeLiveUpdates()
    let coreRef = core
    async let purge: Void = Task.detached(priority: .userInitiated) {
      do { try coreRef.purgePlaintext() } catch {
        Logger.app.error("Purging leftover plaintext failed: \(error.localizedDescription, privacy: .private)")
        await MainActor.run { Observability.record(error, during: "purge plaintext") }
      }
    }.value
    guard account != nil else {
      _ = await (versionCheck, live, purge)
      return
    }
    sends.runNow(jobIds: nil)
    onActive?()
    async let device: Void = prepareDevice()
    async let lists: Void = refresh()
    _ = await (versionCheck, live, purge, device, lists)
  }

  /// Checks whether this build is still supported by the server. Offline and
  /// transient network errors leave the current policy unchanged.
  func checkAppVersion() async {
    guard !isCheckingUpdate else { return }
    isCheckingUpdate = true
    defer { isCheckingUpdate = false }
    do {
      updatePolicy = try await core.checkAppVersion()
    } catch {
      Logger.app.notice("Checking app version failed: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// The app left the foreground: stop polling until the next activation.
  func deactivate() {
    notificationActive = false
    cancelNotification()
    if case .running(let subscription) = liveUpdates { subscription.cancel() }
    liveUpdates = .stopped
  }

  private func resumeLiveUpdates() async {
    guard case .stopped = liveUpdates else { return }
    liveUpdates = .starting
    let subscription = await core.startLiveUpdates()
    // Backgrounded while starting: `deactivate` already moved on.
    guard case .starting = liveUpdates else {
      subscription.cancel()
      return
    }
    liveUpdates = .running(subscription)
  }

  /// Retries while the Keychain is locked: after the unlock notification, or
  /// with a short backoff when iOS already reports protected data as
  /// available but the Keychain still refuses. Stops when cancelled.
  func restoreSession() async {
    var backoff: [Duration] = [.seconds(1), .seconds(2), .seconds(5)]
    while !Task.isCancelled {
      do {
        _ = try await core.restoreSession()
        startupProblem = nil
        return
      } catch CoreError.ProtectedDataUnavailable {
        startupProblem = Problem(CoreError.ProtectedDataUnavailable)
        if UIApplication.shared.isProtectedDataAvailable {
          let delay = backoff.count > 1 ? backoff.removeFirst() : backoff[0]
          do { try await Task.sleep(for: delay) } catch { return }
        } else {
          await waitForProtectedData()
        }
      } catch {
        cancelNotification()
        startupProblem = Problem(error, during: "restore session")
        return
      }
    }
  }

  private func observe() {
    let core = core
    sessionObserver = Task { [weak self] in
      for await state in core.sessionUpdates() { self?.apply(state) }
    }
    if account != nil { observeAccount() }
  }

  /// Subscribe after the session is applied. Each channel replays its last
  /// snapshot, even when restore delivered the lists before the session task ran.
  private func observeAccount() {
    let core = core
    accountObservers = [
      Task { [weak self] in
        for await items in core.inboxUpdates() {
          guard let self, !Task.isCancelled else { return }
          inbox = items.sorted { $0.receivedAt < $1.receivedAt }
        }
      },
      Task { [weak self] in
        for await items in core.outboxUpdates() where !Task.isCancelled { self?.apply(items) }
      },
      Task { [weak self] in
        for await rows in core.friendsUpdates() {
          guard let self, !Task.isCancelled else { return }
          friends = .loaded(rows)
        }
      },
      Task { [weak self] in
        for await requests in core.friendRequestUpdates() where !Task.isCancelled { self?.requests = requests }
      },
      Task { [weak self] in
        for await groups in core.groupsUpdates() where !Task.isCancelled { self?.groups = groups }
      },
      Task { [weak self] in
        for await counts in core.inboxCountUpdates() {
          guard let self, !Task.isCancelled else { return }
          self.counts = counts
          onCountsChanged?(unreadCount)
        }
      },
      Task { [weak self] in
        for await items in core.replaysUpdates() {
          guard let self, !Task.isCancelled else { return }
          self.replays = Dictionary(uniqueKeysWithValues: items.map { ($0.senderId, $0) })
        }
      },
    ]
  }

  private func apply(_ items: [OutboxItem]) {
    outbox = items.sorted { $0.createdAt > $1.createdAt }
    if let notice = sendFeedback.update(items, names: knownName(for:)) { sendNotice = notice }
    janitor?.update(items)
  }

  private func apply(_ state: SessionState) {
    let wasSignedIn = account != nil
    let previousId = account?.id
    session = state
    // Your own color: at sign-in, and again when the account changes (a new avatar).
    if case .signedIn(let account) = state {
      let core = core
      Task { [weak self] in
        guard self?.account == account,
          let saved = await PersonalSignal.shared.signedIn(account, core: core),
          let self, self.account == account else { return }
        profileForAccount(account).seedIfNeeded(saved)
      }
    } else if case .signedOut = state {
      PersonalSignal.shared.signedOut()
    }
    switch state {
    case .signedIn(let account) where !wasSignedIn || account.id != previousId:
      startupProblem = nil
      migrationNotices.removeAll { $0 == .signInAgain }
      if wasSignedIn { clearAccountState() }
      observeAccount()
      Task { await didSignIn() }
      resumeNotification()
      if let username = pendingFriendLink {
        pendingFriendLink = nil
        showFriendLink(username)
      }
    case .signedOut:
      clearAccountState()
    default:
      break
    }
  }

  func profileForAccount(_ account: Account) -> DiscordProfileModel {
    if let ownProfile, ownProfile.userId == account.id { return ownProfile }
    let profile = DiscordProfileModel(userId: account.id, core: core) { loaded in
      await PersonalSignal.shared.offer(userId: account.id, profile: loaded)
    }
    ownProfile = profile
    return profile
  }

  /// The next account must not inherit this one's capture, screens, or lists.
  private func clearAccountState() {
    cancelNotification()
    accountObservers.forEach { $0.cancel() }
    accountObservers.removeAll()
    counts = InboxCounts(directUnread: 0, groupUnread: 0, friendRequests: 0)
    onCountsChanged?(0)
    outbox = []
    sendFeedback = SendFeedback()
    ProfileIconCache.shared.clear()
    ownProfile = nil
    friends = .loading
    inbox = []
    inboxProblem = nil
    requests = []
    replays = [:]
    groups = []
    camera.discard()
    router.reset()
    sendGate.cancel()
    sendNotice = nil
    AvatarImages.shared.removeAll()
  }

  private func didSignIn() async {
    onActive?()
    // Load outbox locally before prepareDevice uses the network, while list refreshes start immediately.
    async let device: Void = loadOutboxAndPrepareDevice()
    async let lists: Void = refresh()
    _ = await (device, lists)
  }

  private func loadOutboxAndPrepareDevice() async {
    do {
      _ = try await core.outbox()
    } catch {
      Logger.app.notice("Loading the outbox failed: \(error.localizedDescription, privacy: .private)")
      Observability.record(error, during: "load outbox")
    }
    await prepareDevice()
    sends.runNow(jobIds: nil)
  }

  private func prepareDevice() async {
    do {
      _ = try await core.prepareDevice()
    } catch {
      // Sends and opens surface their own errors; this keeps keys topped up.
      Logger.app.notice("Preparing the device failed: \(error.localizedDescription, privacy: .private)")
      Observability.record(error, during: "prepare device")
    }
    do {
      // Recipients' new devices get the keys of whisps they haven't opened.
      _ = try await core.reshareSentKeys()
    } catch {
      Logger.app.notice("Resharing sent keys failed: \(error.localizedDescription, privacy: .private)")
      Observability.record(error, during: "reshare sent keys")
    }
  }

  private func waitForProtectedData() async {
    guard !UIApplication.shared.isProtectedDataAvailable else { return }
    let notifications = NotificationCenter.default.notifications(
      named: UIApplication.protectedDataDidBecomeAvailableNotification)
    for await _ in notifications.map({ _ in () }) { return }
  }

  // MARK: Auth

  /// Runs the Discord OAuth flow. `authenticate` presents the web session and
  /// returns the callback URL.
  func signIn(authenticate: (_ url: URL, _ callbackScheme: String) async throws -> URL) async {
    guard !isSigningIn else { return }
    signInProblem = nil
    isSigningIn = true
    defer { isSigningIn = false }
    do {
      let request = try await core.beginSignIn(provider: .discord)
      guard let url = URL(string: request.authorizeUrl) else {
        throw Problem(kind: .failure, title: "Sign-in didn't start", message: "whisp received an invalid sign-in address. Try again.")
      }
      let callback = try await authenticate(url, request.callbackScheme)
      _ = try await core.completeSignIn(callbackUrl: callback.absoluteString)
    } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
      return
    } catch {
      signInProblem = Problem(error, during: "sign in")
    }
  }

  func signOut() async throws(Problem) {
    cancelNotification()
    do {
      try await core.signOut()
    } catch {
      throw Problem(error, during: "sign out")
    }
  }

  /// Deletes the account on the server; the core wipes this install's data
  /// for it only after the server confirms, then signs out.
  func deleteAccount() async throws(Problem) {
    do {
      try await core.deleteAccount()
    } catch {
      throw Problem(error, during: "delete account")
    }
  }

  // MARK: Expo import

  /// Notices for the sign-in screen.
  var signedOutNotices: [MigrationNotice] {
    migrationNotices.filter { $0 == .signInAgain || $0 == .restartToFinish }
  }

  /// Notices for the signed-in account's friends list.
  var signedInNotices: [MigrationNotice] {
    migrationNotices.filter { notice in
      switch notice {
      case .restartToFinish: true
      case .olderWhispsLocked(let userId): userId == account?.id
      case .signInAgain: false
      }
    }
  }

  func dismiss(_ notice: MigrationNotice) {
    migrationNotices.removeAll { $0 == notice }
  }

  private func showMigrationOutcome(_ outcome: LegacyImportOutcome) {
    migrationNotices = MigrationNotice.notices(for: outcome)
    // Someone who finished onboarding in the Expo app is not asked again.
    // Every outcome with a report counts, so a crash before this runs on the
    // import launch is caught up on the next one.
    let report: LegacyImportReport? =
      switch outcome {
      case .imported(let report), .verified(let report, _): report
      case .finished(let report): report
      case .nothingToImport, .locked, .failed: nil
      }
    if report?.onboardingComplete == true, !onboardingComplete { completeOnboarding() }
    if case .finished = outcome { preferences.legacyMigrationDone = true }
  }

  func completeOnboarding() {
    preferences.onboardingComplete = true
    onboardingComplete = true
    resumeNotification()
  }

  // MARK: Refresh

  func refreshFriends() async {
    do {
      friends = .loaded(try await core.friends())
    } catch {
      // A shown failure is recorded by `Problem`.
      if friends.value == nil { friends = .failed(Problem(error)) } else { Observability.record(error, during: "load friends") }
      Logger.app.notice("Loading friends failed: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// The core publishes the result; the inbox listener is the only writer of
  /// `inbox`, so a slow refresh can't overwrite a newer snapshot. Refreshing
  /// the inbox also republishes friend rows.
  func refreshInbox() async {
    do {
      _ = try await core.refreshInbox()
      inboxProblem = nil
    } catch {
      var problem = Problem(error)
      #if DEBUG
        if problem == .inboxUnavailable, settings?.apiBaseURL.hasSuffix(".vercel.app") == true {
          problem.message = "This preview may have ended. Try again or switch to a newer whisp dev build."
        }
      #endif
      inboxProblem = problem
      if friends.value == nil { await refreshFriends() }
    }
  }

  func refreshRequests() async {
    do { _ = try await core.friendRequests() } catch {
      Logger.app.notice("Loading friend requests failed: \(error.localizedDescription, privacy: .private)")
      Observability.record(error, during: "load friend requests")
    }
  }

  func refreshGroups() async {
    do { _ = try await core.groups() } catch {
      Logger.app.notice("Loading groups failed: \(error.localizedDescription, privacy: .private)")
      Observability.record(error, during: "load groups")
    }
  }

  func refresh() async {
    async let inbox: Void = refreshInbox()
    async let requests: Void = refreshRequests()
    async let groups: Void = refreshGroups()
    _ = await (inbox, requests, groups)
  }

  // MARK: Viewing

  /// Opens every unread direct whisp from `senderId`, oldest first, zooming
  /// out of the avatar registered as `source` when there is one.
  func openWhisps(from senderId: String, source: String? = nil) {
    let sender = person(for: senderId)
    let entries = inbox.filter { $0.senderId == senderId && $0.groupId == nil }.map { ViewerEntry(item: $0, sender: sender) }
    if let request = ViewerRequest(entries: entries) { router.view(request, from: source) }
  }

  func armReplay(for friendId: String) {
    _ = try? core.armReplay(senderId: friendId)
  }

  /// Opens a friend's armed 2-minute replay batch via `core.openReplay`.
  func openReplay(from friend: Friend, replayable: ReplayableFriend, source: String? = nil) {
    let sender = person(for: friend.id)
    let count = max(1, Int(replayable.count))
    let entries = (0..<count).map { index in
      ViewerEntry(
        item: InboxItem(
          deliveryId: "replay-\(friend.id)-\(index)",
          messageId: "replay-\(friend.id)-\(index)",
          senderId: friend.id,
          senderName: friend.name,
          receivedAt: replayable.openedAt,
          mediaKind: replayable.mediaKind,
          groupId: nil
        ),
        sender: sender
      )
    }
    if let request = ViewerRequest(entries: entries, replaySenderId: friend.id) {
      router.view(request, from: source)
    }
  }

  /// Opens every unread whisp, direct and from groups, oldest first (the
  /// camera's hearth pill, whose count matches the Friends badge). A group
  /// whose whisps can't be listed right now is left for its own screen;
  /// everything else still opens.
  func openAllWhisps(source: String? = nil) async {
    let generation = router.notificationGeneration
    var entries = inbox.filter { $0.groupId == nil }.map { ViewerEntry(item: $0, sender: person(for: $0.senderId)) }
    for group in groups where group.unreadCount > 0 {
      do {
        entries += try await core.groupInbox(groupId: group.id).map { item in
          let known = person(for: item.senderId)
          guard known.isUnknown, let name = item.senderName else { return ViewerEntry(item: item, sender: known) }
          return ViewerEntry(item: item, sender: Person(id: item.senderId, name: name, imageURL: nil))
        }
      } catch {
        Logger.app.error(
          "Listing group \(group.id, privacy: .private) for the hearth pill failed: \(error.localizedDescription, privacy: .private)")
        Observability.recordLater(error, during: "list group inbox for the hearth pill")
      }
    }
    guard generation == router.notificationGeneration, router.opening == nil else { return }
    entries.sort { $0.item.receivedAt < $1.item.receivedAt }
    if let request = ViewerRequest(entries: entries) {
      router.view(request, from: source)
    } else {
      router.tab = .friends
    }
  }

  private func rebuildFriendIndex() {
    let list = friends.value ?? []
    var map: [String: Friend] = [:]
    map.reserveCapacity(list.count)
    for friend in list { map[friend.id] = friend }
    friendsById = map
    invalidateWaitingCache()
    invalidateFriendsListCaches()
    cachedNeedsAttention = nil
  }

  private func rebuildGroupIndex() {
    var map: [String: GroupSummary] = [:]
    map.reserveCapacity(groups.count)
    for group in groups { map[group.id] = group }
    groupsById = map
    invalidateWaitingCache()
  }

  private func updateOutboxFlags() {
    var active = 0
    var paused = false
    for item in outbox {
      switch item.status {
      case .sending: active += 1
      case .blocked: paused = true
      default: break
      }
    }
    activeSendsCount = active
    hasPausedSends = paused
  }

  private func invalidateFriendsListCaches() {
    cachedFriendRows = nil
    cachedRailEntries = nil
  }

  /// Memoized sorted friend rows for `FriendsScreen`, rebuilt only when `friends` or `inbox` change.
  var friendRows: FriendRows {
    access(keyPath: \.friends)
    access(keyPath: \.inbox)
    if let cachedFriendRows { return cachedFriendRows }
    let built = FriendRows(friends: friends.value ?? [], inbox: inbox)
    cachedFriendRows = built
    return built
  }

  /// Memoized New rail entries built in a single O(F + I + G) pass instead of per-row inbox scans.
  var railEntries: [RailEntry] {
    access(keyPath: \.friends)
    access(keyPath: \.inbox)
    access(keyPath: \.groups)
    if let cachedRailEntries { return cachedRailEntries }
    var entries: [RailEntry] = []
    entries.reserveCapacity(min(inbox.count, 32) + groups.count)
    for row in friendRows.rows {
      guard let summary = row.direct else { continue }
      entries.append(
        RailEntry(
          id: row.id, name: row.friend.name, count: summary.count,
          kind: summary.newest.mediaKind ?? FriendStatus(row.friend).mediaKind,
          at: summary.newest.receivedAt,
          target: .person(Person(row.friend))))
    }
    for group in groups where group.unreadCount > 0 {
      entries.append(
        RailEntry(
          id: group.id, name: group.name, count: Int(group.unreadCount), kind: .photo,
          at: group.lastMessageAt ?? .distantPast,
          target: .group(group.memberAvatars.map(person(for:)))))
    }
    entries.sort { $0.at > $1.at }
    cachedRailEntries = entries
    return entries
  }

  /// Cached `needsAttention` accessor backing `AppModel.needsAttention` in `NeedsAttention.swift`.
  func cachedStalledSends(_ compute: () -> [StalledSend]) -> [StalledSend] {
    access(keyPath: \.outbox)
    access(keyPath: \.friends)
    access(keyPath: \.groups)
    if let cachedNeedsAttention { return cachedNeedsAttention }
    let built = compute()
    cachedNeedsAttention = built
    return built
  }

  // A cached read still needs to subscribe the view to subsequent list changes.
  private func observeWaitingInputs() {
    access(keyPath: \.session)
    access(keyPath: \.friends)
    access(keyPath: \.groups)
    access(keyPath: \.inbox)
  }

  private func invalidateWaitingCache() {
    cachedWaitingPeople = nil
    cachedWaitingNames = nil
  }

  /// Who's waiting, newest first: people with direct whisps, then groups.
  var waitingPeople: [Person] {
    observeWaitingInputs()
    if let cachedWaitingPeople { return cachedWaitingPeople }
    var latestBySender: [String: (receivedAt: Date, senderName: String?)] = [:]
    for item in inbox where item.groupId == nil {
      if let existing = latestBySender[item.senderId] {
        if item.receivedAt > existing.receivedAt {
          latestBySender[item.senderId] = (item.receivedAt, item.senderName ?? existing.senderName)
        }
      } else {
        latestBySender[item.senderId] = (item.receivedAt, item.senderName)
      }
    }
    let senders = latestBySender
      .sorted { $0.value.receivedAt > $1.value.receivedAt }
      .map { senderId, info -> Person in
        if let account, account.id == senderId {
          return Person(id: account.id, name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:)))
        }
        if let friend = friendsById[senderId] { return Person(friend) }
        if let name = info.senderName { return Person(id: senderId, name: name, imageURL: nil) }
        return Person(id: senderId, name: "Someone", imageURL: nil, isUnknown: true)
      }
    let unreadGroups = groups.filter { $0.unreadCount > 0 }
      .sorted { ($0.lastMessageAt ?? .distantPast) > ($1.lastMessageAt ?? .distantPast) }
      .map { Person(id: $0.id, name: $0.name, imageURL: nil) }
    let result = senders + unreadGroups
    cachedWaitingPeople = result
    return result
  }

  /// Up to three faces of who's waiting (the camera's hearth pill, iPad's
  /// empty detail).
  var waitingFaces: [Person] { Array(waitingPeople.prefix(3)) }

  /// "maya, theo and sam", or "maya, theo and 3 others": a person's first
  /// name, a group's whole name.
  var waitingNames: String {
    observeWaitingInputs()
    if let cachedWaitingNames { return cachedWaitingNames }
    let names = waitingPeople.map { person in groupsById[person.id] != nil ? person.name : person.firstName }
    let result: String
    if names.count > 3 {
      result = "\(names[0]), \(names[1]) and \(names.count - 2) others"
    } else {
      result = RecipientSummary.list(names)
    }
    cachedWaitingNames = result
    return result
  }

  /// Tapping a friend: open their unread whisps, or reply with the camera.
  func select(_ friend: Friend, source: String? = nil) {
    if inbox.contains(where: { $0.senderId == friend.id && $0.groupId == nil }) {
      openWhisps(from: friend.id, source: source)
    } else {
      router.compose(to: .friends([friend.id]))
    }
  }

  func person(for userId: String, fallbackName: String? = nil) -> Person {
    if let account, account.id == userId {
      return Person(id: account.id, name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:)))
    }
    if let friend = friendsById[userId] { return Person(friend) }
    guard let name = inbox.first(where: { $0.senderId == userId })?.senderName ?? fallbackName else {
      return Person(id: userId, name: "Someone", imageURL: nil, isUnknown: true)
    }
    return Person(id: userId, name: name, imageURL: nil)
  }

  /// Display name for a friend ID, for outbox rows.
  func name(for friendId: String) -> String {
    knownName(for: friendId) ?? "a friend"
  }

  /// A friend's name, or nil when they are not in the friends list.
  func knownName(for friendId: String) -> String? {
    friendsById[friendId]?.name
  }

  func groupName(for groupId: String) -> String {
    groupsById[groupId]?.name ?? "a group"
  }

  /// First names for compact labels: "Maya", "Maya and Theo", "Maya and 2
  /// others", or the group's name.
  func shortSummary(of target: SendTarget) -> String {
    switch target {
    case .friends(let ids): RecipientSummary.text(ids.map { person(for: $0).firstName })
    case .group(let id): groupName(for: id)
    }
  }

  /// "Maya", "Climbing crew", "Maya and 2 others".
  func summary(of target: SendTarget) -> String {
    switch target {
    case .friends(let ids): RecipientSummary.text(ids.map(name(for:)))
    case .group(let id): groupName(for: id)
    }
  }

  // MARK: Push routing

  /// Keep the tap in memory through cold start. A replacement, even for the same sender,
  /// gets a fresh identity so late network results cannot navigate.
  @discardableResult
  func open(_ target: NotificationTarget) -> Task<Void, Never>? {
    cancelNotification()
    if case .updateRequired = target {
      return Task { await checkAppVersion() }
    }
    guard session != .signedOut else { return nil }
    pendingFriendLink = nil
    router.notificationGeneration += 1
    router.opening = NotificationOpening(target)
    return resumeNotification()
  }

  func cancelNotification() {
    notificationTask?.cancel()
    notificationTask = nil
    router.cancelNotification()
  }

  /// A tap can arrive before the scene becomes active. Never present a viewer
  /// behind Notification Center or after the app has left the foreground.
  func notificationActivityChanged(active: Bool) {
    notificationActive = active
    if active {
      resumeNotification()
    } else {
      notificationTask?.cancel()
      notificationTask = nil
    }
  }

  @discardableResult
  private func resumeNotification() -> Task<Void, Never>? {
    guard notificationActive, onboardingComplete, let account, let opening = router.opening,
      opening.problem == nil, notificationTask == nil else { return nil }
    let task = Task { [weak self, core] in
      guard !Task.isCancelled else { return }
      let items: [InboxItem]
      do {
        if case .whisp(let senderId, _) = opening.target {
          // Use this refresh's authenticated result directly. Only the listener writes the inbox.
          items = try await core.refreshInbox().filter { $0.senderId == senderId }.sorted { $0.receivedAt < $1.receivedAt }
        } else {
          try await core.refreshForNotification(target: opening.target)
          items = []
        }
      } catch {
        guard let self, !Task.isCancelled, router.opening === opening else { return }
        if opening.isMessage {
          notificationTask = nil
          opening.problem = Problem(error, during: "refresh for notification")
          return
        }
        Observability.record(error, during: "refresh for notification")
        items = []
      }
      guard let self, !Task.isCancelled, router.opening === opening else { return }
      guard self.account?.id == account.id, case .signedIn(let current) = core.sessionState(), current.id == account.id else {
        cancelNotification()
        return
      }
      notificationTask = nil
      router.opening = nil
      routeNotification(opening, items: items)
    }
    notificationTask = task
    return task
  }

  private func routeNotification(_ opening: NotificationOpening, items: [InboxItem]) {
    router.viewer = nil
    router.cancelHistoryCamera()
    router.history.reset()
    router.friendsSheet = nil
    router.selectedTab = .friends
    router.friendsPath = []
    switch opening.target {
    case .whisp(let senderId, _):
      let sender = person(for: senderId, fallbackName: items.first?.senderName)
      if let request = ViewerRequest(entries: items.map { ViewerEntry(item: $0, sender: sender) }) {
        router.view(request, from: nil, notification: opening)
      }
    case .groupWhisp(let groupId):
      router.friendsPath = [.group(groupId)]
    case .friendRequest:
      router.friendsSheet = .addFriends
    case .friendAccepted, .replayed:
      break
    case .updateRequired:
      Task { await checkAppVersion() }
    }
  }

  // MARK: Friends

  /// Opens a `whisp://add/<username>` link: Add Friends searching for them.
  /// Other links are ignored. Signed out, it waits for sign-in.
  func open(friendLink url: URL) {
    guard let username = parseAddFriendLink(link: url.absoluteString) else { return }
    if case .signedIn = session {
      showFriendLink(username)
    } else {
      cancelNotification()
      pendingFriendLink = username
    }
  }

  /// Add Friends searching for `username`.
  func showFriendLink(_ username: String) {
    cancelNotification()
    router.cancelHistoryCamera()
    router.history.reset()
    router.viewer = nil
    router.friendsPath = []
    router.tab = .friends
    router.friendsSheet = .addFriend(username: username)
  }

  func removeFriend(_ friendId: String) async throws(Problem) {
    do { try await core.removeFriend(friendId: friendId) } catch { throw Problem(error, during: "remove friend") }
  }

  /// Blocks `userId`. The core drops them from every local list at once.
  func block(_ userId: String) async throws(Problem) {
    do { try await core.blockUser(userId: userId) } catch { throw Problem(error, during: "block user") }
    if let viewer = router.viewer, viewer.entries.contains(where: { $0.sender.id == userId }) {
      router.viewer = nil
    }
    UNUserNotificationCenter.current().removeAllDeliveredNotifications()
  }

  // MARK: Sending

  /// Queues `capture` for `target` after the terms check. On success the
  /// capture file is deleted (the core copied it) and a background run starts.
  /// Returns false when the user backed out of the terms prompt.
  func send(
    _ capture: Capture, to target: SendTarget, alreadySaved: Bool = false,
    saveToPhotos: @MainActor (Capture) async throws -> Void = PhotoLibrary.save
  ) async throws(Problem) -> Bool {
    guard let sender = account?.id, await sendGate.confirm(), account?.id == sender else { return false }
    let jobId: String
    do {
      let source = capture.fileURL.path(percentEncoded: false)
      switch target {
      case .friends(let ids):
        jobId = try await core.enqueueSend(
          request: SendRequest(sourcePath: source, mediaKind: capture.kind, recipientIds: ids))
      case .group(let groupId):
        jobId = try await core.enqueueGroupSend(
          request: GroupSendRequest(sourcePath: source, mediaKind: capture.kind, groupId: groupId))
      }
    } catch {
      throw Problem(error, during: "enqueue send")
    }
    sends.runNow(jobIds: [jobId])
    // The queue owns its copy. Save the edited export once, before discard
    // removes the source (which may itself be the export for unedited video).
    if account?.id == sender, autoSaveSent, !alreadySaved {
      do {
        try await saveToPhotos(capture)
      } catch {
        Observability.record(error, during: "auto-save sent media")
        if account?.id == sender {
          let denied = error as? PhotoLibrary.Failure == .denied
          sendNotice = Toast(
            text: denied ? "Queued, but Photos access is off. Allow it in iOS Settings." : "Queued, but couldn’t save to Photos. Check storage.",
            systemImage: "exclamationmark.triangle.fill", tone: .warning)
        }
      }
    }
    guard account?.id == sender else { return true }
    camera.discard()
    router.clearTarget()
    return true
  }

  func retrySend(_ item: OutboxItem) async throws(Problem) {
    do {
      try await core.retrySend(jobId: item.jobId)
    } catch {
      throw Problem(error, during: "retry send")
    }
    sends.runNow(jobIds: [item.jobId])
  }

  /// Retries every paused direct send that includes `friendId` (the friends
  /// list's "Send paused · Tap to retry"). Group sends retry from Sending.
  func retryPausedSends(to friendId: String) async throws(Problem) {
    var retried: [String] = []
    defer { if !retried.isEmpty { sends.runNow(jobIds: retried) } }
    for item in outbox where item.isPausedDirectSend(to: friendId) {
      do { try await core.retrySend(jobId: item.jobId) } catch { throw Problem(error, during: "retry send") }
      retried.append(item.jobId)
    }
  }

  func dismissSend(_ item: OutboxItem) async throws(Problem) {
    do {
      try await core.dismissSend(jobId: item.jobId)
    } catch {
      throw Problem(error, during: "dismiss send")
    }
  }

  /// Who an outbox item went to.
  func recipients(of item: OutboxItem) -> String {
    if let groupId = item.groupId { return groupName(for: groupId) }
    return RecipientSummary.text(item.recipientIds.map(name(for:)))
  }

  // MARK: Developer sign-in

  #if DEBUG
    /// Whether this build may offer developer sign-in (local API, cleartext dev transport).
    var allowsDeveloperSignIn: Bool {
      settings.map(DeveloperSignIn.isAvailable) ?? false
    }

    func signIn(devSessionToken token: String) async {
      guard !isSigningIn else { return }
      isSigningIn = true
      defer { isSigningIn = false }
      do {
        _ = try await core.signInWithDevSession(sessionToken: token.trimmingCharacters(in: .whitespacesAndNewlines))
      } catch {
        signInProblem = Problem(error, during: "sign in")
      }
    }

    private func signInFromLaunchArgument() async {
      guard allowsDeveloperSignIn, let token = DeveloperSignIn.launchToken() else { return }
      await signIn(devSessionToken: token)
    }
  #endif
}

#if DEBUG
  extension AppModel {
    /// Puts the model straight into a state for previews and snapshots.
    func seedForPreview(
      session: SessionState, startupProblem: Problem? = nil, friends: Loadable<[Friend]> = .loading,
      inbox: [InboxItem] = [], outbox: [OutboxItem] = [], requests: [FriendRequest] = [], groups: [GroupSummary] = [],
      migrationNotices: [MigrationNotice] = [], inboxProblem: Problem? = nil
    ) {
      self.session = session
      self.inboxProblem = inboxProblem
      self.migrationNotices = migrationNotices
      self.startupProblem = startupProblem
      self.friends = friends
      self.inbox = inbox
      self.outbox = outbox
      self.requests = requests
      self.groups = groups
      counts = InboxCounts(
        directUnread: UInt32(inbox.count), groupUnread: groups.reduce(0) { $0 + $1.unreadCount },
        friendRequests: UInt32(requests.count))
    }
  }
#endif

/// Whether `AppModel` holds the core's foreground polling.
private enum LiveUpdates {
  case stopped
  case starting
  case running(Subscription)
}
