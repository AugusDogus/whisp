# Expo to native parity

This is the checklist used to retire the Expo app (`apps/expo`, removed in the
cutover). Every file under the Expo app's `src/app`, `src/components` and
`src/hooks` is listed with where its screen or behavior lives in the native
apps. iOS paths are under `apps/ios/Whisp/`, Android paths under
`apps/android/app/src/main/kotlin/whisp/chat/`.

Status: **parity holds**. The gaps found during the cutover review were small
and were implemented (marked "added in cutover"). The remaining differences
are deliberate and listed at the end.

## Screens (`src/app`)

| Expo file                                                    | iOS                                                       | Android                                                              | Notes                                                                                                                                                            |
| ------------------------------------------------------------ | --------------------------------------------------------- | -------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `index.tsx` (splash, session check)                          | `App/RootView.swift`, `App/AppModel.swift`                | `ui/app/WhispApp.kt`, `ui/app/RootViewModel.kt`                      | whisp-core restores the session; the Expo install is imported first (see `migration.md`).                                                                        |
| `login.tsx`                                                  | `Auth/SignInView.swift`                                   | `feature/auth/SignInScreen.kt`                                       | Discord OAuth; debug builds also accept dev sign-in tokens.                                                                                                      |
| `onboarding.tsx`                                             | `Onboarding/OnboardingView.swift`                         | `feature/onboarding/OnboardingScreen.kt`                             | Camera, microphone, notifications (skippable), then terms.                                                                                                       |
| `terms.tsx` + `components/content-policy-screen.tsx`         | `Onboarding/OnboardingView.swift`                         | `feature/onboarding/OnboardingScreen.kt`                             | "Before you share", agree or not now.                                                                                                                            |
| `camera.tsx`                                                 | `Camera/CameraScreen.swift`                               | `feature/camera/CameraScreen.kt`                                     | See camera behaviors below.                                                                                                                                      |
| `media.tsx` (review, captions, save, send)                   | `Camera/CameraScreen.swift`, `Captions/`                  | `feature/camera/CameraScreen.kt`, `Captions.kt`, `CaptionOverlay.kt` | Android save to photos added in cutover (`media/MediaStoreGallery.kt`).                                                                                          |
| `friends.tsx`                                                | `Friends/FriendsScreen.swift`, `Friends/FriendRows.swift` | `feature/friends/FriendsScreen.kt`, `FriendsRoute.kt`                | Rows, streaks, groups, search, long-press actions, pull to refresh.                                                                                              |
| `group.tsx`                                                  | `Groups/GroupScreens.swift`                               | `feature/groups/GroupScreens.kt`                                     | Opening a group with unread whisps starts the viewer; Android added in cutover.                                                                                  |
| `group-settings.tsx`                                         | `Groups/GroupScreens.swift`                               | `feature/groups/GroupScreens.kt`                                     | Rename, members, add, leave, report and block a member (Android menu added in cutover), encryption row.                                                          |
| `group-add-members.tsx`                                      | `Groups/GroupScreens.swift`                               | `feature/groups/GroupScreens.kt` (`MemberPickerScreen`)              |                                                                                                                                                                  |
| `create-group.tsx`                                           | `Groups/GroupScreens.swift`                               | `feature/groups/GroupScreens.kt` (`MemberPickerScreen`)              |                                                                                                                                                                  |
| `profile.tsx`                                                | `Profile/ProfileScreen.swift`                             | `feature/profile/ProfileScreens.kt`                                  | Discord card, terms callout, settings, support links, sign out, build info.                                                                                      |
| `account.tsx`                                                | `Profile/SettingsScreens.swift` (`AccountScreen`)         | `feature/profile/ProfileScreens.kt` (`AccountScreen`)                | Deletion notice restores Expo's retention and appeal contact on both apps (cutover).                                                                             |
| `blocked-accounts.tsx`                                       | `Profile/SettingsScreens.swift`                           | `feature/profile/ProfileScreens.kt`                                  |                                                                                                                                                                  |
| `devices.tsx`                                                | `Profile/SettingsScreens.swift`                           | `feature/profile/ProfileScreens.kt`                                  |                                                                                                                                                                  |
| `encryption-recovery.tsx`                                    | `Profile/SettingsScreens.swift`                           | `feature/profile/ProfileScreens.kt`                                  | Native previews unsent whisps that a reset deletes.                                                                                                              |
| `notifications.tsx` + `components/notification-settings.tsx` | `Profile/SettingsScreens.swift`                           | `feature/profile/ProfileScreens.kt`                                  | Plus a permission-off banner.                                                                                                                                    |
| `mls-test.tsx`                                               | not ported                                                | not ported                                                           | `__DEV__` bridge test; whisp-core and `tooling/native-e2e` test MLS instead.                                                                                     |
| `background-upload-test.tsx`                                 | not ported                                                | not ported                                                           | Env-gated debug page, removed with its server router and upload route; background transfers are covered by `Send/TransferQueue.swift` and `feature/send/` tests. |

