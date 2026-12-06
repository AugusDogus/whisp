import { TRPCError } from "@trpc/server";

import { and, asc, eq, gt, inArray, isNotNull, isNull, lte } from "@acme/db";
import {
  type MlsConversation,
  MlsKeyPackage,
  MlsOperation,
} from "@acme/db/schema";

import {
  conversationRoster,
  conversationUsers,
  mlsConflict,
  type MlsDatabase,
} from "./mls";

/** Caller authorized the device and conversation and holds a transaction. */
export async function beginMlsOperation(
  tx: MlsDatabase,
  conversation: typeof MlsConversation.$inferSelect,
  input: { deviceId: string; revision: number },
) {
  if (conversation.revision !== input.revision)
    throw new TRPCError({
      code: "CONFLICT",
      message: "The conversation advanced. Sync and retry the send.",
    });
  if (
    conversation.revision > 0 &&
    !conversation.members.some((m) => m.deviceId === input.deviceId)
  )
    mlsConflict(
      "This device must receive a Welcome from an existing conversation member before sending.",
      "device_unavailable",
    );
  const desired = await conversationRoster(
    tx,
    await conversationUsers(tx, conversation),
  );
  const operationId = crypto.randomUUID();
  await tx.insert(MlsOperation).values({
    id: operationId,
    conversationId: conversation.id,
    deviceId: input.deviceId,
    baseRevision: input.revision,
    members: desired,
    expiresAt: new Date(Date.now() + 600_000),
  });
  const packages = [];
  for (const device of desired) {
    if (
      device.deviceId === input.deviceId ||
      conversation.members.some((m) => m.deviceId === device.deviceId)
    )
      continue;
    const [key] = await tx
      .select()
      .from(MlsKeyPackage)
      .where(
        and(
          eq(MlsKeyPackage.deviceId, device.deviceId),
          // A group's suite is fixed, so only matching KeyPackages can join.
          eq(MlsKeyPackage.ciphersuite, conversation.ciphersuite),
          isNull(MlsKeyPackage.operationId),
          gt(MlsKeyPackage.expiresAt, new Date()),
        ),
      )
      // Spend one-time keys first; the last-resort key is reused afterward.
      .orderBy(asc(MlsKeyPackage.lastResort))
      .limit(1);
    if (!key)
      mlsConflict(
        "A member device has no unused encryption keys. Ask them to open whisp, then retry.",
        "recipient_update_required",
      );
    if (key.lastResort) {
      // Drop this device's claims whose operation ended without a Welcome, so
      // repeated begin/cancel cycles cannot grow its key rows without bound.
      await tx.delete(MlsKeyPackage).where(
        and(
          eq(MlsKeyPackage.deviceId, key.deviceId),
          isNotNull(MlsKeyPackage.sourceId),
          inArray(
            MlsKeyPackage.operationId,
            tx
              .select({ id: MlsOperation.id })
              .from(MlsOperation)
              .where(
                and(
                  isNull(MlsOperation.revision),
                  lte(MlsOperation.expiresAt, new Date()),
                ),
              ),
          ),
        ),
      );
      // Claim a single-use copy so Welcomes and retention stay one per claim.
      const copy = {
        id: crypto.randomUUID(),
        deviceId: key.deviceId,
        data: key.data,
        ciphersuite: key.ciphersuite,
        expiresAt: key.expiresAt,
        operationId,
        sourceId: key.id,
      };
      await tx.insert(MlsKeyPackage).values(copy);
      packages.push({ ...device, keyPackageId: copy.id, data: key.data });
      continue;
    }
    const claimed = await tx
      .update(MlsKeyPackage)
      .set({ operationId })
      .where(
        and(eq(MlsKeyPackage.id, key.id), isNull(MlsKeyPackage.operationId)),
      )
      .returning();
    if (claimed.length !== 1)
      throw new TRPCError({
        code: "CONFLICT",
        message: "An encryption key was reserved concurrently. Retry the send.",
      });
    packages.push({ ...device, keyPackageId: key.id, data: key.data });
  }
  return {
    operationId,
    members: desired,
    packages,
    ciphersuite: conversation.ciphersuite,
  };
}
