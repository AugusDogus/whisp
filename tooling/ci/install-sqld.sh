#!/usr/bin/env bash
# Installs a pinned, checksum-verified sqld (libsql-server) for tooling/native-dev.
# Usage: tooling/ci/install-sqld.sh [install dir]   (default: $RUNNER_TEMP/sqld, or ./sqld outside Actions)
# Puts the install dir on GITHUB_PATH when running in GitHub Actions.
set -euo pipefail

version=0.24.31
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) triple=x86_64-unknown-linux-gnu sha=edc6e17188d7f2e7c6a76eb7ea21f57f4f90fd49578f16a3884fe433e9ecbd84 ;;
  Linux-aarch64) triple=aarch64-unknown-linux-gnu sha=b4d5ba7a057f83295606edbdf2433e3c90f3f63f4cbcffa6cd58552d5b9f7323 ;;
  Darwin-x86_64) triple=x86_64-apple-darwin sha=13a250781c44210428b4c995d53c05374949b096e0c8fb6cd6dd1e21190cc016 ;;
  Darwin-arm64) triple=aarch64-apple-darwin sha=575b60f7eb47751ffebfe1520756696585649f0d091e7b0268af4ef290fc6ed3 ;;
  *)
    echo "error: no pinned sqld $version build for $(uname -s) $(uname -m). Add its checksum to $0." >&2
    exit 1
    ;;
esac

dest="${1:-${RUNNER_TEMP:-$PWD}/sqld}"
archive="libsql-server-$triple.tar.xz"
url="https://github.com/tursodatabase/libsql/releases/download/libsql-server-v$version/$archive"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

echo "==> Downloading sqld $version ($triple)"
curl --fail --silent --show-error --location --retry 3 --output "$work/$archive" "$url"
if command -v sha256sum >/dev/null; then
  actual="$(sha256sum "$work/$archive" | cut -d' ' -f1)"
else
  actual="$(shasum -a 256 "$work/$archive" | cut -d' ' -f1)"
fi
if [[ "$actual" != "$sha" ]]; then
  echo "error: $archive checksum mismatch (expected $sha, got $actual). Nothing was installed." >&2
  exit 1
fi

tar -xJf "$work/$archive" -C "$work"
mkdir -p "$dest"
install -m 0755 "$work/libsql-server-$triple/sqld" "$dest/sqld"
"$dest/sqld" --version
if [[ -n "${GITHUB_PATH:-}" ]]; then echo "$dest" >>"$GITHUB_PATH"; fi
echo "==> sqld installed at $dest/sqld"
