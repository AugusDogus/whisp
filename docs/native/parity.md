# Expo to native parity

The native apps replaced the Expo app (`apps/expo`, now only in git history).
These are the differences kept on purpose.

- **Manual 60 FPS, HDR and night-mode toggles** are not offered. iOS keeps
  AVFoundation's automatic video HDR and enables the system low-light boost;
  Android uses CameraX defaults. Sent videos are compressed to 720p anyway.
- **Send to myself** (`preview-settings.tsx`) only existed in the
  `whisp.chat.preview` EAS build. The native apps have no preview variant;
  dev sessions from `tooling/native-dev` cover self-testing.
- **Ciphertext prefetch and offline lists.** whisp-core restores encrypted
  friend, request, group and direct inbox metadata for the current login.
  Inbox refresh preloads up to two encrypted attachments in memory, each
  at most 6 MiB. The viewer opens one whisp ahead. Every display still
  requires an online claim.
- **Startup diagnostics** (expo-updates launch logs) have no native
  counterpart; Sentry's native crash handler covers launch crashes.
- **One-time "captions are burned in" video save alert** is obsolete: captions
  were always burned in on native.
- **PostHog identify** sends no email (whisp-core's `Account` has none).
