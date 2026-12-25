# Upgrading from the Expo app

The native apps ship under the Expo app's bundle and application IDs
(`whisp.chat`, preview `whisp.chat.preview`). An App Store or Play update
replaces the Expo binary in place: its files, Keychain items, and
SharedPreferences stay on the device, but nothing reads them any more. This
document describes how the native apps carry that state over, once, without
losing the sign-in, the encryption identity, or whisps still being sent.

Code:

| Part                                  | Path                                                                                                                        |
| ------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| Import, validation, retirement (Rust) | `packages/whisp-core/src/migration.rs`, tests in `migration_tests.rs`                                                       |
| iOS readers and startup step          | `apps/ios/Whisp/Migration/`, tests in `apps/ios/WhispTests/MigrationTests.swift`                                            |
| Android readers and startup step      | `apps/android/app/src/main/kotlin/whisp/chat/migration/`, tests in `apps/android/app/src/test/kotlin/whisp/chat/migration/` |

## What the Expo app left behind

Sources read for this: `apps/expo/src/utils/{auth,mls-device,mls-native-config,native-send,session-store,profile-cache-storage}.ts`,
the React Native bridges `packages/react-native-whisp-mls/{ios,android}` and
`packages/react-native-uploadthing-background/{ios,android}` (all removed at
the cutover; see git history), and the `expo-secure-store` 15.0.7,
`@better-auth/expo` 1.6.33, and `expo-file-system` 19 sources the Expo app
installed (no longer in `node_modules`; `npx opensrc <package>@<version>`
fetches them).

### Secure storage (expo-secure-store)

| Key                                 | Written by                                     | Value                                                                                                                       |
| ----------------------------------- | ---------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| `whisp_cookie`                      | `@better-auth/expo` (`storagePrefix: "whisp"`) | Cookie jar JSON `{"<name>": {"value": "...", "expires": "<ISO 8601>" \| null}}` (`getSetCookie`)                            |
| `whisp_session_data`                | `@better-auth/expo`                            | The last `get-session` response: `{"session": {"expiresAt", ...}, "user": {"id", "name", "image", "discordUsername", ...}}` |
| `whisp.mls.v1.<base64url(user id)>` | `mls-device.ts`                                | The age identity (`generateStorageKey()`) sealing that account's MLS state, stored `WHEN_UNLOCKED_THIS_DEVICE_ONLY`         |
| `whisp_onboarding_complete`         | `app/onboarding.tsx`                           | `"true"` once onboarding finished; the splash screen skipped onboarding for a signed-in user only when it was set           |
| `session_token`                     | `session-store.ts`                             | Unused by the shipping app; ignored                                                                                         |
| camera preferences                  | `usePreferredCamera*`                          | Not carried over                                                                                                            |

`@better-auth/expo` splits a value longer than 1800 characters: the base key
holds `"\u0001ba-chunks:<n>"` and the parts live in `<key>.0` … `<key>.<n-1>`.
A missing part means a torn write and reads as unreadable (fail closed); an
empty base value is a write that never committed and reads as absent.

**iOS** (`SecureStoreModule.swift`): `kSecClassGenericPassword`,
`kSecAttrService` = `app:no-auth` (the default `keychainService` `"app"` plus
`:no-auth`; `app` without suffix for items from before expo-secure-store 13;
`app:auth` for biometric items, never used by whisp), `kSecAttrAccount` and
`kSecAttrGeneric` both `Data(key.utf8)`, value `Data(value.utf8)`. Default
accessibility `kSecAttrAccessibleWhenUnlocked`; the MLS key used
`WhenUnlockedThisDeviceOnly`, so it is only readable while the phone is unlocked.

