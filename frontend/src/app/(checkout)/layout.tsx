import type { Metadata } from "next";
import { CheckoutShell } from "../../components/checkout/CheckoutShell";

// Focused checkout: logo, secure badge and a way back to the cart; no site
// navigation. Open to guests: the page asks for an email or offers sign-in.
export const metadata: Metadata = { robots: { index: false, follow: false } };

export default function CheckoutLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  return <CheckoutShell>{children}</CheckoutShell>;
}
