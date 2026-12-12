# native-dev

A fully local backend for the native iOS and Android apps and the
`tooling/native-e2e` suite. Everything runs on this machine with fake
credentials. Nothing talks to production whisp, Discord, Upstash, UploadThing,
or Expo push.

## Quick start

```sh
bun install                                   # once, at the repository root
bun tooling/native-dev/cli.ts up              # start everything (about 30 s the first time)
bun tooling/native-dev/cli.ts seed            # alice + bob, friends; prints session tokens
cargo test --manifest-path tooling/native-e2e/Cargo.toml   # end-to-end suite
bun tooling/native-dev/cli.ts down            # stop (data kept)
```

Requirements: bun, `sqld` (`brew install tursodatabase/tap/sqld`), OpenSSL 3.

## Commands

All commands are `bun tooling/native-dev/cli.ts <command>`.

| Command                  | What it does                                                                                                                                                                                                                                                           |
| ------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `up`                     | Creates the local CA, starts sqld, the fake services, and `next dev`, applies the Drizzle migrations (including the `mls_event_epoch` trigger), and warms the API routes. Processes run in the background; logs are in `.data/logs/`. Does nothing if already running. |
| `down`                   | Stops every process the stack started. Data is kept.                                                                                                                                                                                                                   |
| `reset`                  | `down`, deletes the database, uploads, and logs (keeps the CA), then `up` again if it was running.                                                                                                                                                                     |
| `status`                 | Shows processes and URLs.                                                                                                                                                                                                                                              |
| `seed [options]`         | Creates users and Better Auth sessions directly in the database and prints JSON. See below.                                                                                                                                                                            |
| `ios-trust [udid]`       | Adds the local CA to the booted iOS Simulator, or to the one with that UDID when several are booted (`simctl keychain add-root-cert`).                                                                                                                                 |
| `android-trust [serial]` | Installs the local CA as a user certificate on the emulator (needs `adb root`, so a Google APIs image, not Play Store; adbd is unrooted again afterwards, which drops `adb reverse` forwards, so it runs `android-reverse` again).                                     |
| `android-reverse`        | `adb reverse` for the API, upload, and file ports, so `localhost` URLs work in the emulator.                                                                                                                                                                           |

## What runs

| Service                                 | Address                          | Notes                                                                                                                 |
| --------------------------------------- | -------------------------------- | --------------------------------------------------------------------------------------------------------------------- |
| Next.js API (`apps/nextjs`, `next dev`) | `127.0.0.1:3000`                 | iOS Simulator: `http://localhost:3000`. Android emulator: `http://10.0.2.2:3000`.                                     |
| libSQL (`sqld`)                         | `127.0.0.1:18080`                | Data in `.data/db`.                                                                                                   |
| Upstash Redis REST shim                 | `127.0.0.1:18079`                | In memory. Implements the commands `@upstash/ratelimit` uses (the sliding-window Lua script is ported to TypeScript). |
| UploadThing ingest (fake)               | `https://127.0.0.1:18443`        | TLS with the local CA. Verifies presigned URLs, stores uploads, and drives the API's upload callback.                 |
| UploadThing files (fake)                | `http://127.0.0.1:18082/f/<key>` | Serves stored uploads (the `ufsUrl`).                                                                                 |

Everything listens on loopback only: the fakes trust anyone holding the
committed fake keys. Setting `NATIVE_DEV_PUBLIC_HOST` to a LAN address (for
physical devices) makes the API, ingest and file server listen on all interfaces;
`up` warns, and anyone on that network can then reach them.

All ports can be changed with `NATIVE_DEV_API_PORT`, `NATIVE_DEV_SQLD_PORT`,
`NATIVE_DEV_REDIS_PORT`, `NATIVE_DEV_INGEST_PORT`, and `NATIVE_DEV_FILES_PORT`.
`NATIVE_DEV_DATA_DIR` moves `.data/`.

### Environment given to the API

`up` builds the API's environment from scratch (only `PATH`, `HOME`, and similar
are inherited), so a production `.env` or shell variables never leak in. The
repository's `.env` is not read. Values are in `config.ts`:

