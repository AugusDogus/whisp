import type { NextRequest } from "next/server";
import { after } from "next/server";

import { fetchRequestHandler } from "@trpc/server/adapters/fetch";
import { getHTTPStatusCodeFromError } from "@trpc/server/http";

import { appRouter, createTRPCContext } from "@acme/api";
import { reportFailure } from "@acme/api/diagnostics";

import { auth } from "~/auth/server";

/**
 * Configure basic CORS headers
 * You should extend this to match your needs
 */
const setCorsHeaders = (res: Response) => {
  res.headers.set("Access-Control-Allow-Origin", "*");
  res.headers.set("Access-Control-Request-Method", "*");
  res.headers.set("Access-Control-Allow-Methods", "OPTIONS, GET, POST");
  res.headers.set("Access-Control-Allow-Headers", "*");
};

export const OPTIONS = () => {
  const response = new Response(null, {
    status: 204,
  });
  setCorsHeaders(response);
  return response;
};

const handler = async (req: NextRequest) => {
  const response = await fetchRequestHandler({
    endpoint: "/api/trpc",
    router: appRouter,
    req,
    createContext: () =>
      createTRPCContext({
        auth: auth,
        headers: req.headers,
        afterResponse: after,
      }),
    onError({ error, path }) {
      const status = getHTTPStatusCodeFromError(error);
      if (status < 500) return;
      const procedure =
        path && Object.hasOwn(appRouter._def.procedures, path)
          ? path
          : undefined;
      reportFailure("trpc", error.cause ?? error, { status, procedure });
      console.error("tRPC failed", procedure ?? "unknown", status);
    },
  });

  setCorsHeaders(response);
  return response;
};

export { handler as GET, handler as POST };
