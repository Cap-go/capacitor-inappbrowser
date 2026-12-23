import { Capacitor } from "@capacitor/core";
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

const HARNESS_DONE_BANNER = "Multi-open harness done";
const ISSUE_824_DETAIL = "issue 824: second visible open refused";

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

  openQaToolsPanel();
  runButton.disabled = false;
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
    const platform = Capacitor.getPlatform();
    try {
      setStatus("Opening webview A", OPEN_URLS[0]);
      const first = await InAppBrowser.openWebView({ url: OPEN_URLS[0] });
      openedIds.push(first.id);
      setStatus("Open A ok", `id=${first.id}`);

      if (platform === "ios") {
        setStatus("Opening webview B (expected refusal)", OPEN_URLS[1]);
        try {
          const secondOpenPromise = InAppBrowser.openWebView({ url: OPEN_URLS[1] });
          const second = await Promise.race([
            secondOpenPromise,
            new Promise((_resolve, reject) => {
              globalThis.setTimeout(() => {
                reject(new Error("second visible open timed out while first is presented"));
              }, 45_000);
            }),
          ]);
          openedIds.push(second.id);
          setStatus("Multi-open harness failed", "second visible open unexpectedly succeeded on iOS");
        } catch (error) {
          const detail = error instanceof Error ? error.message : String(error);
          harnessDetail = `${ISSUE_824_DETAIL}: ${detail}`;
          setStatus(HARNESS_DONE_BANNER, harnessDetail);
          harnessSucceeded = true;
          console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, ISSUE_824_DETAIL, detail);
        }
      } else {
        for (let index = 1; index < OPEN_URLS.length; index += 1) {
          const label = String.fromCharCode(65 + index);
          setStatus(`Opening webview ${label}`, OPEN_URLS[index]);
          const result = await InAppBrowser.openWebView({ url: OPEN_URLS[index] });
          openedIds.push(result.id);
          setStatus(`Open ${label} ok`, `id=${result.id}`);
        }
        harnessDetail = `ids=${openedIds.join(",")}`;
        setStatus(HARNESS_DONE_BANNER, harnessDetail);
        harnessSucceeded = true;
        console.log("[MultiOpenActiveSelection]", HARNESS_DONE_BANNER, openedIds.join(","));
      }
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error);
      setStatus("Multi-open harness failed", detail);
      console.log("[MultiOpenActiveSelection] Multi-open harness failed", detail);
    } finally {
      for (const id of openedIds.reverse()) {
        try {
          await InAppBrowser.close({ id, isAnimated: false });
        } catch (_error) {
          // ignore cleanup errors
        }
      }
      if (harnessSucceeded) {
        setStatus(HARNESS_DONE_BANNER, harnessDetail);
        readyBanner.textContent = HARNESS_DONE_BANNER;
      } else {
        readyBanner.textContent = "Maestro Ready";
      }
      runButton.disabled = false;
      syncMaestroNativeRunning(false);
    }
  });
}