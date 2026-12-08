# whisp content contract

Source: two static audits of `apps/ios` and `apps/android`, with the user's decisions on the open questions written in (section 16). Each row says what BOTH apps show. "Exception" lists allowed platform differences. Anything not listed as an exception must match.

Legend: **M** missing feature, **D** content drift, **P** platform convention (kept), **F** fixture.

## 0. Global rules

| Rule | Contract | Exception |
|---|---|---|
| Brand | Lowercase `whisp` / `whisps` everywhere, including sentence start | None. Android must fix `Whisps ...` strings (encryption_warning, encryption_downgraded_body, profile_sign_out_body, group_no_unread_body_named, migration_older_whisps_body, error_finishing_update, onboarding) |
| Casing | Copy below is written in sentence case | iOS title-cases buttons and list rows (HIG); Android keeps sentence case (Material) |
| Device noun | "phone" sentence family, e.g. "Unlock your phone to use whisp's encryption keys." | iOS says "iPhone", Android "phone". On iPad and tablets both say "device". Migration notice always says "device" |
| Relative time | Compact: "Just now", "2m ago", "3h ago" | None (one formatter on both) |
| Send status grammar | "Sending…", "Waiting to retry…", "Failed to send" | None |
| Failure copy | One shared FailureCopy set (titles + bodies) | Alert vs inline card vs snackbar may differ |
| Error panes | Title "Couldn't load X" + cause + "Try again" | None |
| Loading | Skeletons, never a lone spinner (design.md 3.8) | None |
| Empty states | Never a dead end: title + body + one action where one exists | None |
| Feedback | Every success gets visible text (toast or snackbar), haptics optional | Toast (iOS) vs snackbar (Android) |

## 1. Sign in and launch

| Item | Contract (both) | Exception |
|---|---|---|
| Tagline | "Photos and videos for your friends. Seen once, then gone." (two lines) | None |
| Encryption promise | "End-to-end encrypted" | Capsule vs text styling |
| In progress | Button shows progress, a11y "Signing in" | **P** Android only: "Finish signing in with your browser" + Cancel (Custom Tabs leave the app). iOS has no equivalent because ASWebAuthenticationSession stays in the app |
| Failure | Inline card, title "Couldn't sign in" + cause + "Try again" | None (iOS moves off `.problemAlert`) |
| Appearance | | **P** iOS always dark, Android follows system |
| Startup failure | Card "whisp couldn't start" + cause, actions "Sign out" + "Try again" (none when locked) | None |
| Locked device | "Unlock your phone to use whisp's encryption keys." | Device noun |

## 2. Onboarding

Order: Camera, Microphone, Notifications, Terms. Only missing permissions are shown.

| Item | Contract (both) | Exception |
|---|---|---|
| Step titles | "Snap for your friends" / "Add your voice" / "Know when they send" (iOS bodies, incl. "notifications never show the photo") | None |
| Allow buttons | "Allow camera" / "Allow microphone" / "Turn on notifications"; "One moment…" while requesting | Casing |
| Step indicator | Counts only missing steps: "Step N of M", hidden when M = 1 | Visual (discs vs wavy progress) |
| Notifications step | Shown when the OS can still ask | **P** Android only on 13+ |
| Terms body | "...agree to whisp's terms. Be kind: every whisp is seen once, by real friends." + Terms / Privacy links | None |
| Terms buttons | "Agree and continue" / "Not now" | Casing |
| Terms check failure | "Couldn't check your account. ... You can accept later from Profile." + "Try again" + "Not now" | None |

## 3. App shell

| Item | Contract (both) | Exception |
|---|---|---|
| Tabs | Friends, Camera, Profile | **P** iOS 26 adds a Search tab; Android searches in Friends |
| Profile tab icon | Account avatar, ringed when selected | None |
| Outbox in flight | Faces + "Sending to maya and 2 others" / "Paused · Tap to retry" / "Sent" | **P** iOS tab bar accessory; Android system notification "Sending encrypted whisps". "Tap to retry" must retry, not open Sending |

