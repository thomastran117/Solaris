"""Session lifecycle (#90): rotation across tabs, sign-out everywhere, user switch,
OAuth callback hygiene and security headers, against playwright/stub_api.py.

The stub rotates refresh cookies like the real backend: every refresh replaces the
cookie with a value that works exactly once. Seeding the fixture value `valid` (Sam)
or `other` (Olive) starts a session.
"""

import asyncio
import json
import re

import pytest
from playwright.async_api import expect

from stub_api import LOG


# After an explicit sign-out the guard may add ?next= for the page being left; the
# path is harmless (no data), so either form is fine.
LOGIN_URL = re.compile(r".*/login(\?next=.*)?$")


def _logged(path: str) -> list[dict]:
    entries = [json.loads(line) for line in LOG.read_text(encoding="utf-8").splitlines() if line]
    return [e for e in entries if e["path"].split("?")[0] == path]


async def _seed(context, base_url, value="valid"):
    await context.add_cookies([{"name": "refreshToken", "value": value, "url": base_url}])


async def _sign_out(page):
    await page.get_by_role("button", name="Account menu").click()
    await page.get_by_role("menuitem", name="Sign out").click()


@pytest.mark.asyncio(loop_scope="session")
async def test_refresh_sends_the_csrf_header_and_rotates_the_cookie(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("sam@example.test").first).to_be_visible()

    refresh = _logged("/api/auth/refresh")[-1]
    assert refresh["requestedWith"] == "XMLHttpRequest"
    cookies = {c["name"]: c["value"] for c in await context.cookies()}
    assert cookies["refreshToken"].startswith("valid~"), "the single-use cookie was replaced"


@pytest.mark.asyncio(loop_scope="session")
async def test_tabs_opening_together_never_race_on_the_single_use_cookie(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("sam@example.test").first).to_be_visible()

    # The jar now holds a rotated, single-use value. Two more tabs restore at once:
    # without the cross-tab refresh lock, one of them would present a spent cookie.
    tabs = [await context.new_page(), await context.new_page()]
    await asyncio.gather(*(t.goto(f"{base_url}/account") for t in tabs))
    for tab in tabs:
        await expect(tab.get_by_text("sam@example.test").first).to_be_visible()
        assert "/login" not in tab.url
        await tab.close()


@pytest.mark.asyncio(loop_scope="session")
async def test_signing_out_in_one_tab_signs_out_the_others(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("sam@example.test").first).to_be_visible()
    other = await context.new_page()
    await other.goto(f"{base_url}/orders")
    await expect(other.get_by_role("heading", name="Your Orders")).to_be_visible()

    await _sign_out(page)

    await page.wait_for_url(LOGIN_URL)
    await other.wait_for_url(f"{base_url}/login?next=%2Forders")
    logout = _logged("/api/auth/logout")[-1]
    assert logout["requestedWith"] == "XMLHttpRequest"
    await other.close()


@pytest.mark.asyncio(loop_scope="session")
async def test_next_user_never_sees_the_previous_users_data(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("Sam Shopper")).to_be_visible()

    await _sign_out(page)
    await page.wait_for_url(LOGIN_URL)
    await page.goto(f"{base_url}/login?next=%2Faccount")
    await page.locator("input[name=email]").fill("olive@example.test")
    await page.locator("input[name=password]").fill("correct horse battery")
    await page.locator("form button[type=submit]").first.click()

    # Client-side navigation keeps the query cache; Sam's profile must not flash.
    await page.wait_for_url(f"{base_url}/account")
    await expect(page.get_by_text("Olive Other")).to_be_visible()
    await expect(page.get_by_text("Sam Shopper")).to_have_count(0)


@pytest.mark.asyncio(loop_scope="session")
async def test_a_signed_out_tab_picks_up_the_next_sign_in_without_the_previous_users_data(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("Sam Shopper")).to_be_visible()

    other = await context.new_page()
    await other.goto(f"{base_url}/account")
    await expect(other.get_by_text("Sam Shopper")).to_be_visible()
    await _sign_out(other)
    # Sam's first tab follows the sign-out and waits on the login page.
    await page.wait_for_url(f"{base_url}/login?next=%2Faccount")

    await other.wait_for_url(LOGIN_URL)
    await other.locator("input[name=email]").fill("olive@example.test")
    await other.locator("input[name=password]").fill("correct horse battery")
    await other.locator("form button[type=submit]").first.click()

    # The waiting tab adopts Olive's session and returns to /account as Olive.
    await page.wait_for_url(f"{base_url}/account")
    await expect(page.get_by_text("Olive Other")).to_be_visible()
    await expect(page.get_by_text("Sam Shopper")).to_have_count(0)
    await other.close()


@pytest.mark.asyncio(loop_scope="session")
async def test_switching_user_in_place_wipes_the_previous_users_data(context, page, base_url):
    await _seed(context, base_url)
    await page.goto(f"{base_url}/account")
    await expect(page.get_by_text("Sam Shopper")).to_be_visible()

    # Olive signs in elsewhere (the browser context shares the cookie jar), and that
    # tab announces it. The page stays mounted, so stale data would remain on screen.
    response = await context.request.post(
        f"{base_url}/api/auth/login",
        data={"email": "olive@example.test", "password": "x", "captcha": ""},
    )
    assert response.ok
    await page.evaluate(
        """() => new BroadcastChannel("shopwave-auth")
            .postMessage({ type: "signed-in", userId: "u2" })"""
    )

    await expect(page.get_by_text("Olive Other")).to_be_visible()
    await expect(page.get_by_text("Sam Shopper")).to_have_count(0)


@pytest.mark.asyncio(loop_scope="session")
async def test_oauth_callback_scrubs_and_discards_a_token_without_an_opener(page, base_url):
    await page.goto(f"{base_url}/auth/google#id_token=captured&state=forged")
    await expect(page.get_by_text("Google sign-in failed")).to_be_visible()
    assert "#" not in page.url and "captured" not in page.url


@pytest.mark.asyncio(loop_scope="session")
async def test_microsoft_callback_route_exists(page, base_url):
    await page.goto(f"{base_url}/auth/microsoft#error=access_denied")
    await expect(page.get_by_text("Microsoft sign-in was cancelled")).to_be_visible()


@pytest.mark.asyncio(loop_scope="session")
async def test_security_headers(context, base_url):
    home = await context.request.get(f"{base_url}/")
    assert home.headers["content-security-policy"] == "frame-ancestors 'none'"
    assert home.headers["x-frame-options"] == "DENY"
    assert home.headers["referrer-policy"] == "strict-origin-when-cross-origin"

    for path in ("/verify-email?token=x", "/auth/google"):
        response = await context.request.get(f"{base_url}{path}")
        assert response.headers["referrer-policy"] == "no-referrer", path
