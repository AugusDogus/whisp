// Fixed local configuration for the native dev stack. Every secret here is a
// public, local-only fake: nothing in this file may ever reach a deployed server.
import { join, resolve } from "node:path";

const port = (name: string, fallback: number): number => {
  const raw = process.env[name];
  if (raw === undefined || raw === "") return fallback;
  const value = Number(raw);
  if (!Number.isInteger(value) || value < 1 || value > 65535)
    throw new Error(
      `${name}=${raw} is not a TCP port. Unset it or use a number from 1 to 65535.`,
    );
  return value;
};

const hostFromEnv = (name: string, fallback: string): string => {
  const value = process.env[name] ?? fallback;
  if (!/^[A-Za-z0-9.-]+$/.test(value))
    throw new Error(
      `${name}=${value} must be a hostname or IPv4 address reachable from the simulator or emulator.`,
    );
  return value;
};

export const repoRoot = resolve(import.meta.dir, "../..");
export const toolDir = import.meta.dir;
export const dataDir = process.env.NATIVE_DEV_DATA_DIR
  ? resolve(process.env.NATIVE_DEV_DATA_DIR)
  : join(toolDir, ".data");

export const ports = {
  api: port("NATIVE_DEV_API_PORT", 3000),
  sqld: port("NATIVE_DEV_SQLD_PORT", 18080),
  redis: port("NATIVE_DEV_REDIS_PORT", 18079),
  ingest: port("NATIVE_DEV_INGEST_PORT", 18443),
  files: port("NATIVE_DEV_FILES_PORT", 18082),
} as const;

/** Host that devices use for the upload ingest and file URLs the server hands
 * out. `localhost` works for the iOS Simulator and, with `adb reverse`, for the
 * Android emulator. A LAN IP works for both and for physical devices. */
export const publicHost = hostFromEnv("NATIVE_DEV_PUBLIC_HOST", "localhost");

/** Where the API, ingest and file server listen. Loopback unless devices need a
 * LAN host: the fakes accept anyone holding the public fake keys in this file
 * (deleting uploads, registering callbacks), so they must not face the network
 * by default. The iOS Simulator and the emulator (10.0.2.2, `adb reverse`)
 * reach loopback. */
export const bindHostFor = (host: string): string =>
  host === "localhost" || host.startsWith("127.") ? "127.0.0.1" : "0.0.0.0";

export const bindHost = bindHostFor(publicHost);

/** True when the stack is reachable from other machines on the network. */
export const exposedToLan = bindHost !== "127.0.0.1";

export const paths = {
  db: join(dataDir, "db"),
  uploads: join(dataDir, "uploads"),
  logs: join(dataDir, "logs"),
  tls: join(dataDir, "tls"),
  state: join(dataDir, "state.json"),
  caCert: join(dataDir, "tls", "ca.pem"),
  serverCert: join(dataDir, "tls", "server.pem"),
  serverKey: join(dataDir, "tls", "server.key"),
} as const;

export const fakes = {
  authSecret: "native-dev-auth-secret-local-only-not-a-real-secret",
  databaseToken: "native-dev-database-token",
  redisToken: "native-dev-redis-token",
  uploadthing: {
    apiKey: "sk_native_dev_local_only_not_a_real_key",
    appId: "nativedevapp",
    region: "local",
  },
} as const;

export const urls = {
  api: `http://localhost:${ports.api}`,
  apiLoopback: `http://127.0.0.1:${ports.api}`,
  database: `http://127.0.0.1:${ports.sqld}`,
  redis: `http://127.0.0.1:${ports.redis}`,
  /** Presigned upload URLs. whisp_mls only accepts https upload targets. */
  ingestPublic: `https://${publicHost}:${ports.ingest}`,
  /** The same server as seen from the Next.js process on this machine. */
  ingestLoopback: `https://127.0.0.1:${ports.ingest}`,
  filesPublic: `http://${publicHost}:${ports.files}`,
} as const;

export const uploadthingToken = Buffer.from(
  JSON.stringify({
    apiKey: fakes.uploadthing.apiKey,
    appId: fakes.uploadthing.appId,
    regions: [fakes.uploadthing.region],
    ingestHost: `${publicHost}:${ports.ingest}`,
  }),
).toString("base64");

/** Environment for `next dev`. Built from scratch so nothing from the caller's
 * shell (production URLs, Vercel or preview variables, real tokens) leaks in. */
export function apiEnvironment(): Record<string, string> {
  const inherited = [
    "PATH",
    "HOME",
    "TMPDIR",
    "USER",
    "LOGNAME",
    "LANG",
    "SHELL",
    "TERM",
  ];
  const env: Record<string, string> = {};
  for (const name of inherited) {
    const value = process.env[name];
    if (value !== undefined) env[name] = value;
  }
  return {
    ...env,
    NODE_ENV: "development",
    NEXT_TELEMETRY_DISABLED: "1",
    LOCAL_URL: urls.api,
    DATABASE_URL: urls.database,
    DATABASE_TOKEN: fakes.databaseToken,
    AUTH_SECRET: fakes.authSecret,
    OAUTH_PROXY_SECRET: "native-dev-oauth-proxy-secret-local-only-0000",
    AUTH_DISCORD_ID: "native-dev-discord-client-id",
    AUTH_DISCORD_SECRET: "native-dev-discord-client-secret",
    DISCORD_BOT_TOKEN: "native-dev-discord-bot-token",
    UPSTASH_REDIS_REST_URL: urls.redis,
    UPSTASH_REDIS_REST_TOKEN: fakes.redisToken,
    UPLOADTHING_TOKEN: uploadthingToken,
    UPLOADTHING_INGEST_URL: urls.ingestPublic,
    UPLOADTHING_API_URL: urls.ingestLoopback,
    // Production-style callbacks (the fake ingest calls the server directly)
    // instead of the dev-mode metadata stream.
    UPLOADTHING_IS_DEV: "false",
    UPLOADTHING_CALLBACK_URL: `${urls.apiLoopback}/api/uploadthing`,
    // Trust the local CA for server-side calls to the fake ingest.
    NODE_EXTRA_CA_CERTS: paths.caCert,
  };
}
