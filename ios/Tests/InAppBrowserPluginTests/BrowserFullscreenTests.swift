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
            controller.loadViewIfNeeded()
            if let navigation = controller as? UINavigationController,
               let webViewController = navigation.viewControllers.first as? WKWebViewController {
                webViewController.loadViewIfNeeded()
                webViewController.view.layoutIfNeeded()
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.05))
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

        let firstResult = try await call(plugin.openWebView, options: [
            "url": "data:text/html,first", "fullscreen": true, "isPresentAfterPageLoad": true
        ])
        let first = try XCTUnwrap(plugin.webViewController)
        first.capableWebView?.navigationDelegate = nil
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let secondResult = try await call(plugin.openWebView, options: [
            "url": "data:text/html,second", "isPresentAfterPageLoad": true
        ])
        let second = try XCTUnwrap(plugin.webViewController)
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        second.capableWebView?.navigationDelegate = nil
        let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(plugin.presentView(webViewId: secondId, isAnimated: false))
        waitUntilMain(5) {
            secondNavigation.presentingViewController != nil && !secondNavigation.isBeingPresented
        }
        XCTAssertNotNil(secondNavigation.presentingViewController)

        XCTAssertTrue(plugin.presentView(webViewId: firstId, isAnimated: false))
        waitUntilMain(5) {
            firstNavigation.presentingViewController != nil && !firstNavigation.isBeingPresented
        }
        XCTAssertNotNil(firstNavigation.presentingViewController)
        XCTAssertTrue(plugin.webViewController === first)
        let state = try await call(plugin.getFullscreen)
        XCTAssertEqual(state["enabled"] as? Bool, true)
        _ = try await call(plugin.setFullscreen, options: ["enabled": false])
        XCTAssertFalse(first.isBrowserFullscreen)
        XCTAssertFalse(second.isBrowserFullscreen)
        first.pendingStartupFullscreen = true
        plugin.appDidBecomeActive(NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil))
        XCTAssertTrue(first.isBrowserFullscreen)

        _ = try await call(plugin.close, options: ["id": firstId])
        _ = try await call(plugin.close, options: ["id": secondId])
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
            let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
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
            let exit = controller.view.subviews.compactMap { $0 as? UIButton }.first {
                $0.accessibilityIdentifier == "inappbrowser.exitFullscreen"
            }
            XCTAssertEqual(exit?.accessibilityLabel, "Exit fullscreen")
            XCTAssertEqual(exit?.constraints.filter { $0.constant == 44 }.count, 2)
            exit?.sendActions(for: .touchUpInside)
            if controller.isBrowserFullscreen {
                controller.exitBrowserFullscreen()
            }

            XCTAssertFalse(controller.isBrowserFullscreen)
            XCTAssertFalse(controller.prefersStatusBarHidden)
            XCTAssertEqual(navigation.modalPresentationCapturesStatusBarAppearance, capturesStatusBarAppearance)
            XCTAssertFalse(navigation.isNavigationBarHidden)
            XCTAssertTrue(controller.enabledSafeTopMargin)
            XCTAssertTrue(controller.enabledSafeBottomMargin)
            XCTAssertTrue(controller.capableWebView === webView)
            XCTAssertNil(exit?.superview)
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
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        controller.pendingStartupFullscreen = true
        defer { controller.cleanupWebView() }
        try overrideApplicationState(.inactive) {
            controller.viewWillAppear(false)

            XCTAssertTrue(controller.pendingStartupFullscreen)
            XCTAssertFalse(controller.isBrowserFullscreen)
            XCTAssertFalse(navigation.isNavigationBarHidden)
        }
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
            let notification = NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil)
            plugin.appDidBecomeActive(notification)
            XCTAssertTrue(controller.isBrowserFullscreen)
            XCTAssertFalse(controller.pendingStartupFullscreen)
            controller.setBrowserFullscreen(false)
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
        try overrideApplicationState(.inactive) {
            plugin.appDidBecomeActive(NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil))
            XCTAssertTrue(controller.pendingStartupFullscreen)
            XCTAssertFalse(controller.isBrowserFullscreen)
            XCTAssertNil(controller.viewIfLoaded?.window)
        }

        let host = KeyWindowHost()
        defer { host.cleanup() }
        try overrideApplicationState(.active) {
            host.present(navigation)
            XCTAssertTrue(controller.isBrowserFullscreen)
            XCTAssertFalse(controller.pendingStartupFullscreen)
        }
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
