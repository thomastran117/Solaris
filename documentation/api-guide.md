# API Guide

ShopWave exposes a JSON REST API from the Spring Boot application. This guide documents shared contracts and stable endpoint families. Controller mappings and DTOs remain the source of truth for individual fields.

## Base URLs

| Environment                                   | Base URL                    |
| --------------------------------------------- | --------------------------- |
| Complete Docker stack through the frontend    | `http://localhost:3000/api` |
| Backend directly                              | `http://localhost:8090/api` |
| `npm run dev` frontend (Next.js rewrite)      | `http://localhost:3090/api` |

All backend controller paths are relative to the `/api` servlet context. There is no generated OpenAPI or Swagger endpoint configured in the current build.

## Health Check

`GET /api/health` is public and returns plain text:

```text
OK
```

It is intentionally not wrapped in the JSON response envelope because it uses a string converter.

## Authentication

Local login, signup, verification, OAuth, refresh, logout, and device operations are under `/api/auth`.

- Access tokens are returned to the client and sent as `Authorization: Bearer <token>`.
- Refresh tokens are stored in an HttpOnly cookie named `refreshToken`.
- `POST /auth/refresh` consumes the cookie and sets a replacement. Refresh tokens are single-use.
- `POST /auth/logout` ends the session behind the cookie and blacklists the presented access token.
- Protected controller methods use `@RequireAuth`, optionally with allowed roles.
- Company- and vendor-scoped services also verify membership and role within the requested resource. See [Authorization](authorization.md) for the role and capability matrix and the `403`/`404` convention. In short: a scope you cannot access is `403`, and a resource you cannot see inside an accessible scope is `404`.

### Sessions

Each sign-in (password, device verification, or OAuth) starts a **session** with a random id. The id survives refresh-token rotation and is embedded in every access token as the `sid` claim.

- Refresh tokens and blacklisted access tokens are stored in Redis only as SHA-256 hashes.
- A consumed refresh token leaves a "spent" marker. Presenting it again within `JWT_REFRESH_REUSE_GRACE_SECONDS` (default 10) is treated as a benign race: the request gets `401`, and the session is kept. Presenting it after that window is treated as theft. The whole session is revoked and the event is audited as `REFRESH_REUSE_DETECTED`.
- Revoking a session also rejects its outstanding access tokens straight away, rather than when they expire. Revoking every session of a user, for example after a password change, does the same for access tokens without a `sid`.
- The cookie's `Max-Age` equals `JWT_REFRESH_TTL_SECONDS`. Its `Path` is `/`, because the frontend proxy checks whether the cookie is present on page routes. There is no `__Host-` prefix, because that prefix requires `Secure`, which local HTTP development turns off.

### CSRF Protection for Cookie Endpoints

Endpoints authenticated by the `refreshToken` cookie rather than a Bearer token carry `@CsrfGuarded`. Today these are `/auth/refresh` and `/auth/logout`. Such an endpoint rejects the request with `403` and code `CSRF_REJECTED` unless:

- it sends `X-Requested-With: XMLHttpRequest`, which a cross-site page cannot add without a CORS preflight;
- it does not send `Sec-Fetch-Site: cross-site`;
- any `Origin` header it sends is listed in `CORS_ALLOWED_ORIGINS`.

The frontend's API client sends the header on every request. This protection holds even where `COOKIE_SAME_SITE` is relaxed to `Lax` for local HTTP.

### OAuth Sign-In

The browser runs the provider's ID-token flow in a popup and posts the resulting token to `POST /auth/google`, `/auth/microsoft` or `/auth/apple` as `{"idToken": "…"}`. Each ID token must be bound to a sign-in this server started:

1. `POST /auth/oauth/nonce` with `{"provider": "google" | "microsoft" | "apple"}` returns `{"nonce": "…", "expiresIn": 600}`, sent with `Cache-Control: no-store`. It is rate-limited per IP.
2. The browser passes the nonce to the provider's authorize request, together with a random `state` that it checks itself.
3. After verifying the token's signature, audience and issuer, the backend requires the token's `nonce` claim to match an outstanding nonce for the same provider and consumes it.

