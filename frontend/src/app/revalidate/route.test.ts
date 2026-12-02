import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("next/cache", () => ({ revalidateTag: vi.fn() }));
import { revalidateTag } from "next/cache";
import { POST } from "./route";

function request(body: unknown, secret?: string) {
  return new Request("http://localhost/revalidate", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      ...(secret !== undefined ? { "x-revalidate-secret": secret } : {}),
    },
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

describe("POST /revalidate", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.stubEnv("REVALIDATE_SECRET", "s3cret");
  });
  afterEach(() => vi.unstubAllEnvs());

  it("rejects a missing or wrong secret", async () => {
    expect((await POST(request({ tags: ["product:p1"] }))).status).toBe(401);
    expect((await POST(request({ tags: ["product:p1"] }, "nope"))).status).toBe(
      401
    );
    expect(revalidateTag).not.toHaveBeenCalled();
  });

  it("rejects every call when no secret is configured", async () => {
    vi.stubEnv("REVALIDATE_SECRET", "");
    expect((await POST(request({ tags: ["product:p1"] }, ""))).status).toBe(
      401
    );
  });

  it("expires each distinct, well-formed tag immediately", async () => {
    const res = await POST(
      request(
        { tags: ["product:p1", "collection:winter-sound", "product:p1"] },
        "s3cret"
      )
    );

    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ revalidated: true, count: 3 });
    expect(revalidateTag).toHaveBeenCalledWith("product:p1", { expire: 0 });
    expect(revalidateTag).toHaveBeenCalledWith("collection:winter-sound", {
      expire: 0,
    });
  });

  it("expires the sitemap feeds with any product or collection change", async () => {
    await POST(request({ tags: ["product:p1"] }, "s3cret"));
    expect(revalidateTag).toHaveBeenCalledWith("sitemap", { expire: 0 });

    vi.clearAllMocks();
    await POST(request({ tags: ["collections:featured"] }, "s3cret"));
    expect(revalidateTag).not.toHaveBeenCalledWith("sitemap", {
      expire: 0,
    });

    vi.clearAllMocks();
    await POST(request({ tags: ["collection:a", "sitemap"] }, "s3cret"));
    expect(revalidateTag).toHaveBeenCalledTimes(2);
  });

  it("refuses arbitrary tags and malformed bodies", async () => {
    expect(
      (await POST(request({ tags: ["anything-else"] }, "s3cret"))).status
    ).toBe(400);
    expect((await POST(request({ tags: [] }, "s3cret"))).status).toBe(400);
    expect((await POST(request("not json", "s3cret"))).status).toBe(400);
    expect(revalidateTag).not.toHaveBeenCalled();
  });
});
