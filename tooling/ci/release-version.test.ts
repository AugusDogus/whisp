import { afterEach, expect, test } from "bun:test";
import { spawnSync } from "node:child_process";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

const script = join(import.meta.dir, "release-version.sh");
const directories: string[] = [];

afterEach(async () => {
  await Promise.all(
    directories.splice(0).map((dir) => rm(dir, { recursive: true })),
  );
});

/** A repository with just the files the script reads. */
async function fixture({
  marketingVersion = "0.4.0",
  versionName = "0.4.0",
  easProjectId = "9d685be4-a82e-4a29-885f-4fbb76fb008c",
} = {}) {
  const root = await mkdtemp(join(tmpdir(), "whisp-release-version-"));
  directories.push(root);
  await mkdir(join(root, "apps/ios/Config"), { recursive: true });
  await mkdir(join(root, "apps/android/app"), { recursive: true });
  await writeFile(
    join(root, "apps/ios/Config/Version.xcconfig"),
    `// comment\nMARKETING_VERSION = ${marketingVersion}\nCURRENT_PROJECT_VERSION = 1\n`,
  );
  await writeFile(
    join(root, "apps/ios/Config/Release.xcconfig"),
    `PRODUCT_BUNDLE_IDENTIFIER = whisp.chat\nWHISP_EAS_PROJECT_ID = ${easProjectId}\n`,
  );
  await writeFile(
    join(root, "apps/android/app/build.gradle.kts"),
    `android {\n    defaultConfig {\n        versionCode = appVersionCode\n        versionName = "${versionName}"\n    }\n}\n`,
  );
  return root;
}

function run(root: string, env: Record<string, string>) {
  const result = spawnSync("bash", [script, root], {
    encoding: "utf8",
    env: { PATH: process.env.PATH ?? "", ...env },
  });
  return {
    status: result.status,
    stdout: result.stdout,
    stderr: result.stderr,
  };
}

test("prints the shared version, the offset build number and the EAS project id", async () => {
  const root = await fixture();
  const result = run(root, {
    GITHUB_RUN_NUMBER: "7",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.stderr).toBe("");
  expect(result.status).toBe(0);
  expect(result.stdout).toBe(
    "version=0.4.0\nbuild_number=1007\neas_project_id=9d685be4-a82e-4a29-885f-4fbb76fb008c\n",
  );
});

test("fails when the iOS and Android versions differ", async () => {
  const root = await fixture({ versionName: "0.3.0" });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "7",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stdout).toBe("");
  expect(result.stderr).toContain("MARKETING_VERSION is 0.4.0");
  expect(result.stderr).toContain('versionName is "0.3.0"');
});

test("rejects a version App Store Connect would not accept", async () => {
  const root = await fixture({
    marketingVersion: "0.4.0-beta",
    versionName: "0.4.0-beta",
  });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "7",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("0.4.0-beta");
});

test("requires a positive integer run number and offset", async () => {
  const root = await fixture();
  for (const env of [
    { BUILD_NUMBER_OFFSET: "1000" },
    { GITHUB_RUN_NUMBER: "7" },
    { GITHUB_RUN_NUMBER: "7", BUILD_NUMBER_OFFSET: "ten" },
    { GITHUB_RUN_NUMBER: "0", BUILD_NUMBER_OFFSET: "1000" },
    { GITHUB_RUN_NUMBER: "07", BUILD_NUMBER_OFFSET: "1000" },
  ]) {
    const result = run(root, env);
    expect(result.status).not.toBe(0);
    expect(result.stdout).toBe("");
  }
});

test("rejects build numbers above Play's versionCode limit", async () => {
  const root = await fixture();
  const result = run(root, {
    GITHUB_RUN_NUMBER: "1",
    BUILD_NUMBER_OFFSET: "2100000000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("2100000001");
});

test("fails when the EAS project id is missing", async () => {
  const root = await fixture({ easProjectId: "" });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "7",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("WHISP_EAS_PROJECT_ID");
});