## Components (`src/components`)

| Expo file                                                                                                              | iOS                                                                                             | Android                                                                                           |
| ---------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------- |
| `add-friends-panel.tsx`                                                                                                | `Friends/AddFriendsSheet.swift`                                                                 | `feature/friends/AddFriendsScreen.kt` (report and block menu added in cutover)                    |
| `build-info.tsx`                                                                                                       | `Profile/ProfileScreen.swift` (`BuildInfoSheet`)                                                | `feature/profile/ProfileScreens.kt` (build section)                                               |
| `caption-editor.tsx`, `skia-caption-renderer.tsx`                                                                      | `Captions/CaptionEditor.swift`, `CaptionRenderer.swift`                                         | `feature/camera/CaptionOverlay.kt`, `media/MediaCaptionBurner.kt`, `media/CaptionBand.kt`         |
| `capture-button.tsx`                                                                                                   | `Camera/CameraScreen.swift` (`ShutterButton`)                                                   | `feature/camera/ShutterButton.kt`                                                                 |
| `content-policy-screen.tsx`, `terms-acceptance.tsx`, `terms-links.tsx`                                                 | `Onboarding/OnboardingView.swift`, `Profile/ProfileScreen.swift`, `Safety/SendGatePrompt.swift` | `feature/onboarding/`, `feature/profile/`, `feature/send/SendSheet.kt`                            |
| `discord-badge.tsx`, `discord-nameplate.tsx`, `discord-profile-card.tsx`                                               | `Profile/DiscordProfileCard.swift`                                                              | `feature/profile/ProfileScreens.kt`                                                               |
| `foreground-app.tsx`                                                                                                   | `App/AppModel.swift` (scene phase)                                                              | `MainActivity.kt` (`onStart`), `data/SessionBootstrapper.kt`                                      |
| `friends-skeleton.tsx`                                                                                                 | `Friends/FriendsScreen.swift` (redacted placeholders)                                           | `feature/friends/FriendsScreen.kt` (loading indicator)                                            |
| `friends/FriendActionsSheet.tsx`, `GroupActionsSheet.tsx`                                                              | `Friends/FriendsScreen.swift` (context menus, profile sheet)                                    | `feature/friends/FriendsRoute.kt` (bottom sheets)                                                 |
| `friends/FriendListRow.tsx`, `FriendsList.tsx`, `FriendsHeader.tsx`, `messageStatus.tsx`, `friendsTime.ts`, `types.ts` | `Friends/FriendRows.swift`, `FriendsScreen.swift`                                               | `feature/friends/FriendsScreen.kt`, `Streaks.kt`, `ui/components/Time.kt`                         |
| `friends/LeaveGroupDialog.tsx`, `RemoveFriendDialog.tsx`                                                               | `Friends/FriendsScreen.swift`, `Groups/GroupScreens.swift`                                      | `feature/friends/FriendsRoute.kt`, `ui/components/Dialogs.kt`                                     |
| `friends/MessageViewerModal.tsx`                                                                                       | `Viewer/ViewerScreen.swift`                                                                     | `feature/viewer/ViewerScreen.kt` (report and block menu added in cutover)                         |
| `friends/SendModePanel.tsx`                                                                                            | `Send/SendSheet.swift`                                                                          | `feature/send/SendSheet.kt`, `RecipientPicker.kt`                                                 |
| `front-flash-overlay.tsx`                                                                                              | `Camera/CameraScreen.swift` (screen flash)                                                      | `CameraScreen.kt` CameraX `ScreenFlash` (added in cutover)                                        |
| `preview-settings.tsx`                                                                                                 | not ported                                                                                      | not ported (see differences)                                                                      |
| `query-provider.tsx`                                                                                                   | whisp-core listeners and snapshots                                                              | whisp-core listeners and snapshots                                                                |
| `safety-actions.tsx`                                                                                                   | `Safety/SafetyActions.swift`                                                                    | `feature/safety/SafetyPrompts.kt` (`SafetyMenuButton` added in cutover), `UserSafetyViewModel.kt` |
| `settings-group.tsx`, `settings-page.tsx`, `sign-out-row.tsx`                                                          | SwiftUI `List`/`Form` sections                                                                  | `ui/components/Sections.kt`, `feature/profile/ProfileScreens.kt`                                  |
| `status-bar-blur-background.tsx`, `styled.ts`, `ui/text.tsx`                                                           | `DesignSystem/`                                                                                 | `ui/theme/`, `ui/components/SystemBars.kt`                                                        |
| `ui/avatar.tsx`, `ui/animated-image.tsx`, `ui/group-avatar.tsx`                                                        | `DesignSystem/Components.swift`                                                                 | `ui/components/Avatar.kt`, `GroupAvatar.kt`                                                       |

