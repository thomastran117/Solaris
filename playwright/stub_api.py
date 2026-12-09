"""Fixture stand-in for the Spring Boot API, used by the frontend smoke tests in CI.

It serves the public storefront endpoints that server-rendered pages read, and a
minimal session flow for the auth tests, all wrapped in the backend's ApiResponse
envelope. Sessions behave like the real backend where the frontend depends on it:

- Refresh cookies are single-use. The fixture values `valid` (Sam), `other`
  (Olive) and `vendor` (Vera, seller) always work so tests can seed them; every
  refresh replaces the cookie with a rotated value (`valid~3`) that works once.
- `/auth/refresh` and `/auth/logout` require `X-Requested-With: XMLHttpRequest`
  (the backend's @CsrfGuarded), and `/profile` answers for the access token's user. It is intentionally tiny and dependency-free
(Python standard library only) so CI can exercise the real Next.js standalone
server without PostgreSQL, Redis, Elasticsearch, or Kafka.

Run:  python playwright/stub_api.py [port]   (default 8090)

Every request is appended to stub_api_requests.log (next to this file) so tests can
assert, for example, that server-side rendering never forwards credentials.
"""

from __future__ import annotations

import base64
import json
import re
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

LOG = Path(__file__).with_name("stub_api_requests.log")
# ThreadingHTTPServer handles requests concurrently; serialise log appends so
# each request stays on its own line.
LOG_LOCK = threading.Lock()

MARKETPLACE_ID = "11111111-1111-1111-1111-111111111111"
COMPANY_ID = "22222222-2222-2222-2222-222222222222"
PRODUCT_ID = "33333333-3333-3333-3333-333333333333"
KIT_ID = "55555555-5555-5555-5555-555555555555"
VARIANT_PRODUCT_ID = "66666666-6666-6666-6666-666666666666"
HIDDEN_PRODUCT_ID = "88888888-8888-8888-8888-888888888888"
NOW = "2026-11-01T12:00:00Z"

PRODUCT = {
    "id": PRODUCT_ID, "companyId": COMPANY_ID, "marketplaceId": MARKETPLACE_ID,
    "vendorId": None, "vendorName": "Aurora Audio", "vendorTier": None,
    "name": "Aurora Wireless Headphones",
    # Contains markup on purpose: JSON-LD output must escape it.
    "description": "Noise-cancelling over-ear headphones with a 40-hour battery </script><script>alert(1)</script>",
    "sku": "AUR-1", "price": 199.99, "compareAtPrice": 249.99, "currency": "usd",
    "category": "Audio", "brand": "Aurora", "tags": None,
    "thumbnailUrl": "https://example.test/aurora.jpg", "images": [], "variants": [],
    "stock": 12, "status": "ACTIVE",
    "featured": True, "purchasable": True, "listed": True, "preorderEnabled": False,
    "preorderExpectedDate": None, "createdAt": NOW, "updatedAt": NOW,
    "activePromotion": None,
}


def _variant(vid, option, price, stock):
    return {"id": vid, "sku": None, "price": price, "compareAtPrice": None, "stock": stock,
            "lowStockThreshold": None, "purchasable": True, "backorderEnabled": False,
            "preorderEnabled": False, "preorderExpectedDate": None, "option1": option,
            "option2": None, "option3": None, "variantTitle": option, "displayOrder": 0,
            "createdAt": NOW, "updatedAt": NOW}


# A product sold in variants: one in stock, one sold out (#94 variant-selection journeys).
VARIANT_PRODUCT = {
    **PRODUCT,
    "id": VARIANT_PRODUCT_ID, "name": "Lumen Desk Lamp", "sku": "LUM-1",
    "description": "Dimmable LED desk lamp.", "price": 49.0, "compareAtPrice": None,
    "thumbnailUrl": None, "stock": None, "featured": False,
    "variants": [
        _variant("v-black", "Black", 49.0, 8),
        _variant("v-silver", "Silver", 54.0, 0),
    ],
}
# Buyable by direct link but hidden from browse/search (listed=false): noindex, no JSON-LD (#95).
HIDDEN_PRODUCT = {**PRODUCT, "id": HIDDEN_PRODUCT_ID, "name": "Unlisted Studio Monitors", "listed": False}