A missing, expired, reused, or cross-provider nonce returns `401` with code `OAUTH_NONCE_INVALID`. The client should request a new nonce and start again. A replayed or injected ID token therefore cannot sign anyone in.

The login request contract is:

```json
{
  "email": "alice@example.com",
  "password": "Password123!",
  "captcha": "<provider-token>"
}
```

All three values are required. The captcha value must be obtained through the configured frontend/provider flow; do not use a placeholder outside mocked tests.

### Account Recovery and Security

| Endpoint | Auth | Behaviour |
| --- | --- | --- |
| `POST /auth/verify` | Public | Redeems an email-verification link. Body `{"token": "…"}` (preferred) or the legacy `?token=` query |
| `POST /auth/verify-device` | Public | Redeems a device-verification link and signs the device in. Body or query token |
| `POST /auth/verify/resend` | Public | `{"email", "captcha"}`. Emails a new verification link if the account is still pending. Always `202` |
| `POST /auth/password/forgot` | Public | `{"email", "captcha"}`. Emails a reset link if the account is accessible. Always `202` |
| `POST /auth/password/reset` | Public | `{"token", "password"}`. Sets the password and signs out **every** session |
| `POST /auth/password/change` | Bearer | `{"currentPassword", "newPassword"}`. Signs out every *other* session |
| `GET /auth/sessions` | Bearer | The caller's sessions (`id`, `browser`, `os`, `deviceType`, `ipAddress`, `createdAt`, `lastUsedAt`, `current`), most recent first |
| `DELETE /auth/sessions/{id}` | Bearer | Signs out one of the caller's sessions. Another user's id returns `404` |
| `POST /auth/sessions/revoke-others` | Bearer | Signs out every session except the caller's |
| `DELETE /auth/devices/{id}` | Bearer | Forgets a trusted device and signs out its sessions |

The resend and forgot endpoints:
- are rate-limited per IP and per email;
- require a captcha;
- answer the same way whether or not an account exists.

**One-time links.** Verification, device and reset links carry single-use tokens. The tokens are stored only as hashes, scoped to their purpose (a verification token cannot reset a password), and expire as follows:
- `EMAIL_VERIFICATION_TTL_SECONDS` for verification links;
- `DEVICE_VERIFICATION_TTL_SECONDS` for device links;
- `PASSWORD_RESET_TTL_SECONDS` (30 minutes by default) for reset links.

A failed redemption tells the user why:

| Code | Meaning |
| --- | --- |
| `TOKEN_EXPIRED` | Issued, but its lifetime ran out. Offer to send a new link. |
| `TOKEN_USED` | Already redeemed. |
| `TOKEN_INVALID` | Never issued, mistyped, or meant for another purpose. |

All three return `400`. Reset emails put the token in the URL fragment (`/reset-password#token=…`), so it never reaches a server log. A reset link is bound to the password it was issued against: once the password changes (by any reset link or a signed-in change), every other outstanding reset link returns `TOKEN_INVALID`.

**Account status errors.** These are only returned after the password has been verified, so they reveal nothing to someone without it:

| Code | Status | Meaning |
| --- | --- | --- |
| `ACCOUNT_PENDING_VERIFICATION` | `403` | The email address is not verified yet |
| `ACCOUNT_SUSPENDED` | `403` | The account is suspended |
| `ACCOUNT_DELETED` | `403` | The account is deleted |
| `CURRENT_PASSWORD_INCORRECT` | `403` | A password change supplied the wrong current password |
| `PASSWORD_NOT_SET` | `400` | A password change on an account that only signs in with Google, Microsoft or Apple. Use the forgot-password flow to set a password |
| `ACCOUNT_LOCKED` | `429` | Too many failed sign-ins for the email. Sent with a `Retry-After` header and `details.retryAfterSeconds` |

