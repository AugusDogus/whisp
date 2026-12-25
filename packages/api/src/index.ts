import type { AppRouter } from "./root";

import { appRouter } from "./root";
import { createTRPCContext } from "./trpc";

export { appRouter, createTRPCContext };
export type { AppRouter };
export { createUploadRouter } from "./uploadthing/router";
