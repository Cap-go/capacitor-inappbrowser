import { Capacitor } from "@capacitor/core";
import { InAppBrowser, ToolBarType, BackgroundColor } from "@capgo/capacitor-inappbrowser";
import { syncMaestroNativeRunning, syncMaestroNativeStatus, warnCleanup, waitUntil } from "./download-preview-regression.js";
import { resolveMaestroTestServerHost } from "./maestro-loopback-host.js";

// Failure cases for downloadPreview: 'none' (Cap-go/capacitor-inappbrowser#793):
//   network failure  - the server drops the connection mid-download, the plugin must emit downloadFailed
//   low memory       - the runner delivers a real low memory trigger while a download is streaming
//   kill + recover   - the app process is killed mid-download, the relaunch must be clean
// The page and the downloads come from scripts/maestro-download-server.mjs, which also reports what it
// really saw (in-flight requests, bytes, drops, chaos actions delivered by the runner). Every assertion
// below is on a real plugin event (downloadCompleted, downloadFailed, closeEvent, messageFromWebview)
// or on that server state, never on a pre-set label.

const SERVER_PORT = 8796;
const RUN_TIMEOUT_MS = 150_000;

const serverUrl = () => {
  const host = resolveMaestroTestServerHost(Capacitor.getPlatform());
  return `http://${host}:${SERVER_PORT}`;
};

const sleep = (ms) => new Promise((resolve) => globalThis.setTimeout(resolve, ms));

async function openSession() {
  const session = {
    id: null,
    loadId: null,
    completed: [],
    failed: [],
    closed: [],
    alive: [],
    server: null,
    finishRequested: false,
    listeners: [],
  };
  try {
    session.listeners.push(
      await InAppBrowser.addListener("downloadCompleted", (event) => session.completed.push(event)),
      await InAppBrowser.addListener("downloadFailed", (event) => session.failed.push(event)),
      await InAppBrowser.addListener("closeEvent", (event) => session.closed.push(event)),
      await InAppBrowser.addListener("messageFromWebview", (event) => {
        const message = event.detail;
        if (!message) {
          return;
        }
        if (message.type === "alive") {
          session.alive.push(message);
        } else if (message.type === "server") {
          session.server = message.state;
        } else if (message.type === "finish") {
          session.finishRequested = true;
        }
      }),
    );
    const { id } = await InAppBrowser.openWebView({
      url: `${serverUrl()}/page`,
      title: "Download failure page",
      toolbarType: ToolBarType.NAVIGATION,
      backgroundColor: BackgroundColor.WHITE,
      visibleTitle: true,
      showReloadButton: false,
      enabledSafeBottomMargin: true,
      handleDownloads: true,
      downloadPreview: "none",
    });
    session.id = id;
    await waitUntil(() => session.alive.length > 0, 20_000, "the first page heartbeat");
    session.loadId = session.alive[0].loadId;
    await waitUntil(() => session.server !== null, 20_000, "the server state reported by the page");
    return session;
  } catch (error) {
    await cleanupSession(session);
    throw error;
  }
}

const clickLink = (session, linkId) =>
  InAppBrowser.executeScript({ id: session.id, code: `document.getElementById('${linkId}').click();` });

const showResult = (session, text) =>
  InAppBrowser.executeScript({ id: session.id, code: `window.__setResult(${JSON.stringify(text)});` });

function assertSamePage(session, label) {
  const loadIds = new Set(session.alive.map((message) => message.loadId));
  if (loadIds.size !== 1 || !loadIds.has(session.loadId)) {
    throw new Error(`${label}: the page was replaced`);
  }
}

async function assertPageStillRunning(session, label) {
  const beats = session.alive.length;
  await waitUntil(() => session.alive.length >= beats + 5, 15_000, `${label}: page heartbeats`);
  assertSamePage(session, label);
}

function assertRecoveredDownload(session, label) {
  const event = session.completed[session.completed.length - 1];
  if (!event || event.handledBy !== "none") {
    throw new Error(`${label}: expected handledBy none, got ${event ? event.handledBy : "no event"}`);
  }
  if (!/^recovered.*\.pdf$/.test(event.fileName)) {
    throw new Error(`${label}: unexpected saved file name ${event.fileName}`);
  }
  return event;
}

async function closeAndAssertGone(session) {
  const id = session.id;
  await InAppBrowser.close({ id });
  session.id = null;
  await waitUntil(() => session.closed.length >= 1, 15_000, "closeEvent after close");
  // Heartbeats already queued on the bridge when the webview closed may still arrive, so let them drain first.
  // A webview that really leaked keeps beating every second, so it cannot stay silent for the second window.
  await sleep(2000);
  const beatsAfterDrain = session.alive.length;
  await sleep(2500);
  if (session.alive.length > beatsAfterDrain) {
    throw new Error("the page kept sending heartbeats after close, the webview leaked");
  }
}

