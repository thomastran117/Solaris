# Domain Guide

Use this guide to find the main application surface for a change. Backend HTTP controllers live under `backend/src/main/java/backend/controllers/impl`; frontend pages, components, API clients, schemas, and types are grouped under their corresponding directories in `frontend/src`.

This is a capability map, not an endpoint inventory. The [API guide](api-guide.md) explains shared HTTP behavior.

## Identity and Customer Accounts

The authentication domain supports signup, email verification, local login, OAuth, access-token refresh, logout, known-device management, rate limiting, and device verification. Profile capabilities include addresses, payment methods, preferences, credits, and account data.

- Backend: `controllers/impl/auth`, `controllers/impl/profile`, and security/configuration packages
- Frontend: `LoginPage`, `AccountPage`, `AuthInitializer`, `ProtectedRoute`, and `stores/authSlice.ts`

## Marketplace and Catalog

Marketplace catalog APIs provide feeds, filtering, product detail, comparison, vendor storefronts, collections, kits, availability, recommendations, search suggestions, and view activity. Company catalog APIs manage products, images, options, variants, attributes, relationships, bundles, merchandising, and product history.

- Backend: `controllers/impl/marketplace`, `products`, `collections`, `search`, and `pricing`
- Frontend: `BrowsePage`, `ProductPage`, `ComparisonPage`, `CompanyPage`, `CollectionPage`, and `KitPage`

PostgreSQL is authoritative. Redis accelerates reads and Elasticsearch supplies search projections.

## Saved Lists, Reviews, and Product Q&A

Customers can create private or public saved lists, add and reorder items, review purchases, upload review media, vote on helpfulness, report content, ask product questions, and answer them. Moderation and merchant response paths are implemented on the backend.

- Backend: saved-list, review, Q&A, and report controllers and services
- Frontend: `components/savedlist`, `components/reviews`, `components/qa`, and the list pages

## Companies, Vendors, and Teams

Companies expose public profiles and merchant-managed settings. Vendor workflows cover marketplace onboarding, tax details, documents, approval states, payouts, commissions, and vendor analytics. Team management adds invitations and role-based company access.

- Backend: `controllers/impl/company` and `controllers/impl/vendors`
- Frontend: company pages and the `pages/admin` management workspace

Company-scoped APIs normally include `/companies/{companyId}`; marketplace vendor APIs include `/marketplaces/{marketplaceId}/vendors`.

## Orders, Checkout, and Fulfillment

The order domain handles pricing, stock reservation, payment intents, tax, shipping-rate selection, delivery slots, cancellation, reorder, status history, tracking, SSE updates, driver location, partial refunds, replacements, issues, and disputes. Multi-vendor orders are split into sub-orders for vendor fulfillment.

- Backend: `controllers/impl/orders`, `payments`, returns, shipping, tax, and risk services
- Frontend: order pages and `components/order`

Order and inventory changes are consistency-critical. Preserve transaction boundaries, locking, idempotency, and compensation when changing these flows.

### Payment lifecycle

An order is created `RESERVED`: stock, coupon uses, and points are taken, and a Stripe payment intent is created for the total. `orders.reservation_expires_at` says when that hold ends. Stripe is always asked before anything is released:

| Event | Result |
|---|---|
| Payment succeeds | The amount and currency are read back from Stripe. If they match, the order becomes `PAID`. If not, it becomes `FAILED` and is refunded |
| Payment succeeds but the webhook is lost | A job asks Stripe about open orders older than 5 minutes and records the payment |
| Card declined | The order stays `RESERVED`, so the buyer can try another card until the hold ends |
| Hold ends, or the buyer or merchant cancels an unpaid order | The intent is voided first, then everything is released. If Stripe has already collected, an expiring order becomes `PAID` and a cancelled one is refunded. If the payment is still processing, expiry waits and cancelling returns `409` |
| Cancel after payment (`PAID`, `PACKED`) | Everything is released and the payment is refunded |
| Payment arrives for a closed order | One full refund |

Rules to preserve:

- Lock the order with `OrderRepository.findFreshForUpdate` before changing a payment-driven status.
- Release through `releaseHeldOrder`, in the same transaction as the status change. If it fails, the order keeps its status and the scheduler retries.
- Never call Stripe inside that transaction. Commit a `PENDING` refund row with the status change and run it after commit.
- Stock goes back to the locations in `order_item_allocations`.
- Handle Stripe events through `StripeWebhookInbox`. It records each event in `stripe_webhook_events`, once per endpoint, and acknowledges it only after the handler succeeded. Handlers must still tolerate a repeat, because a crashed delivery is taken over after 5 minutes.

### Cart

A signed-in buyer's cart is stored in `carts` and `cart_items`, at most 100 lines. A line is a product (with its variant) or a configured kit. Every call returns the whole cart:

