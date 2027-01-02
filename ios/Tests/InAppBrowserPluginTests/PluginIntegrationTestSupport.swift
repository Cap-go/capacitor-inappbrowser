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

    struct HostedPlugin {
        let host: BridgeHost
        let window: UIWindow
        let plugin: CapgoInAppBrowserPlugin
        let directory: URL
    }

    struct StackedPair {
        let lowerId: String
        let upperId: String
        let lowerNavigation: UINavigationController
        let upperNavigation: UINavigationController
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

    /// UIKit does not finish presentations in a window outside a scene, and hide() needs a scene's key window.
    /// ios/TestHost provides that scene.
    @MainActor
    static func makeKeyWindow(root: UIViewController) -> UIWindow {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let window = scene.map { UIWindow(windowScene: $0) } ?? UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = root
        window.makeKeyAndVisible()
        return window
    }

    @MainActor
    static func makeHostedPlugin() throws -> HostedPlugin {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try "<html></html>".write(to: directory.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)

        let host = BridgeHost()
        host.contentDirectory = directory
        let window = makeKeyWindow(root: host)

        let plugin = CapgoInAppBrowserPlugin()
        try XCTUnwrap(host.bridge as? CapacitorBridge).registerPluginInstance(plugin)
        return HostedPlugin(host: host, window: window, plugin: plugin, directory: directory)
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
        let hosted = try PluginIntegrationTestSupport.makeHostedPlugin()
        let plugin = hosted.plugin
        defer {
            try? FileManager.default.removeItem(at: hosted.directory)
        }
        try await body(plugin, hosted.host, hosted.window, hosted.directory)
        for _ in 0..<16 {
            if plugin.navigationWebViewController == nil && plugin.webViewController == nil {
                break
            }
            _ = try? await PluginIntegrationTestSupport.call(plugin.close, options: ["isAnimated": false])
        }
        hosted.window.isHidden = true
    }

    @MainActor
    func openPresentedStackedPair(
        plugin: CapgoInAppBrowserPlugin,
        lowerURL: String,
        upperURL: String
    ) async throws -> PluginIntegrationTestSupport.StackedPair {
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
        return PluginIntegrationTestSupport.StackedPair(
            lowerId: lowerId,
            upperId: upperId,
            lowerNavigation: lowerNavigation,
            upperNavigation: upperNavigation
        )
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