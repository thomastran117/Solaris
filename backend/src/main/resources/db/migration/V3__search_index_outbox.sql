-- #96 — Transactional outbox for search-index change events.
--
-- A row is written in the same transaction as the product/bundle change that requires the
-- Elasticsearch projection to be refreshed, so a crash or broker outage after commit can no
-- longer lose the change. SearchOutboxRelay claims unpublished rows (FOR UPDATE SKIP LOCKED),
-- publishes them to Kafka and stamps published_at. Style follows V1__baseline.sql: lowercase
-- snake_case, no enum CHECK constraints (the Java side is the source of truth).

    create table search_index_outbox (
        attempts integer not null,
        created_at timestamp(6) with time zone not null,
        next_attempt_at timestamp(6) with time zone not null,
        published_at timestamp(6) with time zone,
        aggregate_id uuid not null,
        id uuid not null,
        marketplace_id uuid,
        aggregate_type varchar(20) not null,
        operation varchar(10) not null,
        last_error varchar(500),
        primary key (id)
    );

    -- The relay only ever scans pending rows; keep that scan independent of the published backlog.
    create index idx_search_outbox_pending
        on search_index_outbox (next_attempt_at, created_at)
        where published_at is null;

    -- Retention cleanup deletes published rows by age.
    create index idx_search_outbox_published
        on search_index_outbox (published_at)
        where published_at is not null;
