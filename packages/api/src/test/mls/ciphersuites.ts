import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import {
  begin,
  db,
  keyPackage,
  outsider,
  pqSignatureKey,
  prepare,
  receiver,
  recipientDevice,
  sender,
  senderDevice,
  signatureKey,
  welcome,
} from "./fixture";

const PQ = 0x4f;
const CNSA = 0x906;

async function publish(
  caller: typeof sender,
  deviceId: string,
  ciphersuite: schema.MlsCiphersuiteCode,
  count = 2,
) {
  await caller.publish({
    deviceId,
    packages: Array.from({ length: count }, () => ({
      id: crypto.randomUUID(),
      data: keyPackage(ciphersuite),
      ciphersuite,
    })),
  });
}

/** Both fixture devices become post-quantum capable with PQ keys. */
async function upgradeBoth() {
  await publish(sender, senderDevice, PQ);
  await publish(receiver, recipientDevice, PQ);
}

async function establish(conversationId: string, draftId: string) {
  const pending = await begin(conversationId);
  await sender.append({ ...pending.request, draftId });
  return pending;
}

export function registerCiphersuiteTests() {
  test("the server advertises the suites it stores KeyPackages for", async () => {
    // Clients publish post-quantum keys only to a server listing PQ, so a
    // server rolled back to classical-only never receives them.
    expect(await receiver.capabilities()).toEqual({
      ciphersuites: [1, PQ, CNSA],
      receiptSync: true,
    });
  });

  test("KeyPackages must declare the suite their bytes encode", async () => {
    const reject = (data: string, ciphersuite?: 1 | 0x4f) =>
      expect(
        receiver.publish({
          deviceId: recipientDevice,
          packages: [{ id: crypto.randomUUID(), data, ciphersuite }],
        }),
      ).rejects.toMatchObject({ code: "BAD_REQUEST" });
    await reject(keyPackage(1), PQ);
    // Undeclared means classical, as published by the Expo app.
    await reject(keyPackage(PQ));
    await reject(welcome(1));
    await reject(Buffer.from("not an MLS message").toString("base64"));
    expect(
      (await receiver.devices()).find((d) => d.id === recipientDevice)
        ?.ciphersuites,
    ).toEqual([1]);
    await publish(receiver, recipientDevice, PQ, 1);
    expect(
      (await receiver.devices()).find((d) => d.id === recipientDevice)
        ?.ciphersuites,
    ).toEqual([1, PQ]);
    // Each suite has its own inventory; classical stays the legacy default.
    expect(
      await receiver.inventory({ deviceId: recipientDevice }),
    ).toHaveLength(4);
    expect(
      await receiver.inventory({ deviceId: recipientDevice, ciphersuite: PQ }),
    ).toHaveLength(1);
  });

  test("a conversation is post-quantum only when every device can do it", async () => {
    // Bob can, Alice's device is still classical-only.
    await publish(receiver, recipientDevice, PQ);
    const classical = await prepare();
    expect(classical.encryption).toEqual([
      {
        conversationId: classical.conversationId,
        ciphersuite: 1,
        downgrade: null,
      },
    ]);
    const operation = await sender.begin({
      deviceId: senderDevice,
      conversationId: classical.conversationId,
      revision: 0,
    });
    expect(operation.ciphersuite).toBe(1);
    const [claimed] = await db
      .select()
      .from(schema.MlsKeyPackage)
      .where(eq(schema.MlsKeyPackage.operationId, operation.operationId));
    expect(claimed?.ciphersuite).toBe(1);
  });

  test("all post-quantum devices get a post-quantum conversation and PQ keys", async () => {
    await upgradeBoth();
    const draft = await prepare();
    expect(draft.encryption[0]?.ciphersuite).toBe(PQ);
    const pending = await begin(draft.conversationId);
    expect(pending.operation.ciphersuite).toBe(PQ);
    const [claimed] = await db
      .select()
      .from(schema.MlsKeyPackage)
      .where(
        eq(schema.MlsKeyPackage.operationId, pending.operation.operationId),
      );
    expect(claimed?.ciphersuite).toBe(PQ);
    // A classical Welcome cannot establish a post-quantum conversation.
    const first = pending.request.commits[0];
    if (!first) throw new Error("Missing commit");
    await expect(
      sender.append({
        ...pending.request,
        draftId: draft.draftId,
        commits: [{ ...first, welcome: welcome(1) }],
      }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    await sender.append({ ...pending.request, draftId: draft.draftId });
    const synced = await receiver.sync({
      deviceId: recipientDevice,
      conversationId: draft.conversationId,
      after: 0,
    });
    expect(synced.conversation.ciphersuite).toBe(PQ);
  });

  test("a classical conversation is replaced once every device is post-quantum", async () => {
    const original = await prepare();
    await establish(original.conversationId, original.draftId);
    const deliveryId = crypto.randomUUID();
    await db.insert(schema.MessageDelivery).values({
      id: deliveryId,
      messageId: original.draftId,
      recipientId: "bob",
    });
    // Capable but without PQ keys (exhausted or drained): the upgrade still
    // happens, and the send waits for a top-up instead of staying classical.
    await publish(sender, senderDevice, PQ);
    await db
      .update(schema.MlsDevice)
      .set({ ciphersuites: [1, PQ] })
      .where(eq(schema.MlsDevice.id, recipientDevice));
    const waiting = await prepare();
    expect(waiting.encryption[0]).toMatchObject({
      ciphersuite: PQ,
      downgrade: null,
    });
    await expect(begin(waiting.conversationId)).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
      message: expect.stringContaining("no unused encryption keys"),
    });

    await publish(receiver, recipientDevice, PQ);
    const upgraded = await prepare();
    expect(upgraded.conversationId).toBe(waiting.conversationId);
    expect(upgraded.conversationId).not.toBe(original.conversationId);
    expect(upgraded.encryption[0]).toMatchObject({
      ciphersuite: PQ,
      downgrade: null,
    });
    const [replacement] = await db
      .select()
      .from(schema.MlsConversation)
      .where(eq(schema.MlsConversation.id, upgraded.conversationId));
    expect(replacement?.replacesId).toBe(original.conversationId);
    // Retained classical deliveries still resolve to their conversation.
    expect(
      await receiver.delivery({ deviceId: recipientDevice, deliveryId }),
    ).toMatchObject({ kind: "mls", conversationId: original.conversationId });
    // The upgrade is stable: the next send stays on the PQ conversation.
    await establish(upgraded.conversationId, upgraded.draftId);
    expect((await prepare()).conversationId).toBe(upgraded.conversationId);
  });

  test("a newly added classical device downgrades visibly, never silently", async () => {
    await upgradeBoth();
    const pq = await prepare();
    await establish(pq.conversationId, pq.draftId);
    expect(await sender.encryption({ userId: "bob" })).toEqual({
      ciphersuite: PQ,
      downgrade: null,
    });

    // Bob installs the Expo app on another phone: classical-only.
    const expoDevice = crypto.randomUUID();
    await receiver.register({ deviceId: expoDevice, signatureKey });
    await publish(receiver, expoDevice, 1);
    const downgraded = await prepare();
    expect(downgraded.conversationId).not.toBe(pq.conversationId);
    expect(downgraded.encryption[0]).toEqual({
      conversationId: downgraded.conversationId,
      ciphersuite: 1,
      downgrade: {
        previousConversationId: pq.conversationId,
        previousCiphersuite: PQ,
        classicalDeviceIds: [expoDevice],
      },
    });
    const synced = await sender.sync({
      deviceId: senderDevice,
      conversationId: downgraded.conversationId,
      after: 0,
    });
    expect(synced.conversation.downgrade?.classicalDeviceIds).toEqual([
      expoDevice,
    ]);
    // Both sides can show who lowered the protection, by user.
    for (const [caller, peer] of [
      [sender, "bob"],
      [receiver, "alice"],
    ] as const)
      expect(await caller.encryption({ userId: peer })).toEqual({
        ciphersuite: 1,
        downgrade: { classicalUserIds: ["bob"] },
      });
  });

  test("a registered device that has not published keys yet does not turn a post-quantum scope classical", async () => {
    await upgradeBoth();
    const pq = await prepare();
    await establish(pq.conversationId, pq.draftId);

    // Bob's new native phone registered but has not published its keys yet.
    const newDevice = crypto.randomUUID();
    await receiver.register({ deviceId: newDevice, signatureKey });
    const pending = await prepare();
    expect(pending.encryption).toEqual([
      { conversationId: pq.conversationId, ciphersuite: PQ, downgrade: null },
    ]);
    expect(pending.conversations[0]?.ready).toBe(false);

    // Once it publishes post-quantum keys, the PQ scope is replaced as PQ.
    await publish(receiver, newDevice, 1);
    await publish(receiver, newDevice, PQ);
    const replaced = await prepare();
    expect(replaced.encryption[0]).toMatchObject({
      ciphersuite: PQ,
      downgrade: null,
    });
    expect(replaced.conversations[0]?.ready).toBe(true);
  });

  test("encryption state is null before a conversation exists or outside a group", async () => {
    expect(await sender.encryption({ userId: "bob" })).toBeNull();
    await db.insert(schema.GroupMember).values([
      { groupId: "climbers", userId: "alice" },
      { groupId: "climbers", userId: "bob" },
    ]);
    const group = await prepare("climbers");
    await establish(group.conversationId, group.draftId);
    expect(await receiver.encryption({ groupId: "climbers" })).toEqual({
      ciphersuite: 1,
      downgrade: null,
    });
    expect(await outsider.encryption({ groupId: "climbers" })).toBeNull();
  });

  test("a retry leaves a never-joined classical conversation once every device is post-quantum", async () => {
    await upgradeBoth();
    const expoDevice = crypto.randomUUID();
    await receiver.register({ deviceId: expoDevice, signatureKey });
    await publish(receiver, expoDevice, 1);
    const classical = await prepare();
    expect(classical.encryption[0]?.ciphersuite).toBe(1);
    // The classical-only device leaves before the send established the group,
    // so the native downgrade pin would refuse every retry on it.
    await receiver.revoke({ deviceId: expoDevice });
    const retried = await sender.prepare({
      deviceId: senderDevice,
      draftId: classical.draftId,
      recipients: ["bob"],
    });
    expect(retried.encryption).toEqual([
      {
        conversationId: expect.not.stringMatching(classical.conversationId),
        ciphersuite: PQ,
        downgrade: null,
      },
    ]);
  });

  test("a device from the post-quantum group cannot be reported as classical-only", async () => {
    await upgradeBoth();
    const pq = await prepare();
    await establish(pq.conversationId, pq.draftId);
    await db
      .update(schema.MlsDevice)
      .set({ ciphersuites: [1] })
      .where(eq(schema.MlsDevice.id, recipientDevice));
    await expect(prepare()).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
    });
    expect(await db.select().from(schema.MlsConversation)).toHaveLength(1);
  });

  test("a post-quantum replacement waits for PQ keys instead of falling back", async () => {
    await upgradeBoth();
    const pq = await prepare();
    await establish(pq.conversationId, pq.draftId);
    // Use up Bob's remaining PQ keys.
    await db
      .delete(schema.MlsKeyPackage)
      .where(eq(schema.MlsKeyPackage.ciphersuite, PQ));
    // Alice's new PQ device is not in the group, so it needs a replacement.
    const newDevice = crypto.randomUUID();
    await sender.register({ deviceId: newDevice, signatureKey });
    await publish(sender, newDevice, PQ);
    const draft = await sender.prepare({
      deviceId: newDevice,
      recipients: ["bob"],
    });
    expect(draft.encryption[0]?.ciphersuite).toBe(PQ);
    const id = draft.conversations[0]?.id;
    if (!id) throw new Error("Missing conversation");
    await expect(
      sender.begin({ deviceId: newDevice, conversationId: id, revision: 0 }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
  });

  test("each suite keeps its own last-resort key and PQ conversations claim only the PQ one", async () => {
    await publish(sender, senderDevice, PQ);
    // Bob has classical one-time keys but no PQ ones, only a PQ last-resort key.
    const lastResort = (ciphersuite: 1 | 0x4f) => ({
      id: crypto.randomUUID(),
      data: keyPackage(ciphersuite),
      ciphersuite,
      lastResort: true,
    });
    const classical = lastResort(1);
    const pq = lastResort(PQ);
    await receiver.publish({
      deviceId: recipientDevice,
      packages: [classical, pq],
    });
    expect(
      await receiver.lastResortKey({ deviceId: recipientDevice }),
    ).toMatchObject({ id: classical.id });
    expect(
      await receiver.lastResortKey({
        deviceId: recipientDevice,
        ciphersuite: PQ,
      }),
    ).toMatchObject({ id: pq.id });
    // Replacing one suite's last-resort key leaves the other suite's in place.
    const replacement = lastResort(1);
    await receiver.publish({
      deviceId: recipientDevice,
      packages: [replacement],
    });
    expect(
      await receiver.lastResortKey({ deviceId: recipientDevice }),
    ).toMatchObject({ id: replacement.id });
    expect(
      await receiver.lastResortKey({
        deviceId: recipientDevice,
        ciphersuite: PQ,
      }),
    ).toMatchObject({ id: pq.id });

    const draft = await prepare();
    expect(draft.encryption[0]?.ciphersuite).toBe(PQ);
    expect(draft.conversations[0]).toMatchObject({ ready: true });
    const pending = await begin(draft.conversationId);
    const [claimed] = await db
      .select()
      .from(schema.MlsKeyPackage)
      .where(
        eq(schema.MlsKeyPackage.operationId, pending.operation.operationId),
      );
    expect(claimed).toMatchObject({ sourceId: pq.id, ciphersuite: PQ });
  });

  test("readiness counts only keys of the conversation's suite", async () => {
    await upgradeBoth();
    // Bob's PQ keys run out while his classical keys remain.
    await db
      .delete(schema.MlsKeyPackage)
      .where(eq(schema.MlsKeyPackage.ciphersuite, PQ));
    const draft = await prepare();
    expect(draft.encryption[0]?.ciphersuite).toBe(PQ);
    expect(draft.conversations[0]).toMatchObject({
      recipientId: "bob",
      ready: false,
    });
    await expect(begin(draft.conversationId)).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
    });
  });

  test("all CNSA 2.0 devices upgrade from X-Wing and authenticate with ML-DSA-87 keys", async () => {
    // Publishing CNSA keys without registering an ML-DSA-87 signing key is refused.
    await expect(publish(sender, senderDevice, CNSA, 1)).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
    });

    await upgradeBoth();
    const xwing = await prepare();
    await establish(xwing.conversationId, xwing.draftId);
    expect(xwing.encryption[0]?.ciphersuite).toBe(PQ);

    // Existing devices register their immutable ML-DSA-87 signing keys.
    const bobPqKey = Buffer.alloc(2592, 3).toString("base64");
    await sender.register({
      deviceId: senderDevice,
      signatureKey,
      pqSignatureKey,
    });
    await receiver.register({
      deviceId: recipientDevice,
      signatureKey,
      pqSignatureKey: bobPqKey,
    });
    // Replacing an already-registered ML-DSA-87 key is refused.
    await expect(
      sender.register({
        deviceId: senderDevice,
        signatureKey,
        pqSignatureKey: bobPqKey,
      }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });

    // Only Alice publishes CNSA keys so far: conversation stays X-Wing (0x004F).
    await publish(sender, senderDevice, CNSA);
    expect((await prepare()).encryption[0]?.ciphersuite).toBe(PQ);

    // Once Bob publishes CNSA keys too, the scope upgrades to 0x0906 with ML-DSA-87 roster keys.
    await publish(receiver, recipientDevice, CNSA);
    const cnsaDraft = await prepare();
    expect(cnsaDraft.conversationId).not.toBe(xwing.conversationId);
    expect(cnsaDraft.encryption[0]).toEqual({
      conversationId: cnsaDraft.conversationId,
      ciphersuite: CNSA,
      downgrade: null,
    });
    const pending = await begin(cnsaDraft.conversationId);
    expect(pending.operation.ciphersuite).toBe(CNSA);
    expect(
      new Set(pending.operation.members.map((m) => m.signatureKey)),
    ).toEqual(new Set([pqSignatureKey, bobPqKey]));
    await sender.append({ ...pending.request, draftId: cnsaDraft.draftId });
    expect(await sender.encryption({ userId: "bob" })).toEqual({
      ciphersuite: CNSA,
      downgrade: null,
    });
  });
}
