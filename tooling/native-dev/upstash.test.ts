import { Ratelimit } from "@upstash/ratelimit";
import { Redis } from "@upstash/redis";
import { afterAll, describe, expect, test } from "bun:test";

import { upstashHandler } from "./upstash";

const token = "test-token";
const server = Bun.serve({
  hostname: "127.0.0.1",
  port: 0,
  fetch: upstashHandler(token),
});
const redis = new Redis({
  url: server.url.href,
  token,
  enableTelemetry: false,
});
afterAll(() => server.stop(true));

describe("upstash shim", () => {
  test("enforces the sliding window the API configures, per identifier", async () => {
    const limiter = new Ratelimit({
      redis,
      limiter: Ratelimit.slidingWindow(2, "10 s"),
      prefix: `test:${crypto.randomUUID()}`,
    });
    expect((await limiter.limit("a")).success).toBe(true);
    expect((await limiter.limit("a")).success).toBe(true);
    expect((await limiter.limit("a")).success).toBe(false);
    expect((await limiter.limit("b")).success).toBe(true);
  });

  test("round-trips strings through base64 response encoding", async () => {
    expect(await redis.set("key", "välue")).toBe("OK");
    expect(await redis.get<string>("key")).toBe("välue");
    expect(await redis.incr("counter")).toBe(1);
  });

  test("rejects a wrong token", async () => {
    const wrong = new Redis({
      url: server.url.href,
      token: "nope",
      enableTelemetry: false,
    });
    expect(wrong.get("key")).rejects.toThrow();
  });
});
