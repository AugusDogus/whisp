# Releasing the native apps

The native apps replace the Expo app in place: same App Store record and Play
listing, same bundle and application ID (`whisp.chat`), same signing identity.
On first launch they import the Expo app's session and MLS state
(`docs/native/migration.md`). This document covers cutting a release, the
order it must reach users in, and what the release workflow needs.

## Order of deployment

The server goes first, always.

1. **Database migrations.** Apply every pending Drizzle migration to the
   production Turso database, including `0010_mls_ciphersuites` and then
   `0011_mls_operation_created_at` (both additive; see
   `docs/native/pq-mls.md`). Merging to `main` makes Vercel apply them before
   the production build (`docs/operations.md`). For a manual run, use
   `bun db:migrate` from the repository root with production credentials in the
   shell of the machine running it, never in the repository.
   `0012_queue_background_upload_test_files` queues the files of the removed
   Expo debug upload screen for deletion and empties its table, but keeps the
   table, because the API still live while it runs reads it. Drop the table in
   a later migration, merged only after this API deployment is live.
   Apply `0014_view_claim.sql` before deploying the API that reads the new
   nullable `message_delivery.viewClaim` column.
   Apply `0017_friend_history.sql` before deploying `friends.history`. Its
   triggers count direct deliveries and record the first read. The backfill
   includes only deliveries still stored from the current friendship. The
   90-day window applies to receipts. Media cleanup stays unchanged.
   Apply `0018_encrypted_receipts.sql` before deploying receipt-aware device
   registration. Check `mls.capabilities.receiptSync` before testing device sync.
   Older clients keep sending without a media marker.
2. **API.** The Vercel production deployment of `apps/nextjs` that contains the
   post-quantum `mls.*` procedures. Confirm it is live before going on:
   `/api/health` and `/api/health/db` answer, `mls.capabilities` answers (not 404) with both ciphersuites, `mls.lastResortKey` accepts `ciphersuite`, and
   `mls.prepare` returns `encryption`. Verify the deployment includes
   `mls.claimView` before releasing the mobile builds. Updated viewers require
   this mutation for every reveal. Rolling the API back disables opening.
   Older viewers can still display previously prepared files until updated.
3. **Native clients.** Beta releases wait for deployment and health checks.
   A native client
   publishes X-Wing (`0x004F`) KeyPackages on its first `prepareDevice`; a
   pre-PQ API ignores `ciphersuite` and stores them as classical, which later
   breaks sends to that device (see "Rolling the API back" in
   `docs/native/pq-mls.md`).
4. **Expo installs.** The Expo app's source was removed at the cutover, but its
   installs keep working (with classical conversations) until they update to
   the native app, which imports their state.

Rolling back the API after native clients are out is not transparent; follow
`docs/native/pq-mls.md` ("Rolling the API back"). Never down-migrate 0010 or 0011.

## Versions and build numbers

The Release workflow runs `tooling/ci/release-version.sh` once for both apps.
Every new run advances the visible patch and the build number, including
single-platform hotfixes and manual runs. Retrying a job keeps both numbers.
Canceled or failed runs can leave gaps.

- **Visible version** starts at `MARKETING_VERSION` in `apps/Version.xcconfig`
  on `WHISP_VERSION_BASE_RUN`. Every subsequent run adds one to the patch.
  Run 21 is 0.4.11 (1021), run 22 is 0.4.12 (1022). CI passes the result to
  Xcode as `MARKETING_VERSION` and to Gradle as `-Pwhisp.versionName`.
  Local builds default to the shared base version.
- **Build number** is `BUILD_NUMBER_OFFSET` (in `.github/workflows/release.yml`)
  plus the workflow's run number. CI sets the iOS `CURRENT_PROJECT_VERSION`
  and Android `versionCode` to that number. Local builds default to 1.

Leave the base alone for patch releases. To start a new minor or major,
set the higher version (for example `0.5.0`) and the next Release run number
together in `apps/Version.xcconfig`. Changing this file releases both apps.

