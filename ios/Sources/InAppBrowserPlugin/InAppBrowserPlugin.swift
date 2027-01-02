import Foundation
import UIKit
import Capacitor
import WebKit
import AuthenticationServices
import SafariServices

enum ActiveWebViewSupport {
    static func shouldActivateNewWebView(isHidden: Bool, hasActiveWebView: Bool) -> Bool {
        !isHidden || !hasActiveWebView
    }

    static func resolveVisibilityTarget(originatingWebViewId: String?, activeWebViewId: String?) -> String? {
        originatingWebViewId ?? activeWebViewId
    }
}

enum BlankTargetNavigationSupport {
    enum Action: Equatable {
        case openExternalApp
        case loadInCurrentWebView
        case createPopup
    }

    /// Decides how a `target=_blank` / new-window request should be handled.
    static func resolve(
        urlIsHttpOrHttps: Bool,
        openBlankTargetInWebView: Bool,
        preventDeeplink: Bool,
        isAuthorizedAppLink: Bool
    ) -> Action {
        guard urlIsHttpOrHttps else {
            return .createPopup
        }

        if isAuthorizedAppLink && !preventDeeplink {
            return .openExternalApp
        }

        if openBlankTargetInWebView || preventDeeplink {
            return .loadInCurrentWebView
        }

        return .createPopup
    }

    /// Prefer the parent content VC so we never present from a UINavigationController
    /// whose root view was replaced (custom width/height PassThroughView).
    static func popupPresenter(
        parentController: UIViewController,
        bridgeViewController: UIViewController?
    ) -> UIViewController {
        if parentController.view.window != nil {
            return parentController
        }

        if let navigationController = parentController.navigationController,
           navigationController.view.window != nil {
            if let visible = navigationController.visibleViewController,
               visible.view.window != nil {
                return visible
            }
            return navigationController
        }

        var top = bridgeViewController
        while let presented = top?.presentedViewController {
            top = presented
        }
        return top ?? parentController
    }

    static func topPresenter(from root: UIViewController) -> UIViewController {
        var top = root
        while let presented = top.presentedViewController {
            top = presented
        }
        return top
    }
}

enum AuthorizedAppLinkOpenSupport {
    enum Outcome: Equatable {
        case openedExternally
        case loadInWebView
    }

    /// Universal Link first; if that fails, system open (App Store / Safari / etc.).
    /// Only stay in-webview when both external attempts fail.
    static func resolve(universalLinkOpened: Bool, systemOpenSucceeded: Bool) -> Outcome {
        if universalLinkOpened || systemOpenSucceeded {
            return .openedExternally
        }
        return .loadInWebView
    }
}

enum CustomSchemeOpenSupport {
    static let alwaysAttemptOpenSchemes = ["tel", "mailto", "sms"]

    /// Default path: `canOpenURL` needs LSApplicationQueriesSchemes; `open` does not.
    /// Always attempt open for Mail/Phone/Messages even when the query fails.
    static func shouldAttemptOpen(scheme: String?, canOpenURL: Bool) -> Bool {
        if canOpenURL {
            return true
        }
        guard let scheme = scheme?.lowercased(), !scheme.isEmpty else {
            return false
        }
        return alwaysAttemptOpenSchemes.contains(scheme)
    }

    /// Opt-in path (`openCustomSchemesWithoutQuery`): attempt `UIApplication.open` for any non-empty scheme.
    static func shouldAttemptOpenWithoutQuery(scheme: String?) -> Bool {
        guard let scheme = scheme?.lowercased(), !scheme.isEmpty else {
            return false
        }
        return true
    }
}

enum CustomSchemeHandoffSupport {
    typealias OpenHandler = (_ url: URL, _ completion: @escaping (Bool) -> Void) -> Void

    static func defaultOpen(_ url: URL, completion: @escaping (Bool) -> Void) {
        UIApplication.shared.open(url, options: [:], completionHandler: completion)
    }

    /// Calls `onNavigationCancelled` synchronously, then hands off to the OS via `open`.
    /// Intercept and error callbacks run when the open attempt finishes.
    static func handoff(
        url: URL,
        shouldEmitInterceptEvent: Bool,
        shouldAttemptOpen: Bool,
        open: @escaping OpenHandler = defaultOpen,
        onNavigationCancelled: @escaping () -> Void,
        onIntercepted: @escaping (_ url: String, _ opened: Bool) -> Void,
        onPageLoadError: @escaping () -> Void
    ) {
        guard shouldAttemptOpen else {
            onNavigationCancelled()
            if shouldEmitInterceptEvent {
                onIntercepted(url.absoluteString, false)
            }
            onPageLoadError()
            return
        }

        onNavigationCancelled()

        open(url) { success in
            if shouldEmitInterceptEvent {
                onIntercepted(url.absoluteString, success)
            }
            if !success {
                onPageLoadError()
            }
        }
    }
}

enum SecureWindowRedirectSupport {
    /// The auth session reports any navigation on the callback scheme, so the redirect is
    /// identified component-wise. Query items configured in the redirect URI are matched,
    /// while any extra items (e.g. provider code, state) are ignored, unless they reuse a
    /// configured name: parsers disagree over which duplicate takes precedence.
    static func matches(_ callbackURL: URL, redirectUri: String) -> Bool {
        guard let expected = URLComponents(string: redirectUri),
              let received = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
              received.scheme?.lowercased() == expected.scheme?.lowercased(),
              received.percentEncodedUser == expected.percentEncodedUser,
              received.percentEncodedPassword == expected.percentEncodedPassword,
              received.percentEncodedHost?.lowercased() == expected.percentEncodedHost?.lowercased(),
              received.port == expected.port,
              normalizedPath(received.percentEncodedPath) == normalizedPath(expected.percentEncodedPath) else {
            return false
        }

        let expectedItems = expected.percentEncodedQueryItems ?? []
        let receivedItems = received.percentEncodedQueryItems ?? []
        let configuredDecodedNames = Set((expected.queryItems ?? []).map(\.name))
        let configuredReceivedItemCount = (received.queryItems ?? []).filter {
            configuredDecodedNames.contains($0.name)
        }.count
        guard configuredReceivedItemCount == expectedItems.count else {
            return false
        }
        return Set(expectedItems.map(\.name)).allSatisfy { name in
            receivedItems.filter { $0.name == name } == expectedItems.filter { $0.name == name }
        }
    }

    private static func normalizedPath(_ path: String) -> String {
        path == "/" ? "" : path
    }
}

protocol ProxyRequestLocating {
    func hasPendingProxyRequest(_ requestId: String) -> Bool
}

enum ProxyResponseRoutingSupport {
    enum Resolution<T> {
        case matched(T)
        case ambiguous
        case missing
    }

    static func resolveTargetHandler<T: ProxyRequestLocating>(
        webviewId: String?,
        requestId: String,
        handlers: [String: T]
    ) -> Resolution<T> {
        if let webviewId, !webviewId.isEmpty {
            guard let handler = handlers[webviewId] else {
                return .missing
            }
            return .matched(handler)
        }

        var matchedHandler: T?
        for handler in handlers.values where handler.hasPendingProxyRequest(requestId) {
            if matchedHandler != nil {
                return .ambiguous
            }
            matchedHandler = handler
        }

        guard let matchedHandler else {
            return .missing
        }
        return .matched(matchedHandler)
    }
}

enum StatusBarBackgroundLayoutSupport {
    enum Placement: Equatable {
        case skip
        case host(pinToNavigationBar: Bool)
    }

    /// Decide where/how to pin the status-bar chrome without painting a custom-frame gap.
    static func placement(
        isPassThroughOverlay: Bool,
        blankNavigationTab: Bool,
        navigationBarInHostHierarchy: Bool,
        isFramedCustomOverlay: Bool = false
    ) -> Placement {
        // Pre-#629 custom frames used PassThroughView; #629 switched front frames to child
        // overlays. Both must skip blank status-bar chrome so y/height stay screen-accurate.
        if (isPassThroughOverlay || isFramedCustomOverlay) && blankNavigationTab {
            return .skip
        }

        if blankNavigationTab || !navigationBarInHostHierarchy {
            return .host(pinToNavigationBar: false)
        }

        return .host(pinToNavigationBar: true)
    }

    static func hostView(
        navigationControllerView: UIView,
        framedContentView: UIView?
    ) -> UIView? {
        if let passThrough = navigationControllerView as? PassThroughView {
            return framedContentView ?? passThrough.framedContentView
        }
        return navigationControllerView
    }
}

enum CustomWebViewFrameSupport {
    /// Resolve openWebView width/height/x/y in screen/window points (Android window attrs).
    static func resolvedFrame(
        width: CGFloat?,
        height: CGFloat?,
        x positionX: CGFloat?,
        y positionY: CGFloat?,
        fallbackSize: CGSize
    ) -> CGRect? {
        guard let height else {
            return nil
        }

        return CGRect(
            x: positionX ?? 0,
            y: positionY ?? 0,
            width: width ?? fallbackSize.width,
            height: height
        )
    }

    static func screenSize(for view: UIView?) -> CGSize {
        if let window = view?.window {
            return window.bounds.size
        }
        return UIScreen.main.bounds.size
    }

    static func hostOriginInScreen(for host: UIView) -> CGPoint {
        if let window = host.window {
            return host.convert(.zero, to: window)
        }
        // Outside a window (unit tests / early layout): treat frame.origin as screen-space.
        return host.frame.origin
    }

    /// Convert a screen-space custom frame into the host view's coordinate space.
    static func frameInHost(
        width: CGFloat?,
        height: CGFloat?,
        x positionX: CGFloat?,
        y positionY: CGFloat?,
        screenSize: CGSize,
        hostOriginInScreen: CGPoint
    ) -> CGRect? {
        guard let screenFrame = resolvedFrame(
            width: width,
            height: height,
            x: positionX,
            y: positionY,
            fallbackSize: screenSize
        ) else {
            return nil
        }

        return CGRect(
            x: screenFrame.origin.x - hostOriginInScreen.x,
            y: screenFrame.origin.y - hostOriginInScreen.y,
            width: screenFrame.width,
            height: screenFrame.height
        )
    }
}

enum BrowsingDataStoreSupport {
    /// Stable identifier for the plugin-owned persistent website data store (iOS 17+).
    /// Keeps InAppBrowser cookies/storage separate from the Capacitor/Ionic host WKWebView.
    static let persistentStoreIdentifier = UUID(uuidString: "C4A96F00-1A8B-4650-9E55-1A8B00000650")!

    static func websiteDataStore(persistWebViewData: Bool, useSharedDataStore: Bool = false) -> WKWebsiteDataStore {
        guard persistWebViewData else {
            return .nonPersistent()
        }
        if useSharedDataStore {
            return .default()
        }
        return persistentWebsiteDataStore()
    }

    static func persistentWebsiteDataStore() -> WKWebsiteDataStore {
        if #available(iOS 17.0, *) {
            return WKWebsiteDataStore(forIdentifier: persistentStoreIdentifier)
        }
        // Custom persistent stores require iOS 17+. Older OS versions share the default store.
        return .default()
    }

    /// Host Capacitor apps use `WKWebsiteDataStore.default()`. Clearing it wipes Ionic storage.
    static func isHostAppWebsiteDataStore(_ store: WKWebsiteDataStore) -> Bool {
        ObjectIdentifier(store) == ObjectIdentifier(WKWebsiteDataStore.default())
    }

    /// Stores owned by InAppBrowser only. Never includes the Capacitor/Ionic default store.
    static func storesForClearAllBrowsingData(openStores: [WKWebsiteDataStore]) -> [WKWebsiteDataStore] {
        var seen = Set<ObjectIdentifier>()
        var stores: [WKWebsiteDataStore] = []

        func append(_ store: WKWebsiteDataStore) {
            guard !isHostAppWebsiteDataStore(store) else { return }
            let identifier = ObjectIdentifier(store)
            if seen.insert(identifier).inserted {
                stores.append(store)
            }
        }

        if #available(iOS 17.0, *) {
            append(WKWebsiteDataStore(forIdentifier: persistentStoreIdentifier))
        }
        for store in openStores {
            append(store)
        }
        return stores
    }

    /// When no managed webview is open, only return a store that is not the host app store.
    static func fallbackStoresWhenNoWebViewOpen() -> [WKWebsiteDataStore] {
        if #available(iOS 17.0, *) {
            return [WKWebsiteDataStore(forIdentifier: persistentStoreIdentifier)]
        }
        return []
    }

    static func websiteDataTypesForOpenTimeClearing(clearCookies: Bool, clearCache: Bool) -> Set<String> {
        var dataTypes = Set<String>()
        if clearCookies {
            dataTypes.insert(WKWebsiteDataTypeCookies)
        }
        if clearCache {
            dataTypes.insert(WKWebsiteDataTypeDiskCache)
            dataTypes.insert(WKWebsiteDataTypeMemoryCache)
        }
        return dataTypes
    }

    static func applyOpenTimeClearing(
        to dataStore: WKWebsiteDataStore,
        clearCookies: Bool,
        clearCache: Bool,
        completion: @escaping () -> Void
    ) {
        let dataTypes = websiteDataTypesForOpenTimeClearing(clearCookies: clearCookies, clearCache: clearCache)
        guard !dataTypes.isEmpty else {
            completion()
            return
        }

        dataStore.removeData(
            ofTypes: dataTypes,
            modifiedSince: Date(timeIntervalSince1970: 0),
            completionHandler: completion
        )
    }
}

enum ReloadGestureSupport {
    /// Ordinary page finishes must not clear an armed pull still held by the user.
    static func shouldApplyStopReloadGesture(reloadFromGestureInProgress: Bool) -> Bool {
        reloadFromGestureInProgress
    }

    /// UIRefreshControl may fire valueChanged while the finger is still down.
    /// Match browser UX: commit reload only after touch end.
    static func shouldDeferReloadUntilTouchEnd(isTracking: Bool, isDragging: Bool) -> Bool {
        isTracking || isDragging
    }

    /// Pull distance below the resting top (adjusted inset). Positive when overscrolling down.
    static func pullDistance(contentOffsetY: CGFloat, adjustedContentInsetTop: CGFloat) -> CGFloat {
        max(0, -(contentOffsetY + adjustedContentInsetTop))
    }

    /// After intentional touch end, reload only if still near the activation pull distance
    /// captured when UIRefreshControl fired `.valueChanged` (not a fixed constant).
    static func shouldReloadOnTouchEnd(
        pendingReload: Bool,
        currentPullDistance: CGFloat,
        armedPullDistance: CGFloat
    ) -> Bool {
        guard pendingReload, armedPullDistance > 0 else { return false }
        // Allow slight finger jitter below the exact activation point.
        return currentPullDistance >= armedPullDistance * 0.9
    }

