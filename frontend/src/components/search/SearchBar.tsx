import { useState, useEffect, useRef, useCallback, useId } from "react";
import { useRouter } from "next/navigation";
import { useSelector } from "react-redux";
import {
  Search,
  Tag,
  Layers,
  ImageOff,
  ArrowRight,
  AlertCircle,
} from "lucide-react";
import { catalogApi } from "../../api/catalog";
import type {
  ProductSuggestion,
  SearchSuggestionsResponse,
} from "../../types/search";
import { selectActiveMarketplaceId } from "../../stores/marketplaceSlice";
import { formatMoney } from "../../lib/format";
import { cn } from "../../lib/cn";
import { Spinner } from "../ui/Spinner";

interface Props {
  onSearch: (q: string) => void;
  initialValue?: string;
  placeholder?: string;
  className?: string;
  /** Currency of suggestion prices; the suggestion API reports amounts only. */
  currency?: string;
  /**
   * Override the suggestion source. When omitted, falls back to the marketplace-scoped
   * fetch using the current marketplace from Redux. Pass this from a company storefront
   * to scope suggestions to a single company.
   */
  suggestionsFetcher?: (q: string) => Promise<SearchSuggestionsResponse>;
  /**
   * Override what happens when a category/brand suggestion is picked. Default behaviour
   * navigates to /browse?category=… (the marketplace browse page); page-specific callers
   * can route within their own surface instead.
   */
  onSelectCategory?: (cat: string) => void;
  onSelectBrand?: (brand: string) => void;
}

type Option =
  | { kind: "product"; product: ProductSuggestion }
  | { kind: "category"; value: string }
  | { kind: "brand"; value: string }
  | { kind: "all" };

type Status = "idle" | "ready" | "error";

const MIN_CHARS = 2;

/**
 * Search input with an autocomplete listbox (WAI-ARIA combobox pattern): arrow keys move
 * through the suggestions, Enter picks the highlighted one (or searches the typed text),
 * Escape closes. A "See all results" row is always offered, so an empty or failed suggestion
 * lookup never blocks a plain search.
 */