**Android** (`SecureStoreModule.kt`, `AESEncryptor.kt`): SharedPreferences file
`SecureStore`, entry `key_v1-<key>` (older items: `<key>`). The entry is JSON
`{"ct", "iv", "tlen", "scheme": "aes", "usesKeystoreSuffix": true,
"keystoreAlias": "key_v1", "requireAuthentication": false}`; `ct` and `iv` are
Base64 (`NO_WRAP`), the cipher is `AES/GCM/NoPadding` with a `tlen`-bit tag
over the UTF-8 value. The key is the Android Keystore entry
`AES/GCM/NoPadding:key_v1:keystoreUnauthenticated` (`AES/GCM/NoPadding:key_v1`
when `usesKeystoreSuffix` is absent). The RSA `hybrid` scheme only exists below
API 23, which the Expo app never supported; such items are reported unreadable.

### Files (expo-file-system)

`documentDirectory` is iOS `Documents/` and Android `filesDir/`;
`cacheDirectory` is iOS `Library/Caches/` and Android `cacheDir/`.

| Path                                                                               | Contents                                                                                                                                                                                                                                                                                                                                 |
| ---------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `<documents>/mls-v1/<account>/`                                                    | `device.json` (`{"deviceId"}`), `identity.age` (Base64 of the age-sealed `MlsClient` snapshot), `packages/<id>.age` (private KeyPackages), `conversations/` (MLS conversation state and pending operations), `sends/<job>/` (send journal: `job.age` sealed with the storage key, `source`, `compressed`, `ciphertext.age`, `multipart`) |
| `<documents>/mls-v1/<account>.lock`, `sends/<job>.lock`, `sends/<job>.worker.lock` | `whisp_mls` device and job lease files (not state)                                                                                                                                                                                                                                                                                       |
| `<documents>/whisp-encrypted/`                                                     | Encrypted uploads of the old JavaScript send path                                                                                                                                                                                                                                                                                        |
| `<caches>/whisp-decrypted/`                                                        | Decrypted whisps a crash left behind (plaintext)                                                                                                                                                                                                                                                                                         |
| `<caches>/profiles-v1.json`                                                        | React Query profile cache (reclaimable)                                                                                                                                                                                                                                                                                                  |

The `<account>` directory name is `base64url(user id)` without padding, exactly
what whisp-core uses for `app_data_dir/accounts/<account>/mls`, and the send
journal stores no absolute paths (every path derives from the configured
root). The whole account directory therefore moves verbatim and `whisp_mls`
opens it unchanged with the same storage key.

### Native module stores

| Platform | Store                                                                                                         | Contents                                                         | Handling                                                                                                                     |
| -------- | ------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------- |
| iOS      | Keychain service `whisp.native.send.v1`, account `active`                                                     | The send worker config (root, user, device, storage key, cookie) | Deleted at retirement                                                                                                        |
| iOS      | `Library/Application Support/whisp-send-receipts/<device>:<job>`                                              | `{"deviceId", "id", "success"}` from the background `URLSession` | Converted to native transfer receipts on import, deleted at retirement                                                       |
| iOS      | Background `URLSession` `whisp.chat.send.transfer`                                                            | In-flight uploads, `taskDescription` `<device>:<job>`            | Same identifier as the native `TransferQueue`; see [In-flight sends](#in-flight-sends)                                       |
| iOS      | `Library/Application Support/uploadthing-background/tasks.json`, session `<bundle id>.uploadthing.background` | Plaintext uploads of the debug-only background upload screen     | Store deleted and session cancelled at retirement; the app delegate already completes events for that identifier immediately |
| Android  | SharedPreferences `whisp.native.send.v1` (`config`), Keystore alias `whisp.native.send.v1`                    | The send worker config, AES-GCM sealed                           | Deleted at retirement                                                                                                        |
| Android  | SharedPreferences `uploadthing_background_uploads`                                                            | Debug upload task records                                        | Deleted at retirement                                                                                                        |
| Android  | WorkManager unique work `whisp-send-<job>`, `whisp-send-recovery`, `uploadthing-background-<task>`            | Work for worker classes that no longer exist                     | Cancelled on every launch, before native work is scheduled                                                                   |

## The import

Native reads the Expo formats; whisp-core validates and imports. The API is a
separate UniFFI object so `WhispCore`'s protocol (and the apps' test stubs)
does not change:

