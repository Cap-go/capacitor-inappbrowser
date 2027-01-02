import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { setImmediate as flush } from "node:timers/promises";
import { mock } from "node:test";

const hooks = registerHooks({
  resolve(specifier, context, next) {
    if (specifier === "@capgo/capacitor-inappbrowser") {
      return {
        shortCircuit: true,
        url: "data:text/javascript,export const InAppBrowser={}, ToolBarType={}, BackgroundColor={}",
      };
    }
    return next(specifier, context);
  },
});
const { InAppBrowser } = await import("@capgo/capacitor-inappbrowser");
const { attachDeepLinkPreventedRegressionHarness } = await import("../src/js/deep-link-prevented-regression.js");
hooks.deregister();

const button = { addEventListener() {} };
const status = {};
const listeners = new Map();
const closed = [];
const scripts = [];
const opening = Promise.withResolvers();
const https = Promise.withResolvers();
const lateListener = Promise.withResolvers();
const ids = ["A", "B", "C", "D"];
let delayListener = false;
InAppBrowser.addListener = async (name, callback) => {
  if (delayListener) await lateListener.promise;
  const handle = { remove: async () => listeners.delete(handle) };
  listeners.set(handle, { name, callback });
  return handle;
};
function emit(name, event) {
  for (const listener of listeners.values()) {
    if (listener.name === name) listener.callback(event);
  }
}
InAppBrowser.openWebView = async () => {
  const id = ids.shift();
  emit("browserPageLoaded", { id });
  return id === "A" ? opening.promise : { id };
};
InAppBrowser.executeScript = async ({ id, code }) => {
  scripts.push(id);
  if (code.includes("deeplink-link")) {
    emit("deepLinkPrevented", { id, url: "capgo-maestro-deeplink://blocked" });
  } else if (id === "B") {
    await https.promise;
  }
};
InAppBrowser.close = async ({ id }) => {
  closed.push(id);
  if (id === "D" && closed.indexOf(id) === closed.length - 1) {
    throw new Error("Native close failed");
  }
};

globalThis.window = {};
globalThis.document = {
  getElementById: (id) =>
    ({
      "maestro-run-deep-link-prevented": button,
      "maestro-deep-link-prevented-status": status,
      "maestro-deep-link-prevented-details": {},
    })[id],
};
mock.timers.enable({ apis: ["Date", "setTimeout"] });
mock.method(console, "error", () => {});
try {
  attachDeepLinkPreventedRegressionHarness();
  const run = window.__capgoRunMaestroDeepLinkPrevented;
  const timeout = async () => {
    await flush();
    mock.timers.tick(60_000);
    await flush();
    assert.equal(button.disabled, false);
    assert.equal(status.textContent, "Deep link prevented regression failed");
    assert.equal(listeners.size, 0);
  };

  // A hung open must release the guard. Its late result belongs only to A.
  const first = run();
  assert.equal(run(), first);
  await timeout();
  const second = run();
  await flush();
  opening.resolve({ id: "A" });
  await flush();
  assert.deepEqual(closed, ["A"]);
  assert.deepEqual(scripts, ["B", "B"]);
  assert.equal(button.disabled, true);
  assert.equal(run(), second);

  // B resumes HTTPS after C starts. An id-less close would dismiss C on iOS.
  await timeout();
  assert.deepEqual(closed, ["A", "B"]);
  const third = run();
  await flush();
  https.resolve();
  await flush();
  mock.timers.tick(500);
  await flush();
  await third;
  assert.deepEqual(closed, ["A", "B", "C"]);
  assert.equal(status.textContent, "Event OK: capgo-maestro-deeplink://blocked");
  assert.equal(listeners.size, 0);

  // A rejected close stays a failure even if its cleanup succeeds.
  const fourth = run();
  await flush();
  mock.timers.tick(500);
  await fourth;
  await flush();
  assert.deepEqual(closed, ["A", "B", "C", "D", "D"]);
  assert.equal(status.textContent, "Deep link prevented regression failed");

  // A late registration must remove itself without starting another open.
  ids.push("unused");
  delayListener = true;
  run();
  await timeout();
  lateListener.resolve();
  await flush();
  assert.equal(listeners.size, 0);
  assert.deepEqual(ids, ["unused"]);
  assert.deepEqual(scripts, ["B", "B", "C", "C", "D", "D"]);
} finally {
  mock.restoreAll();
  mock.timers.reset();
  delete globalThis.window;
  delete globalThis.document;
}
console.log("deep-link-prevented-regression timeout tests passed");