    /// Resting offset after gesture reload.
    /// Plugin safe-area uses CSS variables with `contentInset = .zero`, so forced reset is always `0`.
    /// - Parameter forceToRestingTop: After gesture reload, snap to top. Otherwise only un-overscroll.
    static func contentOffsetYAfterReloadReset(
        currentY: CGFloat,
        adjustedContentInsetTop: CGFloat,
        forceToRestingTop: Bool = false
    ) -> CGFloat {
        if forceToRestingTop {
            return 0
        }
        let restingY = -adjustedContentInsetTop
        return currentY < restingY ? restingY : currentY
    }
}

extension UIColor {

    convenience init(hexString: String) {
        let hex = hexString.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var int = UInt64()
        Scanner(string: hex).scanHexInt64(&int)
        let components = (
            R: CGFloat((int >> 16) & 0xff) / 255,
            G: CGFloat((int >> 08) & 0xff) / 255,
            B: CGFloat((int >> 00) & 0xff) / 255
        )
        self.init(red: components.R, green: components.G, blue: components.B, alpha: 1)
    }

}

/**
 * Please read the Capacitor iOS Plugin Development Guide
 * here: https://capacitorjs.com/docs/plugins/ios
 */
@objc(CapgoInAppBrowserPlugin)
public class CapgoInAppBrowserPlugin: CAPPlugin, CAPBridgedPlugin {
    enum InvisibilityMode: String {
        case aware = "AWARE"
        case fakeVisible = "FAKE_VISIBLE"
    }
    private let pluginVersion: String = "9.2.0"
    public let identifier = "CapgoInAppBrowserPlugin"
    public let jsName = "CapgoInAppBrowser"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "goBack", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "open", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "openWebView", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "setFullscreen", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "getFullscreen", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "clearCookies", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "getCookies", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "clearAllCookies", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "clearCache", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "clearAllBrowsingData", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "reload", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "setUrl", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "show", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "hide", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "sendToBack", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "bringToFront", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "dispatchInputEvent", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "close", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "executeScript", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "postMessage", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "takeScreenshot", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "updateDimensions", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "setEnabledSafeTopMargin", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "setEnabledSafeBottomMargin", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "getPluginVersion", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "openSecureWindow", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "handleProxyRequest", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "cancelDownload", returnType: CAPPluginReturnPromise)
    ]
    var navigationWebViewController: UINavigationController?
    private var navigationControllers: [String: UINavigationController] = [:]
    private var privacyScreen: UIImageView?
    private var isSetupDone = false
    var currentPluginCall: CAPPluginCall?
    var isPresentAfterPageLoad = false
    var isHidden = false
    var invisibilityMode: InvisibilityMode = .aware
    var webViewController: WKWebViewController?
    var presentationEnvironment = BrowserPresentationEnvironment()
    private var webViewControllers: [String: WKWebViewController] = [:]
    private var proxySchemeHandlers: [String: ProxySchemeHandler] = [:]
    private var proxyBridges: [String: ProxyBridge] = [:]
    private var webViewStack: [String] = []
    private var dismissingNavigationController: UINavigationController?
    private var actionsAfterDismissal: [() -> Void] = []
    private var pendingPresentations: [PendingPresentation] = []
    private var activeWebViewId: String?
    private var hiddenWebViewContainers: [ObjectIdentifier: UIView] = [:]
    private var closeModalTitle: String?
    private var layeredWebViewIds = Set<String>()
    private var framedOverlayWebViewIds = Set<String>()
    private var transparentHostWebViewIds = Set<String>()
    private var hasStoredHostWebViewAppearance = false
    private var originalHostWebViewBackgroundColor: UIColor?
    private var originalHostWebViewIsOpaque = true
    private var originalHostSubviewBackgrounds: [(UIView, UIColor?, Bool)] = []
    private var originalHostSuperviewBackgroundColor: UIColor?
    private var originalHostSuperviewIsOpaque = true
    private var closeModalDescription: String?
    private var closeModalOk: String?
    private var closeModalCancel: String?
    private var safariViewController: SFSafariViewController?
    private var safariOpenedUrl: String?
    private var openSecureWindowCall: CAPPluginCall?
    private var authSession: ASWebAuthenticationSession?

    private func setup() {
        self.isSetupDone = true

        #if swift(>=4.2)
        NotificationCenter.default.addObserver(self, selector: #selector(appDidBecomeActive(_:)), name: UIApplication.didBecomeActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(appWillResignActive(_:)), name: UIApplication.willResignActiveNotification, object: nil)
        #else
        NotificationCenter.default.addObserver(self, selector: #selector(appDidBecomeActive(_:)), name: .UIApplicationDidBecomeActive, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(appWillResignActive(_:)), name: .UIApplicationWillResignActive, object: nil)
        #endif
    }

    private func setActiveWebView(id: String, webView: WKWebViewController, navigationController: UINavigationController) {
        activeWebViewId = id
        self.webViewController = webView
        self.navigationWebViewController = navigationController
    }

    private func registerWebView(
        id: String,
        webView: WKWebViewController,
        navigationController: UINavigationController,
        makeActive: Bool = true
    ) {
        webViewControllers[id] = webView
        navigationControllers[id] = navigationController
        webViewStack.removeAll { $0 == id }
        webViewStack.append(id)
        if makeActive || activeWebViewId == nil || self.webViewController == nil || self.navigationWebViewController == nil {
            setActiveWebView(id: id, webView: webView, navigationController: navigationController)
        }
    }

    private func dismissNavigationControllerIfPresented(_ navigationController: UINavigationController?, completion: (() -> Void)? = nil) {
        guard let navigationController else {
            completion?()
            return
        }
        dismissManagedNavigationControllerFromPresenter(navigationController, animated: false, completion: completion)
    }

    /// Dismisses the controller and everything stacked on it. Presentations requested before
    /// UIKit finishes are deferred, since the outgoing controller still occupies its presenter.
    func dismissManagedNavigationControllerFromPresenter(
        _ navigationController: UINavigationController,
        animated: Bool,
        completion: (() -> Void)? = nil
    ) {
        performAfterDismissal {
            // A framed overlay is a child controller, so its presentingViewController is the host's.
            guard navigationController.parent == nil, self.presentationEnvironment.isPresented(navigationController) else {
                completion?()
                return
            }
            self.dismissingNavigationController = navigationController
            self.performAfterTransition(of: navigationController) {
                let finish = {
                    self.dismissingNavigationController = nil
                    completion?()
                    self.runActionsAfterDismissal()
                }
                self.presentationEnvironment.dismiss(navigationController, animated, finish)
            }
        }
    }

    private enum PresentationOutcome {
        case presented
        /// The webview was hidden or sent to back before UIKit could present it.
        case superseded
        case failed
    }

    private final class PendingPresentation {
        let navigationController: UINavigationController
        let settle: (PresentationOutcome) -> Void

        init(navigationController: UINavigationController, settle: @escaping (PresentationOutcome) -> Void) {
            self.navigationController = navigationController
            self.settle = settle
        }
    }

    /// Drops presentations still waiting for another transition, so they cannot undo a later hide or sendToBack.
    private func supersedePendingPresentations(of navigationController: UINavigationController) {
        let superseded = pendingPresentations.filter { $0.navigationController === navigationController }
        pendingPresentations.removeAll { $0.navigationController === navigationController }
        superseded.forEach { $0.settle(.superseded) }
    }

    private func performOnMainAfterDismissal(_ action: @escaping () -> Void) {
        DispatchQueue.main.async {
            self.performAfterDismissal(action)
        }
    }

    private func performAfterDismissal(_ action: @escaping () -> Void) {
        if dismissingNavigationController == nil {
            action()
        } else {
            actionsAfterDismissal.append(action)
        }
    }

    private func runActionsAfterDismissal() {
        while dismissingNavigationController == nil, !actionsAfterDismissal.isEmpty {
            actionsAfterDismissal.removeFirst()()
        }
    }

    private func performAfterTransition(of navigationController: UINavigationController, _ action: @escaping () -> Void) {
        if !waitForTransition(of: navigationController, then: action) {
            action()
        }
    }

    /// UIKit can ignore a transition requested while the controller, or one stacked on it, is still animating.
    /// Returns false, without running the action, when there is nothing to wait for.
    private func waitForTransition(of viewController: UIViewController, then action: @escaping () -> Void) -> Bool {
        var current: UIViewController? = viewController
        while let controller = current {
            if controller.isBeingPresented || controller.isBeingDismissed,
               let coordinator = controller.transitionCoordinator,
               coordinator.animate(alongsideTransition: nil, completion: { _ in DispatchQueue.main.async(execute: action) }) {
                return true
            }
            current = controller.presentedViewController
        }
        return false
    }

    private func unregisterWebView(id: String) {
        webViewControllers[id]?.setBrowserFullscreen(false)
        detachFramedOverlayWebView(id: id)
        detachLayeredWebView(id: id)
        if let webView = webViewControllers[id]?.capableWebView {
            cleanupHiddenWebViewContainer(for: webView)
        }
        proxySchemeHandlers[id]?.cancelAllPendingTasks()
        proxySchemeHandlers[id] = nil
        proxyBridges[id] = nil
        webViewControllers[id] = nil
        navigationControllers[id] = nil
        webViewStack.removeAll { $0 == id }
        activeWebViewId = webViewStack.last
        if let activeId = activeWebViewId {
            self.webViewController = webViewControllers[activeId]
            self.navigationWebViewController = navigationControllers[activeId]
        } else {
            self.webViewController = nil
            self.navigationWebViewController = nil
        }
    }

    private func resolveNavigationController(for id: String?) -> UINavigationController? {
        if let id {
            return navigationControllers[id]
        }
        return navigationWebViewController
    }

    private func isManagedNavigationController(_ viewController: UIViewController) -> Bool {
        navigationControllers.values.contains(where: { $0 === viewController })
    }

    /// Lists the webviews that go away with this controller, including those above a modal the plugin does not own.
    private func managedWebViewIdsPresented(from navigationController: UINavigationController) -> [String] {
        var ids: [String] = []
        var current: UIViewController = navigationController
        // presentedViewController also reports what an ancestor presented, which a framed overlay does not own.
        while let presented = current.presentedViewController, presented.presentingViewController === current {
            if let id = navigationControllers.first(where: { $0.value === presented })?.key {
                ids.append(id)
            }
            current = presented
        }
        return ids
    }

    private func resolvePresentationAnchor(from presenter: UIViewController) -> UIViewController? {
        // A popup's parent can be gone by the time a deferred presentation runs.
        guard presenter === self.bridge?.viewController || presenter.viewIfLoaded?.window != nil else {
            return nil
        }
        return BlankTargetNavigationSupport.topPresenter(from: presenter)
    }

    private func tearDownManagedStackPresented(on navigationController: UINavigationController) {
        for stackedId in managedWebViewIdsPresented(from: navigationController).reversed() {
            guard let stackedController = webViewControllers[stackedId] else {
                continue
            }
            let stackedUrl = stackedController.url?.absoluteString ?? ""
            stackedController.cleanupWebView()
            handleWebViewDidClose(id: stackedId, url: stackedUrl)
        }
    }

    private func rollbackUnpresentedWebView(id: String?) {
        guard let id, let controller = webViewControllers[id] else {
            return
        }
        controller.cleanupWebView()
        unregisterWebView(id: id)
    }

    private func notifyPopupWindowOpened(id: String, parentId: String?, url: String?, visible: Bool) {
        var event: [String: Any] = [
            "id": id,
            "visible": visible
        ]
        if let parentId, !parentId.isEmpty {
            event["parentId"] = parentId
        }
        if let url, !url.isEmpty {
            event["url"] = url
        }
        notifyListeners("popupWindowOpened", data: event)
    }

    private func cloneNavigationAppearance(from source: UINavigationController?, to target: UINavigationController) {
        guard let source else { return }
        target.navigationBar.isTranslucent = source.navigationBar.isTranslucent
        target.toolbar.isTranslucent = source.toolbar.isTranslucent
        target.navigationBar.tintColor = source.navigationBar.tintColor
        target.navigationBar.barTintColor = source.navigationBar.barTintColor
        target.navigationBar.titleTextAttributes = source.navigationBar.titleTextAttributes
        target.toolbar.tintColor = source.toolbar.tintColor

        if #available(iOS 13.0, *) {
            target.navigationBar.standardAppearance = source.navigationBar.standardAppearance
            target.navigationBar.scrollEdgeAppearance = source.navigationBar.scrollEdgeAppearance
            target.navigationBar.compactAppearance = source.navigationBar.compactAppearance
            target.navigationBar.compactScrollEdgeAppearance = source.navigationBar.compactScrollEdgeAppearance
            target.toolbar.standardAppearance = source.toolbar.standardAppearance
            target.toolbar.compactAppearance = source.toolbar.compactAppearance
            target.toolbar.scrollEdgeAppearance = source.toolbar.scrollEdgeAppearance
        } else {
            target.navigationBar.setBackgroundImage(source.navigationBar.backgroundImage(for: .default), for: .default)
            target.navigationBar.shadowImage = source.navigationBar.shadowImage
        }
    }

    func createManagedPopupWebView(
        from parentController: WKWebViewController,
        configuration: WKWebViewConfiguration,
        navigationAction: WKNavigationAction
    ) -> WKWebView? {
        let popupId = UUID().uuidString
        let shouldHidePopup = parentController.hiddenPopupWindow
        // WKProcessPool sharing is automatic on iOS 15+; explicit assignment is deprecated.
        if let dataStore = parentController.websiteDataStore() {
            configuration.websiteDataStore = dataStore
        }

        let proxyHandler = parentController.proxySchemeHandler?.duplicate(for: popupId)
        if let proxyHandler {
            proxySchemeHandlers[popupId] = proxyHandler
        }

        let popupController = WKWebViewController()
        guard let popupWebView = popupController.inheritPopupPresentation(
            from: parentController,
            request: navigationAction.request,
            configuration: configuration,
            instanceId: popupId,
            proxySchemeHandler: proxyHandler
        ) else {
            proxySchemeHandlers[popupId] = nil
            return nil
        }

        let navigationController = BrowserNavigationController(rootViewController: popupController)
        cloneNavigationAppearance(from: parentController.navigationController, to: navigationController)
        let shouldActivatePopup = ActiveWebViewSupport.shouldActivateNewWebView(
            isHidden: shouldHidePopup,
            hasActiveWebView: activeWebViewId != nil
        )
        registerWebView(
            id: popupId,
            webView: popupController,
            navigationController: navigationController,
            makeActive: shouldActivatePopup
        )
        if shouldHidePopup {
            guard attachWebViewToWindow(popupWebView) else {
                unregisterWebView(id: popupId)
                return nil
            }
        } else {
            navigationController.modalPresentationStyle = .overFullScreen
            navigationController.modalTransitionStyle = .crossDissolve

            let presenter: UIViewController
            if parentController.view.window != nil,
               let parentNavigation = parentController.navigationController,
               isManagedNavigationController(parentNavigation) {
                presenter = parentNavigation
            } else {
                presenter = BlankTargetNavigationSupport.popupPresenter(
                    parentController: parentController,
                    bridgeViewController: self.bridge?.viewController
                )
            }
            guard dismissingNavigationController != nil || resolvePresentationAnchor(from: presenter) != nil else {
                unregisterWebView(id: popupId)
                return nil
            }
            presentNavigationControllerSafely(navigationController, from: presenter, animated: true) { [weak self] outcome in
                if outcome == .failed {
                    self?.unregisterWebView(id: popupId)
                }
                self?.notifyPopupWindowOpened(
                    id: popupId,
                    parentId: parentController.instanceId,
                    url: navigationAction.request.url?.absoluteString,
                    visible: outcome == .presented
                )
            }
            return popupWebView
        }
        notifyPopupWindowOpened(
            id: popupId,
            parentId: parentController.instanceId,
            url: navigationAction.request.url?.absoluteString,
            visible: !shouldHidePopup
        )
        return popupWebView
    }

    @discardableResult
    private func presentNavigationControllerSafely(
        _ navigationController: UINavigationController,
        from presenter: UIViewController?,
        animated: Bool,
        completion: ((PresentationOutcome) -> Void)? = nil
    ) -> Bool? {
        guard let presenter else {
            completion?(.failed)
            return false
        }

        var presentedSynchronously = false
        var syncResult: Bool?

        let pending = PendingPresentation(navigationController: navigationController) { completion?($0) }
        pendingPresentations.append(pending)

        func finishWaiting() {
            self.pendingPresentations.removeAll { $0 === pending }
        }

        func presentBlock() {
            guard self.pendingPresentations.contains(where: { $0 === pending }) else {
                return
            }
            if self.presentationEnvironment.isPresented(navigationController) {
                finishWaiting()
                completion?(.presented)
                syncResult = nil
                return
            }

            guard self.isManagedNavigationController(navigationController) else {
                finishWaiting()
                completion?(.failed)
                syncResult = false
                return
            }

            guard let anchor = self.resolvePresentationAnchor(from: presenter) else {
                print("[InAppBrowser] Cannot present webview; its presenter is no longer on screen")
                finishWaiting()
                completion?(.failed)
                syncResult = false
                return
            }
            // Start over once the anchor settles, since the stack can change while waiting.
            if self.waitForTransition(of: anchor, then: { self.performAfterDismissal(presentBlock) }) {
                syncResult = nil
                return
            }
            finishWaiting()
            syncResult = nil
            self.presentationEnvironment.present(navigationController, anchor, animated) { presented in
                if !presented {
                    syncResult = false
                }
                completion?(presented ? .presented : .failed)
            }
        }

        if Thread.isMainThread,
           !presenter.isBeingPresented,
           !presenter.isBeingDismissed {
            performAfterDismissal(presentBlock)
            presentedSynchronously = true
        } else {
            performOnMainAfterDismissal(presentBlock)
        }
        if presentedSynchronously {
            return syncResult
        }
        return nil
    }

    private func resolveWebViewController(for id: String?) -> WKWebViewController? {
        if let id {
            return webViewControllers[id]
        }
        return webViewController
    }

    func cookieStore(for id: String) -> WKHTTPCookieStore? {
        resolveWebViewController(for: id)?.websiteDataStore()?.httpCookieStore
    }

    private func dataStores(for targetId: String?) -> [WKWebsiteDataStore] {
        if let targetId {
            guard let controller = webViewControllers[targetId],
                  let store = controller.websiteDataStore() else {
                return []
            }
            return [store]
        }

        let controllers = Array(webViewControllers.values)
        if controllers.isEmpty {
            return BrowsingDataStoreSupport.fallbackStoresWhenNoWebViewOpen()
        }

        var seen = Set<ObjectIdentifier>()
        var stores: [WKWebsiteDataStore] = []
        for controller in controllers {
            if let store = controller.websiteDataStore() {
                let identifier = ObjectIdentifier(store)
                if seen.insert(identifier).inserted {
                    stores.append(store)
                }
            }
        }
        return stores
    }

    private func allBrowsingDataStores() -> [WKWebsiteDataStore] {
        let openStores = webViewControllers.values.compactMap { $0.websiteDataStore() }
        return BrowsingDataStoreSupport.storesForClearAllBrowsingData(openStores: openStores)
    }

    private func parseProxyRules(_ rawRules: [Any]) throws -> [NativeProxyRule] {
        try rawRules.enumerated().map { index, item in
            guard let dictionary = item as? [String: Any] else {
                throw NSError(
                    domain: "CapgoInAppBrowserPlugin",
                    code: -1,
                    userInfo: [NSLocalizedDescriptionKey: "Proxy rule at index \(index) must be an object"]
                )
            }
            return try NativeProxyRule.from(dictionary: dictionary)
        }
    }

    @discardableResult
    func presentView(webViewId: String? = nil, isAnimated: Bool = true, settlingCall: CAPPluginCall? = nil) -> Bool? {
        let resolvedId = webViewId ?? activeWebViewId
        let navigationController = resolvedId.flatMap { navigationControllers[$0] } ?? self.navigationWebViewController
        guard let navigationController else {
            self.currentPluginCall?.reject("Navigation controller is not initialized")
            return false
        }

        if let resolvedId,
           let webViewController = webViewControllers[resolvedId],
           webViewController.isLayeredBehind {
            if !sendNavigationControllerToBack(id: resolvedId, transparentBackground: webViewController.transparentHostBackground) {
                self.currentPluginCall?.reject("Failed to send webview to back")
                return false
            }
            return true
        }

        if let resolvedId,
           let webViewController = webViewControllers[resolvedId],
           webViewController.shouldPresentAsFramedOverlay {
            dismissActiveKeyboard()
            if presentNavigationControllerAsFramedOverlay(id: resolvedId) {
                // openWebView resolves with the webView id; do not resolve here.
                return true
            }
            self.currentPluginCall?.reject("Failed to present webview")
            return false
        }

        if let resolvedId {
            detachFramedOverlayWebView(id: resolvedId)
            detachLayeredWebView(id: resolvedId)
        }
        dismissActiveKeyboard()
        let presenter = self.bridge?.viewController
        let openCall = settlingCall
        let presentedNow = presentNavigationControllerSafely(navigationController, from: presenter, animated: isAnimated) { outcome in
            switch outcome {
            case .presented:
                let stillRegistered = resolvedId.map {
                    self.webViewControllers[$0] != nil && self.navigationControllers[$0] === navigationController
                } ?? self.isManagedNavigationController(navigationController)
                if stillRegistered,
                   let resolvedId,
                   let controller = self.webViewControllers[resolvedId],
                   self.navigationControllers[resolvedId] === navigationController,
                   !self.presentationEnvironment.hasPresentedChild(navigationController),
                   !navigationController.isBeingDismissed {
                    self.setActiveWebView(id: resolvedId, webView: controller, navigationController: navigationController)
                }
                if let openCall, let resolvedId {
                    if stillRegistered {
                        openCall.resolve(["id": resolvedId])
                    } else {
                        openCall.reject("Failed to present webview")
                    }
                    if self.currentPluginCall === openCall {
                        self.currentPluginCall = nil
                    }
                }
            case .superseded:
                // The webview stays open, only hidden or behind the app, so its open still succeeded.
                if let openCall, let resolvedId {
                    openCall.resolve(["id": resolvedId])
                    if self.currentPluginCall === openCall {
                        self.currentPluginCall = nil
                    }
                }
            case .failed:
                if let resolvedId,
                   let controller = self.webViewControllers[resolvedId] {
                    let url = controller.url?.absoluteString ?? ""
                    if let openCall {
                        self.rollbackUnpresentedWebView(id: resolvedId)
                        openCall.reject("Failed to present webview")
                        if self.currentPluginCall === openCall {
                            self.currentPluginCall = nil
                        }
                    } else {
                        controller.cleanupWebView()
                        self.handleWebViewDidClose(id: resolvedId, url: url)
                    }
                } else {
                    self.rollbackUnpresentedWebView(id: resolvedId)
                    openCall?.reject("Failed to present webview")
                    if let openCall, self.currentPluginCall === openCall {
                        self.currentPluginCall = nil
                    }
                }
            }
        }
        return presentedNow
    }

    private func storeSubviewBackgrounds(from view: UIView) {
        for subview in view.subviews {
            originalHostSubviewBackgrounds.append((subview, subview.backgroundColor, subview.isOpaque))
            storeSubviewBackgrounds(from: subview)
        }
    }

    private func clearBackgrounds(in view: UIView) {
        view.isOpaque = false
        view.backgroundColor = .clear
        view.subviews.forEach { clearBackgrounds(in: $0) }
    }

    private func makeHostWebViewTransparent(for id: String) {
        guard let hostWebView = self.bridge?.webView else {
            return
        }

        transparentHostWebViewIds.insert(id)
        if !hasStoredHostWebViewAppearance {
            hasStoredHostWebViewAppearance = true
            originalHostWebViewBackgroundColor = hostWebView.backgroundColor
            originalHostWebViewIsOpaque = hostWebView.isOpaque
            originalHostSuperviewBackgroundColor = hostWebView.superview?.backgroundColor
            originalHostSuperviewIsOpaque = hostWebView.superview?.isOpaque ?? true
            originalHostSubviewBackgrounds.removeAll()
            storeSubviewBackgrounds(from: hostWebView)
        }

        clearBackgrounds(in: hostWebView)
        hostWebView.superview?.isOpaque = false
        hostWebView.superview?.backgroundColor = .clear
        hostWebView.setNeedsLayout()
        hostWebView.layoutIfNeeded()
    }

    private func restoreHostWebViewBackgroundIfNeeded(for id: String? = nil) {
        if let id {
            transparentHostWebViewIds.remove(id)
        } else {
            transparentHostWebViewIds.removeAll()
        }
        guard transparentHostWebViewIds.isEmpty, hasStoredHostWebViewAppearance else {
            return
        }

        if let hostWebView = self.bridge?.webView {
            hostWebView.backgroundColor = originalHostWebViewBackgroundColor
            hostWebView.isOpaque = originalHostWebViewIsOpaque
            hostWebView.superview?.backgroundColor = originalHostSuperviewBackgroundColor
            hostWebView.superview?.isOpaque = originalHostSuperviewIsOpaque
            for (view, backgroundColor, isOpaque) in originalHostSubviewBackgrounds {
                view.backgroundColor = backgroundColor
                view.isOpaque = isOpaque
            }
            hostWebView.setNeedsLayout()
            hostWebView.layoutIfNeeded()
        }

        hasStoredHostWebViewAppearance = false
        originalHostWebViewBackgroundColor = nil
        originalHostSuperviewBackgroundColor = nil
        originalHostSubviewBackgrounds.removeAll()
    }

    private func dismissActiveKeyboard() {
        self.bridge?.webView?.endEditing(true)
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    private func activeWindow() -> UIWindow? {
        return UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive }?
            .windows
            .first { $0.isKeyWindow }
    }

    private func hiddenContainerFrame(in window: UIWindow) -> CGRect {
        switch self.invisibilityMode {
        case .aware:
            return CGRect(
                x: window.bounds.maxX + 2048,
                y: window.bounds.maxY + 2048,
                width: 1,
                height: 1
            )
        case .fakeVisible:
            return CGRect(
                x: window.bounds.maxX + 2048,
                y: 0,
                width: max(window.bounds.width, 1),
                height: max(window.bounds.height, 1)
            )
        }
    }

    private func ensureHiddenWebViewContainer(for webView: WKWebView, in window: UIWindow) -> UIView {
        let key = ObjectIdentifier(webView)
        let frame = hiddenContainerFrame(in: window)

        if let existingContainer = hiddenWebViewContainers[key] {
            existingContainer.frame = frame
            if existingContainer.superview !== window {
                existingContainer.removeFromSuperview()
                window.addSubview(existingContainer)
            }
            return existingContainer
        }

        let container = UIView(frame: frame)
        container.backgroundColor = .clear
        container.isOpaque = false
        container.isUserInteractionEnabled = false
        container.clipsToBounds = true
        container.accessibilityElementsHidden = true
        window.addSubview(container)
        hiddenWebViewContainers[key] = container
        return container
    }

    private func cleanupHiddenWebViewContainer(for webView: WKWebView?) {
        guard let webView else {
            return
        }

        let key = ObjectIdentifier(webView)
        if let container = hiddenWebViewContainers.removeValue(forKey: key) {
            container.removeFromSuperview()
        }
    }

    private func attachWebViewToWindow(_ webView: WKWebView) -> Bool {
        guard let window = activeWindow() else {
            return false
        }

        let container = ensureHiddenWebViewContainer(for: webView, in: window)
        webView.removeFromSuperview()
        webView.translatesAutoresizingMaskIntoConstraints = true
        webView.autoresizingMask = [.flexibleWidth, .flexibleHeight]

        switch self.invisibilityMode {
        case .aware:
            webView.frame = container.bounds
            webView.alpha = 1
            webView.isOpaque = false
            webView.backgroundColor = .clear
            webView.scrollView.backgroundColor = .clear
        case .fakeVisible:
            webView.frame = container.bounds
            webView.alpha = 1
            webView.isOpaque = false
            webView.backgroundColor = .clear
            webView.scrollView.backgroundColor = .clear
        }

        webView.isUserInteractionEnabled = false
        container.addSubview(webView)
        return true
    }

    private func attachWebViewToController(_ webViewController: WKWebViewController, webView: WKWebView) {
        cleanupHiddenWebViewContainer(for: webView)
        webView.removeFromSuperview()
        webView.translatesAutoresizingMaskIntoConstraints = false
        webViewController.view.addSubview(webView)

        let bottomAnchor = webViewController.enabledSafeBottomMargin
            ? webViewController.view.safeAreaLayoutGuide.bottomAnchor
            : webViewController.view.bottomAnchor

        let topAnchor = webViewController.enabledSafeTopMargin
            ? webViewController.view.safeAreaLayoutGuide.topAnchor
            : webViewController.view.topAnchor

        let horizontalAnchors = WebViewSafeAreaLayoutSupport.horizontalAnchors(
            in: webViewController.view,
            enabledSafeTopMargin: webViewController.enabledSafeTopMargin
        )

        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: topAnchor),
            webView.leadingAnchor.constraint(equalTo: horizontalAnchors.leading),
            webView.trailingAnchor.constraint(equalTo: horizontalAnchors.trailing),
            webView.bottomAnchor.constraint(equalTo: bottomAnchor)
        ])

        if let backgroundColor = webViewController.view.backgroundColor {
            webView.backgroundColor = backgroundColor
            webView.scrollView.backgroundColor = backgroundColor
        }
        webView.alpha = 1
        webView.isOpaque = true
        webView.isUserInteractionEnabled = true
    }

    func handleWebViewDidClose(id: String, url: String) {
        if !id.isEmpty, webViewControllers[id] != nil {
            if let navigationController = navigationControllers[id] {
                tearDownManagedStackPresented(on: navigationController)
            }
            self.notifyListeners("closeEvent", data: ["id": id, "url": url])
            unregisterWebView(id: id)
            return
        }

        cleanupHiddenWebViewContainer(for: self.webViewController?.capableWebView)
        self.notifyListeners("closeEvent", data: ["url": url])
        self.webViewController = nil
        self.navigationWebViewController = nil
    }

    func handleWebViewDidHide(id: String, url: String, screenshot: [String: Any]? = nil) {
        var payload: [String: Any] = ["url": url]
        if let screenshot {
            payload["screenshot"] = screenshot
        }

        if !id.isEmpty {
            payload["id"] = id
            self.notifyListeners("hideEvent", data: payload)
            self.setHiddenState(true, targetId: id, call: nil)
            return
        }

        self.notifyListeners("hideEvent", data: payload)
        self.setHiddenState(true, targetId: activeWebViewId, call: nil)
    }

    @objc func clearAllCookies(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let targetId = call.getString("id")
            if let targetId, self.webViewControllers[targetId] == nil {
                call.reject("WebView is not initialized")
                return
            }

            let dataStores = self.dataStores(for: targetId)
            if dataStores.isEmpty {
                call.reject("WebView is not initialized")
                return
            }

            let dataTypes = Set([WKWebsiteDataTypeCookies])
            let group = DispatchGroup()
            for dataStore in dataStores {
                group.enter()
                dataStore.removeData(ofTypes: dataTypes,
                                     modifiedSince: Date(timeIntervalSince1970: 0)) {
                    group.leave()
                }
            }
            group.notify(queue: .main) {
                call.resolve()
            }
        }
    }

    @objc func clearCache(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let targetId = call.getString("id")
            if let targetId, self.webViewControllers[targetId] == nil {
                call.reject("WebView is not initialized")
                return
            }

            let dataStores = self.dataStores(for: targetId)
            if dataStores.isEmpty {
                call.reject("WebView is not initialized")
                return
            }

            let dataTypes = Set([WKWebsiteDataTypeDiskCache, WKWebsiteDataTypeMemoryCache])
            let group = DispatchGroup()
            for dataStore in dataStores {
                group.enter()
                dataStore.removeData(ofTypes: dataTypes,
                                     modifiedSince: Date(timeIntervalSince1970: 0)) {
                    group.leave()
                }
            }
            group.notify(queue: .main) {
                call.resolve()
            }
        }
    }

    @objc func clearAllBrowsingData(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let dataStores = self.allBrowsingDataStores()
            let dataTypes = WKWebsiteDataStore.allWebsiteDataTypes()
            let group = DispatchGroup()
            for dataStore in dataStores {
                group.enter()
                dataStore.removeData(ofTypes: dataTypes,
                                     modifiedSince: Date(timeIntervalSince1970: 0)) {
                    group.leave()
                }
            }
            group.notify(queue: .main) {
                call.resolve()
            }
        }
    }

    @objc func clearCookies(_ call: CAPPluginCall) {
        guard let url = call.getString("url"),
              let host = URL(string: url)?.host else {
            call.reject("Invalid URL")
            return
        }

        DispatchQueue.main.async {
            let targetId = call.getString("id")
            if let targetId, self.webViewControllers[targetId] == nil {
                call.reject("WebView is not initialized")
                return
            }

            let dataStores = self.dataStores(for: targetId)
            if dataStores.isEmpty {
                call.reject("WebView is not initialized")
                return
            }

            let outerGroup = DispatchGroup()
            for dataStore in dataStores {
                outerGroup.enter()
                dataStore.httpCookieStore.getAllCookies { cookies in
                    let innerGroup = DispatchGroup()
                    for cookie in cookies {
                        if cookie.domain == host || cookie.domain.hasSuffix(".\(host)") || host.hasSuffix(cookie.domain) {
                            innerGroup.enter()
                            dataStore.httpCookieStore.delete(cookie) {
                                innerGroup.leave()
                            }
                        }
                    }
                    innerGroup.notify(queue: .main) {
                        outerGroup.leave()
                    }
                }
            }

            outerGroup.notify(queue: .main) {
                call.resolve()
            }
        }
    }

    @objc func getCookies(_ call: CAPPluginCall) {
        let urlString = call.getString("url") ?? ""
        let includeHttpOnly = call.getBool("includeHttpOnly") ?? true

        guard let url = URL(string: urlString), let host = url.host else {
            call.reject("Invalid URL")
            return
        }

        DispatchQueue.main.async {
            BrowsingDataStoreSupport.persistentWebsiteDataStore().httpCookieStore.getAllCookies { cookies in
                var cookieDict = [String: String]()
                for cookie in cookies {

                    if (includeHttpOnly || !cookie.isHTTPOnly) && (cookie.domain == host || cookie.domain.hasSuffix(".\(host)") || host.hasSuffix(cookie.domain)) {
                        cookieDict[cookie.name] = cookie.value
                    }
                }
                call.resolve(cookieDict)
            }
        }

    }

    private func optionError(_ message: String) -> NSError {
        NSError(domain: "CapgoInAppBrowser", code: 0, userInfo: [NSLocalizedDescriptionKey: message])
    }

    private func loadToolbarIcon(from iosSettings: JSObject, optionName: String) throws -> UIImage {
        guard let iconType = iosSettings["iconType"] as? String, !iconType.isEmpty else {
            throw optionError("\(optionName).ios.iconType is empty")
        }
        guard iconType == "sf-symbol" || iconType == "asset" else {
            throw optionError("\(optionName).ios.iconType must be 'sf-symbol' or 'asset'")
        }
        guard let icon = iosSettings["icon"] as? String, !icon.isEmpty else {
            throw optionError("\(optionName).ios.icon is empty")
        }

        if iconType == "sf-symbol" {
            guard let image = UIImage(systemName: icon)?.withRenderingMode(.alwaysTemplate) else {
                throw optionError("Failed to load \(optionName) SF Symbol: \(icon)")
            }
            return image
        }

        let paths = [
            icon,
            "public/\(icon)",
            icon.replacingOccurrences(of: "public/", with: "")
        ]

        for path in paths {
            let assetPath = path.replacingOccurrences(of: "public/", with: "")
            if let webDir = Bundle.main.resourceURL?.appendingPathComponent("public") {
                let fileURL = webDir.appendingPathComponent(assetPath)
                if FileManager.default.fileExists(atPath: fileURL.path),
                   let data = try? Data(contentsOf: fileURL),
                   let image = UIImage(data: data) {
                    return image.withRenderingMode(.alwaysTemplate)
                }
            }

            if let wwwDir = Bundle.main.resourceURL?.appendingPathComponent("www") {
                let wwwFileURL = wwwDir.appendingPathComponent(assetPath)
                if FileManager.default.fileExists(atPath: wwwFileURL.path),
                   let data = try? Data(contentsOf: wwwFileURL),
                   let image = UIImage(data: data) {
                    return image.withRenderingMode(.alwaysTemplate)
                }
            }

            if let image = UIImage(named: path) {
                return image.withRenderingMode(.alwaysTemplate)
            }
        }
        throw optionError("Failed to load \(optionName) icon: \(icon)")
    }

    private func bundledAssetLocalConfig() -> BundledAssetSupport.LocalConfig {
        BundledAssetSupport.parseLocalConfig(from: self.bridge?.config.localURL) ?? BundledAssetSupport.iosDefaults
    }

    private func applyBundledAssetSettings(to webViewController: WKWebViewController) {
        // Scheme handlers are registered once during initWebview; localURL is fixed for the app lifetime.
        let localConfig = bundledAssetLocalConfig()
        webViewController.bundledAssetLocalScheme = BundledAssetSupport.handlerScheme(for: localConfig)
        webViewController.bundledAssetLocalHost = localConfig.host
    }

    private func webSource(for urlString: String) -> WKWebSource? {
        if let html = HtmlDataUrlSupport.parseHtml(from: urlString) {
            return .string(html, base: nil)
        }

        guard let resolution = BundledAssetSupport.resolve(urlString, localURL: self.bridge?.config.localURL),
              let url = URL(string: resolution.url) else {
            return nil
        }

        return .remote(url)
    }
    @objc func openWebView(_ call: CAPPluginCall) {
        if !self.isSetupDone {
            self.setup()
        }
        self.currentPluginCall = call

        guard let urlString = call.getString("url") else {
            call.reject("Must provide a URL to open")
            return
        }

        if urlString.isEmpty {
            call.reject("URL must not be empty")
            return
        }

        let webViewId = UUID().uuidString
        let showScreenshotButton = call.getBool("showScreenshotButton", false)
        let buttonNearDoneSettings = call.getObject("buttonNearDone")

        var buttonNearDoneIcon: UIImage?
        if let buttonNearDoneSettings {
            guard let iosSettingsRaw = buttonNearDoneSettings["ios"] else {
                call.reject("IOS settings not found")
                return
            }
            guard let iosSettings = iosSettingsRaw as? JSObject else {
                call.reject("IOS settings are not an object")
                return
            }
            do {
                buttonNearDoneIcon = try self.loadToolbarIcon(from: iosSettings, optionName: "buttonNearDone")
            } catch {
                call.reject(error.localizedDescription)
                return
            }
        }

        var titleIcon: UIImage?
        if let titleIconSettings = call.getObject("titleIcon"), let iosSettingsRaw = titleIconSettings["ios"] {
            guard let iosSettings = iosSettingsRaw as? JSObject else {
                call.reject("titleIcon.ios settings are not an object")
                return
            }
            do {
                titleIcon = try self.loadToolbarIcon(from: iosSettings, optionName: "titleIcon")
            } catch {
                call.reject(error.localizedDescription)
                return
            }
        }

        if showScreenshotButton, buttonNearDoneSettings != nil {
            call.reject("showScreenshotButton is not compatible with buttonNearDone")
            return
        }

        let headers = call.getObject("headers", [:]).mapValues { String(describing: $0 as Any) }
        let closeModal = call.getBool("closeModal", false)
        let closeModalTitle = call.getString("closeModalTitle", "Close")
        let closeModalDescription = call.getString("closeModalDescription", "Are you sure you want to close this window?")
        let closeModalOk = call.getString("closeModalOk", "OK")
        let closeModalCancel = call.getString("closeModalCancel", "Cancel")
        let closeModalURLPattern = call.getString("closeModalURLPattern")
        let closeAction = call.getString("closeAction", "close").lowercased()
        guard closeAction == "close" || closeAction == "hide" else {
            call.reject("closeAction must be 'close' or 'hide'")
            return
        }
        let closeButtonPositionOption = call.getString("closeButtonPosition")?.lowercased()
        let closeButtonPosition = CloseButtonPositionSupport.navigationBarPosition(for: closeButtonPositionOption)
        guard closeButtonPositionOption == nil || closeButtonPosition != nil else {
            call.reject("closeButtonPosition must be 'start' or 'end'")
            return
        }
        let titleFontFamily = call.getString("titleFontFamily")
        let isInspectable = call.getBool("isInspectable", self.bridge?.config.isWebDebuggable ?? false)
        let preventDeeplink = call.getBool("preventDeeplink", false)
        let openCustomSchemesWithoutQuery = call.getBool("openCustomSchemesWithoutQuery", false)
        let openBlankTargetInWebView = call.getBool("openBlankTargetInWebView", false)
        let isAnimated = call.getBool("isAnimated", true)
        let enabledSafeBottomMargin = call.getBool("enabledSafeBottomMargin", false)
        let enabledSafeTopMargin = call.getBool("enabledSafeTopMargin", true)
        let hidden = call.getBool("hidden", false)
        let toBack = call.getBool("toBack", false)
        let transparentBackground = call.getBool("transparentBackground", true)
        self.isHidden = hidden
        let hiddenPopupWindow = call.getBool("hiddenPopupWindow", false)
        let allowWebViewJsVisibilityControl = self.getConfig().getBoolean("allowWebViewJsVisibilityControl", false)
        if let rawPreferredContentMode = call.getString("preferredContentMode"),
           PreferredContentModeSupport.normalizedMode(rawPreferredContentMode) == nil {
            call.reject("preferredContentMode must be 'recommended', 'mobile', or 'desktop'")
            return
        }
        let preferredContentMode = PreferredContentModeSupport.resolve(
            perOpenValue: call.getString("preferredContentMode"),
            pluginConfigValue: self.getConfig().getString("preferredContentMode"),
            legacyPluginConfigValue: self.bridge?.config.getPluginConfig("InAppBrowser").getString("preferredContentMode"),
            capacitorConfigValue: self.bridge?.config.preferredContentMode
        )
        let allowScreenshotsFromWebPage = call.getBool("allowScreenshotsFromWebPage", false)
        let screenshotOnHide = call.getBool("screenshotOnHide", false)
        let captureConsoleLogs = call.getBool("captureConsoleLogs", false)
        let handleDownloads = call.getBool("handleDownloads", false)
        let openWalletPasses = call.getBool("openWalletPasses", false)
        if let rawDownloadPreview = call.getString("downloadPreview"),
           DownloadPreviewSupport.normalizedMode(rawDownloadPreview) == nil {
            call.reject("downloadPreview must be 'inAppBrowser' or 'systemPreview'")
            return
        }
        let downloadPreview = DownloadPreviewSupport.resolve(perOpenValue: call.getString("downloadPreview"))
        let persistWebViewData = call.getBool("persistWebViewData", true)
        let useSharedDataStore = call.getBool("useSharedDataStore", false)
        let clearCookiesOnOpen = call.getBool("clearCookiesOnOpen", false)
        let clearCacheOnOpen = call.getBool("clearCacheOnOpen", false)
        let invisibilityModeRaw = call.getString("invisibilityMode", "AWARE")
        self.invisibilityMode = InvisibilityMode(rawValue: invisibilityModeRaw.uppercased()) ?? .aware

        // Validate preShowScript requires isPresentAfterPageLoad
        if call.getString("preShowScript") != nil && !call.getBool("isPresentAfterPageLoad", false) {
            call.reject("preShowScript requires isPresentAfterPageLoad to be true")
            return
        }

        // Validate closeModal options
        if closeModal {
            if call.getString("closeModalTitle") != nil ||
                call.getString("closeModalDescription") != nil ||
                call.getString("closeModalOk") != nil ||
                call.getString("closeModalCancel") != nil {
                // Store the values to be set after proper initialization
                self.closeModalTitle = closeModalTitle
                self.closeModalDescription = closeModalDescription
                self.closeModalOk = closeModalOk
                self.closeModalCancel = closeModalCancel
            }
            if let pattern = closeModalURLPattern {
                if (try? NSRegularExpression(pattern: pattern)) == nil {
                    call.reject("Invalid closeModalURLPattern regex")
                    return
                }
            }
        } else {
            // Reject if closeModal is false but closeModal options are provided
            if call.getString("closeModalTitle") != nil ||
                call.getString("closeModalDescription") != nil ||
                call.getString("closeModalOk") != nil ||
                call.getString("closeModalCancel") != nil ||
                call.getString("closeModalURLPattern") != nil {
                call.reject("closeModal options require closeModal to be true")
                return
            }
        }

        // Validate shareDisclaimer requires shareSubject
        if call.getString("shareSubject") == nil && call.getObject("shareDisclaimer") != nil {
            call.reject("shareDisclaimer requires shareSubject to be provided")
            return
        }

        // Validate buttonNearDone compatibility with toolbar type
        if buttonNearDoneSettings != nil || showScreenshotButton {
            let toolbarType = call.getString("toolbarType", "")
            if toolbarType == "activity" || toolbarType == "navigation" || toolbarType == "blank" {
                let optionName = showScreenshotButton ? "showScreenshotButton" : "buttonNearDone"
                call.reject(optionName + " is not compatible with toolbarType: " + toolbarType)
                return
            }
        }

        var disclaimerContent: JSObject?
        if let shareDisclaimerRaw = call.getObject("shareDisclaimer"), !shareDisclaimerRaw.isEmpty {
            disclaimerContent = shareDisclaimerRaw
        }

        let toolbarType = call.getString("toolbarType", "")
        let backgroundColor = call.getString("backgroundColor", "black") == "white" ? UIColor.white : UIColor.black

        // Don't null out shareDisclaimer regardless of toolbarType
        // if toolbarType != "activity" {
        //     disclaimerContent = nil
        // }

        let ignoreUntrustedSSLError = call.getBool("ignoreUntrustedSSLError", false)
        let enableGooglePaySupport = call.getBool("enableGooglePaySupport", false)
        let activeNativeNavigationForWebview = call.getBool("activeNativeNavigationForWebview", true)

        self.isPresentAfterPageLoad = call.getBool("isPresentAfterPageLoad", false)
        let disablePrivacyScreen = call.getBool("disablePrivacyScreen", false)
        let showReloadButton = call.getBool("showReloadButton", false)

        let blockedHostsRaw = call.getArray("blockedHosts", [])
        let blockedHosts = blockedHostsRaw.compactMap { $0 as? String }
        let javascriptBridgeOriginPolicy: JavascriptBridgeOriginPolicy
        if let rawValue = call.options["javascriptBridgeOrigins"] {
            switch JavascriptBridgeOriginPolicy.parsePluginOption(rawValue) {
            case .success(let policy):
                javascriptBridgeOriginPolicy = policy
            case .failure(let message):
                call.reject(message)
                return
            }
        } else {
            javascriptBridgeOriginPolicy = .unrestricted
        }

        let authorizedAppLinksRaw = call.getArray("authorizedAppLinks", [])
        let authorizedAppLinks = authorizedAppLinksRaw.compactMap { $0 as? String }

        let credentials = self.readCredentials(call)

        // Read HTTP method and body for custom requests
        let httpMethod = call.getString("method")
        let httpBody = call.getString("body")

        // Read dimension options
        let width = call.getFloat("width")
        let height = call.getFloat("height")
        let xPos = call.getFloat("x")
        let yPos = call.getFloat("y")
        let fullscreen = call.getBool("fullscreen", false)
        if fullscreen && (toBack || width != nil || height != nil || xPos != nil || yPos != nil) {
            call.reject("Fullscreen is not supported for framed or behind-host WebViews")
            return
        }

        // Read disableOverscroll option (iOS only - controls WebView bounce effect)
        let disableOverscroll = call.getBool("disableOverscroll", false)
        let enableReloadGesture = call.getBool("enableReloadGesture", false)

        let legacyProxyRequests = ProxySchemeRequestSupport.legacyProxyRequestsConfiguration(from: call.options["proxyRequests"])
        let outboundProxyRulesRaw = call.getArray("outboundProxyRules", [])
        let inboundProxyRulesRaw = call.getArray("inboundProxyRules", [])
        let outboundProxyRules: [NativeProxyRule]
        let inboundProxyRules: [NativeProxyRule]
        do {
            outboundProxyRules = try parseProxyRules(outboundProxyRulesRaw)
            inboundProxyRules = try parseProxyRules(inboundProxyRulesRaw)
        } catch {
            call.reject("Invalid proxy rules: \(error.localizedDescription)")
            return
        }

        // Validate dimension parameters
        if width != nil && height == nil {
            call.reject("Height must be specified when width is provided")
            return
        }

        DispatchQueue.main.async {
            let openingCall = call
            self.currentPluginCall = openingCall
            let webSourceResult = self.webSource(for: urlString)
            guard let webSource = webSourceResult else {
                call.reject("Invalid URL format")
                return
            }

            var proxyHandler: ProxySchemeHandler?
            var proxyBridge: ProxyBridge?
            var proxyBridgeAccessToken: String?
            if legacyProxyRequests.isEnabled || !outboundProxyRules.isEmpty || !inboundProxyRules.isEmpty {
                let bridgeAccessToken = UUID().uuidString
                proxyBridgeAccessToken = bridgeAccessToken
                proxyBridge = ProxyBridge(accessToken: bridgeAccessToken)
                proxyHandler = ProxySchemeHandler(
                    plugin: self,
                    webviewId: webViewId,
                    legacyProxyRequests: legacyProxyRequests.isEnabled,
                    legacyProxyRequestURLRegex: legacyProxyRequests.urlRegex,
                    outboundRules: outboundProxyRules,
                    inboundRules: inboundProxyRules,
                    proxyBridge: proxyBridge
                )
                self.proxySchemeHandlers[webViewId] = proxyHandler
                self.proxyBridges[webViewId] = proxyBridge
            }

            let webViewController = WKWebViewController()
            webViewController.blankNavigationTab = toolbarType == "blank"
            webViewController.enabledSafeBottomMargin = enabledSafeBottomMargin
            webViewController.enabledSafeTopMargin = enabledSafeTopMargin
            webViewController.source = webSource
            webViewController.setCredentials(credentials: credentials)
            webViewController.allowWebViewJsVisibilityControl = allowWebViewJsVisibilityControl
            webViewController.preferredContentMode = preferredContentMode
            webViewController.allowScreenshotsFromWebPage = allowScreenshotsFromWebPage
            webViewController.javascriptBridgeOriginPolicy = javascriptBridgeOriginPolicy
            webViewController.captureConsoleLogs = captureConsoleLogs
            // Before initWebview, which registers the handlers.
            webViewController.extraMessageHandlerNames = call.getArray("extraMessageHandlerNames", []).compactMap { $0 as? String }
            webViewController.proxyRequests = legacyProxyRequests.isEnabled
            webViewController.proxySchemeHandler = proxyHandler
            webViewController.proxyBridge = proxyBridge
            webViewController.proxyBridgeAccessToken = proxyBridgeAccessToken
            webViewController.legacyProxyRequestURLRegexPattern = legacyProxyRequests.urlRegex?.pattern
            webViewController.openBlankTargetInWebView = openBlankTargetInWebView
            webViewController.openCustomSchemesWithoutQuery = openCustomSchemesWithoutQuery
            webViewController.persistWebViewData = persistWebViewData
            webViewController.useSharedDataStore = useSharedDataStore
            webViewController.clearCookiesOnOpen = clearCookiesOnOpen
            webViewController.clearCacheOnOpen = clearCacheOnOpen
            webViewController.setHeaders(headers: headers)
            if let customUserAgent = call.getString("customUserAgent"), !customUserAgent.isEmpty {
                webViewController.customUserAgent = customUserAgent
            }
            webViewController.setPreventDeeplink(preventDeeplink: preventDeeplink)
            webViewController.setBlockedHosts(blockedHosts: blockedHosts)
            webViewController.setAuthorizedAppLinks(authorizedAppLinks: authorizedAppLinks)
            webViewController.documentStartUserScripts = self.documentStartUserScripts(
                authorizedAppLinks: authorizedAppLinks,
                openBlankTargetInWebView: openBlankTargetInWebView,
                handleDownloads: handleDownloads
            )
            self.applyBundledAssetSettings(to: webViewController)
            webViewController.enableReloadGesture = enableReloadGesture
            webViewController.disableOverscroll = disableOverscroll
            webViewController.initWebview(isInspectable: isInspectable)
            self.webViewController = webViewController

            webViewController.instanceId = webViewId
            webViewController.isLayeredBehind = toBack
            webViewController.transparentHostBackground = transparentBackground

            // Set HTTP method and body if provided
            if let method = httpMethod {
                webViewController.httpMethod = method
            }
            if let body = httpBody {
                webViewController.httpBody = body
            }

            // Set dimensions if provided
            if let width = width {
                webViewController.customWidth = CGFloat(width)
            }
            if let height = height {
                webViewController.customHeight = CGFloat(height)
            }
            if let xPos = xPos {
                webViewController.customX = CGFloat(xPos)
            }
            if let yPos = yPos {
                webViewController.customY = CGFloat(yPos)
            }

            webViewController.handleDownloads = handleDownloads
            webViewController.openWalletPasses = openWalletPasses
            webViewController.downloadPreview = downloadPreview
            webViewController.disablePrivacyScreen = disablePrivacyScreen

            // Set native navigation gestures before view loads
            webViewController.activeNativeNavigationForWebview = activeNativeNavigationForWebview

            // Update the webview's gesture property (if webview already exists)
            webViewController.updateNavigationGestures()

            if self.bridge?.statusBarVisible == true {
                let subviews = self.bridge?.webView?.superview?.subviews
                if let emptyStatusBarIndex = subviews?.firstIndex(where: { $0.subviews.isEmpty }) {
                    if let emptyStatusBar = subviews?[emptyStatusBarIndex] {
                        webViewController.capacitorStatusBar = emptyStatusBar
                        emptyStatusBar.removeFromSuperview()
                    }
                }
            }

            webViewController.source = webSource
            webViewController.leftNavigationBarItemTypes = []

            // Configure close button based on showArrow
            let showArrow = call.getBool("showArrow", false)
            if showArrow {
                // When showArrow is true, put arrow on left
                webViewController.doneBarButtonItemPosition = .left
                webViewController.showArrowAsClose = true
            } else {
                // Default X on right
                webViewController.doneBarButtonItemPosition = toolbarType == "activity" ? .none : .right
                webViewController.showArrowAsClose = false
            }
            webViewController.closeButtonText = call.getString("closeButtonText")

            // Configure navigation buttons based on toolbarType
            if toolbarType == "activity" {
                // Activity mode should ONLY have:
                // 1. Close button (if not hidden by doneBarButtonItemPosition)
                // 2. Share button (if shareSubject is provided)
                webViewController.leftNavigationBarItemTypes = []  // Clear any left items
                webViewController.rightNavigaionBarItemTypes = []  // Clear any right items

                // Only add share button if subject is provided
                if call.getString("shareSubject") != nil {
                    // Add share button to right bar
                    webViewController.rightNavigaionBarItemTypes.append(.activity)
                    print("[DEBUG] Activity mode: Added share button, shareSubject: \(call.getString("shareSubject") ?? "nil")")
                } else {
                    // In activity mode, always make the share button visible by setting a default shareSubject
                    webViewController.shareSubject = "Share"
                    webViewController.rightNavigaionBarItemTypes.append(.activity)
                    print("[DEBUG] Activity mode: Setting default shareSubject")
                }

                // Set done button position based on showArrow
                if showArrow {
                    webViewController.doneBarButtonItemPosition = .left
                } else {
                    // In activity mode, keep the done button visible even when showArrow is false
                    webViewController.doneBarButtonItemPosition = .right
                }
            } else if toolbarType == "navigation" {
                // Navigation mode puts back/forward on the left
                webViewController.leftNavigationBarItemTypes = [.back, .forward]
                if showReloadButton {
                    webViewController.leftNavigationBarItemTypes.append(.reload)
                }

                // Only add share button if subject is provided
                if call.getString("shareSubject") != nil {
                    // Add share button to right navigation bar
                    webViewController.rightNavigaionBarItemTypes.append(.activity)
                }
            } else {
                // Other modes may have reload button
                if showReloadButton {
                    webViewController.leftNavigationBarItemTypes.append(.reload)
                }

                // Only add share button if subject is provided
                if call.getString("shareSubject") != nil {
                    // Add share button to right navigation bar
                    webViewController.rightNavigaionBarItemTypes.append(.activity)
                }
            }

            // An explicit closeButtonPosition wins over the toolbarType/showArrow defaults above
            if let closeButtonPosition = closeButtonPosition {
                webViewController.doneBarButtonItemPosition = closeButtonPosition
            }

            // Set buttonNearDoneIcon if provided
            if let buttonNearDoneIcon = buttonNearDoneIcon {
                webViewController.buttonNearDoneIcon = buttonNearDoneIcon
                print("[DEBUG] Button near done icon set: \(buttonNearDoneIcon)")
            } else if showScreenshotButton {
                webViewController.buttonNearDoneIcon = UIImage(systemName: "camera")?.withRenderingMode(.alwaysTemplate)
            }
            webViewController.showScreenshotButton = showScreenshotButton

            webViewController.capBrowserPlugin = self
            webViewController.title = call.getString("title", "New Window")
            webViewController.closeAction = closeAction
            webViewController.screenshotOnHide = screenshotOnHide
            webViewController.titleFontFamily = titleFontFamily
            webViewController.titleIcon = titleIcon
            // Only set shareSubject if not already set for activity mode
            if webViewController.shareSubject == nil {
                webViewController.shareSubject = call.getString("shareSubject")
            }
            webViewController.shareDisclaimer = disclaimerContent

            // Debug shareDisclaimer
            if let disclaimer = disclaimerContent {
                print("[DEBUG] Share disclaimer set: \(disclaimer)")
            } else {
                print("[DEBUG] No share disclaimer set")
            }

            webViewController.preShowScript = call.getString("preShowScript")
            webViewController.preShowScriptInjectionTime = call.getString("preShowScriptInjectionTime", "pageLoad")

            // If script should be injected at document start, inject it now
            if webViewController.preShowScriptInjectionTime == "documentStart" {
                webViewController.injectPreShowScriptAtDocumentStart()
            }

            webViewController.websiteTitleInNavigationBar = call.getBool("visibleTitle", true)
            webViewController.ignoreUntrustedSSLError = ignoreUntrustedSSLError

            // Set Google Pay support
            webViewController.enableGooglePaySupport = enableGooglePaySupport
            webViewController.hiddenPopupWindow = hiddenPopupWindow
            webViewController.opensHidden = hidden
            webViewController.captureConsoleLogs = captureConsoleLogs

            // Set text zoom if specified
            if let textZoom = call.getInt("textZoom") {
                webViewController.textZoom = textZoom
            }

            // Set closeModal properties after proper initialization
            if closeModal {
                webViewController.closeModal = true
                webViewController.closeModalTitle = self.closeModalTitle ?? closeModalTitle
                webViewController.closeModalDescription = self.closeModalDescription ?? closeModalDescription
                webViewController.closeModalOk = self.closeModalOk ?? closeModalOk
                webViewController.closeModalCancel = self.closeModalCancel ?? closeModalCancel
                if let pattern = closeModalURLPattern {
                    webViewController.closeModalURLPattern = pattern
                }
            }

            self.navigationWebViewController = BrowserNavigationController(rootViewController: webViewController)
            if let navigationController = self.navigationWebViewController {
                self.registerWebView(id: webViewId, webView: webViewController, navigationController: navigationController)
            }
            self.navigationWebViewController?.navigationBar.isTranslucent = false
            self.navigationWebViewController?.toolbar.isTranslucent = false

            // Ensure no lines or borders appear by default
            if let navigationBar = self.navigationWebViewController?.navigationBar {
                NavigationBarShadowSupport.hideShadow(on: navigationBar)
            }
            self.navigationWebViewController?.toolbar.setShadowImage(UIImage(), forToolbarPosition: .any)

            // Handle web view background color
            webViewController.view.backgroundColor = backgroundColor

            // Handle toolbar color
            if let toolbarColor = call.getString("toolbarColor"), self.isHexColorCode(toolbarColor) {
                // If specific color provided, use it
                let color = UIColor(hexString: toolbarColor)

                // Apply to status bar and navigation bar area with a single colored view
                webViewController.setupStatusBarBackground(color: color)

                // Set status bar style based on toolbar color
                let isDark = self.isDarkColor(color)
                webViewController.statusBarStyle = isDark ? .lightContent : .darkContent
                webViewController.updateStatusBarStyle()

                // Apply text color
                let textColor: UIColor
                if let toolbarTextColor = call.getString("toolbarTextColor"), self.isHexColorCode(toolbarTextColor) {
                    textColor = UIColor(hexString: toolbarTextColor)
                } else {
                    textColor = isDark ? UIColor.white : UIColor.black
                }

                // Apply tint color to all UI elements without changing background
                self.navigationWebViewController?.navigationBar.tintColor = textColor
                webViewController.tintColor = textColor
                self.navigationWebViewController?.navigationBar.titleTextAttributes = [NSAttributedString.Key.foregroundColor: textColor]
            } else {
                // Use system appearance
                let isDarkMode = UITraitCollection.current.userInterfaceStyle == .dark
                let backgroundColor = isDarkMode ? UIColor.black : UIColor.white
                let textColor: UIColor

                if let toolbarTextColor = call.getString("toolbarTextColor"), self.isHexColorCode(toolbarTextColor) {
                    textColor = UIColor(hexString: toolbarTextColor)
                } else {
                    textColor = isDarkMode ? UIColor.white : UIColor.black
                }

                // Apply colors
                webViewController.setupStatusBarBackground(color: backgroundColor)
                webViewController.tintColor = textColor
                self.navigationWebViewController?.navigationBar.tintColor = textColor
                self.navigationWebViewController?.navigationBar.titleTextAttributes = [NSAttributedString.Key.foregroundColor: textColor]
                webViewController.statusBarStyle = isDarkMode ? .lightContent : .darkContent
                webViewController.updateStatusBarStyle()

            }
            webViewController.updateTitleAppearance()

            // Custom width/height front browsers are attached as framed child overlays in
            // presentView (matching Android window sizing) so host taps outside the frame work.
            self.navigationWebViewController?.modalPresentationStyle = .overCurrentContext
            self.navigationWebViewController?.modalTransitionStyle = .crossDissolve
            if toolbarType == "blank" {
                self.navigationWebViewController?.navigationBar.isHidden = true
                webViewController.blankNavigationTab = true

                // Even with hidden navigation bar, we need to set proper status bar appearance
                // If toolbarColor is explicitly set, use that for status bar style
                if let toolbarColor = call.getString("toolbarColor"), self.isHexColorCode(toolbarColor) {
                    let color = UIColor(hexString: toolbarColor)
                    let isDark = self.isDarkColor(color)
                    webViewController.statusBarStyle = isDark ? .lightContent : .darkContent
                    webViewController.updateStatusBarStyle()

                    // Apply status bar background color via the special view
                    webViewController.setupStatusBarBackground(color: color)

                    // Color the webview controller only — never paint PassThroughView or the
                    // y-offset gap would hide the host Capacitor app.
                    webViewController.view.backgroundColor = color
                    self.applyBlankToolbarBackground(color, to: self.navigationWebViewController)
                } else {
                    // Follow system appearance if no specific color
                    let isDarkMode = UITraitCollection.current.userInterfaceStyle == .dark
                    let backgroundColor = isDarkMode ? UIColor.black : UIColor.white
                    webViewController.statusBarStyle = isDarkMode ? .lightContent : .darkContent
                    webViewController.updateStatusBarStyle()

                    // Apply status bar background color via the special view
                    webViewController.setupStatusBarBackground(color: backgroundColor)

                    self.applyBlankToolbarBackground(backgroundColor, to: self.navigationWebViewController)
                }

            }

            webViewController.pendingStartupFullscreen = fullscreen

            // We don't use the toolbar anymore, always hide it
            self.navigationWebViewController?.setToolbarHidden(true, animated: false)

            if hidden {
                guard let webView = webViewController.capableWebView else {
                    call.reject("Failed to get webview for hidden mode")
                    return
                }
                // Zero-frame in window hierarchy required for WKWebView JS execution when hidden
                if !self.attachWebViewToWindow(webView) {
                    call.reject("Failed to get active window for hidden webview")
                    return
                }
            } else if !self.isPresentAfterPageLoad {
                switch self.presentView(webViewId: webViewId, isAnimated: isAnimated, settlingCall: openingCall) {
                case false:
                    return
                case nil:
                    return
                case true:
                    break
                }
            }
            call.resolve(["id": webViewId])
            if self.currentPluginCall === openingCall {
                self.currentPluginCall = nil
            }
        }
    }

    @objc func goBack(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.resolve(["canGoBack": false])
                return
            }

            let canGoBack = webViewController.goBack()
            call.resolve(["canGoBack": canGoBack])
        }
    }

    @objc func reload(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.reload()
            call.resolve()
        }
    }

    @objc func setUrl(_ call: CAPPluginCall) {
        guard let urlString = call.getString("url") else {
            call.reject("Cannot get new url to set")
            return
        }

        let targetId = call.getString("id")
        guard let webViewController = self.resolveWebViewController(for: targetId) else {
            call.reject("WebView is not initialized")
            return
        }

        if let html = HtmlDataUrlSupport.parseHtml(from: urlString) {
            webViewController.source = .string(html, base: nil)
            webViewController.load(string: html, base: nil)
            call.resolve()
            return
        }

        guard let resolution = BundledAssetSupport.resolve(urlString, localURL: self.bridge?.config.localURL),
              let url = URL(string: resolution.url) else {
            call.reject("Invalid URL")
            return
        }

        self.applyBundledAssetSettings(to: webViewController)

        webViewController.source = .remote(url)
        webViewController.load(remote: url)
        call.resolve()
    }

    private func setHiddenState(_ hidden: Bool, targetId: String?, call: CAPPluginCall?) {
        performOnMainAfterDismissal {
            let resolvedId = targetId ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: resolvedId),
                  let webView = webViewController.capableWebView else {
                call?.reject("WebView is not initialized")
                return
            }
            let navigationController = self.resolveNavigationController(for: resolvedId)

            self.isHidden = hidden

            if hidden {
                webViewController.setBrowserFullscreen(false)
                if let resolvedId {
                    self.detachFramedOverlayWebView(id: resolvedId)
                    self.detachLayeredWebView(id: resolvedId)
                }
                if !self.attachWebViewToWindow(webView) {
                    call?.reject("Failed to get active window for hidden webview")
                    return
                }
                if let navigationController {
                    self.supersedePendingPresentations(of: navigationController)
                    self.tearDownManagedStackPresented(on: navigationController)
                }
                self.dismissNavigationControllerIfPresented(navigationController) {
                    call?.resolve()
                }
                return
            } else {
                webViewController.toolbarHideInProgress = false
                if webView.superview !== webViewController.view {
                    self.attachWebViewToController(webViewController, webView: webView)
                }

                if webViewController.isLayeredBehind, let resolvedId {
                    if self.sendNavigationControllerToBack(id: resolvedId, transparentBackground: webViewController.transparentHostBackground) {
                        if let navController = navigationController {
                            self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navController)
                        }
                        call?.resolve()
                    } else {
                        call?.reject("Failed to send webview to back")
                    }
                    return
                }

                if let navController = navigationController {
                    if let resolvedId {
                        if navController.presentingViewController == nil && !self.framedOverlayWebViewIds.contains(resolvedId) {
                            self.revealNavigationController(
                                id: resolvedId,
                                navigationController: navController,
                                webViewController: webViewController,
                                animated: true
                            ) { outcome in
                                switch outcome {
                                case .presented:
                                    self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navController)
                                    call?.resolve()
                                case .superseded:
                                    call?.resolve()
                                case .failed:
                                    call?.reject("Failed to present webview")
                                }
                            }
                            return
                        }
                        self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navController)
                    } else if navController.presentingViewController == nil {
                        let presenter = self.bridge?.viewController
                        self.presentNavigationControllerSafely(navController, from: presenter, animated: true) { outcome in
                            if outcome == .failed {
                                call?.reject("Failed to present webview")
                            } else {
                                call?.resolve()
                            }
                        }
                        return
                    }
                }
            }

            call?.resolve()
        }
    }

    func setHiddenFromJavaScript(_ hidden: Bool, sourceId: String? = nil) {
        self.setHiddenState(
            hidden,
            targetId: ActiveWebViewSupport.resolveVisibilityTarget(
                originatingWebViewId: sourceId,
                activeWebViewId: activeWebViewId
            ),
            call: nil
        )
    }

    @objc func hide(_ call: CAPPluginCall) {
        self.setHiddenState(true, targetId: call.getString("id"), call: call)
    }

    @objc func show(_ call: CAPPluginCall) {
        self.setHiddenState(false, targetId: call.getString("id"), call: call)
    }

    @objc func sendToBack(_ call: CAPPluginCall) {
        performOnMainAfterDismissal {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let resolvedId = targetId,
                  let webViewController = self.resolveWebViewController(for: resolvedId),
                  let navigationController = self.resolveNavigationController(for: resolvedId) else {
                call.reject("WebView is not initialized")
                return
            }

            let transparentBackground = call.getBool("transparentBackground", true)
            webViewController.setBrowserFullscreen(false)
            self.supersedePendingPresentations(of: navigationController)
            self.tearDownManagedStackPresented(on: navigationController)
            self.dismissNavigationControllerIfPresented(navigationController) {
                webViewController.isLayeredBehind = true
                webViewController.transparentHostBackground = transparentBackground
                guard self.sendNavigationControllerToBack(id: resolvedId, transparentBackground: transparentBackground) else {
                    call.reject("Failed to send webview to back")
                    return
                }
                self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navigationController)
                call.resolve()
            }
        }
    }
    @objc func bringToFront(_ call: CAPPluginCall) {
        performOnMainAfterDismissal {
            let isAnimated = call.getBool("isAnimated", true)
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let resolvedId = targetId,
                  let webViewController = self.resolveWebViewController(for: resolvedId),
                  let navigationController = self.resolveNavigationController(for: resolvedId) else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.isLayeredBehind = false
            webViewController.transparentHostBackground = true
            self.detachLayeredWebView(id: resolvedId)
            if let webView = webViewController.capableWebView, webView.superview !== webViewController.view {
                self.attachWebViewToController(webViewController, webView: webView)
            }
            if navigationController.presentingViewController == nil && !self.framedOverlayWebViewIds.contains(resolvedId) {
                self.revealNavigationController(
                    id: resolvedId,
                    navigationController: navigationController,
                    webViewController: webViewController,
                    animated: isAnimated
                ) { outcome in
                    switch outcome {
                    case .presented:
                        self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navigationController)
                        call.resolve()
                    case .superseded:
                        call.resolve()
                    case .failed:
                        call.reject("Failed to present webview")
                    }
                }
                return
            }
            if webViewController.shouldPresentAsFramedOverlay {
                guard self.presentNavigationControllerAsFramedOverlay(id: resolvedId) else {
                    call.reject("Failed to present webview")
                    return
                }
            }
            self.setActiveWebView(id: resolvedId, webView: webViewController, navigationController: navigationController)
            call.resolve()
        }
    }

    private func jsNumber(_ value: Float?, fallback: String = "0") -> String {
        guard let value, value.isFinite else {
            return fallback
        }
        return String(Double(value))
    }

    private func dispatchInputScript(type: String, x positionX: Float?, y positionY: Float?, deltaX: Float?, deltaY: Float?) -> String? {
        if type == "scroll" {
            guard let positionX, let positionY, let deltaX, let deltaY,
                  positionX.isFinite, positionY.isFinite, deltaX.isFinite, deltaY.isFinite else {
                return nil
            }
            let xLiteral = jsNumber(positionX)
            let yLiteral = jsNumber(positionY)
            let deltaXLiteral = jsNumber(deltaX)
            let deltaYLiteral = jsNumber(deltaY)
            return """
            (function() {
              const x = \(xLiteral);
              const y = \(yLiteral);
              const dx = \(deltaXLiteral);
              const dy = \(deltaYLiteral);
              let target = Number.isFinite(x) && Number.isFinite(y) ? document.elementFromPoint(x, y) : null;
              while (target && target !== document.body && target !== document.documentElement) {
                const style = window.getComputedStyle(target);
                const canScroll = /(auto|scroll)/.test(style.overflow + style.overflowX + style.overflowY) &&
                  (target.scrollHeight > target.clientHeight || target.scrollWidth > target.clientWidth);
                if (canScroll && typeof target.scrollBy === 'function') {
                  target.scrollBy(dx, dy);
                  return true;
                }
                target = target.parentElement;
              }
              window.scrollBy(dx, dy);
              return true;
            })();
            """
        }

        let pointerEvents: [String]
        let mouseEvents: [String]
        let touchEvents: [String]
        switch type {
        case "click":
            pointerEvents = ["pointerdown", "pointerup"]
            mouseEvents = ["mousedown", "mouseup", "click"]
            touchEvents = ["touchstart", "touchend"]
        case "touchstart":
            pointerEvents = ["pointerdown"]
            mouseEvents = ["mousedown"]
            touchEvents = ["touchstart"]
        case "touchmove":
            pointerEvents = ["pointermove"]
            mouseEvents = ["mousemove"]
            touchEvents = ["touchmove"]
        case "touchend":
            pointerEvents = ["pointerup"]
            mouseEvents = ["mouseup"]
            touchEvents = ["touchend"]
        case "touchcancel":
            pointerEvents = ["pointercancel"]
            mouseEvents = []
            touchEvents = ["touchcancel"]
        default:
            return nil
        }

        guard let positionX, let positionY, positionX.isFinite, positionY.isFinite else {
            return nil
        }

        let pointerEventsData = try? JSONSerialization.data(withJSONObject: pointerEvents)
        let mouseEventsData = try? JSONSerialization.data(withJSONObject: mouseEvents)
        let touchEventsData = try? JSONSerialization.data(withJSONObject: touchEvents)
        let pointerEventsJSON = pointerEventsData.flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
        let mouseEventsJSON = mouseEventsData.flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
        let touchEventsJSON = touchEventsData.flatMap { String(data: $0, encoding: .utf8) } ?? "[]"

        return """
        (function() {
          const x = \(jsNumber(positionX));
          const y = \(jsNumber(positionY));
          const target = document.elementFromPoint(x, y);
          if (!target) return false;
          const base = { bubbles: true, cancelable: true, composed: true, clientX: x, clientY: y, screenX: x, screenY: y };
          for (const name of \(pointerEventsJSON)) {
            if (typeof PointerEvent === 'function') {
              target.dispatchEvent(new PointerEvent(name, Object.assign({}, base, { pointerId: 1, pointerType: 'touch', isPrimary: true })));
            }
          }
          for (const name of \(mouseEventsJSON)) {
            target.dispatchEvent(new MouseEvent(name, base));
          }
          if (typeof TouchEvent === 'function' && typeof Touch === 'function') {
            for (const name of \(touchEventsJSON)) {
              try {
                const touch = new Touch({ identifier: 1, target: target, clientX: x, clientY: y, screenX: x, screenY: y });
                const activeTouches = name === 'touchend' || name === 'touchcancel' ? [] : [touch];
                target.dispatchEvent(new TouchEvent(name, {
                  bubbles: true,
                  cancelable: true,
                  composed: true,
                  touches: activeTouches,
                  targetTouches: activeTouches,
                  changedTouches: [touch]
                }));
              } catch (_) {}
            }
          }
          return true;
        })();
        """
    }

    @objc func dispatchInputEvent(_ call: CAPPluginCall) {
        guard let type = call.getString("type") else {
            call.reject("Input event type is required")
            return
        }
        guard let script = dispatchInputScript(
            type: type,
            x: call.getFloat("x"),
            y: call.getFloat("y"),
            deltaX: call.getFloat("deltaX"),
            deltaY: call.getFloat("deltaY")
        ) else {
            call.reject("Unsupported input event type or invalid input payload: \(type)")
            return
        }

        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }
            webViewController.executeScript(script: script)
            call.resolve()
        }
    }

    @objc func executeScript(_ call: CAPPluginCall) {
        guard let script = call.getString("code") else {
            call.reject("Cannot get script to execute")
            return
        }
        DispatchQueue.main.async {
            if let targetId = call.getString("id") {
                guard let webViewController = self.webViewControllers[targetId] else {
                    call.reject("WebView is not initialized")
                    return
                }
                webViewController.executeScript(script: script)
                call.resolve()
                return
            }

            if !self.webViewControllers.isEmpty {
                self.webViewControllers.values.forEach { $0.executeScript(script: script) }
                call.resolve()
                return
            }

            guard let webViewController = self.webViewController else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.executeScript(script: script)
            call.resolve()
        }
    }

    @objc func postMessage(_ call: CAPPluginCall) {
        let eventData = call.getObject("detail", [:])
        // Check if eventData is empty
        if eventData.isEmpty {
            call.reject("Event data must not be empty")
            return
        }
        print("Event data: \(eventData)")

        DispatchQueue.main.async {
            if let targetId = call.getString("id") {
                guard let webViewController = self.webViewControllers[targetId] else {
                    call.reject("WebView is not initialized")
                    return
                }
                webViewController.postMessageToJS(message: eventData)
                call.resolve()
                return
            }

            if !self.webViewControllers.isEmpty {
                self.webViewControllers.values.forEach { $0.postMessageToJS(message: eventData) }
                call.resolve()
                return
            }

            guard let webViewController = self.webViewController else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.postMessageToJS(message: eventData)
            call.resolve()
        }
    }

    @objc func takeScreenshot(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.takeScreenshot { result in
                switch result {
                case .success(let screenshot):
                    call.resolve(screenshot)
                case .failure(let error):
                    call.reject(error.localizedDescription)
                }
            }
        }
    }

    /// Keep PassThroughView clear so custom y-offsets show the host app behind the gap.
    private func applyBlankToolbarBackground(_ color: UIColor, to navigationController: UINavigationController?) {
        guard let navigationController else { return }

        if let passThrough = navigationController.view as? PassThroughView {
            passThrough.backgroundColor = .clear
            passThrough.framedContentView?.backgroundColor = color
            return
        }

        navigationController.view.backgroundColor = color
    }

    private func normalizedAuthorizedHosts(from links: [String]) -> [String] {
        links.compactMap { link in
            guard let host = URLComponents(string: link)?.host?.lowercased() else {
                return nil
            }

            return host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
        }
    }

    private func blankTargetInWebViewScript(authorizedAppLinks: [String]) -> String {
        let authorizedHosts = normalizedAuthorizedHosts(from: authorizedAppLinks)
        let hostsData = try? JSONSerialization.data(withJSONObject: authorizedHosts)
        let hostsJSON = hostsData.flatMap { String(data: $0, encoding: .utf8) } ?? "[]"

        return """
        (function() {
          const authorizedHosts = new Set(\(hostsJSON));
          const normalizeHost = (host) => (host || '').replace(/^www\\./i, '').toLowerCase();

          document.addEventListener('click', function(event) {
            const element = event.target;
            if (!element || typeof element.closest !== 'function') {
              return;
            }

            const anchor = element.closest('a[target="_blank"][href]');
            if (!anchor) {
              return;
            }

            let nextUrl;
            try {
              nextUrl = new URL(anchor.getAttribute('href'), window.location.href);
            } catch (_) {
              return;
            }

            const protocol = nextUrl.protocol.toLowerCase();
            if (protocol !== 'http:' && protocol !== 'https:') {
              return;
            }

            if (authorizedHosts.has(normalizeHost(nextUrl.hostname))) {
              return;
            }

            event.preventDefault();
            setTimeout(function() {
              window.location.assign(nextUrl.toString());
            }, 0);
          }, true);
        })();
        """
    }

    private func documentStartUserScripts(
        authorizedAppLinks: [String],
        openBlankTargetInWebView: Bool,
        handleDownloads: Bool
    ) -> [String] {
        var scripts: [String] = []
        if openBlankTargetInWebView {
            scripts.append(blankTargetInWebViewScript(authorizedAppLinks: authorizedAppLinks))
        }
        if handleDownloads {
            scripts.append(BlobDownloadFilenameCaptureSupport.captureScript)
        }
        return scripts
    }

    func isHexColorCode(_ input: String) -> Bool {
        let hexColorRegex = "^#([0-9A-Fa-f]{3}|[0-9A-Fa-f]{6})$"

        do {
            let regex = try NSRegularExpression(pattern: hexColorRegex)
            let range = NSRange(location: 0, length: input.utf16.count)
            if regex.firstMatch(in: input, options: [], range: range) != nil {
                return true
            }
        } catch {
            print("Error creating regular expression: \(error)")
        }

        return false
    }

    @objc func open(_ call: CAPPluginCall) {
        if !self.isSetupDone {
            self.setup()
        }

        guard let urlString = call.getString("url") else {
            call.reject("Must provide a URL to open")
            return
        }

        if urlString.isEmpty {
            call.reject("URL must not be empty")
            return
        }

        if BundledAssetSupport.isLikelyBundledRelativePath(urlString) {
            call.reject("Bundled assets require openWebView()")
            return
        }

        guard let url = URL(string: urlString),
              let scheme = url.scheme?.lowercased(),
              ["http", "https"].contains(scheme) else {
            call.reject("Must provide a valid http(s) URL to open")
            return
        }

        DispatchQueue.main.async {
            if self.safariViewController != nil {
                call.reject("Browser is already open")
                return
            }

            let safariVC = SFSafariViewController(url: url)
            safariVC.delegate = self
            safariVC.modalPresentationStyle = .fullScreen

            self.safariViewController = safariVC
            self.safariOpenedUrl = url.absoluteString

            guard let rootPresenter = self.bridge?.viewController else {
                self.safariViewController = nil
                self.safariOpenedUrl = nil
                call.reject("Unable to present Safari View Controller")
                return
            }
            let top = BlankTargetNavigationSupport.topPresenter(from: rootPresenter)
            guard top.presentedViewController == nil else {
                self.safariViewController = nil
                self.safariOpenedUrl = nil
                call.reject("Unable to present Safari View Controller: another view is already presented")
                return
            }
            top.present(safariVC, animated: true) {
                call.resolve()
            }
        }
    }

    @objc func handleProxyRequest(_ call: CAPPluginCall) {
        guard let requestId = call.getString("requestId") else {
            call.reject("requestId is required")
            return
        }

        let webviewId = call.getString("webviewId")
        let phase = call.getString("phase")
        let decisionObj = call.getObject("decision") ?? call.getObject("response")

        let handler: ProxySchemeHandler?
        switch ProxyResponseRoutingSupport.resolveTargetHandler(
            webviewId: webviewId,
            requestId: requestId,
            handlers: proxySchemeHandlers
        ) {
        case .matched(let proxyHandler):
            handler = proxyHandler
        case .ambiguous:
            call.reject("webviewId is required when multiple webviews are open")
            return
        case .missing:
            handler = nil
        }

        guard let proxyHandler = handler else {
            if let webviewId,
               webViewControllers[webviewId] == nil,
               navigationControllers[webviewId] == nil {
                print("[InAppBrowser][Proxy] Ignoring late proxy response for closed webview \(webviewId)")
                call.resolve()
                return
            }
            call.reject("No proxy handler found")
            return
        }

        var responseDict: [String: Any]?
        if let decisionObj = decisionObj {
            var dict: [String: Any] = [:]
            if let cancel = decisionObj["cancel"] as? Bool {
                dict["cancel"] = cancel
            }
            if let request = decisionObj["request"] as? JSObject {
                var requestDict: [String: Any] = [:]
                requestDict["url"] = request["url"]
                requestDict["method"] = request["method"]
                requestDict["body"] = request["body"]
                if let headers = request["headers"] as? JSObject {
                    var headersDict: [String: String] = [:]
                    for (key, value) in headers {
                        if let strValue = value as? String {
                            headersDict[key] = strValue
                        }
                    }
                    requestDict["headers"] = headersDict
                }
                dict["request"] = requestDict
            }

            let responsePayload = (decisionObj["response"] as? JSObject) ?? decisionObj
            if responsePayload["status"] != nil {
                var responsePayloadDict: [String: Any] = [:]
                responsePayloadDict["status"] = responsePayload["status"]
                responsePayloadDict["body"] = responsePayload["body"]
                if let headers = responsePayload["headers"] as? JSObject {
                    var headersDict: [String: String] = [:]
                    for (key, value) in headers {
                        if let strValue = value as? String {
                            headersDict[key] = strValue
                        }
                    }
                    responsePayloadDict["headers"] = headersDict
                }
                if decisionObj["response"] != nil {
                    dict["response"] = responsePayloadDict
                } else {
                    dict.merge(responsePayloadDict) { _, new in new }
                }
            }
            responseDict = dict
        }

        DispatchQueue.global(qos: .userInitiated).async { [proxyHandler] in
            proxyHandler.handleResponse(requestId: requestId, phase: phase, responseData: responseDict)
        }
        call.resolve()
    }

    @objc func cancelDownload(_ call: CAPPluginCall) {
        guard let downloadId = call.getString("downloadId"), !downloadId.isEmpty else {
            call.reject("downloadId is required")
            return
        }

        DispatchQueue.main.async {
            for controller in self.webViewControllers.values {
                if controller.cancelManagedDownload(downloadId: downloadId) {
                    break
                }
            }
            call.resolve()
        }
    }

    @objc func close(_ call: CAPPluginCall) {
        let isAnimated = call.getBool("isAnimated", true)

        DispatchQueue.main.async {
            if call.getString("id") == nil, let safariViewController = self.safariViewController {
                let url = self.safariOpenedUrl ?? ""
                self.safariViewController = nil
                self.safariOpenedUrl = nil
                safariViewController.dismiss(animated: isAnimated) {
                    self.notifyListeners("closeEvent", data: ["url": url])
                    call.resolve()
                }
                return
            }

            let targetId = call.getString("id") ?? self.activeWebViewId
            if let targetId,
               self.webViewControllers[targetId] != nil,
               let navigationController = self.navigationControllers[targetId] {
                let stackedIds = self.managedWebViewIdsPresented(from: navigationController)
                let idsToClose = stackedIds + [targetId]
                let wasPresented = self.presentationEnvironment.isPresented(navigationController)
                let finishClose = {
                    for id in idsToClose {
                        guard let controller = self.webViewControllers[id] else {
                            continue
                        }
                        let url = controller.url?.absoluteString ?? ""
                        controller.cleanupWebView()
                        self.handleWebViewDidClose(id: id, url: url)
                    }
                    call.resolve()
                }
                if wasPresented {
                    self.dismissManagedNavigationControllerFromPresenter(
                        navigationController,
                        animated: isAnimated,
                        completion: finishClose
                    )
                } else {
                    finishClose()
                }
                return
            }

            // An explicit id must never fall back to closing whichever webview is active.
            guard call.getString("id") == nil,
                  let webViewController = self.webViewController,
                  let navigationController = self.navigationWebViewController else {
                call.reject("WebView is not initialized")
                return
            }

            let currentUrl = webViewController.url?.absoluteString ?? ""
            let isPresented = navigationController.presentingViewController != nil

            if self.isHidden {
                webViewController.capableWebView?.removeFromSuperview()
                webViewController.cleanupWebView()
                if isPresented {
                    navigationController.dismiss(animated: isAnimated) {
                        self.handleWebViewDidClose(id: "", url: currentUrl)
                    }
                } else {
                    self.handleWebViewDidClose(id: "", url: currentUrl)
                }
                self.isHidden = false
                call.resolve()
                return
            }

            webViewController.cleanupWebView()
            self.handleWebViewDidClose(id: "", url: currentUrl)
            navigationController.dismiss(animated: isAnimated, completion: nil)
            call.resolve()
        }
    }

    private func showPrivacyScreen() {
        guard webViewController?.disablePrivacyScreen != true else { return }
        if privacyScreen == nil {
            let newPrivacyScreen = UIImageView()
            self.privacyScreen = newPrivacyScreen
            if let launchImage = UIImage(named: "LaunchImage") {
                newPrivacyScreen.image = launchImage
                newPrivacyScreen.frame = UIScreen.main.bounds
                newPrivacyScreen.contentMode = .scaleAspectFill
                newPrivacyScreen.isUserInteractionEnabled = false
            } else if let launchImage = UIImage(named: "Splash") {
                newPrivacyScreen.image = launchImage
                newPrivacyScreen.frame = UIScreen.main.bounds
                newPrivacyScreen.contentMode = .scaleAspectFill
                newPrivacyScreen.isUserInteractionEnabled = false
            }
        }
        if let screen = self.privacyScreen {
            self.navigationWebViewController?.view.addSubview(screen)
        }
    }

    private func hidePrivacyScreen() {
        self.privacyScreen?.removeFromSuperview()
    }

    @objc func appDidBecomeActive(_ notification: NSNotification) {
        self.hidePrivacyScreen()
        guard let controller = webViewController,
              controller.pendingStartupFullscreen,
              let navigation = controller.navigationController,
              presentationEnvironment.isVisibleFrontmost(controller: controller, navigation: navigation) else { return }
        controller.setBrowserFullscreen(true)
    }

    @objc func appWillResignActive(_ notification: NSNotification) {
        for controller in webViewControllers.values {
            controller.setBrowserFullscreen(false)
        }
        self.showPrivacyScreen()
    }

    private func readCredentials(_ call: CAPPluginCall) -> WKWebViewCredentials? {
        var credentials: WKWebViewCredentials?
        let credentialsDict = call.getObject("credentials", [:]).mapValues { String(describing: $0 as Any) }
        if !credentialsDict.isEmpty, let username = credentialsDict["username"], let password = credentialsDict["password"] {
            credentials = WKWebViewCredentials(username: username, password: password)
        }
        return credentials
    }

    private func isDarkColor(_ color: UIColor) -> Bool {
        let components = color.cgColor.components ?? []
        let red = components[0]
        let green = components[1]
        let blue = components[2]
        let brightness = (red * 299 + green * 587 + blue * 114) / 1000
        return brightness < 0.5
    }

    @objc func getPluginVersion(_ call: CAPPluginCall) {
        call.resolve(["version": self.pluginVersion])
    }

    @objc func updateDimensions(_ call: CAPPluginCall) {
        let width = call.getFloat("width")
        let height = call.getFloat("height")
        let xPos = call.getFloat("x")
        let yPos = call.getFloat("y")

        if width != nil && height == nil {
            call.reject("Height must be specified when width is provided")
            return
        }

        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }

            webViewController.updateDimensions(
                width: width.map { CGFloat($0) },
                height: height.map { CGFloat($0) },
                xPos: xPos.map { CGFloat($0) },
                yPos: yPos.map { CGFloat($0) }
            )

            call.resolve()
        }
    }

    @objc func setEnabledSafeTopMargin(_ call: CAPPluginCall) {
        if call.options["enabled"] == nil {
            print("[InAppBrowser][Warning] setEnabledSafeTopMargin called without 'enabled'; defaulting to true")
        }
        let enabled = call.getBool("enabled", true)
        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }
            webViewController.updateSafeTopMargin(enabled)
            call.resolve()
        }
    }

    @objc func setEnabledSafeBottomMargin(_ call: CAPPluginCall) {
        if call.options["enabled"] == nil {
            print("[InAppBrowser][Warning] setEnabledSafeBottomMargin called without 'enabled'; defaulting to false")
        }
        let enabled = call.getBool("enabled", false)
        DispatchQueue.main.async {
            let targetId = call.getString("id") ?? self.activeWebViewId
            guard let webViewController = self.resolveWebViewController(for: targetId) else {
                call.reject("WebView is not initialized")
                return
            }
            webViewController.updateSafeBottomMargin(enabled)
            call.resolve()
        }
    }

    @objc func openSecureWindow(_ call: CAPPluginCall) {
        guard let urlString = call.getString("authEndpoint") else {
            call.reject("authEndpoint is required")
            return
        }

        guard let url = URL(string: urlString) else {
            call.reject("Invalid URL")
            return
        }

        guard let redirectUri = call.getString("redirectUri") else {
            call.reject("Redirect URI is required")
            return
        }

        guard let callbackURLScheme = URL(string: redirectUri)?.scheme else {
            call.reject("Invalid Redirect URI")
            return
        }

        if self.openSecureWindowCall != nil || self.authSession != nil {
            call.reject("An authentication session is already in progress")
            return
        }

        // Store the call for later resolution
        self.openSecureWindowCall = call

        let prefersEphemeral = call.getBool("prefersEphemeralWebBrowserSession") ?? false

        // Open the URL in a secure browser window
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: callbackURLScheme) {
                [weak self] callbackURL, error in
                guard let self = self, self.openSecureWindowCall === call else {
                    return
                }
                self.authSession = nil
                self.openSecureWindowCall = nil

                if let error = error {
                    // Handle error (e.g., user cancelled)
                    call.reject(error.localizedDescription)
                    return
                }

                guard let callbackURL = callbackURL else {
                    call.reject("No callback URL received")
                    return
                }

                if !SecureWindowRedirectSupport.matches(callbackURL, redirectUri: redirectUri) {
                    call.reject("Redirect URI does not match, expected " + redirectUri + " but got " + callbackURL.absoluteString)
                    return
                }

                // Resolve the call with the callback URL
                call.resolve(["redirectedUri": callbackURL.absoluteString])
            }

            // Present the session
            session.prefersEphemeralWebBrowserSession = prefersEphemeral
            session.presentationContextProvider = self
            self.authSession = session
            if !session.start() {
                self.authSession = nil
                self.openSecureWindowCall = nil
                call.reject("Failed to start authentication session")
            }
        }
    }
}

