/**
 * Tracks browserPageLoaded for a webview opened in the Maestro regression harness.
 * iOS can finish loading data: URLs before addListener runs if registration happens after openWebView.
 */
export function createBrowserPageLoadedGate() {
  let openingWebView = false;
  let targetWebViewId = null;
  let pageLoaded = false;
  /** @type {(string | null)[]} */
  let bufferedLoadEventIds = [];

  return {
    beginOpenWebView() {
      openingWebView = true;
      pageLoaded = false;
      targetWebViewId = null;
      bufferedLoadEventIds = [];
    },
    finishOpenWebView(id) {
      openingWebView = false;
      targetWebViewId = id;
      for (const bufferedId of bufferedLoadEventIds) {
        if (bufferedId === null || bufferedId === id) {
          pageLoaded = true;
          break;
        }
      }
      bufferedLoadEventIds = [];
    },
    noteBrowserPageLoaded(event = {}) {
      const eventId = event.id ?? null;
      if (openingWebView) {
        bufferedLoadEventIds.push(eventId);
        return;
      }
      if (targetWebViewId !== null && (!eventId || eventId === targetWebViewId)) {
        pageLoaded = true;
      }
    },
    isPageLoaded() {
      return pageLoaded;
    },
    reset() {
      openingWebView = false;
      targetWebViewId = null;
      pageLoaded = false;
      bufferedLoadEventIds = [];
    },
  };
}