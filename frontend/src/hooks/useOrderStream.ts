import { useEffect, useRef, useState, useCallback } from "react";
import { fetchEventSource } from "@microsoft/fetch-event-source";
import { useQueryClient } from "@tanstack/react-query";
import { useAppStore } from "../stores/hooks";
import Environment from "../configuration/Environment";
import { refreshSession } from "../api/session";
import type {
  DriverLocation,
  Order,
  SseStatusUpdateEvent,
} from "../types/order";

const TERMINAL_STATUSES = new Set([
  "DELIVERED",
  "CANCELLED",
  "REFUNDED",
  "FAILED",
]);

export function useOrderStream(orderId: string | undefined): {
  connected: boolean;
  driverLocation: DriverLocation | null;
} {
  const qc = useQueryClient();
  const store = useAppStore();
  const [connected, setConnected] = useState(false);
  const [driverLocation, setDriverLocation] = useState<DriverLocation | null>(
    null
  );
  const abortRef = useRef<AbortController | null>(null);
  // Prevents reopening after a terminal status is received.
  const terminatedRef = useRef(false);
  // One refresh per failed open; reset once a stream opens successfully.
  const refreshedRef = useRef(false);
  // The latest openStream while mounted; null after unmount so a late refresh can't reopen.
  const openStreamRef = useRef<(() => void) | null>(null);

  const openStream = useCallback(() => {
    if (!orderId || terminatedRef.current) return;

    abortRef.current?.abort();
    const ctrl = new AbortController();
    abortRef.current = ctrl;

    const token = store.getState().auth.accessToken;

    fetchEventSource(`${Environment.backend_url}/orders/${orderId}/stream`, {
      headers: { Authorization: `Bearer ${token}` },
      signal: ctrl.signal,
      onopen: async (res) => {
        if (res.ok) {
          refreshedRef.current = false;
          setConnected(true);
        } else if (res.status === 401 && !refreshedRef.current) {
          // Access token expired: refresh once (shared, single-use safe) and reopen.
          refreshedRef.current = true;
          ctrl.abort();
          refreshSession()
            .then(() => openStreamRef.current?.())
            .catch(() => {
              // Session is gone; RequireAuth sends the user to /login.
            });
        } else if (res.status === 401 || res.status === 403) {
          // Still unauthorized after a refresh, or forbidden — stop rather than loop.
          ctrl.abort();
        }
      },
      onmessage: (msg) => {
        if (msg.event === "heartbeat") return;

        if (msg.event === "snapshot") {
          try {
            const order: Order = JSON.parse(msg.data);
            qc.setQueryData(["order", orderId], order);
            if (TERMINAL_STATUSES.has(order.status)) {
              terminatedRef.current = true;
              ctrl.abort();
            }
          } catch {
            /* ignore */
          }
          return;
        }

        if (msg.event === "status_update") {
          try {
            const event: SseStatusUpdateEvent = JSON.parse(msg.data);
            qc.setQueryData(["order", orderId], (prev: Order | undefined) =>
              prev ? { ...prev, status: event.status } : prev
            );
            qc.invalidateQueries({ queryKey: ["order-history", orderId] });
            if (TERMINAL_STATUSES.has(event.status)) {
              terminatedRef.current = true;
              ctrl.abort();
            }
          } catch {
            /* ignore */
          }
          return;
        }

        if (msg.event === "delivery_slot") {
          // A vendor confirmed or rejected the requested slot — refetch the order so
          // the customer sees the new deliverySlotStatus, plus the history entry.
          qc.invalidateQueries({ queryKey: ["order", orderId] });
          qc.invalidateQueries({ queryKey: ["order-history", orderId] });
          return;
        }

        if (msg.event === "driver_checkpoint") {
          qc.invalidateQueries({ queryKey: ["order-history", orderId] });
          return;
        }

        if (msg.event === "tracking_checkpoint") {
          qc.invalidateQueries({ queryKey: ["tracking", orderId] });
          return;
        }

        if (msg.event === "location_update") {
          try {
            const event: SseStatusUpdateEvent = JSON.parse(msg.data);
            if (event.driverLat != null && event.driverLng != null) {
              setDriverLocation({
                driverId: event.driverId ?? event.orderId,
                lat: event.driverLat,
                lng: event.driverLng,
                timestamp: event.occurredAt,
              });
            }
          } catch {
            /* ignore */
          }
          return;
        }
      },
      onerror: (err) => {
        setConnected(false);
        // fetchEventSource passes the Response as the error when the server returns
        // a non-2xx status on open. Stop retrying on auth failures.
        if (
          err instanceof Response &&
          (err.status === 401 || err.status === 403)
        ) {
          ctrl.abort();
          return; // returning undefined would trigger a retry; void stops it
        }
        return undefined; // allow library to retry for transient errors
      },
      onclose: () => {
        setConnected(false);
      },
    });
  }, [orderId, qc, store]);

  useEffect(() => {
    if (!orderId) return;

    terminatedRef.current = false;
    openStreamRef.current = openStream;
    openStream();

    const handleVisibility = () => {
      if (document.hidden) {
        abortRef.current?.abort();
        setConnected(false);
      } else {
        openStream();
      }
    };

    document.addEventListener("visibilitychange", handleVisibility);

    return () => {
      openStreamRef.current = null;
      document.removeEventListener("visibilitychange", handleVisibility);
      abortRef.current?.abort();
      setConnected(false);
    };
  }, [orderId, openStream]);

  return { connected, driverLocation };
}
