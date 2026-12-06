/* eslint-disable unicorn/no-array-sort -- Every sorted array is newly allocated. */
import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { validateDraft } from "../../services/mls";
import { MlsDelivery } from "../../services/mls-delivery";
import { retainedMlsMessages } from "../../services/mls-retention";
import {
  db,
  sender,
  outsider,
  senderDevice,
  signatureKey,
  wire,
  begin,
} from "./fixture";

const file = { url: "https://example.ufs.sh/f/cipher", key: "cipher" };

/** mallory is a friend on an app version without encryption until upgraded. */
async function befriendMallory() {
  await db
    .insert(schema.Friendship)
    .values({ userIdA: "alice", userIdB: "mallory" });
}
async function upgradeMallory(packages = 1) {
  const device = crypto.randomUUID();
  await outsider.register({ deviceId: device, signatureKey });
  if (packages)
    await outsider.publish({
      deviceId: device,
      packages: Array.from({ length: packages }, () => ({
        id: crypto.randomUUID(),
        data: wire,
      })),
    });
  return device;
}
async function prepareBoth(draftId?: string) {
  const draft = await sender.prepare({
    deviceId: senderDevice,
    draftId,
    recipients: ["bob", "mallory"],
  });
  const conversation = (recipient: string) => {
    const found = draft.conversations.find((c) => c.recipientId === recipient);
    if (!found) throw new Error(`Missing ${recipient} conversation`);
    return found;
  };
  return { draft, bob: conversation("bob"), mallory: conversation("mallory") };
}
async function seal(draftId: string, conversationId: string) {
  const pending = await begin(conversationId);
  await sender.append({ ...pending.request, draftId });
}
async function deliveredTo(draftId: string) {
  const rows = await db
    .select({ recipientId: schema.MessageDelivery.recipientId })
    .from(schema.MessageDelivery)
    .where(eq(schema.MessageDelivery.messageId, draftId));
  return rows.map((row) => row.recipientId).sort();
}

