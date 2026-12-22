import { InAppBrowser } from "@capgo/capacitor-inappbrowser";
import {
  scheduleHarnessAttach,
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
    if (readyBanner && (text.startsWith("Multi-open") || text.startsWith("Opening"))) {
      readyBanner.textContent = detailText ? `${text}: ${detailText}` : text;
    }
  };

  openQaToolsPanel();
  runButton.disabled = false;
  setStatus("Not started");

  window.__capgoRunMaestroMultiOpenActiveSelection = () => {
    runButton.click();
  };

  runButton.addEventListener("click", async () => {
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    const openedIds = [];
    try {
      for (let index = 0; index < OPEN_URLS.length; index += 1) {
        const label = String.fromCharCode(65 + index);
        setStatus(`Opening webview ${label}`, OPEN_URLS[index]);
        const result = await InAppBrowser.openWebView({ url: OPEN_URLS[index] });
        openedIds.push(result.id);
        setStatus(`Open ${label} ok`, `id=${result.id}`);
      }
      setStatus("Multi-open ok", `ids=${openedIds.join(",")}`);
      readyBanner.textContent = "Multi-open ok";
      console.log("[MultiOpenActiveSelection] Multi-open ok", openedIds.join(","));
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error);
      setStatus("Multi-open refused", detail);
      readyBanner.textContent = `Multi-open refused: ${detail}`;
      console.log("[MultiOpenActiveSelection] Multi-open refused", detail);
    } finally {
      for (const id of openedIds.reverse()) {
        try {
          await InAppBrowser.close({ id, isAnimated: false });
        } catch (_error) {
          // ignore cleanup errors
        }
      }
      runButton.disabled = false;
      syncMaestroNativeRunning(false);
    }
  });
}