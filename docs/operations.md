# Operations

[Back to README](../README.md) · [Development](development.md)

## 🚀 Release and deploy order

The server always goes first, because native clients depend on server
procedures that older APIs do not have:

1. **Database.** Merging to `main` makes Vercel apply committed Drizzle
   migrations before the production build (below), including
   `0010_mls_ciphersuites` and `0011_mls_operation_created_at` for the
   post-quantum MLS release. For a manual run, use `bun db:migrate` with
   production credentials in the shell of the machine running it, never in the
   repository.
2. **API and website.** The Vercel production deployment of `apps/nextjs`.
   Confirm it is live (`/api/health`, `/api/health/db`, and `mls.capabilities`
   answering with both ciphersuites) before releasing apps.
3. **Native apps.** Beta releases follow successful deployment and CI.
   Step-by-step instructions, secrets, push credentials, and the post-quantum
   rollback rules are in [Releasing the native apps](native/release.md) and
   [post-quantum MLS](native/pq-mls.md).

Rolling the API back after post-quantum clients are out is not transparent;
follow "Rolling the API back" in `docs/native/pq-mls.md`. Installs of the old
Expo app keep working with classical conversations until they update; the
native app imports their session and keys on first launch
([migration](native/migration.md)).

## Sentry diagnostics

The website, API and native apps share `whisplabs/whisp`. Set
`NEXT_PUBLIC_SENTRY_DSN` in Vercel before building the website. Without it,
the web SDK stays disabled. Native builds use `WHISP_SENTRY_DSN` and have
[separate symbol upload credentials](native/release.md).

- Start with `environment:production`, the platform and the affected release.
  For web events, filter by `operation`, then `procedure` and `status` where
  available. A server-side tRPC failure like `operation:trpc procedure:mls.delivery`
  is reported once on the server. Expected client errors such as 401 stay out.
- For failed opens, search `category:viewer` and inspect `stage`. Check
  `operation`, `failure` and `status` for the cause. A slow-viewer warning
  means a visible request was still waiting after 15 seconds. Speculative
  preloads and already-viewed messages do not generate failure events.
- For other native errors, inspect `action`, `category:send` and the last
  navigation breadcrumbs. Repeated identical handled failures are suppressed
  for 30 seconds per app process. SDK crash reports bypass this filter.
- Keep request bodies, message and delivery IDs, credentials, signed URLs,
  media, search terms and user text out of diagnostics. The web scrubber
  rebuilds events from fixed operation labels, status, release and code
  locations. Native events retain the signed-in account ID for support.
  Test changes with local transports and fake data.

## 📊 Database Maintenance

### Automatic production migrations

Vercel applies committed Drizzle migrations before every production build, outside
Turbo's build cache. A migration failure stops the deployment. Already-applied
migrations are skipped, so redeployments do not repeat them. No manual database
command is needed after merging a PR.

When changing the schema, run `bun db:generate` and commit the SQL and metadata in
`packages/db/drizzle` with the code change. CI checks that the committed migrations
match the schema. Use a custom Drizzle migration for data transformations. Do not
edit applied migrations; add a forward migration instead.

The initial baseline adopts the existing production tables without replacing
them or their data. Keep future migrations compatible with the running app,
because they run before the new deployment replaces it. `bun db:push` remains a
development tool for disposable databases. Local application builds do not apply
migrations automatically; `bun db:migrate` is available when needed.

### Pull request previews

[The preview workflow](../.github/workflows/preview.yml) deploys same-repository
PRs to Vercel with a Turso database branch named `whisp-pr-<number>`.
Fork and Dependabot PRs do not receive preview deployments.

Each branch copies the main database's schema and data using Turso's native
branching API, equivalent to `turso db create whisp-pr-<number> --from-db <main-db>`.
It uses the source database's existing group; no separate preview group is needed.
The workflow then applies the PR's committed Drizzle migrations
and passes the branch's credentials to both the Vercel build and runtime.
Before deploying, initialization clears inherited `push_token` rows in the branch.
A transactional marker makes this a one-time operation per branch, including
existing previews upgraded to this workflow. Later deployments retain tokens
registered by preview devices. The source database is never changed.
Later pushes reuse the branch without copying the source again. Changes to the branch do not
affect the source database and are not merged back into it.
Previews exercise the same migrations that production will apply on merge.
When adopting migrations, recreate older disposable preview databases that had
already received untracked schema changes through `db:push`.

