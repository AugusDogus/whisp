#!/usr/bin/env bash
# Prints the release identity as GitHub step outputs (key=value lines):
#   version         The shared base version plus one patch per new Release run.
#   build_number    BUILD_NUMBER_OFFSET + GITHUB_RUN_NUMBER. Used as both the iOS
#                   CURRENT_PROJECT_VERSION and the Android versionCode. A fresh run gets
#                   a new number; re-running jobs of a run keeps it.
#   eas_project_id  WHISP_EAS_PROJECT_ID from apps/ios/Config/Release.xcconfig, so the
#                   Android release build uses the same push project as iOS.
# Usage: tooling/ci/release-version.sh [repository root]   (default: the current directory)
# See docs/native/release.md ("Versions and build numbers").
set -euo pipefail

root="${1:-.}"
version_file="$root/apps/Version.xcconfig"
release_file="$root/apps/ios/Config/Release.xcconfig"

fail() {
  echo "error: $*" >&2
  exit 1
}

# The single value of `<key> = <value>` in an xcconfig file.
xcconfig_value() {
  local file="$1" key="$2" values
  [[ -f "$file" ]] || fail "$file does not exist."
  values="$(sed -n -E "s/^[[:space:]]*${key}[[:space:]]*=[[:space:]]*(.*[^[:space:]])[[:space:]]*\$/\\1/p" "$file")"
  [[ -n "$values" ]] || fail "$file sets no $key."
  [[ "$values" != *$'\n'* ]] || fail "$file sets $key more than once."
  printf '%s' "$values"
}

positive_integer() {
  local name="$1" value="${2:-}"
  [[ "$value" =~ ^[1-9][0-9]{0,9}$ ]] || fail "$name must be a positive integer without leading zeros, but was '$value'."
}

base_version="$(xcconfig_value "$version_file" MARKETING_VERSION)"
base_run="$(xcconfig_value "$version_file" WHISP_VERSION_BASE_RUN)"
eas_project_id="$(xcconfig_value "$release_file" WHISP_EAS_PROJECT_ID)"

positive_integer GITHUB_RUN_NUMBER "${GITHUB_RUN_NUMBER:-}"
positive_integer WHISP_VERSION_BASE_RUN "$base_run"
positive_integer BUILD_NUMBER_OFFSET "${BUILD_NUMBER_OFFSET:-}"

# GitHub keeps the run number on retries, including a retry of prepare.
((GITHUB_RUN_NUMBER >= base_run)) ||
  fail "Release run $GITHUB_RUN_NUMBER predates WHISP_VERSION_BASE_RUN $base_run. Check the release series in $version_file."
[[ "$base_version" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]{0,9})$ ]] ||
  fail "MARKETING_VERSION '$base_version' must be major.minor.patch without leading zeros."
patch=$((${base_version##*.} + GITHUB_RUN_NUMBER - base_run))
version="${base_version%.*}.$patch"

build_number=$((BUILD_NUMBER_OFFSET + GITHUB_RUN_NUMBER))
# Play's versionCode ceiling.
((build_number <= 2100000000)) ||
  fail "build number $build_number (BUILD_NUMBER_OFFSET $BUILD_NUMBER_OFFSET + run $GITHUB_RUN_NUMBER) exceeds Play's versionCode limit of 2100000000."

printf 'version=%s\nbuild_number=%s\neas_project_id=%s\n' "$version" "$build_number" "$eas_project_id"
