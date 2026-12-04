import UIKit

/// Accessibility metadata for the toolbar buttons the plugin draws.
///
/// Every button gets a stable `accessibilityIdentifier` for UI tests. Buttons drawn from a
/// caller-supplied image also get a spoken label, because VoiceOver has nothing to read for an
/// arbitrary image. System items and SF Symbols keep the label (and localization) UIKit gives them.
enum ToolbarAccessibilitySupport {
    enum Button: String, CaseIterable {
        case back
        case forward
        case reload
        case stop
        case share
        case close

        var label: String {
            switch self {
            case .back:
                return NSLocalizedString("Back", comment: "In-app browser toolbar back button")
            case .forward:
                return NSLocalizedString("Forward", comment: "In-app browser toolbar forward button")
            case .reload:
                return NSLocalizedString("Reload", comment: "In-app browser toolbar reload button")
            case .stop:
                return NSLocalizedString("Stop", comment: "In-app browser toolbar stop loading button")
            case .share:
                return NSLocalizedString("Share", comment: "In-app browser toolbar share button")
            case .close:
                return NSLocalizedString("Close", comment: "In-app browser toolbar close button")
            }
        }

        var identifier: String {
            "inappbrowser.\(rawValue)"
        }
    }

    static func apply(_ button: Button, to item: UIBarButtonItem, labeled: Bool) {
        item.accessibilityIdentifier = button.identifier
        if labeled {
            item.accessibilityLabel = button.label
        }
    }
}
