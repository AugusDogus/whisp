/* eslint-disable unicorn/no-array-sort -- Every sorted array is newly allocated. */
import { TRPCError } from "@trpc/server";

import { and, eq, exists, gt, inArray, isNull, or } from "@acme/db";
import {
  MlsConversation,
  MlsDevice,
  MlsDraft,
  MlsDraftConversation,
  MlsKeyPackage,
  type MlsCiphersuiteCode,
  type ReceiptPublicKey,
  type MlsDowngrade,
} from "@acme/db/schema";

import { ContentAccess } from "./content-access";
import {
  conversationUsers,
  directRecipient,
  mlsConflict,
  requireDevice,
  resolveRecipients,
  sharingForbidden,
  type MlsDatabase,
} from "./mls";
import {
  MlsCiphersuite,
  type MlsSuiteDevice,
  type MlsSuiteSelection,
} from "./mls-ciphersuite";
import { incompleteInvitations } from "./mls-invitations";
import {
  MLS_ONE_TIME_CLAIMS_PER_DAY,
  recentOneTimeClaims,
} from "./mls-operation";
import { receiptTargets } from "./receipt-copies";

type Conversation = typeof MlsConversation.$inferSelect;

/**
 * Current devices of `users` with their suites. A device that has never
 * published a KeyPackage is left out: it cannot join yet (readiness reports it
 * pending), and its suites are still the registration default, so counting it
 * would downgrade a post-quantum scope while a native device is between
 * `register` and its PQ publish. Once it publishes classical-only keys, it
 * still causes a recorded downgrade. The sending device is always counted, as
 * it creates groups without a KeyPackage.
 */
export async function suiteDevices(
  tx: MlsDatabase,
  users: string[],
  senderDeviceId: string,
) {
  const devices = await tx
    .select({
      deviceId: MlsDevice.id,
      userId: MlsDevice.userId,
      ciphersuites: MlsDevice.ciphersuites,
    })
    .from(MlsDevice)
    .where(
      and(
        inArray(MlsDevice.userId, users),
        isNull(MlsDevice.revokedAt),
        or(
          eq(MlsDevice.id, senderDeviceId),
          // Correlated, so only these users' KeyPackages are read.
          exists(
            tx
              .select({ id: MlsKeyPackage.id })
              .from(MlsKeyPackage)
              .where(eq(MlsKeyPackage.deviceId, MlsDevice.id)),
          ),
        ),
      ),
    );
  const byUser = new Map<string, MlsSuiteDevice[]>();
  for (const device of devices)
    byUser.set(device.userId, [
      ...(byUser.get(device.userId) ?? []),
      {
        deviceId: device.deviceId,
        ciphersuites: device.ciphersuites,
      },
    ]);
  return byUser;
}

export function directScope(senderId: string, recipientId: string) {
  return JSON.stringify(["direct", ...[senderId, recipientId].sort()]);
}

export function groupScope(groupId: string) {
  return JSON.stringify(["group", groupId]);
}

function retiredScope(scope: string, id: string) {
  return JSON.stringify(["retired", scope, id]);
}

/** Retiring a session frees its canonical scope, but preserves every old delivery. */
export function hasConversationScope(
  conversation: Conversation,
  scope: string,
) {
  return (
    conversation.scope === scope ||
    conversation.scope === retiredScope(scope, conversation.id)
  );
}

function canSend(conversation: Conversation, deviceId: string) {
  return (
    conversation.revision === 0 ||
    conversation.members.some((m) => m.deviceId === deviceId)
  );
}

