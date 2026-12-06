// A throwaway local CA and server certificate for the fake UploadThing ingest.
// whisp_mls only accepts https upload targets, so the ingest must speak TLS.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { paths, publicHost } from "./config";

const run = (args: string[]) => {
  const result = Bun.spawnSync(["openssl", ...args], { stderr: "pipe", stdout: "pipe" });
  if (result.exitCode !== 0)
    throw new Error(
      `openssl ${args[0]} failed while creating the native-dev TLS certificate (exit ${result.exitCode}): ${result.stderr.toString().trim()}. Install OpenSSL 3 or remove ${paths.tls} and retry.`,
    );
};

const isIp = (host: string) => /^\d{1,3}(\.\d{1,3}){3}$/.test(host);

/** Creates the CA once and (re)issues the server certificate when the set of
 * host names changes. Returns the CA path that clients must trust. */
export function ensureCertificates(): string {
  mkdirSync(paths.tls, { recursive: true });
  const caKey = join(paths.tls, "ca.key");
  if (!existsSync(caKey) || !existsSync(paths.caCert)) {
    run(["genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", caKey]);
    run([
      "req", "-x509", "-new", "-key", caKey, "-sha256", "-days", "825",
      "-subj", "/CN=whisp native-dev local CA",
      "-addext", "basicConstraints=critical,CA:TRUE",
      "-addext", "keyUsage=critical,keyCertSign,cRLSign",
      "-out", paths.caCert,
    ]);
  }

  const hosts = [...new Set(["localhost", "127.0.0.1", "::1", "10.0.2.2", publicHost])];
  const hostsFile = join(paths.tls, "hosts.txt");
  const wanted = hosts.join(",");
  if (
    existsSync(paths.serverCert) &&
    existsSync(paths.serverKey) &&
    existsSync(hostsFile) &&
    readFileSync(hostsFile, "utf8") === wanted
  )
    return paths.caCert;

  const san = hosts.map((host) => (isIp(host) || host.includes(":") ? `IP:${host}` : `DNS:${host}`)).join(",");
  const csr = join(paths.tls, "server.csr");
  const ext = join(paths.tls, "server.ext");
  writeFileSync(
    ext,
    [
      "basicConstraints=critical,CA:FALSE",
      "keyUsage=critical,digitalSignature,keyEncipherment",
      "extendedKeyUsage=serverAuth",
      `subjectAltName=${san}`,
    ].join("\n"),
  );
  run(["genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", paths.serverKey]);
  run(["req", "-new", "-key", paths.serverKey, "-subj", "/CN=whisp native-dev ingest", "-out", csr]);
  // Apple rejects TLS server certificates valid for more than 398 days.
  run([
    "x509", "-req", "-in", csr, "-CA", paths.caCert, "-CAkey", caKey, "-CAcreateserial",
    "-days", "397", "-sha256", "-extfile", ext, "-out", paths.serverCert,
  ]);
  writeFileSync(hostsFile, wanted);
  return paths.caCert;
}
