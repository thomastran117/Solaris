# Operations and Troubleshooting

This guide covers local and development operations. The repository does not define a production platform, backup policy, SLA, or release process.

## Health and Service State

Check the public backend probe:

```powershell
Invoke-WebRequest http://localhost:8090/api/health
```

A healthy application responds with HTTP 200 and `OK`. This proves the web process is responding; use Compose health and logs to investigate its dependencies:

```powershell
docker compose ps
docker compose logs --tail 200 backend
docker compose logs --tail 200 postgres
docker compose logs --tail 200 redis
docker compose logs --tail 200 elasticsearch
docker compose logs --tail 200 kafka
```

Follow a service during reproduction with `docker compose logs -f <service>`.

### Frontend

The frontend container runs the Next.js standalone server on port `3000` and defines a Docker `HEALTHCHECK` against `/healthz`:

```powershell
Invoke-WebRequest http://localhost:3000/healthz   # {"status":"ok"}
docker inspect -f "{{.State.Health.Status}}" shopwave-frontend
docker compose logs --tail 200 frontend
```

`/healthz` does not call the backend. When the API is unavailable, storefront pages still render without prefetched data, and the browser retries. Server-side fetch failures are logged with the `[ssr]` prefix.

Several values are compiled in when the image is built. Rebuild it (`docker compose up --build frontend`) after changing `NEXT_PUBLIC_*`, `API_INTERNAL_URL`, or `DEFAULT_MARKETPLACE_ID`. The last two are also read at runtime by server rendering.

#### Client IP addresses behind the frontend

Per-IP rate limits need each visitor's own address, but proxied API calls reach the backend from the frontend container. Two parts work together:

- The frontend server preloads `server/forwarded-for.cjs`, which appends the address that connected to it to `X-Forwarded-For`. Next.js alone passes on whatever the visitor sent. Keep `--require ./forwarded-for.cjs` if you start `server.js` yourself.
- The backend believes `X-Forwarded-For` only from `TRUSTED_PROXIES`. It reads the list from the right, skips trusted proxies, and takes the first other address. Entries a visitor makes up end up further left and are ignored.

Compose trusts only the `frontend` service. Without `TRUSTED_PROXIES` the header is ignored, and all visitors behind one frontend share a limit.

Never trust a proxy that does not append the connecting address, or a range that includes other callers. With Docker, requests to the published backend port arrive from the network's gateway, so do not trust the whole network. If another proxy or load balancer sits in front of the frontend, add its address too, otherwise its address counts as the visitor. Pages rendered on the server call the API from the frontend's own address.

#### Receipts stuck in the outbox

Receipts that Kafka has not accepted stay in `order_email_outbox` with `sent_at` empty, and are retried with backoff up to an hour. After five failed attempts each try is logged at WARN as `[ORDER EMAIL]`. To see the backlog:

```sql
select type, count(*), max(attempts), min(created_at) from order_email_outbox where sent_at is null group by type;
```

`ORDER_EMAIL_RELAY_ENABLED=false` stops the relay; queued receipts go out once it is back on.

## Database Migrations

Flyway is the only schema owner. Migrations live in:

```text
backend/src/main/resources/db/migration
```

To change the schema:

1. Identify the highest committed version.
2. Add `V<next>__<description>.sql` using a stable, descriptive name.
3. Update JPA mappings and repositories in the same change.
4. Start against a clean PostgreSQL database and run the affected integration tests.
5. Verify Hibernate completes `ddl-auto=validate`.

Never edit an applied migration, including `V1__baseline.sql`. Flyway records checksums, and changing history breaks existing databases. Never switch Hibernate to `update` to conceal a missing migration.

The application enables Flyway validation, disables automatic baselining, and disables Flyway clean. These safeguards are intentional.

## Resetting Local State

Restart containers while preserving state:

```powershell
docker compose restart
```

Rebuild application images:

```powershell
docker compose up --build -d backend frontend
```

Delete all Compose-managed local data and recreate the stack:

```powershell
docker compose down -v
docker compose up --build
```

The `-v` command permanently removes this Compose project's PostgreSQL, Redis, Elasticsearch, and Kafka volumes. Use it only for disposable local data.

