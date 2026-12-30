import Capacitor
import UIKit
import WebKit
import XCTest
@testable import InappbrowserPlugin

final class PresentViewCountingPlugin: CapgoInAppBrowserPlugin {
    private(set) var presentViewInvocationCount = 0
    var onPresentView: (() -> Void)?

    @discardableResult
    override func presentView(webViewId: String? = nil, isAnimated: Bool = true) -> Bool {
        presentViewInvocationCount += 1
        onPresentView?()
        return super.presentView(webViewId: webViewId, isAnimated: isAnimated)
    }
}

final class ForcedPresentFailurePlugin: CapgoInAppBrowserPlugin {
    @discardableResult
    override func presentView(webViewId: String? = nil, isAnimated: Bool = true) -> Bool {
        false
    }
}

final class FailSecondPresentPlugin: CapgoInAppBrowserPlugin {
    private var presentAttemptCount = 0

    @discardableResult
    override func presentView(webViewId: String? = nil, isAnimated: Bool = true) -> Bool {
        presentAttemptCount += 1
        if presentAttemptCount >= 2 {
            return false
        }
        return super.presentView(webViewId: webViewId, isAnimated: isAnimated)
    }
}

final class BrowserFullscreenTests: XCTestCase {
    /// Must exceed navigation presentation confirmation timeout (10s) used by deferred immediate opens.
    private static let pluginCallTimeout: TimeInterval = 12

    private static var canHostUIWindow: Bool {
        #if targetEnvironment(macCatalyst)
        return UIApplication.perform(#selector(getter: UIApplication.shared)) != nil
        #else
        return true
        #endif
    }

    @MainActor
    private final class TestPresentationHost {
        private let root: UIViewController
        private let useWindow: Bool
        private var window: UIWindow?
        private var presentedStack: [UINavigationController] = []

        init(root: UIViewController, useWindow: Bool = BrowserFullscreenTests.canHostUIWindow) {
            self.root = root
            self.useWindow = useWindow
            if useWindow {
                let window = UIWindow(frame: UIScreen.main.bounds)
                if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
                    window.windowScene = scene
                }
                window.rootViewController = root
                window.makeKeyAndVisible()
                self.window = window
            } else {
                root.loadViewIfNeeded()
            }
        }

        func makeEnvironment() -> BrowserPresentationEnvironment {
            var environment = BrowserPresentationEnvironment()
            environment.isPresented = { [weak self] navigation in
                self?.presentedStack.contains { $0 === navigation } ?? false
            }
            environment.hasPresentedChild = { [weak self] controller in
                guard let self else { return false }
                if controller === self.root {
                    return !self.presentedStack.isEmpty
                }
                if let index = self.presentedStack.firstIndex(where: { $0 === controller }) {
                    return index < self.presentedStack.count - 1
                }
                return false
            }
            environment.isInWindow = { [weak self] controller in
                guard let self, controller.isViewLoaded else { return false }
                return self.presentedStack.contains { $0 === controller || $0 === controller.navigationController }
            }
            environment.present = { [weak self] navigation, _, animated, completion in
                guard let self else {
                    completion(false)
                    return
                }
                if !self.presentedStack.contains(where: { $0 === navigation }) {
                    self.presentedStack.append(navigation)
                }
                navigation.loadViewIfNeeded()
                navigation.topViewController?.loadViewIfNeeded()
                navigation.topViewController?.viewWillAppear(animated)
                completion(true)
            }
            environment.dismiss = { [weak self] navigation, _, completion in
                if let self, let index = self.presentedStack.firstIndex(where: { $0 === navigation }) {
                    self.presentedStack.removeSubrange(index...)
                }
                completion?()
            }
            return environment
        }

        func attach(to plugin: CapgoInAppBrowserPlugin) {
            if !useWindow {
                plugin.presentationEnvironment = makeEnvironment()
            }
        }

        func present(_ navigation: UINavigationController) async {
            if useWindow {
                await withCheckedContinuation { continuation in
                    root.present(navigation, animated: false) { continuation.resume() }
                }
                return
            }
            let environment = makeEnvironment()
            await withCheckedContinuation { continuation in
                environment.present(navigation, root, false) { _ in
                    continuation.resume()
                }
            }
        }

        func dismiss(_ navigation: UINavigationController) async {
            if useWindow {
                await withCheckedContinuation { continuation in
                    root.dismiss(animated: false) { continuation.resume() }
                }
                return
            }
            let environment = makeEnvironment()
            await withCheckedContinuation { continuation in
                environment.dismiss(navigation, false) {
                    continuation.resume()
                }
            }
        }

        func isPresented(_ navigation: UINavigationController) -> Bool {
            if useWindow {
                return navigation.presentingViewController != nil && !navigation.isBeingPresented
            }
            return presentedStack.contains { $0 === navigation }
        }

        func tearDown() {
            window?.isHidden = true
            window = nil
            presentedStack.removeAll()
        }
    }

    private class BridgeHost: CAPBridgeViewController {
        var contentDirectory = FileManager.default.temporaryDirectory

        override func instanceDescriptor() -> InstanceDescriptor {
            let descriptor = InstanceDescriptor()
            descriptor.appLocation = contentDirectory
            return descriptor
        }
    }

    private final class TransitioningBridgeHost: BridgeHost {
        override var isBeingPresented: Bool {
            true
        }
    }

    private struct PluginTestHarness {
        let plugin: CapgoInAppBrowserPlugin
        let host: BridgeHost
        let teardown: () -> Void
    }

