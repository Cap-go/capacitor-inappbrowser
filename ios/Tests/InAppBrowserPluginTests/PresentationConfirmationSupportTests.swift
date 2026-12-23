import UIKit
import XCTest
@testable import InappbrowserPlugin

final class PresentationConfirmationSupportTests: XCTestCase {
    @MainActor
    private func drainMainQueuePass() async {
        let drained = expectation(description: "main queue drained")
        DispatchQueue.main.async {
            drained.fulfill()
        }
        await fulfillment(of: [drained], timeout: 2)
    }

    @MainActor
    func testIsNavigationControllerPresentedWhenPresentingViewControllerSet() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = UIViewController()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        window.rootViewController = host
        window.makeKeyAndVisible()
        host.loadViewIfNeeded()

        let navigationController = UINavigationController(rootViewController: UIViewController())
        XCTAssertFalse(plugin.isNavigationControllerPresented(navigationController))

        host.present(navigationController, animated: false)
        await drainMainQueuePass()
        XCTAssertTrue(plugin.isNavigationControllerPresented(navigationController))

        window.isHidden = true
    }

    @MainActor
    func testIsNavigationControllerPresentedWhenViewHasWindow() throws {
        let plugin = CapgoInAppBrowserPlugin()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        let navigationController = UINavigationController(rootViewController: UIViewController())
        navigationController.view.frame = window.bounds
        window.addSubview(navigationController.view)
        window.makeKeyAndVisible()

        XCTAssertTrue(plugin.isNavigationControllerPresented(navigationController))

        window.isHidden = true
    }

    @MainActor
    func testConfirmNavigationControllerPresentationFinishesTrueOnceAttached() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let host = UIViewController()
        let window = UIWindow(frame: UIScreen.main.bounds)
        if let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first {
            window.windowScene = scene
        }
        window.rootViewController = host
        window.makeKeyAndVisible()
        host.loadViewIfNeeded()

        let navigationController = UINavigationController(rootViewController: UIViewController())
        host.present(navigationController, animated: false)
        await drainMainQueuePass()

        var finishValues: [Bool] = []
        plugin.confirmNavigationControllerPresentation(
            navigationController: navigationController,
            attempt: 0,
            maxAttempts: 200,
            finishPresent: { presented in
                finishValues.append(presented)
            },
            didFinishPresent: { false }
        )

        XCTAssertEqual(finishValues, [true])

        window.isHidden = true
    }

    @MainActor
    func testConfirmNavigationControllerPresentationFinishesFalseAfterMaxAttempts() async throws {
        let plugin = CapgoInAppBrowserPlugin()
        let navigationController = UINavigationController(rootViewController: UIViewController())

        var finishValues: [Bool] = []
        let failed = expectation(description: "presentation confirmation timed out")
        plugin.confirmNavigationControllerPresentation(
            navigationController: navigationController,
            attempt: 0,
            maxAttempts: 2,
            finishPresent: { presented in
                finishValues.append(presented)
                failed.fulfill()
            },
            didFinishPresent: { false }
        )

        await fulfillment(of: [failed], timeout: 1)

        XCTAssertEqual(finishValues, [false])
    }

    @MainActor
    func testResolvePendingOpenWebViewPresentationIfNeededIgnoresUnknownId() {
        let plugin = CapgoInAppBrowserPlugin()
        plugin.resolvePendingOpenWebViewPresentationIfNeeded(webViewId: "not-registered")
    }

    @MainActor
    func testConfirmNavigationControllerPresentationSkipsWhenDidFinishPresentAlreadyTrue() throws {
        let plugin = CapgoInAppBrowserPlugin()
        let navigationController = UINavigationController(rootViewController: UIViewController())

        var finishCount = 0
        plugin.confirmNavigationControllerPresentation(
            navigationController: navigationController,
            attempt: 0,
            maxAttempts: 200,
            finishPresent: { _ in
                finishCount += 1
            },
            didFinishPresent: { true }
        )

        XCTAssertEqual(finishCount, 0)
    }
}