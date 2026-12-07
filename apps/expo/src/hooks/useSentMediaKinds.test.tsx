import { createElement } from "react";
import { act, create } from "react-test-renderer";
import type { ReactTestRenderer } from "react-test-renderer";

import { QueryClientProvider, useQuery } from "@tanstack/react-query";
import {
  persistQueryClientRestore,
  persistQueryClientSave,
} from "@tanstack/react-query-persist-client";
import { expect, test } from "bun:test";
import { setTimeout as delay } from "node:timers/promises";

import type { MediaKind } from "~/utils/media-kind";
import { whispMediaKindKey } from "~/utils/media-kind";
import type { ProfileCacheStorage } from "~/utils/profile-cache";
import {
  createProfileCache,
  createQueryClient,
  PROFILE_CACHE_MAX_AGE,
} from "~/utils/profile-cache";
import { SelfMessages } from "~/utils/self-messages";

import { useSentMediaKinds } from "./useSentMediaKinds";

const messageId = "shared-send";
const friends = SelfMessages.friends([], { id: "friend" }, [], true, false).map(
  (friend) => ({ ...friend, lastMessageId: messageId }),
);

test("a video sent two days ago is still known after a restart", async () => {
  let value: string | null = null;
  const storage: ProfileCacheStorage = {
    getItem: async () => value,
    setItem: (_key, saved) => {
      value = saved;
    },
    removeItem: () => {
      value = null;
    },
  };
  const saved = createQueryClient();
  const restored = createQueryClient();
  const original = createProfileCache("account-a", storage);
  const unmountSave = original.mount();
  let renderer: ReactTestRenderer | undefined;
  let kinds: ReadonlyMap<string, MediaKind> = new Map();
  function Harness() {
    kinds = useSentMediaKinds(friends);
    return null;
  }
  try {
    saved.setQueryData(whispMediaKindKey(messageId), "video", {
      updatedAt: Date.now() - 2 * PROFILE_CACHE_MAX_AGE,
    });
    await persistQueryClientSave({ queryClient: saved, ...original.options });
    unmountSave();
    const reopened = createProfileCache("account-a", storage);
    const unmountRestore = reopened.mount();
    await persistQueryClientRestore({
      queryClient: restored,
      ...reopened.options,
    });
    unmountRestore();
    // Nothing observes the entry until the friends list mounts.
    await delay(20);
    await act(async () => {
      renderer = create(
        createElement(
          QueryClientProvider,
          { client: restored },
          createElement(Harness),
        ),
      );
    });
    expect(kinds.get(messageId)).toBe("video");
  } finally {
    await act(async () => renderer?.unmount());
    saved.clear();
    restored.clear();
  }
});

test("observing a sent type never replaces the inbox query function for the same message", async () => {
  const client = createQueryClient();
  let renderer: ReactTestRenderer | undefined;
  let fetches = 0;
  let kinds: ReadonlyMap<string, MediaKind> = new Map();
  function Harness() {
    useQuery({
      queryKey: whispMediaKindKey(messageId),
      queryFn: async () => {
        fetches++;
        return "photo";
      },
    });
    kinds = useSentMediaKinds(friends);
    return null;
  }
  try {
    await act(async () => {
      renderer = create(
        createElement(QueryClientProvider, { client }, createElement(Harness)),
      );
    });
    await act(async () => {
      await client.invalidateQueries(
        { queryKey: whispMediaKindKey(messageId) },
        { throwOnError: true },
      );
    });
    await act(async () => {
      await delay(0);
    });
    expect(fetches).toBe(2);
    expect(kinds.get(messageId)).toBe("photo");
  } finally {
    await act(async () => renderer?.unmount());
    client.clear();
  }
});
