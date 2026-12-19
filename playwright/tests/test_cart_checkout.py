"""Cart and checkout against playwright/stub_api.py (payments unconfigured in CI)."""

import json
import re

import pytest
from playwright.async_api import expect

from stub_api import GUEST_ORDER_ID, GUEST_TOKEN, LOG, MARKETPLACE_ID, COMPANY_ID, ORDER_ID, PRODUCT_ID

CART = [{
    "kind": "product", "lineId": f"p:{PRODUCT_ID}:-", "productId": PRODUCT_ID,
    "variantId": None, "variantLabel": None, "name": "Aurora Wireless Headphones",
    "thumbnailUrl": None, "price": 199.99, "currency": "USD", "quantity": 1,
    "marketplaceId": MARKETPLACE_ID, "companyId": COMPANY_ID,
}]
SEED_CART = f"localStorage.setItem('shopwave.cart.v1', {json.dumps(json.dumps(CART))})"


def _logged(path: str) -> list[dict]:
    entries = [json.loads(line) for line in LOG.read_text(encoding="utf-8").splitlines() if line]
    return [e for e in entries if e["path"].split("?")[0] == path]


@pytest.mark.asyncio(loop_scope="session")
async def test_add_to_cart_opens_the_drawer_and_persists(page, base_url):
    await page.goto(f"{base_url}/products/{PRODUCT_ID}")
    await page.get_by_role("button", name="Add to cart").click()

    drawer = page.get_by_role("dialog", name=re.compile(r"Your cart \(1\)"))
    await expect(drawer).to_be_visible()
    await expect(drawer.get_by_text("Aurora Wireless Headphones")).to_be_visible()
    await expect(drawer.get_by_role("link", name="Checkout")).to_have_attribute(
        "href", "/checkout?currency=USD"
    )
    await page.keyboard.press("Escape")
    await expect(page.get_by_role("button", name="Cart, 1 item")).to_be_visible()

    await page.goto(f"{base_url}/cart")
    await expect(page.get_by_role("heading", name=re.compile("Your cart"))).to_be_visible()
    await page.reload()
    await expect(page.get_by_text("Aurora Wireless Headphones").first).to_be_visible()


async def _fill_address(page):
    await page.get_by_label("Full name").fill("Sam Shopper")
    await page.get_by_label("Street address").fill("1 Main St")
    await page.get_by_label("City").fill("Springfield")
    await page.get_by_label("State / province").fill("IL")
    await page.get_by_label("Postal code").fill("62701")


@pytest.mark.asyncio(loop_scope="session")
async def test_guest_checks_out_and_opens_the_emailed_link(context, base_url):
    await context.add_init_script(SEED_CART)
    page = await context.new_page()
    await page.goto(f"{base_url}/checkout?currency=USD")

    # No session needed: the guest gives an email, or can sign in instead.
    await expect(page.get_by_role("link", name="Have an account? Sign in")).to_be_visible()
    await expect(page.get_by_label("Save this address for next time")).to_have_count(0)
    await page.get_by_label("Email").fill("guest@example.test")
    await _fill_address(page)
    await expect(page.get_by_text("$209.98")).to_be_visible()
    await page.get_by_role("button", name="Continue to payment").click()

    await page.wait_for_url(f"{base_url}/checkout?order={GUEST_ORDER_ID}")
    await expect(page.get_by_text("Your items are reserved")).to_be_visible()
    await expect(page.get_by_text("Payments aren't configured")).to_be_visible()

    request = _logged("/api/guest/orders")[-1]
    assert re.fullmatch(r"[0-9a-f-]{36}", request["idempotencyKey"] or "")
    assert request["body"]["contactEmail"] == "guest@example.test"
    assert request["body"]["order"]["expectedTotalCents"] == 20998
    assert request["body"]["order"]["shippingRateId"] == "flat-rate"
    status = _logged(f"/api/guest/orders/{GUEST_ORDER_ID}/payment-status")[-1]
    assert status["orderToken"] == GUEST_TOKEN

    # The emailed link, in a new tab: the token comes from the fragment and leaves the address bar.
    link = await context.new_page()
    await link.goto(f"{base_url}/guest/orders/{GUEST_ORDER_ID}#token={GUEST_TOKEN}")
    await expect(link.get_by_text("Payments aren't configured")).to_be_visible()
    assert await link.evaluate("window.location.hash") == ""
    robots = await link.locator('meta[name="robots"]').get_attribute("content")
    assert "noindex" in robots

    # Without a token the page offers to email a new link instead of showing the order.
    other = await context.new_page()
    await other.goto(f"{base_url}/guest/orders/{GUEST_ORDER_ID}")
    await expect(other.get_by_role("button", name="Email me a link")).to_be_visible()


@pytest.mark.asyncio(loop_scope="session")
async def test_checkout_places_the_order_with_an_idempotency_key(context, base_url):
    await context.add_cookies([{"name": "refreshToken", "value": "valid", "url": base_url}])
    await context.add_init_script(SEED_CART)
    page = await context.new_page()
    await page.goto(f"{base_url}/checkout?currency=USD")

    await _fill_address(page)
    # Shipping is priced before anything is reserved, and included in the total.
    await expect(page.get_by_role("radio", name=re.compile("Standard Shipping"))).to_be_checked()
    await expect(page.get_by_text("$209.98")).to_be_visible()
    await page.get_by_role("button", name="Continue to payment").click()

    await page.wait_for_url(re.compile(r"/checkout\?order="))
    await expect(page.get_by_text("Your items are reserved")).to_be_visible()
    # CI has no Stripe key, so the payment step says so instead of failing.
    await expect(page.get_by_text("Payments aren't configured")).to_be_visible()

    # The cart from before signing in was merged into the account and is gone from this device.
    merged = _logged("/api/cart/merge")[-1]
    assert merged["body"]["items"] == [
        {"productId": PRODUCT_ID, "variantId": None, "quantity": 1, "unitPrice": 199.99}
    ]
    assert await page.evaluate("localStorage.getItem('shopwave.cart.v1')") is None

    request = _logged("/api/orders")[-1]
    assert re.fullmatch(r"[0-9a-f-]{36}", request["idempotencyKey"] or "")
    assert request["body"]["shipCountry"] == "US"
    assert request["body"]["shippingQuoteId"] == "ship-quote-1"
    assert request["body"]["shippingRateId"] == "flat-rate"
    assert request["body"]["expectedTotalCents"] == 20998
    assert request["body"]["items"] == [{"productId": PRODUCT_ID, "variantId": None, "quantity": 1}]

    # A URL can't claim the order was paid: only the payment status decides.
    await page.goto(f"{base_url}/checkout?order={ORDER_ID}&placed=1&payment=return")
    await expect(page.get_by_text("Your items are reserved")).to_be_visible()
    await expect(page.get_by_text("Thank you, your order is placed")).to_have_count(0)
    await page.goto(f"{base_url}/orders/{ORDER_ID}?placed=1")
    await expect(page.get_by_text("Aurora Wireless Headphones").first).to_be_visible()
    await page.wait_for_function(
        "() => performance.getEntriesByType('resource').some(e => e.name.includes('/payment-status'))"
    )
    await expect(page.get_by_text("confirming your payment with the bank")).to_have_count(0)