def sitemap_page(entries):
    return {"entries": entries, "page": 0, "size": 1000, "totalPages": 1, "totalElements": len(entries)}


FACETS = {"categories": [{"value": "Audio", "count": 1}], "brands": [{"value": "Aurora", "count": 1}], "priceRanges": []}
COLLECTION = {
    "id": "c1", "companyId": None, "name": "Winter Sound Picks", "slug": "winter-sound",
    "description": "Our favourite audio gear for the season.", "imageUrl": None,
    "type": "MANUAL", "status": "ACTIVE", "featured": True, "featuredRank": 1,
    "rulesJson": None, "productCount": 1, "lastMaterialisedAt": None,
    "createdAt": NOW, "updatedAt": NOW,
}
COMPANY = {
    "id": COMPANY_ID, "name": "Aurora Audio Co", "city": "Toronto", "country": "CA",
    "logoUrl": None, "website": None, "description": "Independent headphone maker.",
    "industry": "Audio", "foundedYear": 2019,
}
KIT = {
    "id": KIT_ID, "companyId": COMPANY_ID, "name": "Studio Starter Kit",
    "description": "Everything for a home studio.", "thumbnailUrl": None,
    "computedMinPrice": 299, "computedMaxPrice": 499, "compareAtPrice": None,
    "currency": "USD", "status": "ACTIVE", "listed": True, "purchasable": True,
    "slots": [], "createdAt": NOW, "updatedAt": NOW,
}
SAVED_LIST = {
    "id": "l1", "ownerDisplayName": "Sam", "name": "Sam's Wishlist", "type": "WISHLIST",
    "description": "Gift ideas", "shareSlug": "sam-wish", "items": [],
    "createdAt": NOW, "updatedAt": NOW,
}
ANNOUNCEMENTS = {
    "items": [{
        "id": "a1", "companyId": COMPANY_ID, "companyName": COMPANY["name"], "companyLogoUrl": None,
        "title": "Holiday sale is live", "body": "20% off all headphones.", "type": "SALE",
        "status": "PUBLISHED", "productId": None, "publishedAt": "2026-11-20T23:30:00Z",
        "createdAt": NOW, "updatedAt": NOW,
    }],
    "page": 0, "size": 20, "totalElements": 1, "totalPages": 1, "hasNext": False, "hasPrevious": False,
}


def _jwt(sub: str = "u1") -> str:
    payload = base64.urlsafe_b64encode(json.dumps({"sub": sub, "exp": 4102444800}).encode()).decode().rstrip("=")
    return f"eyJhbGciOiJIUzI1NiJ9.{payload}.sig"


SESSION_TOKEN = _jwt()

# Fixture users, keyed by the base refresh-cookie value.
USERS = {
    "valid": {"sub": "u1", "email": "sam@example.test", "firstName": "Sam", "lastName": "Shopper"},
    "other": {"sub": "u2", "email": "olive@example.test", "firstName": "Olive", "lastName": "Other"},
    "vendor": {"sub": "u3", "email": "vera@example.test", "firstName": "Vera", "lastName": "Vendor"},
}
USERS_BY_SUB = {u["sub"]: u for u in USERS.values()}
USER_BY_EMAIL = {u["email"]: base for base, u in USERS.items()}

ROTATION_LOCK = threading.Lock()
ROTATION = {"next": 1, "live": set(), "spent": set()}


def rotate(base: str) -> str:
    """Issues the next single-use cookie value for a session."""
    with ROTATION_LOCK:
        value = f"{base}~{ROTATION['next']}"
        ROTATION["next"] += 1
        ROTATION["live"].add(value)
        return value


def consume(value: str) -> str | None:
    """Returns the session's base user for a usable cookie value, consuming rotated ones."""
    if value in USERS:
        return value
    with ROTATION_LOCK:
        if value in ROTATION["live"]:
            ROTATION["live"].discard(value)
            ROTATION["spent"].add(value)
            return value.split("~", 1)[0]
    return None


