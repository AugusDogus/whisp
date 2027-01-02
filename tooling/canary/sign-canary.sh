#!/usr/bin/env bash
set -euo pipefail

# Signs apps/nextjs/public/canary.asc.txt with a local or YubiKey-backed GPG signing key.
# Usage:
#   WHISP_CANARY_KEY=<key-fingerprint-or-id> ./tooling/canary/sign-canary.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT_FILE="${ROOT_DIR}/apps/nextjs/public/canary.asc.txt"
KEY_ID="${WHISP_CANARY_KEY:-}"

if ! command -v gpg >/dev/null 2>&1; then
  echo "Error: gpg is not installed. Install with: brew install gnupg" >&2
  exit 1
fi

if ! command -v curl >/dev/null 2>&1; then
  echo "Error: curl is required to fetch the latest Bitcoin block freshness proof." >&2
  exit 1
fi

if [[ -z "${KEY_ID}" ]]; then
  echo "Error: set WHISP_CANARY_KEY to your OpenPGP signing key ID or fingerprint." >&2
  echo "Example: WHISP_CANARY_KEY=0123456789ABCDEF ./tooling/canary/sign-canary.sh" >&2
  exit 1
fi

PUBLISHED_UTC="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
if date -u -v+95d +"%Y-%m-%dT%H:%M:%SZ" >/dev/null 2>&1; then
  EXPIRES_UTC="$(date -u -v+95d +"%Y-%m-%dT%H:%M:%SZ")"
else
  EXPIRES_UTC="$(date -u -d "+95 days" +"%Y-%m-%dT%H:%M:%SZ")"
fi

BTC_HEIGHT="$(curl -fsSL https://mempool.space/api/blocks/tip/height)"
BTC_HASH="$(curl -fsSL https://mempool.space/api/blocks/tip/hash)"

FINGERPRINT="$(gpg --list-keys --with-colons "${KEY_ID}" | awk -F: '/^fpr:/ { print $10; exit }')"
if [[ -z "${FINGERPRINT}" ]]; then
  echo "Error: could not resolve GPG fingerprint for '${KEY_ID}'." >&2
  exit 1
fi
FORMATTED_FPR="$(echo "${FINGERPRINT}" | sed 's/.\{4\}/& /g; s/ $//')"

TMP_DRAFT="$(mktemp)"
TMP_SIGNED="$(mktemp)"
trap 'rm -f "${TMP_DRAFT}" "${TMP_SIGNED}"' EXIT

cat > "${TMP_DRAFT}" <<EOF
whisp Warrant Canary
Published: ${PUBLISHED_UTC}
Expires: ${EXPIRES_UTC}
Bitcoin block: ${BTC_HEIGHT} ${BTC_HASH}
Signing key: ${FORMATTED_FPR}

As of the timestamp above, whisp (whisp labs LLC) states that:

1. We have NOT received any National Security Letters (NSLs), FISA orders,
   or other classified requests for user information.
2. We have NOT received any gag order prohibiting us from disclosing a
   government request for user data or from updating this statement.
3. We have NOT been compelled to weaken, backdoor, or escrow keys for
   whisp's post-quantum MLS end-to-end encryption, attachment encryption,
   or client binaries.
4. No third party has been granted covert access to whisp servers,
   signing keys, or source code repositories.

This statement is scheduled to be re-signed quarterly (January 1, April 1,
July 1, and October 1) and becomes void after ${EXPIRES_UTC}.

Public key: https://whisp.chat/pgp.asc
History:    https://github.com/AugusDogus/whisp/commits/main/apps/nextjs/public/canary.asc.txt
EOF

echo "Signing canary with key ${FORMATTED_FPR} (touch your hardware key if prompted)..."
gpg --local-user "${KEY_ID}" --digest-algo SHA512 --clearsign --output "${TMP_SIGNED}" "${TMP_DRAFT}"
gpg --verify "${TMP_SIGNED}"

mv "${TMP_SIGNED}" "${OUT_FILE}"
echo "Updated ${OUT_FILE}."
echo "Next step: commit and push apps/nextjs/public/canary.asc.txt to main."
