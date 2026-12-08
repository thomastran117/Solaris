-- #104 — Keep the Stripe charge, the order status and the stock count in step.
--
-- reservation_expires_at replaces "created_at is old" as the test for an abandoned checkout, so an
-- order approved after a long risk review is not already expired, and one under review can expire.
-- order_item_allocations records which location each unit was drawn from; until now only the first
-- location of a split line was kept, so cancelling one restored every unit to the wrong place.
-- Style follows V1__baseline.sql.

    alter table orders add column reservation_expires_at timestamp(6) with time zone;

    update orders set reservation_expires_at = created_at + interval '15 minutes'
        where status = 'RESERVED';
    -- Existing reviews never expired before, so give merchants a full window from the upgrade.
    update orders set reservation_expires_at = now() + interval '72 hours'
        where status = 'UNDER_REVIEW';

    -- The expiry job only scans orders that still hold something.
    create index idx_order_open_holds
        on orders (id)
        where compensated = false and status in ('RESERVED', 'UNDER_REVIEW', 'FAILED');

    create table order_item_allocations (
        quantity integer not null,
        id uuid not null,
        location_stock_id uuid not null,
        order_item_id uuid not null,
        primary key (id)
    );

    create index idx_order_item_allocation_item
        on order_item_allocations (order_item_id);

    alter table if exists order_item_allocations
        add constraint fk_order_item_allocation_item
        foreign key (order_item_id)
        references order_items;