## Search Troubleshooting

PostgreSQL is authoritative; Elasticsearch is a derived read model.

- Confirm Elasticsearch is healthy before debugging application indexing.
- Inspect backend logs for `[SEARCH OUTBOX]`, `[SEARCH INDEX]`, `[SEARCH RETRY]`, and `[SEARCH DRIFT]` messages.
- Check `ES_HOST`, `ES_PORT`, `ES_SCHEME`, and credentials.
- Use the product reindex administration path only with an authorized account and after understanding the workload.
- A search miss immediately after a write can be eventual-consistency delay rather than lost database data.
- New fields added to a search document class are applied to the live index at startup. Run `POST /admin/search/reindex` once with an admin account to backfill them on existing documents; until then, catalog sorts on the new fields still succeed and place documents that lack the field last, and documents without `vendorActive` are treated as active. If the startup log reports that the current mapping could not be applied, the same endpoint rebuilds into a freshly mapped index.
- `IndexVersionManager` alone creates the product and bundle indexes; Spring Data's automatic index creation is disabled for them. With versioning disabled, create the indexes yourself (with the analyzers from `SearchIndexSettings`) before the first write.

### Index change pipeline and failure remediation

Every change that affects a search document — product and bundle edits, variants, images, attributes, stock movements, promotion rules, vendor status and company renames — writes a row to `search_index_outbox` in the same transaction. The relay publishes pending rows to `product-events`/`bundle-events` and marks them published; the indexing consumer re-reads PostgreSQL and writes or removes the document before committing its offset. Each stage fails differently:

| Symptom | Where it waits | What to do |
| ------- | -------------- | ---------- |
| Kafka unavailable | `search_index_outbox` rows with `published_at IS NULL`, `attempts` rising, backoff up to 5 minutes | Restore Kafka; the relay drains the backlog automatically. Nothing is dropped. Count with `SELECT count(*) FROM search_index_outbox WHERE published_at IS NULL`. |
| Elasticsearch rejects writes | `indexing_failures` rows (after three consumer attempts) | Retried automatically every `ES_RETRY_INTERVAL_MS`, up to 5 attempts, then `EXHAUSTED` and reported hourly as `[SEARCH DRIFT]`. |
| `EXHAUSTED` failures | `GET /admin/search/failures?status=EXHAUSTED` (admin) | Fix the cause, then `POST /admin/search/failures/{id}/retry`. `resolved=false` returns the row to automatic retries with a fresh budget. Retries are state-based: a product that no longer exists is removed from the index. |
| Record with no usable id | `product-events.dlq` | Rare (corrupt key and payload). Identify the aggregate from the record and re-save it, or run a reindex. |

Published outbox rows are purged after `SEARCH_OUTBOX_RETENTION_DAYS`.

### Reindex and replay runbook

Run a full reindex after deploying a search mapping or analyzer change, after restoring PostgreSQL from a backup, or when `[SEARCH DRIFT]` persists after fixing the cause.

1. `POST /admin/search/reindex` with an admin account. Note the `jobId`.
2. Poll `GET /admin/search/reindex/{jobId}` until `status` is not `RUNNING`.
3. On `COMPLETED`, `documents` lists what was written per index and `replayed` how many aggregates changed during the rebuild and were re-synced after the swap. `deferred` counts replayed aggregates whose sync failed; they are queued in `indexing_failures` (see `GET /admin/search/failures`) and retried automatically.
4. On `FAILED`, read `error`, fix the cause and start again (the hourly rate limit applies). A failure before the alias swap deletes the half-built index, and the previous index keeps serving. A failure after the swap never deletes the index the alias points to: if the new version row cannot be saved, the alias is moved back to the previous index; if that also fails, the error says the alias serves the new index, both indexes are kept, and the replay still runs. In that last case, check `GET _alias/products` (or `bundles`), make `index_versions` match it, and delete the unused index before the next reindex.

