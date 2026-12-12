import type { TransactionRetryPolicy } from "./transaction";
import type { Client } from "@libsql/client";
import type { Logger } from "drizzle-orm";

import { drizzle } from "drizzle-orm/libsql";

import * as schema from "./schema";
import { Transaction } from "./transaction";

/**
 * The drizzle database for `client`. Its `transaction` reruns a transaction
 * the server aborted before COMMIT (see `./transaction`).
 */
export function connect(
  client: Client,
  options: { policy?: TransactionRetryPolicy; logger?: Logger } = {},
) {
  const database = drizzle({ client, schema, logger: options.logger });
  database.transaction = Transaction.retrying(
    database.transaction.bind(database),
    options.policy,
  );
  return database;
}