extension CapgoInAppBrowserPlugin: ASWebAuthenticationPresentationContextProviding {
    public func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        return self.bridge?.viewController?.view.window ?? ASPresentationAnchor()
    }
}

extension CapgoInAppBrowserPlugin: SFSafariViewControllerDelegate {
    public func safariViewControllerDidFinish(_ controller: SFSafariViewController) {
        guard safariViewController != nil else {
            return
        }
        let url = safariOpenedUrl ?? ""
        safariViewController = nil
        safariOpenedUrl = nil
        notifyListeners("closeEvent", data: ["url": url])
    }

    public func safariViewController(_ controller: SFSafariViewController, didCompleteInitialLoad didLoadSuccessfully: Bool) {
        if didLoadSuccessfully {
            notifyListeners("browserPageLoaded", data: [:])
        } else {
            notifyListeners("pageLoadError", data: [:])
        }
    }
}


extension CapgoInAppBrowserPlugin {
    private func targetFrame(for webViewController: WKWebViewController, in hostView: UIView) -> CGRect {
        // Keep pre-#629 screen-space semantics, then convert into the host's coordinates.
        return CustomWebViewFrameSupport.frameInHost(
            width: webViewController.customWidth,
            height: webViewController.customHeight,
            x: webViewController.customX,
            y: webViewController.customY,
            screenSize: CustomWebViewFrameSupport.screenSize(for: hostView),
            hostOriginInScreen: CustomWebViewFrameSupport.hostOriginInScreen(for: hostView)
        ) ?? hostView.bounds
    }