async function networkFailure(setStatus) {
  const session = await openSession();
  try {
    await clickLink(session, "drop-link");
    await waitUntil(() => session.failed.length > 0, 45_000, "the downloadFailed event");
    const failure = session.failed[0];
    if (session.completed.length > 0) {
      throw new Error("downloadCompleted fired for a download the server dropped");
    }
    if (!failure.error || !String(failure.sourceUrl || "").includes("/drop.pdf")) {
      throw new Error(`downloadFailed without error or source: ${JSON.stringify(failure)}`);
    }
    await waitUntil(() => session.server.drop.dropped >= 1, 15_000, "the server to confirm it dropped the connection");
    await assertPageStillRunning(session, "after downloadFailed");

    // The failed download must not wedge the webview: a second download works on the same page.
    await clickLink(session, "ok-link");
    await waitUntil(() => session.completed.length >= 1, 30_000, "the recovery download");
    const recovered = assertRecoveredDownload(session, "recovery after downloadFailed");
    await assertPageStillRunning(session, "after the recovery download");

    await showResult(
      session,
      `RESULT downloadFailed received then recovered handledBy=none file=${recovered.fileName}`,
    );
    await waitUntil(() => session.finishRequested, 60_000, "the Finish test tap");
    await closeAndAssertGone(session);
    setStatus(
      `Event OK: download-network-failure recovered=${recovered.fileName} handledBy=none closed=yes`,
      `downloadFailed error: ${failure.error} | source: ${failure.sourceUrl} | server drops: ${session.server.drop.dropped}`,
    );
  } finally {
    await cleanupSession(session);
  }
}

async function lowMemory(setStatus) {
  const session = await openSession();
  try {
    await clickLink(session, "slow-link");
    await waitUntil(
      () => session.server.slow.inflight >= 1 && session.server.slow.bytesSent > 0,
      45_000,
      "the slow download to be in flight",
    );
    setStatus("Download low memory in flight", `server bytes sent: ${session.server.slow.bytesSent}`);
    await waitUntil(() => session.server.chaos !== "none", 90_000, "the runner to deliver the low memory trigger");
    const trigger = session.server.chaos;
    if (session.server.slow.completed > 0) {
      throw new Error("the download had already finished before the low memory trigger");
    }
    await waitUntil(
      () => session.completed.length > 0 || session.failed.length > 0,
      120_000,
      "the download result after the trigger",
    );
    if (session.failed.length > 0) {
      throw new Error(`downloadFailed after ${trigger}: ${session.failed[0].error}`);
    }
    const event = session.completed[0];
    if (event.handledBy !== "none" || !/^slow-download.*\.pdf$/.test(event.fileName)) {
      throw new Error(`Unexpected result after ${trigger}: ${event.handledBy} ${event.fileName}`);
    }
    await waitUntil(() => session.server.slow.completed >= 1, 15_000, "the server to confirm it streamed the whole file");
    await assertPageStillRunning(session, `after ${trigger}`);

    await showResult(
      session,
      `RESULT download completed after low memory handledBy=none file=${event.fileName}`,
    );
    await waitUntil(() => session.finishRequested, 60_000, "the Finish test tap");
    await closeAndAssertGone(session);
    setStatus(
      `Event OK: download-low-memory trigger=${trigger} handledBy=none file=${event.fileName} samePage=yes closed=yes`,
      `server streamed ${session.server.slow.bytesSent} bytes, completed requests: ${session.server.slow.completed}`,
    );
  } finally {
    await cleanupSession(session);
  }
}

// Phase 1: leave a download streaming and return. The Maestro flow kills the app process while it runs.
async function killStart(setStatus) {
  const session = await openSession();
  try {
    await clickLink(session, "slow-link");
    await waitUntil(
      () => session.server.slow.inflight >= 1 && session.server.slow.bytesSent >= 80_000,
      45_000,
      "the slow download to be in flight",
    );
  } catch (error) {
    // Preparation failed, so no kill will follow: close the webview and drop the listeners before reporting.
    await cleanupSession(session);
    throw error;
  }
  setStatus("Download kill in flight", `server bytes sent: ${session.server.slow.bytesSent}`);
  // Intentionally no cleanup on success: the process is killed with the download still running.
}

