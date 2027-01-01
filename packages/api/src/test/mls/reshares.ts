import { TRPCError } from "@trpc/server";
import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { getMessageInbox } from "../../services/message-inbox";
import { MlsFailure } from "../../services/mls-failure";
import { MlsReadability } from "../../services/mls-readability";
import {
  db,
  sender,
  senderWithAfterResponse,
  receiver,
  outsider,
  receiverGroups,
  senderDevice,
  recipientDevice,
  signatureKey,
  wire,
  keyPackage,
  prepare,
  begin,
} from "./fixture";

async function reason(operation: Promise<unknown>) {
  const error = await operation.then(
    () => null,
    (rejection: unknown) => rejection,
  );
  if (!(error instanceof TRPCError)) throw new Error("Expected a TRPCError");
  return MlsFailure.reasonOf(error);
}

/** alice's device sends one whisp to bob's only device, and the upload completes. */
async function sentWhisp(groupId?: string) {
  const draft = await prepare(groupId);
  const pending = await begin(draft.conversationId);
  await sender.append({ ...pending.request, draftId: draft.draftId });
  await db.insert(schema.Message).values({
    id: draft.draftId,
    senderId: "alice",
    groupId,
    fileUrl: "https://files.test/whisp",
    mimeType: "application/vnd.whisp.mls.v1",
  });
  await db
    .update(schema.MlsDraft)
    .set({ completedAt: new Date() })
    .where(eq(schema.MlsDraft.id, draft.draftId));
  const deliveryId = crypto.randomUUID();
  await db.insert(schema.MessageDelivery).values({
    id: deliveryId,
    messageId: draft.draftId,
    recipientId: "bob",
    groupId,
  });
  return {
    messageId: draft.draftId,
    conversationId: draft.conversationId,
    deliveryId,
  };
}

/** bob signs in on a new phone, which publishes keys. */
async function newPhone() {
  const deviceId = crypto.randomUUID();
  await receiver.register({ deviceId, signatureKey });
  await receiver.publish({
    deviceId,
    packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
  });
  return deviceId;
}

async function revisionOf(conversationId: string) {
  const [conversation] = await db
    .select()
    .from(schema.MlsConversation)
    .where(eq(schema.MlsConversation.id, conversationId));
  if (!conversation) throw new Error("Missing test conversation");
  return conversation;
}