## Response Envelope

JSON controller responses are wrapped consistently:

```json
{
  "success": true,
  "message": "OK",
  "data": {},
  "error": null,
  "meta": null
}
```

Creation and accepted responses use messages such as `Created` or `Accepted`. Paginated responses put the item collection in `data` and pagination fields in `meta`:

```json
{
  "success": true,
  "message": "OK",
  "data": [],
  "error": null,
  "meta": {
    "page": 0,
    "size": 20,
    "totalElements": 0,
    "totalPages": 0,
    "hasNext": false,
    "hasPrevious": false
  }
}
```

Cursor pagination uses `nextCursor` and `hasMore` instead of page totals.

## Errors

Handled failures use the same top-level shape:

```json
{
  "success": false,
  "message": "Validation failed",
  "data": null,
  "error": {
    "code": "VALIDATION_ERROR",
    "details": {
      "email": ["Invalid email format"]
    }
  },
  "meta": null
}
```

Common stable codes include `VALIDATION_ERROR`, `MISSING_PARAM`, `INVALID_PARAM`, `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND`, `METHOD_NOT_ALLOWED`, and `INTERNAL_ERROR`. Domain exceptions add their own codes and may provide structured details. Clients should branch on `error.code` rather than parse the human-readable message.

## Major Endpoint Families

| Area                       | Representative path                                 | Notes                                                        |
| -------------------------- | --------------------------------------------------- | ------------------------------------------------------------ |
| Authentication             | `/auth/*`                                           | Login, signup, verification, OAuth, refresh, logout, devices |
| Public marketplace catalog | `/marketplaces/{marketplaceId}/catalog/*`           | Feed, products, compare, product detail, storefronts         |
| Companies                  | `/companies/*`                                      | Public profiles and protected company management             |
| Company products           | `/companies/{companyId}/products/*`                 | Catalog CRUD and product sub-resources                       |
| Orders                     | `/orders/*`                                         | Customer order lifecycle, rates, delivery, stream, tracking  |
| Cart                       | `/cart/*`                                           | The signed-in buyer's own cart                               |
| Checkout                   | `/checkout/shipping-rates`                          | Shipping prices for a cart, before ordering                  |
| Payment status             | `/orders/{id}/payment-status`                       | What happened to an order's payment, for the confirmation page |
| Guest orders               | `/guest/orders/*`                                   | Orders without an account, by access token                   |
| Company fulfillment        | `/companies/{companyId}/orders/*`                   | Merchant actions, risk review, driver assignment             |
| Vendor sub-orders          | `/vendors/{vendorId}/sub-orders/*`                  | Multi-vendor fulfillment and commissions                     |
| Inventory                  | `/companies/{companyId}/inventory/*`                | Locations, stock, adjustments, transfers                     |
| Purchasing                 | `/companies/{companyId}/purchase-orders/*`          | Purchase-order workflow                                      |
| Returns                    | `/orders/{orderId}/returns`                         | Customer return creation and lookup                          |
| Subscriptions              | `/subscriptions/*`                                  | Payment methods and recurring-order lifecycle                |
| Loyalty                    | `/loyalty/*` and `/companies/{companyId}/loyalty/*` | Customer balances and company policies                       |
| Gift cards                 | `/gift-cards/*`                                     | Redemption, balance, listing, and voiding                    |
| B2B quotes                 | `/b2b/quotes/*`                                     | Buyer quote lifecycle                                        |
| Support                    | `/support/tickets/*`                                | Tickets, messages, assignment, status, and priority          |
| Webhooks                   | `/companies/{companyId}/webhooks/*`                 | Registration, verification, delivery history, disable        |

See the [domain guide](domain-guide.md) for the corresponding frontend and backend areas.

## Representative Requests

Public product detail:

