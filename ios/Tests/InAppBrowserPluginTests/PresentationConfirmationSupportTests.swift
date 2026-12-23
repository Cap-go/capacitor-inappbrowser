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

        host.present(navigationController, animated: false)
        await drainMainQueuePass()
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
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, _, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        host.present(navigation, animated: false)
        await drainMainQueuePass()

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

        host.present(navigation, animated: false)
        await drainMainQueuePass()
        if webView.view.window == nil {
            navigation.view.frame = window.bounds
            window.addSubview(navigation.view)
            await drainMainQueuePass()
        }
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigation))
        XCTAssertNotNil(webView.view.window, "Navigation UI should be in the host window for layout")
        navigation.view.setNeedsLayout()
        navigation.view.layoutIfNeeded()
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))

        window.isHidden = true
    }

    @MainActor
    func testViewDidAppearResolvesDeferredOpenWhenNavigationIsPresented() async throws {
        let (window, host, plugin) = makeHostedNavigationFixture()
        var resolveCount = 0
        let (webViewId, webView, navigation, _) = makeDeferredOpenFixture(plugin: plugin) {
            resolveCount += 1
        }

        host.present(navigation, animated: false)
        await drainMainQueuePass()
        webView.viewDidAppear(false)
        await drainMainQueuePass()

        XCTAssertEqual(resolveCount, 1)
        XCTAssertFalse(plugin.hasDeferredOpenCallForTesting(webViewId: webViewId))
        XCTAssertEqual(webViewId, webView.instanceId)

        window.isHidden = true
    }
}