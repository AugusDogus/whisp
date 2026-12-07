import { TRPCError } from "@trpc/server";

import { TransactionAborted } from "@acme/db/transaction";

export const DatabaseFailure = {
  /**
   * A transaction the database rolled back under load (see
   * `@acme/db/transaction`) becomes 503 SERVICE_UNAVAILABLE, which clients
   * retry, instead of a 500. Nothing was saved, so retrying is safe. Other
   * errors are returned unchanged.
   */
  retryable(error: TRPCError): TRPCError {
    if (!TransactionAborted.is(error.cause)) return error;
    return new TRPCError({
      code: "SERVICE_UNAVAILABLE",
      message:
        "whisp is busy right now and nothing was saved. Retry in a moment.",
      cause: error.cause,
    });
  },
} as const;
