# whisp Warrant Canary

The raw clearsigned canary lives at `apps/nextjs/public/canary.asc.txt` (served
at `https://whisp.chat/canary.asc.txt`) and the armored public key lives at
`apps/nextjs/public/pgp.asc` (served at `https://whisp.chat/pgp.asc`).

## Recommended key setup (YubiKey / hardware token)

Avoid keeping the canary signing private key as a plain file on an everyday
laptop or on any server:

1. Install GnuPG: `brew install gnupg pinentry-mac`
2. Generate an offline primary PGP key (`ed25519` certify-only) plus a separate
   signing subkey (`ed25519` sign-only).
3. Back up the primary key and revocation certificate to encrypted offline
   storage (never on a server or in git).
4. Move the signing subkey onto a hardware security key (such as a YubiKey 5
   with OpenPGP smart card support) via `gpg --edit-key` -> `keytocard`, and
   require physical touch for signing (`ykman openpgp keys set-touch sig on`).
5. Export the public key into the repo:

   ```sh
   gpg --armor --export <KEY_FINGERPRINT> > apps/nextjs/public/pgp.asc
   ```

## Quarterly renewal

On January 1, April 1, July 1, and October 1, plug in your hardware key and run:

```sh
WHISP_CANARY_KEY=<KEY_FINGERPRINT> ./tooling/canary/sign-canary.sh
```

The script fetches the latest Bitcoin block height and hash as a freshness
proof, sets a 95-day validity window, clearsigns the statement with SHA-512,
and verifies the signature before writing `apps/nextjs/public/canary.asc.txt`.
Commit and push the signed file to `main` so both `whisp.chat` and GitHub
commit history update together.

## Signing from a phone (YubiKey 5C NFC)

Because the signing subkey lives on a YubiKey 5C NFC, you can also sign from
your phone if you are away from your desktop:

- **Android:** OpenKeychain supports OpenPGP smart cards over NFC and USB-C.
- **iOS:** PGPony and iPGPhone support OpenPGP smart card signing over NFC and
  USB-C via the YubiKey iOS SDK.

Clearsign the draft statement by tapping the YubiKey, then paste the signed
output into `apps/nextjs/public/canary.asc.txt` via the GitHub mobile app or
web UI and commit to `main`.
