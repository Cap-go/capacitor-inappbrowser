import UIKit
import WebKit
import XCTest
@testable import InappbrowserPlugin

final class StackedWebViewPresentationTests: XCTestCase {
    @MainActor
    func testSecondOpenWebViewStacksOnFirstAndBothCloseCleanly() async throws {
        let (_, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            window.isHidden = true
            try? FileManager.default.removeItem(at: directory)
        }

        let firstResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://first.example.test/",
        ])
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let firstController = try XCTUnwrap(plugin.webViewController)
        firstController.capableWebView?.navigationDelegate = nil

        await PluginIntegrationTestSupport.waitUntil {
            firstNavigation.presentingViewController != nil && !firstNavigation.isBeingPresented
        }

        let secondResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://second.example.test/",
        ])
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let secondController = try XCTUnwrap(plugin.webViewController)
        secondController.capableWebView?.navigationDelegate = nil
        XCTAssertNotEqual(firstId, secondId)

        await PluginIntegrationTestSupport.waitUntil {
            secondNavigation.presentingViewController != nil && !secondNavigation.isBeingPresented
        }
        XCTAssertTrue(secondNavigation.presentingViewController === firstNavigation)

        _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": secondId, "isAnimated": false])
        await PluginIntegrationTestSupport.waitUntil { secondNavigation.presentingViewController == nil }
        XCTAssertEqual(plugin.navigationWebViewController, firstNavigation)

        _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": firstId, "isAnimated": false])
        await PluginIntegrationTestSupport.waitUntil { firstNavigation.presentingViewController == nil }
        XCTAssertNil(plugin.navigationWebViewController)
    }

    @MainActor
    func testPresentViewRefusesWhenUnmanagedModalBlocksPresenter() async throws {
        let (host, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            window.isHidden = true
            try? FileManager.default.removeItem(at: directory)
        }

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

        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        XCTAssertNil(navigation.presentingViewController)
        await PluginIntegrationTestSupport.waitUntil(timeout: 1) { navigation.presentingViewController == nil }

        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            blocker.dismiss(animated: false) { continuation.resume() }
        }
    }
}