    @MainActor
    private func makePluginTestHarness(
        makeHost: () -> BridgeHost = { BridgeHost() },
        makePlugin: () -> CapgoInAppBrowserPlugin = { CapgoInAppBrowserPlugin() }
    ) throws -> PluginTestHarness {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        let host = makeHost()
        host.contentDirectory = directory
        let presentationHost = TestPresentationHost(root: host)
        let plugin = makePlugin()
        presentationHost.attach(to: plugin)
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)
        host.loadViewIfNeeded()
        host.view.layoutIfNeeded()
        return PluginTestHarness(
            plugin: plugin,
            host: host,
            teardown: {
                try? FileManager.default.removeItem(at: directory)
                presentationHost.tearDown()
            }
        )
    }

    @MainActor
    private func drainMainQueue(iterations: Int = 1) async {
        let passes = max(1, iterations)
        for pass in 0 ..< passes {
            let drained = expectation(description: "main queue drained \(pass)")
            DispatchQueue.main.async {
                drained.fulfill()
            }
            await fulfillment(of: [drained], timeout: 2)
        }
    }

    private func logUnregisterActiveSelectionStep(_ message: String) {
        NSLog("[UnregisterActiveSelection] %@", message)
    }

    @MainActor
    private func runUnregisterActiveSelectionStep<T>(
        _ step: String,
        _ operation: () async throws -> T
    ) async throws -> T {
        logUnregisterActiveSelectionStep("BEGIN \(step)")
        do {
            let value = try await operation()
            logUnregisterActiveSelectionStep("END \(step)")
            return value
        } catch {
            logUnregisterActiveSelectionStep("THROW \(step): \(String(describing: error))")
            for symbol in Thread.callStackSymbols {
                logUnregisterActiveSelectionStep("stack \(symbol)")
            }
            throw error
        }
    }

    @MainActor
    private func assertUnregisterActiveSelectionStep(
        _ step: String,
        file: StaticString = #filePath,
        line: UInt = #line,
        _ assertions: () throws -> Void
    ) rethrows {
        logUnregisterActiveSelectionStep("BEGIN \(step)")
        defer { logUnregisterActiveSelectionStep("END \(step)") }
        do {
            try assertions()
        } catch {
            logUnregisterActiveSelectionStep("THROW \(step): \(String(describing: error))")
            for symbol in Thread.callStackSymbols {
                logUnregisterActiveSelectionStep("stack \(symbol)")
            }
            throw error
        }
    }

    @MainActor
    private func emergencyCloseWebViewsForUnregisterTest(
        plugin: CapgoInAppBrowserPlugin,
        ids: [String]
    ) async {
        logUnregisterActiveSelectionStep("BEGIN emergency teardown")
        for id in ids.reversed() {
            do {
                _ = try await runUnregisterActiveSelectionStep("emergency close \(id)") {
                    try await self.call(plugin.close, options: ["id": id, "isAnimated": false])
                }
            } catch {
                logUnregisterActiveSelectionStep("emergency close \(id) ignored: \(String(describing: error))")
            }
        }
        var attempts = 0
        while plugin.webViewController != nil && attempts < 8 {
            attempts += 1
            if let activeId = plugin.webViewController?.instanceId {
                do {
                    _ = try await runUnregisterActiveSelectionStep("emergency close active \(activeId)") {
                        try await self.call(plugin.close, options: ["id": activeId, "isAnimated": false])
                    }
                } catch {
                    logUnregisterActiveSelectionStep("emergency close active \(activeId) ignored: \(String(describing: error))")
                }
            } else {
                do {
                    _ = try await runUnregisterActiveSelectionStep("emergency close legacy active") {
                        try await self.call(plugin.close, options: ["isAnimated": false])
                    }
                } catch {
                    logUnregisterActiveSelectionStep("emergency close legacy active ignored: \(String(describing: error))")
                }
            }
            await drainMainQueue(iterations: 2)
        }
        await drainMainQueue(iterations: 3)
        logUnregisterActiveSelectionStep("END emergency teardown")
    }

    /// Deferred presentation, remote WebKit loads, and UIApplication lifecycle hooks need a foreground
    /// hosted UIApplication with a key window (SwiftPM tests still run inside the simulator host).
    @MainActor
    private func requireInteractiveHostApplication(file: StaticString = #file, line: UInt = #line) -> Bool {
        // Without an application, TestPresentationHost stands in for the window.
        guard Self.canHostUIWindow else { return true }
        let windowScenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard windowScenes.contains(where: { scene in
            scene.activationState == .foregroundActive || scene.activationState == .foregroundInactive
        }) else {
            XCTFail(
                "No foreground UIWindowScene (UIApplication is not in an active simulator host)",
                file: file,
                line: line
            )
            return false
        }
        guard windowScenes.flatMap(\.windows).contains(where: \.isKeyWindow) else {
            XCTFail(
                "UIApplication has no key window (modal presentation and WebKit need a hosted window)",
                file: file,
                line: line
            )
            return false
        }
        return true
    }

    @MainActor
    private func startPluginCall(
        plugin: CapgoInAppBrowserPlugin,
        method: (CAPPluginCall) -> Void,
        options: [String: Any] = [:],
        completion: @escaping (Result<[String: Any], Error>) -> Void
    ) {
        guard let pluginCall = CAPPluginCall(
            callbackId: UUID().uuidString,
            methodName: "test",
            options: options,
            success: { result, _ in
                completion(.success(result?.data ?? [:]))
            },
            error: { error in
                completion(.failure(NSError(
                    domain: "FullscreenTests",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]
                )))
            }
        ) else {
            completion(.failure(NSError(domain: "FullscreenTests", code: 2)))
            return
        }
        method(pluginCall)
    }

    @MainActor
    private func call(_ method: (CAPPluginCall) -> Void, options: [String: Any] = [:]) async throws -> [String: Any] {
        let expectation = expectation(description: "Capacitor plugin call")
        var resultData: [String: Any] = [:]
        var pluginError: Error?
        guard let pluginCall = CAPPluginCall(
            callbackId: UUID().uuidString,
            methodName: "test",
            options: options,
            success: { result, _ in
                resultData = result?.data ?? [:]
                expectation.fulfill()
            },
            error: { error in
                pluginError = NSError(
                    domain: "FullscreenTests",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]
                )
                expectation.fulfill()
            }
        ) else {
            throw NSError(domain: "FullscreenTests", code: 2)
        }
        method(pluginCall)
        await fulfillment(of: [expectation], timeout: Self.pluginCallTimeout)
        if let pluginError {
            throw pluginError
        }
        return resultData
    }

    @MainActor
    func testDeferredPresentationBecomesActiveForFullscreenCommandsAndResume() async throws {
        guard requireInteractiveHostApplication() else { return }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: directory) }
        let host = BridgeHost()
        host.contentDirectory = directory
        let presentationHost = TestPresentationHost(root: host)
        let plugin = CapgoInAppBrowserPlugin()
        presentationHost.attach(to: plugin)
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)

        let firstResult = try await call(plugin.openWebView, options: [
            "url": "https://first.example.test", "fullscreen": true, "isPresentAfterPageLoad": true
        ])
        let first = try XCTUnwrap(plugin.webViewController)
        first.capableWebView?.navigationDelegate = nil
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let secondResult = try await call(plugin.openWebView, options: [
            "url": "https://second.example.test", "isPresentAfterPageLoad": true
        ])
        let second = try XCTUnwrap(plugin.webViewController)
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        second.capableWebView?.navigationDelegate = nil
        let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(plugin.presentView(webViewId: secondId, isAnimated: false))
        await fulfillment(of: [XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            presentationHost.isPresented(secondNavigation)
        }, object: nil)], timeout: 5)

        XCTAssertTrue(plugin.presentView(webViewId: firstId, isAnimated: false))
        await fulfillment(of: [XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            presentationHost.isPresented(firstNavigation)
        }, object: nil)], timeout: 5)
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
        presentationHost.tearDown()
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
        guard requireInteractiveHostApplication() else { return }
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        controller.enabledSafeTopMargin = true
        controller.enabledSafeBottomMargin = true
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        navigation.setNavigationBarHidden(false, animated: false)
        let webView = controller.capableWebView
        let capturesStatusBarAppearance = navigation.modalPresentationCapturesStatusBarAppearance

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

        XCTAssertFalse(controller.isBrowserFullscreen)
        XCTAssertFalse(controller.prefersStatusBarHidden)
        XCTAssertEqual(navigation.modalPresentationCapturesStatusBarAppearance, capturesStatusBarAppearance)
        XCTAssertFalse(navigation.isNavigationBarHidden)
        XCTAssertTrue(controller.enabledSafeTopMargin)
        XCTAssertTrue(controller.enabledSafeBottomMargin)
        XCTAssertTrue(controller.capableWebView === webView)
        XCTAssertNil(exit?.superview)
        controller.cleanupWebView()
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
        guard requireInteractiveHostApplication() else { return }
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        controller.pendingStartupFullscreen = true
        controller.browserFullscreen.isApplicationActive = { false }
        defer {
            controller.cleanupWebView()
        }

        controller.viewWillAppear(false)

        XCTAssertTrue(controller.pendingStartupFullscreen)
        XCTAssertFalse(controller.isBrowserFullscreen)
        XCTAssertFalse(navigation.isNavigationBarHidden)
    }

    @MainActor
    func testBecomingActiveAppliesVisibleStartupOnlyOnce() async throws {
        guard requireInteractiveHostApplication() else { return }
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        let presentationHost = TestPresentationHost(root: UIViewController())
        await presentationHost.present(navigation)
        let plugin = CapgoInAppBrowserPlugin()
        presentationHost.attach(to: plugin)
        plugin.webViewController = controller
        plugin.navigationWebViewController = navigation
        // Model a startup request that was still pending when presentation finished inactive.
        controller.pendingStartupFullscreen = true
        let notification = NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil)
        plugin.appDidBecomeActive(notification)
        XCTAssertTrue(controller.isBrowserFullscreen)
        XCTAssertFalse(controller.pendingStartupFullscreen)
        controller.setBrowserFullscreen(false)
        plugin.appDidBecomeActive(notification)
        XCTAssertFalse(controller.isBrowserFullscreen)
        await presentationHost.dismiss(navigation)
        presentationHost.tearDown()
        controller.cleanupWebView()
    }

    @MainActor
    func testBecomingActiveLeavesHiddenStartupPendingUntilPresentation() async throws {
        guard requireInteractiveHostApplication() else { return }
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        let presentationHost = TestPresentationHost(root: UIViewController())
        let plugin = CapgoInAppBrowserPlugin()
        presentationHost.attach(to: plugin)
        plugin.webViewController = controller
        plugin.navigationWebViewController = navigation
        controller.pendingStartupFullscreen = true
        plugin.appDidBecomeActive(NSNotification(name: UIApplication.didBecomeActiveNotification, object: nil))
        XCTAssertTrue(controller.pendingStartupFullscreen)
        XCTAssertFalse(controller.isBrowserFullscreen)
        XCTAssertNil(controller.viewIfLoaded?.window)

        await presentationHost.present(navigation)
        XCTAssertTrue(controller.isBrowserFullscreen)
        XCTAssertFalse(controller.pendingStartupFullscreen)
        await presentationHost.dismiss(navigation)
        presentationHost.tearDown()
        controller.cleanupWebView()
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

#if !CAPGO_MAIN_PLUGIN_COMPARE
    @MainActor
    func testHideCancelsDeferredAutoPresentation() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin

        let deferredResult = try await call(plugin.openWebView, options: [
            "url": "https://deferred-hide.example.test",
            "isPresentAfterPageLoad": true,
        ])
        let deferredId = try XCTUnwrap(deferredResult["id"] as? String)
        let deferredController = try XCTUnwrap(plugin.webViewController)
        deferredController.capableWebView?.navigationDelegate = nil
        let deferredNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(deferredController.isPresentAfterPageLoad)

        _ = try await call(plugin.hide, options: ["id": deferredId])
        XCTAssertTrue(deferredController.isPresentAfterPageLoad)
        XCTAssertTrue(deferredController.opensHidden)
        XCTAssertFalse(deferredController.shouldAutoPresentAfterLoad)

        XCTAssertTrue(plugin.presentView(webViewId: deferredId, isAnimated: false))
        XCTAssertNil(deferredNavigation.presentingViewController)

        deferredController.didpageInit = false
        if let webView = deferredController.capableWebView {
            deferredController.webView(webView, didFinish: nil)
        }
        XCTAssertNil(deferredNavigation.presentingViewController)

        _ = try await call(plugin.close, options: ["id": deferredId])
    }
