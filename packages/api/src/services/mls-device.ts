import { z } from "zod/v4";

import { and, eq, isNull } from "@acme/db";
import { MlsDevice, type ReceiptPublicKey } from "@acme/db/schema";

import { mlsConflict, type MlsDatabase } from "./mls";
import { verifyReceiptKey } from "./receipt-copies";

export const signatureKey = z
  .string()
  .length(44)
  .regex(/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/)
  .refine(
    (value) => Buffer.from(value, "base64").length === 32,
    "Expected an Ed25519 public key",
  );

export const pqSignatureKey = z
  .string()
  .length(3456)
  .regex(/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/)
  .refine(
    (value) => Buffer.from(value, "base64").length === 2592,
    "Expected an ML-DSA-87 public key",
  );

/** Caller holds a transaction, including any draft preparation. */
export async function registerMlsDevice(
  tx: MlsDatabase,
  userId: string,
  input: {
    deviceId: string;
    signatureKey: string;
    pqSignatureKey?: string;
    name?: string;
    receiptKey?: ReceiptPublicKey;
  },
) {
  if (input.receiptKey)
    verifyReceiptKey(
      userId,
      input.deviceId,
      input.signatureKey,
      input.receiptKey,
    );
  const [existing] = await tx
    .select()
    .from(MlsDevice)
    .where(eq(MlsDevice.id, input.deviceId));
  if (existing) {
    if (
      existing.userId !== userId ||
      existing.signatureKey !== input.signatureKey ||
      (existing.pqSignatureKey &&
        input.pqSignatureKey &&
        existing.pqSignatureKey !== input.pqSignatureKey) ||
      (existing.receiptKey &&
        input.receiptKey &&
        existing.receiptKey.publicKey !== input.receiptKey.publicKey) ||
      existing.revokedAt
    )
      mlsConflict(
        "This device identity cannot be replaced. Register a new encryption device.",
        "device_unavailable",
      );
    const updates: Partial<typeof MlsDevice.$inferInsert> = {};
    if (input.name !== undefined && input.name !== existing.name)
      updates.name = input.name;
    if (input.receiptKey && !existing.receiptKey)
      updates.receiptKey = input.receiptKey;
    if (input.pqSignatureKey && !existing.pqSignatureKey)
      updates.pqSignatureKey = input.pqSignatureKey;
    if (Object.keys(updates).length)
      await tx
        .update(MlsDevice)
        .set(updates)
        .where(eq(MlsDevice.id, input.deviceId));
    return;
  }
  const devices = await tx
    .select()
    .from(MlsDevice)
    .where(and(eq(MlsDevice.userId, userId), isNull(MlsDevice.revokedAt)));
  if (devices.length >= 10)
    mlsConflict(
      "Ten encryption devices are registered. Remove a lost or unused device before adding another.",
    );
  await tx.insert(MlsDevice).values({
    id: input.deviceId,
    userId,
    signatureKey: input.signatureKey,
    pqSignatureKey: input.pqSignatureKey,
    receiptKey: input.receiptKey,
    name: input.name,
    createdAt: new Date(),
  });
}
