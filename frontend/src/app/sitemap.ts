import type { MetadataRoute } from "next";
import {
  getSitemapCollections,
  getSitemapProducts,
} from "../api/server/storefront";
import { getDefaultMarketplaceId } from "../configuration/server";
import { absoluteUrl } from "../lib/seo";
import { buildSitemap } from "../lib/sitemap";

// Rendered per request so a build without a reachable backend never bakes an empty sitemap;
// the feed reads themselves are cached for an hour (and dropped by the "sitemap" tag).
export const dynamic = "force-dynamic";

export default async function sitemap(): Promise<MetadataRoute.Sitemap> {
  const mp = getDefaultMarketplaceId();
  return buildSitemap(
    mp
      ? {
          products: (page) => getSitemapProducts(mp, page),
          collections: (page) => getSitemapCollections(mp, page),
        }
      : null,
    absoluteUrl
  );
}
