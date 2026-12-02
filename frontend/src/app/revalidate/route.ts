import { createHash, timingSafeEqual } from "node:crypto";
import { revalidateTag } from "next/cache";
import { NextResponse } from "next/server";
import { z } from "zod";

/**
 * POST /revalidate — called by the backend (StorefrontRevalidationClient) after catalog
 * changes, with `x-revalidate-secret` and `{ "tags": [...] }`. Expires the cached pages and
 * data built from those tags so the next visitor gets fresh server HTML; the 60 s ISR window
 * is the backstop when this isn't called.
 *
 * Only well-formed storefront tags are accepted, so a leaked secret can't be used to flush
 * arbitrary caches, and the response never echoes the secret.
 */
export const dynamic = "force-dynamic";

const TAG =
  /^(product|collection):[A-Za-z0-9._~-]{1,200}$|^(collections:featured|sitemap)$/;

/**
 * Catalog tags whose change can add or remove a sitemap URL (a product published, hidden or
 * deleted; a collection activated or archived). The backend only sends the entity tags, so the
 * sitemap feeds, cached for an hour under their own tag, are expired alongside them.
 */
const SITEMAP_SOURCE = /^(product|collection):/;

const bodySchema = z.object({
  tags: z.array(z.string().regex(TAG)).min(1).max(200),
});

/** Constant-time comparison; hashing first makes the lengths equal. */
function secretMatches(presented: string | null, expected: string): boolean {
  if (!presented || !expected) return false;
  const a = createHash("sha256").update(presented).digest();
  const b = createHash("sha256").update(expected).digest();
  return timingSafeEqual(a, b);
}

export async function POST(request: Request) {
  const expected = process.env.REVALIDATE_SECRET?.trim() ?? "";
  if (!secretMatches(request.headers.get("x-revalidate-secret"), expected)) {
    return NextResponse.json({ revalidated: false }, { status: 401 });
  }

  const parsed = bodySchema.safeParse(await request.json().catch(() => null));
  if (!parsed.success) {
    return NextResponse.json({ revalidated: false }, { status: 400 });
  }

  const tags = [...new Set(parsed.data.tags)];
  if (tags.some((t) => SITEMAP_SOURCE.test(t)) && !tags.includes("sitemap")) {
    tags.push("sitemap");
  }
  for (const tag of tags) {
    // Expire now (not stale-while-revalidate): a hidden or deleted product must not be served.
    revalidateTag(tag, { expire: 0 });
  }
  return NextResponse.json({ revalidated: true, count: tags.length });
}