#endif

#if !CAPGO_MAIN_PLUGIN_COMPARE
    @MainActor
    func testPageLoadPreShowScriptRunsAfterHideThenShow() async throws {
        let harness = try makePluginTestHarness(makePlugin: { PresentViewCountingPlugin() })
        defer { harness.teardown() }
        guard let plugin = harness.plugin as? PresentViewCountingPlugin else {
            XCTFail("Expected PresentViewCountingPlugin")
            return
        }
        let preShowProbeKey = "__capgoPreShowProbe"
        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://preshow-hide-show.example.test/",
            "isPresentAfterPageLoad": true,
            "preShowScript": "window.\(preShowProbeKey) = 1;",
            "preShowScriptInjectionTime": "pageLoad",
        ])
        let webViewId = try XCTUnwrap(openResult["id"] as? String)
        let controller = try XCTUnwrap(plugin.webViewController)
        controller.capableWebView?.navigationDelegate = nil

        _ = try await call(plugin.hide, options: ["id": webViewId])
        XCTAssertTrue(controller.isPresentAfterPageLoad)
        _ = try await call(plugin.show, options: ["id": webViewId])
        XCTAssertFalse(controller.opensHidden)
        XCTAssertTrue(controller.isPresentAfterPageLoad)

        guard let webView = controller.capableWebView else {
            XCTFail("Missing managed web view")
            return
        }
        let presentedAfterPreShow = expectation(description: "present after page load preShow")
        plugin.onPresentView = { presentedAfterPreShow.fulfill() }
        webView.navigationDelegate = controller
        webView.loadHTMLString("<html><body></body></html>", baseURL: URL(string: "https://preshow-hide-show.example.test/"))
        await fulfillment(of: [presentedAfterPreShow], timeout: 15)
        XCTAssertGreaterThan(plugin.presentViewInvocationCount, 0)
        let preShowScriptRan = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Bool, Error>) in
            webView.evaluateJavaScript("window.\(preShowProbeKey) === 1") { value, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                continuation.resume(returning: (value as? NSNumber)?.boolValue == true)
            }
        }
        XCTAssertTrue(preShowScriptRan)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }
