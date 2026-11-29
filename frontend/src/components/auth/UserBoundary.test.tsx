import { act, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { describe, expect, it } from "vitest";
import { clearCredentials, setCredentials } from "../../stores/authSlice";
import { renderWithProviders } from "../../test/renderWithProviders";
import { UserBoundary } from "./UserBoundary";

const jwtFor = (sub: string) =>
  `h.${btoa(JSON.stringify({ sub, exp: 4_102_444_800 }))}.s`;

/** Stands in for a page that keeps the user's data in its own component state. */
function StatefulPage() {
  const [revenue, setRevenue] = useState<string | null>(null);
  return (
    <div>
      <button onClick={() => setRevenue("$12,345")}>Load revenue</button>
      <p>{revenue ?? "No revenue loaded"}</p>
    </div>
  );
}

async function renderWithRevenueLoaded(initialUser: string | null) {
  const user = userEvent.setup();
  const view = renderWithProviders(
    <UserBoundary>
      <StatefulPage />
    </UserBoundary>
  );
  if (initialUser)
    act(() =>
      view.store.dispatch(setCredentials({ accessToken: jwtFor(initialUser) }))
    );
  await user.click(screen.getByRole("button", { name: "Load revenue" }));
  expect(screen.getByText("$12,345")).toBeInTheDocument();
  return view;
}

describe("UserBoundary", () => {
  it("drops the previous user's component state when another user takes over", async () => {
    const { store } = await renderWithRevenueLoaded("user-a");

    act(() =>
      store.dispatch(setCredentials({ accessToken: jwtFor("user-b") }))
    );

    expect(screen.queryByText("$12,345")).not.toBeInTheDocument();
    expect(screen.getByText("No revenue loaded")).toBeInTheDocument();
  });

  it("drops component state on sign-out", async () => {
    const { store } = await renderWithRevenueLoaded("user-a");

    act(() => store.dispatch(clearCredentials()));

    expect(screen.getByText("No revenue loaded")).toBeInTheDocument();
  });

  it("keeps state across a refresh for the same user", async () => {
    const { store } = await renderWithRevenueLoaded("user-a");

    act(() =>
      store.dispatch(
        setCredentials({ accessToken: jwtFor("user-a"), companyId: "c1" })
      )
    );

    expect(screen.getByText("$12,345")).toBeInTheDocument();
  });

  it("does not remount when signing in from anonymous (the login flow keeps running)", async () => {
    const { store } = await renderWithRevenueLoaded(null);

    act(() =>
      store.dispatch(setCredentials({ accessToken: jwtFor("user-a") }))
    );

    expect(screen.getByText("$12,345")).toBeInTheDocument();
  });
});
