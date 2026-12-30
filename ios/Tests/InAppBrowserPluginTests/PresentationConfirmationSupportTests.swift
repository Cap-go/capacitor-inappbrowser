import Capacitor
import UIKit
import XCTest
@testable import InappbrowserPlugin

/// Exercises `isNavigationControllerPresented` without modal `present` (SPM test bundle has no host app).
private final class NavigationControllerWithFakePresenter: UINavigationController {
    weak var fakePresentingViewController: UIViewController?
    override var presentingViewController: UIViewController? {
        fakePresentingViewController ?? super.presentingViewController
    }
}

/// Captures close events without a JavaScript bridge.
private final class EventRecordingPlugin: CapgoInAppBrowserPlugin {
    private(set) var closeEvents: [[String: Any]] = []

    override func notifyListeners(_ eventName: String, data: [String: Any]?) {
        if eventName == "closeEvent" {
            closeEvents.append(data ?? [:])
        }
    }
}

/// Keeps transition blocks until the test finishes the transition.
private final class ScriptedTransitionCoordinator: NSObject, UIViewControllerTransitionCoordinator {
    private var completions: [(UIViewControllerTransitionCoordinatorContext) -> Void] = []

    let isAnimated = true
    let presentationStyle: UIModalPresentationStyle = .overFullScreen
    let initiallyInteractive = false
    let isInterruptible = false
    let isInteractive = false
    let isCancelled = false
    let transitionDuration: TimeInterval = 0.3
    let percentComplete: CGFloat = 0
    let completionVelocity: CGFloat = 1
    let completionCurve: UIView.AnimationCurve = .easeInOut
    let containerView = UIView()
    let targetTransform: CGAffineTransform = .identity

    func viewController(forKey key: UITransitionContextViewControllerKey) -> UIViewController? { nil }
    func view(forKey key: UITransitionContextViewKey) -> UIView? { nil }

    func animate(
        alongsideTransition animation: ((UIViewControllerTransitionCoordinatorContext) -> Void)?,
        completion: ((UIViewControllerTransitionCoordinatorContext) -> Void)? = nil
    ) -> Bool {
        if let completion {
            completions.append(completion)
        }
        return true
    }

    func animateAlongsideTransition(
        in view: UIView?,
        animation: ((UIViewControllerTransitionCoordinatorContext) -> Void)?,
        completion: ((UIViewControllerTransitionCoordinatorContext) -> Void)? = nil
    ) -> Bool {
        animate(alongsideTransition: animation, completion: completion)
    }

    func notifyWhenInteractionEnds(_ handler: @escaping (UIViewControllerTransitionCoordinatorContext) -> Void) {}
    func notifyWhenInteractionChanges(_ handler: @escaping (UIViewControllerTransitionCoordinatorContext) -> Void) {}

    func finish() {
        let pending = completions
        completions = []
        pending.forEach { $0(self) }
    }
}

/// Lets a test decide when a presentation starts, transitions and completes.
private final class ScriptedNavigationController: UINavigationController {
    weak var scriptedPresenter: UIViewController?
    var scriptedPresented: UIViewController?
    var scriptedTransition: ScriptedTransitionCoordinator?
    private(set) var presentAttempts: [UIViewController] = []
    private(set) var dismissCount = 0

    override var presentingViewController: UIViewController? { scriptedPresenter }
    override var presentedViewController: UIViewController? { scriptedPresented }
    override var isBeingPresented: Bool { scriptedTransition != nil }
    override var isBeingDismissed: Bool { false }
    override var transitionCoordinator: UIViewControllerTransitionCoordinator? { scriptedTransition }

    override func present(_ controller: UIViewController, animated: Bool, completion: (() -> Void)? = nil) {
        presentAttempts.append(controller)
    }

    override func dismiss(animated: Bool, completion: (() -> Void)? = nil) {
        dismissCount += 1
        scriptedPresenter = nil
        completion?()
    }

    func finishTransition() {
        let transition = scriptedTransition
        scriptedTransition = nil
        transition?.finish()
    }
}

private class TestBridgeHost: CAPBridgeViewController {
    var contentDirectory = FileManager.default.temporaryDirectory

    override func instanceDescriptor() -> InstanceDescriptor {
        let descriptor = InstanceDescriptor()
        descriptor.appLocation = contentDirectory
        return descriptor
    }
}

