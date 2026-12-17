"""Check the finished app's Info.plist before TestFlight upload (ITMS-90725)."""

import plistlib
import re
import sys

info = plistlib.loads(sys.stdin.buffer.read())
sdk = info.get("DTSDKName")
match = re.fullmatch(r"iphoneos(\d+)(?:\.\d+)*", str(sdk))
if not match or int(match[1]) < 27:
    sys.exit(
        f"Expected the iOS 27 SDK or later, found DTSDKName={sdk!r}. "
        "Rebuild with Xcode 27 or later before uploading to TestFlight."
    )
print(f"Verified iOS build SDK: {sdk}")
