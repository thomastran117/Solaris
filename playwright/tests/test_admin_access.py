"""Seller-workspace role gating (#92), against playwright/stub_api.py.

The frontend refuses workspace pages that the user's role or company capabilities don't
cover, even when they are opened directly. The backend remains the authority. These
tests only check that nobody lands on a page whose every request would be refused.
"""

import pytest
from playwright.async_api import expect

DENIED = "You don't have access to this page"


async def _session(context, base_url, value):
    await context.add_cookies([{"name": "refreshToken", "value": value, "url": base_url}])


@pytest.mark.asyncio(loop_scope="session")
@pytest.mark.parametrize("path", ["/admin", "/admin/disputes", "/admin/products"])
async def test_a_shopper_is_refused_the_seller_workspace(context, page, base_url, path):
    await _session(context, base_url, "valid")
    await page.goto(f"{base_url}{path}")
    await expect(page.get_by_text(DENIED)).to_be_visible()


@pytest.mark.asyncio(loop_scope="session")
async def test_a_company_owner_reaches_capability_gated_pages(context, page, base_url):
    await _session(context, base_url, "vendor")
    await page.goto(f"{base_url}/admin/products")
    await expect(page.get_by_role("link", name="Products").first).to_be_visible()
    await expect(page.get_by_text(DENIED)).to_have_count(0)


@pytest.mark.asyncio(loop_scope="session")
async def test_a_company_member_without_a_staff_role_is_refused_platform_tools(context, page, base_url):
    await _session(context, base_url, "vendor")
    await page.goto(f"{base_url}/admin/feedback")
    await expect(page.get_by_text(DENIED)).to_be_visible()
