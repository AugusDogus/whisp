# Development

[Back to README](../README.md) · [Operations](operations.md)

whisp is two native apps (`apps/ios`, `apps/android`) on a shared Rust core
(`packages/whisp-core`, with the MLS crate `packages/whisp-mls`), and a Next.js
website and API (`apps/nextjs`). Day-to-day app work runs entirely against the
local stack in `tooling/native-dev`: no Turso, Discord, or production
credentials needed.

## 🛠️ Prerequisites

- [Bun](https://bun.sh/) (version pinned in `package.json#packageManager`) and Node 22.19 or later.
- Rust (CI pins 1.96.1) with the mobile targets:

  ```bash
  rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios \
    aarch64-linux-android x86_64-linux-android armv7-linux-androideabi
  cargo install cargo-ndk --version 4.1.2 --locked
  ```

- iOS: macOS with **Xcode 26.3** at `/Applications/Xcode-26.3.0.app`, an iOS 26
  Simulator, and [XcodeGen](https://github.com/yonaskolb/XcodeGen)
  (`brew install xcodegen`). The scripts select Xcode through `DEVELOPER_DIR`;
  never change the global `xcode-select`.
- Android: the Android SDK at `~/Library/Android/sdk` (or `ANDROID_HOME`) with
  platform **android-37.2**, build-tools 37.0.0, NDK 27.1.12297006, and JDK 17.
  An Android 10+ emulator (API 36 images work well).
- `sqld` for the local database: `brew install tursodatabase/tap/sqld`, and OpenSSL 3.

## 1. Install

```bash
git clone https://github.com/AugusDogus/whisp
cd whisp
bun install
```

## 2. Build the Rust core for the apps

The generated bindings and native libraries are gitignored. Build them once,
and again after any change to `packages/whisp-core` or `packages/whisp-mls`:

```bash
packages/whisp-core/scripts/build-apple.sh     # XCFramework + Swift API
packages/whisp-core/scripts/build-android.sh   # .so per ABI + Kotlin API
```

See [the core contract](native/core-contract.md#building-the-bindings) for
what they produce.

## 3. Start the local stack

```bash
bun tooling/native-dev/cli.ts up      # sqld, next dev, fake Upstash/UploadThing, migrations
bun tooling/native-dev/cli.ts seed    # alice and bob, already friends; prints session tokens
```

The API listens on `http://localhost:3000` (`http://10.0.2.2:3000` from the
Android emulator). `bun tooling/native-dev/cli.ts ios-trust` and
`android-trust` install the local CA the fake UploadThing uses, and
`android-reverse` forwards the ports to the emulator. Everything is described
in [`tooling/native-dev/README.md`](../tooling/native-dev/README.md).

### Dev sign-in

Discord OAuth does not work against the local stack. Debug builds offer
**Developer sign-in** on the sign-in screen instead: paste a `sessionToken`
printed by `seed`. You can also pass it at launch:

- iOS: launch argument `-WhispDevSessionToken <token>`.
- Android: intent extra `whisp.dev.sessionToken`.

## 4. Run the apps

iOS (Debug talks to `http://localhost:3000`; override in the gitignored
`apps/ios/Config/Local.xcconfig`, see `Debug.xcconfig`):

```bash
cd apps/ios
xcodegen generate
open Whisp.xcodeproj        # or: xcodebuild -scheme Whisp -destination 'platform=iOS Simulator,name=iPhone 17 Pro' build
```

Android (Debug talks to `http://10.0.2.2:3000`; override with
`-Pwhisp.debug.apiBaseUrl=...` or in `apps/android/gradle.properties`):

```bash
cd apps/android
./gradlew :app:installDebug
```

Debug builds install as `whisp.chat.dev` next to a store build.

## 5. Tests and checks

```bash
# Rust
cargo test --locked --manifest-path packages/whisp-mls/Cargo.toml
cargo test --locked --manifest-path packages/whisp-core/Cargo.toml
cargo test --manifest-path tooling/native-e2e/Cargo.toml        # needs the stack up

# iOS (from apps/ios, after xcodegen generate)
xcodebuild test -project Whisp.xcodeproj -scheme Whisp \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro'

# Android (from apps/android)
./gradlew :app:testDebugUnitTest :app:verifyRoborazziDebug :app:lintDebug :app:assembleDebug

# TypeScript (repository root)
bun typecheck
bun lint
bun format
bun --filter @acme/api test
```

Roborazzi screenshot goldens live in `apps/android/app/src/test/screenshots`;
re-record changed ones with `./gradlew :app:recordRoborazziDebug`.

If `xcodebuild` hangs at "Resolve Package Graph" while fetching the Sentry
binaries, pass `-packageAuthorizationProvider netrc`.

## 🔐 Working on the website and API against Turso

Only needed when you work on `apps/nextjs` with a real database or Discord
OAuth rather than the local stack.

1. `cp .env.example .env` and fill in the Turso, Discord, and UploadThing values.
2. Generate the Better Auth schema when the auth config changes:
   `bun run --filter @acme/auth generate` (writes `packages/db/src/auth-schema.ts`;
   `packages/auth/script/auth-cli.ts` exists only for this).
3. Apply migrations to a disposable database with `bun db:migrate` (or
   `bun db:push` for throwaway schemas), then `bun dev:next`.

Discord OAuth needs a URL Discord can reach. Run a tunnel
(`cloudflared tunnel --url http://localhost:3000` or `ngrok http 3000`), set
`LOCAL_URL` to it, and register
`https://<tunnel>/api/auth/callback/discord` as a redirect URI. Point a Debug
app at the tunnel through `Local.xcconfig` or `-Pwhisp.debug.apiBaseUrl`.
Deployed previews and production use Better Auth's OAuth proxy instead
([Operations](operations.md#pull-request-previews)).

## 🛠️ Available scripts

```bash
bun dev                 # Run every workspace's dev task (Next.js)
bun dev:next            # Next.js and its packages only
bun db:migrate          # Apply committed migrations
bun db:push             # Push schema changes to a disposable database
bun db:studio           # Open Drizzle Studio
bun lint / lint:fix     # Oxlint
bun format / format:fix # Oxfmt
bun typecheck           # TypeScript checks
bun build               # Build all packages
```
