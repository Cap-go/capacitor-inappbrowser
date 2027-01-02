import Capacitor
import UIKit
import WebKit
import XCTest
@testable import InappbrowserPlugin

final class StackedWebViewPresentationTests: XCTestCase {
    @MainActor
    func testSecondOpenWebViewStacksOnFirstAndBothCloseCleanly() async throws {
        try await withHostedPlugin { plugin, _, _, _ in
            let stack = try await openPresentedStackedPair(
                plugin: plugin,
                lowerURL: "https://first.example.test/",
                upperURL: "https://second.example.test/"
            )
            XCTAssertNotEqual(stack.lowerId, stack.upperId)
            XCTAssertTrue(stack.upperNavigation.presentingViewController === stack.lowerNavigation)

            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": stack.upperId, "isAnimated": false])
            await waitUntilPluginCondition { stack.upperNavigation.presentingViewController == nil }
            XCTAssertEqual(plugin.navigationWebViewController, stack.lowerNavigation)

            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": stack.lowerId, "isAnimated": false])
            await waitUntilPluginCondition { stack.lowerNavigation.presentingViewController == nil }
            XCTAssertNil(plugin.navigationWebViewController)
        }
    }

    @MainActor
    func testClosingLowerStackedWebViewUnregistersUpperOnes() async throws {
        try await withHostedPlugin { plugin, _, _, _ in
            let stack = try await openPresentedStackedPair(
                plugin: plugin,
                lowerURL: "https://lower.example.test/",
                upperURL: "https://upper.example.test/"
            )
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": stack.lowerId, "isAnimated": false])
            XCTAssertNil(plugin.navigationWebViewController)
            await assertCloseRejectsNotInitialized(
                plugin: plugin,
                id: stack.upperId,
                failMessage: "Upper webview should already be closed with the lower one"
            )
        }
    }

    @MainActor
    func testOpenDuringNativeCloseOfLowerWebViewPresentsAfterDismissal() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let stack = try await openPresentedStackedPair(
                plugin: plugin,
                lowerURL: "https://lower.example.test/",
                upperURL: "https://upper.example.test/"
            )
            let lowerController = try XCTUnwrap(stack.lowerNavigation.viewControllers.first as? WKWebViewController)

