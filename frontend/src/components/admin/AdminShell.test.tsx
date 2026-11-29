import { screen, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { setMockUrl } from "../../test/nextNavigation";
import { renderWithProviders, signedIn } from "../../test/renderWithProviders";

const { describeMyAccess } = vi.hoisted(() => ({ describeMyAccess: vi.fn() }));
vi.mock("../../api/team", () => ({ teamApi: { describeMyAccess } }));
vi.mock("../../api", () => ({ default: { post: vi.fn(), get: vi.fn() } }));

const { AdminShell } = await import("./AdminShell");

function sidebar() {
  // The desktop sidebar and the (closed) mobile sheet share the nav; the
  // sheet isn't rendered until opened, so there is exactly one here.
  return screen.getByRole("navigation", { name: "Seller dashboard" });
}

describe("AdminShell", () => {
  beforeEach(() => {
    describeMyAccess.mockReset();
  });

  it("lists only the areas the member's capabilities allow", async () => {
    describeMyAccess.mockResolvedValue({
      data: { capabilities: ["FULFILL_ORDERS", "MANAGE_COMPANY"] },
    });
    setMockUrl("/admin/orders");
    renderWithProviders(<AdminShell>content</AdminShell>, {
      auth: signedIn({ companyId: "c1" }),
    });

    const orders = await within(sidebar()).findByRole("link", {
      name: "Orders",
    });
    expect(orders).toHaveAttribute("aria-current", "page");
    expect(
      within(sidebar()).getByRole("link", { name: "Team" })
    ).toBeInTheDocument();
    expect(
      within(sidebar()).queryByRole("link", { name: "Purchase orders" })
    ).not.toBeInTheDocument();
    expect(describeMyAccess).toHaveBeenCalledWith("c1");
  });

  it("shows platform tools to staff without a company", () => {
    renderWithProviders(<AdminShell>content</AdminShell>, {
      auth: signedIn({ role: "SUPPORT" }),
    });
    expect(
      within(sidebar()).getByRole("link", { name: "Chargebacks" })
    ).toHaveAttribute("href", "/admin/disputes");
    expect(describeMyAccess).not.toHaveBeenCalled();
  });

  it("renders its children in the main landmark", () => {
    renderWithProviders(<AdminShell>Page body</AdminShell>, {
      auth: signedIn({ role: "ADMIN" }),
    });
    expect(screen.getByRole("main")).toHaveTextContent("Page body");
    expect(screen.getByRole("link", { name: /Back to store/ })).toHaveAttribute(
      "href",
      "/"
    );
  });

  it("refuses a page the member's capabilities don't cover, even opened directly", async () => {
    describeMyAccess.mockResolvedValue({
      data: { capabilities: ["FULFILL_ORDERS", "READ_PRODUCTS"] },
    });
    setMockUrl("/admin/team");
    renderWithProviders(<AdminShell>Team page</AdminShell>, {
      auth: signedIn({ companyId: "c1" }),
    });

    expect(
      await screen.findByText("You don't have access to this page")
    ).toBeInTheDocument();
    expect(screen.getByRole("main")).not.toHaveTextContent("Team page");
  });

  it("holds capability-gated pages while capabilities load", () => {
    describeMyAccess.mockReturnValue(new Promise(() => {}));
    setMockUrl("/admin/products/new");
    renderWithProviders(<AdminShell>Editor</AdminShell>, {
      auth: signedIn({ companyId: "c1" }),
    });

    expect(screen.getByRole("status", { name: "Loading" })).toBeInTheDocument();
    expect(screen.getByRole("main")).not.toHaveTextContent("Editor");
  });

  it("renders a sub-page when the parent area is allowed", async () => {
    describeMyAccess.mockResolvedValue({
      data: { capabilities: ["MANAGE_PRODUCTS"] },
    });
    setMockUrl("/admin/products/new");
    renderWithProviders(<AdminShell>Editor</AdminShell>, {
      auth: signedIn({ companyId: "c1" }),
    });

    expect(await screen.findByText("Editor")).toBeInTheDocument();
  });

  it("refuses staff-only pages to a shopper and the workspace to non-sellers", () => {
    setMockUrl("/admin/disputes");
    const { unmount } = renderWithProviders(<AdminShell>Disputes</AdminShell>, {
      auth: signedIn({ role: "USER" }),
    });
    expect(
      screen.getByText("You don't have access to this page")
    ).toBeInTheDocument();
    unmount();

    setMockUrl("/admin");
    renderWithProviders(<AdminShell>Overview</AdminShell>, {
      auth: signedIn({ role: "USER" }),
    });
    expect(
      screen.getByText("You don't have access to this page")
    ).toBeInTheDocument();
  });
});
