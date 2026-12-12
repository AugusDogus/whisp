import { TRPCError } from "@trpc/server";
import { expect, test } from "bun:test";

import { TransactionAborted } from "@acme/db/transaction";

import { DatabaseFailure } from "./database-failure";

test("a transaction the database aborted becomes a retryable 503", () => {
  const aborted = new TransactionAborted(3, new Error("TRANSACTION_TIMEOUT"));
  const error = DatabaseFailure.retryable(
    new TRPCError({ code: "INTERNAL_SERVER_ERROR", cause: aborted }),
  );
  expect(error.code).toBe("SERVICE_UNAVAILABLE");
  expect(error.message).toContain("nothing was saved");
  expect(error.cause).toBe(aborted);
});

test("other errors pass through unchanged", () => {
  const original = new TRPCError({
    code: "INTERNAL_SERVER_ERROR",
    cause: new Error("disk full"),
  });
  expect(DatabaseFailure.retryable(original)).toBe(original);
});
