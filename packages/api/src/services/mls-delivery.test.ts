import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { MessageRetention } from "./message-retention";
import { MlsDelivery } from "./mls-delivery";
import { createSafetyTestDatabase } from "./safety-test-fixture";

const database = await createSafetyTestDatabase();

/** alice's direct whisp reached bob; carol had not upgraded before upload. */
async function partialWhisp(expiresAt: Date) {
  const deviceId = crypto.randomUUID();
  const id = crypto.randomUUID();
  await database.insert(schema.MlsDevice).values({
    id: deviceId,
    userId: "alice",
    signatureKey: "key",
    createdAt: new Date(),
  });
  await database.insert(schema.MlsDraft).values({
    id,
    senderId: "alice",
    senderDeviceId: deviceId,
    recipients: ["bob", "carol"],
    conversationIds: [],
    expiresAt,
    completedAt: new Date(),
    pendingRecipients: ["carol"],
  });
  await database.insert(schema.Message).values({
    id,
    senderId: "alice",
    fileUrl: "https://example.ufs.sh/f/partial",
    fileKey: `partial-${id}`,
  });
  const [delivery] = await database
    .insert(schema.MessageDelivery)
    .values({ messageId: id, recipientId: "bob" })
    .returning();
  if (!delivery) throw new Error("Missing fixture delivery");
  return { id, delivery };
}
async function readAll(id: string) {
  await database
    .update(schema.MessageDelivery)
    .set({ readAt: new Date() })
    .where(eq(schema.MessageDelivery.messageId, id));
}
async function state(id: string) {
  const [message] = await database
    .select()
    .from(schema.Message)
    .where(eq(schema.Message.id, id));
  const queued = await database
    .select()
    .from(schema.FileDeletion)
    .where(eq(schema.FileDeletion.fileKey, `partial-${id}`));
  return { deleted: Boolean(message?.deletedAt), queued: queued.length > 0 };
}

test("a partially delivered whisp keeps its file for pending friends until the draft expires", async () => {
  const now = new Date();
  const pending = await partialWhisp(new Date(now.getTime() + 3_600_000));
  await readAll(pending.id);
  expect(await MlsDelivery.awaitingRecipients(database, pending.id, now)).toBe(
    true,
  );
  await database.transaction((tx) => MessageRetention.purge(tx, now));
  expect(await state(pending.id)).toEqual({ deleted: false, queued: false });

  const expired = await partialWhisp(new Date(now.getTime() - 1000));
  expect(await MlsDelivery.awaitingRecipients(database, expired.id, now)).toBe(
    false,
  );
  // An unread delivery still owns the file after the pending window ends.
  await database.transaction((tx) => MessageRetention.purge(tx, now));
  expect(await state(expired.id)).toEqual({ deleted: false, queued: false });
  await readAll(expired.id);
  await database.transaction((tx) => MessageRetention.purge(tx, now));
  expect(await state(expired.id)).toEqual({ deleted: true, queued: true });
});