/// Holds submitted presentations so a test can complete them late.
private final class ScriptedBridgeHost: TestBridgeHost {
    var scriptedPresented: UIViewController?
    private(set) var submitted: [(controller: UIViewController, completion: (() -> Void)?)] = []

    override var presentedViewController: UIViewController? { scriptedPresented }

    override func present(_ controller: UIViewController, animated: Bool, completion: (() -> Void)? = nil) {
        submitted.append((controller, completion))
    }

    func completeSubmittedPresentation() {
        let presentation = submitted.removeFirst()
        (presentation.controller as? ScriptedNavigationController)?.scriptedPresenter = self
        scriptedPresented = presentation.controller
        presentation.completion?()
    }
}

final class PresentationConfirmationSupportTests: XCTestCase {
    @MainActor
    private func drainMainQueuePass() async {
        let drained = expectation(description: "main queue drained")
        DispatchQueue.main.async {
            drained.fulfill()
        }
        await fulfillment(of: [drained], timeout: 2)
    }

    @MainActor
    private func attachNavigationToHostWindow(
        _ navigation: UINavigationController,
        host: UIViewController
    ) {
        navigation.loadViewIfNeeded()
        if let rootWebView = navigation.viewControllers.first as? WKWebViewController {
            rootWebView.loadViewIfNeeded()
        }
        navigation.view.frame = host.view.bounds
        host.addChild(navigation)
        host.view.addSubview(navigation.view)
        navigation.didMove(toParent: host)
        host.view.setNeedsLayout()
        host.view.layoutIfNeeded()
    }

    /// Breaks the plugin and WebView retain cycle so no browser outlives its test.
    @MainActor
    private func retire(_ webView: WKWebViewController, navigation: UINavigationController, in plugin: CapgoInAppBrowserPlugin) {
        if navigation.presentingViewController != nil {
            navigation.dismiss(animated: false)
        }
        if navigation.parent != nil {
            navigation.willMove(toParent: nil)
            navigation.viewIfLoaded?.removeFromSuperview()
            navigation.removeFromParent()
        }
        webView.cleanupWebView()
        plugin.handleWebViewDidClose(id: webView.instanceId, url: "")
        webView.capBrowserPlugin = nil
    }

    @MainActor
    private func makeHostedNavigationFixture() -> (window: UIWindow, host: UIViewController, plugin: CapgoInAppBrowserPlugin) {
        let plugin = CapgoInAppBrowserPlugin()
        let host = UIViewController()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        window.rootViewController = host
        window.makeKeyAndVisible()
        host.loadViewIfNeeded()
        addTeardownBlock { @MainActor in
            window.isHidden = true
            window.rootViewController = nil
        }
        return (window, host, plugin)
    }

    @MainActor
    private func makeDeferredOpenFixture(
        plugin: CapgoInAppBrowserPlugin,
        resolveCount: @escaping () -> Void
    ) -> (webViewId: String, webView: WKWebViewController, navigation: UINavigationController, call: CAPPluginCall) {
        let webView = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        let webViewId = UUID().uuidString
        webView.instanceId = webViewId
        webView.capBrowserPlugin = plugin
        let navigation = UINavigationController(rootViewController: webView)
        var isRetiring = false
        guard let call = CAPPluginCall(
            callbackId: "deferred-open-test",
            methodName: "openWebView",
            options: [:],
            success: { _, _ in
                resolveCount()
            },
            error: { error in
                // Retiring a browser whose open is still pending rejects that open.
                if !isRetiring {
                    XCTFail("Unexpected reject: \(error?.message ?? "unknown")")
                }
            }
        ) else {
            XCTFail("CAPPluginCall init failed")
            fatalError()
        }
        plugin.installDeferredOpenCallForTesting(
            webViewId: webViewId,
            webView: webView,
            navigationController: navigation,
            call: call
        )
        addTeardownBlock { @MainActor in
            isRetiring = true
            self.retire(webView, navigation: navigation, in: plugin)
        }
        return (webViewId, webView, navigation, call)
    }

    @MainActor
    func testIsNavigationControllerPresentedWhenPresentingViewControllerSet() throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = UIViewController()
        let navigationController = NavigationControllerWithFakePresenter(rootViewController: UIViewController())
        XCTAssertFalse(plugin.isNavigationControllerPresented(navigationController))