def refresh_cookie(value: str) -> dict:
    return {"Set-Cookie": f"refreshToken={value}; Path=/; HttpOnly; SameSite=Strict"}


def cookie_value(cookie_header: str, name: str = "refreshToken") -> str | None:
    for part in cookie_header.split(";"):
        key, _, value = part.strip().partition("=")
        if key == name:
            return value
    return None


def bearer_user(headers) -> dict | None:
    auth = headers.get("Authorization") or ""
    if not auth.startswith("Bearer "):
        return None
    try:
        part = auth[7:].split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))
    except (IndexError, ValueError):
        return None
    return USERS_BY_SUB.get(claims.get("sub"))


def session_for(base: str, rotated: str) -> tuple[dict, dict]:
    user = USERS[base]
    body = {"accessToken": _jwt(user["sub"]), "email": user["email"], "role": "USER", "tier": "FREE"}
    return body, refresh_cookie(rotated)

ORDER_ID = "77777777-7777-7777-7777-777777777777"
ORDERS: dict[str, dict] = {}
GUEST_ORDER_ID = "88888888-8888-8888-8888-888888888888"
GUEST_TOKEN = "guest-order-token-1"

# What GET .../payment-status reports for each order status.
PAYMENT_STATUS = {"RESERVED": "PENDING", "PAID": "SUCCEEDED", "UNDER_REVIEW": "UNDER_REVIEW",
                  "CANCELLED": "CANCELLED", "FAILED": "EXPIRED"}


def payment_status(order):
    status = PAYMENT_STATUS.get(order["status"], "SUCCEEDED")
    return {
        "orderId": order["id"], "status": status, "orderStatus": order["status"],
        "totalAmount": order["totalAmount"], "currency": order["currency"],
        "holdExpiresAt": NOW if status == "PENDING" else None,
        "receipt": "SENT" if status == "SUCCEEDED" else "NONE",
    }


def quote_for(body):
    """A /pricing/quote answer: every product line priced like PRODUCT."""
    items = (body or {}).get("items") or []
    subtotal = round(sum(199.99 * int(i.get("quantity", 1)) for i in items), 2)
    shipping = (body or {}).get("shippingAmount") or 0
    return {
        "lines": [], "appliedPromotions": [], "subtotal": subtotal, "promotionSavings": 0,
        "couponSavings": 0, "appliedCouponCode": None, "shippingAmount": shipping, "shippingSavings": 0,
        "taxableAmount": subtotal, "taxRate": 0, "taxAmount": 0, "taxSource": "NONE",
        "finalTotal": round(subtotal + shipping, 2), "currency": (body or {}).get("currency") or "USD", "warnings": [],
    }


# The signed-in shopper's server cart, keyed by what each line contains.
CART = {}


def put_cart_item(item, merge=False):
    key = json.dumps([item.get("productId"), item.get("variantId"), item.get("kitId"), item.get("kitSelections")])
    line = CART.setdefault(key, {
        "id": f"cart-item-{len(CART) + 1}", "productId": item.get("productId"), "variantId": item.get("variantId"),
        "kitId": item.get("kitId"), "kitSelections": item.get("kitSelections"), "quantity": 0,
        "currency": "USD", "companyId": COMPANY_ID, "name": PRODUCT["name"], "detail": None, "thumbnailUrl": None,
    })
    line["quantity"] = max(line["quantity"], item["quantity"]) if merge else item["quantity"]
    line["unitPrice"] = item.get("unitPrice", 199.99)


def order_from(body):
    """A RESERVED order echoing the request (no PaymentIntent: payments unconfigured)."""
    items = [{
        "id": f"item-{n}", "productId": i.get("productId"), "productName": PRODUCT["name"],
        "variantId": i.get("variantId"), "variantTitle": None, "variantSku": None,
        "quantity": int(i.get("quantity", 1)), "unitPrice": 199.99, "discountAmount": 0,
        "fulfillmentStatus": "PENDING", "fulfillmentMethod": body.get("fulfillmentMethod", "DELIVERY"),
        "fulfillmentLocationName": None, "bundleName": None,
    } for n, i in enumerate(body.get("items") or [])]
    total = round(sum(i["unitPrice"] * i["quantity"] for i in items), 2)
    order = {
        "id": ORDER_ID, "userId": "u1", "items": items, "totalAmount": total,
        "currency": body.get("currency", "USD"), "status": "RESERVED",
        "fulfillmentMethod": body.get("fulfillmentMethod", "DELIVERY"),
        "shippingCostCents": 999, "shippingRateId": body.get("shippingRateId"), "paymentIntentId": None,
        "paymentClientSecret": None, "createdAt": NOW, "updatedAt": NOW,
    }
    for key in ("shipRecipientName", "shipStreet", "shipCity", "shipState", "shipPostalCode", "shipCountry"):
        order[key] = body.get(key)
    return order


