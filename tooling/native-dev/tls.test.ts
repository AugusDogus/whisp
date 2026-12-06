import { afterEach, describe, expect, test } from "bun:test";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

// ensureCertificates reads its paths from the environment at import, so each
// case runs it in a fresh process with its own data directory.
const temps: string[] = [];
afterEach(() => {
  for (const dir of temps.splice(0))
    rmSync(dir, { recursive: true, force: true });
});

const dataDir = () => {
  const dir = mkdtempSync(join(tmpdir(), "native-dev-tls-"));
  temps.push(dir);
  return dir;
};

function ensure(dir: string, publicHost?: string) {
  const result = Bun.spawnSync(
    [
      process.execPath,
      "-e",
      `(await import(${JSON.stringify(join(import.meta.dir, "tls.ts"))})).ensureCertificates()`,
    ],
    {
      env: {
        ...process.env,
        NATIVE_DEV_DATA_DIR: dir,
        ...(publicHost ? { NATIVE_DEV_PUBLIC_HOST: publicHost } : {}),
      },
      stderr: "pipe",
    },
  );
  if (result.exitCode !== 0)
    throw new Error(`ensureCertificates failed: ${result.stderr.toString()}`);
  return result.stderr.toString();
}

const openssl = (args: string[]) =>
  Bun.spawnSync(["openssl", ...args], { stdout: "pipe", stderr: "pipe" });

/** Issues a leaf for [san] from the native-dev CA and verifies it against the CA. */
function verifyLeaf(dir: string, san: string) {
  const tls = join(dir, "tls");
  const key = join(dir, "leaf.key");
  const csr = join(dir, "leaf.csr");
  const ext = join(dir, "leaf.ext");
  const cert = join(dir, "leaf.pem");
  writeFileSync(ext, `subjectAltName=${san}\n`);
  openssl([
    "genpkey",
    "-algorithm",
    "EC",
    "-pkeyopt",
    "ec_paramgen_curve:P-256",
    "-out",
    key,
  ]);
  openssl(["req", "-new", "-key", key, "-subj", "/CN=leaf", "-out", csr]);
  openssl([
    "x509",
    "-req",
    "-in",
    csr,
    "-CA",
    join(tls, "ca.pem"),
    "-CAkey",
    join(tls, "ca.key"),
    "-CAcreateserial",
    "-days",
    "1",
    "-extfile",
    ext,
    "-out",
    cert,
  ]);
  return (
    openssl(["verify", "-CAfile", join(tls, "ca.pem"), cert]).exitCode === 0
  );
}

describe("native-dev CA", () => {
  test("vouches for the local upload host", () => {
    const dir = dataDir();
    ensure(dir);
    expect(
      openssl([
        "verify",
        "-CAfile",
        join(dir, "tls", "ca.pem"),
        join(dir, "tls", "server.pem"),
      ]).exitCode,
    ).toBe(0);
  });

  test("cannot vouch for other domains or addresses", () => {
    const dir = dataDir();
    ensure(dir);
    expect(verifyLeaf(dir, "DNS:localhost")).toBe(true);
    expect(verifyLeaf(dir, "DNS:example.com")).toBe(false);
    expect(verifyLeaf(dir, "IP:93.184.216.34")).toBe(false);
  });

  test("is reissued, constrained to the new host, when the public host changes", () => {
    const dir = dataDir();
    expect(ensure(dir)).toBe("");
    expect(ensure(dir, "192.168.1.20")).toContain("Reissued the local CA");
    expect(
      openssl([
        "verify",
        "-CAfile",
        join(dir, "tls", "ca.pem"),
        join(dir, "tls", "server.pem"),
      ]).exitCode,
    ).toBe(0);
    expect(verifyLeaf(dir, "IP:192.168.1.20")).toBe(true);
    expect(verifyLeaf(dir, "IP:192.168.1.21")).toBe(false);
  });
});