## 4. Friends

Section order (both): refresh problem, New rail, Needs attention, requests row, migration notices, Groups, Friends, footer.

| Item | Contract (both) | Exception |
|---|---|---|
| Header | Large title + subtitle "N new whisps" counting every unopened direct and group whisp (fixture: "5 new whisps"); the same count as the Friends tab badge | iOS via `.navigationSubtitle` |
| Rows | Unread (newest first), sending/paused/failed (by name), then latest exchange, then name | None |
| Refresh problem | Card: title + message + "Try again" | None |
| Full-load failure | "Couldn't load your friends" + cause + "Try again" | None |
| New rail | Includes strangers ("Someone" fallback); first names under the faces (groups by name) | None. Strangers never appear as Friends rows |
| Needs attention | One card per paused/failed send: "To X", FailureCopy, one action: "Retry" (paused), "Dismiss" (failed), "Got it" (needs update). A paused send has no Dismiss: whisp-core only clears finished or failed sends. Avatar state: paused ring + pause badge (Retry), red ring + "!" (Dismiss), needs update: no ring, dimmed, download badge (Got it). Buttons are spoken with the recipient ("Retry sending to Omar Haddad") | None |
| Friend row status | Grammar in section 0; compact time | None |
| Streak | Flame + day count everywhere (rows, Recent, pickers), spoken "N day streak". At risk adds an hourglass in the accent ink, never error red: running out is not an error | Flame drawing (variable symbol vs Sunny) |
| Group row subtitle | Glyph + "Sent · 6h ago" / "Received · 15m ago"; "N members" if no activity | None |
| Row swipe | Leading full swipe "Send whisp" on friend AND group rows | None |
| Friend actions (menu) | View whisps, Send whisp, Profile, Open in Discord, Retry sending (if paused), Remove friend, Report, Block. Report not red | Context menu with preview (iOS) vs bottom sheet (Android) |
| Group actions | "Open group", "Group settings", "Send whisp", "Leave group" | Casing |
| Remove friend confirm | "You'll stop seeing each other's whisps and your streak ends. You can add them again later." | None |
| Leave group confirm | "You'll stop getting this group's whisps. If you're the last member, the group is deleted. Someone in the group can add you back." (verified against whisp-core groups.rs) | None |
| Add menu | "Add friends" (subtitle "N friend requests" or "Find someone by their username"), "New group" ("Send whisps to a few friends at once"); the request count badge on the menu button is the accent, never red | Casing |
| Search | Prompt "Search friends and groups"; while searching hide rail, attention, requests, footer | **P** container stays platform-specific (decided): iOS Search tab, Android field in Friends; no-results view per platform |
| Footer | Shown when friends < 8: "whisp is better with friends." | None |
| Wide detail, nothing chosen | "N new whisps" / "From <names>. Each can be viewed once." + faces + "View whisps" + "Open camera"; or "All caught up" + "Open camera" | None |

## 5. Friend profile

| Item | Contract (both) | Exception |
|---|---|---|
| Content | Discord hero (banner, badges), name, streak, status line, "Open N whisps" / "Send whisp", "Open in Discord", Encryption section, Remove / Report / Block | Sheet (iOS) vs sheet or route (Android) |
| Entry | Friend menu "Profile", group member strip face | None |

## 6. Sending (outbox)

| Item | Contract (both) | Exception |
|---|---|---|
| Profile row | "Sending" row under hero when outbox non-empty: spinner + "2 sending, 1 paused" / "All sent", in secondary text under the title (never red) | None |
| Sending screen | Rows "Photo to <names>" / "Video to <names>", status + glyph (on the first line), relative time; the full status always shows, never truncated; "Retry" (paused), "Dismiss" (sent/failed) | Swipe + context menu (iOS, its status ends "Swipe to retry.") vs visible actions (Android) |
| Empty | "Nothing sending" / "whisps you send show up here until they're delivered." | None |
| Paused copy | "This whisp is paused until you retry it." | None |
| Needs update | "X needs to update whisp before they can get encrypted whisps." (iOS fixes its internal mismatch) | None |
| Partial delivery | "Delivered. X needs to update whisp." | Toast vs snackbar |

