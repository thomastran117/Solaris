-- #98 — Checkout without an account (ADR 0002).
--
-- Every guest order has its own users row, so code that relies on orders.user_id keeps working and
-- an order is never attached to an account that happens to have the same email. The address the
-- buyer typed is in orders.contact_email. Only the hash of an access token is stored.

    alter table if exists users
        add column guest boolean not null default false;

    alter table if exists orders
        add column contact_email varchar(255);

    create table guest_order_tokens (
        created_at timestamp(6) with time zone not null,
        expires_at timestamp(6) with time zone not null,
        id uuid not null,
        order_id uuid not null,
        token_hash varchar(64) not null unique,
        primary key (id)
    );

    create index idx_guest_order_token_order
        on guest_order_tokens (order_id);

    create index idx_guest_order_token_expires
        on guest_order_tokens (expires_at);

    alter table if exists guest_order_tokens
        add constraint fk_guest_order_token_order
        foreign key (order_id)
        references orders
        on delete cascade;