            lowerController.webViewDidClose(try XCTUnwrap(lowerController.capableWebView))
            XCTAssertNotNil(stack.lowerNavigation.presentingViewController, "The animated dismissal should still be running")
            try await assertOpenReplacesDismissedStack(plugin: plugin, host: host, dismissed: [stack.lowerNavigation, stack.upperNavigation])
        }
    }

    @MainActor
    func testOpenDuringAnimatedPluginCloseOfLowerWebViewPresentsAfterDismissal() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let stack = try await openPresentedStackedPair(
                plugin: plugin,
                lowerURL: "https://lower.example.test/",
                upperURL: "https://upper.example.test/"
            )
            let closed = expectation(description: "close resolves")
            let closeCall = try XCTUnwrap(CAPPluginCall(
                callbackId: UUID().uuidString,
                methodName: "close",
                options: ["id": stack.lowerId, "isAnimated": true],
                success: { _, _ in closed.fulfill() },
                error: { error in XCTFail(error?.message ?? "close failed") }
            ))

            plugin.close(closeCall)
            try await assertOpenReplacesDismissedStack(plugin: plugin, host: host, dismissed: [stack.lowerNavigation, stack.upperNavigation])
            await fulfillment(of: [closed], timeout: 5)
        }
    }

    @MainActor
    func testOpenDuringAnimatedOpenStacksAfterPresentation() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let firstOpened = expectation(description: "first open resolves")
            let firstCall = try XCTUnwrap(CAPPluginCall(
                callbackId: UUID().uuidString,
                methodName: "openWebView",
                options: ["url": "https://first.example.test/"],
                success: { _, _ in firstOpened.fulfill() },
                error: { error in XCTFail(error?.message ?? "first open failed") }
            ))

            plugin.openWebView(firstCall)
            _ = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://second.example.test/"])
            await fulfillment(of: [firstOpened], timeout: 5)

            let firstNavigation = try XCTUnwrap(host.presentedViewController)
            let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
            XCTAssertFalse(firstNavigation === secondNavigation)
            XCTAssertTrue(firstNavigation.presentedViewController === secondNavigation)
        }
    }

    @MainActor
    func testHideLowerDuringAnimatedStackedOpenRemovesBoth() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let lower = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://lower.example.test/"])
            let lowerId = try XCTUnwrap(lower["id"] as? String)
            let lowerNavigation = try XCTUnwrap(plugin.navigationWebViewController)
            await waitUntilPluginCondition { lowerNavigation.presentingViewController != nil && !lowerNavigation.isBeingPresented }

            let upperRejected = expectation(description: "upper open rejects")
            let upperCall = try XCTUnwrap(CAPPluginCall(
                callbackId: UUID().uuidString,
                methodName: "openWebView",
                options: ["url": "https://upper.example.test/"],
                success: { _, _ in XCTFail("The upper webview was torn down by hide") },
                error: { _ in upperRejected.fulfill() }
            ))

            plugin.openWebView(upperCall)
            _ = try await PluginIntegrationTestSupport.call(plugin.hide, options: ["id": lowerId])
            await fulfillment(of: [upperRejected], timeout: 5)

            XCTAssertNil(host.presentedViewController)
            XCTAssertNil(lowerNavigation.presentedViewController)
            XCTAssertTrue(plugin.navigationWebViewController === lowerNavigation)

            _ = try await PluginIntegrationTestSupport.call(plugin.show, options: ["id": lowerId])
            XCTAssertTrue(host.presentedViewController === lowerNavigation)
        }
    }

    @MainActor
    func testHideDuringQueuedOpenKeepsWebViewHidden() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let queued = try await self.supersedeQueuedOpen(plugin: plugin, host: host, with: plugin.hide)
            XCTAssertFalse(queued.webView.superview === queued.controller.view)

            _ = try await PluginIntegrationTestSupport.call(plugin.show, options: ["id": queued.id])
            XCTAssertTrue(queued.lower.presentedViewController === queued.navigation)
        }
    }

    @MainActor
    func testSendToBackDuringQueuedOpenKeepsWebViewBehind() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let queued = try await self.supersedeQueuedOpen(plugin: plugin, host: host, with: plugin.sendToBack)
            XCTAssertTrue(queued.controller.isLayeredBehind)
            XCTAssertTrue(queued.navigation.view.superview === host.bridge?.webView)

            _ = try await PluginIntegrationTestSupport.call(plugin.bringToFront, options: ["id": queued.id])
            XCTAssertTrue(queued.lower.presentedViewController === queued.navigation)
        }
    }

    private struct QueuedOpen {
        let id: String
        let lower: UIViewController
        let navigation: UINavigationController
        let controller: WKWebViewController
        let webView: WKWebView
    }

    /// Opens two webviews back to back, then runs the action on the second while the first is still animating.
    @MainActor
    private func supersedeQueuedOpen(
        plugin: CapgoInAppBrowserPlugin,
        host: UIViewController,
        with action: (CAPPluginCall) -> Void
    ) async throws -> QueuedOpen {
        let firstOpened = expectation(description: "first open resolves")
        let secondOpened = expectation(description: "queued open resolves")
        var secondId: String?
        let firstCall = try XCTUnwrap(CAPPluginCall(
            callbackId: UUID().uuidString,
            methodName: "openWebView",
            options: ["url": "https://first.example.test/"],
            success: { _, _ in firstOpened.fulfill() },
            error: { error in XCTFail(error?.message ?? "first open failed") }
        ))
        let secondCall = try XCTUnwrap(CAPPluginCall(
            callbackId: UUID().uuidString,
            methodName: "openWebView",
            options: ["url": "https://second.example.test/"],
            success: { result, _ in
                secondId = result?.data?["id"] as? String
                secondOpened.fulfill()
            },
            error: { error in XCTFail(error?.message ?? "queued open failed") }
        ))

        plugin.openWebView(firstCall)
        plugin.openWebView(secondCall)
        _ = try await PluginIntegrationTestSupport.call(action)
        let lower = try XCTUnwrap(host.presentedViewController)
        XCTAssertTrue(lower.isBeingPresented, "The first webview should still be animating")
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertFalse(lower === navigation)

        await fulfillment(of: [firstOpened, secondOpened], timeout: 5)
        await waitUntilPluginCondition { !lower.isBeingPresented }
        // Give an uncancelled retry time to run.
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertNil(navigation.presentingViewController)
        XCTAssertNil(lower.presentedViewController)

        let controller = try XCTUnwrap(navigation.viewControllers.first as? WKWebViewController)
        return QueuedOpen(
            id: try XCTUnwrap(secondId),
            lower: lower,
            navigation: navigation,
            controller: controller,
            webView: try XCTUnwrap(controller.capableWebView)
        )
    }

    @MainActor
    private func assertOpenReplacesDismissedStack(
        plugin: CapgoInAppBrowserPlugin,
        host: UIViewController,
        dismissed: [UINavigationController]
    ) async throws {
        let result = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://next.example.test/",
        ])
        XCTAssertNotNil(result["id"] as? String)
        for navigation in dismissed {
            XCTAssertNil(navigation.presentingViewController)
        }
        let nextNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        XCTAssertFalse(dismissed.contains(nextNavigation))
        XCTAssertTrue(host.presentedViewController === nextNavigation)
    }

    @MainActor
    func testOpenWebViewPresentsOverHostModalAndLeavesItOpen() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let modal = UIViewController()
            await present(modal, from: host)

            let opened = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://over.example.test/"])
            let webViewId = try XCTUnwrap(opened["id"] as? String)
            let navigation = try XCTUnwrap(plugin.navigationWebViewController)
            XCTAssertTrue(navigation.presentingViewController === modal)

            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": webViewId, "isAnimated": false])
            XCTAssertNil(navigation.presentingViewController)
            XCTAssertTrue(host.presentedViewController === modal)
            await dismiss(modal)
        }
    }

    @MainActor
    func testClosingLowerWebViewUnregistersWebViewAboveHostModal() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let lower = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://lower.example.test/"])
            let lowerId = try XCTUnwrap(lower["id"] as? String)
            let lowerNavigation = try XCTUnwrap(plugin.navigationWebViewController)
            await waitUntilPluginCondition { !lowerNavigation.isBeingPresented }
            await present(UIViewController(), from: lowerNavigation)
            let upper = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://upper.example.test/"])
            let upperId = try XCTUnwrap(upper["id"] as? String)

            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": lowerId, "isAnimated": false])
            XCTAssertNil(host.presentedViewController)
            await assertCloseRejectsNotInitialized(
                plugin: plugin,
                id: upperId,
                failMessage: "Upper webview should already be closed with the lower one"
            )
        }
    }

    @MainActor
    func testClosingFramedOverlayKeepsFullScreenWebView() async throws {
        try await assertFullScreenWebViewSurvives { plugin, overlayId in
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": overlayId, "isAnimated": false])
        }
    }

    @MainActor
    func testSendingFramedOverlayToBackKeepsFullScreenWebView() async throws {
        try await assertFullScreenWebViewSurvives { plugin, overlayId in
            _ = try await PluginIntegrationTestSupport.call(plugin.sendToBack, options: ["id": overlayId])
        }
    }

    @MainActor
    private func assertFullScreenWebViewSurvives(
        _ action: (CapgoInAppBrowserPlugin, String) async throws -> Void
    ) async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let overlay = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
                "url": "https://overlay.example.test/",
                "width": Float(200),
                "height": Float(200),
            ])
            let overlayId = try XCTUnwrap(overlay["id"] as? String)
            XCTAssertTrue(plugin.navigationWebViewController?.parent === host)

            let fullScreen = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": "https://full.example.test/"])
            let fullScreenId = try XCTUnwrap(fullScreen["id"] as? String)
            let navigation = try XCTUnwrap(plugin.navigationWebViewController)
            XCTAssertTrue(host.presentedViewController === navigation)

            try await action(plugin, overlayId)
            XCTAssertTrue(host.presentedViewController === navigation)

            // Rejects as "not initialized" if the overlay action unregistered it.
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": fullScreenId, "isAnimated": false])
            XCTAssertNil(host.presentedViewController)
        }
    }

    @MainActor
    private func present(_ modal: UIViewController, from presenter: UIViewController) async {
        // The default sheet style needs a window scene on Mac Catalyst, which the test window lacks.
        modal.modalPresentationStyle = .overFullScreen
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            presenter.present(modal, animated: false) { continuation.resume() }
        }
    }

    @MainActor
    private func dismiss(_ modal: UIViewController) async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            modal.dismiss(animated: false) { continuation.resume() }
        }
    }

    @MainActor
    func testHideLowerStackedWebViewUnregistersUpperOnes() async throws {
        try await withHostedPlugin { plugin, _, _, _ in
            let stack = try await openPresentedStackedPair(
                plugin: plugin,
                lowerURL: "https://lower.example.test/",
                upperURL: "https://upper.example.test/"
            )
            _ = try await PluginIntegrationTestSupport.call(plugin.hide, options: ["id": stack.lowerId])
            XCTAssertEqual(plugin.navigationWebViewController, stack.lowerNavigation)
            await assertCloseRejectsNotInitialized(
                plugin: plugin,
                id: stack.upperId,
                failMessage: "Upper webview should already be torn down with hide(lower)"
            )
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": stack.lowerId, "isAnimated": false])
            XCTAssertNil(plugin.navigationWebViewController)
        }
    }

    @MainActor
    func testPresentViewShowsHiddenWebViewOverHostModal() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let modal = UIViewController()
            await present(modal, from: host)

            let opened = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
                "url": "https://over.example.test/",
                "hidden": true,
            ])
            let webViewId = try XCTUnwrap(opened["id"] as? String)
            let navigation = try XCTUnwrap(plugin.navigationWebViewController)

            XCTAssertNotEqual(plugin.presentView(webViewId: webViewId, isAnimated: false), false)
            await waitUntilPluginCondition { navigation.presentingViewController === modal && !navigation.isBeingPresented }

            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": webViewId, "isAnimated": false])
            XCTAssertTrue(host.presentedViewController === modal)
            await dismiss(modal)
        }
    }
}