| Call | Effect |
|---|---|
| `PUT /cart/items` | Sets the quantity of the line with this content, adding it if needed. The last write wins |
| `DELETE /cart/items/{id}`, `DELETE /cart` | Removes one line, or all of them |
| `POST /cart/merge` | Adds a guest cart at sign-in. A line in both carts keeps the larger quantity, so repeating the merge changes nothing. `skippedItems` counts lines that can no longer be bought or did not fit |

Names, images, and prices on a line are what the buyer was shown. They are never used to charge: the quote and the order price from the catalog. The stored price changes only when the client sends a new `unitPrice`, so a price change stays visible until the buyer accepts it.

Once an order can be paid or is under review, its lines leave the cart. If the payment setup fails, they stay. B2B quote orders do not touch the cart.

### Shipping and the final total

`POST /checkout/shipping-rates` prices shipping for a cart and address before anything is reserved. It returns a `shippingQuoteId` and the rates, kept in Redis for 30 minutes and tied to that cart and address. A cart with several sellers is priced as one parcel from the first seller and pays for shipping once. Carts with only gift cards return `shippingRequired: false`.

`POST /orders` then takes `expectedTotalCents`, and for deliveries `shippingQuoteId` and `shippingRateId`. Nothing is held or charged when it is refused:

| Problem | Answer |
|---|---|
| Rate missing, unknown, expired, or for another cart or address | `409 SHIPPING_RATE_EXPIRED` |
| The order would cost something else than `expectedTotalCents` | `409 QUOTE_CHANGED`, with the new `totalCents` |
| The total is above zero but below Stripe's minimum | `400` |

An order that costs nothing becomes `PAID` without Stripe. Free-shipping promotions reduce the shipping price, and shipping is taxed where the tax rate says so. Orders without a rate, such as B2B quotes, still choose one through `/orders/{id}/shipping-rates`.

### Receipts and payment status

The receipt is sent once, after payment. `markPaid` queues it in `order_email_outbox` in the same transaction, unique per order and type, so a repeated payment event cannot send it twice. `OrderEmailRelay` hands queued rows to Kafka every 5 seconds and marks them sent only once Kafka accepts them; otherwise it backs off up to an hour and tries again. If the relay's transaction rolls back after Kafka took a message, the receipt is published again; each copy carries the same delivery key (`order-email:<orderId>:RECEIPT`), and `EmailKafkaConsumer` sends each key once (remembered in Redis for 7 days). Events without a key are deduplicated by Kafka offset. A failed send releases its claim, so the listener's retry still sends it. A guest's receipt carries a new order link, made when it is sent, so the queue holds no secrets. Renewal orders are queued when they are created, because Stripe has already been paid.

`GET /orders/{id}/payment-status` (and `GET /guest/orders/{id}/payment-status` with the order token) tells the confirmation page what happened. Only the buyer can ask, and it is limited to 60 calls a minute:

| Status | Meaning |
|---|---|
| `PENDING` | Waiting for payment, or for the payment form to be set up |
| `PROCESSING` | Stripe is still deciding. Show no payment form |
| `SUCCEEDED` | Paid. If Stripe has collected the money but the webhook has not arrived, the payment is recorded first |
| `FAILED_RETRYABLE` | The last attempt was declined. The buyer may try again until `holdExpiresAt` |
| `EXPIRED` | The hold ended without payment |
| `FAILED`, `CANCELLED`, `REFUNDED` | Closed. Nothing is charged, or the charge was refunded |
| `REFUND_PENDING` | A cancelled or failed order with a `PAYMENT_REFUND` compensation that has not completed: the money is still on its way back. `REFUNDED` is reported only once every refund row is `COMPLETED` |
| `UNDER_REVIEW` | A security check is under way and nothing has been charged |

`receipt` is `NONE` before payment, then `PENDING`, then `SENT` (accepted by Kafka).

### Guest orders

Buyers can order without an account; [ADR 0002](decisions/0002-guest-checkout-identity.md) explains the design. Each guest order has its own `users` row (`guest = true`), and the address to write to is in `orders.contact_email`. Use `Order.notificationEmail()` for emails about an order.

| Call | Needs |
|---|---|
| `POST /guest/orders` | Captcha and an `Idempotency-Key` of at least 16 characters. The body holds `contactEmail`, `captcha`, and the usual `order`. Returns the order and its `accessToken` |
| `GET /guest/orders/{id}`, `POST …/cancel`, `GET` and `POST …/returns` | The token, in `X-Order-Token` |
| `POST /guest/orders/resend-link` | Order id, contact email, and captcha. Always `202`; a new link is sent only to the order's own address |

Guests cannot use points, store credit, or coupons and promotions limited per customer, and cannot buy gift cards. They earn no points and get no marketing email.

### Order idempotency

