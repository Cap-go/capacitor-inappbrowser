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

  const runNativeIosIssue824Check = () =>
    new Promise((resolve, reject) => {
      const handler = window.webkit?.messageHandlers?.capgoMaestroMultiOpen;
      if (!handler) {
        reject(new Error("capgoMaestroMultiOpen message handler unavailable"));
        return;
      }
      window.__capgoMaestroMultiOpenFinish = (payload) => {
        delete window.__capgoMaestroMultiOpenFinish;
        if (payload?.ok) {
          resolve(payload.detail ?? ISSUE_824_REFUSAL_TEXT);
          return;
        }
        reject(new Error(payload?.detail ?? "native multi-open check failed"));
      };
      handler.postMessage("run");
    });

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
    if (Capacitor.getPlatform() !== "ios") {
      readyBanner.textContent = "Maestro Ready";
    }
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    const openedIds = [];
    let harnessSucceeded = false;
    let harnessDetail = "";
    let failureBannerSet = false;
    const platform = Capacitor.getPlatform();
    try {
      if (platform === "ios") {
        setStatus("Running native multi-open #824 refusal check", OPEN_URLS[0]);
        try {
          const detail = await runNativeIosIssue824Check();
          if (!String(detail).includes(ISSUE_824_REFUSAL_TEXT)) {
            setHarnessFailureBanner(detail, detail);
            failureBannerSet = true;
          } else {
            harnessDetail = String(detail);
            harnessSucceeded = true;
            setStatus(HARNESS_DONE_BANNER, harnessDetail);
            readyBanner.textContent = HARNESS_DONE_BANNER;
            console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, harnessDetail);
          }
        } catch (error) {
          const detail = describePluginError(error);
          setHarnessFailureBanner(detail, detail);
          failureBannerSet = true;
          throw error;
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