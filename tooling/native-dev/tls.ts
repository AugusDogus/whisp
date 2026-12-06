// A throwaway local CA and server certificate for the fake UploadThing ingest.
// whisp_mls only accepts https upload targets, so the ingest must speak TLS.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { paths, publicHost } from "./config";

const run = (args: string[]) => {
  const result = Bun.spawnSync(["openssl", ...args], {
    stderr: "pipe",
    stdout: "pipe",
  });
  if (result.exitCode !== 0)
    throw new Error(
      `openssl ${args[0]} failed while creating the native-dev TLS certificate (exit ${result.exitCode}): ${result.stderr.toString().trim()}. Install OpenSSL 3 or remove ${paths.tls} and retry.`,
    );
};

const isIp = (host: string) => /^\d{1,3}(\.\d{1,3}){3}$/.test(host);

const isIpv6 = (host: string) => host.includes(":");

/** The upload host's names: what the server certificate covers and the only
 * names the CA may vouch for. */
const hosts = () => [
  ...new Set(["localhost", "127.0.0.1", "::1", "10.0.2.2", publicHost]),
];

const subjectAltName = (host: string) =>
  isIp(host) || isIpv6(host) ? `IP:${host}` : `DNS:${host}`;

/** Limits the CA to [names] (exact addresses, or a DNS name and its subdomains),
 * so its key, which sits in .data/, cannot mint certificates for other sites on
 * devices that trust it. */
const nameConstraints = (names: string[]) =>
  `nameConstraints=critical,${names
    .map((host) =>
      isIp(host)
        ? `permitted;IP:${host}/255.255.255.255`
        : isIpv6(host)
          ? `permitted;IP:${host}/ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff`
          : `permitted;DNS:${host}`,
    )
    .join(",")}`;

/** Creates the CA, and (re)issues it and the server certificate when the set of
 * host names changes. Returns the CA path that clients must trust. */
export function ensureCertificates(): string {
  mkdirSync(paths.tls, { recursive: true });
  const caKey = join(paths.tls, "ca.key");
  const names = hosts();
  const wanted = names.join(",");
  const caHostsFile = join(paths.tls, "ca-hosts.txt");
  const caCurrent =
    existsSync(caKey) &&
    existsSync(paths.caCert) &&
    existsSync(caHostsFile) &&
    readFileSync(caHostsFile, "utf8") === wanted;
  if (!caCurrent) {
    if (existsSync(paths.caCert))
      console.error(
        `[native-dev] Reissued the local CA for ${wanted}. Run ios-trust / android-trust again on each simulator and emulator.`,
      );
    run([
      "genpkey",
      "-algorithm",
      "EC",
      "-pkeyopt",
      "ec_paramgen_curve:P-256",
      "-out",
      caKey,
    ]);
    run([
      "req",
      "-x509",
      "-new",
      "-key",
      caKey,
      "-sha256",
      "-days",
      "825",
      "-subj",
      "/CN=whisp native-dev local CA",
      "-addext",
      "basicConstraints=critical,CA:TRUE,pathlen:0",
      "-addext",
      "keyUsage=critical,keyCertSign,cRLSign",
      "-addext",
      nameConstraints(names),
      "-out",
      paths.caCert,
    ]);
    writeFileSync(caHostsFile, wanted);
  }

  const hostsFile = join(paths.tls, "hosts.txt");
  if (
    caCurrent &&
    existsSync(paths.serverCert) &&
    existsSync(paths.serverKey) &&
    existsSync(hostsFile) &&
    readFileSync(hostsFile, "utf8") === wanted
  )
    return paths.caCert;

  const san = names.map(subjectAltName).join(",");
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
  run([
    "genpkey",
    "-algorithm",
    "EC",
    "-pkeyopt",
    "ec_paramgen_curve:P-256",
    "-out",
    paths.serverKey,
  ]);
  run([
    "req",
    "-new",
    "-key",
    paths.serverKey,
    "-subj",
    "/CN=whisp native-dev ingest",
    "-out",
    csr,
  ]);
  // Apple rejects TLS server certificates valid for more than 398 days.
  run([
    "x509",
    "-req",
    "-in",
    csr,
    "-CA",
    paths.caCert,
    "-CAkey",
    caKey,
    "-CAcreateserial",
    "-days",
    "397",
    "-sha256",
    "-extfile",
    ext,
    "-out",
    paths.serverCert,
  ]);
  writeFileSync(hostsFile, wanted);
  return paths.caCert;
}
