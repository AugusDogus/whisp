import { describe, expect, test } from "bun:test";

import { AppVersion, type AppVersionPolicy } from "./app-version";

const policy: AppVersionPolicy = {
  minBuildIos: 1040,
  minBuildAndroid: 1042,
  iosUpdateUrl: "itms-beta://",
  androidUpdateUrl: "https://play.google.com/store/apps/details?id=whisp.chat",
};

describe("AppVersion", () => {
  test("parses numeric build from CoreConfig appVersion format", () => {
    expect(AppVersion.parseBuild("0.4.29 (1038)")).toBe(1038);
    expect(AppVersion.parseBuild("1.0.0 (1)")).toBe(1);
    expect(AppVersion.parseBuild("0.4.29")).toBeNull();
    expect(AppVersion.parseBuild(undefined)).toBeNull();
  });

  test("allows every build when minimum is 0", () => {
    const open = { ...policy, minBuildIos: 0, minBuildAndroid: 0 };
    expect(AppVersion.check({ platform: "ios", build: null }, open)).toEqual({
      kind: "supported",
    });
    expect(AppVersion.check({ platform: "android", build: 1 }, open)).toEqual({
      kind: "supported",
    });
  });

  test("requires update for builds below minimum or missing build", () => {
    expect(AppVersion.check({ platform: "ios", build: 1040 }, policy)).toEqual({
      kind: "supported",
    });
    expect(AppVersion.check({ platform: "ios", build: 1039 }, policy)).toEqual({
      kind: "update_required",
      minBuild: 1040,
      updateUrl: "itms-beta://",
      message: expect.stringContaining("Update whisp"),
    });
    expect(
      AppVersion.check({ platform: "android", build: null }, policy),
    ).toEqual({
      kind: "update_required",
      minBuild: 1042,
      updateUrl: "https://play.google.com/store/apps/details?id=whisp.chat",
      message: expect.stringContaining("Update whisp"),
    });
  });

  test("checks headers only for native mobile clients", () => {
    const webHeaders = new Headers({ "x-trpc-source": "nextjs-react" });
    expect(AppVersion.checkHeaders(webHeaders, policy)).toEqual({
      kind: "supported",
    });

    const oldIos = new Headers({
      "x-trpc-source": "native-ios",
      "x-whisp-app-version": "0.4.25 (1035)",
    });
    expect(AppVersion.checkHeaders(oldIos, policy)).toMatchObject({
      kind: "update_required",
      minBuild: 1040,
    });

    const currentAndroid = new Headers({
      "x-trpc-source": "native-android",
      "x-whisp-app-version": "0.4.29 (1042)",
    });
    expect(AppVersion.checkHeaders(currentAndroid, policy)).toEqual({
      kind: "supported",
    });
  });

  test("flags outdated push tokens by platform", () => {
    expect(
      AppVersion.isTokenOutdated({ platform: "ios", appBuild: 1035 }, policy),
    ).toBe(true);
    expect(
      AppVersion.isTokenOutdated({ platform: "ios", appBuild: null }, policy),
    ).toBe(true);
    expect(
      AppVersion.isTokenOutdated({ platform: "ios", appBuild: 1040 }, policy),
    ).toBe(false);
    expect(
      AppVersion.isTokenOutdated({ platform: "web", appBuild: null }, policy),
    ).toBe(false);
  });
});
