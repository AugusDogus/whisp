# whisp native design spec

Status: the design source of truth for `apps/ios` (SwiftUI, iOS 26, Liquid Glass) and `apps/android` (Compose, Material 3 Expressive 1.5.0, Navigation 3 1.2.2). It covers the key flows to build now and lists the rest for a follow-up rollout. It needs no new core data: everything maps onto `Friend`, `FriendActivity`, `GroupSummary`, `GroupMemberAvatar`, `InboxItem`, `InboxCounts`, `OutboxItem`, `FriendRequest`, `Device` and `GroupDetails` as they exist today.

Copy rule: the brand is lowercase **whisp** everywhere, including at the start of a sentence. No em dashes in any copy. Existing strings stay unless this spec changes them.

---

## 0. Decision

### 0.1 Scorecard (1 to 5)

| Criterion                                                           | Center Stage | Afterglow | Ember Loop |
| ------------------------------------------------------------------- | ------------ | --------- | ---------- |
| Distinctiveness (reads as whisp)                                    | 4            | **5**     | 4          |
| Platform idiom (native iOS 26 and M3 Expressive, not a shared look) | **5**        | 3         | 3          |
| Craft and motion                                                    | **5**        | **5**     | 4          |
| Speed of the core loop                                              | 3            | 3         | **5**      |
| Accessibility                                                       | **5**        | **5**     | 4          |
| Feasibility in a few hours per platform                             | 4            | 3         | 2          |
| **Total**                                                           | **26**       | 24        | 22         |

Why:

- **Center Stage** is the most idiomatic. It uses each platform's newest design language for what that language is good at: Liquid Glass morphs, zoom transitions, symbol effects and `tabViewBottomAccessory` on iOS; shape morphs, `NavigationSuiteScaffold`, wavy progress, floating toolbars and predictive back on Android. Its risks are listed and come with fallbacks. Its weakness is that the loop is no faster than today, and the brand grammar is a set of moments rather than a system.
- **Afterglow** has the strongest brand system: one grammar (ember means unseen and waiting, ash means seen and gone) applied to every glyph, ring and badge. It also found a real defect: white text on `#F96A3E` is 2.93:1, and today that pairing appears on unread badges and on the "Send to" CTA. It loses on idiom (it turns off Android dynamic color and pushes one warm look onto both platforms) and on scope.
- **Ember Loop** has the best interaction thinking: the send button in the shutter's exact spot, a reply action inside the viewer, a ring that encodes the whole relationship, a "Recent" row in the send sheet, and no dead-end empty or failure states. Its structural bets (a face shelf above the shutter, a camera-rooted drawer replacing Android navigation, Profile leaving the iOS tab bar) carry the most risk: accidental sends, gesture conflicts, CameraX cost and nonstandard navigation.

### 0.2 Winner and grafts

**Center Stage wins.** Its platform-maximal structure is the base. Grafted in:

From **Afterglow**:

1. The **accent and ash palette** distinguishes unread rings and labels from seen ones. Receipt glyphs keep the same accent and change from solid to outlined when opened (section 3.1).
2. The **contrast discipline**: every token is computed against the surface it sits on (section 2), and no label ever sits on a fill it cannot read on.
3. The **hearth**: the Friends header lifts with the number of unread whisps, so the screen is calm when nothing waits and brighter when something does. It is light, not color.
4. The **fuse**: viewer progress segments carry a white spark at the burning edge.
5. **Burn on advance**: each photo burns away as you tap to the next one (overlapping the next one's decrypt, never delaying it), not only on the last one.
6. Unknown group members render a person glyph, never "?".
7. The **camera hearth pill**: up to 3 stacked unread sender avatars instead of a dot.

From **Ember Loop**:

1. **Keep Send within thumb reach.** Both platforms group editing and sending at the bottom of the capture review.
2. The **state ring table**: one ring vocabulary per avatar (unread, sending, paused, sent, failed, needs update), with a single corner-badge priority so dense rows stay readable.
3. The **Recent** row in the send sheet (streaks at risk first, then streaks, then recent activity).
4. **No dead ends**: the send sheet's empty state has an Add friends action, viewer failures offer an explicit way to continue or close, and a few-friends footer fills the empty half of Friends.
5. **Reply from the viewer**: a Reply button in the viewer footer that arms the sender (or group) and returns to the camera.
6. Fixed **brand tokens on Android** for surfaces and actions, with only the accent following the phone (section 2.2).

Rejected for now (with reasons):

- Ember Loop's **face shelf and arming on the camera**: two-tap sends to a mis-tapped face, glass budget over the viewfinder, and it duplicates Friends. Revisit as an experiment after the key flows ship.
- Ember Loop's **Android camera-rooted drawer**: replaces standard M3 navigation with a bespoke pattern, and keeping CameraX alive under a sheet costs battery. `NavigationSuiteScaffold` is the idiom.
- Moving iOS **Profile out of the tab bar**: Profile hosts the terms gate and the outbox; it stays a tab.
- Afterglow's **dynamic color off by default** on Android: dynamic color stays on, but only the accent follows it; surfaces and actions keep whisp's brand neutrals (section 2.2).
- **Send flight** (capture arcs into a tab or face): no stable anchor for an iOS tab bar item. Rollout, if at all.
- An **end card** after the last whisp ("Gone. Only you saw it."): it adds a tap to every view session. The burn plus Reply already make the end an event.

### 0.3 Palette (decided December 2026)

The ember palette above was replaced. The user's decisions, which this spec follows:

- **whisp is monochrome.** Brand neutrals with a faint cool violet tint (oklch hue 285.9, chroma about 0.005) for every surface; primary buttons are ink (near-black in light, near-white in dark). The user called it "clean af". No orange anywhere except the burn, which keeps real fire colors. No per-friend colors.
- **One accent** for "waiting for you" marks (unread rings, count badges, the New rail, the "New whisp" glyph and text, the aimed camera) and receipt icons in Friends and History. Videos use the same accent. The play glyph tells a video apart.
- **One source of truth per app** for the accent (`Accent.current` on iOS, `rememberSignalHue` on Android). **The accent is the signed-in user's own color**: their Discord accent color, else their own avatar's dominant color, else whisp violet; near-gray falls back to violet, and error-red hues move to the nearer edge. Android's Material You wallpaper accent stays in code behind a stored preference, not the default and with no UI. A tone mapper keeps the contrast floors (3:1 marks, AA text) in light and dark. Section 2 has the rule.
- **Less accent in dark.** Dark Android read as "too much purple": in dark, rings are thinner, halos faint and accent text only where it says something (status words, not times or header counts). Unread stays obvious through the ring, the turn and the count badge. iOS follows the same rule.
- **Sign in**: the mark, the wordmark and an ink (not Discord blurple) button, with no tagline, encryption claim or glow (section 5.2).
- **Viewer**: plain, with no sender color tint.
- **Android burn**: the rebuilt single-front shader, matching iOS.

---

## 1. Principles

1. **A whisp waits, then burns.** It carries the accent while it waits, it opens with a deliberate reveal, and it burns out once seen (ash). Friends and History keep the accent on the remaining outline (section 3.1).
2. **Each platform shows off its own language.** iOS is light and glass: rings that shimmer, symbols that animate, content that zooms out of the face that sent it. Android is shape and spring: cookies that turn, shapes that morph, a bloom out of a shape. The two apps share a grammar, not a look.
3. **The loop is short and thumb-sized.** Snap, send, open and reply each take one tap in the bottom third of the screen.
4. **Every state is designed.** Loading, empty, failed, paused, needs update, partial delivery, already opened: each has a hero, a sentence and at most one action. Nothing is a dead end.
5. **Motion explains, haptics confirm.** Every animation shows cause and effect (where something came from or went). Every haptic pairs with a visible change. Nothing animates on scroll and nothing buzzes on passive updates the user is not watching.
6. **Accessible by construction.** Color is never the only signal. All text meets 4.5:1. Reduce Motion, Dynamic Type through AX5 / font scale 2.0, VoiceOver and TalkBack are part of each screen's acceptance criteria, not an afterthought.
7. **View-once semantics never wait on design.** The viewer claims each prepared whisp online just before reveal. Animations never grant access. Acknowledgment follows the first frame and release deletes the plaintext.

---

## 2. Tokens

**Your color (both platforms).** whisp shows one accent, and it is the signed-in person's own. Surfaces and actions stay brand monochrome. The accent marks receipts in Friends and History and the "waiting for you" family (unread rings, halos and badges, the New rail, "New whisp" and "New video" ink, the unread glyph, the aimed camera's ring, the tab badge). Photos and videos share it. A play mark identifies sent and received videos when the phone knows their type. The app chooses the accent in this order.

