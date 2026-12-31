import { TRPCError } from "@trpc/server";

import {
  and,
  count,
  eq,
  exists,
  gt,
  inArray,
  isNotNull,
  isNull,
  lte,
  notInArray,
  or,
  sql,
} from "@acme/db";
import {
  type MlsCiphersuiteCode,
  type MlsConversation,
  MlsDevice,
  MlsKeyPackage,
  type MlsMember,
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
    conversation.ciphersuite,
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
  const packages = await claimKeyPackages(tx, {
    operationId,
    ciphersuite: conversation.ciphersuite,
    joining,
    overQuota: new Set(
      joining
        .filter(
          (device) =>
            (claims.get(device.deviceId) ?? 0) >= MLS_ONE_TIME_CLAIMS_PER_DAY,
        )
        .map((device) => device.deviceId),
    ),
  });
  return {
    operationId,
    members: desired,
    packages,
    ciphersuite: conversation.ciphersuite,
  };
}

/** Claims the still unclaimed keys of `ids` and returns those it claimed. */
export function reserveKeyPackages(
  tx: MlsDatabase,
  ids: string[],
  operationId: string,
) {
  return tx
    .update(MlsKeyPackage)
    .set({ operationId })
    .where(
      and(
        inArray(MlsKeyPackage.id, ids),
        // Unary + keeps SQLite off the operationId index: with several ids it
        // would otherwise read every unclaimed key of every user.
        sql`+${MlsKeyPackage.operationId} is null`,
      ),
    )
    .returning({ id: MlsKeyPackage.id });
}

/**
 * Reserves one KeyPackage per joining device for `operationId` with a fixed
 * number of statements, whatever the roster size (at most 200 devices, so the
 * parameter lists stay far below SQLite's limit). A one-time key is spent
 * first; a device over its daily quota, or out of one-time keys, gets a
 * single-use copy of its last-resort key. Caller holds a transaction.
 */
async function claimKeyPackages(
  tx: MlsDatabase,
  input: {
    operationId: string;
    ciphersuite: MlsCiphersuiteCode;
    joining: MlsMember[];
    overQuota: ReadonlySet<string>;
  },
) {
  if (input.joining.length === 0) return [];
  const now = new Date();
  const deviceIds = input.joining.map((device) => device.deviceId);
  const overQuota = [...input.overQuota];
  // Rank each device's usable keys like the former per-device query: one-time
  // keys before the last-resort key, so only one row per device is read.
  const ranked = tx
    .select({
      id: MlsKeyPackage.id,
      deviceId: MlsKeyPackage.deviceId,
      data: MlsKeyPackage.data,
      ciphersuite: MlsKeyPackage.ciphersuite,
      expiresAt: MlsKeyPackage.expiresAt,
      lastResort: MlsKeyPackage.lastResort,
      rank: sql<number>`row_number() over (partition by ${MlsKeyPackage.deviceId} order by ${MlsKeyPackage.lastResort} asc)`.as(
        "rank",
      ),
    })
    .from(MlsKeyPackage)
    .where(
      and(
        inArray(MlsKeyPackage.deviceId, deviceIds),
        // A group's suite is fixed, so only matching KeyPackages can join.
        eq(MlsKeyPackage.ciphersuite, input.ciphersuite),
        isNull(MlsKeyPackage.operationId),
        gt(MlsKeyPackage.expiresAt, now),
        overQuota.length
          ? or(
              eq(MlsKeyPackage.lastResort, true),
              notInArray(MlsKeyPackage.deviceId, overQuota),
            )
          : undefined,
      ),
    )
    .as("ranked_key");
  const keys = await tx
    .select({
      id: ranked.id,
      deviceId: ranked.deviceId,
      data: ranked.data,
      ciphersuite: ranked.ciphersuite,
      expiresAt: ranked.expiresAt,
      lastResort: ranked.lastResort,
    })
    .from(ranked)
    .where(eq(ranked.rank, 1));
  const byDevice = new Map(keys.map((key) => [key.deviceId, key]));
  const chosen = input.joining.map((device) => {
    const key = byDevice.get(device.deviceId);
    if (!key)
      mlsConflict(
        "A member device has no unused encryption keys. Ask them to open whisp, then retry.",
        "recipient_update_required",
      );
    return { device, key };
  });
  const lastResort = chosen.filter(({ key }) => key.lastResort);
  const oneTime = chosen.filter(({ key }) => !key.lastResort);
  const copies = lastResort.map(({ device, key }) => ({
    device,
    row: {
      id: crypto.randomUUID(),
      deviceId: key.deviceId,
      data: key.data,
      ciphersuite: key.ciphersuite,
      expiresAt: key.expiresAt,
      operationId: input.operationId,
      sourceId: key.id,
    },
  }));
  if (lastResort.length) {
    // Drop these devices' claims whose operation ended without a Welcome, so
    // repeated begin/cancel cycles cannot grow their key rows without bound.
    await tx.delete(MlsKeyPackage).where(
      and(
        inArray(
          MlsKeyPackage.deviceId,
          lastResort.map(({ key }) => key.deviceId),
        ),
        isNotNull(MlsKeyPackage.sourceId),
        // Check the operation belonging to each candidate copy. Listing all
        // expired operations here would scan unrelated devices' history.
        exists(
          tx
            .select({ id: MlsOperation.id })
            .from(MlsOperation)
            .where(
              and(
                eq(MlsOperation.id, MlsKeyPackage.operationId),
                isNull(MlsOperation.revision),
                lte(MlsOperation.expiresAt, now),
              ),
            ),
        ),
      ),
    );
    // Claim single-use copies so Welcomes and retention stay one per claim.
    await tx.insert(MlsKeyPackage).values(copies.map(({ row }) => row));
  }
  if (oneTime.length) {
    const ids = oneTime.map(({ key }) => key.id);
    const claimed = await reserveKeyPackages(tx, ids, input.operationId);
    if (claimed.length !== ids.length)
      throw new TRPCError({
        code: "CONFLICT",
        message: "An encryption key was reserved concurrently. Retry the send.",
      });
  }
  const copyOf = new Map(
    copies.map(({ device, row }) => [device.deviceId, row.id]),
  );
  return chosen.map(({ device, key }) => ({
    ...device,
    keyPackageId: copyOf.get(device.deviceId) ?? key.id,
    data: key.data,
  }));
}
