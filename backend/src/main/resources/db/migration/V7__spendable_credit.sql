-- #98 — Store credit becomes spendable at checkout.
--
-- source_credit_id ties a redemption to the credit it spent, so both leave the balance together when
-- that credit expires. refund_key keeps the Stripe idempotency key of a queued refund, so a retry
-- cannot pay twice and two equal refunds on one order are not mistaken for one.

    alter table if exists customer_credits
        add column source_credit_id uuid;

    create index idx_credit_order
        on customer_credits (redeemed_on_order_id);

    alter table if exists order_compensations
        add column refund_key varchar(64);