export function registerPartialDeliveryTests() {
  test("prepare reports which direct recipients can receive encrypted whisps now", async () => {
    await befriendMallory();
    let prepared = await prepareBoth();
    expect(prepared.draft.supportsPartialDelivery).toBe(true);
    expect(prepared.bob.ready).toBe(true);
    // No encryption device: mallory has not upgraded.
    expect(prepared.mallory.ready).toBe(false);
    const device = await upgradeMallory(0);
    prepared = await prepareBoth();
    // A device without unused keys cannot be added to the conversation yet.
    expect(prepared.mallory.ready).toBe(false);
    await outsider.publish({
      deviceId: device,
      packages: [{ id: crypto.randomUUID(), data: wire }],
    });
    prepared = await prepareBoth();
    expect(prepared.mallory.ready).toBe(true);
  });

  test("readiness spends each device's unused keys once per new conversation", async () => {
    await befriendMallory();
    await upgradeMallory();
    // The sender's second phone must join both new conversations, but has one key.
    const phone = crypto.randomUUID();
    await sender.register({ deviceId: phone, signatureKey });
    await sender.publish({
      deviceId: phone,
      packages: [{ id: crypto.randomUUID(), data: wire }],
    });
    const { bob, mallory } = await prepareBoth();
    expect([bob.ready, mallory.ready]).toEqual([true, false]);
  });

  test("group conversations are always attempted together", async () => {
    await db.insert(schema.GroupMember).values([
      { groupId: "group", userId: "alice" },
      { groupId: "group", userId: "bob" },
    ]);
    const draft = await sender.prepare({
      deviceId: senderDevice,
      groupId: "group",
    });
    expect(draft.conversations).toEqual([
      { id: expect.any(String), recipientId: null, ready: true },
    ]);
  });

  test("one upload reaches sealed recipients now and pending recipients later", async () => {
    await befriendMallory();
    const { draft, bob, mallory } = await prepareBoth();
    await expect(validateDraft(db, "alice", draft.draftId)).rejects.toThrow(
      "not encrypted for any recipient",
    );
    await seal(draft.draftId, bob.id);
    const checked = await validateDraft(db, "alice", draft.draftId);
    expect(checked.sealedRecipients).toEqual(["bob"]);
    expect(checked.pendingRecipients).toEqual(["mallory"]);

    await MlsDelivery.complete(db, "alice", draft.draftId, file);
    expect(await deliveredTo(draft.draftId)).toEqual(["bob"]);
    expect(await MlsDelivery.awaitingRecipients(db, draft.draftId)).toBe(true);

    // Nothing new until mallory upgrades and her conversation is sealed.
    expect(
      await sender.deliverPending({
        deviceId: senderDevice,
        draftId: draft.draftId,
      }),
    ).toEqual({ status: "pending", pending: ["mallory"] });
    await upgradeMallory();
    const retried = await prepareBoth(draft.draftId);
    expect(retried.mallory).toEqual({ ...mallory, ready: true });
    await seal(draft.draftId, mallory.id);
    expect(
      await sender.deliverPending({
        deviceId: senderDevice,
        draftId: draft.draftId,
      }),
    ).toEqual({ status: "complete", pending: [] });
    expect(await deliveredTo(draft.draftId)).toEqual(["bob", "mallory"]);
    const messages = await db.select().from(schema.Message);
    expect(messages.map((m) => m.id)).toEqual([draft.draftId]);
    expect(await MlsDelivery.awaitingRecipients(db, draft.draftId)).toBe(false);
    // Retrying a finished delivery is idempotent.
    expect(
      await sender.deliverPending({
        deviceId: senderDevice,
        draftId: draft.draftId,
      }),
    ).toEqual({ status: "complete", pending: [] });
    expect(await deliveredTo(draft.draftId)).toEqual(["bob", "mallory"]);
  });

  test("a delivered recipient's later device change does not block pending recipients", async () => {
    await befriendMallory();
    const { draft, bob, mallory } = await prepareBoth();
    await seal(draft.draftId, bob.id);
    await MlsDelivery.complete(db, "alice", draft.draftId, file);
    await db.insert(schema.MlsDevice).values({
      id: crypto.randomUUID(),
      userId: "bob",
      signatureKey,
      createdAt: new Date(),
    });
    await upgradeMallory();
    await seal(draft.draftId, mallory.id);
    expect(
      await sender.deliverPending({
        deviceId: senderDevice,
        draftId: draft.draftId,
      }),
    ).toEqual({ status: "complete", pending: [] });
  });

  test("a delivery removed by a block is never recreated by pending delivery", async () => {
    await befriendMallory();
    const { draft, bob, mallory } = await prepareBoth();
    await seal(draft.draftId, bob.id);
    await MlsDelivery.complete(db, "alice", draft.draftId, file);
    expect(await retainedMlsMessages(db, bob.id, "bob")).toEqual([
      draft.draftId,
    ]);
    // Blocking removes deliveries; unblocking and re-friending keeps the
    // friendship and conversation roster that validation checks.
    await db
      .delete(schema.MessageDelivery)
      .where(eq(schema.MessageDelivery.recipientId, "bob"));
    expect(await retainedMlsMessages(db, bob.id, "bob")).toEqual([]);
    await upgradeMallory();
    await seal(draft.draftId, mallory.id);
    expect(
      await sender.deliverPending({
        deviceId: senderDevice,
        draftId: draft.draftId,
      }),
    ).toEqual({ status: "complete", pending: [] });
    expect(await deliveredTo(draft.draftId)).toEqual(["mallory"]);
    expect(await MlsDelivery.awaitingRecipients(db, draft.draftId)).toBe(false);
  });

  test("pending delivery requires an uploaded draft from the same device and expires with it", async () => {
    await befriendMallory();
    const { draft, bob } = await prepareBoth();
    await seal(draft.draftId, bob.id);
    const input = { deviceId: senderDevice, draftId: draft.draftId };
    await expect(sender.deliverPending(input)).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
    });
    await MlsDelivery.complete(db, "alice", draft.draftId, file);
    await expect(
      outsider.deliverPending({ ...input, deviceId: crypto.randomUUID() }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    await db
      .update(schema.MlsDraft)
      .set({ expiresAt: new Date(Date.now() - 1000) })
      .where(eq(schema.MlsDraft.id, draft.draftId));
    expect(await sender.deliverPending(input)).toEqual({
      status: "expired",
      pending: ["mallory"],
    });
    expect(await MlsDelivery.awaitingRecipients(db, draft.draftId)).toBe(false);
  });
}
