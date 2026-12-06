/* eslint-disable unicorn/no-array-sort -- Every sorted array is newly allocated. */
import { expect, test } from "bun:test";

import { and, eq, isNotNull } from "@acme/db";
import * as schema from "@acme/db/schema";

import {
  db,
  sender,
  outsider,
  senderDevice,
  signatureKey,
  keyPackage,
  begin,
} from "./fixture";

const key = () => ({ id: crypto.randomUUID(), data: keyPackage() });

/** mallory is a friend in a direct conversation and a group with alice. */
async function malloryDevice() {
  await db
    .insert(schema.Friendship)
    .values({ userIdA: "alice", userIdB: "mallory" });
  await db.insert(schema.GroupMember).values([
    { groupId: "group", userId: "alice" },
    { groupId: "group", userId: "mallory" },
  ]);
  const deviceId = crypto.randomUUID();
  await outsider.register({ deviceId, signatureKey });
  return deviceId;
}
async function conversations() {
  const direct = await sender.prepare({
    deviceId: senderDevice,
    recipients: ["mallory"],
  });
  const group = await sender.prepare({
    deviceId: senderDevice,
    groupId: "group",
  });
  const ids = [direct, group].map((draft) => {
    const conversation = draft.conversations[0];
    if (!conversation) throw new Error("Missing fixture conversation");
    return { draftId: draft.draftId, ...conversation };
  });
  return ids;
}
async function claim(conversationId: string, draftId: string) {
  const pending = await begin(conversationId);
  await sender.append({ ...pending.request, draftId });
  const claimed = pending.operation.packages.find(
    (p) => p.userId === "mallory",
  );
  if (!claimed) throw new Error("Missing mallory key");
  return claimed.keyPackageId;
}

export function registerLastResortTests() {
  test("a last-resort key keeps an idle device reachable after one-time keys run out", async () => {
    const deviceId = await malloryDevice();
    const lastResort = key();
    await outsider.publish({
      deviceId,
      packages: [{ ...lastResort, lastResort: true }],
    });
    // One-time inventory drives replenishment and excludes the reusable key.
    expect(await outsider.inventory({ deviceId })).toEqual([]);
    expect(await outsider.lastResortKey({ deviceId })).toMatchObject({
      id: lastResort.id,
    });
    const [direct, group] = await conversations();
    if (!direct || !group) throw new Error("Missing fixture conversations");
    expect(direct.ready).toBe(true);

    const first = await claim(direct.id, direct.draftId);
    const second = await claim(group.id, group.draftId);
    // Each claim is a distinct single-use reference to the same private key.
    expect(new Set([first, second, lastResort.id]).size).toBe(3);
    for (const conversationId of [direct.id, group.id]) {
      const synced = await outsider.sync({
        deviceId,
        conversationId,
        after: 0,
      });
      expect(synced.welcome).toMatchObject({ privateKeyId: lastResort.id });
    }
    expect(await outsider.retainedKeys({ deviceId })).toEqual([lastResort.id]);
    expect(await outsider.lastResortKey({ deviceId })).toMatchObject({
      id: lastResort.id,
    });
  });

  test("abandoned claims of a last-resort key do not accumulate", async () => {
    const deviceId = await malloryDevice();
    await outsider.publish({
      deviceId,
      packages: [{ ...key(), lastResort: true }],
    });
    const [direct, group] = await conversations();
    if (!direct || !group) throw new Error("Missing fixture conversations");
    const claims = async () =>
      db
        .select()
        .from(schema.MlsKeyPackage)
        .where(
          and(
            eq(schema.MlsKeyPackage.deviceId, deviceId),
            isNotNull(schema.MlsKeyPackage.sourceId),
          ),
        );
    for (let attempt = 0; attempt < 3; attempt++) {
      const { operation } = await begin(direct.id);
      await sender.settle({
        operationId: operation.operationId,
        deviceId: senderDevice,
      });
    }
    expect(await claims()).toHaveLength(1);
    // A claim that published its Welcome is kept for retention.
    await claim(group.id, group.draftId);
    expect(await claims()).toHaveLength(1);
  });

  test("one-time keys are spent before the last-resort key", async () => {
    const deviceId = await malloryDevice();
    const oneTime = key();
    await outsider.publish({
      deviceId,
      packages: [oneTime, { ...key(), lastResort: true }],
    });
    const [direct] = await conversations();
    if (!direct) throw new Error("Missing fixture conversation");
    expect(await claim(direct.id, direct.draftId)).toBe(oneTime.id);
    const synced = await outsider.sync({
      deviceId,
      conversationId: direct.id,
      after: 0,
    });
    expect(synced.welcome?.privateKeyId).toBeNull();
  });

  test("a new last-resort key replaces the old one once its Welcomes are acknowledged", async () => {
    const deviceId = await malloryDevice();
    const old = key();
    await outsider.publish({
      deviceId,
      packages: [{ ...old, lastResort: true }],
    });
    const [direct] = await conversations();
    if (!direct) throw new Error("Missing fixture conversation");
    const claimed = await claim(direct.id, direct.draftId);
    const replacement = key();
    await outsider.publish({
      deviceId,
      packages: [{ ...replacement, lastResort: true }],
    });
    expect(await outsider.lastResortKey({ deviceId })).toMatchObject({
      id: replacement.id,
    });
    // The old private key still has an unacknowledged Welcome.
    expect((await outsider.retainedKeys({ deviceId })).sort()).toEqual(
      [old.id, replacement.id].sort(),
    );
    await outsider.acknowledgeWelcome({ deviceId, keyPackageId: claimed });
    expect(await outsider.retainedKeys({ deviceId })).toEqual([replacement.id]);
    await expect(
      outsider.publish({
        deviceId,
        packages: [
          { ...key(), lastResort: true },
          { ...key(), lastResort: true },
        ],
      }),
    ).rejects.toMatchObject({ code: "BAD_REQUEST" });
  });
}
