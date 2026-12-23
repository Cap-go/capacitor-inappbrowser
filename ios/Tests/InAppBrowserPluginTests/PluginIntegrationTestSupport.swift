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
}