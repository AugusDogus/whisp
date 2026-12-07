/**
 * YOU PROBABLY DON'T NEED TO EDIT THIS FILE, UNLESS:
 * 1. You want to modify request context (see Part 1)
 * 2. You want to create a new middleware or type of procedure (see Part 3)
 *
 * tl;dr - this is where all the tRPC server stuff is created and plugged in.
 * The pieces you will need to use are documented accordingly near the end
 */
import { initTRPC, TRPCError } from "@trpc/server";
import { Ratelimit } from "@upstash/ratelimit";
import { Redis } from "@upstash/redis";
import superjson from "superjson";
import { z, ZodError } from "zod/v4";

import type { Auth } from "@acme/auth";
import { db } from "@acme/db/client";

import { apiEnv } from "./env";
import { ContentAccess } from "./services/content-access";
import { DatabaseFailure } from "./services/database-failure";
import { MlsFailure } from "./services/mls-failure";

const env = apiEnv();

const redis = new Redis({
  url: env.UPSTASH_REDIS_REST_URL,
  token: env.UPSTASH_REDIS_REST_TOKEN,
});

// Rate limiter for public procedures: 20 requests per 10 seconds (by IP)
const publicRateLimiter = new Ratelimit({
  redis,
  limiter: Ratelimit.slidingWindow(20, "10 s"),
  prefix: "ratelimit:public",
});

// Rate limiter for protected procedures: 60 requests per 10 seconds (by user ID)
const protectedRateLimiter = new Ratelimit({
  redis,
  limiter: Ratelimit.slidingWindow(60, "10 s"),
  prefix: "ratelimit:protected",
});

function getIp(headers: Headers): string | null {
  const forwardedFor = headers.get("x-forwarded-for");
  const realIp = headers.get("x-real-ip");

  if (forwardedFor) {
    return forwardedFor.split(",")[0]?.trim() ?? null;
  }

  if (realIp) {
    return realIp.trim();
  }

  return null;
}

/**
 * 1. CONTEXT
 *
 * This section defines the "contexts" that are available in the backend API.
 *
 * These allow you to access things when processing a request, like the database, the session, etc.
 *
 * This helper generates the "internals" for a tRPC context. The API handler and RSC clients each
 * wrap this and provides the required context.
 *
 * @see https://trpc.io/docs/server/context
 */

export const createTRPCContext = async (opts: {
  headers: Headers;
  auth: Auth;
  afterResponse?: (task: () => Promise<void>) => void;
}) => {
  const authApi = opts.auth.api;
  const session = await authApi.getSession({
    headers: opts.headers,
  });
  return {
    authApi,
    session,
    db,
    headers: opts.headers,
    ...(opts.afterResponse ? { afterResponse: opts.afterResponse } : {}),
  };
};
/**
 * 2. INITIALIZATION
 *
 * This is where the trpc api is initialized, connecting the context and
 * transformer
 */
const t = initTRPC.context<typeof createTRPCContext>().create({
  transformer: superjson,
  errorFormatter: ({ shape, error }) => ({
    ...shape,
    data: {
      ...shape.data,
      zodError:
        error.cause instanceof ZodError
          ? z.flattenError(error.cause as ZodError<Record<string, unknown>>)
          : null,
      reason: MlsFailure.reasonOf(error),
    },
  }),
});

/**
 * 3. ROUTER & PROCEDURE (THE IMPORTANT BIT)
 *
 * These are the pieces you use to build your tRPC API. You should import these
 * a lot in the /src/server/api/routers folder
 */

/**
 * This is how you create new routers and subrouters in your tRPC API
 * @see https://trpc.io/docs/router
 */
export const createTRPCRouter = t.router;

/**
 * Middleware for timing procedure execution and adding an articifial delay in development.
 * Every procedure starts with it, so it also turns transactions the database
 * aborted under load into retryable errors.
 *
 * You can remove this if you don't like it, but it can help catch unwanted waterfalls by simulating
 * network latency that would occur in production but not in local development.
 */
