#!/usr/bin/env bun
import { createClient } from "@libsql/client";
// One-command local backend for the native apps. See README.md.
//   bun tooling/native-dev/cli.ts up | down | reset | status | seed [...] | ios-trust [udid] | android-trust [serial] | android-reverse
import { spawn } from "node:child_process";
import {
  existsSync,
  mkdirSync,
  openSync,
  readFileSync,
  readdirSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { connect } from "node:net";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

import { applyMigrations } from "../../packages/db/scripts/apply-migrations";
import {
  apiEnvironment,
  bindHost,
  dataDir,
  exposedToLan,
  fakes,
  paths,
  ports,
  publicHost,
  repoRoot,
  toolDir,
  urls,
} from "./config";
import { parsePlan, seed } from "./seed";
import { ensureCertificates } from "./tls";

type ProcessName = "sqld" | "services" | "api";
const processNames: readonly ProcessName[] = ["sqld", "services", "api"];
// A process is recorded only once it has started, so a failed `up` never
// leaves a placeholder pid that `down` would turn into kill(-0), which signals
// the caller's own process group.
type State = { pids: Partial<Record<ProcessName, number>>; startedAt: string };

const info = (message: string) => console.error(`[native-dev] ${message}`);

const fail = (message: string): never => {
  console.error(`[native-dev] ${message}`);
  process.exit(1);
};

function readState(): State | undefined {
  if (!existsSync(paths.state)) return undefined;
  try {
    return JSON.parse(readFileSync(paths.state, "utf8")) as State;
  } catch {
    return undefined;
  }
}

const isPid = (pid: number) => Number.isInteger(pid) && pid > 0;

const alive = (pid: number) => {
  if (!isPid(pid)) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
};

const portInUse = (port: number) =>
  new Promise<boolean>((resolve) => {
    const socket = connect({ host: "127.0.0.1", port });
    socket.once("connect", () => {
      socket.destroy();
      resolve(true);
    });
    socket.once("error", () => resolve(false));
  });

async function waitFor(
  description: string,
  check: () => Promise<boolean>,
  timeoutMs: number,
  logFile?: string,
) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await check().catch(() => false)) return;
    await Bun.sleep(250);
  }
  fail(
    `${description} did not become ready within ${timeoutMs / 1000} s.${logFile ? ` See ${logFile}.` : ""} Run \`bun tooling/native-dev/cli.ts down\` to stop what started.`,
  );
}

function start(
  name: ProcessName,
  command: string[],
  options: { cwd?: string; env?: Record<string, string> } = {},
) {
  const log = join(paths.logs, `${name}.log`);
  const fd = openSync(log, "a");
  const [file, ...args] = command;
  if (file === undefined) throw new Error(`No command for ${name}`);
  // Detached into its own process group so `down` can stop it and its children.
  const child = spawn(file, args, {
    cwd: options.cwd ?? repoRoot,
    env: options.env ?? (process.env as Record<string, string>),
    detached: true,
    stdio: ["ignore", fd, fd],
  });
  const pid = child.pid;
  if (pid === undefined)
    return fail(
      `Could not start ${name} (${file}). Is it installed and on PATH?`,
    );
  child.unref();
  return { pid, log };
}

async function stopAll(state: State) {
  for (const [name, pid] of Object.entries(state.pids)) {
    if (!isPid(pid)) continue;
    try {
      process.kill(-pid, "SIGTERM");
      info(`stopping ${name} (process group ${pid})`);
    } catch {
      // Already gone.
    }
  }
  const deadline = Date.now() + 10_000;
  while (Date.now() < deadline && Object.values(state.pids).some(alive))
    await Bun.sleep(200);
  for (const pid of Object.values(state.pids))
    if (alive(pid))
      try {
        process.kill(-pid, "SIGKILL");
      } catch {
        // Already gone.
      }
}

