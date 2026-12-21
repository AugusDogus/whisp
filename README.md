<h1 align="center">whisp</h1>

<p align="center">Ephemeral messages and photos for your closest friends.</p>

<p align="center">
  <picture>
    <source media="(max-width: 640px)" srcset="docs/screenshots/overview-mobile.webp" />
    <img src="docs/screenshots/overview.webp" alt="whisp for Android showing view-once photos, drawing tools, sharing with friends, read receipts, and end-to-end encryption" width="900" />
  </picture>
</p>

<p align="center">
  <a href="https://whisp.chat">Visit whisp</a>
  &middot;
  <a href="docs/development.md">Development</a>
  &middot;
  <a href="docs/operations.md">Deployment &amp; maintenance</a>
</p>

## How whisp is built

| Path                  | What it is                                                                                                                                                                                      |
| --------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `apps/ios`            | The iOS app: SwiftUI with Liquid Glass, iOS 26 and later, generated with XcodeGen.                                                                                                              |
| `apps/android`        | The Android app: Jetpack Compose with Material 3 Expressive, Android 10 and later.                                                                                                              |
| `packages/whisp-core` | The Rust SDK both apps share. It owns the session, the tRPC client, every feature's logic, MLS, attachments, and the durable send journal, and exposes them to Swift and Kotlin through UniFFI. |
| `packages/whisp-mls`  | The MLS and attachment crypto under whisp-core (OpenMLS, age streaming encryption).                                                                                                             |
| `apps/nextjs`         | The website and the API (`packages/api`, tRPC), with Better Auth (`packages/auth`) and a Turso database (`packages/db`).                                                                        |
| `tooling/native-dev`  | A fully local backend for the apps and the end-to-end tests: database, API, and fakes for Discord, Upstash, and UploadThing.                                                                    |
| `tooling/native-e2e`  | Rust end-to-end tests of whisp-core against that local backend.                                                                                                                                 |

Photos and videos are end-to-end encrypted with MLS (RFC 9420). Conversations
use a hybrid post-quantum suite (X-Wing, `0x004F`) whenever every device in
them supports it, and fall back to the classical suite otherwise; the apps say
when an older whisp turned post-quantum protection off. The server only sees
ciphertext and delivery metadata.

The native apps replaced the earlier Expo app in place (same App Store record,
Play listing, and bundle ID `whisp.chat`) and import its session and keys on
first launch.

More detail:

- [Development](docs/development.md): local setup for the apps, Rust core, and backend.
- [Operations](docs/operations.md): deploy and release order, previews, maintenance.
- [whisp-core contract](docs/native/core-contract.md), [post-quantum MLS](docs/native/pq-mls.md), [Expo import](docs/native/migration.md), [releases](docs/native/release.md), [Expo parity checklist](docs/native/parity.md).
- [MLS protocol notes](packages/whisp-mls/README.md).