- `DATABASE_URL` / `DATABASE_TOKEN`: the local sqld.
- `AUTH_SECRET`: a fixed local secret. `seed` signs session cookies with it.
- `AUTH_DISCORD_ID`, `AUTH_DISCORD_SECRET`, `DISCORD_BOT_TOKEN`, `OAUTH_PROXY_SECRET`: fakes. Discord OAuth does not work locally; use dev sessions instead. Seeded users have no linked Discord account, so profile refreshes never call Discord.
- `UPSTASH_REDIS_REST_URL` / `UPSTASH_REDIS_REST_TOKEN`: the shim.
- `UPLOADTHING_TOKEN`: base64 JSON `{apiKey, appId, regions, ingestHost}` with a fake `sk_` key. `UPLOADTHING_INGEST_URL` and `UPLOADTHING_API_URL` point at the fake; `UPLOADTHING_IS_DEV=false` selects production-style callbacks; `UPLOADTHING_CALLBACK_URL` is the API on loopback.
- `NODE_EXTRA_CA_CERTS`: the local CA, so the API can reach the fake ingest over TLS.

Push notifications only go to users with push tokens. Seeded users have none,
so nothing is sent to Expo.

### How the UploadThing fake works

It follows `uploadthing@7.7.4` with `isDev: false`:

1. The client (whisp_mls `send_api.rs`) POSTs `/api/uploadthing?actionType=upload&slug=imageUploader`. The API runs the route middleware, signs `https://<ingest>/<key>?expires=...&x-ut-*=...&signature=hmac-sha256=...` with the API key, and registers the route metadata at `POST /route-metadata` on the fake.
2. The device PUTs the multipart body (part `file`) to that URL. The fake checks the HMAC, expiry, app ID, and size, stores the file, and POSTs the signed `uploadthing-hook: callback` request to the API, which runs `onUploadComplete` (creating the message and deliveries).
3. The API reports `POST /callback-result`; the fake then answers the PUT with the file data and `serverData`.

`UTApi.deleteFiles` (used by `messages.cleanupIfAllRead`) reaches the fake's
`POST /v6/deleteFiles` and removes the stored file.

whisp_mls accepts only `https` upload URLs, so devices must trust the local CA.
The CA is name-constrained to the upload host's names (`localhost`, `127.0.0.1`,
`::1`, `10.0.2.2`, and `NATIVE_DEV_PUBLIC_HOST`), so its key cannot mint
certificates for other sites. Changing the public host reissues the CA; trust it
again on each device:

- iOS Simulator: `bun tooling/native-dev/cli.ts ios-trust` (once per simulator).
- Android emulator: run `android-reverse` so `localhost:18443` reaches this machine, and `android-trust` to install `.data/tls/ca.pem` as a user CA (or install it through Settings on Play Store images). The debug app trusts user CAs (`network_security_config` with `<certificates src="user"/>` in debug). Debug builds also need cleartext allowed for `10.0.2.2` and `localhost`.
- Physical devices or a LAN setup: set `NATIVE_DEV_PUBLIC_HOST=<LAN IP>` before `up`; upload and file URLs then use that host, the certificate is reissued for it, and the API, ingest and file server listen on all interfaces (use a trusted network).

## Seeding users

```sh
bun tooling/native-dev/cli.ts seed                                  # alice, bob; friends
bun tooling/native-dev/cli.ts seed --users alice,bob,carol --friends alice:bob,alice:carol
bun tooling/native-dev/cli.ts seed --count 5                         # user1..user5, all friends
bun tooling/native-dev/cli.ts seed --users dave --no-friends --no-policy
```

Output (stdout; errors go to stderr):

```json
{
  "users": [
    {
      "id": "…",
      "name": "alice",
      "discordUsername": "alice",
      "email": "alice@native-dev.invalid",
      "sessionToken": "<token>.<signature>"
    }
  ]
}
```

- Users are keyed by name (`<slug>@native-dev.invalid`): seeding an existing name reuses the user and creates an additional session.
- The content policy is accepted unless `--no-policy` (sharing needs it).
- `sessionToken` is the **signed** Better Auth cookie value. Pass it to `WhispCore.signInWithDevSession(sessionToken:)` (Kotlin `signInWithDevSession(sessionToken)`), or send it as the `better-auth.session_token` cookie with curl.

## Tests

```sh
bun test tooling/native-dev                                   # shim and fake unit tests
cargo test --manifest-path tooling/native-e2e/Cargo.toml       # needs `up`
```

The E2E suite skips with a message when the stack is down; set
`NATIVE_E2E_REQUIRE_STACK=1` to make that a failure instead.

Every wait in the suite (a delivery after `Sent`, a live update, an
unconfirmed upload) polls with backoff for up to `NATIVE_E2E_TIMEOUT_SECS`
(default 90) and then fails with what it expected and what it last saw. Busy
responses (connection failures, timeouts, HTTP 408/425/429/5xx) are retried
within that time; any other error fails at once. On a heavily loaded machine,
raise the limit rather than adding sleeps.
