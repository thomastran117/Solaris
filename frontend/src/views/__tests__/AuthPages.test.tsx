import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { StrictMode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { mockRouter } from "../../test/nextNavigation";
import { renderWithProviders } from "../../test/renderWithProviders";
import { sessionRestoreSettled } from "../../stores/authSlice";

const { post, get } = vi.hoisted(() => ({ post: vi.fn(), get: vi.fn() }));
vi.mock("../../api", () => ({ default: { post, get } }));

const LoginPage = (await import("../LoginPage")).default;
const SignupPage = (await import("../SignupPage")).default;
const VerifyTokenPage = (await import("../VerifyTokenPage")).default;

// setCredentials ignores tokens that aren't an unexpired JWT.
const ACCESS_TOKEN = `h.${btoa(JSON.stringify({ exp: 4_102_444_800 }))}.s`;
const SESSION = {
  token: ACCESS_TOKEN,
  email: "sam@example.test",
  usertype: "USER",
  tier: "FREE",
};

function codeError(
  status: number,
  code: string,
  details: Record<string, unknown> | null = null
) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: {} },
    apiError: { code, details },
  });
}

function httpError(status: number, apiMessage?: string) {
  return Object.assign(new Error(`HTTP ${status}`), {
    isAxiosError: true,
    response: { status, data: {} },
    apiMessage,
  });
}

beforeEach(() => {
  post.mockReset();
  get.mockReset().mockRejectedValue(httpError(404)); // no company membership
});

afterEach(() => {
  window.history.replaceState({}, "", "/");
});

