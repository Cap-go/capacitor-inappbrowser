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
3. Run the example app on a simulator, or: `maestro test .maestro/multi-open-active-selection-ios.yaml`

The top **Maestro Ready** banner and console lines prefixed with `[MultiOpenActiveSelection]` show `Multi-open ok` or `Multi-open refused`.

### iOS unregister fullscreen XCTest (Mac)

`scripts/run-unregister-active-selection-fullscreen-test.sh` runs two `BrowserFullscreenTests` cases via `xcodebuild` on an iOS Simulator. Pass a device type name (for example `iPhone Duo`) to create a simulator when no existing device matches, or set `DEST=id=<udid>`.

### Run locally

1. Start an Android emulator or connect a device with `adb`.
2. Install Maestro CLI.
3. From the repo root, run `bun run test:maestro:android`.
