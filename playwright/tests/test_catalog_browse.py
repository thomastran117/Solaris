"""#94: browse filters and variant selection survive a reload; unavailable variants can't be bought.

Runs against playwright/stub_api.py: VARIANT_PRODUCT has one in-stock (Black) and one sold-out
(Silver) variant, and a search for q=outage answers 503 like the backend with Elasticsearch down.
"""

import re

import pytest
from playwright.async_api import expect

from stub_api import VARIANT_PRODUCT_ID


@pytest.mark.asyncio(loop_scope="session")
async def test_filters_and_sort_survive_a_reload(page, base_url):
    await page.goto(f"{base_url}/browse?category=Audio&sort=price&direction=asc&inStock=true")

    sort = page.get_by_role("combobox", name="Sort products")
    await expect(sort).to_have_value("1")  # Price: Low to High
    await expect(page.get_by_role("checkbox", name="In stock only").first).to_be_checked()
    await expect(page.get_by_role("button", name="Remove filter In stock")).to_be_visible()

    await page.reload()

    await expect(sort).to_have_value("1")
    await expect(page.get_by_role("checkbox", name="In stock only").first).to_be_checked()
    await expect(page.get_by_role("button", name="Remove filter Audio")).to_be_visible()


@pytest.mark.asyncio(loop_scope="session")
async def test_a_failed_search_shows_an_error_not_an_empty_result(page, base_url):
    await page.goto(f"{base_url}/browse?q=outage")

    # Next.js renders its own (empty) route announcer with role="alert"; match the error state.
    await expect(page.get_by_role("alert").filter(has_text="Search is unavailable")).to_be_visible()
    await expect(page.get_by_role("button", name=re.compile("Try again"))).to_be_visible()
    await expect(page.get_by_text("No products found")).to_have_count(0)


@pytest.mark.asyncio(loop_scope="session")
async def test_add_to_cart_waits_for_a_variant(page, base_url):
    await page.goto(f"{base_url}/products/{VARIANT_PRODUCT_ID}")

    button = page.get_by_role("button", name="Select a variant")
    await expect(button).to_be_disabled()

    await page.get_by_role("radio", name="Black").click()
    await expect(page.get_by_role("button", name="Add to cart")).to_be_enabled()


@pytest.mark.asyncio(loop_scope="session")
async def test_selected_variant_survives_a_reload(page, base_url):
    await page.goto(f"{base_url}/products/{VARIANT_PRODUCT_ID}")
    await page.get_by_role("radio", name="Black").click()
    await expect(page).to_have_url(re.compile(r"\?variant=v-black$"))

    await page.reload()

    await expect(page.get_by_role("radio", name="Black")).to_have_attribute("aria-checked", "true")
    await expect(page.get_by_role("button", name="Add to cart")).to_be_enabled()


@pytest.mark.asyncio(loop_scope="session")
async def test_sold_out_variant_cannot_reach_add_to_cart(page, base_url):
    await page.goto(f"{base_url}/products/{VARIANT_PRODUCT_ID}?variant=v-silver")

    await expect(page.get_by_role("radio", name="Silver (sold out)")).to_have_attribute("aria-checked", "true")
    await expect(page.get_by_text("Out of stock").first).to_be_visible()
    await expect(page.get_by_role("button", name="Add to cart")).to_have_count(0)
