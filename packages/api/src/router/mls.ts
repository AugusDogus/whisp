import type { TRPCRouterRecord } from "@trpc/server";

import { z } from "zod/v4";

import { and, desc, eq, gt, isNull } from "@acme/db";
import {
  MlsDevice,
  MlsOperation,
  MlsWelcome,
  MlsKeyPackage,
} from "@acme/db/schema";

import { mlsConflict, requireDevice } from "../services/mls";
import { registerMlsDevice, signatureKey } from "../services/mls-device";
import { protectedProcedure } from "../trpc";
import { mlsApplicationsRouter } from "./mls-applications";
import { mlsConversationsRouter } from "./mls-conversations";

const id = z.uuid();
const bytes = z
  .string()
  .min(4)
  .max(128 * 1024)
  .regex(/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/);

export const mlsRouter = {
  register: protectedProcedure
    .input(
      z.object({
        deviceId: id,
        signatureKey,
        name: z.string().trim().min(1).max(100).optional(),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      await ctx.db.transaction((tx) =>
        registerMlsDevice(tx, ctx.session.user.id, input),
      );
      return { ok: true };
    }),
  devices: protectedProcedure.query(({ ctx }) =>
    ctx.db
      .select()
      .from(MlsDevice)
      .where(
        and(
          eq(MlsDevice.userId, ctx.session.user.id),
          isNull(MlsDevice.revokedAt),
        ),
      ),
  ),
  revoke: protectedProcedure
    .input(z.object({ deviceId: id }))
    .mutation(async ({ ctx, input }) => {
      await ctx.db
        .update(MlsDevice)
        .set({ revokedAt: new Date() })
        .where(
          and(
            eq(MlsDevice.id, input.deviceId),
            eq(MlsDevice.userId, ctx.session.user.id),
          ),
        );
      return { ok: true };
    }),
  inventory: protectedProcedure
    .input(z.object({ deviceId: id }))
    .query(async ({ ctx, input }) => {
      await requireDevice(ctx.db, ctx.session.user.id, input.deviceId);
      const packages = await ctx.db
        .select({ id: MlsKeyPackage.id })
        .from(MlsKeyPackage)
        .where(
          and(
            eq(MlsKeyPackage.deviceId, input.deviceId),
            isNull(MlsKeyPackage.operationId),
            eq(MlsKeyPackage.lastResort, false),
            gt(MlsKeyPackage.expiresAt, new Date()),
          ),
        );
      return packages.map((p) => p.id);
    }),
  lastResortKey: protectedProcedure
    .input(z.object({ deviceId: id }))
    .query(async ({ ctx, input }) => {
      await requireDevice(ctx.db, ctx.session.user.id, input.deviceId);
      const [key] = await ctx.db
        .select({ id: MlsKeyPackage.id, expiresAt: MlsKeyPackage.expiresAt })
        .from(MlsKeyPackage)
        .where(
          and(
            eq(MlsKeyPackage.deviceId, input.deviceId),
            eq(MlsKeyPackage.lastResort, true),
            gt(MlsKeyPackage.expiresAt, new Date()),
          ),
        )
        .orderBy(desc(MlsKeyPackage.expiresAt))
        .limit(1);
      return key ?? null;
    }),
  retainedKeys: protectedProcedure
    .input(z.object({ deviceId: id }))
    .query(async ({ ctx, input }) => {
      await requireDevice(ctx.db, ctx.session.user.id, input.deviceId);
      const rows = await ctx.db
        .select({
          key: MlsKeyPackage,
          operation: MlsOperation,
          welcome: MlsWelcome,
        })
        .from(MlsKeyPackage)
        .leftJoin(MlsOperation, eq(MlsOperation.id, MlsKeyPackage.operationId))
        .leftJoin(MlsWelcome, eq(MlsWelcome.keyPackageId, MlsKeyPackage.id))
        .where(eq(MlsKeyPackage.deviceId, input.deviceId));
      const now = new Date();
      return (
        rows
          .filter(({ key, operation, welcome }) =>
            welcome
              ? !welcome.acknowledgedAt
              : operation
                ? operation.revision === null && operation.expiresAt > now
                : key.expiresAt > now,
          )
          // Claims of a last-resort key keep its shared private key file.
          .map(({ key }) => key.sourceId ?? key.id)
          .filter((keyId, index, all) => all.indexOf(keyId) === index)
      );
    }),
  publish: protectedProcedure
    .input(
      z.object({
        deviceId: id,
        packages: z
          .array(
            z.object({ id, data: bytes, lastResort: z.boolean().optional() }),
          )
          .min(1)
          .max(32)
          .refine(
            (packages) => packages.filter((p) => p.lastResort).length <= 1,
            "Publish at most one last-resort key at a time.",
          ),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      await ctx.db.transaction(async (tx) => {
        await requireDevice(tx, ctx.session.user.id, input.deviceId);
        const available = await tx
          .select()
          .from(MlsKeyPackage)
          .where(
            and(
              eq(MlsKeyPackage.deviceId, input.deviceId),
              isNull(MlsKeyPackage.operationId),
              gt(MlsKeyPackage.expiresAt, new Date()),
            ),
          );
        if (available.length + input.packages.length > 64)
          mlsConflict("This device already has enough unused encryption keys.");
        const now = new Date();
        // A new last-resort key replaces the previous one. Pending claims of
        // the old key keep its private file until their Welcomes are retired.
        if (input.packages.some((p) => p.lastResort))
          await tx
            .update(MlsKeyPackage)
            .set({ expiresAt: now })
            .where(
              and(
                eq(MlsKeyPackage.deviceId, input.deviceId),
                eq(MlsKeyPackage.lastResort, true),
                gt(MlsKeyPackage.expiresAt, now),
              ),
            );
        await tx
          .insert(MlsKeyPackage)
          .values(
            input.packages.map((p) => ({
              id: p.id,
              data: p.data,
              lastResort: p.lastResort ?? false,
              deviceId: input.deviceId,
              expiresAt: new Date(now.getTime() + 30 * 86400_000),
            })),
          )
          .onConflictDoNothing();
      });
      return { ok: true };
    }),
  ...mlsConversationsRouter,
  ...mlsApplicationsRouter,
} satisfies TRPCRouterRecord;
