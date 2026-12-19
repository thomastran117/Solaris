# 0002. Guest Checkout Identity and Access

- Status: Accepted
- Date: 2026-12-08
- Tracking: epic #70; child issue #98

## Context

Buyers should be able to order without an account. Two things stand in the way:

- **Orders assume a user.** `orders.user_id` is not null, and fulfilment, returns, refunds, notifications, and analytics follow `order.user`.
- **Access assumes a session.** Every customer endpoint checks that the signed-in user owns the order. A guest has no session, so something else has to prove that a request comes from the buyer.

The email a guest types is not verified. Anyone can type someone else's address, so it must never give access to anything by itself.

## Decision

**Identity.** Each guest order gets its own `users` row with `guest = true`, a placeholder address under `guest.invalid`, and no credentials. It is created in the transaction that reserves the stock, so a refused order leaves nothing behind. The address the buyer typed is stored in `orders.contact_email` and is used only to write to them.

**Access.** Creating an order returns a random 256-bit token. The server stores only its SHA-256 hash, the order it belongs to, and an expiry (90 days by default). The client sends it in the `X-Order-Token` header. Emailed links carry it in the URL fragment, which browsers do not send to servers. A wrong or expired token gets the same `404` as an order that does not exist.

`/guest/orders` resolves the token to the guest user and then calls the same services that signed-in buyers use, so the order rules exist once.

**Abuse.** Creating an order and asking for a new link need a captcha and are limited per IP address and per email. Orders also need an idempotency key of at least 16 characters, because repeating a request returns an access token. The risk engine runs as usual. Email confirmations are tied to the contact email, not the users row.

**No benefits that depend on knowing the customer.** Guests cannot use points, store credit, Premium, or coupons and promotions with a limit per customer or for a segment. They cannot buy gift cards.

## Alternatives Considered

| Alternative | Why not |
|---|---|
| Make `orders.user_id` nullable | Every reader of `order.user` would need a null check, and one missed check breaks paid orders |
| One shared guest user | Ownership checks would let any guest act on every guest order |
| Attach the order to an account with the same email | The address is unverified: a stranger could put orders into someone's account, or learn that it exists |
| Look up an order by its number and email | Both can be known to others, and the pair can be guessed |
| A signed token without a table | It could not be revoked or expired early |
| A guest session cookie | It ties the order to one browser and needs CSRF protection |

## Consequences

- Anyone with the link can see, cancel, and return the order. The email says so.
- Code that emails a buyer must use `Order.notificationEmail()`. Mail to a placeholder address is dropped.
- `users` grows by one row per guest order. Count customers with `guest = false`.
- Guests cannot move an order into an account yet. That is on the [roadmap](../roadmap.md).
- `CHECKOUT_GUEST_ENABLED=false` stops new guest orders. Existing ones stay reachable.
