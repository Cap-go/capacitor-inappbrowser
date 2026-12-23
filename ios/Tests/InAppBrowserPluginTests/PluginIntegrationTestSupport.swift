import Capacitor
import UIKit
import XCTest
@testable import InappbrowserPlugin

enum PluginIntegrationTestSupport {
    final class BridgeHost: CAPBridgeViewController {
        var contentDirectory = FileManager.default.temporaryDirectory

        override func instanceDescriptor() -> InstanceDescriptor {
            let descriptor = InstanceDescriptor()
            descriptor.appLocation = contentDirectory
            return descriptor
        }
    }

    @MainActor
    static func call(
        _ method: (CAPPluginCall) -> Void,
        options: [String: Any] = [:]
    ) async throws -> [String: Any] {
        try await withCheckedThrowingContinuation { continuation in
            let call = CAPPluginCall(callbackId: UUID().uuidString, methodName: "test", options: options, success: { result, _ in
                continuation.resume(returning: result?.data ?? [:])
            }, error: { error in
                continuation.resume(throwing: NSError(domain: "PluginIntegrationTestSupport", code: 1,
                                                      userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]))
            })
            if let call {
                method(call)
            } else {
                continuation.resume(throwing: NSError(domain: "PluginIntegrationTestSupport", code: 2))
            }
        }
    }

    @MainActor
    static func makeHostedPlugin() throws -> (BridgeHost, UIWindow, CapgoInAppBrowserPlugin, URL) {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)

        let host = BridgeHost()
        host.contentDirectory = directory
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = host
        window.makeKeyAndVisible()

        let plugin = CapgoInAppBrowserPlugin()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)
        return (host, window, plugin, directory)
    }
}

extension XCTestCase {
    @MainActor
    func waitUntilPluginCondition(timeout: TimeInterval = 5, _ predicate: @escaping () -> Bool) async {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in predicate() }, object: nil)
        await fulfillment(of: [expectation], timeout: timeout)
    }

    @MainActor
    func withHostedPlugin(
        _ body: (CapgoInAppBrowserPlugin, PluginIntegrationTestSupport.BridgeHost, UIWindow, URL) async throws -> Void
    ) async throws {
        let (host, window, plugin, directory) = try PluginIntegrationTestSupport.makeHostedPlugin()
        defer {
            try? FileManager.default.removeItem(at: directory)
        }
        try await body(plugin, host, window, directory)
        for _ in 0..<16 {
            if plugin.navigationWebViewController == nil && plugin.webViewController == nil {
                break
            }
            _ = try? await PluginIntegrationTestSupport.call(plugin.close, options: ["isAnimated": false])
        }
        window.isHidden = true
    }

    @MainActor
    func openPresentedStackedPair(
        plugin: CapgoInAppBrowserPlugin,
        lowerURL: String,
        upperURL: String
    ) async throws -> (
        lowerId: String,
        upperId: String,
        lowerNavigation: UINavigationController,
        upperNavigation: UINavigationController
    ) {
        let lowerResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": lowerURL])
        let lowerId = try XCTUnwrap(lowerResult["id"] as? String)
        let lowerNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil
        await waitUntilPluginCondition {
            lowerNavigation.presentingViewController != nil && !lowerNavigation.isBeingPresented
        }

        let upperResult = try await PluginIntegrationTestSupport.call(plugin.openWebView, options: ["url": upperURL])
        let upperId = try XCTUnwrap(upperResult["id"] as? String)
        let upperNavigation = try XCTUnwrap(plugin.navigationWebViewController)
        plugin.webViewController?.capableWebView?.navigationDelegate = nil
        await waitUntilPluginCondition {
            upperNavigation.presentingViewController != nil && !upperNavigation.isBeingPresented
        }
        return (lowerId, upperId, lowerNavigation, upperNavigation)
    }

    @MainActor
    func assertCloseRejectsNotInitialized(plugin: CapgoInAppBrowserPlugin, id: String, failMessage: String) async {
        do {
            _ = try await PluginIntegrationTestSupport.call(plugin.close, options: ["id": id, "isAnimated": false])
            XCTFail(failMessage)
        } catch {
            XCTAssertTrue((error as NSError).localizedDescription.contains("not initialized"))
        }
    }
}