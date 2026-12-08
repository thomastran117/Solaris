import { describe, expect, it, vi } from "vitest";
import { MAX_SITEMAP_URLS, buildSitemap } from "./sitemap";

const absolute = (path: string) => `https://shop.example${path}`;

describe("buildSitemap", () => {
  it("lists the static storefront URLs even without a marketplace", async () => {
    const urls = await buildSitemap(null, absolute);
    expect(urls.map((u) => u.url)).toEqual([
      "https://shop.example/",
      "https://shop.example/browse",
    ]);
  });

  it("pages through collections and products with absolute URLs", async () => {
    const products = vi.fn(async (page: number) => ({
      entries: [{ id: `p${page}`, lastModified: "2026-11-01T00:00:00Z" }],
      totalPages: 2,
    }));
    const collections = vi.fn(async () => ({
      entries: [{ slug: "winter sound", lastModified: null }],
      totalPages: 1,
    }));

    const urls = await buildSitemap({ products, collections }, absolute);

    expect(urls.map((u) => u.url)).toEqual([
      "https://shop.example/",
      "https://shop.example/browse",
      "https://shop.example/collections/winter%20sound",
      "https://shop.example/products/p0",
      "https://shop.example/products/p1",
    ]);
    expect(products).toHaveBeenCalledTimes(2);
    expect(urls[3].lastModified).toBe("2026-11-01T00:00:00Z");
  });

  it("keeps what it has when a feed fails", async () => {
    const urls = await buildSitemap(
      {
        collections: async () => {
          throw new Error("backend down");
        },
        products: async () => ({
          entries: [{ id: "p1", lastModified: null }],
          totalPages: 1,
        }),
      },
      absolute
    );
    expect(urls.map((u) => u.url)).toContain(
      "https://shop.example/products/p1"
    );
  });

  it("stops at the per-file URL limit", async () => {
    const products = vi.fn(async (page: number) => ({
      entries: Array.from({ length: 1000 }, (_, i) => ({
        id: `p${page}-${i}`,
        lastModified: null,
      })),
      totalPages: 1000,
    }));

    const urls = await buildSitemap(
      { products, collections: async () => ({ entries: [], totalPages: 0 }) },
      absolute
    );

    expect(urls).toHaveLength(MAX_SITEMAP_URLS);
    expect(products.mock.calls.length).toBeLessThan(50);
  });
});
