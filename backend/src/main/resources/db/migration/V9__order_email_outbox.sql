-- #105 — Order emails that must not be lost: a receipt once the order is paid.
--
-- A row is written in the transaction that marks the order paid, so a crash or a broker outage
-- cannot lose the receipt, and the unique key stops a repeated payment event from sending it twice.
-- OrderEmailRelay hands rows to Kafka with backoff. Rows hold no secrets: a guest's order link is
-- created when the email is sent. Style follows V1__baseline.sql.

    create table order_email_outbox (
        attempts integer not null,
        created_at timestamp(6) with time zone not null,
        next_attempt_at timestamp(6) with time zone not null,
        sent_at timestamp(6) with time zone,
        id uuid not null,
        order_id uuid not null,
        type varchar(20) not null,
        last_error varchar(500),
        primary key (id),
        constraint uk_order_email unique (order_id, type)
    );

    create index idx_order_email_pending
        on order_email_outbox (next_attempt_at, created_at)
        where sent_at is null;

    alter table if exists order_email_outbox
        add constraint fk_order_email_order
        foreign key (order_id)
        references orders
        on delete cascade;