## 7. Add friends

| Item | Contract (both) | Exception |
|---|---|---|
| Container | | **P** sheet + close (iOS) vs pushed screen + back (Android) |
| Idle layout | Requests, then intro and invite/share | None |
| Searching | Results only (requests hidden) | None |
| Field | "@" prefix + "username"; hint "Their @username, the same as on Discord." | None |
| Intro | "Type someone's @username to send a request..." | None |
| No results | "No one is @x" / "...Display names don't work here, only the @username." | None |
| Loading | "Searching for @x" | None |
| Result: already friend | "Send whisp" (dismisses and composes) | None |
| Request row | Name + "Wants to be friends"; labeled "Accept" and "Decline" | Button order per platform |
| Success | "Friend request sent to X" / "You and X are now friends" | Toast vs snackbar |
| Pull to refresh | Reloads requests | None |
| Report / block entry | | **P** context menu + swipe (iOS) vs overflow menu (Android) |

## 8. Report and block

| Item | Contract (both) | Exception |
|---|---|---|
| Block confirm | iOS consequences ("...won't see each other's whisps in shared groups. This also removes your friendship. Unblocking later won't restore it.") + "You can unblock them from Profile." | None |
| Report prompt | "What's going on? Pick the closest reason." | Submit in toolbar vs button |
| Report privacy line | "Only the whisp team sees reports. Photos and videos aren't attached or saved." (verified: `packages/api` stores reporter, reported account, reason and details; no media; the Discord alert carries only the reason and report ID; nothing notifies the reported account) | None |
| Report success | "Thanks for letting us know" + "Done" | Screen vs snackbar allowed |
| Daily limit (429) | "You've sent the maximum number of reports for today. Try again tomorrow." (server limit: 10 reports per 24 hours) | None |

## 9. Camera and capture review

| Item | Contract (both) | Exception |
|---|---|---|
| Permission denied | Shared body copy; "Open settings" when OS won't ask | **P** Android may re-request in app ("Allow camera") |
| Unavailable | "No camera available" | None |
| Failed to start | "The camera couldn't start. Close other camera apps and try again." + "Try again" | None |
| Zoom | 0.5 (when ultra wide exists), 1, 2 | **P** iOS shows on pinch, Android always |
| Drag up to zoom while recording | Supported | None |
| Hold to record | | **P** iOS 200 ms, Android system long-press |
| Target chip | Faces + "To maya" + clear | None |
| Flash button | Hidden when lens has no flash and no screen flash | None |
| Review, unaddressed | "Send to" | Android collapses to icon after 2 s |
| Review, addressed | Clearable chip + "Send to maya" + "Choose" (opens sheet preselected) | None |
| Save | Label and notice per platform noun; failure "This couldn't be saved to your photos. It's still here to send." | **P** iOS "Save to Photos" / "Saved to Photos"; Android "Save to your photos" / "Saved to your photos" |

## 10. Send sheet

| Item | Contract (both) | Exception |
|---|---|---|
| Friend order | Latest exchange first, needs-update last, then name | None |
| Recent row, selection chips | First names | None |
| Send control | Empty "Choose who gets this whisp"; "Send to riley", "Send to riley and 2 others", "Send to climbing crew" | Shape (circle vs full-width CTA) |
| Needs update | "X needs to update whisp before they can get encrypted whisps. Ask them to update, then try again." | **P** popover vs dialog |
| Suspended | "Sharing is suspended" / "...Contact whisp support to appeal." + "Learn more" | Prompt sheet vs in-sheet card |
| Unverified | "Couldn't verify your account" / "Sign in again before sending. Nothing was sent." + "Sign in again" | None |
| Terms gate | "...agree to the Terms of Service and Privacy Policy." / "Agree and send" / "Not now" | Casing |
| Send failure | Shared FailureCopy | **P** alert vs inline text |

