import type { Metadata } from "next";
import AccountSecurityPage from "@views/AccountSecurityPage";

export const metadata: Metadata = {
  title: "Security",
  robots: { index: false },
};

export default function Page() {
  return <AccountSecurityPage />;
}
