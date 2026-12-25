import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { AbuseReports } from "./abuse-reports";
import { Blocking } from "./blocking";
import { ContentAccess } from "./content-access";
import { FriendRequests } from "./friend-requests";
import { resolveRecipients } from "./mls";
import { Moderation } from "./moderation";
import { createSafetyTestDatabase } from "./safety-test-fixture";

const database = await createSafetyTestDatabase();

test("blocking is idempotent, removes pending contact, and works in both directions", async () => {
  await database
    .insert(schema.FriendRequest)
    .values({ fromUserId: "bob", toUserId: "alice", status: "pending" });
  await database
    .insert(schema.Message)
    .values({ id: "m", senderId: "bob", fileUrl: "https://example.com/m" });
  await database
    .insert(schema.MessageDelivery)
    .values({ id: "d", messageId: "m", recipientId: "alice" });
  for (let i = 0; i < 2; i++)
    expect(
      await database.transaction((tx) => Blocking.block(tx, "alice", "bob")),
    ).toEqual({ status: "blocked" });
  expect(await Blocking.canContact(database, "alice", "bob")).toBe(false);
  expect(await Blocking.canContact(database, "bob", "alice")).toBe(false);
  expect(await Blocking.canContact(database, "alice", "carol")).toBe(true);
  expect(await database.select().from(schema.FriendRequest)).toHaveLength(0);
  expect(await database.select().from(schema.MessageDelivery)).toHaveLength(0);
  await database.delete(schema.UserBlock);
  await expect(
    resolveRecipients(database, "alice", { recipients: ["bob"] }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
});

test("rejects self-blocking and missing accounts without writing", async () => {
  expect(await Blocking.block(database, "alice", "alice")).toEqual({
    status: "self",
  });
  expect(await Blocking.block(database, "alice", "missing")).toEqual({
    status: "missing",
  });
  expect(await database.select().from(schema.UserBlock)).toHaveLength(0);
});

test("an upload started before a block or suspension cannot deliver afterward", async () => {
  expect(
    await resolveRecipients(database, "alice", { recipients: ["bob", "bob"] }),
  ).toEqual(["bob"]);
  await database.insert(schema.AccountSuspension).values({ userId: "carol" });
  await expect(
    resolveRecipients(database, "alice", { recipients: ["carol"] }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
  await database.transaction((tx) => Blocking.block(tx, "bob", "alice"));
  await expect(
    resolveRecipients(database, "alice", { recipients: ["bob"] }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
});

test("shared groups exclude blocked recipients and require current membership", async () => {
  await database
    .insert(schema.Group)
    .values({ id: "g", name: "Friends", createdById: "alice" });
  await database
    .insert(schema.GroupMember)
    .values(
      ["alice", "bob", "carol"].map((userId) => ({ groupId: "g", userId })),
    );
  await database.transaction((tx) => Blocking.block(tx, "bob", "alice"));
  expect(await resolveRecipients(database, "alice", { groupId: "g" })).toEqual([
    "carol",
  ]);
  await database
    .delete(schema.GroupMember)
    .where(eq(schema.GroupMember.userId, "alice"));
  await expect(
    resolveRecipients(database, "alice", { groupId: "g" }),
  ).rejects.toMatchObject({ code: "PRECONDITION_FAILED" });
});

test("sharing requires current acceptance and stops on suspension or account deletion", async () => {
  await database
    .update(schema.ContentPolicyAcceptance)
    .set({ version: "old" })
    .where(eq(schema.ContentPolicyAcceptance.userId, "alice"));
  expect(await ContentAccess.status(database, "alice")).toEqual({
    status: "acceptance_required",
  });
  await database.insert(schema.AccountSuspension).values({ userId: "alice" });
  expect(await ContentAccess.status(database, "alice")).toEqual({
    status: "suspended",
  });
  expect(await ContentAccess.status(database, "missing")).toEqual({
    status: "unavailable",
  });
});

test("reports store account-level details, deduplicate pending reports, and reject invalid subjects", async () => {
  const input = {
    userId: "bob",
    reason: "spam",
    details: "Repeated unwanted requests",
    fileUrl: "https://example.com/private-photo",
  };
  const first = await database.transaction((tx) =>
    AbuseReports.submit(tx, "alice", input),
  );
  // A retry must not alert the operator a second time.
  expect(
    await database.transaction((tx) => AbuseReports.submit(tx, "alice", input)),
  ).toEqual({ status: "duplicate" });
  const reports = await database.select().from(schema.AbuseReport);
  expect(reports).toHaveLength(1);
  const [saved] = reports;
  if (!saved) throw new Error("Expected the report to be saved");
  expect(first).toEqual({ status: "submitted", reportId: saved.id });
  expect(reports[0]).toMatchObject({
    reporterId: "alice",
    reportedUserId: "bob",
    reason: "spam",
    status: "pending",
  });
  expect(JSON.stringify(reports)).not.toContain("private-photo");
  expect(
    await AbuseReports.submit(database, "alice", { ...input, userId: "alice" }),
  ).toEqual({ status: "self" });
  expect(
    await AbuseReports.submit(database, "alice", {
      ...input,
      userId: "missing",
    }),
  ).toEqual({ status: "missing" });
  expect(
    await AbuseReports.submit(database, "alice", {
      ...input,
      details: "x".repeat(2001),
    }),
  ).toEqual({ status: "invalid" });
});

test("report quota limits abuse without preventing retries of an existing report", async () => {
  for (let i = 0; i < 10; i++)
    await database.insert(schema.AbuseReport).values({
      reporterId: "alice",
      reportedUserId: "bob",
      reason: "spam",
      details: "",
      status: "dismissed",
    });
  expect(
    await AbuseReports.submit(database, "alice", {
      userId: "carol",
      reason: "spam",
    }),
  ).toEqual({ status: "rate_limited" });
});

test("a new safety concern is saved even when the same account has a pending report", async () => {
  for (const reason of ["spam", "child_safety"]) {
    expect(
      await database.transaction((tx) =>
        AbuseReports.submit(tx, "alice", { userId: "bob", reason }),
      ),
    ).toMatchObject({ status: "submitted" });
  }
  const reports = await database.select().from(schema.AbuseReport);
  expect(reports).toHaveLength(2);
  expect(new Set(reports.map((report) => report.reason))).toEqual(
    new Set(["child_safety", "spam"]),
  );
});

test("blocked requests cannot be sent, accepted, or used to recreate a friendship", async () => {
  await database.delete(schema.Friendship);
  const request = await database.transaction((tx) =>
    FriendRequests.send(tx, "bob", "alice"),
  );
  expect(request.status).toBe("requested");
  if (request.status !== "requested")
    throw new Error("Expected a pending request");
  expect(
    await database.transaction((tx) =>
      FriendRequests.accept(tx, "carol", request.requestId),
    ),
  ).toEqual({ status: "unavailable" });
  await database.transaction((tx) => Blocking.block(tx, "alice", "bob"));
  expect(
    await database.transaction((tx) => FriendRequests.send(tx, "bob", "alice")),
  ).toEqual({ status: "unavailable" });
  expect(
    await database.transaction((tx) => FriendRequests.send(tx, "alice", "bob")),
  ).toEqual({ status: "unavailable" });
  expect(
    await database.transaction((tx) =>
      FriendRequests.accept(tx, "alice", request.requestId),
    ),
  ).toEqual({ status: "unavailable" });
  expect(await database.select().from(schema.Friendship)).toHaveLength(0);
});

test("accepting one of two crossed requests leaves none that could restore a removed friendship", async () => {
  await database.delete(schema.Friendship);
  const send = (from: string, to: string) =>
    database.transaction((tx) => FriendRequests.send(tx, from, to));
  const request = await send("alice", "bob");
  await send("bob", "alice");
  await send("carol", "bob");
  if (request.status !== "requested")
    throw new Error("Expected a pending request");
  expect(
    await database.transaction((tx) =>
      FriendRequests.accept(tx, "bob", request.requestId),
    ),
  ).toEqual({ status: "accepted", senderId: "alice" });
  expect(await database.select().from(schema.Friendship)).toHaveLength(1);
  expect(await database.select().from(schema.FriendRequest)).toMatchObject([
    { fromUserId: "carol", toUserId: "bob" },
  ]);
});

test("moderation actions are atomic and stop sharing without disabling reports", async () => {
  await database.insert(schema.AbuseReport).values({
    id: "report",
    reporterId: "alice",
    reportedUserId: "bob",
    reason: "harassment",
    details: "",
  });
  expect(
    await Moderation.resolve(database, "report", {
      action: "suspend",
      expiresAt: new Date(Date.now() + 86400_000).toISOString(),
    }),
  ).toEqual({
    status: "resolved",
  });
  expect(await ContentAccess.status(database, "bob")).toEqual({
    status: "suspended",
  });
  expect(await FriendRequests.send(database, "bob", "carol")).toEqual({
    status: "unavailable",
  });
  expect(
    await AbuseReports.submit(database, "bob", {
      userId: "carol",
      reason: "spam",
    }),
  ).toMatchObject({ status: "submitted" });
  expect(
    await Moderation.resolve(database, "report", { action: "dismiss" }),
  ).toEqual({
    status: "already_reviewed",
  });
  expect(
    (
      await database
        .select()
        .from(schema.AbuseReport)
        .where(eq(schema.AbuseReport.id, "report"))
    )[0]?.status,
  ).toBe("actioned");
});
