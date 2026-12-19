"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { MapPin, ShoppingBag, Store, Truck } from "lucide-react";
import { addressesApi, addressKeys } from "../api/addresses";
import { checkoutKeys } from "../api/checkout";
import { AddressFields } from "../components/checkout/AddressFields";
import {
  OrderSummary,
  useCartQuote,
  type QuoteOptions,
} from "../components/checkout/OrderSummary";
import { GuestOrderLinkForm } from "../components/checkout/GuestOrderLinkForm";
import { OrderPayment } from "../components/checkout/OrderPayment";
import {
  ShippingOptions,
  cheapestRate,
  useShippingRates,
} from "../components/checkout/ShippingOptions";
import { StepUpPanel } from "../components/checkout/StepUpPanel";
import PickupLocationPicker from "../components/order/PickupLocationPicker";
import { FormAlert } from "../components/auth/AuthShell";
import { Button } from "../components/ui/Button";
import {
  Card,
  CardContent,
  CardHeader,
  CardTitle,
} from "../components/ui/Card";
import { Checkbox } from "../components/ui/Checkbox";
import { Container } from "../components/ui/Container";
import { EmptyState } from "../components/ui/EmptyState";
import { ErrorState } from "../components/ui/ErrorState";
import { Field } from "../components/ui/Field";
import { Input } from "../components/ui/Input";
import { RadioCard } from "../components/ui/RadioCard";
import { Skeleton } from "../components/ui/Skeleton";
import { useCaptcha } from "../hooks/useCaptcha";
import { useCart } from "../hooks/useCart";
import { useCheckoutSubmit } from "../hooks/useCheckoutSubmit";
import { useDebounce } from "../hooks/useDebounce";
import { useGuestOrderToken } from "../hooks/useGuestOrderToken";
import {
  buildOrderRequest,
  completeShipTo,
  singleCompanyId,
  blockedLines,
  currentLineIssues,
} from "../lib/checkout";
import {
  clearCheckoutDraft,
  loadCheckoutDraft,
  saveCheckoutDraft,
} from "../lib/checkoutDraft";
import { formatMoney } from "../lib/format";
import { loginUrlFor } from "../lib/routes";
import {
  NEW_ADDRESS,
  checkoutSchema,
  emptyAddress,
  guestCheckoutSchema,
  type CheckoutValues,
} from "../schemas/checkout";
import { groupByCurrency } from "../stores/cartSlice";
import { useAppSelector } from "../stores/hooks";
import { isDefaultAddress, type CustomerAddress } from "../types/address";
import type { AgreedTotals } from "../types/checkout";
import type { Order } from "../types/order";

const PRICING_DELAY_MS = 400;

const defaults: CheckoutValues = {
  fulfillmentMethod: "DELIVERY",
  addressId: NEW_ADDRESS,
  address: emptyAddress,
  saveAddress: true,
  pickupLocationId: "",
  couponCode: "",
  contactEmail: "",
};

function formatAddress(a: CustomerAddress): string {
  return [
    a.street,
    a.street2,
    `${a.city}, ${a.state} ${a.postalCode}`,
    a.country,
  ]
    .filter(Boolean)
    .join(", ");
}

export default function CheckoutPage({
  stripePublishableKey,
}: {
  stripePublishableKey: string | null;
}) {
  const params = useSearchParams();
  const orderId = params.get("order");
  const signedIn = useAppSelector((s) => !!s.auth.accessToken);
  const sessionRestored = useAppSelector((s) => s.auth.sessionRestored);

  return (
    <Container className="py-8 sm:py-12">
      <h1 className="text-2xl font-semibold tracking-tight text-foreground sm:text-3xl">
        Checkout
      </h1>
      <div className="mt-8">
        {!sessionRestored ? (
          <Skeleton className="h-96 w-full rounded-xl" />
        ) : orderId ? (
          <PlacedOrderStep
            orderId={orderId}
            signedIn={signedIn}
            publishableKey={stripePublishableKey}
          />
        ) : (
          // Signing in or out starts the form again, with the rules for that kind of buyer.
          <DetailsStep key={signedIn ? "account" : "guest"} guest={!signedIn} />
        )}
      </div>
    </Container>
  );
}

/* ── Step 1: delivery details, then create the order ───────────────────── */

