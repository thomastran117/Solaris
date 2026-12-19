-- #104 — Durable records of processed Stripe events and of order requests.
--
-- Both replace Redis keys. A Redis claim taken before processing outlived a crash, so Stripe's
-- retry was acknowledged and the event was lost; and a wiped cache let a retried checkout create a
-- second order. stripe_webhook_events also answers "which events touched this order?". It stores
-- no payload. Style follows V1__baseline.sql.

    create table stripe_webhook_events (
        attempts integer not null,
        finished_at timestamp(6) with time zone,
        lease_expires_at timestamp(6) with time zone not null,
        received_at timestamp(6) with time zone not null,
        claim_token uuid not null,
        id uuid not null,
        order_id uuid,
        endpoint varchar(20) not null,
        status varchar(20) not null,
        event_type varchar(100) not null,
        event_id varchar(255) not null,
        object_id varchar(255),
        payment_intent_id varchar(255),
        primary key (id),
        constraint uk_stripe_webhook_event unique (endpoint, event_id)
    );

    create index idx_stripe_webhook_event_order
        on stripe_webhook_events (order_id);

    create index idx_stripe_webhook_event_received
        on stripe_webhook_events (received_at);

    create table order_requests (
        created_at timestamp(6) with time zone not null,
        id uuid not null,
        order_id uuid,
        key_hash varchar(64) not null,
        request_hash varchar(64) not null,
        scope varchar(100) not null,
        primary key (id),
        constraint uk_order_request_key unique (scope, key_hash)
    );

    create index idx_order_request_order
        on order_requests (order_id);

    create index idx_order_request_created
        on order_requests (created_at);

    alter table if exists order_requests
        add constraint fk_order_request_order
        foreign key (order_id)
        references orders
        on delete cascade;
