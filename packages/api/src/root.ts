import { appRouter as appVersionRouter } from "./router/app";
import { authRouter } from "./router/auth";
import { friendsRouter } from "./router/friends";
import { groupsRouter } from "./router/groups";
import { messagesRouter } from "./router/messages";
import { mlsRouter } from "./router/mls";
import { notificationsRouter } from "./router/notifications";
import { safetyRouter } from "./router/safety";
import { waitlistRouter } from "./router/waitlist";
import { createTRPCRouter } from "./trpc";

export const appRouter = createTRPCRouter({
  app: appVersionRouter,
  auth: authRouter,
  friends: friendsRouter,
  groups: groupsRouter,
  messages: messagesRouter,
  mls: mlsRouter,
  notifications: notificationsRouter,
  waitlist: waitlistRouter,
  safety: safetyRouter,
});

// export type definition of API
export type AppRouter = typeof appRouter;
