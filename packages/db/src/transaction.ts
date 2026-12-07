/**
 * Interactive transactions over libSQL HTTP (sqld locally, Turso in
 * production) take the database's single write lock at BEGIN IMMEDIATE and
 * keep it for one HTTP round trip per statement until COMMIT. When a
 * transaction has held the lock longer than the server's transaction timeout
 * (5 s in sqld) and another writer is waiting, the server rolls it back and
 * hands the lock on. The next statement then fails with TRANSACTION_TIMEOUT,
 * and drizzle's ROLLBACK fails with "cannot rollback - no transaction is
 * active", which replaces the real cause. A busy API process alone can stretch
 * a few statements past the timeout.
 *
 * `Transaction.retrying` runs such a transaction again, since the server rolled
 * back every write of the aborted attempt, and after the last attempt throws
 * `TransactionAborted` so callers can answer with a retryable error. Bodies
 * must therefore only touch the database: no network calls or other side
 * effects that a second attempt would repeat.
 *
 * Once the body has returned, only a COMMIT the server refused (it had already
 * rolled the transaction back, or the client never sent it) runs the body
 * again. Any other failure there is ambiguous: the COMMIT may have succeeded
 * with its response lost, and drizzle's ROLLBACK after it would then report
 * that no transaction is active. That failure is passed on, never retried.
 */

/** Rolled back by the database on every attempt; nothing was saved. */
export class TransactionAborted extends Error {
  readonly _tag = "TransactionAborted";

  constructor(
    readonly attempts: number,
    cause: unknown,
  ) {
    super(
      `The database rolled back this transaction on all ${attempts} attempts before it could commit, because it held the write lock past the server's transaction timeout while other writes waited (usually heavy load). Nothing was saved. Retry the request; if this persists, the database or API is overloaded.`,
      { cause },
    );
    this.name = "TransactionAborted";
  }

  static is(error: unknown): error is TransactionAborted {
    return error instanceof TransactionAborted;
  }
}

export type TransactionRetryPolicy = {
  /** Total attempts, including the first. */
  attempts: number;
  /** Pause before retry number `retry` (1-based). */
  delayMs: (retry: number) => number;
};

type Run<Tx, Config> = <T>(
  body: (tx: Tx) => Promise<T>,
  config?: Config,
) => Promise<T>;

// Codes from @libsql/client (LibsqlError.code) and sqld's Hrana errors.
const abortedCodes = new Set([
  // sqld rolled the transaction back to give its write lock to a waiter.
  "TRANSACTION_TIMEOUT",
  // sqld refused to start another transaction.
  "TRANSACTION_BUSY",
  // The client skipped a statement because the server had left the
  // transaction, or closed the stream after a failed BEGIN.
  "TRANSACTION_CLOSED",
  "SQLITE_BUSY",
]);

function* causes(error: unknown) {
  let current: unknown = error;
  for (let depth = 0; depth < 8 && current instanceof Error; depth++) {
    yield current;
    current = current.cause;
  }
}

function code(error: Error) {
  return "code" in error && typeof error.code === "string"
    ? error.code
    : undefined;
}

/** The server ended the transaction without committing it. */
function noActiveTransaction(error: unknown) {
  return [...causes(error)].some((e) =>
    e.message.includes("no transaction is active"),
  );
}

/**
 * COMMIT itself failed without committing: sqld had already rolled back, the
 * client refused to send it on a closed stream, or the database was busy.
 */
function commitRefused(error: unknown) {
  return [...causes(error)].some(
    (e) =>
      e.message.includes("cannot commit - no transaction is active") ||
      abortedCodes.has(code(e) ?? ""),
  );
}

/**
 * The database aborted the transaction before COMMIT, so none of its writes
 * were kept. A failed COMMIT over the network is not included: it may have
 * committed.
 */
function abortedByServer(error: unknown): boolean {
  return (
    noActiveTransaction(error) ||
    [...causes(error)].some((e) => abortedCodes.has(code(e) ?? ""))
  );
}

const policy: TransactionRetryPolicy = {
  attempts: 3,
  delayMs: (retry) => 50 * 2 ** retry * (1 + Math.random()),
};

export const Transaction = {
  policy,
  abortedByServer,

  /** Wraps drizzle's `db.transaction`; see the module comment. */
  retrying<Tx, Config>(
    run: Run<Tx, Config>,
    retryPolicy: TransactionRetryPolicy = policy,
  ): Run<Tx, Config> {
    return async (body, config) => {
      for (let attempt = 1; ; attempt++) {
        let bodyError: { error: unknown } | undefined;
        let bodyReturned = false;
        try {
          return await run(async (tx) => {
            try {
              const result = await body(tx);
              bodyReturned = true;
              return result;
            } catch (error) {
              bodyError = { error };
              throw error;
            }
          }, config);
        } catch (error) {
          // drizzle's ROLLBACK fails when the server already rolled back,
          // hiding what the body threw.
          const cause =
            bodyError && noActiveTransaction(error) ? bodyError.error : error;
          const retryable = bodyReturned
            ? commitRefused(cause)
            : abortedByServer(cause);
          if (!retryable) throw cause;
          if (attempt >= retryPolicy.attempts)
            throw new TransactionAborted(attempt, cause);
          await new Promise((resolve) =>
            setTimeout(resolve, retryPolicy.delayMs(attempt)),
          );
        }
      }
    };
  },
} as const;
