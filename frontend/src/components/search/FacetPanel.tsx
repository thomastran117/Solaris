import { useEffect } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import type { SearchFacets } from "../../types/search";
import { priceRangeSchema, type PriceRangeForm } from "../../schemas/catalog";
import { Button } from "../ui/Button";
import { Checkbox } from "../ui/Checkbox";
import { Input } from "../ui/Input";

export interface FacetSelection {
  category: string | null;
  brand: string | null;
  minPrice: number | null;
  maxPrice: number | null;
  inStock: boolean;
}

export const EMPTY_FACET_SELECTION: FacetSelection = {
  category: null,
  brand: null,
  minPrice: null,
  maxPrice: null,
  inStock: false,
};

interface Props {
  facets: SearchFacets;
  selected: FacetSelection;
  onChange: (next: FacetSelection) => void;
}

function Section({
  title,
  children,
}: {
  title: string;
  children: React.ReactNode;
}) {
  return (
    <div>
      <p className="text-xs font-semibold text-link mb-3">{title}</p>
      {children}
    </div>
  );
}

/** Custom min/max inputs. Applies on submit so each keystroke doesn't refetch. */
function PriceRangeInputs({
  minPrice,
  maxPrice,
  onApply,
}: {
  minPrice: number | null;
  maxPrice: number | null;
  onApply: (min: number | null, max: number | null) => void;
}) {
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<PriceRangeForm>({
    resolver: zodResolver(priceRangeSchema),
    defaultValues: {
      min: minPrice?.toString() ?? "",
      max: maxPrice?.toString() ?? "",
    },
  });

  // Keep the inputs in step when the range changes elsewhere (preset, chip, back button).
  useEffect(() => {
    reset({ min: minPrice?.toString() ?? "", max: maxPrice?.toString() ?? "" });
  }, [minPrice, maxPrice, reset]);

  const error = errors.min?.message ?? errors.max?.message;
  return (
    <form
      noValidate
      aria-label="Custom price range"
      onSubmit={handleSubmit((v) =>
        onApply(
          v.min === "" ? null : Number(v.min),
          v.max === "" ? null : Number(v.max)
        )
      )}
      className="mt-3 space-y-2"
    >
      <div className="flex items-center gap-2">
        <Input
          {...register("min")}
          inputMode="decimal"
          placeholder="Min"
          aria-label="Minimum price"
          aria-invalid={!!errors.min}
          className="h-8"
        />
        <span className="text-muted-foreground" aria-hidden>
          –
        </span>
        <Input
          {...register("max")}
          inputMode="decimal"
          placeholder="Max"
          aria-label="Maximum price"
          aria-invalid={!!errors.max}
          className="h-8"
        />
      </div>
      {error && (
        <p role="alert" className="text-xs text-danger">
          {error}
        </p>
      )}
      <Button type="submit" variant="outline" size="sm" className="w-full">
        Apply price
      </Button>
    </form>
  );
}

export default function FacetPanel({ facets, selected, onChange }: Props) {
  function toggleCategory(val: string) {
    onChange({ ...selected, category: selected.category === val ? null : val });
  }

  function toggleBrand(val: string) {
    onChange({ ...selected, brand: selected.brand === val ? null : val });
  }

  function setPriceRange(min: number | null, max: number | null) {
    const same = selected.minPrice === min && selected.maxPrice === max;
    onChange({
      ...selected,
      minPrice: same ? null : min,
      maxPrice: same ? null : max,
    });
  }

  const hasFilters =
    selected.category ||
    selected.brand ||
    selected.minPrice != null ||
    selected.maxPrice != null ||
    selected.inStock;

  return (
    <div className="rounded-xl border border-border bg-surface p-5 space-y-6">
      <div className="flex items-center justify-between">
        <h3 className="text-sm font-semibold text-foreground">Filters</h3>
        {hasFilters && (
          <button
            type="button"
            onClick={() => onChange(EMPTY_FACET_SELECTION)}
            className="text-xs text-link hover:text-link transition-colors"
          >
            Clear all
          </button>
        )}
      </div>

      <Section title="Availability">
        <Checkbox
          label="In stock only"
          checked={selected.inStock}
          onChange={(e) => onChange({ ...selected, inStock: e.target.checked })}
        />
      </Section>

      {facets.categories.length > 0 && (
        <Section title="Category">
          <ul className="space-y-1.5">
            {facets.categories.map((b) => (
              <li key={b.value}>
                <button
                  type="button"
                  aria-pressed={selected.category === b.value}
                  onClick={() => toggleCategory(b.value)}
                  className={`flex items-center justify-between w-full text-sm rounded-lg px-3 py-1.5 transition-colors ${
                    selected.category === b.value
                      ? "bg-primary/10 text-foreground border border-primary/40"
                      : "text-muted-foreground hover:bg-muted hover:text-foreground"
                  }`}
                >
                  <span>{b.value}</span>
                  <span className="text-xs text-muted-foreground">
                    {b.count}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </Section>
      )}

      {facets.brands.length > 0 && (
        <Section title="Brand">
          <ul className="space-y-1.5">
            {facets.brands.map((b) => (
              <li key={b.value}>
                <button
                  type="button"
                  aria-pressed={selected.brand === b.value}
                  onClick={() => toggleBrand(b.value)}
                  className={`flex items-center justify-between w-full text-sm rounded-lg px-3 py-1.5 transition-colors ${
                    selected.brand === b.value
                      ? "bg-primary/10 text-foreground border border-primary/40"
                      : "text-muted-foreground hover:bg-muted hover:text-foreground"
                  }`}
                >
                  <span>{b.value}</span>
                  <span className="text-xs text-muted-foreground">
                    {b.count}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </Section>
      )}

      <Section title="Price">
        {facets.priceRanges.length > 0 && (
          <ul className="space-y-1.5">
            {facets.priceRanges.map((r) => (
              <li key={r.label}>
                <button
                  type="button"
                  aria-pressed={
                    selected.minPrice === r.min && selected.maxPrice === r.max
                  }
                  onClick={() => setPriceRange(r.min, r.max)}
                  className={`flex items-center justify-between w-full text-sm rounded-lg px-3 py-1.5 transition-colors ${
                    selected.minPrice === r.min && selected.maxPrice === r.max
                      ? "bg-primary/10 text-foreground border border-primary/40"
                      : "text-muted-foreground hover:bg-muted hover:text-foreground"
                  }`}
                >
                  <span>{r.label}</span>
                  <span className="text-xs text-muted-foreground">
                    {r.count}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
        <PriceRangeInputs
          minPrice={selected.minPrice}
          maxPrice={selected.maxPrice}
          onApply={(min, max) =>
            onChange({ ...selected, minPrice: min, maxPrice: max })
          }
        />
      </Section>
    </div>
  );
}
