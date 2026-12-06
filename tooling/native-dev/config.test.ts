import { describe, expect, test } from "bun:test";

import { bindHostFor } from "./config";

describe("bind host", () => {
  test("stays on loopback while devices reach the stack through localhost", () => {
    expect(bindHostFor("localhost")).toBe("127.0.0.1");
    expect(bindHostFor("127.0.0.1")).toBe("127.0.0.1");
  });

  test("listens on every interface only for an explicit LAN host", () => {
    expect(bindHostFor("192.168.1.20")).toBe("0.0.0.0");
    expect(bindHostFor("my-mac.local")).toBe("0.0.0.0");
  });
});
