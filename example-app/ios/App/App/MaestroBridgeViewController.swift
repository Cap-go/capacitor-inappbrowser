import Capacitor
import WebKit

/// Example-app bridge that can run the iOS #824 multi-open refusal check natively (Maestro harness).
final class MaestroBridgeViewController: CAPBridgeViewController, WKScriptMessageHandler {
    private static let handlerName = "capgoMaestroMultiOpen"
    /// Must exceed `navigationPresentationConfirmationTimeout` (10s) used for deferred immediate opens.
    private static let callTimeoutSeconds: TimeInterval = 55
    private static let overallCheckTimeoutSeconds: TimeInterval = 75
    private var teardownWebViewIds: [String] = []
    private static let openSelector = NSSelectorFromString("openWebView:")
    private static let closeSelector = NSSelectorFromString("close:")

    override func capacitorDidLoad() {
        super.capacitorDidLoad()
        bridge?.webView?.configuration.userContentController.add(self, name: Self.handlerName)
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
        teardownWebViewIds = []
        defer {
            teardownWebViewIds = []
        }

        let plugin =
            bridge?.plugin(withName: "CapgoInAppBrowser") ?? bridge?.plugin(withName: "InAppBrowser")
        guard let plugin else {
            await deliverFinishToHost(ok: false, detail: "InAppBrowser plugin missing")
            return
        }

        do {
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask { @MainActor in
                    try await self.runIssue824MultiOpenCheckBody(plugin: plugin)
                }
                group.addTask {
                    try await Task.sleep(nanoseconds: UInt64(Self.overallCheckTimeoutSeconds * 1_000_000_000))
                    throw NSError(
                        domain: "MaestroMultiOpen",
                        code: 6,
                        userInfo: [NSLocalizedDescriptionKey: "native multi-open check timed out"]
                    )
                }
                _ = try await group.next()
                group.cancelAll()
            }
        } catch {
            await emergencyTeardown(plugin: plugin)
            await deliverFinishToHost(ok: false, detail: (error as NSError).localizedDescription)
        }
    }

    @MainActor
    private func runIssue824MultiOpenCheckBody(plugin: CAPPlugin) async throws {
        let idA = try await openWebView(plugin: plugin, url: "https://preserve-active-a.example.test/")
        teardownWebViewIds.append(idA)
        do {
            _ = try await openWebView(plugin: plugin, url: "https://preserve-active-b.example.test/")
            await closeAndDismissHost(plugin: plugin, id: idA)
            throw NSError(
                domain: "MaestroMultiOpen",
                code: 7,
                userInfo: [NSLocalizedDescriptionKey: "second visible open unexpectedly succeeded on iOS"]
            )
        } catch let error as NSError where error.domain == "MaestroMultiOpen" && error.code == 7 {
            throw error
        } catch {
            let message = (error as NSError).localizedDescription
            await closeAndDismissHost(plugin: plugin, id: idA)
            guard message.contains("Failed to present webview") else {
                throw error
            }
            await deliverFinishToHost(ok: true, detail: "Failed to present webview: \(message)")
        }
    }

    @MainActor
    private func closeAndDismissHost(plugin: CAPPlugin, id: String) async {
        try? await closeWebView(plugin: plugin, id: id)
        await forceDismissPresentedInAppBrowserUI()
        await waitForHostVisibleUnderModals()
    }

    @MainActor
    private func emergencyTeardown(plugin: CAPPlugin) async {
        for id in teardownWebViewIds.reversed() {
            try? await closeWebView(plugin: plugin, id: id)
        }
        await forceDismissPresentedInAppBrowserUI()
        await waitForHostVisibleUnderModals()
    }

    @MainActor
    private func forceDismissPresentedInAppBrowserUI() async {
        guard let host = bridge?.viewController else {
            return
        }
        for _ in 0 ..< 4 {
            guard let modal = host.presentedViewController else {
                return
            }
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                modal.dismiss(animated: false) {
                    continuation.resume()
                }
            }
        }
    }

    @MainActor
    private func waitForHostVisibleUnderModals() async {
        let host = bridge?.viewController
        for _ in 0 ..< 80 {
            if host?.presentedViewController == nil {
                return
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
    }

    @MainActor
    private func deliverFinishToHost(ok: Bool, detail: String) async {
        await waitForHostVisibleUnderModals()
        guard let webView = bridge?.webView else {
            return
        }
        let escaped = detail
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "'", with: "\\'")
        let bannerJs =
            ok
                ? "var b=document.getElementById('maestro-ready-banner');if(b)b.textContent='Multi-open harness done';"
                : ""
        let script =
            "window.__capgoMaestroMultiOpenFinish?.({ok:\(ok ? "true" : "false"),detail:'\(escaped)'});\(bannerJs)"
        webView.evaluateJavaScript(script, completionHandler: nil)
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
        let data = try await invoke(
            plugin: plugin,
            selector: Self.openSelector,
            options: ["url": url, "isAnimated": false]
        )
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