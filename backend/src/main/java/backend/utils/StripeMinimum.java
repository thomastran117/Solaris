package backend.utils;

import java.util.Locale;
import java.util.Map;

/** Smallest amount Stripe charges per currency, in hundredths. */
public final class StripeMinimum {

    private static final long DEFAULT_CENTS = 50;
    private static final Map<String, Long> CENTS = Map.ofEntries(
            Map.entry("AED", 200L), Map.entry("BGN", 100L), Map.entry("CZK", 1500L), Map.entry("DKK", 250L),
            Map.entry("GBP", 30L), Map.entry("HKD", 400L), Map.entry("HUF", 17500L), Map.entry("MXN", 1000L),
            Map.entry("MYR", 200L), Map.entry("NOK", 300L), Map.entry("PLN", 200L), Map.entry("RON", 200L),
            Map.entry("SEK", 300L), Map.entry("THB", 1000L));

    private StripeMinimum() {}

    public static long cents(String currency) {
        return CENTS.getOrDefault(currency.toUpperCase(Locale.ROOT), DEFAULT_CENTS);
    }
}
