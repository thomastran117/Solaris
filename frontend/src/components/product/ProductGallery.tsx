"use client";

import { useState } from "react";
import { Package } from "lucide-react";
import { cn } from "../../lib/cn";

interface GalleryImage {
  id: string;
  imageUrl: string;
  displayOrder: number;
}

interface Props {
  name: string;
  thumbnailUrl: string | null;
  images: GalleryImage[];
}

/**
 * Main product image with a thumbnail strip. Thumbnails are buttons (Tab + Enter/Space) and
 * mark the current image with aria-current; with no images it shows a neutral placeholder.
 */
export default function ProductGallery({ name, thumbnailUrl, images }: Props) {
  const ordered = [...images].sort((a, b) => a.displayOrder - b.displayOrder);
  const urls =
    ordered.length > 0
      ? ordered.map((i) => i.imageUrl)
      : thumbnailUrl
        ? [thumbnailUrl]
        : [];
  const [index, setIndex] = useState(0);
  const current = urls[Math.min(index, urls.length - 1)];

  return (
    <div className="flex flex-col gap-3">
      <div className="flex aspect-square items-center justify-center overflow-hidden rounded-xl border bg-surface">
        {current ? (
          <img
            src={current}
            alt={
              urls.length > 1
                ? `${name} — image ${index + 1} of ${urls.length}`
                : name
            }
            className="size-full object-cover"
          />
        ) : (
          <div className="flex flex-col items-center gap-3 text-muted-foreground">
            <Package className="size-16" aria-hidden />
            <span className="text-xs">No image</span>
          </div>
        )}
      </div>
      {urls.length > 1 && (
        <ul className="flex flex-wrap gap-2" aria-label="Product images">
          {urls.map((url, i) => (
            <li key={url + i}>
              <button
                type="button"
                onClick={() => setIndex(i)}
                aria-label={`Show image ${i + 1} of ${urls.length}`}
                aria-current={i === index ? "true" : undefined}
                className={cn(
                  "size-16 overflow-hidden rounded-lg border bg-surface transition-colors",
                  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background",
                  i === index ? "border-primary" : "hover:border-input"
                )}
              >
                <img src={url} alt="" className="size-full object-cover" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