## Hooks (`src/hooks`)

| Expo hook                                                                        | iOS                                                                              | Android                                                    |
| -------------------------------------------------------------------------------- | -------------------------------------------------------------------------------- | ---------------------------------------------------------- |
| `useCameraCapture`                                                               | `Camera/CameraModel.swift`, `CaptureEngine.swift`                                | `feature/camera/CameraController.kt`, `CameraViewModel.kt` |
| `useCameraFocus` (tap to focus)                                                  | `Camera/CameraPreview.swift` (added in cutover)                                  | `CameraScreen.kt` viewfinder gestures (added in cutover)   |
| `useCameraPermissions`                                                           | `Camera/CameraModel.swift`                                                       | `CameraScreen.kt` (`CameraPermissionScreen`)               |
| `usePinchZoom`                                                                   | `CameraScreen.swift` `pinchToZoom` (added in cutover; shutter drag zoom existed) | `CameraController.zoomBy` (added in cutover)               |
| `usePreferredCameraPosition`, `usePreferredCameraDevice`                         | `CameraModel` `preferences` (added in cutover)                                   | `AppPreferences.cameraLens` (added in cutover)             |
| `useVolumeKeyShutter`                                                            | `onCameraCaptureEvent` (volume buttons and Camera Control, added in cutover)     | `feature/camera/VolumeShutter.kt` (added in cutover)       |
| `useCosmeticMotion`, `useIsForeground`                                           | Reduce Motion environment, scene phase                                           | system animator scale, lifecycle                           |
| `useDiscordProfile`                                                              | `Profile/DiscordProfileCard.swift` (`DiscordProfileModel`)                       | `feature/profile/ProfileViewModels.kt`                     |
| `useFriendRows`, `useSentMediaKinds`, `useInboxMediaKinds`                       | `Friends/FriendRows.swift` from whisp-core `FriendRow`                           | `feature/friends/FriendsViewModel.kt`                      |
| `useGroupMessageViewer`, `useMessageViewerState`                                 | `Viewer/ViewerModel.swift`                                                       | `feature/viewer/ViewerViewModel.kt`                        |
| `useInboxCiphertext`                                                             | whisp-core `openWhisp` (see differences)                                         | same                                                       |
| `useMessageFromNotification`, `usePushNotifications`, `usePushTokenRegistration` | `Push/PushCoordinator.swift`                                                     | `push/`                                                    |
| `useRemoveFriend`                                                                | `App/AppModel.swift`                                                             | `feature/friends/FriendsViewModel.kt`                      |
| `useSendModeSelection`, `useSendWithTerms`                                       | `Send/SendSheet.swift`, `Safety/SendGate.swift`                                  | `feature/send/RecipientPicker.kt`, `CameraViewModel.kt`    |
| `usePreviewSettings`                                                             | not ported (see differences)                                                     | not ported                                                 |

Expo `src/utils` (outbox status, failure copy, native send, MLS, uploads,
session store) moved into whisp-core and the per-app `Send/`, `Core/` and
`feature/send/` code; `docs/native/core-contract.md` maps them.

## Deliberate differences

- **Manual 60 FPS, HDR and night-mode toggles** are not offered. iOS keeps
  AVFoundation's automatic video HDR and enables the system low-light boost;
  Android uses CameraX defaults. Sent videos are compressed to 720p anyway.
- **Send to myself** (`preview-settings.tsx`) only existed in the
  `whisp.chat.preview` EAS build. The native apps have no preview variant;
  dev sessions from `tooling/native-dev` cover self-testing.
- **Ciphertext prefetch and the persisted query cache**: Expo downloaded
  ciphertext ahead of time and restored its query cache offline. whisp-core
  downloads at open (core contract, "Opening") and keeps snapshots in
  memory, so a cold start without a network shows loading or offline states
  instead of the last lists.
- **Startup diagnostics** (expo-updates launch logs) have no native
  counterpart; Sentry's native crash handler covers launch crashes.
- **One-time "captions are burned in" video save alert** is obsolete: captions
  were always burned in on native.
- **PostHog identify** sends no email (whisp-core's `Account` has none).

## Verified at cutover

- Android: `:app:testDebugUnitTest`, `:app:verifyRoborazziDebug`,
  `:app:lintDebug`, `:app:assembleDebug` pass with the additions above
  (`camera_review` golden re-recorded for the Save button).
- iOS: `xcodebuild test` (154 tests) on an iPhone 17 Pro iOS 26.3 simulator.
  `notificationTappedBeforeRestoreOpensOnceSignedIn` had become a consistent
  failure (the viewer read the inbox before its listener delivered it); fixed in
  `AppModel.open`.
- Not run on a device: gestures, volume buttons and saving to the photo
  library are covered by unit tests and screenshots only.