```swift
let importer = LegacyImporter(core: core)   // Kotlin: LegacyImporter(core)
importer.status()                // Pending | AwaitingVerification(report) | Finished(report?)
await importer.run(install:)     // LegacyImportOutcome
await importer.finish()          // after native deleted Expo secrets
```

`LegacyInstall { documentDir, cacheDir, sendReceiptDir?, secureItems }`, where
`secureItems` is `Read(items: [LegacySecureItem{key, value}], unreadableKeys)`
(every expo-secure-store item native could decrypt, and the keys it could not),
`Locked`, or `Unavailable(reason)` (the read itself failed; native never throws
from `ExpoInstall.read()`, so the import always learns it is still pending).

### Startup sequence

Both apps run this on the first foreground start, **before** `purgePlaintext`
and `restoreSession` (iOS `AppModel.start()` through `beforeRestore`, Android
`SessionBootstrapper.run()` through `beforeRestore`):

1. `status()` reads `app_data_dir/legacy-import.json` only. `Finished` returns
   immediately: a migrated or fresh install never touches the Expo stores again.
2. Native reads the Expo install (`ExpoInstall.read()`).
3. `run(install)`:
   - **First launch** (no marker, or `pending`): imports, writes the marker
     `{"state": "imported", "launch": <this process>, "report"}`, returns
     `Imported(report)`. Nothing legacy is deleted.
   - **Same process again**: returns `Imported(report)` without touching anything.
   - **A later launch** (marker `imported` from another process): verifies and
     retires, returns `Verified(report, retainSecureKeys)`.
   - **Marker `finished`**: returns `Finished(report)`.
4. On `Verified`, native deletes every Expo secure-store item except
   `retainSecureKeys`, the send vault, and the upload store
   (`ExpoInstall.retire`), then calls `finish()`, which writes
   `{"state": "finished", "report"}`.

Android additionally cancels all WorkManager work tagged with the Expo worker
class names (`LegacyWork.cancel`) in `Application.onCreate`, before
`installRecovery`. WorkManager tags every request with its worker class, and it
runs operations in order, so native work enqueued afterwards is never kept in
favor of dead legacy work under the same unique name (`whisp-send-recovery`
with `KEEP` would otherwise keep the Expo periodic work forever).

### First launch: import

1. List the Expo accounts. If there are any, write the marker `pending` with
   their user IDs (`{"state": "pending", "accounts": [...], "attempts": n}`)
   before anything else can fail. See [An unfinished import](#an-unfinished-import).
   If they cannot be listed, write `pending` with `"accounts": null`, which
   blocks a new identity for every account, and return `Failed(Storage)`; the
   third such launch gives up and blocks none.
2. Delete `<caches>/whisp-decrypted/` (plaintext must never outlive a launch).
3. `Locked` secure items: return `Locked`. iOS waits once for
   `protectedDataDidBecomeAvailable` and retries; otherwise the next launch
   retries. `Unavailable` secure items: return `Failed(Storage)`; the next
   launch retries.
4. For each `<documents>/mls-v1/<account>/` whose name is canonical
   `base64url(user id)` and that has a `device.json` (Expo writes the identity
   before the manifest; a directory without one never held an identity):
   1. The key `whisp.mls.v1.<account>` must exist (`MissingKey`), be readable
      (`UnreadableKey`), and open `identity.age` (`WrongKey`); `device.json`
      must be valid (`DamagedState`). A failed account is left untouched on disk.
   2. If the native root `app_data_dir/accounts/<account>/mls` already has a
      device: the same device with the same key means an earlier run already
      finished this account (`Imported`); anything else is kept
      (`KeptNativeDevice`) and the Expo copy stays on disk.
   3. Under the account's device lease (`mls.lock`, held for every account
      before the run starts), copy the directory to `accounts/<account>/mls.importing`
      (regular files and directories only, each file fsynced and `0600`; lease
      `*.lock` files and interrupted `*.tmp` writes are skipped), then open the
      identity from the copy again.
   4. Write the key to the native `SecureStore` as
      `whisp.core.mls.v1.<account>` (`AfterFirstUnlockThisDeviceOnly` / the
      Keystore store), **then** rename the staging directory to `mls` and fsync
      the parent. The key goes first because whisp-core refuses an identity
      without its key, while a key without an identity is harmless (the next
      run finds it equal and completes the rename).
   5. iOS: Expo receipts `<device>:<job>` for this device whose job exists
      become native receipts `<device>.<job>.json` (`success` to
      `Completed(200)`, otherwise `TransportError`) unless one exists.
