import { createSlice, type PayloadAction } from "@reduxjs/toolkit";
import type { UserTier } from "../types/user";
import { decodeJwtPayload, isJwtExpired } from "../lib/jwt";

interface AuthState {
  accessToken: string | null;
  /** The signed-in user's id (the access token's `sub`); used to detect a user switch. */
  userId: string | null;
  email: string | null;
  role: string | null;
  companyId: string | null;
  tier: UserTier | null;
  /**
   * False until the page-load session restore (refresh + company lookup) has settled.
   * Pages render before then; guards wait for it before deciding a visitor is anonymous.
   */
  sessionRestored: boolean;
}

const initialState: AuthState = {
  accessToken: null,
  userId: null,
  email: null,
  role: null,
  companyId: null,
  tier: null,
  sessionRestored: false,
};

const authSlice = createSlice({
  name: "auth",
  initialState,
  reducers: {
    setCredentials: (
      state,
      action: PayloadAction<{
        accessToken?: string | null;
        email?: string | null;
        role?: string | null;
        companyId?: string | null;
        tier?: UserTier | null;
      }>
    ) => {
      if (action.payload.accessToken !== undefined) {
        const token = action.payload.accessToken;
        // Discard already-expired tokens rather than storing them — prevents stale
        // tokens from being sent until the axios interceptor catches the 401.
        state.accessToken = token && !isJwtExpired(token) ? token : null;
        state.userId = state.accessToken
          ? (decodeJwtPayload(state.accessToken)?.sub ?? null)
          : null;
      }
      if (action.payload.email !== undefined) {
        state.email = action.payload.email;
      }
      if (action.payload.role !== undefined) {
        state.role = action.payload.role;
      }
      if (action.payload.companyId !== undefined) {
        state.companyId = action.payload.companyId;
      }
      if (action.payload.tier !== undefined) {
        state.tier = action.payload.tier;
      }
    },
    clearCredentials: (state) => {
      state.accessToken = null;
      state.userId = null;
      state.email = null;
      state.role = null;
      state.companyId = null;
      state.tier = null;
    },
    sessionRestoreSettled: (state) => {
      state.sessionRestored = true;
    },
  },
});

export const { setCredentials, clearCredentials, sessionRestoreSettled } =
  authSlice.actions;
export default authSlice.reducer;