What the job does for `products` and then `bundles`: create the next versioned index with the current settings and mapping, rebuild every document from PostgreSQL in pages while mirroring incremental writes into it, swap the alias atomically, re-sync every aggregate whose outbox row was written since the rebuild began, then delete the old index. Because documents come from PostgreSQL rather than a copy of the old index, entries for deleted rows disappear. Repeating the job is safe.

With `ES_VERSIONING_ENABLED=false` there are no versioned aliases; the job re-queues every document into the live index instead (`mode=INCREMENTAL`) and cannot drop stale documents.

For one tenant, `POST /companies/{companyId}/products/reindex` re-queues that company's products and bundles and deletes its orphaned product documents without touching other tenants.

The reviews and reports indexes still use the copy-based rollover in their own admin endpoints.

## Storefront Freshness and Sitemap

Product and collection pages are cached for 60 seconds. After a catalog change the backend asks the storefront to drop the affected pages immediately:

- If edits only appear after about a minute, check that `REVALIDATE_SECRET` (frontend) equals `STOREFRONT_REVALIDATE_SECRET` (backend) and that `STOREFRONT_REVALIDATE_URL` reaches the storefront from the backend container. Look for `[STOREFRONT]` warnings in the backend log.
- A `401` from `/revalidate` means the secrets differ. A `400` means a malformed tag, which points to a backend bug.
- Revalidation is best effort. Pages still converge within 60 seconds, so a storefront outage never blocks catalog writes.
- `/sitemap.xml` is built per request from the backend's sitemap feeds, cached for an hour and expired with every product or collection revalidation. A product disappears from it once it is unpublished, hidden (`listed=false`), removed from the marketplace or its vendor is suspended.

## Kafka Troubleshooting

Check broker health and backend connectivity:

```powershell
docker compose ps kafka
docker compose logs --tail 200 kafka
docker compose logs --tail 200 backend
```

Within Compose, the backend uses `kafka:9092`. A backend running on the host must use the published host port, `localhost:9093` with the template.

Topic names are application configuration. Renaming one requires coordinated producer, consumer, deployment, and monitoring changes. Inspect the relevant `*.dlq` topic when a flow exhausts its retries.

## Redis Troubleshooting

Redis holds caches and transient coordination state. Verify the backend uses `redis:6379` inside Compose or the published host port outside it.

- Cache loss should not delete PostgreSQL business data.
- Clearing Redis may invalidate sessions, rate-limit state, reservations, or locks, so do not treat it as a harmless cache flush on a shared environment.
- One-time links live under `ott:{purpose}:live:*` (hashed tokens), with redemption status under `ott:{purpose}:status:*` for seven days after expiry or use. Pre-migration raw keys (`email:verify:*`, `device:verify:*`) are still redeemed until they expire.
- Sessions live under `refresh:session:*`, `refresh:token:*` (hashed tokens), `refresh:spent:*`, and `refresh:user:*`; revocation markers under `auth:session:revoked:*` and `auth:user:not-before:*`. Key names never contain a raw token.
- The release that introduced session families stores refresh tokens hashed. Refresh tokens issued before it are not found, so every user signs in once more after that deploy.
- Investigate lock timing before changing `LOCK_TTL_SECONDS`. Losing the `reserve:order:*` keys does not release stock: PostgreSQL decides when a hold ends.

## Payment and Order Troubleshooting

