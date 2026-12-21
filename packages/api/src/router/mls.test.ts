// One database and router lifecycle, with scenarios grouped by protocol domain.
import { describe } from "bun:test";

import { registerApplicationTests } from "../test/mls/applications";
import { registerCiphersuiteTests } from "../test/mls/ciphersuites";
import { registerConversationTests } from "../test/mls/conversations";
import { registerDeviceTests } from "../test/mls/devices";
import { registerDraftTests } from "../test/mls/drafts";
import { registerFailureReasonTests } from "../test/mls/failures";
import { registerHistoryTests } from "../test/mls/history";
import { registerKeyClaimTests } from "../test/mls/key-claims";
import { registerLastResortTests } from "../test/mls/last-resort";
import { registerPartialDeliveryTests } from "../test/mls/partial";
import { registerReshareTests } from "../test/mls/reshares";
import { registerSharingTests } from "../test/mls/sharing";

describe("devices", registerDeviceTests);
describe("conversations", registerConversationTests);
describe("drafts", registerDraftTests);
describe("applications", registerApplicationTests);
describe("sharing", registerSharingTests);
describe("partial delivery", registerPartialDeliveryTests);
describe("last-resort keys", registerLastResortTests);
describe("key claims", registerKeyClaimTests);
describe("failure reasons", registerFailureReasonTests);
describe("ciphersuites", registerCiphersuiteTests);
describe("reshares", registerReshareTests);
describe("History", registerHistoryTests);
