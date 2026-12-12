import { TRPCError } from "@trpc/server";

import {
  and,
  asc,
  count,
  eq,
  gt,
  inArray,
  isNotNull,
  isNull,
  lte,
} from "@acme/db";
import {
  type MlsConversation,
  MlsDevice,
  MlsKeyPackage,
  MlsOperation,
} from "@acme/db/schema";

import {
  conversationRoster,
  conversationUsers,
  mlsConflict,
  type MlsDatabase,
} from "./mls";

const OPERATION_TTL_MS = 600_000;
const DAY_MS = 86_400_000;

/**
 * One-time KeyPackages one user may claim from one device per day. Beyond it,
 * that user only gets the device's reusable last-resort key, so a peer that
 * repeatedly begins and abandons operations cannot drain a device's keys.
 */
export const MLS_ONE_TIME_CLAIMS_PER_DAY = 8;

/** One-time keys `userId` claimed from each device in the last day. */
export async function recentOneTimeClaims(
  tx: MlsDatabase,
  userId: string,
  deviceIds: string[],
) {
  if (deviceIds.length === 0) return new Map<string, number>();
  // Cancellation rewrites expiresAt, so a cancelled claim still counts here.
  const since = new Date(Date.now() - DAY_MS);
  const rows = await tx
    .select({ deviceId: MlsKeyPackage.deviceId, claims: count() })
    .from(MlsKeyPackage)
    .innerJoin(MlsOperation, eq(MlsOperation.id, MlsKeyPackage.operationId))
    .innerJoin(MlsDevice, eq(MlsDevice.id, MlsOperation.deviceId))
    .where(
      and(
        inArray(MlsKeyPackage.deviceId, deviceIds),
        eq(MlsKeyPackage.lastResort, false),
        // Claims of a last-resort key are copies with a source.
        isNull(MlsKeyPackage.sourceId),
        eq(MlsDevice.userId, userId),
        gt(MlsOperation.createdAt, since),
      ),
    )
    .groupBy(MlsKeyPackage.deviceId);
  return new Map(rows.map((row) => [row.deviceId, row.claims]));
}

/** Caller authorized the device and conversation and holds a transaction. */
export async function beginMlsOperation(
  tx: MlsDatabase,
  conversation: typeof MlsConversation.$inferSelect,
  input: { userId: string; deviceId: string; revision: number },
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
  const now = Date.now();
  await tx.insert(MlsOperation).values({
    id: operationId,
    conversationId: conversation.id,
    deviceId: input.deviceId,
    baseRevision: input.revision,
    members: desired,
    createdAt: new Date(now),
    expiresAt: new Date(now + OPERATION_TTL_MS),
  });
  const joining = desired.filter(
    (device) =>
      device.deviceId !== input.deviceId &&
      !conversation.members.some((m) => m.deviceId === device.deviceId),
  );
  const claims = await recentOneTimeClaims(
    tx,
    input.userId,
    joining.map((device) => device.deviceId),
  );
  const packages = [];
  for (const device of joining) {
    const overQuota =
      (claims.get(device.deviceId) ?? 0) >= MLS_ONE_TIME_CLAIMS_PER_DAY;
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
          overQuota ? eq(MlsKeyPackage.lastResort, true) : undefined,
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