## 11. Viewer

| Item | Contract (both) | Exception |
|---|---|---|
| Footer hint | "Viewing once · tap for next" / "Viewing once · tap to close" | None |
| Reply | Hidden when sender can't receive from you | None |
| Failed | "Couldn't open this whisp" / "Close it and try again. It stays unread." + "Try again" when retryable, then Next/Close + Reply. Offline keeps the title with the cause "Can't reach whisp. Check your connection and try again." | None |
| Already opened | "Already opened" / "You already saw this whisp. Each whisp can be viewed once." | None |
| Photo decode failure | "Couldn't show this whisp" / "The photo couldn't be read. It stays unread so you can try again." | None |
| Wide / landscape | Fit over blurred fill | None |
| Screenshot protection | | **P** Android FLAG_SECURE; iOS optional hide on capture |

## 12. Groups

| Screen / item | Contract (both) | Exception |
|---|---|---|
| Group hero | Faces, name, "N members", member strip (first names; "you" first, then by name), face opens friend profile | None |
| Unread header | "New whisps"; one row per sender, the sender with the newest whisp first; each sender's whisps open oldest first | None |
| Send button | "Send to <group name>" | None |
| Nothing new | "No new whisps" / "whisps from <name> land here. Each one can be viewed once." | None |
| Loading | Skeleton | None |
| Settings title | Group name | None |
| Rename | "Group name" field + "Save", counter near 64; feedback "Group renamed" | Toast vs snackbar |
| Members | Header shows count once; order you, creator, name; "(you)" / "Created the group"; "Add members" row first | None |
| Add members | Live face preview "Choose friends to add" / "Adding N friends"; button "Add N friends"; empty "Everyone's already here" / "All your friends are in <group>. Add more friends to invite them."; no-match state; rows show the streak (decided) | None |
| Create group | Two steps on both (decided): pick ("Step 1 of 2", "N selected", Next) then name ("Step 2 of 2", live faces, "maya, theo and you", Create); picker rows show the streak (decided) | **P** modal sheet (iOS) vs pushed screen (Android) |
| Create, no friends | "Groups need friends" / "Add a few friends first, then start a group to send whisps to all of them at once." + "Add friends" | None |

## 13. Profile and settings

