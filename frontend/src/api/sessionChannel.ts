/**
 * Cross-tab session events over a BroadcastChannel. One channel instance per tab is
 * used for both sending and listening: a BroadcastChannel never delivers a message to
 * the instance that posted it, so a tab never reacts to its own events.
 *
 * Messages carry no tokens. A tab that hears `signed-in` restores the session from
 * the shared cookie itself.
 */
export type SessionMessage =
  | { type: "signed-out" }
  | { type: "signed-in"; userId: string };

const CHANNEL_NAME = "shopwave-auth";

let channel: BroadcastChannel | null | undefined;

function getChannel(): BroadcastChannel | null {
  if (channel === undefined) {
    channel =
      typeof BroadcastChannel !== "undefined"
        ? new BroadcastChannel(CHANNEL_NAME)
        : null;
  }
  return channel;
}

export function broadcastSession(message: SessionMessage): void {
  getChannel()?.postMessage(message);
}

function isSessionMessage(value: unknown): value is SessionMessage {
  if (!value || typeof value !== "object") return false;
  const m = value as { type?: unknown; userId?: unknown };
  return (
    m.type === "signed-out" ||
    (m.type === "signed-in" && typeof m.userId === "string")
  );
}

/** Subscribes to other tabs' session events. Returns an unsubscribe function. */
export function subscribeSession(
  handler: (message: SessionMessage) => void
): () => void {
  const ch = getChannel();
  if (!ch) return () => {};
  const listener = (event: MessageEvent) => {
    if (isSessionMessage(event.data)) handler(event.data);
  };
  ch.addEventListener("message", listener);
  return () => ch.removeEventListener("message", listener);
}

/** Test hook: forget the cached channel so a fresh one is created. */
export function resetSessionChannelForTests(): void {
  channel?.close();
  channel = undefined;
}
