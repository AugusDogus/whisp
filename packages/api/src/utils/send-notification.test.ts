import { expect, spyOn, test } from "bun:test";

import { sendPushNotification } from "./send-notification";

test("only an unregistered device retires a push token", async () => {
  const send = () =>
    sendPushNotification({ to: "test", title: "test", body: "test" });
  const mock = spyOn(globalThis, "fetch");
  try {
    for (const error of [
      "InvalidCredentials",
      "MessageTooBig",
      "DeviceNotRegistered",
    ]) {
      mock.mockResolvedValueOnce(
        Response.json({ data: [{ status: "error", details: { error } }] }),
      );
      const result = await send();
      expect(result.success).toBe(false);
      expect(Boolean(result.isInvalidToken)).toBe(
        error === "DeviceNotRegistered",
      );
    }
    mock.mockResolvedValueOnce(
      Response.json({ data: [{ status: "ok" }] }, { status: 503 }),
    );
    expect((await send()).success).toBe(false);
    mock.mockResolvedValueOnce(Response.json({ data: [] }));
    expect((await send()).success).toBe(false);
    mock.mockResolvedValueOnce(Response.json({ data: { status: "ok" } }));
    expect((await send()).success).toBe(true);
  } finally {
    mock.mockRestore();
  }
});