```bash
export MARKETPLACE_ID="<marketplace-uuid>"
export PRODUCT_ID="<product-uuid>"
curl "http://localhost:8090/api/marketplaces/$MARKETPLACE_ID/catalog/products/$PRODUCT_ID"
```

Marketplace catalog search (newest first):

```bash
curl "http://localhost:8090/api/marketplaces/$MARKETPLACE_ID/catalog/products?q=lamp&sort=createdAt&direction=desc"
```

### Catalog Sorting

`GET /marketplaces/{marketplaceId}/catalog/products` and `GET /companies/{companyId}/catalog/search` accept `sort` and `direction` (`asc` or `desc`, default `desc`).

| `sort`                | Order                                                                                                |
| --------------------- | ---------------------------------------------------------------------------------------------------- |
| `relevance` (default) | Search score, including merchandising pins and boosts; ties are newest first. `direction` is ignored |
| `createdAt`           | Product creation time                                                                                |
| `price`               | Base price                                                                                           |
| `stock`               | On-hand stock; products without tracked stock sort last                                              |
| `name`                | Product name                                                                                         |

Any other `sort` value returns `400 VALIDATION_ERROR`. Field sorts use the search score as a tie-breaker.

Both catalog searches also accept:

| Parameter | Rule |
| --------- | ---- |
| `minPrice`, `maxPrice` | Decimal and `>= 0`. A non-number returns `400 INVALID_PARAM`; a negative value returns `400 VALIDATION_ERROR`; `minPrice > maxPrice` returns `400`. |
| `inStock` | `true` keeps only products that can be bought now: purchasable, and with stock (or untracked stock, or backorder) on the product or on at least one purchasable variant. Documents indexed before this flag existed are excluded until a reindex. |

`GET /marketplaces/{marketplaceId}/catalog/products/{productId}/similar?limit=1..20` (default 8) returns recommendations for a public product page: the vendor's similar products (manual relationships, pre-computed similarity, search, then featured products), restricted to listings visible on the same marketplace. It returns `404` when the source is not an `ACTIVE` listing of that marketplace.

Marketplace product responses include `listed` (`false` for products hidden from browse but buyable by direct link), `backorderEnabled`, `preorderEnabled` and `preorderExpectedDate`. Each variant carries its own `price`, `compareAtPrice`, `stock`, `purchasable`, `backorderEnabled` and pre-order fields. `preorderEnabled` (product and variant) is `true` only while the company also has pre-orders switched on, because order creation ignores item pre-order flags otherwise.

### Sitemap Feeds

Public, anonymous feeds the storefront turns into `/sitemap.xml`. They return only URLs a visitor can already open, using the same visibility rules as the detail endpoints:

| Endpoint | Entries |
| -------- | ------- |
| `GET /marketplaces/{marketplaceId}/sitemap/products?page=&size=` | `{id, lastModified}` for `ACTIVE`, marketplace-listed, `listed` products of that marketplace whose vendor is `APPROVED` (or first-party). Drafts, scheduled, discontinued, archived and hidden products are excluded. |
| `GET /marketplaces/{marketplaceId}/sitemap/collections?page=&size=` | `{slug, lastModified}` for `ACTIVE` collections of companies with an `ACTIVE`, marketplace-listed product on that marketplace (the rule the public collection page uses). |

Both return `{entries, page, size, totalPages, totalElements}` in `data` (not the `meta` pagination of list endpoints) and accept `size` up to 1000 (default 1000). An unknown marketplace returns `404`.