/** Caller holds a database transaction across session selection and draft creation. */
export async function prepareMlsDraft(
  tx: MlsDatabase,
  me: string,
  input: {
    deviceId: string;
    draftId?: string;
    recipients?: string[];
    receiptKey?: ReceiptPublicKey;
    groupId?: string;
  },
) {
  // Independent checks share one pipeline instead of adding a round trip.
  const [device, access] = await Promise.all([
    requireDevice(tx, me, input.deviceId),
    ContentAccess.status(tx, me),
  ]);
  if (access.status !== "allowed") sharingForbidden();
  const recipients = await resolveRecipients(tx, me, input);
  const draftId = input.draftId ?? crypto.randomUUID();
  const [draft] = await tx
    .select()
    .from(MlsDraft)
    .where(eq(MlsDraft.id, draftId));
  if (
    draft &&
    (draft.senderId !== me ||
      draft.senderDeviceId !== input.deviceId ||
      draft.groupId !== (input.groupId ?? null) ||
      JSON.stringify([...draft.recipients].sort()) !==
        JSON.stringify([...recipients].sort()) ||
      draft.expiresAt <= new Date())
  )
    mlsConflict(
      "This send ID belongs to another or expired draft. Send the whisp again.",
      "expired",
    );

  const previous = draft?.conversationIds.length
    ? await tx
        .select()
        .from(MlsConversation)
        .where(inArray(MlsConversation.id, draft.conversationIds))
    : [];
  const published = draft
    ? await tx
        .select({ conversationId: MlsDraftConversation.conversationId })
        .from(MlsDraftConversation)
        .where(eq(MlsDraftConversation.draftId, draftId))
    : [];
  const scopes = input.groupId
    ? [
        {
          scope: groupScope(input.groupId),
          users: [me, ...recipients].sort(),
        },
      ]
    : recipients.map((recipient) => ({
        scope: directScope(me, recipient),
        users: [...new Set([me, recipient])].sort(),
      }));
  // Suite selection (docs/native/pq-mls.md). Capabilities are read once, and
  // only when a post-quantum suite is possible: classical-only senders such as
  // the Expo app keep their classical conversations without extra queries.
  let devicesByUser: Map<string, MlsSuiteDevice[]> | undefined;
  const senderModern = device.ciphersuites.some(
    (suite) => suite !== MlsCiphersuite.classical,
  );
  async function choose(
    users: string[],
    replacing: Conversation | undefined,
  ): Promise<Extract<MlsSuiteSelection, { kind: "selected" }>> {
    if (
      !senderModern &&
      (replacing === undefined ||
        replacing.ciphersuite === MlsCiphersuite.classical)
    )
      return {
        kind: "selected",
        ciphersuite: MlsCiphersuite.classical,
        downgrade: null,
      };
    devicesByUser ??= await suiteDevices(
      tx,
      [...new Set(scopes.flatMap((s) => s.users))],
      input.deviceId,
    );
    const known = devicesByUser;
    const selection = MlsCiphersuite.select({
      devices: users.flatMap((user) => known.get(user) ?? []),
      replacing,
    });
    if (selection.kind === "refused")
      mlsConflict(
        `${selection.deviceIds.length} device(s) that already used post-quantum encryption in this conversation now report classical encryption only, so whisp will not lower its protection. Nothing was sent. Remove and re-add the affected device, then retry.`,
      );
    return selection;
  }

  const sessions = await tx
    .select()
    .from(MlsConversation)
    .where(
      inArray(
        MlsConversation.scope,
        scopes.map((s) => s.scope),
      ),
    );
  // Keep sealed drafts on their original session. For new sends, replace
  // sessions a member could never join, just as for a new sending device.
  const incomplete = await incompleteInvitations(
    tx,
    [...sessions, ...previous].map((c) => c.id),
  );
  const conversationIds: string[] = [];
  const encryption: {
    conversationId: string;
    ciphersuite: MlsCiphersuiteCode;
    downgrade: MlsDowngrade | null;
  }[] = [];
  const retiring: Conversation[] = [];
  const creating: (typeof MlsConversation.$inferInsert)[] = [];
  const use = (conversation: Conversation) => {
    conversationIds.push(conversation.id);
    encryption.push({
      conversationId: conversation.id,
      ciphersuite: conversation.ciphersuite,
      downgrade: conversation.downgrade,
    });
  };
  for (const scope of scopes) {
    // Keep retries on their original session, including a published operation
    // whose response was lost. A paused, never-joined draft may move to recovery,
    // and a never-established session follows the current suite selection: a
    // native client refuses a classical group whose devices were all in PQ ones.
    const prior = previous.find((c) => hasConversationScope(c, scope.scope));
    if (
      prior &&
      (published.some((entry) => entry.conversationId === prior.id) ||
        (prior.scope === scope.scope &&
          !incomplete.has(prior.id) &&
          canSend(prior, input.deviceId) &&
          (prior.revision > 0 ||
            (await choose(scope.users, prior)).ciphersuite ===
              prior.ciphersuite)))
    ) {
      use(prior);
      continue;
    }
    const active = sessions.find((c) => c.scope === scope.scope);
    // A suite is fixed per group. An upgrade (every device PQ-capable) or a newly
    // added classical-only device replaces the session like a new device does.
    const selection = await choose(scope.users, active);
    if (
      active &&
      !incomplete.has(active.id) &&
      canSend(active, input.deviceId) &&
      selection.ciphersuite === active.ciphersuite
    ) {
      use(active);
      continue;
    }
    if (active) retiring.push(active);
    // The new device has no private group state or Welcome. Establish a new
    // session from registered public KeyPackages instead of requiring an old
    // device online. Old ciphertext and private state remain in the old session.
    const created = {
      id: crypto.randomUUID(),
      scope: scope.scope,
      users: scope.users,
      groupId: input.groupId,
      members: [],
      ciphersuite: selection.ciphersuite,
      replacesId: active?.id,
      downgrade: selection.downgrade,
    } satisfies typeof MlsConversation.$inferInsert;
    creating.push(created);
    conversationIds.push(created.id);
    encryption.push({
      conversationId: created.id,
      ciphersuite: created.ciphersuite,
      downgrade: created.downgrade,
    });
  }
  // Retired sessions free their canonical scope before the replacements take
  // it. Independent retirements share one pipeline; the new sessions are one
  // insert, so a fan-out send costs the same statements for any recipient count.
  await Promise.all(
    retiring.map((active) =>
      tx
        .update(MlsConversation)
        .set({ scope: retiredScope(active.scope, active.id) })
        .where(eq(MlsConversation.id, active.id)),
    ),
  );
  if (creating.length) await tx.insert(MlsConversation).values(creating);
  // Reserve the delivery IDs once, before signing. Retries keep their binding.
  const receiptIds = draft
    ? draft.receiptIds
    : input.receiptKey && !input.groupId
      ? recipients.map(() => crypto.randomUUID())
      : null;
  if (draft) {
    if (
      JSON.stringify(draft.conversationIds) !== JSON.stringify(conversationIds)
    )
      await tx
        .update(MlsDraft)
        .set({ conversationIds })
        .where(eq(MlsDraft.id, draftId));
  } else {
    await tx.insert(MlsDraft).values({
      id: draftId,
      senderId: me,
      senderDeviceId: input.deviceId,
      receiptIds,
      recipients,
      groupId: input.groupId,
      conversationIds,
      expiresAt: new Date(Date.now() + 86400_000),
    });
  }
  // `encryption` is separate so older clients keep parsing `conversations`.
  const conversations = await conversationReadiness(tx, me, {
    deviceId: input.deviceId,
    conversationIds,
    published: new Set(published.map((entry) => entry.conversationId)),
    group: Boolean(input.groupId),
  });
  return {
    draftId,
    conversations: conversations.map((c) =>
      receiptIds && c.recipientId
        ? { ...c, receiptId: receiptIds[recipients.indexOf(c.recipientId)] }
        : c,
    ),
    ...(receiptIds
      ? { receiptTargets: await receiptTargets(tx, [me, ...recipients]) }
      : {}),
    encryption,
  };
}

