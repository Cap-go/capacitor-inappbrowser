## Maestro

This folder contains Maestro coverage for the example app.

### Example app smoke test

`android/example-app-smoke.yaml` runs the broader example app smoke test. It uses a self-contained feature harness in the app to exercise managed WebView APIs, proxy handling, JavaScript messaging, screenshots, visibility controls, dimensions, cookies, navigation, reload, popup handling, close events, and then runs the native download handling smoke test.

### Download handling smoke test

`download-handling-android.yaml` opens the example app's auto-download demo and verifies that the downloaded blob file is rendered back inside the in-app browser.

### Visual regression (CI)

`visual-regression-assert.yaml` opens a blank-toolbar layout probe in the example app and compares emulator or simulator screenshots against baselines in `visual-regression/baselines/` (set `BASELINE_PATH` per platform). CI runs Android and iOS jobs in `.github/workflows/test.yml` with animations disabled and a fixed status bar.

Record new baselines locally with `visual-regression-record.yaml` after intentional UI changes.

### Deep link prevented smoke test

`deep-link-prevented-android.yaml` and `deep-link-prevented-ios.yaml` run the example app regression harness: a custom scheme must emit `deepLinkPrevented`, and a normal `https://` navigation must not.

### Download preview none (`downloadPreview: 'none'`)

`download-preview-none-android.yaml` and `download-preview-none-ios.yaml` run the example app harness in `example-app/src/js/download-preview-regression.js`. It opens a webview with `handleDownloads: true` and `downloadPreview: 'none'`, downloads a PDF and a text file, and checks the plugin's `downloadCompleted` events (`handledBy: 'none'`) plus that the same page instance keeps running. The flow then asserts the page is still on screen with no Open with sheet or Quick Look, and runs a failure case where an invalid `downloadPreview` rejects with and without `handleDownloads`. Run on Android with `bun run maestro:test:android:download-preview-none` and on iOS with `sh ./scripts/run-ios-maestro-download-preview-none.sh`.

### Download failure cases (`downloadPreview: 'none'`)

`download-failure-network-*.yaml`, `download-failure-low-memory-*.yaml` and `download-failure-kill-*.yaml` (Android and iOS) cover what happens when a download does not go the happy path. They use the harness in `example-app/src/js/download-failure-regression.js` and the local test server `scripts/maestro-download-server.mjs`, which serves the page, a slow PDF, a PDF that drops the connection halfway, and reports what it really saw at `/state`. Use `scripts/run-maestro-download-failures.sh <android|ios> [network|low-memory|kill]`, which starts a fresh server per flow and delivers the low memory trigger. Like the deep link and preview none runners, it retries a flow once, and only when Maestro fails with `IOSDriverTimeoutException`. On Android, `bun run maestro:test:android:download-failures` runs all three, and `maestro:test:android:download-failure-{network,low-memory,kill}` run one flow each.

- Network failure: the server destroys the socket mid-download. The flow needs the plugin's `downloadFailed` event (with error and source url), the page still running, a second download on the same page completing with `handledBy: 'none'`, and after `close()` a `closeEvent` and no more page heartbeats (no leaked webview).
- Low memory: while the server is streaming, the runner sends `adb shell am send-trim-memory app.capgo.inappbrowser RUNNING_CRITICAL` (Android) or the simulator low memory notification (iOS). The runner reports the trigger to the server only after the app logged that it received it. The flow needs `downloadCompleted` with `handledBy: 'none'` on the same page afterwards.
- Kill: the app process is stopped while the server is streaming. After the relaunch no webview or preview is left, the server must show the interrupted request gone and not completed, and a new download completes with `handledBy: 'none'` on a fresh page.

The example app allows cleartext to `10.0.2.2`, `127.0.0.1` and `localhost` (`network_security_config.xml`) for the test server. Needs `node` or `bun` and `curl` on the host.

### Run locally

1. Start an Android emulator or connect a device with `adb`.
2. Install Maestro CLI.
3. From the repo root, run `bun run test:maestro:android`.
