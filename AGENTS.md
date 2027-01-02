# AGENTS.md

Instructions for AI coding agents working with this codebase.

## Branding

Use lowercase **whisp** in user-facing text, app names, and brand references, including at the start of sentences. Preserve existing code identifiers and native module names.

## Physical phone testing

- After changing native app behavior, build, install and test the updated **whisp dev** app on the paired iPhone and Pixel before handing work back. This is standing authorization for both platforms, including for shared core changes. Do not wait for a separate request or ask again for routine dev installs and tests.
- Verify the artifact and installed identifier (`whisp.chat.dev`) and build number on each phone. Update in place. Use isolated test accounts and sample media for camera, save and cross-device delivery tests. Discard idle test captures in **whisp dev** as needed for updates without asking. Never interrupt active use, discard drafts in regular whisp or send to real contacts.
- Exercise the changed flows on the phones. If one is locked, disconnected or busy, continue on the other and retry before finishing. Report actual installs, tests and remaining blockers separately. Simulator or unit tests alone do not count as physical verification.

## Merging

- When the user asks for a change and its PR is green, verified, and non-breaking for existing users, merge it directly without asking for a second confirmation.
- Still ask before merging if there are unresolved design/legal/policy decisions, breaking migrations, public production store releases, or failing checks.

## Native beta releases

- Ship verified native changes on `main` to all current testers automatically. Google Play open testing and TestFlight, including Public Beta review, are already authorized. Do not ask again for each beta build or store update.
- Every new native release gets a higher visible version, including single-platform hotfixes. The Release workflow increments the patch automatically. Change the shared base in `apps/Version.xcconfig` only for a new minor or major. Retry failed uploads on the original run.
- Use the existing listings, signing identities and release workflow. Keep public production launches separate and require explicit approval for them.
- Update regular whisp on physical phones only through Google Play or TestFlight. If a build has not reached a phone, wait for the store. Never sideload over a store install, uninstall it, or clear its data to force an update.
- Report store availability separately from upload success. Check the installed build on the phone before claiming it has updated.

<!-- opensrc:start -->

## Source Code Reference

Source code for dependencies is available in `opensrc/` for deeper understanding of implementation details.

See `opensrc/sources.json` for the list of available packages and their versions.

Use this source code when you need to understand how a package works internally, not just its types/interface.

### Fetching Additional Source Code

To fetch source code for a package or repository you need to understand, run:

```bash
npx opensrc <package>           # npm package (e.g., npx opensrc zod)
npx opensrc pypi:<package>      # Python package (e.g., npx opensrc pypi:requests)
npx opensrc crates:<package>    # Rust crate (e.g., npx opensrc crates:serde)
npx opensrc <owner>/<repo>      # GitHub repo (e.g., npx opensrc vercel/ai)
```

<!-- opensrc:end -->