// Phase 2: in the relaunched process, the interrupted download must be gone and a new download must work.
async function killRecover(setStatus) {
  const session = await openSession();
  try {
    await waitUntil(() => session.server.slow.inflight === 0, 30_000, "the server to see the killed download go away");
    if (session.server.slow.requests < 1 || session.server.slow.completed !== 0) {
      throw new Error(`Unexpected server state after the kill: ${JSON.stringify(session.server.slow)}`);
    }
    if (session.completed.length > 0 || session.failed.length > 0) {
      throw new Error("A stale download event arrived in the relaunched app");
    }
    const aborted = session.server.slow.aborted;

    await clickLink(session, "ok-link");
    await waitUntil(() => session.completed.length >= 1 || session.failed.length > 0, 30_000, "the post-relaunch download");
    if (session.failed.length > 0) {
      throw new Error(`downloadFailed after relaunch: ${session.failed[0].error}`);
    }
    const recovered = assertRecoveredDownload(session, "download after relaunch");
    await assertPageStillRunning(session, "after the post-relaunch download");

    await showResult(
      session,
      `RESULT relaunch clean slowInflight=0 slowCompleted=0 slowAborted=${aborted} handledBy=none`,
    );
    await waitUntil(() => session.finishRequested, 60_000, "the Finish test tap");
    await closeAndAssertGone(session);
    setStatus(
      `Event OK: download-kill-recovered slowInflight=0 slowCompleted=0 file=${recovered.fileName} handledBy=none closed=yes`,
      `killed request was aborted by the client side: aborted=${aborted}`,
    );
  } finally {
    await cleanupSession(session);
  }
}

async function cleanupSession(session) {
  if (session.id) {
    await InAppBrowser.close({ id: session.id }).catch(warnCleanup("close after the run"));
    session.id = null;
  }
  for (const listener of session.listeners) {
    await listener.remove().catch(warnCleanup("listener removal"));
  }
}

let harnessAttached = false;
let harnessAttachPending = false;
let runGeneration = 0;

export function attachDownloadFailureRegressionHarness() {
  if (harnessAttached) {
    return;
  }
  const buttons = {
    network: document.getElementById("maestro-run-download-network-failure"),
    lowMemory: document.getElementById("maestro-run-download-low-memory"),
    killStart: document.getElementById("maestro-run-download-kill-start"),
    killRecover: document.getElementById("maestro-run-download-kill-recover"),
  };
  const status = document.getElementById("maestro-download-failure-status");
  const details = document.getElementById("maestro-download-failure-details");

  if (!status || !details || Object.values(buttons).some((button) => !button)) {
    if (!harnessAttachPending) {
      harnessAttachPending = true;
      const retry = () => {
        harnessAttachPending = false;
        attachDownloadFailureRegressionHarness();
      };
      if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", retry, { once: true });
      } else {
        window.requestAnimationFrame(retry);
      }
    }
    return;
  }
  harnessAttached = true;

  const setStatus = (line, extra = "") => {
    status.textContent = line;
    details.textContent = extra;
    syncMaestroNativeStatus(line, extra);
  };
  const setButtonsDisabled = (disabled) => {
    Object.values(buttons).forEach((button) => {
      button.disabled = disabled;
    });
  };

  const run = async (label, scenario) => {
    const generation = ++runGeneration;
    let runCancelled = false;
    let finishScenario;
    const scenarioSettled = new Promise((resolve) => {
      finishScenario = resolve;
    });
    setButtonsDisabled(true);
    syncMaestroNativeRunning(true);
    setStatus(`${label} running`, "");
    const safeSetStatus = (line, extra = "") => {
      if (runCancelled || generation !== runGeneration) {
        return;
      }
      setStatus(line, extra);
    };
    let timeoutId = null;
    const timeout = new Promise((_, reject) => {
      timeoutId = globalThis.setTimeout(() => {
        runCancelled = true;
        reject(new Error(`${label} timed out`));
      }, RUN_TIMEOUT_MS);
    });
    const scenarioPromise = (async () => {
      try {
        await scenario(safeSetStatus);
      } finally {
        finishScenario();
      }
    })();
    try {
      await Promise.race([scenarioPromise, timeout]);
    } catch (error) {
      if (generation === runGeneration) {
        setStatus(`${label} failed`, error instanceof Error ? error.message : String(error));
      }
      throw error;
    } finally {
      globalThis.clearTimeout(timeoutId);
      if (runCancelled) {
        await scenarioSettled;
      }
      if (generation === runGeneration) {
        setButtonsDisabled(false);
        syncMaestroNativeRunning(false);
      }
    }
  };

  const bind = (button, name, label, scenario) => {
    window[name] = () => {
      run(label, scenario).catch((error) => {
        console.error(`${label} regression failed:`, error);
      });
    };
    button.addEventListener("click", () => window[name]());
  };
  bind(buttons.network, "__capgoRunMaestroDownloadNetworkFailure", "Download network failure", networkFailure);
  bind(buttons.lowMemory, "__capgoRunMaestroDownloadLowMemory", "Download low memory", lowMemory);
  bind(buttons.killStart, "__capgoRunMaestroDownloadKillStart", "Download kill start", killStart);
  bind(buttons.killRecover, "__capgoRunMaestroDownloadKillRecover", "Download kill recover", killRecover);

  setButtonsDisabled(false);
  setStatus("Download failure regression ready", "");
}
