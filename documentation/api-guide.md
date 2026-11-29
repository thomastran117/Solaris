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

Any other value that passes the `^[a-zA-Z.]+$` format check is treated as `relevance`; values that fail it return `400`. Field sorts use the search score as a tie-breaker. When Elasticsearch is unavailable, a company catalog request without filters falls back to a PostgreSQL listing ordered by the chosen field, or by `createdAt` for `relevance`. Filtered company requests and all marketplace requests return `503`.

The company product listing, `GET /companies/{companyId}/products`, defaults to `sort=createdAt`. It reads PostgreSQL directly unless a free-text `q` is supplied, so products are visible immediately after they are written.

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