const timingMiddleware = t.middleware(async ({ next, path }) => {
  const start = Date.now();

  if (t._config.isDev) {
    // artificial delay in dev 100-500ms
    const waitMs = Math.floor(Math.random() * 400) + 100;
    await new Promise((resolve) => setTimeout(resolve, waitMs));
  }

  const result = await next();

  const end = Date.now();
  console.log(`[TRPC] ${path} took ${end - start}ms to execute`);

  return result.ok
    ? result
    : { ...result, error: DatabaseFailure.retryable(result.error) };
});

const publicRateLimitMiddleware = t.middleware(async ({ ctx, next }) => {
  const ip = getIp(ctx.headers) ?? "anonymous";

  const { success, reset } = await publicRateLimiter.limit(ip);

  if (!success) {
    const resetInSeconds = Math.ceil((reset - Date.now()) / 1000);
    throw new TRPCError({
      code: "TOO_MANY_REQUESTS",
      message: `Rate limit exceeded. Try again in ${resetInSeconds} seconds.`,
    });
  }

  return next();
});

const protectedRateLimitMiddleware = t.middleware(async ({ ctx, next }) => {
  const userId = ctx.session?.user.id;
  if (!userId) {
    const ip = getIp(ctx.headers) ?? "anonymous";
    const { success, reset } = await publicRateLimiter.limit(ip);

    if (!success) {
      const resetInSeconds = Math.ceil((reset - Date.now()) / 1000);
      throw new TRPCError({
        code: "TOO_MANY_REQUESTS",
        message: `Rate limit exceeded. Try again in ${resetInSeconds} seconds.`,
      });
    }

    return next();
  }

  const { success, reset } = await protectedRateLimiter.limit(userId);

  if (!success) {
    const resetInSeconds = Math.ceil((reset - Date.now()) / 1000);
    throw new TRPCError({
      code: "TOO_MANY_REQUESTS",
      message: `Rate limit exceeded. Try again in ${resetInSeconds} seconds.`,
    });
  }

  return next();
});

/**
 * Public procedure without rate limiting
 *
 * Use this for simple read operations that are safe to call during static
 * generation (e.g., fetching counts, public data). This procedure does NOT
 * have rate limiting, so only use it for endpoints that don't need protection.
 */
export const publicNoRateLimitProcedure = t.procedure.use(timingMiddleware);

/**
 * Public (unauthed) procedure
 *
 * This is the base piece you use to build new queries and mutations on your
 * tRPC API. It does not guarantee that a user querying is authorized, but you
 * can still access user session data if they are logged in
 */
export const publicProcedure = t.procedure
  .use(timingMiddleware)
  .use(publicRateLimitMiddleware);

/**
 * Protected (authenticated) procedure
 *
 * If you want a query or mutation to ONLY be accessible to logged in users, use this. It verifies
 * the session is valid and guarantees `ctx.session.user` is not null.
 *
 * @see https://trpc.io/docs/procedures
 */
export const protectedProcedure = t.procedure
  .use(timingMiddleware)
  .use(({ ctx, next }) => {
    if (!ctx.session?.user) {
      throw new TRPCError({ code: "UNAUTHORIZED" });
    }
    return next({
      ctx: {
        // infers the `session` as non-nullable
        session: { ...ctx.session, user: ctx.session.user },
        headers: ctx.headers,
      },
    });
  })
  .use(protectedRateLimitMiddleware);

// Reads, reporting, blocking, and account deletion remain available when sharing
// is restricted. Older clients cannot bypass acceptance or a suspension.
export const sharingProcedure = protectedProcedure.use(
  async ({ ctx, next }) => {
    const access = await ContentAccess.status(ctx.db, ctx.session.user.id);
    if (access.status !== "allowed") {
      throw new TRPCError({
        code: "FORBIDDEN",
        message:
          access.status === "acceptance_required"
            ? "Accept the current Terms of Service in Profile before sharing."
            : "Sharing is unavailable for this account. Contact augie@luebbers.email for help.",
      });
    }
    return next();
  },
);
