-- #97 — A signed-in buyer's cart, kept on the server so it follows them between devices.
--
-- carts has one row per buyer and is the lock every cart write takes first. cart_items keeps what
-- was shown when the item was added (name, image, price); the quote and the order always price from
-- the catalog. Its item ids have no foreign keys on purpose: a product that is deleted or withdrawn
-- must stay visible in the cart, so the buyer can be told. Style follows V1__baseline.sql.

    create table carts (
        updated_at timestamp(6) with time zone not null,
        user_id uuid not null,
        primary key (user_id)
    );

    create table cart_items (
        currency varchar(3) not null,
        quantity integer not null,
        unit_price numeric(12,2) not null,
        added_at timestamp(6) with time zone not null,
        company_id uuid not null,
        id uuid not null,
        kit_id uuid,
        product_id uuid,
        user_id uuid not null,
        variant_id uuid,
        line_key varchar(64) not null,
        name varchar(255) not null,
        thumbnail_url varchar(500),
        detail varchar(1000),
        kit_selections jsonb,
        primary key (id),
        constraint uk_cart_item_line unique (user_id, line_key)
    );

    alter table if exists carts
        add constraint fk_cart_user
        foreign key (user_id)
        references users
        on delete cascade;

    alter table if exists cart_items
        add constraint fk_cart_item_cart
        foreign key (user_id)
        references carts
        on delete cascade;
