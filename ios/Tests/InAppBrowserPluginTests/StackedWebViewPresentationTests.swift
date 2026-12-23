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