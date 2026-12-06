import { requireNativeModule, type EventSubscription } from "expo-modules-core";

/** The installed native build predates an operation the app needs. */
export class SendUpdateRequiredError extends Error {
  constructor() {
    super("Install the latest whisp update to retry this send.");
  }
}

interface NativeSend {
  configure(config: string | null): Promise<void>;
  enqueue(input: string): Promise<string>;
  list(): Promise<string>;
  resume(): Promise<void>;
  retry(id: string): Promise<void>;
  acknowledge(id: string): Promise<void>;
}
interface NativeSendModule extends Omit<NativeSend, "retry"> {
  retry?: NativeSend["retry"];
  statusEventsSupported?: boolean;
  addListener(
    event: "onSendStatusChanged",
    listener: () => void,
  ): EventSubscription;
}
let module: NativeSendModule | undefined;
function getModule(): NativeSendModule {
  module ??= requireNativeModule<NativeSendModule>("WhispSend");
  return module;
}
export const nativeSend = {
  configure: (config) => getModule().configure(config),
  enqueue: (input) => getModule().enqueue(input),
  list: () => getModule().list(),
  resume: () => getModule().resume(),
  retry: (id) => {
    const native = getModule();
    if (!native.retry) return Promise.reject(new SendUpdateRequiredError());
    return native.retry(id);
  },
  acknowledge: (id) => getModule().acknowledge(id),
  subscribe(listener: () => void): EventSubscription | undefined {
    const native = getModule();
    // OTA updates can run on binaries predating native status events.
    if (!native.statusEventsSupported) return undefined;
    return native.addListener("onSendStatusChanged", listener);
  },
} satisfies NativeSend & {
  subscribe(listener: () => void): EventSubscription | undefined;
};
