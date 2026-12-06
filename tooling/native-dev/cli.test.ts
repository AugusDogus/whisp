import { afterEach, describe, expect, test } from "bun:test";
import {
  chmodSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

// Runs `cli.ts android-trust` against a fake `adb` that logs its arguments.
const temps: string[] = [];
afterEach(() => {
  for (const dir of temps.splice(0))
    rmSync(dir, { recursive: true, force: true });
});

function androidTrust(adb: { uid: string; failPush?: boolean }) {
  const dir = mkdtempSync(join(tmpdir(), "native-dev-cli-"));
  temps.push(dir);
  const log = join(dir, "adb.log");
  const fake = join(dir, "bin", "adb");
  Bun.spawnSync(["mkdir", "-p", join(dir, "bin")]);
  writeFileSync(
    fake,
    [
      "#!/bin/sh",
      `echo "$*" >> "${log}"`,
      `case "$*" in`,
      `  "shell id -u") echo "${adb.uid}" ;;`,
      adb.failPush ? `  push*) echo "no space" >&2; exit 1 ;;` : "",
      "esac",
      "exit 0",
    ].join("\n"),
  );
  chmodSync(fake, 0o755);
  const result = Bun.spawnSync(
    [process.execPath, join(import.meta.dir, "cli.ts"), "android-trust"],
    {
      env: {
        ...process.env,
        PATH: `${join(dir, "bin")}:${process.env.PATH}`,
        NATIVE_DEV_DATA_DIR: join(dir, "data"),
      },
      stdout: "pipe",
      stderr: "pipe",
    },
  );
  return {
    exitCode: result.exitCode,
    calls: readFileSync(log, "utf8").trim().split("\n"),
  };
}

describe("android-trust", () => {
  test("puts adbd back to unprivileged after installing the CA", () => {
    const { exitCode, calls } = androidTrust({ uid: "2000" });
    expect(exitCode).toBe(0);
    expect(calls).toContain("root");
    expect(calls.findLastIndex((c) => c.startsWith("push"))).toBeLessThan(
      calls.indexOf("unroot"),
    );
    expect(calls.at(-1)).toBe("wait-for-device");
  });

  test("restores adbd even when installing fails", () => {
    const { exitCode, calls } = androidTrust({ uid: "2000", failPush: true });
    expect(exitCode).toBe(1);
    expect(calls).toContain("unroot");
  });

  test("leaves an adbd that was already root alone", () => {
    const { exitCode, calls } = androidTrust({ uid: "0" });
    expect(exitCode).toBe(0);
    expect(calls).not.toContain("root");
    expect(calls).not.toContain("unroot");
  });
});
