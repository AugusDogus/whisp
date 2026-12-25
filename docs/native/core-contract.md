# whisp-core contract

`packages/whisp-core` is the Rust core shared by the native iOS app (`apps/ios`)
and Android app (`apps/android`). It is exposed through UniFFI 0.31 (proc-macros,
library-mode bindgen) as the Swift module `WhispCore` and the Kotlin package
`whisp.chat.core`. This document is the contract both apps build against.

## Ownership

| Rust (`whisp-core`)                                               | Native (Swift / Kotlin)                                                   |
| ----------------------------------------------------------------- | ------------------------------------------------------------------------- |
| Better Auth session (cookie jar, persisted through `SecureStore`) | OAuth web session (`ASWebAuthenticationSession` / Custom Tabs)            |
| tRPC + superjson API client, domain models                        | UI, navigation, view models                                               |
| MLS (OpenMLS via `whisp_mls`), attachment crypto (age)            | Camera capture, image/video compression                                   |
| Send journal: durable jobs, checkpoints, retries, expiry          | OS scheduling: `BGProcessingTask` + background `URLSession` / WorkManager |
| Upload authorization, multipart body file, delivery confirmation  | Executing the HTTP upload of a prepared body file                         |
| Inbox, delivery authorization, decryption to a private temp file  | Displaying the file, calling acknowledge/release at the right moments     |
| What is secret and under which key                                | Keychain / Keystore implementation of `SecureStore`                       |

`whisp-core` depends by path on `packages/whisp-mls` (crate `whisp_mls`; its
README describes the MLS protocol) and reuses its send-job commands, conversation sync, attachment
crypto, and device lease. `whisp_mls` was not modified (no visibility changes).

## Building the bindings

Prerequisites: Rust 1.91+ with targets `aarch64-apple-ios`, `aarch64-apple-ios-sim`,
`x86_64-apple-ios`, `aarch64-linux-android`, `x86_64-linux-android`,
`armv7-linux-androideabi`; Xcode 26.3 at `/Applications/Xcode-26.3.0.app`;
Android SDK with NDK 27.1.12297006; `cargo install cargo-ndk --version 4.1.2 --locked`.

```sh
# iOS: static libs (device + arm64/x86_64 simulator), Swift bindings, XCFramework
packages/whisp-core/scripts/build-apple.sh

# Android: arm64-v8a, x86_64, armeabi-v7a .so files and Kotlin bindings
packages/whisp-core/scripts/build-android.sh

# Rust checks
cargo test --locked --manifest-path packages/whisp-core/Cargo.toml
cargo clippy --locked --manifest-path packages/whisp-core/Cargo.toml --all-targets --all-features -- -D warnings
```

`build-apple.sh` uses `DEVELOPER_DIR=/Applications/Xcode-26.3.0.app/Contents/Developer`
unless `DEVELOPER_DIR` is already set; it never changes `xcode-select`.
`build-android.sh` honors `ANDROID_HOME` / `ANDROID_NDK_HOME`. Both build the
`release` profile and use `--locked`. Rerun the matching script after any change
to `packages/whisp-core/src` or `whisp_mls`.

Outputs (all gitignored):

| Path                                                                        | Contents                                                                                               |
| --------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| `packages/whisp-core/apple/WhispCoreFFI.xcframework`                        | `libwhisp_core.a` for `ios-arm64` and `ios-arm64_x86_64-simulator`, header + module map `WhispCoreFFI` |
| `packages/whisp-core/apple/Sources/WhispCore/WhispCore.swift`               | Generated Swift API                                                                                    |
| `packages/whisp-core/android/src/main/jniLibs/<abi>/libwhisp_core.so`       | Native library per ABI                                                                                 |
| `packages/whisp-core/android/src/main/kotlin/whisp/chat/core/whisp_core.kt` | Generated Kotlin API                                                                                   |

Committed: `apple/Package.swift`, the hand-written
`apple/Sources/WhispCore/CoreError+Description.swift`, `android/build.gradle.kts`,
`android/consumer-rules.pro`, `uniffi.toml`, the scripts, and `Cargo.lock`.

### Consuming from iOS

`packages/whisp-core/apple` is a local Swift package (tools 6.0, iOS 26) with
product `WhispCore`. In `apps/ios/project.yml`:

```yaml
packages:
  WhispCore:
    path: ../../packages/whisp-core/apple
targets:
  Whisp:
    dependencies:
      - package: WhispCore
        product: WhispCore
```

Then `import WhispCore`. The XCFramework is static, so nothing is embedded. All
generated records, enums, and errors are `Sendable`; `WhispCore` and
`Subscription` are `@unchecked Sendable` classes. Callback protocols
(`SecureStore`, `*Listener`) inherit `AnyObject, Sendable`, so implementations
are `final class`es with immutable or lock-protected state.

### Consuming from Android

`packages/whisp-core/android` is an Android library module (namespace
`whisp.chat.core`, compileSdk 36, minSdk 29, Java 17). It applies
`com.android.library` without a version, so the including build must declare
the plugin in its root `build.gradle.kts` with `apply false`. With AGP 9+
(built-in Kotlin) nothing else is needed; with older AGP also declare
`org.jetbrains.kotlin.android` with `apply false`, and the module applies it.

```kotlin
// apps/android/settings.gradle.kts
include(":whisp-core")
project(":whisp-core").projectDir = file("../../packages/whisp-core/android")

// apps/android/app/build.gradle.kts
dependencies { implementation(project(":whisp-core")) }
```

The module brings `net.java.dev.jna:jna:5.17.0@aar` and
`kotlinx-coroutines-core:1.10.2`, plus consumer R8 rules that keep JNA and
`whisp.chat.core`.

## Lifecycle

1. **Construct once per process**, before any UI or worker needs it: iOS in the
   app delegate (`application(_:didFinishLaunchingWithOptions:)`, also hit by
   background launches); Android in `Application.onCreate` inside the
   `AppContainer`. Share the instance with every view model and worker.
   The constructor validates the config and performs **no** file, network, or
   secure-storage I/O, so it is safe during iOS prewarming and before first unlock.
2. **Foreground start** (first scene activation / first `Activity.onStart`):
   1. **Expo import**, before anything reads the session or the encryption
      identity (`docs/native/migration.md`, "Startup sequence"). Construct
      `LegacyImporter(core:)` with the shared instance and call `status()`,
      which reads only `app_data_dir/legacy-import.json`. Unless it is
      `Finished`, native reads the Expo install and calls `run(install:)`. It
      holds the session write lock and every imported account's device lease,
      and may write the stored session and the imported identities, which is
      why it must finish before `restoreSession()`: a restore that ran first
      would publish `SignedOut` for a user whose Expo session the import is
      about to carry over. On `Verified`, native deletes the Expo secure-store
      items it is allowed to and calls `finish()`. On `Locked`, iOS waits once
      for protected data and runs again; any other outcome (including
      `Failed`, or `Locked` again) continues
      the start: the import reruns on the next launch, and meanwhile
      `prepareDevice()` refuses to create a new identity for accounts still
      waiting to be imported.
   2. `purgePlaintext()` deletes decrypted leftovers from a crash.
   3. `restoreSession()` reads the stored session and publishes `SignedIn` /
      `SignedOut`. On `ProtectedDataUnavailable`, wait for protected data
      (`UIApplication.protectedDataDidBecomeAvailableNotification`) and retry.
   4. If signed in, `restoreSession()` also replays the cached lists when
      available. Load `outbox()` locally before `prepareDevice()` uses the
      network. Schedule a worker for every job in `Sending`, then run
      `refreshInbox()` (also loads friend
      rows), `friendRequests()`, `groups()`, and, when notification permission
      is granted, `registerPushToken`.
3. **Every foreground activation**: `prepareDevice()` (coalesced; keeps keys
   topped up), `refreshInbox()`, `friendRequests()`, `groups()`,
   `registerPushToken` (when permitted). Then hold the `Subscription` from
   `startLiveUpdates()` until the app leaves the foreground, and cancel it
   there: it checks every 5 seconds whether those lists changed and repeats
   the three refreshes if so, so whisps, friend requests, and group whisps
   that arrive while the app is open appear without depending on push.
4. **Background workers** use the same instance and call only the worker entry
   points below. They need no prior `restoreSession()`: worker calls load the
   session themselves and fail with `ProtectedDataUnavailable` while locked.
5. **Sign out** with `signOut()`. Rust deletes the stored session, clears the
   inbox and outbox snapshots and publishes `SignedOut` before attempting
   `POST /api/auth/sign-out`. The local sign-out works offline. The call waits
   for the best-effort revocation, so update the UI from the session listener.
   Queued jobs stay on disk and resume if the same account signs in again.

There is no `close()` requirement for the core itself; it lives for the process.

## Threading and async semantics

- Rust `async fn` becomes Swift `async throws` and Kotlin `suspend` (throwing
  `CoreException`). They run on Rust's tokio runtime; call them from any actor,
  thread, or dispatcher. Blocking work (secure storage, files, MLS) runs on
  Rust's blocking pool, never on the caller's thread.
- Synchronous methods (`sessionState`, `subscribe*`, `recordTransferResult`,
  `purgePlaintext`) are cheap and safe from the main thread. `recordTransferResult`
  and `purgePlaintext` touch the file system briefly.
