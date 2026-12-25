export function createProxyRegressionRunCoordinator() {
  let activeRunToken = null;

  const beginRun = () => {
    const runToken = Symbol("proxy-regression-run");
    activeRunToken = runToken;
    const isActiveRun = () => activeRunToken === runToken;
    let runProxyWebViewId = null;
    let runCompleted = false;
    const pendingCloseEventIds = [];
    const pendingProxyMessages = [];
    const pendingPageLoadErrorIds = [];

    const recordCloseEventId = (eventId) => {
      if (!isActiveRun() || runCompleted) {
        return "ignore";
      }
      if (!eventId) {
        return "ignore";
      }
      if (runProxyWebViewId === null) {
        pendingCloseEventIds.push(eventId);
        return "buffered";
      }
      if (eventId !== runProxyWebViewId) {
        return "ignore_mismatch";
      }
      return "early_close";
    };

    const recordProxyMessage = (eventId, detail) => {
      if (!isActiveRun() || runCompleted) {
        return "ignore";
      }
      if (!eventId || detail?.type !== "proxyRegression") {
        return "ignore";
      }
      if (runProxyWebViewId === null) {
        pendingProxyMessages.push({ eventId, detail });
        return "buffered";
      }
      if (eventId !== runProxyWebViewId) {
        return "ignore_mismatch";
      }
      return "deliver";
    };

    const recordPageLoadError = (eventId) => {
      if (!isActiveRun() || runCompleted) {
        return "ignore";
      }
      if (!eventId) {
        return "ignore";
      }
      if (runProxyWebViewId === null) {
        pendingPageLoadErrorIds.push(eventId);
        return "buffered";
      }
      if (eventId !== runProxyWebViewId) {
        return "ignore_mismatch";
      }
      return "deliver";
    };

    const drainBufferedEventsForOpenedId = (openedId) => {
      const drained = {
        proxyMessages: [],
        pageLoadError: false,
      };
      if (!openedId) {
        pendingProxyMessages.length = 0;
        pendingPageLoadErrorIds.length = 0;
        return drained;
      }
      for (let index = pendingProxyMessages.length - 1; index >= 0; index -= 1) {
        const entry = pendingProxyMessages[index];
        if (entry.eventId === openedId) {
          drained.proxyMessages.push(entry.detail);
          pendingProxyMessages.splice(index, 1);
        }
      }
      if (pendingPageLoadErrorIds.includes(openedId)) {
        drained.pageLoadError = true;
        pendingPageLoadErrorIds.length = 0;
      }
      return drained;
    };

    const assignOpenedProxyId = (openedId) => {
      if (!isActiveRun() || runCompleted) {
        return { status: "stale", drained: null };
      }
      if (pendingCloseEventIds.includes(openedId)) {
        return { status: "early_close", drained: null };
      }
      runProxyWebViewId = openedId;
      return {
        status: "opened",
        drained: drainBufferedEventsForOpenedId(openedId),
      };
    };

    const completeRun = () => {
      if (!isActiveRun() || runCompleted) {
        return false;
      }
      runCompleted = true;
      return true;
    };

    return {
      runToken,
      isActiveRun,
      get runProxyWebViewId() {
        return runProxyWebViewId;
      },
      get runCompleted() {
        return runCompleted;
      },
      recordCloseEventId,
      recordProxyMessage,
      recordPageLoadError,
      assignOpenedProxyId,
      completeRun,
      clearOpenedId() {
        runProxyWebViewId = null;
      },
    };
  };

  return { beginRun };
}