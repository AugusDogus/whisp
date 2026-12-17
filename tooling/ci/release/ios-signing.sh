#!/usr/bin/env bash
# iOS release signing for .github/workflows/release.yml. Runs on a macOS runner.
#   install                    Imports the distribution certificate into a temporary
#                              keychain and installs the App Store profile. Reads
#                              CERTIFICATE_P12 (base64), CERTIFICATE_PASSWORD and
#                              PROFILE (base64). Writes team_id, profile_name
#                              and signing_identity to GITHUB_OUTPUT.
#   export <xcarchive> <dir>   Exports <dir>/Whisp.ipa for App Store Connect, signed
#                              with TEAM_ID, PROFILE_NAME and SIGNING_IDENTITY.
#   verify <ipa>               Fails unless the .ipa is whisp.chat at VERSION
#                              (BUILD_NUMBER), built with the iOS 27 SDK or newer,
#                              signed for production push, pointed at
#                              WHISP_RELEASE_API_BASE_URL, with Sentry and PostHog keys.
#   cleanup                    Deletes the keychain and the installed profile.
set -euo pipefail

bundle_id=whisp.chat
temp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
keychain="$temp/whisp-signing.keychain-db"
installed_profile="$temp/whisp-signing.profile-uuid"
profile_dirs=(
  "$HOME/Library/MobileDevice/Provisioning Profiles"
  "$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
)

fail() {
  echo "::error::$*" >&2
  exit 1
}

require() {
  local name
  for name in "$@"; do
    [[ -n "${!name:-}" ]] || fail "$name is not set. Nothing was signed. Set the matching secret in the GitHub release environment (docs/native/release.md, \"Secrets\")."
  done
}

plist_value() { /usr/libexec/PlistBuddy -c "Print :$2" "$1" 2>/dev/null; }

install() {
  require CERTIFICATE_P12 CERTIFICATE_PASSWORD PROFILE
  local work profile_plist name team uuid app_id aps get_task_allow
  work="$(mktemp -d "$temp/whisp-signing.XXXXXX")"
  printf '%s' "$CERTIFICATE_P12" | base64 --decode >"$work/certificate.p12"
  printf '%s' "$PROFILE" | base64 --decode >"$work/profile.mobileprovision"

  security cms -D -i "$work/profile.mobileprovision" >"$work/profile.plist" ||
    fail "IOS_APP_STORE_PROFILE_BASE64 is not a provisioning profile. Nothing was signed."
  profile_plist="$work/profile.plist"
  name="$(plist_value "$profile_plist" Name)"
  team="$(plist_value "$profile_plist" TeamIdentifier:0)"
  uuid="$(plist_value "$profile_plist" UUID)"
  app_id="$(plist_value "$profile_plist" Entitlements:application-identifier)"
  aps="$(plist_value "$profile_plist" Entitlements:aps-environment || true)"
  get_task_allow="$(plist_value "$profile_plist" Entitlements:get-task-allow || true)"
  [[ "$app_id" == "$team.$bundle_id" ]] ||
    fail "The provisioning profile \"$name\" is for $app_id, not $team.$bundle_id. Nothing was signed. Use an App Store profile for $bundle_id."
  [[ "$aps" == production ]] ||
    fail "The provisioning profile \"$name\" has aps-environment '${aps:-none}', not production, so push would not work. Nothing was signed. Regenerate it with the Push Notifications capability."
  [[ "$get_task_allow" != true ]] ||
    fail "The provisioning profile \"$name\" is a development profile (get-task-allow). Nothing was signed. Use an App Store distribution profile."
  if [[ -n "$(plist_value "$profile_plist" ProvisionedDevices:0 || true)" ]]; then
    fail "The provisioning profile \"$name\" lists devices, so it is ad hoc or development. Nothing was signed. Use an App Store distribution profile."
  fi

  local dir
  for dir in "${profile_dirs[@]}"; do
    mkdir -p "$dir"
    cp "$work/profile.mobileprovision" "$dir/$uuid.mobileprovision"
  done
  printf '%s' "$uuid" >"$installed_profile"

  local keychain_password
  keychain_password="$(uuidgen)"
  security create-keychain -p "$keychain_password" "$keychain"
  security set-keychain-settings -lut 21600 "$keychain"
  security unlock-keychain -p "$keychain_password" "$keychain"
  security import "$work/certificate.p12" -k "$keychain" -P "$CERTIFICATE_PASSWORD" -T /usr/bin/codesign -T /usr/bin/security >/dev/null ||
    fail "Could not import IOS_DISTRIBUTION_CERTIFICATE_P12_BASE64 with IOS_DISTRIBUTION_CERTIFICATE_PASSWORD. Nothing was signed. Check that the .p12 holds the Apple Distribution certificate and its private key."
  security set-key-partition-list -S apple-tool:,apple: -k "$keychain_password" "$keychain" >/dev/null
  # Keep the existing keychains searchable (for Apple's intermediate certificates).
  local existing=()
  while IFS= read -r line; do
    line="${line#"${line%%[![:space:]]*}"}"
    existing+=("${line//\"/}")
  done < <(security list-keychains -d user)
  security list-keychains -d user -s "$keychain" "${existing[@]}"
  local identities signing_identity
  identities="$(security find-identity -v -p codesigning "$keychain")"
  signing_identity="$(python3 "$(dirname "$0")/ios-identity.py" "$identities" <"$profile_plist")"
  rm -rf "$work"

  echo "Installed \"$name\" ($uuid) for team $team."
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    printf 'team_id=%s\nprofile_name=%s\nsigning_identity=%s\n' "$team" "$name" "$signing_identity" >>"$GITHUB_OUTPUT"
  fi
}

