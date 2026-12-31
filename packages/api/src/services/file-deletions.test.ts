import { expect, test } from "bun:test";

import * as schema from "@acme/db/schema";

import { PreviewScope } from "../uploadthing/preview-scope";
import { FileDeletions } from "./file-deletions";
import { createSafetyTestDatabase } from "./safety-test-fixture";

const db = await createSafetyTestDatabase();

test("deleteOrQueue removes preview tracking on success without enqueueing retry", async () => {
  const scope = PreviewScope.parse("42");
  await db.insert(schema.PreviewUpload).values({
    fileKey: "ok-key",
    customId: `${scope.prefix}${crypto.randomUUID()}`,
  });

  const outcome = await FileDeletions.deleteOrQueue(
    db,
    scope,
    "ok-key",
    async () => ({ success: true }),
  );
  expect(outcome).toEqual({ status: "deleted" });
  expect(await db.select().from(schema.FileDeletion)).toHaveLength(0);
  expect(await db.select().from(schema.PreviewUpload)).toHaveLength(0);
});

test("deleteOrQueue enqueues failed or thrown deletes so FileDeletions.run retries them", async () => {
  const returnedFalse = await FileDeletions.deleteOrQueue(
    db,
    undefined,
    "false-key",
    async () => ({ success: false }),
  );
  expect(returnedFalse).toEqual({ status: "queued" });

  const boom = new Error("storage unavailable");
  const threw = await FileDeletions.deleteOrQueue(
    db,
    undefined,
    "throw-key",
    async () => {
      throw boom;
    },
  );
  expect(threw).toEqual({ status: "queued", error: boom });

  const queued = (await db.select().from(schema.FileDeletion)).map(
    (row) => row.fileKey,
  );
  expect(new Set(queued)).toEqual(new Set(["false-key", "throw-key"]));

  const deleted: string[] = [];
  const summary = await FileDeletions.run(db, undefined, async (key) => {
    deleted.push(key);
    return { success: true };
  });
  expect(summary).toEqual({ deleted: 2, failed: 0 });
  expect(new Set(deleted)).toEqual(new Set(["false-key", "throw-key"]));
  expect(await db.select().from(schema.FileDeletion)).toHaveLength(0);
});
