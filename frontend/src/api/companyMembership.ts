import axios from "axios";
import Environment from "../configuration/Environment";
import { envelopeData } from "./envelope";

/**
 * The signed-in user's company id, or null when they belong to none. Uses raw axios
 * on purpose: a 401/403/404 here means "no company", not an expired token, so it must
 * not go through the shared client's refresh-and-retry interceptor.
 */
export async function loadCompanyId(
  accessToken: string
): Promise<string | null> {
  try {
    const resp = await axios.get(`${Environment.backend_url}/companies/mine`, {
      headers: { Authorization: `Bearer ${accessToken}` },
      withCredentials: true,
    });
    return envelopeData<{ id?: string } | null>(resp.data)?.id ?? null;
  } catch {
    return null;
  }
}