#endif

    @MainActor
    func testBringToFrontRevealsHiddenLayeredBrowser() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://hidden-layered.example.test/",
            "hidden": true,
        ])
        let webViewId = try XCTUnwrap(openResult["id"] as? String)
        let controller = try XCTUnwrap(plugin.webViewController)
        controller.capableWebView?.navigationDelegate = nil
        _ = try await call(plugin.sendToBack, options: ["id": webViewId])
        _ = try await call(plugin.bringToFront, options: ["id": webViewId, "isAnimated": false])
        XCTAssertFalse(controller.opensHidden)
        XCTAssertFalse(controller.isLayeredBehind)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testCloseDuringPendingImmediateOpenSettlesOpenCall() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openSettled = expectation(description: "open settled")
        let closeSettled = expectation(description: "close settled")
        var openFailureMessage: String?
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://close-during-present.example.test/",
        ]) { result in
            switch result {
            case .success:
                XCTFail("Expected immediate open to reject when closed during presentation")
            case .failure(let error):
                openFailureMessage = error.localizedDescription
            }
            openSettled.fulfill()
        }
        startPluginCall(plugin: plugin, method: plugin.close, options: [:]) { _ in
            closeSettled.fulfill()
        }
        await drainMainQueue()
        await fulfillment(of: [openSettled, closeSettled], timeout: 5)
        XCTAssertFalse(openFailureMessage?.isEmpty ?? true)
        XCTAssertNil(plugin.webViewController)
    }

    @MainActor
    func testHideDuringPendingImmediateOpenResolvesAndAllowsShow() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openSettled = expectation(description: "open settled")
        var openedId: String?
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://hide-during-present.example.test/",
        ]) { result in
            if case .success(let data) = result {
                openedId = data["id"] as? String
            } else {
                XCTFail("Expected immediate open to resolve when hide cancels presentation")
            }
            openSettled.fulfill()
        }
        await drainMainQueue(iterations: 1)
        let webViewId = try XCTUnwrap(plugin.webViewController?.instanceId)
        _ = try await call(plugin.hide, options: ["id": webViewId])
        await fulfillment(of: [openSettled], timeout: 5)
        XCTAssertEqual(openedId, webViewId)
        _ = try await call(plugin.show, options: ["id": webViewId])
        XCTAssertEqual(plugin.webViewController?.instanceId, webViewId)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testSendToBackDuringPendingImmediateOpenResolvesAndAllowsBringToFront() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openSettled = expectation(description: "open settled")
        var openedId: String?
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://sendtoback-during-present.example.test/",
        ]) { result in
            if case .success(let data) = result {
                openedId = data["id"] as? String
            } else {
                XCTFail("Expected immediate open to resolve when sendToBack cancels presentation")
            }
            openSettled.fulfill()
        }
        await drainMainQueue(iterations: 1)
        let webViewId = try XCTUnwrap(plugin.webViewController?.instanceId)
        _ = try await call(plugin.sendToBack, options: ["id": webViewId])
        let controller = try XCTUnwrap(plugin.webViewController)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        let hostWebView = try XCTUnwrap(harness.host.bridge?.webView)
        XCTAssertTrue(controller.isLayeredBehind)
        XCTAssertTrue(navigation.view.superview === hostWebView)
        await fulfillment(of: [openSettled], timeout: 5)
        XCTAssertEqual(openedId, webViewId)
        XCTAssertTrue(controller.isLayeredBehind)
        _ = try await call(plugin.bringToFront, options: ["id": webViewId, "isAnimated": false])
        XCTAssertEqual(plugin.webViewController?.instanceId, webViewId)
        XCTAssertFalse(try XCTUnwrap(plugin.webViewController).isLayeredBehind)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection() async throws {
        logUnregisterActiveSelectionStep("BEGIN test body")
        defer { logUnregisterActiveSelectionStep("END test body") }

        let harness = try await runUnregisterActiveSelectionStep("makePluginTestHarness") {
            try self.makePluginTestHarness()
        }
        let plugin = harness.plugin
        var openedWebViewIds: [String] = []
        addTeardownBlock { [harness] in
            let teardownCompleted = XCTestExpectation(description: "unregister active selection teardown")
            Task { @MainActor in
                defer { teardownCompleted.fulfill() }
                await self.emergencyCloseWebViewsForUnregisterTest(
                    plugin: harness.plugin,
                    ids: openedWebViewIds
                )
                harness.teardown()
            }
            _ = XCTWaiter.wait(for: [teardownCompleted], timeout: 12)
        }

        let idAResult = try await runUnregisterActiveSelectionStep("openWebView hidden idA") {
            try await self.call(plugin.openWebView, options: [
                "url": "https://preserve-active-a.example.test/",
                "hidden": true,
            ])
        }
        let idA = try XCTUnwrap(idAResult["id"] as? String)
        openedWebViewIds.append(idA)
        try await runUnregisterActiveSelectionStep("drain after hidden open idA") {
            for _ in 0 ..< 3 {
                await self.drainMainQueue()
            }
        }

        let idBResult = try await runUnregisterActiveSelectionStep("openWebView visible idB") {
            try await self.call(plugin.openWebView, options: ["url": "https://preserve-active-b.example.test/"])
        }
        let idB = try XCTUnwrap(idBResult["id"] as? String)
        openedWebViewIds.append(idB)
        try assertUnregisterActiveSelectionStep("assert active idB after opens") {
            XCTAssertEqual(plugin.webViewController?.instanceId, idB)
        }
        try await runUnregisterActiveSelectionStep("drain after visible open idB") {
            for _ in 0 ..< 3 {
                await self.drainMainQueue()
            }
        }

        _ = try await runUnregisterActiveSelectionStep("close hidden idA") {
            try await self.call(plugin.close, options: ["id": idA, "isAnimated": false])
        }
        try assertUnregisterActiveSelectionStep("assert active idB after close hidden idA") {
            XCTAssertEqual(plugin.webViewController?.instanceId, idB)
        }

        _ = try await runUnregisterActiveSelectionStep("close idB") {
            try await self.call(plugin.close, options: ["id": idB, "isAnimated": false])
        }
        try assertUnregisterActiveSelectionStep("assert nil webViewController after close idB") {
            XCTAssertNil(plugin.webViewController)
        }
    }

    @MainActor
    func testClosingInactiveWebViewPreservesSelectionThatDiffersFromRegistrationOrder() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        var ids: [String] = []
        for name in ["a", "b", "c"] {
            let result = try await call(plugin.openWebView, options: [
                "url": "https://selection-order-\(name).example.test/",
                "hidden": true,
            ])
            ids.append(try XCTUnwrap(result["id"] as? String))
        }
        XCTAssertEqual(plugin.webViewController?.instanceId, ids[2])

        _ = try await call(plugin.show, options: ["id": ids[0]])
        XCTAssertEqual(plugin.webViewController?.instanceId, ids[0])
        _ = try await call(plugin.close, options: ["id": ids[1]])
        XCTAssertEqual(plugin.webViewController?.instanceId, ids[0])

        _ = try await call(plugin.close, options: ["id": ids[0], "isAnimated": false])
        XCTAssertEqual(plugin.webViewController?.instanceId, ids[2])
        _ = try await call(plugin.close, options: ["id": ids[2]])
        XCTAssertNil(plugin.webViewController)
    }

