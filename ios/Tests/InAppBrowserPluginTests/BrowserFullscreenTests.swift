import Capacitor
import ObjectiveC
import UIKit
import WebKit
import XCTest
@testable import InappbrowserPlugin

final class BrowserFullscreenTests: XCTestCase {
    private final class BridgeHost: CAPBridgeViewController {
        var contentDirectory = FileManager.default.temporaryDirectory

        override func instanceDescriptor() -> InstanceDescriptor {
            let descriptor = InstanceDescriptor()
            descriptor.appLocation = contentDirectory
            return descriptor
        }
    }

    @MainActor
    private func call(_ method: (CAPPluginCall) -> Void, options: [String: Any] = [:]) async throws -> [String: Any] {
        try await withCheckedThrowingContinuation { continuation in
            let call = CAPPluginCall(callbackId: UUID().uuidString, methodName: "test", options: options, success: { result, _ in
                continuation.resume(returning: result?.data ?? [:])
            }, error: { error in
                continuation.resume(throwing: NSError(domain: "FullscreenTests", code: 1,
                                                      userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]))
            })
            if let call {
                method(call)
            } else {
                continuation.resume(throwing: NSError(domain: "FullscreenTests", code: 2))
            }
        }
    }

    @MainActor
    private func overrideApplicationState(
        _ state: UIApplication.State,
        _ body: () throws -> Void
    ) throws {
        let getter = try XCTUnwrap(class_getInstanceMethod(UIApplication.self, #selector(getter: UIApplication.applicationState)))
        let block: @convention(block) (UIApplication) -> Int = { _ in state.rawValue }
        let implementation = imp_implementationWithBlock(block)
        let original = method_setImplementation(getter, implementation)
        defer {
            method_setImplementation(getter, original)
            imp_removeBlock(implementation)
        }
        try body()
    }

    @MainActor
    private func waitUntilMain(_ timeout: TimeInterval, _ condition: @escaping () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return }
            RunLoop.current.run(mode: .default, before: Date().addingTimeInterval(0.05))
        }
    }

    /// Unit-test bundles may not route `sendActions` through UIApplication; invoke the button's target actions.
    @MainActor
    private func simulateTouchUpInside(_ control: UIControl) {
        let event = UIControl.Event.touchUpInside
        control.sendActions(for: event)
        for target in control.allTargets {
            guard let object = target as? NSObject else { continue }
            for action in control.actions(forTarget: target, forControlEvent: event) ?? [] {
                let selector = NSSelectorFromString(action)
                guard object.responds(to: selector) else { continue }
                if action.hasSuffix(":") {
                    object.perform(selector, with: control)
                } else {
                    object.perform(selector)
                }
            }
        }
    }

    @MainActor
    private final class KeyWindowHost {
        let window: UIWindow
        let presenter: UIViewController

        init() {
            presenter = UIViewController()
            window = UIWindow(frame: UIScreen.main.bounds)
            window.rootViewController = presenter
            window.makeKeyAndVisible()
        }

        func present(_ controller: UIViewController) {
            presenter.present(controller, animated: false)
            waitUntilMainOnHost(2) { controller.presentingViewController != nil && !controller.isBeingPresented }
            controller.loadViewIfNeeded()
            if let navigation = controller as? UINavigationController,
               let webViewController = navigation.viewControllers.first as? WKWebViewController {
                webViewController.loadViewIfNeeded()
                webViewController.view.layoutIfNeeded()
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.05))
        }

        private func waitUntilMainOnHost(_ timeout: TimeInterval, _ condition: @escaping () -> Bool) {
            let deadline = Date().addingTimeInterval(timeout)
            while Date() < deadline {
                if condition() { return }
                RunLoop.current.run(mode: .default, before: Date().addingTimeInterval(0.05))
            }
        }

        func cleanup() {
            presenter.dismiss(animated: false)
            window.isHidden = true
        }
    }

    @MainActor
    func testDeferredPresentationBecomesActiveForFullscreenCommandsAndResume() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: directory) }
        let host = BridgeHost()
        host.contentDirectory = directory
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = host
        window.makeKeyAndVisible()
        let plugin = CapgoInAppBrowserPlugin()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)

        let opened = try await call(plugin.openWebView, options: [
            "url": "data:text/html,fullscreen", "fullscreen": true, "isPresentAfterPageLoad": true
        ])
        let controller = try XCTUnwrap(plugin.webViewController)
        controller.capableWebView?.navigationDelegate = nil
        let webViewId = try XCTUnwrap(opened["id"] as? String)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        waitUntilMain(5) {
            navigation.presentingViewController != nil && !navigation.isBeingPresented
        }
        XCTAssertNotNil(navigation.presentingViewController)
        controller.loadViewIfNeeded()
        waitUntilMain(2) {
            controller.viewIfLoaded?.window != nil
                && plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation)
        }
        plugin.appDidBecomeActive(NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil))

        let state = try await call(plugin.getFullscreen)
        XCTAssertEqual(state["enabled"] as? Bool, true)
        _ = try await call(plugin.setFullscreen, options: ["enabled": false])
        XCTAssertFalse(controller.isBrowserFullscreen)
        controller.pendingStartupFullscreen = true
        controller.loadViewIfNeeded()
        XCTAssertTrue(plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation))
        plugin.appDidBecomeActive(NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil))
        XCTAssertTrue(controller.isBrowserFullscreen)

        _ = try await call(plugin.close, options: ["id": webViewId])
        window.isHidden = true
    }

    @MainActor
    func testPendingStartupKeepsItsOriginWhenSetUrlReplacesTheSource() throws {
        for (url, pending) in [("https://example.com/next", true), ("https://other.example.com", false)] {
            let controller = WKWebViewController(source: .remote(URL(string: "https://example.com/start")!))
            controller.pendingStartupFullscreen = true
            // setUrl replaces source before WebKit delivers its navigation decision.
            let destination = try XCTUnwrap(URL(string: url))
            controller.source = .remote(destination)
            controller.exitFullscreenIfOriginChanges(to: destination)
            XCTAssertEqual(controller.pendingStartupFullscreen, pending)
            XCTAssertFalse(controller.isBrowserFullscreen)
            controller.cleanupWebView()
        }
    }

    func testOriginsNormalizeDefaultPortsButRejectSchemeHostAndPortChanges() {
        let origin = URL(string: "https://example.com/start")!
        XCTAssertTrue(BrowserFullscreenOrigin.isSame(origin, URL(string: "https://example.com:443/next#section")))
        XCTAssertFalse(BrowserFullscreenOrigin.isSame(origin, URL(string: "http://example.com/")))
        XCTAssertFalse(BrowserFullscreenOrigin.isSame(origin, URL(string: "https://other.example.com/")))
        XCTAssertFalse(BrowserFullscreenOrigin.isSame(origin, URL(string: "https://example.com:8443/")))
        XCTAssertFalse(BrowserFullscreenOrigin.isSame(origin, URL(string: "data:text/html,test")))
        XCTAssertFalse(BrowserFullscreenOrigin.isSame(nil, origin))
    }

    func testSetterRejectsMissingAndNonBooleanEnabledValues() throws {
        let plugin = CapgoInAppBrowserPlugin()
        for options: [String: Any] in [[:], ["enabled": 1], ["enabled": "true"], ["enabled": NSNull()]] {
            var rejected = false
            let call = try XCTUnwrap(CAPPluginCall(callbackId: "test", methodName: "setFullscreen", options: options, success: { _, _ in
                XCTFail("Invalid enabled must not resolve")
            }, error: { _ in
                rejected = true
            }))
            plugin.setFullscreen(call)
            XCTAssertTrue(rejected)
        }
    }

    @MainActor
    func testFullscreenPreservesWebViewAndRestoresNavigationAndSafeMargins() throws {
        try overrideApplicationState(.active) {
            let controller = WKWebViewController(source: .remote(URL(string: "data:text/html,fullscreen-exit")!))
            controller.enabledSafeTopMargin = true
            controller.enabledSafeBottomMargin = true
            let navigation = BrowserNavigationController(rootViewController: controller)
            let window = UIWindow(frame: UIScreen.main.bounds)
            window.rootViewController = navigation
            window.makeKeyAndVisible()
            navigation.loadViewIfNeeded()
            controller.loadViewIfNeeded()
            controller.view.layoutIfNeeded()
            navigation.setNavigationBarHidden(false, animated: false)
            let webView = controller.capableWebView
            let capturesStatusBarAppearance = navigation.modalPresentationCapturesStatusBarAppearance
            defer {
                window.isHidden = true
                controller.cleanupWebView()
            }

            controller.setBrowserFullscreen(true)
            controller.setBrowserFullscreen(true)
            XCTAssertTrue(controller.isBrowserFullscreen)
            XCTAssertTrue(controller.prefersStatusBarHidden)
            XCTAssertTrue(controller.prefersHomeIndicatorAutoHidden)
            XCTAssertTrue(navigation.isNavigationBarHidden)
            XCTAssertFalse(controller.enabledSafeTopMargin)
            XCTAssertFalse(controller.enabledSafeBottomMargin)
            XCTAssertTrue(controller.capableWebView === webView)
            XCTAssertTrue(navigation.childForStatusBarHidden === controller)
            XCTAssertTrue(navigation.childForStatusBarStyle === controller)
            let exit = try XCTUnwrap(controller.browserFullscreen.exitButton)
            XCTAssertEqual(exit.accessibilityIdentifier, "inappbrowser.exitFullscreen")
            XCTAssertEqual(exit.accessibilityLabel, "Exit fullscreen")
            XCTAssertEqual(exit.constraints.filter { $0.constant == 44 }.count, 2)
            XCTAssertFalse(exit.allTargets.isEmpty)
            XCTAssertFalse((exit.actions(forTarget: controller, forControlEvent: .touchUpInside) ?? []).isEmpty)
            simulateTouchUpInside(exit)
            waitUntilMain(2) { !controller.isBrowserFullscreen }
            XCTAssertFalse(controller.isBrowserFullscreen)
            XCTAssertFalse(controller.prefersStatusBarHidden)
            XCTAssertEqual(navigation.modalPresentationCapturesStatusBarAppearance, capturesStatusBarAppearance)
            XCTAssertFalse(navigation.isNavigationBarHidden)
            XCTAssertTrue(controller.enabledSafeTopMargin)
            XCTAssertTrue(controller.enabledSafeBottomMargin)
            XCTAssertTrue(controller.capableWebView === webView)
            XCTAssertNil(exit.superview)
        }
    }

    @MainActor
    func testNavigationControllerForwardsStatusBarStyleWhenToolbarVisible() {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        navigation.setNavigationBarHidden(false, animated: false)
        XCTAssertFalse(controller.isBrowserFullscreen)
        XCTAssertTrue(navigation.childForStatusBarStyle === controller)

        controller.statusBarStyle = .lightContent
        XCTAssertEqual(controller.preferredStatusBarStyle, .lightContent)

        controller.statusBarStyle = .darkContent
        XCTAssertEqual(controller.preferredStatusBarStyle, .darkContent)
        controller.cleanupWebView()
    }

    @MainActor
    func testBlankToolbarAndDisabledMarginsRemainUnchangedAfterExit() {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        controller.blankNavigationTab = true
        controller.enabledSafeTopMargin = false
        controller.enabledSafeBottomMargin = false
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        navigation.setNavigationBarHidden(true, animated: false)
        controller.setBrowserFullscreen(true)
        controller.setBrowserFullscreen(false)
        controller.setBrowserFullscreen(false)
        XCTAssertTrue(navigation.isNavigationBarHidden)
        XCTAssertFalse(controller.enabledSafeTopMargin)
        XCTAssertFalse(controller.enabledSafeBottomMargin)
        controller.cleanupWebView()
    }

    @MainActor
    func testInactiveFirstAppearanceKeepsStartupPending() throws {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        controller.pendingStartupFullscreen = true
        defer { controller.cleanupWebView() }
        XCTAssertFalse(controller.shouldApplyPendingStartupFullscreen(applicationState: .inactive))
        XCTAssertTrue(controller.shouldApplyPendingStartupFullscreen(applicationState: .active))
        XCTAssertFalse(controller.isBrowserFullscreen)
    }

    @MainActor
    func testBecomingActiveAppliesVisibleStartupOnlyOnce() throws {
        try overrideApplicationState(.active) {
            let controller = WKWebViewController(source: nil)
            let navigation = BrowserNavigationController(rootViewController: controller)
            let host = KeyWindowHost()
            defer {
                host.cleanup()
                controller.cleanupWebView()
            }
            host.present(navigation)
            let plugin = CapgoInAppBrowserPlugin()
            plugin.webViewController = controller
            plugin.navigationWebViewController = navigation
            controller.pendingStartupFullscreen = true
            waitUntilMain(2) {
                plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation)
            }
            XCTAssertTrue(plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation))
            let notification = NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil)
            plugin.appDidBecomeActive(notification)
            XCTAssertTrue(controller.isBrowserFullscreen)
            XCTAssertFalse(controller.pendingStartupFullscreen)
            controller.setBrowserFullscreen(false)
            controller.pendingStartupFullscreen = false
            plugin.appDidBecomeActive(notification)
            XCTAssertFalse(controller.isBrowserFullscreen)
        }
    }

    @MainActor
    func testBecomingActiveLeavesHiddenStartupPendingUntilPresentation() throws {
        let controller = WKWebViewController(source: nil)
        let navigation = BrowserNavigationController(rootViewController: controller)
        let plugin = CapgoInAppBrowserPlugin()
        plugin.webViewController = controller
        plugin.navigationWebViewController = navigation
        controller.pendingStartupFullscreen = true
        defer { controller.cleanupWebView() }
        XCTAssertFalse(plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller))

        let host = KeyWindowHost()
        defer { host.cleanup() }
        host.present(navigation)
        controller.pendingStartupFullscreen = true
        waitUntilMain(2) {
            plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation)
        }
        XCTAssertTrue(plugin.shouldApplyPendingStartupFullscreenOnBecomeActive(for: controller, navigation: navigation))
        XCTAssertTrue(controller.shouldApplyPendingStartupFullscreen(applicationState: .active))
        controller.setBrowserFullscreen(true)
        XCTAssertTrue(controller.isBrowserFullscreen)
        XCTAssertFalse(controller.pendingStartupFullscreen)
    }

    @MainActor
    func testHiddenStartupCanBeCancelledWithoutApplyingFullscreen() {
        let controller = WKWebViewController()
        controller.pendingStartupFullscreen = true
        XCTAssertFalse(controller.isBrowserFullscreen)
        controller.setBrowserFullscreen(false)
        XCTAssertFalse(controller.pendingStartupFullscreen)
        XCTAssertFalse(controller.isViewLoaded)
    }

    @MainActor
    func testCrossOriginAndRendererTerminationExitWithoutReplacingWebView() throws {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        let webView = try XCTUnwrap(controller.capableWebView)
        controller.setBrowserFullscreen(true)
        controller.exitFullscreenIfOriginChanges(to: URL(string: "https://example.com/next"))
        XCTAssertTrue(controller.isBrowserFullscreen)
        controller.exitFullscreenIfOriginChanges(to: URL(string: "https://other.example.com"))
        XCTAssertFalse(controller.isBrowserFullscreen)
        controller.setBrowserFullscreen(true)
        controller.webViewWebContentProcessDidTerminate(webView)
        XCTAssertFalse(controller.isBrowserFullscreen)
        XCTAssertTrue(controller.capableWebView === webView)
        controller.cleanupWebView()
    }

    @MainActor
    func testRuntimeMarginSettingsApplyOnExitAndOtherWebViewsStayUnchanged() {
        let first = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let second = WKWebViewController(source: .remote(URL(string: "https://other.example.com")!))
        let navigation = BrowserNavigationController(rootViewController: first)
        navigation.loadViewIfNeeded()
        first.setBrowserFullscreen(true)
        first.updateSafeTopMargin(false)
        first.updateSafeBottomMargin(true)
        XCTAssertFalse(first.enabledSafeBottomMargin)
        XCTAssertFalse(second.isBrowserFullscreen)
        first.setBrowserFullscreen(false)
        XCTAssertFalse(first.enabledSafeTopMargin)
        XCTAssertTrue(first.enabledSafeBottomMargin)
        XCTAssertFalse(second.isBrowserFullscreen)
        first.cleanupWebView()
        second.cleanupWebView()
    }

    @MainActor
    func testExitButtonPositionAdaptsToOrientationAndKeepsTheTouchTarget() throws {
        let controller = WKWebViewController(source: nil)
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        controller.setBrowserFullscreen(true)
        let button = try XCTUnwrap(controller.browserFullscreen.exitButton)
        let top = try XCTUnwrap(controller.browserFullscreen.exitButtonTop)
        let trailing = try XCTUnwrap(controller.browserFullscreen.exitButtonTrailing)

        controller.view.bounds.size = CGSize(width: 393, height: 852)
        controller.viewDidLayoutSubviews()
        XCTAssertEqual(trailing.constant, 0)
        XCTAssertEqual(controller.view.safeAreaInsets.top + top.constant,
                       max(8, controller.view.safeAreaInsets.top - 8))

        controller.view.bounds.size = CGSize(width: 852, height: 393)
        controller.viewDidLayoutSubviews()
        XCTAssertEqual(top.constant, 8)
        XCTAssertEqual(trailing.constant, 8)
        XCTAssertTrue(controller.browserFullscreen.exitButton === button)
        XCTAssertEqual(button.constraints.filter { $0.constant == 44 }.count, 2)

        controller.view.bounds.size = CGSize(width: 393, height: 852)
        controller.viewDidLayoutSubviews()
        XCTAssertEqual(trailing.constant, 0)
        XCTAssertGreaterThanOrEqual(controller.view.safeAreaInsets.top + top.constant, 8)
        controller.setBrowserFullscreen(false)
        XCTAssertNil(controller.browserFullscreen.exitButtonTop)
        XCTAssertNil(controller.browserFullscreen.exitButtonTrailing)
        controller.cleanupWebView()
    }

    @MainActor
    func testFramedAndBehindHostViewsCannotEnterFullscreen() {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        controller.customHeight = 300
        XCTAssertFalse(controller.supportsBrowserFullscreen)
        controller.setBrowserFullscreen(true)
        XCTAssertFalse(controller.isBrowserFullscreen)
        controller.customHeight = nil
        controller.isLayeredBehind = true
        XCTAssertFalse(controller.supportsBrowserFullscreen)
    }
}