def paged(items, size=24, **extra):
    return {"items": items, "page": 0, "size": size, "totalElements": len(items), "totalPages": 1,
            "hasNext": False, "hasPrevious": False, **extra}


def ok(data):
    return 200, {"success": True, "message": "ok", "data": data, "error": None, "meta": None}


GENERIC_MESSAGES = {400: "Bad request", 401: "Unauthorized", 403: "Forbidden", 404: "Requested resoure is not found",
                    409: "Conflict", 429: "Too many requests"}


def err(status, code, message=None, detail=None):
    """The backend envelope: a human `message` (often generic), a stable `error.code`,
    and the specific text in `error.details.detail`."""
    details = {"detail": detail} if detail else None
    return status, {"success": False, "message": message or GENERIC_MESSAGES.get(status, code), "data": None,
                    "error": {"code": code, "details": details}, "meta": None}


# One-time link fixtures: "good" works once, "old" has expired, "used" was already redeemed.
SPENT_LINKS: set[str] = set()
LINK_ERRORS = {"old": ("TOKEN_EXPIRED", "This link has expired."),
               "used": ("TOKEN_USED", "This link has already been used.")}


def redeem(kind: str, token: str | None):
    """Returns None for a good link, or the (code, message) failure."""
    if token in LINK_ERRORS:
        return LINK_ERRORS[token]
    if token == "good":
        key = f"{kind}:{token}"
        if kind == "reset" and key in SPENT_LINKS:
            return LINK_ERRORS["used"]
        if kind == "reset":
            SPENT_LINKS.add(key)
        return None
    return ("TOKEN_INVALID", "This link is invalid.")


def sessions_for(user):
    return [
        {"id": "s-current", "browser": "Chrome", "os": "Windows", "deviceType": "DESKTOP",
         "ipAddress": "203.0.113.5", "createdAt": NOW, "lastUsedAt": NOW, "current": True},
        {"id": "s-other", "browser": "Safari", "os": "iOS", "deviceType": "MOBILE",
         "ipAddress": "198.51.100.7", "createdAt": NOW, "lastUsedAt": NOW, "current": False},
    ]


DEVICES = [{"id": "d-1", "fingerprint": "fp", "deviceType": "DESKTOP", "browser": "Firefox", "os": "Linux",
            "lastIp": "192.0.2.1", "createdAt": NOW, "lastSeenAt": NOW}]


