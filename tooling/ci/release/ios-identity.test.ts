import { expect, test } from "bun:test";
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { join } from "node:path";

const certificate = Buffer.from("profile signing certificate");
const fingerprint = createHash("sha1")
  .update(certificate)
  .digest("hex")
  .toUpperCase();

function selectIdentity(identities: string) {
  const profile = `<plist version="1.0"><dict>
    <key>DeveloperCertificates</key>
    <array><data>${certificate.toString("base64")}</data></array>
  </dict></plist>`;
  return spawnSync(
    "python3",
    [join(import.meta.dir, "ios-identity.py"), identities],
    {
      input: profile,
      encoding: "utf8",
    },
  );
}

for (const label of ["iPhone Distribution", "Apple Distribution"]) {
  test(`selects the profile's ${label} identity by fingerprint`, () => {
    const result = selectIdentity(
      `  1) ${"A".repeat(40)} "Apple Distribution: Other Team"
  2) ${fingerprint} "${label}: Example (TEAM)"
     2 valid identities found`,
    );
    expect(result.status).toBe(0);
    expect(result.stdout.trim()).toBe(fingerprint);
  });
}

test("rejects a valid signing identity outside the profile", () => {
  const result = selectIdentity(
    `  1) ${"A".repeat(40)} "Apple Distribution: Example (TEAM)"`,
  );
  expect(result.status).toBe(1);
  expect(result.stdout).toBe("");
});
