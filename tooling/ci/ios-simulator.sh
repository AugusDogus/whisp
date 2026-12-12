#!/usr/bin/env bash
# Prints the UDID of an available iPhone simulator on an iOS 26 runtime, for
# `xcodebuild -destination id=<udid>`. Picks the newest iOS 26 runtime not newer
# than the selected Xcode's simulator SDK (or the oldest newer one when none
# is), then prefers iPhone 17 Pro, the snapshot size. Uses DEVELOPER_DIR's Xcode.
set -euo pipefail

preferred="${IOS_SIMULATOR_NAME:-iPhone 17 Pro}"
sdk="$(xcrun --sdk iphonesimulator --show-sdk-version)"
xcrun simctl list --json devices available | PREFERRED="$preferred" SDK="$sdk" python3 -c '
import json, os, re, sys

preferred = os.environ["PREFERRED"]
sdk = tuple(int(part) for part in os.environ["SDK"].split(".")[:2])
runtimes = {}
for runtime, devices in json.load(sys.stdin)["devices"].items():
    match = re.search(r"SimRuntime\.iOS-(26)-(\d+)$", runtime)
    phones = [device for device in devices if device["name"].startswith("iPhone")]
    if match and phones:
        runtimes[(int(match.group(1)), int(match.group(2)))] = phones
if not runtimes:
    sys.exit("error: no available iPhone simulator on an iOS 26 runtime. Install one in Xcode > Settings > Components, or create it with xcrun simctl create.")
supported = [version for version in runtimes if version <= sdk]
version = max(supported) if supported else min(runtimes)
phones = runtimes[version]
device = next((device for device in phones if device["name"] == preferred), phones[0])
name, udid = device["name"], device["udid"]
print(f"Using {name} (iOS {version[0]}.{version[1]}, simulator SDK {sdk[0]}.{sdk[1]}) {udid}", file=sys.stderr)
print(device["udid"])
'
