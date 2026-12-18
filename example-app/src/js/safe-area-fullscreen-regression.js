import { BackgroundColor, InAppBrowser, ToolBarType } from "@capgo/capacitor-inappbrowser";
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

function resolveSafeAreaFullscreenProbeUrl() {
  try {
    return new URL("safe-area-fullscreen-probe.html", window.location.href).href;
  } catch (_error) {
    return "safe-area-fullscreen-probe.html";
  }
}

export function attachSafeAreaFullscreenRegressionHarness() {
  if (harnessState.attached) {
    return;
  }

  const readyBanner = document.getElementById("maestro-ready-banner");
  const runButton = document.getElementById("maestro-run-safe-area-fullscreen");
  const status = document.getElementById("maestro-safe-area-fullscreen-status");
  const details = document.getElementById("maestro-safe-area-fullscreen-details");

  if (!readyBanner || !runButton || !status || !details) {
    scheduleHarnessAttach(attachSafeAreaFullscreenRegressionHarness, () => harnessState);
    return;
  }

  harnessState.attached = true;

  const setStatus = (text, detailText = "") => {
    status.textContent = text;
    details.textContent = detailText;
    syncMaestroNativeStatus(text, detailText);

    if (text === "Not started") {
      readyBanner.textContent = "Maestro Ready";
      return;
    }

    if (text.includes("Safe area")) {
      readyBanner.textContent = text;
    }
  };

  readyBanner.textContent = "Maestro Ready";
  openQaToolsPanel();
  runButton.disabled = false;
  setStatus("Not started");

  window.__capgoRunMaestroSafeAreaFullscreen = () => {
    runButton.click();
  };

  const cleanupProbeRun = async (handles) => {
    if (handles.messageHandle) {
      try {
        await handles.messageHandle.remove();
      } catch (_error) {
        // ignore
      }
      handles.messageHandle = null;
    }
    if (handles.closeHandle) {
      try {
        await handles.closeHandle.remove();
      } catch (_error) {
        // ignore
      }
      handles.closeHandle = null;
    }
    if (handles.pageLoadErrorHandle) {
      try {
        await handles.pageLoadErrorHandle.remove();
      } catch (_error) {
        // ignore
      }
      handles.pageLoadErrorHandle = null;
    }
    runButton.disabled = false;
    syncMaestroNativeRunning(false);
  };

  runButton.addEventListener("click", async () => {
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    setStatus("Safe area probe booting", "Opening blank fullscreen webview...");

    const handles = { messageHandle: null, closeHandle: null, pageLoadErrorHandle: null };
    let probeWebViewId = null;
    try {
      handles.messageHandle = await InAppBrowser.addListener("messageFromWebview", (event) => {
        if (probeWebViewId && event.id && event.id !== probeWebViewId) {
          return;
        }
        if (event.detail?.type !== "safeAreaFullscreenProbeReady") {
          return;
        }

        setStatus("Safe area probe ready", event.detail.text ?? "");
      });

      handles.closeHandle = await InAppBrowser.addListener("closeEvent", (event) => {
        if (!probeWebViewId || event.id !== probeWebViewId) {
          return;
        }
        void cleanupProbeRun(handles);
      });

      handles.pageLoadErrorHandle = await InAppBrowser.addListener("pageLoadError", (event) => {
        if (!probeWebViewId || event.id !== probeWebViewId) {
          return;
        }
        const failedId = probeWebViewId;
        void (async () => {
          await cleanupProbeRun(handles);
          setStatus("Safe area probe failed", "pageLoadError");
          probeWebViewId = null;
          try {
            await InAppBrowser.close({ id: failedId });
          } catch (_error) {
            // ignore
          }
        })();
      });

      const { id } = await InAppBrowser.openWebView({
        url: resolveSafeAreaFullscreenProbeUrl(),
        toolbarType: ToolBarType.BLANK,
        visibleTitle: false,
        backgroundColor: BackgroundColor.WHITE,
        enabledSafeTopMargin: false,
        enabledSafeBottomMargin: false,
        isPresentAfterPageLoad: true,
      });
      probeWebViewId = id;
    } catch (error) {
      await cleanupProbeRun(handles);
      const errorMessage = error instanceof Error ? error.message : String(error);
      setStatus("Safe area probe failed", errorMessage);
    }
  });
}