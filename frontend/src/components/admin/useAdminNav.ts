"use client";

import { useAppSelector } from "../../stores/hooks";
import { useCompanyCapabilities } from "../../hooks/useCompanyRole";
import {
  visibleAdminNav,
  type AdminAccess,
  type AdminNavGroup,
} from "./adminNav";

/**
 * The admin nav filtered for the signed-in user. `loading` is true while the
 * company capabilities are still being fetched, so callers can show
 * placeholders instead of a nav that grows after a moment.
 */
export function useAdminNav(): {
  groups: AdminNavGroup[];
  loading: boolean;
  access: AdminAccess;
} {
  const { accessToken, companyId, role } = useAppSelector(
    (state) => state.auth
  );
  const activeCompany = accessToken ? companyId : null;
  const { capabilities, isPending } = useCompanyCapabilities(activeCompany);
  const access: AdminAccess = { companyId: activeCompany, role, capabilities };
  const groups = visibleAdminNav(access);
  return { groups, loading: !!activeCompany && isPending, access };
}