Closing or merging the PR disables new uploads, deletes its completed UploadThing
files, then deletes its database branch. Reopening branches from the current main
database again.
Deployment and cleanup share a concurrency group and run serially. Pending runs
are queued so sweeps cannot replace a waiting deployment or cleanup. Database
tokens do not expire while the PR is open; deleting the database ends access.
Old Vercel deployments remain listed, but their database stops working after
cleanup. UploadThing uses the existing app: upload middleware assigns each preview
file a server-generated `whisp-pr-<number>:<uuid>` custom ID before uploading.
Cleanup lists files directly from UploadThing, so a failed database callback does
not orphan the upload. It never deletes untagged files or another PR's files.
Normal message cleanup checks a preview-only ownership registry before deleting
files, protecting production references inherited from the database branch.

[An hourly sweep](../.github/workflows/preview-upload-sweep.yml) catches uploads that
were still in progress when the PR closed. It also discovers remaining
`whisp-pr-<number>` Turso databases, so failed database deletions are retried even
when no uploads remain. It checks the current GitHub PR state
under the same concurrency lock as deployment, skips open/reopened PRs, and retries
cleanup for closed PRs. GitHub can delay scheduled runs; file removal is eventual.
Other services still use the Vercel Preview environment configuration.

#### Testing the apps against a preview

There are no mobile preview builds. The native apps have no separate preview
variant, and store or TestFlight builds need signing credentials that PR
workflows do not hold. To try a PR on a phone, point a Debug build at its
preview URL (from the workflow summary):

- iOS: `WHISP_API_BASE_URL = https:/$()/<preview host>` and
  `WHISP_ALLOW_CLEARTEXT_HTTP = NO` in the gitignored
  `apps/ios/Config/Local.xcconfig`.
- Android: `./gradlew :app:installDebug -Pwhisp.debug.apiBaseUrl=https://<preview host>`.

Debug builds install as `whisp.chat.dev`, next to the store app.