#if !CAPGO_MAIN_PLUGIN_COMPARE
    @MainActor
    func testHttpsImmediateOpenResolvesWhenNavigationIsPresented() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let result = try await call(plugin.openWebView, options: ["url": "https://preserve-active-a.example.test/"])
        let id = try XCTUnwrap(result["id"] as? String)
        XCTAssertEqual(plugin.webViewController?.instanceId, id)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigation))
    }

    @MainActor
    func testImmediateOpenResolvesForUnreachableHostWithoutWaitingForPageLoad() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let deadline = ContinuousClock.now + .seconds(5)
        let result = try await call(plugin.openWebView, options: ["url": "https://capgo-unreachable.invalid/"])
        XCTAssertLessThan(ContinuousClock.now, deadline)
        let id = try XCTUnwrap(result["id"] as? String)
        XCTAssertEqual(plugin.webViewController?.instanceId, id)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigation))
    }
#endif

    @MainActor
    func testRefusedImmediateOpenPreservesActiveSurvivingBrowser() async throws {
        let harness = try makePluginTestHarness(makePlugin: { FailSecondPresentPlugin() })
        defer { harness.teardown() }
        let plugin = harness.plugin

        let idAResult = try await call(plugin.openWebView, options: ["url": "https://refused-present-survivor-a.example.test/"])
        let idA = try XCTUnwrap(idAResult["id"] as? String)
        XCTAssertEqual(plugin.webViewController?.instanceId, idA)

        do {
            _ = try await call(plugin.openWebView, options: ["url": "https://refused-present-survivor-b.example.test/"])
            XCTFail("Expected second immediate open to reject when presentation is refused")
        } catch {
            XCTAssertTrue(String(describing: error).contains("Failed to present webview"))
        }

        XCTAssertEqual(plugin.webViewController?.instanceId, idA)
        _ = try await call(plugin.close, options: ["id": idA])
    }

    @MainActor
    func testDeferredPresentSkippedAfterSendToBack() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://defer-sendtoback.example.test/",
            "isPresentAfterPageLoad": true,
        ])
        let webViewId = try XCTUnwrap(openResult["id"] as? String)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil

        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        _ = try await call(plugin.sendToBack, options: ["id": webViewId])
        for _ in 0 ..< 3 {
            await drainMainQueue()
        }
        XCTAssertNil(navigation.presentingViewController)
        XCTAssertTrue(try XCTUnwrap(plugin.webViewController).isLayeredBehind)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testHideWithoutIdCapturesTargetBeforeQueuedOpenActivatesSecondBrowser() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin

        let deferredResult = try await call(plugin.openWebView, options: [
            "url": "https://race-hide-a.example.test/",
            "isPresentAfterPageLoad": true,
        ])
        let idA = try XCTUnwrap(deferredResult["id"] as? String)
        let deferredController = try XCTUnwrap(plugin.webViewController)
        let deferredNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        deferredController.capableWebView?.navigationDelegate = nil

        var idB: String?
        let openBSettled = expectation(description: "open B settled")
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://race-hide-b.example.test/",
        ]) { result in
            if case .success(let data) = result {
                idB = data["id"] as? String
            } else {
                XCTFail("Expected second open to resolve")
            }
            openBSettled.fulfill()
        }

        let hideSettled = expectation(description: "hide settled")
        startPluginCall(plugin: plugin, method: plugin.hide, options: [:]) { result in
            if case .failure = result {
                XCTFail("Expected hide without id to resolve")
            }
            hideSettled.fulfill()
        }

        await fulfillment(of: [openBSettled, hideSettled], timeout: 10)
        for _ in 0 ..< 3 {
            await drainMainQueue()
        }

        XCTAssertTrue(deferredController.opensHidden)
        let activeB = try XCTUnwrap(plugin.webViewController)
        XCTAssertEqual(activeB.instanceId, try XCTUnwrap(idB))
        XCTAssertFalse(activeB.opensHidden)
        XCTAssertTrue(plugin.presentView(webViewId: idA, isAnimated: false))
        XCTAssertNil(deferredNavigation.presentingViewController)

        if let idB {
            _ = try await call(plugin.close, options: ["id": idB])
        }
        _ = try await call(plugin.close, options: ["id": idA])
    }

    @MainActor
    func testSendToBackWithoutIdCapturesTargetBeforeQueuedOpenActivatesSecondBrowser() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin

        let deferredResult = try await call(plugin.openWebView, options: [
            "url": "https://race-sendtoback-a.example.test/",
            "isPresentAfterPageLoad": true,
        ])
        let idA = try XCTUnwrap(deferredResult["id"] as? String)
        let deferredController = try XCTUnwrap(plugin.webViewController)
        let deferredNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        deferredController.capableWebView?.navigationDelegate = nil

        var idB: String?
        let openBSettled = expectation(description: "open B settled")
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://race-sendtoback-b.example.test/",
        ]) { result in
            if case .success(let data) = result {
                idB = data["id"] as? String
            } else {
                XCTFail("Expected second open to resolve")
            }
            openBSettled.fulfill()
        }

        let sendToBackSettled = expectation(description: "sendToBack settled")
        startPluginCall(plugin: plugin, method: plugin.sendToBack, options: [:]) { result in
            if case .failure = result {
                XCTFail("Expected sendToBack without id to resolve")
            }
            sendToBackSettled.fulfill()
        }

        await fulfillment(of: [openBSettled, sendToBackSettled], timeout: 10)
        for _ in 0 ..< 3 {
            await drainMainQueue()
        }

        XCTAssertTrue(deferredController.isLayeredBehind)
        let activeB = try XCTUnwrap(plugin.webViewController)
        XCTAssertEqual(activeB.instanceId, try XCTUnwrap(idB))
        XCTAssertFalse(activeB.isLayeredBehind)
        XCTAssertTrue(plugin.presentView(webViewId: idA, isAnimated: false))
        XCTAssertNil(deferredNavigation.presentingViewController)

        if let idB {
            _ = try await call(plugin.close, options: ["id": idB])
        }
        _ = try await call(plugin.close, options: ["id": idA])
    }

