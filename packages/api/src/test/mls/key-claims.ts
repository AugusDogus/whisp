import { TRPCError } from "@trpc/server";
import { expect, test } from "bun:test";

import { eq } from "@acme/db";
import * as schema from "@acme/db/schema";

import { MlsFailure } from "../../services/mls-failure";
import { MLS_ONE_TIME_CLAIMS_PER_DAY } from "../../services/mls-operation";
import {
  db,
  sender,
  senderDevice,
  receiver,
  recipientDevice,
  keyPackage,
  prepare,
  begin,
  explainQueryPlan,
  metrics,
  signatureKey,
} from "./fixture";

const key = () => ({ id: crypto.randomUUID(), data: keyPackage() });

/**
 * Starts and abandons operations, as a peer draining keys would, optionally
 * cancelling each one the way a client discarding staged state does.
 */
async function claimRepeatedly(times: number, settle = false) {
  const { conversationId } = await prepare();
  const claimed = [];
  for (let attempt = 0; attempt < times; attempt++) {
    const { operation } = await begin(conversationId);
    const bob = operation.packages.find((p) => p.userId === "bob");
    if (!bob) throw new Error("Missing bob key");
    claimed.push(bob.keyPackageId);
    if (settle)
      await sender.settle({
        operationId: operation.operationId,
        deviceId: senderDevice,
      });
  }
  return claimed;
}

async function sourceOf(keyPackageId: string) {
  const [row] = await db
    .select({ sourceId: schema.MlsKeyPackage.sourceId })
    .from(schema.MlsKeyPackage)
    .where(eq(schema.MlsKeyPackage.id, keyPackageId));
  return row?.sourceId;
}

export function registerKeyClaimTests() {
  test("a peer that keeps beginning operations gets the last-resort key after its one-time quota", async () => {
    const lastResort = key();
    await receiver.publish({
      deviceId: recipientDevice,
      packages: [
        ...Array.from({ length: 16 }, key),
        { ...lastResort, lastResort: true },
      ],
    });
    // 4 one-time keys from the fixture plus 16 more.
    const published = 20;

    const claimed = await claimRepeatedly(MLS_ONE_TIME_CLAIMS_PER_DAY + 3);

    expect(
      await receiver.inventory({ deviceId: recipientDevice }),
    ).toHaveLength(published - MLS_ONE_TIME_CLAIMS_PER_DAY);
    for (const keyPackageId of claimed.slice(MLS_ONE_TIME_CLAIMS_PER_DAY))
      expect(await sourceOf(keyPackageId)).toBe(lastResort.id);
  });

  test("cancelling claimed operations does not refund the one-time quota", async () => {
    const lastResort = key();
    await receiver.publish({
      deviceId: recipientDevice,
      packages: [
        ...Array.from({ length: 16 }, key),
        { ...lastResort, lastResort: true },
      ],
    });

    const claimed = await claimRepeatedly(
      MLS_ONE_TIME_CLAIMS_PER_DAY + 3,
      true,
    );

    expect(
      await receiver.inventory({ deviceId: recipientDevice }),
    ).toHaveLength(20 - MLS_ONE_TIME_CLAIMS_PER_DAY);
    // Cancelled last-resort copies are pruned by the next claim; the newest
    // one remains.
    expect(await sourceOf(claimed.at(-1) ?? "")).toBe(lastResort.id);
  });

  test("over the quota, a device without a last-resort key needs an update instead of losing one-time keys", async () => {
    await receiver.publish({
      deviceId: recipientDevice,
      packages: Array.from({ length: 16 }, key),
    });
    await claimRepeatedly(MLS_ONE_TIME_CLAIMS_PER_DAY);
    const { conversationId } = await prepare();

    const error = await begin(conversationId).then(
      () => null,
      (rejection: unknown) => rejection,
    );
    if (!(error instanceof TRPCError)) throw new Error("Expected a TRPCError");
    expect(MlsFailure.reasonOf(error)).toBe("recipient_update_required");
    expect(
      await receiver.inventory({ deviceId: recipientDevice }),
    ).toHaveLength(20 - MLS_ONE_TIME_CLAIMS_PER_DAY);
  });

  test("over the quota, prepare reports a device without a last-resort key as not ready", async () => {
    await receiver.publish({
      deviceId: recipientDevice,
      packages: Array.from({ length: 16 }, key),
    });
    await claimRepeatedly(MLS_ONE_TIME_CLAIMS_PER_DAY);

    const { conversations } = await prepare();

    expect(conversations).toMatchObject([{ recipientId: "bob", ready: false }]);
  });

  test("under the quota, prepare counts only the remaining one-time claims", async () => {
    await receiver.publish({
      deviceId: recipientDevice,
      packages: Array.from({ length: 16 }, key),
    });
    await claimRepeatedly(MLS_ONE_TIME_CLAIMS_PER_DAY - 1);

    const { conversations } = await prepare();

    expect(conversations).toMatchObject([{ recipientId: "bob", ready: true }]);
  });

  test("begin claims keys for many joining devices with a fixed number of statements and one key each", async () => {
    // bob's fixture device has one-time keys; five more devices have only a
    // last-resort key, so both claim paths run in the same operation.
    const extra = Array.from({ length: 5 }, () => crypto.randomUUID());
    const lastResortKeys = new Map<string, string>();
    for (const deviceId of extra) {
      await receiver.register({ deviceId, signatureKey });
      const lastResort = key();
      lastResortKeys.set(deviceId, lastResort.id);
      await receiver.publish({
        deviceId,
        packages: [{ ...lastResort, lastResort: true }],
      });
    }
    const { conversationId } = await prepare();

    const before = metrics.queryCount;
    const { operation } = await begin(conversationId);
    const statements = metrics.queryCount - before;

    expect(operation.packages).toHaveLength(6);
    expect(new Set(operation.packages.map((p) => p.keyPackageId)).size).toBe(6);
    const fixtureKey = operation.packages.find(
      (p) => p.deviceId === recipientDevice,
    );
    expect(await sourceOf(fixtureKey?.keyPackageId ?? "")).toBeNull();
    for (const deviceId of extra) {
      const claimed = operation.packages.find((p) => p.deviceId === deviceId);
      expect(await sourceOf(claimed?.keyPackageId ?? "")).toBe(
        lastResortKeys.get(deviceId),
      );
    }
    // 22 statements with per-device claims; now independent of the roster.
    expect(statements).toBeLessThanOrEqual(9);
    expect(metrics.keyCleanup).not.toBe("");
    const details = await explainQueryPlan(metrics.keyCleanup);
    expect(details).not.toContain("SCAN mls_operation");
    expect(details).toContain("SEARCH mls_operation");
    expect(
      await receiver.inventory({ deviceId: recipientDevice }),
    ).toHaveLength(3);
  });
}
