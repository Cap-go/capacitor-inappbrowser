import { BackgroundColor, InAppBrowser, ToolBarType } from "@capgo/capacitor-inappbrowser";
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
      syncMaestroNativeReady(true);
      return;
    }

    if (text.includes("Safe area")) {
      readyBanner.textContent = text;
    }
  };

  readyBanner.textContent = "Maestro Ready";
  openQaToolsPanel();
  runButton.disabled = false;
  syncMaestroNativeReady(true);
  setStatus("Not started");

  window.__capgoRunMaestroSafeAreaFullscreen = () => {
    runButton.click();
  };

  const cleanupProbeRun = async (handles, runToken) => {
    if (handles.cleanedUp || handles.runToken !== runToken) {
      return;
    }
    handles.cleanedUp = true;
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
    readyBanner.textContent = "Maestro Ready";
    runButton.disabled = true;
    syncMaestroNativeRunning(true);
    setStatus("Safe area probe booting", "Opening blank fullscreen webview...");

    const runToken = Symbol("safe-area-probe-run");
    const handles = {
      messageHandle: null,
      closeHandle: null,
      pageLoadErrorHandle: null,
      runToken,
      cleanedUp: false,
    };
    let probeWebViewId = null;
    const pendingCloseEventIds = [];
    const pendingReadyMessagesById = new Map();
    const pendingPageLoadErrorIds = new Set();
    const applyProbeReadyStatus = (eventId, detailText) => {
      if (probeWebViewId === null) {
        if (eventId) {
          pendingReadyMessagesById.set(eventId, detailText ?? "");
        }
        return;
      }
      if (eventId && eventId !== probeWebViewId) {
        return;
      }
      setStatus("Safe area probe ready", detailText ?? "");
    };
    const maybeCleanupForProbeClose = (eventId) => {
      if (!eventId) {
        return;
      }
      if (probeWebViewId === null) {
        pendingCloseEventIds.push(eventId);
        return;
      }
      if (eventId !== probeWebViewId) {
        return;
      }
      void cleanupProbeRun(handles, runToken);
    };
    try {
      handles.messageHandle = await InAppBrowser.addListener("messageFromWebview", (event) => {
        if (event.detail?.type !== "safeAreaFullscreenProbeReady") {
          return;
        }
        applyProbeReadyStatus(event.id, event.detail.text);
      });

      handles.closeHandle = await InAppBrowser.addListener("closeEvent", (event) => {
        maybeCleanupForProbeClose(event.id);
      });

      const failProbeForPageLoadError = (failedId) => {
        void (async () => {
          setStatus("Safe area probe failed", "pageLoadError");
          try {
            await InAppBrowser.close({ id: failedId });
          } catch (_error) {
            // ignore
          }
          probeWebViewId = null;
          await cleanupProbeRun(handles, runToken);
        })();
      };

      handles.pageLoadErrorHandle = await InAppBrowser.addListener("pageLoadError", (event) => {
        if (!event.id) {
          return;
        }
        if (probeWebViewId === null) {
          pendingPageLoadErrorIds.add(event.id);
          return;
        }
        if (event.id !== probeWebViewId) {
          return;
        }
        failProbeForPageLoadError(probeWebViewId);
      });

      const { id } = await InAppBrowser.openWebView({
        url: resolveSafeAreaFullscreenProbeUrl(),
        toolbarType: ToolBarType.BLANK,
        visibleTitle: false,
        backgroundColor: BackgroundColor.WHITE,
        enabledSafeTopMargin: false,
        enabledSafeBottomMargin: false,
        fullscreen: true,
        isPresentAfterPageLoad: true,
      });
      probeWebViewId = id;
      if (pendingPageLoadErrorIds.has(id)) {
        pendingPageLoadErrorIds.delete(id);
        failProbeForPageLoadError(id);
      } else if (pendingCloseEventIds.includes(id)) {
        void cleanupProbeRun(handles, runToken);
      } else if (pendingReadyMessagesById.has(id)) {
        applyProbeReadyStatus(id, pendingReadyMessagesById.get(id));
      }
    } catch (error) {
      await cleanupProbeRun(handles, runToken);
      const errorMessage = error instanceof Error ? error.message : String(error);
      setStatus("Safe area probe failed", errorMessage);
    }
  });
}