import { createPublicKey, verify } from "node:crypto";
import { z } from "zod/v4";

import { and, eq, inArray, isNotNull, isNull, or, sql } from "@acme/db";
import {
  FriendReceipt,
  FriendReceiptCopy,
  Friendship,
  MlsDevice,
  type MlsMember,
  type ReceiptCopy,
  type ReceiptPublicKey,
} from "@acme/db/schema";

import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";
import { historyWindowMs } from "./friend-history";
import { mlsConflict, requireDevice, type MlsDatabase } from "./mls";

// X-Wing public key, Ed25519 certificate and HPKE ciphertext (1120 + 1 + 64 + 16).
function binary(length: number) {
  return z
    .base64()
    .length(4 * Math.ceil(length / 3))
    .refine((value) => Buffer.from(value, "base64").length === length);
}
export const receiptKey = z.object({
  publicKey: binary(1216),
  signature: binary(64),
});
const copy = z.object({ deviceId: z.uuid(), ciphertext: binary(1201) });
export const receiptCopies = z
  .array(copy)
  .max(20)
  .refine(
    (copies) => new Set(copies.map((c) => c.deviceId)).size === copies.length,
  );

export function verifyReceiptKey(
  userId: string,
  deviceId: string,
  signatureKey: string,
  key: ReceiptPublicKey,
) {
  const publicKey = createPublicKey({
    format: "jwk",
    key: {
      kty: "OKP",
      crv: "Ed25519",
      x: Buffer.from(signatureKey, "base64").toString("base64url"),
    },
  });
  if (
    !verify(
      null,
      Buffer.from(
        JSON.stringify([
          "whisp.history.key.v1",
          userId,
          deviceId,
          key.publicKey,
        ]),
      ),
      publicKey,
      Buffer.from(key.signature, "base64"),
    )
  )
    mlsConflict(
      "This device could not verify its History key. Reopen whisp and try again.",
    );
}

export function stagedCopies(
  copies: ReceiptCopy[] | undefined,
  roster: MlsMember[],
  direct: boolean,
) {
  if (!copies?.length) return null;
  if (
    !direct ||
    copies.some((c) => !roster.some((m) => m.deviceId === c.deviceId))
  )
    mlsConflict("History devices changed. Retry the send.");
  return copies;
}

export async function receiptTargets(db: MlsDatabase, users: string[]) {
  const devices = await db
    .select({
      deviceId: MlsDevice.id,
      userId: MlsDevice.userId,
      signatureKey: MlsDevice.signatureKey,
      receiptKey: MlsDevice.receiptKey,
    })
    .from(MlsDevice)
    .where(
      and(
        inArray(MlsDevice.userId, users),
        isNull(MlsDevice.revokedAt),
        isNotNull(MlsDevice.receiptKey),
      ),
    );
  return devices;
}

export const shareInput = z.object({
  deviceId: z.uuid(),
  copies: z
    .array(copy.extend({ deliveryId: z.uuid() }))
    .min(1)
    .max(32),
});

// Return only deliveries this source can read, only to another current device
// of either participant. Reuse the same check inside the write transaction.
async function missing(
  db: MlsDatabase,
  me: string,
  deviceId: string,
  ids?: string[],
) {
  await requireDevice(db, me, deviceId);
  const a = Friendship.userIdA;
  const b = Friendship.userIdB;
  const rows = await db
    .select({
      deliveryId: FriendReceipt.deliveryId,
      fromA: FriendReceipt.fromA,
      a,
      b,
      ciphertext: FriendReceiptCopy.ciphertext,
      senderDeviceId: FriendReceiptCopy.senderDeviceId,
      target: {
        deviceId: MlsDevice.id,
        userId: MlsDevice.userId,
        signatureKey: MlsDevice.signatureKey,
        receiptKey: MlsDevice.receiptKey,
      },
    })
    .from(FriendReceiptCopy)
    .innerJoin(
      FriendReceipt,
      eq(FriendReceipt.deliveryId, FriendReceiptCopy.deliveryId),
    )
    .innerJoin(Friendship, eq(Friendship.id, FriendReceipt.friendshipId))
    .innerJoin(MlsDevice, or(eq(MlsDevice.userId, a), eq(MlsDevice.userId, b)))
    .where(
      and(
        eq(FriendReceiptCopy.deviceId, deviceId),
        or(eq(a, me), eq(b, me)),
        Blocking.allowed(a, b),
        ContentAccess.notSuspended(a),
        ContentAccess.notSuspended(b),
        sql`${FriendReceipt.sentAt} >= ${Math.ceil((Date.now() - historyWindowMs) / 1000)}`,
        isNull(MlsDevice.revokedAt),
        isNotNull(MlsDevice.receiptKey),
        ids ? inArray(FriendReceipt.deliveryId, ids) : undefined,
        sql`not exists(select 1 from friend_receipt_copy c where c.deviceId=${MlsDevice.id} and c.deliveryId=${FriendReceipt.deliveryId})`,
      ),
    )
    .limit(ids ? ids.length * 20 : 32);
  return rows;
}

export async function pendingReceipts(
  db: MlsDatabase,
  me: string,
  deviceId: string,
) {
  const rows = await missing(db, me, deviceId);
  if (!rows.length) return [];
  const senders = await db
    .select({ id: MlsDevice.id, signatureKey: MlsDevice.signatureKey })
    .from(MlsDevice)
    .where(
      inArray(MlsDevice.id, [
        ...new Set(rows.map((row) => row.senderDeviceId)),
      ]),
    );
  return rows.flatMap((row) => {
    const sender = senders.find((s) => s.id === row.senderDeviceId);
    if (!sender) return [];
    return [
      {
        deliveryId: row.deliveryId,
        sender: row.fromA ? row.a : row.b,
        recipient: row.fromA ? row.b : row.a,
        target: row.target,
        envelope: {
          senderDeviceId: sender.id,
          signatureKey: sender.signatureKey,
          ciphertext: row.ciphertext,
        },
      },
    ];
  });
}

export async function shareReceipts(
  tx: MlsDatabase,
  me: string,
  input: z.infer<typeof shareInput>,
) {
  const rows = await missing(tx, me, input.deviceId, [
    ...new Set(input.copies.map((c) => c.deliveryId)),
  ]);
  const copies = input.copies.flatMap((c) => {
    const allowed = rows.find(
      (r) => r.deliveryId === c.deliveryId && r.target.deviceId === c.deviceId,
    );
    return allowed ? [{ ...c, senderDeviceId: allowed.senderDeviceId }] : [];
  });
  if (copies.length)
    await tx.insert(FriendReceiptCopy).values(copies).onConflictDoNothing();
  return { ok: true };
}
