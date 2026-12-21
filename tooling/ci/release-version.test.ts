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
  marketingVersion = "0.4.11",
  baseRun = "21",
  easProjectId = "9d685be4-a82e-4a29-885f-4fbb76fb008c",
} = {}) {
  const root = await mkdtemp(join(tmpdir(), "whisp-release-version-"));
  directories.push(root);
  await mkdir(join(root, "apps/ios/Config"), { recursive: true });
  await writeFile(
    join(root, "apps/Version.xcconfig"),
    `MARKETING_VERSION = ${marketingVersion}\nWHISP_VERSION_BASE_RUN = ${baseRun}\n`,
  );
  await writeFile(
    join(root, "apps/ios/Config/Release.xcconfig"),
    `PRODUCT_BUNDLE_IDENTIFIER = whisp.chat\nWHISP_EAS_PROJECT_ID = ${easProjectId}\n`,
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
    GITHUB_RUN_NUMBER: "21",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.stderr).toBe("");
  expect(result.status).toBe(0);
  expect(result.stdout).toBe(
    "version=0.4.11\nbuild_number=1021\neas_project_id=9d685be4-a82e-4a29-885f-4fbb76fb008c\n",
  );
});

test("each release advances the patch and retries keep the same identity", async () => {
  const root = await fixture();
  const release = (number: string, attempt: string) =>
    run(root, {
      GITHUB_RUN_NUMBER: number,
      GITHUB_RUN_ATTEMPT: attempt,
      BUILD_NUMBER_OFFSET: "1000",
    });
  const next = release("22", "1");
  expect(next.status).toBe(0);
  expect(next.stdout).toStartWith("version=0.4.12\nbuild_number=1022\n");
  expect(release("22", "2")).toEqual(next);
  expect(release("24", "1").stdout).toStartWith(
    "version=0.4.14\nbuild_number=1024\n",
  );
});

test("a new minor starts at patch zero on its base run", async () => {
  const root = await fixture({ marketingVersion: "0.5.0", baseRun: "30" });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "30",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.stdout).toStartWith("version=0.5.0\nbuild_number=1030\n");
});

test("rejects missing, invalid and future base runs", async () => {
  for (const baseRun of ["", "0", "021", "22"]) {
    const result = run(await fixture({ baseRun }), {
      GITHUB_RUN_NUMBER: "21",
      BUILD_NUMBER_OFFSET: "1000",
    });
    expect(result.status).not.toBe(0);
    expect(result.stderr).toContain("WHISP_VERSION_BASE_RUN");
    expect(result.stdout).toBe("");
  }
});

test("rejects a version App Store Connect would not accept", async () => {
  const root = await fixture({
    marketingVersion: "0.4.0-beta",
  });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "21",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("0.4.0-beta");
});

test("requires a positive integer run number and offset", async () => {
  const root = await fixture();
  for (const env of [
    { BUILD_NUMBER_OFFSET: "1000" },
    { GITHUB_RUN_NUMBER: "21" },
    { GITHUB_RUN_NUMBER: "21", BUILD_NUMBER_OFFSET: "ten" },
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
    GITHUB_RUN_NUMBER: "21",
    BUILD_NUMBER_OFFSET: "2100000000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("2100000021");
});

test("fails when the EAS project id is missing", async () => {
  const root = await fixture({ easProjectId: "" });
  const result = run(root, {
    GITHUB_RUN_NUMBER: "21",
    BUILD_NUMBER_OFFSET: "1000",
  });
  expect(result.status).not.toBe(0);
  expect(result.stderr).toContain("WHISP_EAS_PROJECT_ID");
});