    @discardableResult
    private func sendNavigationControllerToBack(id: String, transparentBackground: Bool) -> Bool {
        guard let navigationController = navigationControllers[id],
              let webViewController = webViewControllers[id],
              let hostWebView = self.bridge?.webView else {
            return false
        }

        if let webView = webViewController.capableWebView, webView.superview !== webViewController.view {
            cleanupHiddenWebViewContainer(for: webView)
            attachWebViewToController(webViewController, webView: webView)
        }

        dismissActiveKeyboard()
        detachFramedOverlayWebView(id: id)
        navigationController.view.removeFromSuperview()
        if transparentBackground {
            makeHostWebViewTransparent(for: id)
        } else {
            restoreHostWebViewBackgroundIfNeeded(for: id)
        }
        navigationController.view.frame = targetFrame(for: webViewController, in: hostWebView)
        navigationController.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        navigationController.view.isUserInteractionEnabled = false
        hostWebView.addSubview(navigationController.view)
        hostWebView.sendSubviewToBack(navigationController.view)
        navigationController.view.setNeedsLayout()
        navigationController.view.layoutIfNeeded()

        layeredWebViewIds.insert(id)
        webViewController.isLayeredBehind = true
        webViewController.transparentHostBackground = transparentBackground
        return true
    }

    private func detachLayeredWebView(id: String) {
        if let navigationController = navigationControllers[id] {
            if navigationController.view.superview === self.bridge?.webView {
                navigationController.view.removeFromSuperview()
            }
            navigationController.view.isUserInteractionEnabled = true
        }
        layeredWebViewIds.remove(id)
        restoreHostWebViewBackgroundIfNeeded(for: id)
    }