#if !CAPGO_MAIN_PLUGIN_COMPARE
    @MainActor
    func testHiddenDeferredOpenRunsPageLoadPreShowScriptWithoutPresenting() throws {
        let plugin = PresentViewCountingPlugin()
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        controller.capBrowserPlugin = plugin
        controller.instanceId = "hidden-preshow"
        controller.isPresentAfterPageLoad = true
        controller.opensHidden = true
        controller.preShowScript = "void 0"
        controller.preShowScriptInjectionTime = "pageLoad"
        controller.initWebview(isInspectable: false)
        controller.didpageInit = false
        guard let webView = controller.capableWebView else {
            XCTFail("Missing managed web view")
            return
        }
        controller.webView(webView, didFinish: nil)
        XCTAssertEqual(plugin.presentViewInvocationCount, 0)
    }
#endif

    @MainActor
    func testImmediateOpenRejectsAndClearsWhenPresentationFails() async throws {
        let harness = try makePluginTestHarness(makePlugin: { ForcedPresentFailurePlugin() })
        defer { harness.teardown() }
        let plugin = harness.plugin
        do {
            _ = try await call(plugin.openWebView, options: [
                "url": "https://immediate-present-fail.example.test/",
            ])
            XCTFail("Expected immediate open to reject when presentation fails")
        } catch {
            XCTAssertTrue(String(describing: error).contains("Failed to present webview"))
        }
        XCTAssertNil(plugin.webViewController)
        XCTAssertNil(plugin.navigationWebViewController)
    }

    @MainActor
    func testQueuedPresentationDoesNotPresentAfterHide() async throws {
        let harness = try makePluginTestHarness(makeHost: { TransitioningBridgeHost() })
        defer { harness.teardown() }
        let plugin = harness.plugin

        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://queued-hide.example.test/",
            "isPresentAfterPageLoad": true,
        ])
        let webViewId = try XCTUnwrap(openResult["id"] as? String)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil

        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        plugin.setHiddenFromJavaScript(true, sourceId: webViewId)
        await drainMainQueue()

        XCTAssertNil(navigation.presentingViewController)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testPresentViewReturnsFalseForUnregisteredExplicitId() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://managed.example.test",
            "isPresentAfterPageLoad": true,
        ])
        let managedId = try XCTUnwrap(openResult["id"] as? String)
        let managedController = try XCTUnwrap(plugin.webViewController)
        managedController.capableWebView?.navigationDelegate = nil
        XCTAssertFalse(plugin.presentView(webViewId: UUID().uuidString, isAnimated: false))
        XCTAssertTrue(plugin.webViewController === managedController)
        _ = try await call(plugin.close, options: ["id": managedId])
    }

