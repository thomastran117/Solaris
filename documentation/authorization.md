# Authorization

This page explains who can do what in ShopWave, and how to add an authorization check correctly. It covers platform roles, company roles and capabilities, marketplace and vendor ownership, and the `403`/`404` convention.

The backend is the authority. The frontend hides navigation and refuses pages that a user's role or capabilities don't cover (see [Frontend Gating](#frontend-gating)), but it never decides access to data.

## Three Kinds of Access

| Kind | Where it lives | Checked by |
| --- | --- | --- |
| Platform role | `User.role` (`UserRole`), copied into the access token's `role` claim | `@RequireAuth(roles = …)` for endpoints; `SecurityUtils.isStaff/requireStaff/requireAdmin` in services |
| Company role and capabilities | `CompanyMembership` (`OWNER`, `MANAGER`, `EMPLOYEE`; status `ACTIVE`) | `CompanyAccessService.require(companyId, userId, capability)` and `requireAnyAccess` |
| Resource ownership | The resource's owner column: `order.user`, `ticket.customer`, `address.user`, `Company.owner` for marketplaces and vendors | Owner-scoped repository lookups such as `findByIdAndUserId`, or explicit comparisons in the service |

Every endpoint requires sign-in through `@RequireAuth` unless it is public. A company id always comes from the path (`/companies/{companyId}/…`, `/marketplaces/{marketplaceId}/…`). It never comes from a header or from the token.

## Platform Roles

| Role | Grants |
| --- | --- |
| `USER` | Default for every account. It covers customer features only: the caller's own orders, returns, addresses, subscriptions, tickets, lists, and so on. |
| `SUPPORT` | Staff endpoints marked `{"SUPPORT","MODERATOR","ADMIN"}`: disputes, support-ticket and order-issue triage, customer credit, internal notes. |
| `MODERATOR` | Everything `SUPPORT` can do, plus `{"ADMIN","MODERATOR"}` endpoints such as voiding gift cards. |
| `ADMIN` | Everything above, plus the 22 `{"ADMIN"}` endpoints: user roles, feedback, reports, search reindex and indexing-failure remediation, tax rates, pricing reports, review moderation and Q&A moderation. |
| `MERCHANT`, `VENDOR_OWNER`, `VENDOR_STAFF`, `MARKETPLACE_OPERATOR` | **Not enforced anywhere.** They appear only in seed data. Seller access comes from company membership and ownership, not from these roles. Do not gate new code on them. |

A user's role change revokes all of their sessions (`UserServiceImpl.setRole` → `TokenService.revokeAllRefreshTokensForUser`). Without this, an old access token would keep its old `role` claim for up to `JWT_ACCESS_TTL_SECONDS`. The `SecurityUtils` checks read the role from the database, so they always see the current value.

## Company Roles and Capabilities

The source of truth is `CompanyCapability.capabilitiesFor(role)`.

| Capability | OWNER | MANAGER | EMPLOYEE | Typical use |
| --- | :-: | :-: | :-: | --- |
| `MANAGE_COMPANY` | ✓ | | | Company profile, team, webhooks, deletion, vendor onboarding |
| `MANAGE_PRODUCTS` | ✓ | ✓ | | Products, bundles, kits, collections, marketplace settings |
| `MANAGE_INVENTORY` | ✓ | ✓ | | Locations, stock, purchase orders, transfers |
| `MANAGE_PROMOTIONS` | ✓ | ✓ | | Promotions, coupons, marketing workflows |
| `MANAGE_QUOTES` | ✓ | ✓ | | B2B quotes and invoices |
| `FULFILL_ORDERS` | ✓ | ✓ | ✓ | Company orders, fulfilment transitions, returns, drivers |
| `READ_PRODUCTS` | ✓ | ✓ | ✓ | Reading the company catalogue |
| `READ_ANALYTICS` | ✓ | ✓ | | Dashboards and reports |

A membership that is `PENDING` or `REVOKED` grants nothing. Role lookups are cached in Redis for 60 seconds, and `CompanyAccessService.invalidate` clears the cache when a membership changes.

## Marketplaces and Vendors

Marketplace and vendor endpoints use **ownership of the company**, not membership roles:

- **Marketplace operator.** The owner of the marketplace's company (`MarketplaceProfile.company.owner`). Operators manage payouts, SLA policies and breaches, commission policies and marketplace analytics.
- **Vendor.** The owner of the vendor's company (`MarketplaceVendor.vendorCompany.owner`). Vendors see their own sub-orders, payouts, balance, analytics and SLA metrics.
- `MANAGER` and `EMPLOYEE` members of a vendor company cannot see these views today.
- Marketplace settings (`MarketplaceServiceImpl.updateMarketplace`) only need `MANAGE_PRODUCTS`, so a marketplace's managers can change its payout schedule and hold period.

Treat both of the last two points as current behaviour, not as a pattern to copy.

A vendor-scoped resource must be matched to the marketplace in the path before anything about it is read. For example, `VendorSLAServiceImpl.resolveBreach` checks the breach's vendor against the marketplace, and `triggerManualPayout` checks the vendor before reading its balance.

## Orders That Span Companies

An order can contain items from several companies.

`orderRepository.findByIdAndProductCompanyId` matches when **any** item belongs to the company. That is right for reading a company's view of the order, but not for acting on the whole order.

**Order-level actions use `OrderService.findExclusiveCompanyOrder`**, or the private `requireExclusiveCompanyOrder` inside `OrderServiceImpl`:
- cancel, delivery slot and risk review
- pack, pickup-ready, ship and deliver
- driver assignment

These answer `404` unless every item belongs to the calling company. Shipping with `itemIds` rejects ids that are not in the order.

Two further rules:
- A driver must be an active member of the company with `FULFILL_ORDERS`.
- A pickup order's location must belong to the seller of every item.

## 403 or 404

| Situation | Response |
| --- | --- |
| Not signed in, or the token is expired or revoked | `401` |
| The caller lacks the platform role an endpoint requires | `403` |
| The caller is not an active member of the company (or not the operator of the marketplace) named in the path, or the role lacks the capability | `403` |
| The scope is accessible, but this resource id is not visible in it: another user's order, ticket, issue, device or notification; another company's order or membership; another marketplace's breach or vendor | `404`, with the same message as for a nonexistent id |
| Valid scope and resource, but the input refers to something outside it (`itemIds` from another order, a driver from another company, another seller's pickup location) | `400` |

Apply the membership check **before** loading the resource, so a non-member cannot tell existing ids (`404`) from foreign ones (`403`). Staff paths (`SecurityUtils.isStaff`) may see any resource. Their non-staff branch must still return `404` for other people's resources.

## Guest Orders

`/guest/orders/*` has no session. `GuestOrderService.requireGuest(orderId, token)` checks the `X-Order-Token` header against a stored hash and returns the guest user to act as; the normal services then check ownership. A wrong, expired, or foreign token gets the same `404` as a missing order. Never accept an email address as proof of ownership. See [ADR 0002](decisions/0002-guest-checkout-identity.md).

## Adding a Check

1. **Platform-only endpoint:** add `@RequireAuth(roles = {...})` to the controller method. If a service also needs to decide based on the role, call `SecurityUtils` with the database `User`.
2. **Company-scoped endpoint:** call `companyAccessService.require(companyId, userId, capability)` first in the service method, then load resources with a company-scoped query such as `findByIdAndCompanyId`. Use `findExclusiveCompanyOrder` for order-level actions.
3. **Customer-owned resource:** load it with an owner-scoped query (`findByIdAndUserId`). Do not use `findById` followed by a comparison that throws `403`.
4. **Marketplace or vendor resource:** check the operator or vendor owner, then confirm that the resource belongs to the marketplace in the path before reading anything else about it.
5. **Tests:** add a negative integration test in which a legitimate member of company A sends company B's id through A's own path, as well as the usual stranger case. Assert that nothing changed.

## Frontend Gating

`components/admin/adminNav.ts` mirrors these rules for the seller workspace:
- Company items list the capabilities that unlock them.
- Platform items list the roles that unlock them.

`AdminShell` resolves the current path to its nav item (`adminItemForPath`). It renders an access-denied state, instead of the page, when `canAccessAdminPath` is false. That covers deep links to hidden pages, and anyone without a company or staff role who opens `/admin`. While company capabilities load, capability-gated pages show a spinner rather than their content.

## Regression Tests

| Area | Tests |
| --- | --- |
| Company orders across tenants, mixed-vendor fulfilment, driver eligibility, team membership ids | `CompanyTenantIsolationIT` |
| Customer orders and sub-resources of another user | `OrderIT`, `OrderSseIT`, `OrderStatusHistoryIT`, `ShippingRateIT` |
| Support tickets and order issues | `SupportTicketIT`, `OrderIssueIT` |
| Returns | `ReturnIT`, `CompanyReturnIT`, `CompanyReturnLocationIT` |
| Addresses, subscriptions, devices, stock notifications | `CustomerAddressIT`, `SubscriptionIT`, `AuthTokenIT`, `StockNotificationIT` |
| Marketplace and vendor scope | `MarketplaceAnalyticsIT` (cross-marketplace breach), `VendorPayoutIT` (cross-marketplace payout), `SubOrderIT`, `CommissionPolicyIT`, `VendorAnalyticsIT` |
| Role changes | `UserAdminIT` (a demoted admin's old token is rejected) |
| Frontend gating | `adminNav.test.ts`, `AdminShell.test.tsx`, `playwright/tests/test_admin_access.py` |