Preview login uses Better Auth's OAuth proxy. Discord keeps its registered
callback at `https://whisp.chat/api/auth/callback/discord`. Production relays
the encrypted identity back to the preview, where the user and session are
stored. This requires Better Auth 1.6 on both servers. The server's Expo
authorization adapter (still used by the native apps' sign-in) enables proxying
and returns the preview cookie to the app's scheme.

#### One-time configuration

1. Identify whisp's main Turso **libSQL** database and its organization.
   Its name must not use the reserved `whisp-pr-` prefix.
2. Add these **repository-level GitHub Actions secrets**:

   | Secret              | Purpose                                                                            |
   | ------------------- | ---------------------------------------------------------------------------------- |
   | `TURSO_API_TOKEN`   | Turso Platform API access to provision/delete databases and create database tokens |
   | `VERCEL_TOKEN`      | Deploy to the whisp Vercel project                                                 |
   | `UPLOADTHING_TOKEN` | Existing UploadThing app's V7 token, used by previews and file cleanup             |

3. Add these **repository-level GitHub Actions variables**:

   | Variable                | Value                                   |
   | ----------------------- | --------------------------------------- |
   | `TURSO_ORGANIZATION`    | Turso organization slug                 |
   | `TURSO_SOURCE_DATABASE` | Main Turso database name to branch from |
   | `VERCEL_ORG_ID`         | Vercel team/account ID                  |
   | `VERCEL_PROJECT_ID`     | whisp's Vercel project ID               |

   Keep Turso credentials at repository scope so cleanup can access them without
   an environment approval. Mint a token scoped to the source database's group with
   `read`, `db:create`, `db:delete`, and `db:mint-token` scopes. The platform token
   is never passed to the deployed app.

4. Configure the Vercel project's Root Directory as `apps/nextjs`, with access to
   files outside that directory enabled for the workspace packages. Keep its
   existing build settings and configure the application's other Preview secrets
   (auth, etc.). The workflow explicitly passes `UPLOADTHING_TOKEN` and
   `PREVIEW_PR_NUMBER` to preview builds and runtime. No separate UploadThing app
   or Turso Marketplace integration is needed.
   Set the same randomly generated `OAUTH_PROXY_SECRET` (at least 32 characters)
   in Vercel Production and Preview. This is a dedicated proxy encryption key;
   keep it separate from `AUTH_SECRET`. Deploy the updated production proxy before
   testing preview login. No account-schema migration or Discord callback change
   is required.
5. Merge the workflows and helpers into `main` before relying on cleanup.
   Cleanup checks out the current base branch, including for unmerged PRs.
   Scheduled sweeps only run after their workflow reaches the default branch.

[`apps/nextjs/vercel.json`](../apps/nextjs/vercel.json) allows automatic Git
deployments only for `main`. GitHub Actions owns preview deployments, preventing
an automatic build from racing ahead of database provisioning. Configure the
secrets and variables before enabling this change. Missing configuration fails
the workflow with an actionable error.

The preview URL appears in the GitHub `preview` environment and workflow summary.
If provisioning or deployment fails, rerun the workflow; an existing database is
reused. If cleanup fails, rerun the closed-PR workflow. Only HTTP 404 (already
absent) is treated as successful cleanup in addition to successful deletions;
authentication, rate-limit, and service errors fail the job. A cleanup rerun after
the PR has reopened skips deletion.

File API failures stop cleanup before database deletion, leaving uploads disabled
until cleanup is rerun or the PR reopens. Deletion collects all pages before
mutating files and verifies completed files are gone or pending deletion.
Files uploaded before this tracking was installed have no PR tag and are left
untouched. Old deployments also need replacing before they can tag new uploads;
there is no safe automatic way to attribute earlier untagged uploads to a PR.

To verify the lifecycle after setup, open a same-repository PR, check
`/api/health/db` on its preview, push another commit, and close the PR. Confirm the
same database is reused on the push and absent after closure. Upload a preview
file and confirm only that PR's tagged files are removed; production and other
open previews' files must remain. The sweep can also be run manually from Actions.

This follows the lifecycle demonstrated by
[visa-calculator's preview workflow](https://github.com/mankatcheung/visa-calculator/blob/d48b78c21225a4ae44285357d2a1d90527124cfd/.github/workflows/preview.yml),
using the [Turso Platform API](https://docs.turso.tech/api-reference/introduction)
for [native database branching](https://docs.turso.tech/features/branching) and
to distinguish a missing database from a failed cleanup request.

### Mobile releases

Native changes merged to `main` automatically release the affected apps to
current testers after the post-merge checks and Vercel deployment pass.
Changes to shared Rust code release both apps. The workflow builds each app
once, stores the signed artifacts and uploads them to the existing listings.

- iOS goes to TestFlight and the Public Beta group for external review.
- Android goes to Google Play open testing.

Each new Release run automatically increments the visible patch version, even
for a single-platform hotfix. Retrying a job keeps the original version.
For manual recovery and store verification, see
[the release workflow](native/release.md#the-release-workflow).

The build number is `BUILD_NUMBER_OFFSET` plus the run number, for both stores,
and each build job first checks it is above every number the store already has
(including the Expo app's EAS builds). There is no JavaScript update channel
any more: every change ships as a store build.

Android uploads use the `whisp-play-publisher@whispchat-fcm` service account,
whose JSON key is the `PLAY_SERVICE_ACCOUNT_JSON` secret of the GitHub `release`
environment. In Play Console it can release whisp to testing tracks only;
grant **Release to production** before the app ships on the production track.
The other release secrets (App Store Connect API key, iOS distribution
certificate and profile, Android upload key, `google-services.json`, Sentry and
PostHog keys) live in the same environment; see
[the secrets list](native/release.md#environment-and-secrets).

If a build succeeds but its upload fails, do not start a new release run. A new
run builds new binaries under a new build number. After fixing the upload
problem, open the original run and re-run only its failed upload job, which
uploads the artifact that run already built. A re-run that finds an earlier
attempt already got the build into the store logs that and uploads nothing.
Re-running a build job of a run that already stored its artifact fails on
purpose.

### Discord profile storage

Discord cosmetics are stored in nullable columns on `user`: `discordBannerUrl`,
`discordAccentColor`, `discordAvatarDecorationUrl`, `discordGuildTag`,
`discordGuildBadgeUrl`, `discordNameplateUrl`, `discordPublicFlags`, and
`discordProfileSyncedAt`, plus an internal `discordProfileRevision` used to reject
outdated refresh writes. Colors and public badge flags are integers; the sync
time is a timestamp. Badge labels and display colors are derived when reading.
`auth.discordProfile` reads only the database. When an opened profile has never synced, or its saved sync or
details check (`discordDetailsCheckedAt`) is missing or at least 24 hours old, the app calls the existing `auth.refreshAvatar` mutation
in `if-stale` mode. The server checks the saved timestamp before contacting
Discord, so all devices share the same freshness check. Syncing and retries run
in the background, without profile sync controls or error messages. Saved
profile details remain visible when syncing fails. Avatar image recovery uses
a forced refresh.

Discord sign-in and refresh share the same validated profile mapping. Sign-in
persists server-managed fields through database hooks; clients cannot edit them.
For preview sign-in, the OAuth proxy forwards only standard identity fields, so
the preview fetches the full Discord profile with the verified OAuth token before
creating the session. If this extra fetch fails or returns invalid data, sign-in
continues with saved cosmetics and the sync timestamp unchanged. Unsynced or stale
profiles retry through the existing automatic sync when opened. This writes only
to the preview database. Refresh saves the avatar URL, Discord username, and
cosmetics in one database update.
A revision check prevents a delayed refresh from overwriting a profile saved
by another refresh or sign-in. Failed Discord requests preserve the saved data;
automatic refresh can retry when the profile is revisited. Existing users need
no bulk backfill: their next successful sign-in or refresh populates the columns.

Avatars, banners, decorations, and nameplates animate only while the profile is
visible and the app is active. System reduced-motion changes take effect live.
Nameplates load Discord's transparent APNG directly, using
`img.png?passthrough=true` beside the stored `static.png` asset. The static image
stays visible during loading or animation failures and is used when motion is
disabled. No conversion endpoint, native server binary, or schema change is needed.

The bot API only exposes public badge flags. When `DISCORD_USER_TOKEN` is set,
`auth.refreshAvatar` also reads the full badge list, connected accounts, pronouns and profile colors
from Discord's user API (`packages/api/src/services/discord-user-api.ts`). They
are stored in
`discordBadges`, `discordConnectedAccounts`, `discordPronouns`, `discordThemePrimaryColor` and
`discordThemeAccentColor`, and returned as `profileBadges`, `connectedAccounts`, `pronouns` and
`themeColors`. `badges` keeps the public labels that released apps draw.

- The token belongs to a whisp-owned Discord user account and gives full access
  to it. Set it as a sensitive variable for Production only in Vercel. Never use
  a personal account: Discord prohibits automated user accounts and may close it.
- Discord only returns profiles of people who share a server with that account,
  are friends with it, or have sent it a friend request. Everyone else shows
  their public badges, and details saved earlier are cleared.
- Each profile is checked at most once a day, or every ten minutes when a refresh
  is forced. All servers share a limit of 20 requests a minute. A profile skipped
  or failed for any other reason keeps its saved details until its next check.
- Discord's 429 pauses all requests for as long as it asks. A 401 or 403 about the
  account itself pauses them for a day or until the token is replaced. Failures are
  reported as `discord.details` with their status.
- To turn it off, remove the variable and redeploy. Saved details are cleared at
  each profile's next check.

Discord only includes the connected accounts a person shows on their profile.
Profile effects are not read.

The generated forward migration is
`packages/db/drizzle/0001_discord_cosmetics.sql`. Merge the deployment automation
in PR #21 before this change so production applies it automatically before the
new app builds. It preserves existing users and avatar URLs.

For phone testing, use the PR preview workflow described above. It provisions
the isolated database branch and applies these columns through Drizzle. Point a
Debug build at that deployment (see "Testing the apps against a preview"). Recreate
older disposable preview branches when switching them from schema push to
migrations, since their existing cosmetic columns have no migration receipt.

### Scheduled message cleanup

The app includes an automated cleanup system that runs daily via Vercel Cron to prevent the database from growing indefinitely:

- **Soft-deleted messages** (30+ days old) are permanently purged
- **Old unread messages** (90+ days old) are automatically removed

## 🏥 Backend Monitoring

The app includes health check endpoints for uptime monitoring:

- **`/api/health`** - API server uptime check
- **`/api/health/db`** - Database connectivity check
