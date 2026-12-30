import UIKit
import XCTest
@testable import InappbrowserPlugin

final class ToolbarPolishSupportTests: XCTestCase {
    func testCustomImageButtonsGetSpokenLabelsAndIdentifiers() {
        let item = UIBarButtonItem(image: UIImage(), style: .plain, target: nil, action: nil)
        ToolbarAccessibilitySupport.apply(.reload, to: item, labeled: true)
        XCTAssertEqual(item.accessibilityLabel, "Reload")
        XCTAssertEqual(item.accessibilityIdentifier, "inappbrowser.reload")
    }

    func testSystemButtonsKeepUIKitLabels() {
        let item = UIBarButtonItem(barButtonSystemItem: .refresh, target: nil, action: nil)
        let systemLabel = item.accessibilityLabel
        ToolbarAccessibilitySupport.apply(.reload, to: item, labeled: false)
        XCTAssertEqual(item.accessibilityLabel, systemLabel)
        XCTAssertEqual(item.accessibilityIdentifier, "inappbrowser.reload")
    }

    func testIdentifiersAreUnique() {
        let identifiers = ToolbarAccessibilitySupport.Button.allCases.map(\.identifier)
        XCTAssertEqual(Set(identifiers).count, identifiers.count)
    }

    func testProgressBarSpansNavigationBarWidth() {
        let frame = ProgressBarFadeSupport.frame(below: CGRect(x: 0, y: 0, width: 393, height: 44), height: 2)
        XCTAssertEqual(frame, CGRect(x: 0, y: 44, width: 393, height: 2))
    }

    func testNewLoadRestartsHiddenOrFadingBar() {
        XCTAssertTrue(ProgressBarFadeSupport.shouldRestart(estimatedProgress: 0.1, currentAlpha: 0))
        XCTAssertFalse(ProgressBarFadeSupport.shouldRestart(estimatedProgress: 0.5, currentAlpha: 1))
        XCTAssertFalse(ProgressBarFadeSupport.shouldRestart(estimatedProgress: 1, currentAlpha: 0))
    }

    func testExitFadeIsShort() {
        XCTAssertLessThanOrEqual(ProgressBarFadeSupport.fadeOutDelay + ProgressBarFadeSupport.fadeOutDuration, 0.5)
    }
}