The Expo app used EAS remote versioning (`appVersionSource: remote` with
`autoIncrement`), so App Store Connect and Play already hold builds with
EAS-assigned numbers. `BUILD_NUMBER_OFFSET` (1000) must put every native build
above them. Check before the first native release:

- App Store Connect: the app's TestFlight tab lists every build number.
- Play Console: **Test and release > App bundle explorer** lists every version
  code.
- Or run `eas build:version:get -p ios` and `-p android` in `apps/expo` of a
  commit before the cutover (the Expo app is no longer in the tree).

The workflow enforces it as well: before building, it asks App Store Connect
and every Play track (internal, alpha, beta, production) for their highest
number and fails, with nothing built, unless the new build number is above it.
To fix that failure, raise `BUILD_NUMBER_OFFSET` above the number it reports,
commit to `main` and start a new run. Never lower the offset.

## The release workflow

`.github/workflows/release.yml` automatically releases native changes pushed to
`main` to current testers. iOS or Android changes ship the affected app. Changes
to either shared Rust package ship both. The workflow skips documentation,
app test directories and the Android benchmark app when selecting platforms.
Each run has a unique build number. Runs queue in order.

The builds start right away. Meanwhile `checks` waits for the push workflows of
the exact commit, including CI, the affected native tests and any applicable core
and end-to-end tests, then for the Vercel production deployment and the API and
database health endpoints. Both uploads need `checks`, so a build that fails them
stays an unused run artifact. If checks fail, fix or rerun the failed checks
first, then rerun the failed release jobs, which upload the builds already made.
No public launch is automated.

A manual run from `main` is still available for a deliberate new build, including
a single-platform recovery. It checks production health and uses the selected
platforms. Verify CI for the commit before starting it.

```sh
gh workflow run release.yml                  # both platforms
gh workflow run release.yml -f platforms=ios # or android
```

| Job              | Runner   | What it does                                                                                                                                    |
| ---------------- | -------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| `prepare`        | Ubuntu   | Selects the platforms and reads the version, build number and EAS project ID (`tooling/ci/release-version.sh`).                                 |
| `checks`         | Ubuntu   | Waits for every check of the commit, the production deployment and API health. Both uploads need it.                                            |
| `ios-build`      | xcode-27 | Checks the build number against App Store Connect, archives a signed Release build, exports `Whisp.ipa`, verifies it, stores it with its dSYMs. |
| `ios-upload`     | xcode-27 | Downloads that `.ipa` and uploads it to App Store Connect for TestFlight (`fastlane ios upload`).                                               |
| `ios-distribute` | Ubuntu   | Waits for the exact TestFlight build to process, links it to Public Beta and submits it for external beta review.                               |
| `android-build`  | Ubuntu   | Checks the version code against Play, builds the signed `.aab` with push configured, verifies the signature, stores it with `mapping.txt`.      |
| `android-upload` | Ubuntu   | Downloads that `.aab` and releases it on the Play **beta** (open testing) track with its R8 mapping (`fastlane android upload`).                |

Artifacts are named `whisp-ios-<version>-<build>` and
`whisp-android-<version>-<build>` and kept for 30 days.

### Build once; re-run only the failed upload job

Each run builds each app exactly once. The upload jobs never build; they upload
the artifact their run stored. So:

- **If an upload fails, do not start a new run.** Fix the cause (credentials,
  store agreements, a Play or App Store Connect outage), open the original run
  and use **Re-run failed jobs** (or re-run just the failed upload job). It
  downloads the same `.ipa` or `.aab` and uploads it.
- A re-run that finds the build already in the store (because the earlier
  attempt got it there before failing) logs that and uploads nothing. It only
  does that on a re-run, and only for the same version in an accepted state
  (App Store Connect `PROCESSING` or `VALID`, or on the Play beta track). On a
  first attempt, or for anything else, it fails and uploads nothing.