async function down() {
  const state = readState();
  if (!state) {
    info("Nothing to stop: no running native-dev stack is recorded.");
  } else {
    await stopAll(state);
    rmSync(paths.state, { force: true });
    info("Stopped. Data is kept; `reset` wipes it.");
  }
  const busy = [];
  for (const [name, port] of Object.entries(ports))
    if (await portInUse(port)) busy.push(`${name}:${port}`);
  if (busy.length)
    info(`Ports still in use by other processes: ${busy.join(", ")}.`);
}

async function up() {
  const existing = readState();
  if (
    existing &&
    processNames.every((name) => {
      const pid = existing.pids[name];
      return pid !== undefined && alive(pid);
    })
  ) {
    info("Already running.");
    await status();
    return;
  }
  if (existing) {
    info("A previous stack is partly running; stopping it first.");
    await stopAll(existing);
    rmSync(paths.state, { force: true });
  }
  for (const [name, port] of Object.entries(ports))
    if (await portInUse(port))
      fail(
        `Port ${port} (${name}) is already in use. Stop that process, or set NATIVE_DEV_${name.toUpperCase()}_PORT to a free port.`,
      );
  if (!existsSync(join(repoRoot, "node_modules", ".bin", "next")))
    fail(
      "Dependencies are missing. Run `bun install` at the repository root first.",
    );
  if (
    Bun.spawnSync(["sqld", "--version"], { stdout: "ignore", stderr: "ignore" })
      .exitCode !== 0
  )
    fail(
      "sqld is not installed. Install it (brew install tursodatabase/tap/sqld) and retry.",
    );

  for (const dir of [dataDir, paths.uploads, paths.logs])
    mkdirSync(dir, { recursive: true });
  ensureCertificates();
  if (exposedToLan) warnLan();

  const sqld = start("sqld", [
    "sqld",
    "--db-path",
    paths.db,
    "--http-listen-addr",
    `127.0.0.1:${ports.sqld}`,
    "--no-welcome",
  ]);
  const services = start("services", [
    process.execPath,
    join(toolDir, "services.ts"),
  ]);
  const pids: State["pids"] = { sqld: sqld.pid, services: services.pid };
  const save = () =>
    writeFileSync(
      paths.state,
      JSON.stringify(
        { pids, startedAt: new Date().toISOString() } satisfies State,
        null,
        2,
      ),
    );
  save();

  await waitFor(
    "sqld",
    async () => (await fetch(`${urls.database}/health`)).ok,
    20_000,
    sqld.log,
  );
  await waitFor(
    "fake services",
    async () =>
      (
        await fetch(
          `${urls.filesPublic.replace(publicHost, "127.0.0.1")}/health`,
        )
      ).ok,
    20_000,
    services.log,
  );

  const client = createClient({
    url: urls.database,
    authToken: fakes.databaseToken,
  });
  try {
    await applyMigrations(client, {
      migrationsFolder: fileURLToPath(
        new URL("../../packages/db/drizzle", import.meta.url),
      ),
    });
    const trigger = await client.execute(
      "SELECT name FROM sqlite_master WHERE type = 'trigger' AND name = 'mls_event_epoch'",
    );
    if (trigger.rows.length !== 1)
      fail(
        "Migrations ran but the mls_event_epoch trigger is missing. Run `reset` to rebuild the database.",
      );
  } finally {
    client.close();
  }
  info("database migrated (including the mls_event_epoch trigger)");

  const api = start(
    "api",
    [
      join(repoRoot, "node_modules", ".bin", "next"),
      "dev",
      "--turbopack",
      "--hostname",
      bindHost,
      "--port",
      String(ports.api),
    ],
    { cwd: join(repoRoot, "apps", "nextjs"), env: apiEnvironment() },
  );
  pids.api = api.pid;
  save();
  await waitFor(
    "Next.js API",
    async () => (await fetch(`${urls.apiLoopback}/api/health`)).ok,
    240_000,
    api.log,
  );
  // Compile the routes the apps use so the first device request is not slow.
  info("warming API routes (first compile takes a while)");
  for (const route of [
    "/api/auth/get-session",
    "/api/trpc/friends.list",
    "/api/uploadthing",
  ])
    await fetch(`${urls.apiLoopback}${route}`).catch(() => undefined);
  await status();
}

