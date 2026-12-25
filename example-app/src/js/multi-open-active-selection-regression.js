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

const OPEN_URL = "https://preserve-active-a.example.test/";

const HARNESS_RUNNING_BANNER = "Multi-open harness running";
const HARNESS_DONE_BANNER = "Multi-open harness done";
const HARNESS_FAIL_BANNER_PREFIX = "Multi-open failed:";

// One rejected close must not leave the remaining webviews open, so report the first failure at the end.
export async function closeOpenedIds(openedIds) {
  const closeErrors = [];
  for (const id of [...openedIds].reverse()) {
    try {
      await InAppBrowser.close({ id, isAnimated: false });
    } catch (error) {
      closeErrors.push(error);
    }
  }
  openedIds.length = 0;
  if (closeErrors.length > 0) {
    throw closeErrors[0];
  }
}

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

  const setHarnessFailureBanner = (summary, detailText = "") => {
    const headline = `${HARNESS_FAIL_BANNER_PREFIX} ${summary}`.slice(0, 160);
    readyBanner.textContent = headline;
    setStatus("Multi-open harness failed", detailText || summary);
    console.log("[MultiOpenActiveSelection]", headline, detailText || summary);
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
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    readyBanner.textContent = HARNESS_RUNNING_BANNER;
    const openedIds = [];
    let harnessSucceeded = false;
    let harnessDetail = "";
    let failureBannerSet = false;
    try {
      setStatus("Opening webview A", OPEN_URL);
      const first = await InAppBrowser.openWebView({ url: OPEN_URL });
      openedIds.push(first.id);
      setStatus("Open A ok", `id=${first.id}`);
      // The open can settle while its animation still runs, so this covers sendToBack during a UIKit transition.
      await InAppBrowser.sendToBack({ id: first.id });
      await InAppBrowser.bringToFront({ id: first.id });
      setStatus("Send back and front ok", `id=${first.id}`);
      await InAppBrowser.reload({ id: first.id });
      await InAppBrowser.reload({});
      harnessDetail = `id=${first.id}`;
      harnessSucceeded = true;
      console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, harnessDetail);
    } catch (error) {
      const detail = describePluginError(error);
      setHarnessFailureBanner(detail, detail);
      failureBannerSet = true;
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