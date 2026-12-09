# Architecture

ShopWave is a modular monolith with a separate browser application. Business domains share one Spring Boot process and PostgreSQL schema, while Redis, Elasticsearch, and Kafka provide specialized infrastructure.

## System View

```mermaid
flowchart TB
    subgraph Client
        Web[React 19 + TypeScript]
    end

    subgraph Application
        API[Spring Boot REST API]
        Jobs[Schedulers and event consumers]
    end

    subgraph Data
        PG[(PostgreSQL)]
        R[(Redis)]
        ES[(Elasticsearch)]
        K[(Kafka)]
    end

    subgraph Providers
        Pay[Stripe]
        Ship[EasyPost / AfterShip]
        Files[S3-compatible storage]
        Identity[Google / Microsoft / Apple]
        Notify[SMTP / Firebase / Twilio]
    end

    Web -->|REST, SSE, WebSocket| API
    API --> PG
    API --> R
    API --> ES
    API <--> K
    Jobs --> PG
    Jobs --> R
    Jobs --> ES
    Jobs <--> K
    API --> Pay
    API --> Ship
    API --> Files
    API --> Identity
    Jobs --> Notify
```

## Frontend

The frontend is a Next.js App Router application ([ADR 0001](decisions/0001-nextjs-app-router.md)). Routes live under `frontend/src/app` in four route groups that do not appear in URLs: `(storefront)`, `(auth)`, `(account)`, and `(merchant)`. The [frontend route map](frontend-route-map.md) lists every URL and its segment. Each `page.tsx` is a thin server component that sets metadata and renders a client view from `frontend/src/views`. Views compose domain components, call the modules under `frontend/src/api`, validate forms with Zod and React Hook Form, and use TanStack Query for server state. Redux slices hold cross-cutting client state such as authentication, cart, marketplace, vendor, and loyalty context.

The root layout (`src/app/layout.tsx`) renders the Navbar, Footer, and feedback button inside the client providers (`src/app/providers.tsx`):

