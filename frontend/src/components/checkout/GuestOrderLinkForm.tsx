"use client";

import { useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { MailCheck } from "lucide-react";
import { z } from "zod";
import { guestOrdersApi } from "../../api/guestOrders";
import { useCaptcha } from "../../hooks/useCaptcha";
import { apiErrorMessage } from "../../lib/apiError";
import { FormAlert } from "../auth/AuthShell";
import { Button } from "../ui/Button";
import { Card, CardContent, CardHeader, CardTitle } from "../ui/Card";
import { Field } from "../ui/Field";
import { Input } from "../ui/Input";

const linkSchema = z.object({
  contactEmail: z.email("Enter the email you ordered with").max(254),
});
type LinkValues = z.infer<typeof linkSchema>;

/**
 * For a guest without a working link: emails a new one. The backend answers the same way whether
 * or not the address placed the order, so this reveals nothing about who ordered what.
 */
export function GuestOrderLinkForm({
  orderId,
  expired = false,
}: {
  orderId: string;
  /** The link they used didn't work, rather than there being none in this tab. */
  expired?: boolean;
}) {
  const captcha = useCaptcha();
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LinkValues>({
    resolver: zodResolver(linkSchema),
    defaultValues: { contactEmail: "" },
  });

  const onSubmit = handleSubmit(async ({ contactEmail }) => {
    setError(null);
    try {
      await guestOrdersApi.resendLink({
        orderId,
        contactEmail: contactEmail.trim(),
        captcha: await captcha.getToken(),
      });
      setSent(true);
    } catch (e) {
      setError(
        apiErrorMessage(e, "We couldn't send a link. Please try again.")
      );
    }
  });

  return (
    <Card className="mx-auto max-w-lg">
      <CardHeader>
        <CardTitle>
          {expired ? "This link has expired" : "Open your order"}
        </CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        {sent ? (
          <FormAlert variant="success">
            <span className="flex gap-2">
              <MailCheck className="size-4 shrink-0" aria-hidden />
              If that email placed this order, a new link is on its way. It
              works once you open it on this device.
            </span>
          </FormAlert>
        ) : (
          <form onSubmit={onSubmit} noValidate className="space-y-4">
            <p className="text-sm text-muted-foreground">
              {expired
                ? "Links to guest orders stop working after a while. "
                : "Use the link in your order email to see this order. "}
              Enter the email you ordered with and we&apos;ll send a new one.
            </p>
            {error && <FormAlert>{error}</FormAlert>}
            <Field label="Email" error={errors.contactEmail}>
              <Input
                type="email"
                autoComplete="email"
                {...register("contactEmail")}
              />
            </Field>
            {captcha.widget}
            <Button type="submit" loading={isSubmitting} className="w-full">
              Email me a link
            </Button>
          </form>
        )}
      </CardContent>
    </Card>
  );
}
