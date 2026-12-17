import { expect, test } from "bun:test";
import { spawnSync } from "node:child_process";
import { join } from "node:path";

function verifySDK(name?: string) {
  const sdk = name ? `<key>DTSDKName</key><string>${name}</string>` : "";
  return spawnSync("python3", [join(import.meta.dir, "ios-sdk.py")], {
    input: `<plist version="1.0"><dict>${sdk}<key>MinimumOSVersion</key><string>26.0</string></dict></plist>`,
    encoding: "utf8",
  });
}

test("accepts iOS 27 and newer SDKs while supporting iOS 26 devices", () => {
  for (const sdk of ["iphoneos27.0", "iphoneos27.2", "iphoneos28.0"]) {
    expect(verifySDK(sdk).status).toBe(0);
  }
});

test("rejects the old release SDK, a simulator SDK and missing metadata", () => {
  for (const sdk of ["iphoneos26.2", "iphonesimulator27.2", undefined]) {
    const result = verifySDK(sdk);
    expect(result.status).not.toBe(0);
    expect(result.stderr).toContain("iOS 27 SDK");
  }
});