`POST /orders` accepts an `Idempotency-Key`. `order_requests` stores its hash with a fingerprint of the body, in the transaction that reserves the stock:

| Repeated request | Result |
|---|---|
| Same key, same body | `200` with the same order. A simultaneous duplicate waits for the first one (and may answer `201`). An interrupted payment setup is finished |
| Same key, different body | `409` |
| Same key after the first attempt was rejected, or its payment setup failed | A new attempt: nothing was kept or charged |

`riskVerificationToken` and `shippingQuoteId` are not part of the fingerprint, so a retry after a step-up or with refreshed shipping prices may reuse the key. Keys belong to one buyer and are kept for 30 days.

## Inventory and Purchasing

Company operations include stock by location, adjustments, low-stock/restock workflows, supplier purchase orders, and inventory transfers between locations.

- Backend: `controllers/impl/inventory`
- Frontend: admin products, purchase orders, bulk imports, and inventory transfers

Flyway migrations are required for schema changes. Redis must not become the inventory source of truth.

## Subscriptions, Returns, and Gift Cards

Subscription APIs manage saved payment methods, recurring orders, pause/resume, skip-next, update, and cancellation. Return APIs support customer requests, merchant approval, rejection, inspection, and company return locations. Gift-card APIs support purchase-related management, balance checks, redemption, listing, and administrative voiding.

- Backend: `controllers/impl/subscriptions`, `returns`, and `giftcards`
- Frontend: `GiftCardsPage` and order/account surfaces; some backend capabilities do not yet have complete customer-facing workflows

## Loyalty, Promotions, and Marketing

Prices come from the server, and the quote and the order share one calculation (`PricingEngine`, then `CheckoutTotals`):

1. Promotion rules discount the lines of the company that owns the rule.
2. A coupon discounts only the lines its company sells, plus products listed on its marketplace when that company operates one. The coupon's minimum counts those lines only.
3. Shipping and tax are added.
4. Loyalty points come off the total, up to the value of the goods their program covers: its company's own, and those listed on its marketplace. Premium members then get 5% off what is left of the goods, not counting tax, shipping, and gift cards.
5. Store credit pays for as much as possible (USD only). The card is charged nothing, or at least Stripe's minimum. `orders.total_amount` is the card charge and `credit_applied_cents` the rest.

Gift cards cannot be bought with points or store credit, and cannot be returned. Cancelling their order voids the cards, and is refused once one has been used.

Points and credit are taken when the order is reserved and given back once if it fails, expires, or is cancelled. Each redemption records the credit it spent, earliest expiry first, and expires with it. Refunds go back to the card and to store credit in proportion to how the order was paid. Credit returned by a refund stays valid for at least 30 days; a cancelled order keeps the old expiry.

Prices are never converted. Every item in an order must be priced in the order's currency, and only currencies with two decimals are accepted.

The promotion engine supports coupon and rule evaluation, product bundles, tiered pricing, loyalty accounts and ledgers, tiers, referrals, bonuses, and administrative adjustments. Marketing includes workflows, enrollments, announcements, notification preferences, and delivery channels.

- Backend: `controllers/impl/promotions`, `marketing`, and `notification`
- Frontend: loyalty pages and marketing/announcement administration

Asynchronous messages are delivered through configured Kafka topics; external email, push, and SMS providers are optional in local development.

## B2B Commerce

B2B buyers can request and manage quotes, while merchants review, price, accept, reject, and convert quote activity according to the implemented workflow. Company order and invoicing services support related wholesale operations.

- Backend: `controllers/impl/b2b` and company-order services
- Frontend: `B2BQuotesPage` and `AdminB2BQuotesPage`

## Support, Feedback, and Moderation

Support tickets contain customer and staff messages, status, assignment, priority, and internal notes. Separate flows cover order issues, feedback, product/review reports, user administration, and moderation.

- Backend: `controllers/impl/support`, `feedback`, `reports`, and `admin`
- Frontend: feedback/report components and administrative report, feedback, dispute, and order pages

## Analytics and Operations

Company and marketplace analytics expose revenue, products, orders, refunds, payouts, forecasting, pricing, and operational summaries. Import jobs, outbound webhooks, and audit/history records support merchant automation.

- Backend: `controllers/impl/analytics`, `imports`, and `webhook`
- Frontend: dashboard, bulk-import, webhook, and reporting pages

Outbound webhook destinations are subject to SSRF checks, encrypted secrets, verification, delivery history, and disable controls.

## Capability Status

The presence of a backend controller does not guarantee a complete end-user journey in the frontend. When documenting or extending a feature, verify all three layers:

1. HTTP and service behavior in the backend
2. API client, schema, and type support in the frontend
3. A reachable route under `frontend/src/app` (listed in the [frontend route map](frontend-route-map.md)) and a usable page flow

Future possibilities belong in the [candidate roadmap](roadmap.md), not in this current-state map.
