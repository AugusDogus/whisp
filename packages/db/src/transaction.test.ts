// Runs against a real sqld: its lock stealing is what aborts slow transactions.
import type { Client } from "@libsql/client";

import { createClient } from "@libsql/client";
import {
  afterAll,
  beforeAll,
  beforeEach,
  describe,
  expect,
  test,
} from "bun:test";
import { sql } from "drizzle-orm";
import { mkdtemp, rm } from "node:fs/promises";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { connect } from "./connect";
import { Transaction, TransactionAborted } from "./transaction";

// sqld rolls back a write transaction older than this once another writer waits.
const SQLD_TXN_TIMEOUT_MS = 5_000;
const sqld = Bun.which("sqld");

async function freePort() {
  const server = createServer();
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  await new Promise((resolve) => server.close(resolve));
  if (!address || typeof address === "string")
    throw new Error("Could not reserve a loopback port for sqld.");
  return address.port;
}

describe.skipIf(!sqld)("transactions against sqld", () => {
  let directory: string;
  let server: Bun.Subprocess | undefined;
  let client: Client;

  beforeAll(async () => {
    directory = await mkdtemp(join(tmpdir(), "whisp-db-transaction-"));
    const port = await freePort();
    server = Bun.spawn(
      [
        sqld ?? "sqld",
        "--db-path",
        join(directory, "db"),
        "--http-listen-addr",
        `127.0.0.1:${port}`,
        "--no-welcome",
      ],
      { stdout: "ignore", stderr: "ignore" },
    );
    const url = `http://127.0.0.1:${port}`;
    for (let attempt = 0; ; attempt++) {
      const ready = await fetch(`${url}/health`).then(
        (response) => response.ok,
        () => false,
      );
      if (ready) break;
      if (attempt > 100)
        throw new Error(`sqld did not answer ${url}/health within 10 s.`);
      await Bun.sleep(100);
    }
    client = createClient({ url });
    await client.execute("CREATE TABLE entry (label TEXT NOT NULL)");
  });

  afterAll(async () => {
    client.close();
    server?.kill();
    await server?.exited;
    await rm(directory, { recursive: true, force: true });
  });

  beforeEach(() => client.execute("DELETE FROM entry"));

  const labels = async () =>
    (await client.execute("SELECT label FROM entry ORDER BY label")).rows.map(
      (row) => row.label,
    );

  /** Holds the write lock past the timeout until a waiting writer steals it. */
  async function outlastLock(label: string) {
    const waiter = Bun.sleep(200).then(() =>
      client.execute({ sql: "INSERT INTO entry VALUES (?)", args: [label] }),
    );
    await Bun.sleep(SQLD_TXN_TIMEOUT_MS + 500);
    await waiter;
  }

  test(
    "a transaction sqld rolled back to free its write lock runs again and commits once",
    async () => {
      const db = connect(client);
      let attempts = 0;
      const result = await db.transaction(async (tx) => {
        attempts++;
        await tx.run(sql`INSERT INTO entry VALUES (${`first-${attempts}`})`);
        if (attempts === 1) await outlastLock("waiter");
        await tx.run(sql`INSERT INTO entry VALUES (${`second-${attempts}`})`);
        return attempts;
      });
      expect(result).toBe(2);
      // The aborted attempt left nothing behind.
      expect(await labels()).toEqual(["first-2", "second-2", "waiter"]);
    },
    SQLD_TXN_TIMEOUT_MS * 4,
  );

  test(
    "a transaction aborted on every attempt fails as TransactionAborted and saves nothing",
    async () => {
      const db = connect(client, { attempts: 2, delayMs: () => 0 });
      let attempts = 0;
      const failure = await db
        .transaction(async (tx) => {
          attempts++;
          await tx.run(sql`INSERT INTO entry VALUES (${`slow-${attempts}`})`);
          await outlastLock(`waiter-${attempts}`);
          await tx.run(sql`INSERT INTO entry VALUES ('never')`);
        })
        .catch((error: unknown) => error);
      expect(failure).toBeInstanceOf(TransactionAborted);
      expect(failure).toMatchObject({ attempts: 2 });
      expect(Transaction.abortedByServer(failure)).toBe(true);
      expect(await labels()).toEqual(["waiter-1", "waiter-2"]);
    },
    SQLD_TXN_TIMEOUT_MS * 6,
  );

  test("errors thrown by the body are kept and not retried", async () => {
    const db = connect(client);
    let attempts = 0;
    const failure = await db
      .transaction(async (tx) => {
        attempts++;
        await tx.run(sql`INSERT INTO entry VALUES ('rolled-back')`);
        throw new Error("business rule");
      })
      .catch((error: unknown) => error);
    expect(failure).toMatchObject({ message: "business rule" });
    expect(attempts).toBe(1);
    expect(await labels()).toEqual([]);
  });
});