function warnLan() {
  info(
    `WARNING: NATIVE_DEV_PUBLIC_HOST=${publicHost}, so the API, upload ingest and file server listen on all interfaces. Anyone on this network can use them with the committed fake keys (read or delete uploads, create sessions). Use a trusted network, or unset NATIVE_DEV_PUBLIC_HOST to stay on loopback.`,
  );
}

async function status() {
  const state = readState();
  if (!state) {
    info("Not running. Start it with `bun tooling/native-dev/cli.ts up`.");
    return;
  }
  for (const [name, pid] of Object.entries(state.pids))
    info(`${name}: pid ${pid} ${alive(pid) ? "running" : "NOT RUNNING"}`);
  info(
    `listening    ${bindHost}${exposedToLan ? " (all interfaces: reachable from the LAN)" : " (loopback only)"}`,
  );
  info(
    `API          ${urls.api} (iOS Simulator), http://10.0.2.2:${ports.api} (Android emulator)`,
  );
  info(`database     ${urls.database} (sqld, data in ${paths.db})`);
  info(`upload host  ${urls.ingestPublic} (TLS, CA ${paths.caCert})`);
  info(`files        ${urls.filesPublic}`);
  info(`logs         ${paths.logs}`);
}

async function reset() {
  const wasRunning = readState() !== undefined;
  await down();
  if (existsSync(dataDir))
    for (const entry of readdirSync(dataDir))
      // Keep the CA so simulators that already trust it keep working.
      if (entry !== "tls")
        rmSync(join(dataDir, entry), { recursive: true, force: true });
  info("Wiped database, uploads, and logs (kept the local CA).");
  if (wasRunning) await up();
}

async function runSeed(args: string[]) {
  const plan = parsePlan(args);
  if (!(await portInUse(ports.sqld)))
    fail(
      "The database is not running. Run `bun tooling/native-dev/cli.ts up` first.",
    );
  const client = createClient({
    url: urls.database,
    authToken: fakes.databaseToken,
  });
  try {
    const users = await seed(client, plan, fakes.authSecret);
    console.log(JSON.stringify({ users }, null, 2));
  } finally {
    client.close();
  }
}

/** `device` is a simulator UDID; defaults to `booted`, which is ambiguous when several are booted. */
function iosTrust(device = "booted") {
  ensureCertificates();
  const developerDir =
    process.env.DEVELOPER_DIR ??
    "/Applications/Xcode-26.3.0.app/Contents/Developer";
  const result = Bun.spawnSync(
    ["xcrun", "simctl", "keychain", device, "add-root-cert", paths.caCert],
    {
      env: { ...process.env, DEVELOPER_DIR: developerDir },
      stdout: "inherit",
      stderr: "inherit",
    },
  );
  if (result.exitCode !== 0)
    fail(
      `Could not add the CA to simulator ${device}. Boot it (or pass its UDID from \`xcrun simctl list devices booted\`) and retry.`,
    );
  info(`iOS Simulator ${device} now trusts the native-dev upload host.`);
}

/** Runs a command and returns its trimmed stdout, throwing with `what` and the output on failure. */
const run = (command: string[], what: string) => {
  const result = Bun.spawnSync(command, { stdout: "pipe", stderr: "pipe" });
  if (result.exitCode !== 0)
    throw new Error(
      `${what} failed (exit ${result.exitCode}): ${result.stderr.toString().trim() || result.stdout.toString().trim()}`,
    );
  return result.stdout.toString().trim();
};

