import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { StrictMode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithProviders } from "../../test/renderWithProviders";

const { post } = vi.hoisted(() => ({ post: vi.fn() }));
vi.mock("../../api", () => ({ default: { post, get: vi.fn() } }));

const ForgotPasswordPage = (await import("../ForgotPasswordPage")).default;
const ResetPasswordPage = (await import("../ResetPasswordPage")).default;

function codeError(status: number, code: string) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: {} },
    apiError: { code, details: null },
  });
}

beforeEach(() => {
  post.mockReset();
});

afterEach(() => {
  window.history.replaceState({}, "", "/");
});

describe("ForgotPasswordPage", () => {
  it("sends the email and captcha, then confirms without saying whether an account exists", async () => {
    post.mockResolvedValue({ data: { message: "ok" } });
    const user = userEvent.setup();
    renderWithProviders(<ForgotPasswordPage />);

    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.click(screen.getByRole("button", { name: "Send reset link" }));

    expect(post).toHaveBeenCalledWith("/auth/password/forgot", {
      email: "sam@example.test",
      captcha: "",
    });
    expect(
      await screen.findByRole("heading", { name: "Check your inbox" })
    ).toBeInTheDocument();
    expect(
      screen.getByText(/If an account uses sam@example.test/)
    ).toBeInTheDocument();
  });

  it("validates the email before sending", async () => {
    const user = userEvent.setup();
    renderWithProviders(<ForgotPasswordPage />);
    await user.click(screen.getByRole("button", { name: "Send reset link" }));
    expect(
      await screen.findByText("Enter your email address")
    ).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("shows a rate-limit error", async () => {
    post.mockRejectedValue(codeError(429, "TOO_MANY_REQUEST"));
    const user = userEvent.setup();
    renderWithProviders(<ForgotPasswordPage />);
    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.click(screen.getByRole("button", { name: "Send reset link" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /Too many attempts/
    );
  });
});

describe("ResetPasswordPage", () => {
  async function submitNewPassword(password = "N3w-Password!") {
    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("New password"), password);
    await user.type(screen.getByLabelText("Confirm new password"), password);
    await user.click(screen.getByRole("button", { name: "Update password" }));
  }

  it("reads the token from the fragment, scrubs it, and resets the password", async () => {
    window.history.replaceState({}, "", "/reset-password#token=reset-tok");
    post.mockResolvedValue({ data: { message: "ok" } });
    renderWithProviders(<ResetPasswordPage />);

    await submitNewPassword();

    expect(window.location.hash).toBe("");
    expect(post).toHaveBeenCalledWith("/auth/password/reset", {
      token: "reset-tok",
      password: "N3w-Password!",
    });
    expect(
      await screen.findByRole("heading", { name: "Password updated" })
    ).toBeInTheDocument();
  });

  it("enforces the password rules before sending", async () => {
    window.history.replaceState({}, "", "/reset-password#token=reset-tok");
    renderWithProviders(<ResetPasswordPage />);

    await submitNewPassword("weakpass");

    expect(
      await screen.findByText("Your password doesn't meet all the requirements")
    ).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it.each([
    ["TOKEN_EXPIRED", "This reset link has expired"],
    ["TOKEN_USED", "This reset link has already been used"],
    ["TOKEN_INVALID", "This reset link isn't valid"],
  ])("explains %s and links to a new request", async (code, heading) => {
    window.history.replaceState({}, "", "/reset-password#token=t");
    post.mockRejectedValue(codeError(400, code));
    renderWithProviders(<ResetPasswordPage />);

    await submitNewPassword();

    expect(
      await screen.findByRole("heading", { name: heading })
    ).toBeInTheDocument();
    expect(
      screen.getByRole("link", { name: "Send a new reset link" })
    ).toHaveAttribute("href", "/forgot-password");
  });

  it("still reaches the form under StrictMode (the token is read once, then kept in a ref)", async () => {
    window.history.replaceState({}, "", "/reset-password#token=reset-tok");
    post.mockResolvedValue({ data: { message: "ok" } });
    renderWithProviders(
      <StrictMode>
        <ResetPasswordPage />
      </StrictMode>
    );

    expect(
      await screen.findByRole("heading", { name: "Choose a new password" })
    ).toBeInTheDocument();
    await submitNewPassword();
    expect(post).toHaveBeenCalledWith("/auth/password/reset", {
      token: "reset-tok",
      password: "N3w-Password!",
    });
  });

  it("treats a link without a token as invalid", async () => {
    window.history.replaceState({}, "", "/reset-password");
    renderWithProviders(<ResetPasswordPage />);
    expect(
      await screen.findByRole("heading", {
        name: "This reset link isn't valid",
      })
    ).toBeInTheDocument();
  });
});
