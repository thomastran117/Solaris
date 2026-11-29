import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithProviders, signedIn } from "../../test/renderWithProviders";

const { get, patch, put } = vi.hoisted(() => ({
  get: vi.fn(),
  patch: vi.fn(),
  put: vi.fn(),
}));
vi.mock("../../api", () => ({ default: { get, patch, put } }));

const { ProfileCard, toProfileUpdate } = await import("./ProfileCard");
const { PrivacyCard } = await import("./PrivacyCard");

const PROFILE = {
  id: "u1",
  email: "sam@example.test",
  firstName: "Sam",
  lastName: "Shopper",
  phoneNumber: null,
  address: "1 Main St",
  tier: "FREE",
};

beforeEach(() => {
  get.mockReset();
  patch.mockReset();
  put.mockReset();
});

describe("ProfileCard", () => {
  it("shows the profile and saves edits", async () => {
    get.mockResolvedValue({ data: PROFILE });
    patch.mockImplementation((_url: string, body: object) =>
      Promise.resolve({ data: { ...PROFILE, ...body } })
    );
    const user = userEvent.setup();
    renderWithProviders(<ProfileCard />, { auth: signedIn() });

    expect(
      await screen.findByRole("heading", { name: "Sam Shopper" })
    ).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Edit profile" }));
    const first = screen.getByLabelText("First name");
    await user.clear(first);
    await user.type(first, "Samantha");
    await user.click(screen.getByRole("button", { name: "Save profile" }));

    expect(patch).toHaveBeenCalledWith("/profile", {
      firstName: "Samantha",
      lastName: "Shopper",
      address: "1 Main St",
    });
    expect(
      await screen.findByRole("heading", { name: "Samantha Shopper" })
    ).toBeInTheDocument();
  });

  it("validates the phone number", async () => {
    get.mockResolvedValue({ data: PROFILE });
    const user = userEvent.setup();
    renderWithProviders(<ProfileCard />, { auth: signedIn() });

    await user.click(
      await screen.findByRole("button", { name: "Edit profile" })
    );
    await user.type(screen.getByLabelText("Phone"), "call me");
    await user.click(screen.getByRole("button", { name: "Save profile" }));

    expect(
      await screen.findByText("Enter a valid phone number")
    ).toBeInTheDocument();
    expect(patch).not.toHaveBeenCalled();
  });

  it("shows an error state when the profile can't load", async () => {
    get.mockRejectedValue(new Error("down"));
    renderWithProviders(<ProfileCard />, { auth: signedIn() });
    expect(
      await screen.findByText("We couldn't load your profile.")
    ).toBeInTheDocument();
  });

  it("omits an empty phone number, which the backend would reject", () => {
    expect(
      toProfileUpdate({
        firstName: "A",
        lastName: "B",
        phoneNumber: "",
        address: "",
      })
    ).toEqual({ firstName: "A", lastName: "B", address: "" });
  });
});

describe("PrivacyCard", () => {
  it("toggles the tracking opt-out", async () => {
    let stored = false;
    get.mockImplementation(() =>
      Promise.resolve({ data: { trackingOptOut: stored } })
    );
    put.mockImplementation((_url: string, body: { optOut: boolean }) => {
      stored = body.optOut;
      return Promise.resolve({});
    });
    const user = userEvent.setup();
    renderWithProviders(<PrivacyCard />, { auth: signedIn() });

    const box = await screen.findByLabelText(/Don't use my browsing activity/);
    expect(box).not.toBeChecked();
    await user.click(box);

    expect(put).toHaveBeenCalledWith("/users/me/preferences/tracking", {
      optOut: true,
    });
    await waitFor(() => expect(box).toBeChecked());
  });
});
