#!/usr/bin/env bash
# Prints the release identity as GitHub step outputs (key=value lines):
#   version         MARKETING_VERSION from apps/ios/Config/Version.xcconfig. Android's
#                   versionName (apps/android/app/build.gradle.kts) must be the same.
#   build_number    BUILD_NUMBER_OFFSET + GITHUB_RUN_NUMBER. Used as both the iOS
#                   CURRENT_PROJECT_VERSION and the Android versionCode. A fresh run gets
#                   a new number; re-running jobs of a run keeps it.
#   eas_project_id  WHISP_EAS_PROJECT_ID from apps/ios/Config/Release.xcconfig, so the
#                   Android release build uses the same push project as iOS.
# Usage: tooling/ci/release-version.sh [repository root]   (default: the current directory)
# See docs/native/release.md ("Versions and build numbers").
set -euo pipefail

root="${1:-.}"
version_file="$root/apps/ios/Config/Version.xcconfig"
release_file="$root/apps/ios/Config/Release.xcconfig"
gradle_file="$root/apps/android/app/build.gradle.kts"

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

version="$(xcconfig_value "$version_file" MARKETING_VERSION)"
eas_project_id="$(xcconfig_value "$release_file" WHISP_EAS_PROJECT_ID)"

[[ -f "$gradle_file" ]] || fail "$gradle_file does not exist."
version_names="$(sed -n -E 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]*)".*$/\1/p' "$gradle_file")"
[[ -n "$version_names" && "$version_names" != *$'\n'* ]] ||
  fail "$gradle_file must set versionName = \"<version>\" exactly once."
if [[ "$version_names" != "$version" ]]; then
  fail "the iOS and Android versions differ: MARKETING_VERSION is $version in $version_file, but versionName is \"$version_names\" in $gradle_file. Set both to the version being released and commit before running the release."
fi
# App Store Connect accepts up to three period-separated integers.
[[ "$version" =~ ^[0-9]+(\.[0-9]+){0,2}$ ]] ||
  fail "version '$version' is not one to three period-separated integers (for example 0.4.0), which App Store Connect requires."

positive_integer GITHUB_RUN_NUMBER "${GITHUB_RUN_NUMBER:-}"
positive_integer BUILD_NUMBER_OFFSET "${BUILD_NUMBER_OFFSET:-}"
build_number=$((BUILD_NUMBER_OFFSET + GITHUB_RUN_NUMBER))
# Play's versionCode ceiling.
((build_number <= 2100000000)) ||
  fail "build number $build_number (BUILD_NUMBER_OFFSET $BUILD_NUMBER_OFFSET + run $GITHUB_RUN_NUMBER) exceeds Play's versionCode limit of 2100000000."

printf 'version=%s\nbuild_number=%s\neas_project_id=%s\n' "$version" "$build_number" "$eas_project_id"
