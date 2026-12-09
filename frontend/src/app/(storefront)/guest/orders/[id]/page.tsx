import type { Metadata } from "next";
import { Suspense } from "react";
import { connection } from "next/server";
import GuestOrderPage from "@views/GuestOrderPage";
import { getStripePublishableKey } from "../../../../../configuration/server";

// Reached through a private link; never indexed, and no order details are rendered on the server.
export const metadata: Metadata = {
  title: "Your order",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

export default async function Page() {
  // Unpaid orders can be paid here; the Stripe key is read per request.
  await connection();
  return (
    <Suspense>
      <GuestOrderPage stripePublishableKey={getStripePublishableKey()} />
    </Suspense>
  );
}