1. the Discord accent (banner color, `DiscordCosmetics.accentColor`), if set;
2. otherwise the dominant color of your own avatar, picked as Material You picks a wallpaper seed (quantize the circle a face shows, then Material Color Utilities' `Score`; Android uses `com.materialkolor`, iOS a small port in `AvatarColor.swift` and `Hct.swift`), as Discord derives a default banner color;
3. otherwise whisp violet.

A source below OKLCH chroma 0.03 (near black, near white, a black and white photo) is violet. A gray accent is a choice, so it does not fall through to the avatar. A hue inside error red (OKLCH 12° to 47°; whisp's error and the system red sit near 28°) moves to the nearer edge, raspberry or orange, so "new" never reads as "failed". The violet design is then tone-mapped to that hue (`SignalHue` on both platforms): every stop turned in OKLCH at its own relative luminance, chroma kept as far as sRGB allows, so every floor holds (marks 3:1 on light and dark, white digits 4.5:1, inks 7:1, Increase Contrast inks deeper). Without a Discord banner or accent, your own profile's banner is your color.

`PersonalSignal` (both platforms) derives the color once per profile and caches it with the accent or avatar URL it came from, so a launch paints it before the session is restored. It derives again when either changes (sign-in, account updates, every Profile load or refresh) and clears on sign-out. It feeds the one accent source (`Accent.current` on iOS, `rememberSignalHue` on Android). Notifications keep violet. Android keeps the Material You accent in code as the stored preference "Match my wallpaper" (`SignalPreference.MatchWallpaper`); it is not the default and no screen offers it. Renders: Android goldens `personal_<user>_<screen>`, iOS references `personal-<user>-<screen>`, for a teal accent `#1ABC9C`, a parrot photo with no accent (orange), a black and white photo (violet) and a near-black accent `#202225` (violet).

### 2.1 Color, iOS (`DesignSystem/Theme.swift`)

Tokens are code: light, dark and Increase Contrast resolve through a `UIColor` provider. Contrast is against the stated background.

| Token                                  | Light                             | Dark                    | Use                                                                     | Contrast                                                  |
| -------------------------------------- | --------------------------------- | ----------------------- | ----------------------------------------------------------------------- | --------------------------------------------------------- |
| `signal` (`Accent.current.fill`)       | `#7E57E1` oklch(0.57 0.20 292)    | same                    | unread rings, glyph fills, count badge fills (white digits), tab badges | 4.84:1 on white, 3.51:1 on `#1C1C1E`; white digits 4.84:1 |
| `signalLight` (`Accent.current.sheen`) | `#6539C2`                         | `#AD9BF6`               | the ring gradient's sheen stop                                          | 3:1 or more on its surface                                |
| `signalInk` (`Accent.current.ink`)     | `#6539C2`                         | `#B9A9FE`               | "New whisp", "New video", the at-risk hourglass                         | 7.2:1 on white; 8.24:1 on `#1C1C1E`                       |
| `primary` / `onPrimary`                | `#212124` / white                 | `#E4E4E8` / `#111114`   | primary actions (ink), `AccentColor`, sending arcs, selected rings      | 16:1 light, 13.4:1 dark                                   |
| `mediaAction` / `onMediaAction`        | `#E4E4E8` / `#111114`             | same                    | the primary action over media (review, send sheet, viewer)              | 13.4:1                                                    |
| `graphite`                             | `#212124`                         | `#48484D`               | settings tiles and swipe fills with white glyphs                        | white 9.09:1 in dark                                      |
| `ash`                                  | `#66666C`                         | `#9E9EA5`               | seen status text, times                                                 | 5.70:1 on white; 6.39:1 on `#1C1C1E`                      |
| `Ink.deep` / `smoke` / `dusk`          | `#0B0B0D` / `#16161A` / `#1B1923` | same                    | camera, viewer, launch base; dark meshes                                |                                                           |
| `Ink.horizon`                          | `#30205B`                         | same                    | violet dusk low in the sign-in mesh, behind the button                  | decorative                                                |
| `Hearth.light` / `Hearth.dark`         | near-white neutral mesh           | near-black neutral mesh | Friends header lift (light, not color)                                  |                                                           |
| `Fire.ember` / `flare` / `char`        | `#F96A3E` / `#FFB38A` / `#2A0E04` | same                    | the burn only                                                           | decorative                                                |
| `discord`                              | `#5865F2`                         | same                    | links that leave for Discord (not the sign-in button)                   | white 4.61:1                                              |

`signal`, `signalLight` and `signalInk` all read `Accent.current`, the one accent source: your color (above), tone-mapped from the violet values in this table. Failure uses system `.red`; confirmations use system `.green`. With `colorSchemeContrast == .increased`: `signalInk` becomes `#5528A9` light and `#D1C9FF` dark, `ash` becomes `#4D4D52` and `#BABAC0`, and rings go to 4pt.

### 2.2 Color, Android (`ui/theme/WhispColorSchemes.kt`, `WhispBrand.kt`, `SignalHue.kt`)

Surfaces and actions are always whisp's: brand neutrals (oklch hue 285.9, chroma about 0.005) and monochrome buttons (`primary` near-black in light, near-white in dark). Nothing tints them; only the accent takes a hue.

- **One source**: `rememberSignalHue` picks the accent's hue from `SignalColor`: by default `Personal`, your color (above) as `PersonalSignal` derived it; with the stored "Match my wallpaper" preference, `Wallpaper`, the hue of `system_accent1_500` on Android 12+ with dynamic color, else violet. `WhispTheme` passes it to `WhispBrand.inSignalHue` and `ColorScheme.inSignalHue`, so every accent color derives from it.
- **Tone mapping**: each stop of the violet family is turned to the source's hue at exactly its own relative luminance, so contrast never moves (signal 4.84:1 on white and 3.51:1 on `#1C1C1E`, white digits 4.84:1 on it, inks 7:1 or more), keeping whisp's chroma as far as sRGB allows.
- Notifications keep whisp violet (`WhispSignal`).
- Goldens `friends_rail_<seed>`, `friends_rail_dark_<seed>`, `send_sheet_<seed>` and `sign_in_<seed>` render the "Match my wallpaper" path for blue `#3B6FD8`, green `#3E8E5A` and pink `#D3487F` wallpapers through Material Color Utilities (tonal spot).

| Token (`WhispTheme.brand` / scheme) | Value (violet)                  | Use                                                        |
| ----------------------------------- | ------------------------------- | ---------------------------------------------------------- |
| `signal`                            | `#7E57E1`                       | unread cookie and halo, count badges, aimed camera accents |
| `signalLight` / `signalDeep`        | `#AD9BF6` / `#6539C2`           | the ring's sheen stop on dark / light surfaces (3:1+)      |
| `onSignal`                          | white                           | digits on `signal` (4.84:1)                                |
| `tertiary` (`WhispTheme.signalInk`) | `#6539C2` light, `#B9A9FE` dark | "New whisp" and "New video" text                           |
| `primary` / `onPrimary`             | ink                             | every filled primary action (`EmberCtaButton`)             |
| `onSurfaceVariant`                  | neutral                         | ash: seen status text, times                               |
| `fireEmber` / `fireFlare`           | `#F96A3E` / `#FFB38A`           | the burn only                                              |
| `ink`                               | `#0B0B0D`                       | camera, review and viewer base                             |

- Camera, review, send sheet and viewer run in `WhispDarkScope`: whisp's dark scheme with the accent in the theme's hue.
- Medium and high system contrast pick whisp's contrast schemes, which step the same roles.

### 2.3 Type

iOS: system text styles only (Dynamic Type), SF Pro. SF Rounded is whisp's voice and appears only in: the wordmark (`Font.wordmark`, exists), every number (unread counts, streak days, timers, "+3": `.rounded`, `.bold`, `.monospacedDigit()`, `.contentTransition(.numericText())`), and empty-state titles (`.title2`, rounded, bold). Row name `.body.weight(.semibold)` (`.bold` when unread), status `.subheadline`, rail names `.caption.weight(.semibold)`, viewer sender `.headline`. No fixed point sizes outside the camera (clamped at `...accessibility2`, exists).

Android: M3 Expressive scale. Emphasized styles mark state: `displayMediumEmphasized` wordmark, `headlineSmallEmphasized` sheet titles and empty-state titles, `titleMediumEmphasized` unread names, `titleMedium` read names, `labelLargeEmphasized` + `fontFeatureSettings = "tnum"` counts and streaks, `bodyMedium` status lines. No bundled fonts.

### 2.4 Shape

iOS (concentric, glass-first): people are circles; groups show two overlapping circles; cards are 28pt with nested content in `ConcentricRectangle()`; chips, pills, toasts and CTAs are capsules; glass buttons are circles; sheets are the system iOS 26 glass sheet (never custom chrome). The personality lives in the ring, not the silhouette.

Android (shape carries meaning; uses `MaterialShapes` and the existing `MorphShape`):

| State                     | Shape                                                                                     |
| ------------------------- | ----------------------------------------------------------------------------------------- |
| Person at rest            | `Circle` (today `Avatar` defaults to `Cookie9Sided`; change the default to `CircleShape`) |
| Person with unread whisps | `Cookie9Sided`, turning 360 degrees every 14 s                                            |
| Selected in send sheet    | `Cookie9Sided` (morph 0 to 1, `fastSpatialSpec`)                                          |
| Group                     | Two overlapping circles, with a circular unread ring                                      |
| Streak at risk            | flame on a 20dp `Sunny` in `surfaceContainerHighest`                                      |
| Sent / delivered pulse    | one-shot `SoftBurst` and back to `Circle`                                                 |
| Settings tiles            | `Cookie4Sided` (exists)                                                                   |

Corners: `MaterialTheme.shapes` (extraLarge 28, extraLargeIncreased 32). Lists keep `SegmentedListItem` with `ListItemDefaults.segmentedShapes`.

### 2.5 Spacing and layout

4pt / 4dp grid: 4, 8, 12, 16, 20, 24, 32, 44, 56. Side gutter 16 (iOS lists use system margins). Readable width capped at 640 on iPad and on Android medium/expanded widths. Rows at least 64 tall and never fixed-height. Touch targets at least 44pt / 48dp.

Sizes: rail avatar 64 in an 80 frame; row avatar 52; viewer header avatar 32; decrypt avatar 96; camera hearth pill avatars 24 (overlap 8); shutter 84 (iOS) / 88 (Android); review CTA 56 tall; ring stroke 3pt (4pt increased contrast) with a 2.5pt gap to the photo.

### 2.6 Motion tokens

iOS: one `Motion` namespace in `Theme.swift` extending today's `Animation.glass(reduceMotion:)`. Every token takes `reduceMotion` and becomes `.easeInOut(duration: 0.2)` (or no animation for ambient loops) when it is on.

| Token     | Value                                                                               | Use                                  |
| --------- | ----------------------------------------------------------------------------------- | ------------------------------------ |
| `glass`   | `.bouncy(duration: 0.45, extraBounce: 0.05)` (exists)                               | glass morphs, chips, shutter to send |
| `select`  | `.snappy(duration: 0.25)`                                                           | toggles, checkmarks, segment changes |
| `pop`     | `.bouncy(duration: 0.3, extraBounce: 0.15)`                                         | badges, check pops, count changes    |
| `reveal`  | `.smooth(duration: 0.45)`                                                           | viewer media reveal, `blurReplace`   |
| `rail`    | `.bouncy(duration: 0.4)`, stagger 0.04 s, max 6 staggered (iOS: `NewRail.entrance`) | New rail entry                       |
| `burn`    | 0.6 s `.easeIn` (shader progress)                                                   | viewer burn                          |
| `ambient` | `TimelineView(.animation(minimumInterval: 1/30))`; ring 6 s per turn; breathe 2.4 s | rings, hearth, fuse spark            |

Android: `MotionScheme.expressive()` (exists). Use scheme specs, never raw tweens, except the infinite loops.

| Token                | Spring                                     | Use                                                           |
| -------------------- | ------------------------------------------ | ------------------------------------------------------------- |
| `fastSpatialSpec`    | damping 0.6, stiffness 800                 | press squish, shutter cookie, selection morph                 |
| `defaultSpatialSpec` | 0.8 / 380                                  | shape morphs, FAB and toolbar, nav bar slide, shared elements |
| `slowSpatialSpec`    | 0.8 / 200                                  | viewer bloom, sign-in hero                                    |
| `fastEffectsSpec`    | 1.0 / 3800                                 | color, alpha                                                  |
| `defaultEffectsSpec` | 1.0 / 1600                                 | crossfades, content swaps                                     |
| infinite rotation    | 14 s linear (avatars), 18 s (sign-in hero) | ember cookie                                                  |

`LocalReduceMotion`: a `staticCompositionLocalOf<Boolean>` read once from `Settings.Global.ANIMATOR_DURATION_SCALE == 0f` at the root. When true, infinite transitions do not run, morphs snap, shared elements become crossfades and the burn becomes a 200 ms fade.

### 2.7 Snapshot determinism (both)

Ambient motion must be frozen in tests, or goldens flake.

- iOS: an environment value `\.motionFrozen` (default `false`), set to `true` in `SnapshotTests.render(...)`. Frozen means: rings at phase 0 with full halo, `TimelineView` replaced by a fixed date, shimmer off, symbol effects off.
- Android: `LocalReduceMotion` provided as `true` in `ScreenshotTest`, and every infinite transition also checks `LocalInspectionMode`. Frozen cookies render at rotation 0.

---

## 3. Components (build once, use everywhere)

### 3.1 Status grammar (both)

Keep static progress labels free of ellipses. Use the animated indicator to show activity.

History opens at the newest receipt at the bottom. Scroll up for older days. The avatar appears once in the header. The filter button reveals All, Sent and Received. Hiding the filters returns to All.

Each local day has a stack of rounded rows. Consecutive opened whisps from the same person share a count and time range. Unopened whisps stay separate. Tap a row for each sent time, opening time and known media type. Only one row expands at a time. The header shrinks when scrolling back and the avatar and name open the friend profile. On Android, the current day moves next to the filter as its heading scrolls behind the bar. A solid, high-contrast Send whisp button floats over a fade at the bottom on both platforms.

Friends and History share the same personal accent and shapes. A right-facing arrow means sent and a rounded diamond means received. Both stay solid until opened, then become outlines. Group sends stay solid and say "Sent" because groups do not report opens. A play mark inside either shape indicates a verified video. Tap a History receipt to see Photo or Video alongside the times. Older receipts and those without a verified type keep a plain shape and show only the times.

| Status (`FriendStatus` / `FriendActivity`) | iOS symbol                                                           | Android icon                     | Tint            | Text (existing)              |
| ------------------------------------------ | -------------------------------------------------------------------- | -------------------------------- | --------------- | ---------------------------- |
| received, unread, photo                    | solid diamond                                                        | solid diamond                    | accent          | "New whisp"                  |
| received, unread, video                    | diamond with play cutout                                             | diamond with play cutout         | accent          | "New video"                  |
| received, seen                             | outlined diamond                                                     | outlined diamond                 | accent          | "Received"                   |
| sent, unopened                             | solid arrow                                                          | solid arrow                      | accent          | "Sent"                       |
| sent, opened                               | outlined arrow                                                       | outlined arrow                   | accent          | "Opened"                     |
| sending (uploading)                        | `arrow.up.circle.dotted` + `.symbolEffect(.variableColor.iterative)` | `LoadingIndicator` 18dp (exists) | `primary` (ink) | "Sending"                    |
| sending (retrying)                         | same, no effect                                                      | `LoadingIndicator`               | ash             | "Waiting to retry"           |
| paused (`blocked`)                         | `pause.circle`                                                       | `Rounded.PauseCircle`            | ash             | "Send paused · Tap to retry" |
| failed                                     | `exclamationmark.circle.fill`                                        | `Rounded.Error`                  | red / `error`   | "Failed to send"             |
| needs update                               | `arrow.down.circle`                                                  | `Rounded.Download`               | ash             | "Needs to update whisp"      |
| idle                                       | none                                                                 | none                             |                 | "Tap to send a whisp"        |

Unread text uses the accent. Sent, opened and received text and timestamps use ash. For videos, the play mark is cut out when new and filled when seen.

When a send completes on screen, the arrow bounces up on iOS and the avatar pulses with `SoftBurst` on Android. Both fire the "delivered" haptic (section 8).

### 3.2 EmberRing (iOS) / EmberAvatar (Android)

One component wraps every person and group avatar. Its states:

| State                   | iOS ring                                                                                                                                                                                                                                        | Android shape and ring                                                                                                                                                           | Corner badge                                    |
| ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------- |
| unread (photo or video) | `AngularGradient([signal, signalLight, signal])` stroke rotating 6 s/turn, halo `shadow(signal, r 10)`; light: 3pt, halo 0.45 x intensity; dark: 2.5pt, halo 0.15 x intensity (`UnreadWeight`); intensity by count: 1 = 0.5, 2 = 0.75, 3+ = 1.0 | `Cookie9Sided` turning 14 s/turn, `signal` halo (`Brush.radialGradient`, 1.35x radius); light: 3dp, alpha 0.35 x intensity; dark: 2.5dp, alpha 0.10 x intensity (`UnreadWeight`) | count (rail only; rows show a trailing capsule) |
| sending                 | `primary` arc 28% of the circle spinning 1.1 s on an ash 20% track                                                                                                                                                                              | `CircularWavyProgressIndicator` (indeterminate) at avatar size + 8dp                                                                                                             | none                                            |
| paused                  | ash track only                                                                                                                                                                                                                                  | `Circle`, ash track                                                                                                                                                              | `pause`                                         |
| failed                  | 3pt red solid ring, one 3 x 4pt shake when it appears                                                                                                                                                                                           | `Circle`, `error` 3dp border                                                                                                                                                     | `!`                                             |
| sent, unopened          | 1.5pt `primary` outline, static                                                                                                                                                                                                                 | `Circle`, 1.5dp `primary` border                                                                                                                                                 | none                                            |
| opened / seen / idle    | no ring                                                                                                                                                                                                                                         | `Circle`, no ring                                                                                                                                                                | none                                            |
| needs update            | no ring; avatar `saturation(0)`, opacity 0.55                                                                                                                                                                                                   | `Circle`, alpha 0.55, grayscale `ColorMatrix`                                                                                                                                    | `arrow.down.circle.fill`                        |

Dark surfaces spend less accent because the accent reads louder on near-black: a thinner ring and a faint halo, while the cookie or ring, its turn and the count badge keep unread obvious. Increased contrast thickens the ring by 1 into the gap in both.

Corner badge priority when several apply: failed > needs update > paused > count. The streak never goes in the corner; it is shown next to the name.

Rings animate only when visible and only for unread and sending. With Reduce Motion (or frozen) the ring is static at full intensity. Everything decorative in this component is `accessibilityHidden` / `clearAndSetSemantics {}`; the row or rail item owns the label.

Android `EmberAvatar` is also the shared-element key owner: `Modifier.sharedElement(rememberSharedContentState("avatar-$id"), LocalNavAnimatedContentScope.current)` when inside the `SharedTransitionLayout`.

### 3.3 Avatar fallback

- iOS `Avatar`: keep the stable djb2 palette pick, render the initials over a 3x3 `MeshGradient` of the palette's two stops plus a mid-tone, so it looks lit from within instead of flat. Initials: SF Rounded semibold at 0.38 x size, white with a 12% black text shadow.
- Android `Avatar`: tonal id-picked colors (exists), default shape `CircleShape`.
- Group members with `name == nil`: a person glyph (`person.fill` / `Rounded.Person`) on a neutral tone. Never "?".

### 3.4 Badges

- Count capsule: `signal` fill with white rounded bold digits (4.84:1), for photos and videos alike. Numeric content transition on change. Minimum 20 x 20, horizontal padding 6.
- Streak: `flame.fill` (iOS, `.symbolColorRenderingMode(.gradient)`, `primary`) / `LocalFireDepartment` + rounded count. At risk (`streakExpiresAt != nil`): iOS `flame` with `variableValue = hoursLeft / 24`, `.symbolVariableValueMode(.draw)`, `.symbolEffect(.breathe)`, plus `hourglass` in `signalInk`; Android the `onSurface` flame sits on a 20dp `Sunny` in `surfaceContainerHighest` that wiggles plus or minus 6 degrees twice every 8 s, plus `HourglassBottom` in `signalInk`. Never error colors: a streak running out is not an error.

### 3.5 Hearth glow (iOS `EmberGlow`, Android `HearthGlow`)

- iOS: today's `AmbientBackground` parameterized with `hearth.light` / `hearth.dark`, masked by `LinearGradient(.black to .clear)` over the top 320pt, behind the Friends large title and rail. Opacity = `0.35 + 0.65 * min(totalUnread, 5) / 5`, animated with `.smooth(duration: 0.8)` on change. Mesh drift 0.15 rad/s at 30 fps; frozen under Reduce Motion. Under Reduce Transparency it becomes a flat `secondarySystemGroupedBackground` band.
- Android: a `Brush.radialGradient` of light, not color (white `surfaceContainerLowest` in light, a graphite white glow in dark), drawn behind the top app bar from above the top center, radius 1.2 x width. Strength = base x the same unread factor, base 1.0 light / 0.10 dark. Static (no drift).

### 3.6 Fuse (viewer progress)

Segments 3pt/3dp tall with 4 gaps, track white 25%, fill white. The active segment's leading edge carries a 6pt white spark (`RadialGradient(white, white 45%, clear)`, blur 2) that flickers opacity 0.8 to 1.0 every 140 ms. Single photo with no timer: no bar (existing rule). Android video: the active segment is `LinearWavyProgressIndicator(amplitude = { if (playing) 1f else 0f })`. Spark hidden under Reduce Motion.

### 3.7 Burn

- iOS `BurnDissolve` (`DesignSystem/Burn.metal`, added to the XcodeGen sources; a `[[stitchable]] half4 burn(float2 pos, SwiftUI::Layer layer, float2 size, float t)`): two-octave value noise biased so the burn rises from the bottom; pixels with noise below `t` are cleared; pixels within 0.07 of the threshold mix toward `flare`; surviving pixels sample 18pt upward times `t`. Applied with `.layerEffect(ShaderLibrary.burn(...), maxSampleOffset: CGSize(width: 0, height: 18))`, driven by an `Animatable` modifier over 0.6 s. **Photos only**: `AVPlayerLayer` is not rendered through SwiftUI shaders, so video uses the fallback (blur 0 to 16, offset y 0 to -24, scale 1.03, opacity 0, 0.45 s).
- Android `BurnOut` (`ui/components/BurnOut.kt`): the same noise as an AGSL `RuntimeShader`, applied through `graphicsLayer { renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect() }` on API 33+, photos only. Fallback on API 29 to 32 and for video: alpha 1 to 0, translationY 0 to -24dp, scale 1.03 (plus `Modifier.blur` on API 31 and 32).
- Both now burn along one ragged front rising from the bottom (iOS `BurnEffect.swift`, Android `BurnOut.kt`, the Android shader rebuilt to match iOS): a char rim, a hot line, an ember glow and sparks in the burn's own fire colors (`Fire` / `fireEmber`, `fireFlare`), the one place whisp keeps orange.
- Both: skipped under Reduce Motion / animations off (200 ms fade). Never blocks input or acknowledgement.

### 3.8 Problem, empty and loading containers

- iOS `ProblemCard` (exists): glass card 28pt over AmbientBackground, hero SF Symbol at 56pt with `.symbolEffect(.drawOn)` on appear, `.title2` rounded bold title, one sentence, one `glassProminent` action. Empty states use `ContentUnavailableView` where it fits (search) and the same card shape elsewhere.
- Android `StatusPane` (exists): hero is a 160dp `MaterialShapes` container (`Clover4Leaf`, `Cookie9Sided`, `Sunny` by context) in `primaryContainer` with a 48dp icon, `headlineSmallEmphasized` title, `bodyMedium` sentence, one `Button`.
- Loading: iOS redacted placeholder rows plus a neutral shimmer (1.2 s, off with Reduce Motion), never a lone full-screen spinner. Android `LoadingIndicator` (morphing polygon), never `CircularProgressIndicator`.

### 3.9 Haptics wrappers

- iOS: `.sensoryFeedback` everywhere in key flows. (Core Haptics patterns are rollout work.)
- Android: a `WhispHaptics` module over `LocalHapticFeedback` with `HapticFeedbackType` constants (`Confirm`, `Reject`, `ToggleOn`, `ToggleOff`, `SegmentTick`, `SegmentFrequentTick`, `GestureThresholdActivate`, `GestureEnd`, `LongPress`, `ContextClick`). Android has no haptics in `main/` today, so this is new. It respects the system touch-feedback setting (`performHapticFeedback` does by default).

---

## 4. Navigation model

### 4.1 iOS (iPhone; iPad gets the sidebar for free)

```
TabView(selection: $router.tab)                         .tabViewStyle(.sidebarAdaptable)
  Tab("Friends", "person.2.fill", .friends)             .badge(unreadCount)   // InboxCounts.directUnread + groupUnread
  Tab("Camera",  "camera.fill",   .camera)              // default selection (exists)
  Tab("Profile", "person.crop.circle.fill", .profile)
.tabBarMinimizeBehavior(.onScrollDown)                  // exists
.tabViewBottomAccessory(isEnabled: activeSends > 0 && tab != .camera) { OutboxAccessory() }  // exists, restyled
.fullScreenCover(item: $router.viewer) { ViewerScreen().navigationTransition(.zoom(sourceID: router.viewerSource, in: viewerNS)) }
.sensoryFeedback(.selection, trigger: router.tab)        // exists
```

- In compact layouts, swipe horizontally between Friends, Camera and Profile. Search lives at the top of Friends. The New rail scrolls independently. Detail screens, the viewer, capture, recording and review keep their own gestures.
- `@Namespace viewerNS` lives on `MainTabView` and is passed down through the environment. Every avatar that can open whisps (rail items, friend and group rows, group inbox rows, the camera hearth pill) gets `.matchedTransitionSource(id: key, in: viewerNS) { $0.clipShape(.circle) }`.
- `Router` gains `viewerSource: String?`. It is set right before `viewer` and cleared on dismiss. When it is `nil` (push notification, deep link, source scrolled off or removed) the cover uses the default cover animation. A source counts as live only if its view is currently in the hierarchy; the rail and rows clear their key `onDisappear`.
- Friends toolbar: **one** glass `Menu` at `.topBarTrailing`: label `plus`, items "Add Friends" (`person.badge.plus`) and "New Group" (`person.3.fill`), `.badge(requests.count)`. Replaces today's two hard-to-tell-apart glyphs.
- Friends keeps its `NavigationStack(path: $router.friendsPath)` for groups and `.searchable` for search. Sheets: AddFriends, CreateGroup, friend profile (exist).
- Group push: `NavigationLink(value:)` with `.navigationTransition(.zoom(sourceID: group.id, in: ns))` so the group avatar grows into the group header.

### 4.2 Android (phone; rail on medium/expanded)

```
NavigationSuiteScaffold(
  layoutType = compact -> ShortNavigationBar, medium/expanded -> WideNavigationRail (collapsed),
  items = Friends (BadgedBox: unread), Camera, Profile,
) {
  SharedTransitionLayout {
    NavDisplay(
      backStack = topLevel.current,      // Camera is the start; back from the Friends or Profile root goes to Camera
      transitionSpec, popTransitionSpec, predictivePopTransitionSpec = section 7.2,
    )
  }
}
```

- Three top-level back stacks (the Nav3 multiple-back-stacks pattern): a `TopLevelBackStack` holds `Route.Camera`, `Route.Friends`, `Route.Profile` roots, each with its own serializable stack, flattened into `NavDisplay`. It survives process death (all keys are already `@Serializable`). `Navigator` keeps its `from`-guarded push semantics; `openCamera(target)` switches the top-level tab to Camera and clears its stack.
- **No back arrow on any top-level root.** Friends and Profile lose their navigation icon. System back on a top-level root returns to Camera with the predictive-back scale.
- **On Camera**, the bar floats over the viewfinder: `ShortNavigationBar(containerColor = Transparent, contentColor = White)` over a 160dp bottom scrim (black 0 to 55%). It slides away (`slideOutVertically` + fade, `defaultSpatialSpec`) while recording, in review and when the send sheet is open. The camera's separate Friends button and top-left profile avatar are removed (they are tabs now).
- Hidden on pushed screens that are full-bleed: `Route.Viewer` (always), and the camera review state. Shown on Friends, Profile and their pushed screens (Group, settings). The viewer covers the bar from its first frame (`ChromeMode.Covered`: the bar leaves at once rather than sliding over the viewer); a bar that slides away keeps the look it had, so the camera's floating bar never turns into the light docked one on its way out.
- `NotificationRoutes.routesFor` results map onto the correct top-level stack: viewer routes push over the current tab, group routes go on the Friends stack.
- `Screen.of` (observability) keeps reporting the top key.
- Top-level switch: fade-through (`fadeIn(defaultEffects) + scaleIn(0.96)` / `fadeOut(fastEffects)`), `SegmentTick` haptic.

---

## 5. Key flows: screen specs

ASCII is approximate. Each screen lists its states, then acceptance criteria (AC) a critic can check from screenshots (S) and recordings (R). Demo media for renders comes from `/Library/Desktop Pictures` and ffmpeg pans under `/tmp/whisp-design/media` (never committed; never the pixel-art placeholder).

### 5.1 App shell

States: signed out (sign in), launching (LaunchView / splash), onboarding, signed in. Signed in: tab or top-level destination, outbox active, viewer open.

iOS outbox accessory (`tabViewBottomAccessory`, iOS 26.1+, gated as today):

- `.expanded`: `[3 stacked 24pt recipient avatars] Sending to maya and 2 others [16pt circular progress ring]`.
- `.inline` (tab bar minimized): avatars and ring only.
- Read `@Environment(\.tabViewBottomAccessoryPlacement)`. Tap opens Profile > Sending (exists).
- When a send finishes, the ring becomes `checkmark` via `.contentTransition(.symbolEffect(.replace.magic(fallback: .replace)))` and stays 1.2 s before the accessory hides. A paused send shows `pause.circle` and "Paused · Tap to retry".
- Hidden on Camera (it would cover the shutter).

AC:

- S: iOS tab bar shows Friends with a numeric badge when unread > 0; Camera is selected at launch.
- S: iOS Friends toolbar has exactly one trailing glass button (a `plus` menu) with the request badge.
- S: Android Friends and Profile show a `ShortNavigationBar` with three items and **no back arrow** in the top bar. Friends has a badge when unread > 0.
- S: Android Camera shows the bar transparent with white icons over a dark scrim; no separate Friends button or profile avatar on the camera.
- R: Android predictive back from the Friends root scales the page toward 0.9 with rounding corners and lands on Camera.
- R: Android recording hides the bar; it slides back when recording stops.
- S/R: iOS accessory shows stacked avatars and progress while sending from Friends; resolves to a checkmark, then hides.
- iPad S: `.sidebarAdaptable` shows a sidebar in landscape on the iPad Pro 11-inch.

### 5.2 Sign in

Only the mark, the wordmark and the way in. No tagline, no encryption claim, no glow: the screen should read as quiet and sure, not as marketing.

iOS:

```
 [ AmbientBackground mesh, drifting (exists), always dark ]
            ( WhispMark 96pt, white )
                       whisp                       Font.wordmark, 44pt-equivalent .largeTitle
   [ (discord) Continue with Discord ]             glass tinted ink (near-white), ink label, 56pt capsule sized to its label
   ( Developer Sign-In )                            DEBUG only (exists)
```

- The mesh's low center stop is `ink.horizon` (oklch 0.30 0.10 292): violet dusk on the horizon, behind the button.
- On first appear the mark scales 0.6 to 1.0 (`Motion.reveal`) with `.sensoryFeedback(.impact(weight: .light))`. Reduce Motion: static.
- Pressing Discord: label becomes a `ProgressView`; the glass morphs to a 56pt circle (`glassEffectID("cta")`) while the auth session runs, and back on cancel.
- States: idle, in progress, cancelled (back to idle, no error), unavailable or failed (ProblemCard rises from the bottom, exists), migration notice (`MigrationNotice`, glass card above the button with `arrow.triangle.2.circlepath`, dismissible).

Android:

```
                   ( whisp flame 120dp, onSurface )   the launch screen's flame, so the splash hands off without a jump
                         whisp                     displayMediumEmphasized
   [ (discord) Continue with Discord ]             Button, ButtonDefaults.shapes() press squish, primary (ink), 56dp pill sized to its label
```

- The flame rises in once (slow spatial spring, 0.8 to 1.0 scale, 24dp lift). Reduce Motion: static.
- The browser is warmed (`CustomTabsClient.warmup`) while the screen is up, so Continue opens it without a cold launch.
- In progress: button content becomes a contained `LoadingIndicator`. Success `Confirm`, failure `Reject`.
- States as iOS (`sign_in`, `sign_in_dark`, `sign_in_migration`, `sign_in_unavailable` goldens).

AC:

- S: wordmark is lowercase "whisp"; Discord button is full width, whisp ink (not blurple), at least 56pt / 64dp tall, in the bottom third, in a visible accent glow (violet on iOS, the dynamic accent on Android).
- S: iOS sign-in is dark in both system appearances; the mark has no halo or glow.
- S: Android hero is a Cookie12 shape, not a circle or square.
- R: iOS mark ignites on appear; Android hero morphs through at least two shapes in 5 s.
- S: migration and unavailable states render without overlapping the CTA at AX5 / font scale 2.0 (content scrolls).

### 5.3 Friends (home) with all friend states

iOS:

```
                                              ( + )  glass Menu, badge = requests
Friends                                              large title
 ~ hearth glow behind title and rail, intensity = unread ~
[ magnifyingglass  Search friends and groups ]       .searchable, collapses on scroll
NEW                                                  only when anything is unread
 (◉)     (◉)        (◉)     (◉)                       64pt EmberRing in 80pt frames, count corner badge
 maya   climbing    theo    dave                      .caption.semibold, 1 line, truncates
        crew                                          ScrollView(.horizontal), .viewAligned, contentMargins 20
[ person.crop.circle.badge.plus  2 friend requests        > ]   only when requests > 0
[ notice: migration / inbox problem                       x ]   glass card 28pt
GROUPS
 (cluster) climbing crew     ■ New whisp · 5m          (2)
FRIENDS
 (◉) riley  flame 41         ▶ New video · 5m          (1)
 (○) avery  flame 12         ➤ Sent · 1m
 (◌) casey  flame 4 ⌛        ⏸ Send paused · Tap to retry
 (!) sam                     ⓘ Failed to send
 (▫) dave                    ⬇ Needs to update whisp
 ( ) carol                   Tap to send a whisp
[ (flame mark) whisp is better with friends.  Add someone by their username.  (Add Friends) ]   when friends < 8
```

- List: keep `.insetGrouped` (the iOS 26 Settings look), `.scrollContentBackground(.hidden)` over `systemGroupedBackground` + the hearth (3.5). The rail is the first section with `.listRowInsets(EdgeInsets())` and `.listRowBackground(Color.clear)`.
- Rail sources: friends with `unreadCount > 0`, strangers with unread (as `FriendRows` inserts today), groups with `unreadCount > 0`; newest first. Tap: set `router.viewerSource`, open the viewer (zoom from that avatar). Group items push the group with `autoOpenGroup` (exists).
- Rail motion: items stagger in on first appear (`Motion.rail`, y 12 to 0, opacity 0 to 1). After viewing, the item leaves with `.scale(0.6).combined(with: .opacity)` and the rest slide over (`.animation(.snappy, value: rail.ids)`). When the last one leaves, the section collapses with `Motion.glass`.
- Rows: 52pt `EmberRing` avatar, name (bold when unread) + streak, status line from the grammar (3.1), trailing count capsule when unread. Failed rows get a 2pt red leading accent bar. Row tap semantics unchanged (unread opens, otherwise compose).
- Swipe right on a friend to slide the History page in from the left. Drag back to cancel. Swipe left in History to return to the same spot in Friends. Group rows keep Send whisp. Wide layouts also offer trailing More.
- Context menu (exists) gains a preview: a 280pt card with 96pt avatar, streak, last activity line.
- Requests row opens AddFriendsSheet. Notice cards keep existing copy.
- Footer card (friends < 8): flame mark 40pt, "whisp is better with friends.", "Add someone by their username.", `Add Friends` glass button. Fills today's empty half-screen.
- Pull to refresh: `.refreshable` (exists) + `.sensoryFeedback(.impact(weight: .light), trigger: refreshCount)`.

Android:

```
Friends                                       LargeFlexibleTopAppBar, no navigation icon
3 new whisps                                  subtitle, primary (from InboxCounts); hidden when 0
                        (group_add) (person_add•2)   actions; BadgedBox on Add friend
[ (search) Search friends and groups ]        SearchBar -> ExpandedFullScreenSearchBar
New
 ⬢ maya    ⬢ climbing crew    ⬢ theo          LazyRow, 64dp EmberAvatar (Cookie9, turning), count badge
Needs attention
[ (pause in Sunny) To Casey                      ]   Card extraLargeIncreased, tertiaryContainer
[  No connection. whisp will send it when you're back online. ]
[  ( Retry | Dismiss )  connected ButtonGroup    ]   failed: errorContainer
Groups      SegmentedListItem rows, two overlapping avatars
Friends     SegmentedListItem rows, EmberAvatar
[ StatusPane-styled footer card: "whisp is better with friends." (Add friends) ]   friends < 8
──── ShortNavigationBar: Friends(3) Camera Profile ────
```

- Remove the FAB and `FloatingActionButtonMenu`; New group and Add friend live in the app bar (the primary action, camera, is in the nav bar).
- New rail: cookies turn only while visible (`LazyListState.layoutInfo`) and never when `LocalReduceMotion`. Tap: the cookie morphs to `Circle` (300 ms, `defaultSpatialSpec`) while the shared element carries it into the viewer header.
- Rows: unread uses `titleMediumEmphasized` + Cookie9; sending shows `LoadingIndicator` (exists); live sending to sent pulses `SoftBurst` + `Confirm`; needs update dims the avatar and adds a `secondaryContainer` "update" badge; at-risk streak on `Sunny`.
- Swipe right on a friend to bring in their History page. A short peek returns to the list. Swipe left in History or use system Back to return to Friends. Swiping left on Friends goes to Camera on phones.
- Pull to refresh: `PullToRefreshDefaults.LoadingIndicator` (exists). Migration notices: `MigrationNoticeCard` (exists), shape extraLargeIncreased, `animateItem()`.
- The large title moves only with the list (`exitUntilCollapsedScrollBehavior`): it opens only once the list is back at its top, never over a scrolled list. The bar's own drag is off (the behavior reports `isPinned`, which in Material only gates that drag), and the bar's nested-scroll connection sits inside `PullToRefreshBox`, so scrolling back to the top opens the title before a pull starts a refresh.

States (both): loading (redacted rows + 3 shimmering rail circles / `LoadingIndicator`), empty (no friends, 6.1), friends with nothing unread (no rail, no hearth lift, no filler), unread direct, unread group, unread stranger, every row status in 3.1, streak and streak at risk, requests pending, migration notices (each variant), inbox refresh problem, search with results and with no results, offline paused send, partial delivery (needs update row after a send), large text, dark.

AC:

- S (`friendRowStatuses` / `friends_delivery` fixtures): each status in 3.1 renders with its glyph, tint and text; opened receipts are outlined and unopened receipts are solid. Both use the accent.
- S: with 3 unread senders, a "New" rail of 3 ringed avatars sits above Groups; with 0 unread there is no rail and the header glow is faint.
- S: count capsules are the accent with white digits; dark Friends shows thinner rings, faint halos and a neutral header count.
- S: a failed row has a red ring and a red leading bar; a needs-update row is visibly desaturated with a down-arrow badge; a paused row reads "Send paused · Tap to retry".
- S: at-risk streak shows the drained flame and hourglass (iOS) / flame on Sunny and hourglass (Android).
- S: with 3 friends, the footer card fills the space under the list; there is no blank lower half.
- S: Android Friends has no back arrow and no FAB; actions show a request badge.
- S (large text AX5 / font scale 2.0): the rail turns into full-width rows in a "New" section; nothing truncates mid-word in rows; rows grow.
- R: rail items stagger in; after viewing a sender's whisps and returning, their rail item scales out and the rest close the gap; their ring is gone.
- R: Both pages follow the drag. Peeking and opening History leave unread whisps untouched. Returning preserves the list position and search. A second left swipe goes to Camera on phones.
- R: with Reduce Motion, nothing rotates, breathes or staggers.

### 5.4 Camera

iOS:

```
 [ (a)(b)(c) 3 new ]                     (bolt)    glass, GlassEffectContainer(spacing: 12)
                                         (flip)
                [ live viewfinder, full bleed ]
            [ To maya  x ]                          target chip (when router.target is set, exists)
            ( .5  1x  2 )                           zoom capsule: appears on pinch, hides 1.5 s later
                   (( O ))                          84pt clear.interactive glass shutter
 ── glass tab bar ──
```

- Hearth pill (replaces dot + text): up to 3 overlapping 24pt avatars of unread senders, each with a mini 1.5pt accent ring, then "N new" rounded semibold, where N is the Friends tab badge's own `AppModel.unreadCount` (the hearth count defined under Android below, identical on both platforms). Shares `glassEffectID("leading")` with discard and the recording timer (exists). Tap: opens the viewer on every unread whisp, direct and group, oldest first, zooming from the pill; with nothing it could list, switches to Friends. `.sensoryFeedback(.impact(weight: .light, intensity: 0.5))` when a new whisp arrives while the camera is visible.
- Glass budget: at most 6 glass elements on screen.
- Zoom capsule: 0.5 only when an ultra wide exists, else 1x and 2x. `.selection` at each stop, `.levelChange` while pinching across integers.
- Shutter: press scale 0.92 (`.snappy(duration: 0.2)`, exists). Photo: `.impact(weight: .medium)` (exists) + a 120 ms 25% white edge vignette (front flash keeps its full screen). Hold past 200 ms: inner disc morphs to a 26pt rounded red square (corner 8, `.bouncy(duration: 0.35)`), `.start` (exists); ring trims white to red over the max duration; `.impact(weight: .light, intensity: 0.5)` every 10 s; `.warning` in the last 3 s; release `.stop`. With a target set, the shutter ring is a slowly turning ember gradient (it is addressed).
- States: running, recording, front-flash, permission denied (ProblemCard + Open Settings, exists; hero `camera.fill` draws on then wiggles once), unavailable, failed.

Android:

```
 [ (a)(b)(c) 3 new ]   [ To maya x ]        (flash)    overlay FilledTonalIconButtons, IconButtonDefaults.shapes()
                [ viewfinder ]
                ( 0.5 | 1x | 2 )                       connected ButtonGroup of ToggleButtons
                   ((O))          (flip)               shutter 88dp, flip 56dp
 ── ShortNavigationBar, transparent ──
```

- Hearth pill: `Surface(shape = CircleShape, color = Black 35%)` with the same stacked avatars and count; same tap rule. Faces are the newest direct senders, then groups with unopened whisps (a group's face is its name's monogram), as on iOS, so a group-only wait still shows faces.
- Hearth count, identical on both platforms: the Friends badge's number, `InboxCounts.directUnread + InboxCounts.groupUnread` from the core (unread direct whisps plus every group's `unreadCount`). The pill never counts a subset. A tap opens every unread whisp, direct and group, oldest first; a group whose whisps cannot be listed right now stays for its own screen, and with nothing to open the pill goes to Friends.
- Shutter: keep `ShutterButton` (press Cookie9 squish, capture spin, recording morph to Square). Replace the plain arc with `CircularWavyProgressIndicator` (88dp, track white 30%, indicator record red `#FF453A`, wavelength 20dp). Haptics: `LongPress` at hold start, `SegmentTick` every 10 s, `Reject` at max, `GestureEnd` on release, `Confirm` on photo.
- Hold to record: recording starts once the finger has stayed down for the platform's long-press timeout (`ViewConfiguration.longPressTimeoutMillis`) without moving past touch slop; sliding past slop first is neither a photo nor a recording. Once recording, it lasts until the finger lifts, wherever it slides.
- Recording pill: record-red capsule `#D70015` with white digits "0:12" (exists) under a 3dp `LinearWavyProgressIndicator` along the top safe area.
- Zoom ButtonGroup: selected toggle widens on press; `SegmentTick`.
- Volume shutter unchanged. Permission screen (exists) gets a Cookie9 hero.
- Notices (`CameraNotice`: a send queued, saved to Photos, a send paused or failed): never at the bottom by the shutter and Send. On the viewfinder a notice takes the hearth pill's place at the top leading corner: the same dark capsule morphs to the notice (glyph tinted by tone: white plane, white check, or `error`) and back (`SizeTransform`, `defaultSpatialSpec`). In review, where the top is free, it drops in at the top center. `SnackbarHostState` queues and times them; the clock starts only once the send sheet is gone. While recording the timer has the top: a notice waits, and gets its full time once recording ends.

AC:

- S: unread > 0 shows the hearth pill with stacked faces and "N new"; unread = 0 hides it.
- S: target set shows the "To maya" chip above the shutter; iOS shutter ring carries a turning white and lilac (`signalLight`) glint; Android's ring turns `signalLight`.
- S (recording): iOS disc is a red rounded square inside a white-to-red trim ring; Android shows the wavy ring and a hidden nav bar.
- S: at most 6 glass elements on the iOS camera in any state.
- R: hold to record gives a start haptic and morph; release stops; 10 s ticks are felt (device) and visible as the ring progresses.
- S: denied state shows the ProblemCard with Open Settings, never a black screen.

### 5.5 Capture review

Tap Text or empty space to add a caption. Drawing keeps the original framing of the photo or video.

Discard sits at the top left. The paper plane opens the recipient picker. With recipients selected, the plane sends directly. Tap the name to change recipients or the × beside it to clear them.

On phones, the tools form a shallow arc centered above the round Send button. Tap the chevron between Draw and Emotes to fold the tools away. The arc shrinks around the chevron as the tools slide inward. The chevron turns up and settles 10 points lower. Tap the same spot to reopen the tools. Send stays in place throughout. The recipient sits at the top right, opposite Discard. Wide windows fit all the controls in one horizontal row with a sliders button to fold and reopen the tools. Save shows progress in its own slot, then a checkmark until the artwork changes.

On phones, Draw and Text replace the tools in the arc. A round Done button takes the place of Send. The eraser sits at the right end of the drawing arc. Tap it again to return to the last brush. Tap the current tool for brushes, shapes and widths, or the swatch for colors. Each choice closes the panel.

As the keyboard rises, the text controls flatten into a row above it and the keyboard takes over Done. When the keyboard closes, the row curves back into place and the round button returns beneath it. Finishing a caption restores the review tools. Hiding the keyboard while still editing keeps the text tools and Done.

Tap Emotes between Draw and Save to browse or search 7TV. The grid loads more as you scroll and fills each row until results run out. Tap a visible emote to place it immediately. You can edit the preview while the higher-resolution image loads.

Drag styled text and emotes to move them. Pinch to resize and twist two fingers to rotate. Both gestures work together. Keep either finger down to continue moving. The standard caption remains a full-width band. Edits appear in the send preview and are flattened into the saved or sent media.

Drag an emote past any edge to crop it. A small part stays in reach. During a one-finger drag, the tools hide and a trash can takes the place of Send. The emote pulls toward the can, then snaps in with one haptic as the can grows and turns red. Release to remove it or pull away to keep it. Cancelling or pinching never deletes an emote.

On the first foreground launch, whisp loads the public 7TV catalog and up to 16 popular previews in the background after startup. It attempts this once per install. Taking a photo or video never triggers it. If the phone was offline or cached files were evicted, opening Emotes loads missing previews on demand.

The picker sends typed searches to 7TV only while open. It filters out private, unlisted, deleted and NSFW-flagged entries and caches decoded frames in memory. The device cache holds public emote files and the default popular page for up to seven days since last use. Typed queries stay out of disk storage. It sends no whisp credentials or captured media to 7TV. See [7TV’s terms](https://7tv.app/tos) and [privacy policy](https://7tv.app/privacy).

Animated emotes loop in the picker and editor. The sender renders the animation into the video before encryption. A photo with an animated emote becomes a silent video of 3 to 8 seconds on save or send. Removing the last animated emote restores still photo export. The recipient picker shows the first frame. Recipients need no 7TV connection.

Review with a recipient selected

```
Phone
(×)                 [ avatar  Maya  ⌄  |  × ]

                Draw  ⌄  Emotes
             Aa                  ↓
                    (Send)

Wide window
(Sliders)  [ Aa   Draw   Emotes   ↓ ]  [ avatar  Maya  ⌄  |  × ]  (Send)
```

iOS

- While editing a caption, Send hides. Tap the keyboard’s Done key or tap outside the caption to finish.
- Save: `square.and.arrow.down` magic-replaces to `checkmark` with `.success` and the toast (exists).
- Discard: `.impact(weight: .light)`. Photos burn (3.7, at 60% duration 0.36 s) while the viewfinder fades back in beneath; video uses the fallback (scale 0.96, opacity 0, `.smooth(duration: 0.3)`).
- Tap Send with a target: sends directly (existing behavior). Without a target: opens the send sheet.

States: photo, video (looping), caption editing, saving, saved, save failed (toast), target set, no target, send gate (terms / suspended / unverified prompt, exists).

AC:

- S: the bottom controls fit above the system gesture area. With a recipient selected, the name and clear button remain accessible.
- R: folding the arc leaves Send in place. Reopening it restores Text, Draw, Emotes and Save.
- R: discard burns a photo upward with an ember edge (iOS 26 / Android 13+); video discards with a fade.
- S: iOS uses the keyboard’s Done key with no duplicate button over the photo. Android keeps Done above the keyboard.

### 5.6 Send sheet

iOS (`.presentationDetents([.medium, .large])`, system glass sheet, dark):

```
                ─ grabber ─
 (x)            Send to                  [56pt thumbnail of the capture, rounded 12]
 [ magnifyingglass  Search friends and groups ]
 RECENT                                         horizontal, 64pt avatars, flame count under
 (◯ 41⌛)  (◯ 12)  (◯ 3)  (◯)                   at-risk streaks first, then streak desc, then latest activity; max 8
 GROUPS
 (cluster) climbing crew · 4 members      ◯
 FRIENDS
 (R) riley  flame 41                      ●    `primary` checkmark.circle.fill, bounce on select
 (S) sam    Needs update  (i)                  dimmed, not selectable
 ──────────── hard scroll edge ────────────
 [ (R) riley x ][ (A) avery x ]       ( ➤ )   glass chips morph in; send circle (exists)
```

- Selection: people keep their selection ring. A selected group has a checkmark at the end of the row, clear of the faces. Group exclusivity is unchanged.
- The chips and send button share a `GlassEffectContainer(spacing: 10)`: while empty, the bar is one "Choose who gets this whisp" capsule (`glassEffectUnion`); the first selection splits the send circle off.
- Needs-update rows: tap `(i)` for a popover "sam needs to update whisp before they can get encrypted whisps." Rows never select.
- Send: circle compresses (0.9, 80 ms), `paperplane.fill` flies out up and right (offset 24, -24 + fade, 260 ms), `.success`, the sheet dismisses; toast "Sending to riley and avery" (exists); the accessory takes over off-camera.
- Partial delivery (later, via `SendFeedback`): toast "Delivered. avery needs to update whisp." with `exclamationmark.circle` and `.warning`.
- Empty (no friends): `person.2` draws on, "No friends yet", "Add friends on whisp to send them photos and videos.", **Add Friends** button (dismisses the sheet, sets `router.tab = .friends`, `friendsSheet = .addFriends`). Fixes today's dead end.
- Load failed: ProblemCard with Try Again. Gate states: `sendGatePrompt` (exists) in the same sheet style.

Android (`ModalBottomSheet`, today's layout is the base):

- Title row: "Send to" (`headlineSmallEmphasized`) + a 56dp capture thumbnail (first frame for video) in an extraLarge rounded square.
- Add the Recent `LazyRow` (64dp avatars, flame count, same ordering).
- Selection morphs Circle to Cookie9 (`fastSpatialSpec`), `ToggleOn` / `ToggleOff`. The picked chips sit in a row between the list and the CTA, as on iOS, so a pick only shortens the list from the bottom and never moves the faces under the next tap.
- CTA: full width, `ButtonDefaults.shapesFor(64.dp)`, container `primary` (near-white in the dark scope), ink label "Send to 2 friends" / "Send to riley" / "Send to climbing crew" (exists). On press: label slides to a `LoadingIndicator`, then morphs to a `Check` on a `SoftBurst` for 400 ms with `Confirm`, then the sheet hides.
- Needs-update rows: dimmed, trailing `AssistChip("Needs update")` opening an explanatory `AlertDialog`.
- Group member placeholders: person glyph, never "?".
- Empty: `StatusPane` with Group in a Cookie9 hero and an **Add friends** button (navigates to AddFriends).

AC:

- S: a Recent row exists above Groups when any friend has a streak or recent activity; at-risk streaks appear first with an hourglass.
- S: selected friends show a solid `primary` ring + check (iOS) / cookie shape + check (Android); unselected are plain circles.
- S: no "?" avatars anywhere in the sheet.
- S: the CTA label names exactly who will get it; the CTA is ink on near-white, never the accent.
- S: needs-update rows are dimmed and show the explanation affordance.
- S: empty state has an Add Friends button.
- R: first selection splits the send circle off the capsule (iOS); Android CTA goes label, LoadingIndicator, check burst, dismiss.

### 5.7 Viewer (photo and video)

iOS:

```
 ▬▬▬▬✦ ▬▬▬▬ ▭▭▭▭                            fuse segments (3.6)
 [ (A) alice · 1m ]              (···) (x)   glass header (exists)
          [ media, edge to edge ]
 [ eye  Viewing once · tap for next ]   [ arrowshape.turn.up.left  Reply ]   glass capsules, bottom
```

1. **Arrival**: `.navigationTransition(.zoom(sourceID:))` from the tapped avatar; default cover when no live source.
2. **Decrypting** (`.opening`): backdrop is a blurred MeshGradient of the sender's avatar palette (never flat black). Center: the sender's 96pt avatar in an `EmberRing` spinning at 2.6 s/turn with a small `lock.fill` badge. The ring shows progress. VoiceOver announces the sender and decryption.
3. **Reveal**: the badge magic-replaces `lock.fill` to `lock.open.fill` (250 ms), the avatar shrinks into the header pill, the media goes from `blur(24)` + `scaleEffect(1.04)` to sharp over 450 ms (`Motion.reveal`), `.sensoryFeedback(.impact(flexibility: .soft, intensity: 0.6))`. `didDisplay` timing is unchanged (onAppear of the decoded image).
4. **Advance**: tap after the first frame. The outgoing photo burns (3.7) while the next one decrypts beneath. Ignore taps until that whisp appears. `.selection` (exists). Video advances with the fallback dissolve.
5. **Video**: `LoopingVideo` with the active segment filled from playback `progress` (exists); the fuse spark rides its head.
6. **Reply**: the footer Reply button calls `router.compose(to: .friends([senderId]))` or `.group(groupId)` for group whisps; the cover dismisses and the camera shows the target chip. `.impact(weight: .medium)`.
7. **Exit**: tapping past the last photo burns it, then the cover zooms back into the source avatar (which no longer has a ring). X and swipe-down dismiss immediately with the zoom (no burn).
8. **Failed / already viewed / expired**: ProblemCard on the blurred backdrop: hero `flame` with `.symbolEffect(.drawOff)` (already opened) or the FailureCopy symbol; title and actions follow the viewer content contract.
9. **Report / block**: `···` menu (exists). After blocking, the viewer closes and the friend's row animates out.
10. iPad: photos `scaledToFit` over a blurred `scaledToFill` copy (radius 60, brightness -0.2), never black letterboxing.

Android:

- **Arrival**: the viewer is opaque and dark from its first frame, over the screen it was opened from (no fade, which would show the light window between the two). The sender `EmberAvatar` is a shared element from rail or row into the decrypt hero (`sharedElement` with `LocalNavAnimatedContentScope`). The camera's hearth pill shares no face (its faces are newest first, the queue opens oldest first), so the first sender's face is centered from the first frame.
- **Decrypting**: The shape turning behind the 96dp sender avatar shows progress. TalkBack announces the sender and decryption. The face sits at the center where the bloom starts. Every whisp in a queue decrypts under its own sender's face, including one tapped to before it was decrypted ahead, so each bloom opens out of a face, never a bare cookie.
- **Reveal (bloom)**: when the first frame draws, the media is clipped by `MorphShape(Morph(Cookie9Sided, Circle), p)` whose scale grows from avatar size to the screen diagonal (`slowSpatialSpec`, about 550 ms), `Confirm`. The decrypt hero stays beneath until the bloom has covered it, so the photo opens out of the face rather than as a dark disk beside it. Animations off: instant.
- **Progress**: fuse segments; video's active segment is `LinearWavyProgressIndicator`.
- **Header**: shared avatar, `titleMediumEmphasized` name, relative time, overlay `FilledTonalIconButton` close. Footer: `AssistChip(eye, "Opens once")` and a `FilledTonalButton("Reply")`. Today's header line "Opens once. Tap anywhere to close." moves into the footer chip.
- **Advance**: tap after the first frame. Photos burn on API 33+ (fallback below), `SegmentTick`. The outgoing photo's decoded bitmap is kept while it is on screen (its plaintext is already released), so the burn always has something to burn. The next whisp is decrypted ahead once the current one is acknowledged; a tap before that opens it normally, and a failure opening ahead is retried by the tap's normal open, which shows Try again if it fails too. Keep the prepared photo available while the online claim runs. Only the winning viewer reveals the photo.
- **Exit**: tapping past a last whisp that is a photo pops the viewer at once and burns the photo over the screen beneath (the viewer drops its backdrop so the burnt holes show Friends or Camera), then the viewer fades. X, back and Reply leave with a fade and a 0.88 scale. A last whisp that is a video, failed or still opening leaves on the viewer's own backdrop, never a frame of the bare window.
- **Predictive back**: media scales to 0.88 and rounds to 32dp following the gesture; on commit it shrinks into the shared avatar.
- **Failed / already viewed** (`viewer_failed`, `viewer_already_viewed`): `StatusPane` with a plain `Circle` hero (a spent whisp) and actions from the viewer content contract.

States: opening, photo, photo with caption, video playing, video buffering, multi-whisp queue (2 of 3), group whisp (header adds "in climbing crew"), failed (offline / unavailable), already viewed, expired, report sheet, block confirm.

AC:

- R: opening a rail avatar zooms (iOS) / shares the avatar (Android) from that exact avatar; opening from a push uses a plain cover with no stale-frame flash.
- S (opening): never a black screen with a bare spinner; the sender's face and a ring are centered.
- R: the photo sharpens from blur (iOS) / blooms out of a cookie (Android) with a haptic.
- S: fuse segments show the spark at the active segment's head; single photo has no bar.
- R: tapping to the next photo burns the old one upward with an ember edge; tapping past the last burns then returns into the avatar, whose ring is gone.
- S: show "Still loading" after three seconds. Until the first frame, ignore taps and hide Next, Reply and the tap hint. Close and system dismissal remain available.
- S: tapping Reply on visible media lands on Camera with "To alice".
- S: failures ignore background taps. Retryable failures before a claim offer Try again and Skip for now (Close on the last whisp). Other failures offer Next or Close, Reply when available, and Try again when possible. Playback retries reuse the claimed file.
- R: screen readers offer the same actions as the visible controls. A tap during loading never queues an advance.
- R: with Reduce Motion, reveal and burn are short fades, nothing spins.
- VoiceOver R: reveal announces "Photo from alice, whisp 2 of 3".

---

## 6. Empty, loading and error states

Every empty state: a hero (iOS SF Symbol with `drawOn`, Android `MaterialShapes` container + icon), a title, one sentence, at most one action. Existing copy is kept where it exists.

| State                         | iOS                                                                                                                                                                                            | Android                                                | Action                  |
| ----------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------ | ----------------------- |
| No friends (key)              | full-screen hearth; `person.badge.plus` with three dotted glass circles orbiting (12 s; static with Reduce Motion); "No friends yet"; "Add friends by their username to start sending whisps." | `Clover4Leaf` 160dp hero with `PersonAdd`, same copy   | Add Friends (prominent) |
| Friends, nothing unread (key) | no rail, calm glow                                                                                                                                                                             | no rail                                                | none                    |
| Search, no results (key)      | `ContentUnavailableView.search(text:)`                                                                                                                                                         | "No friends or groups match "x"."                      | none                    |
| Send sheet, no friends (key)  | `person.2` drawOn, "No friends yet", "Add friends on whisp to send them photos and videos."                                                                                                    | StatusPane, Cookie9 hero                               | Add Friends             |
| Viewer already opened (key)   | `flame` drawOff, "Already opened"                                                                                                                                                              | Circle hero                                            | Next/Close, Reply       |
| Viewer failed (key)           | ProblemCard, FailureCopy                                                                                                                                                                       | ErrorPane, FailureCopy                                 | Next/Close, Reply       |
| Camera denied (key)           | ProblemCard, Open Settings (exists)                                                                                                                                                            | CameraPermissionScreen, Cookie hero                    | Open Settings           |
| Inbox refresh problem (key)   | glass banner at list top, 28pt (exists, restyled)                                                                                                                                              | `RefreshProblem` card in `secondaryContainer` (exists) | Try again               |
| Paused send (key)             | row "Send paused · Tap to retry" + warning toast                                                                                                                                               | Needs attention card, Retry/Dismiss                    | Retry                   |
| Partial delivery (key)        | toast "Delivered. avery needs to update whisp." + row needs update                                                                                                                             | Snackbar + row                                         | none                    |
| Startup locked / failed       | LaunchView ProblemCard over mesh (exists)                                                                                                                                                      | ErrorPane (exists)                                     | existing                |
| Group, nothing new            | group name and member strip, "No new whisps", "Whisps from climbing crew show up here until you open them."                                                                                    | StatusPane                                             | Send to group           |
| Outbox empty                  | `paperplane` "Nothing sending" (exists)                                                                                                                                                        | same                                                   | none                    |
| Blocked empty                 | `hand.raised` "No blocked accounts" (exists)                                                                                                                                                   | `blocked_empty` (exists)                               | none                    |
| Notifications off             | `bell.slash.fill` + Open Settings                                                                                                                                                              | Sunny tile + Open Settings                             | Open Settings           |

---

## 7. Motion

### 7.1 iOS motion table

| Moment                  | Spec                                                 | Reduce Motion         |
| ----------------------- | ---------------------------------------------------- | --------------------- |
| Tab switch              | system                                               | system                |
| Rail entry              | `NewRail.entrance`, y 12 to 0, opacity 0 to 1, 40 ms | none, in place        |
| Rail item leaves        | `.scale(0.6) + .opacity`, siblings `.snappy`         | fade                  |
| Hearth intensity change | `.smooth(duration: 0.8)`                             | instant               |
| EmberRing               | rotate 6 s/turn at 30 fps; halo breathe 2.4 s        | static, full halo     |
| Status sending to sent  | arrow rises 3pt and returns in 280ms                 | none                  |
| Count change            | `.numericText()`                                     | crossfade             |
| Shutter press           | scale 0.92, `.snappy(0.2)`                           | none                  |
| Record start            | disc to rounded square, `.bouncy(0.35)`              | instant               |
| Shutter to send         | `glassEffectID("primary")`, `Motion.glass`           | fade                  |
| Recipient select        | check `Motion.pop`; chips `Motion.glass`             | fade                  |
| Send                    | compress 0.9 80 ms, plane out 260 ms                 | fade                  |
| Viewer open             | `.zoom`                                              | system cross-dissolve |
| Decrypt ring            | 2.6 s/turn                                           | static                |
| Reveal                  | blur 24 to 0, scale 1.04 to 1, 450 ms `.smooth`      | 200 ms fade           |
| Burn                    | 0.6 s `.easeIn` shader                               | 200 ms fade           |
| Fuse spark              | opacity flicker 140 ms                               | hidden                |
| Accessory done          | `.replace.magic` to checkmark, hold 1.2 s            | `.replace`            |
| Sign-in ignition        | scale 0.6 to 1, halo 600 ms                          | static                |

### 7.2 Android motion table

| Moment            | Spec                                                                                                       | Animations off |
| ----------------- | ---------------------------------------------------------------------------------------------------------- | -------------- |
| Top-level switch  | `fadeIn(defaultEffects) + scaleIn(0.96)` / `fadeOut(fastEffects)`                                          | cut            |
| Push / pop        | `slideInHorizontally { it / 4 } + fadeIn(defaultEffects)` togetherWith `fadeOut(fastEffects)`; pop mirrors | cut            |
| Predictive pop    | scale 1 to 0.9, corners 0 to 28dp following progress                                                       | system         |
| Nav bar on camera | `slideOutVertically` + fade, `defaultSpatialSpec`                                                          | cut            |
| Unread cookie     | rotation 14 s linear, only visible                                                                         | static         |
| Rail tap          | Cookie9 to Circle 300 ms `defaultSpatialSpec`                                                              | snap           |
| Delivered pulse   | Circle, SoftBurst, Circle 450 ms                                                                           | none           |
| Shutter           | press Cookie9 squish `fastSpatialSpec`; record Square morph                                                | snap           |
| Recording ring    | `CircularWavyProgressIndicator`, amplitude 1                                                               | linear ring    |
| Shutter to FAB    | shared bounds, `defaultSpatialSpec`                                                                        | crossfade      |
| Select recipient  | Circle to Cookie9 `fastSpatialSpec`                                                                        | snap           |
| Send CTA          | label to LoadingIndicator to Check on SoftBurst (400 ms)                                                   | instant check  |
| Viewer arrival    | shared element avatar                                                                                      | crossfade      |
| Bloom reveal      | MorphShape scale, `slowSpatialSpec` about 550 ms                                                           | instant        |
| Burn              | AGSL 600 ms (API 33+), else fallback                                                                       | 200 ms fade    |
| Sign-in flame     | rises in once, `slowSpatialSpec`                                                                           | static         |

---

## 8. Haptics

| Interaction                 | iOS (`.sensoryFeedback`)                       | Android (`WhispHaptics`)              |
| --------------------------- | ---------------------------------------------- | ------------------------------------- |
| Tab / top-level change      | `.selection` (exists)                          | `SegmentTick`                         |
| Shutter photo               | `.impact(weight: .medium)` (exists)            | `Confirm`                             |
| Record start / stop         | `.start` (exists) / `.stop`                    | `LongPress` / `GestureEnd`            |
| Every 10 s recording        | `.impact(weight: .light, intensity: 0.5)`      | `SegmentTick`                         |
| Last 3 s / max duration     | `.warning`                                     | `Reject`                              |
| Zoom stop / continuous      | `.selection` / `.levelChange`                  | `SegmentTick` / `SegmentFrequentTick` |
| New whisp arrives on camera | `.impact(weight: .light, intensity: 0.5)`      | `ContextClick`                        |
| Select / deselect recipient | `.selection` (exists)                          | `ToggleOn` / `ToggleOff`              |
| Send queued                 | `.success`                                     | `Confirm`                             |
| Delivered (row visible)     | `.success`                                     | `Confirm`                             |
| Partial delivery / paused   | `.warning`                                     | `Reject`                              |
| Failure                     | `.error`                                       | `Reject`                              |
| Viewer reveal               | `.impact(flexibility: .soft, intensity: 0.6)`  | `Confirm`                             |
| Viewer advance              | `.selection` (exists)                          | `SegmentTick`                         |
| Burn starts                 | `.impact(flexibility: .solid, intensity: 0.4)` | `GestureEnd`                          |
| Reply                       | `.impact(weight: .medium)`                     | `Confirm`                             |
| Swipe action threshold      | system                                         | `GestureThresholdActivate`            |
| Pull to refresh             | `.impact(weight: .light)`                      | system                                |
| Save to Photos              | `.success`                                     | `Confirm`                             |
| Sign-in success / failure   | `.success` / `.error`                          | `Confirm` / `Reject`                  |

Rules: never on scroll; never for updates the user is not looking at; every haptic pairs with a visible change.

---

## 9. Accessibility rules

1. **Contrast**: all text meets 4.5:1 against its actual background (tokens in section 2 are computed). No label sits on a fill it cannot read on. On media, text sits on glass or a scrim (exists).
2. **Color independence**: unread is ring + bold name + count + "New whisp" text; video is the same accent + `play` glyph + "New video"; seen is hollow glyph + ash text; failed is red + icon + text; needs update is desaturation + badge + text.
3. **Dynamic Type / font scale**: every key screen works at AX5 (iOS) and font scale 2.0 (Android). At accessibility sizes (`dynamicTypeSize.isAccessibilitySize` / `fontScale >= 1.5`) the New rail becomes a vertical "New" section of full-width rows, the Recent row in the send sheet becomes rows, and button pairs stack. Camera chrome stays clamped at `...accessibility2` (exists). Rows use minimum heights only.
4. **VoiceOver / TalkBack labels**:
   - Rail item: "maya, 3 new whisps", hint "Opens the whisps. Each can be viewed once."
   - Rows: combined label (exists) + streak ("41 day streak, ending soon" when at risk) + custom actions Send whisp, Retry (paused), More.
   - Hearth pill: "3 new whisps from maya, theo and dave".
   - Review CTA: "Send to maya and theo" (exists pattern).
   - Viewer: announce "Photo from alice, whisp 2 of 3" on reveal (`AccessibilityNotification.Announcement` / `liveRegion = Polite`); double-tap or magic tap advances; escape (two-finger Z) closes; custom actions Next, Reply, Close.
   - Send sheet: selected trait / `stateDescription` "Selected" (exists).
   - Decorative rings, halos, mesh, shader layers, spark: hidden.
5. **Reduce Motion / animations off**: sections 7.1 and 7.2. No rotation, orbit, breathe, stagger, bloom or burn; zoom falls back to the system cross-dissolve.
6. **Reduce Transparency / Increase Contrast**: iOS glass becomes opaque automatically; custom glows drop to 0 and the hearth becomes a flat band. Increased contrast swaps `signalInk` and `ash` and thickens rings to 4pt. Android high-contrast schemes are rollout work; until then rings use 4dp when `UiModeManager.contrast > 0` (API 34+).
7. **Targets**: 44pt / 48dp minimum; rail avatars and shutter are larger.
8. **Haptics** are never the only feedback.

---

## 10. Dark mode

- iOS: chrome follows the system. Camera, review, send sheet, viewer, sign-in and launch are always dark (exists, sign-in newly forced). Dark Friends and Profile use `systemGroupedBackground` with `hearth.dark` behind the header.
- Android: whisp's brand-neutral dark scheme (dynamic color moves only the accent). Camera, review, send sheet and viewer are a forced dark scope. The hearth is a faint graphite lift in dark.
- Both: dark spends less accent (section 0.3): thinner unread rings, faint halos, accent text only on status words.
- Goldens re-recorded light and dark for: Friends (rail + all statuses), send sheet, viewer (frozen reveal frame), sign-in, camera review, empty Friends.

---

## 11. Build plan

### 11.1 Key flows, in order

0. **Foundation** (both): tokens (2.1, 2.2), `Motion` / `LocalReduceMotion`, snapshot freeze (2.7), status grammar (3.1), `EmberRing` / `EmberAvatar` (3.2), avatar fallback and person glyph (3.3), badges (3.4), `WhispHaptics` (Android).
1. **App shell and navigation** (5.1): iOS Add menu, accessory restyle, `viewerSource` + namespace, `.sidebarAdaptable`; Android `NavigationSuiteScaffold`, three top-level stacks, no back arrows, transparent bar on camera, predictive back, notification routes.
2. **Friends / home with all friend states** (5.3): hearth, New rail, rows, swipe, footer card, empty and loading.
3. **Camera** (5.4): hearth pill, shutter states, zoom control, wavy ring (Android).
4. **Capture review** (5.5): send capsule in the shutter spot (iOS), neutral toolbar + near-white send FAB with shared bounds (Android), discard burn.
5. **Send sheet** (5.6): Recent row, thumbnail, selection states, CTA motion, empty action.
6. **Viewer, photo and video** (5.7): zoom / shared element, decrypt ring, reveal / bloom, fuse, burn, Reply, failure states.
7. **Sign in** (5.2): ignition and hero morph, in-progress states.

Each step lands as small commits; goldens for the touched screens are re-recorded in the same step and each new image is inspected. New goldens to add: `friends_rail` (iOS + Android), `friends_rail_dark`, `review_target`, `send_sheet_recent`, `send_sheet_empty`, `viewer_opening`.

Cut order if time runs short (last cut first): Android bloom (keep the shared avatar), burn on advance (keep burn on last), sign-in hero morph (keep a static Cookie12), iOS context-menu preview.

### 11.2 Follow-up rollout

- Onboarding: iOS glass step cards with drawOn symbols and `.blurReplace`; Android pager with a morphing hero (Cookie9, Clover8, Sunny, Cookie12) and a wavy step indicator; the accent glow grows brighter per granted permission.
- Groups: group screen (zoom header, member strip, inbox rows, bottom `safeAreaBar` "Send to group" / `ExtendedFloatingActionButton`), create group (two steps with a live avatar preview), group settings, add members.
- Profile and settings: stretchy Discord banner header, stat tiles (friends, groups, longest streak), Settings-style symbol tiles; Devices, Blocked, Encryption recovery, Notifications, Account, Outbox.
- Add friends and requests: Add morphs to Requested; Accept / Decline as connected ButtonGroup (Android); request accepted slides into Friends.
- Friend profile sheet, report and block flows restyled.
- Android adaptive list-detail (`material3-adaptive-navigation3`, version-aligned with material3 1.5.0 and navigation3 1.2.2). (iPad's `NavigationSplitView` for Friends shipped; see 13.2.)
- Android medium and high contrast schemes (shipped: whisp's contrast schemes step the same roles).
- Custom `whisp.flame` SF Symbol with Draw annotations (needs the SF Symbols app); until then the image asset.
- Core Haptics patterns (iOS) and vibration compositions (Android) for reveal and burn.
- Send flight, swipe-up to reply in the viewer, hold to pause video.
- Camera face shelf with arming (Ember Loop), as an opt-in experiment with review always shown.
- Delivered SoftBurst pulse on group rows; iOS outbox rows with thumbnails.

---

## 12. Open issues (no core changes required)

- No live presence data exists; nothing in the UI may imply someone is online.
- `FriendActivity.Sent.opened` has no `openedAt`, so the sent-to-opened transition animates only when observed live.
- `GroupMemberAvatar.name` is `nil` for non-friends; the UI shows a person glyph. Server-provided display names for all members would improve group avatars.
- The camera hearth pill needs sender avatars for unread direct whisps; these come from `Friend` rows with `unreadCount > 0` and stranger rows already built by `FriendRows`, so no new data.

---

## 13. iOS implementation notes

What shipped in `apps/ios` for the key flows, and where it departs from the text above.

- **Tokens** live in `DesignSystem/Theme.swift` as code (light, dark and Increase Contrast resolve through a `UIColor` provider), not color sets. `AccentColor` is ink (`primary`, `#212124` light, `#E4E4E8` dark): every default prominent button and the selected tab label are monochrome. The accent (`Theme.signal`, from `Accent.current`) is only for rings, halos, count fills and "New whisp" ink.
- **Motion** is `DesignSystem/Motion.swift` (`Motion.*` tokens, `AmbientClock`, `\.motionFrozen`, `\.isStill`). `SnapshotTests.render` freezes motion.
- **Burn** is not a Metal shader: Xcode 26 ships without the Metal toolchain, and requiring it would add a CI download step. `BurnEffect.swift` masks the whisp with one ragged front (`BurnFront`, a path with a height per x: a slow swell, teeth and grain of value noise) that rises from the bottom, so the burn is always a single front, never patches. Just below the surviving edge: a 3.5 pt char rim, then white-hot and flare lines added (`plusLighter`) to whatever is beneath (the next whisp or the sender backdrop) over a soft ember glow, a few deterministic sparks rising from the front, and an 18 pt upward drift. Same timings and fallbacks as 3.7.
- **Banding**: dark mesh and radial gradients posterize in 8 bits. `AmbientBackground` blends in extended range (`drawingGroup(colorMode: .extendedLinear)`) and lays `Grain` (a seeded 128 px black and white noise tile, about 3.5 percent) over it; `.dithered()` does the same for a single gradient shape such as the sign-in halo. Sign-in uses a calm smoke and dusk mesh; its only hot spot is the halo centered on the mark.
- **Sign in** pins the encrypted capsule and the Discord button in a bottom safe-area inset, so they are on screen at every text size while the hero and notices scroll. The mark drops to 56 pt at accessibility sizes.
- **Rows** are 75 pt: the ringed 52 pt avatar (63 pt frame) plus 6 pt row insets (`FriendRowView.insets`). The failed mark is a 3 pt capsule inside the row's leading edge, inset 12 pt top and bottom, so it never meets a card corner. The failed ring shakes only on a live change to failed, never on appear.
- **Face piles** cut each face behind out 1.5 pt around the one in front (a `destinationOut` mask), so overlaps read on glass. Faces under 28 pt show one initial. The camera pill shows the Friends badge's count (direct and group whisps), its faces are who's waiting (direct senders newest first, then groups), each ringed in its newest whisp's color, and a tap opens all of them oldest first.
- **Send notices** carry a tone: paused and partial deliveries fire `.warning`, failures `.error`. They sit above the tab bar (and the outbox accessory) on Friends and Profile, and at the top on the camera (see 13.2).
- **iPad**: Profile keeps a 640 pt column via `contentMargins`; Friends is a list beside a detail (13.2).
- **Groups** open with a zoom out of the row's faces, the group name and member count above a single strip of members, a glass "No new whisps" card when nothing waits, and Send a whisp pinned at the bottom.
- **Viewer**: the fuse row keeps its height when hidden; the header face fades in after decrypting; the footer hint is quiet regular glass (never tinted, never a button) and Reply the only prominent control; failure cards make Reply the prominent button. Spark stops on failed items.
- **Zoom sources** (`viewerSource(_:cornerRadius:)`) must clip to at most half the view's height, or the source draws nothing; a source inside a `glassEffect` also hides its content, so the camera hearth pill registers outside its glass.
- **Recording** keeps the shutter in place as the tab bar hides. Review uses the bottom safe area for the tools and Send.
- **Rail counts** only direct inbox items (what a tap can open). The rail is held while the viewer is up, until its cover has finished dismissing (`Router.isViewerUp`), so the zoom returns into the same face, then the viewed face scales out.
- **Demo media**: Debug builds read real photos and videos from `WHISP_DEMO_MEDIA` or `-WhispDemoMedia <dir>` for renders. Nothing is bundled.
- At accessibility sizes the New rail becomes full-width rows with a leading "Send whisp" swipe and a matching accessibility action, and its counts say "video" when the newest is a video.
- Not built yet from the key flows: the zoom capsule offers 1x and 2x only (the capture engine uses the wide camera, so there is no 0.5).

### 13.1 iOS rollout notes

- **Send sheet**: opens at the large detent (medium stays available to peek at the capture), so Recent, Groups and Friends are all above the selection bar; on iPad it is a form sheet (`presentationSizing(.form)`). Recent and Groups keep the order they opened with until the sheet is gone, so a send that changes streaks or activity never reshuffles faces while it dismisses.
- **Review Send under the sheet**: hidden without animation the moment the sheet is asked for and faded back only in the sheet's `onDismiss`. The earlier fade ran while the sheet slid in, so the tinted glass showed through as a tinted band for the length of the slide; renders only ever caught the settled state, which is why it was missed. Check sheet transitions frame by frame from a device recording.
- **Rail and rows**: the New rail is for what is new, so every face (a person's or a group's) opens its whisps in the viewer, zooming out of that face. Rows are places: a friend row keeps the key-flow rule (unread opens, otherwise compose), and a group row always opens the group screen, where its whisps are listed.
- **Tab badges** use the personal accent with white digits on iPhone. Apply the color directly to the badged item. The iPad floating tab bar and sidebar use system colors.
- **Tab changes** keep the same Liquid Glass bar. Dragging tracks the finger linearly. On release, the page glides toward the chosen edge using the pan velocity and remaining distance. Reduce Motion skips the slide. The camera controls use dark appearance locally. Leaving Camera stops its session and preserves the zoom for the next visit. Flipping cameras starts at 1×. Profile keeps the signed-in account's loaded details and images across visits, with pull to refresh available.
- **iPad** supports every orientation and no longer sets `UIRequiresFullScreen` (multitasking requires all four orientations). iPhone stays portrait. Profile keeps a 640 pt column with the large title moved into it (`ColumnTitle`) so it lines up with the cards; Friends is a split view (13.2). In portrait the review's Send is capped at 440 pt; in landscape it sits at the trailing edge (13.2). The viewfinder and captures rotate with the interface orientation (`CameraRotation`, the `AVCaptureVideoOrientation` mapping).
- **Group faces** on both platforms use the first two members by ID, prioritizing known members. The back face sits at the upper left, the front face at the lower right, and the unread count at the upper right. Each face spans 65 percent of the pair's width, with a 2 pt/dp cutout around the front face. Inside a ring, the pair uses 86 percent of the available width. Chips under 36 pt/dp show a group glyph.
- **Avatars** show the photo wherever the core provides a URL (friends, group members, the account, Discord profiles, search results, blocked accounts) and the lit monogram otherwise. `FriendRequest` and `InboxItem` carry no image, so requests and strangers always show the monogram.
- **Rollout screens**: Profile has a banner hero (Discord banner or accent, else the person's own blurred photo or avatar mesh) that stretches on pull, stat tiles (friends, groups, top streak) and Settings-style symbol tiles; Sending counts only pending work ("2 sending, 1 paused", "All sent"). Settings screens, the friend profile sheet, Add Friends (invitation with your shareable username, skeleton and no-match states, Add morphing into Requested, Accept beside Decline), groups (hero with name and member strip, "Send to <group>"), create group (two steps with a live face preview), Add Members, report, and onboarding (glass step cards whose symbols draw on, an ember floor that brightens per permission granted) share `EmptyState`, `SettingsTile` and `ProfileHero`.

### 13.2 iOS as shipped (December 2026)

What `apps/ios` does today where the sections above are silent or say otherwise.

- **Burn front**: a path, not a luminance threshold (13). `BurnFront` is a height per x, so the burn is always one front climbing from the bottom; its profile shifts as it climbs because the noise is sampled at the front's height.
- **Open ahead**: `ViewerModel` opens the next whisp as soon as the current one is on screen, so a tap can claim it while the old one burns. Opening ahead consumes nothing. Keep at most one plaintext ahead and release it on close or when the viewer moves past it. Acknowledge once from `didDisplay`.
- **Camera pill counts**: the pill shows the same number as the Friends badge (direct and group whisps) and a tap opens all of them, oldest first, zooming from the pill. Its faces and its VoiceOver label come from `AppModel.waitingPeople`: direct senders newest first, then groups; people by first name, groups by their whole name ("maya, priya and climbing crew", or "maya, theo and 3 others").
- **Send notices on the camera**: a notice takes the hearth pill's place at the top leading corner and morphs back into it; in review it drops in from the top center. Never at the bottom, where the shutter and Send are.
- **Notice clock**: a notice's timer, announcement and haptic start only once the send sheet is gone (`toastLifecycle(isVisible:)`), so a notice raised while the sheet dismisses gets its full time on screen.
- **Viewer hint**: "Viewing once · tap for next" (or "tap to close" on the last) is a footnote label on quiet regular glass, hidden from VoiceOver; Reply is the only prominent control.
- **Rail held**: the New rail freezes its order from the moment the viewer is asked for until the cover has finished dismissing (`Router.isViewerUp`, cleared in the cover's `onDismiss`), with live counts, so the zoom lands in the face it left; then viewed faces scale out and the rest close the gap.
- **Rail header and entrance**: "New" is drawn inside the rail's row (`NewRail.Header`, set and spaced like a list section header), not as a section header, which UIKit updates on its own and showed over an empty rail. The entrance (y 12 to 0, opacity 0 to 1, `.bouncy(duration: 0.4)`, 40 ms stagger, six deep) runs on a clock started when the rail's cell is first committed in a window (`NewRail.elapsed`, `OnScreenSince`), not when SwiftUI builds the rail and not from `task` / `onAppear`, which a list cell on iPad can get late. The rail's cell is laid out in the same pass as the rows; on the simulator that first pass takes about a second (a Time Profiler trace puts about 40% of it in the Swift runtime's first protocol conformance lookups for each view type), and a clock started at creation had played the stagger before the cell was drawn. The header always comes in with the first face. Reduce Motion and snapshots show it in place.
- **Profile photos**: `AvatarImages` is one cache for every face: decoded images in memory (`NSCache`, 300) and the downloaded bytes on disk (`Caches/avatars`, one file per URL). A face already loaded anywhere draws its photo on its first frame (the send sheet after Friends never flashes monograms); friends' and group members' photos are fetched as soon as the lists arrive. A disk copy older than a day is shown and fetched again behind it. A photo that fails to load leaves the monogram and is tried again next time. Profile banners (the blurred photo and the Discord banner) and Discord cosmetics (avatar decoration, nameplate, server tag badge) load through the same cache (`CachedImage`), never `AsyncImage`, so reopening a profile draws them on its first frame.
- **iPad Friends**: a `NavigationSplitView`: the list column (360 to 420 pt, ideal 400) beside a detail. The detail opens groups (with the list as the way back, no back button). With nothing open it is a designed home under the same hearth as the list, never "Pick a group": with whisps waiting, the waiting faces (64 pt, ringed by kind), "N new whisps", "From maya, theo and 2 others. Each can be viewed once.", **View whisps** (opens everything oldest first, zooming from the faces) and **Open Camera**; with nothing waiting, the mark over a breathing halo, "All caught up" and **Open Camera**. In landscape the tab sidebar, list and detail read as three deliberate columns with the hearth running across the list and detail.
- **iPad landscape camera**: the shutter sits at the trailing edge, vertically centered, with flash and flip centered above it in the same column, as in the system Camera. After capture, the editing tools and Send move to the bottom center in both orientations. Review and recording are full bleed on iPad as on iPhone: the camera hides the tab bar (`toolbarVisibility`), and `MainTabView` hides the landscape tab sidebar too (`TabSidebarHidden`, through the `UITabBarController`), since the sidebar ignores `toolbarVisibility`. It comes back with the idle camera, unless the person had closed it.

## Device feedback, 2026-12-09 (Pixel 8 Pro)

These decisions supersede the matching details above.

- **Android phones swipe between Friends, Camera and Profile** (the Expo app's top tabs): `Route.Home` hosts a `HorizontalPager` of the three roots, and what they push sits on top. The navigation bar (`FloatingNavBar`) stays put over the pager. On Friends and Profile it is a frosted floating capsule: a 32dp blur of the page under it (Kyant's Backdrop) behind a 55% `surfaceContainer` tint, a level-2 elevation shadow and a hairline `outlineVariant` edge, 20dp in from the sides and 10dp above the gesture inset. The pages run under it and pad their lists to clear it (`LocalBarOverlap`). On the camera the capsule is gone and the white tabs sit on the viewfinder; it fades and settles in (94% to 100%) as the pages turn away. The tabs never move. A `secondaryContainer` selector the size of a tab rides the pager's position, stretches a little with its speed and swells 6% with a pressed state layer under a finger, also on the current tab; on the camera it rests hidden and shows while the pages move or the bar is touched. Inside the selector the glyphs are filled and bright, outside outlined and dim, so a glyph changes as the selector's edge crosses it. Dragging along the bar turns the pages. The bar's height is computed (tabs plus gesture inset), not measured, and the app reads window insets from its root, so the camera's shutter is placed right on its first frame; the shutter also ignores the keyboard inset. Chosen on device from prototypes (Material, Haze frosted and glass, a liquid-glass lens): glass read as iOS, a bar over the camera as obtrusive. The viewfinder takes pinches only, so one-finger swipes on the camera turn pages; it slides away only while recording, in review and in the viewer. On both platforms, swipe right on a friend for History. Tap and long-press keep their actions. iOS also keeps the leading Send swipe on groups. Wide windows keep the rail and list-detail panes.
- **Headers**: Friends uses a small pinned `TopAppBar` with the "N new whisps" subtitle; Profile has no bar (its card heads the page and scrolls with it) and no refresh button (pull to refresh); settings pages use a small bar.
- **Icons**: settings rows show plain icons, as Android settings lists do. Small icon chips are circles; the expressive shapes stay on avatars, empty states and the streak.
- **Encryption**: every whisp is end-to-end encrypted, so no screen says so. Only a post-quantum downgrade shows a line.
- **Few-friends footer**: only with no friends.
- **Discard**: your own capture just goes, no burn or fade, on both platforms.
- **Captions** (Android): the Expo look iOS already had, regular 18dp text with 6dp padding on 60% black. Tap a caption to edit it or tap the text button to add another. Done sits at the top while typing.
- **Sign-in in progress** (Android): the button folds to a circle of progress, as on iOS, with "Finish signing in with your browser" and Cancel beneath.
- **Banners**: animated Discord banners play (animated WebP from the core, Coil's animated decoder on Android, ImageIO frame by frame on iOS; still under Reduce Motion) and load at sign-in.
- **Blocked accounts**: no loading placeholder.
