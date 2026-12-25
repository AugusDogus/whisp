import type { Client } from "@libsql/client";

import { createClient } from "@libsql/client";
import { mkdtemp, rm } from "node:fs/promises";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";

/**
 * sqld rolls back a write transaction older than this once another writer
 * waits for the lock (libsql-server `TXN_TIMEOUT`).
 */
export const SQLD_TXN_TIMEOUT_MS = 5_000;

/** How long a busy machine gets to start sqld. */
const START_TIMEOUT_MS = 20_000;

/**
 * Pass this to `setDefaultTimeout` in every file that calls `startSqld`. Bun stops
 * a hook after 5 s, before startSqld could finish or say what went wrong, and
 * keeps the setting per file, so it cannot be set here.
 */
export const SQLD_TEST_TIMEOUT_MS = START_TIMEOUT_MS + 10_000;

/** `sqld` on PATH; tests that need its HTTP transactions skip without it. */
export const sqldBinary = Bun.which("sqld");

async function freePort() {
  const server = createServer();
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  await new Promise((resolve) => server.close(resolve));
  if (!address || typeof address === "string")
    throw new Error("Could not reserve a loopback port for sqld.");
  return address.port;
}

export type Sqld = { url: string; client: Client; stop: () => Promise<void> };

/** A throwaway sqld on a free loopback port, with an HTTP (Hrana) client. */
export async function startSqld(binary: string): Promise<Sqld> {
  const directory = await mkdtemp(join(tmpdir(), "whisp-sqld-test-"));
  const port = await freePort();
  const server = Bun.spawn(
    [
      binary,
      "--db-path",
      join(directory, "db"),
      "--http-listen-addr",
      `127.0.0.1:${port}`,
      "--no-welcome",
    ],
    { stdout: "ignore", stderr: "ignore" },
  );
  const url = `http://127.0.0.1:${port}`;
  const deadline = Date.now() + START_TIMEOUT_MS;
  for (;;) {
    const ready = await fetch(`${url}/health`).then(
      (response) => response.ok,
      () => false,
    );
    if (ready) break;
    if (server.exitCode !== null)
      throw new Error(
        `sqld exited with code ${server.exitCode} before it answered ${url}/health.`,
      );
    if (Date.now() > deadline) {
      server.kill();
      throw new Error(
        `sqld did not answer ${url}/health within ${START_TIMEOUT_MS / 1000} s.`,
      );
    }
    await Bun.sleep(100);
  }
  const client = createClient({ url });
  return {
    url,
    client,
    stop: async () => {
      client.close();
      server.kill();
      await server.exited;
      await rm(directory, { recursive: true, force: true });
    },
  };
}

/**
 * Holds the caller (inside a transaction) past sqld's transaction timeout
 * while `write` waits for the lock, so sqld aborts the caller's transaction
 * and gives the lock to `write`. This is what a stalled API process does.
 */
export async function outlastWriteLock(write: () => Promise<unknown>) {
  const waiter = Bun.sleep(200).then(write);
  await Bun.sleep(SQLD_TXN_TIMEOUT_MS + 500);
  await waiter;
}
