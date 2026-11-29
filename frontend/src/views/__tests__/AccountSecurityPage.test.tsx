import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithProviders, signedIn } from "../../test/renderWithProviders";

const { get, post, del } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  del: vi.fn(),
}));
vi.mock("../../api", () => ({ default: { get, post, delete: del } }));

const AccountSecurityPage = (await import("../AccountSecurityPage")).default;

const NOW = new Date().toISOString();
// The first data render can lag behind the 1 s findBy default when the whole suite
// runs in parallel.
const LOAD_TIMEOUT = { timeout: 5000 };
const SESSIONS = [
  {
    id: "s-here",
    browser: "Chrome 131",
    os: "Windows",
    deviceType: "DESKTOP",
    ipAddress: "203.0.113.5",
    createdAt: NOW,
    lastUsedAt: NOW,
    current: true,
  },
  {
    id: "s-phone",
    browser: "Safari",
    os: "iOS",
    deviceType: "MOBILE",
    ipAddress: "198.51.100.7",
    createdAt: NOW,
    lastUsedAt: NOW,
    current: false,
  },
];
const DEVICES = [
  {
    id: "d1",
    fingerprint: "fp",
    deviceType: "DESKTOP",
    browser: "Firefox",
    os: "Linux",
    lastIp: "192.0.2.1",
    createdAt: NOW,
    lastSeenAt: NOW,
  },
];

function codeError(status: number, code: string) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: {} },
    apiError: { code, details: null },
  });
}

beforeEach(() => {
  get.mockReset();
  post.mockReset();
  del.mockReset();
  get.mockImplementation((url: string) => {
    if (url === "/auth/sessions") return Promise.resolve({ data: SESSIONS });
    if (url === "/auth/devices") return Promise.resolve({ data: DEVICES });
    return Promise.reject(new Error(`unexpected GET ${url}`));
  });
});

function renderPage() {
  return renderWithProviders(<AccountSecurityPage />, { auth: signedIn() });
}

describe("AccountSecurityPage", () => {
  it("lists sessions with the current one marked and only others revocable", async () => {
    renderPage();
    const list = await screen.findByRole(
      "list",
      { name: "Sessions" },
      LOAD_TIMEOUT
    );

    expect(within(list).getByText("Chrome 131 on Windows")).toBeInTheDocument();
    expect(within(list).getByText("This device")).toBeInTheDocument();
    expect(
      within(list).getByRole("button", { name: "Sign out Safari on iOS" })
    ).toBeInTheDocument();
    expect(
      within(list).queryByRole("button", {
        name: "Sign out Chrome 131 on Windows",
      })
    ).not.toBeInTheDocument();
  });

  it("signs out one session after confirming", async () => {
    del.mockResolvedValue({});
    const user = userEvent.setup();
    renderPage();

    await user.click(
      await screen.findByRole(
        "button",
        { name: "Sign out Safari on iOS" },
        LOAD_TIMEOUT
      )
    );
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Sign out" }));

    expect(del).toHaveBeenCalledWith("/auth/sessions/s-phone");
  });

  it("signs out all other sessions", async () => {
    post.mockResolvedValue({ data: { message: "ok" } });
    const user = userEvent.setup();
    renderPage();

    await user.click(
      await screen.findByRole(
        "button",
        { name: "Sign out other sessions" },
        LOAD_TIMEOUT
      )
    );
    await user.click(
      within(await screen.findByRole("alertdialog")).getByRole("button", {
        name: "Sign out",
      })
    );

    expect(post).toHaveBeenCalledWith("/auth/sessions/revoke-others");
  });

  it("removes a trusted device after confirming", async () => {
    del.mockResolvedValue({});
    const user = userEvent.setup();
    renderPage();

    await user.click(
      await screen.findByRole(
        "button",
        { name: "Remove Firefox on Linux" },
        LOAD_TIMEOUT
      )
    );
    await user.click(
      within(await screen.findByRole("alertdialog")).getByRole("button", {
        name: "Remove device",
      })
    );

    expect(del).toHaveBeenCalledWith("/auth/devices/d1");
  });

  it("shows an error state with retry when sessions fail to load", async () => {
    get.mockImplementation((url: string) =>
      url === "/auth/sessions"
        ? Promise.reject(new Error("down"))
        : Promise.resolve({ data: DEVICES })
    );
    renderPage();
    expect(
      await screen.findByText(
        "We couldn't load your sessions.",
        {},
        LOAD_TIMEOUT
      )
    ).toBeInTheDocument();
    expect(
      screen.getAllByRole("button", { name: /try again|retry/i }).length
    ).toBeGreaterThan(0);
  });

  it("changes the password", async () => {
    post.mockResolvedValue({ data: { message: "ok" } });
    const user = userEvent.setup();
    renderPage();

    await user.type(screen.getByLabelText("Current password"), "Old-pass1!");
    await user.type(screen.getByLabelText("New password"), "N3w-Password!");
    await user.type(
      screen.getByLabelText("Confirm new password"),
      "N3w-Password!"
    );
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(post).toHaveBeenCalledWith("/auth/password/change", {
      currentPassword: "Old-pass1!",
      newPassword: "N3w-Password!",
    });
    await waitFor(() =>
      expect(screen.getByLabelText("Current password")).toHaveValue("")
    );
  });

  it("flags a wrong current password on its field", async () => {
    post.mockRejectedValue(codeError(403, "CURRENT_PASSWORD_INCORRECT"));
    const user = userEvent.setup();
    renderPage();

    await user.type(screen.getByLabelText("Current password"), "Nope-pass1!");
    await user.type(screen.getByLabelText("New password"), "N3w-Password!");
    await user.type(
      screen.getByLabelText("Confirm new password"),
      "N3w-Password!"
    );
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(
      await screen.findByText("That isn't your current password")
    ).toBeInTheDocument();
  });

  it("explains provider-only accounts have no password to change", async () => {
    post.mockRejectedValue(codeError(400, "PASSWORD_NOT_SET"));
    const user = userEvent.setup();
    renderPage();

    await user.type(screen.getByLabelText("Current password"), "anything");
    await user.type(screen.getByLabelText("New password"), "N3w-Password!");
    await user.type(
      screen.getByLabelText("Confirm new password"),
      "N3w-Password!"
    );
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(
      await screen.findByText(/there's no password to change/)
    ).toBeInTheDocument();
    expect(
      screen.getByRole("link", { name: "Set a password" })
    ).toHaveAttribute("href", "/forgot-password");
  });
});
