import { relations, sql } from "drizzle-orm";
import { index, sqliteTable } from "drizzle-orm/sqlite-core";

export const user = sqliteTable(
  "user",
  (t) => ({
    id: t.text().primaryKey(),
    name: t.text().notNull(),
    discordUsername: t.text(),
    email: t.text().notNull().unique(),
    emailVerified: t.integer({ mode: "boolean" }).notNull(),
    image: t.text(),
    discordBannerUrl: t.text(),
    discordAccentColor: t.integer(),
    discordAvatarDecorationUrl: t.text(),
    discordGuildTag: t.text(),
    discordGuildBadgeUrl: t.text(),
    discordNameplateUrl: t.text(),
    discordPublicFlags: t.integer(),
    discordProfileSyncedAt: t.integer({ mode: "timestamp" }),
    discordProfileRevision: t.text(),
    // Read with a whisp-owned user account, on its own schedule (services/discord-user-api).
    discordBadges: t
      .text({ mode: "json" })
      .$type<{ id: string; label: string; icon: string }[]>(),
    discordConnectedAccounts: t
      .text({ mode: "json" })
      .$type<{ type: string; id: string; name: string; verified: boolean }[]>(),
    discordPronouns: t.text(),
    discordThemePrimaryColor: t.integer(),
    discordThemeAccentColor: t.integer(),
    discordDetailsCheckedAt: t.integer({ mode: "timestamp" }),
    createdAt: t.integer({ mode: "timestamp" }).notNull(),
    updatedAt: t.integer({ mode: "timestamp" }).notNull(),
    // Notification preferences
    notifyOnMessages: t.integer({ mode: "boolean" }).notNull().default(true),
    notifyOnFriendActivity: t
      .integer({ mode: "boolean" })
      .notNull()
      .default(true),
  }),
  (t) => [
    // Friend search matches `lower(discordUsername) = lower(query)`.
    index("user_discordUsername_lower_idx").on(
      sql`lower(${t.discordUsername})`,
    ),
  ],
);

export const session = sqliteTable(
  "session",
  (t) => ({
    id: t.text().primaryKey(),
    expiresAt: t.integer({ mode: "timestamp" }).notNull(),
    token: t.text().notNull().unique(),
    createdAt: t.integer({ mode: "timestamp" }).notNull(),
    updatedAt: t.integer({ mode: "timestamp" }).notNull(),
    ipAddress: t.text(),
    userAgent: t.text(),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
  }),
  (table) => [index("session_userId_idx").on(table.userId)],
);

export const account = sqliteTable(
  "account",
  (t) => ({
    id: t.text().primaryKey(),
    accountId: t.text().notNull(),
    providerId: t.text().notNull(),
    userId: t
      .text()
      .notNull()
      .references(() => user.id, { onDelete: "cascade" }),
    accessToken: t.text(),
    refreshToken: t.text(),
    idToken: t.text(),
    accessTokenExpiresAt: t.integer({ mode: "timestamp" }),
    refreshTokenExpiresAt: t.integer({ mode: "timestamp" }),
    scope: t.text(),
    password: t.text(),
    createdAt: t.integer({ mode: "timestamp" }).notNull(),
    updatedAt: t.integer({ mode: "timestamp" }).notNull(),
  }),
  (table) => [
    index("account_userId_providerId_idx").on(table.userId, table.providerId),
  ],
);

export const verification = sqliteTable("verification", (t) => ({
  id: t.text().primaryKey(),
  identifier: t.text().notNull(),
  value: t.text().notNull(),
  expiresAt: t.integer({ mode: "timestamp" }).notNull(),
  createdAt: t.integer({ mode: "timestamp" }),
  updatedAt: t.integer({ mode: "timestamp" }),
}));

export const userRelations = relations(user, ({ many }) => ({
  sessions: many(session),
  accounts: many(account),
}));

export const sessionRelations = relations(session, ({ one }) => ({
  user: one(user, { fields: [session.userId], references: [user.id] }),
}));

export const accountRelations = relations(account, ({ one }) => ({
  user: one(user, { fields: [account.userId], references: [user.id] }),
}));
