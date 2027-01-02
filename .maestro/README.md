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

### Multi-open active selection (iOS example app)

The example app QA panel includes **Run Multi-Open Active Selection (Maestro)**. Build the plugin into the app before syncing iOS:

1. From the repo root: `bun run build`
2. `cd example-app && bun install --ignore-scripts && bun run build && bunx cap sync ios`
3. Return to the repo root (`cd ..`), then run the example app on a simulator, or: `maestro test -e APP_ID=app.capgo.inappbrowser .maestro/multi-open-active-selection-ios.yaml`

CI uses this flow to confirm the first immediate `openWebView` settles (deferred presentation confirmation) and its id is the active webview (`reload` without `id` succeeds). It also runs `sendToBack` and `bringToFront` right after the open settles. The **Maestro Ready** banner shows `Multi-open harness done` when that check finishes. Second-open stack vs reject policy is [#824](https://github.com/Cap-go/capacitor-inappbrowser/issues/824) / PR #825, not this harness.

CI runs this flow in the `iOS Maestro multi-open active selection` job via `scripts/run-ios-maestro-multi-open-active-selection.sh`.

### iOS unregister fullscreen XCTest (Mac)

`scripts/run-unregister-active-selection-fullscreen-test.sh` runs three `BrowserFullscreenTests` active selection cases via `xcodebuild` on an iOS Simulator. Pass the mode and device type (for example `./scripts/run-unregister-active-selection-fullscreen-test.sh pr "iPhone Duo"`) to create a simulator when no existing device matches, or set `DEST=id=<udid>`.

### Run locally

1. Start an Android emulator or connect a device with `adb`.
2. Install Maestro CLI.
3. From the repo root, run `bun run test:maestro:android`.
