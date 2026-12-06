import { describe, expect, test } from "bun:test";

import { MlsCiphersuite, type MlsSuiteDevice } from "./mls-ciphersuite";

const { classical, postQuantum } = MlsCiphersuite;

function message(...words: number[]) {
  const bytes = Buffer.alloc(words.length * 2 + 4, 7);
  words.forEach((word, index) => bytes.writeUInt16BE(word, index * 2));
  return bytes.toString("base64");
}

function device(
  deviceId: string,
  capability: "classical" | "pq" | "pq-without-keys",
): MlsSuiteDevice {
  return {
    deviceId,
    ciphersuites: capability === "classical" ? [1] : [1, 0x4f],
    postQuantumKey: capability === "pq",
  };
}

function members(...deviceIds: string[]) {
  return deviceIds.map((deviceId) => ({
    deviceId,
    userId: deviceId,
    signatureKey: "key",
  }));
}

describe("MLS header suites", () => {
  test("reads the suite from KeyPackage and Welcome headers only", () => {
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 1, 1))).toBe(classical);
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 1, 0x4f))).toBe(
      postQuantum,
    );
    // Unsupported suites, other wire formats, versions and short input.
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 1, 3))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(1, 3, 1, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(2, 5, 1, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 2, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage("AAEABQ==")).toBeUndefined();
    expect(MlsCiphersuite.ofWelcome(message(1, 3, 0x4f))).toBe(postQuantum);
    expect(MlsCiphersuite.ofWelcome(message(1, 3, 1))).toBe(classical);
    expect(MlsCiphersuite.ofWelcome(message(1, 5, 1, 1))).toBeUndefined();
  });

  test("capabilities only grow", () => {
    expect(MlsCiphersuite.union([1], [postQuantum])).toEqual([1, 0x4f]);
    expect(MlsCiphersuite.union([1, 0x4f], [classical])).toEqual([1, 0x4f]);
  });
});

describe("conversation suite selection", () => {
  const select = MlsCiphersuite.select;

  test("uses post-quantum only when every device can", () => {
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "pq")],
        senderDeviceId: "me",
      }),
    ).toEqual({ kind: "selected", ciphersuite: postQuantum, downgrade: null });
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "classical")],
        senderDeviceId: "me",
      }),
    ).toEqual({ kind: "selected", ciphersuite: classical, downgrade: null });
    // The sender's own Expo device keeps its conversations classical.
    expect(
      select({
        devices: [device("me", "classical"), device("peer", "pq")],
        senderDeviceId: "me",
      }),
    ).toMatchObject({ ciphersuite: classical });
  });

  test("a new scope waits for post-quantum keys instead of blocking", () => {
    expect(
      select({
        devices: [
          device("me", "pq-without-keys"),
          device("peer", "pq-without-keys"),
        ],
        senderDeviceId: "me",
      }),
    ).toMatchObject({ ciphersuite: classical });
  });

  test("a post-quantum replacement never falls back for missing keys", () => {
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "pq-without-keys")],
        senderDeviceId: "me",
        replacing: {
          id: "old",
          ciphersuite: postQuantum,
          members: members("peer"),
        },
      }),
    ).toEqual({ kind: "selected", ciphersuite: postQuantum, downgrade: null });
  });

  test("records a downgrade caused by a newly added classical device", () => {
    expect(
      select({
        devices: [
          device("me", "pq"),
          device("peer", "pq"),
          device("expo", "classical"),
        ],
        senderDeviceId: "me",
        replacing: {
          id: "old",
          ciphersuite: postQuantum,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({
      kind: "selected",
      ciphersuite: classical,
      downgrade: {
        previousConversationId: "old",
        previousCiphersuite: postQuantum,
        classicalDeviceIds: ["expo"],
      },
    });
  });

  test("refuses a downgrade blamed on a device that was in the PQ group", () => {
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "classical")],
        senderDeviceId: "me",
        replacing: {
          id: "old",
          ciphersuite: postQuantum,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({ kind: "refused", deviceIds: ["peer"] });
  });
});
