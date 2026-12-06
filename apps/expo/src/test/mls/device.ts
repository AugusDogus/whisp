import { TRPCClientError } from "@trpc/client";
import { expect, test } from "bun:test";
import { setTimeout as delay } from "node:timers/promises";
import { z } from "zod/v4";

import {
  state,
  files,
  signatureKey,
  withEncryptionDevice,
  prepareEncryptionDevice,
  resetEncryptionDevice,
  gate,
} from "./fixture";

const published = z.object({
  packages: z.array(
    z.object({ id: z.string(), lastResort: z.boolean().optional() }),
  ),
});
async function publishedKeys() {
  let packages: z.infer<typeof published>["packages"] = [];
  state.handlers["mls.publish"] = (input) => {
    packages = published.parse(input).packages;
    for (const key of packages)
      expect(
        [...files.keys()].some((path) =>
          path.endsWith(`/packages/${key.id}.age`),
        ),
      ).toBe(true);
    return { ok: true };
  };
  await prepareEncryptionDevice();
  return packages;
}

export function registerDeviceTests() {
  for (const [label, current] of [
    ["is missing", null],
    [
      "expires within a week",
      { id: crypto.randomUUID(), expiresAt: new Date(Date.now() + 86400_000) },
    ],
  ] as const) {
    test(`key maintenance publishes a last-resort key when the current one ${label}`, async () => {
      state.handlers["mls.lastResortKey"] = () => current;
      // One-time inventory is full, so only the last-resort key is published.
      expect(await publishedKeys()).toEqual([
        { id: expect.any(String), lastResort: true },
      ]);
    });
  }
  test("a new device publishes one-time and last-resort keys within the publish limit", async () => {
    state.handlers["mls.inventory"] = () => [];
    state.handlers["mls.lastResortKey"] = () => null;
    const keys = await publishedKeys();
    // The server accepts at most 32 keys per publish.
    expect(keys).toHaveLength(32);
    expect(keys.filter((key) => key.lastResort)).toHaveLength(1);
  });
  test("key maintenance keeps a fresh last-resort key", async () => {
    state.handlers["mls.inventory"] = () => [];
    const keys = await publishedKeys();
    expect(keys).toHaveLength(32);
    expect(keys.some((key) => key.lastResort)).toBe(false);
  });
  test("key maintenance publishes only one-time keys to servers without last-resort support", async () => {
    state.handlers["mls.inventory"] = () => [];
    state.handlers["mls.lastResortKey"] = () => {
      throw TRPCClientError.from({
        error: {
          code: -32004,
          message: 'No procedure found on path "mls.lastResortKey"',
          data: { code: "NOT_FOUND", httpStatus: 404 },
        },
      });
    };
    const keys = await publishedKeys();
    expect(keys).toHaveLength(32);
    expect(keys.some((key) => key.lastResort)).toBe(false);
  });
  test("device provisioning registers the phone model without personal device names", async () => {
    const registrations: unknown[] = [];
    state.handlers["mls.register"] = (input) => {
      registrations.push(input);
      return { ok: true };
    };
    await prepareEncryptionDevice();
    expect(registrations).toHaveLength(1);
    expect(registrations[0]).toMatchObject({
      name: "Pixel 8 Pro",
      signatureKey,
    });
  });
  for (const operation of [
    "mls.register",
    "mls.inventory",
    "mls.publish",
  ] as const) {
    test(`key maintenance releases the private-state lease during ${operation}`, async () => {
      const blocked = gate();
      const entered = gate();
      state.handlers["mls.inventory"] = () => [];
      state.handlers["mls.publish"] = () => ({ ok: true });
      const original = state.handlers[operation];
      state.handlers[operation] = async (input) => {
        entered.release();
        await blocked.promise;
        return original?.(input);
      };
      const preparing = prepareEncryptionDevice();
      expect(prepareEncryptionDevice()).toBe(preparing);
      await entered.promise;
      try {
        expect(
          await Promise.race([
            withEncryptionDevice(async () => "available"),
            delay(100).then(() => "blocked"),
          ]),
        ).toBe("available");
      } finally {
        blocked.release();
        await preparing;
      }
      expect(state.apiCalls.filter((path) => path === operation)).toHaveLength(
        1,
      );
    });
  }
  for (const change of ["account", "device"] as const) {
    test(`key maintenance does not publish after changing ${change}`, async () => {
      const device = await withEncryptionDevice(async (current) => current);
      const blocked = gate();
      const entered = gate();
      state.handlers["mls.inventory"] = async () => {
        entered.release();
        await blocked.promise;
        return [];
      };
      const preparing = prepareEncryptionDevice();
      await entered.promise;
      if (change === "account") state.userId = "bob";
      else
        files.set(
          `${device.root}device.json`,
          JSON.stringify({ deviceId: crypto.randomUUID() }),
        );
      blocked.release();
      await expect(preparing).rejects.toThrow(
        "account or encryption device changed",
      );
      expect(state.apiCalls).not.toContain("mls.publish");
    });
  }
  test("reset provisions a new device without reusing interrupted maintenance", async () => {
    const device = await withEncryptionDevice(async (current) => current);
    const entered = gate();
    const blocked = gate();
    let calls = 0;
    state.handlers["mls.inventory"] = async () => {
      if (++calls === 1) {
        entered.release();
        await blocked.promise;
      }
      return Array.from({ length: 32 }, () => crypto.randomUUID());
    };
    state.handlers["mls.revoke"] = () => ({ ok: true });
    const preparing = prepareEncryptionDevice();
    const failed = preparing.then(
      () => null,
      (error: unknown) => error,
    );
    await entered.promise;
    try {
      await resetEncryptionDevice();
      const current = await withEncryptionDevice(async (value) => value);
      expect(current.deviceId).not.toBe(device.deviceId);
      expect(calls).toBe(2);
    } finally {
      blocked.release();
      expect(await failed).toBeInstanceOf(Error);
    }
  });
}
