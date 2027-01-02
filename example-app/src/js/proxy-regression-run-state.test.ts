import { describe, expect, it } from "bun:test";
import { createProxyRegressionRunCoordinator } from "./proxy-regression-run-state.js";

describe("proxy-regression-run-state", () => {
  it("buffers id-scoped close events until the proxy browser id is known", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const run = coordinator.beginRun();

    expect(run.recordCloseEventId("proxy-a")).toBe("buffered");
    const assignment = run.assignOpenedProxyId("proxy-b");
    expect(assignment.status).toBe("opened");
    expect(run.runProxyWebViewId).toBe("proxy-b");
    expect(run.recordCloseEventId("proxy-a")).toBe("ignore_mismatch");

    run.clearOpenedId();
    expect(run.recordCloseEventId("proxy-a")).toBe("buffered");
    expect(run.assignOpenedProxyId("proxy-a").status).toBe("early_close");
  });

  it("buffers proxy messages until the opened id is assigned", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const run = coordinator.beginRun();
    const detail = { type: "proxyRegression", state: "passed" };

    expect(run.recordProxyMessage("stale-id", detail)).toBe("buffered");
    const assignment = run.assignOpenedProxyId("current-id");
    expect(assignment.status).toBe("opened");
    expect(assignment.drained?.proxyMessages).toEqual([]);

    expect(run.recordProxyMessage("current-id", detail)).toBe("deliver");
    expect(run.recordPageLoadError("stale-id")).toBe("ignore_mismatch");
  });

  it("replays buffered events for the matching opened id", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const run = coordinator.beginRun();
    const detail = { type: "proxyRegression", state: "failed", reason: "late" };

    expect(run.recordProxyMessage("webview-1", detail)).toBe("buffered");
    expect(run.recordPageLoadError("webview-2")).toBe("buffered");

    const assignment = run.assignOpenedProxyId("webview-1");
    expect(assignment.drained?.proxyMessages).toEqual([detail]);
    expect(assignment.drained?.pageLoadError).toBe(false);
  });

  it("isolates late open results to the run that started the open", () => {
    const coordinator = createProxyRegressionRunCoordinator();
    const first = coordinator.beginRun();
    const second = coordinator.beginRun();

    expect(first.isActiveRun()).toBe(false);
    expect(second.isActiveRun()).toBe(true);
    expect(first.completeRun()).toBe(false);
    expect(first.assignOpenedProxyId("late-from-first").status).toBe("stale");
    expect(second.assignOpenedProxyId("active-second").status).toBe("opened");
    expect(second.runProxyWebViewId).toBe("active-second");
  });
});