#if !CAPGO_MAIN_PLUGIN_COMPARE
    @MainActor
    func testPopupInheritsPresentAfterPageLoadFromParent() {
        let parent = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        parent.isPresentAfterPageLoad = true
        let popup = WKWebViewController()
        let configuration = WKWebViewConfiguration()
        _ = popup.inheritPopupPresentation(
            from: parent,
            request: URLRequest(url: URL(string: "https://popup.example")!),
            configuration: configuration,
            instanceId: "popup-id",
            proxySchemeHandler: nil
        )
        XCTAssertTrue(popup.isPresentAfterPageLoad)
    }
#endif

    @MainActor
    func testHideWithoutIdAppliesWhenFirstOpenCompletesAfterInvoke() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin

        let openSettled = expectation(description: "open settled")
        var openedId: String?
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://idless-hide-first-open.example.test/",
        ]) { result in
            if case .success(let data) = result {
                openedId = data["id"] as? String
            } else {
                XCTFail("Expected first open to resolve")
            }
            openSettled.fulfill()
        }

        let hideSettled = expectation(description: "hide settled")
        startPluginCall(plugin: plugin, method: plugin.hide, options: [:]) { result in
            if case .failure = result {
                XCTFail("Expected id-less hide to resolve after first open finishes registering")
            }
            hideSettled.fulfill()
        }

        await fulfillment(of: [openSettled, hideSettled], timeout: 10)
        let webViewId = try XCTUnwrap(openedId)
        XCTAssertTrue(try XCTUnwrap(plugin.webViewController).opensHidden)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testStalePresentationCallbackAfterCloseDoesNotStealActiveWebView() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin

        let openAResult = try await call(plugin.openWebView, options: [
            "url": "https://stale-callback-a.example.test/",
        ])
        let idA = try XCTUnwrap(openAResult["id"] as? String)

        let openBSettled = expectation(description: "open B settled")
        var idB: String?
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://stale-callback-b.example.test/",
        ]) { result in
            if case .success(let data) = result {
                idB = data["id"] as? String
            }
            openBSettled.fulfill()
        }
        await drainMainQueue()
        let closingId = try XCTUnwrap(idB ?? plugin.webViewController?.instanceId)
        _ = try await call(plugin.close, options: ["id": closingId])
        await fulfillment(of: [openBSettled], timeout: 10)
        for _ in 0 ..< 5 {
            await drainMainQueue()
        }

        _ = try await call(plugin.show, options: ["id": idA])
        XCTAssertEqual(plugin.webViewController?.instanceId, idA)
        _ = try await call(plugin.close, options: ["id": idA])
    }

    @MainActor
    func testCloseDuringHiddenOpenUnregistersBeforePresentCompletes() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let opened = expectation(description: "open settled")
        startPluginCall(plugin: plugin, method: plugin.openWebView, options: [
            "url": "https://close-before-present-notify.example.test/",
            "hidden": true,
        ]) { _ in
            opened.fulfill()
        }
        startPluginCall(plugin: plugin, method: plugin.close, options: [:]) { _ in }
        await fulfillment(of: [opened], timeout: 10)
        for _ in 0 ..< 3 {
            await drainMainQueue()
        }
        XCTAssertNil(plugin.webViewController)
    }

    @MainActor
    func testHiddenImmediateOpenRemainsRegisteredForShow() async throws {
        let harness = try makePluginTestHarness()
        defer { harness.teardown() }
        let plugin = harness.plugin
        let openResult = try await call(plugin.openWebView, options: [
            "url": "https://hidden-register-show.example.test/",
            "hidden": true,
        ])
        let webViewId = try XCTUnwrap(openResult["id"] as? String)
        XCTAssertEqual(plugin.webViewController?.instanceId, webViewId)
        _ = try await call(plugin.show, options: ["id": webViewId])
        XCTAssertEqual(plugin.webViewController?.instanceId, webViewId)
        XCTAssertFalse(try XCTUnwrap(plugin.webViewController).opensHidden)
        _ = try await call(plugin.close, options: ["id": webViewId])
    }

    @MainActor
    func testPresentationEnvironmentVisibleFrontmostChecksAllGuards() throws {
        let controller = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let navigation = BrowserNavigationController(rootViewController: controller)
        navigation.loadViewIfNeeded()
        controller.loadViewIfNeeded()
        let webView = try XCTUnwrap(controller.capableWebView)
        defer { controller.cleanupWebView() }

        var isPresented = true
        var navHasChild = false
        var controllerHasChild = false
        var isInWindow = true
        let environment = BrowserPresentationEnvironment(
            isPresented: { _ in isPresented },
            hasPresentedChild: { $0 === navigation ? navHasChild : controllerHasChild },
            isInWindow: { _ in isInWindow }
        )

        XCTAssertTrue(environment.isVisibleFrontmost(controller: controller, navigation: navigation))

        isPresented = false
        XCTAssertFalse(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
        isPresented = true

        navHasChild = true
        XCTAssertFalse(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
        navHasChild = false

        controllerHasChild = true
        XCTAssertFalse(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
        controllerHasChild = false

        isInWindow = false
        XCTAssertFalse(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
        isInWindow = true

        webView.removeFromSuperview()
        XCTAssertFalse(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
        controller.view.addSubview(webView)
        XCTAssertTrue(environment.isVisibleFrontmost(controller: controller, navigation: navigation))
    }

    @MainActor
    func testSetFullscreenRejectsInactiveAppAndEntersWhenActiveAndFrontmost() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: directory) }

        let host = BridgeHost()
        host.contentDirectory = directory
        let presentationHost = TestPresentationHost(root: host, useWindow: false)
        let plugin = CapgoInAppBrowserPlugin()
        presentationHost.attach(to: plugin)
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)

        let result = try await call(plugin.openWebView, options: [
            "url": "https://active.example.test", "isPresentAfterPageLoad": true
        ])
        let controller = try XCTUnwrap(plugin.webViewController)
        controller.capableWebView?.navigationDelegate = nil
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        let webViewId = try XCTUnwrap(result["id"] as? String)
        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        await fulfillment(of: [XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            presentationHost.isPresented(navigation)
        }, object: nil)], timeout: 5)

        controller.browserFullscreen.isApplicationActive = { false }
        do {
            _ = try await call(plugin.setFullscreen, options: ["enabled": true])
            XCTFail("Expected setFullscreen to reject while application is inactive")
        } catch {
            XCTAssertFalse(controller.isBrowserFullscreen)
        }

        controller.browserFullscreen.isApplicationActive = { true }
        _ = try await call(plugin.setFullscreen, options: ["enabled": true])
        XCTAssertTrue(controller.isBrowserFullscreen)

        _ = try await call(plugin.close, options: ["id": webViewId])
        presentationHost.tearDown()
    }
}