| Screen / item | Contract (both) | Exception |
|---|---|---|
| Section headers | "Account", "App", "Support", "About" | None |
| Stat tiles | "Friends", "Groups", "Top streak"; streak tile hidden at 0; Friends/Groups open Friends | None |
| Refresh from Discord | Forces refresh, error message on failure | **P** trigger: pull (iOS) vs bar action (Android) |
| Sending row | See section 6 | None |
| Suspended notice | "Sharing is suspended for this account. You can still receive whisps." | None |
| Terms callout | "Accept the Terms of Service to share on whisp." + ToS / Privacy links + "Accept terms" / "Saving…" | Casing |
| About | Detail: app version, core, bundle, API server, transport, push env, push project, content policy version, configuration; footer "Photos and videos are end-to-end encrypted with MLS. Only your friends' devices can open them." | None |
| Sign out confirm | "Sign out of whisp?" / "whisps still sending stay on this phone and finish when you sign back in."; progress while signing out | Device noun |
| Wide layout | | **P** Android list-detail with "Pick a setting"; iOS single column |
| Account | Header (avatar, name, @handle); "Account information": Display name, "Discord username" (row hidden if none), "Signed in with" Discord; "Delete account" + footer "This only deletes your whisp account. Your Discord account stays active." | None |
| Delete confirm | "Delete your whisp account?" + retention text; type DELETE to enable | Alert with field vs dialog |
| Delete failure | "Account not deleted" / "Deletion couldn't be confirmed, so nothing was removed. <reason>" | Alert vs inline |
| Blocked: empty | "No blocked accounts" / "Block someone from their profile, a whisp, or a friend request. They won't be able to reach you." | None |
| Blocked: footer | "Unblocking lets them send you friend requests again. It won't restore your friendship or old whisps." | None |
| Blocked: unblock | Unblock right away, then "Unblocked <name>" with "Undo" (decided: no confirm dialog). Undo blocks again | Toast with Undo (iOS) vs snackbar with Undo (Android) |
| Blocked: refresh | Pull to refresh | None |
| Devices: explainer | "These devices can receive your encrypted whisps. Remove a device you no longer use or have lost. Older installations show their model name after they open the updated app." | Footer vs intro |
| Devices: row | Name, "This device" tag, "Added Dec 1, 2026" (absolute), model glyph | **P** swipe + menu (iOS) vs visible "Remove device" (Android) |
| Devices: remove confirm | "Remove <name>?" / "It stops receiving new whisps right away. whisps it already downloaded can't be recalled. Signing in on it again sets it up as a new device." | Android snackbar "Removed <name>" |
| Devices: failure | "Couldn't load your devices" + "Try again" | None |
| Encryption: body | "If whisps on this phone keep failing to open or send, resetting creates new encryption keys for this device." + warning "whisps you received before the reset won't open on this phone." + "Your other devices, friends and groups aren't affected." | Device noun |
| Encryption: confirm | One title "Reset encryption keys?"; "N unsent whisps will be deleted." or "No unsent whisps will be lost."; "This can't be undone." | None |
| Encryption: done / failure | "New keys are ready" / "This phone has new keys and can send and receive whisps again." (warnings and button hidden); "Nothing was reset"; "Couldn't reset your keys ... Your current keys were kept." | Device noun |
| Notifications: rows | Section "Notify me about": "New whisps" ("When a friend or group sends you a whisp"), "Friend activity" ("Friend requests and accepted requests"); footer "Notifications never include your photos or videos." | None |
| Notifications: off hero | "Notifications are off" / "Turn them on to know when friends send you whisps or accept your requests." + "Turn on notifications" or "Open settings" | **P** permission mechanics |
| Notifications: on | Just the toggles, no confirmation card or hero (decided, both) | None |
| Notifications: load | Skeleton; "Couldn't load notification settings" + "Try again"; inline write error | Android debug-only "Push isn't set up" note |
| Migration notice | "whisps sent to you before the update can't be opened on this device. New whisps work as usual." | None |

## 14. Fixtures (both snapshot suites)

