import type { Metadata } from "next";
import ResetPasswordPage from "@views/ResetPasswordPage";

// Target of the password reset email (EmailSender: /reset-password#token=).
export const metadata: Metadata = {
  title: "Choose a new password",
  robots: { index: false },
};

export default function Page() {
  return <ResetPasswordPage />;
}
