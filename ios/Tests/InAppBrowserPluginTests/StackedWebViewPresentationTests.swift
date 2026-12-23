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

        await waitUntilPluginCondition {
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

        await waitUntilPluginCondition {
            secondNavigation.presentingViewController != nil && !secondNavigation.isBeingPresented
        }
        XCTAssertTrue(secondNavigation.presentingViewController === firstNavigation)

        _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": secondId, "isAnimated": false])
        await waitUntilPluginCondition { secondNavigation.presentingViewController == nil }
        XCTAssertEqual(plugin.navigationWebViewController, firstNavigation)

        _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": firstId, "isAnimated": false])
        await waitUntilPluginCondition { firstNavigation.presentingViewController == nil }
        XCTAssertNil(plugin.navigationWebViewController)
    }

    @MainActor
    func testClosingLowerStackedWebViewUnregistersUpperOnes() async throws {
        let (_, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            window.isHidden = true
            try? FileManager.default.removeItem(at: directory)
        }

        let firstResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://lower.example.test/",
        ])
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil
        await waitUntilPluginCondition {
            firstNavigation.presentingViewController != nil && !firstNavigation.isBeingPresented
        }

        let secondResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://upper.example.test/",
        ])
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil
        await waitUntilPluginCondition {
            secondNavigation.presentingViewController != nil && !secondNavigation.isBeingPresented
        }

        _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": firstId, "isAnimated": false])
        XCTAssertNil(plugin.navigationWebViewController)

        do {
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": secondId, "isAnimated": false])
            XCTFail("Upper webview should already be closed with the lower one")
        } catch {
            XCTAssertTrue((error as NSError).localizedDescription.contains("not initialized"))
        }
    }

    @MainActor
    func testOpenWebViewRejectsWhenUnmanagedModalBlocksPresenter() async throws {
        let (host, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            window.isHidden = true
            try? FileManager.default.removeItem(at: directory)
        }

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

    @MainActor
    func testHideLowerStackedWebViewUnregistersUpperOnes() async throws {
        let (_, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            window.isHidden = true
            try? FileManager.default.removeItem(at: directory)
        }

        let firstResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://lower.example.test/",
        ])
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil
        await waitUntilPluginCondition {
            firstNavigation.presentingViewController != nil && !firstNavigation.isBeingPresented
        }

        let secondResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: [
            "url": "https://upper.example.test/",
        ])
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        await waitUntilPluginCondition { plugin.navigationWebViewController != nil }

        _ = try await PluginIntegrationTestSupport.call(plugin.hide, options: ["id": firstId])
        XCTAssertNil(plugin.navigationWebViewController)

        do {
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": secondId, "isAnimated": false])
            XCTFail("Upper webview should already be torn down with hide(lower)")
        } catch {
            XCTAssertTrue((error as NSError).localizedDescription.contains("not initialized"))
        }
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
        await waitUntilPluginCondition(timeout: 1) { navigation.presentingViewController == nil }

        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            blocker.dismiss(animated: false) { continuation.resume() }
        }
    }
}