| Item | Contract |
|---|---|
| Account | "Alex Rivera" / @alexr (replace Android's real first name in goldens) |
| Roster | One shared list (ids, full names, streaks, states), ideally one JSON feeding FakeCore and PreviewData |
| Groups | "Climbing crew", 5 members, created by you; "Family", 3 members, sent by you; plus a Downgraded encryption case |
| Clock | Fixed instant 2026-12-05T12:00Z on both |
| Friends main | Same data, same tab-shell framing; one active send, one paused, one needs-update |
| Status coverage | All 11 row grammar states (Android list) on both, incl. retrying and idle |
| Requests / search | Shared requests; render idle and a results state incl. none, pending and friend results |
| Camera | Shared viewfinder art, captions (`camera.captions`), reply target (`camera.replyTarget`), notice text; Android uses real string resources |
| Viewer | Same sender, queue position, failure kind (offline); add Android wide cases, iOS burn frames |
| Profile | Same two states, both with the account's `cosmetics` and stats (11 friends, 2 groups, top streak 27): terms required; allowed + Sending |
| Settings | Same normal + one edge state per screen; notification toggles from `notificationPrefs`; iOS notifications permission set explicitly |
| Groups pickers | "empty" means no friends on both; Android adds an add-members golden |
| Pipeline | iOS snapshots committed and verified like Roborazzi goldens |

## 15. Prioritized fix list

### P1 Missing features

| # | Platform | Fix |
|---|---|---|
| 1 | Android | Profile > Sending row + Sending screen (list, Retry/Dismiss, empty state) |
| 2 | iOS | Needs attention cards on Friends; make accessory "Tap to retry" retry |
| 3 | Android | Friend profile (Discord hero, status line, actions) |
| 4 | Android | Profile suspended-sharing notice ("Check Profile for details" currently leads nowhere) |
| 5 | iOS | "Sign in again" action on unverified send refusal |
| 6 | Both | Addressed review: clearable chip + Choose on both |
| 7 | Android | Friends refresh problem "Try again" + title |
| 8 | Android | Startup failure "Sign out" |
| 9 | Android | Add friends: "Send whisp" on friend result; pull to refresh |
| 10 | Android | Create group no-friends state with "Add friends" |
| 11 | Android | Group hero member strip + member count, faces open profile |
| 12 | Android | Wide Friends detail pane with waiting-whisps summary |
| 13 | Android | Viewer fit-over-blur on wide and landscape |
| 14 | iOS | Viewer "Try again" for retryable failures |
| 15 | iOS | Notifications inline failure with retry |
| 16 | Android | Onboarding terms check "Try again" + "accept later from Profile" hint |
| 17 | Android | About this build detail + E2E footer |
| 18 | iOS | Add friends success text (request sent, now friends) |
| 19 | iOS | Ultra wide 0.5 zoom |
| 20 | Android | Drag up to zoom while recording; group row send swipe; Blocked pull to refresh |

### P2 Drift (highest visibility first)

| # | Fix |
|---|---|
| 1 | Friends section order + header subtitle on iOS |
| 2 | Row status and time copy ("Failed to send", "2m ago"), group row subtitle |
| 3 | Onboarding titles, bodies, allow labels, step count |
| 4 | Sign-in tagline, encryption line, inline failure card |
| 5 | Profile tab avatar on iOS; Profile headers, stat tiles, Discord refresh forcing |
| 6 | Send sheet order, first names, CTA copy; review "Send to" |
| 7 | Create group two steps on Android; Add members preview and copy |
| 8 | Add friends layout and @username copy; request row labels |
| 9 | Friend and group menus, remove / leave / block / unblock confirms |
| 10 | Report privacy line (verify server first) + 429 message |
| 11 | Viewer hint, reply rule, failure copy |
| 12 | Settings copy: Account, Delete (typed DELETE), Devices, Encryption, Notifications |
| 13 | Android brand casing sweep; remove unused strings (group_no_unread_body, etc.) |
| 14 | Camera chip faces, flash visibility, failure copy; FailureCopy unification |

### P3 Fixtures

| # | Fix |
|---|---|
| 1 | Commit and verify iOS snapshots |
| 2 | Shared fake account (Alex Rivera), roster, groups from one source |
| 3 | Fixed clock on iOS |
| 4 | Same framing and states for Friends main, statuses, Profile, Viewer, settings |
| 5 | Add missing goldens (Android add members, wide viewer; iOS burn frames, Downgraded) |

## 16. Decisions (were open questions)

- Report privacy: one line on both, "Only the whisp team sees reports. Photos and videos aren't attached or saved." It matches what `packages/api` does (`AbuseReports.submit` stores reporter, reported account, reason and details; `ReportAlerts` sends only the reason and report ID). Android's "Your report doesn't tell them who sent it" is not true of the server, which keeps the reporter.
- Unblock: unblock immediately and offer "Undo" right after (toast on iOS, snackbar on Android). No confirm dialog.
- Notifications when on: show just the toggles on both. No confirmation card.
- Streaks: shown in member pickers (Add members, Create group) on both.
- Search: stays platform-specific (iOS Search tab, Android field in Friends).
- Create group: two steps on both.
- design.md 5.7 viewer hint follows section 11.

## 17. Platform status

Each platform adds a short status note here as its fixes land.

### ios status

- Section 14 fixture lives in `docs/native/fixtures.json` (account, roster covering all 11 row states, groups, outbox with one sending, one paused and one needs-update send, clock 2026-12-05T12:00Z). iOS `PreviewData` mirrors it and `FixtureSpecTests` checks the match; Android can check its fixture against the same file.

### android status

- P1: Profile > Sending row and Sending screen (Retry, Dismiss, empty state); friend profile (Discord card, streak, status, Open N whisps or Send whisp, Open in Discord, encryption, Remove / Report / Block) from the friend menu and the group member strip; suspended-sharing notice; titled refresh card with Try again; startup Sign out; Add friends Send whisp and pull to refresh; Groups need friends with Add friends; group hero count and member strip; wide Friends detail pane; viewer fit over blur on wide and landscape; onboarding account-check Try again; About this build and the encryption footer; drag up to zoom while recording; group row send swipe; Blocked pull to refresh.
- P2: all rows of section 15 applied with the section 16 decisions (Undo after unblock, toggles only when notifications are on, streaks in pickers, two-step create group, the server-true report line and 429 copy). Android keeps sentence case and its marked platform exceptions.
- P3: screenshot data reads `docs/native/fixtures.json` (`testing/Fixture.kt`, checked by `FixtureTest`), with the fixed clock and real camera strings; Friends main renders in the tab shell. Renders: `/tmp/whisp-final/parity/android`.
- P1 iOS done: Needs attention cards (Retry, Dismiss, Got it) and a retrying "Tap to retry" accessory; Sign in again (and Learn more) on refused sends; addressed review with chip, "Send to maya" and Choose; viewer Try again; notifications inline failure with Try again; Add friends success notices; 0.5x ultra wide stop.
- P2 iOS done for every row that applies to iOS. Deviations: a paused send's card offers Retry only, because whisp-core's `dismiss_send` ignores active jobs; Reply is hidden for non-friends (group whisps reply to the group).
- P3 iOS: snapshots render on the fixture with the clock fixed and compare against 1x references in `apps/ios/WhispTests/__Snapshots__/{iPhone,iPad}` (1 px shift, 0.5% of pixels; the playing video allows 20%). Re-record with `TEST_RUNNER_WHISP_RECORD_SNAPSHOTS=1 xcodebuild test ...`.
- Parity pass (iOS): offline viewer failure uses the section 11 title and cause; Sending rows show the full status; the + menu's request badge wears the accent; Needs attention cards use per-state rings and recipient-named spoken labels, drawn as separate cards; friend rows break sending/paused/failed ties by name; the Profile Sending summary is neutral, under the title; onboarding heroes and floor are neutral (no accent). Sign-in references hide the debug-only Developer Sign-In. New references: sign-in-failure, startup-failure, onboarding-terms-check-failed, friends-refresh-problem, friends-add-menu, add-friends-searching, create-group-name, group-loading, group-add-members-everyone, profile-suspended, send-sheet-suspended, outbox-empty, encryption-confirm, encryption-done, devices-failure. iOS has no send-sheet "sent" state: a send closes the sheet and the camera shows the notice (`camera-send-notice`).
- Parity pass (Android): paused Needs attention cards offer Retry alone (Dismiss was a no-op on a paused job); the at-risk streak is neutral with an accent hourglass; New rail labels and send sheet chips use first names; send sheet and picker rows show flame + number; viewer says "Next"; group senders are newest first and the member strip is you, then by name; Sending rows keep the glyph on the first line and never truncate; the onboarding mark has no accent halo and its glyph stays legible mid-warmth; the personal color survives the core's Unknown session at launch. Screenshot data now also reads `cosmetics`, `camera` and `notificationPrefs` from `fixtures.json` (values as in iOS PreviewData; iOS does not read these blocks yet). New goldens: profile_sending, onboarding_microphone, friends_few, friends_nothing_unread, friend_profile_downgraded, camera_reply_target, caption_editor, viewer_finishing_update, viewer_not_available; viewer and group settings renders include the safety menus. Viewfinder art still differs (Android gradient, iOS sunset).