    /// Front custom-dimension browsers are child VCs with an exact frame (Android-style).
    /// Full-screen modal + PassThroughView still leaves UITransitionView eating host taps.
    @discardableResult
    private func presentNavigationControllerAsFramedOverlay(id: String) -> Bool {
        guard let navigationController = navigationControllers[id],
              let webViewController = webViewControllers[id],
              let parent = self.bridge?.viewController else {
            return false
        }

        dismissNavigationControllerIfPresented(navigationController)
        detachLayeredWebView(id: id)

        let frame = targetFrame(for: webViewController, in: parent.view)

        if navigationController.parent !== parent {
            if navigationController.parent != nil {
                navigationController.willMove(toParent: nil)
                navigationController.view.removeFromSuperview()
                navigationController.removeFromParent()
            }
            parent.addChild(navigationController)
            parent.view.addSubview(navigationController.view)
            navigationController.didMove(toParent: parent)
        } else if navigationController.view.superview !== parent.view {
            parent.view.addSubview(navigationController.view)
        }

        navigationController.view.frame = frame
        navigationController.view.autoresizingMask = []
        navigationController.view.clipsToBounds = true
        navigationController.view.isUserInteractionEnabled = true
        parent.view.bringSubviewToFront(navigationController.view)
        navigationController.view.setNeedsLayout()
        navigationController.view.layoutIfNeeded()
        webViewController.applyCustomDimensions()

        framedOverlayWebViewIds.insert(id)
        webViewController.isLayeredBehind = false
        return true
    }

