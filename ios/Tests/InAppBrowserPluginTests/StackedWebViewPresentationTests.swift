import Capacitor
import UIKit
import WebKit
import XCTest
@testable import InappbrowserPlugin

final class StackedWebViewPresentationTests: XCTestCase {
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
                continuation.resume(throwing: NSError(domain: "StackedWebViewPresentationTests", code: 1,
                                                      userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]))
            })
            if let call {
                method(call)
            } else {
                continuation.resume(throwing: NSError(domain: "StackedWebViewPresentationTests", code: 2))
            }
        }
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ predicate: @escaping () -> Bool) async {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in predicate() }, object: nil)
        await fulfillment(of: [expectation], timeout: timeout)
    }

    @MainActor
    func testSecondOpenWebViewStacksOnFirstAndBothCloseCleanly() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: directory) }

        let host = BridgeHost()
        host.contentDirectory = directory
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }

        let plugin = CapgoInAppBrowserPlugin()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)

        let firstResult = try await call(plugin.openWebView, options: [
            "url": "https://first.example.test/",
        ])
        let firstId = try XCTUnwrap(firstResult["id"] as? String)
        let firstNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let firstController = try XCTUnwrap(plugin.webViewController)
        firstController.capableWebView?.navigationDelegate = nil

        await waitUntil { firstNavigation.presentingViewController != nil && !firstNavigation.isBeingPresented }

        let secondResult = try await call(plugin.openWebView, options: [
            "url": "https://second.example.test/",
        ])
        let secondId = try XCTUnwrap(secondResult["id"] as? String)
        let secondNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        let secondController = try XCTUnwrap(plugin.webViewController)
        secondController.capableWebView?.navigationDelegate = nil
        XCTAssertNotEqual(firstId, secondId)

        await waitUntil { secondNavigation.presentingViewController != nil && !secondNavigation.isBeingPresented }
        XCTAssertTrue(secondNavigation.presentingViewController === firstNavigation)

        _ = try await call(plugin.close, options: ["id": secondId, "isAnimated": false])
        await waitUntil { secondNavigation.presentingViewController == nil }
        XCTAssertEqual(plugin.navigationWebViewController, firstNavigation)

        _ = try await call(plugin.close, options: ["id": firstId, "isAnimated": false])
        await waitUntil { firstNavigation.presentingViewController == nil }
        XCTAssertNil(plugin.navigationWebViewController)
    }

    @MainActor
    func testPresentViewRefusesWhenUnmanagedModalBlocksPresenter() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: directory) }

        let host = BridgeHost()
        host.contentDirectory = directory
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }

        let blocker = UIViewController()
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            host.present(blocker, animated: false) { continuation.resume() }
        }

        let plugin = CapgoInAppBrowserPlugin()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)

        let opened = try await call(plugin.openWebView, options: [
            "url": "https://blocked.example.test/",
            "hidden": true,
        ])
        let webViewId = try XCTUnwrap(opened["id"] as? String)
        let navigation = try XCTUnwrap(plugin.navigationWebViewController)
        navigation.loadViewIfNeeded()

        XCTAssertTrue(plugin.presentView(webViewId: webViewId, isAnimated: false))
        XCTAssertNil(navigation.presentingViewController)
        await waitUntil(timeout: 1) { navigation.presentingViewController == nil }

        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            blocker.dismiss(animated: false) { continuation.resume() }
        }
    }
}