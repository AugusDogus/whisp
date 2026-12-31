export type NativePlatform = "ios" | "android";

export type AppVersionStatus =
  | { kind: "supported" }
  | {
      kind: "update_required";
      minBuild: number;
      updateUrl: string;
      message: string;
    };

export type AppVersionPolicy = {
  minBuildIos: number;
  minBuildAndroid: number;
  iosUpdateUrl: string;
  androidUpdateUrl: string;
};

const DEFAULT_IOS_UPDATE_URL = "itms-beta://";
const DEFAULT_ANDROID_UPDATE_URL =
  "https://play.google.com/store/apps/details?id=whisp.chat";

const UPDATE_MESSAGE =
  "This version of whisp is no longer supported. Update whisp to keep sending and opening whisps.";

function parseNonNegativeInt(raw: string | undefined): number {
  if (!raw) return 0;
  const trimmed = raw.trim();
  if (!/^\d+$/.test(trimmed)) return 0;
  const parsed = Number.parseInt(trimmed, 10);
  return Number.isSafeInteger(parsed) && parsed >= 0 ? parsed : 0;
}

/**
 * Parses `"0.4.29 (1038)"` (the format both iOS and Android pass in `CoreConfig.appVersion`)
 * into its numeric build number, or `null` if missing/unparseable.
 */
function parseBuildFromVersionString(
  raw: string | null | undefined,
): number | null {
  if (!raw) return null;
  const match = /\((\d+)\)\s*$/.exec(raw.trim());
  if (!match?.[1]) return null;
  const parsed = Number.parseInt(match[1], 10);
  return Number.isSafeInteger(parsed) && parsed >= 0 ? parsed : null;
}

function parsePlatformFromHeaders(headers: Headers): NativePlatform | null {
  const source = headers.get("x-trpc-source")?.trim().toLowerCase();
  if (source === "native-ios") return "ios";
  if (source === "native-android") return "android";
  return null;
}

function readPolicy(env: NodeJS.ProcessEnv = process.env): AppVersionPolicy {
  return {
    minBuildIos: parseNonNegativeInt(env.MIN_SUPPORTED_BUILD_IOS),
    minBuildAndroid: parseNonNegativeInt(env.MIN_SUPPORTED_BUILD_ANDROID),
    iosUpdateUrl: env.IOS_UPDATE_URL?.trim() || DEFAULT_IOS_UPDATE_URL,
    androidUpdateUrl:
      env.ANDROID_UPDATE_URL?.trim() || DEFAULT_ANDROID_UPDATE_URL,
  };
}

/**
 * Server-driven minimum app build policy for native clients and push swaps.
 * When `MIN_SUPPORTED_BUILD_IOS` / `MIN_SUPPORTED_BUILD_ANDROID` are unset or
 * `0`, every build is supported.
 */
export const AppVersion = {
  parseBuild: parseBuildFromVersionString,

  fromHeaders(headers: Headers | undefined): {
    platform: NativePlatform | null;
    appVersion: string | null;
    appBuild: number | null;
  } {
    if (!headers) return { platform: null, appVersion: null, appBuild: null };
    const appVersion = headers.get("x-whisp-app-version")?.trim() || null;
    return {
      platform: parsePlatformFromHeaders(headers),
      appVersion: appVersion ? appVersion.slice(0, 64) : null,
      appBuild: parseBuildFromVersionString(appVersion),
    };
  },

  policy: readPolicy,

  check(
    input: { platform: NativePlatform; build: number | null },
    policy: AppVersionPolicy = readPolicy(),
  ): AppVersionStatus {
    const minBuild =
      input.platform === "ios" ? policy.minBuildIos : policy.minBuildAndroid;
    if (minBuild <= 0) return { kind: "supported" };
    if (input.build !== null && input.build >= minBuild)
      return { kind: "supported" };
    return {
      kind: "update_required",
      minBuild,
      updateUrl:
        input.platform === "ios"
          ? policy.iosUpdateUrl
          : policy.androidUpdateUrl,
      message: UPDATE_MESSAGE,
    };
  },

  checkHeaders(
    headers: Headers | undefined,
    policy: AppVersionPolicy = readPolicy(),
  ): AppVersionStatus {
    const parsed = AppVersion.fromHeaders(headers);
    if (!parsed.platform) return { kind: "supported" };
    return AppVersion.check(
      { platform: parsed.platform, build: parsed.appBuild },
      policy,
    );
  },

  isTokenOutdated(
    token: { platform: string; appBuild: number | null },
    policy: AppVersionPolicy = readPolicy(),
  ): boolean {
    if (token.platform !== "ios" && token.platform !== "android") return false;
    return (
      AppVersion.check(
        { platform: token.platform, build: token.appBuild },
        policy,
      ).kind === "update_required"
    );
  },
} as const;