See [payment lifecycle](domain-guide.md#payment-lifecycle) for the rules. These log markers need attention:

| Marker | Meaning | Action |
|---|---|---|
| `[REFUND-STUCK]` | A refund failed five times and is no longer retried | Refund the payment intent in Stripe, then set the row's status to `COMPLETED` |
| `[PAYMENT-MISMATCH]` | Stripe collected a different amount or currency than the order total | The order was failed and refunded automatically. Find out why the amounts differed |
| `[ORPHAN-PAYMENT]` | A payment arrived for an order that was already closed | Refunded automatically. Occasional entries are normal |
| `[RECONCILE]` | An order was paid but its webhook never arrived | The order was marked paid. If this repeats, check the endpoint's deliveries in the Stripe dashboard |

Refunds still owed:

```sql
select order_id, status, attempts, detail, error_message
from order_compensations
where type = 'PAYMENT_REFUND' and status in ('PENDING', 'FAILED')
order by created_at;
```

**First deploy of `V4__order_payment_lifecycle.sql`:** earlier releases left paid orders as `RESERVED` and never released expired ones. The first expiry run after the upgrade settles that backlog with Stripe: collected orders become `PAID` and enter fulfilment, and unpaid ones release their stock. Before deploying, list them with `select id, created_at, payment_intent_id from orders where status = 'RESERVED'`, and cancel or refund any old paid order you no longer want to ship.

Stripe events received for an order, or still failing (kept for 180 days, without payloads):

```sql
select received_at, endpoint, event_type, event_id, status, attempts
from stripe_webhook_events
where order_id = '<order id>' or status <> 'DONE'
order by received_at;
```

A `FAILED` event is processed again when Stripe retries it, or at once with `stripe events resend <event id>`. Stripe may retry a delivery that got `409`: another delivery of that event was still running.

`Could not close expired order` repeating for one order usually means Stripe is unreachable. The order keeps its stock until Stripe confirms that the payment can no longer succeed.

## External Integrations

Provider-backed features require their own credentials:

- Stripe: payments, webhooks, saved payment methods, and premium billing
- EasyPost and AfterShip: rates and tracking
- SMTP, Firebase, and Twilio: email, push, and SMS
- S3-compatible storage: upload and public media URLs
- Google, Microsoft, and Apple: OAuth token verification

The core local stack leaves these credentials blank. Depending on the path, the application may return a provider-not-configured error, use a documented fallback, retry a transient call, open a circuit breaker, or enqueue failed asynchronous work. Check the owning service and tests before relying on a fallback.

Webhook troubleshooting must preserve raw request bodies where signature verification requires them. Never log bearer tokens, OAuth tokens, payment secrets, refresh cookies, or full provider payloads containing sensitive data.

## Common Failure Patterns

### Backend fails immediately with a JWT error

Ensure `JWT_SECRET` is present and contains sufficient HS512 key material. The template value is only for local Compose startup.

### Backend cannot connect during hybrid development

Container service names such as `postgres` and `kafka` resolve only inside Compose. A host process needs `localhost` and the published ports described in [configuration](configuration.md#compose-ports).

### Frontend receives 404 for every API call

Keep `NEXT_PUBLIC_BACKEND_URL=/api` so requests go through the Next.js `/api` rewrite, and check that `API_INTERNAL_URL` pointed at a reachable backend when the frontend was built. If calling the backend directly, include the `/api` servlet context.

### Browser rejects a request

Check `CORS_ALLOWED_ORIGINS` for the exact scheme, host, and port. For refresh-cookie problems, also check `COOKIE_SECURE` and `COOKIE_SAME_SITE`.

A `403` with code `CSRF_REJECTED` from `/auth/refresh` or `/auth/logout` means the request lacked `X-Requested-With: XMLHttpRequest`, was marked `Sec-Fetch-Site: cross-site`, or came from an `Origin` not in `CORS_ALLOWED_ORIGINS`. Behind the Next.js rewrite the browser's `Origin` is the public frontend URL, so that URL must be listed.

### Users are signed out unexpectedly

A `401` from `/auth/refresh` together with the audit line `event=REFRESH_REUSE_DETECTED` means a refresh token was replayed after the grace window and its session was revoked. Overlapping refreshes from two tabs fall inside the grace window (`JWT_REFRESH_REUSE_GRACE_SECONDS`) and are not treated as reuse. Repeated reuse events for one user may indicate a stolen cookie.

### Database mapping validation fails

Compare the entity change with the Flyway schema. Add a migration or correct the mapping; do not relax validation.

## Operational Change Checklist

- Document new required environment variables and safe defaults.
- Add health, timeout, retry, and failure behavior appropriate to the dependency.
- Avoid sensitive values in exceptions and logs.
- Make consumers and webhook handlers idempotent.
- Ensure asynchronous failure has a bounded retry or dead-letter path.
- Test startup from clean state and upgrade from the existing schema.
- Update [architecture](architecture.md), [configuration](configuration.md), and this runbook when operational behavior changes.
