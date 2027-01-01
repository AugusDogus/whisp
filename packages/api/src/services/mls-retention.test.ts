import { describe, expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { MLS_RETENTION_WINDOW_MS, MlsStorageRetention } from "./mls-retention";
import { createSafetyTestDatabase } from "./safety-test-fixture";

const db = await createSafetyTestDatabase();

const signatureKey = Buffer.alloc(32, 7).toString("base64");
const wire = Buffer.from("mls-wire").toString("base64");
const keyPackage = Buffer.concat([
  Buffer.from([0x00, 0x01, 0x00, 0x01]),
  Buffer.alloc(32, 9),
]).toString("base64");

describe("MlsStorageRetention", () => {
  test("prunes >90d MLS history while preserving active state, pending Welcomes, latest revision, and cancellation tombstones", async () => {
    const now = new Date("2027-01-01T00:00:00.000Z");
    const old = new Date(now.getTime() - MLS_RETENTION_WINDOW_MS - 60_000);
    const recent = new Date(now.getTime() - 10 * 86_400_000);
    const future = new Date(now.getTime() + 7 * 86_400_000);

    const aliceDevice = crypto.randomUUID();
    const bobDevice = crypto.randomUUID();
    await db.insert(schema.MlsDevice).values([
      { id: aliceDevice, userId: "alice", signatureKey, createdAt: old },
      { id: bobDevice, userId: "bob", signatureKey, createdAt: old },
    ]);

    const activeId = crypto.randomUUID();
    const retiredEmptyId = crypto.randomUUID();
    const retiredWithDraftId = crypto.randomUUID();
    const members = [
      { deviceId: aliceDevice, userId: "alice", signatureKey },
      { deviceId: bobDevice, userId: "bob", signatureKey },
    ];
    await db.insert(schema.MlsConversation).values([
      {
        id: activeId,
        scope: JSON.stringify(["direct", "alice", "bob"]),
        users: ["alice", "bob"],
        revision: 3,
        epoch: 1,
        members,
      },
      {
        id: retiredEmptyId,
        scope: JSON.stringify([
          "retired",
          JSON.stringify(["direct", "alice", "bob"]),
          retiredEmptyId,
        ]),
        users: ["alice", "bob"],
        revision: 2,
        epoch: 1,
        members,
      },
      {
        id: retiredWithDraftId,
        scope: JSON.stringify([
          "retired",
          JSON.stringify(["direct", "alice", "bob"]),
          retiredWithDraftId,
        ]),
        users: ["alice", "bob"],
        revision: 2,
        epoch: 1,
        members,
      },
    ]);

    // 1. Drafts: abandoned expired draft (pruned) + live completed draft on retiredWithDraftId (preserved).
    const abandonedDraftId = crypto.randomUUID();
    const liveDraftId = crypto.randomUUID();
    await db.insert(schema.MlsDraft).values([
      {
        id: abandonedDraftId,
        senderId: "alice",
        senderDeviceId: aliceDevice,
        recipients: ["bob"],
        conversationIds: [activeId],
        expiresAt: old,
        completedAt: null,
      },
      {
        id: liveDraftId,
        senderId: "alice",
        senderDeviceId: aliceDevice,
        recipients: ["bob"],
        conversationIds: [retiredWithDraftId],
        expiresAt: future,
        completedAt: recent,
      },
    ]);
    await db.insert(schema.MlsDraftConversation).values({
      id: `${liveDraftId}:${retiredWithDraftId}`,
      draftId: liveDraftId,
      conversationId: retiredWithDraftId,
      members,
    });

    // 2. Operations, KeyPackages, and Welcomes.
    const oldOpSettled = crypto.randomUUID();
    const oldOpPendingWelcome = crypto.randomUUID();
    const recentOp = crypto.randomUUID();
    await db.insert(schema.MlsOperation).values([
      {
        id: oldOpSettled,
        conversationId: activeId,
        deviceId: aliceDevice,
        baseRevision: 0,
        revision: 1,
        members,
        expiresAt: old,
        createdAt: old,
      },
      {
        id: oldOpPendingWelcome,
        conversationId: activeId,
        deviceId: aliceDevice,
        baseRevision: 1,
        revision: 2,
        members,
        expiresAt: old,
        createdAt: old,
      },
      {
        id: recentOp,
        conversationId: activeId,
        deviceId: aliceDevice,
        baseRevision: 2,
        revision: 3,
        members,
        expiresAt: recent,
        createdAt: recent,
      },
    ]);

    const expiredUnreservedKp = crypto.randomUUID();
    const liveUnreservedKp = crypto.randomUUID();
    const oldAckedKp = crypto.randomUUID();
    const pendingWelcomeKp = crypto.randomUUID();
    await db.insert(schema.MlsKeyPackage).values([
      {
        id: expiredUnreservedKp,
        deviceId: bobDevice,
        data: keyPackage,
        expiresAt: old,
      },
      {
        id: liveUnreservedKp,
        deviceId: bobDevice,
        data: keyPackage,
        expiresAt: future,
      },
      {
        id: oldAckedKp,
        deviceId: bobDevice,
        data: keyPackage,
        expiresAt: old,
        operationId: oldOpSettled,
      },
      {
        id: pendingWelcomeKp,
        deviceId: bobDevice,
        data: keyPackage,
        expiresAt: old,
        operationId: oldOpPendingWelcome,
      },
    ]);

    await db.insert(schema.MlsWelcome).values([
      {
        keyPackageId: oldAckedKp,
        conversationId: activeId,
        deviceId: bobDevice,
        sequence: 1,
        data: wire,
        members,
        acknowledgedAt: old,
      },
      {
        keyPackageId: pendingWelcomeKp,
        conversationId: activeId,
        deviceId: bobDevice,
        sequence: 2,
        data: wire,
        members,
        acknowledgedAt: null,
      },
    ]);

    // 3. Events on activeId:
    // - seq 1 (old, below pending welcome seq 2 & below revision 3): PRUNED
    // - seq 2 (old, at pending welcome seq 2): PRESERVED for unacknowledged Welcome
    // - seq 3 (old, latest revision 3): PRESERVED because sequence == revision
    await db.insert(schema.MlsEvent).values([
      {
        id: crypto.randomUUID(),
        conversationId: activeId,
        sequence: 1,
        createdAt: old,
        entry: { kind: "commit", data: wire, members },
      },
      {
        id: crypto.randomUUID(),
        conversationId: activeId,
        sequence: 2,
        createdAt: old,
        entry: { kind: "commit", data: wire, members },
      },
      {
        id: crypto.randomUUID(),
        conversationId: activeId,
        sequence: 3,
        createdAt: old,
        entry: { kind: "commit", data: wire, members },
      },
      {
        id: crypto.randomUUID(),
        conversationId: retiredEmptyId,
        sequence: 1,
        createdAt: old,
        entry: { kind: "commit", data: wire, members },
      },
    ]);

    // 4. Application attempts on activeId:
    // - revision 1 (below oldest remaining seq 2 after purge): PRUNED
    // - revision 3 (at retained seq 3): PRESERVED
    // - revision null (cancellation tombstone): PRESERVED
    const prunedAttemptId = crypto.randomUUID();
    const keptAttemptId = crypto.randomUUID();
    const tombstoneAttemptId = crypto.randomUUID();
    await db.insert(schema.MlsApplicationAttempt).values([
      {
        id: prunedAttemptId,
        draftId: crypto.randomUUID(),
        conversationId: activeId,
        deviceId: aliceDevice,
        epoch: 1,
        ciphertextHash: "hash-1",
        revision: 1,
      },
      {
        id: keptAttemptId,
        draftId: crypto.randomUUID(),
        conversationId: activeId,
        deviceId: aliceDevice,
        epoch: 1,
        ciphertextHash: "hash-3",
        revision: 3,
      },
      {
        id: tombstoneAttemptId,
        draftId: crypto.randomUUID(),
        conversationId: activeId,
        deviceId: aliceDevice,
        epoch: 1,
        ciphertextHash: "hash-cancelled",
        revision: null,
      },
    ]);

    const summary = await MlsStorageRetention.purge(db, now);
    expect(summary).toEqual({
      deletedAbandonedDrafts: 1,
      deletedExpiredKeyPackages: 1,
      deletedAcknowledgedWelcomes: 1,
      deletedOldOperations: 1,
      deletedRetiredConversations: 1,
      deletedOldEvents: 1,
      deletedPrunedApplicationAttempts: 1,
    });

    // Active and draft-holding retired conversations remain; empty retired conversation was cascaded away.
    const remainingConvs = (await db.select().from(schema.MlsConversation)).map(
      (c) => c.id,
    );
    expect(new Set(remainingConvs)).toEqual(
      new Set([activeId, retiredWithDraftId]),
    );

    // Active conversation kept sequences 2 and 3, pruned sequence 1.
    const remainingEvents = await db
      .select({ sequence: schema.MlsEvent.sequence })
      .from(schema.MlsEvent)
      .where(eq(schema.MlsEvent.conversationId, activeId));
    expect(new Set(remainingEvents.map((e) => e.sequence))).toEqual(
      new Set([2, 3]),
    );

    // Application attempts pruned seq 1 only; kept seq 3 and cancellation tombstone.
    const remainingAttempts = (
      await db.select().from(schema.MlsApplicationAttempt)
    ).map((a) => a.id);
    expect(new Set(remainingAttempts)).toEqual(
      new Set([keptAttemptId, tombstoneAttemptId]),
    );

    // Once the pending Welcome is acknowledged >90d ago, seq 2 is also eligible for pruning while seq 3 (latest revision) stays.
    await db
      .update(schema.MlsWelcome)
      .set({ acknowledgedAt: old })
      .where(eq(schema.MlsWelcome.keyPackageId, pendingWelcomeKp));
    const secondPurge = await MlsStorageRetention.purge(db, now);
    expect(secondPurge.deletedAcknowledgedWelcomes).toBe(1);
    expect(secondPurge.deletedOldOperations).toBe(1);
    expect(secondPurge.deletedOldEvents).toBe(1);
    const finalEvents = await db
      .select({ sequence: schema.MlsEvent.sequence })
      .from(schema.MlsEvent)
      .where(eq(schema.MlsEvent.conversationId, activeId));
    expect(finalEvents.map((e) => e.sequence)).toEqual([3]);
  });
});