5. Session: the jar from `whisp_cookie` (expired cookies dropped) plus the
   account from `whisp_session_data` become the native stored session
   (`whisp.core.session.v1`) when the jar has a session token and both the
   token and the cached session are unexpired. No network is needed. A native
   session that already exists is kept (`KeptNative`). Otherwise the report says
   `SignedOut`, `Expired`, or `Unreadable` and the user signs in again; a
   revoked session is handled later by the normal `401` path.
6. Onboarding: `report.onboardingComplete` is `true` when the item
   `whisp_onboarding_complete` reads `"true"` (absent or unreadable is
   `false`; it is never retried).
7. If an account is `UnreadableKey`, or the session is `Unreadable` because
   `whisp_cookie` or `whisp_session_data` could not be decrypted, and this
   is not the third such launch: keep the marker `pending` for those accounts
   and return `Imported(report)`, so the next launch reads secure storage
   again (a Keystore or Keychain failure may be transient). The marker also
   keeps the session's result (`"session"`): a retry reuses it instead of
   importing the Expo sign-in again, so signing out meanwhile stays signed out
   (an `Unreadable` session is read again). Otherwise write the
   marker `imported` and return `Imported(report)`.

An install with no Expo account, no signed-in jar, and no Expo files gets the
marker `finished` with no report and returns `NothingToImport`.

### A later launch: verify, then retire

For every account the report lists as `Imported` whose native manifest still
names the imported device, the identity must open with the key read back from
the native `SecureStore`. If any fails (or the manifest is unreadable), nothing
is deleted and the outcome is `Failed(VerificationFailed(userId))`. A native
root that is gone or names a different device means the user reset encryption
or deleted the account since the import; that account's Expo copy is retired
too, since the user gave up that identity on purpose.

Otherwise whisp-core deletes `mls-v1/<account>/` and its `.lock` for imported
accounts (and `mls-v1/` once empty), `whisp-encrypted/`, `whisp-decrypted/`,
`profiles-v1.json`, and the iOS receipts directory, and returns
`Verified(report, retainSecureKeys)`. `retainSecureKeys` lists
`whisp.mls.v1.<account>` for every account that was not imported (failed or
superseded), whose Expo directory also stays: whisp never deletes an identity
it could not carry over.

### Outcomes for the UI

`LegacyImportOutcome` (also available later through `status()` and the
report stored in the marker):

| Outcome                              | Meaning                                                                                                                       | Suggested UI                                                                                                                                                                                 |
| ------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `NothingToImport`                    | Fresh install                                                                                                                 | Nothing                                                                                                                                                                                      |
| `Imported(report)`                   | Carried over on this launch                                                                                                   | Nothing, unless `report.session` is not `Imported`/`KeptNative` ("Sign in again to continue") or an account `Failed` ("Whisps sent to you before the update can't be opened on this device") |
| `Verified(report, ...)`              | Expo copy retired                                                                                                             | Nothing                                                                                                                                                                                      |
| `Finished(report?)`                  | Earlier launch completed it                                                                                                   | Nothing                                                                                                                                                                                      |
| `Locked`                             | Keychain locked                                                                                                               | Nothing; retried                                                                                                                                                                             |
| `Failed(Storage(operation, reason))` | A write or secure-storage read failed; the Expo copy is intact, the marker stays `pending`, and the import reruns next launch | "whisp couldn't finish updating. Free up space and restart whisp; your data is safe."                                                                                                        |
| `Failed(VerificationFailed(userId))` | The native copy no longer opens; the Expo copy is kept                                                                        | Offer sign-in; encryption recovery creates a new device                                                                                                                                      |

