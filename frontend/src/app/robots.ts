import type { MetadataRoute } from "next";
import { absoluteUrl } from "../lib/seo";

/**
 * Account and merchant screens are private shells (they also send `noindex`).
 * `/lists/` covers signed-in list management; shared lists under `/lists/public/`
 * stay reachable by link but send their own `noindex`.
 */
const PRIVATE_PREFIXES = [
  "/admin/",
  "/account",
  "/dashboard",
  "/feed",
  "/following",
  "/lists/",
  "/loyalty",
  "/price-watches",
  "/feedback",
  "/orders",
  "/b2b/",
  "/cart",
  "/checkout",
  "/guest/",
  "/login",
  "/auth/",
  "/invite/",
  "/api/",
  "/revalidate",
];

export default function robots(): MetadataRoute.Robots {
  const origin = (process.env.NEXT_PUBLIC_FRONTEND_URL ?? "")
    .trim()
    .replace(/\/+$/, "");
  return {
    rules: [{ userAgent: "*", allow: "/", disallow: PRIVATE_PREFIXES }],
    sitemap: absoluteUrl("/sitemap.xml"),
    ...(origin ? { host: origin } : {}),
  };
}