/** Key of one device's KeyPackages of one suite. */
function slot(deviceId: string, ciphersuite: MlsCiphersuiteCode) {
  return `${deviceId}:${ciphersuite}`;
}

/**
 * A direct conversation is ready when its descriptor is already published, or
 * when every user has an active device and every device that must join has an
 * unused KeyPackage of the conversation's suite. Clients send only to ready
 * conversations, so a friend who has not upgraded (or whose post-quantum keys
 * ran out) stays pending instead of pausing the whole send. Readiness is
 * advisory: begin still enforces it, and a lost race is retried.
 */
async function conversationReadiness(
  tx: MlsDatabase,
  me: string,
  input: {
    deviceId: string;
    conversationIds: string[];
    published: ReadonlySet<string>;
    group: boolean;
  },
) {
  if (input.group)
    return input.conversationIds.map((id) => ({
      id,
      recipientId: null,
      ready: true,
    }));
  const conversations = await tx
    .select()
    .from(MlsConversation)
    .where(inArray(MlsConversation.id, input.conversationIds));
  const users = [...new Set(conversations.flatMap((c) => c.users))];
  const devices = await tx
    .select({ id: MlsDevice.id, userId: MlsDevice.userId })
    .from(MlsDevice)
    .where(and(inArray(MlsDevice.userId, users), isNull(MlsDevice.revokedAt)));
  const joining = (conversation: Conversation) =>
    devices.filter(
      (device) =>
        conversation.users.includes(device.userId) &&
        device.id !== input.deviceId &&
        !conversation.members.some((m) => m.deviceId === device.id),
    );
  const needKeys = [
    ...new Set(conversations.flatMap((c) => joining(c).map((d) => d.id))),
  ];
  // Each joining device spends one KeyPackage per conversation, so a device
  // shared by several new conversations (for example, the sender's other
  // phone) is counted down. Keys are counted per suite: a PQ conversation can
  // only claim PQ keys. `begin` hands out at most MLS_ONE_TIME_CLAIMS_PER_DAY
  // one-time keys of a device to one user per day (across suites) and then
  // only its last-resort key, which never runs out.
  const oneTime = new Map<string, number>();
  const lastResort = new Set<string>();
  const budget = new Map<string, number>();
  if (needKeys.length) {
    const [rows, claims] = await Promise.all([
      tx
        .select({
          deviceId: MlsKeyPackage.deviceId,
          ciphersuite: MlsKeyPackage.ciphersuite,
          lastResort: MlsKeyPackage.lastResort,
        })
        .from(MlsKeyPackage)
        .where(
          and(
            inArray(MlsKeyPackage.deviceId, needKeys),
            isNull(MlsKeyPackage.operationId),
            gt(MlsKeyPackage.expiresAt, new Date()),
          ),
        ),
      recentOneTimeClaims(tx, me, needKeys),
    ]);
    for (const row of rows) {
      const key = slot(row.deviceId, row.ciphersuite);
      if (row.lastResort) lastResort.add(key);
      else oneTime.set(key, (oneTime.get(key) ?? 0) + 1);
    }
    for (const deviceId of needKeys)
      budget.set(
        deviceId,
        Math.max(0, MLS_ONE_TIME_CLAIMS_PER_DAY - (claims.get(deviceId) ?? 0)),
      );
  }
  /** One-time keys `begin` would still hand this user for the slot. */
  const claimable = (deviceId: string, ciphersuite: MlsCiphersuiteCode) =>
    Math.min(
      oneTime.get(slot(deviceId, ciphersuite)) ?? 0,
      budget.get(deviceId) ?? 0,
    );
  return input.conversationIds.map((id) => {
    const conversation = conversations.find((c) => c.id === id);
    if (!conversation)
      mlsConflict(
        "The encrypted conversation is unavailable. Refresh and retry.",
      );
    const recipientId = directRecipient(conversation.users, me);
    if (input.published.has(id)) return { id, recipientId, ready: true };
    const newcomers = joining(conversation);
    const ready =
      conversation.users.every((userId) =>
        devices.some((device) => device.userId === userId),
      ) &&
      newcomers.every(
        (device) =>
          lastResort.has(slot(device.id, conversation.ciphersuite)) ||
          claimable(device.id, conversation.ciphersuite) > 0,
      );
    if (ready)
      for (const device of newcomers) {
        // Like `begin`, spend a one-time key first, then the last-resort key.
        if (claimable(device.id, conversation.ciphersuite) === 0) continue;
        const key = slot(device.id, conversation.ciphersuite);
        oneTime.set(key, (oneTime.get(key) ?? 0) - 1);
        budget.set(device.id, (budget.get(device.id) ?? 0) - 1);
      }
    return { id, recipientId, ready };
  });
}

