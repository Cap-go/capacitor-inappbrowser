import Capacitor
import WebKit

/// Example-app bridge that can run the iOS #824 multi-open refusal check natively (Maestro harness).
final class MaestroBridgeViewController: CAPBridgeViewController, WKScriptMessageHandler {
    private static let handlerName = "capgoMaestroMultiOpen"
    private static let callTimeoutSeconds: TimeInterval = 12
    private static let openSelector = NSSelectorFromString("openWebView:")
    private static let closeSelector = NSSelectorFromString("close:")

    override func webViewConfiguration(for instanceConfiguration: InstanceConfiguration) -> WKWebViewConfiguration {
        let configuration = super.webViewConfiguration(for: instanceConfiguration)
        configuration.userContentController.add(self, name: Self.handlerName)
        return configuration
    }

    func userContentController(_: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.name == Self.handlerName else {
            return
        }
        Task { @MainActor in
            await self.runIssue824MultiOpenCheck()
        }
    }

    @MainActor
    private func runIssue824MultiOpenCheck() async {
        let finish: (Bool, String) -> Void = { [weak self] ok, detail in
            guard let webView = self?.bridge?.webView else {
                return
            }
            let escaped = detail
                .replacingOccurrences(of: "\\", with: "\\\\")
                .replacingOccurrences(of: "'", with: "\\'")
            let script =
                "window.__capgoMaestroMultiOpenFinish?.({ok:\(ok ? "true" : "false"),detail:'\(escaped)'});"
            webView.evaluateJavaScript(script, completionHandler: nil)
        }

        let plugin =
            bridge?.plugin(withName: "CapgoInAppBrowser") ?? bridge?.plugin(withName: "InAppBrowser")
        guard let plugin else {
            finish(false, "InAppBrowser plugin missing")
            return
        }

        do {
            let idA = try await openWebView(plugin: plugin, url: "https://preserve-active-a.example.test/")
            do {
                _ = try await openWebView(plugin: plugin, url: "https://preserve-active-b.example.test/")
                _ = try? await closeWebView(plugin: plugin, id: idA)
                finish(false, "second visible open unexpectedly succeeded on iOS")
                return
            } catch {
                let message = (error as NSError).localizedDescription
                guard message.contains("Failed to present webview") else {
                    _ = try? await closeWebView(plugin: plugin, id: idA)
                    finish(false, message)
                    return
                }
                _ = try? await closeWebView(plugin: plugin, id: idA)
                finish(true, "Failed to present webview: \(message)")
            }
        } catch {
            finish(false, (error as NSError).localizedDescription)
        }
    }

    @MainActor
    private func openWebView(plugin: CAPPlugin, url: String) async throws -> String {
        try await withThrowingTaskGroup(of: String.self) { group in
            group.addTask { @MainActor in
                try await self.invokeOpen(plugin: plugin, url: url)
            }
            group.addTask {
                try await Task.sleep(nanoseconds: UInt64(Self.callTimeoutSeconds * 1_000_000_000))
                throw NSError(
                    domain: "MaestroMultiOpen",
                    code: 4,
                    userInfo: [NSLocalizedDescriptionKey: "openWebView timed out"]
                )
            }
            let result = try await group.next()!
            group.cancelAll()
            return result
        }
    }

    @MainActor
    private func closeWebView(plugin: CAPPlugin, id: String) async throws {
        _ = try await invoke(plugin: plugin, selector: Self.closeSelector, options: ["id": id, "isAnimated": false])
    }

    @MainActor
    private func invokeOpen(plugin: CAPPlugin, url: String) async throws -> String {
        let data = try await invoke(plugin: plugin, selector: Self.openSelector, options: ["url": url])
        guard let id = data["id"] as? String else {
            throw NSError(
                domain: "MaestroMultiOpen",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "openWebView missing id"]
            )
        }
        return id
    }

    @MainActor
    private func invoke(
        plugin: CAPPlugin,
        selector: Selector,
        options: [String: Any]
    ) async throws -> [String: Any] {
        try await withCheckedThrowingContinuation { continuation in
            guard let call = CAPPluginCall(
                callbackId: UUID().uuidString,
                methodName: "maestro",
                options: options,
                success: { result, _ in
                    continuation.resume(returning: result?.data ?? [:])
                },
                error: { error in
                    continuation.resume(
                        throwing: NSError(
                            domain: "MaestroMultiOpen",
                            code: 2,
                            userInfo: [NSLocalizedDescriptionKey: error?.message ?? "Plugin call failed"]
                        )
                    )
                }
            ) else {
                continuation.resume(
                    throwing: NSError(
                        domain: "MaestroMultiOpen",
                        code: 3,
                        userInfo: [NSLocalizedDescriptionKey: "CAPPluginCall unavailable"]
                    )
                )
                return
            }
            guard plugin.responds(to: selector) else {
                continuation.resume(
                    throwing: NSError(
                        domain: "MaestroMultiOpen",
                        code: 5,
                        userInfo: [NSLocalizedDescriptionKey: "Plugin does not respond to selector"]
                    )
                )
                return
            }
            _ = plugin.perform(selector, with: call)
        }
    }
}