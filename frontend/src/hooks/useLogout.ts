"use client";

import { useCallback } from "react";
import { useRouter } from "next/navigation";
import api from "../api";
import { endSession } from "../api/session";

/**
 * Signs out: revokes the session server-side (best effort), clears local
 * credentials and every cached server response, tells the other tabs to do the
 * same, then goes to /login.
 */
export function useLogout(): () => Promise<void> {
  const router = useRouter();

  return useCallback(async () => {
    try {
      await api.post("/auth/logout");
    } catch {
      // The token may already be expired; local state is cleared regardless.
    }
    endSession({ broadcast: true });
    router.push("/login");
  }, [router]);
}
