import { expect, test } from "bun:test";
import { generateKeyPairSync, sign } from "node:crypto";

import { eq } from "@acme/db";
import {
  Friendship,
  FriendReceiptCopy,
  MlsDevice,
  Message,
  MessageDelivery,
  MlsDraftConversation,
} from "@acme/db/schema";

import { friendHistory, receiptEnvelopes } from "../../services/friend-history";
import { MessageRetention } from "../../services/message-retention";
import { MlsDelivery } from "../../services/mls-delivery";
import {
  begin,
  db,
  outsider,
  receiver,
  recipientDevice,
  sender,
  senderDevice,
} from "./fixture";

function identity(user: string, deviceId: string) {
  const pair = generateKeyPairSync("ed25519");
  const x = pair.publicKey.export({ format: "jwk" }).x;
  if (!x) throw new Error("Missing Ed25519 public key");
  const publicKey = Buffer.alloc(1216, 7).toString("base64");
  const certificate = JSON.stringify([
    "whisp.history.key.v1",
    user,
    deviceId,
    publicKey,
  ]);
  return {
    deviceId,
    signatureKey: Buffer.from(x, "base64url").toString("base64"),
    receiptKey: {
      publicKey,
      signature: sign(null, Buffer.from(certificate), pair.privateKey).toString(
        "base64",
      ),
    },
  };
}

function copy(deviceId: string, byte: number) {
  return { deviceId, ciphertext: Buffer.alloc(1201, byte).toString("base64") };
}

export function registerHistoryTests() {
  test("History key certificates bind a specific account and device", async () => {
    const key = identity("bob", crypto.randomUUID());
    await expect(outsider.register(key)).rejects.toMatchObject({
      code: "PRECONDITION_FAILED",
    });
    await expect(
      receiver.register({ ...key, deviceId: crypto.randomUUID() }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    await receiver.register(key);
    await receiver.register(key);
  });

  test("History copies survive media purge, reach a later device and expire with the receipt", async () => {
    const alice = identity("alice", senderDevice);
    const bob = identity("bob", recipientDevice);
    for (const phone of [alice, bob]) {
      // Give the two fixture phones real verification keys before they opt in.
      await db
        .update(MlsDevice)
        .set({ signatureKey: phone.signatureKey })
        .where(eq(MlsDevice.id, phone.deviceId));
    }
    await receiver.register(bob);
    const input = {
      ...alice,
      recipients: ["bob"],
      draftId: crypto.randomUUID(),
    };
    const draft = await sender.prepare(input);
    const [conversation] = draft.conversations;
    if (
      !conversation ||
      !("receiptId" in conversation) ||
      typeof conversation.receiptId !== "string"
    )
      throw new Error("Missing reserved ID");
    const deliveryId = conversation.receiptId;
    expect(draft.receiptTargets).toHaveLength(2);
    expect((await sender.prepare(input)).conversations).toEqual(
      draft.conversations,
    );
    const seal = {
      ...(await begin(conversation.id)).request,
      draftId: draft.draftId,
    };
    await expect(
      sender.append({ ...seal, receiptCopies: [copy(crypto.randomUUID(), 1)] }),
    ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    await sender.append({
      ...seal,
      receiptCopies: [copy(senderDevice, 1), copy(recipientDevice, 2)],
    });
    await db.transaction((tx) =>
      MlsDelivery.complete(tx, "alice", draft.draftId, {
        url: "https://example.ufs.sh/f/cipher",
        key: "cipher",
      }),
    );
    expect(
      (await db.select().from(MlsDraftConversation))[0]?.receiptCopies,
    ).toBeNull();
    const history = async (deviceId: string) =>
      (await friendHistory(db, "bob", { friendId: "alice", deviceId }))
        .entries[0];
    expect(await history(recipientDevice)).toMatchObject({
      id: deliveryId,
      sentByMe: false,
      envelope: {
        senderDeviceId: senderDevice,
        signatureKey: alice.signatureKey,
        ciphertext: copy(recipientDevice, 2).ciphertext,
      },
    });
    expect((await history(senderDevice))?.envelope).toBeUndefined();

    const now = new Date();
    const compact = await friendHistory(
      db,
      "bob",
      {
        friendId: "alice",
        deviceId: recipientDevice,
        referencesOnly: true,
      },
      now,
    );
    expect(compact.entries[0]).toMatchObject({
      id: deliveryId,
      hasMarker: true,
    });
    expect(JSON.stringify(compact)).not.toContain("ciphertext");
    const refs = await receiptEnvelopes(
      db,
      "bob",
      recipientDevice,
      {
        deliveries: [deliveryId],
      },
      now,
      true,
    );
    expect(refs[0]?.id).toBe(deliveryId);
    expect(JSON.stringify(refs)).not.toContain("ciphertext");
    expect(
      await receiptEnvelopes(
        db,
        "bob",
        senderDevice,
        {
          deliveries: [deliveryId],
        },
        now,
        true,
      ),
    ).toEqual([]);
    const friendships = (await db.select().from(Friendship)).map((f) => f.id);
    const latest = () =>
      receiptEnvelopes(db, "bob", recipientDevice, { friendships }, now);
    expect(await latest()).toMatchObject([{ id: deliveryId, sentByMe: false }]);
    await db.update(MessageDelivery).set({ readAt: now });
    await db.update(Message).set({ deletedAt: now });
    const after = (days: number) => new Date(now.getTime() + days * 86400_000);
    await MessageRetention.purge(db, after(32));
    expect(await db.select().from(Message)).toHaveLength(0);
    expect(await db.select().from(FriendReceiptCopy)).toHaveLength(2);
    const tablet = identity("bob", crypto.randomUUID());
    await receiver.register(tablet);
    const source = { deviceId: senderDevice };
    expect(await sender.pendingReceipts(source)).toMatchObject([
      {
        deliveryId,
        sender: "alice",
        recipient: "bob",
        target: { ...tablet, userId: "bob" },
        envelope: { ciphertext: copy(senderDevice, 1).ciphertext },
      },
    ]);
    await expect(outsider.pendingReceipts(source)).rejects.toThrow();
    const stranger = identity("mallory", crypto.randomUUID());
    await outsider.register(stranger);
    const share = {
      ...source,
      copies: [
        { deliveryId, ...copy(tablet.deviceId, 3) },
        { deliveryId, ...copy(stranger.deviceId, 4) },
      ],
    };
    await sender.shareReceipts(share);
    await sender.shareReceipts(share);
    expect(await db.select().from(FriendReceiptCopy)).toHaveLength(3);
    expect(await sender.pendingReceipts(source)).toEqual([]);
    expect((await history(tablet.deviceId))?.envelope?.ciphertext).toBe(
      share.copies[0]?.ciphertext,
    );
    await receiver.revoke({ deviceId: tablet.deviceId });
    expect((await history(tablet.deviceId))?.envelope).toBeUndefined();
    await expect(
      receiver.pendingReceipts({ deviceId: tablet.deviceId }),
    ).rejects.toThrow();
    expect(await latest()).toMatchObject([{ id: deliveryId, sentByMe: false }]);
    await db.insert(Message).values({
      id: "legacy",
      senderId: "alice",
      fileUrl: "private",
      createdAt: after(1),
    });
    await db
      .insert(MessageDelivery)
      .values({ id: "newer", messageId: "legacy", recipientId: "bob" });
    expect(await latest()).toEqual([]);
    await MessageRetention.purge(db, after(91));
    expect(await db.select().from(FriendReceiptCopy)).toHaveLength(0);
  });
}