MP = r"[^/]+"
ROUTES = [
    (rf"^/api/marketplaces/{MP}/collections/featured$", lambda: ok([COLLECTION])),
    (rf"^/api/marketplaces/{MP}/collections/winter-sound/products$",
     lambda: ok(paged([{"productId": PRODUCT_ID, "pinnedRank": 1}], size=50))),
    (rf"^/api/marketplaces/{MP}/collections/winter-sound$", lambda: ok(COLLECTION)),
    (rf"^/api/marketplaces/{MP}/catalog/products/{PRODUCT_ID}$", lambda: ok(PRODUCT)),
    (rf"^/api/marketplaces/{MP}/catalog/products/{VARIANT_PRODUCT_ID}$", lambda: ok(VARIANT_PRODUCT)),
    (rf"^/api/marketplaces/{MP}/catalog/products/[^/]+/similar$", lambda: ok([])),
    (rf"^/api/marketplaces/{MP}/catalog/products/{HIDDEN_PRODUCT_ID}$", lambda: ok(HIDDEN_PRODUCT)),
    # The backend's sitemap feeds already exclude hidden/unpublished products (SitemapIT).
    (rf"^/api/marketplaces/{MP}/sitemap/products$", lambda: ok(sitemap_page([
        {"id": PRODUCT_ID, "lastModified": NOW}, {"id": VARIANT_PRODUCT_ID, "lastModified": NOW}]))),
    (rf"^/api/marketplaces/{MP}/sitemap/collections$", lambda: ok(sitemap_page([
        {"slug": "winter-sound", "lastModified": NOW}]))),
    (rf"^/api/marketplaces/{MP}/catalog/products$", lambda: ok(paged([PRODUCT], facets=FACETS))),
    (rf"^/api/companies/{COMPANY_ID}/public$", lambda: ok(COMPANY)),
    (rf"^/api/companies/{MP}/catalog/search$", lambda: ok(paged([PRODUCT], facets=FACETS))),
    (rf"^/api/companies/{MP}/announcements$", lambda: ok(ANNOUNCEMENTS)),
    (rf"^/api/companies/{COMPANY_ID}/kits/{KIT_ID}$", lambda: ok(KIT)),
    (r"^/api/saved-lists/public/sam-wish$", lambda: ok(SAVED_LIST)),
]