- **Re-running a build job of a run that already stored its artifact fails on
  purpose** (for example **Re-run all jobs**): a second binary under the same
  build number could differ from the first. Re-run only the failed jobs.
- A new run builds new binaries with a new, higher build number. It never
  skips: unlike the EAS workflow, there is no fingerprint lookup that can find
  an older build, skip its submission and report success. If a new run would
  reuse a number the store has, the pre-build check fails it.

### Environment and secrets

Every job that touches credentials runs in the GitHub environment `release`.
Keep all release secrets there, not at repository scope, and restrict the
environment to the `main` branch (**Settings > Environments > release >
Deployment branches**). Required reviewers on the environment are optional;
with them, each job waits for approval.

| Secret                                    | What it is                                                                                                        |
| ----------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| `APP_STORE_CONNECT_API_KEY_ID`            | Key ID of an App Store Connect API key (role App Manager or higher) for the team that owns `whisp.chat`.          |
| `APP_STORE_CONNECT_API_ISSUER_ID`         | Issuer ID shown with that key.                                                                                    |
| `APP_STORE_CONNECT_API_KEY_P8`            | Contents of the key's `.p8` file.                                                                                 |
| `IOS_DISTRIBUTION_CERTIFICATE_P12_BASE64` | Base64 of a `.p12` with the team's Apple Distribution certificate and its private key.                            |
| `IOS_DISTRIBUTION_CERTIFICATE_PASSWORD`   | The `.p12` password.                                                                                              |
| `IOS_APP_STORE_PROFILE_BASE64`            | Base64 of the App Store provisioning profile for `whisp.chat` with Push Notifications, made for that certificate. |
| `ANDROID_UPLOAD_KEYSTORE_BASE64`          | Base64 of the Play listing's upload keystore (`.jks`).                                                            |
| `ANDROID_UPLOAD_KEYSTORE_PASSWORD`        | Keystore password.                                                                                                |
| `ANDROID_UPLOAD_KEY_ALIAS`                | Upload key alias.                                                                                                 |
| `ANDROID_UPLOAD_KEY_PASSWORD`             | Upload key password.                                                                                              |
| `ANDROID_GOOGLE_SERVICES_JSON`            | Contents of `google-services.json` for the `whisp.chat` Android app (Firebase console).                           |
| `PLAY_SERVICE_ACCOUNT_JSON`               | JSON key of the `whisp-play-publisher@whispchat-fcm` service account (below).                                     |
| `WHISP_SENTRY_DSN`                        | Sentry DSN for the apps.                                                                                          |
| `WHISP_POSTHOG_API_KEY`                   | PostHog project API key.                                                                                          |

Optional environment variable: `WHISP_POSTHOG_HOST`, the PostHog ingestion
origin (for example `https://eu.i.posthog.com`); unset uses the SDK default.

Make the base64 values with `base64 -i <file> | pbcopy` and paste them with
`gh secret set <NAME> --env release`. The workflow checks each secret before
using it and names any that are missing.

### Uploading with fastlane

The upload and store-check lanes are in `tooling/ci/release/fastlane/Fastfile`
(pinned in `tooling/ci/release/Gemfile.lock`); the decisions they make are in
`release_rules.rb` and tested in CI (`tooling/ci/release/test`). fastlane is
used for both stores rather than the Gradle Play Publisher plugin: one tool
then covers App Store Connect and Play, the Android upload stays outside the
Gradle build (so it cannot rebuild, and the upload job needs no Android SDK,
NDK or Rust), and both upload jobs work the same way on the stored artifact.

Android releases use the `whisp-play-publisher@whispchat-fcm` service account,
the same one EAS Submit used. In Play Console it can release to testing tracks
only; grant **Release to production** before the app ships on the production
track. Releases go out on the beta track with status `completed`, as with EAS.
A completed track can still be under review or propagating. Verify which version
Google Play offers on the device before reporting it as available.

