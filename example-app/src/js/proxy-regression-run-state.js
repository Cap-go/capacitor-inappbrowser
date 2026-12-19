export function createProxyRegressionRunCoordinator() {
  let activeRunToken = null;

  const beginRun = () => {
    const runToken = Symbol("proxy-regression-run");
    activeRunToken = runToken;
    const isActiveRun = () => activeRunToken === runToken;
    let runProxyWebViewId = null;
    let runCompleted = false;
    const pendingCloseEventIds = [];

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

    const assignOpenedProxyId = (openedId) => {
      if (!isActiveRun() || runCompleted) {
        return "stale";
      }
      if (pendingCloseEventIds.includes(openedId)) {
        return "early_close";
      }
      runProxyWebViewId = openedId;
      return "opened";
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
      assignOpenedProxyId,
      completeRun,
      clearOpenedId() {
        runProxyWebViewId = null;
      },
    };
  };

  return { beginRun };
}