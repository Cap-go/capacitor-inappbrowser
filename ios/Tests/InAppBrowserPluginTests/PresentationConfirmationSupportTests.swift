import Capacitor
import UIKit
import XCTest
@testable import InappbrowserPlugin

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
    private func skipUnlessInteractiveHostApplication() throws {
        let windowScenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard windowScenes.contains(where: { scene in
            scene.activationState == .foregroundActive || scene.activationState == .foregroundInactive
        }) else {
            throw XCTSkip("Skipped: no foreground UIWindowScene (UIApplication is not in an active simulator host)")
        }
        guard windowScenes.flatMap(\.windows).contains(where: \.isKeyWindow) else {
            throw XCTSkip("Skipped: UIApplication has no key window (modal presentation and WebKit need a hosted window)")
        }
    }

    @MainActor
    private func presentModally(
        _ presented: UIViewController,
        from host: UIViewController,
        animated: Bool = false
    ) async {
        let presentCompleted = expectation(description: "present completion")
        host.present(presented, animated: animated) {
            presentCompleted.fulfill()
        }
        await fulfillment(of: [presentCompleted], timeout: 5)
        await drainMainQueuePass()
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
        guard let call = CAPPluginCall(
            callbackId: "deferred-open-test",
            methodName: "openWebView",
            options: [:],
            success: { _, _ in
                resolveCount()
            },
            error: { error in
                XCTFail("Unexpected reject: \(error?.message ?? "unknown")")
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
        return (webViewId, webView, navigation, call)
    }

    @MainActor
    func testIsNavigationControllerPresentedWhenPresentingViewControllerSet() async throws {
        try skipUnlessInteractiveHostApplication()
        let plugin = CapgoInAppBrowserPlugin()
        let host = UIViewController()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        window.rootViewController = host
        window.makeKeyAndVisible()
        host.loadViewIfNeeded()

        let navigationController = UINavigationController(rootViewController: UIViewController())
        XCTAssertFalse(plugin.isNavigationControllerPresented(navigationController))

        await presentModally(navigationController, from: host)
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigationController))

        window.isHidden = true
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
        try skipUnlessInteractiveHostApplication()
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, _, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        await presentModally(navigation, from: host)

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
        try skipUnlessInteractiveHostApplication()
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, webView, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        navigation.loadViewIfNeeded()
        webView.loadViewIfNeeded()
        await presentModally(navigation, from: host)
        XCTAssertNotNil(webView.view.window, "Presented web view should join the host window")
        webView.view.setNeedsLayout()
        webView.view.layoutIfNeeded()
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        window.isHidden = true
    }

    @MainActor
    func testViewDidAppearResolvesDeferredOpenWhenNavigationIsPresented() async throws {
        try skipUnlessInteractiveHostApplication()
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, webView, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        await presentModally(navigation, from: host)
        webView.viewDidAppear(false)
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))
        XCTAssertEqual(webViewId, webView.instanceId)

        window.isHidden = true
    }
}