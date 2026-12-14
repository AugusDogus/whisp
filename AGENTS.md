# AGENTS.md

Instructions for AI coding agents working with this codebase.

## Branding

Use lowercase **whisp** in user-facing text, app names, and brand references, including at the start of sentences. Preserve existing code identifiers and native module names.

## Native beta releases

- Ship verified native changes on `main` to all current testers automatically. Google Play open testing and TestFlight, including Public Beta review, are already authorized. Do not ask again for each beta build or store update.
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