`POST /pricing/quote` returns an `availability` entry per request line: `{index, available, availableQuantity, reason, unitPrice, priceChanged}` with `reason` one of `NOT_PURCHASABLE`, `VARIANT_REQUIRED`, `CURRENCY_MISMATCH`, `OUT_OF_STOCK` or `INSUFFICIENT_STOCK`. Lines are products, bundles or kits (`kitId` with `kitSelections`), at most 200 per quote. The first three reasons mean the line cannot be bought at any quantity: it has no `unitPrice` and is left out of `lines` and the totals, while the rest of the cart is still priced. `priceChanged` compares `unitPrice` with the item's optional `expectedUnitPrice`, which never affects the price. For signed-in buyers `rewards` lists the points and store credit that can be used; `loyaltyPointsToRedeem` (limited to what fits) and `useStoreCredit` apply them. Stock is taken in the order that order creation takes it: identical product lines together, then bundles, then kits, each from what the earlier lines left. A sold-out line counts as available when backorder is enabled, or when pre-order is enabled on the item and the company has pre-orders switched on. It is advisory; order creation re-checks stock atomically. Like order creation, the quote accepts `ACTIVE` products that are hidden (`listed=false`). When Elasticsearch is unavailable, a company catalog request without filters falls back to a PostgreSQL listing ordered by the chosen field, or by `createdAt` for `relevance`. Filtered company requests and all marketplace requests return `503`.

The company product listing, `GET /companies/{companyId}/products`, defaults to `sort=createdAt`. It reads PostgreSQL directly unless a free-text `q` is supplied, so products are visible immediately after they are written.

### Catalog Visibility

Public catalog results are tenant-scoped and re-checked against PostgreSQL before they are returned, so a document that went stale in Elasticsearch is never served:

| Endpoint | Returns only |
| -------- | ------------ |
| `GET /marketplaces/{marketplaceId}/catalog/products` | `ACTIVE`, marketplace-listed products of that marketplace whose vendor is `APPROVED` (first-party listings without a vendor record are always included) |
| `GET /companies/{companyId}/catalog/search` | `ACTIVE`, `listed` products of that company, including the PostgreSQL fallback |

### Search Index Administration

| Endpoint | Access | Behaviour |
| -------- | ------ | --------- |
| `POST /admin/search/reindex` | `ADMIN`; 1 per hour globally | Starts a background rebuild of the product and bundle indexes from PostgreSQL into new versioned indexes, swapped in atomically. Returns `202` with `{jobId, status, mode, …}`; `409` while another job runs. |
| `GET /admin/search/reindex/{jobId}` | `ADMIN` | Job status: `RUNNING`, `COMPLETED` or `FAILED`, documents written per index, aggregates replayed after the swap, replayed aggregates `deferred` to the retry scheduler, and the error on failure. Kept for 24 hours. |
| `GET /admin/search/failures?status=` | `ADMIN` | Paged `indexing_failures` rows (`PENDING` or `EXHAUSTED`), newest first. |
| `POST /admin/search/failures/{id}/retry` | `ADMIN`; 60 per minute | Re-drives one failure; `resolved=false` puts it back in automatic retries. |
| `POST /companies/{companyId}/products/reindex` | `MANAGE_PRODUCTS`; 1 per 10 minutes per company | Re-queues the company's products and bundles and removes its orphaned documents. Returns `202`. |

Authenticated order list:

```bash
curl -H "Authorization: Bearer $SHOPWAVE_ACCESS_TOKEN" \
  http://localhost:8090/api/orders
```

PowerShell equivalent:

```powershell
$headers = @{ Authorization = "Bearer $env:SHOPWAVE_ACCESS_TOKEN" }
Invoke-RestMethod http://localhost:8090/api/orders -Headers $headers
```

IDs are domain-specific and may be UUIDs or numeric values. Confirm the relevant controller and DTO before scripting a workflow.

## Streaming and WebSockets

`GET /api/orders/{id}/stream` produces server-sent events for order updates. Delivery tracking also includes WebSocket support and authenticated channel interception. Streaming consumers must handle reconnects, expired access tokens, duplicate events, and terminal order states.

## Versioning and Compatibility

The API is not currently exposed under a versioned path. Treat DTO and route changes as compatibility-sensitive:

- Prefer additive response changes.
- Coordinate request or enum changes with the frontend API client and Zod schemas.
- Preserve documented error codes.
- Update this guide and affected integration tests with any shared contract change.
