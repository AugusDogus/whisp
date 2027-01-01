import { TRPCError, type TRPCRouterRecord } from "@trpc/server";
import { z } from "zod/v4";

import { and, desc, eq, gt, inArray, isNotNull, isNull, or } from "@acme/db";
import {
  MlsDevice,
  MlsOperation,
  MlsWelcome,
  MlsKeyPackage,
} from "@acme/db/schema";

import { mlsConflict, requireDevice } from "../services/mls";
import { MlsCiphersuite } from "../services/mls-ciphersuite";
import {
  pqSignatureKey,
  registerMlsDevice,
  signatureKey,
} from "../services/mls-device";
import {
  receiptKey,
  pendingReceipts,
  shareReceipts,
  shareInput,
} from "../services/receipt-copies";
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
        pqSignatureKey: pqSignatureKey.optional(),
        receiptKey: receiptKey.optional(),
        name: z.string().trim().min(1).max(100).optional(),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      await ctx.db.transaction((tx) =>
        registerMlsDevice(tx, ctx.session.user.id, input),
      );
      return { ok: true };
    }),
  pendingReceipts: protectedProcedure
    .input(z.object({ deviceId: id }))
    .query(({ ctx, input }) =>
      pendingReceipts(ctx.db, ctx.session.user.id, input.deviceId),
    ),
  shareReceipts: protectedProcedure
    .input(shareInput)
    .mutation(({ ctx, input }) =>
      ctx.db.transaction((tx) => shareReceipts(tx, ctx.session.user.id, input)),
    ),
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
  // Suites this server stores and serves KeyPackages for. Native clients
  // publish post-quantum keys only when PQ is listed; a server without this
  // procedure (404) is classical-only, so rolling the API back is safe.
  capabilities: protectedProcedure.query(() => ({
    receiptSync: true,
    ciphersuites: [
      MlsCiphersuite.classical,
      MlsCiphersuite.postQuantum,
      MlsCiphersuite.cnsa,
    ],
  })),
  inventory: protectedProcedure
    // Each suite keeps its own inventory; older clients count classical keys.
    .input(
      z.object({
        deviceId: id,
        ciphersuite: MlsCiphersuite.schema.default(MlsCiphersuite.classical),
      }),
    )
    .query(async ({ ctx, input }) => {
      await requireDevice(ctx.db, ctx.session.user.id, input.deviceId);
      const packages = await ctx.db
        .select({ id: MlsKeyPackage.id })
        .from(MlsKeyPackage)
        .where(
          and(
            eq(MlsKeyPackage.deviceId, input.deviceId),
            eq(MlsKeyPackage.ciphersuite, input.ciphersuite),
            isNull(MlsKeyPackage.operationId),
            eq(MlsKeyPackage.lastResort, false),
            gt(MlsKeyPackage.expiresAt, new Date()),
          ),
        );
      return packages.map((p) => p.id);
    }),
  lastResortKey: protectedProcedure
    // One last-resort key per suite; older clients ask for the classical one.
    .input(
      z.object({
        deviceId: id,
        ciphersuite: MlsCiphersuite.schema.default(MlsCiphersuite.classical),
      }),
    )
    .query(async ({ ctx, input }) => {
      await requireDevice(ctx.db, ctx.session.user.id, input.deviceId);
      const [key] = await ctx.db
        .select({ id: MlsKeyPackage.id, expiresAt: MlsKeyPackage.expiresAt })
        .from(MlsKeyPackage)
        .where(
          and(
            eq(MlsKeyPackage.deviceId, input.deviceId),
            eq(MlsKeyPackage.ciphersuite, input.ciphersuite),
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
      const now = new Date();
      // Filter in SQL and avoid reading KeyPackage / Welcome wire payloads.
      const rows = await ctx.db
        .select({
          id: MlsKeyPackage.id,
          sourceId: MlsKeyPackage.sourceId,
        })
        .from(MlsKeyPackage)
        .leftJoin(MlsOperation, eq(MlsOperation.id, MlsKeyPackage.operationId))
        .leftJoin(MlsWelcome, eq(MlsWelcome.keyPackageId, MlsKeyPackage.id))
        .where(
          and(
            eq(MlsKeyPackage.deviceId, input.deviceId),
            or(
              and(
                isNotNull(MlsWelcome.keyPackageId),
                isNull(MlsWelcome.acknowledgedAt),
              ),
              and(
                isNull(MlsWelcome.keyPackageId),
                isNotNull(MlsOperation.id),
                isNull(MlsOperation.revision),
                gt(MlsOperation.expiresAt, now),
              ),
              and(
                isNull(MlsWelcome.keyPackageId),
                isNull(MlsOperation.id),
                gt(MlsKeyPackage.expiresAt, now),
              ),
            ),
          ),
        );
      // Claims of a last-resort key keep its shared private key file.
      return [...new Set(rows.map((key) => key.sourceId ?? key.id))];
    }),
  publish: protectedProcedure
    .input(
      z.object({
        deviceId: id,
        packages: z
          .array(
            z.object({
              id,
              data: bytes,
              // Older clients publish classical KeyPackages without a tag.
              ciphersuite: MlsCiphersuite.schema.default(
                MlsCiphersuite.classical,
              ),
              lastResort: z.boolean().optional(),
            }),
          )
          .min(1)
          .max(32)
          .refine(
            (packages) =>
              new Set(
                packages.filter((p) => p.lastResort).map((p) => p.ciphersuite),
              ).size === packages.filter((p) => p.lastResort).length,
            "Publish at most one last-resort key per ciphersuite at a time.",
          ),
      }),
    )
    .mutation(async ({ ctx, input }) => {
      for (const p of input.packages)
        if (MlsCiphersuite.ofKeyPackage(p.data) !== p.ciphersuite)
          throw new TRPCError({
            code: "BAD_REQUEST",
            message: `KeyPackage ${p.id} is not an MLS KeyPackage for ciphersuite ${p.ciphersuite}. Nothing was published; regenerate the KeyPackage and declare the suite it encodes.`,
          });
      await ctx.db.transaction(async (tx) => {
        const device = await requireDevice(
          tx,
          ctx.session.user.id,
          input.deviceId,
        );
        const available = await tx
          .select({ ciphersuite: MlsKeyPackage.ciphersuite })
          .from(MlsKeyPackage)
          .where(
            and(
              eq(MlsKeyPackage.deviceId, input.deviceId),
              isNull(MlsKeyPackage.operationId),
              gt(MlsKeyPackage.expiresAt, new Date()),
            ),
          );
        const suites = [...new Set(input.packages.map((p) => p.ciphersuite))];
        if (suites.includes(MlsCiphersuite.cnsa) && !device.pqSignatureKey)
          mlsConflict(
            "Register this device's ML-DSA-87 signing key before publishing CNSA 2.0 encryption keys.",
          );
        // Each suite has its own cap, so PQ keys never crowd out classical ones.
        if (
          suites.some(
            (suite) =>
              available.filter((p) => p.ciphersuite === suite).length +
                input.packages.filter((p) => p.ciphersuite === suite).length >
              64,
          )
        )
          mlsConflict("This device already has enough unused encryption keys.");
        const ciphersuites = MlsCiphersuite.union(device.ciphersuites, suites);
        if (ciphersuites.length !== device.ciphersuites.length)
          await tx
            .update(MlsDevice)
            .set({ ciphersuites })
            .where(eq(MlsDevice.id, device.id));
        const now = new Date();
        // A new last-resort key replaces the previous one of its suite; each
        // suite keeps its own. Pending claims of the old key keep its private
        // file until their Welcomes are retired.
        const lastResortSuites = input.packages
          .filter((p) => p.lastResort)
          .map((p) => p.ciphersuite);
        if (lastResortSuites.length)
          await tx
            .update(MlsKeyPackage)
            .set({ expiresAt: now })
            .where(
              and(
                eq(MlsKeyPackage.deviceId, input.deviceId),
                eq(MlsKeyPackage.lastResort, true),
                inArray(MlsKeyPackage.ciphersuite, lastResortSuites),
                gt(MlsKeyPackage.expiresAt, now),
              ),
            );
        await tx
          .insert(MlsKeyPackage)
          .values(
            input.packages.map((p) => ({
              id: p.id,
              data: p.data,
              ciphersuite: p.ciphersuite,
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
