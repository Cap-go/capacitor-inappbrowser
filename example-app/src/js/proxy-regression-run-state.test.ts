import { describe, expect, it } from "bun:test";
import { createProxyRegressionRunCoordinator } from "./proxy-regression-run-state.js";

describe("proxy-regression-run-state", () => {
  it("buffers id-scoped close events until the proxy browser id is known", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const run = coordinator.beginRun();

    expect(run.recordCloseEventId("proxy-a")).toBe("buffered");
    expect(run.assignOpenedProxyId("proxy-b")).toBe("opened");
    expect(run.runProxyWebViewId).toBe("proxy-b");
    expect(run.recordCloseEventId("proxy-a")).toBe("ignore_mismatch");

    run.clearOpenedId();
    expect(run.recordCloseEventId("proxy-a")).toBe("buffered");
    expect(run.assignOpenedProxyId("proxy-a")).toBe("early_close");
  });

  it("isolates late open results to the run that started the open", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const first = coordinator.beginRun();
    const second = coordinator.beginRun();

    expect(first.isActiveRun()).toBe(false);
    expect(second.isActiveRun()).toBe(true);
    expect(first.completeRun()).toBe(false);
    expect(first.assignOpenedProxyId("late-from-first")).toBe("stale");
    expect(second.assignOpenedProxyId("active-second")).toBe("opened");
    expect(second.runProxyWebViewId).toBe("active-second");
  });
});