The iOS distribution job verifies the exact build, export declaration and
existing external Public Beta group. It preserves existing tester notes and
enables automatic notification for new submissions. If this step fails, retry
`ios-distribute` on the same run. Waiting for review means Apple accepted the
submission. External testers get access after approval.

Update regular whisp only through Google Play or TestFlight. A direct install
of even a Play-signed APK can trigger Google's installer check. Never sideload
over a tester’s app or remove it to force an update. Wait for the store to
offer the build and verify the installed version and normal launch afterward.

## iOS

TestFlight builds use Xcode 27.2. To prevent ITMS-90725, CI checks that
`DTSDKName` in the unsigned PR archive and the exported `.ipa` identifies the
iOS 27 SDK or later. The deployment target stays at iOS 26.0. The simulator
suite uses Xcode 26.3 to preserve its existing screenshot references.

### Signing and push

- Membership in the Apple Developer team that owns `whisp.chat`. It must be the
  **same team** that signed the Expo app: the Keychain items the upgrade import
  reads are in the default access group `<TeamID>.whisp.chat`, and only an app
  signed by that team can read them. No `keychain-access-groups` entitlement is
  needed.
- CI signs manually with the distribution certificate and the App Store
  profile from the secrets above (`tooling/ci/release/ios-signing.sh`). The
  profile must have the Push Notifications capability: `Config/Release.xcconfig`
  sets `aps-environment` to `production` (Debug uses `development`), and the
  workflow refuses a profile or `.ipa` without it. When the profile expires or
  the certificate is renewed, update both secrets.
- **APNs key**: the server sends pushes through Expo's push service, which
  already holds the APNs key for `whisp.chat` under the EAS project
  `9d685be4-a82e-4a29-885f-4fbb76fb008c` (`WHISP_EAS_PROJECT_ID` in
  `Config/Release.xcconfig`). Nothing changes there; keep that key valid in the
  Expo project's credentials. The app exchanges its APNs token for an Expo push
  token under that project ID.

### Building locally

```sh
export DEVELOPER_DIR=/Applications/Xcode_27.2.app/Contents/Developer
packages/whisp-core/scripts/build-apple.sh      # release xcframework (gitignored)
cd apps/ios && xcodegen generate

xcodebuild archive \
  -project Whisp.xcodeproj -scheme Whisp -configuration Release \
  -destination 'generic/platform=iOS' -packageAuthorizationProvider netrc \
  -archivePath build/Whisp.xcarchive \
  CURRENT_PROJECT_VERSION=<build number> DEVELOPMENT_TEAM=<team id>
```

With automatic signing a signed-in team member can then export or upload from
Xcode's Organizer. To check that a release archive compiles without
credentials, add `CODE_SIGNING_ALLOWED=NO`. Use builds from the workflow for
TestFlight so every uploaded number comes from one place.

### App icon and launch screen

- `Whisp/Resources/AppIcon.icon` is an Icon Composer bundle (Liquid Glass) made
  from the Expo flame artwork: white flame on `#171717`, with dark (`#0A0A0A`)
  and tinted fills. Edit it in Icon Composer. App Store Connect takes the
  marketing image from the compiled icon; no separate 1024 px PNG is needed.
- The launch screen (`UILaunchScreen` in `project.yml`) matches the Expo
  splash: `LaunchBackground` is `#fafafa` light / `#171717` dark and
  `LaunchIcon` is the Expo `splash-icon.png` / `splash-icon-dark.png` at 100 pt.

## Android

### Signing and push

- The **upload key** of the existing Play listing (the Expo app's; with Play
  App Signing, Google holds the app signing key). For EAS-managed credentials,
  download the keystore with `eas credentials -p android` in `apps/expo` of a
  commit before the cutover. A different key cannot update the listing. Keep
  the keystore outside the repository (`*.jks` is gitignored, but do not rely
  on that).
