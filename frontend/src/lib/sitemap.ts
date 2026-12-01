import type { MetadataRoute } from "next";

/** The sitemap protocol allows 50,000 URLs per file; stay well below it. */
export const MAX_SITEMAP_URLS = 45_000;

interface FeedPage<T> {
  entries: T[];
  totalPages: number;
}

export interface SitemapFeeds {
  products: (
    page: number
  ) => Promise<FeedPage<{ id: string; lastModified: string | null }>>;
  collections: (
    page: number
  ) => Promise<FeedPage<{ slug: string; lastModified: string | null }>>;
}

/**
 * Builds `/sitemap.xml` from the backend's sitemap feeds, which list only publicly reachable
 * URLs (no drafts, hidden, discontinued or suspended-vendor products). A feed that fails stops
 * contributing but never fails the whole sitemap; the static storefront URLs are always listed.
 */
export async function buildSitemap(
  feeds: SitemapFeeds | null,
  absolute: (path: string) => string
): Promise<MetadataRoute.Sitemap> {
  const urls: MetadataRoute.Sitemap = [
    { url: absolute("/"), changeFrequency: "daily", priority: 1 },
    { url: absolute("/browse"), changeFrequency: "daily", priority: 0.8 },
  ];
  if (!feeds) return urls;

  await collect(feeds.collections, urls, (c) => ({
    url: absolute(`/collections/${encodeURIComponent(c.slug)}`),
    lastModified: c.lastModified ?? undefined,
    changeFrequency: "weekly",
    priority: 0.6,
  }));
  await collect(feeds.products, urls, (p) => ({
    url: absolute(`/products/${encodeURIComponent(p.id)}`),
    lastModified: p.lastModified ?? undefined,
    changeFrequency: "daily",
    priority: 0.7,
  }));
  return urls;
}

async function collect<T>(
  fetchPage: (page: number) => Promise<FeedPage<T>>,
  out: MetadataRoute.Sitemap,
  toEntry: (item: T) => MetadataRoute.Sitemap[number]
) {
  for (let page = 0; out.length < MAX_SITEMAP_URLS; page++) {
    let result: FeedPage<T>;
    try {
      result = await fetchPage(page);
    } catch (err) {
      console.error(
        "[sitemap] feed page failed; listing what was collected",
        err
      );
      return;
    }
    for (const item of result.entries) {
      if (out.length >= MAX_SITEMAP_URLS) return;
      out.push(toEntry(item));
    }
    if (page >= result.totalPages - 1 || result.entries.length === 0) return;
  }
}
