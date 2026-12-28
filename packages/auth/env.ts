import { createEnv } from "@t3-oss/env-nextjs";
import { z } from "zod/v4";

export function authEnv() {
  return createEnv({
    server: {
      ABUSE_ENFORCEMENT_KEY: z.string().min(32).optional(),
      ABUSE_RETENTION_POLICY_VERSION: z.string().min(1).optional(),
      AUTH_DISCORD_ID: z.string().min(1),
      AUTH_DISCORD_SECRET: z.string().min(1),
      OAUTH_PROXY_SECRET: z.string().min(32),
      AUTH_SECRET:
        process.env.NODE_ENV === "production"
          ? z.string().min(1)
          : z.string().min(1).optional(),
      NODE_ENV: z.enum(["development", "production"]).optional(),
      DISCORD_BOT_TOKEN: z.string().min(1),
      DISCORD_USER_TOKEN: z.string().min(1).optional(),
    },
    experimental__runtimeEnv: {},
    skipValidation:
      !!process.env.CI || process.env.npm_lifecycle_event === "lint",
  });
}