class Handler(BaseHTTPRequestHandler):
    server_version = "ShopWaveStub/1.0"

    def log_message(self, fmt, *args):  # keep CI output quiet; requests go to LOG
        pass

    def _send(self, status, body, headers=None):
        raw = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(raw)

    def _record(self, path, body=None):
        with LOG_LOCK, LOG.open("a", encoding="utf-8") as f:
            f.write(json.dumps({
                "method": self.command, "path": path,
                "cookie": self.headers.get("Cookie"), "authorization": self.headers.get("Authorization"),
                "idempotencyKey": self.headers.get("Idempotency-Key"),
                "requestedWith": self.headers.get("X-Requested-With"),
                "forwardedFor": self.headers.get("X-Forwarded-For"),
                "orderToken": self.headers.get("X-Order-Token"),
                "body": body,
            }) + "\n")

    def _read_json(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        try:
            return json.loads(raw) if raw else None
        except ValueError:
            return None

    def _route(self):
        parsed = urlparse(self.path)
        path = parsed.path
        query = parse_qs(parsed.query)
        body = self._read_json() if self.command in ("POST", "PATCH", "PUT") else None
        # Auth, cart and order bodies are recorded so tests can assert the request shape;
        # the stub only ever sees fixture data.
        recorded = path.startswith(("/api/auth/", "/api/cart")) or path in ("/api/orders", "/api/guest/orders")
        self._record(self.path, body if recorded else None)
        cookie = self.headers.get("Cookie") or ""
        csrf_ok = self.headers.get("X-Requested-With") == "XMLHttpRequest"
        if path in ("/api/auth/refresh", "/api/auth/logout") and not csrf_ok:
            return self._send(*err(403, "CSRF_REJECTED"))
        if path == "/api/auth/refresh":
            presented = cookie_value(cookie)
            base = consume(presented) if presented else None
            if not base:
                return self._send(*err(401, "UNAUTHORIZED"))
            body, headers = session_for(base, rotate(base))
            return self._send(*ok(body), headers)
        if path == "/api/auth/logout" and self.command == "POST":
            presented = cookie_value(cookie)
            if presented:
                consume(presented)
            return self._send(*ok({"message": "Logged out."}),
                              {"Set-Cookie": "refreshToken=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict"})
        if path == "/api/auth/oauth/nonce" and self.command == "POST":
            return self._send(*ok({"nonce": "stub-nonce", "expiresIn": 600}), {"Cache-Control": "no-store"})
        if path in ("/api/auth/google", "/api/auth/microsoft") and self.command == "POST":
            base = USER_BY_EMAIL.get((body or {}).get("idToken", ""), "valid")
            user = USERS[base]
            return self._send(*ok({"token": _jwt(user["sub"]), "email": user["email"], "usertype": "USER", "tier": "FREE"}),
                              refresh_cookie(rotate(base)))
        if path == "/api/profile":
            user = bearer_user(self.headers)
            if not user:
                return self._send(*err(401, "UNAUTHORIZED"))
            profile = {"id": user["sub"], "email": user["email"], "firstName": user["firstName"],
                       "lastName": user["lastName"], "phoneNumber": None, "address": None, "tier": "FREE"}
            if self.command == "PATCH":
                profile.update({k: v for k, v in (body or {}).items() if k in profile})
            return self._send(*ok(profile))
        # Opt-in seller session (cookie refreshToken=vendor): owner of COMPANY_ID with
        # every capability, for exercising the seller workspace.
        if path == "/api/companies/mine":
            if "refreshToken=vendor" in cookie:
                return self._send(*ok({"id": COMPANY_ID, "name": COMPANY["name"]}))
            return self._send(*err(404, "NOT_FOUND"))
        if path == f"/api/companies/{COMPANY_ID}/me" and "refreshToken=vendor" in cookie:
            return self._send(*ok({"role": "OWNER", "capabilities": [
                "MANAGE_COMPANY", "MANAGE_PRODUCTS", "MANAGE_INVENTORY", "MANAGE_PROMOTIONS",
                "MANAGE_QUOTES", "FULFILL_ORDERS", "READ_PRODUCTS", "READ_ANALYTICS",
            ]}))
        link_token = (body or {}).get("token") or (query.get("token") or [None])[0]
        if path in ("/api/auth/login", "/api/auth/verify-device") and self.command == "POST":
            if path == "/api/auth/verify-device":
                failure = redeem("device", link_token)
                if failure:
                    return self._send(*err(400, failure[0], failure[1]))
            # Password login signs in whichever fixture user owns the email (Sam by default).
            base = USER_BY_EMAIL.get((body or {}).get("email", ""), "valid")
            user = USERS[base]
            return self._send(*ok({"token": _jwt(user["sub"]), "email": user["email"], "usertype": "USER", "tier": "FREE"}),
                              refresh_cookie(rotate(base)))
        if path == "/api/auth/signup" and self.command == "POST":
            return self._send(201, ok({"message": "Verification email sent"})[1])
        if path == "/api/auth/verify" and self.command == "POST":
            failure = redeem("email", link_token)
            if failure:
                return self._send(*err(400, failure[0], failure[1]))
            return self._send(*ok({"message": "Email verified successfully."}))
        if path in ("/api/auth/verify/resend", "/api/auth/password/forgot") and self.command == "POST":
            return self._send(202, ok({"message": "If that account exists, we've sent a link."})[1])
        if path == "/api/auth/password/reset" and self.command == "POST":
            failure = redeem("reset", link_token)
            if failure:
                return self._send(*err(400, failure[0], failure[1]))
            return self._send(*ok({"message": "Password updated. Sign in with your new password."}))
        if path == "/api/auth/password/change" and self.command == "POST":
            if not bearer_user(self.headers):
                return self._send(*err(401, "UNAUTHORIZED"))
            if (body or {}).get("currentPassword") != "correct horse battery":
                return self._send(*err(403, "CURRENT_PASSWORD_INCORRECT", "Your current password is incorrect."))
            return self._send(*ok({"message": "Password changed. Other devices have been signed out."}))
        if path == "/api/auth/sessions" and self.command == "GET":
            user = bearer_user(self.headers)
            return self._send(*ok(sessions_for(user))) if user else self._send(*err(401, "UNAUTHORIZED"))
        if path == "/api/auth/sessions/revoke-others" and self.command == "POST":
            return self._send(*ok({"message": "Signed out of all other sessions."}))
        if path.startswith("/api/auth/sessions/") and self.command == "DELETE":
            if path.rsplit("/", 1)[1] == "s-other":
                return self._send(*ok(None))
            return self._send(*err(404, "RESOURCE_NOT_FOUND"))
        if path == "/api/auth/devices" and self.command == "GET":
            return self._send(*ok(DEVICES)) if bearer_user(self.headers) else self._send(*err(401, "UNAUTHORIZED"))
        if path.startswith("/api/auth/devices/") and self.command == "DELETE":
            return self._send(*ok(None))
        if path == "/api/users/me/preferences" and self.command == "GET":
            return self._send(*ok({"trackingOptOut": False}))
        if path == "/api/users/me/preferences/tracking" and self.command == "PUT":
            return self._send(*ok(None))
        if path == "/api/pricing/quote" and self.command == "POST":
            return self._send(*ok(quote_for(body)))
        if path.startswith("/api/cart"):
            if "refreshToken=valid" not in cookie and not self.headers.get("Authorization"):
                return self._send(*err(401, "UNAUTHORIZED"))
            if path == "/api/cart/merge":
                for item in body["items"]:
                    put_cart_item(item, merge=True)
            elif path == "/api/cart/items" and self.command == "PUT":
                put_cart_item(body)
            elif self.command == "DELETE":
                for key in [k for k, v in CART.items() if path in ("/api/cart", f"/api/cart/items/{v['id']}")]:
                    del CART[key]
            return self._send(*ok({"items": list(CART.values()), "skippedItems": 0}))
        if path == "/api/checkout/shipping-rates" and self.command == "POST":
            return self._send(*ok({
                "shippingRequired": True, "shippingQuoteId": "ship-quote-1", "expiresAt": NOW,
                "rates": [{"rateId": "flat-rate", "carrier": "Flat Rate", "serviceName": "Standard Shipping",
                           "serviceCode": "FLAT", "estimatedDays": None, "totalCents": 999, "currency": "USD"}],
            }))
        if path == "/api/addresses":
            if self.command == "POST":
                return self._send(201, ok({**(body or {}), "id": "addr-1"})[1])
            return self._send(*ok([]))
        if path == "/api/orders" and self.command == "POST":
            if "refreshToken=valid" not in cookie and not self.headers.get("Authorization"):
                return self._send(*err(401, "UNAUTHORIZED"))
            order = order_from(body or {})
            ORDERS[order["id"]] = order
            CART.clear()
            return self._send(201, ok(order)[1])
        match = re.match(r"^/api/orders/([^/]+)(/shipping-rates|/payment-status)?$", path)
        if match and self.command == "GET":
            order = ORDERS.get(match.group(1))
            if not order:
                return self._send(*err(404, "NOT_FOUND"))
            extra = match.group(2)
            return self._send(*ok([] if extra == "/shipping-rates" else payment_status(order) if extra else order))
        # Guest orders: a captcha and an idempotency key to create, the order's token for the rest.
        if path == "/api/guest/orders" and self.command == "POST":
            if len(self.headers.get("Idempotency-Key") or "") < 16:
                return self._send(*err(400, "BAD_REQUEST"))
            order = {**order_from((body or {}).get("order") or {}), "id": GUEST_ORDER_ID, "userId": None}
            ORDERS[order["id"]] = order
            return self._send(201, ok({"order": order, "accessToken": GUEST_TOKEN})[1])
        if path == "/api/guest/orders/resend-link" and self.command == "POST":
            return self._send(202, ok(None)[1])
        match = re.match(r"^/api/guest/orders/([^/]+)(/payment-status)?$", path)
        if match and self.command == "GET":
            order = ORDERS.get(match.group(1))
            # A wrong token and an unknown order look the same.
            if not order or match.group(1) != GUEST_ORDER_ID or self.headers.get("X-Order-Token") != GUEST_TOKEN:
                return self._send(*err(404, "NOT_FOUND"))
            return self._send(*ok(payment_status(order) if match.group(2) else order))
        # q=outage simulates Elasticsearch being down (the backend answers 503).
        if re.match(rf"^/api/marketplaces/{MP}/catalog/products$", path) and query.get("q") == ["outage"]:
            return self._send(*err(503, "SERVICE_UNAVAILABLE", "Search is temporarily unavailable."))
        if path == "/api/health":
            return self._send(*ok({"status": "UP"}))
        for pattern, handler in ROUTES:
            if re.match(pattern, path):
                return self._send(*handler())
        return self._send(*err(404, "NOT_FOUND"))

    do_GET = _route
    do_POST = _route
    do_PUT = _route
    do_PATCH = _route
    do_DELETE = _route


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8090
    LOG.write_text("", encoding="utf-8")
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print(f"stub API listening on http://127.0.0.1:{port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
