import assert from "node:assert/strict";
import { createBrowserPageLoadedGate } from "../src/js/deep-link-prevented-regression-support.js";

function testEarlyPageLoadDuringOpen() {
  const gate = createBrowserPageLoadedGate();
  gate.beginOpenWebView();
  gate.noteBrowserPageLoaded({ id: "webview-a" });
  assert.equal(gate.isPageLoaded(), false);
  gate.finishOpenWebView("webview-a");
  assert.equal(gate.isPageLoaded(), true);
}

function testEarlyPageLoadWrongIdIgnoredUntilMatch() {
  const gate = createBrowserPageLoadedGate();
  gate.beginOpenWebView();
  gate.noteBrowserPageLoaded({ id: "webview-other" });
  gate.finishOpenWebView("webview-a");
  assert.equal(gate.isPageLoaded(), false);
  gate.noteBrowserPageLoaded({ id: "webview-a" });
  assert.equal(gate.isPageLoaded(), true);
}

function testLatePageLoadMatchesTargetId() {
  const gate = createBrowserPageLoadedGate();
  gate.beginOpenWebView();
  gate.finishOpenWebView("webview-b");
  assert.equal(gate.isPageLoaded(), false);
  gate.noteBrowserPageLoaded({ id: "webview-other" });
  assert.equal(gate.isPageLoaded(), false);
  gate.noteBrowserPageLoaded({ id: "webview-b" });
  assert.equal(gate.isPageLoaded(), true);
}

function testLatePageLoadWithoutEventId() {
  const gate = createBrowserPageLoadedGate();
  gate.beginOpenWebView();
  gate.noteBrowserPageLoaded({ id: "webview-other" });
  gate.finishOpenWebView("webview-c");
  assert.equal(gate.isPageLoaded(), false);
  gate.noteBrowserPageLoaded({});
  assert.equal(gate.isPageLoaded(), true);
}

function testBufferedLoadWithoutEventIdDuringOpen() {
  const gate = createBrowserPageLoadedGate();
  gate.beginOpenWebView();
  gate.noteBrowserPageLoaded({});
  gate.finishOpenWebView("webview-d");
  assert.equal(gate.isPageLoaded(), true);
}

testEarlyPageLoadDuringOpen();
testEarlyPageLoadWrongIdIgnoredUntilMatch();
testLatePageLoadMatchesTargetId();
testLatePageLoadWithoutEventId();
testBufferedLoadWithoutEventIdDuringOpen();

console.log("deep-link-prevented-regression-support tests passed");