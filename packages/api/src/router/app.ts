import type { TRPCRouterRecord } from "@trpc/server";

import { z } from "zod/v4";

import { AppVersion } from "../services/app-version";
import { publicProcedure } from "../trpc";

export const appRouter = {
  /**
   * Reports whether this native build is still supported or must update.
   * Public so signed-out and blocked clients can always check after updating.
   */
  status: publicProcedure
    .input(
      z
        .object({
          platform: z.enum(["ios", "android"]),
          build: z.number().int().nonnegative().optional(),
        })
        .optional(),
    )
    .query(({ ctx, input }) => {
      const fromHeaders = AppVersion.fromHeaders(ctx.headers);
      const platform = input?.platform ?? fromHeaders.platform;
      if (!platform) return { status: "supported" as const };
      const build = input?.build ?? fromHeaders.appBuild;
      const result = AppVersion.check({ platform, build });
      if (result.kind === "supported") return { status: "supported" as const };
      return {
        status: "update_required" as const,
        minBuild: result.minBuild,
        updateUrl: result.updateUrl,
        message: result.message,
      };
    }),
} satisfies TRPCRouterRecord;