/**
 * Installs the local CA in an emulator's user certificate store, the same file
 * Settings > Install certificate writes. Needs `adb root`, which Google APIs
 * emulator images allow and Play Store images refuse (install it through
 * Settings there). adbd is put back to unprivileged afterwards unless it was
 * already root. `serial` picks the emulator when several are attached.
 */
function androidTrust(serial?: string) {
  ensureCertificates();
  const adb = (args: string[], what: string) =>
    run(["adb", ...(serial ? ["-s", serial] : []), ...args], what);
  let rooted = false;
  let failure: string | undefined;
  try {
    // Android names user CAs by OpenSSL's old subject hash and stores them as DER.
    const name = `${run(["openssl", "x509", "-subject_hash_old", "-noout", "-in", paths.caCert], "Hashing the CA subject")}.0`;
    const der = join(paths.tls, name);
    run(
      ["openssl", "x509", "-in", paths.caCert, "-outform", "DER", "-out", der],
      "Converting the CA to DER",
    );
    if (adb(["shell", "id -u"], "Checking adbd's user") !== "0") {
      adb(
        ["root"],
        "adb root (Play Store emulator images refuse it; install the CA through Settings instead)",
      );
      rooted = true;
      adb(["wait-for-device"], "Waiting for adbd to restart as root");
    }
    const dir = "/data/misc/user/0/cacerts-added";
    adb(["shell", `mkdir -p ${dir}`], `Creating ${dir}`);
    adb(["push", der, `${dir}/${name}`], "Pushing the CA");
    adb(
      [
        "shell",
        `chown system:system ${dir} ${dir}/${name} && chmod 755 ${dir} && chmod 644 ${dir}/${name} && restorecon -R ${dir}`,
      ],
      "Setting the CA's owner, mode and SELinux label",
    );
  } catch (error) {
    failure = error instanceof Error ? error.message : String(error);
  } finally {
    if (rooted) restoreAdbd(adb);
  }
  if (failure !== undefined) fail(failure);
  // Restarting adbd (root and unroot) drops every `adb reverse` forward.
  if (rooted) androidReverse(serial);
  info(
    "The emulator now trusts the native-dev upload host (/data/misc/user/0/cacerts-added). Restart the app if it was running.",
  );
}

function restoreAdbd(adb: (args: string[], what: string) => string) {
  try {
    adb(["unroot"], "adb unroot");
    adb(["wait-for-device"], "Waiting for adbd to restart unprivileged");
  } catch (error) {
    info(
      `adbd may still be running as root: ${error instanceof Error ? error.message : String(error)}. Run \`adb unroot\` to restore it.`,
    );
  }
}

function androidReverse(serial?: string) {
  for (const port of [ports.api, ports.ingest, ports.files]) {
    const result = Bun.spawnSync(
      [
        "adb",
        ...(serial ? ["-s", serial] : []),
        "reverse",
        `tcp:${port}`,
        `tcp:${port}`,
      ],
      { stdout: "inherit", stderr: "inherit" },
    );
    if (result.exitCode !== 0)
      fail(
        `adb reverse tcp:${port} failed. Start the emulator and make sure adb is on PATH.`,
      );
  }
  info(
    `Forwarded ports ${ports.api}, ${ports.ingest}, ${ports.files} from the emulator to this machine.`,
  );
}

const [command, ...rest] = process.argv.slice(2);
switch (command) {
  case "up":
    await up();
    break;
  case "down":
    await down();
    break;
  case "reset":
    await reset();
    break;
  case "status":
    await status();
    break;
  case "seed":
    await runSeed(rest);
    break;
  case "ios-trust":
    iosTrust(rest[0]);
    break;
  case "android-trust":
    androidTrust(rest[0]);
    break;
  case "android-reverse":
    androidReverse();
    break;
  default:
    fail(
      `Unknown command ${command ?? "(none)"}. Use up, down, reset, status, seed, ios-trust, android-trust, or android-reverse.`,
    );
}
