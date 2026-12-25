import { createRouteHandler } from "uploadthing/next";

import { reportResponse } from "~/lib/report-response";

import { uploadRouter } from "./core";

const handlers = createRouteHandler({
  router: uploadRouter,
});

export const GET = reportResponse("upload", handlers.GET);
export const POST = reportResponse("upload", handlers.POST);