export_ipa() {
  local archive="$1" out="$2"
  require TEAM_ID PROFILE_NAME SIGNING_IDENTITY
  [[ -d "$archive" ]] || fail "$archive does not exist. The archive step did not produce it."
  mkdir -p "$out"
  local options="$temp/ExportOptions.plist"
  rm -f "$options"
  /usr/libexec/PlistBuddy \
    -c "Add :method string app-store-connect" \
    -c "Add :destination string export" \
    -c "Add :signingStyle string manual" \
    -c "Add :signingCertificate string $SIGNING_IDENTITY" \
    -c "Add :teamID string $TEAM_ID" \
    -c "Add :provisioningProfiles dict" \
    -c "Add :provisioningProfiles:$bundle_id string $PROFILE_NAME" \
    -c "Add :manageAppVersionAndBuildNumber bool false" \
    -c "Add :uploadSymbols bool true" \
    "$options" >/dev/null
  xcodebuild -exportArchive -archivePath "$archive" -exportOptionsPlist "$options" -exportPath "$out"
  [[ -f "$out/Whisp.ipa" ]] || fail "xcodebuild -exportArchive did not write $out/Whisp.ipa."
}

verify() {
  local ipa="$1"
  require VERSION BUILD_NUMBER WHISP_RELEASE_API_BASE_URL
  [[ -f "$ipa" ]] || fail "$ipa does not exist."
  local work app info entitlements
  work="$(mktemp -d "$temp/whisp-verify.XXXXXX")"
  ditto -x -k "$ipa" "$work"
  app="$work/Payload/Whisp.app"
  info="$app/Info.plist"
  [[ -f "$info" ]] || fail "$ipa has no Payload/Whisp.app/Info.plist."

  local problems=()
  python3 "$(dirname "$0")/ios-sdk.py" <"$info" || problems+=("unsupported build SDK")
  check() {
    local key="$1" expected="$2" actual
    actual="$(plist_value "$info" "$key" || true)"
    [[ "$actual" == "$expected" ]] || problems+=("$key is '$actual', expected '$expected'")
  }
  check CFBundleIdentifier "$bundle_id"
  check CFBundleShortVersionString "$VERSION"
  check CFBundleVersion "$BUILD_NUMBER"
  check WhispAPIBaseURL "$WHISP_RELEASE_API_BASE_URL"
  check WhispAllowsCleartextHTTP NO
  check WhispAPNsEnvironment production
  local key
  for key in WhispSentryDSN WhispPostHogAPIKey WhispEASProjectID; do
    [[ -n "$(plist_value "$info" "$key" || true)" ]] || problems+=("$key is empty")
  done

  if codesign --verify --strict "$app" 2>"$work/codesign.txt"; then
    entitlements="$work/entitlements.plist"
    codesign -d --entitlements "$entitlements" --xml "$app" 2>/dev/null
    [[ "$(plist_value "$entitlements" aps-environment || true)" == production ]] ||
      problems+=("the aps-environment entitlement is not production")
    [[ "$(plist_value "$entitlements" get-task-allow || true)" != true ]] ||
      problems+=("the app is signed for development (get-task-allow)")
  else
    problems+=("the code signature does not verify: $(cat "$work/codesign.txt")")
  fi
  rm -rf "$work"

  if ((${#problems[@]})); then
    printf '::error::%s\n' "${problems[@]/#/Whisp.ipa: }" >&2
    fail "$ipa is not a releasable build (see above). It was not stored or uploaded."
  fi
  echo "Whisp.ipa is whisp $VERSION ($BUILD_NUMBER), App Store signed, production push."
}

cleanup() {
  security delete-keychain "$keychain" 2>/dev/null || true
  [[ -f "$installed_profile" ]] || return 0
  local uuid dir
  uuid="$(cat "$installed_profile")"
  for dir in "${profile_dirs[@]}"; do rm -f "$dir/$uuid.mobileprovision"; done
  rm -f "$installed_profile"
}

case "${1:-}" in
  install) install ;;
  export) export_ipa "${2:?usage: $0 export <xcarchive> <output dir>}" "${3:?usage: $0 export <xcarchive> <output dir>}" ;;
  verify) verify "${2:?usage: $0 verify <ipa>}" ;;
  cleanup) cleanup ;;
  *)
    echo "usage: $0 install | export <xcarchive> <output dir> | verify <ipa> | cleanup" >&2
    exit 2
    ;;
esac