In every failure case the app stays usable: restore finds no (or the
imported) session, and signing in again works. If the account's identity was
imported, the new sign-in opens it. If the account failed for good
(`MissingKey`, `WrongKey`, `DamagedState`), `prepareDevice` creates a new
device as on a fresh install.

### An unfinished import

While the marker is `pending` (the import was `Locked`, or failed with
`Failed(Storage)` before writing `imported`), whisp-core refuses to create a
native identity for the accounts it lists: `WhispCore::device` with
`CreateIfMissing` (behind `prepareDevice`, sending, opening whisps, and
`resetEncryption`) fails with `ProtocolFailure("encryption setup", ...)`
asking the user to restart whisp. Without this, a sign-in after a failed import
would create a new device, the next import would keep it
(`KeptNativeDevice`), and the Expo device, its queued whisps, and every whisp
sent to it would be lost for good. Accounts that already have a native
identity, and other accounts, are unaffected. An unreadable marker never
blocks (the import cannot run again until it is deleted).

Retries of unreadable items are capped: the marker counts launches whose
secure items were `Unavailable` or held an unreadable key or cookie, and the
third such launch gives up. `Unavailable` items then count as unreadable
(accounts `UnreadableKey`, session `Unreadable`), the marker becomes
`imported`, and encryption setup works again with a new device; the Expo
directory and key of those accounts are retained as for any failed account.
`Locked` and `Failed(Storage)` from a write are not capped: an unlock or free
space resolves them.

`LegacyMigration.run()` returns the outcome on iOS; `LegacyMigration.outcome`
(`StateFlow`) holds the latest one on Android. Both apps turn it into `MigrationNotice`s (iOS
`Whisp/Migration/MigrationNotice.swift`, Android
`migration/MigrationNotice.kt`) with the same rules and wording:

| Notice                              | When                                                                                    | Where                                 | Copy                                                                                                                         |
| ----------------------------------- | --------------------------------------------------------------------------------------- | ------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------- |
| "Sign in again"                     | `report.session` is `Expired` or `Unreadable` (a signed-out Expo install shows nothing) | Sign-in screen; cleared by signing in | "whisp was updated. Sign in again to continue."                                                                              |
| "Some older whisps can't be opened" | The signed-in account `Failed` with `MissingKey`, `WrongKey` or `DamagedState`          | Friends list, dismissible             | "Whisps sent to you before the update can't be opened on this device. New whisps work as usual." (Android says "this phone") |
| "Finishing your upgrade"            | `Failed(Storage)`                                                                       | Sign-in screen and friends list       | "whisp couldn't finish updating. Free up some space and restart whisp. Your data is safe."                                   |

`UnreadableKey` shows nothing (the next launch reads the key again), and
`VerificationFailed` is recorded as telemetry only. The pending-import refusal
(`ProtocolFailure("encryption setup", ...)`, see above) is shown as
"Finishing your upgrade" / "Restart whisp to finish, then try again. Whisps
from before the update are kept." Both apps recognize it by that operation
name, which only `ensure_not_awaiting_import` uses.

### Onboarding

The Expo app showed onboarding (permissions, then the skippable terms step)
after every sign-in, and skipped it at launch for a signed-in user whose
`whisp_onboarding_complete` item was `"true"`. `LegacyImportReport` carries
that flag as `onboardingComplete` (Swift `Bool`, Kotlin `Boolean`, default
`false` so older stored reports and existing initializers keep working).
Both apps mark their own onboarding complete (iOS
`AppModel.completeOnboarding()`, Android `AppPreferences.completeOnboarding()`
through `LegacyMigration.expoOnboardingComplete`) when an `Imported`,
`Verified` or `Finished` report has it set, before the first screen is chosen,
so an upgraded user goes straight to the camera. Counting every outcome with a
report means a crash before the flag is saved on the import launch is caught
up on the next one. The Expo item is then
deleted with the other secure-store items at retirement; the flag survives in
the report stored in the marker (`status()`, `Verified`, `Finished`). It is
only reported when there is something to import: a signed-out Expo install
with no accounts returns `NothingToImport`, and the Expo app would have shown
onboarding after the next sign-in anyway.

