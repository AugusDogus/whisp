import { describe, expect, test } from "bun:test";
import { createHmac } from "node:crypto";

import { parsePlan, signSessionToken } from "./seed";

describe("seed plan", () => {
  test("defaults to alice and bob as friends with the policy accepted", () => {
    expect(parsePlan([])).toEqual({
      names: ["alice", "bob"],
      friends: [["alice", "bob"]],
      acceptPolicy: true,
    });
  });

  test("--count makes everyone friends unless told otherwise", () => {
    expect(parsePlan(["--count", "3"]).friends).toEqual([
      ["user1", "user2"],
      ["user1", "user3"],
      ["user2", "user3"],
    ]);
    expect(parsePlan(["--count", "3", "--no-friends", "--no-policy"])).toEqual({
      names: ["user1", "user2", "user3"],
      friends: [],
      acceptPolicy: false,
    });
  });

  test("--friends accepts only pairs of seeded names", () => {
    expect(parsePlan(["--users", "a,b,c", "--friends", "a:c"]).friends).toEqual(
      [["a", "c"]],
    );
    expect(() => parsePlan(["--users", "a,b", "--friends", "a:z"])).toThrow(
      "not in --users",
    );
    expect(() => parsePlan(["--users", "a,b", "--friends", "a:a"])).toThrow();
    expect(() => parsePlan(["--bogus"])).toThrow("Unknown seed option");
  });
});

test("session tokens are signed like Better Auth's signed cookie", () => {
  const signature = createHmac("sha256", "secret")
    .update("token")
    .digest("base64");
  expect(signSessionToken("token", "secret")).toBe(`token.${signature}`);
});
