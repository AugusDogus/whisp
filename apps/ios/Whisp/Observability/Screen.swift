import Foundation
import WhispCore

/// The screen names sent to analytics. They reuse the Expo app's route names
/// (`RootStackParamList`, `MainTabParamList`) so dashboards keep working
/// across the rewrite, and never contain ids. Keep in sync with Android `Screen`.
enum Screen: String, CaseIterable, Sendable {
  case splash = "Splash"
  case login = "Login"
  case onboarding = "Onboarding"
  case camera = "Camera"
  case media = "Media"
  case viewer = "Viewer"
  case friends = "Friends"
  case addFriends = "AddFriends"
  case friendProfile = "FriendProfile"
  case group = "Group"
  case groupSettings = "GroupSettings"
  case groupAddMembers = "GroupAddMembers"
  case createGroup = "CreateGroup"
  case profile = "Profile"
  case account = "Account"
  case notifications = "Notifications"
  case devices = "Devices"
  case encryptionRecovery = "EncryptionRecovery"
  case blockedAccounts = "BlockedAccounts"
  case outbox = "Outbox"

  /// Screens that show the camera feed or someone's photo or video. Session
  /// replay is paused on them, whatever its masking would cover.
  var showsMedia: Bool {
    switch self {
    case .camera, .media, .viewer: true
    default: false
    }
  }
}

/// The navigation state a screen name is derived from, read from the app's
/// observable models.
struct ScreenState: Equatable, Sendable {
  enum Session: Equatable, Sendable {
    case unknown, signedOut, onboarding, signedIn
  }

  var session: Session
  var tab: AppTab = .camera
  var friendsRoute: FriendsRoute? = nil
  var profileRoute: ProfileRoute? = nil
  var friendsSheet: FriendsSheet? = nil
  var viewerOpen = false
  var hasCapture = false

  @MainActor
  init(model: AppModel) {
    switch model.session {
    case .unknown: session = .unknown
    case .signedOut: session = .signedOut
    case .signedIn where !model.onboardingComplete: session = .onboarding
    case .signedIn: session = .signedIn
    }
    let router = model.router
    tab = router.tab
    friendsRoute = router.friendsPath.last
    profileRoute = router.profilePath.last
    friendsSheet = router.friendsSheet
    viewerOpen = router.viewer != nil
    hasCapture = model.camera.capture != nil
  }

  init(
    session: Session, tab: AppTab = .camera, friendsRoute: FriendsRoute? = nil, profileRoute: ProfileRoute? = nil,
    friendsSheet: FriendsSheet? = nil, viewerOpen: Bool = false, hasCapture: Bool = false
  ) {
    self.session = session
    self.tab = tab
    self.friendsRoute = friendsRoute
    self.profileRoute = profileRoute
    self.friendsSheet = friendsSheet
    self.viewerOpen = viewerOpen
    self.hasCapture = hasCapture
  }

  var screen: Screen {
    switch session {
    case .unknown: return .splash
    case .signedOut: return .login
    case .onboarding: return .onboarding
    case .signedIn: break
    }
    if viewerOpen { return .viewer }
    switch tab {
    case .camera:
      return hasCapture ? .media : .camera
    case .friends:
      switch friendsSheet {
      case .addFriends, .addFriend: return .addFriends
      case .createGroup: return .createGroup
      case .profile: return .friendProfile
      case nil: break
      }
      switch friendsRoute {
      case .group: return .group
      case .groupSettings: return .groupSettings
      case .addMembers: return .groupAddMembers
      case nil: return .friends
      }
    case .search:
      // Finding a friend or group is part of Friends (Expo had no search screen).
      return .friends
    case .profile:
      switch profileRoute {
      case .account: return .account
      case .blocked: return .blockedAccounts
      case .devices: return .devices
      case .encryption: return .encryptionRecovery
      case .notifications: return .notifications
      case .outbox: return .outbox
      case nil: return .profile
      }
    }
  }
}
