"""Match valid keychain identities to the App Store profile on stdin."""

import hashlib
import plistlib
import re
import sys

# Xcode and security use SHA-1 fingerprints to identify certificates.
# The label varies between iPhone Distribution and Apple Distribution.
certificates = plistlib.loads(sys.stdin.buffer.read())["DeveloperCertificates"]
allowed = {hashlib.sha1(cert).hexdigest().upper() for cert in certificates}
for line in sys.argv[1].splitlines():
    identity = re.match(r'\s*\d+\)\s+([A-Fa-f0-9]{40})\s+"', line)
    if identity and identity[1].upper() in allowed:
        print(identity[1].upper())
        break
else:
    sys.exit(
        "No valid code signing identity matches the App Store profile. "
        "Check the distribution certificate, its private key and the profile."
    )
