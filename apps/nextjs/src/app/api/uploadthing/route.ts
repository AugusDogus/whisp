import { createRouteHandler } from "uploadthing/next";

import { reportResponse } from "~/lib/report-response";

import { uploadRouter } from "./core";

// Export routes for Next App Router
const handlers = createRouteHandler({
  router: uploadRouter,

  // Apply an (optional) custom config:
  // config: { ... },
});

export const GET = reportResponse("upload", handlers.GET);
export const POST = reportResponse("upload", handlers.POST);
