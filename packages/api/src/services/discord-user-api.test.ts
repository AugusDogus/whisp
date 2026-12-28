import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";

import { DiscordUserApi } from "./discord-user-api";

const id = "80351110224678912";
const icon = "011940fd013da3f7fb926e4a1cd2e618";
const request = spyOn(globalThis, "fetch");
afterEach(() => request.mockReset());

async function respond(body: unknown, status = 200) {
  request.mockResolvedValueOnce(Response.json(body, { status }));
  return DiscordUserApi.getProfile("test-user-token", id);
}

describe("Discord user API", () => {
  test("reads badges, connected accounts, pronouns and colors as the user account", async () => {
    expect(
      await respond({
        user: { id, username: "nelly" },
        badges: [
          { id: "quest_completed", description: "Completed a Quest", icon },
        ],
        user_profile: { pronouns: " they/them ", theme_colors: [0, 0xff00ff] },
        connected_accounts: [
          {
            type: "github",
            id: "1",
            name: "nelly",
            verified: true,
            metadata: { created_at: "2015-01-01" },
          },
        ],
      }),
    ).toEqual({
      ok: true,
      value: {
        badges: [{ id: "quest_completed", label: "Completed a Quest", icon }],
        connectedAccounts: [
          { type: "github", id: "1", name: "nelly", verified: true },
        ],
        pronouns: "they/them",
        themeColors: { primary: 0, accent: 0xff00ff },
      },
    });
    const [url, init] = request.mock.calls[0] ?? [];
    expect(url).toBe(
      `https://discord.com/api/v9/users/${id}/profile?with_mutual_guilds=false`,
    );
    // User tokens are sent bare, without "Bot" or "Bearer".
    expect(new Headers(init?.headers).get("authorization")).toBe(
      "test-user-token",
    );
  });

  test("reads a private profile as having no details", async () => {
    expect(await respond({ user: { id } })).toEqual({
      ok: true,
      value: {
        badges: null,
        connectedAccounts: null,
        pronouns: null,
        themeColors: null,
      },
    });
  });

  test("tells people it cannot see apart from problems with its own account", async () => {
    for (const [status, code] of [
      [403, 50001],
      [404, 10013],
    ] as const) {
      expect(await respond({ message: "", code }, status)).toEqual({
        ok: false,
        error: { tag: "NotVisible" },
      });
    }
    for (const [status, code] of [
      [401, 0],
      [403, 40002],
      [429, 0],
    ] as const) {
      expect(await respond({ message: "", code }, status)).toEqual({
        ok: false,
        error: { tag: "HttpError", status },
      });
    }
  });

  test("rejects another person's profile, unsafe icons and failed requests", async () => {
    for (const body of [
      { user: { id: "123" } },
      { user: { id }, badges: [{ id: "a", description: "A", icon: "../a" }] },
    ]) {
      expect(await respond(body)).toEqual({
        ok: false,
        error: { tag: "UnexpectedResponse" },
      });
    }
    const cause = new Error("offline");
    request.mockRejectedValueOnce(cause);
    expect(await DiscordUserApi.getProfile("test-user-token", id)).toEqual({
      ok: false,
      error: { tag: "RequestFailed", cause },
    });
  });

  test("sends nothing while the account is paused or at its limit", async () => {
    const pause = mock(async () => {});
    const read = DiscordUserApi.limited("test-user-token", {
      enter: async () => false,
      pause,
    });
    expect(await read(id)).toEqual({ ok: false, error: { tag: "Skipped" } });
    expect(request).not.toHaveBeenCalled();
  });

  test.each([
    [429, 0, "12.5", 13],
    [429, 0, undefined, 3600],
    [401, 0, undefined, 86400],
    [403, 40002, undefined, 86400],
    [403, 50001, undefined, null],
    [500, 0, undefined, null],
  ])(
    "after HTTP %d with code %d and retry-after %s, pauses for %s seconds",
    async (status, code, retryAfter, seconds) => {
      const pause = mock(async (_seconds: number) => {});
      request.mockResolvedValueOnce(
        Response.json(
          { code },
          {
            status,
            headers: retryAfter ? { "retry-after": retryAfter } : {},
          },
        ),
      );
      const read = DiscordUserApi.limited("test-user-token", {
        enter: async () => true,
        pause,
      });
      expect((await read(id)).ok).toBe(false);
      expect(pause.mock.calls).toEqual(seconds === null ? [] : [[seconds]]);
    },
  );

  test("sends nothing when the shared limit cannot be read", async () => {
    const cause = new Error("redis unavailable");
    const read = DiscordUserApi.limited("test-user-token", {
      enter: async () => Promise.reject(cause),
      pause: async () => {},
    });
    expect(await read(id)).toEqual({
      ok: false,
      error: { tag: "RequestFailed", cause },
    });
    expect(request).not.toHaveBeenCalled();
  });
});
