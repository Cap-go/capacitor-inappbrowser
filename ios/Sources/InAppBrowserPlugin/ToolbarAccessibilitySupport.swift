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
                return PluginLocalization.string("Back")
            case .forward:
                return PluginLocalization.string("Forward")
            case .reload:
                return PluginLocalization.string("Reload")
            case .stop:
                return PluginLocalization.string("Stop")
            case .share:
                return PluginLocalization.string("Share")
            case .close:
                return PluginLocalization.string("Close")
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
