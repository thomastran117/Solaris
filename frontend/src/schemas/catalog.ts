import { z } from "zod";

/** Optional non-negative amount typed into a price filter; empty means "no bound". */
const priceBound = z
  .string()
  .trim()
  .refine((v) => v === "" || /^\d{1,9}(\.\d{1,2})?$/.test(v), {
    message: "Enter an amount like 25 or 19.99",
  });

/** The custom min/max price form in the catalog facet panel. */
export const priceRangeSchema = z
  .object({ min: priceBound, max: priceBound })
  .refine(
    (v) => v.min === "" || v.max === "" || Number(v.min) <= Number(v.max),
    {
      message: "Min must not exceed max",
      path: ["max"],
    }
  );

export type PriceRangeForm = z.infer<typeof priceRangeSchema>;