export function registerReshareTests() {
  test("a missing Welcome tree triggers a fresh conversation and a usable reshare", async () => {
    const whisp = await sentWhisp();
    // A classical Welcome from an older joiner: 152 bytes of encrypted
    // secrets followed by 236 bytes of encrypted GroupInfo, with no tree.
    const incomplete = Buffer.concat([
      Buffer.from([0, 1, 0, 3, 0, 1, 0x40, 152]),
      Buffer.alloc(152),
      Buffer.from([0x40, 236]),
      Buffer.alloc(236),
    ]).toString("base64");
    await db
      .update(schema.MlsWelcome)
      .set({ data: incomplete })
      .where(eq(schema.MlsWelcome.conversationId, whisp.conversationId));

    expect(await getMessageInbox(db, "bob", recipientDevice)).toEqual([]);
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [],
    });
    expect(
      await reason(
        receiver.delivery({
          deviceId: recipientDevice,
          deliveryId: whisp.deliveryId,
        }),
      ),
    ).toBe("sent_before_device");
    const next = await prepare();
    expect(next.conversationId).not.toBe(whisp.conversationId);
    const first = await begin(next.conversationId);
    expect(first.operation.packages.map((p) => p.deviceId)).toEqual([
      recipientDevice,
    ]);
    await sender.append({ ...first.request, draftId: next.draftId });
    const retry = await sender.prepare({
      deviceId: senderDevice,
      recipients: ["bob"],
      draftId: whisp.messageId,
    });
    expect(retry.conversations[0]?.id).toBe(whisp.conversationId);
    expect(await sender.reshares({ deviceId: senderDevice })).toMatchObject({
      reshare: [
        { messageId: whisp.messageId, conversationId: next.conversationId },
      ],
    });
    const conversation = await revisionOf(next.conversationId);
    const tasks: (() => Promise<void>)[] = [];
    expect(
      await senderWithAfterResponse((task) =>
        tasks.push(task),
      ).publishApplication({
        deviceId: senderDevice,
        conversationId: conversation.id,
        draftId: whisp.messageId,
        epoch: conversation.epoch,
        ciphertext: Buffer.from("reshared-key").toString("base64"),
        reshare: true,
      }),
    ).toMatchObject({ kind: "published" });
    expect(tasks).toHaveLength(1);
    expect(
      await receiver.delivery({
        deviceId: recipientDevice,
        deliveryId: whisp.deliveryId,
      }),
    ).toMatchObject({ conversationId: next.conversationId });
    expect(await getMessageInbox(db, "bob", recipientDevice)).toMatchObject([
      { conversationId: next.conversationId },
    ]);
    expect(await sender.reshares({ deviceId: senderDevice })).toMatchObject({
      reshare: [],
    });
  });

  test("a whisp sent before a device joined is reported as such, not as a broken conversation", async () => {
    const whisp = await sentWhisp();
    const phone = await newPhone();
    expect(
      await reason(
        receiver.delivery({ deviceId: phone, deliveryId: whisp.deliveryId }),
      ),
    ).toBe("sent_before_device");
    expect(
      await receiver.delivery({
        deviceId: recipientDevice,
        deliveryId: whisp.deliveryId,
      }),
    ).toMatchObject({ conversationId: whisp.conversationId });
  });

  test("an Expo backlog cannot hide candidates whose keys the native app holds", async () => {
    const { conversationId } = await sentWhisp();
    const drafts = Array.from({ length: 20 }, () => crypto.randomUUID());
    await db.insert(schema.MlsDraft).values(
      drafts.map((id) => ({
        id,
        senderId: "alice",
        senderDeviceId: senderDevice,
        recipients: ["bob"],
        conversationIds: [conversationId],
        completedAt: new Date(),
        expiresAt: new Date(),
      })),
    );
    await db.insert(schema.Message).values(
      drafts.map((id) => ({
        id,
        senderId: "alice",
        fileUrl: "https://files.test/whisp",
        mimeType: "application/vnd.whisp.mls.v1",
      })),
    );
    await db.insert(schema.MessageDelivery).values(
      drafts.map((messageId) => ({
        id: crypto.randomUUID(),
        messageId,
        recipientId: "bob",
      })),
    );
    await newPhone();
    const pending = await sender.reshares({ deviceId: senderDevice });
    expect(pending.held).toHaveLength(21);
    expect(new Set(pending.reshare.map((item) => item.messageId))).toEqual(
      new Set(pending.held),
    );
  });

  test("the sending device reshares the key so a recipient's new phone can open it", async () => {
    const whisp = await sentWhisp();
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [],
    });
    const phone = await newPhone();
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [
        { messageId: whisp.messageId, conversationId: whisp.conversationId },
      ],
    });
    // Without the flag, a published draft is never encrypted again.
    const { revision } = await revisionOf(whisp.conversationId);
    expect(
      await sender.beginSend({
        deviceId: senderDevice,
        conversationId: whisp.conversationId,
        draftId: whisp.messageId,
        revision,
      }),
    ).toMatchObject({ kind: "published" });
    const begun = await sender.beginSend({
      deviceId: senderDevice,
      conversationId: whisp.conversationId,
      draftId: whisp.messageId,
      revision,
      reshare: true,
    });
    if (begun.kind !== "operation") throw new Error("Expected an operation");
    expect(begun.operation.packages.map((p) => p.deviceId)).toEqual([phone]);
    const tasks: (() => Promise<void>)[] = [];
    await senderWithAfterResponse((task) => tasks.push(task)).append({
      operationId: begun.operation.operationId,
      deviceId: senderDevice,
      draftId: whisp.messageId,
      commits: [
        { data: wire, members: begun.operation.members, welcome: wire },
      ],
      welcomes: begun.operation.packages.map((p) => ({
        keyPackageId: p.keyPackageId,
        commitIndex: 0,
      })),
      ciphertext: wire,
      reshare: true,
    });
    // The new phone's push outlives the response.
    expect(tasks).toHaveLength(1);
    await tasks[0]?.();
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [],
    });
    // Both phones open it; the original device keeps its original copy.
    for (const deviceId of [phone, recipientDevice])
      expect(
        await receiver.delivery({ deviceId, deliveryId: whisp.deliveryId }),
      ).toMatchObject({ conversationId: whisp.conversationId });
    // The new phone reads from its Welcome, which precedes the reshared key.
    const synced = await receiver.sync({
      deviceId: phone,
      conversationId: whisp.conversationId,
      after: 0,
    });
    expect(synced.events.at(-1)?.entry).toMatchObject({
      kind: "application",
      messageId: whisp.messageId,
    });
    expect(synced.retainedMessageIds).toContain(whisp.messageId);
    // Once opened, the sender stops holding the key.
    await db
      .update(schema.MessageDelivery)
      .set({ readAt: new Date() })
      .where(eq(schema.MessageDelivery.id, whisp.deliveryId));
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [],
      reshare: [],
    });
  });

  test("a reshare goes to the replacement conversation a new phone started", async () => {
    const whisp = await sentWhisp();
    const phone = await newPhone();
    await sender.publish({
      deviceId: senderDevice,
      packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
    });
    // bob's new phone sends first, which replaces the conversation.
    const reply = await receiver.prepare({
      deviceId: phone,
      recipients: ["alice"],
    });
    const replacement = reply.conversations[0];
    if (!replacement) throw new Error("Missing replacement conversation");
    expect(replacement.id).not.toBe(whisp.conversationId);
    const operation = await receiver.begin({
      deviceId: phone,
      conversationId: replacement.id,
      revision: 0,
    });
    await receiver.append({
      operationId: operation.operationId,
      deviceId: phone,
      draftId: reply.draftId,
      commits: [{ data: wire, members: operation.members, welcome: wire }],
      welcomes: operation.packages.map((p) => ({
        keyPackageId: p.keyPackageId,
        commitIndex: 0,
      })),
      ciphertext: wire,
    });
    expect(await sender.reshares({ deviceId: senderDevice })).toMatchObject({
      reshare: [{ messageId: whisp.messageId, conversationId: replacement.id }],
    });
    // Every device is already in the replacement: one application suffices.
    const conversation = await revisionOf(replacement.id);
    expect(
      await sender.publishApplication({
        deviceId: senderDevice,
        conversationId: replacement.id,
        draftId: whisp.messageId,
        epoch: conversation.epoch,
        ciphertext: Buffer.from("reshared-key").toString("base64"),
        reshare: true,
      }),
    ).toMatchObject({ kind: "published" });
    expect(await sender.reshares({ deviceId: senderDevice })).toMatchObject({
      reshare: [],
    });
    expect(
      await receiver.delivery({
        deviceId: phone,
        deliveryId: whisp.deliveryId,
      }),
    ).toMatchObject({ conversationId: replacement.id });
    expect(
      await receiver.delivery({
        deviceId: recipientDevice,
        deliveryId: whisp.deliveryId,
      }),
    ).toMatchObject({ conversationId: whisp.conversationId });
  });

  test("only the sending device reshares, and only unread whisps", async () => {
    const whisp = await sentWhisp();
    await newPhone();
    const otherDevice = crypto.randomUUID();
    await sender.register({ deviceId: otherDevice, signatureKey });
    expect(await sender.reshares({ deviceId: otherDevice })).toEqual({
      held: [],
      reshare: [],
    });
    const { revision, epoch } = await revisionOf(whisp.conversationId);
    await db
      .update(schema.MessageDelivery)
      .set({ readAt: new Date() })
      .where(eq(schema.MessageDelivery.id, whisp.deliveryId));
    // Opened meanwhile: nothing to do, and a late publish is refused.
    expect(
      await sender.beginSend({
        deviceId: senderDevice,
        conversationId: whisp.conversationId,
        draftId: whisp.messageId,
        revision,
        reshare: true,
      }),
    ).toMatchObject({ kind: "published" });
    expect(
      await sender.publishApplication({
        deviceId: senderDevice,
        conversationId: whisp.conversationId,
        draftId: whisp.messageId,
        epoch,
        ciphertext: Buffer.from("late-key").toString("base64"),
        reshare: true,
      }),
    ).toEqual({ kind: "cancelled" });
  });

  test("a group whisp's key never reaches someone who joined the group after it was sent", async () => {
    await db.insert(schema.GroupMember).values([
      { groupId: "reshare-group", userId: "alice" },
      { groupId: "reshare-group", userId: "bob" },
    ]);
    const whisp = await sentWhisp("reshare-group");
    await newPhone();
    expect(await sender.reshares({ deviceId: senderDevice })).toMatchObject({
      reshare: [{ messageId: whisp.messageId }],
    });
    await db
      .insert(schema.GroupMember)
      .values({ groupId: "reshare-group", userId: "mallory" });
    const malloryDevice = crypto.randomUUID();
    await outsider.register({ deviceId: malloryDevice, signatureKey });
    await outsider.publish({
      deviceId: malloryDevice,
      packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
    });
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [],
    });
    const { revision } = await revisionOf(whisp.conversationId);
    expect(
      await sender.beginSend({
        deviceId: senderDevice,
        conversationId: whisp.conversationId,
        draftId: whisp.messageId,
        revision,
        reshare: true,
      }),
    ).toMatchObject({ kind: "published" });
  });

  test("a new phone's inbox leaves out whisps it cannot open until their key is shared", async () => {
    const whisp = await sentWhisp();
    const phone = await newPhone();
    const ids = async (deviceId?: string) =>
      (await getMessageInbox(db, "bob", deviceId)).map((d) => d.messageId);
    expect(await ids(phone)).toEqual([]);
    expect(await ids(recipientDevice)).toEqual([whisp.messageId]);
    // Older clients name no device and see every unread whisp.
    expect(await ids()).toEqual([whisp.messageId]);
    const { revision } = await revisionOf(whisp.conversationId);
    const begun = await sender.beginSend({
      deviceId: senderDevice,
      conversationId: whisp.conversationId,
      draftId: whisp.messageId,
      revision,
      reshare: true,
    });
    if (begun.kind !== "operation") throw new Error("Expected an operation");
    await sender.append({
      operationId: begun.operation.operationId,
      deviceId: senderDevice,
      draftId: whisp.messageId,
      commits: [
        { data: wire, members: begun.operation.members, welcome: wire },
      ],
      welcomes: begun.operation.packages.map((p) => ({
        keyPackageId: p.keyPackageId,
        commitIndex: 0,
      })),
      ciphertext: wire,
      reshare: true,
    });
    expect(await ids(phone)).toEqual([whisp.messageId]);
  });

  test("a new phone's group inbox leaves out whisps it cannot open", async () => {
    await db.insert(schema.GroupMember).values([
      { groupId: "reshare-group", userId: "alice" },
      { groupId: "reshare-group", userId: "bob" },
    ]);
    const whisp = await sentWhisp("reshare-group");
    const phone = await newPhone();
    const ids = async (deviceId?: string) =>
      (await receiverGroups.inbox({ groupId: "reshare-group", deviceId })).map(
        (d) => d.messageId,
      );
    expect(await ids(phone)).toEqual([]);
    expect(await ids(recipientDevice)).toEqual([whisp.messageId]);
    // Older clients name no device and see every unread whisp.
    expect(await ids()).toEqual([whisp.messageId]);
  });

  test("a new phone's friend row leaves out the last whisp it cannot open, unless it was read", async () => {
    const whisp = await sentWhisp();
    const phone = await newPhone();
    const last = new Map([["alice", whisp.messageId]]);
    expect(await MlsReadability.hiddenReceived(db, "bob", phone, last)).toEqual(
      new Set(["alice"]),
    );
    expect(
      await MlsReadability.hiddenReceived(db, "bob", recipientDevice, last),
    ).toEqual(new Set());
    // Opened on the old phone: the row shows it as received and opened.
    await db
      .update(schema.MessageDelivery)
      .set({ readAt: new Date() })
      .where(eq(schema.MessageDelivery.id, whisp.deliveryId));
    expect(await MlsReadability.hiddenReceived(db, "bob", phone, last)).toEqual(
      new Set(),
    );
  });

  test("the sender sees a whisp as waiting until a recipient device can open it, or undeliverable", async () => {
    const whisp = await sentWhisp();
    const last = new Map([["bob", whisp.messageId]]);
    expect(await MlsReadability.sent(db, "alice", last)).toEqual(new Map());
    // bob reinstalls: the old device is gone, the new one has no key yet.
    await db
      .update(schema.MlsDevice)
      .set({ revokedAt: new Date() })
      .where(eq(schema.MlsDevice.id, recipientDevice));
    await newPhone();
    // A sending device that never published post-quantum keys is the Expo app.
    expect(await MlsReadability.sent(db, "alice", last)).toEqual(
      new Map([["bob", "undeliverable"]]),
    );
    await db
      .update(schema.MlsDevice)
      .set({ ciphersuites: [1, 0x4f] })
      .where(eq(schema.MlsDevice.id, senderDevice));
    expect(await MlsReadability.sent(db, "alice", last)).toEqual(
      new Map([["bob", "waiting"]]),
    );
    await db
      .update(schema.MlsDevice)
      .set({ revokedAt: new Date() })
      .where(eq(schema.MlsDevice.id, senderDevice));
    expect(await MlsReadability.sent(db, "alice", last)).toEqual(
      new Map([["bob", "undeliverable"]]),
    );
    await db
      .update(schema.MessageDelivery)
      .set({ readAt: new Date() })
      .where(eq(schema.MessageDelivery.id, whisp.deliveryId));
    expect(await MlsReadability.sent(db, "alice", last)).toEqual(new Map());
  });

  test("group reshare still reaches another member's new phone when sender blocked a third member", async () => {
    await db.insert(schema.GroupMember).values([
      { groupId: "blocked-group", userId: "alice" },
      { groupId: "blocked-group", userId: "bob" },
      { groupId: "blocked-group", userId: "mallory" },
    ]);
    const malloryDevice = crypto.randomUUID();
    await outsider.register({ deviceId: malloryDevice, signatureKey });
    await outsider.publish({
      deviceId: malloryDevice,
      packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
    });
    // Alice blocks Mallory before sending. Mallory stays in the group's MLS
    // conversation, but gets no MessageDelivery and is omitted from draft.recipients.
    await db
      .insert(schema.UserBlock)
      .values({ blockerId: "alice", blockedId: "mallory" });

    const whisp = await sentWhisp("blocked-group");
    const bobNewPhone = await newPhone();

    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [
        {
          messageId: whisp.messageId,
          conversationId: whisp.conversationId,
        },
      ],
    });
    const { revision } = await revisionOf(whisp.conversationId);
    const begun = await sender.beginSend({
      deviceId: senderDevice,
      conversationId: whisp.conversationId,
      draftId: whisp.messageId,
      revision,
      reshare: true,
    });
    if (begun.kind !== "operation") throw new Error("Expected an operation");
    expect(begun.operation.packages.map((p) => p.deviceId)).toEqual([
      bobNewPhone,
    ]);
    await sender.append({
      operationId: begun.operation.operationId,
      deviceId: senderDevice,
      draftId: whisp.messageId,
      commits: [
        { data: wire, members: begun.operation.members, welcome: wire },
      ],
      welcomes: begun.operation.packages.map((p) => ({
        keyPackageId: p.keyPackageId,
        commitIndex: 0,
      })),
      ciphertext: wire,
      reshare: true,
    });
    expect(await sender.reshares({ deviceId: senderDevice })).toEqual({
      held: [whisp.messageId],
      reshare: [],
    });
  });

  test("leaving and rejoining a group does not leave unopenable pre-leave unread whisps", async () => {
    await db.insert(schema.GroupMember).values([
      { groupId: "rejoin-group", userId: "alice" },
      { groupId: "rejoin-group", userId: "bob" },
    ]);
    const whisp = await sentWhisp("rejoin-group");
    expect(
      (
        await receiverGroups.inbox({
          groupId: "rejoin-group",
          deviceId: recipientDevice,
        })
      ).map((d) => d.messageId),
    ).toEqual([whisp.messageId]);

    await receiverGroups.leave({ groupId: "rejoin-group" });
    // Bob is added back later.
    await db
      .insert(schema.GroupMember)
      .values({ groupId: "rejoin-group", userId: "bob" });
    expect(
      await receiverGroups.inbox({
        groupId: "rejoin-group",
        deviceId: recipientDevice,
      }),
    ).toEqual([]);
  });
}