    private func detachFramedOverlayWebView(id: String) {
        guard let navigationController = navigationControllers[id] else {
            framedOverlayWebViewIds.remove(id)
            return
        }

        if navigationController.parent != nil {
            navigationController.willMove(toParent: nil)
            navigationController.view.removeFromSuperview()
            navigationController.removeFromParent()
        } else if framedOverlayWebViewIds.contains(id) {
            navigationController.view.removeFromSuperview()
        }

        framedOverlayWebViewIds.remove(id)
    }

    private func revealNavigationController(
        id: String,
        navigationController: UINavigationController,
        webViewController: WKWebViewController,
        animated: Bool,
        completion: ((PresentationOutcome) -> Void)? = nil
    ) {
        if webViewController.shouldPresentAsFramedOverlay {
            completion?(presentNavigationControllerAsFramedOverlay(id: id) ? .presented : .failed)
            return
        }

        detachFramedOverlayWebView(id: id)
        let presenter = self.bridge?.viewController
        presentNavigationControllerSafely(navigationController, from: presenter, animated: animated, completion: completion)
    }

}


extension CapgoInAppBrowserPlugin {
    @objc func setFullscreen(_ call: CAPPluginCall) {
        guard let value = call.options["enabled"] as? NSNumber,
              CFGetTypeID(value) == CFBooleanGetTypeID() else {
            call.reject("enabled must be a boolean")
            return
        }
        let enabled = value.boolValue
        DispatchQueue.main.async {
            guard let id = call.getString("id") ?? self.activeWebViewId,
                  let controller = self.webViewControllers[id],
                  controller.capableWebView != nil else {
                call.reject("WebView is not initialized or does not support fullscreen")
                return
            }
            if enabled {
                guard controller.supportsBrowserFullscreen,
                      let navigation = self.navigationControllers[id],
                      self.presentationEnvironment.isVisibleFrontmost(controller: controller, navigation: navigation),
                      controller.browserFullscreen.isApplicationActive() else {
                    call.reject("Fullscreen requires a visible, frontmost, unframed WebView")
                    return
                }
            }
            controller.setBrowserFullscreen(enabled)
            call.resolve()
        }
    }

    @objc func getFullscreen(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            guard let id = call.getString("id") ?? self.activeWebViewId,
                  let controller = self.webViewControllers[id],
                  controller.capableWebView != nil else {
                call.reject("WebView is not initialized or does not support fullscreen")
                return
            }
            call.resolve(["enabled": controller.isBrowserFullscreen])
        }
    }

}
