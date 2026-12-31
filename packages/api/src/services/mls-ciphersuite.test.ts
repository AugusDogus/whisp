import { describe, expect, test } from "bun:test";

import { MlsCiphersuite, type MlsSuiteDevice } from "./mls-ciphersuite";

const { classical, postQuantum, cnsa } = MlsCiphersuite;

function message(...words: number[]) {
  const bytes = Buffer.alloc(words.length * 2 + 4, 7);
  words.forEach((word, index) => bytes.writeUInt16BE(word, index * 2));
  return bytes.toString("base64");
}

function device(
  deviceId: string,
  capability: "classical" | "pq" | "cnsa",
): MlsSuiteDevice {
  return {
    deviceId,
    ciphersuites:
      capability === "classical"
        ? [1]
        : capability === "pq"
          ? [1, 0x4f]
          : [1, 0x4f, 0x906],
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
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 1, 0x906))).toBe(cnsa);
    // Unsupported suites, other wire formats, versions and short input.
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 1, 3))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(1, 3, 1, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(2, 5, 1, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage(message(1, 5, 2, 1))).toBeUndefined();
    expect(MlsCiphersuite.ofKeyPackage("AAEABQ==")).toBeUndefined();
    expect(MlsCiphersuite.ofWelcome(message(1, 3, 0x906))).toBe(cnsa);
    expect(MlsCiphersuite.ofWelcome(message(1, 3, 0x4f))).toBe(postQuantum);
    expect(MlsCiphersuite.ofWelcome(message(1, 3, 1))).toBe(classical);
    expect(MlsCiphersuite.ofWelcome(message(1, 5, 1, 1))).toBeUndefined();
  });

  test("capabilities only grow", () => {
    expect(MlsCiphersuite.union([1], [postQuantum])).toEqual([1, 0x4f]);
    expect(MlsCiphersuite.union([1, 0x4f], [classical])).toEqual([1, 0x4f]);
    expect(MlsCiphersuite.union([1, 0x4f], [cnsa])).toEqual([1, 0x4f, 0x906]);
  });
});

describe("conversation suite selection", () => {
  const select = MlsCiphersuite.select;

  test("uses post-quantum only when every device can", () => {
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "pq")],
      }),
    ).toEqual({ kind: "selected", ciphersuite: postQuantum, downgrade: null });
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "classical")],
      }),
    ).toEqual({ kind: "selected", ciphersuite: classical, downgrade: null });
    // The sender's own Expo device keeps its conversations classical.
    expect(
      select({
        devices: [device("me", "classical"), device("peer", "pq")],
      }),
    ).toMatchObject({ ciphersuite: classical });
  });

  test("a post-quantum replacement stays post-quantum", () => {
    expect(
      select({
        devices: [device("me", "pq"), device("peer", "pq")],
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
        replacing: {
          id: "old",
          ciphersuite: postQuantum,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({ kind: "refused", deviceIds: ["peer"] });
  });

  test("prefers CNSA 2.0 when every device supports it and guards against CNSA downgrades", () => {
    expect(
      select({
        devices: [device("me", "cnsa"), device("peer", "cnsa")],
      }),
    ).toEqual({ kind: "selected", ciphersuite: cnsa, downgrade: null });

    // Mixed CNSA + X-Wing picks X-Wing without breaking older native phones.
    expect(
      select({
        devices: [device("me", "cnsa"), device("peer", "pq")],
      }),
    ).toEqual({ kind: "selected", ciphersuite: postQuantum, downgrade: null });

    // A newly added X-Wing device lowers a CNSA group to X-Wing (still PQ, no classical downgrade).
    expect(
      select({
        devices: [
          device("me", "cnsa"),
          device("peer", "cnsa"),
          device("older", "pq"),
        ],
        replacing: {
          id: "old-cnsa",
          ciphersuite: cnsa,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({ kind: "selected", ciphersuite: postQuantum, downgrade: null });

    // A device already in the CNSA group cannot silently drop to X-Wing.
    expect(
      select({
        devices: [device("me", "cnsa"), device("peer", "pq")],
        replacing: {
          id: "old-cnsa",
          ciphersuite: cnsa,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({ kind: "refused", deviceIds: ["peer"] });

    // Dropping from CNSA to classical blames only the classical-only device.
    expect(
      select({
        devices: [
          device("me", "cnsa"),
          device("peer", "cnsa"),
          device("older", "pq"),
          device("expo", "classical"),
        ],
        replacing: {
          id: "old-cnsa",
          ciphersuite: cnsa,
          members: members("me", "peer"),
        },
      }),
    ).toEqual({
      kind: "selected",
      ciphersuite: classical,
      downgrade: {
        previousConversationId: "old-cnsa",
        previousCiphersuite: cnsa,
        classicalDeviceIds: ["expo"],
      },
    });
  });
});
