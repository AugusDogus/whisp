# Releasing the native apps

The native apps replace the Expo app in place: same App Store record and Play
listing, same bundle and application ID (`whisp.chat`), same signing identity.
On first launch they import the Expo app's session and MLS state
(`docs/native/migration.md`). This document covers cutting a release and the
order it must reach users in.

## Order of deployment

The server goes first, always.

1. **Database migration.** Apply every pending Drizzle migration to the
   production Turso database, including `0010_mls_ciphersuites` (additive; see
   `docs/native/pq-mls.md`). From the repository root, with production
   credentials in the environment of the machine running it (never in the
   repo): `bun db:migrate`.
2. **API.** Deploy the `apps/nextjs` build that contains the post-quantum
   `mls.*` procedures. Confirm it is live before going on: `mls.lastResortKey`
   accepts `ciphersuite`, and `mls.prepare` returns `encryption`.
3. **Native clients.** Only now submit the iOS and Android builds. A native
   client publishes X-Wing (`0x004F`) KeyPackages on its first
   `prepareDevice`; a pre-PQ API ignores `ciphersuite` and stores them as
   classical, which later breaks sends to that device (see "Rolling the API
   back" in `docs/native/pq-mls.md`).
4. **Expo installs.** The Expo app's source was removed at the cutover, but its
   installs keep working (with classical conversations) until they update to
   the native app, which imports their state.

Rolling back the API after native clients are out is not transparent; follow
`docs/native/pq-mls.md` ("Rolling the API back"). Never down-migrate 0010.

## Versions and build numbers

|                      | iOS                                                                                                                                                 | Android                                                      |
| -------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------ |
| User-visible version | `MARKETING_VERSION` in `apps/ios/Config/Version.xcconfig` (0.3.0)                                                                                   | `versionName` in `apps/android/app/build.gradle.kts` (0.3.0) |
| Build number         | `CURRENT_PROJECT_VERSION` in `Version.xcconfig` (default 1); override per build with `CURRENT_PROJECT_VERSION=<n>` on the `xcodebuild` command line | `-Pwhisp.versionCode=<n>` (default 1)                        |

The Expo app used EAS remote versioning (`appVersionSource: remote` with
`autoIncrement`), so App Store Connect and Play already hold builds with
EAS-assigned numbers. The first native build must use a higher number than
the latest one in each store: check App Store Connect (TestFlight, build list)
and Play Console (App bundle explorer), or run
`eas build:version:get -p ios` / `-p android` in `apps/expo` of a commit before
the cutover (the Expo app is no longer in the tree). Keep incrementing
from there; never reuse a number.

If 0.3.0 has already been released on the App Store by the Expo app, App Store
Connect will not accept new builds for it: bump `MARKETING_VERSION` and
`versionName` together.

## iOS: archive and TestFlight

Credentials (none of them live in the repo):

- Membership in the Apple Developer team that owns `whisp.chat`. It must be the
  **same team** that signed the Expo app: the Keychain items the upgrade import
  reads are in the default access group `<TeamID>.whisp.chat`, and only an app
  signed by that team can read them. No `keychain-access-groups` entitlement is
  needed.
- A distribution certificate and an App Store provisioning profile for
  `whisp.chat` with the Push Notifications capability (`aps-environment`
  `production`, set by `Config/Release.xcconfig`; Debug uses `development`).
  With automatic signing, Xcode fetches both for a signed-in team member.
- For CI uploads, an App Store Connect API key (issuer ID, key ID, `.p8`).
- APNs: the server pushes through Expo's push service, which already holds the
  APNs key for `whisp.chat`. Nothing changes there.

Steps:

```sh
export DEVELOPER_DIR=/Applications/Xcode-26.3.0.app/Contents/Developer
packages/whisp-core/scripts/build-apple.sh      # release xcframework (gitignored)
cd apps/ios && xcodegen generate

xcodebuild archive \
  -project Whisp.xcodeproj -scheme Whisp -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath build/Whisp.xcarchive \
  CURRENT_PROJECT_VERSION=<build number> DEVELOPMENT_TEAM=<team id>

cat > build/ExportOptions.plist <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>destination</key><string>upload</string>
  <key>teamID</key><string>TEAM_ID</string>
</dict></plist>
EOF
xcodebuild -exportArchive -archivePath build/Whisp.xcarchive \
  -exportOptionsPlist build/ExportOptions.plist -exportPath build/export \
  -allowProvisioningUpdates
  # CI: add -authenticationKeyPath/-authenticationKeyID/-authenticationKeyIssuerID
```

`destination: upload` sends the build straight to App Store Connect. It shows
up in TestFlight after processing; add it to the internal group, test the
upgrade from the current Expo build on a real device (install the App Store
Expo build, sign in, send a whisp, then install the TestFlight build over it),
and only then submit for review.

To check that a release archive compiles without credentials, as CI can:
`xcodebuild archive ... CODE_SIGNING_ALLOWED=NO`.

### App icon and launch screen

- `Whisp/Resources/AppIcon.icon` is an Icon Composer bundle (Liquid Glass) made
  from the Expo flame artwork: white flame on `#171717`, with dark (`#0A0A0A`)
  and tinted fills. Edit it in Icon Composer. App Store Connect takes the
  marketing image from the compiled icon; no separate 1024 px PNG is needed.
- The launch screen (`UILaunchScreen` in `project.yml`) matches the Expo
  splash: `LaunchBackground` is `#fafafa` light / `#171717` dark and
  `LaunchIcon` is the Expo `splash-icon.png` / `splash-icon-dark.png` at 100 pt.

### Privacy and export compliance

- `Whisp/Resources/PrivacyInfo.xcprivacy` declares the required-reason APIs the
  app and whisp-core call (UserDefaults `CA92.1`, file timestamps `C617.1`) and
  the data collected: Discord name, email and account IDs, a per-install
  device ID and push token, safety report text, and, when their keys are set,
  Sentry crash/performance/diagnostic data and PostHog product interaction.
  Photos, videos and captions are end-to-end encrypted and are not collected.
  Sentry and PostHog ship their own manifests for the APIs they call. Keep the
  App Store Connect privacy answers in line with this file; update both when
  an SDK or a data flow changes.
- `ITSAppUsesNonExemptEncryption` stays `false`, as in the Expo app, which
  relied on the questionnaire's exemption for standard encryption used to
  protect user communications (with France excluded from distribution).
  **The native apps add post-quantum MLS (X-Wing: ML-KEM-768 + X25519,
  `docs/native/pq-mls.md`). Reassess this against App Store Connect's export
  compliance questionnaire before the first native submission**: confirm the
  algorithms still fall under the exemption (they are published, standard
  algorithms used only for end-to-end message encryption), record the answer,
  and change the key (and upload documentation) if the assessment says
  otherwise. Do the same for the Play Console export declarations.

## Android: bundle and Play internal testing

Credentials (none of them live in the repo):

- The **upload key** of the existing Play listing (the Expo app's; with Play
  App Signing, Google holds the app signing key). For EAS-managed credentials,
  download the keystore with `eas credentials -p android` in `apps/expo` of a
  commit before the cutover. A
  different key cannot update the listing. Keep the keystore outside the
  repository (`*.jks` is gitignored, but do not rely on that).
- `google-services.json` for `whisp.chat` (Firebase console), placed at
  `apps/android/app/google-services.json` (gitignored) so push works. Without
  it the build succeeds with push turned off.
- The EAS project ID the server's Expo push credentials belong to.
- For CI uploads, a Play Console service account JSON key.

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

Steps:

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
packages/whisp-core/scripts/build-android.sh    # libwhisp_core.so + Kotlin bindings (gitignored)
cd apps/android
./gradlew :app:bundleRelease -Pwhisp.versionCode=<build number>
# app/build/outputs/bundle/release/app-release.aab
# app/build/outputs/mapping/release/mapping.txt (R8 mapping)
```

Upload the `.aab` to the **Internal testing** track in Play Console (or with
the service account via `fastlane supply` / the Play Developer API), with
`mapping.txt` as its deobfuscation file. Test the upgrade over the current
Expo build on a real device, then promote to closed, open, or production.

To check a release build locally without the upload key, sign with a throwaway
keystore made outside the repo:

```sh
keytool -genkeypair -keystore /tmp/placeholder.jks -storepass placeholder \
  -keypass placeholder -alias upload -keyalg RSA -keysize 2048 -validity 1 -dname CN=placeholder
./gradlew :app:assembleRelease -Pwhisp.release.apiBaseUrl=https://release-check.invalid \
  -Pwhisp.release.storeFile=/tmp/placeholder.jks -Pwhisp.release.storePassword=placeholder \
  -Pwhisp.release.keyAlias=upload -Pwhisp.release.keyPassword=placeholder
```

### What the release build sets up

- R8 with resource shrinking. `app/proguard-rules.pro` keeps JNA and the
  UniFFI bindings (`whisp.chat.core.**`, loaded by reflection from
  `libwhisp_core.so`) and the kotlinx.serialization navigation keys; the other
  SDKs bring their own consumer rules. Upload `mapping.txt` for readable
  crashes.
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
