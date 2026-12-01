"use client";

import { ChangePasswordCard } from "../components/account/ChangePasswordCard";
import { SessionsCard } from "../components/account/SessionsCard";
import { TrustedDevicesCard } from "../components/account/TrustedDevicesCard";
import { SectionHeader } from "../components/ui/SectionHeader";

/** /account/security: password, signed-in sessions and trusted devices. */
export default function AccountSecurityPage() {
  return (
    <div className="max-w-4xl text-foreground">
      <SectionHeader
        as="h1"
        kicker="Your account"
        title="Security"
        subtitle="Keep your account safe: change your password and see where you're signed in."
        className="mb-8"
      />
      <div className="space-y-6">
        <ChangePasswordCard />
        <SessionsCard />
        <TrustedDevicesCard />
      </div>
    </div>
  );
}
