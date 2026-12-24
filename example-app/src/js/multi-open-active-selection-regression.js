import { Capacitor } from "@capacitor/core";
import { InAppBrowser } from "@capgo/capacitor-inappbrowser";
import {
  scheduleHarnessAttach,
  syncMaestroNativeReady,
  syncMaestroNativeRunning,
  syncMaestroNativeStatus,
} from "./maestro-native-harness.js";
import { openQaToolsPanel } from "./qa-tools.js";

const harnessState = {
  attached: false,
  pending: false,
};

const OPEN_URLS = [
  "https://preserve-active-a.example.test/",
  "https://preserve-active-b.example.test/",
  "https://preserve-active-c.example.test/",
];

const HARNESS_DONE_BANNER = "Multi-open harness done";
const ISSUE_824_REFUSAL_TEXT = "Failed to present webview";
const HARNESS_FAIL_BANNER_PREFIX = "Multi-open failed:";

export function attachMultiOpenActiveSelectionHarness() {
  if (harnessState.attached) {
    return;
  }

  const readyBanner = document.getElementById("maestro-ready-banner");
  const runButton = document.getElementById("maestro-run-multi-open-active-selection");
  const status = document.getElementById("maestro-multi-open-active-selection-status");
  const details = document.getElementById("maestro-multi-open-active-selection-details");

  if (!readyBanner || !runButton || !status || !details) {
    scheduleHarnessAttach(attachMultiOpenActiveSelectionHarness, () => harnessState);
    return;
  }

  harnessState.attached = true;

  const setStatus = (text, detailText = "") => {
    status.textContent = text;
    details.textContent = detailText;
    syncMaestroNativeStatus(text, detailText);
  };

  const describePluginError = (error) => {
    if (error == null) {
      return "unknown error";
    }
    if (typeof error === "string") {
      return error;
    }
    const parts = [];
    if (error instanceof Error && error.message) {
      parts.push(error.message);
    }
    if (typeof error === "object" && error.errorMessage) {
      parts.push(String(error.errorMessage));
    }
    try {
      parts.push(JSON.stringify(error));
    } catch (_jsonError) {
      parts.push(String(error));
    }
    if (!parts.includes(String(error))) {
      parts.push(String(error));
    }
    return [...new Set(parts.filter(Boolean))].join(" ");
  };

  const isIssue824Refusal = (error) => describePluginError(error).includes(ISSUE_824_REFUSAL_TEXT);

  const setHarnessFailureBanner = (summary, detailText = "") => {
    const headline = `${HARNESS_FAIL_BANNER_PREFIX} ${summary}`.slice(0, 160);
    readyBanner.textContent = headline;
    setStatus("Multi-open harness failed", detailText || summary);
    console.log("[MultiOpenActiveSelection]", headline, detailText || summary);
  };

  const closeOpenedIds = async (openedIds) => {
    for (const id of [...openedIds].reverse()) {
      await InAppBrowser.close({ id, isAnimated: false });
    }
    openedIds.length = 0;
  };

  readyBanner.textContent = "Maestro Ready";
  openQaToolsPanel();
  runButton.disabled = false;
  syncMaestroNativeReady(true);
  setStatus("Not started");

  window.__capgoRunMaestroMultiOpenActiveSelection = () => {
    runButton.click();
  };

  runButton.addEventListener("click", async () => {
    readyBanner.textContent = "Maestro Ready";
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    const openedIds = [];
    let harnessSucceeded = false;
    let harnessDetail = "";
    let failureBannerSet = false;
    const platform = Capacitor.getPlatform();
    try {
      if (platform === "ios") {
        setStatus("Opening webviews A and B in parallel (expected B refusal)", OPEN_URLS[0]);
        const [firstOutcome, secondOutcome] = await Promise.allSettled([
          InAppBrowser.openWebView({ url: OPEN_URLS[0] }),
          InAppBrowser.openWebView({ url: OPEN_URLS[1] }),
        ]);
        if (firstOutcome.status !== "fulfilled") {
          const detail = describePluginError(firstOutcome.reason);
          setHarnessFailureBanner(`first open failed: ${detail}`, detail);
          failureBannerSet = true;
          throw firstOutcome.reason;
        }
        openedIds.push(firstOutcome.value.id);
        setStatus("Open A ok", `id=${firstOutcome.value.id}`);
        if (secondOutcome.status === "fulfilled") {
          openedIds.push(secondOutcome.value.id);
          const detail = `second visible open unexpectedly succeeded on iOS id=${secondOutcome.value.id}`;
          setHarnessFailureBanner(detail, detail);
          failureBannerSet = true;
        } else {
          const detail = describePluginError(secondOutcome.reason);
          if (!isIssue824Refusal(secondOutcome.reason)) {
            setHarnessFailureBanner(detail, detail);
            failureBannerSet = true;
            throw secondOutcome.reason;
          }
          harnessDetail = `${ISSUE_824_REFUSAL_TEXT}: ${detail}`;
          harnessSucceeded = true;
          await closeOpenedIds(openedIds);
          setStatus(HARNESS_DONE_BANNER, harnessDetail);
          readyBanner.textContent = HARNESS_DONE_BANNER;
          console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, harnessDetail);
        }
      } else {
        setStatus("Opening webview A", OPEN_URLS[0]);
        const first = await InAppBrowser.openWebView({ url: OPEN_URLS[0] });
        openedIds.push(first.id);
        setStatus("Open A ok", `id=${first.id}`);
        for (let index = 1; index < OPEN_URLS.length; index += 1) {
          const label = String.fromCharCode(65 + index);
          setStatus(`Opening webview ${label}`, OPEN_URLS[index]);
          const result = await InAppBrowser.openWebView({ url: OPEN_URLS[index] });
          openedIds.push(result.id);
          setStatus(`Open ${label} ok`, `id=${result.id}`);
        }
        harnessDetail = `ids=${openedIds.join(",")}`;
        harnessSucceeded = true;
        console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, openedIds.join(","));
      }
    } catch (error) {
      const detail = describePluginError(error);
      if (!failureBannerSet) {
        setHarnessFailureBanner(detail, detail);
        failureBannerSet = true;
      }
    } finally {
      try {
        await closeOpenedIds(openedIds);
      } catch (closeError) {
        const detail = describePluginError(closeError);
        harnessSucceeded = false;
        setHarnessFailureBanner(`close failed: ${detail}`, detail);
        failureBannerSet = true;
      }
      if (harnessSucceeded) {
        setStatus(HARNESS_DONE_BANNER, harnessDetail);
        readyBanner.textContent = HARNESS_DONE_BANNER;
      } else if (!failureBannerSet) {
        setHarnessFailureBanner("harness ended without success", details.textContent);
      }
      runButton.disabled = false;
      syncMaestroNativeRunning(false);
    }
  });
}