## Crash safety

Every step is idempotent and ordered so that a crash at any point leaves
either the old state or the new state, never a mix:

| Crash point                                                  | Next launch                                                                               |
| ------------------------------------------------------------ | ----------------------------------------------------------------------------------------- |
| During the copy                                              | The partial `mls.importing` is deleted and the copy restarts                              |
| After the native key write, before the rename                | The staging copy is recreated and renamed; the key is rewritten with the same value       |
| After the rename, before the marker                          | The native device matches the Expo device and key: counted as imported, nothing rewritten |
| After the session write, before the marker                   | The native session exists: `KeptNative` (it is the same session)                          |
| After the marker, before verification                        | Verification runs on this later launch                                                    |
| During retirement deletes                                    | Verification runs again (the native copy is unaffected); deletes are idempotent           |
| After retirement, before native deleted secrets / `finish()` | Verification and deletion run again, then `finish()`                                      |

Same-process detection uses a random launch ID generated once per process, so
a second `run` in the import launch never retires the Expo copy.

## In-flight sends

Queued jobs move with the journal and resume through the normal outbox
(`outbox()` lists them as `Sending`; the apps schedule a worker for each). A
job whose upload was in flight when the update installed is safe without a
receipt: the journal reconciles it with `mls.uploadStatus` before uploading
again, so an upload that already reached the server is confirmed, not repeated.

iOS: the Expo app and the native `TransferQueue` use the same background
session identifier, `whisp.chat.send.transfer`, so an Expo upload that
finishes after the update is delivered to the native delegate with the Expo
`taskDescription` `<device>:<job>`. `TransferQueue` maps that tag to the
core's `<device>.<job>` (`TransferQueue.coreTag(forTaskDescription:)`) both
when it records the result and when it checks for a running upload, so an Expo
upload that finishes after the update is recorded with `recordTransferResult`
and not uploaded again. Receipts the Expo delegate already wrote are converted
during the import.

## Tests

- Rust (`cargo test --locked --manifest-path packages/whisp-core/Cargo.toml migration`):
  fixtures are written exactly as the Expo app writes them (the same
  `whisp_mls` calls: `MlsClient::new`/`export_state`, `write_private_file`,
  `key_package`, `enqueue_send_job` with the Expo config shape; `getSetCookie`
  jars, `storageAdapter` chunking, the cached session). They cover the round
  trip (the core then restores the session and lists the queued job), a later
  launch verifying and retiring, same-launch reruns, crashes before the marker,
  mid-copy, and before the rename, a wrong key, a missing key, accounts without
  identities, several accounts, chunked and torn jars, expired and unreadable
  sessions, an existing native session or device, receipts, a failed
  verification, a locked Keychain, an install without Expo data, and the
  onboarding flag (set, absent, unreadable, and a stored report without it).
- iOS (`WhispTests/MigrationTests.swift`): Keychain items written exactly like
  expo-secure-store's `set` (current, pre-13, and biometric services) are read
  and deleted; the real core imports an Expo session read from the Keychain and
  restores it; `LegacyMigration` retires on `Verified` and skips a finished import.
- Android (`migration/*Test.kt`, Robolectric): SharedPreferences items written
  exactly like `AESEncryptor` (software keys stand in for the Keystore) are read
  and deleted; retirement removes the send vault and upload store; Expo
  WorkManager work blocks native recovery work until `LegacyWork.cancel` runs;
  the import runs before `restoreSession`.
