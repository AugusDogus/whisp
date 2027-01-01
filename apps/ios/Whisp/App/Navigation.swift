import Foundation
import Observation
import WhispCore

enum AppTab: Hashable {
  case friends, camera, profile

  func adjacent(forward: Bool) -> AppTab? {
    switch (self, forward) {
    case (.friends, true), (.profile, false): .camera
    case (.camera, true): .profile
    case (.camera, false): .friends
    default: nil
    }
  }
}

/// Someone shown in the UI: a friend, a group member, or a sender.
struct Person: Identifiable, Hashable, Sendable {
  let id: String
  let name: String
  let imageURL: URL?
  /// whisp knows no name for them (a group member who is not a friend); the
  /// avatar shows a person glyph instead of initials.
  let isUnknown: Bool

  init(id: String, name: String, imageURL: URL?, isUnknown: Bool = false) {
    self.id = id
    self.name = name
    self.imageURL = imageURL
    self.isUnknown = isUnknown
  }

  /// "Maya" for "Maya Chen".
  var firstName: String {
    name.split(separator: " ").first.map(String.init) ?? name
  }

  init(_ friend: Friend) {
    self.init(id: friend.id, name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)))
  }

  init(_ member: GroupMember) {
    self.init(id: member.id, name: member.name, imageURL: member.imageUrl.flatMap(URL.init(string:)))
  }
}

/// One unread whisp in a viewer queue.
struct ViewerEntry: Hashable, Sendable {
  let item: InboxItem
  let sender: Person

  /// Where Reply sends: the group a group whisp came from, or the sender
  /// when they are a friend. Nil for anyone else, who can't get whisps from
  /// you, so the viewer offers no Reply.
  func replyTarget(friendIds: Set<String>) -> SendTarget? {
    if let groupId = item.groupId { return .group(groupId) }
    return friendIds.contains(sender.id) ? .friends([sender.id]) : nil
  }
}

/// Whisps to view in order, story style. Never empty.
struct ViewerRequest: Identifiable, Hashable, Sendable {
  let id: UUID
  let entries: [ViewerEntry]
  /// Non-nil when replaying a friend's 2-minute replay batch via `core.openReplay`.
  let replaySenderId: String?

  init?(entries: [ViewerEntry], replaySenderId: String? = nil) {
    guard let first = entries.first else { return nil }
    self.init(first, Array(entries.dropFirst()), replaySenderId: replaySenderId)
  }

  init(_ first: ViewerEntry, _ rest: [ViewerEntry] = [], replaySenderId: String? = nil) {
    id = UUID()
    entries = [first] + rest
    self.replaySenderId = replaySenderId
  }
}

/// Who the next capture goes to without opening the send sheet's picker.
enum SendTarget: Hashable, Sendable {
  case friends([String])
  case group(String)
}

enum FriendsRoute: Hashable {
  case group(String)
  case groupSettings(String)
  case addMembers(String)
}

enum ProfileRoute: Hashable {
  case account
  case blocked
  case devices
  case encryption
  case notifications
  case outbox
}

enum FriendsSheet: Identifiable, Hashable {
  case addFriends
  /// Add Friends searching for the username in a scanned or opened friend link.
  case addFriend(username: String)
  case createGroup
  case actions(FriendRows.Row)
  case profile(Person)

  var id: String {
    switch self {
    case .addFriends: "add-friends"
    case .addFriend(let username): "add-friend-\(username)"
    case .createGroup: "create-group"
    case .actions(let row): "actions-\(row.id)"
    case .profile(let person): "profile-\(person.id)"
    }
  }
}

/// Navigation state shared across tabs.
@Observable @MainActor
final class Router {
  var tab: AppTab = .camera
  // UIKit selects the incoming page at the start of an interactive transition.
  // Hold off on committing the route until the swipe actually finishes.
  var swipeTarget: AppTab?
  var selectedTab: AppTab {
    get { swipeTarget ?? tab }
    set {
      swipeTarget = nil
      tab = newValue
    }
  }
  var friendsPath: [FriendsRoute] = []
  var profilePath: [ProfileRoute] = []
  var highlightAutoSave = false

  func showAutoSaveSetting() {
    profilePath = []
    highlightAutoSave = true
    selectedTab = .profile
  }

  let history = HistoryNavigation()
  var friendsSheet: FriendsSheet?
  var opening: NotificationOpening?
  @ObservationIgnored var notificationGeneration = 0
  /// A direct tap already owns a modal window, so only in-app viewers
  /// need the tab view to present a full-screen cover.
  var presentedViewer: ViewerRequest?
  private(set) var notificationViewer: (opening: NotificationOpening, request: ViewerRequest)?
  var notificationCover: NotificationOpening? { opening ?? notificationViewer?.opening }
  var viewer: ViewerRequest? {
    get { notificationViewer?.request ?? presentedViewer }
    set {
      notificationViewer = nil
      presentedViewer = newValue
    }
  }

  func cancelNotification() {
    opening = nil
    notificationViewer = nil
  }

  /// The avatar the viewer zooms out of (`viewerNamespace`), or nil for the
  /// default cover when a source is gone.
  var viewerSource: String?
  /// True from opening the viewer until its cover has finished dismissing
  /// (`viewer` turns nil as the dismissal starts), so what it zooms back
  /// into can hold still until it lands.
  var isViewerUp = false
  /// Preselected recipients for the next capture (reply from friends or a group).
  var target: SendTarget?

  /// Only the three root pages participate. A push keeps its own back gesture.
  func swipeDestination(from page: AppTab, forward: Bool) -> AppTab? {
    guard tab == page, viewer == nil, !isViewerUp, friendsSheet == nil, history.friend == nil else { return nil }
    if page == .friends, !friendsPath.isEmpty { return nil }
    if page == .profile, !profilePath.isEmpty { return nil }
    return page.adjacent(forward: forward)
  }

  /// Back to the camera with nothing open (sign-out, account switch).
  func reset() {
    notificationGeneration += 1
    tab = .camera
    swipeTarget = nil
    friendsPath = []
    profilePath = []
    highlightAutoSave = false
    history.reset()
    friendsSheet = nil
    viewer = nil
    viewerSource = nil
    isViewerUp = false
    target = nil
  }

  /// Opens `request`, zooming out of the avatar registered as `source`.
  func view(_ request: ViewerRequest, from source: String?, notification: NotificationOpening? = nil) {
    guard notificationCover?.isMessage != true else { return }
    viewerSource = source
    if let notification {
      notificationViewer = (notification, request)
    } else {
      isViewerUp = true
      presentedViewer = request
    }
  }

  /// Keep the timeline mounted beneath this camera until cancel or send.
  var isComposingFromHistory: Bool { tab == .camera && history.isOpen }

  func composeFromHistory() {
    guard tab == .friends, history.isOpen, let friend = history.friend else { return }
    target = .friends([friend.id])
    tab = .camera
  }

  func cancelHistoryCamera() {
    guard isComposingFromHistory else { return }
    tab = .friends
    target = nil
  }

  func clearTarget() {
    if isComposingFromHistory { history.reset() }
    target = nil
  }

  /// Switches to the camera with `target` preselected.
  func compose(to target: SendTarget) {
    self.target = target
    viewer = nil
    history.reset()
    friendsSheet = nil
    tab = .camera
  }
}