/**
 * Retires one active conversation whose local private state was lost on
 * `input.deviceId` and opens a fresh canonical session in its place, keeping
 * the device identity, unrelated conversations, and suite protections intact.
 */
export async function replaceMlsConversation(
  tx: MlsDatabase,
  me: string,
  input: { deviceId: string; conversationId: string },
) {
  await requireDevice(tx, me, input.deviceId);
  const [conversation] = await tx
    .select()
    .from(MlsConversation)
    .where(eq(MlsConversation.id, input.conversationId));
  if (
    !conversation ||
    !(await conversationUsers(tx, conversation)).includes(me)
  )
    throw new TRPCError({
      code: "FORBIDDEN",
      message: "You are not a member of this encrypted conversation.",
    });
  if (conversation.scope.startsWith('["retired",')) {
    const parsed: unknown = JSON.parse(conversation.scope);
    const canonical =
      Array.isArray(parsed) && typeof parsed[1] === "string" ? parsed[1] : null;
    if (!canonical)
      return { replaced: false, conversationId: null as string | null };
    const [active] = await tx
      .select({ id: MlsConversation.id })
      .from(MlsConversation)
      .where(eq(MlsConversation.scope, canonical));
    return {
      replaced: Boolean(active && active.id !== conversation.id),
      conversationId: active?.id ?? null,
    };
  }
  if (
    conversation.revision === 0 ||
    !conversation.members.some((member) => member.deviceId === input.deviceId)
  )
    return { replaced: false, conversationId: conversation.id };

  const users = await conversationUsers(tx, conversation);
  const devicesByUser = await suiteDevices(tx, users, input.deviceId);
  const selection = MlsCiphersuite.select({
    devices: users.flatMap((user) => devicesByUser.get(user) ?? []),
    replacing: conversation,
  });
  if (selection.kind === "refused")
    mlsConflict(
      `${selection.deviceIds.length} device(s) that already used post-quantum encryption in this conversation now report classical encryption only, so whisp will not lower its protection. Nothing was changed. Remove and re-add the affected device, then retry.`,
    );

  await tx
    .update(MlsConversation)
    .set({ scope: retiredScope(conversation.scope, conversation.id) })
    .where(eq(MlsConversation.id, conversation.id));
  const created = {
    id: crypto.randomUUID(),
    scope: conversation.scope,
    users,
    groupId: conversation.groupId,
    members: [],
    ciphersuite: selection.ciphersuite,
    replacesId: conversation.id,
    downgrade: selection.downgrade,
  } satisfies typeof MlsConversation.$inferInsert;
  await tx.insert(MlsConversation).values(created);
  return { replaced: true, conversationId: created.id };
}