- `StoreProvider` creates one Redux store per browser session with `makeStore()` and seeds the configured default marketplace. It also binds the store to `src/api/authBridge.ts`, which is how the axios client and session refresh read the access token without a module-level store.
- `QueryClientProvider` uses `getQueryClient()`: a fresh client per server render and one long-lived client in the browser. `Providers` binds the browser client to `authBridge` as well, so session code can drop cached data (see [cache isolation](#frontend-session-boundary)).
- `AuthInitializer` restores the session once per page load through `refreshSession()` (`src/api/session.ts`). Refresh tokens are single-use. Within a tab every caller, including the 401 retry interceptor, shares one in-flight refresh request. Across tabs the request runs inside the Web Lock `shopwave-auth-refresh`. It does not block rendering: pages render immediately (on the server and in the browser), and `auth.sessionRestored` becomes `true` once the refresh and company lookup have settled.
- `SessionSync` listens on the `shopwave-auth` BroadcastChannel and keeps tabs in step. Its behaviour is described under [frontend session boundary](#frontend-session-boundary).
- The `(account)` and `(merchant)` layouts wrap their pages in `RequireAuth` and set `noindex`. The guard renders a spinner until `auth.sessionRestored` is `true` (always the case in server HTML, so protected shells never contain private data), then redirects visitors without an access token to `/login?next=<path and query>`. The backend authorizes every API call; the frontend role and capability checks only hide navigation. See [frontend session boundary](#frontend-session-boundary).

Unknown URLs render `src/app/not-found.tsx` with HTTP `404`.

### Cart and Checkout

- **Cart.** `hooks/useCart.ts` is the only way to read or change the cart. Guests have Redux state (`stores/cartSlice.ts`) persisted to `localStorage` (`shopwave.cart.v1`, validated with Zod on load, synced across tabs). Signed-in shoppers have the [server cart](domain-guide.md#cart), held in TanStack Query under their user id and never written to the device, so signing out clears it. The first load after signing in merges the guest cart and then removes it from the device; if that fails it stays and is retried. Account changes are optimistic and sent one at a time. `/cart` and checkout price all lines, kits included, with `POST /pricing/quote`. A line that can't be ordered, or whose price went up, blocks checkout until the shopper changes, accepts, or removes it.
- **Checkout** (`/checkout`, the `(checkout)` group: focused layout, `noindex`, open to guests). The page waits for the session restore, then shows the account form or the guest form. A guest gives a contact email (or follows "Have an account? Sign in", which returns to checkout and merges the cart) and has no saved addresses, points or store credit.
  1. Delivery (saved `/addresses` or a new address) or pickup (single-store carts only), plus coupon. Once the address is complete, `POST /checkout/shipping-rates` returns shipping options and the cheapest is preselected. The quote then includes shipping and tax, so the total shown is the one charged.
  2. `POST /orders` with an `Idempotency-Key` from `hooks/useCheckoutSubmit.ts`. The key is reused only when the outcome is unknown (no response, or `409` after a lost response) and rotated after any definite answer. See [order idempotency](domain-guide.md#order-idempotency) for what the backend does with it. It is mirrored to `sessionStorage` per cart so a reload doesn't create a second order. The ordered lines leave the cart and the URL becomes `/checkout?order=<id>`. Guests send `POST /guest/orders` instead, with the email and a captcha token fetched afresh for every attempt (a captcha works once). The email is part of the key's fingerprint. A `CAPTCHA_REJECTED` answer while an earlier attempt's outcome is unknown keeps the key. The returned access token is kept in `sessionStorage` for the tab (`lib/guestOrderToken.ts`).
  3. Payment and confirmation (`components/checkout/OrderPayment.tsx`). What the page shows comes only from `GET /orders/{id}/payment-status` (or the guest equivalent), polled by `hooks/usePaymentStatus.ts`: every 2.5 s right after paying or while `PROCESSING`, every 15 s while waiting for the buyer, and not at all once the outcome is final. Query parameters such as `?placed=1` decide nothing. `PENDING` and `FAILED_RETRYABLE` show the Stripe Payment Element (`PaymentPanel`) and the hold expiry. `PROCESSING` hides the form so the buyer can't pay twice. `SUCCEEDED` thanks the buyer and reports whether the receipt has been sent. `UNDER_REVIEW` explains the security check. `EXPIRED`, `FAILED`, `CANCELLED` and `REFUNDED` say nothing was charged (or that it was refunded), and `REFUND_PENDING` that the refund is still on its way (polled every minute); signed-in buyers can put the non-bundle items back in their cart. Stripe redirects (3-D Secure, bank apps) return to `/orders/<id>`, or `/guest/orders/<id>` for guests. Unpaid `RESERVED` orders, including B2B immediate-payment quotes, can also be paid from the order page, which uses the same status for its "confirming" and "declined" notices.
- **Guest order page** (`/guest/orders/<id>`, `noindex`, `no-referrer`). Emailed links carry the token in the fragment (`#token=…`), which never reaches a server; the page moves it into `sessionStorage` and removes it from the address bar. It polls instead of using the SSE stream, which needs an account. Without a token, or with one the backend rejects (`404`), it offers to email a new link (`POST /guest/orders/resend-link`, captcha, always `202`). The buyer can cancel while the order is `RESERVED`, `PAID` or `PACKED`.
- **Risk step-up.** A `VERIFY` decision returns `428`; `RiskEngineImpl` emails a dedicated "Confirm your ShopWave order" link to `/checkout?stepUpToken=…` (`EmailVerificationService.initiateCheckoutStepUp`, same single-use token store). Checkout saves the form and the agreed total on this device for 30 minutes, and the link restores it and resubmits with `riskVerificationToken` under a new idempotency key. The buyer can also paste the link. `BLOCK` creates the order as `UNDER_REVIEW`, which checkout shows as under review. The step-up panel has its own form, so it sits outside the checkout form.

### Server Rendering and Caching

Public storefront pages render their content on the server, so the HTML is useful before (and without) JavaScript:

| Route | Rendering | Server-prefetched data |
| --- | --- | --- |
| `/` | ISR, 60 s | Featured collections |
| `/browse` | Per request (query-driven) | Catalog search results for the URL filters |
| `/products/[id]` | ISR on demand, 60 s | Product; also emits `Product` JSON-LD |
| `/c/[id]` | Per request (query-driven) | Public company profile, first catalog page, first announcements page |
| `/collections/[slug]` | ISR on demand, 60 s | Collection, members, and member products |
| `/kits/[companyId]/[kitId]` | ISR on demand, 60 s | Kit |
| `/lists/public/[slug]` | ISR on demand, 60 s (`noindex`) | Shared list |

How it fits together:

- **Server reads** go through `src/api/server/`. `serverGet()` calls `API_INTERNAL_URL` directly with `fetch` and the Next.js data cache (`revalidate: 60`). It never forwards cookies or `Authorization`, so server HTML and cached responses can only contain public data. Per-user data, such as follow status, price watches, back-in-stock subscriptions, and loyalty balances, loads in the browser after hydration.
- **Hydration.** Each page seeds its data into TanStack Query with `Hydrate` (`src/api/server/hydrate.tsx`) under the same keys the client view queries. The keys live in `src/api/keys.ts`; URL filters are parsed by `src/lib/catalogParams.ts` on both sides. The view renders that data immediately and refetches it in the background once it is stale.
- **Failures.** A missing or malformed entity (backend `404` or `400`) renders `src/app/(storefront)/not-found.tsx` with HTTP `404`. Any other backend failure renders the page without prefetched data, and the view retries in the browser.
- **No streaming fallbacks.** These routes deliberately have no `loading.tsx`, so the response waits for the data. That keeps the content in the initial HTML and keeps the `404` status code.
- **Metadata.** `generateMetadata` sets the title, description, canonical URL, and Open Graph tags from the same cached reads. Helpers live in `src/lib/seo.ts`. `/browse` and `/c/[id]` are `noindex` when free-text, price, or in-stock filters are present. Hidden products (`listed=false`, still buyable by direct link) render with `noindex, follow` and no JSON-LD. `robots.txt` (`src/app/robots.ts`) disallows account, merchant, auth and `/revalidate` prefixes and points to `/sitemap.xml`.
- **Sitemap.** `src/app/sitemap.ts` renders per request from the backend's sitemap feeds (`/marketplaces/{id}/sitemap/products|collections`), which list only publicly reachable URLs; the feed reads are cached for an hour under the `sitemap` tag, which `/revalidate` also expires whenever it receives a `product:` or `collection:` tag, so published, hidden and deleted URLs show up on the next request. One file, capped at 45,000 URLs. A failed feed drops only its own entries.
- **On-demand revalidation.** Product, collection and featured-collection reads carry cache tags (`product:<id>`, `collection:<slug>`, `collections:featured`; see `storefrontTags`). After a change the backend POSTs the tags to `POST /revalidate` (`src/app/revalidate/route.ts`) with `x-revalidate-secret`. The route checks the secret in constant time, accepts only those tag shapes, and expires them immediately (`revalidateTag(tag, { expire: 0 })`). Product events come from `StorefrontRevalidationConsumer` on `product-events`; collection edits post after commit. The 60 s ISR window remains the backstop when a call fails or the secret is unset.
- **Motion.** Server-rendered content must stay visible without JavaScript. `useAnims` returns visible "hidden" variants until the first hydration completes (`src/hooks/useHydrated.ts`), so only content mounted afterwards plays entrance animations.
- **Deterministic text.** Text rendered on the server must not depend on the server's locale, time zone, or clock. Use `src/lib/format.ts` (fixed `en-US` locale, UTC calendar dates), and render clock-dependent labels only after hydration (`useIsClient`).
- **Marketplace.** Catalog pages read `DEFAULT_MARKETPLACE_ID` on the server. Pages prerendered at build time also read it during the build.

The browser always calls same-origin `/api/*`. A rewrite in `frontend/next.config.ts` forwards those requests to `API_INTERNAL_URL` (default `http://localhost:8090`). This keeps the host-only refresh cookie working and avoids CORS. `npm run dev` serves the frontend on port `3090`. The production image runs the Next.js standalone server (`node --require ./forwarded-for.cjs server.js`) on port `3000` as a non-root user, with a `/healthz` liveness route that sits outside the `/api` rewrite.

Two settings in `next.config.ts` keep real-time traffic working through the rewrite:

- **`compress: false`.** Next.js compression also applies to proxied responses, and it buffered the order-tracking Server-Sent Events until the stream closed. Compress at the edge proxy or CDN instead, and exempt `text/event-stream`.
- **`experimental.proxyTimeout: 60000`.** This is the idle timeout for proxied API requests, the same as the previous Nginx `proxy_read_timeout`. SSE heartbeats arrive every 25 seconds, so streams stay open.

WebSocket upgrades for STOMP at `/api/ws/delivery` pass through the rewrite and are not subject to the timeout.

## Backend

The backend follows controller → service → repository boundaries:

- Controllers under `backend/controllers/impl` own HTTP mapping and input validation.
- Services under `backend/services` enforce business rules and transaction boundaries.
- Repositories persist JPA models to PostgreSQL.
- DTOs form the HTTP contract; controllers should not expose JPA entities.
- Cross-cutting packages provide security, retry, caching, validation, logging, and response wrapping.

The servlet context path is `/api`, so a controller mapping such as `/orders` is served at `/api/orders`.

## Data Responsibilities

### PostgreSQL and Flyway

PostgreSQL is the source of truth for users, products, inventory, orders, payments, and other business state. Flyway migrations in `backend/src/main/resources/db/migration` own the schema. Hibernate validates mappings at startup and must not create or update tables.

Order and inventory paths favor consistency. Mutations use transactions, entity versions or database locks, idempotency mechanisms, and compensating behavior where an external payment or fulfillment step can fail.

### Redis

Redis is used for caches, rate limits, short-lived reservations, distributed locks, and coordination. It is not the source of truth for inventory or orders. Write paths must retain database correctness when cached data is absent or stale.

### Elasticsearch

Elasticsearch serves catalog search and suggestions. Every change that affects a product or bundle document — whether or not the product is listed on a marketplace, and including variant, image, stock, promotion and vendor-status changes — writes a `search_index_outbox` row in the same PostgreSQL transaction. `SearchOutboxRelay` publishes pending rows to `product-events`/`bundle-events`, and the batch indexing consumer re-reads the current rows and writes (or removes) the documents before committing its offsets. Because the consumer is state-based, redelivered, duplicated or reordered events are harmless. Indexing is asynchronous and can lag behind PostgreSQL briefly, so the company product listing reads PostgreSQL unless a free-text query is supplied. Failed writes land in `indexing_failures` for bounded retries; bulk reindex uses bounded workers, and the index uses versioned aliases.

### Kafka

Kafka carries activity, product, bundle, email, import, loyalty, fulfillment, announcement, notification, and outbound-webhook events. Topic names are configured centrally in `application.properties`. Consumers must be idempotent, and several flows provide dead-letter topics for failed work.

## Consistency Boundaries

| Concern                     | Strategy                                                                                          |
| --------------------------- | ------------------------------------------------------------------------------------------------- |
| Checkout, orders, inventory | PostgreSQL transactions and locking; revalidate stock at mutation time                            |
| Catalog reads               | Cache-aside and search indexes; brief staleness is acceptable                                     |
| Search                      | PostgreSQL is authoritative; Elasticsearch is a read projection                                   |
| Notifications and activity  | Asynchronous Kafka processing; retries and dead-letter handling                                   |
| External providers          | Timeouts, retries, circuit breakers, idempotency, or compensating actions according to the domain |

## Authentication and Authorization

Successful authentication returns a short-lived access token for the `Authorization: Bearer` header and uses an HttpOnly refresh-token cookie. The Spring Security filter parses JWTs, while domain annotations and method security enforce access rules. The global HTTP rule permits requests through so controller/service-level policies and public endpoints can coexist.

OAuth verification supports Google, Microsoft, and Apple configuration. Every OAuth ID token must carry a single-use nonce issued by the backend. Authentication also includes configurable rate limits, login lockout, device verification, password hashing, captcha verification, and optional risk step-up flows.

Sign-ins create **sessions** (`TokenService`). A session id survives refresh rotation and is carried in each access token's `sid` claim. `JwtConfiguration` (REST) and `WebSocketAuthChannelInterceptor` (STOMP) both authenticate through `TokenService.authenticateAccessToken`, which checks four things in turn:

1. the signature and expiry;
2. the logout blacklist;
3. the session-revocation marker;
4. a per-user not-before watermark, for tokens without a `sid`.

Replaying a spent refresh token outside a short grace window revokes its session. See [Sessions](api-guide.md#sessions).

### Frontend Session Boundary

The browser holds the access token in memory only. The refresh token lives in the `refreshToken` cookie, which is HttpOnly, host-only and `SameSite` (`Strict` by default), and it is **single-use**: every refresh consumes it and sets a replacement. The frontend therefore never refreshes on the server. The boundary has four layers ([ADR 0001](decisions/0001-nextjs-app-router.md#auth-boundary)):

1. **`frontend/src/proxy.ts` (optimistic).** For protected paths it returns `307` to `/login?next=<path and query>` when the `refreshToken` cookie is absent. It never calls the backend or reads the cookie's value.
   - The protected prefixes live in `src/lib/routes.ts`: `/account`, `/admin`, `/b2b`, `/dashboard`, `/feed`, `/feedback`, `/following`, `/lists` except `/lists/public/`, `/loyalty`, `/orders`, and `/price-watches`.
   - The proxy matcher repeats these prefixes as literals, and a unit test keeps the two in sync.
2. **`RequireAuth` (authoritative in the frontend).** It waits for the browser's session restore, then sends visitors without a valid session (missing, expired, or revoked cookie) to `/login?next=…`. Protected HTML is only a spinner, so it never contains private data.
3. **Login page.** After a password, Google or Microsoft sign-in it navigates to `next`. It also navigates there immediately when a session is already restored. `next` must pass `safeNextPath()` (`src/lib/safeRedirect.ts`): only same-origin relative paths are honoured, and absolute, protocol-relative, backslash, control-character, and `/login`/`/auth/*` values fall back to `/` (`DEFAULT_AFTER_LOGIN`).
4. **Backend.** It authorizes every API call. Roles, company membership, and tenant scope are never decided by the frontend.

#### Session lifecycle in the browser

- **Only `401` refreshes.** The axios interceptor refreshes and retries once on `401`. A `403` is a permission decision and is returned as is; refreshing would burn a single-use token for nothing. `/auth/*` calls are never retried, so a failed login keeps its error envelope. The order SSE stream refreshes once on `401` and then reopens.
- **Ending a session** (`endSession()` in `src/api/session.ts`) clears the credentials. If someone was signed in, it also clears every cached query and mutation. Logout calls it and tells the other tabs. A failed refresh calls it without telling them, because one tab's failure says nothing certain about the others. An anonymous visitor's cache holds only public, server-hydrated data and is kept.
- **Cross-tab sync.** `SessionSync` acts on two messages from other tabs:
  - `signed-out`: the session ends in this tab too, so protected pages go to `/login?next=…`.
  - `signed-in` for a different user, or while this tab is anonymous: the tab restores the session from the shared cookie and reloads the company membership.
  Messages never carry tokens.
- **User switch.** The access token's `sub` is kept as `auth.userId`. When a sign-in or refresh yields a different user than the one cached in the tab, `switchUserData()` wipes and refetches every query, so nothing of the previous user stays on screen. `clear()` alone would leave mounted components showing their last result.
- **OAuth popups** (`useOAuthPopup`). They follow the nonce flow in the [API guide](api-guide.md#oauth-sign-in), plus three browser-side checks: a random `state`, the provider name, and the popup's window identity. The `/auth/google` and `/auth/microsoft` callback pages scrub the token fragment from history before posting it to the opener. Opened directly, they discard it. Apple sign-in is backend-only.
- **Headers** (`next.config.ts`):
  - `Content-Security-Policy: frame-ancestors 'none'`, `X-Frame-Options: DENY` and `X-Content-Type-Options: nosniff` on every route.
  - `Referrer-Policy: no-referrer` on routes whose URL can carry a token: `/auth/*`, `/verify-email`, `/verify-device` and `/reset-password`.
  - `strict-origin-when-cross-origin` everywhere else.
  - A full CSP is not configured yet.

Because the cookie is `SameSite=Strict`, a top-level navigation from another site does not carry it. Examples are the Stripe Checkout or Billing Portal return to `/account` and links in emails. The proxy sends such a visit to `/login?next=…`. The login page's same-site refresh then succeeds and returns the user to `next` without asking for credentials. Do not relax `SameSite` to avoid this extra hop. CSRF protection has two layers: `SameSite=Strict` and the `@CsrfGuarded` header/origin check on every cookie-authenticated endpoint ([CSRF protection](api-guide.md#csrf-protection-for-cookie-endpoints)).

## Runtime Profiles and Seed Data

`SPRING_PROFILES_ACTIVE` defaults to `dev`. Components annotated with `@Profile("dev")` seed demonstration data in that profile. A deployment must set its intended profile explicitly and provide production secrets; it must not rely on local defaults.

## Design Constraints

- Add schema changes through a new Flyway migration; never edit an applied migration.
- Keep controllers thin and map entities to DTOs.
- Keep server state in TanStack Query rather than duplicating it into component state.
- Preserve idempotency for retried commands and event consumers.
- Treat Redis, Elasticsearch, and Kafka as supporting systems rather than replacements for PostgreSQL business state.
- Build frontend UI from the semantic tokens and primitives in the [frontend design system](../frontend/DESIGN.md) so it works in light and dark mode, and respect reduced-motion preferences.