- All methods are thread-safe and may run concurrently, including with
  themselves. See [Concurrency contract](#concurrency-contract) for what Rust
  serializes and what the apps may rely on.
- Cancelling a Swift `Task` or Kotlin coroutine drops the Rust future at its next
  await point. Every send step is checkpointed before it returns, so cancellation
  never corrupts the journal; the job resumes on the next `advanceSend`. Session
  changes (`restoreSession`, sign-in, sign-out, a rejected session) always run to
  completion once started, so storage, the published session and account state
  never disagree; a cancelled caller just stops waiting.
- Rust never wakes an async call on the caller's thread: every wake is forwarded
  from its runtime, so a `Dispatchers.Main.immediate` coroutine is never resumed
  inside another core call there.
- Listener callbacks run on whichever thread drains the core's queue, which
  can be the main thread. They are delivered one at a time in
  publication order and never while Rust holds a lock, so a listener may call
  back into the core. Hop to `@MainActor` / `Dispatchers.Main` (or into a
  `StateFlow`) before touching UI.
- `SecureStore` methods are called synchronously from Rust's blocking pool.

## Concurrency contract

Apps never need to serialize calls into the core. Rust serializes exactly what
must be serialized and lets everything else run in parallel.

What Rust serializes:

| Lock                                                                                                | Held by                                                                                                                                                                                                                                                          | Effect on other callers                                                                                                     |
| --------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| Device lease: an OS file lock on `<account dir>.lock`, shared with background workers and processes | Opening the device, KeyPackage generation (not publication), the descriptor lookup and conversation sync in `openWhisp`, key retirement in `acknowledgeViewed`, media-kind checks after `refreshInbox` (one conversation at a time), send preparation and commit | They wait, never fail. A holder may be waiting on the network (conversation sync, commit), so waits can last that long.     |
| Send job lease, per job                                                                             | `advanceSend` of that job                                                                                                                                                                                                                                        | One step of a job runs at a time; other jobs proceed.                                                                       |
| View state, per opened whisp                                                                        | `confirmUnviewed` during the claim and receipt write, or a concurrent acknowledgment                                                                                                                                                                             | `releaseWhisp` of the same whisp waits for it, then decides whether to request cleanup.                                     |
| View receipt delivery                                                                               | `acknowledgeViewed`, `releaseWhisp` and `refreshInbox` while they send a receipt's next step (`markRead`, cleanup)                                                                                                                                               | One delivery at a time, so no step is sent twice. A release may wait for an acknowledgment's `markRead` round trip.         |
| Maintenance                                                                                         | `prepareDevice`                                                                                                                                                                                                                                                  | A concurrent `prepareDevice` waits, then finds the inventory topped up.                                                     |
| In-memory snapshots (inbox, deliveries, acknowledgments)                                            | Short, synchronous sections; never across a network request                                                                                                                                                                                                      | None in practice. A refresh fetched before an acknowledgment never republishes the acknowledged whisp (sequence numbering). |

Everything else runs concurrently: API requests, media downloads, decryption,
and plaintext files. Two `openWhisp` calls for different whisps overlap except
for their short descriptor lookups.

Guaranteed interleavings (each covered by a test in `inbox_tests.rs`):

- `openWhisp(next)` while `acknowledgeViewed(current)` runs, also when both are
  from the same sender (same MLS conversation): both succeed, the acknowledged
  whisp's media key is retired, and the next one keeps its key until it is
  acknowledged. The viewer may open ahead without waiting for the acknowledgment.
- `refreshInbox` during either of them succeeds and never lists the
  acknowledged whisp again.
- Concurrent `openWhisp` of the same delivery returns the same whisp and one
  plaintext file.
- `acknowledgeViewed` and `releaseWhisp` of the same whisp, in either order or
  at once (a tap or close during the reveal): the whisp is marked read once and
  cleaned up once, and its plaintext is deleted without waiting for the server.
  An acknowledgment after `releaseWhisp` still finds the whisp: release keeps
  what acknowledging needs (not the plaintext) until it is acknowledged or the
  account changes.
- If the account changes while any of these run, they fail with
  `AccountChanged` and no plaintext of the old account is handed out.

Failures under load are not concurrency failures. `CoreError.Network` means the
connection failed or a request exceeded its 30 s budget ("the request timed
out"); nothing was changed locally, so retry. A server overloaded enough to roll
back a database transaction answers HTTP 503 (`CoreError.Server`, status 503)
after nothing was saved; retry that too. Background send steps report both as
`RetryLater`.

## API

`WhispCore(config:secureStore:)` / `WhispCore(config, secureStore)` throws
`CoreError.InvalidInput` for a bad config.

### Configuration

```rust
CoreConfig {
    api_base_url: String,          // per-build origin; never hard-code production
    app_data_dir: String,          // absolute, private, backup-excluded, persistent
    cache_dir: String,             // absolute, private; must differ from app_data_dir
    platform: Platform,            // Ios | Android
    app_version: String,
    device_name: String,           // shown in the account's device list
    auth_callback_scheme: String,  // "whisp" (must be a server trusted origin)
    transport_security: TransportSecurity, // RequireHttps | AllowCleartextForDevelopment
}
```

`app_data_dir` holds send jobs, MLS state, and transfer receipts. On iOS keep it
at the default `completeUntilFirstUserAuthentication` protection (not
`.complete`): background `URLSession` must read upload bodies while locked. On
Android use `filesDir/whisp` with backups disabled.

### Methods

| Rust                                                                          | Swift                                        | Kotlin                                       | Status                 |
| ----------------------------------------------------------------------------- | -------------------------------------------- | -------------------------------------------- | ---------------------- |
| `session_state() -> SessionState`                                             | `sessionState()`                             | `sessionState()`                             | real                   |
| `subscribe_session(listener) -> Subscription`                                 | `subscribeSession(listener:)`                | `subscribeSession(listener)`                 | real                   |
| `subscribe_outbox(listener) -> Subscription`                                  | `subscribeOutbox(listener:)`                 | `subscribeOutbox(listener)`                  | real                   |
| `subscribe_inbox(listener) -> Subscription`                                   | `subscribeInbox(listener:)`                  | `subscribeInbox(listener)`                   | real                   |
| `async restore_session() -> SessionState`                                     | `restoreSession()`                           | `restoreSession()`                           | real                   |
| `async begin_sign_in(AuthProvider) -> SignInRequest`                          | `beginSignIn(provider:)`                     | `beginSignIn(provider)`                      | real                   |
| `async complete_sign_in(callback_url) -> Account`                             | `completeSignIn(callbackUrl:)`               | `completeSignIn(callbackUrl)`                | real                   |
| `async sign_in_with_dev_session(session_token) -> Account`                    | `signInWithDevSession(sessionToken:)`        | `signInWithDevSession(sessionToken)`         | real, development only |
| `async current_account() -> Account`                                          | `currentAccount()`                           | `currentAccount()`                           | real                   |
| `async sign_out()`                                                            | `signOut()`                                  | `signOut()`                                  | real                   |
| `async prepare_device() -> DeviceInfo`                                        | `prepareDevice()`                            | `prepareDevice()`                            | real                   |
| `async reshare_sent_keys() -> u32`                                            | `reshareSentKeys()`                          | `reshareSentKeys()`                          | real                   |
| `async devices() -> Vec<RegisteredDevice>`                                    | `devices()`                                  | `devices()`                                  | real                   |
| `async revoke_device(device_id)`                                              | `revokeDevice(deviceId:)`                    | `revokeDevice(deviceId)`                     | real                   |
| `async encryption_reset_preview() -> EncryptionResetPreview`                  | `encryptionResetPreview()`                   | `encryptionResetPreview()`                   | real                   |
| `async reset_encryption(confirmed_device_id?) -> DeviceInfo`                  | `resetEncryption(confirmedDeviceId:)`        | `resetEncryption(confirmedDeviceId)`         | real                   |
| `async delete_account()`                                                      | `deleteAccount()`                            | `deleteAccount()`                            | real                   |
| `async discord_profile(user_id) -> DiscordProfile`                            | `discordProfile(userId:)`                    | `discordProfile(userId)`                     | real                   |
| `async refresh_discord_profile(user_id, ProfileRefresh) -> DiscordProfile`    | `refreshDiscordProfile(userId:mode:)`        | `refreshDiscordProfile(userId, mode)`        | real                   |
| `async friends() -> Vec<Friend>`                                              | `friends()`                                  | `friends()`                                  | real                   |
| `subscribe_friends(listener) -> Subscription`                                 | `subscribeFriends(listener:)`                | `subscribeFriends(listener)`                 | real                   |
| `async search_users(query) -> Vec<UserSearchResult>`                          | `searchUsers(query:)`                        | `searchUsers(query)`                         | real                   |
| `async friend_requests() -> Vec<FriendRequest>`                               | `friendRequests()`                           | `friendRequests()`                           | real                   |
| `subscribe_friend_requests(listener) -> Subscription`                         | `subscribeFriendRequests(listener:)`         | `subscribeFriendRequests(listener)`          | real                   |
| `async send_friend_request(user_id)`                                          | `sendFriendRequest(userId:)`                 | `sendFriendRequest(userId)`                  | real                   |
| `add_friend_link(username) -> String?` (free function)                        | `addFriendLink(username:)`                   | `addFriendLink(username)`                    | real                   |
| `parse_add_friend_link(link) -> String?` (free function)                      | `parseAddFriendLink(link:)`                  | `parseAddFriendLink(link)`                   | real                   |
| `async accept_friend_request(request_id)`                                     | `acceptFriendRequest(requestId:)`            | `acceptFriendRequest(requestId)`             | real                   |
| `async decline_friend_request(request_id)`                                    | `declineFriendRequest(requestId:)`           | `declineFriendRequest(requestId)`            | real                   |
| `async remove_friend(friend_id)`                                              | `removeFriend(friendId:)`                    | `removeFriend(friendId)`                     | real                   |
| `async groups() -> Vec<GroupSummary>`                                         | `groups()`                                   | `groups()`                                   | real                   |
| `subscribe_groups(listener) -> Subscription`                                  | `subscribeGroups(listener:)`                 | `subscribeGroups(listener)`                  | real                   |
| `async group(group_id) -> GroupDetails`                                       | `group(groupId:)`                            | `group(groupId)`                             | real                   |
| `async create_group(name, member_ids) -> String`                              | `createGroup(name:memberIds:)`               | `createGroup(name, memberIds)`               | real                   |
| `async add_group_members(group_id, user_ids)`                                 | `addGroupMembers(groupId:userIds:)`          | `addGroupMembers(groupId, userIds)`          | real                   |
| `async rename_group(group_id, name)`                                          | `renameGroup(groupId:name:)`                 | `renameGroup(groupId, name)`                 | real                   |
| `async leave_group(group_id)`                                                 | `leaveGroup(groupId:)`                       | `leaveGroup(groupId)`                        | real                   |
| `async group_inbox(group_id) -> Vec<InboxItem>`                               | `groupInbox(groupId:)`                       | `groupInbox(groupId)`                        | real                   |
| `subscribe_group_inbox(group_id, listener) -> Subscription`                   | `subscribeGroupInbox(groupId:listener:)`     | `subscribeGroupInbox(groupId, listener)`     | real                   |
| `async conversation_encryption(ConversationTarget) -> ConversationEncryption` | `conversationEncryption(target:)`            | `conversationEncryption(target)`             | real                   |
| `async enqueue_group_send(GroupSendRequest) -> String`                        | `enqueueGroupSend(request:)`                 | `enqueueGroupSend(request)`                  | real                   |
| `async safety_status() -> SafetyStatus`                                       | `safetyStatus()`                             | `safetyStatus()`                             | real                   |
| `async accept_content_policy()`                                               | `acceptContentPolicy()`                      | `acceptContentPolicy()`                      | real                   |
| `async blocked_users() -> Vec<BlockedUser>`                                   | `blockedUsers()`                             | `blockedUsers()`                             | real                   |
| `async block_user(user_id)`                                                   | `blockUser(userId:)`                         | `blockUser(userId)`                          | real                   |
| `async unblock_user(user_id)`                                                 | `unblockUser(userId:)`                       | `unblockUser(userId)`                        | real                   |
| `async report_user(ReportRequest)`                                            | `reportUser(report:)`                        | `reportUser(report)`                         | real                   |
| `content_policy_version() -> String` (free function)                          | `contentPolicyVersion()`                     | `contentPolicyVersion()`                     | real                   |
| `async register_push_token(PushRegistration) -> String`                       | `registerPushToken(registration:)`           | `registerPushToken(registration)`            | real                   |
| `async unregister_push_token(expo_push_token)`                                | `unregisterPushToken(expoPushToken:)`        | `unregisterPushToken(expoPushToken)`         | real                   |
| `async notification_preferences() -> NotificationPreferences`                 | `notificationPreferences()`                  | `notificationPreferences()`                  | real                   |
| `async set_notification_preferences(NotificationPreferences)`                 | `setNotificationPreferences(preferences:)`   | `setNotificationPreferences(preferences)`    | real                   |
| `async refresh_for_notification(NotificationTarget)`                          | `refreshForNotification(target:)`            | `refreshForNotification(target)`             | real                   |
| `parse_notification(payload_json) -> NotificationTarget?` (free function)     | `parseNotification(payload:)`                | `parseNotification(payload)`                 | real                   |
| `inbox_counts() -> InboxCounts`                                               | `inboxCounts()`                              | `inboxCounts()`                              | real                   |
| `subscribe_inbox_counts(listener) -> Subscription`                            | `subscribeInboxCounts(listener:)`            | `subscribeInboxCounts(listener)`             | real                   |
| `async sent_whisps() -> Vec<SentWhisp>`                                       | `sentWhisps()`                               | `sentWhisps()`                               | real                   |
| `async enqueue_send(SendRequest) -> String`                                   | `enqueueSend(request:)`                      | `enqueueSend(request)`                       | real                   |
| `async outbox() -> Vec<OutboxItem>`                                           | `outbox()`                                   | `outbox()`                                   | real                   |
| `async retry_send(job_id)`                                                    | `retrySend(jobId:)`                          | `retrySend(jobId)`                           | real                   |
| `async dismiss_send(job_id)`                                                  | `dismissSend(jobId:)`                        | `dismissSend(jobId)`                         | real                   |
| `async advance_send(job_id) -> SendStep`                                      | `advanceSend(jobId:)`                        | `advanceSend(jobId)`                         | real                   |
| `async report_send_interruption(job_id, SendInterruption) -> SendStep`        | `reportSendInterruption(jobId:reason:)`      | `reportSendInterruption(jobId, reason)`      | real                   |
| `record_transfer_result(tag, TransferOutcome)`                                | `recordTransferResult(transferTag:outcome:)` | `recordTransferResult(transferTag, outcome)` | real                   |
| `async refresh_inbox() -> Vec<InboxItem>`                                     | `refreshInbox()`                             | `refreshInbox()`                             | real                   |
| `async start_live_updates() -> Subscription`                                  | `startLiveUpdates()`                         | `startLiveUpdates()`                         | real                   |
| `async open_whisp(delivery_id) -> OpenedWhisp`                                | `openWhisp(deliveryId:)`                     | `openWhisp(deliveryId)`                      | real                   |
| `async confirm_unviewed(delivery_id)`                                         | `confirmUnviewed(deliveryId:)`               | `confirmUnviewed(deliveryId)`                | real                   |
| `async acknowledge_viewed(delivery_id)`                                       | `acknowledgeViewed(deliveryId:)`             | `acknowledgeViewed(deliveryId)`              | real                   |
| `async release_whisp(delivery_id)`                                            | `releaseWhisp(deliveryId:)`                  | `releaseWhisp(deliveryId)`                   | real                   |
| `purge_plaintext()`                                                           | `purgePlaintext()`                           | `purgePlaintext()`                           | real                   |
| `core_version() -> String` (free function)                                    | `coreVersion()`                              | `coreVersion()`                              | real                   |

Every method is implemented; none returns `NotImplemented` any more (the case
stays in `CoreError` so the bindings do not change).

### Types

- `SessionState`: `Unknown` (before `restoreSession`) | `SignedOut` | `SignedIn(account)`.
- `Account { id, name, imageUrl?, discordUsername? }`.
- `AuthProvider`: `Discord`.
- `SignInRequest { authorizeUrl, callbackScheme }`.
- `DeviceInfo { deviceId }`.
- `RegisteredDevice { id, name?, createdAt, isCurrent }`.
- `EncryptionResetPreview { deviceId?, unsentWhisps: UInt32 }`.
- `DiscordProfile { name, username?, avatarUrl?, cosmetics?, needsRefresh }`;
  `DiscordCosmetics { bannerUrl?, accentColor: UInt32? (0xRRGGBB), avatarDecorationUrl?,
guildTag: GuildTag { tag, badgeUrl? }?, nameplateUrl?, badges: [String], lastSyncedAt }`;
  `ProfileRefresh`: `Force` | `IfStale`.
- `Friend { id, name, imageUrl?, streak: UInt32, discordId?, streakExpiresAt?,
bothSentToday, unreadCount: UInt32, activity: FriendActivity?, encryptionReady }`.
  `encryptionReady` is false for friends on app versions that cannot receive
  whisps yet (no active encryption device): label them "Needs update" and keep
  them out of the send picker (default `true`, also when an older server omits it).
- `FriendActivity`: `Sending(mediaKind, state: PendingSendState)` | `SendFailed(mediaKind, failure: FailureReason)` |
  `Sent(mediaKind?, at, opened)` | `Received(mediaKind?, at, unread)`;
  `PendingSendState`: `Uploading` | `Retrying` | `Blocked`.
- `UserSearchResult { id, name, imageUrl?, relationship }`; `Relationship`: `None` | `Friend` | `RequestPending`.
- `FriendRequest { requestId, fromUserId, fromName }`.
- `GroupSummary { id, name, memberCount, memberAvatars: [GroupMemberAvatar { userId, imageUrl?, name? }],
lastMessageAt?, lastSentByMe, unreadCount }`. `GroupMemberAvatar.name` is for
  member initials: the server's name when `groups.list` sends one, else the
  friend list or your own account; `nil` otherwise (draw a generic person, not
  the group name).
- `GroupDetails { id, name, createdById, members: [GroupMember { id, name, imageUrl?, discordId? }] }`.
- `ConversationTarget`: `Direct(userId)` | `Group(groupId)`.
- `ConversationEncryption`: `NotEstablished` | `Classical` | `PostQuantum` |
  `Downgraded(classicalUserIds)`. See "Post-quantum encryption".
- `GroupSendRequest { sourcePath, mediaKind, groupId }`.
- `SafetyStatus`: `Allowed` | `AcceptanceRequired(policyVersion)` | `Suspended` | `Unavailable`.
- `BlockedUser { id, name, imageUrl? }`; `ReportRequest { userId, reason, details }`;
  `ReportReason`: `Spam` | `Harassment` | `SexualContent` | `ChildSafety` | `Violence` | `Other`.
- `PushRegistration { deviceToken, service, installationId, appId, expoProjectId }`;
  `PushService`: `Apns(environment: ApnsEnvironment)` | `Fcm`; `ApnsEnvironment`: `Development` | `Production`.
- `NotificationPreferences { messages, friendActivity }`.
- `NotificationTarget`: `Whisp(senderId, deliveryId?)` | `GroupWhisp(groupId)` |
  `FriendRequest(requestId?)` | `FriendAccepted`.
- `InboxCounts { directUnread, groupUnread, friendRequests }` (all `UInt32`).
- `SentWhisp { messageId, groupId?, sentAt, mediaKind?, openedByAll }`.
- `MediaKind`: `Photo` | `Video`.
- `SendRequest { sourcePath, mediaKind, recipientIds }` (1 to 100 friend IDs, absolute path).
- `OutboxItem { jobId, mediaKind, recipientIds, createdAt: Date/Instant, status, groupId?,
recipients: [RecipientDelivery] }`.
- `OutboxStatus`: `Sending(lastError?, lastFailure: FailureReason?)` |
  `Blocked(reason, failure: FailureReason)` | `Sent` | `Failed(reason, failure: FailureReason)`.
  `lastError` and `reason` are diagnostic (log them); word the UI from the
  `FailureReason`.
- `RecipientDelivery { userId, status: RecipientStatus }`, one per direct
  recipient in `recipientIds` order (empty for group whisps).
  `RecipientStatus`: `Pending` (job not finished) | `Delivered` | `Skipped`
  (the job finished without them: they cannot receive encrypted whisps yet
  when the job is `Sent`, or the whole send `Failed`).
- `FailureReason`: `Offline` | `SignedOut` | `SharingRestricted` |
  `DeviceUnavailable` | `RecipientUpdateRequired` | `RecipientsChanged` |
  `Expired` | `AlreadyViewed` | `SentBeforeDevice` | `Rejected` |
  `ServerUnavailable` | `Compression` | `Storage` | `Unknown`. Stable reasons from the server
  (`error.data.reason`) and from `whisp_mls` send jobs, matching the Expo app's
  `FailureCopy`.
- `SendStep`: `Compress(mediaKind, sourcePath, outputPath)` | `Upload(transfer)` |
  `AwaitDeliveryConfirmation` | `Continue` | `RetryLater(reason)` | `Blocked(reason)` |
  `Sent` | `Failed(reason)`.
- `UploadTransfer { tag, jobId, method ("PUT"), url, headers: [HttpHeader], bodyPath }`.
- `TransferOutcome`: `Completed(httpStatus)` | `TransportError`.
- `SendInterruption`: `Compression` | `Transfer` | `Storage`.
- `InboxItem { deliveryId, messageId, senderId, senderName?, receivedAt, mediaKind?, groupId? }`.
- `OpenedWhisp { deliveryId, messageId, senderId, mediaKind, plaintextPath, groupId?, durationMs: UInt64? }`.

Fields added after the first release (`Friend` beyond `streak`, `groupId`,
`durationMs`, `OutboxItem.recipients`, `Sending.lastFailure`) have defaults in the generated Swift initializers and Kotlin
constructors, so existing construction sites keep compiling.

Timestamps are `Date` (Swift) and `java.time.Instant` (Kotlin). IDs are strings.
Swift enum cases are lowerCamelCase (`.signedIn(account:)`, `.photo`); Kotlin
plain enums are SCREAMING_CASE (`MediaKind.PHOTO`) and enums with data are
sealed classes (`SessionState.SignedIn(account)`, `SendStep.Continue`).

## Errors

Every throwing call throws `CoreError` (Swift) / `CoreException` (Kotlin).
Switch on the case; never parse text.

| Case                                          | Meaning                                                                                                                                                                                                                                                                                                        | Typical handling                                                     |
| --------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------- |
| `NotSignedIn`                                 | No stored session                                                                                                                                                                                                                                                                                              | Show sign-in; workers stop                                           |
| `Unauthorized`                                | Server rejected the session; Rust already cleared it and published `SignedOut` (a 401 for a session that was replaced meanwhile is `AccountChanged` instead)                                                                                                                                                   | Show sign-in; outbox preserved                                       |
| `Network(reason)`                             | No usable response                                                                                                                                                                                                                                                                                             | Offer retry; workers reschedule                                      |
| `Server(operation, status, reason, failure?)` | Non-2xx other than 401. `failure` is the server's stable `FailureReason` when it sent one (for example `AlreadyViewed` when opening a whisp viewed on another device). `openWhisp` also answers `Server(412, AlreadyViewed)` itself for a whisp this device showed whose read the server has not confirmed yet | Word the UI from `failure` when set, else show `reason`; retry later |
| `SignInFailed(reason)`                        | OAuth callback unusable (provider error, missing cookie)                                                                                                                                                                                                                                                       | Restart sign-in                                                      |
| `ProtocolFailure(operation, reason)`          | Malformed or unauthenticated data, MLS failure                                                                                                                                                                                                                                                                 | Show message; report                                                 |
| `Storage(operation, reason)`                  | File system / secure storage failure; data on disk kept                                                                                                                                                                                                                                                        | Show message; check free space                                       |
| `ProtectedDataUnavailable`                    | Keychain/Keystore locked                                                                                                                                                                                                                                                                                       | Retry after unlock; workers reschedule                               |
| `AccountChanged(operation)`                   | Account, session, or device changed mid-operation; the stale result was dropped, not published                                                                                                                                                                                                                 | Retry on the current account                                         |
| `InvalidInput(field, requirement)`            | Caller bug or bad config, rejected before side effects                                                                                                                                                                                                                                                         | Fix the call                                                         |
| `NotFound(what)`                              | Job, delivery, or opened whisp is gone                                                                                                                                                                                                                                                                         | Refresh the list                                                     |
| `NotImplemented(operation)`                   | No longer returned (kept for binding stability)                                                                                                                                                                                                                                                                | Treat like `ProtocolFailure`                                         |

Swift error cases keep UniFFI's UpperCamelCase (`CoreError.NotSignedIn`,
`.Network(reason:)`). `error.localizedDescription` and `"\(error)"` return the
Rust `Display` text (via `CoreError+Description.swift`), which is
user-presentable and never contains cookies, keys, signed URLs, or raw server
bodies. Kotlin: `e.toString()` returns that text; `e.message` lists the fields
(`operation=..., reason=...`) and suits logs.

`SecureStore` implementations throw `SecureStoreError.Locked` /
`SecureStoreException.Locked()` for a locked device and `Failure(reason)` for
anything else. Rust maps them to `ProtectedDataUnavailable` and `Storage`.

## Observation

`subscribeSession` delivers the current state before it returns (right after
a delivery already in progress, if any), then every distinct change. `subscribeOutbox` / `subscribeInbox` replay the last
snapshot if Rust has one, then deliver full snapshots whenever contents change;
`outbox()` and `refreshInbox()` load and publish snapshots. Every send call
(`enqueueSend`, `advanceSend`, `reportSendInterruption`, `retrySend`,
`dismissSend`) publishes a fresh outbox snapshot (oldest first) and
recomputes friend rows;
`confirmUnviewed` removes the item from the inbox snapshot, and a
`refreshInbox` that fetched before the acknowledgment (or a server that still
lists it) never republishes it, also after a relaunch while its view receipt
is pending (if the account changed while it was recorded, the new account's
snapshots are left alone).
The set of acknowledged deliveries stays small: the first `refreshInbox`
fetched after an acknowledgment that no longer lists the delivery retires it. Sign-out, a
server-rejected session, and switching accounts publish empty snapshots on
every channel (friends, requests, groups, and zero counts too). The `Subscription`
stays active until `cancel()`, or until its last reference is released (Swift
`deinit`, Kotlin `close()`). Keep it in the view model.

Swift (`AsyncStream` bridge):

```swift
import WhispCore

private final class SessionForwarder: SessionListener {
  let continuation: AsyncStream<SessionState>.Continuation
  init(_ continuation: AsyncStream<SessionState>.Continuation) { self.continuation = continuation }
  func onSessionChanged(state: SessionState) { continuation.yield(state) }
}

extension WhispCore {
  func sessionStates() -> AsyncStream<SessionState> {
    AsyncStream { continuation in
      let subscription = subscribeSession(listener: SessionForwarder(continuation))
      continuation.onTermination = { _ in subscription.cancel() }
    }
  }
}

@Observable @MainActor
final class RootModel {
  var session: SessionState = .unknown
  func observe(_ core: WhispCore) async {
    for await state in core.sessionStates() { session = state }
  }
}
```

Kotlin (`callbackFlow` into `StateFlow`):

```kotlin
fun WhispCore.sessionStates(): Flow<SessionState> = callbackFlow {
    val subscription = subscribeSession(object : SessionListener {
        override fun onSessionChanged(state: SessionState) { trySend(state) }
    })
    awaitClose { subscription.close() }
}

class RootViewModel(core: WhispCore) : ViewModel() {
    val session: StateFlow<SessionState> = core.sessionStates()
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionState.Unknown)
}
```

## Secure storage

Native implements `SecureStore { get(key) -> bytes?, set(key, bytes), delete(key) }`.
Rust owns the keys (`whisp.core.session.v1` for the session,
`whisp.core.mls.v1.<base64url(user id)>` for MLS storage keys) and their
contents. `delete` of a missing key succeeds; `set` replaces atomically.

Requirements, identical on both platforms: device-only, never backed up, never
synced, and **readable while the device is locked once it has been unlocked
after boot**. Background sends (iOS BGProcessingTask and background URLSession
relaunches, Android WorkManager) usually run with the screen locked and must
read the session and the MLS storage key to confirm delivery.

- iOS: `kSecClassGenericPassword` with
  `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`. Throw `Locked` on
  `errSecInteractionNotAllowed`, which then only happens before the first
  unlock after boot.
- Android (parity requirement): values encrypted with an Android Keystore
  AES-GCM key and stored in private credential-encrypted app storage with
  backups disabled. The Keystore key for the session and MLS storage values
  must be usable after first unlock: do **not** call
  `setUnlockedDeviceRequired(true)`, and do not set
  `setUserAuthenticationRequired(true)` or an authentication validity window.
  Throw `Locked` only for `UserNotAuthenticatedException` or when credential
  storage is unavailable (before first unlock, direct boot).

```swift
final class KeychainStore: SecureStore {
  private let service = "whisp.core"
  func get(key: String) throws -> Data? { /* SecItemCopyMatching; nil on errSecItemNotFound;
    throw SecureStoreError.Locked on errSecInteractionNotAllowed */ }
  func set(key: String, value: Data) throws { /* SecItemUpdate, else SecItemAdd */ }
  func delete(key: String) throws { /* SecItemDelete; ignore errSecItemNotFound */ }
}
```

```kotlin
class KeystoreStore(context: Context) : SecureStore {
    override fun get(key: String): ByteArray? = TODO("decrypt with the Keystore key")
    override fun set(key: String, value: ByteArray) = TODO("encrypt and write atomically")
    override fun delete(key: String) = TODO("remove; missing is fine")
}
```

## Sign-in (Better Auth expo flow)

Mirrors `@better-auth/expo` 1.6 as used by the Expo app
(`apps/expo/src/utils/auth.ts`, removed with the Expo app and kept in git
history, and `packages/auth/src/expo-oauth-proxy.ts`):

1. `beginSignIn(.discord)`: Rust POSTs `/api/auth/sign-in/social`
   (`{provider: "discord", callbackURL: "<scheme>://auth/callback/<attempt>"}` with headers
   `expo-origin: <scheme>://`, `x-skip-oauth-proxy: true`,
   `x-whisp-auth-client: 1.6`), keeps any Better Auth `Set-Cookie` (OAuth state)
   in memory, and returns `authorizeUrl` =
   `<base>/api/auth/expo-authorization-proxy?authorizationURL=<provider url>[&oauthState=...]`.
   A preview server answers `browserHandoff: false`; `authorizeUrl` is then the
   provider URL itself, because the OAuth proxy carries the state in it (and
   Vercel denies the handoff on `*.vercel.app` hosts). Better Auth accepts any path under a trusted custom scheme (`whisp://`,
   `whisp-preview://`); only the scheme matters to the native web session.
2. Native opens `authorizeUrl` in `ASWebAuthenticationSession`
   (`callbackURLScheme: callbackScheme`, `prefersEphemeralWebBrowserSession = false`)
   or a Custom Tab with an intent filter for `callbackScheme`.
3. The server redirects to the callback URL with `?cookie=<Set-Cookie header>`.
   Rust generates a fresh random UUID for each attempt and checks the returned
   scheme, host and path before accepting the cookie. Native
   passes that URL to `completeSignIn(callbackUrl:)`. Rust merges the cookie
   into its jar (same rules as the Expo client's `getSetCookie`: `Max-Age <= 0`
   or a past `Expires` deletes, values are percent-decoded), fetches
   `/api/auth/get-session`, persists the session through `SecureStore`,
   publishes `SignedIn`, and returns the `Account`. A callback with `error=`, a
   foreign scheme, no `cookie`, or a session the server does not recognize
   fails with `SignInFailed` and stores nothing.
4. User cancellation is native-only: just don't call `completeSignIn`.

### Development sign-in

`signInWithDevSession(sessionToken:)` signs in without OAuth, for simulators,
emulators, and devices pointed at a local dev server with a session created
locally (for example by a seed script). `sessionToken` is the **signed** Better
Auth session cookie value, `<token>.<signature>` (raw or percent-encoded), as a
browser would hold it; an unsigned token is rejected by `get-session`.

It only runs when the config uses `TransportSecurity.AllowCleartextForDevelopment`
**and** the `api_base_url` host is loopback (`127.0.0.0/8`, `::1`,
`localhost`), the Android emulator host `10.0.2.2`, or a private network
address (`10/8`, `172.16/12`, `192.168/16`, IPv6 `fc00::/7`). Otherwise it
throws `InvalidInput(field: "transport_security" | "api_base_url")` before any
I/O, so release builds (`RequireHttps`) can never use it. A token containing
spaces, `;`, `,`, quotes, or backslashes throws `InvalidInput(field: "session_token")`.

Rust stores the value under Better Auth's session cookie name for that origin
(`better-auth.session_token` for `http://`, `__Secure-better-auth.session_token`
for `https://`, matching Better Auth when the server's `baseURL` is the same
origin), then proceeds exactly like `completeSignIn`: `get-session` with that
cookie, merge refreshed cookies, persist through `SecureStore` (replacing any
stored session), publish `SignedIn`, return the `Account`. A token the server
does not recognize throws `SignInFailed` and stores nothing. It does not need
or consume a pending `beginSignIn`. Native apps should expose it only in debug
builds.

`completeSignIn` is one-shot: it only succeeds for the sign-in most recently
started by `beginSignIn` in this process, within 10 minutes. A matching
callback consumes it, even if the cookie is unusable. A stale callback leaves
the current attempt intact in the core. A callback without a pending sign-in fails with
`SignInFailed`. Native must forward a callback URL only while its own web auth
session is pending (iOS: the URL `ASWebAuthenticationSession` returns; Android:
a `<callbackScheme>://` intent received while the Custom Tab sign-in it
launched is outstanding). Never forward arbitrary deep links: a crafted
`whisp://...?cookie=` link must not be able to sign the user into another
account.

```swift
// @Environment(\.webAuthenticationSession) private var webAuthenticationSession
let request = try await core.beginSignIn(provider: .discord)
guard let url = URL(string: request.authorizeUrl) else { return }
let callback = try await webAuthenticationSession.authenticate(
  using: url, callbackURLScheme: request.callbackScheme, preferredBrowserSession: .shared)
let account = try await core.completeSignIn(callbackUrl: callback.absoluteString)
```

```kotlin
val request = core.beginSignIn(AuthProvider.DISCORD)
CustomTabsIntent.Builder().build().launchUrl(activity, request.authorizeUrl.toUri())
// In the activity receiving the <callbackScheme>:// intent, only while the
// sign-in launched above is still pending (otherwise ignore the intent):
val account = core.completeSignIn(intent.data.toString())
```

## Sending

Foreground:

```swift
let jobId = try await core.enqueueSend(request: SendRequest(
  sourcePath: captureURL.path, mediaKind: .photo, recipientIds: selectedFriendIds))
SendScheduler.shared.schedule(jobId: jobId) // BGProcessingTask + immediate foreground run
```

```kotlin
val jobId = core.enqueueSend(SendRequest(capture.absolutePath, MediaKind.PHOTO, selectedIds))
SendWorker.enqueue(context, jobId) // unique WorkManager work "whisp-send-$jobId"
```

`enqueueSend` copies and fsyncs the capture before returning; native may delete
its file afterwards. The job then lives in `app_data_dir` until `dismissSend`.

### Worker loop

Native workers call `advanceSend(jobId)` repeatedly and act on each step.
Rust persists a checkpoint before returning each step.

| Step                                          | Native action                                                                                                                                                                                                                                                              |
| --------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `Compress(mediaKind, sourcePath, outputPath)` | Compress (photo: oriented JPEG max 1280 px, quality 0.82, metadata stripped; video: 720p MP4, metadata stripped) into `outputPath + ".partial"`, fsync, rename to `outputPath`, then `advanceSend`. On failure `reportSendInterruption(.compression)` and act on its step. |
| `Upload(transfer)`                            | Start `transfer` (below). When it ends, `recordTransferResult(transfer.tag, outcome)`, then `advanceSend`.                                                                                                                                                                 |
| `AwaitDeliveryConfirmation`                   | Sleep 250 ms, 500 ms, 1 s calling `advanceSend` between; after that, return to OS scheduling (retry).                                                                                                                                                                      |
| `Continue`                                    | Call `advanceSend` immediately.                                                                                                                                                                                                                                            |
| `RetryLater(reason)`                          | Stop; reschedule with OS backoff.                                                                                                                                                                                                                                          |
| `Blocked(reason)`                             | Stop; wait for the user to `retrySend`.                                                                                                                                                                                                                                    |
| `Sent` / `Failed(reason)`                     | Stop. Outbox shows the result; UI calls `dismissSend`.                                                                                                                                                                                                                     |

Errors from worker calls: `ProtectedDataUnavailable` and `Network` mean
reschedule; `NotSignedIn` / `Unauthorized` mean stop until sign-in; `NotFound`
means the job is gone (stop); anything else means
`reportSendInterruption(jobId, .storage)` and stop.

Server failures inside a send step do not throw: `whisp_mls` records them and
`advanceSend` returns `RetryLater` (connection loss, 408/409/425/429/5xx),
`Blocked` (401/403/412, missing keys; call `retrySend` after the user acts), or
`Failed` (400/404/410/413/422, or 24 h expiry). Signing in again releases that
account's `Blocked` sends whose failure is `SignedOut` before `SignedIn` is
published, so they need no `retrySend`. The outbox carries a `FailureReason` for
each (`Sending.lastFailure`, `Blocked.failure`, `Failed.failure`).

Partial delivery: a direct send goes to every friend who can receive encrypted
whisps now (`mls.prepare` reports per-conversation readiness) and skips the
rest instead of pausing the whole send; the server asks skipped friends to
update whisp. The job ends `Sent` with those friends `Skipped` in
`OutboxItem.recipients` (their friend row shows
`SendFailed(failure: RecipientUpdateRequired)`), or `Failed(RecipientUpdateRequired)`
when nobody could receive it (nothing is uploaded). Group sends still need
every member. To retry the paused sends to one friend (the Expo "Send paused ·
Tap to retry" row), call `retrySend` for each `Blocked` direct job whose
`recipientIds` contains them. `advanceSend` first applies a recorded transfer receipt: a 2xx
`Completed` moves the job to delivery confirmation; anything else returns
`RetryLater` and the next run reauthorizes and re-uploads. `Upload` steps are
returned again (same tag and body file) while a transfer is unconfirmed, so
native must skip a transfer whose tag is already in flight.

Transfers: send `transfer.method` (`PUT`) to `transfer.url` with exactly
`transfer.headers` and the file at `transfer.bodyPath` as the body. Do not follow
redirects; do not log the URL. Rust decides success from the status code.

- iOS: `URLSession(configuration: .background(withIdentifier: "whisp.chat.send.transfer"))`,
  `uploadTask(with:fromFile:)`, `taskDescription = transfer.tag`. Before starting,
  skip if a task with that description already exists. In
  `urlSession(_:task:didCompleteWithError:)`, read the tag from
  `task.taskDescription` and call
  `core.recordTransferResult(transferTag: tag, outcome: error == nil ? .completed(httpStatus: status) : .transportError)`;
  it needs no Keychain access, so it works while locked. Then schedule a run.
- Android: inside a foreground `CoroutineWorker` (type `dataSync`), stream the
  file with `HttpURLConnection` and fixed-length streaming mode, then record the
  result and continue the loop.

```kotlin
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val core = (applicationContext as WhispApplication).container.core
        val jobId = inputData.getString("jobId") ?: return Result.failure()
        return try {
            run(core, jobId)
        } catch (e: CoreException.ProtectedDataUnavailable) {
            Result.retry()
        } catch (e: CoreException.Network) {
            Result.retry()
        } catch (e: CoreException.NotSignedIn) {
            Result.success()
        }
    }

    private suspend fun run(core: WhispCore, jobId: String): Result {
        var confirmations = 0
        while (true) {
            when (val step = core.advanceSend(jobId)) {
                is SendStep.Compress -> try {
                    compress(step.mediaKind, step.sourcePath, step.outputPath)
                } catch (e: IOException) {
                    return outcome(core.reportSendInterruption(jobId, SendInterruption.COMPRESSION))
                }
                is SendStep.Upload -> core.recordTransferResult(step.transfer.tag, upload(step.transfer))
                SendStep.AwaitDeliveryConfirmation -> {
                    if (confirmations == 3) return Result.retry()
                    delay(250L shl confirmations++)
                }
                SendStep.Continue -> Unit
                else -> return outcome(step)
            }
        }
    }

    private fun outcome(step: SendStep) =
        if (step is SendStep.RetryLater) Result.retry() else Result.success()
}
```

```swift
func run(jobId: String, core: WhispCore) async throws -> Bool { // true = finished
  var confirmations = 0
  while true {
    switch try await core.advanceSend(jobId: jobId) {
    case let .compress(mediaKind, sourcePath, outputPath):
      do { try await Compressor.compress(mediaKind, from: sourcePath, to: outputPath) }
      catch { _ = try await core.reportSendInterruption(jobId: jobId, reason: .compression); return false }
    case let .upload(transfer):
      try TransferQueue.shared.start(transfer)  // background URLSession; resumes later
      return false
    case .awaitDeliveryConfirmation:
      guard confirmations < 3 else { return false }
      try await Task.sleep(for: .milliseconds(250 << confirmations)); confirmations += 1
    case .continue: continue
    case .retryLater, .blocked: return false
    case .sent, .failed: return true
    }
  }
}
```

iOS scheduling mirrors the retired Expo native sender (`WhispSendManager.swift`
in the former React Native bridge): a
`BGProcessingTaskRequest` (`whisp.chat.send`, requires network) as a safety net,
an immediate run inside `beginBackgroundTask` when enqueued in the foreground,
and a short foreground retry for `RetryLater` / pending confirmation. Android
mirrors `WhispSendWorker.kt`: unique work per job, network constraint,
exponential backoff, `REPLACE` on explicit user retry.

### Post-quantum encryption

Sends use hybrid post-quantum MLS (`MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519`,
codepoint `0x004F`) whenever the server selects it; there is no native API or
setting for it. Design: `docs/native/pq-mls.md`.

- `prepareDevice` keeps two KeyPackage inventories (classical `1` and
  post-quantum `79`) and one last-resort KeyPackage per suite (reused by the
  server once that suite's one-time keys run out, so an idle device stays
  reachable; renewed a week before its 30-day expiry). Publishing a
  post-quantum KeyPackage is what makes the server treat this device as
  PQ-capable, so call `prepareDevice` at launch and sign-in as before.
- Post-quantum KeyPackages are published only when the server lists `79` in
  `mls.capabilities`. A server without that procedure (404, for example an API
  rolled back to before post-quantum support) gets classical KeyPackages only,
  because it would store PQ ones as classical.
- `mls.prepare` picks each conversation's suite: post-quantum whenever every
  current device of every member (including the sender's other devices) is
  PQ-capable, classical otherwise (any Expo device keeps a conversation
  classical). Running out of PQ keys never downgrades: a PQ conversation only
  claims PQ keys (one-time first, then the PQ last-resort key), and a friend
  without any is skipped like any friend who cannot receive yet. An existing
  classical conversation is replaced by a PQ one on the next send once
  everyone is ready. The send job creates the group with the suite the
  operation names and refuses a local group of another suite.
- Downgrade protection is pinned per device: every device this device ever
  shared a PQ group with is remembered, and it refuses to create a classical
  group whose devices are all remembered (only a device that was never in a
  PQ group can be classical-only). Removing a member or starting a new group
  over the same devices does not reopen a downgrade. The send stops with
  `SendStep.Blocked` (local state kept, nothing published); the server
  likewise refuses a reported downgrade of an existing PQ member (`412`, also
  `Blocked`).
- `conversationEncryption(target)` returns the current protection of a direct
  (`ConversationTarget.Direct(userId)`) or group conversation
  (`mls.encryption`): `PostQuantum`, `Classical`, `NotEstablished` (no
  encrypted conversation yet, or you are not in the group), or
  `Downgraded(classicalUserIds)` when a legitimately added classical-only
  device of those users replaced a PQ conversation (for example "bea's other
  device uses an older whisp"). A downgrade shows until that conversation is
  replaced again, then reads `Classical`. Load it when a friend or group screen
  opens and after a send; a server without post-quantum support answers
  `Server(404)`, so show nothing then.
- A peer cannot drain this device's one-time KeyPackages: the server gives one
  user at most 8 of one device per day, then only its last-resort key.

## Receiving

```swift
let items = try await core.refreshInbox()            // also published to subscribers
let opened = try await core.openWhisp(deliveryId: item.deliveryId)
try await core.confirmUnviewed(deliveryId: opened.deliveryId)
// display URL(fileURLWithPath: opened.plaintextPath)
try await core.acknowledgeViewed(deliveryId: opened.deliveryId) // after first frame / ready to play
try await core.releaseWhisp(deliveryId: opened.deliveryId)      // on close or background
```

```kotlin
val opened = core.openWhisp(item.deliveryId)
core.confirmUnviewed(opened.deliveryId)
// display File(opened.plaintextPath) with Coil / ExoPlayer
core.acknowledgeViewed(opened.deliveryId)
core.releaseWhisp(opened.deliveryId)
```

An inbox refresh can prefetch the oldest unread attachment from each of the
most recent conversations. It keeps at most two encrypted files in memory,
each limited to 6 MiB and eight seconds. It skips legacy plaintext. No cookies
are sent. A missing or oversized file falls back to the normal download.

`openWhisp` reauthorizes the delivery online and prepares a private file under
`cache_dir/whisp-plaintext`. The viewer can prepare one item ahead. Call
`confirmUnviewed` immediately before **every** reveal, including the first item.
Only a successful claim permits display. A losing viewer drops the prepared
copy and shows "Already opened". A failed request never permits display.

Call `acknowledgeViewed` after the first frame. Always call `releaseWhisp` when
leaving the item or backgrounding, including for unseen prepared items.
`purgePlaintext` removes leftover files on launch.

### Resharing keys

A whisp's key (its MLS descriptor) reaches the devices in the conversation
when it is sent. A recipient's device added later (a new phone, a reinstall,
an encryption reset) is not one of them. Nobody sees a whisp they cannot
open: `refreshInbox`, `friends()`, `groups()` and `groupInbox` pass this device
to `messages.inbox`, `friends.list`, `groups.list` and `groups.inbox`
(`deviceId`, read from the device manifest), which leave such whisps out of the
inbox, friend rows (an unread one is not shown as received), group inboxes and
unread counts until their key arrives. Opening one anyway (a stale list) fails
with `Server(412, SentBeforeDevice)`; apps show "Not ready yet" without Try
again.

Push notifications follow the same rule. `registerPushToken` names this
install's encryption device once it exists (`push_token.deviceId`, migration
`0013_push_token_device`), and a new-whisp push goes only to devices that can
open the whisp (plus registrations that name no device: the Expo app and older
clients). When a reshare reaches a device for the first time, that device gets
the "sent you a whisp" push then, so it is its first notification for that
whisp.

The sender sees the same truth. `friends.list` reports `lastSentDelivery`
when none of the friend's current devices can open the last whisp you sent
them: `waiting` while the sending device is active on the native app, which
shares the key on its next foreground (the row shows
`Sending(state: Delivering)`, "Sending"), and `undeliverable` once that device
was reset or removed, or for an Expo send (`SendFailed(NotDelivered)`, "Not
delivered").

The sending device fixes it. After a send is published, `whisp_mls` keeps its
descriptor (the media key, never the media) sealed under `held/`, and
`reshareSentKeys()` (apps call it after `prepareDevice()` on every foreground
activation) asks `mls.reshares` which of them a recipient still has unread
(the rest are deleted) and which a recipient's current device cannot read.
The device first filters the candidates to keys it holds locally, then attempts
up to 20 per activation. This keeps old Expo sends without local keys from
taking up the batch. Each key is shared in the scope's active conversation through
the normal send path with `reshare: true` (`beginSend`, `append`,
`publishApplication`), which adds the new devices first. The server records a
receipt per publication with the devices it reached, and `mls.delivery` points
each device at a publication it was in (the original first). A device that
holds no keys makes no request.

Keys are kept only while some recipient has the whisp unread, at most until
retention deletes the media (90 days). Whisps sent by the Expo app, or by a
device that was reset or removed, are never reshared: they stay hidden on the
new device and "Not delivered" for a native sender until they expire.

Joining is otherwise automatic. A friend's next send adds a recipient's new
device to the conversation, and a new device that sends first replaces the
conversation (new-device recovery in `mls.prepare`).

### View once

An updated viewer needs one online claim per delivery. The server records a
read at the claim, just before display. This works across the recipient's
devices even if two have already decrypted the same whisp. Each recipient
of a group whisp has a separate delivery.

1. `mls.delivery` authorizes preparation without consuming the delivery.
   `mls.claimView` checks the recipient, device and conversation again and
   atomically sets `readAt` and `viewClaim` only on an unread delivery.
2. A lost response can be retried once with the same device and random
   attempt ID. This ID exists only for the duration of `confirmUnviewed`.
   A different attempt receives `AlreadyViewed`. There is no offline fallback.
3. After the grant the core writes an account-scoped receipt under
   `app_data_dir/accounts/<account>/receipts/`, hides the row and updates counts
   before returning to the viewer. A crash or lost connection after the
   server commits can consume a whisp before its first frame. Playback errors
   can retry the same file while the viewer still holds it.
   If writing the receipt fails after a successful claim, the core remembers
   the view in memory, attempts `messages.markRead` for that account and still
   permits the granted view. Cleanup cannot rely on a persisted retry in this case.
4. `acknowledgeViewed` retires the key and sends `messages.markRead`, which
   clears the retry token and preserves the first read time. `releaseWhisp`
   deletes the plaintext and can finish the receipt if the display callback
   arrives late. Releasing a prepared item without claiming it leaves it unread.
5. Receipt processing retries on every `refreshInbox`, including after a restart.
   Once the viewer releases the file, `messages.cleanupIfAllRead` can remove
   remote media after the last recipient has read it. The receipt persists
   until key retirement, acknowledgment and cleanup have completed. Sign-out
   pauses retries until the same account signs in again.

Closing the viewer during the local checks releases its prepared file without
claiming the delivery. Once the claim starts, cancelling the caller leaves the
claim running. If the server grants it, the core finishes recording and hiding
the view and releases the file even if the viewer never receives the result.

Older builds can still reveal an item they prepared before another device
claimed it. Full cross-device enforcement requires every viewer to update.

## Observable state

Every channel replays its last value to a new subscriber (if one exists), then
delivers full snapshots on change. On a cold start, `restoreSession()` can seed
the direct inbox, friend rows, friend requests, groups and counts before the
first network call. The calls below refresh them in place.

The optional `cache_dir/inbox-v1.age` snapshot uses a random key kept with
this login in secure storage. The core checks the account and API origin,
ignores snapshots over 4 MiB or older than seven days and filters pending
view receipts from the direct inbox. The cache contains list metadata only.
Opening still requires a live server check. Sign-out removes the cache and
its key while preserving the separate send journal. A cache miss or failed
write never prevents sign-in, sending or the next refresh.

| Subscribe                 | Listener callback                    | Loaded by                                         | Also updated by                                          |
| ------------------------- | ------------------------------------ | ------------------------------------------------- | -------------------------------------------------------- |
| `subscribeSession`        | `onSessionChanged(state:)`           | `restoreSession`                                  | sign-in/out, 401s, `refreshDiscordProfile` (own)         |
| `subscribeOutbox`         | `onOutboxChanged(items:)`            | `outbox`                                          | every send call                                          |
| `subscribeInbox`          | `onInboxChanged(items:)`             | `refreshInbox`                                    | `confirmUnviewed`, `blockUser`                           |
| `subscribeFriends`        | `onFriendsChanged(friends:)`         | `friends`, `refreshInbox`                         | inbox and outbox changes, `removeFriend`, `blockUser`    |
| `subscribeFriendRequests` | `onFriendRequestsChanged(requests:)` | `friendRequests`                                  | accept/decline, `blockUser`                              |
| `subscribeGroups`         | `onGroupsChanged(groups:)`           | `groups`                                          | `renameGroup`, `leaveGroup`, acknowledging a group whisp |
| `subscribeInboxCounts`    | `onInboxCountsChanged(counts:)`      | any of `refreshInbox`, `groups`, `friendRequests` | all of the above                                         |

While a `startLiveUpdates()` subscription is held and an account is signed in,
the core checks `messages.listVersion` every 5 seconds. The first check runs
one interval after the call. When the version changes, the core refreshes
the inbox, friends, requests, and groups. It reads the version before loading
the lists, so changes during a refresh trigger another refresh on the next poll.
Pending receipts, an incomplete refresh, or another list update also trigger a
refresh. Older servers without list versions get a full refresh every poll.
If the version check loses its connection, the core still tries a refresh
when a receipt is pending or a minute has passed. This periodic refresh also
picks up profile and device changes, suspensions, retention changes for senders
and later group members, and sent whisps that become readable when a recipient
device acknowledges an invitation. Only user-initiated refreshes display errors.

`refreshInbox` publishes rows and counts before fetching missing photo or
video icons. It allows up to 100 ms for local lookups. A whisp with an unknown
`mediaKind` can already be opened. One background task fills in the missing
icons one conversation at a time without adding, removing, or reordering rows.
After a lost connection the next poll retries, even if the version is unchanged.
A whisp this device cannot verify keeps a generic icon until an explicit
`refreshInbox` or a notification refresh tries again.

Friend rows are derived in Rust (ported from Expo `useFriendRows`): server
streak and last-activity fields, unread direct whisps from the inbox snapshot,
and this device's outbox (a queued, retrying, blocked, or failed job to that
friend overrides the row; a sent job newer than the server's activity shows
`Sent(opened: false)`). The same listener-to-stream bridge shown above works
for every channel:

```swift
private final class FriendsForwarder: FriendsListener {
  let continuation: AsyncStream<[Friend]>.Continuation
  init(_ continuation: AsyncStream<[Friend]>.Continuation) { self.continuation = continuation }
  func onFriendsChanged(friends: [Friend]) { continuation.yield(friends) }
}
let friendRows = AsyncStream { continuation in
  let subscription = core.subscribeFriends(listener: FriendsForwarder(continuation))
  continuation.onTermination = { _ in subscription.cancel() }
}
```

```kotlin
fun WhispCore.counts(): Flow<InboxCounts> = callbackFlow {
    val subscription = subscribeInboxCounts(object : InboxCountsListener {
        override fun onInboxCountsChanged(counts: InboxCounts) { trySend(counts) }
    })
    awaitClose { subscription.close() }
}
```

## Friends

Mirrors `friends.*` and Expo `add-friends-panel.tsx`, `useFriendRows.ts`,
`useRemoveFriend.ts`. `friends()` fetches `friends.list` and publishes rows;
`refreshInbox()` refetches the list anyway (for sender names) and republishes.
`searchUsers` matches exact Discord usernames (case-insensitive, trimmed, 1 to
64 characters). `sendFriendRequest` succeeds silently when already friends or
already requested; `Server(403)` when the account is unavailable.
`acceptFriendRequest` and `declineFriendRequest` drop the request from the
snapshot (decline of a request that is no longer pending throws `NotFound`
after dropping it). `removeFriend` drops the row, also from a `friends()` or
`refreshInbox()` already in flight (a fetch started afterwards shows them again
if you become friends again); removing yourself is `InvalidInput(friend_id)`.

Friend codes: a QR code holds `whisp://add/<username>`. `addFriendLink(username:)`
builds it (a leading "@" dropped, percent-encoded; `nil` when no usable name is
left) and `parseAddFriendLink(link:)` reads the username back for `searchUsers`
(`nil` for any other link), so both apps read each other's codes.

Streaks: `streak` is 0 unless the server shows it (3 days or more);
`streakExpiresAt` is set only while the streak is at risk (show the hourglass
and the time left); `bothSentToday` means today is already safe.

```swift
let rows = try await core.friends()
let results = try await core.searchUsers(query: "bea")
if let match = results.first(where: { $0.relationship == .none }) {
  try await core.sendFriendRequest(userId: match.id)
}
let requests = try await core.friendRequests()
try await core.acceptFriendRequest(requestId: requests[0].requestId)
try await core.declineFriendRequest(requestId: requests[1].requestId)
try await core.removeFriend(friendId: rows[0].id)
switch rows[0].activity {
case let .sending(kind, state)?: showPending(kind, state)
case let .sendFailed(kind, failure)?: showFailed(kind, failure)
case let .sent(kind, at, opened)?: showSent(kind, at, opened)
case let .received(kind, at, unread)?: showReceived(kind, at, unread)
case nil: showNew()
}
```

```kotlin
val rows = core.friends()
val match = core.searchUsers("bea").firstOrNull { it.relationship == Relationship.NONE }
if (match != null) core.sendFriendRequest(match.id)
val requests = core.friendRequests()
core.acceptFriendRequest(requests[0].requestId)
core.declineFriendRequest(requests[1].requestId)
core.removeFriend(rows[0].id)
val label = when (val activity = rows[0].activity) {
    is FriendActivity.Sending -> "Sending"
    is FriendActivity.SendFailed -> "Failed"
    is FriendActivity.Sent -> if (activity.opened) "Opened" else "Sent"
    is FriendActivity.Received -> if (activity.unread) "New whisp" else "Received"
    null -> ""
}
```

## Groups

Mirrors `groups.*` and Expo `group.tsx`, `group-settings.tsx`,
`group-add-members.tsx`, `create-group.tsx`. Names are trimmed, 1 to 64
characters. `createGroup` returns the new group ID (call `groups()` after);
`Server(403)` while sharing is unavailable, `Server(400)` when a member is not a
friend. `leaveGroup` and `renameGroup` update the groups snapshot; `group` of a
group you are not in is `NotFound`.

Group whisps use the same journal and viewer as direct whisps:
`enqueueGroupSend` creates a `whisp_mls` send job with `groupId` (the server's
`mls.prepare` resolves the group's MLS conversation and current members), so
the native worker loop is unchanged and the `OutboxItem` has `groupId` set and
empty `recipientIds`. `groupInbox(groupId)` lists unread group whisps (newest
first, `groupId` set, `senderName` from the member list) and caches them for
`openWhisp`; `confirmUnviewed` on a group whisp also decrements that group's
`unreadCount`. Group items never appear in the direct inbox snapshot.

`subscribeGroupInbox(groupId, listener)` keeps a group screen current without
manual reloads (`InvalidInput` for an empty ID). It replays the group's last
known unread whisps, then delivers every change: `groupInbox` loads,
`refreshInbox` (call it on pushes and on foreground as today; it lists group
deliveries too, so it updates every subscribed group without another request),
acknowledgments, blocking a sender, and `leaveGroup` (empty). Senders are named
from the group's last `groupInbox` load, else from the friend list, else
`nil`, so call `groupInbox` once when the screen opens. Sign-out and account
switches publish an empty list; keep the `Subscription` in the screen's view
model and cancel it when the screen closes.

```swift
let subscription = try core.subscribeGroupInbox(groupId: groupId, listener: forwarder)
_ = try await core.groupInbox(groupId: groupId) // names senders, publishes
```

```kotlin
val subscription = core.subscribeGroupInbox(groupId, listener)
core.groupInbox(groupId)
```

`groups.list` now sends `memberAvatars[].name` for every member, so
`GroupMemberAvatar.name` is set for members who are not your friends too.

```swift
let groups = try await core.groups()
let groupId = try await core.createGroup(name: "climbers", memberIds: ["u2", "u3"])
let details = try await core.group(groupId: groupId)
try await core.addGroupMembers(groupId: groupId, userIds: ["u4"])
try await core.renameGroup(groupId: groupId, name: "boulderers")
let unread = try await core.groupInbox(groupId: groupId)
let opened = try await core.openWhisp(deliveryId: unread[0].deliveryId)
let jobId = try await core.enqueueGroupSend(request: GroupSendRequest(
  sourcePath: captureURL.path, mediaKind: .video, groupId: groupId))
try await core.leaveGroup(groupId: groupId)
```

```kotlin
val groups = core.groups()
val groupId = core.createGroup("climbers", listOf("u2", "u3"))
val details = core.group(groupId)
core.addGroupMembers(groupId, listOf("u4"))
core.renameGroup(groupId, "boulderers")
val unread = core.groupInbox(groupId)
val opened = core.openWhisp(unread[0].deliveryId)
val jobId = core.enqueueGroupSend(GroupSendRequest(capture.absolutePath, MediaKind.VIDEO, groupId))
SendWorker.enqueue(context, jobId)
core.leaveGroup(groupId)
```

## Media

No core change is needed for captions or compression: captions are rendered
natively into the pixels of the photo or video before `enqueueSend` (as Expo's
caption editor does), and compression runs in the `Compress` step. Videos use
`MediaKind.Video` end to end: the job, the authenticated descriptor
(`video/mp4`), `InboxItem.mediaKind` once verified, and `OpenedWhisp`
(`.mp4`). `OpenedWhisp.durationMs` is read in Rust from the decrypted MP4's
`moov/mvhd` header (`nil` for photos or an unreadable header); use it for the
progress ring before the player is ready. The server stores no duration, so
none is sent.

## Push notifications

The server sends pushes through Expo's push service (`exp.host`), so
`registerPushToken` first exchanges the native token for an Expo push token
exactly like `expo-notifications`' `getExpoPushTokenAsync`
(`POST https://exp.host/--/api/v2/push/getExpoPushToken` with
`{type: "apns"|"fcm", deviceId: installationId lowercased, development, appId,
deviceToken, projectId}`; no whisp cookies), then calls
`notifications.registerPushToken {token, platform}`. It returns the Expo token.
Registration belongs to the session: sign-out revokes it server-side, so there
is no unregister on sign-out. Call it after sign-in, on every foreground
activation, and when the OS rotates the token (Expo does the same). A failed
exchange is `Server(operation: "push token exchange")` and registers nothing.
If another session was signed in while the exchange ran, it throws
`AccountChanged` and registers nothing; call it again for the new session.

- iOS: `deviceToken` is the APNs token as lowercase hex; `environment` follows
  the `aps-environment` entitlement (`.development` for debug builds).
- Android: `deviceToken` is the FCM registration token (`PushService.Fcm`).
- `installationId`: a UUID generated once per install and kept in app storage.
- `appId`: `whisp.chat`. `expoProjectId`: the EAS project ID from build config.

`parseNotification(payload:)` turns a payload into a `NotificationTarget`
(`nil` for anything else). Pass JSON of iOS `userInfo` or Android
`RemoteMessage.data` (Expo nests the data under `body`, as an object on iOS and
a JSON string on Android) or of the data object itself. Push data is only a
navigation hint: `refreshForNotification(target:)` refreshes what it affects
(inbox for whisps; inbox and groups for group whisps; friends and requests for
friend activity), and the UI opens content only from those authenticated
results (Expo `useMessageFromNotification`), so an old push cannot bypass a block.

| Target                         | Navigate to                                                              |
| ------------------------------ | ------------------------------------------------------------------------ |
| `Whisp(senderId, deliveryId?)` | Friends; open that sender's unread whisps once `refreshInbox` lists them |
| `GroupWhisp(groupId)`          | The group screen                                                         |
| `FriendRequest(requestId?)`    | Friends with the add-friends panel                                       |
| `FriendAccepted`               | Friends                                                                  |

```swift
// UIApplicationDelegate
func application(_ app: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
  let hex = token.map { String(format: "%02x", $0) }.joined()
  Task {
    expoToken = try await core.registerPushToken(registration: PushRegistration(
      deviceToken: hex, service: .apns(environment: .development),
      installationId: Installation.id, appId: "whisp.chat", expoProjectId: BuildConfig.easProjectId))
  }
}
// UNUserNotificationCenterDelegate
func userNotificationCenter(_ center: UNUserNotificationCenter,
                            didReceive response: UNNotificationResponse) async {
  let userInfo = response.notification.request.content.userInfo
  guard let data = try? JSONSerialization.data(withJSONObject: userInfo),
        let target = parseNotification(payload: String(decoding: data, as: UTF8.self)) else { return }
  try? await core.refreshForNotification(target: target)
  await router.open(target)
}
let preferences = try await core.notificationPreferences()
try await core.setNotificationPreferences(preferences: NotificationPreferences(messages: true, friendActivity: false))
try await core.unregisterPushToken(expoPushToken: expoToken) // notifications turned off
```

```kotlin
override fun onNewToken(token: String) {
    scope.launch {
        expoToken = core.registerPushToken(PushRegistration(
            token, PushService.Fcm, installationId, "whisp.chat", BuildConfig.EAS_PROJECT_ID))
    }
}
override fun onMessageReceived(message: RemoteMessage) {
    val target = parseNotification(JSONObject(message.data as Map<*, *>).toString()) ?: return
    scope.launch { core.refreshForNotification(target) }
}
val preferences = core.notificationPreferences()
core.setNotificationPreferences(preferences.copy(friendActivity = false))
core.unregisterPushToken(expoToken)
```

## Safety

Mirrors `safety.*` and Expo `terms-acceptance.tsx`, `content-policy-screen.tsx`,
`useSendWithTerms.tsx`, `safety-actions.tsx`, `blocked-accounts.tsx`.
`contentPolicyVersion()` is the policy this build shows and accepts
(`2026-09-21.1`, checked against `packages/validators` by a test). Check
`safetyStatus()` before sharing; on `AcceptanceRequired` show the policy and
call `acceptContentPolicy()`. `Suspended` accounts can still receive.
`blockUser` removes the friendship and immediately drops the user's whisps,
requests, and friend row from every local snapshot and the delivery cache,
also from a `refreshInbox`, `groupInbox`, `friends`, or `friendRequests` already
in flight when the block finished; `unblockUser` does not restore the friendship. `reportUser` details are
trimmed, at most 2000 characters; a duplicate report succeeds, and
`Server(429)` means the daily limit was reached.

```swift
if case .acceptanceRequired = try await core.safetyStatus() {
  try await core.acceptContentPolicy()
}
try await core.blockUser(userId: "u5")
try await core.reportUser(report: ReportRequest(userId: "u5", reason: .harassment, details: ""))
let blocked = try await core.blockedUsers()
try await core.unblockUser(userId: blocked[0].id)
```

```kotlin
if (core.safetyStatus() is SafetyStatus.AcceptanceRequired) core.acceptContentPolicy()
core.blockUser("u5")
core.reportUser(ReportRequest("u5", ReportReason.HARASSMENT, ""))
val blocked = core.blockedUsers()
core.unblockUser(blocked[0].id)
```

## Account and profile

`discordProfile(userId:)` returns the saved profile of yourself or a friend
(`Server(403)` otherwise). When `needsRefresh` is true, call
`refreshDiscordProfile(userId:, mode: .ifStale)` once per screen visit while
showing the saved profile (Expo `useDiscordProfile`); use `.force` for an
explicit "refresh avatar". Failures (`Server(502)` when Discord is unreachable)
leave the saved profile unchanged. Refreshing your own profile updates the
stored `Account` and republishes `SignedIn` when the name or avatar changed.
`accentColor` is `0xRRGGBB`.

`deleteAccount()` deletes the account on the server first; only after it
confirms does Rust wipe this install's data for that account (encryption
identity, storage key, queued whisps, transfer receipts, opened plaintext, the
session) and publish `SignedOut`. If the server call fails, nothing local
changes. Unregister the push token before calling if you want the native token
released immediately.

```swift
let profile = try await core.discordProfile(userId: account.id)
if profile.needsRefresh {
  _ = try? await core.refreshDiscordProfile(userId: account.id, mode: .ifStale)
}
try await core.deleteAccount() // after the confirmation dialog
```

```kotlin
val profile = core.discordProfile(account.id)
if (profile.needsRefresh) runCatching { core.refreshDiscordProfile(account.id, ProfileRefresh.IF_STALE) }
core.deleteAccount()
```

## Devices and encryption recovery

Mirrors `mls.devices` / `mls.revoke` and Expo `devices.tsx`,
`encryption-recovery.tsx`. `devices()` lists active devices oldest first and
marks this install (`isCurrent`); call `prepareDevice()` first so this install
is registered. `revokeDevice` refuses this install (`InvalidInput(device_id)`).

Encryption reset is two-step so the confirmation dialog shows exactly what is
discarded: `encryptionResetPreview()` (no network, no changes) returns the
device that would be replaced and the number of unsent whisps that would be
deleted; after the user confirms, `resetEncryption(confirmedDeviceId:)` with
the previewed `deviceId` revokes that device, deletes its identity, keys,
queued whisps, and storage key, then creates and registers a new device. If
the device changed since the preview, nothing is deleted and it throws
`AccountChanged`. Whisps received before the reset open here once their
sender's whisp shares their keys again (see "Resharing keys").

```swift
let devices = try await core.devices()
if let other = devices.first(where: { !$0.isCurrent }) {
  try await core.revokeDevice(deviceId: other.id)
}
let preview = try await core.encryptionResetPreview()
// "Reset keys? \(preview.unsentWhisps) unsent whisps will be deleted."
let device = try await core.resetEncryption(confirmedDeviceId: preview.deviceId)
```

```kotlin
val devices = core.devices()
devices.firstOrNull { !it.isCurrent }?.let { core.revokeDevice(it.id) }
val preview = core.encryptionResetPreview()
val device = core.resetEncryption(preview.deviceId)
```

## Direct History

`friendHistory` returns direct deliveries from the current friendship for 90
days. Counts last for the friendship. Opening History never claims a view.
`FriendHistoryEntry.mediaKind` is optional. Friends uses the same verified
marker for the latest exchange. Neither list persists it in the list cache.

`cachedFriendHistory` returns the first unfiltered page from memory for up to
two minutes, across at most eight friends. Show this immediately, then fetch
fresh receipts. Use `historyMedia` for rows with `markerPending` after showing
the page. Friends and History share up to 2,048 verified kinds in memory.
Reuse requires an authorized reference for the same device, friend, delivery
and direction. Account and encryption resets clear the cache.

While History is visible, call `refreshFriendHistory` every five seconds with
the loaded page. When appending older entries, keep the first page's
`observedAt` so opens during pagination are included on the next refresh.
If the newest page no longer overlaps the loaded rows, start from that page
again to avoid gaps.

Each device generates a separate History key from a random seed stored in
`history-v1.age` under its device storage key. The device signs its public key
with its identity, binding it to the account and device. Reset removes the seed.
For new direct sends, the server reserves a delivery ID per recipient. The
sender signs the delivery ID, both participants, sender device and kind, then
encrypts the kind and signature together for each registered History key
using X-Wing HPKE. Keeping the signature encrypted prevents testing the two
possible kinds against a public signature. The device ID is authenticated
as associated data. The server stages equal-size copies during publication
and moves them to the receipt in the delivery transaction.

During device maintenance, a current device of either participant can verify
and re-encrypt that signed marker for a new device of either participant.
The service checks the source, target, friendship, blocks and expiry again
on write. This works after opening and media deletion. It carries no file,
thumbnail, media key or MLS conversation state. Removing a friendship or
expiring a receipt deletes its copies. Revocation stops access via the API.
As with any recipient device, it cannot recall data already read. Older
deliveries and those without a verifiable copy stay generic. If all devices
with copies are lost, the server cannot recover the type.

## Counts and sent history

`inboxCounts()` (no I/O) and `subscribeInboxCounts` give badge counts:
`directUnread` (inbox snapshot), `groupUnread` (sum over the groups snapshot),
`friendRequests`. Per-friend and per-group counts are `Friend.unreadCount` and
`GroupSummary.unreadCount`. `sentWhisps()` lists whisps you sent that the
server still has (`messages.outbox`), newest first; `openedByAll` means every
recipient opened it. `mediaKind` is known for legacy whisps and for jobs still
in this device's outbox (the encrypted type is private to recipients).

```swift
let counts = core.inboxCounts()
UNUserNotificationCenter.current().setBadgeCount(Int(counts.directUnread + counts.groupUnread))
let sent = try await core.sentWhisps()
```

```kotlin
val counts = core.inboxCounts()
val sent = core.sentWhisps()
```

## Implementation

All methods are implemented and covered by `cargo test` against a local mock
HTTP server (`src/test_server.rs`). Summary of behavior native code can rely on:

- **Session** (`whisp.core.session.v1`, JSON v1): the Better Auth cookie jar
  (name to `{value, expiresAtMs}`), the cached `Account` and an optional
  `listsKey` for the offline snapshot. Every request
  builds its `Cookie` header from the jar of the account it runs for; nothing is
  shared between accounts. A tRPC/auth 401 (or `get-session` returning `null` in
  `currentAccount`) deletes the record if it still holds the same session token,
  publishes `SignedOut`, and throws `Unauthorized`; if another session was stored
  meanwhile it is kept and the call throws `AccountChanged`. Every session write
  and delete is serialized and conditional on the record the operation read, so a
  slow `currentAccount` never re-signs-in a signed-out user and a slow `signOut`
  never deletes a session completed meanwhile. Results that finish after an
  account change (inbox, outbox snapshots, opened whisps) are dropped instead of
  published. Media download failures (including 401 from the CDN) are
  `Server(operation: "media download")`, never `Unauthorized`.
- **tRPC client**: `GET <base>/api/trpc/<path>?input={"json":...}` (no `input`
  for input-less queries), `POST` with `{"json":...}`, results at
  `result.data`, decoded as superjson (`meta.values`: `Date` to timestamps,
  `undefined` to absent). Header `x-trpc-source: native-ios` / `native-android`.
  `Server.reason` shows the server's message only for short 403/404/409/412
  messages; other statuses use a generic sentence (no raw bodies).
- **Connections**: pooled connections idle for 4 s are dropped, below the 5 s
  keep-alive timeout of Node's HTTP server, so a request is rarely written to
  a connection the server already closed (reqwest's default keeps them for
  90 s). When it still happens, an idempotent request (tRPC queries, `GET`
  auth endpoints, media downloads) is sent once more on a new connection;
  mutations are never repeated and fail with `Network`. `whisp_mls` send
  requests use the same idle timeout.
- **Device** (`prepareDevice`, serialized): per-account root
  `app_data_dir/accounts/<base64url(user id)>/mls/` with `device.json`,
  `identity.age`, `packages/`, `conversations/`, `sends/` exactly as `whisp_mls`
  expects; the age storage key lives in `SecureStore` as
  `whisp.core.mls.v1.<base64url(user id)>`. A missing key with an existing
  identity is a `Storage` error (never silently replaced). `mls.register`
  (`name` = `device_name`, at most 100 UTF-16 units) runs once per process and
  account; each suite's KeyPackages (classical `1`, post-quantum `79`) are
  topped up to 32 when fewer than 16 are unclaimed (`mls.inventory` with
  `ciphersuite`, which never counts last-resort keys). Each suite also keeps a
  last-resort KeyPackage (`mls.lastResortKey` with `ciphersuite`): a new one
  (`lastResort: true`, at most one per suite per publish, counted in the 32)
  is published when it is missing or expires within 7 days, and replaces only
  that suite's previous one; a server without `mls.lastResortKey` (404) gets
  one-time keys only. Private halves are written before `mls.publish` (one
  call per suite, post-quantum first so a new device is never briefly
  classical-only (a failed post-quantum publish skips the classical one until
  the next run), each package tagged with its
  `ciphersuite`; the post-quantum suite only when `mls.capabilities` lists
  `79`, all of its queries running concurrently); unretained private KeyPackages older than one hour are
  deleted (`mls.retainedKeys` reports a last-resort key, and the key its
  pending claims reuse, until their Welcomes are acknowledged).
- **Sending**: `whisp_mls` send jobs with config
  `{root, userId, deviceId, storageKey, cookie, baseUrl, uploadthingVersion: "7.7.4", allowInsecureHttp}`.
  `enqueueSend` requires an existing source file (`InvalidInput` otherwise) and
  creates the identity if needed; it is local (no network). Upload bodies are
  `<job dir>/multipart` (boundary `whisp-<job id>`, part `file`, filename
  `<job id>.age`, `application/octet-stream`), written atomically and reused
  while intact; headers `Content-Type: multipart/form-data; boundary=...` and
  `x-uploadthing-version: 7.7.4`. Transfer tags are `<device id>.<job id>`.
  `dismissSend` of a missing job succeeds; `retrySend` of a missing job throws
  `NotFound`.
- **Sent media kind**: the server never learns an encrypted whisp's type, so
  every outbox snapshot saves the photo/video kind of each sent job under the
  account (`sent-kinds.json`) for 30 days. Friend rows and `sentWhisps` can
  use it once `dismissSend` removes the job. Direct History uses its own
  encrypted copies and never infers a type from that cache.
- **Inbox**: `refreshInbox` lists unread **direct** whisps newest first, with
  `senderName` from `friends.list` (it also republishes friend rows from that
  list). Group deliveries in `messages.inbox` are cached for `openWhisp` but
  listed only by `groupInbox` and published to `subscribeGroupInbox`
  listeners. `mediaKind` comes from the MIME type for legacy plaintext
  whisps and from the authenticated local descriptor for encrypted ones (one
  conversation sync if missing); `nil` means not verified yet.
- **Opening**: `openWhisp` registers the device if needed, always reauthorizes
  with `mls.delivery`, requires matching message, sender, and group IDs
  between delivery and descriptor, downloads ciphertext (no cookies, https
  only unless `AllowCleartextForDevelopment`) into `cache_dir/whisp-ciphertext`,
  decrypts to `cache_dir/whisp-plaintext/<uuid>.jpg|mp4`, deletes the
  ciphertext, and rechecks account and device before returning. Calling it again
  (or concurrently) for an open delivery returns the same file. Opened plaintext
  belongs to its account: sign-out or an account switch deletes it, and a whisp
  opened by another account is never returned. Legacy (pre-MLS) plaintext
  whisps are downloaded directly; an encrypted whisp authorized as legacy is
  refused. The viewer must claim the prepared file before displaying it
  (see "View once").

`tooling/native-e2e` exercises real MLS publication and conversation sync.
The two-device race prepares both files, then checks that exactly one claim
succeeds before acknowledgment and the losing device deletes its plaintext.

## Changing the contract

The generated bindings are the API. Adding a method, a record field, or an enum
case changes generated code and can break native call sites (Kotlin data class
constructors and exhaustive `when`, Swift memberwise inits and exhaustive
`switch`). Coordinate such changes with both apps, rerun both build scripts,
and update this document in the same change.