export default function SearchBar({
  onSearch,
  initialValue = "",
  placeholder = "Search products, brands…",
  className = "",
  currency = "USD",
  suggestionsFetcher,
  onSelectCategory,
  onSelectBrand,
}: Props) {
  const router = useRouter();
  const marketplaceId = useSelector(selectActiveMarketplaceId);
  const listboxId = useId();
  const optionId = (i: number) => `${listboxId}-opt-${i}`;

  const [value, setValue] = useState(initialValue);
  const [suggestions, setSuggestions] =
    useState<SearchSuggestionsResponse | null>(null);
  const [status, setStatus] = useState<Status>("idle");
  const [open, setOpen] = useState(false);
  const [loading, setLoading] = useState(false);
  const [active, setActive] = useState(-1);

  const containerRef = useRef<HTMLDivElement>(null);
  const debounceRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    setValue(initialValue);
  }, [initialValue]);

  useEffect(() => {
    const handler = (e: MouseEvent) => {
      if (
        containerRef.current &&
        !containerRef.current.contains(e.target as Node)
      ) {
        setOpen(false);
      }
    };
    document.addEventListener("mousedown", handler);
    return () => document.removeEventListener("mousedown", handler);
  }, []);

  const fetchSuggestions = useCallback(
    (q: string) => {
      // Cancel any in-flight request so a fast typer never sees stale results
      // overwrite the current ones.
      abortRef.current?.abort();

      if (q.length < MIN_CHARS) {
        setSuggestions(null);
        setStatus("idle");
        setOpen(false);
        return;
      }

      const ctrl = new AbortController();
      abortRef.current = ctrl;

      const fetcher = suggestionsFetcher
        ? suggestionsFetcher(q)
        : marketplaceId
          ? catalogApi.getSuggestions(marketplaceId, q).then((r) => r.data)
          : null;
      if (!fetcher) {
        setSuggestions(null);
        setStatus("idle");
        setOpen(false);
        return;
      }
      setLoading(true);
      fetcher
        .then((data) => {
          if (ctrl.signal.aborted) return; // a newer request already won
          setSuggestions(data);
          setStatus("ready");
          setActive(-1);
          setOpen(true);
        })
        .catch((err) => {
          if (
            err?.name === "AbortError" ||
            (err instanceof DOMException && err.name === "AbortError")
          )
            return;
          setSuggestions(null);
          setStatus("error");
          setActive(-1);
          setOpen(true);
        })
        .finally(() => {
          if (!ctrl.signal.aborted) setLoading(false);
        });
    },
    [marketplaceId, suggestionsFetcher]
  );

  // Flat, keyboard-navigable list in display order.
  const options: Option[] = [];
  if (status === "ready" && suggestions) {
    suggestions.products.forEach((product) =>
      options.push({ kind: "product", product })
    );
    suggestions.categories
      .slice(0, 3)
      .forEach((value) => options.push({ kind: "category", value }));
    suggestions.brands
      .slice(0, 3)
      .forEach((value) => options.push({ kind: "brand", value }));
  }
  const trimmed = value.trim();
  if (status !== "idle" && trimmed.length >= MIN_CHARS)
    options.push({ kind: "all" });
  const indexOf = (o: Option) => options.indexOf(o);
  const showList = open && options.length > 0;

  function handleChange(e: React.ChangeEvent<HTMLInputElement>) {
    const q = e.target.value;
    setValue(q);
    setActive(-1);
    if (debounceRef.current) clearTimeout(debounceRef.current);
    debounceRef.current = setTimeout(() => fetchSuggestions(q), 250);
  }

  function submitQuery() {
    if (!trimmed) return;
    setOpen(false);
    onSearch(trimmed);
  }

  function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (showList && active >= 0 && active < options.length) {
      choose(options[active]);
      return;
    }
    submitQuery();
  }

  function choose(option: Option) {
    setOpen(false);
    switch (option.kind) {
      case "product":
        router.push(`/products/${option.product.id}`);
        break;
      case "category":
        if (onSelectCategory) onSelectCategory(option.value);
        else
          router.push(`/browse?category=${encodeURIComponent(option.value)}`);
        break;
      case "brand":
        if (onSelectBrand) onSelectBrand(option.value);
        else router.push(`/browse?brand=${encodeURIComponent(option.value)}`);
        break;
      case "all":
        submitQuery();
        break;
    }
  }

  function handleKeyDown(e: React.KeyboardEvent<HTMLInputElement>) {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      if (!open && options.length > 0) setOpen(true);
      setActive((i) => (options.length === 0 ? -1 : (i + 1) % options.length));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setActive((i) =>
        options.length === 0 ? -1 : i <= 0 ? options.length - 1 : i - 1
      );
    } else if (e.key === "Escape") {
      if (open) {
        e.preventDefault();
        setOpen(false);
        setActive(-1);
      }
    }
  }

  const formatPrice = (price: number | null) =>
    price == null ? "" : formatMoney(price, currency);

  function optionProps(option: Option) {
    const i = indexOf(option);
    return {
      id: optionId(i),
      role: "option" as const,
      "aria-selected": i === active,
      onMouseDown: (e: React.MouseEvent) => {
        e.preventDefault(); // keep focus in the input
        choose(option);
      },
      onMouseEnter: () => setActive(i),
      className: cn(
        "flex w-full cursor-pointer items-center gap-3 px-4 py-2 text-left text-sm text-foreground transition-colors hover:bg-muted",
        i === active && "bg-muted"
      ),
    };
  }

  const productOptions = options.filter((o) => o.kind === "product");
  const categoryOptions = options.filter((o) => o.kind === "category");
  const brandOptions = options.filter((o) => o.kind === "brand");
  const allOption = options.find((o) => o.kind === "all");
  const noMatches = status === "ready" && options.length === 1;

  return (
    <div ref={containerRef} className={cn("relative", className)}>
      <form onSubmit={handleSubmit} role="search" className="flex items-center">
        <div className="relative flex w-full items-center">
          <Search
            aria-hidden
            className="pointer-events-none absolute left-3 size-4 text-muted-foreground"
          />
          <input
            type="search"
            role="combobox"
            aria-expanded={showList}
            aria-controls={listboxId}
            aria-autocomplete="list"
            aria-activedescendant={
              showList && active >= 0 ? optionId(active) : undefined
            }
            value={value}
            onChange={handleChange}
            onKeyDown={handleKeyDown}
            onFocus={() => options.length > 0 && setOpen(true)}
            placeholder={placeholder}
            aria-label="Search products"
            autoComplete="off"
            className={cn(
              "h-10 w-full rounded-lg border border-input bg-surface pl-9 pr-9 text-sm text-foreground shadow-xs",
              "placeholder:text-muted-foreground transition-colors",
              "focus-visible:outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/30",
              "[&::-webkit-search-cancel-button]:hidden"
            )}
          />
          {loading && (
            <Spinner className="absolute right-3 size-3.5 text-muted-foreground" />
          )}
        </div>
      </form>

      {showList && (
        <div
          id={listboxId}
          role="listbox"
          aria-label="Search suggestions"
          className="absolute left-0 right-0 top-full z-50 mt-2 overflow-hidden rounded-xl border bg-surface-raised py-1 shadow-lg"
        >
          {status === "error" && (
            <p
              className="flex items-center gap-2 px-4 py-2 text-xs text-muted-foreground"
              role="presentation"
            >
              <AlertCircle className="size-3.5" aria-hidden />
              Suggestions are unavailable right now.
            </p>
          )}
          {noMatches && (
            <p
              className="px-4 py-2 text-xs text-muted-foreground"
              role="presentation"
            >
              No suggestions for “{trimmed}”.
            </p>
          )}

          {productOptions.length > 0 && (
            <div role="group" aria-label="Products">
              <p
                className="px-4 pb-1 pt-2 text-xs font-medium text-muted-foreground"
                aria-hidden
              >
                Products
              </p>
              {productOptions.map((o) => {
                const product = (o as Extract<Option, { kind: "product" }>)
                  .product;
                return (
                  <div key={product.id} {...optionProps(o)}>
                    {product.thumbnailUrl ? (
                      <img
                        src={product.thumbnailUrl}
                        alt=""
                        className="size-10 shrink-0 rounded-lg bg-muted object-cover"
                      />
                    ) : (
                      <div className="flex size-10 shrink-0 items-center justify-center rounded-lg border bg-muted">
                        <ImageOff
                          className="size-4 text-muted-foreground"
                          aria-hidden
                        />
                      </div>
                    )}
                    <div className="min-w-0 flex-1">
                      <p className="truncate leading-tight">{product.name}</p>
                      {(product.price != null ||
                        product.discountedPrice != null) && (
                        <p className="mt-0.5 text-xs text-muted-foreground tabular-nums">
                          {product.discountedPrice != null ? (
                            <>
                              <span className="font-semibold text-foreground">
                                {formatPrice(product.discountedPrice)}
                              </span>
                              <span className="ml-1.5 line-through">
                                {formatPrice(product.price)}
                              </span>
                            </>
                          ) : (
                            <span className="font-semibold text-foreground">
                              {formatPrice(product.price)}
                            </span>
                          )}
                        </p>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {categoryOptions.length > 0 && (
            <div role="group" aria-label="Categories">
              <p
                className="px-4 pb-1 pt-2 text-xs font-medium text-muted-foreground"
                aria-hidden
              >
                Categories
              </p>
              {categoryOptions.map((o) => {
                const cat = (o as Extract<Option, { kind: "category" }>).value;
                return (
                  <div key={cat} {...optionProps(o)}>
                    <Layers
                      className="size-3.5 shrink-0 text-muted-foreground"
                      aria-hidden
                    />
                    <span className="truncate">{cat}</span>
                  </div>
                );
              })}
            </div>
          )}

          {brandOptions.length > 0 && (
            <div role="group" aria-label="Brands">
              <p
                className="px-4 pb-1 pt-2 text-xs font-medium text-muted-foreground"
                aria-hidden
              >
                Brands
              </p>
              {brandOptions.map((o) => {
                const brand = (o as Extract<Option, { kind: "brand" }>).value;
                return (
                  <div key={brand} {...optionProps(o)}>
                    <Tag
                      className="size-3.5 shrink-0 text-muted-foreground"
                      aria-hidden
                    />
                    <span className="truncate">{brand}</span>
                  </div>
                );
              })}
            </div>
          )}

          {allOption && (
            <div {...optionProps(allOption)}>
              <ArrowRight
                className="size-3.5 shrink-0 text-muted-foreground"
                aria-hidden
              />
              <span className="truncate">
                See all results for{" "}
                <span className="font-semibold">“{trimmed}”</span>
              </span>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
