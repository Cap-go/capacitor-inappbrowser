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
    func testOpenWebViewRejectsWhenUnmanagedModalBlocksPresenter() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let blocker = UIViewController()
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                host.present(blocker, animated: false) { continuation.resume() }
            }

            do {
                _ = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
                    "url": "https://blocked.example.test/",
                ])
                XCTFail("openWebView should reject when an unmanaged modal blocks presentation")
            } catch {
                XCTAssertTrue((error as NSError).localizedDescription.contains("Failed to present webview"))
            }
            XCTAssertNil(plugin.navigationWebViewController)

            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                blocker.dismiss(animated: false) { continuation.resume() }
            }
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
    func testPresentViewRefusesWhenUnmanagedModalBlocksPresenter() async throws {
        try await withHostedPlugin { plugin, host, _, _ in
            let blocker = UIViewController()
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                host.present(blocker, animated: false) { continuation.resume() }
            }

            let opened = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
                "url": "https://blocked.example.test/",
                "hidden": true,
            ])
            let webViewId = try XCTUnwrap(opened["id"] as? String)
            let navigation = try XCTUnwrap(plugin.navigationWebViewController)
            navigation.loadViewIfNeeded()

            XCTAssertEqual(plugin.presentView(webViewId: webViewId, isAnimated: false), false)
            XCTAssertNil(navigation.presentingViewController)

            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                blocker.dismiss(animated: false) { continuation.resume() }
            }
        }
    }
}