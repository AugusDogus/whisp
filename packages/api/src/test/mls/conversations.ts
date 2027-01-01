import { describe, expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { validateDraft } from "../../services/mls";
import {
  db,
  sender,
  receiver,
  outsider,
  senderDevice,
  recipientDevice,
  signatureKey,
  wire,
  keyPackage,
  prepare,
  begin,
} from "./fixture";

export function registerConversationTests() {
  describe("persistent MLS conversations", () => {
    test("each recipient's delivery resolves its exact conversation in a multi-recipient send", async () => {
      await db
        .insert(schema.Friendship)
        .values({ userIdA: "alice", userIdB: "mallory" });
      const malloryDevice = crypto.randomUUID();
      await outsider.register({ deviceId: malloryDevice, signatureKey });
      const draft = await sender.prepare({
        deviceId: senderDevice,
        recipients: ["mallory", "bob"],
      });
      const conversations = await db.select().from(schema.MlsConversation);
      for (const [recipient, caller, deviceId] of [
        ["bob", receiver, recipientDevice],
        ["mallory", outsider, malloryDevice],
      ] as const) {
        const scope = JSON.stringify(["direct", "alice", recipient]);
        const expected = conversations.find(
          (conversation) => conversation.scope === scope,
        );
        if (!expected) throw new Error("Missing recipient conversation");
        const deliveryId = crypto.randomUUID();
        await db.insert(schema.MessageDelivery).values({
          id: deliveryId,
          messageId: draft.draftId,
          recipientId: recipient,
        });
        expect(await caller.delivery({ deviceId, deliveryId })).toMatchObject({
          kind: "mls",
          conversationId: expected.id,
        });
      }
    });
    test("group deliveries resolve the group conversation rather than a direct conversation", async () => {
      await prepare();
      await db.insert(schema.GroupMember).values([
        { groupId: "group", userId: "alice" },
        { groupId: "group", userId: "bob" },
      ]);
      const draft = await prepare("group");
      const deliveryId = crypto.randomUUID();
      await db.insert(schema.MessageDelivery).values({
        id: deliveryId,
        messageId: draft.draftId,
        recipientId: "bob",
        groupId: "group",
      });
      expect(
        await receiver.delivery({ deviceId: recipientDevice, deliveryId }),
      ).toMatchObject({
        kind: "mls",
        conversationId: draft.conversationId,
        groupId: "group",
      });
    });
    test("refuses sends addressed to the sender", async () => {
      for (const recipients of [["alice"], ["alice", "bob"]])
        await expect(
          sender.prepare({ deviceId: senderDevice, recipients }),
        ).rejects.toMatchObject({
          code: "PRECONDITION_FAILED",
          message:
            "You can't send a whisp to yourself. Remove yourself from the recipients and send it again.",
        });
    });
    test("a new device can send without an old device, preserving old deliveries", async () => {
      const original = await prepare();
      const first = await begin(original.conversationId);
      await sender.append({ ...first.request, draftId: original.draftId });
      const deliveryId = crypto.randomUUID();
      await db.insert(schema.MessageDelivery).values({
        id: deliveryId,
        messageId: original.draftId,
        recipientId: "bob",
      });
      const newDevice = crypto.randomUUID();
      await sender.register({ deviceId: newDevice, signatureKey });
      await sender.publish({
        deviceId: senderDevice,
        packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
      });
      const input = {
        deviceId: newDevice,
        recipients: ["bob"],
        draftId: crypto.randomUUID(),
      };
      const next = await sender.prepare(input);
      const replacement = next.conversations[0];
      if (!replacement) throw new Error("Missing replacement conversation");
      expect(replacement.id).not.toBe(original.conversationId);
      expect(await sender.prepare(input)).toEqual(next);
      expect(
        await sender.sync({
          deviceId: newDevice,
          conversationId: replacement.id,
          after: 0,
        }),
      ).toMatchObject({ conversation: { revision: 0 } });
      const operation = await sender.begin({
        deviceId: newDevice,
        conversationId: replacement.id,
        revision: 0,
      });
      expect(new Set(operation.members.map((m) => m.deviceId))).toEqual(
        new Set([senderDevice, recipientDevice, newDevice]),
      );
      expect(new Set(operation.packages.map((p) => p.deviceId))).toEqual(
        new Set([senderDevice, recipientDevice]),
      );
      await sender.append({
        operationId: operation.operationId,
        deviceId: newDevice,
        draftId: next.draftId,
        commits: [{ data: wire, members: operation.members, welcome: wire }],
        welcomes: operation.packages.map((p) => ({
          keyPackageId: p.keyPackageId,
          commitIndex: 0,
        })),
        ciphertext: wire,
      });
      const subsequent = await prepare();
      expect(subsequent.conversationId).toBe(replacement.id);
      expect(
        await receiver.delivery({ deviceId: recipientDevice, deliveryId }),
      ).toMatchObject({ conversationId: original.conversationId });
      expect(
        await sender.prepare({
          deviceId: senderDevice,
          recipients: ["bob"],
          draftId: original.draftId,
        }),
      ).toMatchObject({ conversations: [{ id: original.conversationId }] });
      expect(
        await sender.sync({
          deviceId: senderDevice,
          conversationId: replacement.id,
          after: 0,
        }),
      ).toMatchObject({ welcome: { deviceId: senderDevice } });
      await expect(
        sender.sync({
          deviceId: newDevice,
          conversationId: original.conversationId,
          after: 0,
        }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    });
    for (const kind of ["direct", "group"] as const) {
      test(`a paused ${kind} send recovers on a new device and reuses the replacement`, async () => {
        if (kind === "group")
          await db.insert(schema.GroupMember).values([
            { groupId: "group", userId: "alice" },
            { groupId: "group", userId: "bob" },
          ]);
        const target =
          kind === "direct" ? { recipients: ["bob"] } : { groupId: "group" };
        const initial = await sender.prepare({
          deviceId: senderDevice,
          ...target,
        });
        const original = initial.conversations[0];
        if (!original) throw new Error("Missing initial conversation");
        const first = await begin(original.id);
        await sender.append({ ...first.request, draftId: initial.draftId });
        const deviceId = crypto.randomUUID();
        await sender.register({ deviceId, signatureKey });
        await sender.publish({
          deviceId: senderDevice,
          packages: [{ id: crypto.randomUUID(), data: keyPackage() }],
        });
        // Reproduce a durable job already prepared by the old server.
        const draftId = crypto.randomUUID();
        await db.insert(schema.MlsDraft).values({
          id: draftId,
          senderId: "alice",
          senderDeviceId: deviceId,
          recipients: ["bob"],
          groupId: kind === "group" ? "group" : null,
          conversationIds: [original.id],
          expiresAt: new Date(Date.now() + 60_000),
        });
        const recovered = await sender.prepare({
          deviceId,
          draftId,
          ...target,
        });
        const next = recovered.conversations[0];
        if (!next) throw new Error("Missing recovered conversation");
        expect(next.id).not.toBe(original.id);
        expect(await sender.prepare({ deviceId, draftId, ...target })).toEqual(
          recovered,
        );
        const operation = await sender.begin({
          deviceId,
          conversationId: next.id,
          revision: 0,
        });
        await sender.append({
          operationId: operation.operationId,
          deviceId,
          draftId,
          commits: [{ data: wire, members: operation.members, welcome: wire }],
          welcomes: operation.packages.map((p) => ({
            keyPackageId: p.keyPackageId,
            commitIndex: 0,
          })),
          ciphertext: wire,
        });
        expect(
          (await validateDraft(db, "alice", draftId)).conversationIds,
        ).toEqual([next.id]);
        expect(
          (await sender.prepare({ deviceId, ...target })).conversations.map(
            (c) => c.id,
          ),
        ).toEqual([next.id]);
        const deliveryId = crypto.randomUUID();
        await db.insert(schema.MessageDelivery).values({
          id: deliveryId,
          messageId: initial.draftId,
          recipientId: "bob",
          groupId: kind === "group" ? "group" : null,
        });
        expect(
          await receiver.delivery({
            deviceId: recipientDevice,
            deliveryId,
          }),
        ).toMatchObject({ conversationId: original.id });
        await expect(
          outsider.prepare({ deviceId, ...target }),
        ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      });
    }
    test("binds immutable device identities to authenticated accounts", async () => {
      await expect(
        outsider.register({ deviceId: senderDevice, signatureKey }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      await expect(
        sender.register({
          deviceId: senderDevice,
          signatureKey: Buffer.alloc(32, 2).toString("base64"),
        }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      await outsider.revoke({ deviceId: senderDevice });
      expect(await sender.devices()).toHaveLength(1);
      await sender.revoke({ deviceId: senderDevice });
      await expect(
        sender.register({ deviceId: senderDevice, signatureKey }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    });
    test("reuses a direct conversation for both participants across whisps", async () => {
      const first = await prepare();
      const operation = await begin(first.conversationId);
      await sender.append({ ...operation.request, draftId: first.draftId });
      const second = await prepare();
      const reply = await receiver.prepare({
        deviceId: recipientDevice,
        recipients: ["alice"],
      });
      expect(second.conversationId).toBe(first.conversationId);
      expect(reply.conversations[0]?.id).toBe(first.conversationId);
      const next = await begin(second.conversationId, 2);
      expect(next.operation.packages).toHaveLength(0);
      await sender.append({ ...next.request, draftId: second.draftId });
      const synced = await receiver.sync({
        deviceId: recipientDevice,
        conversationId: first.conversationId,
        after: 0,
      });
      expect(synced.conversation.revision).toBe(4);
      expect(synced.welcome?.sequence).toBe(1);
      expect(synced.events.map((e) => e.sequence)).toEqual([2, 3, 4]);
    });
    test("accepts one concurrent commit and settles late requests without rollback ambiguity", async () => {
      const draft = await prepare();
      const first = await begin(draft.conversationId);
      const second = await begin(draft.conversationId);
      expect(first.operation.packages[0]?.keyPackageId).not.toBe(
        second.operation.packages[0]?.keyPackageId,
      );
      expect(
        await sender.append({ ...first.request, draftId: draft.draftId }),
      ).toEqual({ revision: 2 });
      await expect(
        sender.append({ ...second.request, draftId: draft.draftId }),
      ).rejects.toMatchObject({ code: "CONFLICT" });
      expect(
        await sender.settle({
          deviceId: senderDevice,
          operationId: first.operation.operationId,
        }),
      ).toEqual({ revision: 2 });
      expect(
        await sender.settle({
          deviceId: senderDevice,
          operationId: second.operation.operationId,
        }),
      ).toEqual({ revision: null });
      await expect(
        sender.append({ ...second.request, draftId: draft.draftId }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      expect(
        await sender.append({ ...first.request, draftId: draft.draftId }),
      ).toEqual({ revision: 2 });
      expect(await db.select().from(schema.MlsEvent)).toHaveLength(2);
    });
    test("requires a Welcome for each newly added device, rejects unauthorized log access", async () => {
      const draft = await prepare();
      const pending = await begin(draft.conversationId);
      await expect(
        sender.append({
          ...pending.request,
          draftId: draft.draftId,
          welcomes: [],
        }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      expect(await db.select().from(schema.MlsEvent)).toHaveLength(0);
      await sender.append({ ...pending.request, draftId: draft.draftId });
      await expect(
        outsider.sync({
          deviceId: recipientDevice,
          conversationId: draft.conversationId,
          after: 0,
        }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      await expect(
        outsider.prepare({ deviceId: senderDevice, recipients: ["bob"] }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      const newcomer = crypto.randomUUID();
      await receiver.register({ deviceId: newcomer, signatureKey });
      await expect(
        receiver.sync({
          deviceId: newcomer,
          conversationId: draft.conversationId,
          after: 0,
        }),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    });
    test("validates the encryption-time roster again before uploading", async () => {
      await db.insert(schema.GroupMember).values([
        { groupId: "group", userId: "alice" },
        { groupId: "group", userId: "bob" },
      ]);
      const draft = await prepare("group");
      const pending = await begin(draft.conversationId);
      await expect(
        validateDraft(db, "alice", draft.draftId),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      await sender.append({ ...pending.request, draftId: draft.draftId });
      expect(
        (await validateDraft(db, "alice", draft.draftId)).recipients,
      ).toEqual(["bob"]);
      await db
        .insert(schema.GroupMember)
        .values({ groupId: "group", userId: "mallory" });
      await expect(
        validateDraft(db, "alice", draft.draftId),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
      await db
        .delete(schema.GroupMember)
        .where(eq(schema.GroupMember.userId, "mallory"));
      await receiver.revoke({ deviceId: recipientDevice });
      await expect(
        validateDraft(db, "alice", draft.draftId),
      ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
    });
    test("retires a private KeyPackage only after its Welcome is durably acknowledged", async () => {
      const draft = await prepare();
      const pending = await begin(draft.conversationId);
      await sender.append({ ...pending.request, draftId: draft.draftId });
      const key = pending.operation.packages[0];
      if (!key) throw new Error("Missing fixture key");
      expect(
        await receiver.retainedKeys({ deviceId: recipientDevice }),
      ).toContain(key.keyPackageId);
      await receiver.acknowledgeWelcome({
        deviceId: recipientDevice,
        keyPackageId: key.keyPackageId,
      });
      expect(
        await receiver.retainedKeys({ deviceId: recipientDevice }),
      ).not.toContain(key.keyPackageId);
    });
    test("rejects already-read deliveries on every device belonging to the recipient", async () => {
      const draft = await prepare();
      const pending = await begin(draft.conversationId);
      await sender.append({ ...pending.request, draftId: draft.draftId });
      const otherDevice = crypto.randomUUID();
      await receiver.register({ deviceId: otherDevice, signatureKey });
      const deliveryId = crypto.randomUUID();
      await db.insert(schema.MessageDelivery).values({
        id: deliveryId,
        messageId: draft.draftId,
        recipientId: "bob",
      });
      expect(
        await receiver.delivery({ deviceId: recipientDevice, deliveryId }),
      ).toMatchObject({ kind: "mls", conversationId: draft.conversationId });
      await expect(
        sender.delivery({ deviceId: senderDevice, deliveryId }),
      ).rejects.toMatchObject({ code: "NOT_FOUND" });
      await db
        .update(schema.MessageDelivery)
        .set({ readAt: new Date() })
        .where(eq(schema.MessageDelivery.id, deliveryId));
      for (const deviceId of [recipientDevice, otherDevice]) {
        await expect(
          receiver.delivery({ deviceId, deliveryId }),
        ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
        expect(
          await receiver.retainedMessages({
            deviceId,
            conversationId: draft.conversationId,
          }),
        ).not.toContain(draft.draftId);
      }
    });
    test("replaceConversation retires one lost session, rebinds unpublished drafts, and preserves published ones", async () => {
      const initial = await prepare();
      // Revision-0 sessions have no private state yet and are not replaced.
      expect(
        await sender.replaceConversation({
          deviceId: senderDevice,
          conversationId: initial.conversationId,
        }),
      ).toEqual({ replaced: false, conversationId: initial.conversationId });

      const first = await begin(initial.conversationId);
      await sender.append({ ...first.request, draftId: initial.draftId });

      // A non-member user cannot replace the conversation.
      const outsiderDevice = crypto.randomUUID();
      await outsider.register({ deviceId: outsiderDevice, signatureKey });
      await expect(
        outsider.replaceConversation({
          deviceId: outsiderDevice,
          conversationId: initial.conversationId,
        }),
      ).rejects.toMatchObject({ code: "FORBIDDEN" });

      // An unpublished second draft starts bound to the established session.
      const unpublished = await prepare();
      expect(unpublished.conversationId).toBe(initial.conversationId);

      // Targeted replacement retires only this conversation and opens a new one.
      const replaced = await sender.replaceConversation({
        deviceId: senderDevice,
        conversationId: initial.conversationId,
      });
      expect(replaced.replaced).toBe(true);
      const replacementId = replaced.conversationId;
      if (!replacementId) throw new Error("Missing replacement conversation");
      expect(replacementId).not.toBe(initial.conversationId);

      // Calling replaceConversation again on the already-retired ID is idempotent.
      expect(
        await sender.replaceConversation({
          deviceId: senderDevice,
          conversationId: initial.conversationId,
        }),
      ).toEqual({ replaced: true, conversationId: replacementId });

      // Re-preparing the unpublished draft rebinds it to the replacement session.
      const rebound = await sender.prepare({
        deviceId: senderDevice,
        recipients: ["bob"],
        draftId: unpublished.draftId,
      });
      expect(rebound.conversations.map((c) => c.id)).toEqual([replacementId]);

      // The already-published draft stays bound to its original session.
      expect(
        await sender.prepare({
          deviceId: senderDevice,
          recipients: ["bob"],
          draftId: initial.draftId,
        }),
      ).toMatchObject({ conversations: [{ id: initial.conversationId }] });

      // New sends use the replacement session with replacesId pointing back.
      const [replacementRow] = await db
        .select()
        .from(schema.MlsConversation)
        .where(eq(schema.MlsConversation.id, replacementId));
      expect(replacementRow?.replacesId).toBe(initial.conversationId);
    });
    test("sync reports historyPruned when older events were pruned past a device's cursor", async () => {
      const first = await prepare();
      const op1 = await begin(first.conversationId);
      await sender.append({ ...op1.request, draftId: first.draftId });
      // Events 1 (commit) and 2 (application) exist; simulate pruning seq 2's predecessor after 90d.
      await db.delete(schema.MlsEvent).where(eq(schema.MlsEvent.sequence, 2));
      const second = await prepare();
      const op2 = await begin(second.conversationId, 2);
      await sender.append({ ...op2.request, draftId: second.draftId });
      // Now seq 1, 3, 4 exist while seq 2 is pruned: syncing from after=1 hits a gap.
      const gapped = await sender.sync({
        deviceId: senderDevice,
        conversationId: first.conversationId,
        after: 1,
      });
      expect(gapped.historyPruned).toBe(true);
      expect(gapped.events[0]?.sequence).toBe(3);

      const contiguous = await sender.sync({
        deviceId: senderDevice,
        conversationId: first.conversationId,
        after: 2,
      });
      expect(contiguous.historyPruned).toBe(false);
    });
  });
}