function DetailsStep({ guest }: { guest: boolean }) {
  const router = useRouter();
  const params = useSearchParams();
  const queryClient = useQueryClient();
  const cart = useCart();
  const { lines: allLines, ready: cartReady } = cart;
  const { submit, pending } = useCheckoutSubmit();
  const captcha = useCaptcha();

  const groups = groupByCurrency(allLines);
  const requested = params.get("currency")?.toUpperCase() ?? null;
  const currency =
    requested && groups.has(requested)
      ? requested
      : ([...groups.keys()][0] ?? null);
  const lines = useMemo(
    () => (currency ? (groups.get(currency) ?? []) : []),
    // groups is rebuilt every render; lines only change with the cart.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [allLines, currency]
  );
  const pickupCompany = singleCompanyId(lines);

  const [formError, setFormError] = useState<string | null>(null);
  const [stepUp, setStepUp] = useState(false);
  const stepUpToken = useRef<string | null>(null);

  // Guests have no saved addresses; a disabled query stays "pending", so track loading separately.
  const addresses = useQuery({
    queryKey: addressKeys.all,
    queryFn: () => addressesApi.list().then((r) => r.data),
    enabled: !guest,
  });
  const addressesLoading = !guest && addresses.isPending;
  const saved = useMemo(() => addresses.data ?? [], [addresses.data]);

  const {
    register,
    handleSubmit,
    control,
    setValue,
    reset,
    getValues,
    formState: { errors },
  } = useForm<CheckoutValues>({
    resolver: zodResolver(guest ? guestCheckoutSchema : checkoutSchema),
    defaultValues: defaults,
  });
  const [method, addressId, address, couponCode, pickupLocationId] = useWatch({
    control,
    name: [
      "fulfillmentMethod",
      "addressId",
      "address",
      "couponCode",
      "pickupLocationId",
    ],
  });

  // Preselect the default saved address once addresses load.
  const preselected = useRef(false);
  useEffect(() => {
    if (preselected.current || !addresses.data) return;
    preselected.current = true;
    const preferred =
      addresses.data.find(isDefaultAddress) ?? addresses.data[0];
    if (preferred && getValues("addressId") === NEW_ADDRESS) {
      setValue("addressId", preferred.id);
    }
  }, [addresses.data, getValues, setValue]);

  // Typed details settle before they are priced, so typing doesn't send a request per key.
  const shipTo = useMemo(
    () =>
      method === "DELIVERY" && !addressesLoading
        ? completeShipTo({ addressId, address }, saved)
        : null,
    [method, addressesLoading, addressId, address, saved]
  );
  const pricedShipTo = useDebounce(shipTo, PRICING_DELAY_MS);
  const pricedCoupon = useDebounce(couponCode, PRICING_DELAY_MS);

  const shipping = useShippingRates(lines, currency ?? "", pricedShipTo);
  const [chosenRateId, setChosenRateId] = useState<string | null>(null);
  const rates = shipping.data?.rates ?? [];
  const rate =
    method === "DELIVERY"
      ? (rates.find((r) => r.rateId === chosenRateId) ?? cheapestRate(rates))
      : undefined;
  const [usePoints, setUsePoints] = useState(false);
  const [useStoreCredit, setUseStoreCredit] = useState(false);
  const quoteOptions: QuoteOptions = {
    couponCode: pricedCoupon,
    shipTo: pricedShipTo,
    pickupLocationId: method === "PICKUP" ? pickupLocationId : undefined,
    shippingAmount: rate && rate.totalCents / 100,
    usePoints,
    useStoreCredit,
  };

  // Same query key as the OrderSummary quote, so this shares its request. Lines the quote
  // reports as unorderable, or whose higher price wasn't accepted, block continuing; order
  // creation still re-checks stock atomically.
  const quote = useCartQuote(lines, currency ?? "", quoteOptions);
  const blocked = blockedLines(lines, currentLineIssues(lines, quote));

  const rewards = quote.data?.rewards;

  // What will be charged, once the quote covers everything the shopper entered.
  const detailsComplete = method === "PICKUP" ? !!pickupLocationId : !!shipTo;
  const priced =
    detailsComplete &&
    pricedShipTo === shipTo &&
    pricedCoupon === couponCode &&
    (method === "PICKUP" ||
      (!!shipping.data && (!shipping.data.shippingRequired || !!rate))) &&
    !!quote.data &&
    !quote.isFetching &&
    !quote.isError;
  const agreed: AgreedTotals | undefined = priced
    ? {
        expectedTotalCents: Math.round(quote.data!.finalTotal * 100),
        shippingQuoteId: (rate && shipping.data?.shippingQuoteId) || undefined,
        shippingRateId: rate?.rateId,
        loyaltyPointsToRedeem: rewards?.redeemedPoints || undefined,
        useStoreCredit: !!rewards?.creditApplied || undefined,
      }
    : undefined;

  // `target` and `totals` let the step-up resume submit what it saved, before
  // this render has the same currency and prices.
  async function place(
    values: CheckoutValues,
    target = currency,
    totals = agreed
  ) {
    const targetLines =
      target === currency ? lines : target ? (groups.get(target) ?? []) : [];
    if (!target || targetLines.length === 0) {
      setFormError(
        "The items for this order are no longer in your cart. Review your cart and try again."
      );
      return;
    }
    if (!totals) {
      setFormError("Check your total, then continue to confirm your order.");
      return;
    }
    setFormError(null);
    const request = buildOrderRequest({
      lines: targetLines,
      currency: target,
      totals,
      values,
      addresses: saved,
      riskVerificationToken: stepUpToken.current,
    });
    const outcome = await submit(
      request,
      cart.settled,
      guest
        ? { contactEmail: values.contactEmail ?? "", captcha: captcha.getToken }
        : undefined
    );
    if (!outcome) return;

    if (outcome.kind === "stepUp") {
      stepUpToken.current = null;
      saveCheckoutDraft({ currency: target, values, totals });
      setStepUp(true);
      return;
    }
    if (outcome.kind === "error") {
      if (outcome.code === "SHIPPING_RATE_EXPIRED") {
        void queryClient.invalidateQueries({
          queryKey: checkoutKeys.allShipping,
        });
        setFormError(
          "Shipping prices were out of date, so we're refreshing them. Check your total and continue."
        );
      } else if (outcome.code === "QUOTE_CHANGED") {
        void queryClient.invalidateQueries({ queryKey: ["pricing-quote"] });
        setFormError(
          outcome.totalCents === undefined
            ? outcome.message
            : `Your total is now ${formatMoney(outcome.totalCents / 100, target)}. Continue if that's right.`
        );
      } else {
        setFormError(outcome.message);
      }
      return;
    }

    const order: Order = outcome.order;
    clearCheckoutDraft();
    setStepUp(false);
    cart.forget(targetLines);
    if (
      !guest &&
      values.fulfillmentMethod === "DELIVERY" &&
      values.addressId === NEW_ADDRESS &&
      values.saveAddress
    ) {
      // Best effort, after the order exists so retries never duplicate it.
      addressesApi
        .create({
          ...values.address,
          label: "Shipping",
          country: values.address.country.toUpperCase(),
        })
        .then(() =>
          queryClient.invalidateQueries({ queryKey: addressKeys.all })
        )
        .catch(() => undefined);
    }
    queryClient.setQueryData(
      guest ? ["guest-order", order.id] : ["order", order.id],
      order
    );
    router.replace(`/checkout?order=${order.id}`);
  }

  const onSubmit = handleSubmit((values) => place(values));

  // Returning from the confirmation email: restore the draft and resubmit once,
  // after the cart and saved addresses have loaded (a draft can point at a
  // saved address, which must not fall back to the blank new-address form).
  const resumed = useRef(false);
  useEffect(() => {
    const token = params.get("stepUpToken");
    if (!token || resumed.current || !cartReady || addressesLoading) return;
    resumed.current = true;
    stepUpToken.current = token;
    const draft = loadCheckoutDraft();
    router.replace(`/checkout${draft ? `?currency=${draft.currency}` : ""}`);
    if (!draft) {
      setFormError(
        "Your order details weren't saved on this device. Enter them again and place your order to confirm it."
      );
      return;
    }
    reset(draft.values);
    const { fulfillmentMethod, addressId: draftAddressId } = draft.values;
    if (
      fulfillmentMethod === "DELIVERY" &&
      draftAddressId !== NEW_ADDRESS &&
      !saved.some((a) => a.id === draftAddressId)
    ) {
      // The token is kept, so confirming the address places the order.
      setFormError(
        "We couldn't load the saved address for this order. Choose your delivery address and place your order to confirm it."
      );
      return;
    }
    void handleSubmit((values) =>
      place(values, draft.currency, draft.totals)
    )();
    // Runs once per token, after the cart and addresses have loaded.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cartReady, params, addressesLoading]);

  if (cart.failed) {
    return (
      <ErrorState title="We couldn't load your cart" onRetry={cart.retry} />
    );
  }
  if (!cartReady) {
    return <Skeleton className="h-96 w-full rounded-xl" />;
  }

  if (!currency || lines.length === 0) {
    return (
      <EmptyState
        icon={ShoppingBag}
        title="Your cart is empty"
        description="Add something to your cart to check out."
        action={
          <Button asChild>
            <Link href="/browse">Browse products</Link>
          </Button>
        }
      />
    );
  }

  return (
    <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_380px]">
      <div className="space-y-6">
        {groups.size > 1 && (
          <FormAlert variant="info">
            Your cart has items in more than one currency. This checkout covers
            the {currency} items; the rest stay in your cart.
          </FormAlert>
        )}
        {/* Has its own form, so it sits outside the checkout form. */}
        {stepUp && (
          <StepUpPanel
            busy={pending}
            onToken={(token) => {
              stepUpToken.current = token;
              void onSubmit();
            }}
          />
        )}
        {formError && <FormAlert>{formError}</FormAlert>}

        <form onSubmit={onSubmit} noValidate className="space-y-6">
          {guest && (
            <Card>
              <CardHeader className="flex-row flex-wrap items-center justify-between gap-2">
                <CardTitle>Contact</CardTitle>
                <Link
                  href={loginUrlFor(
                    `/checkout${currency ? `?currency=${currency}` : ""}`
                  )}
                  className="text-sm font-medium text-link underline-offset-4 hover:underline"
                >
                  Have an account? Sign in
                </Link>
              </CardHeader>
              <CardContent className="space-y-2">
                <Field
                  label="Email"
                  description="We'll send your receipt and a link to your order here."
                  error={errors.contactEmail}
                >
                  <Input
                    type="email"
                    autoComplete="email"
                    {...register("contactEmail")}
                  />
                </Field>
                {captcha.widget}
              </CardContent>
            </Card>
          )}

          <Card>
            <CardHeader>
              <CardTitle>How would you like to get your order?</CardTitle>
            </CardHeader>
            <CardContent>
              <fieldset className="grid gap-3 sm:grid-cols-2">
                <legend className="sr-only">Fulfilment method</legend>
                <RadioCard
                  value="DELIVERY"
                  title={
                    <span className="flex items-center gap-2">
                      <Truck className="size-4" aria-hidden /> Delivery
                    </span>
                  }
                  description="Shipped to your address"
                  {...register("fulfillmentMethod")}
                />
                <RadioCard
                  value="PICKUP"
                  disabled={!pickupCompany}
                  title={
                    <span className="flex items-center gap-2">
                      <Store className="size-4" aria-hidden /> Pickup
                    </span>
                  }
                  description={
                    pickupCompany
                      ? "Collect from a store location"
                      : "Available when everything comes from one store"
                  }
                  {...register("fulfillmentMethod")}
                />
              </fieldset>
            </CardContent>
          </Card>

          {method === "DELIVERY" ? (
            <Card>
              <CardHeader>
                <CardTitle>Shipping address</CardTitle>
              </CardHeader>
              <CardContent className="space-y-4">
                {addressesLoading ? (
                  <Skeleton className="h-20 w-full rounded-xl" />
                ) : (
                  saved.length > 0 && (
                    <fieldset className="grid gap-3">
                      <legend className="sr-only">Saved addresses</legend>
                      {saved.map((a) => (
                        <RadioCard
                          key={a.id}
                          value={a.id}
                          title={
                            <span className="flex items-center gap-2">
                              <MapPin className="size-4" aria-hidden />
                              {a.recipientName}
                              {a.label && (
                                <span className="font-normal text-muted-foreground">
                                  · {a.label}
                                </span>
                              )}
                            </span>
                          }
                          description={formatAddress(a)}
                          {...register("addressId")}
                        />
                      ))}
                      <RadioCard
                        value={NEW_ADDRESS}
                        title="Use a new address"
                        {...register("addressId")}
                      />
                    </fieldset>
                  )
                )}
                {(addressId === NEW_ADDRESS || saved.length === 0) &&
                  !addressesLoading && (
                    <>
                      <AddressFields
                        register={register}
                        errors={errors.address}
                      />
                      {!guest && (
                        <Checkbox
                          label="Save this address for next time"
                          {...register("saveAddress")}
                        />
                      )}
                    </>
                  )}
              </CardContent>
            </Card>
          ) : (
            pickupCompany && (
              <Card>
                <CardHeader>
                  <CardTitle>Pickup location</CardTitle>
                </CardHeader>
                <CardContent className="space-y-2">
                  <PickupLocationPicker
                    companyId={pickupCompany}
                    selectedId={pickupLocationId || null}
                    onSelect={(id) =>
                      setValue("pickupLocationId", id, { shouldValidate: true })
                    }
                  />
                  {errors.pickupLocationId && (
                    <p role="alert" className="text-xs font-medium text-danger">
                      {errors.pickupLocationId.message}
                    </p>
                  )}
                </CardContent>
              </Card>
            )
          )}

          {method === "DELIVERY" && (
            <Card>
              <CardHeader>
                <CardTitle>Shipping</CardTitle>
              </CardHeader>
              <CardContent>
                <ShippingOptions
                  query={shipping}
                  waiting={!shipTo}
                  selected={rate}
                  onSelect={setChosenRateId}
                  severalSellers={!pickupCompany}
                />
              </CardContent>
            </Card>
          )}

          <Card>
            <CardHeader>
              <CardTitle>Discount</CardTitle>
            </CardHeader>
            <CardContent>
              <Field label="Coupon code" optional error={errors.couponCode}>
                <Input autoComplete="off" {...register("couponCode")} />
              </Field>
            </CardContent>
          </Card>

          {rewards &&
            (rewards.usablePoints > 0 ||
              (rewards.creditUsable && rewards.creditBalance > 0)) && (
              <Card>
                <CardHeader>
                  <CardTitle>Points and store credit</CardTitle>
                </CardHeader>
                <CardContent className="space-y-3">
                  {rewards.usablePoints > 0 && (
                    <Checkbox
                      label={`Use ${rewards.usablePoints.toLocaleString()} points (−${formatMoney(rewards.usablePointsValue, currency)})`}
                      checked={usePoints}
                      onChange={(e) => setUsePoints(e.target.checked)}
                    />
                  )}
                  {rewards.creditUsable && rewards.creditBalance > 0 && (
                    <Checkbox
                      label={`Use store credit (${formatMoney(rewards.creditBalance, "USD")} available)`}
                      checked={useStoreCredit}
                      onChange={(e) => setUseStoreCredit(e.target.checked)}
                    />
                  )}
                </CardContent>
              </Card>
            )}

          <div className="space-y-3">
            <Button
              type="submit"
              size="lg"
              className="w-full"
              loading={pending}
              disabled={blocked.length > 0 || (detailsComplete && !priced)}
            >
              {agreed?.expectedTotalCents === 0
                ? "Place order"
                : "Continue to payment"}
            </Button>
            {blocked.length > 0 && (
              <p className="text-center text-xs font-medium text-danger">
                <Link href="/cart" className="underline">
                  Review your cart
                </Link>{" "}
                to update the items marked in your order summary.
              </p>
            )}
            <p className="text-center text-xs text-muted-foreground">
              We reserve your items when you continue, and you pay on the next
              step.
            </p>
          </div>
        </form>
      </div>

      <aside className="lg:sticky lg:top-24 lg:self-start">
        <OrderSummary
          lines={lines}
          currency={currency}
          quoteOptions={quoteOptions}
          final={priced}
        />
      </aside>
    </div>
  );
}

/* ── Step 2: payment and confirmation for the placed order ─────────────── */

function PlacedOrderStep({
  orderId,
  signedIn,
  publishableKey,
}: {
  orderId: string;
  signedIn: boolean;
  publishableKey: string | null;
}) {
  // A guest's order is reached with the token kept for this tab when it was placed.
  const guestToken = useGuestOrderToken(orderId);
  if (guestToken === undefined) {
    return <Skeleton className="h-96 w-full rounded-xl" />;
  }
  if (!guestToken && !signedIn) {
    return <GuestOrderLinkForm orderId={orderId} />;
  }
  const orderHref = guestToken
    ? `/guest/orders/${orderId}`
    : `/orders/${orderId}`;
  return (
    <OrderPayment
      orderId={orderId}
      guestToken={guestToken}
      publishableKey={publishableKey}
      returnUrl={orderHref}
      orderHref={orderHref}
    />
  );
}