        navigationController.fakePresentingViewController = host
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigationController))
    }

    @MainActor
    func testIsNavigationControllerPresentedWhenViewHasWindow() throws {
        let plugin = CapgoInAppBrowserPlugin()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        let navigationController = UINavigationController(rootViewController: UIViewController())
        navigationController.view.frame = window.bounds
        window.addSubview(navigationController.view)
        window.makeKeyAndVisible()

        XCTAssertTrue(plugin.isNavigationControllerPresented(navigationController))

        window.isHidden = true
    }

    @MainActor
    func testResolvePendingOpenWebViewPresentationIfNeededResolvesOnceWhenPresented() async throws {
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, _, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        attachNavigationToHostWindow(navigation, host: host)
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigation))

        plugin.resolvePendingOpenWebViewPresentationIfNeeded(webViewId: webViewId)
        await drainMainQueuePass()
        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        plugin.resolvePendingOpenWebViewPresentationIfNeeded(webViewId: webViewId)
        await drainMainQueuePass()
        XCTAssertEqual(resolveCount, 1)

        window.isHidden = true
    }

    @MainActor
    func testResolvePendingOpenWebViewPresentationIfNeededLeavesPendingWhenNotPresented() async throws {
        let (window, _, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, _, _, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        plugin.resolvePendingOpenWebViewPresentationIfNeeded(webViewId: webViewId)
        await drainMainQueuePass()
        XCTAssertEqual(resolveCount, 0)
        XCTAssertTrue(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        window.isHidden = true
    }

    @MainActor
    func testViewDidLayoutSubviewsResolvesDeferredOpenWhenNavigationIsPresented() async throws {
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, webView, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        attachNavigationToHostWindow(navigation, host: host)
        XCTAssertNotNil(webView.view.window, "Web view should be in the host window for layout-driven resolve")
        webView.view.setNeedsLayout()
        webView.view.layoutIfNeeded()
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        window.isHidden = true
    }

    @MainActor
    func testAnimatedModalPresentResolvesDeferredOpenBeforePresentationBackupTimeout() async throws {
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, _, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        navigation.loadViewIfNeeded()
        host.present(navigation, animated: true)
        let deadline = ContinuousClock.now + .seconds(2)
        while resolveCount == 0, ContinuousClock.now < deadline {
            await drainMainQueuePass()
            try await Task.sleep(nanoseconds: 20_000_000)
        }

        XCTAssertEqual(resolveCount, 1, "Deferred open should resolve from presentation, not the 10s backup timer")
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        navigation.dismiss(animated: false)
        await drainMainQueuePass()
        window.isHidden = true
    }

    @MainActor
    func testViewDidAppearResolvesDeferredOpenWhenNavigationIsPresented() async throws {
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, webView, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        attachNavigationToHostWindow(navigation, host: host)
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigation))
        webView.viewDidAppear(false)
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))
        XCTAssertEqual(webViewId, webView.instanceId)

        window.isHidden = true
    }

    @MainActor
    func testRetiredFixtureReleasesItsBrowser() async throws {
        weak var releasedWebView: WKWebViewController?
        weak var releasedPlugin: CapgoInAppBrowserPlugin?
        try autoreleasepool {
            let plugin = CapgoInAppBrowserPlugin()
            let webView = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
            webView.instanceId = "released"
            webView.capBrowserPlugin = plugin
            let navigation = UINavigationController(rootViewController: webView)
            plugin.installDeferredOpenCallForTesting(
                webViewId: "released",
                webView: webView,
                navigationController: navigation,
                call: try makeCall()
            )
            releasedWebView = webView
            releasedPlugin = plugin
            retire(webView, navigation: navigation, in: plugin)
        }
        await drainMainQueuePass()
        await drainMainQueuePass()
        XCTAssertNil(releasedWebView)
        XCTAssertNil(releasedPlugin)
    }

    // MARK: - Presentation ownership

    @MainActor
    private func attachBridge(_ host: TestBridgeHost, to plugin: CapgoInAppBrowserPlugin) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        host.contentDirectory = directory
        host.loadViewIfNeeded()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)
    }

    private func makeCall(
        _ options: [String: Any] = [:],
        settled: @escaping (Result<[String: Any], Error>) -> Void = { _ in }
    ) throws -> CAPPluginCall {
        try XCTUnwrap(CAPPluginCall(
            callbackId: UUID().uuidString,
            methodName: "test",
            options: options,
            success: { result, _ in settled(.success(result?.data ?? [:])) },
            error: { error in
                settled(.failure(NSError(
                    domain: "PresentationTests",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]
                )))
            }
        ))
    }

    @MainActor
    private func openScripted(
        _ id: String,
        in plugin: CapgoInAppBrowserPlugin,
        presentedBy presenter: UIViewController? = nil,
        settled: @escaping (Result<[String: Any], Error>) -> Void = { _ in }
    ) throws -> ScriptedNavigationController {
        let webView = WKWebViewController(source: .remote(URL(string: "https://example.com")!))
        webView.instanceId = id
        webView.capBrowserPlugin = plugin
        let navigation = ScriptedNavigationController(rootViewController: webView)
        navigation.scriptedPresenter = presenter
        plugin.installDeferredOpenCallForTesting(
            webViewId: id,
            webView: webView,
            navigationController: navigation,
            call: try makeCall(settled: settled)
        )
        addTeardownBlock { @MainActor in self.retire(webView, navigation: navigation, in: plugin) }
        return navigation
    }

    @MainActor
    private func perform(_ method: (CAPPluginCall) -> Void, _ options: [String: Any]) async throws {
        let done = expectation(description: "plugin call settled")
        var failure: Error?
        method(try makeCall(options) { result in
            if case .failure(let error) = result {
                failure = error
            }
            done.fulfill()
        })
        await fulfillment(of: [done], timeout: 5)
        if let failure {
            throw failure
        }
    }

    @MainActor
    func testPresentationCompletingAfterOpenDeadlineIsDismissed() async throws {
        let plugin = EventRecordingPlugin()
        let host = ScriptedBridgeHost()
        try attachBridge(host, to: plugin)
        let rejected = expectation(description: "open rejected at the presentation deadline")
        let navigation = try openScripted("late", in: plugin) { result in
            if case .failure = result {
                rejected.fulfill()
            }
        }
        XCTAssertTrue(plugin.presentView(webViewId: "late", isAnimated: true))
        await fulfillment(of: [rejected], timeout: 12)
        XCTAssertNil(plugin.webViewController)

        host.completeSubmittedPresentation()
        await drainMainQueuePass()
        XCTAssertEqual(navigation.dismissCount, 1, "A browser the plugin no longer owns must not stay on screen")
        XCTAssertNil(plugin.webViewController)
        XCTAssertTrue(plugin.closeEvents.isEmpty)
    }

    @MainActor
    func testPresentationCompletingAfterCloseIsDismissed() async throws {
        let plugin = EventRecordingPlugin()
        let host = ScriptedBridgeHost()
        try attachBridge(host, to: plugin)
        let navigation = try openScripted("closed", in: plugin)
        XCTAssertTrue(plugin.presentView(webViewId: "closed", isAnimated: true))
        await drainMainQueuePass()
        XCTAssertEqual(host.submitted.count, 1)
        try await perform(plugin.close, ["id": "closed"])
        XCTAssertEqual(navigation.dismissCount, 0)

        host.completeSubmittedPresentation()
        await drainMainQueuePass()
        XCTAssertEqual(navigation.dismissCount, 1)
        XCTAssertEqual(plugin.closeEvents.count, 1)
    }

    @MainActor
    func testNativeCloseOfUnregisteredBrowserLeavesCurrentBrowserAlone() throws {
        let plugin = EventRecordingPlugin()
        let presenter = UIViewController()
        _ = try openScripted("current", in: plugin, presentedBy: presenter)

        plugin.handleWebViewDidClose(id: "retired", url: "https://retired.example.test/")
        XCTAssertEqual(plugin.webViewController?.instanceId, "current")
        XCTAssertTrue(plugin.closeEvents.isEmpty, "An unknown id must not emit an unscoped closeEvent")
    }

    @MainActor
    func testRefusedOpenRestoresThePreviouslySelectedBrowser() async throws {
        // Without a bridge there is no presenter, so presentation is refused.
        let plugin = CapgoInAppBrowserPlugin()
        let presenter = UIViewController()
        _ = try openScripted("A", in: plugin, presentedBy: presenter)
        _ = try openScripted("B", in: plugin, presentedBy: presenter)
        try await perform(plugin.bringToFront, ["id": "A"])
        XCTAssertEqual(plugin.webViewController?.instanceId, "A")

        let rejected = expectation(description: "open C rejected")
        _ = try openScripted("C", in: plugin) { result in
            if case .failure = result {
                rejected.fulfill()
            }
        }
        plugin.presentView(webViewId: "C", isAnimated: false)
        await fulfillment(of: [rejected], timeout: 5)
        XCTAssertEqual(plugin.webViewController?.instanceId, "A")
    }

    @MainActor
    func testClosingInactiveBrowserKeepsSelectionThatDiffersFromRegistrationOrder() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let presenter = UIViewController()
        for id in ["A", "B", "C"] {
            _ = try openScripted(id, in: plugin, presentedBy: presenter)
        }
        try await perform(plugin.bringToFront, ["id": "A"])
        try await perform(plugin.close, ["id": "B"])
        XCTAssertEqual(plugin.webViewController?.instanceId, "A")
        try await perform(plugin.close, ["id": "A"])
        XCTAssertEqual(plugin.webViewController?.instanceId, "C")
    }

    @MainActor
    func testOpenDuringAnotherPresentationWaitsForTheTransition() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = ScriptedBridgeHost()
        try attachBridge(host, to: plugin)
        let first = try openScripted("first", in: plugin, presentedBy: host)
        first.scriptedTransition = ScriptedTransitionCoordinator()
        host.scriptedPresented = first

        let second = try openScripted("second", in: plugin)
        XCTAssertTrue(plugin.presentView(webViewId: "second", isAnimated: true))
        await drainMainQueuePass()
        await drainMainQueuePass()
        XCTAssertTrue(first.presentAttempts.isEmpty, "UIKit refuses a presentation from a controller in transition")

        first.finishTransition()
        await drainMainQueuePass()
        await drainMainQueuePass()
        XCTAssertEqual(first.presentAttempts, [second])
    }

    @MainActor
    func testSendToBackDuringPresentationReparentsAfterTheTransition() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = ScriptedBridgeHost()
        try attachBridge(host, to: plugin)
        let navigation = try openScripted("layered", in: plugin, presentedBy: host)
        navigation.scriptedTransition = ScriptedTransitionCoordinator()
        host.scriptedPresented = navigation
        await drainMainQueuePass()

        let settled = expectation(description: "sendToBack settled")
        var isSettled = false
        plugin.sendToBack(try makeCall(["id": "layered"]) { result in
            if case .failure(let error) = result {
                XCTFail("Unexpected reject: \(error)")
            }
            isSettled = true
            settled.fulfill()
        })
        await drainMainQueuePass()
        await drainMainQueuePass()
        XCTAssertFalse(isSettled)
        XCTAssertEqual(navigation.dismissCount, 0)
        XCTAssertNil(navigation.viewIfLoaded?.superview)

        navigation.finishTransition()
        await fulfillment(of: [settled], timeout: 5)
        XCTAssertEqual(navigation.dismissCount, 1)
        XCTAssertTrue(navigation.view.superview === host.bridge?.webView)
    }

    @MainActor
    func testSendToBackSettlesWhenTheTransitionNeverFinishes() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = ScriptedBridgeHost()
        try attachBridge(host, to: plugin)
        let navigation = try openScripted("stalled", in: plugin, presentedBy: host)
        navigation.scriptedTransition = ScriptedTransitionCoordinator()
        host.scriptedPresented = navigation

        let settled = expectation(description: "sendToBack settled at the presentation deadline")
        plugin.sendToBack(try makeCall(["id": "stalled"]) { result in
            if case .failure(let error) = result {
                XCTFail("Unexpected reject: \(error)")
            }
            settled.fulfill()
        })
        await fulfillment(of: [settled], timeout: 12)
        XCTAssertEqual(navigation.dismissCount, 1)
        XCTAssertTrue(navigation.view.superview === host.bridge?.webView)
    }

    @MainActor
    func testRevealReplacedByALaterCallResolves() async throws {
        typealias Method = (CAPPluginCall) -> Void
        let (window, _, plugin) = try await makeWindowedBridgeFixture()
        let steps: [(name: String, reveal: Method, replace: Method)] = [
            ("show then hide", plugin.show, plugin.hide),
            ("bringToFront then hide", plugin.bringToFront, plugin.hide),
            ("bringToFront then sendToBack", plugin.bringToFront, plugin.sendToBack)
        ]
        for (name, reveal, replace) in steps {
            let navigation = try openScripted(name, in: plugin)
            let settled = expectation(description: name)
            settled.expectedFulfillmentCount = 2
            let call = {
                try self.makeCall(["id": name]) { result in
                    if case .failure(let error) = result {
                        XCTFail("\(name) rejected: \(error.localizedDescription)")
                    }
                    settled.fulfill()
                }
            }
            reveal(try call())
            replace(try call())
            await fulfillment(of: [settled], timeout: 5)
            XCTAssertNil(navigation.presentingViewController)
        }
        window.isHidden = true
    }

    // MARK: - UIKit transitions

    @MainActor
    private func connectedWindowScene() async throws -> UIWindowScene {
        func current() -> UIWindowScene? {
            UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        }
        if let scene = current() {
            return scene
        }
        // The host app may still be connecting its scene when the first test starts.
        let connected = expectation(forNotification: UIScene.willConnectNotification, object: nil)
        await fulfillment(of: [connected], timeout: 5)
        return try XCTUnwrap(current(), "UIKit transitions need a window scene; run these tests inside PresentationTestHost")
    }

    @MainActor
    private func makeWindowedBridgeFixture() async throws -> (window: UIWindow, host: TestBridgeHost, plugin: CapgoInAppBrowserPlugin) {
        let scene = try await connectedWindowScene()
        let plugin = CapgoInAppBrowserPlugin()
        let host = TestBridgeHost()
        let window = UIWindow(windowScene: scene)
        try attachBridge(host, to: plugin)
        window.rootViewController = host
        window.makeKeyAndVisible()
        return (window, host, plugin)
    }

    @MainActor
    private func open(_ url: String, in plugin: CapgoInAppBrowserPlugin) throws -> (XCTestExpectation, () -> String?) {
        let settled = expectation(description: "open \(url)")
        var id: String?
        plugin.openWebView(try makeCall(["url": url]) { result in
            switch result {
            case .success(let data): id = data["id"] as? String
            case .failure(let error): XCTFail("Unexpected reject for \(url): \(error)")
            }
            settled.fulfill()
        })
        return (settled, { id })
    }

    @MainActor
    func testSequentialAnimatedOpensBothReachTheScreen() async throws {
        let (window, _, plugin) = try await makeWindowedBridgeFixture()
        let (firstSettled, firstId) = try open("https://overlap-a.example.test/", in: plugin)
        await fulfillment(of: [firstSettled], timeout: 12)
        let first = try XCTUnwrap(plugin.navigationWebViewController)
        let (secondSettled, secondId) = try open("https://overlap-b.example.test/", in: plugin)
        await fulfillment(of: [secondSettled], timeout: 12)
        let second = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertFalse(first === second)
        XCTAssertNotNil(second.presentingViewController)

        try await perform(plugin.close, ["id": try XCTUnwrap(secondId()), "isAnimated": false])
        try await perform(plugin.close, ["id": try XCTUnwrap(firstId()), "isAnimated": false])
        window.isHidden = true
    }

    @MainActor
    func testSendToBackDuringAnimatedOpenKeepsBrowserAttached() async throws {
        let (window, host, plugin) = try await makeWindowedBridgeFixture()
        let (settled, id) = try open("https://send-back-transition.example.test/", in: plugin)
        await fulfillment(of: [settled], timeout: 12)
        let webViewId = try XCTUnwrap(id())
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        try await perform(plugin.sendToBack, ["id": webViewId])

        let detached = expectation(for: NSPredicate { _, _ in
            navigation.presentingViewController == nil && host.presentedViewController == nil
        }, evaluatedWith: nil)
        await fulfillment(of: [detached], timeout: 5)
        XCTAssertTrue(navigation.view.superview === host.bridge?.webView)

        try await perform(plugin.bringToFront, ["id": webViewId])
        XCTAssertNotNil(navigation.presentingViewController)
        try await perform(plugin.close, ["id": webViewId, "isAnimated": false])
        window.isHidden = true
    }
}
