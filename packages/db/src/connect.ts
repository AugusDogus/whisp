import type { TransactionRetryPolicy } from "./transaction";
import type { Client } from "@libsql/client";

import { drizzle } from "drizzle-orm/libsql";

import * as schema from "./schema";
import { Transaction } from "./transaction";

/**
 * The drizzle database for `client`. Its `transaction` reruns a transaction
 * the server aborted before COMMIT (see `./transaction`).
 */
export function connect(
  client: Client,
  policy: TransactionRetryPolicy = Transaction.policy,
) {
  const database = drizzle({ client, schema });
  database.transaction = Transaction.retrying(
    database.transaction.bind(database),
    policy,
  );
  return database;
}