describe("LoginPage", () => {
  it("validates before calling the API", async () => {
    const user = userEvent.setup();
    renderWithProviders(<LoginPage />);
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(
      await screen.findByText("Enter your email address")
    ).toBeInTheDocument();
    expect(screen.getByText("Enter your password")).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("sends a captcha field and signs in", async () => {
    post.mockResolvedValue({ data: SESSION });
    const user = userEvent.setup();
    const { store } = renderWithProviders(<LoginPage />);
    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.type(screen.getByLabelText("Password"), "Correct1!horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    await waitFor(() => expect(mockRouter.replace).toHaveBeenCalledWith("/"));
    expect(post).toHaveBeenCalledWith("/auth/login", {
      email: "sam@example.test",
      password: "Correct1!horse",
      // No site key in tests, so the field is present but empty.
      captcha: "",
    });
    expect(store.getState().auth).toMatchObject({
      accessToken: ACCESS_TOKEN,
      email: "sam@example.test",
    });
  });

  it("shows one message for bad credentials", async () => {
    post.mockRejectedValue(httpError(401, "Bad credentials"));
    const user = userEvent.setup();
    renderWithProviders(<LoginPage />);
    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.type(screen.getByLabelText("Password"), "wrongpassword");
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Invalid email or password."
    );
    expect(mockRouter.replace).not.toHaveBeenCalled();
  });

  it("explains device verification instead of signing in", async () => {
    post.mockResolvedValue({
      data: { status: "DEVICE_VERIFICATION_REQUIRED" },
    });
    const user = userEvent.setup();
    renderWithProviders(<LoginPage />);
    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.type(screen.getByLabelText("Password"), "Correct1!horse");
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(
      await screen.findByText(/emailed you a link to approve it/)
    ).toBeInTheDocument();
    expect(mockRouter.replace).not.toHaveBeenCalled();
  });

  it("carries ?next= to the sign-up link", async () => {
    window.history.replaceState({}, "", "/login?next=%2Forders");
    const user = userEvent.setup();
    renderWithProviders(<LoginPage />);
    await user.click(screen.getByRole("link", { name: "Create an account" }));
    expect(mockRouter.push).toHaveBeenCalledWith("/signup?next=%2Forders");
  });
});

describe("SignupPage", () => {
  async function fill(password: string, confirm = password) {
    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Email"), "new@example.test");
    await user.type(screen.getByLabelText("Password"), password);
    await user.type(screen.getByLabelText("Confirm password"), confirm);
    return user;
  }

  it("lists unmet password rules and blocks weak passwords", async () => {
    renderWithProviders(<SignupPage />);
    const user = await fill("weakpass");
    expect(screen.getByText("An uppercase letter")).toHaveTextContent(
      "(not met)"
    );
    expect(screen.getByText("At least 8 characters")).toHaveTextContent(
      "(met)"
    );
    await user.click(screen.getByRole("checkbox"));
    await user.click(screen.getByRole("button", { name: "Create account" }));
    expect(
      await screen.findByText("Your password doesn't meet all the requirements")
    ).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("requires accepted terms, then matching passwords", async () => {
    renderWithProviders(<SignupPage />);
    const user = await fill("Str0ng!pass", "Str0ng!pasz");
    await user.click(screen.getByRole("button", { name: "Create account" }));
    expect(
      await screen.findByText("Accept the terms and privacy policy to continue")
    ).toBeInTheDocument();

    await user.click(screen.getByRole("checkbox"));
    await user.click(screen.getByRole("button", { name: "Create account" }));
    expect(
      await screen.findByText("Passwords don't match")
    ).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("creates the account and shows the inbox step", async () => {
    post.mockResolvedValue({ data: { message: "Verification email sent" } });
    renderWithProviders(<SignupPage />);
    const user = await fill("Str0ng!pass");
    await user.click(screen.getByRole("checkbox"));
    await user.click(screen.getByRole("button", { name: "Create account" }));

    expect(
      await screen.findByRole("heading", { name: "Check your inbox" })
    ).toBeInTheDocument();
    expect(screen.getByText("new@example.test")).toBeInTheDocument();
    expect(post).toHaveBeenCalledWith("/auth/signup", {
      email: "new@example.test",
      password: "Str0ng!pass",
      captcha: "",
    });
  });

  it("shows the backend's reason when signup is rejected", async () => {
    post.mockRejectedValue(
      httpError(409, "An account with this email already exists.")
    );
    renderWithProviders(<SignupPage />);
    const user = await fill("Str0ng!pass");
    await user.click(screen.getByRole("checkbox"));
    await user.click(screen.getByRole("button", { name: "Create account" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "An account with this email already exists."
    );
  });
});

describe("VerifyTokenPage", () => {
  it("verifies an email token exactly once, even under StrictMode, sending it in the body", async () => {
    window.history.replaceState({}, "", "/verify-email#token=abc");
    post.mockResolvedValue({ data: { message: "ok" } });
    renderWithProviders(
      <StrictMode>
        <VerifyTokenPage kind="email" />
      </StrictMode>
    );
    expect(
      await screen.findByRole("heading", { name: "Email verified" })
    ).toBeInTheDocument();
    expect(post).toHaveBeenCalledTimes(1);
    expect(post).toHaveBeenCalledWith("/auth/verify", { token: "abc" });
  });

  it("removes the token from the address bar", async () => {
    window.history.replaceState({}, "", "/verify-email?ref=mail#token=abc");
    post.mockResolvedValue({ data: { message: "ok" } });
    renderWithProviders(<VerifyTokenPage kind="email" />);
    await screen.findByRole("heading", { name: "Email verified" });
    expect(window.location.hash).toBe("");
    expect(window.location.search).toBe("?ref=mail");
  });

  it("still accepts ?token= links from older emails", async () => {
    window.history.replaceState({}, "", "/verify-email?token=legacy");
    post.mockResolvedValue({ data: { message: "ok" } });
    renderWithProviders(<VerifyTokenPage kind="email" />);
    await screen.findByRole("heading", { name: "Email verified" });
    expect(post).toHaveBeenCalledWith("/auth/verify", { token: "legacy" });
    expect(window.location.search).toBe("");
  });

  it("explains an expired link and offers a new one", async () => {
    window.history.replaceState({}, "", "/verify-email#token=old");
    post.mockRejectedValue(codeError(400, "TOKEN_EXPIRED"));
    renderWithProviders(<VerifyTokenPage kind="email" />);
    expect(
      await screen.findByRole("heading", {
        name: "This verification link has expired",
      })
    ).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Send a new verification link" })
    ).toBeInTheDocument();
  });

  it("treats a used email link as already verified", async () => {
    window.history.replaceState({}, "", "/verify-email#token=used");
    post.mockRejectedValue(codeError(400, "TOKEN_USED"));
    renderWithProviders(<VerifyTokenPage kind="email" />);
    expect(
      await screen.findByRole("heading", {
        name: "This email is already verified",
      })
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Sign in" })).toHaveAttribute(
      "href",
      "/login"
    );
    expect(
      screen.queryByRole("button", { name: /verification link/ })
    ).not.toBeInTheDocument();
  });

  it("sends a new verification link from the failure page", async () => {
    window.history.replaceState({}, "", "/verify-email#token=bogus");
    post.mockRejectedValueOnce(codeError(400, "TOKEN_INVALID"));
    post.mockResolvedValueOnce({ data: { message: "sent" } });
    const user = userEvent.setup();
    renderWithProviders(<VerifyTokenPage kind="email" />);

    await screen.findByRole("heading", {
      name: "We couldn't verify your email",
    });
    await user.type(screen.getByLabelText("Email"), "sam@example.test");
    await user.click(
      screen.getByRole("button", { name: "Send a new verification link" })
    );

    expect(post).toHaveBeenLastCalledWith("/auth/verify/resend", {
      email: "sam@example.test",
      captcha: "",
    });
    expect(
      await screen.findByText(/a new link is on its way/)
    ).toBeInTheDocument();
  });

  it("handles a link with no token without calling the API", async () => {
    window.history.replaceState({}, "", "/verify-email");
    renderWithProviders(<VerifyTokenPage kind="email" />);
    expect(
      await screen.findByText(/missing its verification code/)
    ).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("waits for the page-load session restore before consuming a device link", async () => {
    window.history.replaceState({}, "", "/verify-device#token=dev");
    post.mockResolvedValue({ data: SESSION });
    const { store } = renderWithProviders(<VerifyTokenPage kind="device" />, {
      auth: { sessionRestored: false },
    });
    // A late refresh failure would otherwise wipe the session this creates.
    expect(post).not.toHaveBeenCalled();
    act(() => {
      store.dispatch(sessionRestoreSettled());
    });
    await waitFor(() => expect(mockRouter.replace).toHaveBeenCalledWith("/"));
    expect(post).toHaveBeenCalledTimes(1);
    expect(store.getState().auth.accessToken).toBe(ACCESS_TOKEN);
  });

  it("signs the device in after approval", async () => {
    window.history.replaceState({}, "", "/verify-device#token=dev");
    post.mockResolvedValue({ data: SESSION });
    const { store } = renderWithProviders(<VerifyTokenPage kind="device" />);
    await waitFor(() => expect(mockRouter.replace).toHaveBeenCalledWith("/"));
    expect(post).toHaveBeenCalledWith("/auth/verify-device", { token: "dev" });
    expect(store.getState().auth.accessToken).toBe(ACCESS_TOKEN);
  });

  it("explains an expired device link without offering an email resend", async () => {
    window.history.replaceState({}, "", "/verify-device#token=old");
    post.mockRejectedValue(codeError(400, "TOKEN_EXPIRED"));
    renderWithProviders(<VerifyTokenPage kind="device" />);
    expect(
      await screen.findByRole("heading", {
        name: "This approval link has expired",
      })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: /verification link/ })
    ).not.toBeInTheDocument();
  });
});

describe("LoginPage account status", () => {
  async function signIn(email = "sam@example.test") {
    const user = userEvent.setup();
    renderWithProviders(<LoginPage />);
    await user.type(screen.getByLabelText("Email"), email);
    await user.type(screen.getByLabelText("Password"), "correct horse battery");
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    return user;
  }

  it("offers a new verification link for a pending account", async () => {
    post.mockRejectedValueOnce(codeError(403, "ACCOUNT_PENDING_VERIFICATION"));
    const user = await signIn();

    expect(await screen.findByRole("alert")).toHaveTextContent(
      /Verify your email address/
    );
    post.mockResolvedValueOnce({ data: { message: "sent" } });
    await user.click(
      screen.getByRole("button", { name: "Send a new verification link" })
    );
    expect(post).toHaveBeenLastCalledWith("/auth/verify/resend", {
      email: "sam@example.test",
      captcha: "",
    });
  });

  it("names a suspended account", async () => {
    post.mockRejectedValueOnce(codeError(403, "ACCOUNT_SUSPENDED"));
    await signIn();
    expect(await screen.findByRole("alert")).toHaveTextContent(/suspended/);
  });

  it("says when to try again after a lockout", async () => {
    post.mockRejectedValueOnce(
      codeError(429, "ACCOUNT_LOCKED", { retryAfterSeconds: 600 })
    );
    await signIn();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /Try again in 10 minutes/
    );
  });

  it("keeps one message for wrong credentials", async () => {
    post.mockRejectedValueOnce(codeError(401, "UNAUTHORIZED"));
    await signIn();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Invalid email or password."
    );
  });

  it("links to password recovery", () => {
    renderWithProviders(<LoginPage />);
    expect(
      screen.getByRole("link", { name: "Forgot password?" })
    ).toHaveAttribute("href", "/forgot-password");
  });
});