- **Push** needs both `google-services.json` for `whisp.chat` (Firebase
  console) at `apps/android/app/google-services.json` (gitignored) and the EAS
  project ID (`-Pwhisp.easProjectId`). **Release builds fail without them**;
  for an internal build that deliberately ships without notifications, pass
  `-Pwhisp.release.allowNoPush=true`. The workflow writes the file from
  `ANDROID_GOOGLE_SERVICES_JSON` (and checks it has a `whisp.chat` client) and
  takes the project ID from `Config/Release.xcconfig`, so both platforms use
  the same one. Debug builds (`whisp.chat.dev`) get push only when the file
  also has a `whisp.chat.dev` client; otherwise they build without it.
- Release builds also need `-Pwhisp.release.apiBaseUrl=https://<backend>`
  (the workflow passes `https://whisp.chat`).

Signing is read only from Gradle properties. Put them in
`~/.gradle/gradle.properties` or pass them with `-P`:

```properties
whisp.release.apiBaseUrl=https://whisp.chat
whisp.easProjectId=9d685be4-a82e-4a29-885f-4fbb76fb008c
whisp.release.storeFile=/absolute/path/to/upload-keystore.jks
whisp.release.storePassword=...
whisp.release.keyAlias=...
whisp.release.keyPassword=...
```

All four `whisp.release.store*/key*` properties must be set together; with none
set the release outputs are unsigned, and a partial set fails the build.

### Building locally

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
packages/whisp-core/scripts/build-android.sh    # libwhisp_core.so + Kotlin bindings (gitignored)
cd apps/android
./gradlew :app:bundleRelease -Pwhisp.versionCode=<build number>
# app/build/outputs/bundle/release/app-release.aab
# app/build/outputs/mapping/release/mapping.txt (R8 mapping)
```

To check a release build locally without the upload key or Firebase config,
sign with a throwaway keystore made outside the repo and opt out of push:

```sh
keytool -genkeypair -keystore /tmp/placeholder.jks -storepass placeholder \
  -keypass placeholder -alias upload -keyalg RSA -keysize 2048 -validity 1 -dname CN=placeholder
./gradlew :app:assembleRelease -Pwhisp.release.apiBaseUrl=https://release-check.invalid \
  -Pwhisp.release.allowNoPush=true \
  -Pwhisp.release.storeFile=/tmp/placeholder.jks -Pwhisp.release.storePassword=placeholder \
  -Pwhisp.release.keyAlias=upload -Pwhisp.release.keyPassword=placeholder
```

### What the release build sets up

- R8 with resource shrinking. `app/proguard-rules.pro` keeps JNA and the
  UniFFI bindings (`whisp.chat.core.**`, loaded by reflection from
  `libwhisp_core.so`) and the kotlinx.serialization navigation keys; the other
  SDKs bring their own consumer rules. The workflow uploads `mapping.txt` with
  each bundle for readable crashes.
- ABIs are limited to those whisp-core is built for (`arm64-v8a`,
  `armeabi-v7a`, `x86_64`).
- Adaptive icon from the Expo layers (`#171717` background, white flame
  foreground, monochrome layer for themed icons).
- Splash (Android 12+ SplashScreen): `#fafafa` light / `#171717` dark with the
  Expo splash flame. Android 10 and 11 show the window background instead.
- Notification small icon from the Expo `notification-icon.png`.
- `allowBackup="false"` and `dataExtractionRules` that exclude every domain from
  cloud backup and device transfer: restoring old MLS state can roll back
  ratchets, and the secure store is bound to this device's Keystore key.

## Crash reporting and analytics

Sentry and PostHog are off in any build that does not set their keys; there
are no defaults in source. The release workflow requires `WHISP_SENTRY_DSN` and
`WHISP_POSTHOG_API_KEY` and fails before building without them.

