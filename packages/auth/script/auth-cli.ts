/**
 * @fileoverview Better Auth CLI Configuration
 *
 * This file is used exclusively by the Better Auth CLI to generate database schemas.
 * DO NOT USE THIS FILE DIRECTLY IN YOUR APPLICATION.
 *
 * For actual authentication usage, import from "../src/index.ts" instead.
 */

import { drizzleAdapter } from "better-auth/adapters/drizzle";

import { db } from "@acme/db/client";

import { initAuth } from "../src/index";

export const auth = initAuth({
  enforceAccount: async () => {},
  database: drizzleAdapter(db, { provider: "sqlite" }),
  baseUrl: "http://localhost:3000",
  productionUrl: "http://localhost:3000",
  secret: "secret",
  proxySecret: "schema-generation-only-not-a-real-secret",
  discordClientId: "1234567890",
  discordClientSecret: "1234567890",
});
