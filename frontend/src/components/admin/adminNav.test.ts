import { describe, expect, it } from "vitest";
import {
  adminItemForPath,
  canAccessAdminPath,
  hasAdminAccess,
  visibleAdminNav,
  type AdminAccess,
} from "./adminNav";

function hrefs(access: AdminAccess): string[] {
  return visibleAdminNav(access).flatMap((g) => g.items.map((i) => i.href));
}

describe("visibleAdminNav", () => {
  it("shows only the overview to a user with no company or staff role", () => {
    expect(hrefs({ companyId: null, role: "USER", capabilities: [] })).toEqual([
      "/admin",
    ]);
  });

  it("gates company items on capabilities, mirroring the backend", () => {
    const visible = hrefs({
      companyId: "c1",
      role: "USER",
      capabilities: ["FULFILL_ORDERS"],
    });
    expect(visible).toContain("/admin/orders");
    expect(visible).toContain("/admin/drivers");
    // FULFILL_ORDERS staff can see products (as before), but not inventory.
    expect(visible).toContain("/admin/products");
    expect(visible).not.toContain("/admin/purchase-orders");
    expect(visible).not.toContain("/admin/team");
  });

  it("uses MANAGE_INVENTORY for purchase orders and transfers", () => {
    const productsOnly = hrefs({
      companyId: "c1",
      role: "USER",
      capabilities: ["MANAGE_PRODUCTS"],
    });
    expect(productsOnly).not.toContain("/admin/purchase-orders");

    const inventory = hrefs({
      companyId: "c1",
      role: "USER",
      capabilities: ["MANAGE_INVENTORY"],
    });
    expect(inventory).toEqual(
      expect.arrayContaining([
        "/admin/purchase-orders",
        "/admin/inventory-transfers",
        "/admin/bulk-import",
      ])
    );
  });

  it("ignores capabilities without a company", () => {
    expect(
      hrefs({ companyId: null, role: "USER", capabilities: ["MANAGE_COMPANY"] })
    ).toEqual(["/admin"]);
  });

  it("gates platform items on role", () => {
    const support = hrefs({
      companyId: null,
      role: "SUPPORT",
      capabilities: [],
    });
    expect(support).toContain("/admin/disputes");
    expect(support).not.toContain("/admin/feedback");

    const admin = hrefs({ companyId: null, role: "ADMIN", capabilities: [] });
    expect(admin).toEqual(
      expect.arrayContaining(["/admin/disputes", "/admin/feedback"])
    );
  });

  it("drops groups with no visible items", () => {
    const groups = visibleAdminNav({
      companyId: "c1",
      role: "USER",
      capabilities: ["MANAGE_QUOTES"],
    });
    expect(groups.map((g) => g.label)).toEqual([undefined, "Orders"]);
  });
});

describe("hasAdminAccess", () => {
  it("is true for company members and platform staff only", () => {
    expect(hasAdminAccess({ companyId: "c1", role: "USER" })).toBe(true);
    expect(hasAdminAccess({ companyId: null, role: "MODERATOR" })).toBe(true);
    expect(hasAdminAccess({ companyId: null, role: "USER" })).toBe(false);
    expect(hasAdminAccess({ companyId: null, role: null })).toBe(false);
  });
});

describe("adminItemForPath", () => {
  it("maps a page to the most specific nav item", () => {
    expect(adminItemForPath("/admin")?.label).toBe("Overview");
    expect(adminItemForPath("/admin/products/new")?.href).toBe(
      "/admin/products"
    );
    expect(adminItemForPath("/admin/orders/abc")?.href).toBe("/admin/orders");
    expect(adminItemForPath("/dashboard")?.href).toBe("/dashboard");
  });

  it("does not treat a prefix of a word as a parent", () => {
    expect(adminItemForPath("/admin/productsx")).not.toEqual(
      adminItemForPath("/admin/products")
    );
  });
});

describe("canAccessAdminPath", () => {
  const member = (capabilities: AdminAccess["capabilities"]): AdminAccess => ({
    companyId: "c1",
    role: "USER",
    capabilities,
  });

  it("follows the same rules as the nav", () => {
    expect(
      canAccessAdminPath("/admin/orders/1", member(["FULFILL_ORDERS"]))
    ).toBe(true);
    expect(canAccessAdminPath("/admin/team", member(["FULFILL_ORDERS"]))).toBe(
      false
    );
    expect(canAccessAdminPath("/dashboard", member(["READ_ANALYTICS"]))).toBe(
      true
    );
  });

  it("refuses the whole workspace to users without a company or staff role", () => {
    const shopper = { companyId: null, role: "USER", capabilities: [] };
    expect(canAccessAdminPath("/admin", shopper)).toBe(false);
    expect(canAccessAdminPath("/admin/disputes", shopper)).toBe(false);
  });

  it("treats report moderation as an admin-only platform tool", () => {
    // Regression: it was gated by READ_ANALYTICS, which locked admins without a
    // company out of /admin/reports and showed it to company analysts.
    const admin = { companyId: null, role: "ADMIN", capabilities: [] };
    expect(canAccessAdminPath("/admin/reports", admin)).toBe(true);
    expect(
      canAccessAdminPath("/admin/reports", member(["READ_ANALYTICS"]))
    ).toBe(false);
    expect(
      canAccessAdminPath("/admin/reports", {
        companyId: null,
        role: "SUPPORT",
        capabilities: [],
      })
    ).toBe(false);
  });

  it("lets staff reach platform tools but not company pages", () => {
    const support = { companyId: null, role: "SUPPORT", capabilities: [] };
    expect(canAccessAdminPath("/admin/disputes", support)).toBe(true);
    expect(canAccessAdminPath("/admin/feedback", support)).toBe(false);
    expect(canAccessAdminPath("/admin/products", support)).toBe(false);
  });
});
