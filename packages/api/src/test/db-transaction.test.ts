import type { Sqld } from "./sqld";
// Runs against a real sqld (skipped without one): its lock stealing is what
// aborts slow transactions. Tests @acme/db/connect, which has no test runner.
import type { Client } from "@libsql/client";

import { createClient } from "@libsql/client";
import {
  afterAll,
  beforeAll,
  beforeEach,
  describe,
  expect,
  setDefaultTimeout,
  test,
} from "bun:test";
import { sql } from "drizzle-orm";

import { connect } from "@acme/db/connect";
import { Transaction, TransactionAborted } from "@acme/db/transaction";

import {
  outlastWriteLock,
  SQLD_TXN_TIMEOUT_MS,
  SQLD_TEST_TIMEOUT_MS,
  sqldBinary,
  startSqld,
} from "./sqld";

setDefaultTimeout(SQLD_TEST_TIMEOUT_MS);

describe.skipIf(!sqldBinary)("transactions against sqld", () => {
  let sqld: Sqld;
  let client: Client;

  beforeAll(async () => {
    sqld = await startSqld(sqldBinary ?? "sqld");
    client = sqld.client;
    await client.execute("CREATE TABLE entry (label TEXT NOT NULL)");
  });

  afterAll(() => sqld?.stop());

  beforeEach(() => client.execute("DELETE FROM entry"));

  const labels = async () =>
    (await client.execute("SELECT label FROM entry ORDER BY label")).rows.map(
      (row) => row.label,
    );

  const outlastLock = (label: string) =>
    outlastWriteLock(() =>
      client.execute({ sql: "INSERT INTO entry VALUES (?)", args: [label] }),
    );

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
      const db = connect(client, { policy: { attempts: 2, delayMs: () => 0 } });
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

  test(
    "a commit whose response was lost is not run again",
    async () => {
      // The COMMIT reaches sqld and commits; its response never arrives.
      const lossy = createClient({
        url: sqld.url,
        fetch: async (request: Request) => {
          const body = await request.clone().text();
          const response = await fetch(request);
          if (body.includes("COMMIT")) throw new TypeError("fetch failed");
          return response;
        },
      });
      const db = connect(lossy, { policy: { attempts: 3, delayMs: () => 0 } });
      let attempts = 0;
      const failure = await db
        .transaction(async (tx) => {
          attempts++;
          await tx.run(sql`INSERT INTO entry VALUES (${`once-${attempts}`})`);
        })
        .catch((error: unknown) => error);
      lossy.close();
      expect(failure).toBeInstanceOf(Error);
      expect(failure).not.toBeInstanceOf(TransactionAborted);
      expect(attempts).toBe(1);
      expect(await labels()).toEqual(["once-1"]);
    },
    SQLD_TXN_TIMEOUT_MS,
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

// drizzle rolls back when COMMIT fails. A ROLLBACK that finds no transaction
// may follow a COMMIT that succeeded but whose response was lost, so only a
// COMMIT the server refused may run the body again.
describe("Transaction.retrying after the body returned", () => {
  const noDelay = { attempts: 3, delayMs: () => 0 };

  test("a rollback that finds no transaction is not retried", async () => {
    let attempts = 0;
    const run = Transaction.retrying(
      async <T>(body: (tx: null) => Promise<T>) => {
        await body(null);
        // COMMIT's response was lost; drizzle's ROLLBACK then finds nothing.
        throw new Error(
          "SQLITE_ERROR: cannot rollback - no transaction is active",
        );
      },
      noDelay,
    );
    const failure = await run(() => Promise.resolve(attempts++)).catch(
      (error: unknown) => error,
    );
    expect(attempts).toBe(1);
    expect(failure).toMatchObject({
      message: "SQLITE_ERROR: cannot rollback - no transaction is active",
    });
  });

  test("a commit the server refused without a transaction runs again", async () => {
    let attempts = 0;
    const run = Transaction.retrying(
      async <T>(body: (tx: null) => Promise<T>) => {
        const result = await body(null);
        if (attempts === 1)
          throw new Error(
            "SQLITE_ERROR: cannot commit - no transaction is active",
          );
        return result;
      },
      noDelay,
    );
    expect(await run(() => Promise.resolve(++attempts))).toBe(2);
  });
});
