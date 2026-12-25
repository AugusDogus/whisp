import type { Sqld } from "../test/sqld";
// mls.publish over sqld's HTTP transactions when the API stalls inside the
// transaction (a loaded machine or a busy serverless instance): sqld rolls the
// transaction back to unblock other writers. Skipped without sqld on PATH.
import type { Client, Transaction } from "@libsql/client";

import { initTRPC } from "@trpc/server";
import { afterAll, beforeAll, describe, expect, mock, test } from "bun:test";

import { connect } from "@acme/db/connect";

import {
  outlastWriteLock,
  SQLD_TXN_TIMEOUT_MS,
  sqldBinary,
  startSqld,
} from "../test/sqld";

type Database = ReturnType<typeof connect>;
const t = initTRPC
  .context<{ db: Database; session: { user: { id: string } } }>()
  .create();
mock.module("../trpc", () => ({
  protectedProcedure: t.procedure,
  sharingProcedure: t.procedure,
}));
const { mlsRouter } = await import("./mls");
const router = t.router(mlsRouter);

const signatureKey = Buffer.alloc(32, 1).toString("base64");
function keyPackage() {
  const header = Buffer.alloc(8);
  [1, 5, 1, 1].forEach((word, index) => header.writeUInt16BE(word, index * 2));
  return Buffer.concat([header, Buffer.from(crypto.randomUUID())]).toString(
    "base64",
  );
}

/** Proxied property `name` of `target`, with methods bound to `target`. */
function forward(target: object, name: string | symbol): unknown {
  const value: unknown = Reflect.get(target, name);
  // libSQL keeps state in private fields, which a Proxy receiver cannot reach.
  return typeof value === "function" ? value.bind(target) : value;
}

/**
 * `client`, except that the statement number `statement` of the next
 * transaction first waits for `stall`.
 */
function stallNextTransaction(
  client: Client,
  statement: number,
  stall: () => Promise<void>,
): Client {
  let armed = true;
  return new Proxy(client, {
    get(target, property) {
      if (property !== "transaction") return forward(target, property);
      return async (...args: Parameters<Client["transaction"]>) => {
        const tx = await target.transaction(...args);
        if (!armed) return tx;
        armed = false;
        let executed = 0;
        return new Proxy(tx, {
          get(inner, name) {
            if (name !== "execute") return forward(inner, name);
            return async (...stmt: Parameters<Transaction["execute"]>) => {
              if (++executed === statement) await stall();
              return inner.execute(...stmt);
            };
          },
        });
      };
    },
  });
}

describe.skipIf(!sqldBinary)("mls.publish under a stalled API", () => {
  let sqld: Sqld;

  // Longer than the 10 s startSqld waits for the server.
  beforeAll(async () => {
    sqld = await startSqld(sqldBinary ?? "sqld");
    await sqld.client.executeMultiple(
      "CREATE TABLE user (id TEXT PRIMARY KEY, name TEXT); INSERT INTO user (id) VALUES ('alice'), ('bob');",
    );
    for (const migration of [
      "0003_mls.sql",
      "0004_mls_device_names.sql",
      "0009_mls_last_resort_keys.sql",
      "0010_mls_ciphersuites.sql",
      "0018_encrypted_receipts.sql",
      "0022_mls_pq_signature_key.sql",
    ])
      await sqld.client.executeMultiple(
        await Bun.file(
          new URL(`../../../db/drizzle/${migration}`, import.meta.url),
        ).text(),
      );
  }, 30_000);

  afterAll(async () => {
    mock.restore();
    await sqld?.stop();
  });

  test(
    "a publish whose transaction sqld rolled back is applied exactly once",
    async () => {
      const deviceId = crypto.randomUUID();
      const plain = router.createCaller({
        db: connect(sqld.client),
        session: { user: { id: "alice" } },
      });
      await plain.register({ deviceId, signatureKey });
      // Another user's write queues behind the stalled publish and makes
      // sqld abort it, as concurrent requests did in the failing e2e run.
      const other = router.createCaller({
        db: connect(sqld.client),
        session: { user: { id: "bob" } },
      });
      const stalled = router.createCaller({
        db: connect(
          stallNextTransaction(sqld.client, 2, () =>
            outlastWriteLock(() =>
              other.register({ deviceId: crypto.randomUUID(), signatureKey }),
            ),
          ),
        ),
        session: { user: { id: "alice" } },
      });
      const packages = Array.from({ length: 4 }, () => ({
        id: crypto.randomUUID(),
        data: keyPackage(),
      }));

      expect(await stalled.publish({ deviceId, packages })).toEqual({
        ok: true,
      });

      expect(new Set(await plain.inventory({ deviceId }))).toEqual(
        new Set(packages.map((p) => p.id)),
      );
      const [device] = await plain.devices();
      expect(device?.ciphersuites).toEqual([1]);
      expect(
        (
          await sqld.client.execute(
            "SELECT count(*) AS count FROM mls_device WHERE userId = 'bob'",
          )
        ).rows[0]?.count,
      ).toBe(1);
    },
    SQLD_TXN_TIMEOUT_MS * 4,
  );
});
