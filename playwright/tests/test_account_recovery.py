"""Password recovery and account security (#91), against playwright/stub_api.py.

The stub's one-time links: `good` works once, `old` has expired, `used` was already
redeemed, anything else is invalid. `refreshToken=valid` is Sam's session.
"""

import json

import pytest
from playwright.async_api import expect

from stub_api import LOG


def _logged(path: str) -> list[dict]:
    entries = [json.loads(line) for line in LOG.read_text(encoding="utf-8").splitlines() if line]
    return [e for e in entries if e["path"].split("?")[0] == path]


@pytest.mark.asyncio(loop_scope="session")
async def test_forgot_password_from_login_sends_the_request(page, base_url):
    await page.goto(f"{base_url}/login")
    await page.get_by_role("link", name="Forgot password?").click()
    await page.wait_for_url(f"{base_url}/forgot-password")

    await page.get_by_label("Email").fill("sam@example.test")
    await page.get_by_role("button", name="Send reset link").click()

    await expect(page.get_by_role("heading", name="Check your inbox")).to_be_visible()
    body = _logged("/api/auth/password/forgot")[-1]["body"]
    assert body["email"] == "sam@example.test" and "captcha" in body


@pytest.mark.asyncio(loop_scope="session")
async def test_reset_link_sets_a_new_password_once(context, page, base_url):
    await page.goto(f"{base_url}/reset-password#token=good")
    # The token leaves the address bar before the form renders.
    await expect(page.get_by_role("heading", name="Choose a new password")).to_be_visible()
    assert "token" not in page.url

    await page.get_by_label("New password", exact=True).fill("N3w-Password!")
    await page.get_by_label("Confirm new password").fill("N3w-Password!")
    await page.get_by_role("button", name="Update password").click()
    await expect(page.get_by_role("heading", name="Password updated")).to_be_visible()
    assert _logged("/api/auth/password/reset")[-1]["body"] == {"token": "good", "password": "N3w-Password!"}

    # Opening the same link again (a fresh load, as from the email) explains it was used.
    again = await context.new_page()
    await again.goto(f"{base_url}/reset-password#token=good")
    await again.get_by_label("New password", exact=True).fill("An0ther-pass!")
    await again.get_by_label("Confirm new password").fill("An0ther-pass!")
    await again.get_by_role("button", name="Update password").click()
    await expect(again.get_by_role("heading", name="This reset link has already been used")).to_be_visible()
    await again.close()


@pytest.mark.asyncio(loop_scope="session")
async def test_expired_reset_link_offers_a_new_one(page, base_url):
    await page.goto(f"{base_url}/reset-password#token=old")
    await page.get_by_label("New password", exact=True).fill("N3w-Password!")
    await page.get_by_label("Confirm new password").fill("N3w-Password!")
    await page.get_by_role("button", name="Update password").click()
    await expect(page.get_by_role("heading", name="This reset link has expired")).to_be_visible()
    await page.get_by_role("link", name="Send a new reset link").click()
    await page.wait_for_url(f"{base_url}/forgot-password")


@pytest.mark.asyncio(loop_scope="session")
async def test_reset_page_sends_no_referrer(context, base_url):
    response = await context.request.get(f"{base_url}/reset-password")
    assert response.headers["referrer-policy"] == "no-referrer"


@pytest.mark.asyncio(loop_scope="session")
async def test_security_page_lists_sessions_and_signs_one_out(context, page, base_url):
    await context.add_cookies([{"name": "refreshToken", "value": "valid", "url": base_url}])
    await page.goto(f"{base_url}/account")
    await page.get_by_role("link", name="Security").first.click()
    await page.wait_for_url(f"{base_url}/account/security")

    sessions = page.get_by_role("list", name="Sessions")
    await expect(sessions.get_by_text("This device")).to_be_visible()
    await sessions.get_by_role("button", name="Sign out Safari on iOS").click()
    await page.get_by_role("alertdialog").get_by_role("button", name="Sign out").click()

    await expect(page.get_by_text("Session signed out")).to_be_visible()
    assert any(e["method"] == "DELETE" for e in _logged("/api/auth/sessions/s-other"))


@pytest.mark.asyncio(loop_scope="session")
async def test_security_page_rejects_a_wrong_current_password(context, page, base_url):
    await context.add_cookies([{"name": "refreshToken", "value": "valid", "url": base_url}])
    await page.goto(f"{base_url}/account/security")

    await page.get_by_label("Current password").fill("Wrong-pass1!")
    await page.get_by_label("New password", exact=True).fill("N3w-Password!")
    await page.get_by_label("Confirm new password").fill("N3w-Password!")
    await page.get_by_role("button", name="Change password").click()

    await expect(page.get_by_text("That isn't your current password")).to_be_visible()