| Setting                | iOS build setting (`xcodebuild` or `Config/Local.xcconfig`) | Android Gradle property      |
| ---------------------- | ----------------------------------------------------------- | ---------------------------- |
| Sentry DSN             | `WHISP_SENTRY_DSN`                                          | `whisp.sentryDsn`            |
| PostHog project key    | `WHISP_POSTHOG_API_KEY`                                     | `whisp.posthogApiKey`        |
| PostHog host           | `WHISP_POSTHOG_HOST` (https origin; empty uses the default) | `whisp.posthogHost`          |
| PostHog session replay | `WHISP_POSTHOG_SESSION_REPLAY` (`YES`/`NO`, default off)    | `whisp.posthogSessionReplay` |

Release builds report to the Sentry environment `production`, debug builds to
`development`. Session replay stays off. The optional `release` environment
secret `SENTRY_AUTH_TOKEN` authorizes symbol uploads to `whisplabs/whisp`.
Use a dedicated CI token with release upload access. Never ship it in an
app or set it as a public environment variable. The DSN alone cannot upload symbols.

If the token is missing or an upload fails, the beta can still ship. Retrieve
the matching release artifact within 30 days. With the Sentry CLI authenticated
for this project, extract `dSYMs.zip` and run `sentry debug-files upload dSYMs`
for iOS. For Android run
`sentry proguard upload --uuid "$(cat mapping-uuid.txt)" mapping.txt`.
The Android library ships without symbols. Unzip
`BUNDLE-METADATA/com.android.tools.build.debugsymbols` from `whisp.aab` and run
`sentry debug-files upload` on it too.
Keep the UUID with the mapping for that exact bundle. Symbols can decode
recorded frames only. They cannot recover a missing watchdog stack.

## Privacy and export compliance

- `apps/ios/Whisp/Resources/PrivacyInfo.xcprivacy` declares the required-reason
  APIs the app and whisp-core call (UserDefaults `CA92.1`, file timestamps
  `C617.1`) and the data collected: Discord name, email and account IDs, a
  per-install device ID and push token, safety report text, and, when their
  keys are set, Sentry crash and diagnostic data (tracing and app hang tracking
  are off, so no performance data), and PostHog product interaction, other usage data (screens,
  and masked session replay when a build turns it on), the coarse location
  PostHog derives from the IP address, and the per-install anonymous IDs both
  SDKs send. The emote picker sends search terms directly to 7TV without a
  whisp account identifier. Declare in-app searches as unlinked, for app
  functionality. `PrivacyManifestTests` checks the search disclosure and the
  Sentry and PostHog configuration. Photos, videos and captions are end-to-end encrypted and are not
  collected. Sentry and PostHog ship their own manifests for the APIs they
  call. Keep the App Store Connect privacy answers and the Play data safety
  form in line with this file; update all three when an SDK or a data flow
  changes.
- `ITSAppUsesNonExemptEncryption` stays `false`, as in the Expo app, which
  relied on the questionnaire's exemption for standard encryption used to
  protect user communications (with France excluded from distribution).
  **The native apps add post-quantum MLS (X-Wing: ML-KEM-768 + X25519,
  `docs/native/pq-mls.md`). Reassess this against App Store Connect's export
  compliance questionnaire before the first native submission**: confirm the
  algorithms still fall under the exemption (they are published, standard
  algorithms used only for end-to-end message encryption), record the answer,
  and change the key (and upload documentation) if the assessment says
  otherwise. Do the same for the Play Console export declarations. The release
  workflow uploads builds with the current key; it does not answer the
  questionnaire.

## Before the first native release

1. Server first: migrations 0010 and 0011 and the post-quantum API are live
   (see "Order of deployment").
2. The `release` environment has every secret above, and is limited to `main`.
3. `BUILD_NUMBER_OFFSET` is above every Expo/EAS build number in both stores.
4. The shared version and base run in `apps/Version.xcconfig` give a version
   above the previous store releases.
5. Export compliance reassessed for post-quantum MLS.
6. After the run, test the upgrade on real devices: install the current store
   Expo build, sign in, send a whisp, then install the TestFlight build (or the
   Play beta) over it. Only then submit for App Store review or promote on
   Play.
